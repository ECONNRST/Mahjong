package dev.riichi.table

import org.json.JSONObject

internal data class Efficiency(val action: Int, val shanten: Int, val improvements: Map<String, Int>)

private val faces = List(34) { i ->
    if (i < 27) "${i % 9 + 1}${"mps"[i / 9]}" else "ESWNPFC"[i - 27].toString()
}

private fun face(pai: String) = faces.indexOf(when (pai) {
    "5mr", "5pr", "5sr" -> pai.take(2)
    else -> pai
})

/** Only seat zero's offered discards and already exposed tiles enter the comparison. */
internal fun discardEfficiency(board: JSONObject): List<Efficiency> = efficiencies(board, false, null)

/** One public snapshot or one physical discard. Never score or rank unselected alternatives. */
internal fun currentEfficiency(board: JSONObject, discardSlot: Int? = null): Efficiency? =
    efficiencies(board, discardSlot == null, discardSlot).singleOrNull()

private fun efficiencies(board: JSONObject, current: Boolean, discardSlot: Int?): List<Efficiency> {
    if (board.optBoolean("done") || !board.isNull("result")) return emptyList()
    val hand = board.optJSONArray("hand") ?: return emptyList()
    val drops = mutableListOf<Pair<Int, Int>>()
    if (!current) {
        val legal = board.optJSONArray("legal")?.optJSONArray(0) ?: return emptyList()
        for (action in 0 until legal.length()) {
            val move = legal.optJSONObject(action) ?: continue
            if (move.optString("type") != "dahai" || move.optInt("actor", 0) != 0) continue
            val index = move.optInt("index", -1)
            if (index !in 0 until hand.length() || (discardSlot != null && index != discardSlot)) continue
            val tile = hand.optString(index)
            if (move.optString("pai") != tile) continue
            drops.add(action to face(tile))
        }
        if (drops.isEmpty()) return emptyList()
    }

    val concealed = IntArray(34)
    val fixed = IntArray(34)
    val seen = IntArray(34)
    for (i in 0 until hand.length()) {
        val t = face(hand.optString(i))
        if (t < 0) return emptyList()
        concealed[t]++
        seen[t]++ // The candidate discard will still be visible in the river.
    }
    val dora = board.optJSONArray("dora") ?: return emptyList()
    for (i in 0 until dora.length()) {
        val t = face(dora.optString(i))
        if (t < 0) return emptyList()
        seen[t]++
    }
    val players = board.optJSONArray("players") ?: return emptyList()
    var fixedGroups = 0
    for (seat in 0..3) {
        val player = players.optJSONObject(seat) ?: return emptyList()
        val river = player.optJSONArray("river") ?: return emptyList()
        for (i in 0 until river.length()) {
            val discard = river.optJSONObject(i) ?: return emptyList()
            if (discard.optBoolean("called")) continue
            val t = face(discard.optString("pai"))
            if (t < 0) return emptyList()
            seen[t]++
        }
        // The engine removes called tiles from the river. A meld's tiles
        // already include its called copy and all four copies of a kan.
        val melds = player.optJSONArray("melds") ?: return emptyList()
        if (seat == 0) fixedGroups = melds.length()
        for (i in 0 until melds.length()) {
            val meld = melds.optJSONObject(i) ?: return emptyList()
            val tiles = meld.optJSONArray("tiles") ?: return emptyList()
            val size = when (meld.optString("type")) {
                "chi", "pon" -> 3
                "ankan", "kakan", "daiminkan" -> 4
                else -> return emptyList()
            }
            if (tiles.length() != size) return emptyList()
            for (j in 0 until size) {
                val t = face(tiles.optString(j))
                if (t < 0) return emptyList()
                if (seat == 0) fixed[t]++
                seen[t]++
            }
        }
    }
    val size = hand.length() + 3 * fixedGroups
    if ((size != 14 && (!current || size != 13)) || fixedGroups > 4 || seen.any { it > 4 }) return emptyList()

    val shapes = HandShapes(concealed, fixed, 4 - fixedGroups)
    if (current) {
        // At 14 tiles the minimum distance is defined, but the combined
        // improvement mask would mix several mutually exclusive discards.
        val row = shapes.evaluate(-1, null, seen)
        return listOf(if (size == 13) row else row.copy(improvements = emptyMap()))
    }
    val cache = arrayOfNulls<Efficiency>(34)
    return drops.map { (action, tile) ->
        // Preserve physical slots (including a drawn copy and a red five)
        // while evaluating their identical structural choices only once.
        cache[tile]?.copy(action = action) ?: shapes.evaluate(action, tile, seen).also { cache[tile] = it }
    }
}

