package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val pearl = Color(0xfffcf4de)
private val ink = Color(0xff22332a)
private val jade = Color(0xff96e1c2)
private val gold = Color(0xffffd48a)
private val second = Color(0xffc5d3c9)

internal fun Efficiency.distance() = if (shanten == 0) "听牌" else "$shanten 向听"
internal val Efficiency.remaining get() = improvements.values.sum()

// The rules expose a slot for each physical tile but Miai evaluates a
// discard only once. Combine interchangeable copies after the calculation,
// preserving red fives and the information conveyed by tsumogiri.
internal class DiscardGroups(board: JSONObject, actions: Collection<Int>) {
    private val byChoice = actions.groupBy { board.discardKey(it) }.filterKeys { it != null }
    private val canonical = byChoice.values.flatMap { same ->
        same.map { it to same.first() }
    }.toMap()
    fun key(action: Int?) = action?.let { canonical[it] }
    fun probability(advice: Advice?): Map<Int, Double> {
        val sums = mutableMapOf<Int, Double>()
        if (advice == null || advice.error != null) return sums
        for ((index, probability) in advice.candidates) {
            val id = key(index) ?: continue
            if (probability !in 0.0..1.0) continue
            sums[id] = (sums[id] ?: 0.0) + probability
        }
        return sums
    }
}

internal class DiscardRows(board: JSONObject, moves: List<Efficiency>) {
    private val groups = DiscardGroups(board, moves.map { it.action })
    val sorted = moves.filter { groups.key(it.action) == it.action }
        .sortedWith(compareBy<Efficiency> { it.shanten }.thenByDescending { it.remaining }.thenBy { it.action })
    fun key(action: Int?) = groups.key(action)
    fun probability(advice: Advice?) = groups.probability(advice)
}

internal fun policyPercent(value: Double?) = when {
    value == null -> "—"
    value > 0 && value < .0005 -> "<0.1%"
    value < 1 && value >= .9995 -> ">99.9%"
    else -> String.format(Locale.US, "%.1f%%", 100*value)
}

// Both lists use fixed-height rows. The chosen discard can be halfway
// through the sorted list, so indicate when there are earlier rows too.
internal fun Modifier.scrollHint(state: LazyListState, u: Dp) = drawWithContent {
    drawContent()
    val info = state.layoutInfo
    val first = info.visibleItemsInfo.firstOrNull() ?: return@drawWithContent
    val row = first.size.toFloat()
    val content = info.totalItemsCount * row
    if (row <= 0f || content <= size.height + 1f) return@drawWithContent
    val progress = ((first.index * row - first.offset) / (content - size.height)).coerceIn(0f, 1f)
    val inset = u.toPx() * 7
    val track = (size.height - 2 * inset).coerceAtLeast(0f)
    val height = (track * size.height / content).coerceAtLeast(u.toPx() * 26).coerceAtMost(track)
    val x = size.width - inset
    val y = inset + (track - height) * progress
    drawLine(gold.copy(alpha = .18f), Offset(x, inset), Offset(x, inset + track), u.toPx() * 3)
    drawLine(gold, Offset(x, y), Offset(x, y + height), u.toPx() * 5, StrokeCap.Round)
}

@Composable
internal fun FaceImage(atlas: ImageBitmap, tile: String, w: Dp, modifier: Modifier = Modifier) {
    val index = atlasSlot(tile)
    Canvas(modifier.size(w, w * 1.32f).semantics { contentDescription = tileName(tile) }) {
        drawImage(atlas, srcOffset = IntOffset(index % 16 * 128, index / 16 * 170),
            srcSize = IntSize(128, 170), dstSize = IntSize(size.width.toInt(), size.height.toInt()))
    }
}

@Composable
private fun HandStrip(atlas: ImageBitmap, board: JSONObject, active: Int,
                      choices: List<Efficiency>, change: (Int) -> Unit, u: Dp) {
    val hand = board.getJSONArray("hand")
    val slot = board.actions().getJSONObject(active).getInt("index")
    val actionAt = choices.associate { board.actions().getJSONObject(it.action).getInt("index") to it.action }
    Row(Modifier.fillMaxWidth().height(u * 124).readout().padding(horizontal = u * 18),
        verticalAlignment = Alignment.CenterVertically) {
        ReviewText("手牌", u * 32, gold, Modifier.width(u * 148))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            for (i in 0 until hand.length()) {
                val choice = actionAt[i]
                if (i + 1 == hand.length() && board.optBoolean("drawn")) Spacer(Modifier.width(u * 13))
                val selected = slot == i
                val activeBorder = if (selected) Modifier.border(u * 4, gold, RoundedCornerShape(u * 7))
                    else Modifier
                val tap = if (choice != null) Modifier.clickable(role = Role.Button,
                    onClick = uiClick(if (selected) ButtonSound.None else ButtonSound.Tap) { change(choice) })
                    else Modifier.alpha(.65f)
                Box(Modifier.width(u * 63).height(u * 108).then(tap)
                    .semantics { this.selected = selected }, contentAlignment = Alignment.Center) {
                    Box(Modifier.offset(y = if (selected) u * -8 else u * 4)
                        .then(activeBorder).padding(u * 3)) {
                        FaceImage(atlas, hand.getString(i), u * 56)
                    }
                }
            }
        }
        ReviewText("点牌比较", u * 24, second, Modifier.width(u * 124), strong = false)
    }
}

