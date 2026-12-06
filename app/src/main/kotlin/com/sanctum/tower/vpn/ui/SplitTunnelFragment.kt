package com.sanctum.tower.vpn.ui

import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.os.bundleOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.fragment.findNavController
import com.sanctum.tower.R
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.vpn.model.SplitTunnelMode
import com.sanctum.tower.vpn.model.VpnSettings
import com.sanctum.tower.vpn.service.SanctumVpnService
import com.sanctum.tower.vpn.storage.VpnVault

class SplitTunnelFragment : MainFragment() {

    private lateinit var vault: VpnVault
    private var lastNavTime = 0L

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        vault = VpnVault.get(requireContext())
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    SplitTunnelScreen()
                }
            }
        }
    }

    @Composable
    private fun SplitTunnelScreen() {
        val context = LocalContext.current
        var settings by remember { mutableStateOf(vault.getSettings()) }
        val lifecycleOwner = viewLifecycleOwner

        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    settings = vault.getSettings()
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }

        fun updateSettings(updated: VpnSettings) {
            if (updated == settings) return
            settings = updated
            vault.saveSettings(updated)
            SanctumVpnService.reapplySplitTunnelIfActive(context)
        }

        val colors = SanctumTheme.colors
        val bottomDockPadding = rememberBottomDockPaddingDp()

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 16.dp,
                end = 16.dp,
                bottom = 16.dp + bottomDockPadding
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Mode: Excluded / Included
            item {
                GlassCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.vpn_split_tunnel_mode),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.accent
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    updateSettings(settings.copy(splitTunnelMode = SplitTunnelMode.EXCLUDED))
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.splitTunnelMode == SplitTunnelMode.EXCLUDED,
                                onClick = {
                                    updateSettings(settings.copy(splitTunnelMode = SplitTunnelMode.EXCLUDED))
                                },
                                colors = RadioButtonDefaults.colors(selectedColor = colors.accent)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.vpn_split_mode_exclude),
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    updateSettings(settings.copy(splitTunnelMode = SplitTunnelMode.INCLUDED))
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.splitTunnelMode == SplitTunnelMode.INCLUDED,
                                onClick = {
                                    updateSettings(settings.copy(splitTunnelMode = SplitTunnelMode.INCLUDED))
                                },
                                colors = RadioButtonDefaults.colors(selectedColor = colors.accent)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.vpn_split_mode_include),
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }

            // 2. Apps
            item {
                val appCount = settings.splitTunnelPackages.size
                val appsSummary = if (appCount == 0) {
                    stringResource(R.string.vpn_split_apps_none)
                } else {
                    stringResource(R.string.vpn_split_apps_selected_count, appCount)
                }
                SplitTunnelNavRow(
                    icon = Icons.Outlined.Apps,
                    title = stringResource(R.string.vpn_split_apps_title),
                    subtitle = appsSummary,
                    onClick = { openAppPicker() }
                )
            }

            // 3. Whitelist
            item {
                val count = settings.splitTunnelWhitelist.size
                val countText = when (count) {
                    0 -> stringResource(R.string.vpn_split_list_empty)
                    1 -> stringResource(R.string.vpn_split_list_count_one)
                    else -> stringResource(R.string.vpn_split_list_count, count)
                }
                SplitTunnelNavRow(
                    icon = Icons.Outlined.CheckCircleOutline,
                    title = stringResource(R.string.vpn_split_whitelist),
                    subtitle = "${stringResource(R.string.vpn_split_whitelist_desc)} ($countText)",
                    onClick = { openAddressList(SplitTunnelListFragment.TYPE_WHITELIST) }
                )
            }

            // 4. Blocklist
            item {
                val count = settings.splitTunnelBlocklist.size
                val countText = when (count) {
                    0 -> stringResource(R.string.vpn_split_list_empty)
                    1 -> stringResource(R.string.vpn_split_list_count_one)
                    else -> stringResource(R.string.vpn_split_list_count, count)
                }
                SplitTunnelNavRow(
                    icon = Icons.Outlined.Block,
                    title = stringResource(R.string.vpn_split_blocklist),
                    subtitle = "${stringResource(R.string.vpn_split_blocklist_desc)} ($countText)",
                    onClick = { openAddressList(SplitTunnelListFragment.TYPE_BLOCKLIST) }
                )
            }
        }
    }

    @Composable
    private fun SplitTunnelNavRow(
        icon: ImageVector,
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        GlassCard(modifier = Modifier.clickable(onClick = onClick)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Outlined.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }

    private fun openAppPicker() {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 400L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_split_tunnel) return
        lastNavTime = now
        runCatching { navController.navigate(R.id.nav_split_tunnel_apps) }
    }

    private fun openAddressList(listType: String) {
        if (!isAdded || view == null || parentFragmentManager.isStateSaved) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavTime < 400L) return
        val navController = runCatching { findNavController() }.getOrNull() ?: return
        if (navController.currentDestination?.id != R.id.nav_split_tunnel) return
        lastNavTime = now
        runCatching {
            navController.navigate(
                R.id.nav_split_tunnel_list,
                bundleOf(SplitTunnelListFragment.ARG_LIST_TYPE to listType)
            )
        }
    }
}
