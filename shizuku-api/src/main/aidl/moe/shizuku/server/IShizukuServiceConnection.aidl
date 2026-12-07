package moe.shizuku.server;

import android.os.IBinder;

// UPSTREAM_PLACEHOLDER: Verify exact AIDL method order and transaction codes against
// Shizuku-Next 14.0.43-next (server API 13.6) at sync time.
interface IShizukuServiceConnection {
    void connected(IBinder binder) = 1;
    void died() = 2;
}
