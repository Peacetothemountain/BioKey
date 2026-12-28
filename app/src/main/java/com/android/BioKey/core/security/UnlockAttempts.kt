package com.android.BioKey.core.security

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import com.android.BioKey.R
import com.android.BioKey.core.FeatureLinks
import com.android.BioKey.core.data.AppText
import com.android.BioKey.core.data.PasswordManager
import com.android.BioKey.core.diagnostics.DiagnosticLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Failed unlocks of locked apps, for the owner to see: faces or fingerprints that didn't match on
 * a locked app's prompt. Off until the owner turns it on (BioKey's home screen asks once).
 *
 * - **Who it was.** Only the prompt that saw a miss can say: when a face or fingerprint then
 *   matches on that same prompt, the misses it saw were the owner retrying, and go ([onUnlocked]
 *   is told exactly which, per record). Misses on any other prompt stay, even if the owner opens
 *   the app soon after: someone else may have tried and handed the phone back. They're marked with
 *   how the app was then opened. Misses followed by the screen lock may be someone who knows it.
 * - **Screen lock unlocks** (an extra, off by default): a locked app opened with the screen lock
 *   at all, on a phone with a face or fingerprint set up, is noted too, for owners who never use
 *   the PIN themselves.
 * - **When it tells.** Misses nobody followed with a face or fingerprint (unanswered, or answered
 *   with the screen lock), and other security activity ([ProtectionGaps]), are notified the next
 *   time the phone is unlocked after them (whoever tried has likely handed it back by then), never
 *   within [OWNER_RETRY_MS] of a miss. The notification never names the app and isn't shown on
 *   the phone's lock screen at all. A tap doesn't dismiss it; swiped away, it comes back quietly at
 *   the next unlock; it goes when the owner opens Review in BioKey. If BioKey's notifications are
 *   off or muted, nothing counts as told, and home says the alerts are muted.
 * - **Clocks.** Every record carries a sequence number, and the time since the phone started:
 *   what's been seen, what happened before the last unlock and how long ago a miss was are judged
 *   on those, so changing the phone's date can neither hide a record nor delete it early. A record
 *   isn't deleted for its age until the owner has seen it, and then only by [Ageing].
 * - **What it keeps.** Which app (package name and label), when, how many misses, and how it
 *   ended; in BioKey's private storage, at most [MAX_KEPT], seen ones for [MAX_AGE_MS], never backed
 *   up. Turning the alerts off in Settings deletes them (with Undo).
 *
 * Android doesn't tell apps about a wrong PIN, pattern or password: only biometrics count. Each
 * miss is saved as it happens, so a prompt that goes without a word (its screen killed) still
 * leaves its record.
 */
object UnlockAttempts {

    enum class Ending { NONE, BIOMETRIC, SCREEN_LOCK, PASSPHRASE }

    data class Attempt(
        val packageName: String,
        val label: String,
        /** The first miss (wall clock, for display). */
        val at: Long,
        /** The latest miss, or the unlock that ended it (wall clock, for display). */
        val lastAt: Long,
        val failures: Int,
        val lockedOut: Boolean = false,
        val ending: Ending = Ending.NONE,
        /** Order of events, whatever the clock says ([nextSeq]). */
        val seq: Long = 0L,
        /** [lastAt] on the clock since boot, and which boot. */
        val lastElapsed: Long = 0L,
        val boot: Int = -1,
        /** [lastAt] was taken on the network's time ([TrustedClock.onNetworkTime]), not the phone's clock. */
        val net: Boolean = true
    ) {
        /** Not followed by any unlock: shown as a warning. */
        val unanswered get() = ending == Ending.NONE

        /** Worth telling: misses nobody's face or fingerprint followed. */
        val notifiable get() = ending != Ending.BIOMETRIC && ending != Ending.PASSPHRASE && (failures > 0 || lockedOut)
    }

    /** Never notified sooner after a miss than this: the owner may still be retrying. */
    const val OWNER_RETRY_MS = 2 * 60_000L
    /** Misses on one app this close together, from no known prompt, are one attempt. */
    private const val SAME_ATTEMPT_MS = 60_000L
    const val MAX_AGE_MS = 7 * 24 * 60 * 60_000L
    /** How long a face or fingerprint added stays new, whatever Review says ([markSeen]). */
    const val BIOMETRIC_HOLD_MS = 24 * 60 * 60_000L

