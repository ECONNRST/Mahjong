package dev.riichi.table

// A single batch can contain both an opponent's discard and our next draw.
// During playback describe the event. At a recorded stop describe the same
// pre-choice position as blind review, without reading the recorded answer.
internal fun replayCaption(replay: ReplayState): String {
    val frame = replay.frame
    if (replay.playing || frame.step !in 0 until replay.total || frame.board.settled() ||
        frame.board.optBoolean("done") || replay.decisions.binarySearchBy(frame.step) { it.step } < 0
    ) return frame.label

    val moment = reviewMoment(frame.board)
    val cue = when (moment.kind) {
        "立直切牌" -> return "自家已宣言立直 · 切牌"
        "鸣后切牌" -> return "自家${moment.context} · 切牌"
        "切牌" -> "切牌"
        "吃牌" -> "可吃"
        "碰牌" -> "可碰"
        "鸣牌" -> "可吃碰"
        "杠牌" -> "可开杠"
        "九种九牌" -> "可流局"
        "立直", "自摸", "荣和", "明杠", "抢杠" -> "可${moment.kind}"
        else -> "待回应"
    }
    val tile = moment.tile?.let(::tileName).orEmpty()
    return "${moment.context}$tile · $cue"
}
