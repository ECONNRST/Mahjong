package dev.riichi.table

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Canvas as ResultCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private const val WINDS = "东南西北"
private const val PAPER = 0xffefe5cc.toInt()
private const val GOLD = 0xffffdb93.toInt()
private const val SEAL = 0xffaf4130.toInt()
private const val WHITE = 0xfffff3da.toInt()
private const val MUTED = 0xffc7d2c6.toInt()
private const val LOSS = 0xffffa18b.toInt()
private fun points(value: Int) = String.format(Locale.US, "%,d", value)
private fun change(value: Int) = if (value > 0) "+${points(value)}" else points(value)
private fun breakdown(w: JSONObject): String {
    val han = w.getInt("han")
    val fu = w.getInt("fu")
    val yakuman = w.optBoolean("yakuman")
    val limit = winLimit(han, fu, yakuman).second
    if (yakuman) return limit
    return listOf(limit, "$han 番", "$fu 符").filter { it.isNotEmpty() }.joinToString("   ")
}

private fun JSONArray.tiles() = List(length()) { getString(it) }

internal fun atlasSlot(tile: String): Int = when (tile) {
    "5mr" -> 27
    "5pr" -> 36
    "5sr" -> 37
    else -> if (tile.length == 1) 28 + "ESWNPCF".indexOf(tile[0])
            else "mps".indexOf(tile[1]) * 9 + (tile[0] - '1')
}

private data class Group(
    val tiles: List<String>, val sideways: Int = -1, val added: String? = null,
    val concealedKan: Boolean = false
)

private data class WinningHand(
    val concealed: List<String>, val pai: String, val melds: List<Group>,
    val dora: List<String>, val ura: List<String>
)

// Same source positions as the physical rack. Keep red copies distinct when
// separating the additional tile from a sorted upgraded pon.
private fun openGroup(meld: JSONObject, seat: Int, events: JSONArray?): Group {
    val kind = meld.optString("type")
    val original = meld.getJSONArray("tiles").tiles()
    if (kind == "ankan" && original.size == 4) {
        val tiles = original.sortedByDescending { it.endsWith('r') }.toMutableList()
        val first = tiles[0]
        tiles[0] = tiles[1]
        tiles[1] = first
        return Group(tiles, concealedKan = true)
    }
    val called = meld.optString("called")
    val position = when ((meld.optInt("target", seat) - seat + 4) % 4) {
        3 -> 0
        2 -> 1
        1 -> if (kind == "daiminkan") 3 else 2
        else -> return Group(original)
    }
    val tiles = original.toMutableList()
    if (!tiles.remove(called)) return Group(original)
    val added = if (kind == "kakan") {
        val copy = ((events?.length() ?: 0) - 1 downTo 0).firstNotNullOfOrNull { i ->
            val ev = events?.optJSONObject(i) ?: return@firstNotNullOfOrNull null
            if (ev.optString("type") == "kakan" && ev.optInt("actor", -1) == seat)
                ev.optString("pai").takeIf { it in tiles } else null
        } ?: tiles.distinct().singleOrNull() ?: return Group(original)
        tiles.remove(copy)
        copy
    } else null
    if (position > tiles.size) return Group(original)
    tiles.add(position, called)
    return Group(tiles, position, added)
}

private fun winningHand(board: JSONObject, win: JSONObject): WinningHand? {
    val concealed = win.optJSONArray("hand")?.tiles() ?: return null
    if (concealed.isEmpty() || win.isNull("pai")) return null
    val seat = win.getInt("actor")
    val melds = board.getJSONArray("players").getJSONObject(seat).getJSONArray("melds")
    val events = board.optJSONArray("events")?.optJSONArray(0)
    val groups = List(melds.length()) { openGroup(melds.getJSONObject(melds.length() - 1 - it), seat, events) }
    return WinningHand(concealed, win.getString("pai"), groups, board.optJSONArray("dora")?.tiles().orEmpty(),
        win.optJSONArray("ura")?.tiles().orEmpty())
}