    /**
     * Whether a seen record is older than [MAX_AGE_MS], on a clock nobody can set: the clock since
     * boot when it's from this boot, else the network's time when both it and now were taken on it.
     * Otherwise (taken on the phone's clock, and the phone has restarted since) it isn't aged at
     * all, only pushed out by the limits: a date set ahead mustn't be enough to delete it.
     */
    internal class Ageing(private val boot: Int, private val since: Long = elapsed(), private val maxAge: Long = MAX_AGE_MS) {
        private val now = TrustedClock.now()
        private val onNet = TrustedClock.onNetworkTime()

        fun past(at: Long, net: Boolean, atElapsed: Long, atBoot: Int): Boolean =
            (atBoot == boot && since - atElapsed > maxAge) || (net && onNet && now - at > maxAge)
    }
    const val MAX_KEPT = 50
    /** Unseen records are never pushed out by seen ones; this only bounds the storage. */
    const val MAX_UNSEEN = 500

    private const val PREFS = "biokey_unlock_attempts"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SCREEN_LOCK_UNLOCKS = "screen_lock_unlocks"
    /** The owner has answered BioKey's question (or used the switch in Settings). */
    private const val KEY_CHOSEN = "chosen"
    private const val KEY_ATTEMPTS = "attempts"
    /** The last sequence number handed out ([nextSeq]), for these records and [ProtectionGaps]'. */
    private const val KEY_SEQ = "seq"
    /** Records up to this sequence number have been seen in BioKey (Review): kept until they age. */
    private const val KEY_SEEN_SEQ = "seen_seq"
    /** Records up to this sequence number have been notified. */
    private const val KEY_NOTIFIED_SEQ = "notified_seq"
    /** The last sequence number handed out when the phone was last unlocked. */
    private const val KEY_PRESENT_SEQ = "present_seq"
    /** Show again, quietly, what was told but not reviewed, if its notification is gone. */
    private const val KEY_REPOST = "repost"
    const val CHANNEL_ID = "biokey_security_activity"
    private const val NOTIFICATION_ID = 1101

    private val _attempts = MutableStateFlow<List<Attempt>>(emptyList())
    /** Newest first. */
    val attempts: StateFlow<List<Attempt>> = _attempts.asStateFlow()
    private val _enabled = MutableStateFlow(false)
    private val _seen = MutableStateFlow(0L)
    /** The newest record (by number) the owner has seen: the activity card is urgent only for newer ones. */
    val seen: StateFlow<Long> = _seen.asStateFlow()
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _screenLockUnlocks = MutableStateFlow(false)
    val screenLockUnlocks: StateFlow<Boolean> = _screenLockUnlocks.asStateFlow()
    private val _chosen = MutableStateFlow(true)
    /** False until the owner has said whether they want these alerts. */
    val chosen: StateFlow<Boolean> = _chosen.asStateFlow()

    @Volatile private var prefs: SharedPreferences? = null
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val NOTIFY_TOKEN = Any()

