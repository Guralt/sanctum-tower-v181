package com.sanctum.tower.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.sanctum.tower.R
import com.sanctum.tower.utils.HUI
import java.io.File

object StorageFileActions {

    fun contentUriForFile(context: Context, file: File): Uri {
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }

    fun installApk(context: Context, apkFile: File) {
        if (!apkFile.exists() || !apkFile.isFile) {
            HUI.showToast(R.string.storage_browser_file_missing)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val permIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val openedPerm = runCatching {
                context.startActivity(permIntent)
                true
            }.getOrDefault(false)
            if (openedPerm) {
                HUI.showToast(R.string.neural_transfer_install_unknown_sources_hint)
                return
            }
        }
        val uri = runCatching { contentUriForFile(context, apkFile) }.getOrElse {
            HUI.showToast(R.string.storage_browser_open_failed)
            return
        }
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(installIntent)
        }.onFailure {
            HUI.showToast(R.string.storage_browser_open_failed)
        }
    }

    fun openFileWithSystemChooser(context: Context, file: File, mimeType: String? = null) {
        if (!file.exists() || !file.isFile) {
            HUI.showToast(R.string.storage_browser_file_missing)
            return
        }
        val resolvedMime = mimeType?.takeIf { it.contains('/') } ?: guessMimeType(file.name)
        if (file.name.endsWith(".apk", ignoreCase = true)) {
            installApk(context, file)
            return
        }
        val uri = runCatching { contentUriForFile(context, file) }.getOrElse {
            HUI.showToast(R.string.storage_browser_open_failed)
            return
        }
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, resolvedMime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching {
            context.startActivity(Intent.createChooser(viewIntent, file.name).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            true
        }.getOrDefault(false)
        if (!launched) {
            HUI.showToast(R.string.storage_browser_no_viewer)
        }
    }

    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty()) {
            if (ext == "apk") return APK_MIME_TYPE
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return "application/octet-stream"
    }

    fun isLikelyTextFile(fileName: String, sizeBytes: Long): Boolean {
        if (sizeBytes < 0L || sizeBytes > MAX_TEXT_PREVIEW_BYTES) return false
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in TEXT_EXTENSIONS || fileName.startsWith(".")
    }

    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val MAX_TEXT_PREVIEW_BYTES = 256 * 1024L
    private val TEXT_EXTENSIONS = setOf(
        "txt", "log", "json", "xml", "yaml", "yml", "prop", "conf", "cfg",
        "ini", "sh", "bash", "zsh", "rc", "md", "csv", "ts", "kt", "java",
        "py", "js", "html", "css", "properties", "env", "toml"
    )
}
