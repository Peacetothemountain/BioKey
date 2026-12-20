package com.android.BioKey.feature.lock

import android.app.KeyguardManager
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.OutcomeReceiver
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.VisibleForTesting
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.android.BioKey.R
import com.android.BioKey.core.BioKeyExecutors
import com.android.BioKey.core.data.PasswordManager
import com.android.BioKey.core.diagnostics.DiagnosticLog
import com.android.BioKey.core.diagnostics.EngineTrace
import com.android.BioKey.core.security.LockStateTracker
import com.android.BioKey.core.security.OwnerPassphrase
import com.android.BioKey.core.security.SecurityEngine
import com.android.BioKey.core.security.ScreenLockWatch
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.core.security.UnlockAttempts
import com.android.BioKey.ui.security.WindowProtection
import com.android.BioKey.ui.theme.Haptics
import java.lang.ref.WeakReference
import kotlinx.coroutines.launch

/**
 * Covers a locked app (or a BioKey system-settings page) and hosts the system prompt until the
 * owner authenticates.
 *
 * Kept deliberately light (a [ComponentActivity] drawing [LockCoverView], no Compose, no fragments)
 * because it sits on the critical path: the prompt is requested the moment this window's first
 * frame is committed, which is also when the [InstantShieldOverlay] above it is removed (once the
 * window has the whole display: see [onCoverShown]).
 *
 * Not exported: only BioKey's own components can start it.
 */
class LockScreenActivity : ComponentActivity() {

    companion object {
        /** Passphrase checks: slow on purpose, so never on the main thread, and one at a time. */
        private val passphraseChecks = BioKeyExecutors.passphrase

        private const val TAG = "LockScreenActivity"
        const val EXTRA_LOCKED_PACKAGE = "extra_locked_package"
        const val EXTRA_SELF_PROTECTION = "extra_self_protection"
        /**
         * The user asked for this lock again (tapped the patch over the app's picture-in-picture
         * window, or over a window beside a smaller lock screen): a prompt they dismissed comes
         * back, rather than the cover only being brought to the front.
         */
        const val EXTRA_REPROMPT = "extra_reprompt"
        /**
         * Started as the phone locked (the screen off, a screensaver), for an app left on screen:
         * the cover waits behind the keyguard whatever it sees as it starts (a screensaver keeps
         * the screen on over the keyguard), so the phone's unlock uncovers the cover, not the app.
         */
        const val EXTRA_BEHIND_KEYGUARD = "extra_behind_keyguard"
        /** How long a cover in a window waits to be given the whole display before failing closed. */
        private const val FULLSCREEN_WAIT_MS = 1_500L
        /** The longest the shield waits for this screen to come in ([onCoverShown]), and over the keyguard. */
        private const val ENTRY_WAIT_MS = 600L
        private const val KEYGUARD_ENTRY_WAIT_MS = 1_000L
        /** Come in over the keyguard: how long its own transition is given to end. */
        private const val KEYGUARD_SETTLE_MS = 150L
        /**
         * How long a shield outlives a cover that sent the user Home: long enough for Home to be in
         * front, and well inside [LockStateTracker.ABANDONED_LOCK_COOLDOWN_MS], so it is still ours.
         */
        private const val HOME_SETTLE_MS = 500L

        /**
         * Whether a lock screen [inMultiWindow], its window at [window], leaves nothing of
         * [display] beside it: full screen, or a window at least as big as the display (one
         * that reaches past its edges still hides all of it).
         */
        internal fun coversDisplay(inMultiWindow: Boolean, window: Rect, display: Rect): Boolean =
            !inMultiWindow || window.contains(display)

        /**
         * Apps' [names] as one prompt names them: "X", "X and Y", "X, Y and Z", or "X, Y, Z and 2
         * other apps" (the rest counted, not named, so the title stays short).
         */
        internal fun appsNamed(res: Resources, names: List<String>): String = when (names.size) {
            0 -> ""
            1 -> names[0]
            2 -> res.getString(R.string.prompt_apps_two, names[0], names[1])
            3 -> res.getString(R.string.prompt_apps_three, names[0], names[1], names[2])
            else -> res.getQuantityString(R.plurals.prompt_apps_more, names.size - 3, names[0], names[1], names[2], names.size - 3)
        }

        /** The other locked apps on screen with [pkg], as the engine running sees them: see [BioKeyAccessibilityService.lockedAppsOnScreenWith]. */
        private fun lockedAppsOnScreenWith(pkg: String): List<String> =
            BioKeyAccessibilityService.lockedAppsOnScreenWith(pkg) ?: UsageWatchService.lockedAppsOnScreenWith(pkg) ?: emptyList()

        // Both are what the engines are told about the lock screen: recorded for a replay
        // (EngineTrace), unless a test sets them as a replay does ([setStateForTests]).
        @Volatile
        var isLockScreenResumed: Boolean = false
            private set(value) {
                if (value != field && !untraced) EngineTrace.record("l.resumed", if (value) 1 else 0)
                field = value
            }

        @Volatile
        var activeLockedTarget: String? = null
            private set(value) {
                if (value != field && !untraced) EngineTrace.record("l.target", value)
                field = value
            }

        @Volatile private var untraced = false

        /** When a lock screen last resumed ([SystemClock.uptimeMillis]): a start before it has arrived. */
        @Volatile
        var resumedAt: Long = 0L
            private set

        /**
         * Tests: the lock screen's state as the engines see it: up for [target] (or none), in front
         * if [resumed], resumed at [resumedAt] (null: unchanged). [traced] as the real activity is
         * (a test of the trace), or not, as a replay sets it.
         */
        @VisibleForTesting
        internal fun setStateForTests(
            target: String?,
            resumed: Boolean = target != null,
            resumedAt: Long? = null,
            traced: Boolean = false
        ) {
            untraced = !traced
            try {
                activeLockedTarget = target
                isLockScreenResumed = resumed
                resumedAt?.let { this.resumedAt = it }
            } finally {
                untraced = false
            }
        }

        /** Tests: the last resume forgotten (Robolectric's clock starts again for each test). */
        @VisibleForTesting
        internal fun forgetResumeForTests() = setStateForTests(activeLockedTarget, isLockScreenResumed, resumedAt = 0L)

        /**
         * The newest lock screen. A new one can start while the last one is still finishing: only
         * the newest may change the state above or lower the shield.
         */
        @Volatile private var current: WeakReference<LockScreenActivity>? = null
    }

