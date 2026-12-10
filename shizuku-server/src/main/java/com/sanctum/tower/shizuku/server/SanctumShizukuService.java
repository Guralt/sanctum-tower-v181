package com.sanctum.tower.shizuku.server;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuApplication;
import moe.shizuku.server.IShizukuService;
import moe.shizuku.server.IShizukuServiceConnection;
import rikka.shizuku.ShizukuApiConstants;

/**
 * Embedded & privileged Sanctum Shizuku server implementing {@link IShizukuService} (API 13.6).
 * Enforces {@link ClientPermissionStore} for both Sanctum Tower and authorized third-party clients,
 * forwards wrapped system binder calls with cleared calling identity, preserves process environment
 * variables for {@code rish} ({@code RISH_PRESERVE_ENV=1}), and launches
 * {@link ShizukuApiConstants#REQUEST_PERMISSION_ACTION} when an unauthorized 3P client requests access.
 */
public class SanctumShizukuService extends IShizukuService.Stub {

    private static final String TAG = "SanctumShizukuService";

    public static final String EXTRA_REQUEST_UID = "sanctum:request_uid";
    public static final String EXTRA_REQUEST_PID = "sanctum:request_pid";
    public static final String EXTRA_REQUEST_PACKAGE = "sanctum:request_package";
    public static final String EXTRA_REQUEST_CODE = "sanctum:request_code";

    @Nullable
    private final Context hostContext;
    private final ClientPermissionStore permissionStore;
    @Nullable
    private final Runnable exitCallback;
    private final Map<Integer, AttachedClient> attachedClients = new ConcurrentHashMap<>();
    private final Map<String, IBinder> userServices = new ConcurrentHashMap<>();
    private final Map<String, IShizukuServiceConnection> pendingUserServiceConnections = new ConcurrentHashMap<>();

    private static final class AttachedClient {
        final int uid;
        final int pid;
        final int apiVersion;
        final String packageName;
        final IShizukuApplication application;

        AttachedClient(int uid, int pid, int apiVersion, String packageName, IShizukuApplication application) {
            this.uid = uid;
            this.pid = pid;
            this.apiVersion = apiVersion;
            this.packageName = packageName;
            this.application = application;
        }
    }

    public SanctumShizukuService(@Nullable Context hostContext, @NonNull ClientPermissionStore permissionStore) {
        this(hostContext, permissionStore, null);
    }

    public SanctumShizukuService(
            @Nullable Context hostContext,
            @NonNull ClientPermissionStore permissionStore,
            @Nullable Runnable exitCallback
    ) {
        this.hostContext = hostContext != null ? hostContext.getApplicationContext() : null;
        this.permissionStore = permissionStore;
        this.exitCallback = exitCallback;
    }

