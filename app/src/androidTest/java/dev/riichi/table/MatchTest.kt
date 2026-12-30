package dev.riichi.table

import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MatchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun report(line: String) {
        Log.i("MatchTest", line)
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
    }

    private fun stats(samples: List<Long>): String {
        if (samples.isEmpty()) return "n=0"
        val sorted = samples.sorted()
        fun ms(percent: Int) = sorted[(percent * sorted.size - 1) / 100] / 1_000_000.0
        return String.format(Locale.ROOT, "n=%d p50=%.2fms p95=%.2fms", sorted.size, ms(50), ms(95))
    }

    private fun compare(expected: Advice, actual: Advice, where: String) {
        assertNull(where, actual.error)
        assertEquals(where, expected.index, actual.index)
        assertEquals(where, expected.candidates.map { it.first }, actual.candidates.map { it.first })
        expected.candidates.zip(actual.candidates).forEach { (a, b) ->
            assertEquals(where, a.second, b.second, 1e-6)
        }
    }

    // Optional second pass: am instrument -w -e parity true -e class dev.riichi.table.MatchTest ...
    // Rebuild the same match from its decisions, feeding every MJAI event separately.
    private fun verifySingle(
        rules: MatchRules, ai: Ai, seed: Long, history: List<List<Int>>, expected: Map<Pair<Int, Int>, Advice>
    ) {
        ai.close()
        assertNull(ai.init())
        assertTrue(ai.configureGemm(1))
        assertEquals(0, ai.activeThreads())
        var board = rules.open(seed)
        val times = mutableListOf<Long>()
        var comparisons = 0
        for ((step, choices) in history.withIndex()) {
            for (seat in choices.indices) {
                val legal = board.actions(seat)
                if (legal.length() <= 1) continue
                val events = board.eventsFor(seat)
                val start = System.nanoTime()
                val actual = ai.evaluate(seat, events, legal, 1, null)
                if (actual.candidates.isNotEmpty()) times.add(System.nanoTime() - start)
                compare(expected.getValue(step to seat), actual, "single vs batch step=$step seat=$seat")
                comparisons++
            }
            board = rules.advance(choices)
        }
        assertTrue(board.getBoolean("done"))
        assertEquals(expected.size, comparisons)
        report("Single-event parity OK comparisons=$comparisons ${stats(times)}")
    }

    @Test
    fun eastMatch() = runBlocking {
        val name = "match-test-${UUID.randomUUID()}.db"
        val ai = Ai(context)
        val rules = MatchRules()
        var journal = Journal(context, name)
        val expected = mutableMapOf<Pair<Int, Int>, Advice>()
        var interrupted = false
        val times = List(4) { mutableListOf<Long>() }
        val idle = IntArray(4)
        val errors = mutableListOf<String>()
        val history = mutableListOf<List<Int>>()
        var hands = 0
        var turns = 0
        var restored = 0
        try {
            val accelerated = InstrumentationRegistry.getArguments().getString("serial") != "true"
            assertNull(ai.init(accelerated))
            val matchStart = System.nanoTime()
            val seed = 42L
            val id = journal.start(seed)
            var board = rules.open(seed)
            while (!board.getBoolean("done")) {
                val step = history.size
                check(step < 3000) { "Match did not terminate" }
                val choices = if (!board.isNull("result")) {
                    emptyList()
                } else {
                    turns++
                    List(4) { seat ->
                        val legal = board.getJSONArray("legal").getJSONArray(seat)
                        when (legal.length()) {
                            0 -> -1
                            1 -> 0
                            else -> {
                                val events = board.getJSONArray("events").getJSONArray(seat)
                                if (!interrupted && seat == 0 && events.length() >= 16) {
                                    // Poll once in Kotlin, once for start_kyoku and once
                                    // before the first chunk. Stop inside the JNI replay.
                                    var polls = 0
                                    val begin = System.nanoTime()
                                    val stopped = runCatching { ai.review(events, legal) { ++polls < 4 } }
                                    assertTrue(stopped.exceptionOrNull() is CancellationException)
                                    assertEquals(4, polls)
                                    report("Interrupted review after one chunk in ${(System.nanoTime() - begin) / 1_000_000}ms")
                                    interrupted = true
                                }
                                val start = System.nanoTime()
                                val advice = ai.choose(seat, events, legal)
                                val elapsed = System.nanoTime() - start
                                expected[step to seat] = advice
                                if (advice.error == null && advice.index in 0 until legal.length()) {
                                    if (advice.candidates.isEmpty()) idle[seat]++ else times[seat].add(elapsed)
                                    advice.index
                                } else {
                                    // Only continue to gather diagnostics. Any fallback fails the test.
                                    val last = events.get(events.length() - 1)
                                    val message = "step=$step seat=$seat last=$last error=${advice.error} " +
                                        "index=${advice.index} legal=$legal"
                                    errors.add(message)
                                    Log.e("MatchTest", message)
                                    board.getJSONArray("fallback").getInt(seat)
                                }
                            }
                        }
                    }
                }
                val next = rules.advance(choices)
                journal.commit(id, step, choices, board, choices.firstOrNull() ?: -1, false, next.getBoolean("done"))
                history.add(choices)
                board = next

                // Reopen on disk during play and at every settlement, including
                // the last one. Resume from the reconstructed JNI table.
                val settled = !board.isNull("result")
                if (settled) hands++
                if (step == 10 || settled) {
                    journal.close()
                    journal = Journal(context, name)
                    val save = checkNotNull(journal.latest())
                    assertEquals(Save(id, seed, history, board.getBoolean("done"), false), save)
                    val replay = rules.open(save.seed, save.history)
                    assertEquals("Replay mismatch after step $step", board.toString(), replay.toString())
                    board = replay
                    restored++
                    report("seed=$seed hands=$hands turns=$turns replay=$restored OK failures=${errors.size}")
                }
            }
            assertTrue("No completed hands", hands > 0)
            assertTrue("Some seats never used Miai", times.all { it.isNotEmpty() })
            assertTrue("Unmatched moves: ${errors.size} first=${errors.firstOrNull()}", errors.isEmpty())

            assertTrue("No cancellation exercised", interrupted)
            report("Whole match including $restored restores in ${(System.nanoTime() - matchStart) / 1_000_000}ms " +
                "threads=${ai.activeThreads()} total model calls=${times.sumOf { it.sum() } / 1_000_000}ms")
            val reviews = journal.decisions(id).filter { it.board.actions().length() > 1 }
            val late = reviews.maxBy { it.board.eventsFor(0).length() }
            for (review in listOf(late, late, reviews.first())) {
                val events = review.board.eventsFor(0)
                val start = System.nanoTime()
                val advice = ai.review(events, review.board.actions()) { true }
                val ms = (System.nanoTime() - start) / 1_000_000
                compare(expected.getValue(review.step to 0), advice, "review step=${review.step}")
                assertEquals(review.selected, advice.index)
                report("Review step=${review.step} events=${events.length()} ${ms}ms matched live policy")
            }
            if (InstrumentationRegistry.getArguments().getString("parity") == "true") {
                verifySingle(rules, ai, seed, history, expected)
            }
        } finally {
            report("hands=$hands turns=$turns batches=${history.size} replay=$restored failures=${errors.size} " +
                "choose ${stats(times.flatten())}")
            times.forEachIndexed { seat, samples -> report("seat=$seat choose ${stats(samples)} idle=${idle[seat]}") }
            ai.close()
            rules.close()
            journal.close()
            context.deleteDatabase(name)
        }
    }
}
