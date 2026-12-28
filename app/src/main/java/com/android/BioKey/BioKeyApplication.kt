package com.android.BioKey

import android.app.Application
import android.app.MemoryBudgetManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Looper
import android.os.StrictMode
import android.os.UserManager
import android.security.advancedprotection.AdvancedProtectionManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.android.BioKey.core.BioKeyExecutors
import com.android.BioKey.core.FeatureLinks
import com.android.BioKey.core.data.AppClassifier
import com.android.BioKey.core.diagnostics.DiagnosticLog
import com.android.BioKey.core.data.OldBuildLeftovers
import com.android.BioKey.core.security.AlsoLockedByAndroid
import com.android.BioKey.core.security.BiometricEnrollment
import com.android.BioKey.core.security.HandoffMode
import com.android.BioKey.core.security.LockStateTracker
import com.android.BioKey.core.security.NewAppSuggestions
import com.android.BioKey.core.security.OwnerPassphrase
import com.android.BioKey.core.security.PauseNotice
import com.android.BioKey.core.security.ProtectionAlerts
import com.android.BioKey.core.security.ProtectionEngine
import com.android.BioKey.core.security.ProtectionGaps
import com.android.BioKey.core.security.ReinstallMemory
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.core.security.UnlockAttempts
import com.android.BioKey.core.security.UnlockProof
import com.android.BioKey.feature.lock.AppInfoCache
import com.android.BioKey.feature.lock.BioKeyAccessibilityService
import com.android.BioKey.feature.lock.LockEngines
import com.android.BioKey.feature.lock.ScreenReceiver
import com.android.BioKey.feature.lock.UsageWatchService
import com.android.BioKey.feature.lock.VaultReactions
import com.android.BioKey.feature.main.AppIconCache
import com.android.BioKey.feature.main.AppOrder
import com.android.BioKey.feature.main.DynamicShortcuts
import com.android.BioKey.feature.main.InstalledAppsCache
import com.android.BioKey.feature.main.MainActivity
import com.android.BioKey.feature.widget.BioKeyWidgetProvider
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.android.BioKey.core.bestEffort

class BioKeyApplication : Application() {

    companion object {
        private const val TAG = "BioKeyApplication"
        private val initExecutor = BioKeyExecutors.singleLane("biokey-async-init")
        /** Waits for the start-up work already queued, so a test's own setup isn't raced by it. */
        @androidx.annotation.VisibleForTesting
        internal fun awaitInitForTests() {
            initExecutor.submit {}.get()
        }

        private val _packageChangeVersion = MutableStateFlow(0)
        val packageChangeVersion: StateFlow<Int> = _packageChangeVersion.asStateFlow()

        /** As when the phone says an app was installed, replaced or removed. */
        @androidx.annotation.VisibleForTesting
        internal fun notePackagesChangedForTests() = _packageChangeVersion.update { it + 1 }

        /**
         * Whether an app uninstalled (not replaced) keeps its lock. A copy in another profile (a
         * work twin), an archived app, or one uninstalled with "keep app data" still has its data,
         * which a reinstall would open: it keeps its lock. [installedInAnyProfile] is only asked
         * when the broadcast hasn't already settled it.
         */
        internal fun keepsLockAfterRemoval(
            archival: Boolean,
            dataRemoved: Boolean,
            installedInAnyProfile: () -> Boolean,
        ): Boolean = archival || !dataRemoved || installedInAnyProfile()
    }

    private val credentialInitDone = AtomicBoolean(false)
    private var userUnlockedReceiver: BroadcastReceiver? = null
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        enableDebugStrictMode()
        registerMemoryBudgetListener()
        // A process starting knows of no screensaver (ScreenReceiver hears the next one start).
        LockStateTracker.screensaverShowing = false
        // Before anything in core/ can ask: the engines and the main screen it opens.
        FeatureLinks.install(LockEngines, MainActivity::class.java, BioKeyAccessibilityService::class.java)
        // Before the vault first loads: the lock follows its changes.
        SecurityVault.addListener(VaultReactions)
        // Locked apps' certificates, noted while they're installed: a reinstall is told by them.
        SecurityVault.addListener(ReinstallMemory.VaultListener)
        SecurityVault.addListener(object : SecurityVault.Listener {
            override fun onVaultChanged(context: Context) {
                initExecutor.execute {
                    BioKeyWidgetProvider.updateAll(context)
                    DynamicShortcuts.sync(context)
                }
            }
        })
        val refreshWidget: () -> Unit = { initExecutor.execute { BioKeyWidgetProvider.updateAll(this@BioKeyApplication) } }
        LockStateTracker.addLockAllListener(refreshWidget)
        LockStateTracker.addAppUnlockListener { refreshWidget() }
        LockStateTracker.addAppLockListener { refreshWidget() }
        appScope.launch {
            merge(
                HandoffMode.state.drop(1),
                BioKeyAccessibilityService.running.drop(1),
                UsageWatchService.running.drop(1)
            ).collect { refreshWidget() }
        }
        ScreenReceiver.register(this)

