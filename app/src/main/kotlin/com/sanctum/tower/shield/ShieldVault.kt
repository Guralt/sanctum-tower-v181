package com.sanctum.tower.shield

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

class ShieldVault private constructor(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "sanctum_mirage_shield"
        private const val KEY_MODE = "shield_mode"
        private const val KEY_LAST_ACTIVE_MODE = "shield_last_active_mode"
        private const val KEY_UPDATE_INTERVAL_DAYS = "shield_update_interval_days"
        private const val KEY_SCHEDULED_INTERVAL_DAYS = "shield_scheduled_interval_days"
        private const val KEY_TOTAL_BLOCKED = "shield_total_blocked"
        private const val KEY_TODAY_BLOCKED = "shield_today_blocked"
        private const val KEY_TODAY_EPOCH_DAY = "shield_today_epoch_day"
        private const val KEY_ADS_BLOCKED = "shield_ads_blocked"
        private const val KEY_TRACKERS_BLOCKED = "shield_trackers_blocked"
        private const val KEY_MALWARE_BLOCKED = "shield_malware_blocked"
        private const val KEY_RECENT_BLOCKED = "shield_recent_blocked"
        private const val KEY_ALLOWLIST = "shield_allowlist"
        private const val KEY_META_TOTAL = "shield_meta_total"
        private const val KEY_META_ADS = "shield_meta_ads"
        private const val KEY_META_TRACKERS = "shield_meta_trackers"
        private const val KEY_META_MALWARE = "shield_meta_malware"
        private const val KEY_META_UPDATED_MS = "shield_meta_updated_ms"
        private const val KEY_META_FALLBACK = "shield_meta_fallback"
        private const val KEY_META_ERROR = "shield_meta_error"
        private const val KEY_META_INAPP_DOMAINS = "shield_meta_inapp_domains"
        private const val KEY_META_INAPP_TRACKERS = "shield_meta_inapp_trackers"
        private const val KEY_META_INAPP_APPS = "shield_meta_inapp_apps"
        private const val KEY_DOH_PROVIDER = "shield_doh_provider"

        private const val MAX_RECENT_ENTRIES = 100
        private const val STATS_PERSIST_INTERVAL_MS = 5_000L
        const val DEFAULT_INTERVAL_DAYS = 7

        @Volatile
        private var instance: ShieldVault? = null

        fun get(context: Context): ShieldVault =
            instance ?: synchronized(this) {
                instance ?: ShieldVault(context.applicationContext).also { instance = it }
            }
    }

    private val _mode = MutableStateFlow(loadMode())
    val mode: StateFlow<ShieldMode> = _mode.asStateFlow()

    private val _dohProvider = MutableStateFlow(loadDohProvider())
    val dohProvider: StateFlow<DohProvider> = _dohProvider.asStateFlow()

    private val _updateIntervalDays = MutableStateFlow(loadUpdateIntervalDays())
    val updateIntervalDays: StateFlow<Int> = _updateIntervalDays.asStateFlow()

    private val _stats = MutableStateFlow(loadStats())
    val stats: StateFlow<ShieldStats> = _stats.asStateFlow()

    private val _recentBlocked = MutableStateFlow(loadRecentBlocked())
    val recentBlocked: StateFlow<List<BlockedQueryEntry>> = _recentBlocked.asStateFlow()

    private val _allowlist = MutableStateFlow(loadAllowlist())
    val allowlist: StateFlow<Set<String>> = _allowlist.asStateFlow()

    private val _blocklistMeta = MutableStateFlow(loadBlocklistMeta())
    val blocklistMeta: StateFlow<BlocklistMeta> = _blocklistMeta.asStateFlow()

    private val flushHandler = Handler(Looper.getMainLooper())
    private var lastStatsPersistElapsedMs: Long = 0L
    private var statsPersistPending: Boolean = false
    private val flushRunnable = Runnable {
        Thread(
            { flushPendingStats() },
            "shield-stats-flush"
        ).apply { isDaemon = true }.start()
    }

    private fun currentEpochDay(): Long =
        TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis())

    private fun loadMode(): ShieldMode =
        ShieldMode.fromCode(prefs.getInt(KEY_MODE, ShieldMode.OFF.code))

    fun getMode(): ShieldMode = _mode.value

    @Synchronized
    fun setMode(newMode: ShieldMode) {
        prefs.edit {
            putInt(KEY_MODE, newMode.code)
            if (newMode != ShieldMode.OFF) {
                putInt(KEY_LAST_ACTIVE_MODE, newMode.code)
            }
        }
        _mode.value = newMode
    }

    fun getPreferredActiveMode(): ShieldMode {
        val last = ShieldMode.fromCode(prefs.getInt(KEY_LAST_ACTIVE_MODE, ShieldMode.FULL.code))
        return if (last == ShieldMode.OFF) ShieldMode.FULL else last
    }

    private fun loadDohProvider(): DohProvider =
        DohProvider.fromId(prefs.getString(KEY_DOH_PROVIDER, DohProvider.CLOUDFLARE.id))

    fun getDohProvider(): DohProvider = _dohProvider.value

    @Synchronized
    fun setDohProvider(provider: DohProvider) {
        prefs.edit { putString(KEY_DOH_PROVIDER, provider.id) }
        _dohProvider.value = provider
    }

    private fun loadUpdateIntervalDays(): Int =
        prefs.getInt(KEY_UPDATE_INTERVAL_DAYS, DEFAULT_INTERVAL_DAYS).coerceIn(1, 7)

    fun getUpdateIntervalDays(): Int = _updateIntervalDays.value

    @Synchronized
    fun setUpdateIntervalDays(days: Int) {
        val clamped = days.coerceIn(1, 7)
        prefs.edit { putInt(KEY_UPDATE_INTERVAL_DAYS, clamped) }
        _updateIntervalDays.value = clamped
    }

    fun getScheduledIntervalDays(): Int = prefs.getInt(KEY_SCHEDULED_INTERVAL_DAYS, -1)

    @Synchronized
    fun setScheduledIntervalDays(days: Int) {
        prefs.edit { putInt(KEY_SCHEDULED_INTERVAL_DAYS, days) }
    }

    private fun loadStats(): ShieldStats {
        val nowDay = currentEpochDay()
        val storedDay = prefs.getLong(KEY_TODAY_EPOCH_DAY, nowDay)
        val today = if (storedDay == nowDay) prefs.getLong(KEY_TODAY_BLOCKED, 0L) else 0L
        return ShieldStats(
            totalBlocked = prefs.getLong(KEY_TOTAL_BLOCKED, 0L),
            todayBlocked = today,
            adsBlocked = prefs.getLong(KEY_ADS_BLOCKED, 0L),
            trackersBlocked = prefs.getLong(KEY_TRACKERS_BLOCKED, 0L),
            malwareBlocked = prefs.getLong(KEY_MALWARE_BLOCKED, 0L),
            todayEpochDay = nowDay
        )
    }

    fun getStats(): ShieldStats {
        val current = _stats.value
        val nowDay = currentEpochDay()
        if (current.todayEpochDay != nowDay) {
            synchronized(this) {
                val refreshed = loadStats()
                _stats.value = refreshed
                return refreshed
            }
        }
        return current
    }

    @Synchronized
    fun recordBlockedQuery(domain: String, category: ShieldCategory) {
        val nowMs = System.currentTimeMillis()
        val nowDay = TimeUnit.MILLISECONDS.toDays(nowMs)
        val prev = _stats.value
        val prevToday = if (prev.todayEpochDay == nowDay) prev.todayBlocked else 0L
        val nextStats = ShieldStats(
            totalBlocked = prev.totalBlocked + 1L,
            todayBlocked = prevToday + 1L,
            adsBlocked = prev.adsBlocked + if (category == ShieldCategory.ADS) 1L else 0L,
            trackersBlocked = prev.trackersBlocked + if (category == ShieldCategory.TRACKERS) 1L else 0L,
            malwareBlocked = prev.malwareBlocked + if (category == ShieldCategory.MALWARE) 1L else 0L,
            todayEpochDay = nowDay
        )

        val normalizedDomain = domain.trim().trimEnd('.').lowercase(Locale.ROOT)
        val updatedRecent = buildList(MAX_RECENT_ENTRIES) {
            add(BlockedQueryEntry(normalizedDomain, category, nowMs))
            for (item in _recentBlocked.value) {
                if (size >= MAX_RECENT_ENTRIES) break
                add(item)
            }
        }

        _stats.value = nextStats
        _recentBlocked.value = updatedRecent

        val nowElapsed = SystemClock.elapsedRealtime()
        if (lastStatsPersistElapsedMs == 0L || (nowElapsed - lastStatsPersistElapsedMs) >= STATS_PERSIST_INTERVAL_MS) {
            persistStatsLocked(nextStats, updatedRecent, nowElapsed)
        } else if (!statsPersistPending) {
            statsPersistPending = true
            flushHandler.postDelayed(flushRunnable, STATS_PERSIST_INTERVAL_MS)
        }
    }

    @Synchronized
    fun flushPendingStats() {
        flushHandler.removeCallbacks(flushRunnable)
        if (!statsPersistPending) return
        persistStatsLocked(_stats.value, _recentBlocked.value, SystemClock.elapsedRealtime())
    }

    private fun persistStatsLocked(
        statsToSave: ShieldStats,
        recentToSave: List<BlockedQueryEntry>,
        nowElapsed: Long
    ) {
        prefs.edit {
            putLong(KEY_TOTAL_BLOCKED, statsToSave.totalBlocked)
            putLong(KEY_TODAY_BLOCKED, statsToSave.todayBlocked)
            putLong(KEY_TODAY_EPOCH_DAY, statsToSave.todayEpochDay)
            putLong(KEY_ADS_BLOCKED, statsToSave.adsBlocked)
            putLong(KEY_TRACKERS_BLOCKED, statsToSave.trackersBlocked)
            putLong(KEY_MALWARE_BLOCKED, statsToSave.malwareBlocked)
            putString(KEY_RECENT_BLOCKED, encodeRecent(recentToSave))
        }
        lastStatsPersistElapsedMs = nowElapsed
        statsPersistPending = false
    }

    private fun loadRecentBlocked(): List<BlockedQueryEntry> {
        val raw = prefs.getString(KEY_RECENT_BLOCKED, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = ArrayList<BlockedQueryEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val catName = obj.optString("c", ShieldCategory.ADS.name)
                val cat = runCatching { ShieldCategory.valueOf(catName) }.getOrDefault(ShieldCategory.ADS)
                list.add(
                    BlockedQueryEntry(
                        domain = obj.getString("d"),
                        category = cat,
                        timestampMs = obj.getLong("t")
                    )
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun encodeRecent(entries: List<BlockedQueryEntry>): String {
        val arr = JSONArray()
        for (entry in entries) {
            arr.put(
                JSONObject().apply {
                    put("d", entry.domain)
                    put("c", entry.category.name)
                    put("t", entry.timestampMs)
                }
            )
        }
        return arr.toString()
    }

    @Synchronized
    fun clearRecentBlocked() {
        flushHandler.removeCallbacks(flushRunnable)
        statsPersistPending = false
        prefs.edit { remove(KEY_RECENT_BLOCKED) }
        _recentBlocked.value = emptyList()
    }

    @Synchronized
    fun resetStats() {
        flushHandler.removeCallbacks(flushRunnable)
        statsPersistPending = false
        val nowDay = currentEpochDay()
        val empty = ShieldStats(todayEpochDay = nowDay)
        prefs.edit {
            putLong(KEY_TOTAL_BLOCKED, 0L)
            putLong(KEY_TODAY_BLOCKED, 0L)
            putLong(KEY_TODAY_EPOCH_DAY, nowDay)
            putLong(KEY_ADS_BLOCKED, 0L)
            putLong(KEY_TRACKERS_BLOCKED, 0L)
            putLong(KEY_MALWARE_BLOCKED, 0L)
        }
        _stats.value = empty
    }

    private fun loadAllowlist(): Set<String> {
        val raw = prefs.getString(KEY_ALLOWLIST, null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            val set = LinkedHashSet<String>(arr.length())
            for (i in 0 until arr.length()) {
                val normalized = normalizeDomain(arr.getString(i))
                if (normalized.isNotEmpty()) set.add(normalized)
            }
            set
        }.getOrDefault(emptySet())
    }

    fun getAllowlist(): Set<String> = _allowlist.value

    @Synchronized
    fun addAllowlistDomain(rawDomain: String): String? {
        val domain = normalizeDomain(rawDomain)
        if (domain.isEmpty() || !domain.contains('.')) return null
        val updated = LinkedHashSet(_allowlist.value).apply { add(domain) }
        persistAllowlist(updated)
        return domain
    }

    @Synchronized
    fun removeAllowlistDomain(rawDomain: String) {
        val domain = normalizeDomain(rawDomain)
        val updated = LinkedHashSet(_allowlist.value).apply { remove(domain) }
        persistAllowlist(updated)
    }

    private fun persistAllowlist(set: Set<String>) {
        val arr = JSONArray()
        set.forEach { arr.put(it) }
        prefs.edit { putString(KEY_ALLOWLIST, arr.toString()) }
        _allowlist.value = set.toSet()
    }

    private fun loadBlocklistMeta(): BlocklistMeta = BlocklistMeta(
        totalDomains = prefs.getInt(KEY_META_TOTAL, 0),
        adsCount = prefs.getInt(KEY_META_ADS, 0),
        trackersCount = prefs.getInt(KEY_META_TRACKERS, 0),
        malwareCount = prefs.getInt(KEY_META_MALWARE, 0),
        lastUpdatedMs = prefs.getLong(KEY_META_UPDATED_MS, 0L),
        usingFallbackAsset = prefs.getBoolean(KEY_META_FALLBACK, true),
        lastError = prefs.getString(KEY_META_ERROR, null),
        inAppTrackersDomainsCount = prefs.getInt(KEY_META_INAPP_DOMAINS, 0),
        inAppTrackersCount = prefs.getInt(KEY_META_INAPP_TRACKERS, 0),
        inAppTrackersAppsCount = prefs.getInt(KEY_META_INAPP_APPS, 0)
    )

    @Synchronized
    fun saveBlocklistMeta(meta: BlocklistMeta) {
        prefs.edit {
            putInt(KEY_META_TOTAL, meta.totalDomains)
            putInt(KEY_META_ADS, meta.adsCount)
            putInt(KEY_META_TRACKERS, meta.trackersCount)
            putInt(KEY_META_MALWARE, meta.malwareCount)
            putLong(KEY_META_UPDATED_MS, meta.lastUpdatedMs)
            putBoolean(KEY_META_FALLBACK, meta.usingFallbackAsset)
            putInt(KEY_META_INAPP_DOMAINS, meta.inAppTrackersDomainsCount)
            putInt(KEY_META_INAPP_TRACKERS, meta.inAppTrackersCount)
            putInt(KEY_META_INAPP_APPS, meta.inAppTrackersAppsCount)
            if (meta.lastError != null) putString(KEY_META_ERROR, meta.lastError)
            else remove(KEY_META_ERROR)
        }
        _blocklistMeta.value = meta
    }

    private fun normalizeDomain(raw: String): String {
        var s = raw.trim().lowercase(Locale.ROOT)
        if (s.startsWith("http://")) s = s.removePrefix("http://")
        if (s.startsWith("https://")) s = s.removePrefix("https://")
        s = s.substringBefore('/').substringBefore(':').trimEnd('.')
        return s
    }
}
