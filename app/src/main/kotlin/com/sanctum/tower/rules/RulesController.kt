package com.sanctum.tower.rules

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.app.HailData
import com.sanctum.tower.ui.details.ComponentRuleEntry
import com.sanctum.tower.utils.AppIconCache
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.utils.HShell
import com.sanctum.tower.utils.HShizuku
import com.sanctum.tower.utils.HTarget
import rikka.shizuku.Shizuku

enum class RulesBackendMode {
    SHIZUKU_ROOT,
    SHIZUKU_ADB,
    ROOT,
    PRIVAPP,
    READ_ONLY
}

data class RulesPrivilege(
    val mode: RulesBackendMode,
    val canUsePm: Boolean,
    val canUseIfw: Boolean
) {
    val canModifyComponents: Boolean get() = canUsePm || canUseIfw

    val isRoot: Boolean
        get() = mode == RulesBackendMode.ROOT || mode == RulesBackendMode.SHIZUKU_ROOT

    fun canModifyType(type: ComponentRule.Type): Boolean {
        if (!canModifyComponents) return false
        return when (type) {
            ComponentRule.Type.ACTIVITY,
            ComponentRule.Type.RECEIVER,
            ComponentRule.Type.SERVICE,
            ComponentRule.Type.PROVIDER -> isRoot
        }
    }
}

data class PackageRulesSnapshot(
    val privilege: RulesPrivilege,
    val ifwComponents: Map<String, ComponentRule.Type>,
    val rules: List<ComponentRule>
)

data class GlobalPackageRuleSummary(
    val packageName: String,
    val appLabel: String,
    val isInstalled: Boolean,
    val totalRules: Int,
    val ifwCount: Int,
    val pmDisabledCount: Int,
    val pmEnabledCount: Int,
    val rules: List<ComponentRuleEntry> = emptyList()
)

object RulesController {

