package dev.riichi.table

import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToLong

private val gold = Color(0xffffcf83)
private val mint = Color(0xff86e5c3)
private val quiet = Color(0xffc2d4ca)
private val rule = Color(0x45ead8a6)
private val figures = FontFamily(Font(R.font.hud_score))

private fun percent(n: Int, d: Int) =
    if (d > 0) String.format(Locale.US, "%.1f%%", 100.0 * n / d) else "—"

private fun mean(sum: Long, count: Int) =
    if (count > 0) String.format(Locale.US, "%.2f", sum.toDouble() / count) else "—"

private val MatchStats.scopeText get() = "$games 场 · $hands 小局"

@Composable
internal fun StatisticsPanel(stats: MatchStats, onClose: () -> Unit) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val motion = LocalTableMotion.current
    val audio = LocalTableAudio.current
    var span by rememberSaveable { mutableIntStateOf(10) }
    var pageHeight by remember { mutableIntStateOf(0) }
    val atTotals by remember(scroll) {
        derivedStateOf { pageHeight > 0 && scroll.value > pageHeight * .54f }
    }
    fun jump(offset: Int) {
        if (scroll.value == offset) return
        audio?.button(ButtonSound.Page)
        scope.launch {
            if (motion) scroll.animateScrollTo(offset, tween(245))
            else scroll.scrollTo(offset)
        }
    }
    LibraryPage("统计数据", "计", onClose, "library-stats-close", "返回牌谱记录",
        Modifier.testTag("stats-panel"), tools = { u ->
            val message = when {
                !stats.error.isNullOrBlank() -> stats.error
                stats.loading && stats.games == 0 -> "读取统计中…"
                stats.loading -> "后台补算中 · ${stats.games - stats.analyzed - stats.unavailable} 场"
                stats.unavailable > 0 -> "${stats.unavailable} 场数据不全"
                else -> null
            }
            if (message != null) {
                val font = maxOf(11.dp, u * 20)
                BoxWithConstraints(Modifier.weight(5f).padding(end = u * 12)) {
                    val short = when {
                        stats.loading -> "补算中"
                        stats.error != null -> "读取失败"
                        else -> "数据不全"
                    }
                    Caption(if (maxWidth > font * 10) message else short, font, ReviewInk.brass,
                        Modifier.testTag(if (stats.loading) "stats-progress" else "stats-notice")
                            .semantics { contentDescription = message })
                }
            }
            StatsTools(u, atTotals, span, { jump(0) }) { next ->
                if (span != next) {
                    audio?.button(ButtonSound.Tap)
                    span = next
                }
            }
        }) { u ->
        val narrow = maxWidth < 500.dp
        val recent = maxOf(maxHeight, 246.dp)
        val all = maxOf(maxHeight, if (narrow) 510.dp else 258.dp)
        Column(Modifier.fillMaxSize().testTag("stats-scroll").verticalScroll(scroll)) {
            Column(Modifier.fillMaxWidth().height(recent).onSizeChanged { pageHeight = it.height }
                .testTag("stats-trends")) {
                StatsFrame(u, Modifier.fillMaxWidth().weight(1f)) {
                    Trends(stats, span, u)
                }
                JumpToTotals(stats.scopeText, u) { jump(pageHeight) }
            }
            StatsFrame(u, Modifier.fillMaxWidth().height(all).testTag("stats-lifetime")) {
                LifetimeTotals(stats, u, narrow)
            }
        }
    }
}

