package com.android.BioKey.core.data

import java.util.Calendar
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/**
 * Per-profile authentication policy. When null on a [SecurityProfile], the profile follows the
 * global "Face or fingerprint only" setting in Settings.
 */
enum class ProfileAuthPolicy {
    /** Accepts biometrics or the device PIN, pattern, or password. */
    BIOMETRIC_OR_CREDENTIAL,
    /** Accepts strong biometrics (or BioKey's passphrase if set), never the screen lock. */
    BIOMETRIC_ONLY,
    /** Requires both strong biometrics and BioKey's passphrase (when a passphrase is set). */
    BIOMETRIC_AND_PASSPHRASE;

    /** The screen lock doesn't open its apps, whatever Settings says. */
    val refusesScreenLock: Boolean get() = this != BIOMETRIC_OR_CREDENTIAL

    companion object {
        fun fromName(name: String?): ProfileAuthPolicy? = entries.find { it.name == name }
    }
}

/** Optional Material You tonal accent role for a profile's badge and chip icon. */
enum class ProfileAccent {
    DEFAULT,
    PRIMARY,
    SECONDARY,
    TERTIARY;

    companion object {
        fun fromName(name: String?): ProfileAccent = entries.find { it.name == name } ?: DEFAULT
    }
}

/**
 * An offline time-of-day and day-of-week schedule for a [SecurityProfile].
 *
 * [startMinute] and [endMinute] are minutes since midnight (`0..1439`). When `startMinute < endMinute`,
 * the schedule is active during `[startMinute, endMinute)` on each day set in [daysMask]. When
 * `startMinute > endMinute`, it spans midnight: `[startMinute, 1440)` on a matching day and
 * `[0, endMinute)` on the following morning. When `startMinute == endMinute`, it covers all 24 hours
 * on matching days.
 *
 * [daysMask] uses ISO day bits: bit 0 = Monday (`1 shl 0`) through bit 6 = Sunday (`1 shl 6`).
 */
data class ProfileSchedule(
    val enabled: Boolean = true,
    val startMinute: Int = 9 * 60,
    val endMinute: Int = 17 * 60,
    val daysMask: Int = ALL_DAYS
) {
    val sanitizedStart: Int get() = startMinute.coerceIn(0, MINUTES_PER_DAY - 1)
    val sanitizedEnd: Int get() = endMinute.coerceIn(0, MINUTES_PER_DAY - 1)
    val sanitizedDays: Int get() = daysMask and ALL_DAYS

    fun isDayIncluded(isoDayOfWeek: Int): Boolean {
        if (isoDayOfWeek !in 1..7) return false
        return (sanitizedDays and (1 shl (isoDayOfWeek - 1))) != 0
    }

    /** Whether this schedule is active on [isoDayOfWeek] (1 = Monday .. 7 = Sunday) at [minuteOfDay] (0..1439). */
    fun isActiveAt(isoDayOfWeek: Int, minuteOfDay: Int): Boolean {
        if (!enabled) return true
        val days = sanitizedDays
        if (days == 0) return false
        val start = sanitizedStart
        val end = sanitizedEnd
        val minute = minuteOfDay.coerceIn(0, MINUTES_PER_DAY - 1)
        return when {
            start == end -> isDayIncluded(isoDayOfWeek)
            start < end -> isDayIncluded(isoDayOfWeek) && minute in start until end
            else -> {
                val prevDay = if (isoDayOfWeek == 1) 7 else isoDayOfWeek - 1
                (isDayIncluded(isoDayOfWeek) && minute >= start) || (isDayIncluded(prevDay) && minute < end)
            }
        }
    }

    fun isActiveNow(nowMillis: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): Boolean {
        if (!enabled) return true
        val cal = Calendar.getInstance(zone).apply { timeInMillis = nowMillis }
        val isoDay = calendarDayToIso(cal.get(Calendar.DAY_OF_WEEK))
        val minute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return isActiveAt(isoDay, minute)
    }

    /**
     * Next wall-clock timestamp (strictly after [nowMillis]) when this schedule flips between active
     * and inactive, or null when [enabled] is false or [daysMask] has no days selected.
     */
    fun nextBoundaryMillis(nowMillis: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): Long? {
        if (!enabled || sanitizedDays == 0) return null
        val start = sanitizedStart
        val end = sanitizedEnd
        val cal = Calendar.getInstance(zone).apply {
            timeInMillis = nowMillis
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val currentActive = isActiveNow(nowMillis, zone)
        // Check each day's candidate start/end boundary over the next 8 days (covers full week + DST).
        var best: Long? = null
        val candidateTimes = if (start == end) intArrayOf(0) else intArrayOf(start, end)
        for (dayOffset in 0..8) {
            val probe = (cal.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, dayOffset)
            }
            for (minute in candidateTimes) {
                probe.set(Calendar.HOUR_OF_DAY, minute / 60)
                probe.set(Calendar.MINUTE, minute % 60)
                probe.set(Calendar.SECOND, 0)
                probe.set(Calendar.MILLISECOND, 0)
                val ts = probe.timeInMillis
                if (ts <= nowMillis) continue
                if (isActiveNow(ts, zone) != currentActive) {
                    if (best == null || ts < best) best = ts
                }
            }
        }
        return best
    }

    fun toJson(): JSONObject = JSONObject()
        .put("enabled", enabled)
        .put("startMinute", sanitizedStart)
        .put("endMinute", sanitizedEnd)
        .put("daysMask", sanitizedDays)

    companion object {
        const val MINUTES_PER_DAY = 24 * 60
        const val MONDAY = 1 shl 0
        const val TUESDAY = 1 shl 1
        const val WEDNESDAY = 1 shl 2
        const val THURSDAY = 1 shl 3
        const val FRIDAY = 1 shl 4
        const val SATURDAY = 1 shl 5
        const val SUNDAY = 1 shl 6
        const val WEEKDAYS = MONDAY or TUESDAY or WEDNESDAY or THURSDAY or FRIDAY
        const val WEEKENDS = SATURDAY or SUNDAY
        const val ALL_DAYS = WEEKDAYS or WEEKENDS

        internal fun calendarDayToIso(calendarDay: Int): Int = when (calendarDay) {
            Calendar.MONDAY -> 1
            Calendar.TUESDAY -> 2
            Calendar.WEDNESDAY -> 3
            Calendar.THURSDAY -> 4
            Calendar.FRIDAY -> 5
            Calendar.SATURDAY -> 6
            Calendar.SUNDAY -> 7
            else -> 1
        }

        fun fromJson(json: JSONObject?): ProfileSchedule? {
            if (json == null) return null
            return ProfileSchedule(
                enabled = json.optBoolean("enabled", true),
                startMinute = json.optInt("startMinute", 9 * 60).coerceIn(0, MINUTES_PER_DAY - 1),
                endMinute = json.optInt("endMinute", 17 * 60).coerceIn(0, MINUTES_PER_DAY - 1),
                daysMask = json.optInt("daysMask", ALL_DAYS) and ALL_DAYS
            )
        }
    }
}

