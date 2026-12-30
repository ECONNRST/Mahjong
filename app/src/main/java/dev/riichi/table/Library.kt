package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.io.Serializable
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val jadeInk = Color(0xff1b594b)
private val paperRule = Color(0x435f4a33)
private val paper = Brush.horizontalGradient(
    listOf(Color(0xffe5d6b6), Color(0xfffaf2df), Color(0xfff3e9d1)))

private enum class LibraryFilter(val title: String, val tag: String) {
    All("全部", "all"), Paused("已暂停", "paused"), Marked("有书签", "marked"), Branches("分支", "branches"),
}

private enum class LibraryAction(val heading: String, val weight: Float) {
    Compare("分支", .85f), Study("回顾", 1.55f), Resume("进度", 1.06f),
}

private data class LibraryJump(
    val branch: Long, val source: Long, val filter: LibraryFilter, val index: Int, val offset: Int
) : Serializable

private fun recordName(id: Long) = if (id == EXAMPLE_ID) "示例牌谱" else "牌谱 ${recordLabel(id)}"

internal data class LibraryStanding(val seat: Int, val name: String, val score: Int?, val rank: Int?)

internal fun LogEntry.standings(): List<LibraryStanding> {
    val opponent = if (simple) "向听 AI" else "Miai"
    // Older journals may only contain our score. Partial rows stay in seat order:
    // known scores alone cannot establish a place against the missing players.
    val points = List(4) { seat -> scores.getOrNull(seat) ?: score.takeIf { seat == 0 } }
    val complete = points.none { it == null }
    val seats = if (complete) points.indices.sortedWith(
        compareByDescending<Int> { points[it] }.thenBy { startingSeat(it, originSeat) }
    ) else points.indices.toList()
    return seats.mapIndexed { index, seat ->
        LibraryStanding(seat, seatName(seat, opponent, humanSeats, originSeat), points[seat],
            if (complete) index + 1 else null)
    }
}

internal enum class LibraryRoute { Timeline, Decisions, Unavailable }

internal fun LogEntry.libraryRoute() = when {
    compatible && step > 0 -> LibraryRoute.Timeline
    count > 0 -> LibraryRoute.Decisions
    else -> LibraryRoute.Unavailable
}

internal fun LogEntry.libraryRound(): String {
    val round = "东南西北".getOrNull(wind ?: -1)
    val hand = "一二三四".getOrNull((kyoku ?: 0) - 1)
    val match = if (south) "四人南" else "四人东"
    return if (round != null && hand != null) "$match · $round${hand}局" else match
}

// Keep the header in the viewport. The ledger, comparison and statistics may
// have different widths, but neither the return key nor the title follows them.
@Composable
internal fun LibraryPage(
    title: String, seal: String, onBack: () -> Unit, backTag: String, backLabel: String,
    modifier: Modifier = Modifier,
    tools: @Composable RowScope.(Dp) -> Unit = {},
    content: @Composable BoxWithConstraintsScope.(Dp) -> Unit
) {
    Box(modifier.fillMaxSize().semantics { paneTitle = title }
        .background(Brush.verticalGradient(listOf(Color(0xff203f35), ReviewInk.lacquer, Color(0xff0b1b17))))
        .pointerInput(Unit) { detectTapGestures { } }) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
            val u = minOf(maxWidth / 1280, maxHeight / 800)
            val backHeight = maxOf(u * 64, 48.dp)
            // Boost small labels on phones, but still leave room for two full
            // records on a 640 × 360 viewport below the fixed header and tabs.
            val unit = maxOf(u, minOf(.68.dp, maxWidth / 1040, maxHeight / 620))
            Column(Modifier.fillMaxSize().padding(horizontal = u * 24),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().height(backHeight + u * 32)
                    .padding(end = backHeight * 2 + u * 18), verticalAlignment = Alignment.CenterVertically) {
                    MenuSeal(seal, unit * 48)
                    Spacer(Modifier.width(unit * 14))
                    Caption(title, unit * 36, strong = true, face = FontFamily.Serif)
                    Spacer(Modifier.weight(1f))
                    tools(unit)
                }
                BoxWithConstraints(Modifier.widthIn(max = unit * 1480).fillMaxWidth().weight(1f)
                    .padding(bottom = u * 20).panelArrival(panelProgress(title, 155), u * 12)) {
                    content(unit)
                }
            }
        }
        TableBack(onBack, backTag, backLabel)
    }
}

