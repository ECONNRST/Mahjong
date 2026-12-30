package dev.riichi.table

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class MusicDecoderTest {
    @Test fun checkWholeLibraryOnDevice() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val pieces = assets.open("bgm/album.json").bufferedReader().use {
            JSONObject(it.readText()).getJSONArray("pieces")
        }
        var count = 0
        var samples = 0L
        for (i in 0 until pieces.length()) {
            val piece = pieces.getJSONObject(i)
            val frames = piece.getInt("frames")
            for (role in listOf("normal", "riichi", "attack")) {
                if (!piece.has(role)) continue
                val path = piece.getString(role)
                val bytes = assets.open("bgm/$path").use { it.readBytes() }
                val started = SystemClock.uptimeMillis()
                val pcm = MusicDecoder.decode(bytes, frames)
                assertEquals(path, frames * 2, pcm.size)
                assertTrue(path, (pcm.indices step 997).any { abs(pcm[it].toInt()) > 2000 })
                assertTrue(path, (0..1).all { abs(pcm[it] - pcm[pcm.size - 2 + it]) < 5000 })
                Log.i("MusicDecoderTest", "$path $frames frames in ${SystemClock.uptimeMillis() - started} ms")
                if (i == 0) {
                    assertTrue(badLength(bytes, frames - 1))
                    assertTrue(badLength(bytes.copyOf(bytes.size / 2), frames))
                    assertTrue(badLength(byteArrayOf(), frames))
                }
                count++
                samples += frames
            }
        }
        assertEquals(16, count)
        assertEquals(62_035_200L, samples)
    }

    private fun badLength(bytes: ByteArray, frames: Int) =
        runCatching { MusicDecoder.decode(bytes, frames) }.exceptionOrNull() is IllegalArgumentException
}
