package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

private val lacquer = Color(0xff122520)
private val ivory = Color(0xfffff3da)
private val ash = Color(0xffb8c3ba)
private val copper = Color(0xffdfb27b)
internal val cinnabar = Color(0xffa53527)
private val rule = Color(0x528f7b60)
internal val paperInk = Color(0xff262d2b)
internal val paperMuted = Color(0xff5e594f)
private val sealFace = FontFamily(Font(R.font.hud_seal))

@Composable
internal fun Caption(value: String, height: Dp, color: Color = ivory, modifier: Modifier = Modifier,
                    strong: Boolean = false, face: FontFamily? = null) {
    val raised = color == ivory || color == copper
    BasicText(value, modifier, style = TextStyle(color = color, fontFamily = face,
        shadow = if (raised) Shadow(Color(0xb2000706), Offset(0f, 1.4f), 1.4f) else null,
        fontSize = with(LocalDensity.current) { height.toSp() },
        fontWeight = if (strong) FontWeight.Bold else FontWeight.Normal),
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

// Read in draw/layer callbacks so the controls never recompose on every frame.
@Composable
internal fun panelProgress(key: Any?, duration: Int): State<Float> {
    val motion = LocalTableMotion.current
    val value = remember(key) { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(value, motion) {
        if (!motion) value.snapTo(1f)
        else if (value.value < 1f) value.animateTo(1f, tween(duration, easing = LinearEasing))
    }
    return value.asState()
}

internal fun Modifier.panelArrival(progress: State<Float>, lift: Dp) = graphicsLayer {
    val remaining = 1f - progress.value
    translationY = lift.toPx() * remaining * remaining
    alpha = 1f - remaining * remaining
}

internal enum class MenuGlyph {
    Replay, Review, Fork, Book, Auto, Speed, Feedback, Audio, Drop, Motion, Restart, Exit, Mark, Next, Back, Play, Stop,
    Home, Settings, New, Muted, Music, Pause,
}

@Composable
internal fun Glyph(icon: MenuGlyph, side: Dp, color: Color) {
    Canvas(Modifier.size(side)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            val pen = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun line(vararg xy: Int, fill: Boolean = false) {
                val path = Path().apply {
                    moveTo(xy[0].toFloat(), xy[1].toFloat())
                    for (i in 2 until xy.size step 2) lineTo(xy[i].toFloat(), xy[i + 1].toFloat())
                }
                if (fill) drawPath(path, color) else drawPath(path, color, style = pen)
            }
            when (icon) {
                MenuGlyph.Replay, MenuGlyph.Restart -> {
                    drawArc(color, 205f, 300f, false, Offset(3f, 3f), Size(18f, 18f), style = pen)
                    line(3, 3, 3, 9, 9, 9)
                    if (icon == MenuGlyph.Replay) line(10, 8, 16, 12, 10, 16, fill = true)
                }
                MenuGlyph.Review -> {
                    drawCircle(color, 7.5f, Offset(10f, 10f), style = pen)
                    line(16, 16, 22, 22)
                    line(6, 12, 6, 10)
                    line(10, 12, 10, 6)
                    line(14, 12, 14, 9)
                }
                MenuGlyph.Fork -> {
                    line(6, 6, 6, 18)
                    line(6, 16, 18, 9, 18, 6)
                    for (center in listOf(Offset(6f, 4f), Offset(6f, 20f), Offset(18f, 4f)))
                        drawCircle(color, 2f, center, style = pen)
                }
                MenuGlyph.Book -> {
                    line(5, 5, 5, 21, 20, 21, 20, 3, 7, 3, 5, 5)
                    line(5, 17, 20, 17)
                    line(10, 4, 10, 12, 13, 10, 16, 12, 16, 4, fill = true)
                }
                MenuGlyph.Auto -> {
                    line(4, 8, 20, 8, 20, 20, 4, 20, 4, 8)
                    line(12, 7, 12, 3)
                    drawCircle(color, 1.7f, Offset(12f, 3f))
                    for (x in listOf(9, 15)) line(x, 13, x, 15)
                    line(1, 12, 1, 16)
                    line(23, 12, 23, 16)
                }
                MenuGlyph.Speed -> {
                    drawArc(color, 150f, 240f, false, Offset(2f, 4f), Size(20f, 20f), style = pen)
                    line(12, 15, 17, 9)
                    drawCircle(color, 2f, Offset(12f, 15f))
                }
                MenuGlyph.Feedback -> {
                    line(8, 4, 16, 4, 16, 20, 8, 20, 8, 4)
                    for (x in listOf(4, 20)) line(x, 8, x, 16)
                    for (x in listOf(1, 23)) line(x, 11, x, 13)
                }
                MenuGlyph.Audio, MenuGlyph.Muted -> {
                    line(2, 9, 6, 9, 12, 4, 12, 20, 6, 15, 2, 15, 2, 9)
                    if (icon == MenuGlyph.Muted) {
                        line(16, 9, 22, 15)
                        line(16, 15, 22, 9)
                    } else {
                        for (r in listOf(6f, 10f))
                            drawArc(color, -46f, 92f, false, Offset(12-r, 12-r), Size(2*r, 2*r), style = pen)
                    }
                }
                MenuGlyph.Drop -> {
                    drawRoundRect(color, Offset(5f, 2f), Size(14f, 16f), CornerRadius(2f), style = pen)
                    drawCircle(color, 2f, Offset(12f, 8f))
                    line(5, 14, 19, 14)
                    line(3, 22, 21, 22)
                }
                MenuGlyph.Motion -> {
                    line(6, 5, 13, 12, 6, 19)
                    line(14, 5, 21, 12, 14, 19)
                    line(1, 12, 6, 12)
                }
                MenuGlyph.Home -> {
                    line(2, 11, 12, 3, 22, 11)
                    line(5, 9, 5, 21, 10, 21, 10, 14, 14, 14, 14, 21, 19, 21, 19, 9)
                }
                MenuGlyph.Settings -> {
                    line(3, 7, 6, 7)
                    line(12, 7, 21, 7)
                    drawCircle(color, 3f, Offset(9f, 7f), style = pen)
                    line(3, 17, 12, 17)
                    line(18, 17, 21, 17)
                    drawCircle(color, 3f, Offset(15f, 17f), style = pen)
                }
                MenuGlyph.New -> {
                    drawRoundRect(color, Offset(4f, 2f), Size(16f, 20f), CornerRadius(3f), style = pen)
                    line(4, 18, 20, 18)
                    line(9, 10, 15, 10)
                    line(12, 7, 12, 13)
                }
                MenuGlyph.Exit -> {
                    line(11, 4, 4, 4, 4, 20, 11, 20)
                    line(10, 12, 22, 12)
                    line(17, 7, 22, 12, 17, 17)
                }
                MenuGlyph.Mark -> line(5, 2, 19, 2, 19, 22, 12, 17, 5, 22, fill = true)
                MenuGlyph.Next -> line(8, 5, 15, 12, 8, 19)
                MenuGlyph.Back -> { line(10, 5, 3, 12, 10, 19); line(3, 12, 21, 12) }
                MenuGlyph.Play -> line(5, 3, 21, 12, 5, 21, fill = true)
                MenuGlyph.Music -> {
                    line(7, 18, 7, 6, 20, 3, 20, 15)
                    line(7, 9, 20, 6)
                    drawOval(color, Offset(1f, 15f), Size(7f, 6f))
                    drawOval(color, Offset(14f, 12f), Size(7f, 6f))
                }
                MenuGlyph.Pause -> {
                    for (x in listOf(5f, 14f)) {
                        drawRoundRect(color, Offset(x, 3f), Size(5f, 18f), CornerRadius(1f))
                    }
                }
                MenuGlyph.Stop -> drawRoundRect(color, Offset(4f, 4f), Size(16f, 16f), CornerRadius(2f))
            }
        }
    }
}

// The stile runs the full height. Leave the control labels on plain lacquer.
private fun Modifier.walnutEdge(u: Dp) = drawWithCache {
    val p = u.toPx()
    val edge = 32 * p
    val h = size.height
    val lacquerFace = Brush.verticalGradient(listOf(Color(0xff253e35), lacquer, Color(0xff0d1916)))
    val seam = Brush.horizontalGradient(listOf(Color(0xa2000705), Color.Transparent),
        startX = edge, endX = edge + 16 * p)
    val shadow = Brush.horizontalGradient(listOf(Color.Transparent, Color(0x86000000)),
        startX = -22 * p, endX = 0f)
    onDrawBehind {
        val c = drawContext.canvas.nativeCanvas
        drawRect(shadow, Offset(-22 * p, 0f), Size(22 * p, h))
        drawRect(lacquerFace)
        drawRect(seam, Offset(edge, 0f), Size(16 * p, h))
        Timber.rail(c, 0f, 0f, edge, h, true)
        Timber.pin(c, edge / 2, 35 * p, 5 * p)
        Timber.pin(c, edge / 2, h - 35 * p, 5 * p)
    }
}

// A stationary board can hold a single key or several keys with a wood divider.
internal fun Modifier.keySeat(u: Dp) = drawBehind {
    val p = u.toPx()
    Timber.frame(drawContext.canvas.nativeCanvas, 0f, 0f, size.width, size.height, 9 * p, 10 * p)
}.padding(u * 9)

internal enum class MenuPage(val title: String, val seal: String, val backTag: String) {
    Table("对局菜单", "局", "menu-continue"),
    Settings("设置", "设", "home-settings-back"),
    Sound("设置", "设", "sound-back"),
    Cast("四席配音", "声", "cast-back"),
    Reading("报役", "听", "reading-back"),
    Audition("音效试听", "听", "audition-back"),
    Music("音乐试听", "听", "music-audition-back"),
    Drop("落牌音色", "听", "drop-back"),
    Credits("音源署名", "听", "credits-back");

    val isSettingsTab get() = this == Sound || this == Settings
}

@Composable
private fun SettingsTabs(u: Dp, page: MenuPage, select: (MenuPage) -> Unit) {
    val audio = LocalTableAudio.current
    Spacer(Modifier.height(u * 10))
    Row(Modifier.fillMaxWidth().height(maxOf(56.dp, u * 72)).selectableGroup().keySeat(u * .66f),
        horizontalArrangement = Arrangement.spacedBy(u * 8)) {
        @Composable
        fun Category(target: MenuPage, tag: String, title: String) {
            val source = remember { MutableInteractionSource() }
            val down by source.collectIsPressedAsState()
            val selected = target == page
            Box(Modifier.weight(1f).fillMaxHeight().testTag(tag)
                .selectable(selected, role = Role.Tab, interactionSource = source, indication = null) {
                    if (!selected) {
                        select(target)
                        audio?.button(ButtonSound.Tap)
                    }
                }.walnutKey(down, primary = selected), contentAlignment = Alignment.Center) {
                Caption(title, u * 27, if (selected) paperInk else ivory, strong = true)
            }
        }
        Category(MenuPage.Sound, "home-sound", "声音设置")
        Category(MenuPage.Settings, "home-options", "对局设置")
    }
    Spacer(Modifier.height(u * 8))
}

@Composable
private fun Rail(page: MenuPage, context: String?, backLabel: String, dismiss: () -> Unit,
                 select: (MenuPage) -> Unit,
                 content: @Composable ColumnScope.(Dp) -> Unit) {
    val opening = panelProgress(Unit, 180)
    val outside by rememberUpdatedState(uiClick(ButtonSound.Back, dismiss))
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
            listOf(Color(0x4f040e0f), Color(0xd6020708))))
            .pointerInput(Unit) { detectTapGestures { outside() } })
        BoxWithConstraints(Modifier.matchParentSize().windowInsetsPadding(WindowInsets.displayCutout)) {
            val u = minOf(maxHeight / 800, maxWidth / 1280)
            val backHeight = maxOf(48.dp, u * 64)
            val header = backHeight + u * 32
            val width = maxOf(u * 788, minOf(maxWidth * .86f, 408.dp))
            Column(Modifier.align(Alignment.CenterEnd).width(width).fillMaxHeight()
                .graphicsLayer {
                    val left = 1f - opening.value
                    translationX = u.toPx() * 34f * left * left
                    alpha = 1f - left * left
                }.pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent() }
                }.walnutEdge(u).padding(start = u * 62, end = u * 32)) {
                Row(Modifier.fillMaxWidth().height(header), verticalAlignment = Alignment.CenterVertically) {
                    MenuSeal(page.seal, u * 48)
                    Spacer(Modifier.width(u * 14))
                    Caption(page.title, u * 36, modifier = Modifier.semantics { heading() },
                        strong = true, face = FontFamily.Serif)
                    Spacer(Modifier.width(u * 18))
                    Caption(context.orEmpty(), u * 22, copper, Modifier.weight(1f))
                    Spacer(Modifier.width(backHeight * 2 + u * 12))
                }
                Spacer(Modifier.fillMaxWidth().height(u * 2).background(rule))
                if (page.isSettingsTab) SettingsTabs(u, page, select)
                // Scroll only the body on short screens. Preserve the header and
                // viewport-anchored return target as the selected content changes.
                key(page) {
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val bodyHeight = maxHeight
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                            .heightIn(min = bodyHeight)) { content(u) }
                    }
                }
            }
        }
        TableBack(dismiss, page.backTag, backLabel)
    }
}

