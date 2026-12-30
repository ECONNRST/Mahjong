package dev.riichi.table

import android.content.Context
import android.database.SQLException
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal const val REPLAY_VERSION = "0.4.12+0.10.4.v1"
internal const val EXAMPLE_ID = -42L
private const val EXAMPLE_SEED = 42L
private const val BACKFILL_MATCHES = 4
private const val BACKFILL_STEPS = 3000

internal fun recordLabel(id: Long): String = if (id < 0) "示例" else "#$id"

data class Save(
    val id: Long,
    val seed: Long,
    val history: List<List<Int>>,
    val done: Boolean,
    val marked: Boolean,
    val parentId: Long? = null,
    val forkStep: Int? = null,
    val south: Boolean = false,
    val simple: Boolean = false,
    val assisted: Boolean = false,
    // Commands, scores and decisions are local (self at zero). Only the seed
    // and the original seating order need the absolute player number.
    val originSeat: Int = 0,
    val humanSeats: Int = 0,
)

data class Decision(val step: Int, val board: JSONObject, val selected: Int, val marked: Boolean)

data class ForkComparison(
    val parentId: Long,
    val childId: Long,
    val original: Decision,
    val branch: Decision,
    val parentIsBranch: Boolean,
)

data class LogEntry(
    val id: Long,
    val created: Long,
    val count: Int,
    val marks: Int,
    val done: Boolean,
    val parentId: Long? = null,
    val forkStep: Int? = null,
    val step: Int = 0,
    val wind: Int? = null,
    val kyoku: Int? = null,
    val honba: Int? = null,
    val score: Int? = null,
    val compatible: Boolean = true,
    val south: Boolean = false,
    val simple: Boolean = false,
    // Relative seats, independent of dealer and rank. A missing score is not zero.
    val scores: List<Int?> = listOf(score, null, null, null),
    internal val scoresPending: Boolean = false,
    val originSeat: Int = 0,
    val humanSeats: Int = 0,
)

@Entity(tableName = "games")
internal data class GameRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val seed: Long,
    val created: Long = System.currentTimeMillis(),
    val version: String = REPLAY_VERSION,
    val nextStep: Int = 0,
    val done: Boolean = false,
    val pendingMark: Boolean = false,
    val parentId: Long? = null,
    val forkStep: Int? = null,
    val wind: Int? = null,
    val kyoku: Int? = null,
    val honba: Int? = null,
    val score: Int? = null,
    @ColumnInfo(defaultValue = "0") val resumeOrder: Long = 0,
    @ColumnInfo(defaultValue = "0") val explicitPaused: Boolean = false,
    val rightScore: Int? = null,
    val acrossScore: Int? = null,
    val leftScore: Int? = null,
    @ColumnInfo(defaultValue = "0") val scoresPending: Boolean = false,
    @ColumnInfo(defaultValue = "0") val south: Boolean = false,
    @ColumnInfo(defaultValue = "0") val simple: Boolean = false,
    @ColumnInfo(defaultValue = "0") val assisted: Boolean = false,
    @ColumnInfo(defaultValue = "0") val originSeat: Int = 0,
    @ColumnInfo(defaultValue = "0") val humanSeats: Int = 0,
)

private fun JSONObject.seatScore(seat: Int) = getJSONArray("players").getJSONObject(seat).getInt("score")

private fun GameRow.at(board: JSONObject) = copy(
    wind = board.getInt("wind"), kyoku = board.getInt("kyoku"), honba = board.getInt("honba"),
    score = board.seatScore(0), rightScore = board.seatScore(1),
    acrossScore = board.seatScore(2), leftScore = board.seatScore(3),
)

internal data class ArchiveRow(@Embedded val game: GameRow, val count: Int, val marks: Int) {
    fun entry(row: GameRow = game) = with(row) {
        LogEntry(id, created, count, marks, done, parentId, forkStep, nextStep, wind, kyoku, honba,
            score, version == REPLAY_VERSION, south, simple, listOf(score, rightScore, acrossScore, leftScore),
            scoresPending && version == REPLAY_VERSION, originSeat, humanSeats)
    }
}

@Entity(
    tableName = "batches",
    primaryKeys = ["gameId", "step"],
    foreignKeys = [
        ForeignKey(entity = GameRow::class, parentColumns = ["id"], childColumns = ["gameId"]),
    ],
)
internal data class BatchRow(
    val gameId: Long,
    val step: Int,
    val choices: String,
    val board: String?,
    val selected: Int,
    val marked: Boolean,
)

// Cold start needs only commands, not a copy of every decision's MJAI stream.
internal data class HistoryRow(
    val step: Int, val choices: String, val selected: Int, val hasBoard: Boolean, val marked: Boolean,
)

private fun validBatch(choices: List<Int>, selected: Int): Boolean {
    if (choices.isEmpty()) return selected == -1 // acknowledge the previous settlement
    if (choices.size != 4 || choices.any { it < -1 } || choices.none { it >= 0 }) return false
    // No decision at seat zero means either no offer or exactly one forced move.
    return if (selected == -1) choices[0] <= 0 else selected == choices[0]
}

