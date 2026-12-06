package com.sanctum.tower.permission;

import android.app.AppOpsManager;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reflection and fallback bridge over Android framework {@link AppOpsManager} hidden APIs,
 * mirroring AppManager's AppOpsManagerCompat pattern for {@code com.sanctum.tower}.
 */
public final class AppOpsCompat {

    public static final int OP_NONE = -1;

    private static final Map<String, Integer> FALLBACK_PERMISSION_OP_MAP;

    static {
        Map<String, Integer> map = new HashMap<>();
        map.put("android.permission.SYSTEM_ALERT_WINDOW", 24);
        map.put("android.permission.WRITE_SETTINGS", 23);
        map.put("android.permission.PACKAGE_USAGE_STATS", 43);
        map.put("android.permission.REQUEST_INSTALL_PACKAGES", 66);
        map.put("android.permission.CHANGE_WIFI_STATE", 71);
        map.put("android.permission.REQUEST_DELETE_PACKAGES", 72);
        map.put("android.permission.ACCESS_MEDIA_LOCATION", 90);
        map.put("android.permission.QUERY_ALL_PACKAGES", 91);
        map.put("android.permission.MANAGE_EXTERNAL_STORAGE", 92);
        map.put("android.permission.INTERACT_ACROSS_PROFILES", 93);
        map.put("android.permission.LOADER_USAGE_STATS", 95);
        map.put("android.permission.SCHEDULE_EXACT_ALARM", 107);
        map.put("android.permission.MANAGE_MEDIA", 110);
        map.put("android.permission.USE_FULL_SCREEN_INTENT", 133);
        map.put("android.permission.MEDIA_ROUTING_CONTROL", 138);
        map.put("android.permission.RECEIVE_SENSITIVE_NOTIFICATIONS", 146);
        FALLBACK_PERMISSION_OP_MAP = Collections.unmodifiableMap(map);
    }

    private AppOpsCompat() {
    }

    /**
     * Maps an Android permission name (e.g. {@code android.permission.SYSTEM_ALERT_WINDOW})
     * to its framework AppOp code, or {@link #OP_NONE} if no AppOp backs that permission.
     */
    public static int permissionToOpCode(@Nullable String permission) {
        if (permission == null || permission.isEmpty()) {
            return OP_NONE;
        }
        try {
            Object result;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                result = HiddenApiBypass.invoke(
                        AppOpsManager.class, null, "permissionToOpCode", permission
                );
            } else {
                Method method = AppOpsManager.class.getMethod("permissionToOpCode", String.class);
                result = method.invoke(null, permission);
            }
            if (result instanceof Integer && (Integer) result >= 0) {
                return (Integer) result;
            }
        } catch (Throwable ignored) {
        }

        try {
            String opStr = AppOpsManager.permissionToOp(permission);
            if (opStr != null && !opStr.isEmpty()) {
                int code = strOpToOp(opStr);
                if (code >= 0) {
                    return code;
                }
            }
        } catch (Throwable ignored) {
        }

