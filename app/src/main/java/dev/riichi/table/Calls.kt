package dev.riichi.table

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas as CallCanvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color as CueColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.json.JSONObject

private enum class ButtonArt(val title: String, val width: Int, val tone: CallTone) {
    Chi("吃", 246, CallTone.Paper),
    Pon("碰", 246, CallTone.Paper),
    OpenKan("明杠", 278, CallTone.Paper),
    ClosedKan("暗杠", 278, CallTone.Paper),
    AddedKan("加杠", 278, CallTone.Paper),
    Reach("立直", 192, CallTone.Vermilion),
    Abort("九种九牌", 238, CallTone.Paper),
    Ron("荣和", 192, CallTone.Vermilion),
    Tsumo("自摸", 192, CallTone.Vermilion),
    Pass("过", 113, CallTone.Sumi);

    val kan get() = this == OpenKan || this == ClosedKan || this == AddedKan
}

private fun faceSlot(pai: String) = when (pai) {
    "5mr" -> 27
    "5pr" -> 36
    "5sr" -> 37
    else -> if (pai.length == 1) 28 + "ESWNPCF".indexOf(pai[0])
            else "mps".indexOf(pai[1]) * 9 + (pai[0] - '1')
}

private fun spokenTile(pai: String): String {
    if (pai.length == 1) return "东南西北白中发"["ESWNPCF".indexOf(pai[0])].toString()
    val red = if (pai.endsWith('r')) "赤" else ""
    return red + pai[0] + "万筒索"["mps".indexOf(pai[1])]
}

private data class Miniature(val tile: String, val incoming: Boolean) {
    val slot = faceSlot(tile)
    val source = Rect(slot % 16 * 128, slot / 16 * 170, slot % 16 * 128 + 128, slot / 16 * 170 + 170)
}

private class CallChoice(val index: Int, val art: ButtonArt, action: JSONObject) {
    val consumed = action.optJSONArray("consumed")?.let { a ->
        List(a.length()) { a.getString(it) }.sorted()
    }.orEmpty()
    private val added = action.optString("pai")
    // Keep the established spoken action even though the visual preview now
    // includes the called tile. Identify that copy before sorting red fives.
    val description = (listOf(art.title) +
        (if (art == ButtonArt.AddedKan) listOf(added) else consumed).map(::spokenTile)).joinToString(" ")
    val preview = if (art == ButtonArt.Chi || art == ButtonArt.Pon || art.kan) {
        buildList<Miniature> {
            if (art != ButtonArt.ClosedKan && added.isNotEmpty()) add(Miniature(added, true))
            consumed.forEach { add(Miniature(it, false)) }
        }.sortedBy { it.tile.first() }
    } else emptyList()
}

private fun choices(board: JSONObject): List<CallChoice> {
    val legal = board.actions()
    return (0 until legal.length()).mapNotNull { index ->
        val action = legal.getJSONObject(index)
        val art = when (action.getString("type")) {
            "chi" -> ButtonArt.Chi
            "pon" -> ButtonArt.Pon
            "daiminkan" -> ButtonArt.OpenKan
            "ankan" -> ButtonArt.ClosedKan
            "kakan" -> ButtonArt.AddedKan
            "reach" -> ButtonArt.Reach
            "ryukyoku" -> ButtonArt.Abort
            "hora" -> if (action.optInt("target", 0) == 0) ButtonArt.Tsumo else ButtonArt.Ron
            "none" -> ButtonArt.Pass
            else -> return@mapNotNull null
        }
        CallChoice(index, art, action)
    }.sortedByDescending { it.art.ordinal }
}

// The renderer keeps equal tiles in rack order, leaving the rightmost
// copies to join the meld. Compare the full MJAI name, including a red five.
private fun consumedSlots(board: JSONObject, calls: List<CallChoice>): List<Int> {
    val call = calls.singleOrNull { it.art == ButtonArt.Chi || it.art == ButtonArt.Pon }
        ?: return emptyList()
    if (call.consumed.size != 2) return emptyList()
    val hand = board.getJSONArray("hand")
    val needed = call.consumed.toMutableList()
    val slots = mutableListOf<Int>()
    for (slot in hand.length() - 1 downTo 0) {
        if (needed.remove(hand.getString(slot))) slots.add(slot)
        if (needed.isEmpty()) return slots
    }
    return emptyList()
}

