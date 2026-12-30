package dev.riichi.table

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewMomentTest {
    // Legal indices 1 and 4 are interchangeable hand discards at slots 5 and 4.
    // The red copy sits at slot 3 and the ordinary drawn copy at slot 13.
    private fun board() = JSONObject("""
        {
          "wind":0, "kyoku":2, "honba":1, "drawn":true,
          "hand":["1m","2m","3m","5mr","5m","5m","7m","8m","9m","1p","2p","3p","S","5m"],
          "dora":[],
          "players":[{"river":[],"melds":[]},{"river":[],"melds":[]},
                     {"river":[],"melds":[]},{"river":[],"melds":[]}],
          "events":[[{"type":"start_kyoku"},{"type":"tsumo","actor":0,"pai":"5m"}],[],[],[]],
          "legal":[[
            {"type":"reach","actor":0},
            {"type":"dahai","actor":0,"index":5,"pai":"5m","tsumogiri":false},
            {"type":"dahai","actor":0,"index":3,"pai":"5mr","tsumogiri":false},
            {"type":"dahai","actor":0,"index":13,"pai":"5m","tsumogiri":true},
            {"type":"dahai","actor":0,"index":4,"pai":"5m","tsumogiri":false},
            {"type":"dahai","actor":0,"index":12,"pai":"S","tsumogiri":false}
          ],[],[],[]]
        }
    """)

    private fun marks(b: JSONObject, actual: Int, retry: Int, suggestion: Int?) =
        comparisonMarks(b, reviewMoment(b), actual, retry, suggestion?.let { Advice(it, emptyList()) })

    @Test fun onlyInterchangeableHeldCopiesShareADiscardKey() {
        val b = board()
        val held = b.discardKey(1)
        assertNotNull(held)
        assertEquals(held, b.discardKey(4))
        assertEquals(4, listOf(1, 2, 3, 5).mapNotNull { b.discardKey(it) }.toSet().size)
        assertNotEquals(held, b.discardKey(2)) // red
        assertNotEquals(held, b.discardKey(3)) // drawn
    }

    @Test fun aHandSlotCannotStandInForAnInvalidLegalAction() {
        val b = board()
        assertNull(b.discardKey(-1))
        assertNull(b.discardKey(13))
        assertNull(b.discardKey(0)) // declaration
        assertNull(JSONObject().discardKey(0))
        b.actions().put(JSONObject("""{"type":"dahai"}"""))
            .put(JSONObject("""{"type":"dahai","pai":null}"""))
            .put(JSONObject("""{"type":"dahai","pai":" "}"""))
        for (index in 6..8) assertNull(b.discardKey(index))
    }

    @Test fun directRevealOnlyShowsTwoLabelsAndUsesTheActualPhysicalCopy() {
        val b = board()
        val before = b.toString()
        val result = marks(b, actual = 4, retry = -1, suggestion = 1)
        assertEquals(listOf("实战", "建议"), result.map { it.title })
        assertEquals(listOf(4, 4), result.map { it.slot })
        assertEquals("实战与建议一致", summary(result))
        assertEquals(before, b.toString())
    }

    @Test fun retryingTheOtherCopyPreservesBothSlotsAndAttachesAdviceToTheRetry() {
        val b = board()
        val result = marks(b, actual = 4, retry = 1, suggestion = 4)
        assertEquals(listOf("实战", "重选", "建议"), result.map { it.title })
        assertEquals(listOf(4, 5, 5), result.map { it.slot })
        assertEquals("三者一致", summary(result))
        val other = marks(b, actual = 1, retry = 4, suggestion = 5)
        assertEquals(listOf(5, 4, 12), other.map { it.slot })
        assertEquals("重选与实战一致", summary(other))
    }

    @Test fun anOrdinaryFiveARedFiveAndATsumogiriHaveThreeDistinctFlags() {
        val b = board()
        val result = marks(b, actual = 4, retry = 2, suggestion = 3)
        assertEquals(listOf(4, 3, 13), result.map { it.slot })
        assertEquals(listOf("手切", "手切", "摸切"), result.map { it.move?.verb })
        assertEquals(listOf("5m", "5mr", "5m"), result.map { it.move?.tiles?.single()?.tile })
        assertEquals("三种选择不同", summary(result))
        assertEquals("重选与建议一致", summary(marks(b, 3, 4, 1)))
        assertEquals("实战与建议一致", summary(marks(b, 1, 3, 4)))
    }

    @Test fun pendingOrInvalidAdviceCannotCreateAHandFlagOrAnAgreement() {
        val b = board()
        for (suggestion in listOf(null, -1, 13)) {
            val result = marks(b, 1, 4, suggestion)
            assertEquals(-1, result.last().slot)
            assertNull(result.last().move)
            assertEquals("", summary(result))
        }
    }

    @Test fun callsCompareTheirActualTilesAndNeverPointAtAHandSlot() {
        val b = board().put("drawn", false)
            .put("hand", JSONArray("1m 2m 3m 5mr 5m 6m 7m 8m 9m 1p 2p 3p S".split(' ')))
        b.getJSONArray("events").put(0, JSONArray("""[
            {"type":"start_kyoku"},{"type":"dahai","actor":3,"pai":"P"},
            {"type":"dahai","actor":3,"pai":"4m"},{"type":"reach_accepted","actor":3}
        ]"""))
        b.getJSONArray("legal").put(0, JSONArray("""[
            {"type":"chi","pai":"4m","consumed":["5m","6m"]},
            {"type":"chi","pai":"4m","consumed":["5mr","6m"]},
            {"type":"none"}
        ]"""))
        val point = reviewMoment(b)
        assertEquals("上家打出", point.context)
        assertEquals("4m", point.tile)
        assertEquals(2, point.turn)
        assertEquals(point, point.forDirectory())
        val result = marks(b, 0, 1, 2)
        assertTrue(result.all { it.slot == -1 && it.discard == null })
        assertEquals("三种选择不同", summary(result))
        assertEquals(listOf(Face("4m", true), Face("5mr"), Face("6m")), result[1].move?.tiles)
        assertEquals("实战与建议一致", summary(marks(b, 2, 0, 2)))
    }

    @Test fun rowsCollapseOnlyIdenticalCutsWithoutLosingRedOrDrawnChoices() {
        val b = board()
        val physical = discardEfficiency(b)
        assertEquals(listOf(1, 2, 3, 4, 5), physical.map { it.action })
        val rows = DiscardRows(b, physical)
        assertEquals(4, rows.sorted.size)
        assertEquals(setOf(1, 2, 3, 5), rows.sorted.map { it.action }.toSet())
        assertEquals(1, rows.key(4))
        assertEquals(2, rows.key(2))
        assertEquals(3, rows.key(3))
        assertEquals(listOf(1, 2, 3), rows.sorted.map { it.action }.filter { it != 5 })
    }

    @Test fun missingAndZeroProbabilitiesRemainDistinctAndCopiesAreSummedOnce() {
        val b = board()
        val rows = DiscardRows(b, discardEfficiency(b))
        assertTrue(rows.probability(null).isEmpty())
        assertTrue(rows.probability(Advice(-1, emptyList(), "暂不可用")).isEmpty())
        val values = rows.probability(Advice(4, listOf(
            1 to .125, 4 to .375, 2 to .25, 3 to 0.0,
            0 to .125, -1 to .0625, 13 to .0625
        )))
        assertEquals(mapOf(1 to .5, 2 to .25, 3 to 0.0), values)
        assertFalse(5 in values)
    }

    @Test fun invalidRowsAreIgnoredAndNeverShareANullGroup() {
        val b = board()
        val moves = listOf(-1, 0, 1, 4, 13).map { Efficiency(it, 0, mapOf("S" to 3)) }
        val rows = DiscardRows(b, moves)
        assertEquals(listOf(moves[2]), rows.sorted)
        for (key in listOf(null, -1, 0, 2, 13)) assertNull(rows.key(key))
        assertEquals(1, rows.key(4))
        assertTrue(rows.probability(Advice(2, listOf(2 to 1.0))).isEmpty())
        assertTrue(DiscardRows(b, emptyList()).sorted.isEmpty())
    }

    @Test fun calledTilesAndADeclarationDoNotDistortTheTurnNumber() {
        val b = board()
        b.getJSONArray("events").put(0, JSONArray("""[
            {"type":"dahai","actor":0,"pai":"9s"},{"type":"start_kyoku"},
            {"type":"dahai","actor":0,"pai":"1s"},{"type":"pon","actor":1,"pai":"1s"},
            {"type":"tsumo","actor":0,"pai":"5m"},{"type":"reach","actor":0}
        ]"""))
        b.getJSONArray("players").getJSONObject(0).put("stage", true)
        val point = reviewMoment(b)
        assertEquals(2, point.turn)
        assertEquals("立直切牌", point.kind)
        assertNull(point.tile)
    }

    @Test fun directoryHidesThePreviousAnswerWithoutChangingTheDecisionAtTheTable() {
        for ((action, context) in listOf("reach" to "立直宣言", "chi" to "吃牌后", "pon" to "碰牌后")) {
            val declared = action == "reach"
            val b = board().put("drawn", declared)
            b.getJSONArray("players").getJSONObject(0).put("stage", declared)
            b.getJSONArray("events").put(0, JSONArray("""[
                {"type":"start_kyoku"},{"type":"dahai","actor":0,"pai":"1p"},
                {"type":"$action","actor":0}
            ]"""))
            b.actions().remove(0) // Only discards remain after the declaration or call.
            val detail = reviewMoment(b)
            val entry = detail.forDirectory()
            assertEquals("自家行动", entry.context)
            assertEquals("打哪一张？", entry.question)
            assertEquals("切牌", entry.kind)
            assertNull(entry.tile)
            assertEquals(detail.round, entry.round)
            assertEquals(2, entry.turn)
            assertEquals(entry, entry.forDirectory())
            assertEquals(context, detail.context)
            assertEquals(if (declared) "立直切牌" else "鸣后切牌", detail.kind)
            assertEquals(if (declared) "立直打哪张？" else "打哪一张？", detail.question)
        }
    }

    @Test fun directoryKeepsTheDrawAndTheOfferToDeclareRiichi() {
        val b = board()
        val offer = reviewMoment(b)
        assertEquals("要立直吗？", offer.forDirectory().question)
        assertEquals(offer, offer.forDirectory())
        b.actions().remove(0)
        val draw = reviewMoment(b)
        assertEquals("自家摸入", draw.forDirectory().context)
        assertEquals("5m", draw.forDirectory().tile)
        assertEquals(draw, draw.forDirectory())
    }

    private fun ordinaryDraw() = board().also { it.actions().remove(0) }

    @Test fun reportShowsTheSameRowsAfterCallingOrPassing() {
        for (call in listOf("chi", "pon")) {
            val offer = board().put("drawn", false)
            offer.getJSONArray("events").put(0, JSONArray("""[
                {"type":"start_kyoku"},{"type":"dahai","actor":3,"pai":"4m"}
            ]"""))
            offer.getJSONArray("legal").put(0, JSONArray("""[
                {"type":"none"},{"type":"$call","actor":0,"pai":"4m"}
            ]"""))
            val discard = ordinaryDraw().put("drawn", false)
            discard.getJSONArray("events").put(0, JSONArray("""[
                {"type":"start_kyoku"},{"type":"$call","actor":0,"target":3,"pai":"4m"}
            ]"""))
            val draw = ordinaryDraw()
            fun rows(selected: Int, next: JSONObject) = reportMoments(listOf(
                Decision(4, offer, selected, false), Decision(5, next, 0, false)
            ), 0..1)
            assertEquals("自家摸入", reviewMoment(draw).context)
            assertEquals("鸣后切牌", reviewMoment(discard).kind)
            val passed = rows(0, draw)
            assertEquals(listOf(reviewMoment(offer), null), passed)
            assertEquals(passed, rows(1, discard))
        }
    }

    @Test fun reportAlsoHidesWhetherTheTurnRepeatedAfterARiichiOffer() {
        val offer = board()
        val declared = ordinaryDraw()
        declared.getJSONArray("players").getJSONObject(0).put("stage", true)
        val declined = ordinaryDraw()
        declined.getJSONArray("events").put(0, JSONArray("""[
            {"type":"start_kyoku"},{"type":"dahai","actor":0,"pai":"5m"},
            {"type":"tsumo","actor":0,"pai":"5m"}
        ]"""))
        assertNotEquals(reviewMoment(declared).turn, reviewMoment(declined).turn)
        for ((choice, next) in listOf(0 to declared, 1 to declined)) {
            val decisions = listOf(Decision(0, offer, choice, false), Decision(1, next, 0, false))
            assertEquals(listOf(reviewMoment(offer), null), reportMoments(decisions, decisions.indices))
        }
    }

    @Test fun reportUsesOnlyThePreviousOfferInTheSameHandAndKeepsOtherDraws() {
        val draw = ordinaryDraw()
        val offer = board()
        val decisions = listOf(
            Decision(1, board().put("honba", 0), 0, false),
            Decision(5, draw, 0, false), Decision(9, offer, 1, false),
            Decision(13, draw, 0, false), Decision(17, draw, 0, false)
        )
        val rows = reportMoments(decisions, 1..4)
        assertEquals(listOf(reviewMoment(draw), reviewMoment(offer), null, reviewMoment(draw)), rows)
        // A filter that removes the offer must not expose the following draw.
        assertEquals(listOf(null, reviewMoment(draw)), rows.slice(2..3))
        assertTrue(reportMoments(decisions, IntRange.EMPTY).isEmpty())
    }

    @Test fun roundAndBookmarkDirectoriesUseDecisionIndicesAndNeverExposeTheAnswer() {
        val b = board()
        val next = board().put("honba", 2)
        val entries = listOf(Decision(2, b, 1, false), Decision(5, b, 3, true),
            Decision(19, next, 4, true))
        val positions = ReviewPositions(entries)
        assertEquals(setOf(0, 2), positions.rounds)
        assertEquals(setOf(1, 2), positions.marks)
        assertEquals(positions.moments[0], positions.moments[1])
        assertEquals("5m", positions.moments.first().tile)
    }
}
