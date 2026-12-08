package rikka.shizuku;

import android.content.BroadcastReceiver;
import android.content.ContentProvider;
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

import moe.shizuku.api.BinderContainer;

/**
 * Forked from Shizuku-Next 14.0.43-next (Apache-2.0) for Sanctum Shizuku.
 * Embedded server is hosted directly by Sanctum Tower ({@code com.sanctum.tower});
 * serves both Sanctum Tower and authorized third-party Shizuku clients via {@code com.sanctum.tower.shizuku}
 * with full {@link BinderContainer} + {@code IBinder} bundle compatibility.
 */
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
    private static BroadcastReceiver receiver;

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

    @Nullable
    private static IBinder extractBinder(@Nullable Bundle bundle) {
        if (bundle == null) return null;
        bundle.setClassLoader(BinderContainer.class.getClassLoader());
        try {
            Object raw = bundle.get(EXTRA_BINDER);
            if (raw instanceof BinderContainer container) {
                return container.binder;
            }
            if (raw instanceof IBinder direct) {
                return direct;
            }
        } catch (Throwable ignored) {
        }
        try {
            BinderContainer container = bundle.getParcelable(EXTRA_BINDER);
            if (container != null && container.binder != null) {
                return container.binder;
            }
        } catch (Throwable ignored) {
        }
        try {
            return bundle.getBinder(EXTRA_BINDER);
        } catch (Throwable ignored) {
            return null;
        }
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
        if (context != null && binder != null && enableMultiProcess) {
            notifyBinderToLocalClients(context, binder);
        }
    }

    private static void notifyBinderToLocalClients(@NonNull Context context, @NonNull IBinder binder) {
        Intent intent = new Intent(ACTION_BINDER_RECEIVED);
        intent.setPackage(context.getPackageName());
        intent.putExtra(EXTRA_BINDER, new BinderContainer(binder));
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
            IBinder binder = extractBinder(reply);
            if (binder != null && binder.pingBinder()) {
                Shizuku.onBinderReceived(binder, context.getPackageName());
                return true;
            }
        } catch (Throwable tr) {
            Log.d(TAG, "requestBinderForNonInteractiveProcesses failed: " + tr.getMessage());
        }
        return false;
    }

    public static void requestBinderForNonProviderProcess(@NonNull Context context) {
        if (isProviderProcess) return;
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        if (receiver == null) {
            receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    IBinder binder = extractBinder(intent != null ? intent.getExtras() : null);
                    if (binder != null && binder.pingBinder()) {
                        Shizuku.onBinderReceived(binder, ctx.getPackageName());
                    }
                }
            };
            IntentFilter filter = new IntentFilter(ACTION_BINDER_RECEIVED);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(receiver, filter);
            }
        }
        requestBinderForNonInteractiveProcesses(app);
    }

    @Override
    public boolean onCreate() {
        Context context = getContext();
        if (context == null) return true;

        setIsProviderProcess(true);
        if (!MANAGER_APPLICATION_ID.equals(context.getPackageName())) {
            requestBinderForNonProviderProcess(context);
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
            if (callingUid != android.os.Process.myUid() && callingUid != 2000 && callingUid != 0 && callingUid != 1000) {
                throw new SecurityException("Unauthorized sender uid=" + callingUid);
            }
            IBinder binder = extractBinder(extras);
            setServerBinder(context, binder);
            return new Bundle();
        }

        if (METHOD_GET_BINDER.equals(method)) {
            IBinder current = getServerBinder();
            if (current == null) {
                return null;
            }
            Bundle reply = new Bundle();
            reply.putParcelable(EXTRA_BINDER, new BinderContainer(current));
            return reply;
        }

        if (METHOD_SEND_USER_SERVICE.equals(method)) {
            Bundle reply = new Bundle();
            reply.putBoolean("handled", true);
            IBinder current = getServerBinder();
            if (current != null && current.pingBinder()) {
                reply.putParcelable(EXTRA_BINDER, new BinderContainer(current));
            }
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
