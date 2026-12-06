package com.sanctum.tower.shield

import android.content.Context
import org.json.JSONArray
import java.util.Locale

object TrackerNetworkDatabase {
    private const val ASSET_FILE_NAME = "trackers-exodus-network.json"

    private class NetworkIndex(
        val byId: Map<String, List<String>>,
        val byNameLower: Map<String, List<String>>
    )

    @Volatile
    private var cachedIndex: NetworkIndex? = null
    private val loadLock = Any()

    fun ensureLoaded(context: Context) {
        if (cachedIndex != null) return
        synchronized(loadLock) {
            if (cachedIndex != null) return
            cachedIndex = loadFromAssets(context.applicationContext)
        }
    }

    fun getDomainsForTracker(
        context: Context,
        trackerId: String,
        trackerName: String
    ): List<String> {
        ensureLoaded(context)
        val index = cachedIndex ?: return emptyList()
        val idKey = trackerId.trim()
        if (idKey.isNotEmpty()) {
            index.byId[idKey]?.let { return it }
        }
        val nameKey = trackerName.trim().lowercase(Locale.ROOT)
        if (nameKey.isNotEmpty()) {
            index.byNameLower[nameKey]?.let { return it }
        }
        return emptyList()
    }

    private fun loadFromAssets(context: Context): NetworkIndex {
        val byId = HashMap<String, List<String>>(280)
        val byNameLower = HashMap<String, List<String>>(280)

        runCatching {
            val jsonText = context.assets.open(ASSET_FILE_NAME).bufferedReader(Charsets.UTF_8).use {
                it.readText()
            }
            val arr = JSONArray(jsonText)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val idNum = obj.optInt("id", -1)
                val idStr = if (idNum >= 0) idNum.toString() else obj.optString("id").trim()
                val name = obj.optString("name").trim()
                val domainsArr = obj.optJSONArray("domains") ?: continue
                if (domainsArr.length() == 0) continue

                val normalized = LinkedHashSet<String>(domainsArr.length())
                for (j in 0 until domainsArr.length()) {
                    val d = normalizeDomain(domainsArr.optString(j))
                    if (d != null) normalized.add(d)
                }
                if (normalized.isEmpty()) continue

                val domainList = normalized.toList()
                if (idStr.isNotEmpty()) {
                    byId[idStr] = domainList
                }
                if (name.isNotEmpty()) {
                    byNameLower[name.lowercase(Locale.ROOT)] = domainList
                }
            }
        }

        return NetworkIndex(byId = byId, byNameLower = byNameLower)
    }

    private fun normalizeDomain(raw: String): String? {
        var s = raw.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (s.startsWith("*.")) s = s.substring(2)
        if (s.length < 3 || s.length > 253) return null
        val dotIdx = s.indexOf('.')
        if (dotIdx <= 0 || dotIdx == s.length - 1) return null
        var allDigitsAndDots = true
        for (i in s.indices) {
            val ch = s[i]
            val valid = (ch in 'a'..'z') || (ch in '0'..'9') || ch == '-' || ch == '.' || ch == '_'
            if (!valid) return null
            if (ch !in '0'..'9' && ch != '.') allDigitsAndDots = false
        }
        if (allDigitsAndDots) return null
        return s
    }
}