@Composable
internal fun LibraryPanel(
    entries: List<LogEntry>, onOpen: (Long) -> Unit, onClose: () -> Unit,
    statisticsSource: StateFlow<MatchStats>,
    currentId: Long = 0L, onReplay: (Long) -> Unit = {}, onResume: (Long) -> Unit = {},
    onCompare: (Long) -> Unit = {}, onExample: () -> Unit = {},
    backLabel: String = "返回对局", loadScores: suspend (LogEntry) -> LogEntry = { it }
) {
    // The journal orders by last activation. Creation time alone would bury a resumed match.
    val groups = remember(entries, currentId) {
        mapOf(
            LibraryFilter.All to entries,
            LibraryFilter.Paused to entries.filter { it.compatible && !it.done && it.id != currentId },
            LibraryFilter.Marked to entries.filter { it.marks > 0 },
            LibraryFilter.Branches to entries.filter { it.parentId != null },
        )
    }
    val children = remember(entries) { entries.mapNotNull { it.parentId }.groupingBy { it }.eachCount() }
    val positions = remember(entries) { entries.withIndex().associate { it.value.id to it.index } }
    val date = remember { SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.CHINA) }
    val points = remember { NumberFormat.getIntegerInstance(Locale.US) }
    val repaired = remember(entries) { mutableStateMapOf<Long, LogEntry>() }
    var filter by rememberSaveable { mutableStateOf(LibraryFilter.All) }
    val visible = groups.getValue(filter)
    val scroll = rememberLazyListState()
    var path by rememberSaveable { mutableStateOf(emptyList<LibraryJump>()) }
    val jump = path.lastOrNull()
    var statistics by rememberSaveable { mutableStateOf(false) }
    val navigateBack: () -> Unit = {
        val anchor = path.lastOrNull()
        when {
            statistics -> statistics = false
            anchor != null -> {
                path = path.dropLast(1)
                filter = anchor.filter
                scroll.requestScrollToItem(anchor.index, anchor.offset)
            }
            else -> onClose()
        }
    }
    BackHandler(enabled = statistics || jump != null, onBack = uiClick(ButtonSound.Back, navigateBack))
    if (statistics) {
        val stats by statisticsSource.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
        StatisticsPanel(stats, navigateBack)
        return
    }

    val exampleInBody = filter == LibraryFilter.All && visible.isEmpty()
    val destination = jump?.let { "回到分支 ${recordLabel(it.branch)}" } ?: backLabel
    LibraryPage("牌谱记录", "谱", navigateBack, "library-close", destination, tools = { u ->
        if (jump != null) {
            Caption(destination, u * 22, ReviewInk.brass, Modifier.padding(end = u * 16))
        }
        if (!exampleInBody) {
            InkButton("示例复盘", onExample, Modifier.width(u * 150).height(maxOf(48.dp, u * 62))
                .testTag("library-example"), labelSize = u * 24, feedback = ButtonSound.Page)
            Spacer(Modifier.width(u * 10))
        }
        InkButton("统计数据", { statistics = true },
            Modifier.width(u * 150).height(maxOf(48.dp, u * 62)).testTag("library-stats"),
            labelSize = u * 24, feedback = ButtonSound.Page)
    }) { u ->
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(maxOf(48.dp, u * 68) + u * 18).selectableGroup().keySeat(u),
                horizontalArrangement = Arrangement.spacedBy(u * 8)) {
                for (tab in LibraryFilter.entries) {
                    LibraryTab(u, tab, groups.getValue(tab).size, filter == tab) {
                        path = emptyList()
                        filter = tab
                        scroll.requestScrollToItem(0)
                    }
                }
            }
            Spacer(Modifier.height(u * 13))
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).walnutFrame(u * 11, u * 9, miter = true)
                .padding(u * 13).background(paper)) {
                if (visible.isEmpty()) {
                    EmptyLibrary(minOf(u, maxHeight / 360), filter, onExample)
                    return@BoxWithConstraints
                }
                val stacked = maxWidth < u * 1160
                val head = if (stacked || maxHeight < u * 425) 0.dp else u * 52
                val body = maxHeight - head
                // The upper strip is the source link on small screens. Both score rows
                // must fit below its 48 dp hit area, even if only one entry is visible.
                val rowMin = if (stacked) maxOf(48.dp, u * 50) + u * 90 else u * 129
                val pageSize = (body / rowMin).toInt().coerceIn(1, 5)
                val height = maxOf(rowMin, body / pageSize)
                Column(Modifier.fillMaxSize()) {
                    if (head > 0.dp) LogHead(u, head)
                    LazyColumn(Modifier.fillMaxSize().testTag("library-list")
                        .libraryScrollbar(u, scroll, visible.size, pageSize), state = scroll) {
                        items(visible, key = { it.id }) { original ->
                            val game = repaired[original.id] ?: original
                            if (original.scoresPending && original.id !in repaired) {
                                LaunchedEffect(original) {
                                    // Let a fast fling skip offscreen records.
                                    delay(140)
                                    repaired[original.id] = loadScores(original)
                                }
                            }
                            val created = remember(game.id, game.created) {
                                if (game.id == EXAMPLE_ID) "内置示例" else date.format(Date(game.created))
                            }
                            val parent = game.parentId
                            val target = parent?.let { positions[it] }
                            // A provenance link only navigates the list. The active save never changes.
                            val locate: (() -> Unit)? = if (parent == null || target == null) null else ({
                                val previous = if (jump?.source == game.id) path else emptyList()
                                path = previous + LibraryJump(game.id, parent, filter,
                                    scroll.firstVisibleItemIndex, scroll.firstVisibleItemScrollOffset)
                                filter = LibraryFilter.All
                                scroll.requestScrollToItem(target)
                            })
                            val hint = if (parent == null) null else game.compareHint(target?.let { entries[it] })
                            val route = game.libraryRoute()
                            LogRow(u, height, stacked, game, game.id == currentId, created, points,
                                children[game.id] ?: 0, jump?.source == game.id, locate, hint, route,
                                { onCompare(game.id) }, {
                                    when (route) {
                                        LibraryRoute.Timeline -> onReplay(game.id)
                                        LibraryRoute.Decisions -> onOpen(game.id)
                                        LibraryRoute.Unavailable -> Unit
                                    }
                                }, { onResume(game.id) })
                        }
                    }
                }
            }
        }
    }
}

