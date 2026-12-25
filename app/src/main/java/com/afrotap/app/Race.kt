package com.afrotap.app

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.net.Socket
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import android.util.Base64 as AndroidBase64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocketFactory
import kotlin.math.abs

/**
 * V28 LIVE ROOM RACE.
 *
 * Transport: Supabase Realtime broadcast + presence on a PRIVATE
 * channel (topic "race:<CODE>", RACE.sql authorises only the two
 * players + invited friend), spoken by the hand-rolled Phoenix
 * websocket client below — no new dependencies, publishable key
 * + the player's own session JWT, never a secret. Room, invite,
 * song, ready, synced start and final results are server-owned
 * RPCs (RACE.sql); live score/combo is broadcast-only (~4/s) and
 * never stored. A slow room poll runs alongside as the fallback
 * for anything a dropped broadcast missed (ready/start/final),
 * and doubles as the server-clock offset sampler for the synced
 * countdown. Until RACE.sql is run every entry point says plain
 * "Race not set up yet"; network failures say plain "Offline".
 *
 * No autoplay anywhere: host picks a song, guest downloads only
 * after the Find Songs size confirm, joining a room (code or
 * invite) and leaving a room both ask first, both press Ready
 * (chart already loaded), rematch needs both presses. The chart
 * is the V29 auto chart — same invisible pick as normal play, no
 * engine label. Song identity is the tolerant v2 fingerprint
 * (Library.kt); until RACE.sql is rerun, song/ready retry with
 * the legacy fingerprint part so nothing falsely mismatches.
 * Race pause rule:
 * there is no pause — the clock keeps running through calls,
 * unplugs and backgrounding, and quitting is a forfeit.
 * No Groove Coin revive in a race (fairness); revive is
 * personal play only (Revive.kt). One-hand lane remap is
 * local (Game.kt) and never changes the shared chart.
 *
 * V30 joiner-crash hardening: song preparation is single-flight
 * (the old effect restarted on every poll/resume tick and each
 * cancelled prepare kept decoding/analysing concurrently —
 * joiner-only, since the host prepares once in pickSong);
 * socket callbacks are marshalled to the main thread and
 * guarded; a launch is validated before Ready/racing; late
 * entry past the song is a plain state, never a crash; the
 * Offline banner only shows when BOTH realtime and the REST
 * poll are actually failing.
 *
 * V31 joiner crash, round two (V30 single-flight was not
 * enough; host fine, joiner intermittent at both-ready):
 * room responses are applied monotonically by server
 * generation time (server_now_ms) with a status-regression
 * guard, so a stale in-flight poll/refetch can no longer
 * land after the countdown response, regress the room to
 * lobby/start_at=0 and unmount+remount GameScreen mid-
 * countdown (each mount allocated a fresh AudioTrack in
 * composition, release is async — churn at exactly the
 * start instant, timing-dependent, hence intermittent).
 * The synced start instant is frozen per start_at, so
 * clock-offset refinements from later polls never restart
 * the start effect. Race preparation cancels queued
 * pre-analysis of the same file first (a freshly downloaded
 * joiner song was decoded/analysed twice at once), launch
 * validation is deeper, every launch/start path catches
 * Throwable (OOM is an Error, not an Exception), and a
 * failed start is a plain card back to the room.
 *
 * V32 joiner crash, round three (still crashing at both-
 * ready in V31; host fine, crash follows the joiner role):
 * the remaining joiner-only launch asymmetry was preparation
 * order — the joiner ran raceSongIdentity FIRST (a fingerprint
 * cache miss decodes the whole song, ~40MB PCM + trim copy for
 * a 3.5-minute stereo track) and only then prepare() decoded
 * it AGAIN, while the host prepares first and identity then
 * reads the cached analysis with no second decode. Joiner
 * preparation now mirrors the host (cached fingerprint gates
 * first when present; otherwise prepare, then identity from
 * the cached analysis), pre-analysis yields for the whole
 * race (Robust.PreAnalyse.raceActive + stage-boundary stops),
 * the analysis cache is bounded, and a GC hint after
 * preparation reclaims decode transients in the lobby instead
 * of at the countdown. Entry validation also checks PCM/
 * analysis/cover consistency and rejects a countdown instant
 * implausibly far in the future (bad clock offset = frozen
 * tiles, now a plain card). Every launch step writes a
 * persisted breadcrumb (Robust.CrashLog) so the next crash —
 * if there is one — names the step it died on, readable in
 * Settings > Last crash. Owned-song matching no longer
 * trusts one cached title: candidates come from tags, both
 * filename orders, identity keys and cached fingerprints,
 * ranked and tried in turn (see raceOwnedCandidates).
 *
 * V34 room lifecycle + match history (MATCH_HISTORY.sql):
 * leaving marks host/guest left instead of cancelling the
 * room under the other player; the second leave destroys
 * the room server-side. A room created over 4 hours ago is
 * not joinable by a new guest (own-room rejoin still works)
 * and expired rooms are deleted lazily by the RPCs; a poll
 * that finds the room gone lands on plain "Room expired".
 * Finished rounds are recorded server-side (opponent, song,
 * scores, result, date) and listed under Online > History,
 * so history survives the room being destroyed. Until the
 * SQL is run, left flags read false and History says plain
 * "Match history not set up yet".
 */

/** How the race screen was opened. [id] keys a fresh room session. */
sealed class RaceRequest {
    val id: String = UUID.randomUUID().toString()
    // Class, not object: every request needs its own id so
    // key(req.id) remounts RacePage for a second room.
    class Create : RaceRequest()
    data class Invite(val friendId: String, val username: String) : RaceRequest()
    data class Join(val code: String) : RaceRequest()
}

private data class RacePlayer(val id: String, val username: String, val avatarId: Int?)
private data class RaceSong(
    val key: String?, val title: String, val artist: String,
    val durationMs: Int, val chartDurationMs: Int,
    val fingerprint: String?, val tier: Int, val noteCount: Int,
)
private data class RaceResultRow(
    val userId: String, val score: Int, val failed: Boolean, val quit: Boolean,
)
private data class RaceRoom(
    val code: String, val status: String, val round: Int,
    val meIsHost: Boolean,
    val host: RacePlayer?, val guest: RacePlayer?, val invited: RacePlayer?,
    val song: RaceSong?,
    val hostReady: Boolean, val guestReady: Boolean,
    val hostRematch: Boolean, val guestRematch: Boolean,
    val hostQuit: Boolean, val guestQuit: Boolean,
    val hostLeft: Boolean, val guestLeft: Boolean,
    val startAtMs: Long, val serverNowMs: Long,
    val winnerId: String?, val results: List<RaceResultRow>,
) {
    val opponent: RacePlayer? get() = if (meIsHost) guest else host
    val meReady: Boolean get() = if (meIsHost) hostReady else guestReady
    val oppReady: Boolean get() = if (meIsHost) guestReady else hostReady
    val meRematch: Boolean get() = if (meIsHost) hostRematch else guestRematch
    val oppRematch: Boolean get() = if (meIsHost) guestRematch else hostRematch
    val oppQuit: Boolean get() = if (meIsHost) guestQuit else hostQuit
    val oppLeft: Boolean get() = if (meIsHost) guestLeft else hostLeft
}

private fun parseRacePlayer(o: JSONObject?): RacePlayer? {
    if (o == null) return null
    val id = o.optString("id").takeIf { it.isNotBlank() && it != "null" }
        ?: return null
    return RacePlayer(id, o.optString("username").ifBlank { "Player" },
        o.optString("avatar_id").toIntOrNull())
}

private fun parseRaceRoom(j: JSONObject): RaceRoom {
    val s = j.optJSONObject("song")
    val results = j.optJSONArray("results") ?: JSONArray()
    return RaceRoom(
        code = j.optString("code"),
        status = j.optString("status", "lobby"),
        round = j.optInt("round", 1),
        meIsHost = j.optBoolean("me_is_host"),
        host = parseRacePlayer(j.optJSONObject("host")),
        guest = parseRacePlayer(j.optJSONObject("guest")),
        invited = parseRacePlayer(j.optJSONObject("invited")),
        song = s?.let {
            RaceSong(
                it.optString("key").takeIf { k -> k.isNotBlank() && k != "null" },
                it.optString("title"), it.optString("artist"),
                it.optInt("duration_ms"), it.optInt("chart_duration_ms"),
                it.optString("fingerprint")
                    .takeIf { f -> f.isNotBlank() && f != "null" },
                it.optInt("tier").coerceIn(0, 2),
                it.optInt("note_count").coerceAtLeast(0))
        },
        hostReady = j.optBoolean("host_ready"),
        guestReady = j.optBoolean("guest_ready"),
        hostRematch = j.optBoolean("host_rematch"),
        guestRematch = j.optBoolean("guest_rematch"),
        hostQuit = j.optBoolean("host_quit"),
        guestQuit = j.optBoolean("guest_quit"),
        // absent until MATCH_HISTORY.sql runs: nobody has left
        hostLeft = j.optBoolean("host_left"),
        guestLeft = j.optBoolean("guest_left"),
        startAtMs = if (j.isNull("start_at_ms")) 0L else j.optLong("start_at_ms"),
        serverNowMs = j.optLong("server_now_ms"),
        winnerId = j.optString("winner_id")
            .takeIf { it.isNotBlank() && it != "null" },
        results = (0 until results.length()).mapNotNull { i ->
            results.optJSONObject(i)?.let { r ->
                RaceResultRow(r.optString("user_id"), r.optInt("score"),
                    r.optBoolean("failed"), r.optBoolean("quit"))
            }
        },
    )
}

private fun raceCodeText(code: String): String =
    if (code.length == 6) code.substring(0, 3) + "-" + code.substring(3) else code

/** A launch that can actually enter GameScreen. Anything else
 *  is a plain mismatch state in the lobby — entering the game
 *  must never be where a bad chart/PCM crashes the app. */
private fun raceLaunchUsable(l: Launch?): Boolean =
    l != null && l.name.isNotBlank() && l.title.isNotBlank() &&
        l.notes.size >= 8 &&
        l.tier in 0..2 && l.max == tierMax(l.tier) && l.max > 0 &&
        l.p.data.isNotEmpty() &&
        l.p.sr in 8_000..192_000 && l.p.ch in 1..2 &&
        l.p.dur.isFinite() && l.p.dur in 5.0..960.0 &&
        // PCM length must agree with its own sr/ch/duration: a
        // truncated/merged-under-us decode must fail here in
        // the lobby, not inside Player/render at the countdown.
        abs(l.p.data.size.toDouble() / l.p.ch / l.p.sr - l.p.dur) < 0.01 &&
        l.a.dur.isFinite() && l.a.dur > 0 && l.a.dur <= l.p.dur + 2.0 &&
        l.a.lo.isNotEmpty() && l.a.mid.isNotEmpty() &&
        l.a.dt.isFinite() && l.a.dt > 0 &&
        l.th.stages.isNotEmpty() &&
        // a recycled/zero-size cover bitmap crashes draw, not here
        (l.th.cover == null ||
            (l.th.cover.width in 1..4096 && l.th.cover.height in 1..4096)) &&
        l.notes.zipWithNext().all { (a, b) -> b.t >= a.t } &&
        l.notes.all {
            it.t.isFinite() && it.dur.isFinite() &&
                it.t >= 0.0 && it.t <= l.a.dur + 2.0 &&
                it.dur in 0.0..30.0 && it.lane in 0..2 && it.sw in 0..8
        }

/** The file behind a prepared launch must still be on the
 *  phone at Ready/start (deleted or merge-renamed between
 *  preparing and both-ready is a plain state, not a crash
 *  inside envelope/preview decode at game entry). */
private fun raceLaunchFilePresent(ctx: Context, l: Launch?): Boolean =
    l != null && runCatching { File(songDir(ctx), l.name).isFile }
        .getOrDefault(false)

