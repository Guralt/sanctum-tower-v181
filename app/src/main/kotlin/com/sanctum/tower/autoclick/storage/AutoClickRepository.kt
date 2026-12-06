package com.sanctum.tower.autoclick.storage

import android.content.Context
import android.graphics.Bitmap
import com.sanctum.tower.HailApp
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.ConditionOperator
import com.sanctum.tower.autoclick.model.CounterComparison
import com.sanctum.tower.autoclick.model.CounterOpType
import com.sanctum.tower.autoclick.model.DetectionAreaMode
import com.sanctum.tower.autoclick.model.EventToggleChange
import com.sanctum.tower.autoclick.model.EventToggleType
import com.sanctum.tower.autoclick.model.GestureMotionPoint
import com.sanctum.tower.autoclick.model.RegularAction
import com.sanctum.tower.autoclick.model.SmartAction
import com.sanctum.tower.autoclick.model.SmartCondition
import com.sanctum.tower.autoclick.model.SmartEvent
import com.sanctum.tower.autoclick.model.SmartNotificationImportance
import com.sanctum.tower.autoclick.model.SmartNotificationMessageType
import com.sanctum.tower.autoclick.model.SystemActionType
import com.sanctum.tower.autoclick.model.newId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

object AutoClickRepository {

    private const val DIR_NAME = "autoclick"
    private const val TEMPLATES_DIR = "templates"
    private const val SCENARIOS_FILE = "scenarios.json"
    private const val PREFS_NAME = "autoclick_prefs"
    private const val KEY_LAST_SCENARIO_ID = "last_scenario_id"

    private val lock = Any()
    private val pendingDrafts = LinkedHashMap<String, AutoClickScenario>()
    private val _scenariosFlow = MutableStateFlow<List<AutoClickScenario>>(emptyList())
    val scenariosFlow: StateFlow<List<AutoClickScenario>> = _scenariosFlow.asStateFlow()

    @Volatile
    private var loadedOnce = false

    fun rootDir(context: Context = HailApp.app): File =
        File(context.filesDir, DIR_NAME).apply { mkdirs() }

    fun templatesDir(context: Context = HailApp.app): File =
        File(rootDir(context), TEMPLATES_DIR).apply { mkdirs() }

    private fun scenariosFile(context: Context = HailApp.app): File =
        File(rootDir(context), SCENARIOS_FILE)

    fun loadAll(context: Context = HailApp.app): List<AutoClickScenario> = synchronized(lock) {
        val file = scenariosFile(context)
        val parsed = if (file.exists()) {
            runCatching { decodeScenariosJson(file.readText(Charsets.UTF_8)) }
                .onFailure { err ->
                    AutoClickLog.e("loadAll decode FAILED path=${file.absolutePath}", err)
                }
                .getOrDefault(emptyList())
        } else {
            AutoClickLog.d("loadAll: scenarios file absent (${file.absolutePath})")
            emptyList()
        }
        val sorted = parsed.sortedByDescending { it.updatedAtMs }
        loadedOnce = true
        _scenariosFlow.value = sorted
        AutoClickLog.d("loadAll: loaded ${sorted.size} scenarios (exists=${file.exists()})")
        sorted
    }

    fun getAll(context: Context = HailApp.app): List<AutoClickScenario> {
        if (!loadedOnce) return loadAll(context)
        return _scenariosFlow.value
    }

    fun getById(id: String, context: Context = HailApp.app): AutoClickScenario? =
        getAll(context).firstOrNull { it.id == id }.also { found ->
            if (found == null) {
                AutoClickLog.w("getById: scenario not found id=$id (total=${_scenariosFlow.value.size})")
            }
        }

    fun putPendingDraft(scenario: AutoClickScenario) {
        synchronized(lock) {
            pendingDrafts[scenario.id] = scenario
        }
        AutoClickLog.d("putPendingDraft: id=${scenario.id} mode=${scenario.mode}")
    }

    fun getPendingDraft(id: String): AutoClickScenario? = synchronized(lock) {
        pendingDrafts[id]
    }

    fun isPendingDraft(id: String): Boolean = synchronized(lock) {
        pendingDrafts.containsKey(id)
    }

    fun updatePendingDraft(scenario: AutoClickScenario) {
        synchronized(lock) {
            if (pendingDrafts.containsKey(scenario.id)) {
                pendingDrafts[scenario.id] = scenario
            }
        }
    }

    fun getByIdOrDraft(id: String, context: Context = HailApp.app): AutoClickScenario? =
        getAll(context).firstOrNull { it.id == id } ?: getPendingDraft(id)

    fun commitScenario(scenario: AutoClickScenario, context: Context = HailApp.app) {
        synchronized(lock) {
            val wasPending = pendingDrafts.remove(scenario.id) != null
            AutoClickLog.d("commitScenario: id=${scenario.id} wasPending=$wasPending")
        }
        upsert(scenario, context)
    }