@Composable
internal fun MenuSeal(glyph: String, side: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(side).clearAndSetSemantics {}.background(cinnabar, RoundedCornerShape(side * .07f))
        .drawBehind {
            val inset = size.width * .07f
            drawRect(Color(0xfff2d2ac), Offset(inset, inset),
                Size(size.width - 2 * inset, size.height - 2 * inset), style = Stroke(size.width * .027f))
        }, contentAlignment = Alignment.Center) {
        Caption(glyph, side * .65f, ivory, face = sealFace)
    }
}

@Composable
private fun Action(u: Dp, icon: MenuGlyph, title: String, modifier: Modifier,
                   enabled: Boolean = true, feedback: ButtonSound = ButtonSound.Tap, click: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    Row(modifier.alpha(if (enabled) 1f else .44f)
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button,
            onClick = uiClick(feedback, click))
        .pressInk(down).background(if (down) Color(0x20efcd9e) else Color.Transparent),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, u * 30, copper)
        Spacer(Modifier.width(u * 14))
        Caption(title, u * 27, strong = true)
    }
}

// The entire setting is the touch target. Only the thumb moves in its slot.
@Composable
internal fun SwitchSlot(u: Dp, checked: Boolean, pressed: Boolean) {
    val target = if (checked) 1f else 0f
    val position = if (LocalTableMotion.current)
        animateFloatAsState(target, tween(128), label = "switch position")
    else rememberUpdatedState(target)
    val travel = keyTravel(pressed)
    val enamel = remember {
        Brush.verticalGradient(listOf(Color(0xff31130c), cinnabar, Color(0xffd46744)))
    }
    Canvas(Modifier.size(u * 84, u * 46)) {
        val c = drawContext.canvas.nativeCanvas
        val p = size.height / 46
        val w = size.width
        val h = size.height
        val thumb = 35 * p
        val x = 5 * p + (w - thumb - 10 * p) * position.value
        val down = travel.value
        Timber.frame(c, 0f, 0f, w, h, 5 * p, 8 * p)
        Timber.well(c, 5 * p, 5 * p, w - 10 * p, h - 10 * p, 5 * p, true)
        drawRoundRect(enamel, Offset(8 * p, 9 * p), Size(x + thumb / 2 - 8 * p, h - 18 * p),
            CornerRadius(3 * p))
        Timber.key(c, x, 4 * p, thumb, h - 8 * p, 5 * p, true, down)
        val cy = 4 * p + (h - 8 * p) * (.46f + .055f * down)
        for (i in -1..1) {
            val cx = x + thumb / 2 + 5 * p * i
            drawLine(ivory, Offset(cx + p, cy - 5 * p), Offset(cx + p, cy + 7 * p), 1.5f * p)
            drawLine(Color(0xff987246), Offset(cx, cy - 6 * p), Offset(cx, cy + 6 * p), 1.5f * p)
        }
    }
}

