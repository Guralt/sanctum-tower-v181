package rikka.shizuku;

import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IBinder.DeathRecipient;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * Forked from Shizuku-Next 14.0.43-next (Apache-2.0) for Sanctum Shizuku.
 * Embedded server is hosted directly by Sanctum Tower ({@code com.sanctum.tower});
 * serves both Sanctum Tower and authorized third-party Shizuku clients via {@code com.sanctum.tower.shizuku}.
 */
// UPSTREAM_PLACEHOLDER: Verify full Shizuku-Next 14.0.43-next ShizukuProvider binder-container
// and multi-process broadcast compatibility details at upstream sync time.
public class ShizukuProvider extends ContentProvider {

    private static final String TAG = "SanctumShizukuProvider";

    public static final String MANAGER_APPLICATION_ID = ShizukuApiConstants.MANAGER_APPLICATION_ID;
    public static final String PERMISSION = "moe.shizuku.manager.permission.API_V23";
    public static final String ACTION_BINDER_RECEIVED = "moe.shizuku.api.action.BINDER_RECEIVED";

    public static final String METHOD_SEND_BINDER = "sendBinder";
    public static final String METHOD_GET_BINDER = "getBinder";
    public static final String METHOD_SEND_USER_SERVICE = "sendUserService";

    public static final String EXTRA_BINDER = ShizukuApiConstants.BINDER_EXTRA_KEY;

    private static IBinder serverBinder;
    private static boolean enableMultiProcess = false;
    private static boolean isProviderProcess = false;

    private static final DeathRecipient SERVER_DEATH_RECIPIENT = () -> {
        serverBinder = null;
        Shizuku.onBinderReceived(null, null);
    };

    public static void setIsProviderProcess(boolean isProviderProcess) {
        ShizukuProvider.isProviderProcess = isProviderProcess;
    }

    public static void enableMultiProcessSupport(boolean isProviderProcess) {
        Log.d(TAG, "enableMultiProcessSupport: " + isProviderProcess);
        ShizukuProvider.enableMultiProcess = true;
        ShizukuProvider.isProviderProcess = isProviderProcess;
    }

    @Nullable
    public static IBinder getServerBinder() {
        IBinder current = serverBinder;
        if (current != null && current.pingBinder()) {
            return current;
        }
        return null;
    }

    public static void setServerBinder(@Nullable Context context, @Nullable IBinder binder) {
        if (serverBinder != null) {
            try {
                serverBinder.unlinkToDeath(SERVER_DEATH_RECIPIENT, 0);
            } catch (Throwable ignored) {
            }
        }
        serverBinder = binder;
        if (binder != null) {
            try {
                binder.linkToDeath(SERVER_DEATH_RECIPIENT, 0);
            } catch (Throwable tr) {
                Log.w(TAG, "Failed to link death to server binder", tr);
            }
        }
        String pkg = context != null ? context.getPackageName() : MANAGER_APPLICATION_ID;
        Shizuku.onBinderReceived(binder, pkg);
        if (context != null && binder != null) {
            notifyBinderToLocalClients(context, binder);
        }
    }

    private static void notifyBinderToLocalClients(@NonNull Context context, @NonNull IBinder binder) {
        Intent intent = new Intent(ACTION_BINDER_RECEIVED);
        intent.setPackage(context.getPackageName());
        Bundle data = new Bundle();
        data.putBinder(EXTRA_BINDER, binder);
        intent.putExtras(data);
        try {
            context.sendBroadcast(intent);
        } catch (Throwable tr) {
            Log.w(TAG, "sendBroadcast(BINDER_RECEIVED) failed", tr);
        }
    }

    public static boolean requestBinderForNonInteractiveProcesses(@NonNull Context context) {
        try {
            Uri uri = Uri.parse("content://" + MANAGER_APPLICATION_ID + ".shizuku");
            Bundle reply = context.getContentResolver().call(uri, METHOD_GET_BINDER, null, new Bundle());
            if (reply != null) {
                IBinder binder = reply.getBinder(EXTRA_BINDER);
                if (binder != null && binder.pingBinder()) {
                    Shizuku.onBinderReceived(binder, context.getPackageName());
                    return true;
                }
            }
        } catch (Throwable tr) {
            Log.d(TAG, "requestBinderForNonInteractiveProcesses failed: " + tr.getMessage());
        }
        return false;
    }

    @Override
    public boolean onCreate() {
        Context context = getContext();
        if (context == null) return true;

        setIsProviderProcess(true);
        if (!MANAGER_APPLICATION_ID.equals(context.getPackageName())) {
            IntentFilter filter = new IntentFilter(ACTION_BINDER_RECEIVED);
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    Bundle extras = intent.getExtras();
                    if (extras != null) {
                        IBinder binder = extras.getBinder(EXTRA_BINDER);
                        if (binder != null) {
                            Shizuku.onBinderReceived(binder, ctx.getPackageName());
                        }
                    }
                }
            };
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
            requestBinderForNonInteractiveProcesses(context);
        }
        return true;
    }

    @Nullable
    @Override
    public Bundle call(@NonNull String method, @Nullable String arg, @Nullable Bundle extras) {
        Context context = getContext();
        if (context == null) return null;

        if (METHOD_SEND_BINDER.equals(method)) {
            int callingUid = Binder.getCallingUid();
            // Accept binder push from Sanctum Tower itself, ADB shell (2000), or root (0).
            if (callingUid != android.os.Process.myUid() && callingUid != 2000 && callingUid != 0) {
                throw new SecurityException("Unauthorized sender uid=" + callingUid);
            }
            if (extras != null) {
                IBinder binder = extras.getBinder(EXTRA_BINDER);
                setServerBinder(context, binder);
            }
            return new Bundle();
        }

        if (METHOD_GET_BINDER.equals(method)) {
            IBinder current = getServerBinder();
            if (current == null) {
                return null;
            }
            // Third-party apps are explicitly allowed to discover Sanctum Shizuku's binder;
            // privileged API calls and permission grant/deny are enforced per-UID inside IShizukuService.
            Bundle reply = new Bundle();
            reply.putBinder(EXTRA_BINDER, current);
            return reply;
        }

        if (METHOD_SEND_USER_SERVICE.equals(method)) {
            // Relay for isolated user service registration
            Bundle reply = new Bundle();
            reply.putBoolean("handled", true);
            return reply;
        }

        return super.call(method, arg, extras);
    }

    @Nullable
    @Override
    public Cursor query(@NonNull Uri uri, @Nullable String[] projection, @Nullable String selection,
                        @Nullable String[] selectionArgs, @Nullable String sortOrder) {
        return null;
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
        return null;
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
        return null;
    }

    @Override
    public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(@NonNull Uri uri, @Nullable ContentValues values, @Nullable String selection,
                      @Nullable String[] selectionArgs) {
        return 0;
    }
}
