package com.sanctum.tower.terminal

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.StatFs
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.cancellation.CancellationException

object SanctumBootstrapInstaller {
    private const val TAG = "SanctumBootstrap"
    private const val PROFILE_D_UNSET_SCRIPT = "00-sanctum-unset-ld-library-path.sh"
    private const val PROFILE_D_SPLASH_SCRIPT = "99-veritas-splash.sh"
    private const val PROFILE_D_SHIZUKU_SCRIPT = "99z-sanctum-shizuku.sh"
    private const val PROFILE_D_SECOND_STAGE_FALLBACK = "01-termux-bootstrap-second-stage-fallback.sh"

    data class BootstrapTarget(
        val arch: String,
        val url: String,
        val expectedSha256: String
    )

    sealed class InstallProgress {
        data class Downloading(val bytesRead: Long, val totalBytes: Long) : InstallProgress()
        data object Verifying : InstallProgress()
        data class Extracting(val entriesProcessed: Int) : InstallProgress()
        data object FinishingSetup : InstallProgress()
        data object Completed : InstallProgress()
        data class Error(val message: String) : InstallProgress()
    }

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun resolveBootstrapTarget(): BootstrapTarget {
        val abis = Build.SUPPORTED_ABIS
        val is64 = Process.is64Bit()
        return when {
            is64 && abis.contains("arm64-v8a") -> BootstrapTarget(
                arch = "aarch64",
                url = SanctumTermuxConstants.BOOTSTRAP_URL_AARCH64,
                expectedSha256 = SanctumTermuxConstants.BOOTSTRAP_SHA256_AARCH64
            )
            abis.contains("armeabi-v7a") -> BootstrapTarget(
                arch = "arm",
                url = SanctumTermuxConstants.BOOTSTRAP_URL_ARM,
                expectedSha256 = SanctumTermuxConstants.BOOTSTRAP_SHA256_ARM
            )
            else -> throw IllegalStateException(
                "Unsupported CPU ABI (${abis.joinToString()}). Only arm64-v8a and armeabi-v7a are supported."
            )
        }
    }

    fun isBootstrapInstalled(context: Context): Boolean {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        val installed = sp.getBoolean(SanctumTermuxConstants.PREF_BOOTSTRAP_INSTALLED, false)
        val storedVersion = sp.getString(SanctumTermuxConstants.PREF_BOOTSTRAP_VERSION, null)
        val storedArch = sp.getString(SanctumTermuxConstants.PREF_BOOTSTRAP_ARCH, null)
        val targetArch = runCatching { resolveBootstrapTarget().arch }.getOrNull() ?: return false

        if (!installed || storedVersion != SanctumTermuxConstants.BOOTSTRAP_VERSION || storedArch != targetArch) {
            return false
        }

        val prefixDir = SanctumTermuxConstants.hostPrefixDir(context)
        if (!prefixDir.isDirectory || isDirectoryEffectivelyEmpty(prefixDir)) {
            return false
        }

        val binDir = SanctumTermuxConstants.hostBinDir(context)
        val hasShell = File(binDir, "login").exists() || File(binDir, "bash").exists()
        if (!hasShell) return false

        if (SanctumShellEnvironment.verifyNativeBinaries(context) != null) {
            return false
        }

        return true
    }

    fun isSecondStageCompleted(context: Context): Boolean {
        val lockPath = SanctumTermuxConstants.hostSecondStageLock(context).absolutePath
        return try {
            Os.lstat(lockPath)
            true
        } catch (_: ErrnoException) {
            false
        }
    }

