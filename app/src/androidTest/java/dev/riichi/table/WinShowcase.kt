package dev.riichi.table

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Opt in with -e fixture true [-e scene 1..6]. Only scene 1 is an engine result. */
@RunWith(AndroidJUnit4::class)
class WinShowcase {
    @get:Rule val screen: TestRule = FixtureScreen()
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val args = InstrumentationRegistry.getArguments()

    private fun report(message: String) {
        val line = "Showcase $message"
        Log.i("WinShowcase", line)
        runner.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })
    }

    private data class Scene(val source: String, val board: JSONObject, val duration: Long = 4200L)

    private fun opening(): Scene = MatchRules().use { rules ->
        for (seed in listOf(42L, 1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L)) {
            var board = rules.open(seed)
            var steps = 0
            while (!board.settled()) {
                check(++steps <= 256) { "No settlement for seed=$seed" }
                val choices = board.getJSONArray("fallback")
                board = rules.advance(List(4) { choices.getInt(it) })
            }
            val visible = board.forPlayer()
            val win = winFacts(visible).singleOrNull() ?: continue
            if (win.tier == 0 && win.tile != null && win.tile != "6p") {
                return@use Scene("engine seed=$seed", visible)
            }
        }
        error("No ordinary single win on a tile other than 6p")
    }

    // Synthetic, closed hands for East 1. Indicator North makes East dora.
    // Each hand excludes the winning copy, as in native/rules settlement().
    private fun scenes(): List<Scene> {
        val first = opening()
        val table = first.board
        return listOf(
            first,
            // 123m 789m 456p 234s 88s. Two-sided 45p, 400 / 700.
            fixture(table, 3, 3, "6p", "1m 2m 3m 7m 8m 9m 4p 5p 2s 3s 4s 8s 8s",
                2, 20, listOf("门前清自摸和", "平和"), listOf(-700, -400, -400, 1500)),
            // 345 in all three suits, 678s and 77p. Two-sided 34m.
            fixture(table, 0, 1, "5mr", "3m 4m 3p 4p 5p 7p 7p 3s 4s 5s 6s 7s 8s",
                5, 30, listOf("断幺九", "平和", "三色同顺", "赤宝牌"), listOf(12000, -12000, 0, 0)),
            // 123 234 678 999 55 in bamboo. Closed wait on 7s, concealed 999.
            fixture(table, 1, 0, "7s", "1s 2s 2s 3s 3s 4s 5s 5s 6s 8s 9s 9s 9s",
                6, 40, listOf("清一色"), listOf(-12000, 12000, 0, 0), duration = 4600L),
            // Paired East and missing red dragon, hence a single-wait kokushi.
            fixture(table, 2, 2, "C", "1m 9m 1p 9p 1s 9s E E S W N P F",
                13, 0, listOf("国士无双"), listOf(-16000, -8000, 32000, -8000),
                yakuman = true, duration = 4900L),
            // Shared 6s from West. Dealer pinfu 1500, South tanpin 2000.
            fixture(table, 0, 2, "6s", "1m 2m 3m 4p 5p 6p 7p 8p 9p 4s 5s W W",
                1, 30, listOf("平和"), listOf(1500, 0, -1500, 0),
                second = "2m 3m 4m 6m 7m 8m 2p 3p 4p 4s 5s 8s 8s")
        )
    }

    private fun fixture(
        table: JSONObject, actor: Int, target: Int, pai: String, concealed: String,
        han: Int, fu: Int, yaku: List<String>, deltas: List<Int>, yakuman: Boolean = false,
        duration: Long = 4200L, second: String? = null
    ): Scene {
        val hand = concealed.split(' ')
        check(hand.size == 13 && deltas.sum() == 0)
        val otherHand = second?.split(' ').orEmpty()
        val otherDelta = listOf(0, 2000, -2000, 0)
        val total = if (second == null) deltas else deltas.zip(otherDelta) { a, b -> a + b }
        val scores = total.map { 25000 + it }
        val zero = JSONArray(List(4) { 0 })
        val win = JSONObject().put("actor", actor).put("target", target).put("pai", pai)
            .put("hand", JSONArray(hand)).put("han", han).put("fu", fu).put("yakuman", yakuman)
            .put("yaku", JSONArray(yaku)).put("ura", JSONArray()).put("deposits", 0)
            .put("deltas", JSONArray(deltas))
        val wins = JSONArray().put(win)
        if (second != null) {
            check(actor == 0 && target == 2 && pai == "6s" && otherHand.size == 13)
            wins.put(JSONObject(win.toString()).put("actor", 1).put("hand", JSONArray(otherHand))
                .put("han", 2).put("yaku", JSONArray(listOf("平和", "断幺九"))).put("deltas", JSONArray(otherDelta)))
        }
        val result = JSONObject().put("wins", wins).put("reason", "")
            .put("before", JSONArray(List(4) { 25000 })).put("scores", JSONArray(scores))
            .put("deltas", JSONArray(total)).put("riichiPaid", zero).put("depositsBefore", 0)
            .put("drawDeltas", zero).put("finalDeposits", zero)

        // Reuse the engine's public river order where possible. Reserve physical
        // copies for the winner, dora and our visible hand before laying rivers.
        val stock = buildList {
            for (suit in "mps") for (rank in 1..9) repeat(4) { copy ->
                add(if (rank == 5 && copy == 0) "5${suit}r" else "$rank$suit")
            }
            for (honor in "ESWNPFC") repeat(4) { add(honor.toString()) }
        }.toMutableList()
        for (tile in hand + otherHand + pai + "N") check(stock.remove(tile))
        val own = if (actor == 0) hand else {
            val original = table.getJSONArray("hand")
            List(13) { i ->
                original.optString(i).takeIf { stock.remove(it) } ?: stock.removeAt(0)
            }
        }
        val tsumo = actor == target
        val source = table.getJSONArray("players")
        val rounds = (0..3).minOf { source.getJSONObject(it).getJSONArray("river").length() }
            .coerceIn(6, 12)
        val players = JSONArray()
        val last = if (tsumo) (actor + 3) % 4 else target
        for (seat in 0..3) {
            val original = source.getJSONObject(seat).getJSONArray("river")
            val river = JSONArray()
            val count = rounds + if (seat <= last) 1 else 0
            val forbidden = when {
                second != null && seat in 0..1 -> setOf("3s", "6s")
                seat != actor || tsumo -> emptySet()
                pai == "5mr" -> setOf("2m", "5m", "5mr")
                else -> setOf(pai)
            }
            repeat(count) { i ->
                val preferred = original.optJSONObject(i)?.optString("pai")
                val tile = when {
                    !tsumo && seat == target && i == count - 1 -> pai
                    preferred != null && preferred !in forbidden && stock.remove(preferred) -> preferred
                    else -> stock.removeAt(stock.indexOfFirst { it !in forbidden })
                }
                river.put(JSONObject().put("pai", tile).put("reach", false).put("tsumogiri", false))
            }
            players.put(JSONObject().put("score", scores[seat]).put("riichi", false).put("stage", false)
                .put("count", if (tsumo && seat == actor) 14 else 13)
                .put("river", river).put("melds", JSONArray()))
        }
        // Just the public motion cues consumed by TableSurface. No simulated
        // history is persisted to the game journal or made available for replay.
        val events = JSONArray().put(JSONObject().put("type", "dahai").put("actor", last))
            .put(JSONObject().put("type", "hora").put("actor", actor).put("target", target))
        if (second != null) events.put(JSONObject().put("type", "hora").put("actor", 1).put("target", target))
        val board = JSONObject().put("oya", 0).put("wind", 0).put("kyoku", 1).put("honba", 0)
            .put("sticks", 0).put("turn", target).put("dora", JSONArray().put("N"))
            .put("left", 70 - rounds * 4 - last - 1 - if (tsumo) 1 else 0)
            .put("events", JSONArray().put(events)).put("players", players)
            .put("hand", JSONArray(own)).put("drawn", false).put("done", false).put("result", result)
        return Scene("fixture", board, duration)
    }

    @Test
    fun watch() {
        assumeTrue(args.getString("fixture") == "true")
        check(BuildConfig.DEBUG && context.packageName == "dev.riichi.table.qa")
        check(Game.fixtureDb == null)
        val selection = args.getString("scene")?.toInt()
        val scenes = scenes()
        require(selection == null || selection in 1..scenes.size)
        val playlist = scenes.withIndex().filter { selection == null || it.index + 1 == selection }
        val database = "win-showcase-${UUID.randomUUID()}.db"
        Game.fixtureDb = database
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val ready = CountDownLatch(1)
                val failure = AtomicReference<String?>(null)
                val current = mutableStateOf<Scene?>(null)
                var counted: Scene? = null
                scenario.onActivity { activity ->
                    activity.setContent {
                        val scene = current.value
                        Box(Modifier.fillMaxSize()) {
                            TableSurface(scene?.board ?: playlist.first().value.board, -1, {},
                                { if (it.isNotBlank()) ready.countDown() },
                                { failure.set(it); ready.countDown() }, motion = false)
                            if (scene != null) key(scene.board) {
                                ResultPanel(scene.board, "向听 AI", canReview = false, onReview = {},
                                    onContinue = {}, onMenu = {}, active = true, onCounted = { counted = scene })
                            }
                        }
                    }
                }
                check(ready.await(30, TimeUnit.SECONDS)) { "No table surface" }
                fun foreground(activity: MainActivity): Boolean {
                    check(failure.get() == null) { failure.get().orEmpty() }
                    return activity.hasWindowFocus() && activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
                        activity.window.decorView.let { it.isShown && it.width > it.height }
                }
                val deadline = SystemClock.elapsedRealtime() + 5000L
                var focused = false
                while (!focused) {
                    check(SystemClock.elapsedRealtime() < deadline) { "QA did not gain focus" }
                    scenario.onActivity { focused = foreground(it) }
                    if (!focused) SystemClock.sleep(40)
                }
                report("READY elapsed=${SystemClock.elapsedRealtime()}")
                SystemClock.sleep(1800)
                for ((index, scene) in playlist) {
                    val win = scene.board.getJSONObject("result").getJSONArray("wins").getJSONObject(0)
                    val pai = win.getString("pai")
                    val start = SystemClock.elapsedRealtime()
                    scenario.onActivity { activity ->
                        check(foreground(activity)) { "QA lost focus" }
                        current.value = scene
                    }
                    report("elapsed=$start scene=${index + 1} ${scene.source} " +
                        "actor=${win.getInt("actor")} target=${win.getInt("target")} " +
                        "pai=$pai ${tileName(pai)} yaku=${win.getJSONArray("yaku")} ms=${scene.duration}")
                    SystemClock.sleep((start + scene.duration - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    scenario.onActivity {
                        check(foreground(it)) { "QA lost focus" }
                        check(counted === scene) { "Scene ${index + 1} missed the score cue" }
                    }
                    if (args.getString("capture") == "true") {
                        runner.sendStatus(2, Bundle().apply { putString("stream", "\nscreen=win-${index + 1}\n") })
                        SystemClock.sleep(1750)
                    }
                }
                report("END elapsed=${SystemClock.elapsedRealtime()}")
                SystemClock.sleep(1300)
            }
        } finally {
            Game.fixtureDb = null
            context.deleteDatabase(database)
        }
    }
}
