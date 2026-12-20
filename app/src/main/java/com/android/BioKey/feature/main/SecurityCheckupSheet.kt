package com.android.BioKey.feature.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhonelinkLock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.android.BioKey.R
import com.android.BioKey.core.security.ProtectionEngine
import com.android.BioKey.ui.security.ProtectDialogWindow
import com.android.BioKey.ui.security.rejectObscuredTouches
import com.android.BioKey.ui.theme.BioKeySheet
import com.android.BioKey.ui.theme.Group
import com.android.BioKey.ui.theme.GroupRow
import com.android.BioKey.ui.theme.rememberExpandedSheetState

/** Input snapshot driving the Settings Security Checkup sheet and its summary count. */
internal data class SecurityCheckupState(
    val mode: ProtectionEngine.Mode,
    val strongBiometric: Boolean,
    val biometricOnly: Boolean,
    val passphraseSet: Boolean,
    val settingsAppLocked: Boolean,
    val alertsAllowed: Boolean,
    val mutedAlertChannel: String?,
    val shortcutAssigned: Boolean,
    val doubleLockedCount: Int,
    val discreetCover: Boolean,
    val lastBackupAt: Long,
    val changedSinceBackup: Boolean
) {
    /** Number of actionable posture items that merit user attention. */
    val attentionCount: Int
        get() {
            var count = 0
            if (!ProtectionEngine.isProtecting(mode)) count++
            if (strongBiometric && biometricOnly && !passphraseSet) count++
            if (strongBiometric && biometricOnly && !settingsAppLocked) count++
            if (!alertsAllowed || mutedAlertChannel != null) count++
            if (mode == ProtectionEngine.Mode.ACCESSIBILITY && shortcutAssigned) count++
            if (doubleLockedCount > 0) count++
            if (lastBackupAt == 0L || changedSinceBackup) count++
            return count
        }
}

private data class CheckupRow(
    val icon: ImageVector,
    val title: String,
    val subtitle: String,
    val ok: Boolean,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null
)

