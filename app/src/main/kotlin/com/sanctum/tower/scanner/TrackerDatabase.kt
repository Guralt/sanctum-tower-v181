package com.sanctum.tower.scanner

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

internal class TrackerMatchInfo(
    val tracker: TrackerDefinition,
    val dotSignature: String,
    val requiresSubpackageSlash: Boolean
)

internal class TrieNode {
    private var keys = ByteArray(0)
    private var children = arrayOfNulls<TrieNode>(0)
    var hit: TrackerMatchInfo? = null

    fun getOrCreateChild(byteKey: Byte): TrieNode {
        for (i in keys.indices) {
            if (keys[i] == byteKey) return children[i]!!
        }
        val oldLen = keys.size
        keys = keys.copyOf(oldLen + 1).also { it[oldLen] = byteKey }
        val nextNode = TrieNode()
        children = children.copyOf(oldLen + 1).also { it[oldLen] = nextNode }
        return nextNode
    }

    fun findChild(byteKey: Byte): TrieNode? {
        for (i in keys.indices) {
            if (keys[i] == byteKey) return children[i]
        }
        return null
    }
}

internal class TrackerIndex(
    val definitions: List<TrackerDefinition>,
    val root: TrieNode,
    val relativePatterns: List<String>,
    val maxPatternBytes: Int
)

object TrackerDatabase {
    private const val ASSET_FILE_NAME = "trackers.json"
    private const val SUPPLEMENT_ASSET_FILE_NAME = "trackers_appmanager_supplement.txt"

    @Volatile
    private var cachedIndex: TrackerIndex? = null
    private val loadLock = Any()
    private val preloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun preloadAsync(context: Context) {
        if (cachedIndex != null) return
        val appContext = context.applicationContext
        preloadScope.launch {
            runCatching { getIndex(appContext) }
        }
    }

    internal fun getIndex(context: Context): TrackerIndex {
        cachedIndex?.let { return it }
        synchronized(loadLock) {
            cachedIndex?.let { return it }
            val loaded = loadFromAssets(context.applicationContext)
            cachedIndex = loaded
            return loaded
        }
    }

    fun isTrackerComponent(context: Context, className: String): Boolean {
        return matchComponentClass(context, className) != null
    }

    internal fun matchComponentClass(context: Context, className: String): TrackerMatchInfo? {
        if (className.isBlank()) return null
        val index = getIndex(context)
        val descriptor = "L" + className.replace('.', '/') + ";"
        val bytes = descriptor.encodeToByteArray()
        var node: TrieNode? = index.root
        var bestHit: TrackerMatchInfo? = null
        var i = 0
        while (node != null && i < bytes.size) {
            node = node.findChild(bytes[i]) ?: break
            i++
            val hit = node.hit
            if (hit != null && i < bytes.size) {
                val nextByte = bytes[i].toInt() and 0xFF
                val validBoundary = if (hit.requiresSubpackageSlash) {
                    nextByte == '/'.code
                } else {
                    nextByte == '/'.code || nextByte == ';'.code || nextByte == '$'.code
                }
                if (validBoundary) {
                    bestHit = hit
                }
            }
        }
        if (bestHit != null) return bestHit

        for (rel in index.relativePatterns) {
            val matched = if (rel.endsWith(".")) {
                className.contains(rel)
            } else {
                className.endsWith(rel)
            }
            if (matched) {
                val label = rel.trim('.').substringBefore('.').replaceFirstChar { it.uppercaseChar() }
                val def = TrackerDefinition(
                    id = "am_rel_${rel.hashCode()}",
                    name = label.ifEmpty { "Tracker Component" },
                    category = "Tracker",
                    signatures = listOf(rel)
                )
                return TrackerMatchInfo(
                    tracker = def,
                    dotSignature = rel,
                    requiresSubpackageSlash = false
                )
            }
        }
        return null
    }

