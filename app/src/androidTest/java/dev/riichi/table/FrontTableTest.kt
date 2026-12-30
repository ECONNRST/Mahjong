package dev.riichi.table

import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Observe real SoundPool requests without mixing in voice lines or game events. */
internal fun FixtureTable.buttonFeedback(vararg expected: String, action: FixtureTable.() -> Unit) {
    val requests = CopyOnWriteArrayList<Pair<String, Int>>()
    check(TableAudio.testButtonCue == null)
    TableAudio.testButtonCue = { id, _, _, _, stream -> requests.add(id to stream) }
    try {
        action()
        hold(140)
        assertEquals(expected.toList(), requests.map { it.first })
        assertTrue("Failed button playback: $requests", requests.all { it.second > 0 })
    } finally {
        TableAudio.testButtonCue = null
    }
}

internal fun FixtureTable.assistNotice(mode: AssistMode, excluded: Boolean) {
    val message = if (excluded) "本场不计入统计，牌谱照常保存" else "使用提示或代打后，本场不计入统计"
    await("assistance menu: $mode, excluded=$excluded", 5_000) {
        ui.assist == mode && ui.assisted == excluded &&
            compose.onNode(hasTestTag("assist-statistics-note") and hasText(message)).isDisplayed()
    }
    node("assist-${mode.name.lowercase()}").assertIsSelected()
    node("assist-statistics-note").assertTextEquals(message)
}

/** Home is opt-in for instrumentation. Other fixtures still launch straight into a deal. */
@RunWith(AndroidJUnit4::class)
class FrontTableTest {
    private val table = FixtureTable(home = true)
    @get:Rule val rules = table.rules

    private fun FixtureTable.homeButtons() {
        node("home-example").assertDoesNotExist()
        node("home-sound").assertDoesNotExist()
        node("home-options").assertDoesNotExist()
        node("home-sparrow").assertIsDisplayed().assert(hasContentDescription("幺鸡，一索"))
        val records = node("home-library").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val settings = node("home-settings").assertIsDisplayed().assert(hasText("设置"))
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Settings must appear below the records", settings.top >= records.bottom - 1f)
        assertEquals(records.left, settings.left, 2f)
        assertEquals(records.right, settings.right, 2f)
    }

    private fun FixtureTable.soundEntry(tag: String) {
        // The settings rail can scroll on shorter displays.
        if (!shown(tag)) {
            await("sound entry $tag composed") {
                compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
            }
            node(tag).performScrollTo()
            hold()
        }
        tap(tag)
    }

    private fun FixtureTable.returnHome() {
        menu()
        tap("menu-home")
        await("home after play") { shown("home-continue") && !ui.working }
        node("hand-0").assertDoesNotExist()
    }

    private fun FixtureTable.playing(id: Long? = null) {
        await("playable table", 60_000) {
            !ui.working && !ui.viewing && ui.library == null && ui.board?.needsPlayer() == true &&
                (id == null || ui.id == id) && !shown("home") && shown("hand-0")
        }
    }

    private fun FixtureTable.openSample() {
        node("home-example").assertDoesNotExist()
        tap("home-library")
        tap("library-example")
        await("sample at the fifth choice") {
            !ui.working && ui.replay?.game == EXAMPLE_ID && ui.review?.index == 4 &&
                ui.replay?.frame?.step == ui.review?.current?.step && shown("review-hints")
        }
        node("review-hints").assertIsOff()
        node("review-policy").assertDoesNotExist()
    }

    @Test
    fun scrollingRepairsOldScoresWithoutLeavingTheLibrary() = table.test {
        val active = ui.id
        val original = journal { it.latest() }
        val ids = journal { log ->
            MatchRules().use { engine ->
                List(9) { n ->
                    val seed = 42L + n
                    val board = engine.open(seed, south = n % 2 == 1)
                    val id = log.start(seed, board)
                    val moves = List(4) { board.getJSONArray("fallback").getInt(it) }
                    val after = engine.advance(moves)
                    // Simulate an older writer with a complete action log
                    // but no stored end-of-step balance for the three AIs.
                    log.commit(id, 0, moves, board, moves.first(), false, after.getBoolean("done"))
                    id
                }.also { log.activate(active) }
            }
        }
        tap("home-library")
        await("first page") { ui.library?.size == ids.size && shown("library-list") }
        val first = ids.first()
        val lastRow = ui.library!!.last()
        assertEquals(first, lastRow.id)
        assertTrue(lastRow.scoresPending)
        node("library-list").performScrollToIndex(ids.lastIndex)
        await("four balances on the previously offscreen row") {
            (0..3).all { seat ->
                val tag = "library-standing-$first-$seat"
                shown(tag) && description(tag).contains("25,000")
            }
        }
        tap("library-replay-$first")
        await("replay after in-place repair") {
            ui.replay?.game == first && shown("review-hints") && !ui.working
        }
        tap("replay-return")
        await("list scroll position retained") { shown("library-standing-$first-0") }
        tap("library-close")
        await("no change to the real table") { ui.id == active && shown("home-new") }
        assertEquals(original, journal { it.latest() })
    }

