package com.sanctum.tower.shizuku.server;

import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

import moe.shizuku.server.IRemoteProcess;

/**
 * Wraps a spawned {@link Process} into an {@link IRemoteProcess} binder object using
 * {@link ParcelFileDescriptor#createPipe()} streams.
 * Forked from Shizuku-Next 14.0.43-next (Apache-2.0) for Sanctum Shizuku.
 */
class RemoteProcessImpl extends IRemoteProcess.Stub {

    private final Process process;
    private ParcelFileDescriptor stdinRemote;
    private ParcelFileDescriptor stdoutRemote;
    private ParcelFileDescriptor stderrRemote;

    RemoteProcessImpl(Process process) {
        this.process = process;
    }

    @Override
    public synchronized ParcelFileDescriptor getOutputStream() throws RemoteException {
        if (stdinRemote == null) {
            try {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                ParcelFileDescriptor readEnd = pipe[0];
                stdinRemote = pipe[1];
                pump(new ParcelFileDescriptor.AutoCloseInputStream(readEnd), process.getOutputStream(), true);
            } catch (IOException e) {
                throw new RemoteException("Failed to create stdin pipe: " + e.getMessage());
            }
        }
        return stdinRemote;
    }

    @Override
    public synchronized ParcelFileDescriptor getInputStream() throws RemoteException {
        if (stdoutRemote == null) {
            try {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                stdoutRemote = pipe[0];
                ParcelFileDescriptor writeEnd = pipe[1];
                pump(process.getInputStream(), new ParcelFileDescriptor.AutoCloseOutputStream(writeEnd), true);
            } catch (IOException e) {
                throw new RemoteException("Failed to create stdout pipe: " + e.getMessage());
            }
        }
        return stdoutRemote;
    }

    @Override
    public synchronized ParcelFileDescriptor getErrorStream() throws RemoteException {
        if (stderrRemote == null) {
            try {
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                stderrRemote = pipe[0];
                ParcelFileDescriptor writeEnd = pipe[1];
                pump(process.getErrorStream(), new ParcelFileDescriptor.AutoCloseOutputStream(writeEnd), true);
            } catch (IOException e) {
                throw new RemoteException("Failed to create stderr pipe: " + e.getMessage());
            }
        }
        return stderrRemote;
    }

    @Override
    public int waitFor() throws RemoteException {
        try {
            return process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RemoteException(e.getMessage());
        }
    }

    @Override
    public int exitValue() {
        return process.exitValue();
    }

    @Override
    public void destroy() {
        process.destroy();
    }

    @Override
    public boolean alive() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            return process.isAlive();
        }
        try {
            process.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    @Override
    public boolean waitForTimeout(long timeout, String unitName) throws RemoteException {
        try {
            TimeUnit unit = TimeUnit.valueOf(unitName);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                return process.waitFor(timeout, unit);
            }
            process.waitFor();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RemoteException(e.getMessage());
        }
    }

    private static void pump(InputStream in, OutputStream out, boolean closeStreams) {
        Thread thread = new Thread(() -> {
            byte[] buf = new byte[8192];
            try {
                int len;
                while ((len = in.read(buf)) != -1) {
                    out.write(buf, 0, len);
                    out.flush();
                }
            } catch (IOException ignored) {
            } finally {
                if (closeStreams) {
                    try { in.close(); } catch (IOException ignored) {}
                    try { out.close(); } catch (IOException ignored) {}
                }
            }
        }, "SanctumShizukuPipe");
        thread.setDaemon(true);
        thread.start();
    }
}
