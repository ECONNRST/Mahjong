package dev.riichi.table

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun AutoBanner(projection: FloatArray? = null, onStop: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Under our call stamp, above the first tiles. Widen the hit area vertically
        // on short screens without growing the wooden plaque into the rack.
        val u = minOf(maxWidth / 1640, maxHeight / 960)
        val width = u * 232
        val height = u * 62
        val target = maxOf(height, 48.dp)
        // The rack projects higher on wide phones. Keep the right edge clear
        // of the riichi stamp even during its oversized first frame.
        val tableHeight = minOf(maxHeight, maxWidth * .75f)
        val lift = (maxWidth - maxHeight * 1.6f).coerceIn(0.dp, maxHeight) * .025f
        val center = maxHeight / 2 + tableHeight * .244f - lift
        // Use the open margin outside the left wall when it is wide enough.
        val left = (projection.sideRackInset(maxWidth) - tableHeight * .056f - width)
            .coerceIn(maxWidth * .018f, maxWidth * .20f - width)
        Box(Modifier.absoluteOffset(left, center - target / 2)
            .size(width, target).testTag("auto-takeover")
            .semantics { contentDescription = "停止代打" }
            .clickable(interactionSource = interaction, indication = null,
                role = Role.Button, onClickLabel = "接手", onClick = uiClick(ButtonSound.Ok, onStop)),
            contentAlignment = Alignment.Center) {
            Row(Modifier.fillMaxWidth().height(height)
                .walnutFrame(u * 6, u * 8).padding(u * 6),
                verticalAlignment = Alignment.CenterVertically) {
                Letter("自动代打中", u * 24, Modifier.weight(1f))
                Spacer(Modifier.size(u * 12).drawBehind {
                    drawCircle(Color(0xffedb184))
                    drawCircle(Color(0xffc43223), radius = size.width * .4f)
                })
                Spacer(Modifier.width(u * 9))
                Box(Modifier.width(u * 66).fillMaxHeight().walnutKey(pressed, primary = true),
                    contentAlignment = Alignment.Center) {
                    Letter("接手", u * 25, color = Color(0xff992e20))
                }
            }
        }
    }
}
