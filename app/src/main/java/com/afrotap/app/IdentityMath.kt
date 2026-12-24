package com.afrotap.app

import kotlin.math.abs

/**
 * Aggregates over the play history that describe how someone plays.
 * The first nine fields are the original timing/difficulty input;
 * the rest (V36) carry taste and play style — Music DNA shares,
 * genre/artist loyalty, exploration breadth and peak-time habits —
 * so the rhythm personality is one deterministic function of the
 * same history on every surface (profile, Wrapped, share cards).
 * Shares are 0..1 of the plays they were measured over; 0 means
 * "no data", never "measured zero", and classify() ignores an axis
 * with no data instead of letting it win or lose by default.
 */
class IdentityInput(
    val plays: Long, val early: Long, val late: Long, val sdMs: Double, val avgPct: Double,
    val cleared: Long, val hardCleared: Long, val extremeCleared: Long, val meanMs: Double,
    val songs: Long = 0, val artists: Long = 0, val genres: Long = 0,
    val topSongShare: Double = 0.0, val topArtistShare: Double = 0.0,
    val topGenreShare: Double = 0.0, val topGenre: String = "",
    val dnaHighEnergy: Double = 0.0, val dnaChill: Double = 0.0,
    val dnaVocal: Double = 0.0, val dnaDrumLed: Double = 0.0,
    val dnaFast: Double = 0.0, val dnaSlow: Double = 0.0,
    val nightShare: Double = 0.0, val morningShare: Double = 0.0,
    val perfectShare: Double = 0.0, val oneHandShare: Double = 0.0,
    val minutes: Double = 0.0,
)

/**
 * A rhythm personality: [name] is the shareable label
 * ("Night Groove Rider"), [archetype] the taste/play-style half,
 * [timing] the timing half, [traits] the evidence lines under it.
 */
class Identity(
    val name: String, val blurb: String, val traits: List<String>,
    val archetype: String = name, val timing: String = "",
    val accuracy: Double = 0.0,
)

/**
 * V30 song identity for alias merging: the same song under two
 * file names / tag spellings ("Let You Down - NF.m4a" vs
 * "NF - Let You Down (Official Audio).m4a", artist "NF" vs
 * "NF - Topic") is ONE song in Recent / Top Songs / medals /
 * library rows. Pure logic, no Android. Version words that make
 * a different recording (remix / live / cover / sped up) stay in
 * the key, so variants never merge into the original.
 */
object SongIdentity {
    private fun plain(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")
            .replace("&", " and ")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    /** First named artist, channel suffixes off ("NF - Topic" -> "nf"). */
    fun artistKey(artist: String): String {
        var a = artist.trim()
            .replace(Regex("""(?i)\s*-\s*topic\s*$"""), "")
            .replace(Regex("""(?i)vevo\s*$"""), "")
        a = a.split(Regex("""(?i)\s*(,|&|\band\b|\bx\b|/|feat\.?|ft\.?|featuring)\s*"""))
            .firstOrNull()?.trim().orEmpty()
        return plain(a)
    }

    /** Title with packaging junk off; remix/live/cover kept. */
    fun titleKey(title: String): String {
        var t = title.trim()
            .replace(Regex("""(?i)\.(mp3|m4a|aac|ogg|opus|flac|wav)$"""), "")
            .replace(Regex("""^\s*\d{1,3}\s*[-._)]\s*"""), "")
        t = t.replace(Regex(
            """(?i)[\(\[][^)\]]*\b(official|lyrics?|visualizer|audio|video|remaster(ed)?|explicit|clean|hd|4k|mv)\b[^)\]]*[\)\]]"""),
            " ")
        t = t.replace(Regex(
            """(?i)\s*[-–—]\s*(official\s*)?(music\s*)?(video|audio|lyrics?|visualizer)\s*$"""), "")
        t = t.replace(Regex("""(?i)\b(feat\.?|ft\.?|featuring)\b.*$"""), "")
        return plain(t)
    }

    /**
     * Identity key for a title/artist pair. When the title itself
     * carries the artist ("NF - Let You Down" with artist NF),
     * that segment comes off so both filename orders agree. With
     * no artist at all, a two-part "A - B" title is sorted, so
     * the two orders still meet (legacy history rows).
     */
    fun key(title: String, artist: String): String {
        val ak = artistKey(artist)
        val parts = title.split(" - ").map { titleKey(it) }
            .filter { it.isNotEmpty() }
        val tk = when {
            parts.size >= 2 && ak.isNotEmpty() && ak in parts ->
                parts.filter { it != ak }.joinToString(" ")
            parts.size == 2 && ak.isEmpty() ->
                parts.sorted().joinToString(" - ")
            else -> titleKey(title)
        }
        return if (ak.isEmpty()) tk else "$tk|$ak"
    }

    /** Identity key from a library file name + its artist tag. */
    fun keyOfFile(fileName: String, artist: String): String =
        key(fileName.substringBeforeLast('.'), artist)

    /** Same song? Title keys equal and artists compatible (equal
     *  first artist, or either side unknown). */
    fun matches(titleA: String, artistA: String, titleB: String, artistB: String): Boolean {
        if (key(titleA, artistA) == key(titleB, artistB)) return true
        val ta = titleKey(titleA); val tb = titleKey(titleB)
        if (ta.isEmpty() || ta != tb) return false
        val aa = artistKey(artistA); val ab = artistKey(artistB)
        return aa.isEmpty() || ab.isEmpty() || aa == ab ||
            aa.startsWith("$ab ") || ab.startsWith("$aa ")
    }
}

/**
 * Pure logic (no Android) for the rhythm personality shown on the
 * profile, in Wrapped and on share cards. Deterministic: the same
 * history always names the same personality — every axis is scored
 * from the aggregates, ties break by a fixed axis order, and an
 * axis with no data scores 0 rather than guessing. Two halves,
 * AfroTap's own: an archetype from taste/play style (DNA, genre
 * and artist loyalty, exploration, peak time, difficulty) over
 * the original timing read (Metronome / Early Striker / Groove
 * Rider / Steady Hand, thresholds unchanged from V35).
 */
object IdentityMath {
    private fun clamp01(x: Double) = x.coerceIn(0.0, 1.0)
    private fun pct(x: Double) = "${(x * 100).toInt()}%"

