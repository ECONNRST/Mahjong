package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject
import kotlin.math.roundToLong

// Spend time where a viewer can actually read a tile or a result. At 4x
// a call can still finish before another one, even on very short batches.
internal fun ReplayFrame.dwellMs(speed: Float): Long {
    val events = board.eventsFor(0)
    val last = events.optJSONObject(events.length() - 1)?.optString("type")
    val wait = when {
        board.settled() -> 3100
        events.length() <= 3 -> 1160
        last in listOf("chi", "pon", "ankan", "kakan", "daiminkan", "reach") -> 1050
        board.needsPlayer() -> 980
        last == "dahai" -> 530
        else -> 655
    }
    return (wait / speed).roundToLong().coerceAtLeast(180)
}

private val deepFelt = Color(0xff12251f)
private val gold = Color(0xffffd695)
private val jade = Color(0xff9ce1c4)

private fun handName(board: JSONObject): String {
    val round = "东南西北"[board.getInt("wind") % 4]
    val index = "一二三四"[board.getInt("kyoku") - 1]
    val honba = board.getInt("honba")
    return "$round${index}局" + if (honba == 0) "" else "  $honba 本场"
}

internal data class BranchPosition(
    val turn: String, val seat: String, val context: String, val tile: String?,
    val incoming: Boolean, val choice: String
)

/** Use only the player's view before the decision, even when the answer has
 * already been revealed. A declaration and its following cut are distinct. */
internal fun branchPosition(board: JSONObject): BranchPosition {
    val moment = reviewMoment(board)
    val self = board.optJSONArray("players")?.optJSONObject(0)
    val declaring = self?.optBoolean("stage") == true
    val dealer = board.optInt("oya", -1)
    val seat = buildString {
        if (dealer in 0..3) append("座风 " + "东南西北"[(-dealer) and 3]) else append("自家")
        if (!declaring && self?.optBoolean("riichi") == true) append(" · 已立直")
    }
    val actions = board.actions()
    val types = (0 until actions.length()).mapTo(mutableSetOf()) {
        actions.getJSONObject(it).optString("type")
    }
    val events = board.optJSONArray("events")?.optJSONArray(0)
    val play = events?.let {
        for (i in it.length() - 1 downTo 0) {
            val event = it.optJSONObject(i) ?: continue
            when (event.optString("type")) {
                "dora", "reach_accepted" -> continue
                else -> return@let event
            }
        }
        null
    }
    val actor = play?.optInt("actor", -1) ?: -1
    val kind = play?.optString("type")
    val reply = actor in 1..3 && "dahai" !in types
    // On a response the public turn count belongs to the discarder.
    val turn = (if (reply) seatPosition(actor) else "") + "第 ${moment.turn} 巡"
    val called = actor == 0 && (kind == "chi" || kind == "pon") && "dahai" in types
    val tile = if (called) play?.optString("pai")?.takeUnless {
        it.isBlank() || it == "?" || it == "null"
    } else moment.tile
    val context = when {
        declaring -> "自家已宣言立直"
        called -> {
            val verb = if (kind == "chi") "吃" else "碰"
            val from = play?.optInt("target", -1) ?: -1
            if (tile != null && from in 1..3) "自家已$verb${seatPosition(from)}的" else "自家已${verb}牌"
        }
        else -> moment.context
    }
    // Only name a single optional move. Never privilege
    // one of several offers, or infer anything from their order.
    val offer = (types - "dahai" - "none").singleOrNull()
    val choice = when {
        declaring -> "待切立直牌"
        called || types == setOf("dahai") -> "待切牌"
        offer == "hora" && !reply -> "可自摸"
        offer == "hora" && (kind == "kakan" || kind == "ankan") -> "可抢杠"
        offer == "hora" -> "可荣和"
        reply -> "待回应"
        offer == "reach" -> "可立直"
        offer == "ankan" || offer == "kakan" -> "可开杠"
        else -> "待选择"
    }
    return BranchPosition(turn, seat, context, tile, reply, choice)
}

