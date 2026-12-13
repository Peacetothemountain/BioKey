package com.android.BioKey.feature.main

import android.app.Application
import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.android.BioKey.R
import com.android.BioKey.core.security.ProtectionAlerts
import com.android.BioKey.core.security.ProtectionGaps
import com.android.BioKey.core.security.ScreenLockWatch
import com.android.BioKey.core.security.SecurityEngine
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.core.security.TrustedClock
import com.android.BioKey.core.security.UnlockAttempts
import com.android.BioKey.core.security.UnlockMethods
import com.android.BioKey.ui.theme.BioKeyMessages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What home's cards go by that Android and BioKey's own records say, rather than the vault's flows:
 * read off the main thread on every visit ([HomeViewModel.refresh]).
 */
internal data class HomeState(
    /** A strong face or fingerprint is set up: the attempts question and the Lock Settings card need one. */
    val hasStrongBiometric: Boolean,
    /** One of BioKey's alert channels is silenced in Android's settings. */
    val alertsMuted: Boolean,
    /** The owner stopped the reminders that app locking is off. Read again on every visit: an engine coming back clears it. */
    val remindersStopped: Boolean,
    /** The Lock Settings card put away; null until read, so the card doesn't flash in and out. */
    val lockSettingsDismissed: Boolean?,
    /**
     * A strong face or fingerprint could be added: the sensor is there, none is set up, and there
     * is a screen lock ([UnlockMethods.canAddStrongBiometric]). Home's "Add a fingerprint" card.
     */
    val canAddBiometric: Boolean = false,
    /** That card put away ("No thanks"); back once the screen lock is removed ([ScreenLockWatch]). Null until read. */
    val addBiometricDismissed: Boolean? = null,
    /** How many apps auto-sort locked as home first opened after setup: its card, until seen ([HomeViewModel.autoSortPassed]). */
    val autoSortLocked: Int = 0
)

/** What Review opens with: whether the owner is proven, and until when a face or fingerprint change is held. */
internal data class ReviewState(
    val ownerProven: Boolean,
    val heldUntil: Long?,
    /** The hold is BioKey's reset ([ProtectionGaps.Kind.DATA_CLEARED]), not a face or fingerprint change. */
    val heldByReset: Boolean = false
)

/**
 * Home's state from outside the vault ([HomeState]) and Review's ([ReviewState]), with the actions
 * that change them. Each starts from what this process already knows, so home's first frame shows
 * it rather than popping it in after a read.
 */
