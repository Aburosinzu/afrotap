package com.afrotap.app

import kotlin.math.*

class Pcm(val data: ShortArray, val sr: Int, val ch: Int) { val dur get() = data.size / ch.toDouble() / sr }
class Cand(val t: Double, val s: Float, val reg: Int, val lane: Int, val fr: Int, val ok: Boolean = true,
           /** True only for voice-flux peaks (see vocalPeaks). Since V25 these
            *  never enter a chart — they only measure speech rate for tier
            *  classification. Chart candidates are Classic's, voc=false. */
           val voc: Boolean = false,
           /** Event quality 0..1 for voice-flux peaks. Classic candidates keep 1. */
           val q: Float = 1f,
           /** Strength relative to local background for voice-flux peaks. Classic candidates keep 1. */
           val rel: Float = 1f,
           /** Legacy syllable-nucleus flag (Sections reads it). No chart candidate sets it since V25. */
           val nuc: Boolean = false)
class Analysis(val c: List<Cand>, val lo: FloatArray, val mid: FloatArray, val lm: Float, val mm: Float, val lx: Float, val dt: Double, val c0: Double, val bpm: Double, val ph: Double, val dur: Double, val lock: Double = 0.0,
               /** Legacy field, always empty (both engines use the one global grid). Kept so Sections/trimmed callers compile unchanged. */
               val beats: DoubleArray = DoubleArray(0))
class Note(val t: Double, val lane: Int, val dur: Double, val sw: Int = 0) { var done = false; var held = false; var again = false; var headJudge = -1; var heldTau = Double.NaN }

private class Fft(val n: Int) {
    val cs = DoubleArray(n / 2) { cos(2 * PI * it / n) }; val sn = DoubleArray(n / 2) { -sin(2 * PI * it / n) }
    val rev = IntArray(n)
    init { val bits = Integer.numberOfTrailingZeros(n); for (i in 0 until n) rev[i] = Integer.reverse(i) ushr (32 - bits) }
    fun run(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until n) { val j = rev[i]; if (j > i) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t } }
        var len = 2
        while (len <= n) {
            val half = len / 2; val step = n / len; var i = 0
            while (i < n) {
                for (k in 0 until half) {
                    val wr = cs[k * step]; val wi = sn[k * step]; val a = i + k; val b = a + half
                    val xr = re[b] * wr - im[b] * wi; val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi; re[a] += xr; im[a] += xi
                }
                i += len
            }
            len *= 2
        }
    }
}

var snapEnabled = true
var gridConf = 0.0
var GRID_LOCK = 0.80
var REFINE_BIAS = 0.0
const val BIAS = 0.0035

/** Flow-aware analysis: SuperFlux-style onsets on three regions (bass, voice/melody, highs) plus a percussion-based beat grid. */
/**
 * V25 engine (Aburosinzu's verdict 2026-12-23: Classic beat the V24
 * merged New too; New's only win, NF STORY, came from its Extreme
 * speech classification). "New" is therefore Classic + Extreme density
 * only: Classic analysis/charting/timing/lanes exactly, plus the
 * speech-rate tier floor in tierScore, which lifts dense talk-rap to
 * Extreme so Classic's own candidates chart at the Extreme gap. No
 * deep-separation (or centre-voice/nucleus) candidates are added to
 * any chart. Analysis is Classic for BOTH engines — same candidates,
 * same -4ms voice bias, same global-grid snap — so [newEngine] changes
 * nothing here; the whole difference lives in tierScore/versionChart.
 * Classic charts are byte-identical to before.
 */
