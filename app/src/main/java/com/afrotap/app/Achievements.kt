package com.afrotap.app

import android.content.SharedPreferences
import androidx.compose.ui.graphics.Color

/** Medal colours indexed by StatMath.medalOf (0 = none .. 4 = Diamond Perfect).
 *  Song medals only — achievement tier colours are Ach.TIER_COLORS below. */
val MEDAL_COLORS: List<Color> get() = listOf(Color(0xFF6B7280), Color(0xFFFFC53D), Color(0xFF9FE2D6),
    Color(0xFF7DE3FF), Color(0xFFFFEFF3))

/** Data-driven achievements. To add one, add a Def to ALL: nothing else needs to change.
 *  Achievement TIERS (Bronze..Diamond) are not song medals (StatMath.medalOf:
 *  Gold/Platinum/Diamond/Diamond Perfect); tier labels always carry the word
 *  "tier" so the two ladders can never be read as one.
 *
 *  V35 rework: Precision ladder is 80/90/95/98/99; names deduped against
 *  the secret set (the no-miss track is "No-Miss Master", the daily
 *  track is "Daily Grind" — Untouchable/Marathon belong to secrets);
 *  Dedicated counts plays under the one play criteria (clear, or 25%
 *  of the song, or 30s — AttemptRow.countsAsPlay); Medal/Star/Race/
 *  Genre/Swipe/Coin/Tour tracks added. Raising a ladder never revokes:
 *  unlock rows already in the DB stay, and [earnedLevel] shows the
 *  higher of the recomputed level and the stored unlocks. */
object Ach {
    val TIER_LABELS = listOf("Bronze", "Silver", "Gold", "Platinum", "Diamond")
    val TIER_COLORS = listOf(Color(0xFFCD7F32), Color(0xFFC9D1D9), Color(0xFFF2B134), Color(0xFF9FE2D6), Color(0xFF7DE3FF))

    class Def(
        val id: String, val name: String, val group: String, val desc: String, val goals: List<Long>, val icon: String,
        val secret: Boolean = false, val rare: Boolean = false, val unit: String = "", val value: (Metrics) -> Long,
    ) {
        /** how many tiers this value has reached */
        fun levelOf(v: Long): Int = goals.count { v >= it }
        fun show(v: Long): String = when (unit) { "time" -> StatMath.duration(v.toDouble()); "%" -> "$v%"; else -> "%,d".format(v) }
        val single: Boolean get() = goals.size == 1
    }

    fun labelOf(d: Def, tier: Int): String = if (d.single) (if (d.rare) "Rare" else "Secret") else TIER_LABELS.getOrNull(tier)?.plus(" tier") ?: ""
    fun colorOf(d: Def, tier: Int): Color = if (d.single) Color(0xFFB58CFF) else TIER_COLORS.getOrElse(tier) { Color.White }

    /** Level to DISPLAY: recomputed level, but never below tiers already
     *  unlocked in the DB (V35 ladder raises preserve earned tiers). */
    fun earnedLevel(d: Def, v: Long, unlocks: List<Unlock>): Int =
        maxOf(d.levelOf(v), unlocks.filter { it.id == d.id }.maxOfOrNull { it.tier + 1 } ?: 0)

    private val FIVE = { a: Long, b: Long, c: Long, d: Long, e: Long -> listOf(a, b, c, d, e) }

