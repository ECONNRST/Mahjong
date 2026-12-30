package dev.riichi.table

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Canvas as TrailCanvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

private fun Float.progress(start: Float, duration: Float) = ((this - start) / duration).coerceIn(0f, 1f)

/** A winner cut-in and payment cues on the four edges. No line crosses the playing field. */
@Composable
internal fun TransferTrails(board: JSONObject, elapsedMs: () -> Float, modifier: Modifier = Modifier) {
    val resources = LocalContext.current.resources
    val art = remember(board, resources) {
        val result = board.getJSONObject("result")
        val wins = result.getJSONArray("wins")
        val payments = scoreTransfers(result)
        val atlas = if (wins.length() > 0) tileFaces(resources) else null
        val digits = resources.getFont(R.font.hud_score)
        val brush = resources.getFont(R.font.hud_ink)
        List(4) { i ->
            val win = (0 until wins.length()).firstOrNull { wins.getJSONObject(it).optInt("actor") == i }
                ?.let { wins.getJSONObject(it) }
            SeatCue(i, win, digits, brush, atlas, payments.any { it.from == i }, payments.any { it.to == i })
        }
    }
    val time = remember(elapsedMs) {
        derivedStateOf(structuralEqualityPolicy<Float>()) { elapsedMs().coerceAtMost(1320f) }
    }
    TrailCanvas(modifier.fillMaxSize()) {
        val ms = time.value
        if (ms > 0f && ms < 1320f && size.height > 0 && size.width > 0) {
            for (cue in art) cue.draw(drawContext.canvas.nativeCanvas, size.width, size.height, ms)
        }
    }
}

private class SeatCue(
    seat: Int, win: JSONObject?, private val digits: Typeface, private val brush: Typeface,
    private val tiles: Bitmap?,
    private val paid: Boolean, private val received: Boolean
) {
    private val x = when (seat) { 1 -> .824f; 3 -> .176f; else -> .5f }
    private val y = when (seat) { 0 -> .835f; 2 -> .165f; else -> .5f }
    private val title = when {
        win == null -> ""
        win.optInt("target") == seat -> "自摸"
        else -> "荣和"
    }
    private val points = win?.let { event ->
        val amounts = event.optJSONArray("deltas")
        if (amounts == null || amounts.length() != 4 || event.isNull("deposits")) null
        else String.format(Locale.US, "%,d", amounts.getInt(seat) - event.getInt("deposits"))
    }
    private val high = win != null && (win.optBoolean("yakuman") || win.optInt("han") >= 5)
    private val face = win?.optString("pai")?.takeIf { it.isNotBlank() && it != "null" }?.let {
        val n = atlasSlot(it)
        val left = n % 16 * 128
        val top = n / 16 * 170
        Rect(left, top, left + 128, top + 170)
    }
    private val bounds = RectF()
    private val fill = LinearGradient(0f, -95f, 0f, 95f,
        0xfff8f1de.toInt(), 0xffdbcfb2.toInt(), Shader.TileMode.CLAMP)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun draw(c: Canvas, width: Float, height: Float, ms: Float) {
        if (title.isEmpty() && !paid && !received) return
        val unit = height * .26f / 200f
        val half = minOf(width * .265f, height * .52f) / (2 * unit)
        val saved = c.save()
        c.translate(width * x, height * y)
        c.scale(unit, unit)
        c.clipRect(-half, -100f, half, 100f)
        if (title.isNotEmpty() && ms < 970f) intro(c, half, ms)
        if (paid) stick(c, half, ms.progress(540f, 490f), false)
        if (received) stick(c, half, ms.progress(850f, 470f), true)
        c.restoreToCount(saved)
    }

    private fun intro(c: Canvas, half: Float, ms: Float) {
        val saved = c.save()
        val enter = 1f - ms.progress(0f, 210f)
        val exit = ms.progress(775f, 195f)
        val offset = (enter * enter - exit * exit) * 2 * half
        c.translate(if (x > .5f) offset else -offset, 0f)
        val edge = half - 2f
        pen.color = 0xff102623.toInt()
        c.drawRoundRect(-edge, -98f, edge, 98f, 17f, 17f, pen)
        pen.shader = fill
        c.drawRoundRect(-edge + 4f, -94f, edge - 4f, 94f, 14f, 14f, pen)
        pen.shader = null
        pen.color = 0xffae3f2f.toInt()
        pen.style = Paint.Style.STROKE
        pen.strokeWidth = if (high) 3f else 1.6f
        c.drawRoundRect(-edge + 10f, -88f, edge - 10f, 88f, 10f, 10f, pen)
        pen.style = Paint.Style.FILL
        val cx = if (face != null) -half * .29f else 0f
        pen.typeface = brush
        pen.textAlign = Paint.Align.CENTER
        pen.textSize = if (high) 89f else 82f
        pen.textSize *= minOf(1f, (half * 1.18f) / pen.measureText(title))
        val center = if (points == null) 0f else -39f
        c.drawText(title, cx, center - (pen.ascent() + pen.descent()) / 2, pen)
        if (points != null) {
            pen.typeface = digits
            pen.color = 0xff193632.toInt()
            pen.textSize = 70f
            pen.textSize *= minOf(1f, (half * 1.18f - 38f) / pen.measureText(points))
            val length = pen.measureText(points)
            c.drawText(points, cx - 15f, 50f + pen.textSize * .34f, pen)
            pen.typeface = Typeface.DEFAULT_BOLD
            pen.textSize = 25f
            c.drawText("点", cx + length / 2 + 4f, 65f, pen)
        }
        if (face != null && tiles != null) {
            val inset = c.save()
            c.translate(half * .60f, 0f)
            c.rotate(-9f * enter)
            val lift = (1f - ms.progress(60f, 240f)) * 42f
            bounds.set(-48f, -68f + lift, 48f, 68f + lift)
            pen.color = 0xff625740.toInt()
            c.drawRoundRect(bounds, 9f, 9f, pen)
            bounds.inset(3f, 3f)
            c.drawBitmap(tiles, face, bounds, pen)
            c.restoreToCount(inset)
        }
        c.restoreToCount(saved)
    }

    private fun stick(c: Canvas, half: Float, t: Float, incoming: Boolean) {
        if (t <= 0f || t >= 1f) return
        val side = minOf(1f, t * 6, (1f - t) * 6)
        val center = (if (incoming) 1f else -1f) * (1f - 2f * t) * (half - 55f)
        pen.color = if (incoming) 0xffcdb285.toInt() else 0xffbb5243.toInt()
        pen.alpha = (145 * side).roundToInt()
        c.drawRoundRect(center - 35f, 86f, center + 35f, 98f, 5f, 5f, pen)
        pen.color = 0xfffff9e7.toInt()
        pen.alpha = (255 * side).roundToInt()
        c.drawRoundRect(center - 28f, 89f, center + 28f, 95f, 3f, 3f, pen)
        pen.color = 0xffa53625.toInt()
        pen.alpha = (255 * side).roundToInt()
        c.drawCircle(center, 92f, 2.4f, pen)
    }
}
