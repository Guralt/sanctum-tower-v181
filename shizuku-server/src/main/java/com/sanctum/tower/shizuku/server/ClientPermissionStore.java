package com.sanctum.tower.shizuku.server;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

import rikka.shizuku.ShizukuApiConstants;

/**
 * Per-UID and per-package authorization store for Sanctum Shizuku.
 * Sanctum Tower ({@code com.sanctum.tower}) is automatically authorized;
 * third-party Shizuku clients use an interactive grant/deny flow persisted here.
 */
public final class ClientPermissionStore {

    public static final int STATE_ASK = 0;
    public static final int STATE_ALLOWED = 1;
    public static final int STATE_DENIED = 2;

    public static final int FLAG_ALLOWED = 1 << 1;
    public static final int FLAG_DENIED = 1 << 2;

    private static final String PREF_NAME = "sanctum_shizuku_clients";
    private static final String KEY_STATE_PREFIX = "state_pkg_";
    private static final String KEY_UID_PREFIX = "uid_pkg_";
    private static final String KEY_UPDATED_PREFIX = "updated_pkg_";

    public static final class ClientRecord {
        @NonNull
        public final String packageName;
        public final int lastSeenUid;
        public final int state;
        public final long updatedAtMs;

        public ClientRecord(@NonNull String packageName, int lastSeenUid, int state, long updatedAtMs) {
            this.packageName = packageName;
            this.lastSeenUid = lastSeenUid;
            this.state = state;
            this.updatedAtMs = updatedAtMs;
        }

        public boolean isAllowed() {
            return state == STATE_ALLOWED;
        }
    }

    private final ConcurrentHashMap<Integer, String> uidToPackage = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> packageStates = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> packageLastUid = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> packageUpdatedAt = new ConcurrentHashMap<>();

    @Nullable
    private final SharedPreferences prefs;
    @Nullable
    private final File backingFile;

    private static volatile ClientPermissionStore instance;

    private ClientPermissionStore(@Nullable Context context, @Nullable File backingFile) {
        this.prefs = context != null
                ? context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                : null;
        this.backingFile = backingFile;
        loadFromStorage();
    }

    @NonNull
    public static ClientPermissionStore getInstance(@NonNull Context context) {
        ClientPermissionStore current = instance;
        if (current != null) return current;
        synchronized (ClientPermissionStore.class) {
            current = instance;
            if (current == null) {
                File syncFile = new File(new File(context.getFilesDir(), "shizuku"), "clients.properties");
                current = new ClientPermissionStore(context, syncFile);
                instance = current;
            }
            return current;
        }
    }

    @NonNull
    public static ClientPermissionStore createStandalone(@Nullable File backingFile) {
        return new ClientPermissionStore(null, backingFile);
    }

    public synchronized void registerUidPackage(int uid, @Nullable String packageName) {
        if (TextUtils.isEmpty(packageName)) return;
        uidToPackage.put(uid, packageName);
        packageLastUid.put(packageName, uid);
        if (!packageStates.containsKey(packageName)) {
            int initialState = ShizukuApiConstants.MANAGER_APPLICATION_ID.equals(packageName)
                    ? STATE_ALLOWED
                    : STATE_ASK;
            packageStates.put(packageName, initialState);
            packageUpdatedAt.put(packageName, System.currentTimeMillis());
            persistPackage(packageName, uid, initialState, packageUpdatedAt.get(packageName));
        } else if (prefs != null) {
            prefs.edit().putInt(KEY_UID_PREFIX + packageName, uid).apply();
        }
    }

    public boolean isAllowed(int uid, @Nullable String packageName) {
        if (uid == Process.myUid() || uid == 0 || uid == 2000) {
            return true;
        }
        String pkg = resolvePackage(uid, packageName);
        if (ShizukuApiConstants.MANAGER_APPLICATION_ID.equals(pkg)) {
            return true;
        }
        if (pkg == null) {
            return false;
        }
        Integer state = packageStates.get(pkg);
        return state != null && state == STATE_ALLOWED;
    }

    public boolean isDenied(int uid, @Nullable String packageName) {
        String pkg = resolvePackage(uid, packageName);
        if (pkg == null || ShizukuApiConstants.MANAGER_APPLICATION_ID.equals(pkg)) {
            return false;
        }
        Integer state = packageStates.get(pkg);
        return state != null && state == STATE_DENIED;
    }

    public synchronized void setPermissionState(@NonNull String packageName, int uid, int state) {
        if (ShizukuApiConstants.MANAGER_APPLICATION_ID.equals(packageName)) {
            state = STATE_ALLOWED;
        }
        long now = System.currentTimeMillis();
        packageStates.put(packageName, state);
        if (uid > 0) {
            uidToPackage.put(uid, packageName);
            packageLastUid.put(packageName, uid);
        }
        packageUpdatedAt.put(packageName, now);
        persistPackage(packageName, packageLastUid.getOrDefault(packageName, uid), state, now);
    }

