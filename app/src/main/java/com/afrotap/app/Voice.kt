package com.afrotap.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.lang.ref.WeakReference
import kotlin.math.*

/** What the separated voice does, one value per STFT frame. */
class VoiceTrack(val flux: FloatArray, val active: BooleanArray, val pitch: FloatArray, val dt: Double,
                 /** Per-frame centre-voice share of mix energy (0..1); empty if unknown. Gates vocal-flux charting. */
                 val share: FloatArray = FloatArray(0)) {
    fun frame(t: Double) = ((t - LAG) / dt).roundToInt().coerceIn(0, flux.size - 1)
    fun time(i: Int) = i * dt + LAG
    /** Median active pitch (semitones, absolute offset cancels
     *  in differences) over [t0, t1], or null when the voice is
     *  not clearly present there. V35 swipe direction reads the
     *  melodic contour through this; the cached track itself is
     *  unchanged, so ENGINE_CACHE_VERSION does not move. */
    fun pitchMedian(t0: Double, t1: Double): Double? {
        if (pitch.isEmpty() || dt <= 0.0) return null
        val i0 = ((t0 - LAG) / dt).roundToInt().coerceIn(0, pitch.size - 1)
        val i1 = ((t1 - LAG) / dt).roundToInt().coerceIn(0, pitch.size - 1)
        val vals = ArrayList<Float>()
        for (i in i0..i1)
            if (i in active.indices && active[i] && pitch[i] > 0f)
                vals.add(pitch[i])
        if (vals.size < 2) return null
        vals.sort()
        return vals[vals.size / 2].toDouble()
    }
    /** Melodic contour at [t]: pitch just after the attack
     *  minus pitch at the attack, in semitones (positive =
     *  rising). Null when either side has no clear voice. */
    fun contourAt(t: Double): Double? {
        val a = pitchMedian(t + .02, t + .16) ?: return null
        val b = pitchMedian(t + .24, t + .44) ?: return null
        return b - a
    }
    companion object { const val LAG = 0.07 }
}

/**
 * V22 load-path cache. sustainTrack (full-song STFT, both channels) and
 * syllableNuclei used to rerun on EVERY song open, even though the audio
 * never changes — that was most of the loading-screen wait after the
 * first play. Results are now cached by a full-content fingerprint of
 * the PCM: in memory for this session, and on disk in the app cache dir
 * (java.io.tmpdir is app-private cache storage on Android; the OS may
 * clear it, which only costs a recompute). Cached values are the exact
 * floats the computation produced, so Classic charts are unchanged.
 * Bump ENGINE_CACHE_VERSION whenever either algorithm changes.
 */
private const val ENGINE_CACHE_VERSION = 22
private var fpRef: WeakReference<ShortArray>? = null
private var fpValue = 0L
private var fpSr = 0
private var fpCh = 0

/** FNV-1a over every sample plus shape; ~tens of ms vs seconds of STFT. */
@Synchronized
fun pcmFingerprint(p: Pcm): Long {
    if (fpRef?.get() === p.data && fpSr == p.sr && fpCh == p.ch) return fpValue
    var h = -3750763034362895579L // FNV offset basis
    for (s in p.data) { h = h xor (s.toLong() and 0xffff); h *= 1099511628211L }
    h = h xor p.data.size.toLong(); h *= 1099511628211L
    h = h xor (p.sr.toLong() shl 8 or p.ch.toLong()); h *= 1099511628211L
    fpRef = WeakReference(p.data); fpValue = h; fpSr = p.sr; fpCh = p.ch
    return h
}

private fun engineCacheFile(kind: String, fp: Long): File? = try {
    val dir = File(System.getProperty("java.io.tmpdir") ?: return null, "afrotap-engine-cache")
    if (!dir.exists()) dir.mkdirs()
    if (dir.isDirectory) File(dir, "$kind-v$ENGINE_CACHE_VERSION-${java.lang.Long.toHexString(fp)}.bin") else null
} catch (e: Throwable) { null }

private val sustainMemCache = LinkedHashMap<Long, VoiceTrack>()
private val nucleiMemCache = LinkedHashMap<Long, List<Nucleus>>()

