package dev.riichi.table

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith

// Independent of the native layout, so a change to the camera must still
// agree with both the rendered pixels and the Compose review controls.
internal class ExpectedTableProjection(width: Float, height: Float) {
    companion object {
        const val FOCAL = 68.5f
        const val EYE_SIN = .65f
        const val EYE_COS = 0.759934208f
        const val HEIGHT = 18.62f
        const val MIN_WIDTH = HEIGHT * 4 / 3
        const val RISE = 1.55f
        const val RAIL_RATIO = .804f
        const val RAIL_WIDTH = .81f
        const val MAX_FELT_RADIUS = 15.5f
        const val RIVER_RADIUS = 7.22f
        const val FIRST = 4.075f
        const val TILE = RIVER_RADIUS / (FIRST + .66f + 2 * 1.35f)
    }
    val unit = minOf(height / HEIGHT, width / MIN_WIDTH)
    val centerY = height / 2 - RISE * unit
    val riverBottom = screenY(-RIVER_RADIUS, 0f)
    val railRadius = minOf(RAIL_RATIO * width / (2 * unit), MAX_FELT_RADIUS + RAIL_WIDTH)

    fun scale(y: Float, z: Float) = unit * FOCAL / (FOCAL + EYE_SIN * y - EYE_COS * z)
    fun screenY(y: Float, z: Float) = centerY - (EYE_COS * y + EYE_SIN * z) * scale(y, z)

    // A horizontal slice of the felt gets wider towards the viewer.
    fun feltScale(screenY: Float) = unit + (screenY - centerY) * EYE_SIN / (EYE_COS * FOCAL)
}

