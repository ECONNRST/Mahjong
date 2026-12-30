package dev.riichi.table

import org.json.JSONObject

internal data class MusicHand(
    val theme: String,
    val hot: String,
    val entryFrame: Int,
    val key: String,
    val settled: Boolean,
    val finished: Boolean,
    val accepted: Boolean,
    val roundKey: String,
)

/** Keep the written entrance on the first visit. If this arrangement already
 * sounded at this table, let the other ensemble answer on the return. The
 * winning discard still cancels the bet, and simply viewing a hand never counts. */
internal class HandArrangement {
    private var game: String? = null
    private var key: String? = null
    private var variant = ""
    private val heard = mutableSetOf<String>()

    fun select(hand: MusicHand?): MusicHand? {
        if (hand == null) return null
        if (key != hand.key) {
            key = hand.key
            val table = hand.key.substringBefore(':')
            if (game != table) {
                heard.clear()
                game = table
            }
            val other = if (hand.hot == "attack") "riichi" else "attack"
            variant = if ("${hand.theme}-${hand.hot}" in heard && "${hand.theme}-$other" !in heard)
                other else hand.hot
        }
        if (hand.accepted && !hand.settled) heard.add("${hand.theme}-$variant")
        return if (hand.hot == variant) hand else hand.copy(hot = variant)
    }
}

// Exact 48 kHz bar lengths and loop sizes from docs/bgm-data/flow/game-album.json.
private enum class TableScore(val id: String, val barFrames: Int, val bars: Int) {
    Rain("rain", 72_000, 56),
    Grove("grove", 120_000, 32),
    Moon("moon", 115_200, 32),
    Tide("tide", 96_000, 40),
    Spark("spark", 80_000, 48),
}

private class TableCue(val score: TableScore, bar: Int = 1, val hot: String = "riichi") {
    val entryFrame = (bar - 1) * score.barFrames
}

private val shortEast = listOf(
    TableCue(TableScore.Rain), TableCue(TableScore.Grove), TableCue(TableScore.Moon),
    TableCue(TableScore.Spark, bar = 5, hot = "attack"),
)
private val longEast = shortEast.take(3) + TableCue(TableScore.Tide)
private val longSouth = listOf(
    TableCue(TableScore.Grove, bar = 9), TableCue(TableScore.Rain, bar = 17),
    TableCue(TableScore.Tide, bar = 17, hot = "attack"), TableCue(TableScore.Spark, bar = 17, hot = "attack"),
)
private val extension = listOf(
    TableCue(TableScore.Tide), TableCue(TableScore.Grove), TableCue(TableScore.Moon),
    TableCue(TableScore.Spark, hot = "attack"),
)

/** Live public state only. A fork gets its own id and inherits its actual riichi payments. */
internal fun musicHand(ui: PlayState): MusicHand? {
    if (ui.viewing || ui.library != null) return null
    val board = ui.board ?: return null
    val south = board.optBoolean("south")
    val wind = board.optInt("wind", -1)
    val cues = when {
        wind == 0 -> if (south) longEast else shortEast
        wind == 1 -> if (south) longSouth else extension
        wind == 2 && south -> extension
        else -> return null
    }
    // A continuation can use an absolute kyoku number, as in RoundTitle.
    val number = board.optInt("kyoku")
    if (number !in 1..4 && number !in (wind * 4 + 1)..(wind * 4 + 4)) return null
    val kyoku = (number - 1) % 4 + 1
    val cue = cues[kyoku - 1]
    val roundKey = "$wind:$kyoku"
    return MusicHand(
        theme = cue.score.id, hot = cue.hot, entryFrame = cue.entryFrame,
        key = "${ui.id}:$roundKey:${board.optInt("honba")}",
        settled = board.settled(), finished = board.optBoolean("done"),
        accepted = board.hasAcceptedRiichi(), roundKey = roundKey,
    )
}

// The declaration discard can still be won. Sticks may be carried from a draw.
private fun JSONObject.hasAcceptedRiichi(): Boolean {
    val events = optJSONArray("events")?.optJSONArray(0) ?: return false
    for (i in events.length() - 1 downTo 0) {
        val event = events.optJSONObject(i) ?: continue
        when (event.optString("type")) {
            "reach_accepted" -> if (event.optInt("actor", -1) in 0..3) return true
            "start_kyoku", "start_game" -> return false
        }
    }
    return false
}

/** Start a repeat at the next eight-bar phrase, wrapping to the first after the final phrase. */
internal fun nextMusicPhrase(theme: String, frame: Int): Int {
    if (frame < 0) return 0
    val score = TableScore.entries.firstOrNull { it.id == theme } ?: return 0
    val phraseFrames = score.barFrames * 8
    return (frame / phraseFrames + 1) % (score.bars / 8) * phraseFrames
}
