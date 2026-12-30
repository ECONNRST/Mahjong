package dev.riichi.table

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** Start the real QA activity only after preparing a private, disposable journal. */
@RunWith(AndroidJUnit4::class)
class RestoreFailureTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val compose = createAndroidComposeRule<MainActivity>()
    private val name = "restore-failure-${UUID.randomUUID()}.db"
    private lateinit var game: Game
    private val ui get() = game.state.value
    private var lifetime: Job? = null
    private lateinit var legacy: Save
    private lateinit var damaged: Save
    private lateinit var original: Decision
    private lateinit var healthy: Save
    private lateinit var healthyBoard: String

    private fun <T> journal(block: suspend (Journal) -> T): T {
        val db = Journal(context, name)
        return try {
            runBlocking { withTimeout(30_000) { block(db) } }
        } finally {
            db.close()
        }
    }

    // One real decision, then only advance opponents until the next human
    // response. Resuming there keeps the table stable for an exact comparison.
    private suspend fun record(db: Journal, seed: Long): Save = MatchRules().use { rules ->
        val id = db.start(seed)
        var board = rules.open(seed)
        check(board.needsPlayer())
        var step = 0
        do {
            check(step < 40 && !board.settled())
            val batch = List(4) { board.getJSONArray("fallback").getInt(it) }
            val next = rules.advance(batch)
            db.commit(id, step, batch, board, if (step == 0) batch[0] else -1,
                marked = step == 0, done = next.getBoolean("done"), after = next)
            step++
            board = next
        } while (!board.needsPlayer())
        checkNotNull(db.load(id))
    }

    private val fixture = object : ExternalResource() {
        override fun before() {
            assumeTrue(InstrumentationRegistry.getArguments().getString("fixture") == "true")
            check(BuildConfig.DEBUG && context.packageName == "dev.riichi.table.qa")
            check(Game.fixtureDb == null)
            try {
                journal { db ->
                    legacy = record(db, 7L)
                    healthy = record(db, 42L)
                    damaged = record(db, 7L)
                    original = db.decisions(legacy.id).single()
                    healthyBoard = MatchRules().use {
                        it.open(healthy.seed, healthy.history).forPlayer().toString()
                    }
                    // The lower ID must win by resumeOrder, not insertion order.
                    check(legacy.id < healthy.id)
                    db.activate(legacy.id)
                    check(db.latest() == legacy)
                }
                context.openOrCreateDatabase(name, 0, null).use { db ->
                    db.execSQL("UPDATE games SET version = 'obsolete' WHERE id IN (?, ?)",
                        arrayOf(legacy.id, damaged.id))
                    // Same seed and decision as the readable legacy row. Keep valid
                    // JSON and a real hand so parsing alone cannot catch the defect.
                    val broken = JSONObject(original.board.toString()).apply { remove("events") }
                    db.compileStatement("UPDATE batches SET board = ? WHERE gameId = ? AND step = ?").use {
                        it.bindString(1, broken.toString())
                        it.bindLong(2, damaged.id)
                        it.bindLong(3, original.step.toLong())
                        check(it.executeUpdateDelete() == 1)
                    }
                }
                Game.fixtureDb = name
            } catch (e: Throwable) {
                context.deleteDatabase(name)
                throw e
            }
        }

        override fun after() {
            try {
                lifetime?.let { job -> runBlocking { withTimeout(15_000) { job.join() } } }
            } finally {
                Game.fixtureDb = null
                context.deleteDatabase(name)
            }
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(fixture).around(FixtureScreen()).around(compose)

    private fun exists(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun press(matcher: SemanticsMatcher) {
        val enabled = matcher and isEnabled()
        compose.waitUntil(15_000) { exists(enabled) }
        compose.onNode(enabled).assertIsDisplayed().performClick()
    }

    private fun press(tag: String) = press(hasTestTag(tag))

    private fun openLibrary() {
        press(hasContentDescription("菜单"))
        press("menu-library")
        compose.waitUntil(15_000) {
            ui.library != null && !ui.working && exists(hasTestTag("library-entry-${healthy.id}"))
        }
    }

    @Test
    fun modelRetryAndFallbackKeepNewGameRequestAfterBadSave() {
        val activity = compose.activity
        game = compose.runOnUiThread { ViewModelProvider(activity)[Game::class.java] }
        lifetime = game.viewModelScope.coroutineContext.job
        compose.waitUntil(30_000) { !ui.working && ui.error != null }
        assertTrue(ui.error.orEmpty().contains("版本不兼容"))
        game.fixtureModelFailure = "Miai 初始化失败 1"
        press("recovery-new-match")
        press("lan-create")
        press("new-match-south")
        confirmAiRoom(::press)
        compose.waitUntil(15_000) { ui.error == "Miai 初始化失败 1" && ui.canUseFallback }
        game.fixtureModelFailure = "Miai 初始化失败 2"
        press(hasText("重试"))
        compose.waitUntil(15_000) { ui.error == "Miai 初始化失败 2" && ui.canUseFallback }
        press(hasText("改用向听 AI"))
        compose.waitUntil(15_000) { ui.simple && !ui.working && ui.board?.needsPlayer() == true }
        assertNull(ui.error)
        assertFalse(ui.retryFresh)
        assertTrue(checkNotNull(ui.board).getBoolean("south"))
        assertNotEquals(legacy.id, ui.id)
        assertNotEquals(healthy.id, ui.id)
        journal { db ->
            assertEquals(ui.id, db.latest()?.id)
            assertTrue(checkNotNull(db.latest()).south)
            assertEquals(healthy, db.load(healthy.id))
            assertEquals(original.board.toString(), db.decisions(legacy.id).single().board.toString())
        }
    }

    private fun recoverFreshGame() {
        val activity = compose.activity
        game = compose.runOnUiThread { ViewModelProvider(activity)[Game::class.java] }
        lifetime = game.viewModelScope.coroutineContext.job
        compose.waitUntil(30_000) { !ui.working && (ui.error != null || ui.board != null) }
        assertTrue(ui.error.orEmpty().contains("版本不兼容"))
        assertNull(ui.board)
        press("recovery-new-match")
        press("lan-create")
        confirmAiRoom(::press)
        compose.waitUntil(60_000) {
            !ui.working && ui.error == null && ui.board?.needsPlayer() == true &&
                !exists(hasText("正在准备牌桌", substring = true))
        }
        assertTrue(ui.id > damaged.id)
        assertEquals(0, ui.step)
        compose.onNodeWithTag("recovery-new-match").assertDoesNotExist()
    }

    @Test
    fun missingEventsStayInLibraryWithNoticeAndLiveGameIntact() {
        recoverFreshGame()
        val saved = ui
        val active = journal { checkNotNull(it.latest()) }
        openLibrary()
        assertFalse(checkNotNull(ui.library).single { it.id == damaged.id }.compatible)
        assertNull(ui.notice)
        press("library-review-${damaged.id}")
        compose.waitUntil(15_000) {
            !ui.working && ui.notice?.let { exists(hasText(it)) } == true
        }
        val notice = checkNotNull(ui.notice)
        assertTrue(notice.startsWith("牌谱"))
        compose.onNodeWithText(notice).assertIsDisplayed()
        compose.onNodeWithTag("library-entry-${damaged.id}").assertIsDisplayed()
        compose.onNodeWithTag("review-hints").assertDoesNotExist()
        assertNull(ui.error)
        assertFalse(ui.viewing)
        assertSame(saved.board, ui.visible)
        assertEquals(saved.id, ui.id)
        assertEquals(saved.step, ui.step)
        journal { db ->
            assertEquals(active, db.latest())
            assertEquals(healthy, db.load(healthy.id))
        }

        // The failed lookup must leave the list usable, including another
        // legacy match with the very same opening hand and a valid event log.
        press("library-review-${legacy.id}")
        compose.waitUntil(15_000) {
            !ui.working && ui.review?.game == legacy.id && exists(hasTestTag("review-hints"))
        }
        assertNull(ui.notice)
        press("review-return")
        compose.waitUntil(15_000) { !ui.viewing && ui.library != null && !ui.working }
        press("library-close")
        press("menu-continue")
        compose.waitUntil(15_000) { ui.library == null && !ui.working }
        assertSame(saved.board, ui.board)
    }

    @Test
    fun recoverFromIncompatibleLatestWithoutLosingReviewOrOtherSave() {
        recoverFreshGame()
        val fresh = ui.id

        openLibrary()
        val records = checkNotNull(ui.library)
        assertFalse(records.single { it.id == legacy.id }.compatible)
        assertTrue(records.single { it.id == healthy.id }.compatible)
        compose.onNodeWithTag("library-resume-${legacy.id}").assertIsNotEnabled()
        compose.onNodeWithTag("library-replay-${legacy.id}").assertDoesNotExist()
        compose.onNodeWithTag("library-resume-${healthy.id}").assertIsEnabled()
        press("library-review-${legacy.id}")
        compose.waitUntil(15_000) {
            !ui.working && ui.review?.game == legacy.id && exists(hasTestTag("review-hints"))
        }
        val review = checkNotNull(ui.review)
        assertFalse(review.compatible)
        assertEquals(original.board.toString(), review.current.board.toString())
        assertEquals(original.selected, review.current.selected)
        assertTrue(review.current.marked)
        compose.onNodeWithTag("review-hints").assertIsOff()
        compose.onNodeWithTag("replay-play").assertDoesNotExist()
        compose.onNodeWithTag("replay-takeover").assertDoesNotExist()
        compose.onNodeWithTag("review-replay").assertDoesNotExist()
        compose.onNodeWithTag("review-takeover").assertDoesNotExist()
        press("review-return")
        compose.waitUntil(15_000) { !ui.viewing && !ui.working }
        assertEquals(fresh, ui.id)

        compose.waitUntil(15_000) { ui.library != null }
        press("library-resume-${healthy.id}")
        compose.waitUntil(30_000) { ui.id == healthy.id && !ui.working && ui.library == null }
        assertNull(ui.error)
        assertEquals(healthy.history.size, ui.step)
        assertEquals(healthyBoard, checkNotNull(ui.board).toString())
        journal { db ->
            assertEquals(healthy, db.latest())
            assertEquals(original.board.toString(), db.decisions(legacy.id).single().board.toString())
            assertTrue(db.recent().any { it.id == fresh && it.step == 0 && !it.done })
        }
    }
}
