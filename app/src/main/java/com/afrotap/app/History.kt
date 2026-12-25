package com.afrotap.app

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** One play (finished or failed). Records, stats, achievements and missions are all computed from these rows. */
class Attempt(
    val id: Long, val ts: Long, val song: String, val tier: Int, val score: Int, val maxScore: Int, val pct: Double, val stars: Int,
    val perfect: Int, val great: Int, val ok: Int, val miss: Int, val maxCombo: Int, val minHp: Int, val fever: Int, val swipes: Int,
    val notes: Int, val holds: Int, val swipeNotes: Int, val early: Int, val late: Int, val meanMs: Double, val sdMs: Double,
    val hist: IntArray, val failed: Boolean, val durSec: Double, val bpm: Double, val legacy: Boolean,
    val perfectSwipes: Int = 0,
    // V35 (DB v5): play-criteria + one-hand mark + badge state.
    val counted: Boolean = true, val oneHand: Boolean = false,
    val perfectHolds: Int = 0, val feverStreak: Int = 0,
    val shieldUnused: Boolean = false, val shieldUsedAt: Double = -1.0,
    val lastNoteJudge: Int = -1, val comebackNoteJudge: Int = -1,
    val genre: String = "", val songDur: Double = 0.0,
)

/**
 * V35 play criteria — the ONE source every play count reads:
 * a finished song always counts; a failed run counts only
 * once it reached 25% of the song OR 30 seconds, whichever
 * came first. Losing/spamming after the first note banks
 * score/stars as before but never inflates plays, top songs,
 * missions, achievements or totals. History totals/rows,
 * Game.countedPlay and any prefs play counter must all gate
 * on this function, never re-derive the rule.
 */
fun isCountedPlay(playedSec: Double, songDur: Double, failed: Boolean): Boolean =
    !failed || playedSec >= 30.0 ||
        (songDur > 0.0 && playedSec >= songDur * .25)

/** V35 badge/secret supporting counters (prefs, int, max-merged
 *  in the Backend state blob). Written by HistoryDb.log on a
 *  clear (race wins by Race.kt); read by badge/secret/trophy
 *  surfaces. Per-genre clears live under
 *  "b35_genre_clears_<normalised genre>"; the distinct-genre
 *  and clear-day sets are "b35_genre_cleared_set" /
 *  "b35_clear_days" (string sets, union-merged on restore). */
val B35_COUNTER_KEYS = listOf(
    "b35_fever_streak_best", "b35_shield_unused_clears",
    "b35_shield_used_clears", "b35_shield_used_frac_milli",
    "b35_perfect_holds", "b35_perfect_holds_best",
    "b35_perfect_swipes", "b35_perfect_swipes_best",
    "b35_last_note_perfect", "b35_comeback_note_perfect",
    "b35_one_hand_clears", "b35_one_hand_extreme_clears",
    "b35_race_wins", "b35_race_wins_one_hand",
    "b35_genres_cleared")

fun b35GenreKey(genre: String): String =
    "b35_genre_clears_" + genre.lowercase()
        .replace(Regex("[^a-z0-9]+"), "_").trim('_')

class Totals(val attempts: Int, val completed: Int, val songs: Int, val secs: Double, val hits: Int, val perfect: Int, val misses: Int, val fullCombos: Int)
class SongTier(val song: String, val tier: Int, val plays: Int)
class Period(val label: String, val plays: Int, val secs: Double, val avgPct: Double)
class Unlock(val id: String, val tier: Int, val ts: Long)
class Claimed(val period: String, val id: String, val ts: Long, val xp: Int, val title: String)
class LibRow(val plays: Int, val lastTs: Long, val cleared: Boolean, val bestPct: Double, val fullCombo: Boolean, val extreme: Boolean)
class Improved(val song: String, val tier: Int, val plays: Int, val delta: Double, val first: Double, val last: Double)