private fun decodeBatch(encoded: String, selected: Int): List<Int> {
    val batch = JSONArray(encoded)
    check(batch.length() == 0 || batch.length() == 4) { "对局动作数量无效" }
    val choices = List(batch.length()) { batch.getInt(it) }
    // The writer always stores canonical integer arrays. Android's getInt
    // alone also accepts strings, fractions and overflow.
    check(JSONArray(choices).toString() == encoded && validBatch(choices, selected)) { "对局动作记录不一致" }
    return choices
}

@Dao
internal interface JournalDao {
    @Insert
    suspend fun insertGame(game: GameRow): Long

    // A guest's completed recording is recent in the library but must not
    // replace the local game behind Continue. Its practice forks are local.
    @Query("""
        SELECT * FROM games WHERE resumeOrder >= 0 AND (originSeat = 0 OR parentId IS NOT NULL)
        ORDER BY resumeOrder DESC, id DESC LIMIT 1
    """)
    suspend fun latest(): GameRow?

    @Query("SELECT * FROM games WHERE id = :id")
    suspend fun game(id: Long): GameRow?

    // The library is ordered by last activation and may include branches.
    // Remove assisted games before ranking, limiting the series or consulting
    // cached results. Library, resume and replay queries still see all games.
    @Query("""
        SELECT * FROM games
        WHERE done = 1 AND assisted = 0 AND id > 0 AND parentId IS NULL AND forkStep IS NULL
        ORDER BY created DESC, id DESC
    """)
    suspend fun completedOriginals(): List<GameRow>

    @Query("UPDATE games SET explicitPaused = 1 WHERE id = :id")
    suspend fun pause(id: Long): Int

    @Query("UPDATE games SET simple = :simple WHERE id = :id")
    suspend fun setSimple(id: Long, simple: Boolean): Int

    @Query("UPDATE games SET assisted = 1 WHERE id = :id AND done = 0 AND assisted = 0")
    suspend fun markAssisted(id: Long)

    @Query("""
        UPDATE games SET resumeOrder = (SELECT MAX(resumeOrder) + 1 FROM games), explicitPaused = 0
        WHERE id = :id
    """)
    suspend fun activate(id: Long): Int

    @Query("""
        SELECT g.*, COUNT(b.gameId) AS count, COALESCE(SUM(b.marked), 0) + g.pendingMark AS marks
        FROM games AS g LEFT JOIN batches AS b ON g.id = b.gameId AND b.selected >= 0
        GROUP BY g.id
        HAVING COUNT(b.gameId) > 0 OR g.parentId IS NOT NULL OR g.pendingMark = 1 OR g.explicitPaused = 1
            OR g.assisted = 1 OR g.originSeat != 0
        ORDER BY g.resumeOrder DESC, g.id DESC
    """)
    suspend fun archive(): List<ArchiveRow>

    @Query("""
        SELECT step, choices, selected, (board IS NOT NULL) AS hasBoard, marked
        FROM batches WHERE gameId = :id ORDER BY step LIMIT :limit
    """)
    suspend fun history(id: Long, limit: Int): List<HistoryRow>

    @Query("SELECT * FROM batches WHERE gameId = :id AND selected >= 0 ORDER BY step")
    suspend fun decisions(id: Long): List<BatchRow>

    @Query("SELECT * FROM batches WHERE gameId = :id AND step = :step")
    suspend fun batchAt(id: Long, step: Int): BatchRow?

    @Query("SELECT * FROM batches WHERE gameId = :id AND selected >= 0 ORDER BY step DESC LIMIT 1")
    suspend fun lastDecision(id: Long): BatchRow?

    @Insert
    suspend fun insertBatch(batch: BatchRow)

    @Insert
    suspend fun insertBatches(batches: List<BatchRow>)

    @Query("""
        INSERT INTO batches (gameId, step, choices, board, selected, marked)
        SELECT :childId, step, choices, board, selected, marked FROM batches
        WHERE gameId = :sourceId AND step < :step
    """)
    suspend fun copyPrefix(sourceId: Long, childId: Long, step: Int)

    @Query("SELECT COUNT(*) FROM batches WHERE gameId = :id")
    suspend fun batchCount(id: Long): Int

    @Query("""
        UPDATE games SET nextStep = nextStep + 1, done = :done, pendingMark = 0,
            wind = :wind, kyoku = :kyoku, honba = :honba, score = :score,
            rightScore = :rightScore, acrossScore = :acrossScore, leftScore = :leftScore,
            scoresPending = (:score IS NULL)
        WHERE id = :id AND nextStep = :step AND done = 0 AND (:south IS NULL OR south = :south)
    """)
    suspend fun advance(id: Long, step: Int, done: Boolean, wind: Int?, kyoku: Int?, honba: Int?,
        score: Int?, rightScore: Int?, acrossScore: Int?, leftScore: Int?, south: Boolean?): Int

