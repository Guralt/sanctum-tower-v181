package com.sanctum.tower.transfer.ui

import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.bundleOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.findNavController
import com.sanctum.tower.R
import com.sanctum.tower.storage.StorageFileActions
import com.sanctum.tower.transfer.model.ActiveTransferSummary
import com.sanctum.tower.transfer.model.DiscoveredDevice
import com.sanctum.tower.transfer.model.FileTransferProgress
import com.sanctum.tower.transfer.model.FileTransferStatus
import com.sanctum.tower.transfer.model.ReceivedTransferFile
import com.sanctum.tower.transfer.model.TransferDirection
import com.sanctum.tower.transfer.model.TransferProtocol
import com.sanctum.tower.ui.main.MainFragment
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import java.io.File

class NeuralTransferFragment : MainFragment() {

    private lateinit var viewModel: NeuralTransferViewModel
    private var isFilePickerActive = false

    private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        isFilePickerActive = false
        if (uris.isNotEmpty()) {
            viewModel.onFilesPicked(uris)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        viewModel = ViewModelProvider(this)[NeuralTransferViewModel::class.java]

        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AppTheme {
                    NeuralTransferScreen()
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isFilePickerActive && !requireActivity().isChangingConfigurations) {
            viewModel.shutdownOnLeave(getString(R.string.neural_transfer_error_left_screen))
        }
    }

    override fun onDestroyView() {
        if (!requireActivity().isChangingConfigurations) {
            viewModel.shutdownOnLeave(getString(R.string.neural_transfer_error_left_screen))
        }
        super.onDestroyView()
    }

    private fun openReceivedFolder(dirPath: String) {
        if (!isAdded) return
        val target = File(dirPath).apply {
            if (!exists()) mkdirs()
        }.absolutePath
        runCatching {
            findNavController().navigate(
                R.id.nav_storage_browser,
                bundleOf("initialPath" to target)
            )
        }
    }

