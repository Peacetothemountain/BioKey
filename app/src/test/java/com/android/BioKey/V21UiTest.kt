package com.android.BioKey

import android.content.Context
import android.os.Process
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.android.BioKey.core.data.AppCategory
import com.android.BioKey.core.data.ProfileAuthPolicy
import com.android.BioKey.core.data.ProfileSchedule
import com.android.BioKey.core.security.ProtectionEngine
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.feature.main.AppItem
import com.android.BioKey.feature.main.ConfirmRestoreDialog
import com.android.BioKey.feature.main.DoubleLockedAppsSheet
import com.android.BioKey.feature.main.ProfileAuthSheet
import com.android.BioKey.feature.main.ProfileScheduleSheet
import com.android.BioKey.feature.main.SecurityCheckupSheet
import com.android.BioKey.feature.main.SecurityCheckupState
import com.android.BioKey.ui.theme.BioKeyTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Compose UI tests for v2.1 sheets and dialogs, protected by [ComposeTestIsolationRule].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V21UiTest {

    @get:Rule
    val isolation = ComposeTestIsolationRule()

    @get:Rule
    val rule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        SecurityVault.resetForTests()
        context.getSharedPreferences("biokey_vault", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        SecurityVault.resetForTests()
    }

    private fun s(id: Int, vararg args: Any) = context.getString(id, *args)

    @Test
    fun profileAuthSheetSelectsTwoFactorPolicy() {
        var picked: ProfileAuthPolicy? = null
        rule.setContent {
            BioKeyTheme {
                ProfileAuthSheet(
                    profileName = "Finance",
                    current = null,
                    passphraseSet = true,
                    onSelect = { picked = it },
                    onDismiss = {}
                )
            }
        }
        rule.onNodeWithText(s(R.string.profile_auth_two_factor)).assertIsDisplayed().performClick()
        assertEquals(ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE, picked)
    }

    @Test
    fun profileScheduleSheetEnablesAndSavesSchedule() {
        var saved: ProfileSchedule? = null
        rule.setContent {
            BioKeyTheme {
                ProfileScheduleSheet(
                    profileName = "Work",
                    current = null,
                    onSave = { saved = it },
                    onDismiss = {}
                )
            }
        }
        rule.onNodeWithText(s(R.string.profile_schedule_enable)).assertIsDisplayed().performClick()
        rule.onNodeWithText(s(R.string.profile_schedule_weekends)).performScrollTo().performClick()
        rule.onNodeWithText(s(R.string.profile_save)).performScrollTo().performClick()
        assertNotNull(saved)
        assertTrue(saved!!.enabled)
        assertEquals(ProfileSchedule.WEEKENDS, saved!!.daysMask)
    }

    @Test
    fun doubleLockedAppsSheetRemovesBioKeyLockOnTap() {
        val sample = AppItem(
            packageName = "com.bank.app",
            label = "Bank",
            category = AppCategory.FINANCE,
            user = Process.myUserHandle()
        )
        var removedPkg: String? = null
        rule.setContent {
            BioKeyTheme {
                DoubleLockedAppsSheet(
                    apps = listOf(sample),
                    onKeepAndroidOnly = { removedPkg = it.packageName },
                    onOpenAndroidAppLock = null,
                    onDismiss = {}
                )
            }
        }
        rule.onNodeWithText("Bank").assertIsDisplayed()
        rule.onNodeWithText(s(R.string.double_locked_keep_android)).performClick()
        assertEquals("com.bank.app", removedPkg)
    }

    @Test
    fun securityCheckupSheetShowsAttentionItemsAndTriggersFix() {
        var backedUp = false
        val state = SecurityCheckupState(
            mode = ProtectionEngine.Mode.ACCESSIBILITY,
            strongBiometric = true,
            biometricOnly = false,
            passphraseSet = false,
            settingsAppLocked = false,
            alertsAllowed = true,
            mutedAlertChannel = null,
            shortcutAssigned = false,
            doubleLockedCount = 0,
            discreetCover = false,
            lastBackupAt = 0L,
            changedSinceBackup = false
        )
        rule.setContent {
            BioKeyTheme {
                SecurityCheckupSheet(
                    state = state,
                    onFixEngine = {},
                    onSetPassphrase = {},
                    onLockSettings = {},
                    onFixAlerts = {},
                    onFixShortcut = {},
                    onReviewDoubleLock = {},
                    onToggleDiscreet = {},
                    onBackupNow = { backedUp = true },
                    onDismiss = {}
                )
            }
        }
        rule.onNodeWithText(s(R.string.checkup_backup_title)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(s(R.string.checkup_fix)).performScrollTo().performClick()
        assertTrue(backedUp)
    }

    @Test
    fun confirmRestoreDialogSwitchesBetweenReplaceAndMerge() {
        val vault = SecurityVault.getInstance(context)
        vault.setAppLock("com.app.one", true)
        val backup = vault.exportState()
        vault.setAppLock("com.app.one", false)
        vault.setAppLock("com.app.two", true)

        var confirmedMerge: Boolean? = null
        rule.setContent {
            BioKeyTheme {
                ConfirmRestoreDialog(
                    state = backup,
                    vault = vault,
                    onConfirm = { confirmedMerge = it },
                    onDismiss = {}
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.backup_restore_mode_merge)).assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.backup_restore)).performClick()
        assertEquals(true, confirmedMerge)
    }
}
