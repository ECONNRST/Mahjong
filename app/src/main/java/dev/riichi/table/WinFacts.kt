package dev.riichi.table

import org.json.JSONObject

internal data class WinFacts(
    val seat: Int,
    val selfDraw: Boolean,
    val tile: String?,
    val tier: Int,
    val title: String,
    val detail: String,
)

// Limit the hand itself. Payments can include honba, other winners and the riichi pot.
internal fun winLimit(han: Int, fu: Int, yakuman: Boolean): Pair<Int, String> = when {
    yakuman -> 3 to if (han >= 26) "${han / 13} 倍役满" else "役满"
    han >= 13 -> 3 to "累计役满"
    han >= 11 -> 2 to "三倍满"
    han >= 8 -> 2 to "倍满"
    han >= 6 -> 2 to "跳满"
    han >= 5 || (han in 1..4 && fu.toLong() * (4 shl han) >= 2000) -> 1 to "满贯"
    else -> 0 to ""
}

private val winningTile = Regex("[1-9][mps]|5[mps]r|[ESWNPFC]")

// Keep the caption to one official yaku name. Prefer the hand's shape to
// incidental yaku such as riichi and tsumo, regardless of engine ordering.
private fun featuredYaku(win: JSONObject): String? {
    val yaku = win.optJSONArray("yaku") ?: return null
    return (0 until yaku.length()).mapNotNull { (yaku.opt(it) as? String)?.trim() }
        .filter { it.isNotEmpty() && !it.endsWith("宝牌") }
        .maxByOrNull {
            when (it) {
                "门前清自摸和", "一发" -> 0
                "立直", "双立直" -> 1
                "抢杠", "岭上开花", "海底摸月", "河底捞鱼", "天和", "地和" -> 2
                "役牌 白", "役牌 发", "役牌 中", "自风牌", "场风牌" -> 3
                "断幺九", "平和" -> 4
                "清一色", "混一色", "二杯口", "纯全带幺九" -> 6
                else -> 5
            }
        }
}

// Only the final caption carries the hand total. The opening still features
// a single yaku, and a fallback caption already contains the available totals.
internal fun WinFacts.settledLabel(board: JSONObject): String {
    val wins = board.optJSONObject("result")?.optJSONArray("wins") ?: return detail
    for (i in 0 until wins.length()) {
        val win = wins.optJSONObject(i) ?: continue
        if (win.optInt("actor", -1) != seat || win.optInt("target", -1) !in 0..3) continue
        val han = win.optInt("han")
        val fu = win.optInt("fu")
        if (han <= 0 || fu <= 0 || win.optBoolean("yakuman") || featuredYaku(win) != detail) return detail
        return "$detail · ${han}番${fu}符"
    }
    return detail
}

internal fun winFacts(board: JSONObject): List<WinFacts> {
    val wins = board.optJSONObject("result")?.optJSONArray("wins") ?: return emptyList()
    return (0 until wins.length()).mapNotNull { index ->
        val win = wins.optJSONObject(index) ?: return@mapNotNull null
        val actor = win.optInt("actor", -1)
        val target = win.optInt("target", -1)
        if (actor !in 0..3 || target !in 0..3) return@mapNotNull null

        // Each hora exposes its own winning copy, including a robbed kan or
        // a red five. Never reconstruct it from the river or a concealed hand.
        val tile = (win.opt("pai") as? String)?.takeIf(winningTile::matches)
        val han = win.optInt("han")
        val fu = win.optInt("fu")
        val yakuman = win.optBoolean("yakuman")
        val (tier, title) = winLimit(han, fu, yakuman)
        val detail = featuredYaku(win) ?: when {
            yakuman -> ""
            han > 0 && fu > 0 -> "$han 番 $fu 符"
            han > 0 -> "$han 番"
            else -> ""
        }
        WinFacts(actor, actor == target, tile, tier, title, detail)
    }
}
