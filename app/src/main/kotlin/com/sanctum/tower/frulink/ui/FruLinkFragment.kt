package com.sanctum.tower.frulink.ui

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import com.sanctum.tower.R
import com.sanctum.tower.frulink.model.DEFAULT_FRULINK_GEMINI_MODEL
import com.sanctum.tower.frulink.model.DEFAULT_FRULINK_GEMINI_SYSTEM_INSTRUCTION
import com.sanctum.tower.frulink.model.FRULINK_DEFAULT_WS_PORT
import com.sanctum.tower.frulink.model.FRULINK_GEMINI_MODEL_PRESETS
import com.sanctum.tower.frulink.model.FRULINK_GROUP_ROOM_ID
import com.sanctum.tower.frulink.model.FRULINK_MAX_ATTACHMENT_BYTES
import com.sanctum.tower.frulink.model.FruLinkAttachment
import com.sanctum.tower.frulink.model.FruLinkConnectionState
import com.sanctum.tower.frulink.model.FruLinkDeliveryState
import com.sanctum.tower.frulink.model.FruLinkMessage
import com.sanctum.tower.frulink.model.FruLinkMessageSemantic
import com.sanctum.tower.frulink.model.FruLinkPeer
import com.sanctum.tower.frulink.model.FruLinkPeerType
import com.sanctum.tower.frulink.model.FruLinkRoomSummary
import com.sanctum.tower.frulink.model.FruLinkRoomType
import com.sanctum.tower.frulink.model.FruLinkSenderType
import com.sanctum.tower.frulink.model.FruLinkWsScheme
import com.sanctum.tower.frulink.network.FruLinkManager
import com.sanctum.tower.frulink.storage.FruLinkVault
import com.sanctum.tower.ui.main.MainActivity
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.DotGothic16FontFamily
import com.sanctum.tower.ui.theme.PixelifySansFontFamily
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.vpn.ui.GlassCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

private enum class FruLinkSubScreen {
    ROOMS,
    CHAT,
    PEERS
}

class FruLinkFragment : Fragment() {

    private var requestedRoomIdState = mutableStateOf<String?>(null)

    fun openRoomFromExternal(roomId: String?) {
        requestedRoomIdState.value = roomId ?: FRULINK_GROUP_ROOM_ID
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        FruLinkManager.ensureStarted(ctx)
        val hostActivity = activity as? MainActivity

        return ComposeView(ctx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    FruLinkScreen(
                        hostActivity = hostActivity,
                        externalRoomRequest = requestedRoomIdState.value,
                        onConsumeExternalRoomRequest = { requestedRoomIdState.value = null }
                    )
                }
            }
        }
    }
}

