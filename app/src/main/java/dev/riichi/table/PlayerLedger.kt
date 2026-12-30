package dev.riichi.table

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Ignore
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

// One disposable row per original match. "through" counts committed batches
// up to the last settlement. The two decision markers are zero-based steps.
@Entity(
    tableName = "player_ledger",
    foreignKeys = [ForeignKey(
        entity = GameRow::class, parentColumns = ["id"], childColumns = ["gameId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal data class PlayerLedger(
    @PrimaryKey val gameId: Long,
    val balance0: Int, val balance1: Int, val balance2: Int, val balance3: Int,
    val hands: Int, val riichi: Int, val wins: Int, val dealtIn: Int, val openHands: Int,
    val winPoints: Long,
    val through: Int, val lastDecision: Int, val cursor: Int,
    val hits: Int, val compared: Int, val revision: String,
) {
    @Ignore
    constructor(
        gameId: Long, facts: MatchFacts, through: Int = 0, lastDecision: Int = -1,
        cursor: Int = -1, hits: Int = 0, compared: Int = 0, revision: String = POLICY_REVISION,
    ) : this(
        gameId, facts.scores[0], facts.scores[1], facts.scores[2], facts.scores[3],
        facts.hands, facts.riichi, facts.wins, facts.dealtIn, facts.open, facts.winPoints,
        through, lastDecision, cursor, hits, compared, revision,
    )

    @get:Ignore
    val facts: MatchFacts get() = MatchFacts(
        listOf(balance0, balance1, balance2, balance3), hands, riichi, wins, dealtIn, openHands, winPoints,
    )
}

internal data class CountedGame(@Embedded val game: GameRow, @Embedded val ledger: PlayerLedger?)

internal val Agreement?.readyToCount get() = this != null && this != Agreement.Failed
internal val Agreement?.hit get() = if (this == Agreement.First) 1 else 0
internal val Agreement?.counted get() = if (readyToCount && this != Agreement.Single) 1 else 0

internal fun MatchFacts.fits(game: GameRow, through: Int): Boolean {
    if (through !in 0..game.nextStep || hands !in 0..through || (through == 0) != (hands == 0) ||
        scores.size != 4 || listOf(riichi, wins, dealtIn, open).any { it !in 0..hands } ||
        winPoints < 0L || (wins == 0) != (winPoints == 0L)) return false
    if (game.done && (through != game.nextStep || hands == 0 || scores.sumOf { it.toLong() } != 100_000L))
        return false
    if (through == 0) return scores.all { it == 25_000 }
    // Between hands the persisted scores are the previous settlement. The
    // live header can differ, e.g. when a riichi stick has since been paid.
    return through != game.nextStep ||
        listOf(game.score, game.rightScore, game.acrossScore, game.leftScore)
            .withIndex().all { (index, value) -> value == null || value == scores[index] }
}

private const val ELIGIBLE = "g.id > 0 AND g.assisted = 0 AND g.parentId IS NULL AND g.forkStep IS NULL"
private const val COUNTED = "SELECT g.*, l.* FROM games g LEFT JOIN player_ledger l ON g.id = l.gameId"
private const val CAUGHT_UP = ":ready AND revision = :revision AND cursor = lastDecision"

@Dao
internal interface PlayerLedgerDao {
    // These two reads never open a decision snapshot or the command history.
    @Query("$COUNTED WHERE $ELIGIBLE AND g.done = 1 ORDER BY g.created DESC, g.id DESC")
    fun games(): Flow<List<CountedGame>>

    @Query("$COUNTED WHERE $ELIGIBLE AND g.id = :id")
    suspend fun game(id: Long): CountedGame?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: PlayerLedger): Long

    @Update
    suspend fun update(row: PlayerLedger)

    @Query("DELETE FROM player_ledger WHERE gameId = :id")
    suspend fun forget(id: Long)

    // SQLite evaluates all right-hand sides against the original row. A
    // prediction ready at commit can be recorded without an extra lookup.
    @Query("""
        UPDATE player_ledger SET lastDecision = :step,
            cursor = CASE WHEN $CAUGHT_UP THEN :step ELSE cursor END,
            hits = CASE WHEN $CAUGHT_UP THEN hits + :hit ELSE hits END,
            compared = CASE WHEN $CAUGHT_UP THEN compared + :counted ELSE compared END
        WHERE gameId = :id
    """)
    suspend fun decision(id: Long, step: Int, ready: Boolean, hit: Int, counted: Int, revision: String)

    @Query("SELECT COALESCE(MAX(step), -1) FROM batches WHERE gameId = :id AND selected >= 0")
    suspend fun lastStep(id: Long): Int

    @Query("SELECT COUNT(*) FROM batches WHERE gameId = :id AND selected >= 0")
    suspend fun decisionCount(id: Long): Int

    @Query("""
        SELECT b.* FROM batches b JOIN games g ON g.id = b.gameId
        WHERE $ELIGIBLE AND g.version = :version AND b.gameId = :id
            AND b.step > :after AND b.step < g.nextStep AND b.selected >= 0
        ORDER BY b.step LIMIT 1
    """)
    suspend fun next(id: Long, after: Int, version: String): BatchRow?

    // Compare and advance in one statement. Only the next recorded choice
    // may close a gap, even if an older worker finishes after a newer one.
    // A policy change invalidates comparisons, never the hand totals.
    @Query("""
        UPDATE player_ledger
        SET hits = (CASE WHEN revision = :revision THEN hits ELSE 0 END) + :hit,
            compared = (CASE WHEN revision = :revision THEN compared ELSE 0 END) + :counted,
            cursor = :step, revision = :revision
        WHERE gameId = :id AND (CASE WHEN revision = :revision THEN cursor ELSE -1 END) = :cursor
            AND :step <= lastDecision
            AND :step = (SELECT step FROM batches
                WHERE gameId = :id AND step > :cursor AND selected >= 0 ORDER BY step LIMIT 1)
            AND EXISTS (SELECT 1 FROM games g WHERE $ELIGIBLE AND g.id = :id
                AND g.version = :version AND :step < g.nextStep)
    """)
    suspend fun compare(
        id: Long, cursor: Int, step: Int, hit: Int, counted: Int, revision: String, version: String,
    ): Int
}
