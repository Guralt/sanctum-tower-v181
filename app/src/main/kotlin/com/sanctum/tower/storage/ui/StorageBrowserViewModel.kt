package com.sanctum.tower.storage.ui

import android.app.Application
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sanctum.tower.R
import com.sanctum.tower.storage.StorageFileActions
import com.sanctum.tower.terminal.SanctumTermuxConstants
import com.sanctum.tower.transfer.storage.TransferMediaStore
import com.sanctum.tower.utils.HDaemon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Locale

enum class StorageAccessMode {
    DIRECT_APP,
    SHIZUKU_SHELL,
    SHIZUKU_ROOT
}

data class StorageEntry(
    val name: String,
    val fullPath: String,
    val isDirectory: Boolean,
    val isSymlink: Boolean,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val permissions: String = "",
    val ownerGroup: String = "",
    val linkTarget: String? = null
)

data class TextPreviewPayload(
    val entry: StorageEntry,
    val content: String
)

data class StorageBrowserUiState(
    val currentPath: String = "",
    val veritasHomePath: String = "",
    val neuralTransferPath: String = "",
    val internalStoragePath: String = "/storage/emulated/0",
    val accessMode: StorageAccessMode = StorageAccessMode.DIRECT_APP,
    val isLoading: Boolean = false,
    val daemonRequired: Boolean = false,
    val entries: List<StorageEntry> = emptyList(),
    val errorMessage: String? = null,
    val textPreview: TextPreviewPayload? = null,
    val queuedCopyEntry: StorageEntry? = null,
    val pendingDeleteEntry: StorageEntry? = null,
    val isActionBusy: Boolean = false
)

class StorageBrowserViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val appFilesRoots: List<String> = buildSet {
        val rawFiles = appContext.filesDir
        add(normalizePath(rawFiles.absolutePath))
        runCatching { normalizePath(rawFiles.canonicalPath) }.getOrNull()?.let { add(it) }
        rawFiles.parentFile?.let { parent ->
            add(normalizePath(parent.absolutePath))
            runCatching { normalizePath(parent.canonicalPath) }.getOrNull()?.let { add(it) }
        }
        val pkg = appContext.packageName
        add("/data/user/0/$pkg")
        add("/data/data/$pkg")
    }.filter { it.isNotBlank() }

    private val veritasHomeDir: File = SanctumTermuxConstants.hostHomeDir(appContext)
    private val neuralTransferDir: File = File(veritasHomeDir, TransferMediaStore.RECEIVE_FOLDER_NAME)
    private val externalRootPath: String = runCatching {
        Environment.getExternalStorageDirectory()?.absolutePath ?: "/storage/emulated/0"
    }.getOrDefault("/storage/emulated/0")

    private val _uiState = MutableStateFlow(
        StorageBrowserUiState(
            currentPath = veritasHomeDir.absolutePath,
            veritasHomePath = veritasHomeDir.absolutePath,
            neuralTransferPath = neuralTransferDir.absolutePath,
            internalStoragePath = externalRootPath
        )
    )
    val uiState: StateFlow<StorageBrowserUiState> = _uiState.asStateFlow()

    private var initializedPath = false

    init {
        viewModelScope.launch {
            HDaemon.readinessVersion.collect {
                if (initializedPath) {
                    loadDirectory(_uiState.value.currentPath)
                }
            }
        }
    }

    fun initializeIfNeeded(initialPath: String?) {
        if (initializedPath) {
            if (!initialPath.isNullOrBlank() && initialPath != _uiState.value.currentPath) {
                loadDirectory(initialPath)
            }
            return
        }
        initializedPath = true
        val startPath = initialPath?.takeIf { it.isNotBlank() } ?: veritasHomeDir.absolutePath
        loadDirectory(startPath)
    }

    fun refresh() {
        loadDirectory(_uiState.value.currentPath)
    }

    fun navigateUp() {
        val current = normalizePath(_uiState.value.currentPath)
        if (current == "/") return
        val parent = File(current).parent ?: "/"
        loadDirectory(parent)
    }

    fun loadDirectory(rawPath: String) {
        val targetPath = normalizePath(rawPath)
        _uiState.update {
            it.copy(
                currentPath = targetPath,
                isLoading = true,
                errorMessage = null,
                daemonRequired = false
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            val isAppPrivate = isOwnFilesSubtree(targetPath)
            val isExternal = isInsidePath(targetPath, externalRootPath) ||
                isInsidePath(targetPath, "/sdcard") ||
                isInsidePath(targetPath, "/storage/emulated")

            if (isAppPrivate) {
                val dir = resolveOwnFilesTarget(targetPath)
                if (targetPath == normalizePath(veritasHomeDir.absolutePath) ||
                    targetPath == normalizePath(neuralTransferDir.absolutePath)
                ) {
                    if (!dir.exists()) dir.mkdirs()
                }
                val directEntries = listDirect(dir)
                if (directEntries != null) {
                    _uiState.update {
                        it.copy(
                            currentPath = targetPath,
                            accessMode = StorageAccessMode.DIRECT_APP,
                            isLoading = false,
                            daemonRequired = false,
                            entries = directEntries,
                            errorMessage = null
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            currentPath = targetPath,
                            accessMode = StorageAccessMode.DIRECT_APP,
                            isLoading = false,
                            daemonRequired = false,
                            entries = emptyList(),
                            errorMessage = appContext.getString(R.string.storage_browser_open_failed)
                        )
                    }
                }
                return@launch
            } else if (isExternal) {
                val dir = File(targetPath)
                val directEntries = listDirect(dir)
                if (directEntries != null) {
                    _uiState.update {
                        it.copy(
                            currentPath = targetPath,
                            accessMode = StorageAccessMode.DIRECT_APP,
                            isLoading = false,
                            daemonRequired = false,
                            entries = directEntries,
                            errorMessage = null
                        )
                    }
                    return@launch
                }
            }

            if (!HDaemon.isReady) {
                _uiState.update {
                    it.copy(
                        currentPath = targetPath,
                        accessMode = StorageAccessMode.SHIZUKU_SHELL,
                        isLoading = false,
                        daemonRequired = true,
                        entries = emptyList(),
                        errorMessage = null
                    )
                }
                return@launch
            }

            val rootMode = HDaemon.isRoot
            val result = listViaDaemon(targetPath, rootMode)
            if (result.first) {
                _uiState.update {
                    it.copy(
                        currentPath = targetPath,
                        accessMode = if (rootMode) StorageAccessMode.SHIZUKU_ROOT else StorageAccessMode.SHIZUKU_SHELL,
                        isLoading = false,
                        daemonRequired = false,
                        entries = result.second,
                        errorMessage = null
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        currentPath = targetPath,
                        accessMode = if (rootMode) StorageAccessMode.SHIZUKU_ROOT else StorageAccessMode.SHIZUKU_SHELL,
                        isLoading = false,
                        daemonRequired = false,
                        entries = emptyList(),
                        errorMessage = result.third ?: appContext.getString(R.string.storage_browser_open_failed)
                    )
                }
            }
        }
    }

    fun onEntryClicked(
        entry: StorageEntry,
        onOpenFile: (file: File, mimeType: String) -> Unit
    ) {
        if (entry.isDirectory) {
            loadDirectory(entry.fullPath)
            return
        }

        if (entry.isSymlink) {
            viewModelScope.launch(Dispatchers.IO) {
                val directTarget = File(entry.fullPath)
                val isDirTarget = if (isOwnFilesSubtree(entry.fullPath)) {
                    directTarget.exists() && directTarget.isDirectory
                } else if (directTarget.exists() && directTarget.isDirectory) {
                    true
                } else if (HDaemon.isReady) {
                    val quoted = shellQuote("${entry.fullPath}/")
                    HDaemon.execute("[ -d $quoted ]", root = HDaemon.isRoot).first == 0
                } else {
                    false
                }
                if (isDirTarget) {
                    loadDirectory(entry.fullPath)
                } else {
                    openEntryFile(entry, onOpenFile)
                }
            }
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            openEntryFile(entry, onOpenFile)
        }
    }

    fun queueCopy(entry: StorageEntry) {
        _uiState.update { it.copy(queuedCopyEntry = entry, errorMessage = null) }
    }

    fun clearQueuedCopy() {
        _uiState.update { it.copy(queuedCopyEntry = null) }
    }

    fun requestDelete(entry: StorageEntry) {
        _uiState.update { it.copy(pendingDeleteEntry = entry) }
    }

    fun dismissDelete() {
        _uiState.update { it.copy(pendingDeleteEntry = null) }
    }

    fun confirmDelete() {
        val target = _uiState.value.pendingDeleteEntry ?: return
        _uiState.update { it.copy(pendingDeleteEntry = null, isActionBusy = true, errorMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val ok = deleteEntryInternal(target)
            _uiState.update { state ->
                state.copy(
                    isActionBusy = false,
                    queuedCopyEntry = if (state.queuedCopyEntry?.fullPath == target.fullPath) null else state.queuedCopyEntry,
                    errorMessage = if (ok) null else appContext.getString(R.string.storage_browser_delete_failed)
                )
            }
            if (ok) {
                loadDirectory(_uiState.value.currentPath)
            }
        }
    }

    fun pasteQueuedCopyHere() {
        val source = _uiState.value.queuedCopyEntry ?: return
        val destDirPath = _uiState.value.currentPath
        _uiState.update { it.copy(isActionBusy = true, errorMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val ok = copyEntryInternal(source, destDirPath)
            _uiState.update {
                it.copy(
                    isActionBusy = false,
                    queuedCopyEntry = if (ok) null else it.queuedCopyEntry,
                    errorMessage = if (ok) null else appContext.getString(R.string.storage_browser_copy_failed)
                )
            }
            if (ok) {
                loadDirectory(destDirPath)
            }
        }
    }

    fun dismissTextPreview() {
        _uiState.update { it.copy(textPreview = null) }
    }

    fun openTextPreviewExternally(
        entry: StorageEntry,
        onOpenFile: (file: File, mimeType: String) -> Unit
    ) {
        _uiState.update { it.copy(textPreview = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val file = resolveShareableFile(entry)
            if (file != null) {
                launch(Dispatchers.Main) {
                    onOpenFile(file, StorageFileActions.guessMimeType(entry.name))
                }
            } else {
                _uiState.update {
                    it.copy(errorMessage = appContext.getString(R.string.storage_browser_open_failed))
                }
            }
        }
    }

    private fun openEntryFile(
        entry: StorageEntry,
        onOpenFile: (file: File, mimeType: String) -> Unit
    ) {
        val isApk = entry.name.endsWith(".apk", ignoreCase = true)
        if (!isApk && StorageFileActions.isLikelyTextFile(entry.name, entry.sizeBytes)) {
            val previewText = readTextFile(entry)
            if (previewText != null) {
                _uiState.update {
                    it.copy(textPreview = TextPreviewPayload(entry = entry, content = previewText))
                }
                return
            }
        }
        val shareable = resolveShareableFile(entry)
        if (shareable == null) {
            _uiState.update {
                it.copy(errorMessage = appContext.getString(R.string.storage_browser_open_failed))
            }
            return
        }
        viewModelScope.launch(Dispatchers.Main) {
            onOpenFile(shareable, StorageFileActions.guessMimeType(entry.name))
        }
    }

    private fun readTextFile(entry: StorageEntry): String? {
        val ownFiles = isOwnFilesSubtree(entry.fullPath)
        val direct = if (ownFiles) resolveOwnFilesTarget(entry.fullPath) else File(entry.fullPath)
        if (direct.exists() && direct.isFile && direct.canRead()) {
            return runCatching {
                direct.inputStream().use { input ->
                    val buf = ByteArray(MAX_PREVIEW_BYTES)
                    val read = input.read(buf)
                    if (read <= 0) "" else String(buf, 0, read, StandardCharsets.UTF_8)
                }
            }.getOrNull()
        }
        if (ownFiles || !HDaemon.isReady) return null
        val quoted = shellQuote(entry.fullPath)
        val res = HDaemon.execute("head -c $MAX_PREVIEW_BYTES $quoted", root = HDaemon.isRoot)
        return if (res.first == 0) res.second.orEmpty() else null
    }

    private fun resolveShareableFile(entry: StorageEntry): File? {
        val ownFiles = isOwnFilesSubtree(entry.fullPath)
        val direct = if (ownFiles) resolveOwnFilesTarget(entry.fullPath) else File(entry.fullPath)
        val insideProviderPaths = isInsidePath(entry.fullPath, veritasHomeDir.absolutePath) ||
            ownFiles ||
            isInsidePath(entry.fullPath, externalRootPath)
        if (insideProviderPaths && direct.exists() && direct.isFile && direct.canRead()) {
            return direct
        }
        if (ownFiles) return null
        val cacheDir = File(appContext.cacheDir, "storage_browser").apply {
            if (!exists()) mkdirs()
        }
        val safeName = TransferMediaStore.sanitizeFileName(entry.name)
        val stagedFile = File(cacheDir, safeName)
        if (direct.exists() && direct.isFile && direct.canRead()) {
            return runCatching {
                direct.copyTo(stagedFile, overwrite = true)
                stagedFile
            }.getOrNull()
        }
        if (!HDaemon.isReady) return null
        val srcQuoted = shellQuote(entry.fullPath)
        val dstQuoted = shellQuote(stagedFile.absolutePath)
        val res = HDaemon.execute(
            "cat $srcQuoted > $dstQuoted && chmod 0644 $dstQuoted",
            root = HDaemon.isRoot
        )
        return if (res.first == 0 && stagedFile.exists() && stagedFile.isFile) stagedFile else null
    }

    private fun deleteEntryInternal(entry: StorageEntry): Boolean {
        if (isOwnFilesSubtree(entry.fullPath)) {
            val target = resolveOwnFilesTarget(entry.fullPath)
            return runCatching { target.exists() && target.deleteRecursively() }.getOrDefault(false)
        }
        val direct = File(entry.fullPath)
        if (direct.exists() && direct.canWrite()) {
            if (runCatching { direct.deleteRecursively() }.getOrDefault(false)) {
                return true
            }
        }
        if (!HDaemon.isReady) return false
        val quoted = shellQuote(entry.fullPath)
        return HDaemon.execute("rm -rf $quoted", root = HDaemon.isRoot).first == 0
    }

    private fun copyEntryInternal(source: StorageEntry, destDirPath: String): Boolean {
        val srcOwn = isOwnFilesSubtree(source.fullPath)
        val dstOwn = isOwnFilesSubtree(destDirPath)
        val srcFile = if (srcOwn) resolveOwnFilesTarget(source.fullPath) else File(source.fullPath)
        val dstDir = if (dstOwn) resolveOwnFilesTarget(destDirPath) else File(destDirPath)

        if (dstOwn && !dstDir.exists()) {
            dstDir.mkdirs()
        }
        val destFile = resolveUniqueDestination(dstDir, source.name)

        // Direct in-process copy whenever source is readable and destination is writable by our UID.
        if (srcFile.exists() && srcFile.canRead() && dstDir.exists() && dstDir.canWrite()) {
            return runCatching {
                srcFile.copyRecursively(destFile, overwrite = false)
            }.getOrDefault(false)
        }

        // Cross-boundary or daemon-only paths require HDaemon.
        if (!HDaemon.isReady) return false
        val stagingRoot = appContext.externalCacheDir ?: return false
        if (!stagingRoot.exists()) stagingRoot.mkdirs()
        val stagingItem = File(stagingRoot, "copy_${System.currentTimeMillis()}_${TransferMediaStore.sanitizeFileName(source.name)}")

        return try {
            when {
                // App-private source -> daemon-only destination
                srcOwn && !dstOwn -> {
                    if (!srcFile.exists() || !srcFile.canRead()) return false
                    if (!runCatching { srcFile.copyRecursively(stagingItem, overwrite = true) }.getOrDefault(false)) {
                        return false
                    }
                    val stageQuoted = shellQuote(stagingItem.absolutePath)
                    val dstQuoted = shellQuote(destFile.absolutePath)
                    HDaemon.execute("cp -rf $stageQuoted $dstQuoted", root = HDaemon.isRoot).first == 0
                }
                // Daemon-only source -> app-private destination
                !srcOwn && dstOwn -> {
                    val srcQuoted = shellQuote(source.fullPath)
                    val stageQuoted = shellQuote(stagingItem.absolutePath)
                    val stagedRes = HDaemon.execute(
                        "cp -rf $srcQuoted $stageQuoted && chmod -R a+rX $stageQuoted",
                        root = HDaemon.isRoot
                    )
                    if (stagedRes.first != 0 || !stagingItem.exists()) return false
                    runCatching { stagingItem.copyRecursively(destFile, overwrite = false) }.getOrDefault(false)
                }
                // Both outside filesDir and unreadable/unwritable in-process
                else -> {
                    val srcQuoted = shellQuote(source.fullPath)
                    val dstQuoted = shellQuote(destFile.absolutePath)
                    HDaemon.execute("cp -rf $srcQuoted $dstQuoted", root = HDaemon.isRoot).first == 0
                }
            }
        } finally {
            runCatching { stagingItem.deleteRecursively() }
        }
    }

    private fun resolveUniqueDestination(dir: File, originalName: String): File {
        val candidate = File(dir, originalName)
        if (!candidate.exists()) return candidate
        val dot = originalName.lastIndexOf('.')
        val stem = if (dot > 0) originalName.substring(0, dot) else originalName
        val ext = if (dot > 0) originalName.substring(dot) else ""
        var index = 1
        while (index < 1000) {
            val next = File(dir, "${stem}_$index$ext")
            if (!next.exists()) return next
            index++
        }
        return File(dir, "${stem}_${System.currentTimeMillis()}$ext")
    }

    private fun listDirect(dir: File): List<StorageEntry>? {
        if (!dir.exists() || !dir.isDirectory) return null
        val children = dir.listFiles() ?: return null
        return children.map { child ->
            StorageEntry(
                name = child.name,
                fullPath = child.absolutePath,
                isDirectory = child.isDirectory,
                isSymlink = false,
                sizeBytes = if (child.isDirectory) 0L else child.length(),
                modifiedMs = child.lastModified(),
                permissions = buildDirectPermissions(child),
                ownerGroup = "",
                linkTarget = null
            )
        }.sortedWith(
            compareByDescending<StorageEntry> { it.isDirectory }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    private fun listViaDaemon(path: String, rootMode: Boolean): Triple<Boolean, List<StorageEntry>, String?> {
        val quoted = shellQuote(path)
        val res = HDaemon.execute("ls -la $quoted 2>&1", root = rootMode)
        val output = res.second.orEmpty()
        if (res.first != 0 && output.isBlank()) {
            return Triple(false, emptyList(), "Exit code ${res.first}")
        }
        val entries = parseLsOutput(path, output)
        if (entries == null) {
            val firstLine = output.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
            return Triple(false, emptyList(), firstLine ?: "Permission denied")
        }
        val sorted = entries.sortedWith(
            compareByDescending<StorageEntry> { it.isDirectory }
                .thenByDescending { it.isSymlink }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
        return Triple(true, sorted, null)
    }

    private fun parseLsOutput(parentPath: String, output: String): List<StorageEntry>? {
        val lines = output.lineSequence().map { it.trimEnd('\r') }.toList()
        if (lines.any { it.contains("Permission denied", ignoreCase = true) || it.contains("No such file", ignoreCase = true) } &&
            lines.none { LS_LINE_REGEX.matches(it) }
        ) {
            return null
        }
        val base = if (parentPath == "/") "" else parentPath.trimEnd('/')
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val list = ArrayList<StorageEntry>()

        for (line in lines) {
            val match = LS_LINE_REGEX.matchEntire(line) ?: continue
            val perms = match.groupValues[1]
            val owner = match.groupValues[2]
            val group = match.groupValues[3]
            val sizeToken = match.groupValues[4]
            val dateStr = match.groupValues[5]
            val timeStr = match.groupValues[6]
            val rawName = match.groupValues[7]

            val typeChar = perms.firstOrNull() ?: '-'
            val isDir = typeChar == 'd'
            val isLink = typeChar == 'l'
            val arrowIdx = if (isLink) rawName.indexOf(" -> ") else -1
            val name = if (arrowIdx >= 0) rawName.substring(0, arrowIdx) else rawName
            val linkTarget = if (arrowIdx >= 0) rawName.substring(arrowIdx + 4) else null

            if (name == "." || name == "..") continue

            val sizeBytes = sizeToken.toLongOrNull() ?: 0L
            val modMs = runCatching {
                dateFormat.parse("$dateStr $timeStr")?.time ?: 0L
            }.getOrDefault(0L)

            list.add(
                StorageEntry(
                    name = name,
                    fullPath = "$base/$name",
                    isDirectory = isDir,
                    isSymlink = isLink,
                    sizeBytes = if (isDir) 0L else sizeBytes,
                    modifiedMs = modMs,
                    permissions = perms,
                    ownerGroup = "$owner:$group",
                    linkTarget = linkTarget
                )
            )
        }
        return list
    }

    private fun buildDirectPermissions(file: File): String = buildString {
        append(if (file.isDirectory) 'd' else '-')
        append(if (file.canRead()) 'r' else '-')
        append(if (file.canWrite()) 'w' else '-')
        append(if (file.canExecute()) 'x' else '-')
    }

    private fun normalizePath(raw: String): String {
        val cleaned = raw.replace('\u0000', '/').trim()
        if (cleaned.isEmpty() || cleaned == "/") return "/"
        val noTrailing = cleaned.replace(Regex("/+"), "/").trimEnd('/')
        return noTrailing.ifEmpty { "/" }
    }

    private fun isInsidePath(targetPath: String, basePath: String): Boolean {
        val normTarget = normalizePath(targetPath)
        val normBase = normalizePath(basePath)
        return normTarget == normBase || normTarget.startsWith("$normBase/")
    }

    private fun isOwnFilesSubtree(rawPath: String): Boolean {
        val norm = normalizePath(rawPath)
        return appFilesRoots.any { root -> norm == root || norm.startsWith("$root/") }
    }

    private fun resolveOwnFilesTarget(rawPath: String): File {
        val direct = File(normalizePath(rawPath))
        if (direct.exists()) return direct
        val pkg = appContext.packageName
        val userPrefix = "/data/user/0/$pkg"
        val dataPrefix = "/data/data/$pkg"
        val alt = when {
            rawPath.startsWith(userPrefix) -> File(dataPrefix + rawPath.removePrefix(userPrefix))
            rawPath.startsWith(dataPrefix) -> File(userPrefix + rawPath.removePrefix(dataPrefix))
            else -> direct
        }
        return if (alt.exists()) alt else direct
    }

    private fun shellQuote(value: String): String =
        "'${value.replace("'", "'\"'\"'")}'"

    companion object {
        private const val MAX_PREVIEW_BYTES = 262_144
        private val LS_LINE_REGEX = Regex(
            "^([bcdlps-][rwxstST-]{9}[.+]?)\\s+\\d+\\s+(\\S+)\\s+(\\S+)\\s+(\\S+(?:,\\s*\\d+)?)\\s+(\\d{4}-\\d{2}-\\d{2})\\s+(\\d{2}:\\d{2}(?::\\d{2})?)\\s+(.+)$"
        )
    }
}
