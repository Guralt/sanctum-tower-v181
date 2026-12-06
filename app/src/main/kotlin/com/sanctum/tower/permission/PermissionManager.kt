package com.sanctum.tower.permission

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import androidx.core.content.getSystemService
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.app.HailData
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HPolicy
import com.sanctum.tower.utils.HShell
import com.sanctum.tower.utils.HShizuku
import com.sanctum.tower.utils.HTarget
import rikka.shizuku.Shizuku

object PermissionManager {

    private val APPOPS_LINE_REGEX = Regex("^\\s*(?:Uid mode:\\s*)?([A-Z0-9_]+)\\s*:\\s*([a-zA-Z]+)(.*)$")
    private val CLI_TIME_REGEX = Regex("(?:^|;|\\s)time=\\+([^;\\s]+)\\s+ago")
    private val CLI_DURATION_REGEX = Regex("(?:^|;|\\s)duration=\\+([^;\\s]+)")
    private val DURATION_TOKEN_REGEX = Regex("(\\d+)(d|h|m|s|ms)")

    fun resolvePrivilegeStatus(): PrivilegeStatus {
        val workingMode = HailData.workingMode
        return when {
            workingMode.startsWith(HailData.SHIZUKU) -> {
                val ready = runCatching {
                    Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
                if (ready) {
                    PrivilegeStatus(
                        backend = PrivilegeBackend.SHIZUKU,
                        canTogglePermissions = true,
                        canToggleAppOps = true
                    )
                } else {
                    PrivilegeStatus(
                        backend = PrivilegeBackend.READ_ONLY,
                        canTogglePermissions = false,
                        canToggleAppOps = false
                    )
                }
            }

            workingMode.startsWith(HailData.SU) || workingMode.startsWith(HailData.JAILBREAK) -> {
                if (HShell.checkSU) {
                    PrivilegeStatus(
                        backend = PrivilegeBackend.ROOT,
                        canTogglePermissions = true,
                        canToggleAppOps = true
                    )
                } else {
                    PrivilegeStatus(
                        backend = PrivilegeBackend.READ_ONLY,
                        canTogglePermissions = false,
                        canToggleAppOps = false
                    )
                }
            }

            workingMode.startsWith(HailData.OWNER) -> {
                if (HPolicy.isDeviceOwnerActive) {
                    PrivilegeStatus(
                        backend = PrivilegeBackend.DEVICE_OWNER,
                        canTogglePermissions = true,
                        canToggleAppOps = false
                    )
                } else {
                    PrivilegeStatus(
                        backend = PrivilegeBackend.READ_ONLY,
                        canTogglePermissions = false,
                        canToggleAppOps = false
                    )
                }
            }

            workingMode.startsWith(HailData.PRIVAPP) -> {
                val privileged = HPackages.isPrivilegedApp(BuildConfig.APPLICATION_ID)
                if (privileged) {
                    PrivilegeStatus(
                        backend = PrivilegeBackend.PRIVILEGED_APP,
                        canTogglePermissions = false,
                        canToggleAppOps = true
                    )
                } else {
                    PrivilegeStatus(
                        backend = PrivilegeBackend.READ_ONLY,
                        canTogglePermissions = false,
                        canToggleAppOps = false
                    )
                }
            }

            else -> PrivilegeStatus(
                backend = PrivilegeBackend.READ_ONLY,
                canTogglePermissions = false,
                canToggleAppOps = false
            )
        }
    }

    fun loadAppOps(
        context: Context,
        packageName: String,
        privilege: PrivilegeStatus
    ): List<AppOpEntry> {
        val catalog = AppOpsCatalog.supportedOps()
        val byCode = HashMap<Int, AppOpSnapshot>()
        val byOpName = HashMap<String, AppOpSnapshot>()
        val byCliName = HashMap<String, AppOpSnapshot>()

        when (privilege.backend) {
            PrivilegeBackend.SHIZUKU -> readSnapshotsViaShizuku(context, packageName, catalog, byCode, byOpName, byCliName)
            PrivilegeBackend.ROOT -> readSnapshotsViaRoot(context, packageName, catalog, byCode, byOpName, byCliName)
            else -> readSnapshotsLocal(context, packageName, catalog, byCode, byOpName)
        }

        val catalogByCode = catalog.associateBy { it.opCode }
        val pm = context.packageManager
        return catalog.map { def ->
            val rawSnapshot = byCode[def.opCode] ?: byOpName[def.opName] ?: byCliName[def.cliName]
            val switchCode = AppOpsCompat.opToSwitch(def.opCode)
            val isDependent = switchCode >= 0 && switchCode != def.opCode
            val switchDef = if (isDependent) {
                catalogByCode[switchCode] ?: AppOpsCatalog.findByOpCode(switchCode)
            } else {
                null
            }
            val switchCliName = if (isDependent) {
                switchDef?.cliName ?: AppOpsCompat.opToName(switchCode)?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            val switchSnapshot = if (isDependent) {
                byCode[switchCode]
                    ?: switchDef?.let { byOpName[it.opName] ?: byCliName[it.cliName] }
                    ?: AppOpsCompat.opToPublicName(switchCode)?.let { byOpName[it] }
                    ?: switchCliName?.let { byCliName[it] }
            } else {
                null
            }
            val effectiveMode = if (isDependent) {
                switchSnapshot?.mode ?: AppOpMode.DEFAULT
            } else {
                rawSnapshot?.mode ?: AppOpMode.DEFAULT
            }

            val linkedPerm = AppOpsCompat.opToPermission(def.opCode)
            val permInfo = if (!linkedPerm.isNullOrBlank()) {
                runCatching { pm.getPermissionInfo(linkedPerm, 0) }.getOrNull()
            } else null

            @Suppress("DEPRECATION")
            val rawLevel = permInfo?.protectionLevel
            val baseLevel = rawLevel?.and(PermissionInfo.PROTECTION_MASK_BASE)
            val dangerousFromPerm = baseLevel == PermissionInfo.PROTECTION_DANGEROUS
            val flagsString = if (rawLevel != null) {
                formatProtectionTokens(rawLevel).joinToString("|")
            } else if (def.isDangerous) {
                "dangerous"
            } else {
                null
            }
            val groupName = permInfo?.group?.takeIf { it.isNotBlank() }
            val defPkg = permInfo?.packageName?.takeIf { it.isNotBlank() }
                ?: if (!linkedPerm.isNullOrBlank()) "android" else null

            AppOpEntry(
                opCode = def.opCode,
                opName = def.opName,
                cliName = def.cliName,
                description = def.description,
                mode = effectiveMode,
                durationMs = rawSnapshot?.durationMs ?: -1L,
                acceptTimeMs = rawSnapshot?.acceptTimeMs ?: 0L,
                isRunning = rawSnapshot?.isRunning ?: false,
                isDangerous = def.isDangerous || dangerousFromPerm,
                permissionName = linkedPerm,
                definingPackage = defPkg,
                permissionGroup = groupName,
                protectionLevelString = flagsString,
                switchOpCode = if (isDependent) switchCode else null,
                switchOpCliName = switchCliName
            )
        }
    }

    private fun formatProtectionTokens(level: Int): List<String> {
        val base = level and PermissionInfo.PROTECTION_MASK_BASE
        val baseStr = when (base) {
            PermissionInfo.PROTECTION_NORMAL -> "normal"
            PermissionInfo.PROTECTION_DANGEROUS -> "dangerous"
            PermissionInfo.PROTECTION_SIGNATURE -> "signature"
            @Suppress("DEPRECATION")
            PermissionInfo.PROTECTION_SIGNATURE_OR_SYSTEM -> "signatureOrSystem"
            4 -> "internal"
            else -> "custom"
        }
        val tokens = mutableListOf(baseStr)
        if (level and PermissionInfo.PROTECTION_FLAG_PRIVILEGED != 0) tokens.add("privileged")
        if (level and PermissionInfo.PROTECTION_FLAG_DEVELOPMENT != 0) tokens.add("development")
        if (level and PermissionInfo.PROTECTION_FLAG_APPOP != 0) tokens.add("appop")
        if (level and PermissionInfo.PROTECTION_FLAG_PRE23 != 0) tokens.add("pre23")
        if (level and PermissionInfo.PROTECTION_FLAG_INSTALLER != 0) tokens.add("installer")
        if (level and PermissionInfo.PROTECTION_FLAG_VERIFIER != 0) tokens.add("verifier")
        if (level and PermissionInfo.PROTECTION_FLAG_PREINSTALLED != 0) tokens.add("preinstalled")
        if (HTarget.O && level and PermissionInfo.PROTECTION_FLAG_SETUP != 0) tokens.add("setup")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 &&
            level and PermissionInfo.PROTECTION_FLAG_INSTANT != 0
        ) tokens.add("instant")
        if (HTarget.P && level and PermissionInfo.PROTECTION_FLAG_RUNTIME_ONLY != 0) tokens.add("runtimeOnly")
        return tokens
    }

    fun setRuntimePermission(
        privilege: PrivilegeStatus,
        packageName: String,
        permissionName: String,
        granted: Boolean
    ): Boolean {
        if (!privilege.canTogglePermissions) return false
        return when (privilege.backend) {
            PrivilegeBackend.SHIZUKU -> HShizuku.setRuntimePermission(packageName, permissionName, granted)
            PrivilegeBackend.ROOT -> HShell.setRuntimePermission(packageName, permissionName, granted)
            PrivilegeBackend.DEVICE_OWNER -> HPolicy.setPermissionGrantState(packageName, permissionName, granted)
            PrivilegeBackend.PRIVILEGED_APP, PrivilegeBackend.READ_ONLY -> false
        }
    }

    fun setAppOpMode(
        privilege: PrivilegeStatus,
        packageName: String,
        entry: AppOpEntry,
        targetMode: AppOpMode
    ): Boolean {
        if (!privilege.canToggleAppOps) return false
        val (targetOpCode, targetOpName, targetCliName) = resolveTargetAppOp(entry)
        return when (privilege.backend) {
            PrivilegeBackend.SHIZUKU -> HShizuku.setAppOpMode(
                packageName = packageName,
                opName = targetOpName,
                cliName = targetCliName,
                mode = targetMode.modeInt,
                modeCli = targetMode.cliName,
                explicitOpCode = targetOpCode
            )

            PrivilegeBackend.ROOT -> HShell.setAppOpMode(
                packageName = packageName,
                opCliName = targetCliName,
                modeCliName = targetMode.cliName
            )

            PrivilegeBackend.PRIVILEGED_APP -> HPackages.setAppOpMode(
                packageName = packageName,
                opName = targetOpName,
                mode = targetMode.modeInt
            )

            PrivilegeBackend.DEVICE_OWNER, PrivilegeBackend.READ_ONLY -> false
        }
    }

    private fun resolveTargetAppOp(entry: AppOpEntry): Triple<Int, String, String> {
        val switchCode = AppOpsCompat.opToSwitch(entry.opCode)
        if (switchCode < 0 || switchCode == entry.opCode) {
            return Triple(entry.opCode, entry.opName, entry.cliName)
        }
        val switchDef = AppOpsCatalog.findByOpCode(switchCode)
        val resolvedCli = switchDef?.cliName
            ?: AppOpsCompat.opToName(switchCode)?.takeIf { it.isNotBlank() }
        val resolvedOpName = switchDef?.opName
            ?: AppOpsCompat.opToPublicName(switchCode)?.takeIf { it.isNotBlank() }
            ?: resolvedCli?.let { "android:${it.lowercase()}" }
        return Triple(
            switchCode,
            resolvedOpName ?: entry.opName,
            resolvedCli ?: entry.cliName
        )
    }

    fun resolveAppOpForPermission(
        opCode: Int,
        permissionName: String,
        loadedOps: List<AppOpEntry>
    ): AppOpEntry {
        val switchCode = AppOpsCompat.opToSwitch(opCode)
        loadedOps.firstOrNull { it.opCode == opCode }?.let { return it }
        if (switchCode >= 0 && switchCode != opCode) {
            loadedOps.firstOrNull { it.opCode == switchCode }?.let { return it }
        }
        val catalogDef = AppOpsCatalog.findByOpCode(opCode)
            ?: AppOpsCatalog.findByOpCode(switchCode)
        if (catalogDef != null) {
            return AppOpEntry(
                opCode = catalogDef.opCode,
                opName = catalogDef.opName,
                cliName = catalogDef.cliName,
                description = catalogDef.description,
                mode = AppOpMode.DEFAULT,
                isDangerous = catalogDef.isDangerous
            )
        }
        val cliName = AppOpsCompat.opToName(opCode)
            ?: permissionName.substringAfterLast('.').uppercase()
        val opName = AppOpsCompat.opToPublicName(opCode)
            ?: "android:${cliName.lowercase()}"
        return AppOpEntry(
            opCode = opCode,
            opName = opName,
            cliName = cliName,
            description = permissionName,
            mode = AppOpMode.DEFAULT
        )
    }

    private fun readSnapshotsViaShizuku(
        context: Context,
        packageName: String,
        catalog: List<AppOpDefinition>,
        byCode: MutableMap<Int, AppOpSnapshot>,
        byOpName: MutableMap<String, AppOpSnapshot>,
        byCliName: MutableMap<String, AppOpSnapshot>
    ) {
        val opCodes = catalog.map { it.opCode }.toIntArray()
        val rawPair = HShizuku.queryRawAppOps(packageName, opCodes)
        if (rawPair != null) {
            AppOpEntryExtractor.collectFromPackageOps(rawPair.first, byCode, byOpName)
            AppOpEntryExtractor.collectFromPackageOps(rawPair.second, byCode, byOpName)
            return
        }
        val cliOutput = HShizuku.getAppOpsOutput(packageName)
        if (cliOutput != null) {
            parseAppOpsCliOutput(cliOutput, catalog, byCliName)
        } else {
            readSnapshotsLocal(context, packageName, catalog, byCode, byOpName)
        }
    }

    private fun readSnapshotsViaRoot(
        context: Context,
        packageName: String,
        catalog: List<AppOpDefinition>,
        byCode: MutableMap<Int, AppOpSnapshot>,
        byOpName: MutableMap<String, AppOpSnapshot>,
        byCliName: MutableMap<String, AppOpSnapshot>
    ) {
        val cliOutput = HShell.getAppOpsOutput(packageName)
        if (cliOutput != null) {
            parseAppOpsCliOutput(cliOutput, catalog, byCliName)
        } else {
            readSnapshotsLocal(context, packageName, catalog, byCode, byOpName)
        }
    }

    private fun readSnapshotsLocal(
        context: Context,
        packageName: String,
        catalog: List<AppOpDefinition>,
        byCode: MutableMap<Int, AppOpSnapshot>,
        byOpName: MutableMap<String, AppOpSnapshot>
    ) {
        val uid = HPackages.getApplicationInfoOrNull(packageName)?.uid ?: return
        val appOps = context.getSystemService<AppOpsManager>() ?: return

        val packageOpsList = AppOpsCompat.getOpsForPackage(appOps, uid, packageName)

        if (packageOpsList != null) {
            AppOpEntryExtractor.collectFromPackageOps(packageOpsList, byCode, byOpName)
            return
        }

        for (def in catalog) {
            val modeInt = runCatching {
                if (HTarget.Q) {
                    appOps.unsafeCheckOpNoThrow(def.opName, uid, packageName)
                } else {
                    @Suppress("DEPRECATION")
                    appOps.checkOpNoThrow(def.opName, uid, packageName)
                }
            }.getOrNull() ?: continue
            byOpName[def.opName] = AppOpSnapshot(
                opCode = def.opCode,
                opName = def.opName,
                mode = AppOpMode.fromModeInt(modeInt)
            )
        }
    }

    private fun parseAppOpsCliOutput(
        output: String,
        catalog: List<AppOpDefinition>,
        outByCliName: MutableMap<String, AppOpSnapshot>
    ) {
        val cliToDef = catalog.associateBy { it.cliName }
        val nowMs = System.currentTimeMillis()
        output.lineSequence().forEach { line ->
            val match = APPOPS_LINE_REGEX.matchEntire(line) ?: return@forEach
            val cliName = match.groupValues[1]
            val modeStr = match.groupValues[2]
            val remainder = match.groupValues[3]
            val def = cliToDef[cliName] ?: return@forEach
            val parsedMode = AppOpMode.fromCliName(modeStr) ?: return@forEach

            val durationMs = CLI_DURATION_REGEX.find(remainder)?.groupValues?.getOrNull(1)
                ?.let(::parseDurationMillis) ?: -1L
            val acceptOffsetMs = CLI_TIME_REGEX.find(remainder)?.groupValues?.getOrNull(1)
                ?.let(::parseDurationMillis)
            val acceptTimeMs = if (acceptOffsetMs != null && acceptOffsetMs >= 0L) {
                (nowMs - acceptOffsetMs).coerceAtLeast(1L)
            } else {
                0L
            }

            outByCliName[cliName] = AppOpSnapshot(
                opCode = def.opCode,
                opName = def.opName,
                cliName = cliName,
                mode = parsedMode,
                durationMs = durationMs,
                acceptTimeMs = acceptTimeMs
            )
        }
    }

    private fun parseDurationMillis(token: String): Long {
        var total = 0L
        var matched = false
        DURATION_TOKEN_REGEX.findAll(token).forEach { m ->
            val amount = m.groupValues[1].toLongOrNull() ?: return@forEach
            matched = true
            total += when (m.groupValues[2]) {
                "d" -> amount * 86_400_000L
                "h" -> amount * 3_600_000L
                "m" -> amount * 60_000L
                "s" -> amount * 1_000L
                "ms" -> amount
                else -> 0L
            }
        }
        return if (matched) total else -1L
    }
}
