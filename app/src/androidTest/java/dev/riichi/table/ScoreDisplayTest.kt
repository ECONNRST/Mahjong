package dev.riichi.table

import android.animation.ValueAnimator
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** -e fixture true [-e seed 42] [-e outcome tsumo|ron|draw] [-e aspect 2.22] */
@RunWith(AndroidJUnit4::class)
class ScoreDisplayTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val aspect = args.getString("aspect", "0").toFloat()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val database = "score-display-${UUID.randomUUID()}.db"
    private lateinit var settlement: JSONObject
    private lateinit var nextDeal: JSONObject
    private lateinit var game: Game
    private var steps = 0

    private fun report(event: String) {
        val line = "ScoreDisplay elapsed=${SystemClock.elapsedRealtime()} $event"
        Log.i("ScoreDisplayTest", line)
        runner.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
    }

    private val fixture = object : ExternalResource() {
        private var previousFast = true

        override fun before() {
            assumeTrue(args.getString("fixture") == "true")
            check(BuildConfig.DEBUG && runner.targetContext.packageName.endsWith(".qa"))
            check(Game.fixtureDb == null)
            require(aspect.isFinite() && aspect >= 0f)
            check(ValueAnimator.areAnimatorsEnabled()) { "Enable system animations to verify skip and replay" }
            val rules = MatchRules()
            val journal = Journal(runner.targetContext, database)
            var prepared = false
            try {
                runBlocking { prepare(rules, journal) }
                prepared = true
            } finally {
                rules.close()
                journal.close()
                if (!prepared) runner.targetContext.deleteDatabase(database)
            }
            previousFast = Game.fixtureFast
            runner.runOnMainSync { Game.fixtureAspect = aspect }
            Game.fixtureFast = false
            Game.fixtureDb = database
        }

        override fun after() {
            runner.runOnMainSync { Game.fixtureAspect = 0f }
            Game.fixtureDb = null
            Game.fixtureFast = previousFast
            runner.targetContext.deleteDatabase(database)
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(fixture).around(FixtureScreen()).around(compose)

    private data class Batch(val choices: List<Int>, val decision: JSONObject?)

    private suspend fun prepare(rules: MatchRules, journal: Journal) {
        val start = args.getString("seed", "42").toLong()
        val outcome = args.getString("outcome", "any")
        require(start >= 0 && outcome in listOf("any", "tsumo", "ron", "draw"))
        val attempts = if (outcome == "any") 1 else 24
        repeat(attempts) { offset ->
            val seed = Math.addExact(start, offset.toLong())
            var board = rules.open(seed)
            val batches = mutableListOf<Batch>()
            while (!board.settled()) {
                check(batches.size < 512) { "Hand did not settle for seed=$seed" }
                val fallback = board.getJSONArray("fallback")
                val choices = List(4) { fallback.getInt(it) }
                batches.add(Batch(choices, if (board.needsPlayer()) board.forPlayer() else null))
                board = rules.advance(choices)
            }
            val result = board.getJSONObject("result")
            val win = result.getJSONArray("wins").optJSONObject(0)
            val kind = when {
                win == null -> "draw"
                win.getInt("actor") == win.getInt("target") -> "tsumo"
                else -> "ron"
            }
            if (outcome != "any" && outcome != kind) return@repeat
            check(!board.getBoolean("done")) { "Choose a non-final opening hand to test next deal" }
            val id = journal.start(seed)
            batches.forEachIndexed { step, batch ->
                journal.commit(id, step, batch.choices, batch.decision ?: JSONObject(),
                    if (batch.decision == null) -1 else batch.choices[0], false, false)
            }
            steps = batches.size
            report("seed=$seed outcome=$kind steps=$steps scores=${result.getJSONArray("scores")} " +
                "deltas=${result.getJSONArray("deltas")}")
            settlement = board.forPlayer()
            nextDeal = rules.advance(emptyList()).forPlayer()
            return
        }
        error("No $outcome opening hand in $attempts seeds starting at $start")
    }

    // Pace Compose animation time with the recording instead of draining the
    // entire transition in the first automatic waitForIdle.
    private fun frame() {
        val next = SystemClock.uptimeMillis() + 16
        compose.mainClock.advanceTimeByFrame()
        val remaining = next - SystemClock.uptimeMillis()
        if (remaining > 0) SystemClock.sleep(remaining)
    }

    private fun hold(ms: Long) {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) frame()
    }

    private fun await(label: String, timeout: Long = 10_000, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeout
        while (!ready()) {
            check(game.state.value.error == null) { game.state.value.error.orEmpty() }
            check(SystemClock.uptimeMillis() < end) { "Timeout waiting for $label" }
            frame()
        }
    }

    private fun exists(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun tap(text: String) = tap(hasText(text))

    private fun tap(target: SemanticsMatcher) {
        compose.onNode(target).assertIsDisplayed().performTouchInput { click() }
        frame()
    }

    private fun verifyLedger() {
        val ui = game.state.value
        val result = settlement.getJSONObject("result")
        assertEquals(steps, ui.step)
        assertEquals(result.toString(), checkNotNull(ui.board).getJSONObject("result").toString())
        fun summary(text: String) {
            compose.onNode(hasTestTag("result-summary") and hasContentDescription(text, substring = true))
                .assertIsDisplayed()
        }
        fun points(value: Int) = String.format(Locale.US, "%,d", value)
        val win = result.getJSONArray("wins").optJSONObject(0)
        if (win == null) {
            summary(result.getString("reason").ifEmpty { "流局" })
        } else {
            val actor = win.getInt("actor")
            val pot = win.getInt("deposits")
            summary(if (actor == win.getInt("target")) "自摸" else "荣和")
            summary("和牌点 ${points(win.getJSONArray("deltas").getInt(actor) - pot)} 点")
            if (pot > 0) summary("供托 ${points(pot)} 点")
        }
        verifyScores(bySeat = false)
    }

    private fun verifyScores(bySeat: Boolean) {
        val result = settlement.getJSONObject("result")
        val scores = result.getJSONArray("scores")
        val deltas = result.getJSONArray("deltas")
        val before = result.getJSONArray("before")
        val dealer = settlement.getInt("oya")
        val order = (0..3).sortedByDescending { scores.getInt(it) }
        val opening = (0..3).sortedByDescending { before.getInt(it) }
        order.forEachIndexed { rank, seat ->
            val wind = "东南西北"[(seat - dealer + 4) % 4]
            val name = listOf("自家", "Miai 下家", "Miai 对家", "Miai 上家")[seat]
            val delta = deltas.getInt(seat)
            val change = if (delta > 0) "+$delta" else delta.toString()
            val final = scores.getInt(seat)
            assertEquals(before.getInt(seat) + delta, final)
            val paid = result.getJSONArray("riichiPaid").getInt(seat)
            val prefix = if (bySeat) "${"下右上左"[seat]}方，" else ""
            val oldRank = opening.indexOf(seat)
            val movement = if (bySeat && oldRank != rank) "，从第${oldRank + 1}名到第${rank + 1}名" else ""
            val text = "${prefix}第${rank + 1}名，${wind}家 $name，开局持点 ${before.getInt(seat)}，本局净变动 $change，结算持点 $final" +
                movement + if (paid > 0) "，立直支出 $paid" else ""
            val score = hasContentDescription(text, substring = true)
            compose.onNode(if (bySeat) hasTestTag("seat-scores") and score else score).assertIsDisplayed()
            report(text)
        }
    }

    @Test
    fun restoreSkipReplayAndContinue() {
        compose.mainClock.autoAdvance = false
        try {
            val activity = compose.activity
            game = compose.runOnUiThread { ViewModelProvider(activity)[Game::class.java] }
            val skip = hasText("跳过")
            val replayLabel = "重看结算"
            val replay = hasText(replayLabel)
            val seats = hasTestTag("seat-scores")
            await("restored result", 60_000) {
                game.state.value.board?.settled() == true && (exists(skip) || exists(replay)) &&
                    !exists(hasText("正在准备牌桌", substring = true))
            }
            compose.onNode(seats).assertIsDisplayed()
            report("seat scores aspect=$aspect")
            if (!exists(skip)) tap(replayLabel)
            await("playing") { exists(skip) }
            hold(320)
            val beforeSkip = compose.mainClock.currentTime
            tap("跳过")
            await("skip completed") { exists(replay) && !exists(skip) }
            assertTrue("Skip waited for the normal animation", compose.mainClock.currentTime - beforeSkip < 500L)
            report("skipped")
            verifyScores(bySeat = true)
            hold(650)
            tap(replayLabel)
            await("replay started") { exists(skip) }
            report("replaying")
            hold(600)
            assertTrue("Replay did not stay active", exists(skip))
            hold(4900)
            await("replay completed") { exists(replay) && !exists(skip) }
            verifyScores(bySeat = true)
            tap("结算明细")
            await("details") { exists(hasTestTag("result-summary")) && !exists(seats) }
            verifyLedger()
            report("details")
            hold(2500)
            tap(hasTestTag("result-back") and hasContentDescription("返回座位图"))
            await("seats restored") { exists(seats) && !exists(hasTestTag("result-summary")) }
            verifyScores(bySeat = true)
            hold(400)
            val savedBoard = game.state.value.board
            tap("回放与复盘")
            await("view hand from its first frame") {
                game.state.value.replay?.frame?.step == 0 && exists(hasTestTag("replay-return"))
            }
            assertEquals(steps, game.state.value.replay!!.total)
            assertTrue(game.state.value.board === savedBoard)
            report("opened hand replay")
            // A directory jump temporarily displays a different step. It must
            // not expose a live advance action or lose the previous playhead.
            compose.runOnUiThread { game.replayResultAt(steps) }
            await("history details") { exists(hasText("历史结算")) && exists(hasTestTag("result-back")) }
            compose.onNode(seats).assertDoesNotExist()
            assertTrue(!exists(hasText("下一局")) && !exists(hasText("新开对局")))
            verifyLedger()
            tap(hasTestTag("result-back") and hasContentDescription("返回回放与复盘"))
            await("return to original replay step") {
                game.state.value.replay?.frame?.step == 0 && exists(hasTestTag("replay-return"))
            }
            tap(hasTestTag("replay-return"))
            await("original settlement restored") {
                !game.state.value.viewing && exists(seats) && exists(hasText("下一局"))
            }
            assertEquals(steps, game.state.value.step)
            assertTrue(game.state.value.board === savedBoard)
            assertTrue("Returning should not replay the result animation", exists(replay) && !exists(skip))
            tap("结算明细")
            await("details before study") { exists(hasTestTag("result-summary")) }
            tap("回放与复盘")
            await("study from the same hand") {
                game.state.value.replay?.frame?.step == 0 && exists(hasTestTag("replay-return"))
            }
            compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
            await("return to details without re-announcing") {
                !game.state.value.viewing && exists(hasTestTag("result-summary")) && !exists(seats)
            }
            verifyLedger()
            tap("下一局")
            // The rules can publish the next hand before the manual Compose clock
            // has drawn it. Wait for both the new board and the live controls.
            await("next deal on screen", 30_000) {
                val state = game.state.value
                !state.working && state.step > steps && state.board?.settled() == false &&
                    !exists(replay) && !exists(hasTestTag("result-summary")) &&
                    exists(hasContentDescription("菜单"))
            }
            val actual = checkNotNull(game.state.value.board)
            for (field in listOf("wind", "kyoku", "oya", "honba")) {
                assertEquals(field, nextDeal.getInt(field), actual.getInt(field))
            }
            assertTrue(!exists(hasText("下一局")))
            report("next deal kyoku=${actual.getInt("kyoku")} honba=${actual.getInt("honba")}")
            hold(1200)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}
