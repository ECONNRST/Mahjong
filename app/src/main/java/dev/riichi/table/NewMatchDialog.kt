package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The mode belongs to the room. Only a full table may start a new game.
@Composable
internal fun NewMatchDialog(saved: Boolean?, onCancel: () -> Unit, onCreate: (south: Boolean) -> Unit) {
    var south by rememberSaveable { mutableStateOf(false) }
    MatchPrompt("new-match", "创建房间", "创建", onCancel, { onCreate(south) }) { u ->
        Row(Modifier.fillMaxWidth().height(u * 134).selectableGroup().keySeat(u),
            horizontalArrangement = Arrangement.spacedBy(u * 12)) {
            MatchMode(u, "east", "四人东", "东风战", !south) { south = false }
            MatchMode(u, "south", "四人南", "半庄战", south) { south = true }
        }
        if (saved != null) {
            Spacer(Modifier.height(u * 24))
            Caption(if (saved) "本场会自动保存到「牌谱记录」。" else "本场尚未操作，也没加书签，不会保存。",
                u * 26, if (saved) Color(0xfffff3da) else Color(0xffefbd83))
        }
    }
}

@Composable
private fun RowScope.MatchMode(u: Dp, tag: String, name: String, description: String,
                               selected: Boolean, choose: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    val audio = LocalTableAudio.current
    Box(Modifier.weight(1f).fillMaxHeight().testTag("new-match-$tag")
        .selectable(selected, interactionSource = source, indication = null, role = Role.RadioButton) {
            if (!selected) {
                choose()
                audio?.button(ButtonSound.Tap)
            }
        }
        .walnutKey(down, primary = selected), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Caption(name, u * 35, if (selected) paperInk else Color(0xfffff3da), strong = true,
                face = FontFamily.Serif)
            Caption(description, u * 23, if (selected) paperMuted else Color(0xffefbd83))
        }
        if (selected) {
            Canvas(Modifier.align(Alignment.CenterStart).padding(start = u * 25).size(u * 32)) {
                val d = size.width
                drawCircle(Color(0xff1d614e))
                val joint = Offset(d * .43f, d * .68f)
                drawLine(Color.White, Offset(d * .24f, d * .49f), joint, d * .09f, StrokeCap.Round)
                drawLine(Color.White, joint, Offset(d * .76f, d * .33f), d * .09f, StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun ExitGameDialog(canContinue: Boolean, onCancel: () -> Unit, onExit: () -> Unit) {
    MatchPrompt("home-exit", "退出游戏？", "退出游戏", onCancel, onExit) { u ->
        if (canContinue) Caption("当前对局可从首页继续。", u * 26)
    }
}

@Composable
private fun MatchPrompt(tag: String, title: String, confirm: String, onCancel: () -> Unit,
                        onConfirm: () -> Unit, onDetach: (() -> Unit)? = null,
                        body: @Composable ColumnScope.(Dp) -> Unit) {
    val opening = panelProgress(Unit, 150)
    var sent by remember { mutableStateOf(false) }
    fun finish(action: () -> Unit) {
        if (sent) return
        sent = true
        action()
    }
    val cancel by rememberUpdatedState(uiClick(ButtonSound.Back, onCancel))
    val accept = uiClick(ButtonSound.Ok, onConfirm)
    BackHandler { finish(cancel) }
    BoxWithConstraints(Modifier.fillMaxSize().semantics { dialog() }, contentAlignment = Alignment.Center) {
        val u = minOf(maxHeight / 800f, maxWidth / 1050f)
        Box(Modifier.matchParentSize().background(Color(0x99050907))
            .pointerInput(Unit) { detectTapGestures { finish(cancel) } })
        Column(Modifier.width(u * 680).panelArrival(opening, u * 16)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .walnutFrame(u * 17, u * 15, miter = true).padding(u * 45),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MenuSeal("局", u * 50)
                Spacer(Modifier.width(u * 16))
                Caption(title, u * 39, modifier = Modifier.semantics { heading() },
                    strong = true, face = FontFamily.Serif)
            }
            Spacer(Modifier.height(u * 28))
            body(u)
            Spacer(Modifier.height(u * 30))
            Row(Modifier.fillMaxWidth().keySeat(u), horizontalArrangement = Arrangement.spacedBy(u * 12)) {
                val key = Modifier.weight(1f).height(maxOf(48.dp, u * 92))
                InkButton("取消", { finish(cancel) }, key.testTag("$tag-cancel"), labelSize = u * 30,
                    feedback = ButtonSound.None)
                if (onDetach != null) {
                    InkButton("暂离", { finish(onDetach) }, key.testTag("$tag-detach"),
                        labelSize = u * 30, feedback = ButtonSound.Back)
                }
                InkButton(confirm, { finish(accept) }, key.testTag("$tag-confirm"), primary = true,
                    labelSize = u * 30, feedback = ButtonSound.None)
            }
        }
    }
}

@Composable
internal fun LeaveMatchDialog(
    host: Boolean, onCancel: () -> Unit, onDetach: (() -> Unit)? = null, onLeave: () -> Unit
) {
    MatchPrompt("lan-quit", if (host) "解散房间？" else "离开对局？", if (host) "解散" else "离开",
        onCancel, onLeave, onDetach) { u ->
        if (host) {
            Caption("解散后其他玩家无法重连，本机可续打。", u * 25)
        } else {
            if (onDetach != null) {
                Caption("暂离会暂停对局，房主可等待或改用 AI。", u * 25)
                Spacer(Modifier.height(u * 10))
            }
            Caption("离开后无法回座，本机不保存本场。", u * 25)
        }
    }
}
