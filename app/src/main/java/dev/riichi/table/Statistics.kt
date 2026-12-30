package dev.riichi.table

/** Only complete original games enter the series. Missing observations stay gaps. */
internal data class StatsPoint(
    val gameId: Long,
    val place: Int?,
    val hits: Int? = null,
    val compared: Int? = null
)

/** Recent points run oldest to newest. Totals always span the whole eligible archive. */
internal data class MatchStats(
    val games: Int = 0,
    val points: List<StatsPoint> = emptyList(),
    val places: List<Int> = listOf(0, 0, 0, 0),
    val hands: Int = 0,
    val riichi: Int = 0,
    val wins: Int = 0,
    val dealtIn: Int = 0,
    val open: Int = 0,
    val winPoints: Long = 0L,
    val hits: Int = 0,
    val compared: Int = 0,
    val processed: Int = 0,
    val analyzed: Int = 0,
    val loading: Boolean = true,
    val unavailable: Int = 0,
    val error: String? = null
) {
    val totalRanked get() = places.sum()
}