@Composable
private fun StatsTools(u: Dp, atTotals: Boolean, span: Int, top: () -> Unit, change: (Int) -> Unit) {
    val height = maxOf(48.dp, u * 64)
    val text = maxOf(12.dp, u * 24)
    val frame = Modifier.height(height).keySeat(u * .68f)
    if (atTotals) {
        val source = remember { MutableInteractionSource() }
        val down by source.collectIsPressedAsState()
        Row(Modifier.width(maxOf(118.dp, u * 200)).testTag("stats-top")
            .clickable(source, indication = null, role = Role.Button, onClick = top)
            .then(frame).walnutKey(down), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            Chevron(text, up = true)
            Spacer(Modifier.width(u * 9))
            Caption("近期走势", text, strong = true)
        }
    } else {
        Row(Modifier.width(maxOf(169.dp, u * 428)).then(frame).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(u * 5)) {
            for (n in listOf(5, 10, 50)) {
                val active = span == n
                val source = remember { MutableInteractionSource() }
                val down by source.collectIsPressedAsState()
                Box(Modifier.weight(1f).fillMaxHeight().testTag("stats-span-$n")
                    .selectable(active, interactionSource = source, indication = null, role = Role.Tab) { change(n) }
                    .walnutKey(down, active), contentAlignment = Alignment.Center) {
                    Caption("近 $n 局", text, if (active) paperInk else ReviewInk.ivory, strong = true)
                }
            }
        }
    }
}

