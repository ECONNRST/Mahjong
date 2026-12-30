package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewStatsTest {
    private fun decision(selected: Int, kyoku: Int = 1, honba: Int = 0, wind: Int = 0): Decision {
        val legal = JSONArray()
        listOf("5m", "5m", "5mr", "5m", "E").forEachIndexed { i, tile ->
            legal.put(JSONObject().put("type", "dahai").put("actor", 0).put("index", i)
                .put("pai", tile).put("tsumogiri", i == 3))
        }
        legal.put(JSONObject().put("type", "reach").put("actor", 0))
        val board = JSONObject().put("wind", wind).put("kyoku", kyoku).put("honba", honba)
            .put("legal", JSONArray().put(legal))
        return Decision(0, board, selected, marked = false)
    }

    private val policy = Advice(0, listOf(0 to .4, 1 to .3, 2 to .2, 3 to .1))

    @Test fun equivalentSlotsDoNotOccupyTheSecondRank() {
        assertEquals(Agreement.First, decision(1).agreement(policy))
        assertEquals(Agreement.Second, decision(2).agreement(policy))
        assertEquals(Agreement.Other, decision(3).agreement(policy))
        assertEquals(Agreement.Other, decision(4).agreement(policy))
        assertEquals(Agreement.Single, decision(0).agreement(Advice(1, listOf(0 to .6, 1 to .4))))
        assertFalse(decision(2).isDifference(Advice(0, listOf(0 to .75))))
        assertTrue(decision(2).isDifference(policy))
        assertFalse(decision(1).isDifference(policy))
    }

    @Test fun aggregatedDeclarationDoesNotReplaceTheModelsFirstChoice() {
        val joint = Advice(0, listOf(5 to .6, 0 to .3, 3 to .1))
        assertEquals(Agreement.First, decision(0).agreement(joint))
        assertEquals(Agreement.Second, decision(5).agreement(joint))
        assertEquals(Agreement.Other, decision(3).agreement(joint))
        val filtered = Advice(3, listOf(3 to .14, 0 to .03))
        assertEquals(Agreement.Second, decision(1).agreement(filtered))
    }

    @Test fun invalidOrMissingAnswersCannotBecomeDisagreements() {
        val row = decision(2)
        val invalid = listOf(
            policy.copy(error = "分析失败"), policy.copy(index = -1),
            Advice(0, emptyList()), Advice(0, listOf(0 to .5, 9 to .5)),
            Advice(0, listOf(0 to .5, 0 to .5)), Advice(0, listOf(2 to .6, 3 to .4)),
            Advice(0, listOf(0 to Double.NaN, 3 to .2)), Advice(0, listOf(0 to .9, 3 to .6)),
            Advice(0, listOf(0 to 0.0, 3 to 0.0))
        )
        for (answer in invalid) {
            assertEquals(Agreement.Failed, row.agreement(answer))
            assertFalse(row.isDifference(answer))
            assertNull(row.matchesAdvice(answer))
        }
        assertEquals(Agreement.Failed, decision(6).agreement(policy))
        val unscored = handStats(listOf(row, row, row), 0, 2, mapOf(
            0 to invalid.first(), 1 to Advice(0, listOf(0 to 1.0))))
        assertEquals(2, unscored.done)
        assertEquals(1, unscored.failed)
        assertEquals(0, unscored.compared)
        assertNull(unscored.firstRate)
        assertNull(unscored.topTwoRate)
        assertTrue(unscored.differences.isEmpty())
        assertFalse(unscored.complete)
    }

    @Test fun summaryWeightsActualChoicesAndIgnoresRetriesAndForcedMoves() {
        val rows = listOf(decision(0), decision(1), decision(2), decision(3, honba = 1),
            decision(1, 2), decision(0, 2), decision(2, 2, wind = 1))
        val review = Review(12, rows, 2, hintsVisible = true, advice = policy)
        var stats = review.statistics()
        assertEquals(listOf(0..2, 3..3, 4..5, 6..6), stats.hands.map { it.start..it.end })
        assertEquals(0, stats.done)
        val answers = (0..4).associateWith { policy } +
            (5 to Advice(0, listOf(0 to 1.0))) + (6 to Advice(-1, emptyList(), "失败"))
        for ((index, answer) in answers) stats = stats.record(index, rows[index].agreement(answer))
        assertTrue(stats.complete)
        assertEquals(7, stats.done)
        assertEquals(1, stats.failed)
        assertEquals(5, stats.compared)
        assertEquals(3, stats.first)
        assertEquals(4, stats.topTwo)
        assertEquals(60, stats.firstRate)
        assertEquals(80, stats.topTwoRate)
        assertEquals(listOf(2, 3), stats.differences)
        val first = handStats(rows, 0, 2, answers)
        assertEquals(67, first.firstRate)
        assertEquals(100, first.topTwoRate)
        assertEquals(first.outcomes, stats.hands.first().outcomes)
        assertEquals(listOf(3), stats.hands[1].differences)
        val retry = stats.restarting()
        assertTrue(retry.running)
        assertFalse(retry.complete)
        assertEquals(6, retry.done)
        assertEquals(0, retry.failed)
        assertEquals(1, stats.failed)
        val updated = retry.record(6, rows[6].agreement(policy)).running(false)
        assertEquals(6, updated.compared)
        assertEquals(50, updated.firstRate)
        assertEquals(83, updated.topTwoRate)
        assertTrue(updated.complete)
        assertFalse(updated.running)
    }

    @Test fun directionalSearchVisitsGapsBeforeAnyKnownDifferenceAndPreservesBlindMode() {
        val rows = List(7) { decision(if (it % 2 == 0) 2 else 0) }
        val opening = Review(1, rows, 3)
        val stats = opening.statistics().record(0, Agreement.Second).record(1, Agreement.First)
            .record(4, Agreement.Failed).record(5, Agreement.Single).record(6, Agreement.Other)
        val blind = opening.copy(stats = stats, search = DifferenceSearch(-1, 3))
        assertEquals(listOf(2, 1, 0), blind.differenceRange(-1).toList())
        assertEquals(listOf(4, 5, 6), blind.differenceRange(1).toList())
        assertEquals(listOf(3, 4, 5, 6), blind.differenceRange(0).toList())
        assertNull(blind.knownComparison(2))
        assertNull(blind.knownComparison(4))
        assertEquals(Agreement.First, blind.knownComparison(1))
        assertEquals(Agreement.Single, blind.knownComparison(5))
        assertEquals(Agreement.Second, blind.knownComparison(0))
        val target = blind.atChoice(0, blind.hintsVisible, policy)
        assertFalse(target.hintsVisible)
        assertNull(target.advice)
        assertNull(target.search)
        assertTrue(target.differenceRange(-1).isEmpty())
        val revealed = blind.copy(hintsVisible = true, advice = policy)
        assertNull(revealed.knownComparison(6))
        val next = revealed.atChoice(6, revealed.hintsVisible, policy)
        assertTrue(next.hintsVisible)
        assertEquals(policy, next.advice)
        assertTrue(next.differenceRange(1).isEmpty())
    }
}
