package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val lobbyPaper = Brush.horizontalGradient(
    listOf(Color(0xffe5d6b6), Color(0xfffaf2df), Color(0xfff3e9d1)))
private val lobbyRule = Color(0x435f4a33)
private const val winds = "ESWN"

private fun roomNumber(id: String) = id.take(6).uppercase()
private fun roomMode(south: Boolean) = if (south) "四人南" else "四人东"

@Composable
internal fun LanLobby(
    state: LobbyState, saved: Boolean?, simple: Boolean,
    onCancel: () -> Unit, onRefresh: () -> Unit, onJoin: (LanRoom) -> Unit,
    onCreate: (Boolean) -> Unit, onLeave: () -> Unit, onAi: (Int) -> Unit, onStart: () -> Unit
) {
    // Only opening the mode picker is local to the screen. Network state and
    // the authoritative seat assignments survive Activity recreation in Game.
    var creating by rememberSaveable { mutableStateOf(false) }
    val table = state.table
    val back = if (table != null || state.joining) onLeave else onCancel
    BackHandler(onBack = uiClick(ButtonSound.Back, back))
    if (table != null) {
        WaitingRoom(table, simple, state.error, onLeave, onAi, onStart)
        return
    }
    val joining = state.joining
    LibraryPage("房间列表", "局", back, if (joining) "lan-leave" else "lan-cancel",
        if (joining) "取消加入" else "返回",
        modifier = if (creating) Modifier.clearAndSetSemantics { } else Modifier,
        tools = { u ->
            val height = maxOf(48.dp, u * 66)
            InkButton("刷新", onRefresh, Modifier.size(u * 134, height).testTag("lan-refresh"),
                enabled = !joining, labelSize = u * 26)
            Spacer(Modifier.width(u * 12))
            InkButton("创建房间", { creating = true },
                Modifier.size(u * 192, height).testTag("lan-create"),
                primary = true, enabled = !joining, labelSize = u * 26)
        }) { u ->
        Column(Modifier.fillMaxSize()) {
            val status = when {
                joining -> "正在加入房间…"
                state.error != null -> state.error
                state.rooms.isEmpty() -> "正在搜索局域网房间…"
                else -> "局域网  ·  ${state.rooms.size} 个房间"
            }
            Caption(status, u * 26, if (state.error != null) ReviewInk.vermilion else ReviewInk.brass,
                Modifier.padding(vertical = u * 12).testTag("lan-status")
                    .semantics { liveRegion = LiveRegionMode.Polite })
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).testTag("lan-list")
                .walnutFrame(u * 11, u * 9, miter = true).padding(u * 13).background(lobbyPaper)) {
                if (state.rooms.isEmpty()) {
                    EmptyRooms(minOf(u, maxHeight / 305), joining)
                } else {
                    RoomList(state.rooms, joining, u, onJoin)
                }
            }
        }
    }
    if (creating) {
        NewMatchDialog(saved, onCancel = { creating = false }, onCreate = { south ->
            creating = false
            onCreate(south)
        })
    }
}

@Composable
private fun EmptyRooms(u: Dp, joining: Boolean) {
    Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
        Row(Modifier.clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(u * 4)) {
            for (wind in winds) Tile(Face(wind.toString()), u * 65)
        }
        Spacer(Modifier.height(u * 28))
        Caption(if (joining) "正在连接房主…" else "暂未发现房间", u * 36, paperInk, strong = true)
        Spacer(Modifier.height(u * 14))
        Caption(if (joining) "返回可取消加入" else "请连接同一局域网，或创建房间等人加入。", u * 26, paperMuted)
    }
}

@Composable
private fun RoomList(rooms: List<LanRoom>, joining: Boolean, u: Dp, onJoin: (LanRoom) -> Unit) {
    val row = Modifier.fillMaxWidth().padding(horizontal = u * 35)
    val action = Modifier.width(u * 170)
    Column(Modifier.fillMaxSize()) {
        Row(row.height(u * 64), verticalAlignment = Alignment.CenterVertically) {
            Caption("房号", u * 24, paperMuted, Modifier.weight(1.1f))
            Caption("局制", u * 24, paperMuted, Modifier.weight(1f))
            Caption("人数", u * 24, paperMuted, Modifier.weight(1f))
            Spacer(action)
        }
        Spacer(Modifier.fillMaxWidth().height(u * 2).background(lobbyRule))
        LazyColumn(Modifier.fillMaxSize()) {
            items(rooms, key = { it.id }) { room ->
                val number = roomNumber(room.id)
                val full = room.count >= 4
                Row(row.padding(vertical = u * 17), verticalAlignment = Alignment.CenterVertically) {
                    Caption(number, u * 32, paperInk, Modifier.weight(1.1f), strong = true)
                    Caption(roomMode(room.south), u * 30, paperInk, Modifier.weight(1f))
                    Caption("${room.count} / 4", u * 30, paperMuted, Modifier.weight(1f))
                    InkButton(if (full) "已满" else "加入", { onJoin(room) },
                        action.height(maxOf(u * 75, 48.dp)).testTag("lan-join-${room.id}")
                            .semantics { contentDescription = if (full) "房间 $number 已满" else "加入房间 $number" },
                        enabled = !full && !joining, labelSize = u * 28, feedback = ButtonSound.Ok)
                }
                Spacer(Modifier.fillMaxWidth().height(u * 2).background(lobbyRule))
            }
        }
    }
}

