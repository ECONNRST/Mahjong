package dev.riichi.table

import org.json.JSONObject

/** Seats 0..3, riichi pot 4, temporary tenpai payment pool 5. Amounts are positive points. */
internal data class ScoreTransfer(
    val from: Int,
    val to: Int,
    val amount: Int,
    val deposit: Boolean = false
)

private const val POT = 4
private const val TENPAI_POOL = 5

private fun exactInt(value: Any?): Int? {
    val number = value as? Number ?: return null
    val int = number.toInt()
    return int.takeIf { it.toDouble() == number.toDouble() && it != Int.MIN_VALUE }
}

private fun JSONObject.seatAmounts(key: String): List<Int>? {
    val array = optJSONArray(key) ?: return null
    if (array.length() != 4) return null
    return (0..3).map { seat -> exactInt(array.opt(seat)) ?: return null }
}

/**
 * Animate only settlement payments. The hand-wide deltas also contain earlier
 * reach payments, so using them would charge players for those sticks twice.
 */
internal fun scoreTransfers(result: JSONObject): List<ScoreTransfer> {
    val paths = mutableListOf<ScoreTransfer>()
    val wins = result.optJSONArray("wins")
    if (result.has("wins") && wins == null) return emptyList()
    if (wins != null && wins.length() > 0) {
        // Keep separate hora events. A multi-ron has different recipients,
        // and liability can make the actual payer differ from the discarder.
        val winners = mutableSetOf<Int>()
        for (i in 0 until wins.length()) {
            val win = wins.optJSONObject(i) ?: return emptyList()
            val actor = exactInt(win.opt("actor")) ?: return emptyList()
            val amounts = win.seatAmounts("deltas") ?: return emptyList()
            val pot = exactInt(win.opt("deposits")) ?: return emptyList()
            if (actor !in 0..3 || !winners.add(actor) || amounts[actor] <= pot ||
                pot < 0 || pot % 1000 != 0 || (i != 0 && pot != 0) ||
                amounts.sumOf { it.toLong() } != pot.toLong()
            ) return emptyList()

            for (seat in amounts.indices) {
                if (seat == actor) continue
                if (amounts[seat] > 0) return emptyList()
                if (amounts[seat] < 0) paths += ScoreTransfer(seat, actor, -amounts[seat])
            }
            if (pot > 0) paths += ScoreTransfer(POT, actor, pot, deposit = true)
        }
        return paths
    }

    val draw = result.seatAmounts("drawDeltas")
    if (draw != null && draw.sumOf { it.toLong() } == 0L) {
        val payers = draw.indices.filter { draw[it] < 0 }
        val recipients = draw.indices.filter { draw[it] > 0 }
        // Collect the 3,000 points before disbursing them. A two-tenpai draw
        // gives no evidence of any particular payer-to-recipient pairing.
        if (result.optString("reason") == "荒牌流局" &&
            payers.size == 2 && recipients.size == 2 &&
            payers.all { draw[it] == -1500 } && recipients.all { draw[it] == 1500 }
        ) {
            for (seat in payers) paths += ScoreTransfer(seat, TENPAI_POOL, -draw[seat])
            for (seat in recipients) paths += ScoreTransfer(TENPAI_POOL, seat, draw[seat])
        } else if (recipients.size == 1) {
            for (seat in payers) paths += ScoreTransfer(seat, recipients.single(), -draw[seat])
        } else if (payers.size == 1 && result.optString("reason") != "流局满贯") {
            // Multiple nagashi winners may also have paid each other.
            for (seat in recipients) paths += ScoreTransfer(payers.single(), seat, draw[seat])
        }
    }

    // A match-ending draw can award the remaining pot even when the draw
    // payments themselves are ambiguous or the board leader paid a penalty.
    val award = result.seatAmounts("finalDeposits") ?: return paths
    val winner = award.indices.singleOrNull { award[it] != 0 } ?: return paths
    if (award[winner] > 0 && award[winner] % 1000 == 0) {
        paths += ScoreTransfer(POT, winner, award[winner], deposit = true)
    }
    return paths
}
