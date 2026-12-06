package com.sanctum.tower.usage;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class UsageStatsManagerCompat {

    // Stable framework UsageEvents.Event constants across API levels (23+)
    public static final int EVENT_MOVE_TO_FOREGROUND = UsageEvents.Event.MOVE_TO_FOREGROUND; // 1
    public static final int EVENT_MOVE_TO_BACKGROUND = UsageEvents.Event.MOVE_TO_BACKGROUND; // 2
    public static final int EVENT_SCREEN_NON_INTERACTIVE = 16;
    public static final int EVENT_KEYGUARD_SHOWN = 17;
    public static final int EVENT_ACTIVITY_STOPPED = 23;
    public static final int EVENT_DEVICE_SHUTDOWN = 26;

    public static final class UsageEventRecord {
        @NonNull
        public final String packageName;
        @NonNull
        public final String className;
        public final int eventType;
        public final long timeStamp;

        public UsageEventRecord(
                @NonNull String packageName,
                @NonNull String className,
                int eventType,
                long timeStamp
        ) {
            this.packageName = packageName;
            this.className = className;
            this.eventType = eventType;
            this.timeStamp = timeStamp;
        }
    }

    private UsageStatsManagerCompat() {
    }

    @Nullable
    public static UsageStatsManager getUsageStatsManager(@NonNull Context context) {
        return (UsageStatsManager) context.getApplicationContext().getSystemService(Context.USAGE_STATS_SERVICE);
    }

    @Nullable
    public static UsageEvents queryEvents(@NonNull Context context, long beginTime, long endTime) {
        UsageStatsManager usm = getUsageStatsManager(context);
        if (usm == null || endTime <= beginTime) return null;
        try {
            return usm.queryEvents(beginTime, endTime);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @NonNull
    public static List<UsageEventRecord> queryEventsSorted(
            @NonNull Context context,
            long beginTime,
            long endTime
    ) {
        UsageEvents rawEvents = queryEvents(context, beginTime, endTime);
        if (rawEvents == null) return Collections.emptyList();

        List<UsageEventRecord> list = new ArrayList<>();
        UsageEvents.Event event = new UsageEvents.Event();
        try {
            while (rawEvents.hasNextEvent()) {
                if (!rawEvents.getNextEvent(event)) break;
                int type = event.getEventType();
                if (!isTrackedActivityOrLifecycleEvent(type)) continue;
                String pkg = event.getPackageName();
                if (pkg == null) pkg = "";
                // System-wide screen/keyguard/shutdown events may carry android or empty package
                if (pkg.isEmpty() && !isGlobalBoundaryEvent(type)) continue;
                String cls = event.getClassName() != null ? event.getClassName() : "";
                list.add(new UsageEventRecord(pkg, cls, type, event.getTimeStamp()));
            }
        } catch (Throwable ignored) {
        }

        Collections.sort(list, new Comparator<UsageEventRecord>() {
            @Override
            public int compare(UsageEventRecord a, UsageEventRecord b) {
                return Long.compare(a.timeStamp, b.timeStamp);
            }
        });
        return list;
    }

    @NonNull
    public static List<UsageStats> queryUsageStats(
            @NonNull Context context,
            @NonNull TimeInterval interval
    ) {
        UsageStatsManager usm = getUsageStatsManager(context);
        if (usm == null) return Collections.emptyList();

        int bucketType;
        switch (interval.getIntervalType()) {
            case DAILY:
                bucketType = UsageStatsManager.INTERVAL_DAILY;
                break;
            case WEEKLY:
                bucketType = UsageStatsManager.INTERVAL_WEEKLY;
                break;
            case TOTAL:
            default:
                bucketType = UsageStatsManager.INTERVAL_YEARLY;
                break;
        }
        try {
            List<UsageStats> stats = usm.queryUsageStats(
                    bucketType,
                    interval.getStartTimeMillis(),
                    interval.getEndTimeMillis()
            );
            return stats != null ? stats : Collections.<UsageStats>emptyList();
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    public static boolean isForegroundEvent(int eventType) {
        return eventType == EVENT_MOVE_TO_FOREGROUND;
    }

    public static boolean isBackgroundEvent(int eventType) {
        return eventType == EVENT_MOVE_TO_BACKGROUND || eventType == EVENT_ACTIVITY_STOPPED;
    }

    public static boolean isGlobalBoundaryEvent(int eventType) {
        return eventType == EVENT_SCREEN_NON_INTERACTIVE
                || eventType == EVENT_KEYGUARD_SHOWN
                || eventType == EVENT_DEVICE_SHUTDOWN;
    }

    private static boolean isTrackedActivityOrLifecycleEvent(int eventType) {
        return isForegroundEvent(eventType)
                || isBackgroundEvent(eventType)
                || isGlobalBoundaryEvent(eventType);
    }
}
