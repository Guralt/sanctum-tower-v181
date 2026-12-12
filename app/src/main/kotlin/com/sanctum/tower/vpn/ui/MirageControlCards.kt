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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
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
import com.sanctum.tower.vpn.engine.SlowDnsExperimentalParser
import com.sanctum.tower.vpn.engine.XrayUriParser
import com.sanctum.tower.vpn.model.ByeDpiPreset
import com.sanctum.tower.vpn.model.InjectionMode
import com.sanctum.tower.vpn.model.MirageAccessProtocol
import com.sanctum.tower.vpn.model.MirageComponentStatus
import com.sanctum.tower.vpn.model.MirageDiagnosticsState
import com.sanctum.tower.vpn.model.MirageSettings
import com.sanctum.tower.vpn.model.SlowDnsExperimentalConfig
import com.sanctum.tower.vpn.model.SlowDnsMode
import com.sanctum.tower.vpn.model.TunnelCoreConfig
import com.sanctum.tower.vpn.model.XrayFingerprint
import com.sanctum.tower.vpn.model.XrayProfile
import com.sanctum.tower.vpn.model.XrayProtocol
import com.sanctum.tower.vpn.model.XraySecurity
import com.sanctum.tower.vpn.model.XrayTransport
import java.util.UUID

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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ProtocolTileButton(
                    label = stringResource(R.string.mirage_proto_xray),
                    selected = selectedProtocol == MirageAccessProtocol.XRAY,
                    modifier = Modifier.weight(1f),
                    onClick = { onSelectProtocol(MirageAccessProtocol.XRAY) }
                )
                Spacer(modifier = Modifier.weight(1f))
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
    diagnostics: MirageDiagnosticsState = MirageDiagnosticsState(),
    onCancelSweep: () -> Unit = {},
    onRegisterDraftFlush: (((() -> MirageSettings)?) -> Unit) = {},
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
    var tcAllowInsecure by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.allowInsecure) }
    var payload by remember(settings.tunnelCoreConfig) { mutableStateOf(settings.tunnelCoreConfig.payload) }
    var udpgwPrimary by remember(settings.tunnelCoreConfig) {
        mutableStateOf(settings.tunnelCoreConfig.udpgwPrimaryPort.toString())
    }
    var udpgwFallback by remember(settings.tunnelCoreConfig) {
        mutableStateOf(settings.tunnelCoreConfig.udpgwFallbackPort.toString())
    }

    // SlowDNS mode + Simple working state
    var slowDnsMode by remember(settings.slowDnsMode) { mutableStateOf(settings.slowDnsMode) }
    var dnsttDomain by remember(settings.slowDnsPreviewConfig) { mutableStateOf(settings.slowDnsPreviewConfig.nameserverDomain) }
    var dnsttResolver by remember(settings.slowDnsPreviewConfig) { mutableStateOf(settings.slowDnsPreviewConfig.resolverIp) }
    var dnsttPubKey by remember(settings.slowDnsPreviewConfig) { mutableStateOf(settings.slowDnsPreviewConfig.publicKeyHex) }

    // SlowDNS Experimental working state
    var expPasteText by remember { mutableStateOf("") }
    var expParseError by remember { mutableStateOf<String?>(null) }
    var expUsername by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.username) }
    var expPassword by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.password) }
    var expHost by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.host) }
    var expHostSlowDns by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.hostSlowDns) }
    var expPubKey by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.pubKey) }
    var expPortsOpenSsh by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.portsOpenSsh) }
    var expPortsDns by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.portsDns) }
    var expPortSshUdp by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.portSshUdp) }
    var expPortsDropbear by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.portsDropbear) }
    var expPortsSshWs by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.portsSshWs) }
    var expPortsSshSslWs by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.portsSshSslWs) }
    var expPortSslTls by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.portSslTls) }
    var expPortsBadVpnUdp by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.portsBadVpnUdp) }
    var expPayloadWss by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.payloadWss) }
    var expAllowInsecure by remember(settings.slowDnsExperimentalConfig) { mutableStateOf(settings.slowDnsExperimentalConfig.allowInsecure) }

    // Xray v1.96 working state (populated from active profile or draft)
    val activeXray = settings.activeXrayProfile()
    var xrayEditingId by remember(activeXray?.id) { mutableStateOf(activeXray?.id ?: UUID.randomUUID().toString()) }
    var xrayUriInput by remember { mutableStateOf("") }
    var xrayUriError by remember { mutableStateOf<String?>(null) }
    var xrayFormError by remember { mutableStateOf<String?>(null) }
    var xrayRemark by remember(activeXray) { mutableStateOf(activeXray?.remark ?: "") }
    var xrayProtocol by remember(activeXray) { mutableStateOf(activeXray?.protocol ?: XrayProtocol.VLESS) }
    var xrayAddress by remember(activeXray) { mutableStateOf(activeXray?.address ?: "") }
    var xrayPort by remember(activeXray) { mutableStateOf((activeXray?.port ?: XrayProfile.DEFAULT_PORT).toString()) }
    var xrayCredential by remember(activeXray) { mutableStateOf(activeXray?.credential ?: "") }
    var xrayFlow by remember(activeXray) { mutableStateOf(activeXray?.flow ?: "") }
    var xrayCipher by remember(activeXray) { mutableStateOf(activeXray?.cipher ?: XrayProfile.DEFAULT_VMESS_CIPHER) }
    var xrayTransport by remember(activeXray) { mutableStateOf(activeXray?.transport ?: XrayTransport.WS) }
    var xraySecurity by remember(activeXray) { mutableStateOf(activeXray?.security ?: XraySecurity.TLS) }
    var xraySni by remember(activeXray) { mutableStateOf(activeXray?.sni ?: "") }
    var xrayHostHeader by remember(activeXray) { mutableStateOf(activeXray?.hostHeader ?: "") }
    var xrayPath by remember(activeXray) { mutableStateOf(activeXray?.path ?: "/") }
    var xrayServiceName by remember(activeXray) { mutableStateOf(activeXray?.serviceName ?: "") }
    var xrayAlpn by remember(activeXray) { mutableStateOf(activeXray?.alpn ?: "") }
    var xrayFingerprint by remember(activeXray) { mutableStateOf(activeXray?.fingerprint ?: XrayFingerprint.CHROME) }
    var xrayAllowInsecure by remember(activeXray) { mutableStateOf(activeXray?.allowInsecure ?: false) }

    fun loadXrayProfileIntoForm(p: XrayProfile, targetId: String = p.id) {
        xrayEditingId = targetId
        xrayFormError = null
        xrayRemark = p.remark
        xrayProtocol = p.protocol
        xrayAddress = p.address
        xrayPort = p.port.toString()
        xrayCredential = p.credential
        xrayFlow = p.flow
        xrayCipher = p.cipher
        xrayTransport = p.transport
        xraySecurity = p.security
        xraySni = p.sni
        xrayHostHeader = p.hostHeader
        xrayPath = p.path
        xrayServiceName = p.serviceName
        xrayAlpn = p.alpn
        xrayFingerprint = p.fingerprint
        xrayAllowInsecure = p.allowInsecure
    }

    fun loadExperimentalIntoForm(exp: SlowDnsExperimentalConfig) {
        expUsername = exp.username
        expPassword = exp.password
        expHost = exp.host
        expHostSlowDns = exp.hostSlowDns
        expPubKey = exp.pubKey
        expPortsOpenSsh = exp.portsOpenSsh
        expPortsDns = exp.portsDns
        expPortSshUdp = exp.portSshUdp
        expPortsDropbear = exp.portsDropbear
        expPortsSshWs = exp.portsSshWs
        expPortsSshSslWs = exp.portsSshSslWs
        expPortSslTls = exp.portSslTls
        expPortsBadVpnUdp = exp.portsBadVpnUdp
        expPayloadWss = exp.payloadWss
        expAllowInsecure = exp.allowInsecure
    }

    fun buildExperimentalConfigFromDraft(): SlowDnsExperimentalConfig =
        settings.slowDnsExperimentalConfig.copy(
            username = expUsername.trim(),
            password = expPassword,
            host = expHost.trim(),
            hostSlowDns = expHostSlowDns.trim().trimEnd('.'),
            pubKey = expPubKey.trim(),
            portsOpenSsh = expPortsOpenSsh.trim(),
            portsDns = expPortsDns.trim(),
            portSshUdp = expPortSshUdp.trim(),
            portsDropbear = expPortsDropbear.trim(),
            portsSshWs = expPortsSshWs.trim(),
            portsSshSslWs = expPortsSshSslWs.trim(),
            portSslTls = expPortSslTls.trim(),
            portsBadVpnUdp = expPortsBadVpnUdp.trim(),
            payloadWss = expPayloadWss,
            allowInsecure = expAllowInsecure
        )

    fun buildFlushedMirageSettings(overrideSlowDnsMode: SlowDnsMode = slowDnsMode): MirageSettings {
        val parsedSshPort = sshPort.toIntOrNull()?.coerceIn(1, 65535)
            ?: TunnelCoreConfig.DEFAULT_SSH_PORT
        val parsedPrimary = udpgwPrimary.toIntOrNull()?.coerceIn(1, 65535)
            ?: TunnelCoreConfig.DEFAULT_UDPGW_PRIMARY_PORT
        val parsedFallback = udpgwFallback.toIntOrNull()?.coerceIn(1, 65535)
            ?: TunnelCoreConfig.DEFAULT_UDPGW_FALLBACK_PORT
        return settings.copy(
            byeDpiConfig = settings.byeDpiConfig.copy(
                preset = byeDpiPreset,
                customArgs = byeDpiCustomArgs.trim()
            ),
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
                allowInsecure = tcAllowInsecure,
                payload = payload,
                udpgwPrimaryPort = parsedPrimary,
                udpgwFallbackPort = parsedFallback
            ),
            slowDnsMode = overrideSlowDnsMode,
            slowDnsPreviewConfig = settings.slowDnsPreviewConfig.copy(
                nameserverDomain = dnsttDomain.trim(),
                resolverIp = dnsttResolver.trim().ifBlank { "1.1.1.1" },
                publicKeyHex = dnsttPubKey.trim()
            ),
            slowDnsExperimentalConfig = buildExperimentalConfigFromDraft()
        )
    }

    val latestFlusher by rememberUpdatedState<() -> MirageSettings>({ buildFlushedMirageSettings() })
    DisposableEffect(Unit) {
        onRegisterDraftFlush { latestFlusher() }
        onDispose {
            onRegisterDraftFlush(null)
        }
    }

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
        tcAllowInsecure = settings.tunnelCoreConfig.allowInsecure
        payload = settings.tunnelCoreConfig.payload
        udpgwPrimary = settings.tunnelCoreConfig.udpgwPrimaryPort.toString()
        udpgwFallback = settings.tunnelCoreConfig.udpgwFallbackPort.toString()
        slowDnsMode = settings.slowDnsMode
        dnsttDomain = settings.slowDnsPreviewConfig.nameserverDomain
        dnsttResolver = settings.slowDnsPreviewConfig.resolverIp
        dnsttPubKey = settings.slowDnsPreviewConfig.publicKeyHex
        loadExperimentalIntoForm(settings.slowDnsExperimentalConfig)
        settings.activeXrayProfile()?.let { loadXrayProfileIntoForm(it) }
    }

    val secretTransform = if (revealSecrets) VisualTransformation.None else PasswordVisualTransformation()
    val clipboardManager = LocalClipboardManager.current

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
                            settings.accessProtocol == MirageAccessProtocol.SLOWDNS ||
                            settings.accessProtocol == MirageAccessProtocol.XRAY)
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

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.mirage_tunnel_allow_insecure),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Switch(
                                    checked = tcAllowInsecure,
                                    onCheckedChange = { tcAllowInsecure = it }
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
                                onSaveSettings(buildFlushedMirageSettings())
                            }
                        }

                        MirageAccessProtocol.SLOWDNS -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                ProtocolTileButton(
                                    label = stringResource(R.string.mirage_slowdns_mode_simple),
                                    selected = slowDnsMode == SlowDnsMode.SIMPLE,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        slowDnsMode = SlowDnsMode.SIMPLE
                                        onSaveSettings(buildFlushedMirageSettings(SlowDnsMode.SIMPLE))
                                    }
                                )
                                ProtocolTileButton(
                                    label = stringResource(R.string.mirage_slowdns_mode_experimental),
                                    selected = slowDnsMode == SlowDnsMode.EXPERIMENTAL,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        slowDnsMode = SlowDnsMode.EXPERIMENTAL
                                        onSaveSettings(buildFlushedMirageSettings(SlowDnsMode.EXPERIMENTAL))
                                    }
                                )
                            }

                            if (slowDnsMode == SlowDnsMode.SIMPLE) {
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
                                    supportingText = { PublicKeyHexBadge(dnsttPubKey) },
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
                                    onSaveSettings(buildFlushedMirageSettings(SlowDnsMode.SIMPLE))
                                }
                            } else {
                                Text(
                                    text = stringResource(R.string.mirage_slowdns_exp_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.accent
                                )

                                OutlinedTextField(
                                    value = expPasteText,
                                    onValueChange = {
                                        expPasteText = it
                                        expParseError = null
                                    },
                                    label = { Text(stringResource(R.string.mirage_slowdns_exp_paste_label)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = false,
                                    maxLines = 5
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            val clip = clipboardManager.getText()?.text?.toString().orEmpty()
                                            if (clip.isNotBlank()) {
                                                expPasteText = clip
                                                expParseError = null
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, colors.glassBorder)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.mirage_slowdns_exp_paste_clipboard),
                                            color = colors.accent,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            val currentDraft = buildExperimentalConfigFromDraft()
                                            val (parsed, matchCount) = SlowDnsExperimentalParser.parseAccountText(
                                                expPasteText,
                                                currentDraft
                                            )
                                            if (matchCount <= 0) {
                                                expParseError = "No recognized account fields found in pasted text."
                                            } else {
                                                expParseError = null
                                                loadExperimentalIntoForm(parsed)
                                                onSaveSettings(
                                                    buildFlushedMirageSettings(SlowDnsMode.EXPERIMENTAL).copy(
                                                        slowDnsExperimentalConfig = parsed
                                                    )
                                                )
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, colors.accent)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.mirage_slowdns_exp_parse),
                                            color = colors.accent,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (!expParseError.isNullOrBlank()) {
                                    Text(
                                        text = expParseError!!,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.danger
                                    )
                                }

                                if (settings.slowDnsExperimentalConfig.lastWinningCandidateKey.isNotBlank() &&
                                    settings.slowDnsExperimentalConfig.lastWinningFingerprint ==
                                    buildExperimentalConfigFromDraft().computeFingerprint()
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.mirage_slowdns_exp_saved_winner,
                                            settings.slowDnsExperimentalConfig.lastWinningCandidateKey
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.accent
                                    )
                                }

                                HorizontalDivider(color = colors.glassBorder)

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = expUsername,
                                        onValueChange = { expUsername = it },
                                        label = { Text(stringResource(R.string.mirage_slowdns_exp_username)) },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = expPassword,
                                        onValueChange = { expPassword = it },
                                        label = { Text(stringResource(R.string.mirage_slowdns_exp_password)) },
                                        modifier = Modifier.weight(1f),
                                        visualTransformation = secretTransform,
                                        singleLine = true
                                    )
                                }

                                OutlinedTextField(
                                    value = expHost,
                                    onValueChange = { expHost = it },
                                    label = { Text(stringResource(R.string.mirage_slowdns_exp_host)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = expHostSlowDns,
                                    onValueChange = { expHostSlowDns = it },
                                    label = { Text(stringResource(R.string.mirage_slowdns_exp_host_slowdns)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = expPubKey,
                                    onValueChange = { expPubKey = it },
                                    label = { Text(stringResource(R.string.mirage_slowdns_exp_pub_key)) },
                                    supportingText = { PublicKeyHexBadge(expPubKey) },
                                    modifier = Modifier.fillMaxWidth(),
                                    visualTransformation = secretTransform,
                                    singleLine = true
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = expPortsOpenSsh,
                                        onValueChange = { expPortsOpenSsh = it },
                                        label = { Text(stringResource(R.string.mirage_slowdns_exp_port_openssh)) },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = expPortsDns,
                                        onValueChange = { expPortsDns = it },
                                        label = { Text(stringResource(R.string.mirage_slowdns_exp_port_dns)) },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = expPortSshUdp,
                                        onValueChange = { expPortSshUdp = it },
                                        label = { Text(stringResource(R.string.mirage_slowdns_exp_port_ssh_udp)) },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = expPortsDropbear,
                                        onValueChange = { expPortsDropbear = it },
                                        label = { Text(stringResource(R.string.mirage_slowdns_exp_port_dropbear)) },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = expPortsSshWs,
                                        onValueChange = { expPortsSshWs = it },
                                        label = { Text(stringResource(R.string.mirage_slowdns_exp_port_ssh_ws)) },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = expPortsSshSslWs,
                                        onValueChange = { expPortsSshSslWs = it },
                                        label = { Text(stringResource(R.string.mirage_slowdns_exp_port_ssh_ssl_ws)) },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = expPortSslTls,
                                        onValueChange = { expPortSslTls = it },
                                        label = { Text(stringResource(R.string.mirage_slowdns_exp_port_ssl_tls)) },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                    OutlinedTextField(
                                        value = expPortsBadVpnUdp,
                                        onValueChange = { expPortsBadVpnUdp = it },
                                        label = { Text(stringResource(R.string.mirage_slowdns_exp_badvpn_udp)) },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true
                                    )
                                }

                                OutlinedTextField(
                                    value = expPayloadWss,
                                    onValueChange = { expPayloadWss = it },
                                    label = { Text(stringResource(R.string.mirage_slowdns_exp_payload_wss)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = false,
                                    maxLines = 4
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(R.string.mirage_slowdns_exp_allow_insecure),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Switch(
                                        checked = expAllowInsecure,
                                        onCheckedChange = { expAllowInsecure = it }
                                    )
                                }

                                if (diagnostics.sweepInProgress || diagnostics.sweepLogs.isNotEmpty()) {
                                    val logScrollState = rememberScrollState()
                                    LaunchedEffect(diagnostics.sweepLogs.size) {
                                        logScrollState.animateScrollTo(logScrollState.maxValue)
                                    }
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(colors.background.copy(alpha = 0.75f))
                                            .border(1.dp, colors.glassBorder, RoundedCornerShape(8.dp))
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = stringResource(R.string.mirage_slowdns_exp_sweep_log_title),
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = if (diagnostics.sweepInProgress) colors.warningAmber else colors.accent
                                            )
                                            if (diagnostics.sweepInProgress) {
                                                OutlinedButton(
                                                    onClick = onCancelSweep,
                                                    border = BorderStroke(1.dp, colors.danger.copy(alpha = 0.6f)),
                                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.danger)
                                                ) {
                                                    Text(
                                                        text = stringResource(R.string.mirage_slowdns_exp_cancel_sweep),
                                                        style = MaterialTheme.typography.labelSmall
                                                    )
                                                }
                                            }
                                        }
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(max = 170.dp)
                                                .verticalScroll(logScrollState),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            diagnostics.sweepLogs.forEach { entry ->
                                                val entryColor = when {
                                                    entry.startsWith("✓") -> colors.accent
                                                    entry.startsWith("✗") -> colors.dangerText
                                                    entry.contains("limit", ignoreCase = true) -> colors.warningAmber
                                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                                }
                                                Text(
                                                    text = entry,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = entryColor
                                                )
                                            }
                                        }
                                    }
                                }

                                SaveParametersButton {
                                    onSaveSettings(buildFlushedMirageSettings(SlowDnsMode.EXPERIMENTAL))
                                }
                            }
                        }

                        MirageAccessProtocol.XRAY -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.mirage_xray_profiles_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.accent
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TextButton(
                                        onClick = {
                                            loadXrayProfileIntoForm(
                                                XrayProfile(id = UUID.randomUUID().toString())
                                            )
                                        }
                                    ) {
                                        Text(
                                            text = stringResource(R.string.mirage_xray_new_profile),
                                            color = colors.accent
                                        )
                                    }
                                    val canDelete = settings.xrayProfiles.any { it.id == xrayEditingId }
                                    if (canDelete) {
                                        TextButton(
                                            onClick = {
                                                val remaining = settings.xrayProfiles.filterNot { it.id == xrayEditingId }
                                                val nextSelected = remaining.firstOrNull()?.id
                                                onSaveSettings(
                                                    settings.copy(
                                                        xrayProfiles = remaining,
                                                        selectedXrayProfileId = nextSelected
                                                    )
                                                )
                                                val fallback = remaining.firstOrNull()
                                                if (fallback != null) {
                                                    loadXrayProfileIntoForm(fallback)
                                                } else {
                                                    loadXrayProfileIntoForm(
                                                        XrayProfile(id = UUID.randomUUID().toString())
                                                    )
                                                }
                                            }
                                        ) {
                                            Text(
                                                text = stringResource(R.string.mirage_xray_delete_profile),
                                                color = colors.danger
                                            )
                                        }
                                    }
                                }
                            }

                            if (settings.xrayProfiles.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.mirage_xray_no_profiles),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    settings.xrayProfiles.forEach { prof ->
                                        val isActive = prof.id == settings.selectedXrayProfileId
                                        val isEditing = prof.id == xrayEditingId
                                        val rowShape = RoundedCornerShape(8.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(rowShape)
                                                .background(
                                                    if (isActive) colors.accent.copy(alpha = 0.16f)
                                                    else colors.glassPanelElevated.copy(alpha = 0.55f)
                                                )
                                                .border(
                                                    BorderStroke(
                                                        1.dp,
                                                        when {
                                                            isActive -> colors.accent
                                                            isEditing -> colors.warningAmber
                                                            else -> colors.glassBorder
                                                        }
                                                    ),
                                                    rowShape
                                                )
                                                .clickable {
                                                    loadXrayProfileIntoForm(prof)
                                                    if (settings.selectedXrayProfileId != prof.id) {
                                                        onSaveSettings(settings.copy(selectedXrayProfileId = prof.id))
                                                    }
                                                }
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = prof.displayName(),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isActive) colors.accent else MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val hostPreview = if (revealSecrets) "${prof.address}:${prof.port}" else "••••:${prof.port}"
                                                Text(
                                                    text = "${prof.protocol.label} • ${prof.transport.label} • ${prof.security.label} • $hostPreview",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = colors.glassBorder)

                            OutlinedTextField(
                                value = xrayUriInput,
                                onValueChange = {
                                    xrayUriInput = it
                                    xrayUriError = null
                                },
                                label = { Text(stringResource(R.string.mirage_xray_uri_hint)) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = false,
                                maxLines = 3
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val clipText = clipboardManager.getText()?.text.orEmpty().trim()
                                        if (clipText.isEmpty()) {
                                            xrayUriError = "Clipboard is empty"
                                        } else {
                                            xrayUriInput = clipText
                                            XrayUriParser.parse(clipText).fold(
                                                onSuccess = { parsed ->
                                                    val nextId = if (settings.xrayProfiles.any { it.id == xrayEditingId }) {
                                                        xrayEditingId
                                                    } else {
                                                        UUID.randomUUID().toString()
                                                    }
                                                    loadXrayProfileIntoForm(parsed, targetId = nextId)
                                                    xrayUriError = null
                                                },
                                                onFailure = { err ->
                                                    xrayUriError = err.message ?: "Invalid Xray URI"
                                                }
                                            )
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, colors.glassBorder)
                                ) {
                                    Text(
                                        text = stringResource(R.string.mirage_xray_paste_clipboard),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Button(
                                    onClick = {
                                        XrayUriParser.parse(xrayUriInput).fold(
                                            onSuccess = { parsed ->
                                                val nextId = if (settings.xrayProfiles.any { it.id == xrayEditingId }) {
                                                    xrayEditingId
                                                } else {
                                                    UUID.randomUUID().toString()
                                                }
                                                loadXrayProfileIntoForm(parsed, targetId = nextId)
                                                xrayUriError = null
                                            },
                                            onFailure = { err ->
                                                xrayUriError = err.message ?: "Invalid Xray URI"
                                            }
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(8.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.accent.copy(alpha = 0.22f),
                                        contentColor = colors.accent
                                    )
                                ) {
                                    Text(
                                        text = stringResource(R.string.mirage_xray_import_uri),
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            if (!xrayUriError.isNullOrBlank()) {
                                Text(
                                    text = xrayUriError!!,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.danger
                                )
                            }

                            HorizontalDivider(color = colors.glassBorder)

                            OutlinedTextField(
                                value = xrayRemark,
                                onValueChange = { xrayRemark = it },
                                label = { Text(stringResource(R.string.mirage_xray_remark)) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )

                            Text(
                                text = stringResource(R.string.mirage_xray_protocol_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                XrayProtocol.entries.forEach { proto ->
                                    ProtocolTileButton(
                                        label = proto.label,
                                        selected = xrayProtocol == proto,
                                        modifier = Modifier.weight(1f),
                                        onClick = { xrayProtocol = proto }
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = xrayAddress,
                                    onValueChange = {
                                        xrayAddress = it
                                        xrayFormError = null
                                    },
                                    label = { Text(stringResource(R.string.mirage_xray_address)) },
                                    modifier = Modifier.weight(2f),
                                    visualTransformation = secretTransform,
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = xrayPort,
                                    onValueChange = {
                                        xrayPort = it.filter { ch -> ch.isDigit() }
                                        xrayFormError = null
                                    },
                                    label = { Text(stringResource(R.string.mirage_xray_port)) },
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true
                                )
                            }

                            OutlinedTextField(
                                value = xrayCredential,
                                onValueChange = {
                                    xrayCredential = it
                                    xrayFormError = null
                                },
                                label = {
                                    Text(
                                        stringResource(
                                            if (xrayProtocol == XrayProtocol.TROJAN) {
                                                R.string.mirage_xray_credential_password
                                            } else {
                                                R.string.mirage_xray_credential_uuid
                                            }
                                        )
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                                visualTransformation = secretTransform,
                                singleLine = true
                            )

                            if (xrayProtocol == XrayProtocol.VLESS) {
                                Text(
                                    text = stringResource(R.string.mirage_xray_flow),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    ProtocolTileButton(
                                        label = "None",
                                        selected = xrayFlow.isBlank(),
                                        modifier = Modifier.weight(1f),
                                        onClick = { xrayFlow = "" }
                                    )
                                    ProtocolTileButton(
                                        label = XrayProfile.FLOW_VISION,
                                        selected = xrayFlow == XrayProfile.FLOW_VISION,
                                        modifier = Modifier.weight(1f),
                                        onClick = { xrayFlow = XrayProfile.FLOW_VISION }
                                    )
                                }
                            } else if (xrayProtocol == XrayProtocol.VMESS) {
                                Text(
                                    text = stringResource(R.string.mirage_xray_cipher),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf("auto", "aes-128-gcm", "chacha20-poly1305").forEach { cipherOpt ->
                                        ProtocolTileButton(
                                            label = cipherOpt,
                                            selected = xrayCipher == cipherOpt,
                                            modifier = Modifier.weight(1f),
                                            onClick = { xrayCipher = cipherOpt }
                                        )
                                    }
                                }
                            }

                            Text(
                                text = stringResource(R.string.mirage_xray_transport),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                XrayTransport.entries.forEach { t ->
                                    ProtocolTileButton(
                                        label = t.label,
                                        selected = xrayTransport == t,
                                        modifier = Modifier.weight(1f),
                                        onClick = { xrayTransport = t }
                                    )
                                }
                            }

                            Text(
                                text = stringResource(R.string.mirage_xray_security),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                XraySecurity.entries.forEach { s ->
                                    ProtocolTileButton(
                                        label = s.label,
                                        selected = xraySecurity == s,
                                        modifier = Modifier.weight(1f),
                                        onClick = { xraySecurity = s }
                                    )
                                }
                            }

                            if (xrayTransport == XrayTransport.WS || xrayTransport == XrayTransport.H2) {
                                OutlinedTextField(
                                    value = xrayPath,
                                    onValueChange = { xrayPath = it },
                                    label = { Text(stringResource(R.string.mirage_xray_path)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = xrayHostHeader,
                                    onValueChange = { xrayHostHeader = it },
                                    label = { Text(stringResource(R.string.mirage_xray_host_header)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    visualTransformation = secretTransform,
                                    singleLine = true
                                )
                            } else if (xrayTransport == XrayTransport.GRPC) {
                                OutlinedTextField(
                                    value = xrayServiceName,
                                    onValueChange = { xrayServiceName = it },
                                    label = { Text(stringResource(R.string.mirage_xray_service_name)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                            }

                            if (xraySecurity == XraySecurity.TLS) {
                                OutlinedTextField(
                                    value = xraySni,
                                    onValueChange = { xraySni = it },
                                    label = { Text(stringResource(R.string.mirage_xray_sni)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    visualTransformation = secretTransform,
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = xrayAlpn,
                                    onValueChange = { xrayAlpn = it },
                                    label = { Text(stringResource(R.string.mirage_xray_alpn)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                                Text(
                                    text = stringResource(R.string.mirage_xray_fingerprint),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    XrayFingerprint.entries.forEach { fp ->
                                        ProtocolTileButton(
                                            label = fp.label,
                                            selected = xrayFingerprint == fp,
                                            modifier = Modifier.weight(1f),
                                            onClick = { xrayFingerprint = fp }
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(R.string.mirage_xray_allow_insecure),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Switch(
                                        checked = xrayAllowInsecure,
                                        onCheckedChange = { xrayAllowInsecure = it }
                                    )
                                }
                            }

                            if (!xrayFormError.isNullOrBlank()) {
                                Text(
                                    text = xrayFormError!!,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.danger
                                )
                            }

                            Button(
                                onClick = {
                                    val cleanAddr = xrayAddress.trim()
                                    val cleanCred = xrayCredential.trim()
                                    val parsedPort = xrayPort.toIntOrNull()
                                    when {
                                        cleanAddr.isEmpty() -> {
                                            xrayFormError = "Server address is required"
                                        }
                                        parsedPort == null || parsedPort !in 1..65535 -> {
                                            xrayFormError = "Port must be between 1 and 65535"
                                        }
                                        cleanCred.isEmpty() -> {
                                            xrayFormError = if (xrayProtocol == XrayProtocol.TROJAN) {
                                                "Password is required"
                                            } else {
                                                "UUID is required"
                                            }
                                        }
                                        else -> {
                                            xrayFormError = null
                                            val savedProfile = XrayProfile(
                                                id = xrayEditingId,
                                                remark = xrayRemark.trim(),
                                                protocol = xrayProtocol,
                                                address = cleanAddr,
                                                port = parsedPort,
                                                credential = cleanCred,
                                                flow = if (xrayProtocol == XrayProtocol.VLESS) xrayFlow.trim() else "",
                                                cipher = if (xrayProtocol == XrayProtocol.VMESS) {
                                                    xrayCipher.trim().ifBlank { XrayProfile.DEFAULT_VMESS_CIPHER }
                                                } else {
                                                    XrayProfile.DEFAULT_VMESS_CIPHER
                                                },
                                                transport = xrayTransport,
                                                security = xraySecurity,
                                                sni = xraySni.trim(),
                                                hostHeader = xrayHostHeader.trim(),
                                                path = xrayPath.trim().ifBlank { "/" },
                                                serviceName = xrayServiceName.trim(),
                                                alpn = xrayAlpn.trim(),
                                                fingerprint = xrayFingerprint,
                                                allowInsecure = xrayAllowInsecure
                                            )
                                            val updatedList = settings.xrayProfiles
                                                .filterNot { it.id == savedProfile.id } + savedProfile
                                            onSaveSettings(
                                                settings.copy(
                                                    xrayProfiles = updatedList,
                                                    selectedXrayProfileId = savedProfile.id
                                                )
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accent,
                                    contentColor = colors.onAccent
                                )
                            ) {
                                Text(
                                    text = stringResource(R.string.mirage_xray_save_profile),
                                    fontWeight = FontWeight.Bold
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
private fun PublicKeyHexBadge(rawKey: String) {
    val colors = SanctumTheme.colors
    val validation = SlowDnsExperimentalParser.validatePubKey(rawKey)
    val (text, textColor) = when {
        validation.totalLength == 0 -> "0/64 hex" to MaterialTheme.colorScheme.onSurfaceVariant
        validation.isValid -> "64/64 hex ✓" to colors.accent
        validation.hasInvalidChars -> "${validation.hexCount}/64 hex — invalid characters" to colors.danger
        else -> "${validation.hexCount}/64 hex (expected 64)" to colors.danger
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        color = textColor
    )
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
