package dev.riichi.table

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TakesTest {
    private fun clips(size: Int) = List(size) { AudioClip("take-$it", it + 1, 160) }

    @Test fun eachShuffleUsesEveryClipOnceWithoutRepeatingAcrossRounds() {
        for (size in listOf(3, 4, 5, 7, 8)) {
            val bank = clips(size)
            val takes = Takes(bank, Random(42))
            val orders = mutableSetOf<List<AudioClip>>()
            var last: AudioClip? = null
            repeat(32) {
                val round = List(size) { takes.draw() }
                assertEquals(bank.toSet(), round.toSet())
                assertNotEquals(last, round.first())
                orders.add(round)
                last = round.last()
            }
            assertTrue("Expected a new shuffle for $size clips", orders.size > 1)
        }
    }

    @Test fun pairedTakesAlternateEvenWhenTheShuffleWouldRepeatTheLastClip() {
        // Always swap the two entries, forcing a collision at each refill.
        val random = object : Random() {
            override fun nextBits(bitCount: Int) = 0
        }
        val pair = clips(2)
        val takes = Takes(pair, random)
        val first = takes.draw()
        val other = pair.single { it != first }
        repeat(12) {
            assertSame(other, takes.draw())
            assertSame(first, takes.draw())
        }
    }

    @Test fun singleClipCanBeDrawnIndefinitely() {
        val clip = clips(1).single()
        val takes = Takes(listOf(clip), Random(42))
        repeat(24) { assertSame(clip, takes.draw()) }
    }
}
