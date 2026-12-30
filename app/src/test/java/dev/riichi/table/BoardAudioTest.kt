package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardAudioTest {
    private fun event(type: String, actor: Int, target: Int? = null) =
        JSONObject().put("type", type).put("actor", actor).apply {
            if (target != null) put("target", target)
        }

    private fun deal(kyoku: Int = 1, honba: Int = 0): JSONObject {
        val dealer = kyoku - 1
        return JSONObject("""{"done":false,"result":null,"legal":[[],[],[],[]],
            "events":[[{"type":"start_game","id":0},
            {"type":"start_kyoku","bakaze":"E","kyoku":$kyoku,"honba":$honba,"oya":$dealer},
            {"type":"tsumo","actor":$dealer}],[],[],[]]}""")
    }

    private fun JSONObject.next(vararg events: JSONObject): JSONObject = JSONObject(toString()).apply {
        val stream = getJSONArray("events").getJSONArray(0)
        events.forEach { stream.put(it) }
    }

    private fun silent(audio: BoardAudio) {
        assertEquals(-1, audio.discard)
        assertEquals(-1, audio.meld)
        assertEquals(-1, audio.draw)
        assertEquals(-1, audio.reach)
        assertEquals(-1, audio.stick)
        assertFalse(audio.settled)
        assertFalse(audio.closed)
        assertFalse(audio.offer)
        assertFalse(audio.newHand)
        assertNull(audio.call)
    }

    @Test fun loadMenuReviewRestoreAndRebuildingAnIdenticalBoardStaySilent() {
        val old = deal()
        val now = old.next(event("dahai", 0), event("tsumo", 1), event("reach", 1))
        now.getJSONArray("legal").getJSONArray(0).put(event("hora", 0, 1))
        silent(BoardAudio(null, now))
        silent(BoardAudio(now, null))
        silent(BoardAudio(now, now))
        silent(BoardAudio(now, now.next()))
        silent(BoardAudio(now, old))
        silent(BoardAudio(JSONObject(), now))
        silent(BoardAudio(now, JSONObject()))
    }

    @Test fun discardAndMaskedDrawShareABeatWithoutAnnouncingAWin() {
        val old = deal()
        val now = old.next(event("dahai", 0), event("tsumo", 1).put("pai", "?"))
        now.getJSONArray("events").getJSONArray(1).put(event("hora", 1, 1))
        now.getJSONArray("legal").getJSONArray(2).put(event("pon", 2, 0))
        val audio = BoardAudio(old, now)
        assertEquals(0, audio.discard)
        assertEquals(1, audio.draw)
        assertNull(audio.call)
        assertFalse(audio.offer)
        val played = now.next(event("dahai", 1))
        played.getJSONArray("events").getJSONArray(0).getJSONObject(4).put("pai", "5mr")
        assertEquals(1, BoardAudio(now, played).discard)
    }

    @Test fun offeredActionsAreNotCommittedCalls() {
        val old = deal()
        for (type in listOf("chi", "pon", "daiminkan", "hora", "reach", "none")) {
            val now = old.next(event("dahai", 3))
            now.getJSONArray("legal").getJSONArray(0).put(event(type, 0, 3))
            val audio = BoardAudio(old, now)
            assertEquals(type, type != "reach" && type != "none", audio.offer)
            assertNull(audio.call)
        }
    }

    @Test fun reachAndItsDiscardCanArriveTogetherAndAcceptanceDoesNotSpeakAgain() {
        val old = deal()
        val declared = old.next(event("reach", 0), event("dahai", 0))
        val audio = BoardAudio(old, declared)
        assertEquals(SpokenCall(0, Call.Reach), audio.call)
        assertEquals(0, audio.reach)
        assertTrue(audio.declarationTile)
        assertEquals(-1, audio.stick)
        assertEquals(0, audio.discard)
        val next = BoardAudio(declared, declared.next(event("reach_accepted", 0), event("tsumo", 1)))
        assertEquals(1, next.draw)
        assertEquals(-1, next.reach)
        assertEquals(0, next.stick)
        assertNull(next.call)
        val won = declared.next(event("hora", 1, 0)).put("result", JSONObject())
        val ron = BoardAudio(declared, won)
        assertEquals(-1, ron.stick)
        assertTrue(ron.settled)
        assertEquals(SpokenCall(1, Call.Ron), ron.call)
    }

    @Test fun horizontalDeclarationDiscardIsAudibleEvenWhenItGetsWon() {
        val declared = deal().next(event("reach", 0))
            .put("players", JSONArray("""[{"stage":true},{},{},{}]"""))
        val ron = declared.next(event("dahai", 0), event("hora", 2, 0)).put("result", JSONObject())
        val sound = BoardAudio(declared, ron)
        assertTrue(sound.declarationTile)
        assertEquals(-1, sound.stick)
        assertEquals(SpokenCall(2, Call.Ron), sound.call)
        val ordinary = deal()
        assertFalse(BoardAudio(ordinary, ordinary.next(event("dahai", 0))).declarationTile)
    }

    @Test fun callsUseTheActingSeatAndOnlyAnkanUsesTheClosedTiming() {
        val old = deal().next(event("dahai", 0))
        for ((type, kind) in listOf("chi" to Call.Chi, "pon" to Call.Pon, "daiminkan" to Call.Kan,
            "ankan" to Call.Kan, "kakan" to Call.Kan)) {
            val now = old.next(event(type, 1))
            val audio = BoardAudio(old, if (kind == Call.Kan) now.next(event("tsumo", 1)) else now)
            assertEquals(type, SpokenCall(1, kind), audio.call)
            assertEquals(1, audio.meld)
            assertEquals(type == "ankan", audio.closed)
            assertEquals(type == "kakan", audio.added)
            assertEquals(if (kind == Call.Kan) 1 else -1, audio.draw)
        }
    }

    @Test fun horaUsesTheTargetAndDoubleRonUsesTheFirstWinnerInEventOrder() {
        val old = deal()
        val end = JSONObject("""{"type":"end_kyoku"}""")
        val self = old.next(event("hora", 0, 0), end).put("result", JSONObject())
        assertEquals(SpokenCall(0, Call.Tsumo), BoardAudio(old, self).call)
        val kan = old.next(event("kakan", 2))
        val ron = kan.next(event("hora", 3, 2), event("hora", 0, 2), end).put("result", JSONObject())
        assertEquals(SpokenCall(3, Call.Ron), BoardAudio(kan, ron).call)
        assertEquals(SpokenCall(3, Call.Ron), BoardAudio(old, ron).call)
        silent(BoardAudio(null, ron))
        silent(BoardAudio(ron, ron.next()))
    }

    @Test fun badSeatsMissingTargetAndAbortiveDrawCannotDeclareAWin() {
        val old = deal()
        silent(BoardAudio(old, old.next(event("pon", 4), event("reach", -1), event("hora", 1),
            event("hora", 0, 5), event("hora", -1, 0))))
        val draw = old.next(JSONObject("""{"type":"ryukyoku","reason":"sanchaho"}"""))
            .put("result", JSONObject().put("wins", JSONArray()))
        val result = BoardAudio(old, draw)
        assertTrue(result.settled)
        assertNull(result.call)
        assertFalse(result.offer)
        assertEquals(-1, result.stick)
    }

    @Test fun replacingAHandChangingTheHistoryOrSeekingPastTurnsIsSilent() {
        val old = deal().next(event("dahai", 0).put("pai", "5mr"))
        silent(BoardAudio(old, deal(2).next(event("dahai", 1), event("pon", 2))))
        silent(BoardAudio(old, deal().next(event("dahai", 0).put("pai", "5m"), event("chi", 1))))
        silent(BoardAudio(old, old.next(event("tsumo", 1), event("dahai", 1), event("tsumo", 2))))
        silent(BoardAudio(old, old.next(JSONObject("""{"type":"start_kyoku"}"""), event("pon", 1))))
        val lower = old.next(event("chi", 1, 0).put("consumed", JSONArray("""["3m","4m"]""")))
        val upper = old.next(event("chi", 1, 0).put("consumed", JSONArray("""["6m","7m"]""")))
        silent(BoardAudio(lower, upper.next(event("dahai", 1))))
    }

    @Test fun onlyNextAfterSettlementSoundsTheDealIncludingDealerRepeats() {
        val old = deal().next(event("hora", 0, 0), JSONObject("""{"type":"end_kyoku"}"""))
            .put("result", JSONObject())
        for (now in listOf(deal(2), deal(honba = 1))) {
            val audio = BoardAudio(old, now)
            assertTrue(audio.newHand)
            assertEquals(-1, audio.draw)
            assertNull(audio.call)
        }
        silent(BoardAudio(old, deal()))
        silent(BoardAudio(old, deal(2).next(event("dahai", 1))))
        silent(BoardAudio(old.put("done", true), deal(2)))
    }
}
