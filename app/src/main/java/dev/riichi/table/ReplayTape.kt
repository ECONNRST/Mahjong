package dev.riichi.table

import org.json.JSONObject

/**
 * Frame n is the position BEFORE choice n, including the deal at zero and
 * the last committed position at history.size. Never advance the live table.
 */
internal class ReplayTape(private val save: Save) : AutoCloseable {
    private val rules = MatchRules()
    private var closed = false
    private var nativeStep = -1
    private var eventCount = 0

    // Each view includes the current hand's event log. Keep only a small
    // window for stepping back and forth, independent of the native cursor.
    private val recent = object : LinkedHashMap<Int, ReplayFrame>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ReplayFrame>?) = size > 12
    }

    private fun open(step: Int) = rules.open(save.seed, save.history.subList(0, step), save.south, save.originSeat)

    @Synchronized
    fun frame(step: Int): ReplayFrame {
        check(!closed) { "回放已关闭" }
        require(step in 0..save.history.size) { "回放位置超出对局范围" }
        recent[step]?.let { return it }

        // A discard can include the next draw, or a separate response batch
        // can produce just that draw. On a seek, restore the preceding public
        // event boundary so the latter never repeats the previous discard.
        val adjacent = nativeStep == step - 1
        nativeStep = -1 // A failed seek must not leave a stale cursor.
        val batch = save.history.getOrNull(step - 1)
        val from = when {
            batch.isNullOrEmpty() -> 0
            adjacent -> eventCount
            else -> open(step - 1).eventsFor(0).length()
        }
        val board = when {
            batch == null -> open(0)
            batch.isEmpty() && !adjacent -> open(step)
            else -> rules.advance(batch)
        }.forPlayer()
        if (save.humanSeats != 0) board.put("humanSeats", save.humanSeats)
        val frame = ReplayFrame(step, board, replayLabel(board, from))
        recent[step] = frame
        eventCount = board.eventsFor(0).length()
        nativeStep = step
        return frame
    }

    @Synchronized
    override fun close() {
        closed = true
        recent.clear()
        rules.close()
    }
}

private val replaySeats = listOf("自家", "下家", "对家", "上家")

private fun replayLabel(board: JSONObject, from: Int): String {
    if (from == 0) {
        val wind = "东南西北"[board.getInt("wind") % 4]
        val number = "一二三四"[board.getInt("kyoku") - 1]
        val honba = board.getInt("honba")
        val repeat = if (honba > 0) " ${honba}本场" else ""
        return "$wind${number}局$repeat · 开局"
    }
    board.optJSONObject("result")?.let { result ->
        val wins = result.getJSONArray("wins")
        if (wins.length() == 0) return result.optString("reason").ifEmpty { "流局" }
        val winners = (0 until wins.length()).joinToString("、") {
            replaySeats[wins.getJSONObject(it).getInt("actor")]
        }
        if (wins.length() > 1) return "$winners 荣和"
        val win = wins.getJSONObject(0)
        val kind = if (win.getInt("actor") == win.getInt("target")) "自摸" else "荣和"
        return "$winners $kind ${tileName(win.getString("pai"))}"
    }

    // Only inspect resolved events in seat zero's masked stream. An offered
    // call might have lost priority and another seat's draw stays concealed.
    val events = board.eventsFor(0)
    var automatic: String? = null
    for (i in events.length() - 1 downTo from) {
        val event = events.getJSONObject(i)
        val actor = event.optInt("actor", -1)
        val who = replaySeats.getOrNull(actor) ?: continue
        fun tile() = tileName(event.getString("pai"))
        when (event.getString("type")) {
            "dahai" -> {
                val verb = if (event.optBoolean("tsumogiri")) "摸切" else "打出"
                return "$who $verb ${tile()}"
            }
            "reach" -> return "$who 立直"
            "chi" -> return "$who 吃 ${tile()}"
            "pon" -> return "$who 碰 ${tile()}"
            "daiminkan" -> return "$who 明杠 ${tile()}"
            "kakan" -> return "$who 加杠 ${tile()}"
            "ankan" -> {
                val pai = event.getJSONArray("consumed").getString(0).removeSuffix("r")
                return "$who 暗杠 ${tileName(pai)}"
            }
            "reach_accepted" -> automatic = "$who 立直成立"
            "tsumo" -> automatic = if (actor == 0) "$who 摸入 ${tile()}" else "$who 摸牌"
        }
    }
    return automatic ?: if (board.needsPlayer()) "等待自家选择" else "牌局继续"
}
