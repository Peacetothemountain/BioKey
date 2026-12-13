package com.android.BioKey.core

import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Lightweight daemon executors whose threads automatically exit after [IDLE_SECONDS] seconds
 * of inactivity (`allowCoreThreadTimeOut = true`), preserving strict FIFO ordering per lane
 * while keeping BioKey's long-lived background process near zero idle thread overhead.
 */
object BioKeyExecutors {
    private const val IDLE_SECONDS = 30L

    /**
     * A single-threaded FIFO lane whose worker thread exits after [IDLE_SECONDS] of idle time
     * and respawns transparently on the next submitted task.
     */
    fun singleLane(name: String): ExecutorService = ThreadPoolExecutor(
        1,
        1,
        IDLE_SECONDS,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
        { r -> Thread(r, name).apply { isDaemon = true } }
    ).apply { allowCoreThreadTimeOut(true) }

    /**
     * Shared sequential lane for infrequent passphrase verification (PBKDF2-HMAC-SHA512) across
     * lock screen, main screen, and owner confirmation — all serialized on OwnerPassphrase.lock anyway.
     */
    val passphrase: ExecutorService = singleLane("biokey-passphrase")

    /**
     * Shared sequential lane for infrequent background housekeeping (boot check, tile lookups,
     * reinstall memory, new-app suggestions, and phone-unlock housekeeping).
     */
    val housekeeping: ExecutorService = singleLane("biokey-housekeeping")
}
