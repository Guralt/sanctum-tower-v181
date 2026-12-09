package com.sanctum.tower.dimmer

import android.content.Context
import com.sanctum.tower.HailApp
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.service.AutoClickAccessibilityService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class DimmerStyle {
    EDGE_VIGNETTE,
    FULL_DIM
}

enum class DimmerOverlayMode {
    OFF,
    ACCESSIBILITY_SYSTEM,
    STANDARD_APP
}

enum class AccessibilityOverlayHealth {
    OFF,
    ON_HEALTHY,
    ON_ERROR
}

data class DimmerConfig(
    val intensityPercent: Int = DimmerPreferences.DEFAULT_INTENSITY,
    val style: DimmerStyle = DimmerStyle.EDGE_VIGNETTE
)

data class DimmerRuntimeState(
    val isActive: Boolean = false,
    val activeMode: DimmerOverlayMode = DimmerOverlayMode.OFF
)

object DimmerPreferences {
    private const val PREFS_NAME = "sanctum_dimmer_prefs"
    private const val KEY_INTENSITY = "dimmer_intensity_percent"
    private const val KEY_STYLE = "dimmer_style"

    const val MIN_INTENSITY = 5
    const val MAX_INTENSITY = 90
    const val DEFAULT_INTENSITY = 35

    private val lock = Any()

    @Volatile
    private var initialized = false

    private val _configFlow = MutableStateFlow(DimmerConfig())
    val configFlow: StateFlow<DimmerConfig> = _configFlow.asStateFlow()

    private val _runtimeFlow = MutableStateFlow(DimmerRuntimeState())
    val runtimeFlow: StateFlow<DimmerRuntimeState> = _runtimeFlow.asStateFlow()

    private val _accessibilityErrorFlow = MutableStateFlow<String?>(null)
    val accessibilityErrorFlow: StateFlow<String?> = _accessibilityErrorFlow.asStateFlow()

    fun getConfig(context: Context = HailApp.app): DimmerConfig {
        if (!initialized) {
            synchronized(lock) {
                if (!initialized) {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val intensity = prefs.getInt(KEY_INTENSITY, DEFAULT_INTENSITY)
                        .coerceIn(MIN_INTENSITY, MAX_INTENSITY)
                    val styleName = prefs.getString(KEY_STYLE, DimmerStyle.EDGE_VIGNETTE.name)
                    val style = runCatching {
                        DimmerStyle.valueOf(styleName ?: DimmerStyle.EDGE_VIGNETTE.name)
                    }.getOrDefault(DimmerStyle.EDGE_VIGNETTE)
                    _configFlow.value = DimmerConfig(
                        intensityPercent = intensity,
                        style = style
                    )
                    initialized = true
                }
            }
        }
        return _configFlow.value
    }

    fun updateConfig(context: Context = HailApp.app, transform: (DimmerConfig) -> DimmerConfig): DimmerConfig {
        val current = getConfig(context)
        val raw = transform(current)
        val sanitized = raw.copy(
            intensityPercent = raw.intensityPercent.coerceIn(MIN_INTENSITY, MAX_INTENSITY)
        )
        synchronized(lock) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_INTENSITY, sanitized.intensityPercent)
                .putString(KEY_STYLE, sanitized.style.name)
                .apply()
            _configFlow.value = sanitized
            initialized = true
        }
        return sanitized
    }

    fun updateRuntimeState(isActive: Boolean, activeMode: DimmerOverlayMode) {
        _runtimeFlow.value = DimmerRuntimeState(
            isActive = isActive,
            activeMode = activeMode
        )
    }

    fun reportAccessibilityOverlayError(reason: String?) {
        _accessibilityErrorFlow.value = reason?.takeIf { it.isNotBlank() } ?: "Overlay attach failed"
    }

    fun clearAccessibilityOverlayError() {
        _accessibilityErrorFlow.value = null
    }

    fun evaluateAccessibilityHealth(context: Context = HailApp.app): AccessibilityOverlayHealth {
        val running = AutoClickAccessibilityService.isRunning()
        val enabledInSettings = AutoClickPermissions.isAccessibilityEnabledInSettings(context)
        val hasError = _accessibilityErrorFlow.value != null
        return when {
            running && !hasError -> AccessibilityOverlayHealth.ON_HEALTHY
            hasError || (enabledInSettings && !running) -> AccessibilityOverlayHealth.ON_ERROR
            else -> AccessibilityOverlayHealth.OFF
        }
    }
}