/** Local play history. Plain SQLite (built into Android), so no extra dependency. Kept backend-ready: rows are self-contained. */
class HistoryDb private constructor(c: Context) : SQLiteOpenHelper(c.applicationContext, "afrotap_history.db", null, 5) {
    // V31 restore floors (sb_restored_totals/top) live in prefs;
    // totals()/songPlays() merge them by max so a restored
    // account never reads zero while its history re-downloads.
    private val appCtx: Context = c.applicationContext
    private fun prefs(): SharedPreferences =
        appCtx.getSharedPreferences("afrotap", 0)
    private fun restoredTotals(): org.json.JSONObject? = runCatching {
        org.json.JSONObject(prefs().getString("sb_restored_totals", null) ?: return null)
    }.getOrNull()
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE attempts(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, day INTEGER NOT NULL, song TEXT NOT NULL, tier INTEGER NOT NULL, " +
                "score INTEGER NOT NULL, maxScore INTEGER NOT NULL, pct REAL NOT NULL, stars INTEGER NOT NULL, perfect INTEGER NOT NULL, great INTEGER NOT NULL, " +
                "ok INTEGER NOT NULL, miss INTEGER NOT NULL, maxCombo INTEGER NOT NULL, minHp INTEGER NOT NULL, fever INTEGER NOT NULL, swipes INTEGER NOT NULL, " +
                "notes INTEGER NOT NULL, holds INTEGER NOT NULL, swipeNotes INTEGER NOT NULL, early INTEGER NOT NULL, late INTEGER NOT NULL, meanMs REAL NOT NULL, " +
                "sdMs REAL NOT NULL, hist TEXT NOT NULL, failed INTEGER NOT NULL, durSec REAL NOT NULL, bpm REAL NOT NULL, legacy INTEGER NOT NULL DEFAULT 0, " +
                "artist TEXT NOT NULL DEFAULT '', perfectSwipes INTEGER NOT NULL DEFAULT 0, " +
                "counted INTEGER NOT NULL DEFAULT 1, oneHand INTEGER NOT NULL DEFAULT 0, perfectHolds INTEGER NOT NULL DEFAULT 0, " +
                "feverStreak INTEGER NOT NULL DEFAULT 0, shieldUnused INTEGER NOT NULL DEFAULT 0, shieldUsedAt REAL NOT NULL DEFAULT -1, " +
                "lastNoteJudge INTEGER NOT NULL DEFAULT -1, comebackNoteJudge INTEGER NOT NULL DEFAULT -1, " +
                "genre TEXT NOT NULL DEFAULT '', songDur REAL NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE INDEX idx_song ON attempts(song, tier, ts)")
        db.execSQL("CREATE INDEX idx_day ON attempts(day)")
        db.execSQL("CREATE TABLE unlocks(id TEXT NOT NULL, tier INTEGER NOT NULL, ts INTEGER NOT NULL, PRIMARY KEY(id, tier))")
        db.execSQL("CREATE TABLE missions(period TEXT NOT NULL, id TEXT NOT NULL, ts INTEGER NOT NULL, xp INTEGER NOT NULL, title TEXT NOT NULL, PRIMARY KEY(period, id))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE attempts ADD COLUMN artist TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE TABLE IF NOT EXISTS unlocks(id TEXT NOT NULL, tier INTEGER NOT NULL, ts INTEGER NOT NULL, PRIMARY KEY(id, tier))")
        }
        if (oldVersion < 3) {
            db.execSQL("CREATE TABLE IF NOT EXISTS missions(period TEXT NOT NULL, id TEXT NOT NULL, ts INTEGER NOT NULL, xp INTEGER NOT NULL, title TEXT NOT NULL, PRIMARY KEY(period, id))")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE attempts ADD COLUMN perfectSwipes INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 5) {
            // V35: counted defaults 1 so every pre-V35 attempt
            // keeps the play it was already credited with
            // (grandfathered; the 25%/30s rule applies to new
            // rows only, totals never drop on upgrade).
            db.execSQL("ALTER TABLE attempts ADD COLUMN counted INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE attempts ADD COLUMN oneHand INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE attempts ADD COLUMN perfectHolds INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE attempts ADD COLUMN feverStreak INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE attempts ADD COLUMN shieldUnused INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE attempts ADD COLUMN shieldUsedAt REAL NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE attempts ADD COLUMN lastNoteJudge INTEGER NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE attempts ADD COLUMN comebackNoteJudge INTEGER NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE attempts ADD COLUMN genre TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE attempts ADD COLUMN songDur REAL NOT NULL DEFAULT 0")
        }
    }

    // ---------- writing ----------
    /** Log one terminal run. Returns whether it counts as a
     *  play under [isCountedPlay] so callers can gate prefs
     *  play counters on the same one source. */
    fun log(l: Launch, g: Game, pct: Double, failed: Boolean): Boolean {
        val t = StatMath.timing(g.errs)
        val v = ContentValues()
        val now = System.currentTimeMillis()
        v.put("ts", now); v.put("day", today()); v.put("song", l.name); v.put("tier", l.tier)
        v.put("score", g.shown.toInt()); v.put("maxScore", l.max); v.put("pct", pct); v.put("stars", starsOf(pct, l.tier))
        v.put("perfect", g.cnt[0]); v.put("great", g.cnt[1]); v.put("ok", g.cnt[2] + g.cnt[4]); v.put("miss", g.cnt[3])
        v.put("maxCombo", g.maxC); v.put("minHp", 0); v.put("fever", g.feverCount); v.put("swipes", g.flies.size)
        v.put("notes", l.notes.size); v.put("holds", l.notes.count { it.dur > 0.0 }); v.put("swipeNotes", l.notes.count { it.sw != 0 })
        v.put("early", t.early); v.put("late", t.late); v.put("meanMs", t.meanMs); v.put("sdMs", t.sdMs); v.put("hist", StatMath.histToString(t.bins))
        v.put("failed", if (failed) 1 else 0)
        val played = g.playedSec
        val counted = isCountedPlay(played, l.a.dur, failed)
        val genre = runCatching {
            genreOf(prefs(), l.name, l.artist)?.canonical ?: ""
        }.getOrDefault("")
        v.put("durSec", played)
        v.put("bpm", l.a.bpm); v.put("legacy", 0); v.put("artist", l.artist); v.put("perfectSwipes", g.perfectSwipes)
        v.put("counted", if (counted) 1 else 0)
        v.put("oneHand", if (g.oneHand) 1 else 0)
        v.put("perfectHolds", g.perfectHolds)
        v.put("feverStreak", g.maxFeverStreak)
        v.put("shieldUnused", if (g.shieldUnused) 1 else 0)
        v.put("shieldUsedAt", g.shieldUsedAt)
        v.put("lastNoteJudge", g.lastNoteJudge)
        v.put("comebackNoteJudge", g.comebackNoteJudge)
        v.put("genre", genre); v.put("songDur", l.a.dur)
        writableDatabase.insert("attempts", null, v)
        if (!failed) updateBadgeCounters(l, g, genre)
        return counted
    }

    /**
     * V35 badge/secret counters, advanced once per CLEAR from
     * the one banking path (HistoryDb.log; race clears bank
     * through bankResult into here too). Fails advance none of
     * them, so none can be farmed by instant-miss spam.
     */
    private fun updateBadgeCounters(l: Launch, g: Game, genre: String) {
        val sp = prefs(); val e = sp.edit()
        fun bump(key: String, by: Int = 1) =
            e.putInt(key, sp.getInt(key, 0) + by)
        fun raise(key: String, value: Int) =
            e.putInt(key, maxOf(sp.getInt(key, 0), value))
        raise("b35_fever_streak_best", g.maxFeverStreak)
        if (g.shieldUnused) bump("b35_shield_unused_clears")
        if (g.shieldUsed) {
            bump("b35_shield_used_clears")
            if (l.a.dur > 0 && g.shieldUsedAt >= 0)
                raise("b35_shield_used_frac_milli",
                    (g.shieldUsedAt / l.a.dur * 1000).toInt()
                        .coerceIn(0, 1000))
        }
        bump("b35_perfect_holds", g.perfectHolds)
        raise("b35_perfect_holds_best", g.perfectHolds)
        bump("b35_perfect_swipes", g.perfectSwipes)
        raise("b35_perfect_swipes_best", g.perfectSwipes)
        if (g.lastNotePerfect) bump("b35_last_note_perfect")
        if (g.comebackNotePerfect) bump("b35_comeback_note_perfect")
        if (g.oneHand) {
            bump("b35_one_hand_clears")
            if (l.tier == 2) bump("b35_one_hand_extreme_clears")
        }
        if (genre.isNotBlank()) {
            bump(b35GenreKey(genre))
            val set = sp.getStringSet("b35_genre_cleared_set", emptySet())
                .orEmpty() + genre
            e.putStringSet("b35_genre_cleared_set", set)
            e.putInt("b35_genres_cleared", set.size)
        }
        val days = sp.getStringSet("b35_clear_days", emptySet())
            .orEmpty() + today().toString()
        e.putStringSet("b35_clear_days", days)
        e.apply()
    }

    /** Longest run of consecutive days with a clear (Perfect
     *  Week), derived from attempt rows — the one source. */
    fun bestClearDayStreak(): Int {
        val days = ArrayList<Long>()
        readableDatabase.rawQuery(
            "SELECT DISTINCT day FROM attempts WHERE failed=0 AND legacy=0 ORDER BY day ASC",
            null).use { c -> while (c.moveToNext()) days.add(c.getLong(0)) }
        var best = 0; var run = 0; var last = Long.MIN_VALUE
        for (d in days) {
            run = if (d == last + 1) run + 1 else 1
            if (run > best) best = run
            last = d
        }
        return best
    }

    /** Clears per canonical genre from attempt rows. */
    fun genreClearCounts(): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        readableDatabase.rawQuery(
            "SELECT genre, COUNT(*) FROM attempts WHERE failed=0 AND legacy=0 AND genre<>'' GROUP BY genre",
            null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getInt(1)
        }
        return out
    }

    /** One-time import of the old per-day result strings (sh_<day>_<song>) so history is not empty for existing players. */
    fun backfillOnce(sp: SharedPreferences) {
        if (sp.getBoolean("hist_bf1", false)) return
        val re = Regex("^sh_(\\d+)_(.*)$")
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((k, value) in sp.all) {
                if (value !is String) continue
                val m = re.find(k) ?: continue
                val day = m.groupValues[1].toLongOrNull() ?: continue
                val p = value.split("|")
                if (p.size < 4) continue
                val score = p[0].toIntOrNull() ?: continue
                val v = ContentValues()
                v.put("ts", day * 86400000L + 43200000L); v.put("day", day); v.put("song", m.groupValues[2]); v.put("tier", -1)
                v.put("score", score); v.put("maxScore", 0); v.put("pct", -1.0); v.put("stars", p[1].toIntOrNull() ?: 0)
                v.put("perfect", 0); v.put("great", 0); v.put("ok", 0); v.put("miss", p[2].toIntOrNull() ?: 0)
                v.put("maxCombo", p[3].toIntOrNull() ?: 0); v.put("minHp", 0); v.put("fever", 0); v.put("swipes", 0)
                v.put("notes", 0); v.put("holds", 0); v.put("swipeNotes", 0); v.put("early", 0); v.put("late", 0)
                v.put("meanMs", 0.0); v.put("sdMs", 0.0); v.put("hist", "0,0,0,0,0,0,0,0,0"); v.put("failed", 0)
                v.put("durSec", 0.0); v.put("bpm", 0.0); v.put("legacy", 1)
                db.insert("attempts", null, v)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        sp.edit().putBoolean("hist_bf1", true).apply()
    }

    // ---------- reading ----------
    private fun Cursor.attempt() = Attempt(
        getLong(getColumnIndexOrThrow("id")), getLong(getColumnIndexOrThrow("ts")), getString(getColumnIndexOrThrow("song")),
        getInt(getColumnIndexOrThrow("tier")), getInt(getColumnIndexOrThrow("score")), getInt(getColumnIndexOrThrow("maxScore")),
        getDouble(getColumnIndexOrThrow("pct")), getInt(getColumnIndexOrThrow("stars")), getInt(getColumnIndexOrThrow("perfect")),
        getInt(getColumnIndexOrThrow("great")), getInt(getColumnIndexOrThrow("ok")), getInt(getColumnIndexOrThrow("miss")),
        getInt(getColumnIndexOrThrow("maxCombo")), getInt(getColumnIndexOrThrow("minHp")), getInt(getColumnIndexOrThrow("fever")),
        getInt(getColumnIndexOrThrow("swipes")), getInt(getColumnIndexOrThrow("notes")), getInt(getColumnIndexOrThrow("holds")),
        getInt(getColumnIndexOrThrow("swipeNotes")), getInt(getColumnIndexOrThrow("early")), getInt(getColumnIndexOrThrow("late")),
        getDouble(getColumnIndexOrThrow("meanMs")), getDouble(getColumnIndexOrThrow("sdMs")),
        StatMath.histFromString(getString(getColumnIndexOrThrow("hist"))), getInt(getColumnIndexOrThrow("failed")) == 1,
        getDouble(getColumnIndexOrThrow("durSec")), getDouble(getColumnIndexOrThrow("bpm")), getInt(getColumnIndexOrThrow("legacy")) == 1,
        getInt(getColumnIndexOrThrow("perfectSwipes")),
        getInt(getColumnIndexOrThrow("counted")) == 1,
        getInt(getColumnIndexOrThrow("oneHand")) == 1,
        getInt(getColumnIndexOrThrow("perfectHolds")),
        getInt(getColumnIndexOrThrow("feverStreak")),
        getInt(getColumnIndexOrThrow("shieldUnused")) == 1,
        getDouble(getColumnIndexOrThrow("shieldUsedAt")),
        getInt(getColumnIndexOrThrow("lastNoteJudge")),
        getInt(getColumnIndexOrThrow("comebackNoteJudge")),
        getString(getColumnIndexOrThrow("genre")) ?: "",
        getDouble(getColumnIndexOrThrow("songDur")),
    )

    private fun attempts(sql: String, vararg args: String): List<Attempt> {
        val out = ArrayList<Attempt>()
        readableDatabase.rawQuery(sql, args).use { c -> while (c.moveToNext()) out.add(c.attempt()) }
        return out
    }

    fun totals(): Totals {
        // V30: songs played counts identities, not file names —
        // two aliases of one song are one song.
        val identities = HashSet<String>()
        readableDatabase.rawQuery(
            "SELECT song, MAX(artist) FROM attempts WHERE counted=1 GROUP BY song", null,
        ).use { c ->
            while (c.moveToNext()) identities.add(
                SongIdentity.keyOfFile(c.getString(0), c.getString(1) ?: ""))
        }
        val local = readableDatabase.rawQuery(
            "SELECT COUNT(*), SUM(CASE WHEN failed=0 THEN 1 ELSE 0 END), COALESCE(SUM(durSec),0), " +
                "COALESCE(SUM(perfect+great+ok),0), COALESCE(SUM(perfect),0), COALESCE(SUM(miss),0), " +
                "SUM(CASE WHEN failed=0 AND miss=0 AND legacy=0 THEN 1 ELSE 0 END) FROM attempts WHERE counted=1", null,
        ).use { c -> c.moveToFirst(); Totals(c.getInt(0), c.getInt(1), identities.size, c.getDouble(2), c.getInt(3), c.getInt(4), c.getInt(5), c.getInt(6)) }
        // V31: restored aggregate floor (history beyond the
        // synced attempt cap, or not yet imported) merges by
        // max per field -- never a sum, so importing the same
        // attempts cannot double-count.
        val f = restoredTotals() ?: return local
        return Totals(
            maxOf(local.attempts, f.optInt("attempts")),
            maxOf(local.completed, f.optInt("completed")),
            maxOf(local.songs, f.optInt("songs")),
            maxOf(local.secs, f.optDouble("secs")),
            maxOf(local.hits, f.optInt("hits")),
            maxOf(local.perfect, f.optInt("perfect")),
            local.misses,
            maxOf(local.fullCombos, f.optInt("fullCombos")))
    }

    /** A single best attempt. order is one of our own fixed strings, never user input. */
    fun best(order: String, where: String = "legacy=0 AND failed=0 AND counted=1"): Attempt? =
        attempts("SELECT * FROM attempts WHERE $where ORDER BY $order LIMIT 1").firstOrNull()

    fun top(n: Int, order: String, where: String = "legacy=0 AND failed=0 AND counted=1"): List<Attempt> =
        attempts("SELECT * FROM attempts WHERE $where ORDER BY $order LIMIT $n")

    fun forSong(song: String, tier: Int, limit: Int = 200): List<Attempt> =
        attempts("SELECT * FROM (SELECT * FROM attempts WHERE song=? AND tier=? AND legacy=0 AND failed=0 AND counted=1 ORDER BY ts DESC LIMIT $limit) ORDER BY ts ASC", song, tier.toString())

    fun songTiers(limit: Int = 8): List<SongTier> {
        // V30: aliases of one song merge (plays summed, the
        // best-scoring alias name represents the song).
        class Agg(var song: String, var plays: Int, var best: Int)
        val byKey = LinkedHashMap<String, Agg>()
        readableDatabase.rawQuery(
            "SELECT song, MAX(artist), tier, COUNT(*), MAX(score) FROM attempts WHERE legacy=0 AND failed=0 AND counted=1 GROUP BY song, tier", null,
        ).use { c ->
            while (c.moveToNext()) {
                val song = c.getString(0); val tier = c.getInt(2)
                val k = SongIdentity.keyOfFile(song, c.getString(1) ?: "") + "#" + tier
                val agg = byKey.getOrPut(k) { Agg(song, 0, -1) }
                agg.plays += c.getInt(3)
                if (c.getInt(4) > agg.best) { agg.best = c.getInt(4); agg.song = song }
            }
        }
        return byKey.entries.map { (k, agg) ->
            SongTier(agg.song, k.substringAfterLast('#').toInt(), agg.plays)
        }.sortedByDescending { it.plays }.take(limit)
    }

    /**
     * Plays per song, all difficulties, most played first. V30:
     * aliases of one song merge into one entry — plays summed,
     * represented by the alias with the best score (then the
     * most recent play), so Top Songs never lists a song twice.
     */
    fun songPlays(): List<Pair<String, Int>> {
        class Agg(var song: String, var plays: Int, var best: Int, var lastTs: Long)
        val byKey = LinkedHashMap<String, Agg>()
        readableDatabase.rawQuery(
            "SELECT song, MAX(artist), COUNT(*), MAX(score), MAX(ts) FROM attempts WHERE counted=1 GROUP BY song", null,
        ).use { c ->
            while (c.moveToNext()) {
                val song = c.getString(0)
                val k = SongIdentity.keyOfFile(song, c.getString(1) ?: "")
                val agg = byKey.getOrPut(k) { Agg(song, 0, -1, 0L) }
                agg.plays += c.getInt(2)
                val best = c.getInt(3); val ts = c.getLong(4)
                if (best > agg.best || (best == agg.best && ts > agg.lastTs)) {
                    agg.best = best; agg.song = song
                }
                if (ts > agg.lastTs) agg.lastTs = ts
            }
        }
        // V31: restored top-songs floor merges by identity/max
        // (a ghost top song shows its real play count before
        // the file is back; local plays past it win).
        runCatching {
            val arr = org.json.JSONArray(
                prefs().getString("sb_restored_top", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val r = arr.optJSONArray(i) ?: continue
                val song = r.optString(0); if (song.isBlank()) continue
                val k = SongIdentity.keyOfFile(song, r.optString(1))
                val agg = byKey.getOrPut(k) { Agg(song, 0, -1, 0L) }
                if (r.optInt(2) > agg.plays) {
                    agg.plays = r.optInt(2); agg.song = song
                }
            }
        }
        return byKey.values
            .sortedWith(compareByDescending<Agg> { it.plays }
                .thenByDescending { it.lastTs })
            .map { it.song to it.plays }
    }

    /**
     * Recent plays for the profile snapshot: one entry per song
     * identity (aliases merged), carrying the BEST score/stars
     * across aliases, ordered by the most recent play of any
     * alias. V30: Let You Down at 73,723 and 74,093 under two
     * names is one Recent row at 74,093, never two rows.
     */
    fun recentBest(limit: Int): List<Attempt> {
        class Agg(var best: Attempt, var lastTs: Long)
        val byKey = LinkedHashMap<String, Agg>()
        val artistOf = HashMap<String, String>()
        readableDatabase.rawQuery(
            "SELECT song, MAX(artist) FROM attempts GROUP BY song", null,
        ).use { c ->
            while (c.moveToNext()) artistOf[c.getString(0)] = c.getString(1) ?: ""
        }
        for (a in attempts(
            "SELECT * FROM attempts WHERE legacy=0 AND failed=0 AND counted=1 ORDER BY ts DESC LIMIT 500")) {
            val k = SongIdentity.keyOfFile(a.song, artistOf[a.song] ?: "")
            val agg = byKey[k]
            if (agg == null) byKey[k] = Agg(a, a.ts)
            else {
                if (a.ts > agg.lastTs) agg.lastTs = a.ts
                if (a.score > agg.best.score) agg.best = a
            }
        }
        return byKey.values.sortedByDescending { it.lastTs }.take(limit)
            .map { agg ->
                val b = agg.best
                if (b.ts == agg.lastTs) b else Attempt(
                    b.id, agg.lastTs, b.song, b.tier, b.score, b.maxScore,
                    b.pct, b.stars, b.perfect, b.great, b.ok, b.miss,
                    b.maxCombo, b.minHp, b.fever, b.swipes, b.notes,
                    b.holds, b.swipeNotes, b.early, b.late, b.meanMs,
                    b.sdMs, b.hist, b.failed, b.durSec, b.bpm, b.legacy,
                    b.perfectSwipes, b.counted, b.oneHand,
                    b.perfectHolds, b.feverStreak, b.shieldUnused,
                    b.shieldUsedAt, b.lastNoteJudge,
                    b.comebackNoteJudge, b.genre, b.songDur)
            }
    }

    fun timingTotals(): IntArray {
        val sum = IntArray(9)
        readableDatabase.rawQuery("SELECT hist FROM attempts WHERE legacy=0 AND counted=1", null).use { c ->
            while (c.moveToNext()) { val h = StatMath.histFromString(c.getString(0)); for (i in 0 until 9) sum[i] += h[i] }
        }
        return sum
    }

    fun longestCombo(): Int = maxOf(
        readableDatabase.rawQuery("SELECT COALESCE(MAX(maxCombo),0) FROM attempts WHERE counted=1", null)
            .use { c -> c.moveToFirst(); c.getInt(0) },
        restoredTotals()?.optInt("combo") ?: 0)
    fun highestTierCleared(): Int = maxOf(
        readableDatabase.rawQuery("SELECT COALESCE(MAX(tier),-1) FROM attempts WHERE failed=0 AND legacy=0", null)
            .use { c -> c.moveToFirst(); c.getInt(0) },
        restoredTotals()?.optInt("tierMax", -1) ?: -1)

    /** Plays grouped by calendar month (fmt "yyyy-MM") or year ("yyyy") in local time, newest first. */
    fun periods(fmt: String, limit: Int): List<Period> {
        val sdf = java.text.SimpleDateFormat(fmt, java.util.Locale.US)
        val plays = LinkedHashMap<String, Int>(); val secs = HashMap<String, Double>(); val pct = HashMap<String, MutableList<Double>>()
        readableDatabase.rawQuery("SELECT ts, durSec, pct, failed FROM attempts WHERE legacy=0 AND counted=1 ORDER BY ts DESC", null).use { c ->
            while (c.moveToNext()) {
                val k = sdf.format(java.util.Date(c.getLong(0)))
                plays[k] = (plays[k] ?: 0) + 1
                secs[k] = (secs[k] ?: 0.0) + c.getDouble(1)
                if (c.getInt(3) == 0) pct.getOrPut(k) { ArrayList() }.add(c.getDouble(2))
            }
        }
        return plays.entries.take(limit).map { (k, n) -> Period(k, n, secs[k] ?: 0.0, pct[k]?.average() ?: 0.0) }
    }

    fun mostImproved(n: Int): List<Improved> {
        // V30: aliases share one improvement line.
        val by = LinkedHashMap<Pair<String, Int>, MutableList<Double>>()
        val artistOf = HashMap<String, String>()
        readableDatabase.rawQuery(
            "SELECT song, MAX(artist) FROM attempts GROUP BY song", null,
        ).use { c ->
            while (c.moveToNext()) artistOf[c.getString(0)] = c.getString(1) ?: ""
        }
        val repOf = HashMap<String, String>()
        readableDatabase.rawQuery("SELECT song, tier, pct FROM attempts WHERE legacy=0 AND failed=0 AND counted=1 ORDER BY ts ASC", null).use { c ->
            while (c.moveToNext()) {
                val song = c.getString(0)
                val k = SongIdentity.keyOfFile(song, artistOf[song] ?: "")
                repOf[k] = song // latest alias represents the song
                by.getOrPut(k to c.getInt(1)) { ArrayList() }.add(c.getDouble(2))
            }
        }
        return by.mapNotNull { (k, v) ->
            val d = StatMath.improvement(v) ?: return@mapNotNull null
            val m = minOf(3, v.size / 2)
            Improved(repOf[k.first] ?: k.first, k.second, v.size, d, v.take(m).average(), v.takeLast(m).average())
        }.sortedByDescending { it.delta }.filter { it.delta > 0.0 }.take(n)
    }

    // ---------- achievements ----------
    fun attemptRows(): List<AttemptRow> {
        val out = ArrayList<AttemptRow>()
        readableDatabase.rawQuery(
            "SELECT ts, day, song, tier, score, pct, miss, failed, holds, notes, sdMs, artist, durSec FROM attempts WHERE legacy=0 AND counted=1 ORDER BY ts ASC", null,
        ).use { c ->
            while (c.moveToNext()) out.add(
                AttemptRow(c.getLong(0), c.getLong(1), c.getString(2), c.getInt(3), c.getInt(4), c.getDouble(5), c.getInt(6), c.getInt(7) == 1,
                    c.getInt(8), c.getInt(9), c.getDouble(10), c.getString(11), c.getDouble(12)),
            )
        }
        return out
    }

    fun unlocks(): List<Unlock> {
        val out = ArrayList<Unlock>()
        readableDatabase.rawQuery("SELECT id, tier, ts FROM unlocks ORDER BY ts DESC", null).use { c -> while (c.moveToNext()) out.add(Unlock(c.getString(0), c.getInt(1), c.getLong(2))) }
        return out
    }

    /** True only the first time this (achievement, tier) is unlocked. */
    fun addUnlock(id: String, tier: Int, ts: Long): Boolean {
        val v = ContentValues(); v.put("id", id); v.put("tier", tier); v.put("ts", ts)
        return writableDatabase.insertWithOnConflict("unlocks", null, v, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    /**
     * Best accuracy per song and difficulty (completed plays
     * only). V30: aliases merge, best accuracy wins — one medal
     * per song, never one per file name.
     */
    fun medalBests(): List<Triple<String, Int, Double>> {
        val byKey = LinkedHashMap<String, Triple<String, Int, Double>>()
        readableDatabase.rawQuery(
            "SELECT song, MAX(artist), tier, MAX(pct) FROM attempts WHERE legacy=0 AND failed=0 GROUP BY song, tier", null,
        ).use { c ->
            while (c.moveToNext()) {
                val song = c.getString(0); val tier = c.getInt(2)
                val pct = c.getDouble(3)
                val k = SongIdentity.keyOfFile(song, c.getString(1) ?: "") + "#" + tier
                val prev = byKey[k]
                if (prev == null || pct > prev.third)
                    byKey[k] = Triple(song, tier, pct)
            }
        }
        return byKey.values.toList()
    }

    /** Distinct (song identity, difficulty) pairs cleared without a miss. */
    fun fullComboCount(): Int {
        val keys = HashSet<String>()
        readableDatabase.rawQuery(
            "SELECT song, MAX(artist), tier FROM attempts WHERE legacy=0 AND failed=0 AND miss=0 GROUP BY song, tier", null,
        ).use { c ->
            while (c.moveToNext()) keys.add(
                SongIdentity.keyOfFile(c.getString(0), c.getString(1) ?: "") +
                    "#" + c.getInt(2))
        }
        return keys.size
    }

    // ---------- library and profile ----------
    /**
     * Per-song summary used by the library collections and song
     * cards. V30: aliases merge — every alias file name maps to
     * the one merged row (plays summed, best accuracy and most
     * recent play kept), so Recent and cards agree whichever
     * copy is on screen.
     */
    fun libraryRows(): Map<String, LibRow> {
        class Agg(var plays: Int, var lastTs: Long, var cleared: Boolean,
            var bestPct: Double, var fullCombo: Boolean, var extreme: Boolean)
        val byKey = LinkedHashMap<String, Agg>()
        val keyOfSong = HashMap<String, String>()
        readableDatabase.rawQuery(
            "SELECT song, MAX(artist), COUNT(*), MAX(ts), MAX(CASE WHEN failed=0 THEN 1 ELSE 0 END), MAX(CASE WHEN failed=0 THEN pct ELSE 0 END), " +
                "MAX(CASE WHEN failed=0 AND miss=0 AND legacy=0 THEN 1 ELSE 0 END), MAX(CASE WHEN failed=0 AND tier=2 THEN 1 ELSE 0 END) FROM attempts WHERE counted=1 GROUP BY song", null,
        ).use { c ->
            while (c.moveToNext()) {
                val song = c.getString(0)
                val k = SongIdentity.keyOfFile(song, c.getString(1) ?: "")
                keyOfSong[song] = k
                val agg = byKey.getOrPut(k) { Agg(0, 0L, false, 0.0, false, false) }
                agg.plays += c.getInt(2)
                agg.lastTs = maxOf(agg.lastTs, c.getLong(3))
                agg.cleared = agg.cleared || c.getInt(4) == 1
                agg.bestPct = maxOf(agg.bestPct, c.getDouble(5))
                agg.fullCombo = agg.fullCombo || c.getInt(6) == 1
                agg.extreme = agg.extreme || c.getInt(7) == 1
            }
        }
        val out = HashMap<String, LibRow>()
        for ((song, k) in keyOfSong) {
            val a = byKey[k] ?: continue
            out[song] = LibRow(a.plays, a.lastTs, a.cleared,
                maxOf(0.0, a.bestPct), a.fullCombo, a.extreme)
        }
        return out
    }

    /**
     * V36 rhythm-personality input: timing/difficulty aggregates
     * (the original nine fields, same query semantics) enriched
     * with taste and play style from the same counted history —
     * song/artist/genre breadth and loyalty, Music DNA shares
     * weighted by plays, peak-time habits, Perfect and one-hand
     * shares. One source, so profile, Wrapped and share cards
     * always name the same personality for the same history.
     * Genre reads the stored per-song genre (genreOf) weighted by
     * plays, falling back to the attempt rows' genre column;
     * DNA reads the dna_<song> tags weighted the same way.
     */
    fun identityInput(): IdentityInput {
        val hour = "CAST(strftime('%H', ts/1000, 'unixepoch', 'localtime') AS INTEGER)"
        val base = readableDatabase.rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(early),0), COALESCE(SUM(late),0), COALESCE(AVG(CASE WHEN sdMs>0 THEN sdMs END),0), " +
                "COALESCE(AVG(CASE WHEN failed=0 THEN pct END),0), SUM(CASE WHEN failed=0 THEN 1 ELSE 0 END), SUM(CASE WHEN failed=0 AND tier>=1 THEN 1 ELSE 0 END), " +
                "SUM(CASE WHEN failed=0 AND tier=2 THEN 1 ELSE 0 END), COALESCE(AVG(CASE WHEN notes>0 THEN meanMs END),0), " +
                "COALESCE(SUM(perfect),0), COALESCE(SUM(perfect+great+ok),0), " +
                "SUM(CASE WHEN failed=0 AND oneHand=1 THEN 1 ELSE 0 END), " +
                "SUM(CASE WHEN $hour>=22 OR $hour<5 THEN 1 ELSE 0 END), " +
                "SUM(CASE WHEN $hour IN (5,6,7,8) THEN 1 ELSE 0 END), " +
                "COALESCE(SUM(durSec),0) FROM attempts WHERE legacy=0 AND counted=1", null,
        ).use { c ->
            c.moveToFirst()
            longArrayOf(c.getLong(0), c.getLong(1), c.getLong(2)) to
                doubleArrayOf(c.getDouble(3), c.getDouble(4), c.getDouble(8),
                    c.getDouble(14)) to
                longArrayOf(c.getLong(5), c.getLong(6), c.getLong(7),
                    c.getLong(9), c.getLong(10), c.getLong(11),
                    c.getLong(12), c.getLong(13))
        }
        val (counts, doubles, sums) = Triple(base.first.first,
            base.first.second, base.second)
        val plays = counts[0]
        val songPlays = songPlays() // identity-merged, most played first
        val sp = prefs()
        // artist per song from the attempt rows (stored at log time)
        val artistOf = HashMap<String, String>()
        readableDatabase.rawQuery(
            "SELECT song, MAX(artist) FROM attempts WHERE counted=1 GROUP BY song",
            null).use { c ->
            while (c.moveToNext()) artistOf[c.getString(0)] = c.getString(1) ?: ""
        }
        val artistPlays = HashMap<String, Int>()
        val genrePlays = HashMap<String, Int>()
        val dnaPlays = HashMap<String, Int>()
        var dnaTagged = 0
        for ((song, n) in songPlays) {
            val artist = artistOf[song]?.trim().orEmpty()
            if (artist.isNotEmpty()) {
                val key = SongIdentity.artistKey(artist).ifEmpty { artist.lowercase() }
                artistPlays[key] = (artistPlays[key] ?: 0) + n
            }
            genreOf(sp, song, artist)?.canonical?.let { g ->
                genrePlays[g] = (genrePlays[g] ?: 0) + n
            }
            val tags = dnaOf(sp, song)
            if (tags.isNotEmpty()) {
                dnaTagged += n
                for (t in tags) dnaPlays[t] = (dnaPlays[t] ?: 0) + n
            }
        }
        if (genrePlays.isEmpty()) for ((g, n) in genrePlayCounts())
            genrePlays[g] = n
        fun share(part: Int, whole: Long): Double =
            if (whole > 0) part.toDouble() / whole else 0.0
        fun dnaShare(tag: String): Double =
            if (dnaTagged > 0) (dnaPlays[tag] ?: 0).toDouble() / dnaTagged else 0.0
        val topGenre = genrePlays.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenBy { it.key }).firstOrNull()
        val genreTotal = genrePlays.values.sum().toLong()
        return IdentityInput(
            plays, counts[1], counts[2], doubles[0], doubles[1],
            sums[0], sums[1], sums[2], doubles[2],
            songs = songPlays.size.toLong(),
            artists = artistPlays.size.toLong(),
            genres = genrePlays.size.toLong(),
            topSongShare = share(songPlays.firstOrNull()?.second ?: 0, plays),
            topArtistShare = share(artistPlays.values.maxOrNull() ?: 0, plays),
            topGenreShare = share(topGenre?.value ?: 0, genreTotal),
            topGenre = topGenre?.key ?: "",
            dnaHighEnergy = dnaShare("High Energy"),
            dnaChill = dnaShare("Chill"),
            dnaVocal = dnaShare("Vocal"),
            dnaDrumLed = dnaShare("Drum-led"),
            dnaFast = dnaShare("Fast") + dnaShare("Up-tempo") * 0.5,
            dnaSlow = dnaShare("Slow groove") + dnaShare("Mid-tempo") * 0.25,
            nightShare = share(sums[6].toInt(), plays),
            morningShare = share(sums[7].toInt(), plays),
            perfectShare = if (sums[4] > 0)
                sums[3].toDouble() / sums[4] else 0.0,
            oneHandShare = if (sums[0] > 0)
                sums[5].toDouble() / sums[0] else 0.0,
            minutes = doubles[3] / 60.0,
        )
    }

    /** Counted plays per canonical genre from attempt rows
     *  (V36 Wrapped fallback when per-song genre prefs are gone),
     *  most played first, name order breaking ties. */
    fun genrePlayCounts(): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        readableDatabase.rawQuery(
            "SELECT genre, COUNT(*) FROM attempts WHERE legacy=0 AND counted=1 AND genre<>'' GROUP BY genre",
            null).use { c ->
            while (c.moveToNext()) out.add(c.getString(0) to c.getInt(1))
        }
        return out.sortedWith(compareByDescending<Pair<String, Int>> { it.second }
            .thenBy { it.first })
    }

    /**
     * V36 Wrapped peak time: the local hour (0..23) with the most
     * counted plays, and that count. Ties break to the smallest
     * hour, so the same history always reports the same peak.
     */
    fun peakHour(): Pair<Int, Int>? {
        val byHour = IntArray(24)
        readableDatabase.rawQuery(
            "SELECT CAST(strftime('%H', ts/1000, 'unixepoch', 'localtime') AS INTEGER), COUNT(*) " +
                "FROM attempts WHERE legacy=0 AND counted=1 GROUP BY 1", null,
        ).use { c ->
            while (c.moveToNext()) {
                val h = c.getInt(0)
                if (h in 0..23) byHour[h] = c.getInt(1)
            }
        }
        val best = byHour.indices.maxWithOrNull(
            compareBy<Int> { byHour[it] }.thenBy { -it }) ?: return null
        return if (byHour[best] > 0) best to byHour[best] else null
    }

    /** Firsts and round-number plays, as (time, text). */
    fun milestones(): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        fun add(sql: String, text: String) {
            readableDatabase.rawQuery(sql, null).use { c -> if (c.moveToFirst() && !c.isNull(0)) out.add(c.getLong(0) to text) }
        }
        add("SELECT MIN(ts) FROM attempts WHERE legacy=0 AND counted=1", "First song played")
        add("SELECT MIN(ts) FROM attempts WHERE legacy=0 AND failed=0", "First song cleared")
        add("SELECT MIN(ts) FROM attempts WHERE legacy=0 AND failed=0 AND miss=0", "First Perfect Run")
        add("SELECT MIN(ts) FROM attempts WHERE legacy=0 AND failed=0 AND tier=1", "First Hard clear")
        add("SELECT MIN(ts) FROM attempts WHERE legacy=0 AND failed=0 AND tier=2", "First Extreme clear")
        for (n in listOf(10, 50, 100, 250, 500, 1000)) add("SELECT ts FROM attempts WHERE legacy=0 AND counted=1 ORDER BY ts ASC LIMIT 1 OFFSET ${n - 1}", "Play number $n")
        return out
    }

    // ---------- missions ----------
    /** True only the first time this mission is claimed in this period. */
    fun claimMission(period: String, id: String, ts: Long, xp: Int, title: String): Boolean {
        val v = ContentValues(); v.put("period", period); v.put("id", id); v.put("ts", ts); v.put("xp", xp); v.put("title", title)
        return writableDatabase.insertWithOnConflict("missions", null, v, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    fun claimedIds(period: String): Set<String> {
        val out = HashSet<String>()
        readableDatabase.rawQuery("SELECT id FROM missions WHERE period=?", arrayOf(period)).use { c -> while (c.moveToNext()) out.add(c.getString(0)) }
        return out
    }

    fun missionHistory(limit: Int): List<Claimed> {
        val out = ArrayList<Claimed>()
        readableDatabase.rawQuery("SELECT period, id, ts, xp, title FROM missions ORDER BY ts DESC LIMIT $limit", null)
            .use { c -> while (c.moveToNext()) out.add(Claimed(c.getString(0), c.getString(1), c.getLong(2), c.getInt(3), c.getString(4))) }
        return out
    }

    /** Accuracy of your most recent cleared plays, oldest first (any song). */
    fun recentPcts(limit: Int): List<Double> {
        val out = ArrayList<Double>()
        readableDatabase.rawQuery("SELECT pct FROM attempts WHERE legacy=0 AND failed=0 ORDER BY ts DESC LIMIT $limit", null).use { c -> while (c.moveToNext()) out.add(c.getDouble(0)) }
        out.reverse()
        return out
    }

    // ---------- V31 account restore (Backend state blob) ----------
    /**
     * Compact history export for the server state blob:
     * newest [limit] attempts as positional arrays (see
     * importRestore for the layout), achievement unlocks,
     * mission claims, aggregate totals and top songs. The
     * aggregates cover history older than the attempt cap.
     */
    fun exportRestore(limit: Int = 2000): org.json.JSONObject {
        val rows = attempts(
            "SELECT * FROM attempts ORDER BY ts DESC LIMIT $limit")
            .reversed()
        val artistBySong = HashMap<String, String>()
        readableDatabase.rawQuery(
            "SELECT song, MAX(artist) FROM attempts GROUP BY song", null,
        ).use { c ->
            while (c.moveToNext())
                artistBySong[c.getString(0)] = c.getString(1) ?: ""
        }
        val att = org.json.JSONArray()
        // V36: positional layout lives in RestoreMath (tested);
        // indices 29..38 are the V35 appends older readers ignore.
        for (a in rows) att.put(org.json.JSONArray(RestoreMath.encode(
            RestoreAttempt(
                a.ts, (a.ts + java.util.TimeZone.getDefault()
                    .getOffset(a.ts)) / 86400000L, a.song, a.tier,
                a.score, a.maxScore, a.pct, a.stars,
                a.perfect, a.great, a.ok, a.miss,
                a.maxCombo, a.fever, a.swipes,
                a.notes, a.holds, a.swipeNotes,
                a.early, a.late, a.meanMs, a.sdMs,
                StatMath.histToString(a.hist), a.failed,
                a.durSec, a.bpm, artistBySong[a.song] ?: "",
                a.perfectSwipes, a.legacy,
                a.counted, a.oneHand, a.perfectHolds,
                a.feverStreak, a.shieldUnused, a.shieldUsedAt,
                a.lastNoteJudge, a.comebackNoteJudge,
                a.genre, a.songDur))))
        val unl = org.json.JSONArray()
        for (u in unlocks()) unl.put(
            org.json.JSONArray().put(u.id).put(u.tier).put(u.ts))
        val mis = org.json.JSONArray()
        for (m in missionHistory(500)) mis.put(org.json.JSONArray()
            .put(m.period).put(m.id).put(m.ts).put(m.xp).put(m.title))
        val tot = totals()
        val top = org.json.JSONArray()
        val artistOf = HashMap<String, String>()
        readableDatabase.rawQuery(
            "SELECT song, MAX(artist) FROM attempts GROUP BY song", null,
        ).use { c ->
            while (c.moveToNext())
                artistOf[c.getString(0)] = c.getString(1) ?: ""
        }
        for ((song, n) in songPlays().take(20)) top.put(
            org.json.JSONArray().put(song)
                .put(artistOf[song] ?: "").put(n))
        return org.json.JSONObject()
            .put("attempts", att).put("unlocks", unl)
            .put("missions", mis).put("top", top)
            .put("totals", org.json.JSONObject()
                .put("attempts", tot.attempts)
                .put("completed", tot.completed)
                .put("songs", tot.songs).put("secs", tot.secs)
                .put("hits", tot.hits).put("perfect", tot.perfect)
                .put("fullCombos", tot.fullCombos)
                .put("combo", longestCombo())
                .put("tierMax", highestTierCleared()))
    }

    /**
     * Merge a restored history section in: attempts union by
     * (ts, song, tier, score) so re-imports and two-phone
     * merges never double-count, unlocks/mission claims union
     * by their primary keys. Returns attempts inserted.
     */
    fun importRestore(h: org.json.JSONObject): Int {
        var inserted = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            val have = HashSet<String>()
            db.rawQuery("SELECT ts, song, tier, score FROM attempts", null)
                .use { c ->
                    while (c.moveToNext()) have.add(
                        "${c.getLong(0)}|${c.getString(1)}|" +
                            "${c.getInt(2)}|${c.getInt(3)}")
                }
            val att = h.optJSONArray("attempts")
            if (att != null) for (i in 0 until att.length()) {
                val r = att.optJSONArray(i) ?: continue
                // V36: layout/defaults live in RestoreMath
                // (pre-V35 rows keep their credited play).
                val a = RestoreMath.decode(
                    List(r.length()) { r.opt(it) }) ?: continue
                if (!have.add(a.dedupeKey)) continue
                val v = ContentValues()
                v.put("ts", a.ts); v.put("day", a.day)
                v.put("song", a.song); v.put("tier", a.tier)
                v.put("score", a.score); v.put("maxScore", a.maxScore)
                v.put("pct", a.pct)
                v.put("stars", a.stars); v.put("perfect", a.perfect)
                v.put("great", a.great); v.put("ok", a.ok)
                v.put("miss", a.miss); v.put("maxCombo", a.maxCombo)
                v.put("minHp", 0); v.put("fever", a.fever)
                v.put("swipes", a.swipes); v.put("notes", a.notes)
                v.put("holds", a.holds); v.put("swipeNotes", a.swipeNotes)
                v.put("early", a.early); v.put("late", a.late)
                v.put("meanMs", a.meanMs)
                v.put("sdMs", a.sdMs)
                v.put("hist", a.hist)
                v.put("failed", if (a.failed) 1 else 0)
                v.put("durSec", a.durSec)
                v.put("bpm", a.bpm)
                v.put("artist", a.artist)
                v.put("perfectSwipes", a.perfectSwipes)
                v.put("legacy", if (a.legacy) 1 else 0)
                v.put("counted", if (a.counted) 1 else 0)
                v.put("oneHand", if (a.oneHand) 1 else 0)
                v.put("perfectHolds", a.perfectHolds)
                v.put("feverStreak", a.feverStreak)
                v.put("shieldUnused", if (a.shieldUnused) 1 else 0)
                v.put("shieldUsedAt", a.shieldUsedAt)
                v.put("lastNoteJudge", a.lastNoteJudge)
                v.put("comebackNoteJudge", a.comebackNoteJudge)
                v.put("genre", a.genre)
                v.put("songDur", a.songDur)
                if (db.insert("attempts", null, v) != -1L) inserted++
            }
            val unl = h.optJSONArray("unlocks")
            if (unl != null) for (i in 0 until unl.length()) {
                val r = unl.optJSONArray(i) ?: continue
                val v = ContentValues()
                v.put("id", r.optString(0)); v.put("tier", r.optInt(1))
                v.put("ts", r.optLong(2))
                db.insertWithOnConflict("unlocks", null, v,
                    SQLiteDatabase.CONFLICT_IGNORE)
            }
            val mis = h.optJSONArray("missions")
            if (mis != null) for (i in 0 until mis.length()) {
                val r = mis.optJSONArray(i) ?: continue
                val v = ContentValues()
                v.put("period", r.optString(0)); v.put("id", r.optString(1))
                v.put("ts", r.optLong(2)); v.put("xp", r.optInt(3))
                v.put("title", r.optString(4))
                db.insertWithOnConflict("missions", null, v,
                    SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return inserted
    }

    companion object {
        @Volatile private var inst: HistoryDb? = null
        /** Already-created instance, for Backend (no Context). */
        fun peek(): HistoryDb? = inst
        fun get(c: Context): HistoryDb = inst ?: synchronized(this) {
            inst ?: HistoryDb(c).also { db ->
                inst = db
                // V31: a restore that landed before any screen
                // created the DB stashed its history in prefs;
                // import it now, once, whoever opens first.
                runCatching {
                    val sp = c.applicationContext
                        .getSharedPreferences("afrotap", 0)
                    val raw = sp.getString("sb_pending_history", null)
                    if (!raw.isNullOrBlank()) {
                        db.importRestore(org.json.JSONObject(raw))
                        sp.edit().remove("sb_pending_history").apply()
                    }
                }
            }
        }
    }
}
