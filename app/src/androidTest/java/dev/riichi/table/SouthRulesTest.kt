package dev.riichi.table

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SouthRulesTest {
    @Test
    fun hanchanResumesAtSouthOneAndReplaysToTheSameFinalSettlement() {
        val seed = 42L
        val history = mutableListOf<List<Int>>()
        MatchRules().use { live ->
            MatchRules().use { restored ->
                var board = live.open(seed, south = true)
                var resumed = false
                while (!board.getBoolean("done")) {
                    check(history.size < 3000) { "Hanchan did not terminate" }
                    assertTrue(board.getBoolean("south"))
                    if (!resumed && board.getInt("wind") == 1) {
                        assertFalse(board.settled())
                        assertEquals(1, board.getInt("kyoku"))
                        assertTrue(history.last().isEmpty())
                        for (seat in 0..3) {
                            val events = board.eventsFor(seat)
                            assertTrue(events.getJSONObject(0).getBoolean("south"))
                            assertEquals(seat, events.getJSONObject(0).getInt("id"))
                            assertEquals("S", events.getJSONObject(1).getString("bakaze"))
                        }
                        assertEquals(board.toString(), restored.open(seed, history, south = true).toString())
                        resumed = true
                    }
                    val batch = if (board.settled()) emptyList() else
                        List(4) { board.getJSONArray("fallback").getInt(it) }
                    history.add(batch)
                    board = live.advance(batch)
                    if (resumed) assertEquals(board.toString(), restored.advance(batch).toString())
                }
                assertTrue(resumed)
                assertTrue(board.getBoolean("south") && board.settled())
                val events = board.eventsFor(0)
                assertEquals("end_game", events.getJSONObject(events.length() - 1).getString("type"))
                assertEquals(board.toString(), restored.open(seed, history, south = true).toString())
            }
        }
    }

    @Test
    fun sameDealSwitchesFormatForBothLiveAndReviewPolicies() {
        val east = Rules.open(42)
        assertFalse(east.getBoolean("south"))
        assertFalse(east.eventsFor(0).getJSONObject(0).has("south"))
        val south = Rules.open(42, south = true)
        assertEquals(east.actions().toString(), south.actions().toString())
        assertEquals(east.eventsFor(0).length(), south.eventsFor(0).length())
        for (i in 1 until east.eventsFor(0).length()) {
            assertEquals(east.eventsFor(0).getJSONObject(i).toString(),
                south.eventsFor(0).getJSONObject(i).toString())
        }
        val ai = Ai(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            assertNull(ai.init())
            val eastLive = ai.choose(0, east.eventsFor(0), east.actions())
            val southReview = ai.review(south.eventsFor(0), south.actions()) { true }
            assertNull(eastLive.error)
            assertNull(southReview.error)
            // Compare the full distributions. The best discard may be the same.
            assertTrue(eastLive.candidates != southReview.candidates)
            assertEquals(southReview, ai.choose(0, south.eventsFor(0), south.actions()))
            assertEquals(eastLive, ai.review(east.eventsFor(0), east.actions()) { true })
            assertEquals(eastLive, ai.choose(0, east.eventsFor(0), east.actions()))
        } finally {
            ai.close()
        }
    }
}
