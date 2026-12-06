package com.sanctum.tower.running;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

public final class AppProcessItem {
    @NonNull
    public final String groupKey;
    @Nullable
    public final String packageName;
    public final int uid;
    @NonNull
    public final String appLabel;
    public final boolean isInstalled;
    public final boolean isSystemApp;
    public final boolean isFrozen;
    @NonNull
    public final List<ProcessItem> processes;
    public final long totalPssKb;
    public final long totalRssKb;
    public final int totalThreads;
    public final int primaryPid;
    @NonNull
    public final String primaryState;
    public final int bestImportance;

    public AppProcessItem(
            @NonNull String groupKey,
            @Nullable String packageName,
            int uid,
            @NonNull String appLabel,
            boolean isInstalled,
            boolean isSystemApp,
            boolean isFrozen,
            @NonNull List<ProcessItem> rawProcesses
    ) {
        this.groupKey = groupKey;
        this.packageName = packageName;
        this.uid = uid;
        this.appLabel = appLabel;
        this.isInstalled = isInstalled;
        this.isSystemApp = isSystemApp;
        this.isFrozen = isFrozen;

        List<ProcessItem> sorted = new ArrayList<>(rawProcesses);
        Collections.sort(sorted, new Comparator<ProcessItem>() {
            @Override
            public int compare(ProcessItem a, ProcessItem b) {
                int memCmp = Long.compare(b.getEffectiveMemoryKb(), a.getEffectiveMemoryKb());
                if (memCmp != 0) return memCmp;
                return Integer.compare(a.pid, b.pid);
            }
        });
        this.processes = Collections.unmodifiableList(sorted);

        long pss = 0L;
        long rss = 0L;
        int threads = 0;
        int bestImp = 0;
        for (ProcessItem p : sorted) {
            if (p.pssKb > 0L) pss += p.pssKb;
            if (p.rssKb > 0L) rss += p.rssKb;
            threads += Math.max(1, p.threadCount);
            if (p.importance > 0 && (bestImp == 0 || p.importance < bestImp)) {
                bestImp = p.importance;
            }
        }
        this.totalPssKb = pss;
        this.totalRssKb = rss;
        this.totalThreads = threads;
        this.primaryPid = sorted.isEmpty() ? -1 : sorted.get(0).pid;
        this.primaryState = sorted.isEmpty() ? "" : sorted.get(0).state;
        this.bestImportance = bestImp;
    }

    public long getTotalEffectiveMemoryKb() {
        return totalPssKb > 0L ? totalPssKb : totalRssKb;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AppProcessItem)) return false;
        AppProcessItem that = (AppProcessItem) o;
        return uid == that.uid
                && isInstalled == that.isInstalled
                && isSystemApp == that.isSystemApp
                && isFrozen == that.isFrozen
                && totalPssKb == that.totalPssKb
                && totalRssKb == that.totalRssKb
                && totalThreads == that.totalThreads
                && primaryPid == that.primaryPid
                && bestImportance == that.bestImportance
                && groupKey.equals(that.groupKey)
                && Objects.equals(packageName, that.packageName)
                && appLabel.equals(that.appLabel)
                && primaryState.equals(that.primaryState)
                && processes.equals(that.processes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                groupKey, packageName, uid, appLabel, isInstalled, isSystemApp,
                isFrozen, processes, totalPssKb, totalRssKb, totalThreads,
                primaryPid, primaryState, bestImportance
        );
    }
}
