package dev.riichi.table

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryStandingTest {
    private val entry = LogEntry(id = 42, created = 0, count = 19, marks = 2, done = false,
        step = 88, wind = 0, kyoku = 2, honba = 0)

    @Test fun seed42RanksPlayersWithoutChangingTheirNamesOnDealerRotation() {
        val game = entry.copy(scores = listOf(23000, 23000, 30000, 24000))
        val expected = listOf(
            LibraryStanding(2, "Miai 对家", 30000, 1),
            LibraryStanding(3, "Miai 上家", 24000, 2),
            LibraryStanding(0, "自家", 23000, 3),
            LibraryStanding(1, "Miai 下家", 23000, 4)
        )
        assertEquals(expected, game.standings())
        assertEquals(expected, game.copy(kyoku = 4, wind = 1, done = true).standings())
    }

    @Test fun tiedSimpleGameUsesOriginalSeatOrderIncludingOnBranches() {
        val game = entry.copy(simple = true, parentId = EXAMPLE_ID, scores = List(4) { 25000 })
        val seats = game.standings()
        assertEquals(listOf(0, 1, 2, 3), seats.map { it.seat })
        assertEquals(listOf(1, 2, 3, 4), seats.map { it.rank })
        assertEquals(listOf("自家", "向听 AI 下家", "向听 AI 对家", "向听 AI 上家"), seats.map { it.name })
    }

    @Test fun zeroAndNegativePointsAreKnownAndNewSnapshotWinsOverSingleScore() {
        val game = entry.copy(score = 25000, scores = listOf(-1000, 0, 0, 101000))
        val seats = game.standings()
        assertEquals(listOf(3, 1, 2, 0), seats.map { it.seat })
        assertEquals(listOf(101000, 0, 0, -1000), seats.map { it.score })
        assertEquals(listOf(1, 2, 3, 4), seats.map { it.rank })
    }

    @Test fun legacyJournalNeverInfersAPlaceOrReplacesMissingPlayersWithZero() {
        val legacy = entry.copy(score = 21900, compatible = false)
        assertEquals(listOf(21900, null, null, null), legacy.standings().map { it.score })
        assertTrue(legacy.standings().all { it.rank == null })
        val partial = entry.copy(scores = listOf(0, null, 25800, 32000)).standings()
        assertEquals(listOf(0, 1, 2, 3), partial.map { it.seat })
        assertEquals(listOf(0, null, 25800, 32000), partial.map { it.score })
        assertTrue(partial.all { it.rank == null })
    }

    @Test fun matchLengthIsIndependentOfCurrentRoundAndMissingWind() {
        assertEquals("四人东 · 东二局", entry.libraryRound())
        assertEquals("四人南 · 东二局", entry.copy(south = true).libraryRound())
        assertEquals("四人南 · 南四局", entry.copy(south = true, wind = 1, kyoku = 4).libraryRound())
        assertEquals("四人东", entry.copy(wind = null, kyoku = null).libraryRound())
    }

    @Test fun oneActionPrefersRecordedPlaybackAndFallsBackToReadOnlyChoices() {
        assertEquals(LibraryRoute.Timeline, entry.libraryRoute())
        assertEquals(LibraryRoute.Timeline, entry.copy(count = 0).libraryRoute())
        assertEquals(LibraryRoute.Decisions, entry.copy(compatible = false).libraryRoute())
        assertEquals(LibraryRoute.Decisions, entry.copy(step = 0).libraryRoute())
        assertEquals(LibraryRoute.Unavailable, entry.copy(compatible = false, count = 0).libraryRoute())
        assertEquals(LibraryRoute.Unavailable, entry.copy(count = 0, step = 0).libraryRoute())
    }
}
