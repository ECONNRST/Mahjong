package dev.riichi.table

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/** Native bounds include the raised outline. Keep the original rack height for arming. */
internal class HandRack(projection: FloatArray, count: Int) {
    val tiles = List(count) { slot ->
        val i = 12 + slot * 4
        val left = if (slot == 0) projection[i] else (projection[i] + projection[i-2]) * .5f
        val right = if (slot == count - 1) projection[i+2] else (projection[i+2] + projection[i+4]) * .5f
        IntRect(left.roundToInt(), projection[i+1].roundToInt(), right.roundToInt(), projection[i+3].roundToInt())
    }
    val bounds = IntRect(tiles.first().left, tiles.minOf { it.top }, tiles.last().right, tiles.maxOf { it.bottom })
    // A hand always has at least one unraised tile while the player has a choice.
    val height = tiles.minOf { it.height }

    fun hit(position: Offset, margin: Float = 0f): Int {
        val x = position.x + bounds.left
        val y = position.y + bounds.top
        return tiles.indexOfFirst { x >= it.left && x < it.right && y >= it.top - margin && y < it.bottom + margin }
    }
}

/** One physical gesture owns the entire rack until all pointers are released. */
internal class HandMotion {
    var rack by mutableStateOf<HandRack?>(null)
    var slot by mutableIntStateOf(-1)
    var rise by mutableFloatStateOf(0f)
    var ready by mutableStateOf(false)
    fun clear() {
        rack = null
        slot = -1
        rise = 0f
        ready = false
    }
}

internal fun shouldDiscard(rise: Float, dx: Float, height: Int) =
    height > 0 && rise >= height * .60f && rise > abs(dx)

@Composable
internal fun Modifier.handGesture(
    state: HandMotion, rack: HandRack, actions: Map<Int, Int>, selected: Int,
    onPreview: () -> Unit, onArm: () -> Unit, tap: (Int, Int, Boolean) -> Unit
): Modifier {
    val currentRack by rememberUpdatedState(rack)
    val legal by rememberUpdatedState(actions)
    val selection by rememberUpdatedState(selected)
    val preview by rememberUpdatedState(onPreview)
    val arm by rememberUpdatedState(onArm)
    val submit by rememberUpdatedState(tap)
    return pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val frame = currentRack
            val choices = legal
            val initial = frame.hit(down.position)
            // A disabled tile owns this contact too. Landing during a press
            // must not turn an initially disabled draw into a discard.
            if (initial !in choices || state.rack != null) return@awaitEachGesture
            val previous = selection
            val slop = viewConfiguration.touchSlop
            val lockDistance = maxOf(slop, frame.height * .22f)
            var anchor = down.position
            var moved = false
            var locked = false
            var overDisabled = false
            var armedOnce = false
            var committed = false
            state.rack = frame
            state.slot = initial
            try {
                if (initial != previous) preview()
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    val up = change.changedToUpIgnoreConsumed()
                    change.consume()
                    val pos = change.position
                    if ((pos - down.position).getDistance() > slop) moved = true
                    val rise = anchor.y - pos.y
                    val dx = pos.x - anchor.x
                    if (!locked && moved) {
                        if (!overDisabled && rise >= lockDistance && rise > abs(dx)) {
                            locked = true
                        } else {
                            val next = frame.hit(pos, slop)
                            if (next >= 0) {
                                if (next !in choices || next !in legal) {
                                    // Pulling up from a grey tile must never release
                                    // the last legal tile crossed by the finger.
                                    overDisabled = true
                                } else {
                                    if (overDisabled || next != state.slot) anchor = pos
                                    overDisabled = false
                                    if (next != state.slot) {
                                        state.slot = next
                                        preview()
                                    }
                                }
                            }
                        }
                    }
                    if (locked) {
                        state.rise = rise.coerceAtLeast(0f)
                        state.ready = shouldDiscard(rise, dx, frame.height)
                        if (state.ready && !armedOnce) {
                            armedOnce = true
                            arm()
                        }
                    }
                    if (up) {
                        val slot = state.slot
                        val action = choices[slot] ?: break
                        if (legal[slot] != action || previous != selection) break
                        val secondTap = !moved && initial == previous && frame.hit(pos, slop) == initial &&
                            change.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
                        when {
                            locked && state.ready -> {
                                submit(slot, action, true)
                                committed = true
                            }
                            secondTap -> submit(slot, action, false)
                            !locked && slot != previous && frame.hit(pos, slop) == slot ->
                                submit(slot, action, false)
                        }
                        break
                    }
                }
            } finally {
                // Hold a released drag at its last position until the next board.
                if (!committed) state.clear()
            }
        }
    }
}

internal fun Modifier.discardCue(state: HandMotion, slot: Int) = drawBehind {
    if (state.slot != slot || state.rise <= 0f) return@drawBehind
    val width = size.width * .15f
    val x = size.width * .5f
    val y = size.height * .83f
    val color = if (state.ready) Color(0xffffd47c) else Color(0x88fff3dd)
    for (i in -1..1 step 2) {
        drawLine(color, Offset(x + width * i, y + width * .6f), Offset(x, y),
            2.dp.toPx(), StrokeCap.Round)
    }
}
