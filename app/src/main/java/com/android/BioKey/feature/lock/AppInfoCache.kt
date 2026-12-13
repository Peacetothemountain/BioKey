package com.android.BioKey.feature.lock

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.content.res.TypedArray
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.LocaleList
import android.os.Looper
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import android.util.LruCache
import android.util.TypedValue
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import com.android.BioKey.R
import com.android.BioKey.core.BioKeyExecutors
import com.android.BioKey.core.data.PasswordManager
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.ui.AppIcons
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

data class CachedAppInfo(
    val packageName: String,
    val label: String,
    val icon: Drawable,
    /** The glow colour of the cover behind [icon] ([AppInfoCache.accentOf]); null for BioKey's own. */
    val accent: Int?,
    /**
     * Whether the app's own launch screen is dark ([AppInfoCache.launchBackgroundIsDark]), which
     * the cover follows; null when that can't be told, and the cover follows the phone's mode.
     */
    val dark: Boolean? = null
)

data class CachedAppMeta(
    val label: String,
    val accent: Int?,
    val dark: Boolean?
)

/**
 * Labels and icons of locked apps, loaded ahead of time off the main thread so the lock cover
 * can draw an app's identity in its very first frame.
 */
object AppInfoCache {
    private const val TAG = "AppInfoCache"

    /** Size of the app icon on the lock cover. */
    const val ICON_DP = 96

    private const val HUE_BUCKETS = 18
    /** Bounded cover-icon bitmap cache (12 MB) so locking 100+ apps never pins unbounded RAM in the background. */
    private const val MAX_ICON_BYTES = 12 * 1024 * 1024
    private const val FALLBACK_ICON_BYTES = 128 * 1024

    enum class ConfigChange { NONE, THEME_ONLY, FULL }

    private class AppMeta(val label: String, val accent: Int?, val dark: Boolean?)

    /** Tiny per-app metadata (label, accent, dark flag); stays hot even when cover bitmaps are trimmed. */
    private val meta = ConcurrentHashMap<String, AppMeta>()
    /** Bounded cover icon drawables keyed by canonical package name. */
    private val icons = object : LruCache<String, Drawable>(MAX_ICON_BYTES) {
        override fun sizeOf(key: String, value: Drawable): Int = when (value) {
            is BitmapDrawable -> value.bitmap?.allocationByteCount ?: FALLBACK_ICON_BYTES
            else -> (value.intrinsicWidth.coerceAtLeast(1) * value.intrinsicHeight.coerceAtLeast(1) * 4)
                .coerceAtLeast(FALLBACK_ICON_BYTES)
        }
    }
    /** Names looked up by [quickLabel], which has no icon to cache them with. */
    private val labels = ConcurrentHashMap<String, String>()
    private val loader = BioKeyExecutors.singleLane("biokey-app-info")
    private val mainHandler = Handler(Looper.getMainLooper())
    private val following = AtomicBoolean(false)

    private fun cacheKey(packageName: String): String =
        if (packageName in PasswordManager.ALIASES) PasswordManager.VIRTUAL_PACKAGE else packageName

    fun get(packageName: String): CachedAppInfo? {
        val key = cacheKey(packageName)
        val m = meta[key] ?: return null
        val icon = icons.get(key) ?: return null
        return CachedAppInfo(packageName, m.label, icon, m.accent, m.dark)
    }

    /** Lightweight cached metadata (label, accent, dark scheme) that survives [trimBitmaps]. */
    fun cachedMeta(packageName: String): CachedAppMeta? {
        val m = meta[cacheKey(packageName)] ?: return null
        return CachedAppMeta(m.label, m.accent, m.dark)
    }

    /** [packageName]'s name if it is known already, without asking the package manager. */
    fun cachedLabel(packageName: String): String? {
        val key = cacheKey(packageName)
        return meta[key]?.label ?: labels[key] ?: PasswordManager.LABEL.takeIf { packageName in PasswordManager.ALIASES }
    }

