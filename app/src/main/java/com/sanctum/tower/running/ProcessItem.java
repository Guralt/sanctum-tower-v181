package com.sanctum.tower.running;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

public final class ProcessItem {
    public final int pid;
    public int ppid = -1;
    public int uid = -1;
    public int threadCount = 1;
    public long rssKb = 0L;
    public long pssKb = 0L;
    public int importance = 0;
    @NonNull
    public String state = "";
    @NonNull
    public String name;
    @Nullable
    public String packageName;
    public boolean privileged = false;

    public ProcessItem(int pid, @NonNull String name) {
        this.pid = pid;
        this.name = name;
    }

    public long getEffectiveMemoryKb() {
        return pssKb > 0L ? pssKb : rssKb;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ProcessItem)) return false;
        ProcessItem that = (ProcessItem) o;
        return pid == that.pid
                && ppid == that.ppid
                && uid == that.uid
                && threadCount == that.threadCount
                && rssKb == that.rssKb
                && pssKb == that.pssKb
                && importance == that.importance
                && privileged == that.privileged
                && state.equals(that.state)
                && name.equals(that.name)
                && Objects.equals(packageName, that.packageName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                pid, ppid, uid, threadCount, rssKb, pssKb,
                importance, state, name, packageName, privileged
        );
    }
}
