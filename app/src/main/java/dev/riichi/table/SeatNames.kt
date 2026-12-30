package dev.riichi.table

import org.json.JSONObject

// The board always puts the local player at zero. Identify the host and break ties using
// the absolute seating order at the start of the match.
internal fun startingSeat(seat: Int, originSeat: Int): Int = (seat + originSeat) and 3

private val positions = arrayOf("自家", "下家", "对家", "上家")

internal fun seatPosition(seat: Int): String = positions[seat]

internal fun seatRole(seat: Int, opponent: String, humanSeats: Int, originSeat: Int): String = when {
    humanSeats and (1 shl seat) == 0 -> opponent
    startingSeat(seat, originSeat) == 0 -> "房主"
    else -> "玩家"
}

internal fun seatName(seat: Int, opponent: String, humanSeats: Int = 0, originSeat: Int = 0): String = when (seat) {
    0 -> seatPosition(seat)
    in 1..3 -> "${seatRole(seat, opponent, humanSeats, originSeat)} ${seatPosition(seat)}"
    else -> opponent
}

internal fun JSONObject.playerName(seat: Int, opponent: String) =
    seatName(seat, opponent, optInt("humanSeats"), optInt("originSeat"))

// The current wind can change in overtime. Use the match option even in a late hand.
internal fun tableFormat(board: JSONObject) = if (board.optBoolean("south")) "四人南" else "四人东"
