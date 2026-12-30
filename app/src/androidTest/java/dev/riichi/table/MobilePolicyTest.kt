package dev.riichi.table

import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MobilePolicyTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private var maxError = 0.0

    private fun report(line: String) {
        Log.i("MobilePolicyTest", line)
        runner.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
    }

    private fun ms(ns: Long) = String.format(Locale.ROOT, "%.2fms", ns / 1_000_000.0)

    private fun stats(times: List<Long>): String {
        if (times.isEmpty()) return "n=0"
        val sorted = times.sorted()
        fun percentile(p: Int) = ms(sorted[(p * sorted.size - 1) / 100])
        return "n=${sorted.size} p50=${percentile(50)} p95=${percentile(95)} max=${ms(sorted.last())}"
    }

    private class Sample(board: JSONObject, val seat: Int) {
        val events = board.eventsFor(seat)
        val legal = board.actions(seat)
        lateinit var reference: Advice
        fun choose(ai: Ai) = ai.choose(seat, events, legal)
    }

    private class Turn(val board: JSONObject, val discardBy: Int) {
        val moves = (1..3).filter { board.actions(it).length() > 1 }.map { Sample(board, it) }
        val humanDiscard = board.needsPlayer() && (0 until board.actions().length()).any {
            board.actions().getJSONObject(it).getString("type") == "dahai"
        }
    }

    // Generate the same legal inputs for every mode. Take the first available
    // pon at seat zero to include the call and the following discard.
    private fun fixture(count: Int): List<Turn> = MatchRules().use { rules ->
        val turns = mutableListOf<Turn>()
        var board = rules.open(42)
        var decisions = 0
        var discarded = -1
        var called = false
        while (decisions < count) {
            check(!board.getBoolean("done") && turns.size < 200)
            if (board.settled()) {
                board = rules.advance(emptyList())
                discarded = -1
                continue
            }
            val turn = Turn(board, discarded)
            turns.add(turn)
            decisions += turn.moves.size
            discarded = -1
            val batch = List(4) { seat ->
                val legal = board.actions(seat)
                val pon = if (called || seat != 0) null else (0 until legal.length()).firstOrNull {
                    legal.getJSONObject(it).getString("type") == "pon"
                }
                val choice = pon ?: board.getJSONArray("fallback").getInt(seat)
                if (legal.optJSONObject(choice)?.getString("type") == "dahai") discarded = seat
                choice
            }
            board = rules.advance(batch)
            if (!called) {
                val melds = board.getJSONArray("players").getJSONObject(0).getJSONArray("melds")
                called = (0 until melds.length()).any { melds.getJSONObject(it).getString("type") == "pon" }
            }
        }
        check(called && turns.flatMap { it.moves }.map { it.seat }.toSet() == setOf(1, 2, 3))
        turns
    }

    private fun verify(sample: Sample, actual: Advice, serial: Boolean = false) {
        val where = "seat=${sample.seat} events=${sample.events.length()}"
        assertNull(where, actual.error)
        assertTrue(where, actual.index in 0 until sample.legal.length())
        if (serial) {
            sample.reference = actual
            return
        }
        val expected = sample.reference
        assertEquals(where, expected.index, actual.index)
        assertEquals(where, expected.candidates.map { it.first }, actual.candidates.map { it.first })
        expected.candidates.zip(actual.candidates).forEach { (a, b) ->
            maxError = maxOf(maxError, abs(a.second - b.second))
            assertEquals(where, a.second, b.second, 1e-6)
        }
    }

    private suspend fun trial(ai: Ai, turns: List<Turn>, review: Sample, mode: Int, prime: Boolean = false) {
        val label = if (prime) "primed" else if (mode == 1) "serial" else "auto"
        assertTrue(ai.configureGemm(mode))
        val initialThreads = ai.activeThreads()
        if (mode == 1) assertEquals(0, initialThreads)
        var firstThreads = initialThreads
        val choose = mutableListOf<Long>()
        val afterDiscard = mutableListOf<Long>()
        val afterMine = mutableListOf<Long>()
        val warm = mutableListOf<Long>()
        for (turn in turns) {
            if (prime && turn.humanDiscard) {
                // Only the observations available BEFORE the human picks a
                // tile. Warm all three seats without looking ahead at claims.
                val start = System.nanoTime()
                for (seat in 1..3) {
                    val prefix = turn.board.eventsFor(seat)
                    val more = ai.prime(seat, prefix) { true }
                    if (ai.activeThreads() != 0) assertEquals(0, more)
                }
                warm.add(System.nanoTime() - start)
            }
            if (turn.moves.isEmpty()) continue
            var batch = 0L
            for (move in turn.moves) {
                val start = System.nanoTime()
                val answer = move.choose(ai)
                val elapsed = System.nanoTime() - start
                if (choose.isEmpty()) firstThreads = ai.activeThreads()
                choose.add(elapsed)
                batch += elapsed
                verify(move, answer, mode == 1)
            }
            // Multiple opponents may need to answer the same discard.
            if (turn.discardBy >= 0) afterDiscard.add(batch)
            if (turn.discardBy == 0) afterMine.add(batch)
        }
        check(afterMine.isNotEmpty())
        report("$label threads init=$initialThreads first=$firstThreads warm=${ai.activeThreads()} " +
            "choose ${stats(choose)} first=${ms(choose.first())} total=${ms(choose.sum())}")
        report("$label after discard ${stats(afterDiscard)} after seat 0 ${stats(afterMine)}")
        if (prime) report("prime all seats ${stats(warm)} total=${ms(warm.sum())}")
        if (!prime) {
            val start = System.nanoTime()
            val answer = ai.review(review.events, review.legal) { true }
            val elapsed = System.nanoTime() - start
            verify(review, answer, mode == 1)
            report("$label first review events=${review.events.length()} ${ms(elapsed)}")
        }
    }

    @Test
    fun primedPolicy() = runBlocking {
        check(BuildConfig.DEBUG && runner.targetContext.packageName.endsWith(".qa"))
        val args = InstrumentationRegistry.getArguments()
        val count = args.getString("mobileSteps")?.toIntOrNull()?.coerceIn(30, 50) ?: 36
        val turns = fixture(count)
        val review = Sample(turns.last { it.humanDiscard && it.board.eventsFor(0).length() in 16..48 }.board, 0)
        val moves = turns.flatMap { it.moves }
        val short = moves.first { it.events.length() >= 9 }
        report("seed=42 pon opponent decisions=${moves.groupingBy { it.seat }.eachCount()} review seat=0")
        val ai = Ai(runner.targetContext)
        try {
            assertNull(ai.init(accelerated = true))
            trial(ai, turns, review, 1)
            trial(ai, turns, review, 0)
            trial(ai, turns, review, 0, prime = true)
            check(moves.any { it.reference.candidates.isNotEmpty() } && review.reference.candidates.isNotEmpty())

            assertTrue(ai.configureGemm(0))
            assertEquals(-1, ai.prime(0, review.events) { true })
            assertEquals(1, ai.prime(short.seat, short.events, oneSlice = true) { true })
            var activeChecks = 0
            assertEquals(-1, ai.prime(short.seat, short.events) { ++activeChecks == 1 })
            var polls = 0
            val stopped = runCatching { ai.review(review.events, review.legal) { ++polls < 4 } }
            assertTrue(stopped.exceptionOrNull() is CancellationException)
            verify(short, short.choose(ai))
            verify(review, ai.review(review.events, review.legal) { true })
            val other = moves.first { it.seat != short.seat && it.events.length() >= 9 }
            var livePolls = 0
            val paused = runCatching { ai.choose(other.seat, other.events, other.legal) { ++livePolls < 4 } }
            assertTrue(paused.exceptionOrNull() is CancellationException)
            assertEquals(4, livePolls)
            verify(other, ai.choose(other.seat, other.events, other.legal) { true })
            assertTrue(ai.configureGemm(0))
            assertEquals(1, ai.prime(other.seat, other.events, oneSlice = true) { true })
            assertTrue(ai.acceleration(false))
            assertEquals(0, ai.activeThreads())
            verify(other, other.choose(ai))
            assertTrue(ai.acceleration(true))
            verify(other, other.choose(ai))
            val oracle = args.getString("mobileOracle") != "false"
            if (oracle) {
                assertTrue(ai.configureGemm(3))
                verify(short, short.choose(ai))
            }
            report("Policy OK maxProbabilityError=$maxError cancellation and switching OK oracle=$oracle")
        } finally {
            ai.configureGemm(0)
            ai.close()
        }
    }
}
