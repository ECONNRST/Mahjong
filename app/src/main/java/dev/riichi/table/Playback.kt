package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.riichi.table.ReviewInk.brass
import dev.riichi.table.ReviewInk.celadon
import dev.riichi.table.ReviewInk.ivory
import dev.riichi.table.ReviewInk.vermilion
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

private val darkInk = Color(0xff1d2b26)

// Both transports use a count here. Replay has an initial position plus one
// frame per recorded step. Review has one position per recorded choice.
internal const val RAIL_INSET = 23

@Composable
internal fun StepRail(
    step: Int, total: Int, marks: Set<Int>, u: Dp, modifier: Modifier, preview: Boolean,
    rounds: Set<Int> = emptySet(), choices: Set<Int> = emptySet()
) {
    Canvas(modifier) {
        val inset = (u * RAIL_INSET).toPx()
        val span = size.width - 2 * inset
        val d = minOf(u.toPx(), size.height / 40f)
        if (d <= 0f || span <= 0f) return@Canvas
        val cy = size.height / 2
        val last = (total - 1).coerceAtLeast(0)
        fun x(i: Int) = inset + span * i / last.coerceAtLeast(1)
        val tx = x(step.coerceIn(0, last))
        val slot = inset - 13*d
        Timber.well(drawContext.canvas.nativeCanvas, slot, cy - 8*d, size.width - 2*slot,
            16*d, 6*d, true)
        drawLine(Color(0xffca9051), Offset(inset - 5*d, cy), Offset(tx, cy), 4*d, StrokeCap.Round)
        drawLine(brass, Offset(inset - 5*d, cy - d), Offset(tx, cy - d), d)

        // Thin the ruler, never the bookmarks. The jade ticks are actual
        // decision steps, so a call opportunity survives between two draws.
        val stride = ceil(last * 10*d / span).toInt().coerceAtLeast(1)
        for (i in 0..last step stride) {
            val xx = x(i)
            val bottom = cy + d * (if (i / stride % 5 == 0) 19 else 15)
            drawLine(Color(0xffdda969), Offset(xx+d, cy+11*d), Offset(xx+d, bottom+d), d)
            drawLine(Color(0xff32170c), Offset(xx, cy+10*d), Offset(xx, bottom), 2*d)
        }
        for (i in choices) drawLine(celadon, Offset(x(i), cy-5*d), Offset(x(i), cy+5*d), 2*d)
        for (i in rounds) drawLine(brass, Offset(x(i), cy-6*d), Offset(x(i), cy+6*d), 4*d)
        for (i in marks) {
            drawLine(Color(0xff832c21), Offset(x(i), cy-6*d), Offset(x(i), cy+15*d), 7*d)
            drawLine(vermilion, Offset(x(i), cy-6*d), Offset(x(i), cy+15*d), 4*d)
        }

        val radius = CornerRadius(5*d)
        val cap = Size(28*d, 34*d)
        val shadow = if (preview) 1*d else 3*d
        drawRoundRect(Color(0x890d0602), Offset(tx-13*d, cy-17*d+shadow), cap, radius)
        drawRoundRect(Brush.verticalGradient(listOf(Color(0xfffff0b5), Color(0xffca9257),
            Color(0xff72411d)), cy-17*d, cy+17*d), Offset(tx-14*d, cy-17*d), cap, radius)
        val face = Brush.linearGradient(listOf(Color(0xfffff0b9), Color(0xffe4b66f),
            Color(0xffb5793b), Color(0xffedbd76)), Offset(tx-11*d, cy-15*d), Offset(tx+11*d, cy+15*d))
        drawRoundRect(face, Offset(tx-12*d, cy-16*d), Size(24*d, 30*d), CornerRadius(4*d))
        for (j in -1..1) {
            val xx = tx + j * 6*d
            drawLine(brass, Offset(xx+d, cy-7*d), Offset(xx+d, cy+8*d), 2*d)
            drawLine(Color(0xff77481e), Offset(xx, cy-8*d), Offset(xx, cy+7*d), 2*d)
        }
        if (step in marks) drawCircle(ReviewInk.seal, 3.5f*d, Offset(tx, cy-12*d))
        if (preview) drawRoundRect(ivory, Offset(tx-14*d, cy-17*d), cap, radius, style = Stroke(2*d))
    }
}

