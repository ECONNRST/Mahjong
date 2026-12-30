package dev.riichi.table

import org.json.JSONObject

enum class ReadingMode(val id: String, val label: String, val hint: String) {
    Full("full", "逐项", "役种与档次"),
    Brief("brief", "简报", "满贯起报"),
    Manual("manual", "手动", "在明细点播");

    companion object {
        fun decode(id: Any?) = entries.firstOrNull { it.id == id } ?: Full
    }
}

/** Never read one player's yaku over a different winner's score. A multi-ron
 * still lets the user select and play each hand from its own details page. */
internal fun automaticReading(board: JSONObject, mode: ReadingMode): List<String> {
    if (mode == ReadingMode.Manual) return emptyList()
    val wins = board.optJSONObject("result")?.optJSONArray("wins") ?: return emptyList()
    if (wins.length() == 0) return listOf("流局")
    if (wins.length() != 1) return emptyList()
    val win = wins.optJSONObject(0) ?: return emptyList()
    if (win.optInt("actor", -1) !in 0..3 || win.optInt("target", -1) !in 0..3) return emptyList()
    if (mode == ReadingMode.Full) return readingLabels(board, win)
    val title = winLimit(win.optInt("han"), win.optInt("fu"), win.optBoolean("yakuman")).second
    return if (title.isEmpty()) emptyList() else listOf(limitReading(title))
}

/** Fourfold and rarer limits still get the general yakuman announcement. */
internal fun limitReading(title: String) = when {
    title.endsWith(" 倍役满") && title != "2 倍役满" && title != "3 倍役满" -> "役满"
    else -> title
}

private const val winds = "东南西北"

/** Only the original yaku decide whether a wind is worth one or two han.
 * Derive its pronunciation from the winning seat, independent of the viewer. */
private fun namedWinds(board: JSONObject, win: JSONObject): Map<String, String> {
    val raw = win.optJSONArray("yaku") ?: return emptyMap()
    val names = (0 until raw.length()).map { raw.opt(it) }
    if ("自风牌" !in names && "场风牌" !in names) return emptyMap()
    fun index(value: Any?) = (value as? Int)?.takeIf { it in winds.indices }
    val round = index(board.opt("wind"))
    val dealer = index(board.opt("oya"))
    val winner = index(win.opt("actor"))
    val seat = if (winner != null && dealer != null) (winner - dealer + 4) % 4 else null
    val both = round != null && round == seat && "场风牌" in names && "自风牌" in names
    val role = if (both) "连风牌" else "役牌"
    return buildMap {
        if (round != null) put("场风牌", "$role ${winds[round]}")
        if (seat != null) put("自风牌", "$role ${winds[seat]}")
    }
}

/** A spoken cue may cover two wind rows or several physical bonus tiles.
 * Retain the row identities for the score sheet, separately from the short
 * name understood by the narrator. Empty rows identify the hand limit. */
internal data class ReadingCue(
    val label: String,
    val rows: List<Int> = emptyList(),
    val name: String = label,
    val value: String = ""
)

internal fun readingLabels(board: JSONObject, win: JSONObject): List<String> =
    readingCues(board, win).map { it.label }

internal fun readingCues(board: JSONObject, win: JSONObject): List<ReadingCue> = buildList {
    val lines = scoredYaku(win, board)
    val raw = win.optJSONArray("yaku")
    val windLabels = namedWinds(board, win)
    val names = lines.mapIndexed { index, line ->
        val name = line.substringBefore('　')
        windLabels[name]?.takeIf { raw?.opt(index) == name } ?: name
    }
    val heard = mutableSetOf<String>()
    for ((index, name) in names.withIndex()) {
        val bonus = name.endsWith("宝牌")
        val merged = bonus || name in windLabels.values
        if (merged && !heard.add(name)) continue
        val rows = if (merged) names.indices.filter { names[it] == name } else listOf(index)
        // Never interpret a suffix already present in a raw label as a
        // computed score. Missing or incompatible totals stay unannotated.
        val values = rows.map { row ->
            val line = lines[row]
            line.substringAfter('　', "").takeIf { raw?.opt(row) == line.substringBefore('　') }.orEmpty()
        }
        val maximum = when (name) {
            "宝牌", "里宝牌" -> 9
            "赤宝牌" -> 3
            else -> if (bonus) 1 else 13
        }
        var count = 0
        for (unit in values) {
            val n = unit.removeSuffix("番").toIntOrNull()
            if (n == null || n !in 1..(maximum - count)) {
                count = 0
                break
            }
            count += n
        }
        val label = if (bonus && count > 1) "$name$count" else name
        val value = when {
            count > 0 -> "${count}番"
            !bonus && rows.size == 1 -> values.single()
            else -> ""
        }
        add(ReadingCue(label, rows, name, value))
    }
    val han = win.opt("han") as? Int ?: 0
    val fu = win.opt("fu") as? Int ?: 0
    val yakuman = win.opt("yakuman") == true
    val limit = winLimit(han, fu, yakuman).second
    if (limit.isNotEmpty()) add(ReadingCue(limitReading(limit), name = limit))
}
