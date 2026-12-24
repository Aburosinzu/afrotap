package com.afrotap.app

/**
 * V36: share-poster text fitting as pure maths. The V35 wrap/fit
 * rules (Cover.kt) extracted behind a measure function so they can
 * be unit-tested without a Paint: never ellipsise, shrink until
 * every word fits whole, never leave a dangling letter/short word
 * alone on the last line when moving one word down (or rebalancing
 * a hard-broken token) can avoid it. Hard-break is the last resort.
 */
object ShareTextMath {

    /** "(feat. X)" / " feat. X" starts its own line so the credit
     *  never dangles off the title. */
    fun featLine(text: String): String {
        val bracketed = Regex(
            """\s*[\(\[]\s*(feat\.?|ft\.?|featuring)\s+([^\)\]]+)[\)\]]""",
            RegexOption.IGNORE_CASE).replace(text) {
            "\n${it.groupValues[1]} ${it.groupValues[2].trim()}"
        }
        return Regex("""[ \t]+(feat\.?|ft\.?|featuring)[ \t]+""",
            RegexOption.IGNORE_CASE)
            .replace(bracketed) { "\n${it.groupValues[1]} " }
    }

    fun wrap(text: String, maxW: Float, measure: (String) -> Float): List<String> {
        val out = ArrayList<String>()
        for (para in featLine(text).split("\n")) {
            val lines = ArrayList<String>()
            var line = ""
            for (word in para.split(" ").filter { it.isNotEmpty() }) {
                var w = word
                while (measure(w) > maxW && w.length > 1) {
                    var n = w.length
                    while (n > 1 && measure(w.substring(0, n)) > maxW) n--
                    // rebalance: never leave a 1-2 char tail chunk
                    if (w.length - n in 1..2 && n > 3) n -= (3 - (w.length - n))
                    if (line.isNotEmpty()) { lines.add(line); line = "" }
                    lines.add(w.substring(0, n)); w = w.substring(n)
                }
                val cand = if (line.isEmpty()) w else "$line $w"
                if (measure(cand) <= maxW) line = cand
                else { if (line.isNotEmpty()) lines.add(line); line = w }
            }
            if (line.isNotEmpty()) lines.add(line)
            // pull the previous line's last word down if the last
            // line dangles
            if (lines.size >= 2) {
                val last = lines.last()
                val prevWords = lines[lines.size - 2].split(" ")
                if (last.length <= 2 && prevWords.size >= 2) {
                    val moved = prevWords.last() + " " + last
                    if (measure(moved) <= maxW) {
                        lines[lines.size - 2] =
                            prevWords.dropLast(1).joinToString(" ")
                        lines[lines.size - 1] = moved
                    }
                }
            }
            out.addAll(lines.filter { it.isNotEmpty() })
        }
        return out
    }

    /** Shrink a single line from [start] to [min] (2pt steps)
     *  until it fits [maxW] whole — pills, codes, usernames.
     *  Never ellipsises; at [min] the size is returned as-is. */
    fun fitSingleLine(
        text: String, start: Float, min: Float, maxW: Float,
        measure: (String, Float) -> Float,
    ): Float {
        var s = start
        while (s > min && measure(text, s) > maxW) s -= 2f
        return s
    }

    private val ICON_WORDS = listOf(
        "diamond perfect", "diamond", "platinum", "gold",
        "medals", "medal", "stars", "star",
    )

    /** True when [label] names a medal/star, so the card draws
     *  the icon instead of the word. */
    fun labelWantsMedalIcon(label: String): Boolean {
        val l = label.lowercase()
        return listOf("medal", "diamond", "platinum", "gold")
            .any { Regex("""\b$it\b""").containsMatchIn(l) }
    }

    fun labelWantsStarIcon(label: String): Boolean =
        Regex("""\bstars?\b""").containsMatchIn(label.lowercase())

