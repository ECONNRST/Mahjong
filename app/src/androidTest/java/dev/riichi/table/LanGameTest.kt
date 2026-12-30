package dev.riichi.table

import android.app.Application
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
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

/** Two independent mailboxes, journals and native tables. No Activity or real player data. */
@RunWith(AndroidJUnit4::class)
class LanGameTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private data class Client(val game: Game, val db: Journal, val original: Save)

    private suspend fun withClient(block: suspend (Client) -> Unit) {
        val name = "lan-test-${UUID.randomUUID()}.db"
        val store = ViewModelStore()
        val db = Journal(app, name)
        try {
            // Start directly with the built-in AI so a software AVD needn't load two models.
            db.start(42L, simple = true)
            val original = checkNotNull(db.latest())
            val game = withContext(Dispatchers.Main) {
                Game.fixtureDb = name
                val factory = viewModelFactory { initializer { Game(app, SavedStateHandle()) } }
                ViewModelProvider(store, factory)[Game::class.java]
            }
            val lifetime = game.viewModelScope.coroutineContext.job
            try {
                game.await("local deal") { it.id == original.id && it.simple && it.board != null }
                block(Client(game, db, original))
            } finally {
                withContext(NonCancellable) {
                    withContext(Dispatchers.Main) { store.clear() }
                    withTimeout(60_000) { lifetime.join() }
                }
            }
        } finally {
            Game.fixtureDb = null
            db.close()
            app.deleteDatabase(name)
        }
    }

    private fun fixture(south: Boolean, block: suspend (Client, Client) -> Unit) {
        assumeTrue("Use -e fixture true", InstrumentationRegistry.getArguments().getString("fixture") == "true")
        check(BuildConfig.DEBUG && app.packageName == "dev.riichi.table.qa" && Game.fixtureDb == null)
        val oldSeed = Game.fixtureSeed
        Game.fixtureSeed = 42L
        try {
            runBlocking {
                withTimeout(1_200_000) {
                    withClient { host ->
                        withClient { guest ->
                            start(host.game, guest.game, south)
                            block(host, guest)
                        }
                    }
                }
            }
        } finally {
            Game.fixtureSeed = oldSeed
        }
    }

    private suspend fun Game.await(label: String, ready: (PlayState) -> Boolean): PlayState =
        withTimeoutOrNull(120_000) {
            state.first {
                check(it.error == null && !it.returnHome) { "$label at ${it.step}: ${it.error ?: it.notice}" }
                !it.working && ready(it)
            }
        } ?: with(state.value) {
            error("$label timeout: game=$id seat=$lanSeat step=$step working=$working " +
                "missingSeats=$missingSeats submitted=$submitted resumeSerial=$resumeSerial " +
                "lanPaused=$lanPaused rejected=$rejected reconnecting=$reconnecting detached=$detached " +
                "needsPlayer=${board?.needsPlayer()} settled=${board?.settled()} notice=$notice")
        }

    private suspend fun Game.room(ready: (LanTable) -> Boolean): LanTable = withTimeout(45_000) {
        checkNotNull(lobby.first {
            check(it?.error == null) { it?.error.orEmpty() }
            it?.table?.let(ready) == true
        }?.table)
    }

    private suspend fun start(host: Game, guest: Game, south: Boolean) {
        host.rooms()
        host.createRoom(south)
        val table = host.room { it.count == 1 }
        guest.rooms()
        // Use the production discovery protocol with a loopback destination. AVD
        // broadcast forwarding between separate virtual devices is not required.
        val found = CompletableDeferred<LanRoom>()
        LanTransport(null, onRooms = { rooms ->
            rooms.firstOrNull { it.id == table.id }?.let { found.complete(it) }
        }, onConnected = {}, onMessage = { _, _ -> }, onDisconnected = {},
            onError = { found.completeExceptionally(IllegalStateException(it)) }).use { probe ->
            probe.search()
            val room = withTimeout(30_000) { found.await() }
            assertEquals(south, room.south)
            assertEquals(1, room.count)
            guest.joinRoom(room)
        }
        assertEquals(1, guest.room { it.count == 2 }.seat)
        host.startRoom(reuse = false) // The host must still wait for four seats.
        host.toggleAi(1) // A connected human cannot be replaced.
        host.toggleAi(2)
        host.toggleAi(3)
        val ready = host.room { it.full }
        assertEquals(listOf(0, 1), ready.humans)
        assertEquals(ready.copy(seat = 1), guest.room { it.full })
        host.startRoom(reuse = false)
        val a = host.await("host deal") { it.lanSeat == 0 }.table
        val b = guest.await("guest deal") { it.lanSeat == 1 && it.board != null }.table
        assertEquals(south, b.getBoolean("south"))
        assertNotEquals(a.getJSONArray("hand").toString(), b.getJSONArray("hand").toString())
        assertEquals(3, a.getInt("humanSeats"))
        assertEquals(9, b.getInt("humanSeats"))
        Log.i("LanGameTest", "Started room with two humans and two AI seats")
    }

    private val PlayState.table get() = checkNotNull(board)

    private fun compareViews(a: JSONObject, b: JSONObject) {
        assertEquals(1, b.getInt("originSeat"))
        for (field in listOf("wind", "kyoku", "honba", "left", "sticks", "done")) {
            assertEquals(field, a.get(field), b.get(field))
        }
        for (field in listOf("oya", "turn")) assertEquals((a.getInt(field) + 3) % 4, b.getInt(field))
        for (seat in 0..3) {
            val player = a.getJSONArray("players").getJSONObject((seat + 1) % 4)
            val other = b.getJSONArray("players").getJSONObject(seat)
            assertEquals(player.getInt("score"), other.getInt("score"))
            assertEquals(player.getJSONArray("river").toString(), other.getJSONArray("river").toString())
            if (seat != 0) {
                assertEquals(0, b.actions(seat).length())
                assertEquals(0, b.eventsFor(seat).length())
            }
        }
        assertFalse(b.has("seed") || b.has("fallback"))
    }

    // Select only from this device's public actions. Take wins, pass on calls,
    // otherwise discard an offered tile. The other two seats run normal AI.
    private fun JSONObject.choice(): Int {
        val legal = actions()
        for (type in listOf("hora", "none", "dahai")) {
            for (i in 0 until legal.length()) if (legal.getJSONObject(i).getString("type") == type) return i
        }
        return 0
    }

    private suspend fun advance(host: Game, guest: Game, mark: Boolean = false) {
        val current = host.state.value
        val a = current.table
        val b = guest.state.value.table
        val step = current.step
        assertEquals(step, guest.state.value.step)
        compareViews(a, b)
        when {
            a.settled() -> host.next(a)
            a.needsPlayer() -> host.play(a, a.choice())
            else -> host.runTurn(a, 20L, false)
        }
        if (b.settled() || b.needsPlayer()) {
            host.await("waiting for guest") { it.step == step && it.submitted }
            if (mark) {
                guest.mark(b)
                guest.await("guest bookmark") { it.marked }
            }
            if (b.settled()) guest.next(b) else guest.play(b, b.choice())
        }
        host.await("host commit") { it.step == step + 1 }
        guest.await("guest frame") { it.step == step + 1 && (!it.table.getBoolean("done") || it.id > 0) }
    }

    @Test
    fun guestMoveAndDisconnect() = fixture(south = true) { host, guest ->
        val h = host.game
        val g = guest.game
        while (!g.state.value.table.needsPlayer()) {
            check(h.state.value.step < 20)
            advance(h, g)
        }
        val first = g.state.value
        val choice = first.table.choice()
        advance(h, g, mark = true)
        assertEquals(choice, checkNotNull(host.db.latest()).history[first.step][1])
        assertEquals(guest.original, guest.db.latest())
        g.leaveMatch()
        withTimeout(30_000) { g.state.first { it.returnHome && it.id == guest.original.id } }
        h.acceptAiReplacement()
        assertTrue(guest.db.archive().isEmpty())
        assertEquals(guest.original, guest.db.latest())
        val next = h.state.value
        if (next.table.needsPlayer()) h.play(next.table, next.table.choice())
        else h.runTurn(next.table, 0L, false)
        h.await("play continues without guest") { it.step == next.step + 1 }
        Log.i("LanGameTest", "Guest action committed at ${first.step}, AI took over after disconnect")
    }

    @Test
    fun automaticReconnect() = fixture(south = false) { host, guest ->
        val h = host.game
        val g = guest.game
        val originalHost = h.state.value
        val originalGuest = g.state.value
        // Tear down only the actual guest TCP link. No detach, retry, or local action.
        g.simulateDrop()
        val paused = h.await("host observed network loss") { it.lanPaused && 1 in it.missingSeats }
        assertEquals(originalHost.step, paused.step)
        val resumedHost = h.await("host accepted reconnect") {
            !it.lanPaused && it.resumeSerial > originalHost.resumeSerial
        }
        val resumedGuest = g.await("guest reconnected automatically") {
            !it.lanPaused && !it.reconnecting && it.resumeSerial > originalGuest.resumeSerial
        }
        for ((before, after) in listOf(originalHost to resumedHost, originalGuest to resumedGuest)) {
            assertEquals(before.id, after.id)
            assertEquals(before.lanSeat, after.lanSeat)
            assertEquals(before.step, after.step)
            assertEquals(before.table.toString(), after.table.toString())
            assertTrue(after.missingSeats.isEmpty())
        }
        advance(h, g)
        compareViews(h.state.value.table, g.state.value.table)
        assertEquals(originalHost.step + 1, g.state.value.step)
        assertEquals(guest.original, guest.db.latest())
    }

    @Test
    fun completeMatchAndReplay() = fixture(south = false) { host, guest ->
        val h = host.game
        val g = guest.game
        var first: PlayState? = null
        var hands = 0
        while (!h.state.value.table.getBoolean("done")) {
            val current = g.state.value
            check(current.step < 3000)
            val mark = first == null && current.table.needsPlayer()
            if (mark) first = current
            if (current.table.settled()) {
                hands++
                Log.i("LanGameTest", "Hand $hands settled at step ${current.step}")
            }
            advance(h, g, mark)
        }
        val end = g.state.value
        compareViews(h.state.value.table, end.table)
        assertTrue(hands > 0)
        val a = checkNotNull(host.db.latest())
        val b = checkNotNull(guest.db.load(end.id))
        assertTrue(a.done && b.done)
        assertEquals(guest.original, guest.db.latest())
        assertEquals(1, b.originSeat)
        assertEquals(a.history.map { it.drop(1) + it.take(1) }, b.history)
        val choice = checkNotNull(first)
        val saved = guest.db.decisions(b.id).single { it.marked }
        assertEquals(choice.step, saved.step)
        assertEquals(choice.table.choice(), saved.selected)
        ReplayTape(b).use { replay ->
            // Replay attaches humanSeats after masking. Canonicalize the top-level
            // key order before comparing the exact local hand and event stream.
            for (frame in listOf(choice, end)) {
                assertEquals(frame.table.forPlayer().toString(),
                    replay.frame(frame.step).board.forPlayer().toString())
            }
        }
        Log.i("LanGameTest", "Replayed ${hands + 1} hands, ${a.history.size} steps from the guest's seat")
    }

    // Drive only this device's own seat. The host must wait for the guest at
    // every decision and settlement, just as it would with manual play.
    private suspend fun finishOverLan(client: Client, first: PlayState, seat: Int, report: (String) -> Unit) {
        val game = client.game
        var state = first
        var hands = 1
        var lastSettlement = -1
        val dropAt = InstrumentationRegistry.getArguments().getString("dropAt")?.toInt()
        var dropped = false
        while (!state.table.getBoolean("done")) {
            val board = state.table
            val step = state.step
            val serial = state.resumeSerial
            val paused = state.lanPaused || state.reconnecting
            check(step < 3000 && state.lanSeat == seat)
            check(!state.rejected) { "seat=$seat rejected at step=$step serial=$serial" }
            assertEquals(if (seat == 0) 3 else 9, board.getInt("humanSeats"))
            if (paused) {
                report("paused seat=$seat step=$step serial=$serial missing=${state.missingSeats} submitted=${state.submitted}")
            } else if (seat != 0 && dropAt != null && !dropped && step >= dropAt &&
                !state.submitted && board.needsPlayer() && !board.settled()) {
                // The host needs this choice. Interrupt TCP here so neither
                // side can advance past the tested turn before resynchronizing.
                dropped = true
                report("drop TCP seat=$seat step=$step serial=$serial")
                game.simulateDrop()
                state = game.await("automatic return at step=$step") {
                    !it.lanPaused && !it.reconnecting && it.resumeSerial > serial
                }
                assertEquals(step, state.step)
                assertEquals(seat, state.lanSeat)
                assertTrue(!state.submitted)
                assertEquals(board.toString(), state.table.toString())
                report("restored TCP seat=$seat step=$step serial=${state.resumeSerial}")
                continue
            } else if (!state.submitted) {
                when {
                    board.settled() -> {
                        if (lastSettlement != step) {
                            report("hand=$hands step=$step")
                            lastSettlement = step
                            hands++
                        }
                        game.next(board)
                    }
                    board.needsPlayer() -> game.play(board, board.choice())
                    seat == 0 -> game.runTurn(board, 25L, false)
                }
            }
            // Like the Activity clock, wake on a restored connection even if the
            // same step is still open. Only re-drive an unsubmitted decision.
            state = game.await("next network turn from step=$step serial=$serial") {
                val changed = it.step > step || it.resumeSerial != serial || it.rejected ||
                    (it.lanPaused || it.reconnecting) != paused
                changed && (!it.table.getBoolean("done") || (it.id > 0 && it.lanSeat == null))
            }
            if (state.resumeSerial != serial) {
                report("reconnected seat=$seat step=${state.step} serial=${state.resumeSerial} submitted=${state.submitted}")
            }
        }
        if (dropAt != null) {
            if (seat != 0) assertTrue(dropped)
            assertTrue(state.resumeSerial > first.resumeSerial)
        }
        val save = checkNotNull(client.db.load(state.id))
        assertTrue(save.done)
        assertEquals(seat, save.originSeat)
        assertEquals(state.step, save.history.size)
        if (seat != 0) assertEquals(client.original, client.db.latest())
        ReplayTape(save).use { tape ->
            val end = tape.frame(state.step).board
            assertTrue(end.getBoolean("done"))
            assertEquals(state.table.getJSONObject("result").getJSONArray("scores").toString(),
                end.getJSONObject("result").getJSONArray("scores").toString())
        }
        // Rotate both results and journal rows back to room order before
        // comparing reports from the two separate instrumentation runs.
        val scores = state.table.getJSONObject("result").getJSONArray("scores")
        val ordered = List(4) { scores.getInt((it - seat).mod(4)) }
        val history = save.history.map { it.takeLast(seat) + it.dropLast(seat) }
        report("completed hands=$hands steps=${state.step} scores=$ordered moves=${history.hashCode()}")
    }

    private suspend fun Game.acceptAiReplacement(): PlayState {
        await("guest disconnected") { it.lanPaused && 1 in it.missingSeats }
        replaceWithAi(1)
        return await("AI replacement") {
            !it.lanPaused && it.missingSeats.isEmpty() && it.table.getInt("humanSeats") == 1
        }
    }

    // Only the two already-paired QA processes use this extra socket. It exchanges
    // phase labels, never gameplay, so neither side needs sleeps to simulate an
    // outage while waiting for the other to finish its assertions.
    private suspend fun checkpointSocket(id: String, address: String?): Socket {
        val port = 49_152 + id.hashCode().mod(16_384)
        if (address == null) return ServerSocket(port, 1).use {
            it.soTimeout = 60_000
            it.accept()
        }
        repeat(300) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(address, port), 5_000)
                return socket
            } catch (_: ConnectException) {
                socket.close()
                delay(200)
            } catch (e: Exception) {
                socket.close()
                throw e
            }
        }
        error("Host did not open the test checkpoint")
    }

    private suspend fun reconnectAcrossDevices(client: Client, first: PlayState, id: String, address: String?,
                                              report: (String) -> Unit) = withContext(Dispatchers.IO) {
        val game = client.game
        val host = address == null
        val seat = if (host) 0 else 1
        checkpointSocket(id, address).use { socket ->
            socket.soTimeout = 120_000
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            fun sync(phase: String) {
                val message = "$id/$phase"
                if (host) assertEquals(message, input.readUTF())
                output.writeUTF(message)
                output.flush()
                if (!host) assertEquals(message, input.readUTF())
                report("seat=$seat $phase")
            }
            fun unchanged(before: PlayState, after: PlayState) {
                assertEquals(seat, after.lanSeat)
                assertEquals(before.id, after.id)
                assertEquals(before.step, after.step)
                assertEquals(before.submitted, after.submitted)
                assertEquals(before.table.getJSONArray("hand").toString(), after.table.getJSONArray("hand").toString())
                assertEquals(before.table.actions().toString(), after.table.actions().toString())
            }
            suspend fun pause(before: PlayState) {
                sync("drop step=${before.step}")
                if (!host) game.detach()
                val paused = game.await("paused") { it.lanPaused && (if (host) 1 in it.missingSeats else it.detached) }
                unchanged(before, paused)
                // Declining takeover leaves the game paused. Exercise an actual
                // move or timer and drain the mailbox before checking the step.
                if (paused.table.needsPlayer()) game.play(paused.table, paused.table.choice())
                else game.runTurn(paused.table, 0L, false)
                game.feedback(!paused.feedback)
                val blocked = game.await("paused mailbox") { it.feedback != paused.feedback }
                assertTrue(blocked.lanPaused)
                unchanged(before, blocked)
                sync("paused step=${blocked.step}")
            }

            // Stop at the first guest decision, with the host batch already
            // submitted. Neither the batch nor the guest's hand may be lost.
            var turn = first
            while (if (host) !turn.submitted else !turn.table.needsPlayer()) {
                val step = turn.step
                check(step < 12)
                if (host) {
                    if (turn.table.needsPlayer()) game.play(turn.table, turn.table.choice())
                    else game.runTurn(turn.table, 0L, false)
                }
                turn = game.await("first guest turn") { it.step > step || it.submitted }
            }
            pause(turn)
            if (!host) game.reconnect()
            val resumed = game.await("seat restored") { !it.lanPaused && !it.reconnecting && !it.detached }
            unchanged(turn, resumed)
            assertEquals(if (host) 3 else 9, resumed.table.getInt("humanSeats"))
            sync("resumed step=${resumed.step}")
            if (!host) game.play(resumed.table, resumed.table.choice())
            val moved = game.await("guest choice committed") { it.step == resumed.step + 1 }
            val index = if (host) checkNotNull(client.db.latest()).history[resumed.step][1] else resumed.table.choice()
            val discard = moved.table.getJSONArray("players").getJSONObject(1 - seat)
                .getJSONArray("river").getJSONObject(0).getString("pai")
            sync("played step=${moved.step} choice=$index discard=$discard")

            pause(moved)
            if (host) game.acceptAiReplacement()
            sync("replaced step=${moved.step}")
            if (host) {
                // Verify the replaced seat actually plays the next discard.
                var progress = game.state.value
                while (progress.table.getJSONArray("players").getJSONObject(1).getJSONArray("river").length() < 2) {
                    val board = progress.table
                    val step = progress.step
                    check(step < 24 && !board.settled() && !progress.lanPaused)
                    if (board.needsPlayer()) game.play(board, board.choice()) else game.runTurn(board, 0L, false)
                    progress = game.await("play after AI replacement") { it.step == step + 1 }
                }
                report("AI discarded step=${progress.step}")
            } else {
                game.reconnect()
                game.await("former guest cannot reclaim AI seat") { it.rejected }
                game.leaveMatch()
                game.state.first { it.returnHome && it.id == client.original.id }
                assertEquals(client.original, client.db.latest())
            }
            sync("takeover complete")
        }
    }

    // Run on two devices with -e fixture true -e lanRole host|<room UUID>.
    @Test fun twoDevices() = pairedGame(reconnect = false)
    @Test fun twoDevicesReconnect() = pairedGame(reconnect = true)

    private fun pairedGame(reconnect: Boolean) {
        val args = InstrumentationRegistry.getArguments()
        val role = args.getString("lanRole").orEmpty()
        val fullMatch = args.getString("fullMatch")
        require(fullMatch == null || fullMatch == "east" || fullMatch == "south")
        assumeTrue(!reconnect || fullMatch == null)
        assumeTrue(args.getString("fixture") == "true" && role.isNotEmpty())
        check(BuildConfig.DEBUG && app.packageName == "dev.riichi.table.qa" && Game.fixtureDb == null)
        val host = role == "host"
        val seat = if (host) 0 else 1
        fun report(text: String) = InstrumentationRegistry.getInstrumentation().sendStatus(2,
            android.os.Bundle().apply { putString("stream", "\n$text\n") })
        fun rivers(board: JSONObject, origin: Int) = List(2) { index ->
            board.getJSONArray("players").getJSONObject((index - origin + 4) % 4)
                .getJSONArray("river").optJSONObject(0)?.getString("pai")
        }
        val savedSeed = Game.fixtureSeed
        Game.fixtureSeed = 42L
        try {
            runBlocking {
                withTimeout(420_000) {
                    withClient { client ->
                        val game = client.game
                        game.rooms()
                        var id = role
                        var address: String? = null
                        if (host) {
                            game.createRoom(fullMatch == "south")
                            id = game.room { it.count == 1 }.id
                            report("room=$id")
                            game.lobby.first { it?.table?.humans == listOf(0, 1) }
                            game.toggleAi(2)
                            game.toggleAi(3)
                            game.room { it.full }
                            game.startRoom(reuse = false)
                        } else {
                            require(UUID.fromString(role).toString() == role)
                            val listing = game.lobby.first { it?.rooms?.any { r -> r.id == role } == true }
                            val room = checkNotNull(listing).rooms.single { it.id == role }
                            check(!java.net.InetAddress.getByName(room.host).isLoopbackAddress)
                            address = room.host
                            report("discovered=${room.host}:${room.port}")
                            game.joinRoom(room)
                        }
                        var state = game.await("connected deal") { it.lanSeat == seat && it.board != null }
                        if (reconnect) {
                            reconnectAcrossDevices(client, state, id, address, ::report)
                            return@withClient
                        }
                        if (fullMatch != null) {
                            assertEquals(fullMatch == "south", state.table.getBoolean("south"))
                            finishOverLan(client, state, seat, ::report)
                            return@withClient
                        }
                        while (rivers(state.table, seat).any { it == null }) {
                            val board = state.table
                            val step = state.step
                            check(step < 8 && !board.settled())
                            if (board.needsPlayer()) game.play(board, board.choice())
                            else if (host) game.runTurn(board, 0L, false)
                            state = game.await("remote discard") { it.step > step }
                        }
                        assertEquals(if (host) 3 else 9, state.table.getInt("humanSeats"))
                        val observed = rivers(state.table, seat)
                        // Each process checks the same two tiles against an independent seed-42 replay.
                        MatchRules().use { rules ->
                            var ref = rules.open(42L)
                            repeat(state.step) {
                                ref = rules.advance(List(4) { i ->
                                    if (i < 2 && ref.needsPlayer(i)) rules.viewFor(i).choice()
                                    else ref.getJSONArray("fallback").getInt(i)
                                })
                            }
                            assertEquals(rivers(ref, 0), observed)
                        }
                        report("seat=$seat step=${state.step} discards=${observed.joinToString(",")}")
                        // The guest leaves only after checking the host's echoed second discard.
                        if (host) game.acceptAiReplacement()
                        else {
                            game.leaveMatch()
                            game.state.first { it.returnHome && it.id == client.original.id }
                            assertEquals(client.original, client.db.latest())
                        }
                    }
                }
            }
        } finally {
            Game.fixtureSeed = savedSeed
        }
    }
}