/** Full security posture checklist opened from Settings. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SecurityCheckupSheet(
    state: SecurityCheckupState,
    onFixEngine: () -> Unit,
    onSetPassphrase: () -> Unit,
    onLockSettings: () -> Unit,
    onFixAlerts: () -> Unit,
    onFixShortcut: () -> Unit,
    onReviewDoubleLock: () -> Unit,
    onToggleDiscreet: () -> Unit,
    onBackupNow: () -> Unit,
    onDismiss: () -> Unit
) {
    val rows = buildCheckupRows(
        state = state,
        onFixEngine = onFixEngine,
        onSetPassphrase = onSetPassphrase,
        onLockSettings = onLockSettings,
        onFixAlerts = onFixAlerts,
        onFixShortcut = onFixShortcut,
        onReviewDoubleLock = onReviewDoubleLock,
        onToggleDiscreet = onToggleDiscreet,
        onBackupNow = onBackupNow
    )
    BioKeySheet(onDismissRequest = onDismiss, sheetState = rememberExpandedSheetState()) {
        ProtectDialogWindow()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .rejectObscuredTouches()
                .padding(bottom = 28.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 28.dp, end = 20.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.settings_checkup_title),
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                        modifier = Modifier.semantics { heading() }
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (state.attentionCount == 0) stringResource(R.string.settings_checkup_summary_all_good)
                        else pluralStringResource(R.plurals.settings_checkup_summary_attention, state.attentionCount, state.attentionCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.attentionCount == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Group(count = rows.size) { i ->
                val row = rows[i]
                val tint = if (row.ok) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
                val container = if (row.ok) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
                GroupRow(
                    index = i,
                    count = rows.size,
                    title = row.title,
                    subtitle = row.subtitle,
                    icon = row.icon,
                    iconTint = tint,
                    iconContainer = container,
                    onClick = row.onAction
                ) {
                    if (row.actionLabel != null && row.onAction != null) {
                        FilledTonalButton(
                            onClick = row.onAction,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(row.actionLabel)
                        }
                    } else {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun buildCheckupRows(
    state: SecurityCheckupState,
    onFixEngine: () -> Unit,
    onSetPassphrase: () -> Unit,
    onLockSettings: () -> Unit,
    onFixAlerts: () -> Unit,
    onFixShortcut: () -> Unit,
    onReviewDoubleLock: () -> Unit,
    onToggleDiscreet: () -> Unit,
    onBackupNow: () -> Unit
): List<CheckupRow> = buildList {
    val fix = stringResource(R.string.checkup_fix)
    val review = stringResource(R.string.checkup_review)
    val protecting = ProtectionEngine.isProtecting(state.mode)
    add(
        CheckupRow(
            icon = Icons.Rounded.Shield,
            title = stringResource(R.string.checkup_engine_title),
            subtitle = when (state.mode) {
                ProtectionEngine.Mode.ACCESSIBILITY -> stringResource(R.string.checkup_engine_a11y)
                ProtectionEngine.Mode.COMPATIBILITY -> stringResource(R.string.checkup_engine_compat)
                else -> stringResource(R.string.checkup_engine_off)
            },
            ok = protecting,
            actionLabel = if (protecting) null else fix,
            onAction = if (protecting) null else onFixEngine
        )
    )
    if (state.strongBiometric) {
        val bioOk = !state.biometricOnly || state.passphraseSet
        add(
            CheckupRow(
                icon = Icons.Rounded.Fingerprint,
                title = stringResource(R.string.checkup_biometric_title),
                subtitle = when {
                    state.biometricOnly && state.passphraseSet -> stringResource(R.string.checkup_biometric_on_passphrase)
                    state.biometricOnly -> stringResource(R.string.checkup_biometric_on_no_passphrase)
                    else -> stringResource(R.string.checkup_biometric_off)
                },
                ok = bioOk,
                actionLabel = if (!bioOk) fix else null,
                onAction = if (!bioOk) onSetPassphrase else null
            )
        )
        if (state.biometricOnly) {
            add(
                CheckupRow(
                    icon = Icons.Rounded.Lock,
                    title = stringResource(R.string.checkup_settings_lock_title),
                    subtitle = stringResource(if (state.settingsAppLocked) R.string.checkup_settings_lock_on else R.string.checkup_settings_lock_off),
                    ok = state.settingsAppLocked,
                    actionLabel = if (state.settingsAppLocked) null else fix,
                    onAction = if (state.settingsAppLocked) null else onLockSettings
                )
            )
        }
    }
    val alertsOk = state.alertsAllowed && state.mutedAlertChannel == null
    add(
        CheckupRow(
            icon = Icons.Rounded.Notifications,
            title = stringResource(R.string.checkup_alerts_title),
            subtitle = stringResource(if (alertsOk) R.string.checkup_alerts_on else R.string.checkup_alerts_off),
            ok = alertsOk,
            actionLabel = if (alertsOk) null else fix,
            onAction = if (alertsOk) null else onFixAlerts
        )
    )
    if (state.mode == ProtectionEngine.Mode.ACCESSIBILITY) {
        val shortcutOk = !state.shortcutAssigned
        add(
            CheckupRow(
                icon = Icons.Rounded.Warning,
                title = stringResource(R.string.checkup_shortcut_title),
                subtitle = stringResource(if (shortcutOk) R.string.checkup_shortcut_clear else R.string.checkup_shortcut_warn),
                ok = shortcutOk,
                actionLabel = if (shortcutOk) null else fix,
                onAction = if (shortcutOk) null else onFixShortcut
            )
        )
    }
    val doubleLockOk = state.doubleLockedCount == 0
    add(
        CheckupRow(
            icon = Icons.Rounded.PhonelinkLock,
            title = stringResource(R.string.checkup_double_lock_title),
            subtitle = if (doubleLockOk) stringResource(R.string.checkup_double_lock_clear)
            else pluralStringResource(R.plurals.checkup_double_lock_count, state.doubleLockedCount, state.doubleLockedCount),
            ok = doubleLockOk,
            actionLabel = if (doubleLockOk) null else review,
            onAction = if (doubleLockOk) null else onReviewDoubleLock
        )
    )
    add(
        CheckupRow(
            icon = Icons.Rounded.VisibilityOff,
            title = stringResource(R.string.checkup_discreet_title),
            subtitle = stringResource(if (state.discreetCover) R.string.checkup_discreet_on else R.string.checkup_discreet_off),
            ok = true,
            actionLabel = if (state.discreetCover) null else stringResource(R.string.common_turn_on),
            onAction = if (state.discreetCover) null else onToggleDiscreet
        )
    )
    val backupOk = state.lastBackupAt > 0L && !state.changedSinceBackup
    add(
        CheckupRow(
            icon = Icons.Rounded.Archive,
            title = stringResource(R.string.checkup_backup_title),
            subtitle = when {
                state.lastBackupAt == 0L -> stringResource(R.string.checkup_backup_never)
                state.changedSinceBackup -> stringResource(R.string.checkup_backup_stale)
                else -> stringResource(R.string.checkup_backup_fresh)
            },
            ok = backupOk,
            actionLabel = if (backupOk) null else fix,
            onAction = if (backupOk) null else onBackupNow
        )
    )
}
