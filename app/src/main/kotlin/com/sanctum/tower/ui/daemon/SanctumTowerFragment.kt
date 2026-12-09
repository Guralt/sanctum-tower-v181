package com.sanctum.tower.ui.daemon

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.navigation.fragment.findNavController
import com.sanctum.tower.R
import com.sanctum.tower.daemon.AdbMdnsDiscovery
import com.sanctum.tower.daemon.AdbOperationResult
import com.sanctum.tower.daemon.AdbPairingManager
import com.sanctum.tower.daemon.AdbPairingService
import com.sanctum.tower.daemon.DiscoveredAdbEndpoint
import com.sanctum.tower.daemon.SanctumTowerDiagnostics
import com.sanctum.tower.daemon.SanctumTowerManager
import com.sanctum.tower.shizuku.starter.ShizukuStarterSpec
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.DotGothic16FontFamily
import com.sanctum.tower.ui.theme.PixelifySansFontFamily
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.utils.HDaemon
import kotlinx.coroutines.launch

private val DaemonVt323FontFamily = FontFamily(Font(R.font.vt323_regular, FontWeight.Normal))

class SanctumTowerFragment : MainFragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    SanctumTowerScreen(
                        lifecycleOwner = viewLifecycleOwner,
                        onNavigateHome = {
                            if (isAdded && !parentFragmentManager.isStateSaved) {
                                runCatching { findNavController().navigateUp() }
                            }
                        },
                        onOpenClients = {
                            if (isAdded && !parentFragmentManager.isStateSaved) {
                                runCatching {
                                    findNavController().navigate(R.id.action_daemon_to_clients)
                                }
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SanctumTowerScreen(
    lifecycleOwner: LifecycleOwner,
    onNavigateHome: () -> Unit,
    onOpenClients: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = SanctumTheme.colors
    val density = LocalDensity.current

    val mdns: AdbMdnsDiscovery = remember(context) {
        SanctumTowerManager.getMdnsDiscovery(context)
    }

    val uiState by SanctumTowerManager.uiState.collectAsState()
    val pairingEndpoints by mdns.pairingEndpoints.collectAsState()
    val connectEndpoints by mdns.connectEndpoints.collectAsState()

    var showPairingDialog by remember { mutableStateOf(false) }
    var showConnectDialog by remember { mutableStateOf(false) }
    var showStopConfirm by remember { mutableStateOf(false) }
    var operationBusy by remember { mutableStateOf(false) }
    var clientCounts by remember { mutableStateOf(0 to 0) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            AdbPairingService.start(context)
        }
    }

    fun launchPairingFlow() {
        val canNotify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        if (canNotify) {
            AdbPairingService.start(context)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        showPairingDialog = true
    }

    LaunchedEffect(uiState?.authorizedClients) {
        val list = loadDaemonClientRows(context)
        clientCounts = list.count { it.isAllowed } to list.size
    }

    DisposableEffect(lifecycleOwner, mdns) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    SanctumTowerManager.refreshNow(context)
                    mdns.acquire("daemon_fragment")
                    scope.launch {
                        val list = loadDaemonClientRows(context)
                        clientCounts = list.count { it.isAllowed } to list.size
                    }
                }

                Lifecycle.Event.ON_PAUSE -> {
                    mdns.release("daemon_fragment")
                }

                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mdns.release("daemon_fragment")
        }
    }

    val listState = rememberLazyListState()
    val thresholdPx = with(density) { 52.dp.toPx() }
    val pullUpOffset = remember { Animatable(0f) }
    var hasNavigatedHome by remember { mutableStateOf(false) }

    fun finishOrResetPull() {
        val triggered = pullUpOffset.value >= thresholdPx
        scope.launch {
            pullUpOffset.animateTo(0f, animationSpec = tween(durationMillis = 180))
        }
        if (triggered && !hasNavigatedHome) {
            hasNavigatedHome = true
            onNavigateHome()
        }
    }

    val swipeHomeNestedConnection = remember(thresholdPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0f && pullUpOffset.value > 0f) {
                    val consumedY = minOf(available.y, pullUpOffset.value)
                    val target = (pullUpOffset.value - consumedY).coerceAtLeast(0f)
                    scope.launch { pullUpOffset.snapTo(target) }
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (source == NestedScrollSource.UserInput &&
                    available.y < 0f &&
                    !listState.canScrollForward
                ) {
                    val target = (pullUpOffset.value + (-available.y))
                        .coerceIn(0f, thresholdPx * 2.5f)
                    scope.launch { pullUpOffset.snapTo(target) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pullUpOffset.value > 0f) {
                    val triggered = pullUpOffset.value >= thresholdPx
                    pullUpOffset.animateTo(0f, animationSpec = tween(durationMillis = 180))
                    if (triggered && !hasNavigatedHome) {
                        hasNavigatedHome = true
                        onNavigateHome()
                    }
                    return available
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (pullUpOffset.value > 0f) {
                    val triggered = pullUpOffset.value >= thresholdPx
                    pullUpOffset.animateTo(0f, animationSpec = tween(durationMillis = 180))
                    if (triggered && !hasNavigatedHome) {
                        hasNavigatedHome = true
                        onNavigateHome()
                    }
                }
                return Velocity.Zero
            }
        }
    }

    val diag = uiState?.diagnostics
    val actionMsg = uiState?.lastActionMessage

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .graphicsLayer {
                val damped = (pullUpOffset.value * 0.42f).coerceAtMost(thresholdPx)
                translationY = -damped
            }
    ) {
        TechCircuitHeader(
            onRefresh = { SanctumTowerManager.refreshNow(context) }
        )

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .nestedScroll(swipeHomeNestedConnection),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (diag != null && (diag.externalDaemonInstalled || diag.externalDaemonRunning)) {
                item {
                    ExternalConflictBanner(
                        running = diag.externalDaemonRunning,
                        onOpenSettings = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                        data = Uri.fromParts(
                                            "package",
                                            HDaemon.LEGACY_SHIZUKU_PACKAGE,
                                            null
                                        )
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        }
                    )
                }
            }

            item {
                MechanicalPowerModule(
                    diag = diag,
                    busy = operationBusy,
                    onClick = {
                        if (operationBusy || diag == null) return@MechanicalPowerModule
                        if (diag.daemonRunning) {
                            showStopConfirm = true
                        } else {
                            val liveEndpoint = connectEndpoints.firstOrNull()
                            if (liveEndpoint != null) {
                                operationBusy = true
                                scope.launch {
                                    val result = AdbPairingManager.connectAndStartDaemon(
                                        context = context,
                                        host = liveEndpoint.host,
                                        port = liveEndpoint.port
                                    )
                                    operationBusy = false
                                    SanctumTowerManager.setActionMessage(
                                        context,
                                        when (result) {
                                            is AdbOperationResult.Success -> result.message
                                            is AdbOperationResult.Error -> result.reason
                                        }
                                    )
                                    if (result is AdbOperationResult.Error) {
                                        showConnectDialog = true
                                    }
                                }
                            } else {
                                showConnectDialog = true
                            }
                        }
                    }
                )
            }

            if (!actionMsg.isNullOrBlank()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = colors.glassPanelElevated,
                        border = BorderStroke(1.dp, colors.glassBorderStrong)
                    ) {
                        Text(
                            text = actionMsg,
                            fontFamily = DotGothic16FontFamily,
                            fontSize = 12.sp,
                            color = colors.accent,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { launchPairingFlow() },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colors.glassBorderStrong),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.QrCode2,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.sanctum_shizuku_pair_btn),
                            fontFamily = PixelifySansFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        onClick = { showConnectDialog = true },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Link,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.sanctum_shizuku_connect_btn),
                            fontFamily = PixelifySansFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            item {
                LiveDiagnosticsCard(diag = diag)
            }

            item {
                AppsSummaryCard(
                    grantedCount = clientCounts.first,
                    totalCount = clientCounts.second,
                    onClick = onOpenClients
                )
            }

            item {
                Spacer(modifier = Modifier.height(4.dp))
            }
        }

        val pastThreshold = pullUpOffset.value >= thresholdPx
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(thresholdPx) {
                    detectVerticalDragGestures(
                        onDragEnd = { finishOrResetPull() },
                        onDragCancel = {
                            scope.launch {
                                pullUpOffset.animateTo(0f, animationSpec = tween(180))
                            }
                        },
                        onVerticalDrag = { _, dragAmount ->
                            if (dragAmount < 0f || pullUpOffset.value > 0f) {
                                val next = (pullUpOffset.value - dragAmount)
                                    .coerceIn(0f, thresholdPx * 2.5f)
                                scope.launch { pullUpOffset.snapTo(next) }
                            }
                        }
                    )
                },
            color = Color.Transparent
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowUp,
                    contentDescription = null,
                    tint = if (pastThreshold) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.daemon_swipe_up_home_hint),
                    fontFamily = PixelifySansFontFamily,
                    fontSize = 11.sp,
                    color = if (pastThreshold) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (showStopConfirm) {
        AlertDialog(
            onDismissRequest = { showStopConfirm = false },
            containerColor = colors.glassDialog,
            title = {
                Text(
                    text = stringResource(R.string.sanctum_shizuku_stop_title),
                    fontFamily = PixelifySansFontFamily
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.sanctum_shizuku_stop_message),
                    fontFamily = DotGothic16FontFamily,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showStopConfirm = false
                        SanctumTowerManager.stopEmbeddedDaemon(context)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.danger)
                ) {
                    Text(stringResource(android.R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { showStopConfirm = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }

    if (showPairingDialog) {
        WirelessPairingDialog(
            endpoints = pairingEndpoints,
            onDismiss = { showPairingDialog = false },
            onPair = { host, port, code ->
                operationBusy = true
                scope.launch {
                    val result = AdbPairingManager.pairWithCode(context, host, port, code)
                    operationBusy = false
                    SanctumTowerManager.setActionMessage(
                        context,
                        when (result) {
                            is AdbOperationResult.Success -> result.message
                            is AdbOperationResult.Error -> result.reason
                        }
                    )
                    if (result is AdbOperationResult.Success) {
                        AdbPairingService.stop(context)
                        showPairingDialog = false
                    }
                }
            },
            onOpenDevOptions = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                }
            }
        )
    }

    if (showConnectDialog) {
        WirelessConnectDialog(
            endpoints = connectEndpoints,
            adbStartCommand = remember(context) { ShizukuStarterSpec.buildAdbStartCommand(context) },
            onDismiss = { showConnectDialog = false },
            onConnect = { host, port ->
                operationBusy = true
                scope.launch {
                    val result = AdbPairingManager.connectAndStartDaemon(context, host, port)
                    operationBusy = false
                    SanctumTowerManager.setActionMessage(
                        context,
                        when (result) {
                            is AdbOperationResult.Success -> result.message
                            is AdbOperationResult.Error -> result.reason
                        }
                    )
                    if (result is AdbOperationResult.Success) {
                        showConnectDialog = false
                    }
                }
            },
            onCopyCommand = { cmd ->
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Sanctum Daemon ADB Start", cmd))
                SanctumTowerManager.setActionMessage(context, cmd)
            },
            onOpenDevOptions = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                }
            }
        )
    }
}

