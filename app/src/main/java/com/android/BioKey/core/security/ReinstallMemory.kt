package com.android.BioKey.core.security

import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import com.android.BioKey.core.BioKeyExecutors
import com.android.BioKey.core.data.PasswordManager
import com.android.BioKey.core.diagnostics.DiagnosticLog
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import org.json.JSONArray
import org.json.JSONObject
import com.android.BioKey.core.bestEffort

/**
 * A locked app uninstalled with its data and installed again is locked again. Uninstalling drops
 * an app from BioKey ([SecurityVault.onPackageUninstalled]): without this, uninstalling and
 * reinstalling a locked app would be a way round its lock (its data is gone, but its account
 * may sign straight back in).
 *
 * For each app whose lock switch is on, the SHA-256 of its signing certificates is noted while
 * it's installed (Android can't be asked once it's gone). When one is uninstalled for good, its
 * package name, those certificates, its profile and the time are remembered for [KEEP_MS]. When
 * it comes back signed with the same certificate (the same developer), it's locked again, in its
 * old profile, and that's logged; signed by someone else (or with no certificate noted), it's
 * never locked silently: it's offered, as a new app is ([NewAppSuggestions]), even with those
 * offers off. Unlike Android's own App lock, this survives a restart.
 *
 * Kept in BioKey's private storage, apart from the vault: not in a backup (it's about this phone's
 * apps), and forgotten when a backup is restored, which says afresh what's locked.
 */
object ReinstallMemory {

    /** How long an uninstalled app is remembered. */
    const val KEEP_MS = 30L * 24 * 60 * 60_000L
    /** At most this many remembered at once; the oldest go first. */
    private const val MAX_REMEMBERED = 200

    private const val PREFS = "biokey_reinstall"
    /** Package → its certificates' SHA-256s, for apps whose lock switch is on. */
    private const val KEY_SIGNERS = "signers"
    /** Uninstalled locked apps: package, certificates, profile, when. */
    private const val KEY_REMEMBERED = "remembered"

    /** What a reinstall came to. */
    enum class Outcome {
        /** Not a locked app uninstalled within [KEEP_MS] (or already locked again some other way). */
        NOTHING,
        /** Same certificate: locked again. */
        LOCKED_AGAIN,
        /** Another (or no known) certificate: to be offered, never locked silently. */
        OFFER
    }

    /**
     * [at]: when it was uninstalled, on [now]. To age it on a clock nobody can set, also the clock
     * since boot then ([elapsed]) and which boot ([boot], -1 if unknown), and whether [at] was
     * taken on the network's time ([net]).
     */
    private class Remembered(
        val pkg: String,
        val signers: Set<String>,
        val profileId: String?,
        val at: Long,
        val elapsed: Long = 0L,
        val boot: Int = -1,
        val net: Boolean = true
    )

    @VisibleForTesting
    internal var now: () -> Long = TrustedClock::now

    /** Whether [now] rests on the network's time, which changing the phone's date doesn't move. */
    @VisibleForTesting
    internal var onNetworkTime: () -> Boolean = TrustedClock::onNetworkTime

    /** The clock since boot, and which boot this is: [UnlockAttempts]' own, so tests move them together. */
    private fun elapsed(): Long = UnlockAttempts.elapsed()
    private fun boot(context: Context): Int = runCatching { UnlockAttempts.bootCount(context) }.getOrDefault(-1)

    /** An installed app's certificates' SHA-256s (current and past, as Android vouches for them); null if it can't be read. */
    @VisibleForTesting
    internal var signersOf: (Context, String) -> Set<String>? = ::readSigners

