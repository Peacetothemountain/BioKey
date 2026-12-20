package com.android.BioKey.core.security

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.android.BioKey.core.BioKeyExecutors
import com.android.BioKey.core.bestEffort
import com.android.BioKey.core.data.SecurityProfile

/**
 * Schedules the next offline profile-schedule transition via [AlarmManager.setAndAllowWhileIdle]
 * (no `SCHEDULE_EXACT_ALARM` permission required). Even if Doze defers an alarm slightly,
 * [SecurityVault.isAppLocked] also checks active schedules live on every lock check.
 */
object ProfileScheduleController {

    internal const val ACTION_SCHEDULE_TICK = "com.android.BioKey.action.PROFILE_SCHEDULE_TICK"
    private const val REQUEST_CODE = 4102
    @Volatile private var alarmArmed = false

    /** Arms or cancels the next wakeup alarm based on all enabled scheduled [profiles]. */
    fun sync(context: Context, profiles: List<SecurityProfile>, nowMillis: Long = System.currentTimeMillis()) {
        val nextAt = profiles
            .asSequence()
            .filter { it.enabled && it.schedule?.enabled == true }
            .mapNotNull { it.schedule?.nextBoundaryMillis(nowMillis) }
            .minOrNull()
        if (nextAt == null && !alarmArmed) return
        val app = context.applicationContext
        val alarm = app.getSystemService(AlarmManager::class.java) ?: return
        val pi = pendingIntent(app)
        if (nextAt == null) {
            alarmArmed = false
            bestEffort { alarm.cancel(pi) }
            return
        }
        alarmArmed = true
        bestEffort { alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt, pi) }
    }

    private fun pendingIntent(app: Context): PendingIntent = PendingIntent.getBroadcast(
        app,
        REQUEST_CODE,
        Intent(app, Receiver::class.java).setAction(ACTION_SCHEDULE_TICK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Non-exported receiver woken at profile schedule boundaries. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != ACTION_SCHEDULE_TICK) return
            val app = context.applicationContext
            val pending = goAsync()
            BioKeyExecutors.housekeeping.execute {
                try {
                    SecurityVault.getInstance(app).refreshSchedules()
                } finally {
                    pending.finish()
                }
            }
        }
    }
}