    fun wipePrefixForReinstall(context: Context) {
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putBoolean(SanctumTermuxConstants.PREF_BOOTSTRAP_INSTALLED, false)
            putBoolean(SanctumTermuxConstants.PREF_APT_CACHE_DIRS_READY, false)
            remove(SanctumTermuxConstants.PREF_BOOTSTRAP_VERSION)
            remove(SanctumTermuxConstants.PREF_BOOTSTRAP_ARCH)
        }
        deleteRecursivelySafe(SanctumTermuxConstants.hostStagingPrefixDir(context))
        deleteRecursivelySafe(SanctumTermuxConstants.hostPrefixDir(context))
        // Intentionally preserve hostHomeDir(context) user files
    }

    suspend fun installBootstrap(
        context: Context,
        onProgress: suspend (InstallProgress) -> Unit
    ) = withContext(Dispatchers.IO) {
        suspend fun emit(progress: InstallProgress) = withContext(Dispatchers.Main) {
            onProgress(progress)
        }

        var zipFile: File? = null
        val stagingDir = SanctumTermuxConstants.hostStagingPrefixDir(context)
        val prefixDir = SanctumTermuxConstants.hostPrefixDir(context)

        try {
            VeritasStorageMigration.migrateIfNeeded(context)
            val filesDir = context.filesDir
            if (!filesDir.exists() && !filesDir.mkdirs()) {
                throw IOException("App files directory is not accessible: ${filesDir.absolutePath}")
            }
            if (!filesDir.isDirectory || !filesDir.canWrite()) {
                throw IOException("App files directory is not writable: ${filesDir.absolutePath}")
            }

            SanctumShellEnvironment.verifyNativeBinaries(context)?.let { missing ->
                throw IllegalStateException(missing)
            }

            val statFs = StatFs(filesDir.absolutePath)
            val availableBytes = statFs.availableBytes
            if (availableBytes < SanctumTermuxConstants.MIN_FREE_BYTES) {
                val availMb = availableBytes / (1024L * 1024L)
                throw IOException(
                    "Insufficient storage space: ${availMb} MB available, at least 150 MB required."
                )
            }

            val target = resolveBootstrapTarget()
            zipFile = SanctumTermuxConstants.bootstrapZipFile(context, target.arch)

            // Clean any stale staging/zip before starting
            deleteRecursivelySafe(stagingDir)
            if (zipFile.exists()) zipFile.delete()

            // Clear install marker before replacing prefix
            PreferenceManager.getDefaultSharedPreferences(context).edit {
                putBoolean(SanctumTermuxConstants.PREF_BOOTSTRAP_INSTALLED, false)
                putBoolean(SanctumTermuxConstants.PREF_APT_CACHE_DIRS_READY, false)
            }

            // 1. Download zip while computing SHA-256
            emit(InstallProgress.Downloading(0L, -1L))
            val computedDigest = downloadBootstrapZip(target.url, zipFile) { read, total ->
                emit(InstallProgress.Downloading(read, total))
            }

            currentCoroutineContext().ensureActive()

            // 2. Verify SHA-256
            emit(InstallProgress.Verifying)
            if (!computedDigest.equals(target.expectedSha256, ignoreCase = true)) {
                throw IOException(
                    "Bootstrap SHA-256 mismatch (expected ${target.expectedSha256.take(12)}…, got ${computedDigest.take(12)}…)"
                )
            }

            // 3. Extract directly from File (never hold zip in byte[])
            emit(InstallProgress.Extracting(0))
            deleteRecursivelySafe(prefixDir)
            ensureDirWithMode(stagingDir, 0b111_000_000) // 0700
            ensureDirWithMode(SanctumTermuxConstants.hostHomeDir(context), 0b111_000_000)

            extractZipToStaging(zipFile, stagingDir) { entriesCount ->
                emit(InstallProgress.Extracting(entriesCount))
            }

            // Ensure tmp dir & profile.d scripts exist in staging
            ensureDirWithMode(File(stagingDir, "tmp"), 0b111_000_000)
            writeUnsetLdLibraryPathSnippet(stagingDir)
            writeSplashProfileSnippet(
                File(stagingDir, "etc/profile.d"),
                isDisableCmatrixEnabled(context)
            )
            writeShizukuProfileSnippet(context, File(stagingDir, "etc/profile.d"))

            // Atomic move staging -> prefix
            if (!stagingDir.renameTo(prefixDir)) {
                throw IOException("Failed to move staging prefix to ${prefixDir.absolutePath}")
            }

            // Delete zip immediately after verified extraction + rename
            zipFile.delete()
            zipFile = null

            // 4. Finishing setup: runtime libs, termux.env, second-stage trigger verification / fallback
            emit(InstallProgress.FinishingSetup)
            SanctumShellEnvironment.ensureProotRuntimeLibs(context)
            SanctumShellEnvironment.writeEnvironmentToFile(context)

            if (!isProfileDTriggerChainIntact(context) && !isSecondStageCompleted(context)) {
                Log.w(TAG, "profile.d second-stage trigger chain missing or incomplete; running second-stage explicitly in proot")
                runSecondStageInProot(context)
            }
            ensureGuestAptCacheDirs(context)
            ensureSessionStartupFiles(context)

            PreferenceManager.getDefaultSharedPreferences(context).edit {
                putBoolean(SanctumTermuxConstants.PREF_BOOTSTRAP_INSTALLED, true)
                putString(SanctumTermuxConstants.PREF_BOOTSTRAP_VERSION, SanctumTermuxConstants.BOOTSTRAP_VERSION)
                putString(SanctumTermuxConstants.PREF_BOOTSTRAP_ARCH, target.arch)
            }

            emit(InstallProgress.Completed)
        } catch (ce: CancellationException) {
            zipFile?.delete()
            deleteRecursivelySafe(stagingDir)
            deleteRecursivelySafe(prefixDir)
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Bootstrap installation failed", t)
            zipFile?.delete()
            deleteRecursivelySafe(stagingDir)
            deleteRecursivelySafe(prefixDir)
            PreferenceManager.getDefaultSharedPreferences(context).edit {
                putBoolean(SanctumTermuxConstants.PREF_BOOTSTRAP_INSTALLED, false)
            }
            val msg = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            emit(InstallProgress.Error(msg))
        }
    }

    private suspend fun downloadBootstrapZip(
        url: String,
        destFile: File,
        onBytes: suspend (Long, Long) -> Unit
    ): String {
        val request = Request.Builder().url(url).build()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Download failed (HTTP ${response.code})")
            }
            val body = response.body ?: throw IOException("Empty download response")
            val totalBytes = body.contentLength()
            var totalRead = 0L
            var lastNotifyBytes = 0L
            var lastNotifyTime = 0L

            DigestInputStream(body.byteStream(), digest).use { dis ->
                FileOutputStream(destFile).use { fos ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = dis.read(buffer)
                        if (read == -1) break
                        fos.write(buffer, 0, read)
                        totalRead += read
                        val now = System.currentTimeMillis()
                        if (now - lastNotifyTime >= 100L || totalRead - lastNotifyBytes >= 65536L) {
                            lastNotifyTime = now
                            lastNotifyBytes = totalRead
                            onBytes(totalRead, totalBytes)
                        }
                    }
                }
            }
            onBytes(totalRead, totalBytes)
        }

        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun extractZipToStaging(
        zipFile: File,
        stagingDir: File,
        onProgress: suspend (Int) -> Unit
    ) {
        val stagingCanonical = stagingDir.canonicalPath + File.separator
        val buffer = ByteArray(8192)
        val symlinks = ArrayList<Pair<String, String>>(64)
        var entriesProcessed = 0
        var lastReport = 0L

        ZipInputStream(BufferedInputStream(FileInputStream(zipFile), 32 * 1024)).use { zipInput ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zipInput.nextEntry ?: break
                val entryName = entry.name

                if (entryName == "SYMLINKS.txt") {
                    val reader = BufferedReader(InputStreamReader(zipInput, Charsets.UTF_8))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) continue
                        val parts = line.split("←")
                        if (parts.size != 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
                            throw IOException("Malformed symlink line in SYMLINKS.txt: $line")
                        }
                        val targetLinkFile = File(stagingDir, parts[1])
                        if (!targetLinkFile.canonicalPath.startsWith(stagingCanonical)) {
                            throw SecurityException("Invalid symlink destination: ${parts[1]}")
                        }
                        targetLinkFile.parentFile?.let { ensureDir(it) }
                        symlinks.add(parts[0] to targetLinkFile.absolutePath)
                    }
                } else {
                    val targetFile = File(stagingDir, entryName)
                    val targetCanonical = targetFile.canonicalPath
                    if (targetCanonical != stagingDir.canonicalPath && !targetCanonical.startsWith(stagingCanonical)) {
                        throw SecurityException("Blocked zip-slip entry: $entryName")
                    }

                    if (entry.isDirectory) {
                        ensureDir(targetFile)
                    } else {
                        targetFile.parentFile?.let { ensureDir(it) }
                        FileOutputStream(targetFile).use { out ->
                            while (true) {
                                val readBytes = zipInput.read(buffer)
                                if (readBytes == -1) break
                                out.write(buffer, 0, readBytes)
                            }
                        }
                        if (shouldChmodExecutable(entryName)) {
                            Os.chmod(targetFile.absolutePath, 0b111_000_000) // 0700
                        }
                    }
                }

                entriesProcessed++
                val now = System.currentTimeMillis()
                if (now - lastReport >= 150L) {
                    lastReport = now
                    onProgress(entriesProcessed)
                }
            }
        }

        if (symlinks.isEmpty()) {
            throw IOException("No SYMLINKS.txt encountered in bootstrap archive")
        }

        for ((oldPath, newPath) in symlinks) {
            Os.symlink(oldPath, newPath)
        }
    }

    private fun shouldChmodExecutable(zipEntryName: String): Boolean {
        return zipEntryName.startsWith("bin/") ||
            zipEntryName.startsWith("libexec") ||
            zipEntryName.startsWith("lib/apt/apt-helper") ||
            zipEntryName.startsWith("lib/apt/methods") ||
            zipEntryName.startsWith("etc/termux/termux-bootstrap/second-stage/")
    }

    private fun writeUnsetLdLibraryPathSnippet(stagingDir: File) {
        val profileD = File(stagingDir, "etc/profile.d")
        ensureDir(profileD)
        val script = File(profileD, PROFILE_D_UNSET_SCRIPT)
        script.writeText("unset LD_LIBRARY_PATH\n", Charsets.UTF_8)
        runCatching { Os.chmod(script.absolutePath, 0b110_000_000) } // 0600
    }

    private fun isDisableCmatrixEnabled(context: Context): Boolean {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(SanctumTermuxConstants.PREF_TERMINAL_DISABLE_CMATRIX, false)
    }

    private fun writeSplashProfileSnippet(profileD: File, disableCmatrix: Boolean) {
        ensureDir(profileD)
        val script = File(profileD, PROFILE_D_SPLASH_SCRIPT)
        val content = if (disableCmatrix) {
            """
                # Veritas startup splash (disabled by user preference; interactive top-level TTY only)
                if [ -z "${'$'}{VERITAS_SPLASH_ACTIVE:-}" ] && [ -t 0 ] && [ -t 1 ]; then
                    export VERITAS_SPLASH_ACTIVE=1
                    printf '\033]2;${SanctumTermuxConstants.SPLASH_OSC_SKIPPED}\007'
                fi
            """.trimIndent() + "\n"
        } else {
            """
                # Veritas startup splash (interactive top-level TTY only; silent no-op if cmatrix missing)
                if [ -z "${'$'}{VERITAS_SPLASH_ACTIVE:-}" ] && [ -t 0 ] && [ -t 1 ]; then
                    export VERITAS_SPLASH_ACTIVE=1
                    if command -v cmatrix >/dev/null 2>&1; then
                        printf '\033]2;${SanctumTermuxConstants.SPLASH_OSC_START}\007'
                        if command -v timeout >/dev/null 2>&1; then
                            timeout --foreground -k 1s 4s cmatrix -b || true
                        else
                            cmatrix -b &
                            _veritas_cm=${'$'}!
                            sleep 4
                            kill "${'$'}_veritas_cm" 2>/dev/null || true
                            wait "${'$'}_veritas_cm" 2>/dev/null || true
                            unset _veritas_cm
                        fi
                        stty sane 2>/dev/null || true
                        printf '\033[?1049l\033[2J\033[H\033[0m'
                        printf '\033]2;${SanctumTermuxConstants.SPLASH_OSC_END}\007'
                    else
                        printf '\033]2;${SanctumTermuxConstants.SPLASH_OSC_SKIPPED}\007'
                    fi
                fi
            """.trimIndent() + "\n"
        }
        val existing = if (script.isFile) runCatching { script.readText(Charsets.UTF_8) }.getOrNull() else null
        if (existing != content) {
            script.writeText(content, Charsets.UTF_8)
        }
        runCatching { Os.chmod(script.absolutePath, 0b110_000_000) } // 0600
    }

    private fun writeShizukuProfileSnippet(context: Context, profileD: File) {
        ensureDir(profileD)
        val script = File(profileD, PROFILE_D_SHIZUKU_SCRIPT)
        val content = """
            # Veritas Sanctum Shizuku environment & live status diagnostic
            export RISH_APPLICATION_ID="${context.packageName}"
            export RISH_PRESERVE_ENV=1
            export SANCTUM_RISH_PATH="${SanctumTermuxConstants.GUEST_RISH_PATH}"
            export SANCTUM_RISH_DEX_PATH="${SanctumTermuxConstants.GUEST_RISH_DEX_PATH}"
            if [ -z "${'$'}{VERITAS_SHIZUKU_SHOWN:-}" ] && [ -t 0 ] && [ -t 1 ]; then
                export VERITAS_SHIZUKU_SHOWN=1
                if [ -x "${'$'}SANCTUM_RISH_PATH" ]; then
                    "${'$'}SANCTUM_RISH_PATH" --status-line 2>/dev/null || true
                fi
            fi
        """.trimIndent() + "\n"
        val existing = if (script.isFile) runCatching { script.readText(Charsets.UTF_8) }.getOrNull() else null
        if (existing != content) {
            script.writeText(content, Charsets.UTF_8)
        }
        runCatching { Os.chmod(script.absolutePath, 0b110_000_000) } // 0600
    }

    fun ensureSessionStartupFiles(context: Context) {
        VeritasStorageMigration.migrateIfNeeded(context)
        val homeDir = SanctumTermuxConstants.hostHomeDir(context)
        ensureDirWithMode(homeDir, 0b111_000_000)
        val hushlogin = SanctumTermuxConstants.hostHushloginFile(context)
        if (!hushlogin.exists()) {
            runCatching { hushlogin.createNewFile() }
        }
        val prefixDir = SanctumTermuxConstants.hostPrefixDir(context)
        if (prefixDir.isDirectory) {
            runCatching {
                val profileD = SanctumTermuxConstants.hostProfileDDir(context)
                writeSplashProfileSnippet(
                    profileD,
                    isDisableCmatrixEnabled(context)
                )
                writeShizukuProfileSnippet(context, profileD)
                SanctumShellEnvironment.writeEnvironmentToFile(context)
            }
            com.sanctum.tower.terminal.shizuku.ShizukuRishBridge.ensureStartedAndInstalled(context)
        }
    }

    private fun isProfileDTriggerChainIntact(context: Context): Boolean {
        val etcDir = SanctumTermuxConstants.hostEtcDir(context)
        val fallbackScript = File(SanctumTermuxConstants.hostProfileDDir(context), PROFILE_D_SECOND_STAGE_FALLBACK)
        if (!fallbackScript.exists()) return false

        val profileFile = File(etcDir, "profile")
        val bashrcFile = File(etcDir, "bash.bashrc")
        val profileSourcesD = profileFile.isFile && runCatching {
            profileFile.readText(Charsets.UTF_8).contains("profile.d")
        }.getOrDefault(false)
        val bashrcSourcesD = bashrcFile.isFile && runCatching {
            bashrcFile.readText(Charsets.UTF_8).contains("profile.d")
        }.getOrDefault(false)

        return profileSourcesD || bashrcSourcesD
    }

    fun ensureGuestAptCacheDirsIfNeeded(context: Context) {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        if (sp.getBoolean(SanctumTermuxConstants.PREF_APT_CACHE_DIRS_READY, false)) {
            return
        }
        ensureGuestAptCacheDirs(context)
    }

    fun ensureGuestAptCacheDirs(context: Context) {
        val guestCmd = listOf(
            "${SanctumTermuxConstants.GUEST_BIN_DIR_PATH}/bash",
            "-c",
            "mkdir -p ${SanctumTermuxConstants.GUEST_APT_CACHE_PARTIAL_DIR}"
        )
        try {
            val (exitCode, output) = runProotCommand(context, guestCmd)
            if (exitCode == 0) {
                PreferenceManager.getDefaultSharedPreferences(context).edit {
                    putBoolean(SanctumTermuxConstants.PREF_APT_CACHE_DIRS_READY, true)
                }
            } else {
                Log.w(TAG, "Guest apt cache mkdir exited with $exitCode: $output")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to create guest apt cache directory", t)
        }
    }

    private fun runSecondStageInProot(context: Context) {
        val secondStageHost = SanctumTermuxConstants.hostSecondStageScript(context)
        if (!secondStageHost.exists()) {
            Log.w(TAG, "Second-stage script not present at ${secondStageHost.absolutePath}, skipping.")
            return
        }

        val guestCmd = listOf(
            "${SanctumTermuxConstants.GUEST_BIN_DIR_PATH}/bash",
            SanctumTermuxConstants.GUEST_SECOND_STAGE_SCRIPT
        )
        val (exitCode, output) = runProotCommand(context, guestCmd)
        val logFile = SanctumTermuxConstants.hostSetupLogFile(context)
        logFile.writeText(output, Charsets.UTF_8)
        Log.i(TAG, "Explicit second-stage finished with exit=$exitCode\n$output")
        if (exitCode != 0) {
            throw IOException("Second-stage setup failed (exit code $exitCode). See ${logFile.name}.")
        }
    }

    private fun runProotCommand(context: Context, guestCmd: List<String>): Pair<Int, String> {
        val argv = SanctumShellEnvironment.buildProotArgv(context, guestCmd)
        val envArray = SanctumShellEnvironment.buildProotSessionEnvArray(context)

        val pb = ProcessBuilder(argv.toList())
        pb.directory(SanctumTermuxConstants.hostHomeDir(context).apply { mkdirs() })
        pb.redirectErrorStream(true)
        pb.environment().clear()
        for (entry in envArray) {
            val idx = entry.indexOf('=')
            if (idx > 0) {
                pb.environment()[entry.substring(0, idx)] = entry.substring(idx + 1)
            }
        }

        val process = pb.start()
        val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val exitCode = process.waitFor()
        return exitCode to output
    }

    private fun ensureDir(dir: File) {
        if (dir.isDirectory) return
        if (dir.exists()) {
            if (!dir.delete()) throw IOException("Cannot replace file with directory: ${dir.absolutePath}")
        }
        if (!dir.mkdirs() && !dir.isDirectory) {
            throw IOException("Failed to create directory: ${dir.absolutePath}")
        }
    }

    private fun ensureDirWithMode(dir: File, mode: Int) {
        ensureDir(dir)
        runCatching { Os.chmod(dir.absolutePath, mode) }
    }

    private fun isDirectoryEffectivelyEmpty(dir: File): Boolean {
        val children = dir.list() ?: return true
        return children.isEmpty()
    }

    private fun deleteRecursivelySafe(target: File) {
        val stat = try {
            Os.lstat(target.absolutePath)
        } catch (_: ErrnoException) {
            return
        }
        if (OsConstants.S_ISDIR(stat.st_mode)) {
            target.listFiles()?.forEach { child ->
                deleteRecursivelySafe(child)
            }
        }
        target.delete()
    }
}
