package dev.riichi.table

import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Drive the real mailbox and JNI tables without an Activity advancing the next turn. */
@RunWith(AndroidJUnit4::class)
class BranchPlayTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private val name = "branch-play-${UUID.randomUUID()}.db"

    private fun fixture(block: suspend (Journal) -> Unit) {
        check(BuildConfig.DEBUG && app.packageName == "dev.riichi.table.qa" && Game.fixtureDb == null)
        Game.fixtureDb = name
        try {
            val journal = Journal(app, name)
            try {
                runBlocking { withTimeout(150_000) { block(journal) } }
            } finally {
                journal.close()
            }
        } finally {
            Game.fixtureDb = null
            app.deleteDatabase(name)
        }
    }

    private suspend fun <T> withGame(cacheReview: Boolean = false, block: suspend Game.() -> T): T {
        val store = ViewModelStore()
        val game = withContext(Dispatchers.Main) {
            val factory = viewModelFactory {
                initializer { Game(app, SavedStateHandle(mapOf("cacheReview" to cacheReview))) }
            }
            ViewModelProvider(store, factory)[Game::class.java]
        }
        val lifetime = game.viewModelScope.coroutineContext.job
        try {
            return game.block()
        } finally {
            // Let the command loop close Room, Miai and its native tables before reopening.
            withContext(NonCancellable) {
                withTimeout(15_000) {
                    withContext(Dispatchers.Main) { store.clear() }
                    lifetime.join()
                }
            }
        }
    }

    private suspend fun Game.await(label: String, ready: (PlayState) -> Boolean): PlayState =
        withTimeoutOrNull(40_000) {
            state.first {
                check(it.error == null) { "$label failed at ${it.id}/${it.step}: ${it.error}" }
                !it.working && ready(it)
            }
        } ?: with(state.value) {
            error("Timeout waiting for $label at $id/$step, replay=${replay?.frame?.step}, " +
                "review=${review?.current?.step}, notice=$notice")
        }

    // A fixture-only preference change follows rejected commands in the same mailbox.
    // Reading state immediately after sending them could otherwise give a false pass.
    private suspend fun Game.drain(): PlayState {
        val enabled = !state.value.feedback
        feedback(enabled)
        return await("command queue") { it.feedback == enabled }
    }

    private val PlayState.table get() = checkNotNull(board)

    private fun PlayState.discards(): List<Int> {
        val legal = table.actions()
        return (0 until legal.length()).filter { legal.getJSONObject(it).getString("type") == "dahai" }
            .distinctBy { legal.getJSONObject(it).getString("pai") }
    }

    private suspend fun Game.move(turn: PlayState, choice: Int?): PlayState {
        if (choice != null) play(turn.table, choice)
        else runTurn(turn.table, 0L, turn.auto)
        return await("move ${turn.step}") { it.step == turn.step + 1 }
    }

    private suspend fun Game.nextDiscard(): PlayState {
        var turn = await("live table") { it.board != null }
        repeat(32) {
            val board = turn.table
            check(!board.settled())
            if (turn.discards().size > 1) return turn
            val pass = if (!board.needsPlayer()) null else {
                (0 until board.actions().length()).first { board.actions().getJSONObject(it).getString("type") == "none" }
            }
            turn = move(turn, pass)
        }
        error("No discard on the seed 42 table")
    }

    private suspend fun Game.toggle(turn: PlayState): PlayState {
        mark(turn.table)
        return await("bookmark ${turn.step}") { it.marked != turn.marked }
    }

    private data class Line(
        val start: PlayState, val opponent: PlayState, val pivot: PlayState, val end: PlayState,
        val save: Save, val decisions: List<Decision>,
    )

    private suspend fun Game.original(journal: Journal): Line {
        val start = toggle(nextDiscard())
        val opponent = move(start, start.discards().first())
        val pivot = toggle(nextDiscard())
        move(pivot, pivot.discards().first())
        val later = nextDiscard()
        val end = move(later, later.discards().first())
        assertEquals(0, start.step)
        assertFalse(opponent.table.needsPlayer())
        return Line(start, opponent, pivot, end, checkNotNull(journal.latest()), journal.decisions(end.id))
    }

    private suspend fun Game.frame(expected: PlayState) {
        replaySeek(expected.step)
        val ui = await("frame ${expected.step}") { it.replay?.frame?.step == expected.step }
        val visible = checkNotNull(ui.visible)
        assertEquals(expected.table.toString(), visible.toString())
        assertFalse(visible.has("fallback"))
        for (seat in 1..3) {
            assertEquals(0, visible.eventsFor(seat).length())
            assertEquals(0, visible.actions(seat).length())
        }
    }

    private suspend fun Game.playback(): ReplayState {
        replayPlay(true)
        return checkNotNull(await("playback") { it.replay?.playing == true }.replay)
    }

    private suspend fun Game.checkClock(line: Line) {
        frame(line.end)
        val start = playback()
        assertEquals(0, start.frame.step)
        replaySpeed(2f)
        replayTick(start) // The old speed's timer has expired.
        val faster = checkNotNull(drain().replay)
        assertTrue(faster.speed == 2f)
        assertEquals(0, faster.frame.step)
        replayPlay(false)
        replayPlay(true)
        replayTick(faster)
        val resumed = checkNotNull(drain().replay)
        assertTrue(resumed.playing)
        assertEquals(0, resumed.frame.step)
        replayTick(resumed)
        replayTick(resumed)
        val next = checkNotNull(drain().replay)
        assertEquals(line.opponent.step, next.frame.step)
        assertTrue(next.continuous)
        replayPlay(false)
        replayTick(next)
        val paused = checkNotNull(drain().replay)
        assertFalse(paused.playing)
        assertEquals(next.frame.step, paused.frame.step)
        replaySeek(line.end.step - 1)
        replayTick(playback())
        val last = checkNotNull(drain().replay)
        assertEquals(line.end.step, last.frame.step)
        assertFalse(last.playing)
    }

    private fun sameGame(expected: PlayState, actual: PlayState) {
        assertEquals(expected.id, actual.id)
        assertEquals(expected.step, actual.step)
        assertEquals(expected.marked, actual.marked)
        assertEquals(expected.lastChoice, actual.lastChoice)
        assertEquals(expected.hasDecisions, actual.hasDecisions)
        assertEquals(expected.parentId, actual.parentId)
        assertEquals(expected.parentDone, actual.parentDone)
        assertEquals(expected.forkStep, actual.forkStep)
        assertEquals(expected.table.toString(), actual.table.toString())
    }

    private fun sameDecisions(expected: List<Decision>, actual: List<Decision>) {
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (before, after) ->
            assertEquals(before.step, after.step)
            assertEquals(before.selected, after.selected)
            assertEquals(before.marked, after.marked)
            assertEquals(before.board.toString(), after.board.toString())
        }
    }

    @Test
    fun cachedAdviceSurvivesReopeningWithoutRevealingBlindAnswers() = fixture { journal ->
        val file = File(app.cacheDir, "reviews-$name")
        val d = MatchRules().use { makeReviewSample(it, journal) }
        val source = checkNotNull(journal.latest())
        val runner = InstrumentationRegistry.getInstrumentation()
        fun report(s: String) = runner.sendStatus(2, Bundle().apply { putString("stream", "\n$s\n") })
        try {
            suspend fun Game.request(id: Long, hits: Int): Advice {
                await("reopened table") { it.board != null }
                reviewAt(id, d.step)
                val positioned = await("review at sampled decision") {
                    it.atDecision && it.replay?.frame?.step == d.step && it.review?.current?.step == d.step
                }
                assertFalse(positioned.reviewHints)
                val r = checkNotNull(positioned.review)
                assertFalse(r.hintsVisible)
                assertNull(r.advice)
                val before = SystemClock.elapsedRealtime()
                reviewHints(true)
                val result = checkNotNull(await("policy") {
                    it.reviewHints && it.review?.hintsVisible == true && it.review?.advice != null
                }.review?.advice)
                val elapsed = SystemClock.elapsedRealtime() - before
                assertNull(result.error)
                assertTrue(result.candidates.isNotEmpty())
                assertEquals(hits, fixtureCacheHits)
                report("step=${d.step} events=${d.board.eventsFor(0).length()} hits=$hits hintMs=$elapsed")
                return result
            }
            val advice = withGame(cacheReview = true) { request(source.id, 0) }
            assertTrue(file.isDirectory)
            withGame(cacheReview = true) {
                assertEquals(advice, request(source.id, 1))
                val board = checkNotNull(state.value.review).current.board
                reviewHints(false)
                await("answer hidden") { !it.reviewHints && it.atDecision && it.review?.hintsVisible == false }
                warmReview(board)
                assertNull(drain().review?.advice)
                openReport(board)
                await("report opened") { it.review?.report != null }
                runReport(board)
                val done = checkNotNull(await("report completed") {
                    val r = it.review?.report
                    r != null && !r.running && r.answers.size == r.end - r.start + 1
                }.review?.report)
                assertTrue(done.answers.values.all { it.error == null })
            }
            withGame(cacheReview = true) {
                await("report restart") { it.board != null }
                reviewAt(source.id, d.step)
                val board = checkNotNull(await("reopened blind") { it.review != null }.review).current.board
                openReport(board)
                await("clean report") { it.review?.report != null }
                val before = SystemClock.elapsedRealtime()
                runReport(board)
                val review = checkNotNull(await("fast report") {
                    val r = it.review?.report
                    r != null && !r.running && r.answers.size == r.end - r.start + 1
                }.review)
                val elapsed = SystemClock.elapsedRealtime() - before
                assertEquals(checkNotNull(review.report).answers.size, fixtureCacheHits)
                assertFalse(review.hintsVisible)
                assertNull(review.advice)
                report("reportHits=$fixtureCacheHits reopenedReportMs=$elapsed")
            }
            assertEquals(source, journal.latest())
        } finally {
            if (file.exists()) file.deleteRecursively()
        }
    }

    @Test
    fun oldReplayAndBlindReviewLeaveLiveTableAlone() = fixture { journal ->
        withGame {
            val line = original(journal)
            val id = line.start.id
            restore(fresh = true)
            val active = toggle(await("another game") { it.id != id && it.board != null })
            val activeSave = checkNotNull(journal.latest())
            library()
            await("history") { it.library != null }
            replay(id)
            val tape = checkNotNull(await("old replay") { it.replay?.game == id }.replay)
            assertEquals(line.save.history.size, tape.total)
            sameDecisions(line.decisions, tape.decisions)
            checkClock(line)
            frame(line.opponent)
            assertFalse(state.value.atDecision)
            takeOver(id, line.opponent.step)
            takeOver(id, line.pivot.step)
            play(active.table, active.discards().first())
            mark(active.table)
            val paused = drain()
            sameGame(active, paused)
            assertEquals(line.opponent.step, paused.replay?.frame?.step)
            frame(line.pivot)
            val positioned = state.value
            assertTrue(positioned.atDecision)
            val r = checkNotNull(positioned.review)
            assertEquals(id, r.game)
            assertTrue(r.index != line.pivot.step)
            assertEquals(line.pivot.step, r.current.step)
            assertEquals(line.pivot.discards().first(), r.current.selected)
            assertFalse(r.hintsVisible)
            assertNull(r.advice)
            warmReview(r.current.board)
            assertNull(drain().review?.advice)
            reviewHints(true)
            val answer = checkNotNull(await("Miai policy") { it.review?.advice != null }.review)
            assertTrue(answer.hintsVisible)
            assertTrue(checkNotNull(answer.advice).candidates.isNotEmpty())
            reviewHints(false)
            val blind = await("switch off hints") { it.review?.current?.step == line.pivot.step && it.review?.hintsVisible == false }
            assertNull(blind.review?.advice)
            // Hints can be left on across the intervening opponents' steps,
            // which must never show a stale answer for another decision.
            reviewHints(true)
            await("saved advice") { it.reviewHints && it.review?.advice == answer.advice }
            frame(line.opponent)
            assertTrue(state.value.reviewHints)
            assertFalse(state.value.atDecision)
            assertNull(state.value.review?.advice)
            assertFalse(checkNotNull(state.value.review).hintsVisible)
            reviewAt(id, line.pivot.step)
            val old = checkNotNull(await("return to review") {
                it.replay?.frame?.step == line.pivot.step && it.atDecision && it.review?.advice == answer.advice
            }.review)
            reviewHints(false)
            seek(0)
            await("opening review") { !it.reviewHints && it.review?.index == 0 && it.replay?.frame?.step == 0 }
            warmReview(old.current.board)
            takeOver(id, line.pivot.step)
            val opening = checkNotNull(drain().review)
            assertEquals(0, opening.current.step)
            assertFalse(opening.hintsVisible)
            assertNull(opening.advice)
            backToGame()
            sameGame(active, await("return to live game") { !it.viewing })
            assertEquals(activeSave, journal.latest())
            assertEquals(line.save, journal.load(id))
            sameDecisions(line.decisions, journal.decisions(id))

            // The live native cursor must still be on the opening hand as well.
            val advanced = move(active, active.discards().first())
            assertEquals(line.opponent.table.toString(), advanced.table.toString())
            val advancedSave = checkNotNull(journal.latest())

            replay(id)
            await("reopen replay") { it.replay?.game == id }
            frame(line.start)
            takeOver(active.id, 0)
            assertEquals(id, drain().replay?.game)
            takeOver(id, 0)
            takeOver(id, 0)
            play(active.table, active.discards().first())
            await("opening branch") { it.parentId == id }
            val child = drain()
            assertEquals(0, child.step)
            assertEquals(0, child.forkStep)
            assertEquals(BRANCH_CREATED, child.notice)
            assertTrue(child.marked)
            assertFalse(child.hasDecisions)
            assertEquals(line.start.table.toString(), child.table.toString())
            assertEquals(1, journal.recent().count { it.parentId == id })
            assertEquals(advancedSave, journal.load(active.id))
        }
    }

    @Test
    fun returningToFinishedParentKeepsTheBranchActiveAcrossRestarts() = fixture { journal ->
        // Use a regular, positive id. The built-in teaching game has always
        // been read-only and would miss an accidental activate() here.
        val parent = journal.start(42)
        MatchRules().use { rules ->
            var board = rules.open(42)
            var step = 0
            while (!board.getBoolean("done")) {
                check(step < 3000)
                val moves = if (board.settled()) emptyList()
                    else List(4) { board.getJSONArray("fallback").getInt(it) }
                val selected = if (!board.settled() && board.needsPlayer()) moves.first() else -1
                val next = rules.advance(moves)
                journal.commit(parent, step++, moves, board, selected, false, next.getBoolean("done"), next)
                board = next
            }
        }
        val archive = checkNotNull(journal.load(parent))
        assertTrue(archive.done)
        val point = journal.decisions(parent)[4]
        val branch = withGame {
            await("finished source") { it.id == parent && it.table.settled() }
            replayAt(parent, point.step)
            await("archived choice") { it.replay?.frame?.step == point.step }
            takeOver(parent, point.step)
            val child = await("practice branch") { it.parentId == parent && !it.viewing }
            assertTrue(child.parentDone)
            assertEquals("看原局回放", child.parentAction)
            val after = move(child, child.discards().first { it != point.selected })
            val saved = checkNotNull(journal.latest())
            resumeGame(parent)
            val replay = checkNotNull(await("parent at fork") { it.replay?.game == parent }.replay)
            assertEquals(point.step, replay.frame.step)
            assertFalse(replay.details)
            assertEquals(after.id, state.value.id)
            assertEquals(saved, journal.latest())
            backToGame()
            sameGame(after, await("back to branch") { !it.viewing })
            library()
            await("archive list") { it.library != null }
            resumeGame(parent)
            val result = checkNotNull(await("read-only result") { it.replay?.details == true }.replay)
            assertEquals(archive.history.size, result.frame.step)
            assertEquals(saved, journal.latest())
            after
        }
        withGame {
            sameGame(branch, await("reopen active branch") { it.board != null })
            assertEquals(archive, journal.load(parent))
        }
    }

    @Test
    fun takeOverBeforeDiscardAndRestoreEachGameIndependently() = fixture { journal ->
        val (line, child) = withGame {
            val source = original(journal)
            val pivot = source.pivot
            library()
            await("history") { it.library != null }
            reviewAt(pivot.id, pivot.step)
            await("selected decision") { it.review?.current?.step == pivot.step }
            takeOver(pivot.id, pivot.step)
            // A second command dispatched before the first screen is gone
            // must not reopen the source after the branch becomes active.
            replayAt(pivot.id, pivot.step)
            val branch = await("new branch") { it.parentId == pivot.id }
            assertFalse(branch.parentDone)
            assertEquals("恢复原局", branch.parentAction)
            assertFalse(drain().viewing)
            assertTrue(branch.id != pivot.id)
            assertFalse(branch.viewing || branch.auto)
            assertEquals(pivot.step, branch.forkStep)
            assertEquals(pivot.step, branch.step)
            assertEquals(pivot.table.toString(), branch.table.toString())
            assertTrue(branch.marked)
            source to branch
        }

        val id = line.start.id
        val parent = line.save
        assertEquals(parent, journal.load(id))
        val prefix = parent.history.take(line.pivot.step)
        assertEquals(42L, parent.seed)
        assertEquals(Save(child.id, parent.seed, prefix, false, true, id, line.pivot.step), journal.latest())
        val recorded = line.decisions
        val earlier = recorded.filter { it.step < line.pivot.step }
        assertTrue(recorded.any { it.step > line.pivot.step })
        sameDecisions(earlier, journal.decisions(child.id))

        withGame {
            val resumed = await("pending branch") { it.board != null }
            sameGame(child, resumed)
            val other = resumed.discards().last()
            val after = move(toggle(resumed), other)
            val changed = checkNotNull(journal.lastDecision(child.id))
            assertEquals(line.pivot.step, changed.step)
            assertEquals(other, changed.selected)
            assertFalse(changed.marked)
            assertTrue(other != parent.history[changed.step].first())
            val event = after.table.eventsFor(0).getJSONObject(resumed.table.eventsFor(0).length())
            assertEquals("dahai", event.getString("type"))
            assertEquals(resumed.table.actions().getJSONObject(other).getString("pai"), event.getString("pai"))
            val saved = checkNotNull(journal.latest())
            assertEquals(prefix, saved.history.dropLast(1))
            library()
            val rows = checkNotNull(await("both games") { it.library != null }.library)
            assertEquals(2, rows.size)
            assertEquals(2, rows.single { it.id == id }.marks)
            assertEquals(1, rows.single { it.id == child.id }.marks)

            resumeGame(id)
            sameGame(line.end, await("original") { it.id == id })
            resumeGame(child.id)
            sameGame(after, await("changed branch") { it.id == child.id })
            assertEquals(saved, journal.latest())
            resumeGame(id)
            sameGame(line.end, await("original again") { it.id == id })
        }
        withGame {
            // The explicitly resumed original outranks the newer branch on cold start.
            sameGame(line.end, await("last active game") { it.board != null })
            assertEquals(parent, journal.latest())
            sameDecisions(recorded, journal.decisions(id))
        }
    }
}