@Composable
private fun TechCircuitHeader(
    onRefresh: () -> Unit
) {
    val colors = SanctumTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = colors.glassPanelElevated,
        border = BorderStroke(1.dp, colors.glassBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.sanctum_shizuku_header_brand),
                    fontFamily = PixelifySansFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = colors.accent
                )
                Text(
                    text = stringResource(R.string.sanctum_shizuku_header_sub),
                    fontFamily = DaemonVt323FontFamily,
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            IconButton(onClick = onRefresh) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.sanctum_shizuku_refresh),
                    tint = colors.accent
                )
            }
        }
    }
}

@Composable
private fun ExternalConflictBanner(
    running: Boolean,
    onOpenSettings: () -> Unit
) {
    val colors = SanctumTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.dangerBg,
        border = BorderStroke(1.dp, colors.danger)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = colors.danger,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(
                        if (running) {
                            R.string.sanctum_shizuku_conflict_running_title
                        } else {
                            R.string.sanctum_shizuku_conflict_installed_title
                        }
                    ),
                    fontFamily = PixelifySansFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = colors.dangerText
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.sanctum_shizuku_conflict_desc),
                    fontFamily = DotGothic16FontFamily,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(onClick = onOpenSettings) {
                Text(
                    text = stringResource(R.string.sanctum_shizuku_inspect),
                    fontFamily = PixelifySansFontFamily,
                    color = colors.dangerText
                )
            }
        }
    }
}

