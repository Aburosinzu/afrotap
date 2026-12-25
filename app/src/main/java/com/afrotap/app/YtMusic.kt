package com.afrotap.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/**
 * V17 Find Songs search + download — AfroTap's own thin Innertube
 * client, zero new dependencies (HttpURLConnection + org.json). No code
 * copied from Metrolist/InnerTune/NewPipe (all GPL-3.0); protocol shapes
 * from research-yt.md, live-tested anonymously 2026-12-23:
 *  - Search: WEB_REMIX on music.youtube.com, songs-only filter, no key.
 *  - Stream: IOS_PRODUCER player returns plain signed AAC URLs (itag 140
 *    ~130kbps, itag 139 ~49kbps), no cipher / n-parameter / PO token.
 *    VISIONOS is the fallback in the ladder. Other clients are PO-token
 *    gated (403 after 1MiB) or SABR-only.
 *  - Download: chunked &range= fetches with per-chunk retry, progress and
 *    cancel, .part file renamed only after byte-count + duration verify.
 *    contentLength is exact, so the confirm shows real MB before audio
 *    data is spent (metered-data rule).
 * Client constants live in YtConst so a rotation fix is a small diff.
 * This cannot ship on Play Store; a Play fork strips this file + its UI.
 */
private object YtConst {
    const val WEB_REMIX_VERSION = "1.20261213.16.00"
    const val SONGS_PARAMS = "EgWKAQIIAWoKEAkQBRAKEAMQBA=="
    const val IOS_PRODUCER_VERSION = "0.147.945"
    const val VISIONOS_VERSION = "1.02"
    const val CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
}

class YtSong(
    val videoId: String, val title: String, val artist: String,
    val album: String, val durationText: String, val durationSec: Int,
    val coverUrl: String,
    /** Search-row type as YouTube Music labels it: "Song",
     *  "Video", or "" when the row carries none. V30 keeps it —
     *  it is how an official video is told from an album track. */
    val kind: String = "",
)

class YtFormat(val itag: Int, val url: String, val bytes: Long, val bitrate: Int)
class YtStream(val song: YtSong, val formats: List<YtFormat>, val lengthSec: Int, val client: String)

class YtException(message: String) : Exception(message)

private var ytVisitorData: String? = null

private fun ytPost(url: String, body: JSONObject, headers: Map<String, String>): JSONObject {
    val conn = URL(url).openConnection() as HttpURLConnection
    try {
        conn.requestMethod = "POST"
        conn.connectTimeout = 8000; conn.readTimeout = 15000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        for ((k, v) in headers) conn.setRequestProperty(k, v)
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.let { input ->
            val raw = if (conn.contentEncoding?.contains("gzip", true) == true)
                GZIPInputStream(input) else input
            raw.use { it.readBytes().toString(Charsets.UTF_8) }
        }.orEmpty()
        if (code !in 200..299) throw YtException("Offline")
        return try { JSONObject(text) } catch (e: Exception) {
            throw YtException("Offline")
        }
    } catch (e: YtException) {
        throw e
    } catch (e: Exception) {
        throw YtException("Offline")
    } finally {
        conn.disconnect()
    }
}

private fun runsText(obj: JSONObject?): String {
    val runs = obj?.optJSONArray("runs") ?: return obj?.optString("simpleText").orEmpty()
    val sb = StringBuilder()
    for (i in 0 until runs.length()) sb.append(runs.optJSONObject(i)?.optString("text").orEmpty())
    return sb.toString()
}

private fun parseDuration(text: String): Int {
    val parts = text.trim().split(":").mapNotNull { it.toIntOrNull() }
    return when (parts.size) {
        2 -> parts[0] * 60 + parts[1]
        3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
        else -> 0
    }
}

