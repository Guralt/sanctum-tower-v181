package com.sanctum.tower.app

import android.os.Build
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.HailApp.Companion.app
import com.sanctum.tower.R
import com.sanctum.tower.terminal.ssh.SshAuthType
import com.sanctum.tower.terminal.ssh.SshProfile
import com.sanctum.tower.utils.HFiles
import com.sanctum.tower.utils.HPackages
import org.json.JSONArray
import org.json.JSONObject

object HailData {
    const val VERSION = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    private const val KEY_ID = "id"
    const val KEY_TAG = "tag"
    private const val KEY_TAGS = "tags"
    private const val KEY_PINNED = "pinned"
    private const val KEY_WHITELISTED = "whitelisted"
    const val ONE_CLICK_WHITELIST = "one_click_whitelist"
    const val KEY_PACKAGE = "package"
    const val KEY_FROZEN = "frozen"
    private const val SORT_BY = "sort_by"
    const val SORT_NAME = "name"
    const val SORT_INSTALL = "install"
    const val SORT_UPDATE = "update"
    const val FILTER_USER_APPS = "filter_user_apps"
    const val FILTER_SYSTEM_APPS = "filter_system_apps"
    const val FILTER_FROZEN_APPS = "filter_frozen_apps"
    const val FILTER_UNFROZEN_APPS = "filter_unfrozen_apps"
    const val OWNER = "owner_"
    const val DHIZUKU = "dhizuku_"
    const val SU = "su_"
    const val JAILBREAK = "jailbreak_"
    const val SHIZUKU = "shizuku_"
    const val ISLAND = "island_"
    const val PRIVAPP = "privapp_"
    const val STOP = "stop"
    const val DISABLE = "disable"
    const val HIDE = "hide"
    const val SUSPEND = "suspend"
    const val WORKING_MODE = "working_mode"
    const val MODE_DEFAULT = "default"
    const val MODE_SHIZUKU_STOP = SHIZUKU + STOP
    const val MODE_SHIZUKU_DISABLE = SHIZUKU + DISABLE
    const val MODE_SHIZUKU_HIDE = SHIZUKU + HIDE
    const val MODE_SHIZUKU_SUSPEND = SHIZUKU + SUSPEND
    const val MODE_SU_STOP = SU + STOP
    const val MODE_SU_DISABLE = SU + DISABLE
    const val MODE_SU_HIDE = SU + HIDE
    const val MODE_SU_SUSPEND = SU + SUSPEND
    const val MODE_JAILBREAK_DISABLE = JAILBREAK + DISABLE
    const val MODE_DHIZUKU_HIDE = DHIZUKU + HIDE
    const val MODE_DHIZUKU_SUSPEND = DHIZUKU + SUSPEND
    const val MODE_OWNER_HIDE = OWNER + HIDE
    const val MODE_OWNER_SUSPEND = OWNER + SUSPEND
    const val MODE_ISLAND_HIDE = ISLAND + HIDE
    const val MODE_ISLAND_SUSPEND = ISLAND + SUSPEND
    const val MODE_PRIVAPP_STOP = PRIVAPP + STOP
    const val MODE_PRIVAPP_DISABLE = PRIVAPP + DISABLE
    val WORKING_MODE_VALUES = listOf(
        MODE_DEFAULT,
        MODE_SHIZUKU_STOP,
        MODE_SHIZUKU_DISABLE,
        MODE_SHIZUKU_HIDE,
        MODE_SHIZUKU_SUSPEND,
        MODE_SU_STOP,
        MODE_SU_DISABLE,
        MODE_SU_HIDE,
        MODE_SU_SUSPEND,
        MODE_JAILBREAK_DISABLE,
        MODE_DHIZUKU_HIDE,
        MODE_DHIZUKU_SUSPEND,
        MODE_OWNER_HIDE,
        MODE_OWNER_SUSPEND,
        MODE_ISLAND_HIDE,
        MODE_ISLAND_SUSPEND,
        MODE_PRIVAPP_STOP,
        MODE_PRIVAPP_DISABLE
    )
    const val BIOMETRIC_LOGIN = "biometric_login"
    const val FULLSCREEN = "fullscreen"
    const val APP_THEME = "app_theme"
    const val FOLLOW_SYSTEM = "follow_system"
    const val THEME_LIGHT = "theme_light"
    const val THEME_DARK = "theme_dark"
    val APP_THEME_VALUES = listOf(FOLLOW_SYSTEM, THEME_LIGHT, THEME_DARK)
    const val ICON_PACK = "icon_pack"
    const val GRAYSCALE_ICON = "grayscale_icon"
    const val COMPACT_ICON = "compact_icon"
    const val SYNTHESIZE_ADAPTIVE_ICONS = "synthesize_adaptive_icons"
    const val HOME_FONT_SIZE = "home_font_size_f"
    const val FUZZY_SEARCH = "fuzzy_search"
    const val NINE_KEY_SEARCH = "nine_key"
    const val TILE_ACTION = "tile_action"
    const val ACTION_NONE = "none"
    const val ACTION_FREEZE_ALL = "freeze_all"
    const val ACTION_UNFREEZE_ALL = "unfreeze_all"
    const val ACTION_FREEZE_NON_WHITELISTED = "freeze_non_whitelisted"
    const val ACTION_LOCK = "lock"
    const val ACTION_LOCK_FREEZE = "lock_freeze"
    val TILE_ACTION_VALUES =
        listOf(
            AUTO_FREEZE_AFTER_LOCK,
            ACTION_FREEZE_ALL,
            ACTION_UNFREEZE_ALL,
            ACTION_FREEZE_NON_WHITELISTED,
            ACTION_LOCK,
            ACTION_LOCK_FREEZE
        )
    const val AUTO_FREEZE_AFTER_LOCK = "auto_freeze_after_lock"
    const val AUTO_FREEZE_DELAY = "auto_freeze_delay_f"
    const val SKIP_WHILE_CHARGING = "skip_while_charging"
    const val SKIP_FOREGROUND_APP = "skip_foreground_app"
    const val SKIP_NOTIFYING_APP = "skip_notifying_app"
    const val AUTO_REAPPLY_RULES = "auto_reapply_rules"
    const val DYNAMIC_SHORTCUT_ACTION = "dynamic_shortcut_action"
    val DYNAMIC_SHORTCUT_ACTIONS = listOf(
        ACTION_NONE,
        ACTION_FREEZE_ALL,
        ACTION_UNFREEZE_ALL,
        ACTION_FREEZE_NON_WHITELISTED,
        ACTION_LOCK,
        ACTION_LOCK_FREEZE
    )

