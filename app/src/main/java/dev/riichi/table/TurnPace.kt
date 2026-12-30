package dev.riichi.table

import org.json.JSONArray

/** Only automatic play waits. Use the visible action, never tile identity
 * or a bot's hidden choices. Fast play keeps its original response times. */
internal fun turnPauseMs(events: JSONArray, fast: Boolean): Long {
    val last = events.length() - 1
    val type = events.optJSONObject(last)?.optString("type")
    if (fast) return when (type) {
        "dahai" -> 114L
        "reach", "chi", "pon", "kakan", "ankan", "daiminkan" -> 258L
        else -> 150L
    }
    return when (type) {
        "dahai" -> 285L
        "reach" -> 705L
        "chi", "pon", "kakan", "ankan", "daiminkan" -> 645L
        "tsumo" -> when (events.optJSONObject(last - 1)?.optString("type")) {
            "start_kyoku" -> 765L
            "dahai", "reach_accepted" -> 605L // 345 ms draw + 260 ms to read it.
            "daiminkan", "ankan", "kakan", "dora" -> 685L
            else -> 535L
        }
        else -> 535L
    }
}
