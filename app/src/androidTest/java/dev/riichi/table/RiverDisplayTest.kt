package dev.riichi.table

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

// Only the viewer calls. Calls add discards without drawing from the wall,
// and nobody removes a tile from the viewer's river. All four choices
// come from MatchRules, including pass on a win or an optional declaration.
internal fun longRiverChoice(board: JSONObject, seat: Int): Int {
    val legal = board.actions(seat)
    if (legal.length() == 0) return -1
    val actions = List(legal.length()) { legal.getJSONObject(it) }
    fun type(i: Int) = actions[i].getString("type")
    val melds = board.getJSONArray("players").getJSONObject(0).getJSONArray("melds")
    val calls = melds.length()
    // A pon from seat 1 saves three draws, seat 2 saves two and
    // seat 3 saves one. Reserve the first two calls for seats 1 and 2.
    val needCall = calls < 4
    val allowUpstream = calls >= 2
    if (seat == 0 && needCall) {
        for (from in 1..3) {
            if (from == 3 && !allowUpstream) continue
            actions.indices.firstOrNull { i ->
                (type(i) == "pon" || (from == 3 && type(i) == "chi")) &&
                    actions[i].optInt("target", -1) == from
            }?.let { return it }
        }
    }
    // Consider pass only after legal pon/chi, and never allow another
    // player to take a tile from the bottom river.
    actions.indices.firstOrNull { type(it) == "none" }?.let { return it }
    if (needCall) {
        val tiles = board.getJSONArray("hand")
        val hand = List(tiles.length()) { tiles.getString(it).removeSuffix("r") }
        fun tile(i: Int) = actions[i].getString("pai").removeSuffix("r")
        val discards = actions.indices.filter { type(it) == "dahai" }
        if (seat == 0) {
            // Preserve pairs for future calls. Prefer losing a singleton
            // honor, then an isolated edge tile.
            discards.minByOrNull { i ->
                val t = tile(i)
                val copies = hand.count { it == t }
                (if (copies == 2) 20 else 0) +
                    if (t.length == 1) 0 else minOf(t[0] - '0', '9' - t[0] + 1)
            }?.let { return it }
        } else if (seat != 3 || allowUpstream) {
            discards.firstOrNull { i -> hand.count { it == tile(i) } >= 2 }?.let { return it }
            if (seat == 3) {
                discards.firstOrNull { i ->
                    val t = tile(i)
                    if (t.length != 2) return@firstOrNull false
                    fun held(delta: Int) = "${t[0].digitToInt() + delta}${t[1]}" in hand
                    (held(-2) && held(-1)) || (held(-1) && held(1)) || (held(1) && held(2))
                }?.let { return it }
            }
        }
    }
    val fallback = board.getJSONArray("fallback").getInt(seat)
    if (fallback >= 0 && type(fallback) == "dahai") return fallback
    return actions.indices.firstOrNull { type(it) == "dahai" } ?: fallback
}

