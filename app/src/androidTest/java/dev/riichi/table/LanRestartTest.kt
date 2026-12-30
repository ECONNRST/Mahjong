package dev.riichi.table

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanRestartTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    // Recreate the guest with a fresh store and no saved VM state. Only the
    // fixture's private files may bridge the two instances.
    private suspend fun withGame(name: String, guest: Boolean, block: suspend (Game) -> Unit) {
        val store = ViewModelStore()
        val game = withContext(Dispatchers.Main) {
            Game.fixtureDb = name
            val state = if (guest) SavedStateHandle(mapOf("lanResumeTest" to true)) else SavedStateHandle()
            val factory = viewModelFactory { initializer { Game(app, state) } }
            ViewModelProvider(store, factory)[Game::class.java]
        }
        val lifetime = game.viewModelScope.coroutineContext.job
        try {
            block(game)
        } finally {
            withContext(NonCancellable) {
                withContext(Dispatchers.Main) { store.clear() }
                withTimeout(60_000) { lifetime.join() }
            }
        }
    }

    private suspend fun Game.await(label: String, ready: (PlayState) -> Boolean) =
        withTimeoutOrNull(90_000) {
            state.first {
                check(it.error == null && !it.rejected) { "$label: ${it.error ?: it.notice}" }
                !it.working && it.board != null && ready(it)
            }
        } ?: with(state.value) {
            error("$label timeout: seat=$lanSeat step=$step paused=$lanPaused submitted=$submitted notice=$notice")
        }

    private suspend fun Game.room(count: Int) = checkNotNull(withTimeout(45_000) {
        lobby.first {
            check(it?.error == null) { it?.error.orEmpty() }
            it?.table?.count == count
        }?.table
    })

    private suspend fun start(host: Game, guest: Game) {
        host.await("local host") { it.simple && it.id > 0 }
        guest.await("local guest") { it.simple && it.id > 0 }
        host.rooms()
        host.createRoom(south = true)
        val id = host.room(1).id
        guest.rooms()
        val found = CompletableDeferred<LanRoom>()
        LanTransport(null, onRooms = { rooms ->
            rooms.firstOrNull { it.id == id }?.let { found.complete(it) }
        }, onConnected = {}, onMessage = { _, _ -> }, onDisconnected = {},
            onError = { found.completeExceptionally(IllegalStateException(it)) }).use {
            it.search()
            guest.joinRoom(withTimeout(30_000) { found.await() })
        }
        assertEquals(1, guest.room(2).seat)
        host.toggleAi(2)
        host.toggleAi(3)
        guest.room(4)
        host.startRoom(reuse = false)
        host.await("host deal") { it.lanSeat == 0 && it.step == 0 }
        guest.await("guest deal") { it.lanSeat == 1 && it.step == 0 }
    }

    private fun JSONObject.choice(): Int {
        val legal = actions()
        for (type in listOf("none", "dahai", "hora")) {
            for (i in 0 until legal.length()) if (legal.getJSONObject(i).getString("type") == type) return i
        }
        return 0
    }

    // Leave the host waiting on the third actual discard, skipping any calls.
    private suspend fun playUntilRestart(host: Game, guest: Game): PlayState {
        var discards = 0
        while (true) {
            val state = guest.state.value
            val step = state.step
            val a = checkNotNull(host.state.value.board)
            val b = checkNotNull(state.board)
            check(step < 100 && !b.getBoolean("done"))
            assertEquals(step, host.state.value.step)
            when {
                a.settled() -> host.next(a)
                a.needsPlayer() -> host.play(a, a.choice())
                else -> host.runTurn(a, 0L, false)
            }
            if (b.settled()) guest.next(b)
            else if (b.needsPlayer()) {
                val choice = b.choice()
                if (b.actions().getJSONObject(choice).getString("type") == "dahai" && ++discards == 3) {
                    host.await("host waiting for discard") { it.step == step && it.submitted }
                    return state
                }
                guest.play(b, choice)
            }
            host.await("host commit") { it.step == step + 1 }
            guest.await("guest frame") { it.step == step + 1 }
        }
    }

    @Test
    fun guestRestartsWhileHostWaits() {
        assumeTrue("Use -e fixture true", InstrumentationRegistry.getArguments().getString("fixture") == "true")
        check(BuildConfig.DEBUG && app.packageName == "dev.riichi.table.qa" && Game.fixtureDb == null)
        val hostName = "lan-host-${UUID.randomUUID()}.db"
        val guestName = "lan-guest-${UUID.randomUUID()}.db"
        val record = File(app.noBackupFilesDir, "lan-resume-$guestName")
        val oldSeed = Game.fixtureSeed
        val hostDb = Journal(app, hostName)
        val guestDb = Journal(app, guestName)
        try {
            Game.fixtureSeed = 42L
            runBlocking {
                withTimeout(420_000) {
                    hostDb.start(42L, simple = true)
                    guestDb.start(123L, simple = true)
                    val original = checkNotNull(guestDb.latest())
                    withGame(hostName, guest = false) { host ->
                        lateinit var before: PlayState
                        withGame(guestName, guest = true) { guest ->
                            start(host, guest)
                            before = playUntilRestart(host, guest)
                        }
                        host.await("seat reserved") { it.lanPaused && 1 in it.missingSeats }
                        assertTrue(record.isFile)
                        assertEquals(original, guestDb.latest())
                        withGame(guestName, guest = true) { guest ->
                            // No rooms(), joinRoom() or reconnect() on the new instance.
                            val restored = guest.await("automatic resume") {
                                it.lanSeat == 1 && it.step == before.step && !it.lanPaused && !it.reconnecting
                            }
                            host.await("host resumed") { !it.lanPaused && it.submitted && it.step == before.step }
                            val board = checkNotNull(restored.board)
                            assertEquals(checkNotNull(before.board).forPlayer().toString(), board.forPlayer().toString())
                            assertEquals(9, board.getInt("humanSeats"))
                            val choice = board.choice()
                            guest.play(board, choice)
                            host.await("post-restart commit") { it.step == before.step + 1 }
                            guest.await("post-restart echo") { it.step == before.step + 1 && it.lanSeat == 1 }
                            assertEquals(choice, checkNotNull(hostDb.latest()).history[before.step][1])
                            guest.leaveMatch()
                            guest.await("original restored") { it.returnHome && it.id == original.id }
                            assertEquals(original, guestDb.latest())
                            assertTrue(guestDb.archive().isEmpty())
                        }
                        assertFalse(record.exists())
                    }
                }
            }
        } finally {
            Game.fixtureSeed = oldSeed
            Game.fixtureDb = null
            hostDb.close()
            guestDb.close()
            app.deleteDatabase(hostName)
            app.deleteDatabase(guestName)
            for (suffix in listOf("", ".bak", ".new")) File(record.path + suffix).delete()
        }
    }
}
