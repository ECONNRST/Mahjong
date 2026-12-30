package dev.riichi.table

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.json.JSONObject

private val railInk = Color(0xff302114)
private val railType = Color(0xffe8dfc9)

internal fun Modifier.winWalnut() = drawWithCache {
    val smoke = Brush.verticalGradient(listOf(Color(0xd20a0d09), Color(0xe4090b08), Color(0xf6090906)))
    val copper = Brush.horizontalGradient(listOf(Color(0x90876035), Color(0xc4d4bd8b), Color(0x90876035)))
    onDrawBehind {
        // Crop the bevel off the shared wood so the grain runs right to the screen edges.
        val edge = size.height * .14f
        clipRect {
            Timber.frame(drawContext.canvas.nativeCanvas, -edge, -edge,
                size.width + edge * 2, size.height + edge * 2, edge, 0f)
        }
        drawRect(smoke)
        drawRect(copper, size = Size(size.width, maxOf(1f, size.height * .018f)))
    }
}

@Composable
private fun RailLabel(text: String, size: Dp, tint: Color, bold: Boolean = false, family: FontFamily? = null) {
    BasicText(text, maxLines = 1, softWrap = false, style = TextStyle(
        fontSize = with(LocalDensity.current) { size.toSp() }, color = tint, fontFamily = family,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
}

@Composable
internal fun RailRule() {
    Spacer(Modifier.fillMaxHeight(.24f).width(1.dp).drawBehind {
        drawLine(Color(0x4bc29e67), Offset(center.x, 0f), Offset(center.x, size.height),
            maxOf(1f, size.height * .042f))
    })
}

@Composable
internal fun RailAction(
    text: String, onClick: () -> Unit, width: Dp, font: Dp,
    enabled: Boolean = true, primary: Boolean = false, highlight: Boolean = false,
    feedback: ButtonSound = if (primary) ButtonSound.Ok else ButtonSound.Tap
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val travel = keyTravel(pressed)
    // Keep the full-height touch target stationary as the face and legend sink together.
    Row(Modifier.width(width).fillMaxHeight()
        .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = uiClick(feedback, onClick))
        .drawWithCache {
            val h = size.height
            val face = Size(size.width, h * .61f)
            val radius = CornerRadius(h * .045f)
            val ivory = Brush.verticalGradient(listOf(Color(0xffffefcb), Color(0xffe6c582)),
                startY = h * .19f, endY = h * .81f)
            val inset = h * .043f
            val hairline = Stroke(maxOf(1f, h * .01f))
            onDrawWithContent {
                val down = travel.value
                if (primary) {
                    drawRoundRect(Color(0xff997445), Offset(0f, h * .23f), face, radius)
                }
                translate(top = down * h * .03f) {
                    if (primary) {
                        drawRoundRect(ivory, Offset(0f, h * .195f), face, radius)
                        drawRoundRect(Color(0x95774b20), Offset(inset, h * .195f + inset),
                            Size(face.width - 2 * inset, face.height - 2 * inset),
                            CornerRadius(h * .014f), style = hairline)
                    } else if (highlight) {
                        drawLine(Color(0xff9ce1c4), Offset(size.width * .24f, h * .79f),
                            Offset(size.width * .76f, h * .79f), h * .026f)
                    }
                    this@onDrawWithContent.drawContent()
                }
            }
        }, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        RailLabel(text, font, when {
            primary -> railInk
            !enabled -> railType.copy(alpha = .44f)
            highlight -> Color(0xff9ce1c4)
            else -> railType
        }, bold = primary)
        if (primary) {
            Spacer(Modifier.width(font))
            Canvas(Modifier.size(font * .4f, font * .72f)) {
                val tip = Offset(size.width, center.y)
                drawLine(railInk, Offset.Zero, tip, size.width * .21f)
                drawLine(railInk, tip, Offset(0f, size.height), size.width * .21f)
            }
        }
    }
}

@Composable
internal fun WinRail(
    board: JSONObject, canReview: Boolean, playing: Boolean, motion: Boolean,
    onToggle: () -> Unit, onDetails: () -> Unit, onMenu: () -> Unit, onReview: () -> Unit,
    onContinue: () -> Unit, modifier: Modifier = Modifier, onReplayHand: (() -> Unit)? = null,
    appearing: Boolean = false
) {
    BoxWithConstraints(modifier.winWalnut()) {
        val u = minOf(maxWidth / 1184, maxHeight / 83)
        val margin = maxWidth * .035f
        val done = board.optBoolean("done")
        val font = u * 24
        val key = u * (if (done) 226 else 206)
        Row(Modifier.fillMaxSize().padding(horizontal = margin), verticalAlignment = Alignment.CenterVertically) {
            // The initial skip target stays in the same corner during the
            // reveal. The static rail takes over only after the points settle.
            if (!appearing) {
                if (done && !playing) {
                    RailLabel(finalStanding(board), u * 24, Color(0xffffdb93), true)
                } else {
                    RailLabel(resultHandName(board), u * 28, Color(0xfff3ddaf), true, FontFamily.Serif)
                    Spacer(Modifier.width(u * 24))
                    RailLabel("${board.optInt("honba")} 本场", u * 21, Color(0xffccc1aa))
                }
                if (motion) {
                    Spacer(Modifier.width(u * 23))
                    RailRule()
                    RailAction(if (playing) "跳过" else "重看结算", onToggle, u * 146, font)
                }
            }
            Spacer(Modifier.weight(1f))
            RailAction("对局菜单", onMenu, u * 139, font, enabled = !appearing)
            RailRule()
            RailAction("回放与复盘", onReplayHand ?: onReview, u * 162, font,
                enabled = !appearing && (canReview || onReplayHand != null), feedback = ButtonSound.Page)
            RailRule()
            RailAction("结算明细", onDetails, u * 146, font, enabled = !appearing, feedback = ButtonSound.Page)
            Spacer(Modifier.width(u * 14))
            RailAction(if (done) "新开对局" else "下一局", onContinue, key, font,
                enabled = !appearing, primary = true)
        }
    }
}
