package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val jade = Color(0xffa7e9d1)
private val brass = Color(0xffffd798)
private val pearl = Color(0xfffff3da)
private val muted = Color(0xffc1d9cd)
private val alert = Color(0xffffa68d)

private fun Modifier.estimateFrame(u: Dp): Modifier {
    val shape = RoundedCornerShape(u * 15)
    return background(Brush.verticalGradient(listOf(Color(0xfa204d42), Color(0xfc0a2924))), shape)
        .border(maxOf(1.dp, u * 1.5f), Color(0xffc49b62), shape)
}

/** Keep the last visible summary through a tile's flight. Never publish a future
 * draw, nor let a cancelled slot's score replace the current selection. */
@Composable
internal fun HandStatus(
    board: JSONObject, selectedSlot: Int, declaring: Boolean, onCancel: (() -> Unit)?,
    ready: Boolean, projection: FloatArray = floatArrayOf(), auto: Boolean = false,
) {
    val players = board.getJSONArray("players")
    val self = players.getJSONObject(0)
    val hand = board.getJSONArray("hand")
    val round = remember(board) { Triple(board.optInt("wind"), board.optInt("kyoku"), board.optInt("honba")) }
    val rack = remember(board) { hand.toString() }
    var expanded by remember(round, rack, auto) { mutableStateOf(false) }
    var last by remember(round) { mutableStateOf<HandEstimate?>(null) }
    var current by remember(board, selectedSlot, declaring) { mutableStateOf<HandEstimate?>(null) }
    LaunchedEffect(board, selectedSlot, declaring) {
        current = withContext(Dispatchers.Default) { estimateHand(board, selectedSlot, declaring) }
    }
    val result = if (ready) current else last
    if (ready && result != null) SideEffect { last = result }
    BackHandler(enabled = expanded, onBack = uiClick(ButtonSound.Back) { expanded = false })
    val density = LocalDensity.current
    val top = remember(projection, density, hand.length()) {
        if (projection.size != 16 + hand.length() * 4 || hand.length() == 0) null
        else with(density) {
            (0 until hand.length()).minOf { projection[13 + 4 * it] }.takeIf { it > 0f }?.toDp()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val h = minOf(maxHeight, maxWidth * .75f)
        val u = minOf(h / 800, maxWidth / 1280)
        val normalHeight = maxOf(u * 53, 30.dp)
        val upper = players.getJSONObject(3)
        val side = upper.getJSONArray("river").length()
        val exposed = (upper.optJSONArray("melds")?.length() ?: 0) > 0
        val rackInset = projection.sideRackInset(maxWidth)
        val aboveAuto = auto && side > 18 && maxWidth < h * 1.7f
        // Compose expands small click targets to 48 dp. Keep even the
        // invisible part clear of a lifted tile on a short phone.
        val gap = maxOf(u * 12, (48.dp - normalHeight) / 2 + 3.dp)
        val bottom = minOf(maxHeight / 2 + h * (if (aboveAuto) .17f else .24f), (top ?: maxHeight) - gap)
        val edge = rackInset + h * (if (exposed) .058f else .028f)
        val left = if (auto && !aboveAuto) maxOf(edge, maxWidth * .215f) else edge
        // The last four left-hand discards can turn into our corner. Above
        // 18 keep the entire return channel clear, not just the latest tile.
        val limit = maxWidth / 2 - h * (if (side > 18) .421f else .188f)
        val width = minOf(u * 352, limit - left).coerceAtLeast(u * 90)
        if (!auto && declaring && onCancel != null && !self.optBoolean("stage") && !self.optBoolean("riichi")) {
            val button = maxOf(u * 112, 62.dp)
            InkButton("取消", onCancel, Modifier.absoluteOffset(maxWidth - rackInset - h * .058f - button, bottom - normalHeight)
                .size(button, normalHeight).testTag("reach-cancel"), labelSize = u * 25, feedback = ButtonSound.Back)
        }
        if (result == null) return@BoxWithConstraints
        val scoring = result.brief?.example != null
        val tightScores = width < maxOf(10.5.dp, u * 18) * 14
        val label = maxOf(12.dp, u * 23)
        val showTotal = if (result.waiting) scoring && !tightScores else width >= label * 9.2f
        // Grow toward the empty felt. The edge nearest the rack, the cancel
        // key and the entire gesture area stay anchored while selecting.
        val barHeight = when {
            !scoring -> normalHeight
            tightScores -> maxOf(u * 81, 46.dp)
            else -> maxOf(u * 66, 35.dp)
        }
        val y = bottom - barHeight
        val resources = LocalContext.current.resources
        val atlas = remember(resources) { tileFaces(resources).asImageBitmap() }
        if (expanded) {
            // Use the unused felt between the left rack and the rivers. On a
            // crowded tablet move lower to keep the opponent's hand visible.
            val reserve = when {
                side == 0 -> .19f
                side <= 6 -> .28f
                side <= 12 -> .35f
                else -> .421f
            }
            val right = maxWidth / 2 - h * reserve
            val inset = rackInset + h * (if (exposed) .084f else .058f)
            val tight = side > 0 && right - inset < maxOf(u * 215, 126.dp)
            val x = if (tight) edge else inset
            val panelWidth = minOf(maxOf(u * 362, 166.dp), right - x).coerceAtLeast(u * 92)
            val far = players.getJSONObject(2).getJSONArray("river").length()
            val panelTop = maxHeight / 2 - h * when {
                tight -> .137f
                far > 18 -> .23f
                else -> .37f
            }
            val panelHeight = (y - panelTop - u * 8).coerceAtLeast(u * 80)
            Box(Modifier.absoluteOffset(x, panelTop).size(panelWidth, panelHeight),
                contentAlignment = Alignment.BottomStart) {
                key(rack, selectedSlot) { HandDetails(result, atlas, panelWidth, panelHeight, u, showTotal) }
            }
        }
        val control = if (auto) Modifier else Modifier.clickable(
            role = Role.Button, onClickLabel = if (expanded) "收起牌效" else "展开牌效",
            onClick = uiClick(if (expanded) ButtonSound.Back else ButtonSound.Tap) { expanded = !expanded }
        )
        val touchWidth = if (auto) 0.dp else minOf(width, maxOf(68.dp, u * 130))
        Row(Modifier.absoluteOffset(left, y).height(barHeight).widthIn(min = touchWidth, max = width)
            .testTag("hand-status").semantics(mergeDescendants = true) {
                contentDescription = result.summary
                if (!auto) stateDescription = if (expanded) "已展开" else "已收起"
            }.then(control).estimateFrame(u).padding(horizontal = if (scoring) u * 9 else u * 13),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(u * 9, Alignment.CenterHorizontally)) {
            CompactStatus(result, atlas, width, label, u, auto, expanded, tightScores, showTotal)
        }
    }
}

@Composable
private fun RowScope.CompactStatus(
    estimate: HandEstimate, atlas: ImageBitmap, width: Dp, label: Dp, u: Dp, auto: Boolean,
    expanded: Boolean, tightScores: Boolean, showTotal: Boolean,
) {
    val narrow = width < label * 10
    val warning = estimate.warning
    val brief = estimate.brief
    if (brief?.example != null) {
        CompactScores(estimate, brief, atlas, tightScores, u, Modifier.weight(1f))
    } else {
        val main = when {
            estimate.declaring && estimate.choosing -> "立直选牌"
            estimate.waiting && brief != null -> "待牌已见尽"
            estimate.choosing && estimate.shape.shanten == 0 -> "切后可听"
            else -> estimate.distance
        }
        val discard = estimate.discard?.takeIf { !auto && !estimate.waiting && width >= label * 13 }
        val size = minOf(label, width / (if (discard != null) 14.6f else 7f))
        if (discard != null) {
            Letter("切", size * .82f, color = brass)
            FaceImage(atlas, discard, size * 1.22f)
        }
        Letter(main, size, color = if (warning == null) jade else alert)
        if (!auto && !estimate.choosing) {
            val subtitle = when {
                estimate.waiting -> if (brief == null && !narrow && !expanded) "番符暂不可用" else null
                !showTotal -> null
                width < label * 12 -> "未见${estimate.unseen}枚"
                else -> "${estimate.shape.improvements.size}种 · 未见${estimate.unseen}枚"
            }
            if (subtitle != null) Letter(subtitle, size * .82f, color = pearl)
        }
    }
    if (!auto && !(brief?.example != null && narrow)) {
        Canvas(Modifier.size(label * .56f, label * .4f)) {
            val edge = if (expanded) 0f else size.height
            val peak = Offset(size.width / 2, size.height - edge)
            drawLine(brass, Offset(0f, edge), peak, size.height * .24f, StrokeCap.Round)
            drawLine(brass, Offset(size.width, edge), peak, size.height * .24f, StrokeCap.Round)
        }
    }
}

@Composable
private fun CompactScores(
    estimate: HandEstimate, brief: WaitBrief, atlas: ImageBitmap, tight: Boolean, u: Dp, modifier: Modifier,
) {
    val sample = brief.example ?: return
    val blocked = sample.ron == null
    val status = when {
        blocked -> "振听"
        estimate.riichi -> "立直"
        else -> "听牌"
    }
    val tint = if (blocked) alert else jade
    val count = brief.live.size
    val natural = maxOf(10.5.dp, u * 18)
    BoxWithConstraints(modifier.testTag("hand-brief")) {
        if (tight) {
            val header = when {
                count == 1 -> "$status · ${tileName(sample.pai)}"
                brief.sameValues -> "$status · ${count}种同值"
                else -> "$status · 例${tileName(sample.pai)}"
            }
            val small = minOf(natural, maxWidth / 7.4f)
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Letter(header, small * .91f, color = tint)
                Letter(if (blocked) "不能荣和" else "荣和 ${sample.ron}", small,
                    color = if (blocked || sample.ron == "无役") alert else brass)
                Letter("自摸 ${sample.tsumo}", small, color = pearl)
            }
            return@BoxWithConstraints
        }
        val font = minOf(natural, maxWidth / 12.4f)
        val separate = count == 2 && !brief.sameValues && maxWidth >= font * 15
        val fullLabels = maxWidth >= font * 16.5f &&
            brief.live.all { (it.ron?.length ?: 0) <= 6 && it.tsumo.length <= 6 }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Letter(status, font * 1.08f, color = tint)
                Letter("未见${estimate.unseen}枚", font * .79f, color = muted)
            }
            if (separate) {
                Column {
                    for (wait in brief.live) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(font * .4f)) {
                            FaceImage(atlas, wait.pai, font * 1.14f)
                            val ron = if (fullLabels) "荣和" else "荣"
                            val tsumo = if (fullLabels) "自摸" else "摸"
                            Letter(if (blocked) "不能荣和" else "$ron${wait.ron}", font * .84f,
                                color = if (blocked || wait.ron == "无役") alert else brass)
                            Letter("$tsumo${wait.tsumo}", font * .84f, color = pearl)
                        }
                    }
                }
            } else {
                if (!brief.sameValues) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Letter("例", font * .78f, color = muted)
                            FaceImage(atlas, sample.pai, font * 1.2f)
                        }
                        Letter("另${count - 1}种", font * .75f, color = muted)
                    }
                } else if (count <= 2) {
                    for (wait in brief.live) FaceImage(atlas, wait.pai, font * (if (count == 1) 1.78f else 1.36f))
                } else {
                    Letter("${count}种同值", font * .76f, color = muted)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Letter(if (blocked) "不能荣和" else "荣和 ${sample.ron}", font * .94f,
                        color = if (blocked || sample.ron == "无役") alert else brass)
                    Letter("自摸 ${sample.tsumo}", font * .94f, color = pearl)
                }
            }
        }
    }
}

