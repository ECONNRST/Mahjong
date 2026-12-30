package dev.riichi.table

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.core.graphics.PathParser
import kotlin.math.sin

/** Hand-cut waves along the rim of the fan. All positions are in the winner's local frame. */
internal class LacquerWave(private val tier: Int) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private fun ramp(t: Float, start: Float, end: Float): Float {
        val u = ((t - start) / (end - start)).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    fun draw(c: Canvas, t: Float) {
        if (t <= .08f || t >= 1f || tier < 1) return
        val retreat = ramp(t, .74f, 1f)
        val opacity = ramp(t, .08f, .186f) * (1f - ramp(t, .81f, 1f))
        val lift = ramp(t, .08f, .34f)
        val beat = (t - .34f) * 15f
        val swell = sin(beat)
        val frame = c.save()
        val size = when (tier) {
            1 -> .92f
            2 -> .965f
            else -> 1f
        }
        c.scale(size, .5f + size * .5f, -238f, 18f)

        // The grain opens vertically before the long gilded edge reaches the far side.
        val back = c.save()
        c.translate(3f * swell, 0f)
        c.scale(.46f + .54f * ramp(t, .10f, .37f), .064f + (.992f + .022f * swell) * lift,
            -275f, 156f)
        // Follow the closing guard back to its pivot. Keep the curled
        // silhouette round rather than squashing it into a ribbon.
        c.rotate(39f * retreat, 0f, 154f)
        c.scale(1f - .77f * retreat, 1f - .77f * retreat, 0f, 154f)
        printCut(c, breaker, opacity)
        if (tier == 1) printCut(c, grain, opacity)
        c.translate(4f * sin(beat + 1f), -5f * swell)
        printCut(c, pearls, opacity * ramp(t, .22f, .33f))
        c.restoreToCount(back)

        // Each curl has its own pivot. Their tails overlap below the lettering.
        if (tier >= 2) {
            val front = c.save()
            val roll = ramp(t, .145f, .385f) * (1f - ramp(t, .74f, .96f))
            c.translate(5f * sin(beat - 1.3f), 0f)
            c.rotate(48f * retreat, 0f, 136f)
            c.scale(1f - .65f * retreat, 1f - .65f * retreat, 0f, 136f)
            c.scale(.68f + .32f * roll, .4f + (.6f + .05f * sin(beat - 1f)) * roll, -230f, 150f)
            printCut(c, curl, opacity * ramp(roll, 0f, .36f))
            c.restoreToCount(front)
        }
        if (tier >= 3) {
            val edge = c.save()
            val roll = ramp(t, .20f, .41f) * (1f - ramp(t, .74f, .93f))
            c.rotate(-29f * retreat, 0f, 151f)
            c.scale(1f - .68f * retreat, 1f - .68f * retreat, 0f, 151f)
            c.scale(.62f + .38f * roll, .34f + (.66f + .07f * sin(beat - 2f)) * roll, 77f, 151f)
            printCut(c, backwash, opacity * ramp(roll, 0f, .4f))
            c.restoreToCount(edge)
        }
        scatter(c, t)
        c.restoreToCount(frame)
    }

    private fun printCut(c: Canvas, layers: Array<Cut>, alpha: Float) {
        if (alpha <= 0f) return
        for (cut in layers) {
            pen.color = cut.ink.color
            pen.shader = cut.ink.shader
            pen.style = if (cut.width == 0f) Paint.Style.FILL else Paint.Style.STROKE
            pen.strokeWidth = cut.width
            pen.alpha = (255f * alpha).toInt()
            c.drawPath(cut.path, pen)
        }
        pen.shader = null
    }

    // Foil leaves the crest in small flights. Gravity pulls each flake down as it turns edge on.
    private fun scatter(c: Canvas, t: Float) {
        pen.style = Paint.Style.FILL
        for (i in flakes.indices) {
            val flake = flakes[i]
            if (flake.level > tier) continue
            val u = (t - flake.start) / .50f
            if (u <= 0f || u >= 1f) continue
            val flip = sin(11f * u + i * 1.73f)
            if (flip > -.02f && flip < .02f) continue
            val size = flake.radius * ramp(u, 0f, .16f) * (1f - ramp(u, .69f, 1f))
            pen.color = if (flip < 0f) 0xffe4a242.toInt() else 0xffffefad.toInt()
            val chip = c.save()
            c.translate(flake.x + u * flake.dx, flake.y - 4f * u * (1f - u) * flake.height + 38f * u * u)
            c.rotate(166f * u + 41f * i)
            c.scale(size, size * flip)
            c.drawPath(foil, pen)
            c.restoreToCount(chip)
        }
    }