/**
 * A named group of apps with its own on/off switch, optional re-lock delay ([timeoutMode]; null
 * follows the default in Settings), optional authentication strength ([authPolicy]; null follows
 * Settings), optional offline [schedule], and optional Material You tonal [accent]. An app is in at
 * most one profile. An app is locked when its own switch is on and, if it is in a profile, that
 * profile is [enabled] and within its [schedule] (if one is active).
 */
data class SecurityProfile(
    val id: String,
    val name: String,
    val iconKey: String = "shield",
    val packages: Set<String> = emptySet(),
    val timeoutMode: LockTimeoutMode? = null,
    val enabled: Boolean = true,
    val authPolicy: ProfileAuthPolicy? = null,
    val schedule: ProfileSchedule? = null,
    val accent: ProfileAccent = ProfileAccent.DEFAULT
) {
    /** True when this profile is enabled and its optional offline schedule is currently active. */
    fun isEffectivelyEnabled(nowMillis: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): Boolean =
        enabled && (schedule == null || !schedule.enabled || schedule.isActiveNow(nowMillis, zone))

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("iconKey", iconKey)
        .apply {
            if (timeoutMode != null) put("timeoutMode", timeoutMode.name)
            if (authPolicy != null) put("authPolicy", authPolicy.name)
            if (schedule != null) put("schedule", schedule.toJson())
            if (accent != ProfileAccent.DEFAULT) put("accent", accent.name)
        }
        .put("packages", JSONArray(packages.sorted()))
        .put("enabled", enabled)

    companion object {
        const val PRESET_PERSONAL = "profile_personal"
        const val PRESET_FINANCE = "profile_finance"
        const val PRESET_SOCIAL = "profile_social"
        const val PRESET_WORK = "profile_work"

        val PRESET_IDS = setOf(PRESET_PERSONAL, PRESET_FINANCE, PRESET_SOCIAL, PRESET_WORK)

        val DEFAULTS = listOf(
            SecurityProfile(PRESET_PERSONAL, "Personal", "shield"),
            SecurityProfile(PRESET_FINANCE, "Finance", "finance"),
            SecurityProfile(PRESET_SOCIAL, "Social", "social"),
            SecurityProfile(PRESET_WORK, "Work", "work")
        )

        /**
         * The re-lock delays built-in profiles had before they followed Settings (model version 3):
         * one still on its own is taken to be untouched, and follows Settings from then on.
         */
        val FORMER_PRESET_TIMEOUTS = mapOf(
            PRESET_PERSONAL to LockTimeoutMode.IMMEDIATE,
            PRESET_FINANCE to LockTimeoutMode.IMMEDIATE,
            PRESET_SOCIAL to LockTimeoutMode.IMMEDIATE,
            PRESET_WORK to LockTimeoutMode.GRACE_5_MINUTES
        )

        fun fromJson(json: JSONObject): SecurityProfile {
            val pkgArray = json.optJSONArray("packages")
            val limit = minOf(pkgArray?.length() ?: 0, 4_000)
            val packages = buildSet {
                for (i in 0 until limit) {
                    val pkg = pkgArray?.opt(i) as? String ?: throw IllegalArgumentException("Expected package string in profile")
                    add(pkg)
                }
            }
            return SecurityProfile(
                id = json.optString("id"),
                name = AppText.cleanLabel(json.optString("name", "Profile"), 40).ifEmpty { "Profile" },
                iconKey = AppText.cleanLabel(json.optString("iconKey", "shield"), 32).ifEmpty { "shield" },
                packages = packages,
                timeoutMode = json.optString("timeoutMode").takeIf { it.isNotEmpty() }?.let(LockTimeoutMode::fromName),
                enabled = json.optBoolean("enabled", true),
                authPolicy = json.optString("authPolicy").takeIf { it.isNotEmpty() }?.let(ProfileAuthPolicy::fromName),
                schedule = ProfileSchedule.fromJson(json.optJSONObject("schedule")),
                accent = ProfileAccent.fromName(json.optString("accent"))
            )
        }
    }
}
