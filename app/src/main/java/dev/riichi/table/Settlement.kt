package dev.riichi.table

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val COUNTED_AT = 1950f
private const val SEAT_END = 2150f

/** Retained by the owner of the live board while the replay covers it. */
internal class SettlementSelection {
    var details by mutableStateOf(false)
    var winner by mutableIntStateOf(0)
}

internal fun resultHandName(board: JSONObject): String {
    val wind = "东南西北"[board.optInt("wind").mod(4)]
    val round = "一二三四"[(board.optInt("kyoku", 1) - 1).mod(4)]
    return "$wind${round}局"
}

internal fun finalStanding(board: JSONObject): String {
    val scores = board.getJSONObject("result").getJSONArray("scores")
    return "终局 · 自家第${seatPlace(0, scores::getInt, board.optInt("originSeat"))}名"
}

/** A single clock for the score cards and point sticks. Do not animate a hidden sheet. */
private class SeatClock(
    motion: Boolean,
    private val countedAt: Float,
    private val end: Float
) {
    var time by mutableFloatStateOf(if (motion) 0f else end)
        private set
    var playing by mutableStateOf(motion)
        private set

    fun finish() {
        time = end
        playing = false
    }

    fun replay() {
        time = 0f
        playing = true
    }

    suspend fun run(onFrame: (Float, Float) -> Unit, onCounted: () -> Unit) {
        val offset = time
        val start = withFrameNanos { it }
        while (playing && time < end) {
            val stamp = withFrameNanos { it }
            if (!playing) return
            val previous = time
            time = minOf(end, offset + (stamp - start) / 1_000_000f)
            // Only frames can cross this cue. Skipping calls finish() directly.
            onFrame(previous, time)
            if (previous < countedAt && time >= countedAt) onCounted()
            if (time >= end) playing = false
        }
    }
}