        if (isUserUnlocked()) {
            initCredentialProtectedComponents()
            return
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_USER_UNLOCKED) initCredentialProtectedComponents()
            }
        }
        userUnlockedReceiver = receiver
        ContextCompat.registerReceiver(this, receiver, IntentFilter(Intent.ACTION_USER_UNLOCKED), ContextCompat.RECEIVER_NOT_EXPORTED)
        // Look again: an unlock between the first look and the registration sent its one
        // broadcast to nobody, and nothing would load for the whole process.
        if (isUserUnlocked()) initCredentialProtectedComponents()
    }

    private fun isUserUnlocked(): Boolean = getSystemService(UserManager::class.java)?.isUserUnlocked ?: true

    /** Runs once, whichever of [onCreate]'s two looks or the unlock broadcast gets here first. */
    private fun initCredentialProtectedComponents() {
        if (!credentialInitDone.compareAndSet(false, true)) return
        userUnlockedReceiver?.let { bestEffort { unregisterReceiver(it) } }
        userUnlockedReceiver = null
        DiagnosticLog.init(this)
        val app = this
        initExecutor.execute {
            try {
                // Pre-warm SecurityVault so UI threads find it ready in memory
                SecurityVault.getInstance(app)
                // Before the slower reads: hand-off mode goes on if only BioKey's process ended.
                HandoffMode.restore(app)
                // Off the main thread, so a prompt's first miss or a screen-off doesn't wait for the disk.
                UnlockAttempts.load(app)
                NewAppSuggestions.load(app)
                AlsoLockedByAndroid.load(app)
                // Apps remembered for a reinstall longer than their 30 days go as BioKey starts too.
                ReinstallMemory.prune(app)
                ProtectionGaps.load(app)
                // Early, before anything else is written: a cleared storage is told from an empty one here.
                ProtectionGaps.checkStorageCleared(app)
                // And whether BioKey was left force-stopped, before anything can end this process.
                ProtectionGaps.noteStart(app)
                BiometricEnrollment.checkSoon(app)
                // The key prompts are proved with, ready before the first one.
                UnlockProof.prepareSoon(app)
                // Whether a passphrase is set, read here so a lock screen's first ask finds it in memory.
                OwnerPassphrase.isSet(app)
                OldBuildLeftovers.clear(app)
                // Channel names and descriptions as this version words them, before any is posted.
                ProtectionAlerts.ensureChannels(app)
                UnlockAttempts.ensureChannel(app)
                // An engine that connected before the first unlock couldn't say so then.
                if (ProtectionEngine.isProtecting(app)) ProtectionGaps.onEngineUp(app)
                ProtectionEngine.refresh(app)
                ProtectionAlerts.checkAccessibilityConnects(app)
                // "Protection paused", for as long as it is.
                PauseNotice.watch(app)
                // Keep home-screen widgets and dynamic profile shortcuts in sync.
                BioKeyWidgetProvider.updateAll(app)
                DynamicShortcuts.sync(app)
            } catch (e: Exception) {
                Log.e(TAG, "Error initializing credential-protected components: ${e.javaClass.simpleName}")
            }
        }
        registerPackageChangeReceiver()
        watchAdvancedProtection()
        // The phone's clock or timezone changed: update force-stop offset and profile schedules.
        ContextCompat.registerReceiver(
            this,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val pending = goAsync()
                    initExecutor.execute {
                        try {
                            if (intent.action == Intent.ACTION_TIME_CHANGED) ProtectionGaps.onClockChanged(app)
                            SecurityVault.getInstance(app).onTimeChanged()
                        } finally {
                            pending.finish()
                        }
                    }
                }
            },
            IntentFilter(Intent.ACTION_TIME_CHANGED).apply { addAction(Intent.ACTION_TIMEZONE_CHANGED) },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    /** Switch engines the moment Advanced Protection is turned on or off. */
    private fun watchAdvancedProtection() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return
        bestEffort {
            getSystemService(AdvancedProtectionManager::class.java)
                ?.registerAdvancedProtectionCallback(mainExecutor) { ProtectionEngine.refresh(this) }
        }
    }

    /**
     * In debug builds on Android 17+ / Android 18+, detect any implicit URI permission grants
     * early before Android 18's targetSdk 38 enforcement removes them.
     */
    private fun enableDebugStrictMode() {
        if (!BuildConfig.DEBUG || Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN) return
        val current = StrictMode.getVmPolicy()
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder(current)
                .detectImplicitUriPermissionGrant()
                .penaltyLog()
                .build()
        )
    }

    /**
     * Responds to Android 18's per-process soft memory limits and system trim signals by
     * releasing UI-only bitmap and launcher caches while keeping locked-app cover info ready.
     */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            AppIconCache.evictNow()
        }
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            InstalledAppsCache.clear()
            AppOrder.clear()
        }
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            AppInfoCache.trimBitmaps()
        }
    }

    /**
     * On Android 17 QPR2 (37.2) and Android 18+, listen for process memory budget notifications
     * so BioKey proactively trims UI caches before the kernel swaps or reclaims background pages.
     */
    private fun registerMemoryBudgetListener() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA ||
            Build.VERSION.SDK_INT_FULL < Build.VERSION_CODES_FULL.CINNAMON_BUN_2
        ) return
        bestEffort {
            val manager = getSystemService(MemoryBudgetManager::class.java) ?: return
            // Reuse the main looper instead of spawning a permanent HandlerThread: all four trim
            // calls are microsecond in-memory evictions, keeping idle BioKey worker threads at 0.
            manager.registerProcessOverBudgetListener(Looper.getMainLooper()) {
                AppIconCache.evictNow()
                InstalledAppsCache.clear()
                AppOrder.clear()
                AppInfoCache.trimBitmaps()
            }
        }
    }

    private fun registerPackageChangeReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(
            this,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val pkg = intent?.data?.schemeSpecificPart ?: return
                    val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                    val pending: PendingResult? = goAsync()
                    initExecutor.execute {
                        try {
                            AppInfoCache.invalidate(pkg)
                            AppIconCache.invalidate(pkg)
                            val vault = SecurityVault.getInstance(this@BioKeyApplication)
                            when (intent.action) {
                                Intent.ACTION_PACKAGE_ADDED -> {
                                    // A locked app uninstalled and back: locked again (same developer)
                                    // or offered (another), before auto-sort and the offer have their turn.
                                    val again = if (replacing) ReinstallMemory.Outcome.NOTHING else ReinstallMemory.onInstalled(this@BioKeyApplication, pkg)
                                    if (!replacing && again != ReinstallMemory.Outcome.LOCKED_AGAIN && vault.isAutoSortProfilesEnabled()) {
                                        val pm = packageManager
                                        val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                                        val label = info?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() } ?: pkg
                                        vault.autoSortAppsIntoProfiles(listOf(pkg to AppClassifier.categorize(pkg, label, info?.category ?: -1)))
                                    }
                                    // Whatever auto-sort didn't lock is offered: "Lock <app>?".
                                    if (!replacing) {
                                        val pm = packageManager
                                        val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                                        NewAppSuggestions.onInstalled(
                                            this@BioKeyApplication, pkg, label, lockedBefore = again == ReinstallMemory.Outcome.OFFER
                                        )
                                    }
                                    if (pkg in vault.getLockedPackages()) {
                                        AppInfoCache.preWarm(this@BioKeyApplication, listOf(pkg))
                                    }
                                }
                                Intent.ACTION_PACKAGE_REPLACED -> {
                                    ReinstallMemory.onReplaced(this@BioKeyApplication, pkg)
                                    if (pkg in vault.getLockedPackages()) {
                                        AppInfoCache.preWarm(this@BioKeyApplication, listOf(pkg))
                                    }
                                }
                                Intent.ACTION_PACKAGE_REMOVED -> {
                                    if (!replacing) {
                                        NewAppSuggestions.onUninstalled(this@BioKeyApplication, pkg)
                                        if (keepsLockAfterRemoval(
                                                archival = isArchival(intent),
                                                dataRemoved = intent.getBooleanExtra(Intent.EXTRA_DATA_REMOVED, true),
                                                installedInAnyProfile = { isInstalledInAnyProfile(pkg) },
                                            )
                                        ) {
                                            if (pkg in vault.selectedAppsFlow.value) {
                                                DiagnosticLog.log("Kept the lock on $pkg: its data is still on the phone")
                                            }
                                        } else {
                                            // Before it's dropped: its profile is read now.
                                            ReinstallMemory.onUninstalled(this@BioKeyApplication, pkg)
                                            vault.onPackageUninstalled(pkg)
                                        }
                                    }
                                }
                            }
                            _packageChangeVersion.update { it + 1 }
                        } catch (e: Exception) {
                            Log.w(TAG, "Error handling a package change: ${e.javaClass.simpleName}")
                        } finally {
                            pending?.finish()
                        }
                    }
                }
            },
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    private fun isArchival(intent: Intent): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && intent.getBooleanExtra(Intent.EXTRA_ARCHIVAL, false)

    /**
     * Whether [pkg] still has a launchable copy in any profile BioKey can see (personal, work;
     * Android hides a private space from apps other than the launcher). When that can't be told
     * it counts as installed: a lock kept too long only leaves a stale entry, one dropped too
     * soon leaves an app open.
     */
    private fun isInstalledInAnyProfile(pkg: String): Boolean {
        val launcherApps = getSystemService(LauncherApps::class.java) ?: return true
        val profiles = runCatching { launcherApps.profiles }.getOrNull() ?: return true
        return profiles.any { user -> runCatching { launcherApps.getActivityList(pkg, user).isNotEmpty() }.getOrDefault(true) }
    }
}