    fun resolvePrivilege(): RulesPrivilege {
        val workingMode = HailData.workingMode
        return when {
            workingMode.startsWith(HailData.SHIZUKU) -> {
                val ready = runCatching {
                    Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
                if (!ready) {
                    RulesPrivilege(RulesBackendMode.READ_ONLY, canUsePm = false, canUseIfw = false)
                } else if (HShizuku.isRoot) {
                    RulesPrivilege(RulesBackendMode.SHIZUKU_ROOT, canUsePm = true, canUseIfw = true)
                } else {
                    RulesPrivilege(RulesBackendMode.SHIZUKU_ADB, canUsePm = true, canUseIfw = false)
                }
            }

            workingMode.startsWith(HailData.SU) || workingMode.startsWith(HailData.JAILBREAK) -> {
                if (HShell.checkSU) {
                    RulesPrivilege(RulesBackendMode.ROOT, canUsePm = true, canUseIfw = true)
                } else {
                    RulesPrivilege(RulesBackendMode.READ_ONLY, canUsePm = false, canUseIfw = false)
                }
            }

            workingMode.startsWith(HailData.PRIVAPP) -> {
                if (HPackages.isPrivilegedApp(BuildConfig.APPLICATION_ID)) {
                    RulesPrivilege(RulesBackendMode.PRIVAPP, canUsePm = true, canUseIfw = false)
                } else {
                    RulesPrivilege(RulesBackendMode.READ_ONLY, canUsePm = false, canUseIfw = false)
                }
            }

            else -> RulesPrivilege(RulesBackendMode.READ_ONLY, canUsePm = false, canUseIfw = false)
        }
    }

    fun createBackend(privilege: RulesPrivilege): RulesBackend = object : RulesBackend {
        override fun canUsePm(): Boolean = privilege.canUsePm

        override fun canUseIfw(): Boolean = privilege.canUseIfw

        override fun isRoot(): Boolean = privilege.isRoot

        override fun canModifyComponentType(type: ComponentRule.Type): Boolean =
            privilege.canModifyType(type)

        override fun setPmComponentState(packageName: String, componentName: String, newState: Int): Boolean {
            if (!privilege.canUsePm || packageName == BuildConfig.APPLICATION_ID) return false
            return when (privilege.mode) {
                RulesBackendMode.SHIZUKU_ROOT,
                RulesBackendMode.SHIZUKU_ADB -> HShizuku.setComponentEnabledSetting(packageName, componentName, newState)
                RulesBackendMode.ROOT -> HShell.setComponentEnabledSetting(packageName, componentName, newState)
                RulesBackendMode.PRIVAPP -> HPackages.setComponentEnabledSetting(packageName, componentName, newState)
                RulesBackendMode.READ_ONLY -> false
            }
        }

        override fun getPmComponentState(packageName: String, componentName: String): Int =
            HPackages.getComponentEnabledSetting(packageName, componentName)

        override fun readIfwFile(path: String): String? = when (privilege.mode) {
            RulesBackendMode.SHIZUKU_ROOT -> HShizuku.readIfwFile(path)
            RulesBackendMode.ROOT -> HShell.readIfwFile(path)
            else -> null
        }

        override fun writeIfwFile(path: String, xmlContent: String): Boolean = when (privilege.mode) {
            RulesBackendMode.SHIZUKU_ROOT -> HShizuku.writeIfwFile(path, xmlContent)
            RulesBackendMode.ROOT -> HShell.writeIfwFile(path, xmlContent)
            else -> false
        }

        override fun deleteIfwFile(path: String): Boolean = when (privilege.mode) {
            RulesBackendMode.SHIZUKU_ROOT -> HShizuku.deleteIfwFile(path)
            RulesBackendMode.ROOT -> HShell.deleteIfwFile(path)
            else -> false
        }

        override fun listIfwFiles(): List<String> = when (privilege.mode) {
            RulesBackendMode.SHIZUKU_ROOT -> HShizuku.listIfwFiles()
            RulesBackendMode.ROOT -> HShell.listIfwFiles()
            else -> emptyList()
        }
    }

    /**
     * Sensei Decision 1: Root defaults to IFW (Intent Firewall) for Activity/Receiver/Service;
     * non-root privileged modes (and ContentProviders) use Tier 1 PackageManager disable.
     */
    fun defaultBlockPendingStatus(privilege: RulesPrivilege, type: ComponentRule.Type): String =
        if (privilege.canUseIfw && type != ComponentRule.Type.PROVIDER) {
            ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW
        } else {
            ComponentRule.COMPONENT_TO_BE_BLOCKED
        }

    fun loadPackageState(context: Context, packageName: String): PackageRulesSnapshot {
        val privilege = resolvePrivilege()
        val backend = createBackend(privilege)
        val userId = HPackages.myUserId
        val blocker = ComponentsBlocker.getMutableInstance(context, packageName, userId)
        val liveIfw = if (privilege.canUseIfw) {
            ComponentUtils.getIFWRulesForPackage(packageName, backend)
        } else {
            emptyMap()
        }
        if (liveIfw.isNotEmpty()) {
            blocker.syncWithLiveIfw(liveIfw)
        }
        return PackageRulesSnapshot(
            privilege = privilege,
            ifwComponents = liveIfw,
            rules = blocker.getAllRules()
        )
    }

    fun applyComponentStatus(
        context: Context,
        packageName: String,
        componentName: String,
        type: ComponentRule.Type,
        pendingOrTargetStatus: String
    ): Boolean {
        if (packageName == BuildConfig.APPLICATION_ID) return false
        val privilege = resolvePrivilege()
        if (pendingOrTargetStatus == ComponentRule.COMPONENT_TO_BE_UNBLOCKED) {
            return deleteSingleRule(context, packageName, componentName, type)
        }
        if (!privilege.canModifyType(type)) return false
        val backend = createBackend(privilege)
        val blocker = ComponentsBlocker.getMutableInstance(context, packageName, HPackages.myUserId)
        val normalizedStatus = when (pendingOrTargetStatus) {
            ComponentRule.COMPONENT_BLOCKED -> ComponentRule.COMPONENT_TO_BE_BLOCKED
            ComponentRule.COMPONENT_BLOCKED_IFW -> ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW
            ComponentRule.COMPONENT_ENABLED -> ComponentRule.COMPONENT_TO_BE_ENABLED
            else -> pendingOrTargetStatus
        }
        return blocker.applySingleComponentRule(componentName, type, normalizedStatus, privilege.canUseIfw, backend)
    }

    fun deleteSingleRule(
        context: Context,
        packageName: String,
        componentName: String,
        type: ComponentRule.Type
    ): Boolean {
        if (packageName == BuildConfig.APPLICATION_ID) return false
        val privilege = resolvePrivilege()
        val backend = createBackend(privilege)
        val blocker = ComponentsBlocker.getMutableInstance(context, packageName, HPackages.myUserId)
        val installed = HPackages.getApplicationInfoOrNull(packageName) != null

        if (!installed) {
            if (privilege.canUseIfw) {
                return blocker.applySingleComponentRule(
                    componentName,
                    type,
                    ComponentRule.COMPONENT_TO_BE_UNBLOCKED,
                    true,
                    backend
                )
            }
            val existing = blocker.getRule(componentName)
            if (existing != null && existing.isIfw) {
                return false
            }
            return blocker.deleteStaleRule(componentName)
        }

        return blocker.applySingleComponentRule(
            componentName,
            type,
            ComponentRule.COMPONENT_TO_BE_UNBLOCKED,
            privilege.canUseIfw,
            backend
        )
    }

    fun reapplyPackageRules(context: Context, packageName: String): Boolean {
        if (packageName == BuildConfig.APPLICATION_ID) return false
        val privilege = resolvePrivilege()
        if (!privilege.canModifyComponents) return false
        val backend = createBackend(privilege)
        val blocker = ComponentsBlocker.getMutableInstance(context, packageName, HPackages.myUserId)
        for (rule in blocker.allRules) {
            rule.ruleStatus = rule.toPendingStatus()
        }
        return blocker.applyRules(privilege.canUseIfw, backend)
    }

    fun resetAllComponents(context: Context, packageName: String): Boolean {
        if (packageName == BuildConfig.APPLICATION_ID) return false
        val privilege = resolvePrivilege()
        if (!privilege.canModifyComponents) return false
        val backend = createBackend(privilege)
        val declared = collectDeclaredComponentRules(context, packageName)
        val blocker = ComponentsBlocker.getMutableInstance(context, packageName, HPackages.myUserId)
        return blocker.resetAllComponents(declared, backend)
    }

    fun reapplyAllRules(context: Context): Int {
        val privilege = resolvePrivilege()
        if (!privilege.canModifyComponents) return -1
        val backend = createBackend(privilege)
        return ComponentsBlocker.applyAllRules(context, HPackages.myUserId, privilege.canUseIfw, backend)
    }

    fun loadGlobalSummaries(context: Context): Pair<RulesPrivilege, List<GlobalPackageRuleSummary>> {
        val privilege = resolvePrivilege()
        val backend = createBackend(privilege)
        val userId = HPackages.myUserId
        val pm = context.packageManager

        val packages = LinkedHashSet<String>()
        packages.addAll(RulesRepository.listPackagesWithRules(context, userId))
        if (privilege.canUseIfw) {
            backend.listIfwFiles().forEach { fileName ->
                val pkg = fileName.removeSuffix(".xml")
                if (ComponentUtils.isValidPackageName(pkg) && pkg != BuildConfig.APPLICATION_ID) {
                    packages.add(pkg)
                }
            }
        }

        val summaries = packages.mapNotNull { pkg ->
            if (pkg == BuildConfig.APPLICATION_ID) return@mapNotNull null
            val blocker = ComponentsBlocker.getMutableInstance(context, pkg, userId)
            val liveIfw = if (privilege.canUseIfw) {
                ComponentUtils.getIFWRulesForPackage(pkg, backend)
            } else {
                emptyMap()
            }
            if (liveIfw.isNotEmpty()) {
                blocker.syncWithLiveIfw(liveIfw)
            }
            val activeRules = blocker.allRules.filter { !it.isUnblocked }
            if (activeRules.isEmpty()) return@mapNotNull null

            val appInfo = HPackages.getApplicationInfoOrNull(pkg)
            val label = appInfo?.let { AppIconCache.getLabel(it, pm) } ?: pkg
            val entries = activeRules
                .map { rule ->
                    ComponentRuleEntry(
                        packageName = rule.packageName,
                        componentName = rule.name,
                        simpleName = rule.name.substringAfterLast('.'),
                        type = rule.type,
                        ruleStatus = rule.ruleStatus,
                        isBlocked = rule.isBlocked,
                        isIfw = rule.isIfw,
                        isPmDisabled = rule.isPmDisabled,
                        isEnabledOverride = rule.isEnabledOverride
                    )
                }
                .sortedWith(
                    compareBy<ComponentRuleEntry>({ it.type.ordinal }, { it.simpleName.lowercase() })
                )
            GlobalPackageRuleSummary(
                packageName = pkg,
                appLabel = label,
                isInstalled = appInfo != null,
                totalRules = activeRules.size,
                ifwCount = activeRules.count { it.isIfw },
                pmDisabledCount = activeRules.count { it.isPmDisabled },
                pmEnabledCount = activeRules.count { it.isEnabledOverride },
                rules = entries
            )
        }.sortedBy { it.appLabel.lowercase() }

        return privilege to summaries
    }

    fun collectDeclaredComponentRules(context: Context, packageName: String): List<ComponentRule> {
        val pm = context.packageManager
        val flags = PackageManager.GET_ACTIVITIES or
            PackageManager.GET_RECEIVERS or
            PackageManager.GET_SERVICES or
            PackageManager.GET_PROVIDERS or
            (if (HTarget.N) PackageManager.MATCH_DISABLED_COMPONENTS else @Suppress("DEPRECATION") PackageManager.GET_DISABLED_COMPONENTS)
        val pkgInfo: PackageInfo = runCatching {
            if (HTarget.T) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, flags)
            }
        }.getOrNull() ?: return emptyList()

        val result = ArrayList<ComponentRule>()
        pkgInfo.activities?.forEach {
            if (ComponentUtils.isValidComponentName(it.name)) {
                result.add(ComponentRule(packageName, it.name, ComponentRule.Type.ACTIVITY, ComponentRule.COMPONENT_TO_BE_UNBLOCKED))
            }
        }
        pkgInfo.receivers?.forEach {
            if (ComponentUtils.isValidComponentName(it.name)) {
                result.add(ComponentRule(packageName, it.name, ComponentRule.Type.RECEIVER, ComponentRule.COMPONENT_TO_BE_UNBLOCKED))
            }
        }
        pkgInfo.services?.forEach {
            if (ComponentUtils.isValidComponentName(it.name)) {
                result.add(ComponentRule(packageName, it.name, ComponentRule.Type.SERVICE, ComponentRule.COMPONENT_TO_BE_UNBLOCKED))
            }
        }
        pkgInfo.providers?.forEach {
            if (ComponentUtils.isValidComponentName(it.name)) {
                result.add(ComponentRule(packageName, it.name, ComponentRule.Type.PROVIDER, ComponentRule.COMPONENT_TO_BE_UNBLOCKED))
            }
        }
        return result
    }
}
