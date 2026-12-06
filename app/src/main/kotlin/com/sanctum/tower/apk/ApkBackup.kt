package com.sanctum.tower.apk

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.view.LayoutInflater
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.sanctum.tower.R
import com.sanctum.tower.databinding.DialogBackupProgressBinding
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ApkBackup {

    fun getSplitCount(info: ApplicationInfo?): Int = info?.splitSourceDirs?.size ?: 0

    fun isSplitApk(info: ApplicationInfo?): Boolean = getSplitCount(info) > 0

    fun getSuggestedFileName(context: Context, packageName: String): String {
        val packageInfo = HPackages.getUnhiddenPackageInfoOrNull(packageName)
        val appInfo = packageInfo?.applicationInfo ?: HPackages.getApplicationInfoOrNull(packageName)
        val rawVersion = packageInfo?.versionName ?: "unknown"
        val safeVersion = rawVersion.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val versionCode = if (HTarget.P && packageInfo != null) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo?.versionCode?.toLong() ?: 1L
        }
        val extension = if (isSplitApk(appInfo)) "apks" else "apk"
        return "${packageName}_${safeVersion}_${versionCode}.$extension"
    }

    fun backupApk(
        activity: Activity,
        packageName: String,
        targetUri: Uri,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val binding = DialogBackupProgressBinding.inflate(LayoutInflater.from(activity))
        val dialog = MaterialAlertDialogBuilder(activity)
            .setView(binding.root)
            .setCancelable(false)
            .create()

        dialog.show()

        val lifecycleOwner = activity as? LifecycleOwner
        val scope = lifecycleOwner?.lifecycleScope ?: CoroutineScope(Dispatchers.Main)

        scope.launch {
            var success = false
            var errorMsg: String? = null
            var isSplitBundle = false

            runCatching {
                withContext(Dispatchers.IO) {
                    val appInfo = HPackages.getApplicationInfoOrNull(packageName)
                        ?: throw IllegalStateException("ApplicationInfo not found for $packageName")
                    val packageInfo = HPackages.getUnhiddenPackageInfoOrNull(packageName)

                    val baseApkPath = appInfo.sourceDir
                        ?: throw IllegalStateException("Base sourceDir is null for $packageName")
                    val splitApkPaths = appInfo.splitSourceDirs?.filter { it.isNotBlank() } ?: emptyList()
                    isSplitBundle = splitApkPaths.isNotEmpty()

                    val baseFile = File(baseApkPath)
                    if (!baseFile.exists() || !baseFile.canRead()) {
                        throw IllegalStateException("Cannot read base APK at $baseApkPath")
                    }

                    val outputStream = activity.contentResolver.openOutputStream(targetUri, "rwt")
                        ?: throw IllegalStateException("Cannot open output stream for target")

                    val buffer = ByteArray(65536)

                    if (!isSplitBundle) {
                        // Single non-split APK: copy raw base APK bytes directly (no zip, no meta.json)
                        val totalBytesToCopy = baseFile.length()
                        var copiedBytesSoFar = 0L

                        withContext(Dispatchers.Main) {
                            if (!activity.isFinishing && !activity.isDestroyed) {
                                binding.dialogStatusText.text = "$packageName.apk"
                            }
                        }

                        BufferedOutputStream(outputStream).use { out ->
                            BufferedInputStream(FileInputStream(baseFile)).use { fileIn ->
                                var read: Int
                                while (fileIn.read(buffer).also { read = it } != -1) {
                                    out.write(buffer, 0, read)
                                    copiedBytesSoFar += read

                                    if (totalBytesToCopy > 0) {
                                        val percent = ((copiedBytesSoFar * 100) / totalBytesToCopy).toInt()
                                        withContext(Dispatchers.Main) {
                                            if (!activity.isFinishing && !activity.isDestroyed) {
                                                binding.dialogProgressBar.progress = percent
                                                binding.dialogBytesText.text =
                                                    "${formatSize(copiedBytesSoFar)} / ${formatSize(totalBytesToCopy)} ($percent%)"
                                            }
                                        }
                                    }
                                }
                            }
                            out.flush()
                        }
                    } else {
                        // Split APK bundle: write meta.json + base.apk + split APKs into .apks zip
                        val filesToArchive = mutableListOf<Pair<String, File>>()
                        filesToArchive.add("base.apk" to baseFile)

                        for (splitPath in splitApkPaths) {
                            val splitFile = File(splitPath)
                            if (splitFile.exists() && splitFile.canRead()) {
                                filesToArchive.add(splitFile.name to splitFile)
                            }
                        }

                        val totalBytesToCopy = filesToArchive.sumOf { it.second.length() }
                        var copiedBytesSoFar = 0L

                        val metaJson = JSONObject().apply {
                            put("packageName", packageName)
                            put("versionName", packageInfo?.versionName ?: "unknown")
                            val vCode = if (HTarget.P && packageInfo != null) {
                                packageInfo.longVersionCode
                            } else {
                                @Suppress("DEPRECATION")
                                (packageInfo?.versionCode?.toLong() ?: 1L)
                            }
                            put("versionCode", vCode)
                            put("splitCount", splitApkPaths.size)
                            val splitsArray = JSONArray()
                            for (i in 1 until filesToArchive.size) {
                                splitsArray.put(filesToArchive[i].first)
                            }
                            put("splits", splitsArray)
                            val allEntries = JSONArray()
                            for (entry in filesToArchive) {
                                allEntries.put(entry.first)
                            }
                            put("apkEntries", allEntries)
                            put("timestamp", System.currentTimeMillis())
                        }.toString(2)

                        ZipOutputStream(BufferedOutputStream(outputStream)).use { zipOut ->
                            val metaBytes = metaJson.toByteArray(Charsets.UTF_8)
                            val metaEntry = ZipEntry("meta.json")
                            zipOut.putNextEntry(metaEntry)
                            zipOut.write(metaBytes)
                            zipOut.closeEntry()

                            for ((entryName, file) in filesToArchive) {
                                withContext(Dispatchers.Main) {
                                    if (!activity.isFinishing && !activity.isDestroyed) {
                                        binding.dialogStatusText.text = entryName
                                    }
                                }

                                val zipEntry = ZipEntry(entryName)
                                zipOut.putNextEntry(zipEntry)

                                BufferedInputStream(FileInputStream(file)).use { fileIn ->
                                    var read: Int
                                    while (fileIn.read(buffer).also { read = it } != -1) {
                                        zipOut.write(buffer, 0, read)
                                        copiedBytesSoFar += read

                                        if (totalBytesToCopy > 0) {
                                            val percent = ((copiedBytesSoFar * 100) / totalBytesToCopy).toInt()
                                            withContext(Dispatchers.Main) {
                                                if (!activity.isFinishing && !activity.isDestroyed) {
                                                    binding.dialogProgressBar.progress = percent
                                                    binding.dialogBytesText.text =
                                                        "${formatSize(copiedBytesSoFar)} / ${formatSize(totalBytesToCopy)} ($percent%)"
                                                }
                                            }
                                        }
                                    }
                                }
                                zipOut.closeEntry()
                            }
                            zipOut.flush()
                        }
                    }
                }
                success = true
            }.onFailure {
                errorMsg = it.localizedMessage ?: it.javaClass.simpleName
            }

            if (!activity.isFinishing && !activity.isDestroyed && dialog.isShowing) {
                runCatching { dialog.dismiss() }
            }

            if (!success) {
                HUI.showToast(R.string.msg_backup_apk_failed, errorMsg ?: "Unknown error")
            }

            onComplete?.invoke(success)
        }
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.1f MB", mb)
    }
}