// Opening a preview never changes the table. The owner supplies a frame step
// for replay and a decision index for review. Both ranges include 'last'.
@Composable
internal fun Modifier.railInput(
    step: Int, last: Int, u: Dp, onFocus: (Boolean) -> Unit, preview: (Int) -> Unit,
    onSeek: (Int) -> Unit, onDown: () -> Unit = {}
): Modifier {
    val current by rememberUpdatedState(step)
    val start by rememberUpdatedState(onDown)
    val show by rememberUpdatedState(preview)
    val seek by rememberUpdatedState(onSeek)
    return onFocusChanged { onFocus(it.isFocused) }.onKeyEvent {
        if (it.type != KeyEventType.KeyDown) return@onKeyEvent false
        val to = when (it.key) {
            Key.DirectionLeft -> step - 1
            Key.DirectionRight -> step + 1
            else -> return@onKeyEvent false
        }
        if (to !in 0..last) return@onKeyEvent false
        seek(to)
        true
    }.focusable(enabled = last > 0).pointerInput(last, u) {
        if (last <= 0) return@pointerInput
        val inset = (u * RAIL_INSET).toPx()
        // Keep the pointer alive across an in-flight clock tick. Grabbing
        // either edge of the brass handle must not shift the playhead.
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            start()
            val span = (size.width - 2*inset).coerceAtLeast(1f)
            val gap = down.position.x - (inset + span * current / last)
            val grab = if (abs(gap) <= 14*u.toPx()) gap else 0f
            fun position(x: Float) = (((x-inset-grab)/span).coerceIn(0f, 1f) * last).roundToInt()
            show(position(down.position.x))
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    change.consume()
                    val target = position(change.position.x)
                    show(target)
                    if (change.changedToUpIgnoreConsumed()) {
                        if (target != current) seek(target)
                        break
                    }
                }
            } finally {
                show(-1)
            }
        }
    }
}

private fun previewLabel(step: Int, replay: ReplayState, catalog: PlaybackIndex): String {
    val hand = catalog.handAt(step)
    val title = hand.title(replay.frame, compact = true)
    val index = replay.decisions.binarySearchBy(step) { it.step }
    val position = when {
        step == hand.start -> "开局"
        step == hand.end -> hand.endTitle(replay.frame)
        index >= 0 -> "第 ${index + 1} 手"
        else -> "余 ${hand.end - step} 步"
    }
    return "$title · $position"
}

@Composable
private fun ReplayTimeline(
    replay: ReplayState, catalog: PlaybackIndex, onScrub: (Boolean) -> Unit, onSeek: (Int) -> Unit,
    u: Dp, modifier: Modifier
) {
    val total = replay.total
    val step = replay.frame.step
    var preview by remember(replay.game, total) { mutableIntStateOf(-1) }
    var focused by remember { mutableStateOf(false) }
    val showing = if (preview >= 0) preview else step
    val caption = remember(replay.frame, replay.playing, catalog) { replayCaption(replay) }
    val label = if (preview >= 0) previewLabel(showing, replay, catalog) else caption
    Column(modifier.fillMaxHeight().testTag("replay-timeline").semantics(mergeDescendants = true) {
        contentDescription = "回放进度"
        stateDescription = buildString {
            append(if (showing == 0) "开局" else "第 $showing 步")
            append("，共 $total 步，$label")
            if (showing in catalog.choices) append("，自家决策")
            if (showing in catalog.marks) append("，已加书签")
        }
        if (total > 0) {
            progressBarRangeInfo = ProgressBarRangeInfo(showing.toFloat(), 0f..total.toFloat(), total-1)
            setProgress {
                if (!it.isFinite()) return@setProgress false
                val to = it.roundToInt().coerceIn(0, total)
                if (to == step) return@setProgress false
                onSeek(to)
                true
            }
        }
    }.railInput(step, total, u, onFocus = { focused = it },
        preview = {
            preview = it
            if (it < 0) onScrub(false)
        }, onSeek = onSeek, onDown = { onScrub(true) })) {
        Row(Modifier.fillMaxWidth().fillMaxHeight(.53f).readout().padding(horizontal = u * 15),
            verticalAlignment = Alignment.CenterVertically) {
            val tint = when {
                preview >= 0 -> vermilion
                step in catalog.choices -> celadon
                else -> ivory
            }
            val round = catalog.handAt(showing).title(replay.frame, compact = true)
            val captionText = if (preview >= 0 || label.startsWith(round)) label else "$round · $label"
            val count = "$showing / $total 步"
            BoxWithConstraints(Modifier.weight(1f)) {
                val font = minOf(u * 21, maxWidth / (captionText.length * .91f)).coerceAtLeast(u * 17)
                ReviewText(captionText, font, tint)
            }
            Spacer(Modifier.width(u * 8))
            ReviewText(count, u * 22, if (preview >= 0) vermilion else brass)
        }
        StepRail(showing, total + 1, catalog.marks, u, Modifier.fillMaxSize(),
            preview >= 0 || focused, rounds = catalog.starts, choices = catalog.choices)
    }
}

