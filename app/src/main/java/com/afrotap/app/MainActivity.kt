package com.afrotap.app

import android.content.Context
import android.net.Uri
import android.os.*
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.animation.togetherWith
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.material3.Text
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

var onAppPause: (() -> Unit)? = null
var appResumes by mutableIntStateOf(0)
// Access-ordered so eviction/race-trim drops least-recently-used
// first (Robust.cachedAnalysis / PreAnalyse.raceEnter).
val cache = LinkedHashMap<String, Analysis>(16, 0.75f, true)

/** V29 auto engine: one analysis/chart per song, picked invisibly
 *  per song (Analyzer.autoChart). No engine setting anywhere;
 *  the legacy Boolean only keeps old call sites compiling and
 *  never splits the cache. */
fun analysisKey(name: String, newEngine: Boolean = false) = name + "|auto35"

/** V35 major routes: every page the back stack remembers.
 *  game/cal/race keep their own back handling (pause/forfeit/
 *  calibration) and are never pushed; back from any major page
 *  returns to the previous major page, and only home exits. */
val MAJOR_ROUTES = setOf(
    "home", "songs", "identity", "account", "style", "store",
    "missions", "journey", "online", "notifications", "set")

// ---------- V35 play criteria + one-hand run marking ----------
//
// One shared definition of "a play counts", so the prefs
// counters here, History/bankResult (Screens.kt/History.kt)
// and the race path can never drift apart:
//   counts once the run reaches 25% of the chart OR 30s of
//   song time, whichever comes first. Quitting (or failing)
//   before that counts nothing; reaching it and then
//   quitting still counts — the caller that sees the quit /
//   crossing (GameScreen) calls recordPlayIfCriteria with
//   the song time g.T, the terminal paths call
//   recordTerminalPlay with Screens' criteria verdict.
// History coordination: bankResult should gate its history
// log / counted-attempt marking on playCriteriaMet(g.T,
// l.a.dur) and mark the row with currentRunOneHand(sp,
// l.name); the prefs counters below are idempotent per
// attempt (run_id vs run_counted_id), so prefs + history
// calling in the same run can never double-count plays.
//
// One-hand: a run started with "Two hands" off is MARKED
// (run_onehand, onehand_plays[_<song>],
// last_counted_onehand_<song>) and is local-only —
// leaderboardEligible() is false, so bankResult must skip
// Backend.queueScore/queueTournamentScore for it. Race
// never runs one-hand: effectiveOneHand(race = true) is
// always false (the race chart is already pinned two-hands
// in buildLaunch; GameScreen must use effectiveOneHand
// instead of reading the "two" pref directly, so the lane
// remap cannot sneak into a race).
//
// Pref keys (healPrefs types in Robust.kt): run_id,
// run_song, run_counted_id (String); run_onehand, run_race,
// last_counted_onehand_<song> (Boolean); onehand_plays,
// onehand_plays_<song> (Int). Existing plays / plays_<song>
// / secs keep their V34 meaning (secs credits the full
// song length once a play counts, as before).
const val PLAY_MIN_SEC = 30.0
const val PLAY_MIN_FRAC = 0.25

/** Song seconds a run must reach to count as a play. */
fun playCriteriaThresholdSec(durSec: Double): Double =
    if (durSec > 0 && durSec.isFinite())
        minOf(PLAY_MIN_SEC, durSec * PLAY_MIN_FRAC)
    else PLAY_MIN_SEC

/** True once [elapsedSec] of song time counts as a play:
 *  25% of the chart or 30s, whichever comes first. */
fun playCriteriaMet(elapsedSec: Double, durSec: Double): Boolean =
    elapsedSec.isFinite() && elapsedSec >= 0 &&
        elapsedSec >= playCriteriaThresholdSec(durSec)

/** One-hand lane remap for a run about to start. Race is
 *  always two-hands, whatever the player's own setting. */
fun effectiveOneHand(
    sp: android.content.SharedPreferences, race: Boolean = false,
): Boolean = !race && !sp.getBoolean("two", true)

private val playRunLock = Any()
private var playRunSeq = 0L

/** Mark a new attempt: fresh run_id, song, race flag and
 *  the one-hand mark frozen at start (a mid-run setting
 *  change can never re-mark a live run). MainActivity calls
 *  this on open() and on race prepare; GameScreen should
 *  also call it on every retry/restart (run++) so each
 *  attempt counts separately. Returns the run id. */
fun beginPlayRun(
    sp: android.content.SharedPreferences, songName: String,
    race: Boolean = false, oneHand: Boolean? = null,
): String = synchronized(playRunLock) {
    val id = "${System.currentTimeMillis()}-${++playRunSeq}"
    sp.edit()
        .putString("run_id", id)
        .putString("run_song", songName)
        .putBoolean("run_race", race)
        .putBoolean("run_onehand",
            oneHand ?: effectiveOneHand(sp, race))
        .commit()
    id
}

/** The one-hand mark of the current/last run of [songName].
 *  A stale marker from another song never applies: fall back
 *  to the live setting, so an unmarked path still excludes
 *  a one-hand player from the leaderboard. */
fun currentRunOneHand(
    sp: android.content.SharedPreferences, songName: String,
): Boolean =
    if (sp.getString("run_song", null) == songName)
        sp.getBoolean("run_onehand", false)
    else effectiveOneHand(sp)

/** Leaderboard/tournament submission gate: one-hand runs
 *  are marked local-only and never queue a score. */
fun leaderboardEligible(
    sp: android.content.SharedPreferences, songName: String,
): Boolean = !currentRunOneHand(sp, songName)

/** Count this attempt in the prefs counters iff it reached
 *  the play criteria. Idempotent per attempt: a crossing
 *  call mid-run, a quit-after-criteria call and the
 *  terminal call for the same run_id count exactly once;
 *  quit/fail before the threshold counts nothing.
 *  [creditSec] is what `secs` is credited (full song
 *  length, V34 meaning); it defaults to [durSec]. */
fun recordPlayIfCriteria(
    sp: android.content.SharedPreferences, songName: String,
    elapsedSec: Double, durSec: Double,
    creditSec: Double = durSec,
): Boolean {
    if (!playCriteriaMet(elapsedSec, durSec)) return false
    return synchronized(playRunLock) {
        val runId = sp.getString("run_id", null)
        val sameRun = runId != null &&
            sp.getString("run_song", null) == songName
        if (sameRun &&
            sp.getString("run_counted_id", null) == runId)
            return@synchronized false // already counted
        val oneHand = currentRunOneHand(sp, songName)
        val e = sp.edit()
            .putInt("plays", sp.getInt("plays", 0) + 1)
            .putInt("plays_$songName",
                sp.getInt("plays_$songName", 0) + 1)
            .putFloat("secs", sp.getFloat("secs", 0f) +
                creditSec.coerceAtLeast(0.0).toFloat())
            .putBoolean("last_counted_onehand_$songName", oneHand)
        if (oneHand) e
            .putInt("onehand_plays",
                sp.getInt("onehand_plays", 0) + 1)
            .putInt("onehand_plays_$songName",
                sp.getInt("onehand_plays_$songName", 0) + 1)
        if (sameRun) e.putString("run_counted_id", runId)
        e.commit()
        true
    }
}

/** Terminal (complete / miss-fail / race finish) recording.
 *  [criteriaMet] is the caller's verdict from song time —
 *  Screens/Race must pass playCriteriaMet(g.T, l.a.dur),
 *  not the old stage-3 reach. Closing the attempt arms a
 *  fresh run_id (same song/race/one-hand mark) so a
 *  Retry/Replay of the same Launch counts as its own play
 *  even if GameScreen does not beginPlayRun on run++. */
fun recordTerminalPlay(
    sp: android.content.SharedPreferences, l: Launch,
    criteriaMet: Boolean,
): Boolean {
    val race = sp.getBoolean("run_race", false) &&
        sp.getString("run_song", null) == l.name
    val oneHand = currentRunOneHand(sp, l.name)
    val counted = criteriaMet && recordPlayIfCriteria(
        sp, l.name,
        elapsedSec = playCriteriaThresholdSec(l.a.dur),
        durSec = l.a.dur, creditSec = l.p.dur)
    beginPlayRun(sp, l.name, race = race, oneHand = oneHand)
    return counted
}

class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        applyWindowBars()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // V32: crash log with time/thread/version/breadcrumbs,
        // shown in Settings as "Last crash" (Robust.CrashLog).
        CrashLog.install(this)
        runCatching { healPrefs(getSharedPreferences("afrotap", 0)) } // V24: corrupt entries never crash-loop
        // V34: version changed -> purge derived caches only
        // (songs/account/scores/coins/unlocks/settings/history
        // kept), synchronously before any screen or backend
        // read can serve stale state. See Robust.kt.
        runCatching {
            purgeDerivedCachesOnVersionChange(
                this, getSharedPreferences("afrotap", 0))
        }
        // V43: thumbnails preserved by the purge now; rebuild
        // any that are still missing (older purge, failed write)
        // off-main so discs/lists never sit blank after update.
        runCatching { rebuildMissingCovers(this) }
        runCatching { Sfx.init(this) } // R7-1 Kenney sounds + particles/textures
        handleAuth(intent)
        val themeSp = getSharedPreferences("afrotap", 0)
        ThemeState.load(themeSp)
        setContent { AfroTapTheme(themeSp) { App(); Splash() } }
    }
    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); setIntent(intent); handleAuth(intent) }
    // V25: afrotap://auth-callback (manifest deep link, singleTop so
    // onNewIntent catches the browser return). The same redirect is
    // handled once only — a process-death intent replay must not
    // re-run an expired token — and the outcome is plain: toast now,
    // plus a notice pref the Settings Online card shows on resume.
    // Linking attaches to the guest account, so progress and the
    // friend code are preserved (Backend.googleLinkUrl); a fresh
    // phone instead signs in to the existing account and
    // Backend.connect pulls its profile/scores back (V29).
    private fun handleAuth(intent: android.content.Intent?) {
        val uri = intent?.data?.toString() ?: return
        if (!uri.startsWith("afrotap://auth-callback")) return
        val sp = getSharedPreferences("afrotap", 0)
        val stamp = uri.hashCode().toString()
        if (sp.getString("sb_auth_last", null) == stamp) return
        sp.edit().putString("sb_auth_last", stamp).apply()
        Thread {
            val msg = try {
                val u = Backend.handleAuthRedirect(sp, uri)
                if (u.isNotBlank()) "Signed in as $u" else "Signed in"
            } catch (e: Exception) { Backend.friendlyError(e) }
            sp.edit().putString("sb_auth_notice", msg).apply()
            runOnUiThread {
                android.widget.Toast.makeText(
                    this, msg, android.widget.Toast.LENGTH_SHORT).show()
            }
        }.start()
    }
    override fun onPause() { super.onPause(); Preview.stop(); onAppPause?.invoke() }
    override fun onResume() { super.onResume(); appResumes++; applyWindowBars() }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Returning from browser/file picker can restore the bars;
        // re-apply so no black bar pushes the app down (R25).
        if (hasFocus) applyWindowBars()
    }

    /**
     * V28 edge-to-edge, one place: transparent status/navigation
     * bars with light icons over the app backdrop, content behind
     * them, each screen padding its own insets exactly once
     * (statusBarsPadding/navigationBarsPadding at the screen root;
     * game/splash/loading are full-bleed by design, dialogs set
     * decorFitsSystemWindows=false in GameDialog). Bars hide
     * transiently as before; on phones that keep them visible they
     * are transparent over the backdrop, never a black slab, and
     * decorFits=false means the inset padding is not doubled.
     */
    private fun applyWindowBars() {
        // V40 dark only: light bar icons over the dark backdrop.
        val style = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= 29)
            window.isNavigationBarContrastEnforced = false
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

