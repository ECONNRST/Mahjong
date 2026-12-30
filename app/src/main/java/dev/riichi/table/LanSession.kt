package dev.riichi.table

import android.content.Context
import java.io.Closeable
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.security.PrivateKey
import java.security.PublicKey
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Only the joining device retains this per-room private key. Never put a
 * ticket in discovery, a match archive, telemetry or a diagnostic string. */
internal data class LanTicket(
    val room: LanRoom,
    val table: LanTable,
    val secret: String,
    val step: Int,
    val choice: Int?
) {
    override fun toString() = "LanTicket(seat=${table.seat}, step=$step)"
}

internal data class LanChallenge(val id: String, val seat: Int, val nonce: String) {
    private fun bytes() = "riichi/1|$id|$seat|$nonce".toByteArray(Charsets.UTF_8)

    fun sign(key: PrivateKey): String = Signature.getInstance("SHA256withECDSA").run {
        initSign(key)
        update(bytes())
        Base64.getEncoder().encodeToString(sign())
    }

    fun accepts(key: PublicKey, proof: String): Boolean = runCatching {
        require(proof.length in 1..128)
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(bytes())
            verify(Base64.getDecoder().decode(proof))
        }
    }.getOrDefault(false)

    companion object {
        fun generate() = KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }

        fun readPublic(encoded: String): PublicKey? = runCatching {
            require(encoded.length in 1..160)
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(encoded)))
        }.getOrNull()

        fun readPrivate(encoded: String): PrivateKey? = runCatching {
            require(encoded.length in 1..512)
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(encoded)))
        }.getOrNull()
    }
}

internal enum class LanSeat { Empty, Human, Ai }

internal data class LanTable(
    val id: String, val south: Boolean, val seat: Int, val seats: List<LanSeat>, val simple: Boolean
) {
    val full get() = LanSeat.Empty !in seats
    val count get() = seats.count { it != LanSeat.Empty }
    val humans get() = seats.indices.filter { seats[it] == LanSeat.Human }
    fun mask(origin: Int = seat) = humans.sumOf { 1 shl (it - origin).mod(4) }
    fun withSeat(index: Int, occupant: LanSeat) =
        copy(seats = seats.toMutableList().apply { this[index] = occupant })
}

internal data class LobbyState(
    val rooms: List<LanRoom> = emptyList(),
    val table: LanTable? = null,
    val joining: Boolean = false,
    val error: String? = null
)

// The local animation clock supplies one batch. Remote humans can answer before
// or after it. A missing response is never treated as passing a call.
internal class LanTurn {
    private var local: List<Int>? = null
    private val replies = mutableMapOf<Int, Int>()
    val submitted get() = local != null

    fun answer(seat: Int, choice: Int, board: JSONObject): Boolean {
        if (seat !in 1..3 || seat in replies) return false
        if (board.settled()) {
            if (board.optBoolean("done") || choice != -1) return false
        } else if (!board.needsPlayer(seat) || choice !in 0 until board.actions(seat).length()) return false
        replies[seat] = choice
        return true
    }

    fun submit(choices: List<Int>) {
        if (local == null) local = choices
    }

    fun batch(board: JSONObject, humans: List<Int>, ai: (Int) -> Int): List<Int>? {
        val local = local ?: return null
        if (humans.any { it != 0 && (board.settled() || board.needsPlayer(it)) && it !in replies }) return null
        if (board.settled()) return emptyList()
        return local.mapIndexed { seat, value ->
            replies[seat] ?: if (value == WAITING) ai(seat) else value
        }
    }

    companion object { const val WAITING = -2 }
}

private fun packet(type: String) = JSONObject().put("type", type)

internal data class LanFrame(
    val board: JSONObject, val step: Int, val archive: JSONObject?,
    val resync: Boolean = false, val submitted: Boolean = false
)

