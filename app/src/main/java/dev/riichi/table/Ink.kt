package dev.riichi.table

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal fun tileName(tile: String): String {
    if (tile.length == 1) return "东南西北白发中".getOrNull("ESWNPFC".indexOf(tile[0]))?.toString() ?: tile
    val rank = tile.firstOrNull()?.digitToIntOrNull() ?: return tile
    val suit = "万筒索".getOrNull("mps".indexOf(tile[1])) ?: return tile
    return (if (tile.endsWith('r')) "赤" else "") + "〇一二三四五六七八九"[rank] + suit
}

fun actionName(action: JSONObject): String {
    val tile = tileName(action.optString("pai"))
    val group = action.optJSONArray("consumed")?.let { cards ->
        List(cards.length()) { tileName(cards.getString(it)) }
    }.orEmpty()
    return when (action.getString("type")) {
        "dahai" -> if (action.optBoolean("tsumogiri")) "摸切$tile" else "切$tile"
        "chi" -> "吃 " + group.joinToString(" ")
        "pon" -> "碰$tile"
        "daiminkan" -> "明杠$tile"
        "ankan" -> "暗杠" + group.firstOrNull().orEmpty()
        "kakan" -> "加杠$tile"
        "reach" -> "立直"
        "hora" -> if (action.optInt("target") == action.optInt("actor")) "自摸" else "荣和"
        "ryukyoku" -> "九种九牌"
        "none" -> "过"
        else -> action.optString("type")
    }
}

@Composable
internal fun Letter(text: String, size: Dp, modifier: Modifier = Modifier, color: Color = Color(0xfffbf4df), lines: Int = 1) {
    BasicText(text, modifier, maxLines = lines, overflow = TextOverflow.Ellipsis,
        style = TextStyle(fontSize = with(LocalDensity.current) { size.toSp() }, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center, color = color, shadow = if (color == inkOnIvory) null else Shadow(Color(0x85050f0d), Offset(0f, 1.5f), 2f)))
}

// The click target stays fixed. Only the keytop and its legend travel, even
// when a press starts or ends during the previous release animation.
@Composable
internal fun keyTravel(pressed: Boolean): State<Float> {
    val target = if (pressed) 1f else 0f
    if (!LocalTableMotion.current) return rememberUpdatedState(target)
    return animateFloatAsState(target,
        tween(if (pressed) 56 else 108, easing = LinearOutSlowInEasing), label = "key travel")
}

@Composable
internal fun Modifier.pressInk(pressed: Boolean, depth: Float = .045f): Modifier {
    val travel = keyTravel(pressed)
    return graphicsLayer {
        val fraction = travel.value
        scaleX = 1f - depth.coerceIn(0f, .03f) * fraction
        scaleY = scaleX
        translationY = size.height * .025f * fraction
    }
}

internal fun Modifier.walnutFrame(
    rim: Dp, radius: Dp = 6.dp, miter: Boolean = false, glass: Boolean = false
): Modifier = drawBehind {
    if (size.minDimension <= 0f) return@drawBehind
    val canvas = drawContext.canvas.nativeCanvas
    val border = rim.toPx().coerceIn(0f, size.minDimension * .30f)
    val corner = radius.toPx().coerceIn(0f, size.minDimension * .5f)
    Timber.frame(canvas, 0f, 0f, size.width, size.height, border, corner, miter)
    Timber.well(canvas, border, border, size.width - 2 * border,
        size.height - 2 * border, corner * .56f, glass)
}

private val inkOnIvory = Color(0xff1d2b26)

@Composable
internal fun Modifier.walnutKey(pressed: Boolean, primary: Boolean = false): Modifier {
    val travel = keyTravel(pressed)
    return drawWithContent {
        if (size.minDimension <= 0f) return@drawWithContent
        val p = travel.value
        val radius = minOf(size.minDimension * .122f, 7.dp.toPx())
        Timber.key(drawContext.canvas.nativeCanvas, 0f, 0f, size.width, size.height, radius, primary, p)
        translate(top = size.height * (-.04f + .055f * p)) {
            this@drawWithContent.drawContent()
        }
    }
}

internal val LocalTableAudio = staticCompositionLocalOf<TableAudio?> { null }

/** Wrap the accepted Compose action, including keyboard and accessibility clicks. */
@Composable
internal fun uiClick(feedback: ButtonSound = ButtonSound.Tap, action: () -> Unit): () -> Unit {
    val audio = LocalTableAudio.current
    if (audio == null || feedback == ButtonSound.None) return action
    return { audio.click(feedback, action) }
}

@Composable
fun InkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
              primary: Boolean = false, enabled: Boolean = true, labelSize: Dp? = null,
              feedback: ButtonSound = ButtonSound.Tap) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    BoxWithConstraints(
        modifier.defaultMinSize(72.dp, 38.dp).alpha(if (enabled) 1f else .48f)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled,
                role = Role.Button, onClick = uiClick(feedback, onClick))
            .walnutKey(pressed, primary), contentAlignment = Alignment.Center
    ) {
        val font = minOf(maxHeight * .46f, maxWidth * .78f / text.length.coerceAtLeast(1),
            labelSize ?: minOf(maxHeight * .414f, 32.dp))
        Letter(text, font, color = if (primary) inkOnIvory else Color(0xfffbf4df))
    }
}
