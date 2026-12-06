package com.sanctum.tower.usage;

import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.Process;
import android.os.storage.StorageManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.io.File;
import java.util.UUID;

public final class StorageStatsHelper {

    private StorageStatsHelper() {
    }

    @NonNull
    public static AppStorageStats queryStorageStats(@NonNull Context context, @NonNull ApplicationInfo appInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AppStorageStats modern = queryModernStorageStats(context, appInfo);
            if (modern != null) {
                return modern;
            }
        }
        return queryLegacyStorageStats(context, appInfo);
    }

    @RequiresApi(Build.VERSION_CODES.O)
    @Nullable
    private static AppStorageStats queryModernStorageStats(
            @NonNull Context context,
            @NonNull ApplicationInfo appInfo
    ) {
        try {
            StorageStatsManager ssm = (StorageStatsManager) context.getSystemService(Context.STORAGE_STATS_SERVICE);
            if (ssm == null) return null;

            UUID storageUuid = appInfo.storageUuid != null ? appInfo.storageUuid : StorageManager.UUID_DEFAULT;
            StorageStats stats = ssm.queryStatsForPackage(storageUuid, appInfo.packageName, Process.myUserHandle());
            long appBytes = Math.max(0L, stats.getAppBytes());
            long cacheBytes = Math.max(0L, stats.getCacheBytes());
            long rawDataBytes = Math.max(0L, stats.getDataBytes());
            // StorageStats.getDataBytes() includes cacheBytes; separate them cleanly.
            long dataOnlyBytes = Math.max(0L, rawDataBytes - cacheBytes);

            long extCacheBytes = 0L;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                extCacheBytes = Math.max(0L, stats.getExternalCacheBytes());
            }

            return new AppStorageStats(appBytes, dataOnlyBytes, cacheBytes, extCacheBytes, false);
        } catch (SecurityException | PackageManager.NameNotFoundException | IllegalArgumentException ignored) {
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @NonNull
    private static AppStorageStats queryLegacyStorageStats(
            @NonNull Context context,
            @NonNull ApplicationInfo appInfo
    ) {
        long apkBytes = computeApkFilesSize(appInfo);

        long cacheBytes = 0L;
        long dataBytes = 0L;
        boolean approximate = !context.getPackageName().equals(appInfo.packageName);

        if (!approximate) {
            cacheBytes += computePathSize(context.getCacheDir());
            cacheBytes += computePathSize(context.getCodeCacheDir());
            File extCache = context.getExternalCacheDir();
            if (extCache != null) {
                cacheBytes += computePathSize(extCache);
            }
            long rawData = computePathSize(new File(appInfo.dataDir));
            dataBytes = Math.max(0L, rawData - cacheBytes);
        } else {
            if (appInfo.dataDir != null) {
                File dataDir = new File(appInfo.dataDir);
                if (dataDir.exists() && dataDir.canRead()) {
                    File cacheDir = new File(dataDir, "cache");
                    File codeCacheDir = new File(dataDir, "code_cache");
                    cacheBytes += computePathSize(cacheDir) + computePathSize(codeCacheDir);
                    long rawData = computePathSize(dataDir);
                    dataBytes = Math.max(0L, rawData - cacheBytes);
                }
            }
            File extPkgDir = resolveExternalPackageDataDir(appInfo.packageName);
            if (extPkgDir != null && extPkgDir.exists() && extPkgDir.canRead()) {
                File extCache = new File(extPkgDir, "cache");
                long extCacheSize = computePathSize(extCache);
                long extTotal = computePathSize(extPkgDir);
                cacheBytes += extCacheSize;
                dataBytes += Math.max(0L, extTotal - extCacheSize);
            }
        }

        return new AppStorageStats(apkBytes, dataBytes, cacheBytes, 0L, approximate);
    }

    private static long computeApkFilesSize(@NonNull ApplicationInfo appInfo) {
        long total = 0L;
        if (appInfo.sourceDir != null) {
            File baseApk = new File(appInfo.sourceDir);
            if (baseApk.isFile()) {
                total += Math.max(0L, baseApk.length());
            }
        }
        if (appInfo.splitSourceDirs != null) {
            for (String splitPath : appInfo.splitSourceDirs) {
                if (splitPath == null) continue;
                File splitFile = new File(splitPath);
                if (splitFile.isFile()) {
                    total += Math.max(0L, splitFile.length());
                }
            }
        }
        // Include native lib dir if unpacked outside APK
        if (appInfo.nativeLibraryDir != null) {
            File libDir = new File(appInfo.nativeLibraryDir);
            if (libDir.isDirectory() && libDir.canRead()) {
                total += computePathSize(libDir);
            }
        }
        return total;
    }

    @Nullable
    private static File resolveExternalPackageDataDir(@NonNull String packageName) {
        try {
            File extStorage = Environment.getExternalStorageDirectory();
            if (extStorage == null) return null;
            return new File(new File(new File(extStorage, "Android"), "data"), packageName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long computePathSize(@Nullable File file) {
        if (file == null || !file.exists()) return 0L;
        if (file.isFile()) {
            return Math.max(0L, file.length());
        }
        File[] children = file.listFiles();
        if (children == null) return 0L;
        long total = 0L;
        for (File child : children) {
            // Skip symbolic links to avoid infinite directory cycles
            if (isSymlink(child)) continue;
            total += computePathSize(child);
        }
        return total;
    }

    private static boolean isSymlink(@NonNull File file) {
        try {
            File canonicalDir = file.getParentFile() == null
                    ? file
                    : new File(file.getParentFile().getCanonicalFile(), file.getName());
            return !canonicalDir.getCanonicalFile().equals(canonicalDir.getAbsoluteFile());
        } catch (Throwable ignored) {
            return false;
        }
    }
}