private fun parseYtSong(r: JSONObject): YtSong? {
    val cols = r.optJSONArray("flexColumns") ?: return null
    if (cols.length() < 1) return null
    val titleObj = cols.optJSONObject(0)
        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
    val title = runsText(titleObj).trim()
    if (title.isEmpty()) return null
    var videoId = r.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
    if (videoId.isEmpty()) {
        val runs = titleObj?.optJSONArray("runs")
        if (runs != null) for (i in 0 until runs.length()) {
            val ep = runs.optJSONObject(i)?.optJSONObject("navigationEndpoint")
                ?.optJSONObject("watchEndpoint")
            if (ep != null) { videoId = ep.optString("videoId"); break }
        }
    }
    if (videoId.isEmpty()) {
        videoId = r.optJSONObject("overlay")
            ?.optJSONObject("musicItemThumbnailOverlayRenderer")
            ?.optJSONObject("content")?.optJSONObject("musicPlayButtonRenderer")
            ?.optJSONObject("playNavigationEndpoint")?.optJSONObject("watchEndpoint")
            ?.optString("videoId").orEmpty()
    }
    if (videoId.isEmpty()) return null
    var artist = ""; var album = ""; var durationText = ""; var kind = ""
    if (cols.length() >= 2) {
        val sub = runsText(
            cols.optJSONObject(1)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")).trim()
        val parts = sub.split("•").map { it.trim() }.filter { it.isNotEmpty() }
        // V30: keep the row type instead of discarding it, and
        // never let a view count pose as an album (video rows
        // carry "1.2M views" where song rows carry the album).
        kind = parts.firstOrNull {
            it.equals("Song", true) || it.equals("Video", true)
        }?.replaceFirstChar { it.uppercase() }.orEmpty()
        val rest = parts.filterNot {
            it.equals("Song", true) || it.equals("Video", true) || it.equals("Album", true)
        }
        if (rest.isNotEmpty()) artist = rest[0]
        for (part in rest.drop(1)) {
            when {
                Regex("""^\d+:\d{2}(:\d{2})?$""").matches(part) ->
                    durationText = part
                Regex("""(?i)^[\d.,]+\s*[kmb]?\s+views?$""").matches(part) ->
                    if (kind.isEmpty()) kind = "Video"
                album.isEmpty() -> album = part
            }
        }
    }
    var cover = ""
    val thumbs = r.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")
        ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
    if (thumbs != null && thumbs.length() > 0)
        cover = thumbs.optJSONObject(thumbs.length() - 1)?.optString("url").orEmpty()
    return YtSong(videoId, title, artist, album, durationText, parseDuration(durationText), cover, kind)
}

private fun collectRenderers(node: Any?, out: MutableList<JSONObject>) {
    when (node) {
        is JSONObject -> {
            node.optJSONObject("musicResponsiveListItemRenderer")?.let { out.add(it) }
            val keys = node.keys()
            while (keys.hasNext()) collectRenderers(node.opt(keys.next()), out)
        }
        is JSONArray -> for (i in 0 until node.length()) collectRenderers(node.opt(i), out)
    }
}


// ---- V29/V30 official-song filter --------------------------------
// Discover / Find Songs sometimes landed on a live performance,
// a mixtape/DJ mix, an official video or other non-song upload.
// Every result is scored from what the search row itself carries
// (title / artist / album / duration / Song-vs-Video type):
// official audio, "- Topic" channels and album tracks score up;
// live / remix / cover / sped-up / slowed / karaoke /
// instrumental / reaction / tutorial / loop / mix / radio /
// compilation / video uploads score down hard, each with a
// plain label.
//
// How the score is used, by surface (V30, stricter):
//  - Explicit search (the player typed it): variants stay,
//    re-ranked official-first (relevance kept inside each tier)
//    and labelled at the back, so an exact search for a live or
//    remix version still finds it — and a query that itself asks
//    for a variant ("... live", "... remix") does not penalise
//    that variant. The one hard removal everywhere: over
//    10 minutes never shows, searches, picks or downloads.
//  - Recommendations (Find Songs rows, Discover, Popular,
//    auto-pick into the download confirm): variants are hidden
//    ENTIRELY — labels are not enough — and only official
//    album / Topic / official-audio tracks qualify
//    (ytRecommendable). If only a live/cover/video version
//    matches an exact title, nothing auto-picks; the labelled
//    explicit list stays for the player to choose from.
// Download stays best-quality with the exact-size confirm; no
// autoplay anywhere (unchanged).

/** V30 hard cap for Find Songs / Discover: 10 minutes. */
private const val YT_MAX_SEC = 10 * 60

private class YtOfficial(
    val score: Int,
    /** Plain label for a variant row ("Live", "Remix", ...). */
    val label: String?,
    /** Live/remix/cover/... — never auto-picked or recommended. */
    val hard: Boolean,
)

private fun ytNormText(t: String): String =
    t.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

/** (pattern on normalised title, plain label, penalty).
 *  Penalty >= 45 = hard variant (hidden from recommendations);
 *  below that is a mild variant (explicit search: labelled at
 *  the back; recommendations: still hidden — official album /
 *  Topic tracks only). */
private val YT_VARIANTS: List<Triple<Regex, String, Int>> = listOf(
    // live performance — patterns need a live context so songs
    // merely titled with the word ("Live Your Life") survive
    Triple(Regex("""\blive (at|from|in|on|version|performance|session|recording|concert|show|acoustic)\b| live $|\bperformed live\b|\bunplugged\b|\bconcert\b|\btiny desk\b|\blive lounge\b|\bstudio session\b|\bjam session\b"""), "Live", 65),
    Triple(Regex("""\b(remix|remixed|refix|bootleg|mashup|megamix)\b|\b(club|dj|dance|amapiano|afrobeats) edit\b"""), "Remix", 60),
    Triple(Regex("""\bcover (version|by|song)\b|\btribute\b|\bai cover\b"""), "Cover", 60),
    Triple(Regex("""\bkaraoke\b|\bbacking track\b|\bminus one\b"""), "Karaoke", 65),
    Triple(Regex("""\binstrumental\b|\btype beat\b|\bfree beat\b"""), "Instrumental", 60),
    Triple(Regex("""\bsped up\b|\bnightcore\b|\bchipmunk\b"""), "Sped up", 60),
    Triple(Regex("""\bslowed\b|\bslow reverb\b|\breverb\b"""), "Slowed", 60),
    Triple(Regex("""\b8d audio\b|\bbass boosted\b"""), "Boosted", 55),
    Triple(Regex("""\breaction\b|\breacts\b|\bfirst listen\b|\bfirst time hearing\b"""), "Reaction", 75),
    Triple(Regex("""\btutorial\b|\bhow to (play|sing)\b|\bguitar lesson\b|\bpiano lesson\b|\bchords\b.*\blesson\b"""), "Tutorial", 75),
    Triple(Regex("""\binterview\b|\bpodcast\b|\bbehind the scenes\b|\bmaking of\b|\bteaser\b|\btrailer\b|\bsnippet\b|\bsong review\b|\blyrics explained\b|\bmeaning of\b.*\blyrics\b"""), "Not a song", 70),
    Triple(Regex("""\b(1|one|2|3|10) hours?\b|\bhour loop\b|\blooped\b| loop $|\bloop version\b"""), "Loop", 60),
    Triple(Regex("""\bextended (version|mix)\b"""), "Extended", 55),
    // V30 mixes / radio / compilations: the rows that topped
    // genre searches. "Mix" needs a mix context or title-end so
    // a song merely containing the word survives explicit search
    // ranking (recommendations still require album/Topic proof).
    Triple(Regex("""\bmixtape\b|\bdj mix\b|\bnon ?stop\b|\bcontinuous mix\b|\b(party|workout|afrobeats?|amapiano|gospel|reggae|dancehall|hip hop|rnb|throwback|old school|naija|nigerian|best|top|hot|new|202\d|20\d\d) mix\b|\bmix (202\d|20\d\d|vol|volume|tape)\b| mix $"""), "Mix", 70),
    Triple(Regex("""\bradio (mix|show|edit|version)\b|\b(mix|hits|songs) radio\b| radio $"""), "Radio", 65),
    Triple(Regex("""\bfull album\b|\balbum stream\b|\bcompilation\b|\bgreatest hits\b|\bbest of (202\d|20\d\d|the)\b|\btop (hits|songs|100|50|20)\b|\bhits of (202\d|20\d\d)\b|\bplaylist\b|\bmedley\b|\bringtone\b"""), "Not a song", 65),
    // official / lyric / music video: a video cut, not the
    // album track — labelled in explicit search, hidden from
    // recommendations entirely
    Triple(Regex("""\bofficial (music )?video\b|\bmusic video\b|\blyric(s)? video\b|\bofficial visuali[sz]er\b| video $"""), "Video", 55),
    // mild variants: real songs, just not the album cut
    Triple(Regex("""\bacoustic (version|session)\b| acoustic $"""), "Acoustic", 28),
    Triple(Regex(""" (intro|interlude|skit) $"""), "Interlude", 30),
)

/** Score one search result. [query] is the player's own words:
 *  a variant they explicitly asked for is not penalised. */
private fun ytOfficial(song: YtSong, query: String = ""): YtOfficial {
    val title = " " + ytNormText(song.title) + " "
    val artist = ytNormText(song.artist)
    val q = " " + ytNormText(query) + " "
    var score = 0
    var label: String? = null
    var worst = 0
    for ((pattern, name, penalty) in YT_VARIANTS) {
        if (!pattern.containsMatchIn(title)) continue
        // asked for it by name ("song live", "song remix") — keep
        val asked = q.contains(" " + name.lowercase() + " ") ||
            (name == "Sped up" && q.contains(" sped ")) ||
            (name == "Mix" && (q.contains(" mixtape ") ||
                q.contains(" dj mix "))) ||
            (name == "Not a song" && (q.contains(" interview ") ||
                q.contains(" podcast ") || q.contains(" teaser ") ||
                q.contains(" trailer ") || q.contains(" playlist ") ||
                q.contains(" compilation ")))
        if (asked) continue
        score -= penalty
        if (penalty > worst) { worst = penalty; label = name }
    }
    // "(Cover)" / "- Cover" in the ORIGINAL title — normalised
    // text cannot tell that from a song named "Under Cover"
    if (Regex("""(?i)[(\[-]\s*cover\s*\)?\s*$""").containsMatchIn(song.title) &&
        !q.contains(" cover ")) {
        score -= 60
        if (worst < 60) { worst = 60; label = "Cover" }
    }
    // artist-channel signals: Topic = official audio upload.
    // VEVO is an official VIDEO channel (labelled, never
    // recommended). Karaoke/tribute/cover acts and mix/radio/
    // playlist channels are not artists at all. A real DJ artist
    // (DJ Spinall, DJ Neptune) is untouched — only channel-style
    // names ("Afrobeats Mix", "Naija Radio") are caught.
    if (artist.endsWith(" topic") || song.artist.endsWith("- Topic", true))
        score += 38
    if (artist.contains("vevo")) {
        score -= 20
        if (label == null) label = "Video"
        if (worst < 55) worst = 55
    }
    if (artist.contains("karaoke") || artist.contains("tribute") ||
        artist.contains("cover")) {
        score -= 45
        if (label == null) label = "Cover"
        if (worst < 45) worst = 45
    }
    if (Regex("""\b(mix|mixtape|radio|playlist|compilation|lyrics)\b""")
            .containsMatchIn(artist) &&
        !artist.endsWith(" topic") && artist != "little mix") {
        score -= 65
        if (label == null) label = "Not a song"
        if (worst < 65) worst = 65
    }
    // Row type: a Video row is a video cut however clean its
    // title looks; a Song row with an album is an album track.
    if (song.kind.equals("Video", true)) {
        score -= 30
        if (label == null) label = "Video"
        if (worst < 55) worst = 55
    }
    if (song.album.isNotBlank() && !song.kind.equals("Video", true))
        score += 16 // album track
    if (title.contains(" official audio ")) score += 28
    if (title.contains(" remaster")) score += 6
    if (artist.isBlank()) score -= 12
    // duration shape: a normal song length scores up, snippet
    // lengths down (over 10 minutes is filtered before scoring
    // ever matters — see ytSearch)
    when {
        song.durationSec in 90..YT_MAX_SEC -> score += 6
        song.durationSec in 1..59 -> score -= 22
    }
    val hard = worst >= 45 || score <= -35
    return YtOfficial(score, label, hard)
}

/**
 * V30 recommendation gate: official album / Topic / official-
 * audio tracks only. A result qualifies only with positive
 * proof — an album on a Song row, a "- Topic" channel, or
 * "official audio" in the title — plus no variant label of any
 * kind and a known duration inside 1..10 minutes. Everything
 * else (mixtape, DJ mix, official video, remix, live, cover,
 * radio, not-a-song, unproven upload) is hidden entirely from
 * recommendations; explicit search still shows it labelled.
 */
private fun ytRecommendable(song: YtSong): Boolean {
    if (song.durationSec !in 60..YT_MAX_SEC) return false
    if (song.kind.equals("Video", true)) return false
    val o = ytOfficial(song)
    if (o.hard || o.label != null) return false
    val artist = ytNormText(song.artist)
    if (artist.isBlank()) return false
    val topic = artist.endsWith(" topic") ||
        song.artist.endsWith("- Topic", true)
    val albumTrack = song.album.isNotBlank() &&
        !Regex("""(?i)^[\d.,]+\s*[kmb]?\s+views?$""").matches(song.album.trim())
    val officialAudio = (" " + ytNormText(song.title) + " ")
        .contains(" official audio ")
    return topic || albumTrack || officialAudio
}

/** Does this row belong to [artist] (first-artist match, a
 *  "- Topic" channel, or a feature credit naming them)? Used to
 *  keep a similar-artists seed out of its own results. */
private fun ytArtistMatches(song: YtSong, artist: String): Boolean {
    val want = SongIdentity.artistKey(artist)
    if (want.isEmpty()) return false
    if (SongIdentity.artistKey(song.artist) == want) return true
    val title = " " + ytNormText(song.title) + " "
    return title.contains(" feat $want ") ||
        title.contains(" ft $want ") ||
        title.contains(" featuring $want ")
}

/** Plain variant label for a result row / confirm, or null for
 *  an ordinary official-looking song. */
private fun ytVariantLabel(song: YtSong): String? =
    ytOfficial(song).label

/** Official-first re-rank for explicit search: hard variants
 *  last, mild variants after official, relevance (original
 *  order) kept inside each tier, Topic/album bonus breaks ties
 *  within a tier. Variants stay, labelled — only the 10-minute
 *  cap removes rows (in ytSearch). */
private fun ytRanked(songs: List<YtSong>, query: String): List<YtSong> =
    songs.withIndex().sortedWith(
        compareBy<IndexedValue<YtSong>> { (_, song) ->
            val o = ytOfficial(song, query)
            when { o.hard -> 2; o.label != null -> 1; else -> 0 }
        }.thenByDescending { (_, song) ->
            ytOfficial(song, query).score / 20
        }.thenBy { it.index }
    ).map { it.value }

/** Find Songs search. Blocking — call off the main thread. */
fun ytSearch(query: String): List<YtSong> {
    val body = JSONObject().apply {
        put("context", JSONObject().put("client", JSONObject().apply {
            put("clientName", "WEB_REMIX"); put("clientVersion", YtConst.WEB_REMIX_VERSION)
            put("hl", "en"); put("gl", "NG")
        }))
        put("query", query)
        put("params", YtConst.SONGS_PARAMS)
    }
    val resp = ytPost(
        "https://music.youtube.com/youtubei/v1/search?prettyPrint=false", body,
        mapOf(
            "X-YouTube-Client-Name" to "67",
            "X-YouTube-Client-Version" to YtConst.WEB_REMIX_VERSION,
            "Origin" to "https://music.youtube.com",
            "Referer" to "https://music.youtube.com/",
            "User-Agent" to YtConst.CHROME_UA,
        ))
    resp.optJSONObject("responseContext")?.optString("visitorData")?.takeIf { it.isNotEmpty() }?.let {
        ytVisitorData = try { URLDecoder.decode(it, "UTF-8") } catch (e: Exception) { it }
    }
    val renderers = ArrayList<JSONObject>()
    collectRenderers(resp, renderers)
    val seen = HashSet<String>()
    val found = renderers.mapNotNull { parseYtSong(it) }
        .filter { seen.add(it.videoId) }
        // V30 hard cap: over 10 minutes never shows anywhere —
        // explicit search, recommendations and Discover alike.
        .filter { it.durationSec <= YT_MAX_SEC }
    // Official songs first, variants labelled at the back —
    // explicit search keeps every in-cap result (see ytOfficial).
    return ytRanked(found, query)
}

private fun ytPlayerBody(song: YtSong, clientName: String, clientVersion: String, extra: JSONObject.() -> Unit): JSONObject =
    JSONObject().apply {
        put("context", JSONObject().put("client", JSONObject().apply {
            put("clientName", clientName); put("clientVersion", clientVersion)
            put("hl", "en"); put("gl", "NG")
            ytVisitorData?.let { put("visitorData", it) }
            extra()
        }))
        put("videoId", song.videoId)
        put("playbackContext", JSONObject().put("contentPlaybackContext",
            JSONObject().put("html5Preference", "HTML5_PREF_WANTS")))
        put("contentCheckOk", true); put("racyCheckOk", true)
    }

private fun ytResolveWith(song: YtSong, client: String): YtStream {
    val (body, headers) = when (client) {
        "visionos" -> ytPlayerBody(song, "VISIONOS", YtConst.VISIONOS_VERSION) {
            put("deviceMake", "Apple"); put("deviceModel", "RealityDevice17,1")
            put("osName", "visionOS"); put("osVersion", "2.3.23O471")
        } to mapOf(
            "X-YouTube-Client-Name" to "101",
            "X-YouTube-Client-Version" to YtConst.VISIONOS_VERSION,
            "User-Agent" to "com.google.visionos.youtube/${YtConst.VISIONOS_VERSION} (RealityDevice17,1; U; CPU visionOS 2_3 like Mac OS X;)",
            "Origin" to "https://www.youtube.com",
        )
        "android_vr" -> ytPlayerBody(song, "ANDROID_VR", "1.65.10") {
            put("deviceMake", "Oculus"); put("deviceModel", "Quest 3")
            put("osName", "Android"); put("osVersion", "12L"); put("androidSdkVersion", 32)
        } to mapOf(
            "X-YouTube-Client-Name" to "28",
            "X-YouTube-Client-Version" to "1.65.10",
            "User-Agent" to "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; Quest 3) gzip",
            "Origin" to "https://www.youtube.com",
        )
        "ios" -> ytPlayerBody(song, "IOS", "20.03.02") {
            put("deviceMake", "Apple"); put("deviceModel", "iPhone16,2")
            put("osName", "iPhone"); put("osVersion", "18.3.2.22D82")
        } to mapOf(
            "X-YouTube-Client-Name" to "5",
            "X-YouTube-Client-Version" to "20.03.02",
            "User-Agent" to "com.google.ios.youtube/20.03.02 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            "Origin" to "https://www.youtube.com",
        )
        "tv" -> ytPlayerBody(song, "TVHTML5", "7.20240724.13.00") {
        } to mapOf(
            "X-YouTube-Client-Name" to "7",
            "X-YouTube-Client-Version" to "7.20240724.13.00",
            "User-Agent" to "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/6.0 TV Safari/538.1",
            "Origin" to "https://www.youtube.com",
        )
        else -> ytPlayerBody(song, "IOS_PRODUCER", YtConst.IOS_PRODUCER_VERSION) {
            put("deviceMake", "Apple"); put("deviceModel", "iPhone16,2")
            put("osName", "iPhone"); put("osVersion", "18.3.2.22D82")
        } to mapOf(
            "X-YouTube-Client-Name" to "92",
            "X-YouTube-Client-Version" to YtConst.IOS_PRODUCER_VERSION,
            "User-Agent" to "com.google.ios.youtubeproducer/${YtConst.IOS_PRODUCER_VERSION} (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            "Origin" to "https://www.youtube.com",
        )
    }
    val allHeaders = headers + (ytVisitorData?.let { mapOf("X-Goog-Visitor-Id" to it) } ?: emptyMap())
    val resp = ytPost("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body, allHeaders)
    val status = resp.optJSONObject("playabilityStatus")
    val state = status?.optString("status").orEmpty()
    if (state != "OK") {
        throw YtException(when {
            state == "LOGIN_REQUIRED" -> "Offline"
            else -> "Not available"
        })
    }
    val formats = ArrayList<YtFormat>()
    val adaptive = resp.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")
    if (adaptive != null) for (i in 0 until adaptive.length()) {
        val f = adaptive.optJSONObject(i) ?: continue
        val itag = f.optInt("itag", -1)
        if (itag != 140 && itag != 139) continue
        val url = f.optString("url")
        val bytes = f.optString("contentLength").toLongOrNull() ?: f.optLong("contentLength", 0L)
        if (url.isEmpty() || bytes <= 0) continue
        formats.add(YtFormat(itag, url, bytes, f.optInt("averageBitrate", 0)))
    }
    if (formats.isEmpty())
        throw YtException("Not available")
    val lengthSec = resp.optJSONObject("videoDetails")?.optString("lengthSeconds")
        ?.toIntOrNull() ?: song.durationSec
    return YtStream(song, formats.sortedByDescending { it.itag }, lengthSec, client)
}

/** V18 client ladder: bot checks are per-client/per-connection, so rotate
 *  through every known no-PO-token client, then a second round with fresh
 *  visitorData, before ever showing the sign-in error. */
val YT_LADDER = listOf("ios_producer", "android_vr", "visionos", "ios", "tv")

/** Resolve stream formats (exact sizes) via the client ladder. Blocking. */
fun ytResolve(song: YtSong): YtStream {
    var lastError: YtException? = null
    for (round in 0..1) {
        for (client in YT_LADDER) {
            try {
                return ytResolveWith(song, client)
            } catch (e: YtException) {
                lastError = e
            }
        }
        if (round == 0) {
            // fresh visitorData often clears a bot check; brief backoff too
            ytVisitorData = null
            try { ytSearch(song.title + " " + song.artist) } catch (e: Exception) {}
            Thread.sleep(800)
        }
    }
    throw lastError ?: YtException("Offline")
}

private fun ytSanitize(name: String): String = sanitiseSongFileName(name)

/** Same title + artist already in the library (e.g. imported from phone)? */
fun ytExistingByTitleArtist(ctx: Context, sp: SharedPreferences, title: String, artist: String): File? {
    val t = title.trim().lowercase(); val a = artist.trim().lowercase()
    if (t.isEmpty()) return null
    return listSongs(ctx).firstOrNull { f ->
        val (ft, fa) = runCatching { songInfo(ctx, f) }.getOrDefault("" to "")
        ft.trim().lowercase() == t && (a.isEmpty() || fa.trim().lowercase() == a)
    }
}

/** Existing library file for this videoId, if already downloaded. */
fun ytExistingFile(ctx: Context, sp: SharedPreferences, videoId: String): File? {
    val name = sp.getString("yt_video_$videoId", null) ?: return null
    val f = File(songDir(ctx), name)
    return if (f.exists()) f else null
}

/**
 * Chunked range download with per-chunk retry and resume from a matching
 * .part. If a chunk 403s (the PO-token wall), the next ladder client is
 * resolved and the download restarts — never marked done on first chunk.
 * Blocking; [onProgress] is called with bytes done / total.
 */
fun ytDownload(
    ctx: Context, sp: SharedPreferences, stream: YtStream, format: YtFormat,
    cancel: AtomicBoolean, onProgress: (Long, Long) -> Unit,
): File {
    var currentStream = stream
    var currentFormat = format
    var ladderTried = mutableSetOf(stream.client)
    while (true) {
        try {
            return ytDownloadOnce(ctx, sp, currentStream, currentFormat, cancel, onProgress)
        } catch (e: YtBlockedException) {
            val next = YT_LADDER.firstOrNull { it !in ladderTried }
                ?: throw YtException("Offline")
            ladderTried.add(next)
            currentStream = ytResolveWith(stream.song, next)
            currentFormat = currentStream.formats.firstOrNull { it.itag == format.itag }
                ?: currentStream.formats.first()
        }
    }
}

private class YtBlockedException : Exception()

private fun ytDownloadOnce(
    ctx: Context, sp: SharedPreferences, stream: YtStream, format: YtFormat,
    cancel: AtomicBoolean, onProgress: (Long, Long) -> Unit,
): File {
    val song = stream.song
    // V24 limits + storage, refused plainly before any bytes are spent
    if (format.bytes > MAX_FILE_BYTES) throw YtException("File too large — over 150 MB")
    if (stream.lengthSec > YT_MAX_SEC || song.durationSec > YT_MAX_SEC)
        throw YtException("Song too long — over 10 minutes")
    try {
        ensureFreeSpace(songDir(ctx), format.bytes)
    } catch (e: SongRejected) {
        throw YtException(e.message ?: "Not enough storage")
    }
    val baseName = ytSanitize(
        if (song.artist.isNotBlank()) "${song.title} - ${song.artist}" else song.title)
        .ifEmpty { "song" }
    var fileName = "$baseName.m4a"
    var suffix = 2
    while (File(songDir(ctx), fileName).exists() &&
        sp.getString("yt_$fileName", null) != song.videoId) {
        fileName = "$baseName (${suffix++}).m4a"
    }
    val part = File(songDir(ctx), "$fileName.part")
    // resume only a .part that matches this video/format/total
    val partMeta = sp.getString("yt_part", null)?.split("|")
    var done = 0L
    if (part.exists() && partMeta != null && partMeta.size >= 3 &&
        partMeta[0] == song.videoId && partMeta[1] == format.itag.toString() &&
        partMeta[2] == format.bytes.toString() && part.length() in 1 until format.bytes) {
        done = part.length()
    } else if (part.exists()) {
        part.delete()
    }
    sp.edit().putString("yt_part", "${song.videoId}|${format.itag}|${format.bytes}").apply()
    val chunkSize = 1024L * 1024L
    RandomAccessFile(part, "rw").use { raf ->
        raf.seek(done)
        onProgress(done, format.bytes)
        while (done < format.bytes) {
            if (cancel.get()) { part.delete(); sp.edit().remove("yt_part").apply(); throw YtException("Cancelled") }
            val end = minOf(done + chunkSize, format.bytes) - 1
            var attempt = 0
            var written = 0L
            while (true) {
                if (cancel.get()) { part.delete(); sp.edit().remove("yt_part").apply(); throw YtException("Cancelled") }
                try {
                    val sep = if (format.url.contains("?")) "&" else "?"
                    val conn = URL("${format.url}${sep}range=$done-$end")
                        .openConnection() as HttpURLConnection
                    conn.connectTimeout = 8000; conn.readTimeout = 30000
                    conn.instanceFollowRedirects = true
                    val code = conn.responseCode
                    if (code == 403 || code == 401) { conn.disconnect(); throw YtBlockedException() }
                    if (code !in 200..299) { conn.disconnect(); throw java.io.IOException("HTTP $code") }
                    raf.seek(done)
                    written = 0L
                    conn.inputStream.use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancel.get()) { part.delete(); sp.edit().remove("yt_part").apply(); throw YtException("Cancelled") }
                            val n = input.read(buf)
                            if (n < 0) break
                            raf.write(buf, 0, n); written += n
                            onProgress(done + written, format.bytes)
                        }
                    }
                    conn.disconnect()
                    if (written != end - done + 1) throw java.io.IOException("short chunk")
                    break
                } catch (e: YtBlockedException) {
                    throw e
                } catch (e: YtException) {
                    throw e
                } catch (e: Exception) {
                    attempt++
                    if (attempt >= 3)
                        throw YtException("Offline")
                    Thread.sleep(600L * attempt)
                }
            }
            done += written
            onProgress(done, format.bytes)
        }
    }
    if (part.length() != format.bytes)
        throw YtException("Offline")
    // verify the file opens and its duration matches before it joins the library
    val retriever = MediaMetadataRetriever()
    val durSec = try {
        retriever.setDataSource(part.absolutePath)
        (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L) / 1000.0
    } catch (e: Exception) { 0.0 } finally { try { retriever.release() } catch (e: Exception) {} }
    if (durSec <= 0 || (stream.lengthSec > 0 &&
            kotlin.math.abs(durSec - stream.lengthSec) > maxOf(4.0, stream.lengthSec * .03))) {
        part.delete(); sp.edit().remove("yt_part").apply()
        throw YtException("Download failed")
    }
    // V24: same gate as import (size / readable / 15 min), then dedupe by
    // content hash — one copy of a song, however it arrived
    try {
        validateSongFile(part)
    } catch (e: SongRejected) {
        part.delete(); sp.edit().remove("yt_part").apply()
        throw YtException(e.message ?: "Download failed")
    }
    val hash = sha256Of(part)
    findDuplicate(ctx, sp, part, hash)?.let { existing ->
        part.delete()
        sp.edit()
            .putString("yt_${existing.name}", song.videoId)
            .putString("yt_video_${song.videoId}", existing.name)
            .putString("hash_${existing.name}", hash)
            .remove("yt_part")
            .apply()
        return existing
    }
    val dest = File(songDir(ctx), fileName)
    atomicMove(part, dest)
    sp.edit()
        .putString("info_$fileName", "${song.title}|${song.artist}")
        .putString("yt_$fileName", song.videoId)
        .putString("yt_video_${song.videoId}", fileName)
        .putString("hash_$fileName", hash)
        .remove("yt_part")
        .apply()
    ytSaveCover(ctx, sp, song, fileName)
    return dest
}

