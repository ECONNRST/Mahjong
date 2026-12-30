package dev.riichi.table

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReplayTapeTest {
    private val seats = listOf("自家", "下家", "对家", "上家")
    private val calls = mapOf("chi" to "吃", "pon" to "碰", "daiminkan" to "明杠")

    private data class Hand(val save: Save, val positions: List<String>)

    private fun JSONObject.batch(claim: Boolean = false): List<Int> = List(4) { seat ->
        val moves = actions(seat)
        val call = if (!claim) null else (0 until moves.length()).firstOrNull {
            moves.getJSONObject(it).getString("type") in calls
        }
        call ?: getJSONArray("fallback").getInt(seat)
    }

    // Record the public view directly from a separate live table, before
    // creating the tape. Never consult a future board to build a replay frame.
    private fun record(seed: Long, claim: Boolean = false, nextDeal: Boolean = false): Hand =
        MatchRules().use { live ->
            val history = mutableListOf<List<Int>>()
            var board = live.open(seed)
            val positions = mutableListOf(board.forPlayer().toString())
            fun commit(batch: List<Int>) {
                check(history.size < 256)
                history.add(batch)
                board = live.advance(batch)
                positions.add(board.forPlayer().toString())
            }
            while (!board.settled()) commit(board.batch(claim))
            if (nextDeal) commit(emptyList())
            Hand(Save(1, seed, history, board.getBoolean("done"), false), positions)
        }

    private fun checkPrivacy(frame: ReplayFrame) {
        val board = frame.board
        for (key in listOf("seed", "wall", "history", "fallback")) assertFalse(board.has(key))
        val events = board.eventsFor(0)
        val hands = events.getJSONObject(1).getJSONArray("tehais")
        for (seat in 1..3) {
            assertEquals(0, board.actions(seat).length())
            assertEquals(0, board.eventsFor(seat).length())
            assertFalse(board.getJSONArray("players").getJSONObject(seat).has("hand"))
            val hand = hands.getJSONArray(seat)
            assertEquals(13, hand.length())
            repeat(hand.length()) { assertEquals("?", hand.getString(it)) }
        }
        for (i in 2 until events.length()) {
            val event = events.getJSONObject(i)
            if (event.getString("type") == "tsumo" && event.getInt("actor") != 0) {
                assertEquals("?", event.getString("pai"))
            }
        }
        assertFalse(frame.label.contains('?'))
    }

    @Test
    fun everyStepAndSeekMatchTheLivePositionBeforeThatChoice() {
        val (save, positions) = record(42, nextDeal = true)
        val labels = mutableListOf<String>()
        val decisions = mutableListOf<Int>()
        val end = save.history.size
        ReplayTape(save).use { tape ->
            var from = 0
            for (step in positions.indices) {
                val frame = tape.frame(step)
                val board = frame.board
                assertEquals(step, frame.step)
                assertEquals("step=$step", positions[step], board.toString())
                checkPrivacy(frame)
                labels.add(frame.label)
                if (step < end && board.needsPlayer()) {
                    decisions.add(step)
                    assertTrue(save.history[step][0] in 0 until board.actions().length())
                }
                val events = board.eventsFor(0)
                if (step in 1 until end && !board.settled()) {
                    for (i in from until events.length()) {
                        val event = events.getJSONObject(i)
                        val who = seats.getOrNull(event.optInt("actor", -1)) ?: continue
                        when (event.getString("type")) {
                            "dahai" -> {
                                val verb = if (event.optBoolean("tsumogiri")) "摸切" else "打出"
                                assertEquals("$who $verb ${tileName(event.getString("pai"))}", frame.label)
                            }
                            "reach" -> assertEquals("$who 立直", frame.label)
                            "tsumo" -> if (events.length() == from + 1 && event.getInt("actor") != 0) {
                                assertEquals("$who 摸牌", frame.label)
                            }
                        }
                    }
                }
                from = events.length()
            }
            assertEquals("东一局 · 开局", labels.first())
            assertTrue(labels.any { it.endsWith("立直") })
            assertTrue(labels.any { "摸切" in it })
            assertTrue("自摸" in labels[end - 1])
            assertTrue(labels[end].endsWith("开局"))
            assertEquals(positions.first(), tape.frame(0).board.toString())
        }

        // A choice index is not the batch offset. Exercise a cached rewind
        // followed by a fresh step, then cross the settlement in both directions.
        val index = decisions.size / 2
        val choice = decisions[index]
        assertTrue(choice > index)
        ReplayTape(save).use { tape ->
            for (step in listOf(end, choice, choice + 1, choice, choice + 2, 0, end - 1, end, end - 2, 1)) {
                val frame = tape.frame(step)
                assertEquals("seek=$step", positions[step], frame.board.toString())
                assertEquals(labels[step], frame.label)
            }
            assertTrue(tape.frame(choice).board.needsPlayer())
        }
    }

    @Test
    fun resolvedCallsRonAndDrawUsePublicNames() {
        val (save, positions) = record(3, claim = true)
        var count = 0
        ReplayTape(save).use { tape ->
            var from = 0
            for (step in positions.indices) {
                val frame = tape.frame(step)
                val events = frame.board.eventsFor(0)
                for (i in from until events.length()) {
                    val event = events.getJSONObject(i)
                    val verb = calls[event.getString("type")] ?: continue
                    val who = seats[event.getInt("actor")]
                    assertEquals("$who $verb ${tileName(event.getString("pai"))}", frame.label)
                    count++
                }
                from = events.length()
            }
        }
        assertTrue(count > 0)
        for ((seed, name) in listOf(1L to "荣和", 43L to "流局")) {
            val hand = record(seed)
            ReplayTape(hand.save).use { tape ->
                val last = tape.frame(hand.save.history.size)
                assertEquals(hand.positions.last(), last.board.toString())
                assertTrue(name in last.label)
            }
        }
    }

    @Test
    fun corruptFutureIsNotReadAndFailedSeekCannotMoveTheLiveTable() {
        MatchRules().use { live ->
            val first = live.open(17)
            val one = first.batch()
            val second = live.advance(one)
            val two = second.batch()
            val broken = List(4) { Int.MAX_VALUE }
            val save = Save(1, 17, listOf(one, two, broken), false, false)
            ReplayTape(save).use { tape ->
                assertEquals(first.forPlayer().toString(), tape.frame(0).board.toString())
                assertTrue(runCatching { tape.frame(3) }.isFailure)
                assertEquals(second.forPlayer().toString(), tape.frame(1).board.toString())
                val expected = tape.frame(2).board.toString()
                assertEquals(expected, live.advance(two).forPlayer().toString())
            }
        }
    }

    @Test
    fun emptySaveOnlyHasTheDealAndCloseAlsoInvalidatesCachedFrames() {
        val tape = ReplayTape(Save(7, 42, emptyList(), false, false))
        tape.use {
            assertEquals("东一局 · 开局", it.frame(0).label)
            for (step in listOf(-1, 1)) {
                val failure = runCatching { tape.frame(step) }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException)
            }
        }
        tape.close()
        assertTrue(runCatching { tape.frame(0) }.exceptionOrNull() is IllegalStateException)
    }
}
