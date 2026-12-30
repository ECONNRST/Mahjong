package dev.riichi.table

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.riichi.table.ReviewInk.brass
import dev.riichi.table.ReviewInk.celadon
import dev.riichi.table.ReviewInk.ivory
import dev.riichi.table.ReviewInk.muted

@Composable
private fun RoundHead(u: Dp) {
    Row(Modifier.fillMaxWidth().height(u * 56).padding(horizontal = u * 16),
        verticalAlignment = Alignment.CenterVertically) {
        @Composable fun Cell(label: String, modifier: Modifier) {
            Box(modifier, contentAlignment = Alignment.Center) {
                ReviewText(label, u * 23, muted)
            }
        }
        Cell("局次", Modifier.width(u * 240))
        Cell("步数", Modifier.width(u * 158))
        Cell("已分析", Modifier.width(u * 130))
        Cell("首选", Modifier.weight(1f))
        Cell("次选", Modifier.weight(1f))
        Cell("前二", Modifier.weight(1f))
        Cell("与首选分歧", Modifier.width(u * 176))
        Cell("局末", Modifier.width(u * 123))
    }
}

@Composable
private fun RowScope.RoundRate(label: String, rate: Int?, hits: Int, total: Int, color: Color,
                               u: Dp, tag: String) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        ReviewText(rateLabel(rate), u * 27, if (rate == null) muted else color,
            Modifier.testTag(tag).semantics { stateDescription = label })
        if (rate != null) {
            ReviewText("$hits/$total", u * 19, muted, strong = false)
        }
    }
}

@Composable
private fun RoundEntry(
    row: DirectoryHand, hand: HandStats?, u: Dp, height: Dp,
    jump: (Int) -> Unit, resultAt: ((Int) -> Unit)?, differences: (Int) -> Unit
) {
    val end = row.end
    val start = row.opening
    val press = remember { MutableInteractionSource() }
    val down by press.collectIsPressedAsState()
    val openTag = if (end == null) "review-round-$start" else "replay-round-$start"
    Row(Modifier.fillMaxWidth().height(height).drawBehind {
        if (row.active) {
            drawRect(Color(0xff265345))
            drawRect(brass, size = Size((u * 5).toPx(), size.height))
        }
        drawLine(Color(0xff2a463b), Offset.Zero, Offset(size.width, 0f), u.toPx())
    }.padding(horizontal = u * 16), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(u * 240).fillMaxHeight(.79f).testTag(openTag)
            .semantics {
                selected = row.active
                contentDescription = row.title + if (end == null) " 第一手" else " 开局"
                stateDescription = if (end == null) "第 ${start + 1} 手" else "第 $start 步"
            }.clickable(interactionSource = press, indication = null, role = Role.Button,
                onClick = uiClick { jump(start) })
            .walnutKey(down), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            if (row.marks > 0) {
                PlaybackFlag(true, Modifier.size(u * 16, u * 23)
                    .semantics { contentDescription = "${row.marks} 个书签" })
                Spacer(Modifier.width(u * 7))
            }
            ReviewText(row.title, u * 23, if (row.active) celadon else ivory)
        }
        val span = when (end) {
            null -> "—"
            start -> "仅开局"
            else -> "$start – $end"
        }
        Box(Modifier.width(u * 158), contentAlignment = Alignment.Center) {
            ReviewText(span, u * 23, muted)
        }
        if (hand == null) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                ReviewText("本局没有自家决策", u * 23, muted, strong = false)
            }
        } else {
            Column(Modifier.width(u * 130), horizontalAlignment = Alignment.CenterHorizontally) {
                ReviewText("${hand.done} / ${hand.total}", u * 24, if (hand.complete) ivory else muted)
                if (hand.failed > 0) ReviewText("${hand.failed} 手失败", u * 19, ReviewInk.vermilion)
            }
            val i = hand.start
            RoundRate("${row.title} 首选符合率", hand.firstRate, hand.first, hand.compared, celadon, u,
                "review-stats-first-$i")
            RoundRate("${row.title} 次选符合率", hand.secondRate, hand.second, hand.compared, brass, u,
                "review-stats-second-$i")
            RoundRate("${row.title} 前二符合率", hand.topTwoRate, hand.topTwo, hand.compared, ivory, u,
                "review-stats-top-two-$i")
            val label = hand.differenceLabel()
            if (hand.differences.isNotEmpty()) {
                InkButton(label, { differences(i) }, Modifier.width(u * 176).fillMaxHeight(.79f)
                    .testTag("review-differences-$i").semantics {
                        contentDescription = "查看${row.title}的 ${hand.differences.size} 手分歧"
                    }, labelSize = u * 24, feedback = ButtonSound.Page)
            } else Box(Modifier.width(u * 176), contentAlignment = Alignment.Center) {
                ReviewText(label, u * 22, muted, strong = false)
            }
        }
        Box(Modifier.width(u * 123), contentAlignment = Alignment.CenterEnd) {
            if (end == null || end == start) {
                Letter("—", u * 24, Modifier.fillMaxWidth(), color = muted)
            } else {
                val details = row.settled && resultAt != null
                val label = if (details) "结算" else if (row.settled) "局末" else "末步"
                InkButton(label, {
                    if (details) resultAt(end) else jump(end)
                }, Modifier.width(u * 109).fillMaxHeight(.79f).testTag("replay-end-$end").semantics {
                    contentDescription = "${row.title} $label"
                    stateDescription = "第 $end 步"
                }, labelSize = u * 24, feedback = if (details) ButtonSound.Page else ButtonSound.Tap)
            }
        }
    }
}

