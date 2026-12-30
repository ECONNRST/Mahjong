package dev.riichi.table

import android.animation.ValueAnimator
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/**
 * Let Choreographer, Miai and SoundPool run together. There is no synthetic
 * Compose clock, no mock audio sink and no interaction with other windows.
 */
@RunWith(AndroidJUnit4::class)
class LiveSoundTest {
    @get:Rule val foreground: TestRule = FixtureScreen()
    private data class Cue(val name: String, val stamp: Long, val accepted: Boolean)
    private val cues = CopyOnWriteArrayList<Cue>()

    private fun await(game: Game, ready: (PlayState) -> Boolean) = runBlocking {
        withTimeout(120_000) {
            game.state.first {
                check(it.error == null) { it.error.orEmpty() }
                !it.working && ready(it)
            }
        }
    }

    @Test
    fun twoHandsWithTheDeviceClock() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("fixture") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val recording = InstrumentationRegistry.getArguments().getString("tour") == "true"
        fun phase(name: String, hold: Long = 0) {
            if (!recording) return
            instrumentation.sendStatus(2, Bundle().apply {
                putString("stream", "\nwalk=$name ms=${SystemClock.uptimeMillis()}\n")
            })
            if (hold > 0) SystemClock.sleep(hold)
        }
        check(BuildConfig.DEBUG && context.packageName == "dev.riichi.table.qa")
        check(Game.fixtureDb == null && TableAudio.testCue == null)
        check(ValueAnimator.areAnimatorsEnabled())
        val db = "live-audio-${UUID.randomUUID()}.db"
        val wasFast = Game.fixtureFast
        Game.fixtureDb = db
        Game.fixtureFast = false
        TableAudio.testCue = { name, _, _, _, stream ->
            cues.add(Cue(name, SystemClock.uptimeMillis(), stream != 0))
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                lateinit var game: Game
                scene.onActivity { game = ViewModelProvider(it)[Game::class.java] }
                await(game) { it.board != null }
                SystemClock.sleep(800)
                check(cues.isEmpty())
                scene.onActivity { check(it.hasWindowFocus()) }
                // Only the optional recorder holds the opening and results.
                // In-hand timing is always the real device clock.
                phase("ready", 2500)
                for (fast in listOf(false, true)) {
                    val cast = if (fast) VoiceCast.Men else VoiceCast.Mixed
                    game.voiceCast(cast)
                    game.speed(fast)
                    await(game) { it.fast == fast && it.voiceCast == cast }
                    if (fast) {
                        phase("fast")
                        game.next(checkNotNull(game.state.value.board))
                        await(game) { it.board?.settled() == false }
                    } else phase("open")
                    scene.onActivity { check(it.hasWindowFocus()) }
                    assertEquals(DropTone.Jade, game.state.value.dropTone)
                    check(game.state.value.actorReading)
                    game.auto(true)
                    val board = checkNotNull(await(game) { it.board?.settled() == true }.board)
                    val events = board.eventsFor(0)
                    val actions = (2 until events.length()).map { events.getJSONObject(it) }
                    val spoken = mutableListOf<String>()
                    val melds = listOf("pon", "chi", "ankan", "kakan", "daiminkan")
                    var won = false
                    for (event in actions) {
                        val seat = event.optInt("actor", -1)
                        val kind = when (event.optString("type")) {
                            "reach" -> "Reach"
                            "chi" -> "Chi"
                            "pon" -> "Pon"
                            "ankan", "kakan", "daiminkan" -> "Kan"
                            "hora" -> {
                                if (won) continue
                                won = true
                                if (seat == event.optInt("target", -1)) "Tsumo" else "Ron"
                            }
                            else -> continue
                        }
                        spoken.add("Voice${cast[seat]}$kind")
                    }
                    val winners = winFacts(board)
                    val seat = winners.singleOrNull()?.seat ?: 0
                    val readings = automaticReading(board, ReadingMode.Full)
                        .mapNotNull { AudioBank.actorReadings[cast[seat]][it] }
                    val finishCue = if (winners.any { it.seat == 0 }) "Award" else "Score"
                    // Wait for both independent clocks without advancing either one.
                    val deadline = SystemClock.uptimeMillis() + 6000L + readings.sumOf { it.ms + 55 }
                    while (SystemClock.uptimeMillis() < deadline &&
                        (cues.none { it.name == finishCue } || cues.count { it.name.startsWith("Yaku") } < readings.size)) {
                        SystemClock.sleep(50)
                    }
                    SystemClock.sleep(300L + (readings.lastOrNull()?.ms ?: 0))
                    val played = cues.map { it.name }
                    val drops = actions.count { it.optString("type") == "dahai" }
                    val slams = actions.count { it.optString("type") == "reach" }
                    val joins = actions.count { it.optString("type") in melds }
                    val sticks = actions.count { it.optString("type") == "reach_accepted" }
                    val ending = cues.firstOrNull { it.name.contains("Tsumo") || it.name.contains("Ron") }
                    val firstRead = cues.firstOrNull { it.name.startsWith("Yaku") }
                    val gap = if (ending != null && firstRead != null) firstRead.stamp - ending.stamp else null
                    Log.i("LiveSound", "fast=$fast drops=$drops slams=$slams melds=$joins sticks=$sticks calls=$spoken " +
                        "readings=${readings.map { it.tag }} announcementMs=$gap played=${played.size}")
                    check(cues.all { it.accepted })
                    assertEquals(drops - slams, played.count { it.startsWith("Jade") })
                    check(played.none { it.startsWith("Drop") || it.startsWith("Crisp") || it.startsWith("Soft") })
                    assertEquals(slams, played.count { it.startsWith("Slam") })
                    assertEquals(joins, played.count { it.startsWith("Meld") })
                    val groups = joins - actions.count { it.optString("type") == "kakan" }
                    assertEquals(if (fast) 0 else groups, played.count { it.startsWith("Join") })
                    assertEquals(if (fast) 0 else sticks, played.count { it == "Stick" })
                    assertEquals(spoken, played.filter { it.startsWith("Voice") }.map { it.dropLast(1) })
                    assertEquals(readings.map { it.tag }, played.filter { it.startsWith("Yaku") || it.startsWith("Read") })
                    assertEquals(1, played.count { it == finishCue })
                    assertEquals(1, played.count { it == "Score" || it == "Award" })
                    cues.clear()
                    phase(if (fast) "second" else "first", 1300)
                }
                phase("end", 2700)
            }
        } finally {
            TableAudio.testCue = null
            Game.fixtureDb = null
            Game.fixtureFast = wasFast
            context.deleteDatabase(db)
        }
    }
}
