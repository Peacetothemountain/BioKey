package com.android.BioKey

import android.content.ComponentCallbacks
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.android.BioKey.ui.theme.BioKeyTheme
import com.android.BioKey.ui.theme.dynamicPaletteKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [BioKeyTheme] refreshes Material You colors live when the system dynamic palette changes
 * (such as Custom Hues or intensity presets within the same light or dark mode), while reusing
 * the cached [ColorScheme] across unrelated configuration changes and resumes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BioKeyThemeTest {

    @get:Rule
    val rule = createComposeRule()

    private class FakePaletteContext(base: Context, var primaryColor: Int) : ContextWrapper(base) {
        private val callbacks = ArrayList<ComponentCallbacks>()

        @Suppress("DEPRECATION")
        private val overriddenResources = object : Resources(
            base.resources.assets,
            base.resources.displayMetrics,
            base.resources.configuration
        ) {
            override fun getColor(id: Int, theme: Theme?): Int =
                if (id == android.R.color.system_primary_light || id == android.R.color.system_primary_dark) {
                    primaryColor
                } else {
                    super.getColor(id, theme)
                }
        }

        override fun getResources(): Resources = overriddenResources

        override fun registerComponentCallbacks(callback: ComponentCallbacks) {
            callbacks += callback
        }

        override fun unregisterComponentCallbacks(callback: ComponentCallbacks) {
            callbacks -= callback
        }

        fun dispatchConfigChange() {
            val config = Configuration(resources.configuration)
            callbacks.toList().forEach { it.onConfigurationChanged(config) }
        }
    }

    @Test
    fun dynamicPaletteRefreshesLiveWithoutLeavingLightModeAndSkipsUnchangedRebuilds() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val paletteContext = FakePaletteContext(base, 0xFF112233.toInt())
        val screen = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
            override val lifecycle: Lifecycle get() = registry
        }

        val initialKey = dynamicPaletteKey(paletteContext, dark = false)
        assertEquals(0xFF112233.toInt(), initialKey.primary)

        var observedScheme: ColorScheme? = null
        rule.setContent {
            CompositionLocalProvider(
                LocalContext provides paletteContext,
                LocalLifecycleOwner provides screen
            ) {
                BioKeyTheme(showMessages = false) {
                    observedScheme = MaterialTheme.colorScheme
                }
            }
        }

        rule.waitForIdle()
        val initialScheme = requireNotNull(observedScheme)

        // Unrelated config change (e.g. rotation / keyboard): same ColorScheme instance is kept.
        rule.runOnIdle { paletteContext.dispatchConfigChange() }
        rule.waitForIdle()
        assertSame(initialScheme, observedScheme)

        // Live Custom Hue / intensity update in the same light/dark mode via config change.
        paletteContext.primaryColor = 0xFFAA4488.toInt()
        assertNotEquals(initialKey, dynamicPaletteKey(paletteContext, dark = false))
        rule.runOnIdle { paletteContext.dispatchConfigChange() }
        rule.waitForIdle()
        val afterConfigScheme = requireNotNull(observedScheme)
        assertNotSame(initialScheme, afterConfigScheme)

        // Returning to BioKey without a palette change keeps the cached ColorScheme.
        rule.runOnIdle {
            screen.registry.currentState = Lifecycle.State.STARTED
            screen.registry.currentState = Lifecycle.State.RESUMED
        }
        rule.waitForIdle()
        assertSame(afterConfigScheme, observedScheme)

        // Palette edited while BioKey was away: refreshed on ON_RESUME.
        paletteContext.primaryColor = 0xFF228855.toInt()
        rule.runOnIdle {
            screen.registry.currentState = Lifecycle.State.STARTED
            screen.registry.currentState = Lifecycle.State.RESUMED
        }
        rule.waitForIdle()
        assertNotSame(afterConfigScheme, observedScheme)
    }
}
