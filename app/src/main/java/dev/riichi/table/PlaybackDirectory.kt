package dev.riichi.table

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal class PlaybackHand(
    val number: Int, val start: Int, val end: Int, private val completed: Boolean,
    private val first: Decision?, val bookmarkCount: Int
) {
    fun settled(frame: ReplayFrame) = completed || frame.step == end && frame.board.settled()

    fun endTitle(frame: ReplayFrame) = if (settled(frame)) "局末" else "末步"

    fun title(frame: ReplayFrame, compact: Boolean = false): String {
        // A hand can end before the player gets a choice. Never borrow the
        // name of the next hand or guess who repeated as dealer.
        val board = if (frame.step in start..end) frame.board else first?.board ?: return "第 $number 局"
        val wind = "东南西北"[board.optInt("wind").coerceIn(0, 3)]
        val round = "一二三四"[(board.optInt("kyoku", 1) - 1).coerceIn(0, 3)]
        val honba = board.optInt("honba")
        val repeat = if (compact && honba == 0) "" else "  ${honba}本场"
        return "$wind${round}局$repeat"
    }
}

internal data class PlaybackBookmark(val step: Int, val board: JSONObject?)

// Use the recorded deals as boundaries, including hands with no player input.
// Nothing here opens the engine or requests a frame while browsing the list.
internal class PlaybackIndex(replay: ReplayState) {
    // The player can mark the pending choice before making a move. It has
    // no stored answer, and must never enter the reviewable decision list.
    val bookmarks = buildList {
        replay.decisions.filter { it.marked }.forEach { add(PlaybackBookmark(it.step, it.board)) }
        if (replay.pendingMark) add(PlaybackBookmark(replay.total, null))
    }
    val marks = bookmarks.mapTo(linkedSetOf()) { it.step }
    val choices = replay.decisions.mapTo(linkedSetOf()) { it.step }
    val starts = replay.hands.toSet()
    val hands = replay.hands.mapIndexed { i, start ->
        val next = replay.hands.getOrNull(i + 1)
        val end = next?.minus(1) ?: replay.total
        val first = replay.decisions.firstOrNull { it.step in start..end }
        PlaybackHand(i + 1, start, end, next != null || replay.ended, first,
            marks.count { it in start..end })
    }

    fun handAt(step: Int) = hands.last { it.start <= step }
}

@Composable
internal fun PlaybackFlag(marked: Boolean, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val flag = Path().apply {
            moveTo(.07f*w, .06f*h)
            lineTo(.93f*w, .06f*h)
            lineTo(.93f*w, .92f*h)
            lineTo(.50f*w, .72f*h)
            lineTo(.07f*w, .92f*h)
            close()
        }
        if (marked) drawPath(flag, ReviewInk.seal)
        drawPath(flag, ReviewInk.ivory, style = Stroke(.105f*w))
    }
}

// Opening/ending positions are absolute replay steps. Statistics and
// difference rows use decision indices. Empty hands have no decision index.
internal data class DirectoryHand(
    val title: String, val opening: Int, val active: Boolean, val marks: Int, val first: Int?,
    val end: Int? = null, val settled: Boolean = false
)

internal fun directoryHands(
    catalog: PlaybackIndex?, frame: ReplayFrame?, decisions: List<Decision>,
    positions: ReviewPositions, current: Int
): List<DirectoryHand> {
    if (catalog != null && frame != null) return catalog.hands.map { hand ->
        val index = decisions.binarySearchBy(hand.start) { it.step }.let { if (it < 0) -it - 1 else it }
        val first = index.takeIf { it < decisions.size && decisions[it].step <= hand.end }
        DirectoryHand(hand.title(frame), hand.start, frame.step in hand.start..hand.end,
            hand.bookmarkCount, first, hand.end, hand.settled(frame))
    }
    // Older logs only retained the decisions. Don't fabricate a deal or a
    // settlement for them. Their directory seeks by decision index.
    val starts = positions.rounds.toList()
    return starts.mapIndexed { i, start ->
        val range = start until (starts.getOrNull(i + 1) ?: decisions.size)
        DirectoryHand(positions.moments[start].round, start, current in range,
            positions.marks.count { it in range }, start)
    }
}

@Composable
internal fun ColumnScope.PlaybackBookmarks(
    entries: List<PlaybackBookmark>, decisions: List<Decision>, currentStep: Int, replay: Boolean,
    state: LazyListState, u: Dp, jump: (Int) -> Unit
) {
    Row(Modifier.fillMaxWidth().height(u * 58).padding(horizontal = u * 24),
        verticalAlignment = Alignment.CenterVertically) {
        ReviewText("局次", u * 23, ReviewInk.muted, Modifier.weight(1f))
        ReviewText("巡数", u * 23, ReviewInk.muted, Modifier.weight(1f))
        ReviewText("决策", u * 23, ReviewInk.muted, Modifier.weight(1f))
        ReviewText("步数", u * 23, ReviewInk.muted, Modifier.weight(1f))
        Spacer(Modifier.width(u * 145))
    }
    Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xff0d211a)), contentAlignment = Alignment.Center) {
        if (entries.isEmpty()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                ReviewText("暂无书签", u * 31)
                Spacer(Modifier.height(u * 15))
                ReviewText("停在自家决策处，点右上角「更多」添加书签。", u * 23,
                    ReviewInk.muted, strong = false)
            }
        } else LazyColumn(Modifier.fillMaxSize().testTag("replay-bookmark-list").scrollHint(state, u), state) {
            items(entries, key = { it.step }) { item ->
                val point = remember(item.board) { item.board?.let { reviewMoment(it).forDirectory() } }
                val index = decisions.binarySearchBy(item.step) { it.step }
                val target = if (replay) item.step else index
                val active = item.step == currentStep
                val source = remember { MutableInteractionSource() }
                val pressed by source.collectIsPressedAsState()
                val tag = if (replay) "replay-mark-$target" else "review-mark-$target"
                Row(Modifier.fillMaxWidth().height(maxOf(u * 88, 56.dp)).testTag(tag)
                    .semantics { selected = active }
                    .clickable(interactionSource = source, indication = null, role = Role.Button,
                        onClickLabel = "定位至书签", enabled = target >= 0,
                        onClick = uiClick { jump(target) })
                    .drawBehind {
                        if (pressed || active) drawRect(Color(0xff265345))
                        drawLine(ReviewInk.rule, Offset.Zero, Offset(size.width, 0f), u.toPx())
                    }.padding(horizontal = u * 24), verticalAlignment = Alignment.CenterVertically) {
                    val ink = if (active) ReviewInk.celadon else ReviewInk.ivory
                    ReviewText(point?.round ?: "暂停处", u * 25, ink, Modifier.weight(1f))
                    ReviewText(point?.let { "第 ${it.turn} 巡" } ?: "—", u * 25, ink, Modifier.weight(1f))
                    ReviewText(if (index < 0) "待自家选择" else "第 ${index + 1} 手",
                        u * 25, ink, Modifier.weight(1f))
                    ReviewText(if (item.step == 0) "开局" else "第 ${item.step} 步",
                        u * 25, ink, Modifier.weight(1f))
                    Box(Modifier.width(u * 145).fillMaxHeight(.77f).walnutKey(pressed),
                        contentAlignment = Alignment.Center) {
                        Letter("定位", u * 25)
                    }
                }
            }
        }
    }
    Box(Modifier.height(u * 88).fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        ReviewText("共 ${entries.size} 个书签", u * 24, ReviewInk.muted)
    }
}
