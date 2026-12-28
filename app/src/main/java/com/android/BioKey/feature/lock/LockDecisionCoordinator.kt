package com.android.BioKey.feature.lock

import android.content.Context
import com.android.BioKey.core.data.LockTimeoutMode
import com.android.BioKey.core.data.PasswordManager
import com.android.BioKey.core.security.HandoffMode
import com.android.BioKey.core.security.LockStateTracker
import com.android.BioKey.core.security.SecurityVault

/**
 * Shared lock-decision and scheduling logic used by both enforcement engines
 * ([BioKeyAccessibilityService] and [UsageWatchService]) so vault locks, offline profile
 * schedules, hand-off lockdown mode, and dark-mode phone-lock backoff stay in lockstep.
 */
internal object LockDecisionCoordinator {

    /** With no cover up to check, how long a lock screen has to come up before failing closed. */
    const val LOCK_SCREEN_CHECK_MS = 1_000L

    /** Initial delay between phone-lock checks while sessions survive a screen-off. */
    const val PHONE_LOCK_CHECK_MS = 2_000L

    /** Upper bound between phone-lock checks once Smart Lock is confirmed holding the phone unlocked. */
    const val PHONE_LOCK_CHECK_MAX_MS = 15_000L

    /** Whether enforcement should actively lock apps right now (vault protection active or hand-off on). */
    fun isProtectionEffective(vault: SecurityVault): Boolean =
        HandoffMode.isActive || vault.isProtectionActive()

    /**
     * Whether [pkg] should currently be locked by either active [HandoffMode] (which keeps only
     * its pinned [HandoffMode.allowedPackage] open while locking every other non-system app) or
     * the vault (including active profile schedules).
     */
    fun isEffectivelyLocked(
        context: Context,
        vault: SecurityVault,
        pkg: String,
        isLauncher: Boolean = false
    ): Boolean {
        if (pkg.isBlank() || pkg == context.packageName) return false
        if (HandoffMode.isActive) {
            val allowed = HandoffMode.allowedPackage
            if (allowed != null && pkg in PasswordManager.aliasesOf(allowed)) return false
            if (!isLauncher && !ForegroundRules.isSystemOverlay(context, pkg) && pkg !in ForegroundRules.inputMethods(context)) {
                return true
            }
        }
        return vault.isAppLocked(pkg)
    }

    /** Re-lock delay in force for [pkg]: hand-off mode always locks immediately. */
    fun timeoutMode(vault: SecurityVault, ownPackage: String, pkg: String): LockTimeoutMode =
        if (HandoffMode.locksPackage(pkg, ownPackage)) LockTimeoutMode.IMMEDIATE else vault.getTimeoutMode(pkg)

    /** Whether protection has at least one app to watch (either vault locks or active hand-off). */
    fun hasAnythingToProtect(vault: SecurityVault): Boolean =
        HandoffMode.isActive || (vault.isProtectionActive() && vault.getLockedPackages().isNotEmpty())

    /**
     * A locked app that isn't unlocked and should be covered right now. [ignoreAbandoned]: the
     * user just tapped it, so a lock screen they left a moment ago doesn't count.
     */
    fun needsCover(
        context: Context,
        vault: SecurityVault,
        pkg: String,
        isLauncher: Boolean = false,
        ignoreAbandoned: Boolean = false
    ): Boolean =
        isEffectivelyLocked(context, vault, pkg, isLauncher) &&
            !LockStateTracker.isAppUnlocked(pkg, timeoutMode(vault, context.packageName, pkg)) &&
            (ignoreAbandoned || !LockStateTracker.isRecentlyAbandoned(pkg)) &&
            !(LockScreenActivity.isLockScreenResumed && LockScreenActivity.activeLockedTarget == pkg)

    /**
     * Exponential backoff state for checking whether the phone has locked while the screen is off
     * and sessions are held under Smart Lock / lock delay.
     */
    class PhoneLockBackoff {
        var currentDelayMs: Long = PHONE_LOCK_CHECK_MS
            private set

        fun reset(): Long {
            currentDelayMs = PHONE_LOCK_CHECK_MS
            return currentDelayMs
        }

        fun nextDelay(trustedKeyguardSeen: Boolean): Long {
            if (trustedKeyguardSeen) {
                currentDelayMs = (currentDelayMs * 2).coerceAtMost(PHONE_LOCK_CHECK_MAX_MS)
            }
            return currentDelayMs
        }
    }

    /**
     * Conservative adaptive polling cadence for Compatibility Mode ([UsageWatchService]).
     *
     * Runs at [BASE_POLL_MS] (150 ms) during active transitions, then gently eases to [STEADY_MID_MS]
     * (300 ms) and [STEADY_MAX_MS] (500 ms) during sustained quiet single-app foreground stretches
     * (e.g. reading or video playback), snapping immediately back to [BASE_POLL_MS] on any activity
     * transition, screen event, or vault change. Never eased on the home screen, where the next app
     * is opened from: a locked one would show for that much longer before its cover.
     */
    class AdaptivePollCadence {
        companion object {
            const val BASE_POLL_MS = 150L
            const val STEADY_MID_MS = 300L
            const val STEADY_MAX_MS = 500L
            const val IDLE_POLL_MS = 1_000L
            const val STEP_1_POLLS = 8
            const val STEP_2_POLLS = 20
        }

        private var steadyQuietPolls = 0

        fun reset() {
            steadyQuietPolls = 0
        }

        fun nextDelay(
            hasActivityNews: Boolean,
            engineQuiet: Boolean,
            idle: Boolean,
            pausedUntilWall: Long,
            homeInFront: Boolean = false,
            nowWall: Long = System.currentTimeMillis()
        ): Long {
            if (idle && !HandoffMode.isActive) {
                steadyQuietPolls = 0
                return if (pausedUntilWall > 0L) {
                    (pausedUntilWall - nowWall).coerceIn(BASE_POLL_MS, IDLE_POLL_MS)
                } else {
                    IDLE_POLL_MS
                }
            }
            if (hasActivityNews || !engineQuiet || homeInFront) {
                steadyQuietPolls = 0
                return BASE_POLL_MS
            }
            steadyQuietPolls++
            return when {
                steadyQuietPolls >= STEP_2_POLLS -> STEADY_MAX_MS
                steadyQuietPolls >= STEP_1_POLLS -> STEADY_MID_MS
                else -> BASE_POLL_MS
            }
        }
    }
}