/** -e fixture true [-e aspect 2.22] [-e counts 12,13,18,19] */
@RunWith(AndroidJUnit4::class)
class RiverDisplayTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val database = "river-${UUID.randomUUID()}.db"
    private val aspect = args.getString("aspect", "0").toFloat()
    private val counts = args.getString("counts", "12,13,18,19").split(',')
        .map { it.trim().toInt() }.distinct().sorted()
    private val goal = maxOf(19, counts.last())
    private lateinit var journal: Journal
    private var id = 0L
    private var step = 0
    private var seed = 0L
    private data class Batch(val choices: List<Int>, val decision: JSONObject?)
    private val history = mutableListOf<Batch>()
    private val stops = mutableMapOf<Int, Int>()

    private var postDiscard: JSONObject? = null
    private val fixture = object : ExternalResource() {
        private var previousFast = true
        override fun before() {
            assumeTrue(args.getString("fixture") == "true")
            check(BuildConfig.DEBUG && runner.targetContext.packageName.endsWith(".qa"))
            check(Game.fixtureDb == null)
            require(aspect.isFinite() && aspect >= 0f && counts.all { it in 1..21 })
            val rules = MatchRules()
            journal = Journal(runner.targetContext, database)
            try {
                findHand(rules)
                runBlocking {
                    id = journal.start(seed)
                    saveThrough(counts.first())
                }
                runner.runOnMainSync { Game.fixtureAspect = aspect }
                previousFast = Game.fixtureFast
                Game.fixtureFast = false
                Game.fixtureDb = database
            } catch (failure: Throwable) {
                journal.close()
                runner.targetContext.deleteDatabase(database)
                throw failure
            } finally {
                rules.close()
            }
        }

        override fun after() {
            Game.fixtureDb = null
            Game.fixtureFast = previousFast
            runner.runOnMainSync { Game.fixtureAspect = 0f }
            journal.close()
            runner.targetContext.deleteDatabase(database)
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(fixture).around(FixtureScreen()).around(compose)

    private fun rivers(board: JSONObject) = List(4) {
        board.getJSONArray("players").getJSONObject(it).getJSONArray("river").length()
    }

    private fun findHand(rules: MatchRules) {
        // Pick the same long hand even when only one early breakpoint is requested.
        var backup: List<Batch>? = null
        var backupStops = emptyMap<Int, Int>()
        var backupSeed = 0L
        for (candidate in 1L..48L) {
            seed = candidate
            var board = rules.open(seed)
            history.clear()
            stops.clear()
            while (!board.settled() && history.size < 512) {
                val choices = List(4) { longRiverChoice(board, it) }
                val decision = if (board.needsPlayer()) board.forPlayer() else null
                history.add(Batch(choices, decision))
                if (decision != null && choices[0] >= 0 &&
                    decision.actions().getJSONObject(choices[0]).getString("type") == "dahai") {
                    val count = rivers(decision).first()
                    stops[count] = history.lastIndex
                    if (count >= goal && counts.all { it in stops }) {
                        postDiscard = null
                        return
                    }
                }
                board = rules.advance(choices)
                // Keep the actual post-discard state as a fallback if no
                // subsequent playable draw is possible before exhaustion.
                if (backup == null && !board.settled() && rivers(board).first() == goal &&
                    counts.all { it == goal || it in stops }) {
                    backup = history.toList()
                    backupSeed = seed
                    backupStops = stops + (goal to history.size)
                    postDiscard = board.forPlayer()
                }
            }
            val melds = board.getJSONArray("players").getJSONObject(0).getJSONArray("melds")
            val targets = List(melds.length()) { melds.getJSONObject(it).optInt("target", -1) }
            Log.i("RiverDisplayTest", "seed=$seed rivers=${rivers(board)} calls=$targets stops=${stops.keys}")
        }
        checkNotNull(backup) { "No legal hand reached viewer discard counts $counts" }
        seed = backupSeed
        history.clear()
        history.addAll(backup)
        stops.clear()
        stops.putAll(backupStops)
    }

    private suspend fun saveThrough(count: Int) {
        // Only append the engine-generated actions preceding this checkpoint.
        while (step < stops.getValue(count)) {
            val batch = history[step]
            journal.commit(id, step, batch.choices, batch.decision ?: JSONObject(),
                if (batch.decision != null) batch.choices[0] else -1, false, false)
            step++
        }
    }

    @Test
    fun inspectRiverRows() {
        if (postDiscard != null && counts.first() == goal) compose.mainClock.autoAdvance = false
        val activity = compose.activity
        val game = compose.runOnUiThread { ViewModelProvider(activity)[Game::class.java] }
        for (count in counts) {
            val freeze = postDiscard != null && count == goal
            if (freeze) compose.mainClock.autoAdvance = false
            if (count != counts.first()) {
                runBlocking { saveThrough(count) }
                game.restore()
            }
            val expected = if (freeze) checkNotNull(postDiscard) else checkNotNull(history[step].decision)
            val target = if (freeze) hasContentDescription("菜单") else {
                val slot = expected.actions().getJSONObject(history[step].choices[0]).getInt("index")
                hasTestTag("hand-$slot")
            }
            compose.waitUntil(60_000) {
                val ui = game.state.value
                check(ui.error == null) { ui.error.orEmpty() }
                ui.id == id && ui.step == step && !ui.working
            }
            // Leave the Compose timer paused on the real after-discard frame.
            // The native renderer runs on its own Choreographer.
            if (freeze) repeat(4) { compose.mainClock.advanceTimeByFrame() }
            compose.waitUntil(15_000) { compose.onAllNodes(target).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(target).assertIsDisplayed()
            val actual = checkNotNull(game.state.value.board)
            assertEquals(count, rivers(actual).first())
            assertEquals(expected.getJSONArray("players").toString(), actual.getJSONArray("players").toString())
            SystemClock.sleep(600)
            val line = "River elapsed=${SystemClock.elapsedRealtime()} seed=$seed aspect=$aspect " +
                "step=$step count=$count rivers=${rivers(actual)} left=${actual.getInt("left")} frozen=$freeze"
            Log.i("RiverDisplayTest", line)
            runner.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
            SystemClock.sleep(2500)
            assertEquals(step, game.state.value.step)
        }
    }
}
