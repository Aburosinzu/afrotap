package com.afrotap.app

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * V17 genre. Source priority per song:
 * embedded file tag > MusicBrainz recording genres > MusicBrainz artist
 * genres > Wikipedia infobox > Unknown. MusicBrainz search responses carry
 * tags but no genres, so genre is search -> MBID -> lookup inc=genres+tags.
 * Every raw label goes through the canonical table and the primary is
 * picked by specificity, never [0] blindly (Aṣa's tags start with
 * "nigeria"). One shared >=1.1s MusicBrainz queue (facts use it too via
 * v13HttpGet), 503 backoff, and a 503/offline is never negative-cached.
 */
class GenreInfo(val canonical: String, val raw: List<String>, val source: String, val secondary: String? = null)

private val GENRE_MAP: List<Pair<String, List<String>>> = listOf(
    "Amapiano" to listOf("amapiano", "afropiano", "private school piano", "3-step", "3 step"),
    "Afrobeat" to listOf("afrobeat"),
    "Gospel" to listOf("gospel", "contemporary gospel", "worship", "christian"),
    "Highlife & Roots" to listOf("highlife", "fuji", "juju", "apala", "palm-wine", "palm wine", "waka", "sakara",
        "soukous", "rumba", "makossa", "ndombolo", "bikutsi", "mbalax", "zouglou", "taarab", "african roots"),
    // V41: the broad African labels sources actually emit
    // ("african music", "afro", "naija"...) are Afrobeats here,
    // never a bucket called Other. Specific labels above/below
    // still outrank them by specificity when both are present.
    "Afrobeats" to listOf("afrobeats", "afro beats", "afro-beats", "afro-fusion", "afrofusion", "afropop", "afro-pop",
        "african popular music", "african pop", "african music", "afro music", "afro swing", "afroswing",
        "naija pop", "naija", "nigerian pop", "ghanaian pop", "afro pop", "afro", "bongo flava",
        "genge", "azonto", "afro vibes", "african dance music"),
    "Reggae / Dancehall" to listOf("reggae", "dancehall", "afro-dancehall", "afro dancehall", "afro reggae",
        "ragga", "dub", "roots reggae", "reggaeton"),
    "Hip-Hop" to listOf("hip hop", "hip-hop", "hip hop music", "pop rap", "rap", "rap music", "trap", "drill", "grime",
        "conscious hip hop", "gangsta rap", "boom bap", "afro trap", "afrotrap"),
    "R&B / Soul" to listOf("r&b", "contemporary r&b", "soul", "soul music", "neo soul", "afro-soul", "afro soul",
        "quiet storm", "rhythm and blues", "rnb", "urban contemporary"),
    "Dance" to listOf("house", "afro house", "deep house", "edm", "dance", "gqom", "kwaito",
        "coupe-decale", "kuduro", "electronic", "techno", "trance", "dubstep", "drum and bass",
        "kizomba", "zouk", "salsa", "bachata", "latin dance", "club"),
    "Alte / Alternative" to listOf("alte", "alternative", "indie", "folk", "folk music", "jazz",
        "afro-jazz", "afro jazz", "world", "world music", "rock", "alternative rock", "indie rock", "metal",
        "punk", "blues", "country", "classical", "ambient", "singer-songwriter", "ethio-jazz", "traditional"),
    "Pop" to listOf("pop", "pop music", "indie pop", "dance-pop", "electropop", "bedroom pop",
        "synth-pop", "k-pop", "latin pop", "teen pop"),
)

private val GENRE_SPECIFICITY = mapOf(
    "Amapiano" to 90, "Afrobeat" to 90, "Gospel" to 90, "Highlife & Roots" to 90,
    "Afrobeats" to 80, "Reggae / Dancehall" to 75, "Hip-Hop" to 70, "R&B / Soul" to 70,
    "Dance" to 65, "Alte / Alternative" to 50, "Pop" to 40,
)