fun analyze(p: Pcm, newEngine: Boolean = false): Analysis {
    val dur = p.dur
    val f = max(1, (p.sr / 22050.0).roundToInt()); val sr2 = p.sr.toDouble() / f; val m = p.data.size / p.ch / f
    val x = FloatArray(m) { i -> var s = 0f; for (j in 0 until f) { val k = (i * f + j) * p.ch; s += if (p.ch == 1) p.data[k] / 32768f else (p.data[k] + p.data[k + 1]) / 65536f }; s / f }
    val N = 1024; val H = (0.02 * sr2).roundToInt(); val dt = H / sr2; val c0 = (N / 2) / sr2 - BIAS; val n = (m - N) / H
    if (n < 200) return Analysis(emptyList(), FloatArray(1), FloatArray(1), 1f, 1f, 1f, dt, c0, 100.0, 0.0, dur)
    val nb = 72; val fmin = 50.0; val fmax = min(9000.0, sr2 / 2 * .95)
    val edges = DoubleArray(nb + 1) { fmin * (fmax / fmin).pow(it.toDouble() / nb) }
    val b0 = IntArray(nb); val b1 = IntArray(nb); val reg = IntArray(nb)
    for (b in 0 until nb) { b0[b] = (edges[b] * N / sr2).toInt().coerceAtLeast(1); b1[b] = max(b0[b] + 1, ceil(edges[b + 1] * N / sr2).toInt()); val c = sqrt(edges[b] * edges[b + 1]); reg[b] = if (c < 200) 0 else if (c < 4000) 1 else 2 }
    val fft = Fft(N); val win = DoubleArray(N) { .5 - .5 * cos(2 * PI * it / N) }; val re = DoubleArray(N); val im = DoubleArray(N)
    val S = FloatArray(n * nb); val lo = FloatArray(n); val mid = FloatArray(n) // flat: one alloc, same values
    for (i in 0 until n) {
        for (k in 0 until N) { re[k] = x[i * H + k] * win[k]; im[k] = 0.0 }
        fft.run(re, im); var el = 0.0; var em = 0.0
        for (b in 0 until nb) {
            var s = 0.0; for (k in b0[b] until b1[b]) s += sqrt(re[k] * re[k] + im[k] * im[k])
            val mag = s / (b1[b] - b0[b]) / (N / 4.0); S[i * nb + b] = ln(1.0 + 40.0 * mag).toFloat()
            if (reg[b] == 0) el += s else if (reg[b] == 1) em += s
        }
        lo[i] = el.toFloat(); mid[i] = em.toFloat()
    }
    val mu = 2; val fr3 = Array(3) { FloatArray(n) }; val cn = FloatArray(n); val cd = FloatArray(n)
    for (i in mu until n) for (b in 0 until nb) {
        val pm = (i - mu) * nb
        var r = S[pm + b]; if (b > 0) r = max(r, S[pm + b - 1]); if (b < nb - 1) r = max(r, S[pm + b + 1])
        val d = S[i * nb + b] - r; if (d > 0) { fr3[reg[b]][i] += d; cn[i] += d * b; cd[i] += d }
    }
    val mn = DoubleArray(3) { r -> max(1e-9, fr3[r].sum() / n.toDouble()) }
    val w = doubleArrayOf(1.0, 1.2, .6)
    val fl = FloatArray(n) { i -> (fr3[0][i] / mn[0] * w[0] + fr3[1][i] / mn[1] * w[1] + fr3[2][i] / mn[2] * w[2]).toFloat() }
    val fb = FloatArray(n) { i -> (fr3[0][i] / mn[0] + .6 * fr3[2][i] / mn[2]).toFloat() }
    var best = 0.0; var bl = 0; val lmin = (60.0 / 180 / dt).roundToInt(); val lmax = (60.0 / 70 / dt).roundToInt()
    fun ac(L: Int): Double { if (L >= n) return 0.0; var s = 0.0; for (i in L until n) s += fb[i] * fb[i - L]; return s / (n - L) }
    for (L in lmin..lmax) {
        val bp0 = 60.0 / (L * dt); val prior = exp(-.5 * (ln(bp0 / 105.0) / ln(2.0) / .7).pow(2))
        val s = (ac(L) + .5 * ac(2 * L) + .25 * ac(4 * L)) * prior; if (s > best) { best = s; bl = L }
    }
    if (bl == 0) bl = (.6 / dt).roundToInt()
    val b0bpm = 60.0 / (bl * dt); var bb = b0bpm; var bp = 0.0; var bs = -1.0; var bpm = b0bpm - 4
    while (bpm <= b0bpm + 4) {
        val p2 = 60 / bpm / dt; var ph = 0.0
        while (ph < p2) { var s = 0.0; var xx = ph; while (xx < n - 1) { s += fb[xx.roundToInt()]; xx += p2 }; if (s > bs) { bs = s; bb = bpm; bp = ph }; ph += .5 }
        bpm += .05
    }
    val stepS = 60 / bb / 4; val g0 = bp * dt + c0
    // fine timing: 1 ms band envelopes place each onset on the real attack of its sound
    val spm = sr2 / 1000.0; val nm = (m / spm).toInt(); val fe = Array(3) { FloatArray(nm) }
    run {
        val kl = 1 - exp(-2 * PI * 200 / sr2); val kh = 1 - exp(-2 * PI * 3500 / sr2); val km = 1 - exp(-2 * PI * 4000 / sr2); var l = 0.0; var h = 0.0; var md = 0.0
        for (i in 0 until nm) {
            var e0 = 0.0; var e1 = 0.0; var e2 = 0.0; val s0 = (i * spm).toInt(); val s1 = ((i + 1) * spm).toInt().coerceAtMost(m)
            for (k in s0 until s1) { val v = x[k].toDouble(); l += kl * (v - l); h += kh * (v - h); md += km * (v - md); e0 += abs(l); e1 += abs(md - l); e2 += abs(v - h) }
            val c = (s1 - s0).coerceAtLeast(1); fe[0][i] = (e0 / c).toFloat(); fe[1][i] = (e1 / c).toFloat(); fe[2][i] = (e2 / c).toFloat()
        }
        for (rr in 0..2) { val a2 = fe[rr].copyOf(); for (i in 2 until nm - 2) fe[rr][i] = (a2[i - 2] + a2[i - 1] + a2[i] + a2[i + 1] + a2[i + 2]) / 5 }
    }
    var lastOk = true
    fun refine(t: Double, rg: Int): Double {
        val c = (t * 1000).toInt(); val lo = max(3, c - 35); val hi = min(nm - 4, c + 35); if (hi <= lo) return t
        var bi = -1; var bs = 0f; var sum = 0f
        for (i in lo..hi) { val sl = fe[rg][i + 2] - fe[rg][i - 2]; sum += abs(sl); if (sl > bs) { bs = sl; bi = i } }
        lastOk = bi >= 0 && bs > 2.5f * sum / (hi - lo + 1)
        return if (lastOk) (bi + .5) / 1000.0 + REFINE_BIAS else t
    }
    class R(val t: Double, val s: Float, val reg: Int, val cen: Float, val ok: Boolean = true)
    val rs = ArrayList<R>()
    for (i in 3 until n - 12) {
        var isMax = true; for (j in i - 2..i + 2) if (fl[j] > fl[i]) isMax = false
        if (isMax) {
            // local mean only for peaks (was computed for every frame)
            var mm = 0.0; var k = 0; for (j in max(0, i - 50) until min(n, i + 50)) { mm += fl[j]; k++ }; mm /= k
            val v = doubleArrayOf(fr3[0][i] / mn[0] * w[0], fr3[1][i] / mn[1] * w[1], fr3[2][i] / mn[2] * w[2])
            val rg = if (v[0] >= v[1] && v[0] >= v[2]) 0 else if (v[1] >= v[2]) 1 else 2
            if (fl[i] > mm * 1.5 + 1.5) {
                var num = 0f; var den = 0f; for (j in i - 1..i + 1) { num += cn[j]; den += cd[j] }
                // Classic timing, both engines: flat -4ms voice bias, refine
                // on the 1ms band envelope.
                val t = refine(i * dt + c0 - (if (rg == 1) .004 else 0.0), rg); val okk = lastOk
                if (t > 1.0) rs.add(R(t, fl[i], rg, if (den > 0) num / den / nb else .5f, okk))
            }
        }
    }
    // how tightly does this song lock to its grid? quantised tracks get strong snapping, loose or live ones only a light touch
    val ms = rs.map { it.s }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }; val perc = rs.filter { it.reg != 1 && it.s >= ms }
    gridConf = if (perc.isEmpty()) 0.0 else perc.count { val q = ((it.t - g0) / stepS).roundToInt(); abs(it.t - (g0 + q * stepS)) < .025 }.toDouble() / perc.size
    val snapTol = if (gridConf > GRID_LOCK) .4 else .12
    fun snapped(r0: R): R {
        if (!snapEnabled || r0.reg == 1) return r0
        val q = ((r0.t - g0) / stepS).roundToInt(); val gt = g0 + q * stepS
        return if (abs(r0.t - gt) <= snapTol * stepS) R(gt, r0.s, r0.reg, r0.cen, r0.ok) else r0
    }
    val sc = rs.map { it.cen }.sorted(); val t1 = if (sc.size > 3) sc[sc.size / 3] else .33f; val t2 = if (sc.size > 3) sc[2 * sc.size / 3] else .66f
    val c = rs.map { r0 -> val r = snapped(r0)
        Cand(r.t, r.s, r.reg, if (r.cen <= t1) 0 else if (r.cen <= t2) 1 else 2, ((r.t - c0) / dt).roundToInt(), r.ok) }
    return Analysis(c, lo, mid, (lo.sum() / n), (mid.sum() / n), max(1e-6f, lo.max()), dt, c0, bb, g0 % (60 / bb), dur, gridConf)
}

private fun gridW(a: Analysis, t: Double): Double {
    val beat = 60 / a.bpm
    for ((div, w) in listOf(1 to 1.7, 2 to 1.35, 4 to 1.1)) { val u = beat / div; val q = (t - a.ph) / u; if (abs(q - round(q)) * u < .03) return w }
    return .75
}

/**
 * Thins candidates to the requested density — the Classic greedy core,
 * shared by both engines: beat-aligned and percussive onsets win
 * contested slots, so sparse charts stay locked to the groove. Both
 * engines feed it the Classic candidate pool; New differs only in the
 * gap its tier selects. [newEngine]/[vt] are legacy parameters,
 * ignored. Classic calls are byte-identical to before.
 */
fun chartFor(a: Analysis, gap: Double, voice: Double = 1.0, newEngine: Boolean = false, vt: VoiceTrack? = null): List<Note> {
    val o: List<Cand> = run {
        val oo = ArrayList<Cand>(); val pr = ArrayList<Double>()
        for (c in a.c) {
            val p = c.s * gridW(a, c.t) * (if (c.reg == 1) voice else 1.15) * (if (c.ok) 1.0 else .6)
            if (oo.isNotEmpty() && c.t - oo.last().t < gap) { if (p > pr.last()) { oo[oo.size - 1] = c; pr[pr.size - 1] = p } } else { oo.add(c); pr.add(p) }
        }
        oo
    }
    var pl = -1; var pt = -9.0
    val out = o.mapIndexed { i, c ->
        var lane = c.lane; if (lane == pl && c.t - pt < .28) lane = (lane + 1 + i % 2) % 3
        pl = lane; pt = c.t
        var tn = a.dur; for (k in i + 1 until o.size) if (o[k].reg == c.reg) { tn = o[k].t; break }; var dur = 0.0
        val e = if (c.reg == 0) a.lo else if (c.reg == 1) a.mid else null; val em = if (c.reg == 0) a.lm else a.mm
        if (e != null && tn - c.t >= .75) {
            val j0 = c.fr + (.2 / a.dt).roundToInt(); var base = 0f; for (j in j0 until j0 + 5) base += e.getOrElse(j) { 0f }; base /= 5
            if (base >= em * .9) {
                var j = j0 + 4; var low = 0
                while (j < e.size && j * a.dt + a.c0 < tn - .12) { if (e[j] < .4 * base) { low++; if (low >= 3) break } else low = 0; j++ }
                val d = min(j * a.dt + a.c0, tn - .12) - c.t; if (d >= .6) dur = min(d, 3.5)
            }
        }
        Note(c.t, lane, dur)
    }
    // a hold never overlaps another note in any lane, is at most 1.4 s, and is dropped to a plain tap if it would be shorter than 0.5 s
    val res = ArrayList<Note>()
    for ((i, n) in out.withIndex()) {
        var dur = n.dur
        if (dur > 0) { val nx = if (i + 1 < out.size) out[i + 1].t else a.dur; dur = min(min(dur, nx - .15 - n.t), 1.4); if (dur < .5) dur = 0.0 }
        res.add(Note(n.t, n.lane, dur))
    }
    return res
}

