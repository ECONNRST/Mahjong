package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject

internal enum class Call { Chi, Pon, Kan, Reach, Ron, Tsumo }
internal data class SpokenCall(val seat: Int, val kind: Call)

/** The live table passes null while hidden or in review. Restoring it sets a silent baseline. */
internal class BoardAudio(before: JSONObject?, board: JSONObject?) {
    var discard = -1
        private set
    var meld = -1
        private set
    var draw = -1
        private set
    var reach = -1
        private set
    var stick = -1
        private set
    var settled = false
        private set
    var closed = false
        private set
    var added = false
        private set
    var offer = false
        private set
    var declarationTile = false
        private set
    val call: SpokenCall?
    val newHand: Boolean
    val advancing: Boolean

    init {
        val old = before?.publicEvents()
        val now = board?.publicEvents()
        // A completed hand stays on screen until Next. An initial draw belongs to the deal.
        newHand = before != null && board != null && old != null && now != null &&
            !before.isNull("result") && board.isNull("result") &&
            !before.optBoolean("done") && !board.optBoolean("done") &&
            now.length() == 3 && now.optJSONObject(2)?.optString("type") == "tsumo" &&
            old.getJSONObject(1).toString() != now.getJSONObject(1).toString()
        advancing = before != null && board != null && before !== board && before.isNull("result") &&
            old != null && now != null && now.continues(old)
        call = if (advancing) {
            settled = !board.isNull("result")
            val legal = board.optJSONArray("legal")?.optJSONArray(0)
            offer = board.isNull("result") && legal != null && (0 until legal.length()).any {
                when (legal.optJSONObject(it)?.optString("type")) {
                    "chi", "pon", "daiminkan", "hora" -> true
                    else -> false
                }
            }
            readEvents(now, old.length())
        } else null
        if (discard >= 0) {
            // The horizontal declaration discard and payment are different
            // events. A ron on this tile prevents payment but not contact.
            val wasDeclaring = before?.optJSONArray("players")?.optJSONObject(discard)?.optBoolean("stage") == true
            declarationTile = wasDeclaring || reach == discard
        }
    }

    private fun readEvents(events: JSONArray, from: Int): SpokenCall? {
        var spoken: SpokenCall? = null
        for (i in from until events.length()) {
            val event = events.getJSONObject(i)
            val seat = event.opt("actor") as? Int ?: continue
            if (seat !in 0..3) continue
            when (val type = event.optString("type")) {
                "dahai" -> discard = seat
                "tsumo" -> draw = seat
                "chi", "pon", "daiminkan", "kakan", "ankan" -> {
                    meld = seat
                    closed = type == "ankan"
                    added = type == "kakan"
                    spoken = SpokenCall(seat, when (type) {
                        "chi" -> Call.Chi
                        "pon" -> Call.Pon
                        else -> Call.Kan
                    })
                }
                "reach" -> {
                    reach = seat
                    spoken = SpokenCall(seat, Call.Reach)
                }
                // The declaration tile can still be won. Only pay the stick
                // once the engine has actually taken the 1000 points.
                "reach_accepted" -> stick = seat
                "hora" -> {
                    // All winners on the same discard share the first declaration.
                    val target = event.opt("target") as? Int ?: continue
                    if (target in 0..3) return SpokenCall(seat, if (seat == target) Call.Tsumo else Call.Ron)
                }
            }
        }
        return spoken
    }
}

// The JNI boundary always prefixes seat zero's masked stream with these two events.
private fun JSONObject.publicEvents(): JSONArray? {
    val events = optJSONArray("events")?.optJSONArray(0) ?: return null
    val start = events.optJSONObject(0) ?: return null
    if (start.optString("type") != "start_game" || start.optInt("id", 0) != 0) return null
    return events.takeIf { it.optJSONObject(1)?.optString("type") == "start_kyoku" }
}

private fun JSONArray.continues(old: JSONArray): Boolean {
    if (length() <= old.length() || old.getJSONObject(1).toString() != getJSONObject(1).toString()) return false
    // Reject a replaced history even if it has grown. Compare the public moves without
    // serializing the entire log, looking at other seats, or classifying drawn tiles.
    for (i in 2 until old.length()) {
        val a = old.optJSONObject(i) ?: return false
        val b = optJSONObject(i) ?: return false
        val type = a.optString("type")
        if (type != b.optString("type") || a.opt("actor") != b.opt("actor") ||
            a.opt("target") != b.opt("target")) return false
        if (type == "tsumo") continue
        if (a.opt("pai") != b.opt("pai") || a.opt("dora_marker") != b.opt("dora_marker") ||
            a.opt("consumed")?.toString() != b.opt("consumed")?.toString()) return false
    }
    // A single live response may include a declaration, discard, and following draw.
    // Multiple discards or draws indicate a jump, not a cue to play the last one.
    var drops = 0
    var draws = 0
    for (i in old.length() until length()) {
        when (optJSONObject(i)?.optString("type")) {
            null, "start_game", "start_kyoku" -> return false
            "dahai" -> if (++drops > 1) return false
            "tsumo" -> if (++draws > 1) return false
        }
    }
    return true
}
