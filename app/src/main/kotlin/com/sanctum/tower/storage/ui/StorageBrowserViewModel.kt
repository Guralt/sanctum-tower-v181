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
    val textPreview: TextPreviewPayload? = null
)

class StorageBrowserViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val appDataRootPath: String = runCatching {
        appContext.filesDir.parentFile?.canonicalPath ?: appContext.filesDir.absolutePath
    }.getOrDefault(appContext.filesDir.absolutePath)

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
            val isAppPrivate = isInsidePath(targetPath, appDataRootPath)
            val isExternal = isInsidePath(targetPath, externalRootPath) ||
                isInsidePath(targetPath, "/sdcard") ||
                isInsidePath(targetPath, "/storage/emulated")

            if (isAppPrivate) {
                val dir = File(targetPath)
                if (targetPath == veritasHomeDir.absolutePath || targetPath == neuralTransferDir.absolutePath) {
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
                    return@launch
                }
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
                val isDirTarget = if (directTarget.exists() && directTarget.isDirectory) {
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
        val direct = File(entry.fullPath)
        if (direct.exists() && direct.isFile && direct.canRead()) {
            return runCatching {
                direct.inputStream().use { input ->
                    val bytes = input.readBytes()
                    String(bytes, StandardCharsets.UTF_8)
                }
            }.getOrNull()
        }
        if (!HDaemon.isReady) return null
        val quoted = shellQuote(entry.fullPath)
        val res = HDaemon.execute("head -c $MAX_PREVIEW_BYTES $quoted", root = HDaemon.isRoot)
        return if (res.first == 0) res.second.orEmpty() else null
    }

    private fun resolveShareableFile(entry: StorageEntry): File? {
        val direct = File(entry.fullPath)
        val insideProviderPaths = isInsidePath(entry.fullPath, veritasHomeDir.absolutePath) ||
            isInsidePath(entry.fullPath, externalRootPath)
        if (insideProviderPaths && direct.exists() && direct.isFile && direct.canRead()) {
            return direct
        }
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

    private fun shellQuote(value: String): String =
        "'${value.replace("'", "'\"'\"'")}'"

    companion object {
        private const val MAX_PREVIEW_BYTES = 262_144
        private val LS_LINE_REGEX = Regex(
            "^([bcdlps-][rwxstST-]{9}[.+]?)\\s+\\d+\\s+(\\S+)\\s+(\\S+)\\s+(\\S+(?:,\\s*\\d+)?)\\s+(\\d{4}-\\d{2}-\\d{2})\\s+(\\d{2}:\\d{2}(?::\\d{2})?)\\s+(.+)$"
        )
    }
}
