package dev.riichi.table

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas as InkCanvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject

@Composable
internal fun MatchAnnouncement(board: JSONObject?, fast: Boolean) {
    if (board == null || board.settled()) return
    val stream = remember { DeclarationStream(mutableStateListOf()) }
    SideEffect { stream.accept(board, fast) }
    if (stream.visible.isEmpty()) return
    val motion = LocalTableMotion.current
    val resources = LocalContext.current.resources
    val face = remember(resources) { resources.getFont(R.font.hud_ink) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        for (cue in stream.visible) key(cue) {
            val art = remember(face) { DeclarationInk(cue, face) }
            val phase = remember(motion) { Animatable(if (motion) .14f else 2f) }
            // Only the short seal press redraws the ink. Travel and fade
            // transform the cached layer. No animation runs during the hold.
            val stamp = remember(phase) {
                derivedStateOf(structuralEqualityPolicy()) { (phase.value - 1f).coerceIn(0f, 1f) }
            }
            LaunchedEffect(phase) {
                val time = cue.timing
                if (motion) {
                    phase.animateTo(1f, tween(time.enter, easing = LinearOutSlowInEasing))
                    phase.animateTo(2f, tween(time.press))
                    delay(time.hold.toLong())
                    phase.animateTo(3f, tween(time.fade))
                } else delay(time.total.toLong())
                stream.visible.remove(cue)
            }
            val frame = cue.frame(maxWidth.value, maxHeight.value)
            InkCanvas(
                Modifier.absoluteOffset((frame.x - frame.width / 2).dp, (frame.y - frame.height / 2).dp)
                    .size(frame.width.dp, frame.height.dp)
                    .semantics {
                        contentDescription = cue.description
                        liveRegion = LiveRegionMode.Polite
                    }
                    .graphicsLayer {
                        val t = phase.value
                        val travel = (1f - t).coerceAtLeast(0f)
                        alpha = minOf(1f, t * 1.8f, 3f - t).coerceIn(0f, 1f)
                        // Enter from the declaring seat. The distant rack has
                        // less headroom so its travel stays inside the gap.
                        translationX = when (cue.seat) {
                            1 -> size.width * .16f * travel
                            3 -> -size.width * .16f * travel
                            else -> 0f
                        }
                        translationY = when (cue.seat) {
                            0 -> size.height * .13f * travel
                            2 -> -size.height * .08f * travel
                            else -> 0f
                        }
                        val scale = 1f - (if (cue.reach) .21f else .14f) * travel
                        scaleX = scale
                        scaleY = scale
                    }
            ) {
                art.draw(drawContext.canvas.nativeCanvas, minOf(size.width / cue.width, size.height / cue.height), stamp.value)
            }
        }
    }
}

private class DeclarationInk(private val cue: Declaration, face: Typeface) {
    private val a = cue.radiusX
    private val b = cue.radiusY
    private val kan = cue.word.endsWith("杠")
    private val script = if (cue.reach) CallScript("立", face, CallTone.Sumi)
        else CallScript(cue.word.takeLast(1), face, CallTone.Paper)
    private val second = if (cue.reach) CallScript("直", face, CallTone.Sumi) else null
    private val seal = CallSeal(cue.wind)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // The subset brush font has 杠 via CallScript, but no 明/暗/加.
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        textSize = 26f
    }
    private val paper = if (cue.reach) null else Washi(2 * a, 2 * b)
    private val slip = Path().apply {
        addRoundRect(-a, -b, a, b, 4f, 4f, Path.Direction.CW)
    }
    private val lacquer = if (!cue.reach) null else LinearGradient(-a, -b, a, b,
        intArrayOf(0xff541816.toInt(), 0xffa92f1e.toInt(), 0xff8b2018.toInt(), 0xff43100f.toInt()),
        null, Shader.TileMode.CLAMP)

    fun draw(canvas: Canvas, u: Float, stamp: Float) = with(canvas) {
        val saved = save()
        translate((a + 8f) * u, (b + 10f) * u)
        scale(u, u)
        Timber.frame(this, -a - 5f, -b - 5f, a * 2 + 10f, b * 2 + 10f, 5f, 7f)
        Timber.well(this, -a - 1f, -b - 1f, a * 2 + 2f, b * 2 + 2f, 5f)
        val lift = 1f - stamp
        if (paper != null) {
            paper.draw(this, slip)
            pen.style = Paint.Style.STROKE
            pen.color = 0x32ae3524
            pen.strokeWidth = 4f
            drawArc(-35f, -35f, 35f, 35f, 59f, 314f, false, pen)
            pen.strokeWidth = 1f
            drawArc(-31f, -31f, 31f, 31f, 90f, 212f, false, pen)
            if (kan) {
                pen.style = Paint.Style.FILL
                pen.color = 0xff971e16.toInt()
                drawText(cue.word, 0, 1, -28f, -10f, pen)
                script.draw(this, 6f, 2f, 65f)
            } else script.draw(this, -3f, -2f, 79f)
        } else {
            pen.style = Paint.Style.FILL
            pen.color = android.graphics.Color.WHITE
            pen.shader = lacquer
            drawPath(slip, pen)
            pen.shader = null
            pen.style = Paint.Style.STROKE
            pen.strokeWidth = 1.6f
            pen.color = 0xfff1c57c.toInt()
            drawRoundRect(-a + 3f, -b + 3f, a - 3f, b - 3f, 3f, 3f, pen)
            // An open gold brush ring closes as the second stroke settles.
            pen.color = 0x55ffce74
            pen.strokeWidth = 3.5f
            drawArc(-35f, -35f, 35f, 35f, 119f, 220f + 104f * stamp, false, pen)
            val dx = if (cue.vertical) 0f else 35f
            val dy = if (cue.vertical) 35f else 0f
            script.draw(this, -dx - 2f, -dy - 2f, 72f)
            second?.draw(this, dx - 2f, dy - 2f, 72f + lift * 9f)
        }
        // The seat mark stays readable from the first frame, even on kans.
        // Its ivory rim separates cinnabar from the darker riichi lacquer.
        val side = 35f + 5f * lift
        val y = b - 10f - 8f * lift
        if (cue.reach) {
            val token = save()
            rotate(-4f, a, y)
            val r = side / 2f + 1.5f
            pen.style = Paint.Style.FILL
            pen.color = 0xffffdf9f.toInt()
            drawRoundRect(a - r, y - r, a + r, y + r, 3f, 3f, pen)
            restoreToCount(token)
        }
        seal.draw(this, a, y, side)
        restoreToCount(saved)
    }
}
