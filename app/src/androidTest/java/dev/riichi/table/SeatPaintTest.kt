package dev.riichi.table

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class SeatPaintTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    // Dealer across the table goes negative on a non-dealer baiman tsumo.
    // The winner isn't the human and the rank order differs from seat order.
    private val board = JSONObject("""
        {"oya":2,"done":true,"result":{
          "before":[36500,26400,3200,33900],"deltas":[-4000,-4000,-8000,16000],
          "scores":[32500,22400,-4800,49900],"wins":[{"actor":3,"target":3}]}}
    """)
    private val seats = List(4) { SeatScore(board, "Miai", it) }

    @Test
    fun fourSeatsRollAndSettle() {
        assertEquals(listOf(.5f, .824f, .5f, .176f), seats.map { it.x })
        assertEquals(listOf(.835f, .5f, .165f, .5f), seats.map { it.y })
        assertEquals(listOf("自家", "Miai 下家", "Miai 对家", "Miai 上家"), seats.map { it.name })
        assertEquals(listOf("西", "北", "东", "南"), seats.map { it.wind })
        assertEquals(listOf("第2名", "第3名", "第4名", "第1名"), seats.map { it.rank })
        assertEquals(listOf(false, false, false, true), seats.map { it.winner })
        assertEquals(listOf("−4,000", "−4,000", "−8,000", "+16,000"), seats.map { it.change })
        assertEquals(listOf("36,500", "26,400", "3,200", "33,900"), seats.map { it.reels.first().text.reversed() })
        assertEquals(listOf("32,500", "22,400", "−4,800", "49,900"), seats.map { it.reels.last().text.reversed() })

        val res = context.resources
        val art = SeatArt(res.getFont(R.font.hud_score), res.getFont(R.font.hud_seal))
        // Heights exclude the button bar, exactly as in the on-screen component.
        for (width in listOf(1200, 1440, 2000)) checkLayout(art, width, (900 * .86f).roundToInt())
    }

    private data class Marks(val header: Int, val number: Int, val change: Int)

    private fun checkLayout(art: SeatArt, w: Int, h: Int) {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val pixels = IntArray(w * h)
        val halfWidth = minOf(.265f * w, .52f * h) / 2
        val halfHeight = .13f * h
        val bounds = listOf(.5f to .835f, .824f to .5f, .5f to .165f, .176f to .5f).map { (x, y) ->
            Rect((x * w - halfWidth).roundToInt() - 2, (y * h - halfHeight).roundToInt() - 2,
                (x * w + halfWidth).roundToInt() + 2, (y * h + halfHeight).roundToInt() + 2)
        }
        fun frame(ms: Int): List<Marks> {
            bitmap.eraseColor(Color.TRANSPARENT)
            art.draw(canvas, seats, w.toFloat(), h.toFloat(), ms.toFloat())
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            if (ms == 0) {
                assertTrue(pixels.all { it == 0 })
                return emptyList()
            }
            // Account for every non-transparent pixel. This also checks that
            // the middle of the table and all four margins remain untouched.
            var remaining = pixels.count { it ushr 24 != 0 }
            val marks = bounds.mapIndexed { seat, rect ->
                var area = 0
                var header = 1
                var number = 1
                var change = 1
                var colored = 0
                val ink = if (seat == 3) 0xffffd584.toInt() else 0xffff9479.toInt()
                for (y in rect.top until rect.bottom) {
                    val dy = (y - rect.centerY()) / halfHeight
                    for (x in rect.left until rect.right) {
                        val pixel = pixels[y * w + x]
                        if (pixel ushr 24 != 0) area++
                        when {
                            dy < -.44f -> header = 31 * header + pixel
                            dy >= -.35f && dy <= .35f -> number = 31 * number + pixel
                            dy > .41f && dy < .88f -> {
                                change = 31 * change + pixel
                                if (pixel == ink) colored++
                            }
                        }
                    }
                }
                val tag = "width=$w ms=$ms seat=$seat"
                assertTrue("Missing or misplaced plaque $tag", area > rect.width() * rect.height() * .88f)
                // Sample clear lacquer between the total and the beveled rim.
                val field = pixels[rect.centerY() * w + rect.centerX() - (.84f * halfWidth).roundToInt()]
                assertEquals("Self lacquer $tag", seat == 0, Color.red(field) > Color.green(field))
                remaining -= area
                if (ms >= 700) assertTrue("Missing signed change $tag", colored > 100)
                Marks(header, number, change)
            }
            assertEquals("Outside plaque bounds w=$w ms=$ms", 0, remaining)
            return marks
        }
        try {
            frame(0)
            val opening = frame(300)
            val revealed = frame(700)
            val rolling = frame(1340)
            val final = frame(1950)
            assertEquals("Final display drift at $w", final, frame(3150))
            for (seat in seats.indices) {
                val tag = "width=$w seat=$seat"
                assertEquals(tag, opening[seat].header, final[seat].header)
                assertEquals(tag, opening[seat].number, revealed[seat].number)
                assertNotEquals(tag, opening[seat].change, revealed[seat].change)
                assertEquals(tag, revealed[seat].change, final[seat].change)
                assertNotEquals(tag, revealed[seat].number, rolling[seat].number)
                assertNotEquals(tag, rolling[seat].number, final[seat].number)
                assertNotEquals(tag, opening[seat].number, final[seat].number)
            }
            if (w == 1440 && context.packageName.endsWith(".qa")) {
                File(context.cacheDir, "seat-scores.png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        } finally {
            bitmap.recycle()
        }
    }
}
