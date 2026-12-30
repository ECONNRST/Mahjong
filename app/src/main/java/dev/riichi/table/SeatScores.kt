package dev.riichi.table

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Canvas as ScoreCanvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val RICE = 0xfffff6de.toInt()
private const val GILT = 0xffffd584.toInt()
private const val VERMILION = 0xffff9479.toInt()

private fun amount(n: Int) = String.format(Locale.US, "%,d", n).replace('-', '−')
private fun Float.interval(start: Float, length: Float) = ((this - start) / length).coerceIn(0f, 1f)
private fun Float.smooth() = this * this * (3f - 2f * this)

// Positions run from the units digit to the left. Commas are narrower than
// the tabular digit slots. Unchanged places remain still during each carry.
internal class Reel(value: Int) {
    val text = amount(value).reversed()
    val x = FloatArray(text.length)
    var width = 0f
        private set
    init {
        for (i in text.indices) {
            val advance = if (text[i] == ',') .215f else .475f
            x[i] = -width - advance / 2
            width += advance
        }
        for (i in x.indices) x[i] += width / 2
    }
}

// Ties use the original player order, even after the dealer rotates.
internal fun seatPlace(seat: Int, points: (Int) -> Int, originSeat: Int = 0): Int {
    val own = points(seat)
    val order = startingSeat(seat, originSeat)
    return 1 + (0..3).count {
        val score = points(it)
        score > own || (score == own && startingSeat(it, originSeat) < order)
    }
}

internal class SeatScore(board: JSONObject, opponent: String, val seat: Int) {
    val x = when (seat) { 1 -> .824f; 3 -> .176f; else -> .5f }
    val y = when (seat) { 0 -> .835f; 2 -> .165f; else -> .5f }
    val self = seat == 0
    val wind = "东南西北"[(seat - board.getInt("oya") + 4) % 4].toString()
    val name = board.playerName(seat, opponent)
    val position = seatPosition(seat)
    private val result = board.getJSONObject("result")
    private val wins = result.getJSONArray("wins")
    private val win = (0 until wins.length()).firstOrNull { wins.getJSONObject(it).getInt("actor") == seat }
        ?.let { wins.getJSONObject(it) }
    val winner = win != null
    val discarded = (0 until wins.length()).any { wins.getJSONObject(it).optInt("target", -1) == seat && !winner }
    val role = when {
        win != null -> if (win.optInt("target") == seat) "自摸" else "荣和"
        discarded -> "放铳"
        else -> ""
    }
    val dealer = board.getInt("oya") == seat
    val windLabel = if (dealer) "庄" else wind
    private val scores = result.getJSONArray("scores")
    private val end = scores.getInt(seat)
    private val net = result.getJSONArray("deltas").getInt(seat)
    private fun initial(i: Int) = result.optJSONArray("before")?.getInt(i)
        ?: scores.getInt(i) - result.getJSONArray("deltas").getInt(i)
    private val start = initial(seat)
    private val originSeat = board.optInt("originSeat")
    val fromPlace = seatPlace(seat, ::initial, originSeat)
    val toPlace = seatPlace(seat, scores::getInt, originSeat)
    val rank = "第${toPlace}名"
    val openingRank = "第${fromPlace}名"
    val change = if (net > 0) "+${amount(net)}" else amount(net)
    val color = when {
        net > 0 -> GILT
        net < 0 -> VERMILION
        else -> 0xffbbc9bf.toInt()
    }
    val direction = net.compareTo(0)
    val steps = (abs(net) / 100).coerceIn(1, 12)
    val reels = List(steps + 1) { i ->
        Reel(when (i) {
            0 -> start
            steps -> end
            else -> start + (net * i / (steps * 100f)).roundToInt() * 100
        })
    }
    val widest = reels.maxOf { it.width }
    val description = buildString {
        append("${"下右上左"[seat]}方，$rank，${wind}家 $name，开局持点 $start，本局净变动 ")
        if (net > 0) append('+')
        append("$net，结算持点 $end")
        if (fromPlace != toPlace) append("，从${openingRank}到$rank")
        val paid = result.optJSONArray("riichiPaid")?.optInt(seat) ?: 0
        if (paid > 0) append("，立直支出 $paid")
        if (winner) append("，和牌")
        if (role.isNotBlank()) append("，$role")
    }
}