// ---- Difficulty: rating from speed, strain, pattern and hold content (the components osu! and similar games use), then auto-selection per song ----
val GAPS = doubleArrayOf(.44, .36, .30, .25, .21, .18, .15, .13)

fun rate(n: List<Note>): Double {
    if (n.size < 8) return .5
    val win = 4.0; val b = ceil(n.last().t / win).toInt().coerceAtLeast(1); val cnt = IntArray(b)
    for (x in n) cnt[min(b - 1, (x.t / win).toInt())]++
    val nps = cnt.map { it / win }.sorted(); val mean = nps.average(); val p90 = nps[(nps.size * .9).toInt().coerceAtMost(nps.size - 1)]
    var jumps = 0; var fast = 0
    for (i in 1 until n.size) { if (abs(n[i].lane - n[i - 1].lane) == 2) jumps++; if (n[i].t - n[i - 1].t < .2) fast++ }
    val m = n.size.toDouble()
    return .9 * mean + .7 * p90 + 2.5 * jumps / m + 3.0 * fast / m + 1.0 * n.count { it.dur > 0 } / m
}
fun songType(a: Analysis): String {
    val tempo = if (a.bpm < 90) "Slow groove" else if (a.bpm < 118) "Mid-tempo" else if (a.bpm < 140) "Up-tempo" else "Fast"
    val v = a.c.count { it.reg == 1 }.toDouble() / max(1, a.c.size)
    return tempo + ", " + if (v > .45) "vocal-led" else if (v < .25) "drum-led" else "balanced"
}
/**
 * Music DNA tags for one analysed song: tempo, energy and vocal balance.
 * "Chill", "High Energy" and "Vocal" are exact tag names — the auto-playlist
 * groups in Library.kt filter on them, so don't reword those three.
 * Energy comes from candidate (onset) density plus tempo; vocal balance from
 * the share of candidates in the voice/melody region (reg 1).
 */
fun dnaTags(a: Analysis): List<String> {
    val density = a.c.size / max(1.0, a.dur) // onsets per second
    val reg1 = if (a.c.isEmpty()) 0.0 else a.c.count { it.reg == 1 }.toDouble() / a.c.size
    val tempo = if (a.bpm < 90) "Slow groove" else if (a.bpm < 118) "Mid-tempo" else if (a.bpm < 140) "Up-tempo" else "Fast"
    val energy = when {
        a.bpm >= 130 || density >= 4.5 -> "High Energy"
        a.bpm <= 102 && density <= 3.4 -> "Chill"
        else -> "Steady"
    }
    val vocal = if (reg1 > .45) "Vocal" else if (reg1 < .25) "Drum-led" else "Balanced"
    return listOf(tempo, energy, vocal)
}
fun levelName(r: Double) = if (r < 2.5) "Chill" else if (r < 4.0) "Easy" else if (r < 5.5) "Normal" else if (r < 7.0) "Hard" else "Expert"
fun targetFor(a: Analysis, skill: Double) = skill + (if (a.bpm >= 140) -.6 else if (a.bpm >= 118) -.2 else if (a.bpm < 90) .3 else 0.0)
fun autoGap(a: Analysis, skill: Double): Double {
    val t = targetFor(a, skill); var best = GAPS[2]; var bd = 1e9
    for (g in GAPS) { val d = abs(rate(chartFor(a, g)) - t); if (d < bd) { bd = d; best = g } }
    return best
}

// ---- Fixed difficulty per song: tempo (speed), how busy the song is (density) and how loosely it follows a steady beat (harder to anticipate) ----
val TIER_NAMES = listOf("NORMAL", "HARD", "EXTREME")

/** Densest-window rate (events/sec in the busiest [win]-second window). */
private fun bestRate(times: List<Double>, win: Double = 30.0): Double {
    if (times.isEmpty()) return 0.0
    var lo = 0; var best = 0
    for (hi in times.indices) { while (times[hi] - times[lo] > win) lo++; best = max(best, hi - lo + 1) }
    return best / win
}

/**
 * New-engine tier score. The tier is a property of the song — one
 * chart, cap and star thresholds follow it; there is no per-song
 * selector. The base score is the Classic tier value mapped onto this
 * scale (Classic boundaries 1.8/2.6 land exactly on
 * TIER_HARD_AT/TIER_EXTREME_AT), so a song keeps its Classic
 * classification — plus the one thing New won on: the speech-rate
 * floor in tierScore lifts dense talk-rap to Extreme, and Extreme
 * charts Classic's own candidates at the Extreme gap. Without a voice
 * track this is the provisional home-badge score (Classic tier);
 * open() recomputes with voice.
 */
const val TIER_HARD_AT = 1.65
const val TIER_EXTREME_AT = 3.2

/**
 * V22 dense talk-rap factor, 0..1 — how much this song is fast speech
 * rather than sung lines (R20: NF "Story" / Falz "Story Time" charted
 * Hard and skipped words; Aburosinzu: Extreme density, generalising by
 * speech rate, not per-song). Three gates, weakest wins:
 *  - syllable rate: gated voice peaks in the densest 30s. Falz 3.63/s,
 *    NF 3.40; clear-rhythm Eja Meja 1.70, Asa 2.37, AURORA 1.37.
 *  - pitch stability: share of active frames whose pitch barely moves
 *    from the previous frame. Speech glides constantly (Falz .73,
 *    NF .74); sung lines hold notes (Asa .80, Eja .83, AURORA .85) and
 *    a piano melody is near-frozen (.92, Idea 10 — its 3.57/s peak rate
 *    alone must not read as rap).
 *  - presence: voice active most of the song at a real syllable rate
 *    overall, so one fast bridge in a sparse song does not lift it.
 * Measured on the 7-song gate set; only Falz/NF score near 1.
 */
fun speechFactor(a: Analysis, voice: VoiceTrack?): Double {
    if (voice == null || voice.flux.isEmpty()) return 0.0
    val voc = vocalPeaks(a, voice)
    if (voc.size < 40) return 0.0
    val rateGate = ((bestRate(voc.map { it.t }) - 2.75) / .55).coerceIn(0.0, 1.0)
    if (rateGate <= 0.0) return 0.0
    var stable = 0; var tot = 0
    for (i in 1 until voice.pitch.size) {
        if (voice.active[i] && voice.active[i - 1] && voice.pitch[i] > 0f && voice.pitch[i - 1] > 0f) {
            tot++; if (abs(voice.pitch[i] - voice.pitch[i - 1]) < .5f) stable++
        }
    }
    if (tot < 200) return 0.0
    val stableGate = ((.82 - stable.toDouble() / tot) / .07).coerceIn(0.0, 1.0)
    val activeFrac = voice.active.count { it }.toDouble() / voice.active.size
    val presenceGate = min(((activeFrac - .45) / .25).coerceIn(0.0, 1.0),
        ((voc.size / max(1.0, a.dur) - 1.55) / .55).coerceIn(0.0, 1.0))
    return min(rateGate, min(stableGate, presenceGate))
}

fun tierScore(a: Analysis, voice: VoiceTrack? = null): Double {
    // Classic tier value (same formula as tierOf Classic), rescaled so
    // its 1.8/2.6 boundaries sit on the New thresholds.
    val classic = 2.0 * (a.bpm - 90) / 30 + 1.2 * (a.c.size / max(1.0, a.dur) - 3.0) + (.9 - a.lock)
    var v = TIER_HARD_AT + (classic - 1.8) * (TIER_EXTREME_AT - TIER_HARD_AT) / (2.6 - 1.8)
    if (voice != null) {
        // Dense talk-rap is Extreme by speech rate, full stop: Classic
        // read NF STORY as Normal/Hard (slow tempo, sparse drums) while
        // the player must tap every spoken syllable — the backing's
        // tempo/density is not the difficulty, the speech is. The floor
        // scales with the factor and clears the hysteresis margin at
        // factor 1, so a stored Hard flips; borderline songs grade
        // through Hard instead of jumping.
        val sf = speechFactor(a, voice)
        if (sf > 0.0) v = max(v, TIER_HARD_AT + sf * (TIER_EXTREME_AT + .38 - TIER_HARD_AT))
    }
    return v
}

