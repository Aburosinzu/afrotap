package com.afrotap.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** V37: merged daily reward + temporary unlock flag. */
class V37Test {

    @Test fun dailyRewardIsChestPlusStreakOnce() {
        // tier XP + 10/streak day (capped 7), one combined grant
        assertEquals(20 + 10, v37DailyRewardXp(1, 1))
        assertEquals(55 + 40, v37DailyRewardXp(4, 4))
        assertEquals(150 + 70, v37DailyRewardXp(7, 7))
        // streak bonus caps at 7 days, tier clamps into the table
        assertEquals(150 + 70, v37DailyRewardXp(7, 30))
        assertEquals(20, v37DailyRewardXp(0, 0))
        assertEquals(150, v37DailyRewardXp(99, 0))
        // never less than the old chest alone or streak alone
        for (tier in 1..7) for (streak in 0..10) {
            val total = v37DailyRewardXp(tier, streak)
            assertTrue(total >= V36_CHEST_XP[tier - 1])
            assertTrue(total >= 10 * streak.coerceIn(0, 7))
        }
    }

    @Test fun tempUnlockLockedBackForPublic() {
        // Public 1.0: temporary visual-testing unlock is OFF;
        // real ownership passes, locked items stay locked.
        assertFalse(TempUnlock.ALL)
        assertTrue(TempUnlock.allows(true))
        assertFalse(TempUnlock.allows(false))
    }
}
