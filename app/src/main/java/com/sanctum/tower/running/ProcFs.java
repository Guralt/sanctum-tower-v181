package com.sanctum.tower.running;

import android.app.ActivityManager;
import android.content.Context;
import android.system.Os;
import android.system.OsConstants;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ProcFs {

    private static final Pattern NUMBER_PATTERN = Pattern.compile("(\\d+)");
    private static final long PAGE_SIZE_KB = resolvePageSizeKb();

    private ProcFs() {
    }

    public static final class MemoryInfo {
        public final long totalKb;
        public final long availableKb;
        public final long freeKb;
        public final long buffersKb;
        public final long cachedKb;
        public final long swapTotalKb;
        public final long swapFreeKb;

        public MemoryInfo(
                long totalKb,
                long availableKb,
                long freeKb,
                long buffersKb,
                long cachedKb,
                long swapTotalKb,
                long swapFreeKb
        ) {
            this.totalKb = Math.max(0L, totalKb);
            this.availableKb = Math.max(0L, availableKb);
            this.freeKb = Math.max(0L, freeKb);
            this.buffersKb = Math.max(0L, buffersKb);
            this.cachedKb = Math.max(0L, cachedKb);
            this.swapTotalKb = Math.max(0L, swapTotalKb);
            this.swapFreeKb = Math.max(0L, swapFreeKb);
        }

        public long getUsedKb() {
            return Math.max(0L, totalKb - availableKb);
        }
    }

    public static final class ProcEntry {
        public final int pid;
        public final int ppid;
        public final int uid;
        public final int threadCount;
        public final long rssKb;
        @NonNull
        public final String state;
        @NonNull
        public final String name;

        public ProcEntry(
                int pid,
                int ppid,
                int uid,
                int threadCount,
                long rssKb,
                @NonNull String state,
                @NonNull String name
        ) {
            this.pid = pid;
            this.ppid = ppid;
            this.uid = uid;
            this.threadCount = Math.max(1, threadCount);
            this.rssKb = Math.max(0L, rssKb);
            this.state = state;
            this.name = name;
        }
    }

    @NonNull
    public static MemoryInfo readMemoryInfo(@NonNull Context context) {
        long totalKb = 0L;
        long availableKb = -1L;
        long freeKb = 0L;
        long buffersKb = 0L;
        long cachedKb = 0L;
        long swapTotalKb = 0L;
        long swapFreeKb = 0L;

        File memInfoFile = new File("/proc/meminfo");
        if (memInfoFile.isFile() && memInfoFile.canRead()) {
            try (BufferedReader reader = new BufferedReader(new FileReader(memInfoFile))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("MemTotal:")) {
                        totalKb = parseFirstLong(line);
                    } else if (line.startsWith("MemAvailable:")) {
                        availableKb = parseFirstLong(line);
                    } else if (line.startsWith("MemFree:")) {
                        freeKb = parseFirstLong(line);
                    } else if (line.startsWith("Buffers:")) {
                        buffersKb = parseFirstLong(line);
                    } else if (line.startsWith("Cached:")) {
                        cachedKb = parseFirstLong(line);
                    } else if (line.startsWith("SwapTotal:")) {
                        swapTotalKb = parseFirstLong(line);
                    } else if (line.startsWith("SwapFree:")) {
                        swapFreeKb = parseFirstLong(line);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (availableKb < 0L) {
            availableKb = freeKb + buffersKb + cachedKb;
        }

        if (totalKb <= 0L) {
            try {
                ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                    am.getMemoryInfo(mi);
                    totalKb = mi.totalMem / 1024L;
                    availableKb = mi.availMem / 1024L;
                }
            } catch (Throwable ignored) {
            }
        }

        if (availableKb > totalKb && totalKb > 0L) {
            availableKb = totalKb;
        }
        return new MemoryInfo(totalKb, availableKb, freeKb, buffersKb, cachedKb, swapTotalKb, swapFreeKb);
    }

    @NonNull
    public static List<ProcEntry> parseProcDir(@NonNull File procDir) {
        List<ProcEntry> entries = new ArrayList<>();
        File[] children;
        try {
            if (!procDir.isDirectory()) return entries;
            children = procDir.listFiles();
        } catch (Throwable ignored) {
            return entries;
        }
        if (children == null) return entries;

        for (File child : children) {
            String dirName = child.getName();
            if (!isAllDigits(dirName)) continue;
            int pid;
            try {
                pid = Integer.parseInt(dirName);
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (pid <= 0) continue;

            try {
                ProcEntry entry = readSingleProcDir(child, pid);
                if (entry != null) {
                    entries.add(entry);
                }
            } catch (Throwable ignored) {
            }
        }
        return entries;
    }

    public static void enrichFromProc(@NonNull File procDir, @NonNull ProcessItem item) {
        if (item.pid <= 0) return;
        File pidDir = new File(procDir, Integer.toString(item.pid));
        try {
            if (!pidDir.isDirectory()) return;
            StatusInfo status = readStatusFile(new File(pidDir, "status"));
            if (status == null) return;
            if (status.threadCount > 0) {
                item.threadCount = status.threadCount;
            }
            if (item.ppid < 0 && status.ppid >= 0) {
                item.ppid = status.ppid;
            }
            if (item.uid < 0 && status.uid >= 0) {
                item.uid = status.uid;
            }
            if (item.state.isEmpty() && !status.state.isEmpty()) {
                item.state = status.state;
            }
            if (item.rssKb <= 0L) {
                long rss = status.vmRssKb > 0L ? status.vmRssKb : readStatmRssKb(new File(pidDir, "statm"));
                if (rss > 0L) {
                    item.rssKb = rss;
                }
            }
            if (item.name.isEmpty()) {
                String cmdline = readCmdline(new File(pidDir, "cmdline"));
                if (!cmdline.isEmpty()) {
                    item.name = cmdline;
                } else if (!status.name.isEmpty()) {
                    item.name = status.name;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Nullable
    private static ProcEntry readSingleProcDir(@NonNull File pidDir, int pid) {
        String cmdline = readCmdline(new File(pidDir, "cmdline"));
        StatusInfo status = readStatusFile(new File(pidDir, "status"));
        if (status == null && cmdline.isEmpty()) return null;

        int ppid = status != null ? status.ppid : -1;
        int uid = status != null ? status.uid : -1;
        int threads = status != null ? status.threadCount : 1;
        String state = status != null ? status.state : "";
        String rawName = status != null ? status.name : "";

        // Skip kernel threads (kthreadd & children with empty cmdline)
        if (cmdline.isEmpty() && (pid == 2 || ppid == 2)) {
            return null;
        }
        String resolvedName = !cmdline.isEmpty() ? cmdline : rawName;
        if (resolvedName.isEmpty()) return null;
        if (resolvedName.startsWith("[") && resolvedName.endsWith("]")) {
            return null;
        }

        long rssKb = status != null ? status.vmRssKb : 0L;
        if (rssKb <= 0L) {
            rssKb = readStatmRssKb(new File(pidDir, "statm"));
        }

        return new ProcEntry(pid, ppid, uid, threads, rssKb, state, resolvedName);
    }

    @NonNull
    private static String readCmdline(@NonNull File file) {
        if (!file.isFile() || !file.canRead()) return "";
        byte[] buffer = new byte[1024];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (FileInputStream in = new FileInputStream(file)) {
            int read;
            int total = 0;
            while ((read = in.read(buffer)) != -1 && total < 4096) {
                out.write(buffer, 0, read);
                total += read;
            }
        } catch (IOException ignored) {
            return "";
        }
        byte[] bytes = out.toByteArray();
        if (bytes.length == 0) return "";
        int end = 0;
        while (end < bytes.length && bytes[end] != 0) {
            end++;
        }
        if (end == 0) return "";
        return new String(bytes, 0, end, StandardCharsets.UTF_8).trim();
    }

    @Nullable
    private static StatusInfo readStatusFile(@NonNull File file) {
        if (!file.isFile() || !file.canRead()) return null;
        StatusInfo info = new StatusInfo();
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("Name:")) {
                    info.name = line.substring(5).trim();
                } else if (line.startsWith("State:")) {
                    String raw = line.substring(6).trim();
                    if (!raw.isEmpty()) {
                        info.state = String.valueOf(raw.charAt(0)).toUpperCase(Locale.ROOT);
                    }
                } else if (line.startsWith("PPid:")) {
                    info.ppid = (int) parseFirstLong(line.substring(5));
                } else if (line.startsWith("Uid:")) {
                    info.uid = (int) parseFirstLong(line.substring(4));
                } else if (line.startsWith("Threads:")) {
                    info.threadCount = Math.max(1, (int) parseFirstLong(line.substring(8)));
                } else if (line.startsWith("VmRSS:")) {
                    info.vmRssKb = parseFirstLong(line.substring(6));
                }
            }
            return info;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long readStatmRssKb(@NonNull File file) {
        if (!file.isFile() || !file.canRead()) return 0L;
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line = reader.readLine();
            if (line == null) return 0L;
            String[] parts = line.trim().split("\\s+");
            if (parts.length < 2) return 0L;
            long pages = Long.parseLong(parts[1]);
            return Math.max(0L, pages * PAGE_SIZE_KB);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static long parseFirstLong(@NonNull String text) {
        Matcher m = NUMBER_PATTERN.matcher(text);
        if (!m.find()) return 0L;
        try {
            return Long.parseLong(m.group(1));
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static boolean isAllDigits(@NonNull String value) {
        if (value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static long resolvePageSizeKb() {
        try {
            long bytes = Os.sysconf(OsConstants._SC_PAGESIZE);
            if (bytes > 0L) {
                return Math.max(1L, bytes / 1024L);
            }
        } catch (Throwable ignored) {
        }
        return 4L;
    }

    private static final class StatusInfo {
        @NonNull
        String name = "";
        @NonNull
        String state = "";
        int ppid = -1;
        int uid = -1;
        int threadCount = 1;
        long vmRssKb = 0L;
    }
}
