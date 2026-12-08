package com.sanctum.tower.terminal

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.sanctum.tower.BuildConfig
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

object SanctumShellEnvironment {
    private val SYSTEM_ENV_VARS = listOf(
        "ANDROID_ASSETS",
        "ANDROID_DATA",
        "ANDROID_ROOT",
        "ANDROID_STORAGE",
        "EXTERNAL_STORAGE",
        "ASEC_MOUNTPOINT",
        "LOOP_MOUNTPOINT",
        "ANDROID_RUNTIME_ROOT",
        "ANDROID_ART_ROOT",
        "ANDROID_I18N_ROOT",
        "ANDROID_TZDATA_ROOT",
        "BOOTCLASSPATH",
        "DEX2OATBOOTCLASSPATH",
        "SYSTEMSERVERCLASSPATH"
    )

    private val VALID_ENV_NAME = Regex("[a-zA-Z_][a-zA-Z0-9_]*")

    private val STORAGE_BINDS = listOf(
        "/storage/emulated/0" to "shared",
        "/storage/emulated/0/Download" to "downloads",
        "/storage/emulated/0/DCIM" to "dcim",
        "/storage/emulated/0/Pictures" to "pictures",
        "/storage/emulated/0/Music" to "music",
        "/storage/emulated/0/Movies" to "movies",
        "/storage/emulated/0/Documents" to "documents"
    )

    fun verifyNativeBinaries(context: Context): String? {
        val required = listOf(
            SanctumTermuxConstants.LIB_PROOT,
            SanctumTermuxConstants.LIB_PROOT_LOADER,
            SanctumTermuxConstants.LIB_TALLOC,
            SanctumTermuxConstants.LIB_ANDROID_SHMEM
        )
        for (libName in required) {
            val file = SanctumTermuxConstants.nativeLibFile(context, libName)
            if (!file.exists()) {
                return "Missing native binary: ${file.absolutePath}"
            }
        }
        return null
    }

    fun verifyBootstrapPreloadLibs(context: Context): String? {
        val preloadTarget = SanctumTermuxConstants.hostLdPreloadTargetLib(context)
        val targetStat = try {
            Os.lstat(preloadTarget.absolutePath)
        } catch (e: ErrnoException) {
            return "Missing ${preloadTarget.absolutePath}: ${e.message}"
        }
        if (!OsConstants.S_ISREG(targetStat.st_mode)) {
            return "Preload target is not a regular file: ${preloadTarget.absolutePath}"
        }

        val preloadLink = SanctumTermuxConstants.hostLdPreloadLib(context)
        val linkStat = try {
            Os.lstat(preloadLink.absolutePath)
        } catch (e: ErrnoException) {
            return "Missing ${preloadLink.absolutePath}: ${e.message}"
        }
        if (!OsConstants.S_ISLNK(linkStat.st_mode)) {
            return "Preload entry is not a symlink: ${preloadLink.absolutePath}"
        }
        val resolvedStat = try {
            Os.stat(preloadLink.absolutePath)
        } catch (e: ErrnoException) {
            return "Unresolved preload symlink ${preloadLink.absolutePath}: ${e.message}"
        }
        if (!OsConstants.S_ISREG(resolvedStat.st_mode)) {
            return "Preload symlink target is not a regular file: ${preloadLink.absolutePath}"
        }
        return null
    }

    /**
     * Resolves proot's DT_NEEDED `libtalloc.so.2` at runtime without modifying upstream binaries.
     * AGP only packages `*.so` files from `jniLibs` into `nativeLibraryDir`, so `libtalloc.so.2`
     * is copied from `<nativeLibraryDir>/libtalloc.so` into a private writable directory
     * (`files/proot-lib/libtalloc.so.2`) that is prepended to host `LD_LIBRARY_PATH`.
     */
    fun ensureProotRuntimeLibs(context: Context): File {
        val srcTalloc = SanctumTermuxConstants.nativeLibFile(context, SanctumTermuxConstants.LIB_TALLOC)
        if (!srcTalloc.exists()) {
            throw IllegalStateException("Missing ${SanctumTermuxConstants.LIB_TALLOC} in ${context.applicationInfo.nativeLibraryDir}")
        }
        val libDir = SanctumTermuxConstants.hostProotLibDir(context)
        if (!libDir.exists() && !libDir.mkdirs()) {
            throw IllegalStateException("Failed to create ${libDir.absolutePath}")
        }
        runCatching { Os.chmod(libDir.absolutePath, 0b111_000_000) } // 0700

        val dstTallocSoname = File(libDir, SanctumTermuxConstants.LIB_TALLOC_SONAME)
        val needsCopy = !dstTallocSoname.exists() ||
            dstTallocSoname.length() != srcTalloc.length() ||
            srcTalloc.lastModified() > dstTallocSoname.lastModified()

        if (needsCopy) {
            val tmpFile = File(libDir, "${SanctumTermuxConstants.LIB_TALLOC_SONAME}.tmp")
            FileInputStream(srcTalloc).use { input ->
                FileOutputStream(tmpFile).use { output ->
                    input.copyTo(output)
                }
            }
            runCatching { Os.chmod(tmpFile.absolutePath, 0b111_101_101) } // 0755
            if (!tmpFile.renameTo(dstTallocSoname)) {
                tmpFile.delete()
                throw IllegalStateException("Failed to prepare ${dstTallocSoname.absolutePath}")
            }
        }
        return libDir
    }

