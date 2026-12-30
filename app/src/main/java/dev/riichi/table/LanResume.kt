package dev.riichi.table

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Client-only checkpoint. The host remains the only source of the current
 * board, other players' choices and the final replay. Never log the ticket. */
internal class GuestCheckpoint(
    val ticket: LanTicket,
    val choices: Map<Int, Int>,
    val marks: Set<Int>,
    val assisted: Boolean,
    val reachSlot: Int?
) {
    fun encode(): ByteArray {
        val table = ticket.table
        val decisions = JSONArray()
        for ((step, index) in choices) decisions.put(JSONArray().put(step).put(index))
        return JSONObject()
            .put("schema", 1)
            .put("id", table.id).put("host", ticket.room.host).put("port", ticket.room.port)
            .put("south", table.south).put("simple", table.simple).put("seat", table.seat)
            .put("seats", JSONArray(table.seats.map { it.name })).put("secret", ticket.secret)
            .put("step", ticket.step).put("choice", ticket.choice).put("reach", reachSlot)
            .put("decisions", decisions).put("marks", JSONArray(marks.toList()))
            .put("assisted", assisted).toString().toByteArray()
    }

    companion object {
        fun decode(bytes: ByteArray): GuestCheckpoint {
            val json = JSONObject(bytes.decodeToString())
            require(json.getInt("schema") == 1)
            val id = json.getString("id")
            require(UUID.fromString(id).toString() == id)
            val player = json.getInt("seat")
            val south = json.getBoolean("south")
            val address = json.getString("host")
            require(address.length in 7..15 && address.all { it in '0'..'9' || it == '.' })
            val port = json.getInt("port")
            require(port in 1024..65535)
            val room = LanRoom(id, address, port, south, 4)
            val seats = List(4) { LanSeat.valueOf(json.getJSONArray("seats").getString(it)) }
            require(player in 1..3 && seats[0] == LanSeat.Human && seats[player] == LanSeat.Human)
            val table = LanTable(id, south, player, seats, json.getBoolean("simple"))
            require(table.full)
            val step = json.getInt("step")
            require(step in 0..3000)
            val pending = (json.opt("choice") as? Int)?.also { require(it in -1..63) }
            val slot = (json.opt("reach") as? Int)?.also { require(it in 0..13) }
            val secret = json.getString("secret")
            require(secret.isNotBlank())
            val log = json.getJSONArray("decisions")
            val decisions = buildMap {
                for (i in 0 until log.length()) {
                    val row = log.getJSONArray(i)
                    val at = row.getInt(0)
                    val action = row.getInt(1)
                    require(at in 0..step && action in 0..63)
                    put(at, action)
                }
            }
            val marked = json.getJSONArray("marks")
            val marks = List(marked.length()) { marked.getInt(it).also { n -> require(n in 0..step) } }.toSet()
            return GuestCheckpoint(LanTicket(room, table, secret, step, pending),
                decisions, marks, json.getBoolean("assisted"), slot)
        }
    }
}

/** Accessed only by the Game mailbox, off the UI thread. Files live in the
 * app-private no-backup directory and are deleted on explicit leave or end. */
internal class GuestResumeFile(path: File) {
    private val file = AtomicFile(path)

    fun read(): GuestCheckpoint? {
        return try {
            GuestCheckpoint.decode(file.readFully())
        } catch (_: Exception) {
            clear()
            null
        }
    }

    fun write(checkpoint: GuestCheckpoint): Boolean {
        val bytes = checkpoint.encode()
        return try {
            val stream = file.startWrite()
            try {
                stream.write(bytes)
                file.finishWrite(stream)
                true
            } catch (e: IOException) {
                file.failWrite(stream)
                false
            }
        } catch (_: IOException) {
            false
        }
    }

    fun clear() = file.delete()
}
