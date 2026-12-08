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
import com.sanctum.tower.vpn.model.SlowDnsPreviewConfig
import com.sanctum.tower.vpn.model.SplitTunnelMode
import com.sanctum.tower.vpn.model.TunnelCoreConfig
import com.sanctum.tower.vpn.model.VpnProtocol
import com.sanctum.tower.vpn.model.VpnSettings
import com.sanctum.tower.vpn.model.WireGuardProfile
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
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
                    payload = payload,
                    udpgwPrimaryPort = json.optInt("udpgwPrimaryPort", TunnelCoreConfig.DEFAULT_UDPGW_PRIMARY_PORT)
                        .coerceIn(1, 65535),
                    udpgwFallbackPort = json.optInt("udpgwFallbackPort", TunnelCoreConfig.DEFAULT_UDPGW_FALLBACK_PORT)
                        .coerceIn(1, 65535)
                ),
                slowDnsPreviewConfig = SlowDnsPreviewConfig(
                    nameserverDomain = json.optString("dnsttDomain", ""),
                    resolverIp = json.optString("dnsttResolverIp", "1.1.1.1").ifBlank { "1.1.1.1" },
                    publicKeyHex = dnsttPubKey
                )
            )
        } catch (_: Exception) {
            MirageSettings()
        }
    }

    fun saveMirageSettings(settings: MirageSettings) {
        val tc = settings.tunnelCoreConfig
        val sd = settings.slowDnsPreviewConfig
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
            put("encPayload", encrypt(tc.payload) ?: "")
            put("udpgwPrimaryPort", tc.udpgwPrimaryPort.coerceIn(1, 65535))
            put("udpgwFallbackPort", tc.udpgwFallbackPort.coerceIn(1, 65535))
            put("dnsttDomain", sd.nameserverDomain)
            put("dnsttResolverIp", sd.resolverIp)
            put("encDnsttPublicKeyHex", encrypt(sd.publicKeyHex) ?: "")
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