    @Composable
    private fun NeuralTransferScreen() {
        val state by viewModel.uiState.collectAsState()
        val colors = SanctumTheme.colors
        val context = LocalContext.current
        val bottomDockPadding = rememberBottomDockPaddingDp()
        var showAliasDialog by remember { mutableStateOf(false) }

        DisposableEffect(viewLifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    viewModel.refreshReceivedFiles()
                }
            }
            viewLifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                viewLifecycleOwner.lifecycle.removeObserver(observer)
            }
        }

        val selectedDevice = remember(state.discoveredDevices, state.selectedDeviceFingerprint) {
            state.discoveredDevices.firstOrNull { it.fingerprint == state.selectedDeviceFingerprint }
        }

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
            state.bannerError?.let { errorText ->
                item(key = "error_banner") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.dangerBg)
                            .border(1.dp, colors.danger.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = colors.danger,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = errorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.dangerText,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { viewModel.dismissError() },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.neural_transfer_dismiss),
                                tint = colors.danger,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // 1. Header Card
            item(key = "header") {
                TransferGlassCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.WifiTethering,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.neural_transfer_alias_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = state.alias,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { showAliasDialog = true }) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = stringResource(R.string.neural_transfer_alias_edit),
                                    tint = colors.accent
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(
                                R.string.neural_transfer_fingerprint_label,
                                state.shortFingerprint
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.neural_transfer_instant_accept_hint),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = colors.success
                        )

                        if (state.isVpnActive) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.chipBg)
                                    .border(1.dp, colors.warningAmber.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Shield,
                                    contentDescription = null,
                                    tint = colors.warningAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.neural_transfer_vpn_active_hint),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = colors.glassBorder)
                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.setVisible(!state.isVisible) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.neural_transfer_visible_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (state.isVisible) {
                                        stringResource(
                                            R.string.neural_transfer_visible_on_subtitle,
                                            state.listeningPort
                                        )
                                    } else {
                                        stringResource(R.string.neural_transfer_visible_off_subtitle)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Switch(
                                checked = state.isVisible,
                                onCheckedChange = { viewModel.setVisible(it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = colors.onAccent,
                                    checkedTrackColor = colors.accent
                                )
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.neural_transfer_keep_open_hint),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent
                        )
                    }
                }
            }

            // 2. Nearby Devices Card
            item(key = "nearby_devices") {
                TransferGlassCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.neural_transfer_nearby_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent,
                                modifier = Modifier.weight(1f)
                            )
                            if (state.isVisible) {
                                TextButton(onClick = { viewModel.refreshDiscovery() }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = colors.accent
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(R.string.neural_transfer_refresh),
                                        color = colors.accent
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        if (!state.isVisible) {
                            Text(
                                text = stringResource(R.string.neural_transfer_nearby_off),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (state.discoveredDevices.isEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(vertical = 8.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = colors.accent
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = stringResource(R.string.neural_transfer_nearby_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                state.discoveredDevices.forEach { device ->
                                    val isSelected = device.fingerprint == state.selectedDeviceFingerprint
                                    DeviceRow(
                                        device = device,
                                        selected = isSelected,
                                        onClick = { viewModel.selectDevice(device) }
                                    )
                                }
                            }

                            if (selectedDevice != null) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    onClick = {
                                        isFilePickerActive = true
                                        pickFilesLauncher.launch(arrayOf("*/*"))
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = state.activeTransfer?.isActive != true,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.accent,
                                        contentColor = colors.onAccent
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.AttachFile,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "${stringResource(R.string.neural_transfer_send_files)} • ${selectedDevice.alias}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3. Selected Files Card
            if (state.pickedFiles.isNotEmpty() && state.activeTransfer?.isActive != true) {
                item(key = "picked_files") {
                    TransferGlassCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.neural_transfer_picked_title,
                                    state.pickedFiles.size
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            state.pickedFiles.forEach { file ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = file.fileName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = Formatter.formatShortFileSize(context, file.sizeBytes),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { viewModel.clearPickedFiles() },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(text = stringResource(R.string.neural_transfer_clear_files))
                                }
                                Button(
                                    onClick = { viewModel.startOutgoingTransfer() },
                                    enabled = selectedDevice != null,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.accent,
                                        contentColor = colors.onAccent
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Send,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(text = stringResource(R.string.neural_transfer_send_now))
                                }
                            }
                        }
                    }
                }
            }

            // 4. Active / Completed Transfer Progress Card
            state.activeTransfer?.let { transfer ->
                item(key = "transfer_progress") {
                    TransferProgressCard(
                        transfer = transfer,
                        onCancel = { viewModel.cancelActiveTransfer() },
                        onDismiss = { viewModel.dismissTransferSummary() }
                    )
                }
            }

            // 5. Received Files Card (Dedicated Veritas ~/NeuralTransfer)
            item(key = "received_files") {
                ReceivedFilesCard(
                    files = state.receivedFiles,
                    onBrowseFolder = { openReceivedFolder(state.receiveDirPath) },
                    onInstallApk = { file -> StorageFileActions.installApk(context, File(file.path)) },
                    onOpenInFolder = { openReceivedFolder(state.receiveDirPath) }
                )
            }

            // 6. Footer
            item(key = "footer") {
                Text(
                    text = stringResource(R.string.neural_transfer_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }
        }

        if (showAliasDialog) {
            AliasEditDialog(
                currentAlias = state.alias,
                onSave = { updated ->
                    viewModel.setAlias(updated)
                    showAliasDialog = false
                },
                onDismiss = { showAliasDialog = false }
            )
        }
    }

    @Composable
    private fun ReceivedFilesCard(
        files: List<ReceivedTransferFile>,
        onBrowseFolder: () -> Unit,
        onInstallApk: (ReceivedTransferFile) -> Unit,
        onOpenInFolder: (ReceivedTransferFile) -> Unit
    ) {
        val colors = SanctumTheme.colors
        val context = LocalContext.current

        TransferGlassCard {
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
                            text = if (files.isEmpty()) {
                                stringResource(R.string.neural_transfer_received_title)
                            } else {
                                "${stringResource(R.string.neural_transfer_received_title)} (${files.size})"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.accent
                        )
                        Text(
                            text = "~/NeuralTransfer",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onBrowseFolder) {
                        Icon(
                            imageVector = Icons.Outlined.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = colors.accent
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.neural_transfer_received_browse),
                            color = colors.accent
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                if (files.isEmpty()) {
                    Text(
                        text = stringResource(R.string.neural_transfer_received_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        files.forEach { file ->
                            val formattedSize = Formatter.formatShortFileSize(context, file.sizeBytes)
                            val formattedTime = DateUtils.getRelativeTimeSpanString(
                                file.lastModifiedMs,
                                System.currentTimeMillis(),
                                DateUtils.MINUTE_IN_MILLIS
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.chipBg)
                                    .border(1.dp, colors.glassBorder, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (file.isApk) Icons.Outlined.Android else Icons.Outlined.InsertDriveFile,
                                    contentDescription = null,
                                    tint = if (file.isApk) colors.success else colors.accent,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "$formattedSize • $formattedTime",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = {
                                        if (file.isApk) {
                                            onInstallApk(file)
                                        } else {
                                            onOpenInFolder(file)
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = stringResource(
                                            if (file.isApk) {
                                                R.string.neural_transfer_action_install
                                            } else {
                                                R.string.neural_transfer_action_open_folder
                                            }
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.accent
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun DeviceRow(
        device: DiscoveredDevice,
        selected: Boolean,
        onClick: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        val borderColor = if (selected) colors.accent else colors.glassBorder
        val bgColor = if (selected) colors.accent.copy(alpha = 0.14f) else colors.chipBg
        val endpoint = if (device.port == TransferProtocol.DEFAULT_PORT) {
            device.ip
        } else {
            "${device.ip}:${device.port}"
        }
        val subtitle = buildString {
            device.deviceModel?.takeIf { it.isNotBlank() }?.let {
                append(it).append(" • ")
            }
            append(endpoint)
            append(" • ")
            append(device.shortFingerprint)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(bgColor)
                .border(1.dp, borderColor, RoundedCornerShape(10.dp))
                .clickable(onClick = onClick)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.Devices,
                contentDescription = null,
                tint = if (selected) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = device.alias,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (device.isSanctum) {
                        Text(
                            text = stringResource(R.string.neural_transfer_sanctum_badge),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.accent.copy(alpha = 0.14f))
                                .border(1.dp, colors.accent.copy(alpha = 0.45f), RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selected) {
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Outlined.CheckCircleOutline,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }

    @Composable
    private fun TransferProgressCard(
        transfer: ActiveTransferSummary,
        onCancel: () -> Unit,
        onDismiss: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        val title = if (transfer.direction == TransferDirection.OUTGOING) {
            stringResource(R.string.neural_transfer_outgoing_title, transfer.peerAlias)
        } else {
            stringResource(R.string.neural_transfer_incoming_title, transfer.peerAlias)
        }

        TransferGlassCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.accent
                )

                if (transfer.isConnecting) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.neural_transfer_status_connecting, transfer.peerAlias),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = colors.accent
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    transfer.files.forEach { file ->
                        FileProgressItem(
                            file = file,
                            direction = transfer.direction
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                if (transfer.isActive) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.neural_transfer_cancel),
                            color = colors.danger
                        )
                    }
                } else {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(
                            text = stringResource(R.string.neural_transfer_dismiss),
                            color = colors.accent
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun FileProgressItem(
        file: FileTransferProgress,
        direction: TransferDirection
    ) {
        val colors = SanctumTheme.colors
        val context = LocalContext.current

        val fraction = if (file.totalBytes > 0L) {
            (file.transferredBytes.toFloat() / file.totalBytes.toFloat()).coerceIn(0f, 1f)
        } else if (file.status == FileTransferStatus.COMPLETED) {
            1f
        } else {
            0f
        }
        val percent = (fraction * 100f).toInt()

        val statusLabel = when (file.status) {
            FileTransferStatus.QUEUED -> stringResource(R.string.neural_transfer_status_queued)
            FileTransferStatus.PREPARING -> stringResource(R.string.neural_transfer_status_preparing)
            FileTransferStatus.TRANSFERRING -> stringResource(
                R.string.neural_transfer_status_transferring,
                percent,
                Formatter.formatShortFileSize(context, file.transferredBytes),
                Formatter.formatShortFileSize(context, file.totalBytes)
            )
            FileTransferStatus.COMPLETED -> if (direction == TransferDirection.OUTGOING) {
                stringResource(R.string.neural_transfer_status_completed_send)
            } else {
                stringResource(R.string.neural_transfer_status_completed_receive)
            }
            FileTransferStatus.CANCELLED -> stringResource(R.string.neural_transfer_status_cancelled)
            FileTransferStatus.FAILED -> stringResource(
                R.string.neural_transfer_status_failed,
                file.errorMessage ?: "Error"
            )
        }

        val statusColor = when (file.status) {
            FileTransferStatus.COMPLETED -> colors.success
            FileTransferStatus.FAILED -> colors.danger
            FileTransferStatus.CANCELLED -> colors.warning
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = file.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = Formatter.formatShortFileSize(context, file.totalBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            when (file.status) {
                FileTransferStatus.PREPARING -> {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = colors.accent
                    )
                }
                FileTransferStatus.TRANSFERRING -> {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                        color = colors.accent
                    )
                }
                FileTransferStatus.COMPLETED -> {
                    LinearProgressIndicator(
                        progress = { 1f },
                        modifier = Modifier.fillMaxWidth(),
                        color = colors.success
                    )
                }
                else -> Unit
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor
            )
        }
    }

    @Composable
    private fun AliasEditDialog(
        currentAlias: String,
        onSave: (String) -> Unit,
        onDismiss: () -> Unit
    ) {
        val colors = SanctumTheme.colors
        var text by remember(currentAlias) { mutableStateOf(currentAlias) }
        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = colors.glassDialog,
            title = { Text(text = stringResource(R.string.neural_transfer_alias_dialog_title)) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(text = stringResource(R.string.neural_transfer_alias_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { onSave(text) },
                    enabled = text.isNotBlank()
                ) {
                    Text(text = stringResource(R.string.neural_transfer_save), color = colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(text = stringResource(R.string.neural_transfer_action_cancel))
                }
            }
        )
    }
}

@Composable
private fun TransferGlassCard(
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
