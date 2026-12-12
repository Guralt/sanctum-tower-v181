package com.sanctum.tower.vpn.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.fragment.findNavController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sanctum.tower.R
import com.sanctum.tower.shield.BlocklistManager
import com.sanctum.tower.shield.DirectTestResult
import com.sanctum.tower.shield.DnsLeakTestHelper
import com.sanctum.tower.shield.DnsLeakTestResult
import com.sanctum.tower.shield.DnsProxyEndpoint
import com.sanctum.tower.shield.DohProvider
import com.sanctum.tower.shield.PrivateDnsHelper
import com.sanctum.tower.shield.ShieldCategory
import com.sanctum.tower.shield.ShieldMode
import com.sanctum.tower.shield.ShieldTestHelper
import com.sanctum.tower.shield.ShieldUpdateWorker
import com.sanctum.tower.shield.ShieldVault
import com.sanctum.tower.shield.SystemTestResult
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.*
import com.sanctum.tower.utils.HUI
import com.sanctum.tower.vpn.api.ServerLatencyProber
import com.sanctum.tower.vpn.api.WireGuardConfigParser
import com.sanctum.tower.vpn.model.*
import com.sanctum.tower.vpn.service.SanctumVpnService
import com.sanctum.tower.vpn.storage.VpnVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

private const val MAX_CONF_ENTRY_BYTES = 1024 * 1024 // 1 MB

private data class ProtocolOption(val protocol: VpnProtocol, val title: String, val desc: String)
private data class BatchImportResult(val imported: List<WireGuardProfile>, val failedNames: List<String>)
private enum class PendingVpnPrepareAction { CONNECT_VPN, START_SHIELD }

class VpnFragment : MainFragment() {

    private lateinit var vault: VpnVault
    private var pendingPrepareAction = PendingVpnPrepareAction.CONNECT_VPN
    private var activeTabIndex = 0
    private var lastNavTime = 0L
    private var draftFlushProvider: (() -> MirageSettings)? = null