// A branch inherits earlier decisions, so count > 0 does not mean the player
// has chosen at the fork. Never expose the original play while that choice is pending.
private fun LogEntry.compareHint(source: LogEntry?): String? = when {
    source == null -> "找不到原局，无法对照"
    !compatible || !source.compatible -> "牌谱版本不支持对照"
    forkStep == null -> "缺少接手位置，无法对照"
    step <= forkStep -> "先在接手处做出选择，才能对照"
    else -> null
}

@Composable
private fun RowScope.LibraryTab(u: Dp, tab: LibraryFilter, count: Int, selected: Boolean, action: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    Row(Modifier.weight(1f).fillMaxHeight().testTag("library-${tab.tag}")
        .selectable(selected, interactionSource = source, indication = null, role = Role.Tab,
            onClick = uiClick(if (selected) ButtonSound.None else ButtonSound.Tap, action))
        .walnutKey(down, primary = selected), horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically) {
        Caption(tab.title, u * 29, if (selected) paperInk else Color(0xfffff3da), strong = selected)
        Spacer(Modifier.width(u * 13))
        Caption(count.toString(), u * 26, if (selected) paperMuted else Color(0xffedc38f))
    }
}

@Composable
private fun EmptyLibrary(u: Dp, filter: LibraryFilter, onExample: () -> Unit) {
    val (title, hint) = when (filter) {
        LibraryFilter.All -> "暂无牌谱" to "首次选择或添加书签后自动保存。"
        LibraryFilter.Paused -> "没有暂停的对局" to null
        LibraryFilter.Marked -> "暂无书签" to "选牌时点右上角的书签。"
        LibraryFilter.Branches -> "暂无分支" to "在「回放与复盘」中选「从这里续打」，即可另存分支。"
    }
    val icon = when (filter) {
        LibraryFilter.Marked -> MenuGlyph.Mark
        LibraryFilter.Branches -> MenuGlyph.Fork
        else -> MenuGlyph.Book
    }
    Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
        Glyph(icon, u * 67, cinnabar)
        Spacer(Modifier.height(u * 20))
        Caption(title, u * 37, paperInk, strong = true)
        if (hint != null) {
            Spacer(Modifier.height(u * 12))
            Caption(hint, u * 27, paperMuted)
        }
        if (filter == LibraryFilter.All) {
            Spacer(Modifier.height(u * 28))
            Box(Modifier.size(u * 364, u * 120).keySeat(u)) {
                InkButton("示例复盘", onExample, Modifier.fillMaxSize().testTag("library-example"),
                    labelSize = u * 33, feedback = ButtonSound.Page)
            }
        }
    }
}