private data class RoundReport(
    val heading: String, val winner: String, val seat: String, val amount: String,
    val payment: String, val limit: String, val yaku: List<String>,
    val hand: WinningHand?, val title: String, val summary: String, val carry: String = ""
)

private fun describeRound(board: JSONObject, result: JSONObject, win: JSONObject?, opponent: String): RoundReport {
    val dealer = board.getInt("oya")
    val honba = board.getInt("honba")
    fun wind(seat: Int) = WINDS[(seat - dealer + 4) % 4]
    fun name(seat: Int) = board.playerName(seat, opponent)
    fun player(seat: Int) = "${wind(seat)}家 · ${name(seat)}"
    val heading = "${resultHandName(board)}   $honba 本场"
    val net = result.getJSONArray("deltas")
    if (win == null) {
        val reason = result.optString("reason").ifEmpty { "流局" }
        val draw = result.optJSONArray("drawDeltas")
        val finalPot = result.optJSONArray("finalDeposits")
        val recipient = (0..3).firstOrNull { (finalPot?.optInt(it) ?: 0) > 0 }
        val sticks = result.optInt("depositsBefore") + (0..3).sumOf { result.optJSONArray("riichiPaid")?.optInt(it) ?: 0 }
        val supplement = when {
            recipient != null -> "${player(recipient)} 收取剩余供托 ${points(finalPot!!.getInt(recipient))} 点"
            sticks > 0 && !board.optBoolean("done") -> "供托 ${points(sticks)} 点带入下一局"
            else -> ""
        }
        val payment = when {
            draw == null -> ""
            (0..3).none { draw.optInt(it) != 0 } -> "四家流局收支均为 0 点"
            else -> (0..3).filter { draw.optInt(it) != 0 }.joinToString("     ") {
                "${wind(it)}家 ${change(draw.optInt(it))}"
            }
        }
        val amount = change(net.getInt(0))
        return RoundReport(heading, reason, "", amount, payment, "", emptyList(), null,
            "流局", "$heading，$reason，自家本局 $amount 点，$payment，$supplement", carry = supplement)
    }
    val actor = win.getInt("actor")
    val target = win.getInt("target")
    val tsumo = target == actor
    val share = win.optJSONArray("deltas")?.takeIf { it.length() == 4 && !win.isNull("deposits") }
    val pot = win.optInt("deposits")
    // hora shares already include honba. The winner's share also includes the
    // pot, whereas a seat's net hand change can include its own riichi payment.
    val amount = if (share != null) points(share.getInt(actor) - pot) else change(net.getInt(actor))
    val payers = (0..3).filter { (share?.optInt(it) ?: 0) < 0 }
    val children = payers.filter { it != dealer }
    val payment = when {
        !tsumo && payers.size <= 1 && (payers.isEmpty() || payers[0] == target) -> "${player(target)} 放铳"
        tsumo && payers.size == 3 && payers.map { share!!.getInt(it) }.distinct().size == 1 ->
            "三家各付 ${points(-share!!.getInt(payers[0]))} 点"
        tsumo && share != null && dealer in payers && children.size == 2 &&
            share.getInt(children[0]) == share.getInt(children[1]) ->
            "庄家付 ${points(-share.getInt(dealer))}   ·   另两家各付 ${points(-share.getInt(children[0]))}"
        payers.isNotEmpty() -> payers.joinToString("   ") { "${wind(it)}家付 ${points(-share!!.getInt(it))}" }
        else -> "自摸"
    }
    val payer = if (!tsumo && payers.any { it != target }) "${wind(target)}家放铳  ·  $payment" else payment
    val seat = if (actor == dealer) "庄家" else "${wind(actor)}家"
    val type = if (tsumo) "自摸" else "荣和"
    val yaku = scoredYaku(win, board)
    val limit = breakdown(win)
    val hand = winningHand(board, win)
    val summary = buildString {
        append("$heading，${player(actor)} 和牌，$type，$limit，${yaku.joinToString()}，")
        append(if (share == null) "本局净增减" else "和牌点")
        append(" $amount 点，$payer")
        if (pot > 0) append("，供托 ${points(pot)} 点")
        if (hand != null) {
            append("，和牌 ${tileName(hand.pai)}，")
            append(hand.concealed.joinToString(" ", transform = ::tileName))
            hand.melds.forEach { group ->
                append("，" + group.tiles.joinToString(" ", transform = ::tileName))
                group.added?.let { append(" " + tileName(it)) }
            }
            if (hand.dora.isNotEmpty()) append("，宝牌指示 " + hand.dora.joinToString(" ", transform = ::tileName))
            if (hand.ura.isNotEmpty()) append("，里宝牌指示 " + hand.ura.joinToString(" ", transform = ::tileName))
        }
    }
    val extra = buildList {
        if (share == null) add("本局净变动")
        if (honba > 0 && result.getJSONArray("wins").length() == 1) add("含本场")
        if (pot > 0) add("供托 +${points(pot)}")
    }
    return RoundReport(heading, name(actor), seat, amount, payer, limit, yaku, hand, type, summary,
        extra.joinToString("   "))
}

