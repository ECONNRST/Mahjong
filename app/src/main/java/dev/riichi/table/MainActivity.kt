package dev.riichi.table

import android.animation.ValueAnimator
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import org.json.JSONObject

internal val LocalTableMotion = staticCompositionLocalOf { true }

class MainActivity : ComponentActivity() {
    private val game by viewModels<Game>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideBars()
        Timber.prepare(resources)
        setContent { MatchScreen(game, ::finish) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun hideBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
private fun MatchScreen(game: Game, exit: () -> Unit) {
    // Keep the test viewport separate from the game. Changing the window
    // constraints must not change the owner of the live match or its clock.
    val fixture = if (BuildConfig.DEBUG) Game.fixtureAspect else 0f
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xff050e0c)), contentAlignment = Alignment.Center) {
        // Desktop and split-screen windows may ignore sensorLandscape.
        // Keep the whole board including hand targets in the visible area.
        val ratio = maxWidth.value / maxHeight.value
        val aspect = when {
            fixture > 0f -> fixture
            ratio < 4f / 3 -> 4f / 3
            ratio > 2.4f -> 2.4f
            else -> 0f
        }
        val viewport = if (aspect > 0f) Modifier.aspectRatio(aspect) else Modifier.fillMaxSize()
        BoxWithConstraints(viewport.background(Color(0xff0e2320))) {
            MatchRoute(game, exit)
        }
    }
}

@Composable
private fun BoxWithConstraintsScope.MatchRoute(game: Game, exit: () -> Unit) {
    // Subscribe inside the final viewport. An answer can arrive without
    // a layout change or any animation left to request a new frame.
    val state = game.state.collectAsStateWithLifecycle(context = Dispatchers.Main.immediate)
    if (BuildConfig.DEBUG && Game.fixtureDb != null) {
        DisposableEffect(state) {
            game.fixtureUiState = state
            onDispose { game.fixtureUiState = null }
        }
    }
    val ui = state.value
    val lifecycle = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
    val motion = remember(ui.motion, lifecycle) { ui.motion && ValueAnimator.areAnimatorsEnabled() }
    val sounds = rememberTableAudio()
    CompositionLocalProvider(LocalTableMotion provides motion, LocalTableAudio provides sounds) {
        MatchContent(game, ui, lifecycle, exit)
    }
}

