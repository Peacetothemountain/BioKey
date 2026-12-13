package com.android.BioKey.feature.tile

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.android.BioKey.R
import com.android.BioKey.core.BioKeyExecutors
import com.android.BioKey.core.security.FrontApp
import com.android.BioKey.feature.lock.ForegroundRules
import com.android.BioKey.feature.lock.UsageWatchService
import com.android.BioKey.feature.main.MainActivity
import java.util.concurrent.Executor

/**
 * Quick Settings "Lock this app": locks the app the shade was pulled down over, without opening
 * BioKey: the nearest an app lock gets to the launcher's own long-press "App lock". It only ever
 * adds a lock (or ends the app's session, if it's locked already), so like Re-lock now it needs no
 * authentication. Never for a home screen, BioKey itself, or the system's own screens.
 *
 * Over the phone's lock screen it never names the app: whoever holds the locked phone mustn't
 * learn what was last open.
 */
class LockThisAppTileService : TileService() {

    companion object {
        /** How long the tile stays lit after a tap, matching [LockAllTileService.FlashMillis]. */
        internal const val FlashMillis = 2_000L

        /** Where the app in front and its PackageManager metadata are resolved off the main thread. */
        private val lookups: Executor = BioKeyExecutors.housekeeping
    }

    private val main = Handler(Looper.getMainLooper())
    /** Generation counter for in-flight lookups and tap feedback so stale results never overwrite newer ones. */
    private var shown = 0
    /** Cached resting subtitle for the current shade session (never populated over the lock screen). */
    private var restingSubtitle: String? = null

    private val endFlash = Runnable {
        render(subtitle = if (isLocked) null else restingSubtitle, done = false)
    }

    override fun onStartListening() {
        super.onStartListening()
        main.removeCallbacks(endFlash)
        val showing = ++shown
        restingSubtitle = null
        render(subtitle = null)
        // Over the phone's lock screen it names no app: nothing to look up.
        if (!isLocked) {
            val app = applicationContext
            lookups.execute {
                val pkg = runCatching { UsageWatchService.appInFrontForTile(app) }.getOrNull()
                val label = pkg?.takeIf { canLock(app, it) }?.let { FrontApp.label(app, it) }
                main.post {
                    if (showing == shown && !isLocked) {
                        restingSubtitle = label
                        render(subtitle = label)
                    }
                }
            }
        }
    }

    override fun onStopListening() {
        shown++
        main.removeCallbacks(endFlash)
        super.onStopListening()
    }

    override fun onDestroy() {
        shown++
        main.removeCallbacks(endFlash)
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        // Over the locked keyguard, require device unlock before mutating vault locks.
        // Allocate the action generation inside performLock() (after unlockAndRun returns),
        // because keyguard unlock triggers onStopListening/onStartListening which bump [shown].
        if (isLocked) {
            unlockAndRun { performLock() }
        } else {
            performLock()
        }
    }

    /**
     * Resolves the foreground app, applies [FrontApp.lock], and formats its label off the main
     * thread (avoiding PackageManager and UsageStats IPCs on UI threads), then updates the tile
     * on the main thread and clears the active flash after [FlashMillis].
     */
    private fun performLock() {
        val action = ++shown
        main.removeCallbacks(endFlash)
        val app = applicationContext
        lookups.execute {
            val pkg = runCatching { UsageWatchService.appInFrontForTile(app) }.getOrNull()
            val outcome = FrontApp.lock(app, pkg) { ForegroundRules.isLauncher(app, it, isLocked = { false }) }
            val lockedLabel = (outcome as? FrontApp.Outcome.Locked)?.let { FrontApp.label(app, it.pkg) }
            main.post {
                if (action != shown) return@post
                if (outcome is FrontApp.Outcome.NotSetUp) {
                    openBioKey()
                    return@post
                }
                val named = !isLocked
                val subtitle = when (outcome) {
                    FrontApp.Outcome.NotSetUp -> return@post
                    FrontApp.Outcome.NothingToLock -> getString(R.string.lock_app_tile_nothing)
                    is FrontApp.Outcome.ProfileOff ->
                        if (named) getString(R.string.lock_app_tile_profile_off, outcome.profileName) else getString(R.string.lock_app_tile_not_locked)
                    is FrontApp.Outcome.Locked -> when {
                        !outcome.protecting -> getString(R.string.lock_app_tile_not_protecting)
                        outcome.paused -> getString(R.string.lock_app_tile_paused)
                        named -> getString(R.string.lock_app_tile_locked, lockedLabel ?: outcome.pkg)
                        else -> getString(R.string.lock_app_tile_locked_unnamed)
                    }
                }
                val done = outcome is FrontApp.Outcome.Locked
                render(subtitle = subtitle, done = done)
                main.removeCallbacks(endFlash)
                main.postDelayed(endFlash, FlashMillis)
            }
        }
    }

    /** Not set up: BioKey opens, to set it up (after the phone's own unlock, from the lock screen). */
    private fun openBioKey() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val start = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        }
        if (isLocked) unlockAndRun(start) else start()
    }

    /**
     * An action, not a switch: it rests inactive. Its subtitle says which app a tap locks
     * (never over the lock screen), or, after a tap, what happened ([done]: shown as active for
     * [FlashMillis] before resting inactive again).
     */
    private fun render(subtitle: String?, done: Boolean = false) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.lock_app_tile_label)
        tile.state = if (done) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = subtitle
        tile.updateTile()
    }

    /** Whether a tap could lock [pkg]: an app with a launcher icon, not BioKey or a home screen ([FrontApp.lock] decides). */
    private fun canLock(app: android.content.Context, pkg: String): Boolean =
        pkg != app.packageName &&
            app.packageManager.getLaunchIntentForPackage(pkg) != null &&
            !ForegroundRules.isLauncher(app, pkg, isLocked = { false })
}