// ------------------------------------------------------------------
// V32 owned-song matching. The old path trusted ONE cached
// title (Library.findLibrarySong over songInfo's never-
// invalidated info_ cache): a joiner copy tagged/filenamed
// "T.I BLAZE - Sometimes (feat. Olamide)" reads back as
// title="T.I BLAZE", artist="Sometimes…" and the owned song
// showed "You don't have this song yet" + DOWNLOAD; a wrong
// same-title file picked first also blocked the right copy
// forever. Now every library file is a candidate scored on
// several independent signals and candidates are tried in
// rank order; the audio fingerprint + tier/note-count gates
// in preparation remain the anti-cheat truth, so a tolerant
// title match can never admit a different recording.
// ------------------------------------------------------------------

/** Version words that make a different recording. A candidate
 *  whose version words differ from the room song's is never
 *  the owned copy, however close the rest of the title is. */
private val RACE_VERSION_WORDS = listOf(
    "remix", "live", "cover", "acoustic", "instrumental",
    "sped", "slowed", "nightcore", "karaoke", "reprise",
)
private fun raceVersionWords(title: String): Set<String> {
    val plain = " " + SongIdentity.titleKey(title) + " "
    return RACE_VERSION_WORDS.filter { " $it " in plain }.toSet()
}

/** Cached race identity (fingerprint + duration) for [f] with
 *  NO decode, or null when the fp_ cache is absent/stale.
 *  Mirrors Library.fingerprintCached's stamp format. */
private fun raceCachedIdentity(
    sp: SharedPreferences, f: File,
): Pair<String?, Double>? {
    val raw = runCatching { sp.getString("fp_${f.name}", null) }
        .getOrNull() ?: return null
    val p = raw.split("|")
    if (p.size != 4 || "${p[0]}|${p[1]}" !=
        "${f.length()}|${f.lastModified()}") return null
    if (p[3] != "none" && !p[3].startsWith("v2.")) return null
    return (p[3].takeIf { it != "none" }) to (p[2].toDoubleOrNull() ?: 0.0)
}

/** Artist compatibility for candidate ranking: equal first
 *  artist, one a prefix of the other, either unknown, or the
 *  room artist named inside the candidate title (feat. lines
 *  and "Artist - Title" filenames put it there). */
private fun raceArtistCompat(
    room: RaceSong, candTitle: String, candArtist: String,
): Boolean {
    val roomKey = SongIdentity.artistKey(room.artist)
    if (roomKey.isEmpty()) return true
    val candKey = SongIdentity.artistKey(candArtist)
    if (candKey.isEmpty()) return true
    if (candKey == roomKey || candKey.startsWith("$roomKey ") ||
        roomKey.startsWith("$candKey ")) return true
    // punctuation-spacing aliases: "Ti Blaze" == "T.I BLAZE"
    if (candKey.replace(" ", "") == roomKey.replace(" ", "")) return true
    if (candKey.split(" ").toSet() == roomKey.split(" ").toSet())
        return true
    // every room-artist token present in the candidate title
    // ("T.I BLAZE" -> t/i/blaze inside "T.I BLAZE - Sometimes")
    val titleTokens = SongIdentity.titleKey(candTitle).split(" ").toSet()
    return roomKey.split(" ").all { it in titleTokens }
}

/**
 * Ranked owned-copy candidates for the room song, best first.
 * Signals, strongest first: cached audio fingerprint match
 * (tags/filename irrelevant), exact title+artist, SongIdentity
 * match (feat./parenthetical/casing/punctuation normalised),
 * title-key match with compatible artist, filename in either
 * "Title - Artist" or "Artist - Title" order. The legacy
 * songKey is positive evidence only (its 5s duration bucket
 * splits identical songs across the boundary, so a key
 * mismatch proves nothing). Blocking — off main thread.
 */
private fun raceOwnedCandidates(
    ctx: Context, sp: SharedPreferences, room: RaceSong,
): List<Pair<Int, File>> {
    val roomTitleKey = SongIdentity.titleKey(room.title)
    val roomNorm = normSongTitle(room.title)
    val roomVersions = raceVersionWords(room.title)
    val scored = ArrayList<Pair<Int, File>>()
    for (f in listSongs(ctx)) {
        var score = 0
        // cached fingerprint: the strongest owned signal, and
        // the only one that survives garbage tags + filename
        val cached = raceCachedIdentity(sp, f)
        if (cached != null && !room.fingerprint.isNullOrBlank() &&
            !cached.first.isNullOrBlank() &&
            raceFingerprintsMatch(room.fingerprint, cached.first))
            score = maxOf(score, 100)
        val (tagTitle, tagArtist) = runCatching { songInfo(ctx, f) }
            .getOrDefault("" to "")
        val fileBase = f.nameWithoutExtension.replace('_', ' ')
        // (title, artist) readings of this file: tags, filename
        // whole, and both split orders — downloads disagree
        // about which side of "A - B" is the title.
        val readings = ArrayList<Pair<String, String>>()
        readings.add(tagTitle to tagArtist)
        readings.add(fileBase to tagArtist)
        val parts = fileBase.split(" - ").map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parts.size >= 2) {
            readings.add(parts.first() to parts.drop(1).joinToString(" - "))
            readings.add(parts.last() to parts.dropLast(1).joinToString(" - "))
            readings.add(parts.drop(1).joinToString(" - ") to parts.first())
            readings.add(parts.dropLast(1).joinToString(" - ") to parts.last())
        }
        for ((t, a) in readings) {
            if (t.isBlank()) continue
            if (raceVersionWords(t) != roomVersions) continue
            val titleHit = SongIdentity.titleKey(t) == roomTitleKey ||
                normSongTitle(t) == roomNorm
            when {
                t.equals(room.title, true) && a.equals(room.artist, true) ->
                    score = maxOf(score, 90)
                SongIdentity.matches(t, a, room.title, room.artist) ->
                    score = maxOf(score, 80)
                titleHit && raceArtistCompat(room, t, a) ->
                    score = maxOf(score, 70)
                titleHit -> score = maxOf(score, 40)
            }
            // legacy key agreement is a rank boost, never a gate
            if (score > 0 && !room.key.isNullOrBlank() &&
                room.durationMs > 0 &&
                Backend.songKey(t, a, room.durationMs / 1000.0) == room.key)
                score += 5
        }
        if (score > 0) scored.add(score to f)
    }
    return scored.sortedByDescending { it.first }
        .distinctBy { it.second.name }
}

// ------------------------------------------------------------------
// Hand-rolled Phoenix websocket client for Supabase Realtime
// (vsn 1.0.0 JSON text frames). RFC 6455 framing over TLS:
// masked client frames, fragmentation reassembly, ping/pong,
// phx_join (private channel), heartbeat, broadcast, presence
// track/state/diff, reconnect with backoff + token refresh.
// ------------------------------------------------------------------
private class RaceSocket(
    private val code: String,
    private val uid: String,
    private val displayName: String,
    private val tokenProvider: (forceRefresh: Boolean) -> String?,
    private val onEvent: (event: String, payload: JSONObject) -> Unit,
    private val onPresence: (Set<String>) -> Unit,
    private val onState: (joined: Boolean) -> Unit,
) {
    @Volatile private var closed = false
    @Volatile private var socket: Socket? = null
    @Volatile private var out: BufferedOutputStream? = null
    @Volatile private var joined = false
    private val sendLock = Any()
    private val refs = AtomicInteger(0)
    @Volatile private var joinRef = ""
    @Volatile private var joinRefused = false
    private val presenceKeys = mutableSetOf<String>()
    private val topic = "realtime:race:$code"

    fun start() {
        Thread { connectLoop() }.apply { isDaemon = true }.start()
        Thread {
            while (!closed) {
                try {
                    Thread.sleep(20_000)
                    if (!closed && socket != null) sendMessage(
                        "phoenix", "heartbeat", JSONObject(), joinRef = null)
                } catch (t: Throwable) { /* reconnect loop owns recovery */ }
            }
        }.apply { isDaemon = true }.start()
    }

    fun close() {
        closed = true
        if (joined) {
            runCatching {
                sendMessage(topic, "presence", JSONObject()
                    .put("type", "presence").put("event", "untrack")
                    .put("payload", JSONObject()))
                sendMessage(topic, "phx_leave", JSONObject())
            }
        }
        joined = false
        runCatching { socket?.close() }
        socket = null; out = null
    }

    fun broadcast(event: String, payload: JSONObject) {
        if (!joined) return
        sendMessage(topic, "broadcast", JSONObject()
            .put("type", "broadcast").put("event", event)
            .put("payload", payload))
    }

    private fun connectLoop() {
        var backoffMs = 1_000L
        while (!closed) {
            try {
                val refresh = joinRefused; joinRefused = false
                connectOnce(refresh) // joins, then reads until drop
                backoffMs = 1_000L
            } catch (t: Throwable) {
                // plain Offline in the UI; retry below. Throwable,
                // not Exception: an Error on this thread must
                // degrade to reconnect, never kill realtime.
            }
            joined = false
            if (!closed) runCatching { onState(false) }
            runCatching { socket?.close() }
            socket = null; out = null
            if (closed) break
            try { Thread.sleep(backoffMs) } catch (e: Exception) { }
            backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
        }
    }

    private fun connectOnce(forceRefresh: Boolean) {
        val host = Backend.DEFAULT_URL
            .removePrefix("https://").removePrefix("http://")
            .substringBefore('/')
        val token = tokenProvider(forceRefresh)
            ?: throw IllegalStateException("no session")
        val sock = SSLSocketFactory.getDefault()
            .createSocket(host, 443) as Socket
        sock.soTimeout = 15_000
        socket = sock
        val input = BufferedInputStream(sock.getInputStream())
        val output = BufferedOutputStream(sock.getOutputStream())
        out = output
        val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        // android.util.Base64: java.util.Base64 needs API 26+
        // (minSdk 24 — on older phones the socket thread died
        // with NoClassDefFoundError and realtime never joined)
        val wsKey = AndroidBase64.encodeToString(keyBytes, AndroidBase64.NO_WRAP)
        val path = "/realtime/v1/websocket?apikey=" +
            URLEncoder.encode(Backend.DEFAULT_KEY, "UTF-8") + "&vsn=1.0.0"
        val handshake = "GET $path HTTP/1.1\r\n" +
            "Host: $host\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $wsKey\r\n" +
            "Sec-WebSocket-Version: 13\r\n\r\n"
        output.write(handshake.toByteArray(Charsets.UTF_8)); output.flush()
        // Read the HTTP response headers byte-wise so no frame
        // bytes are swallowed by a buffered reader.
        val header = StringBuilder()
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b < 0) throw IllegalStateException("handshake eof")
            header.append(b.toChar())
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (header.length > 16_384) throw IllegalStateException("handshake big")
        }
        val head = header.toString()
        if (!head.contains(" 101")) throw IllegalStateException("handshake refused")
        val expectedAccept = AndroidBase64.encodeToString(
            MessageDigest.getInstance("SHA-1").digest(
                (wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                    .toByteArray(Charsets.UTF_8)), AndroidBase64.NO_WRAP)
        val accept = head.lineSequence()
            .firstOrNull { it.startsWith("Sec-WebSocket-Accept:", true) }
            ?.substringAfter(':')?.trim()
        if (accept != null && accept != expectedAccept)
            throw IllegalStateException("handshake accept mismatch")
        sock.soTimeout = 0
        // phx_join: private channel, broadcast + presence, own JWT.
        joinRef = refs.incrementAndGet().toString()
        val payload = JSONObject()
            .put("config", JSONObject()
                .put("broadcast", JSONObject()
                    .put("ack", false).put("self", false))
                .put("presence", JSONObject()
                    .put("key", uid).put("enabled", true))
                .put("private", true))
            .put("access_token", token)
        sendMessage(topic, "phx_join", payload, ref = joinRef, joinRef = joinRef)
        readLoop(input)
    }

    private fun readLoop(input: BufferedInputStream) {
        var fragment: StringBuilder? = null
        while (!closed) {
            val b0 = input.read(); if (b0 < 0) return
            val b1 = input.read(); if (b1 < 0) return
            val fin = b0 and 0x80 != 0
            val opcode = b0 and 0x0F
            val masked = b1 and 0x80 != 0
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) len = ((readByte(input) shl 8) or readByte(input)).toLong()
            else if (len == 127L) {
                len = 0
                repeat(8) { len = (len shl 8) or readByte(input).toLong() }
            }
            if (len < 0 || len > 1_000_000L) return // protocol error: reconnect
            val mask = if (masked) ByteArray(4) { readByte(input).toByte() } else null
            val data = ByteArray(len.toInt())
            var got = 0
            while (got < data.size) {
                val n = input.read(data, got, data.size - got)
                if (n < 0) return
                got += n
            }
            if (mask != null) for (i in data.indices)
                data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (opcode) {
                0x8 -> return // close
                0x9 -> sendFrame(0xA, data) // ping -> pong
                0xA -> Unit // pong
                0x1, 0x2, 0x0 -> {
                    val text = data.toString(Charsets.UTF_8)
                    if (!fin) {
                        if (fragment == null) fragment = StringBuilder()
                        fragment!!.append(text)
                    } else {
                        val full = if (fragment != null)
                            fragment.toString() + text else text
                        fragment = null
                        if (opcode != 0x2) handleMessage(full)
                    }
                }
                else -> return
            }
        }
    }

    private fun readByte(input: BufferedInputStream): Int {
        val b = input.read()
        if (b < 0) throw IllegalStateException("eof")
        return b
    }

    private fun handleMessage(text: String) {
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        val event = msg.optString("event")
        val payload = msg.optJSONObject("payload") ?: JSONObject()
        when (event) {
            "phx_reply" -> {
                if (msg.optString("ref") == joinRef) {
                    if (payload.optString("status") == "ok") {
                        joined = true
                        runCatching { onState(true) }
                        // presence track: who is in the room
                        sendMessage(topic, "presence", JSONObject()
                            .put("type", "presence").put("event", "track")
                            .put("payload", JSONObject()
                                .put("uid", uid).put("name", displayName)
                                .put("at", System.currentTimeMillis())))
                        runCatching { onEvent("joined", JSONObject()) }
                    } else {
                        // unauthorized / not set up: drop and let the
                        // reconnect loop refresh the token once + retry
                        joinRefused = true
                        runCatching { socket?.close() }
                    }
                }
            }
            "broadcast" -> {
                val inner = payload.optJSONObject("payload") ?: JSONObject()
                runCatching { onEvent(payload.optString("event"), inner) }
            }
            "presence_state" -> {
                synchronized(presenceKeys) {
                    presenceKeys.clear()
                    payload.keys().forEach { presenceKeys.add(it) }
                    runCatching { onPresence(presenceKeys.toSet()) }
                }
            }
            "presence_diff" -> {
                synchronized(presenceKeys) {
                    payload.optJSONObject("joins")?.keys()
                        ?.forEach { presenceKeys.add(it) }
                    payload.optJSONObject("leaves")?.keys()
                        ?.forEach { presenceKeys.remove(it) }
                    runCatching { onPresence(presenceKeys.toSet()) }
                }
            }
            "phx_error", "phx_close" -> runCatching { socket?.close() }
            else -> Unit
        }
    }

    private fun sendMessage(
        topic: String, event: String, payload: JSONObject,
        ref: String? = refs.incrementAndGet().toString(),
        joinRef: String? = this.joinRef,
    ) {
        val msg = JSONObject()
            .put("topic", topic).put("event", event)
            .put("payload", payload)
            .put("ref", ref ?: JSONObject.NULL)
            .put("join_ref", joinRef ?: JSONObject.NULL)
        sendFrame(0x1, msg.toString().toByteArray(Charsets.UTF_8))
    }

    private fun sendFrame(opcode: Int, data: ByteArray) {
        val output = out ?: return
        synchronized(sendLock) {
            try {
                val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
                val head = mutableListOf<Byte>()
                head.add((0x80 or opcode).toByte())
                when {
                    data.size < 126 ->
                        head.add((0x80 or data.size).toByte())
                    data.size < 65_536 -> {
                        head.add((0x80 or 126).toByte())
                        head.add((data.size shr 8).toByte())
                        head.add(data.size.toByte())
                    }
                    else -> {
                        head.add((0x80 or 127).toByte())
                        for (i in 7 downTo 0)
                            head.add((data.size.toLong() shr (8 * i)).toByte())
                    }
                }
                val masked = ByteArray(data.size) { i ->
                    (data[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
                output.write(head.toByteArray())
                output.write(mask)
                output.write(masked)
                output.flush()
            } catch (t: Throwable) {
                runCatching { socket?.close() }
            }
        }
    }
}

// ------------------------------------------------------------------
// Shared race UI bits (soft frosted glass, Mat tokens: both themes)
// ------------------------------------------------------------------
@Composable
private fun RaceField(value: String, hint: String, onChange: (String) -> Unit) {
    Box(Modifier.fillMaxWidth()
        .gameSurface(Color(0xFF160A10), radius = 14.dp)
        .padding(horizontal = 14.dp, vertical = 12.dp)) {
        if (value.isEmpty())
            Text(hint, color = Mat.Cream.copy(alpha = .78f), fontSize = 13.sp)
        BasicTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = true,
            textStyle = TextStyle(color = Mat.Cream, fontSize = 13.sp),
            cursorBrush = SolidColor(Mat.Rose))
    }
}

@Composable
private fun RacePlayerRow(
    player: RacePlayer?, fallback: String, note: String, ready: Boolean?,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val av = player?.avatarId
        if (av != null && av in 0..29) AvatarImage(av, 46.dp)
        else Box(Modifier.size(46.dp)
            .gameSurface(Mat.PanelHi, radius = 23.dp), Alignment.Center) {
            ChunkyIcon("user", Mat.Rose, 26.dp)
        }
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(player?.username ?: fallback, color = Mat.Cream,
                fontFamily = Display, fontSize = 16.sp, maxLines = 2)
            if (note.isNotEmpty()) Text(note,
                color = Mat.Cream.copy(alpha = .82f), fontSize = 12.sp,
                maxLines = 2)
        }
        if (ready != null) GameChip(if (ready) "Ready" else "Not ready",
            selected = ready, iconKind = if (ready) "check" else "clock") {}
    }
}