@Composable
private fun MechanicalPowerModule(
    diag: SanctumTowerDiagnostics?,
    busy: Boolean,
    onClick: () -> Unit
) {
    val colors = SanctumTheme.colors
    val running = diag?.daemonRunning == true
    val ringColor by animateColorAsState(
        targetValue = when {
            busy -> colors.warning
            running -> colors.accent
            else -> colors.glassBorderStrong
        },
        label = "powerRingColor"
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = colors.glassPanel,
        border = BorderStroke(1.dp, colors.glassBorderStrong)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(136.dp)
                    .clip(CircleShape)
                    .background(colors.glassPanelElevated)
                    .clickable(enabled = !busy, onClick = onClick),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier.size(124.dp),
                    shape = CircleShape,
                    color = if (running) colors.accent.copy(alpha = 0.14f) else colors.chipBg,
                    border = BorderStroke(2.5.dp, ringColor)
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                color = colors.accent,
                                modifier = Modifier.size(34.dp),
                                strokeWidth = 3.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.PowerSettingsNew,
                                contentDescription = null,
                                tint = if (running) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(38.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(
                                if (running) {
                                    R.string.sanctum_shizuku_tap_to_stop
                                } else {
                                    R.string.sanctum_shizuku_tap_to_start
                                }
                            ),
                            fontFamily = PixelifySansFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                            color = if (running) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusReadoutTag(
                    label = stringResource(
                        if (running) {
                            R.string.sanctum_shizuku_service_running
                        } else {
                            R.string.sanctum_shizuku_service_off
                        }
                    ),
                    active = running
                )
                StatusReadoutTag(
                    label = stringResource(
                        if (diag?.wirelessAdbConnected == true) {
                            R.string.sanctum_shizuku_state_connected
                        } else {
                            R.string.sanctum_shizuku_state_disconnected
                        }
                    ),
                    active = diag?.wirelessAdbConnected == true
                )
            }
        }
    }
}