    private val sp = PreferenceManager.getDefaultSharedPreferences(app)
    val sortBy get() = sp.getString(SORT_BY, SORT_NAME)
    val filterUserApps get() = sp.getBoolean(FILTER_USER_APPS, true)
    val filterSystemApps get() = sp.getBoolean(FILTER_SYSTEM_APPS, false)
    val filterFrozenApps get() = sp.getBoolean(FILTER_FROZEN_APPS, true)
    val filterUnfrozenApps get() = sp.getBoolean(FILTER_UNFROZEN_APPS, true)
    val workingMode get() = sp.getString(WORKING_MODE, MODE_DEFAULT)!!
    val biometricLogin get() = sp.getBoolean(BIOMETRIC_LOGIN, false)
    val fullscreen get() = sp.getBoolean(FULLSCREEN, true)
    val appTheme get() = sp.getString(APP_THEME, FOLLOW_SYSTEM)!!
    val iconPack get() = sp.getString(ICON_PACK, ACTION_NONE)!!
    val grayscaleIcon get() = sp.getBoolean(GRAYSCALE_ICON, true)
    val compactIcon get() = sp.getBoolean(COMPACT_ICON, false)
    val synthesizeAdaptiveIcons get() = sp.getBoolean(SYNTHESIZE_ADAPTIVE_ICONS, false)
    val homeFontSize get() = sp.getFloat(HOME_FONT_SIZE, 14f)
    val fuzzySearch get() = sp.getBoolean(FUZZY_SEARCH, false)
    val nineKeySearch get() = sp.getBoolean(NINE_KEY_SEARCH, false)
    val tileAction get() = sp.getString(TILE_ACTION, AUTO_FREEZE_AFTER_LOCK)!!
    var autoFreezeAfterLock
        get() = sp.getBoolean(AUTO_FREEZE_AFTER_LOCK, false)
        set(value) = sp.edit { putBoolean(AUTO_FREEZE_AFTER_LOCK, value) }
    val autoFreezeDelay get() = sp.getFloat(AUTO_FREEZE_DELAY, 0f).toLong()
    val skipWhileCharging get() = sp.getBoolean(SKIP_WHILE_CHARGING, false)
    val skipForegroundApp get() = sp.getBoolean(SKIP_FOREGROUND_APP, false)
    val skipNotifyingApp get() = sp.getBoolean(SKIP_NOTIFYING_APP, false)
    val autoReapplyRules get() = sp.getBoolean(AUTO_REAPPLY_RULES, false)
    val dynamicShortcutAction get() = sp.getString(DYNAMIC_SHORTCUT_ACTION, ACTION_NONE)!!

