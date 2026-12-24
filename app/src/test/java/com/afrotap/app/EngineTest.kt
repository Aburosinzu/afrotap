package com.afrotap.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** V36: engine determinism — same audio, same chart/tier/cap on
 *  every phone (normal play, race and leaderboard agree). */
class EngineTest {

    private fun analysis(
        bpm: Double, candCount: Int, dur: Double, lock: Double = 0.9,
        step: Double = 0.25,
    ): Analysis {
        val c = (0 until candCount).map { i ->
            Cand(1.0 + i * step, 3f + (i % 5), i % 3, i % 3, i * 10)
        }
        val frames = (dur / 0.02).toInt().coerceAtLeast(10)
        return Analysis(c, FloatArray(frames) { 1f },
            FloatArray(frames) { 1f }, 1f, 1f, 1f,
            0.02, 0.0, bpm, 0.0, dur, lock)
    }

    @Test fun tierCapsAndGapsAreCanonical() {
        assertEquals(50_000, tierMax(0))
        assertEquals(75_000, tierMax(1))
        assertEquals(100_000, tierMax(2))
        assertTrue(tierGap(0) > tierGap(1))
        assertTrue(tierGap(1) > tierGap(2))
    }

    @Test fun canonicalTierFromTempoDensityLock() {
        // slow, sparse, locked grid -> Normal
        assertEquals(0, canonicalTier(analysis(90.0, 360, 180.0), null))
        // mid tempo at reference density -> Hard
        assertEquals(1, canonicalTier(analysis(120.0, 300, 100.0), null))
        // fast and dense -> Extreme
        assertEquals(2, canonicalTier(analysis(150.0, 500, 100.0), null))
        // tierOf is the same one derivation, engine flag cannot move it
        val a = analysis(120.0, 300, 100.0)
        assertEquals(canonicalTier(a, null), tierOf(a, null, true))
        assertEquals(canonicalTier(a, null), tierOf(a, null, false))
    }

    @Test fun nearBoundaryEncodesConverge() {
        // Classic value 1.76 sits just under the Hard boundary;
        // the one-sided snap classifies it Hard so two encodes of
        // one song cannot split Normal/Hard on noise.
        val a = analysis(120.0, 280, 100.0)
        assertEquals(1, canonicalTier(a, null))
    }

    @Test fun chartForIsDeterministicAndRespectsGap() {
        val a = analysis(120.0, 800, 200.0, step = 0.1)
        val one = chartFor(a, tierGap(1))
        val two = chartFor(a, tierGap(1))
        assertEquals(one.map { it.t to it.lane }, two.map { it.t to it.lane })
        assertTrue(one.isNotEmpty())
        for (i in 1 until one.size)
            assertTrue(one[i].t - one[i - 1].t >= tierGap(1) - 1e-9)
        assertTrue(one.all { it.lane in 0..2 })
        // denser gap never charts fewer notes
        assertTrue(chartFor(a, tierGap(2)).size >= one.size)
        assertTrue(one.size >= chartFor(a, tierGap(0)).size)
    }

    @Test fun swipesOnlyOnHardExtremeAndKeepTheChart() {
        val notes = (0 until 100).map { i ->
            Note(2.0 + i * 0.5, i % 3, 0.0)
        }
        val a = analysis(120.0, 200, 60.0, step = 0.25)
        // Normal is returned untouched, byte-identical
        assertSame(notes, addSwipeNotes(notes, a, null, 0))
        for (tier in 1..2) {
            val out = addSwipeNotes(notes, a, null, tier)
            // post-process: same count/times/lanes/density/cap
            assertEquals(notes.size, out.size)
            assertEquals(notes.map { it.t }, out.map { it.t })
            assertEquals(notes.map { it.lane }, out.map { it.lane })
            val swipes = out.count { it.sw != 0 }
            assertTrue("tier $tier swipes=$swipes", swipes in 1..40)
            assertTrue(out.all { it.sw in 0..8 })
            // deterministic: race and normal play see one chart
            val again = addSwipeNotes(notes, a, null, tier)
            assertEquals(out.map { it.sw }, again.map { it.sw })
        }
    }

    @Test fun autoChartIsDeterministic() {
        val a = analysis(128.0, 600, 150.0, step = 0.2)
        val one = autoChart(a, null)
        val two = autoChart(a, null)
        assertEquals(one.pick, two.pick)
        assertEquals(one.tier, two.tier)
        assertEquals(one.notes.map { Triple(it.t, it.lane, it.sw) },
            two.notes.map { Triple(it.t, it.lane, it.sw) })
        assertTrue(one.notes.zipWithNext().all { (x, y) -> y.t >= x.t })
        assertEquals(tierMax(one.tier), naturalMax(one.tier))
    }

    @Test fun swipeDirectionFollowsLaneStepWithoutPitch() {
        assertEquals(1, swipeDir(null, 5.0, -1))
        assertEquals(3, swipeDir(null, 5.0, 1))
        assertEquals(2, swipeDir(null, 5.0, 0))
    }

    @Test fun dnaTagsKeepExactMissionNames() {
        val chill = dnaTags(analysis(85.0, 200, 100.0))
        assertTrue("Chill" in chill)
        val hot = dnaTags(analysis(145.0, 600, 100.0))
        assertTrue("High Energy" in hot)
        assertTrue(chill.size == 3 && hot.size == 3)
        assertTrue(abs(rate(emptyList()) - 0.5) < 1e-9)
    }
}
