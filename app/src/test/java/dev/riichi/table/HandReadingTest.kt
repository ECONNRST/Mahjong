package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class HandReadingTest {
    private fun board(vararg dora: String) = JSONObject("""{"players":[{},{},{"melds":[]},{}]}""")
        .put("dora", JSONArray(dora.toList()))

    private fun win(han: Int, vararg names: String) = JSONObject().put("actor", 2).put("target", 1)
        .put("han", han).put("fu", 30).put("yakuman", false).put("yaku", JSONArray(names.toList()))

    @Test fun onlyASingleWinnerGetsAnAutomaticReadout() {
        fun result(vararg hands: JSONObject) = board().put("result", JSONObject().put("wins", JSONArray(hands.toList())))
        val small = win(1, "断幺九")
        val big = win(5, "立直", "混一色", "一发")
        assertEquals(listOf("断幺九"), automaticReading(result(small), ReadingMode.Full))
        assertEquals(emptyList<String>(), automaticReading(result(small), ReadingMode.Brief))
        assertEquals(listOf("满贯"), automaticReading(result(big), ReadingMode.Brief))
        assertEquals(listOf("立直", "混一色", "一发", "满贯"), automaticReading(result(big), ReadingMode.Full))
        assertEquals(emptyList<String>(), automaticReading(result(big), ReadingMode.Manual))
        for (mode in ReadingMode.entries) {
            assertEquals(mode, ReadingMode.decode(mode.id))
            assertEquals(emptyList<String>(), automaticReading(board(), mode))
            assertEquals(emptyList<String>(), automaticReading(result(small, big), mode))
            assertEquals(emptyList<String>(), automaticReading(result(JSONObject()), mode))
            assertEquals(if (mode == ReadingMode.Manual) emptyList() else listOf("流局"),
                automaticReading(result(), mode))
        }
        assertEquals(ReadingMode.Full, ReadingMode.decode("missing"))
    }

    @Test fun windNamesFollowTheWinnerAndDealerAndCombineBothYakuInPlace() {
        val names = "东南西北"
        for (winner in 0..3) for (dealer in 0..3) for (round in 0..3) {
            val seat = (winner + 4 - dealer) % 4
            val b = board().put("oya", dealer).put("wind", round)
            val w = win(3, "场风牌", "役牌 中", "自风牌").put("actor", winner)
            val expected = if (seat == round) listOf("连风牌 ${names[round]}", "役牌 中")
                else listOf("役牌 ${names[round]}", "役牌 中", "役牌 ${names[seat]}")
            assertEquals(expected, readingLabels(b, w))
            assertEquals(listOf("役牌 ${names[seat]}"),
                readingLabels(b, win(1, "自风牌").put("actor", winner)))
        }
    }

    @Test fun windReadingsKeepGenericNamesWhenDataIsMissingOrInvalid() {
        val w = win(2, "自风牌", "场风牌")
        assertEquals(listOf("自风牌", "场风牌"), readingLabels(board(), w))
        val b = board().put("oya", -1).put("wind", 4)
        assertEquals(listOf("自风牌", "场风牌"), readingLabels(b, w))
        b.put("wind", 2)
        assertEquals(listOf("自风牌", "役牌 西"), readingLabels(b, w))
        b.put("oya", 0)
        assertEquals(listOf("连风牌 西"), readingLabels(b, w))
        assertEquals(listOf("自风牌", "役牌 西"), readingLabels(b, win(2, "自风牌　1番", "场风牌")))
        assertEquals(listOf("自风牌", "役牌 西"), readingLabels(b, w.put("actor", "2")))
    }

    @Test fun readingIncludesTheWinningRedFiveAndACombinedDoraLabel() {
        val w = win(7, "断幺九", "平和", "三色同顺", "宝牌", "赤宝牌")
            .put("hand", JSONArray("3m 4m 3p 4p 5p 7p 7p 3s 4s 5s 6s 7s 8s".split(' ')))
            .put("pai", "5mr")
        assertEquals(listOf("断幺九", "平和", "三色同顺", "宝牌2", "赤宝牌", "跳满"),
            readingLabels(board("6p"), w))
    }

    @Test fun repeatedBonusesKeepTheirFirstPositionsAndSeparateTheThreeTypes() {
        val w = win(12, "立直", "宝牌", "断幺九", "赤宝牌", "宝牌", "里宝牌", "赤宝牌", "平和", "赤宝牌", "三色同顺")
            .put("hand", JSONArray("3m 4m 3p 4p 5pr 7p 7p 3s 4s 5sr 6s 7s 8s".split(' ')))
            .put("pai", "5mr").put("ura", JSONArray(listOf("6p")))
        assertEquals(listOf("立直", "宝牌2", "断幺九", "赤宝牌3", "里宝牌2", "平和", "三色同顺", "三倍满"),
            readingLabels(board("6p"), w))
    }

    @Test fun repeatedIndicatorsUseNineButNeverTruncateHigherCountsToNine() {
        for (type in listOf("宝牌", "里宝牌")) {
            for (n in 3..4) {
                val markers = List(n) { "C" }
                val w = win(2 + n * 3, "立直", "役牌 白", type)
                    .put("hand", JSONArray("P P P 2m 3m 4m 4p 5p 6p 6s 7s 8s 9m".split(' ')))
                    .put("pai", "9m").put("ura", JSONArray(markers))
                val b = if (type == "宝牌") board(*markers.toTypedArray()) else board("N")
                val expected = if (n == 3) listOf("立直", "役牌 白", "${type}9", "三倍满")
                    else listOf("立直", "役牌 白", type, "累计役满")
                assertEquals(expected, readingLabels(b, w))
            }
        }
    }

    @Test fun noGuessedCountsForMissingTilesInconsistentTotalsOrUnverifiedNames() {
        val w = win(4, "立直", "宝牌", "宝牌", "里宝牌", "里宝牌", "赤宝牌", "赤宝牌", "赤宝牌", "赤宝牌")
        assertEquals(listOf("立直", "宝牌", "里宝牌", "赤宝牌"), readingLabels(board("6p"), w))
        val wrong = win(3, "断幺九", "平和", "三色同顺", "宝牌")
            .put("hand", JSONArray("3m 4m 3p 4p 5p 7p 7p 3s 4s 5s 6s 7s 8s".split(' ')))
            .put("pai", "5m")
        assertEquals(listOf("断幺九", "平和", "三色同顺", "宝牌"), readingLabels(board("6p"), wrong))
        assertEquals(listOf("未知役", "宝牌"), readingLabels(board(), win(2, "未知役", "宝牌　2番")))
        assertEquals(emptyList<String>(), readingLabels(board(), JSONObject()))
    }

    @Test fun limitUsesTheSelectedWinnersHanAndFuWithoutRounding() {
        val w = win(4, "立直", "混一色")
        assertEquals(listOf("立直", "混一色"), readingLabels(board(), w))
        assertEquals(listOf("立直", "混一色", "满贯"), readingLabels(board(), w.put("fu", 40)))
        assertEquals(listOf("立直", "一发", "清一色", "倍满"),
            readingLabels(board(), win(8, "立直", "一发", "清一色")))
    }

    @Test fun naturalYakumanUseTheExactRecordedLabelsAndFallbackAboveTriple() {
        fun read(vararg names: String, han: Int) = readingLabels(board(),
            win(han, *names).put("yakuman", true).put("fu", 0))
        assertEquals(listOf("大三元", "役满"), read("大三元", han = 13))
        assertEquals(listOf("大四喜", "2 倍役满"), read("大四喜", han = 26))
        assertEquals(listOf("字一色", "大四喜", "3 倍役满"), read("字一色", "大四喜", han = 39))
        assertEquals(listOf("字一色", "大四喜", "四暗刻", "役满"), read("字一色", "大四喜", "四暗刻", han = 52))
    }
}
