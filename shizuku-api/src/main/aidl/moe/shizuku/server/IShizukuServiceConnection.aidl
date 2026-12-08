package moe.shizuku.server;

import android.os.IBinder;

interface IShizukuServiceConnection {
    oneway void connected(IBinder service);
    oneway void died();
}
