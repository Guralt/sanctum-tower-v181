package moe.shizuku.server;

import android.os.Bundle;
import android.os.IBinder;
import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuApplication;
import moe.shizuku.server.IShizukuServiceConnection;

// UPSTREAM_PLACEHOLDER: Verify exact AIDL method signatures and transaction ordinals
// against Shizuku-Next 14.0.43-next (server API 13.6) at sync time.
interface IShizukuService {
    int getVersion() = 2;
    int getUid() = 3;
    int checkPermission(String permission) = 4;
    String getSELinuxContext() = 5;
    String getSystemProperty(String key, String defaultValue) = 6;
    void setSystemProperty(String key, String value) = 7;
    int addUserService(IShizukuServiceConnection conn, in Bundle args) = 8;
    int removeUserService(IShizukuServiceConnection conn, in Bundle args) = 9;
    IRemoteProcess newProcess(in String[] cmd, in String[] env, String dir) = 11;
    boolean isHidden() = 12;
    void dispatchPermissionConfirmationResult(int requestUid, int requestPid, int requestCode, in Bundle data) = 13;
    int getFlagsForUid(int uid, int mask) = 14;
    void updateFlagsForUid(int uid, int mask, int value) = 15;
    void attachApplication(IShizukuApplication application, in Bundle args) = 17;
    boolean checkSelfPermission() = 18;
    void requestPermission(int requestCode) = 19;
    boolean shouldShowRequestPermissionRationale() = 20;
    void exit() = 100;
}
