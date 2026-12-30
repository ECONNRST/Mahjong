package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import java.util.Locale

private val titleFace = FontFamily(Font(R.font.home_title))
private val brass = Color(0xffebc288)
private val parchment = Color(0xffffefcc)

@Composable
internal fun Home(
    ui: PlayState, game: Game, audio: TableAudio, canContinue: Boolean,
    onNew: () -> Unit, onContinue: () -> Unit, onLibrary: () -> Unit,
    onExit: () -> Unit
) {
    var panel by remember { mutableStateOf<MenuPage?>(null) }
    var exiting by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val motion = LocalTableMotion.current
    val cover = remember { Animatable(0f) }
    val open = panel
    DisposableEffect(audio, open != null || exiting) {
        audio.music.panel = open != null || exiting
        onDispose { audio.music.panel = false }
    }
    LaunchedEffect(open, closing, motion) {
        val show = open != null && !closing
        val target = if (show) 1f else 0f
        if (!motion || open == null) cover.snapTo(target)
        else cover.animateTo(target, tween(96))
        if (!show && open != null) {
            panel = null
            closing = false
        }
    }
    // A second pointer can be released before the first action reaches Game's
    // mailbox. Hold only that hand-off, never delay the first action itself.
    var sent by remember { mutableStateOf(false) }
    LaunchedEffect(sent, ui.working) {
        if (sent && !ui.working) {
            withFrameNanos { }
            sent = false
        }
    }
    fun navigate(sound: ButtonSound = ButtonSound.Tap, action: () -> Unit) {
        if (panel != null || sent || exiting) return
        sent = true
        if (ui.board != null) audio.click(sound, action) else action()
    }
    BackHandler(enabled = panel == null && !exiting) { navigate(ButtonSound.Back) { exiting = true } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The saved motion preference arrives with the first board.
        val compact = ((1.5f - maxWidth / maxHeight) * 6f).coerceIn(0f, 1f)
        GardenScene(motion && ui.board != null, compact, Modifier.matchParentSize().shadeRoom())
        // Take the old controls out of accessibility traversal immediately. Keep
        // their paint for the start of the rail's entrance, then unmount it.
        val covered by remember { derivedStateOf(structuralEqualityPolicy()) { cover.value == 1f } }
        if (open == null || (motion && !covered)) {
            val layer = if (open == null && !exiting) Modifier.testTag("home")
                else Modifier.clearAndSetSemantics {}.graphicsLayer { alpha = 1f - cover.value }
            HomeControls(ui, canContinue, layer,
                onContinue = { navigate(ButtonSound.Ok, onContinue) },
                onNew = { navigate(action = onNew) },
                onLibrary = { navigate(ButtonSound.Page, onLibrary) },
                onSettings = { navigate { panel = MenuPage.Sound } },
                onExit = { navigate { exiting = true } })
        }
        if (open != null) {
            val layer = if (closing) Modifier.clearAndSetSemantics {} else Modifier
            Box(layer.matchParentSize().graphicsLayer { alpha = if (motion) cover.value else 1f }) {
                MenuOverlay(ui, game, audio, open, onClose = {
                    if (panel != null) {
                        if (motion) closing = true else panel = null
                    }
                })
                if (closing) {
                    BackHandler { }
                    Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { } })
                }
            }
        }
        if (exiting) ExitGameDialog(canContinue, onCancel = { exiting = false }, onExit = onExit)
    }
}

@Composable
private fun HomeControls(
    ui: PlayState, canContinue: Boolean, modifier: Modifier, onContinue: () -> Unit, onNew: () -> Unit,
    onLibrary: () -> Unit, onSettings: () -> Unit, onExit: () -> Unit
) {
    BoxWithConstraints(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
        val u = minOf(maxHeight / 800f, maxWidth / 1020f)
        val margin = maxWidth * .0592f
        val width = (maxWidth * .308f).coerceIn(u * 372, u * 428)
        // Wait for the saved game before choosing the primary action.
        if (ui.board == null) {
            Box(Modifier.align(Alignment.BottomEnd).padding(end = margin, bottom = u * 57)) {
                Caption("正在准备牌桌…", u * 26, parchment)
            }
            return@BoxWithConstraints
        }
        val keys = panelProgress(Unit, HOME_ARRIVAL_MS)
        val letter = minOf(maxWidth * .0842f, u * 132)
        HomeTitle(minOf(u, maxWidth / 1200), letter, ui.opponent, keys, Modifier.align(Alignment.TopStart)
            .offset(x = maxWidth * .066f, y = maxHeight * .202f))
        HomeRack(u, ui, canContinue, keys, Modifier.align(Alignment.CenterEnd)
            .offset(x = -margin, y = -u * (if (canContinue) 20 else 16)).width(width)
            .homeArrival(keys, 32, 180, initial = .50f), onContinue, onNew, onLibrary, onSettings)
        HomeExit(u, Modifier.align(Alignment.BottomEnd).padding(end = margin, bottom = u * 14)
            .height(u * 108).homeArrival(keys, 208, 170, initial = .18f), onExit)
    }
}

