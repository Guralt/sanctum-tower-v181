package com.sanctum.tower.usage;

import android.Manifest;
import android.app.AppOpsManager;
import android.app.usage.UsageStats;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class AppUsageStatsManager {

    private static final long MAX_SINGLE_SESSION_MS = 12L * 60 * 60 * 1000L;
    private static volatile AppUsageStatsManager instance;

    private AppUsageStatsManager() {
    }

    @NonNull
    public static AppUsageStatsManager getInstance() {
        if (instance == null) {
            synchronized (AppUsageStatsManager.class) {
                if (instance == null) {
                    instance = new AppUsageStatsManager();
                }
            }
        }
        return instance;
    }

    public static boolean hasUsageAccess(@NonNull Context context) {
        try {
            AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                mode = appOps.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        context.getPackageName()
                );
            } else {
                @SuppressWarnings("deprecation")
                int legacyMode = appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        context.getPackageName()
                );
                mode = legacyMode;
            }
            if (mode == AppOpsManager.MODE_DEFAULT) {
                return context.checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS)
                        == PackageManager.PERMISSION_GRANTED;
            }
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @NonNull
    public PackageUsageInfo queryPackageUsage(
            @NonNull Context context,
            @NonNull ApplicationInfo appInfo,
            @NonNull String label,
            @NonNull TimeInterval interval
    ) {
        boolean isSystem = isSystemApp(appInfo);
        AppStorageStats storage = StorageStatsHelper.queryStorageStats(context, appInfo);

        if (!hasUsageAccess(context)) {
            return new PackageUsageInfo(
                    appInfo.packageName,
                    label,
                    appInfo.uid,
                    isSystem,
                    0L,
                    0L,
                    0,
                    storage
            );
        }

        Map<String, MutableUsage> map = computeUsageMap(context, interval);
        MutableUsage usage = map.get(appInfo.packageName);
        if (usage == null) {
            return new PackageUsageInfo(
                    appInfo.packageName,
                    label,
                    appInfo.uid,
                    isSystem,
                    0L,
                    0L,
                    0,
                    storage
            );
        }
        return new PackageUsageInfo(
                appInfo.packageName,
                label,
                appInfo.uid,
                isSystem,
                usage.getBestForegroundMs(interval.getIntervalType()),
                usage.lastUsedMs,
                usage.getBestLaunchCount(),
                storage
        );
    }

    @NonNull
    public List<PackageUsageInfo> queryAllAppsUsage(
            @NonNull Context context,
            @NonNull List<AppEntry> installedApps,
            @NonNull TimeInterval interval
    ) {
        if (!hasUsageAccess(context)) {
            return Collections.emptyList();
        }

        Map<String, MutableUsage> usageMap = computeUsageMap(context, interval);
        List<PackageUsageInfo> result = new ArrayList<>(installedApps.size());

        for (AppEntry app : installedApps) {
            MutableUsage usage = usageMap.get(app.packageName);
            long fgMs = usage != null ? usage.getBestForegroundMs(interval.getIntervalType()) : 0L;
            long lastUsed = usage != null ? usage.lastUsedMs : 0L;
            int launches = usage != null ? usage.getBestLaunchCount() : 0;

            result.add(new PackageUsageInfo(
                    app.packageName,
                    app.label,
                    app.uid,
                    app.isSystemApp,
                    fgMs,
                    lastUsed,
                    launches,
                    null
            ));
        }

        Collections.sort(result, new Comparator<PackageUsageInfo>() {
            @Override
            public int compare(PackageUsageInfo a, PackageUsageInfo b) {
                int timeCmp = Long.compare(b.foregroundTimeMs, a.foregroundTimeMs);
                if (timeCmp != 0) return timeCmp;
                int launchCmp = Integer.compare(b.launchCount, a.launchCount);
                if (launchCmp != 0) return launchCmp;
                return a.appLabel.compareToIgnoreCase(b.appLabel);
            }
        });
        return result;
    }

    @NonNull
    private Map<String, MutableUsage> computeUsageMap(
            @NonNull Context context,
            @NonNull TimeInterval interval
    ) {
        Map<String, MutableUsage> map = new HashMap<>();

        // 1. Collect UsageStats aggregates (especially valuable for TOTAL beyond event retention window)
        List<UsageStats> aggregates = UsageStatsManagerCompat.queryUsageStats(context, interval);
        for (UsageStats stats : aggregates) {
            String pkg = stats.getPackageName();
            if (pkg == null || pkg.isEmpty()) continue;
            MutableUsage item = getOrCreate(map, pkg);
            item.aggregateFgMs += Math.max(0L, stats.getTotalTimeInForeground());
            if (stats.getLastTimeUsed() > item.lastUsedMs) {
                item.lastUsedMs = stats.getLastTimeUsed();
            }
            int aggLaunches = readAggregateLaunchCount(stats);
            if (aggLaunches > 0) {
                item.aggregateLaunches += aggLaunches;
            }
        }

        // 2. Compute exact foreground sessions & launch counts from sorted UsageEvents
        long eventStart = interval.getStartTimeMillis();
        long eventEnd = interval.getEndTimeMillis();
        // Look back slightly earlier only if DAILY/WEEKLY to capture ongoing sessions? Keep window bounded cleanly.
        List<UsageStatsManagerCompat.UsageEventRecord> events =
                UsageStatsManagerCompat.queryEventsSorted(context, eventStart, eventEnd);

        Map<String, Long> activeSessions = new HashMap<>();
        Map<String, Integer> activeComponentsPerPkg = new HashMap<>();

        for (UsageStatsManagerCompat.UsageEventRecord ev : events) {
            if (UsageStatsManagerCompat.isGlobalBoundaryEvent(ev.eventType)) {
                closeAllActiveSessions(activeSessions, activeComponentsPerPkg, map, ev.timeStamp, eventEnd);
                continue;
            }

            String pkg = ev.packageName;
            if (pkg.isEmpty()) continue;
            String sessionKey = pkg + "/" + ev.className;

            if (UsageStatsManagerCompat.isForegroundEvent(ev.eventType)) {
                MutableUsage usage = getOrCreate(map, pkg);
                if (ev.timeStamp > usage.lastUsedMs) {
                    usage.lastUsedMs = ev.timeStamp;
                }
                Integer countObj = activeComponentsPerPkg.get(pkg);
                int prevCount = countObj != null ? countObj : 0;
                if (prevCount == 0) {
                    usage.eventLaunches++;
                }
                if (!activeSessions.containsKey(sessionKey)) {
                    activeSessions.put(sessionKey, ev.timeStamp);
                    activeComponentsPerPkg.put(pkg, prevCount + 1);
                } else {
                    activeSessions.put(sessionKey, ev.timeStamp);
                }
            } else if (UsageStatsManagerCompat.isBackgroundEvent(ev.eventType)) {
                Long startObj = activeSessions.remove(sessionKey);
                if (startObj != null) {
                    decrementPackageActive(activeComponentsPerPkg, pkg);
                    long elapsed = Math.min(MAX_SINGLE_SESSION_MS, Math.max(0L, ev.timeStamp - startObj));
                    MutableUsage usage = getOrCreate(map, pkg);
                    usage.eventFgMs += elapsed;
                    if (ev.timeStamp > usage.lastUsedMs) {
                        usage.lastUsedMs = ev.timeStamp;
                    }
                }
            }
        }

        // Close any still-open foreground sessions up to query endTime
        closeAllActiveSessions(activeSessions, activeComponentsPerPkg, map, eventEnd, eventEnd);

        return map;
    }

    private static void closeAllActiveSessions(
            @NonNull Map<String, Long> activeSessions,
            @NonNull Map<String, Integer> activeComponentsPerPkg,
            @NonNull Map<String, MutableUsage> map,
            long closeTime,
            long maxEnd
    ) {
        if (activeSessions.isEmpty()) return;
        long clampedClose = Math.min(closeTime, maxEnd);
        for (Map.Entry<String, Long> entry : activeSessions.entrySet()) {
            String sessionKey = entry.getKey();
            long start = entry.getValue();
            int slash = sessionKey.indexOf('/');
            String pkg = slash > 0 ? sessionKey.substring(0, slash) : sessionKey;
            long elapsed = Math.min(MAX_SINGLE_SESSION_MS, Math.max(0L, clampedClose - start));
            MutableUsage usage = getOrCreate(map, pkg);
            usage.eventFgMs += elapsed;
            if (clampedClose > usage.lastUsedMs) {
                usage.lastUsedMs = clampedClose;
            }
        }
        activeSessions.clear();
        activeComponentsPerPkg.clear();
    }

    private static void decrementPackageActive(
            @NonNull Map<String, Integer> activeComponentsPerPkg,
            @NonNull String pkg
    ) {
        Integer count = activeComponentsPerPkg.get(pkg);
        if (count == null || count <= 1) {
            activeComponentsPerPkg.remove(pkg);
        } else {
            activeComponentsPerPkg.put(pkg, count - 1);
        }
    }

    private static int readAggregateLaunchCount(@NonNull UsageStats stats) {
        try {
            Field field = UsageStats.class.getDeclaredField("mLaunchCount");
            field.setAccessible(true);
            return Math.max(0, field.getInt(stats));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    @NonNull
    private static MutableUsage getOrCreate(@NonNull Map<String, MutableUsage> map, @NonNull String pkg) {
        MutableUsage item = map.get(pkg);
        if (item == null) {
            item = new MutableUsage();
            map.put(pkg, item);
        }
        return item;
    }

    private static boolean isSystemApp(@NonNull ApplicationInfo appInfo) {
        return (appInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                || (appInfo.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
    }

    public static final class AppEntry {
        @NonNull
        public final String packageName;
        @NonNull
        public final String label;
        public final int uid;
        public final boolean isSystemApp;

        public AppEntry(@NonNull String packageName, @NonNull String label, int uid, boolean isSystemApp) {
            this.packageName = packageName;
            this.label = label;
            this.uid = uid;
            this.isSystemApp = isSystemApp;
        }
    }

    private static final class MutableUsage {
        long eventFgMs = 0L;
        long aggregateFgMs = 0L;
        long lastUsedMs = 0L;
        int eventLaunches = 0;
        int aggregateLaunches = 0;

        long getBestForegroundMs(@NonNull TimeInterval.IntervalType intervalType) {
            if (intervalType == TimeInterval.IntervalType.TOTAL) {
                return Math.max(eventFgMs, aggregateFgMs);
            }
            return eventFgMs > 0L ? eventFgMs : aggregateFgMs;
        }

        int getBestLaunchCount() {
            return Math.max(eventLaunches, aggregateLaunches);
        }
    }
}
