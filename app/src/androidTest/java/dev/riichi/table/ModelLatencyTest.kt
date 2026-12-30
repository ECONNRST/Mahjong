package dev.riichi.table

import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// Save a legal discard decision with substantial history. Decline optional
// wins and riichi before the sample so the opening hand stays interactive.
internal suspend fun makeReviewSample(rules: MatchRules, journal: Journal): Decision {
    val id = journal.start(42L)
    var board = rules.open(42L)
    for (step in 0 until 120) {
        check(!board.settled()) { "Hand ended before the sample" }
        val choices = List(4) { seat ->
            val legal = board.actions(seat)
            val fallback = board.getJSONArray("fallback").getInt(seat)
            fun type(i: Int) = legal.optJSONObject(i)?.optString("type")
            if (fallback < 0 || type(fallback) == "dahai" || type(fallback) == "none") fallback
            else (0 until legal.length()).firstOrNull {
                type(it) == "none" || type(it) == "dahai"
            } ?: fallback
        }
        val record = board.actions().length() > 1
        val target = record && board.eventsFor(0).length() in 45..90 &&
            board.actions().getJSONObject(choices[0]).getString("type") == "dahai"
        val after = rules.advance(choices)
        journal.commit(id, step, choices, board, if (record) choices[0] else -1, false, after.getBoolean("done"))
        if (target) return journal.decisions(id).last()
        board = after
    }
    error("No seat-zero decision with 45–90 events")
}

@RunWith(AndroidJUnit4::class)
class ModelLatencyTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext

    private fun report(line: String) {
        Log.i("ModelLatencyTest", line)
        runner.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
    }

    private fun ms(ns: Double) = String.format(Locale.ROOT, "%.2fms", ns / 1_000_000)
    private fun label(mode: Int) = when (mode) {
        0 -> "auto"
        1 -> "serial"
        else -> "parallel"
    }

    private fun benchmark(ai: Ai, decision: Decision) {
        val events = decision.board.eventsFor(0)
        val legal = decision.board.actions()
        report("seed=42 step=${decision.step} seat=0 events=${events.length()} legal=${legal.length()}")

        // Include the first real review, before worker creation or model warm-up.
        assertTrue(ai.configureGemm(0))
        val coldStart = System.nanoTime()
        val cold = ai.review(events, legal) { true }
        report("auto first review ${ms((System.nanoTime() - coldStart).toDouble())}")

        // Mode 3 executes both implementations and compares each matrix.
        // This doubles as untimed warm-up of the model and worker.
        assertTrue("GEMM verification unavailable", ai.configureGemm(3))
        val reference = ai.review(events, legal) { true }
        assertNull(reference.error)
        assertEquals("First automatic review differs", reference, cold)
        assertTrue(reference.index in 0 until legal.length() && reference.candidates.isNotEmpty())
        report("GEMM matrix verification passed, policy index=${reference.index}")

        val samples = (0..2).associateWith { mutableListOf<Long>() }
        // Equal mean trial position for all modes; forced modes retain ABBA BAAB.
        val order = listOf(0, 1, 2, 2, 1, 0, 2, 0, 1, 1, 0, 2)
        for ((i, mode) in order.withIndex()) {
            // Reset the review prefix even on consecutive runs in the same mode.
            // Only the review call itself belongs inside the timing interval.
            assertTrue("GEMM mode $mode unavailable", ai.configureGemm(mode))
            var polls = 0
            val checkpoints = LongArray(14)
            val start = System.nanoTime()
            val result = ai.review(events, legal) {
                if (polls < checkpoints.size) checkpoints[polls] = System.nanoTime()
                polls++
                true
            }
            val elapsed = System.nanoTime() - start
            report("trial=${i + 1} ${label(mode)} ${ms(elapsed.toDouble())} polls=$polls")
            if (mode == 0) report("auto checkpoint intervals " +
                (3 until minOf(polls, checkpoints.size)).joinToString { ms((checkpoints[it] - checkpoints[it - 1]).toDouble()) })
            assertTrue("Unexpected prefix cache hit", polls > 4)
            assertEquals("Policy mismatch in trial ${i + 1}", reference, result)
            samples.getValue(mode).add(elapsed)
        }
        for ((mode, times) in samples) {
            val sorted = times.sorted()
            val median = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2.0
            report("${label(mode)} n=${times.size} p50=${ms(median)} " +
                "max=${ms(sorted.last().toDouble())} mean=${ms(times.average())}")
        }

        // Stop while the automatic trial is in progress. The live seat
        // has its own cache; the next full review must also rebuild cleanly.
        assertTrue(ai.configureGemm(0))
        val live = ai.choose(0, events, legal)
        assertEquals(reference, live)
        var trialPolls = 0
        val cancelled = runCatching { ai.review(events, legal) { ++trialPolls < 6 } }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals(6, trialPolls)
        assertEquals(live, ai.choose(0, events, legal))
        assertEquals(reference, ai.review(events, legal) { true })
        report("Interrupted auto trial, live policy and cold retry OK")

        for (mode in samples.keys) {
            assertTrue(ai.configureGemm(mode))
            var polls = 0
            var chunkStart = 0L
            // Allow one chunk, then cancel at the next native checkpoint.
            val stopped = runCatching {
                ai.review(events, legal) {
                    if (++polls == 3) chunkStart = System.nanoTime()
                    polls < 4
                }
            }
            val end = System.nanoTime()
            assertTrue(stopped.exceptionOrNull() is CancellationException)
            assertEquals(4, polls)
            report("${label(mode)} first chunk through cancellation=${ms((end - chunkStart).toDouble())}")
        }
    }

    @Test
    fun coldReviewGemm() = runBlocking {
        check(BuildConfig.DEBUG && context.packageName.endsWith(".qa"))
        val name = "latency-${UUID.randomUUID()}.db"
        val journal = Journal(context, name)
        val rules = MatchRules()
        val ai = Ai(context)
        try {
            val decision = makeReviewSample(rules, journal)
            assertNull(ai.init())
            try {
                benchmark(ai, decision)
            } finally {
                assertTrue("Could not restore default GEMM", ai.configureGemm(0))
            }
        } finally {
            ai.close()
            rules.close()
            journal.close()
            context.deleteDatabase(name)
        }
    }
}
