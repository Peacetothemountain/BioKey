package com.android.BioKey.ui.theme

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.multisensory.MultisensoryManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.launch

/** [BioKeyTheme] with BioKey's messages shown. */
@Composable
fun BioKeyTheme(content: @Composable () -> Unit) = BioKeyTheme(showMessages = true, content)

/**
 * BioKey's Material 3 theme: the wallpaper-based dynamic palette, M3 type and shapes.
 *
 * Everything is drawn on a root [Surface], which sets the page colour *and* the matching content
 * colour, so text and icons without an explicit colour are always readable (never default black
 * on a dark page). Short messages ([BioKeyMessages]) appear over it, at the bottom, while
 * [showMessages] is true: pass false while BioKey's own lock screen shows, so a message and its
 * action (an Undo, say) never outlast the session that raised them.
 */
@Composable
fun BioKeyTheme(showMessages: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val paletteKey = rememberLivePaletteKey(context, dark)
    val colors = remember(context, paletteKey) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
    // Single ContentObserver for the entire Compose tree instead of one per animated composable.
    val animationsOn = rememberAnimationsEnabled(context)
    // Material 3 Expressive: the dynamic palette with expressive spring motion for components.
    CompositionLocalProvider(LocalAnimationsEnabled provides animationsOn) {
        MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive()) {
            Surface(color = colors.surface, contentColor = colors.onSurface) {
                Box(Modifier.fillMaxSize()) {
                    content()
                    // BioKey's messages, above whichever screen is open.
                    if (showMessages) {
                        MessageHost(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .imePadding(),
                            isScreen = true
                        )
                    }
                }
            }
        }
    }
}

/**
 * Fingerprint of the system Material You roles that change when the user adjusts wallpaper,
 * Custom Hues, intensity presets, contrast, or light/dark mode. Caching [ColorScheme] against
 * this key picks up live palette changes while avoiding rebuilds on unrelated configuration
 * changes (rotation, keyboard, split-screen resize).
 */
internal data class DynamicPaletteKey(
    val dark: Boolean,
    val primary: Int,
    val primaryContainer: Int,
    val secondary: Int,
    val tertiary: Int,
    val surface: Int,
    val surfaceContainer: Int
)

internal fun dynamicPaletteKey(context: Context, dark: Boolean): DynamicPaletteKey =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        if (dark) {
            DynamicPaletteKey(
                dark = true,
                primary = context.getColor(android.R.color.system_primary_dark),
                primaryContainer = context.getColor(android.R.color.system_primary_container_dark),
                secondary = context.getColor(android.R.color.system_secondary_dark),
                tertiary = context.getColor(android.R.color.system_tertiary_dark),
                surface = context.getColor(android.R.color.system_surface_dark),
                surfaceContainer = context.getColor(android.R.color.system_surface_container_dark)
            )
        } else {
            DynamicPaletteKey(
                dark = false,
                primary = context.getColor(android.R.color.system_primary_light),
                primaryContainer = context.getColor(android.R.color.system_primary_container_light),
                secondary = context.getColor(android.R.color.system_secondary_light),
                tertiary = context.getColor(android.R.color.system_tertiary_light),
                surface = context.getColor(android.R.color.system_surface_light),
                surfaceContainer = context.getColor(android.R.color.system_surface_container_light)
            )
        }
    } else {
        DynamicPaletteKey(
            dark = dark,
            primary = context.getColor(android.R.color.system_accent1_500),
            primaryContainer = context.getColor(
                if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600
            ),
            secondary = context.getColor(android.R.color.system_accent2_500),
            tertiary = context.getColor(android.R.color.system_accent3_500),
            surface = context.getColor(
                if (dark) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_50
            ),
            surfaceContainer = context.getColor(android.R.color.system_neutral2_500)
        )
    }

/**
 * Tracks live system Material You palette changes (wallpaper, Custom Hues, intensity presets,
 * contrast, dark mode) and only updates Compose state when the resolved palette colors actually
 * differ — avoiding root recompositions on unrelated resumes, rotations, or keyboard changes.
 */
@Composable
private fun rememberLivePaletteKey(context: Context, dark: Boolean): DynamicPaletteKey {
    var key by remember(context, dark) { mutableStateOf(dynamicPaletteKey(context, dark)) }
    val refresh = {
        val latest = dynamicPaletteKey(context, dark)
        if (latest != key) key = latest
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
    DisposableEffect(context, dark) {
        val callbacks = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) = refresh()

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onLowMemory() = Unit
        }
        context.registerComponentCallbacks(callbacks)
        onDispose { context.unregisterComponentCallbacks(callbacks) }
    }
    return key
}

/** Shared animations-enabled state provided once at [BioKeyTheme] root. */
private val LocalAnimationsEnabled = compositionLocalOf<Boolean?> { null }

/**
 * False when the user turned on "Remove animations" (animator duration scale 0). Decorative
 * looping animations should then hold still. Follows the setting while shown: it is no
 * configuration change, so turning it on in Settings and coming back recreates nothing.
 */
@Composable
fun animationsEnabled(): Boolean =
    LocalAnimationsEnabled.current ?: rememberAnimationsEnabled(LocalContext.current)

@Composable
private fun rememberAnimationsEnabled(context: Context): Boolean {
    val initial = remember(context) { animationsEnabled(context) }
    return produceState(initial, context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                value = animationsEnabled(context)
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        value = animationsEnabled(context)
        awaitDispose { resolver.unregisterContentObserver(observer) }
    }.value
}