@Composable
private fun RowScope.Setting(u: Dp, icon: MenuGlyph, title: String, value: String, enabled: Boolean,
                             tag: String, available: Boolean = true, soundSwitch: Boolean = false,
                             change: (Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    val audio = LocalTableAudio.current
    // Wait for the preference to reach the mixer. Restoring a saved switch or
    // resuming the activity must never be heard as a user turning sound on.
    var restoring by remember { mutableStateOf(false) }
    LaunchedEffect(enabled, restoring) {
        if (enabled && restoring) {
            restoring = false
            audio?.button(ButtonSound.Ok)
        }
    }
    Row(Modifier.weight(1f).fillMaxHeight().testTag(tag).alpha(if (available) 1f else .45f)
        .toggleable(value = enabled, enabled = available, interactionSource = source, indication = null,
            role = Role.Switch, onValueChange = { next ->
                if (next != enabled) {
                    if (soundSwitch) restoring = next
                    change(next)
                    if (!soundSwitch) audio?.button(ButtonSound.Tap)
                }
            })
        .padding(horizontal = u * 8), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, u * 30, if (enabled) copper else ash)
        Spacer(Modifier.width(u * 12))
        Caption(title, u * 28, modifier = Modifier.weight(1f))
        Caption(value, u * 23, if (enabled) copper else ash)
        Spacer(Modifier.width(u * 12))
        SwitchSlot(u, enabled, down)
    }
}

@Composable
private fun RowScope.SpeedSetting(u: Dp, fast: Boolean, change: (Boolean) -> Unit) {
    val audio = LocalTableAudio.current
    fun choose(next: Boolean) {
        if (next == fast) return
        change(next)
        audio?.button(ButtonSound.Tap)
    }
    Row(Modifier.weight(1f).fillMaxHeight().padding(horizontal = u * 8),
        verticalAlignment = Alignment.CenterVertically) {
        // Keep the original toggle on the title. Each key selects its own speed directly.
        Row(Modifier.weight(1f).fillMaxHeight().testTag("option-speed")
            .semantics { stateDescription = if (fast) "快速" else "标准" }
            .toggleable(value = fast, role = Role.Switch, onValueChange = ::choose),
            verticalAlignment = Alignment.CenterVertically) {
            Glyph(MenuGlyph.Speed, u * 30, copper)
            Spacer(Modifier.width(u * 12))
            Caption("对局速度", u * 28)
        }
        Row(Modifier.size(u * 334, u * 72).selectableGroup().keySeat(u * .72f),
            horizontalArrangement = Arrangement.spacedBy(u * 4)) {
            @Composable
            fun Segment(label: String, quick: Boolean) {
                val selected = fast == quick
                val source = remember { MutableInteractionSource() }
                val down by source.collectIsPressedAsState()
                Box(Modifier.weight(1f).fillMaxHeight()
                    .selectable(selected, interactionSource = source, indication = null,
                        role = Role.RadioButton, onClick = { choose(quick) })
                    .walnutKey(down, primary = selected), contentAlignment = Alignment.Center) {
                    Caption(label, u * 25, if (selected) paperInk else ivory, strong = selected)
                }
            }
            Segment("标准", false)
            Segment("快速", true)
        }
    }
}

@Composable
private fun RowScope.MenuKey(u: Dp, icon: MenuGlyph, title: String, tag: String,
                             hint: String? = null, enabled: Boolean = true, primary: Boolean = false,
                             feedback: ButtonSound = ButtonSound.Tap,
                             click: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    Column(Modifier.weight(1f).fillMaxHeight().testTag(tag).alpha(if (enabled) 1f else .5f)
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button,
            onClick = uiClick(feedback, click))
        .walnutKey(down, primary), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(icon, u * 28, if (primary) cinnabar else copper)
            Spacer(Modifier.width(u * 10))
            Caption(title, u * 27, if (primary) paperInk else ivory, strong = true)
        }
        if (hint != null) Caption(hint, u * 21, if (primary) paperMuted else copper)
    }
}

@Composable
private fun SectionLabel(u: Dp, title: String) {
    Row(Modifier.fillMaxWidth().height(u * 56), verticalAlignment = Alignment.CenterVertically) {
        Caption(title, u * 25, copper, strong = true)
        Spacer(Modifier.width(u * 18))
        Spacer(Modifier.weight(1f).height(u * 2).background(rule))
    }
}

private fun Modifier.settingWell(u: Dp) = background(
    Brush.verticalGradient(listOf(Color(0x99031512), Color(0x66061c17))),
    RoundedCornerShape(u * 8)
).padding(horizontal = u * 14)

