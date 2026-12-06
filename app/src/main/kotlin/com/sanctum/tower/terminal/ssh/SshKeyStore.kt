package com.sanctum.tower.terminal.ssh

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File

object SshKeyStore {

    private const val KEYS_DIR_NAME = "ssh_keys"
    private const val KNOWN_HOSTS_FILE_NAME = "ssh_known_hosts"
    private const val MAX_KEY_BYTES = 256 * 1024 // 256 KB

    fun keysDir(context: Context): File =
        File(context.filesDir, KEYS_DIR_NAME).apply { mkdirs() }

    fun knownHostsFile(context: Context): File =
        File(context.filesDir, KNOWN_HOSTS_FILE_NAME).apply {
            parentFile?.mkdirs()
            if (!exists()) {
                createNewFile()
            }
        }

    fun resolveKeyFile(context: Context, keyFileName: String?): File? {
        if (keyFileName.isNullOrBlank()) return null
        val dir = keysDir(context)
        val candidate = File(dir, keyFileName)
        return runCatching {
            val dirCanonical = dir.canonicalFile
            val candidateCanonical = candidate.canonicalFile
            if (candidateCanonical.parentFile == dirCanonical && candidateCanonical.isFile) {
                candidateCanonical
            } else {
                null
            }
        }.getOrNull()
    }

    fun importPrivateKey(context: Context, sourceUri: Uri): Result<String> = runCatching {
        val rawDisplay = resolveDisplayName(context, sourceUri) ?: "private_key"
        val bytes = context.contentResolver.openInputStream(sourceUri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                total += read
                if (total > MAX_KEY_BYTES) {
                    throw IllegalArgumentException("Private key file is too large (max 256 KB)")
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: throw IllegalStateException("Unable to read selected key file")

        if (bytes.isEmpty()) {
            throw IllegalArgumentException("Selected key file is empty")
        }

        val dir = keysDir(context)
        val targetName = allocateUniqueFileName(dir, sanitizeFileName(rawDisplay))
        val targetFile = File(dir, targetName)
        targetFile.writeBytes(bytes)
        runCatching { targetFile.setReadable(false, false); targetFile.setReadable(true, true) }
        targetName
    }

    fun deleteKeyIfUnreferenced(
        context: Context,
        keyFileName: String?,
        remainingProfiles: List<SshProfile>
    ) {
        if (keyFileName.isNullOrBlank()) return
        if (remainingProfiles.any { it.authType == SshAuthType.KEY && it.keyFileName == keyFileName }) {
            return
        }
        resolveKeyFile(context, keyFileName)?.let { file ->
            runCatching { file.delete() }
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        var name: String? = null
        if (uri.scheme == "content") {
            runCatching {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx != -1) {
                            name = cursor.getString(idx)
                        }
                    }
                }
            }
        }
        return name ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.')
            .take(64)
        return cleaned.ifEmpty { "id_key" }
    }

    private fun allocateUniqueFileName(dir: File, preferred: String): String {
        if (!File(dir, preferred).exists()) return preferred
        val dotIdx = preferred.lastIndexOf('.')
        val stem = if (dotIdx > 0) preferred.substring(0, dotIdx) else preferred
        val ext = if (dotIdx > 0) preferred.substring(dotIdx) else ""
        var counter = 2
        while (true) {
            val candidate = "${stem}_$counter$ext"
            if (!File(dir, candidate).exists()) return candidate
            counter++
        }
    }
}