private fun Modifier.libraryScrollbar(u: Dp, scroll: LazyListState, count: Int, page: Int): Modifier {
    if (count <= page) return this
    return drawWithContent {
        drawContent()
        val row = size.height / page
        if (row <= 0f) return@drawWithContent
        val offset = scroll.firstVisibleItemIndex + scroll.firstVisibleItemScrollOffset / row
        val inset = u.toPx() * 7
        val x = size.width - inset
        val track = size.height - 2 * inset
        val h = maxOf(u.toPx() * 34, track * page / count)
        val y = inset + (track - h) * (offset / (count - page)).coerceIn(0f, 1f)
        drawLine(Color(0x905d422d), Offset(x, y), Offset(x, y + h), u.toPx() * 5, StrokeCap.Round)
    }
}

@Composable
private fun LogHead(u: Dp, height: Dp) {
    Row(Modifier.fillMaxWidth().height(height).drawBehind {
        drawLine(Color(0x906b512f), Offset(0f, size.height), Offset(size.width, size.height), u.toPx() * 2)
    }.padding(horizontal = u * 16), verticalAlignment = Alignment.CenterVertically) {
        Caption("对局", u * 21, paperMuted, Modifier.weight(17f), strong = true)
        Caption("局次", u * 21, paperMuted, Modifier.weight(14f), strong = true)
        Caption("四家排名与点数", u * 21, paperMuted, Modifier.weight(40f).padding(start = u * 6), strong = true)
        Row(Modifier.weight(29f), horizontalArrangement = Arrangement.spacedBy(u * 8)) {
            for (column in LibraryAction.entries) {
                Box(Modifier.weight(column.weight), contentAlignment = Alignment.Center) {
                    Caption(column.heading, u * 21, paperMuted, strong = true)
                }
            }
        }
    }
}

