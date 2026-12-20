package com.android.BioKey.feature.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.android.BioKey.R
import com.android.BioKey.core.BioKeyExecutors
import com.android.BioKey.core.bestEffort
import com.android.BioKey.core.security.HandoffMode
import com.android.BioKey.core.security.LockAllNow
import com.android.BioKey.core.security.LockStateTracker
import com.android.BioKey.core.security.ProtectionEngine
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.feature.main.MainActivity

/**
 * Material You home-screen widget showing live BioKey protection status, count of currently
 * unlocked apps (without naming any app), and one-tap re-lock.
 */
class BioKeyWidgetProvider : AppWidgetProvider() {

    data class DisplayState(val status: String, val detail: String)

    companion object {
        internal const val ACTION_WIDGET_RELOCK = "com.android.BioKey.action.WIDGET_RELOCK"

        /** Pure view-state snapshot for rendering and unit tests (never includes app names). */
        fun displayState(context: Context): DisplayState {
            val vault = SecurityVault.getInstance(context)
            val protecting = vault.isSetupCompleted() && ProtectionEngine.isProtecting(context)
            val handoff = HandoffMode.isActive
            val paused = protecting && !vault.isProtectionActive()
            val status = when {
                handoff -> context.getString(R.string.widget_status_handoff)
                !protecting -> context.getString(R.string.widget_status_off)
                paused -> context.getString(R.string.widget_status_paused)
                else -> context.getString(R.string.widget_status_protected)
            }
            val unlocked = if (!protecting || paused) 0 else {
                vault.getLockedPackages().count { pkg ->
                    LockStateTracker.isAppUnlocked(pkg, vault.getTimeoutMode(pkg))
                }
            }
            val detail = when {
                handoff -> context.getString(R.string.handoff_tile_on)
                !protecting -> context.getString(R.string.home_off_short)
                paused -> context.getString(R.string.tile_paused)
                unlocked > 0 -> context.resources.getQuantityString(R.plurals.widget_unlocked_count, unlocked, unlocked)
                else -> context.getString(R.string.widget_all_locked)
            }
            return DisplayState(status, detail)
        }

        /** Updates all placed instances of BioKey's widget. Safe from any thread. */
        fun updateAll(context: Context) {
            bestEffort {
                val app = context.applicationContext
                val mgr = AppWidgetManager.getInstance(app) ?: return
                val ids = mgr.getAppWidgetIds(ComponentName(app, BioKeyWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val views = buildViews(app)
                for (id in ids) mgr.updateAppWidget(id, views)
            }
        }

        private fun buildViews(context: Context): RemoteViews {
            val state = displayState(context)
            val openApp = PendingIntent.getActivity(
                context,
                4201,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val relock = PendingIntent.getBroadcast(
                context,
                4202,
                Intent(context, RelockReceiver::class.java).setAction(ACTION_WIDGET_RELOCK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            return RemoteViews(context.packageName, R.layout.widget_biokey).apply {
                setTextViewText(R.id.widget_status, state.status)
                setTextViewText(R.id.widget_detail, state.detail)
                setOnClickPendingIntent(R.id.widget_root, openApp)
                setOnClickPendingIntent(R.id.widget_relock_button, relock)
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val views = buildViews(context.applicationContext)
        for (id in appWidgetIds) appWidgetManager.updateAppWidget(id, views)
    }

    /**
     * Non-exported receiver for the widget's one-tap Re-lock button so third-party apps cannot
     * spoof [ACTION_WIDGET_RELOCK] against the exported [BioKeyWidgetProvider].
     */
    class RelockReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != ACTION_WIDGET_RELOCK) return
            val app = context.applicationContext
            val pending = goAsync()
            BioKeyExecutors.housekeeping.execute {
                try {
                    LockAllNow.run(app, includeOwnApp = true, reason = "Home widget re-lock")
                    updateAll(app)
                } finally {
                    pending.finish()
                }
            }
        }
    }
}