@Composable
private fun Chevron(side: Dp, up: Boolean) {
    Canvas(Modifier.size(side)) {
        val s = size.width
        val y = if (up) .64f else .36f
        drawPath(Path().apply {
            moveTo(s * .2f, s * y)
            lineTo(s * .5f, s * (1f - y))
            lineTo(s * .8f, s * y)
        }, gold, style = Stroke(s * .09f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun JumpToTotals(amount: String, u: Dp, jump: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    Row(Modifier.fillMaxWidth().height(maxOf(48.dp, u * 56)).testTag("stats-all")
        .clickable(source, indication = null, role = Role.Button, onClick = jump).pressInk(down),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.size(u * 110, 1.dp).background(Brush.horizontalGradient(listOf(Color.Transparent, rule))))
        Spacer(Modifier.width(u * 25))
        Chevron(u * 26, up = false)
        Spacer(Modifier.width(u * 12))
        Caption("全部对局", maxOf(13.dp, u * 22), gold, strong = true)
        Spacer(Modifier.width(u * 16))
        Caption(amount, maxOf(11.dp, u * 19), quiet)
        Spacer(Modifier.width(u * 25))
        Spacer(Modifier.size(u * 110, 1.dp).background(Brush.horizontalGradient(listOf(rule, Color.Transparent))))
    }
}

@Composable
private fun StatsFrame(u: Dp, modifier: Modifier, body: @Composable ColumnScope.() -> Unit) {
    val rim = u * 16
    val felt = remember {
        Brush.linearGradient(listOf(Color(0xff23483d), Color(0xff183e34), Color(0xff103229)))
    }
    Column(modifier.walnutFrame(rim, u * 15).drawBehind {
        val edge = rim.toPx()
        val stud = edge * .55f
        for (x in listOf(stud, size.width - stud)) for (y in listOf(stud, size.height - stud)) {
            Timber.pin(drawContext.canvas.nativeCanvas, x, y, edge * .27f)
        }
        val field = Size(size.width - 2 * edge, size.height - 2 * edge)
        val corner = CornerRadius(edge * .4f)
        drawRoundRect(felt, Offset(edge, edge), field, corner)
        drawRoundRect(rule, Offset(edge, edge), field, corner, style = Stroke(maxOf(1f, edge * .07f)))
    }.padding(horizontal = u * 44, vertical = u * 26), content = body)
}

@Composable
private fun Ornament(u: Dp, height: Dp) {
    Canvas(Modifier.fillMaxWidth().height(height)) {
        val r = u.toPx() * 3.6f
        drawLine(rule, Offset(0f, center.y), Offset(center.x - r * 6, center.y), maxOf(1f, r * .3f))
        drawLine(rule, Offset(center.x + r * 6, center.y), Offset(size.width, center.y), maxOf(1f, r * .3f))
        for (i in -1..1) {
            val at = center + Offset(i * r * 3, 0f)
            val half = if (i == 0) r else r * .55f
            rotate(45f, at) {
                drawRect(gold.copy(alpha = if (i == 0) .72f else .47f), at - Offset(half, half),
                    Size(2 * half, 2 * half))
            }
        }
    }
}

private enum class StatIcon { Trophy, Agreement, Grid }

@Composable
private fun RowScope.StatTitle(icon: StatIcon, title: String, tint: Color, u: Dp) {
    val font = maxOf(15.dp, u * 30)
    Canvas(Modifier.size(font)) {
        val stroke = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.width / 24f, pivot = Offset.Zero) {
            when (icon) {
                StatIcon.Trophy -> drawPath(Path().apply {
                    moveTo(6f, 3f); lineTo(18f, 3f); lineTo(18f, 8f)
                    quadraticTo(18f, 15f, 12f, 15f); quadraticTo(6f, 15f, 6f, 8f); close()
                    moveTo(6f, 5f); lineTo(2f, 5f); quadraticTo(2f, 11f, 7f, 11f)
                    moveTo(18f, 5f); lineTo(22f, 5f); quadraticTo(22f, 11f, 17f, 11f)
                    moveTo(12f, 15f); lineTo(12f, 20f); moveTo(8f, 20f); lineTo(16f, 20f)
                }, tint, style = stroke)
                StatIcon.Agreement -> {
                    drawRoundRect(tint, Offset(9f, 5f), Size(12f, 16f), CornerRadius(2f), style = stroke)
                    drawPath(Path().apply {
                        moveTo(9f, 18f); lineTo(6f, 18f); lineTo(4f, 16f)
                        lineTo(4f, 4f); lineTo(6f, 2f); lineTo(14f, 2f)
                        moveTo(12f, 13f); lineTo(14f, 15f); lineTo(18f, 10f)
                    }, tint, style = stroke)
                }
                StatIcon.Grid -> {
                    drawRect(tint, Offset(3f, 4f), Size(18f, 16f), style = stroke)
                    drawLine(tint, Offset(3f, 12f), Offset(21f, 12f), 1.9f)
                    drawLine(tint, Offset(10f, 4f), Offset(10f, 20f), 1.9f)
                }
            }
        }
    }
    Spacer(Modifier.width(u * 10))
    Caption(title, font, strong = true)
    Spacer(Modifier.width(u * 15))
    Spacer(Modifier.weight(1f).height(1.dp)
        .background(Brush.horizontalGradient(listOf(rule, Color.Transparent))))
    Spacer(Modifier.width(u * 13))
}

private class RecentGames(points: List<StatsPoint>, span: Int) {
    private val games = points.takeLast(span)
    val ranks = games.map { it.place?.takeIf { n -> n in 1..4 }?.toDouble() }
    val rates = games.map {
        val hits = it.hits
        val choices = it.compared
        if (choices != null && choices > 0 && hits != null && hits in 0..choices)
            100.0 * hits / choices else null
    }
    private val known = ranks.filterNotNull()
    val rank = mean(known.sum().toLong(), known.size)
    // A long game carries more comparable decisions than a short one.
    private val compared = games.filterIndexed { i, _ -> rates[i] != null }
    val match = percent(compared.sumOf { it.hits ?: 0 }, compared.sumOf { it.compared ?: 0 })
    val noChoices = games.isNotEmpty() && games.all { it.compared == 0 }
}

@Composable
private fun ColumnScope.Trends(stats: MatchStats, span: Int, u: Dp) {
    val recent = remember(stats.points, span) { RecentGames(stats.points, span) }
    val count = recent.ranks.size
    // Ordinal numbers count eligible finished games, not journal ids (which include branches).
    val start = maxOf(1, stats.games - count + 1)
    var focus by remember(span, count, start) { mutableIntStateOf(count - 1) }
    val empty = stats.games == 0 && !stats.loading && stats.error == null
    for (rank in listOf(true, false)) {
        val accent = if (rank) gold else mint
        if (!rank) Ornament(u, u * 24)
        Row(Modifier.fillMaxWidth().height(maxOf(24.dp, u * 50)),
            verticalAlignment = Alignment.CenterVertically) {
            StatTitle(if (rank) StatIcon.Trophy else StatIcon.Agreement,
                if (rank) "最终位次" else "AI 匹配率", accent, u)
            Caption(if (rank) "平均位次" else "首选一致", maxOf(11.dp, u * 21), quiet)
            Spacer(Modifier.width(u * 10))
            Caption(if (rank) recent.rank else recent.match, maxOf(19.dp, u * 40), accent,
                Modifier.testTag(if (rank) "stats-average-rank" else "stats-average-match"), face = figures)
        }
        val series = if (rank) recent.ranks else recent.rates
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            StatsPlot(series, rank, start, focus, accent, u) { focus = it }
            if (series.none { it != null }) {
                val message = when {
                    empty && rank -> "暂无可统计的完赛对局"
                    empty -> "实战中用过提示或代打的对局不计入统计"
                    stats.loading -> if (rank) "正在读取位次…" else "AI 匹配率将在补算后显示"
                    rank -> "暂无可用位次"
                    recent.noChoices -> "暂无可比决策"
                    else -> "AI 匹配率暂不可用"
                }
                val tag = if (empty && rank) "stats-empty" else if (rank) "stats-no-rank" else "stats-no-match"
                Caption(message, maxOf(12.dp, u * 23), quiet, Modifier.testTag(tag)
                    .background(Color(0xff1d4036), RoundedCornerShape(u * 8))
                    .padding(horizontal = u * 16, vertical = u * 5))
            }
        }
    }
    StatsAxis(count, start, focus, u)
}

@Composable
private fun ColumnScope.LifetimeTotals(stats: MatchStats, u: Dp, narrow: Boolean) {
    val gap = if (narrow) u * 15 else u * 36
    Row(Modifier.fillMaxWidth().height(maxOf(32.dp, u * 64)), verticalAlignment = Alignment.CenterVertically) {
        StatTitle(StatIcon.Grid, "全部对局", gold, u)
        Caption(stats.scopeText, maxOf(12.dp, u * 24), ReviewInk.ivory, Modifier.testTag("stats-total"))
    }
    Spacer(Modifier.fillMaxWidth().height(1.dp).background(rule))
    Spacer(Modifier.height(u * 19))
    if (narrow) {
        MetricGroup(stats, true, u, Modifier.fillMaxWidth().weight(1f))
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(rule))
        Spacer(Modifier.height(gap))
        MetricGroup(stats, false, u, Modifier.fillMaxWidth().weight(1f))
    } else {
        Row(Modifier.fillMaxWidth().weight(1f)) {
            MetricGroup(stats, true, u, Modifier.weight(1f).fillMaxHeight().padding(end = gap))
            Spacer(Modifier.width(1.dp).fillMaxHeight().background(rule))
            MetricGroup(stats, false, u, Modifier.weight(1f).fillMaxHeight().padding(start = gap))
        }
    }
    Ornament(u, u * 32)
    val places = stats.places
    val rankSum = places.indices.sumOf { (it + 1L) * places[it] }
    val rank = mean(rankSum, stats.totalRanked)
    val topTwo = percent(places.take(2).sum(), stats.totalRanked)
    val payment = if (stats.wins > 0) String.format(Locale.US, "%,d",
        (stats.winPoints.toDouble() / stats.wins).roundToLong()) else "—"
    val match = percent(stats.hits, stats.compared)
    val rowHeight = maxOf(46.dp, u * 94)
    Row(Modifier.fillMaxWidth().height(rowHeight), verticalAlignment = Alignment.CenterVertically) {
        Overall("平均位次", rank, "rank", u, first = true)
        Overall("连对率", topTwo, "top-two", u)
        if (!narrow) {
            Overall("平均打点", payment, "points", u)
            Overall("AI 匹配率", match, "match", u)
        }
    }
    if (narrow) Row(Modifier.fillMaxWidth().height(rowHeight), verticalAlignment = Alignment.CenterVertically) {
        Overall("平均打点", payment, "points", u, first = true)
        Overall("AI 匹配率", match, "match", u)
    }
}

