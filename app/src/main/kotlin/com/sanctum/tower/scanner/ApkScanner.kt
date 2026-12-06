package com.sanctum.tower.scanner

import android.content.Context
import android.content.pm.ApplicationInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile

object ApkScanner {
    private const val CHUNK_SIZE = 64 * 1024
    private const val OVERLAP_BYTES = 256
    private const val DEX_HEADER_SIZE = 112
    private const val MAX_ZIP_ENTRIES = 60_000
    private const val MAX_DEX_FILES_TOTAL = 48
    private const val MAX_BYTES_PER_DEX = 128L * 1024L * 1024L
    private const val MAX_TOTAL_DEX_BYTES = 256L * 1024L * 1024L
    private const val MAX_DEX_CLASS_SAMPLES_PER_TRACKER = 12

    private class TrackerHitAccumulator(
        val id: String,
        val name: String,
        val category: String,
        val signatures: LinkedHashSet<String> = linkedSetOf(),
        val manifestComponents: LinkedHashSet<String> = linkedSetOf(),
        val dexClasses: LinkedHashSet<String> = linkedSetOf()
    ) {
        fun toDetectedTracker(): DetectedTracker {
            val components = if (manifestComponents.isNotEmpty()) {
                manifestComponents.toList()
            } else {
                dexClasses.toList()
            }
            return DetectedTracker(
                id = id,
                name = name,
                category = category,
                matchedSignatures = signatures.toList(),
                matchedComponents = components
            )
        }
    }

    suspend fun scanApplication(
        context: Context,
        applicationInfo: ApplicationInfo,
        manifestComponents: List<String> = emptyList()
    ): ApkScanReport = withContext(Dispatchers.Default) {
        val index = TrackerDatabase.getIndex(context)
        val apkPaths = linkedSetOf<String>().apply {
            applicationInfo.sourceDir?.takeIf { it.isNotBlank() }?.let(::add)
            applicationInfo.splitSourceDirs?.forEach { path ->
                if (!path.isNullOrBlank()) add(path)
            }
        }

        val hitMap = LinkedHashMap<String, TrackerHitAccumulator>()
        for (compName in manifestComponents) {
            currentCoroutineContext().ensureActive()
            val match = TrackerDatabase.matchComponentClass(context, compName) ?: continue
            val acc = hitMap.getOrPut(match.tracker.id) {
                TrackerHitAccumulator(
                    id = match.tracker.id,
                    name = match.tracker.name,
                    category = match.tracker.category
                )
            }
            acc.signatures.add(match.dotSignature)
            acc.manifestComponents.add(compName)
        }

        val nativeLibs = mutableListOf<NativeLibraryEntry>()
        val architectures = linkedSetOf<String>()
        val buffer = ByteArray(CHUNK_SIZE + OVERLAP_BYTES)

        var dexScanned = 0
        var apksScanned = 0
        var totalDexBytesScanned = 0L
        var truncatedByLimit = false

        for (apkPath in apkPaths) {
            currentCoroutineContext().ensureActive()
            val apkFile = File(apkPath)
            if (!apkFile.isFile || !apkFile.canRead()) continue
            val apkName = apkFile.name
            apksScanned++

            runCatching {
                ZipFile(apkFile).use { zip ->
                    val entries = zip.entries()
                    var entryCount = 0
                    while (entries.hasMoreElements()) {
                        currentCoroutineContext().ensureActive()
                        if (entryCount++ >= MAX_ZIP_ENTRIES) {
                            truncatedByLimit = true
                            break
                        }
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        val entryName = entry.name

                        if (entryName.startsWith("lib/") && entryName.endsWith(".so")) {
                            parseNativeLibEntry(entryName, entry.size, apkName)?.let { lib ->
                                architectures.add(lib.abi)
                                nativeLibs.add(lib)
                            }
                            continue
                        }

                        if (isRootDexEntry(entryName)) {
                            if (dexScanned >= MAX_DEX_FILES_TOTAL || totalDexBytesScanned >= MAX_TOTAL_DEX_BYTES) {
                                truncatedByLimit = true
                                continue
                            }
                            val remainingTotalBudget = MAX_TOTAL_DEX_BYTES - totalDexBytesScanned
                            val dexBudget = minOf(MAX_BYTES_PER_DEX, remainingTotalBudget)
                            zip.getInputStream(entry).use { stream ->
                                val scanStats = scanDexStream(
                                    stream = stream,
                                    index = index,
                                    buffer = buffer,
                                    maxBytesToScan = dexBudget,
                                    hits = hitMap
                                )
                                dexScanned++
                                totalDexBytesScanned += scanStats.bytesScanned
                                if (scanStats.truncated) {
                                    truncatedByLimit = true
                                }
                            }
                        }
                    }
                }
            }
        }

        val sortedTrackers = hitMap.values
            .map { it.toDetectedTracker() }
            .sortedWith(compareBy({ it.category }, { it.name }))
        val sortedLibs = nativeLibs.sortedWith(
            compareBy({ it.abi }, { it.fileName })
        )
        val sortedAbis = architectures.sorted()

        ApkScanReport(
            trackers = sortedTrackers,
            nativeLibraries = sortedLibs,
            architectures = sortedAbis,
            dexFilesScanned = dexScanned,
            apksScanned = apksScanned,
            truncatedByLimit = truncatedByLimit
        )
    }

