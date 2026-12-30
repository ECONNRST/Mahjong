package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/** Waiting is local to this interruption. Only the host can give a seat to AI. */
@Composable
internal fun LanPauseDialog(
    ui: PlayState, onReplace: (Int) -> Unit, onRetry: () -> Unit, onLeave: () -> Unit
) {
    val me = ui.lanSeat ?: return
    val host = me == 0
    val offline = ui.missingSeats.sorted()
    val lost = me in offline || ui.detached || ui.reconnecting || ui.rejected
    val players = offline.joinToString("、") { seatPosition((it - me).mod(4)) }
    var waiting by rememberSaveable(ui.id, offline) { mutableStateOf(false) }
    var confirmExit by rememberSaveable(ui.id) { mutableStateOf(false) }
    val ask = host && !waiting
    val title = when {
        ui.rejected -> "无法返回对局"
        ui.detached -> "已暂离对局"
        ui.reconnecting -> "正在重新连接"
        lost -> "与房主的连接已断开"
        ask -> "是否由 AI 接替？"
        host -> "等待玩家重连"
        else -> "对局已暂停"
    }
    val status = when {
        ui.rejected -> "房间已解散或座位已由 AI 接替。"
        ui.reconnecting -> "正在向房主请求回到原座位…"
        ui.detached -> "房主保留座位期间，你可以重新连接。"
        lost -> "请检查局域网连接，再尝试重连。"
        host -> "${players}已断线，对局暂停。"
        else -> "${players}已断线，等待重连或房主处理。"
    }
    fun leave() {
        if (ui.rejected) onLeave() else confirmExit = true
    }
    BackHandler(onBack = uiClick(ButtonSound.Back) {
        if (ask) waiting = true else leave()
    })
    if (confirmExit && !ui.rejected) {
        LeaveMatchDialog(host, onCancel = { confirmExit = false }, onLeave = onLeave)
        return
    }
    val opening = panelProgress(Unit, 150)
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0x99050907))
        .testTag("lan-pause").semantics { dialog() }, contentAlignment = Alignment.Center) {
        val u = minOf(maxHeight / 800, maxWidth / 1050)
        Column(Modifier.width(u * if (host && offline.size > 1) 960 else 760)
            .panelArrival(opening, u * 16).walnutFrame(u * 17, u * 15, miter = true).padding(u * 45),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MenuSeal("局", u * 50)
                Spacer(Modifier.width(u * 16))
                Caption(title, u * 39, modifier = Modifier.semantics { heading() },
                    strong = true, face = FontFamily.Serif)
            }
            Spacer(Modifier.height(u * 27))
            Caption(status, u * 28, modifier = Modifier.testTag("lan-pause-status")
                .semantics { liveRegion = LiveRegionMode.Polite })
            if (host) {
                Spacer(Modifier.height(u * 12))
                Caption("AI 接替后，原玩家本场无法再回座。", u * 25, Color(0xffefbd83))
            }
            Spacer(Modifier.height(u * 30))
            Row(Modifier.fillMaxWidth().keySeat(u), horizontalArrangement = Arrangement.spacedBy(u * 12)) {
                val button = Modifier.weight(1f).height(maxOf(48.dp, u * 92))
                if (ask) {
                    InkButton("否，等待重连", { waiting = true }, button.testTag("lan-pause-wait"),
                        primary = true, labelSize = u * 29)
                } else {
                    val exit = if (host) "解散房间" else if (ui.rejected) "回首页" else "离开对局"
                    InkButton(exit, ::leave, button.testTag("lan-pause-leave"), labelSize = u * 29,
                        feedback = ButtonSound.Back)
                }
                if (host) {
                    for (seat in offline) key(seat) {
                        val label = if (offline.size == 1) "使用 AI" else "AI 接替${seatPosition(seat)}"
                        InkButton(label, { onReplace(seat) }, button.testTag("lan-pause-ai-$seat"),
                            labelSize = u * 29, feedback = ButtonSound.Ok)
                    }
                } else if (lost && !ui.rejected) {
                    InkButton(if (ui.reconnecting) "重连中…" else "重新连接", onRetry,
                        button.testTag("lan-pause-retry"), primary = true, enabled = !ui.reconnecting,
                        labelSize = u * 29, feedback = ButtonSound.Ok)
                }
            }
        }
    }
}
