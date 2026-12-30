package dev.riichi.table

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StatisticsStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val directory get() = File(temporary.root, "stats")
    private val scores = listOf(
        listOf(25000, 25000, 25000, 25000),
        listOf(25000, 30000, 25000, 20000),
        listOf(20000, 30000, 30000, 20000),
        listOf(-1000, 33000, 34000, 34000)
    )

    private fun game(id: Long): GameRow {
        val points = scores[(id % 4).toInt()]
        return GameRow(id = id, seed = 400L + id, created = 1000L + id, done = true, nextStep = 100,
            score = points[0], rightScore = points[1], acrossScore = points[2], leftScore = points[3])
    }

    private fun facts(row: GameRow) = MatchFacts(scores[(row.id % 4).toInt()],
        if (row.id % 2 == 0L) 8 else 4, 2, 1, 0, 1, 3900L)

    private fun ledger(row: GameRow, hits: Int = 3, compared: Int = 7) =
        PlayerLedger(row.id, facts(row), through = row.nextStep, lastDecision = 90, cursor = 90,
            hits = hits, compared = compared)

    @Test fun trendsUseTheNewestFiftyAndTotalsWeightEveryEligibleGame() {
        val rows = (52L downTo 1L).map { id ->
            val row = game(id)
            CountedGame(row, if (id % 2 == 0L) ledger(row, 0, 1) else ledger(row, 9, 10))
        }
        val result = statisticsSnapshot(rows)
        assertFalse(result.loading)
        assertEquals(52, result.games)
        assertEquals(52, result.processed)
        assertEquals(52, result.analyzed)
        assertEquals(0, result.unavailable)
        assertEquals((3L..52L).toList(), result.points.map { it.gameId })
        assertEquals(StatsPoint(3, 4, 9, 10), result.points.first())
        assertEquals(StatsPoint(52, 1, 0, 1), result.points.last())
        assertEquals(List(4) { 13 }, result.places)
        assertEquals(312, result.hands)
        assertEquals(104, result.riichi)
        assertEquals(52, result.open)
        assertEquals(52, result.wins)
        assertEquals(202800L, result.winPoints)
        assertEquals(234, result.hits)
        assertEquals(286, result.compared)
        assertEquals(result, statisticsSnapshot(rows))
    }

    @Test fun rotatedGuestScoresBreakTiesByTheOriginalSeatEvenBeforeAnalysis() {
        for (origin in 0..3) {
            val row = game(4).copy(originSeat = origin) // four equal scores
            for (detail in listOf(null, ledger(row))) {
                val result = statisticsSnapshot(listOf(CountedGame(row, detail)))
                assertEquals(origin + 1, result.points.single().place)
                assertEquals(1, result.places[origin])
            }
        }
        // The tied player across from original South is North, but the
        // same relative seat for original West is East and wins that tie.
        for (origin in listOf(1, 2)) {
            val row = game(1).copy(originSeat = origin)
            val result = statisticsSnapshot(listOf(CountedGame(row, ledger(row))))
            assertEquals(origin + 1, result.points.single().place)
        }
    }

    @Test fun pendingAndStalePolicyAnswersNeverContributePartialRates() {
        val newest = game(3)
        val middle = game(2)
        val oldest = game(1)
        val pending = listOf(
            CountedGame(newest, ledger(newest).copy(cursor = 40)),
            CountedGame(middle, ledger(middle).copy(revision = "old")),
            CountedGame(oldest, ledger(oldest, 1, 2))
        )
        val first = statisticsSnapshot(pending)
        assertTrue(first.loading)
        assertEquals(0, first.unavailable)
        assertEquals(3, first.processed)
        assertEquals(16, first.hands)
        assertEquals(1, first.analyzed)
        assertEquals(1, first.hits)
        assertEquals(2, first.compared)
        assertEquals(listOf(StatsPoint(1, 2, 1, 2), StatsPoint(2, 3), StatsPoint(3, 4)), first.points)

        val partlyFailed = statisticsSnapshot(pending, setOf(3L))
        assertTrue(partlyFailed.loading)
        assertEquals(1, partlyFailed.unavailable)
        val failed = statisticsSnapshot(pending, setOf(2L, 3L, 99L))
        assertEquals(first.copy(loading = false, unavailable = 2), failed)

        val ready = statisticsSnapshot(pending.map { CountedGame(it.game, ledger(it.game)) })
        assertFalse(ready.loading)
        assertEquals(3, ready.analyzed)
        assertEquals(9, ready.hits)
        assertEquals(21, ready.compared)
        assertEquals(first, statisticsSnapshot(pending))
    }

    @Test fun onlyVerifiedEmptyComparisonsAreZero() {
        val row = game(1)
        val empty = PlayerLedger(row.id, facts(row), through = row.nextStep)
        val verified = statisticsSnapshot(listOf(CountedGame(row, empty)))
        assertEquals(listOf(StatsPoint(1, 2, 0, 0)), verified.points)
        assertFalse(verified.loading)
        assertEquals(1, verified.analyzed)
        assertEquals(verified, statisticsSnapshot(listOf(CountedGame(row, empty.copy(revision = "old")))))
        assertEquals(verified, statisticsSnapshot(listOf(CountedGame(row, ledger(row, 0, 0)))))
        val stale = ledger(row, 0, 0).copy(revision = "old")
        assertTrue(statisticsSnapshot(listOf(CountedGame(row, stale))).loading)
        val corrupt = empty.copy(compared = 1, revision = "old")
        assertEquals(1, statisticsSnapshot(listOf(CountedGame(row, corrupt))).unavailable)
        val pending = statisticsSnapshot(listOf(CountedGame(row, empty.copy(lastDecision = 0))))
        assertTrue(pending.loading)
        assertEquals(0, pending.analyzed)
        assertNull(pending.points.single().compared)
    }

    @Test fun rankCanPrecedeSettlementsAndAnIncompatibleGameStaysInTheSeries() {
        val old = game(5).copy(version = "old")
        val unknown = game(4).copy(leftScore = null)
        val incomplete = game(3).copy(rightScore = null)
        val missing = game(2)
        val conflict = game(1).copy(score = 25000, rightScore = 25000, acrossScore = 25000, leftScore = 25000)
        val rows = listOf(
            CountedGame(old, ledger(old)), CountedGame(unknown, null),
            CountedGame(incomplete, ledger(incomplete)), CountedGame(missing, null),
            CountedGame(conflict, ledger(conflict))
        )
        val result = statisticsSnapshot(rows)
        assertTrue(result.loading)
        assertEquals(5, result.games)
        assertEquals(3, result.totalRanked)
        assertEquals(1, result.processed)
        assertEquals(1, result.analyzed)
        assertEquals(2, result.unavailable)
        assertEquals(4, result.hands)
        assertEquals(listOf(StatsPoint(1, null), StatsPoint(2, 3), StatsPoint(3, 4, 3, 7),
            StatsPoint(4, null), StatsPoint(5, 2)), result.points)
        assertEquals(result.copy(loading = false, unavailable = 4),
            statisticsSnapshot(rows, setOf(1L, 2L, 4L, 5L)))
    }

    @Test fun wrongStepOrDamagedSettlementsCannotSupplyFactsOrPolicy() {
        val row = game(2)
        val valid = ledger(row)
        val invalid = listOf(
            valid.copy(gameId = 8),
            valid.copy(through = row.nextStep - 1),
            valid.copy(through = row.nextStep + 1),
            valid.copy(balance3 = 0),
            valid.copy(hands = row.nextStep + 1),
            valid.copy(riichi = -1),
            valid.copy(wins = 0),
            valid.copy(dealtIn = valid.hands + 1),
            valid.copy(openHands = -1),
            valid.copy(winPoints = 0L)
        )
        val expected = MatchStats(games = 1, points = listOf(StatsPoint(2, 3)),
            places = listOf(0, 0, 1, 0), unavailable = 1, loading = false)
        for (broken in invalid) {
            assertEquals(expected, statisticsSnapshot(listOf(CountedGame(row, broken))))
        }
        assertEquals(expected, statisticsSnapshot(listOf(CountedGame(row.copy(nextStep = 0), null))))
        assertFalse(facts(row).copy(scores = listOf(100000)).valid(row))
        assertFalse(facts(row).copy(scores = listOf(25000, 25000, 25000, 24000)).valid(row))
        assertTrue(facts(row).copy(wins = 0, winPoints = 0).valid(row))
    }

    @Test fun damagedPolicyKeepsItsValidSettlementAndIsUnavailableOnlyOnce() {
        val row = game(2)
        val base = ledger(row)
        for (broken in listOf(base.copy(hits = -1), base.copy(hits = 8),
            base.copy(cursor = -2), base.copy(cursor = 91), base.copy(cursor = 3),
            base.copy(lastDecision = row.nextStep), base.copy(lastDecision = -2))) {
            val rows = listOf(CountedGame(row, broken))
            val result = statisticsSnapshot(rows)
            assertEquals(1, result.processed)
            assertEquals(8, result.hands)
            assertEquals(1, result.unavailable)
            assertEquals(0, result.analyzed)
            assertEquals(0, result.compared)
            assertFalse(result.loading)
            assertEquals(StatsPoint(2, 3), result.points.single())
            assertEquals(result, statisticsSnapshot(rows, setOf(row.id)))
        }
    }

    // Write the old big-endian format independently of the import reader.
    private fun fixture(
        row: GameRow, detail: MatchFacts = facts(row), match: StatisticsMatch? = StatisticsMatch(1, 2)
    ): File {
        fun digest(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeInt(0x524D5301)
            out.write(digest(listOf(row.version, row.id, row.seed, row.created, row.south, row.nextStep)
                .joinToString("|")))
            detail.scores.forEach(out::writeInt)
            out.writeInt(detail.hands)
            out.writeInt(detail.riichi)
            out.writeInt(detail.wins)
            out.writeInt(detail.dealtIn)
            out.writeInt(detail.open)
            out.writeLong(detail.winPoints)
            out.write(digest("agreement.1:$POLICY_REVISION"))
            out.writeInt(match?.hits ?: -1)
            out.writeInt(match?.compared ?: -1)
            out.writeInt(CRC32().apply { update(buffer.toByteArray()) }.value.toInt())
        }
        directory.mkdirs()
        return File(directory, "match-${row.id}.bin").apply { writeBytes(buffer.toByteArray()) }
    }

    @Test fun legacyImportIsReadOnlyAndNeverReusesAnotherGameOrModel() {
        val row = game(3)
        val cache = StatisticsCache(directory)
        assertNull(cache.read(row))
        val file = fixture(row)
        val original = file.readBytes()
        val saved = StatisticsCache.Saved(facts(row), StatisticsMatch(1, 2))
        repeat(2) { assertEquals(saved, cache.read(row)) }
        assertEquals(saved, cache.read(row.copy(resumeOrder = 107, pendingMark = true)))
        assertEquals(saved.copy(match = null), StatisticsCache(directory, "new policy").read(row))
        assertEquals(saved, cache.read(row))
        assertEquals(MatchStats(loading = false), statisticsSnapshot(emptyList(), setOf(row.id)))
        assertArrayEquals(original, file.readBytes())
        assertEquals(listOf(file), directory.listFiles()!!.toList())
        for (other in listOf(row.copy(seed = 83L), row.copy(created = 10000L), row.copy(south = true),
            row.copy(nextStep = 99), row.copy(originSeat = 1), row.copy(version = "other"), row.copy(score = 0))) {
            assertNull(cache.read(other))
        }
        val damaged = original.copyOf()
        damaged[50] = (damaged[50].toInt() xor 1).toByte()
        file.writeBytes(damaged)
        assertNull(cache.read(row))
        file.writeBytes(original.copyOf(10))
        assertNull(cache.read(row))
    }

    @Test fun legacyImportSeparatesUnknownPolicyFromVerifiedZeroAndChecksFacts() {
        val row = game(4)
        val cache = StatisticsCache(directory)
        val onlyFacts = StatisticsCache.Saved(facts(row), null)
        for (invalid in listOf(null, StatisticsMatch(2, 1), StatisticsMatch(3, 101))) {
            fixture(row, match = invalid)
            assertEquals(onlyFacts, cache.read(row))
        }
        fixture(row, match = StatisticsMatch(0, 0))
        assertEquals(StatisticsMatch(0, 0), cache.read(row)?.match)
        fixture(row, facts(row).copy(wins = 0))
        assertNull(cache.read(row))
    }
}
