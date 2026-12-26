package com.afrotap.app
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.asImageBitmap

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.*

/**
 * V12 stars (R12-11, Beatstar-style; S/A grades are gone — medals above
 * 5 stars come from StatMath.medalOf). 1 star for any banked score, then
 * thresholds follow the song's single natural tier badge (R15-1: one
 * difficulty per song, never a selector): lowest tier 2@20% 3@35% 4@70%
 * 5@95%; higher tiers 2@20% 3@50% 4@80% 5@95%.
 */
fun starThresholds(tier: Int): List<Double> =
    if (tier == 0) listOf(.20, .35, .70, .95) else listOf(.20, .50, .80, .95)
fun starsOf(pct: Double, tier: Int = 0): Int {
    if (pct <= 0) return 0
    val th = starThresholds(tier)
    return when { pct >= th[3] -> 5; pct >= th[2] -> 4; pct >= th[1] -> 3; pct >= th[0] -> 2; else -> 1 }
}

class Launch(val name: String, val title: String, val artist: String, val p: Pcm, val a: Analysis, val notes: List<Note>, val tier: Int, val th: Th, val max: Int, val tutorial: Boolean = false)

/**
 * Pause-rewind SFX: a short reverse whoosh, synthesised like Profile's
 * swoosh() (the existing in-code pattern) so no new raw file or Sfx
 * registration in Elements.kt is needed. Filtered noise whose cutoff and
 * a sine chirp both sweep DOWN, swelling then cutting — tape rewinding.
 * Respects the SFX toggle exactly like Sfx.play.
 */
fun rewindSfx() {
    if (!Sfx.enabled) return
    Thread {
        try {
            val sr = 22050; val n = (sr * .5).toInt(); var lp = 0f
            val rnd = java.util.Random(3); var phase = 0.0
            val d = ShortArray(n) { i ->
                val p = i.toFloat() / n
                lp += (.38f - .34f * p) * (rnd.nextFloat() * 2 - 1 - lp)
                val freq = 880.0 * Math.pow(0.22, p.toDouble())
                phase += 2 * Math.PI * freq / sr
                val env = sin(p * PI.toFloat()).let { it * it }
                ((lp * .8f + sin(phase).toFloat() * .18f) * env * 11000).toInt()
                    .coerceIn(-32767, 32767).toShort()
            }
            val t = android.media.AudioTrack(android.media.AudioManager.STREAM_MUSIC, sr,
                android.media.AudioFormat.CHANNEL_OUT_MONO,
                android.media.AudioFormat.ENCODING_PCM_16BIT, n * 2,
                android.media.AudioTrack.MODE_STATIC)
            t.write(d, 0, n); t.play(); Thread.sleep(650); t.release()
        } catch (e: Exception) { }
    }.start()
}


/** V28 live race: opponent live state, written by Race.kt from
 *  Realtime broadcasts, read by the in-game opponent bar. */
class RaceOpponentState {
    var name by mutableStateOf("Opponent")
    var score by mutableIntStateOf(0)
    var combo by mutableIntStateOf(0)
    var state by mutableIntStateOf(0) // 0 racing, 1 finished, 2 failed, 3 quit
    var present by mutableStateOf(true)
}

/** V28 live race hooks into GameScreen. [startAtWallMs] is the
 *  server start instant translated to this phone's wall clock
 *  (server-clock offset already applied by Race.kt): the player
 *  starts its 2s lead-in so the music itself lands on it.
 *  Race pause rule: there is no pause — the clock keeps running
 *  through calls/headphone unplugs/backgrounding, and the pause
 *  button only offers quit/forfeit (confirm shown while the
 *  race keeps running), so pausing can never gain an advantage. */
class RaceHooks(
    val startAtWallMs: Long,
    val opponent: RaceOpponentState,
    val onProgress: (score: Int, combo: Int, state: Int) -> Unit,
    val onFinish: (Game) -> Unit,
    val onForfeit: (Game) -> Unit,
    // V31: start/render failed on this phone (AudioTrack
    // allocation, OOM, frame-loop fault). Race.kt shows a
    // plain recovery card back to the room — never a crash.
    val onFailed: () -> Unit = {},
)

/** Banking shared by the normal results panel and a race finish:
 *  history always; daily/record/online queue on completion;
 *  fever XP + snapshot on a miss-fail. Quit banks nothing and
 *  never reaches here. */
fun bankResult(
    ctx: android.content.Context, sp: SharedPreferences,
    l: Launch, g: Game, prevBest: Int,
) {
    val pct = (g.score / g.mx).coerceIn(0.0, 1.0)
    val failed = g.state == 2
    runCatching { HistoryDb.get(ctx).log(l, g, pct, failed) }
    if (!failed) {
        checkDaily(sp, l.name, g, pct, l.tier)
        record(sp, l.name, g, pct, l.tier, prevBest)
        if (Backend.configured(sp)) {
            val medal = StatMath.medalOf(pct)
            Backend.queueScore(sp, org.json.JSONObject()
                .put("p_song_key", Backend.songKey(l.title, l.artist, l.p.dur))
                .put("p_title", l.title).put("p_artist", l.artist)
                .put("p_duration_ms", (l.p.dur * 1000).toInt())
                .put("p_score", g.shown.toInt()).put("p_percent", pct * 100)
                .put("p_stars", starsOf(pct, l.tier))
                .put("p_medal", if (medal > 0) StatMath.medalName(medal).lowercase().replace(' ', '_') else org.json.JSONObject.NULL)
                .put("p_max_combo", g.maxC)
                .put("p_perfect", g.cnt[0]).put("p_great", g.cnt[1]).put("p_ok", g.cnt[2] + g.cnt[4]).put("p_miss", g.cnt[3])
                .put("p_note_count", l.notes.size).put("p_chart_version", 1)
                .put("_fp", Backend.fingerprint(l.a) ?: org.json.JSONObject.NULL))
            runCatching { Backend.queueTournamentScore(sp, Backend.scoreBody(
                Backend.songKey(l.title, l.artist, l.p.dur), l.title, l.artist,
                (l.p.dur * 1000).toInt(), g.shown.toInt(), pct * 100,
                starsOf(pct, l.tier),
                if (medal > 0) StatMath.medalName(medal).lowercase().replace(' ', '_') else null,
                g.maxC, g.cnt[0], g.cnt[1], g.cnt[2] + g.cnt[4], g.cnt[3], l.notes.size, fingerprint = Backend.fingerprint(l.a))) }
            Thread {
                try { Backend.flushQueue(sp) } catch (e: Exception) {}
                runCatching { Backend.syncProfileSnapshot(sp, force = true) }
            }.start()
        }
    } else {
        if (g.feverBonusXp > 0) grantXp(sp, g.feverBonusXp)
        Backend.syncProfileSnapshotAsync(sp)
    }
}

