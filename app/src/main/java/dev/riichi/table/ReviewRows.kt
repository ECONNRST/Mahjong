package dev.riichi.table

// Both reports must filter *after* masking the complete hand. A hidden
// follow-up must stay hidden even if the preceding choice isn't a difference.
internal data class ReportRow(
    val index: Int, val number: Int, val moment: ReviewMoment?, val result: Agreement?
)

internal fun HandStats.reportRows(moments: List<ReviewMoment?>) = outcomes.mapIndexed { i, result ->
    ReportRow(start + i, i + 1, moments[i], result)
}

internal fun rateLabel(rate: Int?) = if (rate == null) "—" else "$rate%"

// The directory works before the player starts a scan, including old games
// with no engine support. The boundaries match the marks on the review rail.
internal fun ReviewPositions.emptyStats(): ReviewStats {
    val starts = rounds.toList()
    return ReviewStats(starts.mapIndexed { i, start ->
        val next = starts.getOrNull(i + 1) ?: moments.size
        HandStats(start, List(next - start) { null })
    })
}

internal fun ReviewStats.analysisAction() = when {
    running -> "暂停分析"
    complete && failed > 0 -> "重试失败项"
    complete -> null
    done > 0 -> "继续分析"
    else -> "分析全场"
}

internal fun HandStats.differenceLabel() = when {
    differences.isNotEmpty() -> "分歧 ${differences.size} 手"
    done == 0 -> "未分析"
    failed == total -> "分析失败"
    compared == 0 -> "暂无可比项"
    !complete || failed > 0 -> "暂未见分歧"
    else -> "无分歧"
}