private enum class Jump(val label: String, val unit: String, val tag: String) {
    Step("逐步", "步", "step"), Hand("逐手", "手", "hand"), Difference("分歧", "分歧", "diff")
}

private enum class ViewerLayer { Directory, More, Speed }

private fun speedText(speed: Float) = if (speed == .5f) "0.5×" else "${speed.toInt()}×"

@Composable
private fun PlayKey(replay: ReplayState, u: Dp, onPlay: (Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val restart = !replay.playing && replay.frame.step > 0 && replay.frame.step == replay.total
    val enabled = replay.total > 0
    val label = if (replay.playing) "暂停" else if (restart) "重播" else "播放"
    val ink = if (enabled) darkInk else ReviewInk.muted.copy(alpha = .5f)
    Row(Modifier.width(maxOf(u * 106, 48.dp)).fillMaxHeight().testTag("replay-play")
        .semantics { contentDescription = label }
        .clickable(interactionSource = source, indication = null, role = Role.Button, enabled = enabled,
            onClick = uiClick { onPlay(!replay.playing) })
        .walnutKey(pressed, primary = enabled), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(u * 6, Alignment.CenterHorizontally)) {
        if (replay.playing) Canvas(Modifier.size(u * 24)) {
            for (x in listOf(.32f, .68f)) {
                drawLine(ink, Offset(size.width * x, size.height * .13f),
                    Offset(size.width * x, size.height * .87f), size.width * .19f)
            }
        } else Glyph(if (restart) MenuGlyph.Restart else MenuGlyph.Play, u * 24, ink)
        Letter(label, u * 23, color = ink)
    }
}

@Composable
private fun JumpKey(
    kind: Jump, previous: Boolean, target: Int?, u: Dp, modifier: Modifier,
    onSeek: (Int) -> Unit, find: ((Int) -> Unit)?
) {
    val direction = if (previous) -1 else 1
    val name = (if (previous) "上一" else "下一") + kind.unit
    val tag = when (kind) {
        Jump.Step -> if (previous) "replay-prev" else "replay-next"
        Jump.Hand -> if (previous) "replay-prev-decision" else "replay-next-decision"
        Jump.Difference -> if (previous) "review-diff-prev" else "review-diff-next"
    }
    val enabled = target != null && (kind != Jump.Difference || find != null)
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val tint = if (enabled) ivory else ReviewInk.muted.copy(alpha = .47f)
    Row(modifier.width(u * 119).fillMaxHeight().testTag(tag)
        .semantics {
            contentDescription = if (kind == Jump.Hand) {
                if (previous) "上一个自家决策" else "下一个自家决策"
            } else name
        }
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button,
            onClick = uiClick {
                if (kind == Jump.Difference) find?.invoke(direction) else target?.let(onSeek)
            })
        .walnutKey(pressed), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(u * 3, Alignment.CenterHorizontally)) {
        val icon = if (enabled) brass else tint
        if (previous) Glyph(MenuGlyph.Back, u * 20, icon)
        Letter(name, u * (if (kind == Jump.Difference) 20 else 22), color = tint)
        if (!previous) Glyph(MenuGlyph.Next, u * 20, icon)
    }
}