    @Query("""
        UPDATE games SET wind = :wind, kyoku = :kyoku, honba = :honba, score = :score,
            rightScore = :rightScore, acrossScore = :acrossScore, leftScore = :leftScore, scoresPending = 0
        WHERE id = :id AND nextStep = :step AND version = :version AND scoresPending = 1
    """)
    suspend fun finishScores(id: Long, step: Int, version: String, wind: Int?, kyoku: Int?, honba: Int?,
        score: Int?, rightScore: Int?, acrossScore: Int?, leftScore: Int?): Int

    @Query("UPDATE games SET pendingMark = :marked WHERE id = :id AND nextStep = :step AND done = 0")
    suspend fun markPending(id: Long, step: Int, marked: Boolean): Int

    @Query("UPDATE batches SET marked = :marked WHERE gameId = :id AND step = :step AND selected >= 0")
    suspend fun markDecision(id: Long, step: Int, marked: Boolean): Int
}

private val migration1To2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Existing games keep their ID ordering. The first explicit activation
        // outranks all of them, independent of wall-clock changes and ties.
        db.execSQL("ALTER TABLE games ADD COLUMN resumeOrder INTEGER NOT NULL DEFAULT 0")
        for (column in listOf("parentId", "forkStep", "wind", "kyoku", "honba", "score")) {
            db.execSQL("ALTER TABLE games ADD COLUMN $column INTEGER")
        }
    }
}

private val migration2To3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE games ADD COLUMN explicitPaused INTEGER NOT NULL DEFAULT 0")
    }
}

private val migration3To4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        for (column in listOf("rightScore", "acrossScore", "leftScore")) {
            db.execSQL("ALTER TABLE games ADD COLUMN $column INTEGER")
        }
        for (column in listOf("scoresPending", "south", "simple")) {
            db.execSQL("ALTER TABLE games ADD COLUMN $column INTEGER NOT NULL DEFAULT 0")
        }
        // Older matches all used east rules. Only the teaching match itself
        // used the teaching AI throughout, not its user-controlled branches.
        db.execSQL("UPDATE games SET simple = 1 WHERE id = $EXAMPLE_ID")
        db.execSQL("UPDATE games SET scoresPending = 1 WHERE version = ?", arrayOf(REPLAY_VERSION))
    }
}

private val migration4To5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Older records have no evidence of live hints or automatic play.
        db.execSQL("ALTER TABLE games ADD COLUMN assisted INTEGER NOT NULL DEFAULT 0")
    }
}

