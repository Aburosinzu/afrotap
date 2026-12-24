package com.afrotap.app

/**
 * V37 temporary visual-testing unlock — LOCKED BACK for public 1.0.
 *
 * While [ALL] is true every collection / collectible / cosmetic is
 * usable and equippable: avatars, banners, animated frames, tiles,
 * records, tap effects, trails, share frames, cassettes, the premium
 * note/combo/judgement effects and seasonal/event shop items, plus
 * titles/tour display. (V38 removed trophy decor, lane themes,
 * gameplay backgrounds and themed sets outright — the flag cannot
 * resurrect a removed kind/item; an equip pref left over from one
 * resolves to the kind default.)
 *
 * This is a display/equip override ONLY. It never writes ownership:
 * equipping under the flag writes just the equip preference, never the
 * owned set, grant marks, grandfather snapshots, coins or claims, and
 * completion/reward counts keep reading real ownership (the *Real
 * checks), so no reward can be claimed off the back of the flag.
 *
 * To lock everything back: flip [ALL] to false and ship. Anything only
 * equipped under the flag then falls back to the default/free item at
 * resolve time (avatar/banner/catalog/collection resolution), and the
 * real gates, prices and ownership are exactly as they were.
 */
object TempUnlock {
    const val ALL = false

    /** Usable right now: really owned/unlocked, or the temp flag. */
    fun allows(real: Boolean): Boolean = ALL || real
}
