package dev.riichi.table

import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * Choreographer drives this test. No test recomposer, fake clock or external
 * input injection. Resolve and tap targets only inside our own focused view.
 */
@RunWith(AndroidJUnit4::class)
class LiveReviewTest {
    @get:Rule val foreground: TestRule = FixtureScreen()
    private val runner = InstrumentationRegistry.getInstrumentation()
    private lateinit var scene: ActivityScenario<MainActivity>
    private lateinit var game: Game

    private fun View.rootForTest(): ViewRootForTest? {
        if (this is ViewRootForTest) return this
        if (this is ViewGroup) for (i in 0 until childCount) {
            getChildAt(i).rootForTest()?.let { return it }
        }
        return null
    }

    private fun SemanticsNode.find(target: String): SemanticsNode? {
        if (!boundsInRoot.isEmpty && (config.getOrNull(SemanticsProperties.TestTag) == target ||
            config.getOrNull(SemanticsProperties.Text)?.any {
                if (target == "%") it.text.endsWith("%") else it.text == target
            } == true)) return this
        for (child in children) child.find(target)?.let { return it }
        return null
    }

    private fun await(tag: String, tap: Boolean = false, ready: (PlayState) -> Boolean = { true }) {
        val end = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < end) {
            var found = false
            scene.onActivity { activity ->
                check(activity.packageName == "dev.riichi.table.qa")
                val state = game.state.value
                check(state.error == null) { state.error.orEmpty() }
                if (!activity.hasWindowFocus() || state.working || !ready(state)) return@onActivity
                val root = activity.window.decorView.rootForTest() ?: return@onActivity
                val node = root.semanticsOwner.rootSemanticsNode.find(tag) ?: return@onActivity
                if (node.config.contains(SemanticsProperties.Disabled)) return@onActivity
                found = true
                if (!tap) return@onActivity
                val (x, y) = node.boundsInRoot.center
                val view = root.view
                check(view.isShown && x in 0f..view.width.toFloat() && y in 0f..view.height.toFloat())
                val now = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x, y, 0)
                    try {
                        check(view.dispatchTouchEvent(event)) { "No handler for $tag" }
                    } finally {
                        event.recycle()
                    }
                }
            }
            if (found) {
                if (tap) SystemClock.sleep(120)
                return
            }
            SystemClock.sleep(30)
        }
        val review = game.state.value.review
        error("Missing $tag on live clock, choice=${review?.index} hints=${review?.hintsVisible} " +
            "advice=${review?.advice?.candidates?.size}")
    }

    @Test
    fun firstSlotAfterSettlementAndRecreation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("fixture") == "true")
        val context = runner.targetContext
        check(BuildConfig.DEBUG && context.packageName == "dev.riichi.table.qa" && Game.fixtureDb == null)
        val db = "live-review-${UUID.randomUUID()}.db"
        Game.fixtureDb = db
        try {
            val journal = Journal(context, db)
            try {
                runBlocking {
                    MatchRules().use { rules ->
                        var board = rules.open(42)
                        val id = journal.start(42, board)
                        var step = 0
                        while (!board.settled()) {
                            check(step < 180)
                            val moves = List(4) { board.getJSONArray("fallback").getInt(it) }
                            val choice = if (board.needsPlayer()) moves[0] else -1
                            val next = rules.advance(moves)
                            journal.commit(id, step, moves, board, choice, step == 0, next.getBoolean("done"), next)
                            board = next
                            step++
                        }
                    }
                }
            } finally {
                journal.close()
            }
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                scene = activity
                scene.onActivity { game = ViewModelProvider(it)[Game::class.java] }
                await("回放与复盘", tap = true) { it.hasDecisions && it.board?.settled() == true }
                repeat(4) { attempt ->
                    await("replay-unit-hand", tap = true) { it.review?.index == 0 }
                    await("replay-next-decision", tap = true) { !it.reviewHints && it.review?.index == 0 }
                    await("replay-prev-decision", tap = true) { it.review?.index == 1 }
                    await("review-hints") {
                        it.review?.index == 0 && it.review?.advice == null && it.replay?.frame?.step == 0
                    }
                    val start = SystemClock.uptimeMillis()
                    await("review-hints", tap = true) { !it.reviewHints }
                    await("review-policy") { it.reviewHints && it.review?.advice?.candidates?.isNotEmpty() == true }
                    if (attempt == 1) scene.recreate()
                    if (attempt == 2) {
                        // A locked tablet can stop this Activity rather than
                        // leaving it partially visible. Exercise a full stop.
                        scene.moveToState(Lifecycle.State.CREATED)
                        scene.moveToState(Lifecycle.State.RESUMED)
                        await("review-policy") { it.reviewHints && it.review?.index == 0 }
                        scene.onActivity { table ->
                            assertSame(game, ViewModelProvider(table)[Game::class.java])
                        }
                    }
                    await("review-hand-0", tap = true) { it.reviewHints && it.review?.index == 0 }
                    await("review-outs-active")
                    await("review-policy-tab", tap = true)
                    await("%") { state ->
                        state.reviewHints && state.review?.let { it.hintsVisible && it.advice?.candidates?.isNotEmpty() == true } == true
                    }
                    await("review-policy")
                    val elapsed = SystemClock.uptimeMillis() - start
                    assertEquals(0, game.state.value.review!!.current.step)
                    runner.sendStatus(2, Bundle().apply {
                        putString("stream", "\nliveReview=$attempt shownWithinMs=$elapsed\n")
                    })
                    if (attempt == 0 && InstrumentationRegistry.getArguments().getString("capture") == "true") {
                        SystemClock.sleep(2200)
                    }
                    await("review-hints", tap = true) { it.reviewHints }
                    await("review-hints") { !it.reviewHints && it.review?.advice == null }
                }
                await("replay-return", tap = true)
                await("回放与复盘") { !it.viewing && it.board?.settled() == true }
            }
        } finally {
            Game.fixtureDb = null
            context.deleteDatabase(db)
        }
    }
}
