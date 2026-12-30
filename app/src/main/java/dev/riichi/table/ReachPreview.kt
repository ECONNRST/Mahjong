package dev.riichi.table

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class ReachWait(val pai: String, val unseen: Int, val discarded: Boolean)

private val kinds = List(34) { i ->
    if (i < 27) "${i % 9 + 1}${"mps"[i / 9]}" else "ESWNPFC"[i - 27].toString()
}

private fun kind(pai: String): Int = kinds.indexOf(when (pai) {
    "5mr", "5pr", "5sr" -> pai.take(2)
    else -> pai
})

private val orphans = intArrayOf(0, 8, 9, 17, 18, 26, 27, 28, 29, 30, 31, 32, 33)

// After choosing a pair, the lowest remaining tile can only head a triplet
// or a sequence. Restore every count so all 34 trials share one buffer.
private fun groups(counts: IntArray, start: Int): Boolean {
    var i = start
    while (i < 34 && counts[i] == 0) i++
    if (i == 34) return true
    if (counts[i] >= 3) {
        counts[i] -= 3
        val complete = groups(counts, i)
        counts[i] += 3
        if (complete) return true
    }
    if (i >= 27 || i % 9 > 6 || counts[i + 1] == 0 || counts[i + 2] == 0) return false
    for (j in i..i + 2) counts[j]--
    val complete = groups(counts, i)
    for (j in i..i + 2) counts[j]++
    return complete
}

private fun completeShape(counts: IntArray, noKans: Boolean): Boolean {
    if (noKans && (counts.count { it == 2 } == 7 ||
            orphans.all { counts[it] > 0 } && orphans.any { counts[it] == 2 })) return true
    for (pair in counts.indices) {
        if (counts[pair] < 2) continue
        counts[pair] -= 2
        val complete = groups(counts, 0)
        counts[pair] += 2
        if (complete) return true
    }
    return false
}

/** Preview an engine-approved reach discard using only the local player's view. */
internal fun reachWaits(board: JSONObject, selectedSlot: Int): List<ReachWait> {
    val hand = board.optJSONArray("hand") ?: return emptyList()
    if (selectedSlot !in 0 until hand.length()) return emptyList()
    val players = board.optJSONArray("players") ?: return emptyList()
    val self = players.optJSONObject(0) ?: return emptyList()
    val slots = board.optJSONArray("reachDiscards")
    if (self.optBoolean("stage")) {
        val actions = board.optJSONArray("legal")?.optJSONArray(0) ?: return emptyList()
        if ((0 until actions.length()).none { i ->
                val action = actions.optJSONObject(i)
                action?.optString("type") == "dahai" && action.optInt("index", -1) == selectedSlot
            }) return emptyList()
    } else if (slots == null || (0 until slots.length()).none { slots.optInt(it, -1) == selectedSlot }) {
        return emptyList()
    }

    val counts = IntArray(34)
    val seen = IntArray(34)
    val discarded = BooleanArray(34)
    val ownKan = BooleanArray(34)
    for (i in 0 until hand.length()) {
        val t = kind(hand.optString(i))
        if (t < 0) return emptyList()
        // The previewed discard stays visible. Do not add it back to unseen.
        seen[t]++
        if (i == selectedSlot) discarded[t] = true else counts[t]++
    }
    val dora = board.optJSONArray("dora") ?: return emptyList()
    for (i in 0 until dora.length()) {
        val t = kind(dora.optString(i))
        if (t < 0) return emptyList()
        seen[t]++
    }
    for (seat in 0..3) {
        val player = players.optJSONObject(seat) ?: return emptyList()
        val river = player.optJSONArray("river") ?: return emptyList()
        for (i in 0 until river.length()) {
            val t = kind(river.optJSONObject(i)?.optString("pai") ?: return emptyList())
            if (t < 0) return emptyList()
            seen[t]++
            if (seat == 0) discarded[t] = true
        }
        // Called discards leave the river. Count the meld exactly once, but
        // remember our own called tile for furiten, including upgraded pons.
        val melds = player.optJSONArray("melds") ?: return emptyList()
        if (seat == 0 && hand.length() + 3 * melds.length() != 14) return emptyList()
        for (i in 0 until melds.length()) {
            val meld = melds.optJSONObject(i) ?: return emptyList()
            val tiles = meld.optJSONArray("tiles") ?: return emptyList()
            val type = meld.optString("type")
            if (seat == 0 && type != "ankan") return emptyList()
            val size = when (type) {
                "chi", "pon" -> 3
                "ankan", "kakan", "daiminkan" -> 4
                else -> return emptyList()
            }
            if (tiles.length() != size) return emptyList()
            for (j in 0 until size) {
                val t = kind(tiles.optString(j))
                if (t < 0) return emptyList()
                seen[t]++
                if (seat == 0) ownKan[t] = true
            }
            if (type != "ankan" && meld.optInt("target", -1) == 0) {
                val called = kind(meld.optString("called"))
                if (called < 0) return emptyList()
                discarded[called] = true
            }
        }
    }
    if (seen.any { it > 4 }) return emptyList()
    return buildList {
        for (t in counts.indices) {
            if (counts[t] == 4 || ownKan[t]) continue
            counts[t]++
            if (completeShape(counts, hand.length() == 14)) {
                add(ReachWait(kinds[t], 4 - seen[t], discarded[t]))
            }
            counts[t]--
        }
    }
}