@Composable
private fun PreviewRow(
    u: Dp, voices: Boolean, enabled: Boolean, onPreview: (Int) -> Unit, readers: VoiceCast? = null
) {
    val height = if (readers == null) 85 else 78
    Row(Modifier.fillMaxWidth().height(u * height), verticalAlignment = Alignment.CenterVertically) {
        val title = if (readers != null) "试听报役" else if (voices) "日语配音" else "牌桌音效"
        Caption(title, u * 27, modifier = Modifier.width(u * 128))
        Row(Modifier.weight(1f).fillMaxHeight().keySeat(u), horizontalArrangement = Arrangement.spacedBy(u * 8)) {
            val labels = if (voices) listOf("自家", "下家", "对家", "上家")
                else listOf("落牌", "摸牌", "副露", "点棒", "立直", "和牌")
            labels.forEachIndexed { index, label ->
                val source = remember { MutableInteractionSource() }
                val down by source.collectIsPressedAsState()
                val speaker = readers?.let { AudioBank.profiles[it[index]].name }
                val tag = if (speaker != null) "cast-read-seat-$index" else if (voices) "sound-preview-$index" else if (index == 0)
                    "sound-preview-table" else "sound-preview-table-$index"
                Row(Modifier.weight(1f).fillMaxHeight().alpha(if (enabled) 1f else .46f)
                    .testTag(tag).semantics {
                        contentDescription = when {
                            speaker != null -> "试听$label${speaker}报役"
                            voices -> "试听${label}日语配音"
                            else -> "试听$label"
                        }
                    }
                    .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button) {
                        if (enabled) onPreview(if (voices) index else -index - 1)
                    }.walnutKey(down, primary = !voices),
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    if (voices) {
                        Glyph(MenuGlyph.Play, u * 22, copper)
                        Spacer(Modifier.width(u * 7))
                    }
                    Caption(speaker ?: label, u * 27, if (voices) ivory else paperInk, strong = true)
                }
            }
        }
    }
}

@Composable
private fun SoundOption(u: Dp, icon: MenuGlyph, tag: String, title: String, value: String, open: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    Row(Modifier.fillMaxWidth().height(maxOf(48.dp, u * 56)).testTag(tag)
        .clickable(interactionSource = source, indication = null, role = Role.Button,
            onClick = uiClick(ButtonSound.Tap, open))
        .pressInk(down).background(if (down) Color(0x20efcd9e) else Color.Transparent)
        .padding(horizontal = u * 12), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, u * 29, copper)
        Spacer(Modifier.width(u * 14))
        Caption(title, u * 27, strong = true)
        Spacer(Modifier.weight(1f))
        Caption(value, u * 23, copper)
        Spacer(Modifier.width(u * 14))
        Glyph(MenuGlyph.Next, u * 22, copper)
    }
}

private val seatNames = listOf("自家", "下家", "对家", "上家")
private val presets = listOf(VoiceCast.Women, VoiceCast.Men, VoiceCast.Mixed)

@Composable
private fun RowScope.CastKey(u: Dp, tag: String, selected: Boolean, title: String, hint: String? = null,
                             play: Boolean = false, description: String? = null, enabled: Boolean = true,
                             feedback: ButtonSound = ButtonSound.Tap, onSelect: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    Column(Modifier.weight(1f).fillMaxHeight().testTag(tag)
        .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
        .alpha(if (enabled) 1f else .42f)
        .selectable(selected, enabled = enabled, interactionSource = source, indication = null, role = Role.RadioButton,
            onClick = if (selected) onSelect else uiClick(feedback, onSelect))
        .walnutKey(down, primary = selected),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (play) {
                Glyph(MenuGlyph.Play, u * 20, if (selected) cinnabar else copper)
                Spacer(Modifier.width(u * 6))
            }
            Caption(title, u * 29, if (selected) paperInk else ivory, strong = true)
        }
        if (hint != null) {
            Spacer(Modifier.height(u * 6))
            Caption(hint, u * 23, if (selected) paperMuted else copper)
        }
    }
}

