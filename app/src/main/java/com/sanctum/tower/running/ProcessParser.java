package com.sanctum.tower.running;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ProcessParser {

    private static final int MEMORY_BATCH_SIZE = 50;
    private static final Pattern ANDROID_UID_PATTERN = Pattern.compile("^u(\\d+)_a(\\d+)$");
    private static final Pattern ANDROID_ISOLATED_UID_PATTERN = Pattern.compile("^u(\\d+)_i(\\d+)$");
    private static final Pattern ANDROID_SYSTEM_USER_PATTERN = Pattern.compile("^u(\\d+)_(\\d+)$");

    private ProcessParser() {
    }

    public static final class ParseResult {
        @NonNull
        public final List<AppProcessItem> appGroups;
        public final int totalProcessCount;

        public ParseResult(@NonNull List<AppProcessItem> appGroups, int totalProcessCount) {
            this.appGroups = appGroups;
            this.totalProcessCount = totalProcessCount;
        }
    }

    @NonNull
    public static ParseResult parse(@NonNull ProcessBackend backend) {
        List<ProcessBackend.AppMeta> installedApps = backend.queryInstalledApps();
        Map<String, ProcessBackend.AppMeta> metaByPackage = new HashMap<>(installedApps.size());
        Map<Integer, List<ProcessBackend.AppMeta>> metaByUid = new HashMap<>();
        for (ProcessBackend.AppMeta meta : installedApps) {
            metaByPackage.put(meta.packageName, meta);
            List<ProcessBackend.AppMeta> list = metaByUid.get(meta.uid);
            if (list == null) {
                list = new ArrayList<>(2);
                metaByUid.put(meta.uid, list);
            }
            list.add(meta);
        }

        Map<Integer, ProcessItem> byPid = new LinkedHashMap<>();
        Map<Integer, String[]> pkgHintsByPid = new HashMap<>();

        List<ProcessBackend.FrameworkProcessRecord> fwRecords = backend.queryFrameworkProcesses();
        for (ProcessBackend.FrameworkProcessRecord fw : fwRecords) {
            if (fw.pid <= 0) continue;
            ProcessItem item = new ProcessItem(fw.pid, fw.processName);
            item.uid = fw.uid;
            item.importance = fw.importance;
            item.privileged = fw.privileged;
            if (fw.pkgList.length > 0) {
                pkgHintsByPid.put(fw.pid, fw.pkgList);
            }
            byPid.put(fw.pid, item);
        }

        String psOutput = backend.executePsCommand();
        if (psOutput != null && !psOutput.isEmpty()) {
            List<ProcessItem> psItems = parsePsOutput(psOutput);
            for (ProcessItem psItem : psItems) {
                mergeProcess(byPid, psItem);
            }
        }

        File procDir = new File("/proc");
        if (backend.shouldScanProcFs()) {
            if (byPid.isEmpty()) {
                List<ProcFs.ProcEntry> entries = ProcFs.parseProcDir(procDir);
                for (ProcFs.ProcEntry entry : entries) {
                    ProcessItem item = new ProcessItem(entry.pid, entry.name);
                    item.ppid = entry.ppid;
                    item.uid = entry.uid;
                    item.threadCount = entry.threadCount;
                    item.rssKb = entry.rssKb;
                    item.state = entry.state;
                    mergeProcess(byPid, item);
                }
            } else {
                for (ProcessItem item : byPid.values()) {
                    ProcFs.enrichFromProc(procDir, item);
                }
            }
        }

        if (!byPid.isEmpty()) {
            List<Integer> pids = new ArrayList<>(byPid.keySet());
            for (int start = 0; start < pids.size(); start += MEMORY_BATCH_SIZE) {
                int end = Math.min(start + MEMORY_BATCH_SIZE, pids.size());
                int[] chunk = new int[end - start];
                for (int i = 0; i < chunk.length; i++) {
                    chunk[i] = pids.get(start + i);
                }
                Map<Integer, Long> pssMap = backend.queryPssKbBatch(chunk);
                for (Map.Entry<Integer, Long> entry : pssMap.entrySet()) {
                    ProcessItem target = byPid.get(entry.getKey());
                    if (target != null && entry.getValue() != null && entry.getValue() > 0L) {
                        target.pssKb = entry.getValue();
                    }
                }
            }
        }

        Map<String, List<ProcessItem>> grouped = new LinkedHashMap<>();
        Map<String, ProcessBackend.AppMeta> resolvedMetaByGroup = new HashMap<>();

        for (ProcessItem item : byPid.values()) {
            String[] pkgHints = pkgHintsByPid.get(item.pid);
            ProcessBackend.AppMeta resolvedMeta = resolveAppMeta(item, pkgHints, metaByPackage, metaByUid);
            if (resolvedMeta != null) {
                item.packageName = resolvedMeta.packageName;
                if (item.uid < 0) {
                    item.uid = resolvedMeta.uid;
                }
                String groupKey = resolvedMeta.packageName;
                resolvedMetaByGroup.put(groupKey, resolvedMeta);
                addToGroup(grouped, groupKey, item);
            } else {
                String sanitized = sanitizeProcessTitle(item.name);
                String groupKey = "proc:" + Math.max(-1, item.uid) + ":" + sanitized;
                addToGroup(grouped, groupKey, item);
            }
        }

        List<AppProcessItem> appGroups = new ArrayList<>(grouped.size());
        for (Map.Entry<String, List<ProcessItem>> entry : grouped.entrySet()) {
            String groupKey = entry.getKey();
            List<ProcessItem> list = entry.getValue();
            ProcessBackend.AppMeta meta = resolvedMetaByGroup.get(groupKey);
            if (meta != null) {
                appGroups.add(new AppProcessItem(
                        groupKey,
                        meta.packageName,
                        meta.uid,
                        meta.label,
                        true,
                        meta.isSystemApp,
                        meta.isFrozen,
                        list
                ));
            } else {
                ProcessItem first = list.get(0);
                String display = sanitizeProcessTitle(first.name);
                appGroups.add(new AppProcessItem(
                        groupKey,
                        null,
                        first.uid,
                        display,
                        false,
                        true,
                        false,
                        list
                ));
            }
        }

        Collections.sort(appGroups, new Comparator<AppProcessItem>() {
            @Override
            public int compare(AppProcessItem a, AppProcessItem b) {
                int memCmp = Long.compare(b.getTotalEffectiveMemoryKb(), a.getTotalEffectiveMemoryKb());
                if (memCmp != 0) return memCmp;
                return a.appLabel.compareToIgnoreCase(b.appLabel);
            }
        });

        return new ParseResult(appGroups, byPid.size());
    }

    private static void addToGroup(
            @NonNull Map<String, List<ProcessItem>> grouped,
            @NonNull String groupKey,
            @NonNull ProcessItem item
    ) {
        List<ProcessItem> list = grouped.get(groupKey);
        if (list == null) {
            list = new ArrayList<>(2);
            grouped.put(groupKey, list);
        }
        list.add(item);
    }

    private static void mergeProcess(
            @NonNull Map<Integer, ProcessItem> byPid,
            @NonNull ProcessItem incoming
    ) {
        ProcessItem existing = byPid.get(incoming.pid);
        if (existing == null) {
            byPid.put(incoming.pid, incoming);
            return;
        }
        if (existing.ppid < 0 && incoming.ppid >= 0) existing.ppid = incoming.ppid;
        if (existing.uid < 0 && incoming.uid >= 0) existing.uid = incoming.uid;
        if (incoming.threadCount > existing.threadCount) existing.threadCount = incoming.threadCount;
        if (incoming.rssKb > existing.rssKb) existing.rssKb = incoming.rssKb;
        if (incoming.pssKb > existing.pssKb) existing.pssKb = incoming.pssKb;
        if (existing.state.isEmpty() && !incoming.state.isEmpty()) existing.state = incoming.state;
        if (existing.name.isEmpty() && !incoming.name.isEmpty()) existing.name = incoming.name;
        if (incoming.privileged) existing.privileged = true;
    }

    @Nullable
    private static ProcessBackend.AppMeta resolveAppMeta(
            @NonNull ProcessItem item,
            @Nullable String[] pkgHints,
            @NonNull Map<String, ProcessBackend.AppMeta> metaByPackage,
            @NonNull Map<Integer, List<ProcessBackend.AppMeta>> metaByUid
    ) {
        String baseName = extractPackageCandidate(item.name);
        if (baseName != null) {
            ProcessBackend.AppMeta exact = metaByPackage.get(baseName);
            if (exact != null) return exact;
        }
        if (pkgHints != null) {
            for (String hint : pkgHints) {
                ProcessBackend.AppMeta meta = metaByPackage.get(hint);
                if (meta != null) return meta;
            }
        }
        if (item.uid >= 10000) {
            List<ProcessBackend.AppMeta> uidMatches = metaByUid.get(item.uid);
            if (uidMatches != null && uidMatches.size() == 1) {
                return uidMatches.get(0);
            }
        }
        return null;
    }

    @Nullable
    private static String extractPackageCandidate(@NonNull String rawName) {
        String trimmed = rawName.trim();
        if (trimmed.isEmpty()) return null;
        int colonIdx = trimmed.indexOf(':');
        String candidate = colonIdx > 0 ? trimmed.substring(0, colonIdx) : trimmed;
        int spaceIdx = candidate.indexOf(' ');
        if (spaceIdx > 0) {
            candidate = candidate.substring(0, spaceIdx);
        }
        if (candidate.contains("/") || !candidate.contains(".")) {
            return null;
        }
        return candidate;
    }

    @NonNull
    private static String sanitizeProcessTitle(@NonNull String rawName) {
        String trimmed = rawName.trim();
        if (trimmed.isEmpty()) return "unknown";
        int spaceIdx = trimmed.indexOf(' ');
        String head = spaceIdx > 0 ? trimmed.substring(0, spaceIdx) : trimmed;
        if (head.startsWith("/")) {
            int slash = head.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < head.length()) {
                return head.substring(slash + 1);
            }
        }
        return head;
    }

    @NonNull
    public static List<ProcessItem> parsePsOutput(@Nullable String psOutput) {
        List<ProcessItem> results = new ArrayList<>();
        if (psOutput == null || psOutput.trim().isEmpty()) return results;

        String[] lines = psOutput.split("\\r?\\n");
        PsHeaderLayout header = null;

        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;

            if (header == null && looksLikeHeader(line)) {
                header = parseHeaderLayout(line);
                continue;
            }
            if (looksLikeHeader(line)) {
                header = parseHeaderLayout(line);
                continue;
            }

            ProcessItem parsed = header != null
                    ? parseWithHeader(line, header)
                    : parsePositional(line);
            if (parsed == null) continue;
            if (shouldSkipProcessName(parsed.name)) continue;
            results.add(parsed);
        }
        return results;
    }

    private static boolean looksLikeHeader(@NonNull String line) {
        String upper = line.toUpperCase(Locale.ROOT);
        return upper.contains("PID") && (upper.contains("NAME") || upper.contains("CMD") || upper.contains("COMMAND"));
    }

    @NonNull
    private static PsHeaderLayout parseHeaderLayout(@NonNull String headerLine) {
        String[] cols = headerLine.trim().split("\\s+");
        PsHeaderLayout layout = new PsHeaderLayout();
        layout.columnCount = cols.length;
        for (int i = 0; i < cols.length; i++) {
            String token = cols[i].toUpperCase(Locale.ROOT);
            switch (token) {
                case "PID":
                    layout.pidIdx = i;
                    break;
                case "PPID":
                    layout.ppidIdx = i;
                    break;
                case "UID":
                case "USER":
                    if (layout.uidIdx < 0 || "UID".equals(token)) {
                        layout.uidIdx = i;
                    }
                    break;
                case "RSS":
                case "RES":
                    layout.rssIdx = i;
                    break;
                case "S":
                case "STAT":
                case "STATE":
                    layout.stateIdx = i;
                    break;
                case "NAME":
                case "CMD":
                case "COMMAND":
                case "ARGS":
                    layout.cmdIdx = i;
                    break;
                default:
                    break;
            }
        }
        if (layout.cmdIdx < 0) {
            layout.cmdIdx = Math.max(0, cols.length - 1);
        }
        return layout;
    }

    @Nullable
    private static ProcessItem parseWithHeader(@NonNull String line, @NonNull PsHeaderLayout header) {
        if (header.pidIdx < 0 || header.cmdIdx < 0) {
            return parsePositional(line);
        }

        // Split into tokens preserving multi-word command at the end
        List<String> tokens = splitWhitespaceTokens(line, header.cmdIdx + 1);
        if (tokens.size() <= header.cmdIdx || tokens.size() <= header.pidIdx) {
            return parsePositional(line);
        }

        Integer pid = tryParseInt(tokens.get(header.pidIdx));
        if (pid == null || pid <= 0) {
            return null;
        }

        String cmd = tokens.get(header.cmdIdx).trim();
        if (cmd.isEmpty()) return null;

        ProcessItem item = new ProcessItem(pid, cmd);
        if (header.ppidIdx >= 0 && header.ppidIdx < tokens.size()) {
            Integer ppid = tryParseInt(tokens.get(header.ppidIdx));
            if (ppid != null) item.ppid = ppid;
        }
        if (header.uidIdx >= 0 && header.uidIdx < tokens.size()) {
            int uid = parseUidToken(tokens.get(header.uidIdx));
            if (uid >= 0) item.uid = uid;
        }
        if (header.rssIdx >= 0 && header.rssIdx < tokens.size()) {
            long rss = parseMemoryTokenKb(tokens.get(header.rssIdx));
            if (rss >= 0L) item.rssKb = rss;
        }
        if (header.stateIdx >= 0 && header.stateIdx < tokens.size()) {
            item.state = normalizeStateToken(tokens.get(header.stateIdx));
        }
        return item;
    }

    @Nullable
    private static ProcessItem parsePositional(@NonNull String line) {
        String[] parts = line.split("\\s+");
        if (parts.length < 3) return null;

        // Pattern A: `UID PID PPID ... CMD` or `USER PID PPID VSZ RSS WCHAN PC S NAME`
        Integer p0 = tryParseInt(parts[0]);
        Integer p1 = tryParseInt(parts[1]);

        if (p0 == null && p1 != null && p1 > 0) {
            // parts[0] is symbolic USER (e.g. u0_a123, root, system), parts[1] is PID
            int uid = parseUidToken(parts[0]);
            Integer ppid = tryParseInt(parts[2]);
            String cmd = parts[parts.length - 1];
            ProcessItem item = new ProcessItem(p1, cmd);
            item.uid = uid;
            if (ppid != null) item.ppid = ppid;
            if (parts.length >= 9) {
                long rss = parseMemoryTokenKb(parts[4]);
                if (rss >= 0L) item.rssKb = rss;
                item.state = normalizeStateToken(parts[parts.length - 2]);
            }
            return item;
        }

        if (p0 != null && p0 > 0) {
            // parts[0] is PID (e.g. `PID PPID UID RSS S NAME`)
            String cmd = parts[parts.length - 1];
            ProcessItem item = new ProcessItem(p0, cmd);
            if (p1 != null) item.ppid = p1;
            if (parts.length >= 6) {
                item.uid = parseUidToken(parts[2]);
                long rss = parseMemoryTokenKb(parts[3]);
                if (rss >= 0L) item.rssKb = rss;
                item.state = normalizeStateToken(parts[4]);
            }
            return item;
        }

        return null;
    }

    @NonNull
    private static List<String> splitWhitespaceTokens(@NonNull String line, int maxTokens) {
        List<String> out = new ArrayList<>(maxTokens);
        int len = line.length();
        int i = 0;
        while (i < len && out.size() < maxTokens - 1) {
            while (i < len && Character.isWhitespace(line.charAt(i))) i++;
            if (i >= len) break;
            int start = i;
            while (i < len && !Character.isWhitespace(line.charAt(i))) i++;
            out.add(line.substring(start, i));
        }
        while (i < len && Character.isWhitespace(line.charAt(i))) i++;
        if (i < len) {
            out.add(line.substring(i).trim());
        }
        return out;
    }

    private static boolean shouldSkipProcessName(@NonNull String name) {
        String trimmed = name.trim();
        if (trimmed.isEmpty()) return true;
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) return true;
        return "ps".equals(trimmed) || trimmed.startsWith("ps ");
    }

    @NonNull
    private static String normalizeStateToken(@NonNull String token) {
        String trimmed = token.trim();
        if (trimmed.isEmpty()) return "";
        return String.valueOf(trimmed.charAt(0)).toUpperCase(Locale.ROOT);
    }

    private static int parseUidToken(@NonNull String raw) {
        String token = raw.trim();
        if (token.isEmpty()) return -1;
        Integer numeric = tryParseInt(token);
        if (numeric != null && numeric >= 0) return numeric;

        Matcher appMatcher = ANDROID_UID_PATTERN.matcher(token);
        if (appMatcher.matches()) {
            try {
                int userId = Integer.parseInt(appMatcher.group(1));
                int appId = Integer.parseInt(appMatcher.group(2));
                return userId * 100000 + 10000 + appId;
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }

        Matcher isoMatcher = ANDROID_ISOLATED_UID_PATTERN.matcher(token);
        if (isoMatcher.matches()) {
            try {
                int userId = Integer.parseInt(isoMatcher.group(1));
                int isoId = Integer.parseInt(isoMatcher.group(2));
                return userId * 100000 + 99000 + isoId;
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }

        Matcher sysUserMatcher = ANDROID_SYSTEM_USER_PATTERN.matcher(token);
        if (sysUserMatcher.matches()) {
            try {
                int userId = Integer.parseInt(sysUserMatcher.group(1));
                int sysUid = Integer.parseInt(sysUserMatcher.group(2));
                return userId * 100000 + sysUid;
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }

        switch (token.toLowerCase(Locale.ROOT)) {
            case "root":
                return 0;
            case "system":
                return 1000;
            case "radio":
                return 1001;
            case "bluetooth":
                return 1002;
            case "graphics":
                return 1003;
            case "input":
                return 1004;
            case "audio":
                return 1005;
            case "camera":
                return 1006;
            case "log":
                return 1007;
            case "compass":
                return 1008;
            case "mount":
                return 1009;
            case "wifi":
                return 1010;
            case "media":
                return 1013;
            case "shell":
                return 2000;
            case "logd":
                return 1036;
            case "webview_zygote":
                return 1053;
            default:
                return -1;
        }
    }

    private static long parseMemoryTokenKb(@NonNull String raw) {
        String token = raw.trim().toUpperCase(Locale.ROOT);
        if (token.isEmpty()) return -1L;
        long multiplier = 1L;
        if (token.endsWith("K")) {
            token = token.substring(0, token.length() - 1);
        } else if (token.endsWith("M")) {
            multiplier = 1024L;
            token = token.substring(0, token.length() - 1);
        } else if (token.endsWith("G")) {
            multiplier = 1024L * 1024L;
            token = token.substring(0, token.length() - 1);
        }
        try {
            double val = Double.parseDouble(token);
            return (long) Math.max(0.0, val * multiplier);
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    @Nullable
    private static Integer tryParseInt(@NonNull String raw) {
        try {
            return Integer.valueOf(raw.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static final class PsHeaderLayout {
        int columnCount = 0;
        int pidIdx = -1;
        int ppidIdx = -1;
        int uidIdx = -1;
        int rssIdx = -1;
        int stateIdx = -1;
        int cmdIdx = -1;
    }
}