@Composable fun GameScreen(l: Launch, off: Int, route: String, vibOn: Boolean, @Suppress("UNUSED_PARAMETER") failOn: Boolean, sp: SharedPreferences, onResult: (Int, Boolean, Boolean) -> Unit, onOffset: (Int) -> Unit, onExit: () -> Unit, race: RaceHooks? = null) {
    // V12: failOn is ignored — health is gone and one miss always fails.
    val ctx = LocalContext.current; val vb = remember { vibrator(ctx) }; val a = l.a; val p = l.p
    var run by remember { mutableIntStateOf(0) }
    key(run) {
        // V31: the player (AudioTrack) is created lazily at
        // start, guarded — creating it in composition meant an
        // allocation failure at game entry crashed the app
        // (joiner at both-ready), and every remount allocated
        // another track while release ran async.
        var player by remember { mutableStateOf<Player?>(null) }
        fun newPlayer(startSec: Double, lead: Double): Player? =
            runCatching { Player(p, startSec, lead) }.getOrNull()
        var started by remember { mutableStateOf(false) }
        // V30: "Two hands" off = one-hand local lane remap in
        // personal play AND race (chart/timing identical; only
        // this phone's lanes move — see Game.oneHandRemap).
        val g = remember { Game(a, l.notes, l.max.toDouble(),
            oneHand = !l.tutorial && !sp.getBoolean("two", true),
            tutorial = l.tutorial) { ms -> if (vibOn) vb.pulse(ms) }.also { it.tier = l.tier } }
        var paused by remember { mutableStateOf(false) }
        var startPaused by remember { mutableStateOf(false) }
        // Interactive tutorial lessons: the first TUTORIAL_LESSONS
        // notes pause the song on the Perfect line and wait for
        // the player's tap/hold/swipe, then "Good job" and play
        // resumes. After that the fever run plays free.
        var lessonIdx by remember { mutableIntStateOf(0) }
        var lessonWaiting by remember { mutableStateOf(false) }
        var lessonGoodJob by remember { mutableStateOf(false) }
        var lessonHoldId by remember { mutableLongStateOf(-1L) }
        var lessonHoldAt by remember { mutableLongStateOf(0L) }
        var lessonSwipeId by remember { mutableLongStateOf(-1L) }
        val lessonSwipeFrom = remember { FloatArray(2) }
        fun lessonNote() = g.notes.getOrNull(lessonIdx)
        fun completeLesson() {
            lessonWaiting = false; lessonGoodJob = true
            lessonHoldId = -1L; lessonSwipeId = -1L; lessonIdx++
        }
        LaunchedEffect(lessonGoodJob) {
            if (lessonGoodJob) {
                delay(750); lessonGoodJob = false
                if (!paused && g.state == 0) player?.resume()
            }
        }
        // hold lesson: finger down on the tile for ~0.9s completes it
        LaunchedEffect(lessonHoldId) {
            if (lessonHoldId >= 0L) {
                delay(900)
                val n = lessonNote()
                if (lessonWaiting && lessonHoldId >= 0L && n != null && n.dur > 0) {
                    g.tap(n.lane, lessonHoldId, g.T, 0f, 0f,
                        .5f + (n.lane - 1) * .315f, .72f)
                    g.rel(lessonHoldId, n.t + n.dur)
                    completeLesson()
                }
            }
        }
        // V17: pointer ids that pressed on the fever bar / pause zone are
        // excluded for their WHOLE gesture (press, moves, release), so a
        // slide from the bar into a lane can never complete a swipe/hold.
        val excludedPointers = remember { mutableSetOf<Long>() }
        val prevBest = remember { readBest(sp, l.name, l.tier, l.max)?.substringAfter('|')?.toIntOrNull() ?: 0 }
        var tick by remember { mutableLongStateOf(0L) }
        fun saveBest(s: Int) {
            val sc = g.shown.toInt(); if (sc <= 0) return
            val o = (readBest(sp, l.name, l.tier, l.max) ?: "0|0").split("|")
            // V24: corrupt entries read as 0; commit so progress is never lost
            sp.edit().putString(bestKey(l.name, l.tier),
                "${max(s, o.getOrNull(0)?.toIntOrNull() ?: 0)}|${max(sc, o.getOrNull(1)?.toIntOrNull() ?: 0)}").commit()
        }
        // V25 pause rewind: resume slides the tiles back 1.6s over 600ms
        // (v11.14) before the music restarts — see resume()/doResume().
        // rewindFrom >= 0 while that slide is running: the pause panel is
        // hidden and input stays ignored (paused is still true) until the
        // slide lands and doResume() starts the audio.
        var rewindFrom by remember { mutableLongStateOf(-1L) }
        val pausedAt = remember { DoubleArray(1) } // song time where the pause hit
        val snapAt = remember { DoubleArray(1) }   // snapshot rollback point (freeUntil)
        // Latest calibration offset for doResume(): it runs from the
        // LaunchedEffect(Unit) frame loop, which captures the first
        // composition's `off`, so a pause-menu sync change would otherwise
        // be lost. The frame loop / pointer handler keep their existing
        // captured offset, exactly as before.
        val offNow = remember { intArrayOf(off) }; SideEffect { offNow[0] = off }
        fun doPause() {
            // V28 race: no pause, ever — auto-pause (call, unplug,
            // background) leaves the race clock running, exactly
            // like the opponent's. Manual quit is the forfeit
            // confirm below, also with the clock running.
            if (race != null) return
            // Auto-pause (call / headphone unplug / route change) landing
            // mid-slide cancels the slide and stays paused with the panel
            // back, instead of the music restarting into the interruption.
            // The snapshot rollback already applied is idempotent, so
            // resuming again rewinds to the same snapAt.
            if (rewindFrom >= 0L) { rewindFrom = -1L; g.T = pausedAt[0]; return }
            if (started && g.state == 0 && !paused) { paused = true; player?.pause(); g.releaseAll() }
        }
        var raceForfeit by remember { mutableStateOf(false) }
        // V30 Groove Coin revive (personal only, never race):
        // a miss-fail offers revive BEFORE anything banks;
        // declining banks score/stars exactly as before.
        var revives by remember(run) { mutableIntStateOf(0) }
        var reviveOffer by remember(run) { mutableStateOf(false) }
        BackHandler {
            when {
                race == null -> if (g.state != 0 || paused || !started) onExit() else doPause()
                g.state != 0 || !started -> onExit()
                else -> raceForfeit = true
            }
        }
        LaunchedEffect(route) { doPause() }
        var ended by remember(run) { mutableStateOf(false) }
        LaunchedEffect(run) { Preview.stop() }
        // V34: first-frame breadcrumb. Race preparation/countdown
        // already leave crumbs (Race.kt); this one proves the
        // game screen itself mounted and drew a frame, so a
        // native/OOM death with no crash.log still shows whether
        // it died preparing, counting down, or after first frame.
        LaunchedEffect(run) {
            withFrameNanos { }
            CrashLog.breadcrumb(ctx,
                "game first frame: ${l.name} race=${race != null}")
        }
        // R14-6b: results music is a nice-length loop of the song's loudest
        // section (the same pv_ start the home preview uses, set from
        // sections().maxBy{energy} in MainActivity; ~30% in as fallback),
        // NOT the remaining tail from where play stopped (97% played used to
        // loop the last 3%). ~26s window, faded in, faded around each loop
        // restart, and stopped on exit/retry (dispose + ResultPanel fade-out
        // + LaunchedEffect(run) above). Preview's own completion listener
        // also seeks back to this start if the window runs past the file end.
        // R15-4: keyed on appResumes too — MainActivity.onPause stops
        // Preview when the share sheet (or any backgrounding) pauses the
        // activity, and onResume bumps appResumes, so returning to results
        // restarts this loop faded-in instead of leaving it silent. Same
        // pattern as the home preview. Preview.play stops any prior player,
        // so a relaunch can never double up.
        LaunchedEffect(ended, appResumes, reviveOffer) {
            if (ended && !reviveOffer && race == null && sp.getBoolean("pv", true)) {
                val fileDur = l.p.dur
                val pvStart = sp.getFloat("pv_${l.name}", -1f).toDouble()
                var start = when {
                    pvStart >= 0 -> pvStart
                    else -> runCatching { sections(l.a).maxByOrNull { it.energy }?.start }.getOrNull()
                        ?: fileDur * .3
                }
                val window = 26.0
                // keep a full window where the song allows it; short songs
                // just loop from the top
                if (fileDur > window + 4) start = start.coerceIn(0.0, fileDur - window)
                else if (fileDur <= window) start = 0.0
                Preview.play(java.io.File(songDir(ctx), l.name), (start * 1000).toInt()); Preview.volume(0f)
                for (k in 1..12) { Preview.volume(k / 12f * .85f); delay(100) }
                while (true) {
                    delay(((window - 1.2).coerceAtLeast(4.0) * 1000).toLong())
                    for (k in 6 downTo 0) { Preview.volume(k / 6f * .85f); delay(100) }
                    Preview.restart()
                    for (k in 1..6) { Preview.volume(k / 6f * .85f); delay(100) }
                }
            }
        }
        DisposableEffect(Unit) { onDispose { Preview.stop() } }
        LaunchedEffect(l.name) { g.env = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { envelopeFor(ctx, java.io.File(songDir(ctx), l.name)) } }
        // V16 true rewind (Beatstar-style, uncapped): roll score/combo/
        // counts/fever/shield/multiplier back to the snapshot ~2s before
        // the pause point and let the replayed notes score again — once.
        // V25 (v11.14 port): no 3s silence countdown and no ghost/empty
        // already-played tiles. Resume first slides the tiles back 1.6s
        // over 600ms (smoothstep, panel hidden, input ignored), then the
        // music starts immediately (lead = 0) 1.6s of real song before
        // the snapshot point — that runway is free (freeUntil = snapAt),
        // already-played notes stay undrawn, and the replay tiles enter
        // naturally with the song playing.
        fun resume(revive: Boolean = false) {
            if (rewindFrom >= 0L) return
            pausedAt[0] = g.T
            // Roll back NOW, while T is still the pause point (the slide
            // is about to move T, and rewind() measures from T). Rolling
            // back first also makes the replay tiles solid during the
            // slide instead of done-but-drawn empties. T is put back to
            // the pause point so no interim frame draws the snap jump;
            // the frame loop then drives T through the slide.
            // Revive is not the pause rollback: pressed tiles stay
            // pressed and their score/combo are kept; only the
            // missed tile and unpressed tiles come back.
            snapAt[0] = if (revive) g.reviveRewind() else g.rewind(2.0)
            g.T = pausedAt[0]
            rewindSfx()
            rewindFrom = System.currentTimeMillis()
        }
        fun doResume() {
            // Snapshot time is in game-clock terms; the audio restart adds
            // the calibration offset back, exactly as the old resume did.
            // Near the song start (snapAt < 1.6) the audio clamps to 0 and
            // the runway is simply shorter — no silence padding.
            val at = max(0.0, snapAt[0] - 1.6) + offNow[0] / 1000.0
            val np = newPlayer(at, 0.0)
            if (np == null) return // stay paused, panel returns; no crash
            player?.release(); player = np
            runCatching { np.start() }; paused = false
        }
        // V12: quit/restart keep NO data — disposing a live run banks nothing.
        // V24: incoming call (audio-focus loss) and headphone unplug
        // (becoming-noisy) auto-pause the run; they never fail it.
        DisposableEffect(Unit) {
            onAppPause = { doPause() }
            val focus = AudioFocusGuard(ctx) { doPause() }
            focus.request()
            val noisy = registerNoisyReceiver(ctx) { doPause() }
            onDispose {
                onAppPause = null; player?.release()
                focus.abandon(); unregisterReceiverQuietly(ctx, noisy)
            }
        }
        // V28 race synced start: begin the player's 2s lead-in so
        // the music lands on the server instant on both phones.
        // Late (slow clock estimate / reconnect): shorten the
        // lead, then skip into the song — never restart the count.
        // V31 idempotent, guarded synced start: a duplicate
        // start event (startAtWallMs re-emitted, effect
        // relaunched) can never create a second player or
        // restart the count; an AudioTrack allocation failure
        // retries once, then reports plain failure to Race.kt
        // instead of crashing at both-ready.
        var raceStarting by remember { mutableStateOf(false) }
        LaunchedEffect(race?.startAtWallMs) {
            val r = race ?: return@LaunchedEffect
            if (started || raceStarting) return@LaunchedEffect
            raceStarting = true
            try {
                val wait = r.startAtWallMs - 2000 - System.currentTimeMillis()
                if (wait > 0) delay(wait)
                var attempt = 0
                while (!started) {
                    attempt++
                    val lateMs = System.currentTimeMillis() -
                        (r.startAtWallMs - 2000)
                    val lead = (2.0 - lateMs / 1000.0).coerceIn(0.0, 2.0)
                    val startSec = (lateMs / 1000.0 - 2.0).coerceAtLeast(0.0)
                    val np = newPlayer(startSec, lead)
                    if (np != null &&
                        runCatching { np.start() }.isSuccess) {
                        player?.release(); player = np; started = true
                    } else {
                        np?.release()
                        if (attempt >= 2) {
                            runCatching { r.onFailed() }
                            return@LaunchedEffect
                        }
                        delay(500) // let async track release land
                    }
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (!started) runCatching { r.onFailed() }
            } finally {
                raceStarting = false
            }
        }
        // Live score/combo broadcast beat (Race.kt throttles the
        // actual send); one last send carries the final state.
        LaunchedEffect(started, race) {
            val r = race ?: return@LaunchedEffect
            while (started) {
                r.onProgress(g.shown.toInt(), g.combo, g.state)
                if (g.state != 0) break
                delay(250)
            }
        }
        var frameFailed by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { while (true) withFrameNanos { ns -> if (rewindFrom >= 0L) { val pr = ((System.currentTimeMillis() - rewindFrom) / 600f).coerceIn(0f, 1f); g.T = pausedAt[0] - (pausedAt[0] - (snapAt[0] - 1.6)) * (pr * pr * (3f - 2f * pr)); if (pr >= 1f) { rewindFrom = -1L; doResume() } }; if (race == null && g.state == 2 && reviveOffer && g.failWallAt > 0L) { val pr = ((android.os.SystemClock.uptimeMillis() - g.failWallAt) / 650f).coerceIn(0f, 1f); val ease = 1f - (1f - pr) * (1f - pr) * (1f - pr); g.T = g.failAt + .28 * ease }; if (started && !paused && !lessonWaiting && !lessonGoodJob && g.state == 0) { val pl = player; if (pl != null) { try { val gt = pl.time(System.nanoTime()) - off / 1000.0; val ln = if (l.tutorial && lessonIdx < TUTORIAL_LESSONS) lessonNote() else null; if (ln != null && (ln.done || ln.held)) { lessonIdx++; g.update(gt) } else if (ln != null && gt >= ln.t) { pl.pause(); g.T = ln.t; lessonWaiting = true } else g.update(gt); val left = a.dur - g.T; pl.gain(if (left < 4.0) (left / 4.0).toFloat().coerceIn(0f, 1f) else 1f) } catch (e: Throwable) { if (!frameFailed) { frameFailed = true; if (race != null) runCatching { race.onFailed() } else doPause() } } } }; if (g.state != 0) ended = true; tick = ns } }
        // Banking a terminal run, shared by complete / race fail /
        // revive-declined fail so every path banks exactly once,
        // exactly as before V30.
        fun bankTerminal() {
            val s = starsOf(g.score / g.mx, l.tier)
            // miss-fail banks score/stars too (Beatstar rule); only quit/restart bank nothing
            saveBest(s); onResult(s, g.state == 2, playCriteriaMet(g.T, l.a.dur))
            race?.onFinish(g)
        }
        LaunchedEffect(g.state) {
            if (g.state == 0) return@LaunchedEffect
            // V30 revive: personal miss-fail offers Groove Coin
            // revive first (shield already consumed by the miss
            // rule before this point). Nothing banks until the
            // player declines. Race never offers revive.
            // V31: no hard cut — the miss lands, tiles ease-stop
            // (frame loop drift) and the music fades out over
            // ~550ms while the panel fades/scales in. Accept
            // still rewind-resumes, decline still banks.
            if (l.tutorial) {
                player?.pause(); markTutorialDone(sp)
            } else if (race == null && g.state == 2) {
                reviveOffer = true
                val dying = player
                for (step in 1..11) {
                    val left = 1f - step / 11f
                    dying?.gain(left * left); delay(50)
                }
                dying?.gain(0f); dying?.pause(); dying?.gain(1f)
            } else {
                player?.pause(); if (g.state == 1) Sfx.play("complete", .7f) // completion transition into results (kept; old results SFX are out)
                bankTerminal()
            }
        }
        Box(Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent()
                    for (c in e.changes) {
                        if (c.isConsumed) continue // pause button etc. — never an empty-tap miss
                        val id = c.id.value; val t = (player?.time(c.uptimeMillis * 1_000_000L) ?: -2.0) - off / 1000.0
                        // R13-2/V17: the fever bar is display-only and fever is
                        // automatic-only. A press in its strip is ignored BEFORE
                        // lane mapping, so it can never read as a right-lane
                        // empty tap and waste/fail the shield. V17 root-cause
                        // fix: the V16 strip was 72 raw px (~26dp) — narrower
                        // than a finger and narrower than the drawn label /
                        // crackle reach — so natural thumb taps landed outside
                        // it. The strip is now 64dp with dp margins, and the
                        // pointer id stays excluded until release. Right-lane
                        // pad taps below .70H work as normal (padY is .72H).
                        // R19: pause sits on the LEFT edge centred ~.60H —
                        // raised clear of the left tap pad (~.72H), still
                        // thumb-reachable. This exclusion zone is centred on
                        // exactly that spot (48dp button + finger margin), so
                        // a tap in it can never read as a lane tap or a fail.
                        val stripPx = 64.dp.toPx()
                        val onFeverBar = c.position.x >= size.width - stripPx &&
                            c.position.y >= size.height * FeverBar.TOP - 24.dp.toPx() &&
                            c.position.y <= size.height * FeverBar.BOT + 16.dp.toPx()
                        val onPauseZone = c.position.x <= 72.dp.toPx() &&
                            abs(c.position.y - size.height * .60f) <= 36.dp.toPx()
                        val xf = c.position.x / size.width
                        val yf = c.position.y / size.height
                        if (lessonWaiting && l.tutorial) {
                            val n = lessonNote()
                            val onTile = n != null &&
                                abs(xf - (.5f + (n.lane - 1) * .315f)) <= .20f &&
                                yf in .48f.. .92f
                            if (c.pressed && !c.previousPressed) {
                                if (n != null && onTile) when {
                                    n.dur > 0 -> { lessonHoldId = id; lessonHoldAt = System.currentTimeMillis() }
                                    n.sw > 0 -> { lessonSwipeId = id; lessonSwipeFrom[0] = c.position.x; lessonSwipeFrom[1] = c.position.y }
                                    else -> { g.tap(n.lane, id, g.T, c.position.x, c.position.y, xf, yf); completeLesson() }
                                }
                            } else if (c.pressed && n != null && n.sw > 0 && id == lessonSwipeId) {
                                val dx = c.position.x - lessonSwipeFrom[0]
                                val dy = c.position.y - lessonSwipeFrom[1]
                                val (ux, uy) = SWIPE[n.sw.coerceIn(0, SWIPE.lastIndex)]
                                val len = sqrt(dx * dx + dy * dy)
                                if (len > size.width * .06f &&
                                    (dx * ux + dy * uy) / len > .8f) {
                                    g.tap(n.lane, id, g.T, lessonSwipeFrom[0], lessonSwipeFrom[1],
                                        lessonSwipeFrom[0] / size.width, lessonSwipeFrom[1] / size.height)
                                    g.move(id, c.position.x, c.position.y, size.width * .06f, xf, yf)
                                    completeLesson()
                                }
                            } else if (!c.pressed && c.previousPressed) {
                                if (id == lessonHoldId) lessonHoldId = -1L
                                if (id == lessonSwipeId) lessonSwipeId = -1L
                            }
                        } else if (c.pressed && !c.previousPressed) {
                            // A tile under the fever bar / pause zone is
                            // still a tile: exclusion only applies when
                            // the finger is NOT on a tile.
                            if ((onFeverBar || onPauseZone) && !g.hasTileAt(t, xf, yf)) excludedPointers.add(id)
                            else if (!paused && !lessonGoodJob && g.state == 0) g.tap((xf * 3).toInt().coerceIn(0, 2), id, t, c.position.x, c.position.y, xf, yf)
                        }
                        else if (c.pressed && !paused && g.state == 0 && id !in excludedPointers) g.move(id, c.position.x, c.position.y, size.width * .06f, xf, yf)
                        else if (!c.pressed && c.previousPressed) {
                            if (id in excludedPointers) excludedPointers.remove(id)
                            else if (!paused && g.state == 0) g.rel(id, t)
                        }
                    }
                }
            }
        }) {
            Canvas(Modifier.fillMaxSize()) { @Suppress("UNUSED_VARIABLE") val t = tick; V13Render.noteSkin = v13NoteSkinId(sp); V13Render.comboFx = v13ComboFxId(sp); V13Render.judge = v13JudgeId(sp); runCatching { drawGame(g, a, l.th) } }
            // V17 (R17): pause moved from top-right (far from the thumb) to
            // the left edge. R19: centred ~.60H — raised clear of the left
            // tap pad (~.72H; at .665H it overlapped the pad), still
            // thumb-reachable and clear of the fever bar on the right.
            // 48dp glass circle; its tap is consumed here and the matching
            // zone is excluded in the pointer handler above, so it can
            // never read as a lane tap or a fail.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                Box(Modifier.offset(x = 12.dp, y = maxHeight * .60f - 24.dp)
                    .size(48.dp).clip(CircleShape)
                    // V34 bright: deep frosted song tint (.84-.94),
                    // never the washed white disc the cream "II"
                    // vanished into; ~5.3:1 even over the white
                    // rack. Dark keeps its black glass + border.
                    .then(if (Mat.light) Modifier.gameSurface(Mat.Burgundy.copy(alpha = .88f), radius = 24.dp)
                        else Modifier.background(Color.Black.copy(alpha = .42f))
                            .border(2.dp, Mat.Cream.copy(alpha = .85f), CircleShape))
                    .clickable { if (race != null) { if (started && g.state == 0) raceForfeit = true } else doPause() }, Alignment.Center) {
                    Text("II", color = Mat.Cream, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                }
            }
            // panel hides for the 600ms slide-back; no countdown number —
            // the tiles and the music are the cue (V25)
            if (paused && rewindFrom < 0L) PausePanel(l, off, onOffset, { resume() }, { run++ }, onExit)
            if (l.tutorial && started && g.state == 0) TutorialPrompt(g, lessonGoodJob)
            if (race == null && !started) StartPanel(l, sp, { Sfx.play("button", .55f); val np = player ?: newPlayer(0.0, 2.0); if (np != null && runCatching { np.start() }.isSuccess) { player = np; started = true } }, onExit, { startPaused = true })
            if (race == null && !started && startPaused) PausePanel(l, off, onOffset,
                { startPaused = false }, { startPaused = false }, onExit)
            if (race != null) RaceGameOverlay(l, g, race, started, tick)
            if (race != null && raceForfeit && g.state == 0) {
                // Clock keeps running behind this confirm — deciding
                // slowly is itself the cost, never an advantage.
                Box(Modifier.fillMaxSize().background(
                        (if (Mat.light) Mat.Plum else Color.Black)
                            .copy(alpha = if (Mat.light) .38f else .72f))
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                    Alignment.Center) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .background(Color.Black.copy(alpha = .42f))
                        .border(1.dp, Mat.Cream.copy(alpha = .22f), RoundedCornerShape(28.dp))
                        .padding(horizontal = 22.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("QUIT RACE?", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.Medium,
                            fontSize = 30.sp, letterSpacing = 2.sp)
                        Text("Race clock keeps running",
                            color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp,
                            modifier = Modifier.padding(top = 6.dp))
                        Spacer(Modifier.height(18.dp))
                        Pill("Quit race", Modifier.fillMaxWidth(), true) {
                            raceForfeit = false; race.onForfeit(g)
                        }
                        Spacer(Modifier.height(10.dp))
                        Pill("Keep playing", Modifier.fillMaxWidth(), false) {
                            raceForfeit = false
                        }
                    }
                }
            }
            if (race != null && g.state != 0) {
                // Banked. Spectate the opponent's live score until
                // the winner lands; Quit only leaves the spectate.
                Box(Modifier.fillMaxSize().statusBarsPadding()
                    .navigationBarsPadding().padding(20.dp),
                    Alignment.BottomCenter) {
                    Column(Modifier.fillMaxWidth()
                        .gameSurface(Mat.Panel, radius = 24.dp)
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (g.state == 2) "FAILED" else "FINISHED",
                            color = if (g.state == 2) (if (Mat.light) Color(0xFFFFD166) else Color(0xFFFF8A8A)) else Mat.Rose,
                            fontFamily = Display, fontSize = 14.sp, letterSpacing = 4.sp)
                        Text("%,d".format(g.shown.toInt()), color = Mat.Cream,
                            fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 44.sp)
                        Text(
                            when (race.opponent.state) {
                                1 -> "${race.opponent.name} finished · %,d".format(race.opponent.score)
                                2 -> "${race.opponent.name} failed · %,d".format(race.opponent.score)
                                3 -> "${race.opponent.name} quit"
                                else -> if (race.opponent.present)
                                    "Waiting for ${race.opponent.name} · %,d".format(race.opponent.score)
                                    else "${race.opponent.name} disconnected"
                            },
                            color = Mat.Cream.copy(alpha = .9f), fontSize = 14.sp,
                            fontWeight = FontWeight.Medium, maxLines = 2,
                            textAlign = TextAlign.Center)
                        Spacer(Modifier.height(14.dp))
                        Pill("Quit", Modifier.fillMaxWidth(), false, onExit)
                    }
                }
            }
            if (race == null && reviveOffer && g.state == 2) RevivePanel(
                sp, g.shown.toInt(), revives,
                onRevive = {
                    // Coins already deducted by the panel. Same
                    // 600ms slide-back and immediate music as the
                    // pause resume, but no state rollback: pressed
                    // tiles stay pressed, score/combo kept, only
                    // the missed + unpressed tiles return.
                    revives++
                    reviveOffer = false
                    ended = false
                    paused = true
                    resume(revive = true)
                },
                onDecline = {
                    reviveOffer = false
                    g.T = g.failAt // undo the ease-stop display drift
                    bankTerminal()
                })
            if (l.tutorial && g.state != 0) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f))
                    .padding(horizontal = 28.dp), Alignment.Center) {
                    Column(Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(28.dp)).background(Color.Black.copy(alpha = .42f))
                        .padding(horizontal = 22.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("YOU'RE READY", color = Mat.Cream, fontFamily = Display,
                            fontWeight = FontWeight.Medium, fontSize = 28.sp, letterSpacing = 2.sp)
                        Text("Tap, hold, swipe. Fill fever for a shield.",
                            color = Mat.Cream.copy(alpha = .85f), fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 8.dp, bottom = 18.dp))
                        Pill("Play the full song", Modifier.fillMaxWidth(), true, onExit)
                    }
                }
            } else if (race == null && !reviveOffer && g.state != 0) FadeIn { ResultPanel(l, g, g.state == 2, prevBest, sp, { run++ }, onOffset, onExit) }
        }
    }
}


