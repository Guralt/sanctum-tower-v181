package com.sanctum.tower.vpn.ui

import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.navigation.fragment.findNavController
import com.sanctum.tower.R
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.vpn.service.SanctumVpnService
import com.sanctum.tower.vpn.storage.VpnVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private data class PickerAppEntry(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
    val appInfo: ApplicationInfo
)

class SplitTunnelAppsFragment : MainFragment(), MenuProvider {

    private lateinit var vault: VpnVault
    private var draftSelected: Set<String> = emptySet()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        vault = VpnVault.get(requireContext())
        draftSelected = vault.getSettings().splitTunnelPackages

        val menuHost = requireActivity() as MenuHost
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    SplitTunnelAppsScreen(
                        initialSelected = draftSelected,
                        onDraftChanged = { updated -> draftSelected = updated }
                    )
                }
            }
        }
    }

    override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
        menuInflater.inflate(R.menu.menu_split_tunnel_apps, menu)
    }

    override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
        if (menuItem.itemId == R.id.action_save_split_apps) {
            val current = vault.getSettings()
            val updatedPackages = HashSet(draftSelected)
            if (updatedPackages != current.splitTunnelPackages) {
                vault.saveSettings(current.copy(splitTunnelPackages = updatedPackages))
                SanctumVpnService.reapplySplitTunnelIfActive(requireContext())
            }
            if (isAdded && !parentFragmentManager.isStateSaved) {
                runCatching { findNavController().popBackStack() }
            }
            return true
        }
        return false
    }

    @Composable
    private fun SplitTunnelAppsScreen(
        initialSelected: Set<String>,
        onDraftChanged: (Set<String>) -> Unit
    ) {
        val context = LocalContext.current
        var selected by remember { mutableStateOf(initialSelected) }
        var query by remember { mutableStateOf("") }
        var showSystemApps by remember { mutableStateOf(false) }
        var allApps by remember { mutableStateOf<List<PickerAppEntry>?>(null) }

        LaunchedEffect(Unit) {
            val loaded = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                val selfPkg = context.packageName
                runCatching { HPackages.getInstalledApplications() }
                    .getOrDefault(emptyList())
                    .filter { !HPackages.isAppUninstalled(it) && it.packageName != selfPkg }
                    .map { info ->
                        PickerAppEntry(
                            packageName = info.packageName,
                            label = AppIconCache.getLabel(info, pm),
                            isSystemApp = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                            appInfo = info
                        )
                    }
                    .sortedBy { it.label.lowercase(Locale.ROOT) }
            }
            allApps = loaded
        }

        fun togglePackage(pkg: String) {
            val next = HashSet(selected)
            if (!next.add(pkg)) {
                next.remove(pkg)
            }
            selected = next
            onDraftChanged(next)
        }

        val appsSnapshot = allApps
        val matchingApps = remember(appsSnapshot, query) {
            if (appsSnapshot == null) emptyList()
            else if (query.isBlank()) appsSnapshot
            else appsSnapshot.filter {
                it.label.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true)
            }
        }

        val selectedApps = remember(matchingApps, selected) {
            matchingApps.filter { it.packageName in selected }
        }
        val unselectedUserApps = remember(matchingApps, selected) {
            matchingApps.filter { it.packageName !in selected && !it.isSystemApp }
        }
        val unselectedSystemApps = remember(matchingApps, selected) {
            matchingApps.filter { it.packageName !in selected && it.isSystemApp }
        }

        val colors = SanctumTheme.colors
        val bottomDockPadding = rememberBottomDockPaddingDp()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
        ) {
            val noSelectionColors = remember {
                TextSelectionColors(
                    handleColor = Color.Transparent,
                    backgroundColor = Color.Transparent
                )
            }
            val noOpTextToolbar = remember {
                object : TextToolbar {
                    override val status: TextToolbarStatus = TextToolbarStatus.Hidden
                    override fun showMenu(
                        rect: Rect,
                        onCopyRequested: (() -> Unit)?,
                        onPasteRequested: (() -> Unit)?,
                        onCutRequested: (() -> Unit)?,
                        onSelectAllRequested: (() -> Unit)?
                    ) = Unit
                    override fun hide() = Unit
                }
            }
            CompositionLocalProvider(
                LocalTextSelectionColors provides noSelectionColors,
                LocalTextToolbar provides noOpTextToolbar
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.vpn_split_search_hint)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(
                                    requireUnconsumed = false,
                                    pass = PointerEventPass.Initial
                                )
                                val longPressMs =
                                    (viewConfiguration.longPressTimeoutMillis - 40L).coerceAtLeast(150L)
                                var allReleased = false
                                withTimeoutOrNull(longPressMs) {
                                    while (!allReleased) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (event.changes.all { !it.pressed }) {
                                            allReleased = true
                                        }
                                    }
                                }
                                if (!allReleased) {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        event.changes.forEach { it.consume() }
                                        if (event.changes.all { !it.pressed }) break
                                    }
                                }
                            }
                        }
                )
            }

            if (appsSnapshot == null) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = colors.accent)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 12.dp + bottomDockPadding)
                ) {
                    items(
                        items = selectedApps,
                        key = { "sel_${it.packageName}" }
                    ) { app ->
                        CompactAppPickerRow(
                            app = app,
                            isSelected = true,
                            onToggle = { togglePackage(app.packageName) }
                        )
                        HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.2f))
                    }

                    items(
                        items = unselectedUserApps,
                        key = { "usr_${it.packageName}" }
                    ) { app ->
                        CompactAppPickerRow(
                            app = app,
                            isSelected = false,
                            onToggle = { togglePackage(app.packageName) }
                        )
                        HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.2f))
                    }

                    if (unselectedSystemApps.isNotEmpty()) {
                        val expandSystem = query.isNotBlank() || showSystemApps
                        if (query.isBlank()) {
                            item(key = "see_more_system") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showSystemApps = !showSystemApps }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (showSystemApps) {
                                            stringResource(R.string.vpn_split_see_less)
                                        } else {
                                            stringResource(R.string.vpn_split_see_more, unselectedSystemApps.size)
                                        },
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.accent,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(
                                        imageVector = if (showSystemApps) {
                                            Icons.Outlined.ExpandLess
                                        } else {
                                            Icons.Outlined.ExpandMore
                                        },
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.3f))
                            }
                        }

                        if (expandSystem) {
                            items(
                                items = unselectedSystemApps,
                                key = { "sys_${it.packageName}" }
                            ) { app ->
                                CompactAppPickerRow(
                                    app = app,
                                    isSelected = false,
                                    onToggle = { togglePackage(app.packageName) }
                                )
                                HorizontalDivider(color = colors.glassBorder.copy(alpha = 0.2f))
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun CompactAppPickerRow(
        app: PickerAppEntry,
        isSelected: Boolean,
        onToggle: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CompactAppIcon(appInfo = app.appInfo, size = 28.dp)
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = app.label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Checkbox(
                checked = isSelected,
                onCheckedChange = null,
                modifier = Modifier.size(20.dp),
                colors = CheckboxDefaults.colors(checkedColor = colors.accent)
            )
        }
    }

    @Composable
    private fun CompactAppIcon(
        appInfo: ApplicationInfo,
        size: Dp
    ) {
        val context = LocalContext.current
        val sizePx = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(1)
        val iconBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = appInfo.packageName) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    AppIconCache.getOrLoadBitmap(context, appInfo, HPackages.myUserId, sizePx).asImageBitmap()
                }.getOrNull()
            }
        }

        val bitmap = iconBitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = Modifier.size(size)
            )
        } else {
            Box(
                modifier = Modifier.size(size),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Android,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}
