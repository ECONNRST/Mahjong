package dev.riichi.table

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.view.Choreographer
import android.view.Surface
import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import kotlin.math.roundToInt

internal object TableNative {
    init { System.loadLibrary("table") }
    @Volatile internal var fixtureGles = false
    external fun create(surface: Surface, atlas: ByteBuffer, w: Int, h: Int, forceGles: Boolean): Long
    external fun draw(handle: Long, width: Int, height: Int, data: IntArray): FloatArray
    external fun animate(handle: Long, width: Int, height: Int, data: IntArray?,
                         frameNanos: Long, motion: Boolean): FloatArray
    external fun destroy(handle: Long)
    external fun backend(handle: Long): String
}

// scene.hpp uses RiichiEnv physical IDs. Use copy 1 for ordinary fives.
private fun tileId(pai: String): Int {
    if (pai.length == 1) {
        val honor = "ESWNPFC".indexOf(pai[0])
        require(honor >= 0)
        return 108 + honor * 4
    }
    val suit = "mps".indexOf(pai[1])
    val rank = pai[0] - '1'
    require(suit >= 0 && rank in 0..8)
    return suit * 36 + rank * 4 + if (rank == 4 && !pai.endsWith('r')) 1 else 0
}

private fun JSONArray.tiles() = MutableList(length()) { tileId(getString(it)) }

private fun MutableList<Int>.appendMeld(meld: JSONObject, seat: Int, events: JSONArray) {
    val type = meld.getString("type")
    val tiles = meld.getJSONArray("tiles").tiles()
    var sideways = -1
    var stacked = -1
    if (type == "ankan") {
        // Leave the red five visible even if the engine supplies an unsorted quad.
        tiles.sort()
        tiles[1] = tiles.first()
        tiles[0] = -1
        tiles[3] = -1
    } else {
        val called = tileId(meld.getString("called"))
        if (type == "kakan") {
            // The engine sorts the quad, losing the position of the added tile.
            val added = (events.length() - 1 downTo 0).firstNotNullOf { i ->
                val event = events.getJSONObject(i)
                if (event.getString("type") == "kakan" && event.getInt("actor") == seat)
                    tileId(event.getString("pai")).takeIf { it / 4 == called / 4 }
                else null
            }
            require(tiles.remove(added))
            stacked = tiles.size
            tiles.add(added)
        }
        require(tiles.remove(called))
        sideways = when ((meld.getInt("target") - seat + 4) % 4) {
            3 -> 0
            2 -> 1
            1 -> if (type == "daiminkan") 3 else 2
            else -> error("副露来源座位无效")
        }
        tiles.add(sideways, called)
    }
    add(tiles.size)
    addAll(tiles)
    add(sideways)
    add(stacked)
}