    @Override
    public boolean onTransact(int code, @NonNull Parcel data, @Nullable Parcel reply, int flags) throws RemoteException {
        if (code == ShizukuApiConstants.BINDER_TRANSACTION_transact) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR);
            enforceCallerAuthorized();
            IBinder target = data.readStrongBinder();
            int targetCode = data.readInt();
            int callingUid = Binder.getCallingUid();
            AttachedClient client = attachedClients.get(callingUid);
            int targetFlags = (client == null || client.apiVersion >= 13) ? data.readInt() : flags;
            if (target == null) {
                throw new IllegalArgumentException("Target IBinder is null");
            }
            Parcel forwardedData = Parcel.obtain();
            try {
                forwardedData.appendFrom(data, data.dataPosition(), data.dataAvail());
                long identity = Binder.clearCallingIdentity();
                try {
                    return target.transact(targetCode, forwardedData, reply, targetFlags);
                } finally {
                    Binder.restoreCallingIdentity(identity);
                }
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

    private boolean isManagerCaller(int callingUid) {
        if (callingUid == Process.myUid() || callingUid == 0 || callingUid == 2000) {
            return true;
        }
        String pkg = resolvePackageForUid(callingUid);
        return ShizukuApiConstants.MANAGER_APPLICATION_ID.equals(pkg);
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
        try {
            String[] pkgs = ShizukuServerMain.getPackagesForUidCompat(uid);
            if (pkgs != null && pkgs.length > 0) {
                return pkgs[0];
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Override
    public int getVersion() {
        enforceCallerAuthorized();
        return ShizukuApiConstants.SERVER_VERSION;
    }

    @Override
    public int getUid() {
        return Process.myUid();
    }

    @Override
    public int checkPermission(String permission) {
        enforceCallerAuthorized();
        if (hostContext != null) {
            return hostContext.checkPermission(permission, Process.myPid(), Process.myUid());
        }
        try {
            return ShizukuServerMain.checkPermissionCompat(permission, Process.myUid());
        } catch (Throwable ignored) {
        }
        return PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public String getSELinuxContext() {
        enforceCallerAuthorized();
        try {
            Class<?> seClass = Class.forName("android.os.SELinux");
            Object ctx = seClass.getMethod("getContext").invoke(null);
            if (ctx != null) {
                String value = ctx.toString().trim();
                if (!value.isEmpty()) return value;
            }
        } catch (Throwable ignored) {
        }
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/attr/current"))) {
            String line = reader.readLine();
            if (line != null) {
                String cleaned = line.replace("\u0000", "").trim();
                if (!cleaned.isEmpty()) return cleaned;
            }
        } catch (Throwable ignored) {
        }
        return Process.myUid() == 0 ? "u:r:su:s0" : "u:r:shell:s0";
    }

    @Override
    public String getSystemProperty(String key, String defaultValue) {
        enforceCallerAuthorized();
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
        if (TextUtils.isEmpty(key)) {
            key = "default";
        }
        IBinder existing = userServices.get(key);
        if (existing != null && existing.pingBinder()) {
            conn.connected(existing);
            return 0;
        }
        String token = args.getString(ShizukuApiConstants.USER_SERVICE_ARG_TOKEN);
        if (!TextUtils.isEmpty(token)) {
            pendingUserServiceConnections.put(token, conn);
        }
        return 0;
    }

    @Override
    public int removeUserService(IShizukuServiceConnection conn, Bundle args) {
        enforceCallerAuthorized();
        if (args == null) return 0;
        String key = args.getString(ShizukuApiConstants.USER_SERVICE_ARG_TAG);
        if (TextUtils.isEmpty(key) && args.containsKey(ShizukuApiConstants.USER_SERVICE_ARG_COMPONENT)) {
            Object comp = args.getParcelable(ShizukuApiConstants.USER_SERVICE_ARG_COMPONENT);
            key = comp != null ? comp.toString() : null;
        }
        if (!TextUtils.isEmpty(key)) {
            IBinder removed = userServices.remove(key);
            if (removed != null && removed.pingBinder()) {
                Parcel data = Parcel.obtain();
                try {
                    data.writeInterfaceToken(ShizukuApiConstants.BINDER_DESCRIPTOR);
                    removed.transact(ShizukuApiConstants.USER_SERVICE_TRANSACTION_destroy, data, null, IBinder.FLAG_ONEWAY);
                } catch (Throwable ignored) {
                } finally {
                    data.recycle();
                }
            }
        }
        if (conn != null) {
            try {
                conn.died();
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    @Override
    public void attachUserService(IBinder binder, Bundle options) throws RemoteException {
        if (binder == null || options == null) return;
        String token = options.getString(ShizukuApiConstants.USER_SERVICE_ARG_TOKEN);
        String key = options.getString(ShizukuApiConstants.USER_SERVICE_ARG_TAG);
        if (!TextUtils.isEmpty(key)) {
            userServices.put(key, binder);
        }
        if (!TextUtils.isEmpty(token)) {
            IShizukuServiceConnection conn = pendingUserServiceConnections.remove(token);
            if (conn != null) {
                conn.connected(binder);
            }
        }
    }

    @Override
    public void dispatchPackageChanged(Intent intent) {
        // Hook for dynamic package monitoring; client permissions remain stored in ClientPermissionStore.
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
    public boolean isHidden(int uid) {
        return false;
    }

    @Override
    public void dispatchPermissionConfirmationResult(int requestUid, int requestPid, int requestCode, Bundle data) throws RemoteException {
        if (!isManagerCaller(Binder.getCallingUid())) {
            Log.w(TAG, "dispatchPermissionConfirmationResult rejected non-manager caller uid=" + Binder.getCallingUid());
            return;
        }
        boolean allowed = data != null && data.getBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, false);
        boolean onetime = data != null && data.getBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_IS_ONETIME, false);
        String pkg = resolvePackageForUid(requestUid);
        if (!onetime && !TextUtils.isEmpty(pkg)) {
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
        if (!isManagerCaller(Binder.getCallingUid())) {
            return 0;
        }
        return permissionStore.getFlagsForUid(uid) & mask;
    }

    @Override
    public void updateFlagsForUid(int uid, int mask, int value) {
        if (!isManagerCaller(Binder.getCallingUid())) {
            return;
        }
        permissionStore.updateFlagsForUid(uid, mask, value);
    }

    @Override
    public void attachApplication(IShizukuApplication application, Bundle args) throws RemoteException {
        if (application == null) return;
        int uid = Binder.getCallingUid();
        int pid = Binder.getCallingPid();
        int apiVersion = args != null
                ? args.getInt(ShizukuApiConstants.ATTACH_APPLICATION_API_VERSION, ShizukuApiConstants.SERVER_VERSION)
                : ShizukuApiConstants.SERVER_VERSION;
        String packageName = args != null
                ? args.getString(ShizukuApiConstants.ATTACH_APPLICATION_PACKAGE_NAME)
                : resolvePackageForUid(uid);
        if (TextUtils.isEmpty(packageName)) {
            packageName = resolvePackageForUid(uid);
        }
        if (!TextUtils.isEmpty(packageName)) {
            permissionStore.registerUidPackage(uid, packageName);
        }
        if (ShizukuApiConstants.MANAGER_APPLICATION_ID.equals(packageName)) {
            grantManagerWriteSecureSettings(packageName, uid);
        }
        attachedClients.put(uid, new AttachedClient(uid, pid, apiVersion, packageName, application));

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

    private void grantManagerWriteSecureSettings(@NonNull String packageName, int uid) {
        int myUid = Process.myUid();
        if (myUid != 0 && myUid != 2000) {
            return;
        }
        if (ShizukuServerMain.checkPermissionCompat(Manifest.permission.WRITE_SECURE_SETTINGS, uid)
                == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        int userId = uid / 100000;
        long identity = Binder.clearCallingIdentity();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                IBinder permBinder = ServiceManager.getService("permissionmgr");
                if (permBinder != null) {
                    Class<?> stubClass = Class.forName("android.permission.IPermissionManager$Stub");
                    Object permMgr = stubClass.getMethod("asInterface", IBinder.class).invoke(null, permBinder);
                    if (permMgr != null && invokeGrantRuntimePermission(permMgr, packageName, userId)) {
                        return;
                    }
                }
            }
            IBinder pkgBinder = ServiceManager.getService("package");
            if (pkgBinder != null) {
                Class<?> pmStub = Class.forName("android.content.pm.IPackageManager$Stub");
                Object pm = pmStub.getMethod("asInterface", IBinder.class).invoke(null, pkgBinder);
                if (pm != null) {
                    invokeGrantRuntimePermission(pm, packageName, userId);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Silent WRITE_SECURE_SETTINGS attach grant skipped/denied for " + packageName, t);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private boolean invokeGrantRuntimePermission(
            @NonNull Object manager,
            @NonNull String packageName,
            int userId
    ) {
        Class<?> cls = manager.getClass();
        String perm = Manifest.permission.WRITE_SECURE_SETTINGS;
        try {
            Method m = cls.getMethod("grantRuntimePermission", String.class, String.class, int.class);
            m.invoke(manager, packageName, perm, userId);
            return true;
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable t) {
            Log.w(TAG, "grantRuntimePermission(3-arg) rejected: " + t.getMessage());
            return false;
        }
        try {
            Method m = cls.getMethod("grantRuntimePermission", String.class, String.class, String.class, int.class);
            m.invoke(manager, packageName, perm, "default:0", userId);
            return true;
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable t) {
            Log.w(TAG, "grantRuntimePermission(deviceId-string) rejected: " + t.getMessage());
            return false;
        }
        try {
            Method m = cls.getMethod("grantRuntimePermission", String.class, String.class, int.class, int.class);
            m.invoke(manager, packageName, perm, 0, userId);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "grantRuntimePermission(deviceId-int) failed: " + t.getMessage());
            return false;
        }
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
            if (client != null) {
                client.application.dispatchRequestPermissionResult(requestCode, data);
            }
            return;
        }
        if (permissionStore.isDenied(uid, pkg)) {
            Bundle data = new Bundle();
            data.putBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, false);
            if (client != null) {
                client.application.dispatchRequestPermissionResult(requestCode, data);
            }
            return;
        }

        Intent intent = new Intent(ShizukuApiConstants.REQUEST_PERMISSION_ACTION);
        intent.setPackage(ShizukuApiConstants.MANAGER_APPLICATION_ID);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        intent.putExtra(EXTRA_REQUEST_UID, uid);
        intent.putExtra(EXTRA_REQUEST_PID, pid);
        intent.putExtra(EXTRA_REQUEST_PACKAGE, pkg);
        intent.putExtra(EXTRA_REQUEST_CODE, requestCode);

        if (hostContext != null) {
            try {
                hostContext.startActivity(intent);
                return;
            } catch (Throwable t) {
                Log.w(TAG, "hostContext unable to open RequestPermissionActivity", t);
            }
        }
        ShizukuServerMain.startActivityCompat(intent, uid / 100000);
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
        pendingUserServiceConnections.clear();
        if (exitCallback != null) {
            exitCallback.run();
        }
    }
}