    private val engine get() = SecurityEngine.INSTANCE
    private lateinit var vault: SecurityVault
    private lateinit var cover: LockCoverView

    @get:VisibleForTesting
    internal val coverForTests: LockCoverView get() = cover

    private var lockedPackage = ""
    private var isSelfProtection = false
    /** The prompt opens by itself once per showing; after a cancel the user taps Unlock. */
    private var promptAutoLaunched = false
    private var firstFrameCommitted = false

    /** Tests: the first frame drawn (Robolectric draws none), so what waits on it can go ahead. */
    @VisibleForTesting
    internal fun markFirstFrameForTests() {
        firstFrameCommitted = true
    }
    private var isPermanentLockout = false
    /** Left without unlocking: a shield an engine raised since is newer than this lock (see [onStop]). */
    private var leftWithoutUnlock = false
    /** See [showOverKeyguard]. */
    private var showsOverKeyguard = false
    /**
     * The keyguard was already locked when this cover went over it (an app over the keyguard: the
     * camera), and hasn't gone away since ([LockStateTracker.phoneUnlocks] then).
     */
    private var overKeyguardOnPurpose = false
    private var phoneUnlocksWhenOver = 0
    /**
     * Started as the phone locked ([EXTRA_BEHIND_KEYGUARD]) and not yet seen with the phone unlocked:
     * stopped meanwhile (under a screensaver, before the keyguard's own lock delay is up), it stays.
     */
    private var heldForPhoneLock = false
    /** Asked for the whole display ([askForWholeDisplay]); the shield stays up until it comes. */
    private var awaitingFullscreen = false
    /**
     * The newest shield this screen has taken over ([InstantShieldOverlay.currentGeneration]).
     * Leaving without an unlock lowers no newer one: an engine raised that since, because the app
     * came back (a quick switch, say), and it brings its own lock screen.
     */
    private var ownedShield = Long.MAX_VALUE
    /**
     * When this screen was created or last resumed ([SystemClock.elapsedRealtime]): a trip of
     * BioKey's own begun before then came up through it ([LockStateTracker.endOwnLockScreenHop]).
     */
    private var shownAt = 0L