    @Test
    fun lanRoomsGateStartAndKeepTheWarmDeal() = table.test {
        await("warm east deal", 60_000) { !ui.working && ui.id > 0 && ui.board?.needsPlayer() == true }
        val warm = ui
        val original = journal { it.latest() }
        tap("home-new")
        shot("lan-list", "lan-list", "lan-refresh", "lan-create", "lan-cancel")
        node("new-match-east").assertDoesNotExist()
        node("new-match-south").assertDoesNotExist()
        tap("lan-refresh")
        tap("lan-create")
        tap("new-match-south")
        tap("new-match-confirm")
        shot("lan-waiting", "lan-table", "lan-start", "lan-leave")
        node("lan-start").assertIsNotEnabled()
        tap("lan-leave")
        await("left the waiting room") { shown("lan-list") && !shown("lan-table") }
        back()
        await("closed the LAN list") { shown("home-new") && !shown("lan-list") }
        assertSame(warm.board, ui.board)
        assertEquals(original, journal { it.latest() })

        chooseRoomFormat()
        node("new-match-east").assertIsSelected()
        tap("new-match-confirm")
        tap("lan-ai-2")
        tap("lan-ai-1")
        node("lan-start").assertIsNotEnabled()
        tap("lan-ai-3")
        await("four occupied seats") { compose.onNode(hasTestTag("lan-start") and isEnabled()).isDisplayed() }
        tap("lan-ai-2")
        await("seat freed") { compose.onNode(hasTestTag("lan-start") and isNotEnabled()).isDisplayed() }
        tap("lan-ai-2")
        shot("lan-ready", "lan-ai-1", "lan-ai-2", "lan-ai-3", "lan-start")
        node("lan-start").assertIsEnabled()
        assertEquals(original, journal { it.latest() })
        tap("lan-start")
        playing(warm.id)
        node("lan-table").assertDoesNotExist()
        assertEquals(0, ui.step)
        assertSame(warm.board, ui.board)
        tap("hand-1")
        tap("hand-1")
        await("first discard on the same east deal") { ui.id == warm.id && ui.step > 0 && !ui.working }
        assertTrue(journal { checkNotNull(it.latest()).history.isNotEmpty() })
    }

