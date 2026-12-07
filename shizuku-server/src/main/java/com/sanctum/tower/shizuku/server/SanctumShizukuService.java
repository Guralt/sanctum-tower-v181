package com.sanctum.tower.shizuku.server;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuApplication;
import moe.shizuku.server.IShizukuService;
import moe.shizuku.server.IShizukuServiceConnection;
import rikka.shizuku.ShizukuApiConstants;

/**
 * Embedded Sanctum Shizuku server implementing {@link IShizukuService} (API 13.6).
 * Enforces {@link ClientPermissionStore} for both Sanctum Tower and authorized third-party clients,
 * preserves process environment variables for {@code rish} ({@code RISH_PRESERVE_ENV=1}), and
 * triggers {@link ShizukuApiConstants#REQUEST_PERMISSION_ACTION} when an unauthorized 3P client
 * requests permission.
 */
// UPSTREAM_PLACEHOLDER: Reconcile privileged binder transaction forwarding, SELinux context lookup,
// and isolated UserService app_process launcher with Shizuku-Next 14.0.43-next at sync time.
public class SanctumShizukuService extends IShizukuService.Stub {

    private static final String TAG = "SanctumShizukuService";
    private static final int TRANSACTION_TRANSACT_REMOTE = IBinder.FIRST_CALL_TRANSACTION;

    public static final String EXTRA_REQUEST_UID = "sanctum:request_uid";
    public static final String EXTRA_REQUEST_PID = "sanctum:request_pid";
    public static final String EXTRA_REQUEST_PACKAGE = "sanctum:request_package";
    public static final String EXTRA_REQUEST_CODE = "sanctum:request_code";

    @Nullable
    private final Context hostContext;
    private final ClientPermissionStore permissionStore;
    private final Map<Integer, AttachedClient> attachedClients = new ConcurrentHashMap<>();
    private final Map<String, IBinder> userServices = new ConcurrentHashMap<>();

    private static final class AttachedClient {
        final int uid;
        final int pid;
        final String packageName;
        final IShizukuApplication application;

        AttachedClient(int uid, int pid, String packageName, IShizukuApplication application) {
            this.uid = uid;
            this.pid = pid;
            this.packageName = packageName;
            this.application = application;
        }
    }

    public SanctumShizukuService(@Nullable Context hostContext, @NonNull ClientPermissionStore permissionStore) {
        this.hostContext = hostContext != null ? hostContext.getApplicationContext() : null;
        this.permissionStore = permissionStore;
    }

