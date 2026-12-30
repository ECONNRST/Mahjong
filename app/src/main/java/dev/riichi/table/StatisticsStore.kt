package dev.riichi.table

import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32

private val GameRow.balances get() = listOf(score, rightScore, acrossScore, leftScore)

// Scores are local to the viewer. Ties follow the original East–North order.
private fun GameRow.place(scores: List<Int?>): Int? {
    if (scores.size != 4 || originSeat !in 0..3) return null
    val own = scores[0] ?: return null
    var sum = 0L
    var rank = 1
    for ((seat, score) in scores.withIndex()) {
        if (score == null) return null
        sum += score
        if (score > own || (score == own && startingSeat(seat, originSeat) < originSeat)) rank++
    }
    return rank.takeIf { sum == 100_000L }
}

internal fun MatchFacts.valid(row: GameRow): Boolean = row.done && fits(row, row.nextStep)

private fun StatisticsMatch.valid(limit: Int) =
    hits in 0..compared && compared in 0..limit && failed in 0..(limit - compared)

private fun PlayerLedger.validCounts(steps: Int): Boolean =
    lastDecision in -1 until steps && cursor in -1..lastDecision &&
        hits in 0..compared && compared in 0..(cursor + 1)

/**
 * The journal supplies eligible, finished originals, newest first. Reading the
 * statistics screen never starts a replay or a policy evaluation. A verified
 * final rank, the hand totals and the policy totals have separate denominators.
 */
internal fun statisticsSnapshot(rows: List<CountedGame>, failed: Set<Long> = emptySet()): MatchStats {
    val places = IntArray(4)
    val recent = ArrayList<StatsPoint>(minOf(rows.size, 50))
    var processed = 0
    var analyzed = 0
    var unavailable = 0
    var hands = 0
    var riichi = 0
    var wins = 0
    var dealtIn = 0
    var open = 0
    var winPoints = 0L
    var hits = 0
    var compared = 0
    var loading = false

    for ((index, entry) in rows.withIndex()) {
        val row = entry.game
        val compatible = row.version == REPLAY_VERSION && row.nextStep > 0
        val ledger = entry.ledger?.takeIf {
            compatible && it.gameId == row.id && it.through == row.nextStep
        }
        val recorded = ledger?.facts
        val facts = recorded?.takeIf { it.valid(row) }

        // Missing or unreadable detail does not disprove a complete header.
        // Two conflicting, balanced final score sheets do leave the rank unknown.
        val rank = when {
            facts != null -> row.place(facts.scores)
            recorded != null && row.place(recorded.scores) != null && recorded.scores != row.balances -> null
            else -> row.place(row.balances)
        }
        if (rank != null) places[rank - 1]++
        if (facts != null) {
            processed++
            hands += facts.hands
            riichi += facts.riichi
            wins += facts.wins
            dealtIn += facts.dealtIn
            open += facts.open
            winPoints += facts.winPoints
        }

        // A cursor is the last analyzed step, not a count. No decisions at
        // all (-1/-1 with zero counts) is complete across policy revisions.
        // A partial prefix never enters the trend or the weighted total.
        val broken = !compatible || row.id in failed ||
            (entry.ledger != null && (facts == null || !entry.ledger.validCounts(row.nextStep)))
        val complete = ledger?.takeIf {
            !broken && it.cursor == it.lastDecision && (it.cursor == -1 || it.revision == POLICY_REVISION)
        }
        when {
            broken -> unavailable++
            complete == null -> loading = true
            else -> {
                analyzed++
                hits += complete.hits
                compared += complete.compared
            }
        }
        if (index < 50) recent.add(StatsPoint(row.id, rank, complete?.hits, complete?.compared))
    }
    recent.reverse()
    return MatchStats(
        games = rows.size, points = recent, places = places.toList(),
        hands = hands, riichi = riichi, wins = wins, dealtIn = dealtIn, open = open,
        winPoints = winPoints, hits = hits, compared = compared,
        processed = processed, analyzed = analyzed, loading = loading, unavailable = unavailable
    )
}

/** Read-only import of the disposable statistics files written by 0.8 and 0.9.
 * A missing or invalid file never changes journal membership. */
internal class StatisticsCache(private val directory: File, policyRevision: String = POLICY_REVISION) {
    data class Saved(val facts: MatchFacts, val match: StatisticsMatch?)
    private val policy = hash("agreement.1:$policyRevision")

    private companion object {
        const val FORMAT = 0x524D5301
        const val SIZE = 4 + 32 + 4 * 4 + 5 * 4 + 8 + 32 + 2 * 4 + 4
        fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        fun checksum(bytes: ByteArray) = CRC32().run { update(bytes, 0, SIZE - 4); value.toInt() }
    }

    // A completed tape is immutable. Reopening it or editing a bookmark
    // must not evict its results. A new database may reuse an old numeric ID.
    private fun identity(row: GameRow) = with(row) {
        hash("$version|$id|$seed|$created|$south|$nextStep")
    }
    private fun file(row: GameRow) = File(directory, "match-${row.id}.bin")

    fun read(row: GameRow): Saved? {
        if (row.originSeat != 0) return null // The legacy cache only knew the initial dealer.
        try {
            val file = file(row)
            if (file.length() != SIZE.toLong()) return null
            val bytes = file.readBytes()
            val data = ByteBuffer.wrap(bytes)
            if (bytes.size != SIZE || data.int != FORMAT || data.getInt(SIZE - 4) != checksum(bytes)) return null
            val key = ByteArray(32)
            data.get(key)
            if (!identity(row).contentEquals(key)) return null
            val facts = MatchFacts(List(4) { data.int }, data.int, data.int, data.int, data.int, data.int, data.long)
            if (!facts.valid(row)) return null
            data.get(key)
            val match = StatisticsMatch(data.int, data.int)
            // Changing the policy invalidates comparisons but not the settlements.
            return Saved(facts, match.takeIf { policy.contentEquals(key) && it.valid(row.nextStep) })
        } catch (_: Exception) {
            return null
        }
    }
}
