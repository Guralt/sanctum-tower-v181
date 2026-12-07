package com.sanctum.tower.ui.shizuku

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.fragment.findNavController
import com.sanctum.tower.R
import com.sanctum.tower.shizuku.AdbOperationResult
import com.sanctum.tower.shizuku.AdbPairingManager
import com.sanctum.tower.shizuku.SanctumShizukuDiagnostics
import com.sanctum.tower.shizuku.SanctumShizukuManager
import com.sanctum.tower.shizuku.server.ClientPermissionStore
import com.sanctum.tower.shizuku.starter.ShizukuStarterSpec
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.PixelifySansFontFamily
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.utils.HShizuku
import com.sanctum.tower.utils.HUI
import com.sanctum.tower.vpn.ui.GlassCard
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

private val Vt323FontFamily = FontFamily(Font(R.font.vt323_regular, FontWeight.Normal))

class SanctumShizukuFragment : MainFragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme(darkTheme = true) {
                    SanctumShizukuScreen(
                        onClose = { runCatching { findNavController().navigateUp() } }
                    )
                }
            }
        }
    }

    @Composable
    private fun SanctumShizukuScreen(onClose: () -> Unit) {
        val context = LocalContext.current
        val colors = SanctumTheme.colors
        val scope = rememberCoroutineScope()
        val mdns = remember(context) { SanctumShizukuManager.getMdnsDiscovery(context) }
        val uiState by SanctumShizukuManager.uiState.collectAsState()
        val pairingEndpoints by mdns.pairingEndpoints.collectAsState()
        val connectEndpoints by mdns.connectEndpoints.collectAsState()
        val readinessVersion by HShizuku.readinessVersion.collectAsState()

        var showPairingDialog by remember { mutableStateOf(false) }
        var showConnectDialog by remember { mutableStateOf(false) }
        var showStopDialog by remember { mutableStateOf(false) }

        DisposableEffect(viewLifecycleOwner, readinessVersion) {
            mdns.start()
            SanctumShizukuManager.refreshNow(context)
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    mdns.start()
                    SanctumShizukuManager.refreshNow(context)
                } else if (event == Lifecycle.Event.ON_PAUSE) {
                    mdns.stop()
                }
            }
            viewLifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                viewLifecycleOwner.lifecycle.removeObserver(observer)
                mdns.stop()
            }
        }

        val diagnostics = uiState?.diagnostics
        val clients = uiState?.authorizedClients.orEmpty()
        val actionMessage = uiState?.lastActionMessage

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "header") {
                TechCircuitHeader(
                    onRefresh = { SanctumShizukuManager.refreshNow(context) },
                    onClose = onClose
                )
            }

            if (diagnostics?.externalShizukuInstalled == true) {
                item(key = "conflict_banner") {
                    ExternalShizukuConflictBanner(
                        running = diagnostics.externalShizukuRunning,
                        onOpenAppSettings = {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.fromParts("package", HShizuku.LEGACY_SHIZUKU_PACKAGE, null)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { startActivity(intent) }
                        }
                    )
                }
            }

            item(key = "power_button") {
                val isLadbConnected = diagnostics?.ladbConnected == true
                val isServerRunning = diagnostics?.serverRunning == true
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    MechanicalShizukuButton(
                        edgeGlowing = isLadbConnected || isServerRunning,
                        connected = isLadbConnected || isServerRunning,
                        serverRunning = isServerRunning,
                        onClick = {
                            if (isServerRunning) {
                                showStopDialog = true
                            } else {
                                showConnectDialog = true
                            }
                        }
                    )
                }
            }

            if (!actionMessage.isNullOrBlank()) {
                item(key = "status_note") {
                    GlassCard {
                        Text(
                            text = actionMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.accent,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            item(key = "ladb_actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { showPairingDialog = true },
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, colors.glassBorderStrong)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PhonelinkSetup,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.sanctum_shizuku_pair_btn),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = { showConnectDialog = true },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Link,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.sanctum_shizuku_connect_btn),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            item(key = "diagnostics_panel") {
                DiagnosticsPanelCard(diagnostics = diagnostics)
            }

            item(key = "third_party_clients") {
                AuthorizedThirdPartyClientsCard(
                    clients = clients,
                    onToggle = { record, allowed ->
                        SanctumShizukuManager.setThirdPartyClientAllowed(
                            context,
                            record.packageName,
                            record.lastSeenUid,
                            allowed
                        )
                    }
                )
            }
        }

        if (showStopDialog) {
            AlertDialog(
                onDismissRequest = { showStopDialog = false },
                containerColor = colors.glassDialog,
                title = { Text(text = stringResource(R.string.sanctum_shizuku_stop_title)) },
                text = { Text(text = stringResource(R.string.sanctum_shizuku_stop_message)) },
                confirmButton = {
                    Button(
                        onClick = {
                            showStopDialog = false
                            SanctumShizukuManager.stopEmbeddedServer(context)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.danger,
                            contentColor = Color.White
                        )
                    ) {
                        Text(text = stringResource(R.string.sanctum_shizuku_tap_to_stop))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showStopDialog = false }) {
                        Text(text = stringResource(android.R.string.cancel))
                    }
                }
            )
        }

        if (showPairingDialog) {
            LadbPairingDialog(
                pairingEndpoints = pairingEndpoints.map { "${it.host}:${it.port}" },
                onOpenDevOptions = {
                    runCatching {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                },
                onPair = { host, port, code ->
                    scope.launch {
                        when (val res = AdbPairingManager.pairWithCode(context, host, port, code)) {
                            is AdbOperationResult.Success -> {
                                SanctumShizukuManager.recordLadbConnected(context, host, port)
                                SanctumShizukuManager.setActionMessage(context, res.message)
                                showPairingDialog = false
                            }
                            is AdbOperationResult.Error -> {
                                SanctumShizukuManager.setActionMessage(context, res.reason)
                                HUI.showToast(res.reason)
                            }
                        }
                    }
                },
                onDismiss = { showPairingDialog = false }
            )
        }

        if (showConnectDialog) {
            val defaultHost = connectEndpoints.firstOrNull()?.host ?: "127.0.0.1"
            val defaultPort = connectEndpoints.firstOrNull()?.port?.toString().orEmpty()
            val manualCmd = remember(context) { ShizukuStarterSpec.buildAdbStartCommand(context) }
            LadbConnectDialog(
                discoveredEndpoints = connectEndpoints.map { "${it.host}:${it.port}" },
                initialHost = defaultHost,
                initialPort = defaultPort,
                manualAdbCommand = manualCmd,
                onCopyCommand = {
                    HUI.copyText("adb shell $manualCmd")
                    HUI.showToast(R.string.msg_copied)
                },
                onOpenDevOptions = {
                    runCatching {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                },
                onConnect = { host, port ->
                    scope.launch {
                        when (val res = AdbPairingManager.connectAndStartServer(context, host, port)) {
                            is AdbOperationResult.Success -> {
                                SanctumShizukuManager.recordLadbConnected(context, host, port)
                                SanctumShizukuManager.recordServerStarted(
                                    startedWith = "Wireless debugging (LADB)",
                                    transport = "Wireless ADB TLS",
                                    host = host,
                                    port = port,
                                    context = context
                                )
                                SanctumShizukuManager.setActionMessage(context, res.message)
                                showConnectDialog = false
                            }
                            is AdbOperationResult.Error -> {
                                SanctumShizukuManager.setActionMessage(context, res.reason)
                                HUI.showToast(res.reason)
                            }
                        }
                    }
                },
                onDismiss = { showConnectDialog = false }
            )
        }
    }

    @Composable
    private fun TechCircuitHeader(
        onRefresh: () -> Unit,
        onClose: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        val cyan = colors.accent
        val frameBorder = colors.glassBorderStrong
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(colors.glassPanel)
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                val stroke = 1.4.dp.toPx()
                val chamfer = 14.dp.toPx()

                // Outer futuristic beveled tech frame
                val borderPath = Path().apply {
                    moveTo(chamfer, stroke)
                    lineTo(w - chamfer, stroke)
                    lineTo(w - stroke, chamfer)
                    lineTo(w - stroke, h - chamfer)
                    lineTo(w - chamfer, h - stroke)
                    lineTo(chamfer, h - stroke)
                    lineTo(stroke, h - chamfer)
                    lineTo(stroke, chamfer)
                    close()
                }
                drawPath(borderPath, color = frameBorder, style = Stroke(width = stroke))

                // Corner circuit motif traces
                val traceAlpha = cyan.copy(alpha = 0.65f)
                drawLine(traceAlpha, Offset(18f, h * 0.25f), Offset(46f, h * 0.25f), strokeWidth = 1.2.dp.toPx())
                drawCircle(cyan, radius = 2.4.dp.toPx(), center = Offset(48f, h * 0.25f))
                drawLine(traceAlpha, Offset(w - 18f, h * 0.75f), Offset(w - 50f, h * 0.75f), strokeWidth = 1.2.dp.toPx())
                drawCircle(cyan, radius = 2.4.dp.toPx(), center = Offset(w - 52f, h * 0.75f))
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = stringResource(android.R.string.cancel),
                        tint = cyan
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.sanctum_shizuku_header_brand),
                        fontFamily = PixelifySansFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        letterSpacing = 2.sp,
                        color = cyan
                    )
                    Text(
                        text = stringResource(R.string.sanctum_shizuku_header_sub),
                        fontFamily = Vt323FontFamily,
                        fontSize = 13.sp,
                        letterSpacing = 1.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRefresh, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.sanctum_shizuku_refresh),
                        tint = cyan
                    )
                }
            }
        }
    }

    @Composable
    private fun ExternalShizukuConflictBanner(
        running: Boolean,
        onOpenAppSettings: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = colors.dangerBg,
            border = BorderStroke(1.dp, colors.danger.copy(alpha = 0.75f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = colors.danger,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            if (running) R.string.sanctum_shizuku_conflict_running_title
                            else R.string.sanctum_shizuku_conflict_installed_title
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.dangerText
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.sanctum_shizuku_conflict_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                TextButton(onClick = onOpenAppSettings) {
                    Text(
                        text = stringResource(R.string.sanctum_shizuku_inspect),
                        color = colors.dangerText
                    )
                }
            }
        }
    }

    @Composable
    private fun MechanicalShizukuButton(
        edgeGlowing: Boolean,
        connected: Boolean,
        serverRunning: Boolean,
        onClick: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        val cyan = colors.accent
        val mutedEdge = Color(0xFF31496E)
        val innerSurface = if (edgeGlowing) Color(0xFF0C1E38) else Color(0xFF0A1426)

        Box(
            modifier = Modifier
                .size(226.dp)
                .clip(CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = size.minDimension / 2f
                val center = Offset(size.width / 2f, size.height / 2f)

                if (edgeGlowing) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                cyan.copy(alpha = 0.28f),
                                cyan.copy(alpha = 0.12f),
                                Color.Transparent
                            ),
                            center = center,
                            radius = r
                        ),
                        radius = r,
                        center = center
                    )
                }

                // Core disc
                drawCircle(
                    color = innerSurface,
                    radius = r - 18.dp.toPx(),
                    center = center
                )

                // Outer mechanical segmented arcs
                val outerRingColor = if (edgeGlowing) cyan else mutedEdge
                val outerRadius = r - 6.dp.toPx()
                val arcSize = Size(outerRadius * 2f, outerRadius * 2f)
                val arcTopLeft = Offset(center.x - outerRadius, center.y - outerRadius)
                for (i in 0 until 4) {
                    drawArc(
                        color = outerRingColor,
                        startAngle = i * 90f + 10f,
                        sweepAngle = 70f,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Butt)
                    )
                }

                // Inner mechanical ring
                val midRadius = r - 16.dp.toPx()
                drawCircle(
                    color = if (edgeGlowing) cyan.copy(alpha = 0.85f) else mutedEdge.copy(alpha = 0.65f),
                    radius = midRadius,
                    center = center,
                    style = Stroke(width = 1.6.dp.toPx())
                )

                // Mechanical radial ticks around the bezel
                val tickInner = r - 14.dp.toPx()
                val tickOuter = r - 9.dp.toPx()
                for (deg in 0 until 360 step 15) {
                    val rad = Math.toRadians(deg.toDouble())
                    val p1 = Offset(
                        center.x + (cos(rad) * tickInner).toFloat(),
                        center.y + (sin(rad) * tickInner).toFloat()
                    )
                    val p2 = Offset(
                        center.x + (cos(rad) * tickOuter).toFloat(),
                        center.y + (sin(rad) * tickOuter).toFloat()
                    )
                    drawLine(
                        color = if (edgeGlowing) cyan.copy(alpha = 0.9f) else mutedEdge.copy(alpha = 0.5f),
                        start = p1,
                        end = p2,
                        strokeWidth = if (deg % 45 == 0) 2.2.dp.toPx() else 1.dp.toPx()
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(24.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Fingerprint,
                    contentDescription = null,
                    tint = if (edgeGlowing) cyan else Color(0xFF6E8098),
                    modifier = Modifier.size(44.dp)
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(
                        if (serverRunning) R.string.sanctum_shizuku_tap_to_stop
                        else R.string.sanctum_shizuku_tap_to_start
                    ),
                    fontFamily = PixelifySansFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = if (edgeGlowing) cyan else Color(0xFFEEF5FF),
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(
                        if (connected) R.string.sanctum_shizuku_state_connected
                        else R.string.sanctum_shizuku_state_disconnected
                    ),
                    fontFamily = Vt323FontFamily,
                    fontSize = 15.sp,
                    color = if (connected) cyan else colors.danger,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = stringResource(
                        if (serverRunning) R.string.sanctum_shizuku_service_running
                        else R.string.sanctum_shizuku_service_off
                    ),
                    fontFamily = Vt323FontFamily,
                    fontSize = 14.sp,
                    color = if (serverRunning) cyan else colors.danger,
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    @Composable
    private fun DiagnosticsPanelCard(diagnostics: SanctumShizukuDiagnostics?) {
        val colors = SanctumTheme.colors
        val cyan = colors.accent
        val red = colors.danger
        val muted = MaterialTheme.colorScheme.onSurfaceVariant

        GlassCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.sanctum_shizuku_diagnostics_header),
                    fontFamily = PixelifySansFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = cyan
                )
                HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.5f))

                if (diagnostics == null) {
                    Text(
                        text = stringResource(R.string.sanctum_shizuku_diagnostics_probing),
                        fontFamily = Vt323FontFamily,
                        fontSize = 16.sp,
                        color = muted
                    )
                } else {
                    val items = listOf(
                        Triple(stringResource(R.string.diag_label_app), diagnostics.appLabel, cyan),
                        Triple(
                            stringResource(R.string.diag_label_server),
                            diagnostics.serverStatusText,
                            if (diagnostics.serverRunning) cyan else red
                        ),
                        Triple(
                            stringResource(R.string.diag_label_api_version),
                            diagnostics.apiVersionText,
                            if (diagnostics.apiVersionAvailable) cyan else red
                        ),
                        Triple(
                            stringResource(R.string.diag_label_uid),
                            diagnostics.uidText,
                            if (diagnostics.uidAvailable) cyan else red
                        ),
                        Triple(
                            stringResource(R.string.diag_label_permission),
                            diagnostics.permissionText,
                            if (diagnostics.permissionGranted) cyan else red
                        ),
                        Triple(
                            stringResource(R.string.diag_label_ladb),
                            diagnostics.ladbStatusText,
                            if (diagnostics.ladbConnected) cyan else red
                        ),
                        Triple(
                            stringResource(R.string.diag_label_started_with),
                            diagnostics.startedWithText,
                            if (diagnostics.serverRunning) cyan else red
                        ),
                        Triple(
                            stringResource(R.string.diag_label_transport),
                            diagnostics.transportText,
                            if (diagnostics.serverRunning) cyan else red
                        ),
                        Triple(
                            stringResource(R.string.diag_label_process_killer),
                            diagnostics.processKillerText,
                            if (diagnostics.processKillerText == "N/A") cyan else muted
                        ),
                        Triple(
                            stringResource(R.string.diag_label_local_network),
                            diagnostics.localNetworkText,
                            cyan
                        )
                    )

                    for (pairIndex in items.indices step 2) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            DiagnosticCell(
                                label = items[pairIndex].first,
                                value = items[pairIndex].second,
                                valueColor = items[pairIndex].third,
                                modifier = Modifier.weight(1f)
                            )
                            if (pairIndex + 1 < items.size) {
                                DiagnosticCell(
                                    label = items[pairIndex + 1].first,
                                    value = items[pairIndex + 1].second,
                                    valueColor = items[pairIndex + 1].third,
                                    modifier = Modifier.weight(1f)
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun DiagnosticCell(
        label: String,
        value: String,
        valueColor: Color,
        modifier: Modifier = Modifier
    ) {
        Column(modifier = modifier) {
            Text(
                text = label,
                fontFamily = PixelifySansFontFamily,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                fontFamily = Vt323FontFamily,
                fontSize = 17.sp,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    @Composable
    private fun AuthorizedThirdPartyClientsCard(
        clients: List<ClientPermissionStore.ClientRecord>,
        onToggle: (ClientPermissionStore.ClientRecord, Boolean) -> Unit
    ) {
        val context = LocalContext.current
        val colors = SanctumTheme.colors
        val pm = context.packageManager

        GlassCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.sanctum_shizuku_clients_title),
                    fontFamily = PixelifySansFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = colors.accent
                )
                Text(
                    text = stringResource(R.string.sanctum_shizuku_clients_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.45f))

                if (clients.isEmpty()) {
                    Text(
                        text = stringResource(R.string.sanctum_shizuku_clients_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    clients.forEach { record ->
                        val appName = remember(record.packageName) {
                            runCatching {
                                val info = pm.getApplicationInfo(record.packageName, 0)
                                pm.getApplicationLabel(info).toString()
                            }.getOrElse { record.packageName }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = appName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${record.packageName} • UID ${record.lastSeenUid}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = record.isAllowed(),
                                onCheckedChange = { allowed -> onToggle(record, allowed) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = colors.accent,
                                    uncheckedThumbColor = colors.neutralDot,
                                    uncheckedTrackColor = colors.disabledTrack
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun LadbPairingDialog(
        pairingEndpoints: List<String>,
        onOpenDevOptions: () -> Unit,
        onPair: (host: String, port: Int, code: String) -> Unit,
        onDismiss: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        var host by remember { mutableStateOf("127.0.0.1") }
        var portText by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = colors.glassDialog,
            title = { Text(text = stringResource(R.string.sanctum_shizuku_pair_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.sanctum_shizuku_pair_dialog_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (pairingEndpoints.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.sanctum_shizuku_discovered_ports),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent
                        )
                        pairingEndpoints.forEach { endpoint ->
                            OutlinedButton(
                                onClick = {
                                    val parts = endpoint.split(':')
                                    if (parts.size == 2) {
                                        host = parts[0]
                                        portText = parts[1]
                                    }
                                },
                                border = BorderStroke(1.dp, colors.glassBorderStrong)
                            ) {
                                Text(text = endpoint)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text(text = stringResource(R.string.sanctum_shizuku_host_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter { ch -> ch.isDigit() } },
                        label = { Text(text = stringResource(R.string.sanctum_shizuku_port_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.filter { ch -> ch.isDigit() }.take(6) },
                        label = { Text(text = stringResource(R.string.sanctum_shizuku_code_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = onOpenDevOptions) {
                        Icon(imageVector = Icons.Outlined.Settings, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = stringResource(R.string.sanctum_shizuku_open_dev_options))
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val port = portText.toIntOrNull() ?: -1
                        onPair(host, port, code)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent
                    )
                ) {
                    Text(text = stringResource(R.string.sanctum_shizuku_pair_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(android.R.string.cancel))
                }
            }
        )
    }

    @Composable
    private fun LadbConnectDialog(
        discoveredEndpoints: List<String>,
        initialHost: String,
        initialPort: String,
        manualAdbCommand: String,
        onCopyCommand: () -> Unit,
        onOpenDevOptions: () -> Unit,
        onConnect: (host: String, port: Int) -> Unit,
        onDismiss: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        var host by remember { mutableStateOf(initialHost) }
        var portText by remember { mutableStateOf(initialPort) }

        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = colors.glassDialog,
            title = { Text(text = stringResource(R.string.sanctum_shizuku_connect_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.sanctum_shizuku_connect_dialog_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (discoveredEndpoints.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.sanctum_shizuku_discovered_ports),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent
                        )
                        discoveredEndpoints.forEach { endpoint ->
                            OutlinedButton(
                                onClick = {
                                    val parts = endpoint.split(':')
                                    if (parts.size == 2) {
                                        host = parts[0]
                                        portText = parts[1]
                                    }
                                },
                                border = BorderStroke(1.dp, colors.glassBorderStrong)
                            ) {
                                Text(text = endpoint)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text(text = stringResource(R.string.sanctum_shizuku_host_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter { ch -> ch.isDigit() } },
                        label = { Text(text = stringResource(R.string.sanctum_shizuku_port_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onOpenDevOptions) {
                            Icon(imageVector = Icons.Outlined.Settings, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(text = stringResource(R.string.sanctum_shizuku_open_dev_options))
                        }
                        TextButton(onClick = onCopyCommand) {
                            Icon(imageVector = Icons.Outlined.ContentCopy, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(text = stringResource(R.string.sanctum_shizuku_copy_adb_cmd))
                        }
                    }
                    Text(
                        text = "adb shell $manualAdbCommand",
                        fontFamily = Vt323FontFamily,
                        fontSize = 13.sp,
                        color = colors.accent
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val port = portText.toIntOrNull() ?: -1
                        onConnect(host, port)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent
                    )
                ) {
                    Text(text = stringResource(R.string.sanctum_shizuku_connect_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(android.R.string.cancel))
                }
            }
        )
    }
}