/**
 * V28 canonical tier — the ONE tier derivation for a song, used by
 * home badge, library, pre-analysis, normal play (both engine
 * settings), race and therefore the leaderboard cap. [a] is the
 * trimmed chart analysis and [voice] its voice track, exactly the
 * inputs buildLaunch charts from.
 *
 * Why this exists (Let You Down: Hard on one phone, Normal on the
 * other, same song): tier used to depend on the phone — Classic
 * read the untrimmed analysis, New read the trimmed analysis plus
 * the speech floor, and a stored tier_new_ hysteresis kept an old
 * classification alive on one phone only. Same fingerprint, three
 * answers, and a 75k-cap score ranked against 50k-cap scores.
 * Now: no stored value and no engine setting can move the tier;
 * it is a pure function of the charted audio. The Classic
 * classification is preserved (tierScore's base rescale puts the
 * Classic 1.8/2.6 boundaries on these thresholds) and the speech
 * floor still lifts dense talk-rap to Extreme — Classic + Extreme
 * density, one chart.
 *
 * Boundary snap: two encodes of the same song (same fingerprint)
 * analyse to scores a few hundredths apart; a score within
 * [TIER_SNAP] below a boundary classifies as the higher tier, so
 * near-boundary encodes converge instead of splitting Normal/Hard
 * on encode noise. Deliberately one-sided and narrow.
 */
const val TIER_SNAP = .08
fun canonicalTier(a: Analysis, voice: VoiceTrack?): Int {
    var v = tierScore(a, voice)
    for (boundary in doubleArrayOf(TIER_HARD_AT, TIER_EXTREME_AT))
        if (v < boundary && v >= boundary - TIER_SNAP) v = boundary
    return if (v < TIER_HARD_AT) 0 else if (v < TIER_EXTREME_AT) 1 else 2
}

fun tierOf(a: Analysis, voice: VoiceTrack? = null, newEngine: Boolean = false): Int =
    canonicalTier(a, voice)
fun tierGap(t: Int) = doubleArrayOf(.30, .21, .15)[t]
fun tierMax(t: Int) = intArrayOf(50000, 75000, 100000)[t]

/** Rough strongest pitch (semitones) around time t, or null if nothing clear. */
fun pitchAt(p: Pcm, t: Double): Double? {
    val st = (t * p.sr).toInt(); val x = FloatArray(1024)
    if (st < 0 || (st + 4096) * p.ch > p.data.size) return null
    for (i in x.indices) { var s = 0f; for (k in 0 until 4) s += p.data[(st + i * 4 + k) * p.ch]; x[i] = s }
    val lo = p.sr / 4 / 800; val hi = p.sr / 4 / 110; var best = 0f; var lag = 0
    for (l in lo..hi) { var c = 0f; var e = 0f; var f = 0f
        for (i in 0 until 1024 - l) { c += x[i] * x[i + l]; e += x[i] * x[i]; f += x[i + l] * x[i + l] }
        val r = if (e > 0 && f > 0) c / sqrt(e * f) else 0f
        if (r > best + .02f) { best = r; lag = l } }
    return if (best < .5f || lag == 0) null else 12 * ln(p.sr / 4.0 / lag) / ln(2.0)
}
/** 1 left, 2 up, 3 right, 4 down, 5 up-left, 6 up-right, 7 down-left, 8 down-right. */
fun swipeDir(p: Pcm?, t: Double, laneStep: Int): Int {
    val a = p?.let { pitchAt(it, t + .03) }; val b = p?.let { pitchAt(it, t + .25) }
    val d = if (a != null && b != null) b - a else 0.0
    return when {
        abs(d) > 2.5 -> if (d > 0) 2 else 4
        abs(d) > .7 -> if (d > 0) (if (laneStep < 0) 5 else 6) else (if (laneStep < 0) 7 else 8)
        laneStep < 0 -> 1
        laneStep > 0 -> 3
        else -> 2
    }
}
/**
 * Syllable peaks peak-picked from the centre voice flux track.
 * V25: classification only — speechFactor measures their rate to
 * decide the Extreme density floor; they are never added to a chart
 * (Classic's own candidates chart the song). Peak-picking is unchanged
 * from V24 so the speechFactor gates keep their measured calibration.
 * Centre share-gated: a song whose centre voice is rarely active
 * (wide/double-tracked whisper, e.g. Billie) yields no peaks and so
 * no speech floor.
 */
/**
 * Load path: vocalPeaks depends only on the voice track and song
 * duration. Memoise by track identity (a rebuilt track simply misses).
 */
private val vocalPeaksMemo = ArrayList<Triple<VoiceTrack, Double, List<Cand>>>()

private fun vocalPeaks(a: Analysis, v: VoiceTrack): List<Cand> {
    synchronized(vocalPeaksMemo) {
        for ((track, dur, peaks) in vocalPeaksMemo)
            if (track === v && dur == a.dur) return peaks
    }
    val peaks = vocalPeaksUncached(a, v)
    synchronized(vocalPeaksMemo) {
        vocalPeaksMemo.removeAll { it.first === v && it.second == a.dur }
        vocalPeaksMemo.add(Triple(v, a.dur, peaks))
        while (vocalPeaksMemo.size > 4) vocalPeaksMemo.removeAt(0)
    }
    return peaks
}

private fun vocalPeaksUncached(a: Analysis, v: VoiceTrack): List<Cand> {
    val n = v.flux.size; if (n < 50) return emptyList()
    if (v.active.count { it }.toDouble() / n < .35) return emptyList()
    val act = v.flux.filterIndexed { i, _ -> v.active[i] }.sorted()
    if (act.isEmpty()) return emptyList()
    val med = act[act.size / 2].toDouble()
    val pitches = v.pitch.filterIndexed { i, x -> v.active[i] && x > 0f }.sorted()
    val pitchMed = if (pitches.isEmpty()) 0f else pitches[pitches.size / 2]
    val pre = DoubleArray(n + 1); for (i in 0 until n) pre[i + 1] = pre[i] + v.flux[i]
    val out = ArrayList<Cand>()
    var prevI = -999; var prevFlux = 0f; var prevPitch = 0f
    for (i in 2 until n - 2) {
        val t = v.time(i); if (t <= 1.0 || t >= a.dur || !v.active[i]) continue
        var shareAvg = .55
        if (v.share.size == n) {
            var sh = 0.0; var cnt = 0
            for (j in max(0, i - 3)..min(n - 1, i + 3)) { sh += v.share[j]; cnt++ }
            shareAvg = sh / cnt
            if (shareAvg < .28) continue
        }
        var isMax = true; for (j in i - 2..i + 2) if (v.flux[j] > v.flux[i]) isMax = false
        if (!isMax) continue
        // local mean over +-0.58s excluding the attack itself, so a dense verse
        // does not raise its own bar the way the combined-flux threshold did
        val w0 = max(0, i - 25); val w1 = min(n, i + 26)
        val mean = ((pre[max(w0, i - 2)] - pre[w0]) + (pre[w1] - pre[min(w1, i + 3)])) /
            max(1, (max(w0, i - 2) - w0) + (w1 - min(w1, i + 3)))
        val thr = mean * 1.25 + med * .3
        if (v.flux[i] <= thr) continue
        // lane follows pitch against the song's median voice pitch, not the
        // consonant's spectral centroid: rise right, fall left, level centre.
        // Pitch two frames on: the attack frame's pitch is still settling.
        val pch = if (i + 2 < n && v.pitch[i + 2] > 0f) v.pitch[i + 2] else v.pitch[i]
        val lane = if (pitchMed <= 0f || pch <= 0f) 1
            else if (pch < pitchMed - 2f) 0 else if (pch > pitchMed + 2f) 2 else 1
        val rel = v.flux[i] / max(thr, 1e-9)
        val s = (3.0 + 2.5 * ln(max(1.0, rel))).coerceIn(2.0, 8.0).toFloat()
        // Quality: prominence over +-0.35s valleys, contrast over the
        // local threshold, centre share. A delay echo of the previous
        // syllable — weaker, same pitch, and the flux valley between them
        // never cleared — is demoted, not deleted.
        var lv = v.flux[i]; for (j in max(0, i - 15)..i) lv = min(lv, v.flux[j])
        var rv = v.flux[i]; for (j in i..min(n - 1, i + 15)) rv = min(rv, v.flux[j])
        val qProm = (((v.flux[i] - max(lv, rv)) / max(v.flux[i], 1e-9f) - .45) / .5).coerceIn(0.0, 1.0)
        val qCon = ((rel - 1.3) / 2.2).coerceIn(0.0, 1.0)
        val qShare = ((shareAvg - .30) / .45).coerceIn(0.0, 1.0)
        var q = (.15 + .85 * (.42 * qCon + .36 * qProm + .22 * qShare)).toFloat()
        if (i - prevI in 4..16 && v.flux[i] < .55f * prevFlux && q < .60f &&
            (pch <= 0f || prevPitch <= 0f || abs(pch - prevPitch) < 1.5f)) {
            var valley = v.flux[i]; for (j in prevI..i) valley = min(valley, v.flux[j])
            if (valley > .30f * v.flux[i]) q *= .5f
        }
        // +5ms: kept from the calibrated V24 peak-picking; only peak
        // rate feeds speechFactor now, so it cannot move any note.
        val c = Cand(t + .005, s, 1, lane, ((t - a.c0) / a.dt).roundToInt(), true, voc = true, q = q, rel = rel.toFloat())
        // near-duplicates: first attack wins unless the later peak is far
        // stronger (a shoulder/echo must not shift the note late)
        if (out.isNotEmpty() && c.t - out.last().t < .11) {
            if (s > 1.35f * out.last().s) { out[out.size - 1] = c; prevI = i; prevFlux = v.flux[i]; prevPitch = pch }
        } else { out.add(c); prevI = i; prevFlux = v.flux[i]; prevPitch = pch }
    }
    return out
}