    fun classify(i: IdentityInput): Identity {
        if (i.plays < 10) return Identity(
            "Newcomer",
            "Play a few more songs and your rhythm personality will take shape.",
            listOf("${i.plays} of 10 plays so far"),
            archetype = "Newcomer",
        )
        val timing = when {
            i.sdMs > 0.0 && i.sdMs < 35.0 -> "Metronome"
            i.early > i.late * 1.3 -> "Early Striker"
            i.late > i.early * 1.3 -> "Groove Rider"
            else -> "Steady Hand"
        }
        val hardShare = if (i.cleared > 0) i.hardCleared.toDouble() / i.cleared else 0.0
        val extremeShare = if (i.cleared > 0) i.extremeCleared.toDouble() / i.cleared else 0.0
        val clearRate = if (i.plays > 0) i.cleared.toDouble() / i.plays else 0.0
        val replay = if (i.songs > 0) i.plays.toDouble() / i.songs else 0.0
        val hasDna = i.dnaHighEnergy + i.dnaChill + i.dnaVocal +
            i.dnaDrumLed + i.dnaFast + i.dnaSlow > 0.0
        // Archetype scores, each 0..1, in fixed tie-break order.
        // Thresholds are set so a label has to be earned by a real
        // lean in the data, not by being the least-weak axis.
        val scores = listOf(
            // timing craft: accuracy + Perfect share + tight spread
            "Precision" to clamp01(
                clamp01((i.avgPct - 0.84) / 0.14) * 0.65 +
                    clamp01(i.perfectShare / 0.65) * 0.35),
            // difficulty appetite, Extreme weighted over Hard
            "Fearless" to clamp01(hardShare * 0.65 + extremeShare * 0.55),
            // breadth: many songs/artists/genres, no single loyalty
            "Explorer" to if (i.songs <= 0) 0.0 else clamp01(
                clamp01(i.songs / 70.0) * 0.40 +
                    clamp01(i.artists / 28.0) * 0.25 +
                    clamp01(i.genres / 10.0) * 0.20 +
                    // no measured loyalty = no inverse-loyalty bonus
                    (if (i.topArtistShare > 0)
                        clamp01(1.0 - i.topArtistShare * 2.2) else 0.0) * 0.15),
            // loyalty: one artist/genre/song on repeat
            "Loyal" to clamp01(
                clamp01((i.topArtistShare - 0.18) / 0.45) * 0.45 +
                    clamp01((i.topGenreShare - 0.30) / 0.45) * 0.30 +
                    clamp01((replay - 1.6) / 3.4) * 0.25),
            // peak-time habits (share of counted plays)
            "Night" to clamp01((i.nightShare - 0.16) / 0.40),
            "Dawn" to clamp01((i.morningShare - 0.14) / 0.38),
            // Music DNA leans, only when DNA was actually measured
            "High-Energy" to if (!hasDna) 0.0 else
                clamp01((i.dnaHighEnergy * 0.7 + i.dnaFast * 0.5 - 0.28) / 0.55),
            "Chill" to if (!hasDna) 0.0 else
                clamp01((i.dnaChill * 0.7 + i.dnaSlow * 0.5 - 0.28) / 0.55),
            "Vocal" to if (!hasDna) 0.0 else
                clamp01((i.dnaVocal - 0.34) / 0.45),
            "Drum-led" to if (!hasDna) 0.0 else
                clamp01((i.dnaDrumLed - 0.34) / 0.45),
            // sheer volume, the old Dedicated read
            "Dedicated" to clamp01(i.plays / 260.0) *
                clamp01(0.45 + clearRate * 0.55),
        )
        val best = scores.maxByOrNull { it.second }
        val archetype = when {
            best == null || best.second < 0.34 ->
                if (i.plays >= 100) "Dedicated" else "Curious"
            else -> best.first
        }
        val archetypeLine = when (archetype) {
            "Precision" -> "You play for the clean hit — accuracy first, everything else after."
            "Fearless" -> "You reach for the hardest chart in the room and stay there."
            "Explorer" -> "You roam — new songs, new artists, new corners of the library."
            "Loyal" -> "When a song or artist lands, you run it back. And back again."
            "Night" -> "Your best runs happen after dark."
            "Dawn" -> "You tap before the day gets loud."
            "High-Energy" -> "Fast, dense, full-send — your library leans loud."
            "Chill" -> "Slow grooves and space between the notes: that is your pocket."
            "Vocal" -> "You follow the voice — the chart is a duet."
            "Drum-led" -> "You lock onto the drums and let everything else ride."
            "Dedicated" -> "Play after play, you keep showing up for the ripple."
            else -> "Still finding your sound — every play sharpens the picture."
        }
        val timingLine = when (timing) {
            "Metronome" -> "Your timing is remarkably even, landing in nearly the same spot every time."
            "Early Striker" -> "You attack the beat, hitting just before it arrives."
            "Groove Rider" -> "You sit back in the pocket, hitting just after the beat."
            else -> "Your hits land evenly around the beat."
        }
        val bias = if (abs(i.meanMs) < 1.0) "Right on the beat on average"
            else "Hits ${abs(i.meanMs).toInt()} ms ${if (i.meanMs < 0) "early" else "late"} on average"
        val traits = ArrayList<String>()
        traits.add(bias)
        if (i.sdMs > 0) traits.add("Timing spread: ${i.sdMs.toInt()} ms")
        traits.add("Average accuracy ${pct(i.avgPct)}")
        if (i.cleared > 0)
            traits.add("${pct(hardShare)} of clears on Hard or Extreme")
        // taste evidence, only where it was measured
        if (i.topGenre.isNotEmpty() && i.topGenreShare > 0)
            traits.add("${i.topGenre} is ${pct(i.topGenreShare)} of your plays")
        if (hasDna) {
            val dna = listOf(
                "High Energy" to i.dnaHighEnergy, "Chill" to i.dnaChill,
                "Vocal" to i.dnaVocal, "Drum-led" to i.dnaDrumLed,
            ).maxByOrNull { it.second }
            if (dna != null && dna.second > 0)
                traits.add("Music DNA leans ${dna.first} (${pct(dna.second)})")
        }
        if (i.songs > 0) traits.add(
            "${i.songs} songs · ${i.artists} artists · ${i.genres} genres")
        if (i.nightShare >= 0.25)
            traits.add("${pct(i.nightShare)} of plays after 10 pm")
        else if (i.morningShare >= 0.25)
            traits.add("${pct(i.morningShare)} of plays before 9 am")
        if (i.oneHandShare >= 0.3)
            traits.add("${pct(i.oneHandShare)} of clears one-handed")
        return Identity(
            "$archetype $timing",
            "$archetypeLine $timingLine",
            traits.distinct().take(5),
            archetype = archetype, timing = timing, accuracy = i.avgPct,
        )
    }
}
