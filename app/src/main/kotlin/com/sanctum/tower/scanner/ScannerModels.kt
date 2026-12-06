package com.sanctum.tower.scanner

data class TrackerDefinition(
    val id: String,
    val name: String,
    val category: String,
    val signatures: List<String>
)

data class DetectedTracker(
    val id: String,
    val name: String,
    val category: String,
    val matchedSignatures: List<String> = emptyList(),
    val matchedComponents: List<String> = emptyList()
) {
    val matchedSignature: String
        get() = matchedComponents.firstOrNull() ?: matchedSignatures.firstOrNull().orEmpty()
}

data class NativeLibraryEntry(
    val fileName: String,
    val abi: String,
    val sizeBytes: Long,
    val sourceApk: String
)

data class ApkScanReport(
    val trackers: List<DetectedTracker>,
    val nativeLibraries: List<NativeLibraryEntry>,
    val architectures: List<String>,
    val dexFilesScanned: Int,
    val apksScanned: Int,
    val truncatedByLimit: Boolean = false
)
