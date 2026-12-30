package dev.riichi.table

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.function.BooleanSupplier

private const val MODEL_SHA = "18fcb4e40aab77cb4d652614c27719f87ad446c97b5a6a218fa3cb1c30ef6a69"
private const val CONFIG_SHA = "7ddfeddcaea83c9843156706a66daade9a5738d6dc29e87ae626b3480c0a3871"
// Bump the policy tag if action matching or inference semantics change.
internal const val POLICY_REVISION = "miai.1:$MODEL_SHA:$CONFIG_SHA"

private object Player {
    init { System.loadLibrary("player") }
    external fun init(directory: String, accelerated: Boolean): String
    external fun configureGemm(mode: Int): Boolean
    external fun activeThreads(): Int
    external fun prime(seat: Int, history: String): Int
    external fun decide(seat: Int, history: String, batchSize: Int, active: BooleanSupplier?, review: Boolean): String?
    external fun statistics(history: String): String
    external fun clearStatistics()
    external fun close()
}

data class Advice(
    val index: Int,
    val candidates: List<Pair<Int, Double>>,
    val error: String? = null
)

private fun failure(message: String) = Advice(-1, emptyList(), message)

class Ai(private val context: Context) {
    // JNI owns one process-wide model, live seats and private analysis views.
    // A retiring screen must not close a model still used by another screen.
    private companion object {
        val lock = Any()
        // Only statistics requests share this gate. Diverging requests must
        // not reset each other's prefixes between slices and never finish.
        val statisticsGate = Mutex()
        var clients = 0
    }
    private var ready = false

    fun init(accelerated: Boolean = true): String? = synchronized(lock) {
        if (ready) return null
        try {
            if (clients == 0) {
                val root = File(context.noBackupFilesDir, "miai")
                check(root.isDirectory || root.mkdirs()) { "无法创建 Miai 目录" }
                install(root, "mikiri.json", CONFIG_SHA)
                install(root, "riichi-4p-2613.safetensors", MODEL_SHA)
                val error = Player.init(root.absolutePath, accelerated)
                if (error.isNotEmpty()) return error
            }
            ready = true
            clients++
            null
        } catch (e: LinkageError) {
            "无法加载 Miai 原生库，${e.message}"
        } catch (e: Exception) {
            e.message ?: "Miai 初始化失败"
        }
    }

