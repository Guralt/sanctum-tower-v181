package com.sanctum.tower.shizuku.server;

import android.os.Bundle;
import android.os.Looper;
import android.util.Log;

import java.io.File;

import rikka.shizuku.ShizukuApiConstants;
import rikka.shizuku.ShizukuProvider;

/**
 * Privileged server DEX entry point executed via {@code app_process} by {@code :shizuku-starter}.
 * Forked from Shizuku-Next 14.0.43-next (Apache-2.0) for Sanctum Shizuku.
 */
// UPSTREAM_PLACEHOLDER: Replace with full Shizuku-Next 14.0.43-next ShizukuService.main()
// privileged binder-push loop (IActivityManager.getContentProviderExternal -> sendBinder to
// content://com.sanctum.tower.shizuku) and APK watcher at upstream sync time.
public final class ShizukuServerMain {

    private static final String TAG = "SanctumShizukuMain";

    private ShizukuServerMain() {
    }

    public static void main(String[] args) {
        if (Looper.getMainLooper() == null) {
            Looper.prepareMainLooper();
        }
        Log.i(TAG, "Sanctum Shizuku server starting (uid=" + android.os.Process.myUid() + ")");
        ClientPermissionStore store = ClientPermissionStore.createStandalone(
                new File("/data/local/tmp/.sanctum_shizuku_clients.properties")
        );
        SanctumShizukuService service = new SanctumShizukuService(null, store);
        sendBinderToManager(service);
        Looper.loop();
    }

    private static void sendBinderToManager(SanctumShizukuService service) {
        // UPSTREAM_PLACEHOLDER: Push binder to com.sanctum.tower.shizuku via ActivityManagerNative /
        // IActivityManager.getContentProviderExternal so ADB-started app_process hands off IBinder to Sanctum Tower.
        Bundle data = new Bundle();
        data.putBinder(ShizukuProvider.EXTRA_BINDER, service);
        Log.i(TAG, "Server binder ready for " + ShizukuApiConstants.MANAGER_APPLICATION_ID + ".shizuku");
    }
}
