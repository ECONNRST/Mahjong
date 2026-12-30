package dev.riichi.table

import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

/** Real records use a private QA journal. Dense charts use test-only sample data. */
@RunWith(AndroidJUnit4::class)
class StatisticsUiTest {
    private val table = FixtureTable(home = true)
    @get:Rule val rules = table.rules

    @Test
    fun completedOriginalFromRecords() = table.test {
        val active = ui.id
        val original = journal { it.latest() }
        val (id, place, hands) = journal { db ->
            // Record a complete, reproducible game with the same moves as our
            // teaching example. Both are on disk, but only one must count.
            db.ensureExample()
            val example = checkNotNull(db.load(EXAMPLE_ID))
            MatchRules().use { rules ->
                var board = rules.open(example.seed)
                val id = db.start(example.seed, board)
                example.history.forEachIndexed { step, batch ->
                    val own = !board.settled() && board.needsPlayer()
                    val after = rules.advance(batch)
                    db.commit(id, step, batch, board, if (own) batch.first() else -1,
                        marked = step == 0, done = after.getBoolean("done"), after = after)
                    board = after
                }
                check(board.getBoolean("done"))
                val scores = List(4) { board.getJSONArray("players").getJSONObject(it).getInt("score") }
                db.activate(active)
                Triple(id, 1 + scores.count { it > scores.first() }, 1 + example.history.count { it.isEmpty() })
            }
        }
        tap("home-library")
        tap("library-marked")
        shot("stats-records", "library-standings-$id", "library-standings-$EXAMPLE_ID", "library-stats")
        node("library-marked").assertIsSelected()
        buttonFeedback("Page") { tap("library-stats") }
        await("one completed game analyzed", 180_000) {
            shown("stats-match") && !shown("stats-progress")
        }
        node("stats-empty").assertDoesNotExist()
        node("stats-notice").assertDoesNotExist()
        node("stats-span-10").assertIsSelected()
        node("stats-average-rank").assertTextEquals("$place.00")
        // 35 of the 57 comparable decisions in seed 42 match the first choice.
        node("stats-average-match").assertTextEquals("61.4%")
        assertPoints("stats-rank", listOf("第1局 ${place}位"))
        assertPoints("stats-match", listOf("第1局 61%"))
        shot("stats-one", "stats-rank", "stats-match", "stats-all")
        buttonFeedback("Pick") { tap("stats-span-50") }
        node("stats-span-50").assertIsSelected()
        buttonFeedback { tap("stats-span-50") }
        buttonFeedback {
            node("stats-match").performTouchInput { swipeRight() }
        }
        assertPoints("stats-match", listOf("第1局 61%"))
        buttonFeedback("Page") { tap("stats-all") }
        shot("stats-one-total", "stats-top", "stats-total", "stats-lifetime-match")
        node("stats-total").assertTextEquals("1 场 · $hands 小局")
        node("stats-lifetime-rank").assertTextEquals("$place.00")
        node("stats-lifetime-match").assertTextEquals("61.4%")
        buttonFeedback("Page") { tap("stats-top") }
        node("stats-span-50").assertIsSelected()
        buttonFeedback { scrollToTotals() }
        node("stats-total").assertTextEquals("1 场 · $hands 小局")
        buttonFeedback("Skip") { back() }
        await("back to the previous filter") { shown("library-marked") && !shown("stats-panel") }
        node("library-marked").assertIsSelected()
        node("library-replay-$id").assertIsDisplayed()
        tap("library-stats")
        await("reopen from the same records") { shown("stats-panel") }
        buttonFeedback("Skip") { tap("library-stats-close") }
        node("library-marked").assertIsSelected()
        tap("library-close")
        await("return to unchanged lobby") { shown("home-new") && ui.id == active }
        assertEquals(original, journal { it.latest() })
    }

    /** Finish an inactive fixture from its actual history without touching
     * the live game's engine or invoking either live assistance mode. */
    private fun FixtureTable.finishArchived(id: Long): Pair<Int, Int> {
        check(id != ui.id)
        return journal { db ->
            val save = checkNotNull(db.load(id))
            check(!save.done && save.parentId == null)
            MatchRules().use { rules ->
                var board = rules.open(save.seed, save.history, save.south)
                var step = save.history.size
                var hands = 1 + save.history.count { it.isEmpty() }
                while (!board.getBoolean("done")) {
                    check(step < 3000)
                    val settled = board.settled()
                    val batch = if (settled) emptyList() else List(4) { board.getJSONArray("fallback").getInt(it) }
                    val own = !settled && board.needsPlayer()
                    val after = rules.advance(batch)
                    db.commit(id, step, batch, board, if (own) batch.first() else -1,
                        marked = step == save.history.size && save.marked, done = after.getBoolean("done"), after = after)
                    if (settled) hands++
                    step++
                    board = after
                }
                val finished = checkNotNull(db.load(id))
                assertTrue(finished.done)
                assertEquals(save.assisted, finished.assisted)
                val scores = List(4) { board.getJSONArray("players").getJSONObject(it).getInt("score") }
                (1 + scores.count { it > scores.first() }) to hands
            }
        }
    }