// Keep the wire order in sync with Scene::update and Seat::read in scene.hpp.
internal fun tableFrame(
    board: JSONObject, selected: Int, fast: Boolean = false, meter: JSONObject = board,
    replayReveal: Boolean = false, finishReveal: Boolean = false
): IntArray {
    val seats = board.getJSONArray("players")
    val events = board.getJSONArray("events").getJSONArray(0)
    val hand = board.getJSONArray("hand").tiles()
    val dora = board.getJSONArray("dora").tiles()
    // Only settlement publishes concealed tiles. The winning copy is not in
    // the concealed array, including on tsumo. Retain its physical red face.
    val wins = board.optJSONObject("result")?.optJSONArray("wins")
    var reveal = 0
    val open = if (wins == null || wins.length() == 0) null else arrayOfNulls<List<Int>>(4).also { hands ->
        repeat(minOf(wins.length(), 3)) { i ->
            val win = wins.optJSONObject(i) ?: return@repeat
            val k = win.optInt("actor", -1)
            if (k !in hands.indices || hands[k] != null) return@repeat
            val closed = win.optJSONArray("hand") ?: return@repeat
            val tile = win.opt("pai") as? String ?: return@repeat
            if (closed.length() !in 1..13 || closed.length() % 3 != 1) return@repeat
            hands[k] = closed.tiles().apply { add(tileId(tile)) }
            reveal = reveal or ((i + 1) shl (7 + 2 * k))
        }
        if (replayReveal) reveal = reveal or 0x8000
        if (finishReveal) reveal = reveal or 0x10000
    }
    var last = -1
    var eventKind = 0
    var actor = -1
    for (i in events.length() - 1 downTo 0) {
        val event = events.getJSONObject(i)
        val type = event.getString("type")
        if (eventKind == 0) {
            eventKind = when (type) {
                "tsumo" -> 1
                "dahai" -> 2
                "chi" -> 3
                "pon" -> 4
                "daiminkan" -> 5
                "ankan" -> 6
                "kakan" -> 7
                "reach" -> 8
                "hora" -> 9
                "ryukyoku" -> 10
                else -> 0
            }
            if (eventKind != 0) actor = event.optInt("actor", -1)
        }
        when (type) {
            "dahai" -> { last = event.getInt("actor"); break }
            "chi", "pon", "daiminkan", "kakan", "ankan", "hora", "ryukyoku", "start_kyoku" -> break
        }
    }
    val index = if (last < 0) -1 else seats.getJSONObject(last).getJSONArray("river").length() - 1
    val drawn = when {
        board.getBoolean("drawn") -> 0
        eventKind == 1 && actor in 1..3 && seats.getJSONObject(actor).getInt("count") % 3 == 2 -> actor
        else -> -1
    }
    val tsumogiri = index >= 0 && seats.getJSONObject(last).getJSONArray("river")
        .getJSONObject(index).optBoolean("tsumogiri")
    return buildList<Int> {
        add(selected.takeIf { it in hand.indices } ?: -1)
        add(if (drawn == 0) hand.lastIndex else -1)
        add(last)
        add(index)
        add(dora.size)
        addAll(dora)
        repeat(4) { seat ->
            val player = seats.getJSONObject(seat)
            val exposed = open?.get(seat)
            if (exposed != null) {
                add(exposed.size)
                addAll(exposed)
            } else if (seat == 0) {
                add(hand.size)
                addAll(hand)
            } else {
                val count = player.getInt("count")
                add(count)
                repeat(count) { add(-1) }
            }
            val river = player.getJSONArray("river")
            add(river.length())
            var reach = -1
            repeat(river.length()) { i ->
                val drop = river.getJSONObject(i)
                add(tileId(drop.getString("pai")))
                if (drop.getBoolean("reach")) reach = i
            }
            add(reach)
            val melds = player.getJSONArray("melds")
            add(melds.length())
            repeat(melds.length()) { appendMeld(melds.getJSONObject(it), seat, events) }
        }
        // Only public motion cues. Never read another player's tsumo tile.
        add(drawn)
        add(eventKind)
        add(actor)
        add(if (fast) 1 else 0)
        add(if (tsumogiri) 1 else 0)
        // An accepted declaration stays on its owner's physical score bezel
        // even if the sideways discard has since been taken into a meld.
        val players = meter.getJSONArray("players")
        var flags = if (board.settled()) 16 or reveal else 0
        repeat(4) { k ->
            val player = players.getJSONObject(k)
            add(player.optInt("score", 25000))
            if (player.optBoolean("riichi")) flags = flags or (1 shl k)
        }
        add(meter.optInt("oya") and 3)
        add(meter.optInt("wind") and 3)
        add(((meter.optInt("kyoku", 1) - 1) and 3) + 1)
        add(meter.optInt("left").coerceIn(0, 99))
        add(if (meter === board) currentSeat(board) else last)
        add(flags)
        add(0) // Drag displacement is patched without walking the board on every move.
    }.toIntArray()
}

private const val ATLAS_WIDTH = 2048
private const val ATLAS_HEIGHT = 3072