@Composable
private fun WaitingRoom(
    table: LanTable, simple: Boolean, error: String?, leave: () -> Unit,
    onAi: (Int) -> Unit, start: () -> Unit
) {
    val host = table.seat == 0
    val count = table.seats.count { it != LanSeat.Empty }
    val full = count == 4
    val leaveLabel = if (host) "解散房间" else "退出房间"
    LibraryPage("房间 ${roomNumber(table.id)}", "局", leave, "lan-leave", leaveLabel,
        Modifier.testTag("lan-table"), tools = { u ->
            Caption(roomMode(table.south), u * 30, strong = true)
            Spacer(Modifier.width(u * 26))
            Caption("$count / 4", u * 30, ReviewInk.brass, Modifier.testTag("lan-count"))
        }) { u ->
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().weight(1f).walnutFrame(u * 14, u * 12, miter = true)
                .padding(u * 16), verticalAlignment = Alignment.CenterVertically) {
                table.seats.forEachIndexed { index, seat ->
                    if (index > 0) Spacer(Modifier.width(u * 2).fillMaxHeight(.68f).background(ReviewInk.rule))
                    BoxWithConstraints(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        // Reserve the full tap target first. Shrink wind tiles on short phone displays.
                        val height = maxOf(48.dp, u * 76)
                        val unit = minOf(u, (maxHeight - height).coerceAtLeast(0.dp) / 290)
                        WaitingSeat(unit, height, seat, index, table.seat, simple) { onAi(index) }
                    }
                }
            }
            Spacer(Modifier.height(u * 18))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val message = when {
                    error != null -> error
                    !host -> "等待房主开始对局"
                    full -> "四席已满，可以开始对局。"
                    else -> "等待玩家加入，或添加 AI 补齐四席。"
                }
                Caption(message, u * 25, if (error != null) ReviewInk.vermilion else ReviewInk.brass,
                    Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                val key = Modifier.width(u * 208).height(maxOf(48.dp, u * 80))
                InkButton(leaveLabel, leave, key.testTag("lan-exit"), labelSize = u * 27,
                    feedback = ButtonSound.Back)
                if (host) {
                    Spacer(Modifier.width(u * 14))
                    InkButton("开始对局", start, key.testTag("lan-start"), primary = true, enabled = full,
                        labelSize = u * 27, feedback = ButtonSound.Ok)
                }
            }
        }
    }
}

@Composable
private fun WaitingSeat(
    u: Dp, height: Dp, seat: LanSeat, index: Int, self: Int, simple: Boolean, toggle: () -> Unit
) {
    val label = when (seat) {
        LanSeat.Empty -> "等待加入"
        LanSeat.Ai -> if (simple) "向听 AI" else "Miai"
        LanSeat.Human -> when {
            index == self -> "自家"
            index == 0 -> "房主"
            else -> "玩家"
        }
    }
    Column(Modifier.testTag("lan-seat-$index"), horizontalAlignment = Alignment.CenterHorizontally) {
        Tile(Face(winds[index].toString()), u * 107)
        Spacer(Modifier.height(u * 24))
        Caption(label, u * 32, when {
            index == self -> ReviewInk.brass
            seat == LanSeat.Empty -> ReviewInk.muted
            else -> ReviewInk.ivory
        }, strong = seat != LanSeat.Empty)
        Spacer(Modifier.height(u * 23))
        if (self == 0 && seat != LanSeat.Human) {
            val action = if (seat == LanSeat.Empty) "添加 AI" else "移除 AI"
            InkButton(action, toggle, Modifier.width(u * 184).height(height).testTag("lan-ai-$index")
                .semantics { contentDescription = "${"东南西北"[index]}家$action" },
                primary = seat == LanSeat.Empty, labelSize = u * 26)
        } else {
            Box(Modifier.height(height), contentAlignment = Alignment.Center) {
                val role = when {
                    index == 0 && self == 0 -> "房主"
                    seat == LanSeat.Ai -> "AI"
                    seat == LanSeat.Human -> "已入座"
                    else -> "空席"
                }
                Caption(role, u * 25, ReviewInk.muted)
            }
        }
    }
}