    private fun isRootDexEntry(entryName: String): Boolean {
        if ('/' in entryName) return false
        val lower = entryName.lowercase(Locale.US)
        return lower.startsWith("classes") && lower.endsWith(".dex")
    }

    private fun parseNativeLibEntry(
        entryName: String,
        sizeBytes: Long,
        sourceApk: String
    ): NativeLibraryEntry? {
        val parts = entryName.split('/')
        if (parts.size != 3) return null
        val abi = parts[1]
        val fileName = parts[2]
        if (abi.isEmpty() || fileName.isEmpty()) return null
        return NativeLibraryEntry(
            fileName = fileName,
            abi = abi,
            sizeBytes = maxOf(0L, sizeBytes),
            sourceApk = sourceApk
        )
    }

    private data class DexScanStats(
        val bytesScanned: Long,
        val truncated: Boolean
    )

    private suspend fun scanDexStream(
        stream: InputStream,
        index: TrackerIndex,
        buffer: ByteArray,
        maxBytesToScan: Long,
        hits: MutableMap<String, TrackerHitAccumulator>
    ): DexScanStats {
        val header = ByteArray(DEX_HEADER_SIZE)
        if (!readExact(stream, header, DEX_HEADER_SIZE)) {
            return DexScanStats(0L, truncated = false)
        }
        // Check DEX magic "dex\n"
        if (header[0] != 0x64.toByte() ||
            header[1] != 0x65.toByte() ||
            header[2] != 0x78.toByte() ||
            header[3] != 0x0A.toByte()
        ) {
            return DexScanStats(DEX_HEADER_SIZE.toLong(), truncated = false)
        }

        val dataSize = readUint32Le(header, 104)
        val dataOff = readUint32Le(header, 108)

        var bytesConsumed = DEX_HEADER_SIZE.toLong()
        if (dataOff > DEX_HEADER_SIZE && dataOff <= MAX_BYTES_PER_DEX) {
            val toSkip = dataOff - DEX_HEADER_SIZE
            val skipped = skipBuffered(stream, toSkip, buffer)
            bytesConsumed += skipped
            if (skipped < toSkip) {
                return DexScanStats(bytesConsumed, truncated = false)
            }
        }

        val effectiveDataLimit = if (dataSize in 1L..maxBytesToScan) {
            minOf(dataSize, maxBytesToScan)
        } else {
            maxBytesToScan
        }

        val patternGuard = minOf(OVERLAP_BYTES, maxOf(index.maxPatternBytes, 64))
        var carry = 0
        var scannedDataBytes = 0L
        var eofReached = false
        var hitLimit = false

        while (!eofReached) {
            currentCoroutineContext().ensureActive()
            if (scannedDataBytes >= effectiveDataLimit) {
                hitLimit = dataSize > effectiveDataLimit || scannedDataBytes >= maxBytesToScan
                break
            }
            val spaceLeft = buffer.size - carry
            val remainingBudget = (effectiveDataLimit - scannedDataBytes).coerceAtMost(spaceLeft.toLong()).toInt()
            if (remainingBudget <= 0) break

            val bytesRead = stream.read(buffer, carry, remainingBudget)
            if (bytesRead <= 0) {
                eofReached = true
                break
            }
            scannedDataBytes += bytesRead
            val totalLen = carry + bytesRead

            if (!eofReached && totalLen < patternGuard && scannedDataBytes < effectiveDataLimit) {
                carry = totalLen
                continue
            }

            val isFinalPass = scannedDataBytes >= effectiveDataLimit
            val scanEnd = if (isFinalPass) totalLen else maxOf(0, totalLen - patternGuard)

            matchBuffer(buffer, scanEnd, totalLen, index.root, hits)

            val nextCarry = totalLen - scanEnd
            if (nextCarry > 0) {
                System.arraycopy(buffer, scanEnd, buffer, 0, nextCarry)
            }
            carry = nextCarry
        }

        if (carry > 0) {
            matchBuffer(buffer, carry, carry, index.root, hits)
        }

        return DexScanStats(
            bytesScanned = bytesConsumed + scannedDataBytes,
            truncated = hitLimit
        )
    }

