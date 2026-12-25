package com.afrotap.app

import android.content.Context
import android.media.*
import android.os.Build
import java.io.File
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.*

fun decode(f: File): Pcm {
    val ex = MediaExtractor(); ex.setDataSource(f.absolutePath)
    var idx = -1; var fmt: MediaFormat? = null
    for (i in 0 until ex.trackCount) { val m = ex.getTrackFormat(i); if (m.getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")) { idx = i; fmt = m; break } }
    if (idx < 0 || fmt == null) throw IllegalStateException("No audio track")
    ex.selectTrack(idx)
    var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
    var out = ShortArray(max(1 shl 20, ((durUs / 1e6) * sr * ch * 1.03).toLong().toInt() + 65536)); var n = 0
    val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
    codec.configure(fmt, null, null, 0); codec.start()
    val info = MediaCodec.BufferInfo(); var eosIn = false; var eosOut = false
    while (!eosOut) {
        if (!eosIn) {
            val i = codec.dequeueInputBuffer(10000)
            if (i >= 0) {
                val b = codec.getInputBuffer(i)!!; val s = ex.readSampleData(b, 0)
                if (s < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); eosIn = true }
                else { codec.queueInputBuffer(i, 0, s, ex.sampleTime, 0); ex.advance() }
            }
        }
        val o = codec.dequeueOutputBuffer(info, 10000)
        if (o >= 0) {
            val bb = codec.getOutputBuffer(o)!!; bb.position(info.offset); bb.limit(info.offset + info.size)
            val c = info.size / 2
            if (n + c > out.size) out = out.copyOf(max(out.size * 3 / 2, n + c))
            bb.order(ByteOrder.nativeOrder()).asShortBuffer().get(out, n, c); n += c
            codec.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) eosOut = true
        } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            val f2 = codec.outputFormat; sr = f2.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = f2.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        }
    }
    codec.stop(); codec.release(); ex.release()
    if (ch > 2) throw IllegalStateException("Only mono or stereo files are supported")
    return Pcm(if (out.size == n) out else out.copyOf(n), sr, ch)
}

/** Streams PCM through AudioTrack. time() = song position that is reaching the speaker right now (hardware timestamp). */
class Player(val p: Pcm, val startSec: Double = 0.0, val lead: Double = 2.0) {
    private val cfg = if (p.ch == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
    private val track: AudioTrack
    @Volatile private var stop = false
    @Volatile private var paused = false
    private val ts = AudioTimestamp(); private var fp = 0L; private var tn = 0L; private var have = false
    private var minNs = 0L; private var useBase = false; private var baseT = 0.0; private var baseNs = 0L
    init {
        val min = AudioTrack.getMinBufferSize(p.sr, cfg, AudioFormat.ENCODING_PCM_16BIT)
        val bld = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(p.sr).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(cfg).build())
            .setBufferSizeInBytes(max(min * 4, (0.3 * p.sr * p.ch * 2).toInt())).setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= 26) bld.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
        track = bld.build()
    }
    fun start() {
        minNs = System.nanoTime(); track.play()
        Thread {
          try {
            val z = ShortArray(4096); var left = (lead * p.sr * p.ch).toInt()
            while (left > 0 && !stop) {
                if (paused) { Thread.sleep(10); continue }
                val w = track.write(z, 0, min(left, z.size)); if (w < 0) return@Thread; if (w == 0) Thread.sleep(5); left -= w
            }
            var pos = ((startSec * p.sr).toInt() * p.ch).coerceIn(0, p.data.size)
            while (pos < p.data.size && !stop) {
                if (paused) { Thread.sleep(10); continue }
                val w = track.write(p.data, pos, min(4096, p.data.size - pos)); if (w < 0) return@Thread; if (w == 0) Thread.sleep(5); pos += w
            }
          } catch (t: Throwable) { /* released track mid-write: die quietly, never the process */ }
        }.start()
    }
    fun pause() { baseT = time(System.nanoTime()); paused = true; try { track.pause() } catch (e: Exception) {} }
    fun resume() { baseNs = System.nanoTime(); minNs = baseNs; have = false; useBase = true; paused = false; try { track.play() } catch (e: Exception) {} }
    fun gain(v: Float) { try { track.setVolume(v) } catch (e: Exception) { } }
    fun release() { stop = true; Thread { try { track.pause(); track.flush(); track.release() } catch (e: Exception) {} }.start() }
    fun time(nowNs: Long): Double {
        try {
        if (track.getTimestamp(ts) && ts.nanoTime > minNs) { fp = ts.framePosition; tn = ts.nanoTime; have = true }
        if (have) return (fp + (nowNs - tn) * p.sr / 1e9) / p.sr - lead + startSec
        if (useBase) return baseT + (nowNs - baseNs) / 1e9
        return track.playbackHeadPosition.toDouble() / p.sr - lead + startSec
        } catch (t: Throwable) { return if (useBase) baseT + (nowNs - baseNs) / 1e9 else startSec }
    }
}

