package com.afrotap.app
import kotlin.math.sqrt

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

const val LEAD = 1.25
// Beatstar judgement: Perfect+ / Perfect / Great / Too Early /
// Too Late / Missed. A tap anywhere on a visible tile counts on
// that tile, however far from the Perfect line it is; only an
// empty-lane tap or a tile left to fall past loses.
val WIN = doubleArrayOf(.11, .17) // Perfect, Great; beyond = Too Early/Late
const val PERFECT_PLUS = .06 // Perfect+ window (the old Perfect window)
const val TILE_LATE = .34 // tile stays tappable until it leaves the rack
val PTS = intArrayOf(100, 80, 40, 20, 20) // Perfect+, Perfect, Great, Too Early, Too Late
val JN = arrayOf("Perfect+", "Perfect", "Great", "Too Early", "Too Late")
/** xFrac/yFrac = where the finger actually landed (-1 = lane pad). */
class Fx(val text: String, val lane: Int, val at: Long,
    val xFrac: Float = -1f, val yFrac: Float = -1f)
/** combo = combo count at the hit, so Render2D can scale the spark fountain. */
class Burst(val lane: Int, val at: Long, val combo: Int = 0,
    val xFrac: Float = -1f, val yFrac: Float = -1f)

/**
 * V12 gameplay rules (R12-1/R12-2 final):
 * - No health. ONE miss fails the song — a missed note, a failed swipe, or an
 *   empty tap (a lane tap with no note in the window) all count the same.
 * - Fever is a shield, not a mode: Perfects fill the bar (+5%), a Great
 *   drains a chunk (-12%) and a Too Early/Late breaks the fill to zero
 *   while charging. At full it STAYS full and the shield is armed (no tap;
 *   Great/Too never break an armed shield). The next miss consumes the
 *   shield instead of failing; there is never a second shield.
 * - Fever XP (R13-3): hits bank bonus XP (Perfect 2 / Great 1 / Too 0) into
 *   ONE capped pool both while the shield is armed and after it is spent, so
 *   a no-miss run banks at least as much as the same run with a shielded
 *   miss — the miss can only start banking later, never earn extra, and the
 *   cap is the same either way.
 * - Combo and multiplier streak: Perfect+ and Perfect ONLY build them.
 *   Great and Too Early/Late reset both to zero/x1. mx below still
 *   assumes the all-Perfect streak, so the
 *   score cap and Diamond Perfect are exactly as reachable as before.
 * - A miss-fail still banks score/stars (handled in Screens.kt); quit and
 *   restart bank nothing.
 */
