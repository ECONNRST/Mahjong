package dev.riichi.table

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExampleJournalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "example-test-${UUID.randomUUID()}.db"
    private var journal = Journal(context, name)

    private fun reopen(sql: String? = null) {
        journal.close()
        if (sql != null) context.openOrCreateDatabase(name, 0, null).use { it.execSQL(sql) }
        journal = Journal(context, name)
    }

    @After
    fun cleanUp() {
        journal.close()
        context.deleteDatabase(name)
    }

    private fun fallback(board: JSONObject): List<Int> =
        if (board.settled()) emptyList() else List(4) { board.getJSONArray("fallback").getInt(it) }

    @Test
    fun lazyExampleReplaysToSettlementAndRetainsEditedBookmarksWithoutSwitching() = runBlocking {
        assertEquals(-42L, EXAMPLE_ID)
        assertEquals("示例", recordLabel(EXAMPLE_ID))
        assertEquals("示例", recordLabel(-43))
        val active = journal.start(7)
        assertEquals("#1", recordLabel(active))
        journal.bookmark(active, 0, true)
        val before = checkNotNull(journal.latest())
        assertNull(journal.load(EXAMPLE_ID))
        MatchRules().use { live ->
            val choices = fallback(live.open(7))
            coroutineScope { repeat(2) { launch { journal.ensureExample() } } }
            val expected = MatchRules().use { it.open(7, listOf(choices)) }
            assertEquals(expected.toString(), live.advance(choices).toString())
        }
        assertEquals(before, journal.latest())
        assertEquals(listOf(active, EXAMPLE_ID), journal.archive().map { it.id })
        val save = checkNotNull(journal.load(EXAMPLE_ID))
        assertEquals(42L, save.seed)
        assertTrue(save.done)
        assertFalse(save.marked)
        assertNull(save.parentId)
        assertNull(save.forkStep)
        assertTrue(save.history.any { it.isEmpty() })
        val decisions = journal.decisions(EXAMPLE_ID)
        val entry = journal.archive().single { it.id == EXAMPLE_ID }
        assertTrue(entry.done && entry.compatible)
        assertEquals(save.history.size, entry.step)
        assertEquals(decisions.size, entry.count)
        assertEquals(1, entry.marks)
        val marker = decisions[4]
        assertEquals(marker.step, decisions.single { it.marked }.step)
        assertEquals(0, marker.board.getInt("wind"))
        assertEquals(1, marker.board.getInt("kyoku"))
        assertEquals(0, marker.board.getInt("honba"))

        MatchRules().use { rules ->
            var board = rules.open(save.seed)
            var seen = 0
            for ((step, choices) in save.history.withIndex()) {
                assertEquals(fallback(board), choices)
                if (!board.settled() && board.needsPlayer()) {
                    val d = decisions[seen++]
                    assertEquals(step, d.step)
                    assertEquals(choices[0], d.selected)
                    assertEquals(board.eventsFor(0).toString(), d.board.eventsFor(0).toString())
                    assertEquals(board.actions().toString(), d.board.actions().toString())
                    assertFalse(d.board.has("fallback") || d.board.has("wall"))
                    for (seat in 1..3) {
                        assertEquals(0, d.board.eventsFor(seat).length())
                        assertEquals(0, d.board.actions(seat).length())
                        assertFalse(d.board.getJSONArray("players").getJSONObject(seat).has("hand"))
                    }
                }
                board = rules.advance(choices)
            }
            assertEquals(decisions.size, seen)
            assertTrue(board.settled() && board.getBoolean("done"))
            assertEquals(board.getJSONArray("players").getJSONObject(0).getInt("score"), entry.score)
            assertEquals(board.toString(), rules.open(save.seed, save.history).toString())
        }

        journal.bookmark(EXAMPLE_ID, marker.step, false)
        journal.bookmark(EXAMPLE_ID, decisions.first().step, true)
        val archive = journal.archive()
        reopen()
        journal.ensureExample()
        assertEquals(before, journal.latest())
        assertEquals(save, journal.load(EXAMPLE_ID))
        assertEquals(archive, journal.archive())
        assertEquals(decisions.first().step, journal.decisions(EXAMPLE_ID).single { it.marked }.step)
        assertEquals(active + 1, journal.start(8))
    }

    @Test
    fun teachingPrefixEndsAtTheEarliestFork() = runBlocking {
        journal.ensureExample()
        val choices = journal.decisions(EXAMPLE_ID)
        val late = choices.last()
        val early = choices[4]
        val first = journal.fork(EXAMPLE_ID, late.step)
        assertEquals(late.step, journal.examplePrefix(first))
        val second = journal.fork(first.id, early.step)
        assertEquals(early.step, journal.examplePrefix(second))
        reopen()
        assertEquals(early.step, journal.examplePrefix(checkNotNull(journal.latest())))
        assertEquals(0, journal.examplePrefix(checkNotNull(journal.load(journal.start(42)))))
    }

    @Test
    fun forkAndCompareThenExplicitlyResumeTheFinishedExample() = runBlocking {
        journal.ensureExample()
        assertNull(journal.latest())
        val example = checkNotNull(journal.load(EXAMPLE_ID))
        val target = journal.decisions(EXAMPLE_ID)[4]
        val branch = journal.fork(EXAMPLE_ID, target.step)
        assertEquals(1L, branch.id)
        assertEquals(EXAMPLE_ID, branch.parentId)
        assertEquals(example.history.take(target.step), branch.history)
        assertTrue(branch.marked)
        assertEquals(branch, journal.latest())
        val moves = example.history[target.step].toMutableList()
        MatchRules().use { rules ->
            val board = rules.open(branch.seed, branch.history)
            assertTrue(board.needsPlayer() && board.actions().length() > 1)
            moves[0] = (target.selected + 1) % board.actions().length()
            val after = rules.advance(moves)
            journal.commit(branch.id, target.step, moves, board, moves[0], true, after.getBoolean("done"), after)
        }
        val changed = journal.latest()
        val pair = journal.compareFork(branch.id)
        assertEquals(EXAMPLE_ID, pair.parentId)
        assertFalse(pair.parentIsBranch)
        assertEquals(target.selected, pair.original.selected)
        assertEquals(moves[0], pair.branch.selected)
        assertEquals(example, journal.load(EXAMPLE_ID))
        journal.activate(EXAMPLE_ID)
        reopen()
        journal.ensureExample()
        assertEquals(example, journal.latest())
        assertEquals(changed, journal.load(branch.id))
        assertEquals(2L, journal.start(11))
    }

    @Test
    fun partialExampleImportRollsBackWithoutChangingTheCurrentGame() = runBlocking {
        val id = journal.start(7)
        journal.bookmark(id, 0, true)
        val current = journal.latest()
        val archive = journal.archive()
        reopen("""CREATE TRIGGER omit_example_step BEFORE INSERT ON batches
            WHEN NEW.gameId = $EXAMPLE_ID AND NEW.step = 2 BEGIN SELECT RAISE(IGNORE); END""")
        assertTrue(runCatching { journal.ensureExample() }.isFailure)
        reopen()
        assertNull(journal.load(EXAMPLE_ID))
        assertEquals(current, journal.latest())
        assertEquals(archive, journal.archive())
        assertEquals(id + 1, journal.start(8))
    }
}