@Composable
private fun RacePlainCard(icon: String, text: String) {
    GameCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).gameSurface(Mat.PanelHi, radius = 13.dp),
                Alignment.Center) { ChunkyIcon(icon, Mat.Rose, 26.dp) }
            Text(text, color = Mat.Cream, fontFamily = Display, fontSize = 15.sp,
                modifier = Modifier.padding(start = 12.dp))
        }
    }
}

/** Plain confirm popup (join / leave). Nothing runs until the
 *  confirm press; Cancel and tap-outside both just close it. */
@Composable
private fun RaceConfirm(
    title: String, body: String, confirmText: String,
    onDismiss: () -> Unit, onConfirm: () -> Unit,
) {
    GameDialog(onDismiss = onDismiss) {
        Text(title, color = Mat.Cream, fontFamily = Display,
            fontSize = 18.sp, maxLines = 2)
        if (body.isNotEmpty()) Text(body,
            color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp,
            maxLines = 3, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(16.dp))
        GameButton(confirmText, Modifier.fillMaxWidth()) { onConfirm() }
        Spacer(Modifier.height(8.dp))
        GameButton("Cancel", Modifier.fillMaxWidth(),
            color = Mat.PanelHi, textColor = Mat.Cream) { onDismiss() }
    }
}

/**
 * Online → Race tab: create a room, join by code, accept a friend
 * invite. Opening a room is the player's press; nothing here
 * downloads or plays anything.
 */