@Composable
internal fun ResultDetails(
    board: JSONObject, opponent: String, canReview: Boolean,
    onReview: () -> Unit, onContinue: () -> Unit, onMenu: () -> Unit, onSeats: () -> Unit,
    audio: TableAudio?, voiceEnabled: Boolean, archived: Boolean = false,
    selection: SettlementSelection = remember(board) { SettlementSelection() },
) {
    val result = board.optJSONObject("result") ?: return
    val wins = result.getJSONArray("wins")
    val selected = selection.winner.coerceIn(0, maxOf(0, wins.length() - 1))
    val draw = wins.length() == 0
    val readingSeat = if (draw) 0 else wins.getJSONObject(selected).optInt("actor", -1)
    val report = remember(result, selected, opponent) {
        describeRound(board, result, wins.optJSONObject(selected), opponent)
    }
    val cues = remember(result, selected) {
        wins.optJSONObject(selected)?.let { readingCues(board, it) }.orEmpty()
            .filter { it.label in AudioBank.readings.first() }
    }
    val labels = remember(cues, draw) { if (draw) listOf("流局") else cues.map { it.label } }
    var spoken by remember(selected, result, voiceEnabled) { mutableStateOf<ReadingCue?>(null) }
    var reading by remember(selected, result, voiceEnabled) { mutableStateOf(false) }
    fun stopReading() {
        reading = false
        spoken = null
        audio?.stopReading()
    }
    fun leave(action: () -> Unit): () -> Unit = {
        // Journal and model work may delay the next screen.
        stopReading()
        action()
    }
    LaunchedEffect(reading, labels, selected, readingSeat, voiceEnabled) {
        if (reading && voiceEnabled) {
            try {
                audio?.read(labels, readingSeat) { label -> spoken = cues.firstOrNull { it.label == label } }
            } finally {
                spoken = null
                reading = false
            }
        }
    }
    val resources = LocalContext.current.resources
    val art = remember(resources) {
        SettlementArt(resources.getFont(R.font.hud_score), resources.getFont(R.font.hud_ink))
    }
    val atlas = remember(resources, report.hand != null) {
        if (report.hand != null) tileFaces(resources) else null
    }
    val hand = report.hand
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xff0d221e))
        .windowInsetsPadding(WindowInsets.displayCutout)) {
        val done = board.optBoolean("done")
        val u = minOf(maxWidth / 1280, maxHeight / 800)
        val key = maxOf(u * 64, 48.dp)
        val header = key + u * 32
        val footer = maxOf(maxHeight * .1125f, 48.dp)
        // Keep the original painted hand and four score rows on their own
        // baseline. Only the heading shares a row with the fixed Back key.
        val unit = (maxHeight - header - footer) / 614
        Row(Modifier.fillMaxWidth().height(header).background(Color(0xff17332c))
            .padding(start = u * 24, end = key * 2 + u * 48),
            verticalAlignment = Alignment.CenterVertically) {
            MenuSeal(if (archived) "谱" else if (done) "终" else "局", u * 50)
            Spacer(Modifier.width(u * 14))
            Caption(if (archived) "历史结算" else if (done) "终局结算" else "结算明细",
                u * 36, strong = true, face = FontFamily.Serif)
            if (!draw) {
                Spacer(Modifier.width(u * 28))
                RailRule()
                Spacer(Modifier.width(u * 24))
                ResultCanvas(Modifier.weight(1f).fillMaxHeight()) {
                    val c = drawContext.canvas.nativeCanvas
                    val scale = minOf(u.toPx(), size.width / 680f)
                    val save = c.save()
                    c.translate(0f, size.height / 2)
                    c.scale(scale, scale)
                    with(art) { c.heading(size.width / scale, report, spoken) }
                    c.restoreToCount(save)
                }
            }
        }
        val top = Modifier.fillMaxWidth().offset(y = header).height(unit * 366)
        ResultCanvas(top.graphicsLayer {}.testTag("result-summary").semantics {
            contentDescription = report.summary
        }) {
            val c = drawContext.canvas.nativeCanvas
            val scale = size.height / 366f
            val w = minOf(size.width / scale, 1800f)
            val save = c.save()
            c.translate((size.width - w * scale) / 2, -96f * scale)
            c.scale(scale, scale)
            with(art) { c.sheet(w, size.width / scale, report, atlas, spoken) }
            c.restoreToCount(save)
        }
        if (atlas != null && hand != null) {
            // Everything is already face up. Only the winning copy settles.
            val opening = panelProgress(hand, 165)
            ResultCanvas(Modifier.fillMaxWidth().offset(y = header + unit * 10).height(unit * 164).graphicsLayer {}) {
                val c = drawContext.canvas.nativeCanvas
                val scale = size.height / 164f
                val w = minOf(size.width / scale, 1800f)
                val save = c.save()
                c.translate((size.width - w * scale) / 2, 0f)
                c.scale(scale, scale)
                with(art) { c.showHand(hand, atlas, w, opening.value) }
                c.restoreToCount(save)
            }
        }
        ScoreLedger(board, opponent,
            Modifier.fillMaxWidth().offset(y = header + unit * 366).height(unit * 248))
        val bar = minOf(maxWidth * .93f, unit * 1674)
        val text = minOf(unit * 25, bar * .020f)
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(footer).winWalnut(),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.width(bar).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.width(bar * .185f)) {
                    if (done) Letter(finalStanding(board), text * .94f, color = Color(GOLD))
                    Letter(report.heading, text * (if (done) .79f else .96f), color = Color(0xffe1d5b9))
                }
                if (wins.length() > 1) {
                    repeat(wins.length()) { i ->
                        val actor = wins.getJSONObject(i).getInt("actor")
                        val wind = WINDS[(actor - board.getInt("oya") + 4) % 4]
                        val active = selected == i
                        Box(Modifier.width(bar * .082f).fillMaxHeight()
                            .selectable(active, role = Role.Tab,
                                onClick = uiClick(if (active) ButtonSound.None else ButtonSound.Tap) {
                                if (!active) {
                                    stopReading()
                                    selection.winner = i
                                }
                            })
                            .drawBehind {
                                if (active) drawLine(Color(GOLD),
                                    Offset(size.width * .21f, size.height * .81f),
                                    Offset(size.width * .79f, size.height * .81f),
                                    size.height * .027f)
                            }, contentAlignment = Alignment.Center) {
                            Letter("${wind}家和", text, color = Color(if (active) GOLD else MUTED))
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                if (audio != null && labels.isNotEmpty()) {
                    RailAction(if (reading) "停止播报" else if (draw) "播报流局" else "播报役种", {
                        if (reading) stopReading() else reading = true
                    },
                        bar * .12f, text, enabled = voiceEnabled, highlight = reading)
                    if (!archived) RailRule()
                }
                if (!archived) {
                    RailAction("菜单", leave(onMenu), bar * .08f, text)
                    RailRule()
                    RailAction("回放与复盘", leave(onReview), bar * .15f, text, enabled = canReview,
                        feedback = ButtonSound.Page)
                    Spacer(Modifier.width(bar * .015f))
                    RailAction(if (done) "新开对局" else "下一局", leave(onContinue),
                        bar * .18f, text, primary = true)
                }
            }
        }
        TableBack(leave(if (archived) onContinue else onSeats), "result-back",
            if (archived) "返回回放与复盘" else "返回座位图")
    }
}