/** Cover through the existing thumbFile path + theme derivation. */
private fun ytSaveCover(ctx: Context, sp: SharedPreferences, song: YtSong, fileName: String) {
    if (song.coverUrl.isEmpty()) return
    try {
        val url = song.coverUrl.replace(Regex("""=w\d+-h\d+[^/]*$"""), "=w226-h226-l90-rj")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 6000; conn.readTimeout = 10000
        if (conn.responseCode !in 200..299) { conn.disconnect(); return }
        val bytes = conn.inputStream.use { it.readBytes() }
        conn.disconnect()
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
        val s = minOf(bmp.width, bmp.height)
        val sq = Bitmap.createBitmap(bmp, (bmp.width - s) / 2, (bmp.height - s) / 2, s, s)
        writeAtomically(thumbFile(ctx, fileName)) {
            Bitmap.createScaledBitmap(sq, 160, 160, true).compress(Bitmap.CompressFormat.JPEG, 85, it)
        }
        val small = Bitmap.createScaledBitmap(bmp, 96, 96, true)
        val px = IntArray(96 * 96); small.getPixels(px, 0, 96, 0, 0, 96, 96)
        val th = themeFrom(px)
        sp.edit().putString("theme6_$fileName",
            if (th == null) "none"
            else "${th.lanes[0]},${th.lanes[1]},${th.lanes[2]},${th.accent},${th.bg},${th.floor}" +
                th.stages.joinToString("") { ",$it" }).apply()
    } catch (e: Exception) { /* cover is optional; song still lands */ }
}

