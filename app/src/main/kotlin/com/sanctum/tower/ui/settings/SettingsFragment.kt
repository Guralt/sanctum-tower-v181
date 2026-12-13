package com.sanctum.tower.ui.settings

import android.Manifest.permission.CHANGE_COMPONENT_ENABLED_STATE
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.Shortcut
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.sanctum.tower.HailApp.Companion.app
import com.sanctum.tower.R
import com.sanctum.tower.app.AppManager
import com.sanctum.tower.app.HailApi
import com.sanctum.tower.app.HailData
import com.sanctum.tower.databinding.DialogInputBinding
import com.sanctum.tower.databinding.DialogTerminalTitleBinding
import com.sanctum.tower.rules.RulesRepository
import com.sanctum.tower.vpn.service.SanctumVpnService
import com.sanctum.tower.vpn.ui.GlassCard
import com.sanctum.tower.ui.main.MainActivity
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.terminal.TerminalActivity
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.utils.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textview.MaterialTextView
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.compose.preference.*
import rikka.shizuku.Shizuku

class SettingsFragment : MainFragment(), MenuProvider {
    private val requestPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val menuHost = requireActivity() as MenuHost
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    ProvidePreferenceLocals {
                        SettingsScreen()
                    }
                }
            }
        }
    }

    @Composable
    private fun SettingsScreen() {
        val autoFreezeAfterLock = rememberPreferenceState(HailData.AUTO_FREEZE_AFTER_LOCK, false)
        var crashLogCount by remember { mutableIntStateOf(CrashLogger.getLogFiles(app).size) }
        var rulesPackageCount by remember { mutableIntStateOf(0) }
        var allFilesAccessGranted by remember { mutableStateOf(isAllFilesAccessGranted()) }
        var showGeminiKeyDialog by remember { mutableStateOf(false) }
        val fruLinkState by com.sanctum.tower.frulink.network.FruLinkManager.uiState.collectAsState()
        DisposableEffect(viewLifecycleOwner) {
            fun refreshState() {
                crashLogCount = CrashLogger.getLogFiles(app).size
                allFilesAccessGranted = isAllFilesAccessGranted()
                viewLifecycleOwner.lifecycleScope.launch {
                    val count = withContext(Dispatchers.IO) {
                        RulesRepository.listPackagesWithRules(app, HPackages.myUserId).size
                    }
                    rulesPackageCount = count
                }
            }
            refreshState()
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    refreshState()
                }
            }
            viewLifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                viewLifecycleOwner.lifecycle.removeObserver(observer)
            }
        }
        val iconPackValues = remember {
            mutableListOf(HailData.ACTION_NONE).apply {
                addAll(
                    runCatching {
                        Intent(Intent.ACTION_MAIN).addCategory("com.anddoes.launcher.THEME").let {
                            if (HTarget.T) app.packageManager.queryIntentActivities(
                                it, PackageManager.ResolveInfoFlags.of(0)
                            ) else app.packageManager.queryIntentActivities(it, 0)
                        }.map { it.activityInfo.packageName }
                    }.getOrDefault(emptyList())
                )
            }
        }
        val bottomDockPadding = rememberBottomDockPaddingDp()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = bottomDockPadding)
        ) {
            preferenceCategory(key = "cat_working_mode", title = { Text(text = stringResource(R.string.working_mode)) })
            listPreference(
                key = HailData.WORKING_MODE,
                defaultValue = HailData.MODE_DEFAULT,
                onValueChange = ::onWorkingModeChange,
                values = HailData.WORKING_MODE_VALUES,
                entriesId = R.array.working_mode_entries,
                titleId = R.string.working_mode,
                icon = Icons.Outlined.Adb,
                type = ListPreferenceType.ALERT_DIALOG
            )
            horizontalDivider()
            preferenceCategory(key = "vpn", title = { Text(text = stringResource(R.string.title_vpn)) })
            preference(
                key = "proton_vpn",
                title = { Text(text = stringResource(R.string.title_vpn)) },
                summary = {
                    val vpnState = SanctumVpnService.runtimeState.collectAsState().value
                    val statusText = if (vpnState.isProtected) {
                        stringResource(R.string.oneclick_vpn_status_protected) + " • " + (vpnState.serverName ?: "Connected")
                    } else {
                        stringResource(R.string.oneclick_vpn_status_unprotected)
                    }
                    Text(
                        text = statusText,
                        color = if (vpnState.isProtected) SanctumTheme.colors.accent else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                icon = { Icon(imageVector = Icons.Outlined.VpnKey, contentDescription = null, tint = SanctumTheme.colors.accent) },
                onClick = {
                    runCatching { findNavController().navigate(R.id.nav_vpn) }
                }
            )
            preference(
                key = "browser",
                title = { Text(text = stringResource(R.string.browser_title)) },
                summary = {
                    Text(
                        text = stringResource(R.string.browser_summary),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                icon = { Icon(imageVector = Icons.Outlined.Public, contentDescription = null, tint = SanctumTheme.colors.accent) },
                onClick = {
                    runCatching { findNavController().navigate(R.id.nav_browser) }
                }
            )
            preference(
                key = "neural_transfer",
                title = { Text(text = stringResource(R.string.neural_transfer_title)) },
                summary = {
                    Text(
                        text = stringResource(R.string.neural_transfer_summary),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                icon = { Icon(imageVector = Icons.Outlined.Send, contentDescription = null, tint = SanctumTheme.colors.accent) },
                onClick = {
                    runCatching { findNavController().navigate(R.id.nav_neural_transfer) }
                }
            )
            preference(
                key = "storage_browser",
                title = { Text(text = stringResource(R.string.storage_browser_title)) },
                summary = {
                    Text(
                        text = stringResource(R.string.storage_browser_summary),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                icon = { Icon(imageVector = Icons.Outlined.Folder, contentDescription = null, tint = SanctumTheme.colors.accent) },
                onClick = {
                    runCatching { findNavController().navigate(R.id.nav_storage_browser) }
                }
            )
            horizontalDivider()
            preferenceCategory(key = "frulink", title = { Text(text = stringResource(R.string.pref_frulink_category)) })
            preference(
                key = "frulink_gemini_api_key",
                title = { Text(text = stringResource(R.string.pref_frulink_gemini_key_title)) },
                summary = {
                    Text(
                        text = stringResource(
                            if (fruLinkState.hasGeminiApiKey) {
                                R.string.pref_frulink_gemini_key_configured
                            } else {
                                R.string.pref_frulink_gemini_key_unset
                            }
                        ),
                        color = if (fruLinkState.hasGeminiApiKey) {
                            SanctumTheme.colors.accent
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                },
                icon = {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        tint = SanctumTheme.colors.accent
                    )
                },
                onClick = { showGeminiKeyDialog = true }
            )
            horizontalDivider()
            preferenceCategory(key = "rules", title = { Text(text = stringResource(R.string.title_rules_category)) })
            preference(
                key = "global_rules",
                title = { Text(text = stringResource(R.string.pref_global_rules_title)) },
                summary = {
                    val summaryText = if (rulesPackageCount == 0) {
                        stringResource(R.string.pref_global_rules_summary_none)
                    } else {
                        stringResource(R.string.pref_global_rules_summary_count, rulesPackageCount)
                    }
                    Text(
                        text = summaryText,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                icon = { Icon(imageVector = Icons.Outlined.Shield, contentDescription = null, tint = SanctumTheme.colors.accent) },
                onClick = {
                    runCatching { findNavController().navigate(R.id.nav_rules) }
                }
            )
            switchPreference(
                key = HailData.AUTO_REAPPLY_RULES,
                defaultValue = false,
                titleId = R.string.pref_auto_reapply_rules_title,
                summaryId = R.string.pref_auto_reapply_rules_summary,
                icon = Icons.Outlined.Autorenew
            )
            horizontalDivider()
            preferenceCategory(key = "auto_freeze", title = { Text(text = stringResource(R.string.auto_freeze)) })
            switchPreference(
                rememberState = { autoFreezeAfterLock },
                onValueChange = { _, value ->
                    app.setAutoFreezeService(value)
                    true
                },
                titleId = R.string.auto_freeze_after_lock,
                icon = Icons.Outlined.ScreenLockPortrait
            )
            sliderPreference(
                key = HailData.AUTO_FREEZE_DELAY,
                defaultValue = 0f,
                title = { Text(text = stringResource(R.string.auto_freeze_delay)) },
                valueRange = 0f..30f,
                valueSteps = 29,
                enabled = { autoFreezeAfterLock.value },
                icon = { Icon(imageVector = Icons.Outlined.LockClock, contentDescription = null) },
                valueText = { Text(text = "%.0f".format(it)) },
            )
            switchPreference(
                key = HailData.SKIP_WHILE_CHARGING,
                defaultValue = false,
                titleId = R.string.skip_while_charging,
                enabled = autoFreezeAfterLock.value,
                icon = Icons.Outlined.BatteryChargingFull
            )
            switchPreference(
                key = HailData.SKIP_FOREGROUND_APP,
                defaultValue = false,
                onValueChange = { _, value ->
                    if (value && !HSystem.checkOpUsageStats(requireContext())) {
                        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        false
                    } else true
                },
                titleId = R.string.skip_foreground_app,
                enabled = autoFreezeAfterLock.value,
                icon = Icons.Outlined.Android
            )
            switchPreference(
                key = HailData.SKIP_NOTIFYING_APP,
                defaultValue = false,
                onValueChange = { _, value ->
                    val isGranted = NotificationManagerCompat.getEnabledListenerPackages(requireContext())
                        .contains(requireContext().packageName)
                    if (value && !isGranted) {
                        app.setAutoFreezeServiceEnabled(true)
                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        false
                    } else true
                },
                titleId = R.string.skip_notifying_app,
                enabled = autoFreezeAfterLock.value,
                icon = Icons.Outlined.NotificationsActive
            )
            horizontalDivider()
            preferenceCategory(key = "customize", title = { Text(text = stringResource(R.string.title_customize)) })
            listPreference(
                key = HailData.APP_THEME,
                defaultValue = HailData.FOLLOW_SYSTEM,
                onValueChange = { _, value ->
                    app.setAppTheme(value)
                    true
                },
                values = HailData.APP_THEME_VALUES,
                entriesId = R.array.app_theme_entries,
                titleId = R.string.app_theme,
                icon = Icons.Outlined.DarkMode
            )
            switchPreference(
                key = HailData.FULLSCREEN,
                defaultValue = true,
                onValueChange = { _, value ->
                    (activity as? MainActivity)?.applyFullscreen(value)
                    true
                },
                titleId = R.string.fullscreen,
                icon = Icons.Outlined.Fullscreen
            )
            listPreference(
                key = HailData.ICON_PACK,
                defaultValue = HailData.ACTION_NONE,
                onValueChange = { _, _ ->
                    AppIconCache.clear()
                    true
                },
                values = iconPackValues,
                titleId = R.string.icon_pack,
                icon = Icons.Outlined.Palette,
                summary = { iconPackName(it) },
                valueToText = ::iconPackName
            )
            switchPreference(
                key = HailData.GRAYSCALE_ICON,
                defaultValue = true,
                titleId = R.string.grayscale_icon,
                icon = Icons.Outlined.FilterBAndW
            )
            switchPreference(
                key = HailData.COMPACT_ICON,
                defaultValue = false,
                titleId = R.string.compact_icon,
                icon = Icons.Outlined.Apps
            )
            switchPreference(
                key = HailData.SYNTHESIZE_ADAPTIVE_ICONS,
                defaultValue = false,
                titleId = R.string.synthesize_adaptive_icons,
                icon = Icons.Outlined.Layers
            )
            sliderPreference(
                key = HailData.HOME_FONT_SIZE,
                defaultValue = 14f,
                title = { Text(text = stringResource(R.string.home_font_size)) },
                valueRange = 11f..16f,
                valueSteps = 4,
                icon = { Icon(imageVector = Icons.Outlined.TextFields, contentDescription = null) },
                valueText = { Text(text = "%.0f".format(it)) },
            )
            switchPreference(
                key = HailData.FUZZY_SEARCH,
                defaultValue = false,
                titleId = R.string.fuzzy_search,
                icon = Icons.AutoMirrored.Outlined.ManageSearch
            )
            switchPreference(
                key = HailData.NINE_KEY_SEARCH,
                defaultValue = false,
                titleId = R.string.nine_key,
                icon = Icons.Outlined.Dialpad
            )
            listPreference(
                key = HailData.TILE_ACTION,
                defaultValue = HailData.tileAction,
                values = HailData.TILE_ACTION_VALUES,
                entriesId = R.array.tile_action_entries,
                titleId = R.string.tile_action,
                icon = Icons.Outlined.DashboardCustomize
            )
            switchPreference(
                key = HailData.BIOMETRIC_LOGIN,
                defaultValue = false,
                onValueChange = { _, value ->
                    if (value) resetDynamicShortcuts()
                    true
                },
                titleId = R.string.action_biometric,
                icon = Icons.Outlined.Fingerprint
            )
            horizontalDivider()
            preferenceCategory(key = "permissions", title = { Text(text = stringResource(R.string.title_permissions_category)) })
            item(key = "all_files_access", contentType = "SpecialPermissionCard") {
                val colors = SanctumTheme.colors
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    GlassCard(
                        modifier = Modifier.clickable { openAllFilesAccessSettings() }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.FolderOpen,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.pref_all_files_access_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = stringResource(
                                            if (allFilesAccessGranted) {
                                                R.string.pref_all_files_access_granted
                                            } else {
                                                R.string.pref_all_files_access_denied
                                            }
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (allFilesAccessGranted) {
                                            colors.accent
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                                Switch(
                                    checked = allFilesAccessGranted,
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
                                text = stringResource(R.string.pref_all_files_access_os_note),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            horizontalDivider()
            preferenceCategory(key = "shortcuts", title = { Text(text = stringResource(R.string.title_shortcuts)) })
            preference(
                key = "add_pin_shortcut",
                title = { Text(text = stringResource(R.string.action_add_pin_shortcut)) },
                icon = { Icon(imageVector = Icons.AutoMirrored.Outlined.Shortcut, contentDescription = null) },
                onClick = ::addPinShortcut
            )
            listPreference(
                key = HailData.DYNAMIC_SHORTCUT_ACTION,
                defaultValue = HailData.ACTION_NONE,
                onValueChange = { _, action ->
                    HShortcuts.removeAllDynamicShortcuts()
                    HShortcuts.addDynamicShortcutAction(action)
                    true
                },
                values = HailData.DYNAMIC_SHORTCUT_ACTIONS,
                entriesId = R.array.dynamic_shortcut_entries,
                titleId = R.string.dynamic_shortcut_action,
                icon = Icons.Outlined.AppShortcut
            )
            preference(
                key = "clear_dynamic_shortcuts",
                title = { Text(text = stringResource(R.string.action_clear_dynamic_shortcuts)) },
                icon = { Icon(imageVector = Icons.Outlined.CleaningServices, contentDescription = null) },
                onClick = ::resetDynamicShortcuts
            )
            horizontalDivider()
            preferenceCategory(key = "about_info", title = { Text(text = stringResource(R.string.title_about_section)) })
            preference(
                key = "settings_version",
                title = { Text(text = stringResource(R.string.label_version)) },
                summary = {
                    Text(
                        text = HailData.VERSION,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                icon = { Icon(imageVector = Icons.Outlined.Info, contentDescription = null, tint = SanctumTheme.colors.accent) },
                onClick = {
                    HUI.copyText(HailData.VERSION)
                    HUI.showToast(R.string.msg_text_copied, HailData.VERSION)
                }
            )
            preference(
                key = "crash_logs",
                title = { Text(text = stringResource(R.string.title_crash_logs)) },
                summary = {
                    val summaryText = if (crashLogCount == 0) {
                        stringResource(R.string.summary_crash_logs_none_diag)
                    } else {
                        stringResource(R.string.summary_crash_logs_count, crashLogCount)
                    }
                    Text(
                        text = summaryText,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                icon = { Icon(imageVector = Icons.Outlined.BugReport, contentDescription = null, tint = SanctumTheme.colors.accent) },
                onClick = {
                    showCrashLogsDialog {
                        crashLogCount = CrashLogger.getLogFiles(app).size
                    }
                }
            )
        }

        if (showGeminiKeyDialog) {
            GeminiApiKeyDialog(
                initialKey = com.sanctum.tower.frulink.network.FruLinkManager.getGeminiApiKey(),
                onDismiss = { showGeminiKeyDialog = false },
                onSave = { newKey ->
                    com.sanctum.tower.frulink.network.FruLinkManager.setGeminiApiKey(newKey)
                    showGeminiKeyDialog = false
                }
            )
        }
    }

    @Composable
    private fun GeminiApiKeyDialog(
        initialKey: String,
        onDismiss: () -> Unit,
        onSave: (String?) -> Unit
    ) {
        var keyDraft by remember { mutableStateOf(initialKey) }
        var revealKey by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = SanctumTheme.colors.glassDialog,
            title = { Text(text = stringResource(R.string.pref_frulink_gemini_key_title)) },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.pref_frulink_gemini_key_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(text = stringResource(R.string.pref_frulink_gemini_key_title)) },
                        visualTransformation = if (revealKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { revealKey = !revealKey }) {
                                Icon(
                                    imageVector = if (revealKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = null
                                )
                            }
                        }
                    )
                }
            },
            dismissButton = {
                Row {
                    if (initialKey.isNotEmpty() || keyDraft.isNotEmpty()) {
                        TextButton(onClick = { onSave(null) }) {
                            Text(
                                text = stringResource(R.string.pref_frulink_gemini_key_clear),
                                color = SanctumTheme.colors.danger
                            )
                        }
                    }
                    TextButton(onClick = onDismiss) {
                        Text(text = stringResource(R.string.frulink_cancel))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onSave(keyDraft.trim()) }) {
                    Text(text = stringResource(R.string.frulink_save_peer))
                }
            }
        )
    }

    private fun LazyListScope.horizontalDivider() =
        item { HorizontalDivider(color = SanctumTheme.colors.glassBorder.copy(alpha = 0.35f)) }

    private fun LazyListScope.switchPreference(
        rememberState: @Composable () -> MutableState<Boolean>,
        onValueChange: (MutableState<Boolean>, Boolean) -> Boolean = { _, _ -> true },
        @StringRes titleId: Int,
        @StringRes summaryId: Int? = null,
        enabled: Boolean = true,
        icon: ImageVector,
    ) = item(key = titleId, contentType = "SwitchPreference") {
        val state = rememberState()
        SwitchPreference(
            value = state.value,
            onValueChange = { if (onValueChange(state, it)) state.value = it },
            title = { Text(text = stringResource(titleId)) },
            summary = summaryId?.let { id -> { Text(text = stringResource(id)) } },
            enabled = enabled,
            icon = { Icon(imageVector = icon, contentDescription = null) })
    }

    private fun LazyListScope.switchPreference(
        key: String,
        defaultValue: Boolean,
        onValueChange: (MutableState<Boolean>, Boolean) -> Boolean = { _, _ -> true },
        @StringRes titleId: Int,
        @StringRes summaryId: Int? = null,
        enabled: Boolean = true,
        icon: ImageVector,
    ) = switchPreference(
        rememberState = { rememberPreferenceState(key, defaultValue) },
        onValueChange = onValueChange,
        titleId = titleId,
        summaryId = summaryId,
        enabled = enabled,
        icon = icon
    )

    private fun LazyListScope.listPreference(
        key: String,
        defaultValue: String,
        onValueChange: (MutableState<String>, String) -> Boolean = { _, _ -> true },
        values: List<String>,
        @StringRes titleId: Int,
        icon: ImageVector,
        summary: @Composable (String) -> String,
        type: ListPreferenceType = ListPreferenceType.DROPDOWN_MENU,
        valueToText: (String) -> String
    ) = item(key = key, contentType = "ListPreference") {
        val state = rememberPreferenceState(key, defaultValue)
        ListPreference(
            value = state.value,
            onValueChange = { if (onValueChange(state, it)) state.value = it },
            values = values,
            title = { Text(text = stringResource(titleId)) },
            icon = { Icon(imageVector = icon, contentDescription = null) },
            summary = { Text(text = summary(state.value)) },
            type = type,
            valueToText = { AnnotatedString(valueToText(it)) })
    }

    private fun LazyListScope.listPreference(
        key: String,
        defaultValue: String,
        onValueChange: (MutableState<String>, String) -> Boolean = { _, _ -> true },
        values: List<String>,
        @ArrayRes entriesId: Int,
        @StringRes titleId: Int,
        icon: ImageVector,
        type: ListPreferenceType = ListPreferenceType.DROPDOWN_MENU
    ) = listPreference(
        key = key,
        defaultValue = defaultValue,
        onValueChange = onValueChange,
        values = values,
        titleId = titleId,
        icon = icon,
        summary = { it.toEntry(values, entriesId) },
        type = type,
        valueToText = { it.toEntry(values, entriesId) })

    private fun String.toEntry(values: List<String>, @ArrayRes entriesId: Int): String {
        val entries = resources.getStringArray(entriesId)
        val index = values.indexOf(this)
        return entries.getOrElse(index) { this }
    }

    private fun resetDynamicShortcuts() {
        HShortcuts.removeAllDynamicShortcuts()
        HShortcuts.addDynamicShortcutAction(HailData.dynamicShortcutAction)
    }

    private fun isAllFilesAccessGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    private fun openAllFilesAccessSettings() {
        if (!isAdded) return
        val ctx = context ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.fromParts("package", ctx.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launchedAppPage = runCatching {
                startActivity(appIntent)
                true
            }.getOrDefault(false)
            if (!launchedAppPage) {
                val allFilesIntent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { startActivity(allFilesIntent) }
            }
        } else {
            val detailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", ctx.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { startActivity(detailsIntent) }
        }
    }

    private fun iconPackName(pack: String): String = if (pack == HailData.ACTION_NONE) getString(R.string.action_none)
    else HPackages.getApplicationInfoOrNull(pack)?.loadLabel(app.packageManager)?.toString() ?: pack

    private fun showCrashLogsDialog(onUpdated: () -> Unit) {
        if (!isAdded) return
        val ctx = requireContext().applicationContext
        val hostActivity = activity ?: return
        HUI.showToast(R.string.crash_logs_loading)
        viewLifecycleOwner.lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) {
                CrashLogger.buildDiagnosticsReport(ctx, includeLogcat = true)
            }
            if (!isAdded || hostActivity.isFinishing || hostActivity.isDestroyed) return@launch

            val builder = MaterialAlertDialogBuilder(hostActivity)
                .setTitle(R.string.title_crash_logs)
                .setMessage(report.fullReportText)
                .setPositiveButton(android.R.string.copy) { _, _ ->
                    HUI.copyText(report.fullReportText)
                    HUI.showToast(R.string.msg_copied)
                }
                .setNeutralButton(R.string.action_export_crash_logs) { _, _ ->
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, getString(R.string.title_crash_logs))
                        putExtra(Intent.EXTRA_TEXT, report.fullReportText)
                    }
                    runCatching {
                        startActivity(Intent.createChooser(shareIntent, getString(R.string.action_export_crash_logs)))
                    }
                }

            if (report.javaLogCount > 0) {
                builder.setNegativeButton(R.string.action_clear) { _, _ ->
                    CrashLogger.clearLogs(ctx)
                    HUI.showToast(R.string.msg_crash_logs_cleared)
                    onUpdated()
                }
            } else {
                builder.setNegativeButton(android.R.string.cancel, null)
            }

            builder.show()
                .findViewById<MaterialTextView>(android.R.id.message)
                ?.setTextIsSelectable(true)
            onUpdated()
        }
    }

    private fun addPinShortcut() {
        if (!isAdded) return
        MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.action_add_pin_shortcut)
            .setItems(R.array.pin_shortcut_entries) { _, which ->
                if (!isAdded) return@setItems
                when (which) {
                    0 -> MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.action_freeze_tag)
                        .setItems(HailData.tags.map { it.first }.toTypedArray()) { _, index ->
                            val tag = HailData.tags.getOrNull(index)?.first ?: return@setItems
                            val icon = AppCompatResources.getDrawable(
                                requireContext(), R.drawable.ic_round_frozen_shortcut
                            ) ?: return@setItems
                            HShortcuts.addPinShortcut(
                                icon,
                                HailApi.ACTION_FREEZE_TAG + tag,
                                tag,
                                HailApi.getIntentForTag(HailApi.ACTION_FREEZE_TAG, tag)
                            )
                        }.setNegativeButton(android.R.string.cancel, null).show()

                    1 -> MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.action_unfreeze_tag)
                        .setItems(HailData.tags.map { it.first }.toTypedArray()) { _, index ->
                            val tag = HailData.tags.getOrNull(index)?.first ?: return@setItems
                            val icon = AppCompatResources.getDrawable(
                                requireContext(), R.drawable.ic_round_unfrozen_shortcut
                            ) ?: return@setItems
                            HShortcuts.addPinShortcut(
                                icon,
                                HailApi.ACTION_UNFREEZE_TAG + tag,
                                tag,
                                HailApi.getIntentForTag(HailApi.ACTION_UNFREEZE_TAG, tag)
                            )
                        }.setNegativeButton(android.R.string.cancel, null).show()

                    2 -> AppCompatResources.getDrawable(
                        requireContext(), R.drawable.ic_round_frozen_shortcut
                    )?.let { icon ->
                        HShortcuts.addPinShortcut(
                            icon,
                            HailApi.ACTION_FREEZE_ALL,
                            getString(R.string.action_freeze_all),
                            HailApi.getActionIntent(HailApi.ACTION_FREEZE_ALL, requireContext())
                        )
                    }

                    3 -> AppCompatResources.getDrawable(
                        requireContext(), R.drawable.ic_round_unfrozen_shortcut
                    )?.let { icon ->
                        HShortcuts.addPinShortcut(
                            icon,
                            HailApi.ACTION_UNFREEZE_ALL,
                            getString(R.string.action_unfreeze_all),
                            HailApi.getActionIntent(HailApi.ACTION_UNFREEZE_ALL, requireContext())
                        )
                    }

                    4 -> AppCompatResources.getDrawable(
                        requireContext(), R.drawable.ic_round_frozen_shortcut
                    )?.let { icon ->
                        HShortcuts.addPinShortcut(
                            icon,
                            HailApi.ACTION_FREEZE_NON_WHITELISTED,
                            getString(R.string.action_freeze_non_whitelisted),
                            HailApi.getActionIntent(HailApi.ACTION_FREEZE_NON_WHITELISTED, requireContext())
                        )
                    }

                    5 -> AppCompatResources.getDrawable(
                        requireContext(), R.drawable.ic_outline_lock_shortcut
                    )?.let { icon ->
                        HShortcuts.addPinShortcut(
                            icon,
                            HailApi.ACTION_LOCK,
                            getString(R.string.action_lock),
                            HailApi.getActionIntent(HailApi.ACTION_LOCK, requireContext())
                        )
                    }

                    6 -> AppCompatResources.getDrawable(
                        requireContext(), R.drawable.ic_outline_lock_shortcut
                    )?.let { icon ->
                        HShortcuts.addPinShortcut(
                            icon,
                            HailApi.ACTION_LOCK_FREEZE,
                            getString(R.string.action_lock_freeze),
                            HailApi.getActionIntent(HailApi.ACTION_LOCK_FREEZE, requireContext())
                        )
                    }
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    fun onWorkingModeChange(rememberState: MutableState<String>, mode: String): Boolean {
        // Show/hide terminal menu.
        activity.invalidateOptionsMenu()
        when {
            mode.startsWith(HailData.OWNER) -> if (!HPolicy.isDeviceOwnerActive) {
                MaterialAlertDialogBuilder(requireActivity()).setTitle(R.string.title_set_owner)
                    .setMessage(getString(R.string.msg_set_owner, HPolicy.ADB_COMMAND))
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(android.R.string.copy) { _, _ ->
                        HUI.copyText(HPolicy.ADB_COMMAND)
                        HUI.showToast(R.string.msg_text_copied, HPolicy.ADB_COMMAND)
                    }.show()
                    .findViewById<MaterialTextView>(android.R.id.message)?.setTextIsSelectable(true)
                return false
            }

            mode.startsWith(HailData.DHIZUKU) -> return runCatching {
                Dhizuku.init(app)
                when {
                    Dhizuku.isPermissionGranted() -> true
                    else -> {
                        lifecycleScope.launch {
                            val result = callbackFlow {
                                Dhizuku.requestPermission(object : DhizukuRequestPermissionListener() {
                                    override fun onRequestPermission(grantResult: Int) {
                                        trySendBlocking(grantResult == PackageManager.PERMISSION_GRANTED)
                                    }
                                })
                                awaitClose()
                            }.first()
                            if (result) {
                                rememberState.value = mode
                                if (HTarget.O) HDhizuku.setDelegatedScopes()
                            }
                        }
                        false
                    }
                }
            }.getOrElse {
                HLog.e(it)
                HUI.showToast(R.string.permission_denied)
                false
            }

            mode.startsWith(HailData.SU) -> if (!HShell.checkSU) {
                HUI.showToast(R.string.permission_denied)
                return false
            }

            mode == HailData.MODE_JAILBREAK_DISABLE -> if (
                ContextCompat.checkSelfPermission(
                    requireContext(),
                    CHANGE_COMPONENT_ENABLED_STATE
                ) == PackageManager.PERMISSION_DENIED
                && !HShell.grantPermission(requireContext().packageName, CHANGE_COMPONENT_ENABLED_STATE)
            ) {
                HUI.showToast(R.string.permission_denied)
                return false
            }

            mode.startsWith(HailData.SHIZUKU) -> return runCatching {
                when (HDaemon.getStatus(requireContext())) {
                    HDaemon.DaemonStatus.NOT_INSTALLED,
                    HDaemon.DaemonStatus.SERVER_NOT_RUNNING -> {
                        HUI.showToast(R.string.uninstall_reason_shizuku_not_running)
                        (activity as? MainActivity)?.openSanctumDaemonScreen()
                        false
                    }
                    HDaemon.DaemonStatus.READY -> {
                        if (Shizuku.isPreV11()) throw IllegalStateException("unsupported daemon version")
                        true
                    }
                    HDaemon.DaemonStatus.PERMISSION_DENIED -> {
                        if (Shizuku.isPreV11()) throw IllegalStateException("unsupported daemon version")
                        if (Shizuku.shouldShowRequestPermissionRationale()) {
                            HUI.showToast(R.string.uninstall_reason_shizuku_permission_denied)
                            false
                        } else {
                            viewLifecycleOwner.lifecycleScope.launch {
                                val result = callbackFlow {
                                    val shizukuRequestCode = 0
                                    val listener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
                                        if (requestCode != shizukuRequestCode) return@OnRequestPermissionResultListener
                                        trySendBlocking(grantResult == PackageManager.PERMISSION_GRANTED)
                                    }
                                    Shizuku.addRequestPermissionResultListener(listener)
                                    Shizuku.requestPermission(shizukuRequestCode)
                                    awaitClose {
                                        Shizuku.removeRequestPermissionResultListener(listener)
                                    }
                                }.first()
                                if (isAdded) {
                                    if (result) {
                                        rememberState.value = mode
                                    } else {
                                        HUI.showToast(
                                            HDaemon.getUnavailableReason(requireContext())
                                                ?: getString(R.string.uninstall_reason_shizuku_permission_denied)
                                        )
                                    }
                                }
                            }
                            false
                        }
                    }
                }
            }.getOrElse {
                HLog.e(it)
                val reason = HDaemon.getUnavailableReason(requireContext())
                if (reason != null) {
                    HUI.showToast(reason)
                } else {
                    HUI.showToast(R.string.uninstall_reason_shizuku_permission_denied)
                }
                false
            }

            mode.startsWith(HailData.ISLAND) -> return runCatching {
                when {
                    mode == HailData.MODE_ISLAND_HIDE && HIsland.freezePermissionGranted() -> true
                    mode == HailData.MODE_ISLAND_SUSPEND && HIsland.suspendPermissionGranted() -> true
                    else -> {
                        lifecycleScope.launch {
                            requestPermissionLauncher.launch(
                                if (mode == HailData.MODE_ISLAND_HIDE) HIsland.PERMISSION_FREEZE_PACKAGE
                                else HIsland.PERMISSION_SUSPEND_PACKAGE
                            )
                        }
                        false
                    }
                }
            }.getOrElse {
                HLog.e(it)
                HUI.showToast(R.string.permission_denied)
                false
            }.also {
                if (it) {
                    HIsland.checkOwnerApp()
                }
            }

            mode.startsWith(HailData.PRIVAPP) -> if (!HPackages.isPrivilegedApp(app.packageName)) {
                HUI.showToast(R.string.permission_denied)
                return false
            }
        }

        return true
    }

    private suspend fun onTerminalResult(exitValue: Int, msg: String?) = withContext(Dispatchers.Main) {
        if (!isAdded || (exitValue == 0 && msg.isNullOrBlank())) return@withContext
        val resultDialog = MaterialAlertDialogBuilder(requireActivity()).apply {
            if (!msg.isNullOrBlank()) {
                if (exitValue != 0) {
                    setTitle(getString(R.string.operation_failed, exitValue.toString()))
                }
                setMessage(msg)
                setNeutralButton(android.R.string.copy) { _, _ -> HUI.copyText(msg) }
            } else if (exitValue != 0) {
                setMessage(getString(R.string.operation_failed, exitValue.toString()))
            }
        }.setPositiveButton(android.R.string.ok, null).show()
        val messageView = resultDialog.findViewById<MaterialTextView>(android.R.id.message)
        messageView?.setTextIsSelectable(true)
        if (!msg.isNullOrBlank()) {
            messageView?.typeface = runCatching {
                ResourcesCompat.getFont(requireContext(), R.font.vt323_regular)
            }.getOrNull() ?: Typeface.MONOSPACE
        }
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_terminal -> {
                showTerminalDialog()
                return true
            }
            R.id.action_remove_owner -> (requireActivity() as MainActivity).ownerRemoveDialog()
            R.id.action_help -> showHelpDialog()
        }
        return false
    }

    private fun showHelpDialog() {
        MaterialAlertDialogBuilder(requireActivity())
            .setTitle(R.string.action_help)
            .setMessage(R.string.msg_help_plain)
            .setPositiveButton(android.R.string.ok, null)
            .show()
            .findViewById<MaterialTextView>(android.R.id.message)
            ?.setTextIsSelectable(true)
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_settings, menu)
    }

    override fun onPrepareMenu(menu: Menu) {
        super.onPrepareMenu(menu)
        menu.findItem(R.id.action_terminal)?.isVisible =
            HailData.workingMode.startsWith(HailData.SU) ||
            HailData.workingMode.startsWith(HailData.JAILBREAK) ||
            HailData.workingMode.startsWith(HailData.SHIZUKU)
        if (HPolicy.isDeviceOwnerActive) menu.findItem(R.id.action_remove_owner)?.isVisible = true
    }

    private fun showTerminalDialog() {
        val binding = DialogInputBinding.inflate(layoutInflater)
        binding.inputLayout.setHint(R.string.command)
        binding.editText.run {
            setSingleLine()
            filters = arrayOf()
        }
        val titleBinding = DialogTerminalTitleBinding.inflate(layoutInflater)
        runCatching {
            ResourcesCompat.getFont(requireContext(), R.font.pixelify_sans)
        }.getOrNull()?.let { titleBinding.tvDialogTitle.typeface = it }
        val dialog = MaterialAlertDialogBuilder(requireActivity())
            .setCustomTitle(titleBinding.root)
            .setView(binding.root)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                lifecycleScope.launch {
                    val result = AppManager.execute(binding.editText.text.toString())
                    onTerminalResult(result.first, result.second)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            titleBinding.btnTermuxTerminal.isVisible = true
            titleBinding.btnTermuxTerminal.isEnabled = true
            TooltipCompat.setTooltipText(
                titleBinding.btnTermuxTerminal,
                getString(R.string.termux_terminal_icon_cd)
            )
            titleBinding.btnTermuxTerminal.setOnClickListener {
                dialog.dismiss()
                startActivity(Intent(requireContext(), TerminalActivity::class.java))
            }
        } else {
            titleBinding.btnTermuxTerminal.isVisible = false
            titleBinding.btnTermuxTerminal.isEnabled = false
        }

        dialog.show()
    }
}