    private fun matchBuffer(
        buf: ByteArray,
        scanEnd: Int,
        totalLen: Int,
        root: TrieNode,
        hits: MutableMap<String, TrackerHitAccumulator>
    ) {
        val lByte = 'L'.code.toByte()
        for (i in 0 until scanEnd) {
            if (buf[i] != lByte) continue
            var node: TrieNode? = root.findChild(lByte) ?: continue
            var j = i + 1
            var bestHit: TrackerMatchInfo? = null
            var bestMatchEnd = -1
            while (node != null && j < totalLen) {
                node = node.findChild(buf[j]) ?: break
                j++
                val hit = node.hit
                if (hit != null && j < totalLen) {
                    val nextByte = buf[j].toInt() and 0xFF
                    val validBoundary = if (hit.requiresSubpackageSlash) {
                        nextByte == '/'.code
                    } else {
                        nextByte == '/'.code || nextByte == ';'.code || nextByte == '$'.code
                    }
                    if (validBoundary && hasValidDescriptorTail(buf, j, totalLen)) {
                        bestHit = hit
                        bestMatchEnd = j
                    }
                }
            }
            val matched = bestHit ?: continue
            val acc = hits.getOrPut(matched.tracker.id) {
                TrackerHitAccumulator(
                    id = matched.tracker.id,
                    name = matched.tracker.name,
                    category = matched.tracker.category
                )
            }
            acc.signatures.add(matched.dotSignature)
            if (acc.dexClasses.size < MAX_DEX_CLASS_SAMPLES_PER_TRACKER && bestMatchEnd > i + 1) {
                extractFullClassName(buf, i + 1, totalLen)?.let { className ->
                    if ('$' !in className) {
                        acc.dexClasses.add(className)
                    }
                }
            }
        }
    }

    private fun extractFullClassName(buf: ByteArray, startIdx: Int, totalLen: Int): String? {
        val limit = minOf(totalLen, startIdx + 200)
        for (k in startIdx until limit) {
            val ch = buf[k].toInt() and 0xFF
            if (ch == ';'.code) {
                if (k <= startIdx) return null
                return String(buf, startIdx, k - startIdx, Charsets.US_ASCII).replace('/', '.')
            }
            if (ch == 0 || ch < 0x21 || ch > 0x7E) return null
        }
        return null
    }

    private fun hasValidDescriptorTail(buf: ByteArray, startIdx: Int, totalLen: Int): Boolean {
        val checkLimit = minOf(totalLen, startIdx + 160)
        for (k in startIdx until checkLimit) {
            val ch = buf[k].toInt() and 0xFF
            if (ch == ';'.code) return true
            if (ch == 0) return false
            // Descriptor class names only contain printable ASCII without whitespace/control bytes
            if (ch < 0x21 || ch > 0x7E) return false
        }
        // Long inner class/method descriptor extending past guard window: still valid printable ASCII
        return true
    }

    private fun readExact(stream: InputStream, dest: ByteArray, len: Int): Boolean {
        var offset = 0
        while (offset < len) {
            val read = stream.read(dest, offset, len - offset)
            if (read <= 0) return false
            offset += read
        }
        return true
    }

    private suspend fun skipBuffered(stream: InputStream, bytesToSkip: Long, scratch: ByteArray): Long {
        var remaining = bytesToSkip
        var skippedTotal = 0L
        while (remaining > 0L) {
            currentCoroutineContext().ensureActive()
            val toRead = minOf(remaining, CHUNK_SIZE.toLong()).toInt()
            val n = stream.read(scratch, 0, toRead)
            if (n <= 0) break
            skippedTotal += n
            remaining -= n
        }
        return skippedTotal
    }

    private fun readUint32Le(buf: ByteArray, offset: Int): Long {
        return (buf[offset].toLong() and 0xFFL) or
            ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
            ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
            ((buf[offset + 3].toLong() and 0xFFL) shl 24)
    }
}
