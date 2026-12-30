package dev.riichi.table

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.locks.LockSupport

private const val GARDEN = "porch-normal"
private const val QUIET = ""
private const val MS = 1_000_000L
private const val LISTEN = "listen/"

internal data class MusicAudition(
    val theme: String, val version: String, val playing: Boolean,
    val serial: Long, val frame: Int,
) {
    val id = "$theme-$version"
    val key = "$LISTEN$serial"
}

/** Only public match state reaches the music player. Navigating an archive never
 * follows the viewed player's declarations. Auditions have their own position. */
internal data class MusicScene(
    val hand: MusicHand?, val volume: Int, val soft: Boolean, val review: Boolean,
    val audition: MusicAudition? = null,
) {
    val key = when {
        audition != null -> audition.key
        hand == null || hand.finished -> GARDEN
        hand.settled -> QUIET
        else -> hand.key
    }
    val normal = audition?.id ?: if (key == GARDEN) GARDEN else "${hand?.theme}-normal"
    val hot = if (key == GARDEN || hand == null) null else "${hand.theme}-${hand.hot}"
    val gain = volume.coerceIn(0, 100) / 60f * when {
        audition != null -> .36f
        review -> .110f
        key == GARDEN -> if (soft || hand != null) .278f else .394f
        soft -> .075f
        else -> .237f
    }
}

/** Main thread for scene/focus, a background decoder and one owner of the PCM stream. */
internal class TableMusic {
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private var manager: AudioManager? = null
    private var library: MusicLibrary? = null
    private var foreground = false
    private var hasRequest = false
    private var worker: Thread? = null
    private val arrangements = HandArrangement()
    private val main = Handler(Looper.getMainLooper())
    private var table: MusicScene? = null
    private var audition: MusicAudition? = null
    private var serial = 0L
    var auditionSeconds by mutableFloatStateOf(0f)
        private set
    @Volatile private var closed = false
    @Volatile private var audible = false
    @Volatile private var scene: MusicScene? = null
    @Volatile private var entrance = 0L
    @Volatile private var lastSpeech = 0L
    @Volatile private var lastScore = 0L
    @Volatile private var lastPreview = 0L
    @Volatile private var lastStick = 0L
    @Volatile private var acceptedAt = 0L
    @Volatile var panel = false

    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { change ->
            if (hasRequest) {
                audible = change == AudioManager.AUDIOFOCUS_GAIN && foreground
                LockSupport.unpark(worker)
            }
        }.build()

    fun open(context: Context) {
        manager = context.getSystemService(AudioManager::class.java)
        library = MusicLibrary(context.assets)
    }

    fun foreground(value: Boolean) {
        foreground = value
        focus()
    }

    fun close() {
        closed = true
        foreground(false)
        main.removeCallbacksAndMessages(null)
        library?.close()
        library = null
        manager = null
    }

    fun scene(value: MusicScene, dealing: Boolean) {
        val old = table
        if (closed || value == old) return
        val now = SystemClock.uptimeMillis()
        val hand = arrangements.select(value.hand)
        val was = old?.hand
        val next = if (hand === value.hand) value else value.copy(hand = hand)
        if (next == old) return
        if (old?.key != next.key) {
            entrance = now + when {
                hand?.finished == true -> 3700L
                dealing -> 820L
                old?.key == GARDEN -> 720L
                hand != null -> 320L
                else -> 0L
            }
        }
        if (hand?.accepted == true && (was?.key != hand.key || !was.accepted)) {
            acceptedAt = now
        }
        table = next
        publish()
    }

    fun audition(theme: String, version: String, playing: Boolean = true) {
        val old = audition
        if (old == null || old.theme != theme) {
            auditionSeconds = 0f
            audition = MusicAudition(theme, version, playing, ++serial, 0)
        } else {
            audition = old.copy(version = version, playing = playing)
        }
        publish()
    }

    fun seekAudition(seconds: Float) {
        val old = audition ?: return
        if (!seconds.isFinite()) return
        auditionSeconds = seconds.coerceAtLeast(0f)
        audition = old.copy(serial = ++serial, frame = (auditionSeconds * MUSIC_RATE).toInt())
        publish()
    }

    fun endAudition() {
        audition = null
        publish()
    }

    private fun publish() {
        val current = table ?: return
        scene = if (audition == null) current else
            MusicScene(null, current.volume, soft = false, review = false, audition = audition)
        focus()
        LockSupport.unpark(worker)
    }

    fun stick() { lastStick = SystemClock.uptimeMillis() }

    fun spoken(ms: Long) {
        lastSpeech = maxOf(lastSpeech, SystemClock.uptimeMillis() + ms)
    }

    fun score(ms: Int) { lastScore = SystemClock.uptimeMillis() + ms }

    fun preview(ms: Long) {
        lastPreview = maxOf(lastPreview, SystemClock.uptimeMillis() + ms)
    }

    fun cancelPreview() { lastPreview = 0L }

    private fun focus() {
        val audio = manager ?: return
        val next = scene
        if (closed || !foreground || next == null || next.volume == 0) {
            audible = false
            if (hasRequest) {
                hasRequest = false
                audio.abandonAudioFocusRequest(request)
            }
            LockSupport.unpark(worker)
            return
        }
        if (!hasRequest) {
            hasRequest = audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            audible = hasRequest
        }
        if (hasRequest && next.key != QUIET) {
            val source = library ?: return
            if (next.hand?.accepted == true && next.hot != null) {
                source.request(next.hot, next.normal)
            } else source.request(next.normal, next.hot)
            if (worker == null) worker = Thread({ render(source) }, "TableMusic").also { it.start() }
        }
    }

