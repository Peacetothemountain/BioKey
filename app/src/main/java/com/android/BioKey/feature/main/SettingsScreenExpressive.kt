package com.android.BioKey.feature.main

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AddModerator
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockClock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.PhonelinkLock
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.android.BioKey.BuildConfig
import com.android.BioKey.R
import com.android.BioKey.core.data.PasswordManager
import com.android.BioKey.core.data.ProfileAuthPolicy
import com.android.BioKey.core.data.openFor
import com.android.BioKey.core.diagnostics.DiagnosticLog
import com.android.BioKey.core.security.AlsoLockedByAndroid
import com.android.BioKey.core.security.NewAppSuggestions
import com.android.BioKey.core.security.ProtectionAlerts
import com.android.BioKey.core.security.ProtectionEngine
import com.android.BioKey.core.security.ProtectionGaps
import com.android.BioKey.core.security.SecurityEngine
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.core.security.UnlockAttempts
import com.android.BioKey.core.security.UnlockMethods
import com.android.BioKey.feature.lock.SelfProtectionDetector
import com.android.BioKey.ui.disclosure.Disclosure
import com.android.BioKey.ui.disclosure.rememberDisclosureGate
import com.android.BioKey.ui.disclosure.rememberNotificationPermission
import com.android.BioKey.ui.format.attemptTime
import com.android.BioKey.ui.navigation.IntentNavigationHelper
import com.android.BioKey.ui.security.rejectObscuredTouches
import com.android.BioKey.ui.theme.BioKeyMessages
import com.android.BioKey.ui.theme.BioKeySwitch
import com.android.BioKey.ui.theme.Group
import com.android.BioKey.ui.theme.GroupInset
import com.android.BioKey.ui.theme.GroupRow
import com.android.BioKey.ui.theme.Haptics
import com.android.BioKey.ui.theme.KeyboardSafeDialog
import com.android.BioKey.ui.theme.MaxContentWidth
import com.android.BioKey.ui.theme.SectionHeader
import com.android.BioKey.ui.theme.animationsEnabled
import com.android.BioKey.ui.theme.scaledWithText
import com.android.BioKey.ui.theme.springPress
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


/** One row of a settings group. */
@Immutable
private data class SettingItem(
    val icon: ImageVector,
    val title: String,
    val subtitle: String,
    val checked: Boolean? = null,
    val checkedIcon: ImageVector = Icons.Rounded.Check,
    /** False greys the switch out: it can't be changed right now. */
    val enabled: Boolean = true,
    /** Whether flipping the switch to [Boolean] applies immediately and should play toggle haptics on tap. */
    val hapticOnToggle: (Boolean) -> Boolean = { true },
    val onChange: (Boolean) -> Unit = {},
    val onClick: (() -> Unit)? = null,
    /** Something the user should fix: drawn in the error colours. */
    val warning: Boolean = false,
    /** What a tappable row shows at its end: where it goes. */
    val goes: Goes = Goes.ON,
    /**
     * What it does waits until then ([UnlockAttempts.heldUntil]): the row says so in place of its
     * line and looks inactive, before it's tapped; a tap still says why ([confirmOwner]).
     */
    val heldUntil: Long? = null
)

/** Where tapping a row takes you: on (a chevron), or out of BioKey (open-in-new). */
private enum class Goes { ON, OUT }