// Keep the light on the table and garden. Only the edges behind the type need shading.
private fun Modifier.shadeRoom() = drawWithCache {
    val sides = Brush.horizontalGradient(0f to Color(0x590b110f), .29f to Color(0x3e11100c),
        .43f to Color.Transparent, .73f to Color.Transparent, 1f to Color(0x560b0a07))
    val sill = Brush.verticalGradient(0f to Color(0x22160d06), .28f to Color.Transparent,
        .76f to Color.Transparent, .88f to Color(0x4f070c09), 1f to Color(0x9a070c09))
    // The paper door is brightest behind the last character and subtitle.
    // Keep the shade local to the lettering, away from the lit felt.
    val lettering = Brush.radialGradient(0f to Color(0x660e0704), .42f to Color(0x560e0704),
        1f to Color.Transparent, center = Offset(size.width * .35f, size.height * .31f),
        radius = minOf(size.height * .225f, size.width * .16f).coerceAtLeast(1f))
    onDrawWithContent {
        drawContent()
        drawRect(sides)
        drawRect(sill)
        drawRect(lettering)
    }
}

@Composable
private fun HomeTitle(u: Dp, letter: Dp, opponent: String, ink: State<Float>, modifier: Modifier) {
    val p = with(LocalDensity.current) { u.toPx() }
    Column(modifier) {
        Row(Modifier.homeArrival(ink, 0, 250, u * 19), verticalAlignment = Alignment.CenterVertically) {
            BasicText("立直牌桌", Modifier.semantics { heading() }, maxLines = 1,
                style = TextStyle(fontFamily = titleFace, fontSize = with(LocalDensity.current) { letter.toSp() },
                    color = parchment, shadow = Shadow(Color(0xcc100700), Offset(p, 5 * p), 10 * p)))
            Spacer(Modifier.width(letter * .10f))
            TitleSparrow(letter, ink)
        }
        Row(Modifier.padding(start = u * 9, top = u * 12).homeArrival(ink, 86, 204, u * 12),
            verticalAlignment = Alignment.CenterVertically) {
            // A thousand-point stick is the mark underneath the brush lettering.
            Canvas(Modifier.size(letter * .91f, letter * .124f)) {
                val h = size.height
                val cap = CornerRadius(h * .26f)
                val face = Size(size.width, h * .82f)
                drawRoundRect(Color(0x99070201), Offset(0f, h * .24f), size, cap)
                drawRoundRect(Color(0xff996436), cornerRadius = cap)
                drawRoundRect(Brush.verticalGradient(listOf(Color.White, parchment, Color(0xffca9f68))),
                    size = face, cornerRadius = cap)
                val dot = Offset(size.width / 2, face.height / 2)
                drawCircle(Color(0xffffedc4), h * .31f, dot + Offset(0f, h * .05f))
                drawCircle(cinnabar, h * .285f, dot)
            }
            Spacer(Modifier.width(u * 20))
            BasicText("四人立直  ·  对手 $opponent", maxLines = 1, style = TextStyle(
                fontSize = with(LocalDensity.current) { (u * 29).toSp() },
                color = parchment, shadow = Shadow(Color.Black, Offset(0f, 2 * p), 4 * p)))
        }
    }
}

@Composable
private fun Modifier.homeAction(u: Dp, source: MutableInteractionSource, enabled: Boolean = true,
                                onClick: () -> Unit): Modifier {
    val focused by source.collectIsFocusedAsState()
    return clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button,
        onClick = onClick).then(if (focused) Modifier.border(u * 3, brass, RoundedCornerShape(u * 8)) else Modifier)
}

