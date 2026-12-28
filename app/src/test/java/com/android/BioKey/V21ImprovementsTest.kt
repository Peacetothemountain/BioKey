package com.android.BioKey

import android.content.Context
import android.widget.TextView
import androidx.core.view.children
import com.android.BioKey.core.data.LockTimeoutMode
import com.android.BioKey.core.data.ProfileAccent
import com.android.BioKey.core.data.ProfileAuthPolicy
import com.android.BioKey.core.data.ProfileSchedule
import com.android.BioKey.core.data.SecurityProfile
import com.android.BioKey.core.diagnostics.DiagnosticLog
import com.android.BioKey.core.security.HandoffMode
import com.android.BioKey.core.security.LockStateTracker
import com.android.BioKey.core.security.PauseController
import com.android.BioKey.core.security.ProtectionEngine
import com.android.BioKey.core.security.ProtectionGaps
import com.android.BioKey.core.security.SecurityEngine
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.core.security.TrustedClock
import com.android.BioKey.core.security.UnlockMethods
import com.android.BioKey.core.security.VaultIntegrity
import com.android.BioKey.feature.lock.LockCoverView
import com.android.BioKey.feature.lock.LockDecisionCoordinator
import com.android.BioKey.feature.main.DynamicShortcuts
import com.android.BioKey.feature.main.SecurityCheckupState
import com.android.BioKey.feature.widget.BioKeyWidgetProvider
import java.util.Calendar
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Unit tests covering BioKey v2.1 improvements: hardware HMAC vault integrity, per-profile auth
 * policies, offline profile schedules, hand-off lockdown mode, shared engine decision coordinator,
 * adaptive polling cadence, backup diff/merge preview, structured diagnostic log categories and
 * anonymized summary, discreet lock cover, home widget state, dynamic shortcuts, and Security Checkup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V21ImprovementsTest {

    private lateinit var context: Context
    private val zone = TimeZone.getDefault()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        SecurityVault.resetForTests()
        LockStateTracker.resetForTests()
        HandoffMode.resetForTests()
        ProtectionGaps.resetForTests()
        VaultIntegrity.restoreHooksForTests()
        context.getSharedPreferences("biokey_vault", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("biokey_protection_gaps", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(zone)
        TrustedClock.restoreHooksForTests()
        TrustedClock.resetForTests()
        SecurityVault.resetForTests()
        LockStateTracker.resetForTests()
        HandoffMode.resetForTests()
        ProtectionGaps.resetForTests()
        VaultIntegrity.restoreHooksForTests()
    }

    // ---- Vault Integrity HMAC ----

    @Test
    fun vaultIntegritySignVerifyAndFailClosedOnTampering() {
        var keyCreated = false
        val testHmac: (ByteArray, Boolean) -> ByteArray? = { payload, createIfMissing ->
            if (createIfMissing) keyCreated = true
            if (!keyCreated) null else {
                val md = java.security.MessageDigest.getInstance("SHA-256")
                md.update("test-secret:".toByteArray(Charsets.UTF_8))
                md.digest(payload)
            }
        }
        VaultIntegrity.hmac = testHmac
        val vault = SecurityVault.getInstance(context)
        val bankProfile = vault.createProfile("Bank", "finance")
        vault.addAppsToProfile(bankProfile.id, listOf("com.bank.app"))
        vault.setTimeoutMode(LockTimeoutMode.GRACE_15_MINUTES)
        vault.awaitPendingWrites()

        // Clean reload passes verification and keeps the 15-minute delay.
        SecurityVault.resetForTests()
        VaultIntegrity.hmac = testHmac
        val cleanReload = SecurityVault.getInstance(context)
        assertEquals(LockTimeoutMode.GRACE_15_MINUTES, cleanReload.timeoutModeFlow.value)

        // Tamper with SharedPreferences directly: try downgrading lock_model_version to 3,
        // disabling protection, and disabling the profile inside security_profiles_json.
        val prefs = context.getSharedPreferences("biokey_vault", Context.MODE_PRIVATE)
        val raw = prefs.getString("security_profiles_json", "[]")!!
        val tamperedProfiles = raw.replace("\"enabled\":true", "\"enabled\":false")
        prefs.edit()
            .putInt("lock_model_version", 3)
            .putBoolean("global_lock_enabled", false)
            .putString("timeout_mode", LockTimeoutMode.ON_SCREEN_OFF.name)
            .putString("security_profiles_json", tamperedProfiles)
            .commit()

        SecurityVault.resetForTests()
        VaultIntegrity.hmac = testHmac
        val tamperedReload = SecurityVault.getInstance(context)
        tamperedReload.awaitPendingWrites()
        assertEquals(LockTimeoutMode.IMMEDIATE, tamperedReload.timeoutModeFlow.value)
        assertTrue(tamperedReload.globalLockEnabledFlow.value)
        assertFalse(tamperedReload.isKeyguardCameraAllowed())
        assertTrue("Tampered disabled profile must fail closed to enabled", tamperedReload.isAppLocked("com.bank.app"))
    }

    @Suppress("UNUSED_PARAMETER")
    private fun signing(payload: ByteArray, createIfMissing: Boolean): ByteArray =
        java.security.MessageDigest.getInstance("SHA-256").digest("secret:".toByteArray() + payload)

    @Test
    fun signingIsTriedAgainWhenTheKeystoreFailsForAMoment() {
        var tries = 0
        VaultIntegrity.hmac = { payload, create -> if (++tries < 3) error("busy") else signing(payload, create) }
        val payload = "settings".toByteArray()
        val mac = VaultIntegrity.sign(payload)
        assertEquals(3, tries)
        assertEquals(VaultIntegrity.Verification.VALID, VaultIntegrity.verify(payload, mac))
    }

    @Test
    fun schedulesOutliveAFailedIntegrityCheckButUnlockNothingUntilReviewed() {
        VaultIntegrity.hmac = ::signing
        val vault = scheduledVaultAtTen(network = true)
        val outside = ProfileSchedule(true, 20 * 60, 21 * 60)
        val id = vault.profilesFlow.value.first { it.name == "Office" }.id
        vault.setProfileSchedule(id, outside)
        assertFalse(vault.isAppLocked("com.slack.app"))
        vault.awaitPendingWrites()
        // Saved unsigned, as when the Keystore failed.
        context.getSharedPreferences("biokey_vault", Context.MODE_PRIVATE).edit().remove("vault_integrity_mac").commit()

        fun reload(): SecurityVault {
            SecurityVault.resetForTests()
            VaultIntegrity.hmac = ::signing
            return SecurityVault.getInstance(context).also { it.awaitPendingWrites() }
        }
        // Held at once, and still after BioKey starts again with what it saved then.
        repeat(2) {
            val held = reload()
            assertEquals(outside, held.profilesFlow.value.first { it.id == id }.schedule)
            assertTrue(held.isAppLocked("com.slack.app"))
            assertTrue("com.slack.app" in held.getLockedPackages())
        }
        SecurityVault.getInstance(context).acceptSchedules()
        assertFalse(SecurityVault.getInstance(context).isAppLocked("com.slack.app"))
        assertFalse(reload().isAppLocked("com.slack.app"))
    }

    // ---- Per-Profile Authentication Policy ----

    @Test
    fun perProfileAuthPolicyPersistsAndDrivesUnlockMethods() {
        val vault = SecurityVault.getInstance(context)
        val finance = vault.createProfile("Crypto", "finance", accent = ProfileAccent.TERTIARY)
        vault.addAppsToProfile(finance.id, listOf("com.crypto.wallet"))
        vault.setProfileAuthPolicy(finance.id, ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE)
        vault.awaitPendingWrites()

        assertEquals(ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE, vault.getAuthPolicy("com.crypto.wallet"))
        assertTrue(SecurityEngine.biometricOnlyRequestedFor(context, "com.crypto.wallet"))

        // Round-trip via disk reload & backup export/restore.
        val exported = vault.exportState()
        SecurityVault.resetForTests()
        val reloaded = SecurityVault.getInstance(context)
        assertEquals(ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE, reloaded.getAuthPolicy("com.crypto.wallet"))
        assertEquals(ProfileAccent.TERTIARY, reloaded.profilesFlow.value.first { it.id == finance.id }.accent)

        // Verify UnlockMethods copy respects per-profile overrides.
        assertEquals(
            R.string.unlock_asks_biometric_and_passphrase,
            UnlockMethods.asksForRes(
                biometricOnly = false,
                passphraseSet = true,
                strongBiometric = true,
                authPolicy = ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE
            )
        )
        assertEquals(
            R.string.unlock_asks_any,
            UnlockMethods.asksForRes(
                biometricOnly = true,
                passphraseSet = true,
                strongBiometric = true,
                authPolicy = ProfileAuthPolicy.BIOMETRIC_OR_CREDENTIAL
            )
        )

        // Export retains authPolicy and accent.
        reloaded.restoreState(exported)
        assertEquals(ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE, reloaded.getAuthPolicy("com.crypto.wallet"))
    }

    // ---- Offline Profile Schedules ----

    @Test
    fun profileScheduleDaytimeOvernightAndNextBoundary() {
        val workHours = ProfileSchedule(
            enabled = true,
            startMinute = 9 * 60,
            endMinute = 17 * 60,
            daysMask = ProfileSchedule.WEEKDAYS
        )
        assertTrue(workHours.isActiveAt(isoDayOfWeek = 1, minuteOfDay = 9 * 60))
        assertTrue(workHours.isActiveAt(isoDayOfWeek = 5, minuteOfDay = 16 * 60 + 59))
        assertFalse(workHours.isActiveAt(isoDayOfWeek = 5, minuteOfDay = 17 * 60))
        assertFalse(workHours.isActiveAt(isoDayOfWeek = 6, minuteOfDay = 12 * 60))

        // Overnight schedule: 22:00 - 06:00 on Friday night covers Saturday 02:00.
        val night = ProfileSchedule(
            enabled = true,
            startMinute = 22 * 60,
            endMinute = 6 * 60,
            daysMask = ProfileSchedule.FRIDAY
        )
        assertTrue(night.isActiveAt(isoDayOfWeek = 5, minuteOfDay = 23 * 60))
        assertTrue(night.isActiveAt(isoDayOfWeek = 6, minuteOfDay = 2 * 60))
        assertFalse(night.isActiveAt(isoDayOfWeek = 6, minuteOfDay = 6 * 60))
        assertFalse(night.isActiveAt(isoDayOfWeek = 5, minuteOfDay = 12 * 60))

        // Verify nextBoundaryMillis finds exact 17:00 end on a Monday 10:00 UTC.
        val utc = TimeZone.getTimeZone("UTC")
        val monTen = Calendar.getInstance(utc).apply {
            set(2026, Calendar.JANUARY, 5, 10, 0, 0) // 2026-01-05 is Monday
            set(Calendar.MILLISECOND, 0)
        }
        val boundary = workHours.nextBoundaryMillis(monTen.timeInMillis, utc)
        assertNotNull(boundary)
        val expected = Calendar.getInstance(utc).apply {
            set(2026, Calendar.JANUARY, 5, 17, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertEquals(expected, boundary)
    }

    @Test
    fun vaultRespectsActiveScheduleInIsAppLockedAndRefresh() {
        val tz = TimeZone.getDefault()
        val mon10 = Calendar.getInstance(tz).apply {
            set(2026, Calendar.JANUARY, 5, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val mon20 = Calendar.getInstance(tz).apply {
            set(2026, Calendar.JANUARY, 5, 20, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        var sinceBoot = 1_000L
        TrustedClock.elapsed = { sinceBoot }
        TrustedClock.networkTime = { mon10 }
        TrustedClock.resetForTests()
        val vault = SecurityVault.getInstance(context)
        val work = vault.createProfile("Office", "work")
        vault.addAppsToProfile(work.id, listOf("com.slack.app"))
        vault.setProfileSchedule(work.id, ProfileSchedule(true, 9 * 60, 17 * 60, ProfileSchedule.WEEKDAYS))

        assertTrue(vault.isAppLocked("com.slack.app"))
        assertTrue("com.slack.app" in vault.getLockedPackages())

        // Move outside the schedule window -> getLockedPackages() auto-syncs without waiting for alarm.
        sinceBoot += mon20 - mon10
        assertFalse(vault.isAppLocked("com.slack.app"))
        assertFalse("com.slack.app" in vault.getLockedPackages())
    }

    /** A vault with com.slack.app locked 9:00 to 17:00 every day, at 10:00 UTC. */
    private fun scheduledVaultAtTen(network: Boolean): SecurityVault {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val ten = 10 * 60 * 60_000L
        TrustedClock.elapsed = { 1_000L }
        TrustedClock.wall = { ten }
        TrustedClock.networkTime = { if (network) ten else null }
        TrustedClock.resetForTests()
        val vault = SecurityVault.getInstance(context)
        vault.onOwnerPresent() // UTC is the owner's
        val work = vault.createProfile("Office", "work")
        vault.addAppsToProfile(work.id, listOf("com.slack.app"))
        vault.setProfileSchedule(work.id, ProfileSchedule(true, 9 * 60, 17 * 60))
        assertTrue(vault.isAppLocked("com.slack.app"))
        return vault
    }

    @Test
    fun settingThePhonesClockOpensNoScheduledApp() {
        for (network in listOf(true, false)) {
            SecurityVault.resetForTests()
            val vault = scheduledVaultAtTen(network)
            TrustedClock.wall = { 20 * 60 * 60_000L }
            vault.onTimeChanged()
            assertTrue("network time: $network", vault.isAppLocked("com.slack.app"))
            assertTrue("com.slack.app" in vault.getLockedPackages())
        }
    }

    @Test
    fun aTimeZoneSetByHandOpensNoScheduledAppUntilTheOwnerIsInBioKey() {
        val vault = scheduledVaultAtTen(network = true)
        android.provider.Settings.Global.putInt(context.contentResolver, android.provider.Settings.Global.AUTO_TIME_ZONE, 0)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo")) // 19:00 there
        vault.onTimeChanged()
        assertTrue(vault.isAppLocked("com.slack.app"))
        // Nor by BioKey starting again.
        vault.awaitPendingWrites()
        SecurityVault.resetForTests()
        val again = SecurityVault.getInstance(context)
        assertTrue(again.isAppLocked("com.slack.app"))
        again.onOwnerPresent()
        assertFalse(again.isAppLocked("com.slack.app"))
    }

    @Test
    fun aTimeZoneAndroidWorkedOutCountsAtOnce() {
        val vault = scheduledVaultAtTen(network = true)
        android.provider.Settings.Global.putInt(context.contentResolver, android.provider.Settings.Global.AUTO_TIME_ZONE, 1)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        vault.onTimeChanged()
        assertFalse(vault.isAppLocked("com.slack.app"))
    }

    // ---- Hand-off Mode & Shared LockDecisionCoordinator ----

    @Test
    fun handoffModeLocksOtherAppsImmediatelyEvenWhenPausedAndExemptsPinnedVaultApp() {
        val vault = SecurityVault.getInstance(context)
        vault.setAppLock("com.spotify.music", true)
        vault.pauseProtection(null) // Protection paused in vault
        HandoffMode.enter(context, allowedPackage = "com.spotify.music", allowedLabel = "Spotify")

        assertTrue(HandoffMode.isActive)
        assertTrue(LockDecisionCoordinator.isProtectionEffective(vault))
        assertFalse(HandoffMode.locksPackage("com.spotify.music", context.packageName))
        assertFalse(HandoffMode.locksPackage(context.packageName, context.packageName))
        assertTrue(HandoffMode.locksPackage("com.whatsapp", context.packageName))

        assertTrue(LockDecisionCoordinator.isEffectivelyLocked(context, vault, "com.whatsapp"))
        assertFalse("Pinned app stays open during hand-off even if vault-locked", LockDecisionCoordinator.isEffectivelyLocked(context, vault, "com.spotify.music"))
        assertFalse(LockDecisionCoordinator.isEffectivelyLocked(context, vault, "com.launcher", isLauncher = true))
        assertEquals(LockTimeoutMode.IMMEDIATE, LockDecisionCoordinator.timeoutMode(vault, context.packageName, "com.whatsapp"))
        assertTrue(LockDecisionCoordinator.hasAnythingToProtect(vault))

        HandoffMode.exit(context)
        assertFalse(HandoffMode.isActive)
        assertFalse(LockDecisionCoordinator.isEffectivelyLocked(context, vault, "com.whatsapp"))
    }

    @Test
    fun handoffModeLocksBioKeyItself() {
        LockStateTracker.onOwnAppUnlocked()
        HandoffMode.enter(context)
        assertFalse("handed over open, anyone could end it", LockStateTracker.isOwnAppUnlocked())
    }

    @Test
    fun handoffModeOutlastsBioKeysProcessButNotARestart() {
        fun boot(count: Int) = android.provider.Settings.Global.putInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, count)
        boot(4)
        HandoffMode.enter(context, allowedPackage = "com.spotify.music", allowedLabel = "Spotify")
        HandoffMode.resetForTests() // the process ended
        HandoffMode.restore(context)
        assertTrue(HandoffMode.isActive)
        assertEquals("com.spotify.music", HandoffMode.allowedPackage)

        HandoffMode.resetForTests()
        boot(5)
        HandoffMode.restore(context)
        assertFalse("the phone restarted", HandoffMode.isActive)

        HandoffMode.enter(context)
        HandoffMode.exit(context)
        HandoffMode.restore(context)
        assertFalse("ended by the owner", HandoffMode.isActive)
    }

    @Test
    fun compatibilityModeNeverSlowsDownOnTheHomeScreen() {
        val cadence = LockDecisionCoordinator.AdaptivePollCadence()
        repeat(40) {
            assertEquals(150L, cadence.nextDelay(hasActivityNews = false, engineQuiet = true, idle = false, pausedUntilWall = 0L, homeInFront = true))
        }
    }

    @Test
    fun adaptivePollCadenceAndPhoneLockBackoffBehaveDeterministically() {
        val cadence = LockDecisionCoordinator.AdaptivePollCadence()
        // First 7 steady quiet polls stay at 150ms; 8th steps to 300ms; 20th steps to 500ms.
        repeat(7) {
            assertEquals(150L, cadence.nextDelay(hasActivityNews = false, engineQuiet = true, idle = false, pausedUntilWall = 0L))
        }
        assertEquals(300L, cadence.nextDelay(hasActivityNews = false, engineQuiet = true, idle = false, pausedUntilWall = 0L))
        repeat(11) {
            assertEquals(300L, cadence.nextDelay(hasActivityNews = false, engineQuiet = true, idle = false, pausedUntilWall = 0L))
        }
        assertEquals(500L, cadence.nextDelay(hasActivityNews = false, engineQuiet = true, idle = false, pausedUntilWall = 0L))
        // Any activity news snaps immediately back to 150ms.
        assertEquals(150L, cadence.nextDelay(hasActivityNews = true, engineQuiet = true, idle = false, pausedUntilWall = 0L))
        // Idle drops to 1000ms unless Hand-off mode is active.
        assertEquals(1_000L, cadence.nextDelay(hasActivityNews = false, engineQuiet = true, idle = true, pausedUntilWall = 0L))

        val backoff = LockDecisionCoordinator.PhoneLockBackoff()
        assertEquals(2_000L, backoff.reset())
        assertEquals(2_000L, backoff.nextDelay(trustedKeyguardSeen = false))
        assertEquals(4_000L, backoff.nextDelay(trustedKeyguardSeen = true))
        assertEquals(8_000L, backoff.nextDelay(trustedKeyguardSeen = true))
        assertEquals(15_000L, backoff.nextDelay(trustedKeyguardSeen = true))
        assertEquals(15_000L, backoff.nextDelay(trustedKeyguardSeen = true))
        assertEquals(2_000L, backoff.reset())
    }

    @Test
    fun pauseControllerBoundsAndRestoredPauseMath() {
        assertEquals(
            0L,
            PauseController.restoredPauseLeft(
                pausedWall = 100L,
                storedDuration = 60_000L,
                storedElapsedEnd = 500L,
                storedBoot = 3,
                currentBoot = 3,
                nowElapsed = 600L,
                nowWall = 200L
            )
        )
        assertEquals(
            10_000L,
            PauseController.restoredPauseLeft(
                pausedWall = 50_000L,
                storedDuration = 10_000L,
                storedElapsedEnd = 0L,
                storedBoot = 1,
                currentBoot = 2,
                nowElapsed = 1_000L,
                nowWall = 10_000L
            )
        )
    }

    // ---- Backup Diff Preview, Merge Mode & Staleness ----

    @Test
    fun backupRestorePreviewMergeAndStalenessTracking() {
        val vault = SecurityVault.getInstance(context)
        vault.setAppLock("com.app.one", true)
        vault.setAppLock("com.app.two", true)
        val backup = vault.exportState()

        // Mutate current vault: remove app.two, add app.three.
        vault.setAppLock("com.app.two", false)
        vault.setAppLock("com.app.three", true)

        val replacePreview = vault.planRestore(backup, installedPackages = setOf("com.app.one", "com.app.three"), merge = false)
        assertEquals(setOf("com.app.two"), replacePreview.addedLocks)
        assertEquals(setOf("com.app.three"), replacePreview.removedLocks)
        assertEquals(1, replacePreview.uninstalledInBackup) // com.app.two not in installedPackages

        val mergePreview = vault.planRestore(backup, installedPackages = setOf("com.app.one", "com.app.two", "com.app.three"), merge = true)
        assertEquals(setOf("com.app.two"), mergePreview.addedLocks)
        assertTrue(mergePreview.removedLocks.isEmpty())

        // Execute merge restore: keeps app.three AND adds app.two!
        vault.restoreState(backup, merge = true)
        assertTrue("com.app.one" in vault.getLockedPackages())
        assertTrue("com.app.two" in vault.getLockedPackages())
        assertTrue("com.app.three" in vault.getLockedPackages())

        // Backup staleness tracking.
        vault.recordBackupSaved(1_700_000_000_000L)
        assertEquals(1_700_000_000_000L, vault.lastBackupAtFlow.value)
        assertFalse(vault.changedSinceBackupFlow.value)
        vault.setDiscreetCoverEnabled(true)
        assertTrue(vault.changedSinceBackupFlow.value)
    }

    @Test
    fun backupMergePreservesCustomProfileAndStandaloneLocks() {
        val vault = SecurityVault.getInstance(context)
        // Backup has com.bank.app in built-in Finance (disabled) and com.standalone.app in a disabled custom profile.
        vault.addAppsToProfile(SecurityProfile.PRESET_FINANCE, listOf("com.bank.app"))
        val offBackupProf = vault.createProfile("OffGroup", "folder")
        vault.addAppsToProfile(offBackupProf.id, listOf("com.standalone.app"))
        vault.setProfileEnabled(offBackupProf.id, false)
        val backup = vault.exportState()

        // Current device state: com.bank.app is in an enabled custom "Strict" profile, Finance is disabled,
        // and com.standalone.app is locked standalone outside any profile.
        SecurityVault.resetForTests()
        context.getSharedPreferences("biokey_vault", Context.MODE_PRIVATE).edit().clear().commit()
        val current = SecurityVault.getInstance(context)
        current.setProfileEnabled(SecurityProfile.PRESET_FINANCE, false)
        val strict = current.createProfile("Strict", "lock")
        current.addAppsToProfile(strict.id, listOf("com.bank.app"))
        current.setProfileAuthPolicy(strict.id, ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE)
        current.setAppLock("com.standalone.app", true)

        current.restoreState(backup, merge = true)
        assertEquals("Merge must keep com.bank.app in custom Strict profile", strict.id, current.profileOf("com.bank.app")?.id)
        assertTrue("Merge must keep com.bank.app locked", current.isAppLocked("com.bank.app"))
        assertTrue("Merge must never pull standalone-locked app into disabled incoming profile", current.isAppLocked("com.standalone.app"))
    }

    // ---- DiagnosticLog Categories & Anonymized Summary ----

    @Test
    fun diagnosticLogCategoriesAndAnonymizedSummaryNeverLeakPackageNames() {
        DiagnosticLog.clear()
        DiagnosticLog.setEnabled(context, true)
        val secretPkg = "com.secret.bank.private"
        val vault = SecurityVault.getInstance(context)
        vault.setAppLock(secretPkg, true)

        assertEquals(DiagnosticLog.Category.LOCK, DiagnosticLog.Entry(0L, "Covered $secretPkg").category())
        assertEquals(DiagnosticLog.Category.UNLOCK, DiagnosticLog.Entry(0L, "Unlocked $secretPkg").category())
        assertEquals(DiagnosticLog.Category.SESSION, DiagnosticLog.Entry(0L, "$secretPkg left the screen · hop to a helper app").category())
        assertEquals(DiagnosticLog.Category.SECURITY, DiagnosticLog.Entry(0L, "Vault integrity check failed").category())
        assertEquals(DiagnosticLog.Category.ENGINE, DiagnosticLog.Entry(0L, "Protection paused for 15 min").category())

        DiagnosticLog.log("Covered $secretPkg")
        val summary = DiagnosticLog.anonymizedSummary(context, "accessibility")
        assertFalse("Anonymized summary must never contain package names", secretPkg in summary)
        assertTrue("Summary includes engine mode", "Engine: accessibility" in summary)
        assertTrue("Summary includes category counters", "lock=" in summary)
    }

    // ---- Discreet Cover, Widget, Shortcuts & Security Checkup ----

    @Test
    fun discreetLockCoverHidesAppNameAndIcon() {
        val view = LockCoverView(context)
        view.bind(
            label = "Super Secret Banking App",
            appIcon = null,
            isBioKey = false,
            accent = null,
            dark = false,
            discreet = true
        )
        val allTexts = collectTextViews(view).map { it.text.toString() }
        assertFalse("Discreet cover must hide the real app name", allTexts.any { "Super Secret Banking App" in it })
        assertTrue("Discreet cover shows generic title", allTexts.any { it == context.getString(R.string.lock_cover_discreet_title) })
    }

    @Test
    fun widgetStateAndDynamicShortcutsRespectActiveState() {
        val vault = SecurityVault.getInstance(context)
        val offState = BioKeyWidgetProvider.displayState(context)
        assertEquals(context.getString(R.string.widget_status_off), offState.status)

        HandoffMode.enter(context, allowedPackage = "com.maps.app", allowedLabel = "Maps")
        val handoffState = BioKeyWidgetProvider.displayState(context)
        assertEquals(context.getString(R.string.widget_status_handoff), handoffState.status)
        assertFalse("Maps" in handoffState.detail)
        HandoffMode.exit(context)

        val p1 = vault.createProfile("Banking", "finance")
        vault.addAppsToProfile(p1.id, listOf("com.bank.one"))
        val p2 = vault.createProfile("Empty", "work")
        val latestProfiles = vault.profilesFlow.value.filter { it.id == p1.id || it.id == p2.id }
        val shortcuts = DynamicShortcuts.buildShortcuts(context, latestProfiles, vault.getLockedPackages())
        assertEquals(2, shortcuts.size) // Hand-off + Banking (Empty has no locked apps)
        assertEquals(context.getString(R.string.shortcut_handoff_short), shortcuts[0].shortLabel)
        assertEquals(context.getString(R.string.shortcut_lock_profile_short, "Banking"), shortcuts[1].shortLabel)
    }

    @Test
    fun securityCheckupAttentionCountReflectsPosture() {
        val healthy = SecurityCheckupState(
            mode = ProtectionEngine.Mode.ACCESSIBILITY,
            strongBiometric = true,
            biometricOnly = true,
            passphraseSet = true,
            settingsAppLocked = true,
            alertsAllowed = true,
            mutedAlertChannel = null,
            shortcutAssigned = false,
            doubleLockedCount = 0,
            discreetCover = true,
            lastBackupAt = 1_700_000_000_000L,
            changedSinceBackup = false
        )
        assertEquals(0, healthy.attentionCount)

        val needsWork = healthy.copy(
            mode = ProtectionEngine.Mode.OFF,
            passphraseSet = false,
            settingsAppLocked = false,
            alertsAllowed = false,
            doubleLockedCount = 2,
            changedSinceBackup = true
        )
        assertEquals(6, needsWork.attentionCount)
    }

    private fun collectTextViews(root: android.view.View): List<TextView> {
        val out = mutableListOf<TextView>()
        if (root is TextView) out += root
        if (root is android.view.ViewGroup) {
            for (child in root.children) out += collectTextViews(child)
        }
        return out
    }
}
