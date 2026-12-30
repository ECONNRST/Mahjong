package dev.riichi.table

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics

/**
 * At most one voice is heard. Keep its caption opposite a side winner and
 * clear of the top rack. The layout never changes the centre or the rail.
 */
@Composable
internal fun BoxWithConstraintsScope.ReadingRibbon(
    cue: ReadingCue, subtitles: List<ReadingCue>, winner: Int, motion: Boolean
) {
    val step = remember(cue, motion) { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(step) {
        if (motion) step.animateTo(1f, tween(126, easing = LinearOutSlowInEasing))
    }
    val unit = minOf(maxHeight / 960f, maxWidth / 1420f)
    val left = winner != 3
    val width = unit * 386
    val text = listOf(cue.name, cue.value).filter { it.isNotBlank() }.joinToString("  ")
    val index = subtitles.indexOf(cue)
    val brass = Color(0xffffd083)
    Row(
        Modifier.align(if (left) Alignment.TopStart else Alignment.TopEnd)
            .absoluteOffset(if (left) maxWidth * .022f else maxWidth * -.022f, maxHeight * .11f)
            .size(width, unit * 91)
            .testTag("spoken-yaku")
            .clearAndSetSemantics { contentDescription = text }
            .graphicsLayer {
                alpha = .52f + .48f * step.value
                translationY = size.height * .08f * (1f - step.value)
            }
            .drawWithCache {
                val ink = Color(0xde061b18)
                val wash = Brush.horizontalGradient(
                    0f to Color.Transparent, .16f to ink, .84f to ink, 1f to Color.Transparent
                )
                val gilt = Brush.horizontalGradient(listOf(Color.Transparent, brass, Color.Transparent))
                val n = subtitles.size
                val pitch = minOf(size.width * .063f, size.width * .72f / maxOf(1, n))
                onDrawBehind {
                    drawRect(wash)
                    val hairline = maxOf(1f, size.height * .014f)
                    drawLine(gilt, Offset(0f, 0f), Offset(size.width, 0f), hairline, alpha = .69f)
                    val bottom = size.height * .98f
                    drawLine(gilt, Offset(0f, bottom), Offset(size.width, bottom), hairline, alpha = .54f)
                    if (n > 1) repeat(n) { i ->
                        val p = Offset(center.x + (i - (n - 1) * .5f) * pitch, bottom)
                        val radius = size.height * (if (i == index) .063f else .036f)
                        rotate(45f, p) {
                            drawRect(if (i <= index) brass else Color(0xff826e4d),
                                topLeft = p - Offset(radius, radius),
                                size = androidx.compose.ui.geometry.Size(2 * radius, 2 * radius))
                        }
                    }
                }
            },
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
    ) {
        val space = if (cue.value.isBlank()) 322f else 306f - cue.value.length * 30
        val nameSize = minOf(39f, space / cue.name.length.coerceAtLeast(1))
        Letter(cue.name, unit * nameSize, color = if (cue.rows.isEmpty()) brass else Color(0xfffff4da))
        if (cue.value.isNotBlank()) {
            Spacer(Modifier.width(unit * 20))
            Letter(cue.value, unit * 30, color = brass)
        }
    }
}
