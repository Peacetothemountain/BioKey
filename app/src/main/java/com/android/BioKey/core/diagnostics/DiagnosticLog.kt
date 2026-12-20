package com.android.BioKey.core.diagnostics

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import com.android.BioKey.core.BioKeyExecutors
import com.android.BioKey.core.data.AppText
import com.android.BioKey.core.security.HandoffMode
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.core.security.TrustedClock
import com.android.BioKey.core.security.UnlockAttempts
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import com.android.BioKey.core.bestEffort

/**
 * A short on-phone log of BioKey's own lock decisions: which locked apps it locked or unlocked,
 * and why ("Covered com.chase…", "… left the screen · hop to a helper app", "All sessions ended
 * (phone locked)"), so an unexpected lock, or a missing one, can be traced. It names locked apps
 * only: where a hop went is "a helper app" or "another app", never which.
 *
 * It stays on the phone, in BioKey's private storage, and leaves it only if the user shares it
 * from Settings. It keeps the last [MAX_ENTRIES] entries of the last 3 days ([MAX_AGE_MS]),
 * checked whenever it is loaded, written or read; turning it off in Settings deletes it. Release
 * builds strip Android's own logging, so this is the only trace.
 */
object DiagnosticLog {

    private const val MAX_ENTRIES = 500
    private const val MAX_AGE_MS = 3 * 24 * 60 * 60_000L
    /** Appending is cheap; once the file holds this many lines, it is written afresh. */
    private const val REWRITE_AT_LINES = MAX_ENTRIES + 50
    private const val FILE_NAME = "diagnostics.log"
    private const val PREFS = "biokey_diagnostics"
    private const val KEY_ENABLED = "enabled"

    /** High-level category for filtering the in-app diagnostic viewer without changing log format. */
    enum class Category { LOCK, UNLOCK, SESSION, SECURITY, ENGINE }

    /**
     * [at] on [TrustedClock]; [elapsed] and [boot] when, on the clock since boot, and [net] whether
     * [at] is on the network's time: aged like BioKey's records ([UnlockAttempts.Ageing]).
     */
    data class Entry(val at: Long, val text: String, val elapsed: Long = 0L, val boot: Int = -1, val net: Boolean = true) {
        /** Classifies this entry for filtering in the diagnostic log viewer. */
        fun category(): Category {
            val lower = text.lowercase(Locale.ROOT)
            return when {
                "tamper" in lower || "integrity" in lower || "failed" in lower || "biometric" in lower ||
                    "passphrase" in lower || "self-protection" in lower || "cleared" in lower ||
                    "screen lock" in lower || "hand-off" in lower || "handoff" in lower -> Category.SECURITY
                "unlocked" in lower && "all sessions" !in lower -> Category.UNLOCK
                "session" in lower || "left the screen" in lower || "hop" in lower ||
                    "grace" in lower || "timed out" in lower -> Category.SESSION
                "engine" in lower || "service" in lower || "compatibility" in lower || "paused" in lower ||
                    "resumed" in lower || "backup" in lower || "backed up" in lower ||
                    "restored" in lower || "merged" in lower || "diagnostic" in lower ||
                    "schedule" in lower || "boot" in lower -> Category.ENGINE
                else -> Category.LOCK
            }
        }
    }

    /** The phone's restart count, read at [init]; -1 before (those entries age only on network time). */
    @Volatile private var boot = -1

    /**
     * The kept entries. Their lock is held only to change or copy them, never for the file, which
     * is read and written on [io] outside it: [log] runs on the main thread just before a cover
     * goes up, and must not wait for the disk.
     */
    private val entries = ArrayDeque<Entry>()
    /** How many entries have been logged so far: the newest one's number. Under the entries lock. */
    private var logged = 0L
    private val io = BioKeyExecutors.singleLane("biokey-diagnostics")
    @Volatile private var file: File? = null
    @Volatile private var enabled = true
    /** Only touched on [io]. */
    private var linesInFile = 0
    /** The number ([logged]) of the newest entry the file holds. Only touched on [io]. */
    private var written = 0L
    /** The oldest line in the file, or null when it has none. Written only on [io]. */
    @Volatile private var oldestInFile: Entry? = null

    private val _version = MutableStateFlow(0)
    /** Changes whenever the log does, for screens showing it. */
    val version: StateFlow<Int> = _version.asStateFlow()

    /** Tests: waits until what's queued on the log's own thread (loading it, its on/off setting) is done. */
    @androidx.annotation.VisibleForTesting
    internal fun awaitIoForTests() {
        io.submit {}.get()
    }