@Composable
private fun FruLinkScreen(
    hostActivity: MainActivity?,
    externalRoomRequest: String?,
    onConsumeExternalRoomRequest: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val uiState by FruLinkManager.uiState.collectAsState()
    val isStageOpen by (hostActivity?.isFruLinkStageOpen?.collectAsState() ?: remember { mutableStateOf(true) })

    var subScreen by remember { mutableStateOf(FruLinkSubScreen.ROOMS) }
    var openRoomId by remember { mutableStateOf(FRULINK_GROUP_ROOM_ID) }
    var editingPeer by remember { mutableStateOf<FruLinkPeer?>(null) }
    var showPeerEditor by remember { mutableStateOf(false) }
    var viewerAttachment by remember { mutableStateOf<FruLinkAttachment?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(externalRoomRequest) {
        if (!externalRoomRequest.isNullOrBlank()) {
            openRoomId = externalRoomRequest
            subScreen = FruLinkSubScreen.CHAT
            FruLinkManager.clearUnread(externalRoomRequest)
            onConsumeExternalRoomRequest()
        }
    }

    LaunchedEffect(isStageOpen, subScreen, openRoomId) {
        val activeChatRoom = if (isStageOpen && subScreen == FruLinkSubScreen.CHAT) openRoomId else null
        FruLinkManager.setPanelPresence(isStageOpen, activeChatRoom)
    }

    DisposableEffect(Unit) {
        onDispose {
            FruLinkManager.setPanelPresence(false, null)
        }
    }

    val groupTitle = stringResource(R.string.frulink_group_room_title)
    val groupSubtitle = stringResource(R.string.frulink_group_room_subtitle)
    val roomSummaries = remember(uiState, groupTitle, groupSubtitle) {
        FruLinkManager.buildRoomSummaries(groupTitle, groupSubtitle)
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = SanctumTheme.colors.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                when (subScreen) {
                    FruLinkSubScreen.ROOMS -> {
                        FruLinkRoomsScreen(
                            rooms = roomSummaries,
                            peerCount = uiState.peers.size,
                            onClosePanel = { hostActivity?.animateFruLinkScrollTo(open = false) },
                            onOpenRoom = { roomId ->
                                openRoomId = roomId
                                subScreen = FruLinkSubScreen.CHAT
                                FruLinkManager.clearUnread(roomId)
                            },
                            onOpenPeers = { subScreen = FruLinkSubScreen.PEERS },
                            onAddPeer = {
                                editingPeer = null
                                showPeerEditor = true
                            }
                        )
                    }

                    FruLinkSubScreen.CHAT -> {
                        val summary = roomSummaries.firstOrNull { it.roomId == openRoomId }
                            ?: roomSummaries.first()
                        val messages = uiState.messagesByRoom[summary.roomId].orEmpty()
                        FruLinkChatScreen(
                            room = summary,
                            messages = messages,
                            statusBanner = statusBanner,
                            onDismissBanner = { statusBanner = null },
                            onShowBanner = { statusBanner = it },
                            onBackToRooms = { subScreen = FruLinkSubScreen.ROOMS },
                            onClearHistory = { FruLinkManager.clearRoomHistory(summary.roomId) },
                            onPreviewImage = { att -> viewerAttachment = att },
                            onOpenExternal = { att ->
                                val err = openAttachmentExternal(context, att)
                                if (err != null) statusBanner = err
                            },
                            onSaveAttachment = { att ->
                                statusBanner = saveAttachmentToDownloads(context, att)
                            }
                        )
                    }

                    FruLinkSubScreen.PEERS -> {
                        FruLinkPeersScreen(
                            peers = uiState.peers,
                            peerStates = uiState.peerStates,
                            peerErrors = uiState.peerErrors,
                            hasGlobalGeminiKey = uiState.hasGeminiApiKey,
                            onBack = { subScreen = FruLinkSubScreen.ROOMS },
                            onAddPeer = {
                                editingPeer = null
                                showPeerEditor = true
                            },
                            onEditPeer = { peer ->
                                editingPeer = peer
                                showPeerEditor = true
                            },
                            onReconnectPeer = { peerId -> FruLinkManager.reconnectPeerNow(peerId) },
                            onDeletePeer = { peerId -> FruLinkManager.deletePeer(peerId) }
                        )
                    }
                }
            }

            if (showPeerEditor) {
                FruLinkPeerEditorDialog(
                    initial = editingPeer,
                    hasGlobalGeminiKey = uiState.hasGeminiApiKey,
                    onDismiss = { showPeerEditor = false },
                    onSave = { peer ->
                        FruLinkManager.upsertPeer(peer)
                        showPeerEditor = false
                    }
                )
            }

            viewerAttachment?.let { att ->
                FruLinkImagePreviewDialog(
                    attachment = att,
                    onDismiss = { viewerAttachment = null },
                    onSave = {
                        coroutineScope.launch {
                            statusBanner = withContext(Dispatchers.IO) {
                                saveAttachmentToDownloads(context, att)
                            }
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun FruLinkRoomsScreen(
    rooms: List<FruLinkRoomSummary>,
    peerCount: Int,
    onClosePanel: () -> Unit,
    onOpenRoom: (String) -> Unit,
    onOpenPeers: () -> Unit,
    onAddPeer: () -> Unit
) {
    val colors = SanctumTheme.colors
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.frulink_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = PixelifySansFontFamily,
                    fontWeight = FontWeight.Bold,
                    color = colors.accent
                )
                Text(
                    text = stringResource(R.string.frulink_subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = DotGothic16FontFamily,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = onOpenPeers,
                border = BorderStroke(1.dp, colors.glassBorderStrong),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Group,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = colors.accent
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "${stringResource(R.string.frulink_manage_peers)} ($peerCount)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            IconButton(onClick = onClosePanel) {
                Icon(
                    imageVector = Icons.Outlined.ChevronLeft,
                    contentDescription = stringResource(R.string.frulink_close_cd),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.5f))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(rooms, key = { it.roomId }) { room ->
                FruLinkRoomCard(room = room, onClick = { onOpenRoom(room.roomId) })
            }

            if (peerCount == 0) {
                item(key = "empty_peers_hint") {
                    GlassCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = stringResource(R.string.frulink_rooms_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Button(
                                onClick = onAddPeer,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accent,
                                    contentColor = colors.onAccent
                                )
                            ) {
                                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = stringResource(R.string.frulink_add_peer))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FruLinkRoomCard(room: FruLinkRoomSummary, onClick: () -> Unit) {
    val colors = SanctumTheme.colors
    GlassCard(
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                PeerAvatarBadge(
                    name = room.title,
                    isGroup = room.roomType == FruLinkRoomType.GROUP,
                    isGemini = room.peerType == FruLinkPeerType.GEMINI,
                    sizeDp = 42
                )
                Box(
                    modifier = Modifier
                        .size(11.dp)
                        .align(Alignment.BottomEnd)
                        .clip(CircleShape)
                        .background(presenceColor(room.connectionState))
                        .border(1.5.dp, colors.background, CircleShape)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = room.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (room.lastTimestampMs > 0L) {
                        Text(
                            text = formatTimestampShort(room.lastTimestampMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                val typingText = when {
                    room.typingPeerNames.size == 1 -> stringResource(
                        R.string.frulink_typing_one,
                        room.typingPeerNames.first()
                    )
                    room.typingPeerNames.size > 1 -> stringResource(
                        R.string.frulink_typing_many,
                        room.typingPeerNames.size
                    )
                    else -> null
                }
                Text(
                    text = typingText ?: room.lastMessagePreview.ifBlank { room.subtitle },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (typingText != null) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (room.unreadCount > 0) {
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accent)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = room.unreadCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.onAccent
                    )
                }
            }
        }
    }
}

@Composable
private fun FruLinkChatScreen(
    room: FruLinkRoomSummary,
    messages: List<FruLinkMessage>,
    statusBanner: String?,
    onDismissBanner: () -> Unit,
    onShowBanner: (String) -> Unit,
    onBackToRooms: () -> Unit,
    onClearHistory: () -> Unit,
    onPreviewImage: (FruLinkAttachment) -> Unit,
    onOpenExternal: (FruLinkAttachment) -> Unit,
    onSaveAttachment: (FruLinkAttachment) -> Unit
) {
    val context = LocalContext.current
    val colors = SanctumTheme.colors
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var inputText by remember(room.roomId) { mutableStateOf("") }
    var pendingAttachments by remember(room.roomId) { mutableStateOf<List<FruLinkAttachment>>(emptyList()) }
    var selectedSemantic by remember(room.roomId) {
        mutableStateOf(
            if (room.roomType == FruLinkRoomType.GROUP) {
                FruLinkMessageSemantic.BROADCAST
            } else {
                FruLinkMessageSemantic.ASK
            }
        )
    }
    var showAttachMenu by remember { mutableStateOf(false) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    fun stageUriAttachment(uri: Uri) {
        coroutineScope.launch {
            val result = withContext(Dispatchers.IO) {
                copyUriToVaultMedia(context, uri)
            }
            result.onSuccess { att ->
                pendingAttachments = pendingAttachments + att
            }.onFailure { err ->
                onShowBanner(err.message ?: context.getString(R.string.frulink_attach_read_failed))
            }
        }
    }

    fun stageFileAttachment(file: File, mimeType: String) {
        coroutineScope.launch {
            val result = withContext(Dispatchers.IO) {
                moveFileToVaultMedia(context, file, mimeType)
            }
            result.onSuccess { att ->
                pendingAttachments = pendingAttachments + att
            }.onFailure { err ->
                onShowBanner(err.message ?: context.getString(R.string.frulink_attach_read_failed))
            }
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (success && file != null && file.exists() && file.length() > 0L) {
            stageFileAttachment(file, "image/jpeg")
        } else {
            runCatching { file?.delete() }
        }
    }

    fun launchCameraCapture() {
        runCatching {
            val v = FruLinkVault.get(context)
            val captureFile = File(v.cameraCacheDir, "cam_${System.currentTimeMillis()}.jpg")
            pendingCameraFile = captureFile
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                captureFile
            )
            takePictureLauncher.launch(uri)
        }.onFailure {
            pendingCameraFile = null
            onShowBanner(context.getString(R.string.frulink_camera_failed))
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            onShowBanner(context.getString(R.string.frulink_camera_failed))
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) stageUriAttachment(uri)
    }

    val videoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) stageUriAttachment(uri)
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) stageUriAttachment(uri)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Chat Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBackToRooms) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.frulink_back_cd),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }
            PeerAvatarBadge(
                name = room.title,
                isGroup = room.roomType == FruLinkRoomType.GROUP,
                isGemini = room.peerType == FruLinkPeerType.GEMINI,
                sizeDp = 34
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = room.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val statusLabel = when {
                    room.typingPeerNames.size == 1 -> stringResource(
                        R.string.frulink_typing_one,
                        room.typingPeerNames.first()
                    )
                    room.typingPeerNames.size > 1 -> stringResource(
                        R.string.frulink_typing_many,
                        room.typingPeerNames.size
                    )
                    room.roomType == FruLinkRoomType.GROUP -> room.subtitle
                    else -> connectionStateLabel(room.connectionState)
                }
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (room.typingPeerNames.isNotEmpty()) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (messages.isNotEmpty()) {
                IconButton(onClick = onClearHistory) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(R.string.frulink_clear_room_history),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (!statusBanner.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.chipBg)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = statusBanner,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.accent,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismissBanner, modifier = Modifier.size(22.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(14.dp))
                }
            }
        }

        HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.5f))

        // Message List
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(messages, key = { it.messageId }) { msg ->
                FruLinkMessageBubble(
                    message = msg,
                    showSenderBadge = msg.senderType != FruLinkSenderType.SENSEI,
                    onRetry = { FruLinkManager.retryMessage(room.roomId, msg.messageId) },
                    onPreviewImage = onPreviewImage,
                    onOpenExternal = onOpenExternal,
                    onSaveAttachment = onSaveAttachment
                )
            }
        }

        HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.5f))

        // Semantic selector + Pending Attachment Strip
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.glassPanel)
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            if (pendingAttachments.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pendingAttachments.forEach { att ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.chipBg)
                                .border(1.dp, colors.glassBorder, RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AttachFile,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = colors.accent
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = att.fileName,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 140.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable {
                                        pendingAttachments = pendingAttachments.filterNot {
                                            it.attachmentId == att.attachmentId
                                        }
                                    },
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val options = if (room.roomType == FruLinkRoomType.GROUP) {
                    listOf(
                        FruLinkMessageSemantic.BROADCAST,
                        FruLinkMessageSemantic.ASK,
                        FruLinkMessageSemantic.NOTIFY
                    )
                } else {
                    listOf(FruLinkMessageSemantic.ASK, FruLinkMessageSemantic.NOTIFY)
                }
                options.forEach { semantic ->
                    val selected = selectedSemantic == semantic
                    FilterChip(
                        selected = selected,
                        onClick = { selectedSemantic = semantic },
                        label = {
                            Text(
                                text = semanticLabel(semantic),
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accent.copy(alpha = 0.22f),
                            selectedLabelColor = colors.accent
                        ),
                        modifier = Modifier.height(26.dp)
                    )
                }
            }

            // Composer Row: "+" on LEFT, multi-line EditText in middle (Enter = newline), Send on RIGHT
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom
            ) {
                Box {
                    IconButton(onClick = { showAttachMenu = true }) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = stringResource(R.string.frulink_attach_cd),
                            tint = colors.accent
                        )
                    }
                    DropdownMenu(
                        expanded = showAttachMenu,
                        onDismissRequest = { showAttachMenu = false },
                        containerColor = colors.glassDialog
                    ) {
                        DropdownMenuItem(
                            text = { Text(text = stringResource(R.string.frulink_attach_camera)) },
                            leadingIcon = {
                                Icon(Icons.Outlined.PhotoCamera, contentDescription = null, tint = colors.accent)
                            },
                            onClick = {
                                showAttachMenu = false
                                val hasCam = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.CAMERA
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasCam) {
                                    launchCameraCapture()
                                } else {
                                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(text = stringResource(R.string.frulink_attach_photos)) },
                            leadingIcon = {
                                Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, tint = colors.accent)
                            },
                            onClick = {
                                showAttachMenu = false
                                photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(text = stringResource(R.string.frulink_attach_videos)) },
                            leadingIcon = {
                                Icon(Icons.Outlined.VideoLibrary, contentDescription = null, tint = colors.accent)
                            },
                            onClick = {
                                showAttachMenu = false
                                videoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                )
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(text = stringResource(R.string.frulink_attach_files)) },
                            leadingIcon = {
                                Icon(Icons.Outlined.AttachFile, contentDescription = null, tint = colors.accent)
                            },
                            onClick = {
                                showAttachMenu = false
                                filePickerLauncher.launch(arrayOf("*/*"))
                            }
                        )
                    }
                }

                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    modifier = Modifier.weight(1f),
                    singleLine = false,
                    maxLines = 5,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.frulink_composer_hint, room.title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Default
                    )
                )

                val canSend = inputText.isNotBlank() || pendingAttachments.isNotEmpty()
                IconButton(
                    enabled = canSend,
                    onClick = {
                        val textToSend = inputText
                        val attToSend = pendingAttachments
                        inputText = ""
                        pendingAttachments = emptyList()
                        FruLinkManager.sendSenseiMessage(
                            roomId = room.roomId,
                            text = textToSend,
                            attachments = attToSend,
                            explicitSemantic = selectedSemantic
                        )
                    }
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Send,
                        contentDescription = stringResource(R.string.frulink_send_cd),
                        tint = if (canSend) colors.accent else colors.neutralDot
                    )
                }
            }
        }
    }
}

