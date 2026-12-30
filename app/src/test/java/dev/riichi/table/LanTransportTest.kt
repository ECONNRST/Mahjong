package dev.riichi.table

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class LanTransportTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val roomId = UUID.randomUUID().toString()

    @Test fun directoryDeduplicatesUpdatesAndExpiresMissingHostsIndependently() {
        val directory = LanDirectory()
        val other = UUID.randomUUID().toString()
        directory.receive("riichi/1 $roomId 42957 E 1", loopback, 0)
        directory.receive("riichi/1 $other 42958 S 3", loopback, 500)
        directory.receive("riichi/1 $roomId 42957 E 4", loopback, 2200)
        val full = LanRoom(roomId, "127.0.0.1", 42957, false, 4)
        assertEquals(listOf(full, LanRoom(other, "127.0.0.1", 42958, true, 3)), directory.current(4600))
        assertEquals(listOf(full), directory.current(5100))
        assertTrue(directory.current(7000).isEmpty())
    }

    @Test fun discoveryIgnoresForeignVersionsInvalidRoomsAndNonLocalAddresses() {
        val directory = LanDirectory()
        for (response in listOf(
            "riichi/2 $roomId 42957 E 2",
            "riichi/1 invalid 42957 E 2",
            "riichi/1 $roomId 65536 E 2",
            "riichi/1 $roomId 42957 N 2",
            "riichi/1 $roomId 42957 S 0",
            "riichi/1 $roomId 42957 E 5",
            "riichi/1 $roomId 42957 S 2 example.com"
        )) directory.receive(response, loopback, 0)
        directory.receive("riichi/1 $roomId 42957 E 1", InetAddress.getByName("192.0.2.1"), 0)
        assertTrue(directory.current(0).isEmpty())
    }

    private class Endpoint : Closeable {
        val rooms = LinkedBlockingQueue<List<LanRoom>>()
        val connected = LinkedBlockingQueue<LanPeer>()
        val messages = LinkedBlockingQueue<Pair<LanPeer, String>>()
        val disconnected = LinkedBlockingQueue<LanPeer>()
        val errors = LinkedBlockingQueue<String>()
        val transport = LanTransport(null, { rooms.add(it) }, { connected.add(it) },
            { peer, message -> messages.add(peer to message) }, { disconnected.add(it) }, { errors.add(it) })

        override fun close() = transport.close()
    }

    private fun <T> LinkedBlockingQueue<T>.next(): T = poll(6, TimeUnit.SECONDS)
        ?: throw AssertionError("Timed out waiting for LAN event")

    @Test fun hiddenRoomAcceptsAFreshConnectionAtTheOriginalPortWithoutAdvertisingAgain() {
        Endpoint().use { host ->
            host.transport.host(roomId, south = false, count = 1)
            val room = Endpoint().use { search ->
                search.transport.search()
                search.rooms.next().single { it.id == roomId }
            }
            val original = Endpoint().use { first ->
                first.transport.join(room)
                val remote = host.connected.next()
                val server = first.connected.next()
                host.transport.stopDiscovery()
                server.send("first")
                assertEquals(remote to "first", host.messages.next())
                remote
            }
            assertSame(original, host.disconnected.next())
            // A new probe must not reveal a table already in play. Use an
            // independent reply socket so no prior discovery result is cached.
            DatagramSocket().use { socket ->
                val probe = "riichi/1 ?".toByteArray()
                socket.soTimeout = 600
                socket.send(DatagramPacket(probe, probe.size, loopback, 42956))
                val reply = DatagramPacket(ByteArray(128), 128)
                try {
                    socket.receive(reply)
                    val announcement = String(reply.data, 0, reply.length)
                    assertTrue("Playing room still advertised", roomId !in announcement)
                } catch (_: SocketTimeoutException) {
                    // No active host on the discovery port.
                }
            }
            Endpoint().use { resumed ->
                resumed.transport.join(room)
                val replacement = host.connected.next()
                val server = resumed.connected.next()
                assertNotSame(original, replacement)
                replacement.send("resumed")
                assertEquals(server to "resumed", resumed.messages.next())
                server.send("next")
                assertEquals(replacement to "next", host.messages.next())
                assertTrue(resumed.errors.isEmpty())
            }
            assertTrue(host.errors.isEmpty())
        }
    }

    @Test fun loopbackDiscoveryJoinAndLiveTrafficSurviveStoppingAdvertisements() {
        Endpoint().use { host ->
            host.transport.host(roomId, south = true, count = 1)
            Endpoint().use { search ->
                search.transport.search()
                val room = search.rooms.next().single()
                assertEquals(roomId, room.id)
                assertTrue(room.south)
                assertEquals(1, room.count)
                host.transport.advertise(2)
                search.transport.refresh()
                assertEquals(room.copy(count = 2), search.rooms.next().single())
                // A bad connection must not break the listener for later players.
                Socket(loopback, room.port).use {
                    val invalid = host.connected.next()
                    DataOutputStream(it.getOutputStream()).writeInt(Int.MAX_VALUE)
                    assertSame(invalid, host.disconnected.next())
                }
                Endpoint().use { guest ->
                    guest.transport.join(room)
                    val remote = host.connected.next()
                    val server = guest.connected.next()
                    host.transport.advertise(0)
                    server.send("加入\n$roomId")
                    assertEquals(remote to "加入\n$roomId", host.messages.next())
                    val board = "一索".repeat(20000)
                    remote.send(board)
                    remote.send("结算")
                    remote.close()
                    assertEquals(server to board, guest.messages.next())
                    assertEquals(server to "结算", guest.messages.next())
                    assertSame(server, guest.disconnected.next())
                    assertTrue(guest.errors.isEmpty())
                }
                assertTrue(search.errors.isEmpty())
            }
            assertTrue(host.errors.isEmpty())
        }
    }
}