@Composable
private fun JumpUnits(
    chosen: Jump, decisions: Boolean, analysis: Boolean, u: Dp, choose: (Jump) -> Unit
) {
    Row(Modifier.width(maxOf(u * 239, 144.dp + u * 18)).fillMaxHeight().readout().padding(u * 5),
        horizontalArrangement = Arrangement.spacedBy(u * 4)) {
        for (unit in Jump.entries) {
            val enabled = when (unit) {
                Jump.Step -> true
                Jump.Hand -> decisions
                Jump.Difference -> analysis
            }
            InkButton(unit.label, { choose(unit) }, Modifier.weight(1f).fillMaxHeight()
                .testTag("replay-unit-${unit.tag}").semantics { selected = chosen == unit },
                primary = chosen == unit, enabled = enabled, labelSize = u * 22,
                feedback = if (chosen == unit) ButtonSound.None else ButtonSound.Tap)
        }
    }
}

@Composable
private fun SpeedOptions(
    replay: ReplayState, u: Dp, modifier: Modifier, close: () -> Unit,
    onSpeed: (Float) -> Unit, onStops: (Boolean) -> Unit
) {
    Column(modifier.walnutFrame(u * 10).padding(u * 17).semantics { paneTitle = "播放设置" },
        verticalArrangement = Arrangement.spacedBy(u * 8)) {
        val key = maxOf(u * 66, 48.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(u * 8)) {
            for (rate in listOf(.5f, 1f, 2f, 4f)) {
                InkButton(speedText(rate), {
                    close()
                    if (rate != replay.speed) onSpeed(rate)
                }, Modifier.size(u * 110, key).testTag("replay-speed-$rate")
                    .semantics { selected = replay.speed == rate },
                    primary = replay.speed == rate, labelSize = u * 25,
                    feedback = if (replay.speed == rate) ButtonSound.None else ButtonSound.Tap)
            }
        }
        if (replay.decisions.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(u * 8)) {
                for (stop in listOf(false, true)) {
                    val tag = if (stop) "replay-stop-at-decision" else "replay-continuous"
                    InkButton(if (stop) "自家决策前暂停" else "连续播放", {
                        close()
                        if (stop != replay.stopAtDecision) onStops(stop)
                    }, Modifier.size(u * (if (stop) 262 else 194), key)
                        .testTag(tag).semantics { selected = replay.stopAtDecision == stop },
                        primary = replay.stopAtDecision == stop, labelSize = u * 24,
                        feedback = if (replay.stopAtDecision == stop) ButtonSound.None else ButtonSound.Tap)
                }
            }
        }
    }
}

@Composable
private fun MoreKey(icon: MenuGlyph, label: String, tag: String, u: Dp,
                    enabled: Boolean = true, feedback: ButtonSound = ButtonSound.Tap, click: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val tint = if (enabled) ivory else ReviewInk.muted.copy(alpha = .48f)
    Row(Modifier.fillMaxWidth().height(maxOf(u * 70, 48.dp)).testTag(tag)
        .clickable(interactionSource = source, indication = null, role = Role.Button,
            enabled = enabled, onClick = uiClick(feedback, click))
        .walnutKey(pressed).padding(horizontal = u * 20),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, u * 28, if (enabled) brass else tint)
        Spacer(Modifier.width(u * 16))
        Letter(label, maxOf(u * 24, 14.dp), color = tint)
        Spacer(Modifier.weight(1f))
        Glyph(MenuGlyph.Next, u * 22, tint)
    }
}

@Composable
private fun MoreOptions(
    decision: Decision?, u: Dp, modifier: Modifier, close: () -> Unit,
    onMark: () -> Unit, onTakeOver: ((Int) -> Unit)?, onResult: (() -> Unit)?,
    onExit: (() -> Unit)?, fromHome: Boolean, report: (() -> Unit)?, directory: (() -> Unit)?
) {
    Column(modifier.width(maxOf(u * 358, 218.dp)).walnutFrame(u * 10).padding(u * 17)
        .verticalScroll(rememberScrollState()).semantics { paneTitle = "更多操作" }, verticalArrangement = Arrangement.spacedBy(u * 6)) {
        if (directory != null) MoreKey(MenuGlyph.Book, "目录", "replay-directory", u,
            feedback = ButtonSound.Page, click = directory)
        if (report != null) MoreKey(MenuGlyph.Review, "本局分析", "review-report", u, feedback = ButtonSound.Page) {
            close()
            report()
        }
        val mark = if (decision?.marked == true) "取消书签" else "添加书签"
        MoreKey(MenuGlyph.Mark, mark, "review-bookmark", u, enabled = decision != null) {
            close()
            onMark()
        }
        if (onTakeOver != null) MoreKey(MenuGlyph.Fork, "从这里续打", "replay-takeover", u,
            enabled = decision != null) {
            close()
            decision?.let { onTakeOver(it.step) }
        }
        if (onResult != null) MoreKey(MenuGlyph.Book, "本局结算", "replay-result", u, feedback = ButtonSound.Page) {
            close()
            onResult()
        }
        if (onExit != null) MoreKey(if (fromHome) MenuGlyph.Home else MenuGlyph.Exit,
            if (fromHome) "回首页" else "直接回桌", "replay-exit", u, feedback = ButtonSound.Back) {
            close()
            onExit()
        }
    }
}