    @Test
    fun southGameAssistAndScores() = table.test {
        // A new match is only committed by the final button, including
        // on first launch when the activity already has a warm table.
        val initial = ui.id
        compose.onAllNodes(hasText("四人东风战", substring = true)).assertCountEquals(0)
        shot("new-home", "home-new", "home-library", "home-settings")
        homeButtons()
        chooseRoomFormat()
        node("new-match-east").assertIsSelected()
        tap("new-match-south")
        node("new-match-south").assertIsSelected()
        shot("new-south", "new-match-east", "new-match-south", "new-match-confirm")
        tap("new-match-cancel")
        tap("lan-cancel")
        assertEquals(initial, ui.id)
        assertFalse(ui.board!!.getBoolean("south"))
        chooseRoomFormat()
        tap("new-match-south")
        startAiRoom()
        playing()
        val south = ui.id
        val deal = checkNotNull(ui.board)
        assertTrue(deal.getBoolean("south"))
        assertEquals(0, deal.getInt("wind"))
        assertTrue(journal { checkNotNull(it.load(south)).south })
        assertEquals(AssistMode.Off, ui.assist)
        node("live-hint").assertDoesNotExist()
        hold(1100)
        compose.onNode(hasContentDescription("四人南，本场 0，供托 0，东家 自家，南家 Miai 下家，西家 Miai 对家，北家 Miai 上家"))
            .assertIsDisplayed()
        shot("new-seats", "hand-0", "hand-13")
        menu()
        assistNotice(AssistMode.Off, excluded = false)
        tap("assist-hint")
        assistNotice(AssistMode.Hint, excluded = true)
        assertTrue(journal { checkNotNull(it.load(south)).assisted })
        shot("new-assist", "assist-off", "assist-hint", "assist-auto", "assist-statistics-note")
        tap("menu-continue")
        await("legal suggestion with control left to the player") {
            ui.assist == AssistMode.Hint && ui.liveHint != null && shown("live-hint")
        }
        val suggestion = checkNotNull(ui.liveHint).index
        assertTrue(suggestion in 0 until deal.actions().length())
        val action = deal.actions().getJSONObject(suggestion)
        assertEquals("dahai", action.getString("type"))
        val slot = action.getInt("index")
        node("live-hint").assertHasNoClickAction()
        assertTrue(description("live-hint").contains("第${slot + 1}张"))
        shot("new-hint", "live-hint", "live-hint-slot-$slot", "hand-$slot")
        val marker = node("live-hint-slot-$slot").fetchSemanticsNode().boundsInRoot
        val tile = node("hand-$slot").fetchSemanticsNode().boundsInRoot
        assertTrue(marker.center.x in tile.left..tile.right)
        hold(900)
        assertSame(deal, ui.board)
        assertFalse(ui.auto)
        assertEquals(0, ui.step)
        assertTrue(journal { it.decisions(south).isEmpty() })
        menu()
        tap("assist-auto")
        assistNotice(AssistMode.Auto, excluded = true)
        tap("menu-continue")
        await("at least two automatic decisions", 60_000) {
            ui.auto && (ui.lastChoice?.step ?: 0) > 0 && shown("auto-takeover")
        }
        node("live-hint").assertDoesNotExist()
        tap("auto-takeover")
        await("back to manual play") {
            !ui.working && ui.assist == AssistMode.Off && !ui.auto && ui.board?.needsPlayer() == true
        }
        val paused = ui
        val save = journal { checkNotNull(it.load(south)) }
        assertTrue(save.south && save.assisted && save.history.size == paused.step)
        assertTrue(journal { it.decisions(south).size >= 2 })
        menu()
        assistNotice(AssistMode.Off, excluded = true)
        tap("menu-library")
        await("south game in history") { ui.library?.any { it.id == south && it.south } == true }
        node("library-review-$south").assertDoesNotExist()
        assertStandings(south)
        shot("new-records", "library-standings-$south", "library-stats", "library-example", "library-replay-$south")
        tap("library-stats")
        // This game is still running and cannot supply a final place.
        shot("new-statistics", "library-stats-close", "stats-empty", "stats-span-10")
        node("stats-empty").assertTextEquals("暂无可统计的完赛对局")
        node("stats-no-match").assertTextEquals("实战中用过提示或代打的对局不计入统计")
        node("stats-span-10").assertIsSelected()
        compose.onNodeWithText("统计数据开发中").assertDoesNotExist()
        tap("library-stats-close")
        assertStandings(south)
        tap("library-replay-$south")
        await("south replay") { ui.replay?.game == south && ui.review?.index == 0 && !ui.working }
        assertTrue(ui.visible!!.getBoolean("south"))
        node("review-hints").assertIsOff()
        node("review-reveal").assertDoesNotExist()
        node("replay-review").assertDoesNotExist()
        node("review-policy").assertDoesNotExist()
        tap("replay-unit-hand")
        shot("new-review", "review-hints", "replay-timeline", "replay-next-decision")
        tap("review-hints")
        await("opening analysis") { ui.review?.advice?.candidates?.isNotEmpty() == true && shown("review-policy") }
        shot("new-review-hints", "review-hints", "review-compare", "review-policy", "replay-timeline")
        val next = checkNotNull(ui.replay).decisions[1]
        tap("replay-next-decision")
        await("hints follow the next choice") {
            ui.replay?.frame?.step == next.step && ui.review?.index == 1 && ui.review?.advice != null &&
                shown("review-policy")
        }
        node("review-hints").assertIsOn()
        tap("review-hints")
        tap("replay-prev-decision")
        await("hints remain off after seeking") { ui.review?.index == 0 && ui.replay?.frame?.step == 0 }
        hold(340)
        node("review-hints").assertIsOff()
        node("review-policy").assertDoesNotExist()
        node("review-compare").assertDoesNotExist()
        node("review-outs").assertDoesNotExist()
        tap("replay-return")
        await("back to records") { ui.library != null && !ui.viewing && shown("library-close") }
        tap("library-close")
        await("back to quick settings") { shown("menu-continue") }
        tap("menu-continue")
        assertSame(paused.board, ui.board)
        assertEquals(save, journal { it.latest() })
        menu()
        chooseRoomFormat("menu-new")
        tap("new-match-east")
        startAiRoom()
        await("independent east game") { ui.id != south && !ui.working && shown("hand-0") }
        assertFalse(ui.board!!.getBoolean("south"))
        assertEquals(AssistMode.Off, ui.assist)
        menu()
        assistNotice(AssistMode.Off, excluded = false)
        tap("menu-library")
        tap("library-resume-$south")
        await("resumed south game") { ui.id == south && !ui.working && ui.library == null }
        assertEquals(paused.step, ui.step)
        assertEquals(paused.board.toString(), ui.board.toString())
        assertTrue(ui.assisted)
        assertEquals(save, journal { it.latest() })
    }