/**
 * Classic: [v] is the player-chosen version 0/1/2, exact old behaviour,
 * byte-identical charts.
 * New (newEngine, V25): Classic + Extreme density only — the exact
 * Classic v0 chart (Classic candidates, greedy core at voice weight
 * 1.0, Classic lanes/holds, no swipes) at the gap for the song's tier
 * (pass the stored/hysteresis-resolved [tier] from open(), or it is
 * computed here). The only difference from Classic is classification:
 * tierScore's speech-rate floor lifts dense talk-rap (Falz/NF) to
 * Extreme, so Classic's own candidates chart at the Extreme gap
 * (.15) instead of Normal/Hard (.30/.21), and twoHands (called by
 * open()) pairs at the Extreme rate. A song the floor does not lift
 * charts byte-identically to Classic v0 given the same analysis/voice.
 * [deep] is accepted for call-site compatibility and deliberately
 * ignored: deep separation no longer feeds the chart (dormant — see
 * Separation.deepAnalysisOn, which the coordinator can flip off so
 * separation stops running at all). Cap is tierMax(tier), stars
 * follow tier.
 */
fun versionChart(a: Analysis, v: Int, p: Pcm? = null, voice: VoiceTrack? = null, newEngine: Boolean = false, tier: Int = -1, deep: DeepPool? = null): List<Note> {
    if (!newEngine) {
        // V28: gap follows the canonical tier (passed in), never a
        // second derivation — badge, cap and density cannot split.
        val g = tierGap(if (tier in 0..2) tier else canonicalTier(a, voice))
        if (v == 0) return voiceHolds(chartFor(a, g), voice)
        val gap = max(.12, g * (if (v == 1) .8 else .65))
        val n = voiceHolds(chartFor(a, gap, 1.5), voice)
        var k = 0
        return n.mapIndexed { i, x ->
            val next = n.getOrNull(i + 1)
            if (x.dur > 0 || next == null || next.t - x.t < .4 || k++ % (if (v == 1) 4 else 2) != 0) x
            else Note(x.t, x.lane, 0.0, swipeDir(p, x.t, next.lane - x.lane))
        }
    }
    val natural = if (tier in 0..2) tier else canonicalTier(a, voice)
    // Classic v0 exactly, at this tier's gap. [deep] unused by design.
    return voiceHolds(chartFor(a, tierGap(natural)), voice)
}
/** Classic cap by chosen version. New engine: cap is tierMax(natural tier) — callers pass the resolved tier. */
fun versionMax(a: Analysis, v: Int) = tierMax(v)
fun naturalMax(tier: Int) = tierMax(tier.coerceIn(0, 2))

/** Tap times never move. Where the singer holds a steady note from a tap (.6 s or more), that tap becomes a hold and the taps inside it go. */
fun voiceHolds(notes: List<Note>, v: VoiceTrack?): List<Note> {
    if (v == null) return notes
    val out = ArrayList<Note>(); var until = -1.0
    for ((i, x) in notes.withIndex()) {
        if (x.t < until) continue
        var e = v.frame(x.t + .12)
        if (x.dur > 0 || !v.active[e]) { out.add(x); continue }
        while (e < v.flux.size - 1 && v.active[e + 1] && abs(v.pitch[e + 1] - v.pitch[e]) < 1f) e++
        var len = min(2.0, v.time(e) - x.t)
        // stop short of a hold the chart already had
        val nextHold = notes.drop(i + 1).firstOrNull { it.dur > 0 }
        if (nextHold != null) len = min(len, nextHold.t - x.t - .15)
        if (len >= .6) { out.add(Note(x.t, x.lane, len)); until = x.t + len + .1 } else out.add(x)
    }
    return out
}

/**
 * Legacy query kept for callers (MainActivity/Robust pass its result to
 * twoHands): both engines chart the Classic core and twoHands pairs
 * always apply, so no chart is "vocal-led" in the old phrase-chart
 * sense that skipped pairs. Always false.
 */
fun chartVocalLed(a: Analysis, voice: VoiceTrack? = null): Boolean = false

/** Two-finger chart: strong onsets become side-by-side pairs, and taps from the real audio play under long holds. Never more than two at once. Classic behaviour, shared by both engines (pairs come from the Classic pool open() passes in; the tier sets pair rate, so speech-Extreme pairs denser). */
fun twoHands(notes: List<Note>, a: Analysis, v: Int, vocalLed: Boolean? = null): List<Note> {
    val on = a.c.filter { it.ok }.sortedBy { it.t }
    if (on.isEmpty()) return notes
    val cut = on.map { it.s }.sortedDescending()[(on.size * floatArrayOf(.2f, .3f, .4f)[v]).toInt().coerceAtMost(on.size - 1)]
    val holds = notes.filter { it.dur > 0 }; val extra = ArrayList<Note>(); var lastPair = -9.0; var side = 0
    fun inHold(t: Double) = holds.any { t > it.t - .15 && t < it.t + it.dur + .15 }
    fun crowded(t: Double) = notes.any { abs(it.t - t) < .22 } || extra.any { abs(it.t - t) < .22 }
    for (n in notes) {
        if (n.dur > 0) {
            val lane = if (n.lane == 0) 2 else if (n.lane == 2) 0 else { side = 2 - side; side }
            var last = n.t
            for (c in on) if (c.t > n.t + .3 && c.t < n.t + n.dur - .15 && c.t - last >= (if (v == 0) .45 else .32) && !crowded(c.t)) { extra.add(Note(c.t, lane, 0.0)); last = c.t }
        } else if (n.sw == 0 && !inHold(n.t) && n.t - lastPair >= floatArrayOf(1.6f, 1.1f, .7f)[v] && on.any { abs(it.t - n.t) < .03 && it.s >= cut }) {
            extra.add(Note(n.t, if (n.lane == 1) (if (extra.size % 2 == 0) 0 else 2) else (if (n.lane == 0) 2 else 0), 0.0)); lastPair = n.t
        }
    }
    return (notes + extra).sortedBy { it.t }
}