    val ALL: List<Def> = listOf(
        Def("acc_clears", "Sharp Shooter", "Accuracy", "Clear songs with 90%+ accuracy", FIVE(1, 5, 15, 40, 100), "crosshair") { it.cleared90 },
        Def("acc_best", "Precision", "Accuracy", "Your best accuracy on any clear", FIVE(80, 90, 95, 98, 99), "gauge", unit = "%") { it.bestAccPct },
        Def("clr_normal", "Warm-up", "Difficulty", "Clear songs on Normal", FIVE(1, 10, 30, 75, 150), "finishflag") { it.clearsNormal },
        Def("clr_hard", "Turning Up the Heat", "Difficulty", "Clear songs on Hard", FIVE(1, 10, 30, 75, 150), "firesil") { it.clearsHard },
        Def("clr_ext", "Extreme Club", "Difficulty", "Clear songs on Extreme", FIVE(1, 5, 15, 40, 100), "diamondtrophy") { it.clearsExtreme },
        Def("ext_acc", "Extreme Precision", "Difficulty", "Clear Extreme with 90%+ accuracy", FIVE(1, 3, 10, 25, 60), "laureltrophy") { it.extreme90 },
        Def("nomiss_hard", "No-Miss Master", "No-miss", "Perfect Runs on Hard or Extreme (no misses)", FIVE(1, 5, 15, 40, 100), "wings") { it.nomissHard },
        Def("holds", "Steady Hands", "Hold notes", "Hold notes in songs you cleared", FIVE(50, 300, 1000, 3000, 10000), "hand") { it.holds },
        Def("explore_songs", "Explorer", "Exploration", "Different songs cleared", FIVE(3, 10, 25, 60, 120), "binoculars") { it.songsCleared },
        Def("explore_artists", "Crate Digger", "Exploration", "Different artists played", FIVE(2, 5, 12, 25, 50), "guitar") { it.artists },
        Def("plays", "Dedicated", "Dedication", "Plays that reached 25% of the song or 30 seconds", FIVE(10, 50, 200, 600, 1500), "score") { it.plays },
        Def("playtime", "Time Well Spent", "Dedication", "Total time playing", FIVE(3600, 18000, 54000, 144000, 360000), "sandstime", unit = "time") { it.playSecs },
        Def("streak_days", "Daily Rhythm", "Dedication", "Longest run of consecutive days playing", FIVE(2, 5, 10, 21, 50), "coffee") { it.streakDays },
        Def("marathon", "Daily Grind", "Dedication", "Most songs cleared in a single day", FIVE(3, 6, 10, 15, 25), "runningshoe") { it.clearsInDay },
        Def("improve", "On the Rise", "Improvement", "Beat your accuracy on the same song several plays in a row", FIVE(2, 3, 4, 5, 7), "growth") { it.improveStreak },
        Def("comeback", "Comeback Kid", "Improvement", "Clear a song right after failing it", FIVE(1, 3, 10, 25, 50), "rocket") { it.comebacks },
        Def("pb", "Record Breaker", "Improvement", "Set new personal bests on songs you replay", FIVE(1, 10, 30, 80, 200), "podium") { it.pbCount },
        // V35 new tracks
        Def("medal_songs", "Medal Collector", "Medals", "Different songs with a Gold medal or better", FIVE(1, 5, 15, 40, 100), "ribbonmedal") { it.medalSongs },
        Def("star_total", "Star Collector", "Stars", "Total stars earned", FIVE(25, 100, 250, 600, 1500), "star") { it.starTotal },
        Def("race_wins", "Race Winner", "Racing", "Live races won", FIVE(1, 5, 15, 40, 100), "finishflag") { it.raceWins },
        Def("genre_clears", "Genre Explorer", "Exploration", "Different genres cleared", FIVE(2, 4, 6, 8, 10), "compass") { it.genreClears },
        Def("swipe_total", "Swipe Artist", "Swipes", "Perfect swipes landed", FIVE(50, 250, 1000, 3000, 10000), "bigwave") { it.swipeTotal },
        Def("coin_earned", "Coin Collector", "Coins", "Groove Coins earned all time", FIVE(1000, 5000, 15000, 50000, 150000), "gem") { it.coinEarned },
        Def("tour_venues", "Tour Stops", "Tour", "Tour stops reached", FIVE(5, 10, 18, 28, 37), "pin") { it.tourVenues },
        // Secret singles — these five also live in the merged 20-secret
        // set (More.SECRETS / SecretsV35); the DB unlock rows are kept
        // so earned rare trophies are never lost.
        Def("perfect100", "Flawless", "Secret", "Clear a song at Diamond Perfect (max score)", listOf(1), "starmedal", secret = true, rare = true) { it.perfect100 },
        Def("phoenix", "Phoenix", "Secret", "Clear a song after failing it three times in a row", listOf(1), "feather", secret = true, rare = true) { it.phoenix },
        Def("metronome", "Metronome", "Secret", "Diamond on a 500+ note song with timing sd under 15ms", listOf(1), "metronome", secret = true, rare = true) { it.metronome },
        Def("night", "Night Owl", "Secret", "Clear a song between midnight and 4am", listOf(1), "owl", secret = true) { it.nightOwl },
        Def("early", "Early Bird", "Secret", "Clear a song between 5am and 7am", listOf(1), "sunrise", secret = true) { it.earlyBird },
    )

