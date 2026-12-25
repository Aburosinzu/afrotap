package com.afrotap.app
import android.content.Context
import android.content.SharedPreferences
import java.io.File
/** Spleeter/ONNX removed in 1.1 private: auto engine never used it. Stub keeps old call sites compiling; no model, no native runtime. */
class DeepPool(val track: VoiceTrack, val nuclei: List<Nucleus>)
object Separation {
    @Volatile var cancelRequested = false
    fun deepAnalysisOn(sp: SharedPreferences): Boolean = false
    fun modelReady(ctx: Context): Boolean = false
    fun unpackModel(ctx: Context, progress: (Int) -> Unit): Boolean = false
    fun deepPool(ctx: Context, songName: String, p: Pcm, progress: (Int) -> Unit): DeepPool? = null
    fun deleteDeepCache(ctx: Context, songName: String) {
        runCatching { File(File(ctx.filesDir, "deep"), songName.replace('/', '_') + ".deep").delete() }
    }
}