    private class Flake(
        val level: Int, val start: Float, val x: Float, val y: Float,
        val dx: Float, val height: Float, val radius: Float
    )
    private class Ink(val color: Int, val shader: Shader? = null)
    private class Cut(val path: Path, val ink: Ink, val width: Float = 0f)

    // Immutable engravings are shared between hands. Animation only changes canvas transforms.
    private companion object {
        fun wash(x: Float, y: Float, x1: Float, y1: Float, vararg stops: Int) =
            Ink(Color.WHITE, LinearGradient(x, y, x1, y1, stops, null, Shader.TileMode.CLAMP))

        fun outline(data: String) = requireNotNull(PathParser.createPathFromPathData(data))

        fun beads(vararg dots: Float) = Path().apply {
            for (i in dots.indices step 3) addCircle(dots[i], dots[i + 1], dots[i + 2], Path.Direction.CW)
        }

        val foil = outline("M-1 -0.62 L0.78 -0.85 L1 0.54 L-0.78 0.83 Z")
        val flakes = arrayOf(
            Flake(1, .27f, -274f, -110f, -40f, 60f, 4.6f),
            Flake(1, .33f, -207f, -158f, 97f, 56f, 6.3f),
            Flake(1, .29f, -311f, -38f, -29f, 47f, 3.1f),
            Flake(1, .39f, -134f, -125f, 53f, 33f, 3.4f),
            Flake(1, .31f, -276f, 64f, -54f, 45f, 3.9f),
            Flake(2, .30f, -230f, -152f, -26f, 57f, 3.5f),
            Flake(2, .37f, -290f, -93f, -57f, 52f, 6.1f),
            Flake(2, .39f, -264f, 49f, -57f, 71f, 3.1f),
            Flake(2, .34f, -315f, 101f, 75f, 14f, 5.3f),
            Flake(2, .44f, -221f, 71f, 52f, 39f, 3.3f),
            Flake(3, .38f, 275f, 58f, 49f, 72f, 5.6f),
            Flake(3, .35f, 281f, 65f, -33f, 50f, 3.1f),
            Flake(3, .46f, 298f, 82f, 45f, 28f, 4.8f),
            Flake(3, .40f, 239f, 86f, 54f, 43f, 3.5f),
            Flake(3, .42f, -233f, -146f, 81f, 41f, 3f),
            Flake(3, .33f, -195f, -149f, 120f, 44f, 4.1f)
        )
        val ocean = wash(-225f, -121f, -166f, 157f,
            0xff388e96.toInt(), 0xff0a5365.toInt(),
            0xff102f4b.toInt(),
            0xff0b2037.toInt())
        val crest = wash(-166f, -144f, -242f, -30f,
            0xfffff8dd.toInt(), 0xfffff6df.toInt(),
            0xffc4e2da.toInt(),
            0xff6bb5ba.toInt())
        val ribbon = wash(-312f, 42f, -142f, 160f,
            0xff368990.toInt(), 0xff1c6980.toInt(),
            0xff104358.toInt(),
            0xff0e2941.toInt())
        val gold = wash(-330f, 6f, 256f, 175f,
            0xffc07f29.toInt(), 0xffffeb9c.toInt(),
            0xffbf7727.toInt(), 0xffffe089.toInt(),
            0xfffffbcc.toInt(), 0xffcb832e.toInt(),
            0xffffdc7e.toInt())
        val pearl = wash(-260f, 62f, -251f, 142f,
            0xfffff7dd.toInt(), 0xffcce4d8.toInt(),
            0xff62a7ab.toInt())
        val salt = wash(222f, 48f, 238f, 168f,
            0xfffff4ce.toInt(), 0xffe7eed6.toInt(),
            0xff69a5a3.toInt())
        val navy = Ink(0xff081f32.toInt())
        val teal = Ink(0xff28808a.toInt())
        val aqua = Ink(0xff6dc4c6.toInt())
        val turquoise = Ink(0xff47a6b0.toInt())
        val ice = Ink(0xffbfe5db.toInt())
        val white = Ink(0xfffff7de.toInt())

        val breaker = run {
            val p0 = outline(
                "M-341 62 C-312 29 -311 -5 -299 -46 C-279 -114 -211 -155 -160 -124" +
                "C-139 -113 -132 -98 -146 -82 C-158 -91 -188 -86 -199 -66 C-233 -2 -178 68 -119 95" +
                "C-28 136 82 167 251 98 C187 139 128 157 36 170 C-74 184 -240 156 -291 104" +
                "C-310 85 -325 68 -341 62 Z")
            val p1 = outline(
                "M-339 62 C-300 60 -272 46 -263 -27 C-260 -50 -256 -59 -243 -76" +
                "C-270 -14 -247 72 -179 107 C-216 76 -236 9 -227 -45 C-226 33 -176 122 -66 150" +
                "C-142 139 -214 108 -257 43 C-242 78 -218 103 -186 122 C-251 97 -293 61 -339 62 Z" +
                "M-203 -65 C-232 6 -186 98 -43 139 C-136 106 -231 36 -203 -65 Z")
            val p2 = outline(
                "M-338 60 C-276 41 -308 -87 -196 -122 C-278 -87 -279 -12 -287 15" +
                "C-278 2 -281 -10 -268 -33 C-280 0 -268 40 -338 60 Z M-285 54 C-233 12 -281 -57 -215 -97" +
                "C-248 -66 -251 -25 -248 16 C-257 -18 -247 -35 -255 -19 C-258 8 -251 36 -285 54 Z")
            val p3 = outline(
                "M-331 53 C-291 19 -304 -46 -266 -81 C-292 -50 -283 29 -331 53 Z M-274 -11" +
                "C-271 -88 -186 -139 -154 -95 C-210 -137 -265 -51 -274 -11 Z M-230 -19" +
                "C-234 28 -194 83 -154 106 C-212 79 -233 19 -230 -19 Z")
            val p4 = outline(
                "M-322 41 C-301 15 -305 -26 -277 -70 C-301 -19 -294 15 -322 41 Z M-260 8" +
                "C-262 -24 -257 -63 -231 -84 C-252 -60 -257 -28 -260 8 Z M-243 -8" +
                "C-247 -61 -220 -91 -187 -98 C-232 -82 -238 -39 -243 -8 Z M-212 -63" +
                "C-226 0 -192 69 -130 100 C-189 73 -236 7 -212 -63 Z")
            val p5 = outline(
                "M-338 61 C-272 36 -313 -80 -210 -115 M-305 57 C-250 24 -308 -58 -196 -109 M-238 18" +
                "C-248 -48 -216 -101 -179 -91 M-218 -48 C-232 42 -149 116 -60 139 M-177 75" +
                "C-118 138 38 162 178 124")
            val p6 = outline(
                "M-324 26 C-302 -12 -316 -70 -270 -105 Q-281 -104 -290 -96" +
                "C-278 -115 -265 -115 -250 -121 Q-261 -125 -272 -118 C-259 -136 -233 -128 -217 -137" +
                "Q-227 -142 -238 -138 C-216 -154 -187 -145 -171 -138 C-150 -131 -143 -141 -130 -126" +
                "C-143 -131 -151 -123 -139 -116 Q-122 -107 -122 -97 C-128 -103 -144 -109 -141 -98" +
                "C-133 -84 -146 -73 -157 -73 C-147 -79 -152 -89 -159 -83 Q-162 -74 -175 -74" +
                "C-165 -79 -167 -86 -177 -84 C-203 -81 -210 -53 -211 -34 C-219 -50 -209 -77 -195 -86" +
                "C-203 -90 -220 -85 -228 -71 C-226 -85 -208 -97 -196 -99 C-205 -106 -235 -96 -249 -74" +
                "C-249 -88 -232 -103 -216 -110 C-242 -110 -264 -80 -270 -55 Q-275 -66 -267 -79" +
                "C-284 -66 -284 -43 -292 -26 Q-296 -29 -293 -43 C-305 -22 -301 3 -324 26 Z")
            val p7 = outline(
                "M-276 -87 C-239 -112 -249 -119 -209 -126 C-231 -127 -263 -110 -276 -87 Z M-223 -118" +
                "C-201 -136 -154 -118 -151 -94 C-169 -119 -202 -122 -223 -118 Z M-197 -106" +
                "C-178 -110 -166 -101 -166 -89 C-171 -98 -181 -106 -197 -106 Z M-318 17" +
                "C-297 -23 -306 -68 -265 -94 C-302 -75 -303 -13 -318 17 Z")
            val p8 = outline(
                "M-317 8 C-298 -42 -303 -78 -270 -105 M-270 -119 Q-242 -133 -217 -137 M-230 -141" +
                "C-211 -152 -187 -144 -171 -138 C-150 -131 -143 -141 -130 -126 M-222 -117" +
                "C-191 -135 -139 -109 -152 -84 M-211 -35 C-210 -72 -187 -94 -166 -82")
            val p9 = outline(
                "M-308 -37 Q-302 -93 -244 -111 C-281 -95 -294 -76 -308 -37 Z M-245 -123" +
                "C-236 -132 -204 -135 -189 -135 C-209 -133 -230 -128 -245 -123 Z M-182 -132" +
                "C-161 -132 -153 -124 -149 -113 C-157 -122 -167 -127 -182 -132 Z")
            val p10 = outline(
                "M-294 -77 C-275 -120 -237 -97 -227 -137 Q-236 -115 -268 -107 Q-286 -98 -294 -77 Z" +
                "M-269 -20 Q-280 10 -272 21 Q-256 63 -294 74 Q-269 59 -278 28 Q-281 8 -269 -20 Z" +
                "M-234 -51 Q-235 0 -218 34 Q-239 10 -234 -51 Z")
            val p11 = outline(
                "M-337 40 Q-312 7 -315 -23 Q-316 -62 -279 -89 M-307 -12 Q-310 -83 -250 -113 M-271 -107" +
                "Q-244 -147 -143 -157 M-232 -145 C-201 -158 -140 -133 -118 -139 M-320 80" +
                "Q-299 82 -292 119 Q-281 154 -185 168 M-311 72 Q-270 131 -220 145 M-203 -3" +
                "Q-196 45 -143 79")
            val p12 = outline(
                "M-239 -147 Q-202 -174 -158 -150 Q-201 -165 -239 -147 Z M-158 -145 Q-117 -151 -117 -116" +
                "Q-125 -140 -158 -145 Z M-310 -62 Q-306 -110 -271 -124 Q-299 -103 -310 -62 Z M-114 -128" +
                "Q-100 -123 -106 -112 Q-111 -109 -111 -115 Q-109 -124 -114 -128 Z M-283 -128" +
                "Q-272 -145 -249 -138 Q-270 -137 -283 -128 Z M-324 -28 Q-323 -55 -314 -57" +
                "Q-309 -58 -314 -52 Z")
            arrayOf(
                Cut(p0, ocean),
                Cut(p0, gold, 2.6f),
                Cut(p1, navy),
                Cut(p2, teal),
                Cut(p3, turquoise),
                Cut(p4, aqua),
                Cut(p5, gold, 1.65f),
                Cut(p6, crest),
                Cut(p6, navy, 1.35f),
                Cut(p7, teal),
                Cut(p8, gold, 1.65f),
                Cut(p9, white),
                Cut(p10, ice),
                Cut(p11, gold, 1.1f),
                Cut(p12, white))
        }

        val pearls = run {
            val p0 = beads(
                -287f, -114f, 2.3f, -315f, -77f, 1.9f, -302f, -107f, 3.8f, -298f, -115f, 1.7f,
                -206f, -166f, 2f, -163f, -153f, 1.6f, -122f, -133f, 2.5f, -118f, -103f, 2.8f,
                -143f, -76f, 1.1f, -196f, -59f, 2.9f, -198f, -48f, 1.3f, -283f, -43f, 2.5f,
                -287f, -32f, 1.4f, -296f, -12f, 1.5f, -245f, -56f, 2.6f, -280f, 14f, 2.2f,
                -278f, 20f, 1.2f, -292f, 32f, 1.7f, -322f, -8f, 2.1f, -314f, -18f, 1.1f,
                -219f, -75f, 1.5f)
            val p1 = beads(
                -307f, -101f, 1.6f, -298f, -95f, 2.3f, -165f, -164f, 2.4f, -160f, -158f, 1.2f,
                -232f, -153f, 2.6f, -129f, -113f, 1.7f, -98f, -118f, 1.3f, -272f, -40f, 1.7f,
                -183f, -61f, 2.4f, -180f, -56f, 1.2f, -188f, 28f, 2f, -261f, 18f, 2.3f, -306f, 21f, 1.7f,
                -223f, 1f, 1.8f, -208f, 31f, 3f, -203f, 39f, 1.5f, -304f, 51f, 3.5f, -298f, 47f, 1.8f)
            arrayOf(
                Cut(p0, white),
                Cut(p1, gold))
        }

        val grain = run {
            val p0 = outline(
                "M-319 68 C-246 72 -190 163 -53 157 C-205 174 -251 84 -319 68 Z M-245 65" +
                "Q-207 102 -153 132 Q-207 115 -245 65 Z")
            val p1 = outline(
                "M-280 91 Q-218 129 -167 145 Q-220 136 -280 91 Z M-233 95 Q-216 114 -171 127" +
                "Q-210 112 -233 95 Z M-190 131 Q-114 175 25 165 Q-125 168 -190 131 Z")
            val p2 = outline(
                "M-315 71 C-237 97 -223 165 -38 166 M-258 65 Q-156 153 -20 158 M-275 82" +
                "Q-180 147 -110 151 M-217 139 Q-134 170 -15 170")
            arrayOf(
                Cut(p0, teal),
                Cut(p1, aqua),
                Cut(p2, gold, 1.35f))
        }

        val curl = run {
            val p0 = outline(
                "M-347 99 C-288 92 -277 35 -238 36 C-201 36 -181 64 -192 89 C-200 107 -225 100 -219 88" +
                "C-219 101 -202 95 -205 86 C-214 58 -248 84 -231 103 C-209 132 -142 115 -75 140" +
                "C-30 157 64 172 132 153 C66 177 -52 176 -121 169 C-209 164 -250 113 -305 100" +
                "Q-324 97 -347 99 Z")
            val p1 = outline(
                "M-334 99 C-269 89 -286 64 -232 52 C-271 74 -254 99 -279 98 C-230 109 -251 128 -180 142" +
                "C-242 132 -262 92 -334 99 Z M-221 110 C-183 132 -139 116 -59 149" +
                "C-125 129 -188 136 -221 110 Z M-210 95 Q-195 95 -206 79 Q-227 64 -243 87" +
                "C-238 50 -188 66 -202 90 Q-204 95 -210 95 Z")
            val p2 = outline(
                "M-319 97 C-282 86 -288 65 -234 51 C-278 71 -271 80 -277 86 Q-292 98 -319 97 Z M-234 59" +
                "C-269 79 -253 110 -208 128 C-226 117 -256 85 -234 59 Z M-213 130" +
                "C-171 143 -127 132 -44 162 C-116 145 -180 147 -213 130 Z")
            val p3 = outline(
                "M-302 79 Q-274 63 -271 43 Q-271 55 -268 55 C-260 50 -265 46 -243 33 Q-249 33 -256 36" +
                "Q-244 23 -224 31 Q-222 26 -234 23 C-208 21 -209 38 -189 41 Q-193 44 -199 44" +
                "Q-184 56 -179 69 Q-195 58 -188 77 C-184 92 -198 109 -212 104 Q-203 102 -205 98" +
                "C-229 103 -225 78 -213 85 Q-220 86 -218 91 C-211 100 -200 88 -207 78 Q-212 71 -220 71" +
                "Q-215 69 -209 71 C-223 53 -245 63 -252 78 Q-253 63 -243 57 Q-255 58 -273 78" +
                "Q-270 70 -267 66 Q-282 77 -302 79 Z")
            val p4 = outline(
                "M-259 56 Q-210 14 -194 74 Q-218 27 -259 56 Z M-228 37 Q-206 37 -198 53 Q-209 40 -228 37" +
                "Z M-192 77 Q-193 94 -201 97 Q-189 95 -192 77 Z")
            val p5 = outline(
                "M-306 98 C-255 67 -311 97 -252 62 M-242 58 C-203 34 -177 101 -212 100 Q-223 98 -220 88" +
                "M-231 66 C-299 139 -133 129 -66 158 M-151 161 C-79 176 60 180 157 144 M-240 101" +
                "C-212 136 -152 120 -101 139")
            val p6 = outline(
                "M-273 102 Q-206 149 -124 154 C-202 152 -246 132 -273 102 Z M-254 94 Q-266 79 -244 69" +
                "Q-253 79 -254 94 Z")
            val p7 = beads(
                -294f, 56f, 2.2f, -307f, 66f, 3.5f, -277f, 48f, 2.6f, -249f, 23f, 3.3f, -214f, 22f, 2.2f,
                -170f, 79f, 3.5f, -176f, 88f, 1.6f, -223f, 55f, 1.5f, -286f, 48f, 1.3f, -227f, 110f, 1.8f)
            val p8 = beads(
                -191f, 32f, 2.7f, -296f, 74f, 1.7f, -316f, 76f, 1.3f, -190f, 98f, 3.2f, -194f, 102f, 1.4f,
                -171f, 67f, 1.4f, -152f, 143f, 1.5f, -293f, 110f, 3f)
            arrayOf(
                Cut(p0, ribbon),
                Cut(p0, gold, 2.2f),
                Cut(p1, navy),
                Cut(p2, turquoise),
                Cut(p3, pearl),
                Cut(p3, navy, 1.15f),
                Cut(p4, teal),
                Cut(p5, gold, 1.4f),
                Cut(p6, ice),
                Cut(p7, white),
                Cut(p8, gold))
        }

        val backwash = run {
            val p0 = outline(
                "M51 166 C138 155 193 149 223 82 C242 42 286 48 297 70 Q304 89 286 97" +
                "C291 79 270 79 266 98 C259 128 187 158 108 165 Q80 167 51 166 Z")
            val p1 = outline(
                "M89 166 C213 152 236 83 258 73 C228 111 218 155 89 166 Z")
            val p2 = outline(
                "M174 142 C215 120 218 85 238 72 C219 98 222 120 174 142 Z M222 128" +
                "C258 91 241 80 278 74 C245 88 262 110 222 128 Z")
            val p3 = outline(
                "M202 118 C224 89 222 68 246 53 Q238 53 230 61 C241 42 255 56 268 44 Q257 43 254 43" +
                "C278 33 313 51 320 66 Q300 57 303 66 Q311 86 290 103 C 294 92 287 90 278 95" +
                "C282 89 283 81 274 85 Q264 88 259 105 C256 98 261 77 275 73 Q262 66 244 91" +
                "Q244 82 248 78 Q235 86 229 98 Q232 83 238 77 Q227 87 202 118 Z")
            val p4 = outline(
                "M236 74 C253 44 298 51 295 80 C280 45 241 72 236 74 Z")
            val p5 = outline(
                "M111 161 C214 154 219 92 248 69 M168 153 C286 117 237 79 274 78 M259 52" +
                "C292 46 304 68 294 86 M144 163 Q237 158 275 117")
            val p6 = beads(
                232f, 52f, 2.5f, 282f, 36f, 2.8f, 318f, 81f, 3.1f, 316f, 89f, 1.4f, 329f, 67f, 1.9f,
                256f, 39f, 1.8f, 247f, 99f, 1.5f, 266f, 77f, 1.2f)
            val p7 = beads(
                227f, 72f, 2.2f, 285f, 113f, 2.3f, 319f, 47f, 2f, 307f, 96f, 1.5f, 218f, 131f, 1.9f,
                301f, 101f, 2.7f)
            arrayOf(
                Cut(p0, ribbon),
                Cut(p0, gold, 2.1f),
                Cut(p1, teal),
                Cut(p2, aqua),
                Cut(p3, salt),
                Cut(p3, navy, 1.15f),
                Cut(p4, teal),
                Cut(p5, gold, 1.55f),
                Cut(p6, white),
                Cut(p7, gold))
        }
    }
}