@Synchronized
private fun <T> memGet(map: LinkedHashMap<Long, T>, fp: Long): T? {
    val v = map.remove(fp) ?: return null
    map[fp] = v // refresh recency
    return v
}

@Synchronized
private fun <T> memPut(map: LinkedHashMap<Long, T>, fp: Long, v: T) {
    map[fp] = v
    while (map.size > 3) map.remove(map.keys.first())
}

private fun loadSustainCache(p: Pcm, fp: Long): VoiceTrack? {
    memGet(sustainMemCache, fp)?.let { return it }
    val f = engineCacheFile("voice", fp) ?: return null
    if (!f.exists()) return null
    return try {
        DataInputStream(BufferedInputStream(f.inputStream())).use { i ->
            if (i.readInt() != 0x564f4931) return null // "VOI1"
            if (i.readInt() != p.sr || i.readInt() != p.ch || i.readInt() != p.data.size) return null
            val dt = i.readDouble(); val n = i.readInt()
            if (n != max(1, (p.data.size / p.ch) / 1024) || n <= 0 || n > 200_000) return null
            val flux = FloatArray(n) { i.readFloat() }
            val pitch = FloatArray(n) { i.readFloat() }
            val share = FloatArray(n) { i.readFloat() }
            val active = BooleanArray(n) { i.readBoolean() }
            VoiceTrack(flux, active, pitch, dt, share).also { memPut(sustainMemCache, fp, it) }
        }
    } catch (e: Throwable) { f.delete(); null }
}

private fun saveSustainCache(p: Pcm, fp: Long, t: VoiceTrack) {
    memPut(sustainMemCache, fp, t)
    val f = engineCacheFile("voice", fp) ?: return
    try {
        val tmp = File(f.parentFile, f.name + ".tmp")
        DataOutputStream(BufferedOutputStream(tmp.outputStream())).use { o ->
            o.writeInt(0x564f4931); o.writeInt(p.sr); o.writeInt(p.ch); o.writeInt(p.data.size)
            o.writeDouble(t.dt); o.writeInt(t.flux.size)
            for (x in t.flux) o.writeFloat(x)
            for (x in t.pitch) o.writeFloat(x)
            for (x in t.share) o.writeFloat(x)
            for (b in t.active) o.writeBoolean(b)
        }
        if (!tmp.renameTo(f)) tmp.delete()
    } catch (e: Throwable) { /* cache is an optimisation; the track is built */ }
}

private fun loadNucleiCache(p: Pcm, fp: Long): List<Nucleus>? {
    memGet(nucleiMemCache, fp)?.let { return it }
    val f = engineCacheFile("nuclei", fp) ?: return null
    if (!f.exists()) return null
    return try {
        DataInputStream(BufferedInputStream(f.inputStream())).use { i ->
            if (i.readInt() != 0x4e554331) return null // "NUC1"
            if (i.readInt() != p.sr || i.readInt() != p.ch || i.readInt() != p.data.size) return null
            val n = i.readInt(); if (n < 0 || n > 50_000) return null
            List(n) { Nucleus(i.readDouble(), i.readFloat(), i.readFloat()) }
                .also { memPut(nucleiMemCache, fp, it) }
        }
    } catch (e: Throwable) { f.delete(); null }
}

private fun saveNucleiCache(p: Pcm, fp: Long, nuclei: List<Nucleus>) {
    memPut(nucleiMemCache, fp, nuclei)
    val f = engineCacheFile("nuclei", fp) ?: return
    try {
        val tmp = File(f.parentFile, f.name + ".tmp")
        DataOutputStream(BufferedOutputStream(tmp.outputStream())).use { o ->
            o.writeInt(0x4e554331); o.writeInt(p.sr); o.writeInt(p.ch); o.writeInt(p.data.size)
            o.writeInt(nuclei.size)
            for (n in nuclei) { o.writeDouble(n.t); o.writeFloat(n.rel); o.writeFloat(n.prom) }
        }
        if (!tmp.renameTo(f)) tmp.delete()
    } catch (e: Throwable) { /* cache is an optimisation; nuclei are built */ }
}

private const val NF = 4096; private const val HOP = 1024; private const val BINS = 1024; private const val SEG = 512