    /** Remove medal/star words from a stat label (the icon
     *  carries that meaning on the card) and tidy the separators
     *  they leave behind: "score · Normal · Gold medal" becomes
     *  "score · Normal", "stars" becomes "". Labels only —
     *  never apply to a headline/title. */
    fun stripIconWords(label: String): String {
        var s = label
        for (w in ICON_WORDS)
            s = Regex("""(?i)\b${Regex.escape(w)}\b""").replace(s, " ")
        return s.replace(Regex("""\s*[·•|/–—-]\s*(?=[·•|/–—-]|$)"""), " ")
            .replace(Regex("""^\s*[·•|/–—-]\s*"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim().trim('·', '•', '|', '/', '–', '—', '-').trim()
    }

    /** A value that is only star glyphs ("★★★☆☆"): the count of
     *  filled stars, or -1 when [value] is not a star row. */
    fun starsIn(value: String): Int {
        val v = value.trim()
        return if (v.isNotEmpty() && v.all { it == '★' || it == '☆' })
            v.count { it == '★' } else -1
    }

    private fun norm(s: String): String =
        s.trim().lowercase().removePrefix("@")
            .replace(Regex("""\s+"""), " ")

    /**
     * Drop supporting tiles that repeat something the card
     * already says: the headline, the category, the hero value,
     * the username/challenger (shown once, in the footer), a
     * "challenger" / "medal to match" tile, or an earlier tile.
     * Comparison is case/space-insensitive; order is kept.
     */
    fun dedupeTiles(
        tiles: List<Pair<String, String>>,
        alreadyShown: List<String>,
    ): List<Pair<String, String>> {
        val seen = alreadyShown.map { norm(it) }
            .filter { it.isNotEmpty() }.toMutableSet()
        val out = ArrayList<Pair<String, String>>()
        for ((value, label) in tiles) {
            val v = value.trim(); val l = label.trim()
            if (v.isEmpty()) continue
            val nl = norm(l)
            if (nl == "challenger" || nl == "medal to match" ||
                nl == "medal" || nl == "from") continue
            if (norm(v) in seen) continue
            if (nl.isNotEmpty() && nl in seen && norm(v) in seen) continue
            // a tile whose label is the player and whose value is
            // a level/count repeats the footer username
            if (nl in seen) continue
            seen.add(norm(v))
            if (nl.isNotEmpty()) seen.add(nl)
            out.add(v to l)
        }
        return out
    }

    // ---- TAP-XXXXXX challenge codes (share text) ----
    // Alphabet has no 0/O/1/I/L, so a code read off a card or
    // typed from a message cannot be misread. Mirrors
    // CHALLENGE_CODES.sql (afro_challenge_code).
    const val TAP_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

    /** Normalise a typed/pasted code to "TAP-XXXXXX", or null.
     *  Accepts the code with or without the TAP- prefix, any
     *  case, spaces/dashes inside the six characters. */
    fun normalizeTapCode(raw: String): String? {
        var s = raw.trim().uppercase()
            .replace(Regex("""[\s-]"""), "")
        // Exactly six alphabet characters is a bare code first —
        // "TAP234" is the code TAP-TAP234, not a prefix + "234".
        if (s.length == 6 && s.all { it in TAP_ALPHABET })
            return "TAP-$s"
        if (s.startsWith("TAP")) s = s.substring(3)
        if (s.length != 6 || s.any { it !in TAP_ALPHABET }) return null
        return "TAP-$s"
    }

    /** Find a TAP-XXXXXX code inside shared text, or null.
     *  The prefix is required here so ordinary words in a
     *  caption never read as a code. */
    fun tapCodeIn(text: String): String? {
        val m = Regex("""(?i)\bTAP[-\s]?([A-Z2-9]{6})\b""")
            .find(text) ?: return null
        return normalizeTapCode(m.groupValues[1])
    }

    /** Shrink from [start] to [min] (2pt steps) until every word
     *  fits whole (no hard break, no dangle) and the wrap fits
     *  [maxLines]; returns size to lines. At [min] the wrap is
     *  returned as-is — text is never truncated. [measure] takes
     *  the candidate size. */
    fun fit(
        text: String, start: Float, min: Float, maxW: Float,
        maxLines: Int, measure: (String, Float) -> Float,
    ): Pair<Float, List<String>> {
        var s = start
        while (s > min) {
            val wordsFit = text.split(Regex("""[\s\n]+"""))
                .all { it.isEmpty() || measure(it, s) <= maxW }
            val lines = wrap(text, maxW) { measure(it, s) }
            if (wordsFit && lines.size <= maxLines) return s to lines
            s -= 2f
        }
        return min to wrap(text, maxW) { measure(it, min) }
    }
}
