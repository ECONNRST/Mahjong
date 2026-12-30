package dev.riichi.table

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas as InkCanvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.graphics.PathParser
import kotlinx.coroutines.delay
import org.json.JSONObject

/** A deliberate new game can reuse the untouched table behind the lobby.
 * For a restart, wait for the new journal id before showing its title. */
internal class OpenRequest(private val previous: Long, private val reuse: Boolean) {
    fun accepts(id: Long, step: Int, branch: Boolean) =
        id > 0L && (id == previous) == reuse && step == 0 && !branch
}

internal class RoundTitle(board: JSONObject) {
    val wind = "东南西北"[board.getInt("wind").mod(4)].toString()
    val number = (board.getInt("kyoku") - 1).mod(4)
    private val dealer = listOf("自家", "下家", "对家", "上家")[board.getInt("oya")]
    private val repeat = board.optInt("honba")
    val subtitle = if (repeat > 0) "${dealer}坐庄   ·   $repeat 本场" else "${dealer}坐庄"
    val description = wind + "一二三四"[number] + "局，" + subtitle
}

/** The empty stretch of felt between the instrument and the near rack is
 * available until the first play. No hit target or artificial input gate. */
@Composable
internal fun BoxScope.RoundOpening(title: RoundTitle, fast: Boolean, done: () -> Unit) {
    val res = LocalContext.current.resources
    val ink = remember(title, res) {
        RoundInk(title, res.getFont(R.font.hud_ink), res.getFont(R.font.hud_seal))
    }
    val phase = remember(title) { Animatable(.04f) }
    LaunchedEffect(title) {
        phase.animateTo(1f, tween(if (fast) 134 else 226, easing = LinearOutSlowInEasing))
        delay(if (fast) 196L else 520L)
        phase.animateTo(2f, tween(if (fast) 104 else 193))
        done()
    }
    val opening = remember(phase) { derivedStateOf(structuralEqualityPolicy()) { minOf(1f, phase.value) } }
    InkCanvas(
        Modifier.align(Alignment.Center).fillMaxHeight(.16f).aspectRatio(3.84f)
            .testTag("round-opening")
            .semantics { contentDescription = title.description }
            .graphicsLayer {
                val end = (phase.value - 1f).coerceIn(0f, 1f)
                translationY = size.height * (.89f + .078f * (1f - phase.value))
                alpha = minOf(phase.value * 2.8f, 1f - end).coerceIn(0f, 1f)
            }
    ) {
        val canvas = drawContext.canvas.nativeCanvas
        val save = canvas.save()
        canvas.translate(center.x, center.y)
        canvas.scale(size.width / 614f, size.height / 160f)
        ink.draw(canvas, opening.value)
        canvas.restoreToCount(save)
    }
}

private class RoundInk(private val title: RoundTitle, private val brush: Typeface, private val seal: Typeface) {
    // The HUD brush subset contains the winds and 局. These four small pen
    // paths continue its stroke weight without depending on font fallback.
    private val numeral = PathParser.createPathFromPathData(when (title.number) {
        0 -> "M-34 2 Q-22 4 15 -3 Q30 -7 35 2 L30 5 Q9 3 -22 10 Q-30 10 -34 2Z"
        1 -> "M-18 -14 Q-12 -12 9 -18 Q20 -20 22 -13 L-9 -7 Q-15 -7 -18 -14Z " +
            "M-32 19 Q-20 20 14 14 Q30 11 33 20 L27 22 Q13 19 -22 26 Q-29 26 -32 19Z"
        2 -> "M-23 -21 Q-13 -20 13 -26 Q20 -27 23 -21 Q14 -20 -12 -15 Q-19 -14 -23 -21Z " +
            "M-17 -1 Q-6 0 9 -5 Q17 -5 18 1 L-9 6 Q-15 6 -17 -1Z " +
            "M-33 23 Q-19 24 16 17 Q28 15 34 23 Q10 22 -22 29 Q-30 29 -33 23Z"
        else -> "M-31 -19 L-22 -18 L20 -24 Q26 -26 32 -18 L25 21 L19 27 L15 21 L-18 24 " +
            "Q-23 29 -25 22Z M-21 -13 L-18 18 L18 15 L22 -17Z " +
            "M-10 -14 L-3 -13 Q-2 2 -17 12 Q-10 2 -10 -14Z " +
            "M4 -16 L10 -17 L9 -2 Q12 1 20 -1 L17 6 Q2 9 4 -3Z"
    })
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val box = Rect()
    private val wash = LinearGradient(-307f, 0f, 307f, 0f,
        intArrayOf(0x00091714, 0x55142920, 0x8a0c241f.toInt(), 0x55142920, 0x00091714),
        floatArrayOf(0f, .26f, .5f, .74f, 1f), Shader.TileMode.CLAMP)
    private val gold = 0xffffd897.toInt()
    private val ivory = 0xfffff3d5.toInt()

    fun draw(c: Canvas, k: Float) {
        fun text(s: String, x: Float, y: Float, face: Typeface, size: Float) {
            p.typeface = face
            p.textSize = size
            p.getTextBounds(s, 0, s.length, box)
            c.drawText(s, x, y - box.exactCenterY(), p)
        }
        p.color = ivory
        p.shader = wash
        c.drawRect(-307f, -57f, 307f, 62f, p)
        p.shader = null
        p.color = gold
        p.strokeWidth = 1.7f
        for (side in intArrayOf(-1, 1)) {
            val x = side * (156f + 89f*k)
            c.drawLine(side*144f, -13f, x, -13f, p)
            val save = c.save()
            c.rotate(45f, x, -13f)
            c.drawRect(x - 4f, -17f, x + 4f, -9f, p)
            c.restoreToCount(save)
        }
        p.setShadowLayer(3f, .8f, 3f, 0xb500130f.toInt())
        for (i in 0..2) {
            val t = ((k - i * .125f) / .75f).coerceIn(0f, 1f)
            if (t <= 0f) continue
            val save = c.save()
            c.translate((i - 1) * 77f - 9f, -16f + (1f - t) * 16f)
            val scale = 1.15f - .15f*t
            c.scale(scale, scale)
            p.color = ivory
            p.alpha = (255 * t).toInt()
            if (i == 1) c.drawPath(numeral, p) else text(if (i == 0) title.wind else "局", 0f, 0f, brush, 86f)
            c.restoreToCount(save)
        }
        p.clearShadowLayer()
        val alpha = (255 * ((k - .6f) / .4f).coerceIn(0f, 1f)).toInt()
        p.color = gold
        p.alpha = alpha
        text(title.subtitle, 0f, 43f, Typeface.DEFAULT_BOLD, 25f)
        val save = c.save()
        c.rotate(6f, 119f, -2f)
        p.color = 0xffac3b24.toInt()
        p.alpha = alpha
        c.drawRoundRect(103f, -18f, 135f, 14f, 3f, 3f, p)
        p.color = ivory
        p.alpha = alpha
        text("庄", 119f, -2f, seal, 27f)
        c.restoreToCount(save)
    }
}
