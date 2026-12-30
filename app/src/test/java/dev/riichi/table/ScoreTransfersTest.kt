package dev.riichi.table

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ScoreTransfersTest {
    private fun verify(json: String, vararg expected: ScoreTransfer) {
        assertEquals(expected.toList(), scoreTransfers(JSONObject(json)))
    }

    @Test fun tsumoPaysActualSharesAndReturnsSticksOnlyOnce() {
        verify(
            """{"wins":[{"actor":2,"target":2,"deltas":[-4200,-2200,11600,-2200],"deposits":3000}],
                "depositsBefore":1000,"riichiPaid":[1000,0,1000,0],"deltas":[-5200,-2200,10600,-2200]}""",
            ScoreTransfer(0, 2, 4200), ScoreTransfer(1, 2, 2200),
            ScoreTransfer(3, 2, 2200), ScoreTransfer(4, 2, 3000, true)
        )
    }

    @Test fun doubleRonPreservesEventOrderHonbaAndSinglePotAward() {
        verify(
            """{"wins":[
                {"actor":3,"target":2,"deltas":[0,0,-8300,10300],"deposits":2000},
                {"actor":0,"target":2,"deltas":[3900,0,-3900,0],"deposits":0}]}""",
            ScoreTransfer(2, 3, 8300), ScoreTransfer(4, 3, 2000, true), ScoreTransfer(2, 0, 3900)
        )
    }

    @Test fun ronWithLiabilityFollowsBothPayers() {
        verify(
            """{"wins":[{"actor":1,"target":3,"deltas":[0,32300,-16300,-16000],"deposits":0}]}""",
            ScoreTransfer(2, 1, 16300), ScoreTransfer(3, 1, 16000)
        )
    }

    @Test fun drawSeparatesNotenPaymentAndEndOfMatchAward() {
        verify(
            """{"wins":[],"drawDeltas":[1000,-3000,1000,1000],"finalDeposits":[0,2000,0,0]}""",
            ScoreTransfer(1, 0, 1000), ScoreTransfer(1, 2, 1000),
            ScoreTransfer(1, 3, 1000), ScoreTransfer(4, 1, 2000, true)
        )
        verify(
            """{"wins":[],"reason":"流局满贯","drawDeltas":[-4000,-2000,-2000,8000]}""",
            ScoreTransfer(0, 3, 4000), ScoreTransfer(1, 3, 2000), ScoreTransfer(2, 3, 2000)
        )
    }

    @Test fun twoTenpaiCollectsBeforePayingAndKeepsFinalSticksSeparate() {
        verify(
            """{"wins":[],"reason":"荒牌流局","drawDeltas":[1500,-1500,1500,-1500],
                "riichiPaid":[1000,0,0,0],"deltas":[500,-500,1500,-1500],"finalDeposits":[0,1000,0,0]}""",
            ScoreTransfer(1, 5, 1500), ScoreTransfer(3, 5, 1500),
            ScoreTransfer(5, 0, 1500), ScoreTransfer(5, 2, 1500),
            ScoreTransfer(4, 1, 1000, true)
        )
        verify(
            """{"wins":[],"reason":"荒牌流局","drawDeltas":[-1500,-1500,1500,1500]}""",
            ScoreTransfer(0, 5, 1500), ScoreTransfer(1, 5, 1500),
            ScoreTransfer(5, 2, 1500), ScoreTransfer(5, 3, 1500)
        )
    }

    @Test fun tenpaiPoolRequiresAnExplicitExhaustiveDrawAndExactShares() {
        verify("""{"wins":[],"reason":"流局满贯","drawDeltas":[1500,-1500,1500,-1500]}""")
        verify("""{"wins":[],"reason":"四风连打","drawDeltas":[1500,-1500,1500,-1500]}""")
        verify("""{"wins":[],"reason":"荒牌流局","drawDeltas":[1500,-1000,1500,-2000]}""")
        verify("""{"wins":[],"reason":"荒牌流局","drawDeltas":[1000,-1500,2000,-1500]}""")
        verify("""{"wins":[],"reason":"荒牌流局","deltas":[1500,-1500,1500,-1500]}""")
    }

    @Test fun ambiguousOrCarriedPaymentsDoNotCreateFictitiousRoutes() {
        verify(
            """{"wins":[],"drawDeltas":[1500,-1500,1500,-1500],"finalDeposits":[1000,0,0,0]}""",
            ScoreTransfer(4, 0, 1000, true)
        )
        verify("""{"wins":[],"reason":"流局满贯","drawDeltas":[4000,2000,2000,-8000]}""")
        verify("""{"wins":[],"riichiPaid":[1000,0,0,0],"drawDeltas":[0,0,0,0],"deltas":[-1000,0,0,0]}""")
    }

    @Test fun missingOrInconsistentDetailsDoNotFallBackToHandTotals() {
        verify("""{"wins":[{"actor":1,"target":2}],"deltas":[0,8000,-8000,0]}""")
        verify("""{"wins":[{"actor":1,"deltas":[0,8000,-8000,0],"deposits":1000}]}""")
        verify("""{"wins":[{"actor":5,"deltas":[0,8000,-8000,0],"deposits":0}]}""")
        verify("""{"drawDeltas":[1000,-1000,0],"finalDeposits":[1000,1000,0,0]}""")
        verify("""{"drawDeltas":[3000,-1000,-1000,0]}""")
    }
}
