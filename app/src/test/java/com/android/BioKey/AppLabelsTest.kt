package com.android.BioKey

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.os.Process
import android.os.UserHandle
import androidx.test.core.app.ApplicationProvider
import com.android.BioKey.core.data.PasswordManager
import com.android.BioKey.feature.lock.AppLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Telling which locked app a tapped icon, a Recents card or a window title is about. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppLabelsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun onlyTheNamePartOfALabelCounts() {
        assertEquals("messages", AppLabels.key("Messages, 3 notifications"))
        assertEquals("bank", AppLabels.key(" Bank \nLast opened yesterday"))
        assertNull(AppLabels.key("   "))
        assertNull(AppLabels.key(null))
    }

    @Test
    fun aLockedAppIsKnownByItsNameEvenBeforeTheFirstRead() {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = "com.example.bank"
            applicationInfo = ApplicationInfo().apply {
                packageName = "com.example.bank"
                nonLocalizedLabel = "Bank"
            }
        })
        val labels = AppLabels(context)
        val locked = setOf("com.example.bank", PasswordManager.VIRTUAL_PACKAGE)
        assertEquals(listOf("com.example.bank"), labels.lockedNamed("bank", locked))
        assertEquals(listOf(PasswordManager.VIRTUAL_PACKAGE), labels.lockedNamed("google password manager", locked))
        assertTrue(labels.lockedNamed("game", locked).isEmpty())
        labels.shutdown()
    }

    @Test
    fun lockedTitledResolvesLabelCollisionsAndSubActivityTitlesForLockedApps() {
        val pm = shadowOf(context.packageManager)
        val bank = "com.example.bank"
        val decoy = "com.example.decoy"
        val transfer = ActivityInfo().apply {
            packageName = bank
            name = "$bank.TransferActivity"
            nonLocalizedLabel = "Wire Transfer"
        }
        pm.installPackage(PackageInfo().apply {
            packageName = bank
            applicationInfo = ApplicationInfo().apply {
                packageName = bank
                nonLocalizedLabel = "Bank"
            }
            activities = arrayOf(transfer)
        })
        pm.installPackage(PackageInfo().apply {
            packageName = decoy
            applicationInfo = ApplicationInfo().apply {
                packageName = decoy
                nonLocalizedLabel = "Bank"
            }
        })
        val launcherApps = shadowOf(context.getSystemService(LauncherApps::class.java))
        val user = Process.myUserHandle()
        val internalClass = Class.forName("android.content.pm.LauncherActivityInfoInternal")
        val incClass = Class.forName("android.content.pm.IncrementalStatesInfo")
        val internalCtor = internalClass.getDeclaredConstructor(ActivityInfo::class.java, incClass, UserHandle::class.java)
            .apply { isAccessible = true }
        val infoCtor = LauncherActivityInfo::class.java.getDeclaredConstructor(Context::class.java, internalClass)
            .apply { isAccessible = true }
        for (pkg in listOf(bank, decoy)) {
            val main = ComponentName(pkg, "$pkg.MainActivity")
            val activityInfo = pm.addActivityIfNotPresent(main).apply {
                applicationInfo = context.packageManager.getApplicationInfo(pkg, 0)
                nonLocalizedLabel = "Bank"
            }
            pm.addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
            val internal = internalCtor.newInstance(activityInfo, null, user)
            launcherApps.addActivity(user, infoCtor.newInstance(context, internal))
        }

        val labels = AppLabels(context)
        val locked = setOf(bank)
        labels.warmUp(locked)
        val deadline = System.nanoTime() + 5_000_000_000L
        while (labels.lockedTitled("Wire Transfer", locked).isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10)
        }
        // Ambiguous label across locked + unlocked app returns null for unlocked appTitled lookup,
        // but fails closed to the locked bank for lockedTitled.
        assertNull(labels.appTitled("Bank", locked))
        assertEquals(listOf(bank), labels.lockedTitled("Bank", locked))
        assertEquals(listOf(bank), labels.lockedTitled("Wire Transfer", locked))
        assertTrue(labels.lockedTitled("Wire Transfer", emptySet()).isEmpty())
        labels.shutdown()
    }
}
