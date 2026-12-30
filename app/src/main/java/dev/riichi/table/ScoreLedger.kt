package dev.riichi.table

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas as LedgerCanvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.json.JSONObject
import kotlin.math.abs

private const val IVORY = 0xfffff3da.toInt()
private const val GAIN = 0xffffd584.toInt()
private const val CORAL = 0xffff9479.toInt()
private const val MUTED = 0xffc5d4cb.toInt()
private const val FAINT = 0xffa6bcb2.toInt()

private fun grouped(n: Int): String {
    val digits = abs(n.toLong()).toString()
    return buildString {
        if (n < 0) append('−')
        digits.forEachIndexed { i, c ->
            if (i != 0 && (digits.length - i) % 3 == 0) append(',')
            append(c)
        }
    }
}

private fun signed(n: Int) = if (n > 0) "+${grouped(n)}" else grouped(n)
private fun tone(n: Int) = when {
    n > 0 -> GAIN
    n < 0 -> CORAL
    else -> MUTED
}

private class Standing(board: JSONObject, opponent: String, seat: Int) {
    val self = seat == 0
    val order = startingSeat(seat, board.optInt("originSeat"))
    val wind = "东南西北"[(seat - board.getInt("oya") + 4) % 4].toString()
    val name = board.playerName(seat, opponent)
    private val result = board.getJSONObject("result")
    val after = result.getJSONArray("scores").getInt(seat)
    val net = result.getJSONArray("deltas").getInt(seat)
    val before = result.optJSONArray("before")?.getInt(seat) ?: after - net
    val paid = result.optJSONArray("riichiPaid")?.getInt(seat) ?: 0
    val startText = grouped(before)
    val endText = grouped(after)
    val netText = signed(net)
    val paidText = if (paid > 0) signed(-paid) else null
}

@Composable
fun ScoreLedger(board: JSONObject, opponent: String, modifier: Modifier = Modifier) {
    val resources = LocalContext.current.resources
    val ledger = remember(board, opponent, resources) {
        LedgerArt(board, opponent, resources.getFont(R.font.hud_score), resources.getFont(R.font.hud_seal))
    }
    LedgerCanvas(modifier.graphicsLayer {}.semantics { contentDescription = ledger.summary }) {
        if (size.height > 0f && size.width > 0f) {
            ledger.draw(drawContext.canvas.nativeCanvas, size.width, size.height)
        }
    }
}

