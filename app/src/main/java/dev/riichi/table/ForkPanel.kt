package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.riichi.table.ReviewInk.brass
import dev.riichi.table.ReviewInk.celadon
import dev.riichi.table.ReviewInk.ivory
import dev.riichi.table.ReviewInk.muted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

private val Efficiency.count get() = improvements.values.sum()
private val Efficiency.distance get() = if (shanten == 0) "听牌" else "$shanten 向听"

internal fun Efficiency.exclusive(other: Efficiency): Map<String, Int> =
    improvements.filterKeys { it !in other.improvements }

/** Only compare the two choices at the shared position, never a later score
 * or a draw that the other seat order / call sequence might not encounter. */
internal fun forkSummary(same: Boolean, original: Efficiency?, branch: Efficiency?): String {
    if (same) return "选择相同"
    if (original == null || branch == null) return "选择不同"
    if (original.shanten != branch.shanten) return "原局 ${original.distance} · 分支 ${branch.distance}"
    val change = branch.count - original.count
    val detail = when {
        change > 0 -> "分支多 $change 枚进张"
        change < 0 -> "分支少 ${abs(change)} 枚进张"
        original.count == 0 -> "进张均已见尽"
        original.improvements == branch.improvements -> "进张相同"
        else -> "进张枚数相同，牌种不同"
    }
    val distance = if (original.shanten == 0) "均已听牌" else "同为 ${original.distance}"
    return "$distance · $detail"
}

private fun forkHint(same: Boolean, original: Efficiency?, branch: Efficiency?, reduced: Boolean): String {
    if (original == null || branch == null) return "仅切牌显示进张"
    if (same) return ""
    val distinct = original.improvements.keys != branch.improvements.keys
    if (original.shanten != branch.shanten) return "向听数不同，进张枚数不能直接比较"
    if (!distinct || reduced) return ""
    return "金色标出独有进张"
}

@Composable
private fun SharedHand(pair: ForkComparison, moment: ReviewMoment, marks: List<Mark>, u: Dp) {
    val board = pair.original.board
    val hand = board.getJSONArray("hand")
    Row(Modifier.fillMaxWidth().height(u * 132).readout().padding(horizontal = u * 22),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(u * 172), verticalArrangement = Arrangement.spacedBy(u * 6)) {
            ReviewText("接手前", u * 32, brass)
            ReviewText(moment.context, u * 25, muted)
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            for (i in 0 until hand.length()) {
                if (i == hand.length() - 1 && board.optBoolean("drawn")) Spacer(Modifier.width(u * 13))
                Column(Modifier.width(u * 66), horizontalAlignment = Alignment.CenterHorizontally) {
                    Tile(Face(hand.getString(i)), u * 61)
                    Spacer(Modifier.height(u * 7))
                    Row(Modifier.height(u * 7), horizontalArrangement = Arrangement.spacedBy(u * 3)) {
                        val flags = marks.filter { it.slot == i && it.discard != null }
                        for (flag in flags) Spacer(Modifier.width(u * (if (flags.size == 1) 48 else 22))
                            .fillMaxHeight().background(flag.tint, RoundedCornerShape(50)))
                    }
                }
            }
        }
        Box(Modifier.width(u * 118), contentAlignment = Alignment.Center) {
            if (!board.optBoolean("drawn") && moment.tile != null) Tile(Face(moment.tile, true), u * 57)
            else ReviewText("${hand.length()} 张", u * 26, muted)
        }
    }
}

@Composable
private fun ForkOuts(
    row: Efficiency, opposite: Efficiency?, visible: Map<String, Int>, reduced: Boolean, side: String, u: Dp
) {
    val scroll = key(reduced) { rememberScrollState() }
    val count = visible.size
    Row(Modifier.fillMaxWidth().height(u * 57), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        ReviewText(row.distance, u * 32, ivory)
        // Filtering only changes which faces are drawn. Always count the full set
        // before displaying the subset, even when this side has no exclusive tiles.
        val total = row.count
        val totalTag = Modifier.testTag("compare-total-$side")
        if (reduced) {
            val exclusive = visible.values.sum()
            val font = u * (if (total >= 100) 26 else 27)
            ReviewText("总进张 ${row.improvements.size}种 ${total}枚", font, ivory, totalTag)
            ReviewText("独有 ${count}种 ${exclusive}枚", font, if (exclusive > 0) brass else muted,
                Modifier.testTag("compare-exclusive-$side"))
        } else {
            Spacer(Modifier.weight(1f))
            if (count > 10) ReviewText("可横滑", u * 23, muted, Modifier.padding(end = u * 15), strong = false)
            ReviewText("总进张  $count 种 · $total 枚", u * 30, ivory, totalTag)
        }
    }
    Row(Modifier.width(u * 551).height(u * 105).horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(u * 9), verticalAlignment = Alignment.CenterVertically) {
        if (count == 0) ReviewText(if (row.count > 0) "${row.count} 枚均为共有进张" else "有效牌均已可见",
            u * 26, muted)
        for ((tile, available) in visible) {
            val unique = opposite != null && tile !in opposite.improvements
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Tile(Face(tile), u * 47)
                ReviewText("×$available", u * 25, if (unique) brass else muted, strong = unique)
            }
        }
    }
}