    val BY_ID: Map<String, Def> = ALL.associateBy { it.id }
}

/**
 * V35 merged secret set: ONE list of 20 (display copy in More.SECRETS),
 * stored versioned in prefs "sec_v35" so buffed criteria are not
 * granted from the old easier "sec" set. Migration copies only the
 * secrets whose criteria did not change; buffed/new ones must be
 * earned under V35 rules (history/pref evaluation below can still
 * grant them immediately when the harder criteria are already met).
 * The old "sec" set is left untouched as the legacy record and is
 * mirrored on new grants so older surfaces keep detecting unlocks.
 */
object SecretsV35 {
    const val KEY = "sec_v35"
    const val VERSION_KEY = "sec_v35_version"
    const val VERSION = 35

    val NAMES = listOf(
        "Night Owl", "Early Bird", "Photo Finish", "Untouchable",
        "Flawless", "Phoenix", "Fever Dream", "Marathon", "Loyal Fan",
        "Hard Core", "Extreme Measures", "Comeback", "Metronome",
        "Silent Shield", "One-Hand King", "Genre Nomad", "Rival Slayer",
        "Perfect Week", "Coin Tycoon", "Tour Legend",
    )

    /** Criteria identical to pre-V35: safe to migrate from old "sec". */
    val UNCHANGED = setOf("Night Owl", "Early Bird", "Photo Finish", "Untouchable", "Flawless", "Phoenix")

    /** One-time migration. Returns the current V35 earned set. */
    fun ensure(sp: SharedPreferences): Set<String> {
        val cur = sp.getStringSet(KEY, emptySet()).orEmpty().toMutableSet()
        if (sp.getInt(VERSION_KEY, 0) < VERSION) {
            val old = sp.getStringSet("sec", emptySet()).orEmpty()
            cur.addAll(old.intersect(UNCHANGED))
            sp.edit().putStringSet(KEY, cur).putInt(VERSION_KEY, VERSION).apply()
        }
        return cur
    }

    /** Earned V35 secrets (migrates first). Display surfaces should
     *  read this, not the legacy "sec" set. */
    fun earned(sp: SharedPreferences): Set<String> = ensure(sp).intersect(NAMES.toSet())

    /** Grant any of [names] not already earned. Returns the new ones.
     *  Mirrors into legacy "sec" for older unlock detection. */
    fun grant(sp: SharedPreferences, names: Collection<String>): Set<String> {
        val cur = ensure(sp).toMutableSet()
        val fresh = names.filter { it in NAMES && it !in cur }.toSet()
        if (fresh.isEmpty()) return fresh
        cur.addAll(fresh)
        val legacy = sp.getStringSet("sec", emptySet()).orEmpty() + fresh
        sp.edit().putStringSet(KEY, cur).putStringSet("sec", legacy).apply()
        return fresh
    }

