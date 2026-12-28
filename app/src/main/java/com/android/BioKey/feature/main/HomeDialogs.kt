package com.android.BioKey.feature.main

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PhonelinkLock
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.android.BioKey.R
import com.android.BioKey.core.data.LockTimeoutMode
import com.android.BioKey.core.data.ProfileAccent
import com.android.BioKey.core.data.ProfileAuthPolicy
import com.android.BioKey.core.data.SecurityProfile
import com.android.BioKey.core.data.openFor
import com.android.BioKey.core.security.HandoffMode
import com.android.BioKey.core.security.OwnerPassphrase
import com.android.BioKey.core.security.ProtectionGaps
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.core.security.UnlockAttempts
import com.android.BioKey.ui.navigation.IntentNavigationHelper
import com.android.BioKey.ui.security.ProtectDialogWindow
import com.android.BioKey.ui.security.rejectObscuredTouches
import com.android.BioKey.ui.theme.BioKeyMessages
import com.android.BioKey.ui.theme.scaledWithText
import com.android.BioKey.ui.theme.BioKeySheet
import com.android.BioKey.ui.theme.rememberExpandedSheetState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Which of home's sheets and dialogs is open. Each is kept as it was on its own: across a rotation
 * and the process being restarted, gone when home leaves the screen.
 */
@Stable
internal class HomeOverlays(
    showProtectionSheet: MutableState<Boolean>,
    optionsForPackage: MutableState<String?>,
    showAddApps: MutableState<Boolean>,
    showNewProfile: MutableState<Boolean>,
    newProfileForPackage: MutableState<String?>,
    showEditProfile: MutableState<Boolean>,
    showRelock: MutableState<Boolean>,
    showProfileAuth: MutableState<Boolean>,
    showProfileSchedule: MutableState<Boolean>,
    showDoubleLocked: MutableState<Boolean>,
    showActivity: MutableState<Boolean>,
    showUnlocked: MutableState<Boolean>,
    explainPackage: MutableState<String?>,
    explainJustLocked: MutableState<Boolean>
) {
    var showProtectionSheet by showProtectionSheet
    /** The app whose options are open. */
    var optionsForPackage by optionsForPackage
    var showAddApps by showAddApps
    var showNewProfile by showNewProfile
    /** After creating a profile from an app's options, put that app in it. */
    var newProfileForPackage by newProfileForPackage
    var showEditProfile by showEditProfile
    var showRelock by showRelock
    var showProfileAuth by showProfileAuth
    var showProfileSchedule by showProfileSchedule
    var showDoubleLocked by showDoubleLocked
    /** Review. */
    var showActivity by showActivity
    var showUnlocked by showUnlocked
    /** The app whose "what locking does" sheet is open ([LockExplainSheet]). */
    var explainPackage by explainPackage
    /** ... brought up by its lock being switched on, rather than opened from its options. */
    var explainJustLocked by explainJustLocked
}

@Composable
internal fun rememberHomeOverlays(): HomeOverlays {
    val showProtectionSheet = rememberSaveable { mutableStateOf(false) }
    val optionsForPackage = rememberSaveable { mutableStateOf<String?>(null) }
    val showAddApps = rememberSaveable { mutableStateOf(false) }
    val showNewProfile = rememberSaveable { mutableStateOf(false) }
    val newProfileForPackage = rememberSaveable { mutableStateOf<String?>(null) }
    val showEditProfile = rememberSaveable { mutableStateOf(false) }
    val showRelock = rememberSaveable { mutableStateOf(false) }
    val showProfileAuth = rememberSaveable { mutableStateOf(false) }
    val showProfileSchedule = rememberSaveable { mutableStateOf(false) }
    val showDoubleLocked = rememberSaveable { mutableStateOf(false) }
    val showActivity = rememberSaveable { mutableStateOf(false) }
    val showUnlocked = rememberSaveable { mutableStateOf(false) }
    val explainPackage = rememberSaveable { mutableStateOf<String?>(null) }
    val explainJustLocked = rememberSaveable { mutableStateOf(false) }
    return remember {
        HomeOverlays(
            showProtectionSheet, optionsForPackage, showAddApps, showNewProfile, newProfileForPackage,
            showEditProfile, showRelock, showProfileAuth, showProfileSchedule, showDoubleLocked,
            showActivity, showUnlocked, explainPackage, explainJustLocked
        )
    }
}

