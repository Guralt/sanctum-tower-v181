package com.sanctum.tower.terminal

import android.content.Context
import java.io.File

object SanctumTermuxConstants {
    const val BOOTSTRAP_VERSION = "2026.02.12-r1+apt.android-7"

    const val BOOTSTRAP_URL_AARCH64 =
        "https://github.com/termux/termux-packages/releases/download/bootstrap-2026.02.12-r1%2Bapt.android-7/bootstrap-aarch64.zip"
    const val BOOTSTRAP_SHA256_AARCH64 =
        "ea2aeba8819e517db711f8c32369e89e7c52cee73e07930ff91185e1ab93f4f3"

    const val BOOTSTRAP_URL_ARM =
        "https://github.com/termux/termux-packages/releases/download/bootstrap-2026.02.12-r1%2Bapt.android-7/bootstrap-arm.zip"
    const val BOOTSTRAP_SHA256_ARM =
        "a38f4d3b2f735f83be2bf54eff463e86dc32a3e2f9f861c1557c4378d249c018"

    const val MIN_FREE_BYTES = 150L * 1024L * 1024L

    const val PREF_BOOTSTRAP_INSTALLED = "termux_bootstrap_installed"
    const val PREF_BOOTSTRAP_VERSION = "termux_bootstrap_version"
    const val PREF_BOOTSTRAP_ARCH = "termux_bootstrap_arch"
    const val PREF_APT_CACHE_DIRS_READY = "termux_apt_cache_dirs_ready"
    const val PREF_TERMINAL_HALO_BACKGROUND = "termux_halo_background"
    const val PREF_TERMINAL_DISABLE_KEYBOARD_LIFT = "termux_disable_keyboard_lift"
    const val PREF_TERMINAL_SHOW_KEYBOARD_AT_START = "termux_show_keyboard_at_start"
    const val PREF_TERMINAL_DISABLE_CMATRIX = "termux_disable_cmatrix"
    const val SPLASH_OSC_START = "__VERITAS_SPLASH_START__"
    const val SPLASH_OSC_END = "__VERITAS_SPLASH_END__"
    const val SPLASH_OSC_SKIPPED = "__VERITAS_SPLASH_SKIPPED__"
    const val PREF_TERMINAL_FONT_SIZE_SP = "termux_terminal_font_size_sp"
    const val DEFAULT_TERMINAL_FONT_SIZE_SP = 15f
    const val MIN_TERMINAL_FONT_SIZE_SP = 9f
    const val MAX_TERMINAL_FONT_SIZE_SP = 28f

    // Veritas config directory & properties (host & guest $HOME/.Veritas/veritas.properties)
    const val VERITAS_CONFIG_DIR_NAME = ".Veritas"
    const val LEGACY_TERMUX_CONFIG_DIR_NAME = ".termux"
    const val VERITAS_PROPERTIES_FILE_NAME = "veritas.properties"
    const val LEGACY_TERMUX_PROPERTIES_FILE_NAME = "termux.properties"
    const val PREF_VERITAS_STORAGE_MIGRATED = "veritas_storage_migrated_v1"

    // Fixed GUEST paths (inside proot) — binaries are compiled for com.termux
    const val GUEST_PACKAGE_NAME = "com.termux"
    const val GUEST_FILES_DIR_PATH = "/data/data/$GUEST_PACKAGE_NAME/files"
    const val GUEST_PREFIX_DIR_PATH = "$GUEST_FILES_DIR_PATH/usr"
    const val GUEST_HOME_DIR_PATH = "$GUEST_FILES_DIR_PATH/home"
    const val GUEST_VERITAS_CONFIG_DIR_PATH = "$GUEST_HOME_DIR_PATH/$VERITAS_CONFIG_DIR_NAME"
    const val GUEST_VERITAS_PROPERTIES_PATH = "$GUEST_VERITAS_CONFIG_DIR_PATH/$VERITAS_PROPERTIES_FILE_NAME"
    const val GUEST_BIN_DIR_PATH = "$GUEST_PREFIX_DIR_PATH/bin"
    const val GUEST_RISH_PATH = "$GUEST_BIN_DIR_PATH/rish"
    const val GUEST_RISH_DEX_PATH = "$GUEST_BIN_DIR_PATH/rish_shizuku.dex"
    const val GUEST_LIB_DIR_PATH = "$GUEST_PREFIX_DIR_PATH/lib"
    const val GUEST_ETC_DIR_PATH = "$GUEST_PREFIX_DIR_PATH/etc"
    const val GUEST_TMP_DIR_PATH = "$GUEST_PREFIX_DIR_PATH/tmp"
    const val GUEST_ENV_FILE_PATH = "$GUEST_ETC_DIR_PATH/termux/termux.env"
    const val GUEST_LD_PRELOAD_LIB = "$GUEST_LIB_DIR_PATH/libtermux-exec.so"
    const val HOST_LD_PRELOAD_LIB = "lib/libtermux-exec.so"
    const val LIB_TERMUX_EXEC_PRELOAD = "libtermux-exec-ld-preload.so"
    const val GUEST_SECOND_STAGE_SCRIPT =
        "$GUEST_ETC_DIR_PATH/termux/termux-bootstrap/second-stage/termux-bootstrap-second-stage.sh"
    const val GUEST_CACHE_DIR_PATH = "/data/data/$GUEST_PACKAGE_NAME/cache"
    const val GUEST_APT_CACHE_PARTIAL_DIR = "/data/data/$GUEST_PACKAGE_NAME/cache/apt/archives/partial"