@Composable
internal fun BranchConfirmation(
    board: JSONObject, source: Long, cancel: () -> Unit, confirm: () -> Unit
) {
    val dismiss = uiClick(ButtonSound.Back, cancel)
    BackHandler(onBack = dismiss)
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0x99020e0b))
        .pointerInput(dismiss) { detectTapGestures { dismiss() } },
        contentAlignment = Alignment.Center) {
        val u = minOf(maxWidth / 1080, maxHeight / 730)
        val round = remember(board) { handName(board) }
        val position = remember(board) { branchPosition(board) }
        Column(Modifier.width(u * 748).testTag("fork-prompt")
            .panelArrival(panelProgress(board, 160), u * 12)
            .pointerInput(Unit) { detectTapGestures { } }
            .drawBehind { Timber.frame(drawContext.canvas.nativeCanvas, 0f, 0f, size.width,
                size.height, u.toPx() * 11, u.toPx() * 16, true) }
            .padding(u * 11)
            .background(Brush.verticalGradient(listOf(Color(0xff204037), deepFelt)))
            .padding(horizontal = u * 36, vertical = u * 32)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Letter("从这里续打？", u * 45)
                Spacer(Modifier.weight(1f))
                Letter(if (source == EXAMPLE_ID) "示例牌谱" else "原局 ${recordLabel(source)}", u * 26, color = gold)
            }
            Spacer(Modifier.height(u * 24))
            Row(Modifier.fillMaxWidth().testTag("fork-round")
                .background(Color(0x64000b08), RoundedCornerShape(u * 9))
                .padding(vertical = u * 17, horizontal = u * 22),
                verticalAlignment = Alignment.CenterVertically) {
                Letter(round, u * 30, color = gold)
                Spacer(Modifier.weight(1f))
                Letter(position.turn, u * 26)
                Spacer(Modifier.weight(1f))
                Letter(position.seat, u * 26, color = jade)
            }
            Spacer(Modifier.height(u * 17))
            Row(Modifier.fillMaxWidth().height(u * 66).testTag("fork-position")
                .semantics(mergeDescendants = true) {
                    val face = position.tile?.let { tileName(it) }.orEmpty()
                    contentDescription = "${position.context}$face，${position.choice}"
                }, verticalAlignment = Alignment.CenterVertically) {
                Letter(position.context, u * 31)
                position.tile?.let {
                    Spacer(Modifier.width(u * 12))
                    Tile(Face(it, position.incoming), u * 43)
                }
                Letter("·", u * 30, Modifier.padding(horizontal = u * 17), color = gold)
                Letter(position.choice, u * 30)
            }
            Spacer(Modifier.height(u * 7))
            Letter("分支沿用原牌山，保留原局和当前进度。", u * 26, color = Color(0xffcedbd3))
            Spacer(Modifier.height(u * 30))
            Row(Modifier.fillMaxWidth().height(u * 89), horizontalArrangement = Arrangement.spacedBy(u * 14)) {
                InkButton("取消", cancel, Modifier.weight(1f).fillMaxHeight().testTag("fork-cancel"),
                    feedback = ButtonSound.Back)
                InkButton("开始续打", confirm,
                    Modifier.weight(1.65f).fillMaxHeight().testTag("fork-confirm"), primary = true,
                    feedback = ButtonSound.None) // The created branch confirms with its own seal.
            }
        }
    }
}

@Composable
internal fun BoxWithConstraintsScope.BranchBadge(
    parentAction: String, created: Boolean = false, openMenu: () -> Unit
) {
    // A confirmation belongs on the branch itself. The space above the
    // centre dial may already contain three rows of the dealer's discards.
    val h = minOf(maxHeight * .065f, maxWidth * .039f)
    val spread by animateFloatAsState(if (created) 1f else 0f,
        tween(if (LocalTableMotion.current) 180 else 0), label = "receipt")
    val width = h * (2.08f + 2.58f * spread)
    Box(Modifier.absoluteOffset(maxWidth * .76f - width / 2, maxHeight * .075f)
        .size(width, h * 1.32f)
        .testTag("branch-badge")
        .semantics {
            contentDescription = (if (created) "已续打，原局已保留，" else "") +
                "续打分支，打开菜单可$parentAction"
        }
        .clickable(role = Role.Button, onClick = uiClick(action = openMenu))
        .padding(vertical = h * .16f)
        .drawBehind {
            Timber.frame(drawContext.canvas.nativeCanvas, 0f, 0f, size.width, size.height,
                size.height * .068f, size.height * .12f)
            Timber.well(drawContext.canvas.nativeCanvas, size.height * .075f, size.height * .075f,
                size.width - size.height * .15f, size.height * .85f, size.height * .09f, true)
        }, contentAlignment = Alignment.Center) {
        Letter(if (created && spread > .92f) "已续打 · 原局保留" else "分支", h * .44f, color = gold)
    }
}

@Composable
internal fun BoxWithConstraintsScope.HistoryNotice(message: String, dismiss: () -> Unit) {
    val u = minOf(maxHeight / 810, maxWidth / 1250)
    Box(Modifier.align(Alignment.TopCenter).padding(top = maxHeight * .128f)
        .panelArrival(panelProgress(message, 120), u * -8)
        .background(Color(0xf30c211c), RoundedCornerShape(u * 10))
        .clickable(onClick = uiClick(ButtonSound.Back, dismiss))
        .padding(horizontal = u * 26, vertical = u * 15)) {
        Letter(message, u * 28, color = gold, lines = 2)
    }
    LaunchedEffect(message) {
        delay(2200)
        dismiss()
    }
}

@Composable
internal fun PlaybackResult(board: JSONObject, opponent: String) {
    val result = board.getJSONObject("result")
    val summary = remember(board, opponent) {
        val wins = result.getJSONArray("wins")
        if (wins.length() == 0) result.optString("reason").ifBlank { "流局" }
        else List(wins.length()) { index ->
            val winner = wins.getJSONObject(index)
            val actor = winner.getInt("actor")
            val who = board.playerName(actor, opponent)
            val kind = if (actor == winner.getInt("target")) "自摸" else "荣和"
            val han = winner.optInt("han")
            "$who $kind" + if (han > 0) " $han 番" else ""
        }.joinToString("\n")
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xb303100c))) {
        SeatScores(board, opponent, { 2150f }, Modifier.fillMaxSize())
        val u = minOf(maxWidth / 1500, maxHeight / 880)
        Column(Modifier.align(Alignment.Center).widthIn(max = maxWidth * .35f)
            .background(Color(0xf610251e), RoundedCornerShape(8.dp)).padding(u * 16),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Letter(handName(board) + if (board.optBoolean("done")) " · 终局" else " · 结算", u * 34, color = gold)
            Spacer(Modifier.height(u * 10))
            Letter(summary, u * 30, lines = 3)
        }
    }
}
