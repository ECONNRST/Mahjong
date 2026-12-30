package dev.riichi.table

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** Used only for importing the pre-ledger, per-game cache. */
internal data class StatisticsMatch(val hits: Int, val compared: Int, val failed: Int = 0)

/**
 * A private answer for the current self-seat turn. It has no path to the
 * table's input, hint state or policy selection. No outcome is committed
 * until the actual, independently chosen move reaches Journal.commit.
 */
internal class StatisticsAnalysis(private val advise: suspend (Decision) -> Advice) {
    private data class Pending(val game: Long, val step: Int, val answer: Advice)
    @Volatile private var pending: Pending? = null

    fun clear() { pending = null }

    fun ready(game: Long, decision: Decision): Agreement? {
        if (decision.onlyOneChoice()) return Agreement.Single
        val saved = pending ?: return null
        if (saved.game != game || saved.step != decision.step) return null
        return decision.agreement(saved.answer).takeUnless { it == Agreement.Failed }
    }

    suspend fun prepare(game: Long, step: Int, board: JSONObject) {
        // Slot zero only lets us validate and collapse equivalent legal
        // actions. The model consumes public events and legal actions alone.
        val probe = Decision(step, board, 0, false)
        if (ready(game, probe) != null) return
        val answer = advise(probe)
        currentCoroutineContext().ensureActive()
        if (probe.agreement(answer) != Agreement.Failed) pending = Pending(game, step, answer)
    }

    suspend fun compare(game: Long, decision: Decision): Agreement {
        currentCoroutineContext().ensureActive()
        ready(game, decision)?.let { return it }
        val result = decision.agreement(advise(decision))
        currentCoroutineContext().ensureActive()
        return result
    }
}