@Composable
private fun Flags(review: Review, groups: DiscardRows, index: Int, u: Dp, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(u * 3)) {
        @Composable fun badge(letter: String, color: Color) {
            Box(Modifier.size(u * 32).background(color, RoundedCornerShape(u * 4)),
                contentAlignment = Alignment.Center) { ReviewText(letter, u * 22, ink) }
        }
        if (index == groups.key(review.current.selected)) badge("实", pearl)
        if (index == groups.key(review.advice?.index)) badge("荐", jade)
        if (review.current.board.actions().getJSONObject(index).optBoolean("tsumogiri")) badge("摸", gold)
    }
}

@Composable
private fun Candidates(atlas: ImageBitmap, review: Review, u: Dp, groups: DiscardRows,
                       active: Int, change: (Int) -> Unit, modifier: Modifier) {
    val rows = groups.sorted
    val current = rows.indexOfFirst { it.action == active }.coerceAtLeast(0)
    val list = rememberLazyListState(current)
    LaunchedEffect(current, rows) {
        val layout = list.layoutInfo
        val visible = layout.visibleItemsInfo.any {
            it.index == current && it.offset >= 0 && it.offset + it.size <= layout.viewportEndOffset
        }
        if (!visible) list.scrollToItem((current-1).coerceAtLeast(0))
    }
    Column(modifier.background(Color(0xff0e221c), RoundedCornerShape(u * 9))) {
        val policy = remember(review.advice, groups) { groups.probability(review.advice) }
        Row(Modifier.fillMaxWidth().height(u * 62).padding(horizontal = u * 16),
            verticalAlignment = Alignment.CenterVertically) {
            ReviewText("切牌 · ${rows.size} 种", u * 26, second, Modifier.width(u * 210))
            ReviewText("向听", u * 26, second, Modifier.width(u * 113))
            ReviewText("进张", u * 26, second, Modifier.width(u * 133))
            ReviewText(REVIEW_POLICY_LABEL, u * 26, second)
        }
        LazyColumn(Modifier.weight(1f).testTag("efficiency-list").scrollHint(list, u), state = list) {
            items(rows, key = { it.action }) { result ->
                val a = review.current.board.actions().getJSONObject(result.action)
                val tile = a.getString("pai")
                val selected = result.action == active
                val label = "${actionName(a)}，${result.distance()}，${result.improvements.size} 种 ${result.remaining} 枚"
                Row(Modifier.fillMaxWidth().height(u * 85).testTag("efficiency-choice-${result.action}")
                    .background(if (selected) Color(0xff275544) else Color.Transparent)
                    .semantics { this.selected = selected; contentDescription = label }
                    .clickable(role = Role.Button,
                        onClick = uiClick(if (selected) ButtonSound.None else ButtonSound.Tap) { change(result.action) }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(u * 5).fillMaxHeight().background(if (selected) gold else Color.Transparent))
                    Spacer(Modifier.width(u * 11))
                    Row(Modifier.width(u * 210), verticalAlignment = Alignment.CenterVertically) {
                        FaceImage(atlas, tile, u * 49)
                        Spacer(Modifier.width(u * 16))
                        Flags(review, groups, result.action, u, Modifier.weight(1f))
                    }
                    ReviewText(result.distance(), u * 29, if (result.shanten == 0) gold else pearl, Modifier.width(u * 113))
                    ReviewText("${result.remaining} 枚", u * 30, jade, Modifier.width(u * 133))
                    ReviewText(policyPercent(policy[result.action]), u * 27, second)
                }
                Spacer(Modifier.fillMaxWidth().height(u).background(Color(0x33529e85)))
            }
        }
    }
}

// The candidate and the recorded cut share the same public board.
// Compare by face, never by the total: equal totals can conceal a swap.
internal data class OutsChange(val added: Map<String, Int>, val removed: Map<String, Int>)