private val migration5To6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Leave legacy rows absent. No replay or model work on database open.
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS player_ledger (
                gameId INTEGER NOT NULL PRIMARY KEY,
                balance0 INTEGER NOT NULL, balance1 INTEGER NOT NULL,
                balance2 INTEGER NOT NULL, balance3 INTEGER NOT NULL,
                hands INTEGER NOT NULL, riichi INTEGER NOT NULL, wins INTEGER NOT NULL,
                dealtIn INTEGER NOT NULL, openHands INTEGER NOT NULL, winPoints INTEGER NOT NULL,
                through INTEGER NOT NULL, lastDecision INTEGER NOT NULL, cursor INTEGER NOT NULL,
                hits INTEGER NOT NULL, compared INTEGER NOT NULL, revision TEXT NOT NULL,
                FOREIGN KEY(gameId) REFERENCES games(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
        """)
    }
}

private val migration6To7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE games ADD COLUMN originSeat INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE games ADD COLUMN humanSeats INTEGER NOT NULL DEFAULT 0")
    }
}

@Database(entities = [GameRow::class, BatchRow::class, PlayerLedger::class], version = 7)
internal abstract class JournalDatabase : RoomDatabase() {
    abstract fun journal(): JournalDao
    abstract fun ledgers(): PlayerLedgerDao
}

class Journal(context: Context, name: String? = "match.db") {
    private val db = if (name == null) {
        Room.inMemoryDatabaseBuilder(context.applicationContext, JournalDatabase::class.java).build()
    } else {
        Room.databaseBuilder(context.applicationContext, JournalDatabase::class.java, name)
            .addMigrations(migration1To2, migration2To3, migration3To4, migration4To5, migration5To6, migration6To7)
            .build()
    }
    private val dao = db.journal()
    private val ledgers = db.ledgers()
    private val exampleLock = Mutex()
    private val archiveLock = Mutex()

    private class LedgerWriteFailure(cause: SQLException) : Exception(cause)

    // A failed nested Room write can mark the whole transaction for rollback.
    // Only retry a failure from the disposable ledger, and only after rollback.
    // The second transaction must never leave an old total on an advanced tape.
    private suspend fun <T> saveWithLedger(
        invalidateOnFailure: Long? = null, save: suspend () -> T, update: suspend (T) -> Unit,
    ): T = try {
        db.withTransaction {
            val saved = save()
            try {
                update(saved)
            } catch (failure: SQLException) {
                throw LedgerWriteFailure(failure)
            }
            saved
        }
    } catch (_: LedgerWriteFailure) {
        db.withTransaction {
            val saved = save()
            if (invalidateOnFailure != null) ledgers.forget(invalidateOnFailure)
            saved
        }
    }

    private suspend fun GameRow.read(limit: Int = -1): Save {
        check(version == REPLAY_VERSION) { "存档规则版本不兼容，无法续局" }
        val rows = dao.history(id, limit)
        check(rows.size == nextStep) { "对局记录不完整" }
        val history = rows.mapIndexed { index, row ->
            currentCoroutineContext().ensureActive()
            check(row.step == index) { "对局记录不连续" }
            check(row.hasBoard == (row.selected >= 0) && (row.hasBoard || !row.marked)) { "对局动作记录不一致" }
            decodeBatch(row.choices, row.selected)
        }
        check(originSeat in 0..3 && humanSeats in 0..15) { "席位记录不正确" }
        return Save(id, seed, history, done, pendingMark, parentId, forkStep, south, simple, assisted,
            originSeat, humanSeats)
    }

    suspend fun latest(): Save? = db.withTransaction { dao.latest()?.read() }

    internal suspend fun completedOriginals(): List<GameRow> = dao.completedOriginals()

    internal fun countedGames(): Flow<List<CountedGame>> = ledgers.games().distinctUntilChanged()

    internal suspend fun countedGame(id: Long): CountedGame? = ledgers.game(id)

    internal suspend fun nextDecision(id: Long, after: Int): Decision? {
        val row = ledgers.next(id, after, REPLAY_VERSION) ?: return null
        return withContext(Dispatchers.Default) { reviewDecision(row, current = true) }
    }

    // A replay may finish after another choice, an assistance switch or a
    // second importer. Never replace a live ledger with that stale result.
    internal suspend fun seedLedger(
        game: GameRow, facts: MatchFacts, through: Int, match: StatisticsMatch?,
    ): Boolean = db.withTransaction {
        val (current, ledger) = ledgers.game(game.id) ?: return@withTransaction false
        if (ledger != null || game.assisted || game.parentId != null || game.forkStep != null ||
            game.version != REPLAY_VERSION || current.version != game.version ||
            current.seed != game.seed || current.created != game.created || current.south != game.south ||
            current.originSeat != game.originSeat || current.nextStep != game.nextStep || current.done != game.done ||
            !facts.fits(current, through)) return@withTransaction false
        val last = ledgers.lastStep(game.id)
        if (last !in -1 until current.nextStep) return@withTransaction false
        if (match != null && (match.failed != 0 || match.hits !in 0..match.compared ||
            match.compared > ledgers.decisionCount(game.id))) return@withTransaction false
        ledgers.insert(PlayerLedger(game.id, facts, through, last,
            cursor = if (match == null) -1 else last, hits = match?.hits ?: 0,
            compared = match?.compared ?: 0)) != -1L
    }

    internal suspend fun recordComparison(id: Long, cursor: Int, step: Int, agreement: Agreement): Boolean {
        if (agreement == Agreement.Failed || cursor < -1 || step <= cursor) return false
        return ledgers.compare(id, cursor, step, agreement.hit, agreement.counted,
            POLICY_REVISION, REPLAY_VERSION) == 1
    }

    suspend fun load(id: Long): Save? = db.withTransaction { dao.game(id)?.read() }

    suspend fun setSimple(id: Long, simple: Boolean) {
        check(dao.setSimple(id, simple) == 1) { "未找到这场对局" }
    }

    // Record use for this match only, before enabling live assistance. A
    // duplicate request is safe. A completed game cannot lose eligibility.
    suspend fun markAssisted(id: Long) {
        saveWithLedger(save = {
            dao.markAssisted(id)
            check(dao.game(id)?.assisted == true) { "未能保存本场辅助记录" }
        }) {
            ledgers.forget(id)
        }
    }

    // A parent may have finished since this branch was created. The menu
    // only needs the current header, not another copy of the entire match.
    suspend fun finished(id: Long?): Boolean = id != null && dao.game(id)?.done == true

    // A branch may include whole hands played by the teaching AI. Keep
    // only the linked prefix; a fork of a fork may start even earlier.
    suspend fun examplePrefix(save: Save): Int {
        if (save.id == EXAMPLE_ID) return save.history.size
        var limit = save.forkStep ?: return 0
        var child = save.id
        var parent = save.parentId ?: return 0
        while (parent != EXAMPLE_ID) {
            if (parent <= 0 || parent >= child || limit <= 0) return 0
            val row = dao.game(parent) ?: return 0
            limit = minOf(limit, row.forkStep ?: return 0)
            child = parent
            parent = row.parentId ?: return 0
        }
        return limit.coerceIn(0, save.history.size)
    }

    // Switching away from a fresh deal must leave a route back to it. Starting
    // a new game deliberately skips this, as the new-game dialog promises.
    private suspend fun pauseCurrent(exceptId: Long? = null) {
        val current = dao.latest() ?: return // An unopened example can be the only record.
        if (current.id != exceptId && !current.done) {
            check(dao.pause(current.id) == 1) { "未能保留当前对局" }
        }
    }

    suspend fun activate(id: Long) {
        db.withTransaction {
            checkNotNull(dao.game(id)) { "未找到这场对局" }.read()
            pauseCurrent(exceptId = id)
            check(dao.activate(id) == 1)
        }
    }

    private suspend fun insertActive(game: GameRow): Long {
        val id = dao.insertGame(game)
        check(dao.activate(id) == 1)
        return id
    }

    suspend fun start(
        seed: Long, opening: JSONObject? = null, south: Boolean = false, simple: Boolean = false,
        humanSeats: Int = 0,
    ): Long = saveWithLedger(save = {
        // A bookmarked initial hand or one paused by a branch has no batches
        // yet. Its round and balance are already known from the first deal.
        require(humanSeats in 0..15)
        val game = GameRow(seed = seed, south = south || opening?.optBoolean("south") == true,
            simple = simple, humanSeats = humanSeats)
        insertActive(if (opening == null) game else game.at(opening))
    }) { id ->
        ledgers.insert(PlayerLedger(id, MatchFacts(List(4) { 25_000 }, 0, 0, 0, 0, 0, 0L)))
    }

    // The seed and complete command stream arrive only at match end. Rebuild
    // all decisions locally, accepting no snapshots or analysis from the host.
    // Nothing touches the journal until the engine and the local input record
    // agree on every choice, including calls and post-riichi discards.
    suspend fun saveGuest(
        seed: Long, history: List<List<Int>>, south: Boolean, originSeat: Int,
        simple: Boolean, assisted: Boolean, marks: Set<Int>, choices: Map<Int, Int>,
        humanSeats: Int = 0,
    ): Long = withContext(Dispatchers.Default) {
        require(originSeat in 1..3 && humanSeats in 0..15 && history.size in 1..BACKFILL_STEPS)
        require(marks.all { it in choices })
        val rows = ArrayList<BatchRow>(history.size)
        var facts = MatchFacts(List(4) { 25_000 }, 0, 0, 0, 0, 0, 0L)
        val game = MatchRules().use { rules ->
            var board = rules.open(seed, emptyList(), south, originSeat)
            history.forEachIndexed { step, absolute ->
                ensureActive()
                require(if (board.settled()) absolute.isEmpty() else absolute.size == 4)
                val batch = List(absolute.size) { absolute[startingSeat(it, originSeat)] }
                val own = !board.settled() && board.needsPlayer()
                val selected = if (own) batch[0] else -1
                check(!own || (selected >= 0 && choices[step] == selected)) { "联机牌谱与自家操作不符" }
                rows += batchRow(0L, step, batch, board, selected, step in marks)
                board = rules.advance(batch)
                if (board.settled()) facts = facts.includingSettlement(board)
            }
            check(rows.count { it.selected >= 0 } == choices.size &&
                board.settled() && board.getBoolean("done")) { "联机牌谱不完整" }
            GameRow(seed = seed, nextStep = rows.size, done = true, south = south, simple = simple,
                assisted = assisted, originSeat = originSeat, humanSeats = humanSeats).at(board)
        }
        check(facts.valid(game)) { "联机牌谱点数不符" }
        ensureActive()
        saveWithLedger(save = {
            val id = insertActive(game)
            dao.insertBatches(rows.map { it.copy(gameId = id) })
            check(dao.batchCount(id) == rows.size) { "联机牌谱写入不完整" }
            id
        }) { id ->
            if (!assisted) ledgers.insert(PlayerLedger(id, facts, through = rows.size,
                lastDecision = rows.indexOfLast { it.selected >= 0 }))
        }
    }

    // Build on an independent native table outside the write transaction.
    // A second request, even after a restart, must never reset edited bookmarks.
    suspend fun ensureExample() = exampleLock.withLock {
        if (dao.game(EXAMPLE_ID) != null) return@withLock
        val rows = mutableListOf<BatchRow>()
        val game = withContext(Dispatchers.Default) {
            MatchRules().use { rules ->
                var board = rules.open(EXAMPLE_SEED)
                var decisions = 0
                while (!board.getBoolean("done")) {
                    ensureActive()
                    check(rows.size < 3000) { "示例牌局未能正常结束" }
                    val settled = board.settled()
                    val choices = if (settled) emptyList() else {
                        val fallback = board.getJSONArray("fallback")
                        List(4) { fallback.getInt(it) }
                    }
                    val own = !settled && board.needsPlayer()
                    rows += batchRow(EXAMPLE_ID, rows.size, choices, board,
                        if (own) choices[0] else -1, marked = own && decisions == 4)
                    if (own) decisions++
                    board = rules.advance(choices)
                }
                check(board.settled() && decisions >= 5) { "示例牌谱不完整" }
                GameRow(id = EXAMPLE_ID, seed = EXAMPLE_SEED, nextStep = rows.size, done = true,
                    resumeOrder = -1, simple = true).at(board)
            }
        }
        db.withTransaction {
            if (dao.game(EXAMPLE_ID) != null) return@withTransaction
            dao.insertGame(game)
            dao.insertBatches(rows)
            check(dao.batchCount(EXAMPLE_ID) == rows.size) { "示例牌谱写入不完整" }
        }
    }

    // The live game can pass its freshly replayed board. Other callers use an
    // isolated native table so validation cannot disturb a running match.
    suspend fun fork(
        sourceId: Long, step: Int, after: JSONObject? = null, simple: Boolean? = null,
    ): Save = db.withTransaction {
        val source = checkNotNull(dao.game(sourceId)) { "未找到原局" }.read()
        check(step in source.history.indices) { "续打位置不在原局内" }
        val decisions = dao.decisions(sourceId)
        val target = checkNotNull(decisions.find { it.step == step }) { "此处无需自家选择" }
        for (row in decisions) {
            val view = JSONObject(checkNotNull(row.board) { "缺少决策牌面" })
            check(row.selected in 0 until view.actions().length()) { "原局选择与牌面不符" }
        }
        val prefix = source.history.take(step)
        val board = after ?: MatchRules().use { rules ->
            check(rules.open(source.seed, source.history, source.south, source.originSeat).getBoolean("done") ==
                source.done) { "原局状态不一致" }
            rules.open(source.seed, prefix, source.south, source.originSeat)
        }
        check(!board.getBoolean("done") && !board.settled() && board.needsPlayer() &&
            board.optBoolean("south") == source.south &&
            playerView(board) == playerView(JSONObject(checkNotNull(target.board)))) {
            "还原牌面与原局不符，未创建分支"
        }
        pauseCurrent()
        val opponent = simple ?: (source.simple && source.id != EXAMPLE_ID)
        val child = insertActive(GameRow(
            seed = source.seed, nextStep = step, pendingMark = target.marked,
            parentId = sourceId, forkStep = step, south = source.south, simple = opponent,
            originSeat = source.originSeat,
        ).at(board))
        dao.copyPrefix(sourceId, child, step)
        check(dao.batchCount(child) == step) { "续打记录复制不完整" }
        Save(child, source.seed, prefix, false, target.marked, sourceId, step, source.south, opponent,
            originSeat = source.originSeat)
    }

    // A comparison reads two exact keys. Never replay either ending, return
    // the other seats' choices, or replace the table that will resume on launch.
    suspend fun compareFork(id: Long): ForkComparison = db.withTransaction {
        val child = checkNotNull(dao.game(id)) { "未找到这场分支" }
        val parentId = checkNotNull(child.parentId) { "这场对局不是分支，无法对照" }
        val step = checkNotNull(child.forkStep) { "未记录分支起点" }
        val parent = checkNotNull(dao.game(parentId)) { "未找到来源牌谱" }
        check(parent.version == REPLAY_VERSION && child.version == REPLAY_VERSION) {
            "牌谱规则版本不兼容，无法对照"
        }
        check(parentId < id && parent.seed == child.seed && parent.south == child.south &&
            parent.originSeat == child.originSeat) { "分支与来源牌谱不匹配" }
        check(step in 0 until parent.nextStep && step <= child.nextStep) { "分支起点超出牌谱范围" }
        check(step < child.nextStep) { "请先在分支中完成这一手选择，再查看对照" }
        val original = comparisonDecision(parentId, step)
        val branch = comparisonDecision(id, step)
        check(original.board.toString() == branch.board.toString()) { "分支起点与来源牌面不一致，无法对照" }
        ForkComparison(parentId, id, original, branch, parent.parentId != null)
    }

    private suspend fun comparisonDecision(id: Long, step: Int): Decision {
        val row = checkNotNull(dao.batchAt(id, step)) { "分支起点的选择记录缺失" }
        check(row.selected >= 0) { "分支起点没有自家选择" }
        try {
            decodeBatch(row.choices, row.selected)
            val saved = JSONObject(checkNotNull(row.board) { "分支起点的牌面缺失" })
            check(!saved.settled() && !saved.getBoolean("done")) { "分支起点已经结算" }
            val board = maskedBoard(saved)
            val start = board.eventsFor(0).getJSONObject(0)
            check(start.getString("type") == "start_game" && start.getInt("id") == 0) { "分支牌谱视角不符" }
            val hand = board.getJSONArray("hand")
            check(hand.length() in 1..14 && board.getJSONArray("players").length() == 4) { "分支起点的牌面不完整" }
            check(board.needsPlayer() && row.selected in 0 until board.actions().length()) {
                "分支起点的选择与牌面不符"
            }
            val action = board.actions().getJSONObject(row.selected)
            check(action.getInt("actor") == 0 && action.getString("type").isNotBlank()) {
                "分支起点的自家动作无效"
            }
            if (action.getString("type") == "dahai") checkDiscard(board, action)
            return Decision(step, board, row.selected, row.marked)
        } catch (e: JSONException) {
            throw IllegalStateException("分支起点的选择记录损坏，无法对照", e)
        }
    }

    // Do not infer the final balances from the last decision: another seat may
    // have paid riichi or won since then. Restore just the commands on a private
    // table, outside the migration and any write transaction. Never retry a bad
    // history on every library visit, or replace known data with guessed scores.
    private suspend fun recoverScores(game: GameRow): GameRow {
        val row = try {
            check(game.nextStep in 0..BACKFILL_STEPS)
            val save = game.read(limit = game.nextStep + 1)
            val board = MatchRules().use { it.open(save.seed, save.history, save.south, save.originSeat) }
            check(board.getBoolean("done") == save.done)
            val summary = game.at(board)
            check(game.score == null || game.score == summary.score)
            check(game.wind == null || game.wind == summary.wind)
            check(game.kyoku == null || game.kyoku == summary.kyoku)
            check(game.honba == null || game.honba == summary.honba)
            summary
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            game
        }
        currentCoroutineContext().ensureActive()
        // A concurrent commit wins. A full disk must not block browsing.
        return try {
            val changed = dao.finishScores(row.id, row.nextStep, row.version, row.wind, row.kyoku, row.honba,
                row.score, row.rightScore, row.acrossScore, row.leftScore)
            if (changed == 1) row.copy(scoresPending = false) else game
        } catch (_: SQLException) {
            game
        }
    }

    // Bound the work before the first page appears. Scrolling repairs older
    // rows on demand, without loading every tape when opening the library.
    suspend fun archive(): List<LogEntry> = archiveLock.withLock {
        withContext(Dispatchers.Default) {
            var matches = BACKFILL_MATCHES
            var steps = BACKFILL_STEPS
            dao.archive().map { row ->
                val game = row.game
                val cost = game.nextStep.coerceIn(0, BACKFILL_STEPS)
                if (game.scoresPending && game.version == REPLAY_VERSION && matches > 0 && steps >= cost) {
                    matches--
                    steps -= cost
                    row.entry(recoverScores(game))
                } else row.entry()
            }
        }
    }

    suspend fun visibleScores(entry: LogEntry): LogEntry = archiveLock.withLock {
        if (!entry.scoresPending || !entry.compatible) return@withLock entry
        val game = dao.game(entry.id) ?: return@withLock entry
        if (game.nextStep != entry.step || game.version != REPLAY_VERSION) return@withLock entry
        val row = if (game.scoresPending) recoverScores(game) else game
        ArchiveRow(row, entry.count, entry.marks).entry()
    }

    suspend fun recent(): List<LogEntry> {
        val entries = archive()
        val parents = entries.mapNotNullTo(mutableSetOf()) { it.parentId }
        // Preserve the ordinary 20-match history while keeping every paused
        // game, branch and its original reachable.
        return entries.filterIndexed { index, game ->
            index < 20 || !game.done || game.parentId != null || game.id in parents
        }
    }

    suspend fun lastDecision(id: Long): Decision? = dao.lastDecision(id)?.let {
        Decision(it.step, maskedBoard(JSONObject(checkNotNull(it.board))), it.selected, it.marked)
    }

    private fun batchRow(
        id: Long, step: Int, choices: List<Int>, board: JSONObject, selected: Int, marked: Boolean,
    ): BatchRow {
        check(validBatch(choices, selected)) { "对局动作记录不一致" }
        val snapshot = if (selected >= 0) {
            check(selected < board.actions().length()) { "自家选择与牌面不符" }
            playerView(board)
        } else null
        return BatchRow(id, step, JSONArray(choices).toString(), snapshot, selected, marked && selected >= 0)
    }

    internal suspend fun commit(
        id: Long, step: Int, choices: List<Int>, board: JSONObject,
        selected: Int, marked: Boolean, done: Boolean, after: JSONObject? = null,
        agreement: Agreement? = null,
    ) {
        saveWithLedger(invalidateOnFailure = id, save = {
            check(after == null || after.getBoolean("done") == done) { "对局结束状态不一致" }
            val beforeMode = board.opt("south") as? Boolean
            val afterMode = after?.opt("south") as? Boolean
            check(beforeMode == null || afterMode == null || beforeMode == afterMode) { "对局规则不一致" }
            check(dao.advance(id, step, done,
                after?.getInt("wind"), after?.getInt("kyoku"), after?.getInt("honba"),
                after?.seatScore(0), after?.seatScore(1), after?.seatScore(2), after?.seatScore(3),
                afterMode ?: beforeMode,
            ) == 1) { "存档进度不匹配或对局已结束" }
            dao.insertBatch(batchRow(id, step, choices, board, selected, marked))
        }) {
            advanceLedger(id, step, selected >= 0, after, agreement)
        }
    }

    // No history scans or inference on the game writer. In particular, a
    // ready answer must not skip a preceding decision still being analyzed.
    private suspend fun advanceLedger(
        id: Long, step: Int, own: Boolean, after: JSONObject?, agreement: Agreement?,
    ) {
        if (after == null || (!after.settled() && after.optBoolean("done"))) {
            ledgers.forget(id)
            return
        }
        if (!after.settled()) {
            if (own) ledgers.decision(id, step, agreement.readyToCount, agreement.hit,
                agreement.counted, POLICY_REVISION)
            return
        }
        val (game, row) = ledgers.game(id) ?: return
        if (row == null) return
        val facts = try {
            row.facts.includingSettlement(after).takeIf { it.fits(game, step + 1) }
        } catch (_: Exception) {
            // A malformed settlement makes this derived row rebuildable.
            // The user's command and decision snapshot must still be saved.
            null
        }
        if (facts == null) {
            ledgers.forget(id)
            return
        }
        val ready = own && agreement.readyToCount &&
            row.revision == POLICY_REVISION && row.cursor == row.lastDecision
        ledgers.update(PlayerLedger(
            id, facts, through = step + 1, lastDecision = if (own) step else row.lastDecision,
            cursor = if (ready) step else row.cursor,
            hits = if (ready) row.hits + agreement.hit else row.hits,
            compared = if (ready) row.compared + agreement.counted else row.compared,
            revision = row.revision,
        ))
    }

    suspend fun decisions(id: Long): List<Decision> = withContext(Dispatchers.Default) {
        // Old versions may have only a usable decision snapshot. Never
        // interpret their action batches using the current engine's format.
        val current = dao.game(id)?.version == REPLAY_VERSION
        dao.decisions(id).map {
            ensureActive()
            reviewDecision(it, current)
        }
    }

    private fun checkDiscard(board: JSONObject, action: JSONObject) {
        val hand = board.getJSONArray("hand")
        val slot = action.opt("index") as? Int
        check(slot != null && slot in 0 until hand.length() && hand.opt(slot) is String &&
            hand.opt(slot) == action.opt("pai")) { "切牌与手牌不符" }
        // Match the physical slot, even for identical faces. The JNI hand
        // places the drawn copy last. A post-call discard has no drawn copy.
        val drawn = board.opt("drawn")
        check(drawn is Boolean && action.opt("tsumogiri") == (drawn && slot == hand.length() - 1)) {
            "摸切标记与手牌不符"
        }
    }

    // Review can open an old snapshot even when its rules version no longer
    // replays. Validate the visible data before any row reaches Compose.
    private fun reviewDecision(row: BatchRow, current: Boolean): Decision {
        try {
            // A corrupted selected index can still be in range. Verify the
            // action actually submitted by seat zero before scoring a choice.
            if (current) decodeBatch(row.choices, row.selected)
            val saved = JSONObject(checkNotNull(row.board))
            require(!saved.settled())
            val board = maskedBoard(saved)
            val events = board.eventsFor(0)
            val start = events.getJSONObject(0)
            require(start.opt("type") == "start_game" && start.opt("id") == 0)
            for (i in 1 until events.length()) {
                val event = events.getJSONObject(i)
                require(!(event.opt("type") as? String).isNullOrBlank())
            }
            val legal = board.actions()
            require(row.selected in 0 until legal.length())
            for (i in 0 until legal.length()) {
                val action = legal.getJSONObject(i)
                require(!(action.opt("type") as? String).isNullOrBlank())
                require(!action.has("actor") || action.opt("actor") == 0)
                if (current && action.opt("type") == "dahai") checkDiscard(board, action)
                action.optJSONArray("consumed")?.let { tiles ->
                    for (j in 0 until tiles.length()) require(!(tiles.opt(j) as? String).isNullOrBlank())
                }
            }
            require(board.opt("drawn") is Boolean)
            require(board.opt("wind") is Int && board.opt("kyoku") is Int && board.opt("honba") is Int)
            val hand = board.getJSONArray("hand")
            require(hand.length() in 1..14)
            board.optJSONArray("reachDiscards")?.let { slots ->
                for (i in 0 until slots.length()) require((slots.get(i) as Int) in 0 until hand.length())
            }
            val players = board.getJSONArray("players")
            require(players.length() == 4)
            for (seat in 1..3) require((players.getJSONObject(seat).get("count") as Int) in 0..14)
            // Reuse the pure frame encoder's tile, river and meld checks,
            // including the public event needed to reconstruct an added kan.
            tableFrame(board, -1)
            return Decision(row.step, board, row.selected, row.marked)
        } catch (e: Exception) {
            throw IllegalStateException("牌谱的决策记录不完整，无法复盘", e)
        }
    }

    suspend fun bookmark(id: Long, step: Int, marked: Boolean) {
        db.withTransaction {
            if (dao.markPending(id, step, marked) == 0) {
                check(dao.markDecision(id, step, marked) == 1) { "未找到可标记的决策" }
            }
        }
    }

    fun close() = db.close()

    // Only seat zero's already masked MJAI stream may enter the review model.
    // Use an allowlist so new engine diagnostics never become review fields.
    private fun playerView(board: JSONObject): String = maskedBoard(board).toString()

    private fun maskedBoard(board: JSONObject): JSONObject {
        val view = JSONObject(board, arrayOf(
            "wind", "kyoku", "oya", "honba", "sticks", "left", "turn", "dora", "hand", "drawn", "done",
            "reachDiscards",
        ))
        // Normalize pre-v4 snapshots before comparing a replayed branch point.
        view.put("south", board.optBoolean("south"))
        val origin = board.optInt("originSeat", 0)
        if (origin != 0) view.put("originSeat", origin)
        board.optJSONArray("players")?.let { players ->
            val visible = JSONArray()
            for (i in 0 until players.length()) {
                visible.put(JSONObject(players.getJSONObject(i), arrayOf(
                    "score", "count", "riichi", "stage", "river", "melds",
                )))
            }
            view.put("players", visible)
        }
        for (key in listOf("events", "legal")) {
            val seats = JSONArray().put(board.getJSONArray(key).getJSONArray(0))
            repeat(3) { seats.put(JSONArray()) }
            view.put(key, seats)
        }
        return view.put("result", JSONObject.NULL)
    }
}