    private val vpnPrepareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val ctx = context ?: return@registerForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            when (pendingPrepareAction) {
                PendingVpnPrepareAction.CONNECT_VPN -> startVpnService()
                PendingVpnPrepareAction.START_SHIELD -> SanctumVpnService.startStandaloneShield(ctx)
            }
        } else {
            if (pendingPrepareAction == PendingVpnPrepareAction.START_SHIELD) {
                ShieldVault.get(ctx).setMode(ShieldMode.OFF)
                ShieldUpdateWorker.syncSchedule(ctx)
            }
            HUI.showToast(R.string.vpn_prepare_failed)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        vault = VpnVault.get(ctx)

        return ComposeView(ctx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    VpnScreen(
                        onConnectClick = { handleConnectClick() },
                        onDisconnectClick = { handleDisconnectClick() },
                        onOpenSystemVpnSettings = {
                            if (!isAdded) return@VpnScreen
                            runCatching {
                                startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        },
                        onActivateShield = { handleShieldActivate() },
                        onDeactivateShield = {
                            context?.let { SanctumVpnService.stopStandaloneShield(it) }
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isAdded || !isResumed) return
        val ctx = context ?: return
        val mode = ShieldVault.get(ctx).getMode()
        if (mode.isEnabled) {
            SanctumVpnService.refreshShieldIfActive(ctx)
        }
    }

    private fun handleConnectClick() {
        val ctx = context ?: return
        if (!isAdded) return
        draftFlushProvider?.invoke()?.let { flushed ->
            vault.saveMirageSettings(flushed)
        }
        if (SanctumVpnService.isAnotherVpnActive(ctx)) {
            val hostActivity = super.getActivity() ?: return
            val conflictName = getString(R.string.vpn_conflict_proton_app)
            MaterialAlertDialogBuilder(hostActivity)
                .setTitle(R.string.vpn_conflict_title)
                .setMessage(getString(R.string.vpn_conflict_msg, conflictName))
                .setPositiveButton(R.string.action_continue) { _, _ ->
                    requestVpnPermissionAndStart(PendingVpnPrepareAction.CONNECT_VPN)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        } else {
            requestVpnPermissionAndStart(PendingVpnPrepareAction.CONNECT_VPN)
        }
    }

    private fun handleShieldActivate() {
        val ctx = context ?: return
        if (!isAdded) return
        val vpnState = SanctumVpnService.runtimeState.value.state
        if (vpnState == VpnTunnelState.CONNECTED || vpnState == VpnTunnelState.CONNECTING) {
            SanctumVpnService.refreshShieldIfActive(ctx)
            return
        }
        if (SanctumVpnService.isAnotherVpnActive(ctx)) {
            val hostActivity = super.getActivity() ?: return
            val conflictName = getString(R.string.vpn_conflict_proton_app)
            MaterialAlertDialogBuilder(hostActivity)
                .setTitle(R.string.vpn_conflict_title)
                .setMessage(getString(R.string.vpn_conflict_msg, conflictName))
                .setPositiveButton(R.string.action_continue) { _, _ ->
                    requestVpnPermissionAndStart(PendingVpnPrepareAction.START_SHIELD)
                }
                .setNegativeButton(android.R.string.cancel) { _, _ ->
                    ShieldVault.get(ctx).setMode(ShieldMode.OFF)
                    ShieldUpdateWorker.syncSchedule(ctx)
                }
                .show()
        } else {
            requestVpnPermissionAndStart(PendingVpnPrepareAction.START_SHIELD)
        }
    }

    private fun requestVpnPermissionAndStart(action: PendingVpnPrepareAction) {
        val ctx = context ?: return
        pendingPrepareAction = action
        val prepareIntent = VpnService.prepare(ctx)
        if (prepareIntent != null) {
            if (!isAdded) return
            vpnPrepareLauncher.launch(prepareIntent)
        } else {
            when (action) {
                PendingVpnPrepareAction.CONNECT_VPN -> startVpnService()
                PendingVpnPrepareAction.START_SHIELD -> SanctumVpnService.startStandaloneShield(ctx)
            }
        }
    }

    private fun startVpnService() {
        val ctx = context ?: return
        SanctumVpnService.startService(ctx)
    }

    private fun handleDisconnectClick() {
        val ctx = context ?: return
        SanctumVpnService.stopService(ctx)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun VpnScreen(
        onConnectClick: () -> Unit,
        onDisconnectClick: () -> Unit,
        onOpenSystemVpnSettings: () -> Unit,
        onActivateShield: () -> Unit,
        onDeactivateShield: () -> Unit
    ) {
        val runtimeState by SanctumVpnService.runtimeState.collectAsState()
        val mirageDiagnostics by SanctumVpnService.mirageDiagnostics.collectAsState()
        var selectedTab by remember { mutableIntStateOf(activeTabIndex.coerceIn(0, 4)) }
        var settings by remember { mutableStateOf(vault.getSettings()) }
        var mirageSettings by remember { mutableStateOf(vault.getMirageSettings()) }
        var profiles by remember { mutableStateOf(vault.getProfiles()) }

        val context = LocalContext.current
        val coroutineScope = rememberCoroutineScope()
        val lifecycleOwner = viewLifecycleOwner

        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && isAdded) {
                    settings = vault.getSettings()
                    mirageSettings = vault.getMirageSettings()
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }

        val confPickerLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments()
        ) { uris: List<Uri> ->
            if (uris.isNotEmpty()) {
                coroutineScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        importWireGuardUris(context.applicationContext, uris)
                    }
                    if (!isAdded) return@launch
                    if (result.imported.isNotEmpty()) {
                        profiles = vault.getProfiles()
                        settings = settings.copy(selectedProfileId = result.imported.first().id)
                        vault.saveSettings(settings)
                        val msg = when {
                            result.failedNames.isEmpty() && result.imported.size == 1 ->
                                context.getString(R.string.vpn_import_conf_success, result.imported.first().name)
                            result.failedNames.isEmpty() ->
                                context.getString(R.string.vpn_import_batch_success, result.imported.size)
                            else -> {
                                val failedPreview = if (result.failedNames.size <= 5) {
                                    result.failedNames.joinToString(", ")
                                } else {
                                    result.failedNames.take(5).joinToString(", ") + ", …"
                                }
                                context.getString(
                                    R.string.vpn_import_batch_partial,
                                    result.imported.size,
                                    result.failedNames.size,
                                    failedPreview
                                )
                            }
                        }
                        HUI.showToast(msg)
                    } else {
                        HUI.showToast(R.string.vpn_import_conf_invalid)
                    }
                }
            }
        }

        val colors = SanctumTheme.colors
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
        ) {
            // Navigation Tabs
                PrimaryScrollableTabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = colors.tabBarBg,
                    contentColor = colors.accent,
                    edgePadding = 12.dp
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = {
                            selectedTab = 0
                            activeTabIndex = 0
                        },
                        text = {
                            Text(
                                text = stringResource(R.string.title_vpn_connection),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = {
                            selectedTab = 1
                            activeTabIndex = 1
                        },
                        text = {
                            Text(
                                text = stringResource(R.string.title_vpn_protocols),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                    Tab(
                        selected = selectedTab == 2,
                        onClick = {
                            selectedTab = 2
                            activeTabIndex = 2
                        },
                        text = {
                            Text(
                                text = stringResource(R.string.title_vpn_protection),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                    Tab(
                        selected = selectedTab == 3,
                        onClick = {
                            selectedTab = 3
                            activeTabIndex = 3
                        },
                        text = {
                            Text(
                                text = stringResource(R.string.title_vpn_routing),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                    Tab(
                        selected = selectedTab == 4,
                        onClick = {
                            selectedTab = 4
                            activeTabIndex = 4
                        },
                        text = {
                            Text(
                                text = stringResource(R.string.title_vpn_advanced),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f)
                ) {
                    when (selectedTab) {
                        0 -> ConnectionTabContent(
                            runtimeState = runtimeState,
                            mirageDiagnostics = mirageDiagnostics,
                            settings = settings,
                            mirageSettings = mirageSettings,
                            profiles = profiles,
                            onConnectClick = {
                                draftFlushProvider?.invoke()?.let { flushed ->
                                    mirageSettings = flushed
                                    vault.saveMirageSettings(flushed)
                                }
                                onConnectClick()
                            },
                            onDisconnectClick = onDisconnectClick,
                            onOpenSystemVpnSettings = onOpenSystemVpnSettings,
                            onMirageSettingsChange = { updated ->
                                mirageSettings = updated
                                vault.saveMirageSettings(updated)
                            },
                            onRegisterDraftFlush = { provider ->
                                draftFlushProvider = provider
                            },
                            onCountrySelected = { code ->
                                val updated = settings.copy(selectedCountry = code, selectedProfileId = null)
                                settings = updated
                                vault.saveSettings(updated)
                            },
                            onProfileSelected = { profileId ->
                                val updated = settings.copy(selectedProfileId = profileId)
                                settings = updated
                                vault.saveSettings(updated)
                            },
                            onImportConfClick = { confPickerLauncher.launch(arrayOf("*/*")) },
                            onDeleteProfile = { profileId ->
                                vault.deleteProfile(profileId)
                                profiles = vault.getProfiles()
                                settings = vault.getSettings()
                            }
                        )

                        1 -> ProtocolsTabContent(
                            settings = settings,
                            onSettingsChange = { updated ->
                                settings = updated
                                vault.saveSettings(updated)
                            }
                        )

                        2 -> ProtectionTabContent(
                            settings = settings,
                            onSettingsChange = { updated ->
                                settings = updated
                                vault.saveSettings(updated)
                            },
                            onOpenSystemVpnSettings = onOpenSystemVpnSettings,
                            onOpenAppsWithTrackers = { openAppsWithTrackers() },
                            onActivateShield = onActivateShield,
                            onDeactivateShield = onDeactivateShield
                        )

                        3 -> RoutingTabContent(
                            settings = settings,
                            onSettingsChange = { updated ->
                                settings = updated
                                vault.saveSettings(updated)
                            },
                            onOpenRouterSettings = { openRouterSettings() },
                            onOpenSplitTunneling = { openSplitTunnelSettings() }
                        )

                        4 -> AdvancedTabContent(
                            settings = settings,
                            onSettingsChange = { updated ->
                                settings = updated
                                vault.saveSettings(updated)
                            }
                        )
                    }
            }
        }
    }

    // ==========================================
    // Tab 1: Connection & Country Choice
    // ==========================================

    @Composable
    private fun ConnectionTabContent(
        runtimeState: VpnRuntimeState,
        mirageDiagnostics: MirageDiagnosticsState,
        settings: VpnSettings,
        mirageSettings: MirageSettings,
        profiles: List<WireGuardProfile>,
        onConnectClick: () -> Unit,
        onDisconnectClick: () -> Unit,
        onOpenSystemVpnSettings: () -> Unit,
        onMirageSettingsChange: (MirageSettings) -> Unit,
        onRegisterDraftFlush: (((() -> MirageSettings))?) -> Unit,
        onCountrySelected: (String) -> Unit,
        onProfileSelected: (String) -> Unit,
        onImportConfClick: () -> Unit,
        onDeleteProfile: (String) -> Unit
    ) {

        val context = LocalContext.current
        val lifecycleOwner = viewLifecycleOwner
        var isKillSwitchActive by remember { mutableStateOf(isSystemKillSwitchActive(context)) }
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && isAdded) {
                    isKillSwitchActive = isSystemKillSwitchActive(context)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        val coroutineScope = rememberCoroutineScope()
        val latencyEntries by ServerLatencyProber.entries.collectAsState()
        val isProbing by ServerLatencyProber.isProbing.collectAsState()
        val lastBatchAllFailed by ServerLatencyProber.lastBatchAllFailed.collectAsState()

        val sortedProfiles = remember(profiles, latencyEntries) {
            profiles.sortedWith(
                compareBy<WireGuardProfile> { profile ->
                    val host = ServerLatencyProber.extractHost(profile.endpoint)
                    latencyEntries[host]?.latencyMs ?: Long.MAX_VALUE
                }.thenBy { it.name.lowercase(Locale.US) }
            )
        }

        val bestMeasuredProfile = remember(sortedProfiles, latencyEntries) {
            sortedProfiles.firstNotNullOfOrNull { profile ->
                val host = ServerLatencyProber.extractHost(profile.endpoint)
                val ms = latencyEntries[host]?.latencyMs ?: return@firstNotNullOfOrNull null
                profile to ms
            }
        }

        val bottomDockPadding = rememberBottomDockPaddingDp()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 12.dp,
                end = 16.dp,
                bottom = 12.dp + bottomDockPadding
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Live Status Card
            item {
                StatusOverviewCard(
                    runtimeState = runtimeState,
                    settings = settings,
                    mirageSettings = mirageSettings,
                    profiles = profiles,
                    onConnectClick = onConnectClick,
                    onDisconnectClick = onDisconnectClick
                )
            }

            item {
                AccessProtocolSelectorCard(
                    selectedProtocol = mirageSettings.accessProtocol,
                    onSelectProtocol = { proto ->
                        onMirageSettingsChange(mirageSettings.copy(accessProtocol = proto))
                    }
                )
            }

            item {
                CollapsibleCoreParametersCard(
                    settings = mirageSettings,
                    diagnostics = mirageDiagnostics,
                    onCancelSweep = onDisconnectClick,
                    onRegisterDraftFlush = onRegisterDraftFlush,
                    onSaveSettings = { updated ->
                        onMirageSettingsChange(updated)
                        if (updated.accessProtocol == MirageAccessProtocol.XRAY) {
                            SanctumVpnService.reloadXrayIfActive(context)
                        }
                    }
                )
            }

            if (mirageSettings.accessProtocol != MirageAccessProtocol.WIREGUARD ||
                runtimeState.accessProtocol != MirageAccessProtocol.WIREGUARD
            ) {
                item {
                    MirageDiagnosticsCard(diagnostics = mirageDiagnostics)
                }
            }

            if (!isKillSwitchActive) {
                item {
                    LockdownWarningBanner(onOpenSystemVpnSettings = onOpenSystemVpnSettings)
                }
            }

            if (!settings.ipv6Support) {
                item {
                    Ipv6OffWarningBanner()
                }
            }

            if (mirageSettings.accessProtocol == MirageAccessProtocol.WIREGUARD) {
                // Servers Section
                item {
                val colors = SanctumTheme.colors
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, bottom = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.vpn_servers_header),
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.accent,
                            fontWeight = FontWeight.Bold
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = onImportConfClick) {
                                Icon(imageVector = Icons.Outlined.FileDownload, contentDescription = null, tint = colors.accent)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(text = stringResource(R.string.vpn_import_conf_button), color = colors.accent)
                            }
                        }
                    }

                    if (profiles.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.vpn_latency_honesty_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
                        )
                        if (lastBatchAllFailed && !isProbing) {
                            Text(
                                text = stringResource(R.string.vpn_latency_probe_unavailable_note),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.warning,
                                modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            if (profiles.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.vpn_no_profiles),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            } else {
                // Fastest (Auto) option powered by real TCP 443 latency probing
                item(key = "fastest_auto") {
                    val colors = SanctumTheme.colors
                    val isFastestSelected = settings.selectedProfileId == null &&
                        settings.selectedCountry.equals(VpnSettings.FASTEST_SERVER_CODE, ignoreCase = true)
                    val isFastestConnecting = isFastestSelected &&
                        runtimeState.state == VpnTunnelState.CONNECTING
                    var lastTapMs by remember { mutableLongStateOf(0L) }

                    val fastestSubtitle = when {
                        bestMeasuredProfile != null -> stringResource(
                            R.string.vpn_fastest_best_subtitle,
                            bestMeasuredProfile.first.name,
                            bestMeasuredProfile.second
                        )
                        isProbing -> stringResource(R.string.vpn_latency_probing)
                        else -> stringResource(R.string.vpn_fastest_auto_subtitle)
                    }

                    GlassCard(
                        modifier = Modifier.clickable {
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastTapMs <= 350L) {
                                lastTapMs = 0L
                                onCountrySelected(VpnSettings.FASTEST_SERVER_CODE)
                                onConnectClick()
                            } else {
                                lastTapMs = now
                                onCountrySelected(VpnSettings.FASTEST_SERVER_CODE)
                                coroutineScope.launch {
                                    val freshProfiles = vault.getProfiles()
                                    val profileHosts = freshProfiles.map { ServerLatencyProber.extractHost(it.endpoint) }.filter { it.isNotBlank() }.distinct()
                                    ServerLatencyProber.probeTargets(
                                        context = context,
                                        hosts = profileHosts,
                                        forceRefresh = true
                                    )
                                }
                            }
                        }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isFastestSelected,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = colors.accent)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.vpn_country_fastest),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = fastestSubtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (bestMeasuredProfile != null) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            if (isFastestConnecting) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.warningAmber
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.vpn_row_connecting),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.warningAmber
                                    )
                                }
                            } else {
                                val bestMs = bestMeasuredProfile?.second
                                val latencyText = if (bestMs != null) {
                                    stringResource(R.string.vpn_latency_ms, bestMs)
                                } else {
                                    stringResource(R.string.vpn_latency_unknown)
                                }
                                LatencyBadge(
                                    text = latencyText,
                                    latencyMs = bestMs
                                )
                            }
                        }
                    }
                }

                items(sortedProfiles, key = { it.id }) { p ->
                    val colors = SanctumTheme.colors
                    val isSelected = settings.selectedProfileId == p.id
                    val isRowConnecting = isSelected && runtimeState.state == VpnTunnelState.CONNECTING
                    val host = remember(p.endpoint) { ServerLatencyProber.extractHost(p.endpoint) }
                    val measuredMs = latencyEntries[host]?.latencyMs
                    var lastTapMs by remember(p.id) { mutableLongStateOf(0L) }

                    GlassCard(
                        modifier = Modifier.clickable {
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastTapMs <= 350L) {
                                lastTapMs = 0L
                                onProfileSelected(p.id)
                                onConnectClick()
                            } else {
                                lastTapMs = now
                                onProfileSelected(p.id)
                            }
                        }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = colors.accent)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = p.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${p.endpoint} • ${p.interfaceAddress}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            if (isRowConnecting) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.warningAmber
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(R.string.vpn_row_connecting),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.warningAmber
                                    )
                                }
                            } else {
                                val latencyText = if (measuredMs != null) {
                                    stringResource(R.string.vpn_latency_ms, measuredMs)
                                } else {
                                    stringResource(R.string.vpn_latency_unknown)
                                }
                                LatencyBadge(
                                    text = latencyText,
                                    latencyMs = measuredMs
                                )
                            }
                            IconButton(onClick = { onDeleteProfile(p.id) }) {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = stringResource(R.string.vpn_delete_profile),
                                    tint = colors.danger
                                )
                            }
                        }
                    }
                }
            }
            }
            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }

    @Composable
    private fun LatencyBadge(
        text: String,
        latencyMs: Long?
    ) {
        val colors = SanctumTheme.colors
        val textColor = when {
            latencyMs == null -> MaterialTheme.colorScheme.onSurfaceVariant
            latencyMs >= 200L -> colors.warningAmber
            else -> colors.accent
        }
        val bgColor = when {
            latencyMs == null -> colors.chipBg
            latencyMs >= 200L -> colors.warningAmber.copy(alpha = 0.16f)
            else -> colors.accent.copy(alpha = 0.16f)
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(bgColor)
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = textColor
            )
        }
    }

    @Composable
    private fun StatusOverviewCard(
        runtimeState: VpnRuntimeState,
        settings: VpnSettings,
        mirageSettings: MirageSettings,
        profiles: List<WireGuardProfile>,
        onConnectClick: () -> Unit,
        onDisconnectClick: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        val isConnected = runtimeState.state == VpnTunnelState.CONNECTED
        val isConnecting = runtimeState.state == VpnTunnelState.CONNECTING
        val isError = runtimeState.state == VpnTunnelState.ERROR

        GlassCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    when {
                                        isConnected -> colors.accent
                                        isConnecting -> colors.warningAmber
                                        isError -> colors.danger
                                        else -> colors.neutralDot
                                    }
                                )
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = when {
                                isConnected -> stringResource(R.string.oneclick_vpn_status_protected)
                                isConnecting -> stringResource(R.string.oneclick_vpn_status_connecting)
                                isError -> stringResource(R.string.oneclick_vpn_status_error)
                                else -> stringResource(R.string.oneclick_vpn_status_unprotected)
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = when {
                                isConnected -> colors.accent
                                isError -> colors.danger
                                else -> MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }

                    if (isConnected || isConnecting) {
                        OutlinedButton(
                            onClick = onDisconnectClick,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.danger),
                            border = BorderStroke(1.dp, colors.danger.copy(alpha = 0.5f))
                        ) {
                            Text(
                                text = stringResource(
                                    if (isConnecting) R.string.sanctum_tap_start_cancel
                                    else R.string.oneclick_vpn_disconnect
                                ),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Button(
                            onClick = onConnectClick,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.onAccent
                            )
                        ) {
                            Text(
                                text = stringResource(R.string.oneclick_vpn_connect),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                val selectedProfile = settings.selectedProfileId?.let { id ->
                    profiles.find { it.id == id }
                }
                val displayProto = if (isConnected || isConnecting) {
                    runtimeState.accessProtocol
                } else {
                    mirageSettings.accessProtocol
                }
                val activeServer = runtimeState.serverName ?: when (displayProto) {
                    MirageAccessProtocol.BYEDPI -> stringResource(R.string.mirage_proto_byedpi)
                    MirageAccessProtocol.TUNNEL_CORE -> mirageSettings.tunnelCoreConfig.sshHost
                        .ifBlank { stringResource(R.string.mirage_proto_tunnel_core) }
                    MirageAccessProtocol.SLOWDNS -> {
                        if (mirageSettings.slowDnsMode == SlowDnsMode.EXPERIMENTAL) {
                            mirageSettings.slowDnsExperimentalConfig.host
                                .ifBlank { mirageSettings.slowDnsExperimentalConfig.hostSlowDns }
                                .ifBlank { stringResource(R.string.mirage_proto_slowdns) }
                        } else {
                            mirageSettings.slowDnsPreviewConfig.nameserverDomain
                                .ifBlank { stringResource(R.string.mirage_proto_slowdns) }
                        }
                    }
                    MirageAccessProtocol.XRAY -> mirageSettings.activeXrayProfile()?.displayName()
                        ?: stringResource(R.string.mirage_proto_xray)
                    MirageAccessProtocol.WIREGUARD -> when {
                        selectedProfile != null -> selectedProfile.name
                        else -> stringResource(R.string.vpn_country_fastest)
                    }
                }
                Text(
                    text = activeServer,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                val protoLabel = when (runtimeState.accessProtocol) {
                    MirageAccessProtocol.BYEDPI -> stringResource(R.string.mirage_proto_byedpi)
                    MirageAccessProtocol.TUNNEL_CORE -> buildString {
                        append(stringResource(R.string.mirage_proto_tunnel_core))
                        runtimeState.activeUdpgwPort?.let { port ->
                            append(" • UDPGW ").append(port)
                        }
                    }
                    MirageAccessProtocol.SLOWDNS -> buildString {
                        append(stringResource(R.string.mirage_proto_slowdns))
                        runtimeState.activeUdpgwPort?.let { port ->
                            append(" • UDPGW ").append(port)
                        }
                    }
                    MirageAccessProtocol.XRAY -> buildString {
                        append(stringResource(R.string.mirage_proto_xray))
                        mirageSettings.activeXrayProfile()?.let { prof ->
                            append(" (").append(prof.protocol.label).append(" • ").append(prof.transport.label).append(")")
                        }
                    }
                    MirageAccessProtocol.WIREGUARD -> runtimeState.protocolInUse?.readableName
                }
                if (protoLabel != null && (isConnected || isConnecting)) {
                    Text(
                        text = "Protocol: $protoLabel",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = colors.accent
                    )
                }

                if (runtimeState.exitIpV4 != null) {
                    Text(
                        text = "Exit IP: ${runtimeState.exitIpV4}" + (runtimeState.exitIpV6?.let { " • $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (isConnected) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Traffic: ↓ ${formatBytes(runtimeState.bytesRx)}   ↑ ${formatBytes(runtimeState.bytesTx)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.accent
                    )
                }

                if (runtimeState.fallbackNote != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = runtimeState.fallbackNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.warning
                    )
                }

                if (runtimeState.errorMessage != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = runtimeState.errorMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.danger
                    )
                }
            }
        }
    }

    // ==========================================
    // Tab 2: Protocols
    // ==========================================

    @Composable
    private fun ProtocolsTabContent(
        settings: VpnSettings,
        onSettingsChange: (VpnSettings) -> Unit
    ) {
        val protocols = if (settings.protonProtocolsBeta) {
            listOf(
                ProtocolOption(
                    VpnProtocol.SMART,
                    stringResource(R.string.vpn_protocol_smart),
                    stringResource(R.string.vpn_protocol_smart_desc)
                ),
                ProtocolOption(
                    VpnProtocol.WIREGUARD_UDP,
                    stringResource(R.string.vpn_protocol_wg_udp),
                    stringResource(R.string.vpn_protocol_wg_udp_desc)
                ),
                ProtocolOption(
                    VpnProtocol.WIREGUARD_TCP,
                    stringResource(R.string.vpn_protocol_wg_tcp),
                    stringResource(R.string.vpn_protocol_wg_tcp_desc)
                ),
                ProtocolOption(
                    VpnProtocol.STEALTH,
                    stringResource(R.string.vpn_protocol_stealth),
                    stringResource(R.string.vpn_protocol_stealth_desc)
                )
            )
        } else {
            listOf(
                ProtocolOption(
                    VpnProtocol.WIREGUARD_UDP,
                    stringResource(R.string.vpn_protocol_wg_udp),
                    stringResource(R.string.vpn_protocol_wg_udp_desc)
                ),
                ProtocolOption(
                    VpnProtocol.WIREGUARD_TCP,
                    stringResource(R.string.vpn_protocol_wg_tcp),
                    stringResource(R.string.vpn_protocol_wg_tcp_desc)
                )
            )
        }

        val bottomDockPadding = rememberBottomDockPaddingDp()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 16.dp,
                end = 16.dp,
                bottom = 16.dp + bottomDockPadding
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Beta Protocols Toggle
            item {
                val colors = SanctumTheme.colors
                GlassCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Science,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.vpn_beta_protocols),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.vpn_beta_protocols_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.protonProtocolsBeta,
                            onCheckedChange = { enabled ->
                                val nextProtocol = if (!enabled && (settings.protocol == VpnProtocol.SMART || settings.protocol == VpnProtocol.STEALTH)) {
                                    VpnProtocol.WIREGUARD_UDP
                                } else {
                                    settings.protocol
                                }
                                onSettingsChange(settings.copy(protonProtocolsBeta = enabled, protocol = nextProtocol))
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = colors.accent
                            )
                        )
                    }
                }
            }

            if (!settings.protonProtocolsBeta) {
                item {
                    val colors = SanctumTheme.colors
                    GlassCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.vpn_beta_protocols_unlock_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Protocol Choices
            val effectiveSelected = if (!settings.protonProtocolsBeta &&
                (settings.protocol == VpnProtocol.SMART || settings.protocol == VpnProtocol.STEALTH)
            ) {
                VpnProtocol.WIREGUARD_UDP
            } else {
                settings.protocol
            }
            items(protocols) { opt ->
                val colors = SanctumTheme.colors
                val isSelected = effectiveSelected == opt.protocol
                GlassCard(
                    modifier = Modifier.clickable { onSettingsChange(settings.copy(protocol = opt.protocol)) }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = { onSettingsChange(settings.copy(protocol = opt.protocol)) },
                            colors = RadioButtonDefaults.colors(selectedColor = colors.accent)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = opt.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = opt.desc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    // ==========================================
    // Tab 3: Protection
    // ==========================================

    @Composable
    private fun ProtectionTabContent(
        settings: VpnSettings,
        onSettingsChange: (VpnSettings) -> Unit,
        onOpenSystemVpnSettings: () -> Unit,
        onOpenAppsWithTrackers: () -> Unit,
        onActivateShield: () -> Unit,
        onDeactivateShield: () -> Unit
    ) {
        val context = LocalContext.current
        val lifecycleOwner = viewLifecycleOwner
        var isKillSwitchActive by remember { mutableStateOf(isSystemKillSwitchActive(context)) }

        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && isAdded) {
                    isKillSwitchActive = isSystemKillSwitchActive(context)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }

        val shieldVault = remember { ShieldVault.get(context) }
        val blocklistManager = remember { BlocklistManager.get(context) }

        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                blocklistManager.ensureLoaded()
            }
        }

        val bottomDockPadding = rememberBottomDockPaddingDp()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 16.dp,
                end = 16.dp,
                bottom = 16.dp + bottomDockPadding
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Kill Switch
            item {
                val colors = SanctumTheme.colors
                GlassCard(
                    modifier = Modifier.clickable { onOpenSystemVpnSettings() }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.Security,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.vpn_kill_switch),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.vpn_kill_switch_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = isKillSwitchActive,
                                onCheckedChange = null,
                                enabled = false,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = colors.accent,
                                    disabledCheckedThumbColor = Color.White,
                                    disabledCheckedTrackColor = colors.accent,
                                    disabledUncheckedThumbColor = colors.neutralDot,
                                    disabledUncheckedTrackColor = colors.disabledTrack
                                )
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.vpn_kill_switch_os_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (!isKillSwitchActive) {
                item {
                    LockdownWarningBanner(onOpenSystemVpnSettings = onOpenSystemVpnSettings)
                }
            }

            if (!settings.ipv6Support) {
                item {
                    Ipv6OffWarningBanner()
                }
            }

            // Mirage Shield (On-device DNS Filtering - Works without login)
            item {
                MirageShieldCard(
                    settings = settings,
                    shieldVault = shieldVault,
                    blocklistManager = blocklistManager,
                    onOpenAppsWithTrackers = onOpenAppsWithTrackers,
                    onActivateShield = onActivateShield,
                    onDeactivateShield = onDeactivateShield
                )
            }
        }
    }

    // ==========================================
    // Tab 4: Routing
    // ==========================================

    @Composable
    private fun RoutingTabContent(
        settings: VpnSettings,
        onSettingsChange: (VpnSettings) -> Unit,
        onOpenRouterSettings: () -> Unit,
        onOpenSplitTunneling: () -> Unit
    ) {
        val context = LocalContext.current
        val shieldVault = remember { ShieldVault.get(context) }
        val blocklistManager = remember { BlocklistManager.get(context) }
        val allowlist by shieldVault.allowlist.collectAsState()
        var allowInput by remember { mutableStateOf("") }
        var allowError by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                blocklistManager.ensureLoaded()
            }
        }

        val colors = SanctumTheme.colors
        val bottomDockPadding = rememberBottomDockPaddingDp()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 16.dp,
                end = 16.dp,
                bottom = 16.dp + bottomDockPadding
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Router settings
            item {
                GlassCard(
                    modifier = Modifier.clickable { onOpenRouterSettings() }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Router,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.router_settings_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.router_settings_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Outlined.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Allowlist
            item {
                GlassCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.shield_allowlist_header, allowlist.size),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = colors.accent
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = allowInput,
                                onValueChange = {
                                    allowInput = it
                                    allowError = null
                                },
                                placeholder = { Text(stringResource(R.string.shield_allowlist_hint)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    val added = shieldVault.addAllowlistDomain(allowInput)
                                    if (added != null) {
                                        blocklistManager.reloadAllowlistOnly()
                                        allowInput = ""
                                        allowError = null
                                    } else {
                                        allowError = context.getString(R.string.shield_allowlist_invalid)
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accent,
                                    contentColor = colors.onAccent
                                )
                            ) {
                                Text(stringResource(R.string.shield_action_add), fontWeight = FontWeight.Bold)
                            }
                        }

                        if (!allowError.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = allowError.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.danger
                            )
                        }

                        if (allowlist.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            allowlist.forEach { domain ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = domain,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    IconButton(
                                        onClick = {
                                            shieldVault.removeAllowlistDomain(domain)
                                            blocklistManager.reloadAllowlistOnly()
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = stringResource(R.string.shield_action_remove),
                                            tint = colors.danger,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Split Tunneling
            item {
                GlassCard(
                    modifier = Modifier.clickable { onOpenSplitTunneling() }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CallSplit,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.vpn_split_tunneling),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.vpn_split_tunneling_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Outlined.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Switch(
                            checked = settings.splitTunnelEnabled,
                            onCheckedChange = { enabled ->
                                val updated = settings.copy(splitTunnelEnabled = enabled)
                                if (updated != settings) {
                                    onSettingsChange(updated)
                                    SanctumVpnService.reapplySplitTunnelIfActive(context)
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = colors.accent
                            )
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun MirageShieldCard(
        settings: VpnSettings,
        shieldVault: ShieldVault,
        blocklistManager: BlocklistManager,
        onOpenAppsWithTrackers: () -> Unit,
        onActivateShield: () -> Unit,
        onDeactivateShield: () -> Unit
    ) {
        val context = LocalContext.current
        val coroutineScope = rememberCoroutineScope()
        val mode by shieldVault.mode.collectAsState()
        val dohProvider by shieldVault.dohProvider.collectAsState()
        val intervalDays by shieldVault.updateIntervalDays.collectAsState()
        val stats by shieldVault.stats.collectAsState()
        val recentBlocked by shieldVault.recentBlocked.collectAsState()
        val blocklistMeta by shieldVault.blocklistMeta.collectAsState()
        val isUpdating by blocklistManager.isUpdating.collectAsState()
        val inAppInventory by blocklistManager.inAppInventory.collectAsState()
        val inAppSummary by blocklistManager.inAppSummary.collectAsState()
        val shieldRuntime by SanctumVpnService.shieldRuntimeState.collectAsState()

        var updateError by remember { mutableStateOf<String?>(null) }
        var showAllRecent by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                blocklistManager.ensureLoaded()
            }
        }

        LaunchedEffect(mode.isEnabled) {
            if (mode.isEnabled &&
                blocklistManager.inAppSummary.value.lastScannedMs == 0L &&
                !blocklistManager.inAppSummary.value.isScanning
            ) {
                blocklistManager.refreshInAppTrackers()
            }
        }

        val applyMode: (ShieldMode) -> Unit = { newMode ->
            shieldVault.setMode(newMode)
            ShieldUpdateWorker.syncSchedule(context)
            if (newMode.isEnabled) {
                onActivateShield()
            } else {
                onDeactivateShield()
            }
        }

        val colors = SanctumTheme.colors
        GlassCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp)
            ) {
                // Header with master switch
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.GppGood,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.shield_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.shield_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.accent
                        )
                    }
                    val statusBadge = when {
                        shieldRuntime.isRunning && shieldRuntime.isStandalone ->
                            stringResource(R.string.shield_status_standalone)
                        shieldRuntime.isRunning ->
                            stringResource(R.string.shield_status_active)
                        mode.isEnabled ->
                            stringResource(R.string.shield_status_armed)
                        else ->
                            stringResource(R.string.shield_status_off)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                if (shieldRuntime.isRunning) colors.accent.copy(alpha = 0.18f)
                                else colors.chipBg
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = statusBadge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (shieldRuntime.isRunning) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = mode.isEnabled,
                        onCheckedChange = { enabled ->
                            val next = if (enabled) shieldVault.getPreferredActiveMode() else ShieldMode.OFF
                            applyMode(next)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = colors.accent
                        )
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.shield_nxdomain_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (shieldRuntime.errorMessage != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = shieldRuntime.errorMessage.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.warning
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 4 Mode radio buttons
                val modeOptions = listOf(
                    ShieldMode.OFF to stringResource(R.string.shield_mode_off),
                    ShieldMode.MALWARE_ONLY to stringResource(R.string.shield_mode_malware),
                    ShieldMode.MALWARE_TRACKERS to stringResource(R.string.shield_mode_malware_trackers),
                    ShieldMode.FULL to stringResource(R.string.shield_mode_full)
                )
                modeOptions.forEach { (optionMode, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { applyMode(optionMode) }
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = mode == optionMode,
                            onClick = { applyMode(optionMode) },
                            colors = RadioButtonDefaults.colors(selectedColor = colors.accent)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = label,
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = colors.glassBorder
                )

                // Standalone DoH Upstream Provider selector (M-1)
                Text(
                    text = stringResource(R.string.shield_doh_header),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.accent
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.shield_doh_desc),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (settings.customDnsEnabled) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.shield_doh_custom_override_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.warningAmber
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                DohProvider.entries.forEach { provider ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (dohProvider != provider) {
                                    shieldVault.setDohProvider(provider)
                                    SanctumVpnService.refreshShieldIfActive(context)
                                }
                            }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = dohProvider == provider,
                            onClick = {
                                if (dohProvider != provider) {
                                    shieldVault.setDohProvider(provider)
                                    SanctumVpnService.refreshShieldIfActive(context)
                                }
                            },
                            colors = RadioButtonDefaults.colors(selectedColor = colors.accent)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = provider.displayName,
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = colors.glassBorder
                )

                // Blocklist info + manual Update now + 1-7 day interval
                Text(
                    text = stringResource(R.string.shield_blocklists_header),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.accent
                )
                Spacer(modifier = Modifier.height(4.dp))
                val activeSourcesLabel = when (mode) {
                    ShieldMode.FULL -> stringResource(R.string.shield_sources_full)
                    ShieldMode.MALWARE_TRACKERS -> stringResource(R.string.shield_sources_malware_trackers)
                    ShieldMode.MALWARE_ONLY -> stringResource(R.string.shield_sources_malware)
                    ShieldMode.OFF -> stringResource(R.string.shield_sources_off)
                }
                Text(
                    text = activeSourcesLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )

                val countFormatted = remember(blocklistMeta.totalDomains) {
                    NumberFormat.getIntegerInstance(Locale.US).format(blocklistMeta.totalDomains)
                }
                val dateLabel = remember(blocklistMeta.lastUpdatedMs, blocklistMeta.usingFallbackAsset) {
                    if (blocklistMeta.usingFallbackAsset || blocklistMeta.lastUpdatedMs <= 0L) {
                        context.getString(R.string.shield_list_fallback_date)
                    } else {
                        SimpleDateFormat("MMM d, yyyy HH:mm", Locale.US).format(Date(blocklistMeta.lastUpdatedMs))
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.shield_list_meta_format, countFormatted, dateLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        updateError = null
                        coroutineScope.launch {
                            val result = blocklistManager.downloadAllLists()
                            if (result.isFailure) {
                                updateError = result.exceptionOrNull()?.message
                                    ?: context.getString(R.string.shield_update_failed)
                            }
                        }
                    },
                    enabled = !isUpdating,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isUpdating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.accent
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.shield_updating_now), color = colors.accent)
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.shield_update_now), color = colors.accent)
                    }
                }

                val displayedUpdateError = updateError ?: blocklistMeta.lastError
                if (!displayedUpdateError.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = displayedUpdateError,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.danger
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.shield_interval_label, intervalDays),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (day in 1..7) {
                        val selected = intervalDays == day
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (selected) colors.accent.copy(alpha = 0.25f)
                                    else colors.chipBg
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (selected) colors.accent else colors.glassBorder,
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .clickable {
                                    shieldVault.setUpdateIntervalDays(day)
                                    ShieldUpdateWorker.syncSchedule(context)
                                }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${day}d",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = colors.glassBorder
                )

                // Stats overview
                Text(
                    text = stringResource(R.string.shield_stats_header),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.accent
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ShieldStatTile(
                        label = stringResource(R.string.shield_stat_total),
                        value = stats.totalBlocked.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    ShieldStatTile(
                        label = stringResource(R.string.shield_stat_today),
                        value = stats.todayBlocked.toString(),
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ShieldStatTile(
                        label = stringResource(R.string.shield_stat_ads),
                        value = stats.adsBlocked.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    ShieldStatTile(
                        label = stringResource(R.string.shield_stat_trackers),
                        value = stats.trackersBlocked.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    ShieldStatTile(
                        label = stringResource(R.string.shield_stat_malware),
                        value = stats.malwareBlocked.toString(),
                        modifier = Modifier.weight(1f)
                    )
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = colors.glassBorder
                )

                // --- Shield Diagnostics Section ---
                Text(
                    text = stringResource(R.string.shield_diag_header),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.accent
                )
                Spacer(modifier = Modifier.height(6.dp))

                // Active Shield Mode & Filter Type
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val modeLabel = when (mode) {
                        ShieldMode.FULL -> "Block malware, ads & trackers (Full)"
                        ShieldMode.MALWARE_TRACKERS -> "Block malware & trackers"
                        ShieldMode.MALWARE_ONLY -> "Block malware only"
                        ShieldMode.OFF -> "Off (Unfiltered)"
                    }
                    Text(
                        text = stringResource(R.string.shield_diag_active_mode, modeLabel),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (mode.isEnabled) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Per-Category Loaded Domain Counts (Step 5)
                Text(
                    text = stringResource(R.string.shield_diag_domain_counts_header),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ShieldStatTile(
                        label = "Malware",
                        value = NumberFormat.getIntegerInstance(Locale.US).format(blocklistMeta.malwareCount),
                        modifier = Modifier.weight(1f)
                    )
                    ShieldStatTile(
                        label = "Trackers",
                        value = NumberFormat.getIntegerInstance(Locale.US).format(blocklistMeta.trackersCount),
                        modifier = Modifier.weight(1f)
                    )
                    ShieldStatTile(
                        label = "Ads",
                        value = NumberFormat.getIntegerInstance(Locale.US).format(blocklistMeta.adsCount),
                        modifier = Modifier.weight(1f)
                    )
                    ShieldStatTile(
                        label = "Total Active",
                        value = NumberFormat.getIntegerInstance(Locale.US).format(blocklistMeta.totalDomains),
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                val activeDomainsCount = if (inAppSummary.lastScannedMs > 0L) inAppSummary.domainsCount else blocklistMeta.inAppTrackersDomainsCount
                val activeTrackersCount = if (inAppSummary.lastScannedMs > 0L) inAppSummary.trackersCount else blocklistMeta.inAppTrackersCount
                val activeAppsCount = if (inAppSummary.lastScannedMs > 0L) inAppSummary.appsCount else blocklistMeta.inAppTrackersAppsCount
                val inAppCountFormatted = remember(activeDomainsCount) {
                    NumberFormat.getIntegerInstance(Locale.US).format(activeDomainsCount)
                }
                Text(
                    text = if (inAppSummary.isScanning && inAppSummary.lastScannedMs == 0L) {
                        stringResource(R.string.shield_diag_inapp_scanning)
                    } else {
                        stringResource(
                            R.string.shield_diag_inapp_contribution,
                            inAppCountFormatted,
                            activeTrackersCount,
                            activeAppsCount
                        )
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (activeDomainsCount > 0) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(8.dp))

                // TUN State & Endpoint
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val dotColor = when {
                        shieldRuntime.isRunning -> colors.accent
                        shieldRuntime.errorMessage != null -> colors.danger
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.shield_diag_tun_state, shieldRuntime.tunState),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                val activeEpLabel = shieldRuntime.endpointAddress ?: if (shieldRuntime.isRunning) DnsProxyEndpoint.TUN_DNS_IP else "None"
                val epType = when {
                    !shieldRuntime.activeFilterType.isNullOrBlank() -> shieldRuntime.activeFilterType.orEmpty()
                    shieldRuntime.usingLoopback -> "127.0.0.1 loopback"
                    !shieldRuntime.isStandalone && shieldRuntime.isRunning -> "WireGuard In-Tunnel DNS"
                    else -> "10.111.222.1 TUN"
                }
                Text(
                    text = stringResource(R.string.shield_diag_endpoint, "$activeEpLabel ($epType)"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val isInTunnelFallback = !shieldRuntime.usingLoopback && !shieldRuntime.isStandalone && shieldRuntime.isRunning && !shieldRuntime.inTunnelDnsServer.isNullOrBlank()
                if (isInTunnelFallback) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.shield_diag_in_tunnel_honest_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.warningAmber
                    )
                }

                // Kernel 4.19 Bridge Step-Level Diagnostics (Step 3)
                if (!shieldRuntime.bridgeDiagnostics.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.glassPanelElevated)
                            .border(1.dp, colors.accent.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    ) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Outlined.Info,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(R.string.shield_diag_bridge_header),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.accent
                                    )
                                }
                                if (!shieldRuntime.usingLoopback && !shieldRuntime.isStandalone && shieldRuntime.isRunning) {
                                    TextButton(
                                        onClick = { SanctumVpnService.retryBridge(context) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        modifier = Modifier.height(26.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.shield_diag_retry_bridge),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.accent
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = shieldRuntime.bridgeDiagnostics.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Private DNS status & warning banner
                val pDnsInfo = remember(shieldRuntime.privateDnsMode, shieldRuntime.privateDnsSpecifier) {
                    PrivateDnsHelper.getInfo(context)
                }

                if (pDnsInfo.isStrictHostname) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.dangerBg)
                            .border(1.dp, colors.danger, RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.Warning,
                                    contentDescription = null,
                                    tint = colors.danger,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.shield_diag_private_dns_label, pDnsInfo.displayMode),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.danger
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.shield_diag_private_dns_warning, pDnsInfo.specifier.orEmpty()),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { PrivateDnsHelper.openPrivateDnsSettings(context) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.shield_diag_private_dns_open),
                                    color = colors.dangerText,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val hintText = if (pDnsInfo.mode == "off") {
                            stringResource(R.string.shield_diag_private_dns_off_hint)
                        } else {
                            stringResource(R.string.shield_diag_private_dns_auto_hint)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.shield_diag_private_dns_label, pDnsInfo.displayMode),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = hintText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = { PrivateDnsHelper.openPrivateDnsSettings(context) }) {
                            Text(
                                text = "Settings",
                                color = colors.accent,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }

                // Live Proxy Counters: Seen, Blocked, Forwarded
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ShieldStatTile(
                        label = stringResource(R.string.shield_diag_queries_seen),
                        value = shieldRuntime.queriesSeen.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    ShieldStatTile(
                        label = stringResource(R.string.shield_diag_queries_blocked),
                        value = shieldRuntime.queriesBlocked.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    ShieldStatTile(
                        label = stringResource(R.string.shield_diag_queries_forwarded),
                        value = shieldRuntime.queriesForwarded.toString(),
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Last Query info
                val diagTimeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                if (!shieldRuntime.lastQueryDomain.isNullOrBlank()) {
                    val timeStr = if (shieldRuntime.lastQueryTimeMs > 0L) {
                        " • " + diagTimeFmt.format(Date(shieldRuntime.lastQueryTimeMs))
                    } else ""
                    val decColor = if (shieldRuntime.lastDecision?.startsWith("Blocked") == true) {
                        colors.accent
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Text(
                        text = stringResource(R.string.shield_diag_last_query, "${shieldRuntime.lastQueryDomain.orEmpty()} [${shieldRuntime.lastDecision.orEmpty()}$timeStr]"),
                        style = MaterialTheme.typography.labelSmall,
                        color = decColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Text(
                        text = stringResource(R.string.shield_diag_no_queries),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // "Test blocking" Button & Results (In-Process, Step 2)
                var isTestingBlocking by remember { mutableStateOf(false) }
                var testSysResult by remember { mutableStateOf<SystemTestResult?>(null) }
                var testDirectResult by remember { mutableStateOf<DirectTestResult?>(null) }

                OutlinedButton(
                    onClick = {
                        isTestingBlocking = true
                        coroutineScope.launch {
                            val direct = ShieldTestHelper.testInProcessEvaluation(context, "doubleclick.net")
                            val sys = ShieldTestHelper.testSystemResolver("doubleclick.net")
                            testDirectResult = direct
                            testSysResult = sys
                            isTestingBlocking = false
                        }
                    },
                    enabled = !isTestingBlocking,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isTestingBlocking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.accent
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.shield_diag_testing), color = colors.accent)
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Speed,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.shield_diag_test_button), color = colors.accent)
                    }
                }

                if (testSysResult != null || testDirectResult != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.glassPanelElevated)
                            .border(1.dp, colors.glassBorder, RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    ) {
                        Column {
                            Text(
                                text = stringResource(R.string.shield_diag_test_result_header),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            testDirectResult?.let { dir ->
                                val dirColor = if (dir.isBlocked) colors.success else colors.warningAmber
                                Text(
                                    text = stringResource(R.string.shield_diag_test_direct_proxy, dir.summary),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = dirColor
                                )
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            testSysResult?.let { sys ->
                                Text(
                                    text = stringResource(R.string.shield_diag_test_sys_resolver, sys.summary),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // DNS Leak Test Button & Results (Step 4)
                var isTestingLeak by remember { mutableStateOf(false) }
                var leakTestResult by remember { mutableStateOf<DnsLeakTestResult?>(null) }

                OutlinedButton(
                    onClick = {
                        isTestingLeak = true
                        coroutineScope.launch {
                            val result = DnsLeakTestHelper.runLeakTest(context)
                            leakTestResult = result
                            isTestingLeak = false
                        }
                    },
                    enabled = !isTestingLeak,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isTestingLeak) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.accent
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.shield_diag_leak_testing), color = colors.accent)
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Security,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.shield_diag_leak_test_btn), color = colors.accent)
                    }
                }

                if (leakTestResult != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    val lr = leakTestResult!!
                    val boxBg = if (lr.isLeaking) colors.dangerBg else colors.glassPanelElevated
                    val borderCol = if (lr.isLeaking) colors.danger else colors.glassBorder
                    val textCol = if (lr.isLeaking) colors.dangerText else colors.success

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(boxBg)
                            .border(1.dp, borderCol, RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    ) {
                        Column {
                            Text(
                                text = stringResource(R.string.shield_diag_leak_test_header),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (lr.isLeaking) colors.danger else colors.accent
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = lr.statusSummary,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = textCol
                            )
                            if (lr.resolvers.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                lr.resolvers.forEach { entry ->
                                    val detail = buildString {
                                        append(entry.ip)
                                        if (!entry.organization.isNullOrBlank()) append(" (${entry.organization})")
                                        if (!entry.asn.isNullOrBlank()) append(" [${entry.asn}]")
                                        if (!entry.country.isNullOrBlank()) append(" • ${entry.country}")
                                    }
                                    Text(
                                        text = stringResource(R.string.shield_diag_leak_resolver_info, detail),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            } else if (!lr.resolverIp.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                val orgLabel = if (!lr.resolverOrganization.isNullOrBlank()) " (${lr.resolverOrganization})" else ""
                                Text(
                                    text = stringResource(R.string.shield_diag_leak_resolver_info, "${lr.resolverIp}$orgLabel"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            if (!lr.exitIp.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                val exitDetail = if (!lr.exitAsn.isNullOrBlank()) "${lr.exitIp} (${lr.exitAsn})" else lr.exitIp
                                Text(
                                    text = stringResource(R.string.shield_diag_leak_exit_info, exitDetail),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!lr.ipv6StatusSummary.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = stringResource(R.string.shield_diag_leak_ipv6_info, lr.ipv6StatusSummary),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (lr.ipv6Exposed) colors.danger else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!lr.webrtcWarning.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = lr.webrtcWarning,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = colors.glassBorder
                )

                // Installed apps with trackers (opens dedicated full-screen detail view)
                val trackerSubtitle = when {
                    inAppSummary.isScanning && inAppInventory.isEmpty() ->
                        stringResource(R.string.shield_diag_inapp_scanning)
                    inAppSummary.lastScannedMs == 0L && inAppInventory.isEmpty() ->
                        stringResource(R.string.shield_inapp_apps_not_scanned)
                    inAppInventory.isEmpty() ->
                        stringResource(R.string.shield_inapp_apps_empty)
                    else ->
                        stringResource(R.string.shield_inapp_apps_tap_to_inspect)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.glassPanelElevated)
                        .border(1.dp, colors.glassBorder, RoundedCornerShape(8.dp))
                        .clickable { onOpenAppsWithTrackers() }
                        .padding(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.shield_inapp_apps_header, inAppInventory.size),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = trackerSubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        if (inAppSummary.isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Icon(
                            imageVector = Icons.Outlined.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = colors.glassBorder
                )

                // Recently blocked section + 1-tap Allow + Clear
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.shield_recent_header, recentBlocked.size),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.accent
                    )
                    if (recentBlocked.isNotEmpty()) {
                        TextButton(onClick = { shieldVault.clearRecentBlocked() }) {
                            Text(
                                text = stringResource(R.string.action_clear),
                                color = colors.danger,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }

                if (recentBlocked.isEmpty()) {
                    Text(
                        text = stringResource(R.string.shield_recent_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                    val displayedRecent = if (showAllRecent) recentBlocked else recentBlocked.take(10)
                    displayedRecent.forEach { entry ->
                        val catLabel = when (entry.category) {
                            ShieldCategory.ADS -> stringResource(R.string.shield_cat_ads)
                            ShieldCategory.TRACKERS -> stringResource(R.string.shield_cat_trackers)
                            ShieldCategory.MALWARE -> stringResource(R.string.shield_cat_malware)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.domain,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "$catLabel • ${timeFmt.format(Date(entry.timestampMs))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(
                                onClick = {
                                    shieldVault.addAllowlistDomain(entry.domain)
                                    blocklistManager.reloadAllowlistOnly()
                                }
                            ) {
                                Text(
                                    text = stringResource(R.string.shield_action_allow),
                                    color = colors.accent,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    if (recentBlocked.size > 10) {
                        TextButton(
                            onClick = { showAllRecent = !showAllRecent },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text(
                                text = if (showAllRecent) {
                                    stringResource(R.string.shield_show_less)
                                } else {
                                    stringResource(R.string.shield_show_all, recentBlocked.size)
                                },
                                color = colors.accent,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.shield_split_tunnel_help),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    @Composable
    private fun ShieldStatTile(
        label: String,
        value: String,
        modifier: Modifier = Modifier
    ) {
        val colors = SanctumTheme.colors
        Column(
            modifier = modifier
                .clip(RoundedCornerShape(8.dp))
                .background(colors.glassPanelElevated)
                .border(1.dp, colors.glassBorder, RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.accent
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    @Composable
    private fun LockdownWarningBanner(
        onOpenSystemVpnSettings: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.warningAmber.copy(alpha = 0.14f))
                .border(1.dp, colors.warningAmber.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                .clickable { onOpenSystemVpnSettings() }
                .padding(12.dp)
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Outlined.Warning,
                    contentDescription = null,
                    tint = colors.warningAmber,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.vpn_lockdown_warning_title),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.warningAmber
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.vpn_lockdown_warning_desc),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }

    @Composable
    private fun Ipv6OffWarningBanner() {
        val colors = SanctumTheme.colors
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.dangerBg)
                .border(1.dp, colors.danger.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                .padding(12.dp)
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Outlined.Warning,
                    contentDescription = null,
                    tint = colors.danger,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.vpn_ipv6_off_warning),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }

    // ==========================================
    // Tab 4: Advanced Settings
    // ==========================================

    @Composable
    private fun AdvancedTabContent(
        settings: VpnSettings,
        onSettingsChange: (VpnSettings) -> Unit
    ) {
        val bottomDockPadding = rememberBottomDockPaddingDp()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 16.dp,
                end = 16.dp,
                bottom = 16.dp + bottomDockPadding
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // LAN Connections (Default Off)
            item {
                val colors = SanctumTheme.colors
                GlassCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.vpn_lan_connections),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.vpn_lan_connections_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.lanConnections,
                            onCheckedChange = { onSettingsChange(settings.copy(lanConnections = it)) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = colors.accent
                            )
                        )
                    }
                }
            }

            // Custom DNS (Default Off)
            item {
                val colors = SanctumTheme.colors
                var customDnsInput by remember {
                    mutableStateOf(settings.customDnsServers.joinToString(", "))
                }

                GlassCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.vpn_custom_dns),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.vpn_custom_dns_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.customDnsEnabled,
                                onCheckedChange = { onSettingsChange(settings.copy(customDnsEnabled = it)) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = colors.accent
                                )
                            )
                        }

                        if (settings.customDnsEnabled) {
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = customDnsInput,
                                onValueChange = { input ->
                                    customDnsInput = input
                                    val list = input.split(",").map { it.trim() }.filter { it.isNotBlank() }
                                    onSettingsChange(settings.copy(customDnsServers = list))
                                },
                                placeholder = { Text(stringResource(R.string.vpn_custom_dns_hint)) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                        }
                    }
                }
            }

            // IPv6 Support (Default ON)
            item {
                val colors = SanctumTheme.colors
                GlassCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.vpn_ipv6_support),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.vpn_ipv6_support_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.ipv6Support,
                                onCheckedChange = { onSettingsChange(settings.copy(ipv6Support = it)) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = colors.accent
                                )
                            )
                        }
                        if (!settings.ipv6Support) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.vpn_ipv6_off_warning),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.warningAmber
                            )
                        }
                    }
                }
            }

            // WireGuard MTU (1280 default / 1420 standard)
            item {
                val colors = SanctumTheme.colors
                val currentMtu = if (settings.mtu == VpnSettings.ALT_MTU) VpnSettings.ALT_MTU else VpnSettings.DEFAULT_MTU
                GlassCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.vpn_mtu_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.vpn_mtu_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSettingsChange(settings.copy(mtu = VpnSettings.DEFAULT_MTU)) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = currentMtu == VpnSettings.DEFAULT_MTU,
                                onClick = { onSettingsChange(settings.copy(mtu = VpnSettings.DEFAULT_MTU)) },
                                colors = RadioButtonDefaults.colors(selectedColor = colors.accent)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = stringResource(R.string.vpn_mtu_1280), color = MaterialTheme.colorScheme.onSurface)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSettingsChange(settings.copy(mtu = VpnSettings.ALT_MTU)) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = currentMtu == VpnSettings.ALT_MTU,
                                onClick = { onSettingsChange(settings.copy(mtu = VpnSettings.ALT_MTU)) },
                                colors = RadioButtonDefaults.colors(selectedColor = colors.accent)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = stringResource(R.string.vpn_mtu_1420), color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
    }

    private fun importWireGuardUris(context: Context, uris: List<Uri>): BatchImportResult {
        val imported = mutableListOf<WireGuardProfile>()
        val failedNames = mutableListOf<String>()

        for (uri in uris) {
            val displayName = resolveFileName(context, uri) ?: "imported.conf"
            if (displayName.endsWith(".zip", ignoreCase = true)) {
                val importedBefore = imported.size
                val failedBefore = failedNames.size
                val zipResult = runCatching {
                    val stream = context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Cannot read selected archive")
                    stream.use { raw ->
                        ZipInputStream(BufferedInputStream(raw)).use { zis ->
                            var entry = zis.nextEntry
                            while (entry != null) {
                                val normalizedName = entry.name.replace('\\', '/')
                                if (!entry.isDirectory &&
                                    !normalizedName.startsWith("__MACOSX/", ignoreCase = true) &&
                                    !normalizedName.contains("/__MACOSX/", ignoreCase = true) &&
                                    normalizedName.endsWith(".conf", ignoreCase = true)
                                ) {
                                    if (entry.size <= MAX_CONF_ENTRY_BYTES) {
                                        val bytes = readBoundedEntryBytes(zis, MAX_CONF_ENTRY_BYTES)
                                        if (bytes != null) {
                                            val entryFileName = normalizedName.substringAfterLast('/')
                                                .ifBlank { "imported.conf" }
                                            val profile = runCatching {
                                                WireGuardConfigParser.parse(
                                                    String(bytes, Charsets.UTF_8),
                                                    entryFileName
                                                )
                                            }.getOrNull()
                                            if (profile != null) {
                                                vault.saveProfile(profile)
                                                imported.add(profile)
                                            } else {
                                                failedNames.add(entryFileName)
                                            }
                                        }
                                    }
                                }
                                zis.closeEntry()
                                entry = zis.nextEntry
                            }
                        }
                    }
                }
                if (zipResult.isFailure || (imported.size == importedBefore && failedNames.size == failedBefore)) {
                    failedNames.add(displayName)
                }
            } else {
                val profile = runCatching {
                    val content = readUriTextBounded(context, uri, MAX_CONF_ENTRY_BYTES)
                        ?: throw IllegalStateException("Configuration file exceeds 1 MB")
                    WireGuardConfigParser.parse(content, displayName)
                }.getOrNull()
                if (profile != null) {
                    vault.saveProfile(profile)
                    imported.add(profile)
                } else {
                    failedNames.add(displayName)
                }
            }
        }

        return BatchImportResult(imported = imported, failedNames = failedNames)
    }

    private fun readUriTextBounded(context: Context, uri: Uri, maxBytes: Int): String? {
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            val bytes = readBoundedEntryBytes(stream, maxBytes) ?: return null
            String(bytes, Charsets.UTF_8)
        } ?: throw IllegalStateException("Cannot read selected file")
    }

    private fun readBoundedEntryBytes(input: InputStream, maxBytes: Int): ByteArray? {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                return null
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun resolveFileName(context: Context, uri: Uri): String? {
        var name: String? = null
        if (uri.scheme == "content") {
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx != -1) name = it.getString(idx)
                }
            }
        }
        return name ?: uri.path?.substringAfterLast('/')
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }

    private fun openRouterSettings() {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 400L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_vpn) return
        lastNavTime = now
        runCatching { navController.navigate(R.id.nav_router_settings) }
    }

    private fun openSplitTunnelSettings() {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 400L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_vpn) return
        lastNavTime = now
        runCatching { navController.navigate(R.id.nav_split_tunnel) }
    }

    private fun openAppsWithTrackers() {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 400L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_vpn) return
        lastNavTime = now
        runCatching { navController.navigate(R.id.nav_apps_with_trackers) }
    }

    private fun isSystemKillSwitchActive(context: Context): Boolean {
        return runCatching {
            val cr = context.contentResolver
            val alwaysOnPkg = Settings.Secure.getString(cr, "always_on_vpn_app")
            val lockdown = Settings.Secure.getInt(cr, "always_on_vpn_lockdown", 0)
            alwaysOnPkg == context.packageName && lockdown == 1
        }.getOrDefault(false)
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val colors = SanctumTheme.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.glassPanel)
            .border(1.dp, colors.glassBorder, RoundedCornerShape(12.dp))
    ) {
        content()
    }
}
