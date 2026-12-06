package com.sanctum.tower.permission

import com.sanctum.tower.utils.HTarget
import org.lsposed.hiddenapibypass.HiddenApiBypass

internal object AppOpEntryExtractor {

    private const val OP_FLAGS_ALL = 0x1f

    fun collectFromPackageOps(
        packageOpsList: List<*>?,
        outByCode: MutableMap<Int, AppOpSnapshot>,
        outByOpName: MutableMap<String, AppOpSnapshot>
    ) {
        if (packageOpsList == null) return
        for (pkgOps in packageOpsList) {
            if (pkgOps == null) continue
            val entries = invokeZeroArg<List<*>>(pkgOps, "getOps") ?: continue
            for (entry in entries) {
                if (entry == null) continue
                val modeInt = invokeZeroArg<Int>(entry, "getMode") ?: continue
                val opCode = runCatching { invokeZeroArg<Int>(entry, "getOp") }.getOrNull()
                val opStr = runCatching { invokeZeroArg<String>(entry, "getOpStr") }.getOrNull()
                val isRunning = runCatching { invokeZeroArg<Boolean>(entry, "isRunning") }.getOrDefault(false)

                val durationMs = extractDurationMs(entry)
                val acceptTimeMs = extractAcceptTimeMs(entry)

                val snapshot = AppOpSnapshot(
                    opCode = opCode,
                    opName = opStr,
                    mode = AppOpMode.fromModeInt(modeInt),
                    durationMs = durationMs,
                    acceptTimeMs = acceptTimeMs,
                    isRunning = isRunning == true
                )
                if (opCode != null && opCode >= 0) {
                    outByCode[opCode] = snapshot
                }
                if (!opStr.isNullOrBlank()) {
                    outByOpName[opStr] = snapshot
                }
            }
        }
    }

    private fun extractDurationMs(entry: Any): Long {
        if (HTarget.Q) {
            val lastDur = invokeIntArg<Number>(entry, "getLastDuration", OP_FLAGS_ALL)?.toLong()
            if (lastDur != null && lastDur > 0L) return lastDur
            val fgDur = invokeIntArg<Number>(entry, "getLastForegroundDuration", OP_FLAGS_ALL)?.toLong() ?: -1L
            val bgDur = invokeIntArg<Number>(entry, "getLastBackgroundDuration", OP_FLAGS_ALL)?.toLong() ?: -1L
            val combined = maxOf(fgDur, bgDur)
            if (combined > 0L) return combined
        }
        val legacy = invokeZeroArg<Number>(entry, "getDuration")?.toLong() ?: -1L
        return if (legacy > 0L) legacy else -1L
    }

    private fun extractAcceptTimeMs(entry: Any): Long {
        var best = 0L
        if (HTarget.Q) {
            val access = invokeIntArg<Number>(entry, "getLastAccessTime", OP_FLAGS_ALL)?.toLong() ?: 0L
            val fg = invokeIntArg<Number>(entry, "getLastAccessForegroundTime", OP_FLAGS_ALL)?.toLong() ?: 0L
            val bg = invokeIntArg<Number>(entry, "getLastAccessBackgroundTime", OP_FLAGS_ALL)?.toLong() ?: 0L
            best = maxOf(access, fg, bg)
        }
        if (best <= 0L) {
            best = invokeZeroArg<Number>(entry, "getTime")?.toLong() ?: 0L
        }
        return if (best > 0L) best else 0L
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> invokeZeroArg(target: Any, methodName: String): T? = runCatching {
        if (HTarget.P) {
            HiddenApiBypass.invoke(target::class.java, target, methodName) as? T
        } else {
            target::class.java.getMethod(methodName).invoke(target) as? T
        }
    }.getOrNull()

    @Suppress("UNCHECKED_CAST")
    private fun <T> invokeIntArg(target: Any, methodName: String, arg: Int): T? = runCatching {
        if (HTarget.P) {
            HiddenApiBypass.invoke(target::class.java, target, methodName, arg) as? T
        } else {
            target::class.java.getMethod(methodName, Int::class.javaPrimitiveType).invoke(target, arg) as? T
        }
    }.getOrNull()
}