    private fun loadFromAssets(context: Context): TrackerIndex {
        val definitions = mutableListOf<TrackerDefinition>()
        val root = TrieNode()
        val relativePatterns = mutableListOf<String>()
        val knownNormalizedSigs = HashSet<String>()
        var maxLen = 0

        fun registerSignature(def: TrackerDefinition, rawSig: String) {
            val trimmed = rawSig.trim()
            if (!trimmed.contains('.') || trimmed.length < 5) return
            val requiresSlash = trimmed.endsWith(".")
            val cleanSig = trimmed.trimEnd('.')
            if (cleanSig.isEmpty()) return
            knownNormalizedSigs.add(cleanSig)
            val descriptorPrefix = "L" + cleanSig.replace('.', '/')
            val bytes = descriptorPrefix.encodeToByteArray()
            if (bytes.size > maxLen) maxLen = bytes.size
            var node = root
            for (b in bytes) {
                node = node.getOrCreateChild(b)
            }
            // Prefer named Exodus definitions over supplement entries if already populated
            if (node.hit == null || !def.id.startsWith("am_")) {
                node.hit = TrackerMatchInfo(
                    tracker = def,
                    dotSignature = trimmed,
                    requiresSubpackageSlash = requiresSlash
                )
            }
        }

        runCatching {
            val jsonText = context.assets.open(ASSET_FILE_NAME).bufferedReader().use { it.readText() }
            val rootObj = JSONObject(jsonText)
            val arr = rootObj.optJSONArray("trackers") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val name = obj.optString("name").trim()
                val category = obj.optString("category").trim()
                val sigArr = obj.optJSONArray("signatures") ?: continue
                if (id.isEmpty() || name.isEmpty() || sigArr.length() == 0) continue

                val signatures = mutableListOf<String>()
                for (j in 0 until sigArr.length()) {
                    val sig = sigArr.optString(j).trim()
                    if (sig.contains('.') && sig.length >= 5) {
                        signatures.add(sig)
                    }
                }
                if (signatures.isEmpty()) continue

                val def = TrackerDefinition(
                    id = id,
                    name = name,
                    category = category.ifEmpty { "Tracker" },
                    signatures = signatures
                )
                definitions.add(def)

                for (sig in signatures) {
                    registerSignature(def, sig)
                }
            }
        }

        runCatching {
            context.assets.open(SUPPLEMENT_ASSET_FILE_NAME).bufferedReader().useLines { lines ->
                for (raw in lines) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    if (line.startsWith(".")) {
                        if (line.length >= 4 && ' ' !in line) {
                            relativePatterns.add(line)
                        }
                        continue
                    }
                    if (line.startsWith("²") || ' ' in line || !line.contains('.')) continue
                    if (!line[0].isLowerCase()) continue
                    val clean = line.trimEnd('.')
                    if (clean.length < 5 || clean in knownNormalizedSigs) continue

                    val existingFamily = findParentTracker(definitions, clean)
                    if (existingFamily != null) {
                        registerSignature(existingFamily, line)
                    } else {
                        val displayName = inferSupplementName(clean)
                        val def = TrackerDefinition(
                            id = "am_$clean",
                            name = displayName,
                            category = "Tracker",
                            signatures = listOf(line)
                        )
                        definitions.add(def)
                        registerSignature(def, line)
                    }
                }
            }
        }

        return TrackerIndex(
            definitions = definitions,
            root = root,
            relativePatterns = relativePatterns,
            maxPatternBytes = maxOf(64, maxLen + 8)
        )
    }

    private fun findParentTracker(definitions: List<TrackerDefinition>, cleanSig: String): TrackerDefinition? {
        for (def in definitions) {
            if (def.id.startsWith("am_")) continue
            for (sig in def.signatures) {
                val base = sig.trimEnd('.')
                if (cleanSig == base || cleanSig.startsWith("$base.")) {
                    return def
                }
            }
        }
        return null
    }

    private fun inferSupplementName(cleanSig: String): String {
        val parts = cleanSig.split('.').filter { it.isNotBlank() }
        val chosen = when {
            parts.size >= 3 && parts[0].length <= 3 -> parts[1]
            parts.isNotEmpty() -> parts[0]
            else -> cleanSig
        }
        return chosen.replaceFirstChar { it.uppercaseChar() }
    }
}
