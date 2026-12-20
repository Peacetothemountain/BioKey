package com.android.BioKey

import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import com.android.BioKey.core.security.HandoffMode
import com.android.BioKey.core.security.VaultIntegrity
import com.android.BioKey.ui.theme.BioKeyMessages
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.robolectric.Shadows

/**
 * Shared JUnit rule isolating Compose / Robolectric UI tests from singleton bleed-through
 * ([BioKeyMessages], [HandoffMode], [VaultIntegrity] test hooks, pending Compose snapshots,
 * and main-looper tasks).
 */
class ComposeTestIsolationRule : TestWatcher() {

    private fun reset() {
        BioKeyMessages.resetForTests()
        HandoffMode.resetForTests()
        VaultIntegrity.restoreHooksForTests()
        Snapshot.sendApplyNotifications()
        runCatching { Shadows.shadowOf(Looper.getMainLooper()).idle() }
    }

    override fun starting(description: Description) {
        reset()
    }

    override fun finished(description: Description) {
        reset()
    }
}