    fun invalidate(packageName: String) {
        val key = cacheKey(packageName)
        meta.remove(key)
        icons.remove(key)
        labels.remove(key)
    }

    /** Evicts cached cover bitmaps under severe memory pressure while keeping labels, accents, and themes hot. */
    fun trimBitmaps() {
        icons.evictAll()
    }

    /**
     * Forgets everything and loads [packages] again: names are in the old language after a
     * language change, and icons at the old size after a display-size change.
     */
    fun reload(context: Context, packages: Collection<String>) {
        meta.clear()
        icons.evictAll()
        labels.clear()
        preWarm(context, packages)
    }

    /** Refreshes only each locked app's light/dark launch scheme after a uiMode toggle, keeping bitmaps and labels intact. */
    fun refreshSchemes(context: Context, packages: Collection<String>) {
        val appContext = context.applicationContext
        val targets = packages.mapTo(HashSet(), ::cacheKey)
        if (targets.isEmpty()) return
        loader.execute {
            val pm = appContext.packageManager
            for (key in targets) {
                val existing = meta[key] ?: continue
                val dark = launchBackgroundIsDark(pm, PasswordManager.launchPackage(key))
                if (dark != existing.dark) {
                    meta[key] = AppMeta(existing.label, existing.accent, dark)
                }
            }
        }
    }

    /** The language, display density and light or dark mode names, icons and schemes were last loaded for ([onConfiguration]). */
    @Volatile private var loadedFor: Triple<LocaleList, Int, Int>? = null

    /**
     * Classifies [config] relative to the last seen configuration: [ConfigChange.FULL] on locale or
     * density changes, [ConfigChange.THEME_ONLY] on night-mode-only toggles, or [ConfigChange.NONE].
     */
    fun onConfigurationChange(config: Configuration): ConfigChange {
        val now = Triple(config.locales, config.densityDpi, config.uiMode and Configuration.UI_MODE_NIGHT_MASK)
        val before = loadedFor
        loadedFor = now
        if (before == null || before == now) return ConfigChange.NONE
        return if (before.first != now.first || before.second != now.second) ConfigChange.FULL else ConfigChange.THEME_ONLY
    }

    /**
     * The engine's configuration is now [config]. True if its language, display density or light
     * or dark mode changed since the last one seen (an app's launch screen can follow the mode), so
     * what is cached is out of date ([reload]); false the first time.
     */
    fun onConfiguration(config: Configuration): Boolean = onConfigurationChange(config) != ConfigChange.NONE

