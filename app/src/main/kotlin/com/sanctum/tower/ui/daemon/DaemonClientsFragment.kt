package com.sanctum.tower.ui.daemon

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.R
import com.sanctum.tower.daemon.SanctumTowerManager
import com.sanctum.tower.shizuku.server.ClientPermissionStore
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.DotGothic16FontFamily
import com.sanctum.tower.ui.theme.PixelifySansFontFamily
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.ShizukuApiConstants
import java.util.Locale

internal data class DaemonClientAppRow(
    val packageName: String,
    val uid: Int,
    val label: String,
    val isSystem: Boolean,
    val isDisabled: Boolean,
    val isHidden: Boolean,
    val isAllowed: Boolean,
    val appInfo: ApplicationInfo?
)

private enum class ClientCategoryFilter {
    ALL, USER, SYSTEM, DISABLED, HIDDEN
}

private enum class ClientPermissionFilter {
    GRANTED, REVOKED
}

private val ClientsVt323FontFamily = FontFamily(Font(R.font.vt323_regular, FontWeight.Normal))

internal suspend fun loadDaemonClientRows(context: Context): List<DaemonClientAppRow> =
    withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val store = ClientPermissionStore.getInstance(appCtx)
        val storedByPkg = store.listThirdPartyClients().associateBy { it.packageName }

        @Suppress("DEPRECATION")
        val flags = PackageManager.GET_PERMISSIONS or
            PackageManager.MATCH_UNINSTALLED_PACKAGES or
            PackageManager.MATCH_DISABLED_COMPONENTS

        val installedPackages: List<PackageInfo> = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(flags)
            }
        }.getOrDefault(emptyList())

        val resultMap = linkedMapOf<String, DaemonClientAppRow>()

        for (pkgInfo in installedPackages) {
            val pkgName = pkgInfo.packageName ?: continue
            if (pkgName == BuildConfig.APPLICATION_ID) continue

            val requestsPermission = pkgInfo.requestedPermissions?.any {
                it == ShizukuApiConstants.PERMISSION
            } == true
            val stored = storedByPkg[pkgName]
            if (!requestsPermission && stored == null) continue

            val appInfo = pkgInfo.applicationInfo
            val label = if (appInfo != null) {
                AppIconCache.getLabel(appInfo, pm)
            } else {
                pkgName
            }
            val uid = appInfo?.uid ?: stored?.lastSeenUid ?: -1
            val isSystem = appInfo != null &&
                (appInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
            val isDisabled = appInfo != null && !appInfo.enabled
            val isHidden = appInfo != null &&
                (HPackages.isAppHidden(appInfo) || HPackages.isAppUninstalled(appInfo))

            resultMap[pkgName] = DaemonClientAppRow(
                packageName = pkgName,
                uid = uid,
                label = label,
                isSystem = isSystem,
                isDisabled = isDisabled,
                isHidden = isHidden,
                isAllowed = stored?.isAllowed() == true,
                appInfo = appInfo
            )
        }

        for ((pkgName, record) in storedByPkg) {
            if (pkgName == BuildConfig.APPLICATION_ID || resultMap.containsKey(pkgName)) continue
            val appInfo = HPackages.getApplicationInfoOrNull(pkgName)
            val label = if (appInfo != null) {
                AppIconCache.getLabel(appInfo, pm)
            } else {
                pkgName
            }
            val uid = appInfo?.uid ?: record.lastSeenUid
            val isSystem = appInfo != null &&
                (appInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
            val isDisabled = appInfo != null && !appInfo.enabled
            val isHidden = appInfo == null ||
                HPackages.isAppHidden(appInfo) ||
                HPackages.isAppUninstalled(appInfo)

            resultMap[pkgName] = DaemonClientAppRow(
                packageName = pkgName,
                uid = uid,
                label = label,
                isSystem = isSystem,
                isDisabled = isDisabled,
                isHidden = isHidden,
                isAllowed = record.isAllowed(),
                appInfo = appInfo
            )
        }

        resultMap.values.sortedWith(
            compareBy<DaemonClientAppRow> { it.label.lowercase(Locale.ROOT) }
                .thenBy { it.packageName }
        )
    }

class DaemonClientsFragment : MainFragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    DaemonClientsScreen(lifecycleOwner = viewLifecycleOwner)
                }
            }
        }
    }
}