private fun PlayState.progressCaption(): String {
    val table = board ?: return "回到牌桌"
    val wind = "东南西北".getOrNull(table.optInt("wind"))
    val hand = "一二三四".getOrNull(table.optInt("kyoku") - 1)
    val mode = if (table.optBoolean("south")) "四人南" else "四人东"
    val round = if (wind != null && hand != null) "$mode · $wind${hand}局" else mode
    val self = table.optJSONArray("players")?.optJSONObject(0)
    if (self == null || self.isNull("score")) return round
    val points = String.format(Locale.US, "%,d", self.optInt("score"))
    return "$round · $points 点"
}

@Composable
private fun HomeRack(
    u: Dp, ui: PlayState, canContinue: Boolean, keys: State<Float>, modifier: Modifier,
    onContinue: () -> Unit, onNew: () -> Unit, onLibrary: () -> Unit, onSettings: () -> Unit
) {
    val ready = !ui.working
    val radius = u * 15
    Column(modifier.shadow(u * 18, RoundedCornerShape(radius), clip = false)
        .walnutFrame(u * 17, radius, miter = true)
        .drawBehind {
            val p = u.toPx()
            val c = drawContext.canvas.nativeCanvas
            for (x in listOf(33 * p, size.width - 33 * p)) {
                Timber.pin(c, x, 8.5f * p, 4.5f * p)
                Timber.pin(c, x, size.height - 8.5f * p, 4.5f * p)
            }
        }.padding(horizontal = u * 26).padding(top = u * 26, bottom = u * 20)) {
        val source = remember { MutableInteractionSource() }
        val down by source.collectIsPressedAsState()
        val branch = canContinue && ui.parentId != null
        Column(Modifier.fillMaxWidth().height(u * 136).alpha(if (ready) 1f else .65f)
            .testTag(if (canContinue) "home-continue" else "home-new")
            .semantics { if (branch) stateDescription = "分支对局" }
            .homeAction(u, source, ready, if (canContinue) onContinue else onNew)
            .homeArrival(keys, 54, 148, u * 8, initial = .78f)
            .walnutKey(down, primary = true),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Glyph(if (branch) MenuGlyph.Fork else MenuGlyph.Play, u * 32, cinnabar)
                Spacer(Modifier.width(u * 12))
                Caption(if (canContinue) "继续对局" else "新开对局", u * 44, paperInk, strong = true,
                    face = FontFamily.Serif)
            }
            if (canContinue) {
                val progress = remember(ui.board) { ui.progressCaption() }
                Caption(progress, u * 22, paperMuted)
            }
        }
        if (canContinue) HomeChoice(u, "home-new", MenuGlyph.New, "新开对局", ready, keys, 0,
            divider = false, onClick = onNew)
        HomeChoice(u, "home-library", MenuGlyph.Book, "牌谱记录", ready, keys, if (canContinue) 1 else 0,
            divider = canContinue, onClick = onLibrary)
        HomeChoice(u, "home-settings", MenuGlyph.Settings, "设置", true, keys,
            if (canContinue) 2 else 1, onClick = onSettings)
    }
}

@Composable
private fun HomeChoice(u: Dp, tag: String, icon: MenuGlyph, label: String, enabled: Boolean,
                       keys: State<Float>, order: Int, divider: Boolean = true, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    Row(Modifier.fillMaxWidth().height(u * 108).testTag(tag)
        .drawBehind {
            if (divider) {
                val p = u.toPx()
                val start = 20 * p
                val end = size.width - start
                drawLine(Color(0x800b130d), Offset(start, 0f), Offset(end, 0f), 2 * p)
                drawLine(Color(0x66d4b47b), Offset(start, p), Offset(end, p), p)
            }
        }.alpha(if (enabled) 1f else .6f)
        .homeAction(u, source, enabled, onClick)
        .homeArrival(keys, 106 + 55 * order, 164, u * 14, initial = .12f)
        .homePress(down)
        .padding(start = u * 25, end = u * 17), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, u * 36, brass)
        Spacer(Modifier.width(u * 20))
        Caption(label, u * 34, strong = true, face = FontFamily.Serif)
        Spacer(Modifier.weight(1f))
        Glyph(MenuGlyph.Next, u * 26, brass)
    }
}

@Composable
private fun HomeExit(u: Dp, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    Row(modifier.testTag("home-exit")
        .homeAction(u, source, onClick = onClick)
        .homePress(down).padding(horizontal = u * 8), verticalAlignment = Alignment.CenterVertically) {
        Glyph(MenuGlyph.Exit, u * 31, brass)
        Spacer(Modifier.width(u * 12))
        Caption("退出游戏", u * 26, if (down) brass else Color(0xfffff3da), strong = true)
    }
}
