package dev.riichi.table

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal data class LanRoom(val id: String, val host: String, val port: Int, val south: Boolean, val count: Int)

private const val DISCOVERY_PORT = 42956
private const val PROTOCOL = "riichi/1"
private const val QUERY = "$PROTOCOL ?"
private const val PROBE_MS = 1500L

internal fun InetAddress.isLocalPeer() =
    this is Inet4Address && (isSiteLocalAddress || isLinkLocalAddress || isLoopbackAddress)

// Use the sender's address, never an arbitrary hostname or URL in a datagram.
internal class LanDirectory {
    private val rooms = linkedMapOf<String, Pair<LanRoom, Long>>()

    fun receive(packet: String, from: InetAddress, now: Long) {
        if (!from.isLocalPeer()) return
        val fields = packet.split(' ')
        if (fields.size != 5 || fields[0] != PROTOCOL) return
        val (_, id, tcp, mode, seats) = fields
        if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id) return
        val port = tcp.toIntOrNull()?.takeIf { it in 1024..65535 } ?: return
        val count = seats.toIntOrNull()?.takeIf { it in 1..4 } ?: return
        if (mode != "E" && mode != "S" || rooms.size >= 64 && id !in rooms) return
        rooms[id] = LanRoom(id, from.hostAddress ?: return, port, mode == "S", count) to now
    }

    fun current(now: Long): List<LanRoom> {
        rooms.values.removeAll { now - it.second >= 3 * PROBE_MS }
        return rooms.values.map { it.first }
    }
}

// Each search uses an ephemeral reply port. Only hosts listen on the shared
// discovery port. Recompute directed broadcasts in case Wi-Fi changes.
internal class LanDiscovery(private val context: Context?) {
    private val refresh = AtomicBoolean(true)

    fun refresh() { refresh.set(true) }

    private fun targets(): Set<InetAddress> {
        if (context == null) return setOf(InetAddress.getByName("127.0.0.1"))
        val addresses = mutableSetOf(InetAddress.getByName("255.255.255.255"))
        runCatching {
            for (network in NetworkInterface.getNetworkInterfaces()) {
                if (!network.isUp || network.isLoopback) continue
                for (entry in network.interfaceAddresses) {
                    if (entry.address.isLocalPeer()) entry.broadcast?.let(addresses::add)
                }
            }
        }
        return addresses
    }

    private fun listen(port: Int, block: (DatagramSocket) -> Unit) {
        DatagramSocket(null).use { socket ->
            socket.reuseAddress = port != 0
            socket.bind(InetSocketAddress(port))
            socket.soTimeout = 300
            socket.broadcast = true
            // Some Wi-Fi drivers filter broadcasts when the screen dims.
            // A device without Wi-Fi hardware can still run a local AI game.
            val lock = runCatching {
                context?.applicationContext?.getSystemService(WifiManager::class.java)
                    ?.createMulticastLock("riichi:rooms")?.apply { acquire() }
            }.getOrNull()
            try {
                block(socket)
            } finally {
                runCatching { lock?.release() }
            }
        }
    }

    private fun DatagramSocket.read(packet: DatagramPacket): String? {
        packet.length = packet.data.size
        try {
            receive(packet)
        } catch (_: SocketTimeoutException) {
            return null
        }
        return String(packet.data, 0, packet.length, Charsets.US_ASCII)
    }

    fun search(active: () -> Boolean, changed: (List<LanRoom>) -> Unit) = listen(0) { socket ->
        val directory = LanDirectory()
        val packet = DatagramPacket(ByteArray(128), 128)
        val query = QUERY.toByteArray(Charsets.US_ASCII)
        var lastProbe = 0L
        var previous = emptyList<LanRoom>()
        while (active()) {
            val now = System.nanoTime() / 1_000_000L
            if (refresh.getAndSet(false) || now - lastProbe >= PROBE_MS) {
                lastProbe = now
                for (address in targets()) {
                    // No route on one interface shouldn't suppress the others.
                    runCatching { socket.send(DatagramPacket(query, query.size, address, DISCOVERY_PORT)) }
                }
            }
            val text = socket.read(packet)
            if (text != null) directory.receive(text, packet.address, now)
            val current = directory.current(now)
            if (current != previous && active()) {
                previous = current
                changed(current)
            }
        }
    }

    fun host(id: String, port: Int, south: Boolean, seats: () -> Int) = listen(DISCOVERY_PORT) { socket ->
        val prefix = "$PROTOCOL $id $port ${if (south) "S" else "E"} "
        val packet = DatagramPacket(ByteArray(128), 128)
        while (seats() > 0) {
            if (socket.read(packet) != QUERY || !packet.address.isLocalPeer()) continue
            val count = seats()
            if (count == 0) break
            val reply = "$prefix$count".toByteArray(Charsets.US_ASCII)
            runCatching { socket.send(DatagramPacket(reply, reply.size, packet.socketAddress)) }
        }
    }
}
