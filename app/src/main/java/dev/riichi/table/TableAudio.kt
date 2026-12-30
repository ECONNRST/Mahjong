package dev.riichi.table

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.delay
import kotlin.random.Random

internal data class AudioClip(val tag: String, val resource: Int, val ms: Int)
internal data class VoiceProfile(val name: String, val tone: String, val credit: String)

enum class ButtonSound { Tap, Ok, Back, Page, None }

private val DropTone.clips: List<AudioClip>
    get() = when (this) {
        DropTone.Jade -> AudioBank.jades
        DropTone.Full -> AudioBank.drops
        DropTone.Crisp -> AudioBank.crisps
        DropTone.Soft -> AudioBank.softs
    }

// Leave one clear accent per turn, even when the next draw follows a discard
// in the same update. Keep the listener's own draw distinct from the others.
private fun drawGain(seat: Int) = if (seat == 0) .69f else .22f
private fun DropTone.dropGain(seat: Int, fast: Boolean = false): Float {
    val level = when {
        fast -> if (seat == 0) .67f else .56f
        else -> if (seat == 0) .86f else .74f
    }
    // Leave room for quiet plucks between consecutive Jade attacks (−1.5 dB).
    return if (this == DropTone.Jade) level * .84f else level
}

// Use every take before recycling it, including across the shuffle boundary.
// Separate decks keep menu auditions from perturbing the next live action.
internal class Takes(private val clips: List<AudioClip>, private val random: Random = Random.Default) {
    private val bag = clips.toMutableList()
    private var last: AudioClip? = null
    private var next = clips.size

    fun draw(): AudioClip {
        if (next == clips.size) {
            bag.shuffle(random)
            if (bag.size > 1 && bag.first() == last) {
                val i = random.nextInt(1, bag.size)
                bag[0] = bag[i].also { bag[i] = bag[0] }
            }
            next = 0
        }
        return bag[next++].also { last = it }
    }
}

/** A single foreground SoundPool, owned by MatchScreen. All calls are on the UI thread. */
internal class TableAudio {
    companion object {
        @Volatile internal var testCue: ((String, Float, Float, Float, Int) -> Unit)? = null
        // When installed, separate real UI streams from gameplay submissions.
        // Both buses can play the same Pick or Skip asset.
        @Volatile internal var testButtonCue: ((String, Float, Float, Float, Int) -> Unit)? = null
        const val ACTOR_CACHE_LIMIT = 16
        private const val ACTOR_TIMEOUT_MS = 1500L
    }

    private enum class Scene { Silent, Table, Menu, Study }
    private enum class Bus {
        Table, Navigation, Voice, Reading;
        val speech get() = this == Voice || this == Reading
    }
    private data class Stream(val id: Int, val bus: Bus, val until: Long, val left: Float, val right: Float)