private val GENRE_JUNK = setOf(
    "nigeria", "nigerian", "nigerian music", "ghana", "ghanaian", "south africa",
    "south african", "africa", "african", "lagos", "music", "song", "songs",
    // V41: bucket words are not genres — never shown, never a favourite
    "other", "unknown", "misc", "miscellaneous", "various", "genre",
    "untagged", "none", "general",
)

fun genreNorm(s: String): String =
    java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("""\p{Mn}+"""), "")
        .replace(Regex("""\s+"""), " ").trim()

/** Canonical genre for one raw label, or null for junk/unmapped. */
fun canonicalGenre(raw: String): String? {
    val n = genreNorm(raw)
    if (n.isEmpty() || n in GENRE_JUNK || n.all { it.isDigit() }) return null
    for ((canonical, labels) in GENRE_MAP) if (n in labels) return canonical
    // contained match for compound labels ("afrobeats / pop", "nigerian hip hop")
    for ((canonical, labels) in GENRE_MAP)
        if (labels.any { it.length >= 4 && n.contains(it) }) return canonical
    return null
}

/** A real unmapped label, tidied for display ("bongo  flava" -> "Bongo Flava"). */
fun genreTitleCase(raw: String): String =
    raw.trim().replace(Regex("""\s+"""), " ").split(" ").joinToString(" ") { w ->
        if (w.length <= 4 && w.all { it.isUpperCase() || it == '&' }) w
        else w.split("-").joinToString("-") { p ->
            p.lowercase().replaceFirstChar { it.uppercase() } }
    }

/**
 * Pick primary (+secondary) canonical from raw labels by specificity.
 * V41: there is no "Other". An unmapped but real label keeps its
 * own title-cased name; only junk/bucket labels yield null.
 */
fun pickGenre(rawLabels: List<String>, source: String): GenreInfo? {
    val mapped = rawLabels.mapNotNull { raw ->
        canonicalGenre(raw)?.let { it to raw.trim() }
    }.distinctBy { it.first }
    if (mapped.isEmpty()) {
        val usable = rawLabels.map { it.trim() }.filter {
            it.length >= 2 && genreNorm(it) !in GENRE_JUNK && !it.all { ch -> ch.isDigit() }
        }
        val first = usable.firstOrNull() ?: return null
        return GenreInfo(genreTitleCase(first), usable, source)
    }
    val sorted = mapped.sortedByDescending { GENRE_SPECIFICITY[it.first] ?: 0 }
    return GenreInfo(sorted[0].first, rawLabels.map { it.trim() }.filter { it.isNotEmpty() },
        source, sorted.getOrNull(1)?.first)
}

// ---- storage ------------------------------------------------------------

private fun genreEpochDay() = System.currentTimeMillis() / 86400000L

private fun storeGenre(sp: SharedPreferences, key: String, info: GenreInfo) {
    val raw = info.raw.joinToString(",") { it.replace("|", " ").replace(",", " ") }
    sp.edit().putString(key, "${info.canonical}|$raw|${info.source}|${genreEpochDay()}" +
        (info.secondary?.let { "|$it" } ?: "")).apply()
}

private fun readGenre(sp: SharedPreferences, key: String): GenreInfo? {
    val v = sp.getString(key, null) ?: return null
    val parts = v.split("|")
    if (parts.size < 4 || parts[0].isEmpty() || parts[0] == "Unknown") return null
    val raw = parts[1].split(",").map { it.trim() }.filter { it.isNotEmpty() }
    // V41: a stored "Other" from before the fix re-derives from
    // its raw labels (real name or nothing), so existing
    // libraries heal without a re-lookup.
    if (genreNorm(parts[0]) == "other") return pickGenre(raw, parts[2])
    return GenreInfo(parts[0], raw, parts[2],
        parts.getOrNull(4)?.takeIf { genreNorm(it) != "other" })
}

fun artistGenreKey(artist: String) = "genre_artist_" + genreNorm(artist).replace(" ", "_")

