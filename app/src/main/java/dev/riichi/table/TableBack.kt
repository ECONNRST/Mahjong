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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Place in the viewport, outside moving panels and scrolling content. */
@Composable
internal fun BoxScope.TableBack(onBack: () -> Unit, tag: String, label: String = "返回") {
    BoxWithConstraints(Modifier.matchParentSize().windowInsetsPadding(WindowInsets.displayCutout)) {
        val u = minOf(maxWidth / 1280, maxHeight / 800)
        val height = maxOf(u * 64, 48.dp)
        TableBackKey(onBack, tag, height, Modifier.align(Alignment.TopEnd)
            .padding(end = u * 24, top = u * 16).size(height * 2, height), label)
    }
}

@Composable
internal fun TableBackKey(
    onBack: () -> Unit, tag: String, height: Dp, modifier: Modifier,
    label: String = "返回", showText: Boolean = true
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    // The rim belongs to the hit area. Only the green face moves on press.
    Box(modifier.testTag(tag).semantics { contentDescription = label }
        .clickable(interactionSource = source, indication = null, role = Role.Button,
            onClick = uiClick(ButtonSound.Back, onBack))
        .keySeat(height / 96)) {
        Row(Modifier.fillMaxSize().walnutKey(pressed), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            Glyph(MenuGlyph.Back, height * (if (showText) .42f else .54f), Color(0xffedc38f))
            if (showText) {
                Spacer(Modifier.width(height * .11f))
                Caption("返回", height * .38f, strong = true)
            }
        }
    }
}
