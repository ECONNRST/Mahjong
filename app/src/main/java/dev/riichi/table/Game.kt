package dev.riichi.table

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume
import kotlin.random.Random

private val Context.options by preferencesDataStore("play_options")
private const val DEFAULT_TABLE_VOLUME = 82
private const val DEFAULT_VOICE_VOLUME = 78
internal const val DEFAULT_MUSIC_VOLUME = 60
internal const val BRANCH_CREATED = "已从此处续打 · 原局已保留"
private val motionKey = booleanPreferencesKey("motion")
private val fastKey = booleanPreferencesKey("fast")
private val accelerationKey = booleanPreferencesKey("miai_acceleration")
private val feedbackKey = booleanPreferencesKey("feedback")
private val reviewHintsKey = booleanPreferencesKey("review_hints")

/** A live suggestion never grants permission to play. Autoplay is local to one hand. */
enum class AssistMode { Off, Hint, Auto }

internal fun JSONObject.actions(seat: Int = 0): JSONArray = getJSONArray("legal").getJSONArray(seat)
internal fun JSONObject.eventsFor(seat: Int): JSONArray = getJSONArray("events").getJSONArray(seat)
internal fun JSONObject.settled() = !isNull("result")

// Neither the table nor review hints can read an opponent's history.
internal fun JSONObject.forPlayer(): JSONObject {
    val safe = JSONObject(this, arrayOf("south", "wind", "kyoku", "oya", "honba", "sticks", "left",
        "turn", "dora", "hand", "drawn", "players", "done", "result", "reachDiscards", "originSeat", "humanSeats"))
    for (key in listOf("legal", "events")) {
        val array = JSONArray().put(getJSONArray(key).getJSONArray(0))
        repeat(3) { array.put(JSONArray()) }
        safe.put(key, array)
    }
    return safe
}

internal fun JSONObject.needsPlayer(seat: Int = 0): Boolean {
    val choices = actions(seat)
    if (choices.length() != 1) return choices.length() > 0
    val move = choices.getJSONObject(0)
    if (move.optString("type") == "none") return false
    // Skip forced riichi draws, but keep a win or a one-tile post-call discard interactive.
    return move.optString("type") != "dahai" ||
        !getJSONArray("players").getJSONObject(seat).getBoolean("riichi")
}

data class Review(
    val game: Long,
    val decisions: List<Decision>,
    val index: Int,
    // Effective visibility on this frame. A preference can stay enabled
    // during playback or an opponent's turn without showing stale advice.
    val hintsVisible: Boolean = false,
    val advice: Advice? = null,
    val compatible: Boolean = true,
    val report: HandReport? = null,
    val stats: ReviewStats? = null,
    val search: DifferenceSearch? = null
) {
    val current get() = decisions[index]
}

data class MarkTarget(val step: Int, val marked: Boolean)

/** step counts committed batches. At a decision the recorded choice has yet to be made. */
data class ReplayFrame(val step: Int, val board: JSONObject, val label: String)

data class ReplayState(
    val game: Long,
    val frame: ReplayFrame,
    val total: Int,
    val decisions: List<Decision>,
    val playing: Boolean = false,
    val speed: Float = 1f,
    // A cut in the timeline must never trigger a discard, call or announcement.
    val continuous: Boolean = false,
    val hands: List<Int> = listOf(0),
    val transportId: Long = 0,
    val ended: Boolean = false,
    // Start a new animation baseline on seeks, never on a play/pause toggle.
    val cut: Long = 0L,
    val pendingMark: Boolean = false,
    val stopAtDecision: Boolean = false,
    val details: Boolean = false,
    val detailOrigin: Int? = null,
    val simple: Boolean = false,
    val examplePrefix: Int = 0
)

data class PlayState(
    val id: Long = 0,
    val step: Int = 0,
    val board: JSONObject? = null,
    val marked: Boolean = false,
    val lastChoice: MarkTarget? = null,
    val hasDecisions: Boolean = false,
    val review: Review? = null,
    val replay: ReplayState? = null,
    val parentId: Long? = null,
    val parentDone: Boolean = false,
    val forkStep: Int? = null,
    val notice: String? = null,
    val library: List<LogEntry>? = null,
    val viaLibrary: Boolean = false,
    val forkComparison: ForkComparison? = null,
    val working: Boolean = false,
    val assist: AssistMode = AssistMode.Off,
    // Persistent for the whole match, independent of the current switch.
    val assisted: Boolean = false,
    val liveHint: Advice? = null,
    val reviewHints: Boolean = false,
    val fast: Boolean = false,
    val accelerated: Boolean = true,
    val sound: Boolean = true,
    val buttonSounds: Boolean = true,
    val dropTone: DropTone = DropTone.Jade,
    val tableVolume: Int = DEFAULT_TABLE_VOLUME,
    val voiceVolume: Int = DEFAULT_VOICE_VOLUME,
    val musicVolume: Int = DEFAULT_MUSIC_VOLUME,
    val tableRestore: Int = tableVolume,
    val voiceRestore: Int = voiceVolume,
    val musicRestore: Int = musicVolume.takeIf { it > 0 } ?: DEFAULT_MUSIC_VOLUME,
    val voiceCast: VoiceCast = VoiceCast.Women,
    val customCast: VoiceCast? = null,
    val readingMode: ReadingMode = ReadingMode.Full,
    val actorReading: Boolean = true,
    val motion: Boolean = true,
    val feedback: Boolean = true,
    val error: String? = null,
    val canUseFallback: Boolean = false,
    val retryFresh: Boolean = false,
    val retrySouth: Boolean = false,
    val lanSeat: Int? = null,
    val guestOpponentSimple: Boolean? = null,
    val lanPaused: Boolean = false,
    val missingSeats: Set<Int> = emptySet(),
    val reconnecting: Boolean = false,
    val rejected: Boolean = false,
    val detached: Boolean = false,
    val resumeSerial: Int = 0,
    val submitted: Boolean = false,
    val returnHome: Boolean = false,
    val simple: Boolean = false
) {
    val auto get() = assist == AssistMode.Auto
    val example get() = (review?.game ?: replay?.game ?: id) == EXAMPLE_ID
    val parentAction get() = when {
        parentId == EXAMPLE_ID -> "看示例回放"
        parentDone -> "看原局回放"
        else -> "恢复原局"
    }
    val opponent get() = if ((replay?.simple ?: guestOpponentSimple ?: simple) || example ||
        (replay != null && replay.frame.step < replay.examplePrefix)) "向听 AI" else "Miai"
    // The tape owns the camera. A nearby decision supplies the report context
    // between choices, but must never replace the selected position.
    val visible get() = replay?.frame?.board ?: review?.current?.board ?: board
    val viewing get() = review != null || replay != null
    val atDecision get() = review != null && (replay == null || replay.frame.step == review.current.step)
    // Between autoplay decisions the button still refers to our own last choice.
    val autoMark: MarkTarget? get() = when {
        !auto || viewing || board == null || board.settled() -> null
        board.needsPlayer() -> MarkTarget(step, marked)
        else -> lastChoice
    }
}

private class ModelError(message: String) : Exception(message)

/**
 * All calls into the stateful JNI libraries and the journal go through this
 * mailbox. A delayed tap or a timer from an old table cannot play on a new one.
 */
