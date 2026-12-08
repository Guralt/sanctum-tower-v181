package com.sanctum.tower.vpn.engine

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Log

class FuntouchAntiKillController(context: Context) {

    private val appContext = context.applicationContext
    private val lock = Any()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    companion object {
        private const val TAG = "FuntouchAntiKill"
        private const val WAKE_LOCK_TAG = "SanctumTower::MirageTunnelWakeLock"
        private const val WIFI_LOCK_TAG = "SanctumTower::MirageTunnelWifiLock"
    }

    fun acquireAll() = synchronized(lock) {
        acquireWakeLockLocked()
        acquireWifiLockLocked()
    }

    fun releaseAll() = synchronized(lock) {
        runCatching {
            val wl = wakeLock
            wakeLock = null
            if (wl != null && wl.isHeld) {
                wl.release()
            }
        }.onFailure { Log.w(TAG, "Failed releasing WakeLock: ${it.message}") }

        runCatching {
            val fl = wifiLock
            wifiLock = null
            if (fl != null && fl.isHeld) {
                fl.release()
            }
        }.onFailure { Log.w(TAG, "Failed releasing WifiLock: ${it.message}") }
    }

    private fun acquireWakeLockLocked() {
        val current = wakeLock
        if (current != null && current.isHeld) return
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
        }
        runCatching {
            wl.acquire()
            wakeLock = wl
        }.onFailure {
            Log.w(TAG, "Failed acquiring WakeLock: ${it.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireWifiLockLocked() {
        val current = wifiLock
        if (current != null && current.isHeld) return
        val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        val fl = wm.createWifiLock(mode, WIFI_LOCK_TAG).apply {
            setReferenceCounted(false)
        }
        runCatching {
            fl.acquire()
            wifiLock = fl
        }.onFailure {
            Log.w(TAG, "Failed acquiring WifiLock: ${it.message}")
        }
    }
}
