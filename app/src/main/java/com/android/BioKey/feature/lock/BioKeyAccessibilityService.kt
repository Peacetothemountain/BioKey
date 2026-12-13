package com.android.BioKey.feature.lock

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.android.BioKey.core.data.PasswordManager
import com.android.BioKey.core.diagnostics.DiagnosticLog
import com.android.BioKey.core.diagnostics.EngineTrace
import com.android.BioKey.core.diagnostics.LatencyMarks
import com.android.BioKey.core.security.LockStateTracker
import com.android.BioKey.core.security.ProtectionAlerts
import com.android.BioKey.core.security.ProtectionEngine
import com.android.BioKey.core.security.SecurityEngine
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.feature.main.MainActivity
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.android.BioKey.core.bestEffort

/**
 * Enforcement engine: covers locked apps with [LockScreenActivity] until the owner authenticates.
 *
 * Two inputs, two jobs:
 * - Window *events* say "this app just came to the front". They are the fast path: a locked app
 *   that isn't unlocked gets the [InstantShieldOverlay] immediately, before anything else runs.
 * - The window *list* says which apps are actually on screen. Sessions are driven only by it
 *   ([reconcile]): an unlocked app stays unlocked while any of its windows is visible, whatever
 *   else pops up over it (dialogs, sheets, keyboards, chat heads, assistants, refreshes), and it
 *   only counts as left once its windows are gone for [SessionRules.LEAVE_CONFIRM_MS].
 *
 * Windows a full-screen cover can't stay over (picture-in-picture, a window beside the lock
 * screen, another display) get a [WindowMask] patch of their own.
 *
 * Also guards BioKey itself (self-protection): Settings/installer screens that could disable or
 * uninstall BioKey require authentication while self-protection is on.
 */
class BioKeyAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "BioKeyA11yService"
        /** How long a cover for an app that provides the screensaver waits to tell the two apart. */
        private const val SCREENSAVER_SETTLE_MS = 300L
        /** A window taken for a screensaver's ([isScreensaverWindow]) is a screensaver's only if one starts this soon. */
        private const val SCREENSAVER_WINDOW_MS = 3_000L
        /** How long an app seen on display is taken to still be there for [hasScreenShowing]. */
        private const val ON_DISPLAY_MEMORY_MS = 3_000L
        /** A locked app come forward with the keyguard up is looked for on display this often, this many times ([awaitOverKeyguard]). */
        private const val OVER_KEYGUARD_CHECK_MS = 50L
        private const val OVER_KEYGUARD_CHECKS = 18
        private const val MAX_ACTIVITY_WINDOWS = 256
        /** SystemUI's windows over an app (its dream overlay, its hub) never make it the app left on screen. */
        private const val SYSTEM_UI = "com.android.systemui"
        /** A prompt's content, to keep patches off it: the room left around it, and how many of its nodes are looked at. */
        private const val PROMPT_MARGIN_DP = 16
        private const val PROMPT_NODES = 200

        /** Coalesces window churn (animations, transitions) into one visibility pass. */
        private const val RECONCILE_DELAY_MS = 150L

        /** A visibility pass that failed is tried again this many times, each wait twice the last. */
        private const val RECONCILE_RETRIES = 5

        /** How long a cover raised by a tap waits for the tapped app's window (cold starts). */
        private const val PREDICTION_WAIT_MS = 3_000L


        /** After an unlock, how long an unreadable window that opens is taken to be the unlocked app's. */
        private const val UNLOCK_ATTRIBUTION_MS = 2_000L

        /**
         * A lock screen started this recently, and not resumed yet, isn't started again by another
         * event ([launchLockScreen]); the shield's own checks (after 60 ms, then every 700 ms) do.
         */
        private const val LAUNCH_REPEAT_MS = 300L

        /** How many unreadable windows are remembered as some app's ([attributedWindows]). */
        private const val MAX_ATTRIBUTED_WINDOWS = 16

        /** An app covered this recently is taken to be on screen with the one whose prompt is asked for ([lockedOnScreenWith]). */
        private const val COVERED_WITH_MS = 3_000L

        /** With no cover up to check, how long a lock screen has to come up before its app is sent Home ([raiseShield]). */
        private const val LOCK_SCREEN_CHECK_MS = 1_000L

        /** How long an app over the keyguard has for its events to name its screen the lock-screen camera's ([awaitKeyguardScreen]). */
        private const val KEYGUARD_SCREEN_WAIT_MS = 500L

        /** With sessions kept through a screen-off, how often the phone is asked whether it has locked ([checkPhoneLockInTheDark]). */
        private const val PHONE_LOCK_CHECK_MS = 2_000L
        /** Upper bound for [checkPhoneLockInTheDark] once Smart Lock is confirmed holding the phone unlocked. */
        private const val PHONE_LOCK_CHECK_MAX_MS = 15_000L

        /** Window events, always on. Clicks and content changes only while needed: see [applyEventTypes]. */
        private const val BASE_EVENT_TYPES = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED

        /** Tags the checks that run when an abandoned lock's cooldown ends. */
        private val ABANDON_TOKEN = Any()

        private val runningState = MutableStateFlow(false)

        /** [isRunning], to follow: what BioKey says about protection changes as the service connects or stops. */
        val running: StateFlow<Boolean> = runningState.asStateFlow()

        var isRunning: Boolean
            get() = runningState.value
            private set(value) {
                runningState.value = value
            }

        @Volatile private var activeService: BioKeyAccessibilityService? = null

        /** BioKey's prompt has handed over to the device PIN, pattern or password screen (only while a prompt is up). */
        @Volatile
        var isConfirmingDeviceCredential: Boolean = false
            get() = field && SecurityEngine.INSTANCE.isAuthenticating()
            private set

        /** How long BioKey's own screen has to come back after the phone's PIN screen has gone ([credentialScreenGone]). */
        private const val OWN_RETURN_MS = 1_500L

        fun lockDevice(): Boolean {
            return activeService?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) ?: false
        }

        /**
         * Whether [pkg] has had a screen of its own on display since the screen last went off, just
         * now or moments ago, as far as the service can tell (null while it isn't running or can't
         * read the windows): an app over the keyguard (the camera) has, though its window leaves
         * the list as its lock screen starts; one started behind it, waiting for the phone to be
         * unlocked, hasn't. Main thread only.
         */
        fun hasScreenShowing(pkg: String): Boolean? = activeService?.isOnDisplay(pkg)

        /**
         * The other locked apps on screen with [pkg], none of them unlocked: the other half of a
         * split screen (hidden under [pkg]'s lock screen, or patched beside it), windows on another
         * display. [pkg]'s lock screen asks for them all at once. Null while the service isn't
         * running. Main thread only.
         */
        fun lockedAppsOnScreenWith(pkg: String): List<String>? = activeService?.lockedOnScreenWith(pkg)

        fun dismissSelfProtection(): Boolean {
            val svc = activeService ?: return false
            svc.navigateBackFromGuardedSelfProtection()
            return true
        }

        fun isServiceEnabled(context: Context): Boolean {
            if (isRunning) return true
            val expected = ComponentName(context, BioKeyAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?: return false
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == expected }
        }

        const val SELF_PROTECTION_PENDING_KEY = "biokey:self-protection"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var vault: SecurityVault
    private lateinit var shield: InstantShieldOverlay
    /** Patches over windows a full-screen cover can't stay over: see [MaskController]. */
    private lateinit var maskControl: MaskController
    private lateinit var labels: AppLabels
    /** Only in builds with self-protection: the Play build never reads Settings' pages. */
    private var selfProtection: SelfProtectionDetector? = null
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val power by lazy { getSystemService(PowerManager::class.java) }
    /** The title BioKey's own windows go by (its name): they can't be read, but must never be taken for another app's. */
    private var ownTitle: String? = null

    /** The app most recently brought to the front by a window event. */
    private var foregroundPackage: String? = null
        set(value) {
            // A screensaver's windows (an app's package, for Photos' or the Clock's) say nothing
            // about the app on screen: kept as it was until it ends.
            if (value != null && LockStateTracker.screensaverShowing) return
            if (value != null && value != SYSTEM_UI) appBeforeScreensaver = value
            field = value
        }
    /** The app in front before SystemUI (its dream overlay, its hub) came over it. */
    private var appBeforeScreensaver: String? = null

    /** The window in front is a home screen's, whatever the last window event said. */
    private fun frontIsLauncher(): Boolean =
        runCatching { windowList()?.let(::frontWindow)?.let(::packageOf)?.let(::isLauncher) }.getOrNull() == true

    /**
     * The app on screen as the phone locked: under a screensaver, the one it came over (a
     * screensaver's own windows never become the app in front: [isScreensaverWindow]).
     */
    private fun appLeftOnScreen(): String? {
        val front = foregroundPackage?.takeIf { it != SYSTEM_UI } ?: appBeforeScreensaver
        // BioKey's own screen in front, beside another app (split screen): that one.
        if (front == packageName) {
            return lastAppsOnScreen.firstOrNull { it != packageName && it != SessionRules.UNIDENTIFIED_APP && !isLauncher(it) && needsCover(it) }
                ?: lastAppsOnScreen.firstOrNull { it != packageName && it != SessionRules.UNIDENTIFIED_APP && !isLauncher(it) } ?: front
        }
        return front
    }

    /** The apps on screen at the last visibility pass. */
    private var lastAppsOnScreen: List<String> = emptyList()

    /**
     * The locked apps on screen at the last visibility pass made with no lock screen of BioKey's
     * up: what a lock screen, once up, hides under it ([lockedOnScreenWith]).
     */
    private var lockedOnScreen: Set<String> = emptySet()

    /**
     * Accessibility window id -> owning package, learned from window events. Google Password
     * Manager's own windows are under its virtual package ([resolveForegroundPackage]).
     */
    private val windowPackages = HashMap<Int, String>()
    /** Accessibility window id -> window type, to tell an app's floating windows from its screens. */
    private val windowTypes = HashMap<Int, Int>()
    /**
     * Unreadable windows (apps that hide them from accessibility services send no window events)
     * taken to be an app's because they opened right after a tap on it or its unlock. Kept while
     * such a window is off screen, unlike [windowPackages]: it could never be learned again.
     */
    private val attributedWindows = object : LinkedHashMap<Int, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?) = size > MAX_ATTRIBUTED_WINDOWS
    }
    /** Last activity class seen per package (to recognise custom tabs as helpers). */
    private val lastClassByPackage = HashMap<String, String>()

    /** A launch predicted from a tap (package, when), until its window shows up: see [attributeUnreadable]. */
    private var expectedLaunch: Pair<String, Long>? = null
    /** Whether the tap behind [expectedLaunch] named that one locked app only (not a work and a personal copy, say). */
    private var expectedUniquely = false
    /** Living alongside Android's own App lock: its cover, its prompt, and apps that got through it. */
    @VisibleForTesting
    internal val androidLock = AndroidAppLockWatch(this, mainHandler, object : AndroidAppLockWatch.Host {
        override fun windowList() = this@BioKeyAccessibilityService.windowList()
        override fun knownPackage(windowId: Int) = windowPackages[windowId]
        override fun isLocked(pkg: String) = vault.isAppLocked(pkg)
        override fun isUnlocked(pkg: String) = LockStateTracker.isAppUnlocked(pkg, vault.getTimeoutMode(pkg))
        override fun isBiometricOnly() = vault.isBiometricOnly()
        override fun lowerTapCover(now: Long) = this@BioKeyAccessibilityService.lowerTapCover(now)
        override fun guarded(what: String, block: () -> Unit) = this@BioKeyAccessibilityService.guarded(what, block)
    })
    /** The app unlocked last (package, when), for an unreadable window it opens: see [attributeUnreadable]. */
    private var recentUnlock: Pair<String, Long>? = null

    /** Which sessions are on screen, which have left, which locked apps to cover: see [SessionRules]. */
    private val rules = SessionRules(object : SessionRules.Env {
        override fun isLocked(pkg: String) = vault.isAppLocked(pkg)
        override fun timeoutOf(pkg: String) = vault.getTimeoutMode(pkg)
        override fun isLauncher(pkg: String) = this@BioKeyAccessibilityService.isLauncher(pkg)
        override fun isHopTarget(pkg: String) = this@BioKeyAccessibilityService.isHopTarget(pkg)
        override fun mayCover(pkg: String) = isCoverableByVisibility(pkg) && !isLauncher(pkg) && pkg !in maskedApps() &&
            needsCover(pkg) && !LockStateTracker.isRegularLockPending(pkg) && !letsThroughOverKeyguard(pkg)
        override fun appTitled(title: String) = labels.appTitled(title, vault.getLockedPackages())?.takeIf { it != packageName }
        override fun lockedTitled(title: String) = labels.lockedTitled(title, vault.getLockedPackages()).filter { it != packageName }
        // App names and the screen titles apps declare (from the package manager) only: what a
        // window's own events say about it is never kept, as the disclosure promises.
        override fun isTitleOf(pkg: String, title: String) = labels.isTitleOf(pkg, title, vault.getLockedPackages())
    })

    private val deviceStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            EngineTrace.record("d.bc", intent.action)
            // First, and whatever goes wrong below: the screen going off ends every session.
            // A screensaver too: its cover below needs the sessions ended first, whatever order the
            // broadcast reaches BioKey's receivers in.
            // (A screen going off with the phone not locked yet waits for it to lock.)
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                LockStateTracker.onScreenTurnedOff(phoneLocked = keyguard?.isDeviceLocked?.also { EngineTrace.answer("deviceLocked", it) })
            } else if (intent.action == Intent.ACTION_DREAMING_STARTED) {
                LockStateTracker.onScreenTurnedOff()
            }
            if (!isRunning) return
            guarded("Screen change") {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        // A locked app left on screen: its lock screen goes up now, behind the
                        // keyguard, once every session has ended with the screen (ScreenReceiver,
                        // on this thread too), so unlocking the phone uncovers the cover, not the app.
                        // The window in front first: an app back moments after Home (its event lost in the
                        // launcher's transition) is on screen, whatever was last heard.
                        val inFrontNow = runCatching { windowList()?.let(::frontWindow)?.let(::packageOf) }.getOrNull()
                            ?.takeIf { it != SYSTEM_UI && it != packageName && it != SessionRules.UNIDENTIFIED_APP && !isLauncher(it) }
                        // Not the lock-screen camera let open over the keyguard if its window has
                        // gone since (it closed, or crashed): nothing of it is left to cover.
                        val left = (inFrontNow ?: appLeftOnScreen()?.takeUnless { frontIsLauncher() })
                            ?.takeUnless { it == keyguardLetThrough && !isOnDisplayNow(it) }
                        left?.let { mainHandler.post { coverLeftOnScreen(it) } }
                        // Sessions kept until the phone locks: once it does, the app left on
                        // screen is covered behind the keyguard then ([onLockAll]).
                        val waiting = LockStateTracker.awaitingPhoneLock
                        leftAtScreenOff = left.takeIf { waiting }
                        if (waiting) checkPhoneLockInTheDark()
                        onDisplayAt.clear()
                        watchLauncher(false)
                        foregroundPackage = null
                        appBeforeScreensaver = null
                        expectedLaunch = null
                        recentUnlock = null
                        androidLock.clear()
                        keyguardLetThrough = null
                        keyguardScreenUnnamed.clear()
                        // Sessions that went on, still on screen, are noticed leaving as before.
                        if (!waiting) rules.reset()
                        isConfirmingDeviceCredential = false
                        maskControl.arm()
                    }
                    // A screensaver (a charging phone's hub, say) comes over the keyguard with the
                    // screen on: as at screen-off, sessions end (ScreenReceiver) and the app it came
                    // over gets its lock screen behind it now.
                    Intent.ACTION_DREAMING_STARTED -> {
                        LockStateTracker.screensaverShowing = true
                        onDisplayAt.clear()
                        appLeftOnScreen()?.let { left -> mainHandler.post { coverLeftOnScreen(left) } }
                    }
                    // Over: whatever is on screen now (the keyguard, or the app with its lock
                    // screen) is looked at as usual.
                    Intent.ACTION_DREAMING_STOPPED -> {
                        LockStateTracker.screensaverShowing = false
                        // What's in front now, rather than what was before the screensaver.
                        runCatching { windowList()?.let(::frontWindow)?.let(::packageOf) }.getOrNull()?.let { foregroundPackage = it }
                        reevaluateForeground()
                    }
                    // Sessions ended with the screen, and it may come back on without a keyguard (it
                    // timed out moments ago): whatever is on screen is checked again.
                    Intent.ACTION_SCREEN_ON -> {
                        // Sessions kept through the screen-off: the phone locked meanwhile ends them
                        // now, the app left on screen covered behind the keyguard before it's unlocked.
                        LockStateTracker.onScreenOn(isDeviceLocked())
                        // Back without a keyguard: what's on screen now is what counts from here.
                        if (!isKeyguardLocked()) leftAtScreenOff = null
                        reevaluateForeground()
                        scheduleReconcile(0L)
                    }
                    // The keyguard just went away: whatever is on screen must be re-checked even if
                    // no window event arrives (e.g. a locked app was left open when the screen went off).
                    Intent.ACTION_USER_PRESENT -> {
                        // Sessions waiting for the phone to lock, which may have happened unseen.
                        LockStateTracker.onUserPresent()
                        // The phone unlocked: no screensaver is showing, whatever its broadcast said.
                        LockStateTracker.screensaverShowing = false
                        // Nothing is let open over the keyguard any more: covered as usual below.
                        keyguardLetThrough = null
                        keyguardScreenUnnamed.clear()
                        // Cleared and not set up again: said at every unlock until it is.
                        ProtectionAlerts.remindIfStorageCleared(this@BioKeyAccessibilityService)
                        windowList()?.let { maskControl.update(it, full = false) }
                        reevaluateForeground()
                        mainHandler.postDelayed(::reevaluateForeground, 250)
                    }
                }
            }
        }
    }

    /** A keyboard was enabled or disabled: its windows must never count as an app switch. */
    private val inputMethodObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) = ForegroundRules.onInputMethodsChanged(this@BioKeyAccessibilityService)
    }

    /** Screensaver settings cached on the main thread and invalidated on change (eliminates per-event Settings.Secure IPCs). */
    private var cachedScreensaversOn: Boolean? = null
    private var cachedScreensaverApps: Set<String>? = null
    private val screensaverObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            cachedScreensaversOn = null
            cachedScreensaverApps = null
        }
    }

    /** Main-thread scratch rects for [isUncovered] and [noteOnDisplay] (zero per-event allocations). */
    private val scratchDisplay = Rect()
    private val scratchBounds = Rect()

    private var userUnlockedReceiver: BroadcastReceiver? = null
    /** [initServiceComponents] has been asked for: by the unlock, or by the look after registering for it. */
    private val initStarted = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
        isRunning = true
        val userManager = getSystemService(UserManager::class.java)
        if (userManager?.isUserUnlocked == false) {
            Log.w(TAG, "Device in Direct Boot (before first unlock): deferring initialization")
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == Intent.ACTION_USER_UNLOCKED) initOnce()
                }
            }
            userUnlockedReceiver = receiver
            ContextCompat.registerReceiver(this, receiver, IntentFilter(Intent.ACTION_USER_UNLOCKED), ContextCompat.RECEIVER_NOT_EXPORTED)
            // Looked at again once registered: an unlock in between would otherwise go unseen, and
            // the service would say it runs while nothing is ever covered.
            if (userManager.isUserUnlocked) initOnce()
            return
        }
        initOnce()
        // Switched on from Android's settings, where BioKey sent the owner: back to BioKey.
        com.android.BioKey.core.security.AccessibilityReturn.comeBack(this)
    }

    /** Runs [initServiceComponents] once, whichever of the unlock broadcast and the second look comes first. */
    private fun initOnce() {
        if (!initStarted.compareAndSet(false, true)) return
        userUnlockedReceiver?.let {
            bestEffort { unregisterReceiver(it) }
            userUnlockedReceiver = null
        }
        initServiceComponents()
    }

    private fun initServiceComponents() {
        if (!isRunning) return
        vault = SecurityVault.getInstance(this)
        AppInfoCache.preWarm(this, vault.getLockedPackages())
        // An app that stops being locked lets its icon go, as in compatibility mode.
        AppInfoCache.follow(vault)
        labels = AppLabels(this).apply { warmUp(vault.getLockedPackages()) }
        ownTitle = runCatching { applicationInfo.loadLabel(packageManager).toString() }.getOrNull()
        shield = InstantShieldOverlay(
            this,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            goHome = ::goHomeAnyway,
            onTimeout = ::onShieldTimeout
        )
        maskControl = MaskController(this, vault, shield, mainHandler, maskHost)
        if (SecurityVault.selfProtectionAvailable) selfProtection = SelfProtectionDetector(this)
        // Read now, in the background, rather than on the main thread at the first app switch.
        ForegroundRules.warmUp(this)
        AppInfoCache.onConfiguration(resources.configuration)
        androidLock.onLanguage()
        bestEffort {
            contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.ENABLED_INPUT_METHODS), false, inputMethodObserver
            )
            contentResolver.registerContentObserver(Settings.Secure.getUriFor("screensaver_enabled"), false, screensaverObserver)
            contentResolver.registerContentObserver(Settings.Secure.getUriFor("screensaver_components"), false, screensaverObserver)
            contentResolver.registerContentObserver(Settings.Secure.getUriFor("screensaver_default_component"), false, screensaverObserver)
        }
        ContextCompat.registerReceiver(
            this,
            deviceStateReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_DREAMING_STARTED)
                addAction(Intent.ACTION_DREAMING_STOPPED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        registerForUnlocks(deviceStateReceiver)
        LockStateTracker.addLockAllListener(onLockAll)
        LockStateTracker.addLockAbandonedListener(onLockAbandoned)
        LockStateTracker.addAppUnlockListener(onAppUnlocked)
        LockStateTracker.addAppLockListener(onAppLocked)
        ProtectionAlerts.serviceRestored(this)
        // The accessibility engine is the better one: compatibility mode stands down.
        UsageWatchService.stop(this)
        startEngineTrace(this, vault, "accessibility")
        // A locked app may already be in front (service restarted, or enabled over it).
        mainHandler.postDelayed(::reevaluateForeground, 250)
        Log.i(TAG, "Accessibility service connected & components initialized")
        DiagnosticLog.log("Accessibility engine started")
    }

    /**
     * Sessions just ended (protection resumed from the tile or a timer, lock-all) while an app may
     * be on screen: cover it now rather than at the next window event. Skipped with the screen off,
     * where nothing is visible and launching the lock screen would wake the display.
     */
    private val onLockAll: () -> Unit = {
        mainHandler.post {
            rules.reset()
            // An unlock by Android's App lock from before doesn't carry over, nor what was covered.
            coveredAt.clear()
            androidLock.clear()
            // The phone locked with the screen on (Lockdown), say: what was on display before isn't
            // over the keyguard now.
            onDisplayAt.clear()
            // Sessions kept through a screen-off ([LockStateTracker.awaitingPhoneLock]) end as the
            // phone locks: the app left on screen then gets its lock screen behind the keyguard,
            // as at a screen-off, whether the screen is still off or has just come back on.
            val leftThen = leftAtScreenOff
            leftAtScreenOff = null
            if (isRunning && ::vault.isInitialized && !isInteractive()) leftThen?.let { coverLeftOnScreen(it) }
            if (isRunning && ::vault.isInitialized && isInteractive()) {
                // The phone locked with the screen on (Lockdown, a foldable folded): the app left on
                // screen gets its lock screen behind the keyguard, as at a screen-off. Not the
                // camera let through over the keyguard (every session ended from there: "Lock
                // all", a pause running out): it stays as it is, covered once the phone is
                // unlocked. One opened there during a pause wasn't noted then (nothing was
                // locked), and is told now, if it is a locked app: no other is noted or logged.
                if (isKeyguardLocked()) {
                    (appLeftOnScreen()?.takeUnless { frontIsLauncher() } ?: leftThen)
                        ?.takeUnless { it == keyguardLetThrough || (needsCover(it) && letsThroughOverKeyguard(it)) }
                        ?.let(::coverLeftOnScreen)
                }
                // A locked app in picture-in-picture is masked at once.
                guarded("Masks after lock-all") { windowList()?.let { maskControl.update(it, full = false) } }
                if (launcherInFront) watchLauncher(true)
                reevaluateForeground()
            }
        }
    }

    /**
     * A lock screen was left without unlocking. Its app isn't covered again during the cooldown
     * (its window can flicker back while the lock screen leaves), except when it comes back over a
     * displaced lock screen ([LockStateTracker.coverAgainAfterDisplaced]), so it is looked at once more
     * when the cooldown ends: an app re-opened meanwhile must not stay open.
     */
    private val onLockAbandoned: (String) -> Unit = { pkg ->
        // Left, or pushed away by another screen: not on screen with the next app to be covered.
        mainHandler.post { coveredAt.remove(pkg) }
        mainHandler.postDelayed({ onAbandonCooldownOver(pkg) }, ABANDON_TOKEN, LockStateTracker.ABANDONED_LOCK_COOLDOWN_MS + 20L)
    }

    private val onAppUnlocked: (String) -> Unit = { pkg ->
        mainHandler.post {
            if (!isRunning || !::vault.isInitialized) return@post
            // Its windows are the user's again.
            for (alias in PasswordManager.aliasesOf(pkg)) maskControl.forget(alias)
            if (pkg != SELF_PROTECTION_PENDING_KEY) {
                val now = SystemClock.elapsedRealtime()
                recentUnlock = pkg to now
                rules.noteUnlocked(pkg, now)
            }
            if (launcherInFront) watchLauncher(true)
        }
    }

    /** A session ended: with the launcher in front, Recents may have nothing left to watch for. */
    private val onAppLocked: (String) -> Unit = {
        mainHandler.post { if (isRunning && ::vault.isInitialized && launcherInFront) watchLauncher(true) }
    }

    private fun isInteractive() = (power?.isInteractive == true).also { EngineTrace.answer("interactive", it) }

    private fun isDeviceLocked() = (keyguard?.isDeviceLocked == true).also { EngineTrace.answer("deviceLocked", it) }

    private fun isKeyguardLocked() = (keyguard?.isKeyguardLocked == true).also { EngineTrace.answer("keyguard", it) }

    /** Home, as the service presses it. Recorded for a replay ([EngineTrace]). */
    private fun pressHome(): Boolean {
        EngineTrace.record("o.home")
        return performGlobalAction(GLOBAL_ACTION_HOME)
    }

    /**
     * Whose [w] reads as, for a trace ([EngineTrace.windows]): known from its events, or asked; a
     * window known to be unreadable is left empty, without asking it again (nor, as [packageOf]
     * would, remembering the answer: a debug build must decide as a release build does).
     */
    private fun traceRootPackage(w: AccessibilityWindowInfo): String? =
        windowPackages[w.id] ?: if (w.id in attributedWindows || reader.wasUnreadable(w.id)) null else windowPackage(w)

    // -------------------------------------------------------------------------------------------
    // Event handling
    // -------------------------------------------------------------------------------------------

    private var activeSelfProtectionHost: String? = null

    private val reconcileRunnable = Runnable { reconcile() }
    private var reconcileScheduled = false
    /** When the scheduled pass runs ([SystemClock.uptimeMillis]). */
    private var reconcileDueAt = 0L
    private var reconcileFailures = 0

    private val revokeSelfProtectionAfterExitRunnable = Runnable { guarded("Self-protection exit check", ::revokeSelfProtectionAfterExit) }
    private val trailingSelfProtectionRunnable = Runnable { guarded("Self-protection check", ::checkSelfProtectionAgain) }

    /** Runs a Handler task, where an exception would crash the service: it is logged instead. */
    private inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.e(TAG, "$what failed: ${describe(t)}")
        }
    }

    /**
     * An error as release builds log it (they keep Log.e): its class and where it was thrown. Never
     * its message, which can name the app being handled (a missing app's error is its package).
     */
    private fun describe(t: Throwable) = "${t.javaClass.name} at ${t.stackTrace.firstOrNull()}"

    private fun revokeSelfProtectionAfterExit() {
        if (!SecurityVault.selfProtectionAvailable) return
        if (shield.isShowing || LockScreenActivity.isLockScreenResumed || SecurityEngine.INSTANCE.isAuthenticating()) return
        if (LockStateTracker.hasVisitedGuardedSelfProtectionScreen()) {
            val host = activeSelfProtectionHost
            val stillGuarded = host != null && (selfProtection?.isGuardedScreen(host, null) == true)
            if (!stillGuarded) {
                LockStateTracker.clearSelfProtection()
            }
        }
    }

    private fun checkSelfProtectionAgain() {
        val host = activeSelfProtectionHost ?: return
        // Switched off (or not in this build): no reading Settings pages' text at all.
        if (!SecurityVault.selfProtectionAvailable || !::vault.isInitialized || !vault.isAccessibilitySelfProtectionEnabled()) return
        if (shield.isShowing || LockScreenActivity.isLockScreenResumed || SecurityEngine.INSTANCE.isAuthenticating() ||
            LockStateTracker.isRecentlyAbandoned(SELF_PROTECTION_PENDING_KEY)
        ) return
        if ((selfProtection?.isGuardedScreen(host, null) == true)) {
            onGuardedScreen()
        } else if (LockStateTracker.hasVisitedGuardedSelfProtectionScreen()) {
            mainHandler.removeCallbacks(revokeSelfProtectionAfterExitRunnable)
            mainHandler.postDelayed(revokeSelfProtectionAfterExitRunnable, 1_500L)
        }
    }

    // Clicks and content changes are costly and say more than BioKey needs, so they're on only
    // while something needs them: taps while the launcher is in front (tap prediction, Recents),
    // content changes while a self-protection host is to be inspected or while Recents could
    // close an app that has a session (see [RecentsWatcher]).
    private var contentForSelfProtection = false
    private var launcherInFront = false
    private var contentForRecents = false
    private var appliedEventTypes = BASE_EVENT_TYPES
    private var eventSettings: AccessibilityServiceInfo? = null

    private var recentsCreated = false
    private val recents by lazy {
        recentsCreated = true
        RecentsWatcher(this, ::activeRoot, ::onClosedFromRecents, ::onClearAllRecents)
    }

    private fun updateContentMonitoring(enable: Boolean) {
        contentForSelfProtection = enable
        applyEventTypes()
    }

    /** The launcher is (or isn't) in front: watch its taps, and Recents while an app has a session to end there. */
    private fun watchLauncher(inFront: Boolean) {
        val watchRecents = inFront && anySession()
        if (!watchRecents && recentsCreated) recents.reset()
        launcherInFront = inFront
        contentForRecents = watchRecents
        applyEventTypes()
    }

    private fun applyEventTypes() {
        var types = BASE_EVENT_TYPES
        if (launcherInFront) types = types or AccessibilityEvent.TYPE_VIEW_CLICKED
        if (contentForSelfProtection || contentForRecents) types = types or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        if (types == appliedEventTypes) return
        val info = eventSettings ?: serviceInfo ?: return
        eventSettings = info
        info.eventTypes = types
        // Never batched: Android holds back (and drops) window events too while batching.
        info.notificationTimeout = 0
        if (runCatching { serviceInfo = info }.isSuccess) appliedEventTypes = types
    }

    /** Whether any locked app has a session: only then can closing it in Recents end something. */
    private fun anySession(): Boolean =
        ::vault.isInitialized && vault.getLockedPackages().any { LockStateTracker.isAppUnlocked(it, vault.getTimeoutMode(it)) }

    /**
     * A locked app that isn't unlocked and should be covered right now. [ignoreAbandoned]: the
     * user just tapped it, so a lock screen they left a moment ago doesn't count.
     */
    private fun needsCover(pkg: String, ignoreAbandoned: Boolean = false): Boolean =
        pkg != packageName &&
            vault.isAppLocked(pkg) &&
            !LockStateTracker.isAppUnlocked(pkg, vault.getTimeoutMode(pkg)) &&
            (ignoreAbandoned || !LockStateTracker.isRecentlyAbandoned(pkg)) &&
            !(LockScreenActivity.isLockScreenResumed && LockScreenActivity.activeLockedTarget == pkg)

    private fun needsSelfProtectionMonitoring(): Boolean =
        SecurityVault.selfProtectionAvailable &&
            vault.isSetupCompleted() &&
            vault.isProtectionActive() &&
            vault.isAccessibilitySelfProtectionEnabled() &&
            !LockStateTracker.hasVisitedGuardedSelfProtectionScreen()

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !::vault.isInitialized) return
        EngineTrace.event(event)
        reader.duringEvent { handleEvent(event) }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        // Switched on in Android's settings before BioKey's setup (and the explanation it shows
        // first): nothing it sees is looked at until then.
        if (!vault.isSetupCompleted()) return
        try {
            val type = event.eventType
            val eventPkg = event.packageName?.toString()
            val eventCls = event.className?.toString().orEmpty()

            if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
                if (eventPkg != null && isLauncher(eventPkg)) {
                    if (contentForRecents) recents.onLauncherClicked(event)
                    predictLaunch(event)
                }
                return
            }
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && contentForRecents && eventPkg != null && isLauncher(eventPkg)) {
                recents.onLauncherChanged(eventPkg, event.contentChangeTypes)
            }
            if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                onWindowsChanged(event)
                return
            }

            if (!SecurityEngine.INSTANCE.isAuthenticating()) credentialScreenGone()

            // Worked out once per event: it looks at the window list.
            var exitTransition: Boolean? = null
            val display = displayOf(event)
            var screensaverWindow = false
            var resolvedTarget: String? = null
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && eventPkg != null) {
                // Android's own App lock is asking: its prompt must stay in view (see AndroidAppLockWatch.onCover).
                if (SystemAppLock.isCover(eventPkg, eventCls)) androidLock.onCover(event.windowId)
                // Its prompt (SystemUI's) coming up names the app it's for.
                if (eventPkg == SYSTEM_UI) androidLock.readPrompt()
                // Fast path: cover a locked app before any other work. The shield covers the
                // phone's own screen only: an app on another display gets its lock screen there.
                val target = resolveForegroundPackage(event).also { resolvedTarget = it }
                // Let through by Android's App lock a moment ago: unlocked now, unless BioKey must ask too.
                if (target != null) androidLock.checkPassed(target)
                // Named by the prompt that unlocked the app beside it moments ago: on screen now, so unlocked too.
                if (target != null) LockStateTracker.claimNamed(target)
                // A screensaver's window, seen before (or without) the broadcast saying it started:
                // never an app opening, then or later (onWindowSurfaced, the visibility pass).
                screensaverWindow = isScreensaverWindow(event, eventPkg, eventCls)
                // Not while a screensaver shows, nor for its own window, nor for an app that provides
                // one (its screensaver's window may come before the broadcast): lock() sees to those.
                if (target != null && !isSystemOrOverlay(target, eventCls) && needsCover(target) &&
                    !LockStateTracker.screensaverShowing && !screensaverWindow && target !in screensaverApps() &&
                    !(isKeyguardLocked() && !isEventWindowOnDisplay(event)) &&
                    !(isPhoneScreen(display) && letsThroughOverKeyguard(target, eventCls))
                ) {
                    exitTransition = isExitTransition(target)
                    if (exitTransition == false && isPhoneScreen(display)) LatencyMarks.trigger("accessibility", target, event.eventTime)
                    if (exitTransition == false && isPhoneScreen(display)) raiseShield(target) { launchLockScreen(target, isSelfProtection = false) }
                }
                if (event.windowId >= 0) windowPackages[event.windowId] = target ?: eventPkg
                if (eventCls.isNotEmpty()) lastClassByPackage[eventPkg] = eventCls

                if (isDeviceCredentialScreen(eventPkg, eventCls)) {
                    isConfirmingDeviceCredential = true
                    credentialScreenSeen = true
                } else if (
                    isConfirmingDeviceCredential && (
                        (eventPkg == "com.android.settings" && eventCls.isNotEmpty() && !isViewClass(eventCls)) || (
                            eventPkg != packageName &&
                                eventPkg != "com.android.settings" &&
                                eventPkg != "com.android.systemui" &&
                                eventPkg !in ForegroundRules.inputMethods(this) &&
                                !ForegroundRules.isSystemOverlay(this, eventPkg)
                            )
                        )
                ) {
                    credentialScreenGone()
                }
                val inSelfProtHost = SelfProtectionDetector.isHostPackage(this, eventPkg) && !isConfirmingDeviceCredential
                if (inSelfProtHost) {
                    activeSelfProtectionHost = eventPkg
                    updateContentMonitoring(needsSelfProtectionMonitoring())
                } else if (eventPkg != packageName && !isSystemOrOverlay(eventPkg, eventCls)) {
                    activeSelfProtectionHost = null
                    mainHandler.removeCallbacks(revokeSelfProtectionAfterExitRunnable)
                    updateContentMonitoring(false)
                }
            }

            // Self-protection runs first: installers count as system overlays below.
            if (eventPkg != null && SelfProtectionDetector.isHostPackage(this, eventPkg) && !isConfirmingDeviceCredential) {
                if (SecurityEngine.INSTANCE.isAuthenticatingFor(SELF_PROTECTION_PENDING_KEY) ||
                    LockStateTracker.isRegularLockPending(SELF_PROTECTION_PENDING_KEY)
                ) {
                    if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !LockScreenActivity.isLockScreenResumed) {
                        raiseShield(SELF_PROTECTION_PENDING_KEY) {
                            launchLockScreen(SELF_PROTECTION_PENDING_KEY, isSelfProtection = true)
                        }
                        launchLockScreen(SELF_PROTECTION_PENDING_KEY, isSelfProtection = true)
                    }
                    return
                }
                if (SecurityVault.selfProtectionAvailable && vault.isSetupCompleted() && vault.isProtectionActive() &&
                    vault.isAccessibilitySelfProtectionEnabled() &&
                    !LockStateTracker.isRecentlyAbandoned(SELF_PROTECTION_PENDING_KEY)
                ) {
                    val guarded = selfProtection?.isGuardedScreen(eventPkg, event) { delayMs ->
                        mainHandler.removeCallbacks(trailingSelfProtectionRunnable)
                        mainHandler.postDelayed(trailingSelfProtectionRunnable, delayMs)
                    }
                    if (guarded == true) {
                        if (onGuardedScreen()) return
                    } else if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                        if (LockStateTracker.hasVisitedGuardedSelfProtectionScreen()) {
                            mainHandler.removeCallbacks(revokeSelfProtectionAfterExitRunnable)
                            mainHandler.postDelayed(revokeSelfProtectionAfterExitRunnable, 1_500L)
                        }
                        mainHandler.removeCallbacks(trailingSelfProtectionRunnable)
                        mainHandler.postDelayed(trailingSelfProtectionRunnable, 180L)
                    }
                }
            }

            if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

            val target = resolvedTarget ?: resolveForegroundPackage(event) ?: return
            // A chat head or floating widget of an app that isn't locked says nothing about which
            // app is in front. A locked app's own floating window is still covered (fail closed).
            if (!vault.isAppLocked(target) && isFloatingWindow(event.windowId)) {
                scheduleReconcile()
                return
            }
            // A screensaver's window isn't that app opening, and the phone locking it stands for is
            // handled where it starts (DREAMING_STARTED).
            if (screensaverWindow) return
            handleForeground(target, eventCls, exitTransition, display)
            scheduleReconcile()
        } catch (t: Throwable) {
            Log.e(TAG, "Unexpected error processing accessibility event: ${describe(t)}")
            // Whatever this event should have covered is looked for in the window list instead.
            scheduleReconcile()
        }
    }

    /**
     * The display [event]'s window is on, where Android says (13 and later). Null when it can't
     * tell: that counts as the phone's own screen, which the shield covers, and an app on another
     * display is patched at the next visibility pass instead.
     */
    private fun displayOf(event: AccessibilityEvent): Int? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) event.displayId.takeIf { it != Display.INVALID_DISPLAY } else null

    /** [displayId] (null: not known) is the phone's own screen, the one the shield covers. */
    private fun isPhoneScreen(displayId: Int?) = displayId == null || displayId == Display.DEFAULT_DISPLAY

    /** Whether window [id] is known not to be an app's screen (a chat head, a floating widget); its type is looked up once. */
    private fun isFloatingWindow(id: Int): Boolean {
        if (id < 0) return false
        val type = windowTypes[id] ?: windowList()?.firstOrNull { it.id == id }?.type?.also { windowTypes[id] = it } ?: return false
        return type != AccessibilityWindowInfo.TYPE_APPLICATION
    }

    // -------------------------------------------------------------------------------------------
    // Launch prediction
    // -------------------------------------------------------------------------------------------

    /** Locked apps called [label] as a launcher icon, Recents card or search result shows it ("Work Messages" too). */
    private fun lockedPackagesNamed(label: CharSequence): List<String> {
        val name = AppLabels.key(label) ?: return emptyList()
        val locked = vault.getLockedPackages()
        val work = name.removePrefix("work ").trim()
        val named = labels.lockedNamed(name, locked)
        return if (work == name || work.isEmpty()) named else (named + labels.lockedNamed(work, locked)).distinct()
    }

    /**
     * A tap on a launcher icon, a Recents card or a search result is the earliest sign an app is
     * about to open: earlier than any window it creates. If what was tapped is a locked app, the
     * cover goes up right now, so not one frame of the app is drawn uncovered. The cover then
     * waits for the app's window and the normal lock flow takes over.
     */
    private fun predictLaunch(event: AccessibilityEvent) {
        // A tap on anything else (a folder named like the app, another app) ends the wait for one.
        expectedLaunch = null
        if (!vault.isProtectionActive() || shield.isShowing || LockScreenActivity.isLockScreenResumed) return
        // The launcher is in front: a trip to a helper app has ended, whether or not a pass over
        // the screen has said so yet. Its app, tapped in Recents to go back, is covered at the tap.
        event.packageName?.toString()?.let { LockStateTracker.onForegroundChanged(it, vault::getTimeoutMode) }
        val spoken = buildList {
            event.contentDescription?.let(::add)
            addAll(event.text)
        }
        for (raw in spoken) {
            // A lock screen left a moment ago doesn't count: tapping the app again is on purpose.
            val named = lockedPackagesNamed(raw)
            val target = named.firstOrNull { needsCover(it, ignoreAbandoned = true) } ?: continue
            // Its name above its Recents card opens the launcher's menu, not the app.
            if (isRecentsCardMenu(event)) return
            LockStateTracker.clearAbandoned(target)
            expectedLaunch = target to SystemClock.elapsedRealtime()
            expectedUniquely = named.size == 1
            DiagnosticLog.log("Tap on $target: covering it before it opens")
            LatencyMarks.trigger("accessibility", target, event.eventTime)
            shield.showPredicted(
                targetPackage = target,
                waitMs = PREDICTION_WAIT_MS,
                // A tap before the app appears means nothing is opening (e.g. a folder that
                // shares the app's name): stand down. If the app is there, lock it.
                onTapped = { onPredictionExpired(target, tapped = true) },
                onExpired = { onPredictionExpired(it) }
            )
            return
        }
    }

    /**
     * The app's name above its Recents card (in Android's own launcher, and those built on it)
     * opens the launcher's menu for it: split screen, app info, pin. A cover would hide that menu,
     * and the app isn't opening. Told apart from the card by the card's picture (its "snapshot"
     * view, found by its ID, which needs no flag): beside the tapped view, inside the same card,
     * rather than inside it. Read only for a tap that names a locked app: three small IPCs.
     */
    private fun isRecentsCardMenu(event: AccessibilityEvent): Boolean {
        val launcher = event.packageName?.toString() ?: return false
        val snapshot = "$launcher:id/snapshot"
        fun AccessibilityNodeInfo.holdsSnapshot(): Boolean =
            findAccessibilityNodeInfosByViewId(snapshot).orEmpty().also { found -> found.forEach { it.release() } }.isNotEmpty()
        val source = runCatching { event.source }.getOrNull() ?: return false
        var card: AccessibilityNodeInfo? = null
        return try {
            // The card itself, or its picture: that opens the app.
            if (source.holdsSnapshot()) return false
            card = source.parent ?: return false
            card.holdsSnapshot()
        } catch (_: RuntimeException) {
            false
        } finally {
            card?.release()
            source.release()
        }
    }

    /**
     * The predicted app didn't show up in time, or the cover was [tapped] first. Cover the app if
     * it's there now (an unreadable window in front is taken to be it), else stand down.
     */
    private fun onPredictionExpired(target: String, tapped: Boolean = false) {
        try {
            val list = windowList()
            val front = list?.let(::frontWindow)
            val frontPkg = front?.let(::packageOf)
            val arrived = mayBe(target, frontPkg) || (front != null && frontPkg == null && attributeWindow(front, target))
            if (arrived && needsCover(target)) {
                expectedLaunch = null
                lock(target, "opened after a tap", front?.displayId)
                return
            }
            shield.hide()
            // Tapped while the launcher is still in front: the app may yet open, so its window is
            // still expected (for the rest of the wait).
            if (!tapped || frontPkg == null || !isLauncher(frontPkg)) expectedLaunch = null
        } catch (t: Throwable) {
            Log.e(TAG, "Tap-predicted cover check failed: ${describe(t)}")
            if (vault.isAppLocked(target)) lock(target, "opened after a tap") else shield.hide()
        }
    }

    // -------------------------------------------------------------------------------------------
    // Window changes
    // -------------------------------------------------------------------------------------------

    private fun onWindowsChanged(event: AccessibilityEvent) {
        val changes = event.windowChanges
        // A window came while Android's App lock cover waits: its prompt, maybe.
        if (changes and AccessibilityEvent.WINDOWS_CHANGE_ADDED != 0) androidLock.readPrompt()
        // A window came: an app waited for over the keyguard may be on display now.
        if (awaitingOverKeyguard.isNotEmpty() && changes and AccessibilityEvent.WINDOWS_CHANGE_ADDED != 0) {
            for (target in awaitingOverKeyguard.toList()) {
                if (isOnDisplay(target)) {
                    awaitingOverKeyguard -= target
                    lock(target, "opened")
                }
            }
        }
        val surfaced = AccessibilityEvent.WINDOWS_CHANGE_ADDED or
            AccessibilityEvent.WINDOWS_CHANGE_ACTIVE or
            AccessibilityEvent.WINDOWS_CHANGE_FOCUSED
        // The lock screen coming up (Lockdown, a lock with the screen on) adds and focuses a
        // window; moves and resizes can't lock the phone. [reconcile] asks every time too.
        if (changes and (surfaced or AccessibilityEvent.WINDOWS_CHANGE_REMOVED) != 0) {
            // With the screen off too: the keyguard coming up in the dark is the phone locking (or,
            // not locked under it, Smart Lock keeping it unlocked).
            LockStateTracker.onDeviceLockState(isDeviceLocked(), ::isKeyguardUpInTheDark)
            // The keyguard going away (unlocked from inside the lock-screen camera) moves windows too.
            onKeyguardMaybeGone()
        }
        // A window we already know came (back) to the front, e.g. a locked app resumed from
        // Recents: cover it now instead of waiting for its state event.
        val known = windowPackages[event.windowId] ?: attributedWindows[event.windowId]
        val surfacedNeedsLook = changes and surfaced != 0 && when {
            known == null -> awaitingUnreadableWindow()
            isLauncher(known) -> true
            else -> needsCover(known)
        }
        // Patches follow their windows, and a window going into picture-in-picture gets one at once.
        val masksNeedLook = !maskControl.isEmpty || changes and AccessibilityEvent.WINDOWS_CHANGE_PIP != 0
        if (!surfacedNeedsLook && !masksNeedLook) {
            scheduleReconcile()
            return
        }
        val list = windowList()
        if (list != null) {
            if (surfacedNeedsLook) list.firstOrNull { it.id == event.windowId }?.let(::onWindowSurfaced)
            maskControl.update(list, full = false)
        }
        scheduleReconcile()
    }

    /** Window [w] came to the front. Only if it really is in front: a window can be "added" or "focused" for a moment on its way out. */
    private fun onWindowSurfaced(w: AccessibilityWindowInfo) {
        if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION || !(w.isActive || w.isFocused) || w.id in screensaverWindows) return
        // As Android's App lock cover goes, the window that comes may be its app's: read at once.
        val pkg = windowPackages[w.id] ?: attributedWindows[w.id]
            ?: (if (androidLock.isPending() && !androidLock.state.isCoverWindow(w.id)) packageOf(w) else null)
        if (pkg == null) {
            attributeUnreadable(w)
            return
        }
        if (isLauncher(pkg)) {
            // The launcher doesn't always send a state event when it comes back: taps on it are watched from here too.
            if (!launcherInFront) watchLauncher(true)
            if (contentForRecents) recents.scanSoon(pkg)
            return
        }
        // Its own window, known from its events (never one only taken to be its): Android's App lock
        // cover inside its task may have just gone, its prompt passed.
        if (windowPackages[w.id] == pkg) androidLock.checkPassed(pkg)
        LockStateTracker.claimNamed(pkg)
        if (!isSystemOrOverlay(pkg, "") && isCoverableByVisibility(pkg) && needsCover(pkg) && !isExitTransition(pkg)) {
            lock(pkg, "came to the front", w.displayId)
        }
    }

    /** A window nobody has named yet is worth a look as it comes: see [onWindowSurfaced]. */
    private fun awaitingUnreadableWindow(): Boolean {
        val now = SystemClock.elapsedRealtime()
        return expectedLaunch?.let { now - it.second < PREDICTION_WAIT_MS } == true ||
            recentUnlock?.let { now - it.second < UNLOCK_ATTRIBUTION_MS } == true ||
            androidLock.isPending(now)
    }

    /** An unreadable window [w] came to the front just after a tap on a locked app, or after an unlock: it is that app's. */
    private fun attributeUnreadable(w: AccessibilityWindowInfo) {
        val now = SystemClock.elapsedRealtime()
        expectedLaunch?.let { (target, at) ->
            if (now - at >= PREDICTION_WAIT_MS) {
                expectedLaunch = null
            } else if (attributeWindow(w, target)) {
                expectedLaunch = null
                if (needsCover(target)) lock(target, "opened after a tap; its window can't be read", w.displayId)
                return
            }
        }
        recentUnlock?.let { (pkg, at) ->
            if (now - at >= UNLOCK_ATTRIBUTION_MS) {
                recentUnlock = null
            } else if (attributeWindow(w, pkg)) {
                recentUnlock = null
            }
        }
    }

    /**
     * Apps that hide their windows from accessibility services (accessibility-data-sensitive, as
     * many banking apps' are) send no window events and can't be read, so their window can only
     * be told to be [pkg]'s from what just happened: a tap on [pkg], or its unlock. Takes [window]
     * as [pkg]'s if it is an app window in front that BioKey has never identified, can't read,
     * isn't titled as some other locked app, and isn't BioKey's own. Returns whether it did.
     */
    private fun attributeWindow(window: AccessibilityWindowInfo, pkg: String): Boolean {
        if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION || !(window.isActive || window.isFocused)) return false
        if (window.id in windowPackages || window.id in attributedWindows) return false
        // BioKey's own windows can't be read either: the lock screen, its prompt, the main screen.
        if (LockScreenActivity.isLockScreenResumed || SecurityEngine.INSTANCE.isAuthenticating() ||
            LockStateTracker.isRegularLockPending(pkg) || isOwnWindow(window)
        ) return false
        if (windowPackage(window) != null) return false
        // Titled as another locked app: that app's window, not this one's (it's covered by its title).
        val title = window.title?.toString()?.takeIf { it.isNotBlank() }
        if (title != null && ::labels.isInitialized) {
            val titledApp = labels.appTitled(title, vault.getLockedPackages())
            if (titledApp != null && titledApp !in PasswordManager.aliasesOf(pkg) && !labels.isTitleOf(pkg, title, vault.getLockedPackages())) {
                return false
            }
        }
        attributedWindows[window.id] = pkg
        foregroundPackage = pkg
        DiagnosticLog.log("A window that can't be read opened: taken to be $pkg")
        return true
    }

    private fun isOwnWindow(window: AccessibilityWindowInfo): Boolean =
        ownTitle != null && window.title?.toString() == ownTitle &&
            (LockStateTracker.ownScreenShowing || LockScreenActivity.isLockScreenResumed || foregroundPackage == packageName) &&
            (windowPackage(window) ?: packageName) == packageName &&
            (windowPackages[window.id] ?: packageName) == packageName

    /**
     * BioKey's own screen is in front: the last window event was its main screen's, with no other
     * app's since, and the window in front, [front], is BioKey's or can't be read (BioKey's own
     * can't), or isn't known. A locked app coming to the front by itself never passes: its window
     * event makes it the last one in front ([lock] too).
     */
    private fun isOwnScreenInFront(front: String?): Boolean =
        foregroundPackage == packageName && (front == null || front == packageName || front == SessionRules.UNIDENTIFIED_APP)

    /** The window in front, a screensaver's aside ([screensaverWindows]): the app it came over, or none. */
    private fun frontWindow(list: List<AccessibilityWindowInfo>) =
        WindowReader.frontWindow(if (screensaverWindows.isEmpty()) list else list.filter { it.id !in screensaverWindows })

    /** Whether the window the user is using ([frontWindow]) is [pkg]'s. */
    private fun isInFront(pkg: String): Boolean = mayBe(pkg, windowList()?.let(::frontWindow)?.let(::packageOf))

    /** Whether a window read as [pkg] can be [target]'s: Google Password Manager's read as Play services or Credential Manager. */
    private fun mayBe(target: String, pkg: String?): Boolean =
        pkg != null && (pkg == target || (target in PasswordManager.ALIASES && (pkg in PasswordManager.ALIASES || pkg == PasswordManager.GMS)))

    /**
     * Going Home or dismissing an app's card in Recents animates the app's window away, and
     * Android can hand that window focus (and send its events) once more on the way out. Right
     * after an app left, its window turning up while the launcher is still on screen is that exit,
     * not the app coming back. [reconcile] covers it if it stays ([SessionRules.EXIT_SETTLE_MS]); a real return
     * is covered at once anyway, by the tap on its icon or card ([predictLaunch]), or because
     * the launcher isn't on screen (switching straight back to it).
     */
    private fun isExitTransition(pkg: String): Boolean {
        if (!LockStateTracker.justLeft(pkg)) return false
        val list = windowList() ?: return false
        val launcherOnScreen = list.any { w ->
            w.type == AccessibilityWindowInfo.TYPE_APPLICATION && windowPackages[w.id]?.let(::isLauncher) == true
        }
        if (launcherOnScreen) {
            Log.i(TAG, "$pkg surfaced while leaving; waiting for it to settle")
            DiagnosticLog.log("$pkg flickered back while leaving; waiting for it to settle")
            scheduleReconcile(SessionRules.EXIT_SETTLE_MS)
        }
        return launcherOnScreen
    }

    /** Runs a visibility pass after [delayMs], or sooner if one is already due sooner. */
    private fun scheduleReconcile(delayMs: Long = RECONCILE_DELAY_MS) {
        val due = SystemClock.uptimeMillis() + delayMs
        if (reconcileScheduled && reconcileDueAt <= due) return
        mainHandler.removeCallbacks(reconcileRunnable)
        reconcileScheduled = true
        reconcileDueAt = due
        mainHandler.postAtTime(reconcileRunnable, due)
    }

    /**
     * Credential Manager and Play services host sign-in sheets for every app, so their windows are
     * only ever covered once a window event of their own identified them as the password manager
     * ([windowPackages] then holds the virtual package for them).
     */
    private fun isCoverableByVisibility(pkg: String) =
        pkg != packageName && pkg != PasswordManager.CREDENTIAL_MANAGER && pkg != PasswordManager.GMS

    /** Every look at the screen: see [WindowReader]. */
    private val reader by lazy {
        WindowReader(
            readWindows = { windowsOnAllDisplays },
            readActiveRoot = { rootInActiveWindow },
            setUp = { ::vault.isInitialized && vault.isSetupCompleted() },
            known = { id -> windowPackages[id] ?: attributedWindows[id] },
            learn = { id, pkg -> windowPackages[id] = pkg },
            onRead = {
                noteOnDisplay(it)
                androidLock.onWindows(it)
                if (EngineTrace.enabled) EngineTrace.windows(it, ::traceRootPackage)
            }
        )
    }

    /** The apps whose screens [list] shows, as far as their windows are already known: see [hasScreenShowing]. */
    private fun noteOnDisplay(list: List<AccessibilityWindowInfo>) {
        if (list.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        var singleDisplay = true
        var hasSystem = false
        val firstDisplay = list[0].displayId
        for (i in list.indices) {
            val w = list[i]
            if (w.displayId != firstDisplay) singleDisplay = false
            if (w.type == AccessibilityWindowInfo.TYPE_SYSTEM) hasSystem = true
        }
        if (singleDisplay) {
            var minW = 0f
            var minH = 0f
            if (hasSystem) {
                scratchDisplay.setEmpty()
                for (i in list.indices) {
                    list[i].getBoundsInScreen(scratchBounds)
                    scratchDisplay.union(scratchBounds)
                }
                minW = scratchDisplay.width() * 0.9f
                minH = scratchDisplay.height() * 0.9f
            }
            for (i in list.indices) {
                val w = list[i]
                if (hasSystem && w.type == AccessibilityWindowInfo.TYPE_SYSTEM) {
                    w.getBoundsInScreen(scratchBounds)
                    if (scratchBounds.width() >= minW && scratchBounds.height() >= minH) return
                } else if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION && w.id !in screensaverWindows) {
                    (windowPackages[w.id] ?: attributedWindows[w.id])?.let { onDisplayAt[it] = now }
                }
            }
            return
        }
        for (i in list.indices) {
            val w = list[i]
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION || w.id in screensaverWindows || !isUncovered(list, w)) continue
            (windowPackages[w.id] ?: attributedWindows[w.id])?.let { onDisplayAt[it] = now }
        }
    }

    /** The active window's root node; null before setup ([WindowReader]). */
    internal fun activeRoot(): AccessibilityNodeInfo? = reader.activeRoot()

    /** Every window on every display; null before setup ([WindowReader]). */
    internal fun windowList(): List<AccessibilityWindowInfo>? = reader.windowList()

    /** Whose window [w] is ([WindowReader.packageOf]). */
    private fun packageOf(w: AccessibilityWindowInfo): String? = reader.packageOf(w)

    /**
     * Brings sessions in line with what is actually on screen. See the class comment. A pass that
     * fails is tried again shortly (never crashing the service, which would stop all covering).
     */
    private fun reconcile() {
        reconcileScheduled = false
        reconcileDueAt = 0L
        if (!isRunning || !::vault.isInitialized) return
        // Before setup (and the explanation it shows first), nothing on screen is looked at.
        if (!vault.isSetupCompleted()) return
        try {
            reconcileNow()
            reconcileFailures = 0
        } catch (t: Throwable) {
            reconcileFailures++
            Log.e(TAG, "Visibility pass failed ($reconcileFailures): ${describe(t)}")
            if (reconcileFailures == 1) DiagnosticLog.log("Visibility check failed; trying again")
            // Backing off, then waiting for the next window event: a lasting fault mustn't spin.
            if (reconcileFailures <= RECONCILE_RETRIES) scheduleReconcile(RECONCILE_DELAY_MS shl (reconcileFailures - 1))
        }
    }

    private fun reconcileNow() {
        // Locking the phone with the screen on (Lockdown) ends every session, even if the
        // keyguard's own window change went by unseen.
        LockStateTracker.onDeviceLockState(isDeviceLocked())
        if (!isInteractive()) return
        // The phone's PIN screen, up for one of BioKey's prompts, isn't always heard going (a
        // gesture can change the windows and say nothing else): the prompt having ended says so.
        if (credentialScreenSeen && !SecurityEngine.INSTANCE.isAuthenticating()) credentialScreenGone()
        val windowList = windowList() ?: return

        val visible = LinkedHashSet<String>()
        val pipWindows = HashMap<String, Int>()
        val windowed = HashSet<String>()
        val displayOf = HashMap<String, Int>()
        val liveIds = HashSet<Int>()
        var active: Pair<String, CharSequence?>? = null
        var focused: Pair<String, CharSequence?>? = null
        var activeId = -1
        var focusedId = -1
        val lockedNow = vault.getLockedPackages()
        val lastFg = foregroundPackage
        val lastFgOpen = lastFg != null && (!vault.isAppLocked(lastFg) || LockStateTracker.isAppUnlocked(lastFg, vault.getTimeoutMode(lastFg)))
        for (w in windowList) {
            liveIds += w.id
            windowTypes[w.id] = w.type
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION || w.id in screensaverWindows) continue
            // Windows that hide from non-tool accessibility services (accessibility-data-sensitive,
            // e.g. BioKey's own or banking apps) can't be read via root: attribute BioKey's own
            // window and locked apps whose launcher/activity title matches before MaskController
            // runs, so unfocused split-screen, PiP, and secondary-display windows are covered too.
            var pkg = packageOf(w)
            if (pkg == null) {
                val titleStr = w.title?.toString()?.takeIf { it.isNotBlank() }
                if (LockStateTracker.ownScreenShowing && !LockScreenActivity.isLockScreenResumed && ownTitle != null && titleStr == ownTitle) {
                    pkg = packageName
                } else if (titleStr != null && !(lastFgOpen && labels.isTitleOf(lastFg, titleStr, lockedNow))) {
                    val lockedMatches = labels.lockedTitled(titleStr, lockedNow).filter { it != packageName }
                    val blockedByOpenLast = lastFgOpen && lockedMatches.any { it in PasswordManager.aliasesOf(lastFg) }
                    if (!blockedByOpenLast) {
                        val candidate = lockedMatches.firstOrNull { isCoverableByVisibility(it) && !isLauncher(it) && needsCover(it) }
                        if (candidate != null) {
                            pkg = candidate
                            windowPackages[w.id] = candidate
                        }
                    }
                }
            }
            val resolved = pkg ?: SessionRules.UNIDENTIFIED_APP
            visible += resolved
            if (w.isInPictureInPictureMode) {
                pipWindows.putIfAbsent(resolved, w.id)
            } else {
                windowed += resolved
                displayOf.putIfAbsent(resolved, w.displayId)
            }
            if (active == null && w.isActive) {
                active = resolved to w.title
                activeId = w.id
            }
            if (focused == null && w.isFocused) {
                focused = resolved to w.title
                focusedId = w.id
            }
        }
        // BioKey's own prompt over its main screen hides every app's window: BioKey is on screen.
        val ownPromptOnly = visible.isEmpty() && LockStateTracker.ownScreenShowing && !LockScreenActivity.isLockScreenResumed &&
            SecurityEngine.INSTANCE.isAuthenticatingFor(packageName)
        if (ownPromptOnly) visible += packageName
        // Nothing app-like on screen (the keyguard, a transition) is not an answer: what is known stays known.
        if (visible.isEmpty()) return
        windowPackages.keys.retainAll(liveIds)
        windowTypes.keys.retainAll(liveIds)
        screensaverWindows.retainAll(liveIds)
        reader.forgetAllBut(liveIds)

        maskControl.update(windowList, full = true)

        if (foregroundPackage == PasswordManager.VIRTUAL_PACKAGE && (PasswordManager.GMS in visible || PasswordManager.CREDENTIAL_MANAGER in visible)) {
            visible += PasswordManager.VIRTUAL_PACKAGE
        }
        val inFront = active ?: focused
        val frontApp = (inFront?.first ?: visible.first()).let {
            if ((it == PasswordManager.GMS || it == PasswordManager.CREDENTIAL_MANAGER) && foregroundPackage == PasswordManager.VIRTUAL_PACKAGE) PasswordManager.VIRTUAL_PACKAGE else it
        }
        androidLock.onFront(frontApp, if (active != null) activeId else focusedId)
        // The launcher's own events don't always say it has come or gone (taps there are only
        // delivered while it is in front).
        val launcherNowInFront = isLauncher(frontApp)
        if (launcherInFront != launcherNowInFront) watchLauncher(launcherNowInFront)
        val coverAllowed = vault.isProtectionActive() && !shield.isShowing && !LockScreenActivity.isLockScreenResumed &&
            !SecurityEngine.INSTANCE.isAuthenticating()
        // A launcher coming back doesn't always say so: the window list does.
        if (isLauncher(frontApp)) {
            foregroundPackage = frontApp
            // Nor, then, is the event heard that ends a trip BioKey started itself (a settings
            // page, the file picker, a lock screen it brought up): Home, however it was reached
            // (a gesture can change the windows and say nothing else), ends the trip and the
            // session it kept, as any app that isn't the trip's does ([handleForeground]).
            if (LockStateTracker.isOwnTripActive()) {
                LockStateTracker.clearSelfProtection()
                LockStateTracker.lockOwnApp()
            }
            // And Home reached from the phone's PIN screen, with its prompt still thought up.
            if (credentialScreenSeen) credentialScreenGone()
        }
        // Nor does BioKey's main screen (its window can't always be read, nor names an activity):
        // BioKey knows it's showing, and the window in front is its own (titled as BioKey's), or
        // its own prompt over it.
        if (LockStateTracker.ownScreenShowing && !LockScreenActivity.isLockScreenResumed && (
                frontApp == packageName ||
                    (frontApp == SessionRules.UNIDENTIFIED_APP && ownTitle != null && inFront?.second?.toString() == ownTitle) ||
                    (frontApp == SYSTEM_UI && SecurityEngine.INSTANCE.isAuthenticatingFor(packageName))
                )
        ) foregroundPackage = packageName
        // What the prompt hides is still there: the last real look stands.
        if (!ownPromptOnly) lastAppsOnScreen = visible.toList()
        // So does what a lock screen hides: the locked apps under it are asked for with it (their
        // sessions may end meanwhile, as the screen goes off: looked at as the prompt asks).
        if (!ownPromptOnly && !LockScreenActivity.isLockScreenResumed) {
            lockedOnScreen = visible.filterTo(LinkedHashSet()) { vault.isAppLocked(it) }
        }
        // Apps a prompt named beside its own a moment ago, on screen now: unlocked by it.
        for (pkg in visible) LockStateTracker.claimNamed(pkg)
        val outcome = rules.reconcile(
            SessionRules.Screen(
                visible = visible,
                pip = pipWindows.keys - windowed,
                front = frontApp,
                lastForeground = foregroundPackage,
                now = SystemClock.elapsedRealtime(),
                coverAllowed = coverAllowed,
                frontTitle = inFront?.second?.toString()?.takeIf { frontApp == SessionRules.UNIDENTIFIED_APP }
            )
        )
        outcome.recheckInMs?.let(::scheduleReconcile)
        val cover = outcome.cover
        if (cover != null) {
            if (outcome.coverInPip) {
                Log.i(TAG, "Locked app $cover in picture-in-picture couldn't be masked; bringing it out")
                maskControl.coverFromPip(cover, pipWindows[cover])
            } else {
                // Beside BioKey's own screen, unlocked and in front (split screen, as protection
                // resumes from it, say): its lock screen closes back onto BioKey, a trip BioKey
                // starts itself rather than the owner leaving it.
                val coverDisplay = displayOf[cover] ?: displayOf[SessionRules.UNIDENTIFIED_APP]
                if (cover != frontApp && isPhoneScreen(coverDisplay) && isOwnScreenInFront(frontApp)) LockStateTracker.beginOwnLockScreenHop(cover)
                lock(cover, "on screen without a session", coverDisplay)
            }
            return
        }
        // BioKey's own settings pages in split screen or a window event that was missed.
        if (coverAllowed && visible.size > 1) {
            for (pkg in visible) {
                if (SelfProtectionDetector.isHostPackage(this, pkg) && shouldGuardSelf() &&
                    !LockStateTracker.isRecentlyAbandoned(SELF_PROTECTION_PENDING_KEY) &&
                    (selfProtection?.isGuardedScreen(pkg, null) == true)
                ) {
                    triggerSelfProtection()
                    return
                }
            }
        }
    }

    private fun windowPackage(window: AccessibilityWindowInfo) = WindowReader.windowPackage(window)

    /**
     * See [ForegroundRules.isHopTarget]; keyboards and unreadable windows also leave a hop running,
     * but not BioKey's own main screen (unreadable too): going there is leaving the app.
     */
    private fun isHopTarget(pkg: String): Boolean = when {
        // BioKey's main screen in front (its prompt over it, say): the app was left for BioKey.
        isOwnMainScreenInFront() -> false
        else -> isHopTargetOtherwise(pkg)
    }

    private fun isHopTargetOtherwise(pkg: String): Boolean = when (pkg) {
        SessionRules.UNIDENTIFIED_APP -> true
        // BioKey's lock screen (for a locked helper) is; its main screen, which its events don't
        // name (their classes are views'), isn't: BioKey knows which is showing.
        packageName -> !LockStateTracker.ownScreenShowing
        else -> pkg in ForegroundRules.inputMethods(this) || ForegroundRules.isHopTarget(this, pkg, lastClassByPackage[pkg])
    }

    /** BioKey's main screen is the one in front ([LockStateTracker.ownScreenShowing], taken as the app in front). */
    private fun isOwnMainScreenInFront() = foregroundPackage == packageName && LockStateTracker.ownScreenShowing

    // -------------------------------------------------------------------------------------------
    // Android's own App lock
    // -------------------------------------------------------------------------------------------

    /** A tap-predicted cover lowered for Android's App lock prompt: see [AndroidAppLockWatch.Host.lowerTapCover]. */
    private fun lowerTapCover(now: Long): String? {
        val tapped = shield.targetPackage?.takeIf { shield.isPredicted } ?: return null
        shield.hide()
        return expectedLaunch?.takeIf { it.first == tapped && expectedUniquely && now - it.second < PREDICTION_WAIT_MS }?.first
    }

    // -------------------------------------------------------------------------------------------
    // Abandoned locks
    // -------------------------------------------------------------------------------------------

    /**
     * An abandoned lock's cooldown has ended. If its app came back meanwhile (a fast tap on its
     * icon, a quick switch, a trampoline), nothing else will look at it again: cover it now.
     */
    private fun onAbandonCooldownOver(pkg: String) {
        guarded("Abandoned lock check") {
            if (!isRunning || !::vault.isInitialized || !isInteractive()) return
            // Abandoned again since: that one's own check follows.
            if (LockStateTracker.isRecentlyAbandoned(pkg)) return
            if (pkg == SELF_PROTECTION_PENDING_KEY) {
                mainHandler.removeCallbacks(trailingSelfProtectionRunnable)
                checkSelfProtectionAgain()
                return
            }
            if (!shield.isShowing && !LockScreenActivity.isLockScreenResumed && needsCover(pkg) &&
                !LockStateTracker.isRegularLockPending(pkg)
            ) {
                val front = windowList()?.let(::frontWindow)
                if (front != null && packageOf(front) == pkg && !isExitTransition(pkg)) {
                    lock(pkg, "re-opened while its lock screen was closing", front.displayId)
                    return
                }
            }
            // Split screen, picture-in-picture, another window: the visibility pass covers those.
            scheduleReconcile(0L)
        }
    }

    /** Locked apps whose windows are patched: never covered by a full-screen cover too. */
    private fun maskedApps(): Set<String> = if (::maskControl.isInitialized) maskControl.maskedApps else emptySet()

    /**
     * See [lockedAppsOnScreenWith]: the locked apps without a session that were on screen as
     * [pkg]'s lock screen came up (under it now), are patched (beside it, or on another display),
     * or are on screen now, each a coverable app other than [pkg] and BioKey. Read as the prompt
     * asks, so one unlocked or gone meanwhile isn't named.
     */
    private fun lockedOnScreenWith(pkg: String): List<String> {
        if (!::vault.isInitialized) return emptyList()
        val found = LinkedHashSet<String>(lockedOnScreen)
        found += maskedApps()
        windowList()?.forEach { w ->
            if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION && w.id !in screensaverWindows) packageOf(w)?.let(found::add)
        }
        // Covered moments ago with it, and still without a lock screen of its own: the other half of
        // a split screen formed under the cover (from Recents, say), whose window no list ever
        // showed, as the cover was up before either half came. One that was left, or pushed away by
        // another app, since, isn't (needsCover).
        val now = SystemClock.elapsedRealtime()
        coveredAt.values.removeAll { now - it >= COVERED_WITH_MS }
        val coveredWith = coveredAt.keys.filterTo(HashSet()) { needsCover(it) }
        found += coveredWith
        val same = PasswordManager.aliasesOf(pkg)
        return found.filter {
            it !in same && it != SessionRules.UNIDENTIFIED_APP && isCoverableByVisibility(it) && !isLauncher(it) &&
                needsCover(it, ignoreAbandoned = it !in coveredWith)
        }
    }

    /** Apps covered lately ([lock]), and when: see [lockedOnScreenWith]. */
    private val coveredAt = HashMap<String, Long>()

    /** What [MaskController] asks of the service. */
    private val maskHost = object : MaskController.Host {
        override fun windowList() = this@BioKeyAccessibilityService.windowList()
        override fun knownPackage(windowId: Int) = windowPackages[windowId] ?: attributedWindows[windowId]
        override fun packageOf(window: AccessibilityWindowInfo) = this@BioKeyAccessibilityService.packageOf(window)
        override fun isCoverable(pkg: String) = isCoverableByVisibility(pkg)
        override fun isOwnWindow(window: AccessibilityWindowInfo) = this@BioKeyAccessibilityService.isOwnWindow(window)
        override fun promptContentBounds(window: AccessibilityWindowInfo): Rect? {
            val root = runCatching { window.root }.getOrNull() ?: return null
            return try {
                val whole = Rect().also(window::getBoundsInScreen)
                // With room to spare around it: a patch right up against the prompt's edge would crowd it.
                val margin = (PROMPT_MARGIN_DP * resources.displayMetrics.density).toInt()
                AccessibilityNodes.contentBounds(root, whole, PROMPT_NODES)?.apply { inset(-margin, -margin) }
            } finally {
                root.release()
            }
        }
        override fun isInteractive() = this@BioKeyAccessibilityService.isInteractive()
        override fun isKeyguardLocked() = this@BioKeyAccessibilityService.isKeyguardLocked()
        override fun needsCover(pkg: String) = this@BioKeyAccessibilityService.needsCover(pkg, ignoreAbandoned = true)
        override fun isOwnScreenInFront(front: String?) = this@BioKeyAccessibilityService.isOwnScreenInFront(front)
        override fun mayBe(target: String, pkg: String?) = this@BioKeyAccessibilityService.mayBe(target, pkg)
        override fun lock(pkg: String, why: String, displayId: Int?) = this@BioKeyAccessibilityService.lock(pkg, why, displayId)
        override fun bringLockScreenForward(pkg: String, displayId: Int) =
            launchLockScreen(pkg, isSelfProtection = false, displayId = displayId, reprompt = true)
        override fun guarded(what: String, block: () -> Unit) = this@BioKeyAccessibilityService.guarded(what, block)
        override fun describe(t: Throwable) = this@BioKeyAccessibilityService.describe(t)
    }

    // -------------------------------------------------------------------------------------------
    // Foreground changes
    // -------------------------------------------------------------------------------------------

    /**
     * [target] came to the front; [exitTransition], if already known, is [isExitTransition] for it.
     * [displayId] is the display it is on, when known (see [displayOf]). [identified]: by a window
     * of its own (its events, or read from it), not one only taken to be its ([attributedWindows]).
     */
    private fun handleForeground(target: String, cls: String, exitTransition: Boolean? = null, displayId: Int? = null, identified: Boolean = true) {
        // A screensaver's own activity (in the Clock's package, say): see handleEvent.
        if (cls == ForegroundRules.DREAM_ACTIVITY && screensaversOn() && target in screensaverApps()) return
        // BioKey's own windows (lock screen, main UI) have their own authentication.
        if (target == packageName) {
            if (cls == MainActivity::class.java.name) {
                LockStateTracker.clearSelfProtection()
                foregroundPackage = target
            }
            return
        }
        // Keyboards, permission dialogs, the shade etc. float over the current app: no app switch.
        if (isSystemOrOverlay(target, cls)) return
        // BioKey's backup file picker is the one trip its own session survives.
        if (LockStateTracker.isOwnPickerActive() && target !in ForegroundRules.DOCUMENTS_UI) LockStateTracker.lockOwnApp()
        // Another app's lock screen BioKey brought up over its own screen is a trip it started
        // itself ([reconcileNow], [onPipExpandOver]): any other app coming to the front ends it.
        // The app it is for, coming back beside BioKey once unlocked, is that lock screen closing,
        // whose own end ends the trip unless BioKey is back (LockStateTracker.endOwnLockScreenHop):
        // its window can say so before BioKey's screen has resumed.
        if (!LockStateTracker.isOwnLockScreenHopFor(target) && LockStateTracker.isOwnLockScreenHopActive()) LockStateTracker.lockOwnApp()

        val isLauncher = isLauncher(target)
        // Recents lives in the launcher: watch it (and taps there) while it's in front. Turning
        // that off takes two IPCs, so it waits until the cover is decided.
        if (isLauncher) {
            watchLauncher(true)
            if (contentForRecents) recents.scanSoon(target)
        } else {
            // The app identified itself (or another one did): no unreadable window to wait for.
            expectedLaunch = null
        }
        onAppInFront(target, cls, isLauncher, exitTransition, displayId, identified)
        if (!isLauncher && launcherInFront) watchLauncher(false)
    }

    private fun onAppInFront(target: String, cls: String, isLauncher: Boolean, exitTransition: Boolean?, displayId: Int?, identified: Boolean) {
        val isRecents = isLauncher && isRecentsOverviewClass(cls)
        val previous = foregroundPackage

        // Android's App lock cover's moment is over with any app in front (not a stale launcher
        // event while it's still up): the app it was for, by a window of its own, passed its prompt.
        if (androidLock.isPending()) windowList()
        if (androidLock.isPending() && (!isLauncher || frontIsLauncher())) androidLock.onAppInFront(target, identified)

        // Stale launcher events can arrive while an app (or a pending cover) is really in front.
        if (isLauncher && !isRecents) {
            val shieldPkg = shield.targetPackage
            if (shield.isShowing && shieldPkg != null && LockStateTracker.isRegularLockPending(shieldPkg)) return
            // Home in front: whatever was covered isn't on screen any more.
            coveredAt.clear()
        }

        // Swiping to Overview from a lock that was never passed: don't leave the app a tap away.
        if (isRecents && previous != null && previous != packageName &&
            vault.isAppLocked(previous) && !LockStateTracker.isAppUnlocked(previous, vault.getTimeoutMode(previous))
        ) {
            Log.i(TAG, "Overview opened from locked $previous; going Home")
            foregroundPackage = target
            pressHome()
            shield.hide()
            return
        }

        if (!SelfProtectionDetector.isHostPackage(this, target)) {
            mainHandler.removeCallbacks(revokeSelfProtectionAfterExitRunnable)
            LockStateTracker.clearSelfProtection()
            if (LockStateTracker.isExternalNavigationActive()) {
                LockStateTracker.lockOwnApp()
            }
        }

        foregroundPackage = target

        // The first app in front after an unlock: if BioKey's lock screen closed onto a helper the
        // unlocked app had open over itself, its session has arrived and hops there (compatibility
        // mode does the same). Anything else, and it must still reach the screen in time.
        rules.noteInFront(target, SystemClock.elapsedRealtime())

        if (isLauncher || !vault.isAppLocked(target)) {
            // A tap-predicted cover outlives launcher events (the app is still on its way) but
            // not a different app taking the screen.
            val keep = LockStateTracker.isRegularLockPending(shield.targetPackage.orEmpty()) ||
                (shield.isPredicted && isLauncher)
            if (!keep) shield.hide()
            return
        }

        if (LockStateTracker.isAppUnlocked(target, vault.getTimeoutMode(target))) {
            LockStateTracker.onAppVisible(target)
            rules.noteOnScreen(target)
            shield.hide()
            return
        }

        if (LockStateTracker.isRecentlyAbandoned(target)) {
            // Its lock screen went a moment ago and it is back in front already (a quick switch,
            // which sends no tap to clear the cooldown, or an app that put itself over its own
            // lock screen). Only covered again at once where its lock screen was displaced rather
            // than left (an app opening its main screen from its launch one, as it starts): it
            // mustn't stay usable either, so otherwise Home, as compatibility mode does. On the
            // way out of a real exit a second Home changes nothing; other displays are left to the
            // checks when the cooldown ends.
            if (isPhoneScreen(displayId) && isInFront(target) && !isExitTransition(target)) {
                if (LockStateTracker.coverAgainAfterDisplaced(target)) {
                    lock(target, "came back over its lock screen", displayId)
                    return
                }
                pressHome()
            }
            shield.hide()
            return
        }

        if (SecurityEngine.INSTANCE.isAuthenticatingFor(target) || LockStateTracker.isRegularLockPending(target)) {
            // Its lock screen waiting behind the keyguard: nothing goes over the keyguard for it
            // unless it is over the keyguard itself.
            if (isPhoneScreen(displayId) && isKeyguardLocked() && isInteractive() && !isOnDisplay(target)) {
                awaitOverKeyguard(target, "opened")
                return
            }
            // Its lock screen from when the phone locked waits behind the keyguard; opened over it
            // now (the lock-screen camera, say), it's left there uncovered, if allowed.
            if (isPhoneScreen(displayId) && letsThroughOverKeyguard(target)) return
            if (!LockScreenActivity.isLockScreenResumed || LockScreenActivity.activeLockedTarget != target) {
                if (isPhoneScreen(displayId)) raiseShield(target) { launchLockScreen(target, isSelfProtection = false) }
                launchLockScreen(target, isSelfProtection = false, displayId)
            }
            return
        }
        if (exitTransition ?: isExitTransition(target)) return
        lock(target, "opened", displayId)
    }

    /** A locked app was swiped away in Recents: its session ends now, whatever its re-lock delay. */
    private fun onClosedFromRecents(appName: String) {
        for (pkg in lockedPackagesNamed(appName)) {
            Log.i(TAG, "$pkg closed from Recents; session ended")
            LockStateTracker.lockPackage(pkg, "closed from Recents")
        }
    }

    /** "Clear all" in Recents closes every app: every session ends. */
    private fun onClearAllRecents() {
        Log.i(TAG, "Recents cleared; all sessions ended")
        LockStateTracker.lockAll(reason = "Recents cleared")
    }

    private fun isRecentsOverviewClass(cls: String): Boolean {
        if (cls.isBlank()) return false
        val lower = cls.lowercase()
        // Primary Home activities must NEVER be classified as Overview/Recents:
        if (lower.endsWith("nexuslauncheractivity") ||
            lower.endsWith("launcheractivity") ||
            lower.endsWith("quicksteplauncher") ||
            lower.endsWith(".launcher")
        ) {
            return false
        }
        return lower.contains("overview") ||
            lower.contains("recents") ||
            lower.contains("taskstack") ||
            (lower.contains("quickstep") && !lower.contains("launcher"))
    }

    /**
     * [pkg] was in front as the screen went off (or a screensaver came over it) and is locked now:
     * its lock screen starts behind the keyguard (no shield: that would show over it). Without this, the keyguard's exit
     * animation shows the app for a moment before the phone-unlocked broadcast covers it.
     */
    private fun coverLeftOnScreen(pkg: String, why: String = "on screen as the phone locked") {
        // A home screen is never covered, even one left switched on.
        if (!isRunning || isLauncher(pkg) || !vault.isProtectionActive() || !needsCover(pkg)) return
        DiagnosticLog.log("Covered $pkg ($why)")
        LockStateTracker.setRegularLockPending(pkg)
        launchLockScreen(pkg, isSelfProtection = false, behindKeyguard = true)
    }

    /** Covers [target] and starts its lock screen, on [displayId] when known (the display its window is on). */
    private fun lock(target: String, why: String, displayId: Int? = null) {
        // Nothing goes over a screensaver: what it came over was seen to as it started, and its
        // own windows (an app's, for Photos' or the Clock's) are no app opening.
        if (LockStateTracker.screensaverShowing) return
        foregroundPackage = target
        // The keyguard is up: only an app on display over it (the camera) is covered there, so the
        // keyguard never shows which app another one was started behind it.
        if (isPhoneScreen(displayId) && isKeyguardLocked() && isInteractive() && !isOnDisplay(target)) {
            awaitOverKeyguard(target, why)
            return
        }
        // Over it: the lock-screen camera or emergency dialer opens there uncovered, if allowed.
        if (isPhoneScreen(displayId) && letsThroughOverKeyguard(target)) return
        if (LockStateTracker.isRegularLockPending(target) &&
            LockScreenActivity.isLockScreenResumed &&
            LockScreenActivity.activeLockedTarget == target
        ) return
        // Once per cover, not once per event of an app still starting under it.
        if (!isLockScreenOnItsWay(target, displayId)) DiagnosticLog.log("Covered $target ($why)")
        LockStateTracker.setRegularLockPending(target)
        coveredAt[target] = SystemClock.elapsedRealtime()
        // The shield covers the phone's own screen; on another display the app's patch is its
        // cover, put up by the visibility pass: brought forward, so it doesn't wait for one.
        // An app that provides the screensaver (Clock, Photos): its screensaver's window can be
        // seen before the broadcast saying a screensaver started. Covered at once all the same,
        // in case it is the app, but its lock screen waits a moment: a screensaver takes the cover down.
        if (isPhoneScreen(displayId) && target in screensaverApps()) {
            screensaverAppCoveredAt = target to SystemClock.elapsedRealtime()
            raiseShield(target) { }
            mainHandler.postDelayed({
                if (!isRunning) return@postDelayed
                if (LockStateTracker.screensaverShowing) {
                    if (shield.targetPackage == target) shield.hide()
                    LockStateTracker.clearRegularLockPending(target)
                } else {
                    launchLockScreen(target, isSelfProtection = false, displayId)
                }
            }, SCREENSAVER_SETTLE_MS)
            return
        }
        if (isPhoneScreen(displayId)) {
            raiseShield(target) { launchLockScreen(target, isSelfProtection = false) }
        } else {
            scheduleReconcile(0L)
        }
        launchLockScreen(target, isSelfProtection = false, displayId)
    }

    /**
     * [target] came forward with the keyguard up, but isn't on display: an app started behind the
     * keyguard (from a notification, say) waits there for the phone to be unlocked, and one over it
     * (the camera) can say so before its window is up. Looked for again every moment for a while:
     * on display, it's covered over the keyguard; still not, its lock screen waits behind it.
     */
    private fun awaitOverKeyguard(target: String, why: String, attempt: Int = 0) {
        if (attempt == 0 && !awaitingOverKeyguard.add(target)) return
        mainHandler.postDelayed({
            if (target !in awaitingOverKeyguard) return@postDelayed
            if (!isRunning || !::vault.isInitialized || !needsCover(target)) {
                awaitingOverKeyguard -= target
                return@postDelayed
            }
            when {
                // The screen went off: the screen-off cover sees to it.
                !isInteractive() -> awaitingOverKeyguard -= target
                // Unlocked meanwhile: looked at as usual.
                !isKeyguardLocked() -> {
                    awaitingOverKeyguard -= target
                    reevaluateForeground()
                }
                isOnDisplay(target) -> {
                    awaitingOverKeyguard -= target
                    lock(target, why)
                }
                attempt + 1 < OVER_KEYGUARD_CHECKS -> awaitOverKeyguard(target, why, attempt + 1)
                else -> {
                    awaitingOverKeyguard -= target
                    coverLeftOnScreen(target, "$why behind the keyguard")
                }
            }
        }, OVER_KEYGUARD_CHECK_MS)
    }
    private val awaitingOverKeyguard = HashSet<String>()

    /**
     * The app on screen as the screen went off with sessions kept until the phone locks
     * ([LockStateTracker.awaitingPhoneLock]): covered behind the keyguard once it does ([onLockAll]).
     */
    private var leftAtScreenOff: String? = null

    private fun isKeyguardUpInTheDark() = !isInteractive() && isKeyguardLocked()

    /**
     * With sessions kept through a screen-off until the phone locks, looks every
     * [PHONE_LOCK_CHECK_MS] (of the phone awake: none in deep sleep, as Android's own lock wakes
     * it) whether it has, while the screen stays off: locked, every session ends and the app left
     * on screen is covered behind the keyguard ([onLockAll]). Window changes in the dark say so
     * too; this is for a lock they missed.
     */
    private var phoneLockCheckDelay = PHONE_LOCK_CHECK_MS

    private fun checkPhoneLockInTheDark() {
        phoneLockCheckDelay = PHONE_LOCK_CHECK_MS
        mainHandler.removeCallbacks(phoneLockCheck)
        mainHandler.postDelayed(phoneLockCheck, phoneLockCheckDelay)
    }

    private val phoneLockCheck: Runnable = Runnable {
        guarded("Phone lock check") {
            if (!isRunning || !LockStateTracker.awaitingPhoneLock || isInteractive()) return@guarded
            LockStateTracker.onDeviceLockState(isDeviceLocked(), ::isKeyguardUpInTheDark)
            if (LockStateTracker.awaitingPhoneLock) {
                if (LockStateTracker.isTrustedKeyguardSeen) {
                    phoneLockCheckDelay = (phoneLockCheckDelay * 2).coerceAtMost(PHONE_LOCK_CHECK_MAX_MS)
                }
                mainHandler.postDelayed(phoneLockCheck, phoneLockCheckDelay)
            }
        }
    }

    /**
     * The lock-screen camera or emergency dialer let open over the keyguard ([letsThroughOverKeyguard]),
     * until the phone is unlocked: then it's covered like any app.
     */
    private var keyguardLetThrough: String? = null

    /**
     * Whether [pkg], over the keyguard on the phone's own screen, is left uncovered there: it's
     * the phone's lock-screen camera or emergency dialer ([ForegroundRules.isKeyguardApp]) and the
     * owner lets those open over the lock screen (on by default, as Android's own App lock does).
     * Whoever holds the locked phone can take photos and make emergency calls, and see only what
     * the camera took meanwhile, as with no app lock at all. Only while the phone stays locked:
     * once it's unlocked with [pkg] still in front, it's covered and asked for as usual
     * ([onKeyguardMaybeGone]). An app started behind the keyguard rather than over it is covered
     * there as before ([awaitOverKeyguard]), as is everything with the setting off.
     *
     * Only the very screen that answers the lock screen's camera or emergency call ([cls], its
     * activity, as the window's events name it): any other screen of the app shown over the
     * keyguard is covered. One whose events haven't named it yet (its starting window comes first)
     * is given [KEYGUARD_SCREEN_WAIT_MS] to; still unnamed then, it's covered ([awaitKeyguardScreen]).
     */
    private fun letsThroughOverKeyguard(pkg: String, cls: String? = lastClassByPackage[pkg]): Boolean {
        if (!vault.isKeyguardCameraAllowed() || !ForegroundRules.isKeyguardApp(this, pkg)) return false
        if (!isKeyguardLocked() || !isInteractive() || !isOnDisplay(pkg)) return false
        val screen = cls?.takeIf { it.isNotEmpty() && !isViewClass(it) }
        when {
            screen != null -> if (screen !in ForegroundRules.keyguardActivities(this, pkg)) return false
            pkg in keyguardScreenUnnamed -> return false
            else -> awaitKeyguardScreen(pkg)
        }
        if (keyguardLetThrough != pkg) DiagnosticLog.log("$pkg opened over the lock screen (its camera or emergency calls): covered once the phone is unlocked")
        keyguardLetThrough = pkg
        return true
    }

    /** Apps over the keyguard whose screen is being waited on to name itself ([awaitKeyguardScreen]). */
    private val awaitingKeyguardScreen = HashSet<String>()
    /** Apps over the keyguard whose screen didn't name itself in time: covered there, until the phone is unlocked or the screen goes off. */
    private val keyguardScreenUnnamed = HashSet<String>()

    /**
     * [pkg] is over the keyguard but no event has named its screen yet: in [KEYGUARD_SCREEN_WAIT_MS]
     * it must have named the lock-screen camera's or emergency dialer's, or it's covered (fail closed).
     */
    private fun awaitKeyguardScreen(pkg: String) {
        if (!awaitingKeyguardScreen.add(pkg)) return
        mainHandler.postDelayed({
            guarded("Lock-screen camera check") {
                awaitingKeyguardScreen -= pkg
                val screen = lastClassByPackage[pkg]?.takeIf { it.isNotEmpty() && !isViewClass(it) }
                if (screen != null && screen in ForegroundRules.keyguardActivities(this, pkg)) return@guarded
                keyguardScreenUnnamed += pkg
                if (keyguardLetThrough == pkg) keyguardLetThrough = null
                // Gone meanwhile (it closed, or crashed): nothing of it shows, nothing to cover.
                if (isRunning && ::vault.isInitialized && needsCover(pkg) && isKeyguardLocked() && isOnDisplayNow(pkg)) {
                    lock(pkg, "over the lock screen, not as its camera or emergency calls")
                }
            }
        }, KEYGUARD_SCREEN_WAIT_MS)
    }

    /** The keyguard may have gone: an app let open over it ([letsThroughOverKeyguard]) is looked at now, not at the next event. */
    private fun onKeyguardMaybeGone() {
        if (keyguardLetThrough == null || isKeyguardLocked()) return
        keyguardLetThrough = null
        reevaluateForeground()
        scheduleReconcile(0L)
    }

    /** Whether [event]'s own window is on display (not behind the keyguard): read without asking the app. */
    private fun isEventWindowOnDisplay(event: AccessibilityEvent): Boolean {
        val list = windowList() ?: return false
        val w = list.firstOrNull { it.id == event.windowId } ?: return false
        return w.type == AccessibilityWindowInfo.TYPE_APPLICATION && isUncovered(list, w)
    }

    /**
     * Whether [pkg] has had a screen on display since the screen last went off, just now or in the
     * last moments ([onDisplayAt]), or the window list shows one now. Main thread only.
     */
    private fun isOnDisplay(pkg: String): Boolean {
        onDisplayAt[pkg]?.let { if (SystemClock.elapsedRealtime() - it < ON_DISPLAY_MEMORY_MS) return true }
        return isOnDisplayNow(pkg)
    }

    /** Whether the window list shows a screen of [pkg] on display now, whatever was seen moments ago. */
    private fun isOnDisplayNow(pkg: String): Boolean {
        val windows = runCatching { windowList() }.getOrNull() ?: return false
        return windows.any {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.id !in screensaverWindows && isUncovered(windows, it) &&
                (windowPackages[it.id] ?: attributedWindows[it.id] ?: packageOf(it)) == pkg
        }
    }

    /**
     * Whether window [w] of [list] (top first) is on display: no full-screen system window (the
     * keyguard, a screensaver's overlay, the shade pulled down) is above it. An app started behind
     * the keyguard can be listed while it's there (starting cold); one over it (the camera) is
     * listed above it.
     */
    private fun isUncovered(list: List<AccessibilityWindowInfo>, w: AccessibilityWindowInfo): Boolean {
        val displayId = w.displayId
        var hasSystemAbove = false
        for (i in list.indices) {
            val other = list[i]
            if (other.id == w.id) break
            if (other.displayId == displayId && other.type == AccessibilityWindowInfo.TYPE_SYSTEM) {
                hasSystemAbove = true
                break
            }
        }
        if (!hasSystemAbove) return true
        // The display's extent, as its windows show it (a folded phone's outer screen is smaller).
        scratchDisplay.setEmpty()
        for (i in list.indices) {
            val other = list[i]
            if (other.displayId != displayId) continue
            other.getBoundsInScreen(scratchBounds)
            scratchDisplay.union(scratchBounds)
        }
        val minW = scratchDisplay.width() * 0.9f
        val minH = scratchDisplay.height() * 0.9f
        for (i in list.indices) {
            val other = list[i]
            if (other.id == w.id) return true
            if (other.displayId != displayId || other.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
            other.getBoundsInScreen(scratchBounds)
            if (scratchBounds.width() >= minW && scratchBounds.height() >= minH) return false
        }
        return true
    }

    /** The apps whose screensavers are chosen in Android's settings ("screensaver_components"). */
    private fun screensaverApps(): Set<String> = cachedScreensaverApps ?: runCatching {
        // The one chosen, or Android's default when none was.
        val chosen = Settings.Secure.getString(contentResolver, "screensaver_components")?.takeIf { it.isNotBlank() }
            ?: Settings.Secure.getString(contentResolver, "screensaver_default_component").orEmpty()
        if (chosen.isEmpty()) emptySet()
        else chosen.split(',').mapNotNullTo(HashSet()) { ComponentName.unflattenFromString(it.trim())?.packageName }
    }.getOrDefault(emptySet()).also { cachedScreensaverApps = it }

    /**
     * Whether [event] is from a screensaver's window: its own activity, or (Photos', the Clock's) a
     * window of bare views from the app that provides it, with screensavers switched on, which
     * isn't one of the app's screens (a screen's first event names its activity: [activityWindows]).
     * Remembered by window ([screensaverWindows]); if no screensaver starts soon after, it wasn't
     * one ([forgetUnconfirmedScreensaverWindows]).
     */
    private fun isScreensaverWindow(event: AccessibilityEvent, pkg: String, cls: String): Boolean {
        val id = event.windowId
        if (id >= 0 && id in screensaverWindows) return true
        val found = (cls == ForegroundRules.DREAM_ACTIVITY || (isViewClass(cls) && id >= 0 && id !in activityWindows)) &&
            screensaversOn() && pkg in screensaverApps()
        if (!found) {
            if (id >= 0 && cls.isNotEmpty() && !isViewClass(cls)) activityWindows += id
            return false
        }
        if (id >= 0) {
            screensaverWindows += id
            mainHandler.removeCallbacks(forgetUnconfirmedScreensaverWindows)
            mainHandler.postDelayed(forgetUnconfirmedScreensaverWindows, SCREENSAVER_WINDOW_MS)
        }
        return true
    }

    private fun isViewClass(cls: String) = cls.startsWith("android.widget.") || cls.startsWith("android.view.")

    /** Whether screensavers are switched on in Android's settings (off, or unknown: no screensaver windows). */
    private fun screensaversOn(): Boolean = cachedScreensaversOn ?: runCatching {
        Settings.Secure.getInt(contentResolver, "screensaver_enabled", 0) == 1
    }.getOrDefault(false).also { cachedScreensaversOn = it }

    /**
     * Windows taken for a screensaver's with none started since ([SCREENSAVER_WINDOW_MS]): an
     * app's after all, looked at again like any other.
     */
    private val forgetUnconfirmedScreensaverWindows = Runnable {
        if (LockStateTracker.screensaverShowing || screensaverWindows.isEmpty()) return@Runnable
        screensaverWindows.clear()
        scheduleReconcile(0L)
    }

    /**
     * Windows whose events named an activity: an app's screens, never a screensaver's. Kept while
     * off screen too (an app's window keeps its id in the background); window ids aren't reused,
     * so only the oldest go, past [MAX_ACTIVITY_WINDOWS].
     */
    private val activityWindows = java.util.Collections.newSetFromMap(object : LinkedHashMap<Int, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Boolean>?) = size > MAX_ACTIVITY_WINDOWS
    })

    /**
     * Apps whose screens a window list showed, and when, since the screen last went off (or a
     * screensaver started): see [hasScreenShowing].
     */
    private val onDisplayAt = HashMap<String, Long>()

    /** Windows [isScreensaverWindow] found, by id, while they're on screen. */
    private val screensaverWindows = HashSet<Int>()

    /** An app that provides the screensaver, covered at once with its lock screen held back ([lock]), and when. */
    private var screensaverAppCoveredAt: Pair<String, Long>? = null

    private fun reevaluateForeground() {
        // Also posted with a delay: the service may have stopped meanwhile.
        if (!isRunning || !::vault.isInitialized) return
        // Before setup (and the explanation it shows first), nothing on screen is looked at.
        if (!vault.isSetupCompleted()) return
        try {
            // The window in front, from the window list: its app is known from its events, and only
            // a window never seen is asked (an IPC into the app, which waits for its UI thread),
            // at the very moment a locked app left on screen is to be covered.
            val list = windowList()
            val front = list?.let(::frontWindow)
            // Only a screensaver on screen: nothing to look at (its root would be its app's).
            if (front == null && list?.any { it.id in screensaverWindows } == true) return
            val pkg: String?
            val windowId: Int
            if (front != null) {
                pkg = packageOf(front)
                windowId = front.id
            } else {
                val root = activeRoot()
                pkg = root?.packageName?.toString()
                windowId = root?.windowId ?: -1
                root?.release()
            }
            if (pkg == null) {
                // Unreadable (an app hiding its windows, the keyguard on its way out): the window list
                // still says what is on screen.
                scheduleReconcile(0L)
                return
            }
            if (SelfProtectionDetector.isHostPackage(this, pkg) && !isConfirmingDeviceCredential) {
                activeSelfProtectionHost = pkg
                updateContentMonitoring(needsSelfProtectionMonitoring())
                if (shouldGuardSelf() && (selfProtection?.isGuardedScreen(pkg, null) == true)) {
                    triggerSelfProtection()
                    return
                }
            }
            // A window says which package, not which screen: Credential Manager or Play services
            // is the password manager only if a window event of its own said so. Otherwise it is a
            // sign-in sheet over another app.
            val target = if (pkg == PasswordManager.CREDENTIAL_MANAGER || pkg == PasswordManager.GMS) {
                if (windowPackages[windowId] == PasswordManager.VIRTUAL_PACKAGE || foregroundPackage == PasswordManager.VIRTUAL_PACKAGE) {
                    PasswordManager.VIRTUAL_PACKAGE
                } else pkg
            } else pkg
            // No activity class: neither a window nor a root (whose class is a view's) has one.
            handleForeground(target, cls = "", identified = windowId !in attributedWindows)
            scheduleReconcile()
        } catch (t: Throwable) {
            Log.e(TAG, "Foreground check failed: ${describe(t)}")
            // Whatever it should have covered is looked for in the window list instead.
            scheduleReconcile(0L)
        }
    }

    // -------------------------------------------------------------------------------------------
    // Self-protection
    // -------------------------------------------------------------------------------------------

    private fun shouldGuardSelf(): Boolean =
        // A constant false in the Play build: R8 drops every guard behind it.
        SecurityVault.selfProtectionAvailable &&
            vault.isSetupCompleted() &&
            vault.isProtectionActive() &&
            vault.isAccessibilitySelfProtectionEnabled() &&
            !LockStateTracker.isSelfProtectionGranted() &&
            !SecurityEngine.INSTANCE.isAuthenticatingFor(SELF_PROTECTION_PENDING_KEY)

    /** A guarded page is on screen: fine if already authorised, else challenged. Returns whether a challenge started. */
    private fun onGuardedScreen(): Boolean {
        if (!SecurityVault.selfProtectionAvailable) return false
        mainHandler.removeCallbacks(revokeSelfProtectionAfterExitRunnable)
        if (LockStateTracker.isSelfProtectionGranted()) {
            LockStateTracker.markSelfProtectionVisitedGuardedScreen()
            updateContentMonitoring(false)
            return false
        }
        if (!shouldGuardSelf()) return false
        triggerSelfProtection()
        return true
    }

    private fun triggerSelfProtection() {
        if (LockStateTracker.isRegularLockPending(SELF_PROTECTION_PENDING_KEY) &&
            LockScreenActivity.isLockScreenResumed &&
            LockScreenActivity.activeLockedTarget == SELF_PROTECTION_PENDING_KEY
        ) return
        LockStateTracker.setRegularLockPending(SELF_PROTECTION_PENDING_KEY)
        Log.i(TAG, "Guarding a BioKey system settings screen")
        DiagnosticLog.log("Guarding a page that could switch BioKey off")
        raiseShield(SELF_PROTECTION_PENDING_KEY) {
            launchLockScreen(SELF_PROTECTION_PENDING_KEY, isSelfProtection = true)
        }
        launchLockScreen(SELF_PROTECTION_PENDING_KEY, isSelfProtection = true)
    }

    private fun navigateBackFromGuardedSelfProtection() {
        if (!SecurityVault.selfProtectionAvailable) return
        LockStateTracker.markLockAbandoned(SELF_PROTECTION_PENDING_KEY)
        LockStateTracker.clearSelfProtection()
        mainHandler.postDelayed({
            if (!isRunning) return@postDelayed
            guarded("Leaving a guarded page") {
                performGlobalAction(GLOBAL_ACTION_BACK)
                shield.hide()
                mainHandler.postDelayed({
                    if (!isRunning) return@postDelayed
                    guarded("Leaving a guarded page") {
                        val host = activeSelfProtectionHost
                        if (host != null && shouldGuardSelf() && (selfProtection?.isGuardedScreen(host, null) == true)) {
                            pressHome()
                        }
                    }
                }, 220L)
            }
        }, 60L)
    }

    // -------------------------------------------------------------------------------------------
    // Foreground resolution and classification
    // -------------------------------------------------------------------------------------------

    /**
     * The app an event's window belongs to. Google Password Manager's own screens get its virtual
     * package ([PasswordManager.resolve]); a sign-in or passkey sheet of Credential Manager keeps
     * its own package, which [isSystemOrOverlay] treats as an overlay over the app below.
     */
    private fun resolveForegroundPackage(event: AccessibilityEvent): String? {
        val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return null
        if (pkg != PasswordManager.GMS && pkg != PasswordManager.CREDENTIAL_MANAGER) return pkg
        val title = if (pkg == PasswordManager.GMS && event.text.isNotEmpty()) event.text.joinToString(" ") else null
        return PasswordManager.resolve(pkg, event.className?.toString(), title) ?: pkg
    }

    private fun isLauncher(pkg: String): Boolean = ForegroundRules.isLauncher(this, pkg)

    /** The PIN, pattern or password screen BioKey's prompt hands over to; the classes are the detector's, so both agree. */
    private fun isDeviceCredentialScreen(pkg: String, cls: String): Boolean {
        if (!SecurityEngine.INSTANCE.isAuthenticating()) return false
        if (pkg != "com.android.settings" && pkg != "com.miui.securitycenter" && pkg != "com.android.systemui") return false
        if (!ForegroundRules.isSystemPackage(this, pkg)) return false
        return SelfProtectionDetector.isCredentialConfirmationClass(cls)
    }

    private fun isSystemOrOverlay(pkg: String, cls: String): Boolean {
        if (pkg == PasswordManager.VIRTUAL_PACKAGE) return false
        // A floating system window, unless its app is one the user locked (Digital Wellbeing, with
        // its icon turned on): then its screens are that app's, covered from their first event.
        if (ForegroundRules.isSystemOverlay(this, pkg)) return !vault.isAppLocked(pkg)
        // Anything of Credential Manager's that isn't the password manager is a passkey/sign-in
        // sheet over another app.
        if (pkg == PasswordManager.CREDENTIAL_MANAGER) return true
        if (pkg in ForegroundRules.inputMethods(this)) return true
        if (isDeviceCredentialScreen(pkg, cls)) return true
        return false
    }

    // -------------------------------------------------------------------------------------------
    // Lock screen launching
    // -------------------------------------------------------------------------------------------

    /** Whether [target] (or, for [SELF_PROTECTION_PENDING_KEY], a guarded settings page) is still on the phone's screen, uncovered by an unlock. */
    private fun isStillExposed(target: String): Boolean = if (target == SELF_PROTECTION_PENDING_KEY) {
        val foreground = activeRoot()?.let { root -> root.packageName?.toString().also { root.release() } }
            ?: foregroundPackage
        foreground != null && SelfProtectionDetector.isHostPackage(this, foreground) && shouldGuardSelf() && (selfProtection?.isGuardedScreen(foreground, null) == true)
    } else {
        !LockStateTracker.isAppUnlocked(target, vault.getTimeoutMode(target)) && isUnderShield(target)
    }

    /** Shield timed out: relaunch the lock if the locked app is still on screen, else let it go. */
    private fun onShieldTimeout(target: String, attempt: Int): Boolean {
        try {
            val stillExposed = isStillExposed(target)
            // A screensaver showing: nothing is covered over it (and its own window isn't the app).
            if (!stillExposed || LockStateTracker.screensaverShowing) return false
            // An app that provides the screensaver: its lock screen waits out lock()'s moment, which
            // tells it apart from its screensaver.
            screensaverAppCoveredAt?.let { (pkg, at) ->
                if (pkg == target && SystemClock.elapsedRealtime() - at < SCREENSAVER_SETTLE_MS) return true
            }
            if (attempt > 0) Log.w(TAG, "Lock screen missing after shield timeout (attempt $attempt); relaunching")
            LockStateTracker.setRegularLockPending(target)
            launchLockScreen(target, isSelfProtection = target == SELF_PROTECTION_PENDING_KEY, force = true)
            return true
        } catch (t: Throwable) {
            Log.e(TAG, "Shield check failed: ${describe(t)}")
            // Keep the cover and look again; after its last attempt the shield fails closed (Home).
            return true
        }
    }

    /**
     * Whether [target] is still on the phone's screen under the shield: in front, or any of its
     * windows still there (split screen, freeform).
     */
    private fun isUnderShield(target: String): Boolean {
        val list = windowList()
        val front = list?.let(::frontWindow)?.let(::packageOf)
            ?: activeRoot()?.let { root -> root.packageName?.toString().also { root.release() } }
            ?: foregroundPackage
        if (mayBe(target, front)) return true
        return list?.any { w ->
            w.type == AccessibilityWindowInfo.TYPE_APPLICATION && w.displayId == Display.DEFAULT_DISPLAY &&
                !w.isInPictureInPictureMode && mayBe(target, packageOf(w))
        } == true
    }

    /**
     * Starts [targetPkg]'s lock screen. An app still starting sends several window events before
     * the lock screen it already has on its way resumes, and each would start it again (a pending
     * intent made and sent, then the lock screen's onNewIntent on the main thread drawing the
     * cover): a start for the same app and display within [LAUNCH_REPEAT_MS] is skipped. The
     * shield's checks start it again whenever it hasn't appeared, with [force], as does a start
     * asked for on purpose ([reprompt]).
     */
    private fun launchLockScreen(
        targetPkg: String,
        isSelfProtection: Boolean,
        displayId: Int? = null,
        reprompt: Boolean = false,
        force: Boolean = false,
        behindKeyguard: Boolean = false
    ) {
        if (!force && !reprompt && isLockScreenOnItsWay(targetPkg, displayId)) return
        if (LockLauncher.launch(this, targetPkg, isSelfProtection, displayId, reprompt, behindKeyguard)) {
            lastLaunch = Triple(targetPkg, displayId ?: Display.DEFAULT_DISPLAY, SystemClock.uptimeMillis())
        } else {
            lastLaunch = null
            // Could not cover the app: fail closed by leaving it (on another display its patch stays over it).
            if (isPhoneScreen(displayId)) {
                DiagnosticLog.log("Lock screen for $targetPkg couldn't be started; went Home")
                goHomeAnyway()
                shield.hide()
            } else if (targetPkg !in maskControl.maskedApps) {
                DiagnosticLog.log("Lock screen for $targetPkg couldn't be started on another display and it isn't masked; went Home")
                goHome(displayId)
                goHomeAnyway()
            } else {
                DiagnosticLog.log("Lock screen for $targetPkg couldn't be started on another display; its patch stays")
            }
        }
    }

    /** Home, as the service presses it, or else as any app asks for it: how a cover that can't do its job fails closed. */
    private fun goHomeAnyway() {
        if (!pressHome()) goHome()
    }

    /**
     * Puts the cover up over [target] (BioKey's own settings pages too, as [SELF_PROTECTION_PENDING_KEY]),
     * [onTapped] bringing its lock screen. The cover's own checks then see that its lock screen
     * comes up, and fail closed if it doesn't ([onShieldTimeout]); a cover that couldn't go up
     * checks nothing, and Android can refuse a lock screen started from the background without a
     * word. So then it's looked at once, [LOCK_SCREEN_CHECK_MS] later: not up, and [target] still
     * on screen, Home takes it off screen.
     */
    private fun raiseShield(target: String, onTapped: () -> Unit) {
        if (shield.show(target, onTapped)) return
        // One look per app at a time: its next events while it starts ask for the same.
        if (!lockScreenChecks.add(target)) return
        DiagnosticLog.log("Cover for $target couldn't be shown; checking its lock screen comes up")
        mainHandler.postDelayed({ guarded("Lock screen check") { failClosedIfNoLockScreen(target) } }, LOCK_SCREEN_CHECK_MS)
    }

    /** Apps a [failClosedIfNoLockScreen] look is on its way for. */
    private val lockScreenChecks = HashSet<String>()

    /** [target]'s lock screen should be up by now ([raiseShield]): if it isn't and [target] is still exposed, Home. */
    private fun failClosedIfNoLockScreen(target: String) {
        lockScreenChecks -= target
        if (!isRunning || !::vault.isInitialized) return
        if (LockScreenActivity.isLockScreenResumed && LockScreenActivity.activeLockedTarget == target) return
        // Behind the keyguard (or a screensaver) nothing shows: its lock screen waits there.
        if (!isInteractive() || LockStateTracker.screensaverShowing || (isKeyguardLocked() && !isOnDisplay(target))) return
        if (!isStillExposed(target)) return
        DiagnosticLog.log("Lock screen for $target didn't appear; went Home")
        goHomeAnyway()
    }

    /** The last lock screen started (app, display, when), for [isLockScreenOnItsWay]. */
    private var lastLaunch: Triple<String, Int, Long>? = null

    /**
     * [targetPkg]'s lock screen was started on [displayId] moments ago and no lock screen has
     * resumed since: one that came up and was pushed away (an app opening over it) must start again.
     */
    private fun isLockScreenOnItsWay(targetPkg: String, displayId: Int?): Boolean {
        val (pkg, display, at) = lastLaunch ?: return false
        if (pkg != targetPkg || display != (displayId ?: Display.DEFAULT_DISPLAY)) return false
        if (LockScreenActivity.isLockScreenResumed || LockScreenActivity.resumedAt >= at) return false
        return SystemClock.uptimeMillis() - at < LAUNCH_REPEAT_MS
    }

    // -------------------------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------------------------

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::shield.isInitialized) shield.onConfigurationChanged()
        if (::maskControl.isInitialized) maskControl.refreshPalette()
        if (::vault.isInitialized) {
            when (AppInfoCache.onConfigurationChange(newConfig)) {
                AppInfoCache.ConfigChange.FULL -> {
                    AppInfoCache.reload(this, vault.getLockedPackages())
                    // In the new language, as Android's prompt and the launcher's "Clear all" now are.
                    androidLock.onLanguage()
                    recents.onLanguage()
                }
                AppInfoCache.ConfigChange.THEME_ONLY -> {
                    // Only light/dark changed: keep all rendered icons, labels, and accents intact.
                    AppInfoCache.refreshSchemes(this, vault.getLockedPackages())
                }
                AppInfoCache.ConfigChange.NONE -> Unit
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        onStopped()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        onStopped()
        userUnlockedReceiver?.let {
            bestEffort { unregisterReceiver(it) }
            userUnlockedReceiver = null
        }
        bestEffort { unregisterReceiver(deviceStateReceiver) }
        super.onDestroy()
    }

    /** The phone's PIN screen was up for one of BioKey's prompts, and hasn't been seen gone yet. */
    private var credentialScreenSeen = false

    /**
     * The phone's PIN screen, up for one of BioKey's prompts, has gone (answered, backed out of,
     * or left for another app). BioKey's own screen, stopped behind it, kept its session meanwhile
     * ([MainActivity.onStop]: that isn't leaving BioKey): if it doesn't come back now, BioKey was
     * left from the PIN screen, and its session ends as it would have had it been left directly.
     */
    private fun credentialScreenGone() {
        isConfirmingDeviceCredential = false
        if (!credentialScreenSeen) return
        credentialScreenSeen = false
        mainHandler.removeCallbacks(ownScreenDidntComeBack)
        mainHandler.postDelayed(ownScreenDidntComeBack, OWN_RETURN_MS)
    }

    private val ownScreenDidntComeBack = Runnable {
        if (!LockStateTracker.ownScreenShowing && LockStateTracker.isOwnAppUnlocked() && !LockStateTracker.isOwnTripActive()) {
            DiagnosticLog.log("BioKey locked: left from the phone's PIN screen")
            LockStateTracker.lockOwnApp()
        }
    }

    private fun onStopped() {
        if (!isRunning) return
        isRunning = false
        activeService = null
        isConfirmingDeviceCredential = false
        credentialScreenSeen = false
        mainHandler.removeCallbacksAndMessages(null)
        reconcileScheduled = false
        reconcileDueAt = 0L
        awaitingOverKeyguard.clear()
        androidLock.clear()
        if (::maskControl.isInitialized) maskControl.stop()
        // A Recents look still pending would end a session after the service has gone.
        if (recentsCreated) recents.reset()
        LockStateTracker.removeLockAllListener(onLockAll)
        LockStateTracker.removeLockAbandonedListener(onLockAbandoned)
        LockStateTracker.removeAppUnlockListener(onAppUnlocked)
        LockStateTracker.removeAppLockListener(onAppLocked)
        bestEffort { contentResolver.unregisterContentObserver(inputMethodObserver) }
        bestEffort { contentResolver.unregisterContentObserver(screensaverObserver) }
        cachedScreensaversOn = null
        cachedScreensaverApps = null
        // Nothing enforces sessions while the service is gone, so none may outlive it.
        LockStateTracker.lockAll(reason = "accessibility engine stopped")
        if (::shield.isInitialized) shield.destroy()
        if (::maskControl.isInitialized) maskControl.clear()
        if (::labels.isInitialized) labels.shutdown()
        androidLock.shutdown()
        if (::vault.isInitialized && vault.isSetupCompleted()) {
            // Hand over to compatibility mode if it's set up (e.g. Advanced Protection was just turned on).
            ProtectionEngine.refresh(this)
            if (!UsageWatchService.isRunning) ProtectionAlerts.serviceStopped(this)
        }
        Log.w(TAG, "Accessibility service stopped")
    }
}
