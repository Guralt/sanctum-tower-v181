package com.sanctum.tower.shield

import android.content.Context
import android.content.Intent
import android.provider.Settings

data class PrivateDnsInfo(
    val mode: String,
    val specifier: String?,
    val isStrictHostname: Boolean
) {
    val displayMode: String
        get() = when (mode) {
            "off" -> "Off"
            "opportunistic" -> "Automatic"
            "hostname" -> if (!specifier.isNullOrBlank()) "Strict ($specifier)" else "Strict"
            else -> "Automatic (default)"
        }
}

object PrivateDnsHelper {

    fun getInfo(context: Context): PrivateDnsInfo {
        val cr = context.contentResolver
        val mode = runCatching {
            Settings.Global.getString(cr, "private_dns_mode")
        }.getOrNull()?.trim()?.lowercase() ?: "opportunistic"

        val specifier = runCatching {
            Settings.Global.getString(cr, "private_dns_specifier")
        }.getOrNull()?.trim()

        return PrivateDnsInfo(
            mode = mode,
            specifier = specifier,
            isStrictHostname = mode == "hostname"
        )
    }

    fun openPrivateDnsSettings(context: Context) {
        val intents = listOf(
            Intent("android.settings.NETWORK_PROVIDER_SETTINGS"),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
    }
}
