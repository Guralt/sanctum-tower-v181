package com.sanctum.tower.usage;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

public final class PackageUsageInfo {

    @NonNull
    public final String packageName;
    @NonNull
    public final String appLabel;
    public final int uid;
    public final boolean isSystemApp;
    public final long foregroundTimeMs;
    public final long lastUsedTimeMs;
    public final int launchCount;
    @Nullable
    public final AppStorageStats storageStats;

    public PackageUsageInfo(
            @NonNull String packageName,
            @NonNull String appLabel,
            int uid,
            boolean isSystemApp,
            long foregroundTimeMs,
            long lastUsedTimeMs,
            int launchCount,
            @Nullable AppStorageStats storageStats
    ) {
        this.packageName = packageName;
        this.appLabel = appLabel;
        this.uid = uid;
        this.isSystemApp = isSystemApp;
        this.foregroundTimeMs = Math.max(0L, foregroundTimeMs);
        this.lastUsedTimeMs = Math.max(0L, lastUsedTimeMs);
        this.launchCount = Math.max(0, launchCount);
        this.storageStats = storageStats;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PackageUsageInfo)) return false;
        PackageUsageInfo that = (PackageUsageInfo) o;
        return uid == that.uid
                && isSystemApp == that.isSystemApp
                && foregroundTimeMs == that.foregroundTimeMs
                && lastUsedTimeMs == that.lastUsedTimeMs
                && launchCount == that.launchCount
                && packageName.equals(that.packageName)
                && appLabel.equals(that.appLabel)
                && Objects.equals(storageStats, that.storageStats);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                packageName, appLabel, uid, isSystemApp,
                foregroundTimeMs, lastUsedTimeMs, launchCount, storageStats
        );
    }
}