    private val handler = Handler(Looper.getMainLooper())
    val music = TableMusic()
    private var application: Context? = null
    private val samples = mutableMapOf<Int, Int>()
    private val loading = mutableMapOf<Int, Int>()
    private val decoded = mutableSetOf<Int>()
    private var baseDecoded = 0
    val loaded get() = baseDecoded == AudioBank.all.size
    // Resource IDs ordered from least to most recently requested. Count
    // outstanding decodes too, including rapid role changes in the menu.
    private val actorCache = linkedSetOf<Int>()
    internal val actorCacheSize get() = actorCache.size
    private class Pending(val resource: Int, val bus: Bus, val action: () -> Unit)
    private var pendingPreview: Pending? = null
    private var readingId = 0L
    // A pause and resume can be delivered without an intervening Compose
    // frame. Invalidate delayed cues immediately, even in that case.
    var generation = 0L
        private set
    private val streams = mutableListOf<Stream>()
    private var navigationSource = Scene.Silent
    private var buttonSounds = true
    private var issued = 0L
    internal val navigationStream get() = streams.firstOrNull { it.bus == Bus.Navigation }?.id ?: 0
    private var pool: SoundPool? = null
    private var scene = Scene.Silent
    private var resumed = false
    private var foley = 0f
    private var speech = 0f
    private var lastPick = -1000L
    private var lastSheet = -1000L
    private var accepted = 0
    private var rejected = 0
    private val joins = Takes(AudioBank.joins)
    private var dropTone = DropTone.Jade
    private val drops = DropTone.entries.associateWith { Takes(it.clips) }
    private val draws = Takes(AudioBank.draws)
    private val reveals = Takes(AudioBank.reveals)
    private val melds = Takes(AudioBank.melds)
    private val slams = Takes(AudioBank.slams)
    private val auditions = DropTone.entries.associateWith { Takes(it.clips) }
    private val roundToken = Any()
    private var roundEnd: (() -> Unit)? = null
    private val previewDraws = Takes(AudioBank.draws)
    private val previewJoins = Takes(AudioBank.joins)
    private val previewMelds = Takes(AudioBank.melds)
    private val previewSlams = Takes(AudioBank.slams)
    private val previewReveals = Takes(AudioBank.reveals)
    private val previewLanding = Runnable { play(previewMelds.draw(), .9f, preview = true) }
    private val previewStick = Runnable { play(AudioBank.stick, .64f, preview = true) }
    private val previewAward = Runnable { play(AudioBank.award, .64f, preview = true) }
    private var cast = VoiceCast.Women
    private var actorReading = true
    private val calls = AudioBank.voices.map { voice -> voice.mapValues { Takes(it.value) } }
    private val previewIndex = IntArray(AudioBank.profiles.size)
    private val demoOrder = listOf(Call.Reach, Call.Pon, Call.Ron, Call.Chi, Call.Kan, Call.Tsumo)
    private val readerDemo = listOf("满贯", "平和", "一气通贯", "宝牌2", "跳满", "国士无双", "流局")
    private val actorDemo = listOf("平和", "满贯", "立直", "宝牌2", "跳满", "一气通贯", "国士无双", "流局")
    private val actorPreviewIndex = IntArray(AudioBank.voices.size)

    private fun loadSample(raw: Int): Int? {
        val context = application ?: return null
        val id = pool?.load(context, raw, 1) ?: return null
        if (id <= 0) {
            Log.w("TableAudio", "load failed for $raw")
            return null
        }
        samples[raw] = id
        loading[id] = raw
        return id
    }

    private fun forgetActor(raw: Int) {
        if (!actorCache.remove(raw)) return
        val id = samples.remove(raw) ?: return
        loading.remove(id)
        decoded.remove(id)
        if (pendingPreview?.resource == raw) pendingPreview = null
        pool?.unload(id)
    }

    // A reading owns one current clip and at most one look-ahead. Both are
    // touched last. A new reading or audition stops the old one before loading.
    private fun prepareActor(clip: AudioClip): Boolean {
        val raw = clip.resource
        if (!actorCache.remove(raw)) {
            if (actorCache.size >= ACTOR_CACHE_LIMIT) forgetActor(actorCache.first())
            val id = loadSample(raw) ?: return false
            // A stalled preview must never start on a later screen or keep
            // this resource permanently unavailable to a subsequent request.
            handler.postDelayed({
                if (loading[id] == raw) forgetActor(raw)
            }, ACTOR_TIMEOUT_MS)
        }
        actorCache.add(raw)
        return true
    }

