package com.sanctum.tower.terminal.shizuku

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import androidx.annotation.Keep
import com.termux.terminal.JNI
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

@Keep
class ShizukuPtyService : Service() {

    companion object {
        private const val TAG = "ShizukuPtyService"
        const val DESCRIPTOR = "com.sanctum.tower.terminal.shizuku.IShizukuPtyService"

        const val TRANSACTION_START_PTY = IBinder.FIRST_CALL_TRANSACTION + 1
        const val TRANSACTION_RESIZE = IBinder.FIRST_CALL_TRANSACTION + 2
        const val TRANSACTION_WAIT_FOR_EXIT = IBinder.FIRST_CALL_TRANSACTION + 3
        const val TRANSACTION_CLOSE_PTY = IBinder.FIRST_CALL_TRANSACTION + 4
        const val TRANSACTION_DESTROY = IBinder.FIRST_CALL_TRANSACTION + 5

        // Shizuku default destroy transaction code
        private const val SHIZUKU_DESTROY_TRANSACTION = 16777115
    }

    private var masterFd: Int = -1
    private var shellPid: Int = -1
    private var fallbackProcess: java.lang.Process? = null
    private val closed = AtomicBoolean(false)
    private var pumpThreadIn: Thread? = null
    private var pumpThreadOut: Thread? = null