    public int getFlagsForUid(int uid) {
        String pkg = resolvePackage(uid, null);
        if (pkg == null) return 0;
        if (ShizukuApiConstants.MANAGER_APPLICATION_ID.equals(pkg)) {
            return FLAG_ALLOWED;
        }
        int state = packageStates.getOrDefault(pkg, STATE_ASK);
        if (state == STATE_ALLOWED) return FLAG_ALLOWED;
        if (state == STATE_DENIED) return FLAG_DENIED;
        return 0;
    }

    public void updateFlagsForUid(int uid, int mask, int value) {
        String pkg = resolvePackage(uid, null);
        if (pkg == null) return;
        int nextState = STATE_ASK;
        if ((mask & FLAG_ALLOWED) != 0 && (value & FLAG_ALLOWED) != 0) {
            nextState = STATE_ALLOWED;
        } else if ((mask & FLAG_DENIED) != 0 && (value & FLAG_DENIED) != 0) {
            nextState = STATE_DENIED;
        }
        setPermissionState(pkg, uid, nextState);
    }

    @NonNull
    public synchronized List<ClientRecord> listThirdPartyClients() {
        List<ClientRecord> result = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : packageStates.entrySet()) {
            String pkg = entry.getKey();
            if (ShizukuApiConstants.MANAGER_APPLICATION_ID.equals(pkg)) {
                continue;
            }
            int uid = packageLastUid.getOrDefault(pkg, -1);
            long updated = packageUpdatedAt.getOrDefault(pkg, 0L);
            result.add(new ClientRecord(pkg, uid, entry.getValue(), updated));
        }
        Collections.sort(result, (a, b) -> a.packageName.compareToIgnoreCase(b.packageName));
        return result;
    }

    @Nullable
    public String resolvePackage(int uid, @Nullable String fallback) {
        if (!TextUtils.isEmpty(fallback)) {
            return fallback;
        }
        return uidToPackage.get(uid);
    }

    private synchronized void loadFromStorage() {
        if (prefs != null) {
            Map<String, ?> all = prefs.getAll();
            for (String key : all.keySet()) {
                if (key.startsWith(KEY_STATE_PREFIX)) {
                    String pkg = key.substring(KEY_STATE_PREFIX.length());
                    int state = prefs.getInt(key, STATE_ASK);
                    int uid = prefs.getInt(KEY_UID_PREFIX + pkg, -1);
                    long updated = prefs.getLong(KEY_UPDATED_PREFIX + pkg, 0L);
                    packageStates.put(pkg, state);
                    if (uid > 0) {
                        uidToPackage.put(uid, pkg);
                        packageLastUid.put(pkg, uid);
                    }
                    packageUpdatedAt.put(pkg, updated);
                }
            }
        }
        if (backingFile != null && backingFile.isFile()) {
            Properties props = new Properties();
            try (FileInputStream fis = new FileInputStream(backingFile)) {
                props.load(fis);
                for (String pkg : props.stringPropertyNames()) {
                    String raw = props.getProperty(pkg);
                    if (raw == null) continue;
                    String[] parts = raw.split(":");
                    int state = parts.length > 0 ? Integer.parseInt(parts[0]) : STATE_ASK;
                    int uid = parts.length > 1 ? Integer.parseInt(parts[1]) : -1;
                    long updated = parts.length > 2 ? Long.parseLong(parts[2]) : 0L;
                    packageStates.putIfAbsent(pkg, state);
                    if (uid > 0) {
                        uidToPackage.putIfAbsent(uid, pkg);
                        packageLastUid.putIfAbsent(pkg, uid);
                    }
                    packageUpdatedAt.putIfAbsent(pkg, updated);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void persistPackage(@NonNull String packageName, int uid, int state, long updatedAtMs) {
        if (prefs != null) {
            prefs.edit()
                    .putInt(KEY_STATE_PREFIX + packageName, state)
                    .putInt(KEY_UID_PREFIX + packageName, uid)
                    .putLong(KEY_UPDATED_PREFIX + packageName, updatedAtMs)
                    .apply();
        }
        if (backingFile != null) {
            try {
                File parent = backingFile.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                Properties props = new Properties();
                for (Map.Entry<String, Integer> entry : packageStates.entrySet()) {
                    String pkg = entry.getKey();
                    int st = entry.getValue();
                    int savedUid = packageLastUid.getOrDefault(pkg, -1);
                    long upd = packageUpdatedAt.getOrDefault(pkg, 0L);
                    props.setProperty(pkg, st + ":" + savedUid + ":" + upd);
                }
                try (FileOutputStream fos = new FileOutputStream(backingFile)) {
                    props.store(fos, "Sanctum Shizuku authorized client permissions");
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
