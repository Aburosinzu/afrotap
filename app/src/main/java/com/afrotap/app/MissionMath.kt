package com.afrotap.app

import java.util.Calendar
import kotlin.math.roundToInt

/** One mission for a week or month. metric: plays, clears, clearsAcc, hard, fc, songs, days,
 *  dna:<tag> (clears of songs with that Music DNA tag), dnaSongs:<tag> (different such songs). */
class Mission(val id: String, val title: String, val metric: String, val goal: Long, val xp: Int, val minPct: Double = 0.0)

/** How the player has been playing lately; goals are set slightly above it. */
class SkillProfile(val avgPct: Double, val playsPerWeek: Double, val hardShare: Double)

/** Pure logic (no Android) for adaptive weekly and monthly missions. */
object MissionMath {
    private fun cal(ts: Long): Calendar { val c = Calendar.getInstance(); c.firstDayOfWeek = Calendar.MONDAY; c.timeInMillis = ts; return c }
    private fun midnight(c: Calendar) { c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0) }

    /** Start (inclusive) and end (exclusive) of the week (Mon-Sun) or month that contains ts. */
    fun range(scope: String, ts: Long): Pair<Long, Long> {
        val c = cal(ts); midnight(c)
        if (scope == "week") { c.set(Calendar.DAY_OF_WEEK, Calendar.MONDAY); val s = c.timeInMillis; c.add(Calendar.DAY_OF_YEAR, 7); return s to c.timeInMillis }
        c.set(Calendar.DAY_OF_MONTH, 1); val s = c.timeInMillis; c.add(Calendar.MONTH, 1); return s to c.timeInMillis
    }

    fun periodKey(scope: String, ts: Long): String {
        val s = cal(range(scope, ts).first)
        return if (scope == "week") "w:%04d-%02d-%02d".format(s.get(Calendar.YEAR), s.get(Calendar.MONTH) + 1, s.get(Calendar.DAY_OF_MONTH))
        else "m:%04d-%02d".format(s.get(Calendar.YEAR), s.get(Calendar.MONTH) + 1)
    }

    /** Profile from the 28 days before [before]; sensible defaults for a new player. */
    fun profile(rows: List<AttemptRow>, before: Long): SkillProfile {
        val recent = rows.filter { it.ts < before && it.ts >= before - 28 * 86400000L }
        if (recent.isEmpty()) return SkillProfile(0.75, 8.0, 0.2)
        val clears = recent.filter { !it.failed }
        val avg = if (clears.isEmpty()) 0.75 else clears.map { it.pct }.average()
        val hard = if (clears.isEmpty()) 0.2 else clears.count { it.tier >= 1 }.toDouble() / clears.size
        return SkillProfile(avg, recent.size / 4.0, hard)
    }

    private fun clamp(v: Double, lo: Int, hi: Int) = v.roundToInt().coerceIn(lo, hi).toLong()

    /** Music DNA tags a challenge can be built on (exact dnaTags names). */
    val DNA_TAGS = listOf("Chill", "High Energy", "Vocal")

    /**
     * One DNA challenge for a period, or null when no song has been analysed
     * into a DNA tag yet. [dnaCounts] = analysed songs per tag (from the
     * dna_<song> prefs); [seed] rotates the tag between periods so Chill /
     * High Energy / Vocal take turns. Weekly counts repeat clears, monthly
     * counts different songs (goal capped at how many such songs exist).
     */
    fun dnaMission(scope: String, p: SkillProfile, dnaCounts: Map<String, Int>, seed: Int): Mission? {
        val tags = DNA_TAGS.filter { (dnaCounts[it] ?: 0) > 0 }
        if (tags.isEmpty()) return null
        val tag = tags[((seed % tags.size) + tags.size) % tags.size]
        val have = dnaCounts[tag] ?: 0
        return if (scope == "week") {
            val goal = clamp(p.playsPerWeek * 0.35, 2, 6)
            Mission("w_dna", "DNA challenge: clear $goal $tag songs", "dna:$tag", goal, 60)
        } else {
            val goal = clamp(p.playsPerWeek * 1.2, 3, 12).coerceAtMost(have.toLong())
            Mission("m_dna", "DNA challenge: clear $goal different $tag songs", "dnaSongs:$tag", goal, 180)
        }
    }

    fun generate(scope: String, p: SkillProfile, dnaCounts: Map<String, Int> = emptyMap(), seed: Int = 0): List<Mission> {
        val dna = dnaMission(scope, p, dnaCounts, seed)
        if (scope == "week") {
            val plays = clamp(p.playsPerWeek * 1.2, 5, 40)
            val acc = clamp(p.avgPct * 100 + 3, 60, 97)
            val n = if (p.playsPerWeek >= 20) 5L else 3L
            val third = when {
                p.hardShare >= 0.4 -> Mission("w_hard", "Clear 4 songs on Hard or Extreme", "hard", 4, 60)
                p.avgPct >= 0.85 -> Mission("w_fc", "Get a Perfect Run", "fc", 1, 60)
                else -> Mission("w_hard", "Clear a song on Hard", "hard", 1, 60)
            }
            return listOfNotNull(
                Mission("w_plays", "Play $plays songs", "plays", plays, 40),
                Mission("w_acc", "Clear $n songs with $acc%+ accuracy", "clearsAcc", n, 60, acc / 100.0),
                third, dna,
            )
        }
        val days = if (p.playsPerWeek >= 21) 18L else if (p.playsPerWeek >= 10) 12L else 8L
        return listOfNotNull(
            Mission("m_days", "Play on $days different days", "days", days, 150),
            Mission("m_clears", "Clear ${clamp(p.playsPerWeek * 4 * 0.9, 12, 120)} songs", "clears", clamp(p.playsPerWeek * 4 * 0.9, 12, 120), 150),
            Mission("m_songs", "Clear ${clamp(p.playsPerWeek * 4 * 0.5, 6, 60)} different songs", "songs", clamp(p.playsPerWeek * 4 * 0.5, 6, 60), 200),
            dna,
        )
    }

    /**
     * Progress toward a mission, from the plays inside its period.
     * [dnaOf] resolves a song's stored Music DNA tags (dna_<song> prefs);
     * only DNA missions consult it, everything else ignores it.
     */
    fun progress(m: Mission, rows: List<AttemptRow>, dnaOf: (String) -> List<String> = { emptyList() }): Long = when {
        m.metric.startsWith("dnaSongs:") -> {
            val tag = m.metric.removePrefix("dnaSongs:")
            rows.filter { !it.failed && tag in dnaOf(it.song) }.map { it.song }.toSet().size.toLong()
        }
        m.metric.startsWith("dna:") -> {
            val tag = m.metric.removePrefix("dna:")
            rows.count { !it.failed && tag in dnaOf(it.song) }.toLong()
        }
        else -> when (m.metric) {
            "plays" -> rows.size.toLong()
            "clears" -> rows.count { !it.failed }.toLong()
            "clearsAcc" -> rows.count { !it.failed && it.pct >= m.minPct }.toLong()
            "hard" -> rows.count { !it.failed && it.tier >= 1 }.toLong()
            "fc" -> rows.count { !it.failed && it.miss == 0 }.toLong()
            "songs" -> rows.filter { !it.failed }.map { it.song }.toSet().size.toLong()
            "days" -> rows.map { it.day }.toSet().size.toLong()
            else -> 0L
        }
    }

    fun encode(list: List<Mission>): String = list.joinToString("\n") { listOf(it.id, it.title, it.metric, it.goal, it.xp, it.minPct).joinToString("\t") }
    fun decode(s: String): List<Mission> = s.split("\n").mapNotNull { line ->
        val p = line.split("\t")
        if (p.size < 6) null else Mission(p[0], p[1], p[2], p[3].toLongOrNull() ?: return@mapNotNull null, p[4].toIntOrNull() ?: return@mapNotNull null, p[5].toDoubleOrNull() ?: 0.0)
    }
}