/** Headless QA fixture. No Activity, display capture, input or player's saved game. */
@RunWith(AndroidJUnit4::class)
class RiverGpuTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val counts = listOf(12, 13, 19)

    private fun report(message: String) {
        runner.sendStatus(2, Bundle().apply { putString("stream", "\nRiverGpu $message\n") })
    }

    // Exercise the same long-hand strategy as the foreground test. A draw
    // after the last discard is optional when the live wall is exhausted.
    private fun fixtures(): List<JSONObject> = MatchRules().use { rules ->
        for (seed in 1L..48L) {
            var board = rules.open(seed)
            val stops = mutableMapOf<Int, JSONObject>()
            var step = 0
            while (!board.settled() && step++ < 320) {
                val east = board.getJSONArray("players").getJSONObject(0)
                val count = east.getJSONArray("river").length()
                val choices = List(4) { longRiverChoice(board, it) }
                if (count in counts && (count == counts.last() || (choices[0] >= 0 &&
                    board.actions().getJSONObject(choices[0]).getString("type") == "dahai"))) {
                    stops[count] = board.forPlayer()
                    if (stops.size == counts.size) {
                        report("seed=$seed steps=$step")
                        return@use counts.map { stops.getValue(it) }
                    }
                }
                board = rules.advance(choices)
            }
        }
        error("No isolated legal hand reached East river counts $counts")
    }

    private fun atlas(): ByteBuffer {
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = false
        }
        val bitmap = context.assets.open("atlas.png").use {
            checkNotNull(BitmapFactory.decodeStream(it, null, opts))
        }
        try {
            check(bitmap.width == 2048 && bitmap.height == 3072 && bitmap.rowBytes == 8192)
            return ByteBuffer.allocateDirect(bitmap.byteCount).also {
                bitmap.copyPixelsToBuffer(it)
                it.rewind()
            }
        } finally {
            bitmap.recycle()
        }
    }

    // Some gralloc implementations pad every row except the last one.
    private fun read(image: Image, width: Int, height: Int): Bitmap {
        check(image.width == width && image.height == height &&
            image.format == PixelFormat.RGBA_8888 && image.planes.size == 1) {
            "Unexpected image ${image.width}x${image.height} format=${image.format}"
        }
        val plane = image.planes[0]
        check(plane.pixelStride == 4 && plane.rowStride >= width * 4) {
            "Unexpected pixel stride=${plane.pixelStride}, row stride=${plane.rowStride}"
        }
        val source = plane.buffer.duplicate()
        val start = source.position()
        val limit = source.limit()
        val packed = ByteBuffer.allocate(width * height * 4)
        repeat(height) { row ->
            val offset = start + row * plane.rowStride
            source.limit(limit)
            source.position(offset)
            source.limit(offset + width * 4)
            packed.put(source)
        }
        packed.rewind()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            copyPixelsFromBuffer(packed)
        }
    }

    private fun nextImage(reader: ImageReader, available: Semaphore): Image {
        val deadline = SystemClock.elapsedRealtime() + 5000
        while (available.tryAcquire((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0),
                TimeUnit.MILLISECONDS)) {
            reader.acquireLatestImage()?.let { return it }
        }
        error("ImageReader did not deliver RGBA_8888 within 5 s")
    }

    private fun ivory(c: Int) = Color.red(c) > 185 && Color.green(c) > 165 && Color.blue(c) > 135

    // The first six self discards in this fixture are upright. Measure the
    // actual outer edges of the row, independently of the JNI hit rectangles.
    private fun verifyWideRiver(bitmap: Bitmap, camera: ExpectedTableProjection) {
        val tile = ExpectedTableProjection.TILE
        val y = -ExpectedTableProjection.FIRST * tile
        val z = .62f * tile
        val cy = camera.screenY(y, z).roundToInt()
        val pitch = camera.scale(y, z) * tile
        fun edge(direction: Int): Int {
            // Start on the felt between the self and side rivers. Require a
            // short run of ivory to reject a single highlight on the cloth.
            for (offset in (3.35f * pitch).roundToInt() downTo 1) {
                val x = bitmap.width / 2 + direction * offset
                if ((-3..3).count { ivory(bitmap.getPixel(x, cy + it)) } >= 4) return x
            }
            error("No first-row edge at y=$cy direction=$direction")
        }
        val measured = (edge(1) - edge(-1) + 1) / (5 * 1.026f + 1)
        // Original 0.10.0 projection, evaluated at the same face height.
        val oldTile = 7.52f / 7.86f
        val original = bitmap.height / 22f * oldTile * 68f / (68f - oldTile * (.5f * 4.5f + .8660254f * .62f))
        check(measured > original * 1.10f) { "River tile width $measured px vs previous $original px" }
        report("wide river tile width=$measured previous=$original")
    }

    // Project a patch strictly inside each face. Check for actual ivory pixels
    // before comparing patches so a blank or stale output cannot pass.
    private fun patch(bitmap: Bitmap, index: Int, camera: ExpectedTableProjection): IntArray {
        val row = minOf(2, index / 6)
        val tile = ExpectedTableProjection.TILE
        val x = (index - 6 * row - 2.5f) * 1.026f
        val y = -(ExpectedTableProjection.FIRST + row * 1.35f) * tile
        val z = .62f * tile
        val scale = tile * camera.scale(y, z)
        val cx = (bitmap.width / 2f + x * scale).roundToInt()
        val cy = camera.screenY(y, z).roundToInt()
        val radius = (.43f * scale).roundToInt()
        val side = 2 * radius + 1
        return IntArray(side * side).also { pixels ->
            bitmap.getPixels(pixels, 0, side, cx - radius, cy - radius, side, side)
            check(pixels.count(::ivory) > pixels.size / 10) { "Missing river tile ${index + 1} near ($cx,$cy)" }
        }
    }

    private fun verifyEdges(bitmap: Bitmap, camera: ExpectedTableProjection) {
        val w = bitmap.width
        val h = bitmap.height
        // Detect a cropped viewport, including black padding at the right edge.
        for (edge in 0..3) {
            val lit = (1..48).count { i ->
                val x = when (edge) { 0 -> 3; 1 -> w - 4; else -> w * i / 49 }
                val y = when (edge) { 2 -> 3; 3 -> h - 4; else -> h * i / 49 }
                val c = bitmap.getPixel(x, y)
                Color.red(c) + Color.green(c) + Color.blue(c) > 12
            }
            check(lit >= 40) { "Black frame boundary edge=$edge samples=$lit/48" }
        }
        // Sample either side of each projected outer bevel. Ignore the edge
        // itself, which can blend room and wood differently on the two GPUs.
        for (fraction in listOf(.35f, .50f, .65f)) {
            val y = (h * fraction).roundToInt()
            val scale = camera.feltScale(y.toFloat())
            val margin = w / 2f - camera.railRadius * scale
            for (right in listOf(false, true)) {
                fun pixel(distance: Float): Int {
                    val x = distance.roundToInt()
                    return bitmap.getPixel(if (right) w - 1 - x else x, y)
                }
                val dark = (1..12).count { i ->
                    val c = pixel(margin * i / 13)
                    maxOf(Color.red(c), Color.green(c), Color.blue(c)) < 65
                }
                val wood = (1..12).count { i ->
                    val c = pixel(margin + scale * (.10f + i * .046f))
                    Color.red(c) > Color.green(c) + 15 && Color.green(c) > Color.blue(c)
                }
                check(dark >= 10 && wood >= 9) {
                    "Missing side margin or rail at y=$y right=$right margin=$margin room=$dark/12 wood=$wood/12"
                }
            }
        }
    }

    private fun render(width: Int, height: Int, gles: Boolean, boards: List<JSONObject>, pixels: ByteBuffer,
                       meterDirectory: File? = null) {
        val api = if (gles) "OpenGL ES 3" else "Vulkan"
        val prefix = "${if (gles) "gles" else "vk"}-${width}x$height"
        val camera = ExpectedTableProjection(width.toFloat(), height.toFloat())
        val directory = meterDirectory ?: File(context.cacheDir, "river-gpu").apply { mkdirs() }
        val available = Semaphore(0)
        ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3).use { reader ->
            reader.setOnImageAvailableListener({ available.release() }, Handler(Looper.getMainLooper()))
            val handle = TableNative.create(reader.surface, pixels, 2048, 3072, gles)
            check(handle != 0L) { "$prefix native create failed, see RiichiTable log" }
            try {
                var first: FloatArray? = null
                var baseline = emptyList<IntArray>()
                boards.forEachIndexed { step, board ->
                    val layout = TableNative.draw(handle, width, height, tableFrame(board, -1))
                    val actual = TableNative.backend(handle)
                    check(actual == api) { "$prefix expected $api, got $actual after draw. See RiichiTable log" }
                    check(layout.size == 16 + board.getJSONArray("hand").length() * 4) {
                        "$prefix draw returned ${layout.size} floats for frame=$step"
                    }
                    val bitmap = nextImage(reader, available).use { read(it, width, height) }
                    try {
                        fun save(suffix: String) {
                            val png = File(directory, "$prefix$suffix.png")
                            png.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                            report("cache/${directory.name}/${png.name} backend=$actual")
                        }
                        if (meterDirectory != null) {
                            save("")
                            return@forEachIndexed
                        }
                        val count = counts[step]
                        val dial = layout.copyOf(4)
                        check(dial.all { it.isFinite() && it > 0f } && abs(dial[0] - width / 2f) < .1f)
                        val tile = camera.unit * ExpectedTableProjection.TILE
                        check(abs(dial[1] - (camera.centerY + .05f * tile)) < .1f &&
                            abs(dial[2] - 6.58f * .81f * camera.unit) < .1f && abs(layout[7] - camera.riverBottom) < .1f) {
                            "$prefix inconsistent camera at $count, dial=${dial.contentToString()} bottom=${layout[7]}"
                        }
                        if (step == 0 && width * 9 == height * 20) verifyWideRiver(bitmap, camera)
                        check(first == null || dial.contentEquals(first)) { "$prefix dial moved at $count" }
                        first = dial
                        if ((!gles && width == 1152) || (gles && width == 1600 && count == 19)) save("-$count")
                        verifyEdges(bitmap, camera)
                        val patches = List(count) { patch(bitmap, it, camera) }
                        if (step == 0) baseline = patches
                        baseline.forEachIndexed { i, ref ->
                            val now = patches[i]
                            check(now.size == ref.size && ref.indices.count { ref[it] != now[it] } <= ref.size / 100) {
                                "$prefix river face ${i + 1} changed at count=$count"
                            }
                        }
                        if (!gles && width <= 1152 && count == 19) {
                            // Draw the production HUD only after raw GPU assertions.
                            TableArt(context.resources).draw(Canvas(bitmap), board, layout, "对手",
                                width.toFloat(), height.toFloat(), review = false, discardSeat = null)
                            save("-$count-hud")
                        }
                        report("$prefix count=$count backend=$actual dial=${dial.contentToString()}")
                    } finally {
                        bitmap.recycle()
                    }
                }
            } finally {
                reader.setOnImageAvailableListener(null, null)
                TableNative.destroy(handle)
            }
        }
    }

    private fun runBackend(gles: Boolean) {
        check(BuildConfig.DEBUG && context.packageName.endsWith(".qa"))
        val boards = fixtures()
        val pixels = atlas()
        for (width in listOf(960, 1152, 1600)) {
            try {
                render(width, 720, gles, boards, pixels)
            } catch (error: Exception) {
                throw AssertionError("RGBA_8888 ${width}x720 forceGles=$gles: ${error.message}", error)
            }
        }
    }

    @Test(timeout = 120_000L) fun vulkan() = runBackend(false)
    @Test(timeout = 120_000L) fun gles() = runBackend(true)

    @Test(timeout = 120_000L) fun meter() {
        check(BuildConfig.DEBUG && context.packageName.endsWith(".qa"))
        val board = MatchRules().use { rules ->
            var state = rules.open(42L)
            repeat(49) {
                val moves = state.getJSONArray("fallback")
                state = rules.advance(List(4) { moves.getInt(it) })
            }
            state.forPlayer()
        }
        val players = List(4) { board.getJSONArray("players").getJSONObject(it) }
        val ready = players.indices.filter { players[it].getBoolean("riichi") }
        report("seed=42 step=49 left=${board.getInt("left")} riichi=$ready scores=${players.map { it.getInt("score") }}")
        check(ready.size == 1)
        val directory = File(context.cacheDir, "meter-${UUID.randomUUID()}").apply { check(mkdirs()) }
        report("cache/${directory.name}")
        val pixels = atlas()
        render(1920, 1200, false, listOf(board), pixels, directory)
        render(1440, 792, true, listOf(board), pixels, directory)
    }
}
