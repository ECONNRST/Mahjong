package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveHintTest {
    private fun board() = JSONObject("""
        {
            "hand":["5p","5pr","S","5p"], "drawn":true,
            "legal":[[
                {"type":"reach","actor":0},
                {"type":"dahai","actor":0,"pai":"5p","index":3,"tsumogiri":true},
                {"type":"dahai","actor":0,"pai":"5pr","index":1,"tsumogiri":false},
                {"type":"dahai","actor":0,"pai":"5p","index":0,"tsumogiri":false},
                {"type":"hora","actor":0,"target":0}
            ],[],[],[]],
            "events":[[{"type":"tsumo","actor":0,"pai":"5p"}],[],[],[]]
        }
    """)

    private fun JSONObject.hint(index: Int) = liveRecommendation(this, Advice(index, emptyList()))

    @Test fun physicalDiscardFollowsTheLegalMoveAndNeverChangesTheHand() {
        val b = board()
        val initial = b.toString()
        assertEquals("建议摸切五筒，第4张", b.hint(1)?.description)
        assertEquals("建议手切赤五筒，第2张", b.hint(2)?.description)
        assertEquals("建议手切五筒，第1张", b.hint(3)?.description)
        assertEquals("建议立直", b.hint(0)?.description)
        assertNull(b.hint(0)?.slot)
        assertEquals("建议自摸五筒", b.hint(4)?.description)
        assertEquals(initial, b.toString())
    }

    @Test fun repliesShowTheExactMeldOrPassWithoutPointingAtADiscard() {
        val b = board().put("drawn", false)
        b.put("hand", JSONArray("4p 4p 4p 5pr 6p 1s 2s 3s 1m 2m 3m E E".split(' ')))
        b.getJSONArray("events").put(0, JSONArray("""[{"type":"dahai","actor":3,"pai":"4p"}]"""))
        b.getJSONArray("legal").put(0, JSONArray("""[
            {"type":"chi","actor":0,"pai":"4p","consumed":["6p","5pr"]},
            {"type":"none","actor":0},
            {"type":"hora","actor":0,"target":3},
            {"type":"pon","actor":0,"pai":"4p","consumed":["4p","4p"]},
            {"type":"daiminkan","actor":0,"pai":"4p","consumed":["4p","4p","4p"]}
        ]"""))
        assertEquals(listOf(Face("4p", true), Face("5pr"), Face("6p")), b.hint(0)?.move?.tiles)
        assertEquals("建议过", b.hint(1)?.description)
        assertEquals("建议荣和四筒", b.hint(2)?.description)
        assertEquals("碰", b.hint(3)?.move?.verb)
        assertEquals(4, b.hint(4)?.move?.tiles?.size)
        for (i in 0..4) assertNull(b.hint(i)?.slot)
    }

    @Test fun invalidOrStaleAnswersNeverPointToAnotherTile() {
        val b = board()
        assertNull(b.hint(-1))
        assertNull(b.hint(5))
        assertNull(liveRecommendation(b, Advice(1, emptyList(), "分析失败")))
        b.actions().getJSONObject(0).put("actor", 2)
        b.actions().getJSONObject(1).put("index", 9)
        b.actions().getJSONObject(2).put("pai", "5p")
        for (index in 0..2) assertNull(b.hint(index))
        b.put("result", JSONObject())
        assertNull(b.hint(3))
    }
}