    /**
     * Evaluate every secret that history metrics + prefs can prove.
     * Run-time-only facts (shield timing, one-hand, fever streak) are
     * granted in More.secretBadges at record time and also read here
     * from their pref mirrors when another surface recorded them.
     */
    fun evaluate(sp: SharedPreferences, m: Metrics): Set<String> {
        val got = ArrayList<String>()
        fun add(name: String, ok: Boolean) { if (ok) got.add(name) }
        add("Night Owl", m.nightOwl > 0)
        add("Early Bird", m.earlyBird > 0)
        add("Flawless", m.perfect100 > 0)
        add("Phoenix", m.phoenix > 0)
        add("Metronome", m.metronome > 0)
        add("Marathon", m.clearsInDay >= 25 || prefInt(sp, "d_clears_best") >= 25)
        add("Loyal Fan", m.loyalMax >= 50 || maxSongPlays(sp) >= 50)
        add("Hard Core", m.hardDiamondPerfect > 0)
        add("Extreme Measures", m.extremeDiamond > 0)
        add("Comeback", m.comebackDiamond > 0 || sp.getBoolean("v35_comeback_diamond", false))
        add("Fever Dream", maxOf(m.feverStreakBest, prefInt(sp, "b35_fever_streak_best").toLong(),
            prefInt(sp, "v35_fever_streak_best").toLong()) >= 200)
        add("Silent Shield", m.silentShield > 0 || sp.getBoolean("v35_silent_shield", false))
        add("One-Hand King", m.oneHandKing > 0 || sp.getBoolean("v35_onehand_king", false) ||
            prefInt(sp, "onehand_best_medal_hard") >= 3)
        add("Genre Nomad", maxOf(m.genreClears, genreClearCount(sp).toLong()) >= 10)
        add("Rival Slayer", maxOf(m.raceWins, raceWins(sp).toLong()) >= 25)
        add("Perfect Week", m.streakDays >= 7 || streak(sp) >= 7 || consecutivePlayDays(sp) >= 7)
        add("Coin Tycoon", maxOf(m.coinEarned, sp.getInt("v13_coins_earned", 0).toLong()) >= 50000)
        add("Tour Legend", m.tourVenues >= 37 || tourLegendReached(sp))
        // Untouchable / Photo Finish need run facts history rows may
        // not carry yet; their pref mirrors are written by secretBadges.
        add("Untouchable", m.extremeNoMiss > 0 || sp.getBoolean("v35_untouchable", false))
        add("Photo Finish", m.photoFinish > 0 || sp.getBoolean("v35_photo_finish", false))
        return grant(sp, got)
    }

    fun prefInt(sp: SharedPreferences, key: String): Int =
        runCatching { sp.getInt(key, 0) }.getOrDefault(0)

    /** Race wins, whichever key the race surface recorded them under. */
    fun raceWins(sp: SharedPreferences): Int = listOf(
        // b35_race_wins excludes one-hand wins (b35_race_wins_one_hand
        // is separate: one-hand is accessibility, no race advantage)
        "b35_race_wins", "race_wins", "raceWins", "v35_race_wins", "sb_race_wins",
    ).maxOf { prefInt(sp, it) }

    /** Distinct genres cleared: stored set, plus genres cached for
     *  songs with a stored best (restore-safe derivation). */
    fun genreClearSet(sp: SharedPreferences): Set<String> {
        val out = HashSet<String>()
        out.addAll(sp.getStringSet("b35_genre_cleared_set", emptySet()).orEmpty())
        out.addAll(sp.getStringSet("genre_clear_set", emptySet()).orEmpty())
        for ((k, v) in sp.all) {
            if (v !is String) continue
            val song = when {
                k.startsWith("s5_") -> k.removePrefix("s5_").substringBeforeLast('#')
                k.startsWith("best_") -> k.removePrefix("best_")
                else -> continue
            }
            val g = sp.getString("genre_$song", null)?.split("|")?.firstOrNull()
            if (!g.isNullOrBlank() && g != "Unknown") out.add(g)
        }
        return out
    }

    fun genreClearCount(sp: SharedPreferences): Int = maxOf(
        genreClearSet(sp).size, prefInt(sp, "b35_genres_cleared"), prefInt(sp, "genre_clears"))

    /** Most plays of one song from the plays_<song> prefs. */
    fun maxSongPlays(sp: SharedPreferences): Int =
        sp.all.entries.filter { it.key.startsWith("plays_") && it.value is Int }
            .maxOfOrNull { it.value as Int } ?: 0

    /** Longest run of consecutive days with a recorded clear/play,
     *  from the d_plays_<day> counters. */
    fun consecutivePlayDays(sp: SharedPreferences): Int {
        val days = (sp.all.keys.mapNotNull {
            if (it.startsWith("d_plays_")) it.removePrefix("d_plays_").toLongOrNull() else null
        } + sp.getStringSet("b35_clear_days", emptySet()).orEmpty()
            .mapNotNull { it.toLongOrNull() }).distinct().sorted()
        var best = 0; var run = 0; var last = Long.MIN_VALUE
        for (d in days) { run = if (d == last + 1) run + 1 else 1; if (run > best) best = run; last = d }
        return best
    }

