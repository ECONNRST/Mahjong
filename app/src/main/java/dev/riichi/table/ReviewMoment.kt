package dev.riichi.table

import org.json.JSONObject

/**
 * A policy choice identifies the face and discard method. The index here is
 * a legal action index, never a hand slot. Preserve the full MJAI face so a
 * red five cannot be grouped with a regular five.
 */
internal fun JSONObject.discardKey(index: Int): String? {
    if (index < 0) return null
    val action = optJSONArray("legal")?.optJSONArray(0)?.optJSONObject(index) ?: return null
    if (action.optString("type") != "dahai" || action.isNull("pai")) return null
    val tile = action.optString("pai").takeIf { it.isNotBlank() } ?: return null
    val drawn = action.optBoolean("tsumogiri")
    return if (drawn) "tsumogiri/$tile" else "tedashi/$tile"
}

/** Information available at the start of this particular decision. */
internal data class ReviewMoment(
    val round: String,
    val turn: Int,
    val kind: String,
    val context: String,
    val tile: String?,
    val question: String,
    val hint: String,
    private val followUpDiscard: Boolean = false
) {
    // A later discard can give away the response to a previous question.
    // Use the event that led here, independent of the wording of the prompt.
    fun forDirectory(): ReviewMoment = if (followUpDiscard) copy(
        kind = "切牌", context = "自家行动", tile = null, question = "打哪一张？",
        followUpDiscard = false
    ) else this
}

private fun JSONObject.roundCaption(): String {
    val wind = "东南西北"[optInt("wind").coerceIn(0, 3)]
    val hand = "一二三四"[(optInt("kyoku", 1) - 1).coerceIn(0, 3)]
    return "$wind${hand}局  ${optInt("honba")}本场"
}

private fun JSONObject.latestPlay(): JSONObject? {
    val events = optJSONArray("events")?.optJSONArray(0) ?: return null
    for (i in events.length() - 1 downTo 0) {
        val event = events.optJSONObject(i) ?: continue
        when (event.optString("type")) {
            "reach_accepted", "dora" -> continue
            "start_kyoku", "start_game" -> return null
            else -> return event
        }
    }
    return null
}

// Count the acting player's discards in the public event stream. Called tiles
// leave the rendered river, and a declaration plus discard is still one turn.
private fun JSONObject.turnAt(actor: Int, discarded: Boolean): Int {
    val events = optJSONArray("events")?.optJSONArray(0)
    var turn = if (discarded) 0 else 1
    if (events != null) for (i in events.length() - 1 downTo 0) {
        val event = events.optJSONObject(i) ?: continue
        if (event.optString("type") == "start_kyoku") break
        if (event.optString("type") == "dahai" && event.optInt("actor", -1) == actor) turn++
    }
    return turn.coerceAtLeast(1)
}

internal fun reviewMoment(board: JSONObject): ReviewMoment {
    val actions = board.actions()
    val types = (0 until actions.length()).mapTo(linkedSetOf()) {
        actions.getJSONObject(it).optString("type")
    }
    val play = board.latestPlay()
    val event = play?.optString("type")
    val source = play?.optInt("actor", 0) ?: 0
    val reply = source in 1..3 && "dahai" !in types
    val stage = board.optJSONArray("players")?.optJSONObject(0)?.optBoolean("stage") == true
    val afterCall = event == "chi" || event == "pon"
    val turn = board.turnAt(if (reply) source else 0, reply && event == "dahai")
    val drawn = board.optBoolean("drawn")
    val tile = when {
        reply -> play?.optString("pai")
        drawn && !stage -> board.optJSONArray("hand")?.let { it.optString(it.length() - 1) }
        else -> null
    }?.takeIf { it.isNotEmpty() && it != "?" && it != "null" }
    val context = when {
        reply -> listOf("自家", "下家", "对家", "上家")[source] + when (event) {
            "kakan" -> "加杠"
            "ankan" -> "暗杠"
            else -> "打出"
        }
        stage -> "立直宣言"
        drawn -> "自家摸入"
        event == "chi" -> "吃牌后"
        event == "pon" -> "碰牌后"
        else -> "自家行动"
    }
    val (kind, question) = when {
        stage -> "立直切牌" to "立直打哪张？"
        "hora" in types && !reply -> "自摸" to "现在自摸吗？"
        "hora" in types && (event == "kakan" || event == "ankan") -> "抢杠" to "要抢杠吗？"
        "hora" in types -> "荣和" to "要荣和吗？"
        "chi" in types && "pon" in types -> "鸣牌" to "要鸣牌吗？"
        "daiminkan" in types -> "明杠" to "要开杠吗？"
        "pon" in types -> "碰牌" to "这张要碰吗？"
        "chi" in types -> "吃牌" to "这张要吃吗？"
        "reach" in types -> "立直" to "要立直吗？"
        "ankan" in types || "kakan" in types -> "杠牌" to "要开杠吗？"
        "ryukyoku" in types -> "九种九牌" to "要流局吗？"
        reply -> "响应" to "如何回应？"
        else -> (if (afterCall) "鸣后切牌" else "切牌") to "打哪一张？"
    }
    val hint = when {
        "dahai" !in types -> "点右侧按键"
        types.size > 1 -> "点手牌或按键"
        else -> "点两次或上滑"
    }
    return ReviewMoment(board.roundCaption(), turn, kind, context, tile, question, hint,
        followUpDiscard = stage || (afterCall && "dahai" in types))
}

// A call or declaration leads straight to a discard. Even showing a *draw*
// instead would disclose that the player declined. Use the previous offer
// alone, before filtering rows, and keep each decision's place in the hand.
private val immediateDiscardOffers = setOf("chi", "pon", "reach")

private fun JSONObject.offersImmediateDiscard(): Boolean {
    val options = actions()
    return (0 until options.length()).any {
        options.getJSONObject(it).optString("type") in immediateDiscardOffers
    }
}

internal fun reportMoments(decisions: List<Decision>, hand: IntRange): List<ReviewMoment?> =
    hand.map { index ->
        if (index > hand.first && decisions[index - 1].board.offersImmediateDiscard()) null
        else reviewMoment(decisions[index].board).forDirectory()
    }

/** One index space for the slider, round directory and bookmark directory. */
internal class ReviewPositions(decisions: List<Decision>) {
    val moments = decisions.map { reviewMoment(it.board) }
    val marks = decisions.indices.filterTo(linkedSetOf()) { decisions[it].marked }
    val rounds = moments.indices.filterTo(linkedSetOf()) { i ->
        i == 0 || moments[i - 1].round != moments[i].round
    }
}