class Game(
    val a: Analysis,
    chartNotes: List<Note>,
    val maxScore: Double,
    // V30 one-hand: local lane remap only. The chart itself
    // (times, durations, swipes, count, tier cap) is identical
    // on both race phones and in personal play; only the lanes
    // THIS phone draws/taps move, so simultaneous pairs are
    // always adjacent and cross-screen jumps pull to centre.
    val oneHand: Boolean = false,
    /** 1.0 tutorial: misses never fail, fever fills faster. */
    val tutorial: Boolean = false,
    val vib: (Long) -> Unit,
) {
    // Game owns its notes: sanitised copies (lane/swipe coerced
    // into range, sorted), so a corrupt chart entry can never
    // index-crash tap/render and callers' chart flags are never
    // mutated by a run (rematch/retry start clean).
    val notes: List<Note> = run {
        val clean = chartNotes
            .filter { it.t.isFinite() && it.dur.isFinite() }
            .map { Note(it.t, it.lane.coerceIn(0, 2),
                it.dur.coerceAtLeast(0.0), it.sw.coerceIn(0, 8)) }
            .sortedBy { it.t }
        if (oneHand) oneHandRemap(clean) else clean
    }
    var state by mutableIntStateOf(0) // 0 playing, 1 complete, 2 failed
    var env: List<FloatArray>? = null
    var fever = 0f                 // 0..1 fill; stays 1 while the shield is armed
    var feverCount = 0             // times the shield armed this song (0 or 1); History/More read this
    var perfectSwipes = 0
    // V35 badge/secret supporting state (History.log turns a
    // finished run into prefs counters; see History.kt keys).
    var perfectHolds = 0           // holds with a Perfect head held to the end
    var feverStreak = 0            // consecutive Perfects while fever live
    var maxFeverStreak = 0         // best such streak this run (Fever Dream)
    var shieldArmedAt = -1.0       // song time the shield armed (-1 = never)
    var lastNoteJudge = -1         // best judgement on the final note(s)
    var comebackNoteJudge = -1     // judgement on first hit after a shield save
    private var comebackPending = false
    /** Shield armed and never spent this run (Silent Shield). */
    val shieldUnused: Boolean get() = feverCount > 0 && !shieldUsed
    val lastNotePerfect: Boolean get() = lastNoteJudge in 0..1
    val comebackNotePerfect: Boolean get() = comebackNoteJudge in 0..1
    /** Seconds of song actually reached: fail point on a fail,
     *  full chart length on a clear, live clock otherwise. */
    val playedSec: Double get() = when {
        state == 2 && failAt >= 0 -> failAt.coerceIn(0.0, a.dur)
        state == 1 -> a.dur
        else -> T.coerceIn(0.0, a.dur)
    }
    /** V35 play criteria (one source: History.isCountedPlay). */
    val countedPlay: Boolean
        get() = isCountedPlay(playedSec, a.dur, state == 2)
    val samples = ArrayList<Int>()
    var vis = 0f                   // eased fever glow for Render2D (0..1)
    var T = -2.0; var score = 0.0; var combo = 0; var maxC = 0
    var pop = 0L; var mx = 0.0; var lastBuzz = 0L
    var tier = 0
    var shieldArmed = false        // bar full, one protection held
    var shieldUsed = false         // protection spent; fever is XP-only from here
    var shieldUsedAt = -1.0        // song time the shield was consumed (-1 = never)
    var shieldDischargeAt = 0L     // wall time of consumption, for the discharge animation
    var feverPerfects = 0          // Perfects while fever was live (shield armed or XP phase)
    var feverBonusXp = 0           // bonus XP banked while armed AND after the shield was spent (one capped pool, R13-3)
    var multStreak = 0             // Perfect-only streak behind combo + score multiplier
    var failAt = -1.0              // song time the run failed (-1 = did not fail)
    var failWallAt = 0L            // wall time (uptime) of the fatal miss, for the V31 ease-stop into the revive offer
    var failNote: Note? = null     // the tile whose miss ended the run (null = empty-lane tap); revive brings back only this + unpressed tiles
    private var failCombo = 0      // combo/mult/fever streak as they stood before the fatal miss reset them; revive restores them
    private var failMultStreak = 0
    private var failFeverStreak = 0
    var milestoneAt = 0L; var milestoneCombo = 0 // combo 25/50/100 pop
    val cnt = IntArray(6) // Perfect, Great, Too Early, Missed, Too Late, Perfect+ (subset of Perfect)
    val down = LongArray(3); val errs = ArrayList<Float>()
    /** Song time of every miss (shielded or fatal, incl. empty taps) — weak-section tip. */
    val missAt = ArrayList<Double>()
    /** Song time of every hit, parallel to [errs] — weak-section tip. */
    val hitAt = ArrayList<Double>()
    val holds = HashMap<Long, Note>(); val holdPos = HashMap<Long, Pair<Float, Float>>(); val flies = ArrayList<Fly>(); private class Sw(val n: Note, val t: Double, val x: Float, val y: Float, val xFrac: Float, val yFrac: Float) { var tc = -1.0 }; private val swipes = HashMap<Long, Sw>(); val fx = ArrayList<Fx>(); val bursts = ArrayList<Burst>()
    /** Song time before which taps/misses are free: the snapshot point.
     *  On resume the audio restarts 1.6s of real song before it (the
     *  runway, lead = 0, no countdown); until then the replayed notes are
     *  travelling to the pads and a tap can never be an empty-tap miss. */
    var freeUntil = -1e9
    // V16 pause rewind: full state snapshots every ~50ms of SONG time, so a
    // resume can roll back to the rewind point exactly — score, combo,
    // counts, fever/shield, multiplier, XP, lists and every note's flags —
    // and the replayed notes score once, never twice. ~20/s over a song is
    // a few thousand small snapshots; pruned on every rewind.
    private class Snap(
        val t: Double, val score: Double, val combo: Int, val maxC: Int,
        val cnt: IntArray, val fever: Float, val feverCount: Int,
        val shieldArmed: Boolean, val shieldUsed: Boolean, val shieldUsedAt: Double,
        val feverPerfects: Int, val feverBonusXp: Int, val multStreak: Int,
        val perfectSwipes: Int, val vis: Float, val errsSize: Int,
        val missSize: Int, val hitSize: Int, val samplesSize: Int,
        val perfectHolds: Int, val feverStreak: Int,
        val maxFeverStreak: Int, val shieldArmedAt: Double,
        val lastNoteJudge: Int, val comebackNoteJudge: Int,
        val comebackPending: Boolean, val fliesSize: Int,
        val done: BooleanArray, val again: BooleanArray,
    )
    private val snaps = ArrayList<Snap>()
    private var nextSnap = -1e9
    private fun takeSnap() {
        snaps.add(Snap(T, score, combo, maxC, cnt.copyOf(), fever, feverCount,
            shieldArmed, shieldUsed, shieldUsedAt, feverPerfects, feverBonusXp,
            multStreak, perfectSwipes, vis, errs.size, missAt.size, hitAt.size,
            samples.size, perfectHolds, feverStreak, maxFeverStreak,
            shieldArmedAt, lastNoteJudge, comebackNoteJudge,
            comebackPending, flies.size,
            BooleanArray(notes.size) { notes[it].done },
            // a hold in progress at the snapshot re-grabs via `again`:
            // its head hit is in the snapshot, its hold bonus is not
            BooleanArray(notes.size) { notes[it].again || (notes[it].held && notes[it].dur > 0) }))
        nextSnap = T + .05
    }
    /**
     * True Beatstar rewind: roll everything back to the snapshot at (or just
     * before) [seconds] before the pause point and return that song time for
     * the audio restart. Notes after it are playable again from their exact
     * snapshot flags; nothing replayed can double-count. Uncapped: every
     * pause can rewind, snapshots before the point survive for the next one.
     */
    fun rewind(seconds: Double = 2.0): Double {
        // V36: a consumed shield is NEVER resurrected by a rewind.
        // Pausing instantly after the shielded miss used to roll
        // back past the consumption (snapshot still armed) and hand
        // the shield back; revive could do the same. Everything
        // else still rolls back the intended amount — score, combo,
        // counts, notes — but shield consumption is monotonic for
        // the run, exactly like the one-shield rule itself.
        val spentShield = shieldUsed
        val spentFever = fever
        val spentArmedAt = shieldArmedAt
        val spentUsedAt = shieldUsedAt
        val spentComeback = comebackPending
        val target = max(0.0, T - seconds)
        val snap = snaps.lastOrNull { it.t <= target } ?: snaps.firstOrNull()
        if (snap == null) {
            // No snapshot yet (pause/revive in the first moments):
            // still a clean resume state, never a stuck failed run.
            state = 0; failAt = -1.0; failWallAt = 0L; combo = 0; multStreak = 0
            // shield fields are untouched here, so a spent shield
            // stays spent (and its comeback note stays pending)
            feverStreak = 0; if (!spentShield) comebackPending = false
            holds.clear(); holdPos.clear(); swipes.clear(); fx.clear(); bursts.clear()
            flies.clear()
            notes.forEach { if (it.t > target) { it.done = false; it.held = false; it.heldTau = Double.NaN } }
            T = target; freeUntil = target; return target
        }
        score = snap.score; combo = snap.combo; maxC = snap.maxC
        snap.cnt.copyInto(cnt); fever = snap.fever; feverCount = snap.feverCount
        shieldArmed = snap.shieldArmed; shieldUsed = snap.shieldUsed
        shieldUsedAt = snap.shieldUsedAt; shieldDischargeAt = 0L
        if (spentShield && !snap.shieldUsed) {
            // The consumption sits inside the rolled-back window:
            // keep it spent. The bar keeps its post-miss XP-charge
            // fill (not the snapshot's full armed bar), the shield
            // timestamps stay the real ones, and a still-pending
            // comeback note survives for the replay's first hit.
            shieldArmed = false; shieldUsed = true; feverCount = 1
            fever = spentFever; shieldArmedAt = spentArmedAt
            shieldUsedAt = spentUsedAt; comebackPending = spentComeback
        }
        feverPerfects = snap.feverPerfects; feverBonusXp = snap.feverBonusXp
        multStreak = snap.multStreak; perfectSwipes = snap.perfectSwipes
        perfectHolds = snap.perfectHolds; feverStreak = snap.feverStreak
        maxFeverStreak = snap.maxFeverStreak
        if (!(spentShield && !snap.shieldUsed))
            shieldArmedAt = snap.shieldArmedAt
        lastNoteJudge = snap.lastNoteJudge
        comebackNoteJudge = snap.comebackNoteJudge
        if (!(spentShield && !snap.shieldUsed))
            comebackPending = snap.comebackPending
        while (flies.size > snap.fliesSize) flies.removeAt(flies.lastIndex)
        // no armed glow flash when the shield stayed spent
        vis = if (spentShield && !snap.shieldUsed) min(snap.vis, .35f) else snap.vis
        failAt = -1.0; failWallAt = 0L; state = 0; milestoneAt = 0L
        while (errs.size > snap.errsSize) errs.removeAt(errs.lastIndex)
        while (missAt.size > snap.missSize) missAt.removeAt(missAt.lastIndex)
        while (hitAt.size > snap.hitSize) hitAt.removeAt(hitAt.lastIndex)
        // ghost samples past the rewind point are re-recorded on the replay,
        // aligned to song time, so a pause never shifts or inflates them
        while (samples.size > snap.samplesSize) samples.removeAt(samples.lastIndex)
        notes.forEachIndexed { i, n ->
            n.done = snap.done[i]; n.again = snap.again[i] && !snap.done[i]
            n.held = false; n.heldTau = Double.NaN
        }
        holds.clear(); holdPos.clear(); swipes.clear(); fx.clear(); bursts.clear(); flies.clear()
        snaps.removeAll { it.t > snap.t }
        nextSnap = snap.t + .05
        T = snap.t
        freeUntil = max(0.0, snap.t)
        return freeUntil
    }
    /**
     * Revive resume (1.1.9): NOT the pause rewind. Tiles already
     * pressed stay pressed (done, undrawn) and everything they
     * earned — score, counts, fever, XP — is kept exactly as it
     * stood at the fail. Only the tile that was missed comes
     * back, plus every tile not yet pressed; the fatal miss
     * itself is un-counted and the combo/multiplier streak it
     * reset is restored, so the run continues instead of
     * replaying the last ~2 seconds. Returns the resume point
     * (the missed tile's time, or the empty tap's time) for the
     * same 600ms slide-back + 1.6s runway the pause resume uses;
     * freeUntil = that point, so nothing can miss in the runway.
     * A hold pressed before the fail re-grabs via `again` (head
     * already scored, bonus not), exactly like a snapshot hold.
     * Pause rewind is untouched.
     */
    fun reviveRewind(): Double {
        val missed = failNote
        val at = max(0.0, missed?.t ?: failAt.coerceAtLeast(0.0))
        // un-count the fatal miss; every other count stands
        if (cnt[3] > 0) cnt[3]--
        if (missAt.isNotEmpty()) missAt.removeAt(missAt.lastIndex)
        combo = failCombo; multStreak = failMultStreak
        feverStreak = failFeverStreak
        maxC = max(maxC, combo)
        missed?.let {
            it.done = false; it.held = false
            it.heldTau = Double.NaN; it.again = false
        }
        for ((_, n) in holds) if (!n.done && n !== missed) {
            n.again = true; n.held = false; n.heldTau = Double.NaN
        }
        holds.clear(); holdPos.clear()
        for (s in swipes.values) if (!s.n.done) s.n.held = false
        swipes.clear(); fx.clear(); bursts.clear()
        // ghost samples past the resume point re-record on the
        // replay, aligned to song time like the pause rewind
        while (samples.size > at.toInt()) samples.removeAt(samples.lastIndex)
        snaps.removeAll { it.t > at }
        state = 0; failAt = -1.0; failWallAt = 0L; failNote = null
        milestoneAt = 0L
        T = at; freeUntil = at
        // snapshot the revive point with the kept score/flags, so
        // a later pause rewind landing here stays consistent
        takeSnap()
        return at
    }
    val stages = stageStarts(a)
    val shown: Double get() = if (mx > 0) min(maxScore, score / mx * maxScore) else 0.0 // cap clamp: never past the tier max
    /** Multiplier from the Perfect-only streak. The
     *  explicit-arg form still serves the mx (all-Perfect) calculation. */
    fun mult(c: Int = multStreak) = min(4, 1 + c / 10)
    /** Fever is "live" while the shield is armed or while it banks XP. */
    val feverLive: Boolean get() = shieldArmed || shieldUsed
    val feverXpCap: Int get() = 40 + tier * 10
    init { notes.forEachIndexed { i, n -> mx += 100.0 * mult(i + 1) + (if (n.dur > 0) 150 else 0) } }

    // Render2D tile geometry, normalised: padY .72H, topY .27H,
    // laneW .315W, scale s = 1/(1+.6*tau), tau=(note.t-T)/LEAD.
    // A tile is tappable over its whole visible face (hold body
    // included), anywhere on the rack — the whole screen is the
    // player's room. Bounds carry a finger margin so a tap just
    // beside a tile still counts on that tile, never an empty miss.
    private fun tileAt(t: Double, xFrac: Float, yFrac: Float, includeHeld: Boolean = false): Note? {
        if (xFrac < 0f || yFrac < 0f) return null
        fun sOf(tau: Double) = 1.0 / (1.0 + .6 * tau)
        fun yOf(tau: Double): Double {
            val sTop = 1.0 / 1.6
            return .27 + .45 * ((sOf(tau) - sTop) / (1.0 - sTop))
        }
        var best: Note? = null; var bestDist = 1e9
        for (n in notes) {
            if (n.done || (n.held && !includeHeld)) continue
            val tau = (n.t - t) / LEAD
            val tailTau = (n.t + n.dur - t) / LEAD
            val stay = n.again && tau < 0
            if (!stay && (tau > 1.1 || tailTau < -.27)) continue
            val headTau = if (stay) 0.0 else tau
            val s = sOf(headTau.coerceAtLeast(-.27))
            val cx = .5 + (n.lane - 1) * .315 * s
            val halfW = .17 * s + .02
            if (abs(xFrac - cx) > halfW) continue
            val yHeadTop = yOf(headTau + .064); val yHeadBot = yOf(headTau - .064)
            val yTop = if (n.dur > 0) min(yHeadTop, yOf(min(1.1, tailTau))) else yHeadTop
            val yBot = yHeadBot
            if (yFrac < yTop - .03 || yFrac > yBot + .05) continue
            // overlapping tiles: the one whose head centre the
            // finger is closest to is the one being aimed at
            val cy = (yHeadTop + yHeadBot) / 2
            val dist = abs(yFrac - cy) + abs(xFrac - cx) * .5
            if (dist < bestDist) { bestDist = dist; best = n }
        }
        return best
    }

    /** True when a finger at this spot is on a tile (used so the
     *  fever-bar / pause exclusion zones can never swallow a tile tap). */
    fun hasTileAt(t: Double, xFrac: Float, yFrac: Float): Boolean =
        tileAt(t, xFrac, yFrac, includeHeld = true) != null

    fun tap(rawLane: Int, id: Long, t: Double, x: Float, y: Float,
            xFrac: Float = -1f, yFrac: Float = -1f) {
        if (state != 0) return
        val l = rawLane.coerceIn(0, 2)
        down[l] = SystemClock.uptimeMillis()
        val n = tileAt(t, xFrac, yFrac)
        if (n != null) down[n.lane] = down[l]
        if (n != null && n.again) { n.held = true; n.heldTau = max(0.0, (n.t - t) / LEAD); holds[id] = n; holdPos[id] = xFrac to yFrac; return }
        // a second finger on a tile already held/swiping is a no-op,
        // never an empty-lane miss
        if (n == null && tileAt(t, xFrac, yFrac, includeHeld = true) != null) return
        if (n == null) {
            // Empty-lane tap = Missed (shield can consume it).
            // Lead-in and pause-rewind runway taps stay free.
            if (tutorial || t < 0 || t < freeUntil) {
                fx.add(Fx("Ready", l, down[l], xFrac, yFrac)); return
            }
            miss(l, t, "Missed", null, xFrac, yFrac)
            return
        }
        if (n.sw > 0) { n.held = true; swipes[id] = Sw(n, t, x, y, xFrac, yFrac) }
        else {
            hit(n, t, xFrac, yFrac)
            if (n.dur > 0) { n.held = true; n.heldTau = (n.t - t) / LEAD; holds[id] = n; holdPos[id] = xFrac to yFrac } else n.done = true
        }
    }
    /** Returns judgement: 0 Perfect+, 1 Perfect, 2 Great,
     *  3 Too Early, 4 Too Late. Tile taps never lose. Windows:
     *  Perfect+ 60ms, Perfect 110ms, Great 170ms. */
    private fun hit(n: Note, t: Double, xFrac: Float = -1f, yFrac: Float = -1f): Int {
        val l = n.lane; val d = abs(n.t - t)
        val k = if (d <= PERFECT_PLUS) 0 else if (d <= WIN[0]) 1
            else if (d <= WIN[1]) 2 else if (t < n.t) 3 else 4
        val ci = when (k) { 0, 1 -> 0; 2 -> 1; 3 -> 2; else -> 4 }
        cnt[ci]++; if (k == 0) cnt[5]++
        // Combo builds on Perfect+ / Perfect ONLY; Great and
        // Too Early/Late reset it instead of counting toward it.
        if (k <= 1) { combo++; maxC = max(maxC, combo) } else combo = 0
        pop = SystemClock.uptimeMillis()
        n.headJudge = k
        if (feverLive && k <= 1) feverPerfects++
        // V35 Fever Dream: consecutive Perfects while fever is
        // live; a Great/Too while live breaks the streak (the
        // hit that arms the shield was still charging, so the
        // streak starts with the next Perfect).
        if (feverLive) {
            if (k <= 1) {
                feverStreak++
                if (feverStreak > maxFeverStreak)
                    maxFeverStreak = feverStreak
            } else feverStreak = 0
        }
        if (comebackPending) {
            comebackNoteJudge = k; comebackPending = false
        }
        val lastT = notes.lastOrNull()?.t ?: -1.0
        if (n.t >= lastT - .001)
            lastNoteJudge = if (lastNoteJudge < 0) k
                else min(lastNoteJudge, k)
        // Multiplier streak follows combo: Perfects build it,
        // Great/Too reset it BEFORE scoring, so that hit itself
        // already scores at x1.
        if (k <= 1) multStreak++ else multStreak = 0
        // R13-3: XP banks while armed too, into the same capped pool the
        // post-shield phase uses. A shielded miss never resets the pool, so
        // no-miss >= miss for the same hits, with the same cap.
        if (feverLive) feverBonusXp = min(feverXpCap, feverBonusXp + if (k <= 1) 2 else if (k == 2) 1 else 0)
        when {
            shieldArmed -> fever = 1f // armed shield is never broken by Great/Too; stays full until a miss spends it
            else -> { // charging, and the XP charge after the shield is spent (never re-arms)
                // Perfect +5%, Great drains a 12% chunk, Too Early/Late breaks the fill.
                fever = if (tutorial) when { k <= 1 -> min(1f, fever + .12f); k == 2 -> min(1f, fever + .06f); else -> fever }
                    else when { k <= 1 -> min(1f, fever + .05f); k == 2 -> max(0f, fever - .12f); else -> 0f }
                if (!shieldUsed && fever >= 1f) { shieldArmed = true; feverCount = 1; shieldArmedAt = n.t; fx.add(Fx("SHIELD READY", l, pop, xFrac, yFrac)); Sfx.play("star", .45f); vib(35) }
            }
        }
        if (combo == 25 || combo == 50 || combo == 100) { milestoneCombo = combo; milestoneAt = pop }
        score += PTS[k] * mult()
        errs.add((t - n.t).toFloat()); hitAt.add(n.t)
        fx.add(Fx(JN[k], l, pop, xFrac, yFrac)); bursts.add(Burst(l, pop, combo, xFrac, yFrac)); vib(if (combo > 0 && combo % 25 == 0) 40 else if (k <= 1) 14 else 10)
        return k
    }
    /**
     * The one miss rule. [n] is the missed note, or null for an empty tap.
     * An armed shield absorbs exactly one miss (combo survives, the note is
     * spent); any other miss ends the song on the spot.
     */
    private fun miss(n: Note?) = miss(n?.lane ?: 1, T, "Missed", n)
    private fun miss(lane: Int, t: Double, label: String, n: Note? = null,
        xFrac: Float = -1f, yFrac: Float = -1f) {
        if (state != 0) return
        n?.let { it.done = true; it.held = false; it.heldTau = Double.NaN }
        val streakBefore = feverStreak
        cnt[3]++; missAt.add(t); feverStreak = 0
        // intro grace: no losing in the first 12 seconds —
        // miss counts, combo resets, shield is not spent
        if (t < 12.0 && !tutorial) {
            combo = 0; multStreak = 0
            fx.add(Fx(label, lane, SystemClock.uptimeMillis(), xFrac, yFrac)); vib(40); return
        }
        val now = SystemClock.uptimeMillis()
        if (shieldArmed) {
            shieldArmed = false; shieldUsed = true; shieldUsedAt = t; shieldDischargeAt = now
            comebackPending = true
            fever = 0f // bar empties, then refills as the XP charge; combo, multiplier streak and banked XP all survive
            fx.add(Fx("SHIELDED", lane, now, xFrac, yFrac)); Sfx.play("land", .55f); vib(60)
            return
        }
        if (tutorial) {
            combo = 0; multStreak = 0
            fx.add(Fx("Try the next one", lane, now, xFrac, yFrac)); vib(40)
            return
        }
        if (combo >= 10) fx.add(Fx("STREAK LOST", 1, now))
        failNote = n; failCombo = combo; failMultStreak = multStreak
        failFeverStreak = streakBefore
        combo = 0; multStreak = 0; failAt = t; failWallAt = now; state = 2
        fx.add(Fx(label, lane, now, xFrac, yFrac)); vib(90)
    }
    /** A swipe counts once the finger has travelled far enough the right way. */
    fun move(id: Long, x: Float, y: Float, far: Float,
        xFrac: Float = -1f, yFrac: Float = -1f) {
        val s = swipes[id] ?: return; val dx = x - s.x; val dy = y - s.y
        val (ux, uy) = SWIPE[s.n.sw.coerceIn(0, SWIPE.lastIndex)]
        val len = sqrt(dx * dx + dy * dy)
        if (s.tc < 0 && len > far / 3) s.tc = T
        val ok = len > far && (dx * ux + dy * uy) / len > .8f
        if (ok) { swipes.remove(id); s.n.held = false; s.n.done = true; flies.add(Fly(s.n.lane, s.n.sw, SystemClock.uptimeMillis(), s.xFrac, s.yFrac)); if (hit(s.n, if (s.tc > 0) s.tc else s.t, s.xFrac, s.yFrac) <= 1) perfectSwipes++ }
    }
    /** The first touch already scored the hit; holding longer only adds points, so letting go early is never a miss. */
    private fun finish(id: Long, n: Note, t: Double) {
        holds.remove(id); val pos = holdPos.remove(id); n.held = false; n.heldTau = Double.NaN; n.done = true
        val part = if (t >= n.t + n.dur - .2) 1.0 else ((t - n.t) / n.dur).coerceIn(0.0, 1.0)
        score += 150 * part
        if (part == 1.0 && n.headJudge in 0..1) perfectHolds++
        if (part == 1.0) { val now = SystemClock.uptimeMillis(); vib(30); bursts.add(Burst(n.lane, now, combo, pos?.first ?: -1f, pos?.second ?: -1f)); fx.add(Fx("Perfect · hold", n.lane, now, pos?.first ?: -1f, pos?.second ?: -1f)) }
    }
    fun rel(id: Long, t: Double) { swipes.remove(id)?.let { miss(it.n) }; holds[id]?.let { finish(id, it, t) } }
    fun releaseAll() { for ((id, n) in holds.toMap()) if (n.t + n.dur - T > .3) { holds.remove(id); holdPos.remove(id); n.held = false; n.heldTau = Double.NaN; n.again = true } else finish(id, n, T); for (s in swipes.values) s.n.held = false; swipes.clear() }
    private var endT = 0.0; private var endSince = 0L; private var lastWall = 0L
    private var entered = false
    fun update(t: Double, wallNs: Long = System.nanoTime()) {
        if (state != 0) return
        if (!entered) {
            entered = true
            // Late entry (race countdown learned late, clock skip
            // at start): notes whose window already passed before
            // this phone ever saw the game are spent silently —
            // entering the game must never instantly miss-fail.
            // Normal entry (t in the lead-in) touches nothing.
            if (t > 0) for (n in notes)
                if (!n.done && n.t + n.dur < t - TILE_LATE) n.done = true
        }
        T = t; val now = SystemClock.uptimeMillis()
        // snapshot for pause rewind, keyed to song time (never wall time,
        // so pauses and the rewind runway cannot shift the rollback)
        if (t >= nextSnap && t >= freeUntil) takeSnap()
        for ((id, s) in swipes.toMap()) { if (t > max(s.t + .9, s.n.t + TILE_LATE) && t >= freeUntil) { swipes.remove(id); miss(s.n) }; if (state != 0) return }
        // A tile is Missed only once it has fallen past the rack
        // (TILE_LATE after its time; a hold body until its tail
        // leaves). Until then tapping it counts Too Late. Notes
        // straddling the snapshot point cannot miss in the runway.
        for (n in notes) { if (!n.done && !n.held && n.t + n.dur < t - TILE_LATE && t >= freeUntil) { if (!n.again) miss(n) else n.done = true }; if (state != 0) return }
        for ((id, n) in holds.toMap()) if (t >= n.t + n.dur) finish(id, n, t)
        if (holds.isNotEmpty() && now - lastBuzz > 120) { vib(7); lastBuzz = now }
        // glow eases in while the shield is armed, settles lower in the XP phase
        vis += ((if (shieldArmed) 1f else if (shieldUsed) .35f else 0f) - vis) * .05f
        // ghost samples: samples[k] = shown score as song time crosses k
        // seconds. Song time only — pauses freeze T and a rewind truncates
        // back to the snapshot, so the replay re-records its own seconds.
        while (T >= 0 && samples.size <= T.toInt()) samples.add(shown.toInt())
        fx.removeAll { now - it.at > 650 }; bursts.removeAll { now - it.at > 700 }
        // three independent ways a song can end, so it can never get stuck when the audio clock freezes at the end of the file
        if (t > a.dur + .8) { state = 1; return }
        val last = notes.lastOrNull()
        if (last != null && t > last.t + last.dur + 1.5 && notes.all { it.done }) { state = 1; return }
        // near the end the clock must keep advancing; a jittering clock counts as stuck too. A gap in updates (pause) restarts the timer.
        if (wallNs - lastWall > 250_000_000L) endSince = 0L
        lastWall = wallNs
        if (t > a.dur - 6) {
            if (endSince == 0L || t > endT + .25) { endT = t; endSince = wallNs }
            else if (wallNs - endSince > 1_500_000_000L) state = 1
        }
    }

    /**
     * Weak-section tip for the fail/results screens: the quarter of the song
     * where the run hurt most — a miss there outweighs everything, otherwise
     * the quarter with the most non-Perfect hits, with the early/late lean of
     * the taps in it. Null when nothing stands out (clean, even run).
     */
    fun weakTip(): String? {
        if (a.dur <= 0) return null
        val names = listOf("opening", "second", "third", "final")
        var best = -1; var bestScore = 0.0; var bestNote = ""
        for (q in 0..3) {
            val lo = a.dur * q / 4; val hi = a.dur * (q + 1) / 4
            val inQ = { x: Double -> x >= lo && (q == 3 || x < hi) }
            val notesQ = notes.count { inQ(it.t) }
            val missesQ = missAt.count(inQ)
            var hitsQ = 0; var nonPerfect = 0; var errSum = 0.0
            for (i in hitAt.indices) if (inQ(hitAt[i])) { hitsQ++; errSum += errs[i]; if (abs(errs[i]) > WIN[0]) nonPerfect++ }
            if (notesQ < 4 && missesQ == 0) continue
            val meanMs = if (hitsQ > 0) errSum / hitsQ * 1000 else 0.0
            val scoreQ = missesQ * 100.0 + if (hitsQ > 0) nonPerfect * 100.0 / max(1, hitsQ) else 0.0
            if (scoreQ > bestScore) {
                bestScore = scoreQ; best = q
                val lean = when { hitsQ >= 4 && meanMs >= 30 -> " · taps late"; hitsQ >= 4 && meanMs <= -30 -> " · taps early"; else -> "" }
                bestNote = when {
                    missesQ > 0 && failAt >= lo && (q == 3 || failAt < hi) -> "Weak spot: ${names[q]} section · run ended$lean"
                    missesQ > 0 -> "Weak spot: ${names[q]} section · shield spent$lean"
                    else -> "Weak spot: ${names[q]} section · $nonPerfect of $hitsQ not Perfect$lean"
                }
            }
        }
        // only speak up when something actually stands out
        return if (best >= 0 && (missAt.isNotEmpty() || bestScore >= 40)) bestNote else null
    }
}