@Composable
private fun BoxWithConstraintsScope.MatchContent(game: Game, ui: PlayState, lifecycle: Lifecycle.State, exit: () -> Unit) {
    val board = ui.visible
    val review = ui.review
    val replay = ui.replay
    // The lobby owns its return path through the library, replay and review.
    // A successful load, fresh game or fork changes the active journal id.
    // Keep that route intact until the transaction actually succeeds.
    var homeId by rememberSaveable { mutableLongStateOf(if (game.startAtHome) 0L else -1L) }
    var entered by rememberSaveable { mutableLongStateOf(-1L) }
    var requested by remember { mutableStateOf<OpenRequest?>(null) }
    var menuOpen by remember(ui.id) { mutableStateOf(false) }
    val lobby by game.lobby.collectAsStateWithLifecycle()
    val choosingMode = lobby != null
    var leaveForNew by rememberSaveable { mutableStateOf<Boolean?>(null) }
    fun newMatch() {
        if (ui.lanSeat != null) leaveForNew = true else game.rooms()
    }
    val fromHome = ui.returnHome || (ui.lanSeat == null && homeId >= 0L &&
        (homeId == 0L || ui.id == 0L || homeId == ui.id))
    val showHome = fromHome && !ui.viewing && ui.library == null
    val pristine = ui.step == 0 && !ui.hasDecisions && !ui.marked && !ui.assisted &&
        ui.parentId == null && entered != ui.id
    val menu = menuOpen && !ui.viewing && ui.library == null && !showHome
    val resultSelection = remember(ui.board) { SettlementSelection() }
    SideEffect {
        if (ui.returnHome) {
            homeId = ui.id
            menuOpen = false
            leaveForNew = null
            game.enteredHome()
        }
        if (ui.lanPaused) {
            menuOpen = false
            leaveForNew = null
        }
        if (ui.lanSeat != null) {
            homeId = -1L
            if (choosingMode) menuOpen = false
        }
        if (homeId == 0L && ui.id > 0L) homeId = ui.id
        if (!fromHome && ui.id > 0L) {
            if (homeId != -1L) homeId = -1L
            if (entered != ui.id) entered = ui.id
        }
    }
    fun resume(id: Long) {
        if (id == ui.id && ui.board?.optBoolean("done") == false) {
            menuOpen = false
            homeId = -1L
            if (ui.library != null || ui.viewing) game.backToGame()
        } else game.resumeGame(id)
    }
    if (BuildConfig.DEBUG && Game.fixtureDb != null) {
        SideEffect {
            game.fixtureVisibleReview = review?.let { "${it.index}/${it.hintsVisible}/${it.advice?.candidates?.size}" }
        }
    }
    var confirmBranch by remember(board, review?.game, replay?.game) { mutableStateOf(false) }
    var comparing by remember(board, review?.hintsVisible) { mutableStateOf<Int?>(null) }
    val replayDetails = replay?.details == true
    val libraryState = rememberSaveableStateHolder()
    LaunchedEffect(ui.viaLibrary) {
        if (!ui.viaLibrary) libraryState.removeState("library")
    }
    var backend by remember { mutableStateOf("") }
    var rendererFailure by remember { mutableStateOf<String?>(null) }
    var instance by remember { mutableIntStateOf(0) }
    var camera by remember(instance) { mutableStateOf<TableProjection?>(null) }
    var selected by remember(board, review?.hintsVisible) { mutableIntStateOf(-1) }
    var reach by remember(board, review?.hintsVisible) { mutableIntStateOf(-1) }
    val motion = LocalTableMotion.current
    val legacyRecord = review != null && replay == null
    val visibleTable = if (!ui.lanPaused && !showHome && !legacyRecord && ui.library == null && !menu && ui.error == null &&
        rendererFailure == null && !confirmBranch && !choosingMode) board else null
    val live = visibleTable.takeIf { replay == null }
    val fast = replay?.let { it.speed > 1f } ?: ui.fast
    val moving = motion && !legacyRecord && (replay == null || replay.continuous)
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val sounds = checkNotNull(LocalTableAudio.current)
    val menuAudio = ui.lanPaused || menu || showHome || choosingMode || ui.error != null || rendererFailure != null
    val beat = rememberTableBeat(sounds, visibleTable.takeIf { foreground }, ui, moving, menuAudio)
    val fresh = live != null && requested?.accepts(ui.id, ui.step, ui.parentId != null) == true
    val score = remember(ui.board, ui.id, ui.viewing, ui.library != null, showHome) {
        if (showHome) null else musicHand(ui)
    }
    val musicEnabled = ui.sound && ui.board != null && ui.error == null && rendererFailure == null &&
        (!BuildConfig.DEBUG || Game.fixtureDb == null || Game.fixtureMusic)
    val musicLevel = if (musicEnabled) game.musicPreview ?: ui.musicVolume else 0
    val musicScene = MusicScene(score, musicLevel, ui.lanPaused || menu || choosingMode || confirmBranch,
        ui.viewing || ui.library != null)
    SideEffect { sounds.music.scene(musicScene, fresh || beat.newHand) }
    // Latch on this visible transition only. Restoring the same deal,
    // unpausing, scrubbing or returning from settings stays still.
    var title by remember(beat) {
        mutableStateOf(if (foreground && live != null && motion && (fresh || beat.newHand))
            RoundTitle(live) else null)
    }
    SideEffect {
        if (fresh || ui.error != null) requested = null
    }
    if (title != null && fresh && foreground && !fast) {
        LaunchedEffect(beat) { sounds.openTable() }
    }
    // A rules snapshot can contain both a discard and the following draw.
    // Keep the previous public dial until the physical tile reaches the felt.
    val lastFrame = remember(ui.id, replay?.game) { arrayOfNulls<JSONObject>(1) }
    val priorBoard = remember(visibleTable) { lastFrame[0] }
    SideEffect { lastFrame[0] = visibleTable }
    val handMotion = remember(board, review?.hintsVisible, menu, ui.auto, ui.error, lifecycle, ui.lanPaused) {
        HandMotion()
    }
    val haptic = LocalHapticFeedback.current
    fun touch() {
        if (ui.feedback) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val ready = !showHome && !menu && !choosingMode && !confirmBranch && !replayDetails &&
        ui.library == null && ui.error == null && rendererFailure == null &&
        !ui.working && !ui.submitted && !ui.lanPaused && leaveForNew == null &&
        lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val canChoose = !ui.viewing && board != null && ready && !board.settled() && board.needsPlayer() && !ui.auto
    if (review != null) {
        val studying = review.search != null || review.stats?.running == true
        LaunchedEffect(board, ready, review.report != null, studying, review.hintsVisible, replay?.playing) {
            if (ready && board != null) {
                if (review.report != null) game.runReport(board)
                else if (!studying && ui.atDecision && review.hintsVisible && replay?.playing != true) {
                    // Coalesce rapid seeks without delaying explicit switch-on.
                    delay(70)
                    game.warmReview(board)
                }
            } else game.pauseReview()
        }
    }
    BackHandler(enabled = !showHome || ui.error != null || rendererFailure != null) {
        sounds.button(ButtonSound.Back)
        when {
            ui.error != null || rendererFailure != null -> exit()
            confirmBranch -> confirmBranch = false
            review?.report != null -> game.closeReport()
            replayDetails -> { sounds.stopReading(); game.replayDetails(false) }
            comparing != null -> comparing = null
            menu -> menuOpen = false
            ui.library != null -> game.backToGame()
            selected >= 0 -> selected = -1
            reach >= 0 -> reach = -1
            ui.viewing -> game.historyBack()
            else -> menuOpen = true
        }
    }

    // Compose supplies a lifecycle-bound clock. Stop all scheduled work when
    // leaving the table. Catching up on existing events is finite, not polling.
    LaunchedEffect(replay, ready, backend) {
        if (replay?.playing == true && ready && backend.isNotBlank()) {
            delay(replay.frame.dwellMs(replay.speed))
            game.replayTick(replay)
        }
    }
    LaunchedEffect(foreground, replay?.playing) {
        if (!foreground && replay?.playing == true) game.replayPlay(false)
    }
    if (board != null && canChoose && ui.assist == AssistMode.Hint) {
        DisposableEffect(board) {
            game.suggest(board)
            onDispose { game.pauseSuggestion(board) }
        }
    }
    val records = ui.library != null
    val archiveIdle = foreground && ui.id > 0 && !ui.viewing && !ui.working && ui.error == null &&
        (showHome || records)
    LaunchedEffect(archiveIdle, records, ui.id) {
        if (archiveIdle) game.prepareArchive()
    }
    LaunchedEffect(ui.id, ui.assisted) {
        if (ui.assisted) game.discardStatistics()
    }
    val atSettlement = ready && !ui.viewing && board?.settled() == true
    LaunchedEffect(board, canChoose, atSettlement, ui.accelerated, ui.assist, ui.liveHint != null) {
        if (board == null || (!canChoose && !atSettlement)) return@LaunchedEffect
        if (canChoose) {
            // Hints and quick manual inputs take precedence over background work.
            delay(120)
            if (ui.accelerated && !ui.simple && (ui.assist == AssistMode.Off || ui.liveHint != null)) {
                game.warmOpponents(board)
            }
        }
        if (!ui.assisted) game.countLive(board)
    }
    LaunchedEffect(board, ready, ui.auto, ui.viewing, ui.fast, backend, ui.resumeSerial) {
        if (board != null && ready && !ui.viewing && !board.settled() && backend.isNotBlank() &&
            (ui.auto || !board.needsPlayer())) {
            game.runTurn(board, turnPauseMs(board.eventsFor(0), ui.fast), ui.auto)
        }
    }

    // Keep one surface under the opaque lobby. The first still frame can be
    // prepared while the user reads the menu. Reopening a game now reuses
    // its renderer, without flashing a loading card on every visit.
    val tableHeight = if (!ui.viewing) 1f else REVIEW_TABLE_HEIGHT
    val stage = board?.getJSONArray("players")?.getJSONObject(0)?.optBoolean("stage") == true
    var flipAgain by remember(board) { mutableStateOf(false) }
    var flipDone by remember(board) { mutableStateOf(!moving || !beat.settled) }
    if (board != null) {
        val meter = priorBoard?.takeIf {
            !legacyRecord && !beat.landed && !it.settled() &&
                it.optInt("wind") == board.optInt("wind") && it.optInt("kyoku") == board.optInt("kyoku")
        } ?: board
        Box(Modifier.fillMaxWidth().fillMaxHeight(tableHeight)) {
            key(instance) {
                TableSurface(board, handMotion.slot.takeIf { it >= 0 } ?: selected, { camera = it }, {
                    if (it != backend) Log.i("RiichiTable", "Renderer $it")
                    backend = it
                }, { rendererFailure = it }, motion = motion && !legacyRecord && (!fromHome || ui.viewing),
                    // A cut establishes a still board immediately. The next
                    // played step has the same source and can animate fully.
                    source = if (replay != null) "replay/${replay.game}/${replay.cut}/" else "live/${ui.id}/",
                    fast = fast, dragPx = handMotion.rise, meter = meter,
                    armed = canChoose && handMotion.ready, declaring = reach >= 0 || stage,
                    replayReveal = flipAgain, finishReveal = flipDone || !motion)
            }
        }
    }

    // Keep the surface in place but dispose the interactive hand, settlement
    // clock, menu and all their accessibility actions until the host resumes.
    if (ui.lanPaused) {
        LanPauseDialog(ui, game::replaceWithAi, game::reconnect, game::leaveMatch)
        return
    }

    if (showHome && ui.error == null) {
        val canContinue = !pristine && board?.optBoolean("done") == false
        Home(ui, game, sounds, canContinue,
            onNew = ::newMatch,
            onContinue = { resume(ui.id) },
            onLibrary = game::library, onExit = exit)
    } else if (board == null) {
        Loading()
    } else if (!fromHome || ui.viewing) {
        val viewport = IntSize(constraints.maxWidth, (constraints.maxHeight * tableHeight).roundToInt())
        val projection = remember(camera, viewport) { camera?.at(viewport) ?: FloatArray(0) }
        Box(Modifier.fillMaxWidth().fillMaxHeight(tableHeight)) {
            if (selected >= 0 || reach >= 0) {
                Box(Modifier.fillMaxSize().pointerInput(board, selected) {
                    detectTapGestures { selected = -1 }
                })
            }
            if (!board.settled()) {
                val target = ui.autoMark
                TableHud(board, projection, target?.marked ?: ui.marked, canChoose || target != null, {
                    touch()
                    sounds.bookmark()
                    if (target == null) game.mark(board) else game.markAuto(ui.id, target)
                }, { sounds.button(); menuOpen = true }, ui.viewing, ui.opponent, landed = beat.landed,
                    priorBoard = priorBoard)
                if (ui.auto && !ui.viewing) AutoBanner(projection) { touch(); game.auto(false) }
            }
            key(ui.id, replay?.game, replay?.cut) {
                // Scrubbing and loading a saved hand start with a silent
                // baseline. Only a newly played public event can announce.
                MatchAnnouncement(visibleTable.takeIf { foreground && !replayDetails }, fast)
            }
            // The full ledger owns the screen and accessibility tree while
            // open. Do not render a second copy of all four scores behind it.
            if (replay != null && board.settled() && !replayDetails) PlaybackResult(board, ui.opponent)
            title?.let { opening ->
                if (selected >= 0 || reach >= 0 || handMotion.slot >= 0 || !motion || ui.auto) {
                    SideEffect { title = null }
                } else if (ready && backend.isNotBlank()) {
                    RoundOpening(opening, fast) { title = null }
                }
            }
            if (canChoose) {
                val actions = board.actions()
                val reachOptions = board.optJSONArray("reachDiscards")
                fun choose(index: Int, slot: Int? = null) {
                    // A discard can decline a win without using the buttons.
                    beat.dismissOffer()
                    game.play(board, index, slot)
                }
                val hasChoiceBesidesDiscard = remember(board) {
                    (0 until actions.length()).any {
                        actions.getJSONObject(it).optString("type") !in listOf("dahai", "none")
                    }
                }
                // Never let an early swipe discard a winning tile before the
                // player can see the tsumo, riichi or kan option.
                if (beat.handReady && (!hasChoiceBesidesDiscard || beat.canAct)) HandTargets(board, projection, selected, reach >= 0 || stage,
                    handMotion, beat.drawReady, { sounds.select(); touch() }, ::touch) { slot, index, dragged ->
                    if (!dragged && slot != selected) {
                        selected = slot
                    } else {
                        if (!dragged) touch()
                        if (reach >= 0) choose(reach, slot) else choose(index)
                    }
                }
                if (reach < 0) {
                    CallButtons(board, offered = beat.canAct, projection = projection) { index ->
                        touch()
                        val type = actions.getJSONObject(index).getString("type")
                        beat.dismissOffer()
                        sounds.accept(type == "none")
                        if (type == "reach" && reachOptions != null && reachOptions.length() > 0) {
                            reach = index
                            selected = -1
                        } else choose(index)
                    }
                }
                if (ui.assist == AssistMode.Hint && beat.canAct && reach < 0 && handMotion.slot < 0) {
                    ui.liveHint?.let { LiveHint(board, it, projection) }
                }
            } else if (ui.viewing && !board.settled() && !ui.reviewHints && replay?.playing != true) {
                ReadOnlyHand(board, projection)
            }
            if (live != null && !live.settled() && foreground) {
                HandStatus(live, handMotion.slot.takeIf { it >= 0 } ?: selected,
                    declaring = reach >= 0 || stage,
                    onCancel = if (reach >= 0) ({ reach = -1; selected = -1 }) else null,
                    ready = beat.canAct, projection = projection, auto = ui.auto)
            }
        }
        if (!ui.viewing && !board.settled() && ui.parentId != null) {
            BranchBadge(ui.parentAction, ui.notice == BRANCH_CREATED) { touch(); menuOpen = true }
        }
        if (ui.viewing) {
            val panels = rememberSaveableStateHolder()
            val canAnalyze = !ui.simple && review?.compatible == true
            val settled = board.settled()
            if (replay != null && replayDetails && settled) {
                ResultDetails(board, ui.opponent, canReview = false, onReview = {},
                    onContinue = { sounds.stopReading(); game.replayDetails(false) }, onMenu = {}, onSeats = {},
                    audio = sounds, voiceEnabled = foreground && ui.sound && ui.voiceVolume > 0,
                    archived = true)
            } else {
                if (review != null && review.hintsVisible && ui.atDecision && !settled && replay?.playing != true &&
                    review.report == null && review.search == null) {
                    val decision = review.current
                    key(decision.board) {
                        ReviewChoices(decision.board, remember(decision.board) { reviewMoment(decision.board) },
                            projection, decision.selected, review.advice, game::retryReview,
                            onEfficiency = { choice -> sounds.page(); comparing = choice },
                            tableWidth = maxWidth, tableHeight = maxHeight * REVIEW_TABLE_HEIGHT,
                            example = ui.example, difference = review.advice?.let(decision::isDifference) == true)
                    }
                }
                panels.SaveableStateProvider("viewer/${replay?.game ?: review?.game}") {
                    UnifiedOverlay(
                        replay = replay, review = review, hints = ui.reviewHints,
                        onHints = { enabled ->
                            if (enabled) sounds.decide() else sounds.page()
                            comparing = null
                            game.reviewHints(enabled)
                        },
                        onSeek = if (replay == null) game::seek else game::replaySeek,
                        onPlay = game::replayPlay, onSpeed = game::replaySpeed,
                        onStops = game::replayDecisionStops,
                        onMark = { sounds.bookmark(); game.mark(board) },
                        onTakeOver = { step ->
                            if (replay?.frame?.step == step && ui.atDecision) confirmBranch = true
                        },
                        onClose = game::historyBack,
                        onResume = if (replay == null || replay.ended) null else ({ resume(replay.game) }),
                        onResult = if (!settled || replay == null) null else ({
                            sounds.stop()
                            game.replayDetails(true)
                        }),
                        onReport = if (!canAnalyze) null else ({ sounds.page(); game.openReport(board) }),
                        onRunStats = if (canAnalyze) ({ game.runStats(board) }) else null,
                        onPauseStats = game::pauseReview,
                        onFindDifference = if (!canAnalyze) null else ({ direction -> game.findDifference(board, direction) }),
                        onResultAt = if (replay == null) null else ({ step ->
                            sounds.stop()
                            game.replayResultAt(step)
                        }),
                        onExit = { menuOpen = false; game.backToGame() }, fromHome = fromHome
                    )
                }
                review?.report?.let { report ->
                    panels.SaveableStateProvider("report/${review.game}/${report.start}/${report.end}") {
                        ReviewReportPanel(review, report, game::closeReport, game::reportJump) {
                            game.runReport(board, retry = true)
                        }
                    }
                }
                comparing?.let { choice ->
                    if (ui.reviewHints && ui.atDecision && review != null) {
                        EfficiencyPanel(review, choice) { comparing = null }
                    }
                }
            }
        } else if (board.settled() && backend.isNotBlank()) {
            ResultPanel(board, ui.opponent, ui.lastChoice != null && ui.lanSeat == null, { game.reviewLastHand() }, {
                if (!ui.working && !ui.submitted) { if (board.getBoolean("done")) newMatch() else game.next(board) }
            }, { menuOpen = true }, active = !menu && !choosingMode && ui.library == null && ui.error == null &&
                foreground, audio = sounds, fresh = beat.settled,
                voiceEnabled = ui.sound && ui.voiceVolume > 0, readingMode = ui.readingMode,
                onReplayHand = if (ui.lanSeat == null) game::replayLastHand else null, animateOnEntry = beat.settled,
                finishReveal = { flipDone = true },
                replayReveal = { flipDone = false; flipAgain = !flipAgain }, selection = resultSelection, projection = projection)
        }
        if (backend.isBlank() && rendererFailure == null) Loading()
    }
    ui.library?.let { entries ->
        libraryState.SaveableStateProvider("library") {
            LibraryPanel(entries, game::review, game::backToGame,
                statisticsSource = game.statistics, currentId = ui.id,
                onReplay = game::replay, onResume = ::resume, loadScores = game::visibleScores,
                backLabel = if (fromHome) "返回首页" else "返回对局",
                onCompare = game::compareFork, onExample = game::exampleReview)
            ui.forkComparison?.let { pair ->
                ForkPanel(pair, game::closeComparison, game::replayAt)
            }
        }
    }
    fun goHome() {
        menuOpen = false
        game.auto(false)
        game.leaveMatch()
        homeId = ui.id
        selected = -1
        reach = -1
    }
    if (ui.submitted && !menu && ui.notice == null && ui.lanSeat != null &&
        (board?.needsPlayer() == true || board?.settled() == true)) {
        val u = minOf(maxHeight / 810, maxWidth / 1250)
        Box(Modifier.align(Alignment.TopCenter).padding(top = u * 35).readout()
            .padding(horizontal = u * 22, vertical = u * 10)) {
            Letter(if (board.settled()) "等待其他玩家确认" else "等待其他玩家", u * 26)
        }
    }
    if (menu) PlayMenu(ui, backend, game, { menuOpen = false }, sounds, onNew = ::newMatch, onHome = {
        if (ui.lanSeat != null) leaveForNew = false else goHome()
    })
    leaveForNew?.let { new ->
        val detach: (() -> Unit)? = if (!new && ui.lanSeat != null && ui.lanSeat != 0) ({
            leaveForNew = null
            game.detach()
        }) else null
        LeaveMatchDialog(ui.lanSeat == 0, onCancel = { leaveForNew = null; menuOpen = true }, onDetach = detach) {
            leaveForNew = null
            goHome()
            if (new) game.rooms()
        }
    }
    if (confirmBranch && board != null && ui.viewing) {
        val source = review?.game ?: checkNotNull(replay).game
        val point = review?.current?.step ?: checkNotNull(replay).frame.step
        BranchConfirmation(board, source, { confirmBranch = false }) {
            confirmBranch = false
            touch()
            game.takeOver(source, point)
        }
    }
    if (ui.working && (ui.viewing || ui.library != null)) {
        var waiting by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { delay(260); waiting = true }
        val u = minOf(maxHeight / 760f, maxWidth / 1100f)
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures {} },
            contentAlignment = Alignment.Center) {
            if (waiting) {
                Box(Modifier.walnutFrame(u * 8, u * 10, glass = true)
                    .padding(horizontal = u * 44, vertical = u * 29)) {
                    Letter("正在准备牌谱…", u * 32)
                }
            }
        }
    }
    ui.notice?.let { message ->
        if (message == BRANCH_CREATED && ui.parentId != null) {
            LaunchedEffect(ui.id, message) {
                delay(2050)
                game.dismissNotice()
            }
        } else HistoryNotice(message, game::dismissNotice)
    }
    LaunchedEffect(ui.id) {
        if (ui.notice == BRANCH_CREATED && ui.parentId != null && foreground) sounds.confirm()
    }
    val failure = rendererFailure ?: ui.error
    if (failure != null) {
        Failure(failure, rendererFailure == null && ui.canUseFallback, {
            if (rendererFailure != null) {
                rendererFailure = null
                backend = ""
                instance++
            } else game.restore(simple = ui.simple, fresh = ui.retryFresh, south = ui.retrySouth)
        }, { game.restore(simple = true, fresh = ui.retryFresh, south = ui.retrySouth) }, exit,
            newMatch = if (rendererFailure == null && !ui.canUseFallback)
                (::newMatch) else null)
    }
    lobby?.let { rooms ->
        LanLobby(rooms,
            saved = when {
                ui.error != null -> true
                ui.board?.optBoolean("done") != false || pristine -> null
                else -> ui.step > 0 || ui.hasDecisions || ui.marked || ui.assisted || ui.parentId != null
            },
            simple = rooms.table?.simple ?: ui.simple,
            onCancel = game::cancelRooms, onRefresh = game::refreshRooms,
            onJoin = game::joinRoom, onCreate = game::createRoom,
            onLeave = game::leaveRoom, onAi = game::toggleAi,
            onStart = {
                val room = rooms.table
                if (room != null && room.full && room.seat == 0 && !ui.working) {
                    val reuse = room.humans.size == 1 && showHome && pristine && ui.error == null &&
                        ui.board?.optBoolean("south") == room.south && ui.id != 0L
                    requested = OpenRequest(ui.id, reuse = reuse)
                    menuOpen = false
                    if (reuse || ui.id == 0L) homeId = -1L
                    game.startRoom(reuse)
                }
            })
    }
}