private val ivory = Color(0xfffff5df)
private val celadon = Color(0xffa6e3ce)
private val vermilion = Color(0xffa23226)

@Composable
private fun PreviewLabel(text: String, size: Dp, tint: Color) {
    BasicText(text, maxLines = 1, softWrap = false, style = TextStyle(
        fontSize = with(LocalDensity.current) { size.toSp() },
        fontWeight = FontWeight.Bold, color = tint
    ))
}

@Composable
private fun WaitFace(wait: ReachWait, faces: ImageBitmap, u: Dp) {
    val t = kind(wait.pai)
    // The atlas places the red five at 27 and swaps the last two dragons.
    val slot = if (t < 27) t else 28 + "ESWNPCF".indexOf(wait.pai[0])
    val tint = if (wait.unseen == 0) ivory.copy(alpha = .75f) else ivory
    Row(Modifier.semantics(mergeDescendants = true) {
        contentDescription = "${tileName(wait.pai)}，未见${wait.unseen}枚" +
            if (wait.discarded) "，自家舍牌振听" else ""
    }, verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(u * 46, u * 62)) {
            drawImage(faces, srcOffset = IntOffset(slot % 16 * 128, slot / 16 * 170),
                srcSize = IntSize(128, 170), dstSize = IntSize(size.width.toInt(), size.height.toInt()))
            if (wait.discarded) drawLine(Color(0xffec7961), Offset(0f, size.height),
                Offset(size.width, size.height), size.height * .08f)
        }
        PreviewLabel("×${wait.unseen}", maxOf(u * 27, 13.dp), tint)
    }
}

@Composable
internal fun ReachPreview(board: JSONObject, selectedSlot: Int, onCancel: (() -> Unit)?) {
    // Blind review keeps its original shape-only prompt. Never ask the
    // scoring bridge for values before the player has made a choice.
    var waits by remember(board, selectedSlot) { mutableStateOf(emptyList<ReachWait>()) }
    LaunchedEffect(board, selectedSlot) {
        if (selectedSlot >= 0) waits = withContext(Dispatchers.Default) { reachWaits(board, selectedSlot) }
    }
    val furiten = waits.any { it.discarded }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Stay clear of both the hand and our river's third-row extension.
        val river = board.optJSONArray("players")?.optJSONObject(0)?.optJSONArray("river")?.length() ?: 0
        val tail = (river - 18).coerceIn(0, 4)
        val leftLimit = maxWidth / 2 + maxHeight * (.184f + .048f * tail)
        val u = maxHeight / 800
        val height = u * 140
        val gap = u * 11
        val button = maxOf(48.dp, u * 102)
        val inset = u * 17
        val padding = inset * 2 + (if (onCancel != null) button + gap else 0.dp)
        val right = maxOf(maxWidth * .90f, leftLimit + padding + 74.dp).coerceAtMost(maxWidth - gap)
        val width = minOf(maxHeight * .54f, right - leftLimit).coerceAtLeast(maxHeight * .15f)
        val inner = width - padding
        val compact = inner < maxOf(u * 227, 108.dp)
        val label = maxOf(13.dp, u * 29)
        val summaryFits = inner >= label * (if (furiten) 10 else 8)
        val total = waits.sumOf { it.unseen }
        val summary = "未见${total}枚"

        Row(Modifier.absoluteOffset(right - width, maxHeight * .562f)
            .size(width, height).walnutFrame(u * 8, u * 10)
            .padding(horizontal = inset, vertical = gap),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceEvenly) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(gap)) {
                    if (furiten) {
                        Box(Modifier.drawWithCache {
                            val r = CornerRadius(2.dp.toPx())
                            onDrawBehind {
                                drawRoundRect(vermilion, cornerRadius = r)
                                drawRoundRect(ivory.copy(alpha = .55f), cornerRadius = r,
                                    style = Stroke(.7.dp.toPx()))
                            }
                        }.padding(horizontal = u * 7, vertical = u * 2)) {
                            PreviewLabel(if (compact) "振听" else "舍牌振听", label, ivory)
                        }
                    } else {
                        PreviewLabel("立直", label, celadon)
                    }
                    if (waits.isNotEmpty() && summaryFits) {
                        PreviewLabel(summary, label, ivory)
                    }
                }
                if (waits.isEmpty()) {
                    PreviewLabel(when {
                        inner < label * 4 -> "选牌"
                        compact -> "选择切牌"
                        else -> "选择打出的牌"
                    }, label, ivory)
                } else {
                    val resources = LocalContext.current.resources
                    val faces = remember(resources) { tileFaces(resources).asImageBitmap() }
                    key(board, selectedSlot) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(gap),
                            verticalAlignment = Alignment.CenterVertically) {
                            for (wait in waits) WaitFace(wait, faces, u)
                            if (!summaryFits) {
                                PreviewLabel(summary, label, celadon)
                            }
                        }
                    }
                }
            }
            if (onCancel != null) {
                Spacer(Modifier.width(gap))
                InkButton("取消", onCancel, Modifier.width(button).fillMaxHeight(), labelSize = label)
            }
        }
    }
}
