package dev.riichi.table

import org.json.JSONObject

/** A single seat-zero observation. No alternative discards or future tiles. */
internal data class HandEstimate(
    val shape: Efficiency,
    val discard: String?,
    val choosing: Boolean,
    val declaring: Boolean,
    val riichi: Boolean,
    val canTsumo: Boolean,
    val preview: WaitPreview?,
) {
    val waiting get() = !choosing && shape.shanten == 0
    val brief = preview?.compactWaits()
    val unseen get() = preview?.waits?.sumOf { it.unseen } ?: shape.improvements.values.sum()
    val distance get() = when {
        canTsumo -> "可自摸"
        shape.shanten < 0 -> "和牌形"
        shape.shanten == 0 -> "听牌"
        else -> "${shape.shanten}向听"
    }
    val warning: String? get() {
        val scores = preview ?: return null
        if (scores.riichiFuriten) return "立直见逃振听"
        if (scores.temporaryFuriten) return "同巡振听"
        if (scores.furiten) return "舍牌振听"
        val live = scores.waits.filter { it.unseen > 0 }
        return when {
            live.isEmpty() -> "待牌已见尽"
            live.all { it.ron == null && it.tsumo == null } -> "无役"
            live.all { it.ron == null } -> "仅自摸"
            else -> null
        }
    }
    val action get() = when {
        discard != null -> "打出${tileName(discard)}后"
        declaring -> "立直选牌"
        else -> "当前"
    }
    val summary get() = buildList {
        add(action)
        if (riichi && !declaring) add("立直")
        if (declaring && discard != null) add("立直试算")
        add(distance)
        if (choosing) add("选择切牌查看进张")
        else if (waiting) add("待牌未见${unseen}枚")
        else add("进张${shape.improvements.size}种，未见${unseen}枚")
        warning?.let { add(it) }
        if (waiting) add(brief?.description ?: "番符暂不可用")
        add("按公开信息估算")
    }.joinToString("，")
}

internal fun waitValueText(value: WaitValue?): String = when {
    value == null -> "无役"
    value.yakuman -> winLimit(value.han, value.fu, true).second
    value.fu > 0 -> "${value.han}番${value.fu}符"
    else -> "${value.han}番"
}

/** Keep both methods attached to a real tile. A red five, an exhausted copy
 * or a different winning shape can change only one of the two scores. */
internal data class CompactWait(val pai: String, val ron: String?, val tsumo: String, val payable: Boolean) {
    val values get() = (if (ron == null) "不能荣和" else "荣和 $ron") + "，自摸 $tsumo"
}

internal data class WaitBrief(val live: List<CompactWait>) {
    val sameValues = live.isNotEmpty() && live.all { it.ron == live[0].ron && it.tsumo == live[0].tsumo }
    // Pick a live, payable example in tile order, not the highest hand.
    val example = live.firstOrNull { it.payable } ?: live.firstOrNull()
    val description: String get() = when {
        example == null -> "待牌均已可见"
        live.size <= 2 -> live.joinToString("，") { "${tileName(it.pai)}，${it.values}" }
        sameValues -> "${live.size}种待牌同值，${example.values}"
        else -> "以${tileName(example.pai)}为例，${example.values}，另有${live.size - 1}种待牌"
    }
}

internal fun WaitPreview.compactWaits() = WaitBrief(waits.filter { it.unseen > 0 }.map {
    CompactWait(it.pai, if (furiten) null else waitValueText(it.ron), waitValueText(it.tsumo),
        it.tsumo != null || !furiten && it.ron != null)
})

internal fun WaitScore.spokenEstimate(furiten: Boolean): String = buildList {
    add(tileName(pai))
    add("未见${unseen}枚")
    add("荣和 ${waitValueText(ron)}")
    add("自摸 ${waitValueText(tsumo)}")
    if (discarded) add("自家已舍")
    if (furiten) add("振听，不能荣和")
}.joinToString("，")

/** Call on a worker. The scorer sees only legal tenpai cuts or a standing 13-tile hand. */
internal fun estimateHand(
    board: JSONObject,
    selectedSlot: Int,
    declaring: Boolean,
    scorer: (JSONObject, Int?, Boolean) -> WaitPreview = ::scoreWaits,
): HandEstimate? {
    val me = board.optJSONArray("players")?.optJSONObject(0) ?: return null
    val hand = board.optJSONArray("hand") ?: return null
    val melds = me.optJSONArray("melds") ?: return null
    val effective = hand.length() + 3 * melds.length()
    val stage = me.optBoolean("stage")
    val riichi = me.optBoolean("riichi")
    val declaringNow = declaring || stage
    val previewReach = declaring && !stage && !riichi
    val legal = board.optJSONArray("legal")?.optJSONArray(0)
    val canTsumo = effective == 14 && selectedSlot < 0 && legal != null &&
        (0 until legal.length()).any { i ->
            val action = legal.optJSONObject(i)
            action?.optString("type") == "hora" && action.optInt("actor", 0) == 0 &&
                action.optInt("target", 0) == 0
        }
    // A locked, forced tsumogiri leaves the same waits. During an actual
    // decision, never choose a tile on behalf of the player.
    val forced = riichi && !declaringNow && effective == 14 && board.optBoolean("drawn") &&
        legal?.length() == 1 && legal.optJSONObject(0)?.optString("type") == "dahai" &&
        legal.optJSONObject(0)?.optInt("index", -1) == hand.length() - 1
    val slot = when {
        selectedSlot >= 0 -> selectedSlot
        forced -> hand.length() - 1
        else -> null
    }
    if (declaringNow && effective != 14) return null
    if (previewReach && slot != null) {
        val allowed = board.optJSONArray("reachDiscards") ?: return null
        if ((0 until allowed.length()).none { allowed.optInt(it, -1) == slot }) return null
    }
    val shape = currentEfficiency(board, slot) ?: return null
    val choosing = effective == 14 && slot == null
    val preview = if (choosing || shape.shanten != 0) null else try {
        scorer(board, slot, previewReach).takeIf { it.waits.isNotEmpty() }
    } catch (_: IllegalStateException) {
        null // A failed preview must not interrupt a playable hand.
    } catch (_: org.json.JSONException) {
        null
    }
    return HandEstimate(shape, slot?.let { hand.getString(it) }, choosing, declaringNow,
        riichi || declaringNow || preview?.riichi == true, canTsumo, preview)
}