/**
 * BioKey's settings, over the home screen. [mode] is the engine protecting apps, as the home
 * screen has it (MainActivity refreshes it on every resume).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreenExpressive(
    mode: ProtectionEngine.Mode,
    onNavigateBack: () -> Unit,
    onPauseRequested: () -> Unit,
    /** "Face or fingerprint only" just turned on: home brings back its Lock Settings card. */
    onBiometricOnlyOn: () -> Unit = {},
    /** Shown as a pane beside home (tablets): it closes rather than goes back. */
    asPane: Boolean = false
) {
    val context = LocalContext.current
    val res = LocalResources.current
    val view = LocalView.current
    val vault = remember { SecurityVault.getInstance(context) }

    val globalLockEnabled by vault.globalLockEnabledFlow.collectAsStateWithLifecycle()
    val pausedUntil by vault.pausedUntilFlow.collectAsStateWithLifecycle()
    val defaultTimeout by vault.timeoutModeFlow.collectAsStateWithLifecycle()
    val selfProtectionEnabled by vault.accessibilitySelfProtectionFlow.collectAsStateWithLifecycle()
    val autoSortProfiles by vault.autoSortProfilesFlow.collectAsStateWithLifecycle()
    val attemptAlerts by UnlockAttempts.enabled.collectAsStateWithLifecycle()
    val screenLockUnlocks by UnlockAttempts.screenLockUnlocks.collectAsStateWithLifecycle()
    val biometricOnly by vault.biometricOnlyFlow.collectAsStateWithLifecycle()
    val keyguardCamera by vault.keyguardCameraFlow.collectAsStateWithLifecycle()
    val discreetCover by vault.discreetCoverFlow.collectAsStateWithLifecycle()
    val lastBackupAt by vault.lastBackupAtFlow.collectAsStateWithLifecycle()
    val changedSinceBackup by vault.changedSinceBackupFlow.collectAsStateWithLifecycle()
    val lockedApps by vault.lockedAppsFlow.collectAsStateWithLifecycle()
    val vaultProfiles by vault.profilesFlow.collectAsStateWithLifecycle()
    val doubleLocked by AlsoLockedByAndroid.apps.collectAsStateWithLifecycle()
    // Seeded with what's already known (no call into Android on the main thread), then read afresh.
    var strongBiometric by remember { mutableStateOf(SecurityEngine.lastKnownStrongBiometric() ?: biometricOnlyAtOpen(vault)) }
    val newAppOffers by NewAppSuggestions.enabled.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        // Usually loaded already, as BioKey started.
        withContext(Dispatchers.IO) {
            UnlockAttempts.load(context)
            NewAppSuggestions.load(context)
        }
    }

    /** An accessibility shortcut switches BioKey's service off without passing any screen self-protection guards. */
    var shortcutAssigned by remember { mutableStateOf(false) }
    var showRelockSheet by rememberSaveable { mutableStateOf(false) }
    var showCheckupSheet by rememberSaveable { mutableStateOf(false) }
    /** "Let the camera open over the lock screen" is being switched on: what it lets through, first. */
    var confirmCamera by rememberSaveable { mutableStateOf(false) }
    /** Private space's page can be opened from here (Android 15+, where Settings allows it). */
    var privateSpace by remember { mutableStateOf(false) }
    /** Android's built-in App lock page can be opened from here (Android 17 QPR3 / 18+). */
    var androidAppLock by remember { mutableStateOf(false) }
    /**
     * Which of BioKey's two alert channels is switched off in Android's settings, if one is: the
     * alert that app locking stopped, or the one saying afterwards when it was off. The alerts'
     * row promises both, so it says so, as home does, and opens that channel's page.
     */
    var mutedAlertChannel by remember { mutableStateOf<String?>(null) }
    val activity = LocalActivity.current as ComponentActivity
    val scope = rememberCoroutineScope()
    var resortPreview by remember { mutableStateOf<ResortPreview?>(null) }
    var resorting by remember { mutableStateOf(false) }
    val disclosures = rememberDisclosureGate()
    val notifications = rememberNotificationPermission()
    val protecting = ProtectionEngine.isProtecting(mode)
    val passphrase = rememberPassphraseSetting(activity)

    // Read on every visit (back from the system pages that change them), off the main thread:
    // each is a call into Android's services.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            val snap = withContext(Dispatchers.IO) {
                SettingsEnvironmentSnapshot(
                    strongBiometric = SecurityEngine.hasStrongBiometric(context),
                    shortcutAssigned = SelfProtectionDetector.isShortcutAssigned(context),
                    privateSpace = IntentNavigationHelper.hasPrivateSpacePage(context),
                    androidAppLock = IntentNavigationHelper.hasAppLockSettingsPage(context),
                    mutedAlertChannel = UnlockAttempts.mutedChannel(context)
                )
            }
            strongBiometric = snap.strongBiometric
            shortcutAssigned = snap.shortcutAssigned
            privateSpace = snap.privateSpace
            androidAppLock = snap.androidAppLock
            mutedAlertChannel = snap.mutedAlertChannel
        }
    }

    /** Sends the user to whatever lets BioKey watch apps, after the matching disclosure. */
    fun enableEngine() {
        when (mode) {
            ProtectionEngine.Mode.NEEDS_COMPATIBILITY_SETUP ->
                disclosures.request(Disclosure.COMPATIBILITY) { IntentNavigationHelper.openNextCompatibilityPermission(context) }
            // Off, or on but not running (turning it off and on grants it again): disclosure first.
            else -> disclosures.request(Disclosure.ACCESSIBILITY) { IntentNavigationHelper.openAccessibilitySettings(context) }
        }
    }

    // The day's hold after a face or fingerprint change or a reset: read again as the records
    // change, and as it ends while the page is open.
    val gapsForHold by ProtectionGaps.gaps.collectAsStateWithLifecycle()
    var holdCheck by remember { mutableIntStateOf(0) }
    val heldUntil = remember(gapsForHold, holdCheck) { UnlockAttempts.heldUntil(context) }
    LaunchedEffect(heldUntil, lifecycle) {
        val until = heldUntil ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            // heldUntil is on the trusted clock: measured on it, so a phone clock ahead of it doesn't wake this early.
            kotlinx.coroutines.delay((until - com.android.BioKey.core.security.TrustedClock.now()).coerceAtLeast(0L) + 500L)
            holdCheck++
        }
    }

    val serviceLabel = stringResource(R.string.accessibility_service_label)
    /** What opens a locked app now ("your face or fingerprint"), derived from state already loaded off-thread. */
    val asksFor = stringResource(UnlockMethods.asksForRes(biometricOnly, passphrase.isSet, strongBiometric))
    val anyProfileNeedsPassphrase = remember(vaultProfiles) {
        vaultProfiles.any { it.authPolicy == ProfileAuthPolicy.BIOMETRIC_ONLY || it.authPolicy == ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE }
    }
    val passphraseRow = passphrase.row(biometricOnly || anyProfileNeedsPassphrase, strongBiometric)
    val checkupState = SecurityCheckupState(
        mode = mode,
        strongBiometric = strongBiometric,
        biometricOnly = biometricOnly,
        passphraseSet = passphrase.isSet,
        settingsAppLocked = SETTINGS_PACKAGE in lockedApps,
        alertsAllowed = notifications.allowed,
        mutedAlertChannel = mutedAlertChannel,
        shortcutAssigned = shortcutAssigned,
        doubleLockedCount = doubleLocked.count { it in lockedApps },
        discreetCover = discreetCover,
        lastBackupAt = lastBackupAt,
        changedSinceBackup = changedSinceBackup
    )
    val appLock = buildList {
        add(
            SettingItem(
                icon = Icons.Rounded.HealthAndSafety,
                title = stringResource(R.string.settings_checkup_title),
                subtitle = if (checkupState.attentionCount == 0) stringResource(R.string.settings_checkup_summary_all_good)
                else pluralStringResource(R.plurals.settings_checkup_summary_attention, checkupState.attentionCount, checkupState.attentionCount),
                onClick = { showCheckupSheet = true }
            )
        )
        add(
            SettingItem(
                icon = Icons.Rounded.Shield,
                title = stringResource(R.string.settings_lock_apps_title),
                subtitle = when {
                    mode == ProtectionEngine.Mode.NEEDS_COMPATIBILITY_SETUP -> stringResource(R.string.settings_lock_apps_needs_compat_setup)
                    mode == ProtectionEngine.Mode.ACCESSIBILITY_NOT_RUNNING ->
                        stringResource(R.string.settings_lock_apps_not_running)
                    !protecting -> stringResource(R.string.settings_lock_apps_off)
                    !globalLockEnabled && pausedUntil > System.currentTimeMillis() ->
                        stringResource(R.string.home_paused_until, android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(pausedUntil)))
                    !globalLockEnabled -> stringResource(R.string.common_paused)
                    mode == ProtectionEngine.Mode.COMPATIBILITY -> stringResource(R.string.settings_lock_apps_compat)
                    // Its state alone: what opens a locked app is the rows under it to say.
                    else -> stringResource(R.string.home_protected)
                },
                checked = globalLockEnabled && protecting,
                checkedIcon = Icons.Rounded.Lock,
                hapticOnToggle = { it },
                onChange = { on ->
                    if (!on) {
                        // Same choices as the home screen (15 minutes, 1 hour, until resumed), never
                        // an open-ended pause from a single tap.
                        onPauseRequested()
                    } else {
                        vault.setGlobalLockEnabled(true)
                        if (!protecting) enableEngine()
                    }
                }
            )
        )
        addAll(listOfNotNull(
            // Only where a strong face or fingerprint is set up: without one, nothing could unlock.
            if (strongBiometric || biometricOnly) SettingItem(
                icon = Icons.Rounded.Fingerprint,
                title = stringResource(R.string.settings_biometric_only_title),
                subtitle = when {
                    // What really opens locked apps meanwhile: the passphrase where one is set, else the screen lock.
                    biometricOnly && !strongBiometric && passphrase.isSet -> stringResource(R.string.settings_biometric_only_none_set_up_passphrase)
                    biometricOnly && !strongBiometric -> stringResource(R.string.settings_biometric_only_none_set_up)
                    else -> stringResource(R.string.settings_biometric_only_summary)
                },
                checked = biometricOnly,
                hapticOnToggle = { false },
                // Either way, a face or fingerprint first: proof it works before relying on it, and no
                // switching it off for someone who only knows the PIN.
                onChange = { on ->
                    confirmOwner(activity, res.getString(if (on) R.string.settings_confirm_biometric_only_on else R.string.settings_confirm_biometric_only_off)) {
                        Haptics.toggle(view, on)
                        vault.setBiometricOnly(on)
                        // Within a day of a face or fingerprint change, the new one doesn't prove the owner: recorded then.
                        if (!on) ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.BIOMETRIC_ONLY_OFF)
                        // Home asks about locking Android's Settings again, even if put away before.
                        if (on) onBiometricOnlyOn()
                    }
                }
            ) else null,
            // BioKey's own fallback for "Face or fingerprint only" (PassphraseSetting.kt).
            passphraseRow?.let { SettingItem(icon = it.icon, title = it.title, subtitle = it.subtitle, onClick = it.onClick, heldUntil = heldUntil) },
            // Where face or fingerprint only is on: a switch like any other, locked or not (home's
            // card says why it matters; this says what it does). On, it's said with an Undo, as on home.
            if (biometricOnly && strongBiometric) {
                val settingsLocked = SETTINGS_PACKAGE in lockedApps
                SettingItem(
                    icon = Icons.Rounded.Lock,
                    title = stringResource(R.string.settings_lock_settings_title),
                    subtitle = if (settingsLocked) stringResource(R.string.settings_lock_settings_on, asksFor)
                        else stringResource(R.string.common_not_locked),
                    checked = settingsLocked,
                    checkedIcon = Icons.Rounded.Lock,
                    onChange = { on ->
                        if (on) {
                            val undo = vault.lockSettingsApp()
                            BioKeyMessages.show(res.getString(R.string.settings_lock_settings_done), Icons.Rounded.Lock, actionLabel = res.getString(R.string.common_undo), onAction = undo)
                        } else {
                            // As an app's own switch on home: its lock taken off, recorded, with Undo.
                            val label = settingsAppLabel(context)
                            vault.setAppLock(SETTINGS_PACKAGE, false)
                            ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.LOCK_OFF, label)
                            BioKeyMessages.show(res.getString(R.string.home_lock_removed, label), Icons.Rounded.LockOpen, actionLabel = res.getString(R.string.common_undo)) {
                                vault.setAppLock(SETTINGS_PACKAGE, true)
                            }
                        }
                    }
                )
            } else null,
            // Guarding BioKey itself: beside the other ways in, not among the records.
            // Not in the Play build (see SecurityVault.selfProtectionAvailable).
            if (SecurityVault.selfProtectionAvailable) SettingItem(
                icon = Icons.Rounded.AdminPanelSettings,
                title = stringResource(R.string.settings_self_protection_title),
                subtitle = when {
                    mode == ProtectionEngine.Mode.ACCESSIBILITY ->
                        stringResource(R.string.settings_self_protection_optional)
                    mode == ProtectionEngine.Mode.ACCESSIBILITY_NOT_RUNNING && selfProtectionEnabled ->
                        stringResource(R.string.settings_self_protection_on_not_running)
                    mode == ProtectionEngine.Mode.ACCESSIBILITY_NOT_RUNNING -> stringResource(R.string.settings_self_protection_needs_running)
                    mode == ProtectionEngine.Mode.OFF && selfProtectionEnabled -> stringResource(R.string.settings_self_protection_on_service_off)
                    mode == ProtectionEngine.Mode.OFF -> stringResource(R.string.settings_self_protection_needs_service)
                    selfProtectionEnabled -> stringResource(R.string.settings_self_protection_inactive_compat)
                    else -> stringResource(R.string.settings_self_protection_unavailable_compat)
                },
                // Shows what's saved, so it's never on without the user seeing it. In compatibility
                // mode it can only be turned off; turning it on needs the Accessibility service.
                checked = selfProtectionEnabled,
                enabled = mode == ProtectionEngine.Mode.ACCESSIBILITY || mode == ProtectionEngine.Mode.ACCESSIBILITY_NOT_RUNNING ||
                    mode == ProtectionEngine.Mode.OFF || selfProtectionEnabled,
                hapticOnToggle = { !it || mode != ProtectionEngine.Mode.OFF },
                onChange = { on ->
                    when {
                        !on -> {
                            // Less protected: recorded when it's maybe someone who only knows the PIN.
                            ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.SELF_PROTECTION_OFF)
                            vault.setAccessibilitySelfProtectionEnabled(false)
                        }
                        // Switched on already (running or not): saved now, guarding once it runs.
                        mode == ProtectionEngine.Mode.ACCESSIBILITY || mode == ProtectionEngine.Mode.ACCESSIBILITY_NOT_RUNNING -> {
                            vault.setAccessibilitySelfProtectionEnabled(true)
                            scope.launch {
                                shortcutAssigned = withContext(Dispatchers.IO) { SelfProtectionDetector.isShortcutAssigned(context) }
                            }
                        }
                        // Saved only on Agree: "Not now" leaves it off.
                        mode == ProtectionEngine.Mode.OFF -> disclosures.request(Disclosure.ACCESSIBILITY) {
                            Haptics.toggle(view, true)
                            vault.setAccessibilitySelfProtectionEnabled(true)
                            IntentNavigationHelper.openAccessibilitySettings(context)
                        }
                    }
                }
            ) else null,
            // The shortcut only matters while the service is on: it switches it off at once.
            if (mode == ProtectionEngine.Mode.ACCESSIBILITY && shortcutAssigned) {
                SettingItem(
                    icon = Icons.Rounded.Warning,
                    title = stringResource(R.string.settings_shortcut_warning_title),
                    subtitle = stringResource(R.string.settings_shortcut_warning_summary, serviceLabel),
                    warning = true,
                    onClick = { IntentNavigationHelper.openAccessibilitySettings(context) }
                )
            } else null
        ))
        add(
            SettingItem(
                icon = Icons.Rounded.LockClock,
                title = stringResource(R.string.settings_relock_title),
                subtitle = stringResource(R.string.settings_relock_summary, stringResource(defaultTimeout.shortLabelRes)),
                onClick = { showRelockSheet = true }
            )
        )
        add(
            SettingItem(
                icon = Icons.Rounded.VisibilityOff,
                title = stringResource(R.string.settings_discreet_cover_title),
                subtitle = stringResource(if (discreetCover) R.string.settings_discreet_cover_on else R.string.settings_discreet_cover_off),
                checked = discreetCover,
                onChange = { on ->
                    if (!on) ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.DISCREET_COVER_OFF)
                    vault.setDiscreetCoverEnabled(on)
                }
            )
        )
        add(
            SettingItem(
                icon = Icons.Rounded.PhotoCamera,
                title = stringResource(R.string.settings_keyguard_camera_title),
                subtitle = stringResource(if (keyguardCamera) R.string.settings_keyguard_camera_on else R.string.settings_keyguard_camera_off),
                checked = keyguardCamera,
                hapticOnToggle = { !it },
                onChange = { on ->
                    // Less locked: what that lets through is said first, where the choice is made.
                    if (on) confirmCamera = true else vault.setKeyguardCameraAllowed(false)
                }
            )
        )
        add(
            SettingItem(
                icon = Icons.Rounded.AddModerator,
                title = stringResource(R.string.settings_new_apps_title),
                subtitle = stringResource(R.string.settings_new_apps_summary),
                checked = newAppOffers,
                onChange = { on ->
                    NewAppSuggestions.setEnabled(context, on)
                    if (on && !notifications.allowed) notifications.request()
                }
            )
        )
        // Off when BioKey may post nothing at all, or when one of the two channels is off: either
        // way an alert doesn't come. The first is asked for here; a channel is switched back on its own page.
        val alertsOn = notifications.allowed && mutedAlertChannel == null
        add(
            SettingItem(
                icon = if (alertsOn) Icons.Rounded.Notifications else Icons.Rounded.NotificationsOff,
                title = stringResource(R.string.alerts_channel_name),
                subtitle = when {
                    alertsOn -> stringResource(R.string.settings_alerts_on)
                    notifications.allowed -> stringResource(R.string.settings_alerts_channel_off)
                    else -> stringResource(R.string.settings_alerts_off)
                },
                onClick = {
                    if (notifications.allowed) IntentNavigationHelper.openChannelSettings(context, mutedAlertChannel ?: ProtectionAlerts.CHANNEL_ID)
                    else notifications.requestOrOpenSettings()
                },
                goes = Goes.OUT
            )
        )
        // A lock covers an app; it doesn't hide its icon. Private space does, where it can be opened from here.
        if (privateSpace) add(
            SettingItem(
                icon = Icons.Rounded.VisibilityOff,
                title = stringResource(R.string.settings_private_space_title),
                subtitle = stringResource(R.string.settings_private_space_summary),
                onClick = { IntentNavigationHelper.openPrivateSpace(context) },
                goes = Goes.OUT
            )
        )
        // Android 17 QPR3 / Android 18 built-in App lock settings, for managing overlapping locks.
        if (androidAppLock) add(
            SettingItem(
                icon = Icons.Rounded.PhonelinkLock,
                title = stringResource(R.string.settings_android_app_lock_title),
                subtitle = stringResource(R.string.settings_android_app_lock_summary),
                onClick = { IntentNavigationHelper.openAppLockSettings(context) },
                goes = Goes.OUT
            )
        )
    }
    val activity_ = listOf(
        SettingItem(
            icon = FailedAlertsIcon,
            title = stringResource(R.string.settings_failed_alerts_title),
            subtitle = stringResource(R.string.settings_failed_alerts_summary),
            checked = attemptAlerts,
            // Switching them off waits; switching them on doesn't.
            heldUntil = heldUntil.takeIf { attemptAlerts },
            hapticOnToggle = { it },
            onChange = { on ->
                fun apply() {
                    if (!on) Haptics.toggle(view, false)
                    val removed = UnlockAttempts.setEnabled(context, on)
                    if (on && !notifications.allowed) notifications.request()
                    if (removed.isNotEmpty()) {
                        BioKeyMessages.show(res.getString(R.string.settings_failed_alerts_deleted), Icons.Rounded.Delete, actionLabel = res.getString(R.string.common_undo)) {
                            UnlockAttempts.setEnabled(context, true)
                            UnlockAttempts.restore(context, removed)
                        }
                    }
                }
                // Switching them off deletes the record: not for someone who only knows the PIN.
                if (on) apply() else confirmOwner(activity, res.getString(R.string.settings_confirm_failed_alerts_off), silencesRecords = true, action = ::apply)
            }
        ),
        // For an owner who never uses the PIN: anyone else who knows it shows up.
        SettingItem(
            icon = Icons.Rounded.Password,
            title = stringResource(R.string.settings_screen_lock_unlocks_title),
            subtitle = if (attemptAlerts) stringResource(R.string.settings_screen_lock_unlocks_summary)
            else stringResource(R.string.settings_screen_lock_unlocks_needs_alerts),
            checked = screenLockUnlocks && attemptAlerts,
            enabled = attemptAlerts,
            heldUntil = heldUntil.takeIf { screenLockUnlocks && attemptAlerts },
            hapticOnToggle = { it },
            onChange = { on ->
                if (on) UnlockAttempts.setScreenLockUnlocks(context, true)
                else confirmOwner(activity, res.getString(R.string.settings_confirm_screen_lock_unlocks_off), silencesRecords = true) {
                    Haptics.toggle(view, false)
                    UnlockAttempts.setScreenLockUnlocks(context, false)
                }
            }
        ),
    )
    val profiles = listOf(
        SettingItem(
            icon = Icons.Rounded.AutoAwesome,
            title = stringResource(R.string.settings_auto_sort_title),
            subtitle = stringResource(R.string.settings_auto_sort_summary),
            checked = autoSortProfiles,
            onChange = vault::setAutoSortProfilesEnabled
        ),
        SettingItem(
            icon = Icons.Rounded.AutoFixHigh,
            title = stringResource(R.string.settings_resort_profiles_title),
            subtitle = stringResource(R.string.settings_resort_profiles_summary),
            onClick = resort@{
                if (resorting) return@resort
                resorting = true
                scope.launch {
                    try {
                        val preview = withContext(Dispatchers.IO) {
                            val apps = InstalledAppsCache.apps.ifEmpty { loadInstalledApps(context) }
                            val plan = vault.planProfileResort(apps.map { it.packageName to it.category })
                            val labels = apps.associate { it.packageName to it.label }
                            val names = vault.profilesFlow.value.associate { it.id to it.name }
                            ResortPreview(plan, labels, names)
                        }
                        if (preview.plan.isEmpty) {
                            BioKeyMessages.show(res.getString(R.string.settings_resort_already_clean), Icons.Rounded.CheckCircle)
                        } else {
                            resortPreview = preview
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        BioKeyMessages.show(res.getString(R.string.home_apps_failed), Icons.Rounded.ErrorOutline)
                    } finally {
                        resorting = false
                    }
                }
            }
        )
    )

    val backupActions = rememberBackupActions()
    val lastBackupFormatted = remember(lastBackupAt) {
        if (lastBackupAt > 0L) android.text.format.DateFormat.getMediumDateFormat(context).format(java.util.Date(lastBackupAt)) else null
    }
    val backup = listOf(
        // Back up and restore as a pair: a file put away, a file taken out.
        SettingItem(
            icon = Icons.Rounded.Archive,
            title = stringResource(R.string.backup_title),
            subtitle = when {
                lastBackupFormatted != null && changedSinceBackup -> stringResource(R.string.settings_back_up_changed, lastBackupFormatted)
                lastBackupFormatted != null -> stringResource(R.string.settings_back_up_last, lastBackupFormatted)
                else -> stringResource(R.string.settings_back_up_summary)
            },
            onClick = backupActions.backUp
        ),
        SettingItem(
            icon = Icons.Rounded.Unarchive,
            title = stringResource(R.string.backup_restore_title),
            subtitle = stringResource(R.string.settings_restore_summary),
            onClick = backupActions.restore,
            // During the day's hold after a face or fingerprint change or a reset, a restore waits: said here, not only on a tap.
            heldUntil = heldUntil
        )
    )

    var showLog by rememberSaveable { mutableStateOf(false) }
    val logVersion by DiagnosticLog.version.collectAsStateWithLifecycle()
    // Read again whenever the log changes: a restore can switch it.
    val logEnabled = remember(logVersion) { DiagnosticLog.isEnabled() }
    val logCount = remember(logVersion) { DiagnosticLog.count() }
    val diagnostics = listOf(
        SettingItem(
            icon = Icons.Rounded.BugReport,
            title = stringResource(R.string.diagnostics_title),
            subtitle = stringResource(R.string.settings_log_summary),
            checked = logEnabled,
            heldUntil = heldUntil.takeIf { logEnabled },
            hapticOnToggle = { it },
            onChange = { on ->
                fun apply() {
                    if (!on) Haptics.toggle(view, false)
                    DiagnosticLog.setEnabled(context, on)
                }
                // Off deletes it, and with it a trace of who unlocked what.
                if (on) apply() else confirmOwner(activity, res.getString(R.string.settings_confirm_log_off), silencesRecords = true, action = ::apply)
            }
        ),
        SettingItem(
            icon = Icons.Rounded.Description,
            title = stringResource(R.string.settings_view_log_title),
            subtitle = if (logCount == 0) stringResource(if (logEnabled) R.string.diagnostics_empty else R.string.diagnostics_off)
            else pluralStringResource(R.plurals.settings_view_log_entries, logCount, logCount),
            onClick = { showLog = true }
        )
    )

    // The privacy policy and help, in the browser (Play asks for the policy inside the app too).
    fun openPage(url: String) = IntentNavigationHelper.openWebPage(context, url)
    val about = listOf(
        SettingItem(
            icon = Icons.Rounded.Policy,
            title = stringResource(R.string.settings_privacy_policy_title),
            subtitle = stringResource(R.string.settings_privacy_policy_summary),
            onClick = { openPage(IntentNavigationHelper.PRIVACY_POLICY_URL) },
            goes = Goes.OUT
        ),
        SettingItem(
            icon = Icons.AutoMirrored.Rounded.HelpOutline,
            title = stringResource(R.string.settings_help_title),
            subtitle = stringResource(R.string.settings_help_summary),
            onClick = { openPage(IntentNavigationHelper.SUPPORT_URL) },
            goes = Goes.OUT
        )
    )

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val settingsTitle = stringResource(R.string.settings_title)
    PredictiveBackPage(onNavigateBack, animate = !asPane) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                // Screen readers announce it as it slides in over the home screen.
                .semantics { paneTitle = settingsTitle }
                // Opaque to touches: taps on empty space must not reach the home screen underneath.
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                .rejectObscuredTouches()
                .then(if (asPane) Modifier else Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)),
            topBar = {
                // Beside home (a pane), it closes, and its title sits level with home's header.
                val navigationIcon: @Composable () -> Unit = {
                    IconButton(onClick = onNavigateBack, shapes = IconButtonDefaults.shapes(), modifier = Modifier.springPress()) {
                        if (asPane) Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_close))
                        else Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.settings_back))
                    }
                }
                val barColors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                )
                if (asPane) {
                    TopAppBar(
                        title = { Text(settingsTitle, style = MaterialTheme.typography.titleLargeEmphasized) },
                        navigationIcon = navigationIcon,
                        colors = barColors
                    )
                } else {
                    LargeFlexibleTopAppBar(
                        title = { Text(settingsTitle) },
                        navigationIcon = navigationIcon,
                        colors = barColors,
                        scrollBehavior = scrollBehavior
                    )
                }
            }
        ) { padding ->
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            LazyColumn(
                // Phones use the full width; on tablets and in landscape the page keeps a readable width.
                modifier = Modifier
                    .fillMaxSize()
                    .wrapContentWidth()
                    .widthIn(max = MaxContentWidth),
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = 32.dp + navBottom)
            ) {
                item(key = "sec_app_lock", contentType = "settings_section") {
                    SettingsSection(
                        title = stringResource(R.string.settings_section_app_lock),
                        items = appLock,
                        iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
                        iconContainer = MaterialTheme.colorScheme.primaryContainer
                    ) { Haptics.toggle(view, it) }
                }
                item(key = "sec_activity", contentType = "settings_section") {
                    SettingsSection(
                        title = stringResource(R.string.settings_section_activity),
                        items = activity_,
                        iconTint = MaterialTheme.colorScheme.onTertiaryContainer,
                        iconContainer = MaterialTheme.colorScheme.tertiaryContainer
                    ) { Haptics.toggle(view, it) }
                }
                item(key = "sec_profiles", contentType = "settings_section") {
                    SettingsSection(
                        title = stringResource(R.string.settings_section_profiles),
                        items = profiles
                    ) { Haptics.toggle(view, it) }
                }
                item(key = "sec_backup", contentType = "settings_section") {
                    SettingsSection(
                        title = stringResource(R.string.settings_section_backup),
                        items = backup
                    ) { Haptics.toggle(view, it) }
                }
                item(key = "sec_diagnostics", contentType = "settings_section") {
                    SettingsSection(
                        title = stringResource(R.string.settings_section_diagnostics),
                        items = diagnostics,
                        iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                        iconContainer = MaterialTheme.colorScheme.surfaceContainerHighest
                    ) { Haptics.toggle(view, it) }
                }
                item(key = "sec_about", contentType = "settings_section") {
                    SettingsSection(
                        title = stringResource(R.string.settings_section_about),
                        items = about,
                        iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                        iconContainer = MaterialTheme.colorScheme.surfaceContainerHighest
                    ) { Haptics.toggle(view, it) }
                }
                // Offline privacy note + BioKey version in a calm tonal card at the foot.
                item(key = "footer", contentType = "settings_footer") {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = GroupInset, end = GroupInset, top = 20.dp, bottom = 8.dp)
                    ) {
                        Column(Modifier.padding(18.dp)) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.VerifiedUser,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 2.dp).size(20.dp.scaledWithText())
                                )
                                Text(
                                    text = stringResource(R.string.settings_footer_no_internet),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showLog) DiagnosticLogScreen(onDismiss = { showLog = false })
    if (showCheckupSheet) {
        SecurityCheckupSheet(
            state = checkupState,
            onFixEngine = {
                showCheckupSheet = false
                enableEngine()
            },
            onSetPassphrase = {
                showCheckupSheet = false
                passphraseRow?.onClick?.invoke()
            },
            onLockSettings = {
                val undo = vault.lockSettingsApp()
                BioKeyMessages.show(res.getString(R.string.settings_lock_settings_done), Icons.Rounded.Lock, actionLabel = res.getString(R.string.common_undo), onAction = undo)
            },
            onFixAlerts = {
                showCheckupSheet = false
                if (notifications.allowed) IntentNavigationHelper.openChannelSettings(context, mutedAlertChannel ?: ProtectionAlerts.CHANNEL_ID)
                else notifications.requestOrOpenSettings()
            },
            onFixShortcut = {
                showCheckupSheet = false
                IntentNavigationHelper.openAccessibilitySettings(context)
            },
            onReviewDoubleLock = {
                showCheckupSheet = false
                if (androidAppLock) IntentNavigationHelper.openAppLockSettings(context) else onNavigateBack()
            },
            onToggleDiscreet = {
                Haptics.toggle(view, true)
                vault.setDiscreetCoverEnabled(true)
            },
            onBackupNow = {
                showCheckupSheet = false
                backupActions.backUp()
            },
            onDismiss = { showCheckupSheet = false }
        )
    }
    passphrase.Dialogs()

    if (confirmCamera) {
        KeyboardSafeDialog(
            onDismissRequest = { confirmCamera = false },
            icon = { Icon(Icons.Rounded.PhotoCamera, contentDescription = null) },
            title = { PassphraseDialogTitle(stringResource(R.string.settings_keyguard_camera_confirm_title)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmCamera = false
                        Haptics.toggle(view, true)
                        // Less locked: recorded when it's maybe someone who only knows the PIN.
                        ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.KEYGUARD_CAMERA_ON)
                        vault.setKeyguardCameraAllowed(true)
                    },
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(R.string.common_turn_on)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmCamera = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.prompt_cancel))
                }
            }
        ) {
            Text(stringResource(R.string.settings_keyguard_camera_confirm_text))
        }
    }

    resortPreview?.let { preview ->
        val plan = preview.plan
        val sampleLimit = 5
        fun formatSample(items: List<String>): String {
            val shown = items.take(sampleLimit).joinToString(", ")
            val rest = items.size - sampleLimit
            return if (rest > 0) "$shown, ${res.getQuantityString(R.plurals.settings_resort_more, rest, rest)}" else shown
        }
        KeyboardSafeDialog(
            onDismissRequest = { resortPreview = null },
            icon = { Icon(Icons.Rounded.AutoFixHigh, contentDescription = null) },
            title = { PassphraseDialogTitle(stringResource(R.string.settings_resort_dialog_title)) },
            confirmButton = {
                Button(
                    onClick = {
                        fun apply() {
                            val beforeLocked = vault.getLockedPackages()
                            val offIds = vault.profilesFlow.value.filterNot { it.enabled }.mapTo(HashSet()) { it.id }
                            val delaysBefore = plan.moves.associate { (pkg, _) -> pkg to vault.getTimeoutMode(pkg).openFor }
                            fun wasLocked(pkg: String) = PasswordManager.aliasesOf(pkg).any { it in beforeLocked }
                            vault.applyProfileResort(plan)
                            for (pkg in plan.removals) {
                                if (wasLocked(pkg)) ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.LOCK_OFF, preview.labels[pkg] ?: pkg)
                            }
                            for ((pkg, targetId) in plan.moves) {
                                if (!wasLocked(pkg)) continue
                                val label = preview.labels[pkg] ?: pkg
                                if (targetId in offIds) {
                                    ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.MOVED_UNLOCKED, label)
                                } else if (vault.getTimeoutMode(pkg).openFor > (delaysBefore[pkg] ?: 0L)) {
                                    ProtectionGaps.recordIfScreenLock(
                                        context,
                                        ProtectionGaps.Change.MOVED_LONGER_DELAY,
                                        label,
                                        preview.profileNames[targetId] ?: targetId
                                    )
                                }
                            }
                            InstalledAppsCache.autoSortedVersion = -1
                            BioKeyMessages.show(
                                res.getQuantityString(R.plurals.settings_resort_done, plan.totalChanges, plan.totalChanges),
                                Icons.Rounded.CheckCircle
                            )
                        }
                        resortPreview = null
                        if (vault.unlocksAny(plan)) {
                            confirmOwner(activity, res.getString(R.string.settings_resort_confirm_prompt), action = ::apply)
                        } else {
                            apply()
                        }
                    },
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(R.string.settings_resort_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { resortPreview = null }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.prompt_cancel))
                }
            }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (plan.moves.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            pluralStringResource(R.plurals.settings_resort_moved, plan.moves.size, plan.moves.size),
                            style = MaterialTheme.typography.titleSmallEmphasized
                        )
                        Text(
                            formatSample(plan.moves.map { (pkg, id) -> "${preview.labels[pkg] ?: pkg} → ${preview.profileNames[id] ?: id}" }),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (plan.removals.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            pluralStringResource(R.plurals.settings_resort_removed, plan.removals.size, plan.removals.size),
                            style = MaterialTheme.typography.titleSmallEmphasized
                        )
                        Text(
                            formatSample(plan.removals.map { pkg -> preview.labels[pkg] ?: pkg }),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (plan.additions.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            pluralStringResource(R.plurals.settings_resort_added, plan.additions.size, plan.additions.size),
                            style = MaterialTheme.typography.titleSmallEmphasized
                        )
                        Text(
                            formatSample(plan.additions.map { (pkg, id) -> "${preview.labels[pkg] ?: pkg} → ${preview.profileNames[id] ?: id}" }),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    stringResource(R.string.settings_resort_dialog_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (showRelockSheet) {
        RelockSheet(
            title = stringResource(R.string.settings_relock_title),
            current = defaultTimeout,
            onSelect = { mode ->
                if (mode != null) {
                    if (mode.openFor > defaultTimeout.openFor) {
                        ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.DEFAULT_DELAY_LONGER, mode.name)
                    }
                    vault.setTimeoutMode(mode)
                }
                showRelockSheet = false
            },
            onDismiss = { showRelockSheet = false }
        )
    }
}

/** A titled group of settings, with an optional [footer] note under it. */
@Composable
private fun SettingsSection(
    title: String,
    items: List<SettingItem>,
    footer: String? = null,
    iconTint: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    iconContainer: Color = MaterialTheme.colorScheme.secondaryContainer,
    onToggled: (Boolean) -> Unit
) {
    SectionHeader(title)
    val context = LocalContext.current
    Group(count = items.size) { i ->
        val item = items[i]
        val checked = item.checked
        // Held: "Not until …" in place of its line, and the inactive look of a row that can't be
        // used now; still tappable, the tap saying why.
        val held = item.heldUntil != null
        val subtitle = item.heldUntil?.let { stringResource(R.string.settings_restore_held, attemptTime(context, it)) } ?: item.subtitle
        val rowTint = if (item.warning) MaterialTheme.colorScheme.onErrorContainer else iconTint
        val rowContainer = if (item.warning) MaterialTheme.colorScheme.errorContainer else iconContainer
        if (checked != null) {
            GroupRow(
                index = i,
                count = items.size,
                title = item.title,
                subtitle = subtitle,
                icon = item.icon,
                iconTint = rowTint,
                iconContainer = rowContainer,
                // A row that can't be used now looks it, not only its switch (Material's 38%).
                modifier = if (item.enabled && !held) Modifier else Modifier.alpha(0.38f),
                interaction = Modifier.toggleable(value = checked, enabled = item.enabled, role = Role.Switch) { next ->
                    if (item.hapticOnToggle(next)) onToggled(next)
                    item.onChange(next)
                }
            ) {
                BioKeySwitch(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = item.enabled && !held,
                    checkedIcon = item.checkedIcon
                )
            }
        } else {
            GroupRow(
                index = i,
                count = items.size,
                title = item.title,
                subtitle = subtitle,
                icon = item.icon,
                modifier = if (held) Modifier.alpha(0.38f) else Modifier,
                iconTint = rowTint,
                iconContainer = rowContainer,
                onClick = item.onClick,
                trailing = if (item.onClick == null) null else {
                    {
                        Icon(
                            if (item.goes == Goes.OUT) Icons.AutoMirrored.Rounded.OpenInNew else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            // Keeps up with the text beside it, as the leading icon does.
                            modifier = Modifier.size((if (item.goes == Goes.OUT) 20.dp else 24.dp).scaledWithText())
                        )
                    }
                }
            )
        }
    }
    if (footer != null) {
        Text(
            text = footer,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = GroupInset + 16.dp, end = GroupInset + 16.dp, top = 12.dp)
        )
    }
    Spacer(Modifier.height(4.dp))
}

/**
 * Predictive back: the page follows the back gesture (shrinks, rounds, shifts) and reveals the
 * home screen underneath; releasing completes it, swiping back cancels it. Only this wrapper
 * recomposes on each gesture frame; [content] is left alone and the progress is read while drawing.
 */
@Composable
private fun PredictiveBackPage(onNavigateBack: () -> Unit, animate: Boolean = true, content: @Composable () -> Unit) {
    if (!animate || !animationsEnabled()) {
        BackHandler(onBack = onNavigateBack)
        Box(Modifier.fillMaxSize()) { content() }
        return
    }
    var backProgress by remember { mutableFloatStateOf(0f) }
    var backFromLeft by remember { mutableStateOf(true) }
    PredictiveBackHandler { gesture ->
        try {
            gesture.collect { event ->
                backProgress = event.progress
                backFromLeft = event.swipeEdge == BackEventCompat.EDGE_LEFT
            }
            onNavigateBack()
        } catch (e: CancellationException) {
            backProgress = 0f
            throw e
        }
    }
    val shownProgress = animateFloatAsState(backProgress, label = "predictive_back")
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val p = shownProgress.value
                scaleX = 1f - 0.1f * p
                scaleY = 1f - 0.1f * p
                translationX = (if (backFromLeft) 1f else -1f) * size.width * 0.04f * p
                shape = if (p > 0f) RoundedCornerShape(32.dp * p) else RectangleShape
                clip = p > 0f
            }
    ) {
        content()
    }
}

/** Android Settings' own name on this phone, for the record and the message when its lock is taken off. */
private fun settingsAppLabel(context: android.content.Context): String = runCatching {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(SETTINGS_PACKAGE, 0)).toString()
}.getOrNull()?.takeIf { it.isNotBlank() } ?: "Settings"

/** Preview data for the "Re-sort built-in profiles" confirmation dialog. */
private class ResortPreview(
    val plan: SecurityVault.ProfileResortPlan,
    val labels: Map<String, String>,
    val profileNames: Map<String, String>
)

/** Environment flags read off-thread on resume and applied atomically on Main. */
private class SettingsEnvironmentSnapshot(
    val strongBiometric: Boolean,
    val shortcutAssigned: Boolean,
    val privateSpace: Boolean,
    val androidAppLock: Boolean,
    val mutedAlertChannel: String?
)

/**
 * Before Android is asked: whether a strong face or fingerprint is likely there. "Face or
 * fingerprint only" can only have been turned on with one.
 */
private fun biometricOnlyAtOpen(vault: SecurityVault): Boolean = vault.isBiometricOnly()
