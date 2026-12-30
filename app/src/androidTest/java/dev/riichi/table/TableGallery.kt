package dev.riichi.table

import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in QA window captures. These public snapshots never enter the match journal. */
@RunWith(AndroidJUnit4::class)
class TableGallery {
    @get:Rule val compose = createEmptyComposeRule()
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private enum class Scene { PON, KAN, DETAILS }

    // The West call and added kan follow the seed-42 recording. For the
    // synthetic finish, complete 789p and wait on White after discarding East.
    private fun fixture(scene: Scene): JSONObject {
        val call = scene == Scene.PON
        val won = scene == Scene.DETAILS
        val hand = when (scene) {
            Scene.PON -> "2m 6m 9m 3p 4p 5p 8p 1s 6s E W W C"
            Scene.KAN -> "3p 4p 5p 7p 8p 9p P E"
            Scene.DETAILS -> "3p 4p 5p 7p 8p 9p P"
        }.split(' ')
        val rivers = listOf(
            "5s 6m 1m 6m 2m 4m 6s 8s 1s 2m 9m 9m 2s 6s",
            "2m 3s N N 5m 3p 7m 3s 9p F P 8s F 9s",
            "2p 2p 6p 1p 7p 1m F 8p 1m 3m 6p 4s 9s",
            "1p C N 8s F 4m 4m 1m 7s 5m 2s 3m"
        )
        val melds = JSONArray("""[
            {"type":"kakan","target":3,"called":"W","tiles":["W","W","W","W"]},
            {"type":"pon","target":2,"called":"C","tiles":["C","C","C"]}
        ]""")
        val deltas = listOf(12000, -12000, 0, 0)
        val scores = deltas.map { 25000 + if (won) it else 0 }
        val players = JSONArray()
        for (seat in 0..3) {
            val tiles = rivers[seat].split(' ')
            val river = JSONArray()
            val visible = when {
                call && seat == 3 -> tiles.take(3) + "W"
                call -> tiles.take(4)
                won && seat == 0 -> tiles + "E"
                won && seat == 1 -> tiles + "P"
                else -> tiles
            }
            for (tile in visible) river.put(JSONObject().put("pai", tile)
                .put("reach", false).put("tsumogiri", false))
            players.put(JSONObject().put("count", if (seat == 0) hand.size else 13)
                .put("river", river).put("score", scores[seat]).put("riichi", false)
                .put("stage", false).put("melds", if (!call && seat == 0) melds else JSONArray()))
        }
        val legal = if (call) JSONArray("""[
            {"type":"pon","actor":0,"target":3,"pai":"W","consumed":["W","W"]},
            {"type":"none","actor":0}
        ]""") else JSONArray()
        val events = JSONArray("""[{"type":"start_game","id":0},{"type":"start_kyoku","kyoku":1,"oya":0}]""")
        if (call) events.put(JSONObject("""{"type":"dahai","actor":3,"pai":"W"}"""))
        else events.put(JSONObject("""{"type":"kakan","actor":0,"pai":"W"}"""))
            .put(JSONObject("""{"type":"tsumo","actor":0,"pai":"E"}"""))
        val board = JSONObject().put("wind", 0).put("kyoku", 1).put("oya", 0)
            .put("honba", 0).put("sticks", 0).put("done", false)
            .put("turn", if (call) 3 else if (won) 1 else 0)
            .put("left", if (call) 54 else if (won) 14 else 15)
            .put("dora", if (won) JSONArray().put("7s").put("2p") else JSONArray().put("7s"))
            .put("hand", JSONArray(hand)).put("drawn", scene == Scene.KAN)
            .put("players", players).put("events", JSONArray().put(events))
            .put("legal", JSONArray().put(legal))
        if (won) {
            events.put(JSONObject("""{"type":"dahai","actor":0,"pai":"E"}"""))
                .put(JSONObject("""{"type":"dora","dora_marker":"2p"}"""))
                .put(JSONObject("""{"type":"dahai","actor":1,"pai":"P"}"""))
                .put(JSONObject("""{"type":"hora","actor":0,"target":1,"pai":"P"}"""))
            val win = JSONObject("""{"actor":0,"target":1,"pai":"P","han":4,"fu":50,
                "yaku":["混一色","役牌 中","宝牌"],"yakuman":false,"ura":[],"deposits":0}""")
                .put("hand", JSONArray(hand)).put("deltas", JSONArray(deltas))
            val zero = JSONArray(List(4) { 0 })
            board.put("result", JSONObject().put("wins", JSONArray().put(win)).put("reason", "")
                .put("before", JSONArray(List(4) { 25000 })).put("scores", JSONArray(scores))
                .put("deltas", JSONArray(deltas)).put("riichiPaid", zero).put("depositsBefore", 0)
                .put("drawDeltas", zero).put("finalDeposits", zero))
        }
        return board
    }

