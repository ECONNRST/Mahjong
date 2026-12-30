package dev.riichi.table

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * Opt-in real-clock tour. Same activity, native rules, sound cues, renderer and music
 * bus as a regular game. Use a private journal and the built-in deterministic player.
 * Delays only pace the decisions; no calls to the player or synthetic riichi events.
 */
@RunWith(AndroidJUnit4::class)
class MusicTourTest {
    @get:Rule val foreground: TestRule = FixtureScreen()

    private data class Hand(val theme: String, val bet: Int, val moves: Int, val seconds: Int,
                            val fullNormal: Boolean = true,
                            val fullHot: Boolean = true)

    // MatchRules seed 7343, south. Include an ordinary short hand between full arrangements.
    private val programme = listOf(
        Hand("rain", 64, 88, 84),
        Hand("grove", 25, 48, 80),
        Hand("moon", 45, 66, 77),
        Hand("moon", 34, 52, 77, false),
        Hand("tide", 63, 85, 80),
        Hand("tide", 31, 40, 80, false, fullHot = false),
        Hand("grove", 56, 77, 80, false),
        Hand("rain", 31, 55, 84, false),
        Hand("tide", 25, 74, 80, false),
        Hand("spark", 32, 73, 80),
        Hand("spark", 59, 88, 80, false),
    )

    private fun now() = SystemClock.uptimeMillis()
    private fun log(text: String) = Log.i("MusicTour", "${now()} $text")

    private fun await(game: Game, predicate: (PlayState) -> Boolean) = runBlocking {
        withTimeout(330_000) {
            game.state.first { check(it.error == null) { it.error.orEmpty() }; !it.working && predicate(it) }
        }
    }

    @Test fun playThrough() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("fixture") == "true")
        val mode = args.getString("musicTour")
        assumeTrue(mode in listOf("pilot", "album", "rehearsal", "natural"))
        val full = mode == "album"
        val quick = mode == "rehearsal"
        val manual = args.getString("manualStart") == "true"
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(BuildConfig.DEBUG && ctx.packageName == "dev.riichi.table.qa")
        check(Game.fixtureDb == null && !Game.fixtureMusic && !Game.fixtureHome)
        val db = "album-${UUID.randomUUID()}.db"
        val gate = File(ctx.cacheDir, "music-tour-go")
        val wasFast = Game.fixtureFast
        var lifetime: Job? = null
        Game.fixtureDb = db
        Game.fixtureSeed = 7343L
        Game.fixtureHome = true
        Game.fixtureFast = quick
        try {
            gate.delete()
            // A pristine east table makes the real "new south" dialog create the recorded table.
            val journal = Journal(ctx, db)
            try {
                runBlocking { journal.start(7343L, MatchRules().use { it.open(7343L) }, simple = true) }
            } finally {
                journal.close()
            }
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                lateinit var game: Game
                scene.onActivity {
                    game = ViewModelProvider(it)[Game::class.java]
                    lifetime = game.viewModelScope.coroutineContext.job
                }
                game.musicVolume(0)
                val opened = await(game) { it.board != null && it.id > 0 && it.musicVolume == 0 }
                check(opened.simple && opened.sound)
                SystemClock.sleep(800)
                scene.onActivity { check(it.hasWindowFocus()) }
                log("ready $mode")
                if (manual) {
                    val timeout = now() + 180_000
                    while (!gate.exists()) {
                        check(now() < timeout) { "Missing start signal" }
                        SystemClock.sleep(50)
                    }
                }
                Game.fixtureMusic = true
                game.musicVolume(DEFAULT_MUSIC_VOLUME)
                await(game) { it.musicVolume == DEFAULT_MUSIC_VOLUME }
                log("garden")
                if (!manual) {
                    SystemClock.sleep(if (full) 101_000 else 3500)
                    game.restore(simple = true, fresh = true, south = true)
                }
                await(game) { it.id != opened.id && it.board?.optBoolean("south") == true }
                val hands = if (quick || full) programme else programme.take(1)
                var base = 0
                var resultAt = 0L
                for ((index, plan) in hands.withIndex()) {
                    val previous = game.state.value
                    scene.onActivity { check(it.hasWindowFocus()) }
                    val start = now()
                    val offset = base
                    if (full) game.fixtureBeforePrediction = {
                        val state = game.state.value
                        val step = state.step - offset
                        val hot = step >= plan.bet
                        val timed = if (hot) plan.fullHot else plan.fullNormal
                        val remaining = (if (hot) plan.moves else plan.bet) - step
                        if (timed && remaining > 0) {
                            // Pace this part against the monotonic clock. A little extra space
                            // on either side is reserved for fades, the next beat and the stick.
                            val onePass = plan.seconds * 1000L + 9700L
                            val end = start + onePass * (if (hot && plan.fullNormal) 2 else 1) +
                                (if (hot && !plan.fullNormal) plan.bet * 650L else 0L)
                            val events = checkNotNull(state.board).eventsFor(0)
                            val last = events.getJSONObject(events.length() - 1).optString("type")
                            val variation = if (remaining < 3) 100 else 84 + ((step * 23 + index * 17) % 33)
                            val ms = (end - now()) / remaining * variation / 100
                            delay(if (last == "reach" && remaining > 1) 790L else ms.coerceIn(0L, 6200L))
                        }
                    }
                    if (index != 0) game.next(checkNotNull(previous.board))
                    val current = await(game) { it.step >= offset && it.board?.settled() == false }
                    val played = checkNotNull(musicHand(current))
                    check(played.theme == plan.theme)
                    log("hand $index ${played.key} ${played.theme}")
                    if (index == 0) SystemClock.sleep(1300)
                    game.auto(true)
                    val paid = await(game) { musicHand(it)?.accepted == true || it.board?.settled() == true }
                    log("paid $index ${paid.step - offset}")
                    check(paid.step - offset == plan.bet)
                    val result = await(game) { it.board?.settled() == true }
                    resultAt = now()
                    log("result $index ${result.step - offset}")
                    check(result.step - offset == plan.moves)
                    check(checkNotNull(result.board).getBoolean("done") == (index == programme.lastIndex))
                    base = result.step + 1
                    if (index != hands.lastIndex) SystemClock.sleep(if (quick) 760 else 12_200)
                }
                game.fixtureBeforePrediction = null
                SystemClock.sleep((resultAt + (if (quick) 7200L else if (full) 34_000L else 20_000L) - now()).coerceAtLeast(0))
                scene.onActivity { check(it.hasWindowFocus()) }
                log("complete $mode")
                if (manual) SystemClock.sleep(18_000)
            }
        } finally {
            try {
                lifetime?.let { runBlocking { withTimeout(15_000) { it.join() } } }
            } finally {
                Game.fixtureDb = null
                Game.fixtureSeed = null
                Game.fixtureHome = false
                Game.fixtureMusic = false
                Game.fixtureFast = wasFast
                gate.delete()
                ctx.deleteDatabase(db)
            }
        }
    }
}