    /**
     * Loads the saved log; call once the user's storage is unlocked. Before that, and before the
     * on/off setting is read (on the log's own thread), entries stay in memory only.
     */
    fun init(context: Context) {
        val app = context.applicationContext
        io.execute {
            val f = File(app.filesDir, FILE_NAME)
            val count = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)
            // Set and patched under the entries' lock, which log() stamps under: no entry logged
            // meanwhile can miss both.
            synchronized(entries) {
                boot = count
                // Logged before this was known (this process's start): they're from this boot.
                for (i in entries.indices) if (entries[i].boot == -1 && entries[i].elapsed > 0L) entries[i] = entries[i].copy(boot = count)
            }
            enabled = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)
            val saved = runCatching {
                if (!f.exists()) emptyList() else f.readLines().mapNotNull(::parse)
            }.getOrDefault(emptyList())
            val (kept, through) = synchronized(entries) {
                val early = entries.toList()
                entries.clear()
                if (enabled) {
                    entries.addAll(saved.takeLast(MAX_ENTRIES))
                    entries.addAll(early)
                    while (entries.size > MAX_ENTRIES) entries.removeFirst()
                }
                keptEntries()
            }
            file = f
            write(kept, through)
            _version.update { it + 1 }
        }
    }

    fun isEnabled(): Boolean = enabled

    /** Records [text] now. Cheap, safe from any thread. */
    fun log(text: String) {
        // Whatever the log's own switch: a replay compares what the engines decided.
        EngineTrace.record("o.log", text)
        if (!enabled) return
        // Stamped on the clocks it's aged on, which a changed date doesn't move.
        val at = TrustedClock.now()
        val net = TrustedClock.onNetworkTime()
        val since = SystemClock.elapsedRealtime()
        val entry: Entry
        synchronized(entries) {
            entry = Entry(at, AppText.cleanLog(text), since, boot, net)
            entries.addLast(entry)
            while (entries.size > MAX_ENTRIES) entries.removeFirst()
            val number = ++logged
            // Queued under the lock, so entries reach the file in the order they are numbered.
            io.execute {
                // Logged before init() found the log turned off: dropped there, never written.
                val f = file?.takeIf { enabled } ?: return@execute
                // Already in the file: a rewrite since it was logged wrote it.
                if (number <= written) return@execute
                if (oldestInFile?.let { isOld(it) } == true || linesInFile >= REWRITE_AT_LINES) {
                    rewrite()
                } else {
                    bestEffort { f.appendText(line(entry)) }
                    linesInFile++
                    written = number
                    if (oldestInFile == null) oldestInFile = entry
                }
            }
        }
        _version.update { it + 1 }
    }

    fun entries(): List<Entry> {
        val age = ageing()
        val kept = synchronized(entries) {
            entries.removeAll { isOld(it, age) }
            entries.toList()
        }
        // The file still holds lines that old: written afresh, on the log's own thread.
        if (oldestInFile?.let { isOld(it, age) } == true) io.execute { if (oldestInFile?.let { isOld(it) } == true) rewrite() }
        return kept
    }

    /** Number of non-expired entries currently kept, without allocating a snapshot list. */
    fun count(): Int {
        val age = ageing()
        val size = synchronized(entries) {
            entries.removeAll { isOld(it, age) }
            entries.size
        }
        if (oldestInFile?.let { isOld(it, age) } == true) io.execute { if (oldestInFile?.let { isOld(it) } == true) rewrite() }
        return size
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
        io.execute(::rewrite)
        _version.update { it + 1 }
    }

    fun setEnabled(context: Context, on: Boolean) {
        enabled = on
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_ENABLED, on) }
        if (on) log("Diagnostic log turned on") else clear()
    }

    /** Formats Android release, major/minor SDK level, and preview SDK for the report header. */
    internal fun formatAndroidVersion(
        releaseOrCodename: String,
        sdkInt: Int,
        sdkIntFull: Int = 0,
        previewSdkInt: Int = 0
    ): String {
        val minor = if (sdkInt >= Build.VERSION_CODES.BAKLAVA && sdkIntFull > 0) sdkIntFull % 100_000 else 0
        val api = if (minor > 0) "$sdkInt.$minor" else "$sdkInt"
        val preview = if (previewSdkInt > 0) ", preview $previewSdkInt" else ""
        return "Android $releaseOrCodename (API $api$preview)"
    }

    /**
     * Anonymized support summary safe to copy or paste into bug reports: never includes any
     * package names, app labels, profile names, or unlock timestamps.
     */
    fun anonymizedSummary(context: Context, engine: String): String {
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).let { "${it.versionName} (${it.longVersionCode})" }
        }.getOrDefault("?")
        val sdkFull = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) Build.VERSION.SDK_INT_FULL else 0
        val androidLabel = formatAndroidVersion(
            releaseOrCodename = Build.VERSION.RELEASE_OR_CODENAME,
            sdkInt = Build.VERSION.SDK_INT,
            sdkIntFull = sdkFull,
            previewSdkInt = Build.VERSION.PREVIEW_SDK_INT
        )
        val vault = runCatching { SecurityVault.getInstance(context) }.getOrNull()
        val lockedCount = vault?.getLockedPackages()?.size ?: 0
        val profileCount = vault?.profilesFlow?.value?.size ?: 0
        val biometricOnly = vault?.isBiometricOnly() ?: false
        val discreetCover = vault?.isDiscreetCoverEnabled() ?: false
        val relock = vault?.timeoutModeFlow?.value?.name ?: "?"
        val counts = entries().groupingBy { it.category() }.eachCount()
        return buildString {
            appendLine("BioKey support summary (anonymized)")
            appendLine("BioKey $version · $androidLabel · ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Engine: $engine · Default re-lock: $relock")
            appendLine("Locked apps: $lockedCount · Profiles: $profileCount · Hand-off: ${HandoffMode.isActive}")
            appendLine("Biometric-only: $biometricOnly · Discreet cover: $discreetCover")
            append("Log entries: ")
            append(Category.entries.joinToString(", ") { "${it.name.lowercase(Locale.ROOT)}=${counts[it] ?: 0}" })
        }
    }

    /** The whole log as text for sharing, newest last, with what's needed to read it. */
    fun report(context: Context, engine: String): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).let { "${it.versionName} (${it.longVersionCode})" }
        }.getOrDefault("?")
        val sdkFull = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) Build.VERSION.SDK_INT_FULL else 0
        val androidLabel = formatAndroidVersion(
            releaseOrCodename = Build.VERSION.RELEASE_OR_CODENAME,
            sdkInt = Build.VERSION.SDK_INT,
            sdkIntFull = sdkFull,
            previewSdkInt = Build.VERSION.PREVIEW_SDK_INT
        )
        return buildString {
            appendLine("BioKey diagnostic log")
            appendLine("BioKey $version · $androidLabel · ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Engine: $engine")
            appendLine()
            for (e in entries()) appendLine("${time.format(Date(e.at))}  ${e.text}")
        }
    }

    /**
     * Older than [MAX_AGE_MS] on a clock nobody can set: the clock since boot within a boot, the
     * network's time across one. Otherwise not aged (only [MAX_ENTRIES] applies): on the phone's
     * own clock, a date set ahead would empty the log.
     */
    private fun ageing() = UnlockAttempts.Ageing(boot, SystemClock.elapsedRealtime(), MAX_AGE_MS)

    private fun isOld(e: Entry, age: UnlockAttempts.Ageing = ageing()) = age.past(e.at, e.net, e.elapsed, e.boot)

    /** One line of the file: time, then "~elapsed,boot,net" (absent in older files), then the text. */
    private fun line(e: Entry) = "${e.at}\t~${e.elapsed},${e.boot},${if (e.net) 1 else 0}\t${e.text}\n"

    private fun parse(line: String): Entry? {
        val tab = line.indexOf('\t')
        if (tab <= 0) return null
        val at = line.substring(0, tab).toLongOrNull() ?: return null
        val rest = line.substring(tab + 1)
        if (rest.startsWith("~")) {
            val end = rest.indexOf('\t')
            val clocks = if (end > 0) rest.substring(1, end).split(',') else emptyList()
            if (clocks.size == 3) {
                return Entry(at, rest.substring(end + 1), clocks[0].toLongOrNull() ?: 0L, clocks[1].toIntOrNull() ?: -1, clocks[2] == "1")
            }
        }
        return Entry(at, rest)
    }

    /**
     * Forgets entries older than [MAX_AGE_MS] and copies the rest, with the number ([logged]) of
     * the newest entry logged so far. Call holding the entries lock.
     */
    private fun keptEntries(): Pair<List<Entry>, Long> {
        val age = ageing()
        entries.removeAll { isOld(it, age) }
        return entries.toList() to logged
    }

    /** Writes the kept entries over the file. Call on [io]; the lock is held only to copy them. */
    private fun rewrite() {
        val (kept, through) = synchronized(entries) { keptEntries() }
        write(kept, through)
    }

    /** Writes [kept], every entry up to number [through], over the file. On [io], outside the entries lock. */
    private fun write(kept: List<Entry>, through: Long) {
        val f = file ?: return
        bestEffort { f.writeText(kept.joinToString("", transform = ::line)) }
        linesInFile = kept.size
        written = through
        oldestInFile = kept.firstOrNull()
    }
}