    private inner class PtyBinder : Binder() {
        init {
            attachInterface(null, DESCRIPTOR)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                TRANSACTION_START_PTY -> {
                    data.enforceInterface(DESCRIPTOR)
                    val nativeLibDir = data.readString().orEmpty()
                    val rows = data.readInt()
                    val cols = data.readInt()
                    val wp = data.readInt()
                    val hp = data.readInt()
                    val stdinPipe = ParcelFileDescriptor.CREATOR.createFromParcel(data)
                    val stdoutPipe = ParcelFileDescriptor.CREATOR.createFromParcel(data)

                    val pid = startPty(nativeLibDir, rows, cols, wp, hp, stdinPipe, stdoutPipe)
                    reply?.writeNoException()
                    reply?.writeInt(pid)
                    return true
                }

                TRANSACTION_RESIZE -> {
                    data.enforceInterface(DESCRIPTOR)
                    val cols = data.readInt()
                    val rows = data.readInt()
                    val wp = data.readInt()
                    val hp = data.readInt()
                    resize(cols, rows, wp, hp)
                    reply?.writeNoException()
                    return true
                }

                TRANSACTION_WAIT_FOR_EXIT -> {
                    data.enforceInterface(DESCRIPTOR)
                    val exitCode = waitForExit()
                    reply?.writeNoException()
                    reply?.writeInt(exitCode)
                    return true
                }

                TRANSACTION_CLOSE_PTY -> {
                    data.enforceInterface(DESCRIPTOR)
                    closePty()
                    reply?.writeNoException()
                    return true
                }

                TRANSACTION_DESTROY, SHIZUKU_DESTROY_TRANSACTION -> {
                    closePty()
                    destroy()
                    return true
                }

                else -> return super.onTransact(code, data, reply, flags)
            }
        }
    }

    private val binder: IBinder = PtyBinder()

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        closePty()
        super.onDestroy()
    }

    private fun startPty(
        nativeLibDir: String,
        rows: Int,
        cols: Int,
        wp: Int,
        hp: Int,
        stdinPipe: ParcelFileDescriptor,
        stdoutPipe: ParcelFileDescriptor
    ): Int {
        var jniLoaded = false
        if (nativeLibDir.isNotEmpty()) {
            val libFile = File(nativeLibDir, "libtermux.so")
            if (libFile.exists()) {
                runCatching {
                    System.load(libFile.absolutePath)
                    jniLoaded = true
                }
            }
        }
        if (!jniLoaded) {
            runCatching {
                System.loadLibrary("termux")
                jniLoaded = true
            }
        }

        val procId = IntArray(1)
        val env = arrayOf(
            "TERM=xterm-256color",
            "HOME=/data/local/tmp",
            "PATH=/system/bin:/system/xbin:/data/local/tmp",
            "TMPDIR=/data/local/tmp",
            "RISH_APPLICATION_ID=com.sanctum.tower",
            "RISH_PRESERVE_ENV=1",
            "SANCTUM_RISH_PATH=/data/data/com.termux/files/usr/bin/rish"
        )

        var ptm = -1
        if (jniLoaded) {
            ptm = runCatching {
                JNI.createSubprocess(
                    "/system/bin/sh",
                    "/data/local/tmp",
                    arrayOf("-l"),
                    env,
                    procId,
                    rows.coerceAtLeast(1),
                    cols.coerceAtLeast(1),
                    wp.coerceAtLeast(0),
                    hp.coerceAtLeast(0)
                )
            }.getOrDefault(-1)
        }

        if (ptm >= 0) {
            masterFd = ptm
            shellPid = procId[0]
            val masterPfd = ParcelFileDescriptor.adoptFd(ptm)
            val ptyIn = FileInputStream(masterPfd.fileDescriptor)
            val ptyOut = FileOutputStream(masterPfd.fileDescriptor)

            val appIn = ParcelFileDescriptor.AutoCloseInputStream(stdinPipe)
            val appOut = ParcelFileDescriptor.AutoCloseOutputStream(stdoutPipe)
            runCatching {
                val priv = if (Process.myUid() == 0) "root" else "adb"
                val banner = "[Veritas] Shizuku shell active ($priv, uid=${Process.myUid()}) | rish: /data/data/com.termux/files/usr/bin/rish\r\n"
                appOut.write(banner.toByteArray(Charsets.UTF_8))
                appOut.flush()
            }

            pumpThreadIn = Thread({
                val buffer = ByteArray(4096)
                try {
                    while (!closed.get()) {
                        val read = appIn.read(buffer)
                        if (read == -1) break
                        ptyOut.write(buffer, 0, read)
                        ptyOut.flush()
                    }
                } catch (_: IOException) {
                } catch (_: Exception) {
                }
            }, "ShizukuPtyIn").apply { isDaemon = true; start() }

            pumpThreadOut = Thread({
                val buffer = ByteArray(4096)
                try {
                    while (!closed.get()) {
                        val read = ptyIn.read(buffer)
                        if (read == -1) break
                        appOut.write(buffer, 0, read)
                        appOut.flush()
                    }
                } catch (_: IOException) {
                } catch (_: Exception) {
                }
            }, "ShizukuPtyOut").apply { isDaemon = true; start() }

            return shellPid
        } else {
            // Clean-room fallback if native lib is unavailable
            val pb = ProcessBuilder("/system/bin/sh", "-l")
                .directory(File("/data/local/tmp"))
            for (entry in env) {
                val idx = entry.indexOf('=')
                if (idx > 0) pb.environment()[entry.substring(0, idx)] = entry.substring(idx + 1)
            }
            val proc = pb.start()
            fallbackProcess = proc

            val appIn = ParcelFileDescriptor.AutoCloseInputStream(stdinPipe)
            val appOut = ParcelFileDescriptor.AutoCloseOutputStream(stdoutPipe)
            runCatching {
                val priv = if (Process.myUid() == 0) "root" else "adb"
                val banner = "[Veritas] Shizuku shell active ($priv, uid=${Process.myUid()}) | rish: /data/data/com.termux/files/usr/bin/rish\r\n"
                appOut.write(banner.toByteArray(Charsets.UTF_8))
                appOut.flush()
            }
            val procIn = proc.inputStream
            val procOut = proc.outputStream

            pumpThreadIn = Thread({
                val buffer = ByteArray(4096)
                try {
                    while (!closed.get()) {
                        val read = appIn.read(buffer)
                        if (read == -1) break
                        procOut.write(buffer, 0, read)
                        procOut.flush()
                    }
                } catch (_: IOException) {
                } catch (_: Exception) {
                }
            }, "ShizukuPbIn").apply { isDaemon = true; start() }

            pumpThreadOut = Thread({
                val buffer = ByteArray(4096)
                try {
                    while (!closed.get()) {
                        val read = procIn.read(buffer)
                        if (read == -1) break
                        appOut.write(buffer, 0, read)
                        appOut.flush()
                    }
                } catch (_: IOException) {
                } catch (_: Exception) {
                }
            }, "ShizukuPbOut").apply { isDaemon = true; start() }

            return 2000
        }
    }

    private fun resize(cols: Int, rows: Int, wp: Int, hp: Int) {
        if (masterFd >= 0 && !closed.get()) {
            runCatching {
                JNI.setPtyWindowSize(
                    masterFd,
                    rows.coerceAtLeast(1),
                    cols.coerceAtLeast(1),
                    wp.coerceAtLeast(0),
                    hp.coerceAtLeast(0)
                )
            }
        }
    }

    private fun waitForExit(): Int {
        if (shellPid > 0) {
            val code = runCatching { JNI.waitFor(shellPid) }.getOrDefault(0)
            closePty()
            return code
        }
        val proc = fallbackProcess
        if (proc != null) {
            val code = runCatching { proc.waitFor() }.getOrDefault(0)
            closePty()
            return code
        }
        return 0
    }

    private fun closePty() {
        if (!closed.compareAndSet(false, true)) return
        val fd = masterFd
        masterFd = -1
        if (fd >= 0) {
            runCatching { JNI.close(fd) }
        }
        val proc = fallbackProcess
        fallbackProcess = null
        if (proc != null) {
            runCatching { proc.destroy() }
        }
    }

    private fun destroy() {
        closePty()
        Thread {
            try {
                Thread.sleep(150)
            } catch (_: InterruptedException) {
            }
            exitProcess(0)
        }.start()
    }
}
