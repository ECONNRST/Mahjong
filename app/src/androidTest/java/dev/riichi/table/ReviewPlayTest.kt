package dev.riichi.table

import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestName
import org.junit.runner.RunWith

/** Two hands on a disposable database. Real gestures, JNI and in-game playback. */
@RunWith(AndroidJUnit4::class)
class ReviewPlayTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val name = "review-play-${UUID.randomUUID()}.db"
    private lateinit var game: Game
    private val ui get() = game.state.value
    private val cues = CopyOnWriteArrayList<String>()
    private val buttons = CopyOnWriteArrayList<String>()
    private val method = TestName()
    private val emptyStart get() = method.methodName == "exampleFromEmptyLibraryKeepsTheLiveDeal"
    private val capture get() = InstrumentationRegistry.getArguments().getString("capture") == "true"

    private val fixture = object : ExternalResource() {
        override fun before() {
            assumeTrue(InstrumentationRegistry.getArguments().getString("fixture") == "true")
            check(BuildConfig.DEBUG && runner.targetContext.packageName == "dev.riichi.table.qa")
            check(Game.fixtureDb == null && TableAudio.testCue == null && TableAudio.testButtonCue == null)
            val journal = Journal(runner.targetContext, name)
            try {
                runBlocking {
                    if (emptyStart) return@runBlocking
                    MatchRules().use { rules ->
                        val id = journal.start(42)
                        var board = rules.open(42)
                        var hands = 0
                        var count = 0
                        var step = 0
                        while (hands == 0 || count < 5 || !board.needsPlayer()) {
                            check(step < 340)
                            val before = board
                            val decision = !before.settled() && before.needsPlayer()
                            val batch = if (before.settled()) {
                                hands++
                                count = 0
                                emptyList()
                            } else List(4) { before.getJSONArray("fallback").getInt(it) }
                            board = rules.advance(batch)
                            journal.commit(id, step++, batch, before, if (decision) batch[0] else -1,
                                decision && hands == 0 && (count == 0 || count == 2),
                                board.getBoolean("done"), board)
                            if (decision) count++
                        }
                    }
                }
            } catch (e: Throwable) {
                journal.close()
                runner.targetContext.deleteDatabase(name)
                throw e
            }
            journal.close()
            Game.fixtureDb = name
            TableAudio.testCue = { id, _, _, _, stream -> if (stream > 0) cues.add(id) }
            TableAudio.testButtonCue = { id, _, _, _, stream ->
                buttons.add(if (stream > 0) id else "rejected-$id")
            }
        }

        override fun after() {
            runner.runOnMainSync { Game.fixtureAspect = 0f }
            TableAudio.testCue = null
            TableAudio.testButtonCue = null
            Game.fixtureDb = null
            runner.targetContext.deleteDatabase(name)
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(method).around(fixture).around(FixtureScreen()).around(compose)

    private fun frame() {
        val target = SystemClock.uptimeMillis() + 16
        compose.mainClock.advanceTimeByFrame()
        val remaining = target - SystemClock.uptimeMillis()
        if (remaining > 0) SystemClock.sleep(remaining)
    }
    private fun hold(duration: Long = 230) {
        // Animations use the manual frame clock. A slow first layout can
        // consume a real-time delay before the entering panel has faded in.
        val stop = compose.mainClock.currentTime + duration
        while (compose.mainClock.currentTime < stop) frame()
    }
    private fun await(label: String, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 30_000
        while (!ready()) {
            check(ui.error == null) { "Waiting for $label failed ${ui.error}" }
            check(SystemClock.uptimeMillis() < end) {
                "Expected $label, live=${ui.id} step=${ui.step} review=${ui.review?.index} " +
                    "replay=${ui.replay?.frame?.step} library=${ui.library?.size} " +
                    "active=${ui.board?.needsPlayer()} settled=${ui.board?.settled()} " +
                    "working=${ui.working} notice=${ui.notice}"
            }
            frame()
        }
    }
    private fun shown(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private fun tap(matcher: SemanticsMatcher) {
        val target = matcher and isEnabled()
        await(target.description) { shown(target) }
        compose.onAllNodes(target)[0].assertIsDisplayed().performTouchInput { click() }
        hold(115)
    }
    private fun tap(tag: String) = tap(hasTestTag(tag))
    private fun menu() = tap(hasContentDescription("菜单"))
    private fun takeOver() {
        tap("replay-more")
        tap("replay-takeover")
    }

    private fun exact(index: Int, hints: Boolean) {
        await("recorded decision $index, hints=$hints") {
            val review = ui.review
            review != null && review.index == index && ui.replay?.frame?.step == review.current.step &&
                ui.reviewHints == hints && !ui.working && review.search == null && review.report == null &&
                shown(hasTestTag("review-hints")) &&
                if (hints) review.advice?.candidates?.isNotEmpty() == true && shown(hasTestTag("review-policy"))
                else review.advice == null && !shown(hasTestTag("review-policy"))
        }
        val toggle = compose.onNodeWithTag("review-hints").assertIsDisplayed()
        if (hints) toggle.assertIsOn() else toggle.assertIsOff()
        compose.onNodeWithTag("review-reveal").assertDoesNotExist()
        compose.onNodeWithTag("review-retry").assertDoesNotExist()
        compose.onNodeWithTag("replay-review").assertDoesNotExist()
        compose.onNodeWithTag("review-replay").assertDoesNotExist()
    }
    private fun shot(label: String, vararg tags: String) {
        hold()
        tags.forEach { tag ->
            val node = compose.onNodeWithTag(tag)
            await("visible $label/$tag") { node.isDisplayed() }
            node.assertIsDisplayed()
        }
        compose.waitForIdle()
        if (!capture) return
        runner.sendStatus(2, Bundle().apply { putString("stream", "\nscreen=$label\n") })
        hold(1870)
    }
    private fun table(test: () -> Unit) {
        val activity = compose.activity
        game = compose.runOnUiThread { ViewModelProvider(activity)[Game::class.java] }
        compose.mainClock.autoAdvance = false
        try {
            await("foreground game") {
                compose.runOnUiThread { activity.hasWindowFocus() } && (ui.hasDecisions || emptyStart) && !ui.working &&
                    shown(hasContentDescription("菜单")) && !shown(hasText("正在准备牌桌", substring = true))
            }
            hold(450)
            test()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun exampleFromEmptyLibraryKeepsTheLiveDeal() = table {
        val original = ui
        val activity = compose.activity
        fun back() {
            compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
            hold(250)
        }
        assertFalse(original.hasDecisions)
        menu()
        tap("menu-library")
        await("empty library") { ui.library?.isEmpty() == true }
        compose.runOnUiThread { Game.fixtureAspect = 4f / 3 }
        shot("empty-compact", "library-example")
        compose.runOnUiThread { Game.fixtureAspect = 0f }
        shot("empty", "library-example")
        val begin = SystemClock.uptimeMillis()
        compose.onAllNodesWithTag("library-example").assertCountEquals(1)
        tap("library-example")
        await("first example") { ui.review?.game == EXAMPLE_ID && !ui.working }
        exact(4, false)
        val sample = checkNotNull(ui.review)
        runner.sendStatus(2, Bundle().apply {
            putString("stream", "\nexampleMs=${SystemClock.uptimeMillis() - begin} choices=${sample.decisions.size} step=${sample.current.step}\n")
        })
        assertEquals(4, sample.index)
        assertTrue(sample.current.marked)
        assertFalse(sample.hintsVisible)
        assertNull(sample.advice)
        assertEquals("向听 AI", ui.opponent)
        val tile = sample.current.board.actions().getJSONObject(sample.current.selected)
        assertEquals("1s", tile.getString("pai"))
        shot("example", "review-hints", "review-report", "replay-more")
        back()
        await("example only") { ui.library?.singleOrNull()?.id == EXAMPLE_ID }
        assertSame(original.board, ui.board)
        assertEquals(original.id, ui.id)
        assertFalse(shown(hasText("#$EXAMPLE_ID", substring = true)))
        shot("example-list", "library-replay-$EXAMPLE_ID", "library-resume-$EXAMPLE_ID")
        tap("library-resume-$EXAMPLE_ID")
        await("read-only final scores") { ui.replay?.details == true && !ui.working }
        assertTrue(ui.replay!!.frame.board.getBoolean("done"))
        assertEquals(original.id, ui.id)
        assertSame(original.board, ui.board)
        back()
        await("return to final frame") { ui.replay?.details == false }
        back()
        await("return to library") { ui.library != null }
        tap("library-example")
        await("second opening") { ui.review?.index == 4 && !ui.working }
        assertNull(ui.review?.advice)
        takeOver()
        shot("example-confirm", "fork-confirm")
        tap("fork-confirm")
        await("independent example branch") { ui.parentId == EXAMPLE_ID && !ui.working }
        val branch = ui.id
        assertTrue(branch > original.id)
        assertEquals(sample.current.step, ui.step)
        assertEquals("Miai", ui.opponent)
        val hand = checkNotNull(ui.board).getJSONArray("hand")
        assertEquals(sample.current.board.getJSONArray("hand").toString(), hand.toString())
        val other = (0 until hand.length()).first { hand.getString(it) == "8p" }
        tap("hand-$other")
        tap("hand-$other")
        await("new line played") { ui.step > sample.current.step && ui.board!!.needsPlayer() && !ui.working }
        tap("branch-badge")
        shot("example-menu", "menu-parent")
        compose.onNodeWithTag("menu-parent").assert(hasText("看示例回放"))
        tap("menu-parent")
        await("return to exact example decision") { ui.replay?.frame?.step == sample.current.step && !ui.working }
        assertEquals(EXAMPLE_ID, ui.replay!!.game)
        assertEquals(branch, ui.id)
        tap("replay-return")
        tap("menu-continue")
        await("back at the played branch") {
            !ui.working && !ui.viewing && ui.id == branch && shown(hasTestTag("branch-badge"))
        }
        menu()
        tap("menu-library")
        await("fresh deal was retained") { ui.library?.size == 3 }
        val fresh = ui.library!!.single { it.id == original.id }
        val deal = checkNotNull(original.board)
        assertEquals(deal.getInt("kyoku"), fresh.kyoku)
        assertEquals(deal.getJSONArray("players").getJSONObject(0).getInt("score"), fresh.score)
        shot("example-fork", "library-entry-${original.id}", "library-entry-$branch", "library-entry-$EXAMPLE_ID")
        tap("library-compare-$branch")
        await("matching fork") { ui.forkComparison?.parentId == EXAMPLE_ID }
        shot("example-compare", "compare-summary")
        back()
        tap("library-resume-${original.id}")
        await("original fresh deal") { ui.id == original.id && !ui.working }
        assertEquals(original.board.toString(), ui.board.toString())
        assertEquals(0, ui.step)
    }

    @Test
    fun branchBeforeAndAfterCallingPon() = table {
        val original = ui
        menu()
        tap("menu-library")
        tap("library-example")
        await("example") { ui.review?.game == EXAMPLE_ID && !ui.working }
        val review = checkNotNull(ui.review)
        val offer = review.decisions.indexOfFirst { point ->
            val actions = point.board.actions()
            (0 until actions.length()).any { actions.getJSONObject(it).getString("type") == "pon" }
        }
        check(offer >= 0) { "Example no longer includes a pon offer" }
        if (offer == review.index - 1) {
            tap("replay-unit-hand")
            tap("replay-prev-decision")
        } else game.seek(offer)
        await("response window") { ui.review?.index == offer && !ui.working }
        val before = review.decisions[offer]
        val position = branchPosition(before.board)
        assertNotNull(position.tile)
        takeOver()
        shot("call-confirm", "fork-position", "fork-confirm")
        compose.onNodeWithTag("fork-position").assert(hasContentDescription("待回应", substring = true))
        tap("fork-confirm")
        await("take the call") { !ui.working && ui.parentId == EXAMPLE_ID && ui.step == before.step }
        val first = ui.id
        assertNotEquals(original.id, first)
        compose.onNode(hasContentDescription("过")).assertIsDisplayed()
        tap(hasContentDescription("碰", substring = true))
        await("post-pon discard") { !ui.working && ui.step == before.step + 1 && ui.board!!.needsPlayer() }
        val called = checkNotNull(ui.board)
        assertEquals("碰牌后", reviewMoment(called).context)
        assertEquals(position.tile, branchPosition(called).tile)
        assertEquals(11, called.getJSONArray("hand").length())
        val action = called.actions().getJSONObject(0)
        assertEquals("dahai", action.getString("type"))
        val slot = action.getInt("index")
        tap(hasContentDescription("添加书签"))
        await("pending mark") { ui.marked }
        tap("hand-$slot")
        tap("hand-$slot")
        await("next decision") {
            !ui.working && ui.step > before.step + 1 && ui.board!!.let { it.needsPlayer() || it.settled() }
        }
        val after = ui
        menu()
        tap("menu-replay")
        tap("replay-directory")
        tap("replay-bookmarks")
        tap("replay-mark-${before.step + 1}")
        await("saved post-pon position") { !ui.working && ui.review?.current?.step == before.step + 1 }
        assertTrue(ui.review!!.current.marked)
        takeOver()
        shot("called-confirm", "fork-position", "fork-confirm")
        compose.onNodeWithTag("fork-position").assert(hasContentDescription("自家已碰", substring = true))
        tap("fork-confirm")
        await("post-call branch") { !ui.working && ui.parentId == first && !ui.viewing }
        assertEquals(before.step + 1, ui.step)
        assertEquals(called.toString(), ui.board.toString())
        assertTrue(ui.marked)
        shot("called-branch", "branch-badge", "hand-$slot")
        assertFalse(shown(hasContentDescription("过")))
        tap("branch-badge")
        tap("menu-parent")
        await("back to first branch") { !ui.working && ui.id == first }
        assertEquals(after.step, ui.step)
        assertEquals(after.board.toString(), ui.board.toString())
        runner.sendStatus(2, Bundle().apply {
            putString("stream", "\nponBefore=${before.step} after=${before.step + 1} returned=${ui.step}\n")
        })
    }

    @Test
    fun branchAfterDeclaringReachStillRequiresTheDiscard() = table {
        menu()
        tap("menu-library")
        tap("library-example")
        await("example") { ui.review?.game == EXAMPLE_ID && !ui.working }
        val review = checkNotNull(ui.review)
        val point = review.decisions.indexOfFirst { d ->
            d.board.getJSONArray("players").getJSONObject(0).getBoolean("stage")
        }
        check(point > 0) { "Expected a declaration in this example" }
        val declaration = review.decisions[point - 1]
        val cut = review.decisions[point]
        assertEquals(cut.step, declaration.step + 1)
        assertEquals("reach", declaration.board.actions().getJSONObject(declaration.selected).getString("type"))
        game.seek(point)
        await("recorded riichi") { ui.review?.index == point && !ui.working }
        takeOver()
        shot("declared-confirm", "fork-position", "fork-confirm")
        compose.onNodeWithTag("fork-position").assert(hasContentDescription("已宣言立直", substring = true))
        cues.clear()
        tap("fork-confirm")
        await("live choice of discard") {
            !ui.working && ui.parentId == EXAMPLE_ID && ui.step == cut.step && !ui.viewing
        }
        val table = checkNotNull(ui.board)
        assertEquals("立直宣言", reviewMoment(table).context)
        val legal = table.actions()
        assertTrue(legal.length() > 0)
        val slots = (0 until legal.length()).map {
            val action = legal.getJSONObject(it)
            assertEquals("dahai", action.getString("type"))
            action.getInt("index")
        }.toSet()
        val target = "hand-${slots.first()}"
        await("permitted slot") { shown(hasTestTag(target) and isEnabled()) }
        for (slot in 0 until table.getJSONArray("hand").length()) {
            // All fourteen faces remain readable by accessibility services.
            // Only legal riichi discards should accept an action.
            val face = compose.onNodeWithTag("hand-$slot").assertIsDisplayed()
            if (slot in slots) face.assertIsEnabled() else face.assertIsNotEnabled()
        }
        val forbidden = (0 until table.getJSONArray("hand").length()).first { it !in slots }
        compose.onNodeWithTag("hand-$forbidden").performTouchInput { click() }
        hold()
        assertEquals(cut.step, ui.step)
        compose.onNodeWithTag("hand-$forbidden").assertIsNotSelected()
        tap(target)
        shot("declared-branch", "branch-badge", target)
        compose.onNodeWithTag(target).assertIsSelected()
        assertFalse(shown(hasText("取消")))
        tap(target)
        await("riichi discard committed") { ui.step > cut.step && !ui.working }
        val events = ui.board!!.eventsFor(0)
        val own = (0 until events.length()).map { events.getJSONObject(it) }.filter { it.optInt("actor", -1) == 0 }
        val i = own.indexOfLast { it.getString("type") == "reach" }
        assertTrue(i >= 0)
        assertEquals("dahai", own[i + 1].getString("type"))
        assertEquals(table.getJSONArray("hand").getString(slots.first()), own[i + 1].getString("pai"))
        runner.sendStatus(2, Bundle().apply {
            putString("stream", "\nreachStep=${cut.step} playable=${slots.size} committed=${ui.step}\n")
        })
    }

    @Test
    fun timelineBlindReviewAndRealBranch() = table {
        val saved = ui
        menu()
        shot("menu", "menu-replay", "menu-library", "assist-off", "assist-hint", "assist-auto")
        compose.onNodeWithTag("menu-review").assertDoesNotExist()
        tap("menu-replay")
        await("first frame") { ui.replay?.frame?.step == 0 }
        val marks = checkNotNull(ui.replay).decisions
        val fork = marks.first()
        assertEquals(0, fork.step)
        exact(0, false)
        shot("replay", "replay-more", "review-hints", "replay-timeline")
        tap("replay-next")
        await("moved one step") { ui.replay?.frame?.step == 1 }
        assertFalse(shown(hasTestTag("replay-takeover")))
        tap("replay-speed")
        shot("speed", "replay-speed-2.0")
        tap("replay-speed-2.0")
        await("2x") { ui.replay?.speed == 2f }
        cues.clear()
        tap("replay-play")
        await("play with actual impacts") {
            (ui.replay?.frame?.step ?: 0) >= 4 && cues.any { it.startsWith("Jade") }
        }
        tap("replay-play")
        await("pause") { ui.replay?.playing == false }
        val stable = ui.replay?.frame?.step
        hold(520)
        assertEquals(stable, ui.replay?.frame?.step)
        assertEquals(saved.step, ui.step)
        assertSame(saved.board, ui.board)
        tap("replay-unit-hand")
        tap("replay-next-decision")
        await("playable frame") {
            ui.review?.current?.step == ui.replay?.frame?.step && ui.replay?.frame?.step != stable
        }
        val focused = checkNotNull(ui.replay).frame
        shot("decision", "replay-more", "review-hints")
        compose.onNode(hasText(replayCaption(checkNotNull(ui.replay)), substring = true)).assertIsDisplayed()
        assertEquals(focused.step, ui.review!!.current.step)
        shot("blind", "review-hints", "review-report", "replay-timeline")
        assertFalse(shown(hasTestTag("review-policy")))
        tap("replay-directory")
        shot("rounds", "replay-round-0")
        tap("replay-round-0")
        await("start of first hand") { ui.review?.index == 0 }
        tap("replay-directory")
        tap("replay-bookmarks")
        shot("marks", "replay-mark-${marks[2].step}")
        tap("replay-mark-${marks[2].step}")
        await("second bookmark") { ui.review?.index == 2 }
        tap("review-hints")
        exact(2, true)
        assertEquals(2f, ui.replay!!.speed, 0f)
        shot("advice", "review-compare", "review-policy", "review-hints")
        tap("review-efficiency")
        await("actual efficiency table") { shown(hasTestTag("efficiency-count")) }
        shot("efficiency", "efficiency-outs", "efficiency-list")
        val chosen = checkNotNull(ui.review).current.selected
        val otherRow = compose.onAllNodes(hasAnyAncestor(hasTestTag("efficiency-list")) and hasClickAction())
            .fetchSemanticsNodes().first { !it.config[SemanticsProperties.Selected] && it.boundsInRoot.height > 32f }
        val key = otherRow.config[SemanticsProperties.TestTag]
        tap(key)
        compose.onNodeWithTag(key).assertIsSelected()
        tap("efficiency-actual")
        compose.onNodeWithTag(key).assertIsNotSelected()
        tap("efficiency-close")
        assertEquals(chosen, ui.review?.current?.selected)
        tap("review-hints")
        exact(2, false)
        assertEquals(marks[2].step, ui.replay?.frame?.step)
        takeOver()
        shot("confirm", "fork-confirm", "fork-cancel")
        tap("fork-cancel")
        assertEquals(saved.id, ui.id)
        assertEquals(marks[2].step, ui.replay?.frame?.step)
        tap("replay-directory")
        tap("replay-rounds")
        tap("replay-round-0")
        takeOver()
        tap("fork-confirm")
        await("live independent branch") { !ui.working && ui.parentId == saved.id && !ui.viewing }
        assertEquals(fork.step, ui.step)
        assertEquals(fork.board.getJSONArray("hand").toString(), ui.board!!.getJSONArray("hand").toString())
        assertTrue(ui.marked)
        val branch = ui.id
        shot("branch", "branch-badge")
        tap("branch-badge")
        tap("menu-library")
        await("unplayed branch") { shown(hasTestTag("library-compare-hint-$branch")) }
        compose.onNodeWithTag("library-compare-$branch").assertIsNotEnabled()
        shot("pending", "library-compare-$branch")
        tap("library-resume-$branch")
        await("still at the fork") { ui.library == null && ui.step == fork.step }
        val choices = ui.board!!.actions()
        val other = (0 until choices.length()).first {
            it != fork.selected && choices.getJSONObject(it).optString("type") == "dahai"
        }
        val tag = "hand-" + choices.getJSONObject(other).getInt("index")
        tap(tag)
        tap(tag)
        await("changed discard committed") { ui.step > fork.step && ui.board!!.needsPlayer() && !ui.working }
        val now = ui
        tap("branch-badge")
        shot("branchmenu", "menu-parent")
        compose.onNodeWithTag("menu-parent").assert(hasText("恢复原局"))
        tap("menu-parent")
        await("original recovered") { ui.id == saved.id && !ui.working }
        assertEquals(saved.step, ui.step)
        assertEquals(saved.board.toString(), ui.board.toString())
        menu()
        tap("menu-library")
        shot("library", "library-entry-$branch", "library-entry-${saved.id}")
        tap("library-branches")
        await("only branch") { !shown(hasTestTag("library-entry-${saved.id}")) }
        tap("library-compare-$branch")
        await("side by side") { shown(hasTestTag("compare-summary")) }
        val compared = checkNotNull(ui.forkComparison)
        assertEquals(fork.selected, compared.original.selected)
        assertEquals(other, compared.branch.selected)
        compose.onNodeWithTag("compare-all").assertIsSelected()
        shot("compare-all", "compare-all")
        tap("compare-diff")
        compose.onNodeWithTag("compare-diff").assertIsSelected()
        compose.onNodeWithTag("compare-total-parent").assertTextEquals("总进张 19种 69枚")
        compose.onNodeWithTag("compare-exclusive-parent").assertTextEquals("独有 0种 0枚")
        compose.onNodeWithTag("compare-total-child").assertTextEquals("总进张 26种 90枚")
        compose.onNodeWithTag("compare-exclusive-child").assertTextEquals("独有 7种 21枚")
        shot("compare", "compare-replay-parent", "compare-replay-child", "compare-summary")
        tap("compare-all")
        compose.onNodeWithTag("compare-all").assertIsSelected()
        val activity = compose.activity
        for ((label, id) in listOf("parent" to saved.id, "child" to branch)) {
            compose.onNodeWithTag("compare-review-$label").assertDoesNotExist()
            tap("compare-replay-$label")
            await("replay that choice") {
                ui.replay?.game == id && ui.replay?.frame?.step == fork.step && !ui.working
            }
            exact(0, false)
            assertEquals(id, ui.review!!.game)
            tap("review-hints")
            exact(0, true)
            assertEquals(if (label == "parent") fork.selected else other, ui.review!!.current.selected)
            tap("review-hints")
            exact(0, false)
            hold()
            if (label == "parent") compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
            else tap("replay-return")
            await("back to comparison") { shown(hasTestTag("compare-summary")) && !ui.working }
            compose.onNodeWithTag("compare-all").assertIsSelected()
        }
        tap("compare-diff")
        for ((tag, aspect) in listOf("compact" to 4f / 3f, "wide" to 20f / 9f)) {
            compose.runOnUiThread { Game.fixtureAspect = aspect }
            hold(180)
            shot("compare-$tag", "compare-close", "compare-diff", "compare-replay-parent", "compare-replay-child")
        }
        tap("compare-close")
        await("comparison closed") { ui.forkComparison == null }
        compose.onNodeWithTag("library-branches").assertIsSelected()
        compose.runOnUiThread { Game.fixtureAspect = 4f / 3f }
        shot("branchlist-compact", "library-compare-$branch", "library-resume-$branch")
        compose.runOnUiThread { Game.fixtureAspect = 0f }
        hold(220)
        assertEquals(saved.id, ui.id)
        assertEquals(saved.step, ui.step)
        tap("library-resume-$branch")
        await("branch preserved") { ui.id == branch && !ui.working }
        assertEquals(now.board.toString(), ui.board.toString())
        assertEquals(now.step, ui.step)
    }

    @Test
    fun returningToTheFirstChoiceRefreshesSlotZeroAndItsAdvice() = table {
        menu()
        tap("menu-replay")
        exact(0, false)
        tap("replay-unit-hand")
        hold(530)
        repeat(3) { attempt ->
            tap("replay-next-decision")
            exact(1, false)
            hold(450)
            tap("replay-prev-decision")
            exact(0, false)
            hold(450)
            compose.onNodeWithTag("hand-0").assertHasNoClickAction()
            tap("review-hints")
            await("read-only inspection") { shown(hasTestTag("review-hand-0")) }
            tap("review-hand-0")
            compose.onNodeWithTag("review-hand-0").assertIsSelected()
            hold(350)
            val automatic = attempt == 1
            val clock = compose.mainClock
            val start = clock.currentTime
            val probabilities = compose.onAllNodes(hasText("%", substring = true) and
                hasAnyAncestor(hasTestTag("review-policy")), useUnmergedTree = true)
            fun visible() = ui.reviewHints && ui.review?.advice?.candidates?.isNotEmpty() == true &&
                probabilities.fetchSemanticsNodes().isNotEmpty() && probabilities[0].isDisplayed()
            try {
                clock.autoAdvance = automatic
                compose.onNodeWithTag("review-policy-tab").performTouchInput { click() }
                if (automatic) compose.waitUntil(timeoutMillis = 15_000) { visible() }
                else await("visible probability") { visible() }
                compose.waitForIdle()
                assertFalse(shown(hasTestTag("review-blind")))
                probabilities[0].assertIsDisplayed()
                compose.onNodeWithTag("review-hints").assertIsOn()
            } finally {
                clock.autoAdvance = false
                runner.sendStatus(2, Bundle().apply {
                    putString("stream", "\nclockAuto=$automatic clockMs=${clock.currentTime-start} " +
                        "rendered=${game.fixtureVisibleReview}\n")
                })
            }
            tap("review-hints")
            exact(0, false)
        }
        tap("replay-return")
        tap("menu-continue")
        await("return to table") { !ui.viewing }
    }

    @Test
    fun reportComparesOnlyOneHandAndWaitsToRevealAnswers() = table {
        val saved = ui
        menu()
        tap("menu-replay")
        exact(0, false)
        val opening = checkNotNull(ui.review)
        val hand = opening.thisHand()
        assertTrue(hand.last < opening.decisions.lastIndex)
        cues.clear()
        buttons.clear()
        tap("review-report")
        // A second activation before the dialog takes focus must not
        // interrupt the worker or leave an unrelated retry underneath.
        game.openReport(opening.current.board)
        game.retryReview()
        await("per hand report complete") {
            ui.review?.report?.let { !it.running && it.answers.size == hand.count() } == true
        }
        val summary = checkNotNull(ui.review?.report)
        assertEquals(hand.toSet(), summary.answers.keys)
        assertTrue(summary.answers.all { (i, answer) -> opening.decisions[i].matchesAdvice(answer) != null })
        val different = hand.filter { i ->
            opening.decisions[i].matchesAdvice(summary.answers.getValue(i)) == false
        }
        assertTrue("Fixture should include a disagreement", different.isNotEmpty())
        assertNull(ui.review!!.advice)
        assertFalse(ui.review!!.hintsVisible)
        shot("report", "report-all", "report-different", "report-list")
        compose.onNodeWithTag("report-hidden-4").assertIsDisplayed()
        tap("report-different")
        compose.onNodeWithTag("report-list").performScrollToIndex(0)
        shot("disagreements", "report-jump-${different.first()}")
        // There are six disagreements but only five complete rows fit. Try
        // the last one and return to the same line without looking it up.
        val position = different.last()
        fun offset() = compose.onNodeWithTag("report-list").fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()
        compose.onNodeWithTag("report-list").performScrollToIndex(different.lastIndex)
        hold()
        val scrolled = offset()
        assertTrue("Expected a second page of disagreements", scrolled > 0f)
        tap("report-jump-$position")
        exact(position, false)
        hold(330)
        assertNull(ui.review!!.report)
        assertNull(ui.review!!.advice)
        assertFalse(ui.review!!.hintsVisible)
        assertEquals(listOf("Page", "Pick", "Pick"), buttons.toList())
        assertTrue("Analysis leaked game audio $cues", cues.isEmpty())
        tap("review-report")
        compose.onNodeWithTag("report-different").assertIsSelected()
        assertEquals(scrolled, offset(), .01f)
        tap("report-jump-$position")
        exact(position, false)
        tap("review-hints")
        exact(position, true)
        assertEquals(summary.answers.getValue(position), ui.review!!.advice)
        assertEquals(listOf("Page", "Pick", "Pick", "Page", "Pick", "Decide"), buttons.toList())
        assertTrue("Seeking leaked game audio $cues", cues.isEmpty())
        shot("disagree-answer", "review-compare")
        tap("review-report")
        compose.onNodeWithTag("report-different").assertIsSelected()
        assertEquals(scrolled, offset(), .01f)
        tap("report-close")
        assertEquals(summary.answers.getValue(position), ui.review!!.advice)
        tap("replay-return")
        tap("menu-continue")
        await("exit to live") { !ui.viewing }
        assertSame(saved.board, ui.board)
        assertEquals(saved.step, ui.step)
        menu()
        tap("menu-replay")
        tap("review-report")
        compose.onNodeWithTag("report-all").assertIsSelected()
        tap("report-close")
        tap("replay-return")
        await("exit new review") { !ui.viewing }
    }

    @Test
    fun directorySeekAndHandBoundaries() = table {
        game.mark(checkNotNull(ui.board))
        await("mark the pending move") { ui.marked }
        val saved = ui
        menu()
        tap("menu-replay")
        await("directory ready") { ui.replay?.frame?.step == 0 }
        val tape = checkNotNull(ui.replay)
        assertTrue(tape.pendingMark)
        val secondHand = tape.hands.last()
        assertEquals(2, tape.hands.size)
        assertTrue(secondHand in 2 until tape.total)
        val mark = tape.decisions.last { it.marked }
        tap("replay-play")
        await("first drop audible") { ui.replay!!.frame.step >= 1 && cues.any { it.startsWith("Jade") } }
        tap("replay-directory")
        await("paused on open") { ui.replay?.playing == false }
        val paused = ui.replay?.frame?.step
        shot("directory", "replay-round-$secondHand", "replay-end-${secondHand-1}")
        hold(540)
        assertEquals(paused, ui.replay?.frame?.step)
        tap("replay-directory-close")
        assertEquals(paused, ui.replay?.frame?.step)
        tap("replay-speed")
        tap("replay-speed-4.0")
        tap("replay-speed")
        tap("replay-stop-at-decision")
        val next = tape.decisions.first { it.step > checkNotNull(paused) }
        tap("replay-play")
        await("automatic stop before own move") {
            ui.replay?.playing == false && ui.replay?.frame?.step == next.step
        }
        hold(490)
        assertTrue(ui.replay!!.stopAtDecision)
        assertEquals(next.step, ui.replay!!.frame.step)
        val index = tape.decisions.indexOf(next)
        exact(index, false)
        tap("review-hints")
        exact(index, true)
        tap("review-hints")
        exact(index, false)
        assertEquals(next.step, ui.replay?.frame?.step)
        assertTrue(ui.replay!!.speed == 4f && ui.replay!!.stopAtDecision)
        tap("replay-speed")
        tap("replay-continuous")
        assertFalse(ui.replay!!.stopAtDecision)
        cues.clear()
        tap("replay-directory")
        tap("replay-round-$secondHand")
        await("second hand") { ui.replay?.frame?.step == secondHand }
        assertTrue(ui.replay!!.frame.label.endsWith("开局"))
        tap("replay-prev")
        await("previous settlement") { ui.replay?.frame?.board?.settled() == true }
        assertEquals(secondHand-1, ui.replay!!.frame.step)
        shot("settled", "replay-timeline")
        tap("replay-result")
        shot("archive-result", "result-summary")
        assertFalse(shown(hasText("下一局")))
        tap("result-back")
        assertEquals(secondHand-1, ui.replay!!.frame.step)
        assertFalse(ui.replay!!.playing)
        tap("replay-directory")
        tap("replay-bookmarks")
        shot("bookmarks", "replay-mark-${mark.step}")
        compose.onNodeWithTag("replay-mark-${tape.total}").assertIsDisplayed()
        tap("replay-mark-${mark.step}")
        await("bookmark jump") { ui.replay?.frame?.step == mark.step }
        assertEquals(mark.board.getJSONArray("hand").toString(),
            ui.replay!!.frame.board.getJSONArray("hand").toString())
        val timeline = compose.onNodeWithTag("replay-timeline")
        val beforeDrag = buttons.toList()
        timeline.performTouchInput { swipe(center, centerRight, durationMillis = 230) }
        await("last step on the rail") {
            ui.replay?.frame?.step == tape.total &&
                timeline.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current == tape.total.toFloat()
        }
        assertFalse(shown(hasTestTag("replay-takeover")))
        compose.onNodeWithTag("replay-resume").assertIsDisplayed()
        assertEquals(saved.board.toString(), ui.replay!!.frame.board.toString())
        timeline.performTouchInput { swipe(centerRight, centerLeft, durationMillis = 250) }
        await("first step") { ui.replay?.frame?.step == 0 }
        hold(470)
        assertEquals("The timeline is silent in both directions", beforeDrag, buttons.toList())
        assertTrue("Seeking played a sound $cues", cues.isEmpty())
        tap("replay-directory")
        tap("replay-bookmarks")
        tap("replay-mark-${tape.total}")
        await("pending choice") { ui.replay?.frame?.step == tape.total }
        assertEquals(0, tape.decisions.first().step)
        tap("replay-speed")
        tap("replay-stop-at-decision")
        tap("replay-play")
        await("rewind before the first discard") {
            ui.replay?.frame?.step == 0 && ui.replay?.playing == false
        }
        hold(540)
        assertEquals(0, ui.replay!!.frame.step)
        assertTrue("Rewinding played a sound $cues", cues.isEmpty())
        tap("replay-play")
        await("advance to the next decision") {
            ui.replay?.frame?.step == tape.decisions[1].step && ui.replay?.playing == false
        }
        tap("replay-directory")
        tap("replay-bookmarks")
        tap("replay-mark-${tape.total}")
        await("back to pending choice") { ui.replay?.frame?.step == tape.total }
        tap("replay-resume")
        await("table restored") { !ui.viewing }
        assertTrue(ui.marked)
        assertSame(saved.board, ui.board)
        assertEquals(saved.step, ui.step)
    }

    @Test
    fun systemBackRestoresArchivedResultAndLibraryFilter() = table {
        val saved = ui
        val activity = compose.activity
        fun back() {
            compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
            hold(240)
        }
        menu()
        tap("menu-library")
        tap("library-marked")
        tap("library-replay-${saved.id}")
        await("library replay") { ui.replay != null && !ui.working }
        val start = checkNotNull(ui.replay).frame.step
        val end = checkNotNull(ui.replay).hands[1] - 1
        tap("replay-directory")
        tap("replay-end-$end")
        await("end shortcut opens this archived result") {
            ui.replay?.frame?.step == end && ui.replay?.details == true && shown(hasTestTag("result-summary"))
        }
        assertFalse(shown(hasText("复盘本局")))
        assertFalse(shown(hasText("下一局")))
        back()
        await("return to the step before the shortcut") {
            ui.replay?.details == false && ui.replay?.frame?.step == start && shown(hasTestTag("replay-timeline"))
        }
        assertTrue(ui.replay?.playing == false)
        back()
        await("marked games still open") { ui.library != null && !ui.working }
        compose.onNodeWithTag("library-marked").assertIsSelected()
        tap("library-replay-${saved.id}")
        tap("review-hints")
        exact(0, true)
        val step = checkNotNull(ui.review).current.step
        val advice = ui.review?.advice
        tap("replay-more")
        tap("replay-result")
        await("same archived result from tools") { ui.replay?.frame?.step == end && ui.replay?.details == true }
        back()
        exact(0, true)
        assertEquals(step, ui.replay?.frame?.step)
        assertEquals(advice, ui.review?.advice)
        tap("replay-return")
        await("screen return restores the same filter") { ui.library != null && !ui.working }
        compose.onNodeWithTag("library-marked").assertIsSelected()
        tap("library-close")
        tap("menu-continue")
        await("stepwise return to the table") { !ui.viewing && ui.library == null && !ui.viaLibrary }
        assertSame(saved.board, ui.board)
        assertEquals(saved.step, ui.step)
    }

    @Test
    fun watchComparePracticeAndRecover() = table {
        val tour = InstrumentationRegistry.getArguments().getString("tour") == "true"
        fun phase(key: String, ms: Long) {
            if (tour) {
                runner.sendStatus(2, Bundle().apply {
                    putString("stream", "\nwalk=$key ms=${SystemClock.uptimeMillis()}\n")
                })
                hold(ms)
            } else if (ms > 0) hold(180)
        }
        val saved = ui
        game.speed(false)
        await("standard pace") { !ui.fast }
        menu()
        phase("ready", 3300)
        phase("open", 0)
        tap("menu-replay")
        await("opening") { ui.replay?.frame?.step == 0 }
        phase("opening", 910)
        tap("replay-speed")
        phase("speed", 1100)
        tap("replay-speed-2.0")
        tap("replay-speed")
        tap("replay-stop-at-decision")
        phase("start", 350)
        val points = checkNotNull(ui.replay).decisions
        for (i in 1..2) {
            tap("replay-play")
            await("stop at decision $i") {
                ui.replay?.frame?.step == points[i].step && ui.replay?.playing == false
            }
            phase("pause-$i", 700)
        }
        exact(2, false)
        phase("review", 1320)
        tap("review-report")
        await("analysis") {
            val r = ui.review?.report
            r != null && !r.running && r.answers.size == r.end - r.start + 1
        }
        phase("overview", 1800)
        val summary = checkNotNull(ui.review?.report)
        val alternatives = summary.answers.keys.sorted().filter { index ->
            val d = points[index]
            val answer = summary.answers.getValue(index)
            d.matchesAdvice(answer) == false && d.board.discardKey(d.selected) != null &&
                d.board.discardKey(answer.index) != null
        }
        val pivot = alternatives.first { it > 2 }
        val suggested = summary.answers.getValue(pivot).index
        tap("report-different")
        phase("focus", 1760)
        tap("report-jump-$pivot")
        exact(pivot, false)
        val source = points[pivot]
        val legal = source.board.actions()
        val alternative = (0 until legal.length()).first { action ->
            val key = source.board.discardKey(action)
            key != null && key != source.board.discardKey(source.selected) &&
                key != source.board.discardKey(suggested)
        }
        fun tile(action: Int) = "hand-" + legal.getJSONObject(action).getInt("index")
        phase("hints-off", 1300)
        tap("review-hints")
        exact(pivot, true)
        tap("review-${tile(alternative)}")
        phase("select", 530)
        compose.onNodeWithTag("review-${tile(alternative)}").assertIsSelected()
        assertEquals(source.selected, ui.review?.current?.selected)
        assertEquals(suggested, ui.review?.advice?.index)
        phase("answer", 2180)
        tap("review-efficiency")
        await("comparison loaded") { shown(hasTestTag("efficiency-advice")) }
        phase("outs", 1650)
        tap("efficiency-advice")
        phase("recommendation", 1840)
        tap("efficiency-close")
        phase("return", 560)
        takeOver()
        phase("question", 1720)
        tap("fork-confirm")
        await("created") { ui.parentId == saved.id && !ui.working && !ui.viewing }
        assertEquals(source.step, ui.step)
        val branch = ui.id
        phase("branch", 1840)
        tap(tile(suggested))
        phase("changed", 580)
        tap(tile(suggested))
        await("alternate play") { !ui.working && ui.step > source.step && ui.board!!.needsPlayer() }
        phase("next", 1180)
        tap("branch-badge")
        phase("menu", 1460)
        tap("menu-parent")
        await("original") { ui.id == saved.id && !ui.working }
        assertEquals(saved.board.toString(), ui.board.toString())
        phase("saved", 1200)
        menu()
        tap("menu-library")
        await("both entries") {
            shown(hasTestTag("library-entry-$branch")) && shown(hasTestTag("library-entry-${saved.id}"))
        }
        phase("library", 2250)
        tap("library-compare-$branch")
        await("shared decision") { shown(hasTestTag("compare-summary")) }
        assertEquals(source.step, ui.forkComparison?.branch?.step)
        assertEquals(suggested, ui.forkComparison?.branch?.selected)
        phase("comparison", 2850)
        phase("end", 2700)
    }

    @Test
    fun compactAndWideLayouts() = table {
        for ((suffix, ratio) in listOf("compact" to 4f / 3, "wide" to 20f / 9)) {
            compose.runOnUiThread { Game.fixtureAspect = ratio }
            hold(350)
            menu()
            tap("menu-library")
            shot("library-$suffix", "library-standings-${ui.id}", "library-replay-${ui.id}")
            tap("library-replay-${ui.id}")
            exact(0, false)
            shot("blind-$suffix", "review-hints", "replay-more", "replay-timeline")
            val legal = checkNotNull(ui.review).current.board.actions()
            val play = (0 until legal.length()).map { legal.getJSONObject(it) }
                .filter { it.optString("type") == "dahai" }
                .minBy { kotlin.math.abs(it.getInt("index") - 2) }
            val target = "review-hand-" + play.getInt("index")
            tap("review-hints")
            exact(0, true)
            tap(target)
            tap("review-policy-tab")
            await("policy visible") {
                ui.review?.advice != null && compose.onNodeWithTag("review-policy").isDisplayed() &&
                    shown(hasText("%", substring = true))
            }
            shot("advice-$suffix", "review-compare", "review-policy")
            tap("review-efficiency")
            await("compare valid choices") { shown(hasTestTag("efficiency-count")) }
            shot("efficiency-$suffix", "efficiency-list")
            tap("efficiency-close")
            tap("review-hints")
            exact(0, false)
            shot("watch-$suffix", "replay-timeline", "replay-more", "review-hints")
            tap("replay-return")
            tap("library-close")
            tap("menu-continue")
            await("returned to table") { !ui.viewing }
        }
    }
}
