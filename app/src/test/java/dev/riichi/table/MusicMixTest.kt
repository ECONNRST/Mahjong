package dev.riichi.table

import org.junit.Assert.*
import org.junit.Test

class MusicMixTest {
    @Test fun repriseRequiresARealBetAndKeepsItsArrangementUntilTheNextDeal() {
        val choice = HandArrangement()
        val hand = MusicHand("rain", "riichi", 0, "5:0:1:0", false, false, false, "0:1")
        assertEquals("riichi", choice.select(hand)?.hot)
        assertNull(choice.select(null))
        val paid = hand.copy(key = "5:0:1:1", accepted = true)
        assertEquals("riichi", choice.select(paid)?.hot)
        assertEquals("riichi", choice.select(paid)?.hot)
        val reprise = paid.copy(key = "5:1:2:0")
        assertEquals("attack", choice.select(reprise)?.hot)
        assertNull(choice.select(null))
        assertEquals("attack", choice.select(reprise)?.hot)
        assertEquals("riichi", choice.select(reprise.copy(key = "6:0:1:0"))?.hot)
        assertEquals("attack", choice.select(paid.copy(theme = "spark", hot = "attack", key = "6:0:4:0"))?.hot)
        assertEquals("riichi", choice.select(paid.copy(theme = "spark", hot = "attack", key = "6:0:4:1"))?.hot)
    }

    private val events = mutableListOf<Triple<String, String, Int>>()
    private fun clip(name: String, value: Int, correlation: Float = 0f) = MusicClip(
        name, ShortArray(4800 * 2) { (if (it % 2 == 0) value else -value).toShort() },
        beat = 1200, fade = 1800, correlation = correlation,
    )
    private fun deck(frame: Int = 0) = MusicMix("key", clip("normal", 10000), frame, 10) { kind, id, at ->
        events.add(Triple(kind, id, at))
    }
    private fun read(mix: MusicMix, frames: Int, vol: Float = .2f) =
        ShortArray(frames * 2).also { mix.read(it, vol, 10) }

    @Test fun nextBeatIsFrameExactEvenAcrossTheLoopEnd() {
        val mix = deck(3870)
        read(mix, 480)
        val hot = clip("hot", 5000)
        repeat(3) { mix.arm(hot) }
        read(mix, 449)
        assertEquals(4799, mix.frame)
        assertFalse(events.any { it.first == "cross" })
        read(mix, 1801)
        assertEquals(1800, mix.frame)
        assertSame(hot, mix.current)
        assertEquals(listOf("begin", "armed", "loop", "cross", "hot"), events.map { it.first })
        assertEquals(0, events.first { it.first == "cross" }.third)
        assertArrayEquals(shortArrayOf(1000, -1000), read(mix, 1))
    }

    @Test fun incomingAndOutgoingSamplesSharePositionAndBalance() {
        val note = MusicClip("stem", ShortArray(9600) { (it % 700 * 36).toShort() }, 1200, 1800, 1f)
        val mix = MusicMix("hand", note, 3133, 10) { _, _, _ -> }
        read(mix, 480)
        mix.arm(MusicClip("copy", note.pcm, 1200, 1800, 1f))
        val start = 2 * mix.frame
        val out = read(mix, 5200, .2f)
        for (i in out.indices) {
            assertEquals(.2f * note.pcm[(start + i) % note.pcm.size], out[i].toFloat(), 1.01f)
        }
    }

    @Test fun resultBeforeBeatCancelsTheTransitionAndRepeatedUpdatesCannotProlongTheTail() {
        val mix = deck()
        read(mix, 480)
        mix.arm(clip("attack", 7500))
        repeat(102) {
            mix.leave(1000)
            read(mix, 480)
        }
        assertTrue(mix.finished)
        assertEquals(listOf("begin", "armed", "leave"), events.filter { it.first != "loop" }.map { it.first })
        assertTrue(read(mix, 480).all { it == 0.toShort() })
    }

    @Test fun resultTailSurvivesOneSecondButMakesRoomForAnImmediateNewHand() {
        val mix = deck()
        read(mix, MUSIC_BLOCK)
        fun fade(ms: Int, blocks: Int) = repeat(blocks) {
            mix.leave(ms)
            read(mix, MUSIC_BLOCK)
        }
        fade(RESULT_FADE_MS, 100)
        assertTrue(read(mix, MUSIC_BLOCK).first().toInt() in 900..1000)
        fade(620, 61)
        assertFalse(mix.finished)
        fade(RESULT_FADE_MS, 2)
        assertTrue(mix.finished)
        assertEquals(1, events.count { it.first == "leave" })
    }

    @Test fun aShortVisitDoesNotRewindAndRepeatStartsAtTheNextPhrase() {
        val mark = MusicMark("30:0:1:0", 1_600_000)
        val hand = MusicHand("rain", "riichi", 0, "30:0:1:0", false, false, true, "0:1")
        assertEquals(1_600_000, mark.resume(hand))
        assertEquals(1_728_000, mark.resume(hand.copy(key = "30:0:1:1")))
        assertEquals(0, mark.resume(hand.copy(key = "31:0:1:1")))
        assertEquals(960_000, mark.resume(hand.copy(key = "30:0:2:1", entryFrame = 960_000)))
    }

    @Test fun fullVolumeKeepsHeadroomAcrossCorrelatedAndUnrelatedPassages() {
        val mix = MusicMix("hand", clip("a", 32767), 0, 10) { _, _, _ -> }
        read(mix, 480, .40f)
        mix.arm(clip("b", 32767))
        val samples = read(mix, 4000, .40f)
        assertTrue(samples.max() in 18200..18700)
        assertTrue(samples.min() in -18700..-18200)
        assertTrue(samples.indices.all { if (it % 2 == 0) samples[it] > 0 else samples[it] < 0 })
    }

    @Test(expected = IllegalArgumentException::class) fun invalidLoopCannotSlipIntoTheClock() {
        MusicClip("invalid", ShortArray(9999), 1200, 1800, 0f)
    }
}
