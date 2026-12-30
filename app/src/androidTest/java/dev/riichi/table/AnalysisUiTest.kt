package dev.riichi.table

import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnalysisUiTest {
    private val table = FixtureTable()
    @get:Rule val rules = table.rules

    private fun FixtureTable.openExample() {
        menu()
        tap("menu-library")
        tap("library-example")
        await("fifth choice in the example") { ui.review?.game == EXAMPLE_ID && !ui.working }
        hiddenHints(4)
    }

    private fun FixtureTable.hiddenHints(index: Int) {
        await("hints off at choice $index") {
            ui.review?.index == index && !ui.reviewHints && ui.replay?.frame?.step == ui.review?.current?.step &&
                shown("review-hints") && !shown("review-stats-panel") &&
                !shown("report-panel") && ui.review?.search == null
        }
        // Check after delayed prefetch too. Even accessibility nodes that
        // get merged into a button must not retain the previous answer.
        hold(340)
        val review = checkNotNull(ui.review)
        assertFalse(review.hintsVisible)
        assertNull(review.advice)
        val leaked = SemanticsMatcher("review detail while hints are off") { node ->
            val tag = node.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
            tag.startsWith("review-hand-") || tag.startsWith("review-prob-") || tag.startsWith("review-outs") ||
                tag in setOf("review-compare", "review-policy", "review-efficiency", "review-diff-current",
                    "hand-status", "hand-details", "efficiency-panel")
        }
        compose.onAllNodes(leaked or hasText("%", substring = true) or
            hasContentDescription("%", substring = true), useUnmergedTree = true).assertCountEquals(0)
        node("review-hints").assertIsOff()
        node("review-reveal").assertDoesNotExist()
        node("review-retry").assertDoesNotExist()
        for (seat in 1..3) {
            assertEquals(0, review.current.board.eventsFor(seat).length())
            assertEquals(0, review.current.board.actions(seat).length())
            assertFalse(review.current.board.getJSONArray("players").getJSONObject(seat).has("hand"))
        }
    }

    private fun FixtureTable.outs(name: String) {
        await("active discard $name") {
            shown("review-outs-active") && description("review-outs-active").let {
                it.contains(name) && it.contains("向听")
            }
        }
        val active = description("review-outs-active").replace(" ", "")
        assertTrue(active, active.contains("2向听") && active.contains("5种") && active.contains("14枚"))
    }

    @Test
    fun oddsAndOutsStayOnTheRightTilesAndDisappearOnRetry() = table.test {
        val live = ui
        openExample()
        val point = checkNotNull(ui.review).current
        val legal = point.board.actions()
        val actual = legal.getJSONObject(point.selected)
        assertEquals("1s", actual.getString("pai"))
        val originalSlot = actual.getInt("index")
        tap("replay-unit-diff")
        shot("analysis-blind", "review-hints", "review-diff-prev", "review-diff-next")
        // While hints are on, the face and meter share a hit target.
        // The read-only rack provides independent 3D face bounds.
        val bars = (0 until legal.length()).map { legal.getJSONObject(it) }
            .filter { it.getString("type") == "dahai" }.map { it.getInt("index") }
        val wide = 20f / 9
        aspect(wide)
        await("wide read-only rack") { bars.all { shown("hand-$it") } }
        val wideFaces = bars.associateWith { node("hand-$it").fetchSemanticsNode().boundsInRoot }
        aspect(0f)
        tap("review-hints")
        await("policy and discard meters") {
            ui.review?.advice?.candidates?.isNotEmpty() == true && shown("review-prob-$originalSlot")
        }
        val answer = checkNotNull(ui.review?.advice)
        val suggested = legal.getJSONObject(answer.index)
        assertEquals("8p", suggested.getString("pai"))
        val slot = suggested.getInt("index")
        val expected = answer.candidates.single { it.first == answer.index }.second
        val percent = String.format(Locale.US, "%.1f%%", expected * 100)
        outs("一索")
        shot("analysis-odds", "review-policy", "review-outs", "review-diff-current", "review-hand-$slot")
        node("review-hand-$originalSlot").assertIsSelected()
        tap("review-diff-current")
        await("compare the recommendation") { shown("efficiency-advice") && shown("efficiency-count") }
        node("efficiency-advice").assertIsSelected()
        node("efficiency-actual").assertIsNotSelected()
        back()
        node("efficiency-panel").assertDoesNotExist()
        node("review-hand-$originalSlot").assertIsSelected()
        outs("一索")
        for ((suffix, ratio) in listOf("compact" to 4f / 3, "wide" to wide)) {
            aspect(ratio)
            shot("analysis-odds-$suffix", "review-prob-$slot", "review-outs-active", "review-diff-current")
            val rail = node("replay-timeline").fetchSemanticsNode().boundsInRoot
            bars.forEach { i ->
                val bar = node("review-prob-$i").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val key = node("review-hand-$i").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertEquals("meter aligned at $i", key.center.x, bar.center.x, 2f)
                if (suffix == "wide") {
                    // In early turns a third river row does not need to be reserved.
                    val face = wideFaces.getValue(i)
                    assertEquals("meter centered on face $i", face.center.x, bar.center.x, 2f)
                    assertTrue("meter above face $i", bar.bottom <= face.top + 1f)
                    assertTrue("short early meter $bar at $i", bar.height > face.height * .34f)
                    if (i == slot) report("earlyRiver-wide index=$i meter=$bar face=$face")
                }
                assertTrue("meter above face $i", bar.bottom < key.center.y && key.bottom <= rail.top + 1)
                assertTrue(description("review-prob-$i").contains(tileName(point.board.getJSONArray("hand").getString(i))))
            }
            node("review-prob-$slot").assert(hasContentDescription(percent, substring = true))
        }
        aspect(0f)
        tap("review-policy-tab")
        node("review-policy-tab").assertIsSelected()
        node("review-outs-active").assertDoesNotExist()
        compose.onNode(hasTestTag("review-policy") and hasAnyDescendant(hasText(percent))).assertIsDisplayed()
        // Touch the meter itself, then the 3D face. Both change the preview
        // without changing the recorded choice or moving the live table.
        tap("review-prob-$slot")
        outs("八筒")
        node("review-outs-tab").assertIsSelected()
        node("review-hand-$slot").assertIsSelected()
        shot("analysis-outs", "review-outs", "review-hand-$slot")
        tap("review-efficiency")
        shot("analysis-details", "efficiency-outs", "efficiency-count", "efficiency-advice")
        node("efficiency-advice").assertIsSelected()
        node("efficiency-count").assertTextEquals("5 种 · 14 枚")
        val options = DiscardRows(point.board, discardEfficiency(point.board))
        val baseline = options.sorted.single { it.action == options.key(point.selected) }
        val different = options.sorted.take(4).first {
            it.shanten == baseline.shanten && it.improvements.keys != baseline.improvements.keys
        }
        tap("efficiency-choice-${different.action}")
        shot("analysis-delta", "efficiency-count", "efficiency-delta-0")
        val plus = different.improvements.keys - baseline.improvements.keys
        val minus = baseline.improvements.keys - different.improvements.keys
        for ((name, keys) in listOf("新增" to plus, "减少" to minus)) {
            for (face in keys) {
                val match = hasAnyAncestor(hasTestTag("efficiency-delta-0")) and
                    hasContentDescription("比实战$name", substring = true) and
                    hasContentDescription(tileName(face), substring = true)
                compose.onNode(match).assertIsDisplayed()
            }
        }
        report("delta action=${legal.getJSONObject(different.action).getString("pai")} plus=$plus minus=$minus")
        tap("efficiency-actual")
        node("efficiency-delta-0").assertDoesNotExist()
        tap("efficiency-close")
        node("review-hand-$originalSlot").performTouchInput { click(Offset(center.x, height * .78f)) }
        outs("一索")
        assertTrue(checkNotNull(ui.review).hintsVisible)
        tap("review-hints")
        hiddenHints(4)
        val face = node("hand-$slot").assertHasNoClickAction()
        repeat(2) { face.performTouchInput { click() } }
        hiddenHints(4)
        tap("review-hints")
        await("restored details") { ui.review?.advice == answer && shown("review-hand-$slot") }
        tap("review-hand-$slot")
        outs("八筒")
        assertEquals(point.selected, ui.review?.current?.selected)
        shot("analysis-retry", "review-policy", "review-compare", "review-prob-$slot")
        tap("review-hints")
        hiddenHints(4)
        tap("replay-return")
        tap("library-close")
        tap("menu-continue")
        await("original deal") { !ui.viewing && ui.library == null }
        assertSame(live.board, ui.board)
        assertEquals(live.step, ui.step)
        assertTrue(journal { it.decisions(live.id) }.isEmpty())
    }

    @Test
    fun thirdRiverRowLeavesRoomForEveryDiscardMeter() = table.test {
        val live = ui
        openExample()
        fun count(d: Decision) = d.board.getJSONArray("players").getJSONObject(0).getJSONArray("river").length()
        fun latest() = checkNotNull(ui.review).decisions.withIndex().filter { (_, d) ->
            val legal = d.board.actions()
            count(d) >= 13 && legal.length() == d.board.getJSONArray("hand").length() &&
                (0 until legal.length()).all { legal.getJSONObject(it).getString("type") == "dahai" }
        }.maxWithOrNull(compareBy<IndexedValue<Decision>> { count(it.value) }.thenBy { it.index })
        if (latest() == null) {
            // Keep a fixed fallback if future example content ends early.
            // Decline optional calls so the river stays intact through the draw.
            val id = journal { db ->
                MatchRules().use { rules ->
                    var board = rules.open(43L)
                    val id = db.start(43L, board)
                    var step = 0
                    while (!board.settled()) {
                        check(step < 180)
                        val moves = List(4) { seat ->
                            val legal = board.actions(seat)
                            fun find(type: String) = (0 until legal.length()).firstOrNull {
                                legal.getJSONObject(it).getString("type") == type
                            }
                            find("none") ?: find("dahai") ?: board.getJSONArray("fallback").getInt(seat)
                        }
                        val next = rules.advance(moves)
                        db.commit(id, step++, moves, board, if (board.needsPlayer()) moves[0] else -1,
                            marked = false, done = next.getBoolean("done"), after = next)
                        board = next
                    }
                    db.activate(live.id)
                    id
                }
            }
            game.review(id)
            await("long fallback deal") { ui.review?.game == id && !ui.working }
        }
        val (index, point) = checkNotNull(latest()) { "No three-row self river" }
        game.seek(index)
        val hand = point.board.getJSONArray("hand")
        val slots = 0 until hand.length()
        val views = listOf("-compact" to 4f / 3, "-wide" to 20f / 9, "" to 0f)
        for ((suffix, ratio) in views) {
            aspect(ratio)
            hiddenHints(index)
            await("projected rack$suffix") { slots.all { shown("hand-$it") } }
            val faces = slots.map { node("hand-$it").fetchSemanticsNode().boundsInRoot }
            val field = compose.onNode(hasContentDescription("本场 ", substring = true) and
                hasContentDescription("供托 ", substring = true)).fetchSemanticsNode().boundsInRoot
            // Project the nearest lower corner of the third row at felt
            // height. All its faces, including a turned tile, end above it.
            val camera = ExpectedTableProjection(field.width, field.height)
            val riverBottom = field.top + camera.riverBottom
            tap("review-hints")
            await("late policy$suffix", 60_000) {
                ui.review?.advice?.candidates?.isNotEmpty() == true && shown("review-prob-${slots.last}")
            }
            val answer = checkNotNull(ui.review?.advice)
            // The policy can name the first of two identical held copies.
            // The recommendation badge stays on the copy actually discarded.
            val match = point.board.discardKey(answer.index) == point.board.discardKey(point.selected)
            val recommended = point.board.actions().getJSONObject(if (match) point.selected else answer.index).getInt("index")
            val bar = "review-prob-$recommended"
            await("suggested probability$suffix") {
                shown(bar) && description(bar).let { it.contains("建议") && it.contains('%') }
            }
            hold()
            compose.onRoot().performTouchInput { click(faces.last().center) }
            await("rightmost face$suffix") {
                compose.onNode(hasTestTag("review-hand-${slots.last}") and isSelected()).isDisplayed()
            }
            compose.onRoot().performTouchInput { click(faces[recommended].center) }
            await("selected recommendation$suffix") {
                compose.onNode(hasTestTag("review-hand-$recommended") and isSelected()).isDisplayed() &&
                    shown("review-outs-active") && description("review-outs-active").let {
                    it.contains(tileName(hand.getString(recommended))) && it.contains("进张")
                }
            }
            node("review-hand-$recommended").assertIsSelected()
            val bars = slots.map { i ->
                val meter = node("review-prob-$i").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val hit = node("review-hand-$i").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val face = faces[i]
                assertEquals("left $i", face.left, meter.left, 2f)
                assertEquals("right $i", face.right, meter.right, 2f)
                assertTrue("meter covers river $i: $meter vs $riverBottom", meter.top >= riverBottom)
                assertTrue("meter covers face $i: $meter vs $face", meter.bottom <= face.top + 1)
                assertTrue("hit $i", hit.contains(face.center) && hit.contains(meter.center))
                assertTrue("end of rack $i", hit.right <= field.right + 1 && hit.bottom <= field.bottom + 1)
                meter
            }
            // On a high-density phone the minimum button sizes used to push
            // the toolbar into the top rack and over the outs tab.
            val tools = node("replay-tools").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val policy = node("review-policy").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val rackRight = field.center.x + minOf(.31f * field.height, .18f * field.width)
            assertTrue("tools cover rack$suffix: $tools vs $rackRight", tools.left >= rackRight - 1f)
            assertTrue("tools cover policy$suffix: $tools vs $policy", !tools.overlaps(policy))
            val ceiling = listOf("review-compare", "review-policy").maxOf { node(it).fetchSemanticsNode().boundsInRoot.bottom }
            assertTrue("analysis panel covers meters$suffix", ceiling <= bars.minOf { it.top } + 1)
            report("fullRiver$suffix index=$index step=${point.step} self=${count(point)} " +
                "gapPx=${bars.minOf { it.top } - riverBottom} last=${bars.last()} face=${faces.last()}")
            shot("analysis-full$suffix", "review-policy", "review-outs", bar, "review-hand-${slots.last}")
            tap("review-hints")
        }
        hiddenHints(index)
        tap("replay-return")
        await("original deal after late review") { !ui.viewing && !ui.working }
        assertSame(live.board, ui.board)
    }

    // Recompute hit rates from the raw legal actions and Miai answers. Do
    // not use the production agreement classifier or its rounded rates.
    private data class Counts(val first: Int, val topTwo: Int, val differences: List<Int>) {
        val total get() = first + differences.size
        fun display(n: Int) = if (total == 0) "—" else "${(100 * n + total / 2) / total}%"
        fun verify(stats: ChoiceStats) {
            assertEquals(0, stats.failed)
            assertEquals(total, stats.compared)
            assertEquals(first, stats.first)
            assertEquals(topTwo - first, stats.second)
            assertEquals(topTwo, stats.topTwo)
            assertEquals(differences, stats.differences)
        }
    }

    private fun recount(review: Review): Counts {
        val hand = checkNotNull(review.report)
        var first = 0
        var two = 0
        val differences = mutableListOf<Int>()
        for (i in hand.start..hand.end) {
            val point = review.decisions[i]
            val advice = hand.answers.getValue(i)
            assertNull(advice.error)
            fun key(index: Int): String {
                val move = point.board.actions().getJSONObject(index)
                return if (move.getString("type") == "dahai")
                    move.getString("pai") + "/" + move.getBoolean("tsumogiri")
                else "action/$index"
            }
            val selected = key(point.selected)
            val best = key(advice.index)
            val next = advice.candidates.sortedByDescending { it.second }
                .firstOrNull { key(it.first) != best } ?: continue
            if (selected == best) first++ else differences.add(i)
            if (selected == best || selected == key(next.first)) two++
        }
        return Counts(first, two, differences)
    }

    private fun FixtureTable.checkRates(tag: String, counts: Counts, suffix: String = "") {
        val first = compose.onNode(hasTestTag("$tag-first$suffix") and hasText(counts.display(counts.first)))
        val second = compose.onNode(hasTestTag("$tag-second$suffix") and hasText(counts.display(counts.topTwo - counts.first)))
        val topTwo = compose.onNode(hasTestTag("$tag-top-two$suffix") and hasText(counts.display(counts.topTwo)))
        await("rates for $tag$suffix") { first.isDisplayed() && second.isDisplayed() && topTwo.isDisplayed() }
        first.assertTextEquals(counts.display(counts.first))
        second.assertTextEquals(counts.display(counts.topTwo - counts.first))
        topTwo.assertTextEquals(counts.display(counts.topTwo))
        // Screen readers need the distinction even when rates happen to match.
        if (suffix.isEmpty()) {
            second.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                "次选符合率，仅计 Miai 排名第二的动作"))
            topTwo.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                "前二符合率，包含首选和次选"))
        }
    }

    @Test
    fun pauseResumeRecountAndJumpBetweenDifferences() = table.test {
        val original = ui
        openExample()
        val start = SystemClock.elapsedRealtime()
        tap("replay-directory")
        await("partial scan") { ui.review?.stats?.let { it.running && it.done > 0 } == true }
        tap("review-stats-pause")
        await("paused") { ui.review?.stats?.running == false && shown("review-stats-run") }
        val partial = checkNotNull(ui.review?.stats)
        val paused = partial.done
        assertTrue("pending decisions must be excluded", partial.compared <= paused && paused < partial.total)
        shot("analysis-rounds", "replay-round-list", "review-stats-run", "review-stats-first")
        hold(350)
        assertEquals(paused, ui.review?.stats?.done)
        assertNull(ui.review?.advice)
        assertFalse(checkNotNull(ui.review).hintsVisible)
        tap("review-stats-run")
        await("all example choices", 180_000) {
            ui.review?.stats?.let { it.complete && !it.running } == true && !shown("review-stats-pause")
        }
        val stats = checkNotNull(ui.review?.stats)
        assertEquals(58, stats.done)
        assertEquals(checkNotNull(ui.review).decisions.indices.toList(), stats.hands.flatMap { it.start..it.end })
        assertTrue(stats.hands.size > 1)
        assertEquals(0, stats.failed)
        report("scanMs=${SystemClock.elapsedRealtime() - start} paused=$paused done=${stats.done} " +
            "compared=${stats.compared} first=${stats.first} topTwo=${stats.topTwo}")
        shot("analysis-rates", "review-stats-first", "review-stats-top-two", "review-differences-0")
        for ((suffix, ratio) in listOf("compact" to 4f / 3, "wide" to 20f / 9)) {
            aspect(ratio)
            shot("analysis-rates-$suffix", "review-stats-progress", "review-stats-first-0",
                "review-stats-top-two-0", "review-differences-0")
        }
        aspect(0f)

        // Each local report is served from the scan cache. Read every
        // answer and compare both the per-hand and weighted overall UI.
        val counts = mutableListOf<Counts>()
        for ((position, hand) in stats.hands.withIndex()) {
            val tape = checkNotNull(ui.replay)
            val first = tape.decisions[hand.start].step
            val deal = tape.hands.last { it <= first }
            node("replay-round-list").performScrollToIndex(tape.hands.indexOf(deal))
            tap("replay-round-$deal")
            await("start of recorded round") { ui.replay?.frame?.step == deal }
            if (first != deal) {
                tap("replay-unit-hand")
                tap("replay-next-decision")
            }
            hiddenHints(hand.start)
            tap("review-report")
            await("per-hand answers") {
                ui.review?.report?.let { !it.running && it.answers.size == hand.total } == true
            }
            val review = checkNotNull(ui.review)
            assertEquals(hand.start, review.report?.start)
            assertEquals(hand.end, review.report?.end)
            val result = recount(review)
            result.verify(hand)
            counts.add(result)
            checkRates("report", result)
            if (position == 0) shot("analysis-report", "report-first", "report-top-two", "report-list")
            tap("report-close")
            tap("replay-directory")
            await("return to cached overview") { shown("replay-round-list") }
            node("replay-round-list").performScrollToIndex(tape.hands.indexOf(deal))
            checkRates("review-stats", result, "-${hand.start}")
        }
        val all = Counts(counts.sumOf { it.first }, counts.sumOf { it.topTwo }, counts.flatMap { it.differences })
        all.verify(stats)
        checkRates("review-stats", all)
        node("review-rate-denominator").assertTextEquals("可比 ${all.total} 手")
        assertTrue(4 in counts.first().differences)
        node("replay-round-list").performScrollToIndex(0)
        tap("replay-bookmarks")
        tap("replay-mark-${checkNotNull(ui.review).decisions[4].step}")
        hiddenHints(4)
        tap("review-hints")
        await("known disagreement") { shown("review-diff-current") && ui.review?.advice != null }
        tap("review-hints")
        hiddenHints(4)
        tap("replay-directory")
        tap("replay-rounds")
        tap("review-differences-0")
        checkRates("review-differences", counts.first())
        node("review-difference-total").assertTextEquals("分歧 ${counts.first().differences.size} 手")
        node("review-rate-denominator").assertTextEquals("可比 ${counts.first().total} 手")
        node("review-differences-list").performScrollToIndex(counts.first().differences.indexOf(4))
        shot("analysis-differences", "review-difference-4", "report-hidden-4")
        tap("review-difference-4")
        // A cached comparison must not override the user's switch.
        hiddenHints(4)
        tap("replay-unit-diff")
        val next = all.differences.first { it > 4 }
        tap("review-diff-next")
        hiddenHints(next)
        tap("review-diff-prev")
        hiddenHints(4)
        tap("review-hints")
        await("visible comparison") { shown("review-diff-current") }
        tap("review-diff-next")
        await("next revealed disagreement") {
            ui.review?.index == next && ui.review?.hintsVisible == true && ui.review?.advice != null &&
                shown("review-diff-current")
        }
        node("review-hints").assertIsOn()
        shot("analysis-next", "review-compare", "review-diff-current", "review-hints")
        tap("replay-return")
        await("live board preserved") { !ui.viewing && !ui.working }
        assertSame(original.board, ui.board)
        assertEquals(original.id, ui.id)
        assertEquals(original.step, ui.step)
    }
}
