package com.afrotap.app

/**
 * One stored play, reduced to what achievements need. Pure data (no
 * Android) so the maths can be unit-tested.
 *
 * V35: the fields after [durSec] are optional enrichments History may
 * supply as it gains columns (progress reached, judgement counts,
 * shield/one-hand/genre/fever-streak facts). Every one defaults to
 * "unknown" (-1 / false / "") and MetricsCalc falls back to the
 * original fields, so old rows and old callers keep working.
 * [progress] is the fraction of the song reached (0..1), [shieldAtPct]
 * where in the song the shield was spent (0..1), [feverStreakBest] the
 * best run of consecutive Perfects while fever was live in that play.
 */
data class AttemptRow(
    val ts: Long, val day: Long, val song: String, val tier: Int, val score: Int, val pct: Double, val miss: Int,
    val failed: Boolean, val holds: Int, val notes: Int, val sdMs: Double, val artist: String, val durSec: Double,
    val progress: Double = -1.0, val perfect: Int = -1, val great: Int = -1, val ok: Int = -1,
    val maxCombo: Int = -1, val swipes: Int = -1, val perfectSwipes: Int = -1, val feverCount: Int = -1,
    val shieldUsed: Boolean = false, val shieldAtPct: Double = -1.0, val shieldArmedEnd: Boolean = false,
    val oneHand: Boolean = false, val genre: String = "", val stars: Int = -1, val feverStreakBest: Int = -1,
    val holdsHit: Int = -1, val counted: Boolean = true,
) {
    /**
     * V35 one play criteria, used everywhere a "play" is counted for
     * trophies: a clear always counts; a failed run counts once it
     * reached 25% of the song or 30 seconds. [progress] is the real
     * fraction when History supplies it; until then the score fraction
     * is the fallback proxy (a banked score past 25% of the cap means
     * the run got a real way into the chart).
     */
    val countsAsPlay: Boolean
        get() = counted || !failed || durSec >= 30.0 ||
            (if (progress >= 0.0) progress >= 0.25 else pct >= 0.25)
}

/** Everything the achievement definitions can measure. The V35 fields
 *  after [metronome] default to 0; pref-backed ones (coins, race wins,
 *  canonical stars, tour) are merged in by AchEngine.metrics(db, sp). */
data class Metrics(
    val plays: Long, val playSecs: Long, val cleared90: Long, val bestAccPct: Long, val nomissHard: Long,
    val clearsNormal: Long, val clearsHard: Long, val clearsExtreme: Long, val extreme90: Long, val holds: Long,
    val songsCleared: Long, val artists: Long, val improveStreak: Long, val comebacks: Long, val pbCount: Long,
    val streakDays: Long, val playsInDay: Long, val perfect100: Long, val phoenix: Long, val nightOwl: Long,
    val earlyBird: Long, val metronome: Long,
    val clearsInDay: Long = 0, val loyalMax: Long = 0,
    val hardDiamondPerfect: Long = 0, val extremeDiamond: Long = 0, val comebackDiamond: Long = 0,
    val silentShield: Long = 0, val oneHandKing: Long = 0, val genreClears: Long = 0,
    val medalSongs: Long = 0, val diamondSongs: Long = 0, val starTotal: Long = 0,
    val raceWins: Long = 0, val swipeTotal: Long = 0, val coinEarned: Long = 0,
    val tourVenues: Long = 0, val feverStreakBest: Long = 0, val shieldSaves: Long = 0,
    val extremeNoMiss: Long = 0, val photoFinish: Long = 0,
)