    private fun FixtureTable.assertStandings(id: Long) {
        val players = checkNotNull(ui.board).getJSONArray("players")
        val scores = List(4) { players.getJSONObject(it).getInt("score") }
        assertEquals(scores, ui.library!!.single { it.id == id }.scores)
        // Equal points use the original seat order, independent of dealer rotation.
        val order = scores.indices.sortedByDescending { scores[it] }
        val points = NumberFormat.getIntegerInstance(Locale.US)
        listOf("自家", "Miai 下家", "Miai 对家", "Miai 上家").forEachIndexed { seat, player ->
            val key = "library-standing-$id-$seat"
            node(key).assertIsDisplayed()
            val line = description(key).replace(" ", "")
            assertTrue(line, line.contains(player.replace(" ", "")))
            assertTrue(line, line.contains("第${order.indexOf(seat) + 1}名"))
            assertTrue(line, line.contains(points.format(scores[seat])))
        }
    }

    /** One uninterrupted user journey, including the formerly ambiguous
     * "resume current" from a library opened via the lobby. A real-time
     * walkthrough can be recorded with the same isolated journal. */
    @Test
    fun practiceFromHomeAndResumeActiveBranch() = table.test {
        val recording = InstrumentationRegistry.getArguments().getString("tour") == "true"
        fun phase(key: String, ms: Long) {
            if (recording) {
                report("walk=$key ms=${SystemClock.uptimeMillis()}")
                hold(ms)
            } else hold(180)
        }
        game.speed(false)
        await("standard pace") { !ui.fast }
        phase("ready", 3300)
        phase("open", 1600)
        openSample()
        val original = checkNotNull(ui.review).current
        phase("hints-off", 1260)
        tap("review-hints")
        await("policy answer") { ui.review?.advice != null && shown("review-outs-active") }
        val best = checkNotNull(ui.review?.advice).index
        val move = original.board.actions().getJSONObject(best)
        assertEquals("8p", move.getString("pai"))
        val slot = move.getInt("index")
        phase("probability", 1940)
        tap("review-hand-$slot")
        await("candidate preview") { description("review-outs-active").contains("八筒") }
        phase("select", 1660)
        tap("review-diff-current")
        await("efficiency comparison") { shown("efficiency-count") }
        phase("efficiency", 1680)
        tap("efficiency-close")
        tap("replay-directory")
        await("first count", 180_000) { ui.review?.stats?.complete == true && shown("review-differences-0") }
        val before = checkNotNull(ui.review?.stats)
        assertEquals(0, before.failed)
        phase("rates", 1870)
        tap("review-differences-0")
        await("round differences") { shown("review-differences-back") }
        phase("points", 1550)
        tap("review-differences-back")
        tap("replay-directory-close")
        tap("replay-unit-diff")
        phase("choice", 760)
        tap("review-diff-next")
        await("next disagreement") { (ui.review?.index ?: -1) > 4 && shown("review-diff-current") }
        phase("later", 1500)
        tap("review-diff-prev")
        await("back to original") { ui.review?.current === original && shown("review-diff-current") }
        phase("earlier", 950)
        tap("replay-more")
        tap("replay-takeover")
        phase("confirmation", 1450)
        tap("fork-confirm")
        playing()
        val fork = ui
        assertEquals(EXAMPLE_ID, fork.parentId)
        assertEquals(original.step, fork.step)
        phase("branch", 1600)
        tap("hand-$slot")
        await("new discard preview") { shown("hand-status") && description("hand-status").contains("八筒") }
        phase("chosen", 830)
        tap("hand-status")
        await("improving faces") { shown("hand-details") }
        phase("waits", 1520)
        tap("hand-status")
        tap("hand-$slot")
        await("next decision") { ui.step > fork.step && !ui.working && ui.board?.needsPlayer() == true }
        val next = ui
        phase("next", 1270)
        returnHome()
        phase("resume", 1100)
        tap("home-library")
        await("active branch") { shown("library-resume-${fork.id}") }
        phase("library", 1670)
        tap("library-resume-${fork.id}")
        await("return to branch") { ui.library == null && !shown("home") && shown("hand-status") }
        assertEquals(fork.id, ui.id)
        assertEquals(next.step, ui.step)
        assertSame(next.board, ui.board)
        phase("back", 1450)
        phase("end", 2200)
    }