    /**
     * Where certificates are read as apps are locked: off the caller's thread (the main one, from a
     * switch).
     */
    private val worker: ExecutorService = BioKeyExecutors.housekeeping
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Registered with the vault (BioKeyApplication): apps with their lock switch on, at load or
     * newly, have their certificates noted (in a profile that's off too, so a reinstall goes back to it).
     */
    object VaultListener : SecurityVault.Listener {
        override fun onSelected(context: Context, packages: Collection<String>) {
            val app = context.applicationContext
            val list = packages.toList()
            worker.execute { bestEffort { note(app, list) } }
        }
    }

    /**
     * Notes the certificates of [packages] (just locked) not noted yet. Doesn't ask for the vault:
     * it's told of locks as it loads, before it can be asked for, and asking then (from another
     * thread) would only wait for it, or in tests, make another. Those of apps whose lock switch
     * is off are forgotten at the next uninstall ([onUninstalled]).
     */
    @Synchronized
    fun note(context: Context, packages: Collection<String>) {
        val app = context.applicationContext
        val signers = readSignerMap(app)
        var changed = false
        for (pkg in packages) {
            if (pkg in signers || pkg in PasswordManager.ALIASES || pkg == app.packageName) continue
            val read = signersOf(app, pkg)?.takeIf { it.isNotEmpty() } ?: continue
            signers[pkg] = read
            changed = true
        }
        if (changed) writeSignerMap(app, signers)
    }

    /** [pkg] was updated: its certificate may have been rotated, so it's read again. */
    @Synchronized
    fun onReplaced(context: Context, pkg: String) {
        val app = context.applicationContext
        val signers = readSignerMap(app)
        if (pkg !in signers) return
        val read = signersOf(app, pkg)?.takeIf { it.isNotEmpty() } ?: return
        // Added to, not replaced: a reinstall of either the old or the rotated build is the same developer.
        signers[pkg] = signers.getValue(pkg) + read
        writeSignerMap(app, signers)
    }

    /**
     * [pkg] is gone from the phone with its data, and is about to be dropped from BioKey: if its
     * lock switch was on, it's remembered (with its profile, read now, before it's dropped).
     */
    @Synchronized
    fun onUninstalled(context: Context, pkg: String) {
        val app = context.applicationContext
        val vault = SecurityVault.getInstance(app)
        if (pkg in PasswordManager.ALIASES || !vault.isSetupCompleted()) return
        val signers = readSignerMap(app)
        val noted = signers.remove(pkg)
        // The list stays as long as the locked apps: those switched off since go too.
        val selected = vault.selectedAppsFlow.value
        signers.keys.retainAll(selected)
        writeSignerMap(app, signers)
        if (pkg !in selected) return
        val kept = fresh(app, readRemembered(app)).filterNot { it.pkg == pkg }
        val entry = Remembered(pkg, noted.orEmpty(), vault.profileOf(pkg)?.id, now(), elapsed(), boot(app), onNetworkTime())
        writeRemembered(app, (kept + entry).takeLast(MAX_REMEMBERED))
        DiagnosticLog.log("Remembering $pkg for 30 days: a locked app uninstalled with its data")
    }

    /**
     * [pkg] was just installed (not updated). Remembered and signed by the same developer, it's
     * locked again in its old profile (or with no profile, if that's gone); otherwise, if it was
     * remembered, [Outcome.OFFER]. Runs before auto-sort and the new-app offer, which then leave
     * an app locked again alone.
     */
    @Synchronized
    fun onInstalled(context: Context, pkg: String): Outcome {
        val app = context.applicationContext
        val all = readRemembered(app)
        val kept = fresh(app, all)
        val entry = kept.lastOrNull { it.pkg == pkg }
        if (entry == null) {
            if (kept.size != all.size) writeRemembered(app, kept)
            return Outcome.NOTHING
        }
        val vault = SecurityVault.getInstance(app)
        // Locked meanwhile (a backup restored, say): what's there stays.
        if (!vault.isSetupCompleted() || pkg in vault.selectedAppsFlow.value) {
            writeRemembered(app, kept.filterNot { it.pkg == pkg })
            return Outcome.NOTHING
        }
        val current = signersOf(app, pkg).orEmpty()
        if (entry.signers.isEmpty()) {
            writeRemembered(app, kept.filterNot { it.pkg == pkg })
            DiagnosticLog.log("$pkg was locked before it was uninstalled; reinstalled with another signature, so it's offered, not locked")
            return Outcome.OFFER
        }
        if (current.none { it in entry.signers }) {
            // Keep the remembered signature: an impostor APK signed by someone else must not clear
            // the record before the real developer's build comes back.
            if (kept.size != all.size) writeRemembered(app, kept)
            DiagnosticLog.log("$pkg was locked before it was uninstalled; reinstalled with another signature, so it's offered, not locked")
            return Outcome.OFFER
        }
        writeRemembered(app, kept.filterNot { it.pkg == pkg })
        val profile = entry.profileId?.takeIf { id -> vault.profilesFlow.value.any { it.id == id } }
        if (profile != null) vault.moveAppToProfile(pkg, profile) else vault.setAppLock(pkg, true)
        DiagnosticLog.log("Locked $pkg again: reinstalled with the same signature within 30 days of being uninstalled")
        return Outcome.LOCKED_AGAIN
    }

    /**
     * Drops what was remembered longer ago than [KEEP_MS]. Asked as BioKey starts and at each
     * unlock of the phone: otherwise an entry stays on the phone until the next app is installed
     * or uninstalled, which can be long after its 30 days.
     */
    @Synchronized
    fun prune(context: Context) {
        val app = context.applicationContext
        val all = readRemembered(app)
        val kept = fresh(app, all)
        if (kept.size != all.size) writeRemembered(app, kept)
    }

    /** A backup was restored: it says what's locked now, apps uninstalled before it included. */
    @Synchronized
    fun forget(context: Context) {
        prefs(context).edit { remove(KEY_REMEMBERED) }
    }

    /** The remembered packages, for tests. */
    @VisibleForTesting
    internal fun rememberedPackages(context: Context): List<String> = fresh(context, readRemembered(context)).map { it.pkg }

    @VisibleForTesting
    internal fun awaitNotesForTests() {
        worker.submit {}.get()
    }

    @VisibleForTesting
    internal fun resetForTests(context: Context) {
        // A note an earlier test queued mustn't land in this one's storage.
        worker.submit {}.get()
        prefs(context).edit(commit = true) { clear() }
        now = TrustedClock::now
        onNetworkTime = TrustedClock::onNetworkTime
        signersOf = ::readSigners
    }

    /**
     * Those not yet [KEEP_MS] old, on a clock nobody can set: the clock since boot for one noted
     * in this boot, else the network's time when both it and now were taken on that. One noted on
     * the phone's own clock before a restart isn't aged at all (it is still pushed out by
     * [MAX_REMEMBERED]): the phone's date set ahead mustn't be enough to make BioKey forget an
     * app it should lock again. The same rule as security
     * activity's ([UnlockAttempts.Ageing]).
     */
    private fun fresh(context: Context, list: List<Remembered>): List<Remembered> {
        val boot = boot(context)
        val since = elapsed()
        val t = now()
        val trusted = onNetworkTime()
        return list.filterNot { r ->
            (r.boot != -1 && r.boot == boot && since - r.elapsed >= KEEP_MS) || (r.net && trusted && t - r.at >= KEEP_MS)
        }
    }

    private fun readSigners(context: Context, pkg: String): Set<String>? = runCatching {
        val info = context.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        val signing = info.signingInfo ?: return@runCatching null
        val certs = signing.apkContentsSigners.orEmpty().toList() + signing.signingCertificateHistory.orEmpty().toList()
        val sha = MessageDigest.getInstance("SHA-256")
        certs.mapTo(HashSet()) { cert -> toHexLower(sha.digest(cert.toByteArray())) }
    }.getOrNull()

    private fun toHexLower(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    private fun readSignerMap(context: Context): MutableMap<String, Set<String>> = runCatching {
        val json = JSONObject(prefs(context).getString(KEY_SIGNERS, null) ?: return@runCatching HashMap())
        json.keys().asSequence().associateWithTo(HashMap()) { key -> json.getJSONArray(key).strings() }
    }.getOrDefault(HashMap())

    private fun writeSignerMap(context: Context, map: Map<String, Set<String>>) {
        val json = JSONObject().apply { for ((pkg, certs) in map) put(pkg, JSONArray(certs.sorted())) }
        prefs(context).edit { putString(KEY_SIGNERS, json.toString()) }
    }

    private fun readRemembered(context: Context): List<Remembered> = runCatching {
        val array = JSONArray(prefs(context).getString(KEY_REMEMBERED, null) ?: return@runCatching emptyList())
        List(array.length()) { i ->
            val o = array.getJSONObject(i)
            // Entries from before these were kept ("e", "b", "n") are aged on the network's time alone.
            Remembered(
                o.getString("p"), o.optJSONArray("c")?.strings().orEmpty(), o.optString("f").ifEmpty { null }, o.getLong("t"),
                elapsed = o.optLong("e", 0L), boot = o.optInt("b", -1), net = o.optBoolean("n", true)
            )
        }
    }.getOrDefault(emptyList())

    private fun writeRemembered(context: Context, list: List<Remembered>) {
        val array = JSONArray().apply {
            for (r in list) put(JSONObject().put("p", r.pkg).put("c", JSONArray(r.signers.sorted())).put("f", r.profileId ?: "").put("t", r.at).put("e", r.elapsed).put("b", r.boot).put("n", r.net))
        }
        prefs(context).edit { putString(KEY_REMEMBERED, array.toString()) }
    }

    private fun JSONArray.strings(): Set<String> = (0 until length()).mapTo(HashSet()) { getString(it) }
}