    fun open(context: Context) {
        application = context.applicationContext
        music.open(context.applicationContext)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val player = SoundPool.Builder().setMaxStreams(8).setAudioAttributes(attributes).build()
        pool = player
        player.setOnLoadCompleteListener { source, id, status ->
            if (source !== pool) return@setOnLoadCompleteListener
            // Evicted loads may still report completion from the native queue.
            val raw = loading.remove(id)
            if (raw == null) {
                if (status == 0) source.unload(id)
                return@setOnLoadCompleteListener
            }
            if (status != 0) {
                forgetActor(raw)
                if (pendingPreview?.resource == raw) pendingPreview = null
                Log.w("TableAudio", "decode failed $id ($status)")
                return@setOnLoadCompleteListener
            }
            decoded.add(id)
            if (raw !in actorCache) baseDecoded++
            pendingPreview?.let {
                if (it.resource == raw) {
                    pendingPreview = null
                    it.action()
                }
            }
        }
        // Prioritize menu presses and the default table. Submit just a few
        // descriptors per turn while the decoders load the remaining library.
        val first = listOf(AudioBank.pick, AudioBank.skip, AudioBank.decide, AudioBank.page) + AudioBank.jades
        val queue = (first + (AudioBank.all - first)).iterator()
        fun load() {
            if (pool !== player) return
            repeat(6) {
                if (!queue.hasNext()) return
                loadSample(queue.next().resource)
            }
            handler.postDelayed({ load() }, 8L)
        }
        load()
    }

    fun close() {
        music.close()
        stop()
        if (BuildConfig.DEBUG) {
            Log.i("TableAudio", "decoded=$baseDecoded played=$accepted rejected=$rejected actorCache=$actorCacheSize")
        }
        handler.removeCallbacksAndMessages(null)
        pool?.setOnLoadCompleteListener(null)
        pool?.release()
        pool = null
        application = null
        streams.clear()
        samples.clear()
        loading.clear()
        decoded.clear()
        actorCache.clear()
        baseDecoded = 0
        scene = Scene.Silent
    }

    fun foreground(value: Boolean) {
        music.foreground(value)
        if (!value) stop()
        resumed = value
    }

    fun configure(enabled: Boolean, live: Boolean, menu: Boolean, table: Int, voice: Int,
                  choices: VoiceCast, reviewing: Boolean = false, tone: DropTone = DropTone.Jade,
                  actorReading: Boolean = true, buttonSounds: Boolean = true) {
        if (scene == Scene.Table && (cast != choices || this.actorReading != actorReading)) stopReading()
        cast = choices
        this.actorReading = actorReading
        if (this.buttonSounds && !buttonSounds) stop { it == Bus.Navigation }
        this.buttonSounds = buttonSounds
        dropTone = tone
        val next = when {
            !enabled -> Scene.Silent
            menu -> Scene.Menu
            reviewing -> Scene.Study
            live -> Scene.Table
            else -> Scene.Silent
        }
        if (scene != next) {
            // A press belongs to its destination too, but cannot follow a
            // second transition. Never carry a cue into a silent scene.
            reset(keepNavigation = navigationSource == scene && next != Scene.Silent && buttonSounds)
        } else if (roundEnd != null && table == 0) stop()
        scene = next
        if (table == 0 && foley > 0f) stop { !it.speech }
        if (voice == 0 && speech > 0f) stop { it.speech }
        foley = table.coerceIn(0, 100) / 100f
        speech = voice.coerceIn(0, 100) / 100f
    }

    private fun stop(where: (Bus) -> Boolean) {
        if (where(Bus.Table)) {
            handler.removeCallbacks(previewLanding)
            handler.removeCallbacks(previewStick)
            handler.removeCallbacks(previewAward)
        }
        if (where(Bus.Reading)) readingId++
        pendingPreview?.let { if (where(it.bus)) pendingPreview = null }
        streams.removeAll {
            if (where(it.bus)) {
                pool?.stop(it.id)
                true
            } else false
        }
    }

    private fun reset(keepNavigation: Boolean) {
        generation++
        music.cancelPreview()
        handler.removeCallbacksAndMessages(roundToken)
        val finish = roundEnd
        roundEnd = null
        stop { !keepNavigation || it != Bus.Navigation }
        finish?.invoke()
    }
    // Replacing the snapshot may happen in the same frame as entering a
    // scene. This invalidates table events, independently of a fresh press.
    fun resetBoard() = reset(keepNavigation = true)
    fun stop() = reset(keepNavigation = false)
    fun stopReading() = stop { it == Bus.Reading }

