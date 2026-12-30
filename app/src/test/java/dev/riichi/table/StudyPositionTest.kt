package dev.riichi.table

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StudyPositionTest {
    private val decisions = listOf(0, 3, 8, 15, 23).map { Decision(it, JSONObject(), 0, false) }
    private fun tape(step: Int) = ReplayState(42, ReplayFrame(step, JSONObject(), ""), 30,
        decisions, hands = listOf(0, 11, 18, 21))

    @Test fun contextIsNotARevealedChoice() {
        val t = tape(10)
        val ui = PlayState(replay = t, review = Review(42, decisions, t.contextIndex()!!), reviewHints = true)
        assertSame(t.frame.board, ui.visible)
        assertEquals(8, ui.review!!.current.step)
        assertFalse(ui.atDecision)
        assertTrue(ui.copy(replay = tape(8)).atDecision)
        assertFalse(ui.copy(review = null).atDecision)
        assertNull(t.copy(decisions = emptyList()).contextIndex())
    }

    @Test fun reportBelongsToCurrentHandEvenBeforeFirstDraw() {
        assertEquals(3, tape(11).contextIndex())
        assertEquals(3, tape(16).contextIndex())
        assertTrue(tape(11).inCurrentHand(decisions[3]))
        assertFalse(tape(18).inCurrentHand(decisions[3]))
        assertFalse(tape(18).inCurrentHand(decisions[4]))
        assertTrue(tape(30).inCurrentHand(decisions[4]))
    }

    @Test fun searchFindsBothAdjacentDecisionsAndSkipsTheCurrentOne() {
        assertEquals(listOf(2, 1, 0), decisions.searchFrom(10, -1).toList())
        assertEquals(listOf(3, 4), decisions.searchFrom(10, 1).toList())
        assertEquals(listOf(1, 0), decisions.searchFrom(8, -1).toList())
        assertEquals(listOf(3, 4), decisions.searchFrom(8, 1).toList())
        assertEquals(listOf(2, 3, 4), decisions.searchFrom(8, 0).toList())
        assertTrue(decisions.searchFrom(0, -1).isEmpty())
        assertTrue(decisions.searchFrom(30, 1).isEmpty())
    }

    @Test fun hintsAreNeverAnAutoplayRequest() {
        val state = PlayState()
        assertEquals(AssistMode.Off, state.assist)
        assertFalse(state.auto)
        assertFalse(state.copy(assist = AssistMode.Hint).auto)
        assertFalse(state.copy(reviewHints = true).auto)
        assertTrue(state.copy(assist = AssistMode.Auto).auto)
    }
}
