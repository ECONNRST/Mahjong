package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ScoredYakuTest {
    private fun board(melds: String = "[]", dora: String = "N") = JSONObject(
        """{"players":[{},{},{"melds":$melds},{}]}"""
    ).put("dora", JSONArray(dora.split(' ')))

    private fun win(han: Int, vararg names: String) = JSONObject().put("actor", 2)
        .put("han", han).put("yaku", JSONArray(names.toList()))

    @Test fun redRonUsesTheWinningCopyExactlyOnceAndPreservesOrder() {
        val w = win(5, "断幺九", "平和", "三色同顺", "赤宝牌")
            .put("hand", JSONArray("3m 4m 3p 4p 5p 7p 7p 3s 4s 5s 6s 7s 8s".split(' ')))
            .put("pai", "5mr")
        assertEquals(listOf("断幺九　1番", "平和　1番", "三色同顺　2番", "赤宝牌　1番"),
            scoredYaku(w, board()))
    }

    @Test fun reductionsRequireEvidenceOfAnOpenMeld() {
        val opened = board("""[{"type":"chi","tiles":["1m","2m","3m"]}]""")
        for ((name, full) in listOf("混全带幺九" to 2, "一气通贯" to 2, "三色同顺" to 2,
            "纯全带幺九" to 3, "混一色" to 3, "清一色" to 6)) {
            assertEquals(listOf("$name　${full}番"), scoredYaku(win(full, name), board()))
            assertEquals(listOf("$name　${full - 1}番"), scoredYaku(win(full - 1, name), opened))
            assertEquals(listOf(name), scoredYaku(win(full, name), JSONObject()))
        }
        assertEquals(listOf("三色同刻　2番"), scoredYaku(win(2, "三色同刻"), opened))
        assertEquals(listOf("立直"), scoredYaku(win(1, "立直"), opened))
    }

    @Test fun ankanStaysClosedAndRepeatedIndicatorsCountAllFourCopies() {
        for (kind in listOf("ankan", "kakan", "daiminkan")) {
            val b = board("""[{"type":"$kind","tiles":["1p","1p","1p","1p"]}]""", "9p 9p")
            val value = if (kind == "ankan") 2 else 1
            val w = win(value + 8, "一气通贯", "宝牌")
                .put("hand", JSONArray("1m 2m 3m 4m 5m 7m 8m 9m 9s 9s".split(' ')))
                .put("pai", "6m")
            assertEquals(listOf("一气通贯　${value}番", "宝牌　8番"), scoredYaku(w, b))
        }
    }

    @Test fun countedYakumanRetainsIndividualBonusValues() {
        val b = board("""[{"type":"ankan","tiles":["E","E","E","E"]}]""", "4p N")
        val w = win(14, "立直", "一气通贯", "赤宝牌", "宝牌", "里宝牌", "场风牌")
            .put("hand", JSONArray("1m 2m 3m 4m 5m 6m 7m 8m 9m 5p".split(' ')))
            .put("pai", "5pr").put("ura", JSONArray(listOf("5mr", "4p")))
            .put("yakuman", false)
        assertEquals(listOf("立直　1番", "一气通贯　2番", "赤宝牌　1番", "宝牌　6番",
            "里宝牌　3番", "场风牌　1番"), scoredYaku(w, b))
        w.remove("ura")
        assertEquals(listOf("立直", "一气通贯", "赤宝牌", "宝牌", "里宝牌", "场风牌"),
            scoredYaku(w, b))
    }

    @Test fun dragonCyclesAndDuplicateLabelsDoNotMultiplyTwice() {
        val b = board("""[{"type":"pon","tiles":["P","P","P"]}]""", "C")
        val w = win(4, "役牌 白", "宝牌", "宝牌", "宝牌")
            .put("hand", JSONArray("1m 2m 3m 4p 5p 6p 7s 8s 9s 2s".split(' ')))
            .put("pai", "2s")
        assertEquals(listOf("役牌 白　1番", "宝牌　1番", "宝牌　1番", "宝牌　1番"), scoredYaku(w, b))
        w.put("yaku", JSONArray(listOf("役牌 白", "宝牌")))
        assertEquals(listOf("役牌 白　1番", "宝牌　3番"), scoredYaku(w, b))
        w.put("pai", "?")
        assertEquals(listOf("役牌 白", "宝牌"), scoredYaku(w, b))
    }

    @Test fun naturalYakumanCanStackWithoutLosingTheirIndividualWeights() {
        val w = win(39, "字一色", "大四喜").put("yakuman", true)
        assertEquals(listOf("字一色　役满", "大四喜　2倍役满"), scoredYaku(w, board()))
        w.put("han", 26)
        assertEquals(listOf("字一色", "大四喜"), scoredYaku(w, board()))
    }

    @Test fun incompleteOrInconsistentDataLeavesEveryLineUnannotated() {
        assertEquals(emptyList<String>(), scoredYaku(JSONObject(), board()))
        assertEquals(listOf("立直", "平和"), scoredYaku(win(3, "立直", "平和"), board()))
        assertEquals(listOf("立直", "未知役"), scoredYaku(win(2, "立直", "未知役"), board()))
        assertEquals(listOf("断幺九", "赤宝牌"), scoredYaku(win(2, "断幺九", "赤宝牌"), board()))
    }
}
