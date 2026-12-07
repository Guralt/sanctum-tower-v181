package moe.shizuku.server;

import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import moe.shizuku.server.IShizukuApplication;
import moe.shizuku.server.IShizukuServiceConnection;

// UPSTREAM_PLACEHOLDER: Verify exact AIDL transaction IDs against Shizuku-Next 14.0.43-next
// (server API 13.6) at sync time so external Shizuku-API clients are 100% wire-compatible.
interface IRemoteProcess {
    ParcelFileDescriptor getOutputStream();
    ParcelFileDescriptor getInputStream();
    ParcelFileDescriptor getErrorStream();
    int waitFor();
    int exitValue();
    void destroy();
    boolean alive();
    boolean waitForTimeout(long timeout, String unit);
}