/** Home's sheets and dialogs, over the list and Settings. */
@Composable
internal fun HomeDialogs(
    overlays: HomeOverlays,
    homeViewModel: HomeViewModel,
    vault: SecurityVault,
    look: ProtectionLook,
    installedApps: List<AppItem>,
    profiles: List<SecurityProfile>,
    currentProfile: SecurityProfile?,
    defaultTimeout: LockTimeoutMode,
    lockedApps: Set<String>,
    homeScreens: Set<String>,
    unlockedNowApps: List<AppItem>,
    /** [unlockedNowApps] is what it is: the apps are loaded and their sessions read (until then it is empty either way). */
    unlockedNowKnown: Boolean,
    attempts: List<UnlockAttempts.Attempt>,
    gaps: List<ProtectionGaps.Gap>,
    labelByPackage: Map<String, String>,
    profileOf: (String) -> SecurityProfile?,
    /** The app's own lock switch. */
    isOn: (String) -> Boolean,
    isHomeScreen: (String) -> Boolean,
    /** Locked as the vault has it this moment, paused or not: for telling what a change just unlocked. */
    lockedInVault: (String) -> Boolean,
    attemptLabel: (UnlockAttempts.Attempt) -> String,
    onToggleLock: (AppItem, Boolean) -> Unit,
    onLockOne: (AppItem) -> Unit,
    onLockAll: (includeOwnApp: Boolean) -> Unit,
    onProtectionAction: () -> Unit,
    onPauseRequested: () -> Unit,
    onFilterChange: (String) -> Unit,
    /** An app's lock just switched on by the owner, other than by its switch: what locking does may be explained. */
    onLockedByHand: (String) -> Unit = {},
    lockedByAndroid: Set<String> = emptySet()
) {
    val context = LocalContext.current
    val res = LocalResources.current
    val activity = LocalActivity.current
    val reviewState by homeViewModel.review.collectAsStateWithLifecycle()

    if (overlays.showProtectionSheet) {
        val handoffActive = HandoffMode.state.collectAsStateWithLifecycle().value.active
        ProtectionSheet(
            look = look,
            onAction = {
                overlays.showProtectionSheet = false
                onProtectionAction()
            },
            onPause = {
                overlays.showProtectionSheet = false
                onPauseRequested()
            },
            onLockAll = {
                overlays.showProtectionSheet = false
                onLockAll(true)
            },
            handoffActive = handoffActive,
            onToggleHandoff = {
                overlays.showProtectionSheet = false
                if (handoffActive) {
                    HandoffMode.exit(context)
                    BioKeyMessages.show(res.getString(R.string.handoff_ended), Icons.Rounded.LockOpen)
                } else {
                    HandoffMode.enter(context, allowedPackage = null, allowedLabel = null)
                    // BioKey is locked by it too, so said over its lock, as "Re-lock now" is.
                    android.widget.Toast.makeText(context.applicationContext, R.string.handoff_started, android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            onDismiss = { overlays.showProtectionSheet = false }
        )
    }

    overlays.optionsForPackage?.let { pkg ->
        val app = installedApps.firstOrNull { it.packageName == pkg }
        if (app != null) {
            val alsoLockedByAndroid = pkg in lockedByAndroid
            var hasAndroidAppLockSettings by remember(pkg, alsoLockedByAndroid) { mutableStateOf(false) }
            LaunchedEffect(pkg, alsoLockedByAndroid) {
                hasAndroidAppLockSettings = alsoLockedByAndroid && withContext(Dispatchers.IO) {
                    IntentNavigationHelper.hasAppLockSettingsPage(context)
                }
            }
            // "Remove from …", or "No profile" among the choices: the same change, recorded and undone alike.
            fun removeFromProfile() {
                val former = profileOf(pkg)
                val wasLocked = lockedInVault(pkg)
                val delayBefore = vault.getTimeoutMode(pkg).openFor
                vault.removeAppFromProfile(pkg)
                // Out of a strict profile, it follows the default delay: maybe a longer one.
                if (wasLocked && (!lockedInVault(pkg) || vault.getTimeoutMode(pkg).openFor > delayBefore)) {
                    ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.TAKEN_OUT, app.label, former?.name.orEmpty())
                }
                overlays.optionsForPackage = null
                if (former != null) {
                    BioKeyMessages.show(
                        res.getString(R.string.home_removed_from_profile, app.label, former.name),
                        Icons.Rounded.RemoveCircleOutline,
                        actionLabel = res.getString(R.string.common_undo)
                    ) {
                        vault.moveAppToProfile(pkg, former.id, switchOn = false)
                    }
                }
            }
            AppOptionsSheet(
                app = app,
                isLocked = isOn(pkg),
                isHomeScreen = isHomeScreen(pkg),
                currentProfile = profileOf(pkg),
                profiles = profiles,
                defaultTimeout = defaultTimeout,
                onLockedChange = { onToggleLock(app, it) },
                onMoveToProfile = move@{ profileId ->
                    if (profileId == null) return@move removeFromProfile()
                    val wasLocked = lockedInVault(pkg)
                    val wasOn = isOn(pkg)
                    val delayBefore = vault.getTimeoutMode(pkg).openFor
                    vault.moveAppToProfile(pkg, profileId)
                    // Choosing a profile switched its lock on.
                    if (!wasOn) onLockedByHand(pkg)
                    when {
                        // Into a profile that's off: no longer locked.
                        wasLocked && !lockedInVault(pkg) ->
                            ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.MOVED_UNLOCKED, app.label)
                        // Into one that keeps it open longer.
                        wasLocked && vault.getTimeoutMode(pkg).openFor > delayBefore ->
                            ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.MOVED_LONGER_DELAY, app.label, vault.profileOf(pkg)?.name.orEmpty())
                    }
                },
                onRemoveFromProfile = ::removeFromProfile,
                onNewProfile = {
                    overlays.newProfileForPackage = pkg
                    overlays.optionsForPackage = null
                    overlays.showNewProfile = true
                },
                onExplain = {
                    overlays.explainJustLocked = false
                    overlays.explainPackage = pkg
                },
                alsoLockedByAndroid = alsoLockedByAndroid,
                onOpenAndroidAppLock = if (hasAndroidAppLockSettings) {
                    { IntentNavigationHelper.openAppLockSettings(context) }
                } else null,
                onDismiss = { overlays.optionsForPackage = null }
            )
        }
    }

    val review = reviewState
    if (overlays.showActivity && review != null && (attempts.isNotEmpty() || gaps.isNotEmpty())) {
        // Only what the dialog shows counts as seen, not something that arrives while it's open.
        val shownUpTo = maxOf(attempts.maxOfOrNull { it.seq } ?: 0L, gaps.maxOfOrNull { it.seq } ?: 0L)
        // Reviewed: the notification has done its job (merely opening BioKey doesn't count). Not when
        // the owner isn't proven ([SecurityEngine.ownerProven]): someone who only knows the PIN, or
        // whose face or fingerprint was only just added, mustn't be able to quiet it.
        val openedAt = remember { shownUpTo }
        LaunchedEffect(shownUpTo) { homeViewModel.reviewShowing(shownUpTo, openedAt) }
        // What it shows by then, not when the wait began; and only while BioKey is on screen.
        val latestShown by rememberUpdatedState(shownUpTo)
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(review.heldUntil, lifecycle) {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                homeViewModel.recheckWhenHoldEnds(review.heldUntil) { latestShown }
            }
        }
        SecurityActivityDialog(
            attempts = attempts,
            gaps = gaps,
            labelOf = attemptLabel,
            heldUntil = review.heldUntil,
            heldByReset = review.heldByReset,
            openedWithScreenLock = !review.ownerProven && review.heldUntil == null,
            onMarkReviewed = if (!review.ownerProven && review.heldUntil == null) {
                {
                    confirmOwner(activity, res.getString(R.string.home_confirm_mark_reviewed), silencesRecords = true) {
                        overlays.showActivity = false
                        homeViewModel.markReviewed(shownUpTo)
                    }
                }
            } else null,
            onClear = {
                // The record of who tried: a face or fingerprint to clear it, not just the screen lock.
                confirmOwner(activity, res.getString(R.string.home_confirm_clear_activity), silencesRecords = true) {
                    overlays.showActivity = false
                    homeViewModel.clearReviewed(shownUpTo)
                }
            },
            onDismiss = { overlays.showActivity = false; homeViewModel.closeReview() }
        )
    }

    if (overlays.showUnlocked) {
        // Nothing to show, and that is known: closed for good, not left to come back by itself the
        // next time an app is unlocked. Its list emptied under it (the last app locked from it, its
        // last session run out), or it was brought back with BioKey's screen (made again after a
        // font size change, or after Android ended BioKey) to sessions that have ended since. Not
        // while the list is only empty for not being read yet, as it is when the screen is first made.
        val none = unlockedNowApps.isEmpty()
        LaunchedEffect(none, unlockedNowKnown) {
            if (none && unlockedNowKnown) overlays.showUnlocked = false
        }
        if (!none) {
            UnlockedAppsDialog(
                apps = unlockedNowApps,
                timeoutOf = vault::getTimeoutMode,
                onLock = onLockOne,
                onLockAll = {
                    overlays.showUnlocked = false
                    onLockAll(false)
                },
                onDismiss = { overlays.showUnlocked = false }
            )
        }
    }

    if (overlays.showNewProfile) {
        var chosenAccent = ProfileAccent.DEFAULT
        ProfileDetailsDialog(
            existing = null,
            onDismiss = { overlays.showNewProfile = false; overlays.newProfileForPackage = null },
            onAccentSave = { chosenAccent = it },
            onSave = { name, iconKey ->
                val created = vault.createProfile(name, iconKey, accent = chosenAccent)
                overlays.showNewProfile = false
                onFilterChange(created.id)
                val forPkg = overlays.newProfileForPackage
                overlays.newProfileForPackage = null
                if (forPkg != null) {
                    val wasLocked = lockedInVault(forPkg)
                    val delayBefore = vault.getTimeoutMode(forPkg).openFor
                    vault.moveAppToProfile(forPkg, created.id)
                    // A new profile follows the default delay: maybe longer than the app had.
                    if (wasLocked && vault.getTimeoutMode(forPkg).openFor > delayBefore) {
                        ProtectionGaps.recordIfScreenLock(
                            context, ProtectionGaps.Change.MOVED_LONGER_DELAY, labelByPackage[forPkg] ?: forPkg, created.name
                        )
                    }
                } else {
                    overlays.showAddApps = true
                }
            },
            onDelete = null
        )
    }

    if (overlays.showEditProfile && currentProfile != null) {
        var chosenAccent = currentProfile.accent
        ProfileDetailsDialog(
            existing = currentProfile,
            onDismiss = { overlays.showEditProfile = false },
            onAccentSave = { chosenAccent = it },
            onSave = { name, iconKey ->
                vault.updateProfileDetails(currentProfile.id, name = name, iconKey = iconKey, accent = chosenAccent)
                overlays.showEditProfile = false
            },
            onDelete = {
                val name = currentProfile.name
                // An empty profile had no apps to stop locking: nothing is said about any.
                val said = if (currentProfile.packages.isEmpty()) R.string.home_profile_deleted_empty else R.string.home_profile_deleted
                val deleted = vault.deleteProfile(currentProfile.id)
                if (deleted != null) ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.PROFILE_DELETED, name)
                overlays.showEditProfile = false
                onFilterChange(FILTER_ALL)
                if (deleted != null) {
                    BioKeyMessages.show(res.getString(said, name), Icons.Rounded.Delete, actionLabel = res.getString(R.string.common_undo)) {
                        vault.restoreDeletedProfile(deleted)
                    }
                }
            }
        )
    }

    if (overlays.showRelock && currentProfile != null) {
        RelockSheet(
            title = stringResource(R.string.home_relock_title, currentProfile.name),
            current = currentProfile.timeoutMode,
            onSelect = { mode ->
                val before = currentProfile.timeoutMode ?: defaultTimeout
                if ((mode ?: defaultTimeout).openFor > before.openFor) {
                    ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.PROFILE_DELAY_LONGER, currentProfile.name)
                }
                vault.setProfileTimeout(currentProfile.id, mode)
                overlays.showRelock = false
            },
            onDismiss = { overlays.showRelock = false },
            settingsDefault = defaultTimeout
        )
    }

    if (overlays.showProfileAuth && currentProfile != null) {
        val passphraseSet by OwnerPassphrase.isSetFlow.collectAsStateWithLifecycle()
        ProfileAuthSheet(
            profileName = currentProfile.name,
            current = currentProfile.authPolicy,
            passphraseSet = passphraseSet,
            onSelect = { policy ->
                fun rank(p: ProfileAuthPolicy?): Int = when (p) {
                    ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE -> 3
                    ProfileAuthPolicy.BIOMETRIC_ONLY -> 2
                    null -> if (vault.isBiometricOnly()) 2 else 1
                    ProfileAuthPolicy.BIOMETRIC_OR_CREDENTIAL -> 1
                }
                overlays.showProfileAuth = false
                if (rank(policy) < rank(currentProfile.authPolicy)) {
                    // As switching "Face or fingerprint only" off in Settings does: a face or fingerprint first.
                    confirmOwner(activity, res.getString(R.string.profile_auth_confirm_weaker)) {
                        ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.PROFILE_AUTH_WEAKENED, currentProfile.name)
                        vault.setProfileAuthPolicy(currentProfile.id, policy)
                    }
                } else {
                    vault.setProfileAuthPolicy(currentProfile.id, policy)
                }
            },
            onDismiss = { overlays.showProfileAuth = false }
        )
    }

    if (overlays.showProfileSchedule && currentProfile != null) {
        ProfileScheduleSheet(
            profileName = currentProfile.name,
            current = currentProfile.schedule,
            onSave = { schedule ->
                if (schedule != currentProfile.schedule) {
                    ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.PROFILE_SCHEDULE_CHANGED, currentProfile.name)
                }
                vault.setProfileSchedule(currentProfile.id, schedule)
                overlays.showProfileSchedule = false
            },
            onDismiss = { overlays.showProfileSchedule = false }
        )
    }

    if (overlays.showDoubleLocked) {
        val overlapApps = remember(installedApps, lockedApps, lockedByAndroid) {
            installedApps.filter { it.packageName in lockedApps && it.packageName in lockedByAndroid }
        }
        var hasAppLockSettings by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            hasAppLockSettings = withContext(Dispatchers.IO) { IntentNavigationHelper.hasAppLockSettingsPage(context) }
        }
        LaunchedEffect(overlapApps.isEmpty()) {
            if (overlapApps.isEmpty()) overlays.showDoubleLocked = false
        }
        if (overlapApps.isNotEmpty()) {
            DoubleLockedAppsSheet(
                apps = overlapApps,
                onKeepAndroidOnly = { app ->
                    onToggleLock(app, false)
                },
                onOpenAndroidAppLock = if (hasAppLockSettings) {
                    { IntentNavigationHelper.openAppLockSettings(context) }
                } else null,
                onDismiss = { overlays.showDoubleLocked = false }
            )
        }
    }

    if (overlays.showAddApps && currentProfile != null) {
        AddAppsScreen(
            profile = currentProfile,
            installedApps = installedApps,
            profiles = profiles,
            profileOfApp = profileOf,
            lockedApps = lockedApps,
            homeScreens = homeScreens,
            onAdd = { packages ->
                val wereLocked = packages.filter(lockedInVault)
                val delaysBefore = wereLocked.associateWith { vault.getTimeoutMode(it).openFor }
                vault.addAppsToProfile(currentProfile.id, packages)
                // Into a profile that keeps them open longer.
                val looser = wereLocked.filter { lockedInVault(it) && vault.getTimeoutMode(it).openFor > (delaysBefore[it] ?: 0L) }
                looser.forEach { pkg ->
                    ProtectionGaps.recordIfScreenLock(
                        context, ProtectionGaps.Change.MOVED_LONGER_DELAY, labelByPackage[pkg] ?: pkg, currentProfile.name
                    )
                }
                // Into a profile that's off: those that were locked aren't any more.
                val unlocked = wereLocked.filterNot(lockedInVault)
                if (unlocked.isNotEmpty()) {
                    if (unlocked.size == 1) {
                        val label = labelByPackage[unlocked.single()] ?: unlocked.single()
                        ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.ADDED_TO_OFF_PROFILE, label, currentProfile.name)
                    } else {
                        ProtectionGaps.recordIfScreenLock(context, ProtectionGaps.Change.ADDED_MANY_TO_OFF_PROFILE, unlocked.size.toString(), currentProfile.name)
                    }
                }
                overlays.showAddApps = false
            },
            onDismiss = { overlays.showAddApps = false }
        )
    }

    // Opened from an app's options, which have gone by then: one sheet at a time.
    overlays.explainPackage?.let { pkg ->
        val app = installedApps.firstOrNull { it.packageName == pkg }
        // Opened from an app's options: closing it (Got it, Back, a tap outside) goes back to
        // them. Shown on locking an app, it goes back to home.
        val close = {
            val backToOptions = !overlays.explainJustLocked
            overlays.explainPackage = null
            if (backToOptions) overlays.optionsForPackage = pkg
        }
        var explanation by remember(pkg) { mutableStateOf<LockExplainer.Explanation?>(null) }
        LaunchedEffect(pkg, app != null) {
            // Gone meanwhile (uninstalled): nothing to say.
            if (app == null) return@LaunchedEffect close()
            // Worked out first (Android's services, the package manager), then shown as it stays.
            explanation = withContext(Dispatchers.IO) { LockExplainer.explain(context, app, installedApps) }
            if (overlays.explainJustLocked) LockExplainer.markExplained(context, pkg)
        }
        val shown = explanation
        if (app != null && shown != null) {
            LockExplainSheet(
                app = app,
                explanation = shown,
                justLocked = overlays.explainJustLocked,
                onDontShowAgain = {
                    LockExplainer.switchOff(context)
                    close()
                },
                onDismiss = close
            )
        }
    }
}

