package dev.riichi.table

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.riichi.table.ReviewInk.brass
import dev.riichi.table.ReviewInk.celadon
import dev.riichi.table.ReviewInk.ivory
import dev.riichi.table.ReviewInk.lacquer
import dev.riichi.table.ReviewInk.muted
import dev.riichi.table.ReviewInk.seal
import dev.riichi.table.ReviewInk.vermilion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class Face(val tile: String, val incoming: Boolean = false)

internal data class Move(val verb: String, val tiles: List<Face>)

internal fun JSONObject.move(moment: ReviewMoment): Move {
    val type = optString("type")
    val verb = when (type) {
        "dahai" -> if (optBoolean("tsumogiri")) "摸切" else "手切"
        "chi" -> "吃"
        "pon" -> "碰"
        "daiminkan" -> "明杠"
        "kakan" -> "加杠"
        "ankan" -> "暗杠"
        else -> actionName(this)
    }
    val group = type == "chi" || type == "pon" || type == "daiminkan" || type == "kakan"
    val tiles = buildList<Face> {
        if (type == "hora") moment.tile?.let { add(Face(it)) }
        if (type == "dahai" || group) add(Face(optString("pai"), incoming = group))
        if (group || type == "ankan") optJSONArray("consumed")?.let { cards ->
            for (i in 0 until cards.length()) add(Face(cards.optString(i)))
        }
    }
    return Move(verb, tiles.sortedBy { it.tile })
}

internal data class Mark(
    val title: String,
    val tint: Color,
    val move: Move?,
    val discard: String?,
    val slot: Int
) {
    fun matches(other: Mark?) = if (discard != null) discard == other?.discard
        else move != null && move == other?.move
}

internal fun comparisonMarks(
    board: JSONObject, moment: ReviewMoment, selected: Int, retry: Int, advice: Advice?
): List<Mark> {
    fun mark(title: String, tint: Color, choice: Int): Mark {
        val action = board.actions().optJSONObject(choice)
        return Mark(title, tint, action?.move(moment), board.discardKey(choice),
            action?.optInt("index", -1) ?: -1)
    }
    return buildList<Mark> {
        add(mark("实战", ivory, selected))
        if (retry >= 0) add(mark("重选", vermilion, retry))
        val suggestion = mark("建议", celadon, advice?.index ?: -1)
        // The engine maps a policy action to the first matching copy. Anchor
        // that advice to the equivalent tile the player actually tapped.
        // Preserve both real slots if the replay and retry used different ones.
        val matching = lastOrNull { it.discard != null && it.matches(suggestion) }
        add(if (matching == null) suggestion else suggestion.copy(slot = matching.slot))
    }
}

@Composable
internal fun Tile(face: Face, width: Dp) {
    val resources = LocalContext.current.resources
    val atlas = remember(resources) { tileFaces(resources).asImageBitmap() }
    val value = face.tile
    if (value.isEmpty() || (value.length == 1 && value.first() !in "ESWNPCF")) return
    val slot = atlasSlot(value)
    if (slot !in 0..37) return
    Canvas(Modifier.size(width, width * 1.32f).semantics {
        contentDescription = (if (face.incoming) "来牌" else "") + tileName(value)
    }) {
        if (face.incoming) {
            val rim = size.width * .085f
            drawRoundRect(Color(0xffe6593b), Offset(-rim, -rim),
                Size(size.width + 2 * rim, size.height + 2 * rim), CornerRadius(rim * 2))
        }
        drawImage(atlas, srcOffset = IntOffset(slot % 16 * 128, slot / 16 * 170),
            srcSize = IntSize(128, 170), dstSize = IntSize(size.width.toInt(), size.height.toInt()))
    }
}

@Composable
private fun PanelTitle(title: String, u: Dp, height: Dp) {
    Row(Modifier.fillMaxWidth().height(height),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(u * 40).background(seal, RoundedCornerShape(u * 3)).drawBehind {
            val inset = size.width * .08f
            drawRect(ivory.copy(alpha = .85f), Offset(inset, inset),
                Size(size.width - inset * 2, size.height - inset * 2), style = Stroke(inset * .35f))
        }, contentAlignment = Alignment.Center) { ReviewText("谱", u * 26) }
        Spacer(Modifier.width(u * 10))
        ReviewText(title, u * 28)
    }
}