    @Override
    public boolean onTransact(int code, @NonNull Parcel data, @Nullable Parcel reply, int flags) throws RemoteException {
        if (code == TRANSACTION_TRANSACT_REMOTE) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceCallerAuthorized();
            IBinder target = data.readStrongBinder();
            int targetCode = data.readInt();
            if (target == null) {
                throw new IllegalArgumentException("Target IBinder is null");
            }
            Parcel forwardedData = Parcel.obtain();
            try {
                forwardedData.appendFrom(data, data.dataPosition(), data.dataAvail());
                return target.transact(targetCode, forwardedData, reply, flags);
            } finally {
                forwardedData.recycle();
            }
        }
        return super.onTransact(code, data, reply, flags);
    }

    private void enforceCallerAuthorized() {
        int uid = Binder.getCallingUid();
        AttachedClient client = attachedClients.get(uid);
        String pkg = client != null ? client.packageName : resolvePackageForUid(uid);
        if (!permissionStore.isAllowed(uid, pkg)) {
            throw new SecurityException("Caller uid=" + uid + " pkg=" + pkg + " is not authorized for Sanctum Shizuku");
        }
    }

    @Nullable
    private String resolvePackageForUid(int uid) {
        String stored = permissionStore.resolvePackage(uid, null);
        if (!TextUtils.isEmpty(stored)) return stored;
        if (hostContext != null) {
            String[] pkgs = hostContext.getPackageManager().getPackagesForUid(uid);
            if (pkgs != null && pkgs.length > 0) {
                return pkgs[0];
            }
        }
        return null;
    }

    @Override
    public int getVersion() {
        return ShizukuApiConstants.SERVER_VERSION;
    }

    @Override
    public int getUid() {
        return Process.myUid();
    }

    @Override
    public int checkPermission(String permission) {
        if (hostContext != null) {
            return hostContext.checkPermission(permission, Process.myPid(), Process.myUid());
        }
        return PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public String getSELinuxContext() {
        // UPSTREAM_PLACEHOLDER: Query /proc/self/attr/current or SELinux.getContext() in privileged server.
        return "u:r:shell:s0";
    }

    @Override
    public String getSystemProperty(String key, String defaultValue) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object val = sp.getMethod("get", String.class, String.class).invoke(null, key, defaultValue);
            return val != null ? val.toString() : defaultValue;
        } catch (Throwable t) {
            return defaultValue;
        }
    }

    @Override
    public void setSystemProperty(String key, String value) {
        enforceCallerAuthorized();
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            sp.getMethod("set", String.class, String.class).invoke(null, key, value);
        } catch (Throwable t) {
            Log.w(TAG, "setSystemProperty failed for " + key, t);
        }
    }

    @Override
    public int addUserService(IShizukuServiceConnection conn, Bundle args) throws RemoteException {
        enforceCallerAuthorized();
        if (conn == null || args == null) return -1;
        String key = args.getString(ShizukuApiConstants.USER_SERVICE_ARG_TAG);
        if (TextUtils.isEmpty(key) && args.containsKey(ShizukuApiConstants.USER_SERVICE_ARG_COMPONENT)) {
            Object comp = args.getParcelable(ShizukuApiConstants.USER_SERVICE_ARG_COMPONENT);
            key = comp != null ? comp.toString() : "default";
        }
        // UPSTREAM_PLACEHOLDER: Launch isolated UserService via app_process in privileged server
        // (Shizuku-Next 14.0.43-next UserServiceManager). When running in-app fallback, notify cached binder if present.
        IBinder existing = userServices.get(key);
        if (existing != null && existing.pingBinder()) {
            conn.connected(existing);
            return 0;
        }
        return -1;
    }

    @Override
    public int removeUserService(IShizukuServiceConnection conn, Bundle args) {
        enforceCallerAuthorized();
        if (args == null) return 0;
        String key = args.getString(ShizukuApiConstants.USER_SERVICE_ARG_TAG);
        if (!TextUtils.isEmpty(key)) {
            userServices.remove(key);
        }
        return 0;
    }

    @Override
    public IRemoteProcess newProcess(String[] cmd, String[] env, String dir) throws RemoteException {
        enforceCallerAuthorized();
        if (cmd == null || cmd.length == 0) {
            throw new RemoteException("Command array cannot be empty");
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            if (!TextUtils.isEmpty(dir)) {
                pb.directory(new File(dir));
            }
            if (env != null) {
                Map<String, String> targetEnv = pb.environment();
                for (String entry : env) {
                    if (entry == null) continue;
                    int eq = entry.indexOf('=');
                    if (eq > 0) {
                        targetEnv.put(entry.substring(0, eq), entry.substring(eq + 1));
                    }
                }
            }
            java.lang.Process proc = pb.start();
            return new RemoteProcessImpl(proc);
        } catch (Throwable t) {
            throw new RemoteException("Failed to spawn process: " + t.getMessage());
        }
    }

    @Override
    public boolean isHidden() {
        return false;
    }

    @Override
    public void dispatchPermissionConfirmationResult(int requestUid, int requestPid, int requestCode, Bundle data) throws RemoteException {
        boolean allowed = data != null && data.getBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, false);
        String pkg = resolvePackageForUid(requestUid);
        if (!TextUtils.isEmpty(pkg)) {
            int state = allowed ? ClientPermissionStore.STATE_ALLOWED : ClientPermissionStore.STATE_DENIED;
            permissionStore.setPermissionState(pkg, requestUid, state);
        }
        AttachedClient client = attachedClients.get(requestUid);
        if (client != null) {
            Bundle reply = new Bundle();
            reply.putBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, allowed);
            client.application.dispatchRequestPermissionResult(requestCode, reply);
        }
    }

    @Override
    public int getFlagsForUid(int uid, int mask) {
        return permissionStore.getFlagsForUid(uid) & mask;
    }

    @Override
    public void updateFlagsForUid(int uid, int mask, int value) {
        permissionStore.updateFlagsForUid(uid, mask, value);
    }

    @Override
    public void attachApplication(IShizukuApplication application, Bundle args) throws RemoteException {
        if (application == null) return;
        int uid = Binder.getCallingUid();
        int pid = Binder.getCallingPid();
        String packageName = args != null
                ? args.getString(ShizukuApiConstants.ATTACH_APPLICATION_PACKAGE_NAME)
                : resolvePackageForUid(uid);
        if (TextUtils.isEmpty(packageName)) {
            packageName = resolvePackageForUid(uid);
        }
        if (!TextUtils.isEmpty(packageName)) {
            permissionStore.registerUidPackage(uid, packageName);
        }
        attachedClients.put(uid, new AttachedClient(uid, pid, packageName, application));

        boolean granted = permissionStore.isAllowed(uid, packageName);
        boolean rationale = permissionStore.isDenied(uid, packageName);

        Bundle reply = new Bundle();
        reply.putInt(ShizukuApiConstants.ATTACH_REPLY_SERVER_VERSION, ShizukuApiConstants.SERVER_VERSION);
        reply.putInt(ShizukuApiConstants.ATTACH_REPLY_SERVER_PATCH_VERSION, ShizukuApiConstants.SERVER_PATCH_VERSION);
        reply.putInt(ShizukuApiConstants.ATTACH_REPLY_SERVER_UID, getUid());
        reply.putString(ShizukuApiConstants.ATTACH_REPLY_SERVER_SECONTEXT, getSELinuxContext());
        reply.putBoolean(ShizukuApiConstants.ATTACH_REPLY_PERMISSION_GRANTED, granted);
        reply.putBoolean(ShizukuApiConstants.ATTACH_REPLY_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE, rationale);
        application.bindApplication(reply);
    }

    @Override
    public boolean checkSelfPermission() {
        int uid = Binder.getCallingUid();
        AttachedClient client = attachedClients.get(uid);
        String pkg = client != null ? client.packageName : resolvePackageForUid(uid);
        return permissionStore.isAllowed(uid, pkg);
    }

    @Override
    public void requestPermission(int requestCode) throws RemoteException {
        int uid = Binder.getCallingUid();
        int pid = Binder.getCallingPid();
        AttachedClient client = attachedClients.get(uid);
        String pkg = client != null ? client.packageName : resolvePackageForUid(uid);

        if (permissionStore.isAllowed(uid, pkg)) {
            Bundle data = new Bundle();
            data.putBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, true);
            dispatchPermissionConfirmationResult(uid, pid, requestCode, data);
            return;
        }

        if (hostContext != null) {
            Intent intent = new Intent(ShizukuApiConstants.REQUEST_PERMISSION_ACTION);
            intent.setPackage(ShizukuApiConstants.MANAGER_APPLICATION_ID);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            intent.putExtra(EXTRA_REQUEST_UID, uid);
            intent.putExtra(EXTRA_REQUEST_PID, pid);
            intent.putExtra(EXTRA_REQUEST_PACKAGE, pkg);
            intent.putExtra(EXTRA_REQUEST_CODE, requestCode);
            try {
                hostContext.startActivity(intent);
            } catch (Throwable t) {
                Log.w(TAG, "Unable to open RequestPermissionActivity", t);
            }
        }
    }

    @Override
    public boolean shouldShowRequestPermissionRationale() {
        int uid = Binder.getCallingUid();
        AttachedClient client = attachedClients.get(uid);
        String pkg = client != null ? client.packageName : resolvePackageForUid(uid);
        return permissionStore.isDenied(uid, pkg);
    }

    @Override
    public void exit() {
        attachedClients.clear();
        userServices.clear();
    }
}