internal fun Efficiency.outsChange(actual: Efficiency?): OutsChange? {
    if (actual == null || shanten != actual.shanten || action == actual.action ||
        improvements == actual.improvements) return null
    fun extra(a: Efficiency, b: Efficiency) = buildMap {
        for ((tile, count) in a.improvements) {
            val difference = count - (b.improvements[tile] ?: 0)
            if (difference > 0) put(tile, difference)
        }
    }
    return OutsChange(extra(this, actual), extra(actual, this))
}

@Composable
private fun RowScope.OutsDelta(
    atlas: ImageBitmap, faces: List<Map.Entry<String, Int>>, added: Boolean, u: Dp, width: Int
) {
    if (faces.isEmpty()) return
    val label = if (added) "新增" else "减少"
    val tint = if (added) jade else Color(0xffffb49b)
    Row(Modifier.weight(1f).fillMaxHeight().padding(vertical = u * 4)
        .background(tint.copy(alpha = .057f), RoundedCornerShape(u * 7))
        .clearAndSetSemantics {
            contentDescription = "比实战" + label + faces.joinToString("、") { (name, n) ->
                "${tileName(name)} $n 枚"
            }
        }.padding(horizontal = u * 9), verticalAlignment = Alignment.CenterVertically) {
        ReviewText(label, u * 25, tint, Modifier.width(u * 67))
        for ((name, count) in faces) {
            Column(Modifier.width(u * width), horizontalAlignment = Alignment.CenterHorizontally) {
                FaceImage(atlas, name, u * 40)
                ReviewText("×$count", u * 24, tint)
            }
        }
    }
}

@Composable
private fun EffectiveTiles(atlas: ImageBitmap, review: Review, row: Efficiency, reference: Efficiency?, u: Dp,
                           modifier: Modifier) {
    val tile = review.current.board.actions().getJSONObject(row.action).getString("pai")
    val entries = row.improvements.entries.toList()
    Column(modifier.background(Color(0xff192f29), RoundedCornerShape(u * 11))
        .padding(horizontal = u * 24, vertical = u * 16)) {
        Row(Modifier.fillMaxWidth().height(u * 83), verticalAlignment = Alignment.CenterVertically) {
            val verb = if (review.current.board.actions().getJSONObject(row.action).optBoolean("tsumogiri"))
                "摸切" else "切"
            ReviewText(verb, u * 30, gold)
            Spacer(Modifier.width(u * 12))
            FaceImage(atlas, tile, u * 55)
            Spacer(Modifier.width(u * 18))
            ReviewText(row.distance(), u * 34)
            Spacer(Modifier.weight(1f))
            ReviewText("${entries.size} 种 · ${row.remaining} 枚", u * 34, jade,
                Modifier.testTag("efficiency-count"))
        }
        Spacer(Modifier.height(u * 12))
        val kind = if (row.shanten == 0) "待牌" else "进张"
        ReviewText("$kind · 未见枚数（含他家暗手与王牌）", u * 25, second)
        Spacer(Modifier.height(u * 10))
        val delta = remember(row, reference) { row.outsChange(reference) }
        if (entries.isEmpty() && delta == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                ReviewText("有效牌已全部可见", u * 31, gold)
            }
        } else {
            // A fixed row height also keeps the scroll thumb proportional.
            val scroll = rememberLazyListState()
            val both = delta != null && delta.added.isNotEmpty() && delta.removed.isNotEmpty()
            val columns = if (both) 4 else 8
            val added = delta?.added?.entries.orEmpty().chunked(columns)
            val removed = delta?.removed?.entries.orEmpty().chunked(columns)
            val itemHeight = u * 117
            LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("efficiency-outs").scrollHint(scroll, u),
                state = scroll) {
                if (entries.isEmpty()) item {
                    Box(Modifier.fillMaxWidth().height(itemHeight), contentAlignment = Alignment.CenterStart) {
                        ReviewText("有效牌已全部可见", u * 28, gold)
                    }
                }
                items(entries.chunked(8)) { group ->
                    Row(Modifier.fillMaxWidth().height(itemHeight)) {
                        for ((name, unseen) in group) {
                            Column(Modifier.width(u * 73).semantics(mergeDescendants = true) {
                                contentDescription = "${tileName(name)}，未见 $unseen 枚"
                            }, horizontalAlignment = Alignment.CenterHorizontally) {
                                FaceImage(atlas, name, u * 53)
                                ReviewText("×$unseen", u * 27, if (unseen < 2) gold else pearl)
                            }
                        }
                    }
                }
                items(maxOf(added.size, removed.size)) { index ->
                    val gain = added.getOrNull(index).orEmpty()
                    val loss = removed.getOrNull(index).orEmpty()
                    val width = if (gain.isNotEmpty() && loss.isNotEmpty()) 49 else 60
                    Row(Modifier.fillMaxWidth().height(itemHeight).testTag("efficiency-delta-$index")
                        .padding(end = u * 14), horizontalArrangement = Arrangement.spacedBy(u * 9)) {
                        OutsDelta(atlas, gain, true, u, width)
                        OutsDelta(atlas, loss, false, u, width)
                    }
                }
            }
        }
        if (reference != null && row.action != reference.action) {
            val difference = row.shanten - reference.shanten
            val count = row.remaining - reference.remaining
            val comparison = when {
                difference > 0 -> "比实战多 $difference 向听"
                difference < 0 -> "比实战少 ${-difference} 向听"
                count < 0 -> "与实战同向听，少 ${-count} 枚进张"
                count > 0 -> "与实战同向听，多 $count 枚进张"
                row.improvements.keys != reference.improvements.keys -> "与实战同向听，进张数相同、牌种不同"
                row.improvements != reference.improvements -> "与实战同向听，进张数相同、分布不同"
                else -> "与实战同向听、同进张"
            }
            ReviewText(comparison, u * 26, gold)
            Spacer(Modifier.height(u * 5))
        }
    }
}