// Each network callback is marshalled into Game's existing serial mailbox.
// A new transport invalidates every queued event from the previous room.
internal class LanSession(
    private val context: Context?,
    private val scope: CoroutineScope,
    private val enqueue: (suspend () -> Unit) -> Unit,
    private val onChoice: suspend (Int, Int, Int) -> Unit,
    private val onFrame: suspend (LanTable, LanFrame) -> Unit,
    private val onLost: suspend (Int) -> Unit,
    private val onLink: suspend () -> Unit = {}
) : Closeable {
    private val state = MutableStateFlow<LobbyState?>(null)
    val lobby = state.asStateFlow()
    private var transport: LanTransport? = null
    private val peers = mutableMapOf<LanPeer, Int>()
    private var target: LanRoom? = null
    var table: LanTable? = null
        private set
    private var playing = false
    private var received = -1
    private var completed = false
    private val keys = mutableMapOf<Int, PublicKey>()
    private val challenges = mutableMapOf<LanPeer, LanChallenge>()
    private val snapshots = mutableMapOf<Int, String>()
    private var privateKey: PrivateKey? = null
    private var pending: Int? = null
    private var restoring = false
    private var retryJob: Job? = null

    // All devices use the original host seat numbers for connection status.
    var offline: Set<Int> = emptySet()
        private set
    var reconnecting = false
        private set
    var rejected = false
        private set
    val paused get() = playing && (offline.isNotEmpty() || reconnecting || rejected)

    val ticket: LanTicket?
        get() {
            val remote = target ?: return null
            val room = table ?: return null
            val key = privateKey ?: return null
            if (!playing || completed || rejected || received < 0) return null
            return LanTicket(remote, room, Base64.getEncoder().encodeToString(key.encoded), received, pending)
        }

    private fun connect(): LanTransport {
        lateinit var link: LanTransport
        fun dispatch(action: suspend () -> Unit) = enqueue { if (transport === link) action() }
        link = LanTransport(context,
            onRooms = { rooms -> dispatch {
                state.value = state.value?.copy(rooms = rooms)
            } },
            onConnected = { peer -> dispatch {
                if (target != null) {
                    peers[peer] = 0
                    if (reconnecting) {
                        peer.send(packet("resume").put("room", target!!.id)
                            .put("seat", checkNotNull(table).seat).toString())
                    } else {
                        val pair = LanChallenge.generate()
                        privateKey = pair.private
                        peer.send(packet("join").put("room", target!!.id)
                            .put("publicKey", Base64.getEncoder().encodeToString(pair.public.encoded)).toString())
                    }
                } else {
                    scope.launch {
                        delay(8000)
                        dispatch { if (peer !in peers) peer.close() }
                    }
                }
            } },
            onMessage = { peer, raw -> dispatch { receive(peer, raw) } },
            onDisconnected = { peer -> dispatch { lost(peer) } },
            onError = { error -> dispatch {
                if (target == null) state.value = state.value?.copy(error = error)
                else if (playing) guestOffline()
                else search(error)
            } })
        transport = link
        return link
    }

    fun search(error: String? = null) {
        close()
        state.value = LobbyState(error = error)
        connect().search()
    }

    fun refresh() {
        val current = state.value ?: return
        if (current.table != null || current.joining) return
        if (current.error != null) search() else transport?.refresh()
    }

    fun create(south: Boolean, simple: Boolean) {
        if (state.value == null || table != null || target != null) return
        close()
        val room = LanTable(UUID.randomUUID().toString(), south, 0,
            listOf(LanSeat.Human, LanSeat.Empty, LanSeat.Empty, LanSeat.Empty), simple)
        table = room
        state.value = LobbyState(table = room)
        connect().host(room.id, south, 1)
    }

    fun join(room: LanRoom) {
        if (state.value == null || table != null || target != null || room.count >= 4) return
        val rooms = state.value!!.rooms
        close()
        target = room
        state.value = LobbyState(rooms = rooms, joining = true)
        val link = connect()
        link.join(room)
        scope.launch {
            delay(12000)
            enqueue { if (transport === link && table == null) search("加入超时，请重试") }
        }
    }

    private fun dropLink() {
        retryJob?.cancel()
        retryJob = null
        transport?.close()
        transport = null
        peers.clear()
        challenges.clear()
    }

    fun restore(ticket: LanTicket): Boolean {
        if (playing || table != null) return false
        val room = ticket.table
        if (room.id != ticket.room.id || room.south != ticket.room.south || !room.full ||
            room.seat !in 1..3 || room.seat !in room.humans || 0 !in room.humans ||
            ticket.step !in 0..3000 || ticket.choice?.let { it !in -1..63 } == true) return false
        val key = LanChallenge.readPrivate(ticket.secret) ?: return false
        close()
        target = ticket.room
        table = room
        privateKey = key
        playing = true
        restoring = true
        received = ticket.step
        pending = ticket.choice
        offline = setOf(room.seat)
        return retry()
    }

    // An explicit temporary leave keeps the ticket but suppresses reconnect
    // attempts until the player asks to return. A real outage retries itself.
    fun detach(): Boolean {
        val seat = table?.seat ?: return false
        if (target == null || !playing || rejected || completed) return false
        dropLink()
        offline = offline + seat
        reconnecting = false
        return true
    }

    fun retry(): Boolean {
        val remote = target ?: return false
        val seat = table?.seat ?: return false
        if (!playing || rejected || completed || seat !in offline) return false
        dropLink()
        reconnecting = true
        val link = connect()
        link.join(remote)
        retryJob = scope.launch {
            delay(10_000)
            enqueue { if (transport === link && reconnecting) guestOffline() }
        }
        return true
    }

    internal fun simulateDrop() {
        if ((BuildConfig.DEBUG || context == null) && target != null && playing) peers.keys.singleOrNull()?.close()
    }

    private suspend fun guestOffline() {
        val seat = table?.seat ?: return
        if (rejected || completed) return
        val first = seat !in offline
        dropLink()
        offline = offline + seat
        reconnecting = true
        val attempt = scope.launch {
            delay(if (first) 1000L else 3000L)
            val job = coroutineContext[Job]
            enqueue { if (retryJob === job) retry() }
        }
        retryJob = attempt
        if (first) onLost(0)
        onLink()
    }

    private suspend fun denied() {
        dropLink()
        rejected = true
        reconnecting = false
        privateKey = null
        onLink()
    }

    private fun update(room: LanTable) {
        table = room
        if (playing) return
        state.value = LobbyState(table = room)
        if (room.seat != 0) return
        transport?.advertise(room.count)
        val message = packet("room").put("room", room.id).put("south", room.south)
            .put("simple", room.simple).put("seats", JSONArray(room.seats.map { it.name }))
        for ((peer, index) in peers) peer.send(message.put("seat", index).toString())
    }

    fun toggle(index: Int) {
        val room = table ?: return
        if (playing || room.seat != 0 || index !in 1..3 || room.seats[index] == LanSeat.Human) return
        update(room.withSeat(index, if (room.seats[index] == LanSeat.Empty) LanSeat.Ai else LanSeat.Empty))
    }

    private fun reject(peer: LanPeer, type: String = "rejected") {
        challenges.remove(peer)
        peer.send(packet(type).toString())
        peer.close()
    }

    private fun JSONObject.status(): JSONObject = put("offline", JSONArray(offline.toList()))
        .put("seats", JSONArray(checkNotNull(table).seats.map { it.name }))

    private fun notifyPeers(except: LanPeer? = null) {
        val status = packet("status").status().toString()
        peers.keys.forEach { if (it !== except) it.send(status) }
    }

    fun replaceWithAi(seat: Int): Boolean {
        val room = table ?: return false
        if (!playing || completed || room.seat != 0 || seat !in offline) return false
        keys.remove(seat)
        snapshots.remove(seat)
        offline = offline - seat
        table = room.withSeat(seat, LanSeat.Ai)
        notifyPeers()
        return true
    }

    private suspend fun admit(peer: LanPeer, msg: JSONObject, room: LanTable) {
        val type = msg.optString("type")
        if (!playing) {
            val key = LanChallenge.readPublic(msg.optString("publicKey"))
            if (room.full || type != "join" || msg.optString("room") != room.id || key == null) {
                return reject(peer, "closed")
            }
            val seat = room.seats.indexOf(LanSeat.Empty)
            keys[seat] = key
            peers[peer] = seat
            update(room.withSeat(seat, LanSeat.Human))
            return
        }
        // Only proof of the original seat key can bind a new socket. A
        // challenge is single-use and belongs to this connection alone.
        if (type == "resume" && msg.optString("room") == room.id && peer !in challenges) {
            val seat = msg.optInt("seat", -1)
            if (seat !in keys || seat !in snapshots) return reject(peer)
            val challenge = LanChallenge(room.id, seat, UUID.randomUUID().toString())
            challenges[peer] = challenge
            peer.send(packet("challenge").put("nonce", challenge.nonce).toString())
            return
        }
        val challenge = challenges.remove(peer) ?: return reject(peer)
        val seat = challenge.seat
        val key = keys[seat] ?: return reject(peer)
        if (type != "proof" || !challenge.accepts(key, msg.optString("signature"))) return reject(peer)
        val snapshot = JSONObject(snapshots[seat] ?: return reject(peer))
        // The old socket may still be half-open after an application restart.
        // Remove its binding before closing so stale inputs cannot affect play.
        peers.entries.firstOrNull { it.value == seat }?.key?.let {
            peers.remove(it)
            reject(it)
        }
        peers[peer] = seat
        offline = offline - seat
        snapshot.getJSONObject("board").put("humanSeats", room.mask(seat))
        peer.send(snapshot.status().put("resync", true).toString())
        notifyPeers(except = peer)
        if (!completed) onLink()
    }

    private fun readStatus(msg: JSONObject, room: LanTable): LanTable {
        val seats = msg.getJSONArray("seats")
        val list = List(4) { LanSeat.valueOf(seats.getString(it)) }
        require(list[0] == LanSeat.Human && list[room.seat] == LanSeat.Human)
        require(LanSeat.Empty !in list && list.indices.all { room.seats[it] == list[it] || list[it] == LanSeat.Ai })
        val missing = msg.getJSONArray("offline")
        require(missing.length() <= 3)
        val absent = List(missing.length()) { missing.getInt(it) }.toSet()
        require(absent.all { it in 1..3 && it != room.seat && list[it] == LanSeat.Human })
        offline = absent
        return room.copy(seats = list).also { table = it }
    }

    private suspend fun receive(peer: LanPeer, raw: String) {
        val room = table
        val msg = try { JSONObject(raw) } catch (_: Exception) { peer.close(); return }
        val type = msg.optString("type")
        if (target == null) {
            val index = peers[peer]
            if (index == null) {
                if (room != null) admit(peer, msg, room) else peer.close()
            } else if (playing && !completed && type == "move") {
                val step = msg.opt("step") as? Int ?: return
                val choice = msg.opt("choice") as? Int ?: return
                onChoice(index, step, choice)
            }
            return
        }
        if (peer !in peers) return
        if (type == "rejected" || type == "ended" || type == "closed") {
            if (playing) denied() else search("房间已满或已关闭")
            return
        }
        if (type == "status" && room != null && playing && !reconnecting) {
            try { readStatus(msg, room) } catch (_: Exception) { peer.close(); return }
            onLink()
            return
        }
        val syncing = reconnecting
        val frame = try {
            when (type) {
                "challenge" -> {
                    require(syncing && room != null)
                    val nonce = UUID.fromString(msg.getString("nonce")).toString()
                    val proof = LanChallenge(room.id, room.seat, nonce).sign(checkNotNull(privateKey))
                    peer.send(packet("proof").put("signature", proof).toString())
                    return
                }
                "room" -> {
                    val to = checkNotNull(target)
                    require(!playing && msg.getString("room") == to.id && msg.getBoolean("south") == to.south)
                    val index = msg.getInt("seat")
                    val seats = msg.getJSONArray("seats")
                    val list = List(4) { LanSeat.valueOf(seats.getString(it)) }
                    require(index in 1..3 && list[index] == LanSeat.Human && list[0] == LanSeat.Human)
                    require(room == null || room.seat == index)
                    update(LanTable(to.id, to.south, index, list, msg.getBoolean("simple")))
                    return
                }
                else -> {
                    require(type == "frame" && room != null && room.full)
                    require(msg.optBoolean("resync") == syncing)
                    val step = msg.getInt("step")
                    if (syncing) require(step in received..3000) else require(step == received + 1)
                    val view = msg.frame(room, step)
                    if (syncing) {
                        val current = readStatus(msg, room)
                        require(current.mask() == view.board.getInt("humanSeats"))
                    }
                    view.copy(resync = syncing, submitted = syncing && step == received && pending != null)
                }
            }
        } catch (_: Exception) {
            peer.close()
            return
        }
        val deliver = !syncing || restoring || frame.step != received
        if (frame.step != received) pending = null
        playing = true
        completed = frame.archive != null
        received = frame.step
        reconnecting = false
        restoring = false
        retryJob?.cancel()
        retryJob = null
        val active = transport
        // The host either committed the old choice already or is still
        // waiting at exactly this step. LanTurn accepts at most one reply.
        if (frame.submitted) sendMove(received, checkNotNull(pending))
        if (deliver) onFrame(checkNotNull(table), frame)
        if (transport === active) {
            state.value = null
            if (syncing && !completed) onLink()
        }
    }

    private suspend fun lost(peer: LanPeer) {
        challenges.remove(peer)
        val seat = peers.remove(peer) ?: return
        if (completed) return
        if (seat == 0) {
            if (playing) guestOffline() else search("房间已解散或连接已断开")
        } else {
            val room = table ?: return
            if (!playing) {
                keys.remove(seat)
                update(room.withSeat(seat, LanSeat.Empty))
            } else {
                offline = offline + seat
                notifyPeers()
                onLost(seat)
                onLink()
            }
        }
    }

    fun start(): LanTable? {
        val room = table ?: return null
        if (playing || room.seat != 0 || !room.full) return null
        playing = true
        transport?.stopDiscovery()
        return room
    }

    fun publish(rules: MatchRules, step: Int, archive: Save? = null) =
        publish(step, archive) { rules.viewFor(it) }

    internal fun publish(step: Int, archive: Save? = null, projection: (Int) -> JSONObject) {
        val room = checkNotNull(table)
        check(playing && room.seat == 0 && !paused)
        completed = archive?.done == true
        for ((peer, index) in peers) {
            val board = projection(index).put("humanSeats", room.mask(index))
            val msg = packet("frame").put("step", step).put("board", board)
            // Only a finished game can be reconstructed for review. Keep
            // one already-masked snapshot per seat for authenticated resume.
            if (archive != null && archive.done) msg.put("archive", JSONObject()
                .put("seed", archive.seed.toString()).put("history", JSONArray(archive.history)))
            val wire = msg.toString()
            snapshots[index] = wire
            peer.send(wire)
        }
        state.value = null
    }

    private fun sendMove(step: Int, choice: Int) {
        peers.keys.singleOrNull()?.send(packet("move").put("step", step).put("choice", choice).toString())
    }

    fun move(step: Int, choice: Int) {
        if (target == null || completed || rejected) return
        if (playing) {
            if (step != received || pending != null) return
            pending = choice
        }
        if (!reconnecting) sendMove(step, choice)
    }

    override fun close() {
        if (target == null && playing && !completed) {
            peers.keys.forEach { it.send(packet("ended").toString()) }
        }
        dropLink()
        keys.clear()
        snapshots.clear()
        privateKey = null
        target = null
        table = null
        offline = emptySet()
        playing = false
        restoring = false
        reconnecting = false
        rejected = false
        completed = false
        pending = null
        received = -1
        state.value = null
    }
}