private fun loadAtlas(assets: AssetManager): ByteBuffer {
    val options = BitmapFactory.Options().apply {
        inScaled = false
        inMutable = true
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inPremultiplied = false // Both renderers blend with SRC_ALPHA.
    }
    val bitmap = assets.open("atlas.png").use {
        checkNotNull(BitmapFactory.decodeStream(it, null, options))
    }
    try {
        check(bitmap.width == ATLAS_WIDTH && bitmap.height == ATLAS_HEIGHT &&
            bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.rowBytes == ATLAS_WIDTH * 4)
        recessWhiteDragon(bitmap, table = true)
        return ByteBuffer.allocateDirect(bitmap.byteCount).apply {
            bitmap.copyPixelsToBuffer(this)
            rewind()
        }
    } finally {
        bitmap.recycle()
    }
}

internal class TableState(val data: IntArray, val round: String, val motion: Boolean) {
    fun dragged(px: Int, armed: Boolean = false, declaring: Boolean = false): TableState {
        if (data.first() < 0 || px <= 0) return this
        val copy = data.copyOf()
        copy[copy.lastIndex] = px
        // The penultimate word is transient presentation state. A preview
        // never appends a discard, alters the legal actions or spends a stick.
        if (armed) {
            val flags = copy.lastIndex - 1
            copy[flags] = copy[flags] or 32
            if (declaring) copy[flags] = copy[flags] or 64
        }
        return TableState(copy, round, motion)
    }
}
private class Request(val state: TableState, val width: Int, val height: Int, val epoch: Long) {
    val submitted = System.nanoTime()
}

// The physical score meter travels with the table. Hit targets and marks
// must also wait for the matching Surface projection after a resize.
internal class TableProjection(val viewport: IntSize, val coords: FloatArray) {
    fun at(size: IntSize) = if (viewport == size) coords else FloatArray(0)
}