@Composable
private fun FruLinkMessageBubble(
    message: FruLinkMessage,
    showSenderBadge: Boolean,
    onRetry: () -> Unit,
    onPreviewImage: (FruLinkAttachment) -> Unit,
    onOpenExternal: (FruLinkAttachment) -> Unit,
    onSaveAttachment: (FruLinkAttachment) -> Unit
) {
    val colors = SanctumTheme.colors
    val isSensei = message.senderType == FruLinkSenderType.SENSEI

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isSensei) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        if (!isSensei) {
            PeerAvatarBadge(
                name = message.senderName,
                isGroup = false,
                isGemini = message.senderType == FruLinkSenderType.GEMINI,
                sizeDp = 30
            )
            Spacer(modifier = Modifier.width(8.dp))
        }

        Column(
            modifier = Modifier.widthIn(max = 290.dp),
            horizontalAlignment = if (isSensei) Alignment.End else Alignment.Start
        ) {
            if (showSenderBadge) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = 2.dp)
                ) {
                    Text(
                        text = message.senderName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.accent
                    )
                    if (message.senderType == FruLinkSenderType.GEMINI) {
                        Text(
                            text = "GEMINI",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 9.sp,
                            color = colors.subtleHighlightText,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.chipBg)
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }
            }

            val bubbleBg = if (isSensei) {
                colors.accent.copy(alpha = 0.18f)
            } else {
                colors.glassPanelElevated
            }
            val bubbleBorder = if (message.deliveryState == FruLinkDeliveryState.FAILED) {
                colors.danger
            } else if (isSensei) {
                colors.accent.copy(alpha = 0.55f)
            } else {
                colors.glassBorder
            }

            Column(
                modifier = Modifier
                    .clip(
                        RoundedCornerShape(
                            topStart = if (isSensei) 12.dp else 4.dp,
                            topEnd = if (isSensei) 4.dp else 12.dp,
                            bottomStart = 12.dp,
                            bottomEnd = 12.dp
                        )
                    )
                    .background(bubbleBg)
                    .border(
                        1.dp,
                        bubbleBorder,
                        RoundedCornerShape(
                            topStart = if (isSensei) 12.dp else 4.dp,
                            topEnd = if (isSensei) 4.dp else 12.dp,
                            bottomStart = 12.dp,
                            bottomEnd = 12.dp
                        )
                    )
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                message.attachments.forEach { att ->
                    FruLinkAttachmentView(
                        attachment = att,
                        onPreviewImage = onPreviewImage,
                        onOpenExternal = onOpenExternal,
                        onSaveAttachment = onSaveAttachment
                    )
                }

                if (message.text.isNotBlank()) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                if (message.errorNote.isNotBlank() && message.deliveryState == FruLinkDeliveryState.FAILED) {
                    Text(
                        text = message.errorNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.dangerText
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 2.dp, start = 4.dp, end = 4.dp)
            ) {
                Text(
                    text = formatTimestampShort(message.timestampMs),
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (isSensei) {
                    Text(
                        text = "• ${deliveryLabel(message.deliveryState)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        color = if (message.deliveryState == FruLinkDeliveryState.FAILED) {
                            colors.dangerText
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    if (message.deliveryState == FruLinkDeliveryState.FAILED) {
                        Text(
                            text = stringResource(R.string.frulink_retry_send),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.accent,
                            modifier = Modifier.clickable(onClick = onRetry)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FruLinkAttachmentView(
    attachment: FruLinkAttachment,
    onPreviewImage: (FruLinkAttachment) -> Unit,
    onOpenExternal: (FruLinkAttachment) -> Unit,
    onSaveAttachment: (FruLinkAttachment) -> Unit
) {
    val colors = SanctumTheme.colors
    when {
        attachment.isImage() -> {
            val bitmap by produceState<ImageBitmap?>(initialValue = null, attachment.localPath) {
                value = withContext(Dispatchers.IO) {
                    decodeSampledImage(attachment.localPath, 640)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap!!,
                        contentDescription = attachment.fileName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(170.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onPreviewImage(attachment) }
                    )
                } else {
                    FileAttachmentChip(
                        attachment = attachment,
                        onOpen = { onOpenExternal(attachment) },
                        onSave = { onSaveAttachment(attachment) }
                    )
                }
            }
        }

        attachment.isVideo() -> {
            val thumb by produceState<ImageBitmap?>(initialValue = null, attachment.localPath) {
                value = withContext(Dispatchers.IO) {
                    extractVideoThumbnail(attachment.localPath)
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.chipBg)
                    .border(1.dp, colors.glassBorder, RoundedCornerShape(8.dp))
                    .clickable { onOpenExternal(attachment) }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (thumb != null) {
                        Image(
                            bitmap = thumb!!,
                            contentDescription = attachment.fileName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Icon(
                        imageVector = Icons.Outlined.PlayCircleOutline,
                        contentDescription = attachment.fileName,
                        tint = Color.White,
                        modifier = Modifier
                            .size(44.dp)
                            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                            .padding(6.dp)
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${attachment.fileName} (${formatBytesShort(attachment.sizeBytes)})",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = stringResource(R.string.frulink_attachment_save),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.accent,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .clickable { onSaveAttachment(attachment) }
                    )
                }
            }
        }

        else -> {
            FileAttachmentChip(
                attachment = attachment,
                onOpen = { onOpenExternal(attachment) },
                onSave = { onSaveAttachment(attachment) }
            )
        }
    }
}

@Composable
private fun FileAttachmentChip(
    attachment: FruLinkAttachment,
    onOpen: () -> Unit,
    onSave: () -> Unit
) {
    val colors = SanctumTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(colors.chipBg)
            .border(1.dp, colors.glassBorder, RoundedCornerShape(8.dp))
            .padding(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.InsertDriveFile,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = attachment.fileName,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${formatBytesShort(attachment.sizeBytes)} • ${attachment.mimeType}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                modifier = Modifier.clickable(onClick = onOpen),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp), tint = colors.accent)
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.frulink_attachment_open),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.accent,
                    fontWeight = FontWeight.Bold
                )
            }
            Row(
                modifier = Modifier.clickable(onClick = onSave),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(14.dp), tint = colors.accent)
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.frulink_attachment_save),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.accent,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun FruLinkPeersScreen(
    peers: List<FruLinkPeer>,
    peerStates: Map<String, FruLinkConnectionState>,
    peerErrors: Map<String, String>,
    hasGlobalGeminiKey: Boolean,
    onBack: () -> Unit,
    onAddPeer: () -> Unit,
    onEditPeer: (FruLinkPeer) -> Unit,
    onReconnectPeer: (String) -> Unit,
    onDeletePeer: (String) -> Unit
) {
    val colors = SanctumTheme.colors
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.frulink_back_cd)
                )
            }
            Text(
                text = stringResource(R.string.frulink_peers_title),
                style = MaterialTheme.typography.titleMedium,
                fontFamily = PixelifySansFontFamily,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = onAddPeer,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent
                )
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(text = stringResource(R.string.frulink_add_peer), style = MaterialTheme.typography.labelMedium)
            }
        }

        HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.5f))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "gemini_key_banner") {
                GlassCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SmartToy,
                            contentDescription = null,
                            tint = if (hasGlobalGeminiKey) colors.success else colors.warning
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(
                                if (hasGlobalGeminiKey) {
                                    R.string.frulink_gemini_key_ready_note
                                } else {
                                    R.string.frulink_gemini_key_missing_note
                                }
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            items(peers, key = { it.id }) { peer ->
                val state = peerStates[peer.id] ?: FruLinkConnectionState.OFFLINE
                val error = peerErrors[peer.id]
                GlassCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(presenceColor(state))
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = peer.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = connectionStateLabel(state),
                                style = MaterialTheme.typography.labelSmall,
                                color = presenceColor(state)
                            )
                        }
                        Text(
                            text = if (peer.type == FruLinkPeerType.BRIDGE) {
                                "${peer.scheme.protocolPrefix}://${peer.host}:${peer.port}/frulink/ws"
                            } else {
                                "Gemini API • ${peer.geminiModel}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!error.isNullOrBlank()) {
                            Text(
                                text = error,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.dangerText
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            if (peer.type == FruLinkPeerType.BRIDGE && peer.enabled) {
                                IconButton(onClick = { onReconnectPeer(peer.id) }) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = null, tint = colors.accent)
                                }
                            }
                            IconButton(onClick = { onEditPeer(peer) }) {
                                Icon(Icons.Outlined.Edit, contentDescription = null, tint = colors.accent)
                            }
                            IconButton(onClick = { onDeletePeer(peer.id) }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = colors.danger)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FruLinkPeerEditorDialog(
    initial: FruLinkPeer?,
    hasGlobalGeminiKey: Boolean,
    onDismiss: () -> Unit,
    onSave: (FruLinkPeer) -> Unit
) {
    val colors = SanctumTheme.colors
    var peerType by remember { mutableStateOf(initial?.type ?: FruLinkPeerType.BRIDGE) }
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var host by remember { mutableStateOf(initial?.host.orEmpty()) }
    var portText by remember { mutableStateOf((initial?.port ?: FRULINK_DEFAULT_WS_PORT).toString()) }
    var scheme by remember { mutableStateOf(initial?.scheme ?: FruLinkWsScheme.WS) }
    var token by remember { mutableStateOf(initial?.authToken.orEmpty()) }
    var revealToken by remember { mutableStateOf(false) }
    var geminiModel by remember { mutableStateOf(initial?.geminiModel ?: DEFAULT_FRULINK_GEMINI_MODEL) }
    var systemInstruction by remember {
        mutableStateOf(initial?.geminiSystemInstruction ?: DEFAULT_FRULINK_GEMINI_SYSTEM_INSTRUCTION)
    }
    var keyOverride by remember { mutableStateOf(initial?.geminiApiKeyOverride.orEmpty()) }
    var revealOverride by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(initial?.enabled ?: true) }

    val canSave = name.isNotBlank() && (
        peerType == FruLinkPeerType.GEMINI ||
            (host.isNotBlank() && (portText.toIntOrNull() ?: 0) in 1..65535 && token.isNotBlank())
        )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.glassDialog,
        title = {
            Text(
                text = stringResource(
                    if (initial == null) R.string.frulink_add_peer else R.string.frulink_edit_peer
                )
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.frulink_peer_type_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = peerType == FruLinkPeerType.BRIDGE,
                        onClick = { peerType = FruLinkPeerType.BRIDGE },
                        label = { Text(stringResource(R.string.frulink_peer_type_bridge)) }
                    )
                    FilterChip(
                        selected = peerType == FruLinkPeerType.GEMINI,
                        onClick = {
                            peerType = FruLinkPeerType.GEMINI
                            if (name.isBlank()) name = "Gemini"
                        },
                        label = { Text(stringResource(R.string.frulink_peer_type_gemini)) }
                    )
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.frulink_peer_name_label)) }
                )

                if (peerType == FruLinkPeerType.BRIDGE) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.frulink_peer_host_label)) }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = portText,
                            onValueChange = { portText = it.filter { c -> c.isDigit() }.take(5) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            label = { Text(stringResource(R.string.frulink_peer_port_label)) }
                        )
                        Row(
                            modifier = Modifier.align(Alignment.CenterVertically),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FruLinkWsScheme.entries.forEach { s ->
                                FilterChip(
                                    selected = scheme == s,
                                    onClick = { scheme = s },
                                    label = { Text(s.protocolPrefix) }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.frulink_peer_token_label)) },
                        visualTransformation = if (revealToken) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { revealToken = !revealToken }) {
                                Icon(
                                    imageVector = if (revealToken) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = null
                                )
                            }
                        }
                    )
                } else {
                    Text(
                        text = stringResource(
                            if (hasGlobalGeminiKey) {
                                R.string.frulink_gemini_key_ready_note
                            } else {
                                R.string.frulink_gemini_key_missing_note
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasGlobalGeminiKey) colors.accent else colors.warning
                    )

                    Text(
                        text = stringResource(R.string.frulink_gemini_model_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FRULINK_GEMINI_MODEL_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = geminiModel == preset,
                                onClick = { geminiModel = preset },
                                label = { Text(preset, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = geminiModel,
                        onValueChange = { geminiModel = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.frulink_gemini_model_label)) }
                    )
                    OutlinedTextField(
                        value = systemInstruction,
                        onValueChange = { systemInstruction = it },
                        singleLine = false,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.frulink_gemini_system_instruction_label)) }
                    )
                    OutlinedTextField(
                        value = keyOverride,
                        onValueChange = { keyOverride = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.frulink_gemini_key_override_label)) },
                        visualTransformation = if (revealOverride) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { revealOverride = !revealOverride }) {
                                Icon(
                                    imageVector = if (revealOverride) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = null
                                )
                            }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.frulink_peer_enabled_label),
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.frulink_cancel))
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSave,
                onClick = {
                    val saved = FruLinkPeer(
                        id = initial?.id ?: UUID.randomUUID().toString(),
                        name = name.trim(),
                        type = peerType,
                        host = host.trim(),
                        port = (portText.toIntOrNull() ?: FRULINK_DEFAULT_WS_PORT).coerceIn(1, 65535),
                        scheme = scheme,
                        authToken = token.trim(),
                        geminiModel = geminiModel.trim().ifBlank { DEFAULT_FRULINK_GEMINI_MODEL },
                        geminiSystemInstruction = systemInstruction.trim()
                            .ifBlank { DEFAULT_FRULINK_GEMINI_SYSTEM_INSTRUCTION },
                        geminiApiKeyOverride = keyOverride.trim(),
                        enabled = enabled,
                        createdAt = initial?.createdAt ?: System.currentTimeMillis()
                    )
                    onSave(saved)
                }
            ) {
                Text(stringResource(R.string.frulink_save_peer))
            }
        }
    )
}

