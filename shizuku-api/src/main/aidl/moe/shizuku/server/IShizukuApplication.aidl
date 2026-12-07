package moe.shizuku.server;

import android.os.Bundle;
import android.os.IBinder;

// UPSTREAM_PLACEHOLDER: Verify exact AIDL method order and transaction codes against
// Shizuku-Next 14.0.43-next (server API 13.6) at sync time so external 3P clients
// using upstream Shizuku API binaries remain wire-compatible.
interface IShizukuApplication {
    void bindApplication(in Bundle data) = 1;
    void dispatchRequestPermissionResult(int requestCode, in Bundle data) = 2;
    void showPermissionConfirmation(int requestUid, int requestPid, String requestPackageName, int requestCode) = 3;
}
