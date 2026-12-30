package dev.riichi.table

/** Prefer a decision from the same hand. A dealing frame can precede its
 * first decision, and some hands contain no self decisions at all. */
internal fun ReplayState.contextIndex(): Int? {
    if (decisions.isEmpty()) return null
    val position = decisions.binarySearchBy(frame.step) { it.step }
    if (position >= 0) return position
    val next = -position - 1
    val handStart = hands.lastOrNull { it <= frame.step } ?: 0
    return if (next > 0 && decisions[next - 1].step >= handStart) next - 1
    else next.coerceAtMost(decisions.lastIndex)
}

/** Directional searches are relative to the playhead, not the nearby
 * analysis cursor. Never skip a choice when paused between decisions. */
internal fun List<Decision>.searchFrom(step: Int, direction: Int): IntProgression {
    val hit = binarySearchBy(step) { it.step }
    val insertion = if (hit >= 0) hit else -hit - 1
    return when (direction) {
        -1 -> insertion - 1 downTo 0
        0 -> insertion..lastIndex
        1 -> (if (hit >= 0) hit + 1 else insertion)..lastIndex
        else -> IntRange.EMPTY
    }
}

internal fun ReplayState.inCurrentHand(decision: Decision): Boolean {
    val start = hands.lastOrNull { it <= frame.step } ?: 0
    val end = hands.firstOrNull { it > frame.step } ?: total + 1
    return decision.step in start until end
}
