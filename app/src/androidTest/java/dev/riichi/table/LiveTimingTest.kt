package dev.riichi.table

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Window
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Device-clock measurements. No synthetic Compose clock, sensor input or player database. */
@RunWith(AndroidJUnit4::class)
class LiveTimingTest {
    @get:Rule val foreground: TestRule = FixtureScreen()
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()

    private fun report(message: String) {
        runner.sendStatus(2, Bundle().apply { putString("stream", "\n$message\n") })
    }

    private fun Game.waitFor(predicate: (PlayState) -> Boolean) = runBlocking {
        withTimeout(120_000) {
            state.first {
                check(it.error == null) { it.error.orEmpty() }
                !it.working && predicate(it)
            }
        }
    }

    private fun fixture(home: Boolean, body: (ActivityScenario<MainActivity>, Game) -> Unit) {
        assumeTrue(args.getString("fixture") == "true")
        val context = runner.targetContext
        check(BuildConfig.DEBUG && context.packageName == "dev.riichi.table.qa")
        check(Game.fixtureDb == null && !Game.fixtureHome && GardenDebug.request == null)
        assumeTrue(ValueAnimator.areAnimatorsEnabled())
        val database = "live-clock-${UUID.randomUUID()}.db"
        var lifetime: Job? = null
        try {
            Game.fixtureDb = database
            Game.fixtureHome = home
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                lateinit var game: Game
                scene.onActivity {
                    game = ViewModelProvider(it)[Game::class.java]
                    lifetime = game.viewModelScope.coroutineContext.job
                }
                game.waitFor { it.board != null }
                game.sound(false) // Only this isolated in-memory test preference.
                game.waitFor { !it.sound }
                SystemClock.sleep(1100)
                scene.onActivity { check(it.hasWindowFocus()) }
                body(scene, game)
            }
        } finally {
            Game.fixtureDb = null
            Game.fixtureHome = false
            lifetime?.let { runBlocking { withTimeout(15_000) { it.join() } } }
            context.deleteDatabase(database)
        }
    }

    // Read just the open-air strip. Neither title, tea, table nor menu enters
    // this rectangle. The bitmap stays in memory and is never saved.
    private fun sample(window: Window, region: Rect): Bitmap {
        val bitmap = Bitmap.createBitmap(180, 250, Bitmap.Config.ARGB_8888)
        val result = AtomicInteger(-1)
        val done = CountDownLatch(1)
        runner.runOnMainSync {
            check(window.decorView.hasWindowFocus())
            PixelCopy.request(window, Rect(region), bitmap, {
                result.set(it)
                done.countDown()
            }, Handler(Looper.getMainLooper()))
        }
        check(done.await(3, TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS, result.get())
        return bitmap
    }

    @Test fun outdoorMotionAcrossMinute() = fixture(home = true) { scene, game ->
        lateinit var window: Window
        lateinit var region: Rect
        scene.onActivity {
            window = it.window
            val w = window.decorView.width
            val h = window.decorView.height
            val sceneSize = gardenCanvas(w, h)
            fun x(n: Float) = (w * .5f + (n - .5f) * sceneSize.width).roundToInt()
            fun y(n: Float) = (h * .5f + (n - .5f) * sceneSize.height).roundToInt()
            region = Rect(x(.494f), maxOf(y(.093f), 0), x(.612f), y(.481f))
        }
        check(game.startAtHome && game.state.value.motion)
        SystemClock.sleep(1800)
        val start = SystemClock.uptimeMillis()
        var previous = sample(window, region)
        var changed = 0
        var longestStill = 0
        var still = 0
        report("home active seed=42 motion=true injectedTilt=false")
        try {
            repeat(72) { index ->
                SystemClock.sleep((start + (index + 1) * 1000L - SystemClock.uptimeMillis()).coerceAtLeast(0L))
                val next = sample(window, region)
                if (next.sameAs(previous)) {
                    still++
                    longestStill = maxOf(still, longestStill)
                } else {
                    changed++
                    still = 0
                }
                previous.recycle()
                previous = next
                if ((index + 1) % 12 == 0) report("home seconds=${index + 1} outsideChanges=$changed longestStill=$longestStill")
            }
        } finally { previous.recycle() }
        assertTrue("outdoor movement changed on only $changed intervals", changed >= 67 && longestStill <= 2)
        assertEquals(0, game.state.value.step)
    }

    @Test fun manualPaceWithAndWithoutStatistics() {
        var baseline: String? = null
        // Mark the control as ineligible before the first manual input, then
        // use the same three opponents, waits and deterministic player moves.
        for (tracked in listOf(false, true)) {
            fixture(home = false) { scene, game ->
                if (!tracked) {
                    game.assist(AssistMode.Hint)
                    game.waitFor { it.assisted }
                    game.assist(AssistMode.Off)
                }
                var current = game.waitFor { it.assist == AssistMode.Off && it.step == 0 }
                assertTrue(current.fast && !current.simple && current.accelerated)
                assertEquals(tracked, !current.assisted)
                val moves = mutableListOf<Long>()
                var last = -1
                val started = SystemClock.uptimeMillis()
                while (true) {
                    current = game.waitFor {
                        it.step > last && it.board?.let { b -> b.settled() || b.needsPlayer() } == true
                    }
                    val board = checkNotNull(current.board)
                    if (board.settled()) break
                    val legal = board.actions()
                    fun action(type: String) = (0 until legal.length()).firstOrNull {
                        legal.getJSONObject(it).optString("type") == type
                    }
                    val slot = action("hora") ?: action("none") ?: action("dahai") ?: 0
                    check(current.assist == AssistMode.Off && current.liveHint == null)
                    last = current.step
                    SystemClock.sleep(if (moves.size % 3 == 1) 55L else 740L)
                    val start = SystemClock.uptimeMillis()
                    game.play(board, slot)
                    game.waitFor { it.step > last }
                    moves.add(SystemClock.uptimeMillis() - start)
                    check(moves.size <= 50)
                }
                val elapsed = SystemClock.uptimeMillis() - started
                scene.onActivity { check(it.hasWindowFocus()) }
                val board = checkNotNull(current.board).toString()
                if (baseline == null) baseline = board else assertEquals(baseline, board)
                val journal = Journal(runner.targetContext, checkNotNull(Game.fixtureDb))
                try {
                    val ledger = runBlocking { journal.countedGame(current.id)?.ledger }
                    if (tracked) {
                        val facts = checkNotNull(ledger)
                        assertEquals(1, facts.hands)
                        assertEquals(current.step, facts.through)
                        assertTrue(facts.compared > 0)
                        val tail = SystemClock.uptimeMillis()
                        val complete = runBlocking {
                            withTimeout(15_000) {
                                var row = facts
                                while (row.cursor != row.lastDecision) {
                                    kotlinx.coroutines.delay(20)
                                    row = checkNotNull(journal.countedGame(current.id)?.ledger)
                                }
                                row
                            }
                        }
                        val readyMs = SystemClock.uptimeMillis() - tail
                        val oracle = Ai(runner.targetContext)
                        try {
                            check(oracle.init() == null)
                            val decisions = runBlocking { journal.decisions(current.id) }
                            val expected = decisions.map {
                                if (it.onlyOneChoice()) Agreement.Single
                                else it.agreement(oracle.review(it.board.eventsFor(0), it.board.actions()) { true })
                            }
                            check(Agreement.Failed !in expected)
                            assertEquals(expected.sumOf { it.hit }, complete.hits)
                            assertEquals(expected.sumOf { it.counted }, complete.compared)
                        } finally { oracle.close() }
                        report("manual ledger=${facts.cursor}/${facts.lastDecision} " +
                            "ai=${complete.hits}/${complete.compared} extraWait=${readyMs}ms reviewParity=true")
                    } else check(ledger == null)
                } finally { journal.close() }
                val sorted = moves.sorted()
                report("manual tracked=$tracked seed=42 steps=${current.step} choices=${moves.size} " +
                    "toSettlement=${elapsed}ms inputP50=${sorted[(sorted.size - 1) / 2]}ms " +
                    "inputP95=${sorted[(sorted.size * 95 - 1) / 100]}ms")
            }
        }
    }

    @Test fun timedAutoplay() {
        var baseline: String? = null
        // Reverse the order for standard pace to reduce warm-device bias.
        for (fast in listOf(true, false)) {
            for (accelerated in listOf(!fast, fast)) {
                fixture(home = false) { scene, game ->
                    game.speed(fast)
                    game.acceleration(accelerated)
                    game.waitFor { it.fast == fast && it.accelerated == accelerated && it.step == 0 }
                    SystemClock.sleep(250)
                    scene.onActivity { check(it.hasWindowFocus()) }
                    val start = SystemClock.uptimeMillis()
                    val elapsed = mutableListOf<Long>()
                    var previous = start
                    var lastStep = 0
                    game.auto(true)
                    val result = game.waitFor {
                        if (it.step != lastStep) {
                            lastStep++
                            check(it.step == lastStep)
                            val stamp = SystemClock.uptimeMillis()
                            elapsed.add(stamp - previous)
                            previous = stamp
                        }
                        it.board?.settled() == true
                    }
                    scene.onActivity { check(it.hasWindowFocus()) }
                    val board = checkNotNull(result.board).toString()
                    if (baseline == null) baseline = board else assertEquals(baseline, board)
                    check(!result.auto && result.assisted && result.step == elapsed.size)
                    val sorted = elapsed.sorted()
                    fun p(n: Int) = sorted[(n * sorted.size - 1) / 100]
                    report("seed=42 fast=$fast accelerated=$accelerated steps=${result.step} " +
                        "toSettlement=${previous - start}ms p50=${p(50)}ms p95=${p(95)}ms max=${sorted.last()}ms")
                }
            }
        }
    }
}
