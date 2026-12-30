package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TileEfficiencyTest {
    @Test fun gainsAndLossesKeepDifferentFacesWhenTotalIsEqual() {
        val recorded = Efficiency(2, 1, linkedMapOf("1m" to 3, "P" to 2, "S" to 4))
        val other = Efficiency(3, 1, linkedMapOf("7m" to 3, "P" to 2, "S" to 4))
        assertEquals(OutsChange(mapOf("7m" to 3), mapOf("1m" to 3)), other.outsChange(recorded))
        assertEquals(OutsChange(mapOf("1m" to 3), mapOf("7m" to 3)), recorded.outsChange(other))
        assertEquals(null, other.outsChange(recorded.copy(shanten = 0)))
        assertEquals(null, other.outsChange(other.copy(action = 5)))
        assertEquals(null, other.outsChange(null))
    }

    @Test fun noPhantomDrawsForExhaustedWaitsOrSharedCounts() {
        val actual = Efficiency(1, 0, mapOf("E" to 2, "W" to 1))
        val fewer = Efficiency(2, 0, mapOf("E" to 1))
        val exhausted = Efficiency(3, 0, emptyMap())
        assertEquals(OutsChange(emptyMap(), mapOf("E" to 1, "W" to 1)), fewer.outsChange(actual))
        assertEquals(OutsChange(emptyMap(), actual.improvements), exhausted.outsChange(actual))
        assertEquals(OutsChange(actual.improvements, emptyMap()), actual.outsChange(exhausted))
    }

    private fun board(hand: String, vararg slots: Int): JSONObject {
        val tiles = hand.split(' ')
        val moves = JSONArray()
        val selected = if (slots.isEmpty()) intArrayOf(tiles.lastIndex) else slots
        for (slot in selected) {
            moves.put(JSONObject().put("type", "dahai").put("actor", 0)
                .put("index", slot).put("pai", tiles[slot]))
        }
        val players = JSONArray()
        repeat(4) { players.put(JSONObject().put("river", JSONArray()).put("melds", JSONArray())) }
        return JSONObject().put("hand", JSONArray(tiles)).put("players", players)
            .put("legal", JSONArray().put(moves)).put("dora", JSONArray())
    }

    private fun JSONObject.player(i: Int) = getJSONArray("players").getJSONObject(i)

    private fun JSONObject.meld(seat: Int, kind: String, tiles: String): JSONObject {
        val meld = JSONObject().put("type", kind).put("tiles", JSONArray(tiles.split(' ')))
        player(seat).getJSONArray("melds").put(meld)
        return meld
    }

    private fun expect(board: JSONObject, shanten: Int, vararg waits: Pair<String, Int>) {
        val actual = discardEfficiency(board).single()
        assertEquals(Efficiency(0, shanten, waits.toMap()), actual)
        assertEquals(waits.map { it.first }, actual.improvements.keys.toList())
    }

    @Test fun physicalCopiesUseTheirLegalActionIndicesAndShareNormalizedWaits() {
        val b = board("1m 2m 3m 4p 5p 6p 7s 8s 9s 5mr 5m 2s 3s 5m", 13, 9, 10)
        val drops = b.getJSONArray("legal").getJSONArray(0)
        val offered = JSONArray().put(JSONObject("""{"type":"reach"}""")).put(drops[0]).put(drops[1])
            .put(JSONObject("""{"type":"none"}""")).put(drops[2])
        b.getJSONArray("legal").put(0, offered)
        val waits = mapOf("1s" to 4, "4s" to 4)
        val before = b.toString()
        assertEquals(listOf(1, 2, 4).map { Efficiency(it, 0, waits) }, discardEfficiency(b))
        assertEquals(before, b.toString())
    }

    @Test fun discardingFromAnAlreadyCompleteHandKeepsTheDiscardVisible() {
        val b = board("1m 2m 3m 1p 2p 3p 1s 2s 3s E E E W W", *IntArray(14) { it })
        val all = discardEfficiency(b)
        assertEquals(14, all.size)
        val hand = b.getJSONArray("hand")
        for ((index, result) in all.withIndex()) {
            assertEquals(index, result.action)
            assertEquals(0, result.shanten)
            val tile = hand.getString(index)
            val seen = (0..13).count { hand.getString(it) == tile }
            assertEquals(4 - seen, result.improvements.getValue(tile))
        }
    }

    @Test fun calledDiscardRedFiveAndIndicatorAreCountedOnceWithoutLookingAtOtherHands() {
        val b = board("1m 2m 3m 4p 5p 6p 7s 8s 9s 4s 6s E E 5sr")
        b.getJSONArray("dora").put("5s")
        b.meld(2, "chi", "4s 5s 6s").put("called", "5s").put("target", 1)
        expect(b, 0, "5s" to 1)
        b.player(1).put("hand", JSONArray(listOf("5s", "5sr", "?")))
        b.put("events", JSONArray("""[[{"type":"dahai","pai":"5s"}],[{"type":"tsumo","pai":"5s"}]]"""))
        b.put("wall", JSONArray(listOf("5s", "5s")))
        b.player(1).getJSONArray("river").put(JSONObject("""{"pai":"5s","called":true}"""))
        expect(b, 0, "5s" to 1)
        b.player(3).getJSONArray("river").put(JSONObject("""{"pai":"5s"}"""))
        expect(b, 0) // Still structurally tenpai, with no unseen winning tile.
    }

    @Test fun overlappingShapesContributeAllTheirWaitsInTileOrder() {
        val gates = board("1m 1m 1m 2m 3m 4m 5mr 6m 7m 8m 9m 9m 9m C")
        expect(gates, 0, "1m" to 1, "2m" to 3, "3m" to 3, "4m" to 3, "5m" to 3,
            "6m" to 3, "7m" to 3, "8m" to 3, "9m" to 1)
        val pairsAndRuns = board("1m 1m 2m 2m 3m 3m 4m 4m 5m 5mr 6m 6m 7m C")
        expect(pairsAndRuns, 0, "1m" to 2, "4m" to 2, "7m" to 3)
    }

    @Test fun oneShantenIncludesEveryDrawThatReachesTenpai() {
        val b = board("1m 2m 3m 4p 5p 6p 7s 8s 2m 3m E E N W")
        expect(b, 1, "1m" to 3, "4m" to 4, "6s" to 4, "9s" to 4)
    }

    @Test fun sevenPairsRequireSevenDistinctFaces() {
        expect(board("1m 1m 9m 9m 1p 1p 9p 9p 5sr 5s E E C N"), 0, "C" to 3)
        expect(board("E E S S W W N N P P F C 9p 1s"), 1, "9p" to 3, "F" to 3, "C" to 3)
        val quad = board("E E E E S S W W N N P P F C")
        val result = discardEfficiency(quad).single()
        assertEquals(2, result.shanten)
        assertEquals(4, result.improvements.getValue("1m"))
    }

    @Test fun thirteenOrphansWithAndWithoutThePair() {
        val orphans = "1m 9m 1p 9p 1s 9s E S W N P F C"
        expect(board("$orphans 5pr"), 0, *orphans.split(' ').map { it to 3 }.toTypedArray())
        expect(board("1m 1m 9m 1p 9p 1s 9s E S W N P F 5pr"), 0, "C" to 4)
    }

    @Test fun fixedMeldsChangeTheHandSizeAndAllFourKanTilesAreVisible() {
        for (kind in listOf("ankan", "kakan", "daiminkan")) {
            val b = board("4m 6m E E N")
            b.meld(0, "chi", "1p 2p 3p")
            b.meld(0, "pon", "W W W")
            b.meld(0, kind, "9s 9s 9s 9s")
            b.meld(1, "pon", "5mr 5m 5m")
            expect(b, 0, "5m" to 1)
            b.player(1).getJSONArray("melds").remove(0)
            b.meld(1, kind, "5mr 5m 5m 5m")
            expect(b, 0)
        }
    }

    @Test fun impossibleFifthCopyIsNotTenpaiEvenAcrossFixedMelds() {
        val quad = discardEfficiency(board("E E E E S S S W W W N N N 1m")).single()
        assertEquals(1, quad.shanten)
        assertEquals(30, quad.improvements.size)
        assertFalse("S" in quad.improvements)

        val blocked = board("1m 2m 1p 2p 3p 7s 8s 9s E E N")
        blocked.meld(0, "ankan", "3m 3m 3m 3m")
        expect(blocked, 1, "1m" to 3, "2m" to 3, "E" to 2)

        val four = board("C N")
        four.meld(0, "chi", "1m 2m 3m")
        four.meld(0, "pon", "C C C")
        four.meld(0, "pon", "F F F")
        four.meld(0, "ankan", "9s 9s 9s 9s")
        val pair = discardEfficiency(four).single()
        assertEquals(1, pair.shanten)
        assertEquals(3, pair.improvements.getValue("N"))
        assertFalse("F" in pair.improvements)
    }

    @Test fun noInventedDiscardsFromResponsesSettlementsOrMalformedViews() {
        val b = board("1m 2m 3m 4p 5p 6p 7s 8s 9s 4s 6s E E N")
        b.put("result", JSONObject())
        assertTrue(discardEfficiency(b).isEmpty())
        b.remove("result")
        b.getJSONArray("legal").put(0, JSONArray("""[
            {"type":"pon","pai":"N"},{"type":"none"},
            {"type":"dahai","actor":1,"index":13,"pai":"N"},
            {"type":"dahai","actor":0,"index":13,"pai":"1m"},
            {"type":"dahai","actor":0,"index":14,"pai":"N"}]"""))
        assertTrue(discardEfficiency(b).isEmpty())
        assertTrue(discardEfficiency(board("1m 2m 3m N")).isEmpty())
        assertTrue(discardEfficiency(board("E E E E E 1p 1p 1p 1s 1s 1s N N C")).isEmpty())
    }
}