// ------------------------------------------------------------------
// V29 AUTO ENGINE: one invisible chart per song, picked per song.
//
// The Classic/New setting is gone as a player choice: both
// candidate charts are built from the same trimmed analysis +
// centre voice track buildLaunch already has, scored on the same
// evidence, and the better one ships. Classic is the exact current
// chart (versionChart v0 + twoHands). New is a real second chart:
// Classic candidates union quality-gated voice-flux (speech/syllable)
// peaks, thinned by the same greedy core at the same canonical-tier
// gap, with two-hand-safe lane choreography. No deep separation, no
// stored pref, no randomness — the pick is a pure function of the
// audio, so normal play, race and the leaderboard cap agree on
// every phone, and a different encode of the same song lands on
// the same side unless the scores are genuinely close, in which
// case the hysteresis margin keeps Classic on both.
// ------------------------------------------------------------------

/** Quality breakdown of one candidate chart, every component 0..100. */
class ChartQuality(
    val total: Double,
    /** Share of quality voice/speech peaks with a note on them. */
    val speech: Double,
    /** Notes landing on the beat grid (8th-note positions). */
    val beat: Double,
    /** Lane balance: side balance, centre share, rapid repeats. */
    val lanes: Double,
    /** Dead air: long note gaps while the song is actually loud. */
    val gaps: Double,
    /** Density sanity for the tier (rate, bursts). */
    val density: Double,
    /** Precision proxy: notes supported by onset/voice evidence. */
    val precision: Double,
    val notes: Int,
    val speechCovered: Int,
    val speechRef: Int,
)

/** The auto-picked chart plus both candidates' scores. [pick] is
 *  "classic" or "new" — internal only, never shown to the player. */
class AutoChart(
    val notes: List<Note>,
    val pick: String,
    val tier: Int,
    val classic: ChartQuality,
    val new: ChartQuality,
) {
    val classicScore: Double get() = classic.total
    val newScore: Double get() = new.total
}

/** New must beat Classic by this much (0..100 scale) to ship.
 *  Encode noise moves a handful of candidates and well under a
 *  point of score; 4 points is a clear, repeatable win. */
const val AUTO_NEW_MARGIN = 3.5

/**
 * New candidate pool: Classic candidates plus voice-flux peaks that
 * clear a quality gate. The gate tightens when the song is not
 * speech-led (sung lines: only the clearest syllables may contest a
 * slot) and loosens for dense talk-rap, where missed syllables are
 * exactly what Classic was judged on. A peak within 55ms of a
 * Classic candidate is the same attack — Classic timing wins and
 * the peak is dropped, so the union never double-charts an onset.
 */
private fun newPool(a: Analysis, voice: VoiceTrack?): List<Cand> {
    if (voice == null) return a.c
    val sf = speechFactor(a, voice)
    val qGate = if (sf >= .5) .40f else if (sf >= .25) .50f else .60f
    val classicTimes = a.c.map { it.t }.sorted()
    fun nearClassic(t: Double): Boolean {
        var lo = 0; var hi = classicTimes.size - 1; var best = 1e9
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            best = min(best, abs(classicTimes[mid] - t))
            if (classicTimes[mid] < t) lo = mid + 1 else hi = mid - 1
        }
        return best < .055
    }
    val voc = vocalPeaks(a, voice).filter {
        it.q >= qGate && it.rel >= 1.3f && !nearClassic(it.t)
    }
    if (voc.isEmpty()) return a.c
    // stable merge by time; Classic wins exact ties
    return (a.c + voc).sortedWith(compareBy({ it.t }, { if (it.voc) 1 else 0 }))
}

/**
 * New chart: the Classic greedy thinning (same gap, same hold
 * rules) over the union pool. Priorities are on one scale: Classic
 * candidates keep their chartFor priority; a voice peak's priority
 * is the median Classic priority scaled by its quality, so a clear
 * syllable can take a contested slot from a weak drum hit but never
 * from a strong one. Lanes are choreographed two-hand safe: prefer
 * the candidate's own lane (pitch side for voice, centroid for
 * Classic), but avoid rapid same-lane repeats and keep left/right
 * usage balanced over the recent window.
 */
private fun newChartFor(
    a: Analysis, pool: List<Cand>, gap: Double, speech: Double,
): List<Note> {
    // Selection is the other half of New: Classic's greedy favours
    // percussive onsets (1.15) over voice (1.0), so in a contested
    // slot the drum wins and the syllable is skipped. New inverts
    // that in proportion to how speech-led the song is — dense
    // talk-rap charts the voice, a drum-led song barely changes.
    val voiceW = 1.0 + .15 + .55 * speech
    val drumW = 1.15 - .30 * speech
    fun classicP(c: Cand) = c.s * gridW(a, c.t) *
        (if (c.reg == 1) voiceW else drumW) * (if (c.ok) 1.0 else .6)
    val medP = a.c.map { classicP(it) }.sorted()
        .let { if (it.isEmpty()) 1.0 else it[it.size / 2] }
    fun priority(c: Cand): Double = if (!c.voc) classicP(c) else
        medP * (.70 + 1.20 * c.q) * (.85 + .15 * min(c.rel, 3f) / 3f)
    val oo = ArrayList<Cand>(); val pr = ArrayList<Double>()
    for (c in pool) {
        val p = priority(c)
        if (oo.isNotEmpty() && c.t - oo.last().t < gap) {
            if (p > pr.last()) { oo[oo.size - 1] = c; pr[pr.size - 1] = p }
        } else { oo.add(c); pr.add(p) }
    }
    // lane choreography
    val lanes = IntArray(oo.size)
    var left = 0; var right = 0
    for (i in oo.indices) {
        val c = oo[i]
        var bestLane = c.lane; var bestCost = 1e9
        for (lane in 0..2) {
            var cost = if (lane == c.lane) 0.0 else .45
            if (i > 0) {
                val dt = c.t - oo[i - 1].t
                if (lane == lanes[i - 1] && dt < .34) cost += 1.6 * (1 - dt / .34)
                if (abs(lane - lanes[i - 1]) == 2 && dt < .17) cost += .5
            }
            // keep the two hands sharing the work
            if (lane == 0 && left > right + 6) cost += .35
            if (lane == 2 && right > left + 6) cost += .35
            if (cost < bestCost) { bestCost = cost; bestLane = lane }
        }
        lanes[i] = bestLane
        if (bestLane == 0) left++ else if (bestLane == 2) right++
    }
    val out = oo.mapIndexed { i, c ->
        var tn = a.dur
        for (k in i + 1 until oo.size) if (oo[k].reg == c.reg) { tn = oo[k].t; break }
        var dur = 0.0
        val e = if (c.reg == 0) a.lo else if (c.reg == 1) a.mid else null
        val em = if (c.reg == 0) a.lm else a.mm
        if (e != null && tn - c.t >= .75) {
            val j0 = c.fr + (.2 / a.dt).roundToInt(); var base = 0f
            for (j in j0 until j0 + 5) base += e.getOrElse(j) { 0f }
            base /= 5
            if (base >= em * .9) {
                var j = j0 + 4; var low = 0
                while (j < e.size && j * a.dt + a.c0 < tn - .12) {
                    if (e[j] < .4 * base) { low++; if (low >= 3) break } else low = 0
                    j++
                }
                val d = min(j * a.dt + a.c0, tn - .12) - c.t
                if (d >= .6) dur = min(d, 3.5)
            }
        }
        Note(c.t, lanes[i], dur)
    }
    val res = ArrayList<Note>()
    for ((i, n) in out.withIndex()) {
        var dur = n.dur
        if (dur > 0) {
            val nx = if (i + 1 < out.size) out[i + 1].t else a.dur
            dur = min(min(dur, nx - .15 - n.t), 1.4)
            if (dur < .5) dur = 0.0
        }
        res.add(Note(n.t, n.lane, dur))
    }
    return res
}

/** Nearest distance from [t] to any time in sorted [times]. */
private fun nearestDist(times: List<Double>, t: Double): Double {
    if (times.isEmpty()) return 1e9
    var lo = 0; var hi = times.size - 1
    while (lo <= hi) {
        val mid = (lo + hi) / 2
        if (times[mid] < t) lo = mid + 1 else hi = mid - 1
    }
    var best = 1e9
    if (lo < times.size) best = min(best, abs(times[lo] - t))
    if (lo > 0) best = min(best, abs(times[lo - 1] - t))
    return best
}

/**
 * Score one finished chart (two-hands pairs included when the
 * player will see them) against the song evidence. Pure function
 * of (analysis, voice, tier, notes): no prefs, no deep track.
 */