    private val isCurrent get() = current?.get() === this

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (WindowProtection.isMotionEventObscured(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    /**
     * Other apps' overlays are hidden while this screen shows, except while a cover of
     * compatibility mode's must stay up over it (a locked app in picture-in-picture, which floats
     * above this screen too): Android through 15 hides BioKey's own overlays with the rest (16
     * leaves an app its own, where that fix is switched on), and the window would show over the
     * prompt. Touches through anything over this screen are dropped all the same ([dispatchTouchEvent]).
     */
    private val syncOverlayHiding: () -> Unit = {
        val hide = !InstantShieldOverlay.staysOverLockScreen
        if (hide != hidesOverlays) {
            hidesOverlays = hide
            WindowProtection.hideOtherOverlays(window, hide)
        }
    }
    private var hidesOverlays = true

    override fun onCreate(savedInstanceState: Bundle?) {
        WindowProtection.applyWindowProtections(this)
        syncOverlayHiding()
        noTransition(open = true)
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        InstantShieldOverlay.onCoverChanged = syncOverlayHiding
        shownAt = SystemClock.elapsedRealtime()
        vault = SecurityVault.getInstance(this)

        if (!readIntent(intent)) {
            finishSilently()
            return
        }
        heldForPhoneLock = intent.getBooleanExtra(EXTRA_BEHIND_KEYGUARD, false)
        showOverKeyguard(!heldForPhoneLock && coversAppOverKeyguard())

        cover = LockCoverView(this).apply {
            onUnlock = ::showPrompt
            onCancel = ::goHomeAndFinish
            onLockDevice = ::lockDeviceOrHome
            onUsePassphrase = ::openPassphrase
            setOnClickListener { onCoverTapped() }
            // Tappable, but never where a key press lands: the buttons are, when shown.
            isFocusable = false
        }
        bindCover()
        setContentView(cover)
        applyBarAppearance()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goHomeAndFinish()
        })
        LockStateTracker.addLockAllListener(onLockAll)
        // A screensaver ending: the broadcast saying so can come after this screen resumed under it,
        // with its hold and prompt held back. Seen to now, while resumed.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                LockStateTracker.screensaver.collect { showing ->
                    if (showing) return@collect
                    if (!isKeyguardLocked()) heldForPhoneLock = false
                    maybeAutoPrompt()
                }
            }
        }

        // The shield above us can go as soon as our identical cover is actually on screen.
        cover.viewTreeObserver.registerFrameCommitCallback {
            firstFrameCommitted = true
            onCoverShown()
        }
    }

    /** Applies an intent's target. Returns false if there is nothing left to protect. */
    private fun readIntent(intent: Intent): Boolean {
        val pkg = intent.getStringExtra(EXTRA_LOCKED_PACKAGE).orEmpty()
        val selfProtection = intent.getBooleanExtra(EXTRA_SELF_PROTECTION, false)
        if (pkg.isBlank()) return false
        // Nothing to unlock.
        if (!selfProtection && isTargetUnlocked(pkg)) return false
        lockedPackage = pkg
        activeLockedTarget = pkg
        isSelfProtection = selfProtection
        promptAutoLaunched = false
        isPermanentLockout = false
        // The shield up now is the one that brought this lock screen.
        ownedShield = InstantShieldOverlay.currentGeneration()
        return true
    }

    private fun isTargetUnlocked(pkg: String): Boolean {
        val lockedByHandoff = com.android.BioKey.core.security.HandoffMode.locksPackage(pkg, packageName)
        if (!lockedByHandoff && !vault.isProtectionActive()) return true
        val timeout = if (lockedByHandoff) com.android.BioKey.core.data.LockTimeoutMode.IMMEDIATE else vault.getTimeoutMode(pkg)
        return LockStateTracker.isAppUnlocked(pkg, timeout)
    }

    /** What this screen covers needs it no more: its app is unlocked, or its settings page allowed. */
    private fun isUnlocked() =
        if (isSelfProtection) LockStateTracker.isSelfProtectionGranted() else isTargetUnlocked(lockedPackage)

    private fun bindCover() {
        if (isSelfProtection) {
            cover.bind(getString(R.string.brand_name), null, isBioKey = true)
        } else if (vault.isDiscreetCoverEnabled()) {
            cover.bind("", null, isBioKey = false, accent = null, dark = null, discreet = true)
        } else {
            val pkg = lockedPackage
            val cached = AppInfoCache.get(pkg)
            val meta = if (cached == null) AppInfoCache.cachedMeta(pkg) else null
            // The icon's colour and launch scheme stay hot in meta even if bitmaps were trimmed.
            val label = cached?.label ?: meta?.label ?: AppInfoCache.cachedLabel(pkg)
            val initialAccent = cached?.accent ?: meta?.accent
            val initialDark = cached?.dark ?: meta?.dark
            // Light or dark as the app's own launch screen is, when known already (never looked up here).
            cover.bind(label.orEmpty(), cached?.icon, isBioKey = false, accent = initialAccent, dark = initialDark)
            // Never load on the way to the prompt: the name, icon and scheme follow as soon as they're ready.
            if (cached == null) AppInfoCache.load(this, pkg) { info ->
                if (!isFinishing && lockedPackage == pkg) {
                    if (label == null) cover.setLabel(info.label)
                    if (info.dark != initialDark) {
                        cover.setScheme(info.dark)
                        if (window != null) applyBarAppearance()
                    }
                    cover.setIcon(info.icon, info.accent)
                }
            }
        }
        cover.setActionsVisible(false)
        if (::cover.isInitialized && window != null) applyBarAppearance()
    }

    /**
     * Dark or light status and navigation bar icons to match the cover. The theme sets them at
     * launch; this screen handles dark-mode switches itself (configChanges), and the cover can be
     * dark or light as the locked app is, so it sets them again.
     */
    private fun applyBarAppearance() {
        val night = if (::cover.isInitialized) cover.isDark
        else (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).run {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }

    override fun onResume() {
        super.onResume()
        current = WeakReference(this)
        shownAt = SystemClock.elapsedRealtime()
        isLockScreenResumed = true
        resumedAt = SystemClock.uptimeMillis()
        // Not while a screensaver shows: during the keyguard's lock delay this screen can come
        // forward under it for a moment, which isn't the phone unlocked.
        if (!isKeyguardLocked() && !LockStateTracker.screensaverShowing) {
            heldForPhoneLock = false
            // Over the keyguard for an app that was over it (the camera): the phone is unlocked
            // now, so the next keyguard comes up over this cover like any other.
            showOverKeyguard(false)
        }
        activeLockedTarget = lockedPackage
        if (!isSelfProtection && isTargetUnlocked(lockedPackage)) {
            finishSilently()
            return
        }
        awaitEntryAgain()
        maybeAutoPrompt()
    }

    override fun onPause() {
        if (isCurrent) isLockScreenResumed = false
        super.onPause()
    }

    /** In front again with a screensaver gone (it held the prompt back): the prompt comes up now. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        awaitEntryAgain()
        maybeAutoPrompt()
    }

    /**
     * Shown again after being hidden ([onStop]), it waits to have come in before it prompts
     * ([onCoverShown]), but no opening transition says so when it comes back from behind the
     * keyguard (the phone unlocked over it), and its first frame was drawn long ago: it would
     * wait for ever, no prompt and no buttons, as the owner sees it. Its next frame is waited for
     * instead, and then at most [ENTRY_WAIT_MS].
     */
    private fun awaitEntryAgain() {
        if (!hiddenSinceEntered || entered || awaitingEntry || !firstFrameCommitted || isFinishing || !::cover.isInitialized) return
        hiddenSinceEntered = false
        whenCoverDrawn()
    }

    /** It had been drawn, and has been hidden since ([onStop]): only then is [awaitEntryAgain] needed. */
    private var hiddenSinceEntered = false

    /**
     * A tap anywhere on the cover asks again whenever no prompt is up (Android dismissed it, a
     * screensaver or the keyguard held it back): the owner is never left with a cover and no way
     * on but Back.
     */
    private fun onCoverTapped() {
        if (isFinishing || isPermanentLockout || engine.isAuthenticatingFor(lockedPackage)) return
        if (LockStateTracker.screensaverShowing || (isKeyguardLocked() && !showsOverKeyguard)) return
        // On screen, as the tap shows.
        if (!entered) onEntered()
        promptAutoLaunched = true
        showPrompt()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Already leaving: if the app is still in front, the engine's shield brings a new lock.
        if (isFinishing) return
        val newPkg = intent.getStringExtra(EXTRA_LOCKED_PACKAGE).orEmpty()
        val newSelfProt = intent.getBooleanExtra(EXTRA_SELF_PROTECTION, false)
        // Held for the phone's lock only for the app it was started for, and while that app isn't
        // over the keyguard itself: another app's lock (the camera, opened over the keyguard), or
        // the same app's opened there again (the camera left on screen as the phone locked, then
        // opened from the power button), is judged afresh.
        heldForPhoneLock = intent.getBooleanExtra(EXTRA_BEHIND_KEYGUARD, false) ||
            (heldForPhoneLock && newPkg == lockedPackage && newSelfProt == isSelfProtection && !isOverKeyguardNow(newPkg))
        // Once over the keyguard with its app, the cover stays there for it while the keyguard
        // does: that app's window can be gone from view by the next request, under this cover.
        val sameTarget = newPkg == lockedPackage && newSelfProt == isSelfProtection
        showOverKeyguard(!heldForPhoneLock && (coversAppOverKeyguard(newPkg) || (sameTarget && showsOverKeyguard && isKeyguardLocked())))
        if (newPkg == lockedPackage && newSelfProt == isSelfProtection) {
            // Same target brought to front again (e.g. over a trampoline): keep the running prompt.
            // Asked for on purpose: the prompt comes up again if it isn't up (the next maybeAutoPrompt).
            if (intent.getBooleanExtra(EXTRA_REPROMPT, false)) promptAutoLaunched = false
            if (firstFrameCommitted) whenCoverDrawn()
            return
        }
        engine.resetAuthenticatingStateFor(this)
        // Another app's lock now: a passphrase being typed, or checked, was for the one before.
        closePassphraseEntry()
        setIntent(intent)
        if (!readIntent(intent)) {
            // The new target needs no lock, but the one this screen covered is still locked.
            finishSilently(abandoned = true)
            return
        }
        bindCover()
        if (firstFrameCommitted) whenCoverDrawn()
    }

    override fun onStop() {
        if (isCurrent) isLockScreenResumed = false
        // Hidden: it comes in again when it's next shown.
        if (firstFrameCommitted) hiddenSinceEntered = true
        entered = false
        awaitingEntry = false
        if (::cover.isInitialized) cover.removeCallbacks(entryFallback)
        super.onStop()
        if (isChangingConfigurations) return
        // What was typed doesn't wait in memory behind another screen.
        closePassphraseEntry()
        // A trip BioKey's own session is on, this screen having come up over it, ends here, after
        // an unlock or not: closing back onto BioKey, its screen resumed first and ended it already;
        // anywhere else (an app the engine can't see among them) the session ends with it.
        if (isCurrent) LockStateTracker.endOwnLockScreenHop(shownAt)
        if (isFinishing) return
        // (The prompt's own PIN, pattern or password entry doesn't stop this screen: since
        // Android 11 it is part of the prompt's window, not a screen of its own over this one.)
        engine.resetAuthenticatingStateFor(this)
        // The screen went off, or the keyguard came up over the cover (Lockdown with the screen
        // on): keep the cover, behind the keyguard, so nothing of the app shows once the phone is
        // unlocked, and prompt again then.
        if (isScreenOff() || (isKeyguardLocked() && !showsOverKeyguard) || heldForPhoneLock || LockStateTracker.screensaverShowing) {
            promptAutoLaunched = false
            isPermanentLockout = false
            showOverKeyguard(false)
            return
        }
        if (!isUnlocked()) {
            // Not a Cancel or Back (those finish first): something came over this screen, maybe
            // the locked app itself, opening its main screen from the one it launched with.
            abandon(displaced = true)
            leftWithoutUnlock = true
            // An engine may have covered the app again since we were paused (it came straight
            // back, with the quick-switch gesture, say): that shield is newer than this lock and
            // stays, and its own checks bring the lock screen back. Ours is lowered: one still
            // waiting for our first frame, or for the whole display (its checks stop while we are
            // resumed, so it would stay up).
            dismissShield(ownedShield)
            finish()
            noTransition(open = false)
        }
    }

    override fun onDestroy() {
        LockStateTracker.removeLockAllListener(onLockAll)
        if (::cover.isInitialized) cover.removeCallbacks(fullscreenTimeout)
        if (InstantShieldOverlay.onCoverChanged === syncOverlayHiding) InstantShieldOverlay.onCoverChanged = null
        if (isCurrent) {
            isLockScreenResumed = false
            if (activeLockedTarget == lockedPackage) activeLockedTarget = null
            // As in onStop, for a screen that closed before it was ever shown (nothing to unlock).
            if (!isChangingConfigurations) LockStateTracker.endOwnLockScreenHop(shownAt)
            if (!isChangingConfigurations && !leftWithoutUnlock) dismissShield(if (isUnlocked()) Long.MAX_VALUE else ownedShield)
            current = null
        }
        engine.resetAuthenticatingStateFor(this)
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::cover.isInitialized) {
            cover.refreshPalette()
            applyBarAppearance()
        }
        onWindowingChanged()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        onWindowingChanged()
    }

    /** Calls [onCoverShown] once the cover's next frame is on screen. */
    private fun whenCoverDrawn() {
        cover.viewTreeObserver.registerFrameCommitCallback(::onCoverShown)
        cover.invalidate()
    }

    /**
     * Our cover is on screen. If it has the whole display, the shield above it can go and the
     * prompt come up. In split screen or a freeform or desktop window, the locked app may be on
     * screen beside it: the shield stays while the cover asks for the whole display. A shield held
     * over a window that floats above this screen ([InstantShieldOverlay.holdWhile]: picture-in-
     * picture, in compatibility mode) refuses to go: the prompt comes up over it.
     */
    private fun onCoverShown() {
        if (isFinishing) return
        // Whatever shield is over our target now waits for this cover: it is ours to lower.
        ownedShield = InstantShieldOverlay.currentGeneration()
        if (!hasWholeDisplay()) {
            askForWholeDisplay()
            return
        }
        // A frame drawn isn't a frame shown while this screen is still coming in (its opening
        // transition; over the keyguard, the keyguard's own first): the shield waits for that,
        // and the prompt for the shield.
        if (!entered) {
            if (!awaitingEntry) {
                awaitingEntry = true
                cover.postDelayed(entryFallback, if (showsOverKeyguard) KEYGUARD_ENTRY_WAIT_MS else ENTRY_WAIT_MS)
            }
            return
        }
        dismissShield()
        maybeAutoPrompt()
    }

    /** This screen has come in since it was last hidden ([onEnterAnimationComplete]): see [onCoverShown]. */
    private var entered = false
    private var awaitingEntry = false
    /** No word that it came in: taken to have, so the shield never waits on it for long. */
    private val entryFallback = Runnable { onEntered() }

    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        // Over the keyguard, its own transition can still be ending: a moment more.
        if (showsOverKeyguard && isKeyguardLocked()) cover.postDelayed(entryFallback, KEYGUARD_SETTLE_MS) else onEntered()
    }

    private fun onEntered() {
        if (entered || isFinishing) return
        entered = true
        cover.removeCallbacks(entryFallback)
        if (awaitingEntry) {
            awaitingEntry = false
            onCoverShown()
        }
    }

    /** Full screen, or a window as big as the display: nothing else can be on screen beside it. */
    private fun hasWholeDisplay() = coversDisplay(
        isInMultiWindowMode,
        windowManager.currentWindowMetrics.bounds,
        windowManager.maximumWindowMetrics.bounds
    )

    /**
     * Asks to turn this window into a full-screen one (freeform and desktop windows, Android 14
     * and later). Where that isn't possible, or not granted in time, fails closed: see [leaveExposed].
     */
    private fun askForWholeDisplay() {
        if (awaitingFullscreen) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            leaveExposed()
            return
        }
        awaitingFullscreen = true
        cover.postDelayed(fullscreenTimeout, FULLSCREEN_WAIT_MS)
        requestFullscreenMode(FULLSCREEN_MODE_REQUEST_ENTER, object : OutcomeReceiver<Void?, Throwable> {
            // Granted: the resize that follows ends the wait (onWindowingChanged).
            override fun onResult(result: Void?) = Unit
            override fun onError(error: Throwable) = runOnUiThread(::leaveExposed)
        })
    }

    private val fullscreenTimeout = Runnable { if (awaitingFullscreen) leaveExposed() }

    /**
     * Resized, or into or out of multi-window. Given the whole display, carry on; losing it once
     * the shield is down (the user made the cover a window, with the prompt up) fails closed.
     */
    private fun onWindowingChanged() {
        if (!firstFrameCommitted || isFinishing) return
        if (!hasWholeDisplay()) {
            if (!awaitingFullscreen) leaveExposed()
        } else if (awaitingFullscreen) {
            awaitingFullscreen = false
            cover.removeCallbacks(fullscreenTimeout)
            whenCoverDrawn()
        }
    }

    /**
     * The locked app may be on screen beside the cover: fail closed by going Home, which takes it
     * off screen. A shield still up stays until Home is in front.
     */
    private fun leaveExposed() {
        // The fullscreen request can answer after this screen was destroyed.
        if (isFinishing || isDestroyed) return
        DiagnosticLog.log("Lock screen for $lockedPackage didn't get the whole screen; went Home")
        abandon()
        leftWithoutUnlock = true
        goHome()
        val pkg = lockedPackage
        val owned = ownedShield
        // As in dismissShield: not if a newer lock screen, or a newer shield, has taken over by then.
        Handler(Looper.getMainLooper()).postDelayed({
            if (current?.get().let { it == null || it === this }) InstantShieldOverlay.dismiss(pkg, owned)
        }, HOME_SETTLE_MS)
        finish()
        noTransition(open = false)
    }

    private fun maybeAutoPrompt() {
        if (promptAutoLaunched || !firstFrameCommitted || !entered || awaitingFullscreen || isPermanentLockout || isFinishing) return
        if (!isLockScreenResumed || engine.isAuthenticatingFor(lockedPackage) || cover.isPassphraseEntryShowing) return
        // Never over a screensaver: it would take the tap meant to end it. Nor over the keyguard,
        // unless this cover is meant to be there (its app is): it would name the app there.
        if (LockStateTracker.screensaverShowing || (isKeyguardLocked() && !showsOverKeyguard)) return
        promptAutoLaunched = true
        showPrompt()
    }

    private fun showPrompt() {
        val pkg = lockedPackage
        val selfProtection = isSelfProtection
        // A device lock while the prompt is up ends every session, this one included.
        val generation = LockStateTracker.lockGeneration()
        // Other locked apps on screen with this one (split screen, another display): one prompt
        // names them all and unlocks them all, rather than one prompt after another — never bundling
        // an app whose effective authentication policy is stricter than [pkg]'s.
        val others = if (selfProtection) emptyList() else compatibleCoLockedApps(pkg)
        val name = if (selfProtection) getString(R.string.brand_name) else appsNamed(resources, (listOf(pkg) + others).map { AppInfoCache.quickLabel(this, it) })
        closePassphraseEntry()
        cover.setStatus(null, permanentLockout = false)
        cover.setActionsVisible(false)
        // A cover held over this screen (picture-in-picture in compatibility mode) follows suit.
        InstantShieldOverlay.onPrompt(pkg, showing = true)
        engine.showBiometricPrompt(
            activity = this,
            appName = name,
            packageName = pkg,
            passphraseEntry = true,
            onSuccess = {
                if (!selfProtection && SecurityEngine.requiresPassphraseSecondFactor(this, pkg)) {
                    InstantShieldOverlay.onPrompt(pkg, showing = false)
                    cover.setStatus(getString(R.string.prompt_two_factor_passphrase), permanentLockout = false)
                    cover.setPassphraseOffered(false)
                    cover.setActionsVisible(true)
                    openPassphrase(forSecondFactor = true, secondFactorGeneration = generation, secondFactorOthers = others)
                } else {
                    onAuthenticated(pkg, selfProtection, generation, others)
                }
            },
            onError = { code, message ->
                // "Use passphrase" on the prompt, or no face or fingerprint to ask for: its entry, on the cover.
                if (code == SecurityEngine.ERROR_USE_PASSPHRASE) {
                    InstantShieldOverlay.onPrompt(pkg, showing = false)
                    offerPassphrase()
                    // The buttons are what Back from the entry returns to.
                    cover.setActionsVisible(true)
                    return@showBiometricPrompt openPassphrase()
                }
                // No screen lock on the phone any more: nothing can check who this is, so the app
                // opens (recorded as a gap and said on home) rather than stay shut for good.
                if ((code == SecurityEngine.ERROR_NO_DEVICE_CREDENTIAL || code == SecurityEngine.ERROR_NO_BIOMETRICS) &&
                    ScreenLockWatch.letThroughWithoutScreenLock(this, pkg)
                ) {
                    InstantShieldOverlay.onPrompt(pkg, showing = false)
                    return@showBiometricPrompt onAuthenticated(pkg, selfProtection, generation, others)
                }
                if (!SecurityEngine.isUserCancel(code)) DiagnosticLog.log("Unlock prompt for $pkg: error $code")
                isPermanentLockout = code == SecurityEngine.ERROR_LOCKOUT_PERMANENT
                val text = when {
                    SecurityEngine.isUserCancel(code) -> null
                    isPermanentLockout -> getString(R.string.prompt_lockout_permanent)
                    code == SecurityEngine.ERROR_NO_DEVICE_CREDENTIAL -> getString(R.string.lock_needs_screen_lock)
                    else -> message.toString()
                }
                cover.setStatus(text, isPermanentLockout)
                offerPassphrase()
                cover.setActionsVisible(true)
                // A cover held over this screen hides it: it says the same.
                InstantShieldOverlay.onPrompt(pkg, showing = false, message = text, permanentLockout = isPermanentLockout)
            }
        )
    }

    private fun onAuthenticated(pkg: String, selfProtection: Boolean, generation: Int, others: List<String> = emptyList()) {
        if (selfProtection) {
            if (LockStateTracker.lockGeneration() != generation) return unlockVoided()
            LockStateTracker.setSelfProtectionGranted(granted = true, visitedGuardedScreen = true)
        } else {
            EngineTrace.record("u.unlock", pkg)
            if (!LockStateTracker.onAppUnlocked(pkg, generation)) return unlockVoided()
            // The others the prompt named, still locked: unlocked by it too, but only once seen on
            // screen (the split screen this lock screen hid forming again), never one that isn't.
            for (other in others) {
                if (!LockDecisionCoordinator.isEffectivelyLocked(this, vault, other) ||
                    LockStateTracker.isAppUnlocked(other, LockDecisionCoordinator.timeoutMode(vault, packageName, other))
                ) continue
                EngineTrace.record("u.named", other)
                LockStateTracker.nameAlongside(other, generation)
                DiagnosticLog.log("$other named with $pkg by the same prompt: unlocked once it's on screen")
            }
        }
        LockStateTracker.clearRegularLockPending(pkg)
        finishSilently()
    }

    /** Effective auth strictness rank: 1 = any/PIN, 2 = biometric-only, 3 = biometric + passphrase 2FA. */
    private fun effectiveAuthRank(pkg: String): Int = when {
        SecurityEngine.requiresPassphraseSecondFactor(this, pkg) -> 3
        SecurityEngine.biometricOnlyRequestedFor(this, pkg) -> 2
        else -> 1
    }

    /** Co-visible locked apps whose auth policy is no stricter than [pkg]'s (so bundling cannot bypass stricter policies). */
    private fun compatibleCoLockedApps(pkg: String): List<String> {
        val rank = effectiveAuthRank(pkg)
        return lockedAppsOnScreenWith(pkg).filter { effectiveAuthRank(it) <= rank }.take(2)
    }

    /** "Use passphrase" is among the cover's buttons when the passphrase is a standalone way in for this target. */
    private fun offerPassphrase() {
        val pkg = if (isSelfProtection) packageName else lockedPackage
        val offered = SecurityEngine.passphraseStandsIn(this, pkg) &&
            (!SecurityEngine.requiresPassphraseSecondFactor(this, pkg) || !SecurityEngine.hasStrongBiometric(this))
        cover.setPassphraseOffered(offered)
    }

    /**
     * One opening of the passphrase's entry: what it would unlock, and the wrong tries it saw (the
     * failed-unlock record they went to, and how many were its own, which a right one after them
     * shows were the owner's). A check answers for the entry it was typed into only: closed since,
     * or this screen now another app's, its answer opens nothing.
     */
    private class PassphraseEntry(val pkg: String, val selfProtection: Boolean, val generation: Int, val others: List<String>) {
        var record: Long? = null
        val misses = mutableMapOf<Long, Int>()
    }

    private var passphraseEntry: PassphraseEntry? = null

    /** Puts the entry away, if it's open: whatever is still being checked for it no longer counts. */
    private fun closePassphraseEntry() {
        passphraseEntry = null
        if (::cover.isInitialized) cover.hidePassphraseEntry()
    }

    /**
     * The passphrase's entry, on the cover: from "Use passphrase" (on the prompt or the cover), or
     * straight away where no face or fingerprint can be asked for. A wait still running from
     * earlier misses shows at once.
     */
    private fun openPassphrase() = openPassphrase(forSecondFactor = false)

    private fun openPassphrase(
        forSecondFactor: Boolean,
        secondFactorGeneration: Int = LockStateTracker.lockGeneration(),
        secondFactorOthers: List<String>? = null
    ) {
        val targetForPolicy = if (isSelfProtection) packageName else lockedPackage
        val standaloneAllowed = SecurityEngine.passphraseStandsIn(this, targetForPolicy) &&
            (!SecurityEngine.requiresPassphraseSecondFactor(this, targetForPolicy) || !SecurityEngine.hasStrongBiometric(this))
        val allowed = forSecondFactor || standaloneAllowed
        if (isFinishing || isDestroyed || !allowed) return
        val pkg = lockedPackage
        val selfProtection = isSelfProtection
        // A cover held over this lock screen (compatibility mode, the app still showing in a small
        // window it won't leave) would sit over the entry, which couldn't be reached under it, and
        // standing the cover down to type would show the app. Said on the cover instead: closing
        // the small window lets the app be opened the usual way, where the entry can be used.
        if (InstantShieldOverlay.staysOverLockScreen) {
            engine.resetAuthenticatingStateFor(this)
            InstantShieldOverlay.onPrompt(pkg, showing = false, message = getString(R.string.cover_held_passphrase))
            return
        }
        // As for a prompt: a device lock while the entry is up ends every session, this one included.
        val entry = PassphraseEntry(
            pkg, selfProtection, if (forSecondFactor) secondFactorGeneration else LockStateTracker.lockGeneration(),
            secondFactorOthers ?: if (selfProtection) emptyList() else compatibleCoLockedApps(pkg)
        )
        engine.resetAuthenticatingStateFor(this)
        if (!forSecondFactor) cover.setStatus(null, permanentLockout = false)
        passphraseEntry = entry
        cover.showPassphraseEntry(
            onSubmit = { typed -> checkPassphrase(typed, entry) },
            // Backed out of: a check still running for it opens nothing.
            onDismiss = { if (passphraseEntry === entry) passphraseEntry = null }
        )
        val wait = OwnerPassphrase.waitRemainingMs(this)
        if (wait > 0L) cover.setPassphraseWait(SystemClock.elapsedRealtime() + wait)
    }

    /** Checks what was typed, off the main thread (it is slow on purpose), and unlocks on a match only. */
    private fun checkPassphrase(typed: CharArray, entry: PassphraseEntry) {
        if (passphraseEntry !== entry) return typed.fill('\u0000')
        cover.setPassphraseBusy(true)
        val app = applicationContext
        val pkg = entry.pkg
        val name = if (entry.selfProtection) getString(R.string.brand_name) else AppInfoCache.quickLabel(this, pkg)
        passphraseChecks.execute {
            val outcome = try {
                OwnerPassphrase.verify(app, typed)
            } catch (_: Exception) {
                OwnerPassphrase.Outcome.Mismatch(0L)
            } finally {
                typed.fill('\u0000')
            }
            runOnUiThread {
                // Counted and recorded whatever became of this screen meanwhile.
                when (outcome) {
                    is OwnerPassphrase.Outcome.Mismatch -> UnlockAttempts.onBiometricFailed(app, pkg, name, entry.record, passphrase = true)?.let { id ->
                        entry.record = id
                        entry.misses[id] = (entry.misses[id] ?: 0) + 1
                    }
                    OwnerPassphrase.Outcome.Match ->
                        UnlockAttempts.onUnlocked(app, pkg, name, biometric = false, ownMisses = entry.misses, passphrase = true)
                    else -> Unit
                }
                // Only for the entry it was typed into, still open, on the screen still covering that app.
                if (passphraseEntry !== entry || isFinishing || isDestroyed || !cover.isPassphraseEntryShowing ||
                    pkg != lockedPackage || entry.selfProtection != isSelfProtection
                ) return@runOnUiThread
                cover.setPassphraseBusy(false)
                when (outcome) {
                    OwnerPassphrase.Outcome.Match -> {
                        Haptics.unlock(cover)
                        LockStateTracker.noteUnlockingWith("the passphrase")
                        closePassphraseEntry()
                        onAuthenticated(pkg, entry.selfProtection, entry.generation, entry.others)
                    }
                    is OwnerPassphrase.Outcome.Mismatch -> {
                        Haptics.reject(cover)
                        cover.setPassphraseError(getString(R.string.lock_passphrase_wrong))
                        if (outcome.waitMs > 0L) cover.setPassphraseWait(SystemClock.elapsedRealtime() + outcome.waitMs)
                    }
                    is OwnerPassphrase.Outcome.Wait -> cover.setPassphraseWait(SystemClock.elapsedRealtime() + outcome.waitMs)
                    // Removed meanwhile (in BioKey, on another display): back to the buttons, without it.
                    OwnerPassphrase.Outcome.NotSet -> {
                        closePassphraseEntry()
                        offerPassphrase()
                    }
                }
            }
        }
    }

    /**
     * Every session ended while the prompt was up (the phone was locked, say), so this unlock
     * doesn't count: the app stays covered until the owner unlocks it again.
     */
    private fun unlockVoided() {
        closePassphraseEntry()
        cover.setStatus(null, permanentLockout = false)
        offerPassphrase()
        cover.setActionsVisible(true)
        InstantShieldOverlay.onPrompt(lockedPackage, showing = false)
    }

    /**
     * "Lock screen", after too many misses. Android locks the phone a moment after it's asked, so
     * the cover stays up meanwhile (closed now, the app would show until the keyguard draws), and
     * is then a cover behind the keyguard like any other ([onStop]): the lockout is forgotten and
     * it asks again once the phone is unlocked. Where the phone can't be locked from here
     * (compatibility mode), Home.
     */
    private fun lockDeviceOrHome() {
        if (BioKeyAccessibilityService.lockDevice()) return
        abandon()
        goHome()
        finishSilently(abandoned = true)
    }

    /**
     * Bookkeeping when the user walks away from the lock without authenticating, or ([displaced])
     * something else comes over it ([LockStateTracker.markLockDisplaced]).
     */
    private fun abandon(displaced: Boolean = false) {
        DiagnosticLog.log("Lock screen for $lockedPackage ${if (displaced) "covered by another screen" else "left"} without unlocking")
        EngineTrace.record(if (displaced) "u.displaced" else "u.abandon", lockedPackage)
        if (displaced) LockStateTracker.markLockDisplaced(lockedPackage) else LockStateTracker.markLockAbandoned(lockedPackage)
        if (isSelfProtection) LockStateTracker.clearSelfProtection()
    }

    private fun goHomeAndFinish() {
        abandon()
        if (!isSelfProtection || !BioKeyAccessibilityService.dismissSelfProtection()) goHome()
        finishSilently(abandoned = true)
    }

    /**
     * Closes without a transition. [abandoned]: left without an unlock, so a shield newer than
     * [ownedShield] stays; after an unlock (or with nothing to unlock) any shield over the app goes.
     */
    private fun finishSilently(abandoned: Boolean = false) {
        dismissShield(if (abandoned) ownedShield else Long.MAX_VALUE)
        finish()
        noTransition(open = false)
    }

    /**
     * Lowers the shield over our target if it is no newer than [upToGeneration], unless a newer
     * lock screen has taken over from us.
     */
    private fun dismissShield(upToGeneration: Long = Long.MAX_VALUE) {
        if (!isCurrent) return
        EngineTrace.record("l.dismiss", lockedPackage)
        InstantShieldOverlay.dismiss(lockedPackage, upToGeneration)
    }

    /**
     * Whether the cover may show over the keyguard: only while covering a locked app that is
     * itself over the keyguard (the camera, say). Anywhere else the keyguard stays on top, so
     * whoever picks up the phone sees neither the app's name nor a prompt for it, and the cover
     * waits behind the keyguard until the phone is unlocked.
     */
    private fun showOverKeyguard(show: Boolean) {
        // Asked again on every new intent, usually with no change (off, as the manifest leaves
        // it): each call makes the system work out again what shows over the keyguard.
        if (show == showsOverKeyguard) return
        showsOverKeyguard = show
        overKeyguardOnPurpose = show && isKeyguardLocked()
        phoneUnlocksWhenOver = LockStateTracker.phoneUnlocks
        setShowWhenLocked(show)
    }

    /**
     * Every session just ended. If that is because the phone was locked with the screen on
     * (Lockdown), the keyguard must come up over the cover. Can run on any thread.
     */
    private val onLockAll: () -> Unit = {
        // Not a cover put over the keyguard on purpose, for an app that is itself over it (the
        // camera): that one stays, as its app does.
        runOnUiThread {
            val stillOnPurpose = overKeyguardOnPurpose && LockStateTracker.phoneUnlocks == phoneUnlocksWhenOver
            if (!isDestroyed && isKeyguardLocked() && !stillOnPurpose) showOverKeyguard(false)
        }
    }

    private fun isKeyguardLocked() = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /**
     * The keyguard is up with the screen on, and the app this covers is on display: it can only be
     * over the keyguard (the camera, say). With the screen off, it's an app left on screen as the
     * phone locked; started while locked by something else (a notification's action, say), it
     * waits behind the keyguard for the phone to be unlocked. Either way its cover waits there too
     * (see [showOverKeyguard]). In compatibility mode, which can't see windows, an app only ever
     * comes forward while locked over the keyguard.
     */
    private fun coversAppOverKeyguard(pkg: String = lockedPackage) = isKeyguardLocked() && !isScreenOff() &&
        BioKeyAccessibilityService.hasScreenShowing(pkg) != false

    /**
     * [pkg] is on display over the keyguard now, as the accessibility engine has seen (compatibility
     * mode can't tell: no).
     */
    private fun isOverKeyguardNow(pkg: String) = isKeyguardLocked() && !isScreenOff() &&
        !LockStateTracker.screensaverShowing && BioKeyAccessibilityService.hasScreenShowing(pkg) == true

    private fun isScreenOff() = getSystemService(PowerManager::class.java)?.isInteractive == false

    private fun noTransition(open: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(if (open) OVERRIDE_TRANSITION_OPEN else OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
