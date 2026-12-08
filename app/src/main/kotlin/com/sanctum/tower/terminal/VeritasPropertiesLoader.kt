package com.sanctum.tower.terminal

import android.content.Context
import com.termux.terminal.TerminalEmulator
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.Properties

/**
 * Loads Veritas terminal preferences from `$HOME/.Veritas/veritas.properties`.
 * Always invokes [VeritasStorageMigration.migrateIfNeeded] before reading so
 * legacy `.termux/termux.properties` installations migrate cleanly before init.
 */
data class VeritasProperties(
    val backKeyEscape: Boolean = false,
    val enforceCharBasedInput: Boolean = true,
    val ctrlSpaceWorkaround: Boolean = false,
    val cursorStyle: Int = TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE,
    val cursorBlinkRateMs: Int = DEFAULT_CURSOR_BLINK_RATE_MS,
    val bellBehavior: BellBehavior = BellBehavior.VIBRATE,
    val defaultWorkingDirectory: File? = null,
    val disableCmatrixSplash: Boolean? = null
) {
    enum class BellBehavior {
        VIBRATE,
        BEEP,
        IGNORE
    }

    companion object {
        const val DEFAULT_CURSOR_BLINK_RATE_MS = 500
    }
}

object VeritasPropertiesLoader {

    fun load(context: Context): VeritasProperties {
        val appCtx = context.applicationContext
        VeritasStorageMigration.migrateIfNeeded(appCtx)

        val propFile = SanctumTermuxConstants.hostVeritasPropertiesFile(appCtx)
        if (!propFile.isFile) {
            return VeritasProperties()
        }

        val props = Properties()
        runCatching {
            FileInputStream(propFile).bufferedReader(Charsets.UTF_8).use { reader ->
                props.load(reader)
            }
        }

        val backKeyEscape = props.getProperty("back-key")
            ?.trim()?.lowercase(Locale.ROOT) == "escape"

        val enforceCharBasedInput = parseBooleanOrDefault(
            props.getProperty("enforce-char-based-input"),
            defaultValue = true
        )

        val ctrlSpaceWorkaround = parseBooleanOrDefault(
            props.getProperty("ctrl-space-workaround"),
            defaultValue = false
        )

        val cursorStyle = when (props.getProperty("terminal-cursor-style")?.trim()?.lowercase(Locale.ROOT)) {
            "underline" -> TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE
            "bar" -> TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR
            "block" -> TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
            else -> TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE
        }

        val blinkRate = props.getProperty("terminal-cursor-blink-rate")?.trim()?.toIntOrNull()
            ?.let { if (it == 0) 0 else it.coerceIn(100, 2000) }
            ?: VeritasProperties.DEFAULT_CURSOR_BLINK_RATE_MS

        val bellBehavior = when (props.getProperty("bell-character")?.trim()?.lowercase(Locale.ROOT)) {
            "ignore" -> VeritasProperties.BellBehavior.IGNORE
            "beep" -> VeritasProperties.BellBehavior.BEEP
            else -> VeritasProperties.BellBehavior.VIBRATE
        }

        val rawWorkDir = props.getProperty("default-working-directory")?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedWorkDir = rawWorkDir?.let { path ->
            val resolved = if (path == "~" || path.startsWith("~/")) {
                val home = SanctumTermuxConstants.hostHomeDir(appCtx).absolutePath
                if (path == "~") home else "$home/${path.removePrefix("~/")}"
            } else {
                path
            }
            File(resolved).takeIf { it.isDirectory }
        }

        val disableCmatrixOverride = props.getProperty("disable-cmatrix")?.trim()?.lowercase(Locale.ROOT)?.let {
            when (it) {
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> null
            }
        }

        return VeritasProperties(
            backKeyEscape = backKeyEscape,
            enforceCharBasedInput = enforceCharBasedInput,
            ctrlSpaceWorkaround = ctrlSpaceWorkaround,
            cursorStyle = cursorStyle,
            cursorBlinkRateMs = blinkRate,
            bellBehavior = bellBehavior,
            defaultWorkingDirectory = resolvedWorkDir,
            disableCmatrixSplash = disableCmatrixOverride
        )
    }

    private fun parseBooleanOrDefault(raw: String?, defaultValue: Boolean): Boolean {
        return when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> defaultValue
        }
    }
}