val SWIPE = listOf(0f to 0f, -1f to 0f, 0f to -1f, 1f to 0f, 0f to 1f, -.707f to -.707f, .707f to -.707f, -.707f to .707f, .707f to .707f)
class Fly(val lane: Int, val sw: Int, val at: Long,
    val xFrac: Float = -1f, val yFrac: Float = -1f)

/**
 * V30 one-hand lane remap. Deterministic, local to this phone:
 * note times/durations/swipes/count never move, so race charts
 * stay identical and timing/score caps are untouched. Rules:
 * simultaneous notes are always in adjacent lanes (never the
 * two outer lanes at once); a fast cross-screen jump pulls to
 * the centre lane; a tap under an active hold stays next to the
 * held lane. Greedy by time with a small travel/deviation cost.
 */
fun oneHandRemap(chart: List<Note>): List<Note> {
    val out = ArrayList<Note>(chart.size)
    var prevLane = 1
    var prevT = -9.0
    var i = 0
    while (i < chart.size) {
        // group simultaneous notes (pairs share the exact time)
        var j = i
        while (j < chart.size && chart[j].t - chart[i].t < 0.001) j++
        val group = chart.subList(i, j)
        // lanes held right now by an earlier long note
        val heldLanes = out.filter { it.dur > 0 && chart[i].t > it.t &&
            chart[i].t < it.t + it.dur }.map { it.lane }
        fun cost(orig: Int, lane: Int, t: Double): Double {
            var c = abs(lane - orig) * 0.6
            val dt = t - prevT
            if (dt < 0.34) c += abs(lane - prevLane) * (0.34 - dt) * 3.0
            for (h in heldLanes) if (abs(lane - h) == 2) c += 4.0
            return c
        }
        val chosen = IntArray(group.size)
        if (group.size == 1) {
            val n = group[0]
            chosen[0] = (0..2).minByOrNull { cost(n.lane, it, n.t) } ?: n.lane
        } else {
            // assign distinct adjacent lanes, cheapest pairing;
            // 3 simultaneous (never charted) falls back to 0,1,2
            val options = if (group.size == 2)
                listOf(0 to 1, 1 to 0, 1 to 2, 2 to 1)
            else listOf(0 to 1)
            var best: Pair<Int, Int>? = null; var bestCost = 1e9
            for (opt in options) {
                val c = cost(group[0].lane, opt.first, group[0].t) +
                    cost(group[1].lane, opt.second, group[1].t)
                if (c < bestCost) { bestCost = c; best = opt }
            }
            chosen[0] = best?.first ?: 0
            if (group.size > 1) chosen[1] = best?.second ?: 1
            for (k in 2 until group.size) chosen[k] = k.coerceIn(0, 2)
        }
        for (k in group.indices) {
            val n = group[k]
            out.add(Note(n.t, chosen[k], n.dur, n.sw))
        }
        prevLane = chosen[chosen.lastIndex]
        prevT = chart[i].t
        i = j
    }
    return out
}
