package com.sanctum.tower.usage;

import java.util.Objects;

public final class AppStorageStats {

    public final long apkSizeBytes;
    public final long dataSizeBytes;
    public final long cacheSizeBytes;
    public final long externalCacheSizeBytes;
    public final boolean isApproximate;

    public AppStorageStats(
            long apkSizeBytes,
            long dataSizeBytes,
            long cacheSizeBytes,
            long externalCacheSizeBytes,
            boolean isApproximate
    ) {
        this.apkSizeBytes = Math.max(0L, apkSizeBytes);
        this.dataSizeBytes = Math.max(0L, dataSizeBytes);
        this.cacheSizeBytes = Math.max(0L, cacheSizeBytes);
        this.externalCacheSizeBytes = Math.max(0L, externalCacheSizeBytes);
        this.isApproximate = isApproximate;
    }

    public long getTotalBytes() {
        return apkSizeBytes + dataSizeBytes + cacheSizeBytes;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AppStorageStats)) return false;
        AppStorageStats that = (AppStorageStats) o;
        return apkSizeBytes == that.apkSizeBytes
                && dataSizeBytes == that.dataSizeBytes
                && cacheSizeBytes == that.cacheSizeBytes
                && externalCacheSizeBytes == that.externalCacheSizeBytes
                && isApproximate == that.isApproximate;
    }

    @Override
    public int hashCode() {
        return Objects.hash(apkSizeBytes, dataSizeBytes, cacheSizeBytes, externalCacheSizeBytes, isApproximate);
    }
}
