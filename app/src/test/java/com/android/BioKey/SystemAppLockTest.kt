package com.android.BioKey

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Rect
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityRecord
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.core.app.ApplicationProvider
import com.android.BioKey.core.data.LockTimeoutMode
import com.android.BioKey.core.data.ProfileAuthPolicy
import com.android.BioKey.core.diagnostics.DiagnosticLog
import com.android.BioKey.core.security.AlsoLockedByAndroid
import com.android.BioKey.core.security.LockStateTracker
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.core.security.UnlockAttempts
import com.android.BioKey.feature.lock.BioKeyAccessibilityService
import com.android.BioKey.feature.lock.ForegroundRules
import com.android.BioKey.feature.lock.LockScreenActivity
import com.android.BioKey.feature.lock.SystemAppLock
import com.android.BioKey.feature.lock.SystemAppLockPrompt
import java.time.Duration
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/**
 * Living alongside Android's own App lock (Android 17 QPR3): its cover is recognised, never covered
 * and never taken for the app it's for; BioKey's cover from the tap is lowered so Android's prompt
 * shows; an app locked by both asks once, only where Android's own prompt named it (one app on the
 * phone of that name), and it came straight after the cover went; else, and where the owner wants
 * BioKey's own say, BioKey asks too. An app only Android locks is left alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemAppLockTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val x = "com.example.notes"
    private val other = "com.example.diary"
    private val launcher = "com.google.android.apps.nexuslauncher"
    private val systemUi = "com.android.systemui"
    private val coverWindowId = 7
    private val promptWindowId = 9
    private val title = "Verify it's you"
    private val oneApp = "This app is protected with app lock"
    private lateinit var vault: SecurityVault
    private lateinit var engine: ServiceController<BioKeyAccessibilityService>
    private val whole = Rect(0, 0, 320, 470)

    @Before
    fun start() {
        SecurityVault.getInstance(context).awaitPendingWrites()
        context.getSharedPreferences("biokey_vault", Context.MODE_PRIVATE).edit().clear().commit()
        SecurityVault.resetForTests()
        LockStateTracker.resetForTests()
        LockScreenActivity.forgetResumeForTests()
        AlsoLockedByAndroid.clear(context)
        UnlockAttempts.load(context)
        UnlockAttempts.setEnabled(context, false)
        install(x, "Notes")
        install(other, "Diary")
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = systemUi
            applicationInfo = ApplicationInfo().apply {
                packageName = systemUi
                flags = ApplicationInfo.FLAG_SYSTEM
            }
        })
        vault = SecurityVault.getInstance(context)
        vault.setSetupCompletedSync(true)
        vault.setAppLock(x, true)
        DiagnosticLog.clear()
        val home = ComponentName(launcher, "$launcher.NexusLauncherActivity")
        shadowOf(context.packageManager).apply {
            addActivityIfNotPresent(home)
            addIntentFilterForActivity(home, IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addCategory(Intent.CATEGORY_DEFAULT)
            })
        }
        ForegroundRules.resetSystemLists()
        engine = Robolectric.buildService(BioKeyAccessibilityService::class.java).create()
        BioKeyAccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(engine.get())
        // Android's words, in English, as on the owner's phone.
        engine.get().androidLock.promptWords = SystemAppLockPrompt(oneApp, "%1\$s and %2\$s are protected with app lock", null, title)
        // The apps' names are read in place, not on a thread of their own the test would have to wait for.
        engine.get().androidLock.namesReader = Executor { it.run() }
        idle()
        homeInFront()
    }

    @After
    fun stop() {
        vault.setSetupCompletedSync(false)
        engine.destroy()
        LockScreenActivity.setStateForTests(null)
        ForegroundRules.resetSystemLists()
        UnlockAttempts.setEnabled(context, false)
    }

    /** [pkg] installed, named [label], with a home-screen icon. */
    private fun install(pkg: String, label: String) {
        shadowOf(context.packageManager).apply {
            installPackage(PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    nonLocalizedLabel = label
                }
            })
            val main = ComponentName(pkg, "$pkg.MainActivity")
            addActivityIfNotPresent(main)
            addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
    }

    private fun idle(ms: Long = 500) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun window(id: Int, pkg: String?, active: Boolean = true): AccessibilityWindowInfo =
        AccessibilityWindowInfo.obtain().also { w ->
            shadowOf(w).apply {
                setId(id)
                setType(AccessibilityWindowInfo.TYPE_APPLICATION)
                setDisplayId(Display.DEFAULT_DISPLAY)
                setBoundsInScreen(whole)
                setActive(active)
                setFocused(active)
                if (pkg != null) setRoot(AccessibilityNodeInfo.obtain().apply { packageName = pkg })
            }
        }

    /** A window of SystemUI's, titled [windowTitle], showing [texts]. */
    private fun systemUiWindow(id: Int, windowTitle: String, vararg texts: String): AccessibilityWindowInfo {
        val root = AccessibilityNodeInfo.obtain().apply { packageName = systemUi }
        for (t in texts) shadowOf(root).addChild(AccessibilityNodeInfo.obtain().apply { packageName = systemUi; text = t })
        return AccessibilityWindowInfo.obtain().also { w ->
            shadowOf(w).apply {
                setId(id)
                setType(AccessibilityWindowInfo.TYPE_SYSTEM)
                setDisplayId(Display.DEFAULT_DISPLAY)
                setBoundsInScreen(whole)
                setActive(true)
                setFocused(true)
                setRoot(root)
            }
            AccessibilityWindowInfo::class.java.getDeclaredMethod("setTitle", CharSequence::class.java).apply { isAccessible = true }.invoke(w, windowTitle)
        }
    }

    private fun onScreen(vararg windows: AccessibilityWindowInfo) =
        shadowOf(engine.get()).setWindowsOnDisplay(Display.DEFAULT_DISPLAY, windows.toList())

    private fun send(type: Int, pkg: String, cls: String, text: String? = null, windowId: Int = -1, wait: Long = 500) {
        engine.get().onAccessibilityEvent(AccessibilityEvent(type).apply {
            packageName = pkg
            className = cls
            if (text != null) this.text.add(text)
            if (windowId >= 0) {
                AccessibilityRecord::class.java.getDeclaredMethod("setWindowId", Int::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(this, windowId)
            }
        })
        idle(wait)
    }

    private fun homeInFront() {
        onScreen(window(1, launcher))
        send(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, launcher, "$launcher.NexusLauncherActivity", windowId = 1)
    }

    /** The owner taps [label]'s icon on the home screen. */
    private fun tapIcon(label: String) =
        send(AccessibilityEvent.TYPE_VIEW_CLICKED, launcher, "android.widget.TextView", label, wait = 100)

    /** Android's App lock intercepts the launch: its see-through cover over the home screen. */
    private fun androidCoverComesUp() {
        onScreen(window(coverWindowId, SystemAppLock.PACKAGE), window(1, launcher, active = false))
        send(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, SystemAppLock.PACKAGE, SystemAppLock.COVER_CLASS, windowId = coverWindowId, wait = 100)
    }

    /** Its prompt comes up over it, showing [texts] (its scrim takes every app's window out of the list). */
    private fun androidPromptSays(vararg texts: String, windowTitle: String = title) {
        onScreen(systemUiWindow(promptWindowId, windowTitle, *texts))
        send(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, systemUi, "android.widget.FrameLayout", wait = 100)
    }

    /** The prompt for Notes, as Android words it. */
    private fun androidAsksForNotes() = androidPromptSays(title, "Notes", oneApp, "Use PIN")

    /** Android's prompt passed: its cover and prompt go, and Android starts [pkg] as it was opened. */
    private fun androidLetsThrough(pkg: String) {
        onScreen(window(2, pkg))
        send(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, pkg, "$pkg.MainActivity", windowId = 2)
    }

    private fun shield() =
        BioKeyAccessibilityService::class.java.getDeclaredField("shield").apply { isAccessible = true }.get(engine.get()) as com.android.BioKey.feature.lock.InstantShieldOverlay

    private fun covered(pkg: String) = DiagnosticLog.entries().map { it.text }.filter { it.startsWith("Covered $pkg ") }

    private fun homePresses() = shadowOf(engine.get()).globalActionsPerformed.count { it == GLOBAL_ACTION_HOME }

    private fun lockScreensStarted(): Int {
        var started = 0
        while (true) {
            val intent = shadowOf(context).nextStartedActivity ?: return started
            if (intent.component?.className == LockScreenActivity::class.java.name) started++
        }
    }

    @Test
    fun theCoverFromTheTapIsLoweredSoAndroidsPromptShows() {
        tapIcon("Notes")
        assertTrue(shield().isShowing)
        androidCoverComesUp()
        assertFalse(shield().isShowing)
        assertEquals(0, lockScreensStarted())
        assertEquals(emptyList<String>(), covered(x))
        assertEquals(0, homePresses())
        assertTrue(DiagnosticLog.entries().any { it.text == "Android's App lock is asking, just after a tap on $x" })
        assertEquals(setOf(x), AlsoLockedByAndroid.apps.value)
    }

    @Test
    fun anAppLockedByBothAsksOnce() {
        tapIcon("Notes")
        androidCoverComesUp()
        androidAsksForNotes()
        assertTrue(DiagnosticLog.entries().any { it.text == "Android's App lock prompt names $x" })
        androidLetsThrough(x)
        assertTrue(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(emptyList<String>(), covered(x))
        assertEquals(0, lockScreensStarted())
        assertTrue(DiagnosticLog.entries().any { it.text == "$x opened through Android's App lock: not asked again" })
        // Left for Home, it locks again as usual.
        homeInFront()
        idle(1_000)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
    }

    @Test
    fun theAppsNamesAreReadAgainWhenThePhonesLanguageChanges() {
        // Read once, in English.
        androidCoverComesUp()
        androidAsksForNotes()
        androidLetsThrough(x)
        assertTrue(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        LockStateTracker.lockAll(reason = "test")
        homeInFront()
        // The language changes: Notes is Notizen now, on its icon and on Android's prompt. No app
        // was installed or updated, so only the language says the names are out of date.
        install(x, "Notizen")
        RuntimeEnvironment.setQualifiers("+de")
        engine.get().onConfigurationChanged(context.resources.configuration)
        // (The prompt's own words would be read from Android here; the test's stand in for them.)
        engine.get().androidLock.promptWords = SystemAppLockPrompt(oneApp, "%1\$s and %2\$s are protected with app lock", null, title)
        androidCoverComesUp()
        androidPromptSays(title, "Notizen", oneApp, "Use PIN")
        androidLetsThrough(x)
        assertTrue(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(emptyList<String>(), covered(x))
    }

    /** The apps' names are read when the test says, on another thread, as they are on a phone. */
    private class QueuedReads : Executor {
        val waiting = ArrayList<Runnable>()
        override fun execute(read: Runnable) {
            waiting += read
        }

        fun run() {
            val reads = waiting.toList()
            waiting.clear()
            Thread { reads.forEach(Runnable::run) }.apply { start(); join() }
        }
    }

    @Test
    fun aPromptThatCameBeforeTheNamesWereReadIsPlacedOnceTheyAre() {
        val reads = QueuedReads()
        engine.get().androidLock.namesReader = reads
        androidCoverComesUp()
        // Asked for as the cover comes, before its prompt is even up.
        assertEquals(1, reads.waiting.size)
        androidAsksForNotes()
        // Not read yet, the prompt can't be placed, not now and not at the look a moment later.
        idle(1_000)
        assertEquals(1, reads.waiting.size)
        assertEquals(emptySet<String>(), AlsoLockedByAndroid.apps.value)
        reads.run()
        idle()
        // Read: the prompt still up is looked at again, and names Notes.
        assertEquals(setOf(x), AlsoLockedByAndroid.apps.value)
        androidLetsThrough(x)
        assertTrue(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(emptyList<String>(), covered(x))
    }

    @Test
    fun theNamesAreReadAgainAsThePhonesAppsChangeNotAsAPromptWaits() {
        val reads = QueuedReads()
        engine.get().androidLock.namesReader = reads
        // The engine starting: read once, ahead of any prompt.
        engine.get().androidLock.warmUp()
        assertEquals(1, reads.waiting.size)
        reads.run()
        idle()
        // An app is installed (in any profile: the launcher's own list says so). A moment after
        // the last such change they are read again, with no prompt in sight.
        shadowOf(context.getSystemService(LauncherApps::class.java)).notifyPackageAdded("com.example.new")
        idle(100)
        assertEquals(0, reads.waiting.size)
        idle(2_500)
        assertEquals(1, reads.waiting.size)
        reads.run()
        idle()
        // So the next prompt is placed at once.
        androidCoverComesUp()
        androidAsksForNotes()
        assertEquals(0, reads.waiting.size)
        assertEquals(setOf(x), AlsoLockedByAndroid.apps.value)
    }

    @Test
    fun aLaunchWithoutATapIsPlacedByAndroidsPrompt() {
        androidCoverComesUp()
        androidAsksForNotes()
        androidLetsThrough(x)
        assertTrue(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(emptyList<String>(), covered(x))
    }

    @Test
    fun aTapAloneIsNoReasonNotToAsk() {
        tapIcon("Notes")
        androidCoverComesUp()
        // No prompt could be read: whatever was tapped, BioKey asks too.
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(listOf("Covered $x (opened)"), covered(x))
    }

    @Test
    fun aHeadsUpWithThePromptsWordsIsntThePrompt() {
        androidCoverComesUp()
        // A notification over the cover, titled Notes, saying Android's words: not its prompt.
        androidPromptSays("Notes", oneApp, windowTitle = "Notification shade")
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(listOf("Covered $x (opened)"), covered(x))
    }

    @Test
    fun aNameAnotherAppSharesSaysNothing() {
        // Another app, which BioKey doesn't lock, is called Notes too.
        install("com.example.othernotes", "Notes")
        androidCoverComesUp()
        androidAsksForNotes()
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(listOf("Covered $x (opened)"), covered(x))
    }

    @Test
    fun androidsPromptForAnotherAppIsNoUnlockOfThisOne() {
        tapIcon("Notes")
        androidCoverComesUp()
        // Its prompt is for Diary, which BioKey doesn't lock.
        androidPromptSays(title, "Diary", oneApp)
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(listOf("Covered $x (opened)"), covered(x))
    }

    @Test
    fun theAppMustComeAsTheCoverGoes() {
        androidCoverComesUp()
        androidAsksForNotes()
        // The cover and its prompt go, and nothing comes for a while.
        onScreen()
        engine.get().onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED).apply {
            AccessibilityEvent::class.java.getDeclaredMethod("setWindowChanges", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(this, AccessibilityEvent.WINDOWS_CHANGE_REMOVED)
        })
        idle(2_000)
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(listOf("Covered $x (opened)"), covered(x))
    }

    @Test
    fun faceOrFingerprintOnlyStillAsksAfterAndroid() {
        vault.setBiometricOnly(true)
        androidCoverComesUp()
        androidAsksForNotes()
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(listOf("Covered $x (opened)"), covered(x))
        assertTrue(DiagnosticLog.entries().any { it.text == "$x opened through Android's App lock; asking again (face or fingerprint only)" })
    }

    /** A change to the windows on screen that no app's event told of. */
    private fun windowsChanged() {
        engine.get().onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED).apply {
            AccessibilityEvent::class.java.getDeclaredMethod("setWindowChanges", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(this, AccessibilityEvent.WINDOWS_CHANGE_REMOVED)
        })
        idle(100)
    }

    @Test
    fun aPromptAfterAndroidsCoverWentIsntAndroids() {
        // A real cover (another app's), cancelled; then some app's own prompt, worded as Android's.
        androidCoverComesUp()
        onScreen(window(1, launcher))
        windowsChanged()
        androidAsksForNotes()
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(listOf("Covered $x (opened)"), covered(x))
    }

    @Test
    fun aPromptAfterAndroidsOwnDoesntKeepItsMomentGoing() {
        androidCoverComesUp()
        androidAsksForNotes()
        // Cancelled, and another app's prompt is up in the same moment, in a window of its own.
        onScreen(systemUiWindow(promptWindowId + 1, title, title, "Notes", oneApp, "Use PIN"))
        windowsChanged()
        idle(3_000)
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
    }

    @Test
    fun aProfileStricterThanAndroidStillAsksAfterIt() {
        // Android's prompt always takes the screen lock, which this profile doesn't.
        val profile = vault.createProfile("Private", "shield")
        vault.addAppsToProfile(profile.id, listOf(x))
        for (policy in listOf(ProfileAuthPolicy.BIOMETRIC_ONLY, ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE)) {
            vault.setProfileAuthPolicy(profile.id, policy)
            DiagnosticLog.clear()
            androidCoverComesUp()
            androidAsksForNotes()
            androidLetsThrough(x)
            assertFalse("$policy", LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
            assertTrue("$policy", DiagnosticLog.entries().any { it.text == "$x opened through Android's App lock; asking again (face or fingerprint only)" })
            homeInFront()
        }
    }

    @Test
    fun failedUnlockAlertsStillAskAfterAndroid() {
        // Misses on Android's prompt never reach BioKey: it asks itself, so they're noted.
        UnlockAttempts.setEnabled(context, true)
        androidCoverComesUp()
        androidAsksForNotes()
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(listOf("Covered $x (opened)"), covered(x))
        assertTrue(DiagnosticLog.entries().any { it.text == "$x opened through Android's App lock; asking again (failed unlock alerts are on)" })
    }

    @Test
    fun cancelledOnAndroidsPromptTheAppIsCoveredIfItOpensAfterwards() {
        androidCoverComesUp()
        androidAsksForNotes()
        // Cancelled: the cover goes, the home screen is in front again.
        homeInFront()
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(listOf("Covered $x (opened)"), covered(x))
    }

    @Test
    fun anotherAppAfterTheCoverIsNoUnlockOfIt() {
        vault.setAppLock(other, true)
        androidCoverComesUp()
        androidAsksForNotes()
        // Something else came to the front instead: it isn't the app Android was asked about.
        androidLetsThrough(other)
        assertFalse(LockStateTracker.isAppUnlocked(other, LockTimeoutMode.IMMEDIATE))
        assertEquals(listOf("Covered $other (opened)"), covered(other))
        // Nor is the app it was for, opening later.
        LockScreenActivity.setStateForTests(null)
        homeInFront()
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
    }

    @Test
    fun oneOfAndroidsPromptsForSeveralAppsLetsEachThrough() {
        vault.setAppLock(other, true)
        androidCoverComesUp()
        androidPromptSays(title, "Notes and Diary are protected with app lock")
        androidLetsThrough(x)
        androidLetsThrough(other)
        assertTrue(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.GRACE_5_MINUTES))
        assertTrue(LockStateTracker.isAppUnlocked(other, LockTimeoutMode.GRACE_5_MINUTES))
    }

    @Test
    fun anAppOnlyAndroidLocksIsLeftAlone() {
        // The owner is in Notes, unlocked; Notes opens Diary, which only Android locks.
        LockStateTracker.onAppUnlocked(x)
        onScreen(window(2, x))
        send(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, x, "$x.MainActivity", windowId = 2)
        onScreen(window(coverWindowId, SystemAppLock.PACKAGE), window(2, x, active = false))
        send(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, SystemAppLock.PACKAGE, SystemAppLock.COVER_CLASS, windowId = coverWindowId)
        androidPromptSays(title, "Diary", oneApp)
        idle(2_000)
        assertEquals(0, lockScreensStarted())
        assertEquals(0, homePresses())
        assertTrue(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(emptySet<String>(), AlsoLockedByAndroid.apps.value)
        // Passed: Diary opens; Notes is left as usual.
        androidLetsThrough(other)
        idle(1_000)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(emptyList<String>(), covered(other))
    }

    @Test
    fun anAppAlreadyOpenComesBackFromBehindItsCoverInItsOwnWindow() {
        // Notes was open before (its window known), and Android covered it in its task meanwhile.
        onScreen(window(2, x))
        send(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, x, "$x.MainActivity", windowId = 2)
        LockStateTracker.onAppUnlocked(x)
        LockStateTracker.lockPackage(x)
        LockScreenActivity.setStateForTests(null)
        homeInFront()
        DiagnosticLog.clear()
        lockScreensStarted()
        // Opened from Recents: Android's cover is in front, in Notes' own task.
        androidCoverComesUp()
        androidAsksForNotes()
        // Passed: the cover goes, and Notes' own window comes back without an event of its own.
        onScreen(window(2, x))
        engine.get().onAccessibilityEvent(AccessibilityEvent(AccessibilityEvent.TYPE_WINDOWS_CHANGED).apply {
            AccessibilityRecord::class.java.getDeclaredMethod("setWindowId", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(this, 2)
            AccessibilityEvent::class.java.getDeclaredMethod("setWindowChanges", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(this, AccessibilityEvent.WINDOWS_CHANGE_ACTIVE)
        })
        idle()
        assertTrue(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(emptyList<String>(), covered(x))
        assertEquals(0, lockScreensStarted())
    }

    @Test
    fun theScreenGoingOffEndsTheWait() {
        androidCoverComesUp()
        androidAsksForNotes()
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        idle()
        androidLetsThrough(x)
        assertFalse(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
    }

    @Test
    fun androidsSentenceIsReadInAnyOrderALanguagePutsItsNamesIn() {
        val words = SystemAppLockPrompt("Diese App ist gesperrt", "%2\$s und %1\$s sind gesperrt", title = "Identität bestätigen")
        assertEquals(listOf("Notes", "Diary"), words.namesIn(listOf("Diary und Notes sind gesperrt")))
        assertEquals(listOf("Notes"), words.namesIn(listOf("Identität bestätigen", "Diese App ist gesperrt", "Notes")))
        assertEquals(null, words.namesIn(listOf("Notes", "Diary")))
        assertTrue(words.isPromptWindow("Identität bestätigen"))
        assertTrue(words.isPromptWindow("BiometricPrompt"))
        assertFalse(words.isPromptWindow("Notification shade"))
    }

    @Test
    fun whatHasAgedIsForgottenAsBioKeyStartsAndWhileItRuns() {
        val start = System.currentTimeMillis()
        val kept = context.getSharedPreferences("biokey_android_app_lock", Context.MODE_PRIVATE)
        try {
            // Seen once, and Android's App lock switched off for it since: no prompt ever notes it again.
            AlsoLockedByAndroid.clock = { start }
            AlsoLockedByAndroid.note(context, x)
            assertEquals(setOf(x), kept.all.keys)
            // BioKey's screen is looked at within the month, then after it, in the same process.
            AlsoLockedByAndroid.clock = { start + AlsoLockedByAndroid.FORGET_AFTER_MS - 1 }
            AlsoLockedByAndroid.refresh(context)
            assertEquals(setOf(x), AlsoLockedByAndroid.apps.value)
            AlsoLockedByAndroid.clock = { start + AlsoLockedByAndroid.FORGET_AFTER_MS + 1 }
            AlsoLockedByAndroid.refresh(context)
            assertEquals(emptySet<String>(), AlsoLockedByAndroid.apps.value)
            assertEquals(emptySet<String>(), kept.all.keys)
            // And one still on the phone as BioKey next starts, a month on, goes then.
            kept.edit().putLong(other, start).commit()
            AlsoLockedByAndroid.forgetLoadedForTests()
            AlsoLockedByAndroid.load(context)
            assertEquals(emptySet<String>(), AlsoLockedByAndroid.apps.value)
            assertEquals(emptySet<String>(), kept.all.keys)
        } finally {
            AlsoLockedByAndroid.clock = System::currentTimeMillis
            AlsoLockedByAndroid.clear(context)
        }
    }

    @Test
    fun anAppNotSeenLockedByAndroidForAMonthIsForgotten() {
        val start = System.currentTimeMillis()
        try {
            AlsoLockedByAndroid.clock = { start }
            AlsoLockedByAndroid.note(context, x)
            AlsoLockedByAndroid.clock = { start + AlsoLockedByAndroid.FORGET_AFTER_MS + 1 }
            AlsoLockedByAndroid.note(context, other)
            assertEquals(setOf(other), AlsoLockedByAndroid.apps.value)
            // Forgotten on the phone too, not only left off the screen.
            assertEquals(setOf(other), context.getSharedPreferences("biokey_android_app_lock", Context.MODE_PRIVATE).all.keys)
        } finally {
            AlsoLockedByAndroid.clock = System::currentTimeMillis
        }
    }
    @Test
    fun namesWrappedInDirectionMarksOrSpacedDifferentlyAreTheSameNames() {
        val words = SystemAppLockPrompt("This app is protected with app lock", "%1\$s and %2\$s are protected with app lock", title = "Verify it\u2019s you")
        // Android's own words with a direction mark or a stray space are still its words.
        assertTrue(words.namesOneApp(listOf("\u200EThis app is protected with app lock ")))
        assertEquals(listOf("Notes"), words.namesIn(listOf("Verify it\u2019s you", "This app is protected with app lock", "Notes\u200E ")))
        assertEquals(listOf("Notes", "Diary"), words.namesIn(listOf("\u2068Notes\u2069 and Diary are protected with app lock")))
        assertTrue(words.isPromptWindow(" Verify it\u2019s you\u200F"))
    }

    @Test
    fun coverRecognisesBothQpr3Beta5AndEarlierActivityNames() {
        assertTrue(SystemAppLock.isCover(SystemAppLock.PACKAGE, SystemAppLock.COVER_CLASS))
        assertTrue(SystemAppLock.isCover(SystemAppLock.PACKAGE, SystemAppLock.LEGACY_COVER_CLASS))
        assertFalse(SystemAppLock.isCover(SystemAppLock.PACKAGE, "com.android.internal.app.ResolverActivity"))
        assertFalse(SystemAppLock.isCover("com.example.fake", SystemAppLock.COVER_CLASS))

        // Earlier QPR3 beta cover class still lowers BioKey's tap cover and avoids double prompting.
        tapIcon("Notes")
        assertTrue(shield().isShowing)
        onScreen(window(coverWindowId, SystemAppLock.PACKAGE), window(1, launcher, active = false))
        send(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, SystemAppLock.PACKAGE, SystemAppLock.LEGACY_COVER_CLASS, windowId = coverWindowId, wait = 100)
        assertFalse(shield().isShowing)
        androidAsksForNotes()
        androidLetsThrough(x)
        assertTrue(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.IMMEDIATE))
        assertEquals(emptyList<String>(), covered(x))
    }

    @Test
    fun threeAndFourOrMoreAppPromptsNameOnlyExplicitlyListedApps() {
        val photos = "com.example.photos"
        val bank = "com.example.bank"
        install(photos, "Photos")
        install(bank, "Bank")
        vault.setAppLock(other, true)
        vault.setAppLock(bank, true)

        val fourOrMore = "{count, plural, =1 {{app1}, {app2}, {app3}, and # other app are protected with app lock} " +
            "other {{app1}, {app2}, {app3}, and # other apps are protected with app lock} }"
        val words = SystemAppLockPrompt(
            oneApp = oneApp,
            twoApps = "%1\$s and %2\$s are protected with app lock",
            threeApps = "%1\$s, %2\$s, and %3\$s are protected with app lock",
            title = title,
            fourOrMoreApps = fourOrMore
        )
        assertEquals(
            listOf("Notes", "Diary", "Photos"),
            words.namesIn(listOf(title, "Notes, Diary, and Photos are protected with app lock"))
        )
        assertEquals(
            listOf("Notes", "Diary", "Photos"),
            words.namesIn(listOf(title, "Notes, Diary, Photos, and 1 other app are protected with app lock"))
        )
        assertEquals(
            listOf("Notes", "Diary", "Photos"),
            words.namesIn(listOf(title, "Notes, Diary, Photos, and 3 other apps are protected with app lock"))
        )

        // Localized ICU plural format without spaces around '#' (e.g. Slovak) or reordered text (Tagalog).
        val tagalog = SystemAppLockPrompt(
            oneApp = "Pinoprotektahan ng app lock ang app na ito",
            fourOrMoreApps = "{count,plural, =1{Pinoprotektahan ng app lock ang {app1}, {app2}, {app3}, at # pang app}" +
                "other{Pinoprotektahan ng app lock ang {app1}, {app2}, {app3}, at # pang app}}"
        )
        assertEquals(
            listOf("Notes", "Diary", "Photos"),
            tagalog.namesIn(listOf("Pinoprotektahan ng app lock ang Notes, Diary, Photos, at 2 pang app"))
        )

        // End-to-end: named locked apps (Notes, Diary) open once; the unnamed 4th locked app (Bank) still asks BioKey.
        engine.get().androidLock.promptWords = words
        androidCoverComesUp()
        androidPromptSays(title, "Notes, Diary, Photos, and 1 other app are protected with app lock")
        androidLetsThrough(x)
        androidLetsThrough(other)
        assertTrue(LockStateTracker.isAppUnlocked(x, LockTimeoutMode.GRACE_5_MINUTES))
        assertTrue(LockStateTracker.isAppUnlocked(other, LockTimeoutMode.GRACE_5_MINUTES))
        androidLetsThrough(bank)
        assertFalse(LockStateTracker.isAppUnlocked(bank, LockTimeoutMode.IMMEDIATE))
        assertEquals(listOf("Covered $bank (opened)"), covered(bank))
    }
}
