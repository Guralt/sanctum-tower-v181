package rikka.shizuku;

import android.content.ComponentName;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuApplication;
import moe.shizuku.server.IShizukuService;

/**
 * Forked from Shizuku-Next 14.0.43-next (Apache-2.0, server API 13.6) for Sanctum Shizuku.
 * Re-pointed to {@link ShizukuApiConstants#MANAGER_APPLICATION_ID} ("com.sanctum.tower").
 */
public class Shizuku {

    private static final String TAG = "SanctumShizukuApi";
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    public interface OnBinderReceivedListener {
        void onBinderReceived();
    }

    public interface OnBinderDeadListener {
        void onBinderDead();
    }

    public interface OnRequestPermissionResultListener {
        void onRequestPermissionResult(int requestCode, int grantResult);
    }

    private static final class ListenerHolder<T> {
        final T listener;
        @Nullable
        final Handler handler;

        ListenerHolder(@NonNull T listener, @Nullable Handler handler) {
            this.listener = listener;
            this.handler = handler;
        }

        void post(@NonNull Runnable runnable) {
            if (handler != null) {
                handler.post(runnable);
            } else {
                MAIN_HANDLER.post(runnable);
            }
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ListenerHolder<?> that)) return false;
            return Objects.equals(listener, that.listener);
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(listener);
        }
    }

    public static class UserServiceArgs {
        final ComponentName componentName;
        int versionCode = 1;
        String processNameSuffix;
        String tag;
        boolean debuggable = false;
        boolean daemon = true;
        boolean use32BitAppProcess = false;

        public UserServiceArgs(@NonNull ComponentName componentName) {
            this.componentName = Objects.requireNonNull(componentName);
        }

        @NonNull
        public UserServiceArgs daemon(boolean daemon) {
            this.daemon = daemon;
            return this;
        }

        @NonNull
        public UserServiceArgs tag(@Nullable String tag) {
            this.tag = tag;
            return this;
        }

        @NonNull
        public UserServiceArgs version(int versionCode) {
            this.versionCode = versionCode;
            return this;
        }

        @NonNull
        public UserServiceArgs debuggable(boolean debuggable) {
            this.debuggable = debuggable;
            return this;
        }

        @NonNull
        public UserServiceArgs processNameSuffix(@Nullable String processNameSuffix) {
            this.processNameSuffix = processNameSuffix;
            return this;
        }

        @NonNull
        public UserServiceArgs use32BitAppProcess(boolean use32BitAppProcess) {
            this.use32BitAppProcess = use32BitAppProcess;
            return this;
        }

        @NonNull
        public Bundle forBind() {
            Bundle options = new Bundle();
            options.putParcelable(ShizukuApiConstants.USER_SERVICE_ARG_COMPONENT, componentName);
            options.putBoolean(ShizukuApiConstants.USER_SERVICE_ARG_DEBUGGABLE, debuggable);
            options.putInt(ShizukuApiConstants.USER_SERVICE_ARG_VERSION_CODE, versionCode);
            options.putBoolean(ShizukuApiConstants.USER_SERVICE_ARG_DAEMON, daemon);
            options.putBoolean(ShizukuApiConstants.USER_SERVICE_ARG_USE_32_BIT_APP_PROCESS, use32BitAppProcess);
            if (processNameSuffix != null) {
                options.putString(ShizukuApiConstants.USER_SERVICE_ARG_PROCESS_NAME, processNameSuffix);
            }
            if (tag != null) {
                options.putString(ShizukuApiConstants.USER_SERVICE_ARG_TAG, tag);
            }
            return options;
        }

        @NonNull
        public Bundle forRemove(boolean remove) {
            Bundle options = new Bundle();
            options.putParcelable(ShizukuApiConstants.USER_SERVICE_ARG_COMPONENT, componentName);
            if (tag != null) {
                options.putString(ShizukuApiConstants.USER_SERVICE_ARG_TAG, tag);
            }
            options.putBoolean(ShizukuApiConstants.USER_SERVICE_ARG_REMOVE, remove);
            return options;
        }
    }

    private static IBinder binder;
    private static IShizukuService service;
    private static int serverUid = -1;
    private static int serverApiVersion = -1;
    private static int serverPatchVersion = -1;
    private static String serverContext = null;
    private static boolean permissionGranted = false;
    private static boolean shouldShowRequestPermissionRationale = false;
    private static boolean preV11 = false;
    private static boolean binderReady = false;

    private static final List<ListenerHolder<OnBinderReceivedListener>> RECEIVED_LISTENERS = new CopyOnWriteArrayList<>();
    private static final List<ListenerHolder<OnBinderDeadListener>> DEAD_LISTENERS = new CopyOnWriteArrayList<>();
    private static final List<ListenerHolder<OnRequestPermissionResultListener>> PERMISSION_LISTENERS = new CopyOnWriteArrayList<>();
    private static final Map<String, ShizukuUserServiceConnection> USER_SERVICE_CACHE = new ConcurrentHashMap<>();

    private static final IShizukuApplication SHIZUKU_APPLICATION = new IShizukuApplication.Stub() {
        @Override
        public void bindApplication(Bundle data) {
            serverUid = data.getInt(ShizukuApiConstants.ATTACH_REPLY_SERVER_UID, -1);
            serverApiVersion = data.getInt(ShizukuApiConstants.ATTACH_REPLY_SERVER_VERSION, -1);
            serverPatchVersion = data.getInt(ShizukuApiConstants.ATTACH_REPLY_SERVER_PATCH_VERSION, -1);
            serverContext = data.getString(ShizukuApiConstants.ATTACH_REPLY_SERVER_SECONTEXT);
            permissionGranted = data.getBoolean(ShizukuApiConstants.ATTACH_REPLY_PERMISSION_GRANTED, false);
            shouldShowRequestPermissionRationale = data.getBoolean(
                    ShizukuApiConstants.ATTACH_REPLY_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE, false);

            scheduleBinderReceivedListeners();
        }

        @Override
        public void dispatchRequestPermissionResult(int requestCode, Bundle data) {
            boolean allowed = data.getBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, false);
            permissionGranted = allowed;
            scheduleRequestPermissionResultListener(
                    requestCode,
                    allowed ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED);
        }

        @Override
        public void showPermissionConfirmation(int requestUid, int requestPid, String requestPackageName, int requestCode) {
            // Handled in Sanctum Tower manager UI / RequestPermissionActivity via server callback.
        }
    };

    private static final IBinder.DeathRecipient DEATH_RECIPIENT = () -> {
        binderReady = false;
        onBinderReceived(null, null);
    };

    private Shizuku() {
    }

    private static boolean attachApplication(@Nullable IBinder newBinder, @Nullable String packageName) {
        if (newBinder == null || packageName == null) return false;
        Bundle args = new Bundle();
        args.putInt(ShizukuApiConstants.ATTACH_APPLICATION_API_VERSION, ShizukuApiConstants.SERVER_VERSION);
        args.putString(ShizukuApiConstants.ATTACH_APPLICATION_PACKAGE_NAME, packageName);
        try {
            service.attachApplication(SHIZUKU_APPLICATION, args);
            return true;
        } catch (Throwable tr) {
            Log.w(TAG, "attachApplication failed for " + packageName, tr);
            return false;
        }
    }

    public static void onBinderReceived(@Nullable IBinder newBinder, @Nullable String packageName) {
        if (binder == newBinder) return;

        if (newBinder == null) {
            if (binder != null) {
                try {
                    binder.unlinkToDeath(DEATH_RECIPIENT, 0);
                } catch (Throwable ignored) {
                }
            }
            binder = null;
            service = null;
            serverUid = -1;
            serverApiVersion = -1;
            serverPatchVersion = -1;
            serverContext = null;
            permissionGranted = false;
            shouldShowRequestPermissionRationale = false;
            preV11 = false;
            binderReady = false;
            USER_SERVICE_CACHE.clear();
            scheduleBinderDeadListeners();
            return;
        }

        if (binder != null) {
            try {
                binder.unlinkToDeath(DEATH_RECIPIENT, 0);
            } catch (Throwable ignored) {
            }
        }
        binder = newBinder;
        service = IShizukuService.Stub.asInterface(newBinder);
        try {
            binder.linkToDeath(DEATH_RECIPIENT, 0);
        } catch (Throwable tr) {
            Log.w(TAG, "linkToDeath failed", tr);
        }

        if (attachApplication(newBinder, packageName)) {
            binderReady = true;
            scheduleBinderReceivedListeners();
        }
    }

    private static void scheduleBinderReceivedListeners() {
        for (ListenerHolder<OnBinderReceivedListener> holder : RECEIVED_LISTENERS) {
            holder.post(holder.listener::onBinderReceived);
        }
    }

    private static void scheduleBinderDeadListeners() {
        for (ListenerHolder<OnBinderDeadListener> holder : DEAD_LISTENERS) {
            holder.post(holder.listener::onBinderDead);
        }
    }

    private static void scheduleRequestPermissionResultListener(int requestCode, int result) {
        for (ListenerHolder<OnRequestPermissionResultListener> holder : PERMISSION_LISTENERS) {
            holder.post(() -> holder.listener.onRequestPermissionResult(requestCode, result));
        }
    }

    public static void addBinderReceivedListener(@NonNull OnBinderReceivedListener listener) {
        addBinderReceivedListener(listener, null);
    }

    public static void addBinderReceivedListener(@NonNull OnBinderReceivedListener listener, @Nullable Handler handler) {
        addBinderReceivedListener(listener, false, handler);
    }

    public static void addBinderReceivedListenerSticky(@NonNull OnBinderReceivedListener listener) {
        addBinderReceivedListenerSticky(listener, null);
    }

    public static void addBinderReceivedListenerSticky(@NonNull OnBinderReceivedListener listener, @Nullable Handler handler) {
        addBinderReceivedListener(listener, true, handler);
    }

    private static void addBinderReceivedListener(@NonNull OnBinderReceivedListener listener, boolean sticky, @Nullable Handler handler) {
        Objects.requireNonNull(listener);
        ListenerHolder<OnBinderReceivedListener> holder = new ListenerHolder<>(listener, handler);
        if (sticky && binderReady) {
            holder.post(listener::onBinderReceived);
        }
        RECEIVED_LISTENERS.remove(holder);
        RECEIVED_LISTENERS.add(holder);
    }

    public static boolean removeBinderReceivedListener(@NonNull OnBinderReceivedListener listener) {
        Objects.requireNonNull(listener);
        return RECEIVED_LISTENERS.remove(new ListenerHolder<>(listener, null));
    }

    public static void addBinderDeadListener(@NonNull OnBinderDeadListener listener) {
        addBinderDeadListener(listener, null);
    }

    public static void addBinderDeadListener(@NonNull OnBinderDeadListener listener, @Nullable Handler handler) {
        Objects.requireNonNull(listener);
        ListenerHolder<OnBinderDeadListener> holder = new ListenerHolder<>(listener, handler);
        DEAD_LISTENERS.remove(holder);
        DEAD_LISTENERS.add(holder);
    }

    public static boolean removeBinderDeadListener(@NonNull OnBinderDeadListener listener) {
        Objects.requireNonNull(listener);
        return DEAD_LISTENERS.remove(new ListenerHolder<>(listener, null));
    }

    public static void addRequestPermissionResultListener(@NonNull OnRequestPermissionResultListener listener) {
        addRequestPermissionResultListener(listener, null);
    }

    public static void addRequestPermissionResultListener(@NonNull OnRequestPermissionResultListener listener, @Nullable Handler handler) {
        Objects.requireNonNull(listener);
        ListenerHolder<OnRequestPermissionResultListener> holder = new ListenerHolder<>(listener, handler);
        PERMISSION_LISTENERS.remove(holder);
        PERMISSION_LISTENERS.add(holder);
    }

    public static boolean removeRequestPermissionResultListener(@NonNull OnRequestPermissionResultListener listener) {
        Objects.requireNonNull(listener);
        return PERMISSION_LISTENERS.remove(new ListenerHolder<>(listener, null));
    }

    @NonNull
    protected static IShizukuService requireService() {
        if (service == null) {
            throw new IllegalStateException("binder haven't been received");
        }
        return service;
    }

    @Nullable
    public static IBinder getBinder() {
        return binder;
    }

    public static boolean pingBinder() {
        return binder != null && binder.pingBinder();
    }

    public static boolean isPreV11() {
        return preV11;
    }

    public static int getVersion() {
        if (serverApiVersion != -1) return serverApiVersion;
        try {
            serverApiVersion = requireService().getVersion();
            return serverApiVersion;
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static int getServerPatchVersion() {
        return serverPatchVersion;
    }

    public static int getLatestServiceVersion() {
        return ShizukuApiConstants.SERVER_VERSION;
    }

    public static int getUid() {
        if (serverUid != -1) return serverUid;
        try {
            serverUid = requireService().getUid();
            return serverUid;
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    @Nullable
    public static String getSELinuxContext() {
        if (serverContext != null) return serverContext;
        try {
            serverContext = requireService().getSELinuxContext();
            return serverContext;
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static void transactRemote(@NonNull android.os.Parcel data, @Nullable android.os.Parcel reply, int flags) throws RemoteException {
        IBinder target = binder;
        if (target == null) {
            throw new IllegalStateException("binder haven't been received");
        }
        target.transact(ShizukuApiConstants.BINDER_TRANSACTION_transact, data, reply, flags);
    }

    public static int checkRemotePermission(@NonNull String permission) {
        try {
            return requireService().checkPermission(permission);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static boolean isHidden(int uid) {
        try {
            return requireService().isHidden(uid);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    @NonNull
    public static ShizukuRemoteProcess newProcess(@NonNull String[] cmd, @Nullable String[] env, @Nullable String dir) {
        try {
            IRemoteProcess remote = requireService().newProcess(cmd, env, dir);
            return new ShizukuRemoteProcess(remote);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static void bindUserService(@NonNull UserServiceArgs args, @NonNull ServiceConnection conn) {
        String key = args.tag != null ? args.tag : args.componentName.getClassName();
        ShizukuUserServiceConnection connection = USER_SERVICE_CACHE.computeIfAbsent(
                key, k -> new ShizukuUserServiceConnection(args));
        connection.addConnection(conn);
        try {
            requireService().addUserService(connection, args.forBind());
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static int peekUserService(@NonNull UserServiceArgs args, @NonNull ServiceConnection conn) {
        String key = args.tag != null ? args.tag : args.componentName.getClassName();
        ShizukuUserServiceConnection connection = USER_SERVICE_CACHE.get(key);
        if (connection == null) return -1;
        connection.addConnection(conn);
        return 0;
    }

    public static void unbindUserService(@NonNull UserServiceArgs args, @Nullable ServiceConnection conn, boolean remove) {
        String key = args.tag != null ? args.tag : args.componentName.getClassName();
        ShizukuUserServiceConnection connection = USER_SERVICE_CACHE.get(key);
        if (remove) {
            try {
                requireService().removeUserService(connection, args.forRemove(true));
            } catch (RemoteException e) {
                throw new RuntimeException(e);
            }
            if (connection != null) {
                connection.clearConnections();
                USER_SERVICE_CACHE.remove(key);
            }
        } else if (connection != null && conn != null) {
            connection.removeConnection(conn);
            if (connection.isEmpty()) {
                USER_SERVICE_CACHE.remove(key);
            }
        }
    }

    public static int checkSelfPermission() {
        if (permissionGranted) return PackageManager.PERMISSION_GRANTED;
        try {
            permissionGranted = requireService().checkSelfPermission();
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
        return permissionGranted ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
    }

    public static void requestPermission(int requestCode) {
        try {
            requireService().requestPermission(requestCode);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static boolean shouldShowRequestPermissionRationale() {
        if (permissionGranted) return false;
        if (shouldShowRequestPermissionRationale) return true;
        try {
            shouldShowRequestPermissionRationale = requireService().shouldShowRequestPermissionRationale();
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
        return shouldShowRequestPermissionRationale;
    }

    public static void dispatchPermissionConfirmationResult(int requestUid, int requestPid, int requestCode, @NonNull Bundle data) {
        try {
            requireService().dispatchPermissionConfirmationResult(requestUid, requestPid, requestCode, data);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static int getFlagsForUid(int uid, int mask) {
        try {
            return requireService().getFlagsForUid(uid, mask);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static void updateFlagsForUid(int uid, int mask, int value) {
        try {
            requireService().updateFlagsForUid(uid, mask, value);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static void exit() {
        try {
            if (service != null) {
                service.exit();
            }
        } catch (RemoteException ignored) {
        }
        onBinderReceived(null, null);
    }
}
