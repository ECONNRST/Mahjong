package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ReviewRowsTest {
    private fun choice(step: Int, kyoku: Int, honba: Int = 0, reach: Boolean = false): Decision {
        val actions = JSONArray("""[{"type":"dahai","pai":"1s"},{"type":"dahai","pai":"8p"}]""")
        if (reach) actions.put(JSONObject().put("type", "reach"))
        val board = JSONObject().put("wind", 0).put("kyoku", kyoku).put("honba", honba)
            .put("legal", JSONArray().put(actions))
        return Decision(step, board, 0, false)
    }

    @Test fun directoryBeforeAnalysisFollowsDecisionIndicesIncludingRepeats() {
        val positions = ReviewPositions(listOf(choice(4, 1), choice(7, 1),
            choice(16, 1, 1), choice(25, 2), choice(27, 2)))
        val stats = positions.emptyStats()
        assertEquals(listOf(0..1, 2..2, 3..4), stats.hands.map { it.start..it.end })
        assertEquals("分析全场", stats.analysisAction())
        assertEquals(0, stats.done)
        for (hand in stats.hands) {
            assertEquals("—", rateLabel(hand.firstRate))
            assertEquals("—", rateLabel(hand.topTwoRate))
            assertEquals("未分析", hand.differenceLabel())
        }
    }

    @Test fun missingSingleAndFailedResultsAreDistinctFromARealZero() {
        val single = HandStats(0, listOf(Agreement.Single))
        val failed = HandStats(1, listOf(Agreement.Failed))
        assertEquals("暂无可比项", single.differenceLabel())
        assertEquals("分析失败", failed.differenceLabel())
        assertEquals("—", rateLabel(single.firstRate))
        assertEquals("—", rateLabel(failed.topTwoRate))
        val partial = HandStats(2, listOf(Agreement.Second, null))
        assertEquals("0%", rateLabel(partial.firstRate))
        assertEquals("100%", rateLabel(partial.topTwoRate))
        assertEquals("分歧 1 手", partial.differenceLabel())
        val stats = ReviewStats(listOf(single, failed, partial))
        assertEquals("继续分析", stats.analysisAction())
        assertEquals("暂停分析", stats.running(true).analysisAction())
        val complete = stats.record(3, Agreement.First)
        assertEquals("重试失败项", complete.analysisAction())
        assertEquals("50%", rateLabel(complete.firstRate))
        assertNull(complete.record(1, Agreement.Other).analysisAction())
    }

    @Test fun filteredRowsKeepLocalNumbersAndMaskFollowingChoicesBeforeFiltering() {
        val decisions = listOf(choice(3, 1), choice(9, 2, reach = true), choice(10, 2),
            choice(14, 2), choice(17, 2))
        val hand = HandStats(1, listOf(Agreement.First, Agreement.Second, null, Agreement.Other))
        val moments = reportMoments(decisions, hand.start..hand.end)
        val rows = hand.reportRows(moments).filter { it.result?.different == true }
        assertEquals(hand.differences, rows.map { it.index })
        assertEquals(listOf(2, 4), rows.map { it.number })
        assertNull(rows.first().moment)
        assertNotNull(rows.last().moment)
    }
}