/** Stored genre for a song (song cache, then artist cache). No network. */
fun genreOf(sp: SharedPreferences, fileName: String, artist: String = ""): GenreInfo? =
    readGenre(sp, "genre_$fileName")
        ?: if (artist.isNotBlank()) readGenre(sp, artistGenreKey(firstArtist(artist))) else null

fun firstArtist(artist: String): String =
    artist.split(Regex("""(?i)\s*(,|&|\band\b|\bx\b|/|feat\.?|ft\.?)\s*"""))
        .firstOrNull()?.trim().orEmpty().ifEmpty { artist.trim() }

// ---- shared MusicBrainz queue ------------------------------------------

private val mbLock = Any()
private var mbLastCallAt = 0L

class MbResult(val code: Int, val body: String?)

/**
 * One MusicBrainz GET through the shared queue: >=1.1s between calls
 * app-wide, 503 retried with backoff (1s, 3s). Code -1 = network failure.
 * Callers must treat 503/-1 as "try later", never as "no genre".
 */
fun mbHttpGet(url: String): MbResult {
    var attempt = 0
    while (true) {
        val result = synchronized(mbLock) {
            val wait = 1100L - (System.currentTimeMillis() - mbLastCallAt)
            if (wait > 0) Thread.sleep(wait)
            mbLastCallAt = System.currentTimeMillis()
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 5000; conn.readTimeout = 6000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "AfroTap/1.0 (Android rhythm game)")
                conn.setRequestProperty("Accept", "application/json")
                val code = conn.responseCode
                val body = if (code == 200) conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } else null
                conn.disconnect()
                MbResult(code, body)
            } catch (e: Exception) {
                MbResult(-1, null)
            }
        }
        if (result.code != 503 || attempt >= 2) return result
        Thread.sleep(if (attempt == 0) 1000L else 3000L)
        attempt++
    }
}

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

private fun genreLabelsOf(obj: JSONObject): List<String> {
    val out = ArrayList<String>()
    for (key in listOf("genres", "tags")) {
        val arr = obj.optJSONArray(key) ?: continue
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optInt("count", 1) <= 0) continue
            val name = item.optString("name").trim()
            if (name.isNotEmpty() && name !in out) out.add(name)
        }
    }
    return out
}

/** Recording search -> MBID -> lookup inc=genres+tags. Null = no genre
 *  found; transient failure is reported via [transient]. */
private fun mbRecordingGenre(
    title: String, artist: String, transient: java.util.concurrent.atomic.AtomicBoolean,
): GenreInfo? {
    if (title.isBlank()) return null
    val q = if (artist.isNotBlank())
        "recording:\"${title.replace("\"", "")}\" AND artist:\"${artist.replace("\"", "")}\""
    else "recording:\"${title.replace("\"", "")}\""
    val search = mbHttpGet("https://musicbrainz.org/ws/2/recording/?query=${enc(q)}&fmt=json&limit=5")
    if (search.code == 503 || search.code == -1) { transient.set(true); return null }
    val recs = try { JSONObject(search.body ?: return null).optJSONArray("recordings") }
        catch (e: Exception) { null } ?: return null
    for (i in 0 until recs.length()) {
        val rec = recs.optJSONObject(i) ?: continue
        if (rec.optInt("score", 0) < 90) continue
        if (!genreTitleMatches(title, rec.optString("title"))) continue
        val mbid = rec.optString("id").ifEmpty { continue }
        val lookup = mbHttpGet("https://musicbrainz.org/ws/2/recording/$mbid?inc=genres+tags&fmt=json")
        if (lookup.code == 503 || lookup.code == -1) { transient.set(true); return null }
        val obj = try { JSONObject(lookup.body ?: return null) } catch (e: Exception) { null } ?: return null
        pickGenre(genreLabelsOf(obj), "musicbrainz")?.let { return it }
        return null // matched recording has no genre; artist level may
    }
    return null
}

