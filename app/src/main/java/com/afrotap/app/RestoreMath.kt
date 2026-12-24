package com.afrotap.app

/**
 * V36: the restore attempt row codec as pure maths. History's
 * server state blob carries attempts as positional arrays; the
 * layout (indices 0..38) is frozen — older readers ignore appended
 * indices, older rows import with grandfather defaults. Keeping
 * encode/decode here, away from SQLite/JSON, means the layout is
 * unit-tested and cannot drift between export and import.
 */
class RestoreAttempt(
    val ts: Long, val day: Long, val song: String, val tier: Int,
    val score: Int, val maxScore: Int, val pct: Double, val stars: Int,
    val perfect: Int, val great: Int, val ok: Int, val miss: Int,
    val maxCombo: Int, val fever: Int, val swipes: Int,
    val notes: Int, val holds: Int, val swipeNotes: Int,
    val early: Int, val late: Int, val meanMs: Double, val sdMs: Double,
    val hist: String, val failed: Boolean, val durSec: Double,
    val bpm: Double, val artist: String, val perfectSwipes: Int,
    val legacy: Boolean,
    // V35 appended indices 29..38
    val counted: Boolean = true, val oneHand: Boolean = false,
    val perfectHolds: Int = 0, val feverStreak: Int = 0,
    val shieldUnused: Boolean = false, val shieldUsedAt: Double = -1.0,
    val lastNoteJudge: Int = -1, val comebackNoteJudge: Int = -1,
    val genre: String = "", val songDur: Double = 0.0,
) {
    /** Union key: re-imports and two-phone merges never
     *  double-count the same play. */
    val dedupeKey: String get() = "$ts|$song|$tier|$score"
}

object RestoreMath {
    /** Positional row, indices frozen (see class doc). Scaled
     *  integers keep the blob compact: pct x100000, the rest x10. */
    fun encode(a: RestoreAttempt): List<Any> = listOf(
        a.ts, a.day, a.song, a.tier,
        a.score, a.maxScore,
        (a.pct * 100000).toInt(), a.stars,
        a.perfect, a.great, a.ok, a.miss,
        a.maxCombo, a.fever, a.swipes,
        a.notes, a.holds, a.swipeNotes,
        a.early, a.late,
        (a.meanMs * 10).toInt(), (a.sdMs * 10).toInt(),
        a.hist,
        if (a.failed) 1 else 0,
        (a.durSec * 10).toInt(), (a.bpm * 10).toInt(),
        a.artist,
        a.perfectSwipes, if (a.legacy) 1 else 0,
        if (a.counted) 1 else 0,
        if (a.oneHand) 1 else 0, a.perfectHolds,
        a.feverStreak, if (a.shieldUnused) 1 else 0,
        (a.shieldUsedAt * 10).toInt(),
        a.lastNoteJudge, a.comebackNoteJudge,
        a.genre, (a.songDur * 10).toInt(),
    )

    /** Null for a row too short to be an attempt (pre-V31 shape
     *  is 29; anything shorter is not ours). Pre-V35 rows keep
     *  the play they were credited with (counted = true). */
    fun decode(row: List<Any?>): RestoreAttempt? {
        if (row.size < 29) return null
        fun num(i: Int): Double = when (val v = row.getOrNull(i)) {
            is Number -> v.toDouble()
            is String -> v.toDoubleOrNull() ?: 0.0
            is Boolean -> if (v) 1.0 else 0.0
            else -> 0.0
        }
        fun int(i: Int) = num(i).toInt()
        fun str(i: Int) = row.getOrNull(i)?.toString() ?: ""
        return RestoreAttempt(
            ts = num(0).toLong(), day = num(1).toLong(),
            song = str(2), tier = int(3),
            score = int(4), maxScore = int(5),
            pct = int(6) / 100000.0, stars = int(7),
            perfect = int(8), great = int(9), ok = int(10),
            miss = int(11), maxCombo = int(12), fever = int(13),
            swipes = int(14), notes = int(15), holds = int(16),
            swipeNotes = int(17), early = int(18), late = int(19),
            meanMs = int(20) / 10.0, sdMs = int(21) / 10.0,
            hist = str(22).ifEmpty { "0,0,0,0,0,0,0,0,0" },
            failed = int(23) == 1,
            durSec = int(24) / 10.0, bpm = int(25) / 10.0,
            artist = str(26), perfectSwipes = int(27),
            legacy = int(28) == 1,
            counted = if (row.size > 29) int(29) == 1 else true,
            oneHand = int(30) == 1, perfectHolds = int(31),
            feverStreak = int(32), shieldUnused = int(33) == 1,
            shieldUsedAt = if (row.size > 34) int(34) / 10.0 else -1.0,
            lastNoteJudge = if (row.size > 35) int(35) else -1,
            comebackNoteJudge = if (row.size > 36) int(36) else -1,
            genre = str(37), songDur = int(38) / 10.0,
        )
    }
}

/**
 * V35 canonical stars, the pure core: the one star number is the
 * max of every star fact the player has (earned, legacy-inclusive,
 * displayed floor, gate ratchet, restored floors). It only ever
 * ratchets up — display, gates, equip, Wrapped, Tour and restore
 * all read it, so a restored 84 unlocks the 80-star cassette and
 * the 75-star avatar everywhere at once.
 */
fun canonicalStarTotal(candidates: Iterable<Int>): Int =
    candidates.maxOrNull()?.coerceAtLeast(0) ?: 0