/** Keep the physical hand readable to assistive technology without turning
 * a tap into a guess or revealing anything about the recorded action. */
@Composable
private fun BoxScope.ReadOnlyHand(board: JSONObject, projection: FloatArray) {
    val hand = board.getJSONArray("hand")
    if (hand.length() == 0 || projection.size != 16 + hand.length() * 4) return
    val density = LocalDensity.current
    val rack = remember(projection) { HandRack(projection, hand.length()) }
    repeat(hand.length()) { slot ->
        val rect = rack.tiles[slot]
        val face = tileName(hand.getString(slot))
        Box(Modifier.absoluteOffset { IntOffset(rect.left, rect.top) }
            .size(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() })
            .testTag("hand-$slot").semantics { contentDescription = face })
    }
}

@Composable
private fun BoxScope.HandTargets(board: JSONObject, projection: FloatArray, selectedIndex: Int, declaring: Boolean,
                                movement: HandMotion, drawReady: Boolean, onPreview: () -> Unit, onArm: () -> Unit,
                                tap: (Int, Int, Boolean) -> Unit) {
    val density = LocalDensity.current
    val hand = board.getJSONArray("hand")
    if (hand.length() == 0 || projection.size != 16 + hand.length() * 4) return
    val discards = remember(board, declaring) {
        val legal = board.actions()
        val indices = board.optJSONArray("reachDiscards")
        val allowed = if (declaring && indices != null) List(indices.length()) { indices.getInt(it) }.toSet() else null
        buildMap {
            for (index in 0 until legal.length()) {
                val action = legal.getJSONObject(index)
                val slot = action.optInt("index", -1)
                if (action.getString("type") == "dahai" && (allowed == null || slot in allowed)) put(slot, index)
            }
        }
    }
    if (discards.isEmpty() && !declaring) return
    val draw = if (board.getBoolean("drawn")) hand.length() - 1 else -1
    val waiting = if (!drawReady) draw else -1
    val enabled = remember(discards, waiting) {
        if (waiting >= 0) discards - waiting else discards
    }
    val rack = remember(projection) { HandRack(projection, hand.length()) }
    // Only the visual markers and accessibility bounds follow the lifted
    // tile. The physical gesture stays in the frame captured on first down.
    repeat(hand.length()) { slot ->
        val rect = rack.tiles[slot]
        val target = enabled[slot]
        val name = tileName(hand.getString(slot))
        Box(Modifier.absoluteOffset { IntOffset(rect.left, rect.top) }
            .size(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() })
            .testTag("hand-$slot").semantics {
                contentDescription = if (slot == draw) "摸入$name" else name
                selected = slot == selectedIndex
                role = Role.Button
                if (target == null) disabled()
                else onClick(label = if (slot == selectedIndex) "打出" else "选中") {
                    if (slot != selectedIndex) onPreview()
                    tap(slot, target, false)
                    true
                }
            }.discardCue(movement, slot).drawBehind {
                if (slot == waiting) return@drawBehind
                if (target == null) {
                    drawRoundRect(Color(0x79060d0c), cornerRadius = CornerRadius(size.width * .09f))
                } else if (declaring) drawRoundRect(Color(0xfff6bb43), cornerRadius = CornerRadius(size.width * .08f),
                    style = Stroke(1.5.dp.toPx()))
            })
    }
    val area = (movement.rack ?: rack).bounds
    Box(Modifier.absoluteOffset { IntOffset(area.left, area.top) }
        .size(with(density) { area.width.toDp() }, with(density) { area.height.toDp() })
        .handGesture(movement, rack, enabled, selectedIndex, onPreview, onArm, tap))
}

