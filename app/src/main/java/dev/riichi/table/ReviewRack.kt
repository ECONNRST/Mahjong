package dev.riichi.table

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import dev.riichi.table.ReviewInk.brass
import dev.riichi.table.ReviewInk.celadon
import dev.riichi.table.ReviewInk.ivory
import dev.riichi.table.ReviewInk.lacquer
import kotlin.math.roundToInt
import org.json.JSONObject

// Keep physical slot, legal move and policy group separate. A duplicate can
// be touched independently even though the model scores its discard once.
internal class ReviewRack(board: JSONObject) {
    private val hand = board.optJSONArray("hand")
    val count = hand?.length() ?: 0
    val actions = buildMap<Int, Int> {
        val legal = board.optJSONArray("legal")?.optJSONArray(0) ?: return@buildMap
        for (i in 0 until legal.length()) {
            val move = legal.optJSONObject(i) ?: continue
            val slot = move.optInt("index", -1)
            if (slot !in 0 until count || move.optInt("actor", 0) != 0 || board.discardKey(i) == null) continue
            if (move.optString("pai") == hand?.optString(slot)) put(slot, i)
        }
    }
    private val groups = DiscardGroups(board, actions.values)
    private val copies = actions.values.groupingBy { groups.key(it) }.eachCount()

    val hasCopies = copies.size < actions.size
    fun shared(action: Int) = (copies[groups.key(action)] ?: 0) > 1
    fun linked(slot: Int, neighbor: Int): Boolean {
        val key = groups.key(actions[slot]) ?: return false
        return groups.key(actions[neighbor]) == key
    }

    fun probability(advice: Advice?): Map<Int, Double> {
        val scores = groups.probability(advice)
        return buildMap {
            for (action in actions.values) {
                val key = groups.key(action) ?: continue
                scores[key]?.let { put(action, it) }
            }
        }
    }

    // A call, win or declaration has no associated discard to preview.
    fun initialAction(selected: Int, retry: Int) =
        (if (retry >= 0) retry else selected).takeIf { it in actions.values }
}

private fun DrawScope.rackText(
    paint: Paint, text: String, color: Color, cx: Float, cy: Float, height: Float, width: Float,
    strong: Boolean = true
) {
    paint.color = color.toArgb()
    paint.typeface = if (strong) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    paint.textSize = height
    paint.textSize *= minOf(1f, width / paint.measureText(text).coerceAtLeast(1f))
    drawContext.canvas.nativeCanvas.drawText(text, cx,
        cy - (paint.ascent() + paint.descent()) / 2, paint)
}

// The keyline links adjacent copies at the same height. Each meter has the
// same physical length, so 20% on a pair and 20% on a single read alike.
private fun DrawScope.odds(
    paint: Paint, label: String, value: Double?, center: Float, pitch: Float,
    active: Boolean, preferred: Boolean, joinLeft: Boolean, joinRight: Boolean
) {
    val h = size.height
    val w = pitch * .94f
    val x = center - w / 2
    val top = h * .03f
    val height = h * .872f
    val radius = CornerRadius(height * .13f)
    val edge = maxOf(1f, height * .039f)
    val quiet = !active && !preferred && (value == null || value < .01)
    val tint = when {
        active -> brass
        preferred -> celadon
        quiet -> Color(0xffb5c9bd)
        else -> ivory
    }
    val line = when {
        active || preferred -> tint
        quiet -> celadon.copy(alpha = .23f)
        else -> celadon.copy(alpha = .42f)
    }
    val upper = if (preferred) Color(0xff286554) else Color(0xff1e4238)
    drawRoundRect(Brush.verticalGradient(listOf(upper, Color(0xff0a211d)), top, top + height),
        Offset(x, top), Size(w, height), radius)
    drawRoundRect(line, Offset(x, top), Size(w, height), radius,
        style = Stroke(if (active) edge * 1.75f else edge))
    // Link identical hand discards at the top edge, away from the numbers.
    // A horizontal line between two small percentages looks like a minus.
    val bridge = top + edge
    if (joinLeft) drawLine(celadon, Offset(0f, bridge), Offset(x + radius.x, bridge), edge * 1.6f)
    if (joinRight) drawLine(celadon, Offset(x + w - radius.x, bridge),
        Offset(size.width, bridge), edge * 1.6f)
    // Wide phones can have less vertical room than horizontal room. Use
    // more of the label band there, keeping the track completely separate.
    val compact = height < w * .47f
    val sizeFactor = if (compact) .70f else .61f
    val labelHeight = if (quiet) minOf(height * (sizeFactor - .045f), w * .294f)
        else minOf(height * sizeFactor, w * .33f)
    rackText(paint, label, tint, center, top + height * .38f, labelHeight, w * .88f, !quiet)

    val track = w * .84f
    val start = Offset(center - track / 2, top + height * .732f)
    val thickness = height * .139f
    val cap = CornerRadius(thickness / 2)
    drawRoundRect(Color(0xff04100e), start, Size(track, thickness), cap)
    if (value != null && value > 0) {
        val length = maxOf(1f, track * value.toFloat().coerceAtMost(1f))
        drawRoundRect(celadon, start, Size(length, thickness), cap)
    }
    if (active) {
        val y = top + height - edge
        drawPath(Path().apply {
            moveTo(center - height * .22f, y)
            lineTo(center + height * .22f, y)
            lineTo(center, h + height * .04f)
            close()
        }, brass)
    }
}

