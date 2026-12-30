package dev.riichi.table

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal data class LiveRecommendation(val move: Move, val slot: Int?) {
    val description = buildString {
        append("建议")
        append(move.verb)
        for (face in move.tiles) {
            if (face.incoming) append("来牌")
            append(tileName(face.tile))
        }
        if (slot != null) append("，第${slot + 1}张")
    }
}

// Advice.index is an index into seat zero's legal actions, not its rack.
// Only a discard has a physical target; a declaration is a separate choice.
internal fun liveRecommendation(board: JSONObject, advice: Advice): LiveRecommendation? {
    if (advice.error != null || board.settled() || board.optBoolean("done")) return null
    val legal = board.optJSONArray("legal")?.optJSONArray(0) ?: return null
    val action = legal.optJSONObject(advice.index) ?: return null
    if (action.optInt("actor", 0) != 0) return null
    val slot = when (action.optString("type")) {
        "dahai" -> {
            val index = action.optInt("index", -1)
            val hand = board.optJSONArray("hand") ?: return null
            if (index !in 0 until hand.length() || action.isNull("pai") ||
                action.optString("pai") != hand.optString(index)) return null
            index
        }
        "none" -> if (legal.length() > 1) null else return null
        "chi", "pon", "daiminkan", "ankan", "kakan", "reach", "hora", "ryukyoku" -> null
        else -> return null
    }
    return LiveRecommendation(action.move(reviewMoment(board)), slot)
}

// This overlay has no input handlers. The pointer follows the projected
// face, including a lifted tile and the extra gap before the drawn tile.
@Composable
internal fun LiveHint(board: JSONObject, advice: Advice, projection: FloatArray) {
    val hint = remember(board, advice) { liveRecommendation(board, advice) } ?: return
    val count = board.optJSONArray("hand")?.length() ?: 0
    if (count == 0 || projection.size != 16 + count * 4) return
    val density = LocalDensity.current
    val slot = hint.slot
    val face = if (slot != null) 12 + slot * 4 else null
    val rackTop = with(density) { (0 until count).minOf { projection[13 + 4 * it] }.toDp() }
    val faceTop = if (face == null) rackTop else with(density) { projection[face + 1].toDp() }
    val center = if (face == null) null else with(density) {
        ((projection[face] + projection[face + 2]) * .5f).toDp()
    }
    if (rackTop <= 0.dp) return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val u = minOf(maxWidth / 1280, maxHeight / 800)
        val pointer = if (center != null) u * 12 else 0.dp
        // The call row and the hand estimate end at 73.4% and 74%.
        // On wide phones the rack sits higher, so use the free felt
        // beneath the dora tray and leave just the marker on the tile.
        val lowerEdge = maxOf(maxHeight * .74f, with(density) { projection[7].toDp() })
        val room = rackTop - lowerEdge - u * 10 - pointer
        val aboveRack = room >= u * 28
        val h = if (aboveRack) minOf(u * 48, room) else u * 48
        val move = hint.move
        val tiles = if (center != null && aboveRack) emptyList() else move.tiles
        val width = u * (84 + 26 * move.verb.length + 32 * tiles.size)
        val inset = projection.sideRackInset(maxWidth) + maxHeight * .078f
        val x = when {
            !aboveRack -> inset
            center != null -> maxOf(maxWidth * .09f, center - width / 2)
            else -> maxWidth - inset - width
        }
        val y = if (aboveRack) rackTop - h - pointer - u * 6 else maxHeight * .138f
        val shape = RoundedCornerShape(u * 9)
        Row(Modifier.absoluteOffset(x, y).size(width, h).testTag("live-hint")
            .clearAndSetSemantics { contentDescription = hint.description }
            .background(Brush.verticalGradient(listOf(Color(0xff1a4a3e), Color(0xff092a24))), shape)
            .border(maxOf(.75.dp, u * 1.4f), ReviewInk.celadon, shape),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(u * 6, Alignment.CenterHorizontally)) {
            ReviewText("建议", minOf(u * 21, h * .56f), ReviewInk.celadon)
            Spacer(Modifier.width(u * 2).height(h * .54f).background(ReviewInk.rule))
            ReviewText(move.verb, minOf(u * 24, h * .62f), ReviewInk.ivory)
            for (tile in tiles) Tile(tile, minOf(u * 26, h * .58f))
        }
        if (center != null) {
            Canvas(Modifier.absoluteOffset(center - u * 22, faceTop - u * 17)
                .size(u * 44, u * 17).testTag("live-hint-slot-$slot")) {
                val w = size.width
                val bottom = size.height * .85f
                drawLine(ReviewInk.lacquer, Offset(0f, bottom), Offset(w, bottom),
                    size.height * .31f, StrokeCap.Round)
                drawLine(ReviewInk.celadon, Offset(0f, bottom), Offset(w, bottom),
                    size.height * .18f, StrokeCap.Round)
                drawPath(Path().apply {
                    moveTo(w * .25f, 0f)
                    lineTo(w * .75f, 0f)
                    lineTo(w * .5f, bottom)
                    close()
                }, ReviewInk.celadon)
            }
        }
    }
}