    // Called from an accepted action, never on press, scroll or recomposition.
    // Explicit effects (including a cold audition) win over a generic key.
    // Scope this to the callback instead of swallowing the next rapid tap.
    fun click(feedback: ButtonSound, action: () -> Unit) {
        val before = issued
        action()
        if (before == issued) button(feedback)
    }

    private fun playButton(clip: AudioClip, gain: Float, rate: Float = 1f): Boolean {
        if (!buttonSounds || !resumed || foley <= 0f || scene == Scene.Silent) return false
        stop { it == Bus.Navigation }
        navigationSource = scene
        // Do not queue a click against a cold decoder. UI actions never wait
        // for sound, and a later screen should not hear a delayed click.
        return play(clip, gain, bus = Bus.Navigation, rate = rate,
            preview = scene == Scene.Menu, study = scene == Scene.Study)
    }

    fun button(sound: ButtonSound = ButtonSound.Tap) {
        when (sound) {
            ButtonSound.Tap -> playButton(AudioBank.pick, .67f)
            ButtonSound.Ok -> playButton(AudioBank.decide, .55f)
            ButtonSound.Back -> playButton(AudioBank.skip, .51f)
            ButtonSound.Page -> playButton(AudioBank.page, .46f)
            ButtonSound.None -> Unit
        }
    }

    fun navigate(primary: Boolean = false) {
        if (scene == Scene.Menu || scene == Scene.Table) {
            button(if (primary) ButtonSound.Tap else ButtonSound.Back)
        }
    }

    private fun beginPreview() {
        issued++
        stop()
        music.preview(400)
    }

    fun previewButton(sound: ButtonSound) {
        if (!buttonSounds || !resumed || scene != Scene.Menu || foley <= 0f || sound == ButtonSound.None) return
        beginPreview()
        button(sound)
    }

    fun preview(seat: Int) {
        if (seat in 0..4) return previewRole(seat, cast[seat])
        if (scene != Scene.Menu || !resumed) return
        beginPreview()
        when (seat) {
            -1 -> play(auditions.getValue(dropTone).draw(), dropTone.dropGain(0), preview = true)
            -2 -> play(previewDraws.draw(), drawGain(0), preview = true)
            -3 -> {
                play(previewJoins.draw(), .72f, preview = true)
                handler.postDelayed(previewLanding, 70L)
            }
            -4 -> previewStick.run()
            -5 -> {
                play(previewSlams.draw(), 1f, preview = true)
                handler.postDelayed(previewStick, 132L)
            }
            -6 -> {
                play(previewReveals.draw(), .72f, preview = true)
                handler.postDelayed(previewAward, 440L)
            }
        }
    }

    fun previewDrop(tone: DropTone) {
        if (scene != Scene.Menu || !resumed) return
        beginPreview()
        val clip = auditions.getValue(tone).draw()
        fun strike() { play(clip, tone.dropGain(0), preview = true) }
        if (samples[clip.resource] !in decoded) pendingPreview = Pending(clip.resource, Bus.Table, ::strike)
        else strike()
    }

