package dev.riichi.table

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class VoiceCastTest {
    @Test fun presetsUseFixedPositionsIncludingTheReader() {
        fun check(cast: VoiceCast, label: String, roles: List<Int>, men: List<Int>) {
            assertEquals(label, cast.label)
            assertEquals(roles, (0..4).map { cast[it] })
            assertEquals(men, (0..4).filter { cast.male(it) })
        }
        assertEquals(VoiceCast.Women, PlayState().voiceCast)
        check(VoiceCast.Women, "女声", listOf(0, 1, 2, 3, 0), emptyList())
        check(VoiceCast.Men, "男声", listOf(4, 5, 6, 7, 1), listOf(0, 1, 2, 3, 4))
        check(VoiceCast.Mixed, "混合", listOf(0, 5, 2, 7, 0), listOf(1, 3))
    }

    @Test fun consecutiveEditsKeepEarlierChoicesAndAllowRepeatedRoles() {
        val original = PlayState(id = 12, step = 7, board = JSONObject(), sound = false,
            tableVolume = 16, voiceVolume = 35)
        val cast = original.voiceCast.withRole(1, 7).withRole(0, 7).withRole(4, 1)
            .withRole(3, 7).withRole(2, 7)
        assertEquals(VoiceCast(7, 7, 7, 7, 1), cast)
        assertEquals("自选", cast.label)
        val changed = original.copy(voiceCast = cast)
        assertSame(original.board, changed.board)
        assertEquals(original, changed.copy(voiceCast = VoiceCast.Women))
        assertEquals("混合", VoiceCast.Women.withRole(3, 7).withRole(1, 5).label)
        assertEquals("自选", VoiceCast.Men.withRole(4, 0).label)
    }

    @Test fun badSeatOrRoleLeavesEverySelectionAlone() {
        val cast = VoiceCast.Mixed
        for (seat in 0..4) {
            assertEquals(cast, cast.withRole(seat, -1))
            assertEquals(cast, cast.withRole(seat, 8))
        }
        assertEquals(cast, cast.withRole(-1, 1))
        assertEquals(cast, cast.withRole(5, 1))
        for (role in 2..7) assertEquals(cast, cast.withRole(4, role))
    }

    @Test fun allFiveDigitsRoundTripIncludingLeadingZeroes() {
        assertEquals("01230", VoiceCast.Women.encode())
        assertEquals("45671", VoiceCast.Men.encode())
        assertEquals("05270", VoiceCast.Mixed.encode())
        for (a in 0..7) for (b in 0..7) for (c in 0..7) for (d in 0..7) for (reader in 0..1) {
            val cast = VoiceCast(a, b, c, d, reader)
            assertEquals(cast, VoiceCast.decode(cast.encode()))
        }
    }

    @Test fun unknownPreferencesFallBackAsAWhole() {
        for (bad in listOf(null, 45671, true, "", "Men", "4567", "456710", "85671", "48671",
            "45871", "45681", "45672", "4567a", "4567１", "4 671")) {
            assertEquals(VoiceCast.Women, VoiceCast.decode(bad))
        }
    }
}
