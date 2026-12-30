package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HandReportTest {
    private fun choice(kyoku: Int = 1, honba: Int = 0, index: Int = 0): Decision {
        val actions = JSONArray()
        for ((i, name) in listOf("5m", "5m", "5mr", "5m").withIndex()) {
            actions.put(JSONObject().put("type", "dahai").put("index", i).put("pai", name)
                .put("tsumogiri", i == 3))
        }
        actions.put(JSONObject().put("type", "reach"))
        val board = JSONObject().put("legal", JSONArray().put(actions))
            .put("wind", 0).put("kyoku", kyoku).put("honba", honba)
        return Decision(0, board, index, false)
    }

    @Test
    fun repeatedDealersAreSeparateHands() {
        val rows = listOf(choice(), choice(1,1), choice(1,1), choice(1,1),
            choice(2,2), choice(3), choice(3))
        for ((i, expected) in listOf(0..0, 1..3, 1..3, 1..3, 4..4, 5..6, 5..6).withIndex()) {
            assertEquals(expected, Review(4, rows, i).thisHand())
        }
    }

    @Test
    fun matchesAChoiceWithTheSameTileAndDiscardMethod() {
        val advice = Advice(0, listOf(0 to 1.0))
        assertEquals(true, choice(index = 1).matchesAdvice(advice))
        assertEquals(false, choice(index = 2).matchesAdvice(advice))
        assertEquals(false, choice(index = 3).matchesAdvice(advice))
        assertEquals(false, choice(index = 4).matchesAdvice(advice))
        assertEquals(true, choice(index = 4).matchesAdvice(Advice(4, listOf(4 to .82))))
    }

    @Test
    fun invalidAnswersDoNotBecomeDisagreements() {
        val d = choice()
        assertNull(d.matchesAdvice(Advice(-1, emptyList())))
        assertNull(d.matchesAdvice(Advice(5, emptyList())))
        assertNull(d.matchesAdvice(Advice(0, emptyList(), "Unavailable")))
        assertNull(choice(index = -1).matchesAdvice(Advice(0, emptyList())))
    }
}
