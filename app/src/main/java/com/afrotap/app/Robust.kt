package com.afrotap.app

import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.Cursor
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/**
 * V24 crash-proofing: one home for the guards every entry point shares —
 * import/download limits, filename sanitising, dedupe, plain errors,
 * corrupt-pref healing, atomic cache writes, backup export/restore,
 * polite pre-analysis, and interruption (call / headphone unplug) pause.
 * Plain messages only ("Offline" style), never exception text.
 */

const val MAX_SONG_MS = 15L * 60L * 1000L          // refuse songs over 15 minutes
const val MAX_FILE_BYTES = 150L * 1024L * 1024L    // refuse files over 150 MB
const val MIN_NOTES = 8                            // under this: "Could not find enough beats"

/** A refusal with a plain, user-safe message. */
class SongRejected(message: String) : Exception(message)

// ---------- V32 crash log + breadcrumb trail ----------
//
// The V20 handler wrote a bare stack trace to crash.log that
// nothing ever showed, so a race-entry crash left no evidence
// anyone could read. Now: the handler records time, thread,
// app version, exception + stack and the tail of a persisted
// breadcrumb trail (race launch steps write breadcrumbs, so
// the next crash shows exactly where it died); Settings shows
// a plain "Last crash" row with Share/Copy of the full text.
// Everything here is runCatching-guarded and allocation-light:
// it must work in a dying process, including after an OOM.

object CrashLog {
    @Volatile private var installed = false
    private val lock = Any()

    private fun crashFile(ctx: Context) = File(ctx.filesDir, "crash.log")
    private fun crumbFile(ctx: Context) = File(ctx.filesDir, "breadcrumbs.log")

    private fun stamp(ms: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date(ms))

    private fun version(ctx: Context): String = runCatching {
        @Suppress("DEPRECATION")
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode
            else pi.versionCode.toLong()
        "${pi.versionName ?: "?"} ($code)"
    }.getOrDefault("?")