fun vibrator(c: Context): Vibrator =
    if (Build.VERSION.SDK_INT >= 31) (c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
    else @Suppress("DEPRECATION") (c.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
fun Vibrator.pulse(ms: Long) { if (Build.VERSION.SDK_INT >= 26) vibrate(VibrationEffect.createOneShot(ms, 180)) else @Suppress("DEPRECATION") vibrate(ms) }
fun audioRoute(c: Context): String {
    val t = (c.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager).getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
    return if (t.any { it == 8 || it == 26 }) "BLUETOOTH" else if (t.any { it == 3 || it == 4 || it == 22 }) "WIRED" else "SPEAKER"
}
fun songDir(c: Context) = File(c.filesDir, "songs").apply { mkdirs() }
fun listSongs(c: Context): List<File> =
    songDir(c).listFiles()?.filter {
        it.isFile && !it.name.startsWith(".") &&
            !it.name.endsWith(".part") && !it.name.endsWith(".tmp")
    }?.sortedBy { it.name } ?: emptyList()
// V24: importing lives in Robust.kt (importSongFile) — limits, sanitised
// names, dedupe, partial-file cleanup, plain refusals.

@Composable fun App() {
    val ctx = LocalContext.current; val sp = remember { ctx.getSharedPreferences("afrotap", 0) }; val scope = rememberCoroutineScope()
    // V20 boot guard: if the last launch died before home settled (or a
    // separation was running when the process died), start safe — deep
    // analysis off, partial model cleared — instead of crash-looping.
    var safeNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val dirty = sp.getBoolean("boot_dirty", false)
        val deepDied = sp.getBoolean("deep_running", false)
        val crashed = sp.getBoolean("crash_pending", false)
        if (dirty || deepDied || crashed) {
            // V23: only a separation/native death disables deep analysis.
            // An unrelated crash (e.g. Online page) must not turn it off.
            val e = sp.edit().putBoolean("deep_running", false)
                .putBoolean("crash_pending", false)
            if (deepDied) e.putBoolean("deep_analysis", false)
            e.apply()
            runCatching { java.io.File(ctx.filesDir, "deep/model.tmp").delete() }
            safeNotice = if (deepDied) "Recovered — deep analysis off"
                else "Recovered from a crash"
        }
        // V23 one-time restore: V22's guard wrongly turned deep off after
        // unrelated crashes. If the model is ready and the user never
        // explicitly turned it off, turn it back on.
        if (!sp.getBoolean("v23_deep_restore", false)) {
            sp.edit().putBoolean("v23_deep_restore", true).apply()
            if (!sp.getBoolean("deep_analysis", true) &&
                !sp.getBoolean("deep_user_off", false) && Separation.modelReady(ctx))
                sp.edit().putBoolean("deep_analysis", true).apply()
        }
        // V22: deep analysis ON by default for new users (no pref yet);
        // an explicit off is respected. Model unpacks in background.
        // V23: deep analysis ships automatic — no Settings section.
        // Always on; only a separation death (above) turns it off.
        if (!deepDied) sp.edit().putBoolean("deep_analysis", true).apply()
        if (Separation.deepAnalysisOn(sp) && !Separation.modelReady(ctx)) {
            scope.launch(Dispatchers.IO) { runCatching { Separation.unpackModel(ctx) {} } }
        }
        if (sp.getBoolean("backup_restored_notice", false)) {
            sp.edit().putBoolean("backup_restored_notice", false).apply()
            safeNotice = "Backup restored"
        }
        sp.edit().putBoolean("boot_dirty", true).commit()
        delay(3500)
        sp.edit().putBoolean("boot_dirty", false).apply()
    }
    // V28: public profile snapshot for friend profiles + star sync.
    // Built fresh from local state on every submit (connect, results,
    // friends/profile open, equip change); Backend throttles and
    // change-checks, and falls back plainly until PROFILE.sql is run.
    Backend.profileSnapshotProvider = {
        runCatching {
            val files = listSongs(ctx)
            val stars = totalStars(sp, files)
            val lv = level(sp)
            val db = HistoryDb.get(ctx)
            val tot = runCatching { db.totals() }.getOrNull()
            val medalCounts = runCatching {
                StatMath.medalCounts(db.medalBests().map { it.third })
            }.getOrDefault(IntArray(5))
            val dnaTags = files.flatMap { dnaOf(sp, it.name) }
                .groupingBy { it }.eachCount().entries
                .sortedByDescending { it.value }.map { it.key }
            val topGenre = runCatching {
                genreCounts(sp, files) { songInfo(ctx, it) }.firstOrNull()?.first
            }.getOrNull()
            // V29: restored floors merge by max/union so a push
            // from a just-restored phone (empty library/history)
            // can never zero the server medals/DNA/recent/counts.
            val restoredMedals = sp.getString("sb_restored_medals", null)
                ?.split(",")?.map { it.toIntOrNull() ?: 0 } ?: emptyList()
            val restoredDna = runCatching {
                val a = org.json.JSONArray(
                    sp.getString("sb_restored_dna", "[]") ?: "[]")
                (0 until a.length()).map { a.optString(it) }
            }.getOrDefault(emptyList())
            val dna = (listOfNotNull(topGenre) + dnaTags + restoredDna)
                .filter { it.isNotBlank() }.distinct().take(4)
            val recent = org.json.JSONArray()
            // V30: Recent merges song aliases, best score kept —
            // one row per song identity, never the same song twice.
            runCatching { db.recentBest(5) }.getOrDefault(emptyList())
                .forEach { a ->
                    val f = java.io.File(songDir(ctx), a.song)
                    val (title, artist) = if (f.isFile)
                        runCatching { songInfo(ctx, f) }
                            .getOrDefault(a.song.substringBeforeLast('.') to "")
                    else a.song.substringBeforeLast('.') to ""
                    recent.put(org.json.JSONObject()
                        .put("title", title).put("artist", artist)
                        .put("score", a.score).put("stars", a.stars)
                        .put("ts", a.ts))
                }
            val recentOut = if (recent.length() > 0) recent
                else runCatching {
                    // Restored Recent from an older snapshot can
                    // still carry alias duplicates — merge by
                    // identity, best score kept, before pushing.
                    val arr = org.json.JSONArray(
                        sp.getString("sb_restored_recent", "[]") ?: "[]")
                    val byKey = LinkedHashMap<String, org.json.JSONObject>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val k = SongIdentity.key(
                            o.optString("title"), o.optString("artist"))
                        val prev = byKey[k]
                        if (prev == null ||
                            o.optInt("score") > prev.optInt("score"))
                            byKey[k] = o
                    }
                    org.json.JSONArray().apply {
                        byKey.values
                            .sortedByDescending { it.optLong("ts") }
                            .take(5).forEach { put(it) }
                    }
                }.getOrDefault(recent)
            org.json.JSONObject()
                .put("p_avatar_id", equippedAvatar(sp, stars).toString())
                .put("p_banner_id",
                    if (sp.contains("banner_id"))
                        sp.getInt("banner_id", equippedBanner(sp, stars))
                    else equippedBanner(sp, stars))
                .put("p_level", lv)
                .put("p_level_title", TITLES.last { lv >= it.first }.second)
                .put("p_xp", xpOf(sp))
                .put("p_total_stars", maxOf(stars,
                    sp.getInt("sb_restored_stars", 0)))
                .put("p_earned_stars", maxOf(earnedStars(sp, files),
                    sp.getInt("sb_restored_earned", 0)))
                .put("p_songs_played", maxOf(tot?.songs ?: 0,
                    sp.getInt("sb_restored_songs", 0)))
                .put("p_plays", maxOf(tot?.attempts ?: 0,
                    sp.getInt("sb_restored_plays", 0)))
                .put("p_medal_counts", org.json.JSONArray().apply {
                    for (i in 1..4) put(maxOf(
                        medalCounts.getOrElse(i) { 0 },
                        restoredMedals.getOrElse(i - 1) { 0 }))
                })
                .put("p_showcase", showcaseOf(sp))
                .put("p_dna", org.json.JSONArray(dna))
                .put("p_recent", recentOut)
        }.getOrNull()
    }
    OnlineAutoConnect(sp)
    var screen by remember { mutableStateOf("home") }
    // V35 back stack: previous major page, not home-or-close.
    // go() pushes the page being left (major routes only;
    // game/cal/race are overlays with their own back rules),
    // goBack() pops it. Store -> Missions -> back = Store;
    // back from any major page never closes the app, only
    // back at home does. Capped so tab ping-pong cannot grow
    // it without bound; the oldest entries drop first.
    val backStack = remember { mutableStateListOf<String>() }
    fun go(next: String) {
        if (next == screen) return
        if (screen in MAJOR_ROUTES &&
            backStack.lastOrNull() != screen) backStack.add(screen)
        // Returning from an overlay (race exit -> online,
        // calibration -> settings) to the page already on top
        // of the stack consumes that entry instead of leaving
        // a duplicate for back to land on.
        if (screen !in MAJOR_ROUTES &&
            backStack.lastOrNull() == next)
            backStack.removeAt(backStack.lastIndex)
        while (backStack.size > 24) backStack.removeAt(0)
        screen = next
    }
    fun goBack() {
        while (backStack.isNotEmpty()) {
            val prev = backStack.removeAt(backStack.lastIndex)
            if (prev != screen && prev in MAJOR_ROUTES) {
                screen = prev; return
            }
        }
        screen = "home"
    }
    // Game exit keeps its V34 destination (home) and clears
    // the stack, so back at home still exits instead of
    // resurfacing the page the song was opened from.
    fun resetHome() { backStack.clear(); screen = "home" }
    var route by remember { mutableStateOf(audioRoute(ctx)) }
    DisposableEffect(Unit) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val cb = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(d: Array<out android.media.AudioDeviceInfo>) { route = audioRoute(ctx) }
            override fun onAudioDevicesRemoved(d: Array<out android.media.AudioDeviceInfo>) {
                route = audioRoute(ctx)
                // V24: unplugging headphones/BT mid-song auto-pauses, never fails the run
                if (d.any { it.type in intArrayOf(3, 4, 7, 8, 22, 26) }) onAppPause?.invoke()
            }
        }
        am.registerAudioDeviceCallback(cb, null); onDispose { am.unregisterAudioDeviceCallback(cb) }
    }
    var off by remember(route) { mutableIntStateOf(sp.getInt("off_$route", sp.getInt("off", 0)).coerceIn(-500, 500)) }
    var loading by remember { mutableStateOf<File?>(null) }
    var query by remember { mutableStateOf("") }
    // v16 filter migration (item 10): six LIB_GROUPS removed. Old layout: GROUPS(7)+LIB(8)+playlists;
    // new: GROUPS(7)+LIB(2)+playlists. Playlist indices shift down 6; removed filters fall back to All.
    var group by remember { mutableIntStateOf(run {
        val old = sp.getInt("group", 0)
        var g0 = if (sp.getBoolean("group_mig16", false)) old else {
            val migrated = when { old < 9 -> old; old < 15 -> 0; else -> old - 6 }
            sp.edit().putBoolean("group_mig16", true).putInt("group", migrated).apply(); migrated
        }
        // V11: Chill/High Energy/Vocal inserted before playlists (+3)
        if (!sp.getBoolean("group_mig1611", false)) {
            if (g0 >= 9) g0 += 3
            sp.edit().putBoolean("group_mig1611", true).putInt("group", g0).apply()
        }
        // V15 single difficulty: the three difficulty sort chips are gone.
        // Old layout: sorts(7: A-Z, Artist, 3 difficulty, Most played, Newest)
        // + collections(5) + playlists. New: sorts(4) + collections + playlists.
        // Difficulty picks fall back to A-Z; everything after shifts down 3.
        if (!sp.getBoolean("group_mig15", false)) {
            g0 = when { g0 <= 1 -> g0; g0 <= 4 -> 0; g0 <= 6 -> g0 - 3; else -> g0 - 3 }
            sp.edit().putBoolean("group_mig15", true).putInt("group", g0).apply()
        }
        g0
    }) }
    val lib = remember { LibraryState(sp) }; var showNewList by remember { mutableStateOf(false) }; var showWheel by remember { mutableStateOf(false) }; var pendingSong by remember { mutableStateOf<String?>(null) }; var pendingDelete by remember { mutableStateOf<File?>(null) }
    // V17: library selection stored by chip NAME (group_name), not bare
    // index — genre chips insert before playlists and must never shift a
    // saved playlist selection. One-time derivation from the migrated
    // legacy index (sorts + groups + playlists layout).
    var groupName by remember { mutableStateOf(sp.getString("group_name", null) ?: run {
        val names = LIB_SORTS + LIB_GROUPS + lib.names
        val idx0 = group.coerceIn(0, maxOf(0, names.size - 1))
        val derived = when {
            idx0 < LIB_SORTS.size + LIB_GROUPS.size -> names[idx0]
            idx0 < names.size -> "pl:" + lib.names[idx0 - LIB_SORTS.size - LIB_GROUPS.size]
            else -> "A-Z"
        }
        sp.edit().putString("group_name", derived).apply(); derived
    }) }
    fun setGroupName(n: String) { groupName = n; sp.edit().putString("group_name", n).apply() }
    // V17 Add flow: from phone (file picker) or Find Songs
    var showAddSheet by remember { mutableStateOf(false) }
    // V26 first-install Save account prompt: seen once, Skip = guest.
    var showSavePrompt by remember {
        mutableStateOf(!sp.getBoolean("save_prompt_seen", false) &&
            Backend.linkedEmail(sp) == null && !Backend.googleLinked(sp))
    }
    // 1.0 first-run tutorial: fresh installs (no songs, no
    // plays, never taught) pick a preset song after the
    // Save-account prompt. Restored/existing players skip it;
    // Settings can replay it any time.
    var showTutorialPick by remember {
        mutableStateOf(!tutorialDone(sp) &&
            sp.getInt("plays", 0) == 0 && listSongs(ctx).isEmpty())
    }
    var tutorialPending by remember { mutableStateOf(false) }
    // 1.0.1: calibration is the first thing a fresh player sees,
    // before Save account and before the tutorial song pick, so
    // nobody has to discover audio offset buried in Settings.
    // Existing/restored players (songs or plays present) skip it.
    var showCalibrationIntro by remember {
        mutableStateOf(!sp.getBoolean("calibration_intro_done", false) &&
            !tutorialDone(sp) && sp.getInt("plays", 0) == 0 &&
            listSongs(ctx).isEmpty())
    }
    var calibratingFirstRun by remember { mutableStateOf(false) }
    fun finishCalibrationIntro() {
        sp.edit().putBoolean("calibration_intro_done", true).apply()
        showCalibrationIntro = false; calibratingFirstRun = false
    }
    var notice by remember { mutableStateOf<String?>(null) } // V24 plain messages ("Offline" style)
    // In-app update check: GitHub latest release, on open /
    // foreground / every 30 min, silent on failure. Prompt waits behind
    // calibration / Save account / tutorial, never over gameplay.
    var appUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    var updateProgress by remember { mutableStateOf<Float?>(null) }
    var updateFile by remember { mutableStateOf<File?>(null) }
    var updateError by remember { mutableStateOf("") }
    var updateJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun installUpdate(file: File) {
        // Android install prompt, in-app. If installs from
        // AfroTap are not allowed yet, Android sends the player
        // to that setting; the downloaded file stays ready and
        // the button becomes Install.
        if (android.os.Build.VERSION.SDK_INT >= 26 &&
            !ctx.packageManager.canRequestPackageInstalls()) {
            runCatching {
                ctx.startActivity(android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + ctx.packageName)))
            }.onFailure { updateError = "Allow installs from AfroTap in Settings" }
            return
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(
            ctx, "com.afrotap.app.fileprovider", file)
        runCatching {
            ctx.startActivity(android.content.Intent(
                android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(uri,
                    "application/vnd.android.package-archive")
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        }.onFailure { updateError = "Could not open installer" }
    }
    // Update cadence: on open, on foreground return, then
    // every 30 minutes while open. Never over an open prompt.
    LaunchedEffect(appResumes) {
        while (true) {
            if (appUpdate == null) appUpdate = withContext(Dispatchers.IO) {
                runCatching { UpdateCheck.fetch(ctx, sp) }.getOrNull()
            }
            delay(30 * 60 * 1000L)
        }
    }
    var saveBusy by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf("") }
    // V43 Save-account Google: native account picker first (no
    // browser / Supabase ref), browser flow automatic fallback
    // when native is unconfigured or unavailable. Cancel is a
    // no-op; server refusal stays plain on the prompt.
    fun googleSave(signInOverride: Boolean? = null) {
        if (saveBusy) return
        saveBusy = true; saveError = ""
        val signIn = signInOverride ?: Backend.googleSignInMode(sp)
        fun browser() {
            scope.launch(Dispatchers.IO) {
                var err: String? = null
                val url = try {
                    if (signIn) Backend.googleSignInUrl(sp)
                    else {
                        Backend.autoConnect(sp, force = true)
                        Backend.googleLinkUrl(sp)
                    }
                } catch (e: Exception) {
                    err = Backend.friendlyError(e); null
                }
                withContext(Dispatchers.Main) {
                    saveBusy = false
                    when {
                        url == null -> saveError = err ?: "Offline"
                        runCatching {
                            ctx.startActivity(android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                Uri.parse(url)))
                        }.isSuccess -> {
                            sp.edit().putBoolean(
                                "save_prompt_seen", true).apply()
                            showSavePrompt = false
                        }
                        else -> saveError = "Could not open browser"
                    }
                }
            }
        }
        if (!GoogleNative.available(sp)) { browser(); return }
        scope.launch {
            try {
                if (!signIn) withContext(Dispatchers.IO) {
                    Backend.autoConnect(sp, force = true)
                }
                val r = GoogleNative.requestIdToken(ctx, sp)
                withContext(Dispatchers.IO) {
                    if (signIn) Backend.signInWithGoogleIdToken(
                        sp, r.idToken, r.rawNonce)
                    else Backend.linkGoogleIdToken(
                        sp, r.idToken, r.rawNonce)
                }
                saveBusy = false
                sp.edit().putBoolean("save_prompt_seen", true).apply()
                showSavePrompt = false
                notice = "Account saved"
            } catch (e: GoogleNative.Cancelled) {
                saveBusy = false
            } catch (e: GoogleNative.Unavailable) {
                browser()
            } catch (e: Exception) {
                saveBusy = false
                saveError = Backend.friendlyError(e)
            }
        }
    }
    // V29 ghost songs: bumped when the server score cache refreshes
    var ghostTick by remember { mutableIntStateOf(0) }
    var showYt by remember { mutableStateOf(false) }
    // V25: Popular/challenge/tournament tap seed — query to auto-run
    // in Find Songs + title to take straight to download confirm
    var ytSeed by remember { mutableStateOf<Pair<String, String?>?>(null) }
    LaunchedEffect(Unit) {
        if (!sp.getBoolean("m50", false)) {
            val e = sp.edit().putBoolean("m50", true)
            for (f in listSongs(ctx)) { val old = tierMax(sp.getInt("tier_${f.name}", 0))
                for (k in listOf("s5_${f.name}#0", "best_${f.name}")) sp.getString(k, null)?.split("|")?.let { parts ->
                    val v = parts.getOrNull(1)?.toLongOrNull()
                    if (v != null && old > 0) e.putString(k, "${parts[0]}|${v * 50000L / old}") } }
            e.apply()
        }
        runCatching { withContext(Dispatchers.Default) { for (f in listSongs(ctx)) envelopeFor(ctx, f) } }
        // V17 genre lazy backfill: embedded tags free, max 5 online
        // artist lookups per session, never bulk-on-launch.
        withContext(Dispatchers.IO) { runCatching { genreBackfill(ctx, sp, listSongs(ctx)) } }
        // V28 canonical-tier migration: any song without a tier28_
        // value recomputes in the background (one at a time, no UI,
        // no autoplay) so library badges converge on the canonical
        // tier without opening every song. Current song is handled
        // first by ensureMeta.
        for (f in listSongs(ctx))
            if (storedNaturalTier(sp, f.name) !in 0..2 && !isBadSong(sp, f))
                PreAnalyse.enqueue(ctx, sp, f)
    }
    var vib by remember { mutableStateOf(sp.getBoolean("vib", true)) }
    var fail by remember { mutableStateOf(true) }
    var pvOn by remember { mutableStateOf(true) }
    var songs by remember { mutableStateOf(listSongs(ctx)) }
    // V20 crash-loop fix: a YouTube download wrote "cur" as a String while
    // startup reads Int — ClassCastException on every cold start. Heal any
    // poisoned value instead of crashing (writer fixed at YtSearch onDone).
    var cur by remember { mutableIntStateOf(runCatching { sp.getInt("cur", 0) }
        .getOrElse { sp.edit().remove("cur").apply(); 0 }) }
    var busy by remember { mutableStateOf("") }
    // V26: after a file-picker import, ignore play requests briefly —
    // a tap queued through the picker/activity return must never
    // auto-play the stale current song into the game screen.
    var importGuardUntil by remember { mutableLongStateOf(0L) }
    var play by remember { mutableStateOf<Launch?>(null) }
    // V28 live race: the request that opened the race screen, and
    // whether a Find Songs download should return to the lobby
    // (guest fetching the host's song) instead of going home.
    var raceRequest by remember { mutableStateOf<RaceRequest?>(null) }
    var raceDownloadReturn by remember { mutableStateOf(false) }
    // R9-2: decoded covers/themes cached by song; neighbours preload into the
    // same cache, so a swipe swap never blanks the disc or re-decodes.
    // R10-2: the caches are also READ synchronously in composition below.
    // Before, disc/tcur were state set inside LaunchedEffect(curFile) — i.e.
    // AFTER the swap composition — so the first frame at centre showed the
    // new title over the OLD disc/accent, then popped to the new cover a
    // frame later. That pop read as judder at the end of every slide.
    // Now a cache hit is correct on the swap frame itself; the *Fill states
    // only exist to trigger recomposition when an async decode lands.
    // Caches are mutated from IO threads, hence synchronized (briefly —
    // never held across a decode).
    // V34: access-ordered + bounded below — this was an unbounded
    // map of 512px cover bitmaps retained for the whole process,
    // exactly the heap a race entry then allocates against.
    val discCache = remember { LinkedHashMap<String, ImageBitmap?>(16, 0.75f, true) }
    val themeCache = remember { HashMap<String, ThemeColors?>() }
    var themeFill by remember { mutableStateOf<Pair<String, ThemeColors?>?>(null) }
    var metaTick by remember { mutableIntStateOf(0) }
    val idx = if (songs.isEmpty()) 0 else cur.coerceIn(0, songs.size - 1); val curFile = songs.getOrNull(idx)
    val tcRaw: ThemeColors? = curFile?.let { f ->
        synchronized(themeCache) { if (themeCache.containsKey(f.name)) themeCache[f.name] else themeFill?.takeIf { it.first == f.name }?.second }
    }
    // Hold the last wash while a never-seen theme decodes (no default-blue
    // flash); the disc above is strict, it never shows the previous song.
    var tcHold by remember { mutableStateOf<ThemeColors?>(null) }
    SideEffect { if (tcRaw != null) tcHold = tcRaw }
    val tc = tcRaw ?: tcHold
    suspend fun ensureMeta(f: File) {
        if (isBadSong(sp, f)) return
        val newEngine = false
        if (storedNaturalTier(sp, f.name) in 0..2 && sp.contains("pv_${f.name}")) return
        withContext(Dispatchers.Default) {
            val p = decode(f); val a0 = cachedAnalysis(f.name, newEngine) { analyze(p, newEngine) }
            val sec = sections(a0).maxByOrNull { it.energy }
            // V28 canonical tier: same trimmed analysis + voice
            // track buildLaunch charts from, so the home badge can
            // never disagree with the played chart/cap (the old
            // provisional no-voice badge could). Voice track is
            // disk-cached by fingerprint after first compute.
            val a = a0.trimmed(crescendoEnd(a0, newEngine))
            val tier = canonicalTier(a, sustainTrack(p) {})
            saveDna(sp, f.name, a0); storeSongTier(sp, f.name, tier)
            sp.edit().putFloat("pv_${f.name}", (sec?.start ?: (a0.dur * .3)).toFloat()).apply()
        }
    }
    LaunchedEffect(curFile?.name) {
        val f = curFile ?: return@LaunchedEffect
        // containsKey, not null-check: a cached null means "no cover", and
        // re-decoding those on every visit was pure waste (R10-2).
        if (synchronized(themeCache) { !themeCache.containsKey(f.name) }) {
            val t = runCatching { withContext(Dispatchers.IO) { prepareCover(ctx, f) } }.getOrNull()
            synchronized(themeCache) { themeCache[f.name] = t }; themeFill = f.name to t
        }
        // cover decode is owned by the pager pages (HomeSongPage), incl. neighbours
        // Only tick (and so recompose) when meta was actually missing;
        // ticking on every swap stacked a whole-App recomposition onto the
        // slide settle for no change (R10-2).
        val metaMissing = storedNaturalTier(sp, f.name) !in 0..2 || !sp.contains("pv_${f.name}")
        if (metaMissing) try { ensureMeta(f); metaTick++ } catch (e: Throwable) { markBadSong(sp, f) }
    }
    val quiet = screen == "game" || screen == "cal" || screen == "race" || !Boot.ready
    LaunchedEffect(quiet, curFile?.name, pvOn, appResumes) {
        val f = curFile
        if (!quiet && pvOn && f != null) {
            // R10-2: Preview.play() runs MediaPlayer.setDataSource on the
            // main thread (synchronous file parse). Firing it on the swap
            // frame stacked that hitch on the slide settle; a short delay
            // moves it clear, and rapid swipes cancel it before it starts
            // instead of thrashing the player per song passed.
            delay(300)
            Preview.play(f, (sp.getFloat("pv_${f.name}", -1f) * 1000).toInt())
            for (i in 1..10) { Preview.volume(i * .09f); delay(80) }
            while (true) { delay(28_000); Preview.restart() }
        } else Preview.stop()
    }
    DisposableEffect(quiet, curFile?.name, pvOn, appResumes) { onDispose { Preview.stop() } }
    BackHandler(enabled = showYt || showAddSheet) { showYt = false; showAddSheet = false }
    BackHandler(enabled = !showYt && !showAddSheet && screen in MAJOR_ROUTES && screen != "home") { goBack() }
    // R7-5: the ONE accent (== stages[0] == results/gameplay), not a separate pick
    val accent = if (tc != null) argb(tc.accent) else DefaultStages[0]
    val accent2 = tc?.stages?.getOrNull(1)?.let { argb(it) } ?: Color(0xFFFFEFF3)
    // V40 dark adaptive only (light theme removed).
    applyTheme(sp, accent, true)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u == null) importGuardUntil = System.currentTimeMillis() + 1_500
        if (u != null) scope.launch {
            busy = "Saving song"
            importGuardUntil = System.currentTimeMillis() + 60_000
            try {
                // V28 fast import: copy + streaming hash + exact-duplicate
                // check only on the busy path. Cross-source fingerprint
                // merge and pre-analysis run in the background below —
                // a duplicate no longer holds the loading vinyl for a
                // full analysis, and a new song is usable at once.
                val r = withContext(Dispatchers.IO) { importSongFile(ctx, sp, u) }
                songs = listSongs(ctx)
                cur = songs.indexOfFirst { it.name == r.file.name }.coerceAtLeast(0)
                sp.edit().putInt("cur", cur).apply()
                play = null; loading = null; go("songs")
                notice = if (r.duplicate) "Merged" else "Added"
                busy = ""
                if (!r.duplicate) {
                    val added = r.file
                    scope.launch(Dispatchers.IO) {
                        val before = listSongs(ctx).size
                        val survivor = runCatching {
                            mergeDuplicateOf(ctx, sp, added)
                        }.getOrDefault(added)
                        val merged = survivor.name != added.name ||
                            listSongs(ctx).size < before
                        runCatching { prepareCover(ctx, survivor) }
                        if (merged) {
                            withContext(Dispatchers.Main) {
                                songs = listSongs(ctx)
                                cur = songs.indexOfFirst {
                                    it.name == survivor.name
                                }.coerceAtLeast(0)
                                sp.edit().putInt("cur", cur).apply()
                                lib.refresh(); notice = "Merged"
                            }
                        } else {
                            // New song: analysis in background, never
                            // blocking the library, never auto-play.
                            PreAnalyse.enqueue(ctx, sp, survivor)
                        }
                    }
                }
            } catch (e: Throwable) {
                go("songs")
                notice = plainError(e, "Could not save that song")
            } finally {
                busy = ""
                importGuardUntil = System.currentTimeMillis() + 1_500
            }
        }
    }
    // V24 backup: one file, export + restore from Settings
    var backupMsg by remember { mutableStateOf("") }
    var pendingRestore by remember { mutableStateOf<String?>(null) }
    val backupExport = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")) { u ->
        if (u != null) scope.launch(Dispatchers.IO) {
            backupMsg = try {
                val text = exportBackup(ctx, sp)
                val out = ctx.contentResolver.openOutputStream(u, "wt")
                    ?: throw SongRejected("Could not save backup")
                out.bufferedWriter().use { it.write(text) }
                "Backup saved"
            } catch (e: Throwable) { plainError(e, "Could not save backup") }
        }
    }
    val backupImport = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) scope.launch(Dispatchers.IO) {
            try {
                val input = ctx.contentResolver.openInputStream(u)
                    ?: throw SongRejected("Could not read backup")
                val bytes = input.use {
                    val buf = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(64 * 1024); var total = 0
                    while (true) {
                        val n = it.read(chunk); if (n < 0) break
                        total += n
                        if (total > 20 * 1024 * 1024) throw SongRejected("Not an AfroTap backup")
                        buf.write(chunk, 0, n)
                    }
                    buf.toByteArray()
                }
                pendingRestore = bytes.toString(Charsets.UTF_8)
            } catch (e: Throwable) {
                backupMsg = plainError(e, "Could not read backup")
            }
        }
    }
    /**
     * Build a playable Launch for [f]. Tier is canonical
     * (Analyzer.canonicalTier) for normal play and race alike, so
     * badge, chart density, cap and leaderboard agree on every
     * phone. Race additionally pins two-hands on and deep
     * analysis off on BOTH phones, so the same song produces the
     * identical chart whatever each player's own settings say.
     */
    suspend fun buildLaunch(
        f: File, race: Boolean = false, tutorial: Boolean = false,
        onBusy: (String) -> Unit = {},
    ): Launch = withContext(Dispatchers.Default) {
        val newEngine = false // V29 auto engine, same normal + race
        val p = decode(f); clearBadSong(sp, f.name)
        envelopeFor(ctx, f, p); val a0 = cachedAnalysis(f.name, newEngine) { analyze(p, newEngine) }
        val a = a0.trimmed(crescendoEnd(a0, newEngine))
        val voice = sustainTrack(p) { onBusy("Finding long notes $it%") }
        // V28 canonical tier: pure function of the trimmed
        // analysis + voice, no stored hysteresis, no engine
        // setting — same song, same tier/density/cap everywhere.
        val tier = canonicalTier(a, voice)
        val sec = sections(a0).maxByOrNull { it.energy }; saveDna(sp, f.name, a0)
        storeSongTier(sp, f.name, tier)
        if (!race) sp.edit().putFloat("bpm_${f.name}", a.bpm.toFloat())
            .putFloat("pv_${f.name}", (sec?.start ?: (a0.dur * .3)).toFloat()).apply()
        // V29: deep separation no longer feeds any chart; the
        // auto pick is a pure function of analysis + voice, so
        // both race phones and the leaderboard see one chart.
        val t2 = prepareCover(ctx, f); val big = coverBitmap(f, 512)?.asImageBitmap() ?: loadThumb(ctx, f.name); val (title, artist) = songInfo(ctx, f)
        // V24: pre-analysis may already have built this chart
        val two = if (race) true else sp.getBoolean("two", true)
        val chartKey = ChartCache.key(f, false, two, tier, false)
        val fullChart = ChartCache.get(chartKey)
            ?: autoChart(a, voice, tier, twoHandsChart = two).notes
                .also { ChartCache.put(chartKey, it) }
        // Tutorial plays a sparse guided slice of the same
        // chart; the cached full chart is never mutated.
        val chart = if (tutorial) tutorialChart(fullChart, a) else fullChart
        // V24: too few beats is a plain state, not a broken game
        if (chart.size < MIN_NOTES) throw SongRejected("Could not find enough beats")
        Launch(f.name, title, artist, p, a, chart,
            tier, skinned(thOf(t2, big, false), sp),
            naturalMax(tier), tutorial = tutorial)
    }
    fun open(f: File, tutorial: Boolean = false) {
        if (System.currentTimeMillis() < importGuardUntil) return
        // V24: deleted/corrupt/oversized songs get a plain state, never a crash
        if (!f.isFile) { notice = "Song missing"; songs = listSongs(ctx); return }
        if (f.length() > MAX_FILE_BYTES) { notice = "File too large — over 150 MB"; return }
        loading = f
        // V15 single difficulty, both engines: no chosen version anywhere.
        if (busy.isNotEmpty()) return
        play = null; busy = "Listening to the beat"
        scope.launch {
            try {
                play = buildLaunch(f, tutorial = tutorial) { busy = it }
                // V35: mark the attempt (one-hand frozen here)
                // before the game screen can bank anything.
                if (!tutorial) play?.let { beginPlayRun(sp, it.name) }
                go("game"); busy = ""
            } catch (e: Throwable) {
                busy = ""; loading = null
                if (e !is SongRejected) markBadSong(sp, f)
                notice = plainError(e, "Could not read that song")
            }
        }
    }
    fun leave() { play = null; resetHome() }
    // V25: Popular/challenge/tournament tap — play the library copy
    // if owned (artist tags may differ), else Find Songs opens with
    // the search already running to the download confirm. No dead page.
    fun findOnly(title: String, artist: String) {
        // V26 Popular popup Download: not owned, go straight to the
        // Find Songs search/download confirm — never play a library
        // copy the popup already decided is not there.
        ytSeed = listOf(title, artist).filter { it.isNotBlank() }
            .joinToString(" ") to title
        showYt = true
    }
    fun openOrFind(title: String, artist: String) {
        val f = findLibrarySong(ctx, title, artist)
        if (f != null) { go("home"); open(f) } else {
            ytSeed = listOf(title, artist).filter { it.isNotBlank() }
                .joinToString(" ") to title
            showYt = true
        }
    }
    // V25: merge cross-source duplicates already in the library
    // (both copies added before the fingerprint merge existed).
    // Title-gated pairs only, off-main; plain notice if it merged.
    LaunchedEffect(Unit) {
        val merged = withContext(Dispatchers.IO) {
            runCatching { dedupeLibrary(ctx, sp) }.getOrDefault(0)
        }
        if (merged > 0) {
            songs = listSongs(ctx)
            cur = cur.coerceIn(0, maxOf(0, songs.size - 1))
            lib.refresh()
            notice = "Duplicates merged"
        }
    }
    // V34 race/game memory diet: shed home cover bitmaps before
    // the game/race allocates its PCM, player and tiles. Home
    // re-decodes current + neighbours on return (thumb/embedded).
    LaunchedEffect(screen) {
        if (screen == "race" || screen == "game")
            synchronized(discCache) { discCache.clear() }
    }
    LaunchedEffect(screen, appResumes) {
        if (screen == "songs" || screen == "account") {
            withContext(Dispatchers.IO) {
                runCatching { Backend.refreshRestore(sp) }
            }
            ghostTick++
        }
    }
    Box(Modifier.fillMaxSize().background(if (Mat.light) Mat.Bright else Night)) {
        // screen changes slide+fade — no hard cuts anywhere (item 13)
        androidx.compose.animation.AnimatedContent(screen,
            // V33: explicit bounded size — entering/exiting screens
            // (race lobby, hubs, settings all verticalScroll) must
            // never be measured with infinite max height.
            modifier = Modifier.fillMaxSize(), transitionSpec = {
            (androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.tween(340)) { it / 4 } +
                androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(340))) togetherWith
            (androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(340)) { -it / 4 } +
                androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(240)))
        }, label = "screen") { shown ->
        when (shown) {
            "home" -> Box(Modifier.fillMaxSize().background(
                if (Mat.light) brightBrush(accent)
                else Brush.linearGradient(listOf(lerp(accent, Color.Black, .45f), lerp(accent, Color.Black, .85f), Color(0xFF05060A))))) { // R7-5 same wash as results; V29 light = actual white + faint song tint
                val env = previewEnv(if (pvOn) curFile else null)
                // R13-7 REBUILD (7th attempt, structural — not another
                // tweak): the home disc/title are a real HorizontalPager.
                // The old hand-rolled dragX slide, neighbour map, midpoint
                // title swap and settle/step animations are deleted. The
                // pager owns finger-following, fling and snap; each page
                // owns its own title+disc (no crossfade, no ghost) and
                // preloads its cover/info/theme off-thread, with
                // beyondViewportPageCount = 1 keeping both neighbours
                // composed and decoded before a swipe reaches them.
                // Virtual infinite pages (HOME_PAGER_LOOPS laps, started in
                // the middle) keep the old wrap-around at both ends.
                // NOT claimed smooth — Aburosinzu's phone decides.
                val nSongs = songs.size
                val pager = key(nSongs) {
                    rememberPagerState(
                        initialPage = if (nSongs == 0) 0
                            else HOME_PAGER_LOOPS * nSongs / 2 -
                                (HOME_PAGER_LOOPS * nSongs / 2) % nSongs + idx,
                        pageCount = { if (nSongs == 0) 1 else HOME_PAGER_LOOPS * nSongs })
                }
                var suppressSwipeSfx by remember { mutableStateOf(false) }
                val idxNow by rememberUpdatedState(idx)
                // Settled page is the selection: Play/best/tier/preview all
                // key off cur, exactly as they keyed off the old swap.
                LaunchedEffect(pager, nSongs) {
                    if (nSongs == 0) return@LaunchedEffect
                    snapshotFlow { pager.settledPage }.collect { page ->
                        val song = ((page % nSongs) + nSongs) % nSongs
                        if (song != idxNow) { cur = song; sp.edit().putInt("cur", song).apply() }
                        // Recentre long before the virtual ends (invisible:
                        // same song, instant jump) so wrap never runs out.
                        if (page < nSongs * 10 ||
                            page > HOME_PAGER_LOOPS * nSongs - nSongs * 10) {
                            suppressSwipeSfx = true
                            pager.scrollToPage(HOME_PAGER_LOOPS * nSongs / 2 -
                                (HOME_PAGER_LOOPS * nSongs / 2) % nSongs + song)
                            suppressSwipeSfx = false
                        }
                    }
                }
                // External selection changes (library tap, Discover, import)
                // jump the pager to that song; pager-driven cur changes
                // already match and no-op here.
                LaunchedEffect(idx, nSongs) {
                    if (nSongs == 0 || pager.isScrollInProgress) return@LaunchedEffect
                    val pageSong = ((pager.currentPage % nSongs) + nSongs) % nSongs
                    if (pageSong != idx) {
                        suppressSwipeSfx = true
                        pager.scrollToPage(pager.currentPage + (idx - pageSong))
                        suppressSwipeSfx = false
                    }
                }
                // R8-2: swipe whoosh fires during the slide (page crossing),
                // not after it; silent for the initial page and instant jumps.
                LaunchedEffect(pager, nSongs) {
                    if (nSongs <= 1) return@LaunchedEffect
                    var first = true
                    snapshotFlow { pager.currentPage }.collect {
                        if (first) first = false
                        else if (!suppressSwipeSfx) Sfx.play("swipe", .35f, 250) // throttled: multi-page fling = one whoosh
                    }
                }
                HomeBackdrop(pager, accent,
                    tc?.stages?.getOrNull(1)?.let { argb(it) } ?: Color(0xFFFFEFF3), env)
                // One difficulty per song in both engines: tier badge only,
                // one best (stars/score) under that tier. No selector.
                val tier = remember(curFile?.name, metaTick) { curFile?.let { storedNaturalTier(sp, it.name) } ?: -1 }
                val best = curFile?.let { songBest(sp, it.name) }
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceBetween, Alignment.Top) {
                        // V30: banner/avatar tap = YOU page. Account
                        // is a row inside YOU, never straight from
                        // the banner.
                        HomeProfilePill(sp, { go("identity") }, Modifier.weight(1f),
                            stars = remember(songs, screen) { totalStars(sp, songs) })
                        Spacer(Modifier.width(8.dp))
                        // Coin pill pinned top next to the gear; tap = Store.
                        // Gear centred on the banner pill (56dp tall).
                        Row(Modifier.height(56.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            V13CoinPill(sp, Modifier.clip(RoundedCornerShape(999.dp)).clickable { go("store") })
                            // V31 slim bell (38dp) beside coin pill + gear
                            NotificationBell(sp) { go("notifications") }
                            SettingsGear(size = 52.dp) { go("set") }
                        }
                    }
                    dailyName(sp, songs)
                    // V38: the five hubs sit in ONE quiet glass rail
                    // under the header — never flanking the disc, so
                    // the disc is clear and the swipe is unobstructed
                    // edge to edge, and the song/disc own the screen.
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp)
                        .gameSurface(Mat.Panel, radius = 20.dp)
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                        Arrangement.SpaceEvenly, Alignment.Top) {
                        HubRailButton("starswirl", "Style") { go("style") }
                        HubRailButton("checklist", "Missions", badge = !v13SeasonClaimed(sp)) { go("missions") }
                        HubRailButton("gem", "Store") { go("store") }
                        HubRailButton("route", "Journey") { go("journey") }
                        HubRailButton("trophy", "Online") { go("online") }
                    }
                    // V29: disc raised toward the hubs (he agreed it
                    // sat too low); cassette hero keeps V28 balance.
                    Spacer(Modifier.weight(if (heroIsCassette(sp)) 1f else .55f))
                    // Arrows animate the pager one page (wrap via virtual
                    // pages); ignored mid-scroll, like the old stepping guard.
                    fun stepSong(dir: Int) {
                        if (nSongs > 1 && !pager.isScrollInProgress)
                            scope.launch { pager.animateScrollToPage(pager.currentPage + dir) }
                    }
                    // Disc pager alone in its band (V16): nothing overlays
                    // its edges, so the swipe owns the full width.
                    HomeSongPager(pager, songs, sp, accent, env, discCache, themeCache)
                    Spacer(Modifier.height(10.dp))
                    // V41 centre composition: star icons centred,
                    // score (or NOT PLAYED YET) centred under
                    // them, difficulty pill BELOW both — a
                    // property of the song, not a selector.
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Stars(best?.first ?: 0, 22.sp)
                        Text(if (best != null) "BEST %,d".format(best.second) else "NOT PLAYED YET",
                            color = Mat.Cream, fontFamily = Display, fontSize = 13.sp,
                            letterSpacing = 2.sp, fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 5.dp))
                        Box(Modifier.padding(top = 9.dp)
                            .gameSurface(Mat.Burgundy, radius = 999.dp)
                            .padding(horizontal = 14.dp, vertical = 5.dp)) {
                            Text(if (tier in 0..2) TIER_NAMES[tier].uppercase() else "···",
                                color = Mat.OnAccent, fontFamily = Display,
                                fontSize = 11.sp, letterSpacing = 1.5.sp,
                                fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                    Spacer(Modifier.weight(if (heroIsCassette(sp)) 1f else 1.45f))
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        GameIconButton("chevL", size = 56.dp) { stepSong(-1) }
                        if (curFile != null) Pill("Play", Modifier.width(200.dp)) { open(curFile) } else Pill("Add song", Modifier.width(200.dp)) { showAddSheet = true }
                        GameIconButton("chevR", size = 56.dp) { stepSong(1) }
                    }
                    Spacer(Modifier.height(70.dp))
                }
            }
            "identity" -> HubScaffold("YOU", sp, accent, accent2, { go("store") }, { go("set") }) {
                IdentityScreen(sp, listSongs(ctx), { go("style") }) { go("account") }
            }
            "account" -> HubScaffold("ACCOUNT", sp, accent, accent2, { go("store") }, { go("set") }) {
                OnlineCard(sp, onOpenUrl = { url ->
                    runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url))) }.isSuccess
                }, onExportBackup = {
                    backupMsg = ""
                    runCatching { backupExport.launch("afrotap-backup.json") }
                        .onFailure { backupMsg = "No file app found" }
                }, onImportBackup = {
                    backupMsg = ""
                    runCatching { backupImport.launch(arrayOf("application/json", "text/plain", "*/*")) }
                        .onFailure { backupMsg = "No file app found" }
                }, backupMsg = backupMsg)
            }
            "style" -> HubScaffold("STYLE", sp, accent, accent2, { go("store") }, { go("set") }) {
                StyleHub(sp, listSongs(ctx)) { go("store") }
            }
            "store" -> HubScaffold("STORE", sp, accent, accent2, { go("store") }, { go("set") }) {
                StoreHub(sp) { go("missions") }
            }
            "missions" -> HubScaffold("MISSIONS", sp, accent, accent2, { go("store") }, { go("set") }) {
                MissionsHub(sp, listSongs(ctx)) { f -> go("home"); open(f) }
            }
            "journey" -> HubScaffold("JOURNEY", sp, accent, accent2, { go("store") }, { go("set") }) {
                JourneyHub(sp, listSongs(ctx)) { f -> go("home"); open(f) }
            }
            "online" -> HubScaffold("ONLINE", sp, accent, accent2, { go("store") }, { go("set") }) {
                OnlineHubPage(sp,
                    onChallenge = { _, title, artist -> openOrFind(title, artist) },
                    onPickPopular = { title, artist -> findOnly(title, artist) },
                    onPlaySong = { f -> go("home"); open(f) },
                    onPlayTournament = { _, title, artist -> openOrFind(title, artist) },
                    onRace = { friendId, username ->
                        raceRequest = RaceRequest.Invite(friendId, username)
                        go("race")
                    },
                    onOpenRace = { req -> raceRequest = req; go("race") })
            }
            "notifications" -> HubScaffold("NOTIFICATIONS", sp, accent, accent2, { go("store") }, { go("set") }) {
                NotificationsPage(sp,
                    onRaceInvite = { code ->
                        raceRequest = RaceRequest.Join(code)
                        go("race")
                    },
                    onPlaySong = { title, artist -> openOrFind(title, artist) },
                    onOpenOnline = { go("online") })
            }
            "songs" -> AdaptiveBackdrop(accent, accent2) { Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 70.dp)) {
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("ALL SONGS", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, letterSpacing = 3.sp)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.clip(CircleShape).clickable { go("identity") }) { Avatar(sp.getInt("avatar", 0), 40.dp) }
                        GameChip("Discover", selected = true, color = Mat.Burgundy) { showWheel = true }
                        SettingsGear { go("set") }
                    }
                }
                val libIdx = remember { LibraryIndex.load(ctx, sp) }
                // V17 genre chips: genres with >=3 songs, cap 6, after DNA
                // groups and before playlists. Identity is name-based.
                val genreChips = remember(songs) {
                    genreCounts(sp, songs) { songInfo(ctx, it) }.filter { it.second >= 3 }.take(6)
                }
                val chipExtra = LIB_GROUPS + genreChips.map { "${it.first} · ${it.second}" } + lib.names + NEW_LIST_LABEL
                val chipIds = LIB_SORTS + LIB_GROUPS + genreChips.map { "genre:" + it.first } +
                    lib.names.map { "pl:" + it } + NEW_LIST_LABEL
                val grp = chipIds.indexOf(groupName).takeIf { it >= 0 } ?: 0
                LibrarySearchBar(query, grp, { query = it }, { if (it == chipIds.size - 1) showNewList = true else setGroupName(chipIds[it]) }, chipExtra)
                val shown = arrangeLib(songs, sp, query, grp, libIdx, lib, { songInfo(ctx, it) }, genreChips.map { it.first })
                // V29 ghost songs: server scores for songs not on
                // this phone (restored account), cached in prefs so
                // they show offline. Only in the All Songs sorts —
                // favourites/playlists/genres stay library-only —
                // and hidden once the library owns the song again
                // (normalised title/artist). Tap = Find Songs exact
                // re-download confirm, never autoplay.
                val allGhosts = remember(songs, ghostTick, appResumes) {
                    Backend.cachedGhosts(sp) }
                val ownedInfo = remember(songs) { songs.map {
                    runCatching { songInfo(ctx, it) }
                        .getOrDefault("" to "") } }
                val visibleGhosts = if (grp >= LIB_SORTS.size) emptyList()
                    else allGhosts.filter { g ->
                        val gt = Backend.ghostNorm(g.title)
                        val ga = Backend.ghostNorm(g.artist)
                        val owned = ownedInfo.any { (t, a) ->
                            val ot = Backend.ghostNorm(t)
                            val oa = Backend.ghostNorm(a)
                            ot == gt && (oa == ga || oa.isBlank() ||
                                ga.isBlank() || oa.contains(ga) ||
                                ga.contains(oa))
                        }
                        !owned && (query.isBlank() ||
                            g.title.contains(query, true) ||
                            g.artist.contains(query, true))
                    }.sortedBy { it.title.lowercase() }
                if (songs.isEmpty() && visibleGhosts.isEmpty())
                    Text("Add a FLAC, WAV, M4A, OPUS or MP3", color = Mat.Cream.copy(alpha = .7f), fontSize = 14.sp, modifier = Modifier.weight(1f).padding(top = 24.dp))
                if (songs.isNotEmpty() || visibleGhosts.isNotEmpty()) LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    items(shown.size) { j ->
                        val i = songs.indexOf(shown[j].second); if (i < 0) return@items
                        if (shown[j].first.isNotEmpty() && (j == 0 || shown[j - 1].first != shown[j].first)) Text(shown[j].first, color = Mat.Rose, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(vertical = 6.dp))
                        val f = songs[i]; val thumb = remember(f.name) { loadThumb(ctx, f.name) }; val (t1, a1) = remember(f.name) { songInfo(ctx, f) }
                        // best medal across versions, from best score / that version's max (shared StatMath API)
                        val medal = (0..2).mapNotNull { mv -> readBest(sp, f.name, mv, tierMax(mv))?.split("|")?.getOrNull(1)?.toDoubleOrNull()?.div(tierMax(mv)) }
                            .maxOrNull()?.let { StatMath.medalOf(it) } ?: 0
                        // One difficulty per song, both engines: tier badge
                        // + its one stars/score. No per-difficulty list.
                        val libTier = storedNaturalTier(sp, f.name); val libBest = songBest(sp, f.name)
                        Row(Modifier.fillMaxWidth().gameSurface(if (i == idx) Mat.PanelHi else Mat.Panel, radius = 18.dp)
                            .clickable { cur = i; sp.edit().putInt("cur", i).apply(); go("home") }
                            .padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            // V39: title/artist wrap on their own lines,
                            // never clipped by the action buttons; meta
                            // is one quiet line under them.
                            Box(Modifier.size(44.dp).gameSurface(Color(0xFF160A10), radius = 22.dp), Alignment.Center) {
                                if (thumb != null) Image(thumb, null, Modifier.size(39.dp).clip(CircleShape), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                                else ChunkyIcon("disc", Mat.Rose, 30.dp)
                            }; Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                // V41: long title/artist scroll
                                // horizontally on one line instead
                                // of wrapping/clipping.
                                SongMarqueeText(t1, Mat.Cream, 16.sp,
                                    fontWeight = FontWeight.SemiBold, lineHeight = 20.sp)
                                SongMarqueeText(a1, Mat.Cream.copy(alpha = .9f), 13.sp,
                                    fontWeight = FontWeight.Medium, lineHeight = 17.sp)
                                val pc = sp.getInt("plays_${f.name}", 0)
                                // V41: star icon + number (never the
                                // word), and no badge count on rows.
                                Row(Modifier.padding(top = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    val hasTier = libTier in 0..2
                                    if (hasTier) Text(TIER_NAMES[libTier],
                                        color = Mat.Gold, fontSize = 12.sp, maxLines = 1)
                                    // V42: medal icon instead of the
                                    // score in the list — the score
                                    // lives on home/details.
                                    libBest?.let { b ->
                                        if (hasTier) Text("  ·  ", color = Mat.Gold, fontSize = 12.sp)
                                        ChunkyIcon("star", Mat.Gold, 13.dp)
                                        Text(" ${b.first}",
                                            color = Mat.Gold, fontSize = 12.sp, maxLines = 1)
                                    }
                                    if (medal > 0) {
                                        Text("  ·  ", color = Mat.Gold, fontSize = 12.sp)
                                        MedalIcon(medal, 18.dp)
                                    }
                                    // V43: play count only in the
                                    // Most played list, nowhere else.
                                    if (pc > 0 && grp == 2) Text(
                                        "  ·  $pc ${if (pc == 1) "play" else "plays"}",
                                        color = Mat.Gold, fontSize = 12.sp, maxLines = 1)
                                }
                            }
                            LibraryRowActions(lib, f.name, size = 32.dp) { pendingSong = f.name; showNewList = true }
                            Box(Modifier.padding(start = 6.dp)) {
                                // R4-1: never delete instantly — confirm first
                                GameIconButton("x", color = Color(0xFF4A1420), iconColor = if (Mat.light) Color(0xFFFFD166) else Color(0xFFFF8A8A), size = 32.dp) { pendingDelete = f }
                            }
                        }
                    }
                    if (visibleGhosts.isNotEmpty()) {
                        item {
                            Text("SAVED SONGS", color = Mat.Rose, fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(vertical = 6.dp))
                        }
                        items(visibleGhosts.size) { gi ->
                            val g = visibleGhosts[gi]
                            Row(Modifier.fillMaxWidth()
                                .gameSurface(Mat.Panel, radius = 18.dp)
                                .clickable { findOnly(g.title, g.artist) }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(44.dp)
                                    .gameSurface(Color(0xFF160A10), radius = 29.dp),
                                    Alignment.Center) {
                                    ChunkyIcon("disc",
                                        Mat.Rose.copy(alpha = .65f), 34.dp)
                                }
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    SongMarqueeText(g.title, Mat.Cream, 16.sp,
                                        fontWeight = FontWeight.SemiBold, lineHeight = 20.sp)
                                    SongMarqueeText(g.artist, Mat.Cream.copy(alpha = .9f), 13.sp,
                                        fontWeight = FontWeight.Medium, lineHeight = 17.sp)
                                    Row(Modifier.padding(top = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        ChunkyIcon("star", Mat.Gold, 13.dp)
                                        Text("${g.stars}", color = Mat.Gold,
                                            fontSize = 12.sp)
                                        // V42: Saved Songs medal is an
                                        // icon, never "Diamond medal"
                                        // text, and no score in the list.
                                        val gMedal = v41MedalFromName(g.medal)
                                            .takeIf { it > 0 }
                                            ?: StatMath.medalOf(g.percent / 100.0)
                                        if (gMedal > 0) {
                                            Text("  ·  ", color = Mat.Gold,
                                                fontSize = 12.sp)
                                            MedalIcon(gMedal, 18.dp)
                                        }
                                    }
                                }
                                GameChip("Download", selected = true) {
                                    findOnly(g.title, g.artist) }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (showNewList) NewListDialog({ n -> lib.create(n)?.let { c -> pendingSong?.let { s0 -> lib.toggle(c, s0) }; setGroupName("pl:$c") }; pendingSong = null; showNewList = false }, { pendingSong = null; showNewList = false })
                pendingDelete?.let { f ->
                    val (dt, da) = remember(f.name) { songInfo(ctx, f) }
                    GameDialog(onDismiss = { pendingDelete = null }) {
                        // R7-3: confirmation only — title + song name, no paragraph
                        Text("DELETE SONG?", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 21.sp, letterSpacing = 1.sp)
                        Spacer(Modifier.padding(top = 6.dp))
                        Text("\u201C$dt\u201D — $da", color = Mat.Cream.copy(alpha = .8f), fontSize = 14.sp, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Spacer(Modifier.padding(top = 16.dp))
                        GameButton("Delete", Modifier.fillMaxWidth(), iconKind = "x") {
                            PreAnalyse.cancel(f.name); ChartCache.forget(f.name)
                            f.delete(); thumbFile(ctx, f.name).delete()
                            runCatching { File(ctx.filesDir, "env_${f.name}").delete() }
                            sp.getString("yt_${f.name}", null)?.let { vid -> sp.edit().remove("yt_video_$vid").apply() }
                            Separation.deleteDeepCache(ctx, f.name); sp.edit().remove("deep_${f.name}")
                            sp.edit().remove("theme6_${f.name}").remove("theme5_${f.name}").remove("theme4_${f.name}").remove("info_${f.name}").remove("tier28_${f.name}").remove("tier_${f.name}").remove("tier_new_${f.name}").remove("tier_classic_${f.name}").remove("pv_${f.name}").remove("meta_engine_${f.name}").remove("genre_${f.name}").remove("yt_${f.name}").remove("hash_${f.name}").remove("bad_${f.name}").apply()
                            cache.remove(analysisKey(f.name, true)); cache.remove(analysisKey(f.name, false)); cache.remove(f.name); songs = listSongs(ctx); pendingDelete = null
                        }
                        Spacer(Modifier.padding(top = 8.dp))
                        GameButton("Cancel", Modifier.fillMaxWidth(), color = Mat.PanelHi, textColor = Mat.Cream) { pendingDelete = null }
                    }
                }
                // V27 Discover both sides: unplayed library songs only
                // (no played fallback — the online DNA side fills the
                // deck; zero unplayed + offline is a plain state).
                // Online land -> Download -> Find Songs size confirm.
                if (showWheel) DiscoveryDialog(
                    songs.filter { libIdx.of(it.name).plays == 0 }, sp,
                    { songInfo(ctx, it) },
                    { f -> val k = songs.indexOf(f); if (k >= 0) { cur = k; sp.edit().putInt("cur", k).apply(); go("home") }; showWheel = false },
                    { t, a -> showWheel = false; findOnly(t, a) },
                    { showWheel = false })
            }
            }
            "set" -> AdaptiveBackdrop(accent, accent2) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 78.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Text("SETTINGS", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, letterSpacing = 3.sp)
                        SettingsGear(active = true) { goBack() }
                    }
                    var two by remember { mutableStateOf(sp.getBoolean("two", true)) }
                    SettingRow("Two hands", "Off = one hand · local only", two, "hand") { two = it; sp.edit().putBoolean("two", it).apply() }
                    SettingRow("Vibration", "", vib, "vibrate") { vib = it; sp.edit().putBoolean("vib", it).apply() }
                    var sfxOn by remember { mutableStateOf(sp.getBoolean("sfx", true)) }
                    SettingRow("Sound effects", "Taps, unlocks, results", sfxOn, "speaker") { sfxOn = it; Sfx.enabled = it; sp.edit().putBoolean("sfx", it).apply(); if (it) Sfx.play("toggle", .5f) }
                    GameCard {
                        Row(verticalAlignment = Alignment.CenterVertically) { ChunkyIcon("speaker", Mat.Rose, 20.dp); Text("  AUDIO OFFSET  ·  ${route.uppercase()}", color = Mat.Cream.copy(alpha = .7f), fontSize = 11.sp, letterSpacing = 2.sp, fontFamily = Display) }
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                            Column {
                                Text("$off ms", color = Mat.Cream, fontFamily = Display, fontSize = 32.sp)
                                Text("RESET TO 0", color = Rose, fontSize = 11.sp, letterSpacing = 1.sp, fontFamily = Display, modifier = Modifier.clickable { off = 0; sp.edit().putInt("off_$route", 0).apply() }.padding(vertical = 6.dp))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { listOf(-10, 10).forEach { d -> Pill(if (d > 0) "+10" else "-10", Modifier.width(84.dp), false) { off = (off + d).coerceIn(-500, 500); sp.edit().putInt("off_$route", off).apply() } } }
                        }
                    }
                    GameButton("Calibrate", Modifier.fillMaxWidth(), color = Mat.PanelHi, textColor = Mat.Cream, iconKind = "metronome") { go("cal") }
                    GameButton("Replay tutorial", Modifier.fillMaxWidth(), color = Mat.PanelHi, textColor = Mat.Cream, iconKind = "play") { showTutorialPick = true }
                    // Manual update check: the automatic prompt's
                    // Later snoozes for 4 hours, so Settings always
                    // offers a way to ask again immediately.
                    GameCard {
                        var updateChecking by remember { mutableStateOf(false) }
                        var updateMsg by remember { mutableStateOf("") }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(42.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) { ChunkyIcon("swap", Mat.OnAccent, 26.dp) }
                            Column(Modifier.padding(start = 12.dp)) {
                                Text("UPDATE", color = Mat.Cream, fontFamily = Display, fontSize = 13.sp, letterSpacing = 2.sp)
                                Text("AfroTap ${UpdateCheck.currentVersion(ctx)}",
                                    color = Mat.Cream.copy(alpha = .75f), fontSize = 12.sp)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        GameButton(if (updateChecking) "Checking…" else "Check for update",
                            Modifier.fillMaxWidth(), color = Mat.PanelHi,
                            textColor = Mat.Cream, iconKind = "swap",
                            enabled = !updateChecking) {
                            updateChecking = true; updateMsg = ""
                            scope.launch {
                                val r = withContext(Dispatchers.IO) {
                                    runCatching { UpdateCheck.fetchManual(ctx, sp) }.getOrNull()
                                }
                                updateChecking = false
                                when {
                                    r == null || !r.ok ->
                                        updateMsg = "Could not check. Try again."
                                    r.update != null -> {
                                        // same download/install prompt as
                                        // the automatic check, on home
                                        appUpdate = r.update
                                        updateFile = null; updateError = ""
                                        go("home")
                                    }
                                    else -> updateMsg = "You're up to date" +
                                        (r.latest?.let { " · latest $it" } ?: "")
                                }
                            }
                        }
                        if (updateMsg.isNotEmpty()) Text(updateMsg,
                            color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp,
                            modifier = Modifier.padding(top = 10.dp))
                    }
                    // V29: one Account portal (banner / YOU / here);
                    // Settings keeps backup + advanced only.
                    GameCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(42.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) { ChunkyIcon("user", Mat.OnAccent, 26.dp) }
                            Column(Modifier.padding(start = 12.dp)) {
                                Text("ACCOUNT", color = Mat.Cream, fontFamily = Display, fontSize = 13.sp, letterSpacing = 2.sp)
                                Text(
                                    Backend.username(sp)?.takeIf { it.isNotBlank() }
                                        ?: "Username, Google, email, friend code",
                                    color = Mat.Cream.copy(alpha = .75f), fontSize = 12.sp)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        GameButton("Open account", Modifier.fillMaxWidth(),
                            color = Mat.PanelHi, textColor = Mat.Cream,
                            iconKind = "user") { go("account") }
                    }
                    // V24: backup — one file with profile, scores, settings
                    GameCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(42.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) { ChunkyIcon("cassette", Mat.OnAccent, 26.dp) }
                            Text("BACKUP", color = Mat.Cream, fontFamily = Display, fontSize = 13.sp, letterSpacing = 2.sp, modifier = Modifier.padding(start = 12.dp))
                        }
                        Spacer(Modifier.height(12.dp))
                        GameButton("Export backup", Modifier.fillMaxWidth(), iconKind = "share") {
                            backupMsg = ""
                            runCatching { backupExport.launch("afrotap-backup.json") }
                                .onFailure { backupMsg = "No file app found" }
                        }
                        Spacer(Modifier.height(8.dp))
                        GameButton("Restore backup", Modifier.fillMaxWidth(), color = Mat.PanelHi,
                            textColor = Mat.Cream, iconKind = "disc") {
                            backupMsg = ""
                            runCatching { backupImport.launch(arrayOf("application/json", "text/plain", "*/*")) }
                                .onFailure { backupMsg = "No file app found" }
                        }
                        if (backupMsg.isNotEmpty()) Text(backupMsg,
                            color = if (backupMsg == "Backup saved") Mat.Rose else if (Mat.light) Color(0xFFFFD166) else Color(0xFFFF8A8A),
                            fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp), maxLines = 2)
                    }
                    // V32: last crash, plain summary + share/copy of
                    // the full log (time/thread/version/stack/race
                    // breadcrumbs). V34: with no crash.log (native/
                    // OOM kill) the breadcrumb tail still shows,
                    // plainly labelled — never just "no crash".
                    // V35: collapsed by default (see header row).
                    GameCard {
                        // V35: collapsed in normal Settings —
                        // header only until tapped; the summary,
                        // trail and share/copy/clear live inside.
                        var crashOpen by remember { mutableStateOf(false) }
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                            .clickable { crashOpen = !crashOpen },
                            verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(42.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) { ChunkyIcon("bolt", Mat.OnAccent, 26.dp) }
                            Text("LAST CRASH", color = Mat.Cream, fontFamily = Display, fontSize = 13.sp, letterSpacing = 2.sp, modifier = Modifier.padding(start = 12.dp).weight(1f))
                            Text(if (crashOpen) "HIDE" else "SHOW", color = Mat.Rose, fontFamily = Display, fontSize = 11.sp, letterSpacing = 2.sp)
                            ChunkyIcon("chevR", Mat.Rose, 20.dp,
                                Modifier.padding(start = 4.dp)
                                    .graphicsLayer { rotationZ = if (crashOpen) 90f else 0f })
                        }
                        if (crashOpen) {
                            var crashTick by remember { mutableIntStateOf(0) }
                            val crashSummary = remember(crashTick) { CrashLog.summary(ctx) }
                            val trailTail = remember(crashTick) {
                                if (crashSummary == null)
                                    CrashLog.breadcrumbTail(ctx) else null
                            }
                            Text(crashSummary ?: "No crash recorded",
                                color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp,
                                modifier = Modifier.padding(top = 10.dp), maxLines = 3)
                            if (crashSummary == null && trailTail != null) {
                                Text("Last steps before the app last closed:",
                                    color = Mat.Cream.copy(alpha = .7f),
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(top = 10.dp))
                                Text(trailTail,
                                    color = Mat.Cream.copy(alpha = .85f),
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(top = 6.dp))
                                val clipboard = LocalClipboardManager.current
                                Spacer(Modifier.height(12.dp))
                                GameButton("Share trail", Modifier.fillMaxWidth(), iconKind = "share") {
                                    CrashLog.trailText(ctx)?.let { text ->
                                        runCatching {
                                            val send = android.content.Intent(
                                                android.content.Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(android.content.Intent.EXTRA_SUBJECT,
                                                    "AfroTap trail")
                                                putExtra(android.content.Intent.EXTRA_TEXT, text)
                                            }
                                            ctx.startActivity(android.content.Intent
                                                .createChooser(send, "Share trail"))
                                        }
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                                    GameButton("Copy", Modifier.weight(1f),
                                        color = Mat.PanelHi, textColor = Mat.Cream) {
                                        CrashLog.trailText(ctx)?.let {
                                            clipboard.setText(AnnotatedString(it))
                                        }
                                    }
                                    GameButton("Clear", Modifier.weight(1f),
                                        color = Mat.PanelHi, textColor = Mat.Cream) {
                                        CrashLog.clearTrail(ctx); crashTick++
                                    }
                                }
                            }
                            if (crashSummary != null) {
                                val clipboard = LocalClipboardManager.current
                                Spacer(Modifier.height(12.dp))
                                GameButton("Share crash log", Modifier.fillMaxWidth(), iconKind = "share") {
                                    CrashLog.fullText(ctx)?.let { text ->
                                        runCatching {
                                            val send = android.content.Intent(
                                                android.content.Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(android.content.Intent.EXTRA_SUBJECT,
                                                    "AfroTap crash log")
                                                putExtra(android.content.Intent.EXTRA_TEXT, text)
                                            }
                                            ctx.startActivity(android.content.Intent
                                                .createChooser(send, "Share crash log"))
                                        }
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                                    GameButton("Copy", Modifier.weight(1f),
                                        color = Mat.PanelHi, textColor = Mat.Cream) {
                                        CrashLog.fullText(ctx)?.let {
                                            clipboard.setText(AnnotatedString(it))
                                        }
                                    }
                                    GameButton("Clear", Modifier.weight(1f),
                                        color = Mat.PanelHi, textColor = Mat.Cream) {
                                        CrashLog.clear(ctx); crashTick++
                                    }
                                }
                            }
                        }
                    }
                    // R6-3: CC BY 3.0 attribution for the game-icons.net icon pack
                    GameCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(42.dp).gameSurface(Mat.Burgundy, radius = 13.dp), Alignment.Center) { ChunkyIcon("book", Mat.OnAccent, 26.dp) }
                            Text("CREDITS", color = Mat.Cream, fontFamily = Display, fontSize = 13.sp, letterSpacing = 2.sp, modifier = Modifier.padding(start = 12.dp))
                        }
                        Text("Icons by " + GameIcons.SOURCE.values.map { it.first }.distinct().sorted().joinToString(", ") +
                            " from game-icons.net, used under CC BY 3.0 (creativecommons.org/licenses/by/3.0). " +
                            "Full icon list in ICON_CREDITS.md. Sounds & particles by Kenney (kenney.nl, CC0). " +
                            "Deep analysis: Spleeter by Deezer (MIT). " +
                            "Textures by ambientCG (CC0). Agu Display by Seun Badejo (SIL OFL 1.1). Monoton by Vernon Adams (SIL OFL 1.1, licence in assets). See ELEMENT_CREDITS.md.",
                            color = Mat.Cream.copy(alpha = .65f), fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
            "cal" -> CalibrateScreen { r -> if (r != null) { off = r; sp.edit().putInt("off_$route", r).apply() }; go("set") }
            "race" -> raceRequest?.let { req ->
                key(req.id) {
                    RacePage(sp, req, accent, accent2, off, route, vib,
                        // V35: race attempt marked two-hands at
                        // prepare, whatever the player's setting.
                        prepare = { f -> buildLaunch(f, race = true)
                            .also { beginPlayRun(sp, it.name, race = true) } },
                        onNeedDownload = { title, artist ->
                            raceDownloadReturn = true
                            findOnly(title, artist)
                        },
                        // Race.kt calls this only when the run
                        // reached the play criteria (25%/30s);
                        // recordTerminalPlay is idempotent per
                        // attempt and arms the next one.
                        onPlayed = { l -> recordTerminalPlay(sp, l, true) },
                        onOffset = { d -> off = (off + d).coerceIn(-500, 500)
                            sp.edit().putInt("off_$route", off).apply() },
                        onExit = { raceRequest = null; go("online") })
                }
            }
            // Third onResult flag = play criteria met (25% or
            // 30s, playCriteriaMet(g.T, l.a.dur) in Screens),
            // no longer stage-3 reach. Quit before it never
            // reaches here and counts nothing.
            "game" -> play?.let { l -> FadeIn { GameScreen(l, off, route, vib, fail, sp, { _, _, criteriaMet ->
                recordTerminalPlay(sp, l, criteriaMet) },
                { d -> off = (off + d).coerceIn(-500, 500); sp.edit().putInt("off_$route", off).apply() }, { leave() }) }
        } }
        }
        // V37: no separate streak ceremony — streak XP is part of
        // the one daily-chest claim (V36.kt).
        if (busy.isEmpty() && screen in MAJOR_ROUTES) AppTabBar(screen, { go(it) }, { showAddSheet = true }, Modifier.align(Alignment.BottomCenter))
        if (showSavePrompt && !showCalibrationIntro && !calibratingFirstRun && busy.isEmpty() && screen == "home") GameDialog(onDismiss = {
            if (!saveBusy) {
                sp.edit().putBoolean("save_prompt_seen", true).apply()
                showSavePrompt = false
            }
        }) {
            Text("SAVE ACCOUNT", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold,
                fontSize = 21.sp, letterSpacing = 1.sp)
            Spacer(Modifier.height(8.dp))
            Spacer(Modifier.height(16.dp))
            // V29: fresh phone = plain Google sign-in into the
            // existing account (restore), never manual-link onto
            // the throwaway guest autoConnect created — that failed
            // identity_already_exists and silently stayed Offline.
            // Established guest progress = link flow. Seen is only
            // set once the browser actually opens; failure keeps
            // the prompt up with a plain error.
            GameButton(if (saveBusy) "…" else "Continue with Google",
                Modifier.fillMaxWidth(), iconKind = "user",
                enabled = !saveBusy) { googleSave() }
            if (saveError.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(saveError, color = Mat.Rose, fontSize = 13.sp)
                if (saveError.contains("Already linked")) {
                    Spacer(Modifier.height(10.dp))
                    GameButton("Sign in with Google instead",
                        Modifier.fillMaxWidth(), color = Mat.PanelHi,
                        textColor = Mat.Cream, iconKind = "user",
                        enabled = !saveBusy) {
                        googleSave(signInOverride = true)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            GameButton("Use email", Modifier.fillMaxWidth(), color = Mat.PanelHi,
                textColor = Mat.Cream, iconKind = "note",
                enabled = !saveBusy) {
                // Land on Link email (save this guest), not sign-in.
                sp.edit().putBoolean("save_prompt_seen", true)
                    .putBoolean("sb_email_create_mode", true).apply()
                showSavePrompt = false; go("account")
            }
            Spacer(Modifier.height(10.dp))
            GameButton("Skip", Modifier.fillMaxWidth(), color = Mat.PanelHi,
                textColor = Mat.Cream, enabled = !saveBusy) {
                sp.edit().putBoolean("save_prompt_seen", true).apply()
                showSavePrompt = false
            }
        }
        if (showCalibrationIntro && !calibratingFirstRun && busy.isEmpty() &&
            screen == "home") GameDialog(onDismiss = { finishCalibrationIntro() }) {
            Text("FIRST, LET'S CALIBRATE", color = Mat.Cream,
                fontFamily = Display, fontWeight = FontWeight.Medium,
                fontSize = 21.sp, letterSpacing = 1.sp)
            Text("Tap along to 12 clicks.",
                color = Mat.Cream.copy(alpha = .85f), fontSize = 14.sp,
                modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(18.dp))
            GameButton("Calibrate now", Modifier.fillMaxWidth(),
                iconKind = "metronome") { calibratingFirstRun = true }
            Spacer(Modifier.height(10.dp))
            GameButton("Skip for now", Modifier.fillMaxWidth(),
                color = Mat.PanelHi, textColor = Mat.Cream) {
                finishCalibrationIntro()
            }
        }
        if (calibratingFirstRun) Box(Modifier.fillMaxSize()) {
            CalibrateScreen { r ->
                if (r != null) {
                    off = r
                    sp.edit().putInt("off_$route", r).apply()
                    finishCalibrationIntro()
                } else calibratingFirstRun = false
            }
        }
        if (showTutorialPick && !showCalibrationIntro && !calibratingFirstRun &&
            !showSavePrompt && busy.isEmpty() &&
            screen != "game" && screen != "race") TutorialPickDialog(
            onPick = { song ->
                showTutorialPick = false
                val owned = findLibrarySong(ctx, song.title, song.artist)
                if (owned != null) open(owned, tutorial = true)
                else {
                    // Normal Find Songs flow: exact clean song,
                    // size confirm before download, then the
                    // tutorial starts on the downloaded file.
                    tutorialPending = true
                    findOnly(song.title, song.artist)
                }
            },
            onSkip = {
                showTutorialPick = false
                markTutorialDone(sp)
            })
        appUpdate?.let { update ->
            if (!showCalibrationIntro && !calibratingFirstRun &&
                !showSavePrompt && !showTutorialPick && busy.isEmpty() &&
                screen == "home") GameDialog(onDismiss = {
                if (updateProgress == null) {
                    UpdateCheck.snooze(sp, update.version)
                    appUpdate = null; updateFile = null; updateError = ""
                }
            }) {
                Text("UPDATE AVAILABLE", color = Mat.Cream,
                    fontFamily = Display, fontWeight = FontWeight.SemiBold,
                    fontSize = 21.sp, letterSpacing = 1.sp)
                Text("AfroTap ${update.version} is out. You are on " +
                    "${UpdateCheck.currentVersion(ctx)}.",
                    color = Mat.Cream.copy(alpha = .85f), fontSize = 14.sp,
                    modifier = Modifier.padding(top = 8.dp))
                val progress = updateProgress
                if (progress != null) {
                    Spacer(Modifier.height(16.dp))
                    Box(Modifier.fillMaxWidth().height(10.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(Mat.Cream.copy(alpha = .18f))) {
                        Box(Modifier.fillMaxHeight()
                            .fillMaxWidth(if (progress < 0f) .15f
                                else progress.coerceIn(0f, 1f))
                            .clip(RoundedCornerShape(99.dp))
                            .background(Mat.Gold))
                    }
                    Text(if (progress < 0f) "Downloading…"
                        else "Downloading… ${(progress * 100).roundToInt()}%",
                        color = Mat.Cream.copy(alpha = .85f),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 8.dp))
                }
                if (updateError.isNotEmpty()) Text(updateError,
                    color = Mat.Rose, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(18.dp))
                val ready = updateFile
                GameButton(when {
                        ready != null -> "Install update"
                        progress != null -> "Downloading…"
                        updateError.isNotEmpty() -> "Try again"
                        else -> "Download update"
                    }, Modifier.fillMaxWidth(), iconKind = "plus",
                    enabled = progress == null) {
                    if (ready != null) installUpdate(ready)
                    else {
                        updateError = ""; updateProgress = 0f
                        updateJob = scope.launch {
                            try {
                                val file = withContext(Dispatchers.IO) {
                                    UpdateCheck.download(ctx, update) { p ->
                                        scope.launch { updateProgress = p }
                                    }
                                }
                                updateFile = file; updateProgress = null
                                installUpdate(file)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                updateProgress = null
                            } catch (e: Exception) {
                                updateProgress = null
                                updateError = "Download failed. Check connection and try again."
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                GameButton(if (progress != null) "Cancel download" else "Later",
                    Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, textColor = Mat.Cream) {
                    if (progress != null) {
                        updateJob?.cancel(); updateProgress = null
                    } else {
                        UpdateCheck.snooze(sp, update.version)
                        appUpdate = null; updateFile = null; updateError = ""
                    }
                }
            }
        }
        if (showAddSheet) GameDialog(onDismiss = { showAddSheet = false }) {
            Text("ADD A SONG", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, letterSpacing = 1.sp)
            Spacer(Modifier.height(16.dp))
            GameButton("From phone", Modifier.fillMaxWidth(), iconKind = "note") {
                showAddSheet = false
                runCatching { picker.launch(arrayOf("audio/*", "application/octet-stream")) }
                    .onFailure { notice = "No file app found" }
            }
            Spacer(Modifier.height(10.dp))
            GameButton("Find Songs", Modifier.fillMaxWidth(), color = Mat.PanelHi,
                textColor = Mat.Cream, iconKind = "cassette") {
                showAddSheet = false; ytSeed = null; showYt = true
            }
            Spacer(Modifier.height(10.dp))
            GameButton("Cancel", Modifier.fillMaxWidth(), color = Mat.PanelHi,
                textColor = Mat.Cream) { showAddSheet = false }
        }
        if (showYt) YtSearchScreen(sp,
            onDone = { file ->
                showYt = false; ytSeed = null
                PreAnalyse.enqueue(ctx, sp, file)
                songs = listSongs(ctx)
                val i = songs.indexOfFirst { it.name == file.name }
                if (i >= 0) { cur = i; sp.edit().putInt("cur", i).apply() }
                // V25: download merged into the existing library copy
                if (sp.getBoolean("dup_merged_notice", false)) {
                    sp.edit().remove("dup_merged_notice").apply()
                    lib.refresh(); notice = "Already in library"
                } else notice = "Added"
                // V28 race: guest downloaded the host's song —
                // back to the lobby to re-check + Ready, no play.
                if (raceDownloadReturn) {
                    raceDownloadReturn = false; notice = null
                    go("race")
                } else if (tutorialPending) {
                    tutorialPending = false; notice = null
                    open(file, tutorial = true)
                } else go("home")
            },
            onClose = { showYt = false; ytSeed = null
                raceDownloadReturn = false; tutorialPending = false },
            initialQuery = ytSeed?.first ?: "",
            autoPickTitle = ytSeed?.second)
        if (busy.isNotEmpty() && !busy.startsWith("Could")) DoodleScreen(busy, loading)
        notice?.let { msg -> Panel(msg, "", listOf("OK" to { notice = null })) }
        pendingRestore?.let { text ->
            GameDialog(onDismiss = { pendingRestore = null }) {
                Text("RESTORE BACKUP?", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = 21.sp, letterSpacing = 1.sp, maxLines = 2)
                Spacer(Modifier.height(8.dp))
                Text("Replaces profile, scores and settings.", color = Mat.Cream.copy(alpha = .85f), fontSize = 14.sp, maxLines = 2)
                Spacer(Modifier.height(16.dp))
                GameButton("Restore", Modifier.fillMaxWidth(), iconKind = "check") {
                    pendingRestore = null
                    scope.launch(Dispatchers.IO) {
                        try {
                            restoreBackup(ctx, sp, text)
                            sp.edit().putBoolean("backup_restored_notice", true).commit()
                            withContext(Dispatchers.Main) {
                                (ctx as? android.app.Activity)?.recreate()
                                    ?: run { backupMsg = "Backup restored" }
                            }
                        } catch (e: Throwable) {
                            backupMsg = plainError(e, "Could not restore backup")
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                GameButton("Cancel", Modifier.fillMaxWidth(), color = Mat.PanelHi, textColor = Mat.Cream) { pendingRestore = null }
            }
        }
        // V31 notification arrival popup (banner + sound);
        // tap opens the inbox except mid-game/race, where it
        // only dismisses (never yank a player out of a run).
        NotificationBanner(sp) {
            if (screen != "game" && screen != "race")
                go("notifications")
        }
        safeNotice?.let { msg ->
            Box(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, bottom = 84.dp),
                Alignment.BottomCenter) {
                Box(Modifier.fillMaxWidth().gameSurface(Color(0xFFF4F6FB), radius = 27.dp)
                    .clickable { safeNotice = null }
                    .padding(horizontal = 20.dp, vertical = 14.dp), Alignment.Center) {
                    Text(msg, color = Ink, fontFamily = Display, fontSize = 14.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = 3)
                }
            }
        }
    }
}

// ---------- V15 home hubs ----------

/** Hub screen shell: song-colour backdrop, title + coin pill + gear header,
 *  one scrolling column clearing the bottom tab bar. */
@Composable private fun HubScaffold(
    title: String, sp: android.content.SharedPreferences, accent: Color, accent2: Color,
    onStore: () -> Unit, onSettings: () -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    AdaptiveBackdrop(accent, accent2) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 78.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp),
                Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(title, color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, letterSpacing = 3.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    V13CoinPill(sp, Modifier.clip(RoundedCornerShape(999.dp)).clickable { onStore() })
                    SettingsGear { onSettings() }
                }
            }
            content()
            Spacer(Modifier.height(14.dp)) // V29 tighter title-disc gap, disc only
        }
    }
}

/** V38 home profile pill: banner art, avatar, name, level and the
 *  streak grouped INSIDE the pill as one quiet line — the streak
 *  no longer floats in its own row under the banner. Same height
 *  (56dp) as the coin/bell/gear group beside it; tap = YOU page,
 *  Account stays a row inside YOU. */
@Composable private fun HomeProfilePill(
    sp: android.content.SharedPreferences, onClick: () -> Unit,
    modifier: Modifier = Modifier, stars: Int = 0,
) {
    val lv = level(sp); val xp = xpOf(sp)
    val from = 100 * (lv - 1) * (lv - 1); val to = 100 * lv * lv
    val frac = ((xp - from).toFloat() / (to - from).coerceAtLeast(1)).coerceIn(0f, 1f)
    val name = sp.getString("pname", "Player") ?: "Player"
    val st = streak(sp)
    Box(modifier.height(56.dp).clip(RoundedCornerShape(24.dp))
        .border(1.dp, Color.White.copy(alpha = .30f), RoundedCornerShape(24.dp))) {
        BannerBackground(equippedBanner(sp, stars), Modifier.matchParentSize())
        // Plum scrim under the text side only, as the banner pill
        // had it: name/level/streak read on every banner art.
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
            listOf(Mat.Plum.copy(alpha = .58f), Mat.Plum.copy(alpha = .30f), Color.Transparent))))
        Row(Modifier.clickable { onClick() }.padding(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Avatar(sp.getInt("avatar", 0), 44.dp)
            Column(Modifier.padding(start = 10.dp, end = 8.dp)
                .widthIn(min = 100.dp, max = 190.dp)) {
                Text(name, color = Color.White, fontFamily = Display,
                    fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 1)
                Row(Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("LV $lv", color = Blush, fontSize = 11.sp, fontFamily = Display, maxLines = 1)
                    Spacer(Modifier.width(6.dp))
                    GameBar(frac, Modifier.weight(1f), height = 10.dp)
                    Spacer(Modifier.width(6.dp))
                    AnimatedFlame(12.dp)
                    // Compact so LV + bar + streak fit the pill
                    // beside coins/bell/gear on a narrow phone.
                    Text(" ${st}d",
                        color = Color.White.copy(alpha = .85f), fontSize = 11.sp,
                        fontFamily = Display, fontWeight = FontWeight.Medium,
                        maxLines = 1)
                }
            }
        }
    }
}

/** One hub in the quiet glass rail: small glass circle + label,
 *  nothing at full contrast — the song and disc win. Badge =
 *  claimable only. Touch target stays the whole 64dp column. */
@Composable private fun HubRailButton(icon: String, label: String, badge: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.width(64.dp).clip(RoundedCornerShape(16.dp))
        .clickable { Sfx.play("tap", .4f); onClick() }.padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Box(Modifier.size(40.dp).gameSurface(Mat.PanelHi, radius = 20.dp), Alignment.Center) {
                ChunkyIcon(icon, Mat.Cream.copy(alpha = .88f), 21.dp)
            }
            if (badge) Box(Modifier.align(Alignment.TopEnd).size(11.dp)
                .clip(CircleShape).background(Mat.Gold)
                .border(1.5.dp, Color(0xFF14060B), CircleShape))
        }
        Text(label, color = Mat.Cream.copy(alpha = .82f), fontFamily = Display,
            fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            modifier = Modifier.padding(top = 3.dp))
    }
}