@Composable
private fun BoxScope.ViewerTools(
    u: Dp, height: Dp, width: Dp, keyWidth: Dp, backWidth: Dp, showDirectory: Boolean, showReport: Boolean,
    modifier: Modifier, catalog: PlaybackIndex?, onReport: (() -> Unit)?,
    onReturn: (() -> Unit)?, directory: () -> Unit, more: () -> Unit
) {
    val gap = u * 6
    val shortReport = width - keyWidth - backWidth - gap * 5 < maxOf(u * 200, keyWidth * 2.52f)
    Row(modifier.align(Alignment.TopEnd).size(width, height).testTag("replay-tools")
        .woodBase(u * 8).padding(gap),
        horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
        if (showDirectory) InkButton("目录", directory,
            Modifier.weight(if (shortReport) 1f else .66f).fillMaxHeight().testTag("replay-directory").semantics {
                contentDescription = "选局与书签"
                if (catalog != null) {
                    stateDescription = "共 ${catalog.hands.size} 局，${catalog.bookmarks.size} 个书签"
                }
            }, labelSize = u * 23, feedback = ButtonSound.Page)
        if (showReport) InkButton(if (shortReport) "分析" else "本局分析", { onReport?.invoke() },
            Modifier.weight(1f).fillMaxHeight().testTag("review-report").semantics {
                if (shortReport) contentDescription = "本局分析"
            },
            enabled = onReport != null, labelSize = u * 23, feedback = ButtonSound.Page)
        val source = remember { MutableInteractionSource() }
        val pressed by source.collectIsPressedAsState()
        Canvas(Modifier.width(if (showDirectory) keyWidth else width - backWidth - gap * 3)
            .fillMaxHeight().testTag("replay-more")
            .semantics { contentDescription = "更多操作" }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = uiClick(action = more))
            .walnutKey(pressed)) {
            val r = size.minDimension * .06f
            for (i in -1..1) drawCircle(ivory, r, Offset(center.x + i * r * 3.5f, center.y))
        }
        if (onReturn == null) {
            Spacer(Modifier.width(backWidth))
        } else {
            val face = height - gap * 2
            TableBackKey(onReturn, if (catalog == null) "review-return" else "replay-return",
                face, Modifier.width(backWidth).fillMaxHeight(), showText = backWidth >= face * 1.67f)
        }
    }
}

/**
 * One set of controls for the tape and its decision context. A compatible
 * recording always seeks by absolute step. Decision-only legacy records
 * have no tape, speed, automatic play, settlement or branch action.
 */