    private fun openTrack(): AudioTrack {
        val layout = AudioFormat.CHANNEL_OUT_STEREO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioTrack.getMinBufferSize(MUSIC_RATE, layout, encoding)
        val format = AudioFormat.Builder().setSampleRate(MUSIC_RATE).setChannelMask(layout)
            .setEncoding(encoding).build()
        return AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minimum, 6 * MUSIC_BLOCK * 4))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
    }

    private fun event(kind: String, clip: String, frame: Int) {
        if (BuildConfig.DEBUG) {
            Log.d("TableMusic", "$kind ${SystemClock.uptimeMillis()} $clip $frame")
        }
    }

    private fun render(source: MusicLibrary) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val samples = ShortArray(2 * MUSIC_BLOCK)
        var output: AudioTrack? = null
        var mix: MusicMix? = null
        var mark: MusicMark? = null
        var paused: MusicMark? = null
        var updateAt = 0L
        var gardenFrame = 0
        var ramp = 0
        fun release() {
            val track = output ?: return
            output = null
            try {
                track.pause()
                track.flush()
                if (BuildConfig.DEBUG) Log.i("TableMusic", "underruns=" + track.underrunCount)
            } finally {
                track.release()
            }
        }
        try {
            while (!closed) {
                val goal = scene
                if (!audible || goal == null || goal.volume == 0) {
                    release()
                    LockSupport.parkNanos(250 * MS)
                    continue
                }
                val now = SystemClock.uptimeMillis()
                val hand = goal.hand
                val listen = goal.audition
                var deck = mix
                if (deck != null && (deck.key != goal.key || listen?.playing == false)) {
                    deck.leave(when {
                        deck.key.startsWith(LISTEN) -> if (listen == null) 230 else 75
                        listen != null -> 240
                        deck.key == GARDEN -> 670
                        hand?.settled == true -> RESULT_FADE_MS
                        else -> 620
                    })
                }
                if (deck == null) {
                    val waitScore = hand?.finished == true && now < maxOf(lastSpeech, lastScore) + 1000
                    val id = if (hand?.accepted == true && goal.hot != null) goal.hot else goal.normal
                    val clip = when {
                        listen != null -> if (listen.playing) source[id] else null
                        goal.key != QUIET && now >= entrance && !waitScore -> source[id]
                        else -> null
                    }
                    if (clip == null) {
                        // Let the last attenuated samples drain before going idle.
                        if (output != null) {
                            LockSupport.parkNanos(85 * MS)
                            release()
                        }
                        LockSupport.parkNanos(if (goal.key == QUIET || listen?.playing == false) 250 * MS else 16 * MS)
                        continue
                    }
                    val garden = goal.key == GARDEN
                    val start = when {
                        listen != null -> paused?.takeIf { it.key == listen.key }?.frame ?: listen.frame
                        garden || hand == null -> gardenFrame
                        else -> mark?.resume(hand) ?: hand.entryFrame
                    }
                    val fade = if (listen != null) 165 else if (garden) 1900 else 960
                    deck = MusicMix(goal.key, clip, start, fade, ::event)
                    mix = deck
                }
                if (!deck.stopping && listen != null) {
                    source[listen.id]?.let { deck.arm(it) }
                    if (now >= updateAt) {
                        updateAt = now + 200
                        val seconds = deck.frame.toFloat() / MUSIC_RATE
                        main.post {
                            if (!closed && audition?.serial == listen.serial && audition?.playing == true)
                                auditionSeconds = seconds
                        }
                    }
                } else if (!deck.stopping && hand?.accepted == true && goal.hot != null &&
                    deck.current.id == goal.normal) {
                    // With animation disabled the physical stick cue may be omitted.
                    val contact = lastStick
                    if (contact >= acceptedAt - 40 && now >= contact + 15 || now >= acceptedAt + 455) {
                        source[goal.hot]?.let { deck.arm(it) }
                    }
                }
                val track = output ?: openTrack().also { output = it; ramp = 0 }
                val preview = now < lastPreview
                val speaking = now < lastSpeech
                val gain = when {
                    preview -> 0f
                    speaking -> .575f
                    panel && goal.key == GARDEN -> .708f
                    else -> 1f
                }
                val smoothing = if (preview) 10 else if (speaking) 18 else 105
                if (!deck.stopping) lastGain = goal.gain * gain
                // The result voice can start after the music has begun to
                // fade. Make room for it without swelling back between calls.
                else if (hand?.settled == true && speaking) lastGain = minOf(lastGain, goal.gain * gain)
                deck.read(samples, lastGain, smoothing)
                // Reopening an interrupted device must not produce a full-scale first sample.
                if (ramp < 5) {
                    for (i in samples.indices) {
                        samples[i] = (samples[i] * (ramp * samples.size + i) / (5 * samples.size)).toShort()
                    }
                    ramp++
                }
                var offset = 0
                while (offset < samples.size && audible && !closed) {
                    val count = track.write(samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (count <= 0) {
                        Log.w("TableMusic", "Audio write failed $count")
                        release()
                        LockSupport.parkNanos(100 * MS)
                        break
                    }
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                    offset += count
                }
                if (deck.finished) {
                    when {
                        deck.key.startsWith(LISTEN) -> paused = MusicMark(deck.key, deck.frame)
                        deck.key == GARDEN -> gardenFrame = deck.frame
                        else -> mark = MusicMark(deck.key, deck.frame)
                    }
                    mix = null
                }
            }
        } catch (e: RuntimeException) {
            Log.e("TableMusic", "Audio output unavailable", e)
        } finally {
            release()
        }
    }

    // Owned solely by the audio thread. Fade an outgoing piece at its own level.
    private var lastGain = 0f
}
