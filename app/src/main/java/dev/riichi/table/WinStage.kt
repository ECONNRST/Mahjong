package dev.riichi.table

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.json.JSONObject

/** One time base for the seat reveal, the score reels and the final sound cue. */
internal class WinTiming(wins: List<WinFacts>) {
    val extra = (wins.maxOf { flourish(it.tier) } - 530f).coerceAtLeast(0f) +
        (wins.size - 1) * STAGGER
    val countedAt = 2400f + extra
    val duration = countedAt + 205f
    val railAt = countedAt - 130f

    companion object {
        const val STAGGER = 85f
        fun flourish(tier: Int): Float = when (tier) {
            1 -> 1130f
            2 -> 1450f
            3 -> 1800f
            else -> 0f
        }
    }
}

internal fun Float.winEase(start: Float, length: Float): Float {
    val t = ((this - start) / length).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

@Composable
internal fun WinStage(
    board: JSONObject, opponent: String, facts: List<WinFacts>, timing: WinTiming,
    elapsed: () -> Float, playing: Boolean, motion: Boolean, canReview: Boolean,
    onToggle: () -> Unit, onDetails: () -> Unit, onMenu: () -> Unit,
    onReview: () -> Unit, onContinue: () -> Unit, onReplayHand: (() -> Unit)? = null,
    spoken: ReadingCue? = null, subtitles: List<ReadingCue> = emptyList(), projection: FloatArray? = null
) {
    val res = LocalContext.current.resources
    val scores = remember(board, opponent) { List(4) { SeatScore(board, opponent, it) } }
    val captions = remember(board, facts) { facts.associate { it.seat to it.settledLabel(board) } }
    val description = remember(scores, facts, captions) {
        scores.joinToString("，") { it.description } + facts.joinToString(separator = "") { win ->
            val role = if (win.selfDraw) "自摸" else "荣和"
            val tile = win.tile?.let { tileName(it) }.orEmpty()
            "，" + listOf(scores[win.seat].wind + "家", role, tile, win.title, captions.getValue(win.seat))
                .filter { it.isNotBlank() }.joinToString(" ")
        }
    }
    val inset = projection.sideRackFraction()
    val art = remember(scores, facts, captions, res, inset) {
        val atlas = tileFaces(res)
        WinArt(scores, facts, captions, timing, atlas, res.getFont(R.font.hud_ink),
            res.getFont(R.font.hud_seal), res.getFont(R.font.hud_score), res.getFont(R.font.win_grade), inset)
    }
    val shade = remember(elapsed) { derivedStateOf { elapsed().coerceAtMost(780f) } }
    val entry = remember(elapsed, timing) {
        derivedStateOf { elapsed().coerceAtMost(timing.countedAt) }
    }
    val rail by remember(elapsed, timing) { derivedStateOf { elapsed() >= timing.railAt } }
    val finish by rememberUpdatedState(if (playing) onToggle else null)
    BoxWithConstraints(Modifier.fillMaxSize().testTag("seat-settlement").pointerInput(Unit) {
        detectTapGestures { finish?.invoke() }
    }) {
        Box(Modifier.fillMaxSize().testTag("seat-scores").semantics { contentDescription = description }) {
            // The table shade and spotlights stop repainting once the opening light settles.
            // Keep the soft openings in the scrim isolated from the rest of
            // Compose. Only this layer is cut away, revealing the 3D scene.
            Canvas(Modifier.matchParentSize().graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
            }) {
                art.light(drawContext.canvas.nativeCanvas, size.width, size.height, shade.value)
            }
            Canvas(Modifier.matchParentSize().graphicsLayer {}) {
                art.draw(drawContext.canvas.nativeCanvas, size.width, size.height, entry.value)
            }
        }
        if (spoken != null && facts.size == 1) {
            ReadingRibbon(spoken, subtitles, facts.first().seat, motion)
        }
        if (rail) {
            WinRail(board, canReview, playing, motion, onToggle, onDetails, onMenu, onReview, onContinue,
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.104f).graphicsLayer {
                    val k = elapsed().winEase(timing.railAt, 310f)
                    alpha = k
                    translationY = size.height * .23f * (1f - k)
                }, onReplayHand = onReplayHand, appearing = playing)
        }
        if (motion && playing) {
            // A skip remains available without lighting the action bar ahead of the tile.
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(.136f).fillMaxHeight(.104f)
                .clickable(role = Role.Button, onClick = uiClick(ButtonSound.Tap, onToggle)),
                contentAlignment = Alignment.Center) {
                Letter("跳过", minOf(this@BoxWithConstraints.maxHeight * .028f, this@BoxWithConstraints.maxWidth * .019f), color = Color(0xffcfbd99))
            }
        }
    }
}