        Integer fallback = FALLBACK_PERMISSION_OP_MAP.get(permission);
        return fallback != null ? fallback : OP_NONE;
    }

    public static int strOpToOp(@Nullable String opStr) {
        if (opStr == null || opStr.isEmpty()) {
            return OP_NONE;
        }
        try {
            Object result;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                result = HiddenApiBypass.invoke(AppOpsManager.class, null, "strOpToOp", opStr);
            } else {
                Method method = AppOpsManager.class.getMethod("strOpToOp", String.class);
                result = method.invoke(null, opStr);
            }
            if (result instanceof Integer && (Integer) result >= 0) {
                return (Integer) result;
            }
        } catch (Throwable ignored) {
        }
        return OP_NONE;
    }

    public static int opToSwitch(int opCode) {
        if (opCode < 0) {
            return OP_NONE;
        }
        try {
            Object result;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                result = HiddenApiBypass.invoke(AppOpsManager.class, null, "opToSwitch", opCode);
            } else {
                Method method = AppOpsManager.class.getMethod("opToSwitch", int.class);
                result = method.invoke(null, opCode);
            }
            if (result instanceof Integer && (Integer) result >= 0) {
                return (Integer) result;
            }
        } catch (Throwable ignored) {
        }
        return opCode;
    }

    public static int opToDefaultMode(int opCode) {
        if (opCode < 0) {
            return AppOpsManager.MODE_DEFAULT;
        }
        try {
            Object result;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                result = HiddenApiBypass.invoke(AppOpsManager.class, null, "opToDefaultMode", opCode);
            } else {
                Method method = AppOpsManager.class.getMethod("opToDefaultMode", int.class);
                result = method.invoke(null, opCode);
            }
            if (result instanceof Integer) {
                return (Integer) result;
            }
        } catch (Throwable ignored) {
        }
        return AppOpsManager.MODE_DEFAULT;
    }

    public static boolean isOpDefaultAllowed(int opCode) {
        return opToDefaultMode(opCode) == AppOpsManager.MODE_ALLOWED;
    }

    private static final Map<Integer, String> FALLBACK_OP_PERMISSION_MAP;

    static {
        Map<Integer, String> opPerm = new HashMap<>();
        opPerm.put(0, "android.permission.ACCESS_COARSE_LOCATION");
        opPerm.put(1, "android.permission.ACCESS_FINE_LOCATION");
        opPerm.put(2, "android.permission.ACCESS_FINE_LOCATION");
        opPerm.put(3, "android.permission.VIBRATE");
        opPerm.put(4, "android.permission.READ_CONTACTS");
        opPerm.put(5, "android.permission.WRITE_CONTACTS");
        opPerm.put(6, "android.permission.READ_CALL_LOG");
        opPerm.put(7, "android.permission.WRITE_CALL_LOG");
        opPerm.put(8, "android.permission.READ_CALENDAR");
        opPerm.put(9, "android.permission.WRITE_CALENDAR");
        opPerm.put(10, "android.permission.ACCESS_WIFI_STATE");
        opPerm.put(11, "android.permission.POST_NOTIFICATIONS");
        opPerm.put(12, "android.permission.ACCESS_COARSE_LOCATION");
        opPerm.put(13, "android.permission.CALL_PHONE");
        opPerm.put(14, "android.permission.READ_SMS");
        opPerm.put(16, "android.permission.RECEIVE_SMS");
        opPerm.put(17, "android.permission.RECEIVE_EMERGENCY_BROADCAST");
        opPerm.put(18, "android.permission.RECEIVE_MMS");
        opPerm.put(19, "android.permission.RECEIVE_WAP_PUSH");
        opPerm.put(20, "android.permission.SEND_SMS");
        opPerm.put(23, "android.permission.WRITE_SETTINGS");
        opPerm.put(24, "android.permission.SYSTEM_ALERT_WINDOW");
        opPerm.put(26, "android.permission.CAMERA");
        opPerm.put(27, "android.permission.RECORD_AUDIO");
        opPerm.put(40, "android.permission.WAKE_LOCK");
        opPerm.put(41, "android.permission.ACCESS_FINE_LOCATION");
        opPerm.put(42, "android.permission.ACCESS_FINE_LOCATION");
        opPerm.put(43, "android.permission.PACKAGE_USAGE_STATS");
        opPerm.put(51, "android.permission.READ_PHONE_STATE");
        opPerm.put(52, "com.android.voicemail.permission.ADD_VOICEMAIL");
        opPerm.put(53, "android.permission.USE_SIP");
        opPerm.put(54, "android.permission.PROCESS_OUTGOING_CALLS");
        opPerm.put(55, "android.permission.USE_FINGERPRINT");
        opPerm.put(56, "android.permission.BODY_SENSORS");
        opPerm.put(59, "android.permission.READ_EXTERNAL_STORAGE");
        opPerm.put(60, "android.permission.WRITE_EXTERNAL_STORAGE");
        opPerm.put(62, "android.permission.GET_ACCOUNTS");
        opPerm.put(65, "android.permission.READ_PHONE_NUMBERS");
        opPerm.put(66, "android.permission.REQUEST_INSTALL_PACKAGES");
        opPerm.put(69, "android.permission.ANSWER_PHONE_CALLS");
        opPerm.put(71, "android.permission.CHANGE_WIFI_STATE");
        opPerm.put(72, "android.permission.REQUEST_DELETE_PACKAGES");
        opPerm.put(74, "android.permission.ACCEPT_HANDOVER");
        opPerm.put(76, "android.permission.FOREGROUND_SERVICE");
        opPerm.put(77, "android.permission.BLUETOOTH_SCAN");
        opPerm.put(78, "android.permission.USE_BIOMETRIC");
        opPerm.put(79, "android.permission.ACTIVITY_RECOGNITION");
        opPerm.put(81, "android.permission.READ_MEDIA_AUDIO");
        opPerm.put(83, "android.permission.READ_MEDIA_VIDEO");
        opPerm.put(85, "android.permission.READ_MEDIA_IMAGES");
        opPerm.put(90, "android.permission.ACCESS_MEDIA_LOCATION");
        opPerm.put(91, "android.permission.QUERY_ALL_PACKAGES");
        opPerm.put(92, "android.permission.MANAGE_EXTERNAL_STORAGE");
        opPerm.put(93, "android.permission.INTERACT_ACROSS_PROFILES");
        opPerm.put(95, "android.permission.LOADER_USAGE_STATS");
        opPerm.put(107, "android.permission.SCHEDULE_EXACT_ALARM");
        opPerm.put(110, "android.permission.MANAGE_MEDIA");
        opPerm.put(111, "android.permission.BLUETOOTH_CONNECT");
        opPerm.put(112, "android.permission.UWB_RANGING");
        opPerm.put(114, "android.permission.BLUETOOTH_ADVERTISE");
        opPerm.put(116, "android.permission.NEARBY_WIFI_DEVICES");
        opPerm.put(123, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED");
        opPerm.put(133, "android.permission.USE_FULL_SCREEN_INTENT");
        opPerm.put(138, "android.permission.MEDIA_ROUTING_CONTROL");
        opPerm.put(146, "android.permission.RECEIVE_SENSITIVE_NOTIFICATIONS");
        FALLBACK_OP_PERMISSION_MAP = Collections.unmodifiableMap(opPerm);
    }

    @Nullable
    public static String opToPermission(int opCode) {
        if (opCode < 0) {
            return null;
        }
        try {
            Object result;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                result = HiddenApiBypass.invoke(AppOpsManager.class, null, "opToPermission", opCode);
            } else {
                Method method = AppOpsManager.class.getMethod("opToPermission", int.class);
                result = method.invoke(null, opCode);
            }
            if (result instanceof String && !((String) result).isEmpty()) {
                return (String) result;
            }
        } catch (Throwable ignored) {
        }
        return FALLBACK_OP_PERMISSION_MAP.get(opCode);
    }

    @Nullable
    public static String opToName(int opCode) {
        if (opCode < 0) {
            return null;
        }
        try {
            Object result;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                result = HiddenApiBypass.invoke(AppOpsManager.class, null, "opToName", opCode);
            } else {
                Method method = AppOpsManager.class.getMethod("opToName", int.class);
                result = method.invoke(null, opCode);
            }
            if (result instanceof String && !((String) result).isEmpty()) {
                return (String) result;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Nullable
    public static String opToPublicName(int opCode) {
        if (opCode < 0) {
            return null;
        }
        try {
            Object result;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                result = HiddenApiBypass.invoke(AppOpsManager.class, null, "opToPublicName", opCode);
            } else {
                Method method = AppOpsManager.class.getMethod("opToPublicName", int.class);
                result = method.invoke(null, opCode);
            }
            if (result instanceof String && !((String) result).isEmpty()) {
                return (String) result;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @Nullable
    public static List<?> getOpsForPackage(
            @NonNull AppOpsManager appOpsManager,
            int uid,
            @NonNull String packageName
    ) {
        try {
            Object raw;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Method target = null;
                for (Object executable : HiddenApiBypass.getDeclaredMethods(appOpsManager.getClass())) {
                    if (executable instanceof Method) {
                        Method candidate = (Method) executable;
                        if ("getOpsForPackage".equals(candidate.getName()) && candidate.getParameterCount() == 3) {
                            target = candidate;
                            break;
                        }
                    }
                }
                if (target == null) {
                    return null;
                }
                target.setAccessible(true);
                raw = target.invoke(appOpsManager, uid, packageName, null);
            } else {
                Method method = appOpsManager.getClass().getMethod(
                        "getOpsForPackage", int.class, String.class, int[].class
                );
                raw = method.invoke(appOpsManager, uid, packageName, null);
            }
            return raw instanceof List<?> ? (List<?>) raw : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