@Composable
fun CallButtons(
    board: JSONObject, offered: Boolean = true, projection: FloatArray? = null, onAction: (Int) -> Unit
) {
    if (!offered) return
    val calls = remember(board) { choices(board) }
    if (calls.isEmpty()) return
    val resources = LocalContext.current.resources
    val face = remember(resources) { resources.getFont(R.font.hud_ink) }
    val faces = if (calls.any { it.preview.isNotEmpty() }) remember(resources) {
        tileFaces(resources)
    } else null
    val motion = LocalTableMotion.current
    val arrival = remember(board, motion) { Animatable(if (motion) .15f else 1f) }
    LaunchedEffect(arrival) {
        if (motion) {
            arrival.animateTo(1.055f, tween(108, easing = LinearOutSlowInEasing))
            arrival.animateTo(1f, tween(66))
        }
    }
    val slots = remember(calls) { consumedSlots(board, calls) }
    if (slots.isNotEmpty() && projection != null && projection.size == 16 + board.getJSONArray("hand").length() * 4) {
        // Share the button's single arrival beat. This overlay has no touch
        // targets and never changes the hand's selected or raised slot.
        CallCanvas(Modifier.fillMaxSize()) {
            val t = arrival.value.coerceIn(0f, 1f)
            for (slot in slots) {
                val i = 12 + slot * 4
                val w = projection[i + 2] - projection[i]
                if (w <= 0f) continue
                val x = (projection[i] + projection[i + 2]) * .5f
                val y = projection[i + 1] - w * .031f
                val start = Offset(x - w * .31f * t, y)
                val end = Offset(x + w * .31f * t, y)
                drawLine(CueColor(0xff123c36), start, end, w * .084f, StrokeCap.Round, alpha = t * .86f)
                drawLine(CueColor(0xff8aebc9), start, end, w * .045f, StrokeCap.Round, alpha = t)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Fit the wooden base above the hand. Narrow tablets use the empty
        // space above Pass when the third row of discards fills the corner.
        val unit = minOf(maxHeight / 830, maxWidth / 1600)
        val players = board.getJSONArray("players")
        val near = players.getJSONObject(0).getJSONArray("river").length()
        val player = players.getJSONObject(1)
        val side = player.getJSONArray("river").length()
        val inset = projection.sideRackInset(maxWidth) +
            maxHeight * (if (player.getJSONArray("melds").length() > 0) .058f else .028f)
        val nearReserve = if (near < 3) .028f else .188f + (near - 18).coerceIn(0, 4) * .054f
        val sideReserve = when {
            side == 0 -> .19f
            side <= 6 -> .28f
            side <= 12 -> .35f
            else -> .421f
        }
        val bottom = maxHeight * .734f
        val stride = unit * 103
        val maxRows = if (calls.size > 3 && maxWidth < maxHeight * 1.75f) 4 else 3
        var start = 0
        var row = 0
        while (start < calls.size) {
            val right = maxWidth - inset - maxHeight * (.01f * row)
            val reserve = if (row == 0) nearReserve else maxOf(sideReserve, nearReserve)
            val room = maxOf(unit * 170, right - maxWidth / 2 - maxHeight * reserve)
            val rowsLeft = maxRows - row
            val needed = (calls.size - start + rowsLeft - 1) / rowsLeft
            var count = 1
            var width = 22 + calls[start].art.width
            while (start + count < calls.size) {
                val next = width + 20 + calls[start + count].art.width
                if (count >= needed && unit * next * .82f > room) break
                width = next
                count++
            }
            val scale = minOf(1f, room / (unit * width))
            val dx = unit * scale
            val dy = unit * maxOf(.84f, scale)
            val rowWidth = dx * width
            val rowHeight = dy * 94
            val items = calls.subList(start, start + count)
            Box(Modifier.absoluteOffset(right - rowWidth, bottom - stride * row - rowHeight)
                .size(rowWidth, rowHeight)
                .graphicsLayer {
                    val t = arrival.value
                    alpha = t.coerceIn(0f, 1f)
                    translationY = size.height * .10f * (1f - t)
                }
            ) {
                val base = remember(items) { CallBase(items) }
                CallCanvas(Modifier.fillMaxSize()) {
                    base.draw(drawContext.canvas.nativeCanvas, size.width, size.height)
                }
                // Pass is always first in the action order and rightmost on
                // the bottom base. A rib is wood, never part of a key's bounds.
                var edge = width - 11
                for (item in items) {
                    edge -= item.art.width
                    key(item) {
                        CallButton(item, face, faces, Modifier.absoluteOffset(dx * edge, dy * 11)
                            .size(dx * item.art.width, dy * 72), onAction)
                    }
                    edge -= 20
                }
            }
            row++
            start += count
        }
    }
}

@Composable
private fun CallButton(
    choice: CallChoice, face: Typeface, faces: Bitmap?, modifier: Modifier, onAction: (Int) -> Unit
) {
    val art = remember(choice, face) { CallPlate(choice, face) }
    val interactions = remember(choice) { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val travel = keyTravel(pressed)
    CallCanvas(modifier.semantics { contentDescription = choice.description }
        .clickable(interactionSource = interactions, indication = null, role = Role.Button) {
            onAction(choice.index)
        }
    ) {
        art.draw(drawContext.canvas.nativeCanvas, size.width, size.height, faces, travel.value)
    }
}

private class CallBase(private val items: List<CallChoice>) {
    private val baseWidth = 22f + items.sumOf { it.art.width } + 20f * (items.size - 1)
    private val rib = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, 18f, 0f,
            intArrayOf(0xbc1d0c05.toInt(), 0x48381808, 0x4affc787, 0x10ffd39b, 0x22351605,
                0xaa1a0906.toInt(), 0xdb160705.toInt()),
            floatArrayOf(0f, .16f, .21f, .36f, .72f, .82f, 1f), Shader.TileMode.CLAMP)
    }

    fun draw(canvas: Canvas, w: Float, h: Float) = with(canvas) {
        val saved = save()
        scale(w / baseWidth, h / 94f)
        Timber.frame(this, 0f, 0f, baseWidth, 94f, 11f, 9f, false)
        translate(baseWidth - 11f, 0f)
        for (i in 0 until items.lastIndex) {
            translate(-items[i].art.width - 20f, 0f)
            drawRoundRect(1f, 10f, 19f, 84f, 3f, 3f, rib)
        }
        restoreToCount(saved)
    }
}

private class CallPlate(private val choice: CallChoice, face: Typeface) {
    private val art = choice.art
    private val script = CallScript(if (art.kan) "杠" else art.title, face, art.tone)
    private val seal = when {
        art.kan -> CallSeal(art.title.take(1))
        art == ButtonArt.Ron || art == ButtonArt.Tsumo -> CallSeal("和")
        art.tone == CallTone.Vermilion -> CallSeal()
        else -> null
    }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val mini = RectF()

    fun draw(canvas: Canvas, w: Float, h: Float, faces: Bitmap?, travel: Float) = with(canvas) {
        val saved = save()
        val width = art.width.toFloat()
        val sx = w / width
        val sy = h / 72f
        Timber.key(this, 0f, 0f, w, h, 7f * minOf(sx, sy), art != ButtonArt.Pass, travel)
        // Read travel only during paint. The hit rectangle and frame never move.
        translate(0f, h * (.46f + travel * .055f))
        scale(sx, minOf(sy, sx * 1.12f))
        if (choice.preview.isNotEmpty() && faces != null) {
            val wellWidth = if (art.kan) 151f else 130f
            val start = width - 10f - wellWidth
            Timber.well(this, start, -26f, wellWidth, 52f, 5f, true)
            tiles(faces, start + wellWidth / 2f)
            script.draw(this, if (art.kan) 70f else 55f, 0f, 54f)
            seal?.draw(this, 26f, -7f, 26f)
        } else {
            val size = when (art) {
                ButtonArt.Pass -> 52f
                ButtonArt.Abort -> 48f
                else -> 54f
            }
            script.draw(this, width / 2f - if (seal != null) 8f else 0f, 0f, size)
            seal?.draw(this, width - 28f, 10f, 22f)
        }
        restoreToCount(saved)
    }

    private fun Canvas.tiles(bitmap: Bitmap, center: Float) {
        val count = choice.preview.size
        val width = if (count == 4) 30f else 33f
        val pitch = width + 5f
        val start = center - ((count - 1) * pitch + width) / 2f
        choice.preview.forEachIndexed { i, tile ->
            val x = start + i * pitch
            val top = -width * .655f + if (tile.incoming) -1.5f else 2f
            mini.set(x, top, x + width, top + width * 1.31f)
            if (tile.incoming) {
                pen.color = 0xffce4329.toInt()
                drawRoundRect(x - 2f, top - 2f, mini.right + 2f, mini.bottom + 2f, 4f, 4f, pen)
                pen.color = 0xffffd59b.toInt()
                drawRoundRect(mini.centerX() - 6f, 22.5f, mini.centerX() + 6f, 24.5f, 1f, 1f, pen)
            }
            pen.color = Color.WHITE
            drawBitmap(bitmap, tile.source, mini, pen)
        }
    }
}
