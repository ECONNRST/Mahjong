package dev.riichi.table

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the real Room transactions and rules engine in a disposable QA journal. */
@RunWith(AndroidJUnit4::class)
class PlayerLedgerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "player-ledger-${UUID.randomUUID()}.db"
    private lateinit var journal: Journal

    @Before fun open() {
        check(BuildConfig.DEBUG && context.packageName == "dev.riichi.table.qa")
        journal = Journal(context, name)
    }

    @After fun cleanUp() {
        if (::journal.isInitialized) journal.close()
        context.deleteDatabase(name)
    }

    private fun reopen(inspect: ((SQLiteDatabase) -> Unit)? = null) {
        journal.close()
        try {
            if (inspect != null) context.openOrCreateDatabase(name, 0, null).use(inspect)
        } finally {
            open()
        }
    }

    private suspend fun ledger(id: Long) = checkNotNull(journal.countedGame(id)?.ledger)
    private suspend fun finished() = withTimeout(10_000) { journal.countedGames().first() }

    /** Resume from disk using the native fallback players. The optional
     * agreement stands in for a prediction already available at commit. */
    private suspend fun advance(
        id: Long, decisions: Int = Int.MAX_VALUE, stopAtSettlement: Boolean = false,
        snapshots: Boolean = true, agreement: Agreement? = null, takeCalls: Boolean = false,
        observe: suspend (Int, Boolean, JSONObject) -> Unit = { _, _, _ -> }
    ): Save {
        val save = checkNotNull(journal.load(id))
        MatchRules().use { rules ->
            var board = rules.open(save.seed, save.history, save.south)
            var step = save.history.size
            var played = 0
            while (!board.getBoolean("done") && played < decisions) {
                check(step < 3_000)
                val own = !board.settled() && board.needsPlayer()
                val moves = if (board.settled()) emptyList() else List(4) { seat ->
                    val choices = board.actions(seat)
                    val claim = if (takeCalls && seat == 0) (0 until choices.length()).firstOrNull {
                        choices.getJSONObject(it).optString("type") in setOf("chi", "pon", "daiminkan", "kakan")
                    } else null
                    claim ?: board.getJSONArray("fallback").getInt(seat)
                }
                val after = rules.advance(moves)
                journal.commit(id, step, moves, board, if (own) moves[0] else -1,
                    marked = false, done = after.getBoolean("done"), after = after.takeIf { snapshots },
                    agreement = if (own) agreement else null)
                observe(step, own, after)
                if (own) played++
                step++
                board = after
                if (stopAtSettlement && board.settled()) break
            }
        }
        return checkNotNull(journal.load(id))
    }

    @Test fun everySettlementMatchesReplayAcrossRestarts() = runBlocking {
        for (south in listOf(false, true)) {
            val id = journal.start(42, south = south)
            val opening = ledger(id)
            assertEquals(id, opening.gameId)
            assertEquals(MatchFacts(List(4) { 25_000 }, 0, 0, 0, 0, 0, 0L), opening.facts)
            assertEquals(0, opening.through)
            assertEquals(-1, opening.lastDecision)
            assertEquals(-1, opening.cursor)
            assertEquals(POLICY_REVISION, opening.revision)
            val readyAnswer = if (south) null else Agreement.First
            var inlineCount = 0
            var last = -1
            var hands = 0
            var through = 0
            var expected = opening.facts
            suspend fun checkStep(step: Int, own: Boolean, after: JSONObject) {
                if (own) {
                    last = step
                    if (readyAnswer != null) inlineCount++
                }
                if (after.settled()) {
                    hands++
                    through = step + 1
                    val save = checkNotNull(journal.load(id))
                    val (facts, end) = recoverMatchFacts(save)
                    assertEquals(through, end)
                    assertEquals(hands, facts.hands)
                    assertEquals(List(4) { after.getJSONArray("players").getJSONObject(it).getInt("score") }, facts.scores)
                    expected = facts
                    if (!save.done) assertTrue(finished().none { it.game.id == id })
                }
                // An empty batch acknowledges the preceding hand. It must
                // not count a second settlement or advance the policy cursor.
                if (own || after.settled() || step == through) {
                    val live = ledger(id)
                    assertEquals("settlement at step $step", expected, live.facts)
                    assertEquals(through, live.through)
                    assertEquals(last, live.lastDecision)
                    assertEquals(if (readyAnswer == null) -1 else last, live.cursor)
                    assertEquals(inlineCount, live.hits)
                    assertEquals(inlineCount, live.compared)
                }
            }
            val first = advance(id, stopAtSettlement = true, agreement = readyAnswer, observe = ::checkStep)
            assertFalse(first.done)
            val paused = ledger(id)
            reopen()
            assertEquals(first, journal.latest())
            assertEquals(paused, ledger(id))
            val save = advance(id, agreement = readyAnswer, observe = ::checkStep)
            assertTrue(save.done)
            val item = finished().single { it.game.id == id }
            val completed = checkNotNull(item.ledger)
            assertEquals(save.history.size, completed.through)
            assertEquals(replayMatchFacts(save), completed.facts)
            assertEquals(checkNotNull(journal.lastDecision(id)).step, completed.lastDecision)
            if (south) {
                assertTrue(completed.facts.hands >= 5)
            } else {
                assertEquals(4, completed.facts.hands)
                assertEquals(32_500, completed.facts.scores.first())
                assertEquals(2, completed.facts.riichi)
                assertEquals(2, completed.facts.wins)
                assertEquals(9_500L, completed.facts.winPoints)
            }
        }
    }

    @Test fun cursorRejectsDuplicateSkippedAndFailedAnswers() = runBlocking {
        val id = journal.start(42)
        assertNull(journal.nextDecision(id, -1))
        assertFalse(journal.recordComparison(id, -1, 0, Agreement.First))
        advance(id, decisions = 4)
        val all = journal.decisions(id)
        assertEquals(4, all.size)
        var cursor = -1
        for (d in all) {
            val next = checkNotNull(journal.nextDecision(id, cursor))
            assertEquals(d.step, next.step)
            assertEquals(d.selected, next.selected)
            assertEquals(d.board.toString(), next.board.toString())
            cursor = d.step
        }
        assertNull(journal.nextDecision(id, cursor))
        val (a, b, c, d) = all.map { it.step }
        assertTrue(b > a + 1)
        val initial = ledger(id)
        assertFalse(journal.recordComparison(id, -1, a + 1, Agreement.First))
        assertFalse(journal.recordComparison(id, -1, b, Agreement.First))
        assertFalse(journal.recordComparison(id, -1, a, Agreement.Failed))
        assertEquals(initial, ledger(id))

        // Two workers may receive the same answer after a page change.
        val results = List(2) { async(Dispatchers.IO) { journal.recordComparison(id, -1, a, Agreement.First) } }
        assertEquals(1, results.awaitAll().count { it })
        reopen()
        suspend fun checkCounts(step: Int, hits: Int, compared: Int) {
            val row = ledger(id)
            assertEquals(step, row.cursor)
            assertEquals(d, row.lastDecision)
            assertEquals(hits, row.hits)
            assertEquals(compared, row.compared)
        }
        checkCounts(a, 1, 1)
        assertFalse(journal.recordComparison(id, -1, b, Agreement.Other))
        assertFalse(journal.recordComparison(id, a, a, Agreement.Other))
        assertTrue(journal.recordComparison(id, a, b, Agreement.Single))
        checkCounts(b, 1, 1)
        assertTrue(journal.recordComparison(id, b, c, Agreement.Second))
        assertTrue(journal.recordComparison(id, c, d, Agreement.Other))
        assertFalse(journal.recordComparison(id, d, d + 1, Agreement.First))
        checkCounts(d, 1, 3)
    }

    @Test fun inlineAnswersNeverJumpOverAnEarlierGap() = runBlocking {
        val id = journal.start(42)
        suspend fun play(answer: Agreement): PlayerLedger {
            advance(id, decisions = 1, agreement = answer)
            return ledger(id)
        }
        val first = play(Agreement.First)
        assertTrue(first.cursor >= 0)
        assertEquals(first.lastDecision, first.cursor)
        assertEquals(1, first.hits)
        assertEquals(1, first.compared)
        assertFalse(journal.recordComparison(id, -1, first.cursor, Agreement.First))

        val gap = play(Agreement.Failed)
        val later = play(Agreement.First)
        assertTrue(first.cursor < gap.lastDecision && gap.lastDecision < later.lastDecision)
        assertEquals(first.copy(lastDecision = gap.lastDecision), gap)
        assertEquals(first.copy(lastDecision = later.lastDecision), later)
        assertFalse(journal.recordComparison(id, first.cursor, later.lastDecision, Agreement.First))
        assertTrue(journal.recordComparison(id, first.cursor, gap.lastDecision, Agreement.Second))
        assertTrue(journal.recordComparison(id, gap.lastDecision, later.lastDecision, Agreement.First))

        val forced = play(Agreement.Single)
        assertTrue(forced.cursor > later.lastDecision)
        assertEquals(forced.lastDecision, forced.cursor)
        assertEquals(2, forced.hits)
        assertEquals(3, forced.compared)
        val miss = play(Agreement.Other)
        assertTrue(miss.cursor > forced.cursor)
        assertEquals(miss.lastDecision, miss.cursor)
        assertEquals(2, miss.hits)
        assertEquals(4, miss.compared)
    }

    @Test fun missingLedgerRepairsOnceAndOldPolicyRestartsAtFirstDecision() = runBlocking {
        val id = journal.start(42)
        advance(id, decisions = 2, snapshots = false)
        val stale = checkNotNull(journal.countedGame(id))
        assertNull(stale.ledger)
        val save = advance(id, decisions = 1, snapshots = false)
        val current = checkNotNull(journal.countedGame(id))
        val (facts, through) = recoverMatchFacts(save)
        assertEquals(0, through)
        assertFalse(journal.seedLedger(stale.game, facts, through, null))
        assertFalse(journal.seedLedger(current.game, facts, through, StatisticsMatch(2, 4)))
        assertFalse(journal.seedLedger(current.game, facts, through, StatisticsMatch(2, 2, failed = 1)))
        assertTrue(journal.seedLedger(current.game, facts, through, StatisticsMatch(2, 3)))
        assertFalse(journal.seedLedger(current.game, facts, through, null))
        val restored = ledger(id)
        val steps = journal.decisions(id).map { it.step }
        assertEquals(steps.last(), restored.lastDecision)
        assertEquals(steps.last(), restored.cursor)
        assertEquals(2, restored.hits)
        assertEquals(3, restored.compared)
        reopen { db ->
            db.execSQL("UPDATE player_ledger SET revision = 'previous' WHERE gameId = ?", arrayOf<Any>(id))
        }
        advance(id, decisions = 1, agreement = Agreement.First)
        val old = ledger(id)
        assertTrue(old.lastDecision > restored.lastDecision)
        assertEquals(restored.copy(revision = "previous", lastDecision = old.lastDecision), old)
        assertFalse(journal.recordComparison(id, -1, steps[1], Agreement.First))
        assertTrue(journal.recordComparison(id, -1, steps.first(), Agreement.Other))
        val reset = ledger(id)
        assertEquals(POLICY_REVISION, reset.revision)
        assertEquals(steps.first(), reset.cursor)
        assertEquals(0, reset.hits)
        assertEquals(1, reset.compared)
        assertEquals(restored.facts, reset.facts)
        assertEquals(old.lastDecision, reset.lastDecision)

        // An old journal can be resumed mid-hand, long after a settlement.
        advance(id, stopAtSettlement = true, snapshots = false)
        val nextHand = advance(id, decisions = 1, snapshots = false)
        val missing = checkNotNull(journal.countedGame(id))
        assertNull(missing.ledger)
        val (totals, end) = recoverMatchFacts(nextHand)
        assertEquals(1, totals.hands)
        assertTrue(end in 1 until nextHand.history.size)
        assertTrue(nextHand.history[end].isEmpty())
        assertTrue(journal.seedLedger(missing.game, totals, end, null))
        val last = checkNotNull(journal.lastDecision(id)).step
        assertEquals(PlayerLedger(id, totals, through = end, lastDecision = last), ledger(id))
        assertEquals(steps.first(), checkNotNull(journal.nextDecision(id, -1)).step)
    }

    @Test fun ledgerWriteFailurePreservesTheMoveButBatchFailureRollsBack() = runBlocking {
        val id = journal.start(42)
        reopen { db ->
            db.execSQL("""CREATE TRIGGER reject_ledger BEFORE UPDATE ON player_ledger
                BEGIN SELECT RAISE(ABORT, 'test ledger failure'); END""")
        }
        val saved = advance(id, decisions = 1, agreement = Agreement.First)
        val choice = journal.decisions(id).single()
        assertEquals(saved.history.size - 1, choice.step)
        assertEquals(choice.selected, saved.history.last()[0])
        assertNull(checkNotNull(journal.countedGame(id)).ledger)
        reopen { db -> db.execSQL("DROP TRIGGER reject_ledger") }
        assertEquals(saved, journal.load(id))

        val other = journal.start(42)
        val opening = checkNotNull(journal.load(other))
        val empty = ledger(other)
        reopen { db ->
            db.execSQL("""CREATE TRIGGER reject_move BEFORE INSERT ON batches
                BEGIN SELECT RAISE(ABORT, 'test batch failure'); END""")
        }
        val failed = runCatching { advance(other, decisions = 1, agreement = Agreement.First) }
        val error = checkNotNull(failed.exceptionOrNull())
        assertTrue(error.toString(), generateSequence(error) { it.cause }
            .any { it.message?.contains("test batch failure") == true })
        reopen { db -> db.execSQL("DROP TRIGGER reject_move") }
        assertEquals(opening, journal.load(other))
        assertEquals(empty, ledger(other))
        assertTrue(journal.decisions(other).isEmpty())
        assertEquals(saved.history, advance(other, decisions = 1, agreement = Agreement.First).history)
        assertEquals(1, ledger(other).hits)
    }

    private fun assertOnlyStoredLedger(id: Long) {
        reopen { db ->
            db.rawQuery("SELECT gameId FROM player_ledger", null).use { rows ->
                assertEquals(1, rows.count)
                assertTrue(rows.moveToFirst())
                assertEquals(id, rows.getLong(0))
            }
        }
    }

    @Test fun onlyOriginalsKeepLedgersAndPublishLateComparisons() = runBlocking {
        val id = journal.start(42)
        val finishedSave = advance(id, takeCalls = true)
        val original = checkNotNull(journal.countedGame(id))
        val before = checkNotNull(original.ledger)
        assertTrue(before.facts.open > 0)
        assertEquals(replayMatchFacts(finishedSave), before.facts)
        val start = checkNotNull(journal.nextDecision(id, -1)).step
        val ready = CompletableDeferred<Unit>()
        val updated = async {
            withTimeout(10_000) {
                journal.countedGames().first { games ->
                    val row = games.single().ledger
                    if (row?.cursor == -1) ready.complete(Unit)
                    row?.cursor == start
                }.single()
            }
        }
        withTimeout(10_000) { ready.await() }
        assertTrue(journal.recordComparison(id, -1, start, Agreement.First))
        val result = checkNotNull(updated.await().ledger)
        assertEquals(1, result.hits)
        assertEquals(1, result.compared)
        assertEquals(before.facts, result.facts)

        // The fork has a long copied prefix and reaches a real final score.
        // It must never inherit, modify or duplicate the parent's ledger.
        val child = journal.fork(id, before.lastDecision)
        assertNull(journal.countedGame(child.id))
        assertTrue(advance(child.id, agreement = Agreement.First, takeCalls = true).done)
        assertNull(journal.countedGame(child.id))
        assertNull(journal.nextDecision(child.id, -1))
        assertFalse(journal.recordComparison(child.id, -1, start, Agreement.First))
        assertEquals(result, ledger(id))
        assertEquals(finishedSave, journal.load(id))
        journal.ensureExample()
        assertNull(journal.countedGame(EXAMPLE_ID))
        assertNull(journal.nextDecision(EXAMPLE_ID, -1))

        val assisted = journal.start(42)
        advance(assisted, decisions = 2)
        val active = checkNotNull(journal.countedGame(assisted))
        val first = checkNotNull(journal.nextDecision(assisted, -1)).step
        val pending = checkNotNull(journal.nextDecision(assisted, first)).step
        assertTrue(journal.recordComparison(assisted, -1, first, Agreement.First))
        journal.markAssisted(assisted)
        journal.markAssisted(assisted)
        assertNull(journal.countedGame(assisted))
        assertNull(journal.nextDecision(assisted, -1))
        assertFalse(journal.recordComparison(assisted, first, pending, Agreement.First))
        assertFalse(journal.seedLedger(active.game, checkNotNull(active.ledger).facts, 0, null))
        assertOnlyStoredLedger(id)
        journal.activate(assisted)
        assertTrue(checkNotNull(journal.latest()).assisted)
        assertTrue(advance(assisted, agreement = Agreement.First).done)
        assertOnlyStoredLedger(id)
        assertNull(journal.countedGame(assisted))
        assertFalse(journal.recordComparison(assisted, first, pending, Agreement.First))
        assertEquals(listOf(id), finished().map { it.game.id })
        assertTrue(journal.archive().any { it.id == assisted && it.done })
    }
}
