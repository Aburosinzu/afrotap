package com.afrotap.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** V36: restore row codec + share text fitting. */
class RestoreShareTest {

    private fun attempt() = RestoreAttempt(
        ts = 1_767_225_600_000L, day = 20_454L, song = "Let You Down.m4a",
        tier = 1, score = 74_093, maxScore = 75_000, pct = 0.98791,
        stars = 5, perfect = 400, great = 20, ok = 3, miss = 1,
        maxCombo = 300, fever = 4, swipes = 12, notes = 424, holds = 9,
        swipeNotes = 30, early = 90, late = 60, meanMs = -8.4, sdMs = 31.2,
        hist = "1,2,20,67,250,50,8,2,0", failed = false, durSec = 172.5,
        bpm = 118.4, artist = "NF", perfectSwipes = 11, legacy = false,
        counted = true, oneHand = false, perfectHolds = 8, feverStreak = 60,
        shieldUnused = true, shieldUsedAt = -1.0, lastNoteJudge = 0,
        comebackNoteJudge = -1, genre = "Hip-Hop", songDur = 180.0,
    )

    @Test fun restoreRowRoundTrips() {
        val a = attempt()
        val row = RestoreMath.encode(a)
        assertEquals(39, row.size)
        // frozen indices older readers depend on
        assertEquals(a.ts, row[0])
        assertEquals(a.song, row[2])
        assertEquals(a.hist, row[22]) // timing survives restore
        val b = RestoreMath.decode(row)!!
        assertEquals(a.dedupeKey, b.dedupeKey)
        assertEquals(a.pct, b.pct, 0.00001)
        assertEquals(a.meanMs, b.meanMs, 0.05)
        assertEquals(a.sdMs, b.sdMs, 0.05)
        assertEquals(a.hist, b.hist)
        assertEquals(a.perfect, b.perfect)
        assertTrue(b.counted)
        assertTrue(b.shieldUnused)
        assertEquals("Hip-Hop", b.genre)
        // re-encode is stable (two-phone merge idempotence)
        assertEquals(row, RestoreMath.encode(b))
    }

    @Test fun preV35RowsKeepGrandfatherDefaults() {
        val row = RestoreMath.encode(attempt()).take(29)
        val b = RestoreMath.decode(row)!!
        assertTrue(b.counted) // kept the play it was credited with
        assertFalse(b.oneHand)
        assertEquals(-1.0, b.shieldUsedAt, 0.0)
        assertEquals(-1, b.lastNoteJudge)
        assertEquals("", b.genre)
    }

    @Test fun shortOrForeignRowsAreRejected() {
        assertNull(RestoreMath.decode(emptyList()))
        assertNull(RestoreMath.decode(List(28) { 0 }))
        // JSON numbers may arrive as doubles/strings; both decode
        val row = RestoreMath.encode(attempt())
            .map { if (it is Int) it.toDouble() else it }
        assertEquals(attempt().score, RestoreMath.decode(row)!!.score)
    }

    @Test fun uncountedAndFailedSurviveRestore() {
        val a = RestoreAttempt(
            1L, 0L, "x.m4a", 0, 100, 50_000, 0.002, 1,
            1, 0, 0, 5, 1, 0, 0, 100, 0, 0, 0, 1, 40.0, 0.0,
            "0,0,0,0,1,0,0,0,0", true, 4.0, 100.0, "", 0, false,
            counted = false)
        val b = RestoreMath.decode(RestoreMath.encode(a))!!
        assertTrue(b.failed)
        assertFalse(b.counted) // instant-miss spam stays uncounted
    }

    // ---- share text fitting ----
    private fun measure(text: String, size: Float) = text.length * size * 0.6f

    @Test fun wrapNeverDanglesALoneLetter() {
        val lines = ShareTextMath.wrap("aaaa bbbb c", 90f) {
            measure(it, 16.7f) // ~10px per char
        }
        assertEquals(listOf("aaaa", "bbbb c"), lines)
    }

    @Test fun featCreditStartsItsOwnLine() {
        assertEquals("Song\nfeat. Guest",
            ShareTextMath.featLine("Song (feat. Guest)"))
        assertEquals("Song\nfeat. Guest",
            ShareTextMath.featLine("Song feat. Guest"))
        val lines = ShareTextMath.wrap("Big Song (feat. Guest)", 400f) {
            measure(it, 20f)
        }
        assertTrue(lines.any { it.startsWith("feat.") })
        assertTrue(lines.none { it.contains("(feat") })
    }

    @Test fun hardBreakRebalancesShortTail() {
        // 10-char token, 4 chars per line would tail "ij"; the
        // rebalance pulls one char down: abcd/efg/hij
        val lines = ShareTextMath.wrap("abcdefghij", 45f) {
            it.length * 10f
        }
        assertEquals(listOf("abcd", "efg", "hij"), lines)
        assertEquals("abcdefghij", lines.joinToString(""))
    }

    @Test fun fitShrinksUntilWholeWordsFit() {
        val (size, lines) = ShareTextMath.fit(
            "RIDDIM WAVE", start = 104f, min = 52f, maxW = 200f,
            maxLines = 2) { t, s -> measure(t, s) }
        assertEquals(54f, size, 0.01f)
        assertTrue(lines.size <= 2)
        // no word was hard-broken
        assertEquals("RIDDIM WAVE", lines.joinToString(" "))
    }

    @Test fun fitNeverTruncatesAtMinimum() {
        val text = "A very long headline that cannot fit the panel"
        val (size, lines) = ShareTextMath.fit(
            text, start = 60f, min = 40f, maxW = 120f,
            maxLines = 1) { t, s -> measure(t, s) }
        assertEquals(40f, size, 0.01f)
        // every letter survives (hard breaks only add line ends)
        assertEquals(text.replace(" ", ""),
            lines.joinToString("").replace(" ", ""))
        assertTrue(lines.none { it.contains("…") || it.contains("...") })
    }
}
