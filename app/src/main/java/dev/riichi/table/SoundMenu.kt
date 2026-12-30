package dev.riichi.table

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun ButtonPreviews(u: Dp, enabled: Boolean, audio: TableAudio) {
    Row(Modifier.fillMaxWidth().height(maxOf(56.dp, u * 68)).padding(horizontal = u * 8),
        verticalAlignment = Alignment.CenterVertically) {
        Caption("点击试听", u * 26)
        Spacer(Modifier.weight(1f))
        Row(Modifier.width(u * 430).height(maxOf(56.dp, u * 64)).keySeat(u * .60f),
            horizontalArrangement = Arrangement.spacedBy(u * 6)) {
            @Composable
            fun Sample(label: String, tag: String, sound: ButtonSound) {
                InkButton(label, { audio.previewButton(sound) },
                    Modifier.weight(1f).fillMaxHeight().testTag("click-preview-$tag")
                        .semantics { contentDescription = "试听${label}音效" },
                    enabled = enabled, labelSize = u * 24, feedback = ButtonSound.None)
            }
            Sample("返回", "back", ButtonSound.Back)
            Sample("切换", "tap", ButtonSound.Tap)
            Sample("确认", "ok", ButtonSound.Ok)
        }
    }
}

@Composable
internal fun VolumeControl(u: Dp, label: String, channel: String, value: Int, lastAudible: Int,
                          preview: ((Int?) -> Unit)? = null, change: (Int) -> Unit) {
    // Keep the key in place during the short round trip through Game and DataStore.
    var level by remember(value) { mutableIntStateOf(value.coerceIn(0, 100)) }
    var restore by remember(lastAudible) { mutableIntStateOf(lastAudible) }
    var drag by remember { mutableIntStateOf(-1) }
    var focused by remember { mutableStateOf(false) }
    var restoringTable by remember { mutableStateOf(false) }
    val audio = LocalTableAudio.current
    LaunchedEffect(value, restoringTable) {
        if (restoringTable && value > 0) {
            restoringTable = false
            audio?.button(ButtonSound.Ok)
        }
    }
    val shown = if (drag >= 0) drag else level
    if (preview != null) {
        // Hold the released value until the saved state reaches Compose. On a
        // cancelled gesture the displayed level already reverts to the saved one.
        SideEffect { preview(shown.takeIf { it != value }) }
        DisposableEffect(preview) { onDispose { preview(null) } }
    }
    val muted = level == 0
    val currentLevel by rememberUpdatedState(level)
    val commit by rememberUpdatedState<(Int) -> Unit> { next ->
        if (next != level) {
            if (next == 0) restore = level
            level = next
            change(next)
        }
    }
    Row(Modifier.fillMaxWidth().height(maxOf(48.dp, u * 60)), verticalAlignment = Alignment.CenterVertically) {
        Letter(label, u * 30)
        Spacer(Modifier.weight(1f))
        Letter("$shown%", u * 30, color = Color(0xffefc590))
        Spacer(Modifier.width(u * 22))
        InkButton(if (muted) "恢复" else "静音", {
            restoringTable = channel == "table" && muted
            commit(if (muted) restore else 0)
        },
            Modifier.size(u * 134, maxOf(48.dp, u * 58)).testTag("sound-mute-$channel")
                .semantics { contentDescription = if (muted) "恢复$label" else "将${label}设为静音" },
            primary = muted, labelSize = u * 25,
            feedback = if (channel == "table") ButtonSound.None else ButtonSound.Tap)
    }

    val travel = keyTravel(drag >= 0)
    val brass = remember {
        Brush.horizontalGradient(listOf(Color(0xffb46432), Color(0xffedac61), Color(0xffffdc94)))
    }
    Canvas(Modifier.fillMaxWidth().height(maxOf(48.dp, u * 68)).testTag("sound-volume-$channel")
        .semantics {
            contentDescription = label
            stateDescription = if (shown == 0) "静音" else "$shown%"
            progressBarRangeInfo = ProgressBarRangeInfo(shown.toFloat(), 0f..100f, 99)
            setProgress { target ->
                if (!target.isFinite()) return@setProgress false
                val next = target.coerceIn(0f, 100f).roundToInt()
                if (next == level) return@setProgress false
                commit(next)
                true
            }
        }.onFocusChanged { focused = it.isFocused }.onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val step = when (event.key) {
                Key.DirectionLeft -> -1
                Key.DirectionRight -> 1
                else -> return@onKeyEvent false
            }
            commit((level + step).coerceIn(0, 100))
            true
        }.focusable().pointerInput(u) {
            // The handle follows the finger, but the game writes preferences only on release.
            val inset = (u * 32).toPx()
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val span = (size.width - 2 * inset).coerceAtLeast(1f)
                val gap = down.position.x - (inset + span * currentLevel / 100)
                val grab = if (abs(gap) < 28 * u.toPx()) gap else 0f
                fun position(x: Float) = (((x - inset - grab) / span).coerceIn(0f, 1f) * 100).roundToInt()
                drag = position(down.position.x)
                try {
                    while (true) {
                        val touch = awaitPointerEvent().changes.singleOrNull() ?: break
                        if (touch.id != down.id || touch.isConsumed) break
                        touch.consume()
                        drag = position(touch.position.x)
                        if (touch.changedToUpIgnoreConsumed()) {
                            commit(drag)
                            break
                        }
                    }
                } finally {
                    drag = -1
                }
            }
        }) {
        val canvas = drawContext.canvas.nativeCanvas
        val p = u.toPx()
        val cy = size.height * .53f
        val left = 32 * p
        val span = size.width - 2 * left
        val x = left + span * shown / 100
        val light = if (focused || drag >= 0) Color(0xffffe7b3) else Color(0xffd5a569)
        for (i in 0..10) {
            val tick = left + span * i / 10
            val major = i % 5 == 0
            drawLine(light, Offset(tick, cy - (if (major) 34 else 29) * p),
                Offset(tick, cy - 21 * p), (if (major) 3 else 2) * p)
        }
        Timber.frame(canvas, 0f, cy - 16 * p, size.width, 32 * p, 6 * p, 8 * p)
        Timber.well(canvas, 6 * p, cy - 10 * p, size.width - 12 * p, 20 * p, 4 * p, true)
        if (shown > 0) {
            drawRoundRect(brass, Offset(10 * p, cy - 5 * p), Size(x - 10 * p, 10 * p), CornerRadius(2 * p))
            drawLine(light, Offset(11 * p, cy - 3 * p), Offset(x, cy - 3 * p), 2 * p)
        }
        val down = travel.value
        Timber.key(canvas, x - 28 * p, cy - 28 * p, 56 * p, 56 * p, 7 * p, true, down)
        val mid = cy + (3 * down - 2) * p
        for (i in -1..1) {
            val cx = x + i * 7 * p
            val half = (12 - abs(i) * 4) * p
            drawLine(Color(0xfffff9df), Offset(cx + p, mid - half), Offset(cx + p, mid + half + p), 3 * p)
            drawLine(Color(0xff925e34), Offset(cx, mid - half), Offset(cx, mid + half), 2 * p)
        }
    }
}

