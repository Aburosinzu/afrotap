package com.afrotap.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** V36: economy one-source rules (coins/XP/stars/medals/prices). */
class EconomyTest {

    @Test fun coinBaseMatchesV16Rebalance() {
        // good first play: 4 stars, Gold, ~45k
        assertEquals(37, coinsForRun(45_000, 4, 1))
        // Diamond Perfect on Extreme tops out at 90 before bonuses
        assertEquals(90, coinsForRun(100_000, 5, 4, tier = 2))
        // score part is capped, stars/medal clamped
        assertEquals(coinsForRun(90_000, 5, 4), coinsForRun(9_000_000, 9, 9))
    }

    @Test fun replayDiminishingNeverTouchesBonuses() {
        assertEquals(1f, replayMultiplier(0))
        assertEquals(0.5f, replayMultiplier(1))
        assertEquals(0.25f, replayMultiplier(2))
        assertEquals(0.25f, replayMultiplier(50))
        val full = coinsForRun(100_000, 5, 4, tier = 2, priorPlays = 0)
        val third = coinsForRun(100_000, 5, 4, tier = 2, priorPlays = 2)
        assertEquals(90, full)
        assertEquals(22, third)
        // achievement bonuses pay whole even on a farmed replay
        assertEquals(22 + 50 + 30 + 40, coinsForRun(
            100_000, 5, 4, tier = 2, priorPlays = 9,
            isFirstClear = true, isNewBest = true, medalUp = true))
        // a finished run always pays something
        assertTrue(coinsForRun(0, 0, 0, priorPlays = 99) >= 2)
    }

    @Test fun xpShapeMatchesCoins() {
        assertEquals(92, xpForRun(0.90))
        assertEquals(23, xpForRun(0.90, priorPlays = 2))
        // fever bonus XP is added whole, never diminished
        assertEquals(23 + 40, xpForRun(0.90, priorPlays = 2, feverBonusXp = 40))
        assertEquals(92 + 30 + 20 + 25, xpForRun(
            0.90, isFirstClear = true, isNewBest = true, medalUp = true))
    }

    @Test fun reviveLadderDoublesAndCaps() {
        assertEquals(50, v35ReviveCost(0))
        assertEquals(100, v35ReviveCost(1))
        assertEquals(3_200, v35ReviveCost(6))
        assertEquals(6_400, v35ReviveCost(7))
        assertEquals(6_400, v35ReviveCost(100))
        assertEquals(50, v35ReviveCost(-3))
    }

    @Test fun medalLadderBoundaries() {
        assertEquals(0, StatMath.medalOf(0.9699))
        assertEquals(1, StatMath.medalOf(0.97))
        assertEquals(2, StatMath.medalOf(0.98))
        assertEquals(3, StatMath.medalOf(0.99))
        assertEquals(3, StatMath.medalOf(0.999))
        assertEquals(4, StatMath.medalOf(0.9999))
        assertEquals(4, StatMath.medalOf(1.0))
        // V35: 12,280 on Hard is nowhere near Diamond Perfect
        assertEquals(0, StatMath.medalOf(12_280.0 / tierMax(1)))
        assertEquals("Diamond Perfect", StatMath.medalName(4))
        assertEquals("", StatMath.medalName(0))
    }

    @Test fun starThresholdsFollowTier() {
        assertEquals(0, starsOf(0.0, 0))
        assertEquals(1, starsOf(0.10, 0))
        assertEquals(2, starsOf(0.20, 0))
        assertEquals(3, starsOf(0.35, 0))   // Normal 3@35%
        assertEquals(2, starsOf(0.35, 1))   // Hard 3@50%
        assertEquals(4, starsOf(0.70, 0))
        assertEquals(3, starsOf(0.70, 2))
        assertEquals(5, starsOf(0.95, 2))
    }

    @Test fun canonicalStarsIsMaxOfEveryFact() {
        // the V35 bug: restored 84 must unlock 80 cassette / 75 avatar
        val canonical = canonicalStarTotal(listOf(60, 72, 84, 0, 80))
        assertEquals(84, canonical)
        assertTrue(canonical >= 80)
        assertTrue(canonical >= 75)
        assertEquals(0, canonicalStarTotal(emptyList()))
        assertEquals(0, canonicalStarTotal(listOf(-5, -1)))
        // ratchet: adding a smaller fact never lowers it
        assertEquals(84, canonicalStarTotal(listOf(canonical, 10)))
    }

    @Test fun featuredPriceIsQuarterOffList() {
        val now = 1_767_225_600_000L // fixed instant, rotation is pure
        val featured = v13FeaturedItems(now)
        assertTrue(featured.isNotEmpty())
        assertTrue(featured.all { it.price > 0 && it.season == null })
        for (item in featured)
            assertEquals((item.price * 3 + 3) / 4, v13PriceNow(item, now))
        val plain = V13_CATALOG.first {
            it.price > 0 && it !in featured
        }
        assertEquals(plain.price, v13PriceNow(plain, now))
        // every kind keeps a free default; no negative prices
        for (kind in V13Kind.values())
            assertTrue(v13Items(kind).any { it.price == 0 })
        assertTrue(V13_CATALOG.all { it.price >= 0 })
    }

    @Test fun countedPlayCriteria() {
        assertTrue(isCountedPlay(5.0, 180.0, failed = false))  // clear
        assertFalse(isCountedPlay(5.0, 180.0, failed = true))  // instant fail
        assertTrue(isCountedPlay(30.0, 180.0, failed = true))  // 30s
        assertTrue(isCountedPlay(45.0, 180.0, failed = true))  // 25%
        assertTrue(isCountedPlay(15.0, 60.0, failed = true))   // 25% first
        assertFalse(isCountedPlay(14.0, 60.0, failed = true))
        assertFalse(isCountedPlay(10.0, 0.0, failed = true))   // unknown dur
    }
}
