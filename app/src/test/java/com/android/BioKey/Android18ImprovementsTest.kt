package com.android.BioKey

import android.annotation.SuppressLint
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.core.graphics.createBitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.android.BioKey.core.data.AppCategory
import com.android.BioKey.core.data.LockTimeoutMode
import com.android.BioKey.core.diagnostics.DiagnosticLog
import com.android.BioKey.core.security.ProtectionGaps
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.feature.main.AppIconCache
import com.android.BioKey.feature.main.AppItem
import com.android.BioKey.feature.main.AppOptionsSheet
import com.android.BioKey.feature.main.InstalledAppsCache
import com.android.BioKey.ui.navigation.IntentNavigationHelper
import com.android.BioKey.ui.theme.BioKeyTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Tests for Android 17 QPR3 (37.2) and Android 18 Beta 1 SDK improvements:
 * minor/preview SDK formatting in diagnostics, memory-limiter/anomaly exit logging,
 * system-pinned App Lock settings deep-links, and per-app "Also locked by Android" actions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Android18ImprovementsTest {

    @get:Rule
    val rule = createComposeRule()

    private val context: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        DiagnosticLog.clear()
        DiagnosticLog.setEnabled(context, true)
    }

    @After
    fun tearDown() {
        ProtectionGaps.sdk = { Build.VERSION.SDK_INT }
        ProtectionGaps.sdkFull = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) Build.VERSION.SDK_INT_FULL else 0
        }
        ProtectionGaps.exits = { ctx ->
            runCatching {
                ctx.getSystemService(android.app.ActivityManager::class.java)
                    .getHistoricalProcessExitReasons(ctx.packageName, 0, 16)
                    .map { it.timestamp to it.reason }
            }.getOrDefault(emptyList())
        }
        ProtectionGaps.resetForTests()
        DiagnosticLog.clear()
    }

    @Test
    fun diagnosticHeaderIncludesMinorAndPreviewSdkForAndroid18Beta() {
        assertEquals(
            "Android 15 (API 35)",
            DiagnosticLog.formatAndroidVersion("15", sdkInt = 35)
        )
        assertEquals(
            "Android 17 (API 37.2)",
            DiagnosticLog.formatAndroidVersion("17", sdkInt = 37, sdkIntFull = 3700002, previewSdkInt = 0)
        )
        assertEquals(
            "Android DEV (API 37.2, preview 3801)",
            DiagnosticLog.formatAndroidVersion("DEV", sdkInt = 37, sdkIntFull = 3700002, previewSdkInt = 3801)
        )
    }

    @Test
    @SuppressLint("InlinedApi")
    fun protectionGapsLogsUnseenMemoryLimiterAndAnomalyExitsOnce() {
        SecurityVault.getInstance(context).awaitPendingWrites()
        context.getSharedPreferences("biokey_vault", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("biokey_protection_gaps", Context.MODE_PRIVATE).edit().clear().commit()
        SecurityVault.resetForTests()
        ProtectionGaps.resetForTests()

        val vault = SecurityVault.getInstance(context)
        vault.setSetupCompletedSync(true)
        ProtectionGaps.sdk = { 37 }
        ProtectionGaps.sdkFull = { Build.VERSION_CODES_FULL.CINNAMON_BUN_2 }
        // First run seeds KEY_EXITS_SEEN.
        ProtectionGaps.exits = { emptyList() }
        ProtectionGaps.onEngineUp(context)
        DiagnosticLog.clear()

        // Unseen memory-limiter and system-anomaly exits are logged once.
        ProtectionGaps.exits = {
            listOf(
                10_000L to ApplicationExitInfo.REASON_MEMORY_LIMITER,
                20_000L to ApplicationExitInfo.REASON_ANOMALY
            )
        }
        ProtectionGaps.onEngineUp(context)
        val first = DiagnosticLog.entries().map { it.text }
        assertTrue(first.any { it.contains("memory limiter") })
        assertTrue(first.any { it.contains("system anomaly") })

        // Same exit timestamps on the next engine up are not logged again.
        DiagnosticLog.clear()
        ProtectionGaps.onEngineUp(context)
        assertTrue(DiagnosticLog.entries().none { it.text.contains("memory limiter") || it.text.contains("system anomaly") })
    }

    @Test
    @SuppressLint("InlinedApi")
    fun appLockSettingsIntentPinsOnlyToExportedSystemSettingsHandler() {
        val pm = shadowOf(context.packageManager)
        // A third-party app claiming ACTION_APP_LOCK_SETTINGS must be rejected.
        val fakePkg = "com.example.fakesettings"
        pm.installPackage(PackageInfo().apply {
            packageName = fakePkg
            applicationInfo = ApplicationInfo().apply { packageName = fakePkg }
        })
        val fakeComp = ComponentName(fakePkg, "$fakePkg.FakeAppLock")
        pm.addOrUpdateActivity(ActivityInfo().apply {
            packageName = fakePkg
            name = fakeComp.className
            exported = true
            applicationInfo = ApplicationInfo().apply { packageName = fakePkg }
        })
        pm.addIntentFilterForActivity(fakeComp, IntentFilter(Settings.ACTION_APP_LOCK_SETTINGS).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
        })
        assertFalse(IntentNavigationHelper.pinToSystemHandler(context, Intent(Settings.ACTION_APP_LOCK_SETTINGS)))

        // Real system Settings handler is pinned cleanly.
        val sysPkg = "com.android.settings"
        val sysApp = ApplicationInfo().apply {
            packageName = sysPkg
            flags = ApplicationInfo.FLAG_SYSTEM
        }
        pm.installPackage(PackageInfo().apply {
            packageName = sysPkg
            applicationInfo = sysApp
        })
        val realComp = ComponentName(sysPkg, "$sysPkg.safetycenter.ui.applock.AppLockAuthenticationActivity")
        pm.addOrUpdateActivity(ActivityInfo().apply {
            packageName = sysPkg
            name = realComp.className
            exported = true
            applicationInfo = sysApp
        })
        pm.addIntentFilterForActivity(realComp, IntentFilter(Settings.ACTION_APP_LOCK_SETTINGS).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
        })
        val pinned = Intent(Settings.ACTION_APP_LOCK_SETTINGS)
        assertTrue(IntentNavigationHelper.pinToSystemHandler(context, pinned))
        assertEquals(realComp, pinned.component)
    }

    @Test
    fun appOptionsSheetShowsAndroidAppLockShortcutWhenAlsoLockedByAndroid() {
        val app = AppItem(packageName = "com.example.notes", label = "Notes", category = AppCategory.GENERAL)
        var opened = 0
        var dismissed = 0

        rule.setContent {
            BioKeyTheme(showMessages = false) {
                AppOptionsSheet(
                    app = app,
                    isLocked = true,
                    isHomeScreen = false,
                    currentProfile = null,
                    profiles = emptyList(),
                    defaultTimeout = LockTimeoutMode.IMMEDIATE,
                    onLockedChange = {},
                    onMoveToProfile = {},
                    onRemoveFromProfile = {},
                    onNewProfile = {},
                    onDismiss = { dismissed++ },
                    onExplain = {},
                    alsoLockedByAndroid = true,
                    onOpenAndroidAppLock = { opened++ }
                )
            }
        }

        rule.onNodeWithText("Also locked by Android").assertIsDisplayed()
        rule.onNodeWithText("Manage in Android’s App lock settings").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(1, opened)
        assertEquals(1, dismissed)
    }

    @Test
    @Suppress("DEPRECATION")
    fun trimMemoryReleasesUiCachesForAndroid18BackgroundSoftLimits() {
        val app = context as BioKeyApplication
        val item = AppItem(packageName = "com.example.notes", label = "Notes", category = AppCategory.GENERAL)
        val iconKey = AppIconCache.key(item, 64)
        val bitmap = createBitmap(4, 4).asImageBitmap()

        try {
            AppIconCache.put(iconKey, bitmap)
            InstalledAppsCache.apps = listOf(item)
            InstalledAppsCache.version = 7

            // UI hidden drops UI icon bitmaps immediately while keeping the lightweight app list.
            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertNull(AppIconCache.peek(iconKey))
            assertTrue(InstalledAppsCache.isCurrent(7))

            // App-scoped RUNNING_LOW / RUNNING_CRITICAL drops both UI icon bitmaps and launcher cache.
            AppIconCache.put(iconKey, bitmap)
            assertNotNull(AppIconCache.peek(iconKey))
            app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            assertNull(AppIconCache.peek(iconKey))
            assertFalse(InstalledAppsCache.isCurrent(7))
            assertTrue(InstalledAppsCache.apps.isEmpty())
        } finally {
            AppIconCache.evictNow()
            InstalledAppsCache.clear()
        }
    }
}