    private fun foreground(activity: MainActivity) = compose.runOnUiThread {
        activity.packageName == context.packageName && activity.hasWindowFocus() &&
            activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
            activity.window.decorView.let { it.isShown && it.width > it.height }
    }

    private fun capture(activity: MainActivity, name: String) {
        compose.waitForIdle()
        SystemClock.sleep(120) // Let the separate SurfaceControl transaction reach the display.
        check(foreground(activity)) { "QA window not focused for $name" }
        val image = if (Build.VERSION.SDK_INT >= 34) {
            checkNotNull(runner.uiAutomation?.takeScreenshot(activity.window))
        } else error("Window-only capture requires API 34")
        try {
            check(foreground(activity)) { "QA lost focus during $name" }
            val dir = File(context.cacheDir, "table-gallery")
            check(dir.isDirectory || dir.mkdirs())
            File(dir, "$name.png").outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            runner.sendStatus(2, Bundle().apply { putString("stream", "\ncache/table-gallery/$name.png\n") })
        } finally {
            image.recycle()
        }
    }

    @Test fun show() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("fixture") == "true")
        check(BuildConfig.DEBUG && context.packageName == "dev.riichi.table.qa")
        check(Game.fixtureDb == null)
        val database = "table-gallery-${UUID.randomUUID()}.db"
        Game.fixtureDb = database
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                val stage = mutableStateOf(Scene.PON)
                val camera = mutableStateOf<TableProjection?>(null)
                val failure = mutableStateOf<String?>(null)
                scenario.onActivity { host ->
                    activity = host
                    host.setContent {
                        val scene = stage.value
                        val board = remember(scene) { fixture(scene) }
                        val projection = camera.value?.coords ?: FloatArray(0)
                        CompositionLocalProvider(LocalTableMotion provides false) {
                            Box(Modifier.fillMaxSize()) {
                                TableSurface(board, -1, { camera.value = it }, {}, { failure.value = it }, motion = false)
                                if (!board.settled()) {
                                    TableHud(board, projection, false, true, {}, {}, false, "Miai")
                                    if (scene == Scene.PON) CallButtons(board, projection = projection) {}
                                    else AutoBanner(onStop = {})
                                } else ResultPanel(board, "Miai", true, {}, {}, {}, active = true)
                            }
                        }
                    }
                }
                fun awaitSurface(tiles: Int) = compose.waitUntil(4000) {
                    check(failure.value == null) { failure.value.orEmpty() }
                    camera.value?.coords?.size == 16 + 4 * tiles && foreground(activity)
                }
                awaitSurface(13)
                compose.onNode(hasContentDescription("碰", substring = true)).assertIsDisplayed()
                capture(activity, "A-pon")
                compose.runOnUiThread { stage.value = Scene.KAN }
                awaitSurface(8)
                compose.onNode(hasTestTag("auto-takeover")).assertIsDisplayed()
                capture(activity, "B-kakan")
                compose.runOnUiThread { stage.value = Scene.DETAILS }
                awaitSurface(7)
                compose.onNode(hasText("结算明细")).assertIsDisplayed().performClick()
                compose.onNode(hasTestTag("result-summary")).assertIsDisplayed()
                capture(activity, "C-details")
            }
        } finally {
            Game.fixtureDb = null
            context.deleteDatabase(database)
        }
    }
}
