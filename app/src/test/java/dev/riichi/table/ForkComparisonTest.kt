package dev.riichi.table

import org.junit.Assert.assertEquals
import org.junit.Test

class ForkComparisonTest {
    private val east = Efficiency(1, 1, mapOf("E" to 2, "P" to 1))
    private val south = Efficiency(2, 1, mapOf("S" to 2, "P" to 1))
    private val wider = Efficiency(3, 1, mapOf("S" to 2, "P" to 1, "1m" to 4))
    private val ready = Efficiency(4, 0, mapOf("N" to 1))

    @Test fun onlyCompareTotalsAtTheSameDistance() {
        assertEquals("原局 1 向听 · 分支 听牌", forkSummary(false, wider, ready))
        assertEquals("原局 1 向听 · 分支 3 向听", forkSummary(false, east, wider.copy(shanten = 3)))
        assertEquals("同为 1 向听 · 分支多 4 枚进张", forkSummary(false, east, wider))
        assertEquals("同为 1 向听 · 分支少 4 枚进张", forkSummary(false, wider, east))
        assertEquals("同为 1 向听 · 进张枚数相同，牌种不同", forkSummary(false, east, south))
        assertEquals("均已听牌 · 进张相同", forkSummary(false, ready, ready.copy(action = 7)))
    }

    @Test fun onlyTheKindsUniqueToOneSideAreShownWithTheirOriginalCounts() {
        assertEquals(mapOf("E" to 2), east.exclusive(wider))
        assertEquals(mapOf("S" to 2, "1m" to 4), wider.exclusive(east))
        assertEquals(emptyMap<String, Int>(), south.exclusive(wider))
    }

    @Test fun noTileMetricsAreInventedForCallsOrPasses() {
        assertEquals("选择相同", forkSummary(true, null, null))
        assertEquals("选择不同", forkSummary(false, null, null))
        assertEquals("选择不同", forkSummary(false, east, null))
    }
}