@Composable
internal fun UnifiedOverlay(
    replay: ReplayState?, review: Review?, hints: Boolean, onHints: (Boolean) -> Unit,
    onSeek: (Int) -> Unit, onPlay: (Boolean) -> Unit, onSpeed: (Float) -> Unit,
    onStops: (Boolean) -> Unit, onMark: () -> Unit, onTakeOver: (Int) -> Unit,
    onClose: () -> Unit, onResume: (() -> Unit)? = null, onResult: (() -> Unit)? = null,
    onReport: (() -> Unit)? = null, onRunStats: (() -> Unit)? = null,
    onPauseStats: () -> Unit = {}, onFindDifference: ((Int) -> Unit)? = null,
    onResultAt: ((Int) -> Unit)? = null, onExit: (() -> Unit)? = null, fromHome: Boolean = false
) {
    val game = replay?.game ?: review?.game ?: return
    val decisions = replay?.decisions ?: review?.decisions.orEmpty()
    val step = replay?.frame?.step ?: review?.current?.step ?: return
    val index = decisions.binarySearchBy(step) { it.step }
    val insertion = if (index >= 0) index else -index - 1
    val catalog = if (replay == null) null else remember(
        game, decisions, replay.hands, replay.ended, replay.total, replay.pendingMark
    ) { PlaybackIndex(replay) }
    val hand = catalog?.handAt(step)
    val active = decisions.getOrNull(index)
    val report = onReport?.takeIf {
        review != null && (hand == null || review.current.step in hand.start..hand.end)
    }
    val result: (() -> Unit)? = when {
        replay == null || hand == null -> null
        replay.frame.board.settled() && onResult != null -> onResult
        hand.settled(replay.frame) && onResultAt != null -> ({ onResultAt(hand.end) })
        else -> null
    }
    var layer by remember(game) { mutableStateOf<ViewerLayer?>(null) }
    var unit by rememberSaveable(game) { mutableStateOf(Jump.Step) }
    val directoryState = rememberSaveableStateHolder()
    val kind = when {
        replay == null -> Jump.Hand
        decisions.isEmpty() -> Jump.Step
        unit == Jump.Difference && onFindDifference == null -> Jump.Hand
        else -> unit
    }
    fun target(previous: Boolean): Int? {
        val delta = if (previous) -1 else 1
        if (kind == Jump.Step && replay != null) return (step + delta).takeIf { it in 0..replay.total }
        val next = if (previous) insertion - 1 else if (index >= 0) index + 1 else insertion
        if (next !in decisions.indices) return null
        return if (replay == null) next else decisions[next].step
    }
    var scrubbing by remember(game) { mutableStateOf(false) }
    val pause by rememberUpdatedState<() -> Unit> { if (replay?.playing == true) onPlay(false) }
    // A touch on the transport or tools must stop the tape on contact. At 4×
    // the release can otherwise target a different player's decision.
    fun pauseOnPress(enabled: Boolean) = if (!enabled) Modifier else Modifier.pointerInput(game) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            pause()
        }
    }
    val directory: () -> Unit = { pause(); layer = ViewerLayer.Directory }
    val close: () -> Unit = { layer = null }
    val search = review?.search?.takeIf { it.running }
    val covered = layer != null || search != null || review?.report != null
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
        val u = minOf(maxWidth / 1280, maxHeight / 800)
        val barHeight = maxHeight * (1f - REVIEW_TABLE_HEIGHT)
        val inset = minOf(u * 9, ((barHeight - 48.dp) / 2).coerceAtLeast(0.dp))
        val keyHeight = maxOf(u * 64, 48.dp)
        // Keep the whole frame above the first policy panel (.132 of the
        // table) and clear of the drawn tile at the end of the far rack.
        // Compose expands the hit area vertically on short phone screens.
        val tableHeight = maxHeight * REVIEW_TABLE_HEIGHT
        val gap = u * 6
        val toolHeight = minOf(tableHeight * .112f, keyHeight + gap * 2)
        // The table spans the cutout, whereas this overlay is inset.
        val cutout = WindowInsets.displayCutout.asPaddingValues().calculateEndPadding(LocalLayoutDirection.current)
        val corner = ((maxWidth - cutout) / 2 - tableHeight * .325f).coerceAtLeast(maxWidth * .21f)
        val toolWidth = minOf(corner, u * 458)
        val minKey = minOf(maxOf(48.dp, u * 70), (toolWidth - gap * 3) / 2)
        val keys = ((toolWidth - gap) / (minKey + gap)).toInt().coerceIn(2, 4)
        val showDirectory = keys >= 3
        val showReport = keys >= 4
        val backWidth = minOf(maxOf((toolHeight - gap * 2) * 2, minKey),
            toolWidth - gap * (keys + 1) - minKey * (keys - 1))
        val controls = if (covered) Modifier.clearAndSetSemantics {} else Modifier
        Box(controls.fillMaxSize()) {
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(barHeight)
                .woodBase(u * 9).padding(horizontal = u * 15, vertical = inset),
                horizontalArrangement = Arrangement.spacedBy(u * 9),
                verticalAlignment = Alignment.CenterVertically) {
                if (replay != null) {
                    key(replay.playing) { PlayKey(replay, u, onPlay) }
                    InkButton(speedText(replay.speed), { layer = ViewerLayer.Speed },
                        Modifier.width(maxOf(u * 76, 48.dp)).fillMaxHeight().testTag("replay-speed").semantics {
                            contentDescription = "播放速度"
                            stateDescription = speedText(replay.speed) +
                                if (replay.stopAtDecision) "，自家决策前暂停" else "，连续播放"
                        }, labelSize = u * 23)
                } else {
                    ReviewText("旧版牌谱", u * 23, brass, Modifier.padding(horizontal = u * 18))
                }
                val previous = target(true)
                key(kind, previous) {
                    JumpKey(kind, true, previous, u, pauseOnPress(previous != null), onSeek, onFindDifference)
                }
                if (replay != null && catalog != null) {
                    ReplayTimeline(replay, catalog, { dragging ->
                        scrubbing = dragging
                        if (dragging) pause()
                    }, onSeek, u, Modifier.weight(1f))
                } else if (review != null) {
                    ReviewTimeline(remember(decisions) { ReviewPositions(decisions) },
                        review.index, u, onSeek, Modifier.weight(1f))
                }
                val next = target(false)
                key(kind, next) {
                    JumpKey(kind, false, next, u, pauseOnPress(next != null), onSeek, onFindDifference)
                }
                if (replay != null) {
                    JumpUnits(kind, decisions.isNotEmpty(), onFindDifference != null, u) { unit = it }
                }
                HintSwitch(hints, decisions.isNotEmpty(), onHints, u,
                    Modifier.width(u * 121).fillMaxHeight())
            }
            ViewerTools(u, toolHeight, toolWidth, minKey, backWidth, showDirectory, showReport,
                pauseOnPress(true), catalog, report, onClose.takeUnless { covered }, directory) {
                pause()
                layer = ViewerLayer.More
            }
            if (!covered) {
                if (replay != null && !replay.playing && !scrubbing && active == null) {
                    val action = Modifier.align(Alignment.TopEnd)
                        .padding(top = keyHeight + u * 52, end = u * 188).size(u * 188, keyHeight)
                    when {
                        replay.frame.board.settled() && onResult != null ->
                            InkButton("本局结算", onResult, action.testTag("replay-result"),
                                primary = true, labelSize = u * 25, feedback = ButtonSound.Page)
                        step == replay.total && !replay.ended && onResume != null ->
                            InkButton("继续对局", onResume, action.testTag("replay-resume"),
                                primary = true, labelSize = u * 25, feedback = ButtonSound.Ok)
                        step == 0 && decisions.isNotEmpty() ->
                            InkButton("前往决策点", { onSeek(decisions.first().step) },
                                action.testTag("replay-first-decision"), labelSize = u * 24)
                    }
                }
            }
        }
        when (layer) {
            ViewerLayer.Directory -> directoryState.SaveableStateProvider(game) {
                ReviewRoundDirectory(replay, review, catalog, onRunStats, onPauseStats,
                    close, onSeek, onResultAt)
            }
            ViewerLayer.More, ViewerLayer.Speed -> {
                val dismiss = uiClick(ButtonSound.Back, close)
                BackHandler(onBack = dismiss)
                Box(Modifier.matchParentSize().background(Color(0x72000b08))
                    .pointerInput(dismiss) { detectTapGestures { dismiss() } })
                if (layer == ViewerLayer.Speed && replay != null) {
                    SpeedOptions(replay, u, Modifier.align(Alignment.BottomStart)
                        .padding(start = u * 15, bottom = barHeight + u * 8), close, onSpeed, onStops)
                    TableBack(close, "replay-speed-close", "关闭播放设置")
                } else {
                    MoreOptions(active, u, Modifier.align(Alignment.TopEnd)
                        .padding(top = keyHeight + u * 40, end = u * 24, bottom = u * 16), close,
                        onMark, if (replay == null) null else onTakeOver, result,
                        onExit, fromHome, report.takeUnless { showReport }, directory.takeUnless { showDirectory })
                    TableBack(close, "replay-more-close", "关闭更多操作")
                }
            }
            null -> Unit
        }
        if (search != null) DifferenceProgress(search, onPauseStats, u)
    }
}