/** Protection details and the one action that matters, opened from the header tile. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProtectionSheet(
    look: ProtectionLook,
    onAction: () -> Unit,
    onPause: () -> Unit,
    onLockAll: () -> Unit,
    handoffActive: Boolean = false,
    onToggleHandoff: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    // Open in full: it's short, and in a short window (landscape) half-open would hide its action.
    val sheetState = rememberExpandedSheetState()
    BioKeySheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        ProtectDialogWindow()
        ProtectionSheetContent(
            look = look,
            onAction = onAction,
            onPause = onPause,
            onLockAll = onLockAll,
            modifier = Modifier.verticalScroll(rememberScrollState()),
            handoffActive = handoffActive,
            onToggleHandoff = onToggleHandoff
        )
    }
}

/** The status sheet's contents: what protection is doing, and its actions. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ProtectionSheetContent(
    look: ProtectionLook,
    onAction: () -> Unit,
    onPause: () -> Unit,
    onLockAll: () -> Unit,
    modifier: Modifier = Modifier,
    handoffActive: Boolean = false,
    onToggleHandoff: (() -> Unit)? = null
) {
    val badgeShape = if (look.action == null) MaterialShapes.Cookie9Sided.toShape() else RoundedCornerShape(22.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .rejectObscuredTouches()
            .padding(horizontal = 28.dp)
            .padding(bottom = 28.dp)
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .background(look.container, badgeShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(look.icon, contentDescription = null, tint = look.content, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(16.dp))
        // At the start, as every sheet's title is.
        Text(
            look.title,
            style = MaterialTheme.typography.headlineSmallEmphasized,
            modifier = Modifier.semantics { heading() }
        )
        Spacer(Modifier.height(8.dp))
        // The summary; anything more (compatibility mode, apps not covered) as a short list under it.
        val lines = look.body.lines()
        Text(
            lines.first(),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (lines.size > 1) {
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                // One step up from the sheet, as its groups of rows are.
                color = com.android.BioKey.ui.theme.groupColor,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    lines.drop(1).forEach { line ->
                        Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        if (look.action != null) {
            Button(onClick = onAction, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(look.action) }
        } else {
            // Before handing the phone over, say: every locked app asks again, without waiting
            // for the phone to lock.
            Button(onClick = onLockAll, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.shortcut_lock_all_long))
            }
            if (onToggleHandoff != null) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onToggleHandoff, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Icon(Icons.Rounded.PhonelinkLock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (handoffActive) R.string.handoff_end else R.string.handoff_start_all))
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onPause, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Icon(Icons.Rounded.PauseCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.home_pause_protection))
            }
        }
    }
}
