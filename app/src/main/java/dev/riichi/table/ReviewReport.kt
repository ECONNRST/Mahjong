package dev.riichi.table

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.riichi.table.ReviewInk.brass
import dev.riichi.table.ReviewInk.celadon
import dev.riichi.table.ReviewInk.ivory
import dev.riichi.table.ReviewInk.muted

private enum class Comparison(val caption: String, val color: Color) {
    Same("一致", celadon), Different("分歧", brass),
    Single("单一候选", muted), Pending("待分析", muted), Unavailable("未能判断", ReviewInk.vermilion)
}

private fun ReportRow.comparison() = when (result) {
    Agreement.First -> Comparison.Same
    Agreement.Second, Agreement.Other -> Comparison.Different
    Agreement.Single -> Comparison.Single
    Agreement.Failed -> Comparison.Unavailable
    null -> Comparison.Pending
}

@Composable
internal fun ReviewRates(stats: ChoiceStats, u: Dp, tag: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ReviewText("首选", u * 27, muted)
        ReviewText(rateLabel(stats.firstRate), u * 33, celadon,
            Modifier.padding(start = u * 12).width(u * 108).testTag("$tag-first")
                .semantics { stateDescription = "首选符合率" })
        ReviewText("次选", u * 27, muted)
        ReviewText(rateLabel(stats.secondRate), u * 33, brass,
            Modifier.padding(start = u * 12).width(u * 108).testTag("$tag-second")
                .semantics { stateDescription = "次选符合率，仅计 Miai 排名第二的动作" })
        ReviewText("前二", u * 27, muted)
        ReviewText(rateLabel(stats.topTwoRate), u * 33, ivory,
            Modifier.padding(start = u * 12).width(u * 104).testTag("$tag-top-two")
                .semantics { stateDescription = "前二符合率，包含首选和次选" })
    }
}

@Composable
private fun ReportTab(label: String, active: Boolean, tag: String, u: Dp, choose: () -> Unit) {
    val tint = if (active) brass else muted
    val shape = RoundedCornerShape(u * 7)
    Box(Modifier.size(u * 163, u * 66).testTag(tag)
        .background(tint.copy(alpha = if (active) .15f else .04f), shape)
        .border(u * 2, tint.copy(alpha = if (active) .84f else .23f), shape)
        .selectable(active, role = Role.Tab,
            onClick = uiClick(if (active) ButtonSound.None else ButtonSound.Tap, choose)), contentAlignment = Alignment.Center) {
        ReviewText(label, u * 26, tint)
    }
}

@Composable
internal fun ReportProgress(done: Int, total: Int, running: Boolean, u: Dp,
                            modifier: Modifier, wholeGame: Boolean = false) {
    val fraction = if (total == 0) 0f else done.toFloat() / total
    val tag = if (wholeGame) "review-stats-progress" else "report-progress"
    val label = when {
        wholeGame && running -> "全场分析中"
        wholeGame -> "全场进度"
        running -> "分析中"
        else -> "分析进度"
    }
    Row(modifier.height(u * 84).readout().padding(horizontal = u * 24)
        .testTag(tag).semantics(mergeDescendants = true) {
            progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
        }, verticalAlignment = Alignment.CenterVertically) {
        ReviewText(label, u * 28, muted, Modifier.width(u * (if (wholeGame) 177 else 146)))
        Box(Modifier.weight(1f).height(u * 13).background(Color(0xff345146), RoundedCornerShape(50))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(celadon, RoundedCornerShape(50)))
        }
        Spacer(Modifier.width(u * 28))
        ReviewText("$done / $total", u * 31, ivory)
    }
}

@Composable
private fun ReportHead(u: Dp) {
    Row(Modifier.fillMaxWidth().height(u * 58).padding(start = u * 22, end = u * 26),
        verticalAlignment = Alignment.CenterVertically) {
        ReviewText("手次", u * 25, muted, Modifier.width(u * 179))
        ReviewText("巡数", u * 25, muted, Modifier.width(u * 128))
        ReviewText("局面", u * 25, muted, Modifier.width(u * 211))
        ReviewText("决策", u * 25, muted, Modifier.width(u * 182))
        ReviewText("与 Miai 首选", u * 25, muted, Modifier.weight(1f))
    }
}

@Composable
private fun ReportEntry(row: ReportRow, current: Boolean, directory: Boolean, atlas: ImageBitmap,
                        u: Dp, height: Dp, jump: (Int) -> Unit) {
    val index = row.index
    val point = row.moment
    val font = u * 25
    val button = height * .82f
    Row(Modifier.fillMaxWidth().height(height).semantics { selected = current }
        .drawBehind {
            if (current) {
                drawRect(Color(0xff265345))
                drawRect(brass, size = Size((u * 5).toPx(), size.height))
            }
            drawLine(Color(0xff2a463b), Offset.Zero, Offset(size.width, 0f), (u * 1).toPx())
        }.padding(start = u * 22, end = u * 26), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(u * 179), verticalAlignment = Alignment.CenterVertically) {
            ReviewText("第 ${row.number} 手", font, if (current) brass else ivory)
            if (current) ReviewText("当前", u * 23, brass, Modifier.padding(start = u * 10))
        }
        if (point == null) {
            // The same turn repeating would reveal a riichi declaration.
            ReviewText("—", font, muted, Modifier.width(u * 128))
            ReviewText("后续选择", font, muted, Modifier.width(u * 211).testTag("report-hidden-$index"), strong = false)
            ReviewText("—", font, muted, Modifier.width(u * 182), strong = false)
        } else {
            ReviewText("第 ${point.turn} 巡", font, ivory, Modifier.width(u * 128))
            Row(Modifier.width(u * 211), verticalAlignment = Alignment.CenterVertically) {
                ReviewText(point.context, font, ivory, strong = false)
                point.tile?.let { FaceImage(atlas, it, u * 49, Modifier.padding(start = u * 12)) }
            }
            ReviewText(point.kind, font, ivory, Modifier.width(u * 182), strong = false)
        }
        val result = row.comparison()
        ReviewText(result.caption, font, result.color, Modifier.weight(1f))
        val tag = if (directory) "review-difference-$index" else "report-jump-$index"
        InkButton("定位", { jump(index) }, Modifier.size(u * 148, button)
            .testTag(tag).semantics { contentDescription = "定位至本局第 ${row.number} 手" },
            labelSize = font)
    }
}