// Fixed lacquer grooves and brass spindle keep the player still between clock updates.
@Composable
internal fun MusicRecord(side: Dp) {
    Canvas(Modifier.size(side)) {
        val radius = size.minDimension / 2
        val rim = Color(0xffd7a966)
        drawCircle(Color(0x92000000), radius, center + Offset(0f, radius * .045f))
        drawCircle(rim, radius)
        drawCircle(Brush.sweepGradient(listOf(Color(0xff121919), Color(0xff43514d), Color(0xff101717),
            Color(0xff202c29), Color(0xff111415), Color(0xff46534c), Color(0xff121919))), radius * .966f)
        for (i in 0..6) {
            drawCircle(Color(0x7a060b0b), radius * (.49f + .068f * i),
                style = androidx.compose.ui.graphics.drawscope.Stroke(radius * .026f))
        }
        drawCircle(rim, radius * .426f)
        drawCircle(cinnabar, radius * .394f)
        drawCircle(rim, radius * .13f)
        drawCircle(Color(0xff38251d), radius * .072f)
    }
}

private fun auditionTime(seconds: Int) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

// Subscribe to the audio clock only inside this row. Seek once on release.
@Composable
internal fun MusicProgress(u: Dp, music: TableMusic, seconds: Float) {
    var dragging by remember { mutableIntStateOf(-1) }
    var focused by remember { mutableStateOf(false) }
    val last = (seconds * 10).roundToInt()
    val current = (music.auditionSeconds * 10).roundToInt().coerceIn(0, last)
    val shown = if (dragging >= 0) dragging else current
    val time = auditionTime(shown / 10)
    val total = auditionTime(seconds.roundToInt())
    val brass = Color(0xffefc590)
    Row(Modifier.fillMaxWidth().height(maxOf(48.dp, u * 60)), verticalAlignment = Alignment.CenterVertically) {
        Letter(time, u * 25, Modifier.width(u * 78), color = brass)
        StepRail(shown, last + 1, emptySet(), u, Modifier.weight(1f).fillMaxHeight().testTag("music-seek")
            .semantics {
                contentDescription = "音乐试听进度"
                stateDescription = "$time / $total"
                progressBarRangeInfo = ProgressBarRangeInfo(shown / 10f, 0f..seconds)
                setProgress { target ->
                    if (!target.isFinite()) return@setProgress false
                    music.seekAudition(target.coerceIn(0f, seconds))
                    true
                }
            }.railInput(current, last, u, onFocus = { focused = it }, preview = { dragging = it },
                onSeek = { music.seekAudition(it / 10f) }), preview = focused || dragging >= 0)
        Letter(total, u * 25, Modifier.width(u * 78))
    }
}
