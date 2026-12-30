package dev.riichi.table

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

// Both plots, their input handlers and the axis use the same bounds. Journal ids
// are deliberately absent: the horizontal coordinate is an ordinal in the archive.
private class PlotScale(width: Float, font: Float, first: Int, count: Int) {
    private val last = count - 1
    private val digits = (first + last).toString().length
    val left = minOf(width * .28f, font * 5.45f)
    val right = maxOf(left + 1f, width - font * maxOf(1.7f, digits * .32f))
    val step = (right - left) / last.coerceAtLeast(1)
    val gap = font * maxOf(2.35f, digits * .62f + .55f)
    private val stride = maxOf(ceil(gap / step).toInt(), when {
        count >= 40 -> 5
        count > 15 -> 3
        count > 10 -> 2
        else -> 1
    })
    val labels = (0..last).filter { i ->
        i == 0 || i == last || ((i + 1) % stride == 0 && (last - i) * step >= gap && i * step >= gap)
    }
    fun x(i: Int) = if (last <= 0) (left + right) * .5f else left + i * step
    fun nearest(x: Float) = if (last <= 0) 0 else ((x - left) / step).roundToInt().coerceIn(0, last)
}

private fun DrawScope.label(
    paint: Paint, text: String, x: Float, y: Float, size: Float, color: Color, bold: Boolean = false,
    end: Boolean = false
) {
    paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    paint.textSize = size
    paint.color = color.toArgb()
    paint.textAlign = if (end) Paint.Align.RIGHT else Paint.Align.CENTER
    drawContext.canvas.nativeCanvas.drawText(text, x, y - (paint.ascent() + paint.descent()) * .5f, paint)
}

@Composable
internal fun StatsAxis(count: Int, first: Int, selected: Int, u: Dp) {
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    Canvas(Modifier.fillMaxWidth().height(maxOf(16.dp, u * 34))) {
        val font = maxOf(10.dp, u * 19.5f).toPx()
        val axis = PlotScale(size.width, font, first, count)
        if (count == 0) return@Canvas
        label(paint, "局次", axis.left - font * 1.97f, center.y, font, Color(0xffc2d4ce), end = true)
        val chosen = axis.x(selected)
        for (i in axis.labels) {
            val x = axis.x(i)
            if (abs(x - chosen) >= axis.gap) {
                label(paint, (first + i).toString(), x, center.y, font, Color(0xffcbded4))
            }
        }
        label(paint, (first + selected).toString(), chosen, center.y, font, Color(0xffffe0a1), bold = true)
    }
}

