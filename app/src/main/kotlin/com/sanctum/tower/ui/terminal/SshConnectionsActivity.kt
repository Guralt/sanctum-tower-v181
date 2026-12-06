package com.sanctum.tower.ui.terminal

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import com.sanctum.tower.terminal.ssh.SshAuthType
import com.sanctum.tower.terminal.ssh.SshConnectCancellation
import com.sanctum.tower.terminal.ssh.SshConnectResult
import com.sanctum.tower.terminal.ssh.SshConnectionManager
import com.sanctum.tower.terminal.ssh.SshHostKeyPrompt
import com.sanctum.tower.terminal.ssh.SshKeyStore
import com.sanctum.tower.terminal.ssh.SshProfile
import com.sanctum.tower.terminal.ssh.SshSessionHandoff
import com.sanctum.tower.terminal.ssh.SshTextPrompt
import com.sanctum.tower.ui.theme.AppTheme
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.vpn.ui.GlassCard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class SshConnectionsActivity : ComponentActivity() {

    private var activeCancellation: SshConnectCancellation? = null
    private var pendingHostKeyDecision: CompletableDeferred<Boolean>? = null
    private var pendingSecretInput: CompletableDeferred<String?>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        setContent {
            AppTheme(darkTheme = true) {
                SshConnectionsScreen()
            }
        }
    }

    override fun onDestroy() {
        pendingHostKeyDecision?.complete(false)
        pendingHostKeyDecision = null
        pendingSecretInput?.complete(null)
        pendingSecretInput = null
        activeCancellation?.cancel()
        activeCancellation = null
        super.onDestroy()
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun SshConnectionsScreen() {
        val context = LocalContext.current
        val colors = SanctumTheme.colors
        val scope = rememberCoroutineScope()

        var profiles by remember { mutableStateOf(HailData.getSshProfiles()) }
        var errorBanner by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // message to isHostKeyChanged

        var editingProfile by remember { mutableStateOf<SshProfile?>(null) }
        var showFormDialog by remember { mutableStateOf(false) }
        var deleteTarget by remember { mutableStateOf<SshProfile?>(null) }

        var connectingProfile by remember { mutableStateOf<SshProfile?>(null) }
        var hostKeyPrompt by remember { mutableStateOf<SshHostKeyPrompt?>(null) }
        var secretPrompt by remember { mutableStateOf<SshTextPrompt?>(null) }

        fun cancelActiveConnection() {
            pendingHostKeyDecision?.complete(false)
            pendingHostKeyDecision = null
            pendingSecretInput?.complete(null)
            pendingSecretInput = null
            hostKeyPrompt = null
            secretPrompt = null
            activeCancellation?.cancel()
            activeCancellation = null
            connectingProfile = null
        }

        fun startConnect(profile: SshProfile) {
            if (connectingProfile != null) return
            errorBanner = null
            val cancellation = SshConnectCancellation()
            activeCancellation = cancellation
            connectingProfile = profile

            scope.launch {
                val result = SshConnectionManager.connect(
                    context = context,
                    profile = profile,
                    cancellation = cancellation,
                    onVerifyHostKey = { prompt ->
                        val deferred = CompletableDeferred<Boolean>()
                        withContext(Dispatchers.Main) {
                            pendingHostKeyDecision = deferred
                            hostKeyPrompt = prompt
                        }
                        try {
                            deferred.await()
                        } finally {
                            withContext(Dispatchers.Main) {
                                if (pendingHostKeyDecision === deferred) {
                                    pendingHostKeyDecision = null
                                    hostKeyPrompt = null
                                }
                            }
                        }
                    },
                    onPromptSecret = { prompt ->
                        val deferred = CompletableDeferred<String?>()
                        withContext(Dispatchers.Main) {
                            pendingSecretInput = deferred
                            secretPrompt = prompt
                        }
                        try {
                            deferred.await()
                        } finally {
                            withContext(Dispatchers.Main) {
                                if (pendingSecretInput === deferred) {
                                    pendingSecretInput = null
                                    secretPrompt = null
                                }
                            }
                        }
                    }
                )

                if (activeCancellation === cancellation) {
                    activeCancellation = null
                }
                connectingProfile = null
                hostKeyPrompt = null
                secretPrompt = null

                when (result) {
                    is SshConnectResult.Connected -> {
                        val token = SshSessionHandoff.put(
                            label = result.profile.name,
                            transport = result.transport,
                            profileId = result.profile.id
                        )
                        setResult(
                            Activity.RESULT_OK,
                            Intent().putExtra(EXTRA_HANDOFF_TOKEN, token)
                        )
                        finish()
                    }
                    is SshConnectResult.Cancelled -> Unit
                    is SshConnectResult.Failed -> {
                        errorBanner = result.message to result.isHostKeyChanged
                    }
                }
            }
        }

        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background),
            containerColor = colors.background,
            topBar = {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.glassPanel
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { finish() }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.termux_sessions_dismiss_cd),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.ssh_connections_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.ssh_connections_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            },
            floatingActionButton = {
                FloatingActionButton(
                    onClick = {
                        editingProfile = null
                        showFormDialog = true
                    },
                    modifier = Modifier.navigationBarsPadding(),
                    containerColor = colors.accent,
                    contentColor = colors.onAccent
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.ssh_add_profile_cd)
                    )
                }
            }
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 92.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                errorBanner?.let { (message, isHostKeyChanged) ->
                    item(key = "error_banner") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.dangerBg)
                                .border(1.dp, colors.danger, RoundedCornerShape(12.dp))
                                .padding(14.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = colors.danger,
                                    modifier = Modifier
                                        .padding(top = 2.dp)
                                        .size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(
                                            if (isHostKeyChanged) R.string.ssh_host_key_changed_title
                                            else R.string.ssh_error_banner_title
                                        ),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.dangerText
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                IconButton(
                                    onClick = { errorBanner = null },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = stringResource(R.string.termux_sessions_dismiss_cd),
                                        tint = colors.dangerText,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (profiles.isEmpty()) {
                    item(key = "empty_state") {
                        GlassCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Terminal,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = stringResource(R.string.ssh_empty_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.ssh_empty_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(profiles, key = { it.id }) { profile ->
                        var menuExpanded by remember { mutableStateOf(false) }
                        GlassCard(
                            modifier = Modifier.combinedClickable(
                                onClick = { startConnect(profile) },
                                onLongClick = { menuExpanded = true }
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, top = 12.dp, end = 6.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.chipBg)
                                        .border(1.dp, colors.glassBorder, RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (profile.authType == SshAuthType.KEY) {
                                            Icons.Outlined.Key
                                        } else {
                                            Icons.Outlined.Lock
                                        },
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = profile.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = profile.displayEndpoint(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    val authLabel = if (profile.authType == SshAuthType.KEY) {
                                        stringResource(
                                            R.string.ssh_auth_badge_key,
                                            profile.keyFileName ?: "—"
                                        )
                                    } else {
                                        stringResource(R.string.ssh_auth_password)
                                    }
                                    Text(
                                        text = authLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        context.startActivity(
                                            SftpBrowserActivity.createIntent(context, profile.id)
                                        )
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Folder,
                                        contentDescription = stringResource(R.string.ssh_action_files),
                                        tint = colors.accent
                                    )
                                }
                                Box {
                                    IconButton(onClick = { menuExpanded = true }) {
                                        Icon(
                                            imageVector = Icons.Outlined.MoreVert,
                                            contentDescription = stringResource(R.string.ssh_profile_actions_cd),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = menuExpanded,
                                        onDismissRequest = { menuExpanded = false },
                                        containerColor = colors.glassDialog
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.ssh_action_files)) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.Folder,
                                                    contentDescription = null,
                                                    tint = colors.accent
                                                )
                                            },
                                            onClick = {
                                                menuExpanded = false
                                                context.startActivity(
                                                    SftpBrowserActivity.createIntent(context, profile.id)
                                                )
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.ssh_action_edit)) },
                                            leadingIcon = {
                                                Icon(Icons.Outlined.Edit, contentDescription = null)
                                            },
                                            onClick = {
                                                menuExpanded = false
                                                editingProfile = profile
                                                showFormDialog = true
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = stringResource(R.string.ssh_action_delete),
                                                    color = colors.dangerText
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Outlined.DeleteOutline,
                                                    contentDescription = null,
                                                    tint = colors.dangerText
                                                )
                                            },
                                            onClick = {
                                                menuExpanded = false
                                                deleteTarget = profile
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showFormDialog) {
            SshProfileFormDialog(
                initial = editingProfile,
                onDismiss = {
                    showFormDialog = false
                    editingProfile = null
                },
                onSave = { savedProfile, replacedKeyFileName ->
                    val updated = HailData.upsertSshProfile(savedProfile)
                    profiles = updated
                    if (replacedKeyFileName != null && replacedKeyFileName != savedProfile.keyFileName) {
                        SshKeyStore.deleteKeyIfUnreferenced(context, replacedKeyFileName, updated)
                    }
                    showFormDialog = false
                    editingProfile = null
                }
            )
        }

        deleteTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { deleteTarget = null },
                containerColor = colors.glassDialog,
                title = { Text(stringResource(R.string.ssh_delete_confirm_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.ssh_delete_confirm_message,
                            target.name,
                            target.displayEndpoint()
                        )
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val updated = HailData.deleteSshProfile(target.id)
                            SshKeyStore.deleteKeyIfUnreferenced(context, target.keyFileName, updated)
                            profiles = updated
                            deleteTarget = null
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.ssh_action_delete),
                            color = colors.dangerText
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deleteTarget = null }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }

        // Connecting progress dialog (only shown when no interactive prompt is active)
        connectingProfile?.takeIf { hostKeyPrompt == null && secretPrompt == null }?.let { activeProfile ->
            AlertDialog(
                onDismissRequest = { cancelActiveConnection() },
                properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
                containerColor = colors.glassDialog,
                title = { Text(stringResource(R.string.ssh_connecting_title)) },
                text = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.5.dp,
                            color = colors.accent
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = stringResource(
                                R.string.ssh_connecting_message,
                                activeProfile.name,
                                activeProfile.displayEndpoint()
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { cancelActiveConnection() }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }

        // Unknown host key verification dialog (StrictHostKeyChecking)
        hostKeyPrompt?.let { prompt ->
            AlertDialog(
                onDismissRequest = {
                    val deferred = pendingHostKeyDecision
                    pendingHostKeyDecision = null
                    hostKeyPrompt = null
                    deferred?.complete(false)
                },
                properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
                containerColor = colors.glassDialog,
                title = { Text(stringResource(R.string.ssh_host_key_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.ssh_host_key_message, prompt.host),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.chipBg)
                                .border(1.dp, colors.glassBorder, RoundedCornerShape(10.dp))
                                .padding(10.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "${stringResource(R.string.ssh_host_key_host_label)}: ${prompt.host}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${stringResource(R.string.ssh_host_key_type_label)}: ${prompt.keyType}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.ssh_host_key_fingerprint_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.accent
                                )
                                Text(
                                    text = prompt.fingerprintSha256,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val deferred = pendingHostKeyDecision
                            pendingHostKeyDecision = null
                            hostKeyPrompt = null
                            deferred?.complete(true)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        )
                    ) {
                        Text(stringResource(R.string.ssh_accept))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            val deferred = pendingHostKeyDecision
                            pendingHostKeyDecision = null
                            hostKeyPrompt = null
                            deferred?.complete(false)
                        }
                    ) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }

        // Runtime password / encrypted key passphrase prompt dialog
        secretPrompt?.let { prompt ->
            var secretValue by remember(prompt) { mutableStateOf("") }
            var secretVisible by remember(prompt) { mutableStateOf(!prompt.isMasked) }
            AlertDialog(
                onDismissRequest = {
                    val deferred = pendingSecretInput
                    pendingSecretInput = null
                    secretPrompt = null
                    deferred?.complete(null)
                },
                properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
                containerColor = colors.glassDialog,
                title = { Text(prompt.title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = prompt.message,
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            value = secretValue,
                            onValueChange = { secretValue = it },
                            singleLine = true,
                            visualTransformation = if (secretVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                if (prompt.isMasked) {
                                    IconButton(onClick = { secretVisible = !secretVisible }) {
                                        Icon(
                                            imageVector = if (secretVisible) {
                                                Icons.Outlined.VisibilityOff
                                            } else {
                                                Icons.Outlined.Visibility
                                            },
                                            contentDescription = null
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val deferred = pendingSecretInput
                            pendingSecretInput = null
                            secretPrompt = null
                            deferred?.complete(secretValue)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent
                        )
                    ) {
                        Text(stringResource(R.string.ssh_connect))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            val deferred = pendingSecretInput
                            pendingSecretInput = null
                            secretPrompt = null
                            deferred?.complete(null)
                        }
                    ) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            )
        }
    }

    @Composable
    private fun SshProfileFormDialog(
        initial: SshProfile?,
        onDismiss: () -> Unit,
        onSave: (profile: SshProfile, replacedKeyFileName: String?) -> Unit
    ) {
        val context = LocalContext.current
        val colors = SanctumTheme.colors
        val scope = rememberCoroutineScope()
        val existingProfiles = remember { HailData.getSshProfiles() }

        var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
        var host by remember(initial) { mutableStateOf(initial?.host.orEmpty()) }
        var portText by remember(initial) {
            mutableStateOf((initial?.port ?: SshProfile.DEFAULT_SSH_PORT).toString())
        }
        var username by remember(initial) { mutableStateOf(initial?.username.orEmpty()) }
        var authType by remember(initial) {
            mutableStateOf(initial?.authType ?: SshAuthType.PASSWORD)
        }
        var password by remember(initial) { mutableStateOf(initial?.password.orEmpty()) }
        var passwordVisible by remember(initial) { mutableStateOf(false) }
        var savePassword by remember(initial) { mutableStateOf(initial?.savePassword ?: false) }
        var importedKeyFileName by remember(initial) { mutableStateOf(initial?.keyFileName) }
        var newlyImportedKeys by remember(initial) { mutableStateOf<List<String>>(emptyList()) }
        var formError by remember(initial) { mutableStateOf<String?>(null) }

        val keyPickerLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val importResult = withContext(Dispatchers.IO) {
                    SshKeyStore.importPrivateKey(context, uri)
                }
                importResult.onSuccess { storedName ->
                    val previousTemp = importedKeyFileName
                    importedKeyFileName = storedName
                    newlyImportedKeys = newlyImportedKeys + storedName
                    formError = null
                    if (previousTemp != null &&
                        previousTemp != initial?.keyFileName &&
                        previousTemp != storedName
                    ) {
                        SshKeyStore.deleteKeyIfUnreferenced(context, previousTemp, existingProfiles)
                    }
                }.onFailure { err ->
                    formError = context.getString(
                        R.string.ssh_key_import_failed,
                        err.message ?: err.javaClass.simpleName
                    )
                }
            }
        }

        fun cleanupUnsavedImports(keptFileName: String?) {
            newlyImportedKeys
                .filter { it != keptFileName && it != initial?.keyFileName }
                .forEach { orphan ->
                    SshKeyStore.deleteKeyIfUnreferenced(context, orphan, existingProfiles)
                }
        }

        Dialog(
            onDismissRequest = {
                cleanupUnsavedImports(null)
                onDismiss()
            },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 20.dp)
                    .imePadding()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.glassDialog)
                    .border(1.dp, colors.glassBorderStrong, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (initial == null) R.string.ssh_form_add_title
                            else R.string.ssh_form_edit_title
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            name = it
                            formError = null
                        },
                        label = { Text(stringResource(R.string.ssh_field_name)) },
                        placeholder = { Text(stringResource(R.string.ssh_field_name_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = host,
                            onValueChange = {
                                host = it
                                formError = null
                            },
                            label = { Text(stringResource(R.string.ssh_field_host)) },
                            placeholder = { Text(stringResource(R.string.ssh_field_host_hint)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = portText,
                            onValueChange = { raw ->
                                if (raw.length <= 5 && raw.all { it.isDigit() }) {
                                    portText = raw
                                    formError = null
                                }
                            },
                            label = { Text(stringResource(R.string.ssh_field_port)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(96.dp)
                        )
                    }

                    OutlinedTextField(
                        value = username,
                        onValueChange = {
                            username = it
                            formError = null
                        },
                        label = { Text(stringResource(R.string.ssh_field_username)) },
                        placeholder = { Text(stringResource(R.string.ssh_field_username_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text(
                        text = stringResource(R.string.ssh_field_auth_type),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.accent
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AuthTypeChip(
                            label = stringResource(R.string.ssh_auth_password),
                            selected = authType == SshAuthType.PASSWORD,
                            onClick = {
                                authType = SshAuthType.PASSWORD
                                formError = null
                            },
                            modifier = Modifier.weight(1f)
                        )
                        AuthTypeChip(
                            label = stringResource(R.string.ssh_auth_key),
                            selected = authType == SshAuthType.KEY,
                            onClick = {
                                authType = SshAuthType.KEY
                                formError = null
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (authType == SshAuthType.PASSWORD) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.ssh_field_save_password),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.ssh_field_save_password_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Switch(
                                checked = savePassword,
                                onCheckedChange = { checked ->
                                    savePassword = checked
                                    if (!checked) password = ""
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = colors.accent
                                )
                            )
                        }

                        if (savePassword) {
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text(stringResource(R.string.ssh_field_password)) },
                                singleLine = true,
                                visualTransformation = if (passwordVisible) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                trailingIcon = {
                                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                        Icon(
                                            imageVector = if (passwordVisible) {
                                                Icons.Outlined.VisibilityOff
                                            } else {
                                                Icons.Outlined.Visibility
                                            },
                                            contentDescription = null
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.chipBg)
                                .border(1.dp, colors.glassBorder, RoundedCornerShape(10.dp))
                                .padding(12.dp)
                        ) {
                            Text(
                                text = importedKeyFileName?.let {
                                    stringResource(R.string.ssh_key_status_imported, it)
                                } ?: stringResource(R.string.ssh_key_status_none),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (importedKeyFileName != null) {
                                    colors.accent
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }

                        OutlinedButton(
                            onClick = { keyPickerLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier.fillMaxWidth(),
                            border = BorderStroke(1.dp, colors.glassBorder)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Key,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = colors.accent
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(
                                    if (importedKeyFileName == null) R.string.ssh_import_key_btn
                                    else R.string.ssh_replace_key_btn
                                ),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    formError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.dangerText
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = {
                                cleanupUnsavedImports(null)
                                onDismiss()
                            }
                        ) {
                            Text(stringResource(android.R.string.cancel))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = {
                                val trimmedName = name.trim()
                                val trimmedHost = host.trim()
                                val parsedPort = portText.toIntOrNull()
                                val trimmedUser = username.trim()

                                val errorMsg = when {
                                    trimmedName.isEmpty() ->
                                        context.getString(R.string.ssh_validation_name_required)
                                    trimmedHost.isEmpty() ->
                                        context.getString(R.string.ssh_validation_host_required)
                                    parsedPort == null || parsedPort !in 1..65535 ->
                                        context.getString(R.string.ssh_validation_port_invalid)
                                    trimmedUser.isEmpty() ->
                                        context.getString(R.string.ssh_validation_username_required)
                                    authType == SshAuthType.KEY && importedKeyFileName.isNullOrBlank() ->
                                        context.getString(R.string.ssh_validation_key_required)
                                    else -> null
                                }

                                if (errorMsg != null) {
                                    formError = errorMsg
                                    return@Button
                                }

                                val keptKey = if (authType == SshAuthType.KEY) importedKeyFileName else null
                                cleanupUnsavedImports(keptKey)
                                val profile = SshProfile(
                                    id = initial?.id ?: UUID.randomUUID().toString(),
                                    name = trimmedName,
                                    host = trimmedHost,
                                    port = parsedPort!!,
                                    username = trimmedUser,
                                    authType = authType,
                                    savePassword = authType == SshAuthType.PASSWORD && savePassword,
                                    password = if (authType == SshAuthType.PASSWORD && savePassword) {
                                        password.takeIf { it.isNotEmpty() }
                                    } else {
                                        null
                                    },
                                    keyFileName = keptKey
                                )
                                val replacedKey = initial?.keyFileName?.takeIf { it != keptKey }
                                onSave(profile, replacedKey)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.onAccent
                            )
                        ) {
                            Text(stringResource(R.string.ssh_save))
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun AuthTypeChip(
        label: String,
        selected: Boolean,
        onClick: () -> Unit,
        modifier: Modifier = Modifier
    ) {
        val colors = SanctumTheme.colors
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = RoundedCornerShape(10.dp),
            color = if (selected) colors.accent.copy(alpha = 0.22f) else colors.chipBg,
            border = BorderStroke(1.dp, if (selected) colors.accent else colors.glassBorder)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    companion object {
        const val EXTRA_HANDOFF_TOKEN = "extra_ssh_handoff_token"
    }
}