    fun buildGuestEnvironmentMap(context: Context): LinkedHashMap<String, String> {
        val env = LinkedHashMap<String, String>()

        for (name in SYSTEM_ENV_VARS) {
            val value = System.getenv(name)
            if (value != null && !value.contains('\u0000')) {
                env[name] = value
            }
        }

        // Core Termux / AndroidShellEnvironment guest variables
        env["HOME"] = SanctumTermuxConstants.GUEST_HOME_DIR_PATH
        env["PREFIX"] = SanctumTermuxConstants.GUEST_PREFIX_DIR_PATH
        env["TMPDIR"] = SanctumTermuxConstants.GUEST_TMP_DIR_PATH
        env["PATH"] = SanctumTermuxConstants.GUEST_BIN_DIR_PATH
        env["PWD"] = SanctumTermuxConstants.GUEST_HOME_DIR_PATH
        env["TERM"] = "xterm-256color"
        env["COLORTERM"] = "truecolor"
        env["LANG"] = "en_US.UTF-8"
        env["TERMUX_HUSHLOGIN"] = "1"

        // Sanctum / TermuxAppShellEnvironment metadata (apt-android-7 omits guest LD_LIBRARY_PATH)
        val appInfo = context.applicationInfo
        val isDebuggable = (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val uid = Process.myUid()
        env["TERMUX_VERSION"] = BuildConfig.VERSION_NAME
        env["TERMUX_APP__VERSION_NAME"] = BuildConfig.VERSION_NAME
        env["TERMUX_APP__VERSION_CODE"] = BuildConfig.VERSION_CODE.toString()
        env["TERMUX_APP__PACKAGE_NAME"] = context.packageName
        env["TERMUX_APP__PID"] = Process.myPid().toString()
        env["TERMUX_APP__UID"] = uid.toString()
        env["TERMUX__UID"] = uid.toString()
        env["TERMUX_APP__USER_ID"] = (uid / 100000).toString()
        env["TERMUX_APP__TARGET_SDK"] = appInfo.targetSdkVersion.toString()
        env["TERMUX_APP__FILES_DIR"] = context.filesDir.absolutePath
        env["TERMUX_APP__IS_DEBUGGABLE_BUILD"] = isDebuggable.toString()
        env["TERMUX_APP__APK_PATH"] = appInfo.sourceDir
        env["TERMUX_APP__PACKAGE_MANAGER"] = TermuxBootstrap.CURRENT_PACKAGE_MANAGER.managerName
        env["TERMUX_APP__PACKAGE_VARIANT"] = TermuxBootstrap.CURRENT_PACKAGE_VARIANT.variantName
        env["RISH_APPLICATION_ID"] = context.packageName
        env["RISH_PRESERVE_ENV"] = "1"
        env["SANCTUM_RISH_PATH"] = SanctumTermuxConstants.GUEST_RISH_PATH
        env["SANCTUM_RISH_DEX_PATH"] = SanctumTermuxConstants.GUEST_RISH_DEX_PATH
        env["VERITAS_CONFIG_DIR"] = SanctumTermuxConstants.GUEST_VERITAS_CONFIG_DIR_PATH
        env["VERITAS_PROPERTIES_FILE"] = SanctumTermuxConstants.GUEST_VERITAS_PROPERTIES_PATH

        return env
    }

    fun writeEnvironmentToFile(context: Context) {
        val envMap = buildGuestEnvironmentMap(context)
        val sb = StringBuilder()
        for (key in envMap.keys.sorted()) {
            val value = envMap[key] ?: continue
            if (!isValidEnvPair(key, value)) continue
            val escaped = value.replace(Regex("([\"`\\\\$])"), "\\\\$1")
            sb.append("export ").append(key).append("=\"").append(escaped).append("\"\n")
        }

        val envDir = SanctumTermuxConstants.hostEnvDir(context)
        if (!envDir.exists() && !envDir.mkdirs()) {
            Log.e("SanctumShellEnvironment", "failed to create ${envDir.absolutePath}")
            return
        }
        val tempFile = SanctumTermuxConstants.hostEnvTempFile(context)
        val finalFile = SanctumTermuxConstants.hostEnvFile(context)
        tempFile.writeText(sb.toString(), Charsets.UTF_8)
        if (!tempFile.renameTo(finalFile)) {
            Log.e("SanctumShellEnvironment", "failed to rename termux.env.tmp")
        }
    }

    fun buildProotSessionEnvArray(context: Context): Array<String> {
        val prootLibDir = ensureProotRuntimeLibs(context)
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        val loaderFile = SanctumTermuxConstants.nativeLibFile(context, SanctumTermuxConstants.LIB_PROOT_LOADER)

        val hostTmpDir = SanctumTermuxConstants.hostTmpDir(context)
        if (!hostTmpDir.exists()) hostTmpDir.mkdirs()

        val env = buildGuestEnvironmentMap(context)
        // v1.56 W^X + proot runtime loader variables
        env["PROOT_LOADER"] = loaderFile.absolutePath
        env["PROOT_TMP_DIR"] = hostTmpDir.absolutePath
        env["LD_PRELOAD"] = SanctumTermuxConstants.hostLdPreloadLib(context).absolutePath
        // Host-side library path for proot: proot-lib (libtalloc.so.2) -> nativeLibDir (libandroid-shmem.so) -> host prefix lib
        val hostLibDir = SanctumTermuxConstants.hostLibDir(context).absolutePath
        env["LD_LIBRARY_PATH"] = "${prootLibDir.absolutePath}:$nativeLibDir:$hostLibDir"

        return env.entries
            .filter { (k, v) -> isValidEnvPair(k, v) }
            .sortedBy { it.key }
            .map { (k, v) -> "$k=$v" }
            .toTypedArray()
    }

    fun buildProotArgv(context: Context, guestCmdAndArgs: List<String>): Array<String> {
        val prootPath = SanctumTermuxConstants.nativeLibFile(context, SanctumTermuxConstants.LIB_PROOT).absolutePath
        val hostUsr = SanctumTermuxConstants.hostPrefixDir(context).absolutePath
        val hostHomeDir = SanctumTermuxConstants.hostHomeDir(context).apply { mkdirs() }
        val hostHome = hostHomeDir.absolutePath
        val hostCache = SanctumTermuxConstants.hostCacheDir(context).apply { mkdirs() }.absolutePath
        val hostStorageRoot = File(hostHomeDir, "storage").apply { mkdirs() }

        val args = ArrayList<String>(16 + STORAGE_BINDS.size * 2 + guestCmdAndArgs.size)
        args.add(prootPath)
        args.add("-b")
        args.add("$hostUsr:${SanctumTermuxConstants.GUEST_PREFIX_DIR_PATH}")
        args.add("-b")
        args.add("$hostHome:${SanctumTermuxConstants.GUEST_HOME_DIR_PATH}")
        args.add("-b")
        args.add("$hostCache:${SanctumTermuxConstants.GUEST_CACHE_DIR_PATH}")
        args.add("-b")
        args.add("/dev")
        args.add("-b")
        args.add("/proc")
        args.add("-b")
        args.add("/sys")
        for ((hostStoragePath, guestSubdir) in STORAGE_BINDS) {
            File(hostStorageRoot, guestSubdir).mkdirs()
            args.add("-b")
            args.add("$hostStoragePath:${SanctumTermuxConstants.GUEST_HOME_DIR_PATH}/storage/$guestSubdir")
        }
        args.add("-w")
        args.add(SanctumTermuxConstants.GUEST_HOME_DIR_PATH)
        args.addAll(guestCmdAndArgs)
        return args.toTypedArray()
    }

    private fun isValidEnvPair(name: String, value: String): Boolean {
        return VALID_ENV_NAME.matches(name) && !name.contains('\u0000') && !value.contains('\u0000')
    }
}