class Game(application: Application, stateHandle: SavedStateHandle) : AndroidViewModel(application) {
    companion object {
        @Volatile internal var fixtureDb: String? = null
        @Volatile internal var fixtureSeed: Long? = null
        @Volatile internal var fixtureMusic = false
        @Volatile internal var fixtureFast = true
        @Volatile internal var fixtureHome = false
        internal var fixtureAspect by mutableFloatStateOf(0f)
    }
    // Fresh, in-memory seed 42 for QA listening. Never touch the normal journal.
    private val audition = BuildConfig.DEBUG && stateHandle.get<Boolean>("soundPreview") == true
    private val fixture = if (BuildConfig.DEBUG) fixtureDb else null
    @Volatile internal var fixtureModelFailure: String? = null
    @Volatile internal var fixtureVisibleReview: String? = null
    @Volatile internal var fixtureUiState: androidx.compose.runtime.State<PlayState>? = null
    private val testing = audition || fixture != null
    internal val startAtHome = !testing || (fixture != null && fixtureHome && !audition)
    private val ai = Ai(application)
    // Preserve a player's match if they upgrade the first on-device preview.
    private val saveName = if (application.getDatabasePath("trial.db").exists()) "trial.db" else "match.db"
    private val journal = Journal(application, if (audition) null else fixture ?: saveName)
    private val counts = LiveStatistics(journal,
        if (testing) null else File(application.cacheDir, "statistics-$saveName"),
        ai::clearStatistics, ::statisticsAdvice)
    internal val statistics = counts.results
    // Scheduling hint only. The persisted markers decide what is actually due.
    @Volatile private var outstanding: Long? = null
    private val reviewCache = when {
        !testing -> File(application.cacheDir, "reviews")
        fixture != null && stateHandle.get<Boolean>("cacheReview") == true ->
            File(application.cacheDir, "reviews-$fixture")
        else -> null
    }?.let { ReviewCache(it, "$REPLAY_VERSION:$POLICY_REVISION") }
    @Volatile internal var fixtureCacheHits = 0
        private set
    private var rules = MatchRules()
    private var tape: ReplayTape? = null
    private var playbackRate = 1f
    private var stopAtDecision = false
    private var analysis: Job? = null
    private var hintJob: Job? = null
    private data class Prediction(val choices: List<Int>, val own: Advice?)
    @Volatile internal var fixtureBeforePrediction: (suspend () -> Unit)? = null
    private var analysisBoard: JSONObject? = null
    private val analyzed = object : LinkedHashMap<Pair<Long, Int>, Advice>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Long, Int>, Advice>?) = size > 160
    }
    private val options = application.options
    private val sounds = SoundPreferences(if (testing) null else options)
    // The mixer follows the slider locally while a gesture is in progress.
    // Only the final value goes through the game mailbox and DataStore.
    internal var musicPreview by mutableStateOf<Int?>(null)
    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val mutable = MutableStateFlow(PlayState())
    val state = mutable.asStateFlow()
    private var ui: PlayState
        get() = mutable.value
        set(value) { mutable.value = value }
    private lateinit var live: JSONObject
    private val lan = LanSession(application, viewModelScope, ::send, ::remoteChoice, ::guestFrame,
        onLost = {}, onLink = { linkChanged() })
    internal val lobby = lan.lobby
    private var turn = LanTurn()
    private var reachDiscard: Int? = null
    private val guestChoices = mutableMapOf<Int, Int>()
    private val guestMarks = mutableSetOf<Int>()
    private var beforeVisit: Pair<PlayState, JSONObject>? = null
    private val returnFile = when {
        !testing -> GuestResumeFile(File(application.noBackupFilesDir, "lan-resume-$saveName"))
        fixture != null && stateHandle.get<Boolean>("lanResumeTest") == true ->
            GuestResumeFile(File(application.noBackupFilesDir, "lan-resume-$fixture"))
        else -> null
    }

    init {
        viewModelScope.launch(Dispatchers.Default) {
            try {
                for (command in commands) {
                    try {
                        command()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Log.e("RiichiMatch", "Paused at a saved decision", e)
                        lan.close()
                        if (beforeVisit != null) {
                            endVisit("联机已中断，原对局已保留")
                            continue
                        }
                        ui = ui.offline()
                        cancelHint()
                        ui = ui.copy(error = e.message ?: "对局暂时无法继续",
                            working = false, assist = AssistMode.Off, liveHint = null, canUseFallback = e is ModelError)
                    }
                }
            } finally {
                cancelAnalysis()
                cancelHint()
                lan.close()
                tape?.close()
                rules.close()
                ai.close()
                journal.close()
            }
        }
        restore()
    }

    // Persist the pending choice before sending it. A killed process may
    // restart either before or after the host has advanced this turn.
    private fun checkpoint(choice: Int? = null) {
        val file = returnFile ?: return
        val current = lan.ticket ?: return
        val ticket = if (choice == null) current else current.copy(choice = choice)
        val saved = GuestCheckpoint(ticket, guestChoices, guestMarks, ui.assisted, reachDiscard)
        if (!file.write(saved)) {
            file.clear()
            Log.w("RiichiMatch", "Unable to persist LAN return seat")
        }
    }

    private fun resumeVisit() {
        val previous = returnFile?.read() ?: return
        val ticket = previous.ticket
        if (!lan.restore(ticket)) {
            returnFile.clear()
            return
        }
        beforeVisit = ui to live
        guestChoices.putAll(previous.choices)
        guestMarks.addAll(previous.marks)
        reachDiscard = previous.reachSlot
        // Never render a local hand as a remote hand, even while dialing.
        // The host will supply a fresh projection of exactly this seat.
        ui = ui.copy(id = -100L, board = null, step = ticket.step, lanSeat = ticket.table.seat,
            guestOpponentSimple = ticket.table.simple, lanPaused = true, reconnecting = true,
            missingSeats = setOf(ticket.table.seat), submitted = ticket.choice != null,
            assist = AssistMode.Off, assisted = previous.assisted, hasDecisions = guestChoices.isNotEmpty(),
            parentId = null, parentDone = false, forkStep = null, marked = false, lastChoice = null)
    }

    private fun send(block: suspend () -> Unit) { commands.trySend(block) }

    fun restore(simple: Boolean = false, fresh: Boolean = false, south: Boolean = false) = send {
        leaveTable()
        loadGame(simple, fresh, south)
        if (!fresh) resumeVisit()
    }

    private suspend fun loadGame(simple: Boolean, fresh: Boolean, south: Boolean, humans: Int = 0) {
        cancelAnalysis()
        cancelHint()
        closeTape()
        // Keep the requested operation until it succeeds. Initializing Miai
        // may fail before start() has written the new game to the journal.
        ui = ui.copy(working = true, error = null, canUseFallback = false, retryFresh = fresh,
            retrySouth = south, review = null, replay = null, library = null, viaLibrary = false,
            forkComparison = null, assist = AssistMode.Off, liveHint = null)
        val prefs = if (testing) emptyPreferences() else options.data.first()
        val save = if (fresh) null else journal.latest()
        val seed = save?.seed ?: if (testing) fixtureSeed ?: 42L else Random.nextLong(Long.MAX_VALUE)
        val longMatch = save?.south ?: south
        val fallback = simple || save?.simple == true
        val accelerated = if (testing) ui.accelerated else prefs[accelerationKey] != false
        live = rules.open(seed, save?.history.orEmpty(), longMatch, save?.originSeat ?: 0)
        check(save == null || live.getBoolean("done") == save.done) { "对局进度与记录不符" }
        if (!fallback) {
            if (fixture != null) fixtureModelFailure?.let { throw ModelError(it) }
            ai.init(accelerated)?.let { throw ModelError(it) }
        }
        val id = save?.id ?: journal.start(seed, live, longMatch, fallback, humans)
        if (save != null && save.simple != fallback) journal.setSimple(id, fallback)
        val last = if (save == null) null else journal.lastDecision(id)
        val sameHand = last?.takeIf {
            listOf("wind", "kyoku", "honba").all { key -> it.board.optInt(key) == live.optInt(key) }
        }
        val restored = PlayState(id = id, step = save?.history?.size ?: 0, board = live.forPlayer(),
            parentId = save?.parentId, parentDone = journal.finished(save?.parentId), forkStep = save?.forkStep,
            assisted = save?.assisted == true, accelerated = accelerated,
            marked = save?.marked ?: false, fast = when {
                audition -> false
                testing -> fixtureFast
                else -> prefs[fastKey] == true
            },
            motion = testing || prefs[motionKey] != false,
            feedback = fixture == null && prefs[feedbackKey] != false, simple = fallback,
            reviewHints = if (testing) ui.reviewHints else prefs[reviewHintsKey] == true,
            hasDecisions = last != null, lastChoice = sameHand?.let { MarkTarget(it.step, it.marked) })
        // A fresh match is still part of the current listening session.
        // Only cold-starting the QA fixture resets its in-memory sound settings.
        ui = if (testing) restored.copy(
            fast = if (fresh && ui.id > 0L) ui.fast else restored.fast,
            motion = if (fresh && ui.id > 0L) ui.motion else restored.motion,
            feedback = if (fresh && ui.id > 0L) ui.feedback else restored.feedback,
            sound = ui.sound, buttonSounds = ui.buttonSounds,
            voiceCast = ui.voiceCast, customCast = ui.customCast,
            readingMode = ui.readingMode, actorReading = ui.actorReading, dropTone = ui.dropTone,
            tableVolume = ui.tableVolume, voiceVolume = ui.voiceVolume,
            musicVolume = ui.musicVolume,
            tableRestore = ui.tableRestore, voiceRestore = ui.voiceRestore, musicRestore = ui.musicRestore)
        else sounds.restore(restored, prefs)
    }

    fun speed(fast: Boolean) = send {
        if (!testing) options.edit { it[fastKey] = fast }
        ui = ui.copy(fast = fast)
    }

    fun acceleration(enabled: Boolean) = send {
        if (ui.accelerated == enabled) return@send
        cancelHint()
        if (!ai.acceleration(enabled)) {
            ui = ui.copy(notice = "暂时无法切换推理方式")
            return@send
        }
        if (!testing) options.edit { it[accelerationKey] = enabled }
        ui = ui.copy(accelerated = enabled)
    }

    fun feedback(enabled: Boolean) = send {
        if (!testing) options.edit { it[feedbackKey] = enabled }
        ui = ui.copy(feedback = enabled)
    }

    fun sound(enabled: Boolean) = send { ui = sounds.sound(ui, enabled) }

    fun buttonSounds(enabled: Boolean) = send { ui = sounds.buttonSounds(ui, enabled) }

    fun dropTone(tone: DropTone) = send { ui = sounds.dropTone(ui, tone) }

    fun tableVolume(value: Int) = send { ui = sounds.tableVolume(ui, value) }

    fun voiceVolume(value: Int) = send { ui = sounds.voiceVolume(ui, value) }

    fun musicVolume(value: Int) = send { ui = sounds.musicVolume(ui, value) }

    fun voiceCast(value: VoiceCast) = send { ui = sounds.voiceCast(ui, value) }

    fun readingMode(value: ReadingMode) = send { ui = sounds.readingMode(ui, value) }

    fun actorReading(enabled: Boolean) = send { ui = sounds.actorReading(ui, enabled) }

    fun voiceRole(seat: Int, role: Int) = send {
        ui = sounds.voiceCast(ui, ui.voiceCast.withRole(seat, role))
    }

    fun motion(enabled: Boolean) = send {
        if (!testing) options.edit { it[motionKey] = enabled }
        ui = ui.copy(motion = enabled)
    }

    fun auto(enabled: Boolean) = assist(if (enabled) AssistMode.Auto else AssistMode.Off)

    fun assist(mode: AssistMode, gameId: Long = ui.id) = send {
        if (ui.id != gameId || ui.viewing || ui.library != null || ui.assist == mode) return@send
        if (ui.lanPaused && mode != AssistMode.Off) return@send
        if (mode != AssistMode.Off && (ui.error != null || ui.board?.settled() != false)) return@send
        // Make the exclusion durable before publishing the first hint or
        // authorising autoplay. A restart must never re-qualify this match.
        val enable = mode != AssistMode.Off
        if (enable && !ui.assisted && (ui.lanSeat ?: 0) == 0) {
            try {
                journal.markAssisted(gameId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("RiichiMatch", "Could not save live assistance", error)
                ui = ui.copy(notice = "辅助状态保存失败，本次切换未生效")
                return@send
            }
        }
        cancelHint()
        ui = ui.copy(assist = mode, assisted = ui.assisted || enable, liveHint = null)
        if (enable && (ui.lanSeat ?: 0) != 0) checkpoint()
    }

    // The read-only worker uses only seat zero's observations. Its result has
    // no action batch and is never consumed by the autoplay mailbox.
    fun suggest(board: JSONObject) = send {
        if (ui.board !== board || ui.assist != AssistMode.Hint || ui.error != null ||
            ui.viewing || ui.library != null || ui.working || ui.lanPaused || ui.submitted || ui.liveHint != null ||
            board.settled() || !board.needsPlayer() || hintJob?.isActive == true) return@send
        val legal = board.actions()
        if (ui.simple || legal.length() == 1) {
            val index = if (legal.length() == 1) 0 else live.getJSONArray("fallback").getInt(0)
            if (index in 0 until legal.length()) ui = ui.copy(liveHint = Advice(index, emptyList()))
            return@send
        }
        hintJob = viewModelScope.launch(Dispatchers.Default) {
            val worker = coroutineContext.job
            val hint = ai.review(board.eventsFor(0), legal) { worker.isActive }
            ensureActive()
            send result@{
                if (hintJob !== worker || worker.isCancelled || ui.board !== board ||
                    ui.assist != AssistMode.Hint || ui.viewing || ui.library != null ||
                    ui.error != null || ui.working) return@result
                if (hint.index in 0 until legal.length()) {
                    if (hint.error == null && hint.candidates.isNotEmpty()) analyzed[ui.id to ui.step] = hint
                    ui = ui.copy(liveHint = hint)
                } else ui = ui.copy(notice = "本手暂时无法给出提示")
            }
        }
    }

    fun pauseSuggestion(board: JSONObject) = send {
        if (ui.board === board) cancelHint()
    }

    // Capture the step on tap. A pending Miai decision may commit before the
    // mailbox reaches this message. Never move a bookmark to a later choice.
    fun markAuto(gameId: Long, target: MarkTarget) = send {
        if (gameId != ui.id || ui.viewing || ui.library != null || ui.lanPaused) return@send
        if (target.step == ui.step && ui.board?.needsPlayer() == true) {
            val marked = !ui.marked
            markLive(gameId, target.step, marked)
            ui = ui.copy(marked = marked)
        } else {
            val previous = ui.lastChoice?.takeIf { it.step == target.step } ?: return@send
            markLive(gameId, previous.step, !previous.marked)
            ui = ui.copy(lastChoice = previous.copy(marked = !previous.marked))
        }
    }

    fun mark(board: JSONObject) = send {
        if (board !== ui.visible || ui.library != null || ui.lanPaused || (ui.viewing && !ui.atDecision)) return@send
        val review = ui.review
        if (review == null) {
            if (!board.needsPlayer() || ui.auto) return@send
            val marked = !ui.marked
            markLive(ui.id, ui.step, marked)
            ui = ui.copy(marked = marked)
        } else {
            val item = review.current
            journal.bookmark(review.game, item.step, !item.marked)
            val updated = review.decisions.toMutableList()
            updated[review.index] = item.copy(marked = !item.marked)
            val last = ui.lastChoice
            ui = ui.copy(review = review.copy(decisions = updated),
                replay = ui.replay?.copy(decisions = updated, playing = false),
                lastChoice = if (review.game == ui.id && last != null && item.step == last.step)
                    last.copy(marked = !item.marked) else last)
        }
    }

    // Network inputs, JNI and Room all run on the same command queue.
    internal fun rooms() = send {
        if (!ui.working && ui.lanSeat == null && lobby.value == null) lan.search()
    }
    internal fun cancelRooms() = send { if (lobby.value != null) lan.close() }
    internal fun leaveRoom() = send { if (lobby.value != null) lan.search() }
    internal fun refreshRooms() = send { lan.refresh() }
    internal fun joinRoom(room: LanRoom) = send { lan.join(room) }
    internal fun createRoom(south: Boolean) = send { lan.create(south, ui.simple) }
    internal fun toggleAi(seat: Int) = send { lan.toggle(seat) }

    internal fun replaceWithAi(seat: Int) = send {
        if (ui.lanSeat != 0 || seat !in ui.missingSeats || !lan.replaceWithAi(seat)) return@send
        linkChanged()
    }

    internal fun detach() = send {
        if ((ui.lanSeat ?: 0) == 0 || !lan.detach()) return@send
        linkChanged(detached = true)
    }

    internal fun reconnect() = send {
        if ((ui.lanSeat ?: 0) == 0 || !ui.lanPaused || ui.rejected) return@send
        lan.retry()
        linkChanged(detached = false)
    }

    internal fun simulateDrop() = send {
        if (BuildConfig.DEBUG && fixture != null && (ui.lanSeat ?: 0) != 0) lan.simulateDrop()
    }

    internal fun startRoom(reuse: Boolean) = send {
        if (ui.working) return@send
        val room = lan.start() ?: return@send
        beforeVisit = null
        guestChoices.clear()
        guestMarks.clear()
        if (room.humans.size == 1) {
            lan.close()
            if (!reuse || ui.step != 0 || ui.board?.optBoolean("south") != room.south) {
                loadGame(ui.simple, fresh = true, south = room.south)
            }
            return@send
        }
        // A shared match gets its own journal entry, even when a warm deal
        // exists. Never disclose a shuffle that was already played locally.
        turn = LanTurn()
        reachDiscard = null
        loadGame(ui.simple, fresh = true, south = room.south, humans = room.mask())
        ui = ui.copy(lanSeat = 0, board = live.forPlayer().put("humanSeats", room.mask()))
        lan.publish(rules, 0)
    }

    internal fun leaveMatch() = send {
        val active = ui.lanSeat != null
        leaveTable()
        if (active) ui = ui.copy(returnHome = true)
    }
    internal fun enteredHome() = send { if (ui.returnHome) ui = ui.copy(returnHome = false) }

    private fun leaveTable() {
        lan.close()
        cancelHint()
        turn = LanTurn()
        reachDiscard = null
        if (beforeVisit != null) endVisit(null)
        else if (ui.lanSeat != null) {
            ui = ui.offline().copy(board = live.forPlayer(),
                assist = AssistMode.Off, liveHint = null)
        }
    }

    private fun PlayState.offline() = copy(lanSeat = null, submitted = false, lanPaused = false,
        missingSeats = emptySet(), reconnecting = false, rejected = false, detached = false)

    private fun endVisit(message: String?) {
        val (old, snapshot) = beforeVisit ?: return
        returnFile?.clear()
        beforeVisit = null
        guestChoices.clear()
        guestMarks.clear()
        live = snapshot
        // Keep settings changed during the visit without replacing local progress.
        ui = old.copy(fast = ui.fast, accelerated = ui.accelerated, feedback = ui.feedback,
            motion = ui.motion, sound = ui.sound, buttonSounds = ui.buttonSounds, dropTone = ui.dropTone,
            tableVolume = ui.tableVolume, voiceVolume = ui.voiceVolume, musicVolume = ui.musicVolume,
            tableRestore = ui.tableRestore, musicRestore = ui.musicRestore, voiceRestore = ui.voiceRestore,
            readingMode = ui.readingMode, actorReading = ui.actorReading, voiceCast = ui.voiceCast,
            customCast = ui.customCast, notice = message, assist = AssistMode.Off, liveHint = null,
            returnHome = true)
    }

    private suspend fun linkChanged(detached: Boolean = ui.detached) {
        val seat = ui.lanSeat ?: return
        val room = lan.table ?: return
        if (lan.rejected) returnFile?.clear()
        val paused = lan.paused
        val resumed = ui.lanPaused && !paused
        if (paused) cancelHint()
        val mask = room.mask()
        val board = ui.board?.let {
            if (it.optInt("humanSeats") == mask) it else it.forPlayer().put("humanSeats", mask)
        }
        // A response may already be queued at the host. Keep both the action
        // batch and the identical local hand until the authority advances.
        ui = ui.copy(board = board, lanPaused = paused, missingSeats = lan.offline.toSet(),
            reconnecting = lan.reconnecting, rejected = lan.rejected, detached = paused && detached,
            resumeSerial = ui.resumeSerial + if (resumed) 1 else 0)
        if (!paused) {
            if (seat == 0) finishTurn()
            else if (!ui.submitted) followReach()
        }
    }

    private suspend fun markLive(id: Long, step: Int, marked: Boolean) {
        if ((ui.lanSeat ?: 0) == 0) journal.bookmark(id, step, marked)
        else {
            if (marked) guestMarks.add(step) else guestMarks.remove(step)
            checkpoint()
        }
    }

    private suspend fun guestFrame(room: LanTable, frame: LanFrame) {
        cancelHint()
        if (ui.lanSeat != room.seat) {
            if (!::live.isInitialized || ui.error != null) {
                lan.search("请先恢复本机对局，再加入房间")
                return
            }
            if (beforeVisit == null) beforeVisit = ui to live
            if (!frame.resync) {
                reachDiscard = null
                guestChoices.clear()
                guestMarks.clear()
            }
            ui = ui.copy(id = -100L, step = 0, board = null, parentId = null, parentDone = false,
                forkStep = null, hasDecisions = false, lastChoice = null, marked = false,
                assist = AssistMode.Off, assisted = false, lanSeat = room.seat, guestOpponentSimple = room.simple,
                error = null, notice = null)
        }
        val previous = ui.board
        val own = previous != null && ui.step < frame.step && previous.needsPlayer()
        val last = when {
            previous == null -> ui.lastChoice
            previous.settled() -> null
            own -> MarkTarget(ui.step, ui.marked)
            else -> ui.lastChoice
        }
        live = frame.board
        ui = ui.copy(board = live.forPlayer(), step = frame.step, marked = frame.step in guestMarks,
            lastChoice = last, submitted = frame.submitted, liveHint = null,
            hasDecisions = ui.hasDecisions || own || (frame.resync && guestChoices.keys.any { it < frame.step }),
            assist = if (ui.auto && live.settled()) AssistMode.Off else ui.assist)
        if (frame.archive != null) {
            lan.close()
            ui = ui.copy(working = true)
            val rows = frame.archive.getJSONArray("history")
            require(rows.length() in 1..3000)
            val history = List(rows.length()) { i ->
                val row = rows.getJSONArray(i)
                require(row.length() == 4 || row.length() == 0)
                List(row.length()) { row.get(it) as Int }
            }
            val id = journal.saveGuest(frame.archive.getString("seed").toLong(), history,
                room.south, room.seat, room.simple, ui.assisted, guestMarks, guestChoices, room.mask())
            returnFile?.clear()
            ui = ui.offline().copy(id = id, working = false)
        } else {
            if (frame.step == 0 || frame.resync) checkpoint()
            followReach()
        }
    }

    private fun manualBatch(choice: Int): List<Int> = List(4) { seat ->
        when {
            seat == 0 -> choice
            ui.lanSeat != 0 -> -1
            lan.table?.seats?.get(seat) == LanSeat.Human && live.needsPlayer(seat) -> LanTurn.WAITING
            else -> decide(seat)
        }
    }

    private suspend fun submit(batch: List<Int>, record: Boolean) {
        when (ui.lanSeat) {
            null -> commit(batch, record)
            0 -> {
                turn.submit(batch)
                finishTurn()
            }
            else -> {
                val choice = batch.firstOrNull() ?: -1
                if (record) guestChoices[ui.step] = choice
                checkpoint(choice)
                lan.move(ui.step, choice)
                ui = ui.copy(submitted = true, liveHint = null)
            }
        }
    }

    private suspend fun remoteChoice(seat: Int, step: Int, choice: Int) {
        if (ui.lanSeat != 0 || step != ui.step || lan.table?.seats?.get(seat) != LanSeat.Human) return
        // A packet already in flight when a different seat dropped is still
        // a valid choice. Store it once, but never step a paused table.
        if (turn.answer(seat, choice, live)) finishTurn()
    }

    private suspend fun finishTurn() {
        if (!turn.submitted || ui.lanPaused || lan.paused) return
        val room = checkNotNull(lan.table)
        val batch = turn.batch(live, room.humans) { decide(it) }
        if (batch == null) {
            ui = ui.copy(submitted = true, liveHint = null)
            return
        }
        turn = LanTurn()
        commit(batch, record = live.needsPlayer())
        val done = live.getBoolean("done")
        lan.publish(rules, ui.step, if (done) checkNotNull(journal.load(ui.id)) else null)
        if (done) {
            ui = ui.offline()
            // A connection can drop after the winning choice but before
            // delivery of the final score and archive. Allow a short retry
            // window for that room only, without delaying the result screen.
            val id = room.id
            viewModelScope.launch {
                delay(120_000)
                send { if (lan.table?.id == id) lan.close() }
            }
        } else followReach()
    }

    // A riichi declaration and its selected discard are separate engine
    // actions. Resolve the slot against the second authoritative offer.
    private suspend fun followReach() {
        val slot = reachDiscard ?: return
        if (ui.lanPaused || lan.paused || ui.submitted) return
        reachDiscard = null
        if (live.settled() || !live.getJSONArray("players").getJSONObject(0).optBoolean("stage")) return
        val actions = live.actions()
        val index = (0 until actions.length()).firstOrNull { i ->
            val action = actions.getJSONObject(i)
            action.optString("type") == "dahai" && action.optInt("index", -1) == slot
        } ?: return
        submit(manualBatch(index), record = true)
    }

    // Only true choices require network evaluation. A response window is one
    // batch even when multiple opponents could call the same discard.
    private fun decide(seat: Int, snapshot: JSONObject = live, simple: Boolean = ui.simple,
                       active: (() -> Boolean)? = null,
                       rememberOwn: ((Advice) -> Unit)? = null): Int {
        val legal = snapshot.actions(seat)
        if (legal.length() == 0) return -1
        if (legal.length() == 1) return 0
        if (simple) return snapshot.getJSONArray("fallback").getInt(seat)
        val reply = ai.choose(seat, snapshot.eventsFor(seat), legal, active)
        if (reply.index !in 0 until legal.length()) {
            throw ModelError(reply.error ?: "Miai 未返回合法动作")
        }
        if (seat == 0 && reply.error == null && reply.candidates.isNotEmpty()) rememberOwn?.invoke(reply)
        return reply.index
    }

    private fun cancelHint() {
        hintJob?.cancel()
        hintJob = null
    }

    // There is no speculation about the player's future discard here. Only
    // catch up on events each opponent has *already* seen. The public board
    // stays masked, and the actual decision still requires its new events.
    internal suspend fun warmOpponents(board: JSONObject) = withContext(Dispatchers.Default) {
        val worker = currentCoroutineContext().job
        fun current(): Boolean {
            val table = ui
            return worker.isActive && table.board === board && !table.working && table.accelerated &&
                !table.simple && !table.auto && !table.viewing && table.library == null && table.error == null
        }
        if (ui.lanSeat != null || !current() || board.settled() || !board.needsPlayer() || ai.activeThreads() == 0) return@withContext
        val seats = suspendCancellableCoroutine<List<JSONArray>> { request ->
            send {
                if (request.isActive) request.resume(if (current()) (1..3).map(live::eventsFor) else emptyList())
            }
        }
        for ((index, history) in seats.withIndex()) {
            if (ai.prime(index + 1, history, active = ::current) < 0) break
        }
    }

    // Evaluate only the current, already visible decision while tiles move.
    // The lifecycle-bound timer in the UI alone may request a commit. Pausing,
    // reviewing or changing games can never turn a prediction into a move.
    internal suspend fun runTurn(board: JSONObject, pauseMs: Long, expectedAuto: Boolean) {
        val human = board.needsPlayer()
        val guest = (ui.lanSeat ?: 0) != 0
        val humans = board.optInt("humanSeats", 0)
        val serial = ui.resumeSerial
        if (board.settled() || (human && !expectedAuto) || (guest && !human) ||
            ui.submitted || ui.lanPaused) return
        fun current(): Boolean {
            val table = ui
            return table.board === board && table.error == null && !table.viewing &&
                table.library == null && !table.working && !table.submitted && table.auto == expectedAuto &&
                !table.lanPaused && table.resumeSerial == serial
        }
        val (snapshot, simple) = suspendCancellableCoroutine<Pair<JSONObject, Boolean>?> { request ->
            send {
                if (request.isActive) request.resume(if (current()) live to ui.simple else null)
            }
        } ?: return
        // Let the user take over even when a cold prediction takes longer
        // than the animation. Never await a running prediction in the mailbox.
        val answer = coroutineScope {
            val work = async(Dispatchers.Default) {
                val worker = coroutineContext.job
                runCatching {
                    if (fixture != null) fixtureBeforePrediction?.invoke()
                    var own: Advice? = null
                    val active = { worker.isActive && current() }
                    val choices = List(4) { seat ->
                        ensureActive()
                        when {
                            guest && seat > 0 -> -1
                            seat > 0 && humans and (1 shl seat) != 0 && snapshot.needsPlayer(seat) -> LanTurn.WAITING
                            else -> decide(seat, snapshot, simple, active) { own = it }
                        }
                    }
                    Prediction(choices, own)
                }
            }
            // For a quick manual discard, use only unused animation time
            // *after* the opponents have chosen. Reserve the final part of
            // the timer for the last native slice and the next foreground turn.
            val budget = pauseMs - if (ui.accelerated) 60L else 110L
            val spare = if (outstanding == ui.id && !human && !simple && !ui.assisted && budget >= 45L) {
                launch(Dispatchers.Default) {
                    withTimeoutOrNull(budget) {
                        if (work.await().isSuccess && current()) countLive(board)
                    }
                }
            } else null
            delay(pauseMs)
            work.await().also { spare?.cancel() }
        }
        if (answer.exceptionOrNull() is CancellationException) return
        // Keep the lifecycle cancellation gate open until the queued command
        // starts. Once accepted, the durable commit itself must finish.
        suspendCancellableCoroutine<Unit> { request ->
            send {
                try {
                    if (!request.isActive || !current()) return@send
                    val prediction = answer.getOrThrow()
                    val key = ui.id to ui.step
                    ui = ui.copy(working = true)
                    submit(prediction.choices, record = human)
                    if (human) prediction.own?.let { analyzed[key] = it }
                    ui = ui.copy(working = false)
                } finally {
                    request.resume(Unit)
                }
            }
        }
    }

    private suspend fun commit(batch: List<Int>, record: Boolean) {
        val before = live
        val after = rules.advance(batch)
        val chosen = if (record) batch[0] else -1
        // A failed write blocks the mailbox's next turn. Restore reconstructs
        // the last committed table before the next advance.
        val agreement = if (record && !ui.assisted && ui.parentId == null) {
            ui.board?.let { counts.ready(ui.id, Decision(ui.step, it, chosen, ui.marked)) }
        } else null
        journal.commit(ui.id, ui.step, batch, before, chosen, ui.marked, after.getBoolean("done"), after, agreement)
        if (record && !ui.assisted && ui.parentId == null && agreement == null) outstanding = ui.id
        live = after
        val board = after.forPlayer()
        if (ui.lanSeat == 0) board.put("humanSeats", checkNotNull(lan.table).mask())
        ui = ui.copy(step = ui.step + 1, board = board, marked = false, submitted = false,
            lastChoice = when {
                before.settled() -> null
                record -> MarkTarget(ui.step, ui.marked)
                else -> ui.lastChoice
            },
            hasDecisions = ui.hasDecisions || record, liveHint = null,
            assist = if (ui.auto && after.settled()) AssistMode.Off else ui.assist)
    }

    fun play(board: JSONObject, choice: Int, reachSlot: Int? = null) = send {
        if (ui.error != null || board !== ui.board || ui.viewing || ui.library != null ||
            board.settled()) return@send
        if (ui.lanPaused || ui.submitted || !board.needsPlayer() || ui.auto ||
            choice !in 0 until live.actions().length()) return@send
        ui = ui.copy(working = true)
        cancelHint()
        if (ui.lanSeat != null) {
            reachDiscard = reachSlot
            submit(manualBatch(choice), record = true)
            ui = ui.copy(working = false)
            return@send
        }
        commit(List(4) { seat -> if (seat == 0) choice else decide(seat) }, record = true)
        if (reachSlot != null && !live.settled()) {
            // The actual declaration and its discard are separately resumable.
            val actions = live.actions()
            val index = (0 until actions.length()).first { i ->
                val a = actions.getJSONObject(i)
                a.optString("type") == "dahai" && a.optInt("index", -1) == reachSlot
            }
            commit(List(4) { if (it == 0) index else decide(it) }, record = true)
        }
        ui = ui.copy(working = false)
    }

    fun next(board: JSONObject) = send {
        if (board !== ui.board || ui.viewing || ui.library != null || ui.error != null ||
            ui.lanPaused || ui.submitted || !live.settled() || live.getBoolean("done")) return@send
        ui = ui.copy(working = true)
        submit(emptyList(), record = false)
        ui = ui.copy(working = false)
    }

    private fun closeTape() {
        tape?.close()
        tape = null
    }

    // A broken historical game is local to the library. Do not replace the live
    // engine or strand its owner at a fatal error screen when loading it fails.
    private fun browse(block: suspend () -> Unit) {
        val from = ui
        send {
            // Navigation may spend time in Room/JNI. Ignore another tap from
            // the old screen before it can dismiss a notice or stop autoplay.
            if (ui.lanSeat != null || ui.error != null || from.id != ui.id || from.library !== ui.library ||
                from.forkComparison !== ui.forkComparison ||
                from.review?.current?.board !== ui.review?.current?.board ||
                from.replay?.frame !== ui.replay?.frame) return@send
            openHistory(block)
        }
    }

    private suspend fun openHistory(block: suspend () -> Unit) {
        cancelAnalysis()
        cancelHint()
        ui = ui.copy(assist = if (ui.auto) AssistMode.Off else ui.assist, liveHint = null,
            working = true, notice = null, review = ui.review?.paused())
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w("RiichiMatch", "Could not open game record", e)
            ui = ui.copy(notice = if (e is IllegalStateException && (e.message?.firstOrNull()?.code ?: 0) in 0x4e00..0x9fff)
                e.message else "牌谱无法读取，原对局已保留", replay = ui.replay?.copy(playing = false))
        } finally {
            ui = ui.copy(working = false)
        }
    }

    fun dismissNotice() = send { ui = ui.copy(notice = null) }

    fun library() = browse {
        val games = journal.archive()
        closeTape()
        ui = ui.copy(library = games, viaLibrary = true, replay = null, review = null)
    }

    // These workers are scoped to the foreground lobby or an idle table.
    // The chart itself only observes the latest aggregate, even on a cold launch.
    internal suspend fun prepareArchive() = counts.archive(ui.id)

    internal suspend fun discardStatistics() = counts.discard()

    internal suspend fun countLive(board: JSONObject) {
        val current = ui
        if (current.board !== board || current.working || current.viewing || current.id <= 0 ||
            current.assisted || current.parentId != null || current.forkStep != null ||
            current.library != null || current.error != null) return
        val complete = counts.live(current.id, current.step, board.takeIf { !it.settled() && it.needsPlayer() })
        if (complete && ui.board === board && !ui.working) outstanding = null
    }

    private suspend fun statisticsAdvice(d: Decision): Advice {
        val worker = currentCoroutineContext().job
        worker.ensureActive()
        // Simple opponents can be used on devices where the model failed.
        // Keep every hand statistic independent of model availability.
        if (ui.simple && (fixtureModelFailure != null || ai.init(ui.accelerated) != null)) {
            return Advice(-1, emptyList(), "Miai 暂不可用")
        }
        return cachedAdvice(d, reviewCache) {
            ai.statistics(d.board.eventsFor(0), d.board.actions()) { worker.isActive }
        }
    }

    // Only the requesting row changes. The library itself retains its
    // identity so a repair cannot invalidate a simultaneous navigation tap.
    internal suspend fun visibleScores(entry: LogEntry): LogEntry = suspendCancellableCoroutine { request ->
        send {
            if (!request.isActive) return@send
            val refreshed = if (ui.library?.any { it === entry } == true) {
                try {
                    journal.visibleScores(entry)
                } catch (_: android.database.SQLException) {
                    entry
                }
            } else entry
            request.resume(refreshed)
        }
    }

    fun compareFork(id: Long) = browse {
        if (ui.forkComparison != null || ui.library?.any { it.id == id } != true) return@browse
        val comparison = journal.compareFork(id)
        ui = ui.copy(forkComparison = comparison)
    }

    fun closeComparison() = send {
        if (ui.library != null) ui = ui.copy(forkComparison = null)
    }

    fun review(id: Long) = openReview(id, fromResult = false)

    fun reviewAt(id: Long, step: Int) = openReview(id, fromResult = false, step = step)

    fun reviewLastHand() = openReview(ui.id, fromResult = true)

    fun exampleReview() = openReview(EXAMPLE_ID, fromResult = false, exampleStart = true)

    private fun openReview(
        id: Long, fromResult: Boolean, step: Int? = null, exampleStart: Boolean = false
    ) = browse {
        if (exampleStart) {
            // The lobby can open practice directly, or via its library.
            if (ui.viewing || ui.forkComparison != null) return@browse
            journal.ensureExample()
        }
        val items = ui.replay?.takeIf { it.game == id }?.decisions ?: journal.decisions(id)
        check(items.isNotEmpty()) { "还没有可复盘的选择" }
        val latestMark = items.indexOfLast { it.marked }
        // A bookmark in an earlier hand must not override the result the
        // player just tapped. The game library still opens at the last mark.
        val sameHand = if (id == ui.id && live.settled()) {
            items.indexOfFirst { d ->
                listOf("wind", "kyoku", "honba").all { d.board.getInt(it) == live.getInt(it) }
            }
        } else -1
        val first = when {
            // Revisit the same open question even if a player edited the bookmarks.
            exampleStart -> minOf(4, items.lastIndex)
            step != null -> items.indexOfFirst { it.step == step }
            fromResult && sameHand >= 0 -> maxOf(sameHand, latestMark)
            latestMark >= 0 -> latestMark
            else -> maxOf(0, sameHand)
        }
        if (first < 0) return@browse
        val compatible = ui.library?.firstOrNull { it.id == id }?.compatible ?: true
        if (compatible) {
            val active = ui.replay?.takeIf { it.game == id }
            if (active != null) showFrame(active, items[first].step, false)
            else viewReplay(checkNotNull(journal.load(id)) { "未找到这场对局" },
                items[first].step, details = false, items = items)
        } else {
            // Old command formats cannot be replayed. Their masked decisions
            // remain readable with the same hint switch and no new recording.
            closeTape()
            val review = Review(id, items, first, compatible = false)
            ui = ui.copy(replay = null, library = null, review = position(review, first, ui.reviewHints))
        }
    }

    fun replay(id: Long) = replayAt(id, 0)

    fun replayLastHand() = openReplay(ui.id, null)

    fun replayAt(id: Long, step: Int) = openReplay(id, step)

    private fun openReplay(id: Long, requested: Int?, details: Boolean = false) = browse {
        viewReplay(checkNotNull(journal.load(id)) { "未找到这场对局" }, requested, details)
    }

    private suspend fun viewReplay(save: Save, requested: Int?, details: Boolean, items: List<Decision>? = null) {
        val id = save.id
        val hands = buildList {
            add(0)
            save.history.forEachIndexed { index, batch -> if (batch.isEmpty()) add(index + 1) }
        }
        val step = requested ?: hands.last()
        if (step !in 0..save.history.size) return
        val decisions = items ?: ui.review?.takeIf { it.game == id }?.decisions ?: journal.decisions(id)
        val examplePrefix = journal.examplePrefix(save)
        val viewer = ReplayTape(save)
        val start = try {
            viewer.frame(step)
        } catch (e: Throwable) {
            viewer.close()
            throw e
        }
        closeTape()
        tape = viewer
        val session = ReplayState(id, start, save.history.size, decisions, hands = hands, ended = save.done,
            details = details && start.board.settled(), simple = save.simple, examplePrefix = examplePrefix,
            pendingMark = save.marked, speed = playbackRate, stopAtDecision = stopAtDecision)
        updateSession(session)
    }

    private fun position(r: Review, index: Int, show: Boolean, answer: Advice? = null): Review {
        val decision = r.decisions[index]
        val known = if (show) answer ?: analyzed[r.game to decision.step] ?:
            if (ui.simple) Advice(-1, emptyList(), "Miai 未加载") else null else null
        return r.atChoice(index, show, known)
    }

    // One transport owns both the moving table and the paused analysis. The
    // report may refer to a nearby turn, but only the exact turn may show hints.
    private fun updateSession(session: ReplayState, previous: Review? = ui.review, answer: Advice? = null) {
        cancelAnalysis()
        val index = session.contextIndex()
        val review = if (index == null) null else {
            val existing = previous?.takeIf { it.game == session.game && it.decisions === session.decisions }
                ?: Review(session.game, session.decisions, index)
            val show = ui.reviewHints && !session.playing && !session.details &&
                session.decisions[index].step == session.frame.step
            position(existing, index, show, answer)
        }
        ui = ui.copy(review = review, replay = session, library = null, notice = null)
    }

    private fun showFrame(session: ReplayState, step: Int, playing: Boolean, continuous: Boolean = false,
                          previous: Review? = ui.review, answer: Advice? = null, details: Boolean = false) {
        val viewer = tape ?: return
        val frame = try {
            viewer.frame(step)
        } catch (e: Exception) {
            Log.w("RiichiMatch", "Could not replay frame", e)
            ui = ui.copy(replay = session.copy(playing = false), notice = "无法还原这一步，原对局已保留")
            return
        }
        val result = details && frame.board.settled()
        updateSession(session.copy(frame = frame, playing = !result && playing && step < session.total,
            continuous = continuous, details = result, detailOrigin = if (result) session.frame.step else null,
            transportId = session.transportId + 1, cut = if (continuous) session.cut else session.cut + 1),
            previous, answer)
    }

    fun replaySeek(step: Int) = send {
        val session = ui.replay ?: return@send
        if (step !in 0..session.total || session.details || ui.review?.report != null) return@send
        showFrame(session, step, playing = false)
    }

    fun replayResultAt(step: Int) = send {
        val session = ui.replay ?: return@send
        if (step !in 0..session.total || session.details) return@send
        showFrame(session, step, playing = false, details = true)
    }

    fun replayDetails(visible: Boolean) {
        val from = ui.replay?.frame ?: return
        send {
            val session = ui.replay ?: return@send
            if (session.frame !== from || !from.board.settled()) return@send
            if (!visible && session.detailOrigin != null) {
                showFrame(session, session.detailOrigin, playing = false)
            } else updateSession(session.copy(playing = false, details = visible, detailOrigin = null))
        }
    }

    fun replayPlay(playing: Boolean) = send {
        val session = ui.replay ?: return@send
        if (session.details || ui.review?.report != null) return@send
        if (playing && session.frame.step == session.total) {
            // Rewinding crosses the opening decision. Do not show the
            // dealer's discard until the player explicitly continues.
            val pause = session.stopAtDecision && session.decisions.firstOrNull()?.step == 0
            showFrame(session, 0, playing = !pause)
        } else if (playing != session.playing) updateSession(session.copy(
            playing = playing, transportId = session.transportId + 1))
    }

    fun replaySpeed(speed: Float) = send {
        val session = ui.replay ?: return@send
        if (speed == .5f || speed == 1f || speed == 2f || speed == 4f) {
            playbackRate = speed
            if (speed != session.speed) ui = ui.copy(replay = session.copy(
                speed = speed, transportId = session.transportId + 1))
        }
    }

    fun replayDecisionStops(enabled: Boolean) = send {
        val session = ui.replay ?: return@send
        stopAtDecision = enabled
        if (session.stopAtDecision != enabled) ui = ui.copy(replay = session.copy(
            stopAtDecision = enabled, transportId = session.transportId + 1))
    }

    // Compare by identity. A delayed timer from before a pause, a speed change,
    // or even a rewind to the very same step can never move the new playhead.
    fun replayTick(expected: ReplayState) = send {
        if (ui.replay !== expected || !expected.playing || expected.frame.step >= expected.total) return@send
        val step = expected.frame.step + 1
        val pause = expected.stopAtDecision && expected.decisions.binarySearchBy(step) { it.step } >= 0
        showFrame(expected, step, playing = !pause, continuous = true)
    }

    fun closeReplay() = backToGame()

    fun resumeGame(id: Long) = browse { switchGame(id, null) }

    fun takeOver(gameId: Long, step: Int) {
        // A double tap can arrive after the branch has already become live.
        // Test the originating screen both at the tap and in the mailbox.
        val origin = ui.visible ?: return
        browse {
            if (origin !== ui.visible) return@browse
            val r = ui.review
            val p = ui.replay
            val exact = ui.atDecision && r?.game == gameId && r.compatible && r.current.step == step &&
                p?.game == gameId && p.frame.step == step
            if (exact) switchGame(gameId, step)
        }
    }

    private suspend fun switchGame(id: Long, step: Int?) {
        val save = checkNotNull(journal.load(id)) { "未找到这场对局" }
        // A finished parent can be opened directly from a branch, even
        // when the library isn't on screen. It must never become the live
        // save. Return to the fork on the tape, or to scores for 看结果.
        if (step == null && save.done) {
            val origin = ui.forkStep.takeIf { ui.library == null && ui.parentId == id }
            viewReplay(save, origin ?: save.history.size, details = origin == null)
            return
        }
        check(id != EXAMPLE_ID || save.done) { "示例牌谱不完整" }
        if (step != null && step !in save.history.indices) return
        val target = MatchRules()
        try {
            val end = target.open(save.seed, save.history, save.south, save.originSeat)
            check(end.getBoolean("done") == save.done) { "对局进度与记录不符" }
            val snapshot = if (step == null) end else target.open(save.seed, save.history.take(step), save.south, save.originSeat)
            val simple = if (step == null) save.simple else ui.simple || (save.simple && id != EXAMPLE_ID)
            if (!simple && ui.simple) ai.init(ui.accelerated)?.let { throw ModelError(it) }
            val safe = snapshot.forPlayer()
            val last = if (step == null) journal.lastDecision(id)
                else (ui.review?.decisions ?: ui.replay?.decisions.orEmpty()).lastOrNull { it.step < step }
            val marker = last?.takeIf { item ->
                listOf("wind", "kyoku", "honba").all { key -> item.board.optInt(key) == safe.optInt(key) }
            }?.let { MarkTarget(it.step, it.marked) }
            val parentDone = if (step == null) journal.finished(save.parentId) else save.done
            // This is the first write. On failure both the former live table
            // and the archive screen are intact, down to the original decision.
            val active = if (step == null) {
                journal.activate(id)
                save
            } else journal.fork(id, step, snapshot, simple = simple)
            val next = ui.copy(id = active.id, step = active.history.size, board = safe,
                parentId = active.parentId, parentDone = parentDone, forkStep = active.forkStep,
                guestOpponentSimple = null, marked = active.marked, lastChoice = marker, hasDecisions = last != null,
                review = null, replay = null, library = null, viaLibrary = false, forkComparison = null,
                assist = AssistMode.Off, assisted = active.assisted, liveHint = null, simple = simple, error = null,
                notice = if (step != null) BRANCH_CREATED else null)
            val old = rules
            beforeVisit = null
            rules = target
            live = snapshot
            ui = next
            old.close()
            closeTape()
        } finally {
            if (target !== rules) target.close()
        }
    }

    // A completed worker may still have a result queued in the mailbox.
    // Invalidate its identity as well as cancelling any outstanding JNI work.
    private fun cancelAnalysis() {
        analysis?.cancel()
        analysis = null
        analysisBoard = null
    }

    private fun Review.paused() = copy(
        report = report?.let { if (it.running) it.copy(running = false) else it },
        stats = stats?.running(false), search = null)

    private fun Review.withAnswer(answer: Advice): Review {
        if (!hintsVisible) return this
        return copy(advice = answer, stats = stats?.record(index, current.agreement(answer)))
    }

    private fun selectDecision(review: Review, index: Int, answer: Advice? = null) {
        val session = ui.replay
        if (session != null) {
            showFrame(session, review.decisions[index].step, playing = false, previous = review, answer = answer)
        } else {
            cancelAnalysis()
            ui = ui.copy(review = position(review, index, ui.reviewHints, answer), notice = null)
        }
    }

    // Per-review display preference, independent from live assistance.
    // Switching it off removes the analysis from the UI immediately. A
    // worker that was already running must not reattach it on completion.
    fun reviewHints(enabled: Boolean) = send {
        if (!ui.viewing || ui.reviewHints == enabled || ui.replay?.details == true) return@send
        val r = ui.review
        if (r?.report != null || r?.search != null) return@send
        cancelAnalysis()
        val session = ui.replay
        val stopped = session?.let {
            if (enabled && it.playing) it.copy(playing = false, transportId = it.transportId + 1) else it
        }
        val turn = r?.let { position(it, it.index, enabled && ui.atDecision) }
        ui = ui.copy(reviewHints = enabled, review = turn, replay = stopped)
        if (turn?.hintsVisible == true && turn.advice == null && !ui.simple) analyze(turn)
        if (!testing) options.edit { it[reviewHintsKey] = enabled }
    }

    fun seek(index: Int) = send {
        val r = ui.review ?: return@send
        if (r.report != null) return@send
        if (index in r.decisions.indices) selectDecision(r, index)
    }

    fun warmReview(board: JSONObject) = send {
        val r = ui.review ?: return@send
        if (ui.simple || !ui.atDecision || !r.hintsVisible || r.report != null ||
            (ui.visible !== board && r.current.board !== board) || r.advice != null ||
            r.search != null || r.stats?.running == true) return@send
        val cached = analyzed[r.game to r.current.step]
        if (cached == null) analyze(r)
        else ui = ui.copy(review = r.withAnswer(cached))
    }

    fun pauseReview() = send {
        cancelAnalysis()
        val r = ui.review ?: return@send
        ui = ui.copy(review = r.paused())
    }

    // Only the mailbox touches the access-ordered map. Workers receive a
    // snapshot and fall back to the disk cache and then the local model.
    private fun Review.localAnswers(indices: Iterable<Int>) = indices.mapNotNull { i ->
        val d = decisions[i]
        analyzed[game to d.step]?.takeIf { d.agreement(it) != Agreement.Failed }?.let { i to it }
    }.toMap()

    fun runStats(board: JSONObject) = send {
        val r = ui.review ?: return@send
        if (ui.simple || !r.compatible || (ui.visible !== board && r.current.board !== board) || r.report != null ||
            r.search != null || r.stats?.running == true) return@send
        val stats = r.statistics()
        val todo = stats.outcomes.indices.filter { stats.outcomes[it] == null || stats.outcomes[it] == Agreement.Failed }
        if (todo.isEmpty()) return@send
        scan(r.copy(stats = stats.restarting()), todo)
    }

    private fun noDifference(direction: Int) = when (direction) {
        -1 -> "前面没有其他分歧"
        1 -> "后面没有其他分歧"
        else -> "从这一手起没有分歧"
    }

    fun findDifference(board: JSONObject, direction: Int) = send {
        val r = ui.review ?: return@send
        if (ui.simple || !r.compatible || (ui.visible !== board && r.current.board !== board) || r.report != null ||
            r.search != null || r.stats?.running == true || direction !in -1..1) return@send
        val path = r.decisions.searchFrom(ui.replay?.frame?.step ?: r.current.step, direction).toList()
        if (path.isEmpty()) {
            ui = ui.copy(notice = noDifference(direction))
            return@send
        }
        scan(r.copy(stats = r.statistics(), search = DifferenceSearch(direction, path.size)), path)
    }

    fun openReport(board: JSONObject) = send {
        val r = ui.review ?: return@send
        if (r.report != null || (ui.visible !== board && r.current.board !== board) || ui.simple ||
            !r.compatible || ui.replay?.inCurrentHand(r.current) == false) return@send
        cancelAnalysis()
        val range = r.thisHand()
        val cached = r.localAnswers(range)
        var stats = r.statistics().running(false)
        for ((i, answer) in cached) stats = stats.record(i, r.decisions[i].agreement(answer))
        ui = ui.copy(review = r.copy(report = HandReport(range.first, range.last, cached),
            stats = stats, search = null))
    }

    // One isolated review cursor advances in order. Closing the report, leaving
    // the foreground and changing tables all cancel the same job. A completed
    // row is reusable if the user turns hints on later.
    fun runReport(board: JSONObject, retry: Boolean = false) = send {
        val r = ui.review ?: return@send
        val report = r.report ?: return@send
        if (ui.simple || !r.compatible || (ui.visible !== board && r.current.board !== board) || report.running) return@send
        val todo = (report.start..report.end).filter { i ->
            val answer = report.answers[i]
            answer == null || (retry && r.decisions[i].matchesAdvice(answer) == null)
        }
        if (todo.isEmpty()) return@send
        val kept = report.answers.filterKeys { it !in todo }
        var stats = r.statistics()
        for (i in todo) if (stats.outcomes[i] == Agreement.Failed) stats = stats.record(i, null)
        scan(r.copy(report = report.copy(answers = kept, running = true), stats = stats), todo)
    }

    // The same cancellable cursor serves the hand report, full directory
    // and nearest-difference search. A gap before a cached difference must
    // be resolved first, or we could silently skip the true nearest choice.
    private fun scan(start: Review, path: List<Int>) {
        cancelAnalysis()
        ui = ui.copy(review = start, notice = null)
        val cached = start.localAnswers(path)
        val search = start.search
        analysis = viewModelScope.launch(Dispatchers.Default) {
            val worker = coroutineContext.job
            for ((position, index) in path.withIndex()) {
                ensureActive()
                val d = start.decisions[index]
                val known = start.knownComparison(index)
                val answer = if (known == null) cached[index] ?: reviewAdvice(d) else null
                val result = known ?: d.agreement(checkNotNull(answer))
                val finished = position == path.lastIndex ||
                    (search != null && (result.different || result == Agreement.Failed))
                ensureActive()
                send complete@{
                    if (analysis !== worker || worker.isCancelled) return@complete
                    val current = ui.review ?: return@complete
                    if (current.current.board !== start.current.board) return@complete
                    if (answer != null && result != Agreement.Failed) analyzed[start.game to d.step] = answer
                    val stats = current.statistics().record(index, result).running(!finished && start.stats?.running == true)
                    val report = current.report?.let {
                        it.copy(answers = it.answers + (index to checkNotNull(answer)), running = !finished)
                    }
                    // Only update the active frame if hints are still visible.
                    val pending = current.index == index && current.hintsVisible && current.advice == null
                    val updated = current.copy(stats = stats, report = report,
                        advice = if (pending) answer else current.advice,
                        search = if (finished) null else search?.copy(done = position + 1))
                    when {
                        search == null || !finished -> ui = ui.copy(review = updated)
                        result.different -> selectDecision(updated, index, answer)
                        result == Agreement.Failed -> ui = ui.copy(review = updated,
                            notice = "第 ${index + 1} 手暂未能分析，请重试")
                        else -> ui = ui.copy(review = updated, notice = noDifference(search.direction))
                    }
                }
                if (finished) break
            }
        }
    }

    fun closeReport() = send {
        val r = ui.review ?: return@send
        if (r.report == null) return@send
        cancelAnalysis()
        ui = ui.copy(review = r.copy(report = null))
    }

    fun reportJump(index: Int) = send {
        val r = ui.review ?: return@send
        val report = r.report ?: return@send
        if (index !in report.start..report.end) return@send
        val answer = report.answers[index]
        selectDecision(r, index, answer)
    }

    fun retryReview() = send {
        val r = ui.review ?: return@send
        if (!r.hintsVisible || !ui.atDecision || ui.simple || r.report != null || r.search != null ||
            r.stats?.running == true) return@send
        val previous = r.advice ?: return@send
        if (previous.error == null && previous.candidates.isNotEmpty()) return@send
        cancelAnalysis()
        ui = ui.copy(review = r.copy(advice = null))
        analyze(r)
    }

    private suspend fun cachedAdvice(d: Decision, memo: ReviewCache?, compute: suspend () -> Advice): Advice {
        if (memo != null) {
            val hit = withContext(Dispatchers.IO) { memo.get(d) }
            if (hit != null && d.agreement(hit) != Agreement.Failed) {
                if (BuildConfig.DEBUG && fixture != null) fixtureCacheHits++
                return hit
            }
        }
        currentCoroutineContext().ensureActive()
        val result = compute()
        currentCoroutineContext().ensureActive()
        if (memo != null && d.agreement(result) != Agreement.Failed) {
            withContext(Dispatchers.IO) { memo.put(d, result) }
        }
        return result
    }

    private suspend fun reviewAdvice(d: Decision, compatible: Boolean = true): Advice =
        cachedAdvice(d, reviewCache.takeIf { compatible }) {
            val worker = currentCoroutineContext().job
            try {
                ai.review(d.board.eventsFor(0), d.board.actions()) { worker.isActive }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.w("RiichiMatch", "Cannot analyze review decision", e)
                Advice(-1, emptyList(), "此手暂无法分析")
            }
        }

    private fun analyze(r: Review) {
        val board = r.current.board
        val key = r.game to r.current.step
        if (analysisBoard === board && analysis?.isActive == true) return
        cancelAnalysis()
        analysisBoard = board
        analysis = viewModelScope.launch(Dispatchers.Default) {
            // Replaying a late decision can take seconds. Keep navigation responsive
            // and never publish a result after a seek or switching hints off.
            val worker = coroutineContext.job
            val result = reviewAdvice(r.current, r.compatible)
            ensureActive()
            send {
                if (analysis !== worker || worker.isCancelled) return@send
                val outcome = r.current.agreement(result)
                if (outcome != Agreement.Failed) analyzed[key] = result
                val active = ui.review
                if (active != null && active.current.board === board && active.hintsVisible) {
                    ui = ui.copy(review = active.withAnswer(result))
                }
            }
        }
    }

    fun historyBack() {
        when {
            ui.review?.report != null -> closeReport()
            ui.replay?.details == true -> replayDetails(false)
            ui.viaLibrary && ui.viewing -> library()
            else -> backToGame()
        }
    }

    fun backToGame() = send {
        cancelAnalysis()
        closeTape()
        ui = ui.copy(library = null, viaLibrary = false, forkComparison = null,
            review = null, replay = null, notice = null)
    }
}