@Composable
private fun LogRow(
    u: Dp, height: Dp, stacked: Boolean, game: LogEntry, current: Boolean, created: String,
    points: NumberFormat, branches: Int, located: Boolean, locate: (() -> Unit)?,
    compareHint: String?, route: LibraryRoute, compare: () -> Unit, study: () -> Unit, resume: () -> Unit
) {
    Column(Modifier.fillMaxWidth().height(height).testTag("library-entry-${game.id}")
        .drawBehind {
            val p = u.toPx()
            if (current) {
                drawRect(Color(0x181c6954))
                drawRect(jadeInk, size = Size(6 * p, size.height))
            }
            drawLine(paperRule, Offset(0f, size.height), Offset(size.width, size.height), 2 * p)
            if (located) {
                drawRect(Color(0x1ec97f23))
                drawRect(Color(0xffa86628), Offset(2 * p, 2 * p),
                    Size(size.width - 4 * p, size.height - 4 * p), style = Stroke(3 * p))
            }
        }.padding(horizontal = u * 16)) {
        val source = remember { MutableInteractionSource() }
        val down by source.collectIsPressedAsState()
        val parent = game.parentId
        val link = if (locate == null || parent == null) Modifier else Modifier.testTag("library-origin-${game.id}")
            .clickable(interactionSource = source, indication = null, role = Role.Button,
                onClickLabel = "定位到来源${recordName(parent)}", onClick = uiClick(ButtonSound.Page, locate))
            .background(if (down) Color(0x181c6954) else Color.Transparent)
        @Composable fun Hint() {
            if (compareHint != null) Caption(compareHint, u * 19, paperMuted,
                Modifier.padding(bottom = u * 6).testTag("library-compare-hint-${game.id}"))
        }
        if (stacked) {
            // Keep the disabled comparison explanation clear of the active controls.
            Column(Modifier.fillMaxWidth().height(maxOf(48.dp, u * 50)).then(link),
                verticalArrangement = Arrangement.Center) {
                LogDetails(u, game, current, created, branches, true, locate != null, Modifier.fillMaxWidth())
                Hint()
            }
        }
        Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (!stacked) {
                LogDetails(u, game, current, created, branches, false, locate != null,
                    Modifier.weight(31f).fillMaxHeight().then(link))
            }
            Standings(game, points, u, Modifier.weight(40f).padding(end = u * 12))
            Column(Modifier.weight(29f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(u * 8),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (game.parentId != null) {
                        LogAction(u, game.id, LibraryAction.Compare, "对照", "compare", compareHint == null, click = compare)
                    } else Spacer(Modifier.weight(LibraryAction.Compare.weight))
                    val legacy = route == LibraryRoute.Decisions
                    LogAction(u, game.id, LibraryAction.Study, if (legacy) "复盘" else "回放与复盘",
                        if (legacy) "review" else "replay", route != LibraryRoute.Unavailable, click = study)
                    LogAction(u, game.id, LibraryAction.Resume, if (game.done) "看结果" else "继续",
                        "resume", game.compatible, primary = current, click = resume)
                }
                if (!stacked) Hint()
            }
        }
    }
}