@Composable
private fun MetricGroup(stats: MatchStats, places: Boolean, u: Dp, modifier: Modifier) {
    val accent = if (places) gold else mint
    val basis = when {
        places && stats.totalRanked != stats.games -> "按有效位次 ${stats.totalRanked} 场"
        places -> "按完赛场数"
        stats.processed < stats.games -> "按已统计的 ${stats.hands} 小局"
        else -> "按小局数"
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().height(maxOf(22.dp, u * 39)), verticalAlignment = Alignment.CenterVertically) {
            Caption(if (places) "位次分布" else "对局表现", maxOf(14.dp, u * 26), accent, strong = true)
            Spacer(Modifier.weight(1f))
            Caption(basis, maxOf(11.dp, u * 19), quiet)
        }
        if (places) {
            for (i in 1..4) Frequency("第 $i 位", stats.places.getOrNull(i - 1) ?: 0,
                stats.totalRanked, "场", "place-$i", accent, u)
        } else {
            Frequency("立直率", stats.riichi, stats.hands, "局", "riichi", accent, u)
            Frequency("和牌率", stats.wins, stats.hands, "局", "win", accent, u)
            Frequency("放铳率", stats.dealtIn, stats.hands, "局", "deal-in", accent, u)
            Frequency("副露率", stats.open, stats.hands, "局", "call", accent, u)
        }
    }
}