@Composable
internal fun StatsPlot(
    values: List<Double?>, rank: Boolean, first: Int, selected: Int, line: Color, u: Dp, select: (Int) -> Unit
) {
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val font = with(LocalDensity.current) { maxOf(10.dp, u * 19.5f).toPx() }
    val readings = remember(values, rank, first) {
        values.mapIndexed { i, value ->
            val text = if (value == null) "—" else if (rank) "${value.toInt()}位" else "${value.roundToInt()}%"
            "第${first + i}局 $text"
        }
    }
    val title = if (rank) "最终位次" else "AI 匹配率"
    val count = values.size
    val onSelect = rememberUpdatedState(select)
    val tag = if (rank) "stats-rank" else "stats-match"
    Canvas(Modifier.fillMaxSize().testTag(tag).semantics {
        contentDescription = if (readings.isEmpty()) title else "$title，" + readings.joinToString("，")
        stateDescription = readings.getOrNull(selected) ?: "暂无数据"
        if (count > 1) {
            progressBarRangeInfo = ProgressBarRangeInfo((first + selected).toFloat(),
                first.toFloat()..(first + count - 1).toFloat(), count - 2)
            setProgress { value ->
                if (!value.isFinite()) return@setProgress false
                val index = (value.roundToInt() - first).coerceIn(0, count - 1)
                if (index == selected) return@setProgress false
                select(index)
                true
            }
        }
    }.pointerInput(first, count, font) {
        if (count <= 1) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val scale = PlotScale(size.width.toFloat(), font, first, count)
            var tracking = false
            // Do not take a down or a vertical move away from the scroll container.
            while (true) {
                val change = awaitPointerEvent().changes.singleOrNull() ?: break
                if (change.isConsumed || change.id != down.id) break
                if (!change.pressed) {
                    onSelect.value(scale.nearest(change.position.x))
                    break
                }
                if (!tracking) {
                    val delta = change.position - down.position
                    if (delta.getDistance() < viewConfiguration.touchSlop) continue
                    if (abs(delta.y) >= abs(delta.x)) break
                    tracking = true
                }
                change.consume()
                onSelect.value(scale.nearest(change.position.x))
            }
        }
    }) {
        if (size.width < 1f || size.height < 1f) return@Canvas
        val axis = PlotScale(size.width, font, first, count)
        val inset = minOf(font * 1.26f, size.height * .24f)
        val top = inset
        val bottom = size.height - inset
        // Preserve the prototype's close-up scale for typical play. A low
        // observed match rate, including 0%, must remain on the chart.
        val ticks = when {
            rank -> listOf(1, 2, 3, 4)
            values.none { it != null && it < 40.0 } -> listOf(100, 80, 60, 40)
            bottom - top < font * 5 -> listOf(100, 50, 0)
            else -> listOf(100, 75, 50, 25, 0)
        }
        fun y(v: Double): Float {
            val fraction = (v - ticks.first()) / (ticks.last() - ticks.first())
            return top + (bottom - top) * fraction.toFloat().coerceIn(0f, 1f)
        }
        val rule = maxOf(1f, size.width / 1050)
        val dash = PathEffect.dashPathEffect(floatArrayOf(font * .18f, font * .31f))
        for (tick in ticks) {
            val at = y(tick.toDouble())
            val winner = rank && tick == 1
            label(paint, if (rank) "${tick}位" else "$tick%", axis.left - font * 1.97f, at, font,
                if (winner) Color(0xffffdb99) else Color(0xffd1dfd4), bold = winner, end = true)
            drawLine(Color(0x3bc6dcd0), Offset(axis.left, at), Offset(axis.right, at), rule)
        }
        if (count == 0) return@Canvas
        for (i in axis.labels) {
            val x = axis.x(i)
            drawLine(Color(0x36cadacc), Offset(x, top), Offset(x, bottom), rule, pathEffect = dash)
        }
        if (values.all { it == null }) return@Canvas
        val x = axis.x(selected)
        drawLine(line.copy(alpha = .68f), Offset(x, top - font * .32f), Offset(x, bottom + font * .32f),
            rule * 1.4f, pathEffect = dash)
        val points = values.mapIndexed { i, value -> value?.let { Offset(axis.x(i), y(it)) } }
        val dense = count > 10
        val stroke = maxOf(1.dp.toPx(), size.width / if (dense) 385 else 282)
        val radius = if (dense) font * .19f else font * .365f
        val tint = if (rank) Color(0xffffe8ae) else Color(0xffaff2d4)
        val shade = Brush.verticalGradient(listOf(line.copy(alpha = .18f), line.copy(alpha = 0f)),
            startY = top, endY = bottom + font * .33f)
        // Close each continuous segment separately. A missing observation
        // creates a gap in both the line and the fill, never a projected value.
        var i = 0
        while (i < count) {
            val start = i
            while (i < count && points[i] != null) i++
            if (i - start >= 2) {
                val path = Path().apply {
                    moveTo(axis.x(start), points[start]!!.y)
                    for (j in start + 1 until i) lineTo(axis.x(j), points[j]!!.y)
                }
                drawPath(path, line, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
                path.lineTo(axis.x(i - 1), bottom + font * .33f)
                path.lineTo(axis.x(start), bottom + font * .33f)
                path.close()
                drawPath(path, shade)
            }
            i++
        }
        val showAll = !dense && (count == 1 || axis.step >= font * 3.15f)
        val markerEdge = Color(0xff153d32)
        val border = maxOf(1f, stroke * if (dense) .35f else .55f)
        for (index in points.indices) {
            val p = points[index]
            if (p == null) {
                if (index == selected || !dense) {
                    label(paint, "—", axis.x(index), center.y, font, Color(0xffb1c6ba))
                }
                continue
            }
            if (rank) {
                drawCircle(markerEdge, radius + border * .5f, p)
                drawCircle(tint, radius - border * .5f, p)
            } else {
                val corner = CornerRadius(radius * .2f)
                rotate(45f, p) {
                    val r = radius * .95f
                    val origin = p - Offset(r, r)
                    drawRoundRect(tint, origin, Size(r * 2, r * 2), corner)
                    drawRoundRect(markerEdge, origin, Size(r * 2, r * 2), corner, style = Stroke(border))
                }
            }
            if (index == selected) drawCircle(line, radius + stroke * 1.27f, p,
                style = Stroke(maxOf(1f, stroke * .64f)))
        }
        if (rank) return@Canvas
        for (index in points.indices) {
            if (!showAll && index != selected) continue
            val p = points[index] ?: continue
            val before = points.getOrNull(index - 1)?.y ?: p.y
            val after = points.getOrNull(index + 1)?.y ?: p.y
            val above = (p.y < (before + after) / 2 || p.y > bottom - 1.48f * font) && p.y > font * 1.85f
            val centerY = p.y + font * if (above) -1.16f else 1.16f
            if (!showAll) {
                drawRoundRect(Color(0xef10372e), Offset(p.x - font * 1.52f, centerY - font * .64f),
                    Size(font * 3.04f, font * 1.28f), CornerRadius(font * .22f))
            }
            label(paint, "${values[index]!!.roundToInt()}%", p.x, centerY, font * .97f,
                if (index == selected) Color(0xffedfff5) else Color(0xffb5e7d1), bold = true)
        }
    }
}
