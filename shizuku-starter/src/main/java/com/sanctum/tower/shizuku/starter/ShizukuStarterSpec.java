package com.sanctum.tower.shizuku.starter;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

import androidx.annotation.NonNull;

import java.io.File;

/**
 * Builds shell / ADB invocation commands for the bundled {@code libshizuku.so} native starter.
 */
public final class ShizukuStarterSpec {

    public static final String STARTER_LIB_NAME = "libshizuku.so";
    public static final String SERVER_MAIN_CLASS = "com.sanctum.tower.shizuku.server.ShizukuServerMain";

    private ShizukuStarterSpec() {
    }

    @NonNull
    public static File resolveStarterBinary(@NonNull Context context) {
        return new File(context.getApplicationInfo().nativeLibraryDir, STARTER_LIB_NAME);
    }

    public static boolean isStarterPackaged(@NonNull Context context) {
        return resolveStarterBinary(context).exists();
    }

    private static long resolveAppVersionCode(@NonNull Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return pi.getLongVersionCode();
            }
            @SuppressWarnings("deprecation")
            long legacy = pi.versionCode;
            return legacy;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    @NonNull
    public static String buildAdbStartCommand(@NonNull Context context) {
        String apkPath = context.getApplicationInfo().sourceDir;
        long versionCode = resolveAppVersionCode(context);
        File starter = resolveStarterBinary(context);
        if (starter.exists()) {
            String verArg = versionCode > 0 ? " --version=" + versionCode : "";
            return "\"" + starter.getAbsolutePath() + "\" --apk=\"" + apkPath + "\"" + verArg;
        }
        String verProp = versionCode > 0 ? " -Dsanctum.server.version=" + versionCode : "";
        return "CLASSPATH=\"" + apkPath + "\" app_process" + verProp + " /system/bin " +
                "--nice-name=sanctum_shizuku_server " + SERVER_MAIN_CLASS;
    }
}
