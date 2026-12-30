package dev.riichi.table

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JournalModeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "journal-mode-${UUID.randomUUID()}.db"
    private lateinit var journal: Journal

    private fun open() {
        if (::journal.isInitialized) journal.close()
        journal = Journal(context, name)
    }

    @After fun cleanUp() {
        if (::journal.isInitialized) journal.close()
        context.deleteDatabase(name)
    }

    private fun JSONObject.scores() = List(4) { getJSONArray("players").getJSONObject(it).getInt("score") }
    private fun JSONObject.batch() = List(4) { getJSONArray("fallback").getInt(it) }

    @Test fun southSurvivesSettlementSeekResumeAndFork() = runBlocking {
        open()
        val seed = 42L
        val saved = MatchRules().use { rules ->
            var board = rules.open(seed, south = true)
            val id = journal.start(seed, board, south = true, simple = true)
            journal.bookmark(id, 0, true)
            assertEquals(board.scores(), journal.archive().single().scores)
            var step = 0
            while (!board.settled()) {
                check(step < 256)
                val batch = board.batch()
                val after = rules.advance(batch)
                journal.commit(id, step, batch, board, if (board.needsPlayer()) batch[0] else -1,
                    step == 0, after.getBoolean("done"), after)
                board = after
                step++
            }
            assertTrue(board.scores().distinct().size > 1)
            assertEquals(board.scores(), journal.archive().single().scores)
            val next = rules.advance(emptyList())
            journal.commit(id, step, emptyList(), board, -1, false, false, next)
            checkNotNull(journal.latest())
        }
        open()
        assertEquals(saved, journal.latest())
        assertTrue(saved.south && saved.simple)
        val end = saved.history.size
        ReplayTape(saved).use { tape ->
            MatchRules().use { rules ->
                // First seek to a deal, then seek backward across the settlement.
                for (step in listOf(end, 0, end - 1, 1)) {
                    val frame = tape.frame(step).board
                    assertTrue(frame.getBoolean("south"))
                    assertEquals(rules.open(seed, saved.history.take(step), true).forPlayer().toString(), frame.toString())
                    for (seat in 1..3) {
                        assertFalse(frame.getJSONArray("players").getJSONObject(seat).has("hand"))
                        assertEquals(0, frame.eventsFor(seat).length())
                        assertEquals(0, frame.actions(seat).length())
                    }
                }
            }
        }
        val wrong = MatchRules().use { it.open(seed) }
        assertTrue(runCatching { journal.fork(saved.id, 0, wrong) }.isFailure)
        assertEquals(saved, journal.latest())
        val child = journal.fork(saved.id, 0)
        assertTrue(child.simple && child.south && child.marked)
        assertTrue(journal.decisions(saved.id).all { it.board.getBoolean("south") })
        journal.markAssisted(child.id)
        journal.setSimple(child.id, false)
        open()
        assertEquals(child.copy(simple = false, assisted = true), journal.latest())
        assertEquals(saved, journal.load(saved.id))
        val paused = journal.archive().first()
        assertTrue(paused.south && !paused.simple)
        assertEquals(List(4) { 25000 }, paused.scores)
        journal.activate(saved.id)
        open()
        assertEquals(saved, journal.latest())
        val changed = journal.fork(saved.id, 0, simple = false)
        assertTrue(changed.south && !changed.simple)
    }

    private fun SQLiteDatabase.createV3() {
        execSQL("""CREATE TABLE games (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            seed INTEGER NOT NULL, created INTEGER NOT NULL, version TEXT NOT NULL,
            nextStep INTEGER NOT NULL, done INTEGER NOT NULL, pendingMark INTEGER NOT NULL,
            parentId INTEGER, forkStep INTEGER, wind INTEGER, kyoku INTEGER, honba INTEGER,
            score INTEGER, resumeOrder INTEGER NOT NULL DEFAULT 0, explicitPaused INTEGER NOT NULL DEFAULT 0)""")
        execSQL("""CREATE TABLE batches (gameId INTEGER NOT NULL, step INTEGER NOT NULL,
            choices TEXT NOT NULL, board TEXT, selected INTEGER NOT NULL, marked INTEGER NOT NULL,
            PRIMARY KEY(gameId, step), FOREIGN KEY(gameId) REFERENCES games(id)
            ON UPDATE NO ACTION ON DELETE NO ACTION)""")
        version = 3
    }

    @Test fun migrateV4PreservesPriorEligibilityAndAllowsAssistanceOnlyDuringPlay() = runBlocking {
        val board = MatchRules().use { it.open(42, south = true).forPlayer() }
        context.openOrCreateDatabase(name, 0, null).use { db ->
            db.createV3()
            for (column in listOf("rightScore", "acrossScore", "leftScore")) {
                db.execSQL("ALTER TABLE games ADD COLUMN $column INTEGER")
            }
            for (column in listOf("scoresPending", "south", "simple")) {
                db.execSQL("ALTER TABLE games ADD COLUMN $column INTEGER NOT NULL DEFAULT 0")
            }
            db.version = 4
            db.execSQL("""INSERT INTO games VALUES
                (10,42,101,'old',1,1,0,NULL,NULL,1,4,0,31000,1,0,23000,22000,24000,0,1,0),
                (11,42,102,'$REPLAY_VERSION',1,0,0,NULL,NULL,0,1,0,25000,2,1,25000,25000,25000,0,1,1)""")
            for (id in 10..11) {
                db.execSQL("INSERT INTO batches VALUES ($id,0,'[0,-1,-1,-1]',?,0,1)", arrayOf(board.toString()))
            }
        }
        open()
        val pending = Save(11, 42, listOf(listOf(0, -1, -1, -1)), false, false, south = true, simple = true)
        assertEquals(pending, journal.latest())
        assertTrue(journal.decisions(11).single().marked)
        assertEquals(listOf(11L, 10L), journal.archive().map { it.id })
        val previous = journal.completedOriginals().single()
        assertEquals(10L, previous.id)
        assertFalse(previous.assisted)
        assertEquals(listOf(31000, 23000, 22000, 24000), journal.archive().last().scores)
        assertTrue(runCatching { journal.markAssisted(10) }.isFailure)
        journal.markAssisted(11)
        journal.activate(11)
        open()
        assertEquals(pending.copy(assisted = true), journal.latest())
        assertEquals(previous, journal.completedOriginals().single())
        journal.close()
        context.openOrCreateDatabase(name, 0, null).use { db -> assertEquals(7, db.version) }
    }

    @Test fun legacyBalancesComeFromTheCommittedPositionAndBadHistoryDoesNotBlockBrowsing() = runBlocking {
        val final = context.openOrCreateDatabase(name, 0, null).use { db ->
            db.createV3()
            fun row(id: Long, score: Int, version: String = REPLAY_VERSION) {
                db.execSQL("""INSERT INTO games VALUES (?,42,123,?,0,0,0,
                    NULL,NULL,0,1,0,?,?,1)""", arrayOf<Any>(id, version, score, id))
            }
            row(EXAMPLE_ID, 25000)
            for (id in 1L..6L) row(id, 25000)
            row(7, 30100, "obsolete")
            row(8, 18200)
            db.execSQL("UPDATE games SET nextStep = 1 WHERE id = 8")
            db.execSQL("INSERT INTO batches VALUES (8,0,'broken',NULL,-1,0)")
            row(9, 25000)
            MatchRules().use { rules ->
                var board = rules.open(42)
                var step = 0
                while (!board.settled()) {
                    check(step < 256)
                    val batch = board.batch()
                    val selected = if (board.needsPlayer()) batch[0] else -1
                    val view = if (selected < 0) null else board.forPlayer().apply {
                        remove("south")
                        put("wall", "secret")
                        getJSONArray("players").getJSONObject(1).put("hand", "secret")
                    }.toString()
                    db.execSQL("INSERT INTO batches VALUES (9,?,?,?,?,0)",
                        arrayOf<Any?>(step++, JSONArray(batch).toString(), view, selected))
                    board = rules.advance(batch)
                }
                db.execSQL("UPDATE games SET nextStep = ?, score = ? WHERE id = 9", arrayOf(step, board.scores()[0]))
                board.scores()
            }
        }
        open()
        val prior = journal.latest()
        val first = journal.archive().associateBy { it.id }
        assertTrue(final.distinct().size > 1)
        assertEquals(final, first.getValue(9).scores)
        assertTrue(first.getValue(EXAMPLE_ID).simple)
        assertFalse(first.getValue(7).compatible)
        assertEquals(listOf(30100, null, null, null), first.getValue(7).scores)
        assertEquals(listOf(18200, null, null, null), first.getValue(8).scores)
        val offscreen = (1L..6L).map { first.getValue(it) }.first { it.scores[1] == null }
        assertTrue(offscreen.scoresPending)
        val visible = journal.visibleScores(offscreen)
        assertEquals(List(4) { 25000 }, visible.scores)
        assertFalse(visible.scoresPending)
        assertEquals(visible, journal.visibleScores(offscreen))
        assertEquals(first.getValue(7), journal.visibleScores(first.getValue(7)))
        assertFalse(first.getValue(8).scoresPending)
        assertEquals(prior, journal.latest())
        assertFalse(journal.decisions(9).any { it.board.toString().contains("secret") })
        assertFalse(checkNotNull(journal.lastDecision(9)).board.toString().contains("secret"))
        open()
        repeat(2) { journal.archive() }
        assertEquals(prior, journal.latest())
        assertTrue(journal.archive().filter { it.id in 1L..6L }.all { it.scores == List(4) { 25000 } })
        journal.close()
        context.openOrCreateDatabase(name, 0, null).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM games WHERE scoresPending != 0", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
    }
}
