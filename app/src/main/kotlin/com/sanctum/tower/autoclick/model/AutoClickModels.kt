package com.sanctum.tower.autoclick.model

import java.util.UUID

enum class ScenarioMode {
    REGULAR,
    SMART
}

enum class ConditionOperator {
    AND,
    OR
}

enum class DetectionAreaMode {
    WHOLE_SCREEN,
    IN_AREA,
    EXACT
}

enum class CounterComparison {
    EQUALS,
    LOWER,
    LOWER_OR_EQUALS,
    GREATER,
    GREATER_OR_EQUALS;

    fun symbol(): String = when (this) {
        EQUALS -> "="
        LOWER -> "<"
        LOWER_OR_EQUALS -> "<="
        GREATER -> ">"
        GREATER_OR_EQUALS -> ">="
    }
}

enum class CounterOpType {
    ADD,
    MINUS,
    SET;

    fun symbol(): String = when (this) {
        ADD -> "+="
        MINUS -> "-="
        SET -> "="
    }
}

enum class EventToggleType {
    ENABLE,
    DISABLE,
    TOGGLE;

    fun symbol(): String = when (this) {
        ENABLE -> "✓"
        TOGGLE -> "↻"
        DISABLE -> "✗"
    }
}

enum class SystemActionType {
    BACK,
    HOME,
    RECENT_APPS
}

enum class SmartNotificationMessageType {
    TEXT
}

enum class SmartNotificationImportance {
    LOW,
    DEFAULT,
    HIGH
}

data class EventToggleChange(
    val targetEventId: String,
    val toggleType: EventToggleType = EventToggleType.TOGGLE
)

data class GestureMotionPoint(
    val x: Int,
    val y: Int,
    val waitMs: Long = 0L,
    val segmentDurationMs: Long = 0L
)

sealed class RegularAction {
    abstract val id: String
    abstract val name: String
    abstract val repeatCount: Int
    abstract val isInfinite: Boolean
    abstract val repeatDelayMs: Long

    data class Click(
        override val id: String = newId(),
        override val name: String = "Click",
        val x: Int = 540,
        val y: Int = 960,
        val pressDurationMs: Long = 50L,
        override val repeatCount: Int = 1,
        override val isInfinite: Boolean = false,
        override val repeatDelayMs: Long = 0L
    ) : RegularAction()

    data class Swipe(
        override val id: String = newId(),
        override val name: String = "Swipe",
        val fromX: Int = 540,
        val fromY: Int = 1400,
        val toX: Int = 540,
        val toY: Int = 500,
        val swipeDurationMs: Long = 350L,
        val waypoints: List<GestureMotionPoint> = emptyList(),
        override val repeatCount: Int = 1,
        override val isInfinite: Boolean = false,
        override val repeatDelayMs: Long = 0L
    ) : RegularAction()

    data class Pause(
        override val id: String = newId(),
        override val name: String = "Pause",
        val pauseDurationMs: Long = 1000L,
        override val repeatCount: Int = 1,
        override val isInfinite: Boolean = false,
        override val repeatDelayMs: Long = 0L
    ) : RegularAction()
}

sealed class SmartCondition {
    abstract val id: String
    abstract val name: String

    data class ImageCondition(
        override val id: String = newId(),
        override val name: String = "Image",
        val templatePath: String = "",
        val width: Int = 0,
        val height: Int = 0,
        val detectionAreaMode: DetectionAreaMode = DetectionAreaMode.WHOLE_SCREEN,
        val areaLeft: Int = 0,
        val areaTop: Int = 0,
        val areaRight: Int = 0,
        val areaBottom: Int = 0,
        val thresholdPercent: Int = 85,
        val shouldBeDetected: Boolean = true
    ) : SmartCondition()

    data class TimerCondition(
        override val id: String = newId(),
        override val name: String = "Timer",
        val durationMs: Long = 3000L,
        val restartWhenMatched: Boolean = true
    ) : SmartCondition()

    data class CounterCondition(
        override val id: String = newId(),
        override val name: String = "Counter",
        val counterName: String = "loop",
        val comparison: CounterComparison = CounterComparison.GREATER_OR_EQUALS,
        val value: Int = 1
    ) : SmartCondition()

    data class BroadcastCondition(
        override val id: String = newId(),
        override val name: String = "Broadcast",
        val action: String = ""
    ) : SmartCondition()
}

sealed class SmartAction {
    abstract val id: String
    abstract val name: String

    data class ClickAction(
        override val id: String = newId(),
        override val name: String = "Click",
        val clickOnDetected: Boolean = true,
        val x: Int = 540,
        val y: Int = 960,
        val pressDurationMs: Long = 50L
    ) : SmartAction()

