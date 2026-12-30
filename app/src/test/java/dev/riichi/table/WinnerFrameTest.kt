package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class WinnerFrameTest {
    private fun board(): JSONObject {
        val seats = JSONArray()
        repeat(4) {
            seats.put(JSONObject("""{"count":13,"melds":[],"river":[]}"""))
        }
        // Neither a stray concealed hand on a player nor a public discard
        // entitles the renderer to expose that player's rack.
        seats.getJSONObject(2).put("hand", JSONArray("""["9s","8s"]"""))
            .put("river", JSONArray("""[{"pai":"5mr","reach":false}]"""))
        return JSONObject("""
            {"drawn":false,"dora":["P"],
             "hand":["1m","2m","3m","8p","8p","8p","9p","9p","4s","5s","6s","C","C"],
             "events":[[{"type":"dahai","actor":2,"pai":"5mr"}],[],[],[]]}
        """).put("players", seats)
    }

    private fun hands(frame: IntArray): List<IntArray> {
        var pos = 5 + frame[4]
        return List(4) {
            val count = frame[pos++]
            val tiles = frame.copyOfRange(pos, pos + count)
            pos += count
            pos += frame[pos] + 2 // discard count, discards, riichi position
            assertEquals(0, frame[pos++]) // no melds in this deal
            tiles
        }
    }

    @Test
    fun doubleRonUsesResultOrderAndAppendsTheSameRedDiscardToBothHands() {
        val b = board()
        val before = hands(tableFrame(b, -1))
        for (seat in 1..3) assertArrayEquals(IntArray(13) { -1 }, before[seat])
        val wins = JSONArray("""
            [
              {"actor":3,"target":2,"pai":"5mr",
               "hand":["1m","1m","1m","4m","6m","1p","2p","3p","3s","4s","5sr","E","E"]},
              {"actor":1,"target":2,"pai":"5mr",
               "hand":["4m","6m","4p","5pr","6p","7s","8s","9s","N","N","P","P","P"]}
            ]
        """)
        for (actor in listOf(3, 1)) {
            b.eventsFor(0).put(JSONObject().put("type", "hora").put("actor", actor).put("target", 2))
        }
        b.put("result", JSONObject().put("wins", wins))
        val frame = tableFrame(b, -1)
        val visible = hands(frame)
        assertArrayEquals(before[0], visible[0])
        assertArrayEquals(before[2], visible[2])
        assertArrayEquals(intArrayOf(0, 0, 0, 12, 20, 36, 40, 44, 80, 84, 88, 108, 108, 16), visible[3])
        assertArrayEquals(intArrayOf(12, 20, 48, 52, 56, 96, 100, 104, 120, 120, 124, 124, 124, 16), visible[1])
        val order = (frame[frame.lastIndex - 1] ushr 7) and 255
        assertEquals((1 shl 6) or (2 shl 2), order)
        for ((replaying, finished) in listOf(true to false, false to true, true to true)) {
            val expected = frame.clone()
            val bits = (if (replaying) 1 shl 15 else 0) or (if (finished) 1 shl 16 else 0)
            expected[frame.lastIndex - 1] = expected[frame.lastIndex - 1] or bits
            assertArrayEquals(expected, tableFrame(b, -1, replayReveal = replaying, finishReveal = finished))
        }
        assertArrayEquals(frame, tableFrame(b, -1))
        assertEquals(13, wins.getJSONObject(0).getJSONArray("hand").length())
        assertEquals(13, wins.getJSONObject(1).getJSONArray("hand").length())
    }

    @Test
    fun abortedTripleRonKeepsAllOpponentsConcealed() {
        val b = board()
        b.eventsFor(0).put(JSONObject("""{"type":"ryukyoku","reason":"sanchaho"}"""))
        b.put("result", JSONObject("""{"wins":[],"reason":"三家和了"}"""))
        val frame = tableFrame(b, -1)
        assertEquals(0, (frame[frame.lastIndex - 1] ushr 7) and 255)
        val visible = hands(frame)
        for (seat in 1..3) assertArrayEquals(IntArray(13) { -1 }, visible[seat])
    }
}