@Composable
private fun ColumnScope.Frequency(
    title: String, count: Int, total: Int, unit: String, tag: String, accent: Color, u: Dp
) {
    val label = percent(count, total)
    val ratio = if (total > 0) (count.toFloat() / total).coerceIn(0f, 1f) else 0f
    Row(Modifier.fillMaxWidth().weight(1f).testTag("stats-$tag").semantics(mergeDescendants = true) {
        contentDescription = "$title，$count $unit，$label"
    }, verticalAlignment = Alignment.CenterVertically) {
        Caption(title, maxOf(12.dp, u * 24), modifier = Modifier.width(maxOf(48.dp, u * 98)))
        Canvas(Modifier.weight(1f).height(maxOf(5.dp, u * 11))) {
            val radius = CornerRadius(size.height * .28f)
            drawRoundRect(Color(0xb9092620), cornerRadius = radius)
            if (ratio > 0) drawRoundRect(accent, size = Size(size.width * ratio, size.height), cornerRadius = radius)
        }
        Box(Modifier.width(maxOf(51.dp, u * 97)), contentAlignment = Alignment.CenterEnd) {
            Caption("$count $unit", maxOf(11.dp, u * 20), quiet)
        }
        Box(Modifier.width(maxOf(59.dp, u * 114)), contentAlignment = Alignment.CenterEnd) {
            Caption(label, maxOf(16.dp, u * 32), if (accent == gold) Color(0xffffe8ae) else Color(0xffaff2d4),
                face = figures)
        }
    }
}

@Composable
private fun RowScope.Overall(title: String, value: String, tag: String, u: Dp, first: Boolean = false) {
    if (!first) Spacer(Modifier.width(1.dp).fillMaxHeight(.78f).background(rule))
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Caption(title, maxOf(12.dp, u * 21), quiet)
        Spacer(Modifier.height(u * 4))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Caption(value, maxOf(18.dp, u * 39), ReviewInk.ivory,
                Modifier.testTag("stats-lifetime-$tag"), face = figures)
            if (tag == "points" && value != "—") Caption(" 点", maxOf(11.dp, u * 19))
        }
    }
}
