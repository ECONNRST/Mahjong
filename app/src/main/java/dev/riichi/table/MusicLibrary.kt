package dev.riichi.table

import android.content.res.AssetManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Keep just the currently requested pair (or the one garden loop) resident.
 * File, JSON and Vorbis work never runs on the UI, render or audio threads. */
internal class MusicLibrary(private val assets: AssetManager) {
    private val reader = Executors.newSingleThreadExecutor { task ->
        Thread(task, "TableVorbis")
    }
    private val album by lazy {
        val pieces = assets.open("bgm/album.json").bufferedReader().use {
            JSONObject(it.readText()).getJSONArray("pieces")
        }
        (0 until pieces.length()).map { pieces.getJSONObject(it) }.associateBy { it.getString("id") }
    }
    @Volatile private var needed = emptyList<String>()
    @Volatile private var clips = emptyList<MusicClip>()

    operator fun get(id: String): MusicClip? = clips.firstOrNull { it.id == id }

    fun request(one: String, two: String?) {
        val names = listOfNotNull(one, two)
        if (names == needed) return
        needed = names
        reader.execute {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            if (needed !== names) return@execute
            clips = clips.filter { it.id in names }
            for (name in names) {
                if (needed !== names) return@execute
                if (get(name) != null) continue
                val clip = try {
                    decode(name)
                } catch (e: Exception) {
                    Log.e("TableMusic", "Cannot load $name", e)
                    continue
                } catch (e: OutOfMemoryError) {
                    Log.w("TableMusic", "Insufficient space for $name")
                    break
                }
                if (needed === names) clips = clips + clip
            }
        }
    }

    private fun decode(name: String): MusicClip {
        val started = SystemClock.uptimeMillis()
        val piece = album.getValue(name.substringBefore('-'))
        val role = name.substringAfter('-')
        val frames = piece.getInt("frames")
        val beat = frames / piece.getInt("beats")
        require(piece.getInt("sampleRate") == MUSIC_RATE && beat * piece.getInt("bpm") == 60 * MUSIC_RATE)
        val fade = (beat * piece.optDouble("fadeBeats", 1.0)).roundToInt()
        val corr = piece.optDouble(if (role == "attack") "attackCorrelation" else "correlation", 0.0)
        val path = piece.getString(role)
        val bytes = assets.open("bgm/$path").use { it.readBytes() }
        val pcm = MusicDecoder.decode(bytes, frames)
        require(pcm.size == frames * 2)
        if (BuildConfig.DEBUG) {
            Log.d("TableMusic", "ready $name frames=$frames ms=" + (SystemClock.uptimeMillis() - started))
        }
        return MusicClip(name, pcm, beat, fade, corr.toFloat().coerceIn(0f, 1f))
    }

    fun close() {
        needed = emptyList()
        reader.shutdownNow()
        clips = emptyList()
    }
}
