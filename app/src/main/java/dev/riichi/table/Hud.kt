package dev.riichi.table

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas as HudCanvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import org.json.JSONObject

// The far rack occupies a projected half-span of about 0.33 table heights.
// Keep the lookup tray, nameplate and toolbar clear even with a drawn tile.
internal fun reviewCornerFraction(width: Float, height: Float): Float =
    .5f - minOf(.34f * height / width.coerceAtLeast(1f), .194f)

// Scene::update supplies the centre of the left rack at camera height.
// The right rack mirrors it. Keep the same ratio when working in Compose dp.
internal fun FloatArray?.sideRackFraction(): Float =
    if (this != null && size >= 12 && this[0] > 0f && this[10] > 0f) this[10] / (2 * this[0]) else .14f

internal fun FloatArray?.sideRackInset(width: Dp): Dp = width * sideRackFraction()

@Composable
fun TableHud(
    board: JSONObject,
    layout: FloatArray,
    marked: Boolean,
    canMark: Boolean,
    onMark: () -> Unit,
    onMenu: () -> Unit,
    review: Boolean,
    opponent: String,
    landed: Boolean = true,
    priorBoard: JSONObject? = null
) {
    val resources = LocalContext.current.resources
    val art = remember(resources) { TableArt(resources) }
    // Review also needs the public discard that triggered the decision.
    // Only live play runs the impact pulse.
    val discard = remember(board) { latestDiscard(board) }
    val motion = LocalTableMotion.current
    val pulse = remember(board, motion, review) {
        Animatable(if (!review && motion && !landed && discard != null) 1f else 0f)
    }
    if (landed && discard != null) {
        LaunchedEffect(pulse) {
            if (pulse.value > 0f) pulse.animateTo(0f, tween(220))
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        HudCanvas(Modifier.fillMaxSize().semantics {
            contentDescription = buildString {
                append("${tableFormat(board)}，本场 ${board.optInt("honba")}，供托 ${board.optInt("sticks")}")
                for (seat in 0..3) {
                    val wind = "东南西北"[(seat - board.optInt("oya")) and 3]
                    append("，${wind}家 ${board.playerName(seat, opponent)}")
                }
            }
        }) {
            if (layout.size >= 12 && layout[2] > 0f) {
                art.draw(
                    drawContext.canvas.nativeCanvas, board, layout, opponent, size.width, size.height,
                    review, null, if (!review && !landed && discard != null) priorBoard else null
                )
            }
        }
        // Keep the one-shot pulse separate from the labels and dora tray.
        if ((landed || review) && discard != null && layout.size >= 16) {
            HudCanvas(Modifier.fillMaxSize()) {
                art.marker(drawContext.canvas.nativeCanvas, board, layout, discard,
                    size.width, size.height, pulse.value)
            }
        }
        if (review) return@BoxWithConstraints
        val diameter = minOf(maxHeight * .115f, maxWidth * .074f)
        val right = maxWidth - maxWidth * .018f
        val top = maxHeight * .062f - diameter / 2
        // One stationary block under two independently moving caps. Both
        // full-size touch targets extend to the centre of the wood divider.
        HudCanvas(Modifier.absoluteOffset(right - diameter * 2, top).size(diameter * 2, diameter)) {
            val d = size.height
            Timber.frame(drawContext.canvas.nativeCanvas, 0f, d * .04f, size.width, d * .92f,
                d * .09f, d * .105f)
        }
        @Composable
        fun control(kind: HudAction, label: String, fromRight: Float, enabled: Boolean, action: () -> Unit) {
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val travel = keyTravel(pressed)
            HudCanvas(
                Modifier.absoluteOffset(right - diameter * fromRight, top)
                    .size(diameter).semantics { contentDescription = label }
                    .clickable(interactionSource = interaction, indication = null,
                        enabled = enabled, role = Role.Button, onClick = action)
            ) { art.control(drawContext.canvas.nativeCanvas, size.width, kind, enabled, travel.value) }
        }
        control(if (marked) HudAction.MARKED else HudAction.BOOKMARK,
            if (marked) "取消书签" else "添加书签", 2f, canMark, onMark)
        control(HudAction.MENU, "菜单", 1f, true, onMenu)
    }
}

internal enum class HudAction { BOOKMARK, MARKED, MENU }

private fun latestDiscard(board: JSONObject): Int? {
    val events = board.eventsFor(0)
    for (i in events.length() - 1 downTo 0) {
        val event = events.getJSONObject(i)
        when (event.optString("type")) {
            "dahai" -> return event.optInt("actor", -1).takeIf { it in 0..3 }
            "chi", "pon", "daiminkan", "kakan", "ankan", "hora", "ryukyoku", "start_kyoku" -> return null
        }
    }
    return null
}

internal fun currentSeat(board: JSONObject): Int {
    val events = board.optJSONArray("events")?.optJSONArray(0)
    if (events != null) for (i in events.length() - 1 downTo 0) {
        val event = events.optJSONObject(i) ?: continue
        when (event.optString("type")) {
            "dora", "reach_accepted" -> continue
            "dahai", "tsumo", "chi", "pon", "daiminkan", "kakan", "ankan", "reach" ->
                return event.optInt("actor", -1)
            else -> break
        }
    }
    return board.optInt("turn", -1)
}

private const val WINDS = "东南西北"
private const val PLATE_HALF = 55f
private val ivory = 0xfffff4da.toInt()
private val amber = 0xffffce69.toInt()

private inline fun Canvas.at(
    x: Float, y: Float, sx: Float = 1f, sy: Float = sx, paint: Canvas.() -> Unit
) {
    val checkpoint = save()
    translate(x, y)
    scale(sx, sy)
    paint()
    restoreToCount(checkpoint)
}

private fun gradient(y1: Float, y2: Float, vararg colors: Long) =
    LinearGradient(0f, y1, 0f, y2, IntArray(colors.size) { colors[it].toInt() }, null, Shader.TileMode.CLAMP)

private fun polygon(vararg xy: Float) = Path().apply {
    moveTo(xy[0], xy[1])
    for (i in 2 until xy.size step 2) lineTo(xy[i], xy[i+1])
    close()
}

internal class TableArt(resources: Resources) {
    private val atlas = tileFaces(resources)
    private val digits = resources.getFont(R.font.hud_score)
    private val seal = resources.getFont(R.font.hud_seal)
    private val bold = Typeface.DEFAULT_BOLD
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        textAlign = Paint.Align.CENTER
    }
    private val bounds = Rect()
    private val tileSource = Rect()
    private val tileTarget = RectF(0f, 0f, 42f, 55f)

    private fun solid(color: Int, stroke: Float = 0f): Paint = pen.apply {
        shader = null
        this.color = color
        style = if (stroke == 0f) Paint.Style.FILL else Paint.Style.STROKE
        strokeWidth = stroke
    }

    private fun coat(surface: Shader, stroke: Float = 0f): Paint =
        solid(-1, stroke).apply { shader = surface }

    private fun Canvas.text(
        value: String, x: Float, y: Float, px: Float,
        tone: Int = ivory, face: Typeface = bold, limit: Float = 155f
    ) {
        solid(tone)
        pen.typeface = face
        pen.textSize = px
        pen.textScaleX = 1f
        pen.textScaleX = minOf(1f, limit / pen.measureText(value).coerceAtLeast(1f))
        pen.getTextBounds(value, 0, value.length, bounds)
        drawText(value, x, y - bounds.exactCenterY(), pen)
    }

    private val halo = RadialGradient(0f, 0f, 1f, intArrayOf(0xffffdc74.toInt(),
        0x79ffad26, 0x00ffab17), null, Shader.TileMode.CLAMP)
    private fun Canvas.glow(x: Float, y: Float, rx: Float, ry: Float, alpha: Int) = at(x, y, rx, ry) {
        drawCircle(0f, 0f, 1f, coat(halo).apply { this.alpha = alpha })
    }

    private val back = gradient(0f, 55f, 0xffffe099, 0xffc4731b, 0xff8a4b0d)
    private val backInset = gradient(1f, 51f, 0xffffce74, 0xffec9936, 0xffffbe56)

    private fun atlasIndex(tile: String): Int = when (tile) {
        "5mr" -> 27
        "5pr" -> 36
        "5sr" -> 37
        "E", "S", "W", "N", "P", "C", "F" -> 28 + "ESWNPCF".indexOf(tile[0])
        else -> if (tile.length >= 2 && tile[1] in "mps" && tile[0] in '1'..'9')
            9 * "mps".indexOf(tile[1]) + (tile[0] - '1') else -1
    }

    private fun Canvas.indicator(slot: Int) {
        drawRoundRect(-1f, 3f, 43f, 59f, 4f, 4f, solid(0xb4030705.toInt()))
        drawRoundRect(0f, 2f, 42f, 56f, 3.6f, 3.6f, solid(0xff7b4317.toInt()))
        if (slot >= 0) {
            val x = slot % 16 * 128
            val y = slot / 16 * 170
            tileSource.set(x, y, x + 128, y + 170)
            drawBitmap(atlas, tileSource, tileTarget, solid(-1))
        } else {
            drawRoundRect(tileTarget, 3.6f, 3.6f, coat(back))
            drawRoundRect(.85f, 1f, 41.15f, 51f, 3.3f, 3.3f, coat(backInset))
            drawRoundRect(3.7f, 4f, 38.3f, 48f, 2.9f, 2.9f, solid(0x68aa570a, 1f))
            drawLine(3f, 1f, 39f, 1f, solid(0xffffe5a5.toInt(), 1f))
        }
    }

    private val stickEnamel = gradient(-6f, 6f, 0xffffffec, 0xfff5eed9, 0xffdfc99d)

    private fun Canvas.counter(x: Float, hundred: Boolean, count: Int) = at(x, 64f) {
        drawRoundRect(-18f, -5f, 18f, 8f, 2.6f, 2.6f, solid(0xff050f0b.toInt()))
        drawRoundRect(-17f, -6f, 17f, 6f, 2.3f, 2.3f, coat(stickEnamel))
        if (hundred) {
            for (i in 0..3) {
                val dx = (i - 1.5f) * 5.6f
                drawCircle(dx, -2.3f, 1.65f, solid(0xff18211d.toInt()))
                drawCircle(dx, 2.3f, 1.65f, solid(0xff18211d.toInt()))
            }
        } else drawCircle(0f, 0f, 4.1f, solid(0xffc22017.toInt()))
        text(count.toString(), 30f, .5f, 26f, ivory, digits, 22f)
    }

    private fun Canvas.statusTray(board: JSONObject, opponent: String) {
        Timber.frame(this, 0f, 0f, 408f, 94f, 11f, 10f)
        Timber.well(this, 11f, 11f, 386f, 72f, 5f)
        // A mixed table shows each opponent's role at their own seat.
        val mode = if (board.optInt("humanSeats") > 1) "联机" else opponent
        text(tableFormat(board), 50f, 31f, 21f, limit = 62f)
        text(mode, 116f, 31f, 20f, 0xffefcf9c.toInt(), limit = 55f)
        drawLine(25f, 47f, 141f, 47f, solid(0xff071712.toInt(), 1.3f))
        drawLine(25f, 48.2f, 141f, 48.2f, solid(0x34c2dbc2, 1f))
        counter(39f, true, board.optInt("honba"))
        counter(102f, false, board.optInt("sticks"))
        Timber.well(this, 152f, 14f, 242f, 66f, 5f, true)
        val dora = board.optJSONArray("dora")
        for (i in 0..4) at(160f + i * 46f, 19f) {
            indicator(atlasIndex(dora?.optString(i).orEmpty()))
        }
    }

    private val bone = gradient(-17f, 17f, 0xfffffae8, 0xfff6e9ce, 0xffd4b88d)
    private val cinnabar = gradient(-16f, 16f, 0xffcb4934, 0xffa3251b, 0xff862219)

    private fun Canvas.identity(wind: Int, position: String, role: String?, riichi: Boolean, active: Boolean) {
        val half = PLATE_HALF
        val extra = if (role == null) 0f else 9f
        Timber.frame(this, -half, -25f - extra, half * 2, 50f + 2 * extra, 6f, 7f)
        Timber.well(this, 6f - half, -19f - extra, half * 2 - 12, 38f + 2 * extra, 4f)
        at(26f - half, 0f) {
            drawRoundRect(-17f, -16f, 17f, 17f, 4f, 4f, solid(0xff081611.toInt()))
            drawRoundRect(-16f, -15f, 16f, 15f, 3f, 3f, coat(bone))
            drawLine(-13f, -14f, 13f, -14f, solid(0xdffffaf0.toInt(), 1f))
            text(WINDS[wind].toString(), 0f, 0f, 23f,
                if (wind == 0) 0xffa3251b.toInt() else 0xff162f29.toInt(), seal)
        }
        if (role != null) text(role, 18f, -13f, 18f, 0xffefcf9c.toInt(), limit = half * 2 - 57f)
        text(position, 18f, -1f + extra, 23f, if (active) amber else ivory, limit = half * 2 - 57f)
        if (active) {
            glow(18f, 14f + extra, 26f, 5f, 105)
            drawLine(2f, 14f + extra, 34f, 14f + extra, solid(amber, 2.5f))
        }
        if (riichi) at(8f, 38f + extra) {
            drawRoundRect(-29f, -14f, 29f, 16f, 4f, 4f, solid(0x710e0200))
            drawRoundRect(-29f, -14f, 29f, 14f, 4f, 4f, coat(cinnabar))
            drawRoundRect(-27f, -12f, 27f, 12f, 2.5f, 2.5f, solid(0xfff7ccb1.toInt(), 1f))
            text("立直", 0f, 0f, 20f, face = seal)
        }
    }

    private val bookmark = polygon(-11f,-15f, 11f,-15f, 11f,16f, 0f,9f, -11f,16f)

    fun control(canvas: Canvas, diameter: Float, kind: HudAction, enabled: Boolean, travel: Float) =
        canvas.at(0f, 0f, diameter / 100f) {
            val x = if (kind == HudAction.MENU) 6f else 10f
            Timber.key(this, x, 13f, 84f, 74f, 6f, false, travel)
            val ink = if (enabled) ivory else 0x8cfff4da.toInt()
            at(x + 42f, 13f + 74f * (.46f + .055f * travel)) {
                when (kind) {
                    HudAction.MENU -> for (i in -1..1) {
                        drawLine(-15f, i * 10f, 15f, i * 10f, solid(ink, 3.8f))
                    }
                    HudAction.BOOKMARK -> drawPath(bookmark, solid(ink, 3.2f))
                    HudAction.MARKED -> {
                        drawPath(bookmark, coat(cinnabar).apply { if (!enabled) alpha = 135 })
                        drawPath(bookmark, solid(ink, 2.5f))
                        drawCircle(0f, -5f, 3.5f, solid(ink))
                    }
                }
            }
        }

    // Keep the observer's previous tray and seat state only during a live discard.
    // Replay passes a single public position and never consults a later board.
    fun draw(
        canvas: Canvas, board: JSONObject, layout: FloatArray, opponent: String,
        w: Float, h: Float, review: Boolean, discardSeat: Int?, priorBoard: JSONObject? = null
    ) {
        val state = if (!review && priorBoard != null && priorBoard.optInt("kyoku") == board.optInt("kyoku")
            && priorBoard.optInt("wind") == board.optInt("wind")) priorBoard else board
        val players = state.optJSONArray("players") ?: return
        val active = if (state !== board) latestDiscard(board) ?: currentSeat(state) else currentSeat(state)
        val dealer = state.optInt("oya")
        // Leave the near end of the left rack exposed, including a raised kan.
        val scale = minOf(h / 780f, w / 1510f)
        // In the viewer the top-right controls occupy the normal location
        // of the opposite player's name. Move it to the left of their rack.
        val rackEdge = w * reviewCornerFraction(w, h)
        val trayLimit = if (review) rackEdge - w * .032f - scale * PLATE_HALF * 2 else w * .278f
        val trayScale = minOf(h * .102f / 94f, trayLimit / 408f)
        canvas.at(w * .018f, h * .010f, trayScale) { statusTray(state, opponent) }
        val humans = state.optInt("humanSeats")
        val side = maxOf(w * .043f, layout[10] - scale * 123)
        for (seat in 0..3) {
            val x = when (seat) {
                0 -> w * .043f
                1 -> w - side
                2 -> if (review) rackEdge - scale * PLATE_HALF else w * .76f
                else -> side
            }
            val y = when (seat) { 0 -> h * .83f; 2 -> h * (if (review) .061f else .05f); else -> h * .32f }
            canvas.at(x, y, scale) {
                val role = if (humans > 1 && seat != 0)
                    seatRole(seat, opponent, humans, state.optInt("originSeat")) else null
                identity((seat - dealer) and 3, seatPosition(seat), role,
                    players.optJSONObject(seat)?.optBoolean("riichi") == true, active == seat)
            }
        }
        if (discardSeat != null) marker(canvas, board, layout, discardSeat, w, h, 0f)
    }

    private val arrow = polygon(0f,0f, 17f,-10f, 14f,0f, 17f,10f)

    fun marker(canvas: Canvas, board: JSONObject, layout: FloatArray, actor: Int, w: Float, h: Float, pulse: Float) {
        val p = layout.size - 4
        val left = layout[p]
        val top = layout[p+1]
        val right = layout[p+2]
        val bottom = layout[p+3]
        if (right <= left || bottom <= top) return
        val x = (left+right)/2
        val y = (top+bottom)/2
        val valid = when (actor) {
            0 -> y > layout[1] + layout[3]/2
            1 -> x > layout[0] + layout[2]/2
            2 -> y < layout[1] - layout[3]/2
            3 -> x < layout[0] - layout[2]/2
            else -> false
        }
        if (!valid) return
        val unit = minOf(h / 800f, w / 1430f)
        if (pulse > 0f) canvas.at(x, y, unit) {
            val halfW = (right-left)/unit/2
            val halfH = (bottom-top)/unit/2
            val r = 3f + (1f-pulse)*9f
            drawRoundRect(-halfW-r, -halfH-r, halfW+r, halfH+r, 6f, 6f,
                solid(amber, 3f*pulse).apply { alpha = (195*pulse).toInt() })
        }
        val count = board.optJSONArray("players")?.optJSONObject(actor)?.optJSONArray("river")?.length() ?: return
        if (count > 22 && actor % 2 == 1) return
        val onRight = actor == 0 || actor == 1
        val edge = if (onRight) right else left
        val heading = if (onRight) 1f else -1f
        canvas.at(edge + heading*unit*(5f+7f*pulse), y, unit*heading, unit) {
            glow(7f, 0f, 24f, 21f, (88 + pulse*145).toInt())
            drawPath(arrow, solid(0xff39200c.toInt(), 4.7f))
            drawPath(arrow, solid(amber))
            drawLine(1f, 0f, 16f, -9f, solid(0xfffffae4.toInt(), 1.6f))
        }
    }
}