private fun chartQuality(
    a: Analysis, voice: VoiceTrack?, tier: Int, notes: List<Note>,
    speechRef: List<Cand>,
): ChartQuality {
    val times = notes.map { it.t }.distinct().sorted()
    if (times.size < 8)
        return ChartQuality(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            notes.size, 0, speechRef.size)
    // speech coverage: quality voice peaks with a note within 90ms.
    // Too few reference peaks = not a voice-led song; neutral 70 for
    // both candidates so the component cannot swing the pick.
    val covered = speechRef.count { nearestDist(times, it.t) <= .09 }
    val speech = if (speechRef.size < 40) 70.0
        else 100.0 * covered / speechRef.size
    // beat alignment: distance to the nearest 16th-note grid point,
    // soft decay (a syllable between 16ths still reads musical, a
    // note floating nowhere near the grid does not).
    val sixteenth = 15.0 / a.bpm
    var beatSum = 0.0
    for (t in times) {
        val q = (t - a.ph) / sixteenth
        val d = abs(q - round(q)) * sixteenth
        beatSum += exp(-(d / .05) * (d / .05))
    }
    val beat = 100.0 * beatSum / times.size
    // lane balance on the played notes (pairs included)
    val laneCount = IntArray(3)
    for (n in notes) laneCount[n.lane.coerceIn(0, 2)]++
    val side = laneCount[0] + laneCount[2]
    val sideBal = if (side == 0) 0.0 else
        1.0 - abs(laneCount[0] - laneCount[2]).toDouble() / side
    val centreShare = laneCount[1].toDouble() / notes.size
    val centreScore = 1.0 - ((centreShare - .34) / .34).coerceIn(0.0, 1.0)
    var rapidRepeat = 0; var pairs = 0
    val byTime = notes.sortedBy { it.t }
    for (i in 1 until byTime.size) {
        val dt = byTime[i].t - byTime[i - 1].t
        if (dt > .001 && dt < .34) {
            pairs++
            if (byTime[i].lane == byTime[i - 1].lane) rapidRepeat++
        }
    }
    val repeatScore = if (pairs == 0) 1.0 else 1.0 - rapidRepeat.toDouble() / pairs
    val lanes = 100.0 * (.45 * sideBal + .25 * centreScore + .30 * repeatScore)
    // dead air: note gaps over 1.2s while the song envelope is loud
    // (a quiet intro/breakdown is not dead air, it is the song).
    val envN = minOf(a.lo.size, a.mid.size)
    fun loudAt(t: Double): Boolean {
        if (envN == 0) return false
        val i = ((t - a.c0) / a.dt).roundToInt().coerceIn(0, envN - 1)
        return a.lo[i] + a.mid[i] > (a.lm + a.mm) * .85f
    }
    var dead = 0.0
    for (i in 1 until times.size) {
        val gap = times[i] - times[i - 1]
        if (gap > 1.2 && loudAt((times[i] + times[i - 1]) / 2))
            dead += gap - 1.2
    }
    val gaps = (100.0 - 260.0 * dead / max(1.0, a.dur)).coerceIn(0.0, 100.0)
    // density sanity: distinct-note rate against what the tier gap
    // allows, plus a burst penalty for sub-130ms intervals.
    val gap = tierGap(tier)
    val rate = times.size / max(1.0, a.dur)
    val target = .52 / gap
    val rateScore = exp(-.5 * (ln(max(rate, .01) / target) / .55).pow(2))
    var burst = 0
    for (i in 1 until times.size) if (times[i] - times[i - 1] < .13) burst++
    val burstScore = 1.0 - (burst.toDouble() / times.size / .18).coerceIn(0.0, 1.0)
    val density = 100.0 * (.7 * rateScore + .3 * burstScore)
    // precision proxy: strength of the evidence under each note.
    // A Classic onset scores by its refine confidence and strength
    // percentile; a voice peak by its quality. A note with no
    // evidence within 60ms scores 0 — those feel invented. (Mere
    // existence would be tautological: both charts are built from
    // this evidence, so what differs is WHICH evidence they kept.)
    val evidence = (a.c + speechRef).sortedBy { it.t }
    val evTimes = evidence.map { it.t }
    val sSorted = a.c.map { it.s }.sorted()
    fun sPct(s: Float): Double {
        if (sSorted.isEmpty()) return .5
        var lo = 0; var hi = sSorted.size - 1
        while (lo <= hi) { val mid = (lo + hi) / 2
            if (sSorted[mid] < s) lo = mid + 1 else hi = mid - 1 }
        return lo.toDouble() / sSorted.size
    }
    var precSum = 0.0
    for (t in times) {
        var lo = 0; var hi = evTimes.size - 1
        while (lo <= hi) { val mid = (lo + hi) / 2
            if (evTimes[mid] < t) lo = mid + 1 else hi = mid - 1 }
        var best: Cand? = null; var bestD = 1e9
        for (i in listOf(lo - 1, lo)) {
            if (i in evidence.indices) {
                val d = abs(evidence[i].t - t)
                if (d < bestD) { bestD = d; best = evidence[i] }
            }
        }
        val c = best
        precSum += when {
            c == null || bestD > .06 -> 0.0
            c.voc -> .45 + .55 * c.q
            else -> (if (c.ok) .72 else .45) + .28 * sPct(c.s)
        }
    }
    val precision = 100.0 * precSum / times.size
    val total = .34 * speech + .16 * beat + .16 * lanes +
        .12 * gaps + .12 * density + .10 * precision
    return ChartQuality(total, speech, beat, lanes, gaps, density,
        precision, notes.size, covered, speechRef.size)
}

/**
 * Build both candidates at the canonical [tier] and pick. Classic
 * is byte-identical to the current chart; New only ships on a
 * clear win ([AUTO_NEW_MARGIN]) with no precision collapse, so
 * near-ties and encode noise keep Classic everywhere. Coordinator
 * wiring in buildLaunch (normal AND race, same call):
 *   val auto = autoChart(a, voice, tier, twoHandsChart = two)
 *   val chart = auto.notes   // cap stays tierMax(tier)
 * [twoHandsChart] mirrors the two-hands setting the chart will be
 * played with (race pins it true); scoring sees the played chart.
 */
fun autoChart(
    a: Analysis, voice: VoiceTrack?, tier: Int = -1,
    twoHandsChart: Boolean = true,
): AutoChart {
    val t = if (tier in 0..2) tier else canonicalTier(a, voice)
    val gap = tierGap(t)
    fun finish(base: List<Note>) =
        if (twoHandsChart) twoHands(base, a, t, chartVocalLed(a, voice))
        else base
    val classicNotes = finish(versionChart(a, 0, null, voice, false, t))
    val pool = newPool(a, voice)
    // Even with no gated voice peaks, New is a real second chart:
    // same pool, voice-led selection + lane choreography.
    val newNotes = finish(voiceHolds(
        newChartFor(a, pool, gap, speechFactor(a, voice)), voice))
    // one shared speech reference for both scores: voice peaks
    // gated more loosely than the New pool (q >= .35), so coverage
    // measures syllables neither chart was forced to take.
    val speechRef = if (voice == null) emptyList()
        else vocalPeaks(a, voice).filter { it.q >= .35f && it.rel >= 1.15f }
    val classicQ = chartQuality(a, voice, t, classicNotes, speechRef)
    val newQ = chartQuality(a, voice, t, newNotes, speechRef)
    val pickNew =
        newQ.total >= classicQ.total + AUTO_NEW_MARGIN &&
        newQ.precision >= classicQ.precision - 12.0 &&
        newQ.density >= 40.0
    // V35: swipes are post-processed onto the PICKED chart
    // (Hard/Extreme only) after scoring, so the auto/Classic
    // pick cannot regress: same notes, times, lanes, density.
    val picked = if (pickNew) newNotes else classicNotes
    return AutoChart(
        addSwipeNotes(picked, a, voice, t),
        if (pickNew) "new" else "classic", t, classicQ, newQ)
}