/**
 * V43: a Find Songs download carries no embedded art; its cover
 * lived only in covers/ + theme6_, which old version purges
 * deleted. Restore from the yt_covers disk cache or refetch the
 * standard thumbnail via the surviving yt_<file> mapping.
 * Blocking — call off the main thread. True when restored.
 */
fun restoreDownloadedCover(ctx: Context, fileName: String): Boolean {
    val sp = ctx.getSharedPreferences("afrotap", 0)
    val videoId = sp.getString("yt_$fileName", null) ?: return false
    val bmp = ytLoadCover(ctx,
        YtSong(videoId, "", "", "", "", 0, "")) ?: return false
    return try {
        writeAtomically(thumbFile(ctx, fileName)) {
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        val small = Bitmap.createScaledBitmap(bmp, 96, 96, true)
        val px = IntArray(96 * 96); small.getPixels(px, 0, 96, 0, 0, 96, 96)
        val th = themeFrom(px)
        sp.edit().putString("theme6_$fileName",
            if (th == null) "none"
            else "${th.lanes[0]},${th.lanes[1]},${th.lanes[2]},${th.accent},${th.bg},${th.floor}" +
                th.stages.joinToString("") { ",$it" }).apply()
        true
    } catch (e: Exception) { false }
}

private fun ytCoverBitmap(url: String): Bitmap? = try {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 5000; conn.readTimeout = 8000
    if (conn.responseCode !in 200..299) { conn.disconnect(); null }
    else conn.inputStream.use { BitmapFactory.decodeStream(it) }.also { conn.disconnect() }
} catch (e: Exception) { null }

private fun fmtMb(bytes: Long) = "%.1f MB".format(bytes / 1048576.0)

// ---- V26/V31 recommendations on entry ---------------------------------
// V31: an empty query opens straight onto ~30 clean songs in
// Related / New / Trending sections. The seeds behind them (top
// artists, genres, favourites, Music DNA, Popular) stay hidden —
// no query cards, and tapping a song never fills the search box
// with a seed artist. Nothing downloads or plays from the feed:
// a tap goes through pick() and the exact-size confirm before
// any audio data is spent. Covers are small cached thumbs
// (V39); audio still waits for that tap.

private class YtRec(
    val label: String, val sub: String, val query: String,
    val icon: String, val autoPickTitle: String? = null,
    /** V28: seed should surface artists NOT already in the library
     *  (similar-artist / genre-neighbour discovery). */
    val newArtists: Boolean = false,
    val artist: String = "",
    /** V30: artist that must NOT appear in this row's results
     *  (the seed of a "Like X" similar-artists row). */
    val excludeArtist: String = "",
)

private class YtRecSection(val title: String, val icon: String, val recs: List<YtRec>)

private class YtLocalRecs(
    val sections: List<YtRecSection>,
    val artists: Set<String>, // genreNorm keys, for Popular affinity
    val genres: Set<String>,  // canonical genres, ditto
    val libraryArtists: Set<String> = emptySet(), // every owned artist
)

/** Search text for a canonical genre ("Highlife & Roots" -> "Highlife"). */
private fun ytGenreQuery(genre: String): String =
    genre.substringBefore(" & ").substringBefore(" / ").trim()

/**
 * Local recommendation seeds from the library. Weight per song:
 * presence + plays + favourite + best stars/accuracy, so favourites
 * and most-played artists/genres surface first. Music DNA
 * (dna_<song>) labels the sound and shapes "More like" queries.
 * Blocking (file tags / history DB) — call off the main thread.
 */
private fun ytLocalRecs(ctx: Context, sp: SharedPreferences): YtLocalRecs {
    val files = runCatching { listSongs(ctx) }.getOrDefault(emptyList())
    if (files.isEmpty()) return YtLocalRecs(emptyList(), emptySet(), emptySet())
    val favs = runCatching { sp.getStringSet("fav_songs", emptySet()) }
        .getOrNull().orEmpty()
    val idx = runCatching { LibraryIndex.load(ctx, sp) }.getOrNull()

    class Seed(val title: String, val artist: String, val genre: String?,
        val dna: List<String>, val weight: Double, val fav: Boolean, val plays: Int)
    val seeds = files.map { f ->
        val (title, artistRaw) = runCatching { songInfo(ctx, f) }
            .getOrDefault("" to "")
        val row = idx?.of(f.name)
        val plays = row?.plays
            ?: runCatching { sp.getInt("plays_${f.name}", 0) }.getOrDefault(0)
        val stars = runCatching { songStars(sp, f.name) }.getOrDefault(0)
        val fav = f.name in favs
        Seed(
            title.trim(), firstArtist(artistRaw).trim(),
            runCatching { genreOf(sp, f.name, artistRaw)?.canonical }
                .getOrNull()?.takeIf { it != "Other" },
            runCatching { dnaOf(sp, f.name) }.getOrDefault(emptyList()),
            1.0 + plays * 2.0 + (if (fav) 8.0 else 0.0) + stars * 1.5 +
                (row?.bestPct ?: 0.0) * 2.0,
            fav, plays)
    }

    fun bump(map: MutableMap<String, Double>, key: String, w: Double) {
        if (key.isNotEmpty()) map[key] = (map[key] ?: 0.0) + w
    }
    fun dominant(map: Map<String, Double>?): String? =
        map?.entries?.maxByOrNull { it.value }?.key
    fun usableArtist(artist: String): Boolean =
        genreNorm(artist) !in
            setOf("", "unknown", "unknown artist", "various artists")

    val artistW = HashMap<String, Double>()
    val artistName = HashMap<String, String>()
    val artistPlays = HashMap<String, Int>()
    val artistGenre = HashMap<String, MutableMap<String, Double>>()
    val artistDna = HashMap<String, MutableMap<String, Double>>()
    val genreW = HashMap<String, Double>()
    val genreSongs = HashMap<String, Int>()
    val genreDna = HashMap<String, MutableMap<String, Double>>()
    for (seed in seeds) {
        if (usableArtist(seed.artist)) {
            val key = genreNorm(seed.artist)
            bump(artistW, key, seed.weight)
            if (key !in artistName) artistName[key] = seed.artist
            artistPlays[key] = (artistPlays[key] ?: 0) + seed.plays
            seed.genre?.let {
                bump(artistGenre.getOrPut(key) { HashMap() }, it, seed.weight)
            }
            seed.dna.forEach {
                bump(artistDna.getOrPut(key) { HashMap() }, it, seed.weight)
            }
        }
        seed.genre?.let { g ->
            bump(genreW, g, seed.weight)
            genreSongs[g] = (genreSongs[g] ?: 0) + 1
            seed.dna.forEach {
                bump(genreDna.getOrPut(g) { HashMap() }, it, seed.weight)
            }
        }
    }

    val usedQueries = HashSet<String>()
    fun claim(query: String): Boolean =
        query.isNotBlank() && usedQueries.add(query.lowercase())

    // V28 dynamic seeds: weighted sampling over a wider pool +
    // shared rotation, so the same top-2 artists do not headline
    // every open. Similar-artist and genre-neighbour seeds widen
    // beyond the library; Discover filters those to new artists.
    val sections = ArrayList<YtRecSection>()
    val artistPool = artistW.entries
        .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }
            .thenByDescending { artistPlays[it.key] ?: 0 })
        .take(8)
    val topArtists = artistPool.take(3)
    val artistRecs = diversePicks(sp, artistPool, limit = 2,
        key = { RecRotation.queryKey(artistName[it.key] ?: it.key) },
        artist = { artistName[it.key] ?: it.key },
        weight = { kotlin.math.sqrt(it.value) }).mapNotNull { (key, _) ->
        val name = artistName[key] ?: return@mapNotNull null
        if (!claim(name)) return@mapNotNull null
        val plays = artistPlays[key] ?: 0
        // V43: no play counts in recommendation lists.
        val sub = dominant(artistGenre[key]) ?: dominant(artistDna[key]) ?: ""
        YtRec(name, sub, name, "mic", artist = name)
    }
    if (artistRecs.isNotEmpty())
        sections.add(YtRecSection("Your artists", "mic", artistRecs))

    // V30: genre rows search a Nigerian seed artist, never the
    // bare genre word ("Alte" -> German old songs, "Reggae" ->
    // radio/mix). Seeds already claimed on this page are skipped.
    fun genreSeed(genre: String, exclude: Set<String> = emptySet()): String? =
        pickGenreSeedArtist(sp, genre, artistW.keys,
            exclude + usedQueries)

    val genrePool = genreW.entries.sortedByDescending { it.value }.take(5)
    val topGenres = genrePool.take(3)
    val genreRecs = diversePicks(sp, genrePool, limit = 2,
        key = { RecRotation.queryKey(ytGenreQuery(it.key)) },
        artist = { it.key },
        weight = { kotlin.math.sqrt(it.value) }).mapNotNull { (genre, _) ->
        val seed = genreSeed(genre) ?: return@mapNotNull null
        if (!claim(seed)) return@mapNotNull null
        YtRec(genre, seed, seed, "wave",
            newArtists = RecRotation.artistKey(seed) !in artistW.keys,
            artist = seed)
    }
    if (genreRecs.isNotEmpty())
        sections.add(YtRecSection("Your sound", "wave", genreRecs))

    // New to you: similar artists + neighbouring genres + fresh
    // songs in a loved genre. Labels stay plain; the search itself
    // is the player's tap, nothing auto-plays or downloads.
    val newRecs = ArrayList<YtRec>()
    // V31: rotate the similar-artist seed itself between opens
    // (it is hidden now, but the songs it surfaces should move).
    diversePicks(sp, artistPool, limit = 2,
        key = { RecRotation.queryKey(
            "${artistName[it.key] ?: it.key} similar artists") },
        artist = { artistName[it.key] ?: it.key },
        weight = { kotlin.math.sqrt(it.value) })
        .forEach { (key, _) ->
            val name = artistName[key] ?: return@forEach
            val query = "$name similar artists"
            // V30: the seed artist is excluded from its own
            // similar-artists results, in Find Songs and Discover.
            if (claim(query)) newRecs.add(YtRec(
                "Like $name",
                dominant(artistGenre[key]) ?: dominant(artistDna[key]) ?: "",
                query, "compass", newArtists = true,
                artist = name, excludeArtist = name))
        }
    val homeGenre = topGenres.firstOrNull()?.key
    if (homeGenre != null) {
        weightedSample(genreNeighbours(homeGenre), limit = 1) { 1.0 }
            .forEach { neighbour ->
                val seed = genreSeed(neighbour) ?: return@forEach
                if (claim(seed)) newRecs.add(YtRec(
                    neighbour, seed, seed, "wave",
                    newArtists = true, artist = seed))
            }
        genreSeed(homeGenre)?.let { seed ->
            if (claim(seed)) newRecs.add(YtRec(
                "New ${ytGenreQuery(homeGenre)}", seed, seed, "sparks",
                newArtists = RecRotation.artistKey(seed) !in artistW.keys,
                artist = seed))
        }
    }
    if (newRecs.isNotEmpty())
        sections.add(YtRecSection("New to you", "compass", newRecs.take(3)))

    val favRecs = ArrayList<YtRec>()
    for (seed in weightedSample(
        seeds.filter { it.fav && it.title.isNotBlank() }, limit = 4,
    ) { it.weight }) {
        if (favRecs.size >= 2) break
        // "More like" searches the favourite's sound, never the song
        // itself (already owned): a Nigerian seed artist from a
        // neighbouring genre, then its own genre (seed artist
        // excluded), the artist themselves last.
        val neighbour = seed.genre?.let {
            weightedSample(genreNeighbours(it), limit = 1) { 1.0 }
                .firstOrNull()
        }
        val candidates = listOfNotNull(
            neighbour?.let { genreSeed(it, setOf(seed.artist)) }
                ?.let { it to true },
            seed.genre?.let { genreSeed(it, setOf(seed.artist)) }
                ?.let { it to true },
            seed.artist.takeIf { usableArtist(it) }?.let { it to false },
        )
        val (query, isNew) = candidates.firstOrNull { claim(it.first) }
            ?: continue
        favRecs.add(YtRec("More like ${seed.title}",
            seed.artist.ifBlank { seed.genre.orEmpty() }, query, "heart",
            newArtists = isNew, artist = query,
            excludeArtist = if (isNew) seed.artist else ""))
    }
    if (favRecs.isNotEmpty())
        sections.add(YtRecSection("Favourites", "heart", favRecs))

    return YtLocalRecs(sections,
        topArtists.map { it.key }.toSet(), topGenres.map { it.key }.toSet(),
        artistW.keys.toSet())
}

