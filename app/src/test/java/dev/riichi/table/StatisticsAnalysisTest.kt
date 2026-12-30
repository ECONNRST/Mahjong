package dev.riichi.table

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class StatisticsAnalysisTest {
    private fun decision(step: Int, selected: Int, count: Int = 5): Decision {
        val moves = JSONArray()
        for ((slot, face) in listOf("5m", "5m", "5mr", "5m").take(count).withIndex()) {
            moves.put(JSONObject().put("type", "dahai").put("actor", 0).put("index", slot)
                .put("pai", face).put("tsumogiri", slot == 3))
        }
        if (count == 5) moves.put(JSONObject().put("type", "reach").put("actor", 0))
        val board = JSONObject().put("legal", JSONArray().put(moves))
        return Decision(step, board, selected, false)
    }

    // Grouping all reach + discard combinations needn't preserve the
    // original first choice. The first two slots are interchangeable.
    private val policy = Advice(0, listOf(4 to .5, 0 to .3, 2 to .1, 3 to .1))

    @Test fun countsMatchTheReviewDirectoryForEveryKindOfOutcome() = runBlocking {
        val decisions = listOf(0, 1, 2, 3, 4, 0, 1).mapIndexed { i, choice -> decision(i, choice) }
        val answers = decisions.indices.associateWith { i ->
            when (i) {
                5 -> Advice(0, listOf(0 to .6, 1 to .4))
                6 -> Advice(-1, emptyList(), "分析失败")
                else -> policy
            }
        }
        val review = handStats(decisions, 0, decisions.lastIndex, answers)
        val analysis = StatisticsAnalysis { answers.getValue(it.step) }
        val outcomes = decisions.map { analysis.compare(9L, it) }
        val result = StatisticsMatch(outcomes.sumOf { it.hit }, outcomes.sumOf { it.counted },
            outcomes.count { it == Agreement.Failed })
        assertEquals(StatisticsMatch(2, 5, 1), result)
        assertEquals(StatisticsMatch(review.first, review.compared, review.failed), result)
    }

    @Test fun reuseOnlyValidatedAnswersFromTheSameMatchAndStep() = runBlocking {
        val workerCalls = mutableListOf<Int>()
        val analysis = StatisticsAnalysis {
            workerCalls.add(it.step)
            if (it.step == 14) Advice(0, listOf(0 to .7, 0 to .3)) else policy
        }
        analysis.prepare(9L, 3, decision(3, 0).board)
        analysis.prepare(9L, 3, decision(3, 0).board)
        assertNull(analysis.ready(8L, decision(3, 0)))
        assertNull(analysis.ready(9L, decision(10, 0)))
        assertEquals(Agreement.First, analysis.compare(9L, decision(3, 1)))
        assertEquals(Agreement.Second, analysis.ready(9L, decision(3, 4)))
        assertEquals(Agreement.Other, analysis.ready(9L, decision(3, 2)))
        analysis.prepare(9L, 14, decision(14, 0).board)
        assertNull(analysis.ready(9L, decision(14, 0)))
        assertEquals(listOf(3, 14), workerCalls)
        analysis.clear()
        assertNull(analysis.ready(9L, decision(3, 1)))
    }

    @Test fun forcedCopiesAndMissingAnswersNeverBecomeMisses() = runBlocking {
        val analysis = StatisticsAnalysis {
            when (it.step) {
                15 -> Advice(0, listOf(0 to 2.0))
                22 -> Advice(-1, emptyList(), "未加载")
                31 -> policy
                else -> throw AssertionError("No inference needed for a forced choice")
            }
        }
        val forced = listOf(decision(1, 0, 1), decision(4, 1, 2))
        val rows = forced + listOf(decision(15, 0), decision(22, 0), decision(31, 1))
        for (d in forced) analysis.prepare(1L, d.step, d.board)
        assertEquals(listOf(Agreement.Single, Agreement.Single, Agreement.Failed, Agreement.Failed,
            Agreement.First), rows.map { analysis.compare(1L, it) })
    }

    @Test fun leavingCancelsTheCurrentInferenceAndSkipsTheRemainingSteps() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val steps = mutableListOf<Int>()
        val analysis = StatisticsAnalysis {
            steps.add(it.step)
            started.complete(Unit)
            awaitCancellation()
        }
        val worker = launch {
            analysis.prepare(7L, 3, decision(3, 0).board)
            analysis.compare(7L, decision(14, 0))
            fail("A cancelled scan must not publish a partial match")
        }
        withTimeout(5000) {
            started.await()
            worker.cancelAndJoin()
        }
        assertTrue(worker.isCancelled)
        assertNull(analysis.ready(7L, decision(3, 0)))
        assertEquals(listOf(3), steps)
    }

    @Test fun nativeCancellationIsNotARecoverableFailure() = runBlocking {
        val analysis = StatisticsAnalysis { throw CancellationException("stopped") }
        try {
            analysis.compare(7L, decision(3, 0))
            fail("Expected cancellation")
        } catch (cancelled: CancellationException) {
            assertEquals("stopped", cancelled.message)
        }
    }
}
