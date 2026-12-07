package rikka.shizuku;

import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

import moe.shizuku.server.IRemoteProcess;

/**
 * Forked from Shizuku-Next 14.0.43-next (Apache-2.0) for Sanctum Shizuku.
 */
public class ShizukuRemoteProcess extends Process {

    private final IRemoteProcess remote;
    private OutputStream outputStream;
    private InputStream inputStream;
    private InputStream errorStream;

    public ShizukuRemoteProcess(IRemoteProcess remote) {
        this.remote = remote;
    }

    @Override
    public OutputStream getOutputStream() {
        if (outputStream == null) {
            try {
                outputStream = new ParcelFileDescriptor.AutoCloseOutputStream(remote.getOutputStream());
            } catch (RemoteException e) {
                throw new RuntimeException(e);
            }
        }
        return outputStream;
    }

    @Override
    public InputStream getInputStream() {
        if (inputStream == null) {
            try {
                inputStream = new ParcelFileDescriptor.AutoCloseInputStream(remote.getInputStream());
            } catch (RemoteException e) {
                throw new RuntimeException(e);
            }
        }
        return inputStream;
    }

    @Override
    public InputStream getErrorStream() {
        if (errorStream == null) {
            try {
                errorStream = new ParcelFileDescriptor.AutoCloseInputStream(remote.getErrorStream());
            } catch (RemoteException e) {
                throw new RuntimeException(e);
            }
        }
        return errorStream;
    }

    @Override
    public int waitFor() throws InterruptedException {
        try {
            return remote.waitFor();
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
        try {
            return remote.waitForTimeout(timeout, unit.name());
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public int exitValue() {
        try {
            return remote.exitValue();
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void destroy() {
        try {
            remote.destroy();
        } catch (RemoteException ignored) {
        }
    }

    public boolean alive() {
        try {
            return remote.alive();
        } catch (RemoteException e) {
            return false;
        }
    }
}