@Composable
private fun CastPanel(u: Dp, ui: PlayState, game: Game, audio: TableAudio) {
    var seat by remember { mutableIntStateOf(0) }
    val cast = ui.voiceCast
    val enabled = ui.sound && ui.voiceVolume > 0
    SectionLabel(u, "整桌预设")
    Row(Modifier.fillMaxWidth().height(u * 92).selectableGroup().keySeat(u),
        horizontalArrangement = Arrangement.spacedBy(u * 7)) {
        val choices = ui.customCast?.let { presets + it } ?: presets
        choices.forEachIndexed { index, preset ->
            CastKey(u, "cast-preset-$index", cast == preset, preset.label) {
                game.voiceCast(preset)
                if (enabled) audio.previewRole(seat, preset[seat])
            }
        }
    }
    SectionLabel(u, "选择座位")
    Row(Modifier.fillMaxWidth().height(u * 124).selectableGroup().keySeat(u),
        horizontalArrangement = Arrangement.spacedBy(u * 8)) {
        repeat(4) { i ->
            CastKey(u, "cast-seat-$i", seat == i, seatNames[i], AudioBank.profiles[cast[i]].name) {
                if (seat == i && enabled) audio.previewRole(i, cast[i]) else audio.stop()
                seat = i
            }
        }
    }
    Row(Modifier.fillMaxWidth().height(u * 78), verticalAlignment = Alignment.CenterVertically) {
        Caption("${seatNames[seat]}配音", u * 26, copper, strong = true)
        Spacer(Modifier.weight(1f))
        Caption(when {
            !ui.sound -> "声音已关闭，可换角色"
            !enabled -> "语音已静音，可换角色"
            else -> "再点换一句"
        }, u * 23, ash)
    }
    key(seat) {
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(u * 12)) {
            for (group in 0..1) {
                Row(Modifier.fillMaxWidth().height(u * 124), verticalAlignment = Alignment.CenterVertically) {
                    Caption(if (group == 0) "女声" else "男声", u * 24, ash, Modifier.width(u * 66))
                    Row(Modifier.weight(1f).fillMaxHeight().keySeat(u),
                        horizontalArrangement = Arrangement.spacedBy(u * 8)) {
                        for (role in (group * 4)..(group * 4 + 3)) {
                            val profile = AudioBank.profiles[role]
                            CastKey(u, "cast-role-$role", cast[seat] == role, profile.name, profile.tone, enabled) {
                                game.voiceRole(seat, role)
                                if (enabled) audio.previewRole(seat, role)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadingPanel(u: Dp, ui: PlayState, game: Game, audio: TableAudio) {
    val enabled = ui.sound && ui.voiceVolume > 0
    val cast = ui.voiceCast
    SectionLabel(u, "报役声音")
    Row(Modifier.fillMaxWidth().height(u * 136).selectableGroup().keySeat(u),
        horizontalArrangement = Arrangement.spacedBy(u * 8)) {
        CastKey(u, "cast-actor-reading", ui.actorReading, "和牌者", "流局由自家报", enabled) {
            game.actorReading(true)
            if (enabled) audio.previewReading(0, cast.self)
        }
        for (role in 0..1) {
            val profile = AudioBank.profiles[8 + role]
            val gender = if (role == 0) "女声" else "男声"
            CastKey(u, "cast-role-$role", !ui.actorReading && cast.reader == role, profile.name,
                "$gender · ${profile.tone}", enabled) {
                game.voiceRole(4, role)
                game.actorReading(false)
                if (enabled) audio.previewRole(4, role)
            }
        }
    }
    Spacer(Modifier.height(u * 20))
    SectionLabel(u, "结算播报")
    Row(Modifier.fillMaxWidth().height(u * 136).selectableGroup().keySeat(u),
        horizontalArrangement = Arrangement.spacedBy(u * 8)) {
        for (mode in ReadingMode.entries) {
            CastKey(u, "reading-${mode.id}", ui.readingMode == mode, mode.label, mode.hint) {
                game.readingMode(mode)
            }
        }
    }
    Spacer(Modifier.height(u * 26))
    SectionLabel(u, if (enabled) "报役试听" else "语音已静音，可更换报役声音")
    ReadingPreview(u, ui, audio)
}

@Composable
private fun ReadingPreview(u: Dp, ui: PlayState, audio: TableAudio) {
    val enabled = ui.sound && ui.voiceVolume > 0
    val cast = ui.voiceCast
    if (ui.actorReading) {
        PreviewRow(u, true, enabled, { audio.previewReading(it, cast[it]) }, readers = cast)
    } else {
        Row(Modifier.fillMaxWidth().height(u * 86)) {
            MenuKey(u, MenuGlyph.Play, "试听${AudioBank.profiles[8 + cast.reader].name}报役",
                "cast-reader-preview", enabled = enabled, feedback = ButtonSound.None) {
                audio.previewRole(4, cast.reader)
            }
        }
    }
}

@Composable
private fun RoundPreviewKey(u: Dp, playing: Boolean, enabled: Boolean, toggle: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    Row(Modifier.size(u * 232, u * 88).testTag("drop-round").alpha(if (enabled) 1f else .48f)
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button,
            onClick = if (playing) uiClick(ButtonSound.Back, toggle) else toggle)
        .walnutKey(down, primary = !playing),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Glyph(if (playing) MenuGlyph.Stop else MenuGlyph.Play, u * 25, if (playing) copper else cinnabar)
        Spacer(Modifier.width(u * 12))
        Caption(if (playing) "停止试听" else "连续试听", u * 30, if (playing) ivory else paperInk, strong = true)
    }
}

@Composable
private fun DropPanel(u: Dp, ui: PlayState, game: Game, audio: TableAudio) {
    val enabled = ui.sound && ui.tableVolume > 0
    // Keep rapid A/B taps and the next round audition in sync while preferences are being written.
    var chosen by remember(ui.id) { mutableStateOf(ui.dropTone) }
    var session by remember(audio) { mutableStateOf<Any?>(null) }
    var event by remember(audio) { mutableStateOf("") }
    val playing = session != null
    fun stop() {
        session = null
        audio.stop()
    }
    LifecycleResumeEffect(audio, enabled) {
        onPauseOrDispose {
            session = null
            audio.resetBoard()
        }
    }
    fun toggleRound() {
        if (session != null) return stop()
        if (!enabled) return
        // Interrupted rounds also deliver onEnd. Do not let an old ending erase a newer cue.
        val token = Any()
        session = token
        event = "准备试听"
        audio.previewRound(chosen, ui.voiceCast,
            onEvent = { if (session === token) event = it },
            onEnd = { if (session === token) session = null })
    }

    Row(Modifier.fillMaxWidth().height(u * 90), verticalAlignment = Alignment.CenterVertically) {
        Caption("仅影响普通舍牌", u * 28, copper, strong = true)
        Spacer(Modifier.weight(1f))
        Caption(if (enabled) "再点换一声" else "已静音，可换音色", u * 24, ash)
    }
    Row(Modifier.fillMaxWidth().height(u * 166).selectableGroup().keySeat(u),
        horizontalArrangement = Arrangement.spacedBy(u * 9)) {
        for (tone in DropTone.entries) {
            val hint = when (tone) {
                DropTone.Jade -> "短促有弹性"
                DropTone.Full -> "低沉有分量"
                DropTone.Crisp -> "牌角声清亮"
                DropTone.Soft -> "带轻微擦声"
            }
            CastKey(u, "drop-${tone.name.lowercase()}", chosen == tone, tone.title, hint, enabled) {
                if (session != null) stop()
                if (chosen != tone) {
                    chosen = tone
                    game.dropTone(tone)
                }
                if (enabled) audio.previewDrop(tone)
            }
        }
    }
    Spacer(Modifier.height(u * 32))
    Spacer(Modifier.fillMaxWidth().height(u * 2).background(rule))
    Row(Modifier.fillMaxWidth().height(u * 90), verticalAlignment = Alignment.CenterVertically) {
        Caption("对局试听  ·  约 7 秒", u * 28, copper, strong = true)
    }
    Column(Modifier.fillMaxWidth().height(u * 266).walnutFrame(u * 10, u * 10, miter = true)
        .padding(u * 15)) {
        Row(Modifier.fillMaxWidth().height(u * 112), verticalAlignment = Alignment.CenterVertically) {
            repeat(4) { seat ->
                if (seat > 0) Spacer(Modifier.width(u * 2).height(u * 49).background(rule))
                val active = playing && event.contains(seatNames[seat])
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Caption(seatNames[seat], u * 23, if (active) copper else ash)
                    Spacer(Modifier.height(u * 3))
                    Caption(AudioBank.profiles[ui.voiceCast[seat]].name, u * 29,
                        if (active) copper else ivory, strong = true)
                }
            }
        }
        Spacer(Modifier.fillMaxWidth().height(u * 2).background(rule))
        Row(Modifier.fillMaxWidth().weight(1f).padding(horizontal = u * 12),
            verticalAlignment = Alignment.CenterVertically) {
            if (playing) {
                Caption(event, u * 28, copper, Modifier.weight(1f).testTag("drop-event"), strong = true)
            } else {
                Caption(when {
                    !ui.sound -> "请开启声音"
                    ui.tableVolume == 0 -> "请调高牌桌音量"
                    ui.voiceVolume == 0 -> "${chosen.title}  ·  仅牌桌音效"
                    else -> "${chosen.title}  ·  ${ui.voiceCast.label}配音"
                }, u * 27, if (enabled) ivory else ash, Modifier.weight(1f))
            }
            RoundPreviewKey(u, playing, enabled, ::toggleRound)
        }
    }
}

@Composable
private fun ColumnScope.SoundPanel(u: Dp, ui: PlayState, game: Game, audio: TableAudio, open: (MenuPage) -> Unit) {
    val cast = ui.voiceCast
    val voices = (0..3).joinToString(" · ") { AudioBank.profiles[cast[it]].name }
    val reader = if (ui.actorReading) "和牌者" else AudioBank.profiles[8 + cast.reader].name
    val divider = Modifier.fillMaxWidth().height(u).background(rule)
    val previewMusic = remember(game) { { level: Int? -> game.musicPreview = level } }
    Column(Modifier.fillMaxWidth().settingWell(u)) {
        Row(Modifier.fillMaxWidth().height(maxOf(48.dp, u * 58)), verticalAlignment = Alignment.CenterVertically) {
            Setting(u * .90f, MenuGlyph.Audio, "声音总开关", if (ui.sound) "开启" else "关闭",
                ui.sound, "option-sound", soundSwitch = true) { game.sound(it) }
            Spacer(Modifier.padding(horizontal = u * 10).width(u).height(u * 40).background(rule))
            Setting(u * .90f, MenuGlyph.Play, "按钮音效", if (ui.buttonSounds) "开启" else "关闭",
                ui.buttonSounds, "option-clicks", available = ui.sound, soundSwitch = true) {
                game.buttonSounds(it)
            }
        }
        Spacer(divider)
        Spacer(Modifier.height(u * 3))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(u * 22),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                VolumeControl(u * .86f, "背景音乐", "music", ui.musicVolume, ui.musicRestore,
                    previewMusic, game::musicVolume)
            }
            val unavailable = when {
                ui.board == null -> "准备中"
                !ui.sound -> "请开启声音总开关"
                ui.musicVolume == 0 -> "请调高背景音乐音量"
                else -> null
            }
            Row(Modifier.weight(1f).height(maxOf(62.dp, u * 92)).keySeat(u * .65f)) {
                MenuKey(u, MenuGlyph.Music, "音乐试听", "music-audition", hint = unavailable ?: "六首曲目",
                    enabled = unavailable == null, primary = true) { open(MenuPage.Music) }
            }
        }
        Spacer(Modifier.height(u * 4))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(u * 22)) {
            Column(Modifier.weight(1f)) {
                VolumeControl(u * .86f, "牌桌音量", "table", ui.tableVolume, ui.tableRestore) { game.tableVolume(it) }
            }
            Column(Modifier.weight(1f)) {
                VolumeControl(u * .86f, "语音音量", "voice", ui.voiceVolume, ui.voiceRestore) { game.voiceVolume(it) }
            }
        }
        Spacer(divider)
        ButtonPreviews(u, ui.sound && ui.buttonSounds && ui.tableVolume > 0, audio)
    }
    Spacer(Modifier.weight(1f))
    SoundOption(u, MenuGlyph.Drop, "sound-drop-tone", "落牌音色", ui.dropTone.title) { open(MenuPage.Drop) }
    Spacer(divider)
    SoundOption(u, MenuGlyph.Audio, "sound-cast", "四席配音", voices) { open(MenuPage.Cast) }
    Spacer(divider)
    SoundOption(u, MenuGlyph.Play, "sound-reading", "报役", "$reader · ${ui.readingMode.label}") {
        open(MenuPage.Reading)
    }
    Spacer(divider)
    Spacer(Modifier.weight(1f))
    Row(Modifier.fillMaxWidth().height(maxOf(48.dp, u * 64)), horizontalArrangement = Arrangement.spacedBy(u * 12)) {
        Action(u, MenuGlyph.Book, "音源署名", Modifier.weight(1f).fillMaxHeight().testTag("sound-credits")) {
            open(MenuPage.Credits)
        }
        MenuKey(u, MenuGlyph.Play, "音效试听", "sound-audition", primary = true) { open(MenuPage.Audition) }
    }
    Spacer(Modifier.weight(.8f))
}

// Track lengths include the entire loop, including the partial final second of 枫川.
private data class AuditionTrack(val id: String, val name: String, val instruments: String, val seconds: Float)

private val auditionTracks = listOf(
    AuditionTrack("porch", "檐下秋晴", "木管与拨弦", 90f),
    AuditionTrack("rain", "灯下听雨", "电钢琴与贝斯", 84f),
    AuditionTrack("grove", "竹影", "长笛与竖琴", 80f),
    AuditionTrack("moon", "枫川", "钢琴与尼龙弦吉他", 76.8f),
    AuditionTrack("tide", "暗潮", "低弦与木管", 80f),
    AuditionTrack("spark", "追风", "木吉他与钢琴", 80f)
)
private val auditionVersions = mapOf("normal" to "日常", "riichi" to "立直", "attack" to "强攻")

@Composable
private fun ColumnScope.MusicAuditionPanel(u: Dp, music: TableMusic) {
    // These choices belong only to this visit. The actual hand owns its arrangement.
    var track by remember(music) { mutableStateOf(auditionTracks[1]) }
    var version by remember(music) { mutableStateOf("normal") }
    var playing by remember(music) { mutableStateOf(true) }
    DisposableEffect(music) {
        music.audition(track.id, version, playing)
        onDispose { music.endAudition() }
    }
    fun listen(next: AuditionTrack, part: String, play: Boolean = true) {
        track = next
        version = part
        playing = play
        music.audition(next.id, part, play)
    }
    Spacer(Modifier.height(u * 12))
    Column(Modifier.fillMaxWidth().settingWell(u)) {
        Row(Modifier.fillMaxWidth().height(maxOf(76.dp, u * 116)).padding(horizontal = u * 6),
            verticalAlignment = Alignment.CenterVertically) {
            MusicRecord(u * 94)
            Spacer(Modifier.width(u * 21))
            Column(Modifier.weight(1f)) {
                Caption(track.name, u * 36, strong = true, face = FontFamily.Serif)
                Caption((if (playing) "正在试听" else "已暂停") + "  ·  " +
                    auditionVersions.getValue(version) + "版", u * 23, copper,
                    Modifier.testTag("music-now-playing").semantics { liveRegion = LiveRegionMode.Polite })
            }
            Row(Modifier.width(u * 198).height(maxOf(60.dp, u * 83)).keySeat(u * .62f)) {
                MenuKey(u, if (playing) MenuGlyph.Pause else MenuGlyph.Play,
                    if (playing) "暂停试听" else "继续试听", "music-toggle", primary = true,
                    feedback = ButtonSound.None) { listen(track, version, !playing) }
            }
        }
        key(track.id) { MusicProgress(u, music, track.seconds) }
    }
    Spacer(Modifier.weight(1f))
    val porch = track.id == "porch"
    SectionLabel(u, if (porch) "庭院曲仅有日常版" else "试听编配  ·  从下一拍切换")
    Row(Modifier.fillMaxWidth().height(maxOf(62.dp, u * 78)).selectableGroup().keySeat(u * .72f),
        horizontalArrangement = Arrangement.spacedBy(u * 8)) {
        for ((id, name) in auditionVersions) {
            CastKey(u * .95f, "music-version-$id", version == id, "试听$name",
                description = "试听${track.name}的${name}版", enabled = !porch || id == "normal",
                feedback = ButtonSound.None) { listen(track, id) }
        }
    }
    Spacer(Modifier.weight(1f))
    SectionLabel(u, "曲目  ·  从日常版开始")
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(u * 9)) {
        for (pair in auditionTracks.chunked(2)) {
            Row(Modifier.fillMaxWidth().height(maxOf(66.dp, u * 88)),
                horizontalArrangement = Arrangement.spacedBy(u * 12)) {
                for (item in pair) {
                    CastKey(u, "music-theme-${item.id}", track == item, item.name, item.instruments,
                        play = track == item && playing, description = "试听${item.name}，${item.instruments}",
                        feedback = ButtonSound.None) { listen(item, "normal") }
                }
            }
        }
    }
    Spacer(Modifier.weight(1f))
}

@Composable
private fun AuditionPanel(u: Dp, ui: PlayState, audio: TableAudio) {
    SectionLabel(u, "牌桌音效 · ${ui.dropTone.title}")
    PreviewRow(u, false, ui.sound && ui.tableVolume > 0, audio::preview)
    Spacer(Modifier.height(u * 24))
    SectionLabel(u, "四席配音 · ${ui.voiceCast.label}")
    PreviewRow(u, true, ui.sound && ui.voiceVolume > 0, audio::preview)
    Spacer(Modifier.height(u * 24))
    SectionLabel(u, "结算报役")
    ReadingPreview(u, ui, audio)
    Spacer(Modifier.height(u * 36))
    Caption(when {
        !ui.sound -> "请开启声音"
        ui.tableVolume == 0 && ui.voiceVolume == 0 -> "牌桌和语音已静音"
        ui.tableVolume == 0 -> "牌桌已静音"
        ui.voiceVolume == 0 -> "语音已静音"
        else -> "再点同一席换一句"
    }, u * 24, ash)
}

@Composable
private fun SoundCredits(u: Dp, backend: String) {
    Spacer(Modifier.height(u * 14))
    Caption("日语合成语音", u * 26, copper, strong = true)
    Spacer(Modifier.height(u * 9))
    AudioBank.profiles.forEachIndexed { index, profile ->
        Row(Modifier.fillMaxWidth().height(u * 43), verticalAlignment = Alignment.CenterVertically) {
            Caption(profile.name, u * 25, ivory, Modifier.width(u * 99))
            Caption(when (index) { in 0..3 -> "女声"; in 4..7 -> "男声"; else -> "报役" },
                u * 22, ash, Modifier.width(u * 94))
            Caption(profile.credit, u * 24)
        }
    }
    Spacer(Modifier.height(u * 17))
    Spacer(Modifier.fillMaxWidth().height(u * 2).background(rule))
    Spacer(Modifier.height(u * 16))
    Caption("牌桌与提示音", u * 26, copper, strong = true)
    Spacer(Modifier.height(u * 10))
    Caption("牌声工坊  ·  OpenAI Sound  ·  Open Tabletop (CC0 1.0)", u * 24)
    Spacer(Modifier.height(u * 16))
    Caption("Miai Mahjong by nanomena  ·  https://riichi.miai.moe/", u * 22, ash)
    if (BuildConfig.DEBUG && backend.isNotBlank()) Caption(backend, u * 18, ash)
    Spacer(Modifier.height(u * 17))
    Spacer(Modifier.fillMaxWidth().height(u * 2).background(rule))
    Spacer(Modifier.height(u * 16))
    Caption("背景音乐  ·  从庭院到牌桌", u * 26, copper,
        Modifier.testTag("sound-music-credits").semantics { heading() }, strong = true)
    Spacer(Modifier.height(u * 10))
    Caption("檐下秋晴  ·  灯下听雨  ·  竹影  ·  枫川  ·  暗潮  ·  追风", u * 24)
    Caption("AI 音乐生成  ·  ACE Music V1 Flash  ·  https://acemusic.ai", u * 22, ash)
    Spacer(Modifier.height(u * 16))
    Caption("钢琴与电钢琴采样  ·  CC BY 3.0", u * 24, copper, strong = true)
    Caption("Salamander Grand Piano V3  ·  Alexander Holm", u * 23)
    Caption("Wurlitzer EP200  ·  Greg Sullivan  ·  kinwie 转制", u * 23)
    Caption("采样经移调、分轨与混音处理", u * 22, ash)
    Caption("https://creativecommons.org/licenses/by/3.0/", u * 22, ash)
    Spacer(Modifier.height(u * 16))
    Caption("乐器采样  ·  CC0 1.0", u * 24, copper, strong = true)
    Caption("FreePats  ·  Roberto、Andrea Biasior", u * 23)
    Caption("VCSL、VSCO 2 CE  ·  Versilian Studios、Sam Gossner 等", u * 23)
    Spacer(Modifier.height(u * 24))
}

@Composable
private fun ColumnScope.MatchSettings(u: Dp, ui: PlayState, game: Game) {
    SectionLabel(u, "对局节奏")
    Column(Modifier.fillMaxWidth().settingWell(u)) {
        val divider = Modifier.fillMaxWidth().height(u * 2).background(rule)
        val row = Modifier.fillMaxWidth().height(u * 103)
        Row(row) { SpeedSetting(u, ui.fast) { game.speed(it) } }
        Spacer(divider)
        Row(row) {
            Setting(u, MenuGlyph.Auto, "Miai 推理加速", if (ui.accelerated) "自动" else "兼容",
                ui.accelerated, "option-acceleration") { game.acceleration(it) }
        }
        Spacer(divider)
        Row(row) {
            Setting(u, MenuGlyph.Feedback, "触感反馈", if (ui.feedback) "开启" else "关闭",
                ui.feedback, "option-feedback") { game.feedback(it) }
        }
        Spacer(divider)
        Row(row) {
            Setting(u, MenuGlyph.Motion, "牌桌动画", if (ui.motion) "开启" else "关闭",
                ui.motion, "option-motion") { game.motion(it) }
        }
    }
    Spacer(Modifier.weight(1f))
    Spacer(Modifier.fillMaxWidth().height(u * 2).background(rule))
    Row(Modifier.fillMaxWidth().height(u * 112).padding(horizontal = u * 9),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(MenuGlyph.Drop, u * 32, copper)
        Spacer(Modifier.width(u * 14))
        Caption("轻点选牌，再点或上滑打出。", u * 26, ash)
    }
}

@Composable
private fun AssistSetting(u: Dp, ui: PlayState, game: Game) {
    val audio = LocalTableAudio.current
    val inPlay = ui.board?.settled() == false
    val enabled = inPlay && !ui.working
    Row(Modifier.fillMaxWidth().height(u * 78).padding(horizontal = u * 8),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(MenuGlyph.Auto, u * 30, copper)
        Spacer(Modifier.width(u * 12))
        Caption("自动代打", u * 28, modifier = Modifier.weight(1f))
        Row(Modifier.size(u * 334, u * 72).alpha(if (enabled) 1f else .48f)
            .selectableGroup().keySeat(u * .72f), horizontalArrangement = Arrangement.spacedBy(u * 5)) {
            for (mode in listOf(AssistMode.Off, AssistMode.Hint, AssistMode.Auto)) {
                val selected = mode == ui.assist
                val source = remember { MutableInteractionSource() }
                val pressed by source.collectIsPressedAsState()
                val label = when (mode) {
                    AssistMode.Off -> "关"
                    AssistMode.Hint -> "提示"
                    AssistMode.Auto -> "开启"
                }
                Box(Modifier.weight(1f).fillMaxHeight().testTag("assist-${mode.name.lowercase()}")
                    .selectable(selected, enabled = enabled, interactionSource = source, indication = null,
                        role = Role.RadioButton, onClick = {
                            // A preceding tap may still be saving the exclusion.
                            game.assist(mode, ui.id)
                            if (!selected) audio?.button(ButtonSound.Tap)
                        })
                    .walnutKey(pressed, primary = selected), contentAlignment = Alignment.Center) {
                    Caption(label, u * 25, if (selected) paperInk else ivory, strong = selected)
                }
            }
        }
    }
    val hint = if (!inPlay) "结算时无法代打" else when (ui.assist) {
        AssistMode.Off -> "自行操作"
        AssistMode.Hint -> "只提示，由你操作"
        AssistMode.Auto -> "自动操作，可接手"
    }
    val note = when {
        ui.parentId != null -> "练习分支不计入统计"
        ui.assisted -> "本场不计入统计，牌谱照常保存"
        ui.board?.optBoolean("done") == true -> null
        else -> "使用提示或代打后，本场不计入统计"
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = u * 8), verticalAlignment = Alignment.CenterVertically) {
        Caption(hint, u * 22, ash)
        if (note != null) {
            Spacer(Modifier.width(u * 14))
            Spacer(Modifier.height(u * 19).width(u * 2).background(rule))
            Spacer(Modifier.width(u * 14))
            Caption(note, u * 22, if (ui.assisted) copper else ash, Modifier.weight(1f)
                .testTag("assist-statistics-note").semantics { liveRegion = LiveRegionMode.Polite },
                strong = ui.assisted)
        }
    }
    Spacer(Modifier.height(u * 8))
}

