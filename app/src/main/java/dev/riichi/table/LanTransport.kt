package dev.riichi.table

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal interface LanPeer : Closeable {
    fun send(message: String)
}

private const val TABLE_PORT = 42957
private const val FRAME_LIMIT = 256 * 1024
private const val MAX_CONNECTIONS = 6
private const val HEARTBEAT_MS = 3000L

/** One transport per search, hosted room or guest. A connection's callbacks
 * run in order on a single reader. Game serializes them with local inputs. */
internal class LanTransport(
    context: Context?,
    private val onRooms: (List<LanRoom>) -> Unit,
    private val onConnected: (LanPeer) -> Unit,
    private val onMessage: (LanPeer, String) -> Unit,
    private val onDisconnected: (LanPeer) -> Unit,
    private val onError: (String) -> Unit
) : Closeable {
    private val job = SupervisorJob()
    private val io = CoroutineScope(job + Dispatchers.IO)
    private val started = AtomicBoolean()
    private val closed = AtomicBoolean()
    private val seats = AtomicInteger()
    private val discoverable = AtomicBoolean(true)
    private val peers = ConcurrentHashMap.newKeySet<Peer>()
    private val discovery = LanDiscovery(context)

    private fun launchIo(error: String, task: () -> Unit) {
        io.launch {
            if (closed.get()) return@launch
            try {
                task()
            } catch (_: IOException) {
                if (!closed.get()) onError(error)
            } catch (_: SecurityException) {
                if (!closed.get()) onError("无法访问局域网，请检查网络权限")
            }
        }
    }

    fun search() {
        if (!started.compareAndSet(false, true)) return
        launchIo("搜索失败，请检查局域网连接") {
            discovery.search({ !closed.get() }, onRooms)
        }
    }

    fun refresh() = discovery.refresh()

    fun host(id: String, south: Boolean, count: Int) {
        if (!started.compareAndSet(false, true)) return
        advertise(count)
        launchIo("创建房间失败，请重试") {
            ServerSocket().use { server ->
                server.reuseAddress = true
                try {
                    server.bind(InetSocketAddress(TABLE_PORT))
                } catch (_: java.net.BindException) {
                    server.bind(InetSocketAddress(0))
                }
                server.soTimeout = 300
                launchIo("无法发布房间，请检查局域网连接") {
                    discovery.host(id, server.localPort, south) {
                        if (discoverable.get()) advertised() else 0
                    }
                }
                while (advertised() > 0) {
                    val socket = try {
                        server.accept()
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    if (!socket.inetAddress.isLocalPeer() || peers.size >= MAX_CONNECTIONS || advertised() == 0) {
                        socket.close()
                    } else {
                        val peer = Peer(socket)
                        peers.add(peer)
                        io.launch { peer.read(host = true) }
                    }
                }
            }
        }
    }

    fun advertise(count: Int) = seats.set(count.coerceIn(0, 4))

    // A started match no longer answers broadcasts. Keep its original TCP
    // endpoint open so a returning player can prove ownership of their seat.
    fun stopDiscovery() = discoverable.set(false)

    private fun advertised() = if (closed.get()) 0 else seats.get()

    fun join(room: LanRoom) {
        if (!started.compareAndSet(false, true)) return
        launchIo("无法连接房主，请刷新房间列表") {
            val address = InetAddress.getByName(room.host)
            if (!address.isLocalPeer() || room.port !in 1024..65535) throw IOException()
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(address, room.port), 5000)
            } catch (e: Exception) {
                socket.close()
                throw e
            }
            val peer = Peer(socket)
            peers.add(peer)
            peer.read(host = false)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        peers.forEach { it.close() }
        // The short discovery/accept timeouts also cover a close before bind.
        // Let pending final frames drain instead of cancelling the writers.
        job.complete()
    }

    private inner class Peer(private val socket: Socket) : LanPeer {
        private val queue = Channel<String>(capacity = 16)
        private val closing = AtomicBoolean()

        override fun send(message: String) {
            if (message.isEmpty() || message.length > FRAME_LIMIT || !queue.trySend(message).isSuccess) close()
        }

        override fun close() {
            if (!closing.compareAndSet(false, true)) return
            queue.close()
            // A peer that stopped reading cannot hold the writer indefinitely.
            io.launch {
                delay(1000)
                runCatching { socket.close() }
            }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        private suspend fun write() {
            try {
                val output = DataOutputStream(socket.getOutputStream().buffered())
                while (true) {
                    // A zero length is reserved for idle heartbeats.
                    val message = select<String?> {
                        queue.onReceiveCatching { it.getOrNull() }
                        onTimeout(HEARTBEAT_MS) { "" }
                    } ?: break
                    val bytes = message.toByteArray(Charsets.UTF_8)
                    if (bytes.size > FRAME_LIMIT) break
                    output.writeInt(bytes.size)
                    output.write(bytes)
                    output.flush()
                }
            } catch (_: IOException) {
                // The reader owns the one disconnect callback.
            } finally {
                runCatching { socket.close() }
            }
        }

        fun read(host: Boolean) {
            var connected = false
            try {
                if (closed.get() || host && advertised() == 0) return
                socket.tcpNoDelay = true
                socket.soTimeout = 20_000
                val input = DataInputStream(socket.getInputStream().buffered())
                io.launch { write() }
                connected = true
                onConnected(this)
                // A client cannot flood the game's serialized command queue
                // with a stream of individually valid but excessive frames.
                var window = System.nanoTime()
                var frames = 0
                var total = 0
                while (!closed.get() && !closing.get()) {
                    val size = input.readInt()
                    if (size !in 0..FRAME_LIMIT) break
                    val now = System.nanoTime()
                    if (now - window >= 1_000_000_000L) {
                        window = now
                        frames = 0
                        total = 0
                    }
                    total += size
                    if (++frames > 64 || total > 8 * FRAME_LIMIT) break
                    if (size == 0) continue
                    val payload = ByteArray(size)
                    input.readFully(payload)
                    if (!closed.get() && !closing.get()) {
                        onMessage(this, payload.decodeToString(throwOnInvalidSequence = true))
                    }
                }
            } catch (_: IOException) {
                if (!connected && !host && !closed.get()) onError("与房主的连接已断开")
            } finally {
                peers.remove(this)
                close()
                // After connection the writer owns the socket, including a
                // final rejection or completed game sent just before close().
                if (!connected) runCatching { socket.close() }
                if (connected && !closed.get()) onDisconnected(this)
            }
        }
    }
}