    /**
     * From now on keeps only [vault]'s locked apps: an app that stops being locked lets its icon go.
     * Once per process; later calls do nothing.
     */
    fun follow(vault: SecurityVault) {
        if (!following.compareAndSet(false, true)) return
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            vault.lockedAppsFlow.collect { locked ->
                val keys = locked.mapTo(HashSet(), ::cacheKey)
                meta.keys.retainAll(keys)
                labels.keys.retainAll(keys)
                for (k in icons.snapshot().keys) {
                    if (k !in keys) icons.remove(k)
                }
            }
        }
    }

    /** Loads any of [packages] not yet cached, in the background. */
    fun preWarm(context: Context, packages: Collection<String>) {
        val appContext = context.applicationContext
        val missing = packages.mapTo(LinkedHashSet(), ::cacheKey).filterNot { meta.containsKey(it) && icons.get(it) != null }
        if (missing.isEmpty()) return
        loader.execute {
            for (key in missing) {
                if (!meta.containsKey(key) || icons.get(key) == null) loadAndCache(appContext, appContext.packageManager, key)
            }
        }
    }

    /** Hands [pkg]'s info to [onLoaded] on the main thread, loading it in the background if needed. */
    fun load(context: Context, pkg: String, onLoaded: (CachedAppInfo) -> Unit) {
        val appContext = context.applicationContext
        loader.execute {
            val info = get(pkg) ?: loadAndCache(appContext, appContext.packageManager, pkg) ?: return@execute
            mainHandler.post { onLoaded(info) }
        }
    }

    /**
     * Label only (no icon), where a name is needed at once (the prompt's title) and the icon may
     * not be loaded yet. Blocking the first time for each app (it asks the package manager), so
     * never on the way to a cover's first frame: see [cachedLabel].
     */
    fun quickLabel(context: Context, pkg: String): String {
        cachedLabel(pkg)?.let { return it }
        val key = cacheKey(pkg)
        return runCatching {
            val pm = context.packageManager
            com.android.BioKey.core.data.AppText.cleanLabel(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString())
                .takeIf { it.isNotEmpty() }
        }.getOrNull()?.also { labels[key] = it } ?: fromOtherProfiles(context, pkg)?.first?.let { raw ->
            com.android.BioKey.core.data.AppText.cleanLabel(raw).takeIf { it.isNotEmpty() }
        }?.also { labels[key] = it } ?: context.getString(R.string.app_label_unknown)
    }

    /** Blocking: loads and caches [pkg]'s label and icon. */
    private fun loadAndCache(context: Context, pm: PackageManager, pkg: String): CachedAppInfo? = try {
        val key = cacheKey(pkg)
        val passwordManager = pkg in PasswordManager.ALIASES
        // Google Password Manager is a virtual app: show Credential Manager's (or Play services') icon.
        val realPkg = if (passwordManager) PasswordManager.iconSource(pm) else pkg
        val (label, raw, user) = runCatching {
            val info = pm.getApplicationInfo(realPkg, 0)
            Triple(pm.getApplicationLabel(info).toString(), pm.getApplicationIcon(info), null as UserHandle?)
        }.getOrNull() ?: fromOtherProfiles(context, realPkg) ?: return null
        // Drawn once at cover size (see [AppIcons]); a work app gets its badge after.
        val px = (ICON_DP * context.resources.displayMetrics.density).roundToInt()
        val rendered: Drawable = AppIcons.render(raw, px).toDrawable(context.resources)
        val icon = if (user != null) pm.getUserBadgedIcon(rendered, user) else rendered
        val existingMeta = meta[key]
        val name = existingMeta?.label ?: if (passwordManager) {
            PasswordManager.LABEL
        } else {
            com.android.BioKey.core.data.AppText.cleanLabel(label).ifEmpty { context.getString(R.string.app_label_unknown) }
        }
        // Reuse cached accent/dark metadata when only the bitmap was evicted by memory trimming.
        val accent = if (existingMeta != null) existingMeta.accent else accentOf(icon, context.resources)
        val dark = if (existingMeta != null) existingMeta.dark else if (user == null) launchBackgroundIsDark(pm, PasswordManager.launchPackage(key)) else null
        if (existingMeta == null) meta[key] = AppMeta(name, accent, dark)
        icons.put(key, icon)
        CachedAppInfo(pkg, name, icon, accent, dark)
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't load app info: ${e.message}")
        null
    }

    /**
     * Whether [pkg]'s own launch screen is dark: the background its launch activity's theme gives
     * its window (`windowBackground`, else `colorBackground`), read from the app's own resources in
     * the phone's current light or dark mode, dark below half luminance. The cover then takes the
     * same scheme, so going from it to the app's own first screen doesn't flash light to dark.
     * Null when it can't be told (no launch screen, a background that's a picture rather than a
     * colour): the cover follows the phone's mode, as it always has. Blocking: worked out with the
     * icon, off the main thread, never on the way to a cover.
     */
    internal fun launchBackgroundIsDark(pm: PackageManager, pkg: String): Boolean? = runCatching {
        val launch = pm.getLaunchIntentForPackage(pkg) ?: return null
        val activity = pm.resolveActivity(launch, 0)?.activityInfo ?: return null
        val theme = activity.themeResource.takeIf { it != 0 } ?: return null
        val res = pm.getResourcesForApplication(activity.applicationInfo)
        val styled = res.newTheme().apply { applyStyle(theme, true) }
            .obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground, android.R.attr.colorBackground))
        val background = try {
            colorOf(styled, 0, res) ?: colorOf(styled, 1, res)
        } finally {
            styled.recycle()
        }
        background?.takeIf { Color.alpha(it) > 0 }?.let { Color.luminance(it) < 0.5f }
    }.getOrNull()

    /** The colour at [index] of [styled]: a colour, or a drawable that is one plain colour; else null. */
    private fun colorOf(styled: TypedArray, index: Int, res: Resources): Int? {
        val value = styled.peekValue(index) ?: return null
        if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT && value.type <= TypedValue.TYPE_LAST_COLOR_INT) return value.data
        if (index == 1) return runCatching { styled.getColor(index, 0) }.getOrNull()
        if (value.resourceId != 0) {
            val typeName = runCatching { res.getResourceTypeName(value.resourceId) }.getOrNull()
            if (typeName == "color") return runCatching { styled.getColor(index, 0) }.getOrNull()
            val asset = value.string?.toString()?.lowercase(Locale.ROOT)
            if (asset != null && (asset.endsWith(".png") || asset.endsWith(".webp") || asset.endsWith(".jpg") || asset.endsWith(".jpeg"))) {
                return null
            }
        }
        val drawable = runCatching { styled.getDrawable(index) }.getOrNull() ?: return null
        return (drawable as? ColorDrawable)?.color
    }

    /** Apps only installed in the work profile aren't visible to [PackageManager] in the main user. */
    private fun fromOtherProfiles(context: Context, pkg: String): Triple<String, Drawable, UserHandle?>? = runCatching {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
        val users = context.getSystemService(UserManager::class.java).userProfiles
        users.firstNotNullOfOrNull { user ->
            launcherApps.getActivityList(pkg, user).firstOrNull()?.let { Triple(it.label.toString(), it.getIcon(0), user) }
        }
    }.getOrNull()

    /**
     * The icon's own colour for the cover's glow: its most prominent vivid hue (white, black and
     * grey backgrounds don't count), so a red logo on a white tile glows red rather than a muddy
     * average. Null if the icon has no colour (monochrome), and BioKey's own colour is used.
     *
     * Worked out once, with the icon, off the main thread: covers get it ready-made.
     */
    internal fun accentOf(drawable: Drawable, resources: Resources): Int? = runCatching {
        val sample = drawable.constantState?.newDrawable(resources)?.mutate() ?: return null
        val n = 24
        val bmp = createBitmap(n, n)
        sample.setBounds(0, 0, n, n)
        sample.draw(Canvas(bmp))
        val pixels = IntArray(n * n)
        bmp.getPixels(pixels, 0, n, 0, 0, n, n)
        bmp.recycle()
        // Hue buckets weighted by how vivid each pixel is; then the average colour of the winner.
        val weight = FloatArray(HUE_BUCKETS)
        val sums = Array(HUE_BUCKETS) { FloatArray(3) }
        val hsv = FloatArray(3)
        for (c in pixels) {
            if (Color.alpha(c) < 160) continue
            Color.colorToHSV(c, hsv)
            if (hsv[1] < 0.25f || hsv[2] < 0.25f) continue
            val bucket = (hsv[0] / 360f * HUE_BUCKETS).toInt().coerceIn(0, HUE_BUCKETS - 1)
            val w = hsv[1] * hsv[2]
            weight[bucket] += w
            sums[bucket][0] += Color.red(c) * w
            sums[bucket][1] += Color.green(c) * w
            sums[bucket][2] += Color.blue(c) * w
        }
        val best = weight.indices.maxBy { weight[it] }
        if (weight[best] < n * n * 0.03f) return null
        val s = sums[best]
        Color.colorToHSV(Color.rgb((s[0] / weight[best]).toInt(), (s[1] / weight[best]).toInt(), (s[2] / weight[best]).toInt()), hsv)
        hsv[1] = hsv[1].coerceIn(0.45f, 0.85f)
        hsv[2] = hsv[2].coerceIn(0.65f, 0.95f)
        Color.HSVToColor(hsv)
    }.getOrNull()
}