    @Test
    fun assistedOpeningSurvivesRestartAndIsNeverReused() = table.test {
        // Restore before entering the table, as on process recreation.
        val first = ui
        game.assist(AssistMode.Hint, first.id)
        game.assist(AssistMode.Off, first.id)
        game.restore()
        await("assisted opening on cold home") {
            ui.board !== first.board && !ui.working && ui.assisted && shown("home-continue")
        }
        assertEquals(first.id, ui.id)
        assertEquals(AssistMode.Off, ui.assist)
        assertTrue(!ui.marked && !ui.hasDecisions && ui.step == 0)
        chooseRoomFormat()
        compose.onNodeWithText("本场会自动保存到「牌谱记录」。").assertIsDisplayed()
        startAiRoom()
        playing()
        assertNotEquals(first.id, ui.id)
        assertFalse(ui.assisted)
        assertTrue(journal { it.archive().any { record -> record.id == first.id } })
        returnHome()
        tap("home-library")
        tap("library-resume-${first.id}")
        playing(first.id)
        assertTrue(ui.assisted && !ui.marked && ui.step == 0)
    }

    @Test
    fun slowAutoCanBeStoppedBeforeItCommits() = table.test {
        chooseRoomFormat()
        startAiRoom()
        playing()
        val opening = ui
        for (viaMenu in listOf(false, true)) {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            game.fixtureBeforePrediction = {
                started.complete(Unit)
                try { release.await() } finally { stopped.complete(Unit) }
            }
            try {
                menu()
                tap("assist-auto")
                tap("menu-continue")
                await("long decision started") { started.isCompleted && shown("auto-takeover") }
                hold(540) // Longer than the fast opening timer.
                if (viaMenu) {
                    menu()
                    await("opening menu cancels prediction", 3_000) { stopped.isCompleted }
                    tap("assist-off")
                    tap("menu-continue")
                } else tap("auto-takeover")
                await("takeover while prediction is pending", 3_000) {
                    !ui.auto && !ui.working && stopped.isCompleted && shown("hand-0")
                }
            } finally {
                game.fixtureBeforePrediction = null
                release.complete(Unit)
            }
            hold(330)
            assertSame(opening.board, ui.board)
            assertEquals(opening.step, ui.step)
            assertTrue(ui.assisted && journal { checkNotNull(it.latest()).history.isEmpty() })
        }
        tap("hand-1")
        tap("hand-1")
        await("manual discard after takeover") { ui.step > 0 && !ui.working }
    }

    @Test
    fun untouchedDealCanContinueButIsNotArchivedOnNewGame() = table.test {
        game.speed(false)
        await("standard opening") { !ui.fast }
        val cues = CopyOnWriteArrayList<String>()
        check(TableAudio.testCue == null)
        TableAudio.testCue = { tag, _, _, _, stream -> if (stream > 0) cues.add(tag) }
        try {
            chooseRoomFormat()
            startAiRoom()
            playing()
            val empty = ui
            await("new deal") { shown("round-opening") && "Deal" in cues }
            assertEquals("东一局，自家坐庄", description("round-opening"))
            // A press during the title must go through on the very first tap.
            tap("hand-1")
            node("hand-1").assertIsSelected()
            node("round-opening").assertDoesNotExist()
            returnHome()
            tap("home-continue")
            playing(empty.id)
            assertEquals(0, ui.step)
            assertSame(empty.board, ui.board)
            hold(230)
            node("round-opening").assertDoesNotExist()
            assertEquals(1, cues.count { it == "Deal" })
            returnHome()
            chooseRoomFormat()
            shot("home-unplayed", "new-match-confirm", "new-match-cancel")
            compose.onNodeWithText("本场尚未操作，也没加书签，不会保存。").assertIsDisplayed()
            startAiRoom()
            playing()
            assertNotEquals(empty.id, ui.id)
            await("new match title") { shown("round-opening") }
            if (InstrumentationRegistry.getArguments().getString("capture") == "true") {
                hold(70)
                report("screen=round-opening")
                SystemClock.sleep(850)
            }
            hold(1080)
            node("round-opening").assertDoesNotExist()
            assertEquals(if (ui.fast) 1 else 2, cues.count { it == "Deal" })
            assertTrue(journal { it.archive().none { record -> record.id == empty.id } })
        } finally {
            TableAudio.testCue = null
        }
    }

    @Test
    fun nestedSettingsReturnOnePageAndPlayOneCue() = table.test {
        fun outside() {
            compose.onRoot().performTouchInput { click(percentOffset(.1f, .5f)) }
            hold()
        }
        tap("home-settings")
        buttonFeedback("Skip") { tap("click-preview-back") }
        buttonFeedback("Pick") { tap("click-preview-tap") }
        buttonFeedback("Decide") { tap("click-preview-ok") }
        tap("sound-audition")
        buttonFeedback("Skip") { back() }
        node("home-sound").assertIsSelected()
        tap("sound-drop-tone")
        buttonFeedback("Skip") { outside() }
        node("home-sound").assertIsSelected()
        buttonFeedback("Skip") { outside() }
        node("home-new").assertIsDisplayed()
        chooseRoomFormat()
        startAiRoom()
        playing()
        menu()
        tap("sound-settings")
        tap("sound-credits")
        buttonFeedback("Skip") { tap("credits-back") }
        node("home-sound").assertIsSelected()
        buttonFeedback("Skip") { back() }
        node("menu-continue").assertIsDisplayed()
        buttonFeedback("Skip") { outside() }
        playing()
        assertEquals(0, ui.step)
    }