private fun fft(re: FloatArray, im: FloatArray) {
    var j = 0
    for (i in 1 until NF) { var b = NF shr 1; while (j and b != 0) { j = j xor b; b = b shr 1 }; j = j or b
        if (i < j) { val a = re[i]; re[i] = re[j]; re[j] = a; val c = im[i]; im[i] = im[j]; im[j] = c } }
    var len = 2
    while (len <= NF) { val ang = -2 * PI / len; val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
        for (i in 0 until NF step len) { var cr = 1f; var ci = 0f
            for (k in 0 until len / 2) { val a = i + k; val b = a + len / 2
                val tr = re[b] * cr - im[b] * ci; val ti = re[b] * ci + im[b] * cr
                re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti
                val n = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = n } }
        len = len shl 1 }
}

/** run takes magnitudes shaped [2,1,512,1024] and returns the vocal magnitudes in the same shape. */
fun voiceTrack(p: Pcm, progress: (Int) -> Unit, run: (FloatArray) -> FloatArray): VoiceTrack {
    val total = p.data.size / p.ch; val frames = max(1, total / HOP)
    val win = FloatArray(NF) { (.5 - .5 * cos(2 * PI * it / NF)).toFloat() }
    val flux = FloatArray(frames); val pitch = FloatArray(frames); val energy = FloatArray(frames); val share = FloatArray(frames)
    var prev = FloatArray(BINS); var vbuf = FloatArray(BINS)
    val re = FloatArray(NF); val im = FloatArray(NF)
    // one segment buffer reused (was a fresh 4MB array per segment);
    // rows past the last segment's frame count are never read back
    val x = FloatArray(2 * SEG * BINS)
    var start = 0
    while (start < frames) {
        for (ch in 0 until 2) for (f in 0 until min(SEG, frames - start)) {
            val o = (start + f) * HOP; val c = min(ch, p.ch - 1)
            for (i in 0 until NF) { re[i] = if (o + i < total) p.data[(o + i) * p.ch + c] / 32768f * win[i] else 0f; im[i] = 0f }
            fft(re, im)
            for (k in 0 until BINS) x[(ch * SEG + f) * BINS + k] = sqrt(re[k] * re[k] + im[k] * im[k])
        }
        val y = run(x)
        for (f in 0 until min(SEG, frames - start)) {
            val i = start + f; val v = vbuf; var ev = 0f; var em = 0f
            for (k in 0 until BINS) { val a = max(0f, y[f * BINS + k]); val b = max(0f, y[(SEG + f) * BINS + k]); v[k] = (a + b) / 2
                val m = (x[f * BINS + k] + x[(SEG + f) * BINS + k]) / 2; ev += v[k] * v[k]; em += m * m }
            energy[i] = ev; share[i] = if (em > 0) ev / em else 0f
            var d = 0f; for (k in 5 until 470) d += max(0f, ln(1 + v[k]) - ln(1 + prev[k])); flux[i] = d
            var best = 0f; var bk = 0
            for (k in 8..75) { val s = v[k] + .7f * v[k * 2] + .5f * v[k * 3] + .3f * v[k * 4]; if (s > best) { best = s; bk = k } }
            if (bk > 0) { val l = v[bk - 1]; val c = v[bk]; val r = v[bk + 1]; val den = l - 2 * c + r
                val off = if (den != 0f) (.5f * (l - r) / den).coerceIn(-.5f, .5f) else 0f
                pitch[i] = (12 * ln((bk + off) * p.sr / NF.toDouble()) / ln(2.0)).toFloat() }
            val swap = prev; prev = v; vbuf = swap // reuse both buffers, no per-frame alloc
        }
        start += SEG; progress(min(100, start * 100 / frames))
    }
    val loud = energy.sortedArray()[(frames * .95).toInt().coerceAtMost(frames - 1)]
    val raw = BooleanArray(frames) { share[it] > .25f && energy[it] > loud * .03f }
    val active = BooleanArray(frames) { i -> var n = 0; var m = 0; for (j in max(0, i - 6)..min(frames - 1, i + 6)) { m++; if (raw[j]) n++ }; n * 2 > m }
    return VoiceTrack(flux, active, pitch, HOP / p.sr.toDouble(), share)
}


