package dev.riichi.table

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WinFactsTest {
    @Test fun captionHighlightsTheDistinctiveShapeOfTheRedFiveHand() {
        val board = JSONObject("""{"result":{"wins":[
            {"actor":0,"target":1,"pai":"5mr","han":5,"fu":30,
             "yaku":["断幺九","平和","三色同顺","赤宝牌"]}
        ]}}""")
        assertEquals(WinFacts(0, false, "5mr", 1, "满贯", "三色同顺"), winFacts(board).single())
    }

    @Test fun redTsumoFeaturesTheShapeInsteadOfBonusesOrTsumo() {
        val board = JSONObject("""{"result":{"wins":[
            {"actor":1,"target":1,"pai":"5pr","hand":["5p","8s"],"han":3,"fu":30,
             "yaku":["门前清自摸和","赤宝牌","断幺九"]}
        ]}}""")
        assertEquals(WinFacts(1, true, "5pr", 0, "", "断幺九"), winFacts(board).single())
    }

    @Test fun chankanDoesNotUseTheLastRiverTile() {
        val board = JSONObject("""{"players":[{},{"river":[{"pai":"8m"}]},{},{}],
            "result":{"wins":[{"actor":0,"target":1,"pai":"5sr","han":2,"fu":40,
            "yaku":["抢杠","赤宝牌"]}]}}""")
        assertEquals(WinFacts(0, false, "5sr", 0, "", "抢杠"), winFacts(board).single())
    }

    @Test fun doubleRonKeepsEventOrderAndGradesHandsIndependentlyOfPayments() {
        val board = JSONObject("""{"honba":2,"oya":0,"result":{"deltas":[18000,0,-26300,10300],
            "wins":[{"actor":3,"target":2,"pai":"C","han":4,"fu":30,"deposits":2000,
                     "deltas":[0,0,-8300,10300],"yaku":["立直","一发","宝牌","里宝牌"]},
                    {"actor":0,"target":2,"pai":"C","han":6,"fu":40,"deposits":0,
                     "deltas":[18000,0,-18000,0],"yaku":["宝牌","役牌 中","混一色"]}]}}""")
        assertEquals(listOf(
            WinFacts(3, false, "C", 0, "", "立直"),
            WinFacts(0, false, "C", 2, "跳满", "混一色")
        ), winFacts(board))
    }

    @Test fun labelsFollowBasePointsWithoutRoundingUpToMangan() {
        assertEquals(0 to "", winLimit(3, 60, false))
        assertEquals(0 to "", winLimit(4, 30, false))
        assertEquals(1 to "满贯", winLimit(3, 70, false))
        assertEquals(1 to "满贯", winLimit(4, 40, false))
        assertEquals(1 to "满贯", winLimit(5, 20, false))
        assertEquals(2 to "跳满", winLimit(7, 25, false))
        assertEquals(2 to "倍满", winLimit(8, 40, false))
        assertEquals(2 to "倍满", winLimit(10, 30, false))
        assertEquals(2 to "三倍满", winLimit(11, 30, false))
        assertEquals(2 to "三倍满", winLimit(12, 30, false))
        assertEquals(3 to "累计役满", winLimit(13, 30, false))
        assertEquals(3 to "役满", winLimit(13, 0, true))
        assertEquals(3 to "2 倍役满", winLimit(26, 0, true))
    }

    @Test fun yakumanKeepsTheNamedHandWithoutReportingZeroFu() {
        val board = JSONObject("""{"result":{"wins":[
            {"actor":2,"target":2,"pai":"9m","han":26,"fu":0,"yakuman":true,
             "yaku":["地和","国士无双"]}
        ]}}""")
        assertEquals(WinFacts(2, true, "9m", 3, "2 倍役满", "国士无双"), winFacts(board).single())
    }

    @Test fun missingTileStaysUnknownAndBonusesAloneFallBackToHanAndFu() {
        val board = JSONObject("""{"hand":["8m"],"drawn":true,"players":[{},{"hand":["9p"]}],
            "result":{"wins":[{"actor":1,"target":1,"hand":["5mr"],"han":5,"fu":30,
            "yaku":["","宝牌","赤宝牌","里宝牌"]}]}}""")
        assertEquals(WinFacts(1, true, null, 1, "满贯", "5 番 30 符"), winFacts(board).single())
        val win = board.getJSONObject("result").getJSONArray("wins").getJSONObject(0)
        for (invalid in listOf(JSONObject.NULL, "?", "", "0p", "4mr", "5mr?", "Z")) {
            win.put("pai", invalid)
            assertNull(winFacts(board).single().tile)
        }
    }

    @Test fun onlyCompletedWinsWithValidSeatsAreShown() {
        assertTrue(winFacts(JSONObject("""{"result":null}""")).isEmpty())
        assertTrue(winFacts(JSONObject("""{"result":{"reason":"流局满贯","wins":[]}}""")).isEmpty())
        assertTrue(winFacts(JSONObject("""{"result":{"wins":[
            {"actor":4,"target":0},{"actor":0},{"actor":0,"target":-1}
        ]}}""")).isEmpty())
    }
}
