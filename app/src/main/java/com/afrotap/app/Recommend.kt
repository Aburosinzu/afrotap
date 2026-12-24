package com.afrotap.app

import android.content.SharedPreferences
import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random

/**
 * V28 shared recommendation diversity for Discover + Find Songs.
 *
 * One rule set both surfaces use, so neither collapses to the same
 * two library artists every open:
 *  - hard cap of one pick per artist in any one deck/list;
 *  - weighted sampling (affinity still matters, order rotates);
 *  - recently shown picks are persisted and excluded while enough
 *    fresh alternatives exist, then only deprioritised;
 *  - genre neighbours + similar-artist seeds widen the pool beyond
 *    the library instead of re-serving it.
 * Keys are normalised title|artist (or q:<query> for search seeds),
 * stored with a timestamp in one capped pref. No network here.
 */
object RecRotation {
    private const val PREF = "rec_seen_v1"
    private const val CAP = 160
    private const val TTL_MS = 14L * 24 * 3600 * 1000

    fun songKey(title: String, artist: String): String =
        "s:" + normSongTitle(title) + "|" + genreNorm(firstArtist(artist))

    fun queryKey(query: String): String = "q:" + query.trim().lowercase()

    fun artistKey(artist: String): String = genreNorm(firstArtist(artist))

    /** key -> shown-at millis, newest last, expired dropped. */
    fun seen(sp: SharedPreferences): Map<String, Long> {
        val now = System.currentTimeMillis()
        val raw = runCatching { sp.getString(PREF, "") }.getOrNull().orEmpty()
        val out = LinkedHashMap<String, Long>()
        for (line in raw.split('\n')) {
            val i = line.lastIndexOf('|')
            if (i <= 0) continue
            val ts = line.substring(i + 1).toLongOrNull() ?: continue
            if (now - ts <= TTL_MS) out[line.substring(0, i)] = ts
        }
        return out
    }

    /** Record picks as shown now (called when a deck/list lands). */
    @Synchronized
    fun markShown(sp: SharedPreferences, keys: Collection<String>) {
        val clean = keys.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return
        val now = System.currentTimeMillis()
        val map = LinkedHashMap(seen(sp))
        for (k in clean) { map.remove(k); map[k] = now }
        while (map.size > CAP) map.remove(map.keys.first())
        runCatching {
            sp.edit().putString(
                PREF, map.entries.joinToString("\n") { "${it.key}|${it.value}" },
            ).apply()
        }
    }

    /** 0 = never shown, ~1 = shown just now, decaying over ~3 days. */
    fun recency(sp: SharedPreferences, key: String, seen: Map<String, Long>): Double {
        val ts = seen[key] ?: return 0.0
        val ageH = (System.currentTimeMillis() - ts) / 3600000.0
        return 1.0 / (1.0 + ageH / 24.0)
    }
}

/** Adjacent sounds: where a listener of one genre plausibly goes next. */
private val GENRE_NEIGHBOURS: Map<String, List<String>> = mapOf(
    "Afrobeats" to listOf("Amapiano", "Afrobeat", "Dancehall", "Alte / Alternative"),
    "Amapiano" to listOf("Dance", "Afrobeats", "Highlife & Roots"),
    "Afrobeat" to listOf("Highlife & Roots", "Afrobeats", "Alte / Alternative"),
    "Highlife & Roots" to listOf("Afrobeat", "Gospel", "Alte / Alternative"),
    "Hip-Hop" to listOf("R&B / Soul", "Alte / Alternative", "Afrobeats"),
    "R&B / Soul" to listOf("Alte / Alternative", "Hip-Hop", "Pop"),
    "Alte / Alternative" to listOf("R&B / Soul", "Afrobeats", "Hip-Hop"),
    "Reggae / Dancehall" to listOf("Afrobeats", "Dance", "Hip-Hop"),
    "Dance" to listOf("Amapiano", "Afrobeats", "Pop"),
    "Gospel" to listOf("R&B / Soul", "Highlife & Roots", "Pop"),
    "Pop" to listOf("Afrobeats", "R&B / Soul", "Dance"),
)

fun genreNeighbours(genre: String): List<String> =
    GENRE_NEIGHBOURS[genre].orEmpty()
        .map { if (it == "Dancehall") "Reggae / Dancehall" else it }
        .distinct().filter { it != genre }

