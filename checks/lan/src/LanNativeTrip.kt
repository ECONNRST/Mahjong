package dev.riichi.table

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import org.junit.Test

/** Colab host-side cross-check. The Android tests cover the Game and Journal layer. */
class LanNativeTrip {
    @Test fun threeGuestsPlayBothFormats() = runBlocking {
        for (south in listOf(true, false)) {
            val batch = mutableMapOf<Int, Int>()
            val incoming = Channel<suspend () -> Unit>(Channel.UNLIMITED)
            val seats = mutableMapOf<Int, LanFrame>()
            val all = mutableListOf<LanSession>()
            var stage = 0
            suspend fun waitFor(condition: () -> Boolean) = withTimeout(30_000) {
                while (!condition()) incoming.receive()()
            }
            fun device() = LanSession(null, this, { incoming.trySend(it) },
                { seat, step, choice -> check(step == stage); check(batch.put(seat,choice) == null) },
                { table,frame ->
                    check(frame.step == stage)
                    check(seats.put(table.seat,frame) == null)
                }, { error("unexpected disconnect at $stage, seat $it") }
            ).also { all.add(it); it.search() }
            try {
                val host = device()
                host.create(south, true)
                val guests = List(3) { device() }
                guests.forEachIndexed { i, guest ->
                    waitFor { guest.lobby.value?.rooms?.any { it.id == host.table!!.id } == true }
                    guest.join(guest.lobby.value!!.rooms.first { it.id == host.table!!.id })
                    waitFor { guest.table?.seat == i+1 }
                }
                check(host.start()!!.full)
                val moves = mutableListOf<List<Int>>()
                val actions = IntArray(4)
                val seed = if (south) 7343L else 42L
                MatchRules().use { engine ->
                    var b = engine.open(seed, south = south)
                    while (true) {
                        check(stage < 3000)
                        val done = b.getBoolean("done")
                        val save = if (done) Save(1L, seed, moves, true, false, south = south) else null
                        // Keep even a fast desktop under the transport safety limit.
                        delay(22)
                        host.publish(engine, stage, save)
                        waitFor { seats.size == 3 }
                        val ack = b.settled()
                        val local = if (ack) emptyList() else List(4) { b.getJSONArray("fallback").getInt(it) }
                        for (seat in 1..3) {
                            val f = seats.getValue(seat)
                            check(done == (f.archive != null))
                            val guest = f.board
                            check(guest.getInt("originSeat") == seat)
                            check(guest.getInt("humanSeats") == 15)
                            check(guest.getInt("oya") == (b.getInt("oya")-seat).mod(4))
                            for (i in 1..3) check(guest.eventsFor(i).length() == 0 && guest.actions(i).length() == 0)
                            check(guest.needsPlayer() == b.needsPlayer(seat))
                            check(guest.settled() == ack && guest.getBoolean("done") == done)
                            if (done) {
                                check(f.archive!!.getJSONArray("history").length() == stage)
                                val result = guest.getJSONObject("result").getJSONArray("scores")
                                for (index in 0..3) check(result.getInt(index) == b.getJSONObject("result")
                                    .getJSONArray("scores").getInt((index+seat)%4))
                            } else if (ack || guest.needsPlayer()) {
                                val choice = if (ack) -1 else guest.getJSONArray("fallback").getInt(0)
                                if (!ack) check(choice == local[seat])
                                actions[seat]++
                                guests[seat-1].move(stage, choice)
                            }
                        }
                        if (done) break
                        val need = (1..3).count { ack || b.needsPlayer(it) }
                        waitFor { batch.size == need }
                        val turn = LanTurn()
                        for ((seat,choice) in batch) check(turn.answer(seat,choice,b))
                        turn.submit(local.mapIndexed { seat, v -> if (seat in batch) LanTurn.WAITING else v })
                        val actual = checkNotNull(turn.batch(b, (0..3).toList()) { error("AI on a human seat") })
                        check(actual == local)
                        moves.add(actual)
                        b = engine.advance(actual)
                        stage++
                        seats.clear()
                        batch.clear()
                    }
                }
                println("LAN native south=$south steps=$stage actions=${actions.toList()}")
            } finally {
                all.forEach { it.close() }
                coroutineContext.cancelChildren()
            }
        }
    }
}