@Composable
private fun FruLinkImagePreviewDialog(
    attachment: FruLinkAttachment,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, attachment.localPath) {
        value = withContext(Dispatchers.IO) {
            decodeSampledImage(attachment.localPath, 1800)
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.92f))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = attachment.fileName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                )
            }
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(onClick = onSave) {
                    Icon(Icons.Outlined.Download, contentDescription = null, tint = Color.White)
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = null, tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun PeerAvatarBadge(
    name: String,
    isGroup: Boolean,
    isGemini: Boolean,
    sizeDp: Int
) {
    val colors = SanctumTheme.colors
    val badgeColor = when {
        isGroup -> colors.accent
        isGemini -> Color(0xFF7B61FF)
        else -> {
            val palette = listOf(
                Color(0xFF2FA4FF),
                Color(0xFF26C6DA),
                Color(0xFF66BB6A),
                Color(0xFFFFA726),
                Color(0xFFEC407A)
            )
            palette[abs(name.hashCode()) % palette.size]
        }
    }
    val initial = if (isGroup) "F" else name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(badgeColor.copy(alpha = 0.25f))
            .border(1.dp, badgeColor.copy(alpha = 0.7f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initial,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = badgeColor
        )
    }
}

@Composable
private fun presenceColor(state: FruLinkConnectionState): Color {
    val colors = SanctumTheme.colors
    return when (state) {
        FruLinkConnectionState.ONLINE,
        FruLinkConnectionState.API_READY -> colors.success
        FruLinkConnectionState.CONNECTING -> colors.warning
        FruLinkConnectionState.NO_KEY,
        FruLinkConnectionState.OFFLINE -> colors.neutralDot
    }
}

@Composable
private fun connectionStateLabel(state: FruLinkConnectionState): String = when (state) {
    FruLinkConnectionState.ONLINE -> stringResource(R.string.frulink_status_online)
    FruLinkConnectionState.CONNECTING -> stringResource(R.string.frulink_status_connecting)
    FruLinkConnectionState.OFFLINE -> stringResource(R.string.frulink_status_offline)
    FruLinkConnectionState.API_READY -> stringResource(R.string.frulink_status_ready)
    FruLinkConnectionState.NO_KEY -> stringResource(R.string.frulink_status_no_key)
}

@Composable
private fun semanticLabel(semantic: FruLinkMessageSemantic): String = when (semantic) {
    FruLinkMessageSemantic.ASK -> stringResource(R.string.frulink_semantic_ask)
    FruLinkMessageSemantic.NOTIFY -> stringResource(R.string.frulink_semantic_notify)
    FruLinkMessageSemantic.BROADCAST -> stringResource(R.string.frulink_semantic_broadcast)
}

@Composable
private fun deliveryLabel(state: FruLinkDeliveryState): String = when (state) {
    FruLinkDeliveryState.QUEUED -> stringResource(R.string.frulink_delivery_queued)
    FruLinkDeliveryState.SENDING -> stringResource(R.string.frulink_delivery_sending)
    FruLinkDeliveryState.SENT -> stringResource(R.string.frulink_delivery_sent)
    FruLinkDeliveryState.DELIVERED -> stringResource(R.string.frulink_delivery_delivered)
    FruLinkDeliveryState.FAILED -> stringResource(R.string.frulink_delivery_failed)
}

private fun formatTimestampShort(ts: Long): String {
    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    return fmt.format(Date(ts))
}

private fun formatBytesShort(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

private fun decodeSampledImage(path: String, maxDimPx: Int): ImageBitmap? {
    if (path.isBlank()) return null
    val file = File(path)
    if (!file.exists()) return null
    return runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        var sample = 1
        while (opts.outWidth / sample > maxDimPx || opts.outHeight / sample > maxDimPx) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(file.absolutePath, decodeOpts)?.asImageBitmap()
    }.getOrNull()
}

private fun extractVideoThumbnail(path: String): ImageBitmap? {
    if (path.isBlank()) return null
    val file = File(path)
    if (!file.exists()) return null
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        val bmp: Bitmap? = retriever.getFrameAtTime(0)
        bmp?.asImageBitmap()
    } catch (_: Exception) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

private fun copyUriToVaultMedia(context: Context, uri: Uri): Result<FruLinkAttachment> {
    val vault = FruLinkVault.get(context)
    val cr = context.contentResolver
    var fileName = "attachment"
    var sizeHint = -1L
    cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
            if (nameIdx >= 0) fileName = c.getString(nameIdx)?.ifBlank { fileName } ?: fileName
            if (sizeIdx >= 0) sizeHint = c.getLong(sizeIdx)
        }
    }
    if (sizeHint > FRULINK_MAX_ATTACHMENT_BYTES) {
        return Result.failure(
            IllegalArgumentException(context.getString(R.string.frulink_attach_too_large, fileName))
        )
    }

    val mime = cr.getType(uri)
        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(fileName.substringAfterLast('.', ""))
        ?: "application/octet-stream"
    val attId = UUID.randomUUID().toString()
    val dest = vault.createSafeMediaFile(attId, fileName)

    return runCatching {
        cr.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > FRULINK_MAX_ATTACHMENT_BYTES) {
                        dest.delete()
                        throw IllegalArgumentException(
                            context.getString(R.string.frulink_attach_too_large, fileName)
                        )
                    }
                    out.write(buf, 0, read)
                }
            }
        } ?: throw IllegalStateException(context.getString(R.string.frulink_attach_read_failed))

        FruLinkAttachment(
            attachmentId = attId,
            fileName = fileName,
            mimeType = mime,
            sizeBytes = dest.length(),
            sha256 = FruLinkManager.sha256Hex(dest),
            localPath = dest.absolutePath
        )
    }
}

