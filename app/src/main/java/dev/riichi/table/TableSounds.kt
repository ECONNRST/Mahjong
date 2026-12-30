package dev.riichi.table

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.roundToLong

// A single decision can include both a discard and the next draw. Give the
// sound, cue above the river, hand targets and call controls the same clock.
internal class TableBeat(before: JSONObject?, board: JSONObject?, fast: Boolean, motion: Boolean) {
    private val change = BoardAudio(before, board)
    private val discard = change.discard
    private val meld = change.meld
    private val draw = change.draw
    private val declarationTile = change.declarationTile
    val settled = change.settled
    val newHand = change.newHand
    val advancing = change.advancing

    // Contact times in native/table/motion.hpp, before applying fast mode.
    private val speed = if (!motion) 0.0 else if (fast) .46 else 1.0
    private val impact = when {
        discard >= 0 -> 202
        meld >= 0 -> if (change.closed) 221 else 260
        else -> 0
    }
    private val drawAt = when {
        draw < 0 -> 0
        meld >= 0 -> 425
        discard >= 0 -> 345
        else -> 165
    }
    var landed by mutableStateOf(impact == 0 || !motion)
        private set
    var drawReady by mutableStateOf(draw != 0 || !motion)
        private set
    val canAct get() = landed && drawReady
    val handReady get() = meld != 0 || landed

    private var landingTime = 0L
    private var answered = false

    fun dismissOffer() { answered = true }

    suspend fun run(audio: TableAudio, manual: Boolean, latest: () -> TableBeat) {
        if (change.newHand) {
            audio.deal(speed == 1.0)
            return
        }
        val generation = audio.generation
        fun audible() = audio.generation == generation
        change.call?.let { audio.declare(it) }
        if (impact == 0 && drawAt == 0 && !change.offer && change.stick < 0) return
        if (speed > 0) withFrameNanos { }
        val start = SystemClock.uptimeMillis()
        landingTime = start + (impact * speed).roundToLong()
        suspend fun at(ms: Int, lead: Int = 0) {
            val due = start + (ms * speed).roundToLong() - lead
            delay(due - SystemClock.uptimeMillis())
        }
        // Rise of the accepted bet in the public meter starts a 74 ms glide.
        // On a combined update the dial changes on the discard's landing.
        val stick = change.stick
        if (stick >= 0 && discard < 0 && speed == 1.0) {
            at(74, 8)
            if (audible()) audio.stick(stick)
        }
        // A kakan moves a single tile onto an existing pon. Other sets have
        // lower tiles arriving in order from 200 ms, including closed kans.
        if (meld >= 0 && !change.added && speed == 1.0) {
            at(200, 16)
            if (audible()) audio.join(meld)
        }
        var audibleImpactAt = start
        if (impact > 0) {
            val lead = when {
                declarationTile -> 73
                meld >= 0 -> 8
                else -> 7
            }
            at(impact, lead)
            // With animations off, the declaration slide still takes 73 ms
            // to reach the felt. Late frames can shorten the lead as well.
            audibleImpactAt = SystemClock.uptimeMillis() + lead
            if (audible()) when {
                declarationTile -> audio.slam(discard, speed == .46)
                meld >= 0 -> audio.meld(meld, speed == .46)
                else -> audio.drop(discard, speed == .46)
            }
            at(impact)
            landed = true
        }
        if (stick >= 0 && discard >= 0 && speed == 1.0) {
            at(impact + 74, 8)
            if (audible()) audio.stick(stick)
        }
        if (draw >= 0) {
            if ((impact == 0 || speed == 1.0) && (stick < 0 || discard < 0 || draw == 0)) {
                at(drawAt, 56)
                // An early discard can already have retargeted this tile.
                // Leave space before the next impact and never play a draw
                // after the player has finished discarding it.
                val next = latest()
                // Reserve space after the main contact at +56 ms, including
                // any frame that delivered the cue late.
                val contact = maxOf(start + (drawAt * speed).roundToLong(), SystemClock.uptimeMillis() + 58L)
                if (audible() && (next === this || next.landingTime - contact >= 60L)) {
                    audio.draw(draw, behindStick = stick >= 0)
                }
            }
            if (draw == 0) {
                at(drawAt)
                drawReady = true
            }
        }
        if (change.offer && manual) {
            // A very quick pass, menu transition or new snapshot cancels this cue.
            val spacing = if (speed == .46) 42L else 74L
            delay(spacing + (audibleImpactAt - SystemClock.uptimeMillis()).coerceAtLeast(0L))
            if (audible() && !answered && latest() === this) audio.offer()
        }
    }
}

@Composable
internal fun rememberTableAudio(): TableAudio {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sounds = remember(context, lifecycle) { TableAudio() }
    DisposableEffect(sounds) {
        sounds.open(context)
        val observer = LifecycleEventObserver { _, _ ->
            sounds.foreground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            sounds.close()
        }
    }
    return sounds
}

@Composable
internal fun rememberTableBeat(
    audio: TableAudio, board: JSONObject?, ui: PlayState, motion: Boolean, menu: Boolean
): TableBeat {
    val replay = ui.replay
    val previous = remember(audio, ui.id, replay?.game) { arrayOfNulls<JSONObject>(1) }
    val beat = remember(board, audio, previous, replay?.cut) {
        val from = previous[0].takeIf { replay == null || replay.continuous }
        TableBeat(from, board, replay?.let { it.speed > 1f } ?: ui.fast, motion)
    }
    SideEffect {
        previous[0] = board
        audio.configure(ui.sound, board != null, menu, ui.tableVolume, ui.voiceVolume, ui.voiceCast,
            reviewing = (ui.library != null || ui.review != null && (replay == null ||
                !replay.playing && !replay.continuous && !replay.details)) && ui.error == null,
            tone = ui.dropTone, actorReading = ui.actorReading, buttonSounds = ui.buttonSounds)
    }
    // The renderer retains an in-flight river tile on the next live move.
    // Let its contact finish even if the player discards before it lands.
    // A hidden/replaced table invalidates both current and older contacts.
    val scope = rememberCoroutineScope()
    val latest = rememberUpdatedState(beat)
    DisposableEffect(beat) {
        if (!beat.advancing && board != null) audio.resetBoard()
        val job = scope.launch { beat.run(audio, !ui.auto && replay == null) { latest.value } }
        onDispose { if (!latest.value.advancing) job.cancel() }
    }
    return beat
}
