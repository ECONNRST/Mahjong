package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject

// These names are the public strings emitted by native/rules settlement().
private fun regularHan(name: String, open: Boolean?): Int? = when (name) {
    "门前清自摸和", "立直", "一发", "一杯口", "平和" -> if (open == true) null else 1
    "抢杠", "岭上开花", "海底摸月", "河底捞鱼", "役牌 白", "役牌 发", "役牌 中",
    "自风牌", "场风牌", "断幺九" -> 1
    "双立直", "七对子" -> if (open == true) null else 2
    "三色同刻", "三杠子", "对对和", "三暗刻", "小三元", "混老头" -> 2
    "二杯口" -> if (open == true) null else 3
    "混全带幺九", "一气通贯", "三色同顺" -> open?.let { if (it) 1 else 2 }
    "纯全带幺九", "混一色" -> open?.let { if (it) 2 else 3 }
    "清一色" -> open?.let { if (it) 5 else 6 }
    else -> null
}

private fun yakumanHan(name: String): Int? = when (name) {
    "天和", "地和", "大三元", "四暗刻", "字一色", "绿一色", "清老头", "国士无双",
    "小四喜", "四杠子", "九莲宝灯" -> 13
    "纯正九莲宝灯", "四暗刻单骑", "国士无双十三面", "大四喜" -> 26
    else -> null
}

private val doraAfter = buildMap<String, String> {
    for (suit in "mps") for (rank in 1..9) put("$rank$suit", "${rank % 9 + 1}$suit")
    for (cycle in listOf("ESWN", "PFC")) cycle.forEachIndexed { i, tile ->
        put(tile.toString(), cycle[(i + 1) % cycle.length].toString())
    }
}

private fun plainTile(tile: String) = when (tile) {
    "5mr", "5pr", "5sr" -> tile.take(2)
    else -> tile
}

private fun JSONArray.strings(): List<String>? {
    return (0 until length()).map { opt(it) as? String ?: return null }
}

// The concealed hand excludes the winning copy. A kan occupies three hand
// slots but contributes all four tiles, including a called or added red five.
private fun winningCopies(win: JSONObject, melds: JSONArray): List<String>? {
    val tiles = win.optJSONArray("hand")?.strings()?.toMutableList() ?: return null
    if (tiles.size + 3 * melds.length() != 13) return null
    tiles.add(win.opt("pai") as? String ?: return null)
    for (i in 0 until melds.length()) {
        val meld = melds.optJSONObject(i) ?: return null
        val size = when (meld.optString("type")) {
            "chi", "pon" -> 3
            "ankan", "kakan", "daiminkan" -> 4
            else -> return null
        }
        val group = meld.optJSONArray("tiles")?.strings() ?: return null
        if (group.size != size) return null
        tiles.addAll(group)
    }
    val counts = tiles.groupingBy(::plainTile).eachCount()
    if (counts.any { (kind, n) -> kind !in doraAfter || n > 4 }) return null
    val reds = tiles.filter { it.endsWith('r') }
    if (reds.size != reds.distinct().size) return null
    return tiles
}

private fun indicatorHan(markers: JSONArray?, tiles: List<String>): Int? {
    val indicators = markers?.strings() ?: return null
    if (indicators.size !in 1..5) return null
    // Repeated indicators each count the same copies again.
    return indicators.sumOf { marker ->
        val dora = doraAfter[plainTile(marker)] ?: return null
        tiles.count { plainTile(it) == dora }
    }
}

/** Retain the engine's order. Only attach values when every line reconciles with its total. */
internal fun scoredYaku(win: JSONObject, board: JSONObject): List<String> {
    val raw = win.optJSONArray("yaku") ?: return emptyList()
    val names = (0 until raw.length()).mapNotNull { raw.opt(it) as? String }.filter { it.isNotBlank() }
    if (names.isEmpty() || names.size != raw.length()) return names
    val roles = names.filterNot { it.endsWith("宝牌") }
    if (roles.isEmpty() || roles.size != roles.distinct().size) return names
    val total = win.opt("han") as? Int ?: return names
    val yakuman = win.optBoolean("yakuman")
    val seat = win.opt("actor") as? Int
    val melds = seat?.takeIf { it in 0..3 }?.let {
        board.optJSONArray("players")?.optJSONObject(it)?.optJSONArray("melds")
    }
    val open = melds?.let {
        var called = false
        for (i in 0 until it.length()) {
            when (it.optJSONObject(i)?.optString("type")) {
                "ankan" -> Unit
                "chi", "pon", "daiminkan", "kakan" -> called = true
                else -> return names
            }
        }
        called
    }
    val copies = if (!yakuman && roles.size < names.size) {
        winningCopies(win, melds ?: return names) ?: return names
    } else emptyList()
    val values = names.map { name ->
        when {
            yakuman -> yakumanHan(name) ?: return names
            name.endsWith("宝牌") -> {
                val hits = when (name) {
                    "宝牌" -> indicatorHan(board.optJSONArray("dora"), copies)
                    "里宝牌" -> if (open == true) null else indicatorHan(win.optJSONArray("ura"), copies)
                    "赤宝牌" -> copies.count { it.endsWith('r') }
                    else -> null
                } ?: return names
                if (hits == 0) return names
                // A single label can represent all hits. For repeated labels
                // only one line per physical hit gives an unambiguous split.
                when (names.count { it == name }) {
                    1 -> hits
                    hits -> 1
                    else -> return names
                }
            }
            else -> regularHan(name, open) ?: return names
        }
    }
    if (values.sum() != total) return names
    return names.mapIndexed { i, name ->
        val label = if (!yakuman) "${values[i]}番" else if (values[i] == 26) "2倍役满" else "役满"
        "$name　$label"
    }
}
