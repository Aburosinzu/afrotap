package com.afrotap.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.content.SharedPreferences
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * V19 deep analysis — real vocal separation, wired at last.
 *
 * Model: Spleeter vocals (Deezer, MIT code + pretrained models), sherpa-onnx
 * export re-quantized weight-only int8 with fp32 compute
 * (DEEP_ANALYSIS_COST.md): 9,883,712 bytes, SHA-256 pinned below, stems
 * correlated >=0.9995 with the fp16 original on Falz/NF/Asa. SCNet was
 * rejected: near-tie quality, ~20x slower, GB-class RAM, unsettled
 * training-data licence (DEEP_ANALYSIS_AB.md).
 *
 * Hosting honesty: there is no public host for our int8 file yet and the
 * GitHub repo is private (the app holds no token, and never will), so the
 * model ships inside the APK (~8.44MB deflated) and unpacks on opt-in. That
 * is a real per-download cost on metered data, flagged in CHANGES-v16.19;
 * moving it to a true opt-in download needs a public host (release asset /
 * HF) Aburosinzu approves. Runtime is ONNX Runtime Android 1.22.0 pinned,
 * arm64 only, legacy packaging so the .so stays compressed in the APK
 * (~6.6MB) instead of the current 1.32 full build (~13.8MB compressed /
 * 36MB stored). A custom minimal ORT build (~1.5-2MB) is follow-up CI work.
 *
 * Candidate design is the measured one, not the V18 stub: stem flux peaks
 * (sustainTrack on the stem) + stem nuclei, gated by stem activity with NO
 * centre-share gate, unioned with the centre pool in Analyzer.withVocal.
 * Feeding the stem into the old detector+gates scored worse than centre.
 * The stem itself is float, normalised, in memory only; what caches per
 * song is the candidate pool (track + nuclei, ~200KB), not 30MB of audio.
 * Any failure falls back to centre. Classic never touches this.
 */
object Separation {
    const val MODEL_NAME = "Spleeter vocals (int8)"
    const val MODEL_BYTES = 9_883_712L
    const val MODEL_MB = "9.9"
    const val MODEL_SHA256 = "8022e29250c3fac172f0c212273509d6bcb9c2399dc24b470c2a988f09ecaf5c"
    // V21: raw .onnx, NOT .onnx.gz — AAPT silently decompresses .gz assets
    // and strips the suffix, so the APK never contained the .gz name and
    // unpack died with FileNotFoundException on device (V19/V20). The APK's
    // own deflate compresses the raw model to ~8.44MB, same as the gz was.
    private const val ASSET = "deep/spleeter-vocals.int8.onnx"

    /** Set by the cancel button during unpack/separation; checked per chunk. */
    @Volatile var cancelRequested = false

    /**
     * V22: deep analysis is ON by default for new users (Aburosinzu's
     * pick). Only an explicit stored value counts as a choice — a user
     * who turned it off (or was turned off by the crash guard, which
     * writes the pref) stays off. NOTE for MainActivity: the boot guard
     * must not write deep_analysis=false merely because the model is
     * not unpacked yet, or it poisons this default on first launch;
     * deepPool unpacks on first use instead.
     */
    // V25: Classic + Extreme density only — separation dormant, never runs.
    fun deepAnalysisOn(sp: SharedPreferences): Boolean = false

    private fun deepDir(ctx: Context) = File(ctx.filesDir, "deep").apply { mkdirs() }
    fun modelFile(ctx: Context) = File(deepDir(ctx), "spleeter-vocals.int8.onnx")
    fun modelReady(ctx: Context): Boolean = modelFile(ctx).let { it.exists() && it.length() == MODEL_BYTES }

    private fun cacheFile(ctx: Context, songName: String) =
        File(deepDir(ctx), songName.replace('/', '_') + ".deep")
    fun hasDeepCache(ctx: Context, songName: String) = cacheFile(ctx, songName).exists()
    fun deleteDeepCache(ctx: Context, songName: String) {
        synchronized(this) { poolMemCache.remove(songName) }
        cacheFile(ctx, songName).delete()
    }
    fun clearDeepCaches(ctx: Context): Int {
        synchronized(this) { poolMemCache.clear() }
        return deepDir(ctx).listFiles { f -> f.name.endsWith(".deep") }?.count { it.delete() } ?: 0
    }
    fun deleteModel(ctx: Context) { modelFile(ctx).delete() }