// ---------- R13-7: home disc pager (structural rebuild) ----------
// HorizontalPager replaces six rounds of hand-rolled drag/slide code.
// Per-frame work is the pager's own scroll + one graphicsLayer transform
// per visible disc, read in the layer phase via getOffsetDistanceInPages
// (no recomposition per frame). Backdrop/rings/spin pause while scrolling;
// only the settled page's disc spins. Neighbour pages are composed
// (beyondViewportPageCount = 1) and preload cover/info/theme off-thread.

/** Virtual laps in the home pager; started mid-way, recentred near the ends. */
private const val HOME_PAGER_LOOPS = 2000

@Composable private fun HomeBackdrop(
    pager: PagerState,
    accent: Color, accent2: Color, env: List<FloatArray>?
) {
    val scrolling by remember(pager) { derivedStateOf { pager.isScrollInProgress } }
    var effectsOn by remember { mutableStateOf(true) }
    LaunchedEffect(scrolling) {
        if (scrolling) effectsOn = false else { delay(150); effectsOn = true }
    }
    // Backdrop frozen for the whole swipe — no wash crossfading under the
    // moving disc; the accent swaps once, with the settled song.
    LiveBackdrop(accent, accent2, env, active = effectsOn)
}

@Composable private fun HomeSongPager(
    pager: PagerState, songs: List<File>, sp: android.content.SharedPreferences,
    accent: Color, env: List<FloatArray>?,
    discCache: HashMap<String, ImageBitmap?>,
    themeCache: HashMap<String, ThemeColors?>
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val discSize = maxWidth * .82f
        HorizontalPager(
            state = pager,
            beyondViewportPageCount = 1,
            userScrollEnabled = songs.size > 1,
            // 106dp title reserve (R10-6) + 24dp gap + disc, fixed so the
            // column below never shifts between songs
            modifier = Modifier.fillMaxWidth().height(130.dp + discSize)
        ) { page ->
            val settled by remember(pager, page) {
                derivedStateOf { pager.settledPage == page && !pager.isScrollInProgress } }
            val file = if (songs.isEmpty()) null
                else songs[((page % songs.size) + songs.size) % songs.size]
            HomeSongPage(file, sp, accent, env, settled,
                discCache, themeCache, constraints.maxWidth, pager, page)
        }
    }
}