@Composable
private fun StatusReadoutTag(
    label: String,
    active: Boolean
) {
    val colors = SanctumTheme.colors
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (active) colors.accent.copy(alpha = 0.16f) else colors.chipBg,
        border = BorderStroke(1.dp, if (active) colors.accent else colors.glassBorder)
    ) {
        Text(
            text = label,
            fontFamily = DaemonVt323FontFamily,
            fontSize = 15.sp,
            color = if (active) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun LiveDiagnosticsCard(diag: SanctumTowerDiagnostics?) {
    val colors = SanctumTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.glassPanel,
        border = BorderStroke(1.dp, colors.glassBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.sanctum_shizuku_diagnostics_header),
                fontFamily = DaemonVt323FontFamily,
                fontSize = 18.sp,
                color = colors.accent
            )
            HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.45f))

            if (diag == null) {
                Text(
                    text = stringResource(R.string.sanctum_shizuku_diagnostics_probing),
                    fontFamily = DotGothic16FontFamily,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                DiagnosticRow(stringResource(R.string.diag_label_app), diag.appLabel, highlight = false)
                DiagnosticRow(
                    stringResource(R.string.diag_label_server),
                    diag.daemonStatusText,
                    highlight = diag.daemonRunning
                )
                DiagnosticRow(
                    stringResource(R.string.diag_label_api_version),
                    diag.daemonVersionText,
                    highlight = diag.daemonVersionAvailable
                )
                DiagnosticRow(
                    stringResource(R.string.diag_label_uid),
                    diag.uidText,
                    highlight = diag.uidAvailable
                )
                DiagnosticRow(
                    stringResource(R.string.diag_label_permission),
                    diag.permissionText,
                    highlight = diag.permissionGranted
                )
                DiagnosticRow(
                    stringResource(R.string.diag_label_ladb),
                    diag.wirelessAdbStatusText,
                    highlight = diag.wirelessAdbConnected
                )
                DiagnosticRow(
                    stringResource(R.string.diag_label_started_with),
                    diag.startedWithText,
                    highlight = diag.daemonRunning
                )
                DiagnosticRow(
                    stringResource(R.string.diag_label_transport),
                    diag.transportText,
                    highlight = diag.daemonRunning
                )
                DiagnosticRow(
                    stringResource(R.string.diag_label_process_killer),
                    diag.processKillerText,
                    highlight = false
                )
                DiagnosticRow(
                    stringResource(R.string.diag_label_local_network),
                    diag.localNetworkText,
                    highlight = false
                )
            }
        }
    }
}

