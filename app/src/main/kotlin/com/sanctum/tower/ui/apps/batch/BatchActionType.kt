package com.sanctum.tower.ui.apps.batch

enum class BatchActionType {
    FREEZE,
    UNFREEZE,
    UNINSTALL,
    REINSTALL
}

data class BatchProgress(
    val action: BatchActionType,
    val current: Int,
    val total: Int,
    val currentLabel: CharSequence
)

data class BatchResult(
    val action: BatchActionType,
    val total: Int,
    val succeeded: Int,
    val failed: Int,
    val skippedSelf: Boolean = false,
    val requiresWorkingMode: Boolean = false,
    val shizukuRootRequired: Boolean = false,
    val shizukuUnavailableReason: String? = null
)
