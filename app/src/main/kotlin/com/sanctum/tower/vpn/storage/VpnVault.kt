package com.sanctum.tower.vpn.storage

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.vpn.model.ByeDpiConfig
import com.sanctum.tower.vpn.model.ByeDpiPreset
import com.sanctum.tower.vpn.model.InjectionMode
import com.sanctum.tower.vpn.model.MirageAccessProtocol
import com.sanctum.tower.vpn.model.MirageSettings
import com.sanctum.tower.vpn.model.SlowDnsExperimentalConfig
import com.sanctum.tower.vpn.model.SlowDnsMode
import com.sanctum.tower.vpn.model.SlowDnsPreviewConfig
import com.sanctum.tower.vpn.model.SplitTunnelMode
import com.sanctum.tower.vpn.model.TunnelCoreConfig
import com.sanctum.tower.vpn.model.VpnProtocol
import com.sanctum.tower.vpn.model.VpnSettings
import com.sanctum.tower.vpn.model.WireGuardProfile
import com.sanctum.tower.vpn.model.XrayFingerprint
import com.sanctum.tower.vpn.model.XrayProfile
import com.sanctum.tower.vpn.model.XrayProtocol
import com.sanctum.tower.vpn.model.XraySecurity
import com.sanctum.tower.vpn.model.XrayTransport
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class DesiredVpnSession {
    NONE,
    WIREGUARD,
    BYEDPI,
    TUNNEL_CORE,
    SLOWDNS,
    XRAY,
    SHIELD_STANDALONE
}