    /** Install once, chaining the previous handler. Safe to call
     *  from every Activity onCreate (recreate must not re-wrap). */
    fun install(ctx: Context) {
        synchronized(lock) {
            if (installed) return
            installed = true
        }
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { record(app, t, e) }
            if (prev != null) prev.uncaughtException(t, e)
            else {
                // No platform handler to chain: the process must
                // still die, or a crashed thread leaves a zombie.
                runCatching { android.os.Process.killProcess(
                    android.os.Process.myPid()) }
                System.exit(2)
            }
        }
        breadcrumb(app, "app start v${version(app)}")
    }

    private fun record(ctx: Context, t: Thread, e: Throwable) {
        val now = System.currentTimeMillis()
        val crumbs = runCatching {
            crumbFile(ctx).takeIf { it.isFile }?.readLines()
                ?.takeLast(40)?.joinToString("\n")
        }.getOrNull().orEmpty()
        val stack = runCatching {
            android.util.Log.getStackTraceString(e)
        }.getOrDefault(e.toString()).take(12_000)
        val text = buildString {
            appendLine("AfroTap crash")
            appendLine("Time: ${stamp(now)}")
            appendLine("App: ${version(ctx)}")
            appendLine("Thread: ${t.name} (${t.id})")
            appendLine("Exception: ${e.javaClass.name}: ${e.message ?: ""}")
            appendLine()
            appendLine(stack)
            if (crumbs.isNotBlank()) {
                appendLine()
                appendLine("Breadcrumbs (oldest first):")
                appendLine(crumbs)
            }
        }
        // Direct write + sync: temp-file/rename machinery is
        // exactly what may fail in a dying/OOM process.
        FileOutputStream(crashFile(ctx)).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            runCatching { out.fd.sync() }
        }
        val summary = "${stamp(now)} · ${e.javaClass.simpleName}" +
            (e.message?.takeIf { it.isNotBlank() }
                ?.let { " · ${it.take(80)}" } ?: "") +
            " · ${t.name}"
        ctx.getSharedPreferences("afrotap", 0).edit()
            .putBoolean("crash_pending", true)
            .putString("crash_summary", summary)
            .commit()
    }

    /** One persisted launch step. Synchronous tiny append (the
     *  trail is worthless if the last step is still queued when
     *  the process dies); capped so it can never grow unbounded. */
    fun breadcrumb(ctx: Context, step: String) {
        runCatching {
            synchronized(lock) {
                val f = crumbFile(ctx)
                if (f.isFile && f.length() > 32_768) {
                    val tail = f.readLines().takeLast(60)
                    f.writeText(tail.joinToString("\n") + "\n")
                }
                FileOutputStream(f, true).use { out ->
                    out.write("${stamp(System.currentTimeMillis())} $step\n"
                        .toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            }
        }
    }

    /** Plain one-line summary for Settings, or null if no crash
     *  has been recorded (an old-format crash.log still counts). */
    fun summary(ctx: Context): String? {
        val saved = runCatching {
            ctx.getSharedPreferences("afrotap", 0)
                .getString("crash_summary", null)
        }.getOrNull()
        if (!saved.isNullOrBlank()) return saved
        return if (runCatching { crashFile(ctx).isFile &&
                crashFile(ctx).length() > 0 }.getOrDefault(false))
            "Crash recorded" else null
    }

    /** Full shareable text: the crash file, or null if none. */
    fun fullText(ctx: Context): String? = runCatching {
        crashFile(ctx).takeIf { it.isFile && it.length() > 0 }
            ?.readText()?.take(16_000)
    }.getOrNull()

    fun clear(ctx: Context) {
        runCatching { crashFile(ctx).delete() }
        runCatching {
            ctx.getSharedPreferences("afrotap", 0).edit()
                .remove("crash_summary").apply()
        }
    }

    /** V34: tail of the breadcrumb trail, or null if none. A
     *  native/OOM kill records no Java crash, so Settings shows
     *  this trail even when there is no crash.log — "no crash
     *  recorded" must never hide the last steps before a death
     *  (V33 race: opponent died entering the game, no log). */
    fun breadcrumbTail(ctx: Context, maxLines: Int = 12): String? =
        runCatching {
            crumbFile(ctx).takeIf { it.isFile && it.length() > 0 }
                ?.readLines()?.filter { it.isNotBlank() }
                ?.takeLast(maxLines)?.joinToString("\n")
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()

    /** Shareable trail text for the no-crash case. */
    fun trailText(ctx: Context): String? =
        breadcrumbTail(ctx, 60)?.let { tail ->
            "AfroTap trail (no crash recorded)\n" +
                "App: ${version(ctx)}\n\n" +
                "Breadcrumbs (oldest first):\n$tail"
        }

    /** Clear only the trail (Settings, no-crash case). */
    fun clearTrail(ctx: Context) {
        runCatching { crumbFile(ctx).delete() }
    }
}

// ---------- V34 version-change derived-cache purge ----------
//
// V33 race died on the opponent phone with no crash recorded;
// clearing data on both phones fixed it, relogin restored the
// account. Culprit: derived state written by old builds and
// never invalidated — every env/cover/chart/deep file and
// info_/fp_/tier/dna/bpm/pv pref from V14..V32 survived every
// update. Fix: remember the last-seen versionCode; when it
// changes (including the first V34 launch, which has no marker
// yet), purge DERIVED caches only and let them rebuild lazily
// on next play/race prep. Songs, account/session (sb_*),
// scores/stars, coins, unlocks, settings, playlists/favourites
// and the history DB are never touched. The deep model file is
// kept: it is size/hash-verified on use and costs a 9.9MB
// re-unpack; only per-song .deep pools go. yt_* identity maps
// are kept too — purging them would re-download duplicates.

// V43: info_/theme6_/genre_/hash_ stay — they are song identity,
// cover theme, genre/achievement state, not derived analysis.
// Purging them broke challenge refs and genre achievements.
private val DERIVED_PREF_PREFIXES = listOf(
    "fp_", "tier_", "tier_new_",
    "tier_classic_", "dna_", "bpm_", "pv_", "theme4_",
    "theme5_", "meta_engine_",
    "bad_", "dur_",
)
// deep_<song> is a legacy per-song flag; these three are not.
private val DERIVED_PREF_KEEP = setOf(
    "deep_analysis", "deep_running", "deep_user_off",
)

fun appVersionCode(ctx: Context): Long? = runCatching {
    @Suppress("DEPRECATION")
    val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
    if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode
    else pi.versionCode.toLong()
}.getOrNull()

/**
 * Purge derived caches iff the app version changed since the
 * last launch. Call synchronously in onCreate, before any
 * screen/backend read can serve a stale cache; the marker is
 * committed LAST, so a kill mid-purge simply re-purges next
 * launch (every step is idempotent). Returns true if purged.
 */
fun purgeDerivedCachesOnVersionChange(
    ctx: Context, sp: SharedPreferences,
): Boolean {
    val current = appVersionCode(ctx) ?: return false
    val stored = runCatching { sp.getLong("cache_version_code", -1L) }
        .getOrDefault(-1L)
    if (stored == current) return false
    var files = 0
    fun deleteFiles(dir: File, match: (String) -> Boolean) {
        runCatching {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && match(f.name) &&
                    runCatching { f.delete() }.getOrDefault(false))
                    files++
            }
        }
    }
    runCatching {
        // envelopes live loose in filesDir; songs/ is untouched
        deleteFiles(ctx.filesDir) { it.startsWith("env_") }
        // V43: cover thumbnails are PRESERVED across updates.
        // Purging covers/ made every disc/list thumbnail vanish
        // after each update (only prepareCover rebuilt them, and
        // list/home surfaces only loadThumb). A thumb is a pure
        // function of the song file, so it can never be stale in
        // a harmful way; only empty/corrupt stubs go, and
        // rebuildMissingCovers() regenerates anything missing.
        // tier28_ canonical tiers are likewise kept (above):
        // purging them made challenge creation fall back to
        // Normal/20,000 until re-analysis landed.
        deleteFiles(File(ctx.filesDir, "covers")) {
            File(File(ctx.filesDir, "covers"), it).length() == 0L
        }
        deleteFiles(File(ctx.filesDir, "charts")) { true }
        deleteFiles(File(ctx.filesDir, "deep")) {
            it.endsWith(".deep") || it == "model.tmp"
        }
        // voice/nuclei engine cache (Voice.kt, cacheDir/tmpdir)
        deleteFiles(File(ctx.cacheDir, "afrotap-engine-cache")) { true }
    }
    var prefs = 0
    runCatching {
        val ed = sp.edit()
        for (k in sp.all.keys) {
            val derived = DERIVED_PREF_PREFIXES.any { k.startsWith(it) } ||
                (k.startsWith("deep_") && k !in DERIVED_PREF_KEEP)
            if (derived) { ed.remove(k); prefs++ }
        }
        ed.apply()
    }
    // In-memory mirrors of the same derived state.
    runCatching { synchronized(cache) { cache.clear() } }
    runCatching { ChartCache.clear() }
    sp.edit().putLong("cache_version_code", current).commit()
    CrashLog.breadcrumb(ctx,
        "derived caches purged: v$stored -> v$current " +
            "($files files, $prefs prefs)")
    return true
}

