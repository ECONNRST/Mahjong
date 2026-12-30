package dev.riichi.table

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

// The rack sprite includes the ivory side and amber backing. Keep the whole
// cell and reserve space for the corners when it turns beside the lettering.
@Composable
internal fun TitleSparrow(letter: Dp, ink: State<Float>) {
    val resources = LocalContext.current.resources
    val atlas = remember(resources) { tileFaces(resources).asImageBitmap() }
    Spacer(Modifier.size(letter * .94f, letter * 1.04f).testTag("home-sparrow")
        .semantics { contentDescription = "幺鸡，一索" }
        .titleTileArrival(ink).drawWithCache {
            val slot = atlasSlot("1s")
            val cell = IntOffset(slot % 16 * 128, slot / 16 * 170)
            val w = (letter.toPx() * .60f).roundToInt().coerceAtLeast(1)
            val h = (w * 170f / 128).roundToInt()
            val start = IntOffset(((size.width - w) / 2f).roundToInt(), ((size.height - h) / 2f).roundToInt())
            val x = start.x.toFloat()
            val y = start.y.toFloat()
            val backing = Brush.horizontalGradient(listOf(Color(0xff633418), Color(0xffd08c36),
                Color(0xffedb657), Color(0xffa96723), Color(0xff532709)), x, x + w)
            val radius = CornerRadius(w * .10f)
            val extent = Size(w.toFloat(), h.toFloat())
            onDrawBehind {
                for (i in 1..5) {
                    val spread = w * i * .014f
                    drawRoundRect(Color(0x260a0401), Offset(x - spread, y + .10f * w - spread),
                        Size(w + 2 * spread, h + 2 * spread), CornerRadius(radius.x + spread))
                }
                drawRoundRect(backing, Offset(x, y + w * .045f), extent, radius)
                drawImage(atlas, srcOffset = cell, srcSize = IntSize(128, 170),
                    dstOffset = start, dstSize = IntSize(w, h))
            }
        })
}