private class SettlementArt(private val score: Typeface, private val brush: Typeface) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val bold = Typeface.DEFAULT_BOLD
    private val src = Rect()
    private val dst = RectF()
    private val felt = RadialGradient(.38f, .33f, .89f,
        intArrayOf(0xff2e5448.toInt(), 0xff193932.toInt(), 0xff102a25.toInt()), null, Shader.TileMode.CLAMP)
    private val brass = LinearGradient(0f, 0f, 1f, 0f,
        intArrayOf(0x08b8a06a, 0xbbc5ab77.toInt(), 0x08b8a06a), null, Shader.TileMode.CLAMP)

    private fun Canvas.label(text: String, x: Float, y: Float, size: Float, color: Int, width: Float,
                             font: Typeface = bold, align: Paint.Align = Paint.Align.CENTER) {
        if (text.isEmpty() || width <= 0) return
        p.typeface = font
        p.textSize = size
        p.textAlign = align
        p.color = color
        p.textScaleX = 1f
        val measured = p.measureText(text)
        if (measured > width) {
            p.textScaleX = maxOf(.86f, width / measured)
            p.textSize *= width / (measured * p.textScaleX)
        }
        drawText(text, x, y - (p.ascent() + p.descent()) / 2, p)
    }

    private fun Canvas.rule(left: Float, right: Float, y: Float) {
        val save = save()
        translate(left, y)
        scale(right - left, 1f)
        p.color = WHITE
        p.shader = brass
        drawRect(0f, -.8f, 1f, .8f, p)
        p.shader = null
        restoreToCount(save)
    }

    fun Canvas.heading(w: Float, report: RoundReport, spoken: ReadingCue?) {
        label(report.title, 0f, 0f, 48f, WHITE, 96f, brush, Paint.Align.LEFT)
        val stamp = 142f
        p.color = SEAL
        drawRoundRect(stamp - 30f, -18f, stamp + 30f, 18f, 4f, 4f, p)
        label(report.seat, stamp, 0f, 24f, WHITE, 52f)
        label(report.winner, 188f, 0f, 29f, PAPER, w * .46f - 188f, align = Paint.Align.LEFT)
        label(report.amount, w - 34f, -3f, 59f, GOLD, w * .235f, score, Paint.Align.RIGHT)
        val limitRight = w - 56f - p.measureText(report.amount)
        label("点", w, 6f, 25f, GOLD, 29f, align = Paint.Align.RIGHT)
        val readingLimit = spoken?.rows?.isEmpty() == true
        label(report.limit, limitRight, 0f, 28f, if (readingLimit) GOLD else PAPER,
            limitRight - w * .48f, align = Paint.Align.RIGHT)
        if (readingLimit) rule(limitRight - p.measureText(report.limit), limitRight, 23f)
    }

    fun Canvas.sheet(w: Float, full: Float, report: RoundReport, atlas: Bitmap?, spoken: ReadingCue?) {
        val save = save()
        translate((w - full) / 2, 96f)
        scale(full, 366f)
        p.color = WHITE
        p.shader = felt
        drawRect(0f, 0f, 1f, 1f, p)
        p.shader = null
        restoreToCount(save)
        rule(w * .02f, w * .98f, 460f)
        if (report.title == "流局") {
            label(report.title, w * .255f, 240f, 112f, PAPER, w * .31f, brush)
            label(report.winner.takeUnless { it == report.title }.orEmpty(), w * .255f, 331f, 34f, WHITE, w * .35f)
            label("自家净变动", w * .665f, 147f, 29f, MUTED, w * .44f)
            label(report.amount, w * .665f, 230f, 99f,
                if (report.amount.startsWith("-")) LOSS else GOLD, w * .44f, score)
            label(report.payment, w * .665f, 330f, 31f, WHITE, w * .53f)
            label(report.carry, w * .665f, 388f, 28f, PAPER, w * .53f)
            return
        }
        val edge = w * .052f
        if (report.hand != null && atlas != null) markers(w, report.hand, atlas)
        label(report.payment, edge, if (report.carry.isEmpty()) 400f else 379f,
            29f, WHITE, w * .402f, align = Paint.Align.LEFT)
        label(report.carry, edge, 421f, 24f, GOLD, w * .4f, align = Paint.Align.LEFT)
        p.color = 0x428db5a5
        drawRect(w * .478f, 290f, w * .478f + 1.4f, 428f, p)
        yaku(w, report.yaku, spoken?.rows.orEmpty())
    }

    private fun Canvas.yaku(w: Float, lines: List<String>, spoken: List<Int>) {
        if (lines.isEmpty()) return
        val columns = if (lines.size <= 4) 1 else 2
        val rows = (lines.size + columns - 1) / columns
        val pitch = minOf(49f, 175f / rows)
        val gutter = w * .036f
        val block = if (columns == 1) minOf(w * .336f, 430f) else w * .433f
        val cell = (block - gutter * (columns - 1)) / columns
        val size = minOf(if (columns == 1) 32f else 28f, pitch * .78f)
        lines.forEachIndexed { i, line ->
            val name = line.substringBefore('　')
            val han = line.substringAfter('　', "")
            val x = w * .729f - block * .5f + (i / rows) * (cell + gutter)
            val y = 358f + (i % rows - (rows - 1) / 2f) * pitch
            val bonus = name.endsWith("宝牌")
            val suffix = if (han.isEmpty()) 0f else minOf(cell * .43f, size * (.85f * han.length + .34f))
            val current = i in spoken
            if (current) {
                p.color = 0x2effd384
                drawRoundRect(x - 11f, y - pitch * .47f, x + cell + 10f, y + pitch * .47f, 5f, 5f, p)
                p.color = GOLD
                drawRoundRect(x - 12f, y - size * .49f, x - 8f, y + size * .49f, 2f, 2f, p)
            }
            val color = if (current) GOLD else if (bonus) 0xffe6cda1.toInt() else WHITE
            label(name, x, y, size, color, cell - suffix,
                align = Paint.Align.LEFT)
            val end = x + p.measureText(name)
            if (han.isNotEmpty()) {
                label(han, x + cell, y, size * .90f, GOLD, suffix - 6f, align = Paint.Align.RIGHT)
                val start = x + cell - p.measureText(han)
                if (start - end > 52f) {
                    p.color = 0x486e997d
                    drawRect(end + 17f, y + 1f, start - 17f, y + 2.3f, p)
                }
            }
        }
    }

    private fun Canvas.tile(atlas: Bitmap, tile: String?, x: Float, base: Float, width: Float,
                            sideways: Boolean = false) {
        val index = if (tile == null) 35 else atlasSlot(tile)
        val sx = index % 16 * 128
        val sy = index / 16 * 170
        src.set(sx, sy, sx + 128, sy + 170)
        val h = width * 1.328125f
        // Ground the raised ivory edges without a blur pass.
        val span = if (sideways) h else width
        val depth = if (sideways) width else h
        val edge = width * .058f
        p.color = 0x39030f0c
        drawRoundRect(x + edge * .4f, base - depth * .6f, x + span - edge * .4f,
            base + edge * 1.2f, edge * 1.75f, edge * 1.75f, p)
        p.color = 0x58020807
        drawRoundRect(x + edge * 1.3f, base - depth * .28f, x + span - edge,
            base + edge * .62f, edge, edge, p)
        p.color = WHITE
        if (sideways) {
            val save = save()
            translate(x, base)
            rotate(-90f)
            dst.set(0f, 0f, width, h)
            drawBitmap(atlas, src, dst, p)
            restoreToCount(save)
        } else {
            dst.set(x, base - h, x + width, base)
            drawBitmap(atlas, src, dst, p)
        }
    }

    private fun Canvas.markers(w: Float, hand: WinningHand, atlas: Bitmap) {
        // Keep both indicators on one line so the payment below never runs
        // into the ura tile. The extra pairs after kans share the same pitch.
        val count = hand.dora.size + hand.ura.size
        if (count == 0) return
        val two = hand.ura.isNotEmpty() && hand.dora.isNotEmpty()
        val room = w * .396f
        val gap = if (two) w * .028f else 0f
        val units = if (two) 10.2f else 5.6f
        val text = minOf(25f, (room - gap) / (units + count * 1.36f))
        val pitch = minOf(56f, (room - gap - units * text) / count)
        val center = if (hand.ura.isEmpty()) 316f else 308f
        var cursor = w * .052f
        fun group(title: String, indicators: List<String>) {
            if (indicators.isEmpty()) return
            label(title, cursor, center, text, MUTED, title.length * text, align = Paint.Align.LEFT)
            cursor += (title.length + .6f) * text
            for (name in indicators) {
                tile(atlas, name, cursor, center + (pitch - 2f) * .664f, pitch - 2f)
                cursor += pitch
            }
            cursor += gap
        }
        group("宝牌指示", hand.dora)
        group("里宝牌指示", hand.ura)
    }

    fun Canvas.showHand(hand: WinningHand, atlas: Bitmap, w: Float, progress: Float) {
        // One baseline and one width calculation, including rotated and stacked copies.
        var slots = hand.concealed.size + 1.39f
        for (group in hand.melds) {
            slots += group.tiles.size + .40f + if (group.sideways >= 0) .328125f else 0f
        }
        val pitch = minOf(if (hand.melds.any { it.added != null }) 70f else 92f, w * .896f / slots)
        val tileWidth = pitch - 1.5f
        val base = 81f + pitch * .664f + if (hand.melds.any { it.added != null }) 14f else 0f
        var x = (w - slots * pitch) / 2f
        for (name in hand.concealed) {
            tile(atlas, name, x, base, tileWidth)
            x += pitch
        }
        x += pitch * .39f
        val lift = 6f + 8f * (1f - progress) * (1f - progress)
        val rim = pitch * .056f
        p.style = Paint.Style.STROKE
        p.strokeWidth = pitch * .032f
        p.color = 0xffe86747.toInt()
        drawRoundRect(x - rim, base - tileWidth * 1.328125f - lift - rim, x + tileWidth + rim,
            base - lift + rim, rim * 2f, rim * 2f, p)
        p.style = Paint.Style.FILL
        tile(atlas, hand.pai, x, base - lift, tileWidth)
        x += pitch
        for (group in hand.melds) {
            x += pitch * .40f
            group.tiles.forEachIndexed { index, name ->
                val hidden = group.concealedKan && (index == 0 || index == 3)
                val sideways = index == group.sideways
                tile(atlas, if (hidden) null else name, x, base, tileWidth, sideways)
                if (sideways && group.added != null)
                    tile(atlas, group.added, x, base - pitch, tileWidth, sideways = true)
                x += if (sideways) pitch * 1.328125f else pitch
            }
        }
    }
}
