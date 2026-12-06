package com.sanctum.tower.shield

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import com.sanctum.tower.scanner.ApkScanner
import com.sanctum.tower.utils.HPackages
import com.sanctum.tower.vpn.api.CertificatePinning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.security.MessageDigest
import java.util.Locale
import java.util.TreeSet
import java.util.concurrent.TimeUnit

class BlocklistManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val vault = ShieldVault.get(appContext)
    private val storageDir = File(appContext.filesDir, "mirage_shield")
    private val updateMutex = Mutex()
    private val scanMutex = Mutex()
    private val reloadLock = Any()
    private val httpClient = OkHttpClient.Builder()
        .certificatePinner(CertificatePinning.createBlocklistCertificatePinner())
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private data class RuleSnapshot(
        val malwareDomains: Set<String> = emptySet(),
        val trackerDomains: Set<String> = emptySet(),
        val adDomains: Set<String> = emptySet(),
        val exceptionDomains: Set<String> = emptySet(),
        val userAllowlist: Set<String> = emptySet(),
        val loadedFromFallback: Boolean = true
    )

    private data class CachedTrackerRef(
        val id: String,
        val name: String
    )

    private data class CachedPackageScan(
        val versionCode: Long,
        val lastUpdateTime: Long,
        val appName: String,
        val trackers: List<CachedTrackerRef>
    )

    private data class CachedHttpSource(
        val etag: String? = null,
        val lastModified: String? = null,
        val sha256: String? = null,
        val storedBytes: Long = 0L
    )

    private data class SourceDownloadOutcome(
        val updated: Boolean,
        val cacheEntry: CachedHttpSource?
    )

    @Volatile
    private var snapshot = RuleSnapshot()

    @Volatile
    private var initialized = false

    private val _isUpdating = MutableStateFlow(false)
    val isUpdating: StateFlow<Boolean> = _isUpdating.asStateFlow()

    private val _inAppInventory = MutableStateFlow<List<AppTrackerInventoryItem>>(emptyList())
    val inAppInventory: StateFlow<List<AppTrackerInventoryItem>> = _inAppInventory.asStateFlow()

    private val _inAppSummary = MutableStateFlow(InAppTrackerSummary())
    val inAppSummary: StateFlow<InAppTrackerSummary> = _inAppSummary.asStateFlow()

    companion object {
        private const val FALLBACK_ASSET = "shield_fallback.txt"
        private const val SCAN_CACHE_FILE = "in_app_scan_cache.json"
        private const val HTTP_CACHE_FILE = "list_http_cache.json"
        private const val SCAN_CACHE_SCHEMA_VERSION = 1
        private const val USER_AGENT = "SanctumTower-MirageShield/1.49"

        // M-2: Built-in DoH/DoT canary and public encrypted-DNS bypass domains.
        // Always evaluated while Shield is active (respecting user allowlist).
        private val DOH_BYPASS_DOMAINS: Set<String> = setOf(
            "use-application-dns.net",
            "dns.google",
            "dns.google.com",
            "cloudflare-dns.com",
            "mozilla.cloudflare-dns.com",
            "chrome.cloudflare-dns.com",
            "security.cloudflare-dns.com",
            "family.cloudflare-dns.com",
            "one.one.one.one",
            "dns.quad9.net",
            "dns9.quad9.net",
            "dns10.quad9.net",
            "dns11.quad9.net",
            "dns.adguard-dns.com",
            "dns.adguard.com",
            "doh.opendns.com",
            "doh.familyshield.opendns.com",
            "dns.nextdns.io",
            "doh.cleanbrowsing.org",
            "security-filter-dns.cleanbrowsing.org",
            "family-filter-dns.cleanbrowsing.org",
            "adult-filter-dns.cleanbrowsing.org",
            "freedns.controld.com",
            "p0.freedns.controld.com",
            "p1.freedns.controld.com",
            "p2.freedns.controld.com",
            "doh.mullvad.net",
            "dns.mullvad.net",
            "adblock.dns.mullvad.net",
            "base.dns.mullvad.net"
        )

        @Volatile
        private var instance: BlocklistManager? = null

        fun get(context: Context): BlocklistManager =
            instance ?: synchronized(this) {
                instance ?: BlocklistManager(context.applicationContext).also { instance = it }
            }
    }

    fun ensureLoaded() {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    reloadFromDisk()
                    initialized = true
                }
            }
        }
    }

    fun preloadAsync() {
        if (initialized) return
        Thread(
            { runCatching { ensureLoaded() } },
            "blocklist-preload"
        ).apply { isDaemon = true }.start()
    }

    fun reloadAllowlistOnly() {
        val current = snapshot
        snapshot = current.copy(userAllowlist = vault.getAllowlist())
    }

    fun reloadFromDisk(): BlocklistMeta = synchronized(reloadLock) {
        if (!storageDir.exists()) storageDir.mkdirs()

        val httpCache = loadHttpCache()
        val malware = HashSet<String>(270_000)
        val trackers = HashSet<String>(180_000)
        val ads = HashSet<String>(300_000)
        val exceptions = HashSet<String>(4_096)

        var validDownloadedCount = 0
        var integrityError: String? = null

        for (source in BlocklistSource.REMOTE_SOURCES) {
            val file = File(storageDir, source.fileName)
            if (!file.exists() || file.length() <= 0L) continue
            val expectedSha = httpCache[source.id]?.sha256
            if (!expectedSha.isNullOrBlank()) {
                val actualSha = computeFileSha256(file)
                if (!expectedSha.equals(actualSha, ignoreCase = true)) {
                    integrityError = "Integrity check failed for ${source.name}"
                    runCatching { file.delete() }
                    continue
                }
            }
            val targetSet = when (source.category) {
                ShieldCategory.MALWARE -> malware
                ShieldCategory.TRACKERS -> trackers
                ShieldCategory.ADS -> ads
            }
            val beforeCount = targetSet.size
            val parsedOk = runCatching {
                file.bufferedReader(Charsets.UTF_8).use { reader ->
                    parseStreamInto(reader, source.format, targetSet, exceptions)
                }
            }.isSuccess
            val addedCount = targetSet.size - beforeCount
            if (parsedOk && addedCount >= source.minEntries) {
                validDownloadedCount++
            } else {
                integrityError = "Corrupt or truncated cached list: ${source.name}"
            }
        }

        val usingFallback = validDownloadedCount == 0
        if (usingFallback) {
            malware.clear()
            trackers.clear()
            ads.clear()
            exceptions.clear()
            loadFallbackAsset(malware, trackers, ads)
        }

        // Local source: In-app trackers (loaded unconditionally regardless of remote download state)
        val inAppDomains = HashSet<String>(512)
        val inAppFile = File(storageDir, BlocklistSource.IN_APP_TRACKERS.fileName)
        if (inAppFile.exists() && inAppFile.length() > 0L) {
            runCatching {
                inAppFile.bufferedReader(Charsets.UTF_8).use { reader ->
                    parseStreamInto(
                        reader,
                        BlocklistSource.IN_APP_TRACKERS.format,
                        inAppDomains,
                        exceptions
                    )
                }
            }
            trackers.addAll(inAppDomains)
        }

        // Deduplicate across priority tiers (malware > trackers > ads) to minimize RAM
        // without changing evaluation results across any of the 4 modes.
        trackers.removeAll(malware)
        ads.removeAll(malware)
        ads.removeAll(trackers)

        val allow = vault.getAllowlist()
        val nextSnapshot = RuleSnapshot(
            malwareDomains = malware,
            trackerDomains = trackers,
            adDomains = ads,
            exceptionDomains = exceptions,
            userAllowlist = allow,
            loadedFromFallback = usingFallback
        )
        snapshot = nextSnapshot
        initialized = true

        val summary = ensureInventoryLoadedFromCacheLocked(inAppDomains.size)
        val prevMeta = vault.blocklistMeta.value
        val updatedMeta = BlocklistMeta(
            totalDomains = malware.size + trackers.size + ads.size,
            adsCount = ads.size,
            trackersCount = trackers.size,
            malwareCount = malware.size,
            lastUpdatedMs = if (!usingFallback) prevMeta.lastUpdatedMs else 0L,
            usingFallbackAsset = usingFallback,
            lastError = integrityError ?: prevMeta.lastError,
            inAppTrackersDomainsCount = inAppDomains.size,
            inAppTrackersCount = summary.trackersCount,
            inAppTrackersAppsCount = summary.appsCount
        )
        vault.saveBlocklistMeta(updatedMeta)
        return updatedMeta
    }

    fun refreshInAppTrackersAsync(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            runCatching { refreshInAppTrackers() }
        }
    }

    suspend fun refreshInAppTrackers(): Result<InAppTrackerSummary> = withContext(Dispatchers.IO) {
        if (!vault.getMode().isEnabled) {
            return@withContext Result.success(_inAppSummary.value)
        }
        scanMutex.withLock {
            if (!vault.getMode().isEnabled) {
                return@withLock Result.success(_inAppSummary.value)
            }
            val prevSummary = _inAppSummary.value
            val inAppFile = File(storageDir, BlocklistSource.IN_APP_TRACKERS.fileName)
            _inAppSummary.value = prevSummary.copy(isScanning = true)
            try {
                if (!storageDir.exists()) storageDir.mkdirs()
                TrackerNetworkDatabase.ensureLoaded(appContext)

                val cached = loadScanCache()
                val nextCachePackages = LinkedHashMap<String, CachedPackageScan>()
                val installed = HPackages.getInstalledPackages(0)
                val pm = appContext.packageManager
                val selfPackage = appContext.packageName

                val allInternalDomains = TreeSet<String>()
                val distinctTrackerKeys = HashSet<String>()
                val inventoryItems = mutableListOf<AppTrackerInventoryItem>()
                var packagesChanged = cached.lastScannedMs <= 0L || !inAppFile.exists()

                for (pkgInfo in installed) {
                    currentCoroutineContext().ensureActive()
                    val pkgName = pkgInfo.packageName ?: continue
                    if (pkgName == selfPackage) continue
                    val appInfo = pkgInfo.applicationInfo ?: continue
                    if (HPackages.isAppUninstalled(appInfo)) continue
                    if (appInfo.sourceDir.isNullOrBlank()) continue

                    val versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo)
                    val lastUpdateTime = pkgInfo.lastUpdateTime
                    val appLabel = runCatching {
                        appInfo.loadLabel(pm)?.toString()?.trim()
                    }.getOrNull()?.takeIf { it.isNotEmpty() } ?: pkgName

                    val existing = cached.packages[pkgName]
                    val detectedTrackers: List<CachedTrackerRef> = if (
                        existing != null &&
                        existing.versionCode == versionCode &&
                        existing.lastUpdateTime == lastUpdateTime
                    ) {
                        if (existing.appName != appLabel) packagesChanged = true
                        existing.trackers
                    } else {
                        packagesChanged = true
                        val report = ApkScanner.scanApplication(appContext, appInfo)
                        report.trackers.map { CachedTrackerRef(id = it.id, name = it.name) }
                    }

                    nextCachePackages[pkgName] = CachedPackageScan(
                        versionCode = versionCode,
                        lastUpdateTime = lastUpdateTime,
                        appName = appLabel,
                        trackers = detectedTrackers
                    )

                    if (detectedTrackers.isNotEmpty()) {
                        val appDomains = HashSet<String>()
                        val trackerEntries = mutableListOf<InAppTrackerEntry>()
                        for (tracker in detectedTrackers) {
                            val domains = TrackerNetworkDatabase.getDomainsForTracker(
                                context = appContext,
                                trackerId = tracker.id,
                                trackerName = tracker.name
                            )
                            if (domains.isNotEmpty()) {
                                appDomains.addAll(domains)
                                allInternalDomains.addAll(domains)
                            }
                            distinctTrackerKeys.add(tracker.id.ifBlank { tracker.name.lowercase(Locale.ROOT) })
                            trackerEntries.add(
                                InAppTrackerEntry(
                                    id = tracker.id,
                                    name = tracker.name,
                                    coveredDomainsCount = domains.size
                                )
                            )
                        }
                        inventoryItems.add(
                            AppTrackerInventoryItem(
                                packageName = pkgName,
                                appName = appLabel,
                                trackers = trackerEntries.sortedBy { it.name.lowercase(Locale.ROOT) },
                                coveredDomainsCount = appDomains.size
                            )
                        )
                    }
                }

                if (!packagesChanged && nextCachePackages.size != cached.packages.size) {
                    packagesChanged = true
                }

                if (!packagesChanged && inAppFile.exists()) {
                    val existingSummary = InAppTrackerSummary(
                        domainsCount = allInternalDomains.size,
                        trackersCount = distinctTrackerKeys.size,
                        appsCount = inventoryItems.size,
                        lastScannedMs = cached.lastScannedMs,
                        isScanning = false
                    )
                    inventoryItems.sortWith(
                        compareByDescending<AppTrackerInventoryItem> { it.coveredDomainsCount }
                            .thenByDescending { it.trackers.size }
                            .thenBy { it.appName.lowercase(Locale.ROOT) }
                    )
                    _inAppInventory.value = inventoryItems
                    _inAppSummary.value = existingSummary
                    if (!initialized) {
                        reloadFromDisk()
                    }
                    return@withLock Result.success(existingSummary)
                }

                inventoryItems.sortWith(
                    compareByDescending<AppTrackerInventoryItem> { it.coveredDomainsCount }
                        .thenByDescending { it.trackers.size }
                        .thenBy { it.appName.lowercase(Locale.ROOT) }
                )

                writeInternalDomainsFile(allInternalDomains)
                val nowMs = System.currentTimeMillis()
                saveScanCache(nowMs, nextCachePackages)

                val summary = InAppTrackerSummary(
                    domainsCount = allInternalDomains.size,
                    trackersCount = distinctTrackerKeys.size,
                    appsCount = inventoryItems.size,
                    lastScannedMs = nowMs,
                    isScanning = false
                )
                _inAppInventory.value = inventoryItems
                _inAppSummary.value = summary
                reloadFromDisk()
                Result.success(summary)
            } catch (e: CancellationException) {
                _inAppSummary.value = _inAppSummary.value.copy(isScanning = false)
                throw e
            } catch (e: Exception) {
                _inAppSummary.value = _inAppSummary.value.copy(isScanning = false)
                Result.failure(e)
            }
        }
    }

    private fun writeInternalDomainsFile(domains: Set<String>) {
        val targetFile = File(storageDir, BlocklistSource.IN_APP_TRACKERS.fileName)
        val tmpFile = File(storageDir, "${BlocklistSource.IN_APP_TRACKERS.fileName}.tmp")
        tmpFile.bufferedWriter(Charsets.UTF_8).use { writer ->
            for (domain in domains) {
                writer.write(domain)
                writer.newLine()
            }
        }
        if (targetFile.exists()) targetFile.delete()
        if (!tmpFile.renameTo(targetFile)) {
            tmpFile.copyTo(targetFile, overwrite = true)
            tmpFile.delete()
        }
    }

    private data class LoadedScanCache(
        val lastScannedMs: Long = 0L,
        val packages: Map<String, CachedPackageScan> = emptyMap()
    )

    private fun loadScanCache(): LoadedScanCache {
        val file = File(storageDir, SCAN_CACHE_FILE)
        if (!file.exists() || file.length() <= 0L) return LoadedScanCache()
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            if (root.optInt("schemaVersion", 0) != SCAN_CACHE_SCHEMA_VERSION) {
                return@runCatching LoadedScanCache()
            }
            val lastScannedMs = root.optLong("lastScannedMs", 0L)
            val pkgsObj = root.optJSONObject("packages") ?: return@runCatching LoadedScanCache(lastScannedMs)
            val result = LinkedHashMap<String, CachedPackageScan>(pkgsObj.length())
            val keys = pkgsObj.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val item = pkgsObj.optJSONObject(pkg) ?: continue
                val trackersArr = item.optJSONArray("trackers")
                val trackers = if (trackersArr != null && trackersArr.length() > 0) {
                    buildList(trackersArr.length()) {
                        for (i in 0 until trackersArr.length()) {
                            val tObj = trackersArr.optJSONObject(i) ?: continue
                            val id = tObj.optString("id").trim()
                            val name = tObj.optString("name").trim()
                            if (name.isNotEmpty()) add(CachedTrackerRef(id = id, name = name))
                        }
                    }
                } else emptyList()
                result[pkg] = CachedPackageScan(
                    versionCode = item.optLong("vc", 0L),
                    lastUpdateTime = item.optLong("lu", 0L),
                    appName = item.optString("name", pkg).ifBlank { pkg },
                    trackers = trackers
                )
            }
            LoadedScanCache(lastScannedMs = lastScannedMs, packages = result)
        }.getOrDefault(LoadedScanCache())
    }

    private fun saveScanCache(lastScannedMs: Long, packages: Map<String, CachedPackageScan>) {
        val targetFile = File(storageDir, SCAN_CACHE_FILE)
        val tmpFile = File(storageDir, "$SCAN_CACHE_FILE.tmp")
        runCatching {
            val pkgsObj = JSONObject()
            for ((pkg, entry) in packages) {
                val trackersArr = JSONArray()
                for (t in entry.trackers) {
                    trackersArr.put(
                        JSONObject().apply {
                            put("id", t.id)
                            put("name", t.name)
                        }
                    )
                }
                pkgsObj.put(
                    pkg,
                    JSONObject().apply {
                        put("vc", entry.versionCode)
                        put("lu", entry.lastUpdateTime)
                        put("name", entry.appName)
                        put("trackers", trackersArr)
                    }
                )
            }
            val root = JSONObject().apply {
                put("schemaVersion", SCAN_CACHE_SCHEMA_VERSION)
                put("lastScannedMs", lastScannedMs)
                put("packages", pkgsObj)
            }
            tmpFile.writeText(root.toString(), Charsets.UTF_8)
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
        }.onFailure {
            runCatching { tmpFile.delete() }
        }
    }

    private fun ensureInventoryLoadedFromCacheLocked(inAppDomainCount: Int): InAppTrackerSummary {
        val current = _inAppSummary.value
        if (current.lastScannedMs > 0L) {
            return current
        }
        val cached = loadScanCache()
        if (cached.lastScannedMs <= 0L) {
            return current.copy(domainsCount = inAppDomainCount)
        }
        TrackerNetworkDatabase.ensureLoaded(appContext)
        val distinctTrackers = HashSet<String>()
        val items = mutableListOf<AppTrackerInventoryItem>()
        for ((pkgName, pkgScan) in cached.packages) {
            if (pkgScan.trackers.isEmpty()) continue
            val appDomains = HashSet<String>()
            val entries = mutableListOf<InAppTrackerEntry>()
            for (t in pkgScan.trackers) {
                val domains = TrackerNetworkDatabase.getDomainsForTracker(appContext, t.id, t.name)
                if (domains.isNotEmpty()) appDomains.addAll(domains)
                distinctTrackers.add(t.id.ifBlank { t.name.lowercase(Locale.ROOT) })
                entries.add(InAppTrackerEntry(id = t.id, name = t.name, coveredDomainsCount = domains.size))
            }
            items.add(
                AppTrackerInventoryItem(
                    packageName = pkgName,
                    appName = pkgScan.appName,
                    trackers = entries.sortedBy { it.name.lowercase(Locale.ROOT) },
                    coveredDomainsCount = appDomains.size
                )
            )
        }
        items.sortWith(
            compareByDescending<AppTrackerInventoryItem> { it.coveredDomainsCount }
                .thenByDescending { it.trackers.size }
                .thenBy { it.appName.lowercase(Locale.ROOT) }
        )
        val hydrated = InAppTrackerSummary(
            domainsCount = inAppDomainCount,
            trackersCount = distinctTrackers.size,
            appsCount = items.size,
            lastScannedMs = cached.lastScannedMs,
            isScanning = current.isScanning
        )
        _inAppInventory.value = items
        _inAppSummary.value = hydrated
        return hydrated
    }

    suspend fun downloadAllLists(): Result<BlocklistMeta> = withContext(Dispatchers.IO) {
        updateMutex.withLock {
            _isUpdating.value = true
            try {
                if (!storageDir.exists()) storageDir.mkdirs()
                val failures = mutableListOf<String>()
                val httpCache = loadHttpCache().toMutableMap()
                var anyRemoteUpdated = false

                for (source in BlocklistSource.REMOTE_SOURCES) {
                    val outcome = downloadSingleSource(source, httpCache[source.id])
                    if (outcome.isFailure) {
                        val reason = outcome.exceptionOrNull()?.message ?: "Download failed"
                        failures += "${source.name}: $reason"
                    } else {
                        val info = outcome.getOrThrow()
                        if (info.updated) anyRemoteUpdated = true
                        info.cacheEntry?.let { httpCache[source.id] = it }
                    }
                }
                saveHttpCache(httpCache)

                // Always refresh the local In-app trackers source on every update when Shield is enabled
                val prevInAppMs = _inAppSummary.value.lastScannedMs
                refreshInAppTrackers()
                val inAppUpdated = _inAppSummary.value.lastScannedMs != prevInAppMs

                if (failures.size == BlocklistSource.REMOTE_SOURCES.size) {
                    val errMsg = failures.firstOrNull() ?: "Unable to download blocklists"
                    val prev = vault.blocklistMeta.value
                    vault.saveBlocklistMeta(prev.copy(lastError = errMsg))
                    return@withContext Result.failure(IllegalStateException(errMsg))
                }

                val nowMs = System.currentTimeMillis()
                val meta = if (anyRemoteUpdated || inAppUpdated || !initialized || vault.blocklistMeta.value.usingFallbackAsset) {
                    reloadFromDisk()
                } else {
                    vault.blocklistMeta.value
                }
                val finalMeta = meta.copy(
                    lastUpdatedMs = nowMs,
                    usingFallbackAsset = false,
                    lastError = if (failures.isNotEmpty()) failures.joinToString("; ") else null
                )
                vault.saveBlocklistMeta(finalMeta)
                Result.success(finalMeta)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: "Blocklist update failed"
                val prev = vault.blocklistMeta.value
                vault.saveBlocklistMeta(prev.copy(lastError = msg))
                Result.failure(e)
            } finally {
                _isUpdating.value = false
            }
        }
    }

    private fun loadHttpCache(): Map<String, CachedHttpSource> {
        val file = File(storageDir, HTTP_CACHE_FILE)
        if (!file.exists() || file.length() <= 0L) return emptyMap()
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val map = LinkedHashMap<String, CachedHttpSource>(root.length())
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val obj = root.optJSONObject(key) ?: continue
                map[key] = CachedHttpSource(
                    etag = obj.optString("etag").ifBlank { null },
                    lastModified = obj.optString("lastModified").ifBlank { null },
                    sha256 = obj.optString("sha256").ifBlank { null },
                    storedBytes = obj.optLong("storedBytes", 0L)
                )
            }
            map
        }.getOrDefault(emptyMap())
    }

    private fun saveHttpCache(cache: Map<String, CachedHttpSource>) {
        val targetFile = File(storageDir, HTTP_CACHE_FILE)
        val tmpFile = File(storageDir, "$HTTP_CACHE_FILE.tmp")
        runCatching {
            val root = JSONObject()
            for ((id, entry) in cache) {
                if (entry.etag.isNullOrBlank() && entry.lastModified.isNullOrBlank() && entry.sha256.isNullOrBlank()) {
                    continue
                }
                root.put(
                    id,
                    JSONObject().apply {
                        if (!entry.etag.isNullOrBlank()) put("etag", entry.etag)
                        if (!entry.lastModified.isNullOrBlank()) put("lastModified", entry.lastModified)
                        if (!entry.sha256.isNullOrBlank()) put("sha256", entry.sha256)
                        if (entry.storedBytes > 0L) put("storedBytes", entry.storedBytes)
                    }
                )
            }
            tmpFile.writeText(root.toString(), Charsets.UTF_8)
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
        }.onFailure {
            runCatching { tmpFile.delete() }
        }
    }

    private class CountingDigestInputStream(
        private val delegate: InputStream,
        private val rawDigest: MessageDigest?
    ) : InputStream() {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = delegate.read()
            if (b >= 0) {
                bytesRead++
                rawDigest?.update(b.toByte())
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) {
                bytesRead += n.toLong()
                rawDigest?.update(b, off, n)
            }
            return n
        }

        override fun close() {
            delegate.close()
        }
    }

    private fun computeFileSha256(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val r = input.read(buf)
                if (r <= 0) break
                digest.update(buf, 0, r)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private fun fetchExpectedSha256(checksumUrl: String): String? = runCatching {
        val req = Request.Builder()
            .url(checksumUrl)
            .header("User-Agent", USER_AGENT)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val text = resp.body?.string()?.trim() ?: return@use null
            val token = text.split(' ', '\t', '\n', '\r').firstOrNull { it.length == 64 } ?: return@use null
            if (token.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                token.lowercase(Locale.ROOT)
            } else null
        }
    }.getOrNull()

    private fun downloadSingleSource(
        source: BlocklistSource,
        cachedHttp: CachedHttpSource?
    ): Result<SourceDownloadOutcome> {
        val targetFile = File(storageDir, source.fileName)
        val tmpFile = File(storageDir, "${source.fileName}.tmp")
        return runCatching {
            val expectedRemoteSha = source.checksumUrl?.let { fetchExpectedSha256(it) }
            val reqBuilder = Request.Builder()
                .url(source.url)
                .header("User-Agent", USER_AGENT)
            val hasLocalFile = targetFile.exists() && targetFile.length() > 0L
            if (hasLocalFile && cachedHttp != null) {
                cachedHttp.etag?.takeIf { it.isNotBlank() }?.let {
                    reqBuilder.header("If-None-Match", it)
                }
                cachedHttp.lastModified?.takeIf { it.isNotBlank() }?.let {
                    reqBuilder.header("If-Modified-Since", it)
                }
            }

            var nextCacheEntry: CachedHttpSource? = cachedHttp
            var wasUpdated = false
            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                if (response.code == 304 && hasLocalFile) {
                    val newEtag = response.header("ETag")?.takeIf { it.isNotBlank() } ?: cachedHttp?.etag
                    val newLastMod = response.header("Last-Modified")?.takeIf { it.isNotBlank() } ?: cachedHttp?.lastModified
                    val existingSha = cachedHttp?.sha256 ?: computeFileSha256(targetFile)
                    nextCacheEntry = CachedHttpSource(
                        etag = newEtag,
                        lastModified = newLastMod,
                        sha256 = existingSha,
                        storedBytes = targetFile.length()
                    )
                    return@use
                }
                if (!response.isSuccessful) {
                    throw IllegalStateException("HTTP ${response.code}")
                }
                val body = response.body ?: throw IllegalStateException("Empty body")
                val declaredLength = body.contentLength()
                val rawDigest = if (expectedRemoteSha != null) MessageDigest.getInstance("SHA-256") else null
                val countingStream = CountingDigestInputStream(body.byteStream(), rawDigest)
                var linesWritten = 0
                countingStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    tmpFile.bufferedWriter(Charsets.UTF_8).use { writer ->
                        var line = reader.readLine()
                        while (line != null) {
                            val cleaned = extractNormalizedLineForStorage(line, source.format)
                            if (cleaned != null) {
                                writer.write(cleaned)
                                writer.newLine()
                                linesWritten++
                            }
                            line = reader.readLine()
                        }
                    }
                }
                val bytesRead = countingStream.bytesRead
                if (declaredLength > 0L && bytesRead != declaredLength) {
                    throw IllegalStateException("Truncated download ($bytesRead != $declaredLength bytes)")
                }
                if (source.minBytes > 0L && bytesRead < source.minBytes) {
                    throw IllegalStateException("Blocklist payload too small ($bytesRead < ${source.minBytes} bytes)")
                }
                if (linesWritten == 0 || (source.minEntries > 0 && linesWritten < source.minEntries)) {
                    throw IllegalStateException("Parsed entries below threshold ($linesWritten < ${source.minEntries})")
                }
                if (expectedRemoteSha != null && rawDigest != null) {
                    val actualRemoteSha = rawDigest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualRemoteSha.equals(expectedRemoteSha, ignoreCase = true)) {
                        throw IllegalStateException("SHA-256 mismatch against upstream checksum")
                    }
                }

                val storedSha = computeFileSha256(tmpFile)
                    ?: throw IllegalStateException("Failed computing stored file SHA-256")

                if (targetFile.exists()) targetFile.delete()
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
                wasUpdated = true
                nextCacheEntry = CachedHttpSource(
                    etag = response.header("ETag")?.takeIf { it.isNotBlank() },
                    lastModified = response.header("Last-Modified")?.takeIf { it.isNotBlank() },
                    sha256 = storedSha,
                    storedBytes = targetFile.length()
                )
            }
            SourceDownloadOutcome(updated = wasUpdated, cacheEntry = nextCacheEntry)
        }.onFailure {
            runCatching { tmpFile.delete() }
        }
    }

    private fun extractNormalizedLineForStorage(rawLine: String, format: BlocklistFormat): String? {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) return null
        return when (format) {
            BlocklistFormat.DOMAINS -> {
                if (trimmed.startsWith('#') || trimmed.startsWith('!')) null
                else normalizeCandidateDomain(trimmed)
            }
            BlocklistFormat.HOSTS -> {
                if (trimmed.startsWith('#')) null
                else {
                    val noComment = trimmed.substringBefore('#').trim()
                    val firstSpace = indexOfWhitespace(noComment)
                    if (firstSpace <= 0) null
                    else {
                        val ipPart = noComment.substring(0, firstSpace)
                        if (ipPart != "0.0.0.0" && ipPart != "127.0.0.1") null
                        else {
                            val rest = noComment.substring(firstSpace + 1).trim()
                            val domainToken = rest.substringBefore(' ').substringBefore('\t')
                            val d = normalizeCandidateDomain(domainToken)
                            if (d == null || d == "localhost" || d == "localhost.localdomain" || d == "broadcasthost") null
                            else d
                        }
                    }
                }
            }
            BlocklistFormat.ADBLOCK -> {
                if (trimmed.startsWith('!') || trimmed.startsWith('#') || trimmed.startsWith('[')) null
                else if (trimmed.startsWith("@@||")) {
                    val rule = parseAdblockDomain(trimmed.substring(4)) ?: return null
                    "@@$rule"
                } else if (trimmed.startsWith("||")) {
                    parseAdblockDomain(trimmed.substring(2))
                } else null
            }
        }
    }

    private fun parseAdblockDomain(afterPrefix: String): String? {
        val caretIdx = afterPrefix.indexOf('^')
        val endIdx = if (caretIdx >= 0) caretIdx else afterPrefix.indexOf('$').let { if (it >= 0) it else afterPrefix.length }
        if (endIdx <= 0) return null
        val domainPart = afterPrefix.substring(0, endIdx)
        if (domainPart.contains('/') || domainPart.contains('*')) return null
        if (caretIdx >= 0 && caretIdx + 1 < afterPrefix.length) {
            val modifier = afterPrefix.substring(caretIdx + 1)
            if (modifier.contains("dnsrewrite=", ignoreCase = true) ||
                modifier.contains("badfilter", ignoreCase = true)
            ) {
                return null
            }
        }
        return normalizeCandidateDomain(domainPart)
    }

    private fun parseStreamInto(
        reader: BufferedReader,
        format: BlocklistFormat,
        target: MutableSet<String>,
        exceptions: MutableSet<String>
    ) {
        var line = reader.readLine()
        while (line != null) {
            val t = line.trim()
            if (t.isNotEmpty()) {
                if (t.startsWith("@@")) {
                    val ex = normalizeCandidateDomain(t.substring(2))
                    if (ex != null) exceptions.add(ex)
                } else if (format == BlocklistFormat.ADBLOCK && (t.startsWith("||") || t.startsWith('!') || t.startsWith('['))) {
                    val parsed = extractNormalizedLineForStorage(t, BlocklistFormat.ADBLOCK)
                    if (parsed != null) {
                        if (parsed.startsWith("@@")) exceptions.add(parsed.substring(2))
                        else target.add(parsed)
                    }
                } else if (format == BlocklistFormat.HOSTS && (t.startsWith("0.0.0.0") || t.startsWith("127.0.0.1") || t.startsWith('#'))) {
                    val parsed = extractNormalizedLineForStorage(t, BlocklistFormat.HOSTS)
                    if (parsed != null) target.add(parsed)
                } else {
                    val norm = normalizeCandidateDomain(t)
                    if (norm != null) target.add(norm)
                }
            }
            line = reader.readLine()
        }
    }

    private fun loadFallbackAsset(
        malware: MutableSet<String>,
        trackers: MutableSet<String>,
        ads: MutableSet<String>
    ) {
        runCatching {
            appContext.assets.open(FALLBACK_ASSET).use { stream ->
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty() && !trimmed.startsWith('#')) {
                            val sep = trimmed.indexOf('|')
                            if (sep > 0) {
                                val cat = trimmed.substring(0, sep).lowercase(Locale.ROOT)
                                val domain = normalizeCandidateDomain(trimmed.substring(sep + 1))
                                if (domain != null) {
                                    when (cat) {
                                        "malware" -> malware.add(domain)
                                        "trackers" -> trackers.add(domain)
                                        else -> ads.add(domain)
                                    }
                                }
                            } else {
                                normalizeCandidateDomain(trimmed)?.let { ads.add(it) }
                            }
                        }
                        line = reader.readLine()
                    }
                }
            }
        }
    }

    fun evaluate(rawDomain: String, mode: ShieldMode): BlockDecision {
        if (mode == ShieldMode.OFF) return BlockDecision(false)
        ensureLoaded()

        val domain = rawDomain.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (domain.isEmpty() || !domain.contains('.')) return BlockDecision(false)

        val snap = snapshot
        // User allowlist & AdBlock exception rules always win over blocks
        if (findMatchingSuffix(domain, snap.userAllowlist) != null) {
            return BlockDecision(false)
        }
        if (findMatchingSuffix(domain, snap.exceptionDomains) != null) {
            return BlockDecision(false)
        }

        // M-2: Block known browser/OS DoH & DoT bypass domains while Shield is active.
        findMatchingSuffix(domain, DOH_BYPASS_DOMAINS)?.let { match ->
            return BlockDecision(true, ShieldCategory.TRACKERS, match)
        }

        findMatchingSuffix(domain, snap.malwareDomains)?.let { match ->
            return BlockDecision(true, ShieldCategory.MALWARE, match)
        }

        if (mode == ShieldMode.MALWARE_TRACKERS || mode == ShieldMode.FULL) {
            findMatchingSuffix(domain, snap.trackerDomains)?.let { match ->
                return BlockDecision(true, ShieldCategory.TRACKERS, match)
            }
        }

        if (mode == ShieldMode.FULL) {
            findMatchingSuffix(domain, snap.adDomains)?.let { match ->
                return BlockDecision(true, ShieldCategory.ADS, match)
            }
        }

        return BlockDecision(false)
    }

    private fun findMatchingSuffix(domain: String, set: Set<String>): String? {
        if (set.isEmpty()) return null
        var candidate: String = domain
        while (true) {
            if (set.contains(candidate)) return candidate
            val dot = candidate.indexOf('.')
            if (dot < 0 || dot + 1 >= candidate.length) break
            candidate = candidate.substring(dot + 1)
        }
        return null
    }

    private fun indexOfWhitespace(s: String): Int {
        for (i in s.indices) {
            if (s[i] == ' ' || s[i] == '\t') return i
        }
        return -1
    }

    private fun normalizeCandidateDomain(raw: String): String? {
        var s = raw.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (s.startsWith("*.")) s = s.substring(2)
        if (s.length < 3 || s.length > 253) return null
        val dotIdx = s.indexOf('.')
        if (dotIdx <= 0 || dotIdx == s.length - 1) return null
        var allDigitsAndDots = true
        for (i in s.indices) {
            val ch = s[i]
            val valid = (ch in 'a'..'z') || (ch in '0'..'9') || ch == '-' || ch == '.' || ch == '_'
            if (!valid) return null
            if (ch !in '0'..'9' && ch != '.') allDigitsAndDots = false
        }
        if (allDigitsAndDots) return null
        return s
    }
}
