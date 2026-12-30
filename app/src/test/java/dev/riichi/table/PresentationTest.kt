package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PresentationTest {
    @Test fun onlyAnExplicitNewGameCanIntroduceTheFirstDeal() {
        val initial = OpenRequest(9L, reuse = true)
        assertTrue(initial.accepts(9, 0, false))
        assertFalse(initial.accepts(10, 0, false))
        val restart = OpenRequest(9L, reuse = false)
        assertFalse(restart.accepts(9, 0, false))
        assertFalse(restart.accepts(0, 0, false))
        assertTrue(restart.accepts(10, 0, false))
        assertFalse(restart.accepts(10, 1, false))
        assertFalse(restart.accepts(10, 0, true))
    }

    @Test fun titleKeepsTheRepeatCounterAndTheDealersActualSeat() {
        val board = JSONObject("""{"wind":0,"kyoku":1,"oya":0,"honba":0}""")
        assertEquals("东一局，自家坐庄", RoundTitle(board).description)
        board.put("wind", 1).put("kyoku", 4).put("oya", 3).put("honba", 2)
        assertEquals("南四局，上家坐庄   ·   2 本场", RoundTitle(board).description)
        // A continuation may carry an absolute hand number.
        board.put("kyoku", 5)
        assertTrue(RoundTitle(board).description.startsWith("南一局"))
    }

    @Test fun automaticPaceLeavesRoomForTheObservedActionButPreservesFastMode() {
        fun times(vararg types: String): Pair<Long, Long> {
            val events = JSONArray(types.map { JSONObject().put("type", it) })
            return turnPauseMs(events, false) to turnPauseMs(events, true)
        }
        assertEquals(535L to 150L, times())
        assertEquals(285L to 114L, times("dahai"))
        assertEquals(605L to 150L, times("dahai", "tsumo"))
        assertEquals(605L to 150L, times("reach_accepted", "tsumo"))
        assertEquals(765L to 150L, times("start_kyoku", "tsumo"))
        assertEquals(705L to 258L, times("reach"))
        for (call in listOf("chi", "pon", "kakan", "ankan", "daiminkan"))
            assertEquals(645L to 258L, times(call))
        for (kan in listOf("kakan", "ankan", "daiminkan", "dora"))
            assertEquals(685L to 150L, times(kan, "tsumo"))
    }

    @Test fun aSpokenWindAndDuplicateBonusesHighlightEveryRelevantRow() {
        val board = JSONObject("""{"wind":0,"oya":2,"players":[{},{},{"melds":[]},{}],"dora":["4p"]}""")
        val win = JSONObject("""{"actor":2,"target":1,"han":5,"fu":30,"pai":"5p",
            "hand":["5p","1s","2s","3s","E","E","E","6m","7m","8m","1p","2p","3p"],
            "yaku":["场风牌","立直","自风牌","宝牌","宝牌"]}""")
        assertEquals(listOf(
            ReadingCue("连风牌 东", listOf(0, 2), value = "2番"),
            ReadingCue("立直", listOf(1), value = "1番"),
            ReadingCue("宝牌2", listOf(3, 4), "宝牌", "2番"),
            ReadingCue("满贯")
        ), readingCues(board, win))
        win.put("han", 4)
        assertTrue(readingCues(board, win).all { it.value.isBlank() })
        assertTrue("宝牌2" !in readingLabels(board, win))
    }

    @Test fun untrustedScoresDoNotBecomeSpokenOrDisplayedMultipliers() {
        val win = JSONObject("""{"actor":0,"target":0,"han":3,"fu":30,
            "yaku":["立直　8番","宝牌　2番"]}""")
        val cues = readingCues(JSONObject(), win)
        assertEquals(listOf("立直", "宝牌"), cues.map { it.label })
        assertTrue(cues.all { it.value.isEmpty() })
    }

    @Test fun ordinalsFollowActualTotalsIncludingTiesAndPreviouslyPaidDeposits() {
        val board = JSONObject("""{"oya":3,"result":{"before":[25000,25000,25000,25000],
            "scores":[23000,23000,30000,24000],"deltas":[-2000,-2000,5000,-1000],
            "riichiPaid":[1000,0,1000,0],"wins":[{"actor":2,"target":2}]}}""")
        fun scores() = List(4) { SeatScore(board, "Miai", it) }
        assertEquals(listOf(1, 2, 3, 4), scores().map { it.fromPlace })
        assertEquals(listOf(3, 4, 1, 2), scores().map { it.toPlace })
        assertTrue(scores()[2].description.contains("从第3名到第1名"))
        board.getJSONObject("result").remove("before")
        assertEquals(listOf(1, 2, 3, 4), scores().map { it.fromPlace })
    }
}