private fun moveFileToVaultMedia(context: Context, source: File, mimeType: String): Result<FruLinkAttachment> {
    if (!source.exists() || source.length() > FRULINK_MAX_ATTACHMENT_BYTES) {
        return Result.failure(
            IllegalArgumentException(context.getString(R.string.frulink_attach_too_large, source.name))
        )
    }
    val vault = FruLinkVault.get(context)
    val attId = UUID.randomUUID().toString()
    val dest = vault.createSafeMediaFile(attId, source.name)
    return runCatching {
        source.copyTo(dest, overwrite = true)
        source.delete()
        FruLinkAttachment(
            attachmentId = attId,
            fileName = dest.name,
            mimeType = mimeType,
            sizeBytes = dest.length(),
            sha256 = FruLinkManager.sha256Hex(dest),
            localPath = dest.absolutePath
        )
    }
}

private fun openAttachmentExternal(context: Context, att: FruLinkAttachment): String? {
    val vault = FruLinkVault.get(context)
    val file = File(att.localPath)
    if (!file.exists() || !vault.isSafeMediaFile(file)) {
        return context.getString(R.string.storage_browser_file_missing)
    }
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull() ?: return context.getString(R.string.frulink_attachment_open_failed)

    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, att.mimeType.ifBlank { "*/*" })
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
        context.startActivity(intent)
        null
    }.getOrElse {
        context.getString(R.string.frulink_attachment_open_failed)
    }
}

private fun saveAttachmentToDownloads(context: Context, att: FruLinkAttachment): String {
    val vault = FruLinkVault.get(context)
    val src = File(att.localPath)
    if (!src.exists() || !vault.isSafeMediaFile(src)) {
        return context.getString(R.string.storage_browser_file_missing)
    }
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, att.fileName)
                put(MediaStore.Downloads.MIME_TYPE, att.mimeType.ifBlank { "application/octet-stream" })
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/FruLink")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val cr = context.contentResolver
            val itemUri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            cr.openOutputStream(itemUri)?.use { out ->
                FileInputStream(src).use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            cr.update(itemUri, values, null, null)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "FruLink"
            ).apply { mkdirs() }
            val dst = File(dir, att.fileName)
            src.copyTo(dst, overwrite = true)
        }
        context.getString(R.string.frulink_attachment_saved, att.fileName)
    }.getOrElse {
        context.getString(R.string.frulink_attachment_save_failed)
    }
}
