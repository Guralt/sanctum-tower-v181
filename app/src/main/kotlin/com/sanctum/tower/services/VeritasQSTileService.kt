package com.sanctum.tower.services

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.sanctum.tower.R
import com.sanctum.tower.terminal.VeritasTerminalService
import com.sanctum.tower.ui.terminal.TerminalActivity
import com.sanctum.tower.utils.HTarget

@RequiresApi(Build.VERSION_CODES.N)
class VeritasQSTileService : TileService() {

    override fun onTileAdded() {
        super.onTileAdded()
        updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, TerminalActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        }
        if (HTarget.U) {
            val pi = PendingIntent.getActivity(
                this,
                REQ_OPEN_VERITAS,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            @SuppressLint("StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val summary = VeritasTerminalService.activeSessionSummary()
        tile.icon = Icon.createWithResource(this, R.drawable.ic_baseline_terminal)
        tile.label = getString(R.string.terminal_tile_label)
        tile.state = if (summary != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (HTarget.Q) {
            tile.subtitle = if (summary != null) {
                resources.getQuantityString(
                    R.plurals.termux_notif_session_status,
                    summary.second,
                    summary.first,
                    summary.second
                )
            } else {
                null
            }
        }
        tile.updateTile()
    }

    companion object {
        private const val REQ_OPEN_VERITAS = 310

        fun requestTileUpdate(context: Context) {
            if (HTarget.N) {
                runCatching {
                    requestListeningState(
                        context,
                        ComponentName(context, VeritasQSTileService::class.java)
                    )
                }
            }
        }
    }
}
