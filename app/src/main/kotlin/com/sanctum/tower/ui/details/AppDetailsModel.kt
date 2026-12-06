package com.sanctum.tower.ui.details

import android.graphics.drawable.Drawable

data class AppHeaderInfo(
    val packageName: String,
    val label: String,
    val versionName: String?,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val firstInstallTime: Long,
    val lastUpdateTime: Long,
    val isFrozen: Boolean,
    val frozenModeDesc: String,
    val isSystemApp: Boolean,
    val uid: Int,
    val sourceDir: String,
    val dataDir: String?,
    val icon: Drawable?,
    val isLaunchable: Boolean,
    val splitCount: Int = 0,
    val isSelfPackage: Boolean = false,
    val canUninstall: Boolean = false,
    val uninstallUnavailableReason: String? = null,
    val usesSystemDeleteFallback: Boolean = false,
    val isUninstalled: Boolean = false,
    val canReinstall: Boolean = false,
    val reinstallUnavailableReason: String? = null
)

enum class UninstallOutcome {
    SUCCESS,
    SYSTEM_DIALOG_LAUNCHED,
    FAILED
}

data class ComponentEntry(
    val name: String,
    val simpleName: String,
    val type: ComponentType,
    val exported: Boolean,
    val enabled: Boolean,
    val permission: String? = null,
    val isPmDisabled: Boolean = false,
    val isIfwBlocked: Boolean = false,
    val isForcedEnabled: Boolean = false,
    val ruleStatus: String? = null,
    val isTracker: Boolean = false
) {
    val isBlocked: Boolean get() = isPmDisabled || isIfwBlocked
}

enum class ComponentType {
    ACTIVITY, RECEIVER, SERVICE, PROVIDER;

    fun toRuleType(): com.sanctum.tower.rules.ComponentRule.Type = when (this) {
        ACTIVITY -> com.sanctum.tower.rules.ComponentRule.Type.ACTIVITY
        RECEIVER -> com.sanctum.tower.rules.ComponentRule.Type.RECEIVER
        SERVICE -> com.sanctum.tower.rules.ComponentRule.Type.SERVICE
        PROVIDER -> com.sanctum.tower.rules.ComponentRule.Type.PROVIDER
    }
}

data class DeclaredPermissionEntry(
    val name: String,
    val simpleName: String,
    val group: String? = null,
    val protectionLevelString: String,
    val isExternal: Boolean,
    val description: String? = null
) {
    val isInternal: Boolean get() = !isExternal
}

data class PermissionEntry(
    val name: String,
    val simpleName: String,
    val isGranted: Boolean,
    val protectionLevelString: String,
    val description: String,
    val definingPackage: String? = null,
    val isDangerous: Boolean = false,
    val isRuntime: Boolean = false,
    val appOpCode: Int = -1
) {
    val isAppOpBacked: Boolean get() = appOpCode >= 0
}

data class CertificateEntry(
    val algorithm: String,
    val subject: String,
    val issuer: String,
    val serialNumber: String,
    val validFrom: String,
    val validUntil: String,
    val sha256: String,
    val sha1: String,
    val md5: String,
    val sha384: String = "",
    val sha512: String = "",
    val sigAlgOid: String = "",
    val signatureHex: String = "",
    val publicKeyAlgorithm: String = "",
    val publicKeyFormat: String = "",
    val publicKeyExponent: String? = null,
    val publicKeyModulusHex: String? = null,
    val publicKeySizeBits: Int? = null,
    val extensionsSummary: String? = null,
    val isSourceStamp: Boolean = false,
    val isVerified: Boolean = false,
    val verificationNote: String? = null
)

data class ManifestSummary(
    val packageName: String,
    val sharedUserId: String?,
    val activitiesCount: Int,
    val servicesCount: Int,
    val receiversCount: Int,
    val providersCount: Int,
    val permissionsCount: Int,
    val metaData: List<Pair<String, String>>,
    val rawXml: String?
)

data class AppDetailsData(
    val header: AppHeaderInfo,
    val activities: List<ComponentEntry>,
    val receivers: List<ComponentEntry>,
    val services: List<ComponentEntry>,
    val providers: List<ComponentEntry>,
    val declaredPermissions: List<DeclaredPermissionEntry>,
    val permissions: List<PermissionEntry>,
    val signatures: List<CertificateEntry>,
    val signatureSchemes: com.sanctum.tower.scanner.ApkSignatureSchemes =
        com.sanctum.tower.scanner.ApkSignatureSchemes(),
    val manifestSummary: ManifestSummary
)

sealed class AppDetailsState {
    object Loading : AppDetailsState()
    data class Success(val data: AppDetailsData) : AppDetailsState()
    data class Error(val message: String) : AppDetailsState()
}

sealed class TrackerScanState {
    object Idle : TrackerScanState()
    object Scanning : TrackerScanState()
    data class Ready(val report: com.sanctum.tower.scanner.ApkScanReport) : TrackerScanState()
}

sealed class PermissionOpsState {
    object Loading : PermissionOpsState()
    data class Ready(
        val privilege: com.sanctum.tower.permission.PrivilegeStatus,
        val appOps: List<com.sanctum.tower.permission.AppOpEntry>,
        val isMutating: Boolean = false
    ) : PermissionOpsState()
}

data class ComponentRuleEntry(
    val packageName: String,
    val componentName: String,
    val simpleName: String,
    val type: com.sanctum.tower.rules.ComponentRule.Type,
    val ruleStatus: String,
    val isBlocked: Boolean,
    val isIfw: Boolean,
    val isPmDisabled: Boolean,
    val isEnabledOverride: Boolean
)

data class ComponentRulesState(
    val privilege: com.sanctum.tower.rules.RulesPrivilege =
        com.sanctum.tower.rules.RulesController.resolvePrivilege(),
    val rules: List<ComponentRuleEntry> = emptyList(),
    val isMutating: Boolean = false,
    val isSelfPackage: Boolean = false
)

sealed class AppUsageState {
    object Loading : AppUsageState()
    data class Ready(
        val intervalType: com.sanctum.tower.usage.TimeInterval.IntervalType,
        val hasUsageAccess: Boolean,
        val info: com.sanctum.tower.usage.PackageUsageInfo
    ) : AppUsageState()
}