class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val app: Context get() = getApplication()

    private val _state = MutableStateFlow(
        HomeState(
            hasStrongBiometric = SecurityEngine.lastKnownEnrolledStrongBiometric() ?: false,
            alertsMuted = lastAlertsMuted ?: false,
            remindersStopped = lastRemindersStopped ?: false,
            lockSettingsDismissed = lastLockSettingsDismissed,
            autoSortLocked = lastAutoSortLocked ?: 0
        )
    )
    internal val state: StateFlow<HomeState> = _state.asStateFlow()

    /**
     * Looked at again, off the main thread: home calls this each time it's resumed, and cancels it
     * when paused.
     */
    fun refresh(): Job = viewModelScope.launch {
        coroutineScope {
            val prefsTask = async(Dispatchers.IO) {
                val prefs = homePrefs(app)
                val dismissed = prefs.getBoolean(KEY_LOCK_SETTINGS_DISMISSED, false).also { lastLockSettingsDismissed = it }
                val autoSorted = prefs.getInt(KEY_AUTO_SORT_NOTE, 0).also { lastAutoSortLocked = it }
                val stopped = ProtectionAlerts.remindersStopped(app).also { lastRemindersStopped = it }
                Triple(dismissed, autoSorted, stopped)
            }
            val securityTask = async(Dispatchers.IO) {
                val strong = UnlockAttempts.hasStrongBiometric(app)
                val muted = UnlockAttempts.channelMuted(app).also { lastAlertsMuted = it }
                // Past their 7 days, gone from the disk too.
                UnlockAttempts.prune(app)
                ProtectionGaps.prune(app)
                strong to muted
            }
            val lockWatchTask = async(Dispatchers.IO) {
                // The screen lock gone (or back) since: recorded, and home's card follows.
                ScreenLockWatch.check(app)
                val canAdd = UnlockMethods.canAddStrongBiometric(app)
                val dismissed = ScreenLockWatch.addBiometricDismissed(app)
                canAdd to dismissed
            }
            val (lockSettingsDismissed, autoSorted, remindersStopped) = prefsTask.await()
            val (strong, muted) = securityTask.await()
            val (canAdd, addBiometricDismissed) = lockWatchTask.await()
            // Single atomic emission avoids 5 cascading home-screen recompositions on every resume.
            _state.update {
                it.copy(
                    lockSettingsDismissed = lockSettingsDismissed,
                    autoSortLocked = autoSorted,
                    remindersStopped = remindersStopped,
                    hasStrongBiometric = strong,
                    alertsMuted = muted,
                    canAddBiometric = canAdd,
                    addBiometricDismissed = addBiometricDismissed
                )
            }
        }
    }

    /** "No thanks" on the "Add a fingerprint" card: away until the screen lock is next removed. */
    fun dismissAddBiometric() {
        _state.update { it.copy(addBiometricDismissed = true) }
        ScreenLockWatch.dismissAddBiometric(app)
    }

    /** "Remind me": only strengthens, so no authentication. */
    fun resumeReminders() {
        lastRemindersStopped = false
        ProtectionAlerts.resumeReminders(app)
        _state.update { it.copy(remindersStopped = false) }
    }

    /** "Stop reminding", once the owner has confirmed it. */
    fun stopReminders() {
        lastRemindersStopped = true
        ProtectionAlerts.stopReminders(app)
        ProtectionGaps.recordIfScreenLock(app, ProtectionGaps.Change.REMINDERS_STOPPED)
        _state.update { it.copy(remindersStopped = true) }
    }

    /** "Face or fingerprint only" turned on: the Lock Settings card comes back, even if put away before. */
    fun undismissLockSettings() {
        _state.update { it.copy(lockSettingsDismissed = false) }
        lastLockSettingsDismissed = false
        homePrefs(app).edit { remove(KEY_LOCK_SETTINGS_DISMISSED) }
    }

    /** The Lock Settings card's "Not now": put away until "Face or fingerprint only" is next turned on. */
    fun dismissLockSettings() {
        _state.update { it.copy(lockSettingsDismissed = true) }
        lastLockSettingsDismissed = true
        // Written in the background by SharedPreferences itself: nothing to cancel if home goes.
        homePrefs(app).edit { putBoolean(KEY_LOCK_SETTINGS_DISMISSED, true) }
    }

    /**
     * Auto-sort's pass over the whole list, as home opens, locked [locked] apps. The first pass
     * after setup ([markAutoSortNotePending]) is told on home, once; any other changes nothing.
     */
    fun autoSortPassed(locked: Int) {
        if (!autoSortNotePending(app)) return
        val count = locked.coerceAtLeast(0)
        lastAutoSortLocked = count
        _state.update { it.copy(autoSortLocked = count) }
        homePrefs(app).edit {
            remove(KEY_AUTO_SORT_NOTE_PENDING)
            if (count > 0) putInt(KEY_AUTO_SORT_NOTE, count) else remove(KEY_AUTO_SORT_NOTE)
        }
    }

    /** The auto-sort card put away: only by "Got it" (leaving home keeps it). Never back. */
    fun dismissAutoSortNote() {
        lastAutoSortLocked = 0
        _state.update { it.copy(autoSortLocked = 0) }
        homePrefs(app).edit { remove(KEY_AUTO_SORT_NOTE) }
    }

    /**
     * The calm offer on home now ([chooseOffer]): it keeps its place until answered or put away.
     * Kept for the process, so coming back to home (or a rotation) doesn't swap it for another.
     */
    internal var offerShowing: HomeOffer?
        get() = lastOfferShowing
        set(value) { lastOfferShowing = value }

    // ---- Review ------------------------------------------------------------------------------

    private val _review = MutableStateFlow<ReviewState?>(null)
    /** Review's state, worked out (off the main thread) before it opens, so it opens as it stays. */
    internal val review: StateFlow<ReviewState?> = _review.asStateFlow()

    /** Review being worked out: a second tap meanwhile does nothing. */
    private var opening: Job? = null

    private suspend fun lookAtReview() = withContext(Dispatchers.Default) {
        ReviewState(
            ownerProven = SecurityEngine.ownerProven(app),
            heldUntil = UnlockAttempts.heldUntil(app),
            heldByReset = UnlockAttempts.heldBy(app) == ProtectionGaps.Kind.DATA_CLEARED
        )
    }

    /** Works out Review's state, then [onOpen] (home shows it). */
    fun openReview(onOpen: () -> Unit) {
        if (opening != null) return
        opening = viewModelScope.launch {
            try {
                _review.value = lookAtReview()
                onOpen()
            } finally {
                // Only this opening's own guard: a cancelled one mustn't clear a newer one's.
                if (opening === coroutineContext[Job]) opening = null
            }
        }
    }

    /** Review open without its state (back after a rotation, say): worked out again. */
    fun restoreReview(onOpen: () -> Unit) {
        if (_review.value == null) openReview(onOpen)
    }

    /** Review closed. */
    fun closeReview() {
        _review.value = null
    }

    /**
     * Home left the screen: Review's state goes with it (and any opening under way), so Review
     * reopened afterwards (after a rotation, say) is worked out again.
     */
    fun forgetReview() {
        opening?.cancel()
        opening = null
        _review.value = null
    }

    /**
     * Review shows everything up to [shownUpTo]; it opened showing up to [openedAt]. Something new
     * while it's open: worked out again, so the note and buttons stay true (just worked out on
     * opening, otherwise). Then, if the owner is proven, what it shows counts as seen.
     */
    suspend fun reviewShowing(shownUpTo: Long, openedAt: Long) {
        val current = _review.value ?: return
        val now = if (shownUpTo == openedAt) current else lookAtReview()
        if (now != current) _review.value = now
        if (now.ownerProven) withContext(Dispatchers.Default) { UnlockAttempts.markSeen(app, shownUpTo) }
    }

    /** The hold ([heldUntil]) ends while Review is open: worked out again then. */
    suspend fun recheckWhenHoldEnds(heldUntil: Long?, shownUpTo: () -> Long) {
        val until = heldUntil ?: return
        delay((until - TrustedClock.now()).coerceAtLeast(0L) + 1_000L)
        val now = lookAtReview()
        _review.value = now
        // The owner proven now, with Review still open: what it shows counts as seen, as on opening.
        if (now.ownerProven) withContext(Dispatchers.Default) { UnlockAttempts.markSeen(app, shownUpTo()) }
    }

    /** Mark reviewed: on the application's scope, so it isn't stopped halfway by the screen going. */
    fun markReviewed(shownUpTo: Long) {
        val app = app
        appScope.launch(Dispatchers.Default) { UnlockAttempts.markSeen(app, shownUpTo) }
    }

    /** Clear what Review showed, with Undo. The application's context: this, and its Undo, outlive the screen. */
    fun clearReviewed(shownUpTo: Long) {
        val app = app
        appScope.launch {
            val (oldAttempts, oldGaps) = withContext(Dispatchers.Default) {
                UnlockAttempts.markSeen(app, shownUpTo)
                UnlockAttempts.clear(app, shownUpTo) to ProtectionGaps.clear(app, shownUpTo)
            }
            // Said only when something went.
            if (oldAttempts.isNotEmpty() || oldGaps.isNotEmpty()) {
                BioKeyMessages.show(app.getString(R.string.home_cleared), Icons.Rounded.Delete, actionLabel = app.getString(R.string.common_undo)) {
                    UnlockAttempts.restore(app, oldAttempts)
                    ProtectionGaps.restore(app, oldGaps)
                }
            }
        }
    }
}