    const val BROWSER_SEARCH_ENGINE = "browser_search_engine"
    const val SEARCH_ENGINE_DUCKDUCKGO = "duckduckgo"
    const val SEARCH_ENGINE_GOOGLE = "google"
    const val SEARCH_ENGINE_BING = "bing"
    const val SEARCH_ENGINE_BRAVE = "brave"
    val BROWSER_SEARCH_ENGINES = listOf(
        SEARCH_ENGINE_DUCKDUCKGO,
        SEARCH_ENGINE_GOOGLE,
        SEARCH_ENGINE_BING,
        SEARCH_ENGINE_BRAVE
    )
    const val BROWSER_DESKTOP_MODE = "browser_desktop_mode"
    const val BROWSER_JAVASCRIPT_ENABLED = "browser_javascript_enabled"
    const val BROWSER_LOAD_IMAGES = "browser_load_images"
    const val BROWSER_COOKIE_MODE = "browser_cookie_mode"
    const val COOKIE_MODE_ACCEPT_ALL = "accept_all"
    const val COOKIE_MODE_BLOCK_THIRD_PARTY = "block_third_party"
    const val COOKIE_MODE_BLOCK_ALL = "block_all"
    val BROWSER_COOKIE_MODES = listOf(
        COOKIE_MODE_ACCEPT_ALL,
        COOKIE_MODE_BLOCK_THIRD_PARTY,
        COOKIE_MODE_BLOCK_ALL
    )
    const val BROWSER_DOM_STORAGE = "browser_dom_storage"
    const val BROWSER_DARKEN_PAGES = "browser_darken_pages"
    const val DARKEN_FOLLOW_THEME = "follow_theme"
    const val DARKEN_ALWAYS_DARK = "always_dark"
    const val DARKEN_OFF = "off"
    val BROWSER_DARKEN_MODES = listOf(
        DARKEN_FOLLOW_THEME,
        DARKEN_ALWAYS_DARK,
        DARKEN_OFF
    )
    const val BROWSER_TEXT_ZOOM = "browser_text_zoom"
    const val BROWSER_LOCATION_MODE = "browser_location_mode"
    const val BROWSER_CAMERA_MODE = "browser_camera_mode"
    const val BROWSER_MICROPHONE_MODE = "browser_microphone_mode"
    const val PERM_ALLOW = "allow"
    const val PERM_ASK = "ask"
    const val PERM_BLOCK = "block"
    val BROWSER_PERMISSION_MODES = listOf(PERM_ALLOW, PERM_ASK, PERM_BLOCK)
    const val BROWSER_POPUPS_ENABLED = "browser_popups_enabled"
    const val BROWSER_AUTOPLAY_ENABLED = "browser_autoplay_enabled"
    const val BROWSER_ADDRESS_BAR_POSITION = "browser_address_bar_position"
    const val ADDRESS_BAR_TOP = "top"
    const val ADDRESS_BAR_BOTTOM = "bottom"
    val BROWSER_ADDRESS_BAR_POSITIONS = listOf(ADDRESS_BAR_TOP, ADDRESS_BAR_BOTTOM)

