package dev.riichi.table

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DeclarationTest {
    private fun deal(dealer: Int = 0) = JSONObject("""{
        "oya":$dealer, "result":null, "legal":[[],[],[],[]],
        "players":[{"river":[]},{"river":[]},{"river":[]},{"river":[]}],
        "events":[[{"type":"start_game","id":0},{"type":"start_kyoku","oya":$dealer},
            {"type":"tsumo","actor":$dealer}],[],[],[]]}""")

    private fun event(type: String, seat: Int) = JSONObject().put("type", type).put("actor", seat)
    private fun JSONObject.next(vararg changes: JSONObject) = JSONObject(toString()).apply {
        val events = getJSONArray("events").getJSONArray(0)
        changes.forEach { events.put(it) }
    }

    private val stream = DeclarationStream(mutableListOf())

    @Test fun restoredHistoryPrivateViewsAndOfferedActionsAreSilent() {
        val loaded = deal().next(event("reach", 0))
        stream.accept(loaded, false)
        val offer = loaded.next(event("dahai", 0))
        offer.getJSONArray("events").getJSONArray(1).put(event("pon", 1))
        offer.getJSONArray("legal").getJSONArray(0).put(event("chi", 0))
        stream.accept(offer, false)
        assertTrue(stream.visible.isEmpty())
    }

    @Test fun onlyCommittedActorsAnnounceAndAllKanTypesKeepTheirWind() {
        var board = deal(2)
        stream.accept(board, false)
        board = board.next(event("chi", -1), event("pon", 4), event("reach", 1).put("actor", "1"))
        stream.accept(board, false)
        assertTrue(stream.visible.isEmpty())
        board = board.next(event("daiminkan", 0), event("ankan", 1), event("kakan", 2), event("pon", 3))
        stream.accept(board, false)
        assertEquals(listOf("自家，西家，明杠", "下家，北家，暗杠", "对家，东家，加杠", "上家，南家，碰"),
            stream.visible.map { it.description })
    }

    @Test fun acceptanceAndNextDiscardDoNotRestartTheStampOrMoveItsAnchor() {
        val start = deal()
        stream.accept(start, false)
        val declared = start.next(event("reach", 0))
        stream.accept(declared, false)
        val first = stream.visible.single()
        stream.accept(declared, false)
        stream.accept(declared.next(), true)
        val paid = declared.next(event("dahai", 0), event("reach_accepted", 0), event("tsumo", 1))
        paid.getJSONArray("players").getJSONObject(0).getJSONArray("river").put("5s")
        stream.accept(paid, true)
        assertSame(first, stream.visible.single())
        assertEquals(0, first.river)
        assertEquals(600, first.timing.total)
    }

    @Test fun callersCoexistAndAnOldExpiryCannotDeleteANewerCall() {
        val start = deal()
        stream.accept(start, true)
        val now = start.next(event("reach", 0), event("dahai", 0), event("pon", 2))
        stream.accept(now, true)
        assertEquals(listOf("立直", "碰"), stream.visible.map { it.word })
        assertEquals(listOf(340, 254), stream.visible.map { it.timing.total })
        val old = stream.visible.last()
        stream.accept(now.next(event("kakan", 2), event("tsumo", 2)), true)
        assertFalse(stream.visible.remove(old))
        assertEquals(listOf("立直", "加杠"), stream.visible.map { it.word })
    }

    @Test fun rewindsSwappedHistoriesAndLongSeeksClearInsteadOfReplaying() {
        val start = deal()
        val called = start.next(event("pon", 1))
        for (jump in listOf(start, deal(2).next(event("chi", 3)), start.next(event("chi", 2)),
            start.next(event("chi", 2), event("reach", 0)),
            called.next(event("dahai", 1), event("tsumo", 2), event("dahai", 2), event("pon", 0)))) {
            val view = DeclarationStream(mutableListOf())
            view.accept(start, false)
            view.accept(called, false)
            assertEquals("碰", view.visible.single().word)
            view.accept(jump, false)
            assertTrue(view.visible.isEmpty())
        }
    }

    @Test fun seatLanesReserveTheRacksAndTheNextRiverRowFromFourByThreeToWideReplay() {
        for (w in listOf(1333f, 1600f, 1778f, 2222f, 2700f)) {
            for (river in listOf(0, 5, 6, 11, 12, 18, 21, 22, 32)) {
                for (seat in 0..3) for (word in listOf("立直", "吃", "加杠")) {
                    val cue = Declaration(seat, word, "东", river, false)
                    val frame = cue.frame(w, 1000f)
                    val top = frame.y - frame.height / 2
                    val bottom = frame.y + frame.height / 2
                    val distance = abs(frame.x - w / 2) - frame.width / 2
                    assertTrue(frame.x - frame.width / 2 >= .153f * w)
                    assertTrue(frame.x + frame.width / 2 <= .847f * w)
                    assertTrue(top > 102f && bottom < 750f)
                    if (seat % 2 == 1) {
                        assertEquals(word == "立直", cue.vertical)
                        assertTrue(distance > when {
                            river < 6 -> 271f
                            river < 12 -> 331f
                            else -> 393f
                        })
                        assertTrue(top > 300f && bottom < 510f)
                    } else if (river < 6) {
                        assertEquals(w / 2, frame.x, .01f)
                        assertTrue(if (seat == 0) top > 620f else bottom < 201f)
                    } else {
                        assertTrue(distance > if (river >= 22) 393f else 165f)
                        assertTrue(if (seat == 0) top > 550f && bottom < 670f else top > 162f && bottom < 265f)
                    }
                }
            }
        }
    }
}
