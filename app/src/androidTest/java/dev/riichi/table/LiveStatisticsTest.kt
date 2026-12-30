package dev.riichi.table

import android.os.SystemClock
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Drive the manual action mailbox through all of seed 42. The simple
 * opponents give us a known command tape and an independent Miai oracle. */
@RunWith(AndroidJUnit4::class)
class LiveStatisticsTest {
    private val table = FixtureTable()
    @get:Rule val rules = table.rules

    @Test fun countsBeforeOpeningRecords() = table.test {
        game.sound(false)
        val first = ui.id
        game.restore(simple = true, fresh = true)
        await("unassisted fixture") { ui.id != first && ui.simple && !ui.working }
        val id = ui.id
        val tape = journal { db ->
            db.ensureExample()
            checkNotNull(db.load(EXAMPLE_ID))
        }
        val elapsed = mutableListOf<Long>()
        var choices = 0
        var hands = 0
        var previous = -1
        var readyAtSettlement = 0
        while (true) {
            await("next manual turn or settlement") {
                !ui.working && ui.step > previous && ui.board?.let { it.settled() || it.needsPlayer() } == true
            }
            check(!ui.assisted && !ui.auto && ui.liveHint == null && ui.library == null)
            val board = checkNotNull(ui.board)
            val step = ui.step
            previous = step
            if (board.settled()) {
                hands++
                val ledger = journal { db -> checkNotNull(db.countedGame(id)?.ledger) }
                assertEquals(hands, ledger.hands)
                assertEquals(step, ledger.through)
                if (ledger.cursor == ledger.lastDecision) readyAtSettlement++
                report("live hand=$hands step=$step compared=${ledger.compared} " +
                    "hits=${ledger.hits} cursor=${ledger.cursor}/${ledger.lastDecision}")
                if (board.getBoolean("done")) break
                assertTrue(tape.history[step].isEmpty())
                hold(320)
                game.next(board)
            } else {
                // Mix very early taps with enough thinking time to finish
                // the current prediction. No hint or automated input path.
                if (++choices % 4 != 0) hold(440)
                val start = SystemClock.uptimeMillis()
                game.play(board, tape.history[step].first())
                await("manual choice $step") { ui.step > step && !ui.working }
                elapsed.add(SystemClock.uptimeMillis() - start)
            }
        }
        val settled = SystemClock.uptimeMillis()
        assertEquals(tape.history.size, ui.step)
        assertTrue(readyAtSettlement > 0)
        var tail = -1L
        await("last decision persisted before visiting the library", 30_000) {
            val ledger = journal { db -> checkNotNull(db.countedGame(id)?.ledger) }
            (ledger.cursor == ledger.lastDecision).also { if (it) tail = SystemClock.uptimeMillis() - settled }
        }
        val ledger = journal { db ->
            val row = checkNotNull(db.countedGame(id)?.ledger)
            assertEquals(tape.history, db.load(id)?.history)
            assertEquals(replayMatchFacts(tape), row.facts)
            assertEquals(57, row.compared)
            assertEquals(35, row.hits)
            assertEquals(hands, row.hands)
            row
        }
        val sorted = elapsed.sorted()
        report("manual seed=42 hands=$hands choices=$choices caughtUp=$readyAtSettlement " +
            "p50=${sorted[(sorted.size - 1) / 2]}ms p95=${sorted[(sorted.size * 95 - 1) / 100]}ms " +
            "settlementCheck=${tail}ms match=${ledger.hits}/${ledger.compared}")
        game.library()
        await("summary already available in records") {
            val view = game.statistics.value
            shown("library-stats") && !view.loading && view.analyzed == 1
        }
        val warm = game.statistics.value
        assertEquals(1, warm.games)
        assertEquals(35, warm.hits)
        assertEquals(57, warm.compared)
        assertFalse(warm.loading)
        repeat(3) { pass ->
            val start = SystemClock.uptimeMillis()
            node("library-stats").performTouchInput { click() }
            await("nonempty chart on entry") { shown("stats-match") && shown("stats-rank") }
            val ms = SystemClock.uptimeMillis() - start
            node("stats-average-match").assertTextEquals("61.4%")
            node("stats-progress").assertDoesNotExist()
            node("stats-notice").assertDoesNotExist()
            assertEquals(warm, game.statistics.value)
            report("stats chart pass=${pass + 1} tapToBothVisible=${ms}ms")
            if (pass == 0) {
                shot("stats-precomputed", "stats-rank", "stats-match")
                tap("stats-all")
                await("cumulative ledger") { shown("stats-lifetime-match") }
                node("stats-lifetime-match").assertTextEquals("61.4%")
                node("stats-total").assertTextEquals("1 场 · $hands 小局")
            }
            tap("library-stats-close")
            await("back to records") { shown("library-stats") }
        }
        journal { db ->
            assertEquals(ledger, db.countedGame(id)?.ledger)
            assertEquals(warm, statisticsSnapshot(db.countedGames().first()))
        }
    }
}
