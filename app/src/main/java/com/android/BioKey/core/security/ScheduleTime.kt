package com.android.BioKey.core.security

import android.content.Context
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import com.android.BioKey.core.data.SecurityProfile
import com.android.BioKey.core.diagnostics.DiagnosticLog
import java.util.TimeZone

/**
 * The time profile schedules go by. A schedule decides whether apps are locked at all, so it can't
 * go by whatever the phone's date, time and time zone were last set to: someone holding the
 * unlocked phone could set them to an hour when a profile is off, and open its apps.
 *
 * - The time is [TrustedClock]'s: the network's, which setting the phone's clock doesn't move.
 *   Until the phone has had that, the phone's own clock counts beside it.
 * - A time zone set by hand counts beside the one before it until the owner next opens BioKey
 *   ([settle]). One Android worked out itself (automatic time zone) counts at once.
 *
 * Where two readings disagree, a profile is on if either says so: a doubt only ever locks.
 */
object ScheduleTime {

    private const val PREFS = "biokey_schedule_time"
    private const val KEY_ZONE = "zone"

    /** The time zone last known to be the owner's, or null before the first look ([load]). */
    @Volatile private var settledZone: String? = null

    fun load(context: Context) {
        settledZone = prefs(context).getString(KEY_ZONE, null)
        onZoneChanged(context)
    }

    /** The phone's time zone may have changed: taken as it is if Android set it, or if none is known yet. */
    fun onZoneChanged(context: Context) {
        val now = TimeZone.getDefault().id
        if (settledZone == now) return
        val automatic = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AUTO_TIME_ZONE, 0) == 1
        }.getOrDefault(false)
        if (settledZone == null || automatic) keep(context, now)
        else DiagnosticLog.log("Time zone set by hand: profile schedules keep the one before it too, until BioKey is next opened")
    }

    /** The owner is in BioKey: the phone's time zone is theirs. True if that changes what schedules go by. */
    fun settle(context: Context): Boolean {
        val now = TimeZone.getDefault().id
        if (settledZone == now) return false
        keep(context, now)
        return true
    }

    private fun keep(context: Context, zone: String) {
        settledZone = zone
        prefs(context).edit { putString(KEY_ZONE, zone) }
    }

    /** Whether [profile] is on and within its schedule, if it has one, by any reading of the time. */
    fun isActive(profile: SecurityProfile): Boolean {
        if (!profile.enabled) return false
        if (profile.schedule?.enabled != true) return true
        return times().any { time -> zones().any { profile.isEffectivelyEnabled(time, it) } }
    }

    /** How long until any of [profiles]' schedules next turns on or off by any reading, or null if none will. */
    fun untilNextChange(profiles: List<SecurityProfile>): Long? {
        val schedules = profiles.filter { it.enabled }.mapNotNull { it.schedule }.filter { it.enabled }
        if (schedules.isEmpty()) return null
        return times().flatMap { time ->
            zones().flatMap { zone -> schedules.mapNotNull { it.nextBoundaryMillis(time, zone)?.minus(time) } }
        }.minOrNull()
    }

    private fun times(): Set<Long> {
        val trusted = TrustedClock.now()
        return if (TrustedClock.onNetworkTime()) setOf(trusted) else setOf(trusted, TrustedClock.wall())
    }

    private fun zones(): List<TimeZone> {
        val now = TimeZone.getDefault()
        val settled = settledZone
        return if (settled == null || settled == now.id) listOf(now) else listOf(now, TimeZone.getTimeZone(settled))
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @VisibleForTesting
    internal fun resetForTests() {
        settledZone = null
    }
}
