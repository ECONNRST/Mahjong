package dev.riichi.table

import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opt-in two-device check. Use only the UUID reported by the companion host. */
@RunWith(AndroidJUnit4::class)
class LanPairTest {
    private val table = FixtureTable(home = true)
    @get:Rule val rules = table.rules

    @Test fun playAcrossDevices() {
        val args = InstrumentationRegistry.getArguments()
        val role = args.getString("lanRole")
        val disconnect = args.getString("disconnect") == "true"
        assumeTrue("Use -e lanRole host or the host's UUID", !role.isNullOrBlank())
        val host = role == "host"
        table.test {
            tap("home-new")
            shot("rooms", "lan-list")
            if (host) {
                tap("lan-create")
                tap("new-match-south")
                tap("new-match-confirm")
                await("new room") { game.lobby.value?.table?.seat == 0 }
                node("lan-start").assertIsNotEnabled()
                val room = checkNotNull(game.lobby.value?.table)
                Log.i("LanPairTest", "room=" + room.id)
                report("room=" + room.id)
                await("guest arrival", 240_000) { game.lobby.value?.table?.humans == listOf(0, 1) }
                tap("lan-ai-2")
                tap("lan-ai-3")
                shot("filled", "lan-table", "lan-start")
                tap("lan-start")
            } else {
                await("UDP room discovery", 120_000) { shown("lan-join-$role") }
                shot("found", "lan-join-$role")
                tap("lan-join-$role")
                await("admission") { game.lobby.value?.table?.seat == 1 }
                node("lan-start").assertDoesNotExist()
            }
            val seat = if (host) 0 else 1
            await("dealt", 120_000) { ui.lanSeat == seat && ui.board != null && game.lobby.value == null }
            assertTrue(checkNotNull(ui.board).getBoolean("south"))
            val other = if (host) 1 else 3
            fun river(index: Int) = checkNotNull(ui.board).getJSONArray("players")
                .getJSONObject(index).getJSONArray("river")
            fun discard() {
                await("discard slot", 120_000) { shown("hand-0") }
                tap("hand-0")
                tap("hand-0")
            }
            if (host) {
                discard()
                if (disconnect) {
                    hostInterruption()
                    return@test
                }
            } else {
                await("first discard", 120_000) { river(other).length() >= 1 }
                val board = checkNotNull(ui.board)
                if (board.needsPlayer() && !board.getBoolean("drawn")) {
                    val offers = board.actions()
                    val pass = (0 until offers.length()).first { offers.getJSONObject(it).getString("type") == "none" }
                    game.play(board, pass)
                }
                await("guest draw", 120_000) { ui.board?.optBoolean("drawn") == true }
                if (disconnect) {
                    guestInterruption(checkNotNull(role), args.getString("barriers") == "true")
                    return@test
                }
                discard()
            }
            await("both discards", 120_000) { river(0).length() >= 1 && river(other).length() >= 1 }
            val opening = (0..1).map { river((it - seat).mod(4)).getJSONObject(0).getString("pai") }
            assertEquals(if (host) 3 else 9, checkNotNull(ui.board).getInt("humanSeats"))
            report("seat=$seat first discards=$opening step=" + ui.step)
            shot("live-$seat")
            hold(1000)
        }
    }

    // Keep the pending discard on the same seat for both branches. This way
    // AI takeover must actually answer a pending turn to pass the test.
    private fun FixtureTable.hostInterruption() {
        fun prompt(label: String) {
            await(label, 120_000) {
                ui.lanPaused && ui.missingSeats == setOf(1) &&
                    shown("lan-pause-wait") && shown("lan-pause-ai-1")
            }
            assertEquals(3, checkNotNull(ui.board).getInt("humanSeats"))
            checkpoint(label)
            SystemClock.sleep(3_000)
        }
        prompt("host-choice")
        val frozen = ui.step
        val gameId = ui.id
        tap("lan-pause-wait")
        await("waiting for the original guest") {
            ui.lanPaused && shown("lan-pause-ai-1") && !shown("lan-pause-wait")
        }
        checkpoint("host-waiting")
        assertEquals(frozen, ui.step)
        await("guest back at the table", 120_000) { !ui.lanPaused && !shown("lan-pause") }
        assertEquals(gameId, ui.id)
        assertEquals(0, ui.lanSeat)
        assertEquals(frozen, ui.step)
        assertEquals(3, checkNotNull(ui.board).getInt("humanSeats"))
        checkpoint("host-rejoined")
        prompt("host-choice-ai")
        assertEquals(frozen, ui.step)
        tap("lan-pause-ai-1")
        await("AI discarded for the disconnected guest", 120_000) {
            val board = checkNotNull(ui.board)
            val events = board.eventsFor(0)
            !ui.lanPaused && !shown("lan-pause") && ui.step > frozen && board.getInt("humanSeats") == 1 &&
                (0 until events.length()).any { index ->
                    val event = events.getJSONObject(index)
                    event.optString("type") == "dahai" && event.optInt("actor") == 1
                }
        }
        assertEquals(gameId, ui.id)
        assertEquals(0, ui.lanSeat)
        node("lan-pause").assertDoesNotExist()
        checkpoint("host-ai")
        SystemClock.sleep(5_000)
    }

    private fun FixtureTable.guestInterruption(room: String, barriers: Boolean) {
        // On slow emulators, -e barriers true lets the operator release only
        // the guest after the matching host screen. No network back channel.
        fun waitForHost(stage: String, defaultMs: Long) {
            if (!barriers) return SystemClock.sleep(defaultMs)
            val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
            val gate = File(root, "lan-$room-$stage")
            report("gate=${gate.name}")
            await("host signal ${gate.name}", 120_000) { gate.isFile }
            check(gate.delete())
        }
        fun detach(attempt: Int) {
            menu()
            tap("menu-home")
            tap("lan-quit-detach")
            await("guest detached") { ui.lanPaused && ui.detached && shown("lan-pause-retry") }
            node("hand-0").assertDoesNotExist()
            checkpoint("guest-detached-$attempt")
        }
        await("guest discard available") { shown("hand-0") }
        val frozen = ui.step
        val before = checkNotNull(ui.board)
        val hand = before.getJSONArray("hand").toString()
        val legal = before.actions().toString()
        detach(1)
        waitForHost("retry", 12_000)
        tap("lan-pause-retry")
        await("guest rejoined at the pending discard", 120_000) {
            !ui.lanPaused && !shown("lan-pause") && shown("hand-0")
        }
        assertEquals(1, ui.lanSeat)
        assertEquals(frozen, ui.step)
        val resumed = checkNotNull(ui.board)
        assertEquals(9, resumed.getInt("humanSeats"))
        assertEquals(hand, resumed.getJSONArray("hand").toString())
        assertEquals(legal, resumed.actions().toString())
        tap("hand-0")
        node("hand-0").assertIsSelected()
        checkpoint("guest-rejoined")
        waitForHost("detach", 5_000)
        back() // Deselect without submitting. The next action belongs to the AI.
        assertEquals(frozen, ui.step)
        detach(2)
        waitForHost("finish", 12_000)
        assertTrue(ui.detached && ui.lanPaused)
    }

    private fun FixtureTable.checkpoint(label: String) {
        hold(300)
        compose.waitForIdle()
        report("screen=$label")
        report("seat=${ui.lanSeat} step=${ui.step} paused=${ui.lanPaused}")
    }
}