/**
 * V30 genre seed artists: a genre recommendation searches a
 * real (Nigerian-first) artist, never the bare genre word.
 * "Alte" alone returned German "Alte" (old) songs and "Reggae
 * new songs" topped radio/mix uploads; an artist search returns
 * that artist's official album/Topic tracks, which the strict
 * recommendation filter then keeps clean. Amapiano/Dance keep
 * their South African core alongside Nigerian names — that is
 * where the sound lives.
 */
private val GENRE_SEED_ARTISTS: Map<String, List<String>> = mapOf(
    "Afrobeats" to listOf("Wizkid", "Davido", "Burna Boy", "Tems",
        "Ayra Starr", "Rema", "Asake", "Fireboy DML", "Omah Lay",
        "Joeboy", "CKay", "Victony", "Kizz Daniel", "BNXN"),
    "Amapiano" to listOf("Kabza De Small", "DJ Maphorisa",
        "Tyler ICU", "Uncle Waffles", "Focalistic", "Young Stunna",
        "Musa Keys", "Vigro Deep", "Asake", "Seyi Vibez"),
    "Afrobeat" to listOf("Fela Kuti", "Seun Kuti", "Femi Kuti",
        "Tony Allen", "Lagbaja", "Orlando Julius", "Made Kuti"),
    "Highlife & Roots" to listOf("Oliver De Coque",
        "Chief Stephen Osita Osadebe", "Victor Uwaifo",
        "Rex Lawson", "Ebenezer Obey", "King Sunny Ade",
        "Flavour", "Umu Obiligbo", "The Cavemen."),
    "Gospel" to listOf("Mercy Chinwo", "Sinach", "Nathaniel Bassey",
        "Moses Bliss", "Dunsin Oyekan", "Tope Alabi",
        "Frank Edwards", "Ada Ehi", "Judikay", "Tim Godfrey"),
    "Reggae / Dancehall" to listOf("Patoranking", "Timaya",
        "Majek Fashek", "Ras Kimono", "Cynthia Morgan",
        "Evi Edna Ogholi", "Daniel Wilson", "Blackky",
        "Stonebwoy", "Burna Boy"),
    "Hip-Hop" to listOf("M.I Abaga", "Falz", "Odumodublvck",
        "Vector", "Blaqbonez", "Ladipoe", "Reminisce", "Olamide",
        "Phyno", "Erigga", "PsychoYP", "Ycee"),
    "R&B / Soul" to listOf("Tems", "Nonso Amadi", "Mannywellz",
        "Tay Iwar", "Lady Donli", "Johnny Drille", "Ric Hassani",
        "Wurld", "Chike", "Simi", "Fireboy DML"),
    "Alte / Alternative" to listOf("Odunsi The Engine",
        "Cruel Santino", "Lady Donli", "Tay Iwar", "Show Dem Camp",
        "BOJ", "Ajebutter22", "Falana", "Nonso Amadi", "Wurld",
        "SGaWD", "Deto Black", "Brazy", "Tems"),
    "Dance" to listOf("Sarz", "DJ Spinall", "DJ Neptune",
        "DJ Tunez", "Major League DJz", "Kabza De Small",
        "Uncle Waffles", "Musa Keys"),
    "Pop" to listOf("Ayra Starr", "Rema", "CKay", "Joeboy",
        "Fireboy DML", "Omah Lay", "Victony", "Shallipopi",
        "Kizz Daniel", "Ruger", "BNXN", "Young Jonn"),
)

fun genreSeedArtists(genre: String): List<String> =
    GENRE_SEED_ARTISTS[genre].orEmpty()

/**
 * Pick one seed artist for a genre row: artists already in the
 * library and [exclude]d names go last, recently shown seeds
 * rotate out (shared RecRotation), so each open can land on a
 * different real artist. Null only for an unseeded genre.
 */
fun pickGenreSeedArtist(
    sp: SharedPreferences, genre: String,
    libraryArtists: Set<String>, exclude: Set<String> = emptySet(),
): String? {
    val seeds = genreSeedArtists(genre)
    if (seeds.isEmpty()) return null
    val excluded = exclude.map { RecRotation.artistKey(it) }.toSet()
    val fresh = seeds.filter {
        RecRotation.artistKey(it) !in libraryArtists &&
            RecRotation.artistKey(it) !in excluded
    }
    val pool = fresh.ifEmpty {
        seeds.filter { RecRotation.artistKey(it) !in excluded }
    }.ifEmpty { seeds }
    return diversePicks(sp, pool, limit = 1,
        key = { RecRotation.queryKey(it) },
        artist = { it },
        weight = { 1.0 }).firstOrNull()
}

