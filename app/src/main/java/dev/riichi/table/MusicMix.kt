package dev.riichi.table

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

internal const val MUSIC_RATE = 48_000
internal const val MUSIC_BLOCK = MUSIC_RATE / 100
internal const val RESULT_FADE_MS = 1900

/** One complete loop. All arrangements of a theme share this sample clock. */
internal class MusicClip(
    val id: String,
    val pcm: ShortArray,
    val beat: Int,
    val fade: Int,
    val correlation: Float,
) {
    val frames = pcm.size / 2
    init {
        require(beat > 0 && fade > 0 && frames > 0 && frames % beat == 0 && pcm.size % 2 == 0)
    }
}

internal data class MusicMark(val key: String, val frame: Int) {
    fun resume(hand: MusicHand): Int = when {
        key == hand.key -> frame
        key.substringBeforeLast(':') == hand.key.substringBeforeLast(':') ->
            nextMusicPhrase(hand.theme, frame)
        else -> hand.entryFrame
    }
}

/**
 * The whole deck advances in frames, including through wraparound and fades.
 * A single stereo output stream prevents the two parts drifting under load.
 * No file reads, decoding, locks or allocations in the sample loop.
 */
internal class MusicMix(
    val key: String, clip: MusicClip, start: Int, fadeInMs: Int,
    private val event: (String, String, Int) -> Unit,
) {
    var frame = start % clip.frames
        private set
    var current = clip
        private set
    private var next: MusicClip? = null
    private var untilBeat = 0
    private var mixFrame = 0
    private var level = 0f
    private var adjustment = 1f
    private val rise = 1000f / (MUSIC_RATE * fadeInMs.coerceAtLeast(1))
    private var fall = 0f
    val stopping get() = fall > 0
    val finished get() = stopping && level == 0f

    init { event("begin", current.id, frame) }

    fun arm(hot: MusicClip) {
        if (stopping || next?.id == hot.id || next != null && untilBeat == 0) return
        if (current.id == hot.id) {
            next = null
            return
        }
        require(current.frames == hot.frames && current.beat == hot.beat)
        next = hot
        untilBeat = current.beat - (frame % current.beat)
        mixFrame = 0
        event("armed", hot.id, frame)
    }

    fun leave(ms: Int) {
        // Going straight to the next deal may shorten a result tail. Repeated
        // scene updates must never restart the fade or make it last longer.
        val step = level.coerceAtLeast(.01f) * 1000f / (ms.coerceAtLeast(1) * MUSIC_RATE)
        if (stopping) {
            fall = maxOf(fall, step)
            return
        }
        // If the declaration instantly ends the hand there is no new downbeat.
        if (untilBeat > 0) next = null
        fall = step
        event("leave", current.id, frame)
    }

    /** Smooth both pan-identical gain changes and the correlation-compensated crossfade. */
    fun read(out: ShortArray, gain: Float, smoothingMs: Int) {
        val end = if (stopping) (level - fall * (out.size / 2)).coerceAtLeast(0f)
            else (level + rise * (out.size / 2)).coerceAtMost(1f)
        val change = (end - level) / (out.size / 2)
        // Exponential slew for sliders and voice recovery. Attenuation is faster than release.
        if (level == 0f && !stopping) adjustment = gain
        val target = adjustment + (gain - adjustment) *
            (out.size / 2f / (smoothingMs.coerceAtLeast(1) * (MUSIC_RATE / 1000))).coerceAtMost(1f)
        val slew = (target - adjustment) / (out.size / 2)
        var i = 0
        while (i < out.size) {
            val b = next
            val at = frame * 2
            val g = level * adjustment
            val a = current.pcm
            if (b == null || untilBeat > 0) {
                if (b != null) untilBeat--
                out[i++] = (g * a[at]).toInt().toShort()
                out[i++] = (g * a[at + 1]).toInt().toShort()
            } else {
                if (mixFrame == 0) event("cross", b.id, frame)
                val t = (.5 - .5 * cos(PI * mixFrame / b.fade)).toFloat()
                val base = g / sqrt(1f - 2f * (1f - b.correlation) * t * (1f - t))
                val x = (1f - t) * base
                val y = t * base
                out[i++] = (x * a[at] + y * b.pcm[at]).toInt().coerceIn(-32768, 32767).toShort()
                out[i++] = (x * a[at + 1] + y * b.pcm[at + 1]).toInt().coerceIn(-32768, 32767).toShort()
                if (++mixFrame == b.fade) {
                    current = b
                    next = null
                    event("hot", b.id, (frame + 1) % b.frames)
                }
            }
            if (++frame == current.frames) {
                frame = 0
                event("loop", current.id, 0)
            }
            adjustment += slew
            level += change
        }
        level = end
        adjustment = target
    }
}