/** Map any failure to a plain message; never leak exception text to the UI. */
fun plainError(e: Throwable, fallback: String): String = when {
    e is SongRejected -> e.message ?: fallback
    e is SecurityException -> "Permission denied"
    e is IOException && (e.message?.contains("No space", true) == true ||
        e.message?.contains("ENOSPC", true) == true) -> "Not enough storage"
    e is OutOfMemoryError -> "Not enough memory"
    else -> fallback
}

// ---------- filenames, storage, probing ----------

/**
 * Make a display name safe to save: no path separators or shell/FS-hostile
 * characters (/ ? % * : | " < > \), no control chars, no leading dots,
 * capped length, extension kept only if it looks like one.
 */
fun sanitiseSongFileName(raw: String?): String {
    val leaf = (raw ?: "").substringAfterLast('/').substringAfterLast('\\').trim()
    val dot = leaf.lastIndexOf('.')
    var base = if (dot > 0) leaf.substring(0, dot) else leaf
    var ext = if (dot > 0) leaf.substring(dot + 1) else ""
    if (ext.length > 5 || ext.any { !it.isLetterOrDigit() }) { base = leaf; ext = "" }
    base = base.replace(Regex("""[/\\?%*:|"<>]"""), " ")
        .replace(Regex("""[\u0000-\u001F\u007F]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim().trim('.').trim()
        .take(100).trim()
    if (base.isEmpty()) base = "song_${System.currentTimeMillis()}"
    return if (ext.isEmpty()) base else "$base.${ext.lowercase()}"
}

fun freeBytes(dir: File): Long = try {
    dir.mkdirs(); StatFs(dir.absolutePath).availableBytes
} catch (e: Throwable) { Long.MAX_VALUE }

/** Hard stop before spending bytes we cannot store (keeps a small margin). */
fun ensureFreeSpace(dir: File, needed: Long) {
    if (needed > 0 && freeBytes(dir) < needed + 8L * 1024 * 1024)
        throw SongRejected("Not enough storage")
}

/** Soft warning threshold for the download confirm. */
fun lowStorage(dir: File, needed: Long): Boolean =
    freeBytes(dir) < maxOf(needed * 2, 300L * 1024 * 1024)

fun fmtMbPlain(bytes: Long): String = "%.0f MB".format(bytes / 1048576.0)

/**
 * Duration in ms if the file has a readable audio track, else null.
 * MediaExtractor first (what decode() will use), retriever as fallback.
 */
fun probeAudioMs(f: File): Long? {
    if (!f.isFile || f.length() == 0L) return null
    val ex = MediaExtractor()
    try {
        ex.setDataSource(f.absolutePath)
        for (i in 0 until ex.trackCount) {
            val m = ex.getTrackFormat(i)
            val mime = try { m.getString(MediaFormat.KEY_MIME) } catch (e: Throwable) { null }
            if (mime?.startsWith("audio/") == true) {
                val us = if (m.containsKey(MediaFormat.KEY_DURATION))
                    try { m.getLong(MediaFormat.KEY_DURATION) } catch (e: Throwable) { 0L } else 0L
                if (us > 0) return us / 1000
                return retrieverMs(f) ?: 0L // audio track exists, length unknown
            }
        }
        return null // no audio track: corrupt or not a song
    } catch (e: Throwable) {
        return retrieverMs(f)
    } finally {
        try { ex.release() } catch (e: Throwable) {}
    }
}

private fun retrieverMs(f: File): Long? {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(f.absolutePath)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
    } catch (e: Throwable) { null } finally {
        try { r.release() } catch (e: Throwable) {}
    }
}

/** Import/download gate: size, readable audio, 15-minute cap. Plain refusals. */
fun validateSongFile(f: File) {
    if (!f.isFile || f.length() == 0L) throw SongRejected("Could not read that song")
    if (f.length() > MAX_FILE_BYTES) throw SongRejected("File too large — over 150 MB")
    val ms = probeAudioMs(f) ?: throw SongRejected("Could not read that song")
    if (ms > MAX_SONG_MS) throw SongRejected("Song too long — over 15 minutes")
}

fun sha256Of(f: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    f.inputStream().buffered().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf); if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Same song already in the library? Size first (cheap), then SHA-256 —
 * hashes are cached in prefs ("hash_<name>") so repeat checks stay cheap.
 * [candidate] itself (by name) is never its own duplicate.
 */
fun findDuplicate(ctx: Context, sp: SharedPreferences, candidate: File, hash: String): File? {
    val size = candidate.length()
    for (other in listSongs(ctx)) {
        if (other.name == candidate.name || other.length() != size) continue
        val known = runCatching { sp.getString("hash_${other.name}", null) }.getOrNull()
        val otherHash = known ?: runCatching { sha256Of(other) }.getOrNull()
            ?.also { sp.edit().putString("hash_${other.name}", it).apply() }
        if (otherHash == hash) return other
    }
    return null
}

/** First free name for [sanitised] in [dir]: "Song.mp3", "Song (2).mp3", ... */
fun uniqueSongFile(dir: File, sanitised: String): File {
    var dest = File(dir, sanitised)
    if (!dest.exists()) return dest
    val dot = sanitised.lastIndexOf('.')
    val base = if (dot > 0) sanitised.substring(0, dot) else sanitised
    val ext = if (dot > 0) sanitised.substring(dot) else ""
    var n = 2
    while (dest.exists()) dest = File(dir, "$base (${n++})$ext")
    return dest
}

/**
 * Move [part] onto [dest] without a window where a crash leaves a
 * truncated song: same-filesystem rename first; copy fallback goes via a
 * temp name and renames again. [part] is deleted on success either way.
 */
fun atomicMove(part: File, dest: File) {
    if (part.renameTo(dest)) return
    val tmp = File(dest.parentFile, dest.name + ".tmp")
    try {
        FileOutputStream(tmp).use { out ->
            part.inputStream().buffered().use { it.copyTo(out) }
            out.flush(); try { out.fd.sync() } catch (e: Throwable) {}
        }
        if (!tmp.renameTo(dest)) throw IOException("rename failed")
        part.delete()
    } catch (e: Throwable) {
        tmp.delete(); throw e
    }
}

/** Write a cache file via temp + rename, so a kill mid-write keeps the old copy. */
fun writeAtomically(dest: File, write: (OutputStream) -> Unit) {
    dest.parentFile?.mkdirs()
    val tmp = File(dest.parentFile, dest.name + ".tmp")
    try {
        FileOutputStream(tmp).use { out ->
            write(out); out.flush()
            try { out.fd.sync() } catch (e: Throwable) {}
        }
        if (!tmp.renameTo(dest)) { tmp.delete(); throw IOException("rename failed") }
    } catch (e: Throwable) {
        tmp.delete(); throw e
    }
}

// ---------- import from phone ----------

class ImportResult(val file: File, val duplicate: Boolean)

/**
 * Copy a picked song into the library, crash-proof:
 * size checked before and during the copy, written to a .part file and
 * renamed only after it validates (readable audio, <=15 min, <=150 MB),
 * filename sanitised, exact duplicates deduped to the existing copy.
 * Any failure deletes the partial file. Throws [SongRejected] (plain).
 */
fun importSongFile(ctx: Context, sp: SharedPreferences, uri: Uri): ImportResult {
    var displayName: String? = null
    var declaredSize = -1L
    try {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (ni >= 0) displayName = c.getString(ni)
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                if (si >= 0 && !c.isNull(si)) declaredSize = c.getLong(si)
            }
        }
    } catch (e: SecurityException) {
        throw SongRejected("Permission denied")
    } catch (e: Throwable) { /* name/size are hints; the copy still decides */ }
    if (declaredSize > MAX_FILE_BYTES) throw SongRejected("File too large — over 150 MB")
    val dir = songDir(ctx)
    if (declaredSize > 0) ensureFreeSpace(dir, declaredSize)
    val part = File(dir, ".import-${System.currentTimeMillis()}.part")
    try {
        val input = try {
            ctx.contentResolver.openInputStream(uri)
        } catch (e: SecurityException) {
            throw SongRejected("Permission denied")
        } ?: throw SongRejected("Could not read that song")
        var copied = 0L
        // V28: hash while copying — no second full read of the file,
        // and an exact duplicate is known the moment the copy lands.
        val digest = MessageDigest.getInstance("SHA-256")
        input.buffered().use { inp ->
            FileOutputStream(part).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buf); if (n < 0) break
                    copied += n
                    if (copied > MAX_FILE_BYTES)
                        throw SongRejected("File too large — over 150 MB")
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
                out.flush(); try { out.fd.sync() } catch (e: Throwable) {}
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        // Exact duplicate first: the existing copy already validated,
        // so skip the probe (and all analysis) entirely.
        findDuplicate(ctx, sp, part, hash)?.let { existing ->
            part.delete()
            return ImportResult(existing, duplicate = true)
        }
        validateSongFile(part)
        val dest = uniqueSongFile(dir, sanitiseSongFileName(displayName))
        atomicMove(part, dest)
        sp.edit().putString("hash_${dest.name}", hash).apply()
        return ImportResult(dest, duplicate = false)
    } catch (e: SongRejected) {
        part.delete(); throw e
    } catch (e: Throwable) {
        part.delete()
        throw SongRejected(plainError(e, "Could not save that song"))
    }
}

// ---------- corrupt saved entries ----------

/**
 * Heal poisoned prefs at startup (the "cur" String-vs-Int crash-loop is
 * the precedent): entries whose stored type no longer matches what the
 * code reads, and score/shuffle strings that no longer parse, are
 * removed — the song list and profile then read clean defaults instead
 * of crashing. Backend session keys (sb_*) are left to Backend.
 */
fun healPrefs(sp: SharedPreferences) {
    val all = try { sp.all } catch (e: Throwable) { return }
    val ed = sp.edit(); var changed = false
    fun drop(k: String) { ed.remove(k); changed = true }
    // V26: a uid with no tokens and no friend code is a poisoned
    // partial session — drop it so a fresh guest can connect/link.
    if (all["sb_uid"] != null && all["sb_access"] == null &&
        all["sb_refresh"] == null && all["sb_code"] == null) drop("sb_uid")
    for ((k, v) in all) {
        if (k.startsWith("sb_")) continue
        val want = expectedPrefType(k)
        if (want != null) {
            val ok = when (want) {
                'i' -> v is Int
                'l' -> v is Long
                'f' -> v is Float && v.isFinite()
                'b' -> v is Boolean
                's' -> v is String
                else -> v is Set<*> && v.all { it is String }
            }
            if (!ok) { drop(k); continue }
        }
        // value-level corruption in the pipe-encoded score entries
        when {
            k.startsWith("s5_") || k.startsWith("best_") -> {
                val p = (v as? String)?.split("|")
                if (p == null || p.size < 2 ||
                    p[0].toIntOrNull() == null || p[1].toIntOrNull() == null) drop(k)
            }
            k.startsWith("sh_") -> {
                val p = (v as? String)?.split("|")
                if (p == null || p.size < 4 || p.take(4).any { it.toIntOrNull() == null }) drop(k)
            }
            k == "off" || k.startsWith("off_") -> {
                val n = v as? Int
                if (n != null && n !in -1000..1000) { ed.putInt(k, n.coerceIn(-500, 500)); changed = true }
            }
        }
    }
    if (changed) ed.apply()
}

/** Expected stored type for known keys: i/l/f/b/s/set, null = leave alone. */
private fun expectedPrefType(k: String): Char? = when {
    k == "pl_names" || k == "pname" || k == "chart_engine" || k == "daily" ||
        k == "group_name" || k == "hero" || k == "showcase" ||
        k == "crash_summary" ||
        // V35 run marking (MainActivity play criteria)
        k == "run_id" || k == "run_song" || k == "run_counted_id" ||
        k == "v13_season_claimed" || k == "yt_part" -> 's'
    k.startsWith("info_") || k.startsWith("theme") || k.startsWith("dna_") ||
        k.startsWith("fp_") || k.startsWith("dur_") ||
        k.startsWith("genre_") || k.startsWith("meta_engine_") ||
        k.startsWith("ms_") || k.startsWith("yt_") || k.startsWith("hash_") ||
        k.startsWith("bad_") || k.startsWith("v13_equip_") ||
        k.startsWith("s5_") || k.startsWith("best_") || k.startsWith("sh_") -> 's'
    k == "fav_songs" || k == "sec" || k == "v13_owned" || k == "v13_grants" ||
        k == "v13_challenges" || k == "notif_cleared_ids" -> 't' // set
    (k.startsWith("pl_") || k.startsWith("bdg_") ||
        k.startsWith("v16_gf_") || k.startsWith("v17_gf_")) &&
        !k.endsWith("_done") && !k.endsWith("_stars") -> 't'
    k == "streakDay" || k == "streakClaimDay" ||
        k == "cache_version_code" ||
        k == "notif_cleared_before_ms" -> 'l'
    k == "secs" || k.startsWith("pv_") || k.startsWith("bpm_") -> 'f'
    k in BOOLEAN_PREFS || k.startsWith("deep_") || k.startsWith("set_seen_") ||
        k.startsWith("d_combo_") || k.startsWith("d_clean_") ||
        k.startsWith("last_counted_onehand_") ||
        k.startsWith("group_mig") || k.endsWith("_gf_done") -> 'b'
    k in INT_PREFS || k.startsWith("tier28_") || k.startsWith("tier_") || k.startsWith("tier_new_") ||
        k.startsWith("tier_classic_") || k.startsWith("plays_") ||
        k.startsWith("onehand_plays_") ||
        k.startsWith("d_plays_") || k.startsWith("w_plays_") ||
        k.startsWith("off_") || k.startsWith("a_") -> 'i'
    else -> null
}

private val BOOLEAN_PREFS = setOf(
    "boot_dirty", "crash_pending", "deep_analysis", "deep_running",
    "deep_user_off", "hist_bf1", "m50", "pv", "seen_how", "sfx", "two",
    "vib", "v23_deep_restore", "backup_restored_notice", "a_full", "a_shuffle",
    // V35 run marking + notification clear-all
    "run_onehand", "run_race", "notif_clear_pending",
)
private val INT_PREFS = setOf(
    "avatar", "banner", "banner_id", "cassette", "cur", "fin", "frame",
    "group", "legacy_stars_bonus", "nameplate", "off", "plays", "skin",
    "stars_total_floor", "streak", "tap", "trail", "v13_coins",
    "v13_coins_earned", "v16_gate_stars", "v16_gf_stars", "v17_gf_stars",
    "vinyl", "xp", "onehand_plays",
)

// ---------- unreadable-song marker (stop retrying decode every visit) ----------

private fun badStamp(f: File) = "${f.length()}|${f.lastModified()}"
fun isBadSong(sp: SharedPreferences, f: File): Boolean =
    runCatching { sp.getString("bad_${f.name}", null) }.getOrNull() == badStamp(f)
fun markBadSong(sp: SharedPreferences, f: File) {
    sp.edit().putString("bad_${f.name}", badStamp(f)).apply()
}
fun clearBadSong(sp: SharedPreferences, name: String) {
    sp.edit().remove("bad_$name").apply()
}

// ---------- analysis / chart caches shared by open() and pre-analysis ----------

/** Analysis cache without holding a lock across the analysis itself.
 *  V32: bounded. The cache was an unbounded HashMap retaining
 *  every analysed song's envelopes/candidates for the whole
 *  process — on the race joiner's phone (download + identity +
 *  preparation analyses) that retained heap is exactly what an
 *  entry-time allocation then fails against. Four entries keep
 *  the working set (current song + neighbours); a Launch holds
 *  its own Analysis reference, so eviction can never pull a
 *  chart out from under a run. */
fun cachedAnalysis(name: String, newEngine: Boolean, compute: () -> Analysis): Analysis {
    val key = analysisKey(name, newEngine)
    synchronized(cache) { cache[key]?.let { return it } }
    val a = compute()
    synchronized(cache) {
        val kept = cache.getOrPut(key) { a }
        // V34 race diet: while a race room is open the working
        // set is the race song (+1 spare), not four analyses.
        val cap = if (PreAnalyse.raceActive) 2 else 4
        while (cache.size > cap) {
            val evict = cache.keys.firstOrNull { it != key } ?: break
            cache.remove(evict)
        }
        return kept
    }
}

/** Deep separation is single-flight: pre-analysis and open() never overlap. */
private val deepLock = Any()
fun deepPoolLocked(ctx: Context, name: String, p: Pcm, progress: (Int) -> Unit) =
    synchronized(deepLock) { Separation.deepPool(ctx, name, p, progress) }

/**
 * Built charts, keyed by everything that changes them (file identity,
 * engine, two-hands, tier, deep pool used). GameScreen copies notes
 * before play, so sharing the list is safe.
 */
object ChartCache {
    private val map = LinkedHashMap<String, List<Note>>()
    fun key(f: File, newEngine: Boolean, twoHands: Boolean, tier: Int, deepUsed: Boolean) =
        // V29 auto35: engine/deep params are legacy and ignored, so
        // a stale Classic/New-keyed chart can never be served.
        "${f.name}|${f.length()}|${f.lastModified()}|auto35" +
            "|${if (twoHands) "two" else "one"}|$tier"
    @Synchronized fun get(key: String): List<Note>? = map[key]
    @Synchronized fun put(key: String, notes: List<Note>) {
        map[key] = notes
        while (map.size > 6) map.remove(map.keys.first())
    }
    @Synchronized fun forget(name: String) { map.keys.removeAll { it.startsWith("$name|") } }
    @Synchronized fun clear() { map.clear() }
    /** V34 race diet: keep only the most recent [keep] charts. */
    @Synchronized fun trimTo(keep: Int) {
        while (map.size > keep) map.remove(map.keys.first())
    }
}

// ---------- polite pre-analysis on add/download ----------

/**
 * One song at a time, in the background, no UI: decode, analyse, voice
 * track, deep pool, meta (tier/dna/preview) and the built chart all land
 * in the same caches open() reads, so first play skips the loading wait.
 * Cancellable internally (song deleted); failures are silent and mark
 * the song bad so nothing retries in a loop.
 */
object PreAnalyse {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = Mutex()
    private val queued = HashSet<String>()
    private val cancelled = HashSet<String>()
    @Volatile private var current: String? = null

    /** V32: a race room is open. Background pre-analysis is
     *  polite work; race preparation/countdown is not. While a
     *  race is open, queued pre-analysis does not start and a
     *  running one stops at the next stage boundary — a freshly
     *  downloaded joiner song was being decoded/analysed by
     *  pre-analysis AND race preparation at once (two full PCMs,
     *  joiner-only), and cancel() could only stop queued work.
     *  Skipped songs fill the same caches on first play/race
     *  preparation, so nothing is lost but the head start. */
    private val raceRooms = java.util.concurrent.atomic.AtomicInteger(0)
    val raceActive: Boolean get() = raceRooms.get() > 0
    fun raceEnter() {
        raceRooms.incrementAndGet()
        // V34 race memory diet: entering a room sheds retained
        // heap before preparation/countdown allocate theirs.
        // Analysis cache keeps only the most-recently-used entry
        // (access-ordered map, MainActivity); a Launch already
        // holding its Analysis is unaffected by eviction, and a
        // shed song simply re-analyses on next play. Charts
        // likewise keep the latest one. Cover bitmaps are shed
        // by MainActivity when the race screen opens.
        runCatching {
            synchronized(cache) {
                while (cache.size > 1) cache.remove(cache.keys.first())
            }
        }
        runCatching { ChartCache.trimTo(1) }
    }
    fun raceExit() {
        raceRooms.updateAndGet { maxOf(0, it - 1) }
    }

    fun enqueue(ctx: Context, sp: SharedPreferences, file: File) {
        val app = ctx.applicationContext
        synchronized(queued) { if (!queued.add(file.name)) return }
        scope.launch {
            gate.withLock {
                try {
                    delay(1200) // let the add/download UI settle first
                    if (synchronized(cancelled) { file.name in cancelled }) return@withLock
                    current = file.name
                    runCatching { analyse(app, sp, file) }
                } finally {
                    current = null
                    synchronized(queued) { queued.remove(file.name) }
                    synchronized(cancelled) { cancelled.remove(file.name) }
                }
            }
        }
    }

    fun cancel(name: String) {
        synchronized(cancelled) { cancelled.add(name) }
        // only interrupt separation we own, never open()'s
        if (current == name) Separation.cancelRequested = true
    }

    private fun analyse(ctx: Context, sp: SharedPreferences, f: File) {
        if (raceActive) return // race owns the phone; see raceActive
        if (!f.isFile || isBadSong(sp, f)) return
        try {
            validateSongFile(f)
        } catch (e: SongRejected) {
            markBadSong(sp, f); return
        }
        val newEngine = false // V29 auto engine
        val two = sp.getBoolean("two", true)
        val metaDone = storedNaturalTier(sp, f.name) in 0..2 && sp.contains("pv_${f.name}")
        val tierKnown = storedNaturalTier(sp, f.name)
        if (metaDone && tierKnown in 0..2 &&
            ChartCache.get(ChartCache.key(f, newEngine, two, tierKnown,
                false)) != null) return
        if (synchronized(cancelled) { f.name in cancelled }) return
        val p = try {
            decode(f)
        } catch (e: Throwable) {
            markBadSong(sp, f); return
        }
        // Stage boundaries: a cancel / race opening mid-decode
        // stops here instead of stacking analysis + voice +
        // chart + cover on top of race preparation.
        if (raceActive || synchronized(cancelled) { f.name in cancelled }) return
        clearBadSong(sp, f.name)
        envelopeFor(ctx, f, p)
        if (raceActive || synchronized(cancelled) { f.name in cancelled }) return
        val a0 = cachedAnalysis(f.name, newEngine) { analyze(p, newEngine) }
        val a = a0.trimmed(crescendoEnd(a0, newEngine))
        if (raceActive || synchronized(cancelled) { f.name in cancelled }) return
        val voice = sustainTrack(p) {}
        // V28 canonical tier, identical derivation to buildLaunch.
        val tier = canonicalTier(a, voice)
        val sec = sections(a0).maxByOrNull { it.energy }
        saveDna(sp, f.name, a0)
        storeSongTier(sp, f.name, tier)
        sp.edit().putFloat("bpm_${f.name}", a.bpm.toFloat())
            .putFloat("pv_${f.name}", (sec?.start ?: (a0.dur * .3)).toFloat())
            .apply()
        if (raceActive || synchronized(cancelled) { f.name in cancelled }) return
        // Deep separation no longer feeds the chart (V25) and the
        // V28 tier sweep may walk the whole library — pre-analysis
        // never runs it. Chart is identical without the pool.
        val chart = autoChart(a, voice, tier, twoHandsChart = two).notes
        ChartCache.put(ChartCache.key(f, newEngine, two, tier, false), chart)
        runCatching { prepareCover(ctx, f) }
    }
}

// ---------- interruption: incoming call / headphone unplug ----------

/**
 * Holds audio focus for a run; any loss (call, another app, duck) calls
 * [onLoss] so the game auto-pauses instead of failing. Focus is only
 * requested while the game screen is up.
 */
class AudioFocusGuard(ctx: Context, private val onLoss: () -> Unit) {
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var request: AudioFocusRequest? = null
    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) onLoss()
    }

    fun request() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setWillPauseWhenDucked(true)
                    .setOnAudioFocusChangeListener(listener, Handler(Looper.getMainLooper()))
                    .build()
                request = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(listener, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN)
            }
        }
    }

    fun abandon() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) request?.let { am.abandonAudioFocusRequest(it) }
            else @Suppress("DEPRECATION") am.abandonAudioFocus(listener)
        }
        request = null
    }
}

/** Headphone unplug / Bluetooth drop broadcast -> auto-pause. Returns the receiver to unregister. */
fun registerNoisyReceiver(ctx: Context, onNoisy: () -> Unit): BroadcastReceiver {
    val r = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { onNoisy() }
    }
    runCatching {
        ctx.registerReceiver(r, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }
    return r
}

fun unregisterReceiverQuietly(ctx: Context, r: BroadcastReceiver) {
    runCatching { ctx.unregisterReceiver(r) }
}

// ---------- backup export / restore (one file) ----------

private val BACKUP_TABLES = listOf("attempts", "unlocks", "missions")
private fun backupExcluded(k: String) =
    k.startsWith("sb_") || k == "boot_dirty" || k == "crash_pending" ||
        k == "crash_summary" || k == "cache_version_code" ||
        k == "deep_running" || k == "yt_part" || k == "backup_restored_notice"

/**
 * One JSON file: profile, scores, settings, playlists (all prefs except
 * backend session/transient keys) plus play history rows. Songs
 * themselves are not in the backup.
 */
fun exportBackup(ctx: Context, sp: SharedPreferences): String {
    val prefs = JSONObject()
    for ((k, v) in sp.all) {
        if (backupExcluded(k)) continue
        val entry = when (v) {
            is String -> JSONObject().put("t", "s").put("v", v)
            is Int -> JSONObject().put("t", "i").put("v", v)
            is Long -> JSONObject().put("t", "l").put("v", v)
            is Float -> if (v.isFinite()) JSONObject().put("t", "f").put("v", v.toDouble()) else null
            is Boolean -> JSONObject().put("t", "b").put("v", v)
            is Set<*> -> JSONObject().put("t", "set")
                .put("v", JSONArray(v.filterIsInstance<String>()))
            else -> null
        }
        if (entry != null) prefs.put(k, entry)
    }
    val history = JSONObject()
    val db = HistoryDb.get(ctx).readableDatabase
    for (table in BACKUP_TABLES) {
        val rows = JSONArray()
        db.rawQuery("SELECT * FROM $table", null).use { c ->
            while (c.moveToNext()) {
                val row = JSONObject()
                for (i in 0 until c.columnCount) {
                    val name = c.getColumnName(i)
                    when (c.getType(i)) {
                        Cursor.FIELD_TYPE_INTEGER -> row.put(name, c.getLong(i))
                        Cursor.FIELD_TYPE_FLOAT -> row.put(name, c.getDouble(i))
                        Cursor.FIELD_TYPE_STRING -> row.put(name, c.getString(i))
                        Cursor.FIELD_TYPE_NULL -> row.put(name, JSONObject.NULL)
                        else -> { /* blobs are not part of history */ }
                    }
                }
                rows.put(row)
            }
        }
        history.put(table, rows)
    }
    return JSONObject()
        .put("app", "afrotap-backup")
        .put("version", 1)
        .put("exportedAt", System.currentTimeMillis())
        .put("prefs", prefs)
        .put("history", history)
        .toString()
}

/**
 * Restore a backup file. Everything is validated before anything is
 * written; history swaps inside one transaction; prefs replace in one
 * commit (backend session keys are preserved and never imported).
 * Throws [SongRejected] with a plain message on a bad file.
 */
fun restoreBackup(ctx: Context, sp: SharedPreferences, text: String) {
    val root = try {
        JSONObject(text)
    } catch (e: Throwable) {
        throw SongRejected("Not an AfroTap backup")
    }
    if (root.optString("app") != "afrotap-backup" || root.optInt("version", -1) != 1)
        throw SongRejected("Not an AfroTap backup")
    val prefsObj = root.optJSONObject("prefs") ?: throw SongRejected("Not an AfroTap backup")
    if (prefsObj.length() > 20_000) throw SongRejected("Not an AfroTap backup")
    // validate prefs first
    val restored = ArrayList<Pair<String, Any>>()
    val keys = prefsObj.keys()
    while (keys.hasNext()) {
        val k = keys.next()
        if (backupExcluded(k)) continue
        val e = prefsObj.optJSONObject(k) ?: continue
        val value: Any = when (e.optString("t")) {
            "s" -> e.optString("v")
            "i" -> e.optInt("v")
            "l" -> e.optLong("v")
            "f" -> e.optDouble("v").toFloat()
            "b" -> e.optBoolean("v")
            "set" -> {
                val arr = e.optJSONArray("v") ?: JSONArray()
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotEmpty() } }
                    .toSet()
            }
            else -> continue
        }
        if (value is Float && !value.isFinite()) continue
        restored.add(k to value)
    }
    // validate history rows (scalar values only) before touching the DB
    val historyObj = root.optJSONObject("history")
    val tableRows = HashMap<String, List<JSONObject>>()
    if (historyObj != null) for (table in BACKUP_TABLES) {
        val arr = historyObj.optJSONArray(table) ?: continue
        if (arr.length() > 100_000) throw SongRejected("Not an AfroTap backup")
        val rows = ArrayList<JSONObject>(arr.length())
        for (i in 0 until arr.length()) {
            val row = arr.optJSONObject(i) ?: throw SongRejected("Not an AfroTap backup")
            val cols = row.keys()
            while (cols.hasNext()) {
                val v = row.opt(cols.next())
                if (v != null && v != JSONObject.NULL && v !is Number &&
                    v !is String && v !is Boolean)
                    throw SongRejected("Not an AfroTap backup")
            }
            rows.add(row)
        }
        tableRows[table] = rows
    }
    // history: one transaction, known columns only
    val db = HistoryDb.get(ctx).writableDatabase
    db.beginTransaction()
    try {
        for ((table, rows) in tableRows) {
            val columns = HashSet<String>()
            db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                while (c.moveToNext()) columns.add(c.getString(1))
            }
            if (columns.isEmpty()) continue
            db.delete(table, null, null)
            for (row in rows) {
                val values = ContentValues()
                val cols = row.keys()
                while (cols.hasNext()) {
                    val col = cols.next()
                    if (col !in columns) continue
                    when (val v = row.opt(col)) {
                        null, JSONObject.NULL -> values.putNull(col)
                        is Boolean -> values.put(col, if (v) 1 else 0)
                        is Int -> values.put(col, v)
                        is Long -> values.put(col, v)
                        is Double -> values.put(col, v)
                        is Number -> values.put(col, v.toDouble())
                        is String -> values.put(col, v)
                    }
                }
                if (values.size() > 0) db.insert(table, null, values)
            }
        }
        db.setTransactionSuccessful()
    } catch (e: Throwable) {
        throw SongRejected("Could not restore backup")
    } finally {
        db.endTransaction()
    }
    // prefs: replace everything except preserved session/transient keys
    val preserved = sp.all.filterKeys { backupExcluded(it) }
    val ed = sp.edit().clear()
    for ((k, v) in preserved) putAny(ed, k, v)
    for ((k, v) in restored) putAny(ed, k, v)
    if (!ed.commit()) throw SongRejected("Could not restore backup")
    healPrefs(sp)
    // in-memory mirrors must re-read restored values
    xpState = -1
    showcaseState = null
    synchronized(cache) { cache.clear() }
    ChartCache.clear()
}

/**
 * Logout / delete-account local reset: account progress leaves
 * this phone (scores, stars, coins, unlocks, equips, missions,
 * history, session) so the fresh guest inherits nothing and no
 * coin balance can seed twice. Songs, song identity/caches,
 * playlists, favourites, settings, calibration and tutorial
 * state stay — the library is the player's, not the account's.
 */
fun resetLocalAccount(ctx: Context, sp: SharedPreferences) {
    val keepExact = setOf(
        "cache_version_code", "off", "vib", "sfx", "two", "pv",
        "tutorial_done", "seen_how", "calibration_intro_done",
        "save_prompt_seen", "gh_star_prompted", "deep_analysis",
        "deep_user_off", "fav_songs", "pl_names", "group_name",
        "cur", "secs", "hist_bf1",
    )
    val keepPrefixes = listOf(
        "info_", "theme", "genre_", "hash_", "tier28_", "tier_",
        "dna_", "bpm_", "pv_", "fp_", "dur_", "meta_engine_",
        "bad_", "pl_", "off_", "ms_",
    )
    fun keep(k: String): Boolean =
        k in keepExact || keepPrefixes.any { k.startsWith(it) } ||
            (k.startsWith("yt_") && k != "yt_part")
    val preserved = sp.all.filterKeys { keep(it) }
    val ed = sp.edit().clear()
    for ((k, v) in preserved) putAny(ed, k, v)
    ed.commit()
    runCatching {
        val db = HistoryDb.get(ctx).writableDatabase
        for (table in BACKUP_TABLES) db.delete(table, null, null)
    }
    xpState = -1
    showcaseState = null
    bannerState = -1
    v41DecorState = null
    V13Coins.state = 0
    v41EquipRev++
    synchronized(cache) { cache.clear() }
    ChartCache.clear()
}

private fun putAny(ed: SharedPreferences.Editor, k: String, v: Any?) {
    when (v) {
        is String -> ed.putString(k, v)
        is Int -> ed.putInt(k, v)
        is Long -> ed.putLong(k, v)
        is Float -> ed.putFloat(k, v)
        is Boolean -> ed.putBoolean(k, v)
        is Set<*> -> ed.putStringSet(k, v.filterIsInstance<String>().toSet())
    }
}