private fun PlayState.menuContext(): String {
    val current = board ?: return opponent
    val wind = "东南西北".getOrNull(current.optInt("wind"))
    val hand = "一二三四".getOrNull(current.optInt("kyoku") - 1)
    val round = when {
        current.optBoolean("done") -> "已终局"
        wind != null && hand != null -> "$wind${hand}局"
        current.optBoolean("south") -> "四人南"
        else -> "四人东"
    }
    val context = when {
        current.settled() -> "结算"
        parentId != null -> "分支 #$id"
        else -> opponent
    }
    return "$round · $context"
}

private fun MenuPage.parent(entry: MenuPage): MenuPage? = when {
    this == MenuPage.Table -> null
    isSettingsTab -> MenuPage.Table.takeIf { entry == MenuPage.Table }
    else -> MenuPage.Sound
}

// The same page can start at Home or be a child of the in-game drawer.
// The visible return key, scrim and system Back all pop one level.
@Composable
internal fun MenuOverlay(
    ui: PlayState, game: Game, audio: TableAudio, entry: MenuPage, onClose: () -> Unit, backend: String = "",
    tableMenu: @Composable ColumnScope.(Dp, (MenuPage) -> Unit) -> Unit = { _, _ -> }
) {
    var page by remember(ui.id, entry) { mutableStateOf(entry) }
    val parent = page.parent(entry)
    val label = when {
        parent == MenuPage.Sound -> "返回声音设置"
        parent == MenuPage.Table -> "返回菜单"
        entry != MenuPage.Table -> "返回首页"
        ui.board?.settled() == true -> "返回结算"
        else -> "返回对局"
    }
    // All three return targets survive page changes. Read the live route when
    // the action is accepted, including after a sound preview has been stopped.
    val back: () -> Unit = {
        val target = page.parent(entry)
        if (target == null) onClose() else page = target
    }
    BackHandler(onBack = uiClick(ButtonSound.Back, back))
    Rail(page, if (page == MenuPage.Table) ui.menuContext() else null, label, back, { page = it }) { u ->
        if (page == MenuPage.Cast || page == MenuPage.Reading || page == MenuPage.Audition) {
            DisposableEffect(audio) { onDispose { audio.resetBoard() } }
        }
        when (page) {
            MenuPage.Table -> tableMenu(u) { page = it }
            MenuPage.Settings -> MatchSettings(u, ui, game)
            MenuPage.Sound -> SoundPanel(u, ui, game, audio) { page = it }
            MenuPage.Cast -> CastPanel(u, ui, game, audio)
            MenuPage.Reading -> ReadingPanel(u, ui, game, audio)
            MenuPage.Audition -> AuditionPanel(u, ui, audio)
            MenuPage.Music -> MusicAuditionPanel(u, audio.music)
            MenuPage.Drop -> DropPanel(u, ui, game, audio)
            MenuPage.Credits -> SoundCredits(u, backend)
        }
    }
}

