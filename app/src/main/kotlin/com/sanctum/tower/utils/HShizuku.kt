package com.sanctum.tower.utils

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputEvent
import android.view.KeyEvent
import androidx.annotation.RequiresApi
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.HailApp
import com.sanctum.tower.R
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.shizuku.server.IShizukuService
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

object HShizuku {
    const val SHIZUKU_MANAGER_PACKAGE = BuildConfig.APPLICATION_ID
    const val LEGACY_SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    enum class ShizukuStatus {
        NOT_INSTALLED,
        SERVER_NOT_RUNNING,
        PERMISSION_DENIED,
        READY
    }

    private val listenersRegistered = AtomicBoolean(false)

    @Volatile
    private var binderAlive: Boolean = false

    private val _readinessVersion = MutableStateFlow(0L)
    val readinessVersion: StateFlow<Long> = _readinessVersion.asStateFlow()

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        binderAlive = true
        refreshReadiness()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        binderAlive = false
        _readinessVersion.value = _readinessVersion.value + 1L
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { _, _ ->
        refreshReadiness()
    }

    fun registerBinderListeners() {
        if (!listenersRegistered.compareAndSet(false, true)) return
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        }.onFailure {
            HLog.e(it)
        }
        refreshReadiness()
    }

    fun refreshReadiness() {
        binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        _readinessVersion.value = _readinessVersion.value + 1L
    }

    val isReady get() = runCatching {
        val alive = Shizuku.pingBinder()
        binderAlive = alive
        alive && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun isPackageInstalled(context: Context = HailApp.app): Boolean {
        val pm = context.applicationContext.packageManager
        return runCatching {
            if (HTarget.T) {
                pm.getPackageInfo(SHIZUKU_MANAGER_PACKAGE, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(SHIZUKU_MANAGER_PACKAGE, 0)
            }
        }.isSuccess
    }

    fun isExternalShizukuInstalled(context: Context = HailApp.app): Boolean {
        val pm = context.applicationContext.packageManager
        return runCatching {
            if (HTarget.T) {
                pm.getPackageInfo(LEGACY_SHIZUKU_PACKAGE, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(LEGACY_SHIZUKU_PACKAGE, 0)
            }
        }.isSuccess
    }

    fun getStatus(context: Context = HailApp.app): ShizukuStatus {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        binderAlive = alive
        if (!alive) {
            // Sanctum Tower embeds its own Shizuku server, so if binder is dead the server simply isn't running.
            return ShizukuStatus.SERVER_NOT_RUNNING
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        return if (granted) ShizukuStatus.READY else ShizukuStatus.PERMISSION_DENIED
    }

    fun getUnavailableReason(context: Context): String? = when (getStatus(context)) {
        ShizukuStatus.READY -> null
        ShizukuStatus.NOT_INSTALLED -> context.getString(R.string.uninstall_reason_shizuku_not_running)
        ShizukuStatus.SERVER_NOT_RUNNING -> context.getString(R.string.uninstall_reason_shizuku_not_running)
        ShizukuStatus.PERMISSION_DENIED -> context.getString(R.string.uninstall_reason_shizuku_permission_denied)
    }

    fun getEndReasonMessage(context: Context): String = when (getStatus(context)) {
        ShizukuStatus.NOT_INSTALLED -> context.getString(R.string.uninstall_reason_shizuku_not_running)
        ShizukuStatus.PERMISSION_DENIED -> context.getString(R.string.uninstall_reason_shizuku_permission_denied)
        ShizukuStatus.SERVER_NOT_RUNNING -> context.getString(R.string.uninstall_reason_shizuku_not_running)
        ShizukuStatus.READY -> context.getString(R.string.shizuku_server_stopped)
    }

    val isRoot get() = runCatching { Shizuku.pingBinder() && Shizuku.getUid() == 0 }.getOrDefault(false)
    private val callerPackage get() = if (isRoot) BuildConfig.APPLICATION_ID else "com.android.shell"

    private fun asInterface(className: String, original: IBinder): Any = Class.forName("$className\$Stub").run {
        if (HTarget.P) HiddenApiBypass.invoke(this, null, "asInterface", ShizukuBinderWrapper(original))
        else getMethod("asInterface", IBinder::class.java).invoke(null, ShizukuBinderWrapper(original))
    }

    private fun asInterface(className: String, serviceName: String): Any {
        if (!Shizuku.pingBinder()) throw IllegalStateException("Shizuku binder unavailable")
        val binder = SystemServiceHelper.getSystemService(serviceName)
            ?: throw IllegalStateException("System service unavailable: $serviceName")
        return asInterface(className, binder)
    }

    val lockScreen
        get() = runCatching {
            val input = asInterface("android.hardware.input.IInputManager", Context.INPUT_SERVICE)
            val inject = input::class.java.getMethod(
                "injectInputEvent", InputEvent::class.java, Int::class.java
            )
            val now = SystemClock.uptimeMillis()
            inject.invoke(
                input, KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_POWER, 0), 0
            )
            inject.invoke(
                input, KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_POWER, 0), 0
            )
            true
        }.getOrElse {
            HLog.e(it)
            false
        }

    fun forceStopApp(packageName: String): Boolean = runCatching {
        asInterface("android.app.IActivityManager", Context.ACTIVITY_SERVICE).let {
            if (HTarget.P) HiddenApiBypass.invoke(
                it::class.java, it, "forceStopPackage", packageName, HPackages.myUserId
            ) else it::class.java.getMethod(
                "forceStopPackage", String::class.java, Int::class.java
            ).invoke(
                it, packageName, HPackages.myUserId
            )
        }
        true
    }.getOrElse {
        HLog.e(it)
        false
    }

    @Suppress("UNCHECKED_CAST")
    fun getRunningAppProcesses(): List<ActivityManager.RunningAppProcessInfo> = runCatching {
        val am = asInterface("android.app.IActivityManager", Context.ACTIVITY_SERVICE)
        val raw = if (HTarget.P) {
            HiddenApiBypass.invoke(am::class.java, am, "getRunningAppProcesses")
        } else {
            am::class.java.getMethod("getRunningAppProcesses").invoke(am)
        }
        (raw as? List<*>)?.filterIsInstance<ActivityManager.RunningAppProcessInfo>().orEmpty()
    }.getOrElse {
        HLog.e(it)
        emptyList()
    }

    fun getProcessMemoryInfo(pids: IntArray): Array<Debug.MemoryInfo>? {
        if (pids.isEmpty()) return emptyArray()
        return runCatching {
            val am = asInterface("android.app.IActivityManager", Context.ACTIVITY_SERVICE)
            val raw = if (HTarget.P) {
                HiddenApiBypass.invoke(am::class.java, am, "getProcessMemoryInfo", pids)
            } else {
                am::class.java.getMethod("getProcessMemoryInfo", IntArray::class.java).invoke(am, pids)
            }
            @Suppress("UNCHECKED_CAST")
            raw as? Array<Debug.MemoryInfo>
        }.getOrElse {
            HLog.e(it)
            null
        }
    }

    fun executePs(): String? {
        val result = execute(
            "ps -A -o PID,PPID,UID,RSS,S,NAME 2>/dev/null || ps -ef 2>/dev/null || ps 2>/dev/null",
            root = isRoot
        )
        return if (result.first == 0) result.second?.takeIf { it.isNotBlank() } else null
    }

    fun setAppDisabled(packageName: String, disabled: Boolean): Boolean {
        HPackages.getApplicationInfoOrNull(packageName) ?: return false
        if (disabled) forceStopApp(packageName)
        runCatching {
            val pm = asInterface("android.content.pm.IPackageManager", "package")
            val newState = when {
                !disabled -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                isRoot -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                else -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
            }
            pm::class.java.getMethod(
                "setApplicationEnabledSetting",
                String::class.java,
                Int::class.java,
                Int::class.java,
                Int::class.java,
                String::class.java
            ).invoke(pm, packageName, newState, 0, HPackages.myUserId, BuildConfig.APPLICATION_ID)
        }.onFailure {
            HLog.e(it)
        }
        return HPackages.isAppDisabled(packageName) == disabled
    }

    fun setAppHidden(packageName: String, hidden: Boolean): Boolean {
        HPackages.getApplicationInfoOrNull(packageName) ?: return false
        if (hidden) forceStopApp(packageName)
        return runCatching {
            val pm = asInterface("android.content.pm.IPackageManager", "package")
            pm::class.java.getMethod(
                "setApplicationHiddenSettingAsUser", String::class.java, Boolean::class.java, Int::class.java
            ).invoke(pm, packageName, hidden, HPackages.myUserId) as Boolean
        }.getOrElse {
            HLog.e(it)
            false
        }
    }

    fun setAppSuspended(packageName: String, suspended: Boolean): Boolean {
        HPackages.getApplicationInfoOrNull(packageName) ?: return false
        if (HTarget.P) setAppRestricted(packageName, suspended)
        if (suspended) forceStopApp(packageName)
        return runCatching {
            val pm = asInterface("android.content.pm.IPackageManager", "package")
            (when {
                HTarget.U -> runCatching {
                    HiddenApiBypass.invoke(
                        pm::class.java,
                        pm,
                        "setPackagesSuspendedAsUser",
                        arrayOf(packageName),
                        suspended,
                        null,
                        null,
                        if (suspended) suspendDialogInfo else null,
                        0,
                        callerPackage,
                        HPackages.myUserId /*suspendingUserId*/,
                        HPackages.myUserId /*targetUserId*/
                    )
                }.getOrElse {
                    if (it is NoSuchMethodException) setPackagesSuspendedAsUserSinceQ(pm, packageName, suspended)
                    else throw it
                }

                HTarget.Q -> runCatching {
                    setPackagesSuspendedAsUserSinceQ(pm, packageName, suspended)
                }.getOrElse {
                    if (it is NoSuchMethodException) setPackagesSuspendedAsUserSinceP(pm, packageName, suspended)
                    else throw it
                }

                HTarget.P -> setPackagesSuspendedAsUserSinceP(pm, packageName, suspended)

                HTarget.N -> pm::class.java.getMethod(
                    "setPackagesSuspendedAsUser", Array<String>::class.java, Boolean::class.java, Int::class.java
                ).invoke(pm, arrayOf(packageName), suspended, HPackages.myUserId)

                else -> return false
            } as Array<*>).isEmpty()
        }.getOrElse {
            HLog.e(it)
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun setPackagesSuspendedAsUserSinceQ(pm: Any, packageName: String, suspended: Boolean): Any =
        HiddenApiBypass.invoke(
            pm::class.java,
            pm,
            "setPackagesSuspendedAsUser",
            arrayOf(packageName),
            suspended,
            null,
            null,
            if (suspended) suspendDialogInfo else null,
            callerPackage,
            HPackages.myUserId
        )

    @RequiresApi(Build.VERSION_CODES.P)
    private fun setPackagesSuspendedAsUserSinceP(pm: Any, packageName: String, suspended: Boolean): Any =
        HiddenApiBypass.invoke(
            pm::class.java,
            pm,
            "setPackagesSuspendedAsUser",
            arrayOf(packageName),
            suspended,
            null,
            null,
            null /*dialogMessage*/,
            callerPackage,
            HPackages.myUserId
        )

    private val suspendDialogInfo: Any
        @RequiresApi(Build.VERSION_CODES.Q) @SuppressLint("PrivateApi") get() = HiddenApiBypass.newInstance(
            Class.forName("android.content.pm.SuspendDialogInfo\$Builder")
        ).let {
            HiddenApiBypass.invoke(it::class.java, it, "setNeutralButtonAction", 1 /*BUTTON_ACTION_UNSUSPEND*/)
            HiddenApiBypass.invoke(it::class.java, it, "build")
        }

    private val VALID_IDENTIFIER = Regex("^[a-zA-Z0-9._:]+$")
    private val VALID_COMPONENT_CLASS = Regex("^[a-zA-Z0-9._$]+$")
    private val VALID_IFW_PATH = Regex("^/data/system/ifw/[a-zA-Z0-9._-]+\\.xml$")
    private const val IFW_EOF = "__SANCTUM_IFW_EOF__"

    private fun isValidIdentifier(value: String): Boolean =
        value.isNotEmpty() && VALID_IDENTIFIER.matches(value)

    private fun isValidComponentClass(value: String): Boolean =
        value.isNotEmpty() && VALID_COMPONENT_CLASS.matches(value)

    private fun isValidIfwPath(path: String): Boolean =
        VALID_IFW_PATH.matches(path) && !path.contains("..")

    private fun resolveAppOpCode(opName: String): Int? = runCatching {
        val code = if (HTarget.P) {
            HiddenApiBypass.invoke(AppOpsManager::class.java, null, "strOpToOp", opName) as? Int
        } else {
            AppOpsManager::class.java.getMethod("strOpToOp", String::class.java).invoke(null, opName) as? Int
        }
        code?.takeIf { it >= 0 }
    }.getOrNull()

    fun setAppOpMode(
        packageName: String,
        opName: String,
        cliName: String,
        mode: Int,
        modeCli: String,
        explicitOpCode: Int = -1
    ): Boolean {
        if (!isValidIdentifier(packageName) || !isValidIdentifier(cliName) || !isValidIdentifier(modeCli)) {
            return false
        }
        val uid = HPackages.getApplicationInfoOrNull(packageName)?.uid ?: return false
        val opCode = if (explicitOpCode >= 0) explicitOpCode else resolveAppOpCode(opName)
        if (opCode != null) {
            val binderSuccess = runCatching {
                val appops = asInterface("com.android.internal.app.IAppOpsService", Context.APP_OPS_SERVICE)
                if (HTarget.P) {
                    HiddenApiBypass.invoke(
                        appops::class.java,
                        appops,
                        "setMode",
                        opCode,
                        uid,
                        packageName,
                        mode
                    )
                } else {
                    appops::class.java.getMethod(
                        "setMode",
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                        String::class.java,
                        Int::class.javaPrimitiveType
                    ).invoke(appops, opCode, uid, packageName, mode)
                }
                true
            }.getOrElse {
                HLog.e(it)
                false
            }
            if (binderSuccess) return true
        }
        return execute("appops set --user ${HPackages.myUserId} $packageName $cliName $modeCli").first == 0
    }

    fun queryRawAppOps(packageName: String, opCodes: IntArray): Pair<List<*>?, List<*>?>? {
        if (!isValidIdentifier(packageName)) return null
        val uid = HPackages.getApplicationInfoOrNull(packageName)?.uid ?: return null
        return runCatching {
            val appops = asInterface("com.android.internal.app.IAppOpsService", Context.APP_OPS_SERVICE)
            val uidOps = runCatching {
                invokeAppOpsList(appops, "getUidOps", uid, null)
            }.getOrElse {
                runCatching { invokeAppOpsList(appops, "getUidOps", uid, opCodes) }.getOrNull()
            }
            val pkgOps = runCatching {
                invokePackageOps(appops, uid, packageName, null)
            }.getOrElse {
                invokePackageOps(appops, uid, packageName, opCodes)
            }
            uidOps to pkgOps
        }.getOrElse {
            HLog.e(it)
            null
        }
    }

    private fun invokePackageOps(appops: Any, uid: Int, packageName: String, codes: IntArray?): List<*>? {
        val raw = if (codes != null && HTarget.P) {
            HiddenApiBypass.invoke(
                appops::class.java,
                appops,
                "getOpsForPackage",
                uid,
                packageName,
                codes
            )
        } else {
            val method: Method = if (HTarget.P) {
                HiddenApiBypass.getDeclaredMethods(appops::class.java)
                    .filterIsInstance<Method>()
                    .firstOrNull {
                        it.name == "getOpsForPackage" && it.parameterCount == 3
                    } ?: appops::class.java.getMethod(
                    "getOpsForPackage",
                    Int::class.javaPrimitiveType,
                    String::class.java,
                    IntArray::class.java
                )
            } else {
                appops::class.java.getMethod(
                    "getOpsForPackage",
                    Int::class.javaPrimitiveType,
                    String::class.java,
                    IntArray::class.java
                )
            }
            method.isAccessible = true
            method.invoke(appops, uid, packageName, codes)
        }
        return raw as? List<*>
    }

    private fun invokeAppOpsList(appops: Any, methodName: String, uid: Int, codes: IntArray?): List<*>? {
        val raw = if (codes != null && HTarget.P) {
            HiddenApiBypass.invoke(appops::class.java, appops, methodName, uid, codes)
        } else {
            val method: Method = if (HTarget.P) {
                HiddenApiBypass.getDeclaredMethods(appops::class.java)
                    .filterIsInstance<Method>()
                    .firstOrNull {
                        it.name == methodName && it.parameterCount == 2
                    } ?: appops::class.java.getMethod(
                    methodName,
                    Int::class.javaPrimitiveType,
                    IntArray::class.java
                )
            } else {
                appops::class.java.getMethod(
                    methodName,
                    Int::class.javaPrimitiveType,
                    IntArray::class.java
                )
            }
            method.isAccessible = true
            method.invoke(appops, uid, codes)
        }
        return raw as? List<*>
    }

    fun getAppOpsOutput(packageName: String): String? {
        if (!isValidIdentifier(packageName)) return null
        val result = execute("appops get --user ${HPackages.myUserId} $packageName")
        return if (result.first == 0) result.second else null
    }

    fun setRuntimePermission(packageName: String, permissionName: String, granted: Boolean): Boolean {
        if (!isValidIdentifier(packageName) || !isValidIdentifier(permissionName)) return false
        val userId = HPackages.myUserId
        val binderSuccess = runCatching {
            if (HTarget.R) {
                val permMgr = asInterface("android.permission.IPermissionManager", "permissionmgr")
                if (granted) {
                    HiddenApiBypass.invoke(
                        permMgr::class.java,
                        permMgr,
                        "grantRuntimePermission",
                        packageName,
                        permissionName,
                        userId
                    )
                } else {
                    HiddenApiBypass.invoke(
                        permMgr::class.java,
                        permMgr,
                        "revokeRuntimePermission",
                        packageName,
                        permissionName,
                        userId,
                        BuildConfig.APPLICATION_ID
                    )
                }
            } else {
                val pm = asInterface("android.content.pm.IPackageManager", "package")
                val methodName = if (granted) "grantRuntimePermission" else "revokeRuntimePermission"
                if (HTarget.P) {
                    HiddenApiBypass.invoke(
                        pm::class.java,
                        pm,
                        methodName,
                        packageName,
                        permissionName,
                        userId
                    )
                } else {
                    pm::class.java.getMethod(
                        methodName,
                        String::class.java,
                        String::class.java,
                        Int::class.javaPrimitiveType
                    ).invoke(pm, packageName, permissionName, userId)
                }
            }
            true
        }.getOrDefault(false)
        if (binderSuccess) return true
        val verb = if (granted) "grant" else "revoke"
        return execute("pm $verb --user $userId $packageName $permissionName").first == 0
    }

    @RequiresApi(Build.VERSION_CODES.P)
    fun setAppRestricted(packageName: String, restricted: Boolean): Boolean = setAppOpMode(
        packageName = packageName,
        opName = "android:run_any_in_background",
        cliName = "RUN_ANY_IN_BACKGROUND",
        mode = if (restricted) AppOpsManager.MODE_IGNORED else AppOpsManager.MODE_ALLOWED,
        modeCli = if (restricted) "ignore" else "allow"
    )

    fun uninstallApp(packageName: String): Boolean =
        execute("pm ${if (HPackages.canUninstallNormally(packageName)) "uninstall" else "uninstall --user current"} $packageName").first == 0

    fun reinstallApp(packageName: String): Boolean =
        execute("pm install-existing --user current $packageName").first == 0

    @SuppressLint("PrivateApi")
    fun clearAppCache(packageName: String): Boolean {
        if (!isValidIdentifier(packageName)) return false
        val userId = HPackages.myUserId
        val binderSuccess = runCatching {
            val pm = asInterface("android.content.pm.IPackageManager", "package")
            val observerClass = Class.forName("android.content.pm.IPackageDataObserver")
            if (HTarget.N) {
                val method = runCatching {
                    pm::class.java.getMethod(
                        "deleteApplicationCacheFilesAsUser",
                        String::class.java,
                        Int::class.javaPrimitiveType,
                        observerClass
                    )
                }.getOrNull() ?: if (HTarget.P) {
                    HiddenApiBypass.getDeclaredMethods(pm::class.java)
                        .filterIsInstance<Method>()
                        .firstOrNull {
                            it.name == "deleteApplicationCacheFilesAsUser" && it.parameterCount == 3
                        }
                } else {
                    null
                }
                if (method != null) {
                    method.isAccessible = true
                    method.invoke(pm, packageName, userId, null)
                    true
                } else {
                    false
                }
            } else {
                val method = pm::class.java.getMethod(
                    "deleteApplicationCacheFiles",
                    String::class.java,
                    observerClass
                )
                method.invoke(pm, packageName, null)
                true
            }
        }.getOrElse {
            HLog.e(it)
            false
        }
        if (binderSuccess) return true
        if (isRoot) {
            val cmd = "rm -rf '/data/user/$userId/$packageName/cache/'* '/data/user/$userId/$packageName/code_cache/'* '/data/user_de/$userId/$packageName/cache/'* '/data/user_de/$userId/$packageName/code_cache/'* '/storage/emulated/$userId/Android/data/$packageName/cache/'* 2>/dev/null; true"
            return execute(cmd, root = true).first == 0
        }
        return false
    }

    fun setComponentEnabledSetting(packageName: String, className: String, newState: Int): Boolean {
        if (!isValidIdentifier(packageName) || !isValidComponentClass(className)) return false
        val userId = HPackages.myUserId
        val cn = ComponentName(packageName, className)
        val binderSuccess = runCatching {
            val pm = asInterface("android.content.pm.IPackageManager", "package")
            val invoked5 = if (HTarget.U) {
                runCatching {
                    HiddenApiBypass.invoke(
                        pm::class.java,
                        pm,
                        "setComponentEnabledSetting",
                        cn,
                        newState,
                        PackageManager.DONT_KILL_APP,
                        userId,
                        callerPackage
                    )
                    true
                }.getOrDefault(false)
            } else {
                false
            }
            if (!invoked5) {
                if (HTarget.P) {
                    HiddenApiBypass.invoke(
                        pm::class.java,
                        pm,
                        "setComponentEnabledSetting",
                        cn,
                        newState,
                        PackageManager.DONT_KILL_APP,
                        userId
                    )
                } else {
                    pm::class.java.getMethod(
                        "setComponentEnabledSetting",
                        ComponentName::class.java,
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType
                    ).invoke(pm, cn, newState, PackageManager.DONT_KILL_APP, userId)
                }
            }
            true
        }.getOrElse {
            HLog.e(it)
            false
        }
        if (binderSuccess) return true
        val verb = when (newState) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "disable"
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "disable-user"
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "enable"
            else -> "default-state"
        }
        return execute("pm $verb --user $userId '$packageName/$className'").first == 0
    }

    fun readIfwFile(path: String): String? {
        if (!isRoot || !isValidIfwPath(path)) return null
        val result = execute("if [ -f '$path' ]; then cat '$path'; fi", root = true)
        return if (result.first == 0) result.second?.takeIf { it.isNotBlank() } else null
    }

    fun writeIfwFile(path: String, xmlContent: String): Boolean {
        if (!isRoot || !isValidIfwPath(path) || xmlContent.contains(IFW_EOF)) return false
        val tmpPath = "$path.tmp"
        val cmd = buildString {
            append("mkdir -p /data/system/ifw && chmod 0755 /data/system/ifw && ")
            append("cat <<'$IFW_EOF' > '$tmpPath'\n")
            append(xmlContent)
            if (!xmlContent.endsWith('\n')) append('\n')
            append("$IFW_EOF\n")
            append("chmod 0644 '$tmpPath' && ")
            append("chown root:root '$tmpPath' 2>/dev/null; ")
            append("mv -f '$tmpPath' '$path' && ")
            append("(restorecon '$path' 2>/dev/null || chcon u:object_r:system_data_file:s0 '$path' 2>/dev/null || true)")
        }
        return execute(cmd, root = true).first == 0
    }

    fun deleteIfwFile(path: String): Boolean {
        if (!isRoot || !isValidIfwPath(path)) return false
        return execute("rm -f '$path'", root = true).first == 0
    }

    fun listIfwFiles(): List<String> {
        if (!isRoot) return emptyList()
        val result = execute("ls -1 /data/system/ifw 2>/dev/null", root = true)
        if (result.first != 0 || result.second.isNullOrBlank()) return emptyList()
        return result.second!!
            .lineSequence()
            .map { it.trim() }
            .filter { it.endsWith(".xml") }
            .toList()
    }

    fun execute(command: String, root: Boolean = isRoot): Pair<Int, String?> = runCatching {
        if (!Shizuku.pingBinder()) throw IllegalStateException("Shizuku binder unavailable")
        val binder = Shizuku.getBinder() ?: throw IllegalStateException("Shizuku binder is null")
        val proc = IShizukuService.Stub.asInterface(binder)
            .newProcess(arrayOf(if (root) "su" else "sh"), null, null)
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(proc.outputStream).use {
                it.write(command.toByteArray())
            }
            val exitCode = proc.waitFor()
            val stdout = proc.inputStream.text
            val stderr = proc.errorStream.text
            exitCode to stdout.ifBlank { stderr }
        } finally {
            runCatching { proc.destroy() }
        }
    }.getOrElse { 1 to it.stackTraceToString() }

    private val ParcelFileDescriptor.text
        get() = ParcelFileDescriptor.AutoCloseInputStream(this).bufferedReader().use { it.readText() }
}
