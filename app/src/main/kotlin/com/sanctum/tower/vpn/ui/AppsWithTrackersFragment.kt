package com.sanctum.tower.vpn.ui

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sanctum.tower.R
import com.sanctum.tower.shield.AppTrackerInventoryItem
import com.sanctum.tower.shield.BlocklistManager
import com.sanctum.tower.shield.InAppTrackerEntry
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class FilteredTrackerApp(
    val item: AppTrackerInventoryItem,
    val matchedTrackers: List<InAppTrackerEntry>
)

class AppsWithTrackersFragment : MainFragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    AppsWithTrackersScreen()
                }
            }
        }
    }

    @Composable
    private fun AppsWithTrackersScreen() {
        val context = LocalContext.current
        val blocklistManager = remember { BlocklistManager.get(context) }
        val inAppInventory by blocklistManager.inAppInventory.collectAsState()
        val inAppSummary by blocklistManager.inAppSummary.collectAsState()

        var query by remember { mutableStateOf("") }
        var expandedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }

        // Reuse cached inventory from disk only; never trigger a full rescan on open.
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                blocklistManager.ensureLoaded()
            }
        }

        val filteredItems = remember(inAppInventory, query) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                inAppInventory.map { FilteredTrackerApp(item = it, matchedTrackers = emptyList()) }
            } else {
                inAppInventory.mapNotNull { appItem ->
                    val appMatches = appItem.appName.contains(trimmed, ignoreCase = true) ||
                        appItem.packageName.contains(trimmed, ignoreCase = true)
                    val trackerMatches = appItem.trackers.filter {
                        it.name.contains(trimmed, ignoreCase = true)
                    }
                    if (appMatches || trackerMatches.isNotEmpty()) {
                        FilteredTrackerApp(item = appItem, matchedTrackers = trackerMatches)
                    } else {
                        null
                    }
                }
            }
        }

        val colors = SanctumTheme.colors
        val bottomDockPadding = rememberBottomDockPaddingDp()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.shield_inapp_search_hint)) },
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
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            )

            if (inAppSummary.isScanning && inAppInventory.isNotEmpty()) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    color = colors.accent,
                    trackColor = colors.chipBg
                )
                Spacer(modifier = Modifier.height(6.dp))
            }

            when {
                inAppSummary.isScanning && inAppInventory.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = colors.accent)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.shield_diag_inapp_scanning),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                inAppSummary.lastScannedMs == 0L && inAppInventory.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        GlassCard {
                            Text(
                                text = stringResource(R.string.shield_inapp_apps_not_scanned),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                }

                inAppInventory.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        GlassCard {
                            Text(
                                text = stringResource(R.string.shield_inapp_apps_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                }

                filteredItems.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        GlassCard {
                            Text(
                                text = stringResource(R.string.shield_inapp_search_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            top = 4.dp,
                            end = 16.dp,
                            bottom = 16.dp + bottomDockPadding
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(
                            items = filteredItems,
                            key = { it.item.packageName }
                        ) { entry ->
                            val isExpanded = entry.item.packageName in expandedPackages
                            TrackerAppCard(
                                entry = entry,
                                isExpanded = isExpanded,
                                hasActiveSearch = query.isNotBlank(),
                                onToggleExpand = {
                                    val next = HashSet(expandedPackages)
                                    if (!next.add(entry.item.packageName)) {
                                        next.remove(entry.item.packageName)
                                    }
                                    expandedPackages = next
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun TrackerAppCard(
        entry: FilteredTrackerApp,
        isExpanded: Boolean,
        hasActiveSearch: Boolean,
        onToggleExpand: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        val appItem = entry.item
        val trackersToShow = when {
            isExpanded -> appItem.trackers
            hasActiveSearch && entry.matchedTrackers.isNotEmpty() -> entry.matchedTrackers
            else -> emptyList()
        }

        GlassCard(
            modifier = Modifier.clickable(onClick = onToggleExpand)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TrackerAppIcon(packageName = appItem.packageName, size = 36.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = appItem.appName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val coveredLabel = if (appItem.coveredDomainsCount == 1) {
                            stringResource(R.string.shield_inapp_domains_covered_one)
                        } else {
                            stringResource(R.string.shield_inapp_domains_covered, appItem.coveredDomainsCount)
                        }
                        Text(
                            text = coveredLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (appItem.coveredDomainsCount > 0) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    val trackerBadgeText = if (appItem.trackers.size == 1) {
                        stringResource(R.string.shield_inapp_tracker_count_one)
                    } else {
                        stringResource(R.string.shield_inapp_tracker_count, appItem.trackers.size)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.accent.copy(alpha = 0.16f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = trackerBadgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.accent
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }

                if (trackersToShow.isNotEmpty()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        color = colors.glassBorder
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        trackersToShow.forEach { tracker ->
                            val isMatchedTracker = hasActiveSearch &&
                                entry.matchedTrackers.any { it.id == tracker.id && it.name == tracker.name }
                            val domainLabel = when (tracker.coveredDomainsCount) {
                                0 -> stringResource(R.string.shield_inapp_tracker_domains_zero)
                                1 -> stringResource(R.string.shield_inapp_tracker_domains_one)
                                else -> stringResource(R.string.shield_inapp_tracker_domains, tracker.coveredDomainsCount)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "• ${tracker.name}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (isMatchedTracker) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isMatchedTracker) colors.accent else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = domainLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (tracker.coveredDomainsCount > 0) {
                                        colors.subtleHighlightText
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun TrackerAppIcon(
        packageName: String,
        size: Dp
    ) {
        val context = LocalContext.current
        val sizePx = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(1)
        val iconBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = packageName) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val pm = context.packageManager
                    val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getApplicationInfo(packageName, 0)
                    }
                    AppIconCache.getOrLoadBitmap(context, appInfo, HPackages.myUserId, sizePx).asImageBitmap()
                }.getOrNull()
            }
        }

        val bitmap = iconBitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = Modifier
                    .size(size)
                    .clip(RoundedCornerShape(8.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .size(size)
                    .clip(RoundedCornerShape(8.dp))
                    .background(SanctumTheme.colors.chipBg),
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