/**
 * V35 swipe notes return on Hard/Extreme only.
 *
 * This is a pure post-process over the chart the auto engine
 * already picked (Classic or New): the pick, its scoring,
 * density, note times, lanes and durations are computed BEFORE
 * this runs and are not touched by it. A suitable tap note is
 * converted in place to a swipe note (same t/lane, dur 0), so
 * note count, timing, tier cap and max score are identical to
 * the pre-swipe chart; Normal (tier 0) is returned untouched,
 * byte-identical. Because the conversion is a deterministic
 * function of (chart, analysis, voice, tier), normal play,
 * race and the leaderboard cap still see one chart per song.
 *
 * Suitable = a phrase-accent tap the finger can actually
 * swipe: not a hold, not half of a simultaneous pair, not
 * under an active hold, real air before and after it (the
 * gesture plus recovery, one-hand included), and musical
 * evidence for a direction — a melodic contour in the voice
 * track and/or a lane step to the next note. Direction follows
 * the contour: a big rise/fall swipes up/down, a moderate one
 * diagonals toward the next lane, a level line swipes across
 * toward the next lane (centre level notes swipe up).
 * Selection is greedy by accent score with a minimum spacing,
 * so swipes land on gestures, never as a wall of arrows in a
 * dense run. Target share is ~7% of notes on Hard, ~9% on
 * Extreme (capped), enough that a 20-Perfect-swipe badge is
 * reachable on a full Hard/Extreme chart without turning the
 * chart into a swipe chart.
 */
fun addSwipeNotes(
    notes: List<Note>, a: Analysis, voice: VoiceTrack?, tier: Int,
): List<Note> {
    if (tier < 1 || notes.size < 24) return notes
    val sorted = notes.sortedBy { it.t }
    val target = (sorted.size * if (tier == 1) .07 else .09)
        .roundToInt().coerceIn(4, 40)
    val minAfter = if (tier == 1) .38 else .34
    val minSpace = if (tier == 1) 2.0 else 1.6
    val holds = sorted.filter { it.dur > 0 }
    fun underHold(t: Double) =
        holds.any { t > it.t - .05 && t < it.t + it.dur + .05 }
    // onset strength of the candidate under each note time
    val cand = a.c.sortedBy { it.t }
    fun strengthAt(t: Double): Double {
        var lo = 0; var hi = cand.size - 1; var best = 0.0; var bestD = 1e9
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            val d = abs(cand[mid].t - t)
            if (d < bestD) { bestD = d; best = cand[mid].s.toDouble() }
            if (cand[mid].t < t) lo = mid + 1 else hi = mid - 1
        }
        return if (bestD <= .07) best else 0.0
    }
    class CandSwipe(val i: Int, val score: Double, val dir: Int)
    val cands = ArrayList<CandSwipe>()
    for (i in sorted.indices) {
        val n = sorted[i]
        if (n.dur > 0 || n.sw != 0) continue
        if (n.t < 2.0 || n.t > a.dur - 1.0) continue
        val prev = sorted.getOrNull(i - 1)
        val next = sorted.getOrNull(i + 1)
        if (prev == null || next == null) continue
        val gapBefore = n.t - prev.t
        val gapAfter = next.t - n.t
        // simultaneous pair member or crowded neighbour: the
        // other finger is busy, a swipe here is a forced miss
        if (gapBefore < .25 || gapAfter < minAfter) continue
        if (underHold(n.t)) continue
        // next distinct-time note for the lane step
        val nextDistinct = sorted.drop(i + 1)
            .firstOrNull { it.t - n.t > .05 } ?: continue
        val laneStep = nextDistinct.lane - n.lane
        val contour = voice?.contourAt(n.t)
        val strength = strengthAt(n.t)
        val accent = gapAfter >= .50 || gapBefore >= .50 ||
            (contour != null && abs(contour) >= 1.5) || strength >= 4.5
        if (!accent) continue
        // direction needs musical evidence: a real contour, or
        // a lane step on a strong onset when voice is unclear
        if (contour == null && laneStep == 0) continue
        if (contour != null && abs(contour) < .7 && laneStep == 0 &&
            strength < 5.0) continue
        val dir = when {
            contour != null && contour > 2.5 -> 2          // rise: up
            contour != null && contour < -2.5 -> 4         // fall: down
            contour != null && contour > .7 ->
                if (laneStep < 0 || (laneStep == 0 && n.lane == 2)) 5 else 6
            contour != null && contour < -.7 ->
                if (laneStep < 0 || (laneStep == 0 && n.lane == 2)) 7 else 8
            laneStep < 0 -> 1                              // across, left
            laneStep > 0 -> 3                              // across, right
            n.lane == 0 -> 3
            n.lane == 2 -> 1
            else -> 2
        }
        val score = (contour?.let { min(abs(it), 6.0) } ?: 0.0) * 1.2 +
            min(gapAfter, 1.2) * 2.0 + min(gapBefore, 1.2) +
            min(strength, 8.0) * .45 + gridW(a, n.t) +
            if (laneStep != 0) .5 else 0.0
        cands.add(CandSwipe(i, score, dir))
    }
    if (cands.isEmpty()) return notes
    val chosen = HashMap<Int, Int>()
    val chosenTimes = ArrayList<Double>()
    val ranked = cands.sortedWith(
        compareByDescending<CandSwipe> { it.score }
            .thenBy { sorted[it.i].t })
    // second pass at tighter spacing only if the first could
    // not reach the target — a sparse-accent song still gets
    // its swipes, a dense one keeps the wider spacing
    for (space in listOf(minSpace, minSpace * .55)) {
        for (c in ranked) {
            if (chosen.size >= target) break
            if (c.i in chosen) continue
            val t = sorted[c.i].t
            if (chosenTimes.any { abs(it - t) < space }) continue
            chosen[c.i] = c.dir
            chosenTimes.add(t)
        }
        if (chosen.size >= target) break
    }
    if (chosen.isEmpty()) return notes
    return sorted.mapIndexed { i, n ->
        val dir = chosen[i]
        if (dir == null) n else Note(n.t, n.lane, 0.0, dir)
    }
}

/** Plays from the start to [end] (a phrase boundary), then fades out
 *  over the last 4s (Screens gain ramp). */
fun Analysis.trimmed(end: Double) = Analysis(c.filter { it.t < end }, lo, mid, lm, mm, lx, dt, c0, bpm, ph, end, lock, beats.filter { it < end }.toDoubleArray())

/**
 * V26 song end (both engines, Classic + Extreme density): NOT the
 * full song and never mid-crescendo. Short songs play whole; long
 * songs end at the 8-bar phrase boundary nearest the 2:30-3:00
 * target where a strong (chorus) section resolves — scored by
 * section energy, the energy drop into the next section, and
 * closeness to 2:45. The old Classic rule ended on the loudest
 * later block (Falz 242s), which cut during the build and felt
 * awkward on device. [newEngine] kept for call-site compatibility;
 * New and Classic play the same length. Feel is Aburosinzu's verdict.
 */
fun crescendoEnd(a: Analysis, newEngine: Boolean = false): Double {
    if (a.dur <= 195) return a.dur
    val secs = sections(a)
    if (secs.size < 2) return minOf(a.dur, 180.0)
    fun score(i: Int): Double {
        val sec = secs[i]
        val drop = if (i + 1 < secs.size)
            (sec.energy - secs[i + 1].energy).coerceIn(-1.0, 1.0) else 0.0
        val dist = kotlin.math.abs(sec.end - 165.0) / 60.0
        return sec.energy + .8 * drop - .55 * dist
    }
    fun drop(i: Int) = if (i + 1 < secs.size)
        secs[i].energy - secs[i + 1].energy else 0.0
    // V26 tightened after offline test: 2:30-3:00 window, and a
    // section followed by a clearly louder one is mid-crescendo —
    // vetoed while any resolving candidate exists (NF/Falz/Billie).
    val inWindow = secs.indices.filter {
        secs[it].end in 148.0..185.0 && secs[it].end <= a.dur - 3
    }
    val resolving = inWindow.filter { drop(it) > -0.08 }
    val pool = resolving.ifEmpty { inWindow }.ifEmpty {
        secs.indices.filter { secs[it].end in 135.0..200.0 && secs[it].end <= a.dur - 3 }
    }
    return pool.maxByOrNull { score(it) }?.let { secs[it].end }
        ?: minOf(a.dur, 180.0)
}
