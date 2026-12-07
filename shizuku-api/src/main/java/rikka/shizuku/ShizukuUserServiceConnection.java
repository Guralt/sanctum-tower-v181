package rikka.shizuku;

import android.content.ComponentName;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.RemoteException;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import moe.shizuku.server.IShizukuServiceConnection;

/**
 * Forked from Shizuku-Next 14.0.43-next (Apache-2.0) for Sanctum Shizuku.
 */
class ShizukuUserServiceConnection extends IShizukuServiceConnection.Stub {

    private final Set<ServiceConnection> connections = Collections.synchronizedSet(new HashSet<>());
    private final ComponentName componentName;
    private IBinder binder;

    ShizukuUserServiceConnection(Shizuku.UserServiceArgs args) {
        this.componentName = args.componentName;
    }

    void addConnection(ServiceConnection conn) {
        if (conn == null) return;
        connections.add(conn);
        if (binder != null && binder.isBinderAlive()) {
            conn.onServiceConnected(componentName, binder);
        }
    }

    void removeConnection(ServiceConnection conn) {
        if (conn == null) return;
        connections.remove(conn);
    }

    boolean isEmpty() {
        return connections.isEmpty();
    }

    void clearConnections() {
        connections.clear();
    }

    @Override
    public void connected(IBinder binder) throws RemoteException {
        this.binder = binder;
        if (binder != null) {
            binder.linkToDeath(() -> {
                try {
                    died();
                } catch (RemoteException ignored) {
                }
            }, 0);
        }
        synchronized (connections) {
            for (ServiceConnection conn : connections) {
                conn.onServiceConnected(componentName, binder);
            }
        }
    }

    @Override
    public void died() throws RemoteException {
        this.binder = null;
        synchronized (connections) {
            for (ServiceConnection conn : connections) {
                conn.onServiceDisconnected(componentName);
            }
        }
        connections.clear();
    }
}