private const val UNREACHABLE = 99
private val extraCopies = intArrayOf(0, 2, 3) // Nothing, pair or triplet at this rank.
private val terminalsAndHonors = intArrayOf(0, 8, 9, 17, 18, 26, 27, 28, 29, 30, 31, 32, 33)

// A state keeps its minimum number of missing copies and the union of
// missing faces across all ties. A draw improves iff it fills one such gap.
private class ShapeCosts(size: Int) {
    val missing = IntArray(size) { UNREACHABLE }
    val gaps = LongArray(size)

    fun offer(state: Int, cost: Int, mask: Long) {
        if (cost < missing[state]) {
            missing[state] = cost
            gaps[state] = mask
        } else if (cost == missing[state]) {
            gaps[state] = gaps[state] or mask
        }
    }
}

private class HandShapes(private val hand: IntArray, private val fixed: IntArray, private val groups: Int) {
    // Slot 2*m+p represents m completed/started groups and p chosen pairs (0 or 1).
    private val slots = 2 * (groups + 1)
    private val target = slots - 1
    private val original = Array(4) { suit(it) }

    private fun suit(suit: Int): ShapeCosts {
        // A sequence started earlier still needs a tile now, and possibly
        // another at the next rank. Encode both outstanding counts in base 5.
        var before = ShapeCosts(slots * 25)
        var after = ShapeCosts(slots * 25)
        before.offer(0, 0, 0L)
        val honors = suit == 3
        val ranks = if (honors) 7 else 9
        for (rank in 0 until ranks) {
            val t = 9 * suit + rank
            val cap = 4 - fixed[t] // Never require a fifth copy in our own hand.
            after.missing.fill(UNREACHABLE)
            for (state in before.missing.indices) {
                val cost = before.missing[state]
                if (cost == UNREACHABLE) continue
                val slot = state % slots
                val pending = state / slots
                val now = pending / 5
                val later = pending % 5
                if (now > cap) continue
                val maxRuns = if (honors || rank > 6) 0 else minOf(groups - slot / 2, cap - now)
                for (runs in 0..maxRuns) {
                    val started = slot + 2 * runs
                    val carry = (later + runs) * 5 + runs
                    for (extra in extraCopies.indices) {
                        if (started + extra >= slots) break
                        if (extra == 1 && started % 2 == 1) continue
                        val required = now + runs + extraCopies[extra]
                        if (required > cap) break
                        val gap = maxOf(0, required - hand[t])
                        val bit = if (gap > 0) 1L shl t else 0L
                        after.offer(carry * slots + started + extra, cost + gap, before.gaps[state] or bit)
                    }
                }
            }
            val swap = before
            before = after
            after = swap
        }
        return before // Only slots with no pending sequences participate in the merge.
    }

    private fun specialShapes(best: ShapeCosts) {
        // Seven pairs must be distinct. A quad supplies just one pair.
        val newKinds = maxOf(0, 7 - hand.count { it > 0 })
        var gaps = 0L
        for (t in hand.indices) {
            if (hand[t] == 1 || hand[t] == 0 && newKinds > 0) gaps = gaps or (1L shl t)
        }
        best.offer(target, 7 - hand.count { it >= 2 } + newKinds, gaps)

        val needPair = terminalsAndHonors.none { hand[it] >= 2 }
        var missing = if (needPair) 1 else 0
        gaps = 0L
        for (t in terminalsAndHonors) {
            if (hand[t] == 0) missing++
            if (needPair || hand[t] == 0) gaps = gaps or (1L shl t)
        }
        best.offer(target, missing, gaps)
    }

    fun evaluate(action: Int, tile: Int?, seen: IntArray): Efficiency {
        if (tile != null) hand[tile]--
        var best = ShapeCosts(slots)
        best.offer(0, 0, 0L)
        for (i in original.indices) {
            val part = if (tile != null && tile / 9 == i) suit(i) else original[i]
            val next = ShapeCosts(slots)
            for (a in 0 until slots) {
                if (best.missing[a] == UNREACHABLE) continue
                for (b in 0 until slots - a) {
                    if (a % 2 + b % 2 > 1 || part.missing[b] == UNREACHABLE) continue
                    next.offer(a + b, best.missing[a] + part.missing[b], best.gaps[a] or part.gaps[b])
                }
            }
            best = next
        }
        if (groups == 4) specialShapes(best)
        if (tile != null) hand[tile]++

        val improvements = buildMap {
            for (t in seen.indices) {
                if (seen[t] < 4 && (best.gaps[target] and (1L shl t)) != 0L) put(faces[t], 4 - seen[t])
            }
        }
        return Efficiency(action, best.missing[target] - 1, improvements)
    }
}
