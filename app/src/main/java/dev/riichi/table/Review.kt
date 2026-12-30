package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

// The table and its hit targets share this viewport. The transport is outside it.
internal const val REVIEW_TABLE_HEIGHT = .88f
internal const val REVIEW_POLICY_LABEL = "Miai 偏好"
internal const val SHARED_DISCARD_HINT = "同牌手切共用概率"

internal object ReviewInk {
    val lacquer = Color(0xff10251f)
    val muted = Color(0xffc8d4c9)
    val celadon = Color(0xff92dfc4)
    val ivory = Color(0xfffff3da)
    val brass = Color(0xffffdc93)
    val seal = Color(0xffae3729)
    val vermilion = Color(0xffffa08b)
    val rule = Color(0x53d5bc88)
}

@Composable
internal fun ReviewText(
    text: String, size: Dp, color: Color = ReviewInk.ivory,
    modifier: Modifier = Modifier, lines: Int = 1, strong: Boolean = true
) {
    val font = with(LocalDensity.current) { size.toSp() }
    BasicText(text, modifier, maxLines = lines, overflow = TextOverflow.Ellipsis,
        style = TextStyle(color = color, fontSize = font,
            fontWeight = if (strong) FontWeight.Bold else FontWeight.Normal))
}

internal fun Modifier.woodBase(rim: Dp) = drawBehind {
    val edge = rim.toPx()
    Timber.frame(drawContext.canvas.nativeCanvas, 0f, 0f, size.width, size.height, edge, edge)
}

internal fun Modifier.readout() = drawBehind {
    Timber.well(drawContext.canvas.nativeCanvas, 0f, 0f, size.width, size.height,
        size.minDimension * .11f, true)
}

// A drag previews the destination without exposing the decision. Commit one
// seek on release so a long swipe does not trigger intermediate AI analyses.
@Composable
internal fun ReviewTimeline(
    positions: ReviewPositions, index: Int, u: Dp, onSeek: (Int) -> Unit, modifier: Modifier
) {
    val last = positions.moments.lastIndex
    var preview by remember(index, positions) { mutableIntStateOf(-1) }
    val current = if (preview >= 0) preview else index
    var focused by remember { mutableStateOf(false) }
    val moment = if (current == index) positions.moments[index] else positions.moments[current].forDirectory()
    Column(modifier.fillMaxHeight().testTag("review-timeline").semantics(mergeDescendants = true) {
        contentDescription = "跳转至第 ${index + 1} 手"
        stateDescription = "${moment.round}，第 ${moment.turn} 巡，${moment.kind}，第 ${current + 1} 手，共 ${last + 1} 手"
        if (last > 0) {
            progressBarRangeInfo = ProgressBarRangeInfo(current.toFloat(), 0f..last.toFloat(), last - 1)
            setProgress {
                if (!it.isFinite()) return@setProgress false
                val to = it.roundToInt().coerceIn(0, last)
                if (to == index) return@setProgress false
                onSeek(to)
                true
            }
        }
    }.railInput(index, last, u, { focused = it }, { preview = it }, onSeek)) {
        BoxWithConstraints(Modifier.fillMaxWidth().fillMaxHeight(.51f).readout().padding(horizontal = u * 12)) {
            val round = moment.round.removeSuffix("  0本场").replace("  ", " ")
            val turn = "${moment.turn}巡 · ${moment.kind}"
            val count = "${current + 1}/${last + 1}"
            // Allow room for long hands, repeated dealer hands and 3-digit indices.
            val font = minOf(u * 25, maxWidth / (round.length + turn.length + count.length * .6f + .7f))
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                ReviewText(round, font)
                ReviewText(turn, font, ReviewInk.muted)
                ReviewText(count, font, if (preview >= 0) ReviewInk.vermilion else ReviewInk.brass)
            }
        }
        StepRail(current, last + 1, positions.marks, u, Modifier.fillMaxSize(),
            preview >= 0 || focused, rounds = positions.rounds)
    }
}

@Composable
internal fun DifferenceProgress(search: DifferenceSearch, stop: () -> Unit, u: Dp) {
    BackHandler(onBack = uiClick(ButtonSound.Back, stop))
    Box(Modifier.fillMaxSize().background(Color(0x66030c09))
        .pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) {
        TableBack(stop, "review-diff-back", "停止查找并返回")
        Row(Modifier.testTag("review-diff-search").woodBase(u * 10).padding(u * 16),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(u * 14)) {
            val direction = when (search.direction) {
                -1 -> "上一分歧"
                1 -> "下一分歧"
                else -> "分歧"
            }
            Row(Modifier.height(u * 74).readout().padding(horizontal = u * 23),
                verticalAlignment = Alignment.CenterVertically) {
                ReviewText("正在查找$direction", u * 29)
                Spacer(Modifier.width(u * 28))
                ReviewText("${search.done} / ${search.total}", u * 27, ReviewInk.brass,
                    Modifier.width(u * 132))
            }
            InkButton("停止", stop, Modifier.size(u * 124, u * 74)
                .testTag("review-diff-stop"), labelSize = u * 29, feedback = ButtonSound.Back)
        }
    }
}

// The hint preference is independent of transport state and jump distance.
@Composable
internal fun HintSwitch(hints: Boolean, enabled: Boolean, set: (Boolean) -> Unit, u: Dp,
                        modifier: Modifier) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    val toggle = uiClick(if (hints) ButtonSound.Back else ButtonSound.Ok) { set(!hints) }
    Row(modifier.testTag("review-hints")
        .semantics {
            contentDescription = "复盘提示"
            stateDescription = if (hints) "已开启" else "已关闭"
        }
        .toggleable(value = hints, interactionSource = source, indication = null,
            enabled = enabled, role = Role.Switch, onValueChange = { if (it != hints) toggle() })
        .walnutKey(down), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(u * 8, Alignment.CenterHorizontally)) {
        Letter("提示", u * 22, color = if (enabled) ReviewInk.ivory else ReviewInk.muted.copy(alpha = .55f))
        SwitchSlot(u * .64f, hints, down)
    }
}

// Keep the header, back target and table columns independent of how many
// rows an asynchronous analysis has produced. Only the body can scroll.
@Composable
internal fun StudySheet(
    title: String, seal: String, subtitle: String, tag: String, close: () -> Unit, closeTag: String,
    backLabel: String, content: @Composable ColumnScope.(Dp) -> Unit
) {
    BackHandler(onBack = uiClick(ButtonSound.Back, close))
    LibraryPage(title, seal, close, closeTag, backLabel,
        Modifier.testTag(tag), tools = { size -> Caption(subtitle, size * 23, ReviewInk.brass) }) { size ->
        val u = minOf(size, maxWidth / 1220, maxHeight / 555)
        Column(Modifier.fillMaxSize()) {
            Spacer(Modifier.fillMaxWidth().height(u * 2).background(ReviewInk.rule))
            content(u)
        }
    }
}

// Keep whole rows at rest, with enough separation for two neighbouring
// 48 dp tap targets on shorter phones.
internal fun BoxWithConstraintsScope.studyRows(u: Dp, maximum: Int = 5): Int =
    (maxHeight / maxOf(62.dp, u * 82)).toInt().coerceIn(1, maximum)
