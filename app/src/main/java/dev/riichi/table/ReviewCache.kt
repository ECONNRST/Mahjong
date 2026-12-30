package dev.riichi.table

import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32

/** Disposable, private cache of seat zero's policy. No journal or native engine access. */
internal class ReviewCache(
    private val directory: File,
    private val revision: String,
    private val capacity: Int = 1024,
) {
    private companion object {
        const val MAGIC = 0x52564331 // RVC1
        const val HASH_BYTES = 32
        const val GROUP_SIZE = 16
        const val MAX_ACTIONS = 255
        // Magic + count + records (digest, choice, count, index/double pairs) + checksum.
        const val MAX_BYTES = 9 + GROUP_SIZE * (HASH_BYTES + 2 + 9 * MAX_ACTIONS)
        val writeLock = Any()
    }

    private class Entry(val hash: ByteArray, val result: Advice)
    private class Key(val hash: ByteArray, val actions: Int, val file: File, val limit: Int)

    private fun key(d: Decision): Key? {
        if (capacity <= 0 || revision.isBlank()) return null
        val events = d.board.eventsFor(0)
        val legal = d.board.actions(0)
        val start = events.optJSONObject(0) ?: return null
        if (start.optString("type") != "start_game" || start.optInt("id", -1) != 0) return null
        if ((1 until events.length()).any { events.optJSONObject(it) == null }) return null
        if (legal.length() !in 1..MAX_ACTIONS) return null
        for (i in 0 until legal.length()) {
            val move = legal.optJSONObject(i) ?: return null
            if (move.optInt("actor", -1) != 0 || move.optString("type").isBlank()) return null
        }

        val digest = MessageDigest.getInstance("SHA-256")
        fun part(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        part(revision)
        part(events.toString())
        part(legal.toString())
        val hash = digest.digest()
        // Distribute the exact capacity over small files. Eviction is FIFO
        // within one file, so even a cold writer never scans the directory.
        val groups = (capacity - 1) / GROUP_SIZE + 1
        val slot = (ByteBuffer.wrap(hash).getInt() and Int.MAX_VALUE) % groups
        val limit = capacity / groups + if (slot < capacity % groups) 1 else 0
        return Key(hash, legal.length(), File(directory, "policy-$slot.bin"), limit)
    }

    private fun Advice.valid(actions: Int): Boolean {
        if (error != null || index !in 0 until actions || candidates.size !in 1..actions) return false
        val seen = BooleanArray(actions)
        var total = 0.0
        for ((move, probability) in candidates) {
            if (move !in seen.indices || seen[move] || !probability.isFinite() || probability !in 0.0..1.0) return false
            seen[move] = true
            total += probability
        }
        // Top-k and post-riichi filtering can retain only part of the distribution.
        return total > 0.0 && total <= 1.00001
    }

    private fun checksum(bytes: ByteArray) = CRC32().run {
        update(bytes, 0, bytes.size - 4)
        value.toInt()
    }

    private fun read(key: Key): List<Entry> {
        try {
            val file = key.file
            if (file.length() !in 9L..MAX_BYTES.toLong()) return emptyList()
            val bytes = file.readBytes()
            val input = ByteBuffer.wrap(bytes)
            if (input.getInt() != MAGIC || input.getInt(bytes.size - 4) != checksum(bytes)) return emptyList()
            fun unsigned() = input.get().toInt() and 255
            val size = unsigned()
            if (size !in 1..GROUP_SIZE) return emptyList()
            val entries = List(size) {
                val hash = ByteArray(HASH_BYTES)
                input.get(hash)
                val index = unsigned()
                val candidates = List(unsigned()) { unsigned() to input.getDouble() }
                Entry(hash, Advice(index, candidates))
            }
            if (input.remaining() != 4) return emptyList()
            // A later build may lower the budget before any fresh writes.
            return if (size > key.limit) entries.takeLast(key.limit) else entries
        } catch (_: Exception) {
            // Android can reclaim cache files between any two operations.
            return emptyList()
        }
    }

    private fun encode(entries: List<Entry>): ByteArray {
        val size = 9 + entries.sumOf { HASH_BYTES + 2 + 9 * it.result.candidates.size }
        val output = ByteBuffer.allocate(size).putInt(MAGIC).put(entries.size.toByte())
        for (entry in entries) {
            val result = entry.result
            output.put(entry.hash).put(result.index.toByte()).put(result.candidates.size.toByte())
            for ((move, probability) in result.candidates) output.put(move.toByte()).putDouble(probability)
        }
        output.putInt(checksum(output.array()))
        return output.array()
    }

    fun get(d: Decision): Advice? {
        return try {
            val key = key(d) ?: return null
            read(key).firstOrNull { it.hash.contentEquals(key.hash) }?.result?.takeIf { it.valid(key.actions) }
        } catch (_: Exception) {
            null
        }
    }

    fun put(d: Decision, result: Advice) {
        try {
            val key = key(d) ?: return
            if (!result.valid(key.actions)) return
            synchronized(writeLock) {
                if (!directory.isDirectory && !directory.mkdirs()) return
                val kept = read(key).filterNot { it.hash.contentEquals(key.hash) }.takeLast(key.limit - 1)
                val bytes = encode(kept + Entry(key.hash, result))
                // One staging file per private directory also bounds debris after a crash.
                val temp = File(directory, ".policy.part")
                try {
                    temp.writeBytes(bytes)
                    Files.move(temp.toPath(), key.file.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    if (temp.isFile) temp.delete()
                }
            }
        } catch (_: Exception) {
            // No space, unsupported atomic moves, and permission failures are all cache misses.
        }
    }
}