private fun genreTitleMatches(want: String, got: String): Boolean {
    val a = genreNorm(want); val b = genreNorm(got)
    if (a.isEmpty() || b.isEmpty()) return false
    if (a == b || a in b || b in a) return true
    val ta = a.split(" ").filter { it.length > 1 }.toSet()
    val tb = b.split(" ").filter { it.length > 1 }.toSet()
    if (ta.isEmpty() || tb.isEmpty()) return false
    val (small, big) = if (ta.size <= tb.size) ta to tb else tb to ta
    return small.all { it in big }
}

/** Artist search -> MBID (score/country guarded) -> lookup inc=genres+tags. */
private fun mbArtistGenre(
    artist: String, transient: java.util.concurrent.atomic.AtomicBoolean,
): GenreInfo? {
    val first = firstArtist(artist)
    if (first.isBlank()) return null
    val q = "artist:\"${first.replace("\"", "")}\""
    val search = mbHttpGet("https://musicbrainz.org/ws/2/artist/?query=${enc(q)}&fmt=json&limit=5")
    if (search.code == 503 || search.code == -1) { transient.set(true); return null }
    val artists = try { JSONObject(search.body ?: return null).optJSONArray("artists") }
        catch (e: Exception) { null } ?: return null
    var bestId: String? = null; var bestRank = -1
    for (i in 0 until artists.length()) {
        val a = artists.optJSONObject(i) ?: continue
        val score = a.optInt("score", 0)
        if (score < 95) continue
        if (!genreTitleMatches(first, a.optString("name"))) continue
        var rank = score
        val country = a.optString("country")
        val area = a.optJSONObject("area")?.optString("name").orEmpty()
        if (country == "NG" || area.contains("Nigeria", true) || area.contains("Lagos", true)) rank += 10
        if (a.optString("disambiguation").contains("Nigerian", true)) rank += 5
        if (rank > bestRank) { bestRank = rank; bestId = a.optString("id").ifEmpty { null } }
    }
    val mbid = bestId ?: return null
    val lookup = mbHttpGet("https://musicbrainz.org/ws/2/artist/$mbid?inc=genres+tags&fmt=json")
    if (lookup.code == 503 || lookup.code == -1) { transient.set(true); return null }
    val obj = try { JSONObject(lookup.body ?: return null) } catch (e: Exception) { null } ?: return null
    return pickGenre(genreLabelsOf(obj), "musicbrainz")
}

/** Wikipedia infobox genre for the artist (fallback). */
private fun wikiInfoboxGenre(
    artist: String, transient: java.util.concurrent.atomic.AtomicBoolean,
): GenreInfo? {
    val first = firstArtist(artist)
    if (first.isBlank()) return null
    fun parsePage(page: String): GenreInfo? {
        val url = "https://en.wikipedia.org/w/api.php?action=parse&prop=wikitext&section=0" +
            "&format=json&redirects=1&page=${enc(page)}"
        val json = plainHttpGet(url)
        if (json == null) { transient.set(true); return null }
        val text = try {
            JSONObject(json).optJSONObject("parse")?.optJSONObject("wikitext")?.optString("*").orEmpty()
        } catch (e: Exception) { "" }
        if (text.isEmpty()) return null
        val line = text.lines().firstOrNull {
            it.trim().startsWith("|") && genreNorm(it.substringBefore("=")).contains("genre")
        } ?: return null
        val value = line.substringAfter("=", "")
        val labels = ArrayList<String>()
        Regex("""\[\[([^\]|]+)(?:\|([^\]]+))?]]""").findAll(value).forEach { m ->
            labels.add((m.groupValues[2].ifEmpty { m.groupValues[1] }).trim())
        }
        if (labels.isEmpty()) {
            value.replace(Regex("""\{\{[^}]*}}"""), " ")
                .split(Regex("""[,/]""")).map { it.trim() }
                .filter { it.isNotEmpty() }.forEach { labels.add(it) }
        }
        return pickGenre(labels, "wikipedia")
    }
    parsePage(first)?.let { return it }
    // exact title missed: search for the musician page
    val searchJson = plainHttpGet(
        "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=" +
            "${enc("$first musician singer")}&srlimit=5&format=json") ?: run {
        transient.set(true); return null
    }
    val hits = try {
        JSONObject(searchJson).optJSONObject("query")?.optJSONArray("search")
    } catch (e: Exception) { null } ?: return null
    for (i in 0 until hits.length()) {
        val page = hits.optJSONObject(i)?.optString("title").orEmpty()
        if (page.isEmpty() || !genreTitleMatches(first, page.substringBefore(" (").trim())) continue
        parsePage(page)?.let { return it }
    }
    return null
}

