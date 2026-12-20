package com.android.BioKey.core.security

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.android.BioKey.R
import com.android.BioKey.core.FeatureLinks
import com.android.BioKey.core.bestEffort
import com.android.BioKey.core.data.AppText
import com.android.BioKey.core.data.PasswordManager
import com.android.BioKey.core.diagnostics.DiagnosticLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hand-off / Guest lockdown mode — the inverse of timed Pause.
 *
 * Keeps only [State.allowedPackage] (if any) freely open while locking every other non-system
 * user app immediately (0 ms re-lock delay) until the owner authenticates back into BioKey to end
 * hand-off mode. Starting hand-off mode requires no authentication because it only tightens
 * protection; ending it requires authenticating into BioKey.
 *
 * Kept strictly in RAM: a reboot ends hand-off mode cleanly and returns to normal vault locks.
 */
object HandoffMode {

    const val CHANNEL_ID = "biokey_handoff"
    private const val NOTIFICATION_ID = 1105
    const val ACTION_END_HANDOFF = "com.android.BioKey.action.END_HANDOFF"

    data class State(
        val active: Boolean = false,
        val allowedPackage: String? = null,
        val allowedLabel: String? = null,
        val startedAt: Long = 0L
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    val isActive: Boolean get() = _state.value.active
    val allowedPackage: String? get() = _state.value.allowedPackage

    /**
     * Enters hand-off mode keeping only [allowedPackage] open (or locking every non-system app
     * when null). Immediately ends all other unlocked sessions and posts an ongoing notice.
     */
    fun enter(context: Context, allowedPackage: String? = null, allowedLabel: String? = null) {
        val app = context.applicationContext
        val cleanPkg = allowedPackage?.takeIf { it.isNotBlank() && it != app.packageName }
        val cleanLabel = allowedLabel?.let { AppText.cleanLabel(it, 60) }?.takeIf { it.isNotBlank() }
        _state.value = State(
            active = true,
            allowedPackage = cleanPkg,
            allowedLabel = cleanLabel,
            startedAt = System.currentTimeMillis()
        )
        LockStateTracker.lockAll(includeOwnApp = false, reason = "hand-off mode started")
        DiagnosticLog.log(
            if (cleanPkg != null) "Hand-off mode started (keeping $cleanPkg open)"
            else "Hand-off mode started (locking all other apps)"
        )
        postNotification(app, cleanLabel)
    }

    /** Ends hand-off mode (called after the owner authenticates inside BioKey). */
    fun exit(context: Context) {
        if (!_state.value.active) return
        val app = context.applicationContext
        _state.value = State()
        LockStateTracker.lockAll(includeOwnApp = false, reason = "hand-off mode ended")
        DiagnosticLog.log("Hand-off mode ended")
        cancelNotification(app)
    }

    /**
     * Whether [packageName] is locked purely because hand-off mode is active.
     * Launchers, BioKey itself, and [State.allowedPackage] (and its aliases) stay uncovered.
     */
    fun locksPackage(packageName: String, ownPackage: String): Boolean {
        val current = _state.value
        if (!current.active) return false
        if (packageName.isBlank() || packageName == ownPackage) return false
        val allowed = current.allowedPackage
        if (allowed != null && packageName in PasswordManager.aliasesOf(allowed)) return false
        return true
    }

    private fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.handoff_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.handoff_channel_description)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
                setShowBadge(false)
            }
        )
    }

    private fun postNotification(app: Context, allowedLabel: String?) {
        val manager = NotificationManagerCompat.from(app)
        if (!manager.areNotificationsEnabled()) return
        ensureChannel(app)
        val open = PendingIntent.getActivity(
            app,
            NOTIFICATION_ID,
            FeatureLinks.openMainScreen(app).apply { action = ACTION_END_HANDOFF },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = if (allowedLabel != null) {
            app.getString(R.string.handoff_notification_text_app, allowedLabel)
        } else {
            app.getString(R.string.handoff_notification_text_all)
        }
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_biokey_mark)
            .setContentTitle(app.getString(R.string.handoff_notification_title))
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .build()
        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS revoked between check and notify.
        }
    }

    private fun cancelNotification(app: Context) {
        bestEffort { NotificationManagerCompat.from(app).cancel(NOTIFICATION_ID) }
    }

    @VisibleForTesting
    internal fun resetForTests() {
        _state.value = State()
    }
}
