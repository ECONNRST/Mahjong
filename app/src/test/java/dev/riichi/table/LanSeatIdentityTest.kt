package dev.riichi.table

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class LanSeatIdentityTest {
    @Test fun everyPlayerSeesTheSameOrderWhenScoresAreTied() {
        val board = JSONObject("""{"result":{"scores":[25000,25000,25000,25000],
            "before":[25000,25000,25000,25000],"deltas":[0,0,0,0],"wins":[]}}""")
        for (origin in 0..3) {
            board.put("originSeat", origin).put("humanSeats", 15)
            val places = List(4) { (it + origin) % 4 + 1 }
            for (dealer in 0..3) {
                board.put("oya", dealer)
                val rows = List(4) { SeatScore(board, "Miai", it) }
                assertEquals(places, rows.map { it.fromPlace })
                assertEquals(places, rows.map { it.toPlace })
                assertEquals("终局 · 自家第${origin + 1}名", finalStanding(board))
            }
        }
    }

    @Test fun mixedSeatsKeepNamesAndRanksInSettlementAndJournal() {
        // Original west looks at a table with an AI to their left and the host opposite.
        val board = JSONObject("""{"oya":1,"originSeat":2,"humanSeats":7,"result":{
            "scores":[22000,25000,22000,31000],"before":[25000,25000,25000,25000],
            "deltas":[-3000,0,-3000,6000],"wins":[]}}""")
        val rows = List(4) { SeatScore(board, "向听 AI", it) }
        assertEquals(listOf("自家", "玩家 下家", "房主 对家", "向听 AI 上家"), rows.map { it.name })
        assertEquals(listOf(4, 2, 3, 1), rows.map { it.toPlace })
        assertEquals("终局 · 自家第4名", finalStanding(board))
        val entry = LogEntry(id = 1, created = 0, count = 1, marks = 0, done = true,
            simple = true, originSeat = 2, humanSeats = 7, scores = listOf(22000, 25000, 22000, 31000))
        val standings = entry.standings()
        assertEquals(listOf(3, 1, 2, 0), standings.map { it.seat })
        assertEquals(rows.sortedBy { it.toPlace }.map { it.name }, standings.map { it.name })
        assertEquals("Miai 对家", entry.copy(humanSeats = 0, simple = false).standings()[2].name)
    }
}