@Composable
private fun ReportList(rows: List<ReportRow>, current: Int, state: LazyListState, empty: String,
                       u: Dp, modifier: Modifier, directory: Boolean = false,
                       visible: Int = if (u < .6.dp) 4 else 5, jump: (Int) -> Unit) {
    val resources = LocalContext.current.resources
    val atlas = remember(resources) { tileFaces(resources).asImageBitmap() }
    BoxWithConstraints(modifier.background(Color(0xff0d211a))) {
        // Show whole rows at rest, including on short phones.
        val count = studyRows(u, visible)
        val height = with(LocalDensity.current) { (constraints.maxHeight / count).toDp() }
        val tag = if (directory) "review-differences-list" else "report-list"
        LazyColumn(Modifier.fillMaxSize().testTag(tag).scrollHint(state, u), state = state) {
            if (rows.isEmpty()) item {
                Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                    ReviewText(empty, u * 31, muted)
                }
            }
            items(rows, key = { it.index }) {
                ReportEntry(it, it.index == current, directory, atlas, u, height, jump)
            }
        }
    }
}

@Composable
internal fun ColumnScope.DirectoryDifferences(decisions: List<Decision>, hand: HandStats,
                                              current: Int, u: Dp, visible: Int, jump: (Int) -> Unit) {
    val moments = remember(decisions, hand.start, hand.end) {
        reportMoments(decisions, hand.start..hand.end)
    }
    val rows = hand.reportRows(moments).filter { it.result?.different == true }
    ReportHead(u)
    ReportList(rows, current, rememberLazyListState(), "暂无分歧", u,
        Modifier.fillMaxWidth().weight(1f), directory = true, visible = visible, jump = jump)
}

@Composable
internal fun ReviewReportPanel(review: Review, report: HandReport, close: () -> Unit,
                               jump: (Int) -> Unit, retry: () -> Unit) {
    val start = report.start.coerceAtLeast(0)
    val end = minOf(report.end, review.decisions.lastIndex)
    val moments = remember(review.decisions, start, end) {
        reportMoments(review.decisions, start..end)
    }
    val stats = remember(review.decisions, start, end, report.answers) {
        handStats(review.decisions, start, end, report.answers)
    }
    val rows = stats.reportRows(moments)
    val differences = rows.filter { it.result?.different == true }
    val failed = stats.failed
    key(review.game, start, end) {
        var onlyDifferences by rememberSaveable { mutableStateOf(false) }
        val allState = rememberLazyListState((review.index - start - 2).coerceAtLeast(0))
        val differentState = rememberLazyListState()
        StudySheet("本局分析", "析", moments.firstOrNull()?.round.orEmpty(), "report-panel", close,
            "report-close", "返回回放与复盘") { u ->
            Row(Modifier.fillMaxWidth().height(u * 95), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(u * 12)) {
                    ReportTab("全部  ${rows.size}", !onlyDifferences, "report-all", u) { onlyDifferences = false }
                    ReportTab("分歧  ${differences.size}", onlyDifferences, "report-different", u) { onlyDifferences = true }
                }
                Spacer(Modifier.weight(1f))
                ReviewText("可比 ${stats.compared} 手", u * 25, muted)
                Spacer(Modifier.width(u * 30))
                ReviewRates(stats, u, "report")
            }
            ReportHead(u)
            val empty = when {
                rows.isEmpty() -> "本局没有可分析的选择"
                report.running -> "分析中，暂无分歧"
                failed == rows.size -> "分析失败，请重试"
                stats.compared == 0 -> "暂无可比选择"
                else -> "${stats.compared} 手均与首选一致"
            }
            ReportList(if (onlyDifferences) differences else rows, review.index,
                if (onlyDifferences) differentState else allState, empty, u,
                Modifier.fillMaxWidth().weight(1f), jump = jump)
            Row(Modifier.fillMaxWidth().height(u * 96), verticalAlignment = Alignment.CenterVertically) {
                ReviewText("分歧表示实战与 Miai 首选不同。", u * 22, muted, strong = false)
                Spacer(Modifier.width(u * 24))
                ReportProgress(stats.done, rows.size, report.running, u, Modifier.weight(1f))
                if (failed > 0) {
                    Spacer(Modifier.width(u * 16))
                    ReviewText("$failed 手未能判断", u * 23, ReviewInk.vermilion)
                    if (!report.running) {
                        Spacer(Modifier.width(u * 16))
                        InkButton("重试", retry, Modifier.size(u * 138, u * 70).testTag("report-retry"),
                            labelSize = u * 27)
                    }
                }
            }
        }
    }
}
