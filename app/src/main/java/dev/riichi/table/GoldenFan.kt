package dev.riichi.table

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The pivot stays planted while the folds open. All dimensions are in cut-in coordinates. */
internal class GoldenFan(private val tier: Int) {
    private companion object {
        const val FACES = 28
        const val SPAN = 68f
        const val SLOPE = .0424f
        const val PIVOT = 201f
    }

    private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val clamp = Shader.TileMode.CLAMP
    private fun linear(x: Float, y: Float, u: Float, v: Float, vararg colors: Long) =
        LinearGradient(x, y, u, v, IntArray(colors.size) { colors[it].toInt() }, null, clamp)

    private fun radial(x: Float, y: Float, r: Float, colors: LongArray, stops: FloatArray) =
        RadialGradient(x, y, r, IntArray(colors.size) { colors[it].toInt() }, stops, clamp)

    private fun ink(color: Long, width: Float = 0f): Paint {
        brush.shader = null
        brush.color = color.toInt()
        brush.style = if (width == 0f) Paint.Style.FILL else Paint.Style.STROKE
        brush.strokeWidth = width
        return brush
    }

    private fun ink(shader: Shader, opacity: Float = 1f): Paint {
        brush.style = Paint.Style.FILL
        brush.shader = shader
        brush.alpha = (255f * opacity.coerceIn(0f, 1f)).toInt()
        return brush
    }

    private val cast = radial(0f, 0f, 411f,
        longArrayOf(0x8d010806, 0x9e010806, 0x73010806, 0x00010806),
        floatArrayOf(0f, .82f, .966f, 1f))
    private val lacquer = linear(-5f, 0f, 5f, 0f,
        0xff160e09, 0xffa87234, 0xff36201a, 0xff110f0f, 0xff0c0808, 0xff563326, 0xff120c09)
    private val brass = linear(-15f, -14f, 15f, 17f,
        0xff763815, 0xfff8cd76, 0xffffffd0, 0xffb3712e, 0xff673116, 0xffffdc8b)
    private val rivet = radial(-2.5f, -3.5f, 11f,
        longArrayOf(0xfffff2c1, 0xfff4a04d, 0xffaf3020, 0xff691609, 0xff210f0b),
        floatArrayOf(0f, .18f, .29f, .7f, 1f))

    // Each face uses the same local axes. Alternating faces are reflected in X, so
    // the tall edges meet tall edges, including while the pleats are closing.
    private fun Path.edge(left: Float, right: Float) {
        moveTo(-left * SLOPE, -left)
        lineTo(right * SLOPE, -right)
    }

    private val paper = Path().apply {
        edge(400f, 395f)
        lineTo(132f * SLOPE, -132f)
        lineTo(-134f * SLOPE, -134f)
        close()
    }
    private val jade = arrayOf(
        linear(0f, -400f, 0f, -132f, 0xffa36c26, 0xff4b6045, 0xff19453c, 0xff12342e, 0xff081c1a),
        linear(0f, -400f, 0f, -132f, 0xff60401d, 0xff263b2c, 0xff0b2d27, 0xff081d1c, 0xff040e10)
    )
    private val gold = arrayOf(
        linear(-17f, -396f, 15f, -250f,
            0xfff9ce6e, 0xffffe99c, 0xffcd8530, 0xfff9ca64, 0xff9b5422, 0xfffbd789),
        linear(-17f, -393f, 14f, -250f,
            0xff9d501b, 0xffce872d, 0xff85401a, 0xffe3a946, 0xffaa6222, 0xff764013)
    )
    private val flash = linear(0f, -398f, 0f, -139f,
        0xffffffdc, 0xacfce19b, 0x38fff0b8, 0x00fff3cb, 0x14ecbd70)
    private val ridges = Path().apply {
        edge(399f, 394f)
        edge(394f, 389f)
        edge(372f, 367f)
        edge(139f, 137f)
    }
    private val inlay = Path().apply {
        edge(390f, 385f)
        edge(376f, 371f)
        // The two lenses join their neighbours into a continuous woven border.
        moveTo(-16.2f, -383f)
        quadTo(0f, -380.5f, 0f, -373.5f)
        quadTo(0f, -380.5f, 16f, -378f)
        quadTo(0f, -380.5f, 0f, -387.5f)
        quadTo(0f, -380.5f, -16.2f, -383f)
        close()
    }
    private val stripe = Path().apply {
        edge(393f, 388f)
        lineTo(370f * SLOPE, -370f)
        lineTo(-375f * SLOPE, -375f)
        close()
    }