@Composable
private fun RouteCard(
    id: Long, name: String, mark: Mark, row: Efficiency?, other: Efficiency?, u: Dp,
    original: Boolean, reduced: Boolean, onReplay: () -> Unit, modifier: Modifier
) {
    val key = if (original) "parent" else "child"
    val move = requireNotNull(mark.move)
    val visible = if (reduced && other != null) row?.exclusive(other) else row?.improvements
    val shape = RoundedCornerShape(u * 11)
    Column(modifier.background(mark.tint.copy(alpha = .058f), shape)
        .border(u * 2, mark.tint.copy(alpha = .54f), shape)
        .padding(horizontal = u * 24, vertical = u * 13)) {
        Row(Modifier.fillMaxWidth().height(u * 60), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(u * 9).height(u * 33).background(mark.tint, RoundedCornerShape(40)))
            Spacer(Modifier.width(u * 13))
            val title = if (id == EXAMPLE_ID) "$name · 示例" else "$name  ${recordLabel(id)}"
            ReviewText(title, u * 32, mark.tint, Modifier.weight(1f))
            if (reduced && (visible?.size ?: 0) > 10) {
                ReviewText("进张可横滑", u * 25, muted, strong = false)
            }
        }
        Row(Modifier.fillMaxWidth().height(u * 110).testTag("compare-move-$key"),
            horizontalArrangement = Arrangement.spacedBy(u * 15, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            ReviewText(move.verb, u * 38)
            for (face in move.tiles) Tile(face, u * 72)
        }
        Spacer(Modifier.fillMaxWidth().height(u * 2).background(ReviewInk.rule))
        if (row != null && visible != null) ForkOuts(row, other, visible, reduced, key, u) else {
            Box(Modifier.fillMaxWidth().height(u * 162), contentAlignment = Alignment.Center) {
                ReviewText(if (mark.discard == null) "未切牌" else "计算中…", u * 28, muted)
            }
        }
        Spacer(Modifier.weight(1f))
        InkButton("从这手回放与复盘", onReplay, Modifier.fillMaxWidth().height(maxOf(48.dp, u * 78))
            .testTag("compare-replay-$key"), primary = original, labelSize = u * 29, feedback = ButtonSound.Page)
    }
}

@Composable
internal fun ForkPanel(
    pair: ForkComparison, close: () -> Unit, replay: (Long, Int) -> Unit
) {
    val board = pair.original.board
    val moment = remember(board) { reviewMoment(board) }
    val marks = remember(pair) {
        comparisonMarks(board, moment, pair.original.selected, pair.branch.selected, null)
            .take(2).mapIndexed { i, mark -> mark.copy(tint = if (i == 0) brass else celadon) }
    }
    val cuts by produceState<List<Efficiency>?>(null, pair) {
        value = withContext(Dispatchers.Default) { discardEfficiency(board) }
    }
    val first = cuts?.firstOrNull { it.action == pair.original.selected }
    val second = cuts?.firstOrNull { it.action == pair.branch.selected }
    val same = marks[0].matches(marks[1])
    val distinct = first != null && second != null && first.improvements.keys != second.improvements.keys
    var filter by rememberSaveable(pair.childId) { mutableStateOf<Boolean?>(null) }
    val longRow = (first?.improvements?.size ?: 0) > 10 || (second?.improvements?.size ?: 0) > 10
    // An extra kind that takes a hand from five to four shanten is not
    // interchangeable with one that takes it from four to three.
    val reduced = distinct && (filter ?: (longRow && first?.shanten == second?.shanten))
    val step = pair.original.step
    BackHandler(onBack = uiClick(ButtonSound.Back, close))
    LibraryPage("分支对照", "比", close, "compare-close", "返回牌谱记录",
        Modifier.testTag("compare-panel"), tools = { u ->
            val position = if (step == 0) "开局" else "第 $step 步"
            ReviewText("${moment.round} · 第 ${moment.turn} 巡 · $position", u * 23, muted)
            if (distinct) {
                for (only in listOf(false, true)) {
                    Spacer(Modifier.width(u * (if (only) 10 else 28)))
                    InkButton(if (only) "只看差异" else "全部进张", { filter = only },
                        Modifier.size(u * 152, maxOf(48.dp, u * 62)).semantics { selected = reduced == only }
                            .testTag(if (only) "compare-diff" else "compare-all"),
                        primary = reduced == only, labelSize = u * 24,
                        feedback = if (reduced == only) ButtonSound.None else ButtonSound.Tap)
                }
            }
        }) {
        // Fit fourteen faces at the top while keeping both action targets at least 48 dp tall.
        val u = minOf(maxWidth / 1294, maxHeight / 660, (maxHeight - 48.dp).coerceAtLeast(0.dp) / 582)
        Column(Modifier.fillMaxSize()) {
            SharedHand(pair, moment, marks, u)
            Spacer(Modifier.height(u * 17))
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(u * 20)) {
                RouteCard(pair.parentId, if (pair.parentIsBranch) "上级分支" else "原局", marks[0],
                    first, second, u, true, reduced, { replay(pair.parentId, step) },
                    Modifier.weight(1f).fillMaxHeight())
                RouteCard(pair.childId, "分支", marks[1], second, first, u, false, reduced,
                    { replay(pair.childId, step) },
                    Modifier.weight(1f).fillMaxHeight())
            }
            Row(Modifier.fillMaxWidth().height(u * 67), verticalAlignment = Alignment.CenterVertically) {
                if (cuts != null) ReviewText(forkSummary(same, first, second),
                    u * 29, brass, Modifier.weight(1f).testTag("compare-summary"))
                else Spacer(Modifier.weight(1f))
                val hint = forkHint(same, first, second, reduced)
                if (hint.isNotEmpty()) ReviewText(hint, u * 24, muted, strong = false)
            }
        }
    }
}
