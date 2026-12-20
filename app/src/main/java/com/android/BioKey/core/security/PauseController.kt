package com.android.BioKey.core.security

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Timed-pause bookkeeping and monotonic expiry scheduling extracted from [SecurityVault].
 */
internal class PauseController(private val scope: CoroutineScope, private val onExpired: () -> Unit) {

    companion object {
        /** A timed pause restored after a reboot never runs longer than this (wall clock can lie). */
        const val MAX_RESTORED_PAUSE_MS = 60 * 60_000L
        const val MIN_PAUSE_MS = 1_000L
        const val MAX_PAUSE_MS = 24 * 60 * 60_000L

        /**
         * How much of a stored timed pause is left. Within the same boot the monotonic end is exact.
         * After a reboot only the wall clock is left, which can lie (set back while paused), so the
         * pause never runs longer than it was chosen for, nor [MAX_RESTORED_PAUSE_MS].
         */
        fun restoredPauseLeft(
            pausedWall: Long,
            storedDuration: Long,
            storedElapsedEnd: Long,
            storedBoot: Int,
            currentBoot: Int,
            nowWall: Long = System.currentTimeMillis(),
            nowElapsed: Long = SystemClock.elapsedRealtime()
        ): Long {
            val chosen = storedDuration.takeIf { it > 0L } ?: MAX_RESTORED_PAUSE_MS
            if (currentBoot >= 0 && storedElapsedEnd > 0L && storedBoot == currentBoot) {
                return minOf(storedElapsedEnd - nowElapsed, chosen).coerceAtLeast(0L)
            }
            return minOf(pausedWall - nowWall, chosen, MAX_RESTORED_PAUSE_MS).coerceAtLeast(0L)
        }
    }

    private var expiryJob: Job? = null

    fun schedule(durationMillis: Long) {
        expiryJob?.cancel()
        expiryJob = if (durationMillis <= 0L) null else scope.launch {
            delay(durationMillis)
            onExpired()
        }
    }

    fun cancel() {
        expiryJob?.cancel()
        expiryJob = null
    }
}
