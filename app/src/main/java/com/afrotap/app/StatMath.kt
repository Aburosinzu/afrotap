package com.afrotap.app

import kotlin.math.sqrt

/** Timing summary of one play. bins: [< -120ms, -120..-80, -80..-40, -40..-15, +-15 (on time), 15..40, 40..80, 80..120, > 120ms]. */
class TimingSummary(val early: Int, val late: Int, val meanMs: Double, val sdMs: Double, val bins: IntArray)

/** Pure helpers (no Android) so they can be unit-tested on the JVM. */
object StatMath {
    private val EDGES = floatArrayOf(-0.120f, -0.080f, -0.040f, -0.015f, 0.015f, 0.040f, 0.080f, 0.120f)

    /** errs = seconds, negative = hit too early (same sign as Game.errs). */
    fun timing(errs: List<Float>): TimingSummary {
        val bins = IntArray(9)
        var early = 0
        var late = 0
        var sum = 0.0
        for (e in errs) {
            var b = 0
            while (b < 8 && e >= EDGES[b]) b++
            bins[b]++
            if (e < -0.015f) early++ else if (e > 0.015f) late++
            sum += e * 1000.0
        }
        val n = errs.size
        val mean = if (n == 0) 0.0 else sum / n
        var sd = 0.0
        if (n > 1) {
            var s = 0.0
            for (e in errs) { val d = e * 1000.0 - mean; s += d * d }
            sd = sqrt(s / (n - 1))
        }
        return TimingSummary(early, late, mean, sd, bins)
    }

    /** How much better the latest plays are than the first ones (fraction, e.g. 0.12 = +12 points). Null if too few plays. */
    fun improvement(pcts: List<Double>): Double? {
        if (pcts.size < 4) return null
        val k = minOf(3, pcts.size / 2)
        return pcts.takeLast(k).average() - pcts.take(k).average()
    }

    fun duration(secs: Double): String {
        val m = (secs / 60).toLong()
        return if (m >= 60) "${m / 60}h ${m % 60}m" else if (m >= 1) "${m}m" else "${secs.toLong()}s"
    }

    // ---- song medals: the ONE ladder (V12) ----
    // Beatstar-style, after 5 stars: Gold 97, Platinum 98, Diamond 99,
    // Diamond Perfect = max score. Every surface (Trophies, song cards,
    // Records counts, best-medal labels) must go through medalOf/medalName;
    // achievement tiers (Ach.TIER_LABELS, Bronze..Diamond) are a different
    // system and are labelled "tier" wherever they are shown.
    // pct is score/maxScore. DP allows a hair of float slack (>= .9999)
    // so a true max score that round-trips through storage still counts,
    // but 99.9% is Diamond, not DP.
    fun medalOf(pct: Double): Int = when {
        pct >= 0.9999 -> 4
        pct >= 0.99 -> 3
        pct >= 0.98 -> 2
        pct >= 0.97 -> 1
        else -> 0
    }

    fun medalName(medal: Int): String = when (medal) {
        1 -> "Gold"; 2 -> "Platinum"; 3 -> "Diamond"; 4 -> "Diamond Perfect"
        else -> ""
    }

    /** Counts indexed by medal (0 = no medal .. 4 = Diamond Perfect). */
    fun medalCounts(pcts: Iterable<Double>): IntArray {
        val out = IntArray(5)
        for (pct in pcts) out[medalOf(pct)]++
        return out
    }

    fun histToString(b: IntArray) = b.joinToString(",")
    fun histFromString(s: String): IntArray {
        val p = s.split(",")
        return IntArray(9) { p.getOrNull(it)?.toIntOrNull() ?: 0 }
    }
}
