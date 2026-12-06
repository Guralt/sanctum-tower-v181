package com.sanctum.tower.rules;

import android.content.Context;

import androidx.annotation.NonNull;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Atomic offline TSV persistence for per-package component rules under {@code filesDir/rules/}.
 */
public final class RulesRepository {

    private static final String DIR_RULES = "rules";
    private static final String EXT_TSV = ".tsv";

    private RulesRepository() {
    }

    @NonNull
    private static File getUserRulesDir(@NonNull Context context, int userId) {
        return new File(new File(context.getFilesDir(), DIR_RULES), "u" + userId);
    }

    @NonNull
    private static File getPackageRuleFile(@NonNull Context context, int userId, @NonNull String packageName) {
        if (!ComponentUtils.isValidPackageName(packageName)) {
            throw new IllegalArgumentException("Invalid package name: " + packageName);
        }
        return new File(getUserRulesDir(context, userId), packageName + EXT_TSV);
    }

    @NonNull
    public static List<ComponentRule> loadRules(
            @NonNull Context context,
            int userId,
            @NonNull String packageName
    ) {
        if (!ComponentUtils.isValidPackageName(packageName)) {
            return Collections.emptyList();
        }
        File file = getPackageRuleFile(context, userId, packageName);
        if (!file.exists() || !file.isFile()) {
            return Collections.emptyList();
        }
        List<ComponentRule> result = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String[] parts = trimmed.split("\t");
                if (parts.length < 3) {
                    continue;
                }
                String compName = parts[0].trim();
                ComponentRule.Type type = ComponentRule.parseType(parts[1]);
                String status = parts[2].trim();
                if (type != null
                        && ComponentUtils.isValidComponentName(compName)
                        && ComponentRule.isValidStatus(status)
                        && !ComponentRule.COMPONENT_TO_BE_UNBLOCKED.equals(status)) {
                    result.add(new ComponentRule(packageName, compName, type, status));
                }
            }
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
        return result;
    }

    public static synchronized void saveRules(
            @NonNull Context context,
            int userId,
            @NonNull String packageName,
            @NonNull List<ComponentRule> rules
    ) {
        if (!ComponentUtils.isValidPackageName(packageName)) {
            return;
        }
        List<ComponentRule> persistable = new ArrayList<>();
        for (ComponentRule rule : rules) {
            if (!ComponentRule.COMPONENT_TO_BE_UNBLOCKED.equals(rule.getRuleStatus())) {
                persistable.add(rule);
            }
        }
        File file = getPackageRuleFile(context, userId, packageName);
        if (persistable.isEmpty()) {
            if (file.exists()) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
            return;
        }
        File dir = getUserRulesDir(context, userId);
        if (!dir.exists() && !dir.mkdirs()) {
            return;
        }
        File tmpFile = new File(dir, packageName + EXT_TSV + ".tmp");
        try (BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(tmpFile, false), StandardCharsets.UTF_8))) {
            for (ComponentRule rule : persistable) {
                writer.write(rule.name);
                writer.write('\t');
                writer.write(rule.type.name());
                writer.write('\t');
                writer.write(rule.getRuleStatus());
                writer.newLine();
            }
            writer.flush();
        } catch (Throwable ignored) {
            //noinspection ResultOfMethodCallIgnored
            tmpFile.delete();
            return;
        }
        if (!tmpFile.renameTo(file)) {
            if (file.exists()) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
            if (!tmpFile.renameTo(file)) {
                //noinspection ResultOfMethodCallIgnored
                tmpFile.delete();
            }
        }
    }

    public static synchronized void deleteRules(
            @NonNull Context context,
            int userId,
            @NonNull String packageName
    ) {
        if (!ComponentUtils.isValidPackageName(packageName)) {
            return;
        }
        File file = getPackageRuleFile(context, userId, packageName);
        if (file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    @NonNull
    public static List<String> listPackagesWithRules(@NonNull Context context, int userId) {
        File dir = getUserRulesDir(context, userId);
        if (!dir.exists() || !dir.isDirectory()) {
            return Collections.emptyList();
        }
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) {
            return Collections.emptyList();
        }
        List<String> packages = new ArrayList<>();
        for (File file : files) {
            String name = file.getName();
            if (file.isFile() && name.endsWith(EXT_TSV)) {
                String pkg = name.substring(0, name.length() - EXT_TSV.length());
                if (ComponentUtils.isValidPackageName(pkg) && !pkg.equals(context.getPackageName())) {
                    packages.add(pkg);
                }
            }
        }
        Collections.sort(packages);
        return packages;
    }
}
