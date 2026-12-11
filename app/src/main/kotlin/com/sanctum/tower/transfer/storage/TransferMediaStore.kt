package com.sanctum.tower.transfer.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.sanctum.tower.terminal.SanctumTermuxConstants
import com.sanctum.tower.terminal.filepicker.VeritasDocumentsProvider
import com.sanctum.tower.transfer.crypto.TransferIdentityManager
import com.sanctum.tower.transfer.model.PickedFileItem
import com.sanctum.tower.transfer.model.ReceivedTransferFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

interface IncomingFileSink : Closeable {
    val outputStream: OutputStream
    fun verifyOnDisk(expectedSize: Long, expectedSha256: String?): Boolean
    fun commit(): File
    fun abort()
}

class TransferMediaStore(private val context: Context) {

    fun receiveDirectory(createIfMissing: Boolean = false): File {
        val dir = File(SanctumTermuxConstants.hostHomeDir(context), RECEIVE_FOLDER_NAME)
        if (createIfMissing && !dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun resolvePickedFiles(uris: List<Uri>): List<PickedFileItem> {
        val resolver = context.contentResolver
        val result = ArrayList<PickedFileItem>(uris.size)
        val seen = HashSet<Uri>()
        for (uri in uris) {
            if (!seen.add(uri)) continue
            var displayName: String? = null
            var sizeBytes = -1L
            runCatching {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx)
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            sizeBytes = cursor.getLong(sizeIdx)
                        }
                    }
                }
            }
            if (sizeBytes < 0L) {
                sizeBytes = runCatching {
                    resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                }.getOrDefault(-1L)
            }
            if (sizeBytes < 0L) continue
            val cleanName = sanitizeFileName(
                displayName
                    ?: uri.lastPathSegment?.substringAfterLast('/')
                    ?: "file_${result.size + 1}"
            )
            val mimeType = resolver.getType(uri)?.takeIf { it.isNotBlank() }
                ?: guessMimeType(cleanName)
            result.add(
                PickedFileItem(
                    id = UUID.randomUUID().toString(),
                    uri = uri,
                    fileName = cleanName,
                    sizeBytes = sizeBytes,
                    mimeType = mimeType
                )
            )
        }
        return result
    }

    suspend fun computeSha256(uri: Uri): String? {
        val input = context.contentResolver.openInputStream(uri) ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        input.use { stream ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = stream.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
            }
        }
        return TransferIdentityManager.bytesToHex(digest.digest())
    }

    fun openIncomingTarget(fileName: String, @Suppress("UNUSED_PARAMETER") mimeType: String): IncomingFileSink {
        val targetDir = receiveDirectory(createIfMissing = true)
        if (!targetDir.isDirectory) {
            throw IOException("Unable to create Veritas NeuralTransfer directory: ${targetDir.absolutePath}")
        }
        val safeName = sanitizeFileName(fileName)
        val partToken = UUID.randomUUID().toString().replace("-", "").take(8)
        val partFile = File(targetDir, ".$safeName.$partToken.part")
        val stream = FileOutputStream(partFile)

        return object : IncomingFileSink {
            override val outputStream: OutputStream = stream
            private var closed = false
            private var finalized = false

            override fun verifyOnDisk(expectedSize: Long, expectedSha256: String?): Boolean {
                runCatching { stream.flush() }
                runCatching { stream.fd.sync() }
                close()
                if (!partFile.exists()) return false
                if (expectedSize >= 0L && partFile.length() != expectedSize) {
                    return false
                }
                if (!expectedSha256.isNullOrBlank()) {
                    val onDiskSha = computeFileSha256(partFile) ?: return false
                    if (!onDiskSha.equals(expectedSha256, ignoreCase = true)) {
                        return false
                    }
                }
                return true
            }

            override fun commit(): File {
                if (finalized) return File(targetDir, safeName)
                finalized = true
                runCatching { stream.flush() }
                runCatching { stream.fd.sync() }
                close()
                if (!partFile.exists()) {
                    throw IOException("Staged file missing before commit: $safeName")
                }
                val destFile = allocateUniqueFile(targetDir, safeName)
                if (!partFile.renameTo(destFile)) {
                    FileInputStream(partFile).use { input ->
                        FileOutputStream(destFile).use { out ->
                            input.copyTo(out)
                            out.flush()
                            runCatching { out.fd.sync() }
                        }
                    }
                    partFile.delete()
                }
                notifyVeritasDocumentsProvider()
                return destFile
            }

            override fun abort() {
                if (finalized) return
                finalized = true
                close()
                runCatching { partFile.delete() }
            }

            override fun close() {
                if (!closed) {
                    closed = true
                    runCatching { stream.close() }
                }
            }
        }
    }

    fun listReceivedFiles(): List<ReceivedTransferFile> {
        val dir = receiveDirectory(createIfMissing = false)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val entries = dir.listFiles() ?: return emptyList()
        return entries
            .asSequence()
            .filter { file ->
                file.isFile &&
                    !file.name.endsWith(".part") &&
                    !file.name.startsWith('.')
            }
            .sortedByDescending { it.lastModified() }
            .map { file ->
                ReceivedTransferFile(
                    name = file.name,
                    path = file.absolutePath,
                    sizeBytes = file.length(),
                    lastModifiedMs = file.lastModified(),
                    mimeType = guessMimeType(file.name),
                    isApk = file.name.endsWith(".apk", ignoreCase = true)
                )
            }
            .toList()
    }

    private fun computeFileSha256(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
            }
        }
        TransferIdentityManager.bytesToHex(digest.digest())
    }.getOrNull()

    private fun notifyVeritasDocumentsProvider() {
        runCatching {
            val authority = "${context.packageName}.documents"
            val rootUri = DocumentsContract.buildChildDocumentsUri(authority, VeritasDocumentsProvider.ROOT_ID)
            val folderUri = DocumentsContract.buildChildDocumentsUri(
                authority,
                "${VeritasDocumentsProvider.ROOT_ID}/$RECEIVE_FOLDER_NAME"
            )
            context.contentResolver.notifyChange(rootUri, null)
            context.contentResolver.notifyChange(folderUri, null)
        }
    }

    private fun allocateUniqueFile(dir: File, safeName: String): File {
        var candidate = File(dir, safeName)
        if (!candidate.exists()) return candidate
        val dotIdx = safeName.lastIndexOf('.')
        val base = if (dotIdx > 0) safeName.substring(0, dotIdx) else safeName
        val ext = if (dotIdx > 0) safeName.substring(dotIdx) else ""
        var counter = 1
        while (candidate.exists() && counter < 10_000) {
            candidate = File(dir, "$base ($counter)$ext")
            counter++
        }
        return candidate
    }

    companion object {
        const val RECEIVE_FOLDER_NAME = "NeuralTransfer"

        fun sanitizeFileName(raw: String): String {
            val leaf = raw.replace('\\', '/').substringAfterLast('/')
            val cleaned = leaf
                .replace(Regex("[\\x00-\\x1F\\x7F<>:\"|?*]"), "_")
                .trim()
                .trimStart('.')
            return cleaned.ifEmpty { "unnamed_file" }
        }

        fun guessMimeType(fileName: String): String {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            if (ext.isNotEmpty()) {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
            }
            return "application/octet-stream"
        }
    }
}