@Composable
private fun ColumnScope.RoundList(
    rows: List<DirectoryHand>, stats: ReviewStats, state: LazyListState, u: Dp,
    jump: (Int) -> Unit, resultAt: ((Int) -> Unit)?, differences: (Int) -> Unit
) {
    val byDecision = remember(stats.hands) { stats.hands.associateBy { it.start } }
    RoundHead(u)
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).background(Color(0xff0d211a))) {
        val visible = studyRows(u)
        val height = with(LocalDensity.current) { (constraints.maxHeight / visible).toDp() }
        LazyColumn(Modifier.fillMaxSize().testTag("replay-round-list").scrollHint(state, u), state) {
            items(rows, key = { it.opening }) { row ->
                RoundEntry(row, row.first?.let { byDecision[it] }, u, height, jump, resultAt, differences)
            }
        }
    }
}

@Composable
private fun StatsToolbar(stats: ReviewStats, u: Dp, run: (() -> Unit)?, pause: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(u * 96), verticalAlignment = Alignment.CenterVertically) {
        ReportProgress(stats.done, stats.total, stats.running, u, Modifier.weight(1f), wholeGame = true)
        Spacer(Modifier.width(u * 20))
        val action = stats.analysisAction()
        if (action != null && run != null) {
            val running = stats.running
            InkButton(action, if (running) pause else run, Modifier.size(u * 220, u * 79)
                .testTag(if (running) "review-stats-pause" else "review-stats-run"),
                primary = !running, labelSize = u * 30)
        } else {
            Box(Modifier.size(u * 220, u * 79), contentAlignment = Alignment.Center) {
                ReviewText(if (run == null) "分析不可用" else "分析完成", u * 29,
                    if (run == null) muted else celadon)
            }
        }
    }
}