/** [animationsEnabled] for plain Views, read now: re-read it each time the view is shown. */
fun animationsEnabled(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f

/**
 * System haptics. On Android 17 QPR3 (37.2) and Android 18+, uses Android's Multisensory Design
 * System ([MultisensoryManager]) for semantic lock/unlock/toggle/pause/failure feedback; on older
 * versions or devices without it, falls back to [View.performHapticFeedback]. Respects the user's
 * system settings and needs no VIBRATE permission.
 */
object Haptics {
    fun toggle(view: View, on: Boolean) {
        val fallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (on) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        play(view, fallback) {
            if (on) MultisensoryManager.TOKEN_SWITCH_ON else MultisensoryManager.TOKEN_SWITCH_OFF
        }
    }

    fun confirm(view: View) = play(view, HapticFeedbackConstants.CONFIRM) { MultisensoryManager.TOKEN_SUCCESS }

    fun lock(view: View) {
        val fallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.TOGGLE_ON
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        play(view, fallback) { MultisensoryManager.TOKEN_LOCK }
    }

    fun unlock(view: View) = play(view, HapticFeedbackConstants.CONFIRM) { MultisensoryManager.TOKEN_UNLOCK }

    fun reject(view: View) = play(view, HapticFeedbackConstants.REJECT) { MultisensoryManager.TOKEN_FAILURE }

    fun pause(view: View) = play(view, HapticFeedbackConstants.CONFIRM) { MultisensoryManager.TOKEN_PAUSE }

    fun tap(view: View) = play(view, HapticFeedbackConstants.VIRTUAL_KEY) { MultisensoryManager.TOKEN_TAP_LOW_EMPHASIS }

    private inline fun play(view: View, fallbackEffect: Int, token: () -> Int) {
        if (view.isHapticFeedbackEnabled &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.CINNAMON_BUN_2
        ) {
            val played = runCatching {
                val mgr = view.context.getSystemService(MultisensoryManager::class.java) ?: return@runCatching false
                mgr.playToken(token())
                true
            }.getOrDefault(false)
            if (played) return
        }
        view.performHapticFeedback(fallbackEffect)
    }
}

/**
 * Squishes a component while it's pressed and springs it back on release, with a light tick
 * when the press ends as a tap. Place it before the component's clip and click handling, so
 * the ripple scales with it.
 *
 * Observes touches without consuming them (the component's own click handling is untouched) and
 * animates scale on the render layer, so pressing never recomposes or re-lays out anything. A
 * scroll that starts on the component springs it back at once, without a tick; nothing happens
 * while it isn't [enabled].
 */
fun Modifier.springPress(pressedScale: Float = 0.94f, enabled: Boolean = true): Modifier =
    this then SpringPressElement(pressedScale, enabled)

private data class SpringPressElement(val pressedScale: Float, val enabled: Boolean) : ModifierNodeElement<SpringPressNode>() {
    override fun create() = SpringPressNode(pressedScale, enabled)
    override fun update(node: SpringPressNode) {
        node.pressedScale = pressedScale
        node.enabled = enabled
    }
    override fun androidx.compose.ui.platform.InspectorInfo.inspectableProperties() {
        name = "springPress"
        properties["pressedScale"] = pressedScale
        properties["enabled"] = enabled
    }
}

private class SpringPressNode(var pressedScale: Float, enabled: Boolean) :
    Modifier.Node(), PointerInputModifierNode, LayoutModifierNode, CompositionLocalConsumerModifierNode {

    private val scale = Animatable(1f)
    private var pressed = false

    var enabled = enabled
        set(value) {
            field = value
            if (!value) release()
        }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (!enabled) return
        when (pass) {
            PointerEventPass.Initial -> when (pointerEvent.type) {
                PointerEventType.Press -> if (!pressed) {
                    pressed = true
                    animateTo(pressedScale, Spring.StiffnessHigh)
                }
                PointerEventType.Release -> if (pressed && pointerEvent.changes.none { it.pressed }) {
                    val tapped = pointerEvent.changes.all {
                        it.position.x in 0f..bounds.width.toFloat() && it.position.y in 0f..bounds.height.toFloat()
                    }
                    release()
                    if (tapped) Haptics.tap(currentValueOf(LocalView))
                }
            }
            // Only here, after the parents' turn, does a scrolling list's claim on the gesture show.
            PointerEventPass.Final -> if (pointerEvent.type == PointerEventType.Move && pointerEvent.changes.any { it.isConsumed }) release()
            else -> Unit
        }
    }

    override fun onCancelPointerInput() = release()

    private fun release() {
        if (!pressed) return
        pressed = false
        animateTo(1f, Spring.StiffnessMedium, Spring.DampingRatioMediumBouncy)
    }

    private fun animateTo(target: Float, stiffness: Float, damping: Float = Spring.DampingRatioNoBouncy) {
        if (!isAttached) return
        if (currentValueOf(LocalAnimationsEnabled) == false) {
            if (scale.value != 1f) coroutineScope.launch { scale.snapTo(1f) }
            return
        }
        coroutineScope.launch { scale.animateTo(target, spring(dampingRatio = damping, stiffness = stiffness)) }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                scaleX = scale.value
                scaleY = scale.value
            }
        }
    }
}