    // Native binary filenames in nativeLibraryDir
    const val LIB_PROOT = "libproot.so"
    const val LIB_PROOT_LOADER = "libproot-loader.so"
    const val LIB_TALLOC = "libtalloc.so"
    const val LIB_TALLOC_SONAME = "libtalloc.so.2"
    const val LIB_ANDROID_SHMEM = "libandroid-shmem.so"

    // Host paths derived dynamically from context.filesDir (never hardcoded)
    fun hostPrefixDir(context: Context): File = File(context.filesDir, "usr")
    fun hostStagingPrefixDir(context: Context): File = File(context.filesDir, "usr-staging")
    fun hostHomeDir(context: Context): File = File(context.filesDir, "home")
    fun hostVeritasConfigDir(context: Context): File = File(hostHomeDir(context), VERITAS_CONFIG_DIR_NAME)
    fun hostVeritasPropertiesFile(context: Context): File = File(hostVeritasConfigDir(context), VERITAS_PROPERTIES_FILE_NAME)
    fun hostLegacyTermuxConfigDir(context: Context): File = File(hostHomeDir(context), LEGACY_TERMUX_CONFIG_DIR_NAME)
    fun hostCacheDir(context: Context): File = File(context.filesDir, "termux-cache")
    fun hostHushloginFile(context: Context): File = File(hostHomeDir(context), ".hushlogin")
    fun hostTmpDir(context: Context): File = File(hostPrefixDir(context), "tmp")
    fun hostBinDir(context: Context): File = File(hostPrefixDir(context), "bin")
    fun hostRishFile(context: Context): File = File(hostBinDir(context), "rish")
    fun hostRishDexFile(context: Context): File = File(hostBinDir(context), "rish_shizuku.dex")
    fun hostRishBridgeFile(context: Context): File = File(hostTmpDir(context), ".sanctum-rish-bridge")
    fun hostLibDir(context: Context): File = File(hostPrefixDir(context), "lib")
    fun hostLdPreloadLib(context: Context): File = File(hostPrefixDir(context), HOST_LD_PRELOAD_LIB)
    fun hostLdPreloadTargetLib(context: Context): File = File(hostLibDir(context), LIB_TERMUX_EXEC_PRELOAD)
    fun hostEtcDir(context: Context): File = File(hostPrefixDir(context), "etc")
    fun hostProfileDDir(context: Context): File = File(hostEtcDir(context), "profile.d")
    fun hostEnvDir(context: Context): File = File(hostEtcDir(context), "termux")
    fun hostEnvFile(context: Context): File = File(hostEnvDir(context), "termux.env")
    fun hostEnvTempFile(context: Context): File = File(hostEnvDir(context), "termux.env.tmp")
    fun hostProotLibDir(context: Context): File = File(context.filesDir, "proot-lib")
    fun hostSecondStageDir(context: Context): File =
        File(hostEnvDir(context), "termux-bootstrap/second-stage")
    fun hostSecondStageScript(context: Context): File =
        File(hostSecondStageDir(context), "termux-bootstrap-second-stage.sh")
    fun hostSecondStageLock(context: Context): File =
        File(hostSecondStageDir(context), "termux-bootstrap-second-stage.sh.lock")
    fun hostSetupLogFile(context: Context): File = File(context.filesDir, "termux-setup.log")
    fun bootstrapZipFile(context: Context, arch: String): File =
        File(context.filesDir, "bootstrap-$arch.zip")
    fun nativeLibFile(context: Context, libName: String): File =
        File(context.applicationInfo.nativeLibraryDir, libName)
}
