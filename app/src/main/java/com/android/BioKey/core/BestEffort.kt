package com.android.BioKey.core

import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs [block] for its side effects and ignores any failure (other than coroutine cancellation).
 *
 * Prefer this over bare `runCatching { ... }` when the return value is intentionally unused: it
 * avoids allocating a [Result] wrapper, satisfies Kotlin 2.5's unused-return-value checker without
 * disabling the check globally, and makes best-effort cleanup explicit at the call site.
 */
internal inline fun bestEffort(block: () -> Any?) {
    try {
        val _ = block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
    }
}