@Composable
internal fun SeatScores(
    board: JSONObject, opponent: String, elapsedMs: () -> Float, modifier: Modifier = Modifier
) {
    val resources = LocalContext.current.resources
    val scores = remember(board, opponent) { List(4) { SeatScore(board, opponent, it) } }
    val description = remember(scores) { scores.joinToString("，") { it.description } }
    val art = remember(resources) {
        SeatArt(resources.getFont(R.font.hud_score), resources.getFont(R.font.hud_seal))
    }
    val time = remember(elapsedMs) {
        derivedStateOf(structuralEqualityPolicy<Float>()) { elapsedMs().coerceIn(0f, 1950f) }
    }
    // Keep the joinery, pins, lettering and glass on a static display list
    // once the last shutter has opened. Only the figures roll after that.
    val shutter = remember(elapsedMs) {
        derivedStateOf(structuralEqualityPolicy<Float>()) { elapsedMs().coerceIn(0f, 295f) }
    }
    Box(modifier.testTag("seat-scores").semantics { contentDescription = description }) {
        ScoreCanvas(Modifier.matchParentSize().graphicsLayer {}) {
            art.paint(drawContext.canvas.nativeCanvas, scores, size.width, size.height, shutter.value,
                housing = true, readout = false)
        }
        ScoreCanvas(Modifier.matchParentSize().graphicsLayer {}) {
            art.paint(drawContext.canvas.nativeCanvas, scores, size.width, size.height, time.value,
                housing = false, readout = true)
        }
    }
}

