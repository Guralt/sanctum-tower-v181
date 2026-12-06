package com.sanctum.tower.ui.terminal

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpProgressMonitor
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import com.sanctum.tower.terminal.ssh.SftpConnectResult
import com.sanctum.tower.terminal.ssh.SftpFileItem
import com.sanctum.tower.terminal.ssh.SshConnectCancellation
import com.sanctum.tower.terminal.ssh.SshConnectionManager
import com.sanctum.tower.terminal.ssh.SshHostKeyPrompt
import com.sanctum.tower.terminal.ssh.SshProfile
import com.sanctum.tower.terminal.ssh.SshTextPrompt
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.vpn.ui.GlassCard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class SftpBrowserActivity : ComponentActivity() {

    private var activeCancellation: SshConnectCancellation? = null
    private var pendingHostKeyDecision: CompletableDeferred<Boolean>? = null
    private var pendingSecretInput: CompletableDeferred<String?>? = null

    private var activeSession: Session? = null
    private var activeChannel: ChannelSftp? = null
    private val activeTransferCancelled = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID)
        val profile = HailData.getSshProfiles().firstOrNull { it.id == profileId }

        setContent {
            AppTheme(darkTheme = true) {
                if (profile == null) {
                    MissingProfileScreen { finish() }
                } else {
                    SftpBrowserScreen(profile)
                }
            }
        }
    }

    override fun onDestroy() {
        pendingHostKeyDecision?.complete(false)
        pendingHostKeyDecision = null
        pendingSecretInput?.complete(null)
        pendingSecretInput = null
        activeCancellation?.cancel()
        activeCancellation = null
        activeTransferCancelled.set(true)
        disconnectSession()
        super.onDestroy()
    }

    private fun disconnectSession() {
        val ch = activeChannel
        val sess = activeSession
        activeChannel = null
        activeSession = null
        if (ch != null || sess != null) {
            Thread {
                runCatching { ch?.disconnect() }
                runCatching { sess?.disconnect() }
            }.start()
        }
    }

    @Composable
    private fun MissingProfileScreen(onDismiss: () -> Unit) {
        val colors = SanctumTheme.colors
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background),
            containerColor = colors.background
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                GlassCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = stringResource(R.string.ssh_error_missing_key),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.dangerText
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Button(
                            onClick = onDismiss,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.onAccent
                            )
                        ) {
                            Text(stringResource(android.R.string.ok))
                        }
                    }
                }
            }
        }
    }

    private data class ActiveTransferState(
        val isDownload: Boolean,
        val fileName: String,
        val transferredBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val percent: Int = 0
    )

    private data class PendingUploadInfo(
        val uri: Uri,
        val fileName: String,
        val fileSize: Long
    )

    @Composable
    private fun SftpBrowserScreen(profile: SshProfile) {
        val context = LocalContext.current
        val colors = SanctumTheme.colors
        val scope = rememberCoroutineScope()

        var isConnected by remember { mutableStateOf(false) }
        var isConnecting by remember { mutableStateOf(false) }
        var isLoadingListing by remember { mutableStateOf(false) }
        var currentPath by remember { mutableStateOf("") }
        var homePath by remember { mutableStateOf("") }
        var items by remember { mutableStateOf<List<SftpFileItem>>(emptyList()) }

        var hostKeyPrompt by remember { mutableStateOf<SshHostKeyPrompt?>(null) }
        var secretPrompt by remember { mutableStateOf<SshTextPrompt?>(null) }

        var errorBanner by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // message to isHostKeyChanged
        var successBanner by remember { mutableStateOf<String?>(null) }

        var activeTransfer by remember { mutableStateOf<ActiveTransferState?>(null) }
        var pendingDownloadFile by remember { mutableStateOf<SftpFileItem?>(null) }
        var pendingOverwriteUpload by remember { mutableStateOf<PendingUploadInfo?>(null) }

        var showNewFolderDialog by remember { mutableStateOf(false) }
        var renameTarget by remember { mutableStateOf<SftpFileItem?>(null) }
        var deleteTarget by remember { mutableStateOf<SftpFileItem?>(null) }

        fun loadListing(sftp: ChannelSftp, path: String? = null) {
            scope.launch {
                isLoadingListing = true
                errorBanner = null
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        if (!path.isNullOrBlank()) {
                            sftp.cd(path)
                        }
                        val pwd = sftp.pwd()
                        val rawList = sftp.ls(".")
                        val parsed = mutableListOf<SftpFileItem>()
                        for (raw in rawList) {
                            val entry = raw as? ChannelSftp.LsEntry ?: continue
                            val name = entry.filename
                            if (name == "." || name == "..") continue
                            val attrs = entry.attrs
                            val fullPath = if (pwd.endsWith("/")) "$pwd$name" else "$pwd/$name"
                            parsed.add(
                                SftpFileItem(
                                    name = name,
                                    path = fullPath,
                                    isDirectory = attrs.isDir,
                                    isSymlink = attrs.isLink,
                                    size = attrs.size,
                                    permissions = attrs.permissionsString.orEmpty(),
                                    modifiedTimeEpochSec = attrs.mTime.toLong()
                                )
                            )
                        }
                        val sorted = parsed.sortedWith(
                            compareBy<SftpFileItem> { !it.isDirectory }
                                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                        )
                        pwd to sorted
                    }
                }
                isLoadingListing = false
                result.onSuccess { (pwd, list) ->
                    currentPath = pwd
                    items = list
                }.onFailure { err ->
                    val isConnLost = !sftp.isConnected || activeSession?.isConnected != true
                    if (isConnLost) {
                        isConnected = false
                        disconnectSession()
                        errorBanner = context.getString(R.string.sftp_connection_dropped) to false
                    } else {
                        errorBanner = context.getString(
                            R.string.sftp_cd_failed,
                            err.message ?: err.javaClass.simpleName
                        ) to false
                    }
                }
            }
        }

        fun startConnect() {
            if (isConnecting) return
            errorBanner = null
            isConnecting = true
            val cancellation = SshConnectCancellation()
            activeCancellation = cancellation

            scope.launch {
                val result = SshConnectionManager.openSftp(
                    context = context,
                    profile = profile,
                    cancellation = cancellation,
                    onVerifyHostKey = { prompt ->
                        val deferred = CompletableDeferred<Boolean>()
                        withContext(Dispatchers.Main) {
                            pendingHostKeyDecision = deferred
                            hostKeyPrompt = prompt
                        }
                        try {
                            deferred.await()
                        } finally {
                            withContext(Dispatchers.Main) {
                                if (pendingHostKeyDecision === deferred) {
                                    pendingHostKeyDecision = null
                                    hostKeyPrompt = null
                                }
                            }
                        }
                    },
                    onPromptSecret = { prompt ->
                        val deferred = CompletableDeferred<String?>()
                        withContext(Dispatchers.Main) {
                            pendingSecretInput = deferred
                            secretPrompt = prompt
                        }
                        try {
                            deferred.await()
                        } finally {
                            withContext(Dispatchers.Main) {
                                if (pendingSecretInput === deferred) {
                                    pendingSecretInput = null
                                    secretPrompt = null
                                }
                            }
                        }
                    }
                )

                if (activeCancellation === cancellation) {
                    activeCancellation = null
                }
                isConnecting = false
                hostKeyPrompt = null
                secretPrompt = null

                when (result) {
                    is SftpConnectResult.Connected -> {
                        activeSession = result.session
                        activeChannel = result.channel
                        isConnected = true
                        val initialPwd = withContext(Dispatchers.IO) {
                            runCatching { result.channel.pwd() }.getOrDefault("")
                        }
                        homePath = initialPwd
                        currentPath = initialPwd
                        loadListing(result.channel, initialPwd)
                    }
                    is SftpConnectResult.Cancelled -> {
                        isConnected = false
                    }
                    is SftpConnectResult.Failed -> {
                        isConnected = false
                        errorBanner = result.message to result.isHostKeyChanged
                    }
                }
            }
        }

        fun cancelActiveConnection() {
            pendingHostKeyDecision?.complete(false)
            pendingHostKeyDecision = null
            pendingSecretInput?.complete(null)
            pendingSecretInput = null
            hostKeyPrompt = null
            secretPrompt = null
            activeCancellation?.cancel()
            activeCancellation = null
            isConnecting = false
        }

        fun deleteRecursive(sftp: ChannelSftp, path: String, isDir: Boolean) {
            if (isDir) {
                val rawEntries = sftp.ls(path)
                for (raw in rawEntries) {
                    val entry = raw as? ChannelSftp.LsEntry ?: continue
                    val fn = entry.filename
                    if (fn == "." || fn == "..") continue
                    val child = if (path.endsWith("/")) "$path$fn" else "$path/$fn"
                    deleteRecursive(sftp, child, entry.attrs.isDir)
                }
                sftp.rmdir(path)
            } else {
                sftp.rm(path)
            }
        }

        fun performDelete(item: SftpFileItem) {
            val sftp = activeChannel ?: return
            scope.launch {
                isLoadingListing = true
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        deleteRecursive(sftp, item.path, item.isDirectory)
                    }
                }
                isLoadingListing = false
                result.onSuccess {
                    loadListing(sftp)
                }.onFailure { err ->
                    val isConnLost = !sftp.isConnected || activeSession?.isConnected != true
                    if (isConnLost) {
                        isConnected = false
                        disconnectSession()
                        errorBanner = context.getString(R.string.sftp_connection_dropped) to false
                    } else {
                        errorBanner = context.getString(
                            R.string.sftp_delete_failed,
                            err.message ?: err.javaClass.simpleName
                        ) to false
                    }
                }
            }
        }

        fun performRename(item: SftpFileItem, newName: String) {
            val sftp = activeChannel ?: return
            val trimmed = newName.trim()
            if (trimmed.isEmpty() || trimmed == item.name) return
            scope.launch {
                isLoadingListing = true
                val parent = item.path.substringBeforeLast('/', "")
                val newPath = if (parent.isEmpty()) trimmed else "$parent/$trimmed"
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        sftp.rename(item.path, newPath)
                    }
                }
                isLoadingListing = false
                result.onSuccess {
                    loadListing(sftp)
                }.onFailure { err ->
                    val isConnLost = !sftp.isConnected || activeSession?.isConnected != true
                    if (isConnLost) {
                        isConnected = false
                        disconnectSession()
                        errorBanner = context.getString(R.string.sftp_connection_dropped) to false
                    } else {
                        errorBanner = context.getString(
                            R.string.sftp_rename_failed,
                            err.message ?: err.javaClass.simpleName
                        ) to false
                    }
                }
            }
        }

        fun performMkdir(folderName: String) {
            val sftp = activeChannel ?: return
            val trimmed = folderName.trim()
            if (trimmed.isEmpty()) return
            scope.launch {
                isLoadingListing = true
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        sftp.mkdir(trimmed)
                    }
                }
                isLoadingListing = false
                result.onSuccess {
                    loadListing(sftp)
                }.onFailure { err ->
                    val isConnLost = !sftp.isConnected || activeSession?.isConnected != true
                    if (isConnLost) {
                        isConnected = false
                        disconnectSession()
                        errorBanner = context.getString(R.string.sftp_connection_dropped) to false
                    } else {
                        errorBanner = context.getString(
                            R.string.sftp_mkdir_failed,
                            err.message ?: err.javaClass.simpleName
                        ) to false
                    }
                }
            }
        }

        fun executeUpload(uploadInfo: PendingUploadInfo) {
            val sftp = activeChannel ?: return
            activeTransferCancelled.set(false)
            activeTransfer = ActiveTransferState(
                isDownload = false,
                fileName = uploadInfo.fileName,
                totalBytes = uploadInfo.fileSize
            )

            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uploadInfo.uri)?.use { stream ->
                            val remoteDest = if (currentPath.endsWith("/")) {
                                "$currentPath${uploadInfo.fileName}"
                            } else {
                                "$currentPath/${uploadInfo.fileName}"
                            }
                            var totalTransferred = 0L
                            val monitor = object : SftpProgressMonitor {
                                override fun init(op: Int, src: String?, dest: String?, max: Long) {
                                    totalTransferred = 0L
                                }

                                override fun count(count: Long): Boolean {
                                    if (activeTransferCancelled.get()) return false
                                    totalTransferred += count
                                    val pct = if (uploadInfo.fileSize > 0) {
                                        ((totalTransferred * 100) / uploadInfo.fileSize).toInt().coerceIn(0, 100)
                                    } else -1
                                    activeTransfer = ActiveTransferState(
                                        isDownload = false,
                                        fileName = uploadInfo.fileName,
                                        transferredBytes = totalTransferred,
                                        totalBytes = uploadInfo.fileSize,
                                        percent = pct
                                    )
                                    return true
                                }

                                override fun end() = Unit
                            }
                            sftp.put(stream, remoteDest, monitor, ChannelSftp.OVERWRITE)
                        } ?: throw IllegalStateException("Could not open input stream")
                    }
                }

                activeTransfer = null
                result.onSuccess {
                    if (activeTransferCancelled.get()) {
                        errorBanner = context.getString(R.string.sftp_transfer_cancelled) to false
                    } else {
                        successBanner = context.getString(R.string.sftp_transfer_success_upload, uploadInfo.fileName)
                        loadListing(sftp)
                    }
                }.onFailure { err ->
                    if (activeTransferCancelled.get()) {
                        errorBanner = context.getString(R.string.sftp_transfer_cancelled) to false
                    } else {
                        val isConnLost = !sftp.isConnected || activeSession?.isConnected != true
                        if (isConnLost) {
                            isConnected = false
                            disconnectSession()
                            errorBanner = context.getString(R.string.sftp_connection_dropped) to false
                        } else {
                            errorBanner = context.getString(
                                R.string.sftp_transfer_failed,
                                err.message ?: err.javaClass.simpleName
                            ) to false
                        }
                    }
                }
            }
        }

        fun executeDownload(remoteItem: SftpFileItem, targetUri: Uri) {
            val sftp = activeChannel ?: return
            activeTransferCancelled.set(false)
            activeTransfer = ActiveTransferState(
                isDownload = true,
                fileName = remoteItem.name,
                totalBytes = remoteItem.size
            )

            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(targetUri)?.use { stream ->
                            var totalTransferred = 0L
                            val monitor = object : SftpProgressMonitor {
                                override fun init(op: Int, src: String?, dest: String?, max: Long) {
                                    totalTransferred = 0L
                                }

                                override fun count(count: Long): Boolean {
                                    if (activeTransferCancelled.get()) return false
                                    totalTransferred += count
                                    val pct = if (remoteItem.size > 0) {
                                        ((totalTransferred * 100) / remoteItem.size).toInt().coerceIn(0, 100)
                                    } else -1
                                    activeTransfer = ActiveTransferState(
                                        isDownload = true,
                                        fileName = remoteItem.name,
                                        transferredBytes = totalTransferred,
                                        totalBytes = remoteItem.size,
                                        percent = pct
                                    )
                                    return true
                                }

                                override fun end() = Unit
                            }
                            sftp.get(remoteItem.path, stream, monitor)
                        } ?: throw IllegalStateException("Could not open destination stream")
                    }
                }

                activeTransfer = null
                result.onSuccess {
                    if (activeTransferCancelled.get()) {
                        errorBanner = context.getString(R.string.sftp_transfer_cancelled) to false
                    } else {
                        successBanner = context.getString(R.string.sftp_transfer_success_download, remoteItem.name)
                    }
                }.onFailure { err ->
                    if (activeTransferCancelled.get()) {
                        errorBanner = context.getString(R.string.sftp_transfer_cancelled) to false
                    } else {
                        val isConnLost = !sftp.isConnected || activeSession?.isConnected != true
                        if (isConnLost) {
                            isConnected = false
                            disconnectSession()
                            errorBanner = context.getString(R.string.sftp_connection_dropped) to false
                        } else {
                            errorBanner = context.getString(
                                R.string.sftp_transfer_failed,
                                err.message ?: err.javaClass.simpleName
                            ) to false
                        }
                    }
                }
            }
        }

        // File download destination picker
        val createDocumentLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("*/*")
        ) { uri ->
            val pending = pendingDownloadFile
            pendingDownloadFile = null
            if (uri != null && pending != null) {
                executeDownload(pending, uri)
            }
        }

        // File upload picker
        val openDocumentLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val (name, size) = queryFileInfo(context, uri)
            val uploadInfo = PendingUploadInfo(uri, name, size)
            if (items.any { it.name == name }) {
                pendingOverwriteUpload = uploadInfo
            } else {
                executeUpload(uploadInfo)
            }
        }

        // Auto dismiss success banner after 3.5s
        LaunchedEffect(successBanner) {
            if (successBanner != null) {
                delay(3500)
                successBanner = null
            }
        }

        // Auto-connect on enter
        LaunchedEffect(profile.id) {
            if (!isConnected && !isConnecting) {
                startConnect()
            }
        }

        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background),
            containerColor = colors.background,
            topBar = {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.glassPanel
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { finish() }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.termux_sessions_dismiss_cd),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.sftp_browser_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${profile.name} · ${profile.displayEndpoint()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (isConnected) {
                            IconButton(
                                onClick = {
                                    val sftp = activeChannel
                                    if (sftp != null && currentPath != "/" && currentPath.isNotEmpty()) {
                                        loadListing(sftp, "..")
                                    }
                                },
                                enabled = currentPath != "/" && currentPath.isNotEmpty() && !isLoadingListing
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ArrowUpward,
                                    contentDescription = stringResource(R.string.sftp_action_up),
                                    tint = if (currentPath != "/" && currentPath.isNotEmpty()) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                                    }
                                )
                            }
                            IconButton(
                                onClick = {
                                    val sftp = activeChannel
                                    if (sftp != null && homePath.isNotEmpty()) {
                                        loadListing(sftp, homePath)
                                    }
                                },
                                enabled = !isLoadingListing
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Home,
                                    contentDescription = stringResource(R.string.sftp_action_home),
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            IconButton(
                                onClick = {
                                    val sftp = activeChannel
                                    if (sftp != null) {
                                        loadListing(sftp)
                                    }
                                },
                                enabled = !isLoadingListing
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = stringResource(R.string.sftp_action_refresh),
                                    tint = colors.accent
                                )
                            }
                            IconButton(
                                onClick = { showNewFolderDialog = true },
                                enabled = !isLoadingListing
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CreateNewFolder,
                                    contentDescription = stringResource(R.string.sftp_action_new_folder),
                                    tint = colors.accent
                                )
                            }
                            IconButton(
                                onClick = { openDocumentLauncher.launch(arrayOf("*/*")) },
                                enabled = !isLoadingListing && activeTransfer == null
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.FileUpload,
                                    contentDescription = stringResource(R.string.sftp_action_upload),
                                    tint = colors.accent
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
            ) {
                // Path & status bar
                if (isConnected) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = colors.glassPanel.copy(alpha = 0.6f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = currentPath.ifEmpty { "/" },
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.sftp_item_count, items.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (isLoadingListing) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = colors.accent,
                            trackColor = colors.glassBorder
                        )
                    }
                }

                // Error Banner
                errorBanner?.let { (msg, isHostKeyChanged) ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.dangerBg)
                            .border(1.dp, colors.danger, RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ErrorOutline,
                                contentDescription = null,
                                tint = colors.danger,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isHostKeyChanged) {
                                        stringResource(R.string.ssh_host_key_changed_title)
                                    } else {
                                        stringResource(R.string.ssh_error_banner_title)
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.dangerText
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            IconButton(
                                onClick = { errorBanner = null },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.termux_sessions_dismiss_cd),
                                    tint = colors.dangerText,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                // Success Banner
                successBanner?.let { msg ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.chipBg)
                            .border(1.dp, colors.accent, RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { successBanner = null },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.termux_sessions_dismiss_cd),
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                // Main content
                if (!isConnected && !isConnecting) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        GlassCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(36.dp)
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = stringResource(R.string.sftp_connection_dropped),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                Button(
                                    onClick = { startConnect() },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.accent,
                                        contentColor = colors.onAccent
                                    )
                                ) {
                                    Text(stringResource(R.string.sftp_action_reconnect))
                                }
                            }
                        }
                    }
                } else if (isConnected && items.isEmpty() && !isLoadingListing) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        GlassCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.FolderOpen,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(36.dp)
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = stringResource(R.string.sftp_empty_folder),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = stringResource(R.string.sftp_empty_folder_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(items, key = { it.path }) { item ->
                            var itemMenuExpanded by remember { mutableStateOf(false) }

                            GlassCard(
                                modifier = Modifier.clickable {
                                    if (item.isDirectory) {
                                        val sftp = activeChannel
                                        if (sftp != null) {
                                            loadListing(sftp, item.path)
                                        }
                                    } else {
                                        itemMenuExpanded = true
                                    }
                                }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = when {
                                            item.isDirectory -> Icons.Outlined.Folder
                                            item.isSymlink -> Icons.Outlined.Link
                                            else -> Icons.Outlined.InsertDriveFile
                                        },
                                        contentDescription = null,
                                        tint = if (item.isDirectory) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = if (item.isDirectory) FontWeight.SemiBold else FontWeight.Normal,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        val details = buildString {
                                            if (!item.isDirectory) {
                                                append(item.displaySize())
                                                append("  •  ")
                                            }
                                            if (item.permissions.isNotEmpty()) {
                                                append(item.permissions)
                                                append("  •  ")
                                            }
                                            append(item.displayModifiedTime())
                                        }
                                        Text(
                                            text = details,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    if (!item.isDirectory) {
                                        IconButton(
                                            onClick = {
                                                pendingDownloadFile = item
                                                createDocumentLauncher.launch(item.name)
                                            },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.FileDownload,
                                                contentDescription = stringResource(R.string.sftp_action_download),
                                                tint = colors.accent,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }

                                    Box {
                                        IconButton(
                                            onClick = { itemMenuExpanded = true },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.MoreVert,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = itemMenuExpanded,
                                            onDismissRequest = { itemMenuExpanded = false },
                                            containerColor = colors.glassDialog
                                        ) {
                                            if (item.isDirectory) {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.sftp_action_open)) },
                                                    leadingIcon = {
                                                        Icon(Icons.Outlined.FolderOpen, contentDescription = null)
                                                    },
                                                    onClick = {
                                                        itemMenuExpanded = false
                                                        val sftp = activeChannel
                                                        if (sftp != null) {
                                                            loadListing(sftp, item.path)
                                                        }
                                                    }
                                                )
                                            } else {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.sftp_action_download)) },
                                                    leadingIcon = {
                                                        Icon(Icons.Outlined.FileDownload, contentDescription = null, tint = colors.accent)
                                                    },
                                                    onClick = {
                                                        itemMenuExpanded = false
                                                        pendingDownloadFile = item
                                                        createDocumentLauncher.launch(item.name)
                                                    }
                                                )
                                            }
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.sftp_action_rename)) },
                                                leadingIcon = {
                                                    Icon(Icons.Outlined.Edit, contentDescription = null)
                                                },
                                                onClick = {
                                                    itemMenuExpanded = false
                                                    renameTarget = item
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = stringResource(R.string.sftp_action_delete),
                                                        color = colors.dangerText
                                                    )
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Outlined.DeleteOutline,
                                                        contentDescription = null,
                                                        tint = colors.dangerText
                                                    )
                                                },
                                                onClick = {
                                                    itemMenuExpanded = false
                                                    deleteTarget = item
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Connecting Progress Dialog
        if (isConnecting && hostKeyPrompt == null && secretPrompt == null) {
            AlertDialog(
                onDismissRequest = { cancelActiveConnection() },
                properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
                containerColor = colors.glassDialog,
                title = { Text(stringResource(R.string.ssh_connecting_title)) },
                text = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.5.dp,
                            color = colors.accent
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = stringResource(
                                R.string.sftp_connecting_message,
                                profile.name,
                                profile.displayEndpoint()
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { cancelActiveConnection() }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }

        // Unknown host key verification dialog
        hostKeyPrompt?.let { prompt ->
            AlertDialog(
                onDismissRequest = {
                    val deferred = pendingHostKeyDecision
                    pendingHostKeyDecision = null
                    hostKeyPrompt = null
                    deferred?.complete(false)
                },
                properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
                containerColor = colors.glassDialog,
                title = { Text(stringResource(R.string.ssh_host_key_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.ssh_host_key_message, prompt.host),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.chipBg)
                                .border(1.dp, colors.glassBorder, RoundedCornerShape(10.dp))
                                .padding(10.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "${stringResource(R.string.ssh_host_key_host_label)}: ${prompt.host}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${stringResource(R.string.ssh_host_key_type_label)}: ${prompt.keyType}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.ssh_host_key_fingerprint_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.accent
                                )
                                Text(
                                    text = prompt.fingerprintSha256,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val deferred = pendingHostKeyDecision
                            pendingHostKeyDecision = null
                            hostKeyPrompt = null
                            deferred?.complete(true)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        )
                    ) {
                        Text(stringResource(R.string.ssh_accept))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            val deferred = pendingHostKeyDecision
                            pendingHostKeyDecision = null
                            hostKeyPrompt = null
                            deferred?.complete(false)
                        }
                    ) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }

        // Secret / Passphrase Prompt Dialog
        secretPrompt?.let { prompt ->
            var secretValue by remember(prompt) { mutableStateOf("") }
            var secretVisible by remember(prompt) { mutableStateOf(!prompt.isMasked) }
            AlertDialog(
                onDismissRequest = {
                    val deferred = pendingSecretInput
                    pendingSecretInput = null
                    secretPrompt = null
                    deferred?.complete(null)
                },
                properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
                containerColor = colors.glassDialog,
                title = { Text(prompt.title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = prompt.message,
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            value = secretValue,
                            onValueChange = { secretValue = it },
                            singleLine = true,
                            visualTransformation = if (secretVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                if (prompt.isMasked) {
                                    IconButton(onClick = { secretVisible = !secretVisible }) {
                                        Icon(
                                            imageVector = if (secretVisible) {
                                                Icons.Outlined.VisibilityOff
                                            } else {
                                                Icons.Outlined.Visibility
                                            },
                                            contentDescription = null
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val deferred = pendingSecretInput
                            pendingSecretInput = null
                            secretPrompt = null
                            deferred?.complete(secretValue)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        )
                    ) {
                        Text(stringResource(R.string.ssh_connect))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            val deferred = pendingSecretInput
                            pendingSecretInput = null
                            secretPrompt = null
                            deferred?.complete(null)
                        }
                    ) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }

        // Active Transfer Progress Dialog
        activeTransfer?.let { transfer ->
            Dialog(
                onDismissRequest = { /* cancel only via button */ },
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.glassDialog)
                        .border(1.dp, colors.glassBorderStrong, RoundedCornerShape(16.dp))
                        .padding(20.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (transfer.isDownload) {
                                    Icons.Outlined.FileDownload
                                } else {
                                    Icons.Outlined.FileUpload
                                },
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(24.dp)
                            )
                            Text(
                                text = if (transfer.isDownload) {
                                    stringResource(R.string.sftp_transfer_downloading, transfer.fileName)
                                } else {
                                    stringResource(R.string.sftp_transfer_uploading, transfer.fileName)
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (transfer.totalBytes > 0) {
                            LinearProgressIndicator(
                                progress = { transfer.percent / 100f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = colors.accent,
                                trackColor = colors.glassBorder
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "${formatBytes(transfer.transferredBytes)} / ${formatBytes(transfer.totalBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "${transfer.percent}%",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.accent
                                )
                            }
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = colors.accent,
                                trackColor = colors.glassBorder
                            )
                            Text(
                                text = "${formatBytes(transfer.transferredBytes)} transferred",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = {
                                    activeTransferCancelled.set(true)
                                }
                            ) {
                                Text(
                                    text = stringResource(android.R.string.cancel),
                                    color = colors.dangerText
                                )
                            }
                        }
                    }
                }
            }
        }

        // Overwrite confirmation dialog
        pendingOverwriteUpload?.let { uploadInfo ->
            AlertDialog(
                onDismissRequest = { pendingOverwriteUpload = null },
                containerColor = colors.glassDialog,
                title = { Text(stringResource(R.string.sftp_overwrite_confirm_title)) },
                text = {
                    Text(
                        stringResource(R.string.sftp_overwrite_confirm_message, uploadInfo.fileName),
                        style = MaterialTheme.typography.bodySmall
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            pendingOverwriteUpload = null
                            executeUpload(uploadInfo)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        )
                    ) {
                        Text(stringResource(R.string.sftp_action_overwrite))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingOverwriteUpload = null }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }

        // New folder dialog
        if (showNewFolderDialog) {
            var folderName by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showNewFolderDialog = false },
                containerColor = colors.glassDialog,
                title = { Text(stringResource(R.string.sftp_new_folder_title)) },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = folderName,
                            onValueChange = { folderName = it },
                            label = { Text(stringResource(R.string.sftp_new_folder_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val trimmed = folderName.trim()
                            if (trimmed.isNotEmpty()) {
                                showNewFolderDialog = false
                                performMkdir(trimmed)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        )
                    ) {
                        Text(stringResource(android.R.string.ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showNewFolderDialog = false }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }

        // Rename dialog
        renameTarget?.let { target ->
            var newName by remember(target) { mutableStateOf(target.name) }
            AlertDialog(
                onDismissRequest = { renameTarget = null },
                containerColor = colors.glassDialog,
                title = { Text(stringResource(R.string.sftp_rename_title)) },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text(stringResource(R.string.sftp_rename_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val trimmed = newName.trim()
                            if (trimmed.isNotEmpty() && trimmed != target.name) {
                                renameTarget = null
                                performRename(target, trimmed)
                            } else {
                                renameTarget = null
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        )
                    ) {
                        Text(stringResource(android.R.string.ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { renameTarget = null }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }

        // Delete confirm dialog
        deleteTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { deleteTarget = null },
                containerColor = colors.glassDialog,
                title = { Text(stringResource(R.string.sftp_delete_confirm_title)) },
                text = {
                    Text(
                        stringResource(R.string.sftp_delete_confirm_message, target.name),
                        style = MaterialTheme.typography.bodySmall
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            deleteTarget = null
                            performDelete(target)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.danger,
                            contentColor = colors.onAccent
                        )
                    ) {
                        Text(stringResource(R.string.sftp_action_delete))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deleteTarget = null }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }
    }

    private fun queryFileInfo(context: Context, uri: Uri): Pair<String, Long> {
        var name: String? = null
        var size: Long = -1L
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIndex != -1 && !cursor.isNull(nameIndex)) {
                        name = cursor.getString(nameIndex)
                    }
                    if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) {
                        size = cursor.getLong(sizeIndex)
                    }
                }
            }
        }
        val safeName = name?.trim()?.ifEmpty { null }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.trim()?.ifEmpty { null }
            ?: "uploaded_file"
        return safeName to size
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    companion object {
        const val EXTRA_PROFILE_ID = "extra_sftp_profile_id"

        fun createIntent(context: Context, profileId: String): Intent =
            Intent(context, SftpBrowserActivity::class.java).apply {
                putExtra(EXTRA_PROFILE_ID, profileId)
            }
    }
}
