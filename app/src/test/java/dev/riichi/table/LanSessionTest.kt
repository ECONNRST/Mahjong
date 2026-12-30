package dev.riichi.table

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanSessionTest {
    // Real UDP/TCP on loopback, with the test thread acting as Game's serial
    // mailbox. No sleeps or concurrent access to a session's mutable state.
    private class Network(private val scope: CoroutineScope) {
        private val events = Channel<suspend () -> Unit>(Channel.UNLIMITED)
        private val devices = mutableListOf<LanSession>()
        val choices = mutableListOf<Triple<Int, Int, Int>>()
        val lost = mutableListOf<Int>()
        val frames = mutableMapOf<Int, MutableList<LanFrame>>()
        var linkChanges = 0

        fun device(discover: Boolean = true) = LanSession(null, scope, { events.trySend(it) },
            onChoice = { seat, step, choice -> choices.add(Triple(seat, step, choice)) },
            onFrame = { table, frame ->
                assertEquals(table.seat, frame.board.getInt("originSeat"))
                frames.getOrPut(table.seat) { mutableListOf() }.add(frame)
            },
            onLost = { lost.add(it) },
            onLink = { linkChanges++ }
        ).also { devices.add(it); if (discover) it.search() }

        suspend fun await(label: String, ready: () -> Boolean) {
            val reached = withTimeoutOrNull(7000) {
                while (!ready()) events.receive().invoke()
                true
            }
            if (reached != true) {
                val status = devices.map {
                    "seat=${it.table?.seat} offline=${it.offline} retry=${it.reconnecting} " +
                        "rejected=${it.rejected} lobby=${it.lobby.value}"
                }
                throw AssertionError("Timed out waiting for $label: $status")
            }
        }

        suspend fun find(guest: LanSession, host: LanSession): LanRoom {
            val table = checkNotNull(host.table)
            fun match() = guest.lobby.value?.rooms?.singleOrNull { it.id == table.id && it.count == table.count }
            guest.refresh()
            await("discovery") { match() != null }
            return checkNotNull(match())
        }

        // Exercise the real protocol without loading the Android rules JNI.
        // Give each guest a distinct rack so swapping identities is observable.
        fun deal(host: LanSession, step: Int = 0, settled: Boolean = false) {
            val room = checkNotNull(host.table)
            host.publish(step) { seat ->
                val players = JSONArray()
                repeat(4) { players.put(JSONObject("""{"count":13,"score":25000,"river":[],"melds":[]}""")) }
                JSONObject("""{
                    "originSeat":$seat,"south":${room.south},"oya":${4 - seat},"kyoku":1,
                    "wind":0,"honba":0,"sticks":0,"turn":${4 - seat},"left":${69 - step},
                    "drawn":false,"dora":["P"],"done":false,"result":null,
                    "hand":["${seat}m","4m","5m","6m","7m","8m","9m","4p","5p","6p","7s","8s","9s"],
                    "events":[[{"type":"start_game","id":0}],[],[],[]],
                    "legal":[[{"type":"none","actor":0},{"type":"hora","actor":0}],[],[],[]],
                    "fallback":[1,-1,-1,-1]
                }""").put("players", players).apply {
                    if (settled) {
                        put("result", JSONObject("""{"wins":[]}"""))
                        put("legal", JSONArray("[[],[],[],[]]"))
                        put("fallback", JSONArray("[-1,-1,-1,-1]"))
                    }
                }
            }
        }

        suspend fun start(host: LanSession, vararg guests: LanSession): LanRoom {
            host.create(south = false, simple = true)
            val room = find(guests.first(), host)
            guests.forEachIndexed { index, guest ->
                guest.join(room)
                await("seat ${index + 1}") { guest.table?.seat == index + 1 }
            }
            for (seat in (guests.size + 1)..3) host.toggle(seat)
            await("all seated") { guests.all { it.table?.full == true } }
            checkNotNull(host.start())
            deal(host)
            await("all dealt") { frames.size == guests.size }
            return room
        }

        fun close() {
            devices.forEach { it.close() }
            events.close()
            scope.coroutineContext.cancelChildren()
        }
    }

    private fun network(test: suspend Network.() -> Unit) = runBlocking {
        val network = Network(this)
        try { network.test() } finally { network.close() }
    }

    @Test fun seatsStayAssignedAcrossLeaveRefillStartAndDisconnect() = network {
        val host = device()
        host.create(south = true, simple = true)
        assertNull(host.start())
        val first = device()
        first.join(find(first, host))
        await("first player") { first.table?.seat == 1 }
        assertTrue(first.table!!.south && first.table!!.simple)
        first.toggle(2)
        assertEquals(LanSeat.Empty, first.table!!.seats[2])
        host.toggle(1)
        assertEquals(LanSeat.Human, host.table!!.seats[1])
        host.toggle(2)
        await("AI seat") { first.table?.seats?.get(2) == LanSeat.Ai }
        val third = device()
        third.join(find(third, host))
        await("full table") { third.table?.seat == 3 && first.table?.full == true }
        assertNull(third.start())
        first.search()
        await("leave") { third.table?.seats?.get(1) == LanSeat.Empty }
        assertNull(host.start())
        val next = device()
        next.join(find(next, host))
        await("replacement") { next.table?.seat == 1 && third.table?.full == true }
        assertEquals(3, third.table!!.seat)
        val table = checkNotNull(host.start())
        assertEquals(listOf(0, 1, 3), table.humans)
        assertEquals(table.seats, next.table!!.seats)
        assertEquals(0b1101, next.table!!.mask())
        assertNull(host.start())
        host.toggle(2)
        assertEquals(table, host.table)

        // The sender's connection, not arrival order, identifies the seat.
        deal(host)
        await("first frame") { frames.size == 2 }
        third.move(0, 1)
        next.move(0, 0)
        await("both choices") { choices.size == 2 }
        assertEquals(setOf(Triple(3, 0, 1), Triple(1, 0, 0)), choices.toSet())
        third.close()
        await("disconnected seat") { host.offline == setOf(3) && next.offline == setOf(3) }
        assertEquals(listOf(3), lost)
        assertTrue(host.paused && next.paused)
        assertEquals(table, host.table)
        assertFalse(next.replaceWithAi(3))
        assertFalse(host.replaceWithAi(1))
        assertTrue(host.replaceWithAi(3))
        assertFalse(host.replaceWithAi(3))
        await("host chose AI") { !next.paused && next.table?.seats?.get(3) == LanSeat.Ai }
        assertEquals(table.withSeat(3, LanSeat.Ai), host.table)
        assertFalse(host.paused)
    }

    @Test fun twoMissingPlayersKeepIndependentReservationsUntilReturnOrExplicitReplacement() = network {
        val host = device()
        val first = device()
        val second = device()
        val third = device()
        val room = start(host, first, second, third)
        assertFalse(host.detach())
        assertTrue(first.detach())
        assertTrue(second.detach())
        await("two reservations") { host.offline == setOf(1, 2) && third.offline == setOf(1, 2) }
        assertEquals(listOf(0, 1, 2, 3), host.table!!.humans)
        assertTrue(host.paused && third.paused)
        assertTrue(runCatching { deal(host, 1) }.isFailure)
        // A stale discovery result is not an invitation to take an empty connection.
        val spectator = device()
        spectator.join(room)
        await("late join refused") { spectator.lobby.value?.error != null }
        assertNull(spectator.table)
        assertEquals(setOf(1, 2), host.offline)
        second.retry()
        await("one rejoined") {
            host.offline == setOf(1) && second.offline == setOf(1) && third.offline == setOf(1)
        }
        assertTrue(second.paused && host.paused && third.paused)
        assertEquals(2, second.table!!.seat)
        assertFalse(host.replaceWithAi(0))
        assertFalse(host.replaceWithAi(2))
        assertFalse(host.replaceWithAi(3))
        assertTrue(host.replaceWithAi(1))
        await("last reservation resolved") {
            listOf(host, second, third).all { !it.paused && it.table?.seats?.get(1) == LanSeat.Ai }
        }
        first.retry()
        await("old reservation refused") { first.rejected }
        assertEquals(listOf(0, 2, 3), host.table!!.humans)
        assertTrue(host.offline.isEmpty())
        assertTrue(linkChanges > 0)
        deal(host, 1)
        await("new frame") { listOf(2, 3).all { frames[it]?.last()?.step == 1 } }
        assertEquals(0, frames.getValue(1).last().step)
        for (seat in 2..3) {
            val board = frames.getValue(seat).last().board
            assertEquals("${seat}m", board.getJSONArray("hand").getString(0))
            assertEquals(host.table!!.mask(seat), board.getInt("humanSeats"))
        }
    }

    @Test fun automaticRejoinResendsTheUncommittedChoiceWithoutReopeningTheTurn() = network {
        val host = device()
        val guest = device()
        start(host, guest)
        val board = board("", "none hora", "", "")
        val turn = LanTurn()
        guest.move(1, 0) // Input for a different frame cannot occupy the current decision.
        guest.move(0, 1)
        guest.move(0, 0) // An extra tap cannot overwrite the pending answer.
        assertEquals(1, checkNotNull(guest.ticket).choice)
        await("first choice") { choices.size == 1 }
        assertTrue(turn.answer(1, choices.single().third, board))
        guest.simulateDrop()
        await("host paused") { 1 in host.offline }
        assertTrue(host.paused)
        await("choice after reconnect") { !host.paused && !guest.paused && choices.size >= 2 }
        assertEquals(listOf(Triple(1, 0, 1), Triple(1, 0, 1)), choices)
        assertFalse(turn.answer(1, choices.last().third, board))
        turn.submit(listOf(-1, LanTurn.WAITING, -1, -1))
        assertEquals(listOf(-1, 1, -1, -1), turn.batch(board, host.table!!.humans) { error("Unexpected AI") })
        deal(host, 1)
        await("next decision") { frames[1]?.last()?.step == 1 }
        assertEquals(1, guest.table!!.seat)
        assertFalse(guest.reconnecting || guest.rejected)
    }

    @Test fun restoringASeatRequiresItsOwnIdentityAndReturnsOnlyItsPrivateFrame() = network {
        val host = device()
        val first = device()
        val second = device()
        start(host, first, second)
        first.move(0, 1)
        await("original move") { choices.size == 1 }
        val ticket = checkNotNull(first.ticket)
        assertFalse(ticket.toString().contains(ticket.secret))
        val checkpoint = GuestCheckpoint(ticket, mapOf(0 to 1), setOf(0), assisted = true, reachSlot = null)
        val decoded = GuestCheckpoint.decode(checkpoint.encode())
        assertEquals(checkpoint.choices, decoded.choices)
        assertEquals(checkpoint.marks, decoded.marks)
        assertTrue(decoded.assisted)
        val saved = decoded.ticket
        assertEquals(1, saved.choice)
        val other = checkNotNull(second.ticket)
        assertTrue(saved.secret != other.secret)
        assertTrue(first.detach())
        first.close()
        await("reserved seat") { host.offline == setOf(1) && second.offline == setOf(1) }

        val wrongPlayer = device(discover = false)
        assertFalse(wrongPlayer.restore(saved.copy(step = -1)))
        assertFalse(wrongPlayer.restore(saved.copy(table = saved.table.copy(seat = 0))))
        assertTrue(wrongPlayer.restore(saved.copy(secret = other.secret)))
        await("other player's identity refused") { wrongPlayer.rejected }
        assertNull(wrongPlayer.ticket)
        assertFalse(wrongPlayer.retry())
        assertEquals(setOf(1), host.offline)
        assertEquals(1, frames.getValue(1).size)
        assertEquals(1, choices.size)

        val restored = device(discover = false)
        assertTrue(restored.restore(saved))
        await("restored player seated") {
            !host.paused && !second.paused && !restored.paused &&
                frames.getValue(1).size == 2 && choices.size == 2
        }
        assertEquals(1, restored.table!!.seat)
        val frame = frames.getValue(1).last()
        assertTrue(frame.resync && frame.submitted)
        assertEquals("1m", frame.board.getJSONArray("hand").getString(0))
        assertEquals(choices.first(), choices.last())
        assertEquals(1, frames.getValue(2).size)
        assertEquals(2, second.table!!.seat)
    }

    @Test fun rejoiningAfterACommitReceivesTheNewStepWithoutResendingTheOldMove() = network {
        val host = device()
        val guest = device()
        start(host, guest)
        guest.move(0, 0)
        await("host received move") { choices.size == 1 }
        // The host committed the move but the guest disconnected before
        // dispatching its next frame. The stale callback must be ignored.
        deal(host, 1)
        assertTrue(guest.detach())
        await("detached") { host.offline == setOf(1) }
        guest.retry()
        await("restored after commit") { !host.paused && !guest.paused && frames[1]?.last()?.step == 1 }
        assertTrue(frames.getValue(1).last().resync)
        assertFalse(frames.getValue(1).last().submitted)
        guest.move(1, 1)
        await("new step accepted") { choices.last().second == 1 }
        assertEquals(listOf(Triple(1, 0, 0), Triple(1, 1, 1)), choices)
    }

    @Test fun settlementAcknowledgementSurvivesManualReturnButNotTheNextDeal() = network {
        val host = device()
        val guest = device()
        start(host, guest)
        deal(host, 1, settled = true)
        await("settlement") { frames[1]?.last()?.step == 1 }
        guest.move(1, -1)
        await("first acknowledgement") { choices.size == 1 }
        assertTrue(guest.detach())
        await("reserved during settlement") { host.paused }
        assertTrue(guest.retry())
        await("resent acknowledgement") { !host.paused && !guest.paused && choices.size == 2 }
        assertEquals(listOf(Triple(1, 1, -1), Triple(1, 1, -1)), choices)
        deal(host, 2)
        await("next hand") { frames[1]?.last()?.step == 2 }
        assertNull(checkNotNull(guest.ticket).choice)
    }

    @Test fun closingTheActiveRoomReportsAnEndInsteadOfStartingAnEndlessRetry() = network {
        val host = device()
        val guest = device()
        start(host, guest)
        host.close()
        await("table closed") { guest.rejected }
        assertFalse(guest.reconnecting)
        assertTrue(choices.isEmpty())
    }

    @Test fun closingTheWaitingRoomReturnsEveryGuestToDiscovery() = network {
        val host = device()
        host.create(south = true, simple = false)
        val first = device()
        val second = device()
        val room = find(first, host)
        first.join(room)
        second.join(room)
        await("two admissions") { listOf(first, second).all { it.table?.count == 3 } }
        host.close()
        await("both guests released") { listOf(first, second).all { it.lobby.value?.error != null } }
        for (guest in listOf(first, second)) {
            assertNull(guest.table)
            assertFalse(guest.lobby.value!!.joining || guest.paused || guest.reconnecting)
        }
        assertTrue(lost.isEmpty())
    }

    @Test fun twoGuestsRacingForTheLastSeatCannotBothJoin() = network {
        val host = device()
        host.create(south = false, simple = false)
        host.toggle(2)
        host.toggle(3)
        val contenders = listOf(device(), device())
        val room = find(contenders.first(), host)
        // Both guests act on the same discovery response before the host
        // processes either join request.
        contenders.forEach { it.join(room) }
        await("one admission and one rejection") {
            contenders.count { it.table != null } == 1 &&
                contenders.count { it.lobby.value?.error != null } == 1
        }
        val winner = contenders.single { it.table != null }
        val other = contenders.single { it.table == null }
        assertFalse(other.lobby.value!!.joining)
        assertEquals(1, winner.table!!.seat)
        assertEquals(listOf(0, 1), checkNotNull(host.start()).humans)
        assertNull(winner.start())
    }

    @Test fun changingRoomsInvalidatesPendingCallbacksFromThePreviousHost() = network {
        val first = device()
        val second = device()
        first.create(south = false, simple = true)
        val old = find(second, first)
        second.join(old)
        await("original room") { second.table?.id == old.id }
        first.toggle(3)
        first.search()
        // Leave before pumping the queued seat update and disconnect.
        second.search()
        second.create(south = true, simple = false)
        val fresh = find(first, second)
        assertNotEquals(old.id, fresh.id)
        first.join(fresh)
        await("new room") { first.table?.id == fresh.id }
        assertEquals(second.table!!.copy(seat = 1), first.table)
        assertTrue(first.table!!.south)
        assertFalse(first.table!!.simple)
        assertEquals(LanSeat.Empty, first.table!!.seats[3])
        assertNull(second.lobby.value!!.error)
    }

    private fun board(vararg actions: String, riichi: Int = -1): JSONObject {
        val legal = JSONArray()
        val players = JSONArray()
        actions.forEachIndexed { seat, options ->
            val moves = JSONArray()
            for (type in options.split(' ')) if (type.isNotEmpty()) moves.put(JSONObject().put("type", type))
            legal.put(moves)
            players.put(JSONObject().put("riichi", riichi == seat))
        }
        return JSONObject().put("legal", legal).put("players", players)
    }

    @Test fun eachEligiblePlayerMustAnswerExactlyOnceRegardlessOfLocalTiming() {
        val board = board("", "none pon", "none hora", "none chi")
        val turn = LanTurn()
        val humans = listOf(0, 1, 2)
        fun batch() = turn.batch(board, humans) { error("A human choice was delegated") }
        assertFalse(turn.answer(0, 0, board))
        assertFalse(turn.answer(4, 0, board))
        assertTrue(turn.answer(1, 1, board))
        assertFalse(turn.answer(1, 0, board))
        assertNull(batch())
        turn.submit(listOf(-1, LanTurn.WAITING, LanTurn.WAITING, 1))
        turn.submit(listOf(-1, 0, 0, 0))
        assertFalse(turn.answer(2, 2, board))
        assertNull(batch())
        assertTrue(turn.answer(2, 0, board))
        assertEquals(listOf(-1, 1, 0, 1), batch())
    }

    @Test fun forcedPassAndRiichiDrawDoNotBlockTheSinglePostCallDiscard() {
        val board = board("", "none", "dahai", "dahai", riichi = 2)
        val turn = LanTurn()
        turn.submit(listOf(-1, 0, 0, LanTurn.WAITING))
        fun batch() = turn.batch(board, listOf(0, 1, 2, 3)) { error("Unexpected AI") }
        assertFalse(turn.answer(1, 0, board))
        assertFalse(turn.answer(2, 0, board))
        assertNull(batch())
        assertTrue(turn.answer(3, 0, board))
        assertEquals(listOf(-1, 0, 0, 0), batch())
    }

    @Test fun choosingAiFillsOnlyMissingRepliesAndKeepsAlreadySubmittedHumanMoves() {
        val board = board("", "none hora", "none pon", "")
        val turn = LanTurn()
        turn.submit(listOf(-1, LanTurn.WAITING, LanTurn.WAITING, -1))
        assertTrue(turn.answer(2, 1, board))
        val delegated = mutableListOf<Int>()
        fun batch(vararg humans: Int) = turn.batch(board, humans.toList()) { delegated.add(it); 0 }
        assertNull(batch(0, 1, 2))
        assertTrue(delegated.isEmpty())
        // Both players were replaced. Seat 2's earlier submitted move still stands.
        assertEquals(listOf(-1, 0, 1, -1), batch(0))
        assertEquals(listOf(1), delegated)
    }

    @Test fun settlementWaitsForAcknowledgementsAndRejectsMovesOrFinishedGames() {
        val board = JSONObject().put("result", JSONObject()).put("done", false)
        val turn = LanTurn()
        fun batch() = turn.batch(board, listOf(0, 2, 3)) { error("AI cannot acknowledge a settlement") }
        assertFalse(turn.answer(2, 0, board))
        assertTrue(turn.answer(2, -1, board))
        assertFalse(turn.answer(2, -1, board))
        turn.submit(emptyList())
        assertNull(batch())
        assertTrue(turn.answer(3, -1, board))
        assertEquals(emptyList<Int>(), batch())
        assertFalse(LanTurn().answer(2, -1, board.put("done", true)))
    }
}
