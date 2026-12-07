package rikka.shizuku;

import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.FileDescriptor;

import moe.shizuku.server.IShizukuService;

/**
 * Forked from Shizuku-Next 14.0.43-next (Apache-2.0) for Sanctum Shizuku.
 * Wraps a target system service IBinder so transactions are proxied via Shizuku's server.
 */
public class ShizukuBinderWrapper implements IBinder {

    private static final int TRANSACTION_TRANSACT_REMOTE = IBinder.FIRST_CALL_TRANSACTION;

    private final IBinder original;

    public ShizukuBinderWrapper(@NonNull IBinder original) {
        this.original = original;
    }

    @Override
    public boolean transact(int code, @NonNull Parcel data, @Nullable Parcel reply, int flags) throws RemoteException {
        IBinder shizukuBinder = Shizuku.getBinder();
        if (shizukuBinder == null || !shizukuBinder.pingBinder()) {
            throw new RemoteException("Sanctum Shizuku binder is unavailable");
        }
        Parcel wrappedData = Parcel.obtain();
        try {
            wrappedData.writeInterfaceToken(ShizukuApiConstants.BINDER_DESCRIPTOR);
            wrappedData.writeStrongBinder(original);
            wrappedData.writeInt(code);
            wrappedData.appendFrom(data, 0, data.dataSize());
            // UPSTREAM_PLACEHOLDER: Confirm exact transactRemote ordinal against Shizuku-Next 14.0.43-next IShizukuService.aidl
            return shizukuBinder.transact(TRANSACTION_TRANSACT_REMOTE, wrappedData, reply, flags);
        } finally {
            wrappedData.recycle();
        }
    }

    @Nullable
    @Override
    public String getInterfaceDescriptor() throws RemoteException {
        return original.getInterfaceDescriptor();
    }

    @Override
    public boolean pingBinder() {
        return original.pingBinder();
    }

    @Override
    public boolean isBinderAlive() {
        return original.isBinderAlive();
    }

    @Nullable
    @Override
    public IInterface queryLocalInterface(@NonNull String descriptor) {
        return null;
    }

    @Override
    public void dump(@NonNull FileDescriptor fd, @Nullable String[] args) throws RemoteException {
        original.dump(fd, args);
    }

    @Override
    public void dumpAsync(@NonNull FileDescriptor fd, @Nullable String[] args) throws RemoteException {
        original.dumpAsync(fd, args);
    }

    @Override
    public void linkToDeath(@NonNull DeathRecipient recipient, int flags) throws RemoteException {
        original.linkToDeath(recipient, flags);
    }

    @Override
    public boolean unlinkToDeath(@NonNull DeathRecipient recipient, int flags) {
        return original.unlinkToDeath(recipient, flags);
    }
}