@Composable
internal fun EfficiencyPanel(review: Review, initial: Int? = null, close: () -> Unit) {
    val board = review.current.board
    val resources = LocalContext.current.resources
    val atlas = remember(resources) { tileFaces(resources).asImageBitmap() }
    val results by produceState<List<Efficiency>?>(null, board) {
        value = withContext(Dispatchers.Default) { discardEfficiency(board) }
    }
    val groups = remember(board, results) { DiscardRows(board, results.orEmpty()) }
    val rows = groups.sorted
    var pick by remember(board, initial) {
        mutableIntStateOf(initial ?: review.current.selected)
    }
    BackHandler(onBack = uiClick(ButtonSound.Back, close))
    LibraryPage("牌效对比", "效", close, "efficiency-close", "返回回放与复盘",
        Modifier.testTag("efficiency-panel"), tools = { u ->
            val round = remember(board) { reviewMoment(board).round.removeSuffix("  0本场") }
            ReviewText(round, u * 23, gold, Modifier.padding(end = u * 12))
            @Composable fun focus(text: String, id: String, index: Int?) {
                if (index == null || groups.key(index) == null) return
                val selected = groups.key(pick) == groups.key(index)
                Spacer(Modifier.width(u * 10))
                InkButton(text, { pick = index },
                    Modifier.size(u * 132, maxOf(48.dp, u * 62)).testTag("efficiency-$id")
                        .semantics { this.selected = selected },
                    primary = selected, labelSize = u * 24,
                    feedback = if (selected) ButtonSound.None else ButtonSound.Tap)
            }
            focus("实战", "actual", review.current.selected)
            focus("建议", "advice", review.advice?.index)
        }) {
        // The width budget includes all fourteen faces, both list columns
        // and eight effective tiles on a single row.
        val u = minOf(maxWidth / 1280, maxHeight / 716)
        Column(Modifier.fillMaxSize()) {
            if (rows.isNotEmpty()) {
                val actual = rows.firstOrNull { it.action == groups.key(review.current.selected) }
                val row = rows.firstOrNull { it.action == groups.key(pick) } ?: actual ?: rows.first()
                HandStrip(atlas, board, if (groups.key(pick) == row.action) pick else row.action,
                    results.orEmpty(), { pick = it }, u)
                Spacer(Modifier.height(u*11))
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Candidates(atlas, review, u, groups, row.action, { pick = it },
                        Modifier.width(u*614).fillMaxHeight())
                    Spacer(Modifier.width(u*18))
                    key(row.action) {
                        EffectiveTiles(atlas, review, row, actual, u, Modifier.weight(1f).fillMaxHeight())
                    }
                }
                Row(Modifier.fillMaxWidth().height(u*57), verticalAlignment = Alignment.CenterVertically) {
                    ReviewText("仅看牌形，不计役、振听与防守", u*24, second, strong = false)
                    Spacer(Modifier.weight(1f))
                    ReviewText("$REVIEW_POLICY_LABEL ≠ 和牌率", u*24, gold, strong = false)
                }
            } else Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                ReviewText(if (results == null) "正在计算进张…" else "当前牌面无法比较切牌", u*32)
            }
        }
    }
}