    const val BROWSER_SITE_PREFIX = "browser_site_"
    const val SITE_SETTING_JAVASCRIPT = "javascript"
    const val SITE_SETTING_LOAD_IMAGES = "load_images"
    const val SITE_SETTING_COOKIE_MODE = "cookie_mode"
    const val SITE_SETTING_DOM_STORAGE = "dom_storage"
    const val SITE_SETTING_DARKEN_PAGES = "darken_pages"
    const val SITE_SETTING_TEXT_ZOOM = "text_zoom"
    const val SITE_SETTING_DESKTOP_MODE = "desktop_mode"
    const val SITE_SETTING_LOCATION = "location"
    const val SITE_SETTING_CAMERA = "camera"
    const val SITE_SETTING_MICROPHONE = "microphone"
    const val SITE_SETTING_POPUPS = "popups"
    const val SITE_SETTING_AUTOPLAY = "autoplay"
    val SITE_SETTING_SUFFIXES = listOf(
        SITE_SETTING_JAVASCRIPT,
        SITE_SETTING_LOAD_IMAGES,
        SITE_SETTING_COOKIE_MODE,
        SITE_SETTING_DOM_STORAGE,
        SITE_SETTING_DARKEN_PAGES,
        SITE_SETTING_TEXT_ZOOM,
        SITE_SETTING_DESKTOP_MODE,
        SITE_SETTING_LOCATION,
        SITE_SETTING_CAMERA,
        SITE_SETTING_MICROPHONE,
        SITE_SETTING_POPUPS,
        SITE_SETTING_AUTOPLAY
    )

    var browserSearchEngine
        get() = sp.getString(BROWSER_SEARCH_ENGINE, SEARCH_ENGINE_DUCKDUCKGO) ?: SEARCH_ENGINE_DUCKDUCKGO
        set(value) = sp.edit { putString(BROWSER_SEARCH_ENGINE, value) }

    var browserDesktopMode
        get() = sp.getBoolean(BROWSER_DESKTOP_MODE, false)
        set(value) = sp.edit { putBoolean(BROWSER_DESKTOP_MODE, value) }

    var browserJavascriptEnabled
        get() = sp.getBoolean(BROWSER_JAVASCRIPT_ENABLED, true)
        set(value) = sp.edit { putBoolean(BROWSER_JAVASCRIPT_ENABLED, value) }

    var browserLoadImages
        get() = sp.getBoolean(BROWSER_LOAD_IMAGES, true)
        set(value) = sp.edit { putBoolean(BROWSER_LOAD_IMAGES, value) }

    var browserCookieMode
        get() = sp.getString(BROWSER_COOKIE_MODE, COOKIE_MODE_ACCEPT_ALL)
            ?.takeIf { it in BROWSER_COOKIE_MODES }
            ?: COOKIE_MODE_ACCEPT_ALL
        set(value) = sp.edit { putString(BROWSER_COOKIE_MODE, value) }

    var browserDomStorage
        get() = sp.getBoolean(BROWSER_DOM_STORAGE, true)
        set(value) = sp.edit { putBoolean(BROWSER_DOM_STORAGE, value) }

    var browserDarkenPages
        get() = sp.getString(BROWSER_DARKEN_PAGES, DARKEN_FOLLOW_THEME)
            ?.takeIf { it in BROWSER_DARKEN_MODES }
            ?: DARKEN_FOLLOW_THEME
        set(value) = sp.edit { putString(BROWSER_DARKEN_PAGES, value) }

    var browserTextZoom
        get() = sp.getInt(BROWSER_TEXT_ZOOM, 100).coerceIn(50, 200)
        set(value) = sp.edit { putInt(BROWSER_TEXT_ZOOM, value.coerceIn(50, 200)) }

    var browserLocationMode
        get() = sp.getString(BROWSER_LOCATION_MODE, PERM_ASK)
            ?.takeIf { it in BROWSER_PERMISSION_MODES }
            ?: PERM_ASK
        set(value) = sp.edit { putString(BROWSER_LOCATION_MODE, value) }

