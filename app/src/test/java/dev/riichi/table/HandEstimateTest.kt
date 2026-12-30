package dev.riichi.table

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HandEstimateTest {
    private val waiting = "1m 2m 3m 4p 5p 6p 7s 8s 9s 4s 6s E E"
    private val oneAway = "1m 2m 3m 4p 5p 6p 7s 8s 2m 3m E E N"
    private val ron = WaitValue(2, 40, false, 2600, listOf("立直", "宝牌"))
    private val tsumo = WaitValue(3, 30, false, 4000, listOf("立直", "门前清自摸和", "宝牌"))
    private val ordinary = WaitScore("5s", 3, false, ron, tsumo)
    private val red = WaitScore("5sr", 1, false, ron.copy(han = 3), tsumo.copy(han = 4))

    private fun board(tiles: String, vararg slots: Int): JSONObject {
        val hand = tiles.split(' ')
        val moves = JSONArray()
        for (slot in slots) moves.put(JSONObject().put("type", "dahai").put("actor", 0)
            .put("index", slot).put("pai", hand[slot]))
        val seats = JSONArray()
        repeat(4) {
            seats.put(JSONObject().put("melds", JSONArray()).put("river", JSONArray()))
        }
        return JSONObject().put("hand", JSONArray(hand)).put("players", seats)
            .put("legal", JSONArray().put(moves)).put("dora", JSONArray())
    }

    private fun JSONObject.seat(index: Int) = getJSONArray("players").getJSONObject(index)
    private fun JSONObject.meld(actor: Int, type: String, tiles: String) {
        seat(actor).getJSONArray("melds").put(JSONObject().put("type", type)
            .put("tiles", JSONArray(tiles.split(' '))))
    }

    private fun withoutScoring(b: JSONObject, slot: Int = -1, declaring: Boolean = false) =
        estimateHand(b, slot, declaring) { _, _, _ -> throw AssertionError("Unexpected scoring request") }

    @Test fun standingHandAndSelectedDiscardAgreeWithReviewWithoutSuggestingATile() {
        val draws = mapOf("1m" to 3, "4m" to 4, "6s" to 4, "9s" to 4)
        val thirteen = board(oneAway)
        assertEquals(Efficiency(-1, 1, draws), currentEfficiency(thirteen))
        val before = withoutScoring(thirteen)!!
        assertFalse(before.choosing)
        assertEquals(15, before.unseen) // 3 × 1m, and four each of 4m, 6s, 9s.
        assertTrue(before.summary.contains("进张4种"))

        val fourteen = board("$oneAway W", 13, 0, 5)
        val current = withoutScoring(fourteen)!!
        assertTrue(current.choosing)
        assertNull(current.discard)
        assertEquals(Efficiency(-1, 1, emptyMap()), current.shape)
        val rows = discardEfficiency(fourteen)
        for (row in rows) {
            val move = fourteen.getJSONArray("legal").getJSONArray(0).getJSONObject(row.action)
            assertEquals(row, currentEfficiency(fourteen, move.getInt("index")))
        }
        val cut = withoutScoring(fourteen, 13)!!
        assertEquals("打出西后", cut.action)
        assertEquals(draws, cut.shape.improvements)
        assertNull(withoutScoring(fourteen, 12))
    }

    @Test fun currentHandUsesOnlyOurViewAndScoresRedFivesSeparately() {
        val b = board(waiting)
        b.seat(1).put("hand", JSONArray(listOf("5s", "5sr")))
        b.put("events", JSONArray("""[[],[{"type":"tsumo","pai":"5sr"}]]"""))
        b.put("wall", JSONArray(listOf("5s", "5s")))
        val original = b.toString()
        val current = estimateHand(b, -1, false) { view, slot, declare ->
            assertSame(b, view)
            assertNull(slot)
            assertFalse(declare)
            WaitPreview(false, false, listOf(ordinary, red))
        }!!
        assertEquals(original, b.toString())
        assertTrue(current.waiting)
        assertEquals(mapOf("5s" to 4), current.shape.improvements)
        assertEquals(4, current.unseen)
        assertEquals("五索，未见3枚，荣和 2番40符，自摸 3番30符", ordinary.spokenEstimate(false))
        assertEquals("赤五索，未见1枚，荣和 3番40符，自摸 4番30符", red.spokenEstimate(false))
    }

    @Test fun reachPreviewUsesOnlyAllowedSlotsAndDoesNotRedeclareACommittedReach() {
        val b = board("$waiting 5sr", 13, 0)
        b.put("reachDiscards", JSONArray().put(13))
        assertNull(withoutScoring(b, 0, true))
        assertTrue(withoutScoring(b, -1, true)!!.choosing)
        val requested = mutableListOf<Boolean>()
        fun preview(declaring: Boolean): HandEstimate = estimateHand(b, 13, declaring) { _, slot, reach ->
            assertEquals(13, slot)
            requested += reach
            WaitPreview(reach, true, listOf(ordinary.copy(discarded = true),
                red.copy(discarded = true, unseen = 0)))
        }!!
        assertFalse(preview(false).riichi)
        val trial = preview(true)
        assertTrue(trial.riichi)
        assertEquals("打出赤五索后", trial.action)
        assertEquals(3, trial.unseen)
        assertEquals("舍牌振听", trial.warning)
        b.seat(0).put("stage", true)
        b.remove("reachDiscards")
        assertTrue(preview(true).riichi)
        assertEquals(listOf(false, true, false), requested)
    }

    @Test fun allWaitsRespectTemporaryAndLockedFuritenEvenWhenTheTileItselfWasNotDiscarded() {
        fun show(temporary: Boolean) = estimateHand(board(waiting), -1, false) { _, _, _ ->
            WaitPreview(!temporary, true, listOf(ordinary, red), temporary, !temporary)
        }!!
        assertEquals("同巡振听", show(true).warning)
        assertEquals("立直见逃振听", show(false).warning)
        assertTrue(ordinary.spokenEstimate(true).contains("荣和 2番40符，自摸 3番30符，振听，不能荣和"))
    }

    @Test fun noYakuTsumoOnlyAndExhaustedWaitsRemainDistinct() {
        val b = board("4m 6m E E")
        b.meld(0, "chi", "1p 2p 3p")
        b.meld(0, "pon", "W W W")
        b.meld(0, "ankan", "9s 9s 9s 9s")
        val noYaku = WaitScore("5m", 3, false, null, null)
        fun show(wait: WaitScore) = estimateHand(b, -1, false) { _, _, _ ->
            WaitPreview(false, false, listOf(wait))
        }!!
        assertEquals("无役", show(noYaku).warning)
        assertEquals("仅自摸", show(noYaku.copy(tsumo = tsumo)).warning)
        assertEquals("无役", waitValueText(null))
        b.meld(1, "kakan", "5mr 5m 5m 5m")
        val dead = show(noYaku.copy(unseen = 0))
        assertTrue(dead.waiting)
        assertTrue(dead.shape.improvements.isEmpty())
        assertEquals("待牌已见尽", dead.warning)
    }

    @Test fun forcedRiichiTsumogiriRetainsWaitsWhileSelfDrawIsNotAssumedToBeADiscard() {
        val b = board("$waiting W", 13).put("drawn", true)
        b.seat(0).put("riichi", true)
        val locked = estimateHand(b, -1, false) { _, slot, declare ->
            assertEquals(13, slot)
            assertFalse(declare)
            WaitPreview(true, false, listOf(ordinary, red))
        }!!
        assertTrue(locked.waiting)
        assertEquals("W", locked.discard)
        val won = board("$waiting 5s", 13).put("drawn", true)
        won.seat(0).put("riichi", true)
        won.getJSONArray("legal").getJSONArray(0).put(JSONObject("""{"type":"hora","target":0}"""))
        val result = withoutScoring(won)!!
        assertEquals(-1, result.shape.shanten)
        assertEquals("可自摸", result.distance)
        assertNull(result.discard)
    }

    @Test fun failedScoringKeepsShapeAndCountsWithoutInventingHanOrFu() {
        val b = board(waiting)
        for (cause in listOf(IllegalStateException("native failure"), JSONException("bad preview"))) {
            val result = estimateHand(b, -1, false) { _, _, _ -> throw cause }!!
            assertTrue(result.waiting)
            assertNull(result.preview)
            assertEquals(4, result.unseen)
        }
        assertEquals("2 倍役满", waitValueText(ron.copy(yakuman = true, han = 26, fu = 0)))
        assertEquals("13番", waitValueText(ron.copy(han = 13, fu = 0)))
    }

    @Test fun skipSettlementsAndMalformedViewsButKeepThirteenSidedKokushi() {
        val b = board("1m 9m 1p 9p 1s 9s E S W N P F C")
        assertEquals(13, currentEfficiency(b)!!.improvements.size)
        assertEquals(0, currentEfficiency(b)!!.shanten)
        assertNull(withoutScoring(b.put("done", true)))
        assertNull(withoutScoring(b.put("done", false).put("result", JSONObject())))
        assertNull(withoutScoring(board("1m 2m")))
        assertNull(withoutScoring(board("1m 2m 3m 4p 5p 6p 7s 8s 9s 4s 6s E ?")))
    }

    @Test fun compactPairNamesTheRedFiveAndPreservesTheActualHanFuPairs() {
        val highFu = ordinary.copy(ron = ron.copy(han = 1, fu = 70))
        val highHan = red.copy(ron = ron.copy(han = 4, fu = 30))
        val status = estimateHand(board(waiting), -1, false) { _, _, _ ->
            WaitPreview(false, false, listOf(highFu, highHan))
        }!!
        val summary = status.summary
        assertTrue(summary.contains("五索，荣和 1番70符，自摸 3番30符"))
        assertTrue(summary.contains("赤五索，荣和 4番30符，自摸 4番30符"))
        assertFalse(summary.contains("4番70符"))
        val brief = checkNotNull(status.brief)
        assertFalse(brief.sameValues)
        assertEquals("5s", brief.example!!.pai)
    }

    @Test fun identicalValuesCanShareOneCaptionButASingleChangedTsumoCannot() {
        val waits = listOf("1s", "4s", "7s").map { ordinary.copy(pai = it) }
        val same = WaitPreview(false, false, waits).compactWaits()
        assertTrue(same.sameValues)
        assertEquals("3种待牌同值，荣和 2番40符，自摸 3番30符", same.description)
        val mixed = WaitPreview(false, false, waits.dropLast(1) +
            waits.last().copy(tsumo = tsumo.copy(fu = 40))).compactWaits()
        assertFalse(mixed.sameValues)
        assertEquals("以一索为例，荣和 2番40符，自摸 3番30符，另有2种待牌", mixed.description)
    }

    @Test fun compactFuritenDisablesRonAndNeverUsesAnExhaustedOrUnpayableExample() {
        val all = listOf(ordinary.copy(unseen = 0), ordinary.copy(pai = "2s", tsumo = null), red)
        val blocked = WaitPreview(false, true, all).compactWaits()
        assertEquals(listOf("2s", "5sr"), blocked.live.map { it.pai })
        val sample = checkNotNull(blocked.example)
        assertEquals("5sr", sample.pai)
        assertNull(sample.ron)
        assertTrue(blocked.description.contains("不能荣和，自摸 无役"))
        assertTrue(blocked.description.contains("赤五索，不能荣和，自摸 4番30符"))
        assertFalse(blocked.description.contains("2番40符"))
        val dead = WaitPreview(false, false, all.take(1)).compactWaits()
        assertNull(dead.example)
        assertFalse(dead.description.contains("番"))
    }

    @Test fun compactNoYakuAndTsumoOnlyAreNotReplacedByTheoreticalRonPoints() {
        val waits = listOf(ordinary.copy(ron = null, tsumo = null), red.copy(ron = null))
        val shown = WaitPreview(false, false, waits).compactWaits()
        assertEquals("5sr", shown.example!!.pai)
        assertEquals("五索，荣和 无役，自摸 无役，赤五索，荣和 无役，自摸 4番30符", shown.description)
        val limit = WaitPreview(false, false, listOf(
            ordinary.copy(ron = ron.copy(han = 26, fu = 0, yakuman = true))
        )).compactWaits()
        assertTrue(limit.description.contains("荣和 2 倍役满"))
        assertFalse(limit.description.contains("26番"))
    }
}
