package com.sanctum.tower.autoclick.engine

import android.content.Context
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.detection.BitmapTemplateMatcher
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.SmartCondition
import java.io.File

data class SmartValidationResult(
    val errors: List<String> = emptyList(),
    val requiresCaptureGrant: Boolean = false
) {
    val isValid: Boolean get() = errors.isEmpty()

    fun combinedErrorMessage(): String = errors.joinToString("\n")
}

object SmartScenarioValidator {

    fun validate(
        context: Context,
        scenario: AutoClickScenario.SmartScenario
    ): SmartValidationResult {
        val errors = ArrayList<String>()

        if (scenario.events.isEmpty()) {
            errors.add(context.getString(R.string.autoclick_neural_warn_no_events))
            return SmartValidationResult(errors = errors, requiresCaptureGrant = false)
        }

        val enabledEvents = scenario.events.filter { it.enabledOnStart }
        if (enabledEvents.isEmpty()) {
            errors.add(context.getString(R.string.autoclick_neural_warn_no_enabled_events))
            return SmartValidationResult(errors = errors, requiresCaptureGrant = false)
        }

        enabledEvents.forEach { ev ->
            val evLabel = ev.name.ifBlank { context.getString(R.string.autoclick_event_default_name, 1) }
            if (ev.conditions.isEmpty()) {
                if (ev.actions.isNotEmpty()) {
                    errors.add(
                        context.getString(R.string.autoclick_neural_warn_event_no_condition_actions, evLabel)
                    )
                } else {
                    errors.add(
                        context.getString(R.string.autoclick_neural_warn_event_no_condition, evLabel)
                    )
                }
            }

            ev.conditions.filterIsInstance<SmartCondition.ImageCondition>().forEach { img ->
                val condLabel = img.name.ifBlank { context.getString(R.string.autoclick_cond_image) }
                if (img.templatePath.isBlank() || !File(img.templatePath).isFile) {
                    errors.add(
                        context.getString(
                            R.string.autoclick_neural_warn_template_missing,
                            condLabel,
                            evLabel
                        )
                    )
                } else if (!BitmapTemplateMatcher.canDecodeTemplate(img.templatePath)) {
                    errors.add(
                        context.getString(
                            R.string.autoclick_neural_warn_template_unreadable,
                            condLabel,
                            evLabel
                        )
                    )
                }
            }
        }

        val needsCapture = enabledEvents.any { ev ->
            ev.conditions.any { it is SmartCondition.ImageCondition }
        }

        return SmartValidationResult(
            errors = errors,
            requiresCaptureGrant = needsCapture
        )
    }
}
