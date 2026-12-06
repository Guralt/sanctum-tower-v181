package com.sanctum.tower.utils

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.sanctum.tower.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object CrashLogger {
    private const val CRASH_DIR = "crash_logs"
    private const val MAX_LOGS = 10
    private const val MAX_LOGCAT_LINES = 250
    private const val MAX_LOGCAT_CHARS = 48_000

    data class LogcatCrashResult(
        val hasReadLogsPermission: Boolean,
        val output: String,
        val error: String?
    )

    data class CrashDiagnosticsReport(
        val javaLogsText: String,
        val javaLogCount: Int,
        val hasReadLogsPermission: Boolean,
        val fullReportText: String
    )

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                writeCrashLog(appContext, thread, throwable)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    private fun crashDir(context: Context): File =
        File(context.applicationContext.filesDir, CRASH_DIR)

    private fun writeCrashLog(context: Context, thread: Thread, throwable: Throwable) {
        val dir = crashDir(context).apply {
            if (!exists()) mkdirs()
        }
        val now = System.currentTimeMillis()
        val fileStamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(now))
        val displayTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date(now))
        val targetFile = File(dir, "crash_$fileStamp.txt")

        val content = buildString {
            appendLine("Sanctum Tower Crash Log")
            appendLine("Time: $displayTime")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) / ${BuildConfig.APPLICATION_ID}")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Thread: ${thread.name} (id=${thread.id})")
            appendLine()
            append(throwable.stackTraceToString())
        }
        targetFile.writeText(content)
        pruneOldLogs(dir)
    }

    private fun pruneOldLogs(dir: File) {
        val files = dir.listFiles { file ->
            file.isFile && file.name.endsWith(".txt")
        }?.sortedWith(
            compareByDescending<File> { it.lastModified() }.thenByDescending { it.name }
        ) ?: return

        if (files.size > MAX_LOGS) {
            files.drop(MAX_LOGS).forEach { runCatching { it.delete() } }
        }
    }

    fun getLogFiles(context: Context): List<File> {
        val dir = crashDir(context)
        if (!dir.exists()) return emptyList()
        return dir.listFiles { file ->
            file.isFile && file.name.endsWith(".txt")
        }?.sortedWith(
            compareByDescending<File> { it.lastModified() }.thenByDescending { it.name }
        ) ?: emptyList()
    }

    fun readCombinedLogs(context: Context): String {
        val files = getLogFiles(context)
        if (files.isEmpty()) return ""
        return buildString {
            files.forEachIndexed { index, file ->
                if (index > 0) {
                    appendLine()
                    appendLine("========================================")
                    appendLine()
                }
                runCatching { file.readText() }.getOrNull()?.let { append(it.trimEnd()) }
            }
        }
    }

    fun clearLogs(context: Context): Boolean {
        val files = getLogFiles(context)
        var allDeleted = true
        files.forEach { file ->
            if (!runCatching { file.delete() }.getOrDefault(false)) {
                allDeleted = false
            }
        }
        return allDeleted
    }

    fun hasReadLogsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.READ_LOGS
        ) == PackageManager.PERMISSION_GRANTED

    fun readLogcatCrashBuffer(
        context: Context,
        maxLines: Int = MAX_LOGCAT_LINES
    ): LogcatCrashResult {
        val hasPerm = hasReadLogsPermission(context)
        val appPids = collectKnownAppPids(context.applicationContext)
        val appId = BuildConfig.APPLICATION_ID
        var process: Process? = null
        return try {
            process = ProcessBuilder(
                "logcat", "-b", "crash", "-d", "-v", "threadtime", "-t", maxLines.toString()
            )
                .redirectErrorStream(true)
                .start()

            val lines = ArrayDeque<String>(maxLines)
            var totalChars = 0
            var currentPidMatched = false
            process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    if (line.startsWith("--------- beginning of")) {
                        line = reader.readLine()
                        continue
                    }
                    val pid = extractThreadtimePid(line)
                    val lineBelongsToApp = when {
                        pid != null && pid in appPids -> {
                            currentPidMatched = true
                            true
                        }
                        line.contains(appId) -> {
                            if (pid != null) appPids.add(pid)
                            currentPidMatched = true
                            true
                        }
                        pid == null && currentPidMatched -> true
                        else -> {
                            if (pid != null) currentPidMatched = false
                            false
                        }
                    }
                    if (!lineBelongsToApp) {
                        line = reader.readLine()
                        continue
                    }
                    if (lines.size >= maxLines) {
                        val removed = lines.removeFirst()
                        totalChars -= removed.length + 1
                    }
                    lines.addLast(line)
                    totalChars += line.length + 1
                    while (totalChars > MAX_LOGCAT_CHARS && lines.size > 1) {
                        val removed = lines.removeFirst()
                        totalChars -= removed.length + 1
                    }
                    line = reader.readLine()
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                process.waitFor(2, TimeUnit.SECONDS)
            } else {
                process.waitFor()
            }

            val rawOutput = lines.joinToString("\n").trim()
            LogcatCrashResult(
                hasReadLogsPermission = hasPerm,
                output = rawOutput,
                error = null
            )
        } catch (e: Exception) {
            LogcatCrashResult(
                hasReadLogsPermission = hasPerm,
                output = "",
                error = e.message ?: "Failed to read logcat crash buffer"
            )
        } finally {
            runCatching { process?.destroy() }
        }
    }

    private fun collectKnownAppPids(context: Context): MutableSet<Int> {
        val pids = HashSet<Int>()
        pids.add(android.os.Process.myPid())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                am?.getHistoricalProcessExitReasons(context.packageName, 0, 10)?.forEach { info ->
                    if (info.pid > 0) pids.add(info.pid)
                }
            }
        }
        return pids
    }

    private fun extractThreadtimePid(line: String): Int? {
        // threadtime format: "MM-DD HH:MM:SS.mmm  PID  TID L TAG: msg"
        if (line.length < 20) return null
        val c1 = line.getOrNull(2)
        val c2 = line.getOrNull(5)
        if (c1 != '-' || c2 != ' ') return null
        var i = 18
        while (i < line.length && line[i] == ' ') i++
        val start = i
        while (i < line.length && line[i].isDigit()) i++
        if (i <= start) return null
        return line.substring(start, i).toIntOrNull()
    }

    fun readProcessExitReasons(context: Context, maxCount: Int = 5): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ""
        }
        return runCatching {
            readProcessExitReasonsApi30(context.applicationContext, maxCount)
        }.getOrDefault("")
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun readProcessExitReasonsApi30(context: Context, maxCount: Int): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return ""
        val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, maxCount)
        if (reasons.isEmpty()) return ""
        val relevant = reasons.filter { info ->
            info.reason == ApplicationExitInfo.REASON_CRASH ||
                info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                info.reason == ApplicationExitInfo.REASON_SIGNALED ||
                info.reason == ApplicationExitInfo.REASON_ANR
        }
        if (relevant.isEmpty()) return ""

        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
        return buildString {
            relevant.forEachIndexed { idx, info ->
                if (idx > 0) appendLine("---")
                val reasonLabel = when (info.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "CRASH (Java)"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE (fdsan / native abort)"
                    ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
                    ApplicationExitInfo.REASON_ANR -> "ANR"
                    else -> "REASON_${info.reason}"
                }
                appendLine("Time: ${fmt.format(Date(info.timestamp))}")
                appendLine("Reason: $reasonLabel (status=${info.status}, pid=${info.pid})")
                val desc = info.description?.trim()
                if (!desc.isNullOrEmpty()) {
                    appendLine("Description: $desc")
                }
            }
        }.trim()
    }

    fun buildDiagnosticsReport(
        context: Context,
        includeLogcat: Boolean = true
    ): CrashDiagnosticsReport {
        val appCtx = context.applicationContext
        val javaFiles = getLogFiles(appCtx)
        val javaLogs = readCombinedLogs(appCtx)
        val hasReadLogs = hasReadLogsPermission(appCtx)
        val exitReasons = readProcessExitReasons(appCtx)
        val logcatResult = if (includeLogcat) readLogcatCrashBuffer(appCtx) else null

        val report = buildString {
            appendLine("Sanctum Tower Crash Diagnostics")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) / ${BuildConfig.APPLICATION_ID}")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine()
            appendLine("=== Native Aborts (fdsan / SIGABRT) Notice ===")
            appendLine("This local Java logger (filesDir/crash_logs/) only records uncaught JVM/Kotlin exceptions.")
            appendLine("Native aborts (such as fdsan fd collisions or SIGABRT inside VpnService.protect / wireguard-go) kill the process immediately and are NOT captured in crash_logs/.")
            appendLine()

            if (exitReasons.isNotEmpty()) {
                appendLine("=== Recent Process Exit Reasons (Android 11+) ===")
                appendLine(exitReasons)
                appendLine()
            }

            appendLine("=== Logcat Crash Buffer (logcat -b crash -d) ===")
            appendLine("READ_LOGS permission: ${if (hasReadLogs) "GRANTED" else "NOT GRANTED"}")
            if (logcatResult != null) {
                val meaningfulLines = logcatResult.output
                    .lineSequence()
                    .map { it.trimEnd() }
                    .filter { it.isNotBlank() && !it.startsWith("--------- beginning of") }
                    .toList()
                when {
                    logcatResult.error != null -> {
                        appendLine("Error running logcat: ${logcatResult.error}")
                    }
                    meaningfulLines.isNotEmpty() -> {
                        appendLine(logcatResult.output)
                    }
                    !hasReadLogs -> {
                        appendLine("No prior-process crash entries accessible without READ_LOGS.")
                        appendLine("Android prevents unprivileged apps from reading crash logs from an earlier dead process.")
                        appendLine("To enable one-tap logcat export (or pull via ADB/LADB):")
                        appendLine("  adb shell pm grant ${BuildConfig.APPLICATION_ID} android.permission.READ_LOGS")
                        appendLine("Or capture directly via ADB/LADB:")
                        appendLine("  adb logcat -b crash -d > crash.txt")
                    }
                    else -> {
                        appendLine("No crash entries currently present in the logcat crash buffer.")
                    }
                }
            }
            appendLine()

            appendLine("=== Java CrashLogger Files (${javaFiles.size}) ===")
            if (javaLogs.isBlank()) {
                appendLine("No local Java crash logs recorded.")
            } else {
                appendLine(javaLogs)
            }
        }.trimEnd()

        return CrashDiagnosticsReport(
            javaLogsText = javaLogs,
            javaLogCount = javaFiles.size,
            hasReadLogsPermission = hasReadLogs,
            fullReportText = report
        )
    }
}
