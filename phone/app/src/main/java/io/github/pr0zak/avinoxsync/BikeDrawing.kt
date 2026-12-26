package io.github.pr0zak.avinoxsync

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The bike with its battery level in the down tube; lines lead from each value to its part. */
@Composable
internal fun BikeFigure(b: BikeModel.Battery, live: BikeBle.Live?, updating: Boolean) {
    val c = Avx.c
    val level = batteryColor(b.pct, c)
    // Where the number sits in the drawing, so its line starts beside it at any text size.
    var battNum by remember { mutableStateOf(Rect.Zero) }
    val figure = remember { arrayOfNulls<LayoutCoordinates>(1) }
    fun place(at: LayoutCoordinates) = figure[0]?.localBoundingBoxOf(at) ?: Rect.Zero
    Box(
        Modifier.fillMaxWidth().padding(top = 14.dp).aspectRatio(412f / 312f).topo(c.topo, 9)
            .semantics { contentDescription = "Drawing of the bike" + (b.pct?.let { ", battery $it%" } ?: "") + (if (updating) ", updating" else "") }
            .onPlaced { figure[0] = it },
    ) {
        Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
            drawBike(c.dark, b.pct, level)
            // The wheels fade out below the hubs.
            drawRect(Brush.verticalGradient(0.79f to Color.Black, 0.95f to Color.Transparent), blendMode = BlendMode.DstIn)
        }
        Canvas(Modifier.fillMaxSize()) {
            if (battNum != Rect.Zero) {
                val y = battNum.center.y; val end = onDrawing(BATTERY_POINT)
                pointer(c, listOf(Offset(battNum.left - 8.dp.toPx(), y), Offset(end.x, y), end))
            }
            if (live != null) {
                val top = onDrawing(DRIVE_POINT)
                pointer(c, listOf(Offset(top.x, size.height - 28.dp.toPx()), top))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Spacer(Modifier.weight(1f))
            Column(
                Modifier.widthIn(max = 130.dp),
                horizontalAlignment = Alignment.End,
            ) {
                Text("Battery", fontSize = 13.sp, color = c.ink2)
                val at = Modifier.onPlaced { battNum = place(it) }
                if (b.pct != null) Num("${b.pct}", 25, at, unit = "%", weight = FontWeight.Bold, onBaseline = true)
                else Text("—", at, style = AvxType.num(25), color = c.mute)
                Text(
                    when {
                        updating -> "Updating…"
                        live?.charging == true -> "Charging, ${Units.tempText(live.tempB)}"
                        live != null -> Units.tempText(live.tempB)
                        else -> b.source.substringAfter(", ").removePrefix("last seen ").removePrefix("synced ")
                    },
                    fontSize = 12.sp, color = c.ink2, textAlign = TextAlign.End, maxLines = 2,
                )
            }
        }
        if (live != null) Row(Modifier.align(Alignment.BottomCenter), verticalAlignment = Alignment.CenterVertically) {
            Text("Drive unit ", fontSize = 13.sp, color = c.ink2)
            Text(Units.tempText(live.tempA), style = AvxType.num(20, FontWeight.Bold), color = c.ink)
        }
    }
}

private fun DrawScope.pointer(c: AvxColors, p: List<Offset>) {
    for (i in 1 until p.size) drawLine(c.mute, p[i - 1], p[i], 1.dp.toPx())
    drawCircle(c.ink, 2.6.dp.toPx(), p.last())
}

// The shapes below are in the pixels of a 1920-wide side view, which gives the real proportions of a
// full-suspension e-mountain bike. SCALE, DX and DY place them on a 412-wide drawing, where the wheels
// run off both sides.
private const val SCALE = 0.30734f
private const val DX = -85.54f
private const val DY = 27.33f