// The shelf below the rack is clear even late in a hand, when the third
// row of discards extends nearly to the meters on the shortest display.
private fun DrawScope.stamps(paint: Paint, marks: List<Mark>, center: Float, pitch: Float) {
    val top = size.height * .05f
    val sealHeight = size.height * .86f
    val sealWidth = minOf(pitch * .96f / marks.size, sealHeight * 1.48f)
    val first = center - marks.size * sealWidth * .5f
    marks.forEachIndexed { i, mark ->
        val cx = first + (i + .5f) * sealWidth
        val letter = when (mark.title) {
            "实战" -> "实"
            "重选" -> "试"
            else -> "荐"
        }
        drawRoundRect(if (mark.title == "实战") brass else mark.tint, Offset(cx - sealWidth * .49f, top),
            Size(sealWidth * .98f, sealHeight), CornerRadius(sealHeight * .12f))
        rackText(paint, letter, lacquer, cx, top + sealHeight * .5f, sealHeight * .88f, sealWidth * .92f)
    }
}

@Composable
internal fun ReviewHand(
    board: JSONObject, projection: FloatArray, rack: ReviewRack, marks: List<Mark>,
    scores: Map<Int, Double>, active: Int?, ready: Boolean, tableHeight: Dp,
    crowded: Boolean, inspect: (Int) -> Unit
) {
    if (rack.actions.isEmpty() || projection.size != 16 + 4 * rack.count) return
    val frame = remember(projection, rack.count) { HandRack(projection, rack.count) }
    val flags = remember(marks) { marks.groupBy { it.slot } }
    val paint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }
    }
    val density = LocalDensity.current
    val table = with(density) { tableHeight.toPx() }
    val faceTop = frame.tiles.minOf { it.top }
    // Leave room for the two side panels and the third discard row, including
    // the shortest 20:9 viewport. No review target extends into the transport.
    val reserved = if (crowded) maxOf(.734f, projection[7] / table + .004f) else .700f
    val height = minOf(frame.height * .475f, table * .069f, faceTop - table * reserved).roundToInt()
    if (height <= 0) return
    val top = faceTop - height
    for ((slot, action) in rack.actions) {
        val rect = frame.tiles[slot]
        if (rect.width <= 0 || rect.bottom <= top) continue
        val pitch = minOf(rect.width.toFloat(), frame.height * .78f)
        val center = when (slot) {
            0 -> rect.width - pitch / 2
            rack.count - 1 -> pitch / 2
            else -> rect.width * .5f
        }
        val items = flags[slot].orEmpty()
        val cut = board.actions().getJSONObject(action)
        val title = (if (cut.optBoolean("tsumogiri")) "摸切" else "手切") + tileName(cut.getString("pai"))
        val value = scores[action]
        val label = if (ready) policyPercent(value) else "…"
        val description = buildString {
            append("第${slot + 1}张，$title")
            items.forEach { append("，${it.title}") }
            append(if (!ready) "，等待分析" else if (value == null) "，未提供概率" else "，$REVIEW_POLICY_LABEL $label")
            if (rack.shared(action)) append("，$SHARED_DISCARD_HINT")
        }
        val width = with(density) { rect.width.toDp() }
        val selected = active == action
        val preferred = items.any { it.title == "建议" }
        val at = Modifier.absoluteOffset { IntOffset(rect.left, top) }.width(width)
        Canvas(at.height(with(density) { height.toDp() }).testTag("review-prob-$slot")
            .semantics { contentDescription = description }) {
            odds(paint, label, value, center, pitch, selected, preferred,
                rack.linked(slot, slot - 1), rack.linked(slot, slot + 1))
        }
        val shelf = table.roundToInt() - rect.bottom
        if (items.isNotEmpty() && shelf > 0) {
            Canvas(Modifier.absoluteOffset { IntOffset(rect.left, rect.bottom) }
                .size(width, with(density) { shelf.toDp() })) {
                stamps(paint, items, center, pitch)
            }
        }
        // Separate the label from the key so taps on the actual 3D face and
        // on the meter both work. The result is a preview, never a new play.
        Box(at.height(with(density) { (table.roundToInt() - top).toDp() }).testTag("review-hand-$slot")
            .semantics { this.selected = selected; contentDescription = "查看${title}后的进张" }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
                role = Role.Button) { inspect(action) })
    }
}