/**
 * Popular songs not already in the library, affinity (your artists /
 * genres) first, chart order kept inside each group. Text only.
 * Blocking; throws on offline — caller shows plain "Offline".
 */
private fun ytPopularRecs(
    ctx: Context, sp: SharedPreferences,
    artists: Set<String>, genres: Set<String>, force: Boolean,
    limit: Int = 5,
): List<YtRec> {
    Backend.autoConnect(sp, force)
    val arr = Backend.popularSongs(sp, 30)
    val owned = HashSet<String>()
    for (f in runCatching { listSongs(ctx) }.getOrDefault(emptyList())) {
        val title = runCatching { songInfo(ctx, f).first }.getOrDefault("")
        owned.add(normSongTitle(title))
        title.split(" - ").forEach { owned.add(normSongTitle(it)) }
    }
    val seen = HashSet<String>()
    val rows = ArrayList<Triple<Int, Int, YtRec>>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val title = o.optString("title").trim()
        val artist = o.optString("artist").trim()
            .takeIf { it != "null" }.orEmpty()
        if (title.isEmpty() || title == "null") continue
        // V30: a live/remix/cover/mix/radio/video entry in
        // Popular is not a recommendation — hidden entirely,
        // any variant label at all, not just hard ones. (The
        // auto-pick search then applies the full album/Topic
        // gate + 10-minute cap to the actual result rows.)
        val official = ytOfficial(YtSong("", title, artist, "", "", 0, ""))
        if (official.hard || official.label != null) continue
        if (normSongTitle(title) in owned) continue
        if (!seen.add(normSongTitle(title) + "|" + genreNorm(artist))) continue
        val players = o.optInt("players")
        val sub = listOf(
            artist,
            if (players > 0)
                "$players ${if (players == 1) "player" else "players"}" else "",
        ).filter { it.isNotBlank() }.joinToString("  ·  ")
        val affinity =
            (if (genreNorm(firstArtist(artist)) in artists) 2 else 0) +
            (if (runCatching { genreOf(sp, "", artist)?.canonical }
                    .getOrNull()?.let { it in genres } == true) 1 else 0)
        rows.add(Triple(i, affinity, YtRec(
            title, sub, listOf(title, artist).filter { it.isNotBlank() }
                .joinToString(" "), "chart", autoPickTitle = title,
            artist = artist)))
    }
    // V28 fresh Popular: weighted rotation over the whole chart —
    // players + affinity + chart position still count, recently
    // shown rotate out, one per artist. Not the same five forever.
    val playersOf = HashMap<String, Int>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        playersOf[o.optString("title").trim()] = o.optInt("players")
    }
    return diversePicks(sp, rows, limit = limit,
        key = { RecRotation.songKey(it.third.label, it.third.artist) },
        artist = { it.third.artist },
        weight = { (rank, affinity, rec) ->
            ((playersOf[rec.label] ?: 0) + 2.0) *
                (1.0 + 0.6 * affinity) / (1.0 + rank / 12.0)
        }).map { it.third }
}

/**
 * V27 Discover online pick: a song the player does not own yet,
 * recommended from their Music DNA seeds / Popular. Text + one
 * small cover only — no audio is fetched until the player taps
 * Download and confirms the exact size in Find Songs.
 */
class DiscoverOnlinePick(
    val title: String, val artist: String, val cover: ImageBitmap?,
)

private class DiscoverSeed(
    val query: String, val exactTitle: String?, val perSearch: Int,
    val newArtists: Boolean = false,
    val weight: Double = 1.0,
    /** V30: seed artist excluded from its own similar results. */
    val excludeArtist: String = "",
)

/** runCatching that never swallows coroutine cancellation. */
private fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try { Result.success(block()) }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { Result.failure(e) }

/** Small square cover for a Discover card (metered: ~226px, never
 *  the full-size art). Blocking — call off the main thread. */
private fun discoverCover(url: String): ImageBitmap? {
    if (url.isBlank()) return null
    val small = url.replace(Regex("""=w\d+-h\d+[^/]*$"""), "=w226-h226-l90-rj")
    val bmp = ytCoverBitmap(small) ?: return null
    return runCatching {
        val s = minOf(bmp.width, bmp.height)
        val sq = Bitmap.createBitmap(bmp, (bmp.width - s) / 2, (bmp.height - s) / 2, s, s)
        Bitmap.createScaledBitmap(sq, 192, 192, true).asImageBitmap()
    }.getOrNull()
}

/**
 * V27 Discover, online side: DNA recommendations as actual songs.
 * Seeds reuse the Find Songs recommendation engine — local seeds
 * (your artists / your sound / favourites, round-robin so the mix
 * is not all one artist) plus Popular (affinity-first, exact-title
 * picks) — each seed runs the existing ytSearch. Caps keep it
 * metered-friendly: at most 8 searches and 8 picks, covers small,
 * no audio. Owned titles (normalised, either side of "A - B") and
 * already-downloaded videoIds are filtered out, picks deduped.
 * Searches run in parallel waves (local seeds alongside the
 * Popular RPC, then Popular searches, then covers) so the deck
 * is not held hostage by 8 sequential round trips.
 *
 * Returns null when every online call failed (offline — caller
 * keeps the library deck and shows plain "Offline"), an empty
 * list when online worked but nothing new was found, else picks
 * interleaved across seeds. Suspends; blocking work on IO.
 */
suspend fun discoverOnlinePicks(
    ctx: Context, sp: SharedPreferences,
): List<DiscoverOnlinePick>? = coroutineScope {
    val local = withContext(Dispatchers.IO) {
        runCatchingCancellable { ytLocalRecs(ctx, sp) }
            .getOrDefault(YtLocalRecs(emptyList(), emptySet(), emptySet()))
    }
    // Owned titles, same gate as ytPopularRecs, so a recommendation
    // never lands on a song already in the library.
    val owned = withContext(Dispatchers.IO) {
        val titles = HashSet<String>()
        for (f in runCatching { listSongs(ctx) }.getOrDefault(emptyList())) {
            val title = runCatching { songInfo(ctx, f).first }.getOrDefault("")
            titles.add(normSongTitle(title))
            title.split(" - ").forEach { titles.add(normSongTitle(it)) }
        }
        titles
    }

    // V28 local seeds: New-to-you first (similar artists / genre
    // neighbours), then sound, favourites, your artists — round-
    // robin across sections, at most 5 searches. Each seed keeps
    // several candidates so the final diverse pick has a real pool.
    val sectionOrder = listOf("New to you", "Your sound",
        "Favourites", "Your artists")
    val orderedSections = local.sections.sortedBy {
        sectionOrder.indexOf(it.title).takeIf { i -> i >= 0 } ?: 99
    }
    val localSeeds = ArrayList<DiscoverSeed>()
    var round = 0
    while (localSeeds.size < 5) {
        var added = false
        for (section in orderedSections) {
            val rec = section.recs.getOrNull(round) ?: continue
            if (localSeeds.size >= 5) break
            localSeeds.add(DiscoverSeed(
                rec.query, null, perSearch = 6,
                newArtists = rec.newArtists,
                weight = when (section.title) {
                    "New to you" -> 1.6
                    "Your sound" -> 1.2
                    "Favourites" -> 1.1
                    else -> 0.8
                },
                excludeArtist = rec.excludeArtist))
            added = true
        }
        if (!added) break
        round++
    }

    // Wave 1: local-seed searches in parallel with the Popular RPC.
    val popularDeferred = async(Dispatchers.IO) {
        runCatchingCancellable {
            ytPopularRecs(ctx, sp, local.artists, local.genres, force = false)
        }
    }
    val localDeferreds = localSeeds.map { seed ->
        async(Dispatchers.IO) { seed to runCatchingCancellable { ytSearch(seed.query) } }
    }
    val popularResult = popularDeferred.await()

    // Wave 2: Popular exact-title searches, started as soon as
    // Popular answers (local searches may still be running).
    // Total searches stay capped at 8 (5 local + 3 Popular;
    // Popular alone gets 5).
    val popularSeeds = popularResult.getOrNull().orEmpty()
        .take(if (localSeeds.isEmpty()) 5 else 3)
        .map { DiscoverSeed(it.query, it.autoPickTitle, perSearch = 1,
            weight = 1.3) }
    val popularDeferreds = popularSeeds.map { seed ->
        async(Dispatchers.IO) { seed to runCatchingCancellable { ytSearch(seed.query) } }
    }
    val localResults = localDeferreds.awaitAll()
    val popularResults = popularDeferreds.awaitAll()

    // Offline = nothing online answered at all. Any success (even
    // with no usable picks) is just an empty online side.
    val anyOnline = popularResult.isSuccess ||
        localResults.any { it.second.isSuccess } ||
        popularResults.any { it.second.isSuccess }
    if (!anyOnline) return@coroutineScope null

    // Candidate filtering touches prefs/files — off main.
    val chosen = withContext(Dispatchers.IO) {
        // Candidates per seed: exact-title only for Popular,
        // relevance order for DNA seeds; owned / over-long filtered
        // out. New-artist seeds also drop every library artist, so
        // "Like NF" can never land on another NF song.
        fun candidates(seed: DiscoverSeed, songs: List<YtSong>): List<YtSong> {
            val want = seed.exactTitle?.let { normSongTitle(it) }
                ?.takeIf { it.isNotEmpty() }
            return songs.filter { song ->
                if (song.title.isBlank()) return@filter false
                // V30: Discover picks official album / Topic /
                // official-audio tracks only, 1..10 minutes —
                // mixtape, DJ mix, official video, remix, live,
                // cover, radio and not-a-song rows are hidden
                // entirely, never labelled-and-shown.
                if (!ytRecommendable(song)) return@filter false
                val keys = songTitleKeysOf(song.title)
                if (want != null && want !in keys) return@filter false
                if (keys.any { it in owned }) return@filter false
                if (seed.newArtists &&
                    RecRotation.artistKey(song.artist) in local.libraryArtists)
                    return@filter false
                // V30: similar-artists never returns the seed
                // artist (incl. a feature credit in the title).
                if (seed.excludeArtist.isNotBlank() &&
                    ytArtistMatches(song, seed.excludeArtist))
                    return@filter false
                ytExistingFile(ctx, sp, song.videoId) == null
            }.take(seed.perSearch)
        }
        // V28 final pick: one shared diverse selection over every
        // candidate — hard cap one per artist, recently shown
        // rotated out, seed weight + relevance as affinity. This is
        // what stops NF/NF/Falz/Falz decks.
        val pool = ArrayList<Pair<YtSong, Double>>()
        val seenVid = HashSet<String>()
        for ((seed, r) in localResults + popularResults) {
            val songs = r.getOrNull()?.let { candidates(seed, it) }.orEmpty()
            songs.forEachIndexed { i, song ->
                if (seenVid.add(song.videoId)) {
                    // official audio / Topic / album cuts weigh
                    // more than a mild variant that slipped through
                    val official = 1.0 +
                        ytOfficial(song).score.coerceIn(-30, 60) / 60.0
                    pool.add(song to seed.weight * official / (1.0 + i * 0.7))
                }
            }
        }
        val picked = diversePicks(sp, pool, limit = 8,
            key = { RecRotation.songKey(it.first.title, it.first.artist) },
            artist = { it.first.artist },
            weight = { it.second }).map { it.first }
        picked
    }
    if (chosen.isEmpty()) return@coroutineScope emptyList()

    // Wave 3: small covers in parallel; a missing cover never
    // drops the pick (card falls back to the disc icon).
    chosen.map { song ->
        async(Dispatchers.IO) {
            DiscoverOnlinePick(song.title, song.artist, discoverCover(song.coverUrl))
        }
    }.awaitAll()
}