    @Test
    fun liveAssistPermanentlyExcludesThisGame() = table.test {
        fun newGame(fromHome: Boolean = false) {
            val previous = ui.id
            chooseRoomFormat(if (fromHome) "home-new" else "menu-new")
            startAiRoom()
            await("fresh live original") {
                (fromHome || ui.id != previous) && !ui.working && !shown("home") && shown("hand-13")
            }
            assertFalse(ui.assisted)
            assertEquals(AssistMode.Off, ui.assist)
            assertFalse(journal { checkNotNull(it.latest()).assisted })
        }
        fun tryMode(mode: AssistMode, key: String): Long {
            val id = ui.id
            val opening = ui.board
            menu()
            assistNotice(AssistMode.Off, excluded = false)
            if (mode == AssistMode.Hint) shot("assist-default", "assist-off", "assist-statistics-note")
            tap("assist-$key")
            assistNotice(mode, excluded = true)
            // No turn has started and no hint has been shown. Opening a
            // separate database handle must already see the exclusion.
            val saved = journal { checkNotNull(it.load(id)) }
            assertTrue(saved.assisted && saved.history.isEmpty())
            assertSame(opening, ui.board)
            assertNull(ui.liveHint)
            shot("assist-$key", "assist-$key", "assist-statistics-note")
            tap("assist-off")
            assistNotice(AssistMode.Off, excluded = true)
            assertEquals(saved, journal { it.load(id) })
            assertEquals(0, ui.step)
            tap("menu-continue")
            tap(hasContentDescription("添加书签"))
            await("opening retained for resume") { ui.marked }
            menu()
            return id
        }

        newGame(fromHome = true)
        val hint = tryMode(AssistMode.Hint, "hint")
        newGame()
        val auto = tryMode(AssistMode.Auto, "auto")
        for (id in listOf(hint, auto)) {
            tap("menu-home")
            tap("home-library")
            tap("library-resume-$id")
            await("resume assisted opening $id") { ui.id == id && !ui.working && shown("hand-13") }
            assertTrue(ui.assisted && ui.marked)
            val resumed = ui.board
            // Use the same journal restoration path used on process start.
            game.restore()
            await("restore from disk") { !ui.working && ui.board !== resumed && shown("hand-13") }
            assertEquals(id, ui.id)
            assertTrue(journal { checkNotNull(it.latest()).assisted })
            menu()
            assistNotice(AssistMode.Off, excluded = true)
        }
        shot("assist-restored", "assist-off", "assist-statistics-note")

        // Only the review switch is used in the third game. Keep it on
        // when leaving review to exercise its independence from live play.
        newGame()
        val manual = ui.id
        tap("hand-1")
        tap("hand-1")
        await("manual discard recorded") { ui.step > 0 && !ui.working && ui.board?.needsPlayer() == true }
        menu()
        tap("menu-replay")
        tap("review-hints")
        await("review advice") { ui.reviewHints && ui.review?.advice != null && shown("review-policy") }
        tap("replay-return")
        assistNotice(AssistMode.Off, excluded = false)
        assertFalse(journal { checkNotNull(it.load(manual)).assisted })
        newGame()
        val active = journal { it.latest() }
        finishArchived(hint)
        finishArchived(auto)
        val (place, hands) = finishArchived(manual)
        assertEquals(listOf(manual), journal { it.completedOriginals().map { row -> row.id } })
        menu()
        tap("menu-library")
        await("all three completed games are still in records") {
            ui.library?.filter { it.done }?.map { it.id }?.toSet() == setOf(hint, auto, manual)
        }
        tap("library-stats")
        await("only the manual game is included", 180_000) { shown("stats-rank") && !shown("stats-progress") }
        node("stats-notice").assertDoesNotExist()
        assertPoints("stats-rank", listOf("第1局 ${place}位"))
        tap("stats-all")
        await("lifetime counts") { shown("stats-total") }
        node("stats-total").assertTextEquals("1 场 · $hands 小局")
        tap("library-stats-close")
        tap("library-close")
        tap("menu-continue")
        assertEquals(active, journal { it.latest() })
    }

