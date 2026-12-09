package com.sanctum.tower.terminal.daemon

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.R
import com.sanctum.tower.utils.HDaemon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface DaemonLaunchResult {
    data class Success(
        val transport: DaemonTerminalTransport,
        val pid: Int
    ) : DaemonLaunchResult

    sealed interface Error : DaemonLaunchResult {
        val message: String

        data class NotInstalled(override val message: String) : Error
        data class ServerNotRunning(override val message: String) : Error
        data class PermissionDenied(override val message: String) : Error
        data class BindTimeout(override val message: String) : Error
        data class Generic(override val message: String) : Error
    }
}

object DaemonSessionManager {

    private const val BIND_TIMEOUT_MS = 15_000L

    fun isDaemonRunning(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean = HDaemon.isReady

    suspend fun launchElevatedShell(
        context: Context,
        columns: Int = 80,
        rows: Int = 24,
        cellWidthPixels: Int = 0,
        cellHeightPixels: Int = 0,
        onServerDied: (reason: String) -> Unit
    ): DaemonLaunchResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext

        when (HDaemon.getStatus(appContext)) {
            HDaemon.DaemonStatus.NOT_INSTALLED -> {
                return@withContext DaemonLaunchResult.Error.NotInstalled(
                    appContext.getString(R.string.shizuku_not_installed)
                )
            }
            HDaemon.DaemonStatus.SERVER_NOT_RUNNING -> {
                return@withContext DaemonLaunchResult.Error.ServerNotRunning(
                    appContext.getString(R.string.shizuku_error_server_not_running)
                )
            }
            HDaemon.DaemonStatus.PERMISSION_DENIED -> {
                return@withContext DaemonLaunchResult.Error.PermissionDenied(
                    appContext.getString(R.string.uninstall_reason_shizuku_permission_denied)
                )
            }
            HDaemon.DaemonStatus.READY -> Unit
        }

        val componentName = ComponentName(appContext.packageName, DaemonPtyService::class.java.name)
        val args = Shizuku.UserServiceArgs(componentName)
            .daemon(false)
            .processNameSuffix("daemon_pty")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

        var connection: ServiceConnection? = null
        val deathNotified = AtomicBoolean(false)
        val intentionallyClosed = AtomicBoolean(false)
        val notifyDeath = {
            if (!intentionallyClosed.get() && deathNotified.compareAndSet(false, true)) {
                HDaemon.refreshReadiness()
                onServerDied(HDaemon.getEndReasonMessage(appContext))
            }
        }
        try {
            val binder = withTimeout(BIND_TIMEOUT_MS) {
                suspendCancellableCoroutine<IBinder> { continuation ->
                    val conn = object : ServiceConnection {
                        private val connected = AtomicBoolean(false)

                        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                            if (service != null && connected.compareAndSet(false, true)) {
                                if (continuation.isActive) {
                                    continuation.resume(service)
                                }
                            }
                        }

                        override fun onServiceDisconnected(name: ComponentName?) {
                            notifyDeath()
                        }
                    }
                    connection = conn

                    try {
                        Shizuku.bindUserService(args, conn)
                    } catch (t: Throwable) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(t)
                        }
                    }

                    continuation.invokeOnCancellation {
                        intentionallyClosed.set(true)
                        runCatching { Shizuku.unbindUserService(args, conn, true) }
                    }
                }
            }

            val deathRecipient = IBinder.DeathRecipient {
                notifyDeath()
            }
            binder.linkToDeath(deathRecipient, 0)

            val client = DaemonPtyClient(binder)

            val inPipe = ParcelFileDescriptor.createPipe()
            val outPipe = ParcelFileDescriptor.createPipe()

            val pid = try {
                client.startPty(
                    nativeLibDir = appContext.applicationInfo.nativeLibraryDir.orEmpty(),
                    rows = rows,
                    cols = columns,
                    wp = cellWidthPixels,
                    hp = cellHeightPixels,
                    stdinPipe = inPipe[0],
                    stdoutPipe = outPipe[1]
                )
            } catch (t: Throwable) {
                runCatching { inPipe[0].close() }
                runCatching { inPipe[1].close() }
                runCatching { outPipe[0].close() }
                runCatching { outPipe[1].close() }
                runCatching { binder.unlinkToDeath(deathRecipient, 0) }
                throw t
            }

            inPipe[0].close()
            outPipe[1].close()

            val transport = DaemonTerminalTransport(
                client = client,
                stdinPipe = inPipe[1],
                stdoutPipe = outPipe[0],
                onCloseCallback = {
                    intentionallyClosed.set(true)
                    runCatching { binder.unlinkToDeath(deathRecipient, 0) }
                    connection?.let { conn ->
                        runCatching { Shizuku.unbindUserService(args, conn, true) }
                    }
                }
            )

            DaemonLaunchResult.Success(transport, pid)
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            intentionallyClosed.set(true)
            connection?.let { conn ->
                runCatching { Shizuku.unbindUserService(args, conn, true) }
            }
            DaemonLaunchResult.Error.BindTimeout(
                appContext.getString(R.string.shizuku_error_bind_timeout)
            )
        } catch (t: Throwable) {
            intentionallyClosed.set(true)
            connection?.let { conn ->
                runCatching { Shizuku.unbindUserService(args, conn, true) }
            }
            val unavailable = HDaemon.getUnavailableReason(appContext)
            if (unavailable != null) {
                when (HDaemon.getStatus(appContext)) {
                    HDaemon.DaemonStatus.NOT_INSTALLED ->
                        DaemonLaunchResult.Error.NotInstalled(unavailable)
                    HDaemon.DaemonStatus.SERVER_NOT_RUNNING ->
                        DaemonLaunchResult.Error.ServerNotRunning(
                            appContext.getString(R.string.shizuku_error_server_not_running)
                        )
                    HDaemon.DaemonStatus.PERMISSION_DENIED ->
                        DaemonLaunchResult.Error.PermissionDenied(unavailable)
                    HDaemon.DaemonStatus.READY ->
                        DaemonLaunchResult.Error.Generic(
                            appContext.getString(R.string.shizuku_error_generic, t.message ?: t.javaClass.simpleName)
                        )
                }
            } else {
                DaemonLaunchResult.Error.Generic(
                    appContext.getString(R.string.shizuku_error_generic, t.message ?: t.javaClass.simpleName)
                )
            }
        }
    }
}