// ---- V31 Find Songs feed ----------------------------------------------
// Direct songs on open, seeds hidden. Related = your artists /
// sound / favourites; New = similar artists + neighbouring
// genres (seed artist excluded, library artists dropped);
// Trending = artists behind the Popular chart, exact chart
// titles weighted first. Every row passed ytRecommendable
// (official album / Topic / official-audio only, 1..10 minutes,
// variants/mixtapes/videos hidden), owned songs are deduped
// out, and shown songs/seeds rotate via RecRotation so a
// close/reopen lands on a refreshed list. Metered cap: at most
// 9 hidden text searches (3 per section, parallel waves) + one
// Popular RPC; no covers and no audio until a tap reaches the
// exact-size confirm.

private class YtFeedSection(
    val title: String, val icon: String, val songs: List<YtSong>,
)

private class YtFeed(val sections: List<YtFeedSection>, val offline: Boolean)

private class FeedSeed(
    val query: String, val excludeArtist: String = "",
    val newArtists: Boolean = false, val weight: Double = 1.0,
    /** Trending: only this artist's songs (or an exact chart title). */
    val artistOnly: Boolean = false,
)

private fun feedKey(song: YtSong): String =
    "s:" + SongIdentity.key(song.title, song.artist)

/** Display artist: "- Topic" is a channel suffix, not a name. */
private fun ytDisplayArtist(artist: String): String =
    artist.replace(Regex("""(?i)\s*-\s*topic\s*$"""), "").trim()
        .ifEmpty { artist.trim() }

/** Display title: packaging suffixes off, the song's own words kept. */
private fun ytDisplayTitle(title: String): String =
    title.replace(
        Regex("""(?i)\s*[\(\[]\s*(official\s*)?(audio|video|lyrics?|visualizer)\s*[\)\]]\s*$"""),
        "").trim().ifEmpty { title.trim() }

private suspend fun ytFindFeed(
    ctx: Context, sp: SharedPreferences,
): YtFeed = coroutineScope {
    // Local seeds + owned identity, off main. Owned dedupe is by
    // song identity (title keys + artist), so a same-title song
    // by another artist is not hidden, but the owned copy is —
    // including filename-style "Artist - Title" library rows.
    val (local, owned) = withContext(Dispatchers.IO) {
        val local = runCatchingCancellable { ytLocalRecs(ctx, sp) }
            .getOrDefault(YtLocalRecs(emptyList(), emptySet(), emptySet()))
        val owned = ArrayList<Triple<Set<String>, String, String>>()
        for (f in runCatching { listSongs(ctx) }.getOrDefault(emptyList())) {
            val (title, artist) = runCatching { songInfo(ctx, f) }
                .getOrDefault("" to "")
            if (title.isBlank()) continue
            owned.add(Triple(songTitleKeysOf(title),
                SongIdentity.artistKey(artist),
                SongIdentity.key(title, artist)))
        }
        local to owned
    }
    val libArtistKeys = local.libraryArtists
        .map { SongIdentity.artistKey(it) }.toSet()
    fun isOwned(song: YtSong): Boolean {
        if (ytExistingFile(ctx, sp, song.videoId) != null) return true
        val identity = SongIdentity.key(song.title, song.artist)
        val titleKeys = songTitleKeysOf(song.title)
        val artistKey = SongIdentity.artistKey(song.artist)
        return owned.any { (keys, ownedArtist, ownedIdentity) ->
            ownedIdentity == identity ||
                (keys.any { it in titleKeys } &&
                    (ownedArtist.isEmpty() || ownedArtist == artistKey ||
                        artistKey in keys))
        }
    }

    fun recsOf(title: String): List<YtRec> =
        local.sections.firstOrNull { it.title == title }?.recs.orEmpty()
    val usedQueries = HashSet<String>()
    fun claim(seed: FeedSeed): Boolean =
        seed.query.isNotBlank() && usedQueries.add(seed.query.lowercase())
    fun genreSeed(genre: String, weight: Double): FeedSeed? {
        val artist = pickGenreSeedArtist(sp, genre,
            local.libraryArtists, usedQueries) ?: return null
        return FeedSeed(artist, newArtists =
            SongIdentity.artistKey(artist) !in libArtistKeys,
            weight = weight).takeIf { claim(it) }
    }

    // Related seeds: interleave artists / sound / favourites so
    // one section cannot crowd the others out, then top up from
    // the player's own genres (fresh seed artist, same sound).
    val relatedSeeds = ArrayList<FeedSeed>()
    val relatedRows = listOf(
        "Your artists" to 1.25, "Your sound" to 1.15, "Favourites" to 1.05,
    ).map { (title, w) -> recsOf(title).map { it to w } }
    var round = 0
    while (relatedSeeds.size < 3) {
        var added = false
        for (rows in relatedRows) {
            val (rec, w) = rows.getOrNull(round) ?: continue
            val seed = FeedSeed(rec.query, rec.excludeArtist,
                rec.newArtists, w)
            if (claim(seed)) { relatedSeeds.add(seed); added = true }
            if (relatedSeeds.size >= 3) break
        }
        if (!added) break
        round++
    }
    for (genre in local.genres + listOf("Afrobeats", "Amapiano", "Pop")) {
        if (relatedSeeds.size >= 3) break
        genreSeed(genre, 1.0)?.let { relatedSeeds.add(it) }
    }

    // New seeds: similar artists / neighbouring genres first,
    // topped up from neighbouring + fresh genre seed artists.
    val newSeeds = ArrayList<FeedSeed>()
    for (rec in recsOf("New to you")) {
        if (newSeeds.size >= 3) break
        val seed = FeedSeed(rec.query, rec.excludeArtist,
            newArtists = true, weight = 1.2)
        if (claim(seed)) newSeeds.add(seed)
    }
    val newGenres = (local.genres.flatMap { genreNeighbours(it) } +
        listOf("Alte / Alternative", "Hip-Hop", "R&B / Soul",
            "Amapiano", "Gospel", "Afrobeats")).distinct()
    for (genre in newGenres) {
        if (newSeeds.size >= 3) break
        genreSeed(genre, 1.05)?.let {
            newSeeds.add(FeedSeed(it.query, it.excludeArtist,
                newArtists = true, weight = it.weight))
        }
    }

    // Wave 1: Related + New searches alongside the Popular RPC.
    val popularDeferred = async(Dispatchers.IO) {
        runCatchingCancellable {
            ytPopularRecs(ctx, sp, local.artists, local.genres,
                force = false, limit = 14)
        }
    }
    fun searches(seeds: List<FeedSeed>) = seeds.map { seed ->
        async(Dispatchers.IO) {
            seed to runCatchingCancellable { ytSearch(seed.query) }
        }
    }
    val relatedDeferreds = searches(relatedSeeds)
    val newDeferreds = searches(newSeeds)
    val popularResult = popularDeferred.await()

    // Wave 2: Trending searches the chart artists (exact chart
    // titles weighted first in the pool below) — three artist
    // searches yield a section, where nine exact-title searches
    // would burn metered data for the same rows. Every row is
    // still verified clean before it shows.
    val popular = popularResult.getOrNull().orEmpty()
    val exactTitles = popular.map { normSongTitle(it.label) }
        .filter { it.isNotEmpty() }.toSet()
    val trendingSeeds = popular
        .filter { it.artist.isNotBlank() }
        .distinctBy { SongIdentity.artistKey(it.artist) }
        .take(3)
        .mapIndexed { i, rec -> FeedSeed(rec.artist,
            weight = 1.45 - i * 0.15, artistOnly = true) }
    val trendingResults = searches(trendingSeeds).awaitAll()
    val relatedResults = relatedDeferreds.awaitAll()
    val newResults = newDeferreds.awaitAll()

    val anyOnline = popularResult.isSuccess ||
        (relatedResults + newResults + trendingResults)
            .any { it.second.isSuccess }
    if (!anyOnline) return@coroutineScope YtFeed(emptyList(), offline = true)

    // Candidate pools + allocation touch prefs/files — off main.
    withContext(Dispatchers.IO) {
        fun pool(
            results: List<Pair<FeedSeed, Result<List<YtSong>>>>,
        ): List<Pair<YtSong, Double>> {
            val byIdentity = LinkedHashMap<String, Pair<YtSong, Double>>()
            for ((seed, result) in results) {
                val songs = result.getOrNull().orEmpty()
                songs.forEachIndexed { rank, song ->
                    if (!ytRecommendable(song)) return@forEachIndexed
                    if (seed.excludeArtist.isNotBlank() &&
                        ytArtistMatches(song, seed.excludeArtist))
                        return@forEachIndexed
                    if (seed.newArtists &&
                        SongIdentity.artistKey(song.artist) in libArtistKeys)
                        return@forEachIndexed
                    val exact = songTitleKeysOf(song.title)
                        .any { it in exactTitles }
                    if (seed.artistOnly && !exact &&
                        !ytArtistMatches(song, seed.query))
                        return@forEachIndexed
                    if (isOwned(song)) return@forEachIndexed
                    val official = 1.0 +
                        ytOfficial(song).score.coerceIn(-30, 60) / 60.0
                    val weight = seed.weight * official /
                        (1.0 + rank * 0.35) * (if (exact) 3.0 else 1.0)
                    val id = SongIdentity.key(song.title, song.artist)
                    val prev = byIdentity[id]
                    if (prev == null || weight > prev.second)
                        byIdentity[id] = song to weight
                }
            }
            return byIdentity.values.distinctBy { it.first.videoId }
        }

        val relatedPool = pool(relatedResults)
        val newPool = pool(newResults)
        val trendingPool = pool(trendingResults)

        val usedVideo = HashSet<String>()
        val usedIdentity = HashSet<String>()
        fun allocate(
            pool: List<Pair<YtSong, Double>>, quota: Int,
            perArtist: Int, existing: List<YtSong>,
        ): List<YtSong> {
            if (quota <= 0) return emptyList()
            val available = pool.filter { (song, _) ->
                song.videoId !in usedVideo &&
                    SongIdentity.key(song.title, song.artist) !in usedIdentity
            }
            val counts = existing.groupingBy {
                RecRotation.artistKey(SongIdentity.artistKey(it.artist))
            }.eachCount()
            val picks = cappedDiversePicks(sp, available, quota,
                perArtist, existingArtistCounts = counts,
                key = { feedKey(it.first) },
                artist = { SongIdentity.artistKey(it.first.artist) },
                weight = { it.second }).map { it.first }
            for (song in picks) {
                usedVideo.add(song.videoId)
                usedIdentity.add(SongIdentity.key(song.title, song.artist))
            }
            return picks
        }

        // Trending claims its exact chart titles first; display
        // order stays Related / New / Trending. Quotas 12+9+9,
        // then backfill toward ~30 from whichever pool is deep,
        // relaxing the per-artist cap only as needed.
        val trending = allocate(trendingPool, 9, 3, emptyList())
            .toMutableList()
        val related = allocate(relatedPool, 12, 3, emptyList())
            .toMutableList()
        val new = allocate(newPool, 9, 3, emptyList()).toMutableList()
        val sections = listOf(
            related to relatedPool, new to newPool,
            trending to trendingPool)
        for (perArtist in listOf(4, 6)) {
            var progress = true
            while (progress &&
                related.size + new.size + trending.size < 30) {
                progress = false
                for ((songs, songsPool) in sections) {
                    val total = related.size + new.size + trending.size
                    if (total >= 30) break
                    // Cap each pass so one deep pool cannot
                    // swallow every extra and unbalance sections.
                    val extra = allocate(songsPool,
                        minOf(30 - total, 3), perArtist, songs)
                    if (extra.isNotEmpty()) {
                        songs.addAll(extra); progress = true
                    }
                }
            }
        }

        val feedSections = listOf(
            YtFeedSection("Related", "wave", related),
            YtFeedSection("New", "sparks", new),
            YtFeedSection("Trending", "chart", trending),
        ).filter { it.songs.isNotEmpty() }
        // Shown songs + hidden seeds rotate out next open, so
        // close/reopen (and the refresh button) refreshes.
        if (feedSections.isNotEmpty()) RecRotation.markShown(sp,
            feedSections.flatMap { it.songs }.map { feedKey(it) } +
                (relatedSeeds + newSeeds + trendingSeeds)
                    .map { RecRotation.queryKey(it.query) })
        YtFeed(feedSections, offline = false)
    }
}

