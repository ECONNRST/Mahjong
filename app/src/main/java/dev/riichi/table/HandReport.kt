package dev.riichi.table

import kotlin.math.roundToInt

/** Inclusive decision indices, not move numbers on the replay tape. */
data class HandReport(
    val start: Int,
    val end: Int,
    val answers: Map<Int, Advice> = emptyMap(),
    val running: Boolean = false,
)

/** Do not let a missing recommendation look like a disagreement. */
internal fun Decision.matchesAdvice(advice: Advice): Boolean? {
    return when (agreement(advice)) {
        Agreement.Failed -> null
        Agreement.Single -> choiceKey(selected) == choiceKey(advice.index)
        Agreement.First -> true
        Agreement.Second, Agreement.Other -> false
    }
}

// Repeated dealer hands share kyoku but have different honba.
private fun Decision.sameHand(other: Decision) =
    board.getInt("wind") == other.board.getInt("wind") &&
        board.getInt("kyoku") == other.board.getInt("kyoku") &&
        board.getInt("honba") == other.board.getInt("honba")

internal fun Review.thisHand(): IntRange {
    var start = index
    var end = index
    while (start > 0 && current.sameHand(decisions[start - 1])) start--
    while (end < decisions.lastIndex && current.sameHand(decisions[end + 1])) end++
    return start..end
}

/** Only the relationship to the recorded action belongs in the directory.
 * Never copy policy moves, probabilities or a player's blind retry into it. */
internal enum class Agreement {
    First, Second, Other, Single, Failed;

    val different get() = this == Second || this == Other
}

private fun Decision.choiceKey(index: Int): String? {
    val move = board.optJSONArray("legal")?.optJSONArray(0)?.optJSONObject(index) ?: return null
    if (move.optInt("actor", 0) != 0 || move.optString("type").isBlank()) return null
    // Identical tedashi from different slots is one choice. Red tiles and
    // tsumogiri stay separate. Distinct calls can use different combinations.
    return if (move.optString("type") == "dahai") board.discardKey(index) else "action/$index"
}

/** No policy can offer a distinct alternative when every legal slot is
 * the same choice. Missing actions must still go through error handling. */
internal fun Decision.onlyOneChoice(): Boolean {
    val actual = choiceKey(selected) ?: return false
    return (0 until board.actions().length()).all { choiceKey(it) == actual }
}

internal fun Decision.agreement(advice: Advice): Agreement {
    if (advice.error != null) return Agreement.Failed
    val actual = choiceKey(selected) ?: return Agreement.Failed
    val first = choiceKey(advice.index) ?: return Agreement.Failed
    val indices = mutableSetOf<Int>()
    var seenFirst = false
    var second: String? = null
    var nextProbability = -1.0
    var sum = 0.0
    // A declaration groups several reach+discard probabilities in the UI.
    // It may outrank the policy's actual first move after grouping. Keep
    // Advice.index as first, then take the most likely distinct alternative.
    for ((index, probability) in advice.candidates) {
        if (!indices.add(index) || probability !in 0.0..1.0) return Agreement.Failed
        val key = choiceKey(index) ?: return Agreement.Failed
        sum += probability
        if (key == first) seenFirst = true
        else if (probability > nextProbability) {
            second = key
            nextProbability = probability
        }
    }
    // Top-k and post-declaration filtering may retain only part of the mass.
    return when {
        !seenFirst || sum <= 0.0 || sum > 1.00001 -> Agreement.Failed
        second == null -> Agreement.Single
        actual == first -> Agreement.First
        actual == second -> Agreement.Second
        else -> Agreement.Other
    }
}

internal fun Decision.isDifference(advice: Advice) = agreement(advice).different

/** All three percentages have the same denominator. A single option, a failed
 * inference and a pending decision must all stay out of that denominator. */
open class ChoiceStats internal constructor(
    val start: Int,
    internal val outcomes: List<Agreement?>
) {
    val total = outcomes.size
    val end = start + total - 1
    val done = outcomes.count { it != null }
    val complete = done == total
    val failed = outcomes.count { it == Agreement.Failed }
    val first = outcomes.count { it == Agreement.First }
    val second = outcomes.count { it == Agreement.Second }
    val topTwo = first + second
    val differences = outcomes.mapIndexedNotNull { i, result -> if (result?.different == true) start + i else null }
    val compared = first + differences.size
    val firstRate = rate(first)
    val secondRate = rate(second)
    val topTwoRate = rate(topTwo)

    private fun rate(count: Int) = if (compared > 0) (count * 100.0 / compared).roundToInt() else null
}

class HandStats internal constructor(start: Int, outcomes: List<Agreement?>) : ChoiceStats(start, outcomes)

internal fun handStats(
    decisions: List<Decision>, start: Int, end: Int, answers: Map<Int, Advice>
) = HandStats(start, (start..end).map { i -> answers[i]?.let { decisions[i].agreement(it) } })

class ReviewStats internal constructor(
    val hands: List<HandStats>,
    val running: Boolean = false
) : ChoiceStats(0, hands.flatMap { it.outcomes }) {
    internal fun running(value: Boolean) = if (running == value) this else ReviewStats(hands, value)

    internal fun restarting() = ReviewStats(hands.map { hand ->
        if (hand.failed == 0) hand
        else HandStats(hand.start, hand.outcomes.map { if (it == Agreement.Failed) null else it })
    }, running = true)

    internal fun record(index: Int, result: Agreement?): ReviewStats {
        if (outcomes[index] == result) return this
        val updated = hands.map { hand ->
            if (index !in hand.start..hand.end) hand
            else HandStats(hand.start, hand.outcomes.toMutableList().apply { this[index - hand.start] = result })
        }
        return ReviewStats(updated, running)
    }
}

internal fun Review.statistics(): ReviewStats = stats ?: ReviewStats(buildList {
    var start = 0
    while (start < decisions.size) {
        var end = start
        while (end < decisions.lastIndex && decisions[start].sameHand(decisions[end + 1])) end++
        add(handStats(decisions, start, end, emptyMap()))
        start = end + 1
    }
})

data class DifferenceSearch(
    val direction: Int,
    val total: Int,
    val done: Int = 0,
    val failed: Int = 0,
    val running: Boolean = true
)

internal fun Review.differenceRange(direction: Int): IntProgression = when (direction) {
    -1 -> index - 1 downTo 0
    0 -> index..decisions.lastIndex
    1 -> index + 1..decisions.lastIndex
    else -> IntRange.EMPTY
}

/** A known match needs no policy call. A known difference may need one if
 * its answer was evicted and the player has hints enabled. */
internal fun Review.knownComparison(index: Int) = stats?.outcomes?.get(index)?.takeIf {
    search != null && it != Agreement.Failed && (!it.different || !hintsVisible)
}

internal fun Review.atChoice(index: Int, showHints: Boolean, answer: Advice?) =
    copy(index = index, report = null, search = null, stats = stats?.running(false),
        hintsVisible = showHints, advice = if (showHints) answer else null)
