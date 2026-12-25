package com.afrotap.app

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.abs

// v15 visual language: Rose accent, blush-cream text, deep-plum ink, frosted-glass cards.
private val CCream: Color get() = Mat.Cream
private val CGold: Color get() = Mat.Rose

private class CollCat(val label: String, val key: String, allNames: List<String>, allNeeds: List<Int>, val gfKind: String) {
    // V38 removed collectibles never show; real indices preserved for equip/restore.
    val indices: List<Int> = allNames.indices.filter { allNames[it] !in REMOVED_COLL }
    val names: List<String> = indices.map { allNames[it] }
    val needs: List<Int> = indices.map { allNeeds[it] }
}
private val REMOVED_COLL = setOf("Pixel", "Sunset", "Diamond", "Splatter", "Hearts", "Bolts", "Ember")

private val COLL_CATS = listOf(
    CollCat("Tile Look", "skin", SKINS.map { it.name }, SKINS.map { it.need }, "skins"),
    CollCat("Record", "vinyl", VINYLS.map { it.first }, VINYLS.map { it.second }, "vinyl"),
    CollCat("Cassette", "cassette", CASSETTES, CASSETTE_NEED, "cassette"),
    CollCat("Tap Effect", "tap", TAP_FX, TAP_NEED, "tap"),
    CollCat("Swipe Trail", "trail", TRAILS, TRAIL_NEED, "trail"),
    CollCat("Share Frame", "frame", FRAMES, FRAME_NEED, "frame")
)

/**
 * Artwork that shows the thing itself, straight and centred, with nothing behind
 * it (R2-1, approved one-tile reference): one tile in the skin's real colours and
 * skinTile rendering (no lanes, no note), the disc alone, the burst alone, the
 * trail stroke alone, the frame alone. The frosted-glass card is the only backdrop.
 */