private val REAR = Offset(457f, 637f)
private val FRONT = Offset(1392f, 632f)
private val CRANK = Offset(791f, 660f)
private val SHOCK_EYE = Offset(914f, 366f)
private val BATTERY_POINT = Offset(1012f, 418f)
private val DRIVE_POINT = Offset(806f, 684f)
private val BATTERY_LOW = Offset(911f, 566f)
private val BATTERY_HIGH = Offset(1077f, 322f)
private val LINK_BOLTS = listOf(Offset(734f, 468f), Offset(764f, 471f), Offset(808f, 484f))

private fun shape(d: String): Path = PathParser().parsePathString(d).toPath().apply { fillType = PathFillType.EvenOdd }

private val SADDLE by lazy { shape("M594 181 Q600 174 614 177 Q650 183 700 183 L765 184 Q790 185 794 197 Q792 203 780 202 Q742 198 712 206 Q680 210 655 206 Q622 205 605 196 Q595 190 594 181 Z") }
private val SADDLE_RAILS by lazy { shape("M628 203 L652 221 L706 221 L752 201") }
/** Front frame and motor housing; the second outline is the opening in the middle. */
private val FRAME by lazy {
    shape(
        "M719 347 L735 394 L762 458 Q776 490 779 510 L780 549 L774 595 Q756 600 753 625 Q748 665 760 690 Q782 702 812 696 " +
            "Q850 684 880 659 L908 634 L907 616 L955 542 L1094 347 Q1120 303 1157 281 L1191 264 L1160 195 Q1156 183 1148 183 " +
            "L1126 188 Q1118 192 1116 204 L1037 249 L951 297 L896 333 Q860 354 805 358 Q768 360 756 351 L748 335 Z " +
            "M1079 270 Q1066 262 1048 268 L1001 295 L908 341 Q930 350 930 368 Q926 386 905 382 Q890 374 870 376 L815 377 " +
            "Q782 377 772 385 Q765 392 768 408 L786 455 L806 490 Q811 500 810 520 L808 572 Q812 590 834 591 Q868 588 888 562 " +
            "L905 535 L951 458 L1015 367 L1060 299 Z",
    )
}
private val SEAT_STAY by lazy { shape("M727 458 Q738 452 745 462 Q748 474 738 480 L640 540 L505 618 L468 645 Q452 650 446 638 Q446 628 458 622 L500 590 L640 502 Z") }
private val CHAIN_STAY by lazy { shape("M492 622 L700 622 L752 608 L790 640 L770 668 L735 652 L500 654 Q482 650 482 637 Q484 624 492 622 Z") }
private val LINK by lazy { shape("M730 453 Q745 448 760 456 L812 468 Q824 474 822 487 Q818 499 804 498 L758 487 L738 484 Q722 480 721 468 Q722 457 730 453 Z") }
private val FORK_CROWN by lazy { shape("M1163 277 L1200 270 L1221 308 L1190 326 Z") }
private val FORK_LOWER by lazy { shape("M1252 428 L1283 418 L1330 520 L1376 622 L1398 620 Q1407 632 1396 645 L1352 645 L1318 580 Z") }
private val STEM by lazy { shape("M1104 132 Q1120 124 1140 126 L1160 134 L1163 164 Q1150 172 1138 168 L1142 184 L1128 187 L1120 166 L1104 160 Z") }
private val SEAT_COLLAR by lazy { shape("M711 330 L744 320 L749 334 L717 348 Z") }

/** Where a point of the drawing lands on the canvas. */
private fun DrawScope.onDrawing(p: Offset): Offset = Offset(p.x * SCALE + DX, p.y * SCALE + DY) * (size.width / 412f)