/** Normalised title keys for a search result (whole + each side
 *  of "A - B"), mirroring songTitleKeys in Library.kt. */
private fun songTitleKeysOf(title: String): Set<String> {
    val keys = mutableSetOf(normSongTitle(title))
    title.split(" - ").forEach { keys.add(normSongTitle(it)) }
    return keys.filter { it.isNotEmpty() }.toSet()
}


/**
 * V39 Find Songs covers: automatic Related/New/Trending rows and
 * manual search rows share one thumbnail pipeline. Small square
 * cover (160px), memory + disk cache keyed by videoId, so a
 * reopened feed spends no data re-fetching art it already has.
 * When the search row carries no thumbnail URL, the standard
 * video thumbnail for that id is tried; the monogram label is
 * only for a cover that truly cannot be fetched.
 */
private object YtCoverCache {
    private val mem = object : LinkedHashMap<String, Bitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Bitmap>?,
        ) = size > 60
    }
    @Synchronized fun get(id: String): Bitmap? = mem[id]
    @Synchronized fun put(id: String, bmp: Bitmap) { mem[id] = bmp }
}

private fun ytCoverFile(ctx: Context, videoId: String): File =
    File(File(ctx.cacheDir, "yt_covers").apply { mkdirs() },
        videoId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".jpg")

/** Blocking cover load: memory -> disk -> network (cached). */
private fun ytLoadCover(ctx: Context, song: YtSong): Bitmap? {
    YtCoverCache.get(song.videoId)?.let { return it }
    val file = ytCoverFile(ctx, song.videoId)
    if (file.exists()) {
        BitmapFactory.decodeFile(file.absolutePath)?.let {
            YtCoverCache.put(song.videoId, it); return it
        }
    }
    val urls = listOfNotNull(
        song.coverUrl.takeIf { it.isNotBlank() }?.replace(
            Regex("""=w\d+-h\d+[^/]*$"""), "=w160-h160-l90-rj"),
        "https://i.ytimg.com/vi/${song.videoId}/mqdefault.jpg",
    ).distinct()
    for (url in urls) {
        val bmp = ytCoverBitmap(url) ?: continue
        val side = minOf(bmp.width, bmp.height)
        if (side <= 0) continue
        val sq = Bitmap.createBitmap(bmp, (bmp.width - side) / 2,
            (bmp.height - side) / 2, side, side)
        val thumb = Bitmap.createScaledBitmap(sq, 160, 160, true)
        runCatching {
            file.outputStream().use {
                thumb.compress(Bitmap.CompressFormat.JPEG, 85, it)
            }
        }
        YtCoverCache.put(song.videoId, thumb)
        return thumb
    }
    return null
}

@Composable private fun YtCoverThumb(song: YtSong) {
    val ctx = LocalContext.current
    var thumb by remember(song.videoId) {
        mutableStateOf(YtCoverCache.get(song.videoId))
    }
    var failed by remember(song.videoId) { mutableStateOf(false) }
    LaunchedEffect(song.videoId) {
        if (thumb == null) {
            val loaded = withContext(Dispatchers.IO) {
                ytLoadCover(ctx, song)
            }
            if (loaded != null) thumb = loaded else failed = true
        }
    }
    Box(Modifier.size(54.dp).gameSurface(Color(0xFF160A10), radius = 14.dp),
        Alignment.Center) {
        val t = thumb
        when {
            t != null -> Image(t.asImageBitmap(), null,
                Modifier.size(54.dp).clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.Crop)
            failed -> Image(
                remember(song.videoId) {
                    fallbackCoverBitmap(ctx, ytDisplayTitle(song.title),
                        ytDisplayArtist(song.artist), 160).asImageBitmap()
                }, null,
                Modifier.size(54.dp).clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.Crop)
            else -> ChunkyIcon("disc", Mat.Rose, 30.dp)
        }
    }
}

/** One feed song row: cached album cover, wrapping title.
 *  Chevron, never a play mark: tap opens the download confirm,
 *  nothing plays. */
@Composable private fun YtFeedRow(
    song: YtSong, resolving: Boolean, onTap: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().gameSurface(Mat.Panel, radius = 18.dp)
        .clickable { onTap() }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        YtCoverThumb(song)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(ytDisplayTitle(song.title), color = Mat.Cream,
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 2)
            Text(listOf(ytDisplayArtist(song.artist), song.album,
                song.durationText).filter { it.isNotBlank() }
                .joinToString("  ·  "),
                color = Mat.Cream.copy(alpha = .85f), fontSize = 12.sp,
                maxLines = 2)
        }
        if (resolving) Text("…", color = Mat.Rose, fontSize = 18.sp)
        else ChunkyIcon("chevR", Mat.Rose, 22.dp)
    }
}

/** Plain state row ("Offline" / "Loading…" / "No songs yet"). */
@Composable private fun YtRecPlainRow(
    icon: String, text: String, onRetry: (() -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().gameSurface(Mat.Panel, radius = 18.dp)
        .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(54.dp).gameSurface(Color(0xFF160A10), radius = 14.dp),
            Alignment.Center) {
            ChunkyIcon(icon, Mat.Rose, 30.dp)
        }
        Spacer(Modifier.width(12.dp))
        Text(text, color = Mat.Cream, fontFamily = Display, fontSize = 15.sp,
            maxLines = 2, modifier = Modifier.weight(1f))
        if (onRetry != null)
            GameChip("Retry", selected = false, iconKind = "swap") { onRetry() }
    }
}

/**
 * Add-flow search screen: search, exact-size confirm, chunked download
 * with progress/cancel. Burgundy/glass/game-icons, plain copy.
 * V25: [initialQuery] (Popular/challenge/tournament tap) auto-fills
 * and runs the search on open — never a dead blank page — and when
 * [autoPickTitle] matches a result's title, that result opens
 * straight at the download confirm (nothing downloads until the
 * player taps Download there).
 * V31: opened with an empty query, the page opens straight onto
 * ~30 clean songs (Related / New / Trending, seeds hidden, no
 * query cards). Tapping a song opens the download confirm —
 * the search box is only ever filled by the player (or an
 * explicit seeded tap from Popular/Discover/race).
 */
