package com.android.BioKey

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows.shadowOf
import com.android.BioKey.core.data.LockTimeoutMode
import com.android.BioKey.core.security.LockStateTracker
import com.android.BioKey.core.security.LockStateTracker.ARRIVAL_GRACE_MS
import com.android.BioKey.feature.lock.ForegroundRules
import com.android.BioKey.feature.lock.SessionRules
import com.android.BioKey.feature.lock.SessionRules.Companion.EXIT_SETTLE_MS
import com.android.BioKey.feature.lock.SessionRules.Companion.LEAVE_CONFIRM_MS
import com.android.BioKey.feature.lock.SessionRules.Companion.UNIDENTIFIED_APP
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/**
 * The accessibility engine's session rules, situation by situation: no second authentication
 * while the user is still in an unlocked app; a lock once they have really left (re-lock
 * "immediately" here, the strictest setting).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionRulesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val chat = "com.example.chat"
    private val bank = "com.example.bank"
    private val launcher = "com.example.launcher"
    private val dialer = "com.google.android.dialer"
    private val game = "com.example.game"

    private val locked = setOf(chat, bank)
    private val hopTargets = setOf(dialer, "com.google.android.permissioncontroller", UNIDENTIFIED_APP)
    /** App names on this "phone" (one shared with a screen of the bank's), and the titles of the bank's own screens. */
    private val names = mapOf("game" to game, "bank" to bank, "phone" to dialer, "transfers" to "com.example.transfers")
    private val bankScreens = setOf("bank", "transfers")

    private val rules = SessionRules(object : SessionRules.Env {
        override fun isLocked(pkg: String) = pkg in locked
        override fun timeoutOf(pkg: String) = LockTimeoutMode.IMMEDIATE
        override fun isLauncher(pkg: String) = pkg == launcher
        override fun isHopTarget(pkg: String) = pkg in hopTargets
        override fun mayCover(pkg: String) =
            pkg in locked && !LockStateTracker.isAppUnlocked(pkg, LockTimeoutMode.IMMEDIATE) &&
                !LockStateTracker.isRecentlyAbandoned(pkg)
        override fun appTitled(title: String) = names[title.lowercase()]
        override fun isTitleOf(pkg: String, title: String) = pkg == bank && title.lowercase() in bankScreens
    })

    @Before
    fun reset() {
        LockStateTracker.resetForTests()
        rules.reset()
    }

    private fun advance(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))

    private fun screen(
        vararg visible: String,
        front: String = visible.first(),
        last: String? = null,
        pip: Set<String> = emptySet(),
        title: String? = null
    ) = rules.reconcile(
        SessionRules.Screen(visible.toCollection(LinkedHashSet()), pip, front, last, SystemClock.elapsedRealtime(), frontTitle = title)
    )

    private fun unlockAndUse(pkg: String) {
        LockStateTracker.onAppUnlocked(pkg)
        rules.noteOnScreen(pkg)
        screen(pkg)
    }

    private fun unlocked(pkg: String) = LockStateTracker.isAppUnlocked(pkg, LockTimeoutMode.IMMEDIATE)

    @Test
    fun aWindowMissingForAMomentIsNotLeaving() {
        // Rotation, or the app restarting its own screen.
        unlockAndUse(chat)
        screen(game)
        advance(LEAVE_CONFIRM_MS - 100)
        screen(chat)
        advance(1_000)
        screen(chat)
        assertTrue(unlocked(chat))
    }

    /** Unlocked through its lock screen: noted as the engine notes it, then its window event. */
    private fun unlockThroughLockScreen(pkg: String) {
        LockStateTracker.onAppUnlocked(pkg)
        rules.noteUnlocked(pkg, SystemClock.elapsedRealtime())
        rules.noteOnScreen(pkg)
    }

    @Test
    fun aSplitScreenFormingAgainAfterAnUnlockIsNotLeaving() {
        // The lock screen hid the split; it takes about a second to show both apps again.
        unlockThroughLockScreen(bank)
        screen(game)
        advance(900)
        screen(game)
        assertTrue(unlocked(bank))
        screen(bank, game)
        advance(1_000)
        screen(bank, game)
        assertTrue(unlocked(bank))
    }

    @Test
    fun goingHomeRightAfterAnUnlockIsStillLeaving() {
        unlockThroughLockScreen(bank)
        screen(launcher)
        advance(LEAVE_CONFIRM_MS + 50)
        screen(launcher)
        assertFalse(unlocked(bank))
    }

    @Test
    fun anAppThatNeverArrivesAfterAnUnlockIsLeftOnceTheWaitIsOver() {
        unlockThroughLockScreen(bank)
        screen(game)
        advance(SessionRules.UNLOCK_ARRIVAL_MS + 50)
        screen(game)
        advance(LEAVE_CONFIRM_MS + 50)
        screen(game)
        assertFalse(unlocked(bank))
    }

    @Test
    fun goingHomeIsLeaving() {
        unlockAndUse(chat)
        val first = screen(launcher)
        assertNotNull(first.recheckInMs)
        advance(LEAVE_CONFIRM_MS + 50)
        screen(launcher)
        assertFalse(unlocked(chat))
    }

    @Test
    fun anUnreadableScreenWithNoOtherAppIsStillTheApp() {
        // Apps that hide their windows from accessibility services.
        unlockAndUse(bank)
        screen(UNIDENTIFIED_APP, last = bank)
        advance(5_000)
        screen(UNIDENTIFIED_APP, last = bank)
        assertTrue(unlocked(bank))
    }

    @Test
    fun anUnreadableScreenTitledAfterAnotherAppIsLeaving() {
        // A notification from the shade, or a quick switch, to another app that hides its windows.
        unlockAndUse(bank)
        screen(UNIDENTIFIED_APP, last = bank, title = "Game")
        advance(LEAVE_CONFIRM_MS + 50)
        screen(UNIDENTIFIED_APP, last = bank, title = "Game")
        assertFalse(unlocked(bank))
    }

    @Test
    fun anUnreadableScreenOfTheAppItselfIsStillTheApp() {
        // Titled after the app or one of its own screens, or not titled at all.
        for (title in listOf("Transfers", "Bank", null, " ")) {
            LockStateTracker.lockAll()
            rules.reset()
            unlockAndUse(bank)
            screen(UNIDENTIFIED_APP, last = bank, title = title)
            advance(5_000)
            screen(UNIDENTIFIED_APP, last = bank, title = title)
            assertTrue("title $title", unlocked(bank))
        }
    }

    @Test
    fun anUnreadableHelperIsAHop() {
        // Titled after a helper (here the phone app): the session waits for the user to come back.
        unlockAndUse(bank)
        screen(UNIDENTIFIED_APP, last = bank, title = "Phone")
        advance(LEAVE_CONFIRM_MS + 50)
        screen(UNIDENTIFIED_APP, last = bank, title = "Phone")
        assertTrue(unlocked(bank))
        screen(bank)
        assertTrue(unlocked(bank))
    }

    @Test
    fun aCallInTheMiddleKeepsTheSession() {
        unlockAndUse(chat)
        screen(dialer)
        advance(LEAVE_CONFIRM_MS + 50)
        screen(dialer)
        advance(60_000)
        screen(chat)
        assertTrue(unlocked(chat))
    }

    @Test
    fun goingElsewhereFromAHopEndsTheSession() {
        unlockAndUse(chat)
        screen(dialer)
        advance(LEAVE_CONFIRM_MS + 50)
        screen(dialer)
        screen(launcher)
        assertFalse(unlocked(chat))
    }

    @Test
    fun aLockedAppOnScreenWithoutASessionIsCovered() {
        assertEquals(bank, screen(bank).cover)
    }

    @Test
    fun picturInPictureIsCoveredAtOnce() {
        val outcome = screen(launcher, bank, front = launcher, pip = setOf(bank))
        assertEquals(bank, outcome.cover)
        assertTrue(outcome.coverInPip)
    }

    @Test
    fun aJustLeftAppFlickeringBackNextToTheLauncherMustSettleFirst() {
        unlockAndUse(chat)
        screen(launcher)
        advance(LEAVE_CONFIRM_MS + 50)
        screen(launcher) // left: "immediately" ends the session
        assertFalse(unlocked(chat))

        // Dismissing it in Recents: its window turns up next to the launcher for a moment.
        val flicker = screen(launcher, chat)
        assertNull(flicker.cover)
        assertNotNull(flicker.recheckInMs)
        screen(launcher) // gone again: nothing to cover

        // Really back (it stays): covered.
        screen(launcher, chat)
        advance(EXIT_SETTLE_MS + 50)
        assertEquals(chat, screen(launcher, chat).cover)
    }

    @Test
    fun aLockScreenLeftAMomentAgoIsCoveredOnceItsCooldownEnds() {
        // Cancel, then the app straight back in front (a fast tap, a quick switch): left alone
        // while the lock screen leaves, covered when the engine looks again after the cooldown.
        LockStateTracker.markLockAbandoned(bank)
        assertNull(screen(bank).cover)
        advance(LockStateTracker.ABANDONED_LOCK_COOLDOWN_MS + 20)
        assertEquals(bank, screen(bank).cover)
    }

    @Test
    fun unlockingOntoAHelperTheAppHadOpenCountsAsArriving() {
        // The bank opened a sign-in or a call over itself as it started: its lock screen closes onto that.
        LockStateTracker.onAppUnlocked(bank)
        assertTrue(rules.noteUnlockedOnto(bank, dialer))
        screen(dialer)
        advance(ARRIVAL_GRACE_MS + 1_000)
        // Back in the bank (the engine asks about its session first): no second unlock.
        assertTrue(unlocked(bank))
        assertNull(screen(bank).cover)
        assertTrue(unlocked(bank))
    }

    @Test
    fun onlyTheFirstAppInFrontAfterAnUnlockCanBeWhereItsLockScreenClosed() {
        // Unlocked, but the lock screen closed onto Home (the app crashed, or Home was pressed)...
        LockStateTracker.onAppUnlocked(bank)
        rules.noteUnlocked(bank, SystemClock.elapsedRealtime())
        rules.noteInFront(launcher, SystemClock.elapsedRealtime())
        screen(launcher)
        // ...then a helper, within the landing window: not where the lock screen closed.
        advance(1_000)
        rules.noteInFront(dialer, SystemClock.elapsedRealtime())
        screen(dialer)
        advance(ARRIVAL_GRACE_MS)
        assertFalse(unlocked(bank))
    }

    @Test
    fun unlockingStraightOntoAHelperLands() {
        LockStateTracker.onAppUnlocked(bank)
        rules.noteUnlocked(bank, SystemClock.elapsedRealtime())
        rules.noteInFront(dialer, SystemClock.elapsedRealtime())
        screen(dialer)
        advance(ARRIVAL_GRACE_MS + 1_000)
        assertTrue(unlocked(bank))
    }

    @Test
    fun unlockingOntoAHelperThatReportedBeforeTheUnlockLands() {
        // Its window reported while the lock screen was up, and again as the lock screen closed onto it.
        rules.noteInFront(dialer, SystemClock.elapsedRealtime())
        LockStateTracker.onAppUnlocked(bank)
        rules.noteUnlocked(bank, SystemClock.elapsedRealtime())
        rules.noteInFront(dialer, SystemClock.elapsedRealtime())
        screen(dialer)
        advance(ARRIVAL_GRACE_MS + 1_000)
        assertTrue(unlocked(bank))
    }

    @Test
    fun aHelperAfterTheLandingWindowIsNoLanding() {
        LockStateTracker.onAppUnlocked(bank)
        rules.noteUnlocked(bank, SystemClock.elapsedRealtime())
        advance(SessionRules.UNLOCK_LANDING_MS)
        rules.noteInFront(dialer, SystemClock.elapsedRealtime())
        screen(dialer)
        advance(ARRIVAL_GRACE_MS)
        assertFalse(unlocked(bank))
    }

    @Test
    fun unlockingOntoAnythingElseStillNeedsTheAppToArrive() {
        LockStateTracker.onAppUnlocked(bank)
        assertFalse(rules.noteUnlockedOnto(bank, game))
        assertFalse(rules.noteUnlockedOnto(bank, launcher))
        assertFalse(rules.noteUnlockedOnto(bank, bank))
        screen(game)
        advance(ARRIVAL_GRACE_MS + 1_000)
        assertFalse(unlocked(bank))
        assertEquals(bank, screen(bank).cover)
    }

    @Test
    fun aPlaySheetInTheMiddleKeepsTheSession() {
        // With the real helper list: a purchase, review or update sheet hides the app it opened over.
        val play = "com.android.vending"
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = play
            applicationInfo = ApplicationInfo().apply {
                packageName = play
                flags = ApplicationInfo.FLAG_SYSTEM
            }
        })
        ForegroundRules.resetSystemLists()
        val real = SessionRules(object : SessionRules.Env {
            override fun isLocked(pkg: String) = pkg in locked
            override fun timeoutOf(pkg: String) = LockTimeoutMode.IMMEDIATE
            override fun isLauncher(pkg: String) = pkg == launcher
            override fun isHopTarget(pkg: String) = ForegroundRules.isHopTarget(context, pkg, null)
            override fun mayCover(pkg: String) = pkg in locked && !LockStateTracker.isAppUnlocked(pkg, LockTimeoutMode.IMMEDIATE)
        })
        fun show(vararg pkgs: String) = real.reconcile(SessionRules.Screen(pkgs.toCollection(LinkedHashSet()), now = SystemClock.elapsedRealtime()))
        LockStateTracker.onAppUnlocked(bank)
        real.noteOnScreen(bank)
        show(bank)
        show(play)
        advance(LEAVE_CONFIRM_MS + 100)
        show(play)
        assertTrue(unlocked(bank))
        assertNull(show(bank).cover)
        assertTrue(unlocked(bank))
    }

    @Test
    fun nothingIsCoveredWhileACoverIsAlreadyUp() {
        val outcome = rules.reconcile(SessionRules.Screen(linkedSetOf(bank), now = SystemClock.elapsedRealtime(), coverAllowed = false))
        assertNull(outcome.cover)
    }

    @Test
    fun anUnreadableLockedAppOpenedWithoutATapIsCoveredAndTracksItsSession() {
        // A locked app with accessibilityDataSensitive="yes" opened from a notification or deep link:
        // its window is unreadable, so only its title identifies it.
        val opened = screen(UNIDENTIFIED_APP, last = launcher, title = "Bank")
        assertEquals(bank, opened.cover)

        // Once unlocked, staying on its own unreadable screen arrives and re-locks on leaving.
        LockStateTracker.onAppUnlocked(bank)
        assertNull(screen(UNIDENTIFIED_APP, last = bank, title = "Bank").cover)
        advance(ARRIVAL_GRACE_MS + 1_000)
        assertTrue(unlocked(bank))

        screen(launcher, last = launcher)
        advance(LEAVE_CONFIRM_MS + 50)
        screen(launcher, last = launcher)
        assertFalse(unlocked(bank))
    }

    @Test
    fun anUnreadableLockedAppCollidingWithAnUnlockedAppNameOrSubActivityStillCovers() {
        val collided = SessionRules(object : SessionRules.Env {
            override fun isLocked(pkg: String) = pkg in locked
            override fun timeoutOf(pkg: String) = LockTimeoutMode.IMMEDIATE
            override fun isLauncher(pkg: String) = pkg == launcher
            override fun isHopTarget(pkg: String) = pkg in hopTargets
            override fun mayCover(pkg: String) =
                pkg in locked && !LockStateTracker.isAppUnlocked(pkg, LockTimeoutMode.IMMEDIATE) &&
                    !LockStateTracker.isRecentlyAbandoned(pkg)
            // Ambiguous label across unlocked decoy + locked bank: appTitled returns null,
            // while lockedTitled fails closed toward the locked app and its sub-activities.
            override fun appTitled(title: String): String? = null
            override fun lockedTitled(title: String): List<String> =
                if (title.lowercase() in setOf("bank", "wire transfer")) listOf(bank) else emptyList()
            override fun isTitleOf(pkg: String, title: String) =
                pkg == bank && title.lowercase() in setOf("bank", "wire transfer")
        })
        val onCollision = collided.reconcile(
            SessionRules.Screen(linkedSetOf(UNIDENTIFIED_APP), front = UNIDENTIFIED_APP, lastForeground = launcher, now = SystemClock.elapsedRealtime(), frontTitle = "Bank")
        )
        assertEquals(bank, onCollision.cover)

        val onSubActivity = collided.reconcile(
            SessionRules.Screen(linkedSetOf(UNIDENTIFIED_APP), front = UNIDENTIFIED_APP, lastForeground = launcher, now = SystemClock.elapsedRealtime(), frontTitle = "Wire Transfer")
        )
        assertEquals(bank, onSubActivity.cover)
    }
}