private fun JSONObject.frame(table: LanTable, expected: Int): LanFrame {
    require(getInt("step") == expected)
    val board = getJSONObject("board")
    require(board.getInt("originSeat") == table.seat && board.getBoolean("south") == table.south)
    require(board.getInt("oya") in 0..3 && board.getInt("kyoku") in 1..16)
    require(board.getInt("turn") in 0..3 && board.getInt("wind") in 0..3)
    require(board.getJSONArray("hand").length() in 1..14 && board.getJSONArray("players").length() == 4)
    require(board.eventsFor(0).getJSONObject(0).getInt("id") == 0)
    for (i in 0..3) {
        val player = board.getJSONArray("players").getJSONObject(i)
        require(player.getInt("count") in 0..14 && player.getJSONArray("melds").length() <= 4)
        require(player.getJSONArray("river").length() <= 30)
        if (i != 0) require(board.actions(i).length() == 0 && board.eventsFor(i).length() == 0)
    }
    require(board.getInt("humanSeats") in 1..15 && board.getJSONArray("dora").length() in 1..5)
    require(board.getJSONArray("fallback").length() == 4 && board.actions().length() <= 64)
    for (i in 0 until board.actions().length()) {
        val action = board.actions().getJSONObject(i)
        require(action.getInt("actor") == 0)
        if (action.getString("type") == "dahai") {
            require(board.getJSONArray("hand").getString(action.getInt("index")) == action.getString("pai"))
        }
    }
    // Reject malformed tile faces, melds and seat references before Compose
    // or the renderer sees the remote snapshot.
    tableFrame(board, -1)
    val archive = optJSONObject("archive")
    require(board.getBoolean("done") == (archive != null))
    if (archive != null) require(board.settled() && archive.getJSONArray("history").length() == expected)
    return LanFrame(board, expected, archive)
}
