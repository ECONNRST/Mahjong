package dev.riichi.table

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Recovery tests use only generated data in a throwaway QA file. */
@RunWith(AndroidJUnit4::class)
class StatisticsRecoveryTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val name = "recover-statistics-${UUID.randomUUID()}.db"

    @After fun remove() { context.deleteDatabase(name) }

    private fun report(line: String) =
        runner.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })

    private suspend fun <T> read(block: suspend (Journal) -> T): T {
        val db = Journal(context, name)
        try { return block(db) } finally { db.close() }
    }

    private fun firstChoice(d: Decision): Advice {
        val n = d.board.actions().length()
        return Advice(d.selected, List(n) { it to 1.0 / n })
    }

    @Test fun upgradeAndResumeStopAtLastDurableComparison() = runBlocking {
        val tape = read { db ->
            db.ensureExample()
            checkNotNull(db.load(EXAMPLE_ID))
        }
        context.openOrCreateDatabase(name, 0, null).use { db ->
            db.execSQL("DROP TABLE player_ledger")
            // Recreate the v5 header. Downgrading only user_version would
            // leave the v7 seating columns in place before the real migration.
            db.execSQL("""CREATE TABLE games_v5 (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, seed INTEGER NOT NULL, created INTEGER NOT NULL,
                version TEXT NOT NULL, nextStep INTEGER NOT NULL, done INTEGER NOT NULL, pendingMark INTEGER NOT NULL,
                parentId INTEGER, forkStep INTEGER, wind INTEGER, kyoku INTEGER, honba INTEGER, score INTEGER,
                resumeOrder INTEGER NOT NULL DEFAULT 0, explicitPaused INTEGER NOT NULL DEFAULT 0,
                rightScore INTEGER, acrossScore INTEGER, leftScore INTEGER, scoresPending INTEGER NOT NULL DEFAULT 0,
                south INTEGER NOT NULL DEFAULT 0, simple INTEGER NOT NULL DEFAULT 0, assisted INTEGER NOT NULL DEFAULT 0
            )""")
            db.execSQL("""INSERT INTO games_v5 SELECT id,seed,created,version,nextStep,done,pendingMark,
                parentId,forkStep,wind,kyoku,honba,score,resumeOrder,explicitPaused,rightScore,acrossScore,
                leftScore,scoresPending,south,simple,assisted FROM games""")
            db.execSQL("DROP TABLE games")
            db.execSQL("ALTER TABLE games_v5 RENAME TO games")
            db.execSQL("""INSERT INTO games
                (id, seed, created, version, nextStep, done, pendingMark, score, rightScore, acrossScore, leftScore)
                SELECT 1, seed, created, version, nextStep, done, 0, score, rightScore, acrossScore, leftScore
                FROM games WHERE id = $EXAMPLE_ID""")
            db.execSQL("INSERT INTO batches SELECT 1, step, choices, board, selected, marked " +
                "FROM batches WHERE gameId = $EXAMPLE_ID")
            db.execSQL("INSERT INTO games (id,seed,created,version,nextStep,done,pendingMark,assisted) " +
                "VALUES (2,42,222,'$REPLAY_VERSION',1,1,0,1)")
            db.version = 5
        }
        val expected = replayMatchFacts(tape)
        val started = CompletableDeferred<Unit>()
        val evaluated = mutableListOf<Int>()
        val comparable = read { db ->
            assertNull(db.countedGame(1)?.ledger)
            assertNull(db.countedGame(2))
            assertTrue(checkNotNull(db.load(1)).done)
            val decisions = db.decisions(1).filterNot { it.onlyOneChoice() }
            val worker = LiveStatistics(db, null, {}) { d ->
                if (evaluated.size == 4) {
                    started.complete(Unit)
                    awaitCancellation()
                }
                evaluated.add(d.step)
                firstChoice(d)
            }
            val task = launch { worker.archive() }
            withTimeout(20_000) { started.await() }
            val partial = worker.results.value
            assertTrue(partial.loading)
            assertEquals(1, partial.games)
            assertEquals(1, partial.totalRanked)
            assertEquals(expected.hands, partial.hands)
            assertNull(partial.points.single().compared)
            task.cancelAndJoin()
            val row = checkNotNull(db.countedGame(1)?.ledger)
            assertEquals(4, row.compared)
            assertEquals(expected, row.facts)
            decisions.map { it.step }
        }
        read { db ->
            val worker = LiveStatistics(db, null, {}) { d ->
                evaluated.add(d.step)
                firstChoice(d)
            }
            worker.archive()
            assertEquals(comparable, evaluated)
            val warm = worker.results.value
            assertEquals(1, warm.analyzed)
            assertEquals(comparable.size, warm.compared)
            assertEquals(warm.hits, warm.compared)
            assertEquals(0, warm.unavailable)
            assertFalse(warm.loading)
            assertEquals(warm, statisticsSnapshot(db.countedGames().first()))
        }
        // Even a cold process must reuse the summaries. The screen doesn't
        // need to initialize Miai to do this.
        read { db ->
            val worker = LiveStatistics(db, null, {}) { throw AssertionError("Unexpected cold inference") }
            worker.archive()
            assertEquals(comparable.size, worker.results.value.hits)
            assertEquals(1, worker.results.value.processed)
        }
    }

    @Test fun summaryReadsAreIndependentOfTapeLengthAndPolicy() = runBlocking {
        read { it.completedOriginals() }
        // Deliberately no batches or board snapshots. Accessing a tape would
        // fail immediately. All 1,000 games have materialized final totals.
        val games = 1_000
        context.openOrCreateDatabase(name, 0, null).use { db ->
            db.beginTransaction()
            try {
                for (id in 1..games) {
                    db.execSQL("""INSERT INTO games
                        (id,seed,created,version,nextStep,done,pendingMark,score,rightScore,acrossScore,leftScore)
                        VALUES ($id,42,$id,'$REPLAY_VERSION',1400,1,0,25000,35000,20000,20000)""")
                    db.execSQL("""INSERT INTO player_ledger
                        (gameId,balance0,balance1,balance2,balance3,hands,riichi,wins,dealtIn,openHands,
                         winPoints,through,lastDecision,cursor,hits,compared,revision)
                        VALUES ($id,25000,35000,20000,20000,12,3,2,2,5,12400,1400,1390,1390,55,90,?)""",
                        arrayOf(POLICY_REVISION))
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        read { db ->
            val worker = LiveStatistics(db, null, {}) { throw AssertionError("Reanalyzed a complete game") }
            val samples = List(11) {
                val start = System.nanoTime()
                worker.archive()
                val elapsed = (System.nanoTime() - start) / 1_000_000.0
                val stats = worker.results.value
                assertFalse(stats.loading)
                assertEquals(games, stats.games)
                assertEquals(games, stats.processed)
                assertEquals(games, stats.analyzed)
                assertEquals(12 * games, stats.hands)
                assertEquals(90 * games, stats.compared)
                assertEquals(55 * games, stats.hits)
                assertEquals(50, stats.points.size)
                assertEquals(games.toLong(), stats.points.last().gameId)
                elapsed
            }
            report("header-only games=$games coldMs=${samples.first()} medianMs=${samples.drop(1).sorted()[4]} " +
                "tapes=0 inferences=0")
        }
    }
}