    // Same fictional observations as docs/ui/stats-07/table.js. Use unrelated,
    // nonconsecutive ids so a chart cannot accidentally show database keys.
    private fun sample(): MatchStats {
        val recent = listOf(
            Triple(3, 33, 51), Triple(1, 69, 93), Triple(4, 28, 49), Triple(3, 53, 82), Triple(2, 44, 60),
            Triple(2, 36, 52), Triple(1, 40, 53), Triple(4, 26, 50), Triple(2, 69, 88), Triple(3, 30, 45),
            Triple(4, 28, 48), Triple(3, 38, 56), Triple(1, 42, 52), Triple(1, 70, 91), Triple(2, 35, 50),
            Triple(3, 26, 47), Triple(2, 64, 90), Triple(1, 42, 56), Triple(3, 51, 81), Triple(2, 36, 52),
            Triple(2, 37, 50), Triple(4, 48, 83), Triple(1, 37, 47), Triple(3, 32, 46), Triple(1, 72, 87),
            Triple(2, 41, 55), Triple(4, 29, 48), Triple(3, 61, 95), Triple(2, 38, 48), Triple(1, 41, 50),
            Triple(3, 30, 45), Triple(2, 59, 82), Triple(2, 34, 46), Triple(1, 41, 52), Triple(4, 51, 85),
            Triple(2, 40, 56), Triple(1, 38, 46), Triple(3, 57, 89), Triple(2, 35, 48), Triple(3, 30, 46),
            Triple(3, 32, 51), Triple(2, 64, 87), Triple(4, 29, 48), Triple(2, 37, 52), Triple(1, 69, 83),
            Triple(2, 39, 54), Triple(3, 31, 46), Triple(1, 39, 49), Triple(2, 67, 90), Triple(1, 44, 51)
        ).mapIndexed { index, (place, hits, compared) ->
            StatsPoint(8_000L + 3 * index, place, hits, compared)
        }
        return MatchStats(
            games = 128, points = recent, places = listOf(37, 33, 32, 26),
            hands = 856, riichi = 180, wins = 202, dealtIn = 103, open = 289,
            winPoints = 1_298_900L, hits = 5519, compared = 7910,
            processed = 128, analyzed = 128, loading = false
        )
    }

    private fun FixtureTable.render(stats: MatchStats): MutableState<MatchStats> {
        // MainActivity has already loaded the game's actual fonts and wood textures.
        // No fake records, debug provider or sample statistics in the shipped game.
        val activity = compose.activity
        val latest = mutableStateOf(stats)
        compose.runOnUiThread {
            activity.setContent {
                Box(Modifier.fillMaxSize().background(Color(0xff050e0c)), contentAlignment = Alignment.Center) {
                    val aspect = Game.fixtureAspect
                    val viewport = if (aspect > 0f) Modifier.aspectRatio(aspect) else Modifier.fillMaxSize()
                    Box(viewport.background(Color(0xff0e2320))) {
                        StatisticsPanel(latest.value) { error("A chart gesture must not dismiss statistics") }
                    }
                }
            }
        }
        await("statistics panel") { shown("stats-panel") && shown("stats-span-10") }
        hold(320)
        return latest
    }

    private fun FixtureTable.assertPoints(tag: String, values: List<String>) {
        val actual = description(tag).split('，').drop(1).map { it.replace(" ", "") }
        assertEquals(tag, values.map { it.replace(" ", "") }, actual)
    }

    private fun FixtureTable.cursor(game: Int) {
        for (tag in listOf("stats-rank", "stats-match")) {
            val state = node(tag).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
            assertTrue("$tag: $state", state.startsWith("第${game}局"))
        }
    }

    private fun FixtureTable.checkSeries(stats: MatchStats, n: Int, rank: String, match: String) {
        node("stats-span-$n").assertIsSelected()
        node("stats-average-rank").assertTextEquals(rank)
        node("stats-average-match").assertTextEquals(match)
        val visible = stats.points.takeLast(n)
        val first = stats.games - visible.size + 1
        assertPoints("stats-rank", visible.mapIndexed { i, point -> "第${first + i}局 ${point.place}位" })
        assertPoints("stats-match", visible.mapIndexed { i, point ->
            val percent = (checkNotNull(point.hits) * 100.0 / checkNotNull(point.compared)).roundToInt()
            "第${first + i}局 $percent%"
        })
        val upper = node("stats-rank").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val lower = node("stats-match").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(upper.left, lower.left, 2f)
        assertEquals(upper.right, lower.right, 2f)
        assertTrue("Separate chart rows", upper.bottom <= lower.top + 1)
        cursor(stats.games)
    }

    private fun FixtureTable.scrollToTotals() {
        // A vertical drag over a chart must reach the lower section.
        node("stats-scroll").performTouchInput { swipe(percentOffset(.5f, .81f), percentOffset(.5f, .06f), 320) }
        hold(950)
        node("stats-top").assertIsDisplayed()
        node("stats-lifetime-match").assertIsDisplayed()
    }