@Composable
private fun DaemonClientsScreen(lifecycleOwner: LifecycleOwner) {
    val context = LocalContext.current
    val colors = SanctumTheme.colors
    val scope = rememberCoroutineScope()

    val uiState by SanctumTowerManager.uiState.collectAsState()
    var rows by remember { mutableStateOf<List<DaemonClientAppRow>?>(null) }
    var query by remember { mutableStateOf("") }
    var categoryFilter by remember { mutableStateOf(ClientCategoryFilter.ALL) }
    var permissionFilter by remember { mutableStateOf<ClientPermissionFilter?>(null) }

    LaunchedEffect(uiState?.authorizedClients) {
        rows = loadDaemonClientRows(context)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                SanctumTowerManager.refreshNow(context)
                scope.launch {
                    rows = loadDaemonClientRows(context)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val allRows = rows
    val filteredRows = remember(allRows, query, categoryFilter, permissionFilter) {
        if (allRows == null) {
            emptyList()
        } else {
            allRows.filter { row ->
                val matchesQuery = query.isBlank() ||
                    row.label.contains(query, ignoreCase = true) ||
                    row.packageName.contains(query, ignoreCase = true)
                val matchesCategory = when (categoryFilter) {
                    ClientCategoryFilter.ALL -> true
                    ClientCategoryFilter.USER -> !row.isSystem
                    ClientCategoryFilter.SYSTEM -> row.isSystem
                    ClientCategoryFilter.DISABLED -> row.isDisabled
                    ClientCategoryFilter.HIDDEN -> row.isHidden
                }
                val matchesPerm = when (permissionFilter) {
                    null -> true
                    ClientPermissionFilter.GRANTED -> row.isAllowed
                    ClientPermissionFilter.REVOKED -> !row.isAllowed
                }
                matchesQuery && matchesCategory && matchesPerm
            }
        }
    }

    val grantedCount = remember(allRows) { allRows?.count { it.isAllowed } ?: 0 }
    val totalCount = allRows?.size ?: 0

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.daemon_clients_screen_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (totalCount > 0) {
                        stringResource(R.string.daemon_clients_summary_counts, grantedCount, totalCount)
                    } else {
                        stringResource(R.string.sanctum_shizuku_clients_empty)
                    },
                    fontFamily = DotGothic16FontFamily,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            OutlinedButton(
                onClick = {
                    val targets = filteredRows
                    if (targets.isEmpty()) return@OutlinedButton
                    val targetAllow = targets.any { !it.isAllowed }
                    val targetPackages = targets.mapTo(HashSet()) { it.packageName }
                    rows = rows?.map { item ->
                        if (item.packageName in targetPackages) {
                            item.copy(isAllowed = targetAllow)
                        } else {
                            item
                        }
                    }
                    scope.launch(Dispatchers.IO) {
                        for (item in targets) {
                            if (item.isAllowed != targetAllow) {
                                SanctumTowerManager.setThirdPartyClientAllowed(
                                    context = context,
                                    packageName = item.packageName,
                                    uid = item.uid,
                                    allowed = targetAllow
                                )
                            }
                        }
                    }
                },
                enabled = filteredRows.isNotEmpty(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    1.dp,
                    if (filteredRows.isNotEmpty()) colors.accent else colors.glassBorder
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = stringResource(R.string.daemon_clients_toggle_all),
                    fontFamily = PixelifySansFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    color = if (filteredRows.isNotEmpty()) {
                        colors.accent
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }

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
                placeholder = {
                    Text(
                        text = stringResource(R.string.daemon_clients_search_hint),
                        fontFamily = DotGothic16FontFamily,
                        fontSize = 13.sp
                    )
                },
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
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.glassBorder,
                    focusedContainerColor = colors.glassPanel,
                    unfocusedContainerColor = colors.glassPanel
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DaemonFilterButton(
                label = stringResource(R.string.daemon_clients_filter_all),
                selected = categoryFilter == ClientCategoryFilter.ALL,
                onClick = { categoryFilter = ClientCategoryFilter.ALL }
            )
            DaemonFilterButton(
                label = stringResource(R.string.daemon_clients_filter_user),
                selected = categoryFilter == ClientCategoryFilter.USER,
                onClick = { categoryFilter = ClientCategoryFilter.USER }
            )
            DaemonFilterButton(
                label = stringResource(R.string.daemon_clients_filter_system),
                selected = categoryFilter == ClientCategoryFilter.SYSTEM,
                onClick = { categoryFilter = ClientCategoryFilter.SYSTEM }
            )
            DaemonFilterButton(
                label = stringResource(R.string.daemon_clients_filter_disabled),
                selected = categoryFilter == ClientCategoryFilter.DISABLED,
                onClick = { categoryFilter = ClientCategoryFilter.DISABLED }
            )
            DaemonFilterButton(
                label = stringResource(R.string.daemon_clients_filter_hidden),
                selected = categoryFilter == ClientCategoryFilter.HIDDEN,
                onClick = { categoryFilter = ClientCategoryFilter.HIDDEN }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DaemonFilterButton(
                label = stringResource(R.string.daemon_clients_filter_granted),
                selected = permissionFilter == ClientPermissionFilter.GRANTED,
                onClick = {
                    permissionFilter = if (permissionFilter == ClientPermissionFilter.GRANTED) {
                        null
                    } else {
                        ClientPermissionFilter.GRANTED
                    }
                }
            )
            DaemonFilterButton(
                label = stringResource(R.string.daemon_clients_filter_revoked),
                selected = permissionFilter == ClientPermissionFilter.REVOKED,
                onClick = {
                    permissionFilter = if (permissionFilter == ClientPermissionFilter.REVOKED) {
                        null
                    } else {
                        ClientPermissionFilter.REVOKED
                    }
                }
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        when {
            allRows == null -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = colors.accent)
                }
            }

            filteredRows.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.glassPanel,
                        border = BorderStroke(1.dp, colors.glassBorder)
                    ) {
                        Text(
                            text = if (allRows.isEmpty()) {
                                stringResource(R.string.sanctum_shizuku_clients_empty)
                            } else {
                                stringResource(R.string.daemon_clients_empty_filtered)
                            },
                            fontFamily = DotGothic16FontFamily,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(18.dp)
                        )
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredRows, key = { it.packageName }) { item ->
                        DaemonClientAppCard(
                            row = item,
                            onToggleAllowed = { allowed ->
                                rows = rows?.map { current ->
                                    if (current.packageName == item.packageName) {
                                        current.copy(isAllowed = allowed)
                                    } else {
                                        current
                                    }
                                }
                                SanctumTowerManager.setThirdPartyClientAllowed(
                                    context = context,
                                    packageName = item.packageName,
                                    uid = item.uid,
                                    allowed = allowed
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DaemonFilterButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = SanctumTheme.colors
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) colors.accent.copy(alpha = 0.16f) else colors.glassPanel,
        border = BorderStroke(1.dp, if (selected) colors.accent else colors.glassBorder)
    ) {
        Text(
            text = label,
            fontFamily = PixelifySansFontFamily,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            fontSize = 12.sp,
            color = if (selected) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
        )
    }
}

@Composable
private fun DaemonClientAppCard(
    row: DaemonClientAppRow,
    onToggleAllowed: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val colors = SanctumTheme.colors
    val iconSizePx = with(LocalDensity.current) { 40.dp.roundToPx() }
    val appBitmap by produceState<Bitmap?>(initialValue = null, row.packageName, row.appInfo) {
        val info = row.appInfo ?: return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                AppIconCache.getOrLoadBitmap(context, info, HPackages.myUserId, iconSizePx)
            }.getOrNull()
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.glassPanel,
        border = BorderStroke(
            1.dp,
            if (row.isAllowed) colors.glassBorderStrong else colors.glassBorder
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (appBitmap != null) {
                Image(
                    bitmap = appBitmap!!.asImageBitmap(),
                    contentDescription = row.label,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            } else {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = colors.chipBg,
                    border = BorderStroke(1.dp, colors.glassBorder)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Security,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                val metaText = if (row.uid >= 0) {
                    "${row.packageName} • UID ${row.uid}"
                } else {
                    row.packageName
                }
                Text(
                    text = metaText,
                    fontFamily = ClientsVt323FontFamily,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            Switch(
                checked = row.isAllowed,
                onCheckedChange = onToggleAllowed,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = colors.onAccent,
                    checkedTrackColor = colors.accent,
                    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    uncheckedTrackColor = colors.disabledTrack,
                    uncheckedBorderColor = colors.glassBorder
                )
            )
        }
    }
}
