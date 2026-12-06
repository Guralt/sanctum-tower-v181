package com.sanctum.tower.usage;

import androidx.annotation.NonNull;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

public final class TimeInterval {

    public enum IntervalType {
        DAILY,
        WEEKLY,
        TOTAL
    }

    private final long startTimeMillis;
    private final long endTimeMillis;
    @NonNull
    private final IntervalType intervalType;

    public TimeInterval(long startTimeMillis, long endTimeMillis, @NonNull IntervalType intervalType) {
        this.startTimeMillis = Math.max(0L, startTimeMillis);
        this.endTimeMillis = Math.max(this.startTimeMillis, endTimeMillis);
        this.intervalType = intervalType;
    }

    @NonNull
    public static TimeInterval forType(@NonNull IntervalType type) {
        return forType(type, System.currentTimeMillis());
    }

    @NonNull
    public static TimeInterval forType(@NonNull IntervalType type, long nowMillis) {
        long end = Math.max(0L, nowMillis);
        long start;
        switch (type) {
            case DAILY:
                start = Math.max(0L, end - TimeUnit.DAYS.toMillis(1));
                break;
            case WEEKLY:
                start = Math.max(0L, end - TimeUnit.DAYS.toMillis(7));
                break;
            case TOTAL:
            default:
                start = 0L;
                break;
        }
        return new TimeInterval(start, end, type);
    }

    public long getStartTimeMillis() {
        return startTimeMillis;
    }

    public long getEndTimeMillis() {
        return endTimeMillis;
    }

    @NonNull
    public IntervalType getIntervalType() {
        return intervalType;
    }

    public long getDurationMillis() {
        return Math.max(0L, endTimeMillis - startTimeMillis);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof TimeInterval)) return false;
        TimeInterval that = (TimeInterval) o;
        return startTimeMillis == that.startTimeMillis
                && endTimeMillis == that.endTimeMillis
                && intervalType == that.intervalType;
    }

    @Override
    public int hashCode() {
        return Objects.hash(startTimeMillis, endTimeMillis, intervalType);
    }
}
