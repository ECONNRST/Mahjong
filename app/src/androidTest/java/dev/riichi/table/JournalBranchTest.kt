package dev.riichi.table

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JournalBranchTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "journal-branch-${UUID.randomUUID()}.db"
    private lateinit var journal: Journal

    private fun open(edit: (SQLiteDatabase.() -> Unit)? = null) {
        if (::journal.isInitialized) journal.close()
        if (edit != null) context.openOrCreateDatabase(name, 0, null).use { it.edit() }
        journal = Journal(context, name)
    }

    @After
    fun cleanUp() {
        if (::journal.isInitialized) journal.close()
        context.deleteDatabase(name)
    }

    // Use real rules for every decision and response window, without loading Miai.
    private suspend fun playMatch(finish: Boolean = false): Save = MatchRules().use { rules ->
        val id = journal.start(42)
        var board = rules.open(42)
        var step = 0
        var choices = 0
        while (!board.getBoolean("done") && (finish || choices < 3)) {
            check(step < 3000)
            val moves = if (board.settled()) emptyList() else List(4) { board.getJSONArray("fallback").getInt(it) }
            val own = board.needsPlayer()
            if (own && board.actions().length() > 1) choices++
            val after = rules.advance(moves)
            journal.commit(id, step++, moves, board, if (own) moves[0] else -1, own, after.getBoolean("done"), after)
            board = after
        }
        checkNotNull(journal.latest())
    }

    private suspend fun chooseAtFork(source: Save, step: Int, choice: Int): Save = MatchRules().use { rules ->
        val board = rules.open(source.seed, source.history.take(step))
        val child = journal.fork(source.id, step, board)
        val moves = source.history[step].toMutableList()
        moves[0] = choice
        val after = rules.advance(moves)
        if (child.marked) journal.bookmark(child.id, step, false)
        journal.commit(child.id, step, moves, board, choice, false, after.getBoolean("done"), after)
        checkNotNull(journal.load(child.id))
    }

    private suspend fun rejectComparison(id: Long, reason: String) {
        val failure = runCatching { journal.compareFork(id) }.exceptionOrNull()
        assertTrue("Expected $reason, got $failure",
            failure is IllegalStateException && reason in failure.message.orEmpty())
    }

    private suspend fun rejectReview(id: Long) {
        val failure = runCatching { journal.decisions(id) }.exceptionOrNull()
        assertTrue("Unexpected review result for $id: $failure",
            failure is IllegalStateException && "无法复盘" in failure.message.orEmpty())
    }

    @Test
    fun reviewRejectsAnotherLegalSelectionButStillReadsLegacySnapshots() = runBlocking {
        open()
        val damaged = playMatch()
        val original = journal.decisions(damaged.id).first()
        val other = (original.selected + 1) % original.board.actions().length()
        assertNotEquals(original.selected, other)
        val legacy = playMatch()
        val active = Save(journal.start(7), 7, emptyList(), false, false)
        open {
            // Leave the real batch intact. The substituted index is in range.
            execSQL("UPDATE batches SET selected = ? WHERE gameId = ? AND step = ?",
                arrayOf<Any>(other, damaged.id, original.step))
            execSQL("UPDATE games SET version = 'obsolete' WHERE id = ${legacy.id}")
            execSQL("UPDATE batches SET choices = 'snapshot-only' WHERE gameId = ${legacy.id}")
        }
        val archive = journal.archive()
        rejectReview(damaged.id)
        val readable = journal.decisions(legacy.id).first()
        assertEquals(original.selected, readable.selected)
        assertEquals(original.board.toString(), readable.board.toString())
        open()
        rejectReview(damaged.id)
        assertEquals(active, journal.latest())
        assertEquals(archive, journal.archive())
    }

    @Test
    fun reviewPreservesRedFivesAndPhysicalCopiesButRejectsInconsistentSlots() = runBlocking {
        open()
        // Find a real opening containing a red tile, two identical held
        // copies, and a draw that can also be cut from the held hand.
        val (seed, board) = MatchRules().use { rules ->
            (1L..512L).firstNotNullOf { seed ->
                val b = rules.open(seed)
                val tiles = b.getJSONArray("hand")
                val held = List(tiles.length() - 1) { tiles.getString(it) }
                if (held.any { it.endsWith('r') } && held.distinct().size < held.size &&
                    tiles.getString(held.size) in held) seed to b else null
            }
        }
        val legal = board.actions()
        val drops = (0 until legal.length()).filter { legal.getJSONObject(it).getString("type") == "dahai" }
        fun face(i: Int) = legal.getJSONObject(i).getString("pai")
        val drawn = drops.single { legal.getJSONObject(it).getBoolean("tsumogiri") }
        val held = drops - drawn
        val same = held.first { face(it) == face(drawn) }
        val twins = held.groupBy(::face).values.first { it.size >= 2 }
        val red = held.first { face(it).endsWith('r') }
        suspend fun save(choice: Int): Long {
            val id = journal.start(seed)
            journal.commit(id, 0, listOf(choice, -1, -1, -1), board, choice, true, false)
            return id
        }
        val valid = (twins + listOf(same, drawn, red)).distinct().map { save(it) to it }
        val wrongRed = save(red)
        val wrongSlot = save(same)
        val wrongMethod = save(drawn)
        open {
            fun alter(id: Long, choice: Int, key: String, value: Any) {
                val view = JSONObject(board.forPlayer().toString())
                view.actions().getJSONObject(choice).put(key, value)
                execSQL("UPDATE batches SET board = ? WHERE gameId = ?", arrayOf<Any>(view.toString(), id))
            }
            alter(wrongRed, red, "pai", face(red).removeSuffix("r"))
            alter(wrongSlot, same, "index", legal.getJSONObject(drawn).getInt("index"))
            alter(wrongMethod, drawn, "tsumogiri", false)
        }
        for ((id, choice) in valid) {
            val recorded = journal.decisions(id).single()
            assertEquals(choice, recorded.selected)
            assertEquals(legal.getJSONObject(choice).toString(),
                recorded.board.actions().getJSONObject(recorded.selected).toString())
        }
        rejectReview(wrongRed)
        rejectReview(wrongSlot)
        rejectReview(wrongMethod)
    }

    @Test
    fun compareForkReadsTheExactMoveFromTheImmediateParentWithoutSwitching() = runBlocking {
        open()
        val source = playMatch()
        val target = journal.decisions(source.id).filter { it.board.actions().length() > 1 }[1]
        val other = (target.selected + 1) % target.board.actions().length()
        val child = chooseAtFork(source, target.step, other)
        val nested = chooseAtFork(child, target.step, target.selected)
        val same = chooseAtFork(child, target.step, other)
        val current = Save(journal.start(7), 7, emptyList(), false, false)
        val archive = journal.archive()
        open()
        val first = journal.compareFork(child.id)
        assertEquals(source.id, first.parentId)
        assertEquals(child.id, first.childId)
        assertFalse(first.parentIsBranch)
        assertEquals(target.step, first.original.step)
        assertEquals(target.step, first.branch.step)
        assertEquals(target.selected, first.original.selected)
        assertEquals(other, first.branch.selected)
        assertTrue(first.original.marked)
        assertFalse(first.branch.marked)
        assertEquals(target.board.toString(), first.original.board.toString())
        assertEquals(target.board.toString(), first.branch.board.toString())

        val second = journal.compareFork(nested.id)
        assertTrue(second.parentIsBranch)
        assertEquals(child.id, second.parentId)
        assertEquals(nested.id, second.childId)
        assertEquals(other, second.original.selected)
        assertEquals(target.selected, second.branch.selected)
        val repeated = journal.compareFork(same.id)
        assertEquals(other, repeated.original.selected)
        assertEquals(other, repeated.branch.selected)
        open()
        assertEquals(current, journal.latest())
        assertEquals(archive, journal.archive())
    }

    @Test
    fun comparisonMasksOtherSeatsAndDoesNotReadLaterSnapshots() = runBlocking {
        open()
        val source = playMatch()
        val child = chooseAtFork(source, 0, 0)
        val opening = journal.decisions(child.id).single().board
        opening.put("wall", "secret")
        opening.getJSONArray("players").getJSONObject(1).put("hand", "secret")
        for (key in listOf("events", "legal")) opening.getJSONArray(key).getJSONArray(1).put("secret")
        open {
            execSQL("UPDATE batches SET board = ? WHERE gameId = ? AND step = 0",
                arrayOf<Any>(opening.toString(), child.id))
            // A bulk read of all decision snapshots would fail here.
            execSQL("UPDATE batches SET board = 'broken' WHERE gameId = ${source.id} AND step > 0 AND selected >= 0")
        }
        val pair = journal.compareFork(child.id)
        for (move in listOf(pair.original, pair.branch)) {
            assertEquals(0, move.step)
            assertFalse(move.board.toString().contains("secret"))
            assertTrue(move.board.isNull("result"))
            for (seat in 1..3) {
                assertEquals(0, move.board.actions(seat).length())
                assertEquals(0, move.board.eventsFor(seat).length())
            }
        }
        assertEquals(child, journal.latest())
    }

    @Test
    fun comparisonRejectsUnplayedAndInconsistentForksWithoutChangingTheActiveGame() = runBlocking {
        open()
        val source = playMatch()
        val decisions = journal.decisions(source.id)
        val untouched = journal.fork(source.id, 0)
        val pending = journal.fork(source.id, decisions[1].step)
        rejectComparison(source.id, "不是分支")
        rejectComparison(untouched.id, "请先")
        rejectComparison(pending.id, "请先")
        assertEquals(pending, journal.latest())

        val obsolete = chooseAtFork(source, 0, 0)
        val shifted = chooseAtFork(source, 0, 0)
        val mismatch = chooseAtFork(source, 0, 0)
        val invalid = chooseAtFork(source, 0, 0)
        val wrongSeat = chooseAtFork(source, 0, 0)
        val swapped = journal.decisions(wrongSeat.id).single().board
        swapped.eventsFor(0).getJSONObject(0).put("id", 1)
        val damaged = chooseAtFork(source, 0, 0)
        val missing = chooseAtFork(source, 0, 0)
        val active = Save(journal.start(7), 7, emptyList(), false, false)
        open {
            execSQL("UPDATE games SET version = 'obsolete' WHERE id = ${obsolete.id}")
            execSQL("UPDATE games SET forkStep = -1 WHERE id = ${shifted.id}")
            execSQL("UPDATE batches SET board = ? WHERE gameId = ?",
                arrayOf<Any>(decisions.first().board.put("left", -1).toString(), mismatch.id))
            execSQL("UPDATE batches SET selected = 999, choices = '[999,-1,-1,-1]' WHERE gameId = ${invalid.id}")
            execSQL("UPDATE batches SET board = ? WHERE gameId = ?", arrayOf<Any>(swapped.toString(), wrongSeat.id))
            execSQL("UPDATE batches SET board = 'broken' WHERE gameId = ${damaged.id}")
            execSQL("DELETE FROM batches WHERE gameId = ${missing.id}")
        }
        val archive = journal.archive()
        rejectComparison(obsolete.id, "版本")
        rejectComparison(shifted.id, "范围")
        rejectComparison(mismatch.id, "牌面不一致")
        rejectComparison(invalid.id, "不符")
        rejectComparison(wrongSeat.id, "视角")
        rejectComparison(damaged.id, "损坏")
        rejectComparison(missing.id, "缺失")
        assertEquals(archive, journal.archive())
        open { execSQL("UPDATE games SET version = 'obsolete' WHERE id = ${source.id}") }
        rejectComparison(mismatch.id, "版本")
        assertEquals(active, journal.latest())
    }

    @Test
    fun resumeBeforeDecisionAndPlayAnIndependentMove() = runBlocking {
        open()
        val source = playMatch()
        val original = journal.decisions(source.id)
        val target = original.filter { it.board.actions().length() > 1 }[1]
        val prefix = source.history.take(target.step)
        val earlier = original.takeWhile { it.step < target.step }
        MatchRules().use { rules ->
            val atFork = rules.open(source.seed, prefix)
            val branch = journal.fork(source.id, target.step, after = atFork)
            assertEquals(Save(branch.id, source.seed, prefix, false, true, source.id, target.step), branch)
            open()
            assertEquals(source, journal.load(source.id))
            assertEquals(branch, journal.latest())
            val copy = journal.decisions(branch.id)
            assertEquals(earlier.map { it.step }, copy.map { it.step })
            assertEquals(earlier.map { it.board.toString() }, copy.map { it.board.toString() })
            assertEquals(earlier.map { it.selected }, copy.map { it.selected })
            assertTrue(copy.all { it.marked })
            val entry = journal.recent().first()
            assertEquals(branch.id, entry.id)
            assertEquals(source.id, entry.parentId)
            assertEquals(target.step, entry.forkStep)
            assertEquals(target.step, entry.step)
            assertEquals(copy.size, entry.count)
            assertEquals(copy.size + 1, entry.marks)
            assertEquals(atFork.getInt("wind"), entry.wind)
            assertEquals(atFork.getInt("kyoku"), entry.kyoku)
            assertEquals(atFork.getInt("honba"), entry.honba)
            assertEquals(atFork.getJSONArray("players").getJSONObject(0).getInt("score"), entry.score)

            journal.bookmark(branch.id, copy.first().step, false)
            journal.bookmark(branch.id, target.step, false)
            val alternate = source.history[target.step].toMutableList()
            alternate[0] = (target.selected + 1) % atFork.actions().length()
            val after = rules.advance(alternate)
            journal.commit(branch.id, target.step, alternate, atFork, alternate[0], false, false, after)
            assertEquals(prefix + listOf(alternate), journal.latest()!!.history)
            assertNotEquals(target.selected, journal.lastDecision(branch.id)!!.selected)
            assertFalse(journal.decisions(branch.id).first().marked)
            assertFalse(journal.lastDecision(branch.id)!!.marked)
            assertTrue(journal.decisions(source.id).all { it.marked })
            assertEquals(source, journal.load(source.id))
            assertEquals(target.step + 1, journal.recent().first().step)
            journal.activate(source.id)
            open()
            assertEquals(source, journal.latest())
            assertEquals(listOf(source.id, branch.id), journal.recent().map { it.id })
            val nested = journal.fork(branch.id, target.step)
            assertEquals(branch.id, nested.parentId)
            assertEquals(prefix, nested.history)
            assertFalse(nested.marked)
        }
    }

    @Test
    fun openingForkRemainsReachableBeforeFirstChoice() = runBlocking {
        open()
        val source = playMatch()
        val branch = journal.fork(source.id, 0)
        assertEquals(Save(branch.id, 42, emptyList(), false, true, source.id, 0), branch)
        assertTrue(journal.decisions(branch.id).isEmpty())
        assertNull(journal.lastDecision(branch.id))
        journal.bookmark(branch.id, 0, false)
        val fresh = journal.start(7)
        open()
        val entries = journal.recent()
        assertEquals(listOf(branch.id, source.id), entries.map { it.id })
        assertEquals(0, entries.first().count)
        assertEquals(0, entries.first().marks)
        assertEquals(fresh, journal.latest()!!.id)
        assertNull(journal.load(-1))
        journal.activate(branch.id)
        open()
        assertEquals(branch.copy(marked = false), journal.latest())
        assertTrue(journal.decisions(source.id).first().marked)
    }

    @Test
    fun switchingOrForkingPausesAnUntouchedDealButStartingOverDoesNot() = runBlocking {
        open()
        val source = playMatch()
        journal.start(11)
        val fresh = Save(journal.start(7), 7, emptyList(), false, false)
        assertEquals(listOf(source.id), journal.recent().map { it.id })

        journal.activate(source.id)
        open()
        assertEquals(source, journal.latest())
        val paused = journal.recent()
        assertEquals(listOf(source.id, fresh.id), paused.map { it.id })
        assertEquals(LogEntry(fresh.id, paused.last().created, 0, 0, false), paused.last())
        journal.activate(fresh.id)
        open()
        assertEquals(fresh, journal.latest())

        // The match being left is not necessarily the source of a fork.
        val branch = journal.fork(source.id, 0)
        open()
        assertEquals(branch, journal.latest())
        assertEquals(listOf(branch.id, fresh.id, source.id), journal.recent().map { it.id })
        journal.activate(fresh.id)
        assertEquals(fresh, journal.latest())
        val replacement = journal.start(19)
        open()
        assertEquals(replacement, journal.latest()!!.id)
        assertEquals(listOf(branch.id, source.id), journal.recent().map { it.id })
    }

    @Test
    fun fullArchiveKeepsOlderBookmarkedResultsAfterManyForks() = runBlocking {
        open()
        val completed = playMatch(finish = true)
        val source = playMatch()
        journal.decisions(source.id).forEach { journal.bookmark(source.id, it.step, false) }
        val opening = MatchRules().use { it.open(source.seed) }
        val branches = List(21) { journal.fork(source.id, 0, opening).id }
        journal.start(7)
        journal.start(9)
        open()

        // The newest unrelated branches must not bury a completed, bookmarked
        // match. Neither the discarded deal nor the fresh deal has a record.
        val recentIds = branches.reversed() + source.id
        assertEquals(recentIds, journal.recent().map { it.id })
        val archive = journal.archive()
        assertEquals(recentIds + completed.id, archive.map { it.id })
        val marked = archive.single { it.marks > 0 }
        assertTrue(marked.done)
        assertEquals(completed.id, marked.id)
        assertEquals(completed, journal.load(marked.id))
    }

    @Test
    fun forkAfterSettlementAndSwitchBackToCompletedMatch() = runBlocking {
        open()
        val original = playMatch(finish = true)
        assertTrue(original.done)
        val endOfHand = original.history.indexOfFirst { it.isEmpty() }
        assertTrue(endOfHand > 0)
        val target = journal.decisions(original.id).first { it.step > endOfHand }
        val branch = journal.fork(original.id, target.step)
        assertFalse(branch.done)
        assertEquals(original.history.take(target.step), branch.history)
        assertEquals(branch, journal.latest())
        val entry = journal.recent().first()
        assertEquals(target.board.getInt("kyoku"), entry.kyoku)
        assertEquals(target.board.getInt("honba"), entry.honba)
        assertEquals(target.board.getJSONArray("players").getJSONObject(0).getInt("score"), entry.score)
        journal.activate(original.id)
        open()
        assertEquals(original, journal.latest())
        assertEquals(branch, journal.load(branch.id))
        val settlement = MatchRules().use { it.open(original.seed, original.history) }
        assertTrue(settlement.settled())
        assertTrue(settlement.getBoolean("done"))
        val finalScore = settlement.getJSONArray("players").getJSONObject(0).getInt("score")
        assertEquals(finalScore, journal.recent().first().score)
    }

    @Test
    fun rejectedForkOrInterruptedCopyNeverChangesActiveGame() = runBlocking {
        open()
        val source = playMatch()
        val own = journal.decisions(source.id).map { it.step }
        val other = source.history.indices.first { it !in own }
        journal.start(7)
        val active = journal.latest()
        val before = journal.recent()
        for (step in listOf(-1, other, source.history.size)) {
            assertTrue(runCatching { journal.fork(source.id, step) }.isFailure)
        }
        val wrongBoard = MatchRules().use { it.open(7) }
        assertTrue(runCatching { journal.fork(source.id, 0, wrongBoard) }.isFailure)
        assertTrue(runCatching { journal.activate(-1) }.isFailure)
        open {
            execSQL("""CREATE TRIGGER reject_switch BEFORE UPDATE OF resumeOrder ON games
                WHEN NEW.id = ${source.id} BEGIN SELECT RAISE(IGNORE); END""")
            // SQLite accepts the statement but silently omits the first row.
            // Both the new game and the change of active game must roll back.
            execSQL("""CREATE TRIGGER reject_copy BEFORE INSERT ON batches WHEN NEW.step = 0
                BEGIN SELECT RAISE(IGNORE); END""")
        }
        assertTrue(runCatching { journal.activate(source.id) }.isFailure)
        open()
        assertEquals(active, journal.latest())
        assertEquals(before, journal.recent())
        assertTrue(runCatching { journal.fork(source.id, own.last()) }.isFailure)
        open()
        assertEquals(active, journal.latest())
        assertEquals(before, journal.recent())
        assertEquals(source, journal.load(source.id))
    }

    @Test
    fun incompatibleOrDamagedHistoryCannotBecomeActive() = runBlocking {
        open()
        val source = playMatch()
        journal.start(7)
        val active = journal.latest()
        open { execSQL("UPDATE games SET version = 'obsolete' WHERE id = ${source.id}") }
        assertTrue(journal.decisions(source.id).isNotEmpty())
        assertFalse(journal.recent().single().compatible)
        assertTrue(runCatching { journal.fork(source.id, 0) }.isFailure)
        assertTrue(runCatching { journal.activate(source.id) }.isFailure)
        open {
            execSQL("UPDATE games SET version = '0.4.12+0.10.4.v1'")
            // The number of batches is unchanged. A length check alone would pass.
            execSQL("UPDATE batches SET step = 500 WHERE gameId = ${source.id} AND step = 1")
        }
        assertTrue(runCatching { journal.fork(source.id, 0) }.isFailure)
        assertTrue(runCatching { journal.activate(source.id) }.isFailure)
        open {
            execSQL("UPDATE batches SET step = 1 WHERE step = 500")
            execSQL("UPDATE batches SET choices = '[999,-1,-1,-1]' WHERE step = 1")
        }
        assertTrue(runCatching { journal.fork(source.id, 0) }.isFailure)
        assertEquals(active, journal.latest())
        assertEquals(source.id, journal.recent().single().id)
    }

    @Test
    fun ignoredAssistanceWriteFailsAndRetryIsConfinedToThatGame() = runBlocking {
        open()
        val id = journal.start(42)
        open {
            execSQL("""CREATE TRIGGER skip_assistance BEFORE UPDATE OF assisted ON games
                BEGIN SELECT RAISE(IGNORE); END""")
        }
        assertTrue(runCatching { journal.markAssisted(id) }.isFailure)
        assertFalse(checkNotNull(journal.latest()).assisted)
        open { execSQL("DROP TRIGGER skip_assistance") }
        assertTrue(runCatching { journal.markAssisted(id + 1) }.isFailure)
        journal.markAssisted(id)
        journal.bookmark(id, 0, true)
        val fresh = journal.start(42)
        open()
        assertEquals(Save(fresh, 42, emptyList(), false, false), journal.latest())
        journal.activate(id)
        assertEquals(Save(id, 42, emptyList(), false, true, assisted = true), journal.latest())
    }

    // Recreate the exported tables before the first Room open.
    private fun SQLiteDatabase.createLegacyTables(schema: Int) {
        val extras = if (schema == 1) "" else """, parentId INTEGER, forkStep INTEGER,
            wind INTEGER, kyoku INTEGER, honba INTEGER, score INTEGER, resumeOrder INTEGER NOT NULL DEFAULT 0"""
        execSQL("""CREATE TABLE games (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            seed INTEGER NOT NULL, created INTEGER NOT NULL, version TEXT NOT NULL,
            nextStep INTEGER NOT NULL, done INTEGER NOT NULL, pendingMark INTEGER NOT NULL$extras)""")
        execSQL("""CREATE TABLE batches (gameId INTEGER NOT NULL, step INTEGER NOT NULL,
            choices TEXT NOT NULL, board TEXT, selected INTEGER NOT NULL, marked INTEGER NOT NULL,
            PRIMARY KEY(gameId, step), FOREIGN KEY(gameId) REFERENCES games(id)
            ON UPDATE NO ACTION ON DELETE NO ACTION)""")
        version = schema
    }

    @Test
    fun migrateV1RetainsHistoryBookmarksAndLastOpenedGame() = runBlocking {
        val board = MatchRules().use { it.open(42).forPlayer() }.apply { remove("south") }
        open {
            createLegacyTables(1)
            execSQL("INSERT INTO games VALUES (71, 42, 123, '0.4.12+0.10.4.v1', 1, 0, 0)")
            execSQL("INSERT INTO batches VALUES (71, 0, '[0,-1,-1,-1]', ?, 0, 1)", arrayOf(board.toString()))
            execSQL("INSERT INTO games VALUES (72, 7, 456, '0.4.12+0.10.4.v1', 0, 0, 1)")
        }
        val paused = Save(72, 7, emptyList(), false, true)
        val previous = Save(71, 42, listOf(listOf(0, -1, -1, -1)), false, false)
        assertEquals(paused, journal.latest())
        assertEquals(previous, journal.load(71))
        val older = journal.recent().single { it.id == 71L }
        assertEquals(LogEntry(71, 123, 1, 1, false, step = 1, wind = 0, kyoku = 1, honba = 0,
            score = 25000, scores = List(4) { 25000 }), older)
        val decision = journal.decisions(71).single()
        assertTrue(decision.marked)
        assertFalse(decision.board.getBoolean("south"))
        for (key in listOf("hand", "events", "legal", "wind", "kyoku", "honba")) {
            assertEquals(board.get(key).toString(), decision.board.get(key).toString())
        }
        journal.activate(71)
        open { assertEquals(7, version) }
        assertEquals(previous, journal.latest())
        assertEquals(paused, journal.load(72))
        val branch = journal.fork(71, 0)
        assertTrue(branch.id > 72L)
        assertTrue(branch.marked)
        assertEquals(previous, journal.load(71))
    }

    @Test
    fun migrateV2PreservesLineageScoresAndResumeOrderBeforePausing() = runBlocking {
        val board = MatchRules().use { it.open(42).forPlayer() }
        open {
            createLegacyTables(2)
            execSQL("""INSERT INTO games VALUES (71, 42, 123, '0.4.12+0.10.4.v1', 1, 0, 0,
                NULL, NULL, 0, 1, 0, 25000, 2)""")
            execSQL("INSERT INTO batches VALUES (71, 0, '[0,-1,-1,-1]', ?, 0, 1)", arrayOf(board.toString()))
            execSQL("""INSERT INTO games VALUES (72, 7, 456, '0.4.12+0.10.4.v1', 0, 0, 0,
                NULL, NULL, NULL, NULL, NULL, NULL, 4)""")
            execSQL("""INSERT INTO games VALUES (73, 42, 789, '0.4.12+0.10.4.v1', 0, 0, 0,
                71, 0, 0, 1, 0, 25000, 3)""")
        }
        val fresh = Save(72, 7, emptyList(), false, false)
        val branch = Save(73, 42, emptyList(), false, false, 71, 0)
        assertEquals(fresh, journal.latest())
        assertEquals(branch, journal.load(73))
        assertEquals(listOf(73L, 71L), journal.recent().map { it.id })
        assertEquals(25000, journal.recent().first().score)
        assertTrue(journal.decisions(71).single().marked)
        journal.activate(73)
        open { assertEquals(7, version) }
        assertEquals(branch, journal.latest())
        assertEquals(listOf(73L, 72L, 71L), journal.recent().map { it.id })
        journal.activate(72)
        assertEquals(fresh, journal.latest())
    }
}
