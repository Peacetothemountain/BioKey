package com.android.BioKey.feature.main

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.android.BioKey.R
import com.android.BioKey.core.security.HandoffMode
import com.android.BioKey.core.security.LockAllNow
import com.android.BioKey.core.security.LockStateTracker
import com.android.BioKey.core.security.ProtectionEngine
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.feature.widget.BioKeyWidgetProvider

/**
 * Non-exported shortcut dispatcher (long-press BioKey's icon):
 * - Default / `ACTION_LOCK_ALL`: locks every app immediately ([LockAllNow]).
 * - `ACTION_LOCK_PROFILE` + `EXTRA_PROFILE_ID`: re-locks all apps in one profile immediately.
 * - `ACTION_START_HANDOFF`: starts [HandoffMode] immediately.
 *
 * Every action only tightens protection and needs no authentication.
 */
class LockAllActivity : Activity() {

    companion object {
        const val ACTION_LOCK_PROFILE = "com.android.BioKey.action.LOCK_PROFILE"
        const val ACTION_START_HANDOFF = "com.android.BioKey.action.START_HANDOFF"
        const val EXTRA_PROFILE_ID = "extra_profile_id"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            ACTION_START_HANDOFF -> {
                DynamicShortcuts.reportUsed(this, DynamicShortcuts.ID_HANDOFF)
                val vault = SecurityVault.getInstance(this)
                if (!vault.isSetupCompleted() || !ProtectionEngine.isProtecting(this)) {
                    openMain()
                } else {
                    HandoffMode.enter(this)
                    BioKeyWidgetProvider.updateAll(this)
                    Toast.makeText(this, getString(R.string.handoff_started), Toast.LENGTH_SHORT).show()
                }
            }
            ACTION_LOCK_PROFILE -> {
                val profileId = intent.getStringExtra(EXTRA_PROFILE_ID)
                if (!profileId.isNullOrBlank()) DynamicShortcuts.reportUsed(this, "${DynamicShortcuts.ID_PROFILE_PREFIX}$profileId")
                val vault = SecurityVault.getInstance(this)
                val profile = profileId?.let { id -> vault.profilesFlow.value.firstOrNull { it.id == id } }
                if (profile != null && ProtectionEngine.isProtecting(this)) {
                    if (!vault.isProtectionActive()) vault.resumeProtection()
                    LockStateTracker.lockPackages(profile.packages, "profile shortcut (${profile.name})")
                    BioKeyWidgetProvider.updateAll(this)
                    Toast.makeText(this, getString(R.string.shortcut_lock_profile_short, profile.name), Toast.LENGTH_SHORT).show()
                } else {
                    runLockAll()
                }
            }
            else -> runLockAll()
        }
        // Theme.NoDisplay: it must finish before it would be shown.
        finish()
    }

    private fun runLockAll() {
        val outcome = LockAllNow.run(this, includeOwnApp = true, reason = "Re-lock now shortcut")
        BioKeyWidgetProvider.updateAll(this)
        Toast.makeText(this, LockAllNow.message(this, outcome), Toast.LENGTH_SHORT).show()
        if (outcome == LockAllNow.Outcome.NOT_PROTECTING) openMain()
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }
}
