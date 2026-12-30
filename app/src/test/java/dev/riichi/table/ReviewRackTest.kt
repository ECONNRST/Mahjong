package dev.riichi.table

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewRackTest {
    // Legal indices are deliberately shuffled. Two interchangeable ordinary
    // fives share a tile name with the draw but they send different signals.
    private fun board() = JSONObject("""
        {
          "hand":["5sr","5s","5s","N","5s"], "drawn":true,
          "legal":[[
            {"type":"reach"},
            {"type":"dahai","index":2,"pai":"5s"},
            {"type":"dahai","index":0,"pai":"5sr"},
            {"type":"dahai","index":4,"pai":"5s","tsumogiri":true},
            {"type":"dahai","index":1,"pai":"5s"},
            {"type":"dahai","index":3,"pai":"N"}
          ]]
        }
    """)

    @Test fun duplicateHeldTilesHaveIndependentTargetsAndOnePolicyValue() {
        val b = board()
        val rack = ReviewRack(b)
        assertEquals(mapOf(0 to 2, 1 to 4, 2 to 1, 3 to 5, 4 to 3), rack.actions)
        val advice = Advice(1, listOf(1 to .375, 4 to .125, 2 to .25, 3 to .125, 0 to .125))
        val values = rack.probability(advice)
        assertEquals(mapOf(1 to .5, 4 to .5, 2 to .25, 3 to .125), values)
        assertTrue(rack.hasCopies)
        assertTrue(rack.linked(1, 2))
        assertTrue(rack.linked(2, 1))
        assertTrue(rack.shared(4))
        assertFalse(rack.linked(0, 1))
        assertFalse(rack.linked(2, 4))
        assertFalse(rack.linked(-1, 5))
        assertFalse(rack.shared(2))
        assertFalse(rack.shared(3))
        // The compact labels and the full comparison must agree.
        val rows = DiscardRows(b, (1..5).map { Efficiency(it, 1, mapOf("E" to 1)) })
        val grouped = rows.probability(advice)
        for (action in rack.actions.values) assertEquals(grouped[checkNotNull(rows.key(action))], values[action])
    }

    @Test fun onlyExplicitlyScoredMovesGetANumber() {
        val rack = ReviewRack(board())
        val values = rack.probability(Advice(1, listOf(
            1 to .75, 0 to .25, 3 to 0.0, 5 to Double.NaN, -1 to .5, 98 to .3
        )))
        assertEquals(mapOf(1 to .75, 4 to .75, 3 to 0.0), values)
        assertEquals("0.0%", policyPercent(values[3]))
        assertEquals("—", policyPercent(values[2]))
        assertTrue(rack.probability(null).isEmpty())
        assertTrue(rack.probability(Advice(-1, listOf(1 to .5), "分析失败")).isEmpty())
    }

    @Test fun beforeRoundingNonZeroScoresNeverLookImpossibleOrCertain() {
        assertEquals("<0.1%", policyPercent(.00001))
        assertEquals("12.5%", policyPercent(.125))
        assertEquals(">99.9%", policyPercent(.99999))
        assertEquals("100.0%", policyPercent(1.0))
    }

    @Test fun skipFocusesTheRecordedDiscardAndTrialFocusesTheExactTrialCopy() {
        val rack = ReviewRack(board())
        assertEquals(1, rack.initialAction(selected = 1, retry = -1))
        assertEquals(4, rack.initialAction(selected = 1, retry = 4))
        assertEquals(3, rack.initialAction(selected = 0, retry = 3))
        assertNull(rack.initialAction(selected = 0, retry = -1))
        assertNull(rack.initialAction(selected = 1, retry = 0))
        assertNull(rack.initialAction(selected = 99, retry = -1))
    }

    @Test fun invalidOrUnavailableMovesCannotCreateInteractiveHandSlots() {
        val b = board()
        with(b.actions()) {
            getJSONObject(1).put("index", 9)
            getJSONObject(2).put("actor", 1)
            getJSONObject(3).put("pai", "4s")
            getJSONObject(4).put("type", "pon")
            getJSONObject(5).remove("index")
        }
        assertTrue(ReviewRack(b).actions.isEmpty())
        assertFalse(ReviewRack(b).hasCopies)
        assertTrue(ReviewRack(JSONObject()).actions.isEmpty())
    }
}