    // The irregular gold-leaf boundary runs down both shoulders, leaving a field
    // of dark green lacquer immediately behind the brush lettering.
    private fun gilding(edge: Int): Float {
        val side = abs(2f * edge / FACES - 1f)
        val drop = ((side - .32f) / .68f).coerceAtLeast(0f)
        return 355f - 113f * drop * drop + 6f * sin(edge * 1.7f) - (if (tier > 1) 9f else 0f)
    }

    private val foil = Array(FACES) { i ->
        val side = i % 2
        val a = gilding(i + side)
        val b = gilding(i + 1 - side)
        val mid = (a + b) * .5f
        Path().apply {
            edge(400f, 395f)
            lineTo(b * SLOPE, -b)
            cubicTo(7f, -b - 4f, 5f, -mid + 8f, 0f, -mid + 3f)
            quadTo(-6f, -mid - 3f, -a * SLOPE, -a)
            close()
        }
    }

    private val rib = Path().apply {
        moveTo(-5f, 4f)
        lineTo(-3.2f, -147f)
        lineTo(3.2f, -147f)
        lineTo(5f, 4f)
        close()
    }
    private val guard = Path().apply {
        moveTo(-6f, 5f)
        lineTo(-5.5f, -398f)
        quadTo(-5.5f, -406f, 0f, -405f)
        quadTo(6f, -405f, 6f, -398f)
        lineTo(7f, 5f)
        close()
    }
    private val wire = Path().apply {
        moveTo(0f, -33f)
        lineTo(0f, -312f)
        lineTo(-3.5f, -327f)
        lineTo(0f, -342f)
        lineTo(3.5f, -327f)
        lineTo(0f, -312f)
        moveTo(0f, -342f)
        lineTo(0f, -382f)
        moveTo(-5.3f, -387f)
        lineTo(5.5f, -387f)
        moveTo(-5.3f, -391f)
        lineTo(5.5f, -391f)
    }
    private val sun = if (tier >= 3) Sun() else null