private fun DrawScope.drawBike(dark: Boolean, pct: Int?, level: Color) {
    fun tone(d: Long, l: Long) = Color(if (dark) d else l)
    val tire = tone(0xFF222C28, 0xFFD3DCD8)
    val rim = tone(0xFF303C37, 0xFFC0CBC6)
    val far = tone(0xFF4A5751, 0xFFA3B0AA)
    val chain = tone(0xFF36433E, 0xFFB4C0BA)
    val stay = tone(0xFF4F5D57, 0xFF7E8C86)
    val frame = tone(0xFF5B6963, 0xFF6A7872)
    val part = tone(0xFF84918B, 0xFF4F5D57)
    val bright = tone(0xFFA6B1AC, 0xFF36433E)
    val joint = tone(0xFF36433E, 0xFF3F4B46)
    val hole = tone(0xFF26302C, 0xFFE8EEEB)
    val track = tone(0xFF0E1211, 0xFFE8EEEB)
    val unit = size.width / 412f
    withTransform({
        scale(unit, unit, Offset.Zero)
        translate(DX, DY)
        scale(SCALE, SCALE, Offset.Zero)
    }) {
        fun line(col: Color, w: Float, vararg p: Float, cap: StrokeCap = StrokeCap.Round) {
            val path = Path().apply { moveTo(p[0], p[1]); for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1]) }
            drawPath(path, col, style = Stroke(w, cap = cap, join = StrokeJoin.Round))
        }
        fun ring(at: Offset, r: Float, col: Color, w: Float) = drawCircle(col, r, at, style = Stroke(w))

        for (hub in listOf(REAR, FRONT)) {
            ring(hub, 257f, tire, 40f); ring(hub, 226f, rim, 16f); ring(hub, 68f, chain, 9f)
        }
        // Derailleur and chain.
        line(far, 17f, 455f, 642f, 462f, 676f, 496f, 722f); line(far, 13f, 496f, 722f, 436f, 770f)
        ring(Offset(436f, 770f), 17f, far, 8f)
        line(chain, 5f, 457f, 567f, 791f, 607f); line(chain, 5f, 440f, 787f, 700f, 737f, 800f, 713f)

        drawPath(CHAIN_STAY, stay); drawPath(SEAT_STAY, stay)
        line(part, 16f, 688f, 222f, 727f, 326f, cap = StrokeCap.Butt)                 // seat post
        drawPath(SADDLE_RAILS, frame, style = Stroke(7f, cap = StrokeCap.Round, join = StrokeJoin.Round)); drawPath(SADDLE, part)
        line(part, 27f, 1205f, 316f, 1262f, 430f, cap = StrokeCap.Butt)               // fork
        drawPath(FORK_LOWER, stay); drawPath(FORK_CROWN, joint); drawCircle(part, 12f, FRONT)
        line(part, 13f, 808f, 439f, 764f, 470f, cap = StrokeCap.Butt)                 // shock to link
        drawPath(FRAME, frame); drawPath(SEAT_COLLAR, joint)
        line(tone(0xFFC3CDC8, 0xFF5B6963), 20f, 850f, 410f, 808f, 439f, cap = StrokeCap.Butt)  // shock
        line(bright, 37f, 897f, 381f, 858f, 405f, cap = StrokeCap.Butt)
        line(joint, 42f, 866f, 400f, 851f, 410f, cap = StrokeCap.Butt)
        line(part, 20f, 938f, 391f, 890f, 422f)
        drawCircle(hole, 11f, SHOCK_EYE)
        drawPath(LINK, part); LINK_BOLTS.forEach { drawCircle(hole, 7f, it) }

        // Battery, filled from the drive unit up.
        val lo = BATTERY_LOW; val hi = BATTERY_HIGH
        line(track, 34f, lo.x, lo.y, hi.x, hi.y)
        if (pct != null && pct > 0) {
            val to = lo + (hi - lo) * (pct.coerceIn(0, 100) / 100f)
            if (dark) for (i in 1..8) line(level.copy(alpha = 0.045f), 34f + i * 9f, lo.x, lo.y, to.x, to.y)  // glow
            line(level, 34f, lo.x, lo.y, to.x, to.y)
        }

        drawCircle(tone(0xFF36433E, 0xFFC0CBC6), 50f, CRANK); ring(CRANK, 50f, part, 6f)
        line(bright, 18f, 791f, 660f, 682f, 690f); drawCircle(bright, 14f, CRANK)
        line(part, 11f, 644f, 692f, 720f, 690f)
        drawPath(STEM, stay); line(part, 25f, 1121f, 88f, 1146f, 122f)
        drawCircle(part, 10f, REAR)
    }
}