    data class SwipeAction(
        override val id: String = newId(),
        override val name: String = "Swipe",
        val fromX: Int = 540,
        val fromY: Int = 1400,
        val toX: Int = 540,
        val toY: Int = 500,
        val swipeDurationMs: Long = 350L,
        val waypoints: List<GestureMotionPoint> = emptyList()
    ) : SmartAction()

    data class PauseAction(
        override val id: String = newId(),
        override val name: String = "Pause",
        val pauseDurationMs: Long = 1000L
    ) : SmartAction()

    data class CounterOperationAction(
        override val id: String = newId(),
        override val name: String = "Counter",
        val counterName: String = "loop",
        val operation: CounterOpType = CounterOpType.ADD,
        val value: Int = 1,
        val valueCounterName: String? = null
    ) : SmartAction()

    data class ToggleEventAction(
        override val id: String = newId(),
        override val name: String = "Flow",
        val targetEventId: String = "",
        val toggleType: EventToggleType = EventToggleType.TOGGLE,
        val stopScenario: Boolean = false,
        val toggleAll: Boolean = false,
        val toggleAllType: EventToggleType = EventToggleType.TOGGLE,
        val changes: List<EventToggleChange> = emptyList()
    ) : SmartAction() {
        fun effectiveChanges(): List<EventToggleChange> = when {
            changes.isNotEmpty() -> changes
            targetEventId.isNotBlank() -> listOf(EventToggleChange(targetEventId, toggleType))
            else -> emptyList()
        }
    }

    data class IntentAction(
        override val id: String = newId(),
        override val name: String = "Intent",
        val action: String = "",
        val packageName: String = "",
        val className: String = "",
        val isBroadcast: Boolean = false,
        val flags: Int = 0,
        val extras: Map<String, String> = emptyMap()
    ) : SmartAction()

    data class WriteTextAction(
        override val id: String = newId(),
        override val name: String = "Write text",
        val text: String = "",
        val validateInput: Boolean = false
    ) : SmartAction()

    data class SystemAction(
        override val id: String = newId(),
        override val name: String = "System action",
        val type: SystemActionType = SystemActionType.BACK
    ) : SmartAction()

    data class NotificationAction(
        override val id: String = newId(),
        override val name: String = "Notification",
        val messageType: SmartNotificationMessageType = SmartNotificationMessageType.TEXT,
        val message: String = "",
        val importance: SmartNotificationImportance = SmartNotificationImportance.DEFAULT
    ) : SmartAction()
}

fun SmartAction.deepCopyWithNewId(): SmartAction = when (this) {
    is SmartAction.ClickAction -> copy(id = newId())
    is SmartAction.SwipeAction -> copy(
        id = newId(),
        waypoints = waypoints.map { it.copy() }
    )
    is SmartAction.PauseAction -> copy(id = newId())
    is SmartAction.CounterOperationAction -> copy(id = newId())
    is SmartAction.ToggleEventAction -> copy(
        id = newId(),
        changes = changes.map { it.copy() }
    )
    is SmartAction.IntentAction -> copy(
        id = newId(),
        extras = LinkedHashMap(extras)
    )
    is SmartAction.WriteTextAction -> copy(id = newId())
    is SmartAction.SystemAction -> copy(id = newId())
    is SmartAction.NotificationAction -> copy(id = newId())
}

data class CounterUsageSite(
    val eventId: String,
    val eventName: String,
    val summary: String,
    val conditionId: String? = null,
    val actionId: String? = null
)

data class CounterUsageRef(
    val counterName: String,
    val usages: List<CounterUsageSite>
)

object SmartScenarioCounters {
    private val templateCounterRegex = Regex("\\{([^{}]+)\\}")

    fun extractCounterNames(scenario: AutoClickScenario.SmartScenario?): List<String> =
        extractCounters(scenario).map { it.counterName }

