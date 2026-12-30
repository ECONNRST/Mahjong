package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayCaptionTest {
    private fun replay(event: String, vararg types: String, drawn: String? = null): ReplayState {
        val board = JSONObject().apply {
            put("events", JSONArray().put(JSONArray("[$event]")))
            put("legal", JSONArray().put(JSONArray().apply {
                types.forEach { put(JSONObject().put("type", it)) }
            }))
            put("drawn", drawn != null)
            if (drawn != null) put("hand", JSONArray().put("1m").put(drawn))
        }
        return ReplayState(1L, ReplayFrame(5, board, "上家 摸切 南"), 88,
            listOf(Decision(5, board, 0, false)))
    }

    @Test fun pausedCombinedBatchNamesTheDrawWhilePlaybackKeepsTheDiscard() {
        val state = replay("""
            {"type":"dahai","actor":3,"pai":"S","tsumogiri":true},
            {"type":"tsumo","actor":0,"pai":"6m"}
        """, "dahai", "dahai", drawn = "6m").copy(continuous = true)
        assertEquals("自家摸入六万 · 切牌", replayCaption(state))
        assertEquals("上家 摸切 南", replayCaption(state.copy(playing = true)))
        assertEquals("自家摸入六万 · 切牌", replayCaption(state.copy(stopAtDecision = true)))
    }

    @Test fun offersDoNotDependOnTheRecordedAnswer() {
        val offer = replay("""{"type":"dahai","actor":3,"pai":"W"}""", "pon", "none")
        for (selected in 0..1) {
            val point = offer.decisions.single().copy(selected = selected)
            assertEquals("上家打出西 · 可碰", replayCaption(offer.copy(decisions = listOf(point))))
        }
        val reach = replay("""{"type":"tsumo","actor":0,"pai":"5sr"}""", "reach", "dahai", drawn = "5sr")
        assertEquals("自家摸入赤五索 · 可立直", replayCaption(reach))
        val kan = replay("""{"type":"kakan","actor":2,"pai":"5pr"}""", "hora", "none")
        assertEquals("对家加杠赤五筒 · 可抢杠", replayCaption(kan))
        assertTrue(listOf(reach, kan).all { replayCaption(it).length <= 13 })
    }

    @Test fun anAlreadyDeclaredReachOrCallPrecedesThePendingCut() {
        val declaration = replay("""{"type":"reach","actor":0}""", "dahai", drawn = "1s")
        declaration.frame.board.put("players", JSONArray("""[{"stage":true}]"""))
        assertEquals("自家已宣言立直 · 切牌", replayCaption(declaration))
        for ((type, name) in listOf("chi" to "吃", "pon" to "碰")) {
            val call = replay("""{"type":"$type","actor":0,"pai":"1p"}""", "dahai")
            assertEquals("自家${name}牌后 · 切牌", replayCaption(call))
        }
    }

    @Test fun nonDecisionsSettlementsAndUnplayedBookmarksKeepTheirOwnLabels() {
        val state = replay("""{"type":"tsumo","actor":0}""", "dahai", drawn = "6m")
        val other = state.decisions.single().copy(step = 4)
        assertEquals(state.frame.label, replayCaption(state.copy(decisions = listOf(other))))
        assertEquals(state.frame.label, replayCaption(state.copy(total = 5, pendingMark = true,
            decisions = listOf(other))))
        state.frame.board.put("result", JSONObject())
        assertEquals("流局", replayCaption(state.copy(frame = state.frame.copy(label = "流局"))))
    }
}