private fun DrawScope.collArt(cat: Int, page: Int, ms: Long) {
    val w = size.width; val h = size.height
    val accent = when (cat) {
        3 -> listOf(Mat.Rose, Mat.Gold, Color(0xFF7FD4FF), Color(0xFFFFE066),
            Color(0xFFFF4F9A), Color(0xFF7FE7FF)).getOrElse(page) { Mat.Rose }
        4 -> listOf(Mat.Rose, Color(0xFFFF8AB8), Mat.Gold, Color(0xFFB28DFF),
            Color(0xFF7FE7FF), Color(0xFFFFC53D)).getOrElse(page) { Mat.Rose }
        else -> Mat.Rose
    }
    when (cat) {
        0 -> {
            // ONE tile, straight, centred — real tile gradient + skinTile face.
            // Cover has no skin colours: burgundy body with the pale cap of the reference.
            val skin = SKINS[page]
            val sc = skin.colors.getOrElse(2) { Mat.BurgundyHi }
            val tw = minOf(w * .46f, h * .52f); val th = h * .88f
            val l = (w - tw) / 2f; val t = (h - th) / 2f
            val r = CornerRadius(tw * .18f)
            val face = Path().apply { addRoundRect(RoundRect(l, t, l + tw, t + th, r)) }
            drawPath(face, Brush.verticalGradient(
                listOf(lerp(sc, Color.White, .35f), sc, lerp(sc, Color.Black, .25f)), t, t + th))
            if (page == 0) clipPath(face) {
                drawPath(Path().apply { addRoundRect(RoundRect(l, t, l + tw, t + th * .38f, r)) },
                    lerp(Mat.Burgundy, Color.White, .38f))
            } else skinTile(page, face, l, t, l + tw, t + th, sc, 1f, ms)
        }
        1 -> {
            // the disc alone
            val r = size.minDimension * .42f; val cc = Offset(w / 2, h / 2)
            vinylDraw(page, r, cc, null)
            drawCircle(Color(0xFF14060B), r * .06f, cc)
        }
        2 -> {
            // the cassette alone, straight, generic label (no song cover here)
            cassetteDraw(page, w / 2, h / 2, minOf(w * .92f, h * 1.35f), null, 24f, .35f, "AFROTAP · SIDE A")
        }
        3 -> {
            // R6-2 (kept design): one static game-icons shape of the effect,
            // big and straight, nothing around it — Ring / Sparks / Notes / Stars.
            val shape = listOf("ring", "sparks", "note", "starswirl",
                "heart", "bolt").getOrElse(page) { "ring" }
            icon(shape, Offset(w / 2, h / 2), size.minDimension * .40f, accent)
        }
        4 -> {
            // the trail stroke alone, no tip orb
            swipeTrail(page, Offset(w * .16f, h * .80f), Offset(w * .84f, h * .20f), 1f, accent, 54f)
        }
        else -> {
            // the frame alone — hollow, nothing inside it
            val cw = w * .56f; val ch = h * .86f; val l = (w - cw) / 2; val t = (h - ch) / 2
            val frame = Path().apply { addRoundRect(RoundRect(l, t, l + cw, t + ch, CornerRadius(18f))) }
            when (page) {
                1 -> { drawPath(frame, Mat.Gold.copy(alpha = .85f), style = Stroke(6f))
                    drawPath(Path().apply { addRoundRect(RoundRect(l + 13f, t + 13f, l + cw - 13f, t + ch - 13f, CornerRadius(12f))) },
                        Mat.Gold.copy(alpha = .45f), style = Stroke(1.6f)) }
                2 -> { val n = 9; for (i in 0 until n) { val x = l + cw * i / n
                        drawPath(Path().apply { moveTo(x, t); lineTo(x + cw / n, t); lineTo(x + cw / n / 2, t + ch * .07f); close() },
                            if (i % 2 == 0) Mat.Gold else Color(0xFFE4572E))
                        drawPath(Path().apply { moveTo(x, t + ch); lineTo(x + cw / n, t + ch); lineTo(x + cw / n / 2, t + ch * .93f); close() },
                            if (i % 2 == 0) Color(0xFFE4572E) else Mat.Gold) }
                    drawPath(frame, CCream.copy(alpha = .4f), style = Stroke(1.6f)) }
                3 -> for ((wd, al) in listOf(26f to .18f, 13f to .45f, 5f to 1f))
                    drawPath(frame, Color(0xFF2CE4FF).copy(alpha = al), style = Stroke(wd))
                // V36 share frames: hollow frame only, as approved
                4 -> for (i in 0..2) {
                    val inset = i * 13f
                    drawPath(Path().apply { addRoundRect(RoundRect(
                        l + inset, t + inset, l + cw - inset, t + ch - inset,
                        CornerRadius(18f - i * 4f))) },
                        Color(0xFF7FE7FF).copy(alpha = .9f - i * .28f),
                        style = Stroke(if (i == 0) 5f else 3f))
                }
                5 -> { drawPath(frame, Color(0xFF7FE7FF).copy(alpha = .9f), style = Stroke(4f))
                    for ((cx, cy) in listOf(l to t, l + cw to t, l to t + ch, l + cw to t + ch)) {
                        val sx = if (cx == l) 1f else -1f; val sy = if (cy == t) 1f else -1f
                        var x = cx; var y = cy
                        for (seg in 1..3) {
                            val nx = cx + sx * seg * cw * .09f
                            val ny = cy + sy * (if (seg % 2 == 0) ch * .02f else ch * .09f)
                            drawLine(Color(0xFF8A7CFF), Offset(x, y), Offset(nx, ny), 4f)
                            x = nx; y = ny
                        }
                    } }
                6 -> { drawPath(frame, Color(0xFFFF8A4C).copy(alpha = .95f), style = Stroke(6f))
                    drawPath(Path().apply { addRoundRect(RoundRect(
                        l + 13f, t + 13f, l + cw - 13f, t + ch - 13f,
                        CornerRadius(13f))) },
                        Color(0xFFFF4F9A).copy(alpha = .85f), style = Stroke(3.5f))
                    drawPath(Path().apply { addRoundRect(RoundRect(
                        l + 24f, t + 24f, l + cw - 24f, t + ch - 24f,
                        CornerRadius(10f))) },
                        Color(0xFFFFC53D).copy(alpha = .6f), style = Stroke(2f)) }
                else -> drawPath(frame, CCream.copy(alpha = .45f), style = Stroke(1.6f))
            }
        }
    }
}

/**
 * The collection as a stacked-card carousel: one category at a time, drag or tap a side
 * card, full text on the centre card. Replaces the old stacked pickers.
 */
