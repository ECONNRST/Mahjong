package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SurfaceTest {
    private fun board(events: String): JSONObject {
        val players = JSONArray()
        repeat(4) {
            players.put(JSONObject("""{"count":0,"melds":[],"river":[]}"""))
        }
        return JSONObject("""{"hand":[],"drawn":false,"dora":[],"events":[[$events],[],[],[]]}""")
            .put("players", players)
    }

    private fun JSONObject.seat(i: Int) = getJSONArray("players").getJSONObject(i)

    @Test fun encodesVisibleTilesAndPreservesSeatAndHandOrder() {
        val board = board("""{"type":"dahai","actor":2,"pai":"9s"},{"type":"reach_accepted"},{"type":"tsumo","actor":0}""")
        board.put("drawn", true)
            .put("hand", JSONArray("""["5mr","5m","5pr","5p","5sr","5s","E","S","W","N","P","F","C","9p"]"""))
            .put("dora", JSONArray("""["1m","1s"]"""))
        board.seat(1).put("count", 1).put("hand", JSONArray("""["5mr"]"""))
        board.seat(2).put("count", 2).put("river", JSONArray(
            """[{"pai":"1p","reach":true},{"pai":"9s","reach":false}]"""
        ))
        board.seat(3).put("count", 3)
        assertArrayEquals(intArrayOf(
            6, 13, 2, 1, 2, 0, 72,
            14, 16, 17, 52, 53, 88, 89, 108, 112, 116, 120, 124, 128, 132, 68, 0, -1, 0,
            1, -1, 0, -1, 0,
            2, -1, -1, 2, 36, 104, 0, 0,
            3, -1, -1, -1, 0, -1, 0,
            0, 1, 0, 0, 0,
            25000, 25000, 25000, 25000, 0, 0, 1, 0, 0, 0, 0
        ), tableFrame(board, 6))
    }

    @Test fun orientsCallsRelativeToCallerAndClearsClaimedDiscard() {
        val board = board("""{"type":"dahai","actor":3,"pai":"6m"},{"type":"chi","actor":0}""")
        board.seat(0).put("melds", JSONArray(
            """[{"type":"chi","target":3,"called":"6m","tiles":["4m","5mr","6m"]}]"""
        ))
        board.seat(1).put("melds", JSONArray(
            """[{"type":"pon","target":3,"called":"5pr","tiles":["5pr","5p","5p"]}]"""
        ))
        board.seat(3).put("melds", JSONArray(
            """[{"type":"daiminkan","target":0,"called":"5sr","tiles":["5sr","5s","5s","5s"]}]"""
        ))
        assertArrayEquals(intArrayOf(
            -1, -1, -1, -1, 0,
            0, 0, -1, 1, 3, 20, 12, 16, 0, -1,
            0, 0, -1, 1, 3, 53, 52, 53, 1, -1,
            0, 0, -1, 0,
            0, 0, -1, 1, 4, 89, 89, 89, 88, 3, -1,
            -1, 3, 0, 0, 0,
            25000, 25000, 25000, 25000, 0, 0, 1, 0, 0, 0, 0
        ), tableFrame(board, 4))
    }

    @Test fun identifiesAddedTileFromEventsAndExposesRedInClosedQuad() {
        val board = board("""{"type":"kakan","actor":2,"pai":"5mr"},{"type":"kakan","actor":2,"pai":"5s"}""")
        board.seat(2).put("melds", JSONArray("""
            [
                {"type":"kakan","target":3,"called":"5m","tiles":["5mr","5m","5m","5m"]},
                {"type":"ankan","target":-1,"called":null,"tiles":["5p","5p","5p","5pr"]},
                {"type":"kakan","target":1,"called":"5sr","tiles":["5sr","5s","5s","5s"]}
            ]
        """))
        assertArrayEquals(intArrayOf(
            -1, -1, -1, -1, 0,
            0, 0, -1, 0,
            0, 0, -1, 0,
            0, 0, -1, 3,
            4, 17, 17, 17, 16, 2, 3,
            4, -1, 52, 53, -1, -1, -1,
            4, 88, 89, 89, 89, 0, 3,
            0, 0, -1, 0,
            -1, 7, 2, 0, 0,
            25000, 25000, 25000, 25000, 0, 0, 1, 0, 2, 0, 0
        ), tableFrame(board, -1))
    }

    @Test fun reportsOpponentDrawWithoutExposingTheTile() {
        val board = board("""{"type":"dahai","actor":1},{"type":"tsumo","actor":2,"pai":"?"},{"type":"dora"}""")
        board.seat(1).put("river", JSONArray("""[{"pai":"W","reach":false,"tsumogiri":true}]"""))
        board.seat(2).put("count", 11)
        val data = tableFrame(board, -1, fast = true)
        assertEquals(listOf(2, 1, 2, 1, 1), data.takeLast(16).take(5))
        board.getJSONArray("events").getJSONArray(0).getJSONObject(1).put("pai", "5mr")
        assertArrayEquals(data, tableFrame(board, -1, fast = true))
        board.seat(2).put("count", 10)
        assertEquals(listOf(-1, 1, 2, 0, 1), tableFrame(board, -1).takeLast(16).take(5))
    }

    @Test fun sticksAndPreviewStayIndependentOfCalledTiles() {
        val board = board("""{"type":"tsumo","actor":0}""")
            .put("hand", JSONArray("""["E","P"]""")).put("left", 30).put("oya", 3).put("kyoku", 4)
        board.seat(2).put("riichi", true).put("score", 24000) // the declaration tile left the river
        val state = TableState(tableFrame(board, 0), "east", true)
        assertEquals(listOf(25000, 25000, 24000, 25000, 3, 0, 4, 30, 0, 4, 0), state.data.takeLast(11))
        assertEquals(listOf(36, 80), state.dragged(80, armed = true).data.takeLast(2))
        assertEquals(listOf(100, 80), state.dragged(80, armed = true, declaring = true).data.takeLast(2))
        assertEquals(listOf(4, 0), state.data.takeLast(2))
    }

    @Test fun dragDoesNotMutatePreviouslySubmittedFrames() {
        val board = board("").put("hand", JSONArray("""["E","P"]"""))
        val state = TableState(tableFrame(board, 0), "east", true)
        val moved = state.dragged(40)
        assertEquals(40, moved.data.last())
        assertEquals(0, state.data.last())
        assertEquals(0, state.dragged(-5).data.last())
        assertEquals(0, TableState(tableFrame(board, -1), "east", true).dragged(20).data.last())
    }

    @Test fun intervalsOnlyCountContinuousAnimation() {
        val stats = MotionStats(120f)
        fun frame(ms: Long, more: Boolean, motion: Boolean = true) {
            stats.record(ms * 1_000_000, motion, more, 2_000_000, 1_000_000)
        }
        frame(1, false, false)
        frame(100, true)
        frame(125, true)
        frame(151, false)
        frame(10_000, true)
        frame(11_000, false, false)
        frame(15_000, true)
        frame(15_008, false)
        assertEquals(6, stats.frames)
        assertEquals(3, stats.intervals)
        assertEquals(1, stats.slow)
        assertEquals(26_000_000L, stats.longest)
    }
}
