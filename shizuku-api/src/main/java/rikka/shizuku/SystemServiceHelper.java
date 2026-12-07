package rikka.shizuku;

import android.annotation.SuppressLint;
import android.os.IBinder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Forked from Shizuku-Next 14.0.43-next (Apache-2.0) for Sanctum Shizuku.
 */
public final class SystemServiceHelper {

    private static final Map<String, IBinder> CACHE = new ConcurrentHashMap<>();

    private SystemServiceHelper() {
    }

    @SuppressLint("PrivateApi")
    @Nullable
    public static IBinder getSystemService(@NonNull String name) {
        IBinder cached = CACHE.get(name);
        if (cached != null && cached.isBinderAlive()) {
            return cached;
        }
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method getService = sm.getMethod("getService", String.class);
            IBinder binder = (IBinder) getService.invoke(null, name);
            if (binder != null) {
                CACHE.put(name, binder);
            }
            return binder;
        } catch (Throwable t) {
            return null;
        }
    }
}
