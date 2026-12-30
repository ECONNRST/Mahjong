package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AiTest {
    private fun advise(legal: String, move: String) =
        matchAdvice(2, JSONArray(legal), JSONObject(move))

    @Test fun discardUsesLegalArrayIndexAndDistinguishesRedAndDrawnCopies() {
        val legal = """[
            {"type":"dahai","actor":2,"pai":"5pr","tsumogiri":false,"index":3},
            {"type":"dahai","actor":2,"pai":"5p","tsumogiri":false,"index":4},
            {"type":"dahai","actor":2,"pai":"5p","tsumogiri":false,"index":5},
            {"type":"dahai","actor":2,"pai":"5p","tsumogiri":true,"index":13}
        ]"""
        assertEquals(3, advise(legal, """{"type":"dahai","actor":2,"pai":"5p","tsumogiri":true}""").index)
        assertEquals(1, advise(legal, """{"type":"dahai","actor":2,"pai":"5p","tsumogiri":false}""").index)
        assertEquals(-1, advise(legal, """{"type":"dahai","actor":2,"pai":"5pr","tsumogiri":true}""").index)
    }

    @Test fun declarationAggregatesProbabilityButKeepsTheLiveChoice() {
        val result = advise(
            """[{"type":"reach","actor":2},{"type":"dahai","actor":2,"pai":"E","tsumogiri":true}]""",
            """{"type":"dahai","actor":2,"pai":"E","tsumogiri":true,"candidates":[
                {"type":"dahai","actor":2,"pai":"E","tsumogiri":true,"probability":0.4},
                {"type":"reach_dahai","actor":2,"pai":"E","tsumogiri":true,"probability":0.35},
                {"type":"reach_dahai","actor":2,"pai":"S","tsumogiri":false,"probability":0.25}
            ]}"""
        )
        assertEquals(1, result.index)
        assertNull(result.error)
        assertEquals(listOf(0 to 0.6, 1 to 0.4), result.candidates)
    }

    @Test fun afterDeclarationSkipsIllegalDiscardsWithoutRescaling() {
        val result = advise(
            """[{"type":"dahai","actor":2,"pai":"E","tsumogiri":true}]""",
            """{"type":"dahai","actor":2,"pai":"S","tsumogiri":false,"candidates":[
                {"type":"dahai","actor":2,"pai":"S","tsumogiri":false,"probability":0.3},
                {"type":"dahai","actor":2,"pai":"E","tsumogiri":true,"probability":0.18}
            ]}"""
        )
        assertEquals(Advice(0, listOf(0 to 0.18)), result)
    }

    @Test fun callsCompareSourceAndUnorderedConsumedTilesIncludingRedFives() {
        val legal = """[
            {"type":"chi","actor":2,"target":1,"pai":"4s","consumed":["5s","6s"]},
            {"type":"chi","actor":2,"target":1,"pai":"4s","consumed":["5sr","6s"]},
            {"type":"none","actor":2}
        ]"""
        val move = """{"type":"chi","actor":2,"target":1,"pai":"4s","consumed":["6s","5sr"]}"""
        assertEquals(1, advise(legal, move).index)
        assertEquals(-1, advise(legal, move.replace("target\":1", "target\":3")).index)
        assertEquals(2, advise(legal, """{"type":"none","candidates":[]}""").index)
        for ((type, tiles) in listOf("pon" to """["5m","5mr"]""", "daiminkan" to """["5m","5mr","5m"]""")) {
            val action = """{"type":"$type","actor":2,"target":0,"pai":"5m","consumed":$tiles}"""
            assertEquals(0, advise("[$action]", action).index)
            assertEquals(-1, advise("[$action]", action.replace("5mr", "5m")).index)
        }
    }

    @Test fun kanUsesOriginalPonOrAllFourConcealedTiles() {
        val legal = """[
            {"type":"ankan","actor":2,"pai":"E","consumed":["E","E","E","E"]},
            {"type":"ankan","actor":2,"pai":"5sr","consumed":["5sr","5s","5s","5s"]},
            {"type":"kakan","actor":2,"pai":"5p","consumed":["5p","5pr","5p"]}
        ]"""
        assertEquals(1, advise(legal, """{"type":"ankan","actor":2,"consumed":["5s","5s","5s","5sr"]}""").index)
        assertEquals(2, advise(legal, """{"type":"kakan","actor":2,"pai":"5p","consumed":["5pr","5p","5p"]}""").index)
    }

    @Test fun winAndAbortiveDrawAccountForProtocolDifferences() {
        val legal = """[
            {"type":"hora","actor":2,"target":2},
            {"type":"ryukyoku","actor":2,"reason":"kyushu_kyuhai"}
        ]"""
        assertEquals(0, advise(legal, """{"type":"hora","actor":2,"target":2,"pai":"C"}""").index)
        assertEquals(-1, advise(legal, """{"type":"hora","actor":2,"target":1,"pai":"C"}""").index)
        assertEquals(1, advise(legal, """{"type":"ryukyoku","actor":2,"reason":"kyuushu"}""").index)
    }

    @Test fun invalidReplyNeverInventsAnAction() {
        val legal = """[{"type":"reach","actor":2}]"""
        assertEquals(Advice(-1, emptyList(), "bad input"), advise(legal, """{"error":"bad input"}"""))
        assertEquals(0, advise(legal, """{"type":"reach","actor":2}""").index)
        val wrongSeat = advise(legal, """{"type":"reach","actor":0}""")
        assertEquals(-1, wrongSeat.index)
        assertNotNull(wrongSeat.error)
        assertEquals(-1, advise(legal, """{"type":"none"}""").index)
    }
}
