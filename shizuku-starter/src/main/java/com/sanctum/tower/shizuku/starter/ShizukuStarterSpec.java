package com.sanctum.tower.shizuku.starter;

import android.content.Context;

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

    @NonNull
    public static String buildAdbStartCommand(@NonNull Context context) {
        String apkPath = context.getApplicationInfo().sourceDir;
        File starter = resolveStarterBinary(context);
        if (starter.exists()) {
            return "\"" + starter.getAbsolutePath() + "\" --apk=\"" + apkPath + "\"";
        }
        return "CLASSPATH=\"" + apkPath + "\" app_process /system/bin " +
                "--nice-name=sanctum_shizuku_server " + SERVER_MAIN_CLASS;
    }
}