// Equality here is the public choice. Identical held copies compare equal,
// but a drawn copy, a red five or a different chi combination stays distinct.
internal fun summary(marks: List<Mark>): String {
    val actual = marks.first()
    val retry = marks[1].takeIf { marks.size == 3 }
    val suggested = marks.last()
    return when {
        suggested.move == null || actual.move == null -> ""
        actual.matches(retry) && suggested.matches(actual) -> "三者一致"
        suggested.matches(retry) -> "重选与建议一致"
        suggested.matches(actual) -> "实战与建议一致"
        retry == null -> "实战与建议不同"
        actual.matches(retry) -> "重选与实战一致"
        else -> "三种选择不同"
    }
}

@Composable
private fun ComparisonHeading(
    marks: List<Mark>, difference: Boolean, compareAdvice: (() -> Unit)?, compact: Boolean, u: Dp, header: Dp
) {
    if (difference) {
        Row(Modifier.fillMaxWidth().height(header),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            ReviewText("Miai", u * (if (compact) 22 else 28))
            Spacer(Modifier.width(u * (if (compact) 7 else 10)))
            val tap = if (compareAdvice == null) Modifier else Modifier
                .clickable(onClickLabel = "对比实战与建议的进张", role = Role.Button,
                    onClick = uiClick(ButtonSound.Page, compareAdvice))
            Box(Modifier.testTag("review-diff-current").fillMaxHeight().then(tap),
                contentAlignment = Alignment.Center) {
                Row(Modifier.background(seal, RoundedCornerShape(u * 4))
                    .padding(horizontal = u * 7, vertical = u * 2),
                    verticalAlignment = Alignment.CenterVertically) {
                    ReviewText("当前分歧", u * (if (compact) 22 else 25))
                    if (compareAdvice != null) {
                        Canvas(Modifier.size(u * 15, u * 18)) {
                            val x = size.width * .35f
                            for (dy in listOf(.17f, .83f)) {
                                drawLine(ivory, Offset(x, size.height * dy),
                                    Offset(size.width * .82f, size.height / 2),
                                    u.toPx() * 3, StrokeCap.Round)
                            }
                        }
                    }
                }
            }
        }
    } else if (marks.first().matches(marks.last())) {
        Row(Modifier.fillMaxWidth().height(header), horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(u * 25)) {
                val joint = Offset(size.width * .36f, size.height * .79f)
                drawLine(celadon, Offset(0f, size.height * .45f), joint, u.toPx() * 4, StrokeCap.Round)
                drawLine(celadon, joint, Offset(size.width, size.height * .18f), u.toPx() * 4, StrokeCap.Round)
            }
            Spacer(Modifier.width(u * 9))
            ReviewText("与 Miai 一致", u * (if (compact) 23 else 27), celadon)
        }
    } else PanelTitle("Miai 对照", u, height = header)
}