/** No AI model: estimate the singer as what both channels share (usually centre-mixed), keeping only clear tonal peaks. */
fun sustainTrack(p: Pcm, cache: Boolean = true, progress: (Int) -> Unit): VoiceTrack {
    val fp = if (cache) pcmFingerprint(p) else 0L
    if (cache) loadSustainCache(p, fp)?.let { progress(100); return it }
    val cBuf = FloatArray(1024); val sumBuf = FloatArray(1025)
    var yBuf: FloatArray? = null // reused across segments (was 4MB alloc each)
    val t = voiceTrack(p, progress) { x ->
    val y = yBuf?.takeIf { it.size == x.size } ?: FloatArray(x.size).also { yBuf = it }
    y.fill(0f) // bins outside 8..469 must stay zero, as with a fresh array
    val half = x.size / 2
    for (row in 0 until half / 1024) {
        val o = row * 1024
        for (k in 0 until 1024) cBuf[k] = min(x[o + k], x[half + o + k])
        sumBuf[0] = 0f; for (k in 0 until 1024) sumBuf[k + 1] = sumBuf[k] + cBuf[k]
        for (k in 8 until 470) { val a = k - 8; val b = k + 9
            val v = max(0f, cBuf[k] - .5f * (sumBuf[b] - sumBuf[a]) / (b - a)); y[o + k] = v; y[half + o + k] = v }
    }
    y
    }
    // a 5-frame median steadies the pitch so vibrato and stray peaks do not cut a long note short
    // (same median values as copyOfRange+sort, without an allocation per frame)
    val n = t.pitch.size
    val w = FloatArray(5)
    val smooth = FloatArray(n) { i ->
        val a = max(0, i - 2); val b = min(n, i + 3); val m = b - a
        for (k in 0 until m) w[k] = t.pitch[a + k]
        for (k in 1 until m) { val v = w[k]; var j = k - 1; while (j >= 0 && w[j] > v) { w[j + 1] = w[j]; j-- }; w[j + 1] = v }
        w[m / 2]
    }
    val out = VoiceTrack(t.flux, t.active, smooth, t.dt, t.share)
    if (cache) saveSustainCache(p, fp, out)
    return out
}

/** One syllable-nucleus event: time, height over its 1s background, prominence as a share of height. */
class Nucleus(val t: Double, val rel: Float, val prom: Float)

/**
 * Merged engine: syllable-nucleus candidates from the centre channel.
 * The centre-voice flux gate (vocalPeaks) covered only 52-62% of voice
 * peaks on Falz/NF/Asa — drum-masked syllables never became candidates,
 * and selection cannot chart what detection threw away (ENGINE_PROOF.md).
 * A vowel nucleus is an energy peak in the 300-2500Hz band of the centre
 * channel (where a centre-mixed lead vocal lives), so: bandpass the
 * centre signal, take its smoothed envelope on a 5ms grid, and peak-pick
 * with a height gate over the 1s background plus a prominence gate.
 * Offline this source covered 73% (Falz) / 77% (NF) of voice peaks on its
 * own; merged with voc it is the completeness fix. Sustained singing
 * (Asa, 43%) has few nuclei — holds carry those lines, and the merge in
 * Analyzer share-gates every nucleus against the voice track, so a
 * centre-mixed instrument in a vocal-free section does not chart as voice.
 * Causal filters + envelope smoothing lag the true nucleus by ~10ms;
 * the returned times are shifted back by 5ms (tuned so the median
 * nucleus-vs-voice-peak offset sits near 0 on Falz/NF in the gate).
 */
fun syllableNuclei(p: Pcm, cache: Boolean = true): List<Nucleus> {
    val fp = if (cache) pcmFingerprint(p) else 0L
    if (cache) loadNucleiCache(p, fp)?.let { return it }
    val result = syllableNucleiUncached(p)
    if (cache) saveNucleiCache(p, fp, result)
    return result
}

