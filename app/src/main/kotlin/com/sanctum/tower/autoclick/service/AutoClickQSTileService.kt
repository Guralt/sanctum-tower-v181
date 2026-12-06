package com.sanctum.tower.autoclick.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.sanctum.tower.R
import com.sanctum.tower.autoclick.AutoClickLog
import com.sanctum.tower.autoclick.detection.AutoClickProjectionHolder
import com.sanctum.tower.autoclick.engine.SmartScenarioValidator
import com.sanctum.tower.autoclick.model.AutoClickScenario
import com.sanctum.tower.autoclick.model.EngineRunState
import com.sanctum.tower.autoclick.permissions.AutoClickPermissions
import com.sanctum.tower.autoclick.storage.AutoClickRepository
import com.sanctum.tower.ui.main.MainActivity
import com.sanctum.tower.utils.HTarget
import com.sanctum.tower.utils.HUI

@RequiresApi(Build.VERSION_CODES.N)
class AutoClickQSTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val status = AutoClickForegroundService.sharedStatusFlow.value
        AutoClickLog.d("qs tile tap serviceActive=${AutoClickForegroundService.isServiceActive} state=${status.state}")
        if (AutoClickForegroundService.isServiceActive && status.state != EngineRunState.IDLE) {
            AutoClickForegroundService.stopOverlay(this)
            refreshTile()
            return
        }

        val scenarios = AutoClickRepository.getAll(this)
        val lastId = AutoClickRepository.getLastScenarioId(this)
        val target = scenarios.firstOrNull { it.id == lastId } ?: scenarios.firstOrNull()
        if (target == null) {
            AutoClickLog.w("qs tile launch aborted: no saved scenarios")
            HUI.showToast(R.string.autoclick_qs_no_scenario)
            openApp()
            return
        }

        val perms = AutoClickPermissions.check(this)
        if (!perms.allRequiredGranted) {
            AutoClickLog.w("qs tile launch blocked: permissions missing for id=${target.id}")
            HUI.showToast(R.string.autoclick_perm_must_grant_first)
            openApp()
            return
        }

        if (target is AutoClickScenario.SmartScenario) {
            val validation = SmartScenarioValidator.validate(this, target)
            if (!validation.isValid) {
                HUI.showToast(validation.combinedErrorMessage(), isLengthLong = true)
                return
            }
        }

        if (target.requiresScreenCapture() && !AutoClickProjectionHolder.hasGrant()) {
            AutoClickProjectionActivity.requestProjection(this) { granted ->
                if (granted) {
                    AutoClickForegroundService.startOverlay(this, target.id, autoStart = true)
                    refreshTile()
                }
            }
        } else {
            AutoClickForegroundService.startOverlay(this, target.id, autoStart = true)
            refreshTile()
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val status = AutoClickForegroundService.sharedStatusFlow.value
        val active = AutoClickForegroundService.isServiceActive && status.state != EngineRunState.IDLE
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (active && status.scenarioName.isNotBlank()) {
            status.scenarioName
        } else {
            getString(R.string.autoclick_qs_tile_label)
        }
        if (HTarget.Q) {
            tile.subtitle = when {
                status.state == EngineRunState.RUNNING -> getString(
                    R.string.autoclick_overlay_running,
                    status.cycleCount
                )
                status.state == EngineRunState.PAUSED -> getString(R.string.autoclick_overlay_paused)
                active -> getString(R.string.autoclick_overlay_ready)
                else -> null
            }
        }
        tile.updateTile()
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (HTarget.U) {
            val pi = PendingIntent.getActivity(
                this,
                21,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