    private fun FixtureTable.checkLifetime() {
        await("cumulative totals") { shown("stats-top") && shown("stats-lifetime-match") }
        node("stats-total").assertTextEquals("128 场 · 856 小局")
        node("stats-lifetime-rank").assertTextEquals("2.37")
        node("stats-lifetime-top-two").assertTextEquals("54.7%")
        node("stats-lifetime-points").assertTextEquals("6,430")
        node("stats-lifetime-match").assertTextEquals("69.8%")
        val rows = mapOf(
            "place-1" to "第 1 位，37 场，28.9%", "place-2" to "第 2 位，33 场，25.8%",
            "place-3" to "第 3 位，32 场，25.0%", "place-4" to "第 4 位，26 场，20.3%",
            "riichi" to "立直率，180 局，21.0%", "win" to "和牌率，202 局，23.6%",
            "deal-in" to "放铳率，103 局，12.0%", "call" to "副露率，289 局，33.8%"
        )
        for ((tag, text) in rows) {
            node("stats-$tag").assertIsDisplayed()
            assertEquals(text.replace(" ", ""), description("stats-$tag").replace(" ", ""))
        }
    }

    @Test
    fun incompleteAnalysisKeepsGapsAndSelection() = table.test {
        val pending = MatchStats(games = 1, points = listOf(StatsPoint(90, 2)),
            places = listOf(0, 1, 0, 0))
        val data = render(pending)
        node("stats-progress").assertIsDisplayed()
        node("stats-empty").assertDoesNotExist()
        node("stats-average-rank").assertTextEquals("2.00")
        node("stats-average-match").assertTextEquals("—")
        assertPoints("stats-match", listOf("第1局 —"))
        tap("stats-span-5")
        compose.runOnUiThread {
            data.value = pending.copy(loading = false, hands = 4, processed = 1, analyzed = 1,
                points = listOf(StatsPoint(90, 2, 0, 0)))
        }
        await("completed game without comparable choices") { !shown("stats-progress") }
        node("stats-no-match").assertTextEquals("暂无可比决策")
        node("stats-span-5").assertIsSelected()
        node("stats-average-match").assertTextEquals("—")
        compose.runOnUiThread {
            data.value = MatchStats(
                games = 3, places = listOf(1, 1, 0, 0), hands = 8, hits = 5, compared = 10,
                points = listOf(StatsPoint(90, 2, 0, 0), StatsPoint(301, null), StatsPoint(305, 1, 5, 10)),
                processed = 2, analyzed = 2, unavailable = 1, loading = false
            )
        }
        await("one incomplete game") { shown("stats-notice") }
        node("stats-span-5").assertIsSelected()
        assertPoints("stats-rank", listOf("第1局 2位", "第2局 —", "第3局 1位"))
        assertPoints("stats-match", listOf("第1局 —", "第2局 —", "第3局 50%"))
        node("stats-average-rank").assertTextEquals("1.50")
        node("stats-average-match").assertTextEquals("50.0%")
    }

    @Test
    fun recentSeriesAndLifetime() = table.test {
        val stats = sample()
        render(stats)
        checkSeries(stats, 10, "2.10", "73.8%")
        shot("stats-ten", "stats-span-10", "stats-rank", "stats-match", "stats-all")
        node("stats-rank").performTouchInput { swipe(percentOffset(.93f, .5f), percentOffset(.04f, .5f), 430) }
        hold()
        cursor(119)
        node("stats-match").performTouchInput { click(percentOffset(.98f, .5f)) }
        hold()
        cursor(128)
        tap("stats-span-5")
        checkSeries(stats, 5, "1.80", "75.9%")
        shot("stats-five", "stats-span-5", "stats-rank", "stats-match")
        scrollToTotals()
        checkLifetime()
        shot("stats-lifetime", "stats-top", "stats-total", "stats-lifetime", "stats-lifetime-match")
        tap("stats-top")
        hold(350)
        checkSeries(stats, 5, "1.80", "75.9%")
        tap("stats-span-50")
        checkSeries(stats, 50, "2.28", "70.6%")
        shot("stats-fifty", "stats-span-50", "stats-rank", "stats-match")
        tap("stats-all")
        hold(350)
        checkLifetime()
        tap("stats-top")
        hold(350)
        for ((label, ratio) in listOf("compact" to 4f / 3, "wide" to 20f / 9)) {
            aspect(ratio)
            checkSeries(stats, 50, "2.28", "70.6%")
            shot("stats-fifty-$label", "stats-span-50", "stats-rank", "stats-match", "stats-all")
            tap("stats-all")
            hold(350)
            checkLifetime()
            shot("stats-lifetime-$label", "stats-top", "stats-total", "stats-call", "stats-lifetime-match")
            tap("stats-top")
            hold(350)
        }
    }
}
