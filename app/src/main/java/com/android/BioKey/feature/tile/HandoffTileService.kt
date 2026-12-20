package com.android.BioKey.feature.tile

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.android.BioKey.R
import com.android.BioKey.core.BioKeyExecutors
import com.android.BioKey.core.FeatureLinks
import com.android.BioKey.core.security.HandoffMode
import com.android.BioKey.core.security.ProtectionEngine
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.feature.lock.AppInfoCache
import com.android.BioKey.feature.lock.UsageWatchService
import com.android.BioKey.feature.main.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Quick Settings "Hand-off mode" tile:
 * - Tapping while inactive immediately enters [HandoffMode] keeping only the foreground app open
 *   (no authentication required since it only tightens protection).
 * - Tapping while active opens BioKey behind owner authentication so the guest cannot end it.
 */
class HandoffTileService : TileService() {

    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = CoroutineScope(Dispatchers.Main.immediate).launch {
            HandoffMode.state.collect { render(it) }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onDestroy() {
        listening?.cancel()
        listening = null
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        val vault = SecurityVault.getInstance(this)
        if (!vault.isSetupCompleted() || !ProtectionEngine.isProtecting(this)) {
            openApp(Intent(this, MainActivity::class.java))
            return
        }
        if (HandoffMode.isActive) {
            openApp(FeatureLinks.openMainScreen(this).apply { action = HandoffMode.ACTION_END_HANDOFF })
            return
        }
        val app = applicationContext
        val deviceLocked = isLocked
        BioKeyExecutors.housekeeping.execute {
            val front = if (deviceLocked) {
                null
            } else {
                UsageWatchService.appInFrontForTile(app)
                    ?.takeIf { pkg ->
                        pkg != app.packageName &&
                            !com.android.BioKey.feature.lock.ForegroundRules.isLauncher(app, pkg) &&
                            (!vault.isAppLocked(pkg) || com.android.BioKey.core.security.LockStateTracker.isAppUnlocked(pkg, vault.getTimeoutMode(pkg)))
                    }
            }
            val label = front?.let { AppInfoCache.quickLabel(app, it) }
            HandoffMode.enter(app, allowedPackage = front, allowedLabel = label)
        }
    }

    private fun render(state: HandoffMode.State) {
        val tile = qsTile ?: return
        val vault = SecurityVault.getInstance(this)
        val ready = vault.isSetupCompleted() && ProtectionEngine.isProtecting(this)
        tile.state = when {
            !ready -> Tile.STATE_UNAVAILABLE
            state.active -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = getString(R.string.handoff_tile_label)
        tile.subtitle = when {
            isLocked -> null
            !ready -> getString(R.string.home_off_short)
            state.active -> getString(R.string.handoff_tile_on)
            else -> getString(R.string.handoff_tile_off)
        }
        tile.updateTile()
    }

    private fun openApp(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val start = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(this, 4105, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        }
        if (isLocked) unlockAndRun(start) else start()
    }
}