    /** O2 reached: canonical stars past the last gate, a grandfathered
     *  final venue, or an explicit tour pref from another surface. */
    fun tourLegendReached(sp: SharedPreferences): Boolean =
        gateStarsStored(sp) >= (TOUR_GATES.lastOrNull() ?: Int.MAX_VALUE) ||
            9 in v16Grandfathered(sp, "tour") || 9 in v17Grandfathered(sp, "tour") ||
            9 in v35Grandfathered(sp, "tour") ||
            prefInt(sp, "tour_venue") >= 9 || prefInt(sp, "v35_tour_venue") >= 9
}

object AchEngine {
    class Fresh(val def: Ach.Def, val tier: Int)

    /**
     * Metrics from history, merged with pref-backed facts when [sp] is
     * given: canonical stars (the one star source), coins earned, race
     * wins, genre clears, swipe total, tour venues. Merges are maxes,
     * never sums, so restored floors cannot double-count.
     */
    fun metrics(db: HistoryDb, sp: SharedPreferences? = null): Metrics {
        val m = MetricsCalc.compute(db.attemptRows())
        if (sp == null) return m
        val canonical = gateStarsStored(sp).coerceAtLeast(0)
        val venues = TOUR_GATES.indices.count { tourUnlocked(sp, it, canonical) }
        return m.copy(
            starTotal = maxOf(m.starTotal, canonical.toLong()),
            coinEarned = maxOf(m.coinEarned, sp.getInt("v13_coins_earned", 0).toLong()),
            raceWins = maxOf(m.raceWins, SecretsV35.raceWins(sp).toLong()),
            genreClears = maxOf(m.genreClears, SecretsV35.genreClearCount(sp).toLong()),
            swipeTotal = maxOf(m.swipeTotal, sp.getInt("b35_perfect_swipes", 0).toLong(),
                sp.getInt("a_swipes", 0).toLong()),
            tourVenues = maxOf(m.tourVenues, if (venues<=0) 0L else ((venues-1)*4+1).toLong()),
            feverStreakBest = maxOf(m.feverStreakBest,
                SecretsV35.prefInt(sp, "b35_fever_streak_best").toLong(),
                SecretsV35.prefInt(sp, "v35_fever_streak_best").toLong()),
            loyalMax = maxOf(m.loyalMax, SecretsV35.maxSongPlays(sp).toLong()),
            clearsInDay = maxOf(m.clearsInDay, SecretsV35.prefInt(sp, "d_clears_best").toLong()),
        )
    }

    /** Recomputes every achievement from the play history and records any newly reached tiers. Returns just the new ones.
     *  With [sp], also merges pref metrics and evaluates the merged
     *  20-secret set (SecretsV35). Existing unlock rows are never removed. */
    fun evaluate(db: HistoryDb, now: Long, sp: SharedPreferences? = null): List<Fresh> {
        val m = metrics(db, sp)
        val have = HashSet<Pair<String, Int>>()
        for (u in db.unlocks()) have.add(u.id to u.tier)
        val out = ArrayList<Fresh>()
        for (d in Ach.ALL) {
            val lv = d.levelOf(d.value(m))
            for (t in 0 until lv) if ((d.id to t) !in have && db.addUnlock(d.id, t, now)) out.add(Fresh(d, t))
        }
        if (sp != null) {
            // Migrate unchanged secrets, then grant whatever the
            // harder V35 criteria already prove. A pre-V35 DB unlock
            // for a buffed secret (Metronome) does not by itself
            // grant the V35 secret — evaluate() checks the new metric.
            SecretsV35.ensure(sp)
            val unlockedIds = db.unlocks().map { it.id }.toSet()
            val migrated = ArrayList<String>()
            if ("perfect100" in unlockedIds) migrated.add("Flawless")
            if ("phoenix" in unlockedIds) migrated.add("Phoenix")
            if ("night" in unlockedIds) migrated.add("Night Owl")
            if ("early" in unlockedIds) migrated.add("Early Bird")
            SecretsV35.grant(sp, migrated)
            SecretsV35.evaluate(sp, m)
        }
        return out
    }
}