@Composable
internal fun PlayMenu(ui: PlayState, backend: String, game: Game, onClose: () -> Unit,
                      audio: TableAudio, onNew: () -> Unit, onHome: (() -> Unit)? = null) {
    MenuOverlay(ui, game, audio, MenuPage.Table, onClose, backend) { u, open ->
        val ready = !ui.working && ui.board != null
        val divider = Modifier.fillMaxWidth().height(u * 2).background(rule)
        val gap = Arrangement.spacedBy(u * 12)
        Spacer(Modifier.height(u * 16))
        // Keep this drawer as the return destination while browsing a record.
        Row(Modifier.fillMaxWidth().height(u * 100), horizontalArrangement = gap) {
            val detail = when {
                !ready -> "准备中"
                ui.lanSeat != null -> "终局后可用"
                ui.step == 0 -> "出牌后可用"
                else -> "本场 ${ui.step} 步"
            }
            MenuKey(u, MenuGlyph.Review, "回放与复盘", "menu-replay", detail,
                enabled = ready && ui.lanSeat == null && ui.step > 0, feedback = ButtonSound.Page) { game.replay(ui.id) }
            MenuKey(u, MenuGlyph.Book, "牌谱记录", "menu-library", "本地对局与分支",
                enabled = ready && ui.lanSeat == null, feedback = ButtonSound.Page) { game.library() }
        }
        ui.parentId?.let { parent ->
            Row(Modifier.fillMaxWidth().height(u * 68)) {
                Action(u, MenuGlyph.Fork, ui.parentAction,
                    Modifier.weight(1f).fillMaxHeight().testTag("menu-parent").semantics {
                        contentDescription = if (parent == EXAMPLE_ID) ui.parentAction
                            else "${ui.parentAction} ${recordLabel(parent)}"
                    }, enabled = ready) { game.resumeGame(parent) }
            }
        }
        Spacer(Modifier.weight(1f))
        SectionLabel(u, "快捷设置")
        Column(Modifier.fillMaxWidth().settingWell(u)) {
            AssistSetting(u, ui, game)
            Spacer(divider)
            Row(Modifier.fillMaxWidth().height(u * 78)) {
                SpeedSetting(u, ui.fast) { game.speed(it) }
            }
            Spacer(divider)
            Row(Modifier.fillMaxWidth().height(u * 72)) {
                Setting(u, MenuGlyph.Audio, "声音", if (ui.sound) "开启" else "关闭",
                    ui.sound, "option-sound", soundSwitch = true) { game.sound(it) }
            }
        }
        Spacer(Modifier.height(u * 14))
        Row(Modifier.fillMaxWidth().height(u * 78), horizontalArrangement = gap) {
            MenuKey(u, MenuGlyph.Settings, "对局设置", "menu-settings") { open(MenuPage.Settings) }
            MenuKey(u, MenuGlyph.Audio, "声音设置", "sound-settings") { open(MenuPage.Sound) }
        }
        Spacer(Modifier.weight(1f))
        Spacer(divider)
        Row(Modifier.fillMaxWidth().height(u * 82), verticalAlignment = Alignment.CenterVertically) {
            if (onHome != null) {
                Action(u, MenuGlyph.Home, "回首页", Modifier.weight(1f).fillMaxHeight().testTag("menu-home"),
                    enabled = ready, feedback = ButtonSound.Back) {
                    onClose()
                    onHome()
                }
                Spacer(Modifier.width(u * 2).height(u * 34).background(rule))
            }
            Action(u, MenuGlyph.New, "新开对局", Modifier.weight(1f).fillMaxHeight().testTag("menu-new"),
                enabled = ready, click = onNew)
        }
        Spacer(Modifier.height(u * 8))
    }
}

