package com.afrotap.app

import kotlin.math.*

class Section(val start: Double, val end: Double, val energy: Double)

/** 8-bar sections on the beat grid, scored by loudness and note density. */
fun sections(a: Analysis): List<Section> {
    val bar = 4 * 60.0 / a.bpm; val len = 8 * bar; val bounds = ArrayList<Double>(); bounds.add(0.0)
    var t = a.ph + len; while (t < a.dur - len * .5) { bounds.add(t); t += len }; bounds.add(a.dur)
    val sd = DoubleArray(bounds.size - 1); val sn = DoubleArray(bounds.size - 1)
    for (i in 0 until bounds.size - 1) {
        val f0 = max(0, ((bounds[i] - a.c0) / a.dt).toInt()); val f1 = min(a.lo.size, ((bounds[i + 1] - a.c0) / a.dt).toInt())
        var s = 0.0; for (f in f0 until f1) s += a.lo[f] + a.mid[f]
        sd[i] = if (f1 > f0) s / (f1 - f0) else 0.0
        sn[i] = a.c.count { it.t >= bounds[i] && it.t < bounds[i + 1] } / max(1.0, bounds[i + 1] - bounds[i])
    }
    val md = max(1e-9, sd.average()); val mn = max(1e-9, sn.average())
    return List(sd.size) { i -> Section(bounds[i], bounds[i + 1], .5 * sd[i] / md + .5 * sn[i] / mn) }
}

/** Always five stages (INTRO, 2, 3, 4, FINAL), each boundary snapped to a bar line. */
fun stageStarts(a: Analysis): List<Double> { val bar = 4 * 60.0 / a.bpm; return List(5) { i -> if (i == 0) 0.0 else a.ph + round((a.dur * i / 5 - a.ph) / bar) * bar } }

// ---- V14 New engine: section lead-layer commitment ----

const val LEAD_BALANCED = 0
const val LEAD_VOCAL = 1
const val LEAD_BEAT = 2

/** A musical section plus the layer the chart commits to inside it. */
class LeadSection(val start: Double, val end: Double, val lead: Int)

/**
 * Sections for charting (New engine only; Classic trim/preview keep using
 * sections() above untouched). Starts from the 8-bar sections, then refines
 * each interior boundary to the strongest novelty nearby — Foote-style:
 * distance between mean band-energy features (lo/mid, normalised) in the 4s
 * before vs after a candidate boundary — and snaps it to the nearest tracked
 * beat, so phase re-anchors at real section changes instead of drifting
 * through them. Lead layer per section from centre-voice activity, vocal-tap
 * rate and voice-region share: vocal-active sections chart the voice,
 * quiet-voice sections chart the beat, the rest stay balanced.
 */
fun leadSections(a: Analysis, vt: VoiceTrack?): List<LeadSection> {
    val base = sections(a)
    if (base.size <= 1) return base.map { LeadSection(it.start, it.end, leadOf(a, vt, it.start, it.end)) }
    // novelty on band energies, sampled every 0.25s
    fun feature(t0: Double, t1: Double): DoubleArray {
        val f0 = max(0, ((t0 - a.c0) / a.dt).toInt()); val f1 = min(a.lo.size, ((t1 - a.c0) / a.dt).toInt())
        if (f1 <= f0) return doubleArrayOf(0.0, 0.0)
        var sl = 0.0; var sm = 0.0
        for (f in f0 until f1) { sl += a.lo[f]; sm += a.mid[f] }
        val n = (f1 - f0).toDouble()
        return doubleArrayOf(sl / n / max(1e-9, a.lm.toDouble()), sm / n / max(1e-9, a.mm.toDouble()))
    }
    fun novelty(t: Double): Double {
        val before = feature(t - 4.0, t); val after = feature(t, t + 4.0)
        val dl = before[0] - after[0]; val dm = before[1] - after[1]
        return sqrt(dl * dl + dm * dm)
    }
    val bounds = ArrayList<Double>(); bounds.add(0.0)
    for (i in 1 until base.size) {
        val nominal = base[i].start
        var bestT = nominal; var bestN = -1.0
        var t = nominal - 3.0
        while (t <= nominal + 3.0) {
            if (t > bounds.last() + 6.0 && t < a.dur - 4.0) {
                val nv = novelty(t); if (nv > bestN) { bestN = nv; bestT = t }
            }
            t += .25
        }
        // snap to the nearest tracked beat (re-anchor phase at the boundary);
        // global bar phase only when no beats were tracked
        if (a.beats.isNotEmpty()) { var bd = 1e9; for (bt in a.beats) if (abs(bt - bestT) < bd) { bd = abs(bt - bestT); bestT = bt } }
        if (bestT > bounds.last() + 6.0 && bestT < a.dur - 2.0) bounds.add(bestT)
    }
    bounds.add(a.dur)
    return (0 until bounds.size - 1).map { i ->
        LeadSection(bounds[i], bounds[i + 1], leadOf(a, vt, bounds[i], bounds[i + 1]))
    }
}

/**
 * V16 section lead by vocal ABSENCE (ENGINE_PROOF.md step 4). The old
 * evidence scores saturated — centre voice is active 80-85% of frames on
 * vocal songs, so every unit voted vocal and intros/breaks got verse
 * treatment. Now a unit is BEAT only when the voice is genuinely absent
 * (active <25% AND voc rate <0.6/s), VOCAL when it is plainly present
 * (active >=45%), BALANCED between. Analyzer.leadSectionsV15 applies the
 * same rule on 4-bar units; this is the same decision for the 8-bar
 * sections above. Nucleus candidates (Cand.nuc) do not count toward the
 * voc rate — the thresholds were calibrated on centre-flux voc peaks.
 */
private fun leadOf(a: Analysis, vt: VoiceTrack?, start: Double, end: Double): Int {
    val len = max(1.0, end - start)
    val inSec = a.c.filter { it.t >= start && it.t < end }
    val reg1 = if (inSec.isEmpty()) 0.0 else inSec.count { it.reg == 1 }.toDouble() / inSec.size
    val vocRate = inSec.count { it.voc && !it.nuc } / len
    var active = -1.0
    if (vt != null && vt.flux.isNotEmpty()) {
        var on = 0; var tot = 0; var t = start
        while (t < end) { tot++; if (vt.active[vt.frame(t)]) on++; t += .1 }
        if (tot > 0) active = on.toDouble() / tot
    }
    return when {
        active >= 0 && active < .25 && vocRate < .6 -> LEAD_BEAT
        active >= .45 -> LEAD_VOCAL
        active < 0 && reg1 >= .5 -> LEAD_VOCAL
        active < 0 && reg1 < .32 -> LEAD_BEAT
        else -> LEAD_BALANCED
    }
}