@Composable
private fun Loading() {
    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.radialGradient(
        listOf(Color(0xff20554a), Color(0xff0b2420), Color(0xff061714)))),
        contentAlignment = Alignment.Center) {
        val unit = minOf(1.45.dp, maxHeight / 430f, maxWidth / 620f)
        val lettering = remember { FontFamily(Font(R.font.hud_ink)) }
        val fontSize = with(LocalDensity.current) { (unit * 58f).toSp() }
        Column(horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(unit * 18)) {
            Row(Modifier.walnutFrame(unit * 9, unit * 10, glass = true)
                .padding(unit * 16), horizontalArrangement = Arrangement.spacedBy(unit * 3)) {
                for (glyph in listOf("立", "直")) {
                    Box(Modifier.size(unit * 66, unit * 91).drawBehind {
                        Timber.key(drawContext.canvas.nativeCanvas, 0f, 0f, size.width, size.height,
                            7f * unit.toPx(), true, 0f)
                    }.padding(bottom = unit * 7), contentAlignment = Alignment.Center) {
                        BasicText(glyph, style = TextStyle(fontSize = fontSize, fontFamily = lettering,
                            color = if (glyph == "立") Color(0xff192721) else Color(0xffa43521)))
                    }
                }
            }
            Letter("正在准备牌桌…", maxOf(unit * 15, 13.dp))
        }
    }
}

@Composable
private fun Failure(message: String, showFallback: Boolean, retry: () -> Unit, simple: () -> Unit,
                    exit: () -> Unit, newMatch: (() -> Unit)? = null) {
    Box(Modifier.fillMaxSize().background(Color(0xec081613)).pointerInput(Unit) { detectTapGestures {} },
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 540.dp).fillMaxWidth(.88f)
            .walnutFrame(10.dp, 10.dp, miter = true).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Letter("对局已暂停", 22.dp, color = Color(0xffebd7a6))
            Letter(message, 14.dp, lines = 3)
            if (newMatch != null) Letter("另开对局会保留原牌谱。", 13.dp, lines = 2)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InkButton("退出", exit, Modifier.weight(1f).height(48.dp))
                if (showFallback) InkButton("改用向听 AI", simple, Modifier.weight(1.55f).height(48.dp))
                if (newMatch != null) InkButton("另开对局", newMatch,
                    Modifier.weight(1.45f).height(48.dp).testTag("recovery-new-match"))
                InkButton("重试", retry, Modifier.weight(1f).height(48.dp), primary = true)
            }
        }
    }
}