    var browserCameraMode
        get() = sp.getString(BROWSER_CAMERA_MODE, PERM_ASK)
            ?.takeIf { it in BROWSER_PERMISSION_MODES }
            ?: PERM_ASK
        set(value) = sp.edit { putString(BROWSER_CAMERA_MODE, value) }

    var browserMicrophoneMode
        get() = sp.getString(BROWSER_MICROPHONE_MODE, PERM_ASK)
            ?.takeIf { it in BROWSER_PERMISSION_MODES }
            ?: PERM_ASK
        set(value) = sp.edit { putString(BROWSER_MICROPHONE_MODE, value) }

    var browserPopupsEnabled
        get() = sp.getBoolean(BROWSER_POPUPS_ENABLED, false)
        set(value) = sp.edit { putBoolean(BROWSER_POPUPS_ENABLED, value) }

    var browserAutoplayEnabled
        get() = sp.getBoolean(BROWSER_AUTOPLAY_ENABLED, false)
        set(value) = sp.edit { putBoolean(BROWSER_AUTOPLAY_ENABLED, value) }

    var browserAddressBarPosition
        get() = sp.getString(BROWSER_ADDRESS_BAR_POSITION, ADDRESS_BAR_BOTTOM)
            ?.takeIf { it in BROWSER_ADDRESS_BAR_POSITIONS }
            ?: ADDRESS_BAR_BOTTOM
        set(value) = sp.edit { putString(BROWSER_ADDRESS_BAR_POSITION, value) }

    const val NEURAL_TRANSFER_ALIAS = "neural_transfer_alias"
    const val NEURAL_TRANSFER_QUICK_SAVE = "neural_transfer_quick_save"

    var neuralTransferAlias: String
        get() = sp.getString(NEURAL_TRANSFER_ALIAS, null)?.takeIf { it.isNotBlank() } ?: Build.MODEL
        set(value) = sp.edit { putString(NEURAL_TRANSFER_ALIAS, value.trim().ifEmpty { Build.MODEL }) }

    var neuralTransferQuickSave: Boolean
        get() = sp.getBoolean(NEURAL_TRANSFER_QUICK_SAVE, false)
        set(value) = sp.edit { putBoolean(NEURAL_TRANSFER_QUICK_SAVE, value) }

    fun sitePrefKey(host: String, setting: String): String = "$BROWSER_SITE_PREFIX${host}_$setting"

    fun getSiteBooleanOverride(host: String, setting: String): Boolean? {
        val key = sitePrefKey(host, setting)
        return if (sp.contains(key)) sp.getBoolean(key, false) else null
    }

    fun setSiteBooleanOverride(host: String, setting: String, value: Boolean?) {
        val key = sitePrefKey(host, setting)
        sp.edit {
            if (value == null) remove(key) else putBoolean(key, value)
        }
    }

    fun getSiteStringOverride(host: String, setting: String): String? {
        val key = sitePrefKey(host, setting)
        return if (sp.contains(key)) sp.getString(key, null) else null
    }

    fun setSiteStringOverride(host: String, setting: String, value: String?) {
        val key = sitePrefKey(host, setting)
        sp.edit {
            if (value == null) remove(key) else putString(key, value)
        }
    }

    fun getSiteIntOverride(host: String, setting: String): Int? {
        val key = sitePrefKey(host, setting)
        return if (sp.contains(key)) sp.getInt(key, 100) else null
    }

    fun setSiteIntOverride(host: String, setting: String, value: Int?) {
        val key = sitePrefKey(host, setting)
        sp.edit {
            if (value == null) remove(key) else putInt(key, value.coerceIn(50, 200))
        }
    }

    fun hasAnySiteOverride(host: String): Boolean =
        SITE_SETTING_SUFFIXES.any { sp.contains(sitePrefKey(host, it)) }

    fun clearSiteOverrides(host: String) {
        sp.edit {
            SITE_SETTING_SUFFIXES.forEach { remove(sitePrefKey(host, it)) }
        }
    }