/** The home screen's own small memory: cards the owner put away. */
internal fun homePrefs(context: Context) = context.getSharedPreferences("biokey_home", Context.MODE_PRIVATE)
internal const val KEY_LOCK_SETTINGS_DISMISSED = "lock_settings_dismissed"
/** Setup was shown: home's first auto-sort pass after it is told ([HomeViewModel.autoSortPassed]). */
internal const val KEY_AUTO_SORT_NOTE_PENDING = "auto_sort_note_pending"
/** How many apps that pass locked, while its card is still to be seen. */
internal const val KEY_AUTO_SORT_NOTE = "auto_sort_note"
@Volatile internal var lastAutoSortLocked: Int? = null
/** [HomeViewModel.offerShowing], for the process. */
@Volatile internal var lastOfferShowing: HomeOffer? = null

/**
 * Setup is showing (first run, or after BioKey's storage was cleared, which empties these
 * preferences too): the next auto-sort pass on home is the one setup said would come.
 */
internal fun markAutoSortNotePending(context: Context) {
    val prefs = homePrefs(context)
    if (!prefs.getBoolean(KEY_AUTO_SORT_NOTE_PENDING, false)) prefs.edit { putBoolean(KEY_AUTO_SORT_NOTE_PENDING, true) }
}

internal fun autoSortNotePending(context: Context) = homePrefs(context).getBoolean(KEY_AUTO_SORT_NOTE_PENDING, false)

/** [KEY_LOCK_SETTINGS_DISMISSED] as last read in this process: home's first frame, before it reads again. */
@Volatile internal var lastLockSettingsDismissed: Boolean? = null
/** Whether BioKey's alert channels were muted, and its reminders stopped, as last read: home's first frame. */
@Volatile internal var lastAlertsMuted: Boolean? = null
@Volatile internal var lastRemindersStopped: Boolean? = null
