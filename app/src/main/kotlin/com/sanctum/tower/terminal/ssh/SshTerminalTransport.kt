package com.sanctum.tower.terminal.ssh

import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.Session
import com.termux.terminal.TerminalTransport
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class SshTerminalTransport(
    private val session: Session,
    private val channel: ChannelShell
) : TerminalTransport {

    private val closed = AtomicBoolean(false)
    private val waitLock = Object()
    private val controlExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SshPtyControl").apply { isDaemon = true }
    }

    @Throws(IOException::class)
    override fun getInputStream(): InputStream = channel.inputStream

    @Throws(IOException::class)
    override fun getOutputStream(): OutputStream = channel.outputStream

    override fun resize(columns: Int, rows: Int, cellWidthPixels: Int, cellHeightPixels: Int) {
        if (closed.get() || !channel.isConnected) return
        val safeCols = columns.coerceAtLeast(1)
        val safeRows = rows.coerceAtLeast(1)
        val safeWp = cellWidthPixels.coerceAtLeast(0)
        val safeHp = cellHeightPixels.coerceAtLeast(0)
        runCatching {
            controlExecutor.execute {
                if (!closed.get() && channel.isConnected) {
                    runCatching {
                        channel.setPtySize(safeCols, safeRows, safeWp, safeHp)
                    }
                }
            }
        }
    }

    @Throws(InterruptedException::class)
    override fun waitForExit(): Int {
        while (!closed.get() && !channel.isClosed && channel.isConnected && session.isConnected) {
            synchronized(waitLock) {
                if (closed.get() || channel.isClosed || !channel.isConnected || !session.isConnected) {
                    break
                }
                waitLock.wait(150L)
            }
        }
        val status = if (channel.isClosed) channel.exitStatus else 0
        close()
        return status
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(waitLock) {
            waitLock.notifyAll()
        }
        runCatching {
            controlExecutor.execute {
                runCatching { channel.disconnect() }
                runCatching { session.disconnect() }
                controlExecutor.shutdownNow()
            }
        }.onFailure {
            Thread {
                runCatching { channel.disconnect() }
                runCatching { session.disconnect() }
            }.start()
            runCatching { controlExecutor.shutdownNow() }
        }
    }
}
