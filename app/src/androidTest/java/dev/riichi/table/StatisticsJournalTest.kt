package dev.riichi.table

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StatisticsJournalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "stats-${UUID.randomUUID()}.db"

    @After fun removeFixture() {
        context.deleteDatabase(name)
    }

    @Test fun onlyFinishedOriginalsInOpeningOrderReachTheCharts() = runBlocking {
        val setup = Journal(context, name)
        val decisions = try {
            setup.ensureExample()
            setup.bookmark(setup.start(44), 0, true) // A visible, unfinished game.
            setup.decisions(EXAMPLE_ID).size
        } finally {
            setup.close()
        }

        // Use a complete engine-produced tape as the test input. Only the
        // positive-ID original can be sent to Miai. The other two old headers
        // have final scores but cannot be replayed under this rules version.
        context.openOrCreateDatabase(name, 0, null).use { database ->
            fun copy(id: Int, created: Long, revision: String, order: Int) {
                database.execSQL("""INSERT INTO games
                    (id, seed, created, version, nextStep, done, pendingMark,
                     score, rightScore, acrossScore, leftScore, resumeOrder)
                    SELECT ?, seed, ?, ?, nextStep, done, 0,
                           score, rightScore, acrossScore, leftScore, ?
                    FROM games WHERE id = $EXAMPLE_ID""", arrayOf<Any>(id, created, revision, order))
            }
            copy(11, 1000, "old", 20)
            copy(12, 500, "old", 30)
            copy(13, 1000, REPLAY_VERSION, 10)
            copy(14, 2000, REPLAY_VERSION, 40)
            copy(15, 3000, REPLAY_VERSION, 50)
            database.execSQL("UPDATE games SET parentId = 13, forkStep = 0 WHERE id = 14")
            for (id in 13..15) database.execSQL("""INSERT INTO batches
                SELECT $id, step, choices, board, selected, marked FROM batches WHERE gameId = $EXAMPLE_ID""")
            // Resume the newest original immediately before its final move.
            database.execSQL("UPDATE games SET done = 0, nextStep = nextStep - 1 WHERE id = 15")
            database.execSQL("DELETE FROM batches WHERE gameId = 15 AND step = (SELECT nextStep FROM games WHERE id = 15)")
        }

        val before = Journal(context, name)
        try {
            val current = checkNotNull(before.latest())
            assertEquals(15L, current.id)
            assertFalse(current.assisted)
            before.markAssisted(current.id)
            before.markAssisted(current.id)
        } finally {
            before.close()
        }
        val journal = Journal(context, name)
        try {
            val resumed = checkNotNull(journal.latest())
            assertTrue(resumed.assisted)
            val original = checkNotNull(journal.load(13))
            val batch = original.history.last()
            MatchRules().use { rules ->
                val board = rules.open(resumed.seed, resumed.history, resumed.south)
                val final = rules.advance(batch)
                val selected = if (batch.isNotEmpty() && board.needsPlayer()) batch[0] else -1
                journal.commit(resumed.id, resumed.history.size, batch, board, selected, false, true, final)
            }
            journal.markAssisted(resumed.id) // Already recorded. Finishing freezes eligibility.
            assertTrue(runCatching { journal.markAssisted(original.id) }.isFailure)
            assertEquals(original, journal.load(original.id))
            val finished = checkNotNull(journal.load(resumed.id))
            assertTrue(finished.done && finished.assisted)
            assertEquals(original.history, finished.history)
            assertTrue(journal.archive().any { it.id == resumed.id && it.done })
            assertEquals(decisions, journal.decisions(resumed.id).size)
            ReplayTape(finished).use { assertTrue(it.frame(finished.history.size).board.getBoolean("done")) }

            val comparable = journal.decisions(13).filterNot { it.onlyOneChoice() }
            val seen = mutableListOf<Int>()
            val store = LiveStatistics(journal, null, {}) { d ->
                seen.add(d.step)
                assertTrue(d.board.eventsFor(1).length() == 0 && d.board.actions(2).length() == 0)
                val count = d.board.actions().length()
                Advice(d.selected, List(count) { it to 1.0 / count })
            }
            store.archive()
            val stats = store.results.value
            assertEquals(listOf(12L, 11L, 13L), stats.points.map { it.gameId })
            assertEquals(comparable.map { it.step }, seen)
            assertEquals(3, stats.games)
            assertEquals(3, stats.totalRanked)
            assertEquals(1, stats.processed)
            assertEquals(1, stats.analyzed)
            assertEquals(2, stats.unavailable)
            assertEquals(comparable.size, stats.compared)
            assertEquals(comparable.size, stats.hits)
            assertTrue(stats.hands > 1)
            assertEquals(stats, statisticsSnapshot(journal.countedGames().first()))
            store.archive()
            assertEquals(comparable.size, seen.size)
        } finally {
            journal.close()
        }
    }
}
