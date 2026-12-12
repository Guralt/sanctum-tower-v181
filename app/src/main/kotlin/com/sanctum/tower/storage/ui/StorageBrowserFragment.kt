package com.sanctum.tower.storage.ui

import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.sanctum.tower.R
import com.sanctum.tower.storage.StorageFileActions
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import java.util.Date

class StorageBrowserFragment : MainFragment() {

    private lateinit var viewModel: StorageBrowserViewModel

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        viewModel = ViewModelProvider(this)[StorageBrowserViewModel::class.java]
        val initialPath = arguments?.getString("initialPath")

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LaunchedEffect(initialPath) {
                    viewModel.initializeIfNeeded(initialPath)
                }
                AppTheme {
                    StorageBrowserScreen()
                }
            }
        }
    }

    @Composable
    private fun StorageBrowserScreen() {
        val state by viewModel.uiState.collectAsState()
        val colors = SanctumTheme.colors
        val context = LocalContext.current
        val bottomDockPadding = rememberBottomDockPaddingDp()

        val modeLabel = when (state.accessMode) {
            StorageAccessMode.DIRECT_APP -> stringResource(R.string.storage_browser_mode_direct)
            StorageAccessMode.SHIZUKU_SHELL -> stringResource(R.string.storage_browser_mode_shizuku)
            StorageAccessMode.SHIZUKU_ROOT -> stringResource(R.string.storage_browser_mode_root)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .padding(start = 14.dp, top = 12.dp, end = 14.dp)
        ) {
            // MT-Manager-style Frosted Glass Header Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.glassPanel)
                    .border(1.dp, colors.glassBorder, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            ) {
                // Quick Root Chips Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RootShortcutChip(
                        label = stringResource(R.string.storage_browser_root_veritas),
                        selected = state.currentPath == state.veritasHomePath,
                        onClick = { viewModel.loadDirectory(state.veritasHomePath) }
                    )
                    RootShortcutChip(
                        label = stringResource(R.string.storage_browser_root_received),
                        selected = state.currentPath == state.neuralTransferPath,
                        onClick = { viewModel.loadDirectory(state.neuralTransferPath) }
                    )
                    RootShortcutChip(
                        label = stringResource(R.string.storage_browser_root_internal),
                        selected = state.currentPath == state.internalStoragePath,
                        onClick = { viewModel.loadDirectory(state.internalStoragePath) }
                    )
                    RootShortcutChip(
                        label = stringResource(R.string.storage_browser_root_system),
                        selected = state.currentPath == "/",
                        onClick = { viewModel.loadDirectory("/") }
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = colors.glassBorder)
                Spacer(modifier = Modifier.height(8.dp))

                // Breadcrumbs & Controls Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        PathBreadcrumbs(
                            path = state.currentPath,
                            onSelectPath = { viewModel.loadDirectory(it) }
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = modeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.accent
                        )
                    }
                    if (state.currentPath != "/") {
                        IconButton(onClick = { viewModel.navigateUp() }) {
                            Icon(
                                imageVector = Icons.Outlined.ArrowUpward,
                                contentDescription = stringResource(R.string.storage_browser_up),
                                tint = colors.accent
                            )
                        }
                    }
                    IconButton(onClick = { viewModel.refresh() }) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.storage_browser_refresh),
                            tint = colors.accent
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            state.queuedCopyEntry?.let { queued ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.glassPanel)
                        .border(1.dp, colors.accent.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentPaste,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.storage_browser_clipboard_label, queued.name),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        enabled = !state.isActionBusy,
                        onClick = { viewModel.pasteQueuedCopyHere() }
                    ) {
                        Text(
                            text = stringResource(R.string.storage_browser_paste_here),
                            color = colors.accent,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    TextButton(
                        enabled = !state.isActionBusy,
                        onClick = { viewModel.clearQueuedCopy() }
                    ) {
                        Text(
                            text = stringResource(R.string.storage_browser_clipboard_clear),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            when {
                state.isLoading || state.isActionBusy -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = colors.accent
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = stringResource(R.string.storage_browser_loading),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                state.daemonRequired -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.glassPanel)
                            .border(1.dp, colors.glassBorderStrong, RoundedCornerShape(12.dp))
                            .padding(16.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = null,
                                tint = colors.warningAmber,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.storage_browser_daemon_required_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.storage_browser_daemon_required_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { activity.openSanctumDaemonScreen() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.onAccent
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Terminal,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = stringResource(R.string.storage_browser_open_daemon))
                        }
                    }
                }

                else -> {
                    state.errorMessage?.let { errorMsg ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.dangerBg)
                                .border(1.dp, colors.danger.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ErrorOutline,
                                contentDescription = null,
                                tint = colors.danger,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = errorMsg,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.dangerText
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = PaddingValues(bottom = 16.dp + bottomDockPadding),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (state.currentPath != "/") {
                            item(key = "parent_up") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.glassPanel)
                                        .border(1.dp, colors.glassBorder, RoundedCornerShape(10.dp))
                                        .clickable { viewModel.navigateUp() }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ArrowUpward,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = "..",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.accent
                                    )
                                }
                            }
                        }

                        if (state.entries.isEmpty() && state.errorMessage == null) {
                            item(key = "empty_folder") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 28.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = stringResource(R.string.storage_browser_empty),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        } else {
                            items(
                                items = state.entries,
                                key = { it.fullPath }
                            ) { entry ->
                                StorageEntryRow(
                                    entry = entry,
                                    onClick = {
                                        viewModel.onEntryClicked(entry) { file, mime ->
                                            StorageFileActions.openFileWithSystemChooser(context, file, mime)
                                        }
                                    },
                                    onCopy = { viewModel.queueCopy(entry) },
                                    onDelete = { viewModel.requestDelete(entry) }
                                )
                            }
                        }
                    }
                }
            }
        }

        state.textPreview?.let { preview ->
            AlertDialog(
                onDismissRequest = { viewModel.dismissTextPreview() },
                containerColor = colors.glassDialog,
                title = {
                    Text(
                        text = preview.entry.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                text = {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.background)
                            .border(1.dp, colors.glassBorder, RoundedCornerShape(8.dp))
                            .padding(10.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = preview.content,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.openTextPreviewExternally(preview.entry) { file, mime ->
                                StorageFileActions.openFileWithSystemChooser(context, file, mime)
                            }
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.storage_browser_preview_open_external),
                            color = colors.accent
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissTextPreview() }) {
                        Text(text = stringResource(R.string.storage_browser_preview_close))
                    }
                }
            )
        }

        state.pendingDeleteEntry?.let { target ->
            AlertDialog(
                onDismissRequest = { viewModel.dismissDelete() },
                containerColor = colors.glassDialog,
                title = {
                    Text(text = stringResource(R.string.storage_browser_delete_confirm_title))
                },
                text = {
                    Text(
                        text = stringResource(R.string.storage_browser_delete_confirm_body, target.name),
                        style = MaterialTheme.typography.bodySmall
                    )
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.confirmDelete() }) {
                        Text(
                            text = stringResource(R.string.storage_browser_action_delete),
                            color = colors.danger,
                            fontWeight = FontWeight.Bold
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissDelete() }) {
                        Text(text = stringResource(android.R.string.cancel))
                    }
                }
            )
        }
    }

    @Composable
    private fun RootShortcutChip(
        label: String,
        selected: Boolean,
        onClick: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        val bgColor = if (selected) colors.accent.copy(alpha = 0.2f) else colors.chipBg
        val borderColor = if (selected) colors.accent else colors.glassBorder
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(bgColor)
                .border(1.dp, borderColor, RoundedCornerShape(8.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.accent else MaterialTheme.colorScheme.onSurface
            )
        }
    }

    @Composable
    private fun PathBreadcrumbs(
        path: String,
        onSelectPath: (String) -> Unit
    ) {
        val colors = SanctumTheme.colors
        val parts = path.split('/').filter { it.isNotEmpty() }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "/",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = colors.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { onSelectPath("/") }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
            var cumulative = ""
            parts.forEachIndexed { index, segment ->
                cumulative += "/$segment"
                val targetPath = cumulative
                Text(
                    text = " › ",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = segment,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (index == parts.lastIndex) FontWeight.Bold else FontWeight.Normal,
                    color = if (index == parts.lastIndex) MaterialTheme.colorScheme.onSurface else colors.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { onSelectPath(targetPath) }
                        .padding(horizontal = 3.dp, vertical = 2.dp)
                )
            }
        }
    }

    @Composable
    private fun StorageEntryRow(
        entry: StorageEntry,
        onClick: () -> Unit,
        onCopy: () -> Unit,
        onDelete: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        val context = LocalContext.current
        var menuExpanded by remember(entry.fullPath) { mutableStateOf(false) }
        val isApk = !entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)
        val icon = when {
            entry.isDirectory -> Icons.Outlined.Folder
            entry.isSymlink -> Icons.Outlined.Link
            isApk -> Icons.Outlined.Android
            StorageFileActions.isLikelyTextFile(entry.name, entry.sizeBytes) -> Icons.Outlined.Description
            else -> Icons.Outlined.InsertDriveFile
        }
        val iconTint = when {
            entry.isDirectory -> colors.accent
            isApk -> colors.success
            entry.isSymlink -> colors.warningAmber
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }

        val metaParts = buildList {
            if (entry.permissions.isNotEmpty()) add(entry.permissions)
            if (entry.ownerGroup.isNotEmpty()) add(entry.ownerGroup)
            if (!entry.isDirectory && !entry.isSymlink) {
                add(Formatter.formatShortFileSize(context, entry.sizeBytes))
            }
            if (entry.modifiedMs > 0L) {
                add(DateFormat.format("yyyy-MM-dd HH:mm", Date(entry.modifiedMs)).toString())
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.glassPanel)
                .border(1.dp, colors.glassBorder, RoundedCornerShape(10.dp))
                .clickable(onClick = onClick)
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (entry.linkTarget != null) "${entry.name} -> ${entry.linkTarget}" else entry.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (entry.isDirectory) FontWeight.SemiBold else FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (metaParts.isNotEmpty()) {
                    Text(
                        text = metaParts.joinToString(" • "),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = stringResource(R.string.storage_browser_action_more),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    modifier = Modifier.background(colors.glassDialog)
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.storage_browser_action_open)) },
                        onClick = {
                            menuExpanded = false
                            onClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.storage_browser_action_copy)) },
                        onClick = {
                            menuExpanded = false
                            onCopy()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.storage_browser_action_delete),
                                color = colors.danger
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}
