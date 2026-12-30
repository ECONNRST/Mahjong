package dev.riichi.table

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SeatIdentityTest {
    @Test fun namesStayWithTheSamePlayerAcrossDealerAndRankChanges() {
        val board = JSONObject("""{"result":{"scores":[25000,27000,21000,27000],
            "before":[25000,25000,25000,25000],"deltas":[0,2000,-4000,2000],"wins":[]}}""")
        for (dealer in 0..3) {
            board.put("oya", dealer)
            val rows = List(4) { SeatScore(board, "Miai", it) }
            assertEquals(listOf("自家", "下家", "对家", "上家"), rows.map { it.position })
            assertEquals(listOf("自家", "Miai 下家", "Miai 对家", "Miai 上家"), rows.map { it.name })
            assertEquals(listOf("东南西北", "北东南西", "西北东南", "南西北东")[dealer],
                rows.joinToString("") { it.wind })
            assertEquals(listOf("Miai 下家", "Miai 上家", "自家", "Miai 对家"),
                rows.sortedBy { it.toPlace }.map { it.name })
            assertEquals("终局 · 自家第3名", finalStanding(board))
        }
        assertEquals(listOf("自家", "向听 AI 下家", "向听 AI 对家", "向听 AI 上家"),
            List(4) { seatName(it, "向听 AI") })
    }

    @Test fun formatIsIndependentOfCurrentWindAndAbsoluteHandNumber() {
        val board = JSONObject("""{"wind":1,"kyoku":5}""")
        assertEquals("四人东", tableFormat(board))
        assertEquals("南一局", resultHandName(board))
        board.put("south", true).put("wind", 0).put("kyoku", 1)
        assertEquals("四人南", tableFormat(board))
        assertEquals("东一局", resultHandName(board))
    }
}
