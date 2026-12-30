package dev.riichi.table

import android.util.Log
import java.util.Locale

// Render thread, debug builds only. Intervals count only requested consecutive
// animation samples, excluding idle time, the initial upload and instant jumps.
internal class MotionStats(private val displayHz: Float) {
    private var last = 0L
    var frames = 0
        private set
    var intervals = 0
        private set
    var slow = 0
        private set
    var longest = 0L
        private set
    private var elapsed = 0L
    private var reported = 0
    private var runs = 0
    private var runFrames = 0
    private var slowFirst = 0
    private var interruptions = 0
    private var retargets = 0
    private var worstAt = 0L
    private var worstIndex = 0
    private var worstLate = 0L
    private var worstPrevLate = 0L
    private var prevLate = 0L
    private var maxCallbackGap = 0L
    private var callbackSlow = 0
    private var staleStarts = 0
    private var softenedStarts = 0
    private var worstPrevDraw = 0L
    private var prevDraw = 0L
    private val wall = Histogram()
    private val cpu = Histogram()

    private fun interrupt() {
        if (last != 0L) interruptions++
        last = 0L
    }

    fun record(time: Long, animate: Boolean, more: Boolean, wallNanos: Long, cpuNanos: Long,
               changed: Boolean = false, callbackLate: Long = 0L,
               stale: Boolean = false, softened: Boolean = false) {
        if (!animate) interrupt()
        if (last == 0L && !more) return
        frames++
        wall.add(wallNanos)
        cpu.add(cpuNanos)
        if (last == 0L) {
            runs++
            if (stale) staleStarts++
            runFrames = 0
        } else {
            if (changed) retargets++
            if (softened) softenedStarts++
            val delta = time - last
            // Raw callback arrival times, independent of the native sample clock.
            val callbackGap = delta + callbackLate - prevLate
            maxCallbackGap = maxOf(maxCallbackGap, callbackGap)
            if (callbackGap > 25_000_000L) callbackSlow++
            intervals++
            elapsed += delta
            if (delta > longest) {
                longest = delta
                worstAt = time
                worstIndex = runFrames
                worstLate = callbackLate
                worstPrevLate = prevLate
                worstPrevDraw = prevDraw
            }
            if (delta > 25_000_000L) {
                slow++
                if (runFrames == 1) slowFirst++
            }
        }
        runFrames++
        prevLate = callbackLate
        prevDraw = wallNanos
        last = if (more) time else 0L
    }

    fun shouldReport() = last == 0L && (frames - reported >= 120 || (reported == 0 && frames > 0))

    fun finish() {
        interrupt()
        report()
    }

    fun report() {
        if (frames == reported) return
        reported = frames
        val fps = if (elapsed > 0) intervals * 1e9 / elapsed else 0.0
        Log.i("RiichiMotion", String.format(Locale.ROOT,
            "displayHz=%.1f animationFrames=%d intervals=%d actualFps=%.1f over25ms=%d " +
            "maxGapMs=%.2f drawCpuP95Ms=%.1f drawWallP95Ms=%.1f runs=%d retargets=%d " +
            "interruptions=%d slowFirst=%d slowMid=%d maxAfterFrame=%d maxVsyncMs=%.1f " +
            "maxCallbackLateMs=%.2f maxPrevDrawMs=%.2f maxPrevCallbackLateMs=%.2f " +
            "callbackGapAtMaxVsyncMs=%.2f maxCallbackGapMs=%.2f callbackOver25ms=%d " +
            "staleStarts=%d softenedStarts=%d",
            displayHz, frames, intervals, fps, slow, longest / 1e6, cpu.p95(), wall.p95(),
            runs, retargets, interruptions, slowFirst, slow - slowFirst, worstIndex,
            worstAt / 1e6, worstLate / 1e6, worstPrevDraw / 1e6, worstPrevLate / 1e6,
            (longest + worstLate - worstPrevLate) / 1e6, maxCallbackGap / 1e6,
            callbackSlow, staleStarts, softenedStarts))
    }

    // 0.1 ms upper bounds. Memory and query cost stay bounded in long games.
    private class Histogram {
        private val bins = IntArray(10_001)
        private var count = 0
        fun add(nanos: Long) {
            bins[((nanos + 99_999L) / 100_000L).coerceIn(0L, bins.lastIndex.toLong()).toInt()]++
            count++
        }
        fun p95(): Double {
            var left = count - count / 20
            for (index in bins.indices) {
                left -= bins[index]
                if (left <= 0) return index / 10.0
            }
            return 0.0
        }
    }
}