object MetricsCalc {
    fun compute(rows: List<AttemptRow>): Metrics {
        val sorted = rows.sortedBy { it.ts }
        var secs = 0.0; var c90 = 0L; var best = 0.0; var nm = 0L; var cn = 0L; var ch = 0L; var ce = 0L; var e90 = 0L; var holds = 0L
        var p100 = 0L; var night = 0L; var early = 0L; var metro = 0L
        var hardDP = 0L; var extDia = 0L; var comebackDia = 0L; var silent = 0L; var oneHand = 0L
        var swipes = 0L; var feverStreak = 0L; var shieldSaves = 0L; var countedPlays = 0L
        var extNoMiss = 0L; var photoFin = 0L
        val songs = HashSet<String>(); val artists = HashSet<String>(); val genres = HashSet<String>()
        val groups = LinkedHashMap<Pair<String, Int>, MutableList<AttemptRow>>()
        val perDay = HashMap<Long, Int>(); val clearsPerDay = HashMap<Long, Int>()
        val playsPerSong = HashMap<String, Int>(); val bestPctPerSong = HashMap<String, Double>()
        val bestStarsPerSong = HashMap<String, Int>()
        val cal = java.util.Calendar.getInstance()
        for (r in sorted) {
            if (r.countsAsPlay) {
                countedPlays++; secs += r.durSec
                perDay[r.day] = (perDay[r.day] ?: 0) + 1
                playsPerSong[r.song] = (playsPerSong[r.song] ?: 0) + 1
                if (r.artist.isNotBlank()) artists.add(r.artist.trim().lowercase())
            }
            groups.getOrPut(r.song to r.tier) { ArrayList() }.add(r)
            if (r.feverStreakBest > feverStreak) feverStreak = r.feverStreakBest.toLong()
            if (r.failed) continue
            // ---- clears only below ----
            clearsPerDay[r.day] = (clearsPerDay[r.day] ?: 0) + 1
            songs.add(r.song)
            if (r.genre.isNotBlank()) genres.add(r.genre.trim().lowercase())
            if (r.pct > (bestPctPerSong[r.song] ?: 0.0)) bestPctPerSong[r.song] = r.pct
            val st = if (r.stars in 0..5) r.stars else starsOf(r.pct, r.tier)
            if (st > (bestStarsPerSong[r.song] ?: 0)) bestStarsPerSong[r.song] = st
            val medal = StatMath.medalOf(r.pct)
            if (r.pct >= 0.90) c90++
            if (r.pct > best) best = r.pct
            when (r.tier) { 0 -> cn++; 1 -> ch++; 2 -> ce++ }
            if (r.tier >= 1 && r.miss == 0) nm++
            if (r.tier == 2 && r.pct >= 0.90) e90++
            holds += if (r.holdsHit >= 0) r.holdsHit else r.holds
            if (medal == 4) p100++   // Diamond Perfect = max score, one ladder
            if (r.tier == 1 && medal == 4) hardDP++
            if (r.tier == 2 && medal >= 3) extDia++
            if (r.tier == 2 && r.miss == 0) extNoMiss++
            if (r.shieldUsed) {
                shieldSaves++
                if (r.shieldAtPct >= 0.90) photoFin++
                // Comeback (V35): shield spent in the final 10%, Diamond finish
                if (r.shieldAtPct >= 0.90 && medal >= 3) comebackDia++
            }
            if (medal == 4 && r.shieldArmedEnd && !r.shieldUsed) silent++
            if (r.oneHand && r.tier == 1 && medal >= 3) oneHand++
            swipes += when {
                r.perfectSwipes >= 0 -> r.perfectSwipes
                r.swipes >= 0 -> r.swipes
                else -> 0
            }
            cal.timeInMillis = r.ts
            val h = cal.get(java.util.Calendar.HOUR_OF_DAY)
            if (h in 0..3) night++
            if (h in 5..6) early++
            // Metronome (V35 buffed): 500+ notes, sd under 15ms, Diamond
            if (r.notes >= 500 && r.sdMs > 0.0 && r.sdMs < 15.0 && medal >= 3) metro++
        }
        var improve = 0L; var comebacks = 0L; var phoenix = 0L; var pb = 0L
        for (list in groups.values) {
            var run = 0; var maxRun = 0; var prev = -1.0
            var fails = 0; var topScore = -1
            for (r in list) {
                if (r.failed) { fails++; continue }
                if (fails >= 1) comebacks++
                if (fails >= 3) phoenix++
                fails = 0
                if (prev >= 0.0) { if (r.pct > prev) { run++; if (run > maxRun) maxRun = run } else run = 0 }
                prev = r.pct
                if (topScore >= 0 && r.score > topScore) pb++
                if (r.score > topScore) topScore = r.score
            }
            if (maxRun > improve) improve = maxRun.toLong()
        }
        val days = perDay.keys.sorted()
        var streak = 0L; var run = 0L; var last = Long.MIN_VALUE
        for (d in days) { run = if (d == last + 1) run + 1 else 1; if (run > streak) streak = run; last = d }
        return Metrics(
            countedPlays, secs.toLong(), c90, (best * 100).toLong(), nm, cn, ch, ce, e90, holds, songs.size.toLong(),
            artists.size.toLong(), improve, comebacks, pb, streak, (perDay.values.maxOrNull() ?: 0).toLong(), p100, phoenix, night, early, metro,
            clearsInDay = (clearsPerDay.values.maxOrNull() ?: 0).toLong(),
            loyalMax = (playsPerSong.values.maxOrNull() ?: 0).toLong(),
            hardDiamondPerfect = hardDP, extremeDiamond = extDia, comebackDiamond = comebackDia,
            silentShield = silent, oneHandKing = oneHand, genreClears = genres.size.toLong(),
            medalSongs = bestPctPerSong.values.count { StatMath.medalOf(it) > 0 }.toLong(),
            diamondSongs = bestPctPerSong.values.count { StatMath.medalOf(it) >= 3 }.toLong(),
            starTotal = bestStarsPerSong.values.sum().toLong(),
            swipeTotal = swipes, feverStreakBest = feverStreak, shieldSaves = shieldSaves,
            extremeNoMiss = extNoMiss, photoFinish = photoFin,
        )
    }
}