    private fun smooth(t: Float, start: Float, end: Float): Float {
        val x = ((t - start) / (end - start)).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    fun draw(c: Canvas, t: Float, yOverX: Float) {
        if (t <= .05f || t >= 1f) return
        val enter = smooth(t, .05f, .28f)
        val leave = smooth(t, .75f, 1f)
        val lift = smooth(t, .05f, .13f) * (1f - smooth(t, .89f, 1f))
        val spread = (1f - (1f - enter) * (1f - enter)) * (1f - leave)
        val angle = SPAN * spread
        val halfStep = angle * (Math.PI / 180.0 / FACES).toFloat()
        val sx = sin(halfStep) / SLOPE
        val sy = cos(halfStep)
        val light = -.3f + 1.6f * smooth(t, .2f, .8f)

        val save = c.save()
        c.translate(0f, PIVOT)
        c.scale(.92f * lift, lift)
        c.rotate(-12f * (1f - spread))
        c.translate(0f, 7f)
        c.drawArc(-411f, -411f, 411f, 411f, -90f - angle, 2f * angle, true, ink(cast))
        c.translate(0f, -7f)
        for (i in 0..FACES step 2) {
            c.save()
            c.rotate(angle * (2f * i / FACES - 1f))
            c.drawPath(rib, ink(lacquer))
            c.drawLine(-2f, -118f, -2f, -62f, ink(0x93ebbc71, .9f))
            c.restore()
        }
        for (i in 0 until FACES) {
            val side = i % 2
            val f = (i + .5f) / FACES
            val glint = (1f - abs(f - light) * 5.5f).coerceAtLeast(0f)
            c.save()
            c.rotate(angle * (2f * f - 1f))
            c.scale(if (side == 0) sx else -sx, sy)
            c.drawPath(paper, ink(jade[side]))
            c.drawPath(foil[i], ink(gold[side]))
            c.drawPath(stripe, ink(if (tier >= 2) 0xcb851d13 else 0x80371e12))
            c.drawPath(inlay, ink(0xe8ffda88, 1.05f))
            c.drawPath(ridges, ink(0xe9ffe6a2, 1.3f))
            if (glint > 0f) c.drawPath(paper, ink(flash, glint * glint * (if (side == 0) .87f else .37f)))
            c.drawLine(-134f * SLOPE, -134f, -400f * SLOPE, -400f, ink(0x85ffe2a1, 1.05f))
            c.drawLine(132f * SLOPE, -132f, 395f * SLOPE, -395f, ink(0x91050907, 1.25f))
            c.restore()
        }
        for (sign in -1..1 step 2) {
            c.save()
            c.rotate(angle * sign)
            c.drawPath(guard, ink(lacquer))
            c.drawPath(wire, ink(0xffedc776, 1.1f))
            c.drawCircle(0f, -327f, 1.6f, ink(0xffedb13f))
            c.restore()
        }
        c.drawCircle(0f, 2f, 18f, ink(0xcc0b0706))
        c.drawCircle(0f, 0f, 16f, ink(brass))
        c.drawCircle(0f, 0f, 11f, ink(0xff512614))
        c.drawCircle(0f, 0f, 9.6f, ink(brass))
        c.drawCircle(0f, 0f, 7.2f, ink(rivet))
        c.restoreToCount(save)
        sun?.draw(c, t, yOverX)
    }

    private inner class Sun {
        private val halo = radial(0f, 0f, 206f,
            longArrayOf(0x003f1007, 0x88201005, 0xb0fc892f, 0x48ee5b12, 0x00e45b13),
            floatArrayOf(0f, .78f, .835f, .895f, 1f))
        private val bevel = linear(-125f, -125f, 122f, 122f,
            0xfffffad3, 0xffffcf55, 0xffb45010, 0xffffe483, 0xff8e3609, 0xffe3a845)
        private val vermilion = radial(0f, 0f, 167f,
            longArrayOf(0xff731512, 0xff901910, 0xffb82011, 0xffe84218, 0xfff98737, 0xff921d0a),
            floatArrayOf(0f, .53f, .8f, .94f, .99f, 1f))
        private val glaze = linear(-72f, -146f, 69f, 147f,
            0x73ffb150, 0x20ff8755, 0x00ff7552, 0x2d360200, 0x83300600)
        private val gleam = Path().apply {
            moveTo(-171f, 0f)
            cubicTo(-171f, -94.4f, -94.4f, -171f, 0f, -171f)
            cubicTo(-87f, -168f, -167f, -88f, -171f, 0f)
            close()
        }

        fun draw(c: Canvas, t: Float, yOverX: Float) {
            val rise = smooth(t, .27f, .51f)
            if (rise <= 0f) return
            val opacity = (rise * 2.3f).coerceAtMost(1f) * (1f - smooth(t, .69f, .865f))
            val size = .72f + .28f * rise + .035f * smooth(t, .71f, .94f)
            val save = c.save()
            c.translate(68f, -22f + (1f - rise) * 85f)
            c.scale(size * minOf(1.08f, yOverX), size * minOf(1f, 1.08f / yOverX))
            val glow = (rise * 2.3f).coerceAtMost(1f) * (1f - smooth(t, .8f, .985f))
            c.drawCircle(0f, 0f, 206f, ink(halo, glow))
            c.drawCircle(0f, 3f, 172f, ink(0xff421607).apply { alpha = (opacity * 194).toInt() })
            c.drawCircle(0f, 0f, 171f, ink(bevel, opacity))
            c.drawCircle(0f, 0f, 167f, ink(vermilion, opacity))
            c.drawCircle(0f, 0f, 167f, ink(glaze, opacity))
            c.rotate(-38f + 149f * smooth(t, .32f, .71f))
            c.drawPath(gleam, ink(0xfffff6c4).apply { alpha = (opacity * 255).toInt() })
            c.restoreToCount(save)
        }
    }
}