private fun syllableNucleiUncached(p: Pcm): List<Nucleus> {
    val f = max(1, (p.sr / 22050.0).roundToInt()); val sr2 = p.sr.toDouble() / f
    val total = p.data.size / p.ch; val m = total / f
    if (m < sr2) return emptyList()
    // RBJ biquads: highpass 300Hz, lowpass 2500Hz twice (steeper skirt
    // against kick/bass below and hats/sibilance above the vowel band)
    fun biquadCoeffs(high: Boolean, freq: Double): DoubleArray {
        val w = 2 * PI * freq / sr2; val alpha = sin(w) / (2 * .7071); val cs = cos(w)
        val a0 = 1 + alpha
        return if (high) doubleArrayOf((1 + cs) / 2 / a0, -(1 + cs) / a0, (1 + cs) / 2 / a0, -2 * cs / a0, (1 - alpha) / a0)
        else doubleArrayOf((1 - cs) / 2 / a0, (1 - cs) / a0, (1 - cs) / 2 / a0, -2 * cs / a0, (1 - alpha) / a0)
    }
    val stages = arrayOf(biquadCoeffs(true, 300.0), biquadCoeffs(false, 2500.0), biquadCoeffs(false, 2500.0))
    val state = Array(3) { DoubleArray(4) } // x1,x2,y1,y2 per stage
    val hop = max(1, (sr2 * .005).roundToInt()); val dt = hop / sr2
    val env = FloatArray(m / hop + 1)
    val kEnv = 1 - exp(-1.0 / (.010 * sr2)) // ~10ms envelope smoothing
    var e = 0.0; var ei = 0
    for (i in 0 until m) {
        var s = 0.0
        for (j in 0 until f) {
            val k = (i * f + j) * p.ch
            s += if (p.ch == 1) p.data[k] / 32768.0 else (p.data[k] + p.data[k + 1]) / 65536.0
        }
        var v = s / f
        for (st in 0..2) {
            val c = stages[st]; val z = state[st]
            val y = c[0] * v + c[1] * z[0] + c[2] * z[1] - c[3] * z[2] - c[4] * z[3]
            z[1] = z[0]; z[0] = v; z[3] = z[2]; z[2] = y; v = y
        }
        e += kEnv * (abs(v) - e)
        if (i % hop == 0 && ei < env.size) env[ei++] = e.toFloat()
    }
    val n = ei; if (n < 200) return emptyList()
    val sorted = env.copyOf(n); sorted.sort()
    val med = sorted[n / 2].toDouble()
    if (med <= 0) return emptyList()
    // 1s background mean per bin via prefix sums
    val pre = DoubleArray(n + 1); for (i in 0 until n) pre[i + 1] = pre[i] + env[i]
    val halfBg = (0.5 / dt).roundToInt(); val halfProm = (0.15 / dt).roundToInt()
    class Peak(val i: Int, val rel: Float, val prom: Float)
    val peaks = ArrayList<Peak>()
    for (i in 2 until n - 2) {
        val t = i * dt; if (t <= 1.0) continue
        var isMax = true; for (j in i - 2..i + 2) if (env[j] > env[i]) isMax = false
        if (!isMax) continue
        val b0 = max(0, i - halfBg); val b1 = min(n, i + halfBg)
        val bg = (pre[b1] - pre[b0]) / max(1, b1 - b0)
        if (env[i] <= bg * 1.15) continue
        var lv = env[i]; for (j in max(0, i - halfProm)..i) lv = min(lv, env[j])
        var rv = env[i]; for (j in i..min(n - 1, i + halfProm)) rv = min(rv, env[j])
        val prom = env[i] - max(lv, rv)
        if (prom <= med * .25) continue
        peaks.add(Peak(i, (env[i] / max(bg, 1e-9)).toFloat(), (prom / max(env[i], 1e-9f))))
    }
    // min distance 110ms, taller peak wins (a nucleus is one vowel, its
    // envelope shoulder 60ms later is the same syllable)
    val minBins = (.110 / dt).roundToInt()
    val blocked = BooleanArray(n)
    val out = ArrayList<Nucleus>()
    for (pk in peaks.sortedByDescending { env[it.i] }) {
        if (blocked[pk.i]) continue
        for (j in max(0, pk.i - minBins)..min(n - 1, pk.i + minBins)) blocked[j] = true
        out.add(Nucleus(pk.i * dt - .005, pk.rel, pk.prom))
    }
    return out.sortedBy { it.t }
}