    fun discardPendingDraft(id: String, context: Context = HailApp.app) {
        synchronized(lock) {
            val removed = pendingDrafts.remove(id)
            if (removed != null) {
                AutoClickLog.d("discardPendingDraft: discarded id=$id mode=${removed.mode}")
                val current = if (loadedOnce) _scenariosFlow.value else loadAll(context)
                cleanupUnusedTemplatesLocked(current, context)
            }
        }
    }

    fun upsert(scenario: AutoClickScenario, context: Context = HailApp.app) {
        synchronized(lock) {
            pendingDrafts.remove(scenario.id)
            val current = if (loadedOnce) _scenariosFlow.value else loadAll(context)
            val stamped = when (scenario) {
                is AutoClickScenario.RegularScenario ->
                    scenario.copy(updatedAtMs = System.currentTimeMillis())
                is AutoClickScenario.SmartScenario ->
                    scenario.copy(updatedAtMs = System.currentTimeMillis())
            }
            val next = current
                .filterNot { it.id == stamped.id }
                .toMutableList()
                .apply { add(0, stamped) }
                .sortedByDescending { it.updatedAtMs }
            persistLocked(next, context)
        }
    }

    fun rename(id: String, newName: String, context: Context = HailApp.app): AutoClickScenario? {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return null
        synchronized(lock) {
            val current = if (loadedOnce) _scenariosFlow.value else loadAll(context)
            val existing = current.firstOrNull { it.id == id } ?: return null
            val updated = when (existing) {
                is AutoClickScenario.RegularScenario ->
                    existing.copy(name = trimmed, updatedAtMs = System.currentTimeMillis())
                is AutoClickScenario.SmartScenario ->
                    existing.copy(name = trimmed, updatedAtMs = System.currentTimeMillis())
            }
            val next = current.map { if (it.id == id) updated else it }
                .sortedByDescending { it.updatedAtMs }
            persistLocked(next, context)
            return updated
        }
    }

    fun duplicate(
        id: String,
        copyName: String,
        context: Context = HailApp.app
    ): AutoClickScenario? = synchronized(lock) {
        val current = if (loadedOnce) _scenariosFlow.value else loadAll(context)
        val existing = current.firstOrNull { it.id == id } ?: return null
        val cloned = cloneWithFreshIds(existing, copyName, context)
        val next = (listOf(cloned) + current).sortedByDescending { it.updatedAtMs }
        persistLocked(next, context)
        cloned
    }

    fun delete(id: String, context: Context = HailApp.app) {
        synchronized(lock) {
            val current = if (loadedOnce) _scenariosFlow.value else loadAll(context)
            val next = current.filterNot { it.id == id }
            persistLocked(next, context)
            cleanupUnusedTemplatesLocked(next, context)
            if (getLastScenarioId(context) == id) {
                setLastScenarioId(next.firstOrNull()?.id, context)
            }
        }
    }

    fun mergeImported(
        imported: List<AutoClickScenario>,
        context: Context = HailApp.app
    ): Int = synchronized(lock) {
        if (imported.isEmpty()) return 0
        val current = if (loadedOnce) _scenariosFlow.value else loadAll(context)
        val existingIds = current.map { it.id }.toHashSet()
        val existingNames = current.map { it.name }.toHashSet()
        val normalized = imported.map { sc ->
            var finalSc = sc
            if (finalSc.id in existingIds) {
                val uniqueName = generateUniqueName(finalSc.name, existingNames)
                finalSc = cloneWithFreshIds(finalSc, uniqueName, context)
            }
            existingIds.add(finalSc.id)
            existingNames.add(finalSc.name)
            finalSc
        }
        val next = (normalized + current).sortedByDescending { it.updatedAtMs }
        persistLocked(next, context)
        normalized.size
    }

    fun saveTemplateBitmap(bitmap: Bitmap, context: Context = HailApp.app): String {
        val outFile = File(templatesDir(context), "tpl_${newId()}.png")
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        return outFile.absolutePath
    }