class VpnVault(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "sanctum_vpn_vault"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "SanctumTower_VpnVaultKey"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_LENGTH = 128

        private const val KEY_SETTINGS_JSON = "vpn_settings_json"
        private const val KEY_MIRAGE_SETTINGS_JSON = "vpn_mirage_settings_json"
        private const val KEY_PROFILES_JSON = "vpn_profiles_json"
        private const val KEY_DESIRED_SESSION_MODE = "vpn_desired_session_mode"
        private const val KEY_DESIRED_SESSION_BOOT_COUNT = "vpn_desired_session_boot_count"
        private const val KEY_BRIDGE_UNSUPPORTED_VERSION = "vpn_bridge_unsupported_version"
        private const val KEY_BRIDGE_UNSUPPORTED_BOOT_COUNT = "vpn_bridge_unsupported_boot_count"
        private const val KEY_LAST_GOOD_PROTOCOLS_JSON = "vpn_last_good_protocols_json"

        @Volatile
        private var instance: VpnVault? = null

        fun get(context: Context): VpnVault =
            instance ?: synchronized(this) {
                instance ?: VpnVault(context.applicationContext).also { instance = it }
            }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existingKey = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existingKey != null) return existingKey

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val keyGenSpec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(keyGenSpec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plainText: String?): String? {
        if (plainText.isNullOrEmpty()) return null
        return try {
            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val cipherText = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + cipherText.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(cipherText, 0, combined, iv.size, cipherText.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    private fun decrypt(encryptedBase64: String?): String? {
        if (encryptedBase64.isNullOrEmpty()) return null
        return try {
            val combined = Base64.decode(encryptedBase64, Base64.NO_WRAP)
            if (combined.size < GCM_IV_LENGTH) return null
            val iv = ByteArray(GCM_IV_LENGTH)
            val cipherText = ByteArray(combined.size - GCM_IV_LENGTH)
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH)
            System.arraycopy(combined, GCM_IV_LENGTH, cipherText, 0, cipherText.size)

            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec)
            val plainBytes = cipher.doFinal(cipherText)
            String(plainBytes, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun getSettings(): VpnSettings {
        val raw = prefs.getString(KEY_SETTINGS_JSON, null) ?: return VpnSettings()
        return try {
            val json = JSONObject(raw)
            val protoName = json.optString("protocol", VpnProtocol.SMART.name)
            val protocol = runCatching { VpnProtocol.valueOf(protoName) }.getOrDefault(VpnProtocol.SMART)
            val splitModeName = json.optString("splitTunnelMode", SplitTunnelMode.EXCLUDED.name)
            val splitMode = runCatching { SplitTunnelMode.valueOf(splitModeName) }.getOrDefault(SplitTunnelMode.EXCLUDED)

            val pkgsArray = json.optJSONArray("splitTunnelPackages")
            val pkgs = HashSet<String>()
            if (pkgsArray != null) {
                for (i in 0 until pkgsArray.length()) {
                    pkgs.add(pkgsArray.getString(i))
                }
            }

            fun readStringList(key: String): List<String> {
                val arr = json.optJSONArray(key) ?: return emptyList()
                val out = ArrayList<String>(arr.length())
                val seen = HashSet<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "").trim()
                    if (value.isNotEmpty() && seen.add(value)) {
                        out.add(value)
                    }
                }
                return out
            }

            val splitWhitelist = readStringList("splitTunnelWhitelist")
            val splitBlocklist = readStringList("splitTunnelBlocklist")

            val dnsArray = json.optJSONArray("customDnsServers")
            val dnsList = ArrayList<String>()
            if (dnsArray != null) {
                for (i in 0 until dnsArray.length()) {
                    dnsList.add(dnsArray.getString(i))
                }
            }

            val rawMtu = json.optInt("mtu", VpnSettings.DEFAULT_MTU)
            val mtu = if (rawMtu == VpnSettings.ALT_MTU) VpnSettings.ALT_MTU else VpnSettings.DEFAULT_MTU

            VpnSettings(
                protocol = protocol,
                protonProtocolsBeta = json.optBoolean("protonProtocolsBeta", false),
                splitTunnelEnabled = json.optBoolean("splitTunnelEnabled", false),
                splitTunnelMode = splitMode,
                splitTunnelPackages = pkgs,
                splitTunnelWhitelist = splitWhitelist,
                splitTunnelBlocklist = splitBlocklist,
                lanConnections = json.optBoolean("lanConnections", false),
                customDnsEnabled = json.optBoolean("customDnsEnabled", false),
                customDnsServers = dnsList,
                ipv6Support = json.optBoolean("ipv6Support", true),
                mtu = mtu,
                selectedCountry = json.optString("selectedCountry", VpnSettings.FASTEST_SERVER_CODE),
                selectedProfileId = json.optString("selectedProfileId", "").ifEmpty { null }
            )
        } catch (_: Exception) {
            VpnSettings()
        }
    }

    fun saveSettings(settings: VpnSettings) {
        val json = JSONObject().apply {
            put("protocol", settings.protocol.name)
            put("protonProtocolsBeta", settings.protonProtocolsBeta)
            put("splitTunnelEnabled", settings.splitTunnelEnabled)
            put("splitTunnelMode", settings.splitTunnelMode.name)
            put("splitTunnelPackages", JSONArray(settings.splitTunnelPackages))
            put("splitTunnelWhitelist", JSONArray(settings.splitTunnelWhitelist))
            put("splitTunnelBlocklist", JSONArray(settings.splitTunnelBlocklist))
            put("lanConnections", settings.lanConnections)
            put("customDnsEnabled", settings.customDnsEnabled)
            put("customDnsServers", JSONArray(settings.customDnsServers))
            put("ipv6Support", settings.ipv6Support)
            put("mtu", settings.mtu)
            put("selectedCountry", settings.selectedCountry)
            put("selectedProfileId", settings.selectedProfileId ?: "")
        }
        prefs.edit { putString(KEY_SETTINGS_JSON, json.toString()) }
    }

    fun getMirageSettings(): MirageSettings {
        val raw = prefs.getString(KEY_MIRAGE_SETTINGS_JSON, null) ?: return MirageSettings()
        return try {
            val json = JSONObject(raw)
            val proto = runCatching {
                MirageAccessProtocol.valueOf(json.optString("accessProtocol", MirageAccessProtocol.WIREGUARD.name))
            }.getOrDefault(MirageAccessProtocol.WIREGUARD)

            val preset = runCatching {
                ByeDpiPreset.valueOf(json.optString("byeDpiPreset", ByeDpiPreset.STANDARD_DESYNC.name))
            }.getOrDefault(ByeDpiPreset.STANDARD_DESYNC)
            val customArgs = json.optString("byeDpiCustomArgs", ByeDpiConfig.DEFAULT_CUSTOM_ARGS)
                .ifBlank { ByeDpiConfig.DEFAULT_CUSTOM_ARGS }

            val injection = runCatching {
                InjectionMode.valueOf(json.optString("injectionMode", InjectionMode.WEBSOCKET.name))
            }.getOrDefault(InjectionMode.WEBSOCKET)

            val sshPassword = decrypt(json.optString("encSshPassword", "")) ?: ""
            val sshPrivateKey = decrypt(json.optString("encSshPrivateKeyPem", "")) ?: ""
            val sshPassphrase = decrypt(json.optString("encSshKeyPassphrase", "")) ?: ""
            val proxyTcp = decrypt(json.optString("encProxyTcpHostPort", "")) ?: ""
            val bugHost = decrypt(json.optString("encBugHost", "")) ?: ""
            val payload = decrypt(json.optString("encPayload", "")) ?: TunnelCoreConfig.DEFAULT_WEBSOCKET_PAYLOAD
            val dnsttPubKey = decrypt(json.optString("encDnsttPublicKeyHex", "")) ?: ""

            val xrayArray = json.optJSONArray("xrayProfiles")
            val xrayProfiles = mutableListOf<XrayProfile>()
            if (xrayArray != null) {
                for (i in 0 until xrayArray.length()) {
                    val obj = xrayArray.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").ifBlank { UUID.randomUUID().toString() }
                    val xrayProto = runCatching {
                        XrayProtocol.valueOf(obj.optString("protocol", XrayProtocol.VLESS.name))
                    }.getOrDefault(XrayProtocol.VLESS)
                    val transport = runCatching {
                        XrayTransport.valueOf(obj.optString("transport", XrayTransport.WS.name))
                    }.getOrDefault(XrayTransport.WS)
                    val security = runCatching {
                        XraySecurity.valueOf(obj.optString("security", XraySecurity.TLS.name))
                    }.getOrDefault(XraySecurity.TLS)
                    val fingerprint = runCatching {
                        XrayFingerprint.valueOf(obj.optString("fingerprint", XrayFingerprint.CHROME.name))
                    }.getOrDefault(XrayFingerprint.CHROME)

                    val encAddress = decrypt(obj.optString("encAddress", "")) ?: ""
                    val encCredential = decrypt(obj.optString("encCredential", "")) ?: ""
                    val encSni = decrypt(obj.optString("encSni", "")) ?: ""
                    val encHostHeader = decrypt(obj.optString("encHostHeader", "")) ?: ""

                    xrayProfiles.add(
                        XrayProfile(
                            id = id,
                            remark = obj.optString("remark", ""),
                            protocol = xrayProto,
                            address = encAddress,
                            port = obj.optInt("port", XrayProfile.DEFAULT_PORT).coerceIn(1, 65535),
                            credential = encCredential,
                            flow = obj.optString("flow", ""),
                            cipher = obj.optString("cipher", XrayProfile.DEFAULT_VMESS_CIPHER)
                                .ifBlank { XrayProfile.DEFAULT_VMESS_CIPHER },
                            transport = transport,
                            security = security,
                            sni = encSni,
                            hostHeader = encHostHeader,
                            path = obj.optString("path", "/").ifBlank { "/" },
                            serviceName = obj.optString("serviceName", ""),
                            alpn = obj.optString("alpn", ""),
                            fingerprint = fingerprint,
                            allowInsecure = obj.optBoolean("allowInsecure", false)
                        )
                    )
                }
            }
            val selectedXrayId = json.optString("selectedXrayProfileId", "").ifBlank { null }
                ?.takeIf { id -> xrayProfiles.any { it.id == id } }
                ?: xrayProfiles.firstOrNull()?.id

            val expObj = json.optJSONObject("slowDnsExperimental")
            val slowDnsExp = if (expObj != null) {
                SlowDnsExperimentalConfig(
                    username = expObj.optString("username", ""),
                    password = decrypt(expObj.optString("encPassword", "")) ?: "",
                    host = decrypt(expObj.optString("encHost", "")) ?: "",
                    hostSlowDns = decrypt(expObj.optString("encHostSlowDns", "")) ?: "",
                    pubKey = decrypt(expObj.optString("encPubKey", "")) ?: "",
                    portsOpenSsh = expObj.optString("portsOpenSsh", ""),
                    portsDns = expObj.optString("portsDns", ""),
                    portSshUdp = expObj.optString("portSshUdp", ""),
                    portsDropbear = expObj.optString("portsDropbear", ""),
                    portsSshWs = expObj.optString("portsSshWs", ""),
                    portsSshSslWs = expObj.optString("portsSshSslWs", ""),
                    portSslTls = expObj.optString("portSslTls", ""),
                    portsBadVpnUdp = expObj.optString("portsBadVpnUdp", ""),
                    payloadWss = decrypt(expObj.optString("encPayloadWss", "")) ?: "",
                    allowInsecure = expObj.optBoolean("allowInsecure", false),
                    lastWinningCandidateKey = expObj.optString("lastWinningCandidateKey", ""),
                    lastWinningFingerprint = expObj.optString("lastWinningFingerprint", "")
                )
            } else {
                SlowDnsExperimentalConfig()
            }

            val slowDnsMode = runCatching {
                SlowDnsMode.valueOf(json.optString("slowDnsMode", SlowDnsMode.SIMPLE.name))
            }.getOrDefault(SlowDnsMode.SIMPLE)

            MirageSettings(
                accessProtocol = proto,
                byeDpiConfig = ByeDpiConfig(
                    preset = preset,
                    customArgs = customArgs
                ),
                tunnelCoreConfig = TunnelCoreConfig(
                    injectionMode = injection,
                    sshHost = json.optString("sshHost", ""),
                    sshPort = json.optInt("sshPort", TunnelCoreConfig.DEFAULT_SSH_PORT)
                        .coerceIn(1, 65535),
                    sshUsername = json.optString("sshUsername", ""),
                    sshPassword = sshPassword,
                    sshPrivateKeyPem = sshPrivateKey,
                    sshKeyPassphrase = sshPassphrase,
                    proxyTcpHostPort = proxyTcp,
                    bugHost = bugHost,
                    useTlsWrap = json.optBoolean("useTlsWrap", false),
                    allowInsecure = json.optBoolean("allowInsecure", false),
                    payload = payload,
                    udpgwPrimaryPort = json.optInt("udpgwPrimaryPort", TunnelCoreConfig.DEFAULT_UDPGW_PRIMARY_PORT)
                        .coerceIn(1, 65535),
                    udpgwFallbackPort = json.optInt("udpgwFallbackPort", TunnelCoreConfig.DEFAULT_UDPGW_FALLBACK_PORT)
                        .coerceIn(1, 65535)
                ),
                slowDnsMode = slowDnsMode,
                slowDnsPreviewConfig = SlowDnsPreviewConfig(
                    nameserverDomain = json.optString("dnsttDomain", ""),
                    resolverIp = json.optString("dnsttResolverIp", "1.1.1.1").ifBlank { "1.1.1.1" },
                    publicKeyHex = dnsttPubKey
                ),
                slowDnsExperimentalConfig = slowDnsExp,
                xrayProfiles = xrayProfiles,
                selectedXrayProfileId = selectedXrayId
            )
        } catch (_: Exception) {
            MirageSettings()
        }
    }

    fun saveMirageSettings(settings: MirageSettings) {
        val tc = settings.tunnelCoreConfig
        val sd = settings.slowDnsPreviewConfig
        val sdExp = settings.slowDnsExperimentalConfig
        val xrayJsonArray = JSONArray().apply {
            settings.xrayProfiles.forEach { p ->
                put(
                    JSONObject().apply {
                        put("id", p.id)
                        put("remark", p.remark)
                        put("protocol", p.protocol.name)
                        put("encAddress", encrypt(p.address) ?: "")
                        put("port", p.port.coerceIn(1, 65535))
                        put("encCredential", encrypt(p.credential) ?: "")
                        put("flow", p.flow)
                        put("cipher", p.cipher)
                        put("transport", p.transport.name)
                        put("security", p.security.name)
                        put("encSni", encrypt(p.sni) ?: "")
                        put("encHostHeader", encrypt(p.hostHeader) ?: "")
                        put("path", p.path)
                        put("serviceName", p.serviceName)
                        put("alpn", p.alpn)
                        put("fingerprint", p.fingerprint.name)
                        put("allowInsecure", p.allowInsecure)
                    }
                )
            }
        }
        val slowDnsExpObj = JSONObject().apply {
            put("username", sdExp.username)
            put("encPassword", encrypt(sdExp.password) ?: "")
            put("encHost", encrypt(sdExp.host) ?: "")
            put("encHostSlowDns", encrypt(sdExp.hostSlowDns) ?: "")
            put("encPubKey", encrypt(sdExp.pubKey) ?: "")
            put("portsOpenSsh", sdExp.portsOpenSsh)
            put("portsDns", sdExp.portsDns)
            put("portSshUdp", sdExp.portSshUdp)
            put("portsDropbear", sdExp.portsDropbear)
            put("portsSshWs", sdExp.portsSshWs)
            put("portsSshSslWs", sdExp.portsSshSslWs)
            put("portSslTls", sdExp.portSslTls)
            put("portsBadVpnUdp", sdExp.portsBadVpnUdp)
            put("encPayloadWss", encrypt(sdExp.payloadWss) ?: "")
            put("allowInsecure", sdExp.allowInsecure)
            put("lastWinningCandidateKey", sdExp.lastWinningCandidateKey)
            put("lastWinningFingerprint", sdExp.lastWinningFingerprint)
        }
        val json = JSONObject().apply {
            put("accessProtocol", settings.accessProtocol.name)
            put("byeDpiPreset", settings.byeDpiConfig.preset.name)
            put("byeDpiCustomArgs", settings.byeDpiConfig.customArgs)
            put("injectionMode", tc.injectionMode.name)
            put("sshHost", tc.sshHost)
            put("sshPort", tc.sshPort.coerceIn(1, 65535))
            put("sshUsername", tc.sshUsername)
            put("encSshPassword", encrypt(tc.sshPassword) ?: "")
            put("encSshPrivateKeyPem", encrypt(tc.sshPrivateKeyPem) ?: "")
            put("encSshKeyPassphrase", encrypt(tc.sshKeyPassphrase) ?: "")
            put("encProxyTcpHostPort", encrypt(tc.proxyTcpHostPort) ?: "")
            put("encBugHost", encrypt(tc.bugHost) ?: "")
            put("useTlsWrap", tc.useTlsWrap)
            put("allowInsecure", tc.allowInsecure)
            put("encPayload", encrypt(tc.payload) ?: "")
            put("udpgwPrimaryPort", tc.udpgwPrimaryPort.coerceIn(1, 65535))
            put("udpgwFallbackPort", tc.udpgwFallbackPort.coerceIn(1, 65535))
            put("slowDnsMode", settings.slowDnsMode.name)
            put("dnsttDomain", sd.nameserverDomain)
            put("dnsttResolverIp", sd.resolverIp)
            put("encDnsttPublicKeyHex", encrypt(sd.publicKeyHex) ?: "")
            put("slowDnsExperimental", slowDnsExpObj)
            put("xrayProfiles", xrayJsonArray)
            put("selectedXrayProfileId", settings.selectedXrayProfileId ?: "")
        }
        prefs.edit { putString(KEY_MIRAGE_SETTINGS_JSON, json.toString()) }
    }

    private fun readBootCount(context: Context): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            }.getOrDefault(-1)
        } else {
            -1
        }
    }

    fun isBridgeUnsupportedForCurrentEnv(context: Context): Boolean {
        val storedVersion = prefs.getLong(KEY_BRIDGE_UNSUPPORTED_VERSION, -1L)
        if (storedVersion != BuildConfig.VERSION_CODE.toLong()) return false
        val currentBoot = readBootCount(context)
        val storedBoot = prefs.getInt(KEY_BRIDGE_UNSUPPORTED_BOOT_COUNT, -1)
        return currentBoot < 0 || storedBoot == currentBoot
    }

    fun markBridgeUnsupported(context: Context) {
        val boot = readBootCount(context)
        prefs.edit {
            putLong(KEY_BRIDGE_UNSUPPORTED_VERSION, BuildConfig.VERSION_CODE.toLong())
            putInt(KEY_BRIDGE_UNSUPPORTED_BOOT_COUNT, boot)
        }
    }

    fun clearBridgeUnsupported() {
        prefs.edit {
            remove(KEY_BRIDGE_UNSUPPORTED_VERSION)
            remove(KEY_BRIDGE_UNSUPPORTED_BOOT_COUNT)
        }
    }

    fun getLastGoodProtocol(targetKey: String): VpnProtocol? {
        if (targetKey.isBlank()) return null
        val raw = prefs.getString(KEY_LAST_GOOD_PROTOCOLS_JSON, null) ?: return null
        val name = runCatching { JSONObject(raw).optString(targetKey, "") }.getOrNull()
        if (name.isNullOrBlank()) return null
        return runCatching { VpnProtocol.valueOf(name) }.getOrNull()
    }

    @Synchronized
    fun saveLastGoodProtocol(targetKey: String, protocol: VpnProtocol) {
        if (targetKey.isBlank() || protocol == VpnProtocol.SMART) return
        val raw = prefs.getString(KEY_LAST_GOOD_PROTOCOLS_JSON, null)
        val obj = runCatching { if (raw.isNullOrBlank()) JSONObject() else JSONObject(raw) }
            .getOrDefault(JSONObject())
        if (obj.optString(targetKey) == protocol.name) return
        obj.put(targetKey, protocol.name)
        // Bound stored map to 64 recent entries
        while (obj.length() > 64) {
            val firstKey = obj.keys().next()
            obj.remove(firstKey)
        }
        prefs.edit { putString(KEY_LAST_GOOD_PROTOCOLS_JSON, obj.toString()) }
    }

    fun getDesiredSessionMode(): DesiredVpnSession {
        val raw = prefs.getString(KEY_DESIRED_SESSION_MODE, null) ?: return DesiredVpnSession.NONE
        return runCatching { DesiredVpnSession.valueOf(raw) }.getOrDefault(DesiredVpnSession.NONE)
    }

    fun setDesiredSessionMode(mode: DesiredVpnSession) {
        prefs.edit {
            putString(KEY_DESIRED_SESSION_MODE, mode.name)
            if (mode == DesiredVpnSession.NONE) {
                remove(KEY_DESIRED_SESSION_BOOT_COUNT)
            } else {
                putInt(KEY_DESIRED_SESSION_BOOT_COUNT, readBootCount(appContext))
            }
        }
    }

    fun isDesiredSessionFromCurrentBoot(): Boolean {
        if (getDesiredSessionMode() == DesiredVpnSession.NONE) return false
        val currentBoot = readBootCount(appContext)
        val savedBoot = prefs.getInt(KEY_DESIRED_SESSION_BOOT_COUNT, -1)
        return currentBoot < 0 || savedBoot < 0 || savedBoot == currentBoot
    }

    fun getProfiles(): List<WireGuardProfile> {
        val raw = prefs.getString(KEY_PROFILES_JSON, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val list = mutableListOf<WireGuardProfile>()
            var needsMigration = false
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val encPrivateKey = obj.optString("encPrivateKey", "")
                val privateKey = if (encPrivateKey.isNotEmpty()) {
                    decrypt(encPrivateKey) ?: continue
                } else {
                    val plain = obj.optString("privateKey", "")
                    if (plain.isEmpty()) continue
                    needsMigration = true
                    plain
                }

                val encPublicKey = obj.optString("encPublicKey", "")
                val publicKey = if (encPublicKey.isNotEmpty()) {
                    decrypt(encPublicKey) ?: continue
                } else {
                    val plain = obj.optString("publicKey", "")
                    if (plain.isEmpty()) continue
                    needsMigration = true
                    plain
                }

                val encEndpoint = obj.optString("encEndpoint", "")
                val endpoint = if (encEndpoint.isNotEmpty()) {
                    decrypt(encEndpoint) ?: continue
                } else {
                    val plain = obj.optString("endpoint", "")
                    if (plain.isEmpty()) continue
                    needsMigration = true
                    plain
                }

                list.add(
                    WireGuardProfile(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        fileName = obj.getString("fileName"),
                        interfaceAddress = obj.getString("interfaceAddress"),
                        privateKey = privateKey,
                        publicKey = publicKey,
                        endpoint = endpoint,
                        dns = obj.optString("dns", "").ifEmpty { null },
                        allowedIPs = obj.optString("allowedIPs", "0.0.0.0/0, ::/0"),
                        importedAt = obj.optLong("importedAt", System.currentTimeMillis())
                    )
                )
            }
            if (needsMigration && list.isNotEmpty()) {
                persistProfiles(list)
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveProfile(profile: WireGuardProfile) {
        val current = getProfiles().filter { it.id != profile.id }.toMutableList()
        current.add(profile)
        persistProfiles(current)
    }

    fun deleteProfile(profileId: String) {
        val current = getProfiles().filter { it.id != profileId }
        persistProfiles(current)
        val s = getSettings()
        if (s.selectedProfileId == profileId) {
            saveSettings(s.copy(selectedProfileId = null))
        }
    }

    private fun persistProfiles(profiles: List<WireGuardProfile>) {
        val array = JSONArray().apply {
            profiles.forEach { p ->
                val encPrivateKey = encrypt(p.privateKey)
                    ?: throw IllegalStateException("Failed to encrypt WireGuard private key")
                val encPublicKey = encrypt(p.publicKey)
                    ?: throw IllegalStateException("Failed to encrypt WireGuard public key")
                val encEndpoint = encrypt(p.endpoint)
                    ?: throw IllegalStateException("Failed to encrypt WireGuard endpoint")
                put(
                    JSONObject().apply {
                        put("id", p.id)
                        put("name", p.name)
                        put("fileName", p.fileName)
                        put("interfaceAddress", p.interfaceAddress)
                        put("encPrivateKey", encPrivateKey)
                        put("encPublicKey", encPublicKey)
                        put("encEndpoint", encEndpoint)
                        put("dns", p.dns ?: "")
                        put("allowedIPs", p.allowedIPs)
                        put("importedAt", p.importedAt)
                    }
                )
            }
        }
        prefs.edit { putString(KEY_PROFILES_JSON, array.toString()) }
    }
}
