package com.sanctum.tower.running;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Map;

public interface ProcessBackend {

    final class FrameworkProcessRecord {
        public final int pid;
        public final int uid;
        public final int importance;
        @NonNull
        public final String processName;
        @NonNull
        public final String[] pkgList;
        public final boolean privileged;

        public FrameworkProcessRecord(
                int pid,
                int uid,
                int importance,
                @NonNull String processName,
                @Nullable String[] pkgList,
                boolean privileged
        ) {
            this.pid = pid;
            this.uid = uid;
            this.importance = importance;
            this.processName = processName;
            this.pkgList = pkgList != null ? pkgList : new String[0];
            this.privileged = privileged;
        }
    }

    final class AppMeta {
        @NonNull
        public final String packageName;
        public final int uid;
        @NonNull
        public final String label;
        public final boolean isSystemApp;
        public final boolean isFrozen;

        public AppMeta(
                @NonNull String packageName,
                int uid,
                @NonNull String label,
                boolean isSystemApp,
                boolean isFrozen
        ) {
            this.packageName = packageName;
            this.uid = uid;
            this.label = label;
            this.isSystemApp = isSystemApp;
            this.isFrozen = isFrozen;
        }
    }

    @NonNull
    List<FrameworkProcessRecord> queryFrameworkProcesses();

    @Nullable
    String executePsCommand();

    @NonNull
    Map<Integer, Long> queryPssKbBatch(@NonNull int[] pids);

    @NonNull
    List<AppMeta> queryInstalledApps();

    boolean shouldScanProcFs();
}
