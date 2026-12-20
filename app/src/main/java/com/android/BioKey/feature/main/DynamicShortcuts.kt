package com.android.BioKey.feature.main

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import com.android.BioKey.R
import com.android.BioKey.core.bestEffort
import com.android.BioKey.core.data.SecurityProfile
import com.android.BioKey.core.security.SecurityVault

/**
 * Publishes dynamic launcher shortcuts (long-press BioKey's icon) alongside the static
 * "Re-lock now" shortcut:
 * - "Hand-off mode" (immediately locks all other apps without needing auth)
 * - Top active profiles with locked apps ("Lock Finance", "Lock Work", ...) to re-lock one
 *   profile's sessions in a single tap.
 *
 * Every shortcut routes to the non-exported [LockAllActivity] and only tightens protection.
 */
object DynamicShortcuts {

    private const val MAX_PROFILE_SHORTCUTS = 2
    internal const val ID_HANDOFF = "biokey_handoff"
    internal const val ID_PROFILE_PREFIX = "biokey_lock_profile_"

    fun reportUsed(context: Context, shortcutId: String) {
        bestEffort { context.getSystemService(ShortcutManager::class.java)?.reportShortcutUsed(shortcutId) }
    }

    fun sync(context: Context) {
        bestEffort {
            val app = context.applicationContext
            val mgr = app.getSystemService(ShortcutManager::class.java) ?: return
            val vault = SecurityVault.getInstance(app)
            if (!vault.isSetupCompleted()) {
                mgr.removeAllDynamicShortcuts()
                return
            }
            val shortcuts = buildShortcuts(app, vault.profilesFlow.value, vault.lockedAppsFlow.value)
            mgr.dynamicShortcuts = shortcuts.take(mgr.maxShortcutCountPerActivity.coerceAtLeast(1) - 1)
        }
    }

    internal fun buildShortcuts(
        context: Context,
        profiles: List<SecurityProfile>,
        lockedApps: Set<String>
    ): List<ShortcutInfo> {
        val list = mutableListOf<ShortcutInfo>()
        list += ShortcutInfo.Builder(context, ID_HANDOFF)
            .setShortLabel(context.getString(R.string.shortcut_handoff_short))
            .setLongLabel(context.getString(R.string.shortcut_handoff_long))
            .setIcon(Icon.createWithResource(context, R.drawable.ic_shortcut_lock_all))
            .setIntent(
                Intent(LockAllActivity.ACTION_START_HANDOFF)
                    .setClass(context, LockAllActivity::class.java)
            )
            .build()

        val activeProfiles = profiles
            .filter { p -> p.enabled && p.packages.any { it in lockedApps } }
            .take(MAX_PROFILE_SHORTCUTS)
        for (profile in activeProfiles) {
            list += ShortcutInfo.Builder(context, "$ID_PROFILE_PREFIX${profile.id}")
                .setShortLabel(context.getString(R.string.shortcut_lock_profile_short, profile.name))
                .setLongLabel(context.getString(R.string.shortcut_lock_profile_long, profile.name))
                .setIcon(Icon.createWithResource(context, R.drawable.ic_shortcut_lock_all))
                .setIntent(
                    Intent(LockAllActivity.ACTION_LOCK_PROFILE)
                        .setClass(context, LockAllActivity::class.java)
                        .putExtra(LockAllActivity.EXTRA_PROFILE_ID, profile.id)
                )
                .build()
        }
        return list
    }
}
