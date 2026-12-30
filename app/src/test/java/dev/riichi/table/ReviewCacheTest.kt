package dev.riichi.table

import java.io.File
import java.io.RandomAccessFile
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReviewCacheTest {
    @get:Rule val temporary = TemporaryFolder()
    private val directory get() = File(temporary.root, "private-review")
    private val revision = "rules-42/model-2613"
    // Declaration grouping may give a non-chosen action more total probability.
    private val policy = Advice(1, listOf(0 to 0.6, 1 to 0.4))
    private val filtered = Advice(0, listOf(0 to 0.172938411))

    private fun cache(limit: Int = 1024) = ReviewCache(directory, revision, limit)

    private fun position(tile: String = "5mr"): Decision {
        val board = JSONObject("""{
            "events":[[{"type":"start_game","id":0},{"type":"tsumo","actor":0,"pai":"$tile"}],
                      [{"type":"opponent-private-event"}],[],[]],
            "legal":[[{"type":"dahai","actor":0,"index":0,"pai":"1p","tsumogiri":false},
                       {"type":"dahai","actor":0,"index":13,"pai":"5mr","tsumogiri":true}],
                      [{"type":"opponent-private-action"}],[],[]],
            "hand":["hidden-hand"],"future":"unseen-result"
        }""")
        return Decision(7, board, selected = 0, marked = true)
    }

    @Test
    fun reopenSharesPolicyAcrossBranchesWithoutSavingThePosition() {
        val source = position()
        assertNull(cache().get(source))
        cache().put(source, policy)
        val branch = position().copy(step = 990, selected = 1, marked = false)
        branch.board.put("future", "different ending").put("gameId", 92)
        branch.board.eventsFor(1).put("secret")
        branch.board.actions(1).put("secret")
        assertEquals(policy, cache().get(branch))
        val file = directory.listFiles()!!.single()
        val bytes = file.readBytes()
        assertTrue(bytes.size < 256)
        val raw = file.name + String(bytes, Charsets.ISO_8859_1)
        for (privateText in listOf(revision, "start_game", "dahai", "opponent-private", "hidden-hand", "unseen-result")) {
            assertFalse(privateText in raw)
        }
    }

    @Test
    fun revisionEventsAndExactActionOrderAllMatter() {
        val original = position()
        cache().put(original, filtered)
        assertNull(ReviewCache(directory, "rules-42/other-model").get(original))
        assertNull(cache().get(position("5m")))
        val reordered = position()
        val legal = reordered.board.actions()
        val first = legal.getJSONObject(0)
        legal.put(0, legal.getJSONObject(1)).put(1, first)
        assertNull(cache().get(reordered))
        val changedSlot = position()
        changedSlot.board.actions().getJSONObject(0).put("index", 1)
        assertNull(cache().get(changedSlot))
        assertEquals(filtered, cache().get(original))
    }

    @Test
    fun failuresUnsafeSeatsAndBadProbabilitiesCannotPopulateOrReplaceAnEntry() {
        val d = position()
        val cache = cache()
        val invalid = listOf(
            policy.copy(error = "cancelled"), policy.copy(index = -1), policy.copy(index = 2),
            Advice(0, emptyList()), Advice(0, listOf(2 to 0.2)), Advice(0, listOf(-1 to 0.2)),
            Advice(0, listOf(0 to 0.1, 0 to 0.2)), Advice(0, listOf(0 to 0.8, 1 to 0.8)),
            Advice(0, listOf(0 to Double.NaN)), Advice(0, listOf(0 to Double.POSITIVE_INFINITY)),
            Advice(0, listOf(0 to -0.1)), Advice(0, listOf(0 to 1.2)), Advice(0, listOf(0 to 0.0)),
        )
        for (bad in invalid) cache.put(d, bad)
        assertNull(cache.get(d))
        val otherSeat = position()
        otherSeat.board.eventsFor(0).getJSONObject(0).put("id", 2)
        val illegal = position()
        illegal.board.actions().getJSONObject(1).put("actor", 3)
        for (bad in listOf(otherSeat, illegal, d.copy(board = JSONObject()))) {
            cache.put(bad, policy)
            assertNull(cache.get(bad))
        }
        assertFalse(directory.exists())
        cache.put(d, policy)
        for (bad in invalid) cache.put(d, bad)
        assertEquals(policy, cache.get(d))
    }

    @Test
    fun damagedRemovedAndOversizedEntriesMissAndCanBeRebuilt() {
        val d = position()
        cache().put(d, policy)
        val file = directory.listFiles()!!.single()
        val bytes = file.readBytes()
        bytes[bytes.lastIndex - 4] = (bytes[bytes.lastIndex - 4].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertNull(cache().get(d))
        cache().put(d, filtered)
        assertEquals(filtered, cache().get(d))
        file.writeBytes(byteArrayOf(1, 2))
        assertNull(cache().get(d))
        RandomAccessFile(file, "rw").use { it.setLength(1_000_000) }
        assertNull(cache().get(d))
        assertTrue(file.delete())
        assertNull(cache().get(d))
        cache().put(d, policy)
        assertEquals(policy, cache().get(d))
    }

    @Test
    fun failedWriteLeavesTheLastCompleteValueAndOtherFilesAlone() {
        val d = position()
        val journal = temporary.newFile("match.db")
        journal.writeText("do not modify")
        ReviewCache(journal, revision).put(d, policy)
        assertNull(ReviewCache(journal, revision).get(d))
        cache().put(d, policy)
        // Make the staging path unwritable even when the test runs as root.
        val staging = File(directory, ".policy.part")
        assertTrue(staging.mkdir())
        cache().put(d, filtered)
        assertEquals(policy, cache().get(d))
        assertTrue(staging.delete())
        staging.writeText("interrupted write")
        cache().put(d, filtered)
        assertFalse(staging.exists())
        assertEquals(filtered, cache().get(d))
        assertEquals("do not modify", journal.readText())
    }

    @Test
    fun evictionAndReplacementStayBoundedAcrossReopens() {
        val (a, b, c, d) = listOf("1s", "2s", "3s", "4s").map(::position)
        cache(0).put(a, policy)
        assertFalse(directory.exists())
        for (item in listOf(a, b, c)) cache(3).put(item, policy)
        cache(3).put(a, filtered)
        cache(3).put(d, policy)
        assertEquals(filtered, cache(3).get(a))
        assertNull(cache(3).get(b))
        assertEquals(policy, cache(3).get(c))
        assertEquals(policy, cache(3).get(d))
        assertNull(cache(1).get(a))
        assertEquals(policy, cache(1).get(d))
        val many = List(80) { position("event-$it") }
        for (item in many) cache(17).put(item, policy)
        assertTrue(directory.listFiles()!!.size <= 2)
        val reopened = cache(17)
        assertTrue(many.count { reopened.get(it) != null } in 1..17)
        assertEquals(policy, reopened.get(many.last()))
    }
}