private fun plainHttpGet(url: String): String? = try {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 5000; conn.readTimeout = 6000
    conn.instanceFollowRedirects = true
    conn.setRequestProperty("User-Agent", "AfroTap/1.0 (Android rhythm game)")
    conn.setRequestProperty("Accept", "application/json")
    if (conn.responseCode != 200) { conn.disconnect(); null }
    else conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }.also { conn.disconnect() }
} catch (e: Exception) { null }

/** Embedded genre tag from the file itself — free and offline. */
fun embeddedGenre(f: File): GenreInfo? {
    val r = MediaMetadataRetriever()
    val raw = try {
        r.setDataSource(f.absolutePath)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE).orEmpty()
    } catch (e: Exception) { "" } finally { try { r.release() } catch (e: Exception) {} }
    if (raw.isBlank()) return null
    // ID3 numeric genre "(17)" and friends
    val numeric = Regex("""^\((\d+)\)$""").matchEntire(raw.trim())?.groupValues?.get(1)?.toIntOrNull()
    val label = when (numeric) {
        7 -> "Hip-Hop"; 8 -> "Jazz"; 13 -> "Pop"; 14 -> "R&B"; 17 -> "Rock"
        18 -> "Techno"; 32 -> "Classical"; 38 -> "Gospel"; 52 -> "Electronic"
        125 -> "Dance"; 146 -> "Indie"; null -> raw; else -> return null
    }
    val labels = label.split(Regex("""[/;,]""")).map { it.trim() }.filter { it.isNotEmpty() }
    return pickGenre(labels, "tag")
}

private fun genreOnline(ctx: Context): Boolean = try {
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
    val caps = cm.getNetworkCapabilities(cm.activeNetwork)
    caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
} catch (e: Exception) { true }

sealed class GenreResult {
    class Found(val info: GenreInfo) : GenreResult()
    object Unknown : GenreResult()      // looked, nothing found (negative-cached 14d)
    object Transient : GenreResult()    // offline / 503 — try later, no negative cache
}

/**
 * Resolve and cache one song's genre. Blocking — call off the main thread.
 * [force] bypasses the 14-day unknown cache (tap-to-retry).
 */
fun resolveGenre(
    ctx: Context, sp: SharedPreferences, file: File,
    title: String, artist: String, force: Boolean = false,
): GenreResult {
    genreOf(sp, file.name, artist)?.let { return GenreResult.Found(it) }
    if (!force) {
        val cached = sp.getString("genre_${file.name}", null)?.split("|")
        if (cached != null && cached.size >= 4 && cached[0] == "Unknown") {
            val day = cached[3].toLongOrNull() ?: 0L
            if (genreEpochDay() - day < 14) return GenreResult.Unknown
        }
    }
    embeddedGenre(file)?.let {
        storeGenre(sp, "genre_${file.name}", it)
        return GenreResult.Found(it)
    }
    if (!genreOnline(ctx)) return GenreResult.Transient
    val transient = java.util.concurrent.atomic.AtomicBoolean(false)
    val cleanTitle = title.replace(Regex("""(?i)\b(feat\.?|ft\.?|featuring)\b.*$"""), "").trim()
    mbRecordingGenre(cleanTitle, firstArtist(artist), transient)?.let {
        storeGenre(sp, "genre_${file.name}", it)
        return GenreResult.Found(it)
    }
    // artist cache before spending another lookup on the same artist
    if (artist.isNotBlank()) readGenre(sp, artistGenreKey(firstArtist(artist)))?.let {
        storeGenre(sp, "genre_${file.name}", it)
        return GenreResult.Found(it)
    }
    val artistGenre = mbArtistGenre(artist, transient) ?: wikiInfoboxGenre(artist, transient)
    if (artistGenre != null) {
        if (artist.isNotBlank()) storeGenre(sp, artistGenreKey(firstArtist(artist)), artistGenre)
        storeGenre(sp, "genre_${file.name}", artistGenre)
        return GenreResult.Found(artistGenre)
    }
    if (transient.get()) return GenreResult.Transient
    sp.edit().putString("genre_${file.name}", "Unknown||none|${genreEpochDay()}").apply()
    return GenreResult.Unknown
}

