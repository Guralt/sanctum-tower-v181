package com.sanctum.tower.vpn.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sanctum.tower.R
import com.sanctum.tower.ui.theme.SanctumTheme
import com.sanctum.tower.vpn.model.ByeDpiPreset
import com.sanctum.tower.vpn.model.InjectionMode
import com.sanctum.tower.vpn.model.MirageAccessProtocol
import com.sanctum.tower.vpn.model.MirageComponentStatus
import com.sanctum.tower.vpn.model.MirageDiagnosticsState
import com.sanctum.tower.vpn.model.MirageSettings
import com.sanctum.tower.vpn.model.TunnelCoreConfig

private val MirageVt323FontFamily = FontFamily(Font(R.font.vt323_regular, FontWeight.Normal))

@Composable
fun AccessProtocolSelectorCard(
    selectedProtocol: MirageAccessProtocol,
    onSelectProtocol: (MirageAccessProtocol) -> Unit
) {
    val colors = SanctumTheme.colors
    GlassCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.mirage_access_protocol_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.accent
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ProtocolTileButton(
                    label = stringResource(R.string.mirage_proto_byedpi),
                    selected = selectedProtocol == MirageAccessProtocol.BYEDPI,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectProtocol(MirageAccessProtocol.BYEDPI) }
                )
                ProtocolTileButton(
                    label = stringResource(R.string.mirage_proto_tunnel_core),
                    selected = selectedProtocol == MirageAccessProtocol.TUNNEL_CORE,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectProtocol(MirageAccessProtocol.TUNNEL_CORE) }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ProtocolTileButton(
                    label = stringResource(R.string.mirage_proto_wireguard),
                    selected = selectedProtocol == MirageAccessProtocol.WIREGUARD,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectProtocol(MirageAccessProtocol.WIREGUARD) }
                )
                ProtocolTileButton(
                    label = stringResource(R.string.mirage_proto_slowdns),
                    selected = selectedProtocol == MirageAccessProtocol.SLOWDNS,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectProtocol(MirageAccessProtocol.SLOWDNS) }
                )
            }
        }
    }
}

