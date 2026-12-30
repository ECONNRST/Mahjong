package dev.riichi.table

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/** Scores follow the original seats. All counts and points are for seat zero. */
internal data class MatchFacts(
    val scores: List<Int>,
    val hands: Int,
    val riichi: Int,
    val wins: Int,
    val dealtIn: Int,
    val open: Int,
    val winPoints: Long,
) {
    internal fun includingSettlement(board: JSONObject): MatchFacts {
        val result = board.getJSONObject("result")
        val before = result.getJSONArray("before")
        val after = result.getJSONArray("scores")
        check(before.length() == 4 && after.length() == 4 &&
            (0..3).all { before.getInt(it) == scores[it] }) { "小局结算点数不连续" }
        val balances = List(4) { after.getInt(it) }
        check(balances.sumOf { it.toLong() } + board.getLong("sticks") * 1000L == 100_000L) {
            "四家结算点数与供托不符"
        }

        // A declaration tile can be ronned before the stick is accepted.
        val paid = result.getJSONArray("riichiPaid").getInt(0)
        val melds = board.getJSONArray("players").getJSONObject(0).getJSONArray("melds")
        val opened = (0 until melds.length()).any {
            when (melds.getJSONObject(it).getString("type")) {
                "chi", "pon", "daiminkan", "kakan" -> true
                "ankan" -> false
                else -> error("无法识别的副露类型")
            }
        }

        var points = 0L
        var dealtInThisHand = false
        val winners = result.getJSONArray("wins")
        for (i in 0 until winners.length()) {
            val win = winners.getJSONObject(i)
            if (win.getInt("actor") == 0) {
                // Each hora includes honba and its own pot award. Hand-wide
                // deltas would also subtract our earlier riichi payment.
                val award = win.getJSONArray("deltas").getLong(0) - win.getLong("deposits")
                check(points == 0L && award > 0L) { "自家和牌点数无效" }
                points = award
            } else if (win.getInt("target") == 0) {
                // A single discard can win for multiple opponents. Paying
                // another player's tsumo or liability alone is not a deal-in.
                dealtInThisHand = true
            }
        }
        return MatchFacts(
            scores = balances, hands = hands + 1,
            riichi = if (paid > 0) riichi + 1 else riichi,
            wins = if (points > 0) wins + 1 else wins,
            dealtIn = if (dealtInThisHand) dealtIn + 1 else dealtIn,
            open = if (opened) open + 1 else open,
            winPoints = winPoints + points,
        )
    }
}

internal suspend fun replayMatchFacts(save: Save): MatchFacts {
    check(save.done && save.history.isNotEmpty()) { "牌谱尚未完赛或缺少记录" }
    return recoverMatchFacts(save).first
}

/**
 * One-time import for games created before the per-game ledger. An unfinished
 * game may be paused at settlement (before the empty acknowledgement batch),
 * or part-way into the following hand. Keep only completed settlements.
 */
internal suspend fun recoverMatchFacts(save: Save): Pair<MatchFacts, Int> = withContext(Dispatchers.Default) {
    val history = save.history
    check(!save.done || history.isNotEmpty()) { "牌谱缺少记录" }
    var facts = MatchFacts(List(4) { 25_000 }, 0, 0, 0, 0, 0, 0L)
    var through = 0
    try {
        MatchRules().use { rules ->
            // Empty batches acknowledge the preceding settlement. A finished
            // match has no final acknowledgement. Replaying each prefix in
            // native code avoids encoding four full views for every move.
            for (end in 0..history.size) {
                ensureActive()
                val last = end == history.size
                if (!last && history[end].isNotEmpty()) {
                    check(history[end].size == 4) { "对局动作数量无效" }
                    continue
                }
                val board = rules.open(save.seed, history.subList(0, end), save.south, save.originSeat)
                ensureActive()
                check(board.getBoolean("south") == save.south &&
                    board.getBoolean("done") == (last && save.done)) { "对局结算与牌谱进度不符" }
                if (last && !save.done && !board.settled()) break
                check(board.settled()) { "牌谱缺少小局结算" }
                facts = facts.includingSettlement(board)
                through = end
            }
        }
    } catch (e: JSONException) {
        throw IllegalStateException("牌谱结算记录不完整", e)
    }
    ensureActive()
    if (save.done) check(facts.scores.sumOf { it.toLong() } == 100_000L) { "终局供托尚未结清" }
    facts to through
}
