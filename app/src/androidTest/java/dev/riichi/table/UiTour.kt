package dev.riichi.table

import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestName
import org.junit.runner.RunWith

/** Opt-in QA tour. Add -e reviewOnly true to -e fixture true for frames 04 and 05. */
@RunWith(AndroidJUnit4::class)
class UiTour {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val compose = createAndroidComposeRule<MainActivity>()
    private val token = "ui-tour-${UUID.randomUUID()}"
    private val database = "$token.db"
    private val directory by lazy { File(context.cacheDir, token).apply { check(mkdirs()) } }
    private val seed = 42L
    private val testName = TestName()
    private val reviewOnly = InstrumentationRegistry.getArguments().getString("reviewOnly") == "true"
    private lateinit var game: Game
    private lateinit var journal: Journal
    private var id = 0L
    private var middle = 0

    private data class Batch(val moves: List<Int>, val decision: JSONObject?)
    private val hand = mutableListOf<Batch>()

    private fun report(line: String) {
        runner.sendStatus(2, Bundle().apply { putString("stream", "\nUiTour $line\n") })
    }

    private val fixture = object : ExternalResource() {
        override fun before() {
            assumeTrue(InstrumentationRegistry.getArguments().getString("fixture") == "true")
            check(BuildConfig.DEBUG && context.packageName == "dev.riichi.table.qa")
            check(Game.fixtureDb == null)
            journal = Journal(context, database)
            try {
                prepareHand()
                runBlocking {
                    id = journal.start(seed)
                    save(0, middle)
                }
                Game.fixtureDb = database
            } catch (e: Throwable) {
                journal.close()
                context.deleteDatabase(database)
                throw e
            }
        }

        override fun after() {
            Game.fixtureDb = null
            journal.close()
            context.deleteDatabase(database)
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(testName).around(fixture).around(compose)

    // Generate just one hand with the same engine and choices as ScoreDisplayTest.
    // Only the seat-zero view is stored as a reviewable decision.
    private fun prepareHand() = MatchRules().use { rules ->
        var board = rules.open(seed)
        while (!board.settled()) {
            check(hand.size < 180)
            val fallback = board.getJSONArray("fallback")
            val moves = List(4) { fallback.getInt(it) }
            hand.add(Batch(moves, if (board.needsPlayer()) board.forPlayer() else null))
            board = rules.advance(moves)
        }
        check(!board.getBoolean("done"))
        val aiming = testName.methodName == "aim"
        middle = hand.indices.filter { i ->
            val d = hand[i].decision
            d != null && d.actions().length() > 1 && d.getInt("left") in 12..58 &&
                (!aiming || discardSlot(d) != null)
        }.minBy { i ->
            val d = checkNotNull(hand[i].decision)
            val legal = d.actions()
            val canCall = (0 until legal.length()).any {
                legal.getJSONObject(it).getString("type") in listOf("chi", "pon")
            }
            kotlin.math.abs(d.getInt("left") - 36) + if (aiming || canCall) 0 else 50
        }
    }

    private fun discardSlot(board: JSONObject): Int? {
        val legal = board.actions()
        val middleSlot = board.getJSONArray("hand").length() / 2
        return (0 until legal.length()).mapNotNull {
            val action = legal.getJSONObject(it)
            if (action.getString("type") == "dahai") action.getInt("index") else null
        }.minByOrNull { kotlin.math.abs(it - middleSlot) }
    }

    private suspend fun save(from: Int, end: Int) {
        for (step in from until end) {
            val batch = hand[step]
            val selected = if (batch.decision == null) -1 else batch.moves[0]
            journal.commit(id, step, batch.moves, batch.decision ?: JSONObject(),
                selected, marked = step == middle, done = false)
        }
    }

    private fun awaitState(ready: (PlayState) -> Boolean) {
        compose.waitUntil(30_000) {
            val ui = game.state.value
            check(ui.error == null) { ui.error.orEmpty() }
            !ui.working && ui.id == id && ready(ui)
        }
    }

    private fun exists(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun tap(matcher: SemanticsMatcher) {
        compose.waitUntil(8_000) { exists(matcher) }
        compose.onAllNodes(matcher)[0].performClick()
    }

    private fun capture(name: String, settle: Long = 450) {
        compose.waitForIdle()
        SystemClock.sleep(settle)
        // Surface rendering runs on its own clock. A layout published during
        // the settle interval still needs Compose to recompose and draw it.
        if (compose.mainClock.autoAdvance) {
            repeat(2) { compose.mainClock.advanceTimeByFrame() }
            compose.waitForIdle()
        }
        val activity = compose.activity
        fun foreground() = compose.runOnUiThread {
            activity.packageName == context.packageName && activity.hasWindowFocus() &&
                activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
                activity.window.decorView.let { it.isShown && it.width > it.height }
        }
        check(foreground()) { "QA window not in foreground: $name" }
        // Never fall back to a display-wide capture. The window capture includes
        // child SurfaceControls, unlike drawing just the Compose view hierarchy.
        val image = if (Build.VERSION.SDK_INT >= 34) {
            try {
                runner.uiAutomation?.takeScreenshot(activity.window)
            } catch (e: RuntimeException) {
                report("Window capture unavailable: ${e.javaClass.simpleName}")
                null
            }
        } else null
        if (image == null) {
            if (foreground()) {
                report("READY $name for 2200ms")
                SystemClock.sleep(2200)
            }
            return
        }
        try {
            check(foreground()) { "QA lost focus during $name" }
            File(directory, "$name.png").outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            report("$name.png ${image.width}x${image.height}")
        } finally {
            image.recycle()
        }
    }

    private fun awaitTable() {
        val activity = compose.activity
        game = compose.runOnUiThread { ViewModelProvider(activity)[Game::class.java] }
        report("cache/$token seed=$seed step=$middle")
        awaitState { it.step == middle && it.board?.needsPlayer() == true && !it.auto }
        val menu = hasContentDescription("菜单")
        compose.waitUntil(15_000) { exists(menu) && !exists(hasText("正在准备牌桌", substring = true)) }
    }

    @Test
    fun aim() {
        awaitTable()
        val slot = checkNotNull(discardSlot(checkNotNull(game.state.value.board)))
        val tile = hasTestTag("hand-$slot") and isEnabled()
        compose.waitUntil(10_000) { exists(tile) }
        // The tile's accessibility bounds follow the lift. Retrace the gesture
        // in the original root coordinates even after the surface has redrawn.
        val rect = compose.onNode(tile).fetchSemanticsNode().boundsInRoot
        fun point(i: Int) = rect.center - Offset(0f, rect.height * .15f * i)
        val root = compose.onRoot()
        root.performTouchInput {
            down(point(0))
            for (i in 1..8) moveTo(point(i), 20L)
        }
        try {
            capture("09-aim")
        } finally {
            root.performTouchInput {
                for (i in 7 downTo 0) moveTo(point(i), 20L)
                advanceEventTime(24L)
                up()
            }
        }
        capture("10-cancel")
        check(game.state.value.step == middle) { "Pullback submitted a discard" }
    }

    @Test
    fun showHand() {
        awaitTable()
        if (!reviewOnly) {
            capture("01-table", 900)
            tap(hasContentDescription("菜单"))
            capture("02-menu")
            tap(hasTestTag("menu-library"))
            awaitState { it.library != null }
            capture("03-library")
        }

        // Neither the library nor the pending human decision runs a turn timer.
        // Keep the same review timeline in both tours.
        runBlocking { save(middle, hand.size) }
        game.replayAt(id, middle)
        awaitState { it.review?.current?.step == middle && it.replay?.frame?.step == middle && !it.reviewHints }
        capture("04-blind")
        check(!exists(hasTestTag("review-policy")))
        tap(hasTestTag("review-hints"))
        awaitState { it.reviewHints && it.review?.advice != null && it.replay?.frame?.step == middle }
        val advice = checkNotNull(game.state.value.review?.advice)
        report("review step=$middle candidates=${advice.candidates.size} error=${advice.error}")
        capture("05-review")
        if (reviewOnly) return

        game.restore()
        awaitState { it.step == hand.size && it.board?.settled() == true }
        compose.waitUntil(10_000) { exists(hasTestTag("seat-scores")) }
        capture("06-scores", 3400)
        tap(hasText("结算明细"))
        compose.waitUntil(8_000) { exists(hasTestTag("result-summary")) }
        capture("07-details", 850)
        // Keep the next dealer from advancing while the native surface settles.
        compose.mainClock.autoAdvance = false
        try {
            game.next(checkNotNull(game.state.value.board))
            awaitState { it.step > hand.size && it.board?.settled() == false }
            repeat(6) { compose.mainClock.advanceTimeByFrame() }
            capture("08-next", 650)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}