@Composable
private fun ProtocolTileButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    muted: Boolean = false,
    onClick: () -> Unit
) {
    val colors = SanctumTheme.colors
    val shape = RoundedCornerShape(8.dp)
    val bgColor = if (selected) {
        colors.accent.copy(alpha = 0.22f)
    } else {
        colors.glassPanelElevated.copy(alpha = 0.65f)
    }
    val borderColor = when {
        selected -> colors.accent
        muted -> colors.glassBorder.copy(alpha = 0.45f)
        else -> colors.glassBorder
    }
    val textColor = when {
        selected -> colors.accent
        muted -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(bgColor)
            .border(BorderStroke(1.dp, borderColor), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun CollapsibleCoreParametersCard(
    settings: MirageSettings,
    onSaveSettings: (MirageSettings) -> Unit
) {
    val colors = SanctumTheme.colors
    var expanded by remember(settings.accessProtocol) {
        mutableStateOf(settings.accessProtocol != MirageAccessProtocol.WIREGUARD)
    }
    var revealSecrets by remember { mutableStateOf(false) }

    // ByeDPI working state
    var byeDpiPreset by remember(settings.byeDpiConfig) { mutableStateOf(settings.byeDpiConfig.preset) }
    var byeDpiCustomArgs by remember(settings.byeDpiConfig) { mutableStateOf(settings.byeDpiConfig.customArgs) }

    // Tunnel Core working state
    var injectionMode by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.injectionMode) }
    var sshHost by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.sshHost) }
    var sshPort by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.sshPort.toString()) }
    var sshUsername by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.sshUsername) }
    var sshPassword by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.sshPassword) }
    var sshPrivateKeyPem by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.sshPrivateKeyPem) }
    var sshKeyPassphrase by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.sshKeyPassphrase) }
    var proxyTcp by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.proxyTcpHostPort) }
    var bugHost by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.bugHost) }
    var useTlsWrap by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.useTlsWrap) }
    var payload by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.payload) }
    var udpgwPrimary by remember(settings.tunnelCoreConfig) {
        mutableStateOf(settings.tunnelCoreConfig.udpgwPrimaryPort.toString())
    }
    var udpgwFallback by remember(settings.tunnelCoreConfig) {
        mutableStateOf(settings.tunnelCoreConfig.udpgwFallbackPort.toString())
    }

    // SlowDNS v1.89 staged working state
    var dnsttDomain by remember(settings.slowDnsPreviewConfig) { mutableStateOf(settings.slowDnsPreviewConfig.nameserverDomain) }
    var dnsttResolver by remember(settings.slowDnsPreviewConfig) { mutableStateOf(settings.slowDnsPreviewConfig.resolverIp) }
    var dnsttPubKey by remember(settings.slowDnsPreviewConfig) { mutableStateOf(settings.slowDnsPreviewConfig.publicKeyHex) }

    LaunchedEffect(settings) {
        byeDpiPreset = settings.byeDpiConfig.preset
        byeDpiCustomArgs = settings.byeDpiConfig.customArgs
        injectionMode = settings.tunnelCoreConfig.injectionMode
        sshHost = settings.tunnelCoreConfig.sshHost
        sshPort = settings.tunnelCoreConfig.sshPort.toString()
        sshUsername = settings.tunnelCoreConfig.sshUsername
        sshPassword = settings.tunnelCoreConfig.sshPassword
        sshPrivateKeyPem = settings.tunnelCoreConfig.sshPrivateKeyPem
        sshKeyPassphrase = settings.tunnelCoreConfig.sshKeyPassphrase
        proxyTcp = settings.tunnelCoreConfig.proxyTcpHostPort
        bugHost = settings.tunnelCoreConfig.bugHost
        useTlsWrap = settings.tunnelCoreConfig.useTlsWrap
        payload = settings.tunnelCoreConfig.payload
        udpgwPrimary = settings.tunnelCoreConfig.udpgwPrimaryPort.toString()
        udpgwFallback = settings.tunnelCoreConfig.udpgwFallbackPort.toString()
        dnsttDomain = settings.slowDnsPreviewConfig.nameserverDomain
        dnsttResolver = settings.slowDnsPreviewConfig.resolverIp
        dnsttPubKey = settings.slowDnsPreviewConfig.publicKeyHex
    }

    val secretTransform = if (revealSecrets) VisualTransformation.None else PasswordVisualTransformation()

    GlassCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.mirage_core_params_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.accent
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (expanded && (settings.accessProtocol == MirageAccessProtocol.TUNNEL_CORE ||
                            settings.accessProtocol == MirageAccessProtocol.SLOWDNS)
                    ) {
                        IconButton(
                            onClick = { revealSecrets = !revealSecrets },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = if (revealSecrets) {
                                    Icons.Outlined.VisibilityOff
                                } else {
                                    Icons.Outlined.Visibility
                                },
                                contentDescription = stringResource(
                                    if (revealSecrets) R.string.mirage_hide_secrets else R.string.mirage_reveal_secrets
                                ),
                                tint = colors.accent
                            )
                        }
                    }
                    IconButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = stringResource(
                                if (expanded) R.string.mirage_collapse_params else R.string.mirage_expand_params
                            ),
                            tint = colors.accent
                        )
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (settings.accessProtocol) {
                        MirageAccessProtocol.WIREGUARD -> {
                            Text(
                                text = stringResource(R.string.mirage_wireguard_mode_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        MirageAccessProtocol.BYEDPI -> {
                            Text(
                                text = stringResource(R.string.mirage_byedpi_preset),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    ProtocolTileButton(
                                        label = stringResource(R.string.mirage_preset_standard),
                                        selected = byeDpiPreset == ByeDpiPreset.STANDARD_DESYNC,
                                        modifier = Modifier.weight(1f),
                                        onClick = { byeDpiPreset = ByeDpiPreset.STANDARD_DESYNC }
                                    )
                                    ProtocolTileButton(
                                        label = stringResource(R.string.mirage_preset_disorder_fake),
                                        selected = byeDpiPreset == ByeDpiPreset.DISORDER_FAKE,
                                        modifier = Modifier.weight(1f),
                                        onClick = { byeDpiPreset = ByeDpiPreset.DISORDER_FAKE }
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    ProtocolTileButton(
                                        label = stringResource(R.string.mirage_preset_split_tls),
                                        selected = byeDpiPreset == ByeDpiPreset.SPLIT_TLS,
                                        modifier = Modifier.weight(1f),
                                        onClick = { byeDpiPreset = ByeDpiPreset.SPLIT_TLS }
                                    )
                                    ProtocolTileButton(
                                        label = stringResource(R.string.mirage_preset_custom),
                                        selected = byeDpiPreset == ByeDpiPreset.CUSTOM,
                                        modifier = Modifier.weight(1f),
                                        onClick = { byeDpiPreset = ByeDpiPreset.CUSTOM }
                                    )
                                }
                            }

                            if (byeDpiPreset == ByeDpiPreset.CUSTOM) {
                                OutlinedTextField(
                                    value = byeDpiCustomArgs,
                                    onValueChange = { byeDpiCustomArgs = it },
                                    label = { Text(stringResource(R.string.mirage_byedpi_custom_args)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = false,
                                    maxLines = 3
                                )
                            }

                            SaveParametersButton {
                                onSaveSettings(
                                    settings.copy(
                                        byeDpiConfig = settings.byeDpiConfig.copy(
                                            preset = byeDpiPreset,
                                            customArgs = byeDpiCustomArgs.trim()
                                        )
                                    )
                                )
                            }
                        }

                        MirageAccessProtocol.TUNNEL_CORE -> {
                            Text(
                                text = stringResource(R.string.mirage_injection_mode),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ProtocolTileButton(
                                    label = stringResource(R.string.mirage_inj_direct),
                                    selected = injectionMode == InjectionMode.DIRECT,
                                    modifier = Modifier.weight(1f),
                                    onClick = { injectionMode = InjectionMode.DIRECT }
                                )
                                ProtocolTileButton(
                                    label = stringResource(R.string.mirage_inj_http_upgrade),
                                    selected = injectionMode == InjectionMode.HTTP_UPGRADE,
                                    modifier = Modifier.weight(1f),
                                    onClick = { injectionMode = InjectionMode.HTTP_UPGRADE }
                                )
                                ProtocolTileButton(
                                    label = stringResource(R.string.mirage_inj_websocket),
                                    selected = injectionMode == InjectionMode.WEBSOCKET,
                                    modifier = Modifier.weight(1f),
                                    onClick = { injectionMode = InjectionMode.WEBSOCKET }
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = sshHost,
                                    onValueChange = { sshHost = it },
                                    label = { Text(stringResource(R.string.mirage_ssh_host)) },
                                    modifier = Modifier.weight(2f),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = sshPort,
                                    onValueChange = { sshPort = it.filter { ch -> ch.isDigit() } },
                                    label = { Text(stringResource(R.string.mirage_ssh_port)) },
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true
                                )
                            }

                            OutlinedTextField(
                                value = sshUsername,
                                onValueChange = { sshUsername = it },
                                label = { Text(stringResource(R.string.mirage_ssh_username)) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )

                            OutlinedTextField(
                                value = sshPassword,
                                onValueChange = { sshPassword = it },
                                label = { Text(stringResource(R.string.mirage_ssh_password)) },
                                modifier = Modifier.fillMaxWidth(),
                                visualTransformation = secretTransform,
                                singleLine = true
                            )

                            OutlinedTextField(
                                value = proxyTcp,
                                onValueChange = { proxyTcp = it },
                                label = { Text(stringResource(R.string.mirage_proxy_tcp)) },
                                modifier = Modifier.fillMaxWidth(),
                                visualTransformation = secretTransform,
                                singleLine = true
                            )

                            OutlinedTextField(
                                value = bugHost,
                                onValueChange = { bugHost = it },
                                label = { Text(stringResource(R.string.mirage_bug_host)) },
                                modifier = Modifier.fillMaxWidth(),
                                visualTransformation = secretTransform,
                                singleLine = true
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.mirage_tls_wrap),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Switch(
                                    checked = useTlsWrap,
                                    onCheckedChange = { useTlsWrap = it }
                                )
                            }

                            if (injectionMode != InjectionMode.DIRECT || proxyTcp.isNotBlank()) {
                                OutlinedTextField(
                                    value = payload,
                                    onValueChange = { payload = it },
                                    label = { Text(stringResource(R.string.mirage_payload)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    visualTransformation = secretTransform,
                                    singleLine = false,
                                    maxLines = 4
                                )
                            }

                            OutlinedTextField(
                                value = sshPrivateKeyPem,
                                onValueChange = { sshPrivateKeyPem = it },
                                label = { Text(stringResource(R.string.mirage_ssh_private_key)) },
                                modifier = Modifier.fillMaxWidth(),
                                visualTransformation = secretTransform,
                                singleLine = false,
                                maxLines = 3
                            )

                            if (sshPrivateKeyPem.isNotBlank()) {
                                OutlinedTextField(
                                    value = sshKeyPassphrase,
                                    onValueChange = { sshKeyPassphrase = it },
                                    label = { Text(stringResource(R.string.mirage_ssh_key_passphrase)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    visualTransformation = secretTransform,
                                    singleLine = true
                                )
                            }

                            Text(
                                text = stringResource(R.string.mirage_udpgw_ports),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = udpgwPrimary,
                                    onValueChange = { udpgwPrimary = it.filter { ch -> ch.isDigit() } },
                                    label = { Text(stringResource(R.string.mirage_udpgw_primary)) },
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = udpgwFallback,
                                    onValueChange = { udpgwFallback = it.filter { ch -> ch.isDigit() } },
                                    label = { Text(stringResource(R.string.mirage_udpgw_fallback)) },
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true
                                )
                            }

                            SaveParametersButton {
                                val parsedSshPort = sshPort.toIntOrNull()?.coerceIn(1, 65535)
                                    ?: TunnelCoreConfig.DEFAULT_SSH_PORT
                                val parsedPrimary = udpgwPrimary.toIntOrNull()?.coerceIn(1, 65535)
                                    ?: TunnelCoreConfig.DEFAULT_UDPGW_PRIMARY_PORT
                                val parsedFallback = udpgwFallback.toIntOrNull()?.coerceIn(1, 65535)
                                    ?: TunnelCoreConfig.DEFAULT_UDPGW_FALLBACK_PORT
                                onSaveSettings(
                                    settings.copy(
                                        tunnelCoreConfig = TunnelCoreConfig(
                                            injectionMode = injectionMode,
                                            sshHost = sshHost.trim(),
                                            sshPort = parsedSshPort,
                                            sshUsername = sshUsername.trim(),
                                            sshPassword = sshPassword,
                                            sshPrivateKeyPem = sshPrivateKeyPem.trim(),
                                            sshKeyPassphrase = sshKeyPassphrase,
                                            proxyTcpHostPort = proxyTcp.trim(),
                                            bugHost = bugHost.trim(),
                                            useTlsWrap = useTlsWrap,
                                            payload = payload,
                                            udpgwPrimaryPort = parsedPrimary,
                                            udpgwFallbackPort = parsedFallback
                                        )
                                    )
                                )
                            }
                        }

                        MirageAccessProtocol.SLOWDNS -> {
                            Text(
                                text = stringResource(R.string.mirage_slowdns_mode_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.accent
                            )
                            OutlinedTextField(
                                value = dnsttDomain,
                                onValueChange = { dnsttDomain = it },
                                label = { Text(stringResource(R.string.mirage_dnstt_domain)) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = dnsttResolver,
                                onValueChange = { dnsttResolver = it },
                                label = { Text(stringResource(R.string.mirage_dnstt_resolver)) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = dnsttPubKey,
                                onValueChange = { dnsttPubKey = it },
                                label = { Text(stringResource(R.string.mirage_dnstt_pubkey)) },
                                modifier = Modifier.fillMaxWidth(),
                                visualTransformation = secretTransform,
                                singleLine = true
                            )

                            HorizontalDivider(color = colors.glassBorder)
                            Text(
                                text = stringResource(R.string.mirage_slowdns_ssh_section),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accent
                            )

                            OutlinedTextField(
                                value = sshUsername,
                                onValueChange = { sshUsername = it },
                                label = { Text(stringResource(R.string.mirage_ssh_username)) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = sshPassword,
                                onValueChange = { sshPassword = it },
                                label = { Text(stringResource(R.string.mirage_ssh_password)) },
                                modifier = Modifier.fillMaxWidth(),
                                visualTransformation = secretTransform,
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = sshPrivateKeyPem,
                                onValueChange = { sshPrivateKeyPem = it },
                                label = { Text(stringResource(R.string.mirage_ssh_private_key)) },
                                modifier = Modifier.fillMaxWidth(),
                                visualTransformation = secretTransform,
                                singleLine = false,
                                maxLines = 3
                            )
                            if (sshPrivateKeyPem.isNotBlank()) {
                                OutlinedTextField(
                                    value = sshKeyPassphrase,
                                    onValueChange = { sshKeyPassphrase = it },
                                    label = { Text(stringResource(R.string.mirage_ssh_key_passphrase)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    visualTransformation = secretTransform,
                                    singleLine = true
                                )
                            }

                            Text(
                                text = stringResource(R.string.mirage_udpgw_ports),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = udpgwPrimary,
                                    onValueChange = { udpgwPrimary = it.filter { ch -> ch.isDigit() } },
                                    label = { Text(stringResource(R.string.mirage_udpgw_primary)) },
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = udpgwFallback,
                                    onValueChange = { udpgwFallback = it.filter { ch -> ch.isDigit() } },
                                    label = { Text(stringResource(R.string.mirage_udpgw_fallback)) },
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true
                                )
                            }

                            SaveParametersButton {
                                val parsedPrimary = udpgwPrimary.toIntOrNull()?.coerceIn(1, 65535)
                                    ?: TunnelCoreConfig.DEFAULT_UDPGW_PRIMARY_PORT
                                val parsedFallback = udpgwFallback.toIntOrNull()?.coerceIn(1, 65535)
                                    ?: TunnelCoreConfig.DEFAULT_UDPGW_FALLBACK_PORT
                                onSaveSettings(
                                    settings.copy(
                                        tunnelCoreConfig = settings.tunnelCoreConfig.copy(
                                            sshUsername = sshUsername.trim(),
                                            sshPassword = sshPassword,
                                            sshPrivateKeyPem = sshPrivateKeyPem.trim(),
                                            sshKeyPassphrase = sshKeyPassphrase,
                                            udpgwPrimaryPort = parsedPrimary,
                                            udpgwFallbackPort = parsedFallback
                                        ),
                                        slowDnsPreviewConfig = settings.slowDnsPreviewConfig.copy(
                                            nameserverDomain = dnsttDomain.trim(),
                                            resolverIp = dnsttResolver.trim().ifBlank { "1.1.1.1" },
                                            publicKeyHex = dnsttPubKey.trim()
                                        )
                                    )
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
private fun SaveParametersButton(onClick: () -> Unit) {
    val colors = SanctumTheme.colors
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.accent,
            contentColor = colors.onAccent
        )
    ) {
        Text(
            text = stringResource(R.string.mirage_save_params),
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun MirageDiagnosticsCard(diagnostics: MirageDiagnosticsState) {
    val colors = SanctumTheme.colors
    GlassCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.mirage_diagnostics_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.accent
                )
                Text(
                    text = diagnostics.transportLabel,
                    fontFamily = MirageVt323FontFamily,
                    fontSize = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider(color = colors.glassBorder)

            DiagnosticsTelemetryRow(
                label = stringResource(R.string.mirage_diag_socks5),
                value = componentStatusText(diagnostics.socks5Status),
                valueColor = componentStatusColor(diagnostics.socks5Status)
            )
            DiagnosticsTelemetryRow(
                label = stringResource(R.string.mirage_diag_mapdns),
                value = componentStatusText(diagnostics.mapDnsStatus),
                valueColor = componentStatusColor(diagnostics.mapDnsStatus)
            )

            val udpgwText: String
            val udpgwColor: Color
            when {
                diagnostics.accessProtocol != MirageAccessProtocol.TUNNEL_CORE &&
                    diagnostics.accessProtocol != MirageAccessProtocol.SLOWDNS -> {
                    udpgwText = stringResource(R.string.mirage_udpgw_na)
                    udpgwColor = colors.neutralDot
                }
                diagnostics.activeUdpgwPort == TunnelCoreConfig.DEFAULT_UDPGW_PRIMARY_PORT -> {
                    udpgwText = diagnostics.activeUdpgwPort.toString()
                    udpgwColor = colors.accent
                }
                diagnostics.activeUdpgwPort != null -> {
                    udpgwText = stringResource(R.string.mirage_udpgw_fallback_suffix, diagnostics.activeUdpgwPort)
                    udpgwColor = colors.warningAmber
                }
                diagnostics.udpgwTcpOnlyFallback -> {
                    udpgwText = stringResource(R.string.mirage_udpgw_none)
                    udpgwColor = colors.danger
                }
                else -> {
                    udpgwText = stringResource(R.string.mirage_udpgw_na)
                    udpgwColor = colors.neutralDot
                }
            }
            DiagnosticsTelemetryRow(
                label = stringResource(R.string.mirage_diag_udpgw),
                value = udpgwText,
                valueColor = udpgwColor
            )

            val pingText: String
            val pingColor: Color
            when {
                diagnostics.autoPingMs != null -> {
                    pingText = stringResource(R.string.vpn_latency_ms, diagnostics.autoPingMs)
                    pingColor = if (diagnostics.autoPingMs >= 200L) colors.warningAmber else colors.accent
                }
                diagnostics.autoPingTimedOut -> {
                    pingText = stringResource(R.string.mirage_autoping_timeout)
                    pingColor = colors.danger
                }
                else -> {
                    pingText = stringResource(R.string.vpn_latency_unknown)
                    pingColor = colors.neutralDot
                }
            }
            DiagnosticsTelemetryRow(
                label = stringResource(R.string.mirage_diag_autoping),
                value = pingText,
                valueColor = pingColor
            )

            if (!diagnostics.statusNote.isNullOrBlank()) {
                Text(
                    text = diagnostics.statusNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DiagnosticsTelemetryRow(
    label: String,
    value: String,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            fontFamily = MirageVt323FontFamily,
            fontSize = 20.sp,
            color = valueColor
        )
    }
}

@Composable
private fun componentStatusText(status: MirageComponentStatus): String = when (status) {
    MirageComponentStatus.OFF -> stringResource(R.string.mirage_status_off)
    MirageComponentStatus.STARTING -> stringResource(R.string.mirage_status_starting)
    MirageComponentStatus.READY -> stringResource(R.string.mirage_status_ready)
    MirageComponentStatus.ACTIVE -> stringResource(R.string.mirage_status_active)
    MirageComponentStatus.BYPASS -> stringResource(R.string.mirage_status_bypass)
    MirageComponentStatus.DOWN -> stringResource(R.string.mirage_status_down)
    MirageComponentStatus.ERROR -> stringResource(R.string.mirage_status_error)
}

@Composable
private fun componentStatusColor(status: MirageComponentStatus): Color {
    val colors = SanctumTheme.colors
    return when (status) {
        MirageComponentStatus.READY, MirageComponentStatus.ACTIVE -> colors.accent
        MirageComponentStatus.STARTING, MirageComponentStatus.BYPASS -> colors.warningAmber
        MirageComponentStatus.DOWN, MirageComponentStatus.ERROR -> colors.danger
        MirageComponentStatus.OFF -> colors.neutralDot
    }
}