    fun extractCounters(scenario: AutoClickScenario.SmartScenario?): List<CounterUsageRef> {
        if (scenario == null) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<CounterUsageSite>>()

        fun addUsage(rawName: String?, site: CounterUsageSite) {
            val trimmed = rawName?.trim().orEmpty()
            if (trimmed.isEmpty()) return
            grouped.getOrPut(trimmed) { ArrayList() }.add(site)
        }

        scenario.events.forEach { ev ->
            val evLabel = ev.name.ifBlank { "Event" }
            ev.conditions.filterIsInstance<SmartCondition.CounterCondition>().forEach { cond ->
                addUsage(
                    cond.counterName,
                    CounterUsageSite(
                        eventId = ev.id,
                        eventName = evLabel,
                        summary = "${cond.name.ifBlank { "Counter" }} (${cond.comparison.symbol()} ${cond.value})",
                        conditionId = cond.id
                    )
                )
            }
            ev.actions.forEach { act ->
                when (act) {
                    is SmartAction.CounterOperationAction -> {
                        val rhs = act.valueCounterName?.takeIf { it.isNotBlank() }?.let { "{$it}" }
                            ?: act.value.toString()
                        addUsage(
                            act.counterName,
                            CounterUsageSite(
                                eventId = ev.id,
                                eventName = evLabel,
                                summary = "${act.name.ifBlank { "Counter" }} (${act.operation.symbol()} $rhs)",
                                actionId = act.id
                            )
                        )
                        if (!act.valueCounterName.isNullOrBlank()) {
                            addUsage(
                                act.valueCounterName,
                                CounterUsageSite(
                                    eventId = ev.id,
                                    eventName = evLabel,
                                    summary = "${act.name.ifBlank { "Counter" }} (value for ${act.counterName})",
                                    actionId = act.id
                                )
                            )
                        }
                    }
                    is SmartAction.WriteTextAction -> {
                        templateCounterRegex.findAll(act.text).forEach { match ->
                            addUsage(
                                match.groupValues[1],
                                CounterUsageSite(
                                    eventId = ev.id,
                                    eventName = evLabel,
                                    summary = "${act.name.ifBlank { "Write text" }} (placeholder)",
                                    actionId = act.id
                                )
                            )
                        }
                    }
                    is SmartAction.NotificationAction -> {
                        templateCounterRegex.findAll(act.message).forEach { match ->
                            addUsage(
                                match.groupValues[1],
                                CounterUsageSite(
                                    eventId = ev.id,
                                    eventName = evLabel,
                                    summary = "${act.name.ifBlank { "Notification" }} (placeholder)",
                                    actionId = act.id
                                )
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }

        return grouped.entries
            .sortedBy { it.key.lowercase() }
            .map { (name, sites) -> CounterUsageRef(name, sites) }
    }

    fun resolvePlaceholders(template: String, counters: Map<String, Int>): String {
        if (!template.contains('{')) return template
        return templateCounterRegex.replace(template) { match ->
            val key = match.groupValues[1].trim()
            (counters[key] ?: 0).toString()
        }
    }
}

data class SmartEvent(
    val id: String = newId(),
    val name: String,
    val priority: Int = 0,
    val enabledOnStart: Boolean = true,
    val conditionOperator: ConditionOperator = ConditionOperator.AND,
    val retriggerDelayMs: Long = 1000L,
    val conditions: List<SmartCondition> = emptyList(),
    val actions: List<SmartAction> = emptyList()
)

sealed class AutoClickScenario {
    abstract val id: String
    abstract val name: String
    abstract val mode: ScenarioMode
    abstract val updatedAtMs: Long

    data class RegularScenario(
        override val id: String = newId(),
        override val name: String,
        val intervalMs: Long = 500L,
        val repeatCount: Int = 1,
        val repeatUnlimited: Boolean = false,
        val maxDurationMinutes: Int = 1,
        val maxDurationUnlimited: Boolean = true,
        val randomize: Boolean = false,
        val steps: List<RegularAction> = listOf(RegularAction.Click()),
        override val updatedAtMs: Long = System.currentTimeMillis()
    ) : AutoClickScenario() {
        override val mode: ScenarioMode get() = ScenarioMode.REGULAR
    }

    data class SmartScenario(
        override val id: String = newId(),
        override val name: String,
        val detectionQualityPx: Int = 1200,
        val maxDurationMinutes: Int = 1,
        val maxDurationUnlimited: Boolean = true,
        val randomize: Boolean = false,
        val keepScreenOn: Boolean = false,
        val overlayOpacityPercent: Int = 100,
        val events: List<SmartEvent> = emptyList(),
        override val updatedAtMs: Long = System.currentTimeMillis()
    ) : AutoClickScenario() {
        override val mode: ScenarioMode get() = ScenarioMode.SMART
    }

    fun requiresScreenCapture(): Boolean = when (this) {
        is RegularScenario -> false
        is SmartScenario -> events.any { ev ->
            ev.conditions.any { it is SmartCondition.ImageCondition }
        }
    }
}

enum class EngineRunState {
    IDLE,
    READY,
    RUNNING,
    PAUSED
}

data class AutoClickRuntimeStatus(
    val state: EngineRunState = EngineRunState.IDLE,
    val scenarioId: String? = null,
    val scenarioName: String = "",
    val scenarioMode: ScenarioMode = ScenarioMode.REGULAR,
    val cycleCount: Int = 0,
    val lastMatchLabel: String = "",
    val lastMatchTimeMs: Long = 0L,
    val lastImageConfidencePercent: Int? = null,
    val lastImageConditionName: String = "",
    val runtimeWarning: String = "",
    val projectionActive: Boolean = false
)

fun newId(): String = UUID.randomUUID().toString()