    // A/B the same five discards on the actual output device. Use fixed
    // takes, the current players and the live mixer's pan and voice ducking.
    // No simulated input or updates to either the game or the live decks.
    fun previewRound(tone: DropTone, cast: VoiceCast, onEvent: (String) -> Unit, onEnd: () -> Unit) {
        if (scene != Scene.Menu || !resumed || foley <= 0f || pool == null) {
            onEnd()
            return
        }
        beginPreview()
        roundEnd = onEnd
        music.preview(6700)
        val start = SystemClock.uptimeMillis()
        val clips = tone.clips
        fun cue(ms: Long, text: String, clip: AudioClip, seat: Int, gain: Float = 1f, spoken: Boolean = false) {
            handler.postAtTime({
                if (roundEnd != null && scene == Scene.Menu && resumed) {
                    play(clip, gain, seat, if (spoken) Bus.Voice else Bus.Table, preview = true)
                    if (text.isNotEmpty()) onEvent(text)
                }
            }, roundToken, start + ms)
        }
        cue(0, "上家打牌", clips[1], 3, tone.dropGain(3))
        cue(180, "自家摸牌", AudioBank.draws[1], 0, drawGain(0))
        cue(850, "自家打牌", clips[0], 0, tone.dropGain(0))
        cue(1040, "下家摸牌", AudioBank.draws[0], 1, drawGain(1))
        cue(1640, "下家打牌", clips[3], 1, tone.dropGain(1))
        cue(1930, "对家碰牌", AudioBank.voices[cast[2]].getValue(Call.Pon)[0], 2, spoken = true)
        cue(2290, "", AudioBank.joins[2], 2, .72f)
        cue(2350, "", AudioBank.melds[0], 2, .9f)
        cue(3100, "对家打牌", clips[6], 2, tone.dropGain(2))
        cue(3290, "上家摸牌", AudioBank.draws[3], 3, drawGain(3))
        cue(3990, "上家打牌", clips[4], 3, tone.dropGain(3))
        cue(4180, "自家摸牌", AudioBank.draws[2], 0, drawGain(0))
        cue(4840, "自家立直", AudioBank.voices[cast[0]].getValue(Call.Reach)[0], 0, spoken = true)
        cue(5580, "横放宣言牌", AudioBank.slams[0], 0)
        cue(5712, "立直棒落桌", AudioBank.stick, 0, .64f)
        handler.postAtTime({
            val finish = roundEnd
            roundEnd = null
            finish?.invoke()
        }, roundToken, start + 6700)
    }

    // Listen immediately to the chosen role even if its preference write
    // hasn't returned. Play it at that seat's actual stereo position.
    fun previewRole(seat: Int, role: Int) {
        if (scene != Scene.Menu || !resumed || speech == 0f || seat !in 0..4) return
        val reader = seat == 4
        if (role !in (if (reader) AudioBank.readings.indices else AudioBank.voices.indices)) return
        beginPreview()
        val index = if (reader) 8 + role else role
        val turn = previewIndex[index]
        val take = if (reader) {
            AudioBank.readings[role].getValue(readerDemo[turn % readerDemo.size])
        } else {
            val kind = demoOrder[turn % demoOrder.size]
            val clips = AudioBank.voices[role].getValue(kind)
            clips[(turn / demoOrder.size) % clips.size]
        }
        val bus = if (reader) Bus.Reading else Bus.Voice
        fun speak() {
            if (play(take, if (reader) .96f else 1f, seat, bus, preview = true)) previewIndex[index]++
        }
        if (samples[take.resource] !in decoded) pendingPreview = Pending(take.resource, bus, ::speak)
        else speak()
    }

    fun previewReading(seat: Int, role: Int) {
        if (scene != Scene.Menu || !resumed || speech <= 0f || seat !in 0..3 ||
            role !in AudioBank.actorReadings.indices) return
        beginPreview()
        val turn = actorPreviewIndex[role]
        val clip = AudioBank.actorReadings[role].getValue(actorDemo[turn])
        if (!prepareActor(clip)) return
        // A second tap while the first clip is still decoding asks for the
        // next label. Previewing a call has a separate rotation.
        actorPreviewIndex[role] = (turn + 1) % actorDemo.size
        fun speak() { play(clip, .96f, seat, Bus.Reading, preview = true) }
        if (samples[clip.resource] !in decoded) pendingPreview = Pending(clip.resource, Bus.Reading, ::speak)
        else speak()
    }

