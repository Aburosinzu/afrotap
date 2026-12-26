package com.afrotap.app

import androidx.compose.ui.graphics.lerp
import android.content.SharedPreferences
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * V30 Groove Coin revive (personal play only — NEVER in a race,
 * where a paid second chance would break fairness; race fail
 * behaviour is unchanged).
 *
 * After a miss-fail (the fever shield, when armed, has already
 * absorbed its one miss first — that rule is untouched) the
 * player may pay Groove Coins to resume with the same 600ms
 * slide-back and immediate music as the pause resume, but
 * WITHOUT its state rollback: tiles already pressed stay
 * pressed and their score/combo are kept; only the missed
 * tile and tiles not yet pressed come back. No countdown, no
 * ghost notes. Declining banks
 * score/stars exactly as a fail does today.
 *
 * Cost ladder, balanced against the V16 economy in V13.kt:
 * a good finished run pays ~40 coins (first play today; replay
 * ~20, then ~10; Diamond Perfect Extreme tops at 90 before
 * bonuses), first-clear/new-best/medal-up bonuses are +50/+30/
 * +40, missions pay xp/2, and the shop's entry cosmetics are
 * 250-400 with tops at 2,500-4,000 (core total 22,650).
 *   revive 1:   50  (~1.25 good runs — a real choice, never
 *                    profitable: the run itself pays ~40)
 *   revive 2:  100  (~2.5 good runs)
 *   revive 3:  200  (~5 good runs, near an entry cosmetic)
 *   revive 4:  400  (the cheapest shop items' price)
 *   revive 5+: doubling, capped at 6,400 so a marathon run of
 *                    revives stays a displayable, finite price.
 * Escalation is per run; the next song starts back at 50.
 */
fun reviveCost(revivesUsedThisRun: Int): Int {
    var cost = 50
    repeat(revivesUsedThisRun.coerceIn(0, 20)) {
        cost = (cost * 2).coerceAtMost(6_400)
    }
    return cost
}

private val coinSpendLock = Any()

/**
 * Spend Groove Coins if affordable. Balance is read from the
 * same snapshot-backed store the coin pill/shop use
 * ([coinBalance] / V13Coins, persisted as prefs "v13_coins"),
 * deducted and committed here so the pill, shop and revive
 * panel all agree the moment it lands. False = insufficient,
 * nothing deducted. Main-thread UI call; the lock only guards
 * a double-tap racing itself.
 */
fun spendCoins(sp: SharedPreferences, amount: Int): Boolean {
    if (amount <= 0) return true
    synchronized(coinSpendLock) {
        val bal = coinBalance(sp)
        if (bal < amount) return false
        V13Coins.state = bal - amount
        sp.edit().putInt("v13_coins", V13Coins.state).commit()
        // V35: queue the spend on the server coin ledger at
        // once (canonical prefs: v13_coins balance above,
        // v13_coins_earned untouched by a spend). Backend
        // reconciliation still catches any spend that somehow
        // bypasses this, and its expected-balance maths now
        // includes this entry, so it cannot double-count.
        runCatching {
            Backend.queueCoinDelta(sp, -amount, "revive", null)
        }
        return true
    }
}

/**
 * Revive offer: a small popup over the dimmed game, like the
 * start/pause popups — no full-screen blur, no story text.
 * [onRevive] runs only after the coins are actually deducted;
 * insufficient coins is a plain disabled state, never a raw
 * error. [onDecline] banks the failed run as today.
 *
 * V31 transition: the miss lands first (Screens ease-stops the
 * tiles/music), then this panel fades/scales in over the dim —
 * no hard cut. Buttons stay inert until the entrance has
 * mostly landed, so a tap meant for a lane can never spend
 * coins or end the run by accident.
 *
 * V32 dead-button fix: V31's overlay consumed every pointer
 * change, and a clickable's tap detector re-checks consumption
 * in the Final pass — so the parent's consume cancelled the
 * button tap on the first finger-move event and Revive never
 * answered. The overlay now only awaits events, exactly like
 * PausePanel/Panel/race-forfeit (the lane handler behind also
 * ignores taps while state == 2, so nothing falls through).
 * The inert guard is a plain 600ms timer, not tied to the
 * entrance Animatable's value, so it always lifts.
 */
@Composable
fun RevivePanel(
    sp: SharedPreferences,
    score: Int,
    revivesUsedThisRun: Int,
    onRevive: () -> Unit,
    onDecline: () -> Unit,
) {
    val cost = reviveCost(revivesUsedThisRun)
    var balance by remember { mutableStateOf(coinBalance(sp)) }
    var spent by remember { mutableStateOf(false) }
    val affordable = balance >= cost
    // Entrance: brief hold while the miss lands / tiles ease to
    // a stop, then dim + card fade in, card scaling .92 -> 1
    // and rising a touch. One Animatable drives all three.
    val enter = remember { Animatable(0f) }
    // Inert guard: plain timer (entrance is 320ms hold + 520ms
    // fade/scale; buttons arm at 600ms, as it mostly lands).
    // Deliberately NOT derived from enter.value — the guard
    // must lift even if the animation is interrupted.
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(600)
        ready = true
    }
    LaunchedEffect(Unit) {
        enter.animateTo(1f, tween(durationMillis = 520,
            delayMillis = 320, easing = FastOutSlowInEasing))
    }
    Box(
        Modifier.fillMaxSize()
            // Block touches from the first frame: nothing falls
            // through to the lanes/pause button behind. Await
            // only — NEVER consume() here (V32: consuming every
            // change cancels the child buttons' taps in the
            // Final pass; PausePanel/Panel await the same way).
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent()
                }
            }
            // V38 opaque dialog: once the entrance lands the dim
            // is heavy and the card solid — no game bleed-through
            .background(
                Color.Black.copy(alpha = .58f * enter.value)),
        Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 28.dp)
                .graphicsLayer {
                    alpha = enter.value
                    val scale = .92f + .08f * enter.value
                    scaleX = scale; scaleY = scale
                    translationY = (1f - enter.value) * 28f
                }
                .clip(RoundedCornerShape(28.dp))
                .background(Color.Black.copy(alpha = .42f))
                .border(1.dp, Mat.Cream.copy(alpha = .38f),
                    RoundedCornerShape(28.dp))
                .padding(horizontal = 22.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("FAILED", color = if (Mat.light) Color(0xFFFFD166)
                else Color(0xFFFF8A8A),
                fontFamily = Display, fontSize = 15.sp, letterSpacing = 6.sp)
            Text("%,d".format(score), color = Mat.Cream,
                fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 52.sp,
                modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChunkyIcon("gem", Mat.Gold, 22.dp)
                Text("%,d".format(balance), color = Mat.Cream,
                    fontFamily = Display, fontSize = 16.sp)
                Text("Groove Coins",
                    color = Mat.Cream.copy(alpha = .82f), fontSize = 13.sp)
            }
            if (!affordable) Text("Not enough coins",
                color = Mat.Rose, fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(18.dp))
            GameButton("Revive · %,d coins".format(cost),
                Modifier.fillMaxWidth(), iconKind = "gem",
                enabled = ready && affordable && !spent) {
                if (!spent && spendCoins(sp, cost)) {
                    spent = true
                    balance = coinBalance(sp)
                    onRevive()
                } else {
                    // balance moved under us: plain state, re-read
                    balance = coinBalance(sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            GameButton("End run", Modifier.fillMaxWidth(),
                color = Color.Black.copy(alpha = .42f), textColor = Mat.Cream,
                enabled = ready) { if (!spent) onDecline() }
        }
    }
}
