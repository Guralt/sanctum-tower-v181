package com.sanctum.tower.oneclick;

import androidx.annotation.NonNull;

public final class OneClickResult {

    @NonNull
    private final OneClickMacroType macroType;
    private final int totalCount;
    private final int succeededCount;
    private final int failedCount;
    private final int skippedCount;
    private final boolean cancelled;
    private final long freedBytes;

    public OneClickResult(
            @NonNull OneClickMacroType macroType,
            int totalCount,
            int succeededCount,
            int failedCount,
            int skippedCount,
            boolean cancelled,
            long freedBytes
    ) {
        this.macroType = macroType;
        this.totalCount = totalCount;
        this.succeededCount = succeededCount;
        this.failedCount = failedCount;
        this.skippedCount = skippedCount;
        this.cancelled = cancelled;
        this.freedBytes = freedBytes;
    }

    public OneClickResult(
            @NonNull OneClickMacroType macroType,
            int totalCount,
            int succeededCount,
            int failedCount,
            int skippedCount,
            boolean cancelled
    ) {
        this(macroType, totalCount, succeededCount, failedCount, skippedCount, cancelled, 0L);
    }

    @NonNull
    public OneClickMacroType getMacroType() {
        return macroType;
    }

    public int getTotalCount() {
        return totalCount;
    }

    public int getSucceededCount() {
        return succeededCount;
    }

    public int getFailedCount() {
        return failedCount;
    }

    public int getSkippedCount() {
        return skippedCount;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    public long getFreedBytes() {
        return freedBytes;
    }
}