@Composable
fun CollectionCarousel(sp: SharedPreferences, stars: Int) {
    // V41: a themed-set equip redraws the equipped state here too
    val themedRev = v41EquipRev
    var cat by remember { mutableIntStateOf(0) }
    var tick by remember { mutableIntStateOf(0) }
    val ms = frameMs()
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 10.dp), Arrangement.spacedBy(8.dp)) {
        COLL_CATS.forEachIndexed { i, c -> GameChip(c.label, cat == i, iconKind = listOf("layers", "disc", "cassette", "sparks", "wave", "cards")[i]) { cat = i } }
    }
    val c = COLL_CATS[cat]
    val equippedReal = sp.getInt(c.key, 0); val equipped = c.indices.indexOf(equippedReal).coerceAtLeast(0)
    key(cat, tick, themedRev) {
        val pager = rememberPagerState(initialPage = equipped, pageCount = { c.names.size })
        val scope = rememberCoroutineScope()
        val page = pager.currentPage
        val realPage = c.indices[page]; val locked = !collUnlocked(sp, c.gfKind, realPage, stars) && page != equipped
        val heroOk = when (c.key) { "cassette" -> heroIsCassette(sp); "vinyl" -> !heroIsCassette(sp); else -> true }
        val isEquipped = page == equipped && heroOk
        Box(Modifier.fillMaxWidth()) {
            HorizontalPager(state = pager, contentPadding = PaddingValues(horizontal = 64.dp), pageSpacing = 10.dp,
                modifier = Modifier.fillMaxWidth().height(318.dp)) { p ->
                val off = (pager.currentPage - p) + pager.currentPageOffsetFraction
                val a = abs(off).coerceAtMost(1.6f)
                Column(Modifier.fillMaxHeight().graphicsLayer {
                        scaleX = 1f - a * .13f; scaleY = 1f - a * .13f
                        rotationZ = off * -4f; alpha = 1f - a * .32f
                    }.gameSurface(Mat.Panel, radius = 28.dp)
                    .clickable { if (p != page) scope.launch { pager.animateScrollToPage(p) } }) {
                    Box(Modifier.fillMaxWidth().height(228.dp).clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))) {
                        Canvas(Modifier.fillMaxSize().alpha(if (!collUnlocked(sp, c.gfKind, c.indices[p], stars) && p != equipped) .45f else 1f)) { collArt(cat, c.indices[p], ms) }
                        if (!collUnlocked(sp, c.gfKind, c.indices[p], stars) && p != equipped) Box(Modifier.align(Alignment.TopEnd).padding(11.dp).size(30.dp)
                            .gameSurface(Mat.Burgundy, radius = 15.dp), Alignment.Center) {
                            ChunkyIcon("lock", Mat.OnAccent, 16.dp)
                        }
                        if (p == equipped && heroOk) GameSticker("Equipped", modifier = Modifier.align(Alignment.TopStart).padding(11.dp))
                        else if (!collUnlocked(sp, c.gfKind, c.indices[p], stars) && p != equipped) Row(Modifier.align(Alignment.TopStart).padding(11.dp)
                            .gameSurface(Color(0xFF1E0E16), radius = 8.dp).padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            ChunkyIcon("star", Mat.Gold, 14.dp)
                            Text("${c.needs[p]}", color = Mat.OnAccent, fontFamily = Display, fontSize = 11.sp)
                        }
                        if (abs(off) > .5f) Text(c.names[p], color = Mat.Cream, fontFamily = Display, fontSize = 16.sp,
                            textAlign = TextAlign.Center, maxLines = 2,
                            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(13.dp))
                    }
                    // V41: no category label, no count — centred title only
                    Column(Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(c.names[p], color = CCream, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 27.sp,
                            textAlign = TextAlign.Center, maxLines = 2)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp), Arrangement.Center) {
            c.names.indices.forEach { i ->
                Box(Modifier.padding(horizontal = 3.dp).size(width = if (i == page) 21.dp else 7.dp, height = 7.dp)
                    .gameSurface(if (i == page) Mat.Rose else Color(0xFF4A3040), radius = 4.dp)
                    .clickable { scope.launch { pager.animateScrollToPage(i) } })
            }
        }
        GameButton(
            // V41: Equip only — never "Equip <name>"; the star
            // gate already shows as a star icon on the card.
            when { locked -> "Locked"; isEquipped -> "Equipped"; else -> "Equip" },
            Modifier.fillMaxWidth(),
            color = if (locked || isEquipped) Mat.PanelHi else Mat.Burgundy,
            textColor = if (isEquipped) Mat.OnAccent else CCream.copy(alpha = if (locked) .72f else 1f),
            enabled = !locked && !isEquipped,
            iconKind = if (locked) "lock" else if (isEquipped) "check" else null
        ) { Sfx.play("equip", .6f)
            val e = sp.edit().putInt(c.key, realPage)
            // V17 hero: equipping a cassette makes it the home/results
            // hero; equipping a Record brings the disc back.
            if (c.key == "cassette") e.putString("hero", "cassette")
            if (c.key == "vinyl") e.putString("hero", "disc")
            e.apply(); tick++ }
        Spacer(Modifier.height(16.dp))   // content clears the bottom tab bar
    }
}
