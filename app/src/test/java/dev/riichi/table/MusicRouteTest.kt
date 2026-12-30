package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicRouteTest {
    private fun deal(wind: Int = 0, kyoku: Int = 1, south: Boolean = false, honba: Int = 0) =
        JSONObject("""{"wind":$wind,"kyoku":$kyoku,"south":$south,"honba":$honba,"sticks":0,
            "done":false,"result":null,"players":[{},{},{},{}],
            "events":[[{"type":"start_game","id":0},{"type":"start_kyoku"},
                {"type":"tsumo","actor":0}],[],[],[]]}""")

    private fun JSONObject.event(type: String, actor: Int) = apply {
        eventsFor(0).put(JSONObject().put("type", type).put("actor", actor))
    }

    private fun JSONObject.route(id: Long = 31L) = checkNotNull(musicHand(PlayState(id = id, board = this)))

    @Test fun everyScheduledHandStartsAtTheExactBarOfTheRightArrangement() {
        fun checkCue(board: JSONObject, theme: String, frame: Int = 0, hot: String = "riichi") {
            val cue = board.route()
            assertEquals(theme, cue.theme)
            assertEquals(frame, cue.entryFrame)
            assertEquals(hot, cue.hot)
            assertFalse(cue.accepted)
        }
        for (south in listOf(false, true)) {
            checkCue(deal(0, 1, south), "rain")
            checkCue(deal(0, 2, south), "grove")
            checkCue(deal(0, 3, south), "moon")
            val extraWind = if (south) 2 else 1
            checkCue(deal(extraWind, 1, south), "tide")
            checkCue(deal(extraWind, 2, south), "grove")
            checkCue(deal(extraWind, 3, south), "moon")
            checkCue(deal(extraWind, 4, south), "spark", 0, "attack")
        }
        checkCue(deal(0, 4), "spark", 320_000, "attack")
        checkCue(deal(0, 4, true), "tide")
        checkCue(deal(1, 1, true), "grove", 960_000)
        checkCue(deal(1, 2, true), "rain", 1_152_000)
        checkCue(deal(1, 3, true), "tide", 1_536_000, "attack")
        checkCue(deal(1, 4, true), "spark", 1_280_000, "attack")
    }

    @Test fun absoluteContinuationNumbersKeepTheSameNamedRoundAndHand() {
        for (n in 1..4) {
            assertEquals(deal(1, n).route(), deal(1, n + 4).route())
            assertEquals(deal(1, n, true).route(), deal(1, n + 4, true).route())
            assertEquals(deal(2, n, true).route(), deal(2, n + 8, true).route())
        }
    }

    @Test fun anOfferADeclarationAndRonOnTheDeclarationTileNeverPayAStick() {
        val board = deal().put("sticks", 2).put("reachDiscards", JSONArray("[1]"))
        val normal = board.route()
        assertFalse(normal.accepted)
        board.getJSONArray("players").getJSONObject(0).put("stage", true)
        assertEquals(normal, board.event("reach", 0).route())
        board.getJSONArray("players").getJSONObject(0).put("riichi", true)
        assertEquals(normal, board.event("dahai", 0).route())
        board.event("hora", 1).event("hora", 2).put("result", JSONObject())
        assertEquals(normal.copy(settled = true), board.route())
        assertEquals(normal.copy(settled = true, finished = true), board.put("done", true).route())
    }

    @Test fun onlyTheCurrentHandsPublicAcceptanceCountsAndChasingDoesNotChangeIt() {
        for (seat in 0..3) {
            val board = deal(1, 3, true)
            board.eventsFor(1).put(JSONObject("""{"type":"reach_accepted","actor":1}"""))
            board.event("reach_accepted", 3).event("start_kyoku", 0).event("reach_accepted", 4)
            val initial = board.route()
            assertFalse(initial.accepted)
            board.event("reach", seat).event("dahai", seat).event("reach_accepted", seat)
            val hot = board.route()
            assertEquals(initial.copy(accepted = true), hot)
            board.event("pon", 1).event("dora", 1).event("reach_accepted", (seat + 1) % 4)
            assertEquals(hot, board.route())
        }
    }

    @Test fun theHandKeySurvivesTheDrawAndChangesOnEachRepeatOrNewMatch() {
        val board = deal().event("reach_accepted", 2).put("sticks", 1)
        val first = board.route()
        val end = board.event("ryukyoku", 0).put("result", JSONObject()).route()
        assertEquals(first.copy(settled = true), end)
        val repeat = deal(honba = 1).put("sticks", 1).route()
        val again = deal(honba = 2).put("sticks", 2).route()
        assertFalse(repeat.accepted)
        assertEquals(first.roundKey, repeat.roundKey)
        assertEquals(repeat.roundKey, again.roundKey)
        assertEquals(4, setOf(first.key, repeat.key, again.key, deal().route(id = 32L).key).size)
        assertNotEquals(first.roundKey, deal(kyoku = 2, honba = 1).route().roundKey)
        assertNotEquals(first.roundKey, deal(wind = 1).route().roundKey)
    }

    @Test fun aReplayOrLibraryIsQuietAndTakingOverRestoresTheActualPublicState() {
        val live = PlayState(id = 31, board = deal())
        val archived = deal(1, 3, true).event("reach_accepted", 2).event("tsumo", 3)
        val decision = Decision(9, archived, 1, true)
        val review = Review(72, listOf(decision), 0)
        val tape = ReplayState(72, ReplayFrame(9, archived, ""), 18, listOf(decision), playing = true)
        assertNull(musicHand(live.copy(library = emptyList())))
        assertNull(musicHand(live.copy(review = review)))
        assertNull(musicHand(live.copy(replay = tape)))
        assertNull(musicHand(live.copy(review = review, replay = tape)))
        val before = archived.toString()
        val restored = PlayState(id = 72, board = JSONObject(before), step = 9)
        val route = checkNotNull(musicHand(restored))
        assertTrue(route.accepted)
        assertEquals("attack", route.hot)
        val fork = restored.copy(id = 73, board = archived, parentId = 72, forkStep = 9)
        val branch = checkNotNull(musicHand(fork))
        assertNotEquals(route.key, branch.key)
        assertEquals(route.copy(key = branch.key), branch)
        assertEquals(branch, musicHand(fork.copy(step = 10, marked = true, assist = AssistMode.Auto)))
        assertEquals(before, archived.toString())
    }

    @Test fun loadingAndInvalidRoundsHaveNoLiveMusic() {
        assertNull(musicHand(PlayState()))
        for (board in listOf(JSONObject(), deal(kyoku = 0), deal(kyoku = 5), deal(2), deal(3, 1, true))) {
            assertNull(musicHand(PlayState(id = 31, board = board)))
        }
    }

    @Test fun aRepeatAdvancesToTheFollowingPhraseAndWrapsAtTheExactLoopLength() {
        assertEquals(48 * 48_000, nextMusicPhrase("rain", 45 * 48_000))
        for ((id, phrase, loop) in listOf(
            Triple("rain", 576_000, 4_032_000), Triple("grove", 960_000, 3_840_000),
            Triple("moon", 921_600, 3_686_400), Triple("tide", 768_000, 3_840_000),
            Triple("spark", 640_000, 3_840_000),
        )) {
            assertEquals(phrase, nextMusicPhrase(id, 0))
            assertEquals(phrase, nextMusicPhrase(id, phrase - 1))
            assertEquals(2 * phrase, nextMusicPhrase(id, phrase))
            assertEquals(0, nextMusicPhrase(id, loop - 1))
            assertEquals(phrase, nextMusicPhrase(id, loop))
        }
    }
}