    @Test
    fun gardenTiltAndSettings() = table.test {
        val keys = listOf("home-new", "home-library", "home-settings", "home-exit")
        fun keyBounds() = keys.associateWith { node(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        // The scene is oversized and clipped to the viewport. Compare the
        // actual layer origins before clipping, independently of the driver.
        fun origins() = listOf("garden-far", "garden-frame", "garden-table").associateWith {
            node(it).assertIsDisplayed().fetchSemanticsNode().positionInRoot
        }
        fun pose(x: Float, y: Float) {
            compose.runOnUiThread { GardenDebug.pose(x, y) }
            hold(950)
            compose.waitForIdle()
        }
        fun checkMotion(horizontal: Int, vertical: Int) {
            val (x, y) = compose.runOnUiThread { GardenDebug.x to GardenDebug.y }
            report("garden offset $x,$y")
            if (horizontal == 0) assertEquals(0f, x, .04f)
            else assertTrue("horizontal movement $x", x * horizontal > .55f)
            if (vertical == 0) assertEquals(0f, y, .04f)
            else assertTrue("vertical movement $y", y * vertical > .45f)
        }

        val saved = journal { it.latest() }
        try {
            assertTrue(ui.motion)
            pose(0f, 0f)
            checkMotion(0, 0)
            homeButtons()
            val origin = origins()
            val centered = keyBounds()
            shot("garden-center", "home-sparrow", "home-new", "home-library", "home-settings")
            for ((corner, horizontal, vertical) in listOf(
                Triple("top-left", -1, -1), Triple("top-right", 1, -1),
                Triple("bottom-right", 1, 1), Triple("bottom-left", -1, 1)
            )) {
                pose(horizontal * 9f, vertical * 7f)
                checkMotion(horizontal, vertical)
                val travel = origins().mapValues { (tag, point) -> point - origin.getValue(tag) }
                val far = travel.getValue("garden-far")
                val frame = travel.getValue("garden-frame")
                val table = travel.getValue("garden-table")
                report("garden $corner far=$far frame=$frame table=$table")
                assertTrue("opposite scenery at $corner", far.x * horizontal < 0 && far.y * vertical < 0)
                assertTrue("door at $corner", frame.x * horizontal > 0 && frame.y * vertical > 0)
                assertTrue("table closer than door at $corner",
                    (table.x - frame.x) * horizontal > 0 && (table.y - frame.y) * vertical > 0)
                for ((tag, bounds) in keyBounds()) {
                    val target = centered.getValue(tag)
                    assertEquals("$tag x at $corner", target.center.x, bounds.center.x, 1f)
                    assertEquals("$tag y at $corner", target.center.y, bounds.center.y, 1f)
                }
                shot("garden-$corner", "home-sparrow", "home-new", "home-library", "home-settings")
            }
            // The stick is the rightmost piece. At 4:3 and maximum travel
            // it should still be completely clear of the narrow lobby rack.
            aspect(4f / 3f)
            pose(30f, 0f)
            checkMotion(1, 0)
            homeButtons()
            shot("garden-compact-tilt", "home-sparrow", "home-new", "home-settings")
            aspect(0f)
            pose(9f, 7f)
            tap("home-settings")
            shot("garden-settings", "sound-back", "home-sound", "home-options", "option-sound")
            tap("home-options")
            tap("option-motion")
            await("motion disabled") { !ui.motion }
            tap("home-settings-back")
            pose(9f, 7f)
            checkMotion(0, 0)
            for ((tag, point) in origins()) {
                assertEquals("$tag re-centered", 0f, (point - origin.getValue(tag)).getDistance(), 1f)
            }
            shot("garden-motion-off", "home-sparrow", "home-new", "home-settings")
            tap("home-settings")
            tap("home-options")
            tap("option-motion")
            await("motion enabled") { ui.motion }
            tap("home-settings-back")
            hold(950)
            checkMotion(1, 1)
            homeButtons()
            assertEquals(saved, journal { it.latest() })
        } finally {
            compose.runOnUiThread { GardenDebug.clear() }
        }
    }

    @Test
    fun settingsTabsAndHomeWithAndWithoutProgress() = table.test {
        shot("settings-empty", "home-new", "home-library", "home-settings", "home-sparrow")
        homeButtons()
        node("home-continue").assertDoesNotExist()
        buttonFeedback("Pick") { tap("home-settings") }
        val previews = listOf("click-preview-back", "click-preview-tap", "click-preview-ok")
        shot("settings-sound", "sound-back", "home-sound", "home-options", "option-clicks")
        node("home-sound").assertIsSelected()
        node("home-options").assertIsNotSelected()
        val anchor = node("sound-back").fetchSemanticsNode().boundsInRoot.center
        buttonFeedback { tap("home-sound") }
        node("option-clicks").assertIsOn()
        previews.forEach { node(it).assertIsEnabled() }
        buttonFeedback { tap("option-clicks") }
        await("button sounds disabled independently") { ui.sound && !ui.buttonSounds }
        node("option-clicks").assertIsOff()
        previews.forEach { node(it).assertIsNotEnabled() }
        buttonFeedback("Decide") {
            tap("option-clicks")
            await("button feedback restored") { ui.buttonSounds }
        }
        buttonFeedback { tap("option-sound") }
        await("mute leaves the button preference intact") { !ui.sound && ui.buttonSounds }
        node("option-clicks").assertIsNotEnabled().assertIsOn()
        previews.forEach { node(it).assertIsNotEnabled() }
        buttonFeedback("Decide") {
            tap("option-sound")
            await("preview choices available again") { ui.sound && ui.buttonSounds }
        }
        previews.forEach { node(it).assertIsEnabled() }
        buttonFeedback("Pick") { tap("home-options") }
        shot("settings-game", "home-settings-back", "option-speed", "option-acceleration", "option-feedback", "option-motion")
        node("option-acceleration").assertIsOn()
        buttonFeedback("Pick") {
            tap("option-acceleration")
            await("force the original CPU kernel") { !ui.accelerated }
        }
        node("option-acceleration").assertIsOff()
        node("home-options").assertIsSelected()
        buttonFeedback { tap("home-options") }
        node("home-sound").assertIsNotSelected()
        val backKey = node("home-settings-back").fetchSemanticsNode().boundsInRoot.center
        assertEquals(anchor.x, backKey.x, 2f)
        assertEquals(anchor.y, backKey.y, 2f)
        tap("option-motion")
        await("table motion off") { !ui.motion }
        buttonFeedback("Pick") { tap("home-sound") }
        node("home-sound").assertIsSelected()
        tap("home-options")
        assertFalse(ui.motion)
        node("option-acceleration").assertIsOff()
        buttonFeedback("Pick") {
            tap("option-acceleration")
            await("enable automatic CPU selection") { ui.accelerated }
        }
        tap("option-motion")
        await("table motion restored") { ui.motion }
        back()
        await("system back goes straight to the lobby") { shown("home-new") && !shown("home-options") }
        chooseRoomFormat()
        startAiRoom()
        playing()
        hold(1100)
        shot("settings-seats", "hand-0", "hand-13")
        compose.onNode(hasContentDescription("四人东，本场 0，供托 0，东家 自家，南家 Miai 下家，西家 Miai 对家，北家 Miai 上家"))
            .assertIsDisplayed()
        tap(hasContentDescription("添加书签"))
        await("opening saved") { ui.marked }
        returnHome()
        shot("settings-resume", "home-continue", "home-new", "home-library", "home-settings", "home-sparrow")
        homeButtons()
        tap("home-settings")
        buttonFeedback("Skip") { tap("sound-back") }
        await("header back goes straight to the lobby") { shown("home-continue") }
        assertTrue(ui.marked)
    }

    @Test
    fun emptyHomeSettingsAndDirectPractice() = table.test {
        node("home-continue").assertDoesNotExist()
        shot("home-empty", "home-new", "home-library", "home-settings")
        homeButtons()
        tap("home-settings")
        tap("home-options")
        shot("home-settings", "home-settings-back", "home-options")
        tap("home-sound")
        shot("home-sound", "sound-back", "option-sound", "option-clicks")
        val cues = CopyOnWriteArrayList<String>()
        check(TableAudio.testCue == null)
        TableAudio.testCue = { tag, _, _, _, stream -> if (stream > 0) cues.add(tag) }
        try {
            tap("option-sound")
            await("muted on home screen") { !ui.sound }
            soundEntry("sound-audition")
            node("sound-preview-0").assertIsNotEnabled()
            tap("audition-back")
            soundEntry("option-sound")
            await("home preview enabled") { ui.sound }
            soundEntry("sound-audition")
            tap("sound-preview-0")
            await("default self preview") { cues.any { it.startsWith("Voice0") } }
            tap("audition-back")
            soundEntry("sound-cast")
            tap("cast-role-7")
            await("custom self preview") { ui.voiceCast.self == 7 && cues.any { it.startsWith("Voice7") } }
            shot("home-cast", "cast-role-7", "cast-seat-3")
            node("cast-seat-4").assertDoesNotExist()
            tap("cast-back")
            soundEntry("sound-reading")
            shot("home-readers", "cast-role-0", "cast-role-1", "cast-actor-reading")
            tap("reading-back")
            soundEntry("sound-drop-tone")
            shot("home-tones", "drop-back", "drop-round")
            tap("drop-back")
            soundEntry("sound-credits")
            shot("home-credits", "credits-back")
            tap("credits-back")
        } finally {
            TableAudio.testCue = null
        }
        tap("sound-back")
        openSample()
        val example = checkNotNull(ui.review)
        assertEquals(4, example.index)
        assertFalse(example.hintsVisible)
        assertNull(example.advice)
        back()
        await("sample returns to the library") { !ui.viewing && shown("library-example") }
        back()
        await("library returns to home") { shown("home-new") && !ui.viewing && ui.library == null }
        node("home-continue").assertDoesNotExist()
        openSample()
        tap("replay-more")
        tap("replay-takeover")
        tap("fork-confirm")
        playing()
        assertEquals(EXAMPLE_ID, ui.parentId)
        assertEquals(example.current.step, ui.step)
        assertEquals(example.current.board.getJSONArray("hand").toString(), ui.board!!.getJSONArray("hand").toString())
        shot("home-practice", "branch-badge")
        assertEquals(7, ui.voiceCast.self)
        returnHome()
        val branch = ui.id
        tap("home-continue")
        playing(branch)
        assertEquals(EXAMPLE_ID, ui.parentId)
    }

    @Test
    fun continueAndLoadPreserveBothGamesAndReturnRoutes() = table.test {
        chooseRoomFormat()
        startAiRoom()
        playing()
        assertEquals(0, ui.step)
        tap("hand-1")
        tap("hand-1")
        await("next human decision") {
            ui.step > 0 && !ui.working && ui.board?.needsPlayer() == true
        }
        val first = ui
        val original = journal { checkNotNull(it.latest()) }
        assertEquals(first.id, original.id)
        returnHome()
        for ((suffix, ratio) in listOf("compact" to 4f / 3, "wide" to 20f / 9)) {
            aspect(ratio)
            shot("home-$suffix", "home-continue", "home-new", "home-library", "home-settings", "home-exit")
            homeButtons()
        }
        aspect(0f)
        shot("home", "home-continue", "home-new", "home-library", "home-settings")
        homeButtons()
        tap("home-continue")
        await("same live decision") {
            !shown("home") && !ui.working && ui.id == first.id && ui.step == first.step &&
                compose.onNode(hasContentDescription("菜单")).isDisplayed()
        }
        assertEquals(first.board.toString(), ui.board.toString())
        returnHome()
        chooseRoomFormat()
        shot("home-confirm", "new-match-confirm", "new-match-cancel")
        compose.onNodeWithText("本场会自动保存到「牌谱记录」。").assertIsDisplayed()
        tap("new-match-cancel")
        tap("lan-cancel")
        assertEquals(original, journal { it.latest() })
        chooseRoomFormat()
        startAiRoom()
        playing()
        assertNotEquals(first.id, ui.id)
        assertEquals(0, ui.step)
        // A bookmark makes this unplayed opening a distinct resumable entry.
        tap(hasContentDescription("添加书签"))
        await("bookmarked opening") { ui.marked }
        val second = ui
        val bookmarked = journal { checkNotNull(it.latest()) }
        returnHome()
        tap("home-library")
        shot("home-library", "library-replay-${first.id}", "library-resume-${second.id}")
        tap("library-replay-${first.id}")
        await("review earlier game") { ui.review?.game == first.id && shown("review-hints") }
        node("review-hints").assertIsOff()
        back()
        await("back to saves") { !ui.viewing && ui.library != null && shown("library-resume-${first.id}") }
        back()
        await("library to home") { ui.library == null && shown("home-continue") }
        assertEquals(bookmarked, journal { it.latest() })
        tap("home-library")
        tap("library-resume-${first.id}")
        await("resume older save") {
            ui.id == first.id && !ui.working && ui.library == null && !shown("home") &&
                compose.onNode(hasContentDescription("菜单")).isDisplayed()
        }
        assertEquals(first.step, ui.step)
        assertEquals(first.board.toString(), ui.board.toString())
        assertEquals(original, journal { it.latest() })
        returnHome()
        tap("home-library")
        tap("library-resume-${second.id}")
        playing(second.id)
        assertTrue(ui.marked)
        assertEquals(second.board.toString(), ui.board.toString())
        journal {
            assertEquals(original, it.load(first.id))
            assertEquals(bookmarked, it.latest())
        }
        report("home saved=${first.id}/${first.step} resumed=${ui.id}/${ui.step} marked=${ui.marked}")
    }
}
