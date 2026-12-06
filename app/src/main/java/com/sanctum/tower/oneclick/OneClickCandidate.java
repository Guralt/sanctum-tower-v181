package com.sanctum.tower.oneclick;

import androidx.annotation.NonNull;

public final class OneClickCandidate {

    @NonNull
    private final String packageName;
    @NonNull
    private final String label;
    private final boolean systemApp;
    private final boolean persistent;
    private final boolean frozen;
    private final boolean stopped;
    private final boolean uninstalled;

    public OneClickCandidate(
            @NonNull String packageName,
            @NonNull String label,
            boolean systemApp,
            boolean persistent,
            boolean frozen,
            boolean stopped,
            boolean uninstalled
    ) {
        this.packageName = packageName;
        this.label = label;
        this.systemApp = systemApp;
        this.persistent = persistent;
        this.frozen = frozen;
        this.stopped = stopped;
        this.uninstalled = uninstalled;
    }

    @NonNull
    public String getPackageName() {
        return packageName;
    }

    @NonNull
    public String getLabel() {
        return label;
    }

    public boolean isSystemApp() {
        return systemApp;
    }

    public boolean isPersistent() {
        return persistent;
    }

    public boolean isFrozen() {
        return frozen;
    }

    public boolean isStopped() {
        return stopped;
    }

    public boolean isUninstalled() {
        return uninstalled;
    }
}