internal class SeatArt(private val digits: Typeface, private val seal: Typeface) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val paper = LinearGradient(0f, -85f, 0f, -52f,
        0xfffff5d7.toInt(), 0xffe5d1ac.toInt(), Shader.TileMode.CLAMP)
    private val cinnabar = LinearGradient(0f, -85f, 0f, -52f,
        0xffc6553c.toInt(), 0xff8b2d21.toInt(), Shader.TileMode.CLAMP)
    private val home = LinearGradient(0f, -90f, 0f, 90f,
        0xe8774131.toInt(), 0xd8321c16.toInt(), Shader.TileMode.CLAMP)
    private val homeGlass = LinearGradient(0f, -41f, 0f, 34f,
        0xaf301914.toInt(), 0xb3231411.toInt(), Shader.TileMode.CLAMP)
    private var half = 0f

    fun draw(c: Canvas, scores: List<SeatScore>, width: Float, height: Float, ms: Float) =
        paint(c, scores, width, height, ms, housing = true, readout = true)

    fun paint(c: Canvas, scores: List<SeatScore>, width: Float, height: Float, ms: Float,
              housing: Boolean, readout: Boolean) {
        if (ms <= 0f || width <= 0f || height <= 0f) return
        val unit = height * .26f / 200f
        half = minOf(width * .265f, height * .52f) / (2 * unit)
        val roll = ms.interval(995f, 955f).smooth()
        for (seat in scores) {
            val intro = ms.interval(if (seat.winner) 0f else 80f, 215f).smooth()
            if (intro <= 0f) continue
            val saved = c.save()
            c.translate(width * seat.x, height * seat.y)
            c.scale(unit, unit)
            // Clip the reveal to the seat. The centre stays clear even on a double ron.
            if (intro < 1f) {
                if (seat.x > .5f) c.clipRect(half - 2 * half * intro, -100f, half, 100f)
                else c.clipRect(-half, -100f, -half + 2 * half * intro, 100f)
            }
            val reveal = ms.interval(if (seat.direction < 0) 360f else 480f, 215f).smooth()
            with(c) {
                if (housing) {
                    plaque(seat)
                    heading(seat)
                }
                if (readout) {
                    total(seat, roll)
                    if (reveal > 0f) difference(seat, reveal)
                }
            }
            c.restoreToCount(saved)
        }
    }

    private fun Canvas.plaque(s: SeatScore) {
        // A narrow mitred frame leaves 180 units for all three rows.
        val edge = half - 1f
        val rim = 8f
        val recess = edge - rim
        Timber.frame(this, -edge, -99f, 2f * edge, 196f, rim, 11f, true)
        Timber.well(this, -recess, -91f, 2f * recess, 180f, 5f, false)
        Timber.pin(this, -edge + 31f, -95f, 1.8f)
        Timber.pin(this, edge - 31f, -95f, 1.8f)
        if (s.self) {
            p.color = RICE
            p.shader = home
            drawRoundRect(-recess + 2f, -89f, recess - 2f, 87f, 4f, 4f, p)
            p.shader = null
        }

        val glass = half - 18f
        Timber.well(this, -glass, -45f, 2f * glass, 82f, 7f, true)
        if (s.self) {
            p.color = RICE
            p.shader = homeGlass
            drawRoundRect(-glass + 3f, -42f, glass - 3f, 34f, 5f, 5f, p)
            p.shader = null
        }
        p.color = 0x56a8c6b5
        p.strokeWidth = 1f
        drawLine(-glass + 7f, 37f, glass - 7f, 37f, p)
    }

    private fun Canvas.insert(x: Float, span: Float, red: Boolean) {
        p.color = 0xff101b16.toInt()
        drawRoundRect(x - span - 1f, -85f, x + span + 1f, -50f, 5f, 5f, p)
        p.shader = if (red) cinnabar else paper
        drawRoundRect(x - span, -85f, x + span, -52f, 4f, 4f, p)
        p.shader = null
    }

    private fun Canvas.label(text: String, x: Float, y: Float, size: Float, max: Float,
                             color: Int, face: Typeface = Typeface.DEFAULT_BOLD) {
        p.typeface = face
        p.color = color
        p.textSize = size
        p.textSize *= minOf(1f, max.coerceAtLeast(1f) / p.measureText(text))
        drawText(text, x, y - (p.ascent() + p.descent()) * .5f, p)
    }

    private fun Canvas.heading(s: SeatScore) {
        val y = -68.5f
        val windX = -half + 38f
        insert(windX, 17f, s.dealer)
        label(s.windLabel, windX, y, 28f, 31f, if (s.dealer) RICE else 0xff17291f.toInt(), seal)
        val roleX = half - 135f
        val nameStart = -half + 65f
        val nameEnd = if (s.role.isEmpty()) half - 100f else roleX - 41f
        val nameWidth = minOf(125f, nameEnd - nameStart)
        // On a narrow result card the call stamp takes the model's space.
        label(if (nameWidth < 96f) s.position else s.name,
            nameStart + nameWidth * .5f, y, 31f, nameWidth, RICE)
        if (s.role.isNotEmpty()) {
            insert(roleX, 35f, s.discarded)
            label(s.role, roleX, y, 25f, 60f, if (s.discarded) RICE else 0xff8b311d.toInt())
        }
        label(s.rank, half - 56f, y, 26f, 76f, RICE)
    }

    private fun Canvas.total(s: SeatScore, progress: Float) {
        val pos = progress * s.steps
        val step = pos.toInt().coerceAtMost(s.steps - 1)
        val shift = pos - step
        val a = s.reels[step]
        val b = s.reels[step + 1]
        val size = minOf(87f, (2 * half - 52f) / s.widest).coerceAtLeast(1f)
        val saved = save()
        clipRect(-half + 21f, -42f, half - 21f, 34f)
        p.typeface = digits
        p.color = RICE
        p.textSize = size
        val baseline = -4f + size * .34f
        for (i in 0 until maxOf(a.text.length, b.text.length)) {
            val from = a.text.getOrNull(i)
            val to = b.text.getOrNull(i)
            val x1 = a.x.getOrNull(i) ?: b.x[i]
            val x2 = b.x.getOrNull(i) ?: x1
            val x = (x1 + (x2 - x1) * shift) * size
            if (from == to) {
                drawText(a.text, i, i + 1, x, baseline, p)
            } else {
                val dy = 76f * s.direction
                if (from != null) drawText(a.text, i, i + 1, x, baseline - dy * shift, p)
                if (to != null) drawText(b.text, i, i + 1, x, baseline + dy * (1f - shift), p)
            }
        }
        restoreToCount(saved)
    }

    private fun Canvas.difference(s: SeatScore, t: Float) {
        val y = 60f + s.direction * 6f * (1f - t)
        p.color = s.color
        p.alpha = (255f * t).roundToInt()
        p.typeface = digits
        p.textSize = 59f
        p.textSize *= minOf(1f, (half * 2f - 112f).coerceAtLeast(1f) / p.measureText(s.change))
        drawText(s.change, 32f, y + p.textSize * .34f, p)
        label("本局", -half + 50f, 62f, 24f, 50f, 0xffd3daca.toInt())
    }
}