    fun getLastScenarioId(context: Context = HailApp.app): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_SCENARIO_ID, null)

    fun setLastScenarioId(id: String?, context: Context = HailApp.app) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_SCENARIO_ID, id)
            .apply()
    }

    private fun generateUniqueName(base: String, used: Set<String>): String {
        if (base !in used) return base
        var idx = 2
        while (true) {
            val candidate = "$base ($idx)"
            if (candidate !in used) return candidate
            idx++
        }
    }

    private fun persistLocked(scenarios: List<AutoClickScenario>, context: Context) {
        val json = encodeScenariosJson(scenarios)
        val target = scenariosFile(context)
        val tmp = File(target.parentFile, "${SCENARIOS_FILE}.tmp")
        tmp.writeText(json, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(json, Charsets.UTF_8)
            tmp.delete()
        }
        _scenariosFlow.value = scenarios
    }

    private fun cleanupUnusedTemplatesLocked(
        scenarios: List<AutoClickScenario>,
        context: Context
    ) {
        val referenced = HashSet<String>()
        scenarios.filterIsInstance<AutoClickScenario.SmartScenario>().forEach { smart ->
            smart.events.forEach { ev ->
                ev.conditions.filterIsInstance<SmartCondition.ImageCondition>().forEach { img ->
                    if (img.templatePath.isNotEmpty()) referenced.add(img.templatePath)
                }
            }
        }
        templatesDir(context).listFiles()?.forEach { file ->
            if (file.isFile && file.absolutePath !in referenced) {
                file.delete()
            }
        }
    }

    fun cloneWithFreshIds(
        scenario: AutoClickScenario,
        newName: String,
        context: Context
    ): AutoClickScenario = when (scenario) {
        is AutoClickScenario.RegularScenario -> scenario.copy(
            id = newId(),
            name = newName,
            steps = scenario.steps.map { step ->
                when (step) {
                    is RegularAction.Click -> step.copy(id = newId())
                    is RegularAction.Swipe -> step.copy(id = newId())
                    is RegularAction.Pause -> step.copy(id = newId())
                }
            },
            updatedAtMs = System.currentTimeMillis()
        )

        is AutoClickScenario.SmartScenario -> {
            val eventIdMap = scenario.events.associate { it.id to newId() }
            val clonedEvents = scenario.events.map { ev ->
                ev.copy(
                    id = eventIdMap[ev.id] ?: newId(),
                    conditions = ev.conditions.map { cond ->
                        when (cond) {
                            is SmartCondition.ImageCondition -> {
                                val copiedPath = copyTemplateFile(cond.templatePath, context)
                                cond.copy(id = newId(), templatePath = copiedPath)
                            }
                            is SmartCondition.TimerCondition -> cond.copy(id = newId())
                            is SmartCondition.CounterCondition -> cond.copy(id = newId())
                            is SmartCondition.BroadcastCondition -> cond.copy(id = newId())
                        }
                    },
                    actions = ev.actions.map { act ->
                        when (act) {
                            is SmartAction.ClickAction -> act.copy(id = newId())
                            is SmartAction.SwipeAction -> act.copy(
                                id = newId(),
                                waypoints = act.waypoints.map { it.copy() }
                            )
                            is SmartAction.PauseAction -> act.copy(id = newId())
                            is SmartAction.CounterOperationAction -> act.copy(id = newId())
                            is SmartAction.ToggleEventAction -> act.copy(
                                id = newId(),
                                targetEventId = eventIdMap[act.targetEventId] ?: act.targetEventId,
                                changes = act.changes.map { ch ->
                                    ch.copy(targetEventId = eventIdMap[ch.targetEventId] ?: ch.targetEventId)
                                }
                            )
                            is SmartAction.IntentAction -> act.copy(
                                id = newId(),
                                extras = LinkedHashMap(act.extras)
                            )
                            is SmartAction.WriteTextAction -> act.copy(id = newId())
                            is SmartAction.SystemAction -> act.copy(id = newId())
                            is SmartAction.NotificationAction -> act.copy(id = newId())
                        }
                    }
                )
            }
            scenario.copy(
                id = newId(),
                name = newName,
                events = clonedEvents,
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    private fun copyTemplateFile(srcPath: String, context: Context): String {
        if (srcPath.isBlank()) return ""
        val src = File(srcPath)
        if (!src.isFile) return ""
        val dst = File(templatesDir(context), "tpl_${newId()}.png")
        runCatching { src.copyTo(dst, overwrite = true) }
        return if (dst.isFile) dst.absolutePath else ""
    }

    fun encodeScenariosJson(scenarios: List<AutoClickScenario>): String {
        val root = JSONObject()
        root.put("version", 1)
        val arr = JSONArray()
        scenarios.forEach { arr.put(encodeScenario(it)) }
        root.put("scenarios", arr)
        return root.toString(2)
    }

    fun decodeScenariosJson(
        rawJson: String,
        resolveTemplatePath: ((String) -> String)? = null
    ): List<AutoClickScenario> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()
        val arr = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            val obj = JSONObject(trimmed)
            obj.optJSONArray("scenarios") ?: JSONArray()
        }
        val list = ArrayList<AutoClickScenario>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            decodeScenario(item, resolveTemplatePath)?.let { list.add(it) }
        }
        return list
    }

    private fun encodeScenario(scenario: AutoClickScenario): JSONObject {
        val obj = JSONObject()
        obj.put("id", scenario.id)
        obj.put("name", scenario.name)
        obj.put("mode", scenario.mode.name)
        obj.put("updatedAtMs", scenario.updatedAtMs)
        when (scenario) {
            is AutoClickScenario.RegularScenario -> {
                obj.put("intervalMs", scenario.intervalMs)
                obj.put("repeatCount", scenario.repeatCount.coerceAtLeast(1))
                obj.put("repeatUnlimited", scenario.repeatUnlimited)
                obj.put("maxDurationMinutes", scenario.maxDurationMinutes.coerceAtLeast(1))
                obj.put("maxDurationUnlimited", scenario.maxDurationUnlimited)
                obj.put("randomize", scenario.randomize)
                val stepsArr = JSONArray()
                scenario.steps.forEach { stepsArr.put(encodeRegularAction(it)) }
                obj.put("steps", stepsArr)
            }

            is AutoClickScenario.SmartScenario -> {
                obj.put("detectionQualityPx", scenario.detectionQualityPx)
                obj.put("maxDurationMinutes", scenario.maxDurationMinutes.coerceIn(1, 1440))
                obj.put("maxDurationUnlimited", scenario.maxDurationUnlimited)
                obj.put("randomize", scenario.randomize)
                obj.put("keepScreenOn", scenario.keepScreenOn)
                obj.put("overlayOpacityPercent", scenario.overlayOpacityPercent.coerceIn(15, 100))
                val eventsArr = JSONArray()
                scenario.events.forEach { eventsArr.put(encodeEvent(it)) }
                obj.put("events", eventsArr)
            }
        }
        return obj
    }

    private fun decodeScenario(
        obj: JSONObject,
        resolveTemplatePath: ((String) -> String)?
    ): AutoClickScenario? {
        val id = obj.optString("id").ifBlank { newId() }
        val name = obj.optString("name").ifBlank { "Sequence" }
        val mode = obj.optString("mode")
        val updated = obj.optLong("updatedAtMs", System.currentTimeMillis())
        return if (mode == "SMART") {
            val quality = obj.optInt("detectionQualityPx", 1200).coerceIn(240, 4320)
            val maxDurationUnlimited = obj.optBoolean("maxDurationUnlimited", true)
            val maxDurationMinutes = obj.optInt("maxDurationMinutes", 1).coerceIn(1, 1440)
            val randomize = obj.optBoolean("randomize", false)
            val keepScreenOn = obj.optBoolean("keepScreenOn", false)
            val overlayOpacityPercent = obj.optInt("overlayOpacityPercent", 100).coerceIn(15, 100)
            val evArr = obj.optJSONArray("events") ?: JSONArray()
            val events = ArrayList<SmartEvent>(evArr.length())
            for (i in 0 until evArr.length()) {
                val evObj = evArr.optJSONObject(i) ?: continue
                events.add(decodeEvent(evObj, resolveTemplatePath))
            }
            AutoClickScenario.SmartScenario(
                id = id,
                name = name,
                detectionQualityPx = quality,
                maxDurationMinutes = maxDurationMinutes,
                maxDurationUnlimited = maxDurationUnlimited,
                randomize = randomize,
                keepScreenOn = keepScreenOn,
                overlayOpacityPercent = overlayOpacityPercent,
                events = events,
                updatedAtMs = updated
            )
        } else {
            val intervalMs = obj.optLong("intervalMs", 500L).coerceAtLeast(30L)
            val rawRepeat = obj.optInt("repeatCount", 1)
            val repeatUnlimited = if (obj.has("repeatUnlimited")) {
                obj.optBoolean("repeatUnlimited", false)
            } else {
                rawRepeat <= 0
            }
            val repeatCount = if (rawRepeat <= 0) 1 else rawRepeat

            val rawMaxDur = obj.optInt("maxDurationMinutes", 1)
            val maxDurationUnlimited = if (obj.has("maxDurationUnlimited")) {
                obj.optBoolean("maxDurationUnlimited", true)
            } else {
                rawMaxDur <= 0
            }
            val maxDur = if (rawMaxDur <= 0) 1 else rawMaxDur

            val randomize = obj.optBoolean("randomize", false)
            val stepsArr = obj.optJSONArray("steps") ?: JSONArray()
            val steps = ArrayList<RegularAction>(stepsArr.length())
            for (i in 0 until stepsArr.length()) {
                val sObj = stepsArr.optJSONObject(i) ?: continue
                decodeRegularAction(sObj)?.let { steps.add(it) }
            }
            AutoClickScenario.RegularScenario(
                id = id,
                name = name,
                intervalMs = intervalMs,
                repeatCount = repeatCount,
                repeatUnlimited = repeatUnlimited,
                maxDurationMinutes = maxDur,
                maxDurationUnlimited = maxDurationUnlimited,
                randomize = randomize,
                steps = steps,
                updatedAtMs = updated
            )
        }
    }

    private fun encodeRegularAction(action: RegularAction): JSONObject {
        val obj = JSONObject()
        obj.put("id", action.id)
        obj.put("name", action.name)
        obj.put("repeatCount", action.repeatCount.coerceAtLeast(1))
        obj.put("isInfinite", action.isInfinite)
        obj.put("repeatDelayMs", action.repeatDelayMs.coerceAtLeast(0L))
        when (action) {
            is RegularAction.Click -> {
                obj.put("type", "CLICK")
                obj.put("x", action.x)
                obj.put("y", action.y)
                obj.put("pressDurationMs", action.pressDurationMs)
            }
            is RegularAction.Swipe -> {
                obj.put("type", "SWIPE")
                obj.put("fromX", action.fromX)
                obj.put("fromY", action.fromY)
                obj.put("toX", action.toX)
                obj.put("toY", action.toY)
                obj.put("swipeDurationMs", action.swipeDurationMs)
                if (action.waypoints.isNotEmpty()) {
                    obj.put("waypoints", encodeWaypoints(action.waypoints))
                }
            }
            is RegularAction.Pause -> {
                obj.put("type", "PAUSE")
                obj.put("pauseDurationMs", action.pauseDurationMs)
            }
        }
        return obj
    }

    private fun decodeRegularAction(obj: JSONObject): RegularAction? {
        val id = obj.optString("id").ifBlank { newId() }
        val repeatCount = obj.optInt("repeatCount", 1).coerceAtLeast(1)
        val isInfinite = obj.optBoolean("isInfinite", false)
        val repeatDelayMs = obj.optLong("repeatDelayMs", 0L).coerceIn(0L, 3_600_000L)
        return when (obj.optString("type")) {
            "CLICK" -> RegularAction.Click(
                id = id,
                name = obj.optString("name").ifBlank { "Click" },
                x = obj.optInt("x", 540),
                y = obj.optInt("y", 960),
                pressDurationMs = obj.optLong("pressDurationMs", 50L).coerceIn(1L, 59_999L),
                repeatCount = repeatCount,
                isInfinite = isInfinite,
                repeatDelayMs = repeatDelayMs
            )
            "SWIPE" -> RegularAction.Swipe(
                id = id,
                name = obj.optString("name").ifBlank { "Swipe" },
                fromX = obj.optInt("fromX", 540),
                fromY = obj.optInt("fromY", 1400),
                toX = obj.optInt("toX", 540),
                toY = obj.optInt("toY", 500),
                swipeDurationMs = obj.optLong("swipeDurationMs", 350L).coerceIn(1L, 59_999L),
                waypoints = decodeWaypoints(obj.optJSONArray("waypoints")),
                repeatCount = repeatCount,
                isInfinite = isInfinite,
                repeatDelayMs = repeatDelayMs
            )
            "PAUSE" -> RegularAction.Pause(
                id = id,
                name = obj.optString("name").ifBlank { "Pause" },
                pauseDurationMs = obj.optLong("pauseDurationMs", 1000L).coerceIn(1L, 3_600_000L),
                repeatCount = repeatCount,
                isInfinite = isInfinite,
                repeatDelayMs = repeatDelayMs
            )
            else -> null
        }
    }

    private fun encodeEvent(event: SmartEvent): JSONObject {
        val obj = JSONObject()
        obj.put("id", event.id)
        obj.put("name", event.name)
        obj.put("priority", event.priority)
        obj.put("enabledOnStart", event.enabledOnStart)
        obj.put("conditionOperator", event.conditionOperator.name)
        obj.put("retriggerDelayMs", event.retriggerDelayMs.coerceIn(0L, 60_000L))
        val cArr = JSONArray()
        event.conditions.forEach { cArr.put(encodeCondition(it)) }
        obj.put("conditions", cArr)
        val aArr = JSONArray()
        event.actions.forEach { aArr.put(encodeSmartAction(it)) }
        obj.put("actions", aArr)
        return obj
    }

    private fun decodeEvent(
        obj: JSONObject,
        resolveTemplatePath: ((String) -> String)?
    ): SmartEvent {
        val op = runCatching {
            ConditionOperator.valueOf(obj.optString("conditionOperator", "AND"))
        }.getOrDefault(ConditionOperator.AND)
        val retriggerDelayMs = obj.optLong("retriggerDelayMs", 1000L).coerceIn(0L, 60_000L)
        val cArr = obj.optJSONArray("conditions") ?: JSONArray()
        val conditions = ArrayList<SmartCondition>(cArr.length())
        for (i in 0 until cArr.length()) {
            val cObj = cArr.optJSONObject(i) ?: continue
            decodeCondition(cObj, resolveTemplatePath)?.let { conditions.add(it) }
        }
        val aArr = obj.optJSONArray("actions") ?: JSONArray()
        val actions = ArrayList<SmartAction>(aArr.length())
        for (i in 0 until aArr.length()) {
            val aObj = aArr.optJSONObject(i) ?: continue
            decodeSmartAction(aObj)?.let { actions.add(it) }
        }
        return SmartEvent(
            id = obj.optString("id").ifBlank { newId() },
            name = obj.optString("name").ifBlank { "Event" },
            priority = obj.optInt("priority", 0),
            enabledOnStart = obj.optBoolean("enabledOnStart", true),
            conditionOperator = op,
            retriggerDelayMs = retriggerDelayMs,
            conditions = conditions,
            actions = actions
        )
    }

    private fun encodeCondition(cond: SmartCondition): JSONObject {
        val obj = JSONObject()
        obj.put("id", cond.id)
        obj.put("name", cond.name)
        when (cond) {
            is SmartCondition.ImageCondition -> {
                obj.put("type", "IMAGE")
                obj.put("templatePath", cond.templatePath)
                obj.put("width", cond.width)
                obj.put("height", cond.height)
                obj.put("detectionAreaMode", cond.detectionAreaMode.name)
                obj.put("areaLeft", cond.areaLeft)
                obj.put("areaTop", cond.areaTop)
                obj.put("areaRight", cond.areaRight)
                obj.put("areaBottom", cond.areaBottom)
                obj.put("thresholdPercent", cond.thresholdPercent)
                obj.put("shouldBeDetected", cond.shouldBeDetected)
            }
            is SmartCondition.TimerCondition -> {
                obj.put("type", "TIMER")
                obj.put("durationMs", cond.durationMs)
                obj.put("restartWhenMatched", cond.restartWhenMatched)
            }
            is SmartCondition.CounterCondition -> {
                obj.put("type", "COUNTER")
                obj.put("counterName", cond.counterName)
                obj.put("comparison", cond.comparison.name)
                obj.put("value", cond.value)
            }
            is SmartCondition.BroadcastCondition -> {
                obj.put("type", "BROADCAST")
                obj.put("action", cond.action)
            }
        }
        return obj
    }

    private fun decodeCondition(
        obj: JSONObject,
        resolveTemplatePath: ((String) -> String)?
    ): SmartCondition? {
        val id = obj.optString("id").ifBlank { newId() }
        val name = obj.optString("name").ifBlank { "Condition" }
        return when (obj.optString("type")) {
            "IMAGE" -> {
                val rawPath = obj.optString("templatePath")
                val resolvedPath = resolveTemplatePath?.invoke(rawPath) ?: rawPath
                val areaMode = runCatching {
                    DetectionAreaMode.valueOf(obj.optString("detectionAreaMode", "WHOLE_SCREEN"))
                }.getOrDefault(DetectionAreaMode.WHOLE_SCREEN)
                SmartCondition.ImageCondition(
                    id = id,
                    name = name,
                    templatePath = resolvedPath,
                    width = obj.optInt("width", 0),
                    height = obj.optInt("height", 0),
                    detectionAreaMode = areaMode,
                    areaLeft = obj.optInt("areaLeft", 0),
                    areaTop = obj.optInt("areaTop", 0),
                    areaRight = obj.optInt("areaRight", 0),
                    areaBottom = obj.optInt("areaBottom", 0),
                    thresholdPercent = obj.optInt("thresholdPercent", 85).coerceIn(50, 99),
                    shouldBeDetected = obj.optBoolean("shouldBeDetected", true)
                )
            }
            "TIMER" -> SmartCondition.TimerCondition(
                id = id,
                name = name,
                durationMs = obj.optLong("durationMs", 3000L).coerceAtLeast(100L),
                restartWhenMatched = obj.optBoolean("restartWhenMatched", true)
            )
            "COUNTER" -> {
                val cmp = runCatching {
                    CounterComparison.valueOf(obj.optString("comparison", "GREATER_OR_EQUALS"))
                }.getOrDefault(CounterComparison.GREATER_OR_EQUALS)
                SmartCondition.CounterCondition(
                    id = id,
                    name = name,
                    counterName = obj.optString("counterName", "loop"),
                    comparison = cmp,
                    value = obj.optInt("value", 1)
                )
            }
            "BROADCAST" -> SmartCondition.BroadcastCondition(
                id = id,
                name = name,
                action = obj.optString("action")
            )
            else -> null
        }
    }

    private fun encodeSmartAction(act: SmartAction): JSONObject {
        val obj = JSONObject()
        obj.put("id", act.id)
        obj.put("name", act.name)
        when (act) {
            is SmartAction.ClickAction -> {
                obj.put("type", "CLICK")
                obj.put("clickOnDetected", act.clickOnDetected)
                obj.put("x", act.x)
                obj.put("y", act.y)
                obj.put("pressDurationMs", act.pressDurationMs)
            }
            is SmartAction.SwipeAction -> {
                obj.put("type", "SWIPE")
                obj.put("fromX", act.fromX)
                obj.put("fromY", act.fromY)
                obj.put("toX", act.toX)
                obj.put("toY", act.toY)
                obj.put("swipeDurationMs", act.swipeDurationMs)
                if (act.waypoints.isNotEmpty()) {
                    obj.put("waypoints", encodeWaypoints(act.waypoints))
                }
            }
            is SmartAction.PauseAction -> {
                obj.put("type", "PAUSE")
                obj.put("pauseDurationMs", act.pauseDurationMs)
            }
            is SmartAction.CounterOperationAction -> {
                obj.put("type", "COUNTER")
                obj.put("counterName", act.counterName)
                obj.put("operation", act.operation.name)
                obj.put("value", act.value)
                if (!act.valueCounterName.isNullOrBlank()) {
                    obj.put("valueCounterName", act.valueCounterName.trim())
                }
            }
            is SmartAction.ToggleEventAction -> {
                obj.put("type", "TOGGLE_EVENT")
                obj.put("targetEventId", act.targetEventId)
                obj.put("toggleType", act.toggleType.name)
                obj.put("stopScenario", act.stopScenario)
                obj.put("toggleAll", act.toggleAll)
                obj.put("toggleAllType", act.toggleAllType.name)
                val changesArr = JSONArray()
                act.effectiveChanges().forEach { ch ->
                    changesArr.put(
                        JSONObject().apply {
                            put("targetEventId", ch.targetEventId)
                            put("toggleType", ch.toggleType.name)
                        }
                    )
                }
                obj.put("changes", changesArr)
            }
            is SmartAction.IntentAction -> {
                obj.put("type", "INTENT")
                obj.put("action", act.action)
                obj.put("packageName", act.packageName)
                obj.put("className", act.className)
                obj.put("isBroadcast", act.isBroadcast)
                obj.put("flags", act.flags)
                if (act.extras.isNotEmpty()) {
                    val extrasObj = JSONObject()
                    act.extras.forEach { (k, v) ->
                        if (k.isNotBlank()) extrasObj.put(k, v)
                    }
                    obj.put("extras", extrasObj)
                }
            }
            is SmartAction.WriteTextAction -> {
                obj.put("type", "WRITE_TEXT")
                obj.put("text", act.text)
                obj.put("validateInput", act.validateInput)
            }
            is SmartAction.SystemAction -> {
                obj.put("type", "SYSTEM_ACTION")
                obj.put("systemType", act.type.name)
            }
            is SmartAction.NotificationAction -> {
                obj.put("type", "NOTIFICATION")
                obj.put("messageType", act.messageType.name)
                obj.put("message", act.message)
                obj.put("importance", act.importance.name)
            }
        }
        return obj
    }

    private fun decodeSmartAction(obj: JSONObject): SmartAction? {
        val id = obj.optString("id").ifBlank { newId() }
        val name = obj.optString("name").ifBlank { "Action" }
        return when (obj.optString("type")) {
            "CLICK" -> SmartAction.ClickAction(
                id = id,
                name = name,
                clickOnDetected = obj.optBoolean("clickOnDetected", true),
                x = obj.optInt("x", 540),
                y = obj.optInt("y", 960),
                pressDurationMs = obj.optLong("pressDurationMs", 50L).coerceIn(1L, 59_999L)
            )
            "SWIPE" -> SmartAction.SwipeAction(
                id = id,
                name = name,
                fromX = obj.optInt("fromX", 540),
                fromY = obj.optInt("fromY", 1400),
                toX = obj.optInt("toX", 540),
                toY = obj.optInt("toY", 500),
                swipeDurationMs = obj.optLong("swipeDurationMs", 350L).coerceIn(1L, 59_999L),
                waypoints = decodeWaypoints(obj.optJSONArray("waypoints"))
            )
            "PAUSE" -> SmartAction.PauseAction(
                id = id,
                name = name,
                pauseDurationMs = obj.optLong("pauseDurationMs", 1000L).coerceIn(1L, 3_600_000L)
            )
            "COUNTER" -> {
                val op = runCatching {
                    CounterOpType.valueOf(obj.optString("operation", "ADD"))
                }.getOrDefault(CounterOpType.ADD)
                val valRef = obj.optString("valueCounterName", "").trim().takeIf { it.isNotEmpty() }
                SmartAction.CounterOperationAction(
                    id = id,
                    name = name,
                    counterName = obj.optString("counterName", "loop"),
                    operation = op,
                    value = obj.optInt("value", 1),
                    valueCounterName = valRef
                )
            }
            "TOGGLE_EVENT" -> {
                val tType = runCatching {
                    EventToggleType.valueOf(obj.optString("toggleType", "TOGGLE"))
                }.getOrDefault(EventToggleType.TOGGLE)
                val legacyTargetId = obj.optString("targetEventId")
                val toggleAll = obj.optBoolean("toggleAll", false)
                val toggleAllType = runCatching {
                    EventToggleType.valueOf(obj.optString("toggleAllType", tType.name))
                }.getOrDefault(tType)
                val changesArr = obj.optJSONArray("changes")
                val changes = if (changesArr != null) {
                    val list = ArrayList<EventToggleChange>(changesArr.length())
                    for (i in 0 until changesArr.length()) {
                        val item = changesArr.optJSONObject(i) ?: continue
                        val eid = item.optString("targetEventId")
                        if (eid.isBlank()) continue
                        val cType = runCatching {
                            EventToggleType.valueOf(item.optString("toggleType", "TOGGLE"))
                        }.getOrDefault(EventToggleType.TOGGLE)
                        list.add(EventToggleChange(eid, cType))
                    }
                    list
                } else if (legacyTargetId.isNotBlank()) {
                    listOf(EventToggleChange(legacyTargetId, tType))
                } else {
                    emptyList()
                }
                SmartAction.ToggleEventAction(
                    id = id,
                    name = name,
                    targetEventId = legacyTargetId,
                    toggleType = tType,
                    stopScenario = obj.optBoolean("stopScenario", false),
                    toggleAll = toggleAll,
                    toggleAllType = toggleAllType,
                    changes = changes
                )
            }
            "INTENT" -> {
                val extrasMap = LinkedHashMap<String, String>()
                val extrasObj = obj.optJSONObject("extras")
                if (extrasObj != null) {
                    val keys = extrasObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k.isNotBlank()) {
                            extrasMap[k] = extrasObj.optString(k, "")
                        }
                    }
                }
                SmartAction.IntentAction(
                    id = id,
                    name = name,
                    action = obj.optString("action"),
                    packageName = obj.optString("packageName"),
                    className = obj.optString("className"),
                    // Old saved actions without explicit flag preserve broadcast=true; new ones persist false.
                    isBroadcast = obj.optBoolean("isBroadcast", true),
                    flags = obj.optInt("flags", 0),
                    extras = extrasMap
                )
            }
            "WRITE_TEXT" -> SmartAction.WriteTextAction(
                id = id,
                name = name,
                text = obj.optString("text", ""),
                validateInput = obj.optBoolean("validateInput", false)
            )
            "SYSTEM_ACTION" -> {
                val sysType = runCatching {
                    SystemActionType.valueOf(obj.optString("systemType", "BACK"))
                }.getOrDefault(SystemActionType.BACK)
                SmartAction.SystemAction(
                    id = id,
                    name = name,
                    type = sysType
                )
            }
            "NOTIFICATION" -> {
                val msgType = runCatching {
                    SmartNotificationMessageType.valueOf(obj.optString("messageType", "TEXT"))
                }.getOrDefault(SmartNotificationMessageType.TEXT)
                val imp = runCatching {
                    SmartNotificationImportance.valueOf(obj.optString("importance", "DEFAULT"))
                }.getOrDefault(SmartNotificationImportance.DEFAULT)
                SmartAction.NotificationAction(
                    id = id,
                    name = name,
                    messageType = msgType,
                    message = obj.optString("message", ""),
                    importance = imp
                )
            }
            else -> null
        }
    }

    private fun encodeWaypoints(waypoints: List<GestureMotionPoint>): JSONArray {
        val arr = JSONArray()
        waypoints.forEach { wp ->
            arr.put(JSONObject().apply {
                put("x", wp.x)
                put("y", wp.y)
                if (wp.waitMs > 0L) put("waitMs", wp.waitMs)
                if (wp.segmentDurationMs > 0L) put("segmentDurationMs", wp.segmentDurationMs)
            })
        }
        return arr
    }

    private fun decodeWaypoints(arr: JSONArray?): List<GestureMotionPoint> {
        if (arr == null || arr.length() == 0) return emptyList()
        val list = ArrayList<GestureMotionPoint>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            list.add(
                GestureMotionPoint(
                    x = item.optInt("x", 0).coerceAtLeast(0),
                    y = item.optInt("y", 0).coerceAtLeast(0),
                    waitMs = item.optLong("waitMs", 0L).coerceAtLeast(0L),
                    segmentDurationMs = item.optLong("segmentDurationMs", 0L).coerceAtLeast(0L)
                )
            )
        }
        return list
    }
}
