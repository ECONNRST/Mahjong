package dev.riichi.table

import android.util.Log
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * One cancellable worker per game screen. Normal play only touches the current
 * game's ledger. The library consumes a ready StateFlow and has no reference
 * to replay, the model, or the journal.
 */
internal class LiveStatistics(
    private val journal: Journal,
    directory: File?,
    private val release: () -> Unit,
    advise: suspend (Decision) -> Advice,
) {
    private val worker = Mutex()
    private val analysis = StatisticsAnalysis(advise)
    private val legacy = directory?.let { StatisticsCache(it) }
    private val snapshot = MutableStateFlow(MatchStats())
    val results = snapshot.asStateFlow()

    /** Called by the input mailbox. Never wait for an inference or a disk read here. */
    fun ready(id: Long, decision: Decision): Agreement? = analysis.ready(id, decision)

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        currentCoroutineContext().ensureActive()
        // An incomplete old tape or an unavailable policy is isolated to
        // this match. Neither may stop a game or silently introduce a miss.
        Log.w("RiichiMatch", "Player statistics deferred", error)
        null
    }

    /** Only pre-upgrade games or an interrupted import lack a ledger. */
    private suspend fun restore(row: CountedGame): CountedGame {
        if (row.ledger != null) return row
        val game = row.game
        val saved = if (game.done && legacy != null) withContext(Dispatchers.IO) { legacy.read(game) } else null
        val (facts, through) = if (saved != null) saved.facts to game.nextStep else {
            val save = checkNotNull(journal.load(game.id))
            check(save.seed == game.seed && save.south == game.south && save.originSeat == game.originSeat &&
                save.history.size == game.nextStep)
            recoverMatchFacts(save)
        }
        if (game.done) check(facts.valid(game))
        currentCoroutineContext().ensureActive()
        // A simultaneous player action can supersede this import. The
        // journal only accepts an unchanged header and an absent ledger.
        check(journal.seedLedger(game, facts, through, saved?.match))
        return checkNotNull(journal.countedGame(game.id))
    }

    private suspend fun catchUp(row: CountedGame) {
        val ledger = checkNotNull(row.ledger)
        val id = row.game.id
        var cursor = if (ledger.revision == POLICY_REVISION) ledger.cursor else -1
        while (cursor < ledger.lastDecision) {
            currentCoroutineContext().ensureActive()
            val decision = checkNotNull(journal.nextDecision(id, cursor))
            check(decision.step in (cursor + 1)..ledger.lastDecision)
            val agreement = analysis.compare(id, decision)
            check(agreement != Agreement.Failed)
            currentCoroutineContext().ensureActive()
            check(journal.recordComparison(id, cursor, decision.step, agreement))
            cursor = decision.step
        }
    }

    /** Run after foreground prediction and opponent priming, never from a click. */
    suspend fun live(id: Long, step: Int, upcoming: JSONObject? = null): Boolean = withContext(Dispatchers.Default) {
        worker.withLock {
            attempt {
                val game = journal.countedGame(id) ?: return@attempt false
                if (game.game.nextStep != step) return@attempt false
                val row = restore(game)
                catchUp(row)
                if (upcoming != null) analysis.prepare(id, step, upcoming)
                if (row.game.done) clear()
                true
            } == true
        }
    }

    private fun clear() {
        analysis.clear()
        release()
    }

    suspend fun discard() = withContext(Dispatchers.Default) { worker.withLock { clear() } }

    /**
     * Warm the chart on entering the lobby or records, independently of the
     * Statistics button. Only pre-upgrade or interrupted games need work.
     * Publish complete summaries first and never expose a transient AI rate
     * from the opening moves of a still-incomplete game.
     */
    suspend fun archive(activeGame: Long? = null) = withContext(Dispatchers.Default) {
        worker.withLock {
            val rows = attempt { journal.countedGames().first().toMutableList() }
            if (rows == null) {
                snapshot.value = MatchStats(loading = false, error = "统计数据暂时无法读取")
                return@withLock
            }
            val failed = mutableSetOf<Long>()
            fun publish() { snapshot.value = statisticsSnapshot(rows, failed) }
            suspend fun finish(index: Int) {
                val id = rows[index].game.id
                val result = attempt {
                    catchUp(rows[index])
                    checkNotNull(journal.countedGame(id))
                }
                if (result == null) failed.add(id) else rows[index] = result
                publish()
            }
            publish()
            if (!snapshot.value.loading) return@withLock
            // A fast tap through the last settlement may have interrupted
            // one remaining comparison. Finish it before any old imports.
            val active = rows.indexOfFirst { it.game.id == activeGame }
            val latest = rows.getOrNull(active)
            val tail = latest?.ledger
            if (tail != null && latest.game.version == REPLAY_VERSION &&
                tail.through == latest.game.nextStep && tail.facts.valid(latest.game) &&
                tail.revision == POLICY_REVISION && tail.cursor < tail.lastDecision) {
                finish(active)
                clear()
            }
            // Batch chart invalidations when many older cached matches can
            // be imported in a burst. Never rebuild the whole chart per hand.
            var lastPublish = System.nanoTime()
            var changed = false
            val pending = mutableListOf<Int>()
            for (i in rows.indices) {
                ensureActive()
                val (game, ledger) = rows[i]
                if (game.id in failed || game.version != REPLAY_VERSION || game.nextStep <= 0) continue
                if (ledger == null) {
                    val imported = attempt { restore(rows[i]) }
                    if (imported == null) failed.add(game.id) else rows[i] = imported
                    changed = true
                    if (System.nanoTime() - lastPublish >= 150_000_000L) {
                        publish()
                        lastPublish = System.nanoTime()
                        changed = false
                    }
                }
                val saved = rows[i].ledger ?: continue
                if (saved.through != game.nextStep || !saved.facts.valid(game)) continue
                if (saved.lastDecision >= 0 && (saved.revision != POLICY_REVISION ||
                        saved.cursor < saved.lastDecision)) pending.add(i)
            }
            if (changed) publish()
            for (i in pending) {
                ensureActive()
                finish(i)
            }
            if (pending.isNotEmpty()) clear()
        }
    }
}