@Composable
internal fun ReviewRoundDirectory(
    replay: ReplayState?, review: Review?, catalog: PlaybackIndex?,
    onRunStats: (() -> Unit)?, onPauseStats: () -> Unit,
    close: () -> Unit, onSeek: (Int) -> Unit, onResultAt: ((Int) -> Unit)?
) {
    val decisions = replay?.decisions ?: review?.decisions.orEmpty()
    val positions = remember(decisions) { ReviewPositions(decisions) }
    val full = review?.stats ?: remember(positions) { positions.emptyStats() }
    val step = replay?.frame?.step ?: review?.current?.step ?: 0
    val current = decisions.binarySearchBy(step) { it.step }
    val rows = remember(catalog, replay?.frame, positions, current) {
        directoryHands(catalog, replay?.frame, decisions, positions, current)
    }
    val entries = remember(catalog, positions) {
        catalog?.bookmarks ?: positions.marks.map { PlaybackBookmark(decisions[it].step, decisions[it].board) }
    }
    var marks by rememberSaveable { mutableStateOf(false) }
    var detailStart by remember { mutableStateOf<Int?>(null) }
    var requested by remember(full) { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    val detail = full.hands.firstOrNull { it.start == detailStart }
    val list = rememberLazyListState((rows.indexOfFirst { it.active } - 1).coerceAtLeast(0))
    val bookmarks = rememberLazyListState((entries.indexOfLast { it.step <= step } - 1).coerceAtLeast(0))
    val run: (() -> Unit)? = onRunStats?.takeIf { decisions.isNotEmpty() }?.let { launch ->
        {
            requested = true
            paused = false
            launch()
        }
    }
    // The directory is an explicit request for a whole-game scan. A bookmark
    // lookup alone doesn't start it. Don't restart a paused or failed scan.
    LaunchedEffect(marks) {
        if (!marks && !paused && !full.complete && !full.running) run?.invoke()
    }
    // A quick close can arrive before the model publishes its running state.
    fun pause() {
        if (requested || full.running) onPauseStats()
        requested = false
    }
    fun leave() {
        pause()
        close()
    }
    val back: () -> Unit = { if (detail == null) leave() else detailStart = null }
    val jump: (Int) -> Unit = { target -> leave(); onSeek(target) }
    val openResult: ((Int) -> Unit)? = onResultAt?.let { show ->
        { target: Int -> leave(); show(target) }
    }
    val title = if (detail == null) "对局目录" else "分歧列表"
    val subtitle = if (detail == null) "全场 ${rows.size} 局" else positions.moments[detail.start].round
    val closeTag = when {
        detail != null -> "review-differences-back"
        replay != null -> "replay-directory-close"
        else -> "review-stats-close"
    }
    StudySheet(title, "谱", subtitle, "review-stats-panel", back, closeTag,
        if (detail == null) "返回回放与复盘" else "返回选局") { u ->
        Row(Modifier.fillMaxWidth().height(u * 95), verticalAlignment = Alignment.CenterVertically) {
            if (detail == null) {
                InkButton("选局", { marks = false }, Modifier.size(u * 135, u * 66)
                    .testTag("replay-rounds").semantics { selected = !marks },
                    primary = !marks, labelSize = u * 25,
                    feedback = if (marks) ButtonSound.Tap else ButtonSound.None)
                Spacer(Modifier.width(u * 10))
                InkButton("书签", { pause(); marks = true }, Modifier.size(u * 135, u * 66)
                    .testTag("replay-bookmarks").semantics { selected = marks },
                    primary = marks, labelSize = u * 25,
                    feedback = if (marks) ButtonSound.None else ButtonSound.Tap)
            } else {
                ReviewText("分歧 ${detail.differences.size} 手", u * 29, ivory,
                    Modifier.testTag("review-difference-total"))
            }
            Spacer(Modifier.weight(1f))
            if (!marks) {
                val summary = detail ?: full
                ReviewText("可比 ${summary.compared} 手", u * 25, muted,
                    Modifier.testTag("review-rate-denominator"))
                Spacer(Modifier.width(u * 26))
                ReviewRates(summary, u, if (detail == null) "review-stats" else "review-differences")
            }
        }
        if (marks) {
            PlaybackBookmarks(entries, decisions, step, replay != null, bookmarks, u, jump)
        } else {
            if (detail == null) {
                RoundList(rows, full, list, u, jump, openResult) { detailStart = it }
            } else {
                DirectoryDifferences(decisions, detail, current, u, if (u < .6.dp) 4 else 5) { index ->
                    jump(if (replay == null) index else decisions[index].step)
                }
            }
            StatsToolbar(full, u, run) { paused = true; pause() }
        }
    }
}