/**
 * Lazy backfill: embedded tags for everything (free), then at most
 * [maxOnlineArtists] online artist resolutions this session. Blocking.
 */
fun genreBackfill(ctx: Context, sp: SharedPreferences, files: List<File>, maxOnlineArtists: Int = 5) {
    var onlineUsed = 0
    val seenArtists = HashSet<String>()
    for (f in files) {
        val (title, artist) = songInfo(ctx, f)
        if (genreOf(sp, f.name, artist) != null) continue
        embeddedGenre(f)?.let { storeGenre(sp, "genre_${f.name}", it); continue }
        val key = genreNorm(firstArtist(artist))
        if (key.isEmpty() || key in seenArtists) continue
        if (onlineUsed >= maxOnlineArtists) continue
        seenArtists.add(key); onlineUsed++
        resolveGenre(ctx, sp, f, title, artist)
    }
}

/** Genre counts across the library (stored genres only, no network). */
fun genreCounts(sp: SharedPreferences, files: List<File>, info: (File) -> Pair<String, String>): List<Pair<String, Int>> {
    val counts = HashMap<String, Int>()
    for (f in files) {
        val g = genreOf(sp, f.name, info(f).second) ?: continue
        if (genreNorm(g.canonical) in GENRE_JUNK) continue // never Other
        counts[g.canonical] = (counts[g.canonical] ?: 0) + 1
    }
    return counts.entries.map { it.key to it.value }
        .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
}

/**
 * Song-card genre row: visible looking-up / chips / no-genre-yet states,
 * tap to retry. Immediate lookup on open (lazy backfill covers the rest).
 */
@Composable fun GenreRow(sp: SharedPreferences, f: File, title: String, artist: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var attempt by remember(f.name) { mutableIntStateOf(0) }
    var state by remember(f.name) { mutableStateOf<GenreResult?>(null) }
    LaunchedEffect(f.name, attempt) {
        state = null
        state = withContext(Dispatchers.IO) {
            resolveGenre(ctx, sp, f, title, artist, force = attempt > 0)
        }
    }
    Spacer(Modifier.padding(top = 14.dp))
    Text("GENRE", color = Mat.Cream.copy(alpha = .92f), fontWeight = FontWeight.Medium,
        fontSize = 11.sp, letterSpacing = 1.sp)
    Spacer(Modifier.padding(top = 6.dp))
    when (val s = state) {
        null -> Text("Looking it up…", color = Mat.Cream.copy(alpha = .75f), fontSize = 12.sp)
        is GenreResult.Found -> Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GameChip(s.info.canonical, selected = true, iconKind = "cassette") {}
            s.info.secondary?.let { GameChip(it, selected = false) {} }
            val rawShown = s.info.raw.filter {
                genreNorm(it) != genreNorm(s.info.canonical) && genreNorm(it) !in GENRE_JUNK }.take(2)
            rawShown.forEach { GameChip(it, selected = false) {} }
        }
        GenreResult.Unknown -> Text(
            "No genre yet — tap to retry", color = Mat.Cream.copy(alpha = .8f), fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().clickable { attempt++ }.padding(vertical = 4.dp))
        GenreResult.Transient -> Text(
            "Couldn't look it up — tap to try again", color = Mat.Cream.copy(alpha = .8f),
            fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().clickable { attempt++ }.padding(vertical = 4.dp))
    }
}