private class LedgerArt(board: JSONObject, opponent: String, val digits: Typeface, val seal: Typeface) {
    val rows = (0..3).map { Standing(board, opponent, it) }
        .sortedWith(compareByDescending<Standing> { it.after }.thenBy { it.order })
    val title = if (board.optBoolean("done")) "最终排名" else "当前排名"
    val summary = buildString {
        append(title)
        rows.forEachIndexed { index, row ->
            with(row) {
                append("，第${index + 1}名，${wind}家 $name，开局持点 $before，本局净变动 ")
                if (net > 0) append('+')
                append("$net，结算持点 $after")
                if (paid > 0) append("，立直支出 $paid")
            }
        }
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun Canvas.text(value: String, x: Float, y: Float, size: Float, color: Int,
                            width: Float, face: Typeface = Typeface.DEFAULT_BOLD,
                            align: Paint.Align = Paint.Align.CENTER) {
        paint.color = color
        paint.typeface = face
        paint.textAlign = align
        paint.textSize = size
        paint.textScaleX = 1f
        paint.textScaleX = minOf(1f, width / paint.measureText(value))
        drawText(value, x, y + if (face == digits) size * .35f else -(paint.ascent() + paint.descent()) / 2, paint)
    }

    private fun Canvas.payment(x: Float, y: Float, width: Float, amount: String) {
        val stick = minOf(41f, width * .32f)
        paint.color = 0x70030b09
        drawRoundRect(x, y - 3f, x + stick, y + 6f, 2f, 2f, paint)
        paint.color = 0xffd2b989.toInt()
        drawRoundRect(x, y - 4.5f, x + stick, y + 4.5f, 2f, 2f, paint)
        paint.color = IVORY
        drawRoundRect(x, y - 4.5f, x + stick, y + 3f, 2f, 2f, paint)
        paint.color = 0xffbd3326.toInt()
        drawCircle(x + stick / 2, y - .75f, 3f, paint)
        text(amount, x + stick + 8f, y, 26f, 0xffe7a590.toInt(), width - stick - 8f, digits, Paint.Align.LEFT)
    }

    fun draw(c: Canvas, width: Float, height: Float) = with(c) {
        val unit = height / 248f
        val full = width / unit
        val span = minOf(full, 1800f) * .91f
        val edge = (full - span) / 2
        val saved = save()
        scale(unit, unit)
        translate(edge, 0f)

        // Reserve the same space after every name. A riichi payment is part
        // of the displayed net and never changes the position of a column.
        val rankX = span * .063f
        val windX = span * .167f
        val nameX = windX + 32f
        val startX = span * .592f
        val netX = span * .788f
        val endX = span * .984f
        val valueWidth = span * .175f
        // Share the space after the wind on small screens. Keep 94 units for
        // the riichi stick and amount when the full model and position fit.
        val available = startX - valueWidth - nameX - 20f
        val nameWidth = minOf(144f, maxOf(available * .48f, available - 94f))
        val stickX = nameX + nameWidth + 12f
        val stickWidth = minOf(130f, available - nameWidth)
        text(title, rankX, 27f, 22f, FAINT, span * .118f)
        text("座风", windX + 43f, 27f, 22f, MUTED, 100f)
        text("开局持点", startX, 27f, 22f, FAINT, valueWidth, align = Paint.Align.RIGHT)
        text("本局净变动", netX, 27f, 23f, MUTED, valueWidth, align = Paint.Align.RIGHT)
        text("结算持点", endX, 27f, 23f, MUTED, valueWidth, align = Paint.Align.RIGHT)
        paint.color = 0x5086ab9d
        drawRect(0f, 48f, span, 49f, paint)

        val pitch = 45f
        rows.forEachIndexed { rank, row ->
            val top = 48f + rank * pitch
            val y = top + pitch / 2
            if (row.self) {
                paint.color = 0xff203e36.toInt()
                drawRoundRect(-4f, top + 1f, span + 4f, top + pitch, 4f, 4f, paint)
                paint.color = 0xffdf9571.toInt()
                drawRoundRect(-4f, top + 4f, 1f, top + pitch - 3f, 2f, 2f, paint)
            }
            text("第${rank + 1}名", rankX, y, 23f, if (row.self) MUTED else FAINT, span * .112f)
            paint.color = 0xff0d1d18.toInt()
            drawRoundRect(windX - 18f, y - 16f, windX + 18f, y + 19f, 5f, 5f, paint)
            paint.color = if (row.self) 0xffa03929.toInt() else 0xffeee1c4.toInt()
            drawRoundRect(windX - 17f, y - 17f, windX + 17f, y + 16f, 4f, 4f, paint)
            text(row.wind, windX, y - 1f, 28f, if (row.self) IVORY else 0xff142d25.toInt(), 31f, seal)
            text(row.name, nameX, y, minOf(26f, nameWidth / 4.2f), IVORY, nameWidth, align = Paint.Align.LEFT)
            row.paidText?.let { payment(stickX, y, stickWidth, it) }
            text(row.startText, startX, y, 32f, FAINT, valueWidth, digits, Paint.Align.RIGHT)
            text(row.netText, netX, y, 41f, tone(row.net), valueWidth, digits, Paint.Align.RIGHT)
            text(row.endText, endX, y, 41f, IVORY, valueWidth, digits, Paint.Align.RIGHT)
        }
        restoreToCount(saved)
    }
}