@Composable
private fun Comparison(
    marks: List<Mark>, advice: Advice?, onEfficiency: (() -> Unit)?, difference: Boolean,
    compareAdvice: (() -> Unit)?,
    compact: Boolean, u: Dp, modifier: Modifier
) {
    Column(modifier.testTag("review-compare").walnutFrame(u * 9, u * 11, miter = true)
        .padding(u * (if (compact) 12 else 16)), horizontalAlignment = Alignment.CenterHorizontally) {
        ComparisonHeading(marks, difference, compareAdvice, compact, u, u * 62)
        Column(Modifier.fillMaxWidth().readout().padding(horizontal = u * (if (compact) 6 else 10),
            vertical = u * 6)) {
            marks.forEachIndexed { i, mark ->
                if (i > 0) Spacer(Modifier.fillMaxWidth().height(u).background(ReviewInk.rule))
                Row(Modifier.fillMaxWidth().height(u * 74)
                    .semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.background(mark.tint, RoundedCornerShape(u * 4))
                        .padding(horizontal = u * 6, vertical = u * 2)) {
                        ReviewText(mark.title, u * 23, lacquer)
                    }
                    Spacer(Modifier.width(u * 7))
                    val move = mark.move
                    if (move == null) {
                        val text = when {
                            i < marks.lastIndex -> "无记录"
                            advice == null -> "分析中…"
                            else -> "分析失败"
                        }
                        Spacer(Modifier.weight(1f))
                        ReviewText(text, u * (if (compact) 21 else 24), muted)
                    } else if (mark.discard != null && move.tiles.size == 1 && !compact) {
                        val face = move.tiles.single()
                        BoxWithConstraints(Modifier.weight(1f).padding(end = u * 2)) {
                            val tileWidth = u * 42
                            val full = move.verb + tileName(face.tile)
                            val size = minOf(u * 25, (maxWidth - tileWidth - u * 5) / (full.length + .1f))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween) {
                                if (size >= u * 20) ReviewText(full, size)
                                else ReviewText(move.verb, u * 26)
                                Tile(face, tileWidth)
                            }
                        }
                    } else if (compact && move.tiles.size > 1) {
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                            ReviewText(move.verb, u * 22)
                            val width = minOf(u * 28, u * 82 / move.tiles.size)
                            Row(horizontalArrangement = Arrangement.spacedBy(width * .13f)) {
                                for (tile in move.tiles) Tile(tile, width)
                            }
                        }
                    } else {
                        Row(Modifier.weight(1f),
                            horizontalArrangement = if (move.tiles.isEmpty()) Arrangement.End else Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            val label = u * (if (compact) 22 else if (move.tiles.size > 2) 24 else 28)
                            ReviewText(move.verb, label)
                            if (move.tiles.isNotEmpty()) {
                                BoxWithConstraints(Modifier.weight(1f).padding(start = u * 5, end = u * 2),
                                    contentAlignment = Alignment.CenterEnd) {
                                    val width = minOf(u * 44, maxWidth / move.tiles.size / 1.14f)
                                    Row(horizontalArrangement = Arrangement.spacedBy(width * .13f)) {
                                        for (tile in move.tiles) Tile(tile, width)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (onEfficiency != null) {
            Spacer(Modifier.height(u * 15))
            InkButton("牌效对比", onEfficiency, Modifier.fillMaxWidth().height(u * 64)
                .testTag("review-efficiency"), labelSize = u * 27, feedback = ButtonSound.Page)
        }
    }
}

private fun JSONObject.policyName(): String {
    val name = actionName(this)
    val type = optString("type")
    if (type == "dahai" && !optBoolean("tsumogiri")) return "手$name"
    val tiles = optJSONArray("consumed") ?: return name
    // A five can be called with two regular copies or with the red copy.
    // Keep these rows distinguishable even when the called tile is the same.
    if (type == "pon" && (0 until tiles.length()).any { tiles.optString(it).endsWith('r') }) {
        return "$name·赤"
    }
    if (type != "chi") return name
    val left = tileName(tiles.optString(0))
    val right = tileName(tiles.optString(1))
    return if (left.isNotEmpty() && left.lastOrNull() == right.lastOrNull())
        "吃${left.dropLast(1)}$right" else name
}

@Composable
private fun PolicyList(
    board: JSONObject, advice: Advice, rack: ReviewRack, inspect: (Int) -> Unit,
    compact: Boolean, u: Dp, modifier: Modifier
) {
    val scroll = rememberScrollState()
    val recommended = board.discardKey(advice.index)
    Column(modifier.drawWithContent {
        drawContent()
        if (scroll.maxValue in 1 until Int.MAX_VALUE) {
            val height = size.height
            val handle = height * height / (height + scroll.maxValue)
            val top = (height - handle) * scroll.value / scroll.maxValue
            drawLine(brass, Offset(size.width, top), Offset(size.width, top + handle),
                u.toPx() * 3, StrokeCap.Round)
        }
    }.padding(end = u * 6).verticalScroll(scroll)) {
        for ((index, probability) in advice.candidates) {
            val action = board.actions().optJSONObject(index) ?: continue
            val move = action.policyName()
            val percentage = policyPercent(probability)
            val preferred = index == advice.index ||
                (recommended != null && board.discardKey(index) == recommended)
            val tint = if (preferred) celadon else muted
            val tap = if (index in rack.actions.values) {
                Modifier.clickable(onClickLabel = "查看进张", role = Role.Button) { inspect(index) }
            } else Modifier
            Column(Modifier.fillMaxWidth().height(u * (if (compact) 82 else 63)).then(tap),
                verticalArrangement = Arrangement.Center) {
                if (compact) {
                    ReviewText(move, u * 23, if (preferred) ivory else muted)
                    ReviewText(percentage, u * 22, tint, Modifier.align(Alignment.End))
                } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    BoxWithConstraints(Modifier.weight(1f).padding(end = u * 6)) {
                        val font = minOf(u * 26, maxWidth / (move.length + .1f))
                        ReviewText(move, font, if (preferred) ivory else muted)
                    }
                    ReviewText(percentage, u * 24, tint)
                }
                Spacer(Modifier.height(u * 7))
                Canvas(Modifier.fillMaxWidth().height(u * 6)) {
                    val corner = CornerRadius(size.height / 2)
                    drawRoundRect(Color(0xff091611), cornerRadius = corner)
                    drawRoundRect(if (preferred) celadon else muted.copy(alpha = .65f),
                        size = Size(size.width * probability.toFloat().coerceIn(0f, 1f), size.height),
                        cornerRadius = corner)
                }
            }
        }
    }
}

@Composable
private fun RowScope.AnalysisTab(
    name: String, tag: String, span: Float, active: Boolean, compact: Boolean, u: Dp, choose: () -> Unit
) {
    val tint = if (active) brass else muted
    Box(Modifier.weight(span).fillMaxHeight().testTag(tag)
        .semantics { selected = active }
        .clickable(role = Role.Tab, onClick = uiClick(if (active) ButtonSound.None else ButtonSound.Tap, choose))
        .drawBehind {
            if (active) {
                val y = size.height - 3 * u.toPx()
                drawLine(brass, Offset(size.width * .12f, y), Offset(size.width * .88f, y),
                    3 * u.toPx(), StrokeCap.Round)
            }
        }, contentAlignment = Alignment.Center) {
        ReviewText(name, u * (if (compact) 18 else 22), tint)
    }
}

private fun previewText(verb: String, tile: String, result: Efficiency?, score: Double?): String =
    buildString {
        append(verb + tileName(tile))
        if (result != null) {
            append("，${result.distance()}，进张 ${result.improvements.size} 种 ${result.remaining} 枚")
        }
        if (score != null) append("，$REVIEW_POLICY_LABEL ${policyPercent(score)}")
    }

@Composable
private fun ColumnScope.DiscardPreview(
    move: JSONObject, result: Efficiency?, pending: Boolean, score: Double?, waiting: Boolean,
    hasCopies: Boolean, compact: Boolean, u: Dp
) {
    val tile = move.getString("pai")
    val verb = if (move.optBoolean("tsumogiri")) "摸切" else "手切"
    val odds = if (waiting) "分析中" else policyPercent(score)
    val label = previewText(verb, tile, result, score)
    Column(Modifier.fillMaxWidth().testTag("review-outs-active")
        .semantics { contentDescription = label }) {
        Row(Modifier.fillMaxWidth().height(u * 68).readout()
            .padding(horizontal = u * (if (compact) 9 else 13)),
            verticalAlignment = Alignment.CenterVertically) {
            ReviewText(verb, u * (if (compact) 22 else 25), brass)
            Spacer(Modifier.width(u * 8))
            Tile(Face(tile), u * (if (compact) 37 else 41))
            Spacer(Modifier.weight(1f))
            ReviewText(odds, u * (if (compact) 18 else 24), celadon)
        }
        if (result != null) {
            val amount = "${result.improvements.size}种 · 未见${result.remaining}枚"
            Row(Modifier.fillMaxWidth().height(u * 43),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                ReviewText(result.distance(), u * (if (compact) 20 else 23), brass)
                ReviewText(if (compact) amount.replace(" ", "") else amount, u * (if (compact) 17 else 20))
            }
        }
    }
    if (result == null || result.improvements.isEmpty()) {
        Box(Modifier.fillMaxWidth().weight(1f).testTag("review-outs"), contentAlignment = Alignment.Center) {
            val text = when {
                pending -> "正在计算进张…"
                result == null -> "无法计算进张"
                else -> "有效牌均已可见"
            }
            ReviewText(text, u * (if (compact) 20 else 24), muted)
        }
    } else {
        val entries = remember(result) { result.improvements.entries.chunked(5) }
        val scroll = rememberLazyListState()
        val w = u * (if (compact) 29 else 34)
        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("review-outs")
            .scrollHint(scroll, u).padding(end = if (entries.size > 2) u * 9 else 0.dp), state = scroll,
            verticalArrangement = if (entries.size == 1) Arrangement.Center else Arrangement.Top) {
            items(entries) { group ->
                // Use whole rows at rest. Fixed heights used to leave the
                // top few pixels of a third row just above the footer.
                val row = if (entries.size == 1) Modifier.height(u * 72)
                    else Modifier.fillParentMaxHeight(.5f)
                Row(row.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    for ((face, unseen) in group) {
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {
                            contentDescription = "${tileName(face)}，未见 $unseen 枚"
                        }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Tile(Face(face), w)
                            ReviewText("×$unseen", u * 20, if (unseen < 2) brass else ivory)
                        }
                    }
                    if (group.size < 5) Spacer(Modifier.weight((5 - group.size).toFloat()))
                }
            }
        }
    }
    Spacer(Modifier.fillMaxWidth().height(u).background(ReviewInk.rule))
    BoxWithConstraints(Modifier.fillMaxWidth().height(u * 39), contentAlignment = Alignment.Center) {
        if (hasCopies && maxWidth >= u * 210) {
            val size = minOf(u * 19, maxWidth / 13)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                ReviewText(SHARED_DISCARD_HINT, size, muted, strong = false)
                ReviewText("点牌切换", size, brass)
            }
        } else ReviewText(if (hasCopies) SHARED_DISCARD_HINT else "点牌看进张",
            u * (if (compact) 19 else 22), if (hasCopies) muted else brass, strong = !hasCopies)
    }
}

@Composable
private fun PolicyHeading(
    available: Boolean, previewing: Boolean, changeTab: (Boolean) -> Unit,
    compact: Boolean, u: Dp
) {
    Row(Modifier.fillMaxWidth().height(u * 56), verticalAlignment = Alignment.CenterVertically) {
        if (available) {
            AnalysisTab("进张", "review-outs-tab", 1f, previewing, compact, u) { changeTab(true) }
            AnalysisTab(REVIEW_POLICY_LABEL, "review-policy-tab", 1.6f, !previewing, compact, u) { changeTab(false) }
        } else {
            Spacer(Modifier.weight(1f))
            ReviewText(REVIEW_POLICY_LABEL, u * (if (compact) 23 else 26))
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun Policy(
    board: JSONObject, advice: Advice?, onRetry: () -> Unit,
    rack: ReviewRack, preview: Int?, changeTab: (Boolean) -> Unit, inspect: (Int) -> Unit,
    scores: Map<Int, Double>, results: List<Efficiency>?, compact: Boolean, u: Dp, modifier: Modifier
) {
    val available = rack.actions.isNotEmpty()
    val previewing = preview != null
    val result = results?.find { it.action == preview }
    val size = when {
        !available -> Modifier.heightIn(max = u * 396)
        previewing && (result?.improvements?.size ?: 0) <= 5 -> Modifier.height(u * 334)
        else -> Modifier.height(u * 396)
    }
    Column(modifier.then(size).testTag("review-policy")
        .walnutFrame(u * 9, u * 11, miter = true).padding(u * (if (compact) 12 else 16))) {
        PolicyHeading(available, previewing, changeTab, compact, u)
        Spacer(Modifier.height(u * 6))
        when {
            preview != null -> key(preview) {
                DiscardPreview(board.actions().getJSONObject(preview), result,
                    results == null, scores[preview], advice == null, rack.hasCopies, compact, u)
            }
            advice == null -> ReviewText("Miai 分析中…", u * 25, muted)
            advice.error != null || advice.candidates.isEmpty() -> {
                ReviewText(advice.error ?: "未返回候选概率", u * 23, vermilion, lines = 3)
                if (advice.error != "Miai 未加载") {
                    Spacer(Modifier.height(u * 12))
                    InkButton("重新分析", onRetry, Modifier.fillMaxWidth().height(u * 65)
                        .testTag("review-reanalyze"), labelSize = u * 25)
                }
            }
            else -> {
                Spacer(Modifier.fillMaxWidth().height(u).background(ReviewInk.rule))
                PolicyList(board, advice, rack, inspect, compact, u, Modifier.fillMaxWidth().weight(1f, fill = false))
                if (rack.hasCopies) Box(Modifier.fillMaxWidth().height(u * 39), contentAlignment = Alignment.Center) {
                    ReviewText(SHARED_DISCARD_HINT, u * (if (compact) 19 else 22), muted, strong = false)
                }
            }
        }
    }
}

// On 4:3 a third row of sideways discards leaves an extremely narrow
// corridor. Use the four open corners, keeping the intervening felt clear.
private class Corners(val width: Dp, val tableHeight: Dp) {
    val u = minOf(width / 290, tableHeight / 880)
    val top = tableHeight * .132f
    private val high = tableHeight * .14f
    private val low = tableHeight * .175f
    val gap = tableHeight * .56f - top - high
    val upper = Modifier.fillMaxWidth().height(high)
        .walnutFrame(u * 8, u * 10, miter = true).padding(u * 10)
    val lower = Modifier.fillMaxWidth().height(low)
        .walnutFrame(u * 8, u * 10, miter = true).padding(u * 11)
}

@Composable
private fun Corners.ChoiceCorners(
    marks: List<Mark>, pending: Boolean, difference: Boolean, copies: Boolean, compare: (() -> Unit)?,
    compareAdvice: (() -> Unit)?, modifier: Modifier
) {
    Column(modifier.testTag("review-compare")) {
        Row(upper, verticalAlignment = Alignment.CenterVertically) {
            marks.forEachIndexed { i, mark ->
                if (i > 0) Spacer(Modifier.fillMaxHeight(.75f).width(u).background(ReviewInk.rule))
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {},
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    val move = mark.move
                    val group = move != null && move.tiles.size > 1
                    val label = if (group) mark.title + " " + move?.verb else mark.title
                    Box(Modifier.background(mark.tint, RoundedCornerShape(u * 4))
                        .padding(horizontal = u * 7, vertical = u)) {
                        ReviewText(label, u * 21, lacquer)
                    }
                    Spacer(Modifier.height(u * 7))
                    if (move == null) {
                        ReviewText(if (pending) "分析中" else "无结果", u * 22, muted)
                    } else {
                        Row(Modifier.height(u * 55), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(u * 4)) {
                            if (!group) ReviewText(move.verb, u * 24)
                            val face = if (group) minOf(u * 39,
                                (width - u * 28) / marks.size / move.tiles.size - u * 4) else u * 39
                            for (tile in move.tiles) Tile(tile, face)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(gap))
        Column(lower, verticalArrangement = Arrangement.SpaceEvenly,
            horizontalAlignment = Alignment.CenterHorizontally) {
            ComparisonHeading(marks, difference, compareAdvice, false, u, u * (if (copies) 43 else 49))
            if (compare != null) {
                if (copies) ReviewText(SHARED_DISCARD_HINT, u * 19, muted, strong = false)
                InkButton("牌效对比", compare, Modifier.fillMaxWidth().height(u * (if (copies) 57 else 65))
                    .testTag("review-efficiency"), labelSize = u * 27, feedback = ButtonSound.Page)
            }
        }
    }
}

@Composable
private fun Corners.OutsCorner(result: Efficiency?, pending: Boolean, compare: () -> Unit) {
    Column(lower.testTag("review-outs")
        .clickable(role = Role.Button, onClickLabel = "查看全部进张", onClick = uiClick(ButtonSound.Page, compare)),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (result == null || result.improvements.isEmpty()) {
            val message = when {
                pending -> "正在计算进张…"
                result == null -> "无法计算进张"
                else -> "有效牌均已可见"
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ReviewText(message, u * 24) }
            return@Column
        }
        val tiles = result.improvements.entries.toList()
        Row(Modifier.fillMaxWidth().height(u * 41).padding(horizontal = u * 8),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            ReviewText(if (result.shanten == 0) "待牌" else "进张", u * 23, brass)
            ReviewText("${tiles.size}种 · 未见${result.remaining}枚  ›", u * 22)
        }
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically) {
            val count = if (tiles.size > 5) 4 else tiles.size
            for ((tile, unseen) in tiles.take(count)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Tile(Face(tile), u * 43)
                    ReviewText("×$unseen", u * 22, if (unseen < 2) brass else ivory)
                }
            }
            if (tiles.size > count) ReviewText("+${tiles.size - count}", u * 24, brass)
        }
    }
}

@Composable
private fun Corners.PolicyCorners(
    board: JSONObject, advice: Advice?, onRetry: () -> Unit,
    rack: ReviewRack, preview: Int?, changeTab: (Boolean) -> Unit, inspect: (Int) -> Unit,
    scores: Map<Int, Double>, results: List<Efficiency>?, onEfficiency: (Int) -> Unit, modifier: Modifier
) {
    val result = results?.find { it.action == preview }
    Column(modifier.testTag("review-policy")) {
        Column(upper) {
            PolicyHeading(rack.actions.isNotEmpty(), preview != null, changeTab, false, u)
            if (preview != null) {
                val move = board.actions().getJSONObject(preview)
                val tile = move.getString("pai")
                val verb = if (move.optBoolean("tsumogiri")) "摸切" else "手切"
                val score = scores[preview]
                Row(Modifier.fillMaxSize().testTag("review-outs-active")
                    .semantics { contentDescription = previewText(verb, tile, result, score) }
                    .readout().padding(horizontal = u * 10),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    ReviewText(verb, u * 22, brass)
                    Tile(Face(tile), u * 30)
                    ReviewText(if (advice == null) "分析中" else policyPercent(score), u * 23, celadon)
                    ReviewText(result?.distance() ?: "…", u * 22)
                }
            } else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val count = advice?.candidates?.size ?: 0
                if (count > 0) ReviewText("共 $count 项", u * 22, muted, strong = false)
            }
        }
        Spacer(Modifier.height(gap))
        if (preview != null) {
            OutsCorner(result, results == null) { onEfficiency(preview) }
        } else {
            Column(lower, verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                when {
                    advice == null -> ReviewText("Miai 分析中…", u * 24, muted)
                    advice.error != null || advice.candidates.isEmpty() -> {
                        ReviewText(advice.error ?: "未返回候选概率", u * 22, vermilion, lines = 2)
                        if (advice.error != "Miai 未加载") InkButton("重新分析", onRetry,
                            Modifier.fillMaxWidth().height(u * 62).testTag("review-reanalyze"), labelSize = u * 24)
                    }
                    else -> PolicyList(board, advice, rack, inspect, false, u, Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
internal fun ReviewChoices(
    board: JSONObject, moment: ReviewMoment, projection: FloatArray, selected: Int,
    advice: Advice?, onRetry: () -> Unit, onEfficiency: (Int) -> Unit,
    tableWidth: Dp, tableHeight: Dp, example: Boolean = false, difference: Boolean = false
) {
    val players = board.getJSONArray("players")
    fun river(seat: Int) = players.getJSONObject(seat).getJSONArray("river").length()
    // Reserve the side rivers, their arrows, and any third-row extensions of
    // the near and far rivers. Keep the outer racks and the entire hand clear.
    val side = maxOf(river(1), river(3))
    val exposed = (1..3 step 2).any {
        players.getJSONObject(it).getJSONArray("melds").length() > 0
    }
    val outer = projection.sideRackInset(tableWidth) + tableHeight * (if (exposed) .087f else .060f)
    val inside = tableHeight * when {
        side > 12 || maxOf(river(0), river(2)) > 18 -> .434f
        side > 6 -> .363f
        else -> .298f
    }
    val room = tableWidth / 2 - outer - inside
    val split = room < tableHeight * .216f
    val extension = (maxOf(river(0), river(2)) - 18).coerceIn(0, 4)
    val clearance = if (split) tableHeight * (.188f + .052f * extension) else inside
    val available = tableWidth / 2 - outer - clearance
    val width = minOf(tableHeight * .397f, available)
    val corners = if (split) Corners(width, tableHeight) else null
    val offset = outer + (available - width) / 2
    val compact = width < minOf(tableHeight * .32f, 108.dp) || width < tableHeight * .22f
    // Keep room below the panels for probability meters on a 20:9 phone.
    val u = corners?.u ?: minOf(width / (if (compact) 198 else 248), tableHeight / 770)
    val top = corners?.top ?: tableHeight * .148f
    val left = Modifier.absoluteOffset(offset, top).width(width)
    val right = Modifier.absoluteOffset(tableWidth - offset - width, top).width(width)
    val marks = remember(board, moment, selected, advice) {
        comparisonMarks(board, moment, selected, -1, advice)
    }
    val rack = remember(board) { ReviewRack(board) }
    val scores = remember(rack, advice) { rack.probability(advice) }
    val results by produceState<List<Efficiency>?>(null, board) {
        if (rack.actions.isNotEmpty()) value = withContext(Dispatchers.Default) { discardEfficiency(board) }
    }
    var active by remember(rack, selected) { mutableStateOf(rack.initialAction(selected, -1)) }
    var showOuts by remember(rack) { mutableStateOf<Boolean?>(null) }
    val failed = advice != null && (advice.error != null || advice.candidates.isEmpty())
    val preview = active.takeIf { showOuts ?: !failed }
    val fallback = active ?: listOfNotNull(selected, advice?.index).firstOrNull { it in rack.actions.values }
        ?: rack.actions.values.firstOrNull()
    // Both the hand hit targets and the policy rows share this action.
    val audio = LocalTableAudio.current
    val inspect = { choice: Int ->
        if (preview != choice) audio?.button(ButtonSound.Tap)
        active = choice
        showOuts = true
    }
    Box(Modifier.fillMaxWidth().height(tableHeight)) {
        ReviewHand(board, projection, rack, marks, scores, preview, advice != null, tableHeight,
            crowded = corners != null || river(0) > 12, inspect = inspect)
    }
    val arrival = panelProgress(board, 135)
    val compare: (() -> Unit)? = fallback?.let { focus -> { onEfficiency(focus) } }
    val compareAdvice: (() -> Unit)? = if (difference && advice != null &&
        selected in rack.actions.values && advice.index in rack.actions.values) {
        { onEfficiency(advice.index) }
    } else null
    val changeTab = { outs: Boolean ->
        if (outs && fallback != null) inspect(fallback) else showOuts = false
    }
    if (corners != null) {
        corners.ChoiceCorners(marks, advice == null, difference, rack.hasCopies, compare, compareAdvice,
            left.panelArrival(arrival, u * 8))
        corners.PolicyCorners(board, advice, onRetry, rack, preview,
            changeTab, inspect, scores, results, onEfficiency, right.panelArrival(arrival, u * 8))
        return
    }
    Comparison(marks, advice, compare, difference, compareAdvice, compact, u,
        left.panelArrival(arrival, u * 12))
    Policy(board, advice, onRetry, rack, preview,
        changeTab, inspect, scores, results, compact, u, right.panelArrival(arrival, u * 12))
}