@Composable fun YtSearchScreen(
    sp: SharedPreferences, onDone: (File) -> Unit, onClose: () -> Unit,
    initialQuery: String = "", autoPickTitle: String? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember(initialQuery) { mutableStateOf(initialQuery) }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<YtSong>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    var resolving by remember { mutableStateOf<YtSong?>(null) }
    var confirm by remember { mutableStateOf<YtStream?>(null) }
    var downloading by remember { mutableStateOf<YtStream?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }
    val cancelFlag = remember { AtomicBoolean(false) }
    val metered = remember {
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE)
                as android.net.ConnectivityManager
            cm.isActiveNetworkMetered
        } catch (e: Exception) { false }
    }
    // V31 feed (empty query only): direct songs, loaded fresh
    // every time this screen is composed — closing and reopening
    // Find Songs refreshes the list (rotation in ytFindFeed
    // moves shown songs/seeds out). Null = not loaded yet.
    var feed by remember { mutableStateOf<YtFeed?>(null) }
    var feedLoading by remember { mutableStateOf(false) }
    var feedNonce by remember { mutableStateOf(0) }
    val showFeed = query.isBlank() && !searching

    // Explicit search only (the player typed it, or a seeded
    // Popular/Discover tap): variants stay, labelled at the
    // back, official first. The feed never routes through here,
    // so a seed query can never appear in the box. Both inherit
    // the 10-minute cap from ytSearch.
    suspend fun searchNow(q: String): List<YtSong> {
        if (q.isBlank() || searching) return emptyList()
        searching = true; error = ""
        return try {
            val r = withContext(Dispatchers.IO) { ytSearch(q) }
            results = r
            if (r.isEmpty()) error = "No songs found"
            r
        } catch (e: YtException) {
            error = e.message ?: "Offline"; emptyList()
        } finally { searching = false }
    }

    fun doSearch() { scope.launch { searchNow(query.trim()) } }


    fun pick(song: YtSong) {
        if (resolving != null || downloading != null) return
        if (song.durationSec > YT_MAX_SEC) {
            error = "Song too long — over 10 minutes"; return
        }
        ytExistingFile(ctx, sp, song.videoId)?.let { onDone(it); return }
        ytExistingByTitleArtist(ctx, sp, song.title, song.artist)?.let { onDone(it); return }
        resolving = song; error = ""
        scope.launch {
            try {
                val stream = withContext(Dispatchers.IO) { ytResolve(song) }
                confirm = stream
            } catch (e: YtException) {
                error = e.message ?: "Offline"
            } finally { resolving = null }
        }
    }

    // Search, then an exact-title result goes straight to the
    // download confirm via pick() (which still short-circuits to
    // the library copy if already owned). Nothing downloads or
    // plays from the search itself.
    fun searchAndPick(q: String, pickTitle: String?) {
        scope.launch {
            val r = searchNow(q.trim())
            val want = pickTitle?.let { normSongTitle(it) }
                ?.takeIf { it.isNotEmpty() } ?: return@launch
            // V30 auto-pick candidate: among exact-title matches
            // take the most official, and only an official album /
            // Topic / official-audio track auto-picks — never a
            // live/remix/cover/mix/video variant. If only variants
            // match, the labelled explicit list stays up for the
            // player to choose from themselves.
            val qNorm = ytNormText(q)
            r.filter { song ->
                normSongTitle(song.title) == want ||
                    song.title.split(" - ").any { normSongTitle(it) == want }
            }.filter { ytRecommendable(it) }
                .maxByOrNull { song ->
                    ytOfficial(song).score +
                        if (ytNormText(song.artist).isNotBlank() &&
                            qNorm.contains(ytNormText(song.artist)
                                .removeSuffix(" topic"))) 18 else 0
                }?.let { pick(it) }
        }
    }

    // V25 Popular tap: search runs itself on open.
    LaunchedEffect(initialQuery) {
        if (initialQuery.isNotBlank())
            searchAndPick(initialQuery, autoPickTitle)
    }

    // V31: feed loads when the empty-query state shows (never
    // behind a seeded search, so no data is spent there), and
    // reloads on refresh/retry. A fresh composition (close +
    // reopen) starts from feed = null, so reopening refreshes.
    fun refreshFeed() {
        if (feedLoading || downloading != null) return
        feed = null; feedNonce++
    }
    LaunchedEffect(showFeed, feedNonce) {
        if (!showFeed || feed != null || feedLoading) return@LaunchedEffect
        feedLoading = true
        try {
            feed = ytFindFeed(ctx, sp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            feed = YtFeed(emptyList(), offline = true)
        } finally { feedLoading = false }
    }

    fun startDownload(stream: YtStream) {
        // R20: always best quality — highest bitrate stream, no option.
        val format = stream.formats.maxByOrNull { it.bitrate } ?: stream.formats.first()
        // V24: refuse plainly before the download starts
        when {
            format.bytes > MAX_FILE_BYTES -> { error = "File too large — over 150 MB"; return }
            stream.lengthSec > YT_MAX_SEC -> {
                error = "Song too long — over 10 minutes"; return
            }
            freeBytes(songDir(ctx)) < format.bytes + 8L * 1024 * 1024 -> {
                error = "Not enough storage"; return
            }
        }
        confirm = null
        downloading = stream; progress = 0f; progressText = "Starting…"
        cancelFlag.set(false)
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val downloaded = ytDownload(ctx, sp, stream, format, cancelFlag) { done, total ->
                        scope.launch {
                            progress = if (total > 0) done.toFloat() / total else 0f
                            progressText = "${fmtMb(done)} of ${fmtMb(total)}"
                        }
                    }
                    // V25 cross-source dedupe: same song already in
                    // the library from the phone (artist tag may
                    // differ) merges into one entry, best score
                    // kept; plain notice rides back to MainActivity.
                    val before = listSongs(ctx).size
                    val survivor = runCatching {
                        mergeDuplicateOf(ctx, sp, downloaded)
                    }.getOrDefault(downloaded)
                    if (survivor.name != downloaded.name ||
                        listSongs(ctx).size < before)
                        sp.edit().putBoolean("dup_merged_notice", true).apply()
                    survivor
                }
                downloading = null
                onDone(file)
            } catch (e: YtException) {
                downloading = null
                if (!cancelFlag.get()) error = e.message ?: "Offline"
            }
        }
    }

    BackHandler {
        when {
            confirm != null -> confirm = null
            downloading == null -> onClose()
        }
    }
    Box(Modifier.fillMaxSize().background(
        Brush.verticalGradient(
            // V29 white base in light, burgundy night in dark
            if (Mat.light) listOf(Mat.Bright, lerp(Mat.Bright, Color.Black, .14f), lerp(Mat.Bright, Color.Black, .24f))
            else listOf(Color(0xFF2B0A14), Color(0xFF14060B), Color(0xFF05060A))))) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 14.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("FIND SONGS", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold,
                    fontSize = 24.sp, letterSpacing = 2.sp, modifier = Modifier.weight(1f))
                if (showFeed) GameIconButton("swap", color = Mat.PanelHi,
                    iconColor = Mat.Cream, size = 44.dp) { refreshFeed() }
                GameIconButton("x", color = Mat.PanelHi, iconColor = Mat.Cream, size = 44.dp) {
                    if (downloading == null) onClose()
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Box(Modifier.weight(1f).gameSurface(Color(0xFF160A10), radius = 16.dp)
                    .padding(horizontal = 14.dp, vertical = 14.dp)) {
                    if (query.isEmpty()) Text("Song or artist", color = Mat.Cream.copy(alpha = .8f), fontSize = 15.sp)
                    BasicTextField(query, { query = it; if (it.isBlank()) error = "" }, Modifier.fillMaxWidth(), singleLine = true,
                        textStyle = TextStyle(color = Mat.Cream, fontSize = 15.sp),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(Mat.Rose))
                }
                GameButton(if (searching) "…" else "Search", Modifier.width(110.dp),
                    iconKind = "compass", enabled = !searching) { doSearch() }
            }
            if (error.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(error, color = if (Mat.light) Color(0xFFFFD166) else Color(0xFFFF8A8A), fontSize = 13.sp)
            }
            if (searching) {
                Spacer(Modifier.height(18.dp))
                Text("Searching…", color = Mat.Cream.copy(alpha = .8f), fontSize = 14.sp)
            }
            Spacer(Modifier.height(12.dp))
            LazyColumn(Modifier.weight(1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (showFeed) {
                    val f = feed
                    when {
                        f == null -> item(key = "feed_loading") {
                            YtRecPlainRow("disc", "Loading…")
                        }
                        f.offline -> item(key = "feed_offline") {
                            YtRecPlainRow("swap", "Offline") { refreshFeed() }
                        }
                        f.sections.isEmpty() -> item(key = "feed_empty") {
                            YtRecPlainRow("disc", "No songs yet") { refreshFeed() }
                        }
                        else -> f.sections.forEach { section ->
                            item(key = "feed_h_${section.title}") {
                                Section(section.title, section.icon)
                            }
                            items(section.songs,
                                key = { "feed_${section.title}_${it.videoId}" }) { song ->
                                YtFeedRow(song,
                                    resolving?.videoId == song.videoId) {
                                    pick(song)
                                }
                            }
                        }
                    }
                } else {
                items(results) { song ->
                    val inLibrary = remember(song.videoId) {
                        ytExistingFile(ctx, sp, song.videoId) != null ||
                            ytExistingByTitleArtist(ctx, sp, song.title, song.artist) != null
                    }
                    Row(Modifier.fillMaxWidth().gameSurface(Mat.Panel, radius = 18.dp)
                        .clickable { pick(song) }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        YtCoverThumb(song)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(ytDisplayTitle(song.title), color = Mat.Cream, fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp, maxLines = 2)
                            // V29 plain label on variant rows
                            // (Live / Remix / Cover / ...) so the
                            // player sees what a row is before
                            // tapping; official rows stay clean
                            Text(listOf(ytDisplayArtist(song.artist), song.album,
                                song.durationText,
                                ytVariantLabel(song).orEmpty())
                                .filter { it.isNotBlank() }.joinToString("  ·  "),
                                color = Mat.Cream.copy(alpha = .85f), fontSize = 12.sp,
                                maxLines = 2)
                        }
                        when {
                            inLibrary -> GameChip("In library", selected = true, iconKind = "check") {}
                            resolving?.videoId == song.videoId ->
                                Text("…", color = Mat.Rose, fontSize = 18.sp)
                            else -> ChunkyIcon("chevR", Mat.Rose, 22.dp)
                        }
                    }
                }
                }
            }
        }

        // exact-size confirm before any audio data is spent
        confirm?.let { stream ->
            val chosen = stream.formats.maxByOrNull { it.bitrate } ?: stream.formats.first()
            GameDialog(onDismiss = { confirm = null }) {
                Text("DOWNLOAD SONG?", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 21.sp,
                    letterSpacing = 1.sp)
                Spacer(Modifier.height(8.dp))
                Text(ytDisplayTitle(stream.song.title), color = Mat.Cream, fontWeight = FontWeight.Medium,
                    fontSize = 16.sp)
                Text(ytDisplayArtist(stream.song.artist), color = Mat.Cream.copy(alpha = .85f), fontSize = 13.sp)
                ytVariantLabel(stream.song)?.let { label ->
                    Text(label, color = Mat.Rose, fontFamily = Display,
                        fontSize = 12.sp, letterSpacing = 2.sp,
                        modifier = Modifier.padding(top = 4.dp))
                }
                Spacer(Modifier.height(12.dp))
                Text("${fmtMb(chosen.bytes)}" +
                    if (stream.song.durationText.isNotBlank()) "  ·  ${stream.song.durationText}" else "",
                    color = Mat.Rose, fontFamily = Display, fontSize = 18.sp)
                if (metered) Text("Metered connection",
                    color = if (Mat.light) Color(0xFF8A5F00) else Color(0xFFFFD166), fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp))
                // V24: low-storage warning before the download starts
                val free = freeBytes(songDir(ctx))
                val refusal = when {
                    chosen.bytes > MAX_FILE_BYTES -> "File too large — over 150 MB"
                    stream.lengthSec > YT_MAX_SEC -> "Song too long — over 10 minutes"
                    free < chosen.bytes + 8L * 1024 * 1024 -> "Not enough storage"
                    else -> null
                }
                if (refusal != null) Text(refusal, color = if (Mat.light) Color(0xFFFFD166) else Color(0xFFFF8A8A),
                    fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp), maxLines = 2)
                else if (lowStorage(songDir(ctx), chosen.bytes))
                    Text("Low storage — ${fmtMbPlain(free)} free",
                        color = if (Mat.light) Color(0xFF8A5F00) else Color(0xFFFFD166), fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp), maxLines = 2)
                Spacer(Modifier.height(16.dp))
                if (refusal == null) GameButton("Download ${fmtMb(chosen.bytes)}", Modifier.fillMaxWidth(),
                    iconKind = "cassette") { startDownload(stream) }
                Spacer(Modifier.height(8.dp))
                GameButton("Cancel", Modifier.fillMaxWidth(), color = Mat.PanelHi,
                    textColor = Mat.Cream) { confirm = null }
            }
        }

        // download progress + cancel
        downloading?.let { stream ->
            GameDialog(onDismiss = { }) {
                Text("DOWNLOADING", color = Mat.Cream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 21.sp,
                    letterSpacing = 1.sp)
                Spacer(Modifier.height(8.dp))
                Text(ytDisplayTitle(stream.song.title), color = Mat.Cream, fontWeight = FontWeight.Medium,
                    fontSize = 15.sp)
                Text(ytDisplayArtist(stream.song.artist), color = Mat.Cream.copy(alpha = .85f), fontSize = 12.sp)
                Spacer(Modifier.height(16.dp))
                Box(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp))
                    .background(Mat.Cream.copy(alpha = .18f))) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(12.dp)
                        .clip(RoundedCornerShape(6.dp)).background(Mat.BurgundyHi))
                }
                Spacer(Modifier.height(8.dp))
                Text(progressText, color = Mat.Rose, fontSize = 12.sp)
                Spacer(Modifier.height(16.dp))
                GameButton("Cancel download", Modifier.fillMaxWidth(), color = Mat.PanelHi,
                    textColor = Mat.Cream, iconKind = "x") { cancelFlag.set(true) }
            }
        }
    }
}