@Composable
private fun Standings(game: LogEntry, points: NumberFormat, u: Dp, modifier: Modifier) {
    val seats = remember(game) { game.standings() }
    Column(modifier.testTag("library-standings-${game.id}"), verticalArrangement = Arrangement.spacedBy(u * 5)) {
        for (line in 0..1) {
            Row(Modifier.fillMaxWidth().height(u * 42), horizontalArrangement = Arrangement.spacedBy(u * 8)) {
                for (column in 0..1) {
                    val player = seats[line * 2 + column]
                    val self = player.seat == 0
                    val value = remember(player.score) { player.score?.let { points.format(it) } }
                    val rank = player.rank?.toString() ?: "—"
                    val nameColor = if (self) jadeInk else paperInk
                    val tag = "library-standing-${game.id}-${player.seat}"
                    Row(Modifier.weight(1f).fillMaxHeight().testTag(tag).semantics(mergeDescendants = true) {
                        val place = if (player.rank != null) "第${rank}名" else "名次未知"
                        val score = if (value != null) "$value 点" else "点数未记录"
                        contentDescription = "$place，${player.name}，$score"
                    }.background(if (self) Color(0x241b594b) else Color.Transparent, RoundedCornerShape(u * 5))
                        .padding(horizontal = u * 5), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(u * 27).background(if (self) jadeInk else Color(0x195f4a33),
                            RoundedCornerShape(u * 4)), contentAlignment = Alignment.Center) {
                            Caption(rank, u * 19, if (self) ReviewInk.ivory else paperMuted, strong = true)
                        }
                        Spacer(Modifier.width(u * 6))
                        // Leave the score columns intact. The longer fallback
                        // model name remains in the row's spoken description.
                        val label = if (game.simple) seatName(player.seat, "向听", game.humanSeats, game.originSeat)
                            else player.name
                        Caption(label, u * 20, nameColor, Modifier.weight(1f), strong = self)
                        val digits = maxOf(6, value?.length ?: 1)
                        Caption(value ?: "—", u * 144 / digits, if (value == null) paperMuted else nameColor,
                            strong = self, face = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

@Composable
private fun LogDetails(
    u: Dp, game: LogEntry, current: Boolean, created: String, branches: Int, stacked: Boolean,
    linked: Boolean, modifier: Modifier
) {
    val status = when {
        !game.compatible -> if (game.count > 0) "仅复盘" else "旧版本"
        game.done -> "已终局"
        current -> "当前"
        else -> "已暂停"
    }
    val origin = game.parentId
    val location = game.libraryRound()
    val at = if (game.step > 0) "第${game.step}步" else "开局"
    val progress = game.honba?.let { "${it}本场 · $at" } ?: at
    val title = when {
        game.id == EXAMPLE_ID -> recordName(game.id)
        origin == null -> "原局 ${recordLabel(game.id)}"
        else -> "分支 ${recordLabel(game.id)}"
    }
    val history = if (origin != null) {
        val from = when (val step = game.forkStep) {
            null -> ""
            0 -> " · 开局"
            else -> " · ${step}步"
        }
        "来自 ${recordLabel(origin)}$from"
    } else if (branches > 0) "$branches 个分支" else ""
    @Composable fun Name() {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Caption(title, if (game.id >= 1000) u * 21 else u * 24,
                if (game.id == EXAMPLE_ID) cinnabar else paperInk, strong = true)
            Spacer(Modifier.width(u * 9))
            Caption(status, u * 19, when {
                !game.compatible -> cinnabar
                current -> jadeInk
                else -> paperMuted
            }, strong = current)
        }
    }
    @Composable fun Origin() {
        val underline = if (!linked) Modifier else Modifier.drawBehind {
            drawLine(jadeInk, Offset(0f, size.height), Offset(size.width, size.height), u.toPx())
        }
        Caption(history, u * 19, if (linked) jadeInk else paperMuted, underline, strong = linked)
    }
    @Composable fun Decisions() {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Caption("${game.count} 次选择", u * 19, paperMuted)
            Spacer(Modifier.width(u * 10))
            val tint = if (game.marks > 0) cinnabar else paperMuted
            Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "${game.marks} 个书签" },
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(MenuGlyph.Mark, u * 18, tint)
                Spacer(Modifier.width(u * 4))
                Caption(game.marks.toString(), u * 19, tint, strong = game.marks > 0)
            }
        }
    }
    if (stacked) {
        Row(modifier, horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Name()
            Caption(location, u * 21, paperInk, strong = true)
            Caption(progress, u * 19, paperMuted)
            Decisions()
            if (history.isNotEmpty()) Origin()
            Caption(created, u * 19, paperMuted)
        }
    } else {
        val lines = Arrangement.spacedBy(u * 6)
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(17f).padding(end = u * 6), lines) {
                Name()
                Caption(created, u * 19, paperMuted)
                Decisions()
            }
            Column(Modifier.weight(14f).padding(end = u * 4), lines) {
                Caption(location, u * 22, paperInk, strong = true)
                Caption(progress, u * 19, paperMuted)
                Origin()
            }
        }
    }
}

@Composable
private fun RowScope.LogAction(
    u: Dp, id: Long, column: LibraryAction, title: String, tag: String, enabled: Boolean,
    primary: Boolean = false, click: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val keycap = column == LibraryAction.Resume
    // The hit area spans the row. The face is shorter, leaving space between adjacent keys.
    Box(Modifier.weight(column.weight).fillMaxHeight().testTag("library-$tag-$id")
        .clickable(interactionSource = source, indication = null, enabled = enabled,
            role = Role.Button, onClickLabel = "$title · ${recordName(id)}",
            onClick = uiClick(if (keycap) ButtonSound.Ok else ButtonSound.Page, click))
        .alpha(if (enabled) 1f else .40f), contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(u * 6)
        val face = if (keycap) Modifier.walnutKey(pressed, primary)
        else if (column == LibraryAction.Compare) Modifier.pressInk(pressed)
            .background(if (pressed) Color(0x441b594b) else Color(0x191b594b), shape)
            .border(u * 2, jadeInk, shape)
        else Modifier.pressInk(pressed).background(if (pressed) Color(0x251e5340) else Color(0x36ffffff), shape)
            .border(u * 1.5f, Color(0x79566b57), shape)
        Box(Modifier.fillMaxWidth().height(u * 68).then(face), contentAlignment = Alignment.Center) {
            val color = if (!keycap) jadeInk else if (primary) paperInk else Color(0xfffff3da)
            Caption(title, u * 23, color, strong = true)
        }
    }
}