/**
 * Diverse order for one recommendation list: weighted sampling
 * without replacement, one per artist (hard cap), recently shown
 * excluded while at least [limit] fresh picks exist and otherwise
 * pushed down by recency. [weight] is affinity (>0); [key] is the
 * rotation key; [artist] the raw artist name.
 */
fun <T> diversePicks(
    sp: SharedPreferences,
    items: List<T>,
    limit: Int,
    seed: Long = System.nanoTime(),
    key: (T) -> String,
    artist: (T) -> String,
    weight: (T) -> Double,
): List<T> {
    if (items.isEmpty() || limit <= 0) return emptyList()
    val seen = RecRotation.seen(sp)
    val rnd = Random(seed)
    // Efraimidis–Spirakis weighted sampling key, recency-discounted.
    fun score(item: T): Double {
        val w = weight(item).coerceAtLeast(0.01) *
            (1.0 - 0.85 * RecRotation.recency(sp, key(item), seen))
        val u = rnd.nextDouble().coerceIn(1e-9, 1.0)
        return ln(u) / w
    }
    val ranked = items.map { it to score(it) }.sortedByDescending { it.second }
    val fresh = ranked.filter { key(it.first) !in seen }
    // Exclude recently shown outright when the fresh pool can fill
    // the list; a thin pool still rotates via the recency discount.
    val pool = if (fresh.map { RecRotation.artistKey(artist(it.first)) }
            .distinct().size >= limit) fresh else ranked
    val out = ArrayList<T>()
    val usedArtists = HashSet<String>()
    val usedKeys = HashSet<String>()
    for ((item, _) in pool) {
        if (out.size >= limit) break
        val a = RecRotation.artistKey(artist(item))
        if (a.isNotEmpty() && !usedArtists.add(a)) continue
        if (!usedKeys.add(key(item))) continue
        out.add(item)
    }
    return out
}

/**
 * V31 feed picks: like [diversePicks] but a section may carry up
 * to [perArtist] songs by one artist (a 30-song Find Songs feed
 * cannot be one-per-artist from a handful of hidden seeds).
 * Recently shown picks rank behind every fresh pick, so closing
 * and reopening the feed visibly refreshes while the pool is
 * deep enough; shown picks only backfill a thin pool, still in
 * weighted order. [existingArtistCounts] (keys already passed
 * through [RecRotation.artistKey]) lets a backfill pass honour
 * the same per-artist cap as the first pass.
 */
fun <T> cappedDiversePicks(
    sp: SharedPreferences,
    items: List<T>,
    limit: Int,
    perArtist: Int,
    existingArtistCounts: Map<String, Int> = emptyMap(),
    seed: Long = System.nanoTime(),
    key: (T) -> String,
    artist: (T) -> String,
    weight: (T) -> Double,
): List<T> {
    if (items.isEmpty() || limit <= 0 || perArtist <= 0) return emptyList()
    val seen = RecRotation.seen(sp)
    val rnd = Random(seed)
    fun score(item: T): Double {
        val w = weight(item).coerceAtLeast(0.01)
        val u = rnd.nextDouble().coerceIn(1e-9, 1.0)
        return ln(u) / w
    }
    // Fresh first (the refresh), weighted order inside each tier.
    val ranked = items.map { it to score(it) }.sortedWith(
        compareBy<Pair<T, Double>> { if (key(it.first) in seen) 1 else 0 }
            .thenByDescending { it.second })
    val out = ArrayList<T>()
    val counts = HashMap(existingArtistCounts)
    val usedKeys = HashSet<String>()
    for ((item, _) in ranked) {
        if (out.size >= limit) break
        val a = RecRotation.artistKey(artist(item))
        if (a.isNotEmpty() && (counts[a] ?: 0) >= perArtist) continue
        if (!usedKeys.add(key(item))) continue
        if (a.isNotEmpty()) counts[a] = (counts[a] ?: 0) + 1
        out.add(item)
    }
    return out
}

/** Weighted sample of plain values (artists/genres/seeds), no repeats. */
fun <T> weightedSample(
    items: List<T>, limit: Int, seed: Long = System.nanoTime(),
    weight: (T) -> Double,
): List<T> {
    if (items.isEmpty() || limit <= 0) return emptyList()
    val rnd = Random(seed)
    return items.map { item ->
        val w = weight(item).coerceAtLeast(0.01)
        item to rnd.nextDouble().coerceIn(1e-9, 1.0).pow(1.0 / w)
    }.sortedByDescending { it.second }.take(limit).map { it.first }
}
