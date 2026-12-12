package com.sanctum.tower.shizuku.server;

import android.app.ActivityManager;
import android.app.IProcessObserver;
import android.content.AttributionSource;
import android.content.IContentProvider;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Credentials;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import moe.shizuku.api.BinderContainer;
import rikka.shizuku.ShizukuApiConstants;
import rikka.shizuku.ShizukuProvider;

/**
 * Privileged server DEX entry point executed via {@code app_process} by {@code :shizuku-starter}.
 * Forked from Shizuku-Next 14.0.43-next (Apache-2.0) for Sanctum Shizuku.
 * Pushes {@link BinderContainer} to {@code content://com.sanctum.tower.shizuku} and authorized
 * third-party client providers using {@code IActivityManager.getContentProviderExternal},
 * tracks client process restarts via {@link IProcessObserver.Stub}, and accepts idempotent
 * shell-UID reattach requests over a local control socket.
 */
public final class ShizukuServerMain {

    private static final String TAG = "SanctumShizukuMain";
    private static final long APK_WATCH_INTERVAL_MS = 5_000L;
    private static final String CONTROL_SOCKET_NAME = "sanctum_shizuku_ctrl";
    private static final String SERVER_VERSION_PROP = "sanctum.server.version";

    private static volatile Object cachedActivityManager;
    private static volatile Object cachedPackageManager;
    private static volatile SanctumShizukuService activeService;
    private static final Set<Integer> pushedUids = ConcurrentHashMap.newKeySet();
    private static final ExecutorService deliveryExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SanctumShizukuDelivery");
        t.setDaemon(true);
        return t;
    });

    private ShizukuServerMain() {
    }

    public static void main(String[] args) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                HiddenApiBypass.addHiddenApiExemptions("");
            } catch (Throwable tr) {
                Log.w(TAG, "HiddenApiBypass init warning", tr);
            }
        }
        try {
            Class<?> ddm = Class.forName("android.ddm.DdmHandleAppName");
            ddm.getMethod("setAppName", String.class, int.class)
                    .invoke(null, "sanctum_shizuku_server", 0);
        } catch (Throwable ignored) {
        }

        if (Looper.getMainLooper() == null) {
            Looper.prepareMainLooper();
        }

        Log.i(TAG, "Sanctum Shizuku server starting (uid=" + Process.myUid()
                + ", sdk=" + Build.VERSION.SDK_INT
                + ", ver=" + getServerVersionTag() + ")");
        waitSystemService("package");
        waitSystemService("activity");

        ClientPermissionStore store = ClientPermissionStore.createStandalone(
                new File("/data/local/tmp/.sanctum_shizuku_clients.properties")
        );
        SanctumShizukuService service = new SanctumShizukuService(null, store, () -> System.exit(0));
        activeService = service;

        Handler mainHandler = new Handler(Looper.getMainLooper());
        registerProcessObserver(service);
        startControlSocketListener(service);
        mainHandler.post(() -> {
            deliveryExecutor.execute(() -> {
                sendBinderToManagerWithRetries(service);
                sendBinderToThirdPartyClients(service);
            });
            scheduleManagerWatchdog(mainHandler);
        });

        Looper.loop();
    }

    @NonNull
    private static String getServerVersionTag() {
        String val = System.getProperty(SERVER_VERSION_PROP, "");
        return val != null ? val.trim() : "";
    }

    private static void waitSystemService(String name) {
        while (ServiceManager.getService(name) == null) {
            try {
                Log.i(TAG, "Waiting for system service: " + name);
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Nullable
    private static Object getActivityManager() {
        Object am = cachedActivityManager;
        if (am != null) return am;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                am = ActivityManager.class.getMethod("getService").invoke(null);
            }
        } catch (Throwable ignored) {
        }
        if (am == null) {
            try {
                Class<?> amNative = Class.forName("android.app.ActivityManagerNative");
                am = amNative.getMethod("getDefault").invoke(null);
            } catch (Throwable t) {
                Log.e(TAG, "Failed to resolve IActivityManager", t);
            }
        }
        cachedActivityManager = am;
        return am;
    }

    @Nullable
    private static Object getPackageManager() {
        Object pm = cachedPackageManager;
        if (pm != null) return pm;
        try {
            IBinder b = ServiceManager.getService("package");
            if (b != null) {
                Class<?> stub = Class.forName("android.content.pm.IPackageManager$Stub");
                pm = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
                cachedPackageManager = pm;
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to resolve IPackageManager", t);
        }
        return pm;
    }

    private static void sendBinderToManagerWithRetries(@NonNull SanctumShizukuService service) {
        String managerPkg = ShizukuApiConstants.MANAGER_APPLICATION_ID;
        for (int attempt = 1; attempt <= 5; attempt++) {
            if (sendBinderToUserApp(service, managerPkg, 0)) {
                markPackageUidPushed(managerPkg, 0);
                Log.i(TAG, "Binder delivered to " + managerPkg + " on attempt " + attempt);
                return;
            }
            try {
                Thread.sleep(250L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        try {
            Object am = getActivityManager();
            if (am != null) {
                Method forceStop = am.getClass().getMethod("forceStopPackage", String.class, int.class);
                forceStop.invoke(am, managerPkg, 0);
                Thread.sleep(800L);
                if (sendBinderToUserApp(service, managerPkg, 0)) {
                    markPackageUidPushed(managerPkg, 0);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Retry binder delivery after forceStop failed", t);
        }
    }

    private static void markPackageUidPushed(@NonNull String packageName, int userId) {
        Object pm = getPackageManager();
        if (pm == null) return;
        try {
            PackageInfo pi = getPackageInfoCompat(pm, packageName, 0, userId);
            if (pi != null && pi.applicationInfo != null) {
                pushedUids.add(pi.applicationInfo.uid);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void sendBinderToThirdPartyClients(@NonNull SanctumShizukuService service) {
        Object pm = getPackageManager();
        if (pm == null) return;
        try {
            Object slice = invokeGetInstalledPackages(pm, PackageManager.GET_PERMISSIONS, 0);
            if (slice == null) return;
            @SuppressWarnings("unchecked")
            List<PackageInfo> list = (List<PackageInfo>) slice.getClass().getMethod("getList").invoke(slice);
            if (list == null) return;
            for (PackageInfo pi : list) {
                if (pi == null || pi.requestedPermissions == null) continue;
                if (ShizukuApiConstants.MANAGER_APPLICATION_ID.equals(pi.packageName)) continue;
                if (Arrays.asList(pi.requestedPermissions).contains(ShizukuProvider.PERMISSION)) {
                    if (sendBinderToUserApp(service, pi.packageName, 0) && pi.applicationInfo != null) {
                        pushedUids.add(pi.applicationInfo.uid);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed third-party Shizuku client sweep", t);
        }
    }

    @Nullable
    private static Object invokeGetInstalledPackages(@NonNull Object pm, int flags, int userId) {
        try {
            return pm.getClass().getMethod("getInstalledPackages", long.class, int.class)
                    .invoke(pm, (long) flags, userId);
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable t) {
            Log.w(TAG, "getInstalledPackages(long, int) failed", t);
        }
        try {
            return pm.getClass().getMethod("getInstalledPackages", int.class, int.class)
                    .invoke(pm, flags, userId);
        } catch (Throwable t) {
            Log.w(TAG, "getInstalledPackages(int, int) failed", t);
            return null;
        }
    }

    static boolean sendBinderToUserApp(@NonNull IBinder serviceBinder, @NonNull String packageName, int userId) {
        Object am = getActivityManager();
        if (am == null) return false;
        String authority = packageName + ".shizuku";
        IContentProvider provider = null;
        try {
            provider = getContentProviderExternalCompat(am, authority, userId);
            if (provider == null || !provider.asBinder().pingBinder()) {
                return false;
            }
            Bundle extra = new Bundle();
            extra.putParcelable(ShizukuProvider.EXTRA_BINDER, new BinderContainer(serviceBinder));
            Bundle reply = callContentProviderCompat(provider, authority, ShizukuProvider.METHOD_SEND_BINDER, null, extra);
            if (reply != null) {
                Log.i(TAG, "Delivered binder to " + authority + " (user " + userId + ")");
                return true;
            }
        } catch (Throwable t) {
            Log.d(TAG, "sendBinderToUserApp failed for " + authority + ": " + t.getMessage());
        } finally {
            if (provider != null) {
                removeContentProviderExternalCompat(am, authority);
            }
        }
        return false;
    }

    @Nullable
    private static IContentProvider getContentProviderExternalCompat(@NonNull Object am, @NonNull String name, int userId) {
        Object holder = null;
        try {
            Method m = am.getClass().getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class);
            holder = m.invoke(am, name, userId, null, name);
        } catch (NoSuchMethodException ignored) {
            try {
                Method m = am.getClass().getMethod("getContentProviderExternal", String.class, int.class, IBinder.class);
                holder = m.invoke(am, name, userId, null);
            } catch (Throwable t) {
                Log.w(TAG, "getContentProviderExternal fallback failed", t);
            }
        } catch (Throwable t) {
            Log.w(TAG, "getContentProviderExternal failed for " + name, t);
        }
        if (holder == null) return null;
        try {
            Object p = holder.getClass().getField("provider").get(holder);
            if (p instanceof IContentProvider) {
                return (IContentProvider) p;
            }
        } catch (Throwable t) {
            Log.w(TAG, "ContentProviderHolder.provider read failed", t);
        }
        return null;
    }

    private static void removeContentProviderExternalCompat(@NonNull Object am, @NonNull String name) {
        try {
            am.getClass().getMethod("removeContentProviderExternal", String.class, IBinder.class)
                    .invoke(am, name, null);
        } catch (Throwable ignored) {
        }
    }

    @Nullable
    private static Bundle callContentProviderCompat(
            @NonNull IContentProvider provider,
            @NonNull String authority,
            @NonNull String method,
            @Nullable String arg,
            @Nullable Bundle extras
    ) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AttributionSource source = new AttributionSource.Builder(Process.myUid())
                    .setPackageName(null)
                    .build();
            try {
                return (Bundle) provider.getClass()
                        .getMethod("call", AttributionSource.class, String.class, String.class, String.class, Bundle.class)
                        .invoke(provider, source, authority, method, arg, extras);
            } catch (NoSuchMethodException ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                return (Bundle) provider.getClass()
                        .getMethod("call", String.class, String.class, String.class, String.class, String.class, Bundle.class)
                        .invoke(provider, null, null, authority, method, arg, extras);
            } catch (NoSuchMethodException ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                return (Bundle) provider.getClass()
                        .getMethod("call", String.class, String.class, String.class, String.class, Bundle.class)
                        .invoke(provider, null, authority, method, arg, extras);
            } catch (NoSuchMethodException ignored) {
            }
        }
        return (Bundle) provider.getClass()
                .getMethod("call", String.class, String.class, String.class, Bundle.class)
                .invoke(provider, null, method, arg, extras);
    }

    private static void registerProcessObserver(@NonNull SanctumShizukuService service) {
        Object am = getActivityManager();
        if (am == null) return;
        try {
            IProcessObserver observer = new IProcessObserver.Stub() {
                @Override
                public boolean onTransact(int code, @NonNull Parcel data, @Nullable Parcel reply, int flags)
                        throws RemoteException {
                    try {
                        return super.onTransact(code, data, reply, flags);
                    } catch (AbstractMethodError ame) {
                        Log.w(TAG, "Ignoring unsupported IProcessObserver method: " + ame.getMessage());
                        return true;
                    }
                }

                public void onProcessStarted(
                        int pid,
                        int processUid,
                        int packageUid,
                        String packageName,
                        String processName
                ) {
                    maybeDeliverForUid(service, packageUid);
                    if (processUid != packageUid) {
                        maybeDeliverForUid(service, processUid);
                    }
                }

                public void onForegroundActivitiesChanged(int pid, int uid, boolean foregroundActivities) {
                    maybeDeliverForUid(service, uid);
                }

                public void onForegroundServicesChanged(int pid, int uid, int serviceTypes) {
                    maybeDeliverForUid(service, uid);
                }

                public void onProcessStateChanged(int pid, int uid, int procState) {
                    maybeDeliverForUid(service, uid);
                }

                public void onProcessDied(int pid, int uid) {
                    pushedUids.remove(uid);
                }
            };
            am.getClass()
                    .getMethod("registerProcessObserver", IProcessObserver.class)
                    .invoke(am, observer);
            Log.i(TAG, "Registered real IProcessObserver.Stub");
        } catch (Throwable t) {
            Log.w(TAG, "registerProcessObserver unavailable: " + t.getMessage());
        }
    }

    private static void maybeDeliverForUid(@NonNull SanctumShizukuService service, int uid) {
        if (uid <= 0 || pushedUids.contains(uid)) {
            return;
        }
        deliveryExecutor.execute(() -> {
            if (pushedUids.contains(uid)) {
                return;
            }
            if (deliverBinderForUidIfClient(service, uid)) {
                pushedUids.add(uid);
            }
        });
    }

    private static boolean deliverBinderForUidIfClient(@NonNull SanctumShizukuService service, int uid) {
        String[] pkgs = getPackagesForUidCompat(uid);
        if (pkgs == null || pkgs.length == 0) return false;
        Object pm = getPackageManager();
        if (pm == null) return false;
        int userId = uid / 100000;
        boolean anyDelivered = false;
        for (String pkg : pkgs) {
            try {
                PackageInfo pi = getPackageInfoCompat(pm, pkg, PackageManager.GET_PERMISSIONS, userId);
                if (pi == null) continue;
                boolean isManager = ShizukuApiConstants.MANAGER_APPLICATION_ID.equals(pkg);
                boolean hasShizukuPerm = pi.requestedPermissions != null
                        && Arrays.asList(pi.requestedPermissions).contains(ShizukuProvider.PERMISSION);
                if (isManager || hasShizukuPerm) {
                    if (sendBinderToUserApp(service, pkg, userId)) {
                        anyDelivered = true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return anyDelivered;
    }

    private static void startControlSocketListener(@NonNull SanctumShizukuService service) {
        Thread socketThread = new Thread(() -> {
            LocalServerSocket serverSocket = null;
            try {
                serverSocket = new LocalServerSocket(CONTROL_SOCKET_NAME);
                Log.i(TAG, "Control socket listening on @" + CONTROL_SOCKET_NAME);
                while (!Thread.currentThread().isInterrupted()) {
                    try (LocalSocket client = serverSocket.accept()) {
                        client.setSoTimeout(1_500);
                        Credentials creds = client.getPeerCredentials();
                        int peerUid = creds != null ? creds.getUid() : -1;
                        if (peerUid != 0 && peerUid != 2000 && peerUid != Process.myUid()) {
                            continue;
                        }
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8)
                        );
                        String line = reader.readLine();
                        String reply = handleControlCommand(service, line);
                        OutputStream out = client.getOutputStream();
                        out.write(reply.getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    } catch (Throwable t) {
                        Log.w(TAG, "Control client handling error: " + t.getMessage());
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "Control socket listener exited: " + t.getMessage());
            } finally {
                if (serverSocket != null) {
                    try {
                        serverSocket.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "SanctumShizukuCtrl");
        socketThread.setDaemon(true);
        socketThread.start();
    }

    @NonNull
    private static String handleControlCommand(
            @NonNull SanctumShizukuService service,
            @Nullable String rawLine
    ) {
        String cmd = rawLine != null ? rawLine.trim() : "";
        String[] parts = cmd.split("\\s+");
        String verb = parts.length > 0 ? parts[0] : "";
        String requestedVer = parts.length > 1 ? parts[1].trim() : "";
        String currentVer = getServerVersionTag();
        if (!requestedVer.isEmpty() && !currentVer.isEmpty() && !requestedVer.equals(currentVer)) {
            return "MISMATCH " + currentVer + "\n";
        }
        if ("REATTACH".equals(verb)) {
            boolean delivered = sendBinderToUserApp(service, ShizukuApiConstants.MANAGER_APPLICATION_ID, 0);
            if (delivered) {
                markPackageUidPushed(ShizukuApiConstants.MANAGER_APPLICATION_ID, 0);
            } else {
                deliveryExecutor.execute(() -> {
                    sendBinderToManagerWithRetries(service);
                    sendBinderToThirdPartyClients(service);
                });
            }
            return "OK\n";
        }
        if ("PING".equals(verb)) {
            return "OK " + currentVer + "\n";
        }
        return "ERR\n";
    }

    @Nullable
    static String[] getPackagesForUidCompat(int uid) {
        Object pm = getPackageManager();
        if (pm == null) return null;
        try {
            return (String[]) pm.getClass().getMethod("getPackagesForUid", int.class).invoke(pm, uid);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static int checkPermissionCompat(@NonNull String permission, int uid) {
        Object pm = getPackageManager();
        if (pm == null) return PackageManager.PERMISSION_DENIED;
        try {
            Object res = pm.getClass().getMethod("checkUidPermission", String.class, int.class).invoke(pm, permission, uid);
            if (res instanceof Integer) return (Integer) res;
        } catch (Throwable ignored) {
        }
        return PackageManager.PERMISSION_DENIED;
    }

    static void startActivityCompat(@NonNull Intent intent, int userId) {
        Object am = getActivityManager();
        if (am == null) return;
        try {
            Class<?> appThreadClass = Class.forName("android.app.IApplicationThread");
            Class<?> profilerClass = Class.forName("android.app.ProfilerInfo");
            Method m = am.getClass().getMethod(
                    "startActivityAsUser",
                    appThreadClass,
                    String.class,
                    Intent.class,
                    String.class,
                    IBinder.class,
                    String.class,
                    int.class,
                    int.class,
                    profilerClass,
                    Bundle.class,
                    int.class
            );
            m.invoke(am, null, "com.android.shell", intent, null, null, null, 0, 0, null, null, userId);
        } catch (Throwable t) {
            Log.w(TAG, "startActivityAsUser failed", t);
        }
    }

    @Nullable
    private static PackageInfo getPackageInfoCompat(@NonNull Object pm, @NonNull String packageName, int flags, int userId) {
        try {
            return (PackageInfo) pm.getClass().getMethod("getPackageInfo", String.class, long.class, int.class)
                    .invoke(pm, packageName, (long) flags, userId);
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable t) {
            return null;
        }
        try {
            return (PackageInfo) pm.getClass().getMethod("getPackageInfo", String.class, int.class, int.class)
                    .invoke(pm, packageName, flags, userId);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void scheduleManagerWatchdog(@NonNull Handler handler) {
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isManagerInstalled()) {
                    Log.w(TAG, "Manager package uninstalled; shutting down server");
                    if (activeService != null) {
                        activeService.exit();
                    }
                    System.exit(0);
                    return;
                }
                handler.postDelayed(this, APK_WATCH_INTERVAL_MS);
            }
        }, APK_WATCH_INTERVAL_MS);
    }

    private static boolean isManagerInstalled() {
        Object pm = getPackageManager();
        if (pm == null) return true;
        try {
            Object ai = null;
            try {
                ai = pm.getClass().getMethod("getApplicationInfo", String.class, long.class, int.class)
                        .invoke(pm, ShizukuApiConstants.MANAGER_APPLICATION_ID, 0L, 0);
            } catch (NoSuchMethodException ignored) {
                ai = pm.getClass().getMethod("getApplicationInfo", String.class, int.class, int.class)
                        .invoke(pm, ShizukuApiConstants.MANAGER_APPLICATION_ID, 0, 0);
            }
            return ai instanceof ApplicationInfo && new File(((ApplicationInfo) ai).sourceDir).exists();
        } catch (Throwable t) {
            return true;
        }
    }
}