    fun select() {
        val now = SystemClock.uptimeMillis()
        if (now - lastPick < 54L) return
        val scanning = now - lastPick < 125L
        lastPick = now
        play(AudioBank.pick, if (scanning) .53f else .84f, rate = variation())
    }

    fun accept(pass: Boolean) {
        if (pass) play(AudioBank.skip, .65f) else play(AudioBank.pick, .84f, rate = 1.04f)
    }

    fun declare(call: SpokenCall) {
        val clip = calls[cast[call.seat]].getValue(call.kind).draw()
        play(clip, 1f, call.seat, Bus.Voice)
    }

    fun deal(fullSpeed: Boolean) {
        stop()
        if (fullSpeed) openTable()
    }

    // On a deliberate first deal the opening key is already sounding.
    fun openTable() { play(AudioBank.deal, .54f) }

    fun offer() { play(AudioBank.offer, .42f) }
    fun settle(winner: Boolean = false) {
        if (winner) play(AudioBank.award, .64f) else play(AudioBank.score, .58f)
    }
    fun bookmark() {
        if (scene == Scene.Table || scene == Scene.Study) playButton(AudioBank.mark, .52f)
    }
    // Only explicit review actions can use this scene. A seek, a cached
    // model answer or a late contact from the replay must remain silent.
    fun page() {
        val now = SystemClock.uptimeMillis()
        if (scene != Scene.Study || now - lastSheet < 175L) return
        if (playButton(AudioBank.page, .46f)) lastSheet = now
    }
    fun decide() { if (scene == Scene.Study) button(ButtonSound.Ok) }
    fun confirm() { if (scene == Scene.Table) playButton(AudioBank.seal, .65f) }
    fun stick(seat: Int) {
        music.stick()
        play(AudioBank.stick, .64f, seat)
    }
    // Tiny rate differences apply only to everyday physical contacts. Neither
    // an actor nor a cue tied to a long animation ever changes pitch.
    private fun variation() = .98f + Random.nextFloat() * .04f
    fun draw(seat: Int, behindStick: Boolean = false) {
        val gain = drawGain(seat) * if (behindStick) .53f else 1f
        play(draws.draw(), gain, seat, rate = variation())
    }
    fun join(seat: Int) { play(joins.draw(), .72f, seat, rate = variation()) }
    fun drop(seat: Int, fast: Boolean) {
        play(drops.getValue(dropTone).draw(), dropTone.dropGain(seat, fast), seat, rate = variation())
    }
    fun slam(seat: Int, fast: Boolean) { play(slams.draw(), if (fast) .82f else 1f, seat) }
    fun meld(seat: Int, fast: Boolean) { play(melds.draw(), if (fast) .8f else .9f, seat, rate = variation()) }
    fun reveal(seat: Int) { play(reveals.draw(), .72f, seat) }
    fun fan(seat: Int, tier: Int) { play(AudioBank.fan, .46f + .08f * tier.coerceIn(1, 3), seat) }

    // Direct audition of the dedicated narrator. Hand results use read().
    fun announce(label: String) {
        val clip = AudioBank.readings[cast.reader][label] ?: return
        play(clip, .92f, bus = Bus.Reading)
    }

