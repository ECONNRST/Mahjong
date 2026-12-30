package dev.riichi.table

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JournalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "journal-test-${UUID.randomUUID()}.db"
    private var journal = Journal(context, name)

    private fun reopen() {
        journal.close()
        journal = Journal(context, name)
    }

    @After
    fun cleanUp() {
        journal.close()
        context.deleteDatabase(name)
    }

    private val board = MatchRules().use { it.open(17) }.apply {
        // Keep an actual renderable seat-zero view and tag the private fields
        // so a masking regression remains visible in the persisted snapshot.
        put("reachDiscards", JSONArray().put(0).put(3))
        getJSONArray("players").getJSONObject(1).put("hand", JSONArray().put("secret"))
        for (key in listOf("events", "legal")) {
            for (seat in 1..3) getJSONArray(key).put(seat, JSONArray().put("secret"))
        }
        put("result", JSONObject().put("ura", "secret"))
        put("wall", JSONArray().put("secret"))
    }
    private val move = listOf(0, -1, -1, -1)

    @Test
    fun restoreReviewAndKeepOldGames() = runBlocking {
        assertNull(journal.latest())
        val id = journal.start(17)
        journal.bookmark(id, 0, true)
        reopen()
        assertEquals(Save(id, 17, emptyList(), false, true), journal.latest())
        journal.commit(id, 0, move, board, 0, marked = true, done = false)
        assertFalse(journal.latest()!!.marked)
        val other = listOf(-1, 0, -1, -1)
        journal.commit(id, 1, other, JSONObject(), -1, false, false)
        journal.commit(id, 2, emptyList(), JSONObject(), -1, false, false)
        board.put("left", 68)
        journal.commit(id, 3, move, board, 0, false, true)
        reopen()
        assertEquals(Save(id, 17, listOf(move, other, emptyList(), move), true, false), journal.latest())
        val decisions = journal.decisions(id)
        assertEquals(listOf(0, 3), decisions.map { it.step })
        assertEquals(listOf(true, false), decisions.map { it.marked })
        assertEquals(0, decisions.first().selected)
        val view = decisions.first().board
        assertEquals(69, view.getInt("left"))
        assertEquals("[0,3]", view.getJSONArray("reachDiscards").toString())
        assertEquals(25000, view.getJSONArray("players").getJSONObject(0).getInt("score"))
        assertFalse(view.has("fallback"))
        assertFalse(view.toString().contains("secret"))
        for (key in listOf("events", "legal")) {
            val seats = view.getJSONArray(key)
            assertEquals(4, seats.length())
            assertEquals(board.getJSONArray(key).getJSONArray(0).toString(), seats.getJSONArray(0).toString())
            for (i in 1..3) {
                assertEquals(0, seats.getJSONArray(i).length())
                assertEquals(1, board.getJSONArray(key).getJSONArray(i).length())
            }
        }
        journal.bookmark(id, 0, false)
        journal.bookmark(id, 3, true)
        val fresh = journal.start(17)
        reopen()
        assertTrue(fresh > id)
        assertEquals(Save(fresh, 17, emptyList(), false, false), journal.latest())
        assertTrue(journal.decisions(fresh).isEmpty())
        assertEquals(null, journal.lastDecision(fresh))
        assertEquals(3, journal.lastDecision(id)?.step)
        assertEquals(true, journal.lastDecision(id)?.marked)
        assertEquals(listOf(false, true), journal.decisions(id).map { it.marked })
    }

    @Test
    fun recentCountsOnlyReviewableDecisionsAndKeepsOlderData() = runBlocking {
        val before = System.currentTimeMillis()
        val ids = List(21) { index ->
            val id = journal.start(index.toLong())
            journal.commit(id, 0, move, board, 0, true, index != 20)
            id
        }
        val last = ids.last()
        journal.commit(last, 1, emptyList(), JSONObject(), -1, false, false)
        journal.commit(last, 2, move, board, 0, false, false)
        journal.bookmark(last, 2, true)
        journal.commit(journal.start(100), 0, listOf(-1, 0, -1, -1), JSONObject(), -1, false, false)
        journal.start(101)
        reopen()
        val entries = journal.recent()
        assertEquals(ids.reversed().take(20), entries.map { it.id })
        assertTrue(entries.all { it.created in before..System.currentTimeMillis() })
        assertEquals(LogEntry(last, entries.first().created, 2, 2, false, step = 3), entries.first())
        assertTrue(entries.drop(1).all { it.done && it.count == 1 && it.marks == 1 })
        assertEquals(1, journal.decisions(ids.first()).size)
    }

    @Test
    fun incompatibleReplayVersionStillAllowsReview() = runBlocking {
        val id = journal.start(7)
        journal.commit(id, 0, move, board, 0, false, false)
        journal.close()
        context.openOrCreateDatabase(name, 0, null).use { db ->
            db.rawQuery("SELECT version FROM games", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("0.4.12+0.10.4.v1", cursor.getString(0))
            }
            db.execSQL("UPDATE games SET version = 'incompatible'")
        }
        journal = Journal(context, name)
        assertTrue(runCatching { journal.latest() }.exceptionOrNull() is IllegalStateException)
        assertEquals(id, journal.recent().single().id)
        assertEquals(1, journal.decisions(id).size)
    }

    @Test
    fun failedWritesLeaveProgressAndPendingMarkIntact() = runBlocking {
        val id = journal.start(23)
        journal.bookmark(id, 0, true)
        // A missing player view fails after advancing the row, inside the transaction.
        assertTrue(runCatching {
            journal.commit(id, 0, move, JSONObject(), 0, true, true)
        }.exceptionOrNull() is JSONException)
        assertTrue(runCatching { journal.commit(id, 1, move, board, 0, false, true) }.isFailure)
        reopen()
        assertEquals(Save(id, 23, emptyList(), false, true), journal.latest())
        journal.bookmark(id, 0, false)
        journal.commit(id, 0, move, board, 0, false, true)
        assertTrue(runCatching { journal.commit(id, 0, move, board, 0, true, false) }.isFailure)
        assertTrue(runCatching { journal.commit(id, 1, move, board, 0, true, false) }.isFailure)
        assertEquals(Save(id, 23, listOf(move), true, false), journal.latest())
        assertFalse(journal.decisions(id).single().marked)
    }
}
