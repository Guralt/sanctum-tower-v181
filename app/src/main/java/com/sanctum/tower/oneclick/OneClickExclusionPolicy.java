package com.sanctum.tower.oneclick;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class OneClickExclusionPolicy {

    private static final Set<String> CRITICAL_SYSTEM_PACKAGES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android",
                    "com.android.systemui",
                    "com.android.settings",
                    "com.android.phone",
                    "com.android.providers.settings",
                    "com.android.providers.telephony",
                    "com.android.providers.contacts",
                    "com.android.providers.media",
                    "com.android.providers.media.module",
                    "com.android.server.telecom",
                    "com.android.shell",
                    "com.android.keychain",
                    "com.android.packageinstaller",
                    "com.google.android.packageinstaller",
                    "com.android.permissioncontroller",
                    "com.google.android.permissioncontroller",
                    "com.android.externalstorage",
                    "com.android.documentsui",
                    "com.google.android.documentsui",
                    "com.android.webview",
                    "com.google.android.webview",
                    "com.android.launcher",
                    "com.android.launcher3",
                    "com.google.android.apps.nexuslauncher",
                    "com.android.inputmethod.latin",
                    "com.android.se",
                    "com.android.nfc",
                    "com.android.bluetooth",
                    "com.android.networkstack",
                    "com.google.android.networkstack",
                    "com.android.captiveportallogin",
                    "com.android.cellbroadcastreceiver",
                    "com.google.android.cellbroadcastreceiver",
                    "com.android.emergency",
                    "com.android.vending",
                    "com.google.android.gms",
                    "com.google.android.gsf",
                    "moe.shizuku.privileged.api",
                    "com.rosan.dhizuku",
                    "com.oasisfeng.island",
                    "com.oasisfeng.island.fdroid"
            ))
    );

    private OneClickExclusionPolicy() {
    }

    public static boolean isCriticalPackage(
            @NonNull String packageName,
            @Nullable Set<String> dynamicProtectedPackages
    ) {
        if (CRITICAL_SYSTEM_PACKAGES.contains(packageName)) {
            return true;
        }
        return dynamicProtectedPackages != null && dynamicProtectedPackages.contains(packageName);
    }

    @NonNull
    public static OneClickPlan buildPlan(
            @NonNull OneClickMacroType macroType,
            @NonNull List<OneClickCandidate> allApps,
            @Nullable Set<String> whitelistPackages,
            @Nullable Set<String> foregroundPackages,
            @Nullable Set<String> dynamicProtectedPackages,
            @NonNull String selfPackageName,
            boolean includeSystemApps
    ) {
        List<OneClickCandidate> targets = new ArrayList<>();
        int whitelistSkipped = 0;
        int criticalSkipped = 0;
        int foregroundSkipped = 0;
        int systemSkipped = 0;
        int selfSkipped = 0;
        int alreadyDoneSkipped = 0;

        for (OneClickCandidate app : allApps) {
            if (app.isUninstalled()) {
                alreadyDoneSkipped++;
                continue;
            }
            String pkg = app.getPackageName();
            if (selfPackageName.equals(pkg)) {
                selfSkipped++;
                continue;
            }

            boolean isWhitelisted = whitelistPackages != null && whitelistPackages.contains(pkg);
            boolean isForeground = foregroundPackages != null && foregroundPackages.contains(pkg);
            boolean isCritical = app.isPersistent() || isCriticalPackage(pkg, dynamicProtectedPackages);

            switch (macroType) {
                case TRIM_CACHES:
                    if (!includeSystemApps && app.isSystemApp()) {
                        systemSkipped++;
                        continue;
                    }
                    targets.add(app);
                    break;

                case FREEZE_NON_WHITELISTED:
                    if (!includeSystemApps && app.isSystemApp()) {
                        systemSkipped++;
                        continue;
                    }
                    if (app.isFrozen()) {
                        alreadyDoneSkipped++;
                        continue;
                    }
                    if (isWhitelisted) {
                        whitelistSkipped++;
                        continue;
                    }
                    if (isCritical) {
                        criticalSkipped++;
                        continue;
                    }
                    if (isForeground) {
                        foregroundSkipped++;
                        continue;
                    }
                    targets.add(app);
                    break;

                case FORCE_STOP_BACKGROUND:
                    if (app.isSystemApp() || app.isPersistent()) {
                        systemSkipped++;
                        continue;
                    }
                    if (app.isStopped()) {
                        alreadyDoneSkipped++;
                        continue;
                    }
                    if (isWhitelisted) {
                        whitelistSkipped++;
                        continue;
                    }
                    if (isCritical) {
                        criticalSkipped++;
                        continue;
                    }
                    if (isForeground) {
                        foregroundSkipped++;
                        continue;
                    }
                    targets.add(app);
                    break;
            }
        }

        return new OneClickPlan(
                macroType,
                targets,
                whitelistSkipped,
                criticalSkipped,
                foregroundSkipped,
                systemSkipped,
                selfSkipped,
                alreadyDoneSkipped
        );
    }
}
