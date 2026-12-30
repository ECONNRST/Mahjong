package dev.riichi.table

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuestJournalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "guest-${UUID.randomUUID()}.db"
    private val seed = 42L
    private val guest = 2
    private val humans = 0b0101

    @After fun cleanUp() { context.deleteDatabase(name) }

    private suspend fun <T> read(block: suspend (Journal) -> T): T {
        val db = Journal(context, name)
        try { return block(db) } finally { db.close() }
    }

    @Test fun verifyGuestTapeBeforeWritingThenReplayForkAndCountFromThatSeat() = runBlocking {
        val history = mutableListOf<List<Int>>()
        val choices = linkedMapOf<Int, Int>()
        val finalScores = MatchRules().use { host ->
            var board = host.open(seed)
            while (!board.getBoolean("done")) {
                check(history.size < 3000)
                val batch = if (board.settled()) emptyList() else {
                    List(4) { board.getJSONArray("fallback").getInt(it) }
                }
                if (!board.settled() && host.viewFor(guest).needsPlayer()) {
                    choices[history.size] = batch[guest]
                }
                history += batch
                board = host.advance(batch)
            }
            val scores = board.getJSONObject("result").getJSONArray("scores")
            List(4) { scores.getInt((it + guest) % 4) }
        }
        val step = choices.keys.first()
        val local = read { db ->
            db.bookmark(db.start(17), 0, true)
            checkNotNull(db.latest())
        }
        val id = read { db ->
            suspend fun save(moves: Map<Int, Int>, batches: List<List<Int>> = history) =
                db.saveGuest(seed, batches, false, guest, true, false, setOf(step), moves, humans)
            val fake = choices + (step to choices.getValue(step) + 1)
            assertTrue(runCatching { save(fake) }.isFailure)
            assertTrue(runCatching { save(choices, history.take(step + 1)) }.isFailure)
            assertEquals(local.id, db.archive().single().id)
            save(choices)
        }
        read { db ->
            assertEquals(local, db.latest())
            val entry = db.archive().first()
            assertEquals(id, entry.id)
            assertEquals(guest, entry.originSeat)
            assertEquals(humans, entry.humanSeats)
            assertEquals(finalScores, entry.scores)
            val saved = checkNotNull(db.load(id))
            assertTrue(saved.done && saved.simple)
            assertEquals(guest, saved.originSeat)
            assertEquals(humans, saved.humanSeats)
            assertEquals(history.map { it.drop(guest) + it.take(guest) }, saved.history)
            val decisions = db.decisions(id)
            assertEquals(choices, decisions.associate { it.step to it.selected })
            val first = decisions.first()
            assertTrue(first.marked)
            ReplayTape(saved).use { tape ->
                val end = tape.frame(history.size).board
                assertTrue(end.getBoolean("done"))
                assertEquals(humans, end.getInt("humanSeats"))
                val frame = tape.frame(step).board
                assertEquals(guest, frame.getInt("originSeat"))
                assertEquals(first.board.getJSONArray("hand").toString(), frame.getJSONArray("hand").toString())
                assertEquals(first.board.actions().toString(), frame.actions().toString())
                for (seat in 1..3) {
                    assertEquals(0, frame.eventsFor(seat).length())
                    assertEquals(0, first.board.actions(seat).length())
                }
            }
            val ledger = checkNotNull(db.countedGame(id)?.ledger)
            assertEquals(replayMatchFacts(saved), ledger.facts)
            assertEquals(choices.keys.last(), ledger.lastDecision)
            val assisted = db.saveGuest(seed, history, false, guest, true, true, emptySet(), choices, humans)
            assertNull(db.countedGame(assisted))
            assertEquals(local, db.latest())
            val branch = db.fork(id, step)
            assertEquals(guest, branch.originSeat)
            assertEquals(0, branch.humanSeats)
            assertTrue(branch.marked)
            assertEquals(branch, db.latest())
            assertEquals(saved, db.load(id))
            MatchRules().use { rules ->
                val board = rules.open(seed, branch.history, false, branch.originSeat)
                val batch = saved.history[step]
                val after = rules.advance(batch)
                db.commit(branch.id, step, batch, board, batch[0], true, after.getBoolean("done"), after)
                assertEquals(first.selected, db.compareFork(branch.id).branch.selected)
            }
        }
    }
}
