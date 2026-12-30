package dev.riichi.table

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MatchFactsTest {
    @Test
    fun doubleRonOpenMeldsAndSticksAreCountedPerHand() {
        var facts = MatchFacts(List(4) { 25_000 }, 0, 0, 0, 0, 0, 0L)
        fun hand(scores: List<Int>, paid: String, melds: List<String>, wins: String, sticks: Int = 0) {
            val me = JSONObject().put("melds", JSONArray(melds.map { JSONObject().put("type", it) }))
            val result = JSONObject().put("before", JSONArray(facts.scores)).put("scores", JSONArray(scores))
                .put("riichiPaid", JSONArray(paid)).put("wins", JSONArray(wins))
            facts = facts.includingSettlement(JSONObject().put("result", result)
                .put("sticks", sticks).put("players", JSONArray().put(me)))
        }
        // 4,300 with honba, 2,000 in sticks, 1,000 paid earlier. Net gain 5,300.
        hand(listOf(30300, 21900, 23900, 23900), "[1000,1000,0,0]", listOf("ankan"),
            """[{"actor":0,"target":0,"deltas":[6300,-2100,-1100,-1100],"deposits":2000}]""")
        assertEquals(MatchFacts(facts.scores, 1, 1, 1, 0, 0, 4300L), facts)

        hand(listOf(25100, 25800, 23900, 25200), "[0,0,0,0]", listOf("chi", "kakan", "daiminkan"),
            """[{"actor":1,"target":0,"deltas":[-3900,3900,0,0],"deposits":0},
                {"actor":3,"target":0,"deltas":[-1300,0,0,1300],"deposits":0}]""")
        assertEquals(MatchFacts(facts.scores, 2, 1, 1, 1, 1, 4300L), facts)

        hand(listOf(23100, 24800, 27900, 24200), "[0,0,0,0]", listOf("pon"),
            """[{"actor":2,"target":2,"deltas":[-2000,-1000,4000,-1000],"deposits":0}]""")
        // The nearer winner takes the pot. Seat zero is the second winner.
        hand(listOf(24400, 19600, 26900, 29100), "[0,0,1000,0]", emptyList(),
            """[{"actor":3,"target":1,"deltas":[0,-3900,0,4900],"deposits":1000},
                {"actor":0,"target":1,"deltas":[1300,-1300,0,0],"deposits":0}]""")
        assertEquals(MatchFacts(facts.scores, 4, 1, 2, 1, 2, 5600L), facts)

        // A drawn hand can carry a stick. Its final award counts as no one's win.
        hand(listOf(23400, 19600, 26900, 29100), "[1000,0,0,0]", emptyList(), "[]", sticks = 1)
        hand(listOf(23400, 19600, 26900, 30100), "[0,0,0,0]", emptyList(), "[]")
        assertEquals(MatchFacts(facts.scores, 6, 2, 2, 1, 2, 5600L), facts)
    }

    @Test
    fun replayMatchesPublicEventsInBothFormatsWithoutResettingTheLiveTable() = runBlocking {
        for (south in listOf(false, true)) {
            MatchRules().use { live ->
                val seed = 42L
                val history = mutableListOf<List<Int>>()
                var board = live.open(seed, south = south)
                var hands = 0
                var riichi = 0
                var won = 0
                var dealtIn = 0
                var opened = 0
                var points = 0L
                val calls = setOf("chi", "pon", "daiminkan", "kakan")
                while (!board.getBoolean("done")) {
                    check(history.size < 3000)
                    val batch = if (board.settled()) emptyList() else List(4) { seat ->
                        val moves = board.actions(seat)
                        // Exercise calls in east. Keep the known south fixture unchanged.
                        val claim = if (south || seat != 0) null else (0 until moves.length()).firstOrNull {
                            moves.getJSONObject(it).getString("type") in calls
                        }
                        claim ?: board.getJSONArray("fallback").getInt(seat)
                    }
                    history.add(batch)
                    board = live.advance(batch)
                    if (!board.settled()) continue
                    hands++
                    val events = board.eventsFor(0)
                    val actions = List(events.length()) { events.getJSONObject(it) }
                    val mine = actions.filter { it.optInt("actor", -1) == 0 }
                    if (mine.any { it.getString("type") == "reach_accepted" }) riichi++
                    if (mine.any { it.getString("type") in calls }) opened++
                    val wins = actions.filter { it.getString("type") == "hora" }
                    if (wins.any { it.getInt("target") == 0 && it.getInt("actor") != 0 }) dealtIn++
                    wins.singleOrNull { it.getInt("actor") == 0 }?.let { win ->
                        won++
                        // Sum the payers independently of the winner's pot and net change.
                        points -= (1..3).sumOf { win.getJSONArray("deltas").getLong(it) }
                    }
                }
                val scores = List(4) { board.getJSONArray("players").getJSONObject(it).getInt("score") }
                val save = Save(1, seed, history, done = true, marked = false, south = south)
                val initial = live.open(7)
                val first = List(4) { initial.getJSONArray("fallback").getInt(it) }
                assertEquals(MatchFacts(scores, hands, riichi, won, dealtIn, opened, points), replayMatchFacts(save))
                // A valid settlement midway through a match cannot stand in for the last one.
                val prefix = history.takeWhile { it.isNotEmpty() }
                assertTrue(runCatching { replayMatchFacts(save.copy(history = prefix)) }
                    .exceptionOrNull() is IllegalStateException)
                assertEquals(MatchRules().use { it.open(7, listOf(first)) }.toString(), live.advance(first).toString())
                assertTrue(if (south) hands >= 5 else opened > 0)
            }
        }
    }

    @Test
    fun unfinishedInvalidAndCancelledHistoriesProduceNoPartialResults() = runBlocking {
        val save = Save(1, 42, listOf(listOf(0, -1, -1, -1)), done = true, marked = false)
        for (bad in listOf(
            save.copy(done = false), save, save.copy(history = emptyList()),
            save.copy(history = listOf(emptyList())), save.copy(history = listOf(listOf(0))),
            save.copy(history = listOf(listOf(123, -1, -1, -1))),
        )) {
            assertTrue(runCatching { replayMatchFacts(bad) }.exceptionOrNull() is IllegalStateException)
        }
        val stopped = async {
            cancel()
            replayMatchFacts(save)
        }
        assertTrue(runCatching { stopped.await() }.exceptionOrNull() is CancellationException)
    }
}