    private fun install(root: File, name: String, expected: String) {
        val target = File(root, name)
        val digest = MessageDigest.getInstance("SHA-256")
        fun verified() = BigInteger(1, digest.digest()).toString(16).padStart(64, '0') == expected
        val buffer = ByteArray(64 * 1024)
        if (target.isFile) {
            DigestInputStream(target.inputStream(), digest).use { while (it.read(buffer) != -1) Unit }
            if (verified()) return
        }
        // digest() resets the SHA state. Publish only a verified copy.
        val temp = File(root, "$name.part")
        try {
            DigestInputStream(context.assets.open("miai/$name"), digest).use { source ->
                temp.outputStream().use { source.copyTo(it, buffer.size) }
            }
            check(verified()) { "Miai 文件校验失败，$name" }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    fun choose(seat: Int, history: JSONArray, legal: JSONArray, active: (() -> Boolean)? = null): Advice =
        evaluate(seat, history, legal, 4, active?.let { BooleanSupplier(it) })

    /** Compatibility mode uses the upstream serial implementation, even for review. */
    internal fun acceleration(enabled: Boolean): Boolean = synchronized(lock) {
        !ready || Player.configureGemm(if (enabled) 0 else 1)
    }

    internal fun activeThreads(): Int = synchronized(lock) {
        if (ready) Player.activeThreads() else 0
    }

    /** Other forced kernel modes are reserved for the isolated device benchmark. */
    internal fun configureGemm(mode: Int): Boolean = synchronized(lock) {
        BuildConfig.DEBUG && ready && Player.configureGemm(mode)
    }

    private fun encodedHistory(seat: Int, history: JSONArray): String {
        val start = history.getJSONObject(0)
        require(seat in 0..3 && start.getString("type") == "start_game" && start.getInt("id") == seat) {
            "Miai 牌谱座位不符"
        }
        return (0 until history.length()).joinToString("\n") { history.getJSONObject(it).toString() }
    }

    // Bounded work on an opponent's private prefix. Never return an action.
    // Check again inside the lock in case a live decision just superseded it.
    internal suspend fun prime(seat: Int, history: JSONArray, oneSlice: Boolean = false, active: () -> Boolean): Int {
        if (seat !in 1..3 || !active()) return -1
        return try {
            val lines = encodedHistory(seat, history)
            var more: Int
            do {
                more = synchronized(lock) {
                    if (!ready || !active() || (!oneSlice && Player.activeThreads() == 0)) -1
                    else Player.prime(seat, lines)
                }
                if (oneSlice || more <= 0) break
                yield()
            } while (active())
            more
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: LinkageError) {
            -1
        } catch (_: Exception) {
            -1
        }
    }

    // Native replay checks the caller's job between short chunks. It runs on
    // a dedicated view, even when seat zero also uses live autoplay.
    fun review(history: JSONArray, legal: JSONArray, active: () -> Boolean): Advice =
        evaluate(0, history, legal, 2, BooleanSupplier { active() }, review = true)

    /** Seat zero's masked history only. Commit one short prefix at a time,
     * so an interrupted calculation can resume after a live turn or a seek. */
    internal suspend fun statistics(history: JSONArray, legal: JSONArray, active: () -> Boolean): Advice {
        fun checkActive() { if (!active()) throw CancellationException() }
        checkActive()
        return try {
            val lines = encodedHistory(0, history)
            val raw = statisticsGate.withLock {
                var response: String
                do {
                    checkActive()
                    response = synchronized(lock) {
                        checkActive()
                        if (!ready) return failure("Miai 尚未初始化")
                        Player.statistics(lines).also { checkActive() }
                    }
                    checkActive()
                    if (response.isEmpty()) yield()
                } while (response.isEmpty())
                response
            }
            matchAdvice(0, legal, JSONObject(raw)).also { checkActive() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: LinkageError) {
            failure("无法调用 Miai，${e.message}")
        } catch (e: Exception) {
            failure(e.message ?: "Miai 统计分析失败")
        }
    }

    internal fun clearStatistics() = synchronized(lock) {
        if (ready) Player.clearStatistics()
    }

    // batchSize=1 reproduces the original single-event path for parity tests.
    internal fun evaluate(
        seat: Int, history: JSONArray, legal: JSONArray, batchSize: Int, active: BooleanSupplier?,
        review: Boolean = false
    ): Advice = synchronized(lock) {
        if (!ready) return failure("Miai 尚未初始化")
        if (active != null && !active.getAsBoolean()) throw CancellationException()
        try {
            val lines = encodedHistory(seat, history)
            val raw = Player.decide(seat, lines, batchSize, active, review)
            if (raw == null || (active != null && !active.getAsBoolean())) throw CancellationException()
            matchAdvice(seat, legal, JSONObject(raw))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: LinkageError) {
            failure("无法调用 Miai，${e.message}")
        } catch (e: Exception) {
            failure(e.message ?: "Miai 分析失败")
        }
    }

    fun close() = synchronized(lock) {
        if (ready) {
            ready = false
            if (--clients == 0) Player.close()
        }
    }
}

private fun JSONObject.consumed(): List<String>? {
    val tiles = optJSONArray("consumed") ?: return null
    return (0 until tiles.length()).map { tiles.getString(it) }.sorted()
}

private fun JSONObject.matches(move: JSONObject, seat: Int): Boolean {
    if (optInt("actor", -1) != seat || move.optInt("actor", seat) != seat) return false
    val type = getString("type")
    val proposed = move.optString("type")
    if (proposed == "reach_dahai") return type == "reach"
    if (type != proposed) return false
    fun sameTile() = getString("pai") == move.optString("pai")
    fun sameTarget() = getInt("target") == move.optInt("target", -1)
    return when (type) {
        "dahai" -> sameTile() && getBoolean("tsumogiri") == move.opt("tsumogiri")
        "chi", "pon", "daiminkan" -> sameTarget() && sameTile() && consumed() == move.consumed()
        "kakan" -> sameTile() && consumed() == move.consumed()
        "ankan" -> consumed() == move.consumed() // Mikiri omits pai here.
        "hora" -> sameTarget() // RiichiEnv omits the winning tile.
        "ryukyoku" -> optString("reason") == "kyushu_kyuhai" && move.optString("reason") == "kyuushu"
        "reach", "none" -> true
        else -> false
    }
}

internal fun matchAdvice(seat: Int, legal: JSONArray, reply: JSONObject): Advice {
    if (reply.has("error")) return failure(reply.optString("error"))
    fun indexOf(move: JSONObject) = (0 until legal.length()).firstOrNull {
        legal.getJSONObject(it).matches(move, seat)
    }

    // The policy ranks atomic reach+discard choices. Preserve its live choice,
    // but show total probability for the single declaration button. After
    // declaration JNI supplies the original joint probabilities per discard.
    val probabilities = linkedMapOf<Int, Double>()
    val candidates = reply.optJSONArray("candidates") ?: JSONArray()
    for (i in 0 until candidates.length()) {
        val candidate = candidates.getJSONObject(i)
        val index = indexOf(candidate) ?: continue
        val p = candidate.optDouble("probability", Double.NaN)
        if (p in 0.0..1.0) probabilities[index] = (probabilities[index] ?: 0.0) + p
    }
    val chosen = indexOf(reply) ?: probabilities.keys.firstOrNull()
        ?: return failure("Miai 未返回可执行的合法动作")
    return Advice(chosen, probabilities.toList().sortedByDescending { it.second })
}
