package com.android.BioKey

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.res.Configuration
import android.os.LocaleList
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.android.BioKey.core.BioKeyExecutors
import com.android.BioKey.core.diagnostics.DiagnosticLog
import com.android.BioKey.core.security.LockStateTracker
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.core.security.UnlockMethods
import com.android.BioKey.feature.lock.AppInfoCache
import com.android.BioKey.feature.lock.UsageReader
import java.time.Duration
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowUsageStatsManager

/** Regression tests for BioKey's performance primitives: dedup, timers, cache trimming, executors, and zero-IPC helpers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerformanceOptimizationsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun reset() {
        val vault = SecurityVault.getInstance(context)
        vault.awaitPendingWrites()
        context.getSharedPreferences("biokey_vault", Context.MODE_PRIVATE).edit().clear().commit()
        SecurityVault.resetForTests()
        LockStateTracker.resetForTests()
    }

    @Test
    fun ownIdleRemainingMsTracksExactDeadlineWithoutPolling() {
        val idleMs = LockStateTracker.OWN_APP_IDLE_MS
        assertEquals(0L, LockStateTracker.ownIdleRemainingMs())
        LockStateTracker.onOwnAppUnlocked()
        val initial = LockStateTracker.ownIdleRemainingMs()
        assertTrue("Expected remaining idle time near ${idleMs}ms, was $initial", initial in (idleMs - 5_000L)..idleMs)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(45))
        val mid = LockStateTracker.ownIdleRemainingMs()
        val expectedMid = idleMs - 45_000L
        assertTrue("Expected ~${expectedMid}ms remaining after 45s, was $mid", mid in (expectedMid - 5_000L)..(expectedMid + 1_000L))

        LockStateTracker.onOwnAppInteraction()
        val refreshed = LockStateTracker.ownIdleRemainingMs()
        assertTrue("Expected interaction to reset deadline near ${idleMs}ms, was $refreshed", refreshed in (idleMs - 5_000L)..idleMs)

        ShadowSystemClock.advanceBy(Duration.ofMillis(idleMs + 1_000L))
        assertEquals(0L, LockStateTracker.ownIdleRemainingMs())
    }

    @Test
    fun diagnosticLogCountMatchesEntriesWithoutCopying() {
        DiagnosticLog.clear()
        assertEquals(0, DiagnosticLog.count())
        DiagnosticLog.log("alpha")
        DiagnosticLog.log("beta")
        assertEquals(2, DiagnosticLog.count())
        assertEquals(DiagnosticLog.entries().size, DiagnosticLog.count())
        DiagnosticLog.clear()
        assertEquals(0, DiagnosticLog.count())
    }

    @Test
    fun appInfoCacheTrimBitmapsEvictsIconsWhileKeepingLabelsHot() {
        val pkg = "com.example.perf.bank"
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    nonLocalizedLabel = "Perf Bank"
                }
            }
        )
        AppInfoCache.invalidate(pkg)
        try {
            val loaded = CountDownLatch(1)
            AppInfoCache.load(context, pkg) { loaded.countDown() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (loaded.count > 0 && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(0L, loaded.count)
            assertNotNull(AppInfoCache.get(pkg))
            assertEquals("Perf Bank", AppInfoCache.cachedLabel(pkg))

            AppInfoCache.trimBitmaps()
            assertNull("Cover bitmap should be evicted under memory trim", AppInfoCache.get(pkg))
            assertEquals("Label metadata must survive bitmap trim", "Perf Bank", AppInfoCache.cachedLabel(pkg))
        } finally {
            AppInfoCache.invalidate(pkg)
        }
    }

    @Test
    fun appInfoCacheDistinguishesThemeOnlyFromFullConfigChange() {
        val base = Configuration().apply {
            setLocales(LocaleList(Locale.US))
            densityDpi = 420
            uiMode = Configuration.UI_MODE_NIGHT_NO
        }
        AppInfoCache.onConfigurationChange(base)
        assertEquals(AppInfoCache.ConfigChange.NONE, AppInfoCache.onConfigurationChange(Configuration(base)))

        val night = Configuration(base).apply { uiMode = Configuration.UI_MODE_NIGHT_YES }
        assertEquals(AppInfoCache.ConfigChange.THEME_ONLY, AppInfoCache.onConfigurationChange(night))

        val denser = Configuration(night).apply { densityDpi = 480 }
        assertEquals(AppInfoCache.ConfigChange.FULL, AppInfoCache.onConfigurationChange(denser))
    }

    @Test
    fun usageReaderDeduplicatesOverlapWhileDeliveringLateArrivals() {
        val vault = SecurityVault.getInstance(context)
        val usage = context.getSystemService(UsageStatsManager::class.java)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        vault.setSetupCompletedSync(true)
        vault.setGlobalLockEnabled(true)
        vault.setAppLock("com.example.bank", true)

        val reader = UsageReader(context, usage, vault, epoch = { 1 }, deviceLockedNow = { false })
        val now = System.currentTimeMillis()
        shadowOf(usage).addEvent(
            ShadowUsageStatsManager.EventBuilder.buildEvent()
                .setPackage("com.example.bank")
                .setClass("com.example.bank.Main")
                .setTimeStamp(now - 500L)
                .setEventType(UsageEvents.Event.ACTIVITY_RESUMED)
                .build()
        )
        reader.lookBackNext()
        val first = reader.read()
        assertEquals(1, first.events.size)

        // Same event re-read inside OVERLAP_MS must be deduplicated on the worker thread.
        val second = reader.read()
        assertTrue("Re-read overlap event should be deduplicated", second.events.isEmpty())

        // A genuinely late-arriving event with an older timestamp inside OVERLAP_MS must still be delivered.
        shadowOf(usage).addEvent(
            ShadowUsageStatsManager.EventBuilder.buildEvent()
                .setPackage("com.example.chat")
                .setClass("com.example.chat.Main")
                .setTimeStamp(now - 400L)
                .setEventType(UsageEvents.Event.ACTIVITY_RESUMED)
                .build()
        )
        val third = reader.read()
        assertEquals(listOf("com.example.chat"), third.events.map { it.pkg })
    }

    @Test
    fun unlockMethodsPureAsksForMatchesAllStates() {
        assertEquals(R.string.unlock_asks_any, UnlockMethods.asksForRes(biometricOnly = false, passphraseSet = false, strongBiometric = true))
        assertEquals(R.string.unlock_asks_any, UnlockMethods.asksForRes(biometricOnly = false, passphraseSet = true, strongBiometric = true))
        assertEquals(R.string.unlock_asks_biometric, UnlockMethods.asksForRes(biometricOnly = true, passphraseSet = false, strongBiometric = true))
        assertEquals(R.string.unlock_asks_any, UnlockMethods.asksForRes(biometricOnly = true, passphraseSet = false, strongBiometric = false))
        assertEquals(R.string.unlock_asks_biometric_or_passphrase, UnlockMethods.asksForRes(biometricOnly = true, passphraseSet = true, strongBiometric = true))
        assertEquals(R.string.unlock_asks_passphrase, UnlockMethods.asksForRes(biometricOnly = true, passphraseSet = true, strongBiometric = false))
    }

    @Test
    fun bioKeyExecutorsUseTimeoutDaemonFifoLanes() {
        val pool = BioKeyExecutors.singleLane("biokey-test-lane") as ThreadPoolExecutor
        try {
            assertTrue(pool.allowsCoreThreadTimeOut())
            val order = mutableListOf<Int>()
            val latch = CountDownLatch(3)
            for (i in 1..3) {
                pool.execute {
                    order += i
                    latch.countDown()
                }
            }
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(listOf(1, 2, 3), order)
        } finally {
            pool.shutdownNow()
        }
    }
}