/** One pager page: this song's title + disc, nothing shared with the next
 *  page — the title travels with its disc, so no ghost/crossfade is
 *  possible. Cover, info and theme preload off-thread on first compose
 *  (neighbours included, via beyondViewportPageCount), into the shared
 *  caches; cache hits are read synchronously so a revisit is correct on
 *  the first frame. */
@Composable private fun HomeSongPage(
    file: File?, sp: android.content.SharedPreferences,
    accent: Color, env: List<FloatArray>?, settled: Boolean,
    discCache: HashMap<String, ImageBitmap?>,
    themeCache: HashMap<String, ThemeColors?>,
    titleWidthPx: Int, pager: PagerState, page: Int
) {
    val ctx = LocalContext.current
    var info by remember(file?.name) {
        mutableStateOf(
            if (file == null) "No songs yet" to "Add a song to start"
            else sp.getString("info_${file.name}", null)?.let { raw ->
                val cut = raw.indexOf('|')
                if (cut >= 0) raw.substring(0, cut) to raw.substring(cut + 1) else null
            } ?: ("" to ""))
    }
    var cover by remember(file?.name) {
        mutableStateOf(file?.let { synchronized(discCache) { discCache[it.name] } }) }
    var pageAccent by remember(file?.name) {
        mutableStateOf(
            file?.let { f ->
                synchronized(themeCache) { themeCache[f.name] }?.let { argb(it.accent) }
                    ?: sp.getString("theme6_${f.name}", null)
                        ?.takeIf { it != "none" }?.split(",")?.getOrNull(3)
                        ?.toIntOrNull()?.let { argb(it) }
            } ?: accent)
    }
    LaunchedEffect(file?.name) {
        val f = file ?: return@LaunchedEffect
        runCatching { withContext(Dispatchers.IO) {
            if (info.first.isEmpty()) info = songInfo(ctx, f)
            if (synchronized(discCache) { !discCache.containsKey(f.name) }) {
                val d = coverBitmap(f, 512)?.asImageBitmap() ?: loadThumb(ctx, f.name)
                synchronized(discCache) {
                    discCache[f.name] = d
                    // V34 bound: current + neighbours need ~3;
                    // 9 keeps swipe revisits instant without
                    // retaining every cover ever shown.
                    while (discCache.size > 9) {
                        val evict = discCache.keys
                            .firstOrNull { it != f.name } ?: break
                        discCache.remove(evict)
                    }
                }
                cover = d
            } else cover = synchronized(discCache) { discCache[f.name] }
            if (synchronized(themeCache) { !themeCache.containsKey(f.name) }) {
                val t = prepareCover(ctx, f)
                synchronized(themeCache) { themeCache[f.name] = t }
                if (t != null) pageAccent = argb(t.accent)
            }
        } }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize()) {
        // R19: cassette hero carries title + artist on its label, so the
        // title block above home is hidden for it (hero is global, so no
        // page-to-page jump; a small top spacer keeps it off the hubs).
        // Disc hero keeps the title above exactly as before.
        if (heroIsCassette(sp)) {
            Spacer(Modifier.height(40.dp))
        } else {
            Box(Modifier.fillMaxWidth().height(106.dp),
                contentAlignment = Alignment.TopCenter) {
                HomeTitle(info.first, info.second, titleWidthPx, Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(24.dp))
        }
        Box(Modifier.fillMaxWidth(.82f).aspectRatio(1f).graphicsLayer {
            // Layer-phase read: scale/roll/fade with page offset, no
            // recomposition per frame. Rotation is a true roll (40deg per
            // page of travel, the standard spin rate — R11-3).
            val off = pager.getOffsetDistanceInPages(page)
            val a = kotlin.math.abs(off).coerceAtMost(1f)
            scaleX = 1f - .20f * a; scaleY = 1f - .20f * a
            // V17: a cassette rolling 40deg looks wrong — tilt only.
            rotationZ = -off * if (heroIsCassette(sp)) 6f else 40f
            alpha = 1f - .25f * a
            compositingStrategy = CompositingStrategy.Offscreen // own hardware layer
        }, contentAlignment = Alignment.Center) {
            // R20: no circle ring around the cassette hero.
            if (settled && !heroIsCassette(sp)) BeatRings(if (Mat.light) lerp(pageAccent, Mat.Plum, .20f) else lerp(pageAccent, Color.White, .4f), env,
                Modifier.matchParentSize(), active = true)
            // V17 hero: equipped cassette replaces the disc (cover on the
            // label, reels spin on the settled page); Record equip restores.
            // R19: label carries title + artist (blank until info loads
            // reads "SIDE A", never a big AFROTAP).
            if (heroIsCassette(sp)) CassetteHero(cassetteId(sp), cover, pageAccent,
                info.first, Modifier.fillMaxSize().padding(10.dp), spin = settled,
                artist = info.second)
            else Disc(cover, pageAccent, Modifier.fillMaxSize().padding(14.dp), spin = settled)
        }
    }
}

/** R10-6/V38/V41: home title + artist. Agu Display carries
 *  short titles (<=28 chars, glyphs Agu actually has) — the
 *  selective hero treatment; long or symbol-heavy titles stay
 *  Archivo ExtraBold (Display + FontWeight.SemiBold), legible
 *  before decorative. Artist always Archivo. Font size steps
 *  down by length,
 *  then is verified by actually measuring the wrap at the real
 *  width: the size drops further until the title fits 2 lines
 *  (20sp may use 3). Ellipsis only for titles too long even at
 *  20sp/3 lines (~90+ chars), never for typical long titles. */
@Composable private fun HomeTitle(title: String, artist: String, widthPx: Int, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val padPx = with(LocalDensity.current) { 12.dp.roundToPx() }
    val useAgu = title.trim().length in 1..28 && title.all {
        it.code < 128 && (it.isLetterOrDigit() || it in " '&.,!?()-") }
    val titleFamily = if (useAgu) Agu else Display
    val titleWeight = if (useAgu) FontWeight.Normal else FontWeight.SemiBold
    val sizeSp = remember(title, widthPx) {
        val start = when {
            title.trim().length <= 22 -> 30
            title.trim().length <= 34 -> 26
            title.trim().length <= 48 -> 23
            else -> 20
        }
        if (widthPx <= padPx) start else {
            var chosen = 20
            for (s in listOf(30, 26, 23, 20).filter { it <= start }) {
                val lines = measurer.measure(
                    AnnotatedString(title),
                    TextStyle(fontFamily = titleFamily,
                        fontWeight = titleWeight, fontSize = s.sp,
                        lineHeight = (s * 1.12f).sp,
                        letterSpacing = titleSpacing(s, useAgu), textAlign = TextAlign.Center),
                    maxLines = 3,
                    constraints = Constraints(maxWidth = widthPx - padPx)
                ).lineCount
                chosen = s
                if (lines <= 2 || s == 20) break
            }
            chosen
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Text(title, color = Mat.Cream, fontSize = sizeSp.sp,
            lineHeight = (sizeSp * 1.12f).sp, fontFamily = titleFamily,
            fontWeight = titleWeight,
            textAlign = TextAlign.Center, maxLines = 3,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            letterSpacing = titleSpacing(sizeSp, useAgu),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp))
        Text(artist, color = Mat.Cream.copy(alpha = .78f), fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
            lineHeight = 20.sp, textAlign = TextAlign.Center, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, start = 6.dp, end = 6.dp))
    }
}

// Archivo ExtraBold needs almost no tracking; Agu wants 1-2sp.
private fun titleSpacing(sizeSp: Int, agu: Boolean = false) = when {
    agu && sizeSp >= 26 -> 1.sp
    agu -> 0.5.sp
    sizeSp == 30 -> 0.5.sp
    sizeSp == 26 -> 0.25.sp
    else -> 0.sp
}
