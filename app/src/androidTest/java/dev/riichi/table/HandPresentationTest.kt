package dev.riichi.table

import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class HandPresentationTest {
    private val table = FixtureTable()
    @get:Rule val rules = table.rules

    private fun FixtureTable.bounds(slot: Int) = node("hand-$slot").fetchSemanticsNode().boundsInRoot

    @Test
    fun projectedRackSelectionPullbackAndRelease() = table.test {
        val opening = ui
        val board = checkNotNull(opening.board)
        val hand = board.getJSONArray("hand")
        val root = compose.onRoot()
        assertEquals(14, hand.length())
        shot("rack", "hand-0", "hand-13", "hand-status")
        node("hand-status").assert(hasContentDescription("向听", substring = true))
        for ((label, ratio, slot) in listOf(Triple("compact", 4f / 3, 0), Triple("wide", 20f / 9, 13))) {
            aspect(ratio)
            shot("rack-$label", "hand-0", "hand-13", "hand-status")
            val canvas = root.fetchSemanticsNode().boundsInRoot
            val height = minOf(canvas.height, canvas.width / ratio)
            val width = height * ratio
            val top = canvas.center.y - height / 2
            val rack = List(14) { bounds(it) }
            val span = (rack.last().right - rack.first().left) / width
            // Zooming the felt must preserve the original 14-tile foreground
            // rack and its hit targets on both 4:3 tablets and 20:9 phones.
            assertEquals("rack width $label", .819f, span, .004f)
            assertEquals(canvas.center.x, (rack.first().left + rack.last().right) / 2, width * .02f)
            rack.forEachIndexed { i, rect ->
                assertTrue(rect.width > 0 && rect.height > rect.width)
                assertTrue("baseline $label/$i", (rect.bottom - top) / height in 0.90f..0.99f)
                assertEquals(rack.first().top, rect.top, 3f)
                if (i > 0) assertTrue(rack[i - 1].right <= rect.left + 1)
                node("hand-$i").assertIsEnabled()
                    .assert(hasContentDescription(tileName(hand.getString(i)), substring = true))
            }

            // Inject root coordinates so projection and the physical gesture
            // have to agree even in a letterboxed viewport.
            val original = rack[slot]
            root.performTouchInput { click(original.center) }
            val name = tileName(hand.getString(slot))
            val outs = checkNotNull(currentEfficiency(board, slot))
            await("lifted $label/$slot") {
                node("hand-$slot").isDisplayed() && bounds(slot).top < original.top - original.height * .12f &&
                    shown("hand-status") && description("hand-status").contains(name)
            }
            node("hand-$slot").assertIsSelected()
            val lifted = bounds(slot)
            assertEquals(original.center.x, lifted.center.x, 3f)
            assertEquals(original.bottom, lifted.bottom, 3f)
            assertTrue("lift $lifted", abs((original.top - lifted.top) / original.height - .22f) < .08f)
            val status = description("hand-status").replace(" ", "")
            assertTrue(status, status.contains("${outs.shanten}向听"))
            assertTrue(status, status.contains("${outs.improvements.values.sum()}枚"))
            tap("hand-status")
            shot("rack-outs-$label", "hand-details", "hand-improvement-${outs.improvements.keys.first()}")
            if (canvas.width >= 2000 && canvas.height >= 1200) {
                val last = node("hand-improvement-${outs.improvements.keys.last()}").assertIsDisplayed()
                val box = last.fetchSemanticsNode()
                assertTrue("last wait clipped on $label", box.boundsInRoot.height >= box.size.height - 1f)
            }
            back()
            node("hand-details").assertDoesNotExist()
            root.performTouchInput { click(center) }
            await("clear $label") { abs(bounds(slot).top - original.top) < 3f }
            node("hand-$slot").assertIsNotSelected()
            assertEquals(0, ui.step)
            report("rack=$label span=$span slot=$slot center=${original.center} raised=$lifted")
        }
        aspect(0f)
        await("restored projection") { shown("hand-7") }
        val rect = bounds(7)
        fun point(i: Int) = rect.center - Offset(0f, rect.height * .14f * i)
        root.performTouchInput {
            down(point(0))
            for (i in 1..8) moveTo(point(i), 20L)
        }
        try {
            shot("rack-aim", "hand-7")
            assertEquals(0, ui.step)
        } finally {
            root.performTouchInput {
                for (i in 7 downTo 0) moveTo(point(i), 20L)
                up()
            }
        }
        hold()
        assertSame(board, ui.board)
        assertTrue(journal { it.decisions(opening.id) }.isEmpty())
        root.performTouchInput { swipe(point(0), point(8), durationMillis = 230) }
        await("swipe committed") { ui.step > 0 && !ui.working && ui.board?.needsPlayer() == true }
        val decision = journal { it.decisions(opening.id).single() }
        val move = decision.board.actions().getJSONObject(decision.selected)
        assertEquals("dahai", move.getString("type"))
        assertEquals(7, move.getInt("index"))
        assertEquals(hand.getString(7), move.getString("pai"))
    }

    @Test
    fun riichiPreviewShowsRonAndTsumoBeforeCommitting() = table.test {
        menu()
        tap("menu-library")
        tap("library-example")
        await("teaching positions") { ui.review?.game == EXAMPLE_ID && !ui.working }
        val points = checkNotNull(ui.review).decisions
        val index = points.indexOfFirst { it.board.actions().getJSONObject(it.selected).getString("type") == "reach" }
        check(index >= 0)
        val before = points[index]
        game.seek(index)
        await("declaration opportunity") {
            ui.review?.index == index && ui.replay?.frame?.step == before.step && shown("review-hints")
        }
        node("review-hints").assertIsOff()
        node("hand-status").assertDoesNotExist()
        tap("replay-more")
        tap("replay-takeover")
        tap("fork-confirm")
        await("live riichi choice") { !ui.working && !ui.viewing && ui.parentId == EXAMPLE_ID }
        val board = checkNotNull(ui.board)
        val slots = board.getJSONArray("reachDiscards")
        val slot = slots.getInt(0)
        val preview = scoreWaits(board, slot, declareRiichi = true)
        assertTrue(preview.riichi)
        val wait = preview.waits.first { it.unseen > 0 && it.ron != null && it.tsumo != null }
        tap(hasContentDescription("立直"))
        tap("hand-$slot")
        await("listen after previewed discard") {
            shown("hand-status") && description("hand-status").contains("听牌") &&
                description("hand-status").contains(tileName(board.getJSONArray("hand").getString(slot)))
        }
        val brief = description("hand-status")
        assertTrue(brief, brief.contains("番") && brief.contains("符") && brief.contains("自摸"))
        shot("rack-brief", "hand-status", "reach-cancel")
        tap("hand-status")
        val row = "hand-wait-${wait.pai}"
        shot("rack-waits", "hand-details", row, "reach-cancel")
        val label = description(row).replace(" ", "")
        for ((method, score) in listOf("荣和" to checkNotNull(wait.ron), "自摸" to checkNotNull(wait.tsumo))) {
            assertTrue(label, score.han > 0 && score.fu > 0 && !score.yakuman)
            assertTrue(label, label.contains("$method${score.han}番${score.fu}符"))
        }
        report("riichi step=${before.step} slot=$slot row=$label")
        back()
        tap("reach-cancel")
        await("declaration withdrawn") { compose.onNode(hasContentDescription("立直")).isDisplayed() }
        assertEquals(before.step, ui.step)
        assertSame(board, ui.board)
        assertEquals(before.step, journal { checkNotNull(it.latest()).history.size })
    }

    // Read the payload sent to the renderer independently of the Compose
    // score sheet. A losing opponent must never acquire a visible face.
    private fun checkReveal(board: JSONObject, winner: Int?) {
        val data = tableFrame(board, -1)
        val flags = data[data.lastIndex - 1]
        var cursor = 5 + data[4] // indicator count + indicators
        repeat(4) { seat ->
            val count = data[cursor++]
            val hand = data.slice(cursor until cursor + count)
            cursor += count
            cursor += 2 + data[cursor] // river, followed by sideways index
            repeat(data[cursor++]) { cursor += 3 + data[cursor] }
            assertEquals("winner flag $seat", if (seat == winner) 1 else 0, (flags ushr (7 + 2 * seat)) and 3)
            if (winner == seat) {
                val win = board.getJSONObject("result").getJSONArray("wins").getJSONObject(0)
                assertEquals(seat, win.getInt("actor"))
                val closed = win.getJSONArray("hand")
                val faces = List(closed.length()) { closed.getString(it) } + win.getString("pai")
                assertEquals(faces, hand.map {
                    check(it in 0..135)
                    val kind = it / 4
                    if (kind >= 27) "ESWNPFC"[kind - 27].toString()
                    else "${kind % 9 + 1}${"mps"[kind / 9]}" + if (it in listOf(16, 52, 88)) "r" else ""
                })
            } else if (seat != 0) assertTrue("concealed seat $seat", hand.isNotEmpty() && hand.all { it == -1 })
        }
    }

    @Test
    fun onlyWinnersTurnOverOnRestoreReplayAndSkip() = table.test {
        for ((seed, winner, kind) in listOf(Triple(42L, 2, "tsumo"), Triple(44L, 0, "ron"), Triple(43L, null, "draw"))) {
            val saved = journal { db ->
                MatchRules().use { rules ->
                    var board = rules.open(seed)
                    val id = db.start(seed, board)
                    var step = 0
                    while (!board.settled()) {
                        check(step < 150)
                        val moves = List(4) { board.getJSONArray("fallback").getInt(it) }
                        val next = rules.advance(moves)
                        db.commit(id, step++, moves, board, if (board.needsPlayer()) moves[0] else -1,
                            marked = false, done = next.getBoolean("done"), after = next)
                        board = next
                    }
                    checkNotNull(db.load(id))
                }
            }
            game.resumeGame(saved.id)
            await("restored $kind") {
                !ui.working && ui.id == saved.id && ui.board?.settled() == true &&
                    compose.onNodeWithText("重看结算").isDisplayed()
            }
            val board = checkNotNull(ui.board)
            checkReveal(board, winner)
            node("hand-status").assertDoesNotExist()
            node("hand-0").assertDoesNotExist()
            shot("rack-$kind", "seat-scores")
            if (winner != null) {
                report("flip=$kind start=${SystemClock.elapsedRealtime()} seat=$winner")
                tap(hasText("重看结算"))
                await("replaying $kind") { compose.onNodeWithText("跳过").isDisplayed() }
                hold(860)
                report("flip=$kind end=${SystemClock.elapsedRealtime()}")
                tap(hasText("跳过"))
                await("skipped $kind") { compose.onNodeWithText("重看结算").isDisplayed() }
                assertSame(board, ui.board)
                assertEquals(saved.history.size, ui.step)
            }
        }
    }
}