@Composable
fun RaceHomePage(
    sp: SharedPreferences,
    onOpenRace: ((RaceRequest) -> Unit)?,
    modifier: Modifier = Modifier,
    // V34: Online > History tab (match history's one home)
    onOpenHistory: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var invites by remember { mutableStateOf<List<RaceRoom>?>(null) }
    var state by remember { mutableStateOf("loading") } // loading|ok|offline|setup
    var codeIn by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    // joining always asks first: (code, dialog title, dialog body)
    var pendingJoin by remember {
        mutableStateOf<Triple<String, String, String>?>(null)
    }

    fun load() {
        scope.launch(Dispatchers.IO) {
            try {
                Backend.autoConnect(sp)
                val list = Backend.raceInvites(sp)
                val rooms = (0 until list.length()).mapNotNull { i ->
                    list.optJSONObject(i)?.let { parseRaceRoom(it) }
                }
                withContext(Dispatchers.Main) { invites = rooms; state = "ok" }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                withContext(Dispatchers.Main) {
                    // A transient poll failure must not blank a
                    // list that already loaded (false Offline).
                    state = when {
                        Backend.isNotSetup(e) -> "setup"
                        invites != null -> "ok"
                        else -> "offline"
                    }
                }
            }
        }
    }
    LaunchedEffect(appResumes) { load() }
    LaunchedEffect(Unit) {
        while (true) { delay(10_000); load() }
    }

    Column(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Section("Race", "bolt")
        when (state) {
            "setup" -> RacePlainCard("bolt", "Race not set up yet")
            "offline" -> {
                RacePlainCard("swap", "Offline")
                GameButton("Retry", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, textColor = Mat.Cream,
                    iconKind = "swap") { state = "loading"; load() }
            }
            else -> {
                GameCard(glow = true) {
                    Text("Live room race", color = Mat.Cream,
                        fontFamily = Display, fontSize = 17.sp)
                    Spacer(Modifier.height(12.dp))
                    GameButton("Create room", Modifier.fillMaxWidth(),
                        iconKind = "bolt") {
                        if (onOpenRace != null) onOpenRace(RaceRequest.Create())
                        else status = "Race not ready yet"
                    }
                }
                GameCard {
                    RaceField(codeIn, "Room code XXX-XXX") {
                        codeIn = it.uppercase()
                            .filter { c -> c.isLetterOrDigit() || c == '-' }
                            .take(7)
                    }
                    Spacer(Modifier.height(8.dp))
                    GameButton("Join room", Modifier.fillMaxWidth(),
                        color = Mat.PanelHi, textColor = Mat.Cream,
                        iconKind = "chevR",
                        enabled = codeIn.replace("-", "").length == 6) {
                        if (onOpenRace != null) {
                            val code = codeIn.replace("-", "")
                            pendingJoin = Triple(code,
                                "Join room ${raceCodeText(code)}?",
                                "")
                        } else status = "Race not ready yet"
                    }
                }
                if (status.isNotEmpty()) Text(status, color = Mat.Rose,
                    fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                Section("Invites", "note")
                when {
                    invites == null -> RacePlainCard("disc", "Loading…")
                    invites!!.isEmpty() -> RacePlainCard("note", "No invites yet")
                    else -> invites!!.forEach { room ->
                        GameCard {
                            RacePlayerRow(room.host, "Friend",
                                room.song?.let { "${it.title} · ${it.artist}" }
                                    ?: "Picking a song…", null)
                            Spacer(Modifier.height(10.dp))
                            Row(Modifier.fillMaxWidth(),
                                Arrangement.spacedBy(8.dp)) {
                                GameButton("Race", Modifier.weight(1f),
                                    iconKind = "bolt") {
                                    pendingJoin = Triple(room.code,
                                        "Race ${room.host?.username ?: "your friend"}?",
                                        room.song?.let {
                                            "${it.title} · ${it.artist}"
                                        } ?: "Picking a song…")
                                }
                                GameButton("Decline", Modifier.weight(1f),
                                    color = Mat.PanelHi, textColor = Mat.Cream) {
                                    scope.launch(Dispatchers.IO) {
                                        runCatching {
                                            Backend.declineRaceInvite(sp, room.code)
                                        }
                                        withContext(Dispatchers.Main) { load() }
                                    }
                                }
                            }
                        }
                    }
                }
                if (onOpenHistory != null) {
                    Section("Match history", "clock")
                    GameCard(Modifier.clickable { onOpenHistory() }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(42.dp)
                                .gameSurface(Mat.PanelHi, radius = 13.dp),
                                Alignment.Center) {
                                ChunkyIcon("clock", Mat.Rose, 26.dp)
                            }
                            Text("Past races", color = Mat.Cream,
                                fontFamily = Display, fontSize = 15.sp,
                                modifier = Modifier.padding(start = 12.dp)
                                    .weight(1f))
                            ChunkyIcon("chevR", Mat.Rose, 22.dp)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    pendingJoin?.let { (code, title, body) ->
        RaceConfirm(title, body, "Join room",
            onDismiss = { pendingJoin = null }) {
            pendingJoin = null
            if (onOpenRace != null) onOpenRace(RaceRequest.Join(code))
            else status = "Race not ready yet"
        }
    }
}


// ------------------------------------------------------------------
// V34 match history (Online > History): server-backed rows from
// MATCH_HISTORY.sql — opponent, song, both scores, result, date.
// Recorded when a round is decided/claimed, so it survives the
// room being destroyed after both players leave.
// ------------------------------------------------------------------
private data class MatchHistoryRow(
    val opponent: String, val opponentAvatarId: Int?,
    val title: String, val artist: String,
    val myScore: Int?, val opponentScore: Int?,
    val result: String, val myQuit: Boolean, val opponentQuit: Boolean,
    val finishedMs: Long,
)

private fun parseMatchHistory(a: JSONArray): List<MatchHistoryRow> =
    (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        MatchHistoryRow(
            opponent = o.optString("opponent_username").ifBlank { "Player" },
            opponentAvatarId = o.optString("opponent_avatar_id")
                .toIntOrNull(),
            title = o.optString("song_title"),
            artist = o.optString("song_artist"),
            myScore = if (o.isNull("my_score")) null else o.optInt("my_score"),
            opponentScore = if (o.isNull("opponent_score")) null
                else o.optInt("opponent_score"),
            result = o.optString("result", "draw"),
            myQuit = o.optBoolean("my_quit"),
            opponentQuit = o.optBoolean("opponent_quit"),
            finishedMs = o.optLong("finished_at_ms"),
        )
    }.filter { it.title.isNotBlank() }

@Composable
fun MatchHistoryPage(
    sp: SharedPreferences,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<MatchHistoryRow>?>(null) }
    var state by remember { mutableStateOf("loading") }
    // loading|ok|offline|setup

    fun load() {
        scope.launch(Dispatchers.IO) {
            try {
                Backend.autoConnect(sp)
                val list = parseMatchHistory(Backend.matchHistory(sp))
                withContext(Dispatchers.Main) { rows = list; state = "ok" }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                withContext(Dispatchers.Main) {
                    // a transient failure must not blank a loaded list
                    state = when {
                        Backend.isNotSetup(e) -> "setup"
                        rows != null -> "ok"
                        else -> "offline"
                    }
                }
            }
        }
    }
    LaunchedEffect(appResumes) { load() }

    Column(modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Section("Match history", "clock")
        when (state) {
            "setup" -> RacePlainCard("clock", "Match history not set up yet")
            "offline" -> {
                RacePlainCard("swap", "Offline")
                GameButton("Retry", Modifier.fillMaxWidth(),
                    color = Mat.PanelHi, textColor = Mat.Cream,
                    iconKind = "swap") { state = "loading"; load() }
            }
            else -> when {
                rows == null -> RacePlainCard("disc", "Loading…")
                rows!!.isEmpty() -> RacePlainCard("bolt", "No races yet")
                else -> rows!!.forEach { row ->
                    GameCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val av = row.opponentAvatarId
                            if (av != null && av in 0..29)
                                AvatarImage(av, 46.dp)
                            else Box(Modifier.size(46.dp)
                                .gameSurface(Mat.PanelHi, radius = 23.dp),
                                Alignment.Center) {
                                ChunkyIcon("user", Mat.Rose, 26.dp)
                            }
                            Column(Modifier.padding(start = 12.dp)
                                .weight(1f)) {
                                Text(row.opponent, color = Mat.Cream,
                                    fontFamily = Display, fontSize = 16.sp,
                                    maxLines = 2)
                                Text(
                                    listOf(row.title, row.artist)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · "),
                                    color = Mat.Cream.copy(alpha = .85f),
                                    fontSize = 13.sp, maxLines = 3)
                                if (row.finishedMs > 0) Text(
                                    java.text.SimpleDateFormat(
                                        "d MMM yyyy · HH:mm",
                                        java.util.Locale.getDefault())
                                        .format(java.util.Date(row.finishedMs)),
                                    color = Mat.Cream.copy(alpha = .78f),
                                    fontSize = 12.sp, maxLines = 1,
                                    modifier = Modifier.padding(top = 3.dp))
                                val quitNote = when {
                                    row.opponentQuit -> "Opponent quit"
                                    row.myQuit -> "You quit"
                                    else -> ""
                                }
                                if (quitNote.isNotEmpty()) Text(quitNote,
                                    color = Mat.Rose, fontSize = 12.sp,
                                    maxLines = 1)
                            }
                            Column(horizontalAlignment = Alignment.End,
                                modifier = Modifier.padding(start = 10.dp)) {
                                GameChip(
                                    when (row.result) {
                                        "win" -> "Win"
                                        "loss" -> "Loss"
                                        else -> "Draw"
                                    },
                                    selected = row.result == "win",
                                    iconKind = if (row.result == "win")
                                        "trophy" else null) {}
                                Text(
                                    (row.myScore?.let { "%,d".format(it) }
                                        ?: "—") + " – " +
                                        (row.opponentScore?.let {
                                            "%,d".format(it)
                                        } ?: "—"),
                                    color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold,
                                    fontSize = 16.sp, maxLines = 1,
                                    modifier = Modifier.padding(top = 6.dp))
                                Text("You – ${row.opponent}",
                                    color = Mat.Cream.copy(alpha = .78f),
                                    fontSize = 11.sp, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

// ------------------------------------------------------------------
// Race room screen: lobby -> synced countdown -> race -> winner
// ------------------------------------------------------------------
private class RaceUi {
    var phase by mutableStateOf("loading") // loading|setup|offline|expired|lobby|racing|done
    var room by mutableStateOf<RaceRoom?>(null)
    var status by mutableStateOf("")
    var busy by mutableStateOf("")
    var leaving by mutableStateOf(false)
    var confirmLeave by mutableStateOf(false)
    var wsJoined by mutableStateOf(false)
    var presence by mutableStateOf<Set<String>>(emptySet())
    var offsetMs by mutableLongStateOf(0L) // server clock - this phone
    var bestRttMs by mutableLongStateOf(Long.MAX_VALUE)
    var songState by mutableStateOf("none")
    // none|checking|missing|mismatch|preparing|ready
    var launch by mutableStateOf<Launch?>(null)
    var launchKey by mutableStateOf("")
    var myFingerprint by mutableStateOf<String?>(null)
    var prevBest by mutableIntStateOf(0)
    var picking by mutableStateOf(false)
    var checkTick by mutableIntStateOf(0)
    var racingRound by mutableIntStateOf(0)
    var enteredRound by mutableIntStateOf(0)
    var finalSubmitted by mutableStateOf(false)
    var banked by mutableStateOf(false)
    var pendingFinal by mutableStateOf<JSONObject?>(null)
    var nowMs by mutableLongStateOf(System.currentTimeMillis())
    // Last successful room RPC (create/join/poll/ready/...).
    // Offline shows only when this is stale AND realtime is
    // down — a refused/slow socket alone is not Offline while
    // the poll is happily carrying the room (invite waiting).
    var lastOkMs by mutableLongStateOf(0L)
    // V31: server generation time of the last applied room.
    // A response generated before it is stale (in-flight poll
    // overtaken by the ready/countdown response) and is
    // dropped instead of regressing the room. Main-thread only.
    var lastServerNowMs = 0L
    // Frozen synced start: set once per server start_at, so
    // later clock-offset refinements never move the instant
    // GameScreen is counting to (or restart its start effect).
    var frozenStartServerMs by mutableLongStateOf(0L)
    var frozenStartAtWallMs by mutableLongStateOf(0L)
    // start_at of a round whose start failed on this phone:
    // polls must not bounce the player straight back into it.
    var startFailedForStartMs by mutableLongStateOf(0L)
    var myUid by mutableStateOf("")
    var initAtMs = System.currentTimeMillis()
    var lastProgressAt = 0L
    var progressSeq = 0
    var oppSeq = -1
    // V35: this run's one-hand mark (set at submitFinal from
    // Game.oneHand) and the round whose win was counted.
    var myOneHand = false
}

@Composable
fun RacePage(
    sp: SharedPreferences,
    request: RaceRequest,
    accent: Color,
    accent2: Color,
    off: Int,
    route: String,
    vibOn: Boolean,
    prepare: suspend (File) -> Launch,
    onNeedDownload: (title: String, artist: String) -> Unit,
    onPlayed: (Launch) -> Unit,
    onOffset: (Int) -> Unit,
    onExit: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val ui = remember { RaceUi().apply { myUid = Backend.userId(sp) ?: "" } }
    val opp = remember { RaceOpponentState() }
    var socket by remember { mutableStateOf<RaceSocket?>(null) }
    var retryTick by remember { mutableIntStateOf(0) }

    // V32: pre-analysis yields while a race room is open, and
    // the launch breadcrumb trail starts here.
    DisposableEffect(Unit) {
        PreAnalyse.raceEnter()
        CrashLog.breadcrumb(ctx, "race room open: " + when (request) {
            is RaceRequest.Create -> "create (host)"
            is RaceRequest.Invite -> "invite (host)"
            is RaceRequest.Join -> "join ${request.code} (joiner)"
        })
        onDispose {
            PreAnalyse.raceExit()
            CrashLog.breadcrumb(ctx, "race room closed")
        }
    }

    fun applyRoom(r: RaceRoom, rttMs: Long = -1L, sentAtMs: Long = 0L) {
        ui.lastOkMs = System.currentTimeMillis()
        // V31 stale-response guard: responses can land out of
        // order (poll + broadcast refetch + ready response all
        // in flight at both-ready). server_now_ms is stamped
        // when the server generated the room, so anything
        // older than the last applied room is dropped whole —
        // it must never regress countdown -> lobby, zero the
        // start time, or unmount the game mid-countdown.
        val stale = r.serverNowMs > 0 && ui.lastServerNowMs > 0 &&
            r.serverNowMs < ui.lastServerNowMs
        // Progress is never stale: a countdown/finished/new-round
        // room whose transaction merely started before a poll
        // that read the old lobby must still land (the next poll
        // would heal it, but the start instant would be late).
        val progress = (r.status == "countdown" && ui.phase == "lobby") ||
            (r.status == "finished" && ui.phase in listOf("lobby", "racing")) ||
            (ui.room != null && r.round > (ui.room?.round ?: 0))
        if (stale && !progress) return
        if (r.serverNowMs > ui.lastServerNowMs)
            ui.lastServerNowMs = r.serverNowMs
        val curRoom = ui.room
        if (curRoom != null && r.code == curRoom.code) {
            if (r.round < curRoom.round) return
            // Same-round status never regresses once racing/done,
            // even if a same-millisecond stale room slips past
            // the generation-time guard above.
            if (ui.phase == "racing" && r.round == ui.racingRound &&
                r.status == "lobby") return
            if (ui.phase == "done" && r.round == ui.racingRound &&
                r.status == "countdown") return
        }
        if (r.serverNowMs > 0 && rttMs >= 0) {
            // NTP-style midpoint estimate; keep the tightest sample
            if (rttMs <= ui.bestRttMs + 50) {
                ui.bestRttMs = minOf(ui.bestRttMs, rttMs)
                ui.offsetMs = r.serverNowMs - (sentAtMs + rttMs / 2)
            }
        }
        r.opponent?.let { opp.name = it.username }
        opp.present = r.opponent?.let { it.id in ui.presence }
            ?: ui.presence.any { it != ui.myUid }
        if (r.oppQuit && opp.state == 0) opp.state = 3
        // server results are the truth for the opponent's final
        r.results.firstOrNull { it.userId == r.opponent?.id }?.let { res ->
            opp.score = res.score
            opp.state = when { res.quit -> 3; res.failed -> 2; else -> 1 }
        }
        // Freeze the synced start instant for this start_at.
        // A genuinely new start_at (rematch, or both-ready again
        // after a song change in the same round) refreezes; the
        // same start_at with a refined clock offset does not.
        if (r.status == "countdown" && r.startAtMs > 0 &&
            ui.frozenStartServerMs != r.startAtMs) {
            ui.frozenStartServerMs = r.startAtMs
            ui.frozenStartAtWallMs = r.startAtMs - ui.offsetMs
        }
        // V35 race-win counter (Rival secret): counted once
        // per room+round, deduped in prefs so re-entering a
        // finished room or a poll replay cannot recount it.
        // One-hand wins are marked separately and never feed
        // the two-hand win counter (no race advantage); the
        // room result itself is unchanged either way.
        if (r.status == "finished") {
            val key = "ranked_settled_${r.code}_${r.round}"
            if (!sp.getBoolean(key, false)) {
                sp.edit().putBoolean(key, true).apply()
                Thread { runCatching { Backend.rankedSettle(sp, r.code) } }.start()
            }
        }
        if (r.status == "finished" && r.winnerId != null &&
            r.winnerId == ui.myUid && ui.myUid.isNotBlank()) {
            val mark = "${r.code}:${r.round}"
            val log = (sp.getString("b35_race_win_log", "") ?: "")
                .split(",").filter { it.isNotBlank() }
            if (mark !in log) {
                val key = if (ui.myOneHand) "b35_race_wins_one_hand"
                    else "b35_race_wins"
                sp.edit().putInt(key, sp.getInt(key, 0) + 1)
                    .putString("b35_race_win_log",
                        (log + mark).takeLast(100).joinToString(","))
                    .apply()
            }
        }
        when {
            r.status == "countdown" && ui.phase in listOf("lobby", "done") &&
                ui.startFailedForStartMs != r.startAtMs -> {
                if (r.round != ui.racingRound) {
                    ui.racingRound = r.round
                    ui.finalSubmitted = false; ui.banked = false
                    ui.pendingFinal = null; ui.oppSeq = -1
                    opp.score = 0; opp.combo = 0; opp.state = 0
                }
                ui.phase = "racing"; ui.picking = false
                CrashLog.breadcrumb(ctx,
                    "race countdown: round=${r.round} " +
                        (if (r.meIsHost) "host" else "joiner") +
                        " startInMs=${ui.frozenStartAtWallMs -
                            System.currentTimeMillis()} " +
                        "offsetMs=${ui.offsetMs} " +
                        "launch=${ui.launch?.name} " +
                        "songState=${ui.songState}")
            }
            r.status == "finished" && ui.phase in listOf("racing", "lobby") ->
                ui.phase = "done"
            r.status == "lobby" && ui.phase == "done" -> ui.phase = "lobby"
            r.status == "lobby" && ui.phase == "loading" -> ui.phase = "lobby"
        }
        ui.room = r
    }

    fun refetch() {
        val code = ui.room?.code ?: return
        scope.launch(Dispatchers.IO) {
            val sent = System.currentTimeMillis()
            try {
                val j = Backend.getRaceRoom(sp, code)
                val rtt = System.currentTimeMillis() - sent
                withContext(Dispatchers.Main) {
                    applyRoom(parseRaceRoom(j), rtt, sent)
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                /* poll retries; plain Offline shows via ws */
            }
        }
    }

    fun broadcastState() {
        socket?.broadcast("state", JSONObject()
            .put("uid", ui.myUid).put("round", ui.room?.round ?: 0))
    }

    // ---- create / join + connect realtime ----
    LaunchedEffect(retryTick) {
        ui.phase = "loading"; ui.status = ""
        try {
            val sent = System.currentTimeMillis()
            val j = withContext(Dispatchers.IO) {
                Backend.autoConnect(sp)
                when (request) {
                    is RaceRequest.Create -> Backend.createRaceRoom(sp, null)
                    is RaceRequest.Invite ->
                        Backend.createRaceRoom(sp, request.friendId)
                    is RaceRequest.Join -> Backend.joinRaceRoom(sp, request.code)
                }
            }
            val rtt = System.currentTimeMillis() - sent
            val room = parseRaceRoom(j)
            ui.phase = "lobby"
            applyRoom(room, rtt, sent)
            if (request is RaceRequest.Invite)
                ui.status = "Invite sent to ${request.username}"
            val uid = Backend.userId(sp) ?: ui.myUid
            ui.myUid = uid
            val sock = RaceSocket(
                code = room.code, uid = uid,
                displayName = Backend.username(sp) ?: "Player",
                tokenProvider = { force ->
                    if (force) Backend.refreshSession(sp)
                    else Backend.accessToken(sp)
                        ?: Backend.refreshSession(sp)
                },
                // Socket callbacks arrive on the websocket read
                // thread: marshal every state write to Main and
                // guard it, so a malformed broadcast can never
                // crash the room or race composition.
                onEvent = { event, payload ->
                    scope.launch(Dispatchers.Main) { runCatching {
                    when (event) {
                        "joined" -> broadcastState()
                        "state" -> refetch()
                        "progress" -> {
                            val r = ui.room
                            if (r != null &&
                                payload.optString("uid") == r.opponent?.id &&
                                payload.optInt("round") == r.round &&
                                payload.optInt("seq") > ui.oppSeq) {
                                ui.oppSeq = payload.optInt("seq")
                                val cap = tierMax(
                                    (r.song?.tier ?: 0).coerceIn(0, 2))
                                opp.score = payload.optInt("score")
                                    .coerceIn(0, cap)
                                opp.combo = payload.optInt("combo")
                                    .coerceIn(0, r.song?.noteCount ?: 0)
                                val st = payload.optInt("state")
                                if (st != 0) opp.state =
                                    if (st == 2) 2 else 1
                            }
                        }
                        "final", "quit" -> {
                            if (payload.optString("uid") ==
                                ui.room?.opponent?.id) {
                                opp.score = payload.optInt("score")
                                    .coerceAtLeast(0)
                                opp.state = when {
                                    event == "quit" ||
                                        payload.optBoolean("quit") -> 3
                                    payload.optBoolean("failed") -> 2
                                    else -> 1
                                }
                            }
                            refetch()
                        }
                    }
                    } }
                },
                onPresence = { keys ->
                    scope.launch(Dispatchers.Main) { runCatching {
                        ui.presence = keys
                        val oppId = ui.room?.opponent?.id
                        opp.present = if (oppId != null) oppId in keys
                            else keys.any { it != uid }
                    } }
                },
                onState = { joined ->
                    scope.launch(Dispatchers.Main) { runCatching {
                        ui.wsJoined = joined
                    } }
                },
            )
            // Retry must not leave the old socket running beside
            // the new one (duplicate callbacks, presence flap).
            socket?.close()
            socket = sock
            sock.start()
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ui.phase = if (Backend.isNotSetup(e)) "setup" else "offline"
            ui.status = if (ui.phase == "setup") "Race not set up yet"
                else Backend.friendlyError(e)
        }
    }
    DisposableEffect(socket) {
        val s = socket
        onDispose { s?.close() }
    }

    // ---- room poll: fallback + clock offset + final retry ----
    LaunchedEffect(ui.room?.code) {
        val code = ui.room?.code ?: return@LaunchedEffect
        while (true) {
            delay(2_000)
            val sent = System.currentTimeMillis()
            try {
                val pending = ui.pendingFinal
                var finalDone = false
                var finalRefused = false
                val j = withContext(Dispatchers.IO) {
                    if (pending != null) {
                        try {
                            val done = Backend.submitRaceResult(sp, pending)
                            finalDone = true
                            done
                        } catch (e: Exception) {
                            if (Backend.friendlyError(e) == "Score not accepted")
                                finalRefused = true
                            Backend.getRaceRoom(sp, code)
                        }
                    } else Backend.getRaceRoom(sp, code)
                }
                if (finalDone) {
                    ui.pendingFinal = null; ui.finalSubmitted = true
                } else if (finalRefused) ui.pendingFinal = null
                val rtt = System.currentTimeMillis() - sent
                applyRoom(parseRaceRoom(j), rtt, sent)
                // (song prep rechecks on its own loop now — a
                // tick here must never restart preparation)
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // V34: the room itself is gone (expired, or
                // destroyed after both players left) — a plain
                // state with Back, not a silent Offline banner.
                // Mid-race the final/claim path owns the truth,
                // so only lobby/winner polls land here.
                if (Backend.friendlyError(e) == "Room not found" &&
                    ui.phase in listOf("lobby", "done") && !ui.leaving) {
                    ui.phase = "expired"; ui.status = "Room expired"
                }
                /* otherwise next poll; Offline needs poll+ws down */
            }
        }
    }
    LaunchedEffect(Unit) {
        while (true) { delay(500); ui.nowMs = System.currentTimeMillis() }
    }
    LaunchedEffect(appResumes) { if (ui.room != null) { ui.checkTick++; refetch() } }

    // ---- song ownership / chart preparation ----
    val song = ui.room?.song
    val songKey = song?.let {
        "${it.title}|${it.artist}|${it.fingerprint}|${it.durationMs}"
    } ?: ""
    // V30 single-flight preparation, keyed on the song alone.
    // The old effect also keyed on checkTick, which the poll and
    // app-resume bumped every few seconds while the joiner was
    // missing/mismatched: each bump cancelled and restarted the
    // effect, but prepare() (decode + analyse) does not stop on
    // cancellation, so several full preparations ran at once on
    // the joiner's phone — memory/native pressure exactly while
    // entering the game, intermittent, joiner-only (the host
    // prepares once in pickSong). Now: one loop per song; while
    // missing/mismatched it rechecks on a slow beat (a download
    // landing is picked up), and once preparing it never
    // restarts for the same song. A stale result for a song the
    // host has since changed is discarded by key.
    LaunchedEffect(songKey) {
        val s = ui.room?.song
        if (s == null) {
            ui.songState = "none"; ui.launch = null; ui.launchKey = ""
            return@LaunchedEffect
        }
        if (ui.launchKey == songKey && raceLaunchUsable(ui.launch)) {
            ui.songState = "ready"; return@LaunchedEffect
        }
        ui.launch = null; ui.launchKey = ""
        CrashLog.breadcrumb(ctx,
            "race song seen: ${s.title} / ${s.artist} " +
                "tier=${s.tier} notes=${s.noteCount} durMs=${s.durationMs}")
        // Copies that already mismatched are never re-prepared
        // until the file itself changes (a fresh download
        // landing) — no decode loop behind "mismatch". V32: a
        // SET, because several owned candidates may be tried.
        val badStamps = HashSet<String>()
        while (true) {
            ui.songState = "checking"
            try {
                // V32 tolerant owned match (raceOwnedCandidates):
                // tags, both filename orders, identity keys and
                // cached fingerprints, ranked — an owned
                // "Sometimes (feat. Olamide)" is recognised
                // however its copy is tagged/filenamed, and a
                // wrong same-title file no longer blocks it.
                val candidates = withContext(Dispatchers.IO) {
                    raceOwnedCandidates(ctx, sp, s)
                }.filter { (_, f) ->
                    "${f.name}|${f.length()}|${f.lastModified()}" !in badStamps
                }
                if (candidates.isEmpty()) {
                    // No candidate at all = genuinely not owned;
                    // candidates that all mismatched = mismatch.
                    ui.songState = if (badStamps.isEmpty()) "missing"
                        else "mismatch"
                    delay(2_500); continue
                }
                var settled = false
                for ((candScore, file) in candidates.take(3)) {
                    val stamp =
                        "${file.name}|${file.length()}|${file.lastModified()}"
                    if (!file.isFile || file.length() <= 0L) continue
                    // Cached fingerprint gates BEFORE any decode
                    // when present. On a cache miss identity is
                    // read AFTER prepare() from the cached
                    // analysis — the host's order. The old
                    // joiner order decoded the whole song for
                    // identity, then decoded it again to prepare.
                    val cached = raceCachedIdentity(sp, file)
                    if (cached != null &&
                        !raceFingerprintsMatch(s.fingerprint, cached.first)) {
                        badStamps.add(stamp); continue
                    }
                    // Duration pre-gate (cheap probe, no decode):
                    // encode padding/intro silence differs across
                    // sources, so tolerance is max(6s, 3%) here;
                    // the fingerprint/tier/note gates below are
                    // the anti-cheat truth for a different song.
                    val probeMs = withContext(Dispatchers.IO) {
                        probeAudioMs(file) ?: 0L
                    }
                    val durTolMs = maxOf(6_000.0, s.durationMs * 0.03)
                    if (s.durationMs > 0 && probeMs > 0 &&
                        abs(probeMs - s.durationMs) > durTolMs) {
                        badStamps.add(stamp); continue
                    }
                    // V31/V32: pre-analysis yields for the whole
                    // race (raceActive) and this file's queued
                    // copy is cancelled; race prep fills the
                    // same caches.
                    runCatching { PreAnalyse.cancel(file.name) }
                    ui.songState = "preparing"
                    CrashLog.breadcrumb(ctx,
                        "race prepare start: ${file.name}")
                    val launch = try {
                        prepare(file)
                    } catch (e: Throwable) {
                        if (e is kotlinx.coroutines.CancellationException)
                            throw e
                        // An unreadable candidate must not block
                        // the next owned copy, nor retry forever.
                        CrashLog.breadcrumb(ctx,
                            "race prepare error: ${file.name} " +
                                e.javaClass.simpleName)
                        badStamps.add(stamp); continue
                    }
                    // File replaced under us mid-prepare (download
                    // merge): the launch may be for other bytes.
                    val stampNow =
                        "${file.name}|${file.length()}|${file.lastModified()}"
                    if (stampNow != stamp || launch.name != file.name) {
                        ui.songState = "checking"; settled = true; break
                    }
                    val (fp, durSec) = withContext(Dispatchers.IO) {
                        raceSongIdentity(sp, file)
                    }
                    ui.myFingerprint = fp
                    val fpMatch = raceFingerprintsMatch(s.fingerprint, fp)
                    val fpKnown = !s.fingerprint.isNullOrBlank() &&
                        !fp.isNullOrBlank()
                    // A matching fingerprint proves the recording,
                    // so duration may drift by encode padding;
                    // with no fingerprint either side, title +
                    // tight duration is all there is — keep 4s.
                    val durOk = s.durationMs <= 0 || durSec <= 0 ||
                        abs(durSec * 1000 - s.durationMs) <=
                            (if (fpKnown && fpMatch) durTolMs else 4_000.0)
                    // Same song must mean same chart on both
                    // phones; a different encode that analyses
                    // differently is a plain mismatch, never an
                    // unfair race. Tier exact; note count
                    // tolerates encode drift (max(8, 4%),
                    // mirrored in RACE.sql sanity).
                    // A title-only candidate (artist incompatible,
                    // score < 70) must PROVE itself by fingerprint:
                    // both sides present and matching. Owned copies
                    // with garbage artist tags pass on audio proof;
                    // a different same-title song never does.
                    val proofOk = candScore >= 70 || (fpKnown && fpMatch)
                    if (!proofOk || !fpMatch || !durOk ||
                        !raceLaunchUsable(launch) ||
                        launch.tier != s.tier ||
                        abs(launch.notes.size - s.noteCount) >
                            maxOf(8, (s.noteCount * 4 + 99) / 100)) {
                        CrashLog.breadcrumb(ctx,
                            "race candidate mismatch: ${file.name} " +
                                "fpMatch=$fpMatch durOk=$durOk " +
                                "tier=${launch.tier}/${s.tier} " +
                                "notes=${launch.notes.size}/${s.noteCount}")
                        badStamps.add(stamp); continue
                    }
                    ui.launch = launch; ui.launchKey = songKey
                    ui.prevBest = readBest(sp, launch.name, launch.tier,
                        launch.max)?.substringAfter('|')?.toIntOrNull() ?: 0
                    ui.songState = "ready"
                    CrashLog.breadcrumb(ctx,
                        "race prepare ready: ${file.name} " +
                            "notes=${launch.notes.size}")
                    // Reclaim decode/analysis transients NOW, in
                    // the lobby, not under countdown pressure.
                    runCatching { System.gc() }
                    return@LaunchedEffect
                }
                if (!settled) ui.songState = "mismatch"
                delay(3_500)
            } catch (e: Throwable) {
                // Throwable, not Exception: an OutOfMemoryError
                // while decoding/analysing must land here as a
                // plain mismatch, never kill the app.
                if (e is kotlinx.coroutines.CancellationException) throw e
                CrashLog.breadcrumb(ctx,
                    "race prepare failed: ${e.javaClass.simpleName}")
                ui.songState = "mismatch"
                ui.status = plainError(e, "Could not read that song")
                delay(3_500)
            }
        }
    }

    fun pickSong(file: File) {
        val r = ui.room ?: return
        if (ui.busy.isNotEmpty()) return
        ui.busy = "Preparing song…"; ui.status = ""
        CrashLog.breadcrumb(ctx, "race host pick: ${file.name}")
        scope.launch {
            try {
                runCatching { PreAnalyse.cancel(file.name) }
                val launch = prepare(file)
                runCatching { System.gc() }
                if (!raceLaunchUsable(launch))
                    throw IllegalStateException("Could not read that song")
                val (fp, durSec) = withContext(Dispatchers.IO) {
                    raceSongIdentity(sp, file)
                }
                fun songBody(fpValue: String?) = JSONObject()
                    .put("p_code", r.code)
                    .put("p_song_key", Backend.songKey(
                        launch.title, launch.artist, launch.p.dur))
                    .put("p_title", launch.title)
                    .put("p_artist", launch.artist)
                    .put("p_duration_ms", (launch.p.dur * 1000).toInt())
                    .put("p_chart_duration_ms", (minOf(
                        launch.a.dur + 0.8,
                        (launch.notes.maxOfOrNull { it.t + it.dur } ?: launch.a.dur) + 1.5,
                    ) * 1000).toInt())
                    .put("p_fingerprint", fpValue ?: JSONObject.NULL)
                    .put("p_tier", launch.tier)
                    .put("p_note_count", launch.notes.size)
                val j = withContext(Dispatchers.IO) {
                    try {
                        Backend.setRaceSong(sp, songBody(fp))
                    } catch (e: Exception) {
                        // Server not yet on V29 RACE.sql: it rejects
                        // the composite fingerprint format. Retry
                        // with the legacy part alone — old strict
                        // matching, never a false mismatch.
                        val legacy = raceFingerprintLegacy(fp)
                        if (legacy == null || legacy == fp ||
                            Backend.friendlyError(e) != "Race not ready")
                            throw e
                        Backend.setRaceSong(sp, songBody(legacy))
                    }
                }
                ui.launch = launch
                ui.myFingerprint = fp
                ui.prevBest = readBest(sp, launch.name, launch.tier, launch.max)
                    ?.substringAfter('|')?.toIntOrNull() ?: 0
                val room = parseRaceRoom(j)
                ui.launchKey = room.song?.let {
                    "${it.title}|${it.artist}|${it.fingerprint}|${it.durationMs}"
                } ?: ""
                ui.songState = "ready"; ui.picking = false
                applyRoom(room)
                broadcastState()
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                ui.status = if (Backend.isNotSetup(e)) "Race not set up yet"
                    else plainError(e, Backend.friendlyError(e))
            } finally { ui.busy = "" }
        }
    }

    fun setReady(ready: Boolean) {
        val r = ui.room ?: return
        if (ui.busy.isNotEmpty()) return
        if (ready == r.meReady) return // idempotent: double-tap / duplicate event
        if (ready && (!raceLaunchUsable(ui.launch) ||
                !raceLaunchFilePresent(ctx, ui.launch))) {
            // Never ready-up on a launch that cannot enter the
            // game; plain state in the room instead.
            ui.songState = "mismatch"
            ui.status = "Song doesn't match"
            return
        }
        ui.busy = if (ready) "Ready…" else "…"; ui.status = ""
        CrashLog.breadcrumb(ctx,
            "race ready=$ready host=${r.meIsHost} launch=${ui.launch?.name}")
        scope.launch(Dispatchers.IO) {
            try {
                val j = try {
                    Backend.setRaceReady(sp, r.code, ready, ui.myFingerprint)
                } catch (e: Exception) {
                    // Pre-V29 server: composite fingerprint fails its
                    // strict segment match. Retry legacy-only.
                    val legacy = raceFingerprintLegacy(ui.myFingerprint)
                    if (!ready || legacy == null ||
                        legacy == ui.myFingerprint ||
                        Backend.friendlyError(e) != "Song doesn't match")
                        throw e
                    Backend.setRaceReady(sp, r.code, ready, legacy)
                }
                withContext(Dispatchers.Main) {
                    applyRoom(parseRaceRoom(j)); broadcastState()
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                withContext(Dispatchers.Main) {
                    ui.status = Backend.friendlyError(e)
                }
            } finally {
                withContext(Dispatchers.Main) { ui.busy = "" }
            }
        }
    }

    fun submitFinal(g: Game, quit: Boolean, thenExit: Boolean = false) {
        val r = ui.room ?: return
        val launch = ui.launch ?: return
        // V35: mark the run one-hand (attempt row via
        // bankResult/History, win counter, broadcast). The
        // race result still submits — the room needs its
        // truth — but Backend gates its leaderboard queue.
        ui.myOneHand = g.oneHand
        if (!quit && !ui.banked) {
            // banked exactly like a normal run (best/history/XP/queue);
            // a banking failure must never eat the race result
            runCatching { bankResult(ctx, sp, launch, g, ui.prevBest) }
            ui.banked = true
        }
        val pct = if (g.mx > 0) (g.score / g.mx).coerceIn(0.0, 1.0) else 0.0
        val medal = StatMath.medalOf(pct)
        val body = JSONObject()
            .put("p_code", r.code).put("p_round", r.round)
            .put("p_score", g.shown.toInt())
            .put("p_percent", pct * 100)
            .put("p_stars", starsOf(pct, launch.tier))
            .put("p_medal", if (medal > 0)
                StatMath.medalName(medal).lowercase().replace(' ', '_')
                else JSONObject.NULL)
            .put("p_max_combo", g.maxC)
            .put("p_perfect", g.cnt[0]).put("p_great", g.cnt[1])
            .put("p_ok", g.cnt[2] + g.cnt[4]).put("p_miss", g.cnt[3])
            .put("p_note_count", launch.notes.size)
            .put("p_failed", quit || g.state == 2)
            .put("p_quit", quit)
        ui.pendingFinal = body
        socket?.broadcast(if (quit) "quit" else "final", JSONObject()
            .put("uid", ui.myUid).put("round", r.round)
            .put("score", g.shown.toInt())
            .put("one_hand", g.oneHand)
            .put("failed", quit || g.state == 2).put("quit", quit))
        scope.launch(Dispatchers.IO) {
            try {
                val j = Backend.submitRaceResult(sp, body)
                withContext(Dispatchers.Main) {
                    ui.pendingFinal = null; ui.finalSubmitted = true
                    applyRoom(parseRaceRoom(j)); broadcastState()
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // poll retries the pending final; a sanity refusal
                // is final and plain, never a raw error
                if (Backend.friendlyError(e) == "Score not accepted") {
                    withContext(Dispatchers.Main) {
                        ui.pendingFinal = null
                        ui.status = "Score not accepted"
                    }
                }
            }
            if (thenExit) {
                // forfeit: final lands first, then the leave flag,
                // only then unmount (scope would cancel the submit)
                runCatching { Backend.leaveRaceRoom(sp, r.code) }
                withContext(Dispatchers.Main) { onExit() }
            }
        }
    }

    fun leaveAndExit() {
        if (ui.leaving) return
        ui.leaving = true
        val code = ui.room?.code
        // "state" makes the opponent refetch and see the left
        // flag (V34); a score-0 "quit" broadcast would clobber
        // a banked final on their winner screen. A mid-race
        // forfeit still broadcasts its real quit in submitFinal.
        broadcastState()
        scope.launch(Dispatchers.IO) {
            if (code != null) runCatching { Backend.leaveRaceRoom(sp, code) }
            withContext(Dispatchers.Main) { onExit() }
        }
    }

    BackHandler(enabled = ui.phase != "racing") {
        // leaving a room always asks first
        if (ui.phase in listOf("lobby", "done")) ui.confirmLeave = true
        else onExit()
    }

    // ---- racing ----
    if (ui.phase == "racing") {
        val r = ui.room
        val launch = ui.launch
        // Entry guards: a bad launch or a start long past is a
        // plain state with Leave, never a crash entering the
        // game. Once entered, the round always stays in game
        // (spectating included).
        // Frozen start instant (see applyRoom): poll clock
        // refinements after entry never move it.
        val startAtWall0 = when {
            r != null && ui.frozenStartServerMs == r.startAtMs &&
                ui.frozenStartAtWallMs > 0 -> ui.frozenStartAtWallMs
            r != null -> r.startAtMs - ui.offsetMs
            else -> 0L
        }
        val startFailed = r != null && r.startAtMs > 0 &&
            ui.startFailedForStartMs == r.startAtMs
        val tooLate = r != null && ui.enteredRound != ui.racingRound &&
            !ui.finalSubmitted && startAtWall0 > 0 &&
            System.currentTimeMillis() - startAtWall0 > 15_000
        // V32: the server countdown is 4.5s (RACE.sql). A start
        // instant far in the future means the clock-offset
        // estimate is garbage; mounting GameScreen then leaves
        // frozen intro tiles counting to a wrong instant (and
        // the start effect sleeping through the real start).
        // Plain recovery card instead, same as too-late.
        val tooEarly = r != null && ui.enteredRound != ui.racingRound &&
            !ui.finalSubmitted && startAtWall0 > 0 &&
            startAtWall0 - System.currentTimeMillis() > 20_000
        // keyed on launch too: a launch landing mid-countdown
        // must still mark entry, or tooLate would unmount the
        // game 15s in
        LaunchedEffect(ui.racingRound, launch) {
            if (raceLaunchUsable(launch) && !tooLate && !tooEarly &&
                !startFailed) {
                ui.enteredRound = ui.racingRound
                CrashLog.breadcrumb(ctx,
                    "race game screen entering: round=${ui.racingRound} " +
                        "startInMs=${startAtWall0 -
                            System.currentTimeMillis()} " +
                        "notes=${launch?.notes?.size}")
            } else if (tooLate || tooEarly) {
                CrashLog.breadcrumb(ctx,
                    "race entry refused: tooLate=$tooLate " +
                        "tooEarly=$tooEarly startAtWall=$startAtWall0")
            }
        }
        Box(Modifier.fillMaxSize()
            .background(if (Mat.light) Mat.Bright else Night)) {
            if (r != null && launch != null && raceLaunchUsable(launch) &&
                r.startAtMs > 0 && !tooLate && !tooEarly && !startFailed &&
                (ui.enteredRound == ui.racingRound ||
                    raceLaunchFilePresent(ctx, launch))) {
                val startAtWall = startAtWall0
                key(ui.racingRound) {
                    GameScreen(launch, off, route, vibOn, true, sp,
                        onResult = { _, _, reached ->
                            if (reached) onPlayed(launch)
                        },
                        onOffset = onOffset,
                        onExit = {
                            // Spectate quit after banking: leave the
                            // room (V34 marks this player left, so
                            // the room is destroyed once the
                            // opponent leaves too); the result
                            // stands. Before that (countdown):
                            // leaving the room as a forfeit.
                            leaveAndExit()
                        },
                        race = RaceHooks(
                            startAtWallMs = startAtWall,
                            opponent = opp,
                            onProgress = { score, combo, state ->
                                runCatching {
                                val now = System.currentTimeMillis()
                                if (state != 0 ||
                                    now - ui.lastProgressAt >= 250) {
                                    ui.lastProgressAt = now
                                    socket?.broadcast("progress", JSONObject()
                                        .put("uid", ui.myUid)
                                        .put("round", r.round)
                                        .put("seq", ++ui.progressSeq)
                                        .put("score", score)
                                        .put("combo", combo)
                                        .put("one_hand",
                                            !sp.getBoolean("two", true))
                                        .put("state", state))
                                }
                                }
                            },
                            onFailed = {
                                // Start/render failed on this phone:
                                // plain recovery card, back to the
                                // room, never an app crash. Polls
                                // for this start_at must not bounce
                                // straight back in (applyRoom gate).
                                CrashLog.breadcrumb(ctx,
                                    "race start failed on this phone")
                                ui.startFailedForStartMs = r.startAtMs
                                ui.status = "Race could not start"
                            },
                            onFinish = { g -> submitFinal(g, quit = false) },
                            onForfeit = { g ->
                                ui.leaving = true
                                submitFinal(g, quit = true, thenExit = true)
                            },
                        ))
                }
                // Claim win: opponent quit or never submitted long
                // after the song must have ended (disconnect).
                val oppHasResult = r.results.any {
                    it.userId == r.opponent?.id
                }
                val claimAt = r.startAtMs +
                    (r.song?.chartDurationMs ?: 0) + 30_000
                val canClaim = ui.finalSubmitted && !oppHasResult &&
                    (r.oppQuit || ui.nowMs + ui.offsetMs > claimAt)
                if (canClaim) {
                    Box(Modifier.fillMaxSize().statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(start = 20.dp, end = 20.dp, bottom = 236.dp),
                        Alignment.BottomCenter) {
                        GameButton("Claim win", Modifier.fillMaxWidth(),
                            iconKind = "trophy") {
                            scope.launch(Dispatchers.IO) {
                                try {
                                    val j = Backend.claimRaceWin(sp, r.code)
                                    withContext(Dispatchers.Main) {
                                        applyRoom(parseRaceRoom(j))
                                        broadcastState()
                                    }
                                } catch (e: Throwable) {
                                    if (e is kotlinx.coroutines.CancellationException) throw e
                                    withContext(Dispatchers.Main) {
                                        ui.status = Backend.friendlyError(e)
                                    }
                                }
                            }
                        }
                    }
                }
                if (ui.status.isNotEmpty()) {
                    Box(Modifier.fillMaxSize().statusBarsPadding()
                        .padding(top = 96.dp), Alignment.TopCenter) {
                        GameChip(ui.status, selected = true) {}
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().padding(24.dp),
                    Arrangement.Center, Alignment.CenterHorizontally) {
                    RacePlainCard("disc", when {
                        startFailed -> "Race could not start"
                        tooLate -> "Race already started"
                        tooEarly -> "Race could not start"
                        launch != null && !raceLaunchUsable(launch) ->
                            "Song doesn't match"
                        else -> "Loading…"
                    })
                    Spacer(Modifier.height(12.dp))
                    if (startFailed || tooLate || tooEarly ||
                        (launch != null && !raceLaunchUsable(launch))) {
                        // Plain recovery: back to the room (the
                        // result/winner still lands there), with
                        // this start_at marked failed so the poll
                        // does not bounce straight back in.
                        GameButton("Back to room", Modifier.fillMaxWidth(),
                            iconKind = "chevL") {
                            if (r != null && r.startAtMs > 0)
                                ui.startFailedForStartMs = r.startAtMs
                            ui.phase = "lobby"
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    GameButton("Leave", Modifier.fillMaxWidth(),
                        color = Mat.PanelHi, textColor = Mat.Cream) {
                        ui.confirmLeave = true
                    }
                }
            }
            if (ui.leaving) {
                Box(Modifier.fillMaxSize().background(
                    (if (Mat.light) Mat.Plum else Color.Black)
                        .copy(alpha = .45f)), Alignment.Center) {
                    GameChip("Leaving…", selected = true) {}
                }
            }
            if (ui.confirmLeave) RaceConfirm(
                "Leave this room?", "", "Leave room",
                onDismiss = { ui.confirmLeave = false }) {
                ui.confirmLeave = false; leaveAndExit()
            }
        }
        return
    }

    // ---- lobby / winner / plain states ----
    AdaptiveBackdrop(accent, accent2) {
        Column(Modifier.fillMaxSize().statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 28.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                GameIconButton("chevL", size = 44.dp) {
                    if (ui.phase in listOf("lobby", "done"))
                        ui.confirmLeave = true
                    else onExit()
                }
                Text("RACE", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold,
                    fontSize = 28.sp, letterSpacing = 3.sp,
                    modifier = Modifier.padding(start = 14.dp).weight(1f))
                ui.room?.let { r ->
                    GameChip(raceCodeText(r.code), selected = true,
                        iconKind = "share") {
                        clipboard.setText(AnnotatedString(r.code))
                        ui.status = "Code copied"
                    }
                }
            }
            Spacer(Modifier.height(14.dp))

            when (ui.phase) {
                "loading" -> RacePlainCard("disc", "Loading…")
                "setup" -> {
                    RacePlainCard("bolt", "Race not set up yet")
                    Spacer(Modifier.height(10.dp))
                    GameButton("Back", Modifier.fillMaxWidth(),
                        color = Mat.PanelHi, textColor = Mat.Cream) { onExit() }
                }
                "offline" -> {
                    RacePlainCard("swap", ui.status.ifBlank { "Offline" })
                    Spacer(Modifier.height(10.dp))
                    GameButton("Retry", Modifier.fillMaxWidth(),
                        iconKind = "swap") { retryTick++ }
                    Spacer(Modifier.height(8.dp))
                    GameButton("Back", Modifier.fillMaxWidth(),
                        color = Mat.PanelHi, textColor = Mat.Cream) { onExit() }
                }
                "expired" -> {
                    // V34: room expired or destroyed after both
                    // players left; the match (if finished) is in
                    // Online > History. Nothing to leave server-side.
                    RacePlainCard("clock", "Room expired")
                    Spacer(Modifier.height(10.dp))
                    GameButton("Back", Modifier.fillMaxWidth(),
                        color = Mat.PanelHi, textColor = Mat.Cream) { onExit() }
                }
                else -> {
                    val r = ui.room
                    if (r == null) {
                        RacePlainCard("disc", "Loading…")
                    } else {
                        // Offline only when BOTH realtime and the
                        // REST poll are failing. A slow/refused
                        // socket while invites/ready still flow
                        // over the poll is not Offline.
                        if (!ui.wsJoined &&
                            ui.nowMs - ui.initAtMs > 4_000 &&
                            ui.nowMs - ui.lastOkMs > 7_000) {
                            RacePlainCard("swap", "Offline")
                            Spacer(Modifier.height(6.dp))
                        }
                        // players
                        GameCard(glow = true) {
                            RacePlayerRow(r.host, "Host",
                                when {
                                    r.hostLeft && !r.meIsHost -> "Host left"
                                    r.meIsHost -> "You · host"
                                    else -> "Host"
                                },
                                if (ui.phase == "lobby") r.hostReady else null)
                            Spacer(Modifier.height(12.dp))
                            RacePlayerRow(r.guest,
                                r.invited?.let { "Waiting for ${it.username}" }
                                    ?: "Waiting for opponent",
                                when {
                                    r.guestLeft && r.meIsHost -> "Left"
                                    r.guest == null && r.invited != null ->
                                        "Invite sent · code ${raceCodeText(r.code)}"
                                    r.guest == null ->
                                        "Share code ${raceCodeText(r.code)}"
                                    !r.meIsHost -> "You"
                                    opp.present -> "Online"
                                    // Presence unknown while realtime
                                    // is down: say nothing rather
                                    // than a false Offline.
                                    ui.wsJoined &&
                                        ui.nowMs - ui.lastOkMs > 7_000 ->
                                        "Offline"
                                    else -> ""
                                },
                                if (ui.phase == "lobby" && r.guest != null)
                                    r.guestReady else null)
                        }

                        if (ui.phase == "done") {
                            val myId = if (r.meIsHost) r.host?.id else r.guest?.id
                            val myRes = r.results.firstOrNull { it.userId == myId }
                            val oppRes = r.results.firstOrNull {
                                it.userId == r.opponent?.id
                            }
                            GameCard(glow = true) {
                                Column(Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    ChunkyIcon("trophy", Mat.Gold, 44.dp)
                                    Text(
                                        when {
                                            r.winnerId == null -> "Draw"
                                            r.winnerId == myId -> "You win"
                                            else -> "${r.opponent?.username ?: "Opponent"} wins"
                                        },
                                        color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold,
                                        fontSize = 34.sp, maxLines = 2,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(top = 8.dp))
                                    r.song?.let { s ->
                                        Text("${s.title} · ${s.artist}",
                                            color = Mat.Cream.copy(alpha = .85f),
                                            fontSize = 13.sp, maxLines = 2,
                                            textAlign = TextAlign.Center)
                                    }
                                }
                                Spacer(Modifier.height(14.dp))
                                Row(Modifier.fillMaxWidth(),
                                    Arrangement.SpaceEvenly) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("YOU", color = Mat.Rose,
                                            fontFamily = Display, fontSize = 11.sp,
                                            letterSpacing = 2.sp)
                                        Text("%,d".format(myRes?.score ?: 0),
                                            color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold,
                                            fontSize = 30.sp)
                                        Text(when {
                                            myRes?.quit == true -> "Quit"
                                            myRes?.failed == true -> "Failed"
                                            myRes != null -> "Finished"
                                            else -> "—"
                                        }, color = Mat.Cream.copy(alpha = .82f),
                                            fontSize = 12.sp)
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text((r.opponent?.username ?: "Opponent")
                                            .uppercase(),
                                            color = Mat.Cream.copy(alpha = .85f),
                                            fontFamily = Display, fontSize = 11.sp,
                                            letterSpacing = 2.sp, maxLines = 1)
                                        Text("%,d".format(oppRes?.score ?: opp.score),
                                            color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold,
                                            fontSize = 30.sp)
                                        Text(when {
                                            oppRes?.quit == true || r.oppQuit -> "Quit"
                                            oppRes?.failed == true -> "Failed"
                                            oppRes != null -> "Finished"
                                            else -> "—"
                                        }, color = Mat.Cream.copy(alpha = .82f),
                                            fontSize = 12.sp)
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            GameButton(
                                if (r.meRematch) "Waiting for opponent…"
                                else "Rematch",
                                Modifier.fillMaxWidth(), iconKind = "bolt",
                                enabled = !r.meRematch && !r.oppLeft &&
                                    ui.busy.isEmpty()) {
                                ui.busy = "Rematch…"; ui.status = ""
                                scope.launch(Dispatchers.IO) {
                                    try {
                                        val j = Backend.rematchRace(sp, r.code)
                                        withContext(Dispatchers.Main) {
                                            applyRoom(parseRaceRoom(j))
                                            broadcastState()
                                        }
                                    } catch (e: Throwable) {
                                        if (e is kotlinx.coroutines.CancellationException) throw e
                                        withContext(Dispatchers.Main) {
                                            ui.status = Backend.friendlyError(e)
                                        }
                                    } finally {
                                        withContext(Dispatchers.Main) { ui.busy = "" }
                                    }
                                }
                            }
                            if (r.oppLeft) Text(
                                "${r.opponent?.username ?: "Opponent"} left",
                                color = Mat.Rose, fontSize = 13.sp,
                                modifier = Modifier.padding(top = 8.dp))
                            else if (r.oppRematch && !r.meRematch) Text(
                                "${r.opponent?.username ?: "Opponent"} wants a rematch",
                                color = Mat.Rose, fontSize = 13.sp,
                                modifier = Modifier.padding(top = 8.dp))
                            if (r.meIsHost && !r.oppLeft) {
                                Spacer(Modifier.height(8.dp))
                                GameButton("Change song", Modifier.fillMaxWidth(),
                                    color = Mat.PanelHi, textColor = Mat.Cream,
                                    iconKind = "disc") { ui.picking = !ui.picking }
                            }
                        }

                        // song
                        val s = r.song
                        if (s != null && !ui.picking) {
                            GameCard {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(46.dp)
                                        .gameSurface(Mat.Burgundy, radius = 23.dp),
                                        Alignment.Center) {
                                        ChunkyIcon("disc", Mat.OnAccent, 28.dp)
                                    }
                                    Column(Modifier.padding(start = 12.dp)
                                        .weight(1f)) {
                                        Text(s.title, color = Mat.Cream,
                                            fontFamily = Display, fontSize = 16.sp,
                                            maxLines = 3)
                                        Text(s.artist,
                                            color = Mat.Cream.copy(alpha = .85f),
                                            fontSize = 13.sp, maxLines = 2)
                                        Text(
                                            "${TIER_NAMES[s.tier.coerceIn(0, 2)]} · " +
                                                "${s.noteCount} notes",
                                            color = Mat.Rose, fontSize = 12.sp,
                                            modifier = Modifier.padding(top = 3.dp))
                                    }
                                }
                                when (ui.songState) {
                                    // preparing shows prominently
                                    // above Ready, not tiny here
                                    "checking", "preparing" -> Unit
                                    "missing" -> {
                                        Text("You don't have this song yet",
                                            color = Mat.Cream.copy(alpha = .9f),
                                            fontSize = 13.sp,
                                            modifier = Modifier.padding(top = 10.dp))
                                        Spacer(Modifier.height(8.dp))
                                        GameButton("Download", Modifier.fillMaxWidth(),
                                            iconKind = "cassette") {
                                            onNeedDownload(s.title, s.artist)
                                        }
                                    }
                                    "mismatch" -> {
                                        Text("Your copy doesn't match",
                                            // deep red on cream (light),
                                            // soft red on dark glass
                                            color = if (Mat.light)
                                                Color(0xFFB3261E)
                                            else Color(0xFFFF8A8A),
                                            fontSize = 13.sp,
                                            modifier = Modifier.padding(top = 10.dp))
                                        Spacer(Modifier.height(8.dp))
                                        GameButton("Download", Modifier.fillMaxWidth(),
                                            iconKind = "cassette") {
                                            onNeedDownload(s.title, s.artist)
                                        }
                                    }
                                    "ready" -> Text("Chart ready",
                                        color = Mat.Rose, fontSize = 13.sp,
                                        modifier = Modifier.padding(top = 10.dp))
                                }
                                if (r.meIsHost && ui.phase == "lobby") {
                                    Spacer(Modifier.height(10.dp))
                                    GameButton("Change song", Modifier.fillMaxWidth(),
                                        color = Mat.PanelHi, textColor = Mat.Cream,
                                        iconKind = "disc") { ui.picking = true }
                                }
                            }
                        }

                        // host song picker
                        if (r.meIsHost && (s == null || ui.picking) &&
                            !r.oppLeft &&
                            ui.phase in listOf("lobby", "done")) {
                            var query by remember { mutableStateOf("") }
                            val files = remember(ui.checkTick, ui.phase) {
                                listSongs(ctx)
                            }
                            Section("Pick a song", "disc")
                            RaceField(query, "Search your songs") { query = it }
                            Spacer(Modifier.height(8.dp))
                            if (files.isEmpty())
                                RacePlainCard("disc", "No songs yet")
                            // V33: no inner verticalScroll — the lobby
                            // column already scrolls, and a vertically
                            // scrollable child measured with infinite
                            // max height crashed the race screen
                            // (IllegalStateException). Plain column;
                            // the outer lobby scroll carries the list.
                            Column {
                                files.forEach { file ->
                                    val (title, artist) = remember(file.name) {
                                        songInfo(ctx, file)
                                    }
                                    if (query.isBlank() ||
                                        title.contains(query, true) ||
                                        artist.contains(query, true)) {
                                        GameCard(Modifier.clickable {
                                            pickSong(file)
                                        }) {
                                            Row(verticalAlignment =
                                                Alignment.CenterVertically) {
                                                val thumb = remember(file.name) {
                                                    loadThumb(ctx, file.name)
                                                }
                                                Box(Modifier.size(48.dp)
                                                    .gameSurface(Color(0xFF160A10),
                                                        radius = 24.dp),
                                                    Alignment.Center) {
                                                    if (thumb != null)
                                                        androidx.compose.foundation.Image(
                                                            thumb, null,
                                                            Modifier.size(42.dp)
                                                                .clip(CircleShape),
                                                            contentScale =
                                                                androidx.compose.ui.layout
                                                                    .ContentScale.Crop)
                                                    else ChunkyIcon("disc",
                                                        Mat.Rose, 30.dp)
                                                }
                                                Column(Modifier
                                                    .padding(start = 12.dp)
                                                    .weight(1f)) {
                                                    Text(title, color = Mat.Cream,
                                                        fontWeight = FontWeight.SemiBold,
                                                        fontSize = 15.sp, maxLines = 2)
                                                    Text(artist,
                                                        color = Mat.Cream
                                                            .copy(alpha = .85f),
                                                        fontSize = 12.sp, maxLines = 2)
                                                }
                                                ChunkyIcon("chevR", Mat.Rose, 22.dp)
                                            }
                                        }
                                    }
                                }
                            }
                            if (ui.picking && s != null) {
                                Spacer(Modifier.height(8.dp))
                                GameButton("Cancel", Modifier.fillMaxWidth(),
                                    color = Mat.PanelHi, textColor = Mat.Cream) {
                                    ui.picking = false
                                }
                            }
                        } else if (!r.meIsHost && s == null &&
                            ui.phase == "lobby") {
                            RacePlainCard("disc", "Host is picking a song…")
                        }

                        if (ui.busy.isNotEmpty() &&
                            !ui.busy.startsWith("Preparing")) Text(ui.busy,
                            color = Mat.Rose, fontSize = 13.sp,
                            modifier = Modifier.padding(top = 10.dp))
                        if (ui.status.isNotEmpty()) Text(ui.status,
                            color = Mat.Rose, fontSize = 13.sp,
                            modifier = Modifier.padding(top = 10.dp))

                        Spacer(Modifier.height(16.dp))
                        if (ui.phase == "lobby" &&
                            (ui.songState == "checking" ||
                                ui.songState == "preparing" ||
                                ui.busy.startsWith("Preparing"))) {
                            GameCard(glow = true) {
                                Column(Modifier.fillMaxWidth(),
                                    horizontalAlignment =
                                        Alignment.CenterHorizontally) {
                                    ChunkyIcon("disc", Mat.Rose, 40.dp)
                                    Text("Preparing song…",
                                        color = Mat.Cream,
                                        fontFamily = Display,
                                        fontSize = 24.sp, maxLines = 1,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(top = 8.dp))
                                    s?.let { song ->
                                        Text(listOf(song.title, song.artist)
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · "),
                                            color = Mat.Cream.copy(alpha = .85f),
                                            fontSize = 13.sp, maxLines = 2,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(top = 4.dp))
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                        if (ui.phase == "lobby") {
                            val canReady = r.guest != null && s != null &&
                                !r.oppLeft &&
                                ui.songState == "ready" &&
                                raceLaunchUsable(ui.launch) &&
                                ui.busy.isEmpty()
                            if (r.meReady) {
                                GameButton("Waiting for opponent…",
                                    Modifier.fillMaxWidth(), iconKind = "clock",
                                    enabled = false) {}
                                Spacer(Modifier.height(8.dp))
                                GameButton("Not ready", Modifier.fillMaxWidth(),
                                    color = Mat.PanelHi, textColor = Mat.Cream) {
                                    setReady(false)
                                }
                            } else {
                                GameButton("Ready", Modifier.fillMaxWidth(),
                                    iconKind = "check", enabled = canReady) {
                                    setReady(true)
                                }
                                val readyHint = when {
                                        r.oppLeft ->
                                            "${r.opponent?.username ?: "Opponent"} left"
                                        r.guest == null -> "Waiting for opponent"
                                        s == null -> "Pick a song first"
                                        ui.songState == "missing" ->
                                            "Download the song first"
                                        ui.songState == "mismatch" ->
                                            "Song doesn't match"
                                        else -> ""
                                    }
                                if (!canReady && readyHint.isNotEmpty()) Text(
                                    readyHint,
                                    color = Mat.Cream.copy(alpha = .82f),
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(top = 8.dp))
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        GameButton(
                            if (ui.phase == "done") "Leave" else "Leave room",
                            Modifier.fillMaxWidth(), color = Mat.PanelHi,
                            textColor = Mat.Cream, iconKind = "x") {
                            ui.confirmLeave = true
                        }
                    }
                }
            }
        }
        if (ui.leaving) {
            Box(Modifier.fillMaxSize().background(
                (if (Mat.light) Mat.Plum else Color.Black).copy(alpha = .45f)),
                Alignment.Center) {
                GameChip("Leaving…", selected = true) {}
            }
        }
        if (ui.confirmLeave) RaceConfirm(
            "Leave this room?",
            if (ui.phase == "done") ""
            else "Your opponent will be left waiting",
            "Leave room",
            onDismiss = { ui.confirmLeave = false }) {
            ui.confirmLeave = false; leaveAndExit()
        }
    }
}
