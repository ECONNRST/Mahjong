package dev.riichi.table

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.roundToInt

private const val CREAM = 0xfffff1d2.toInt()
private const val GOLD = 0xffffd684.toInt()
private const val IVORY = 0xffebdec7.toInt()
private const val COPPER = 0xffcda462.toInt()
private const val CORAL = 0xffffa181.toInt()
// One projection for all four seats, including the crest above the outer guard.
private const val FAN_WIDTH = 1.035f
private const val FAN_HEIGHT = .829f
private const val FAN_RADIUS = 356f
private const val FAN_MARGIN = 24f

private class Reveal(val win: WinFacts, val caption: String, val delay: Float, atlas: Bitmap?) {
    val tile = if (atlas != null && win.tile != null) WinningTile(atlas, win.tile) else null
    val first = if (win.selfDraw) "自" else "荣"
    val last = if (win.selfDraw) "摸" else "和"
    val fan = if (win.tier > 0) GoldenFan(win.tier) else null
    val wave = if (win.tier > 0) LacquerWave(win.tier) else null
    val length = WinTiming.flourish(win.tier)
    val gilded = win.title.isNotBlank()
}

/**
 * Stage coordinates follow seat order, not rank or wind. The side seats get a
 * vertical setting, the end seats a horizontal one. Only the outer thirds
 * carry lettering. Both shapes share the same tile, lettering and timing.
 */