@Composable
private fun DiagnosticRow(
    label: String,
    value: String,
    highlight: Boolean
) {
    val colors = SanctumTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontFamily = DotGothic16FontFamily,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            fontFamily = DaemonVt323FontFamily,
            fontSize = 16.sp,
            color = if (highlight) colors.success else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun AppsSummaryCard(
    grantedCount: Int,
    totalCount: Int,
    onClick: () -> Unit
) {
    val colors = SanctumTheme.colors
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = colors.glassPanel,
        border = BorderStroke(1.dp, colors.glassBorderStrong)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(10.dp),
                color = colors.accent.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, colors.glassBorderStrong)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Apps,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.daemon_clients_screen_title),
                    fontFamily = PixelifySansFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (totalCount > 0) {
                        stringResource(R.string.daemon_clients_summary_counts, grantedCount, totalCount)
                    } else {
                        stringResource(R.string.daemon_clients_summary_empty)
                    },
                    fontFamily = DotGothic16FontFamily,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Icon(
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = null,
                tint = colors.accent
            )
        }
    }
}

@Composable
private fun WirelessPairingDialog(
    endpoints: List<DiscoveredAdbEndpoint>,
    onDismiss: () -> Unit,
    onPair: (host: String, port: Int, code: String) -> Unit,
    onOpenDevOptions: () -> Unit
) {
    val colors = SanctumTheme.colors
    var host by remember { mutableStateOf(endpoints.firstOrNull()?.host ?: "127.0.0.1") }
    var portText by remember { mutableStateOf(endpoints.firstOrNull()?.port?.toString() ?: "") }
    var codeText by remember { mutableStateOf("") }

    LaunchedEffect(endpoints) {
        endpoints.firstOrNull()?.let { first ->
            host = first.host
            if (portText.isBlank()) {
                portText = first.port.toString()
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.glassDialog,
        title = {
            Text(
                text = stringResource(R.string.sanctum_shizuku_pair_dialog_title),
                fontFamily = PixelifySansFontFamily
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.sanctum_shizuku_pair_dialog_help),
                    fontFamily = DotGothic16FontFamily,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (endpoints.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.sanctum_shizuku_discovered_ports),
                        fontFamily = PixelifySansFontFamily,
                        fontSize = 11.sp,
                        color = colors.accent
                    )
                    endpoints.forEach { endpoint ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    host = endpoint.host
                                    portText = endpoint.port.toString()
                                },
                            color = colors.chipBg,
                            border = BorderStroke(1.dp, colors.glassBorder)
                        ) {
                            Text(
                                text = "${endpoint.serviceName} -> ${endpoint.host}:${endpoint.port}",
                                fontFamily = DaemonVt323FontFamily,
                                fontSize = 15.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text(stringResource(R.string.sanctum_shizuku_host_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter(Char::isDigit) },
                    label = { Text(stringResource(R.string.sanctum_shizuku_port_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = codeText,
                    onValueChange = { codeText = it.filter(Char::isDigit).take(6) },
                    label = { Text(stringResource(R.string.sanctum_shizuku_code_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    onClick = onOpenDevOptions,
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.sanctum_shizuku_open_dev_options),
                        fontFamily = PixelifySansFontFamily,
                        fontSize = 12.sp
                    )
                }
            }
        },
        confirmButton = {
            val port = portText.toIntOrNull() ?: -1
            Button(
                enabled = port in 1..65535 && codeText.length == 6,
                onClick = { onPair(host.trim(), port, codeText) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent
                )
            ) {
                Text(stringResource(R.string.sanctum_shizuku_pair_btn))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}

@Composable
private fun WirelessConnectDialog(
    endpoints: List<DiscoveredAdbEndpoint>,
    adbStartCommand: String,
    onDismiss: () -> Unit,
    onConnect: (host: String, port: Int) -> Unit,
    onCopyCommand: (String) -> Unit,
    onOpenDevOptions: () -> Unit
) {
    val colors = SanctumTheme.colors
    var host by remember { mutableStateOf(endpoints.firstOrNull()?.host ?: "127.0.0.1") }
    var portText by remember { mutableStateOf(endpoints.firstOrNull()?.port?.toString() ?: "") }

    LaunchedEffect(endpoints) {
        endpoints.firstOrNull()?.let { first ->
            host = first.host
            if (portText.isBlank()) {
                portText = first.port.toString()
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.glassDialog,
        title = {
            Text(
                text = stringResource(R.string.sanctum_shizuku_connect_dialog_title),
                fontFamily = PixelifySansFontFamily
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.sanctum_shizuku_connect_dialog_help),
                    fontFamily = DotGothic16FontFamily,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (endpoints.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.sanctum_shizuku_discovered_ports),
                        fontFamily = PixelifySansFontFamily,
                        fontSize = 11.sp,
                        color = colors.accent
                    )
                    endpoints.forEach { endpoint ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    host = endpoint.host
                                    portText = endpoint.port.toString()
                                },
                            color = colors.chipBg,
                            border = BorderStroke(1.dp, colors.glassBorder)
                        ) {
                            Text(
                                text = "${endpoint.serviceName} -> ${endpoint.host}:${endpoint.port}",
                                fontFamily = DaemonVt323FontFamily,
                                fontSize = 15.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text(stringResource(R.string.sanctum_shizuku_host_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter(Char::isDigit) },
                    label = { Text(stringResource(R.string.sanctum_shizuku_port_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(onClick = onOpenDevOptions, contentPadding = PaddingValues(0.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.sanctum_shizuku_open_dev_options),
                            fontFamily = PixelifySansFontFamily,
                            fontSize = 12.sp
                        )
                    }
                    TextButton(
                        onClick = { onCopyCommand(adbStartCommand) },
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.sanctum_shizuku_copy_adb_cmd),
                            fontFamily = PixelifySansFontFamily,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            val port = portText.toIntOrNull() ?: -1
            Button(
                enabled = port in 1..65535,
                onClick = { onConnect(host.trim(), port) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent
                )
            ) {
                Text(stringResource(R.string.sanctum_shizuku_connect_btn))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        }
    )
}