    fun getBrowserHostsWithOverrides(): List<String> {
        val hosts = linkedSetOf<String>()
        for (key in sp.all.keys) {
            if (!key.startsWith(BROWSER_SITE_PREFIX)) continue
            val rest = key.removePrefix(BROWSER_SITE_PREFIX)
            val matchedSuffix = SITE_SETTING_SUFFIXES.firstOrNull { rest.endsWith("_$it") } ?: continue
            val host = rest.removeSuffix("_$matchedSuffix")
            if (host.isNotBlank()) hosts.add(host)
        }
        return hosts.sorted()
    }

    fun getSearchUrl(query: String, engine: String = browserSearchEngine): String {
        val encoded = android.net.Uri.encode(query)
        return when (engine) {
            SEARCH_ENGINE_GOOGLE -> "https://www.google.com/search?q=$encoded"
            SEARCH_ENGINE_BING -> "https://www.bing.com/search?q=$encoded"
            SEARCH_ENGINE_BRAVE -> "https://search.brave.com/search?q=$encoded"
            else -> "https://duckduckgo.com/?q=$encoded"
        }
    }

    const val SSH_PROFILES = "ssh_profiles"

    fun getSshProfiles(): List<SshProfile> {
        val raw = sp.getString(SSH_PROFILES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    val host = obj.optString("host").trim()
                    val username = obj.optString("username").trim()
                    if (id.isEmpty() || name.isEmpty() || host.isEmpty() || username.isEmpty()) continue
                    val port = obj.optInt("port", SshProfile.DEFAULT_SSH_PORT)
                        .takeIf { it in 1..65535 } ?: SshProfile.DEFAULT_SSH_PORT
                    val authType = runCatching {
                        SshAuthType.valueOf(obj.optString("authType", SshAuthType.PASSWORD.name))
                    }.getOrDefault(SshAuthType.PASSWORD)
                    val savePassword = authType == SshAuthType.PASSWORD && obj.optBoolean("savePassword", false)
                    val password = if (savePassword) {
                        obj.optString("password").takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                    val keyFileName = if (authType == SshAuthType.KEY) {
                        obj.optString("keyFileName").trim().takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                    add(
                        SshProfile(
                            id = id,
                            name = name,
                            host = host,
                            port = port,
                            username = username,
                            authType = authType,
                            savePassword = savePassword,
                            password = password,
                            keyFileName = keyFileName
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveSshProfiles(profiles: List<SshProfile>) {
        val arr = JSONArray()
        profiles.forEach { profile ->
            val savePwd = profile.authType == SshAuthType.PASSWORD && profile.savePassword
            val obj = JSONObject()
                .put("id", profile.id)
                .put("name", profile.name)
                .put("host", profile.host)
                .put("port", profile.port.coerceIn(1, 65535))
                .put("username", profile.username)
                .put("authType", profile.authType.name)
                .put("savePassword", savePwd)
            if (savePwd && !profile.password.isNullOrEmpty()) {
                obj.put("password", profile.password)
            }
            if (profile.authType == SshAuthType.KEY && !profile.keyFileName.isNullOrBlank()) {
                obj.put("keyFileName", profile.keyFileName)
            }
            arr.put(obj)
        }
        sp.edit { putString(SSH_PROFILES, arr.toString()) }
    }

    fun upsertSshProfile(profile: SshProfile): List<SshProfile> {
        val current = getSshProfiles().toMutableList()
        val existingIdx = current.indexOfFirst { it.id == profile.id }
        if (existingIdx >= 0) {
            current[existingIdx] = profile
        } else {
            current.add(profile)
        }
        saveSshProfiles(current)
        return current
    }

    fun deleteSshProfile(profileId: String): List<SshProfile> {
        val updated = getSshProfiles().filterNot { it.id == profileId }
        saveSshProfiles(updated)
        return updated
    }

    private val dir = "${app.filesDir.path}/v1"
    private val appsPath = "$dir/apps.json"
    private val tagsPath = "$dir/tags.json"

    val checkedList: MutableList<AppInfo> by lazy {
        mutableListOf<AppInfo>().apply {
            runCatching {
                val json = JSONArray(HFiles.read(appsPath))
                for (i in 0 until json.length()) {
                    add(with(json.getJSONObject(i)) {
                        AppInfo(
                            packageName = getString(KEY_PACKAGE),
                            pinned = optBoolean(KEY_PINNED),
                            whitelisted = optBoolean(KEY_WHITELISTED),
                            tagIdList = optJSONArray(KEY_TAGS)?.let {
                                MutableList(it.length()) { index -> it.getInt(index) }
                            } ?: mutableListOf(optInt(KEY_TAG))
                        )
                    })
                }
            }
        }
    }

    fun isChecked(packageName: String): Boolean = checkedList.any { it.packageName == packageName }

    fun addCheckedApp(packageName: String, tagId: Int = 0, saveApps: Boolean = true) {
        checkedList.add(AppInfo(packageName, tagIdList = mutableListOf(tagId)))
        if (saveApps) saveApps()
    }

    fun removeCheckedApp(packageName: String, saveApps: Boolean = true) {
        checkedList.removeAll { it.packageName == packageName }
        if (saveApps) saveApps()
    }

    fun pruneGoneCheckedApps(): Boolean {
        val removed = checkedList.removeAll { HPackages.isPackageTrulyGone(it.packageName) }
        if (removed) saveApps()
        return removed
    }

    fun saveApps() {
        if (!HFiles.exists(dir)) HFiles.createDirectories(dir)
        HFiles.write(appsPath, JSONArray().run {
            checkedList.forEach {
                put(
                    JSONObject()
                        .put(KEY_PACKAGE, it.packageName)
                        .put(KEY_PINNED, it.pinned)
                        .put(KEY_WHITELISTED, it.whitelisted)
                        .put(KEY_TAGS, JSONArray(it.tagIdList))
                )
            }
            toString()
        })
    }

    val tags: MutableList<Pair<String, Int>> by lazy {
        mutableListOf<Pair<String, Int>>().apply {
            runCatching {
                val json = JSONArray(HFiles.read(tagsPath))
                for (i in 0 until json.length()) {
                    add(with(json.getJSONObject(i)) { getString(KEY_TAG) to getInt(KEY_ID) })
                }
            }.onFailure {
                add(app.getString(R.string.label_default) to 0)
            }
        }
    }

    fun saveTags() {
        if (!HFiles.exists(dir)) HFiles.createDirectories(dir)
        HFiles.write(tagsPath, JSONArray().run {
            tags.forEach {
                put(JSONObject().put(KEY_TAG, it.first).put(KEY_ID, it.second))
            }
            toString()
        })
    }

    fun changeAppsSort(sort: String) = sp.edit { putString(SORT_BY, sort) }

    fun changeAppsFilter(filter: String, enabled: Boolean) = sp.edit { putBoolean(filter, enabled) }

    fun getWhitelistedPackages(): Set<String> {
        val result = HashSet<String>(sp.getStringSet(ONE_CLICK_WHITELIST, emptySet()).orEmpty())
        checkedList.forEach { info ->
            if (info.whitelisted) result.add(info.packageName)
        }
        return result
    }

    fun isWhitelisted(packageName: String): Boolean =
        sp.getStringSet(ONE_CLICK_WHITELIST, emptySet()).orEmpty().contains(packageName) ||
            checkedList.any { it.packageName == packageName && it.whitelisted }

    fun setWhitelisted(packageName: String, whitelisted: Boolean) {
        val updated = HashSet<String>(sp.getStringSet(ONE_CLICK_WHITELIST, emptySet()).orEmpty())
        val changedSp = if (whitelisted) updated.add(packageName) else updated.remove(packageName)
        if (changedSp) {
            sp.edit { putStringSet(ONE_CLICK_WHITELIST, updated) }
        }
        var changedChecked = false
        checkedList.forEach { info ->
            if (info.packageName == packageName && info.whitelisted != whitelisted) {
                info.whitelisted = whitelisted
                changedChecked = true
            }
        }
        if (changedChecked) {
            saveApps()
        }
    }
}