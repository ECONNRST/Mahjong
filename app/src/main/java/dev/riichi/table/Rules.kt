package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject

private fun newMatch(seed: Long, history: List<List<Int>>, south: Boolean, originSeat: Int = 0) =
    JSONObject().put("op", "new").put("seed", seed).put("south", south)
        .put("originSeat", originSeat).put("history", JSONArray(history)).toString()

private fun step(batch: List<Int>) =
    JSONObject().put("op", "step").put("choices", JSONArray(batch)).toString()

private fun checkedResponse(raw: String): JSONObject {
    val response = JSONObject(raw)
    check(!response.has("error")) { response.optString("error") }
    return response
}

// The original JNI entry point uses its own reserved table for test clients.
object Rules {
    init { System.loadLibrary("rules") }

    external fun request(json: String): String

    fun open(seed: Long, history: List<List<Int>> = emptyList(), south: Boolean = false) =
        checkedResponse(request(newMatch(seed, history, south)))

    fun advance(batch: List<Int>) = checkedResponse(request(step(batch)))
}

class MatchRules : AutoCloseable {
    private companion object {
        init { System.loadLibrary("rules") }
    }

    private external fun createTable(): Long
    private external fun requestTable(id: Long, json: String): String
    private external fun releaseTable(id: Long)

    private var id = createTable().also { check(it > 0L) { "无法创建对局" } }

    @Synchronized
    private fun run(json: String): JSONObject {
        check(id > 0L) { "对局已关闭" }
        return checkedResponse(requestTable(id, json))
    }

    // On a guest's saved match, both history and subsequent advances start
    // with that guest. Keep the three-argument entry point for Java tools.
    @JvmOverloads
    fun open(seed: Long, history: List<List<Int>> = emptyList(), south: Boolean = false,
             originSeat: Int = 0): JSONObject =
        run(newMatch(seed, history, south, originSeat))

    fun advance(batch: List<Int>): JSONObject = run(step(batch))

    /** Read-only LAN projection. The requested absolute seat is local seat zero. */
    fun viewFor(seat: Int): JSONObject =
        run(JSONObject().put("op", "view").put("seat", seat).toString())

    @Synchronized
    override fun close() {
        if (id > 0L) {
            releaseTable(id)
            id = 0L
        }
    }
}

internal data class WaitPreview(
    val riichi: Boolean,
    val furiten: Boolean,
    val waits: List<WaitScore>,
    val temporaryFuriten: Boolean = false,
    val riichiFuriten: Boolean = false,
)

// A null value means the completed shape has no yaku. A furiten hand still
// shows the theoretical ron value, with the restriction on the whole preview.
internal data class WaitScore(
    val pai: String,
    val unseen: Int,
    val discarded: Boolean,
    val ron: WaitValue?,
    val tsumo: WaitValue?,
)

internal data class WaitValue(
    val han: Int,
    val fu: Int,
    val yakuman: Boolean,
    val points: Int,
    val yaku: List<String>,
)

private object WaitEvaluator {
    init { System.loadLibrary("rules") }
    external fun evaluate(json: String): String
}

private val noWaits = WaitPreview(false, false, emptyList())

/**
 * Snapshot only. A 14-tile position requires a legal physical discard slot.
 * Score ordinary wins, including known dora, before honba and deposits. No
 * guesses about future draws, last-tile wins, ippatsu or hidden indicators.
 */
internal fun scoreWaits(
    board: JSONObject,
    discardSlot: Int? = null,
    declareRiichi: Boolean = false,
): WaitPreview {
    if (board.optBoolean("done") || !board.isNull("result")) return noWaits
    val hand = board.optJSONArray("hand") ?: return noWaits
    val players = board.optJSONArray("players") ?: return noWaits
    if (players.length() != 4) return noWaits
    val me = players.getJSONObject(0)
    val effective = hand.length() + 3 * me.getJSONArray("melds").length()
    val actions = board.optJSONArray("legal")?.optJSONArray(0)
    if (discardSlot != null) {
        if (effective != 14 || discardSlot !in 0 until hand.length() || actions == null) return noWaits
        val legal = (0 until actions.length()).any { i ->
            val action = actions.getJSONObject(i)
            action.optString("type") == "dahai" && action.optInt("index", -1) == discardSlot &&
                action.optInt("actor", 0) == 0 && action.optString("pai") == hand.getString(discardSlot)
        }
        if (!legal) return noWaits
    } else if (effective != 13) return noWaits
    if (declareRiichi && !me.optBoolean("riichi") && !me.optBoolean("stage")) {
        val choices = board.optJSONArray("reachDiscards") ?: return noWaits
        if (discardSlot == null || (0 until choices.length()).none { choices.getInt(it) == discardSlot }) {
            return noWaits
        }
    }

    // Never serialize opponent observations, even if given a raw MatchRules
    // snapshot. The scorer has no handle to a game and takes no game lock.
    val visible = JSONArray()
    for (seat in 0..3) {
        val keys = if (seat == 0) {
            arrayOf("river", "melds", "riichi", "stage", "temporaryFuriten", "riichiFuriten", "doubleRiichi")
        } else arrayOf("river", "melds")
        visible.put(JSONObject(players.getJSONObject(seat), keys))
    }
    val request = JSONObject(board, arrayOf("wind", "oya", "dora", "hand"))
        .put("players", visible)
        .put("slot", discardSlot)
        .put("declareRiichi", declareRiichi)
    val events = board.optJSONArray("events")?.optJSONArray(0)
    if (events != null && events.length() > 0) {
        val last = events.getJSONObject(events.length() - 1)
        // During the kokushi response window the ankan is announced but
        // hasn't been moved into the opponent's melds yet.
        if (last.optString("type") == "ankan" && last.optInt("actor", -1) in 1..3) {
            request.put("pendingAnkan", last.optJSONArray("consumed"))
        }
        val needsPast = discardSlot == null || me.optBoolean("riichi")
        if (needsPast && (!me.has("temporaryFuriten") || !me.has("riichiFuriten") || !me.has("doubleRiichi"))) {
            // Older decision snapshots have only the masked public log.
            val canRon = actions != null && (0 until actions.length()).any {
                actions.getJSONObject(it).optString("type") == "hora"
            }
            val history = JSONArray()
            for (i in 0 until events.length()) {
                val event = events.getJSONObject(i)
                if (i == events.length() - 1 && canRon) break
                when (event.optString("type")) {
                    "dahai", "kakan", "ankan", "daiminkan", "chi", "pon", "reach" ->
                        history.put(JSONObject(event, arrayOf("type", "actor", "pai")))
                }
            }
            request.put("history", history)
        }
    }

    val result = checkedResponse(WaitEvaluator.evaluate(request.toString()))
    val rows = result.getJSONArray("waits")
    return WaitPreview(
        riichi = result.getBoolean("riichi"),
        furiten = result.getBoolean("furiten"),
        waits = List(rows.length()) { i ->
            val row = rows.getJSONObject(i)
            WaitScore(
                row.getString("pai"), row.getInt("unseen"), row.getBoolean("discarded"),
                row.optJSONObject("ron")?.waitValue(), row.optJSONObject("tsumo")?.waitValue(),
            )
        },
        temporaryFuriten = result.getBoolean("temporaryFuriten"),
        riichiFuriten = result.getBoolean("riichiFuriten"),
    )
}

private fun JSONObject.waitValue(): WaitValue {
    val names = getJSONArray("yaku")
    return WaitValue(
        getInt("han"), getInt("fu"), getBoolean("yakuman"), getInt("points"),
        List(names.length()) { names.getString(it) },
    )
}