fun chartFile(c: Context, song: String) = File(File(c.filesDir, "charts").apply { mkdirs() }, song.replace('/', '_') + ".chart")
// V35 chart cache v2: swipe direction is part of the chart and
// must survive a save/load round-trip (v1 silently dropped it,
// which is one way Hard/Extreme swipes vanished). Legacy v1
// files (no header, 3 columns) still load with sw = 0.
const val CHART_CACHE_VERSION = 2
fun saveChart(f: File, n: List<Note>) = f.writeText(
    "#afrotap-chart-v$CHART_CACHE_VERSION\n" +
        n.sortedBy { it.t }.joinToString("\n") {
            String.format(Locale.US, "%.3f,%d,%.3f,%d",
                it.t, it.lane, it.dur, it.sw.coerceIn(0, 8))
        })
fun loadChart(f: File): List<Note>? {
    if (!f.exists()) return null
    return f.readLines().mapNotNull { l ->
        if (l.startsWith("#")) return@mapNotNull null
        val s = l.split(',')
        try {
            Note(s[0].toDouble(), s[1].toInt().coerceIn(0, 2),
                s[2].toDouble(),
                s.getOrNull(3)?.toIntOrNull()?.coerceIn(0, 8) ?: 0)
        } catch (e: Exception) { null }
    }.sortedBy { it.t }
}
fun clickPcm(): Pcm {
    val sr = 44100; val d = ShortArray(sr * 11)
    for (i in 0 until 12) { val s = ((1.5 + i * .7) * sr).toInt(); for (k in 0 until (.04 * sr).toInt()) d[s + k] = (sin(2 * PI * 1000 * k / sr) * exp(-k / (.008 * sr)) * 20000).toInt().toShort() }
    return Pcm(d, sr, 1)
}

/** Plays a short stretch of the selected song on the home screen. */
object Preview {
    private var mp: MediaPlayer? = null; private var startMs = -1
    fun play(f: File, start: Int) {
        stop(); startMs = start
        try {
            val m = MediaPlayer(); m.setDataSource(f.absolutePath)
            m.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            m.setOnPreparedListener { p -> if (startMs < 0) startMs = (p.duration * .3).toInt(); p.seekTo(startMs); p.setVolume(0f, 0f); p.start() }
            m.setOnErrorListener { _, _, _ -> true }
            m.setOnCompletionListener { p -> try { p.seekTo(startMs); p.start() } catch (e: Exception) {} }
            m.prepareAsync(); mp = m
        } catch (e: Exception) { mp = null }
    }
    fun volume(v: Float) { try { mp?.setVolume(v, v) } catch (e: Exception) {} }
    fun position(): Int = try { mp?.takeIf { it.isPlaying }?.currentPosition ?: -1000 } catch (e: Exception) { -1000 }
    fun restart() { try { mp?.seekTo(startMs) } catch (e: Exception) {} }
    fun stop() { try { mp?.stop() } catch (e: Exception) {}; try { mp?.release() } catch (e: Exception) {}; mp = null }
}