internal class WinArt(
    private val scores: List<SeatScore>, facts: List<WinFacts>, captions: Map<Int, String>, private val timing: WinTiming,
    atlas: Bitmap?, private val ink: Typeface, private val seal: Typeface, private val digits: Typeface,
    private val grade: Typeface,
    private val sideInset: Float
) {
    private val reveals = arrayOfNulls<Reveal>(4).also { slots ->
        facts.forEachIndexed { i, f ->
            slots[f.seat] = Reveal(f, captions.getValue(f.seat), i * WinTiming.STAGGER, atlas)
        }
    }
    private val totals = Array(4) { i -> scores[i].reels.map { it.text.reversed() } }
    private val multiple = facts.size > 1
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val bounds = Rect()
    private val dusk = RadialGradient(0f, 0f, 1f, intArrayOf(
        0x80011918.toInt(), 0x9f031713.toInt(), 0xe7020c0c.toInt()),
        floatArrayOf(0f, .51f, 1f), Shader.TileMode.CLAMP)
    private val edge = LinearGradient(0f, 0f, 0f, 1f, intArrayOf(
        0x8b050d0b.toInt(), 0x00031210, 0x00031210, 0xc3040f0f.toInt()),
        floatArrayOf(0f, .30f, .63f, 1f), Shader.TileMode.CLAMP)
    private val vignette = RadialGradient(0f, 0f, 1f, intArrayOf(
        0xeb011613.toInt(), 0xc3051714.toInt(), 0x00051a17),
        floatArrayOf(0f, .44f, 1f), Shader.TileMode.CLAMP)
    private val glow = RadialGradient(0f, 0f, 1f, 0x63d69d44, 0x00d69d44, Shader.TileMode.CLAMP)
    private val liftShade = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    private val rackLight = RadialGradient(0f, 0f, 1f, intArrayOf(
        0xf8ffffff.toInt(), 0xf2ffffff.toInt(), 0x00ffffff),
        floatArrayOf(0f, .72f, 1f), Shader.TileMode.CLAMP)
    private val fineLine = LinearGradient(-93f, 0f, 93f, 0f,
        intArrayOf(0x00ddaf69, 0xffddaf69.toInt(), 0x00ddaf69), null, Shader.TileMode.CLAMP)

    private fun Canvas.pool(x: Float, y: Float, w: Float, h: Float, color: Shader, k: Float) {
        if (k <= 0f) return
        val mark = save()
        translate(x, y)
        scale(w, h)
        p.shader = color
        p.alpha = (255 * k).roundToInt().coerceIn(0, 255)
        drawRect(-1f, -1f, 1f, 1f, p)
        p.shader = null
        restoreToCount(mark)
    }

    private fun heroScale(hero: Reveal, side: Boolean): Float = when {
        !side -> if (multiple) .70f else .82f
        multiple -> .69f
        hero.gilded -> .78f
        else -> .88f
    }

    private fun anchorX(seat: Int, w: Float, scale: Float): Float {
        if (seat % 2 == 0) return .5f * w
        val hero = reveals[seat]
        // On squarer tablets bring the whole composition inboard. Stretching
        // the individual ribs here changes the silhouette of the open fan.
        val heroInset = sideInset + .158f
        val inset = when {
            hero == null -> (sideInset + .04f) * w
            !hero.gilded -> heroInset * w
            else -> maxOf(heroInset * w, (FAN_RADIUS * FAN_WIDTH + FAN_MARGIN) *
                scale * heroScale(hero, true))
        }
        return if (seat == 1) w - inset else inset
    }

    private fun anchorY(seat: Int): Float = when (seat) {
        0 -> if (reveals[seat] != null) .588f else .767f
        2 -> if (reveals[seat] != null) .264f else .134f
        else -> if (reveals[seat] != null) .416f else .483f
    }

    fun light(c: Canvas, w: Float, h: Float, ms: Float) {
        if (ms <= 0 || w <= 0 || h <= 0) return
        val k = ms.winEase(90f, 425f)
        c.pool(.43f*w, .43f*h, w*.87f, h*.81f, dusk, k)
        c.pool(0f, 0f, w, h, edge, k)
        val dim = ms.winEase(180f, 530f)
        val scale = minOf(w / 1392f, h / 960f)
        for (seat in 0..3) {
            val hero = reveals[seat]
            val x = anchorX(seat, w, scale)
            val y = h * anchorY(seat)
            if (hero == null) {
                c.pool(x, y, .194f*w, .26f*h, vignette, dim * .93f)
            } else {
                val side = seat % 2 == 1
                c.pool(x, if (side) .5f*h else y,
                    w * (if (side) .249f else .35f), h * (if (side) .48f else .265f), vignette, dim)
                val towardTile = if (seat == 1) .061f else if (side) -.061f else -.147f
                val warmth = ms.winEase(145f, 390f) * (1f - .33f * ms.winEase(570f, 210f))
                c.pool(x + w*towardTile, y, w*.121f, h*.253f, glow, warmth)
            }
        }
        // Illuminate the actual revealed 3D rack through the dusk layer.
        // The perspective envelopes are bounded by the scene geometry tests.
        // Losing seats, including all draws, keep their original shading.
        p.xfermode = liftShade
        for (seat in reveals.indices) {
            val hero = reveals[seat] ?: continue
            val beam = ms.winEase(hero.delay + 130f, 385f)
            when (seat) {
                0 -> c.pool(.5f*w, .825f*h, .538f*w, .129f*h, rackLight, beam)
                2 -> c.pool(.5f*w, .065f*h, .327f*w, .093f*h, rackLight, beam)
                else -> c.pool((if (seat == 1) 1f - sideInset else sideInset)*w,
                    .414f*h, .125f*w, .459f*h, rackLight, beam)
            }
        }
        p.xfermode = null
    }

    fun draw(c: Canvas, w: Float, h: Float, ms: Float) {
        if (w <= 0 || h <= 0) return
        val scale = minOf(w / 1392f, h / 960f)
        val time = ms - timing.extra
        val roll = time.winEase(1840f, 560f)
        for (seat in 0..3) {
            val save = c.save()
            c.translate(anchorX(seat, w, scale), h * anchorY(seat))
            val hero = reveals[seat]
            if (hero == null) {
                c.scale(scale, scale)
                c.secondary(scores[seat], time, roll)
            } else {
                val side = seat % 2 == 1
                val unit = scale * heroScale(hero, side)
                c.scale(unit, unit)
                c.headline(scores[seat], hero, ms, roll, side)
            }
            c.restoreToCount(save)
        }
    }

    private fun Canvas.headline(s: SeatScore, hero: Reveal, ms: Float, roll: Float, side: Boolean) {
        val t = ms - hero.delay
        if (t < 190f) return
        val rise = ((t - 190f) / 500f).coerceIn(0f, 1f)
        val time = ms - timing.extra
        val score = time.winEase(1110f, 315f)
        val right = s.seat == 1
        val mirror = if (right) -1f else 1f
        // The tile stays planted after contact. The lettering hands the
        // motion to the tally without dragging the tile across the table.
        val origin = if (side) 0f else -172f
        val save = save()
        translate(origin, 0f)
        if (hero.fan != null) {
            val phase = (t - 480f) / hero.length
            if (phase > 0f && phase < 1f) {
                val mark = save()
                // The fan opens away from the centre. The letters are never mirrored.
                scale(FAN_WIDTH * mirror, FAN_HEIGHT)
                hero.fan.draw(this, phase, FAN_HEIGHT / FAN_WIDTH)
                hero.wave?.draw(this, phase)
                restoreToCount(mark)
            }
        }
        if (hero.tile != null) {
            val mark = save()
            translate(-96f * mirror, 0f)
            hero.tile.draw(this, s.seat, rise, hero.win.tier)
            restoreToCount(mark)
        }
        val callX = if (hero.tile == null) 0f else 72f * mirror
        val delay = if (hero.gilded) 106f else 0f
        imprint(hero.first, callX - 9f, -82f, 158f, -8f, t - delay - 692f, false)
        imprint(hero.last, callX + 8f, 67f, 171f, -5f, t - delay - 788f, true)
        val impression = (t - delay - 1004f) / 115f
        if (impression > 0f) stamp(s.wind, callX + 110f * mirror, 104f, impression.coerceAtMost(1f))
        restoreToCount(save)
        if (hero.gilded) {
            // Give the pivot its own silhouette. The grade starts beside
            // the fan or below its tip, then the rules open onto the score.
            val k = t.winEase(977f, 181f)
            if (k > 0f) {
                val settle = time.winEase(720f, 430f)
                val x = if (side) 0f else 295f - 119f * settle
                val y = if (side) 279f - 102f * settle else -28f - 58f * settle
                val size = 86f * (1.13f - .13f*k)
                grade(hero.win.title, x, y, size + (53f - size) * settle, k, settle, side)
                val subtitle = k * (1f - settle)
                if (subtitle > 0f && hero.win.detail != hero.win.title)
                    text(hero.win.detail, x, y + 70f, 29f, 254f, CREAM, Typeface.SERIF, subtitle)
            }
        }
        if (score <= 0f) return
        val mark = save()
        translate(if (side) 0f else 176f, (if (side) 183f else -75f) + 13f * (1f - score))
        if (!hero.gilded) title(hero.caption, 0f, 0f, 27f, score)
        val gain = if (s.direction >= 0) GOLD else CORAL
        text(s.change, 0f, 66f, 102f, 343f, gain, digits, score)
        val total = total(s, roll)
        val rung = if (hero.gilded) hero.caption else ""
        text(s.name, -110f, 134f, 25f, 89f, IVORY, Typeface.DEFAULT_BOLD, score)
        line(-56f, 123f, -56f, 145f, COPPER, .66f*score)
        text(total, 10f, 133f, 35f, 118f, CREAM, digits, score)
        placement(s, 119f, 133f, roll, score)
        if (rung.isNotEmpty() && rung != hero.win.title)
            text(rung, 0f, 177f, 25f, if (side) 318f else 252f, IVORY, Typeface.SERIF, score)
        restoreToCount(mark)
    }

    private fun Canvas.secondary(s: SeatScore, time: Float, roll: Float) {
        val k = time.winEase(1450f + 84f * s.seat, 290f)
        if (k <= 0f) return
        val dx = when (s.seat) { 1 -> 19f; 3 -> -19f; else -> 0f }
        val dy = when (s.seat) { 0 -> 20f; 2 -> -17f; else -> 0f }
        translate(dx * (1f - k), dy * (1f - k))
        val label = if (s.discarded) "放铳" else if (s.dealer) "庄" else ""
        val shift = if (s.discarded) -32f else if (s.dealer) -19f else 0f
        text(s.wind, shift - 41f, -60f, 36f, 45f, 0xffefcd8f.toInt(), ink, k)
        text(s.position, shift + 14f, -60f, 25f, 65f, IVORY, Typeface.DEFAULT_BOLD, k)
        if (label.isNotEmpty()) {
            val x = 65f + (if (s.discarded) 5f else 0f)
            val r = if (s.discarded) 31f else 17f
            fill(0xff9c3821.toInt(), k)
            drawRoundRect(x - r, -75f, x + r, -44f, 3f, 3f, p)
            text(label, x, -60f, 21f, 2f*r - 5f, CREAM, if (s.discarded) Typeface.DEFAULT_BOLD else seal, k)
        }
        val deltaTint = when {
            s.direction > 0 -> GOLD
            s.direction < 0 -> if (s.self) 0xffff9b77.toInt() else 0xfff1a282.toInt()
            else -> IVORY
        }
        text(s.change, 0f, 1f, 68f, 283f, deltaTint, digits, k)
        fill(COPPER, k)
        p.strokeWidth = 1.4f
        p.shader = fineLine
        drawLine(-93f * k, 44f, 93f * k, 44f, p)
        p.shader = null
        text(total(s, roll), -43f, 72f, 34f, 126f, IVORY, digits, k)
        placement(s, 68f, 72f, roll, k)
    }

    // Change the ordinal on the last beat of the points reel. Do not
    // re-rank partially interpolated scores or move the players' seats.
    private fun Canvas.placement(s: SeatScore, x: Float, y: Float, roll: Float, k: Float) {
        val t = if (s.fromPlace == s.toPlace) 1f else roll.winEase(.68f, .32f)
        val up = s.toPlace < s.fromPlace
        val dy = if (up) -14f else 14f
        if (t < 1f)
            text(s.openingRank, x, y + t * dy, 23f, 73f, IVORY, Typeface.DEFAULT_BOLD, k * (1f - t))
        val color = if (s.toPlace == 1 || up) GOLD else 0xffd1c4a9.toInt()
        text(s.rank, x, y - (1f - t) * dy, 23f, 73f, color, Typeface.DEFAULT_BOLD, k * t)
    }

    private fun total(s: SeatScore, roll: Float) =
        totals[s.seat][(roll * s.steps).roundToInt().coerceIn(0, s.steps)]

    private fun Canvas.imprint(word: String, x: Float, y: Float, size: Float, angle: Float,
                               elapsed: Float, second: Boolean) {
        if (elapsed <= 0f) return
        val mark = save()
        val rest = 1f - (elapsed / 190f).coerceIn(0f, 1f)
        val flight = rest * rest * rest
        val opacity = elapsed.winEase(0f, 74f)
        translate(x + (if (second) 11f else -6f)*flight, y - 22f*flight)
        rotate(angle + 4f * flight)
        scale(1f + .20f * flight, 1f + .20f * flight)
        text(word, 0f, 0f, size, 170f, CREAM, ink, opacity, strong = true)
        restoreToCount(mark)
    }

    private fun Canvas.stamp(wind: String, x: Float, y: Float, k: Float) {
        val mark = save()
        val a = k.winEase(0f, .55f)
        translate(x, y)
        rotate(4f)
        val scale = 1f + .35f * (1f - k).let { it * it }
        scale(scale, scale)
        fill(0xff50190e.toInt(), a)
        drawRoundRect(-19f, -34f, 21f, 37f, 4f, 4f, p)
        fill(0xffb23d25.toInt(), a)
        drawRoundRect(-20f, -35f, 20f, 35f, 4f, 4f, p)
        fill(0xffffdc9e.toInt(), a * .86f)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.55f
        drawRoundRect(-16f, -31f, 16f, 31f, 2f, 2f, p)
        text(wind, 0f, -13f, 25f, 26f, CREAM, seal, a)
        text("家", 0f, 13f, 25f, 26f, CREAM, seal, a)
        restoreToCount(mark)
    }

    private fun Canvas.grade(word: String, x: Float, y: Float, size: Float, k: Float,
                             settle: Float, side: Boolean) {
        val width = if (side) 255f else 221f
        val half = minOf(width, size * word.length) * .5f + 13f
        val extension = (173f - half) * settle
        if (extension > 1f) {
            for (direction in -1..1 step 2) {
                val a = x + direction * half
                val b = a + direction * extension
                line(a, y, b, y, COPPER, .9f * settle)
                val mark = save()
                translate(b, y)
                rotate(45f)
                fill(CREAM, settle)
                drawRect(-3f, -3f, 3f, 3f, p)
                restoreToCount(mark)
            }
        }
        text(word, x, y + 2f, size, width, 0xff8c4e16.toInt(), grade, k, strong = true)
        text(word, x, y, size, width, GOLD, grade, k, shade = false)
    }

    private fun Canvas.title(word: String, x: Float, y: Float, size: Float, k: Float) {
        if (word.isBlank()) return
        p.typeface = Typeface.SERIF
        p.textSize = size
        val span = minOf(128f, p.measureText(word) * .50f + 17f)
        val edge = span + (172f - span) * k
        for (side in -1..1 step 2) {
            line(x + side*span, y, x + side*edge, y, COPPER, .9f*k)
            val mark = save()
            translate(x + side*span, y)
            rotate(45f)
            fill(GOLD, k)
            drawRect(-3.3f, -3.3f, 3.3f, 3.3f, p)
            restoreToCount(mark)
        }
        text(word, x, y, size, 2f*span - 20f, if (size > 30f) GOLD else 0xffedd6aa.toInt(),
            if (size > 30f) Typeface.DEFAULT_BOLD else Typeface.SERIF, k, strong = true)
    }

    private fun Canvas.line(x: Float, y: Float, endX: Float, endY: Float, color: Int, alpha: Float) {
        fill(color, alpha)
        p.strokeWidth = 1.6f
        drawLine(x, y, endX, endY, p)
    }

    private fun fill(color: Int, alpha: Float) {
        p.style = Paint.Style.FILL
        p.color = color
        p.alpha = (alpha * 255f).roundToInt().coerceIn(0, 255)
    }

    private fun Canvas.text(word: String, x: Float, y: Float, size: Float, max: Float,
                            color: Int, font: Typeface, alpha: Float, strong: Boolean = false, shade: Boolean = true) {
        if (word.isEmpty() || alpha <= 0f) return
        p.textAlign = Paint.Align.CENTER
        p.typeface = font
        p.textSize = size
        p.textSize = size * minOf(1f, max / p.measureText(word).coerceAtLeast(1f))
        p.getTextBounds(word, 0, word.length, bounds)
        val baseline = y - bounds.exactCenterY()
        if (shade) {
            val shadow = if (strong) size * .035f else 1.7f
            fill(0xff040f0b.toInt(), .69f * alpha)
            drawText(word, x + shadow*.38f, baseline + shadow, p)
        }
        fill(color, alpha)
        drawText(word, x, baseline, p)
    }
}