// Main thread. Changes within one vsync collapse to the last request. The epoch
// preserves a jump across a resize, review or new deal even when frames coalesce.
private class TableRenderer(
    private val assets: AssetManager,
    private val onLayout: (TableProjection) -> Unit,
    private val onBackend: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var active: Window? = null
    private var state: TableState? = null
    private var epoch = 0L
    private var cachedAtlas = WeakReference<ByteBuffer>(null)

    // Render threads only. A replacement window can reuse an in-progress
    // decode without pinning 24 MiB while the activity is in the background.
    @Synchronized private fun pixels(): ByteBuffer =
        cachedAtlas.get() ?: loadAtlas(assets).also { cachedAtlas = WeakReference(it) }

    fun attach(surface: Surface, width: Int, height: Int, hz: Float, peak: Float): Window {
        close()
        val window = Window(surface, hz, peak)
        active = window
        window.resize(width, height)
        return window
    }

    fun update(newState: TableState) {
        val previous = state
        if (previous === newState) return
        val jump = previous == null || previous.motion != newState.motion || previous.round != newState.round
        if (jump) epoch++
        else if (newState.data.contentEquals(previous?.data)) return
        state = newState
        active?.submit()
    }

    fun close() { active?.close() }

    inner class Window(private val target: Surface, hz: Float, private val peak: Float) :
        Choreographer.FrameCallback {
        private val thread = HandlerThread("RiichiTable", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        private val queue = Handler(thread.looper)
        private var width = 0
        private var height = 0
        private var lastLayout: TableProjection? = null
        private var lastBackend = ""
        @Volatile private var latest: Request? = null
        @Volatile private var nativeStarted = false
        private val released = CountDownLatch(1)

        fun resize(w: Int, h: Int) {
            if (active !== this || (w == width && h == height)) return
            width = w
            height = h
            epoch++
            submit()
        }

        fun submit() {
            val data = state ?: return
            latest = if (width > 0 && height > 0) Request(data, width, height, epoch) else null
            queue.removeCallbacks(invalidate)
            queue.post(if (latest != null) invalidate else clearRate)
        }

        // Everything below except close() and posted UI callbacks runs on the
        // window's own Looper. Native borrows atlas pixels until destroy().
        private var handle = 0L
        private var atlas: ByteBuffer? = null
        private var drawn: Request? = null
        private var scheduled = false
        private var animating = false
        private var firstInterval = false
        private var previousSample = 0L
        private var previousVsync = 0L
        private var offset = 0L
        private var backend = ""
        private val stats = if (BuildConfig.DEBUG) MotionStats(hz) else null
        private var hinted = false
        private val clearRate = Runnable { hint(false) }

        // The OS may ignore this vote. Never request a non-seamless mode
        // change. Keep adjacent draws/discards in one burst without polling.
        private fun hint(enabled: Boolean) {
            if (Build.VERSION.SDK_INT < 31 || peak <= 0f || hinted == enabled) return
            try {
                target.setFrameRate(if (enabled) peak else 0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
                hinted = enabled
            } catch (_: RuntimeException) {
                // A rejected hint must not interrupt the game.
            }
        }

        private val invalidate = Runnable {
            val request = latest ?: return@Runnable
            if (request === drawn) return@Runnable
            // Give a sleeping display the rate vote before requesting vsync.
            if (!animating && request.state.motion && request.epoch == drawn?.epoch) {
                queue.removeCallbacks(clearRate)
                hint(true)
            }
            schedule()
        }

        private fun schedule() {
            if (!scheduled) {
                scheduled = true
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        override fun doFrame(frameTimeNanos: Long) {
            val arrival = System.nanoTime()
            scheduled = false
            var request = latest ?: return
            try {
                if (handle == 0L) {
                    val pixels = pixels()
                    val forceGles = BuildConfig.DEBUG && TableNative.fixtureGles
                    // Publish before rechecking latest. If close() didn't see us
                    // enter native work, we must see its null request and exit.
                    nativeStarted = true
                    if (latest == null) return
                    atlas = pixels
                    handle = TableNative.create(target, pixels, ATLAS_WIDTH, ATLAS_HEIGHT, forceGles)
                    check(handle != 0L) { "牌桌初始化失败" }
                    request = latest ?: return
                }
                val changed = request !== drawn
                val animate = request.state.motion && drawn?.epoch == request.epoch
                // A cold callback can carry a vsync older than this action.
                // Never backdate the start of a newly created native track.
                val stale = animate && !animating && frameTimeNanos < request.submitted
                val first = animate && firstInterval && !changed
                val step = (frameTimeNanos - previousVsync).coerceAtLeast(0L)
                offset = when {
                    !animate || !animating -> 0L
                    // Soften only the first jump. Recover at most 20% per
                    // subsequent tick without changing the game or audio clock.
                    first -> ((frameTimeNanos - previousSample - 25_000_000L) / 2)
                        .coerceIn(0L, 24_000_000L)
                    else -> (offset - step / 5).coerceAtLeast(0L)
                }
                val sample = maxOf(previousSample, if (stale) arrival else frameTimeNanos - offset)
                val start = if (stats != null) System.nanoTime() else 0L
                val cpu = if (stats != null) Debug.threadCpuTimeNanos() else 0L
                val output = TableNative.animate(handle, request.width, request.height,
                    if (changed) request.state.data else null, sample, animate)
                check(output.isNotEmpty()) { "牌桌绘制失败" }
                val more = output.last() != 0f
                val wall = if (stats != null) System.nanoTime() - start else 0L
                val drawCpu = if (stats != null) Debug.threadCpuTimeNanos() - cpu else 0L
                previousSample = sample
                previousVsync = frameTimeNanos
                firstInterval = more && !animating
                animating = more
                if (more && latest != null) schedule()
                if (changed || !more) {
                    queue.removeCallbacks(clearRate)
                    if (more) hint(true)
                    else if (hinted) queue.postDelayed(clearRate, 700L)
                }
                stats?.record(frameTimeNanos, animate, more, wall, drawCpu, changed,
                    arrival - frameTimeNanos, stale, first && offset > 0)
                if (stats != null && stats.shouldReport()) stats.report()
                drawn = request
                // Native fallback is one-way. Check once at the end of each
                // animation, including single-frame updates, until GLES wins.
                val driver = if (backend.isEmpty() || (!more && backend == "Vulkan"))
                    TableNative.backend(handle) else backend
                if (changed || backend != driver) {
                    backend = driver
                    // JNI returns the final hit targets, independent of animation time.
                    val layout = output.copyOf(output.lastIndex)
                    main.post {
                        if (latest === request) {
                            if (lastBackend != driver) {
                                lastBackend = driver
                                onBackend(driver)
                            }
                            val size = IntSize(request.width, request.height)
                            val previous = lastLayout
                            if (previous == null || previous.viewport != size || !layout.contentEquals(previous.coords)) {
                                val projection = TableProjection(size, layout)
                                lastLayout = projection
                                onLayout(projection)
                            }
                        }
                    }
                }
            } catch (e: Throwable) {
                hint(false)
                main.post { if (latest === request) onError(e.message ?: "牌桌加载失败") }
            }
        }

        // SurfaceHolder requires native window access to end before return.
        // Atlas decoding, diagnostics and Looper shutdown need no UI wait.
        fun close() {
            if (active !== this) return
            active = null
            latest = null
            queue.removeCallbacks(invalidate)
            queue.postAtFrontOfQueue {
                try {
                    queue.removeCallbacks(clearRate)
                    hint(false)
                    if (scheduled) Choreographer.getInstance().removeFrameCallback(this)
                    if (handle != 0L) TableNative.destroy(handle)
                } finally {
                    atlas = null
                    released.countDown()
                    thread.quitSafely()
                }
                stats?.finish()
            }
            if (nativeStarted) released.await()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TableSurface(
    board: JSONObject,
    selected: Int,
    onLayout: (TableProjection) -> Unit,
    onBackend: (String) -> Unit,
    onError: (String) -> Unit,
    motion: Boolean = true,
    fast: Boolean = false,
    dragPx: Float = 0f,
    meter: JSONObject = board,
    armed: Boolean = false,
    declaring: Boolean = false,
    source: String = "",
    replayReveal: Boolean = false,
    finishReveal: Boolean = false
) {
    val assets = LocalContext.current.assets
    val view = LocalView.current
    val layout = rememberUpdatedState(onLayout)
    val backend = rememberUpdatedState(onBackend)
    val error = rememberUpdatedState(onError)
    val renderer = remember {
        TableRenderer(assets, { layout.value(it) }, { backend.value(it) }, { error.value(it) })
    }
    val base = remember(board, selected, motion, fast, meter, source, replayReveal, finishReveal) {
        runCatching {
            // start_game, start_kyoku, ...  The opening event is stable within
            // a deal and includes the visible starting hand, even for a restart.
            val round = board.getJSONArray("events").getJSONArray(0).optJSONObject(1).toString()
            TableState(tableFrame(board, selected, fast, meter, replayReveal, finishReveal), source + round, motion)
        }
    }
    val offset = dragPx.roundToInt()
    val data = remember(base, offset, armed, declaring) { base.map { it.dragged(offset, armed, declaring) } }
    SideEffect { data.onSuccess(renderer::update).onFailure { onError(it.message ?: "牌局数据异常") } }
    DisposableEffect(renderer) { onDispose { renderer.close() } }
    AndroidExternalSurface(modifier = Modifier.fillMaxSize(), isOpaque = true) {
        onSurface { surface, width, height ->
            val display = view.display
            val hz = display?.refreshRate ?: 0f
            val mode = display?.mode
            val peak = if (Build.VERSION.SDK_INT >= 31 && mode != null) {
                maxOf(mode.refreshRate, mode.alternativeRefreshRates.maxOrNull() ?: 0f).coerceAtMost(120f)
            } else 0f
            val window = renderer.attach(surface, width, height, hz, peak)
            surface.onChanged { w, h -> window.resize(w, h) }
            surface.onDestroyed { window.close() }
        }
    }
}
