package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BranchPositionTest {
    private fun position(events: String, vararg types: String) = JSONObject().apply {
        put("wind", 0)
        put("kyoku", 3)
        put("oya", 2)
        put("players", JSONArray("[{},{},{},{}]"))
        put("events", JSONArray().put(JSONArray("""[{"type":"start_kyoku"},$events]""")))
        put("legal", JSONArray().put(JSONArray().apply {
            types.forEach { put(JSONObject().put("type", it)) }
        }))
    }

    @Test fun aDrawAndAnOfferAreDifferentFromACommittedDeclaration() {
        val board = position("""{"type":"tsumo","actor":0,"pai":"5sr"}""", "dahai", "reach")
            .put("drawn", true).put("hand", JSONArray("""["1p","5sr"]"""))
        val offer = branchPosition(board)
        assertEquals("座风 西", offer.seat)
        assertEquals("自家摸入", offer.context)
        assertEquals("5sr", offer.tile)
        assertEquals("可立直", offer.choice)
        board.actions().remove(1)
        assertEquals("待切牌", branchPosition(board).choice)

        board.getJSONArray("players").getJSONObject(0).put("stage", true)
        board.eventsFor(0).put(JSONObject("""{"type":"reach","actor":0}"""))
        val declaration = branchPosition(board)
        assertEquals("自家已宣言立直", declaration.context)
        assertEquals("待切立直牌", declaration.choice)
        assertNull(declaration.tile)
        assertFalse(declaration.seat.contains("已立直"))
    }

    @Test fun aCallIsKeptAndOnlyTheFollowingCutIsPending() {
        for ((kind, verb) in listOf("chi" to "吃", "pon" to "碰")) {
            val board = position("""
                {"type":"dahai","actor":0,"pai":"W"},
                {"type":"dahai","actor":3,"pai":"5pr"},
                {"type":"$kind","actor":0,"target":3,"pai":"5pr"}
            """, "dahai")
            board.actions().getJSONObject(0).put("pai", "1m")
            val point = branchPosition(board)
            assertEquals("第 2 巡", point.turn)
            assertEquals("自家已${verb}上家的", point.context)
            assertEquals("5pr", point.tile)
            assertEquals("待切牌", point.choice)
            assertFalse(point.incoming)
            assertFalse(point.toString().contains("1m"))
        }
    }

    @Test fun respondingUsesTheDiscardersTurnAndNeverRevealsAPreferredResponse() {
        val board = position("""
            {"type":"dahai","actor":3,"pai":"E"},
            {"type":"dahai","actor":3,"pai":"4m"},
            {"type":"reach_accepted","actor":3}
        """, "pon", "chi", "none")
        val point = branchPosition(board)
        assertEquals("上家第 2 巡", point.turn)
        assertEquals("上家打出", point.context)
        assertEquals("4m", point.tile)
        assertTrue(point.incoming)
        assertEquals("待回应", point.choice)
        board.put("selected", 2).put("fallback", JSONArray("[1]"))
        board.actions().put(0, JSONObject("""{"type":"chi"}"""))
            .put(1, JSONObject("""{"type":"pon"}"""))
        assertEquals(point, branchPosition(board))
    }

    @Test fun acceptedRiichiCanStillOfferRobbingAKan() {
        val board = position("""
            {"type":"reach_accepted","actor":0},
            {"type":"kakan","actor":1,"pai":"C"},
            {"type":"dora","dora_marker":"2p"}
        """, "hora", "none").put("oya", 3)
        board.getJSONArray("players").getJSONObject(0).put("riichi", true)
        val point = branchPosition(board)
        assertEquals("座风 南 · 已立直", point.seat)
        assertEquals("下家加杠", point.context)
        assertEquals("C", point.tile)
        assertEquals("可抢杠", point.choice)
        assertTrue(point.incoming)
    }
}
