package dev.riichi.table

/** Seats are relative to the player and stay fixed when the dealer changes. */
data class VoiceCast(
    val self: Int = 0,
    val right: Int = 1,
    val across: Int = 2,
    val left: Int = 3,
    val reader: Int = 0
) {
    init {
        require(self in 0..7 && right in 0..7 && across in 0..7 && left in 0..7 && reader in 0..1)
    }

    val label: String get() = when (this) {
        Women -> "女声"
        Men -> "男声"
        Mixed -> "混合"
        else -> "自选"
    }

    internal val isPreset get() = this == Women || this == Men || this == Mixed

    operator fun get(seat: Int): Int = when (seat) {
        0 -> self
        1 -> right
        2 -> across
        3 -> left
        4 -> reader
        else -> 0
    }

    fun withRole(seat: Int, role: Int): VoiceCast {
        if (role !in 0..7) return this
        return when (seat) {
            0 -> copy(self = role)
            1 -> copy(right = role)
            2 -> copy(across = role)
            3 -> copy(left = role)
            4 -> if (role <= 1) copy(reader = role) else this
            else -> this
        }
    }

    fun male(seat: Int): Boolean = if (seat == 4) reader == 1 else this[seat] >= 4

    internal fun encode(): String = "$self$right$across$left$reader"

    companion object {
        val Women = VoiceCast()
        val Men = VoiceCast(4, 5, 6, 7, 1)
        val Mixed = VoiceCast(0, 5, 2, 7, 0)

        internal fun decode(value: Any?): VoiceCast {
            if (value !is String || value.length != 5 ||
                (0..3).any { value[it] !in '0'..'7' } || value[4] !in '0'..'1') return Women
            return VoiceCast(value[0] - '0', value[1] - '0', value[2] - '0', value[3] - '0', value[4] - '0')
        }
    }
}
