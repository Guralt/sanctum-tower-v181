package com.sanctum.tower.terminal.shizuku

import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor

class ShizukuPtyClient(private val binder: IBinder) {

    fun startPty(
        nativeLibDir: String,
        rows: Int,
        cols: Int,
        wp: Int,
        hp: Int,
        stdinPipe: ParcelFileDescriptor,
        stdoutPipe: ParcelFileDescriptor
    ): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(ShizukuPtyService.DESCRIPTOR)
            data.writeString(nativeLibDir)
            data.writeInt(rows)
            data.writeInt(cols)
            data.writeInt(wp)
            data.writeInt(hp)
            stdinPipe.writeToParcel(data, 0)
            stdoutPipe.writeToParcel(data, 0)

            binder.transact(ShizukuPtyService.TRANSACTION_START_PTY, data, reply, 0)
            reply.readException()
            return reply.readInt()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun resize(cols: Int, rows: Int, wp: Int, hp: Int) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(ShizukuPtyService.DESCRIPTOR)
            data.writeInt(cols)
            data.writeInt(rows)
            data.writeInt(wp)
            data.writeInt(hp)
            binder.transact(ShizukuPtyService.TRANSACTION_RESIZE, data, reply, 0)
            reply.readException()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun waitForExit(): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(ShizukuPtyService.DESCRIPTOR)
            binder.transact(ShizukuPtyService.TRANSACTION_WAIT_FOR_EXIT, data, reply, 0)
            reply.readException()
            return reply.readInt()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun closePty() {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(ShizukuPtyService.DESCRIPTOR)
            binder.transact(ShizukuPtyService.TRANSACTION_CLOSE_PTY, data, reply, 0)
            reply.readException()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun destroy() {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(ShizukuPtyService.DESCRIPTOR)
            binder.transact(ShizukuPtyService.TRANSACTION_DESTROY, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Exception) {
        } finally {
            data.recycle()
        }
    }
}