/** V28 race in-game overlay: opponent bar (both scores/combos as
 *  fractions of the tier cap) + the synced countdown. Display
 *  only — no pointer handling, so lane taps pass straight
 *  through; Mat tokens keep it readable in light and dark. */
@Composable fun RaceGameOverlay(
    l: Launch, g: Game, race: RaceHooks, started: Boolean,
    @Suppress("UNUSED_PARAMETER") tick: Long,
) {
    val opp = race.opponent
    // Slim corner panel: the disc/score owns top-centre and the
    // fever bar the right edge, so the race bar lives top-left
    // over the equaliser margin, clear of lanes and pads.
    Column(Modifier.statusBarsPadding()
        .padding(start = 10.dp, top = 8.dp).width(172.dp)
        .gameSurface(Mat.Panel, radius = 16.dp)
        .padding(horizontal = 12.dp, vertical = 9.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween,
            Alignment.CenterVertically) {
            Text("YOU", color = Mat.Rose, fontFamily = Display,
                fontSize = 10.sp, letterSpacing = 2.sp)
            Text("%,d".format(g.shown.toInt()), color = Mat.Cream,
                fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 15.sp)
        }
        Spacer(Modifier.height(3.dp))
        GameBar((g.shown / l.max).toFloat().coerceIn(0f, 1f),
            Modifier.fillMaxWidth(), height = 7.dp)
        Spacer(Modifier.height(7.dp))
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween,
            Alignment.CenterVertically) {
            Text(opp.name.uppercase(), color = Mat.Cream.copy(alpha = .85f),
                fontFamily = Display, fontSize = 10.sp, letterSpacing = 1.sp,
                maxLines = 1, modifier = Modifier.weight(1f))
            Text(
                when {
                    opp.state == 3 -> "QUIT"
                    opp.state == 2 -> "FAILED"
                    opp.state == 1 -> "FINISHED"
                    !opp.present -> "OFFLINE"
                    else -> "%,d".format(opp.score)
                },
                color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
        Spacer(Modifier.height(3.dp))
        GameBar((opp.score.toFloat() / l.max).coerceIn(0f, 1f),
            Modifier.fillMaxWidth(), color = Mat.Gold, height = 7.dp)
        if (opp.state == 0 && opp.combo > 1) Text(
            "${opp.name} x${opp.combo} combo",
            color = Mat.Cream.copy(alpha = .82f), fontSize = 11.sp,
            fontWeight = FontWeight.Medium, maxLines = 1,
            modifier = Modifier.padding(top = 5.dp))
    }
    // Synced countdown to the music itself (startAt), then the
    // lead-in tiles are already travelling — no extra silence.
    val remainMs = race.startAtWallMs - System.currentTimeMillis()
    if (remainMs > 0) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.gameSurface(Mat.Panel, radius = 28.dp)
                    .padding(horizontal = 34.dp, vertical = 24.dp)) {
                Text(l.title, color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.Medium,
                    fontSize = 20.sp, maxLines = 2, textAlign = TextAlign.Center)
                Text("vs ${opp.name}", color = Mat.Rose, fontSize = 14.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1,
                    modifier = Modifier.padding(top = 4.dp))
                Text("${((remainMs + 999) / 1000).coerceIn(1, 9)}",
                    color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 76.sp,
                    modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable fun ResultPanel(l: Launch, g: Game, failed: Boolean, prevBest: Int, sp: SharedPreferences, onAgain: () -> Unit, onApply: (Int) -> Unit, onExit: () -> Unit) {
    val ctx = LocalContext.current; val thumb = remember(l.name) { loadThumb(ctx, l.name) }; val accent = l.th.stages[0]
    val pct = (g.score / g.mx).coerceIn(0.0, 1.0)
    // each unlock is its own standalone card (item 19) — never merged into one line
    var news by remember { mutableStateOf<List<Triple<String, String, String>>>(emptyList()) }
    var levelUp by remember { mutableIntStateOf(0) }
    // Banking: history logs both endings; a miss-fail banks score/stars
    // (saveBest in GameScreen) plus any fever XP, but daily/record/XP-base
    // rewards stay completion-only. Quit/restart never reach this panel.
    LaunchedEffect(Unit) { val lv = level(sp); val tr = tiers(sp); val sb = sp.getStringSet("sec", emptySet()).orEmpty().size
        bankResult(ctx, sp, l, g, prevBest)
val fresh = runCatching { AchEngine.evaluate(HistoryDb.get(ctx), System.currentTimeMillis(), sp) }.getOrDefault(emptyList()); news = buildList {
            if (prevBest > 0 && g.shown.toInt() > prevBest) add(Triple("crown", "Personal Best", "%,d".format(g.shown.toInt())))
            if (level(sp) > lv) { levelUp = level(sp); add(Triple("upgrade", "Level Up", "Level ${level(sp)}")) }
            // R15: no explanation lines on results — no fever XP text, no
            // trophy/secret/shield gloss. Cards are title (+ essential
            // value where there is one) only; empty sub renders nothing.
            if (g.shieldUsed) add(Triple("shield", "Shield Save", ""))
            else if (g.shieldArmed && g.feverBonusXp > 0) add(Triple("shield", "Shield Unspent", ""))
            if (tiers(sp) != tr) add(Triple("trophy", "New Trophy", ""))
            if (sp.getStringSet("sec", emptySet()).orEmpty().size > sb) add(Triple("key", "Secret Badge", ""))
            fresh.forEach { x -> add(Triple(x.def.icon, x.def.name, Ach.labelOf(x.def, x.tier))) }
        } }
    val sc = g.shown.toInt(); val stars = starsOf(pct, l.tier)
    val medal = StatMath.medalOf(pct)
    // R12-6: old results SFX (fanfare/unlock) are out entirely — the only
    // end-of-song sound is the completion transition in GameScreen.
    val won = remember { badgesFor(g, failed).also { b -> if (b.isNotEmpty()) sp.edit().putStringSet("bdg_${l.name}", b.toSet() + sp.getStringSet("bdg_${l.name}", emptySet()).orEmpty()).apply() } }
    val art = remember(l.name) { coverBitmap(java.io.File(songDir(ctx), l.name), 512)?.asImageBitmap() ?: thumb }
    val ms = frameMs(); val gold = Mat.Gold
    val ring = if (failed) Color(0xFFFF5C5C)
        else if (Mat.light) Color.White else lerp(accent, Color.White, .35f)
    Box(Modifier.fillMaxSize().background(
        // V32 bright: saturated song colour, white text
        if (Mat.light) brightBrush(accent)
        else Brush.verticalGradient(listOf(lerp(accent, Color.Black, .45f), lerp(accent, Color.Black, .85f), Color(0xFF05060A)))
    ).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).gameSurface(Mat.PanelHi, radius = 26.dp), Alignment.Center) {
                    if (art != null) Image(art, null, Modifier.size(46.dp).clip(CircleShape), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    else ChunkyIcon("disc", Mat.Rose, 30.dp)
                }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(l.title, color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 19.sp, maxLines = 2, lineHeight = 23.sp)
                    Text(l.artist, color = Mat.Cream.copy(alpha = .9f), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2)
                }
                GameChip(TIER_NAMES[l.tier], selected = true) {}
            }
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val r = size.minDimension / 2 - 18f; val c = center
                    if (heroIsCassette(sp)) {
                        // R20: cassette hero has NO circle ring/glow around
                        // it, and sits lifted in its box so its bottom edge
                        // never touches the score below.
                        // width capped by box height too, so a short hero
                        // box (earned cards below) can never spill the
                        // cassette over the score.
                        cassetteDraw(cassetteId(sp), c.x, c.y - size.height * .04f,
                            min(size.width * .92f, (size.height - 28f).coerceAtLeast(80f) * 1.6f), art,
                            (ms % 3600) * .1f, pct.toFloat(), l.title, accent, artist = l.artist)
                        return@Canvas
                    }
                    for (k in 3 downTo 1) drawCircle(ring.copy(alpha = .07f), r + k * 6f, c)
                    vinylDraw(vinylId(sp), r, c, art)
                    for (k in 1..9) drawCircle(Mat.Cream.copy(alpha = .10f), r * (.64f + k * .035f), c, style = Stroke(2f))
                    rotate((ms % 6000) * .06f, c) {
                        val lr = r * .62f; val path = Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, lr)) }
                        clipPath(path) { art?.let { drawImage(it, dstOffset = androidx.compose.ui.unit.IntOffset((c.x - lr).toInt(), (c.y - lr).toInt()), dstSize = androidx.compose.ui.unit.IntSize((lr * 2).toInt(), (lr * 2).toInt())) } ?: drawCircle(accent, lr, c) }
                        for (k in 0..1) drawArc(Mat.Cream.copy(alpha = .12f), k * 180f - 20f, 40f, true, Offset(c.x - r, c.y - r), Size(r * 2, r * 2))
                    }
                    drawCircle(Color(0xFF0B0B0E), r * .05f, c)
                    drawArc(Mat.Cream.copy(alpha = .18f), -90f, 360f, false, Offset(c.x - r - 8f, c.y - r - 8f), Size((r + 8f) * 2, (r + 8f) * 2), style = Stroke(10f))
                    drawArc(ring, -90f, 360f * pct.toFloat(), false, Offset(c.x - r - 8f, c.y - r - 8f), Size((r + 8f) * 2, (r + 8f) * 2), style = Stroke(10f, cap = StrokeCap.Round))
                }
                // R15-2/V16: medal disc when earned, else the score % —
                // the ONLY percentage on results (the THROUGH % is gone),
                // labelled SCORE. The ring is this same score %.
                Box(Modifier.align(Alignment.BottomEnd).size(82.dp).gameSurface(if (medal > 0) Mat.Gold else ring, radius = 41.dp), Alignment.Center) {
                    if (medal > 0) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ChunkyIcon("medal", Color(0xFF3A0A17), 34.dp)
                        Text(StatMath.medalName(medal).uppercase(), color = Color(0xFF3A0A17), fontFamily = Display, fontSize = 9.sp, lineHeight = 11.sp, letterSpacing = 1.sp, maxLines = 2, textAlign = TextAlign.Center)
                    } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("${(pct * 100).toInt()}%", color = Color(0xFF0B0B0E), fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 27.sp, lineHeight = 29.sp)
                        Text("SCORE", color = Color(0xFF0B0B0E).copy(alpha = .75f), fontFamily = Display, fontSize = 9.sp, letterSpacing = 2.sp)
                    }
                }
            }
            Spacer(Modifier.height(if (heroIsCassette(sp)) 20.dp else 6.dp))
            // V16: one percentage only (the SCORE badge) — no THROUGH %
            // beside it on the failed screen, no explanation line either.
            if (failed) {
                Text("FAILED", color = if (Mat.light) Color(0xFFFFD166) else Color(0xFFFF8A8A), fontFamily = Display, fontSize = 15.sp, letterSpacing = 6.sp)
            } else Text(if (medal > 0) StatMath.medalName(medal).uppercase() else RANKS[stars].uppercase(),
                // V29: Blush is for dark/burgundy surfaces only —
                // DIAMOND PERFECT was faint pink on the light base
                color = if (Mat.light) Mat.Rose else Blush,
                fontFamily = Display, fontSize = 13.sp, letterSpacing = 5.sp)
            Text("%,d".format(sc), color = Mat.Cream, fontFamily = Agu, fontSize = 62.sp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (sc > prevBest) GameSticker("New Best", color = Mat.Gold, textColor = Mat.Plum, tilt = -4f)
                else if (prevBest > 0) Text("BEST %,d".format(prevBest), color = Mat.Cream.copy(alpha = .88f), fontWeight = FontWeight.Medium, fontSize = 12.sp, letterSpacing = 2.sp)
                Stars(stars, 22.sp)
            }
            // R15: no next-star / next-medal explanation line.
            Row(Modifier.padding(top = 12.dp).fillMaxWidth().gameSurface(Mat.Panel, radius = 18.dp).padding(vertical = 12.dp), Arrangement.SpaceEvenly) {
                listOf("PERFECT+" to g.cnt[5], "PERFECT" to (g.cnt[0] - g.cnt[5]), "GREAT" to g.cnt[1], "MISSED" to g.cnt[3], "COMBO" to g.maxC).forEach { (n, v) ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("$v", color = if (n == "MISSED" && v > 0) Color(0xFFFF5A5A) else Color.White, fontFamily = Display, fontSize = 22.sp)
                        Text(n, color = if (n == "MISSED" && v > 0) Color(0xFFFF5A5A) else Mat.Cream.copy(alpha = .85f), fontWeight = FontWeight.Medium, fontSize = 10.sp, letterSpacing = 1.sp)
                    }
                }
            }
            val earnedCards = news + won.map { Triple(BADGES.firstOrNull { b -> b.first == it }?.third ?: "medal", it, "") }
            if (earnedCards.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                CardCarousel(earnedCards, height = 92.dp, sidePadding = 64.dp) { (ic, title, sub), centre ->
                    Row(Modifier.fillMaxWidth().gameSurface(Mat.PanelHi, radius = 18.dp).padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp).gameSurface(Mat.Gold, radius = 24.dp), Alignment.Center) {
                            ChunkyIcon(ic, Color(0xFF3A0A17), 28.dp)
                        }
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(title, color = Mat.Cream, fontFamily = Display, fontSize = 15.sp, maxLines = 2)
                            if (sub.isNotEmpty()) Text(sub, color = Mat.Rose, fontSize = 11.sp, letterSpacing = 1.sp, maxLines = 2)
                        }
                    }
                }
            }
            // R15: no weak-section tip, no calibrate tip on results.
            var board by remember { mutableStateOf<String?>(null) }
            Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(10.dp)) {
                if (!failed) GameButton("Share", Modifier.width(150.dp), color = Mat.PanelHi, textColor = Mat.Cream, iconKind = "share") {
                    // Restored old split share card (V13.kt):
                    // sharp cover / blurred panel, medal + stars
                    // as icons, username once.
                    vSplitShareResults(ctx, l.name, l.title, l.artist, sc, stars, TIER_NAMES[l.tier], sp.getInt("frame", 0), medal)
                }
                if (Backend.configured(sp)) GameButton("Leaderboard", Modifier.width(170.dp), color = Mat.PanelHi, textColor = Mat.Cream, iconKind = "trophy") {
                    board = "Loading…"
                    Thread {
                        board = try {
                            val key = Backend.songKey(l.title, l.artist, l.p.dur)
                            val gl = Backend.leaderboard(sp, key, "global")
                            val fr = Backend.leaderboard(sp, key, "friends")
                            fun rows(j: org.json.JSONObject): String {
                                val top = j.optJSONArray("top") ?: org.json.JSONArray()
                                if (top.length() == 0) return "No scores yet"
                                return (0 until top.length()).joinToString("\n") { i ->
                                    val r = top.optJSONObject(i) ?: org.json.JSONObject()
                                    "${r.optInt("rank")}. ${r.optString("username")}  ${"%,d".format(r.optInt("score"))}${if (r.optBoolean("is_me")) "  (you)" else ""}"
                                }
                            }
                            "GLOBAL\n${rows(gl)}\n\nFRIENDS\n${rows(fr)}"
                        } catch (e: Exception) { "Offline" }
                    }.start()
                }
            }
            board?.let { txt ->
                // R20: frosted blurred-cover panel like the other popups —
                // never a plain panel floating in a black void. Back and
                // tap-outside both close it (GameDialog), never the app.
                GameDialog(onDismiss = { board = null }, blurArt = art) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ChunkyIcon("trophy", Mat.Gold, 26.dp)
                        Text("LEADERBOARD", color = Mat.Cream, fontFamily = Display,
                            fontSize = 16.sp, letterSpacing = 2.sp,
                            modifier = Modifier.padding(start = 10.dp).weight(1f))
                        GameChip(TIER_NAMES[l.tier], selected = true) {}
                    }
                    Text(l.title, color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 18.sp,
                        lineHeight = 22.sp, modifier = Modifier.padding(top = 10.dp))
                    Text(l.artist, color = Mat.Cream.copy(alpha = .9f), fontSize = 13.sp,
                        fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(14.dp))
                    if (txt == "Loading…" || txt == "Offline") {
                        Text(txt, color = Mat.Cream, fontFamily = Display, fontSize = 15.sp,
                            letterSpacing = 1.sp,
                            modifier = Modifier.fillMaxWidth()
                                .gameSurface(Mat.Cream.copy(alpha = .12f), radius = 16.dp)
                                .padding(horizontal = 16.dp, vertical = 18.dp),
                            textAlign = TextAlign.Center)
                    } else Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                        txt.lines().forEach { line ->
                        when {
                            line.isBlank() -> Spacer(Modifier.height(12.dp))
                            line == "GLOBAL" || line == "FRIENDS" ->
                                Text(line, color = Mat.Rose, fontFamily = Display, fontSize = 12.sp,
                                    letterSpacing = 3.sp, modifier = Modifier.padding(bottom = 6.dp))
                            else -> Text(line, color = Mat.Cream, fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                                    .gameSurface(Mat.Cream.copy(alpha = .12f), radius = 14.dp)
                                    .padding(horizontal = 14.dp, vertical = 10.dp))
                        }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Pill("Close", Modifier.fillMaxWidth(), true) { board = null }
                }
            }
            if (!failed && !sp.getBoolean("gh_star_prompted", false)) {
                var showStar by remember { mutableStateOf(true) }
                if (showStar) Row(Modifier.padding(top = 12.dp).fillMaxWidth()
                    .gameSurface(Mat.Panel, radius = 18.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ChunkyIcon("star", Mat.Gold, 26.dp)
                    Text("Enjoying the beta? Star AfroTap on GitHub",
                        color = Mat.Cream, fontWeight = FontWeight.Medium,
                        fontSize = 14.sp, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
                    GameChip("Star", selected = true) {
                        sp.edit().putBoolean("gh_star_prompted", true).apply(); showStar = false
                        runCatching { ctx.startActivity(android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("https://github.com/aburosinzu/afrotap"))) }
                    }
                    GameChip("Later", selected = false) {
                        sp.edit().putBoolean("gh_star_prompted", true).apply(); showStar = false
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            // R14-6b: fade the results loop out and stop it before retry /
            // exit, so it never bleeds into the next run or the home preview
            // (which restarts Preview itself once back home).
            val leaveScope = androidx.compose.runtime.rememberCoroutineScope()
            fun leave(action: () -> Unit) {
                leaveScope.launch {
                    for (k in 3 downTo 0) { Preview.volume(k / 3f * .85f); delay(60) }
                    Preview.stop(); action()
                }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp)) {
                Pill(if (failed) "Retry" else "Replay", Modifier.weight(1f), failed) { leave(onAgain) }
                Pill(if (failed) "Quit" else "Continue", Modifier.weight(1f), !failed) { leave(onExit) }
            }
        }
        // R7-1 Kenney particle burst over the results (one-shot, then gone)
        if (!failed) ParticleBurst(Modifier.fillMaxSize(), seed = sc)
        // V11 level-up ceremony: pop overlay, tap or 2.5s to dismiss
        if (levelUp > 0) {
            var show by remember(levelUp) { mutableStateOf(true) }
            LaunchedEffect(levelUp) { delay(2500); show = false }
            if (show) {
                val popScale = remember(levelUp) { androidx.compose.animation.core.Animatable(.6f) }
                LaunchedEffect(levelUp) { popScale.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = .45f, stiffness = 220f)) }
                Box(Modifier.fillMaxSize().background(
                        (if (Mat.light) Color.White else Color.Black).copy(alpha = if (Mat.light) .88f else .55f)
                    ).clickable { show = false }, Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.graphicsLayer { scaleX = popScale.value; scaleY = popScale.value }) {
                        ChunkyIcon("upgrade", Mat.Gold, 72.dp)
                        Text("LEVEL UP", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 54.sp, letterSpacing = 3.sp)
                        Text("Level $levelUp", color = Mat.Rose, fontFamily = Display, fontSize = 20.sp, letterSpacing = 2.sp)
                    }
                    ParticleBurst(Modifier.fillMaxSize(), seed = levelUp * 13)
                }
            }
        }
    }
}