@Composable
private fun HandDetails(
    estimate: HandEstimate, atlas: ImageBitmap, width: Dp, height: Dp, u: Dp, totalOnBar: Boolean
) {
    val scroll = rememberScrollState()
    val inner = width - u * 22
    val preview = estimate.preview
    val dense = preview == null && estimate.shape.improvements.size > 16
    val font = minOf(maxOf(u * 20, 11.dp), width / 7.3f, if (dense) inner / 9f else width)
    val narrow = inner < font * 11
    Column(Modifier.fillMaxWidth().testTag("hand-details").estimateFrame(u)
        .pointerInput(Unit) { detectTapGestures { } }
        .drawWithContent {
            drawContent()
            if (scroll.maxValue in 1 until Int.MAX_VALUE) {
                val inset = u.toPx() * 11
                val track = (size.height - 2 * inset).coerceAtLeast(0f)
                val thumb = maxOf(track * .1f, track * track / (track + scroll.maxValue))
                val y = inset + (track - thumb) * scroll.value / scroll.maxValue
                val x = size.width - inset * .5f
                drawLine(brass, Offset(x, y), Offset(x, y + thumb), maxOf(1.5.dp.toPx(), u.toPx() * 3),
                    StrokeCap.Round)
            }
        }
        .padding(horizontal = u * 11, vertical = u * 10)
        .verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(u * 7)) {
        if (estimate.choosing) {
            Letter(when {
                estimate.canTsumo -> "点「自摸」和牌"
                estimate.declaring -> "点选亮起的牌查看待牌"
                estimate.shape.shanten == 0 -> "选牌查看待牌与番符"
                else -> "选牌查看进张"
            }, font, color = pearl, lines = 2)
            return@Column
        }
        val heading = when {
            estimate.waiting && preview == null -> "待牌"
            estimate.declaring -> "立直试算"
            estimate.riichi -> "已立直"
            estimate.waiting -> "待牌试算"
            else -> "进张"
        }
        val cut = estimate.discard?.let { "切${tileName(it)} · " }.orEmpty()
        Letter(cut + heading, font, color = brass, lines = 2)
        if (preview != null) {
            estimate.warning?.takeIf { preview.furiten || estimate.unseen > 0 }?.let { warning ->
                Letter(if (preview.furiten) "$warning · 不能荣和" else warning,
                    font * .9f, color = alert, lines = 3)
            }
        } else if (estimate.waiting) {
            Letter("番符暂不可用", font * .9f, color = alert, lines = 2)
        }
        if (estimate.unseen > 0) {
            if (!totalOnBar) Letter("未见${estimate.unseen}枚", font * .9f, color = jade)
            Letter("未见牌含他家暗手与王牌", font * .83f, color = muted, lines = 2)
        }
        if (preview != null) {
            Letter("不计里宝和偶发役", font * .83f, color = muted, lines = 2)
            for (wait in preview.waits) {
                WaitRow(wait, preview.furiten, atlas, font, narrow)
            }
        } else {
            val entries = estimate.shape.improvements.entries.toList()
            if (entries.isEmpty()) Letter("进张均已可见", font, color = brass, lines = 2)
            // An early, disconnected hand can improve on 26+ tile kinds.
            // Tighten only a dense grid before making the player scroll.
            val roomy = (inner / (font * 2.65f)).toInt().coerceIn(2, 6)
            val columns = if (dense) (inner / (font * 1.48f)).toInt().coerceIn(roomy, 7) else roomy
            val rows = maxOf(1, (entries.size + columns - 1) / columns)
            // Reserve the heading, unseen-count note and row gaps before
            // sizing the tiles. Very small windows still allow scrolling.
            val header = font * (if (totalOnBar) 2.8f else 4f) + u * 40
            val perRow = (height - header) / rows - u * 7 - font * 1.25f
            val face = minOf(font * 1.8f, inner / columns * .82f, maxOf(font, perRow / 1.32f))
            for (group in entries.chunked(columns)) {
                Row(Modifier.fillMaxWidth()) {
                    for ((pai, count) in group) {
                        Column(Modifier.width(inner / columns).testTag("hand-improvement-$pai")
                            .semantics(mergeDescendants = true) {
                                contentDescription = "${tileName(pai)}，未见${count}枚"
                            }, horizontalAlignment = Alignment.CenterHorizontally) {
                            FaceImage(atlas, pai, face)
                            Letter("×$count", font, color = if (count == 1) brass else pearl)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WaitRow(wait: WaitScore, furiten: Boolean, atlas: ImageBitmap, font: Dp, narrow: Boolean) {
    val ron = waitValueText(wait.ron)
    val tsumo = waitValueText(wait.tsumo)
    Column(Modifier.fillMaxWidth().testTag("hand-wait-${wait.pai}")
        .semantics(mergeDescendants = true) { contentDescription = wait.spokenEstimate(furiten) }
        .background(Color(0x66061714), RoundedCornerShape(font * .3f))
        .padding(vertical = font * .25f), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(font * .33f)) {
            FaceImage(atlas, wait.pai, font * 1.8f)
            Letter("×${wait.unseen}", font * .9f, color = when {
                wait.discarded -> alert
                wait.unseen == 0 -> muted
                else -> pearl
            })
            if (!narrow) WinValues(ron, tsumo, furiten, font)
        }
        if (narrow) WinValues(ron, tsumo, furiten, font * .9f)
    }
}

@Composable
private fun WinValues(ron: String, tsumo: String, furiten: Boolean, font: Dp) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Letter(if (furiten) "荣和× $ron" else "荣和 $ron", font,
            color = if (furiten || ron == "无役") muted else brass, lines = 2)
        Letter("自摸 $tsumo", font, color = jade, lines = 2)
    }
}
