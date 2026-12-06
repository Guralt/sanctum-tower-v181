package com.sanctum.tower.terminal.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface ShizukuLaunchResult {
    data class Success(
        val transport: ShizukuTerminalTransport,
        val pid: Int
    ) : ShizukuLaunchResult

    sealed interface Error : ShizukuLaunchResult {
        val message: String

        data class ServerNotRunning(override val message: String) : Error
        data class PermissionDenied(override val message: String) : Error
        data class BindTimeout(override val message: String) : Error
        data class Generic(override val message: String) : Error
    }
}

object ShizukuSessionManager {

    private const val BIND_TIMEOUT_MS = 15_000L

    fun isServerRunning(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean =
        isServerRunning() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    suspend fun launchElevatedShell(
        context: Context,
        columns: Int = 80,
        rows: Int = 24,
        cellWidthPixels: Int = 0,
        cellHeightPixels: Int = 0,
        onServerDied: () -> Unit
    ): ShizukuLaunchResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext

        if (!isServerRunning()) {
            return@withContext ShizukuLaunchResult.Error.ServerNotRunning(
                appContext.getString(R.string.shizuku_error_server_not_running)
            )
        }

        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            return@withContext ShizukuLaunchResult.Error.PermissionDenied(
                appContext.getString(R.string.shizuku_error_permission_required)
            )
        }

        val componentName = ComponentName(appContext.packageName, ShizukuPtyService::class.java.name)
        val args = Shizuku.UserServiceArgs(componentName)
            .daemon(false)
            .processNameSuffix("shizuku_pty")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

        var connection: ServiceConnection? = null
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
                            onServerDied()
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
                        runCatching { Shizuku.unbindUserService(args, conn, true) }
                    }
                }
            }

            val deathRecipient = IBinder.DeathRecipient {
                onServerDied()
            }
            binder.linkToDeath(deathRecipient, 0)

            val client = ShizukuPtyClient(binder)

            // Create anonymous pipes (pipe[0] = read, pipe[1] = write)
            val inPipe = ParcelFileDescriptor.createPipe()
            val outPipe = ParcelFileDescriptor.createPipe()

            val pid = client.startPty(
                nativeLibDir = appContext.applicationInfo.nativeLibraryDir.orEmpty(),
                rows = rows,
                cols = columns,
                wp = cellWidthPixels,
                hp = cellHeightPixels,
                stdinPipe = inPipe[0],
                stdoutPipe = outPipe[1]
            )

            // Close the ends handed over to the service process
            inPipe[0].close()
            outPipe[1].close()

            val transport = ShizukuTerminalTransport(
                client = client,
                stdinPipe = inPipe[1],
                stdoutPipe = outPipe[0],
                onCloseCallback = {
                    runCatching { binder.unlinkToDeath(deathRecipient, 0) }
                    connection?.let { conn ->
                        runCatching { Shizuku.unbindUserService(args, conn, true) }
                    }
                }
            )

            ShizukuLaunchResult.Success(transport, pid)
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            connection?.let { conn ->
                runCatching { Shizuku.unbindUserService(args, conn, true) }
            }
            ShizukuLaunchResult.Error.BindTimeout(
                appContext.getString(R.string.shizuku_error_bind_timeout)
            )
        } catch (t: Throwable) {
            connection?.let { conn ->
                runCatching { Shizuku.unbindUserService(args, conn, true) }
            }
            ShizukuLaunchResult.Error.Generic(
                appContext.getString(R.string.shizuku_error_generic, t.message ?: t.javaClass.simpleName)
            )
        }
    }
}