/**
 * Start scene: song disc centred in its circle up top, preset
 * tiles sitting on the Perfect line (lanes 0 and 2). The song
 * starts only when BOTH preset tiles are pressed together —
 * "Press both tiles" is the prompt, and it lights up if a single
 * tap (or a wait) shows the player has not got it yet. One-hand
 * mode (accessibility) starts on either tile instead.
 */
@Composable fun StartPanel(l: Launch, sp: SharedPreferences, onStart: () -> Unit, onExit: () -> Unit, onPause: () -> Unit = {}) {
    val art = l.th.cover
    val best = readBest(sp, l.name, l.tier, l.max)?.split("|")
    val oneHand = !sp.getBoolean("two", true)
    val held = remember { mutableStateMapOf<Long, Int>() }
    var fired by remember { mutableStateOf(false) }
    var hintLit by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(2500); hintLit = true }
    fun fire() { if (!fired) { fired = true; onStart() } }
    BoxWithConstraints(Modifier.fillMaxSize()
        .background(Color.Black.copy(alpha = .38f))) {
        Box(Modifier.fillMaxSize().pointerInput(oneHand) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent()
                    for (c in e.changes) {
                        if (c.isConsumed) continue // Back pill
                        val tileW = size.width * .27f; val tileH = tileW * .72f
                        val cy = size.height * .72f
                        val lane = listOf(0, 2).firstOrNull { ln ->
                            val cx = size.width * (.5f + (ln - 1) * .315f)
                            abs(c.position.x - cx) <= tileW / 2 + 24f &&
                                abs(c.position.y - cy) <= tileH / 2 + 24f
                        }
                        if (c.pressed && !c.previousPressed) {
                            if (lane != null) {
                                held[c.id.value] = lane
                                if (oneHand || held.values.toSet().containsAll(listOf(0, 2))) fire()
                            } else if (c.position.y < size.height * .86f) hintLit = true
                        } else if (!c.pressed && c.previousPressed) {
                            if (held.remove(c.id.value) != null && !fired) hintLit = true
                        }
                        c.consume()
                    }
                }
            }
        })
        // disc centred exactly in the game-canvas circle
        // (centre .50W/.10H, radius .21W) — restored opaque so
        // it cannot vanish under the dim overlay again
        val discD = maxWidth * .42f
        Box(Modifier.offset(x = maxWidth * .29f, y = maxHeight * .10f - discD / 2)
            .size(discD).clip(CircleShape)
            .background(Brush.radialGradient(listOf(
                lerp(l.th.stages[0], Color.White, .25f),
                lerp(l.th.stages[0], Color.Black, .55f))))
            .border(3.dp, Mat.Cream.copy(alpha = .85f), CircleShape)) {
            if (art != null) Image(art, null, Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop)
            // vinyl grooves + centre hole over the cover
            Canvas(Modifier.fillMaxSize()) {
                val c = Offset(size.width / 2, size.height / 2)
                for (f in listOf(.96f, .82f, .68f, .54f))
                    drawCircle(Color.Black.copy(alpha = .28f),
                        size.width / 2 * f, c, style = Stroke(2f))
                drawCircle(Color.Black.copy(alpha = .55f), size.width * .055f, c)
                drawCircle(Mat.Cream.copy(alpha = .9f), size.width * .018f, c)
            }
            // dark cap so artist/title stay readable on the cover
            Box(Modifier.fillMaxWidth().fillMaxHeight(.48f)
                .background(Brush.verticalGradient(listOf(
                    Color.Black.copy(alpha = .68f), Color.Transparent))))
        }
        Column(Modifier.align(Alignment.TopCenter).statusBarsPadding()
            .padding(horizontal = 28.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(l.artist, color = Mat.Cream.copy(alpha = .92f),
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1)
            Text(l.title, color = Mat.Cream, fontFamily = Display,
                fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 34.sp,
                textAlign = TextAlign.Center, maxLines = 2,
                modifier = Modifier.padding(top = 2.dp))
        }
        Row(Modifier.align(Alignment.TopCenter)
            .offset(y = maxHeight * .10f + discD / 2 + 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GameChip(TIER_NAMES[l.tier], selected = true) {}
            if (best != null) {
                Stars(best.getOrNull(0)?.toIntOrNull() ?: 0, 18.sp)
                Text("BEST %,d".format(best.getOrNull(1)?.toIntOrNull() ?: 0),
                    color = Mat.Cream, fontFamily = Display,
                    fontWeight = FontWeight.Medium, fontSize = 15.sp)
            } else Text("NOT PLAYED YET", color = Mat.Cream.copy(alpha = .88f),
                fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 2.sp)
        }
        // preset tiles on the Perfect line; a held tile lights
        val tileW = maxWidth * .27f; val tileH = tileW * .72f
        listOf(0, 2).forEach { lane ->
            val isHeld = held.values.contains(lane)
            Box(Modifier.offset(x = maxWidth * (.5f + (lane - 1) * .315f) - tileW / 2,
                    y = maxHeight * .72f - tileH / 2)
                .size(tileW, tileH)
                .graphicsLayer { val sc = if (isHeld) .96f else 1f; scaleX = sc; scaleY = sc }
                .clip(RoundedCornerShape(16.dp))
                .background(Brush.verticalGradient(listOf(
                    if (isHeld) lerp(l.th.stages[0], Color.White, .45f) else l.th.stages[0],
                    lerp(l.th.stages[0], Color.Black, if (isHeld) .15f else .45f))))
                .border(if (isHeld) 3.dp else 2.dp,
                    if (isHeld) Mat.Gold else Mat.Cream.copy(alpha = .85f),
                    RoundedCornerShape(16.dp)),
                Alignment.Center) {
                Box(Modifier.fillMaxWidth(.72f).height(5.dp)
                    .clip(RoundedCornerShape(3.dp)).background(Mat.Cream))
            }
        }
        Text("P E R F E C T", color = Mat.Cream.copy(alpha = .75f),
            fontFamily = Display, fontSize = 12.sp, letterSpacing = 3.sp,
            modifier = Modifier.align(Alignment.TopCenter)
                .offset(y = maxHeight * .72f + tileH * .62f))
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
            .padding(bottom = 34.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (oneHand) "PRESS A TILE" else "PRESS BOTH TILES",
                color = if (hintLit) Mat.Gold else Mat.Cream, fontFamily = Display,
                fontWeight = FontWeight.SemiBold, fontSize = 26.sp, letterSpacing = 4.sp)
            Spacer(Modifier.height(12.dp))
            GameButton("Back", Modifier.width(150.dp),
                color = Color.Black.copy(alpha = .42f), textColor = Mat.Cream) {
                Sfx.play("back", .45f); onExit() }
        }
        // pause works before the song starts too
        Box(Modifier.offset(x = 12.dp, y = maxHeight * .60f - 24.dp)
            .size(48.dp).clip(CircleShape)
            .background(Color.Black.copy(alpha = .42f))
            .border(2.dp, Mat.Cream.copy(alpha = .85f), CircleShape)
            .clickable { Sfx.play("button", .45f); onPause() },
            Alignment.Center) {
            Text("II", color = Mat.Cream, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
    }
}

@Composable fun CalibrateScreen(onDone: (Int?) -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    key(attempt) {
        val player = remember { Player(clickPcm()) }
        val errs = remember { mutableStateListOf<Double>() }
        var result by remember { mutableStateOf<Int?>(null) }; var finished by remember { mutableStateOf(false) }
        BackHandler { onDone(null) }
        DisposableEffect(Unit) { player.start(); onDispose { player.release() } }
        LaunchedEffect(Unit) {
            delay(10500)
            val e = errs.drop(2).sorted()
            if (e.size >= 6) {
                val med = e[e.size / 2]; val mad = e.map { abs(it - med) }.sorted()[e.size / 2].coerceAtLeast(.008)
                val keep = e.filter { abs(it - med) <= 2.5 * mad }; val mean = keep.average(); val sd = sqrt(keep.map { (it - mean) * (it - mean) }.average())
                if (sd <= .035) result = (mean * 1000).roundToInt()
            }
            finished = true
        }
        Box(Modifier.fillMaxSize().background(if (Mat.light) Mat.Bright else Night).pointerInput(Unit) {
            awaitPointerEventScope { while (true) { val e = awaitPointerEvent(); for (c in e.changes) if (c.pressed && !c.previousPressed && !finished) {
                val t = player.time(c.uptimeMillis * 1_000_000L); val i = ((t - 1.5) / .7).roundToInt(); val er = t - (1.5 + i * .7)
                if (i in 0..11 && abs(er) < .35) errs.add(er) } } }
        }, Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(24.dp)) {
                Text("TAP ON EVERY CLICK", color = Mat.Cream, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
                Text("${errs.size.coerceAtMost(12)} / 12", color = Mat.Cream.copy(alpha = .8f), fontSize = 16.sp)
            }
            if (finished) Panel(if (result != null) "Offset $result ms" else "Too uneven", "", if (result != null) listOf("Apply" to { onDone(result) }, "Retry" to { attempt++ }, "Cancel" to { onDone(null) }) else listOf("Retry" to { attempt++ }, "Cancel" to { onDone(null) }))
        }
    }
}

fun bestKey(name: String, v: Int) = "s5_$name#$v"
/** "stars|score". Old 3-star Standard results are converted from their score. */
fun readBest(sp: SharedPreferences, name: String, v: Int, max: Int): String? {
    // V24: a corrupt saved entry is ignored, never a crash
    runCatching { sp.getString(bestKey(name, v), null) }.getOrNull()?.let { raw ->
        val p = raw.split("|")
        val stars = p.getOrNull(0)?.toIntOrNull(); val score = p.getOrNull(1)?.toIntOrNull()
        if (stars != null && score != null) return "${stars.coerceIn(0, 5)}|${score.coerceAtLeast(0)}"
    }
    if (v != 0) return null
    val o = runCatching { sp.getString("best_$name", null) }.getOrNull()?.split("|") ?: return null
    val sc = o.getOrNull(1)?.toIntOrNull() ?: return null
    val oldStars = o.getOrNull(0)?.toIntOrNull() ?: 0
    return "${if (oldStars > 0 && max > 0) starsOf(sc.toDouble() / max, 0) else 0}|${sc.coerceAtLeast(0)}"
}

/**
 * V24 pause menu: Resume / Restart / Quit plus audio-offset sync
 * (+/- 10 ms, same step as Settings) adjustable while paused — the
 * change applies to this run's resume and is saved for the route.
 * Small popup over the dimmed game, like StartPanel.
 */
@Composable fun PausePanel(
    l: Launch, off: Int, onOffset: (Int) -> Unit,
    onResume: () -> Unit, onRestart: () -> Unit, onExit: () -> Unit,
) {
    // Translucent dim over the game, no opaque card: PAUSED
    // floats centre, controls sit low in frosted rows.
    Box(Modifier.fillMaxSize().background(
            Color.Black.copy(alpha = if (Mat.light) .52f else .58f))
        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
        Column(Modifier.fillMaxSize().statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(1f))
            Text("PAUSED", color = Mat.Cream, fontFamily = Display,
                fontWeight = FontWeight.Medium, fontSize = 34.sp,
                letterSpacing = 8.sp, textAlign = TextAlign.Center)
            Text(l.title, color = Mat.Cream.copy(alpha = .9f), fontSize = 14.sp,
                fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                maxLines = 2, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Color.Black.copy(alpha = .38f))
                .border(1.dp, Mat.Cream.copy(alpha = .18f), RoundedCornerShape(20.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp),
                Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Sync Audio", color = Mat.Cream, fontSize = 15.sp,
                    fontWeight = FontWeight.Medium)
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GameChip("-10", selected = false) { onOffset(-10) }
                    Text("$off ms", color = Mat.Cream, fontFamily = Display, fontSize = 17.sp)
                    GameChip("+10", selected = false) { onOffset(10) }
                }
            }
            Spacer(Modifier.height(14.dp))
            Pill("Resume", Modifier.fillMaxWidth(.72f), true, onResume)
            Spacer(Modifier.height(10.dp))
            GameButton("Restart", Modifier.fillMaxWidth(.72f),
                color = Color.Black.copy(alpha = .42f), textColor = Mat.Cream,
                onClick = onRestart)
            Spacer(Modifier.height(10.dp))
            GameButton("Quit", Modifier.fillMaxWidth(.72f),
                color = Color.Black.copy(alpha = .42f), textColor = Mat.Cream,
                onClick = onExit)
        }
    }
}