    // Tied to the visible result and selected winner via LaunchedEffect.
    // Only one seat owns the whole sequence. Do not switch voices mid-hand
    // if a late decode or configuration change cancels an individual clip.
    suspend fun read(labels: List<String>, seat: Int = 0, onStart: (String) -> Unit = {}) {
        stopReading()
        if (!resumed || scene != Scene.Table || speech <= 0f || seat !in 0..3) return
        val id = readingId
        val actor = actorReading
        val position = if (actor) seat else 0
        val library = if (actor) AudioBank.actorReadings[cast[seat]] else AudioBank.readings[cast.reader]
        val words = labels.mapNotNull { label -> library[label]?.let { label to it } }
        try {
            for ((index, word) in words.withIndex()) {
                val (label, clip) = word
                if (id != readingId || (actor && !prepareActor(clip))) break
                val deadline = SystemClock.uptimeMillis() + if (actor) ACTOR_TIMEOUT_MS else 750L
                while (id == readingId && samples[clip.resource] !in decoded) {
                    if ((actor && clip.resource !in actorCache) || SystemClock.uptimeMillis() >= deadline) return
                    delay(12L)
                }
                if (id != readingId || !play(clip, .96f, position, Bus.Reading)) break
                onStart(label)
                if (id != readingId) break
                if (actor) words.getOrNull(index + 1)?.let { prepareActor(it.second) }
                delay(clip.ms + 55L)
            }
        } finally {
            if (id == readingId) stopReading()
        }
    }

    private fun play(clip: AudioClip, gain: Float, seat: Int = 0, bus: Bus = Bus.Table,
                     rate: Float = 1f, preview: Boolean = false, study: Boolean = false): Boolean {
        val player = pool ?: return false
        val target = when {
            preview -> Scene.Menu
            study -> Scene.Study
            else -> Scene.Table
        }
        if (!resumed || scene != target) return false
        val voice = bus.speech
        val volume = if (voice) speech else foley
        if (volume <= 0f) return false
        // A cold sample or a busy SoundPool is still one explicit request.
        // Do not substitute an unrelated key sound when decoding is late.
        issued++
        val id = samples[clip.resource]
        if (id == null || id !in decoded) {
            if (BuildConfig.DEBUG) Log.w("TableAudio", "not ready ${clip.tag}")
            return false
        }
        val now = SystemClock.uptimeMillis()
        streams.removeAll { it.until <= now }
        // Prefer intelligible calls on small stereo speakers. A voice never
        // changes pitch with game speed. Table accents yield a little space.
        val duck = if (!voice && streams.any { it.bus.speech }) 1f - .29f * speech else 1f
        val level = volume * gain * duck * if (seat != 2) 1f else if (voice) .96f else .89f
        // Preserve a hint of the winner's direction through a longer reading
        // without pushing the quieter syllables to one side.
        val far = when (bus) {
            Bus.Reading -> .87f
            Bus.Voice -> .79f
            else -> .64f
        }
        val left = if (seat == 1) level * far else level
        val right = if (seat == 3) level * far else level
        // Quiet instrumentation fixtures only. A manual soundPreview match
        // and normal play use exactly the levels selected by the player.
        val trim = if (BuildConfig.DEBUG && Game.fixtureDb != null && !Game.fixtureMusic) .002f else 1f
        val stream = player.play(id, left * trim, right * trim, if (voice) 3 else 1, 0, rate)
        if (stream != 0) {
            when {
                preview && bus != Bus.Navigation -> music.preview((clip.ms / rate).toLong() + 220L)
                voice -> music.spoken((clip.ms / rate).toLong())
                clip == AudioBank.score || clip == AudioBank.award -> music.score(clip.ms)
            }
            // In fast play, a ron or a call can interrupt the tail of riichi.
            // Keep its release, but give the new speaker the foreground.
            if (bus == Bus.Voice) for (old in streams) {
                if (old.bus == Bus.Voice) player.setVolume(old.id, old.left * .25f, old.right * .25f)
            }
            streams.add(Stream(stream, bus, now + (clip.ms / rate).toLong() + 28L, left * trim, right * trim))
        }
        if (BuildConfig.DEBUG) {
            val listener = if (bus == Bus.Navigation) testButtonCue ?: testCue else testCue
            listener?.invoke(clip.tag, left, right, rate, stream)
            if (stream == 0) rejected++ else {
                accepted++
                Log.d("TableAudio", "cue $now ${clip.tag} $left $right $rate trim=$trim")
            }
        }
        return stream != 0
    }
}
