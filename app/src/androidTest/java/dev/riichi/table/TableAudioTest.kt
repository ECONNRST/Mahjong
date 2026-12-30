package dev.riichi.table

import android.animation.ValueAnimator
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestName
import org.junit.runner.RunWith

/** QA only. Observe actual SoundPool submissions, not speaker volume or acoustic latency. */
@RunWith(AndroidJUnit4::class)
class TableAudioTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val name = TestName()
    private val database = "table-audio-${UUID.randomUUID()}.db"
    private lateinit var game: Game
    private val ui get() = game.state.value
    private lateinit var move: String
    private lateinit var button: String
    private var step = 0
    private data class Cue(val id: String, val left: Float, val right: Float, val rate: Float, val stream: Int,
                           val at: Long = SystemClock.uptimeMillis())
    private val cues = CopyOnWriteArrayList<Cue>()
    private val buttons = CopyOnWriteArrayList<Cue>()
    private fun String.isReading() = startsWith("Yaku") || startsWith("Read")

    private fun report(text: String) = runner.sendStatus(2, Bundle().apply {
        putString("stream", "\nTableAudioTest $text\n")
    })

    private val fixture = object : ExternalResource() {
        private var previousFast = false
        override fun before() {
            assumeTrue(InstrumentationRegistry.getArguments().getString("fixture") == "true")
            check(BuildConfig.DEBUG && runner.targetContext.packageName == "dev.riichi.table.qa")
            check(Game.fixtureDb == null && TableAudio.testCue == null && TableAudio.testButtonCue == null)
            check(ValueAnimator.areAnimatorsEnabled()) { "This test requires active table animations" }
            val journal = Journal(runner.targetContext, database)
            try {
                runBlocking { prepare(journal, name.methodName.startsWith("win")) }
            } catch (t: Throwable) {
                journal.close()
                runner.targetContext.deleteDatabase(database)
                throw t
            }
            journal.close()
            previousFast = Game.fixtureFast
            Game.fixtureFast = false
            Game.fixtureDb = database
            TableAudio.testCue = { id, left, right, rate, stream ->
                cues.add(Cue(id, left, right, rate, stream))
            }
        }

        override fun after() {
            TableAudio.testCue = null
            TableAudio.testButtonCue = null
            Game.fixtureDb = null
            Game.fixtureFast = previousFast
            runner.targetContext.deleteDatabase(database)
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(name).around(fixture).around(FixtureScreen()).around(compose)

    private data class Batch(val choices: List<Int>, val decision: JSONObject?)

    // Stop immediately before an actual seat-zero action. The engine's fallback
    // passes melds, so save the prefix and let the UI commit the test action.
    private suspend fun prepare(journal: Journal, win: Boolean) = MatchRules().use { rules ->
        for (seed in 42L..65L) {
            var board = rules.open(seed)
            val history = mutableListOf<Batch>()
            while (!board.settled()) {
                check(history.size < 256)
                val legal = board.actions()
                val action = (0 until legal.length()).map { legal.getJSONObject(it) }.firstOrNull {
                    val type = it.getString("type")
                    if (win) type == "hora" else type == "chi" || type == "pon"
                }
                // No competing responses or model-dependent priority ties.
                if (action != null && (1..3).all { board.actions(it).length() == 0 } &&
                    history.any { it.decision != null }) {
                    move = action.getString("type")
                    button = when (move) {
                        "chi" -> "吃 "
                        "pon" -> "碰 "
                        else -> if (action.optInt("target", 0) == 0) "自摸" else "荣和"
                    }
                    val gameId = journal.start(seed)
                    history.forEachIndexed { i, batch ->
                        journal.commit(gameId, i, batch.choices, batch.decision ?: JSONObject(),
                            if (batch.decision == null) -1 else batch.choices[0], false, false)
                    }
                    step = history.size
                    report("seed=$seed step=$step move=$move button=$button")
                    return@use
                }
                val fallback = board.getJSONArray("fallback")
                val choices = List(4) { fallback.getInt(it) }
                history.add(Batch(choices, if (board.needsPlayer()) board.forPlayer() else null))
                board = rules.advance(choices)
            }
        }
        error("No unopposed seat-zero decision for win=$win")
    }

    private fun frame() {
        val next = SystemClock.uptimeMillis() + 16
        compose.mainClock.advanceTimeByFrame()
        val remaining = next - SystemClock.uptimeMillis()
        if (remaining > 0) SystemClock.sleep(remaining)
    }

    private fun hold(ms: Long) {
        val end = compose.mainClock.currentTime + ms
        while (compose.mainClock.currentTime < end) frame()
    }

    private fun await(label: String, timeout: Long = 12_000, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeout
        while (!ready()) {
            check(ui.error == null) { ui.error.orEmpty() }
            check(SystemClock.uptimeMillis() < end) { "Timeout $label step=${ui.step} cues=$cues" }
            frame()
        }
    }

    private fun exists(target: SemanticsMatcher) = compose.onAllNodes(target).fetchSemanticsNodes().isNotEmpty()
    private fun tap(target: SemanticsMatcher) {
        val enabled = target and isEnabled()
        val activity = compose.activity
        await(target.description) { compose.runOnUiThread { activity.hasWindowFocus() } && exists(enabled) }
        val node = compose.onAllNodes(enabled)[0]
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performClick()
        frame()
    }

    private fun take(label: String): List<String> {
        val batch = compose.runOnUiThread { cues.toList().also { cues.clear() } }
        report("$label $batch")
        check(batch.all { it.stream > 0 && it.left in 0f..1f && it.right in 0f..1f &&
            maxOf(it.left, it.right) > 0f && it.rate in .5f..2f }) { "Rejected or inaudible $batch" }
        return batch.map { it.id }
    }

    private fun runTable(splitButtons: Boolean = true, test: () -> Unit) {
        compose.mainClock.autoAdvance = false
        try {
            val activity = compose.activity
            game = compose.runOnUiThread { ViewModelProvider(activity)[Game::class.java] }
            await("restored pending action", 60_000) {
                !ui.working && ui.step == step && exists(hasContentDescription(button, substring = true)) &&
                    !exists(hasText("正在准备牌桌", substring = true))
            }
            hold(400)
            check(ui.sound && ui.buttonSounds && !ui.fast && ui.motion && ui.actorReading)
            check(take("restore").isEmpty())
            // Keep the original strict, ordered gameplay/preview checks.
            // Pick and Skip are also physical contacts, so never filter by tag.
            if (splitButtons) TableAudio.testButtonCue = { id, left, right, rate, stream ->
                buttons.add(Cue(id, left, right, rate, stream))
            }
            test()
            check(buttons.all { it.stream > 0 && it.rate == 1f && it.left == it.right && it.left in 0f..1f })
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private val roundKey = hasTestTag("drop-round")
    private val roundEvent = hasTestTag("drop-event")

    // Menu entry and resume now have their own short, synchronous cues.
    // Check those taps explicitly so the existing silence checks still catch
    // an unwanted gameplay event or an interrupted preview firing late.
    private fun openMenu() {
        val start = buttons.size
        tap(hasContentDescription("菜单"))
        assertEquals(listOf("Pick"), buttons.drop(start).map { it.id })
        check(take("open menu").isEmpty())
    }

    private fun resumeTable() {
        val start = buttons.size
        tap(hasTestTag("menu-continue"))
        assertEquals(listOf("Skip"), buttons.drop(start).map { it.id })
        check(take("resume table").isEmpty())
    }

    private fun openTones() {
        openMenu()
        tap(hasTestTag("sound-settings"))
        tap(hasTestTag("sound-drop-tone"))
        await("default drop") { exists(hasTestTag("drop-jade") and isSelected()) }
        assertEquals(DropTone.Jade, ui.dropTone)
    }

    private fun selectTone(tone: DropTone) {
        val count = buttons.size
        val tag = hasTestTag("drop-${tone.name.lowercase()}")
        tap(tag)
        await("selected $tone") { ui.dropTone == tone && exists(tag and isSelected()) }
        assertEquals("A preview must not receive an extra tap", count, buttons.size)
    }

    private fun startRound() {
        check(cues.isEmpty())
        tap(roundKey)
        await("audible preview with a caption") {
            cues.isNotEmpty() && exists(roundEvent) && exists(hasText("停止试听"))
        }
    }

    @Test
    fun dropRoundFollowsTheSelectedTableAndLeavesPlayUntouched() = runTable {
        val saved = ui
        val cast = VoiceCast(self = 7, across = 5)
        game.voiceCast(cast)
        await("custom cast") { ui.voiceCast == cast }
        openTones()
        repeat(2) { selectTone(DropTone.Jade) }
        val jade = take("jade audition")
        assertEquals(2, jade.size)
        assertEquals(2, jade.distinct().size)
        check(jade.all { it.startsWith("Jade") })
        selectTone(DropTone.Crisp)
        check(take("crisp audition").single().startsWith("Crisp"))
        startRound()
        fun caption() = compose.onNode(roundEvent).fetchSemanticsNode()
            .config[SemanticsProperties.Text].single().text
        val opening = caption()
        check(opening.isNotBlank())
        await("opposite seat calls pon") { cues.any { it.id.startsWith("Voice5Pon") } }
        await("caption follows the action") { exists(roundEvent and hasText("对家碰牌")) }
        await("stick and normal completion") {
            cues.lastOrNull()?.id == "Stick" && !exists(roundEvent) && exists(hasText("连续试听"))
        }
        val drops = cues.filter { it.id.startsWith("Crisp") }
        assertEquals(listOf("Crisp2", "Crisp1", "Crisp4", "Crisp7", "Crisp5"), drops.map { it.id })
        // Left, self, right, across, left. A different voice role never
        // changes the physical seat used to pan a call.
        assertEquals(listOf(1, 0, -1, 0, 1), drops.map { it.left.compareTo(it.right) })
        assertEquals(.82f * .74f, drops[0].left, .0001f)
        assertEquals(.82f * .86f, drops[1].left, .0001f)
        val draws = cues.filter { it.id.startsWith("Draw") }
        assertEquals(.82f * .69f, draws[0].left, .0001f)
        assertEquals(.82f * .22f, draws[1].right, .0001f)
        val voices = cues.filter { it.id.startsWith("Voice") }
        check(voices.all { it.left == it.right && it.rate == 1f })
        assertEquals(listOf("Crisp", "Draw", "Crisp", "Draw", "Crisp", "Voice5Pon",
            "Join", "Meld", "Crisp", "Draw", "Crisp", "Draw", "Voice7Reach", "Slam", "Stick"),
            take("round").map { it.trimEnd(Char::isDigit) })
        tap(hasTestTag("drop-back"))
        tap(hasTestTag("sound-audition"))
        tap(hasTestTag("sound-preview-table"))
        check(take("selected quick preview").single().startsWith("Crisp"))
        tap(hasTestTag("audition-back"))
        tap(hasTestTag("sound-back"))
        resumeTable()
        await("same pending decision") { exists(hasContentDescription(button, substring = true)) }
        assertSame(saved.board, ui.board)
        assertEquals(saved.id, ui.id)
        assertEquals(saved.step, ui.step)
        assertEquals(saved.marked, ui.marked)
        assertEquals(saved.lastChoice, ui.lastChoice)
        check(!ui.working && !ui.auto && !ui.viewing)
        check(take("return from round").isEmpty())
    }

    @Test
    fun dropRoundHonorsMuteStopToneChangesAndExit() = runTable {
        openTones()
        game.sound(false)
        await("master muted") { !ui.sound && !exists(roundKey and isEnabled()) }
        compose.onNode(roundKey).assertIsNotEnabled()
        selectTone(DropTone.Soft)
        game.tableVolume(0)
        game.sound(true)
        await("effects muted") { ui.sound && ui.tableVolume == 0 }
        selectTone(DropTone.Crisp)
        compose.onNode(roundKey).assertIsNotEnabled()
        check(take("muted choices").isEmpty())

        game.voiceVolume(0)
        game.tableVolume(82)
        await("effects only") { ui.voiceVolume == 0 && exists(roundKey and isEnabled()) }
        selectTone(DropTone.Soft)
        selectTone(DropTone.Soft)
        val samples = take("soft variations")
        assertEquals(2, samples.size)
        assertEquals(2, samples.distinct().size)
        check(samples.all { it.startsWith("Soft") })
        startRound()
        await("meld without a voice") { cues.any { it.id.startsWith("Meld") } }
        tap(roundKey)
        await("manual stop") { !exists(roundEvent) && exists(hasText("连续试听")) }
        val partial = take("effects only")
        check(partial.first().startsWith("Soft") && partial.none { it.startsWith("Voice") })
        hold(1000)
        check(take("no late landing").isEmpty())

        startRound()
        selectTone(DropTone.Full)
        await("tone change cancels round") { !exists(roundEvent) && exists(hasText("连续试听")) }
        val replacement = take("replace with one full drop")
        check(replacement.first().startsWith("Soft") && replacement.last().startsWith("Drop"))
        hold(1000)
        check(take("no old round").isEmpty())
        startRound()
        tap(hasTestTag("drop-back"))
        await("back in sound settings") { exists(hasTestTag("sound-drop-tone")) && !exists(roundEvent) }
        check(take("exit during playback").first().startsWith("Drop"))
        hold(1000)
        check(take("no round outside the page").isEmpty())
        assertEquals(step, ui.step)
    }

    private fun meld(fast: Boolean) {
        val count = buttons.size
        val before = checkNotNull(ui.board).eventsFor(0).length()
        tap(hasContentDescription(button, substring = true))
        await("meld") { ui.step == step + 1 && !ui.working }
        val events = checkNotNull(ui.board).eventsFor(0)
        check((before until events.length()).any {
            val event = events.getJSONObject(it)
            event.getString("type") == move && event.getInt("actor") == 0
        })
        await("voice and landing") { cues.any { it.id.startsWith("Meld") } && cues.any { it.id.startsWith("Voice") } }
        hold(450)
        val ids = take("meld fast=$fast")
        val voice = "Voice" + ui.voiceCast.self + if (move == "chi") "Chi" else "Pon"
        check(ids.filter { it.startsWith("Voice") }.single().startsWith(voice))
        val impact = ids.filter { it.startsWith("Join") || it.startsWith("Meld") }.map { it.take(4) }
        assertEquals(if (fast) listOf("Meld") else listOf("Join", "Meld"), impact)
        assertEquals("The call already has a table contact", count, buttons.size)
    }

    @Test
    fun standardMeldAndSilentReview() = runTable {
        meld(fast = false)
        openMenu()
        tap(hasTestTag("menu-replay"))
        await("paused replay") { ui.replay?.playing == false && exists(hasTestTag("replay-unit-hand")) }
        tap(hasTestTag("replay-unit-hand"))
        val initialSeek = !ui.atDecision
        if (initialSeek) tap(hasTestTag("replay-next-decision"))
        await("first decision") { ui.atDecision && ui.review?.index == 0 }
        tap(hasTestTag("replay-next-decision"))
        await("next decision") { ui.atDecision && ui.review?.index == 1 }
        hold(350)
        tap(hasTestTag("replay-prev-decision"))
        await("previous decision") { ui.atDecision && ui.review?.index == 0 }
        tap(hasTestTag("replay-return"))
        await("original menu") { !ui.viewing && exists(hasTestTag("menu-continue")) }
        check(take("silent replay seeks").isEmpty())
        assertEquals(listOf("Pick", "Page") + List(if (initialSeek) 4 else 3) { "Pick" } + "Skip",
            buttons.map { it.id })
        resumeTable()
        await("live hand") { ui.review == null && exists(hasContentDescription("菜单")) }
        hold(600)
        assertEquals(step + 1, ui.step)
        check(take("review and return").isEmpty())
    }

    @Test
    fun soundPanelsFitTheTableAndKeepSelection() = runTable {
        val capture = InstrumentationRegistry.getArguments().getString("capture") == "true"
        fun show(label: String, vararg tags: String) {
            hold(240)
            for (tag in tags) compose.onNode(hasTestTag(tag)).assertIsDisplayed()
            if (capture && Game.fixtureAspect == 0f) {
                report("screen=$label")
                hold(1800)
            }
        }
        openMenu()
        try {
            for (aspect in listOf(0f, 4f/3, 20f/9)) {
                compose.runOnUiThread { Game.fixtureAspect = aspect }
                hold(350)
                tap(hasTestTag("sound-settings"))
                show("settings", "sound-credits", "sound-audition", "sound-reading", "sound-mute-voice",
                    "sound-volume-music", "sound-mute-music", "music-audition",
                    "option-clicks", "click-preview-back", "click-preview-tap", "click-preview-ok")
                tap(hasTestTag("sound-audition"))
                show("audition", "sound-preview-table", "sound-preview-table-5", "sound-preview-3",
                    "cast-read-seat-3", "audition-back")
                tap(hasTestTag("audition-back"))
                tap(hasTestTag("sound-credits"))
                show("attribution", "credits-back")
                tap(hasTestTag("credits-back"))
                tap(hasTestTag("sound-cast"))
                show("actors", "cast-seat-3", "cast-role-0", "cast-role-7")
                tap(hasTestTag("cast-role-7"))
                show("custom", "cast-preset-3", "cast-role-7")
                await("custom selection") { exists(hasTestTag("cast-preset-3") and isSelected()) }
                tap(hasTestTag("cast-preset-0"))
                tap(hasTestTag("cast-back"))
                tap(hasTestTag("sound-reading"))
                show("readers", "cast-role-0", "cast-role-1", "reading-manual",
                    "cast-actor-reading", "cast-read-seat-0", "cast-read-seat-3")
                for (mode in listOf(ReadingMode.Brief, ReadingMode.Manual, ReadingMode.Full)) {
                    val tag = hasTestTag("reading-${mode.id}")
                    tap(tag)
                    await("selected reading") { exists(tag and isSelected()) }
                }
                tap(hasTestTag("reading-back"))
                tap(hasTestTag("sound-drop-tone"))
                tap(hasTestTag("drop-crisp"))
                await("crisp tone selected") { exists(hasTestTag("drop-crisp") and isSelected()) }
                tap(hasTestTag("drop-round"))
                await("round underway") { exists(hasTestTag("drop-event")) }
                show("tones", "drop-back", "drop-jade", "drop-full", "drop-crisp", "drop-soft", "drop-round", "drop-event")
                tap(hasTestTag("drop-back"))
                tap(hasTestTag("sound-back"))
                report("checked aspect=$aspect")
            }
        } finally {
            compose.runOnUiThread { Game.fixtureAspect = 0f }
        }
    }

    @Test
    fun previewChannelsFastMeldAndMute() = runTable {
        openMenu()
        tap(hasTestTag("option-speed"))
        await("fast") { ui.fast }
        tap(hasTestTag("sound-settings"))
        tap(hasTestTag("option-sound"))
        await("master off") { !ui.sound }
        hold(100)
        tap(hasTestTag("sound-audition"))
        compose.onNode(hasTestTag("sound-preview-table")).assertIsNotEnabled()
        compose.onNode(hasTestTag("sound-preview-0")).assertIsNotEnabled()
        tap(hasTestTag("audition-back"))
        tap(hasTestTag("option-sound"))
        await("master on") { ui.sound }
        game.tableVolume(0)
        game.voiceVolume(80)
        await("voice only") { ui.tableVolume == 0 && ui.voiceVolume == 80 }
        hold(200)
        tap(hasTestTag("sound-audition"))
        compose.onNode(hasTestTag("sound-preview-table")).assertIsNotEnabled()
        check(take("menu").isEmpty())
        for (seat in 0..3) {
            tap(hasTestTag("sound-preview-$seat"))
            await("preview seat $seat") { cues.any { it.id.startsWith("Voice$seat") } }
            hold(550)
            check(take("preview $seat").single().startsWith("Voice$seat"))
        }
        game.tableVolume(85)
        game.voiceVolume(0)
        await("table only") { ui.tableVolume == 85 && ui.voiceVolume == 0 }
        tap(hasTestTag("sound-preview-table"))
        compose.onNode(hasTestTag("sound-preview-0")).assertIsNotEnabled()
        await("preview table") { cues.any { it.id.startsWith("Jade") } }
        hold(550)
        check(take("table only").single().startsWith("Jade"))
        tap(hasTestTag("sound-preview-table-2"))
        hold(330)
        assertEquals(listOf("Join", "Meld"), take("two preview contacts").map { it.take(4) })
        tap(hasTestTag("audition-back"))
        tap(hasTestTag("sound-mute-table"))
        await("muted on screen") { ui.tableVolume == 0 }
        tap(hasTestTag("sound-cast"))
        tap(hasTestTag("cast-back"))
        tap(hasTestTag("sound-mute-table"))
        await("previous level restored") { ui.tableVolume == 85 }
        tap(hasTestTag("sound-mute-voice"))
        await("previous voice level restored") { ui.voiceVolume == 80 }
        tap(hasTestTag("sound-credits"))
        await("Japanese credits") { exists(hasText("VOICEVOX:", substring = true)) }
        tap(hasTestTag("credits-back"))
        game.voiceVolume(75)
        await("both channels") { ui.voiceVolume == 75 }
        val activity = compose.activity
        runner.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
        resumeTable()
        hold(400)
        check(take("menu return").isEmpty())
        meld(fast = true)
        game.sound(false)
        await("mute") { !ui.sound }
        hold(100)
        val board = checkNotNull(ui.board)
        val slot = board.actions().getJSONObject(0).getInt("index")
        val tile = hasTestTag("hand-$slot")
        tap(tile)
        await("selected while muted") { exists(tile and isSelected()) }
        hold(250)
        game.sound(true)
        await("unmute") { ui.sound }
        hold(300)
        check(take("muted and reenabled").isEmpty())
    }

    @Test
    fun winSkipAndReplay() = runTable {
        tap(hasContentDescription(button))
        val replay = hasText("重看结算")
        val caption = hasTestTag("spoken-yaku")
        await("audible win") { ui.board?.settled() == true && exists(caption) }
        val win = checkNotNull(ui.board).getJSONObject("result").getJSONArray("wins").getJSONObject(0)
        assertEquals(0, win.getInt("actor"))
        val bank = AudioBank.actorReadings[ui.voiceCast.self]
        val expected = readingLabels(checkNotNull(ui.board), win).mapNotNull { bank[it]?.tag }
        check(expected.isNotEmpty())
        val firstCue = readingCues(checkNotNull(ui.board), win).first { it.label in bank }
        check(cues.any { it.id == expected.first() && it.stream > 0 })
        val content = listOf(firstCue.name, firstCue.value).filter { it.isNotBlank() }.joinToString("  ")
        compose.onNode(caption).assertContentDescriptionEquals(content).assertIsDisplayed()
        if (InstrumentationRegistry.getArguments().getString("capture") == "true") {
            hold(150)
            runner.sendStatus(2, Bundle().apply { putString("stream", "\nscreen=spoken-yaku\n") })
            SystemClock.sleep(850)
        }
        await("finished win") { exists(replay) }
        await("auto read complete") { cues.count { it.id.isReading() } >= expected.size }
        val voice = if (win.getInt("target") == 0) "Voice0Tsumo" else "Voice0Ron"
        val first = take("win")
        check(first.filter { it.startsWith("Voice") }.single().startsWith(voice))
        assertEquals(expected, first.filter { it.isReading() })
        assertEquals(1, first.count { it == "Award" })
        tap(replay)
        tap(hasText("跳过"))
        await("skip") { exists(replay) }
        hold(300)
        compose.onNode(caption).assertDoesNotExist()
        check(take("skipped replay").isEmpty())
        tap(replay)
        await("active playback") { exists(caption) }
        compose.onNodeWithTag("seat-settlement").performTouchInput { click(center) }
        await("skip during narration") { exists(replay) && !exists(caption) }
        hold(1000)
        assertEquals(expected.take(1), take("skip during reading").filter { it.isReading() })
        tap(replay)
        await("replay playing") { exists(hasText("跳过")) }
        await("replay complete") { exists(replay) }
        await("replay narration complete") { cues.count { it.id.isReading() } >= expected.size }
        val second = take("full replay")
        assertEquals(expected, second.filter { it.isReading() })
        assertEquals(1, second.count { it == "Award" })
        assertEquals(1, second.count { it.startsWith("Reveal") })
        check(second.none { it.startsWith("Voice") })
        tap(hasText("结算明细"))
        val read = hasText("播报役种")
        tap(read)
        await("first yaku") { cues.any { it.id == expected.first() } }
        tap(hasText("停止播报"))
        hold(950)
        assertEquals(expected.take(1), take("stop reading"))
        tap(read)
        await("all yaku") { exists(read) && cues.size == expected.size }
        assertEquals(expected, take("reading in scoring order"))
        tap(read)
        await("read again") { cues.isNotEmpty() }
        tap(hasTestTag("result-back"))
        hold(1050)
        assertEquals(expected.take(1), take("stop on leaving details"))
    }

    @Test
    fun everySeatAndClipIsPlayable() = runTable {
        openMenu()
        tap(hasTestTag("sound-settings"))
        tap(hasTestTag("sound-audition"))
        hold(250)
        for (role in 0..7) {
            val seat = role % 4
            if (role == 4) {
                tap(hasTestTag("audition-back"))
                tap(hasTestTag("sound-cast"))
                tap(hasTestTag("cast-preset-1"))
                await("men") { ui.voiceCast == VoiceCast.Men && cues.isNotEmpty() }
                check(take("preset").single().startsWith("Voice4"))
                tap(hasTestTag("cast-back"))
                tap(hasTestTag("sound-audition"))
            }
            val samples = AudioBank.voices[role].values.flatten().map { it.tag }.toSet()
            repeat(samples.size) { index ->
                tap(hasTestTag("sound-preview-$seat"))
                await("seat $seat clip $index") { cues.size > index }
            }
            for (c in cues) {
                assertEquals(seat == 1, c.left < c.right)
                assertEquals(seat == 3, c.left > c.right)
            }
            val names = take("all calls role=$role seat=$seat")
            assertEquals(samples, names.toSet())
            assertEquals(samples.size, names.size)
        }
        for (i in listOf(1, 3)) {
            tap(hasTestTag("sound-preview-table-$i"))
            hold(180)
        }
        val effects = take("draw and stick")
        check(effects[0].startsWith("Draw") && effects[1] == "Stick")
        tap(hasTestTag("sound-preview-table-4"))
        hold(240)
        assertEquals(listOf("Slam", "Stic"), take("riichi").map { it.take(4) })
        tap(hasTestTag("sound-preview-table-5"))
        hold(550)
        assertEquals(listOf("Reve", "Awar"), take("reward").map { it.take(4) })
        tap(hasTestTag("sound-preview-table-5"))
        tap(hasTestTag("audition-back"))
        hold(480)
        check(take("leaving cancels delayed reward").single().startsWith("Reveal"))
    }

    @Test
    fun roleChangesAuditionAndLiveDeclaration() = runTable {
        openMenu()
        tap(hasTestTag("sound-settings"))
        tap(hasTestTag("sound-cast"))
        tap(hasTestTag("cast-preset-2"))
        await("mixed") { ui.voiceCast == VoiceCast.Mixed && cues.isNotEmpty() }
        check(take("mixed").single().startsWith("Voice0"))
        tap(hasTestTag("cast-seat-1"))
        tap(hasTestTag("cast-role-3"))
        await("seat 1 selected") { ui.voiceCast.right == 3 && cues.isNotEmpty() }
        check(cues.single().left < cues.single().right)
        check(take("right").single().startsWith("Voice3"))
        tap(hasTestTag("cast-back"))
        tap(hasTestTag("sound-reading"))
        for (mode in listOf(ReadingMode.Manual, ReadingMode.Full, ReadingMode.Brief)) {
            tap(hasTestTag("reading-${mode.id}"))
            await("reading mode") { ui.readingMode == mode }
            check(cues.isEmpty())
        }
        for (reader in listOf(0, 1)) {
            tap(hasTestTag("cast-role-$reader"))
            await("reader $reader") {
                !ui.actorReading && ui.voiceCast.reader == reader && cues.isNotEmpty() &&
                    !exists(hasTestTag("cast-read-seat-0"))
            }
            check(take("narration").single().startsWith("Read${reader}_"))
        }
        val cast = ui.voiceCast
        tap(hasTestTag("cast-actor-reading"))
        await("read in character") { ui.actorReading && cues.isNotEmpty() }
        assertEquals(listOf("Yaku0_pinfu"), take("self follows role"))
        for (seat in 0..3) {
            tap(hasTestTag("cast-read-seat-$seat"))
            await("read seat $seat") { cues.isNotEmpty() }
            val sample = if (seat == 0) "mangan" else "pinfu"
            assertEquals(listOf("Yaku${cast[seat]}_$sample"), take("actor reading $seat"))
            assertEquals(cast, ui.voiceCast)
        }
        tap(hasTestTag("reading-back"))
        tap(hasTestTag("sound-cast"))
        check(exists(hasTestTag("cast-seat-0") and isSelected()))
        tap(hasTestTag("cast-role-7"))
        await("self") { ui.voiceCast == VoiceCast(7, 3, 2, 7, 1) && cues.isNotEmpty() }
        check(take("self").single().startsWith("Voice7"))
        tap(hasTestTag("cast-preset-1"))
        await("compare men") { ui.voiceCast == VoiceCast.Men && cues.isNotEmpty() }
        check(take("men").single().startsWith("Voice4"))
        tap(hasTestTag("cast-preset-3"))
        await("restore custom") { ui.voiceCast == VoiceCast(7, 3, 2, 7, 1) && cues.isNotEmpty() }
        check(take("restored").single().startsWith("Voice7"))
        tap(hasTestTag("cast-back"))
        tap(hasTestTag("sound-audition"))
        tap(hasTestTag("sound-preview-0"))
        await("new preview") { cues.isNotEmpty() }
        check(take("selected role").single().startsWith("Voice7"))
        tap(hasTestTag("audition-back"))
        tap(hasTestTag("sound-back"))
        resumeTable()
        hold(300)
        meld(fast = false)
        val gameId = ui.id
        game.dropTone(DropTone.Soft)
        game.buttonSounds(false)
        game.restore(fresh = true)
        await("new session") { ui.id != gameId && !ui.working }
        hold(400)
        assertEquals(VoiceCast(7, 3, 2, 7, 1), ui.voiceCast)
        check(ui.actorReading && !ui.buttonSounds)
        assertEquals(ReadingMode.Brief, ui.readingMode)
        assertEquals(DropTone.Soft, ui.dropTone)
        check(take("fresh game").isEmpty())
        val tile = hasTestTag("hand-0")
        tap(tile)
        await("first tile selected") { exists(tile and isSelected()) }
        tap(tile)
        await("soft live landing") { cues.any { it.id.startsWith("Soft") } }
        check(take("live drop").none { it.startsWith("Crisp") || it.startsWith("Drop") || it.startsWith("Jade") })
    }

    @Test
    fun earlyDiscardKeepsThePreviousLandingButSuspensionCancelsIt() = runTable {
        val turn = JSONObject("""{"events":[[{"type":"start_game","id":0},
            {"type":"start_kyoku","kyoku":1},{"type":"tsumo","actor":3}]]}""")
        val draw = JSONObject(turn.toString()).apply {
            eventsFor(0).put(JSONObject("""{"type":"dahai","actor":3,"pai":"1m"}"""))
            eventsFor(0).put(JSONObject("""{"type":"tsumo","actor":0,"pai":"5p"}"""))
        }
        val discard = JSONObject(draw.toString()).apply {
            eventsFor(0).put(JSONObject("""{"type":"dahai","actor":0,"pai":"2s"}"""))
        }
        val visible = mutableStateOf(turn)
        val activity = compose.activity
        var player: TableAudio? = null
        compose.runOnUiThread {
            activity.setContent {
                val audio = rememberTableAudio()
                rememberTableBeat(audio, visible.value, PlayState(), motion = true, menu = false)
                SideEffect { player = audio }
            }
        }
        await("bank") { compose.runOnUiThread { player?.loaded == true } }
        fun show(board: JSONObject, duration: Long) {
            compose.runOnUiThread { visible.value = board }
            hold(duration)
        }
        // The old river tile continues moving while an early self discard starts.
        for (gap in listOf(80L, 160L, 240L)) {
            show(turn, 64)
            show(draw, gap)
            show(discard, 480)
            val drops = cues.filter { it.id.startsWith("Jade") }
            assertEquals(2, drops.size)
            check(drops[0].left > drops[0].right && drops[1].left == drops[1].right)
            val names = take("early discard $gap")
            check("Offer" !in names)
            assertEquals(gap == 240L, names.any { it.startsWith("Draw") })
        }
        show(turn, 64)
        show(draw, 80)
        // Foreground loss and return in the same Compose frame.
        compose.runOnUiThread {
            checkNotNull(player).foreground(false)
            checkNotNull(player).foreground(true)
        }
        hold(480)
        check(take("pause and resume before landing").isEmpty())
    }

    @Test
    fun declarationSlideAndManualOfferStaySeparateWithoutAnimation() = runTable {
        val before = JSONObject("""{"events":[[{"type":"start_game","id":0},
            {"type":"start_kyoku","kyoku":1},{"type":"tsumo","actor":3},{"type":"reach","actor":3}]],
            "players":[{},{},{},{"stage":true}]}""")
        val after = JSONObject(before.toString()).apply {
            eventsFor(0).put(JSONObject("""{"type":"dahai","actor":3,"pai":"1m"}"""))
            put("legal", org.json.JSONArray("""[[{"type":"pon","target":3,"pai":"1m"},{"type":"none"}]]"""))
        }
        val visible = mutableStateOf(before)
        val activity = compose.activity
        var table: Pair<TableAudio, TableBeat>? = null
        compose.runOnUiThread {
            activity.setContent {
                val audio = rememberTableAudio()
                val current = audio to rememberTableBeat(audio, visible.value, PlayState(), motion = false, menu = false)
                SideEffect { table = current }
            }
        }
        await("bank") { compose.runOnUiThread { table?.first?.loaded == true } }
        compose.runOnUiThread { visible.value = after }
        await("manual offer") { cues.any { it.id == "Offer" } }
        val gap = cues.last().at - cues.first().at
        check(gap >= 130) { "Offer masked the declaration tile ($gap ms)" }
        assertEquals(listOf("Slam", "Offe"), take("offer after declaration gap=${gap}ms").map { it.take(4) })
        compose.runOnUiThread { visible.value = before }
        hold(80)
        compose.runOnUiThread { visible.value = after }
        await("declaration") { cues.any { it.id.startsWith("Slam") } }
        // Keep exactly this board visible. Dismissing the prompt must itself
        // silence the pending bell before the engine returns another board.
        compose.runOnUiThread { checkNotNull(table).second.dismissOffer() }
        hold(280)
        check(take("dismissed before offer").single().startsWith("Slam"))
    }

    @Test
    fun buttonFeedbackUsesThePreviewMixAndLeavesGameplayIndependent() = runTable {
        val player = compose.runOnUiThread {
            TableAudio().apply {
                open(runner.targetContext)
                foreground(true)
                configure(true, false, true, 82, 78, VoiceCast.Women)
                // This UI turn precedes the first decoder completion.
                button(ButtonSound.Ok)
            }
        }
        try {
            await("button bank") { compose.runOnUiThread { player.loaded } }
            check(buttons.isEmpty() && cues.isEmpty()) { "A cold click was replayed later" }
            val samples = listOf(
                Triple(ButtonSound.Tap, "Pick", .67f),
                Triple(ButtonSound.Back, "Skip", .51f),
                Triple(ButtonSound.Ok, "Decide", .55f),
                Triple(ButtonSound.Page, "Page", .46f)
            )
            for ((sound, name, gain) in samples) {
                val start = buttons.size
                compose.runOnUiThread {
                    player.button(sound)
                    player.previewButton(sound)
                }
                val pair = buttons.drop(start)
                assertEquals(listOf(name, name), pair.map { it.id })
                for (cue in pair) {
                    assertEquals(.82f * gain, cue.left, .0001f)
                    assertEquals(cue.left, cue.right, .0001f)
                    assertEquals(1f, cue.rate, .0001f)
                }
            }
            val start = buttons.size
            compose.runOnUiThread {
                player.apply {
                    click(ButtonSound.Tap) { button(ButtonSound.Ok) }
                    click(ButtonSound.Back) { previewDrop(DropTone.Jade) }
                    configure(true, true, false, 82, 78, VoiceCast.Women)
                    click(ButtonSound.Tap) { accept(true) }
                    click(ButtonSound.Tap) { bookmark() }
                    check(navigationStream > 0)
                    configure(true, true, false, 82, 78, VoiceCast.Women, buttonSounds = false)
                    assertEquals(0, navigationStream)
                    navigate()
                    confirm()
                    bookmark()
                    accept(false)
                    drop(0, false)
                    configure(true, false, false, 82, 78, VoiceCast.Women, reviewing = true,
                        buttonSounds = false)
                    button(ButtonSound.Page)
                    page()
                    decide()
                    configure(true, false, true, 82, 78, VoiceCast.Women, buttonSounds = false)
                    previewButton(ButtonSound.Tap)
                    previewRole(0, 0)
                    configure(true, false, true, 0, 78, VoiceCast.Women)
                    button(ButtonSound.Ok)
                    previewButton(ButtonSound.Back)
                    configure(false, false, true, 82, 78, VoiceCast.Women)
                    button()
                    configure(true, false, false, 82, 78, VoiceCast.Women, reviewing = true)
                    button(ButtonSound.Page)
                    button(ButtonSound.None)
                    check(navigationStream > 0)
                    foreground(false)
                    assertEquals(0, navigationStream)
                    button(ButtonSound.Ok)
                    foreground(true)
                }
            }
            assertEquals(listOf("Decide", "Mark", "Page"), buttons.drop(start).map { it.id })
            assertEquals(listOf("Jade", "Skip", "Pick", "Jade", "Voice0Reach"),
                take("table and previews stay independent").map { it.trimEnd(Char::isDigit) })
        } finally {
            compose.runOnUiThread { player.close() }
        }
    }

    @Test
    fun wholeBankAcceptsAllClips() = runTable(splitButtons = false) {
        val player = compose.runOnUiThread {
            TableAudio().also {
                it.open(runner.targetContext)
                it.foreground(true)
                it.configure(true, true, false, 80, 80, VoiceCast.Women)
            }
        }
        try {
            await("full audio bank") { compose.runOnUiThread { player.loaded } }
            assertEquals(0, compose.runOnUiThread { player.actorCacheSize })
            // Submit on the main thread, leaving a frame between groups.
            // Each submission must actually return a non-zero SoundPool stream.
            fun play(block: TableAudio.() -> Unit) {
                compose.runOnUiThread { player.stop(); player.block() }
                frame()
            }
            fun checkSeat(seat: Int, gain: Float) {
                val level = .8f * gain * if (seat == 2) .89f else 1f
                val cue = cues.last()
                assertEquals(if (seat == 1) level * .64f else level, cue.left, .0001f)
                assertEquals(if (seat == 3) level * .64f else level, cue.right, .0001f)
                check(cue.rate in .98f..1.02f)
            }
            for ((tone, clips, prefix) in listOf(
                Triple(DropTone.Jade, AudioBank.jades, "Jade"),
                Triple(DropTone.Full, AudioBank.drops, "Drop"),
                Triple(DropTone.Crisp, AudioBank.crisps, "Crisp"),
                Triple(DropTone.Soft, AudioBank.softs, "Soft")
            )) {
                val expected = (1..8).map { "$prefix$it" }.toSet()
                assertEquals(expected, clips.map { it.tag }.toSet())
                assertEquals(8, clips.size)
                check(clips.all { it.ms == 232 })
                compose.runOnUiThread {
                    player.configure(true, true, false, 80, 80, VoiceCast.Women, tone = tone)
                }
                val first = cues.size
                val levels = listOf(.86f, .74f, .74f, .74f, .67f, .56f, .56f, .56f)
                levels.forEachIndexed { i, gain ->
                    play { drop(i % 4, fast = i >= 4) }
                    checkSeat(i % 4, if (tone == DropTone.Jade) gain * .84f else gain)
                }
                assertEquals(expected, cues.drop(first).map { it.id }.toSet())
            }
            repeat(AudioBank.joins.size) { play { join(2) } }
            listOf(.69f, .22f, .22f, .22f, .69f * .53f).forEachIndexed { i, gain ->
                play { draw(i % 4, behindStick = i == 4) }
                checkSeat(i % 4, gain)
            }
            repeat(AudioBank.reveals.size) { play { reveal(1) } }
            repeat(AudioBank.slams.size) { play { slam(1, false) } }
            repeat(AudioBank.melds.size) { play { meld(1, false) } }
            play { deal(true); fan(1, 1); select(); offer(); settle(); stick(3) }
            play { accept(true); settle(true); bookmark(); confirm() }
            play {
                configure(true, false, false, 80, 80, VoiceCast.Women, reviewing = true)
                page()
                decide()
            }
            for (role in AudioBank.voices.indices) {
                val cast = VoiceCast(self = role)
                repeat(2) {
                    for (action in Call.entries) play {
                        configure(true, true, false, 80, 80, cast)
                        declare(SpokenCall(0, action))
                    }
                }
            }
            for ((index, readings) in AudioBank.readings.withIndex()) {
                val cast = VoiceCast(reader = index)
                for (name in readings.keys) play {
                    configure(true, true, false, 80, 80, cast)
                    announce(name)
                }
            }
            val expected = AudioBank.all.map { it.tag }
            assertEquals(326, expected.size)
            assertEquals(326, expected.toSet().size)
            assertEquals(expected.size, cues.size)
            assertEquals(expected.toSet(), cues.map { it.id }.toSet())
            check(cues.all { it.stream > 0 && it.left > 0f && it.right > 0f })
            report("all ${cues.size} distinct game sounds accepted")
            cues.clear()
            checkActorBank(player)
        } finally {
            compose.runOnUiThread { player.close() }
        }
        assertEquals(0, compose.runOnUiThread { player.actorCacheSize })
    }

    private fun checkActorBank(player: TableAudio) {
        val original = AudioBank.readings.first()
        assertEquals(84, original.size)
        assertEquals(8, AudioBank.actorReadings.size)
        val resources = AudioBank.all.map { it.resource }.toMutableSet()
        for ((role, bank) in AudioBank.actorReadings.withIndex()) {
            assertEquals(original.keys, bank.keys)
            for ((name, clip) in bank) {
                val key = original.getValue(name).tag.substringAfter('_')
                assertEquals("Yaku${role}_$key", clip.tag)
                check(clip.ms > 0 && clip.resource != 0 && resources.add(clip.resource)) { clip.tag }
            }
        }
        // Three samples per role cross the cache limit without playing 672 lines.
        compose.runOnUiThread { player.configure(true, false, true, 80, 80, VoiceCast.Women) }
        val expected = mutableListOf<String>()
        for (name in listOf("平和", "满贯", "立直")) for ((role, bank) in AudioBank.actorReadings.withIndex()) {
            expected.add(bank.getValue(name).tag)
            compose.runOnUiThread { player.previewReading(role % 4, role) }
            await(expected.last()) { cues.size >= expected.size }
            check(compose.runOnUiThread { player.loaded && player.actorCacheSize in 1..TableAudio.ACTOR_CACHE_LIMIT })
        }
        assertEquals(expected, take("actor previews"))
        assertEquals(TableAudio.ACTOR_CACHE_LIMIT, compose.runOnUiThread { player.actorCacheSize })
    }

    private fun checkNavigation(player: TableAudio) {
        compose.runOnUiThread {
            player.apply {
                fun menu(table: Int = 82, voice: Int = 78) =
                    configure(true, false, true, table, voice, VoiceCast.Women)
                fun table() = configure(true, true, false, 82, 78, VoiceCast.Women)
                table()
                navigate()
                val opening = navigationStream
                check(opening > 0)
                menu()
                assertEquals(opening, navigationStream)
                // A second scene change without a new tap ends the cue.
                table()
                assertEquals(0, navigationStream)
                menu()
                navigate(primary = true)
                val start = navigationStream
                check(start > 0)
                resetBoard()
                table()
                resetBoard()
                assertEquals(start, navigationStream)
                stop()
                assertEquals(0, navigationStream)
                menu()
                navigate()
                val library = navigationStream
                check(library > 0)
                configure(true, false, false, 82, 78, VoiceCast.Women, reviewing = true)
                assertEquals(library, navigationStream)
                menu()
                assertEquals(0, navigationStream)
                navigate()
                menu(voice = 0)
                check(navigationStream > 0)
                menu(table = 0)
                navigate()
                assertEquals(0, navigationStream)
                menu()
                navigate()
                foreground(false)
                navigate()
                assertEquals(0, navigationStream)
                foreground(true)
                navigate()
                configure(false, false, true, 82, 78, VoiceCast.Women)
                navigate()
                assertEquals(0, navigationStream)
                menu()
                navigate()
                previewDrop(DropTone.Full)
                assertEquals(0, navigationStream)
            }
        }
        assertEquals(.82f * .51f, cues[0].left, .0001f)
        assertEquals(.82f * .67f, cues[1].left, .0001f)
        check(cues.all { it.left == it.right })
        assertEquals(listOf("Skip", "Pick", "Skip", "Skip", "Skip", "Skip", "Skip", "Drop"),
            take("one navigation cue per press").map { it.trimEnd(Char::isDigit) })
    }

    private fun checkReadingCallbacks(player: TableAudio) {
        val activity = compose.activity
        val starts = CopyOnWriteArrayList<Pair<String, String?>>()
        val job = compose.runOnUiThread {
            player.configure(true, true, false, 82, 78, VoiceCast.Mixed)
            activity.lifecycleScope.launch {
                player.read(listOf("unknown", "平和", "满贯", "立直"), seat = 1) {
                    starts.add(it to cues.lastOrNull()?.id)
                    if (it == "满贯") player.stopReading()
                }
                player.configure(true, true, false, 82, 0, VoiceCast.Women)
                player.read(listOf("立直")) { starts.add(it to cues.lastOrNull()?.id) }
            }
        }
        await("reader callbacks") { job.isCompleted }
        check(!job.isCancelled)
        assertEquals(listOf("平和" to "Yaku5_pinfu", "满贯" to "Yaku5_mangan"), starts.toList())
        for (cue in cues) assertEquals(cue.right * .87f, cue.left, .0001f)
        assertEquals(listOf("Yaku5_pinfu", "Yaku5_mangan"), take("only accepted labels"))
    }

    private fun checkSelectedReader(player: TableAudio) {
        // Dealer 2 makes the seat index different from the wind index.
        val two = JSONObject("""{"wind":0,"kyoku":3,"oya":2,"honba":0,"result":{
            "deltas":[-3000,2000,0,1000],"scores":[22000,27000,25000,26000],"wins":[
            {"actor":1,"target":0,"han":2,"fu":30,"yaku":["立直","平和"]},
            {"actor":3,"target":0,"han":1,"fu":30,"yaku":["平和"]}]}}""")
        val draw = JSONObject("""{"wind":0,"kyoku":3,"oya":2,"honba":0,"result":{
            "deltas":[0,0,0,0],"scores":[25000,25000,25000,25000],"wins":[]}}""")
        val shown = mutableStateOf(two)
        val activity = compose.activity
        compose.runOnUiThread {
            player.configure(true, true, false, 82, 78, VoiceCast.Men)
            activity.setContent {
                ResultDetails(shown.value, ui.opponent, false, {}, {}, {}, {}, player, true)
            }
        }
        val read = hasText("播报役种")
        tap(read)
        await("first winner") { cues.isNotEmpty() }
        tap(hasText("南家和"))
        tap(read)
        await("only selected winner") { cues.size >= 2 && exists(read) }
        assertEquals(listOf("Yaku5_riichi", "Yaku7_pinfu"), take("switch winner during reading"))
        compose.runOnUiThread { shown.value = draw }
        tap(hasText("播报流局"))
        await("draw uses our seat") { cues.isNotEmpty() }
        assertEquals(listOf("Yaku4_draw"), take("draw"))
    }

    @Test
    fun reviewHasOnlyUserFeedbackAndObeysSoundGates() = runTable(splitButtons = false) {
        val player = compose.runOnUiThread {
            TableAudio().apply {
                open(runner.targetContext)
                foreground(true)
                configure(true, false, true, 82, 78, VoiceCast.Mixed)
                // The decoder cannot deliver onLoadComplete until this UI turn ends.
                previewReading(1, 5)
                previewReading(1, 5)
                stopReading()
            }
        }
        try {
            await("audio bank") { compose.runOnUiThread { player.loaded } }
            check(take("stopped cold previews").isEmpty())
            compose.runOnUiThread { player.previewReading(1, 5) }
            await("next actor preview") { cues.isNotEmpty() }
            assertEquals(listOf("Yaku5_riichi"), take("advance despite interrupted decode"))
            checkNavigation(player)
            checkReadingCallbacks(player)
            compose.runOnUiThread {
                player.apply {
                    configure(true, false, false, 82, 78, VoiceCast.Women, reviewing = true)
                    drop(0, false)
                    declare(SpokenCall(1, Call.Reach))
                    page()
                    page()
                    decide()
                    bookmark()
                    configure(true, false, false, 0, 78, VoiceCast.Women, reviewing = true)
                    decide()
                    bookmark()
                    configure(false, false, false, 82, 78, VoiceCast.Women, reviewing = true)
                    decide()
                    configure(true, true, false, 82, 78, VoiceCast.Women)
                    decide()
                    configure(true, false, false, 82, 78, VoiceCast.Women, reviewing = true)
                    foreground(false)
                    decide()
                }
            }
            assertEquals(listOf("Page", "Decide", "Mark"), take("study only"))

            // Lose foreground and return before another Compose frame. The
            // old preview must finish exactly once and never resume its timer.
            val events = CopyOnWriteArrayList<String>()
            compose.runOnUiThread {
                player.foreground(true)
                player.configure(true, false, true, 82, 78, VoiceCast.Women)
                player.previewRound(DropTone.Soft, VoiceCast.Women,
                    { events.add(it) }, { events.add("finished") })
            }
            await("opening preview contact") { cues.isNotEmpty() && events.isNotEmpty() }
            compose.runOnUiThread {
                player.foreground(false)
                player.foreground(true)
            }
            check(take("suspended preview").first().startsWith("Soft"))
            val stopped = events.toList()
            assertEquals("finished", stopped.last())
            assertEquals(1, stopped.count { it == "finished" })
            hold(1050)
            assertEquals(stopped, events.toList())
            check(take("preview stayed stopped after resume").isEmpty())
            checkSelectedReader(player)
        } finally {
            compose.runOnUiThread { player.close() }
        }
    }

    @Test
    fun winManualNarrationUsesDetailsOnly() = runTable {
        game.voiceCast(VoiceCast(self = 7))
        game.readingMode(ReadingMode.Manual)
        await("manual") { ui.readingMode == ReadingMode.Manual && ui.voiceCast.self == 7 }
        tap(hasContentDescription(button))
        await("finished") { exists(hasText("重看结算")) }
        val opening = take("manual mode")
        check(opening.any { it.startsWith("Voice7") })
        check(opening.none { it.isReading() })
        tap(hasText("结算明细"))
        tap(hasText("播报役种"))
        await("manual playback") { cues.any { it.id.startsWith("Yaku7_") } }
        tap(hasText("下一局"))
        await("next hand") { ui.board?.settled() == false && !ui.working }
        hold(850)
        val next = take("advance during a reading")
        assertEquals(1, next.count { it.isReading() })
        assertEquals(1, next.count { it == "Deal" })
    }

    @Test
    fun winNoMotionUsesTheChosenMaleVoices() = runTable {
        game.voiceCast(VoiceCast.Men)
        game.motion(false)
        await("male voices, no motion") { !ui.motion && ui.voiceCast == VoiceCast.Men }
        hold(140)
        tap(hasContentDescription(button))
        await("counted without animation") {
            ui.board?.settled() == true && cues.any { it.id == "Award" } && cues.any { it.id.isReading() }
        }
        val first = take("static result")
        check(first.single { it.startsWith("Voice") }.startsWith("Voice4"))
        check(first.filter { it.isReading() }.all { it.startsWith("Yaku4_") })
        check(first.none { it.startsWith("Reveal") || it == "Fan" })
        tap(hasText("结算明细"))
        game.actorReading(false)
        await("fixed male reader") { !ui.actorReading && ui.voiceCast == VoiceCast.Men }
        frame()
        tap(hasText("播报役种"))
        await("male reader") { cues.any { it.id.startsWith("Read1_") } }
        tap(hasText("回放与复盘"))
        await("replay after speech") { ui.replay != null && exists(hasTestTag("replay-return")) }
        hold(900)
        check(take("review interruption").single().startsWith("Read1_"))
    }
}