    /** Last unpack failure, shown in Settings — never silent (V20). */
    @Volatile var lastUnpackError: String? = null

    /** Unpack the bundled model on opt-in. Hash-verified; false on cancel/mismatch. */
    fun unpackModel(ctx: Context, progress: (Int) -> Unit): Boolean {
        if (modelReady(ctx)) { progress(100); lastUnpackError = null; return true }
        cancelRequested = false; lastUnpackError = null
        val tmp = File(deepDir(ctx), "model.tmp")
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            var written = 0L
            BufferedInputStream(ctx.assets.open(ASSET)).use { input ->
                BufferedOutputStream(tmp.outputStream()).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelRequested) { tmp.delete(); lastUnpackError = "Unpack cancelled"; return false }
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); written += n
                        progress((written * 100 / MODEL_BYTES).toInt().coerceIn(0, 100))
                    }
                }
            }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            if (written != MODEL_BYTES || sha != MODEL_SHA256) {
                tmp.delete(); lastUnpackError = "Model check failed ($written bytes) — tap to retry"; return false
            }
            modelFile(ctx).delete()
            val ok = tmp.renameTo(modelFile(ctx)) && modelReady(ctx)
            if (!ok) lastUnpackError = "Could not save model — tap to retry"
            ok
        } catch (e: Throwable) {
            tmp.delete(); lastUnpackError = "Unpack failed: ${e.javaClass.simpleName} ${e.message ?: ""}".trim(); false
        }
    }

    /**
     * Deep candidate pool for a song: cached if present, else separate now
     * (progress 0-100, cancellable) and cache. Null on any failure/cancel —
     * caller falls back to centre candidates.
     */
    /** V22: pools already loaded this session — reopening a song must not
     *  re-read and re-allocate its ~200KB cache file on the load path. */
    private val poolMemCache = LinkedHashMap<String, DeepPool>()

    @Synchronized
    private fun poolMemGet(songName: String): DeepPool? {
        val v = poolMemCache.remove(songName) ?: return null
        poolMemCache[songName] = v
        return v
    }

    @Synchronized
    private fun poolMemPut(songName: String, pool: DeepPool) {
        poolMemCache[songName] = pool
        while (poolMemCache.size > 3) poolMemCache.remove(poolMemCache.keys.first())
    }

    fun deepPool(ctx: Context, songName: String, p: Pcm, progress: (Int) -> Unit): DeepPool? {
        poolMemGet(songName)?.let { progress(100); return it }
        loadCache(ctx, songName)?.let { poolMemPut(songName, it); progress(100); return it }
        // V22 default-ON: first deep song unpacks the bundled model here
        // (progress 0-20, separation takes 20-100) instead of silently
        // falling back to centre because Settings was never visited.
        var base = 0
        if (!modelReady(ctx)) {
            if (!unpackModel(ctx) { progress(it / 5) }) return null
            base = 20
        }
        cancelRequested = false
        // V20: mark separation in flight; if the process dies inside the
        // native runtime, next launch sees the marker and disables deep
        // instead of crash-looping (native crashes cannot be caught).
        val sp = ctx.getSharedPreferences("afrotap", 0)
        sp.edit().putBoolean("deep_running", true).commit()
        val pool = try {
            separate(ctx, p) { progress(base + it * (100 - base) / 100) }
        } catch (e: Throwable) { null }
        sp.edit().putBoolean("deep_running", false).apply()
        if (pool == null) return null
        saveCache(ctx, songName, pool)
        poolMemPut(songName, pool)
        return pool
    }

    private fun saveCache(ctx: Context, songName: String, pool: DeepPool) {
        try {
            DataOutputStream(BufferedOutputStream(cacheFile(ctx, songName).outputStream())).use { o ->
                val t = pool.track
                o.writeInt(0x44455031) // "DEP1"
                o.writeDouble(t.dt); o.writeInt(t.flux.size)
                for (x in t.flux) o.writeFloat(x)
                for (x in t.pitch) o.writeFloat(x)
                for (b in t.active) o.writeBoolean(b)
                o.writeInt(pool.nuclei.size)
                for (n in pool.nuclei) { o.writeDouble(n.t); o.writeFloat(n.rel); o.writeFloat(n.prom) }
            }
        } catch (e: Throwable) { /* cache is an optimisation; chart already built */ }
    }

    private fun loadCache(ctx: Context, songName: String): DeepPool? {
        val f = cacheFile(ctx, songName); if (!f.exists()) return null
        return try {
            DataInputStream(BufferedInputStream(f.inputStream())).use { i ->
                if (i.readInt() != 0x44455031) return null
                val dt = i.readDouble(); val n = i.readInt()
                if (n <= 0 || n > 200_000) return null
                val flux = FloatArray(n) { i.readFloat() }
                val pitch = FloatArray(n) { i.readFloat() }
                val active = BooleanArray(n) { i.readBoolean() }
                val nn = i.readInt(); if (nn < 0 || nn > 50_000) return null
                val nuclei = List(nn) { Nucleus(i.readDouble(), i.readFloat(), i.readFloat()) }
                // share intentionally empty: stem candidates must not be
                // centre-share gated (that gate dropped real syllables).
                DeepPool(VoiceTrack(flux, active, pitch, dt), nuclei)
            }
        } catch (e: Throwable) { f.delete(); null }
    }

    // ---- Spleeter separation (sherpa-onnx contract, as A/B'd) ----
    // Hann STFT 4096/1024 centred, magnitude [2, splits, 512, 1024] in,
    // vocal magnitude out; mask = min(1, (v/x)^2) on the complex mix,
    // bins >= 1024 zeroed, Hann iSTFT. One split per ORT run bounds RAM.

    private const val NF = 4096; private const val HOP = 1024
    private const val BINS = 1024; private const val SEG = 512; private const val SR = 44100

    private fun fft(re: FloatArray, im: FloatArray, inverse: Boolean) {
        var j = 0
        for (i in 1 until NF) {
            var b = NF shr 1
            while (j and b != 0) { j = j xor b; b = b shr 1 }
            j = j or b
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= NF) {
            val ang = (if (inverse) 2 else -2) * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            for (i in 0 until NF step len) {
                var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val tr = re[b] * cr - im[b] * ci; val ti = re[b] * ci + im[b] * cr
                    re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti
                    val n = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = n
                }
            }
            len = len shl 1
        }
        if (inverse) for (i in 0 until NF) { re[i] /= NF; im[i] /= NF }
    }

    /**
     * One stereo sample at 44.1k (linear resample if needed; timing
     * unchanged). Read on the fly from the decoded PCM instead of
     * materialising a float stereo copy of the whole song — that copy
     * was ~122MB for a 346s song, held alongside the PCM and the stem.
     * Same arithmetic as the old stereo44(), so stems are identical.
     */
    private fun sample44(p: Pcm, totalIn: Int, ch: Int, idx: Int): Float {
        val c = min(ch, p.ch - 1)
        if (p.sr == SR) return p.data[idx * p.ch + c] / 32768f
        val ratio = p.sr.toDouble() / SR
        val pos = idx * ratio; val i0 = pos.toInt().coerceAtMost(totalIn - 1)
        val i1 = min(totalIn - 1, i0 + 1); val frac = (pos - i0).toFloat()
        return (p.data[i0 * p.ch + c] * (1 - frac) + p.data[i1 * p.ch + c] * frac) / 32768f
    }

    private fun separate(ctx: Context, p: Pcm, progress: (Int) -> Unit): DeepPool? {
        val stemPcm = separateStemPcm(ctx, p, progress) ?: return null
        // cache=false: the stem is unique per separation and its pool is
        // already disk-cached whole; caching its track/nuclei separately
        // would only evict the centre song's entries.
        val track0 = sustainTrack(stemPcm, cache = false) { }
        // empty share: no centre-share gate on stem candidates, ever
        val track = VoiceTrack(track0.flux, track0.active, track0.pitch, track0.dt)
        return DeepPool(track, syllableNuclei(stemPcm, cache = false))
    }

    /** Separated vocal stem as mono PCM. Its float stem buffer goes out
     *  of scope here, before sustainTrack/nuclei allocate their own. */
    private fun separateStemPcm(ctx: Context, p: Pcm, progress: (Int) -> Unit): Pcm? {
        val totalIn = p.data.size / p.ch
        val total = if (p.sr == SR) totalIn else (totalIn.toDouble() * SR / p.sr).roundToInt()
        if (total < SR) return null
        val frames = total / HOP + 1
        val splits = (frames + SEG - 1) / SEG
        val win = FloatArray(NF) { (.5 - .5 * cos(2 * PI * it / NF)).toFloat() }
        val stem = FloatArray(total) // mono float stem, normalised later
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(min(4, Runtime.getRuntime().availableProcessors()))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val session = env.createSession(modelFile(ctx).absolutePath, opts)
        try {
            val re = FloatArray(NF); val im = FloatArray(NF)
            // complex mix spec for one split, bins < 1024, both channels
            val specRe = FloatArray(2 * SEG * BINS); val specIm = FloatArray(2 * SEG * BINS)
            // split buffers hoisted (were two fresh 4MB arrays per split)
            val mag = FloatArray(2 * SEG * BINS); val vocal = FloatArray(mag.size)
            for (split in 0 until splits) {
                if (cancelRequested) return null
                val f0 = split * SEG; val fCount = min(SEG, frames - f0)
                if (fCount < SEG) mag.fill(0f) // model padding rows stay zero, as with a fresh array
                for (ch in 0 until 2) for (f in 0 until fCount) {
                    val o = (f0 + f) * HOP - NF / 2 // centred frame
                    for (i in 0 until NF) {
                        val idx = o + i
                        // reflect padding at the edges, as torch.stft centre
                        val s = sample44(p, totalIn, ch, when {
                            idx < 0 -> min(total - 1, -idx)
                            idx >= total -> max(0, 2 * (total - 1) - idx)
                            else -> idx
                        })
                        re[i] = s * win[i]; im[i] = 0f
                    }
                    fft(re, im, inverse = false)
                    val base = (ch * SEG + f) * BINS
                    for (k in 0 until BINS) {
                        specRe[base + k] = re[k]; specIm[base + k] = im[k]
                        mag[base + k] = sqrt(re[k] * re[k] + im[k] * im[k])
                    }
                }
                val input = OnnxTensor.createTensor(env, FloatBuffer.wrap(mag), longArrayOf(2, 1, SEG.toLong(), BINS.toLong()))
                session.run(mapOf("x" to input)).use { result ->
                    val out = result[0] as OnnxTensor
                    out.floatBuffer.get(vocal)
                }
                input.close()
                // mask + iSTFT, overlap-add mono (L+R)/2; Hann^2 OLA at hop
                // NF/4 sums to 1.5 in the interior, edges ignored (nuclei
                // and flux both start after 1s).
                for (ch in 0 until 2) for (f in 0 until fCount) {
                    val base = (ch * SEG + f) * BINS
                    for (k in 0 until NF) { re[k] = 0f; im[k] = 0f }
                    for (k in 0 until BINS) {
                        val m = mag[base + k]
                        val ratio = vocal[base + k] / max(m, 1e-8f)
                        val mask = min(1f, ratio * ratio)
                        re[k] = specRe[base + k] * mask; im[k] = specIm[base + k] * mask
                        if (k > 0) { re[NF - k] = re[k]; im[NF - k] = -im[k] } // conjugate mirror
                    }
                    fft(re, im, inverse = true)
                    val o = (f0 + f) * HOP - NF / 2
                    for (i in 0 until NF) {
                        val idx = o + i
                        if (idx in 0 until total) stem[idx] += re[i] * win[i] / 3f // /2 channels, /1.5 OLA
                    }
                }
                progress(((split + 1) * 100 / splits).coerceIn(0, 100))
            }
        } finally { session.close(); opts.close() }
        var peak = 0f; for (s in stem) peak = max(peak, abs(s))
        if (peak <= 1e-6f) return null
        val scale = .95f / peak
        return Pcm(ShortArray(total) { (stem[it] * scale * 32767f).roundToInt().coerceIn(-32768, 32767).toShort() }, SR, 1)
    }
}

/** Deep candidate pool: stem flux track + stem nuclei, unioned in withVocal. */
class DeepPool(val track: VoiceTrack, val nuclei: List<Nucleus>)
