package com.sanctum.tower.terminal.shizuku

import android.os.ParcelFileDescriptor
import com.termux.terminal.TerminalTransport
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

class ShizukuTerminalTransport(
    private val client: ShizukuPtyClient,
    private val stdinPipe: ParcelFileDescriptor,
    private val stdoutPipe: ParcelFileDescriptor,
    private val onCloseCallback: () -> Unit
) : TerminalTransport {

    private val inputStream = ParcelFileDescriptor.AutoCloseInputStream(stdoutPipe)
    private val outputStream = ParcelFileDescriptor.AutoCloseOutputStream(stdinPipe)
    private val closed = AtomicBoolean(false)

    override fun getInputStream(): InputStream = inputStream

    override fun getOutputStream(): OutputStream = outputStream

    override fun resize(columns: Int, rows: Int, cellWidthPixels: Int, cellHeightPixels: Int) {
        if (closed.get()) return
        runCatching {
            client.resize(columns, rows, cellWidthPixels, cellHeightPixels)
        }
    }

    override fun waitForExit(): Int {
        val code = runCatching { client.waitForExit() }.getOrDefault(0)
        close()
        return code
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { client.closePty() }
        runCatching { inputStream.close() }
        runCatching { outputStream.close() }
        runCatching { client.destroy() }
        runCatching { onCloseCallback() }
    }
}