@Composable
internal fun ResultPanel(
    board: JSONObject, opponent: String, canReview: Boolean,
    onReview: () -> Unit, onContinue: () -> Unit, onMenu: () -> Unit,
    active: Boolean, onCounted: () -> Unit = {},
    audio: TableAudio? = null, fresh: Boolean = false, voiceEnabled: Boolean = false,
    readingMode: ReadingMode = ReadingMode.Full, onReplayHand: (() -> Unit)? = null,
    animateOnEntry: Boolean = true,
    finishReveal: () -> Unit = {}, replayReveal: () -> Unit = {},
    selection: SettlementSelection = remember(board) { SettlementSelection() },
    projection: FloatArray? = null
) {
    val motion = LocalTableMotion.current
    val facts = remember(board) { winFacts(board) }
    val announcements = remember(board, readingMode) { automaticReading(board, readingMode) }
    // automaticReading suppresses multi-ron. Use the actual winner's seat
    // independently of round wind and dealer rotation. A draw uses our seat.
    val readingSeat = remember(board) {
        board.optJSONObject("result")?.optJSONArray("wins")?.optJSONObject(0)?.optInt("actor", -1) ?: 0
    }
    val subtitles = remember(board, announcements) {
        val win = board.optJSONObject("result")?.optJSONArray("wins")?.optJSONObject(0)
        if (win == null || announcements.isEmpty()) emptyList()
        else readingCues(board, win).filter { it.label in announcements }
    }
    val reader = rememberCoroutineScope()
    var readJob by remember(board) { mutableStateOf<Job?>(null) }
    var spoken by remember(board) { mutableStateOf<ReadingCue?>(null) }
    fun stopAnnouncement() {
        readJob?.cancel()
        readJob = null
        spoken = null
    }
    DisposableEffect(board, active, voiceEnabled) {
        onDispose { stopAnnouncement() }
    }
    fun announce() {
        if (voiceEnabled && audio != null && announcements.isNotEmpty()) {
            stopAnnouncement()
            // The narration outlives the roll. A caption starts only after
            // SoundPool accepted that clip, including on a cold decoder.
            readJob = reader.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    audio.read(announcements, readingSeat) { label ->
                        spoken = subtitles.firstOrNull { it.label == label }
                    }
                } finally {
                    spoken = null
                }
            }
        }
    }
    val show = remember(facts) { if (facts.isEmpty()) null else WinTiming(facts) }
    val fan = remember(facts) { facts.maxByOrNull { it.tier }?.takeIf { it.tier > 0 } }
    val clock = remember(board) {
        SeatClock(motion && animateOnEntry && !selection.details, show?.countedAt ?: COUNTED_AT,
            show?.duration ?: SEAT_END)
    }
    // A restored screen has no new result. Explicit Replay re-arms only
    // the visible settlement, never the winner's original declaration.
    var audible by remember(board) { mutableStateOf(fresh && !selection.details) }
    fun finish() {
        stopAnnouncement()
        audio?.stop()
        audible = false
        clock.finish()
        finishReveal()
    }
    fun toggle() {
        if (clock.playing) finish()
        else {
            stopAnnouncement()
            audio?.stop()
            audible = true
            replayReveal()
            clock.replay()
        }
    }
    fun openDetails() {
        finish()
        selection.details = true
    }
    fun closeDetails() {
        audio?.stopReading()
        selection.details = false
    }
    fun review() {
        finish()
        onReview()
    }
    val replayHand: (() -> Unit)? = onReplayHand?.let { launch -> { finish(); launch() } }
    fun advance() {
        finish()
        onContinue()
    }
    val elapsed: () -> Float = remember(clock) { { clock.time } }
    val counted by rememberUpdatedState(onCounted)
    LaunchedEffect(clock, motion, active, clock.playing) {
        val generation = audio?.generation
        fun stillAudible() = audible && audio?.generation == generation
        if (!active) audible = false
        else if (!motion) {
            clock.finish()
            // Sound remains independent of the animation switch. Leave the
            // declaration clear and omit the absent flip and fan effects.
            if (audible && audio != null) {
                delay(if (facts.isEmpty()) 120L else 730L)
                if (stillAudible()) {
                    announce()
                    audio.settle(facts.any { it.seat == 0 })
                    audible = false
                }
            }
        }
        else if (clock.playing) clock.run({ from, to ->
            if (to - from >= 360f) audible = false
            if (stillAudible() && audio != null) {
                fun crossed(ms: Float) = from < ms && to >= ms
                // The hand rolls forward between 190 and 690 ms.
                if (facts.isEmpty()) {
                    if (crossed(260f)) announce()
                } else {
                    if (crossed(524f)) audio.reveal(facts.first().seat)
                    // The fan is fully open at phase .28. Lead the click
                    // by the recorded paper sweep and allow for larger fans.
                    if (fan != null && crossed(480f + facts.indexOf(fan) * WinTiming.STAGGER +
                            WinTiming.flourish(fan.tier) * .28f - 219f)) {
                        audio.fan(fan.seat, fan.tier)
                    }
                    if (crossed(1070f)) announce()
                }
            }
        }) {
            counted()
            if (stillAudible()) audio?.settle(facts.any { it.seat == 0 })
        }
    }
    BackHandler(enabled = active && (selection.details || clock.playing), onBack = uiClick(ButtonSound.Back) {
        if (selection.details) closeDetails() else finish()
    })
    if (selection.details) {
        ResultDetails(board, opponent, canReview || replayHand != null, replayHand ?: ::review,
            ::advance, onMenu, ::closeDetails, audio, active && voiceEnabled, selection = selection)
        return
    }
    if (show != null) {
        WinStage(board, opponent, facts, show, elapsed, clock.playing, motion, canReview, projection = projection,
            spoken = spoken.takeIf { active && voiceEnabled }, subtitles = subtitles,
            onToggle = ::toggle, onDetails = ::openDetails,
            onMenu = onMenu, onReview = ::review, onContinue = ::advance, onReplayHand = replayHand)
        return
    }
    val done = board.getBoolean("done")
    val shade by remember(clock) {
        derivedStateOf {
            val t = (clock.time / 200f).coerceIn(0f, 1f)
            t * t * (3f - 2f * t)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().testTag("seat-settlement")
        .drawBehind { drawRect(Color(0xa505100f), alpha = shade) }.pointerInput(clock) {
            detectTapGestures { if (clock.playing) finish() }
        }) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(.896f)) {
            SeatScores(board, opponent, elapsed, Modifier.fillMaxSize())
            TransferTrails(board, elapsed, Modifier.graphicsLayer {})
        }
        val result = board.getJSONObject("result")
        val reason = result.optString("reason")
        val caption = when {
            reason.isNotBlank() -> reason
            result.getJSONArray("wins").length() > 1 -> "多人荣和"
            done -> "最终排名"
            else -> ""
        }
        val label = minOf(maxHeight * .041f, maxWidth * .029f)
        if (caption.isNotBlank()) {
            Box(Modifier.align(Alignment.Center).offset(y = maxHeight * -.052f).readout()
                .padding(horizontal = label, vertical = label * .48f), contentAlignment = Alignment.Center) {
                Letter(caption, label, color = Color(0xffffde9c))
            }
        }
        // Match win and draw action order so a thumb can always find Replay.
        WinRail(board, canReview, clock.playing, motion, ::toggle, ::openDetails,
            onMenu, ::review, ::advance,
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.104f),
            onReplayHand = replayHand)
    }
}