    /** When things happen ([TrustedClock]: the phone's date changed doesn't move it); tests set their own. */
    @VisibleForTesting
    internal var clock: () -> Long = TrustedClock::now
    @VisibleForTesting
    internal var elapsed: () -> Long = SystemClock::elapsedRealtime
    /** The phone's restart count: read once, it can't change while the process lives. */
    @Volatile private var cachedBoot: Int? = null
    @VisibleForTesting
    internal var bootCount: (Context) -> Int = { context ->
        cachedBoot ?: Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0).also { cachedBoot = it }
    }
    /** Whether a strong face or fingerprint is set up; tests set their own. */
    @VisibleForTesting
    internal var hasStrongBiometric: (Context) -> Boolean = SecurityEngine::hasEnrolledStrongBiometric

    /**
     * Reads what's kept, once per process; null before the first unlock after a restart, when
     * BioKey's storage can't be read. BioKey's application starts this off the main thread.
     */
    fun load(context: Context): SharedPreferences? {
        prefs?.let { return it }
        if (context.getSystemService(UserManager::class.java)?.isUserUnlocked == false) return null
        synchronized(lock) {
            prefs?.let { return it }
            val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            _enabled.value = p.getBoolean(KEY_ENABLED, false)
            _screenLockUnlocks.value = p.getBoolean(KEY_SCREEN_LOCK_UNLOCKS, false)
            _chosen.value = p.getBoolean(KEY_CHOSEN, false)
            _seen.value = p.getLong(KEY_SEEN_SEQ, 0L)
            val kept = runCatching { parse(p.getString(KEY_ATTEMPTS, null)) }.getOrDefault(emptyList())
            // The count is saved in the background: never behind a record on the disk (see ensureSeqAtLeast).
            val maxStoredSeq = kept.maxOfOrNull { it.seq } ?: 0L
            if (maxStoredSeq > p.getLong(KEY_SEQ, 0L)) p.edit { putLong(KEY_SEQ, maxStoredSeq) }
            prefs = p
            // What's seen and past its time goes from the disk too, not only from what's shown.
            val fresh = kept.fresh(p, bootCount(context))
            if (fresh != kept) save(p, fresh) else _attempts.value = kept
        }
        // An alert that was waiting when the process last stopped.
        scheduleNotification(context.applicationContext, 0L)
        return prefs
    }

    /** The hooks above as they are outside tests ([restoreHooksForTests]): taken as BioKey starts, so they are said once. */
    private val realHooks: () -> Unit = run {
        val clock = clock
        val elapsed = elapsed
        val bootCount = bootCount
        val hasStrongBiometric = hasStrongBiometric
        return@run {
            this.clock = clock
            this.elapsed = elapsed
            this.bootCount = bootCount
            this.hasStrongBiometric = hasStrongBiometric
            cachedBoot = null
        }
    }

    /** Puts back every hook a test replaced, so none outlives it into the next test class in the JVM. */
    @VisibleForTesting
    internal fun restoreHooksForTests() = realHooks()

    /** Forgets what was loaded, as a restart of BioKey does (on whatever clocks a test has set). */
    @VisibleForTesting
    internal fun resetForTests() {
        synchronized(lock) { prefs = null }
        main.removeCallbacksAndMessages(NOTIFY_TOKEN)
    }

    /** The next number in the order of events, shared with [ProtectionGaps]. */
    internal fun nextSeq(context: Context): Long {
        val p = load(context) ?: return 0L
        synchronized(lock) {
            val next = p.getLong(KEY_SEQ, 0L) + 1
            p.edit { putLong(KEY_SEQ, next) }
            return next
        }
    }

    /** [ProtectionGaps]' records share this count: as it loads, the count is brought up to its newest. */
    internal fun ensureSeqAtLeast(context: Context, minSeq: Long) {
        if (minSeq <= 0L) return
        val p = load(context) ?: return
        synchronized(lock) {
            if (minSeq > p.getLong(KEY_SEQ, 0L)) p.edit { putLong(KEY_SEQ, minSeq) }
        }
    }

    internal fun seenSeq(context: Context): Long = load(context)?.getLong(KEY_SEEN_SEQ, 0L) ?: 0L

    /**
     * Seen ones past their time go; unseen ones stay. Over the limit, seen ones go first: piling up
     * new records can't push out one the owner hasn't seen.
     */
    private fun List<Attempt>.fresh(p: SharedPreferences, boot: Int): List<Attempt> {
        val seen = p.getLong(KEY_SEEN_SEQ, 0L)
        val age = Ageing(boot)
        val kept = filterNot { it.seq <= seen && age.past(it.lastAt, it.net, it.lastElapsed, it.boot) }.sortedByDescending { it.seq }
        val unseen = kept.filter { it.seq > seen }
        return (unseen.endsOf(MAX_UNSEEN) + kept.filter { it.seq <= seen }.take((MAX_KEPT - unseen.size).coerceAtLeast(0)))
            .sortedByDescending { it.seq }
    }

    /**
     * At most [max] of a list: over that, the first half and the last, so the ones dropped are
     * from the middle. For unseen records, newest first: piling up new ones can't push out the
     * oldest, which are what happened first, nor hide the latest.
     */
    internal fun <T> List<T>.endsOf(max: Int): List<T> =
        if (size <= max) this else take(max - max / 2) + takeLast(max / 2)

    /** BioKey's security-activity channel is switched off in Android's settings: nothing counts as told. */
    private fun ownChannelMuted(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE

    /** Which of BioKey's alert channels is muted, if one is: its settings page is what to open. */
    fun mutedChannel(context: Context): String? {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return CHANNEL_ID
        if (nm.getNotificationChannel(ProtectionAlerts.CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return ProtectionAlerts.CHANNEL_ID
        return null
    }

    /**
     * BioKey's notifications are allowed, but its security-activity or protection-alert channel is
     * switched off in Android's settings: home says so. (All of them off is home's "Alerts are off" row.)
     */
    fun channelMuted(context: Context): Boolean = mutedChannel(context) != null

    /** Drops what's seen and past its time; BioKey's home screen calls this as it shows them. */
    fun prune(context: Context) {
        val p = load(context) ?: return
        synchronized(lock) { _attempts.value.fresh(p, bootCount(context)).let { if (it != _attempts.value) save(p, it) } }
    }

    /**
     * A face or fingerprint didn't match on [packageName]'s prompt. [promptRecord] is the record
     * this prompt added its last miss to, if any; returns the one it added this one to.
     * [passphrase]: it was a wrong passphrase on its lock screen instead ([OwnerPassphrase]), kept
     * and told the same way.
     */
    fun onBiometricFailed(
        context: Context,
        packageName: String,
        label: String,
        promptRecord: Long? = null,
        passphrase: Boolean = false
    ): Long? {
        val p = load(context) ?: return null
        if (!_enabled.value) return null
        val safeLabel = AppText.cleanLabel(label).ifEmpty { packageName }
        val now = clock()
        val since = elapsed()
        val net = TrustedClock.onNetworkTime()
        val boot = bootCount(context)
        val id: Long
        synchronized(lock) {
            val list = _attempts.value
            // The same prompt's record; else, for a prompt restarted mid-attempt, a fresh one on the same app.
            val same = list.firstOrNull { it.seq == promptRecord && it.unanswered }
                ?: list.firstOrNull()?.takeIf {
                    promptRecord == null && it.packageName in PasswordManager.aliasesOf(packageName) && it.unanswered &&
                        it.boot == boot && since - it.lastElapsed in 0..SAME_ATTEMPT_MS
                }
            val updated = if (same != null) {
                list.map { if (it === same) it.copy(lastAt = now, failures = it.failures + 1, lastElapsed = since, boot = boot, net = net) else it }
            } else {
                listOf(Attempt(packageName, safeLabel, now, now, failures = 1, seq = nextSeqLocked(p), lastElapsed = since, boot = boot, net = net)) + list
            }
            id = (same ?: updated.first()).seq
            save(p, updated.fresh(p, bootCount(context)))
        }
        DiagnosticLog.log(if (passphrase) "A wrong passphrase on $packageName" else "A face or fingerprint didn't match on $packageName")
        scheduleNotification(context.applicationContext, OWNER_RETRY_MS)
        return id
    }

    private fun nextSeqLocked(p: SharedPreferences): Long = (p.getLong(KEY_SEQ, 0L) + 1).also { p.edit { putLong(KEY_SEQ, it) } }

    /** Too many misses: biometrics locked out on [packageName]'s prompt. */
    fun onLockedOut(context: Context, packageName: String, label: String, promptRecord: Long?) {
        val p = load(context) ?: return
        if (!_enabled.value) return
        val safeLabel = AppText.cleanLabel(label).ifEmpty { packageName }
        val now = clock()
        val since = elapsed()
        val net = TrustedClock.onNetworkTime()
        val boot = bootCount(context)
        synchronized(lock) {
            val list = _attempts.value
            val same = list.firstOrNull { it.seq == promptRecord && it.unanswered }
            val updated = if (same != null) list.map { if (it === same) it.copy(lastAt = now, lockedOut = true, lastElapsed = since, boot = boot, net = net) else it }
            else listOf(Attempt(packageName, safeLabel, now, now, failures = 0, lockedOut = true, seq = nextSeqLocked(p), lastElapsed = since, boot = boot, net = net)) + list
            save(p, updated.fresh(p, bootCount(context)))
        }
        DiagnosticLog.log("Face and fingerprint locked out on $packageName")
        scheduleNotification(context.applicationContext, OWNER_RETRY_MS)
    }

    /**
     * [packageName] was unlocked, with a face or fingerprint ([biometric]) or the screen lock.
     * [ownMisses]: the misses this very prompt saw, per record ([onBiometricFailed]'s ids).
     * [passphrase]: with the owner's own passphrase ([OwnerPassphrase]), which says it was the
     * owner as a face or fingerprint does, and the screen lock doesn't.
     */
    fun onUnlocked(
        context: Context,
        packageName: String,
        label: String,
        biometric: Boolean,
        ownMisses: Map<Long, Int> = emptyMap(),
        passphrase: Boolean = false
    ) {
        val p = load(context) ?: return
        if (!_enabled.value) return
        val safeLabel = AppText.cleanLabel(label).ifEmpty { packageName }
        val names = PasswordManager.aliasesOf(packageName)
        val now = clock()
        val since = elapsed()
        val net = TrustedClock.onNetworkTime()
        val boot = bootCount(context)
        synchronized(lock) {
            val list = _attempts.value
            val proved = biometric || passphrase
            val ending = when {
                passphrase -> Ending.PASSPHRASE
                biometric -> Ending.BIOMETRIC
                else -> Ending.SCREEN_LOCK
            }
            fun recent(a: Attempt) = a.packageName in names && a.unanswered && a.boot == boot && since - a.lastElapsed in 0..OWNER_RETRY_MS
            val updated = list.mapNotNull { a ->
                // The misses this prompt saw were the owner's, when their face or finger then matched.
                val own = if (proved) ownMisses[a.seq] ?: 0 else 0
                val left = a.copy(failures = (a.failures - own).coerceAtLeast(0))
                when {
                    !recent(a) && own == 0 -> a
                    left.failures == 0 && !left.lockedOut -> null
                    // What's left was someone, maybe: kept, marked with how the app was then opened.
                    else -> left.copy(ending = ending, lastAt = now, lastElapsed = since, boot = boot, net = net)
                }
            }.toMutableList()
            if (!proved && list.none(::recent) && _screenLockUnlocks.value && hasStrongBiometric(context)) {
                updated.add(0, Attempt(packageName, safeLabel, now, now, failures = 0, ending = Ending.SCREEN_LOCK, seq = nextSeqLocked(p), lastElapsed = since, boot = boot, net = net))
                DiagnosticLog.log("$packageName opened with the screen lock")
            }
            if (updated != list) save(p, updated.fresh(p, bootCount(context)))
        }
        scheduleNotification(context.applicationContext, 0L)
    }

    /**
     * The phone was just unlocked: whoever tried has likely handed it back. What was already told
     * but not yet reviewed comes back (quietly) if its notification was swiped away.
     */
    fun onUserPresent(context: Context) {
        val p = load(context) ?: return
        ProtectionGaps.load(context)
        val seen = p.getLong(KEY_SEEN_SEQ, 0L)
        val hasUnseen = (_enabled.value && _attempts.value.any { it.notifiable && it.seq > seen }) ||
            ProtectionGaps.gaps.value.any { it.seq > seen }
        if (!hasUnseen) return
        p.edit { putLong(KEY_PRESENT_SEQ, p.getLong(KEY_SEQ, 0L)).putBoolean(KEY_REPOST, true) }
        scheduleNotification(context.applicationContext, 0L)
    }

    /** Something else worth telling happened ([ProtectionGaps]). */
    fun onActivity(context: Context) = scheduleNotification(context.applicationContext, 0L)

    /** The owner opened Review in BioKey: everything up to now has been seen. */
    fun markSeen(context: Context, upTo: Long = Long.MAX_VALUE) {
        // What was held for the owner to look at has been looked at.
        SecurityVault.getInstance(context).acceptSchedules()
        val p = load(context) ?: return
        // Load ProtectionGaps BEFORE acquiring [lock] so lock order is always ProtectionGaps -> UnlockAttempts.
        ProtectionGaps.load(context)
        synchronized(lock) {
            // Up to the newest record actually there (and shown), not a number handed out a moment
            // ago to one another thread hasn't stored yet.
            val newest = maxOf(_attempts.value.maxOfOrNull { it.seq } ?: 0L, ProtectionGaps.gaps.value.maxOfOrNull { it.seq } ?: 0L)
            // Within a day of a face or fingerprint added or removed, nothing is counted as seen:
            // whoever made the change could open BioKey and review away what they did.
            if (heldBiometricChange(context, p.getLong(KEY_SEEN_SEQ, 0L)) != null) return
            val seen = minOf(newest, upTo)
            if (seen > p.getLong(KEY_SEEN_SEQ, 0L)) p.edit { putLong(KEY_SEEN_SEQ, seen) }
            if (seen > p.getLong(KEY_NOTIFIED_SEQ, 0L)) p.edit { putLong(KEY_NOTIFIED_SEQ, seen) }
        }
        _seen.value = seenSeq(context)
        cancelIfAllSeen(context)
    }

    /**
     * A face or fingerprint was added or removed less than a day ago ([BIOMETRIC_HOLD_MS]) and isn't
     * reviewed yet: until then, a face or fingerprint doesn't prove the owner ([SecurityEngine.ownerProven]),
     * and nothing that erases or silences the record can be done.
     */
    fun holding(context: Context): Boolean = load(context) != null && heldBiometricChange(context, seenSeq(context)) != null

    /**
     * What Review > Clear may remove: up to [upTo], and nothing at all while a face or fingerprint
     * change is held (whoever made it could otherwise clear what happened around it).
     */
    fun clearableUpTo(context: Context, upTo: Long): Long =
        if (heldBiometricChange(context, seenSeq(context)) != null) 0L else upTo

    /** Still something new (held back, or newer than what was shown): the alert stays. */
    private fun cancelIfAllSeen(context: Context) {
        val newest = maxOf(_attempts.value.maxOfOrNull { it.seq } ?: 0L, ProtectionGaps.gaps.value.maxOfOrNull { it.seq } ?: 0L)
        if (seenSeq(context) >= newest) NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    /**
     * The first unseen face-or-fingerprint record less than [BIOMETRIC_HOLD_MS] old, if any. Its age
     * is told on the clock since boot within a boot, or the network's time; when neither can tell
     * (taken on the phone's own clock, before a restart), it's held until this boot has itself run
     * a day: a restart mustn't be a way to release it.
     */
    private fun heldBiometricChange(context: Context, seen: Long): Long? {
        // Its records must be there to be looked at: not read yet means not "nothing held".
        ProtectionGaps.load(context)
        val boot = bootCount(context)
        val since = elapsed()
        val now = TrustedClock.now()
        val onNet = TrustedClock.onNetworkTime()
        return ProtectionGaps.gaps.value
            .filter { it.isBiometricRecord && it.seq > seen }
            .filter {
                when {
                    it.boot == boot -> since - it.toElapsed < BIOMETRIC_HOLD_MS
                    it.net && onNet -> now - it.to < BIOMETRIC_HOLD_MS
                    else -> since < BIOMETRIC_HOLD_MS
                }
            }
            .minOfOrNull { it.seq }
    }

    private val ProtectionGaps.Gap.isBiometricRecord get() = kind.holds

    /**
     * What keeps the hold up until [heldUntil]: a face or fingerprint change, or BioKey reset (the
     * record held back longest, so the reason given goes with the time); null if none.
     */
    fun heldBy(context: Context): ProtectionGaps.Kind? = lastHeld(context)?.first?.kind

    /** When the last face-or-fingerprint record still held back stops being held, on [TrustedClock]; null if none. */
    fun heldUntil(context: Context): Long? = lastHeld(context)?.second

    /** The record still held back that is let go last, and when, on [TrustedClock]; null if none. */
    private fun lastHeld(context: Context): Pair<ProtectionGaps.Gap, Long>? {
        val seen = seenSeq(context)
        val first = heldBiometricChange(context, seen) ?: return null
        val boot = bootCount(context)
        val since = elapsed()
        val now = TrustedClock.now()
        val onNet = TrustedClock.onNetworkTime()
        // The last of them to be let go: the alert lasts until then.
        return ProtectionGaps.gaps.value
            .filter { it.isBiometricRecord && it.seq >= first }
            .map { gap ->
                gap to when {
                    gap.boot == boot -> now + (BIOMETRIC_HOLD_MS - (since - gap.toElapsed))
                    gap.net && onNet -> gap.to + BIOMETRIC_HOLD_MS
                    else -> now + (BIOMETRIC_HOLD_MS - since)
                }
            }
            .maxByOrNull { it.second }
    }

    /** Removes everything kept; returns it, for Undo. */
    fun clear(context: Context, upTo: Long = Long.MAX_VALUE): List<Attempt> {
        val p = load(context) ?: return emptyList()
        val limit = clearableUpTo(context, upTo)
        val old = synchronized(lock) {
            val (goes, stays) = _attempts.value.partition { it.seq <= limit }
            save(p, stays)
            goes
        }
        cancelIfAllSeen(context)
        return old
    }

    /** Puts back what [clear] removed (Undo), with anything recorded since. */
    fun restore(context: Context, attempts: List<Attempt>) {
        val p = load(context) ?: return
        synchronized(lock) { save(p, (_attempts.value + attempts).distinctBy { it.seq }.fresh(p, bootCount(context))) }
    }

    /**
     * The owner's choice. Off deletes what's kept unless [keepRecords] (a restored backup saying
     * "off" mustn't delete this phone's records); returns what was deleted, for Undo.
     */
    fun setEnabled(context: Context, on: Boolean, keepRecords: Boolean = false): List<Attempt> {
        val p = load(context) ?: return emptyList()
        _enabled.value = on
        _chosen.value = true
        p.edit { putBoolean(KEY_ENABLED, on).putBoolean(KEY_CHOSEN, true) }
        if (on) ensureChannel(context)
        return if (!on && !keepRecords) clear(context) else emptyList()
    }

    fun setScreenLockUnlocks(context: Context, on: Boolean) {
        val p = load(context) ?: return
        _screenLockUnlocks.value = on
        p.edit { putBoolean(KEY_SCREEN_LOCK_UNLOCKS, on) }
    }

    private fun save(p: SharedPreferences, list: List<Attempt>) {
        _attempts.value = list
        p.edit { putString(KEY_ATTEMPTS, serialize(list)) }
    }

    private fun serialize(list: List<Attempt>): String = JSONArray().apply {
        list.forEach {
            put(
                JSONObject().put("p", it.packageName).put("n", it.label).put("t", it.at).put("u", it.lastAt)
                    .put("f", it.failures).put("l", it.lockedOut).put("e", it.ending.name)
                    .put("q", it.seq).put("r", it.lastElapsed).put("b", it.boot).put("w", it.net)
            )
        }
    }.toString()

    private fun parse(json: String?): List<Attempt> {
        if (json.isNullOrEmpty()) return emptyList()
        val array = JSONArray(json)
        return (0 until array.length()).map { i ->
            array.getJSONObject(i).let {
                val at = it.getLong("t")
                Attempt(
                    it.getString("p"), it.optString("n").ifEmpty { it.getString("p") }, at, it.optLong("u", at),
                    it.optInt("f"), it.optBoolean("l"),
                    runCatching { Ending.valueOf(it.getString("e")) }.getOrDefault(Ending.NONE),
                    it.optLong("q"), it.optLong("r"), it.optInt("b", -1), it.optBoolean("w", true)
                )
            }
        }
    }

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        // Created, or updated: Android takes a new name and description, never touches the importance
        // the owner chose.
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.activity_channel_name), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.activity_channel_description)
                lockscreenVisibility = NotificationCompat.VISIBILITY_SECRET
            }
        )
    }

    /** Looks again in [delayMs]. */
    private fun scheduleNotification(app: Context, delayMs: Long) {
        main.removeCallbacksAndMessages(NOTIFY_TOKEN)
        main.postAtTime({ updateNotification(app) }, NOTIFY_TOKEN, SystemClock.uptimeMillis() + delayMs)
    }

    /**
     * Notifies what hasn't been: notifiable misses at least [OWNER_RETRY_MS] old, and times app
     * locking was off; each only once the phone has been unlocked since. A miss still inside its
     * retry window holds back nothing else, and is looked at again once it's out.
     */
    @VisibleForTesting
    internal fun updateNotification(app: Context) {
        val p = load(app) ?: return
        val since = elapsed()
        val boot = bootCount(app)
        val seen = p.getLong(KEY_SEEN_SEQ, 0L)
        val notified = p.getLong(KEY_NOTIFIED_SEQ, 0L)
        val presentSeq = p.getLong(KEY_PRESENT_SEQ, 0L)
        val repost = p.getBoolean(KEY_REPOST, false)
        fun retrying(a: Attempt) = a.boot == boot && since - a.lastElapsed < OWNER_RETRY_MS
        val notifiable = if (_enabled.value) _attempts.value.filter { it.notifiable && it.seq > seen } else emptyList()
        val retry = notifiable.filter { it.seq > notified && retrying(it) }
        if (retry.isNotEmpty()) scheduleNotification(app, OWNER_RETRY_MS - retry.minOf { since - it.lastElapsed } + 50L)
        // Ready to tell: not held back, and the phone unlocked since.
        val attempts = notifiable.filter { !(it.seq > notified && retrying(it)) && it.seq <= presentSeq }
        val gaps = ProtectionGaps.gaps.value.filter { it.seq > seen && it.seq <= presentSeq }
        val fresh = attempts.any { it.seq > notified } || gaps.any { it.seq > notified }
        if (repost) p.edit { putBoolean(KEY_REPOST, false) }
        if (attempts.isEmpty() && gaps.isEmpty()) return
        // Only query NotificationManager.activeNotifications when reposting an already-notified alert.
        if (!fresh) {
            if (!repost) return
            val showing = runCatching { app.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == NOTIFICATION_ID } }
                .getOrDefault(false)
            if (showing) return
        }
        val manager = NotificationManagerCompat.from(app)
        if (!manager.areNotificationsEnabled() || ownChannelMuted(app)) return
        ensureChannel(app)
        val res = app.resources
        // Everything not yet reviewed, not just what's new: a later miss doesn't hide an earlier gap.
        val offs = gaps.filter {
            it.kind == ProtectionGaps.Kind.SWITCHED_OFF || it.kind == ProtectionGaps.Kind.FORCE_STOPPED || it.kind == ProtectionGaps.Kind.DATA_CLEARED ||
                it.kind == ProtectionGaps.Kind.NO_SCREEN_LOCK
        }
        val title = when {
            gaps.isEmpty() -> res.getQuantityString(R.plurals.attempts_title, attempts.size, attempts.size)
            attempts.isEmpty() && offs.size == gaps.size -> res.getString(R.string.gaps_title)
            else -> res.getString(R.string.activity_title)
        }
        val text = res.getString(notificationText(attempts, gaps, offs, passphrase = runCatching { SecurityEngine.passphraseStandsIn(app) }.getOrDefault(false)))
        val open = PendingIntent.getActivity(
            app,
            NOTIFICATION_ID,
            FeatureLinks.openMainScreen(app),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // Which app is never said, and nothing at all shows on the phone's lock screen. It stays
        // (a tap opens BioKey without dismissing it) until everything in it has been reviewed ([markSeen]).
        val notification = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_biokey_mark)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(open)
            .setAutoCancel(false)
            .setSilent(!fresh)
            .build()
        try {
            manager.notify(NOTIFICATION_ID, notification)
            // Up to the oldest still held back, so a held-back miss is never skipped.
            val newest = maxOf(attempts.maxOfOrNull { it.seq } ?: 0L, gaps.maxOfOrNull { it.seq } ?: 0L)
            val upTo = (retry.minOfOrNull { it.seq - 1 } ?: Long.MAX_VALUE).coerceAtMost(newest)
            if (upTo > notified) p.edit { putLong(KEY_NOTIFIED_SEQ, upTo) }
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS revoked between the check and notify.
        }
    }

    /** What the alert says: the most serious unreviewed record, or what they all are. */
    @VisibleForTesting
    internal fun notificationText(
        attempts: List<Attempt>,
        gaps: List<ProtectionGaps.Gap>,
        offs: List<ProtectionGaps.Gap>,
        /** The owner's passphrase is asked for on locked apps, so a miss may have been a wrong one. */
        passphrase: Boolean = false
    ): Int =
        when {
            attempts.any { it.unanswered } && passphrase -> R.string.attempts_notification_text_passphrase
            attempts.any { it.unanswered } -> R.string.attempts_notification_text
            attempts.isNotEmpty() -> R.string.attempts_screen_lock_notification_text
            offs.isNotEmpty() -> R.string.gaps_notification_text
            gaps.any { it.kind == ProtectionGaps.Kind.BIOMETRICS_CHANGED || it.kind == ProtectionGaps.Kind.BIOMETRICS_REMOVED } ->
                R.string.biometrics_changed_notification_text
            gaps.any { it.kind == ProtectionGaps.Kind.SHIELD_ACCESS_REVOKED } -> R.string.shield_access_notification_text
            // Only records that aren't a change of protection: said as what they are.
            // One made within a day of a face or fingerprint change or a reset is recorded whatever
            // opened BioKey, so the alert for it doesn't say it was the screen lock.
            gaps.all { ProtectionGaps.Change.decode(it.detail)?.first == ProtectionGaps.Change.LOG_SHARED } ->
                if (gaps.any { ProtectionGaps.Change.duringHold(it.detail) }) R.string.log_shared_notification_text_held else R.string.log_shared_notification_text
            gaps.all { ProtectionGaps.Change.decode(it.detail)?.first == ProtectionGaps.Change.UNLOCK_PROOF_OFF } -> R.string.unlock_proof_off_notification_text
            // Switched off for apps is somebody's doing: it is said first, whatever else there is of this kind.
            gaps.any { ProtectionGaps.Change.decode(it.detail)?.first == ProtectionGaps.Change.BIOMETRIC_OFF_FOR_APPS } &&
                gaps.all { ProtectionGaps.Change.decode(it.detail)?.first?.fromScreenLock == false } -> R.string.biometric_off_for_apps_notification_text
            gaps.all { ProtectionGaps.Change.decode(it.detail)?.first == ProtectionGaps.Change.BIOMETRIC_UNAVAILABLE } -> R.string.biometric_unavailable_notification_text
            // A mix of those two: neither a change of protection.
            gaps.all { ProtectionGaps.Change.decode(it.detail)?.first.let { c -> c == ProtectionGaps.Change.LOG_SHARED || c?.fromScreenLock == false } } ->
                R.string.activity_recorded_notification_text
            gaps.any { ProtectionGaps.Change.duringHold(it.detail) } -> R.string.changes_notification_text_held
            else -> R.string.changes_notification_text
        }

    /** "3 tries didn't match", "locked out after 5 tries", "3 tries, then opened with your screen lock". */
    fun describe(context: Context, attempt: Attempt): String {
        val res = context.resources
        val tries = res.getQuantityString(R.plurals.attempts_tries, attempt.failures, attempt.failures)
        return when {
            attempt.ending == Ending.SCREEN_LOCK && attempt.failures == 0 && !attempt.lockedOut -> res.getString(R.string.attempts_screen_lock_only)
            attempt.ending == Ending.SCREEN_LOCK -> res.getString(R.string.attempts_opened_with_screen_lock, tries)
            attempt.ending == Ending.BIOMETRIC -> res.getString(R.string.attempts_opened_with_biometric, tries)
            attempt.ending == Ending.PASSPHRASE -> res.getString(R.string.attempts_opened_with_passphrase, tries)
            attempt.lockedOut && attempt.failures > 0 -> res.getString(R.string.attempts_locked_out_after, tries)
            attempt.lockedOut -> res.getString(R.string.attempts_locked_out)
            else -> res.getString(R.string.attempts_missed, tries)
        }
    }
}
