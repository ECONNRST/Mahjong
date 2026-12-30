package dev.riichi.table

import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StatisticsPolicyTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private var maxError = 0.0

    private fun report(line: String) {
        Log.i("StatisticsPolicyTest", line)
        runner.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
    }

    private fun ms(ns: Long) = String.format(Locale.ROOT, "%.2fms", ns / 1_000_000.0)

    private class Point(val step: Int, board: JSONObject) {
        val events = board.eventsFor(0)
        val legal = board.actions()
        lateinit var reference: Advice
    }

    // Generate a short run of actual choices, including the pon/pass offer,
    // then the first declaration and its separately committed discard.
    private fun samples(): List<Point> = MatchRules().use { rules ->
        val points = mutableListOf<Point>()
        var board = rules.open(42)
        for (step in 0 until 300) {
            check(!board.getBoolean("done"))
            if (board.settled()) {
                board = rules.advance(emptyList())
                continue
            }
            val batch = List(4) { board.getJSONArray("fallback").getInt(it) }
            val reach = board.actions().optJSONObject(batch[0])?.getString("type") == "reach"
            if (reach || (points.size < 6 && board.actions().length() > 1)) points.add(Point(step, board))
            board = rules.advance(batch)
            if (reach) {
                val cut = Point(step + 1, board)
                assertEquals("reach", cut.events.getJSONObject(cut.events.length() - 1).getString("type"))
                assertEquals("dahai", cut.legal.getJSONObject(0).getString("type"))
                points.add(cut)
                return@use points
            }
        }
        error("No declaration in seed 42")
    }

    private fun verify(point: Point, answer: Advice) {
        val where = "step=${point.step} events=${point.events.length()}"
        val expected = point.reference
        assertNull(where, answer.error)
        assertEquals(where, expected.index, answer.index)
        assertEquals(where, expected.candidates.map { it.first }, answer.candidates.map { it.first })
        expected.candidates.zip(answer.candidates).forEach { (a, b) ->
            maxError = maxOf(maxError, abs(a.second - b.second))
            assertEquals(where, a.second, b.second, 1e-6)
        }
    }

    // A prefix hit has fewer cancellation checks than a replay. Compare
    // counts on identical inputs so eviction cannot hide behind equal moves.
    private fun foreground(ai: Ai, point: Point, review: Boolean): Int {
        var polls = 0
        val active = { polls++; true }
        val reply = if (review) ai.review(point.events, point.legal, active)
            else ai.choose(0, point.events, point.legal, active)
        verify(point, reply)
        return polls
    }

    private suspend fun statisticsChecks(ai: Ai, point: Point): Int {
        var polls = 0
        verify(point, ai.statistics(point.events, point.legal) { polls++; true })
        return polls
    }

    private suspend fun interrupt(ai: Ai, target: Point, live: Point) = coroutineScope {
        val ready = CompletableDeferred<Unit>()
        val running = AtomicBoolean(true)
        var polls = 0
        val worker = async(Dispatchers.Default) {
            try {
                ai.statistics(target.events, target.legal) {
                    val proceed = running.get()
                    // One check before encoding, then four per slice. Signal
                    // inside the lock just as the second native slice starts.
                    if (++polls == 7) ready.complete(Unit)
                    proceed
                }
                error("Statistics returned a policy after interruption")
            } catch (_: CancellationException) {
                System.nanoTime()
            } finally {
                ready.complete(Unit)
            }
        }
        ready.await()
        val request = System.nanoTime()
        running.set(false)
        val answer = ai.choose(0, live.events, live.legal)
        val foreground = System.nanoTime() - request
        val cancelled = worker.await() - request
        verify(live, answer)
        var retryPolls = 0
        val retry = System.nanoTime()
        val resumed = ai.statistics(target.events, target.legal) { retryPolls++; true }
        val elapsed = System.nanoTime() - retry
        verify(target, resumed)
        ai.clearStatistics()
        val coldPolls = statisticsChecks(ai, target)
        assertTrue("Interrupted prefix was lost", retryPolls < coldPolls)
        report("cancel to stop=${ms(cancelled)} polls=$polls foreground choose=${ms(foreground)} " +
            "resume step=${target.step} ${ms(elapsed)} polls=$retryPolls coldPolls=$coldPolls")
    }

    @Test
    fun incrementalPolicy() = runBlocking {
        check(BuildConfig.DEBUG && runner.targetContext.packageName.endsWith(".qa"))
        val points = samples()
        val ai = Ai(runner.targetContext)
        try {
            assertNull(ai.init(accelerated = false))
            assertTrue(ai.acceleration(false))
            assertEquals(0, ai.activeThreads())
            val start = System.nanoTime()
            for (point in points) {
                val answer = ai.review(point.events, point.legal) { true }
                assertNull(answer.error)
                assertTrue(answer.index in 0 until point.legal.length())
                point.reference = answer
            }
            assertTrue(points.last().reference.candidates.isNotEmpty())
            report("seed=42 serial review steps=${points.map { it.step }} total=${ms(System.nanoTime() - start)}")

            assertTrue(ai.acceleration(true))
            val live = points.first()
            val review = points[1]
            foreground(ai, live, false)
            foreground(ai, review, true)
            val liveHit = foreground(ai, live, false)
            val reviewHit = foreground(ai, review, true)
            val times = points.map { point ->
                val begin = System.nanoTime()
                val reply = ai.statistics(point.events, point.legal) { true }
                val elapsed = System.nanoTime() - begin
                verify(point, reply)
                elapsed
            }
            report("statistics threads=${ai.activeThreads()} events=${points.map { it.events.length() }} " +
                "times=${times.map(::ms)} total=${ms(times.sum())}")
            val cut = points.last()
            val statsHit = statisticsChecks(ai, cut)
            assertEquals(liveHit, foreground(ai, live, false))
            assertEquals(reviewHit, foreground(ai, review, true))
            assertEquals(statsHit, statisticsChecks(ai, cut))

            ai.clearStatistics()
            // Advance live to the next choice while cancelling the background job.
            interrupt(ai, points.first { it.events.length() >= 16 }, points[1])
            assertEquals(reviewHit, foreground(ai, review, true))
            val wrongSeat = MatchRules().use { it.open(42).eventsFor(1) }
            assertNotNull(ai.statistics(wrongSeat, live.legal) { true }.error)

            for (enabled in listOf(false, true)) {
                assertTrue(ai.acceleration(enabled))
                if (!enabled) assertEquals(0, ai.activeThreads())
                verify(review, ai.statistics(review.events, review.legal) { true })
                verify(live, ai.choose(0, live.events, live.legal))
            }
            report("Statistics parity OK maxProbabilityError=$maxError live and review prefixes retained")
        } finally {
            ai.close()
        }
    }
}
