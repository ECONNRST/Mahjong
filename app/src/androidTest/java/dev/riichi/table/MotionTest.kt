package dev.riichi.table

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** Run with -e fixture true -e class dev.riichi.table.MotionTest while recording the QA app. */
@RunWith(AndroidJUnit4::class)
class MotionTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val database = "motion-${UUID.randomUUID()}.db"
    private lateinit var game: Game
    private val ui get() = game.state.value
    private var start = 0L
    private var lastStep = -1

    private val fixture = object : ExternalResource() {
        private var previousFast = true

        override fun before() {
            assumeTrue(InstrumentationRegistry.getArguments().getString("fixture") == "true")
            check(BuildConfig.DEBUG && runner.targetContext.packageName.endsWith(".qa"))
            check(Game.fixtureDb == null)
            previousFast = Game.fixtureFast
            Game.fixtureFast = false
            Game.fixtureDb = database
            start = SystemClock.elapsedRealtime()
        }

        override fun after() {
            Game.fixtureDb = null
            Game.fixtureFast = previousFast
            runner.targetContext.deleteDatabase(database)
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(fixture).around(FixtureScreen()).around(compose)

    private fun report(event: String) {
        val now = SystemClock.elapsedRealtime()
        val line = "Motion +${now - start}ms elapsed=$now step=${ui.step} $event"
        Log.i("MotionTest", line)
        runner.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
    }

    // Let the renderer and Compose progress together. Automatic virtual time
    // would skip delays between AI actions and race the recorded surface.
    private fun frame() {
        val target = SystemClock.uptimeMillis() + 16
        compose.mainClock.advanceTimeByFrame()
        val state = ui
        val board = state.board
        if (state.step != lastStep && board != null) {
            lastStep = state.step
            val events = board.eventsFor(0)
            val event = events.optJSONObject(events.length() - 1)
            Log.i("MotionTest", "Motion +${SystemClock.elapsedRealtime() - start}ms step=$lastStep " +
                "event=${event?.optString("type")} actor=${event?.optInt("actor", -1)}")
        }
        val remaining = target - SystemClock.uptimeMillis()
        if (remaining > 0) SystemClock.sleep(remaining)
    }

    private fun hold(ms: Long = 450) {
        val until = compose.mainClock.currentTime + ms
        while (compose.mainClock.currentTime < until) frame()
    }

    private fun await(label: String, timeout: Long = 15_000, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeout
        while (!ready()) {
            check(ui.error == null) { "Waiting for $label failed: ${ui.error}" }
            check(SystemClock.uptimeMillis() < end) { "Timeout waiting for $label at step ${ui.step}" }
            frame()
        }
    }

    private fun exists(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun tap(matcher: SemanticsMatcher) {
        val target = matcher and isEnabled()
        val activity = compose.activity
        await(target.description) { compose.runOnUiThread { activity.hasWindowFocus() } && exists(target) }
        compose.onAllNodes(target)[0].assertIsDisplayed().performTouchInput { click() }
        hold(100)
    }

    private fun tap(text: String) = tap(hasText(text))
    private fun slot(i: Int) = hasTestTag("hand-$i")

    private fun select(index: Int) {
        tap(slot(index))
        await("selected slot $index") { exists(slot(index) and isSelected()) }
        report("selected slot=$index")
        hold(350)
    }

    private fun actions(board: JSONObject): List<JSONObject> {
        val legal = board.actions()
        return List(legal.length()) { legal.getJSONObject(it) }
    }

    private fun slots(board: JSONObject) = actions(board)
        .filter { it.getString("type") == "dahai" }.map { it.getInt("index") }.sorted()

    private fun options() {
        tap(hasContentDescription("菜单"))
        val initial = ui
        hold()
        for ((tag, enabled) in listOf<Pair<String, (PlayState) -> Boolean>>(
            "option-sound" to { state: PlayState -> state.sound },
            "option-motion" to { state: PlayState -> state.motion }
        )) {
            val original = enabled(initial)
            if (tag == "option-motion") tap(hasTestTag("menu-settings"))
            for (value in listOf(!original, original)) {
                tap(hasTestTag(tag))
                await("$tag=$value") { enabled(ui) == value }
                report("$tag=$value")
                hold()
            }
        }
        tap(hasTestTag("home-settings-back"))
        tap(hasTestTag("menu-continue"))
        hold()
        assertEquals(initial.sound, ui.sound)
        assertEquals(initial.motion, ui.motion)
    }

    private fun manualPlay() {
        val opening = checkNotNull(ui.board)
        val rack = slots(opening)
        val first = rack.first()
        val second = rack[rack.size / 2]
        select(first)
        select(second)
        assertFalse(exists(slot(first) and isSelected()))
        compose.onRoot().performTouchInput { click(center) }
        await("clear selection") { exists(slot(second)) && !exists(slot(second) and isSelected()) }
        assertEquals(0, ui.step)
        report("selection cleared")
        hold()
        options()
        tap(hasContentDescription("添加书签"))
        await("bookmark") { ui.marked }
        select(second)
        tap(slot(second))
        await("opening discard") { ui.step > 0 }
        report("opening discard slot=$second")

        var discards = 1
        var called = false
        while (true) {
            await("player turn or settlement", 45_000) {
                !ui.working && ui.board?.let { it.needsPlayer() || it.settled() } == true
            }
            val board = checkNotNull(ui.board)
            if (board.settled()) break
            val before = ui.step
            val options = actions(board)
            val call = options.firstOrNull { it.optString("type") in setOf("chi", "pon", "daiminkan") }
            val playable = slots(board)
            when {
                call != null && !called -> {
                    val title = when (call.getString("type")) {
                        "chi" -> "吃"
                        "pon" -> "碰"
                        else -> "明杠"
                    }
                    val button = hasContentDescription(title, substring = true)
                    await("call and pass") { exists(button) && exists(hasContentDescription("过")) }
                    report("call offered $title")
                    hold(1000)
                    tap(button)
                    called = true
                }
                discards >= 5 || (called && discards >= 3) -> break
                playable.isNotEmpty() -> {
                    val index = if (discards % 2 == 1) playable.last() else playable.first()
                    select(index)
                    tap(slot(index))
                    discards++
                }
                options.any { it.optString("type") == "none" } -> tap(hasContentDescription("过"))
                else -> break
            }
            await("manual action") { ui.step > before }
            report("manual discards=$discards called=$called")
        }
        if (!called) report("SKIP no call offered during manual turns")
        assertTrue("Expected multiple manual discards", discards >= 2)
    }

    private fun settle() {
        if (ui.board?.settled() != true) {
            tap(hasContentDescription("菜单"))
            hold()
            tap(hasTestTag("assist-auto"))
            tap(hasTestTag("menu-continue"))
            await("autoplay") { ui.auto || ui.board?.settled() == true }
            report("autoplay")
        }
        await("settlement", 150_000) { ui.board?.settled() == true && !ui.working }
        await("result panel") { exists(hasText("回放与复盘")) }
        assertFalse(ui.auto)
        report("settled")
        hold(4800)
    }

    private fun review() {
        tap("回放与复盘")
        await("unified replay with hints off") { exists(hasTestTag("review-hints")) && !ui.reviewHints }
        val review = checkNotNull(ui.review)
        assertTrue(review.current.marked)
        assertEquals(0, review.index)
        val opening = review.current.board
        val rack = slots(opening)
        assertEquals(rack[rack.size / 2], opening.actions().getJSONObject(review.current.selected).getInt("index"))
        assertFalse(exists(hasText("Miai 偏好")))
        report("replay with hints off")
        hold()
        tap(hasTestTag("replay-unit-hand"))
        tap(hasTestTag("replay-next-decision"))
        await("next decision") { ui.review?.index == 1 }
        hold()
        tap(hasTestTag("replay-prev-decision"))
        await("first decision") { ui.review?.index == 0 }
        hold()
        tap(hasTestTag("review-hints"))
        await("Miai review", 30_000) { ui.review?.advice != null }
        val advice = checkNotNull(ui.review?.advice)
        check(advice.error == null && advice.candidates.isNotEmpty()) { "Review failed: ${advice.error}" }
        // A successful inference is insufficient. The probability needs to
        // be visible inside the policy list, including after seeking away
        // and returning to the same bookmarked decision.
        tap(hasTestTag("review-policy-tab"))
        val percentage = hasText("%", substring = true)
        val policy = percentage and hasAnyAncestor(hasTestTag("review-policy"))
        val visible = compose.onAllNodes(policy, useUnmergedTree = true)
        try {
            await("probability") { visible.fetchSemanticsNodes().isNotEmpty() && visible[0].isDisplayed() }
            visible[0].assertIsDisplayed()
        } catch (failure: Throwable) {
            val state = ui.review
            val activity = compose.activity
            val window = compose.runOnUiThread {
                val collected = game.fixtureUiState?.value?.review
                "${activity.lifecycle.currentState}/focused=${activity.hasWindowFocus()} " +
                    "collected=${collected?.index}/${collected?.hintsVisible}/${collected?.advice?.candidates?.size}"
            }
            val panels = listOf("review-hints", "review-policy", "review-compare",
                "review-hand-0", "replay-timeline", "review-policy-tab")
                .filter { exists(hasTestTag(it)) }
            report("review state=$window reviewIndex=${state?.index} hints=${state?.hintsVisible} " +
                "candidates=${state?.advice?.candidates?.size} panels=$panels " +
                "rendered=${game.fixtureVisibleReview} merged=${exists(percentage)} " +
                "unmerged=${visible.fetchSemanticsNodes().size}")
            throw failure
        }
        report("review policy")
        hold(1200)
        tap(hasTestTag("replay-return"))
        await("return to settlement") { !ui.viewing && exists(hasText("回放与复盘")) }
        hold()
        val previous = ui
        if (previous.board!!.getBoolean("done")) {
            tap("新开对局")
            tap(hasTestTag("lan-create"))
            confirmAiRoom { tap(hasTestTag(it)) }
        } else tap("下一局")
        await("new hand") {
            !ui.working && ui.board?.settled() == false && (ui.id != previous.id || ui.step > previous.step)
        }
        report("new hand")
        hold(3500)
    }

    @Test
    fun playAndReview() {
        compose.mainClock.autoAdvance = false
        try {
            val activity = compose.activity
            runner.runOnMainSync { game = ViewModelProvider(activity)[Game::class.java] }
            await("opening hand", 60_000) {
                val first = ui.board?.let(::slots)?.firstOrNull()
                first != null && !ui.working && exists(slot(first))
            }
            report("opening seed=42 fast=${ui.fast} motion=${ui.motion} sound=${ui.sound}")
            hold(1200)
            manualPlay()
            settle()
            review()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}
