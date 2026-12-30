package dev.riichi.table

import android.content.res.Resources
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.min

/** UI-thread painter. Move the canvas, not the shaders, so even animated keys share materials. */
internal object Timber {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val outline = Path()
    private val piece = Path()
    private var wood: BitmapShader? = null

    fun prepare(resources: Resources) {
        if (wood != null) return
        val bitmap = BitmapFactory.decodeResource(resources, R.drawable.walnut_grain,
            BitmapFactory.Options().apply { inScaled = false }) ?: return
        bitmap.prepareToDraw()
        wood = BitmapShader(bitmap, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
    }

    private fun colors(vararg values: Long) = IntArray(values.size) { values[it].toInt() }
    private fun vertical(vararg stops: Long) =
        LinearGradient(0f, 0f, 0f, 1f, colors(*stops), null, Shader.TileMode.CLAMP)
    private fun diagonal(stops: IntArray, positions: FloatArray) =
        LinearGradient(0f, 0f, 1f, 1f, stops, positions, Shader.TileMode.CLAMP)
    private fun skirt(stops: IntArray) =
        LinearGradient(0f, 0f, 1f, 0f, stops, floatArrayOf(0f, .035f, .38f, .96f, 1f), Shader.TileMode.CLAMP)
    private fun beam(stops: IntArray) =
        RadialGradient(.14f, -.13f, .85f, stops, null, Shader.TileMode.CLAMP)

    private val sheen = diagonal(colors(0x2effe3ab, 0x07f3c685, 0x18391908, 0x551c0f07),
        floatArrayOf(0f, .36f, .63f, 1f))
    private val chamfer = vertical(0xd3ffe1a3, 0x88d8945f, 0xd52d150b)
    private val innerChamfer = vertical(0x78eeba75, 0x22a46c3a, 0xb2220c09)
    private val lip = vertical(0xff2a140c, 0xff4b2815, 0xffe7ad6c)
    private val pine = vertical(0xff345448, 0xff233e35, 0xff142b24)
    private val smoked = vertical(0xff091510, 0xff101f1b, 0xff0c1816)
    private val reflection = diagonal(colors(0x22b8e6e6, 0x0f9ecbd0, 0x0694c5cd, 0x0a548279),
        floatArrayOf(0f, .38f, .4f, 1f))
    private val recess = LinearGradient(0f, 0f, 0f, 1f,
        colors(0xdd000000, 0x33000000, 0x00000000, 0x33000000),
        floatArrayOf(0f, .105f, .58f, 1f), Shader.TileMode.CLAMP)
    private val ivory = vertical(0xfffffceb, 0xffffefc8, 0xfff5dfb5, 0xffdcc096)
    private val lacquer = vertical(0xff47786a, 0xff215349, 0xff123c34, 0xff0b2d27)
    private val ivorySide = skirt(colors(0xff927047, 0xffdbb981, 0xffc59d69, 0xffaa8353, 0xff795633))
    private val pineSide = skirt(colors(0xff09261f, 0xff255449, 0xff163d34, 0xff132d28, 0xff081611))
    private val ivoryBeam = beam(colors(0xb0fffff5, 0x38fffdf4, 0x00ffffff))
    private val pineBeam = beam(colors(0x44dbfff5, 0x0ad1f0e5, 0x00ffffff))
    private val ivoryEdge = vertical(0xffffffff, 0x32fff6db, 0x59270f05)
    private val pineEdge = vertical(0xa6ddfff1, 0x32fff6db, 0x59270f05)
    private val pressed = vertical(0x3a160a03, 0x0a170c05, 0x06170c05)
    private val socket = RadialGradient(0f, 0f, 1f,
        colors(0xff150f09, 0xff361d0d, 0xffa76c3d), null, Shader.TileMode.CLAMP)
    private val brass = RadialGradient(-.27f, -.36f, 1.35f,
        colors(0xfffff1ac, 0xffd2934b, 0xff8b5427, 0xff301a0f, 0xfff2bd70), null, Shader.TileMode.CLAMP)

    private fun brush(color: Long, shader: Shader? = null, stroke: Float = 0f): Paint {
        paint.shader = shader
        paint.color = color.toInt()
        paint.style = if (stroke > 0f) Paint.Style.STROKE else Paint.Style.FILL
        paint.strokeWidth = stroke
        return paint
    }

    private fun box(c: Canvas, x: Float, y: Float, w: Float, h: Float, r: Float,
                    color: Long, stroke: Float = 0f) {
        if (w <= 0f || h <= 0f) return
        c.drawRoundRect(x, y, x+w, y+h, r, r, brush(color, stroke = stroke))
    }

    // Fill gradients span the unit square. Strokes use equal axis scales for constant line width.
    private fun shade(c: Canvas, x: Float, y: Float, w: Float, h: Float, r: Float,
                      material: Shader, stroke: Float = 0f, alpha: Int = 255) {
        if (w <= 0f || h <= 0f) return
        val sx = if (stroke > 0f) h else w
        val save = c.save()
        c.translate(x, y)
        c.scale(sx, h)
        val p = brush(0xffffffff, material, stroke / h)
        p.alpha = alpha
        c.drawRoundRect(0f, 0f, w/sx, 1f, r/sx, r/h, p)
        c.restoreToCount(save)
    }

    private fun line(c: Canvas, x: Float, y: Float, endX: Float, endY: Float, color: Long, s: Float) {
        c.drawLine(x, y, endX, endY, brush(color, stroke = s))
    }

    // A sample unit in the approved artwork is two texture pixels. Rotate only the grain,
    // leaving the lighting fixed at the upper left of the finished joint.
    private fun grain(c: Canvas, x: Float, y: Float, w: Float, h: Float, radius: Float,
                      unit: Float, offset: Int, upright: Boolean, cut: Float = 0f, reverse: Boolean = false) {
        val save = c.save()
        c.translate(x, y)
        if (upright) {
            c.translate(w, 0f)
            c.rotate(90f)
        }
        val scale = unit * .5f
        c.scale(scale, scale)
        val left = (offset % 45).toFloat()
        val top = offset.toFloat()
        c.translate(-left, -top)
        val right = left + (if (upright) h else w) / scale
        val bottom = top + (if (upright) w else h) / scale
        val p = brush(0xff784326, wood)
        if (cut > 0f) {
            val d = cut / scale
            val start = if (reverse) bottom else top
            val end = if (reverse) top else bottom
            piece.rewind()
            piece.moveTo(left, start)
            piece.lineTo(right, start)
            piece.lineTo(right-d, end)
            piece.lineTo(left+d, end)
            piece.close()
            c.drawPath(piece, p)
        } else {
            c.drawRoundRect(left, top, right, bottom, radius/scale, radius/scale, p)
        }
        c.restoreToCount(save)
    }

    private fun seam(c: Canvas, x: Float, y: Float, dx: Float, dy: Float, u: Float) {
        line(c, x, y, x+dx, y+dy, 0xd4241309, 1.45f*u)
        val d = if (dx < 0f) -u else u
        line(c, x+d, y, x+dx+d, y+dy, 0x46fdd596, .8f*u)
    }

    fun frame(c: Canvas, x: Float, y: Float, w: Float, h: Float, t: Float, r: Float, miter: Boolean = false) {
        val rim = min(t, min(w, h)*.5f)
        if (rim <= 0f) return
        val u = rim/11f
        val corner = r.coerceIn(0f, min(w, h)*.5f)
        val save = c.save()
        c.translate(x, y)
        box(c, 0f, 3.85f*u, w, h, corner, 0xb0120904)
        box(c, 0f, 3.2f*u, w, h, corner, 0xff211009)
        box(c, 0f, 1.8f*u, w, h, corner, 0xff4b2516)
        if (!miter) {
            grain(c, 0f, 0f, w, h, corner, u, 44, false)
        } else {
            box(c, 0f, 0f, w, h, corner, 0xff422111)
            val clip = c.save()
            outline.rewind()
            outline.addRoundRect(0f, 0f, w, h, corner, corner, Path.Direction.CW)
            c.clipPath(outline)
            grain(c, 0f, 0f, w, rim, 0f, u, 1, false, rim)
            grain(c, 0f, h-rim, w, rim, 0f, u, 90, false, rim, true)
            grain(c, 0f, 0f, rim, h, 0f, u, 143, true, rim, true)
            grain(c, w-rim, 0f, rim, h, 0f, u, 216, true, rim)
            seam(c, 0f, 0f, rim, rim, u)
            seam(c, w, 0f, -rim, rim, u)
            seam(c, 0f, h, rim, -rim, u)
            seam(c, w, h, -rim, -rim, u)
            c.restoreToCount(clip)
        }
        shade(c, 0f, 0f, w, h, corner, sheen)
        shade(c, .8f*u, .8f*u, w-1.6f*u, h-1.6f*u, corner, chamfer, 1.5f*u)
        shade(c, 2.7f*u, 2.7f*u, w-5.4f*u, h-5.4f*u, (corner-1.8f*u).coerceAtLeast(0f), innerChamfer, 1.2f*u)
        val groove = (corner-3f*u).coerceAtLeast(0f)
        box(c, 4.8f*u, 4.8f*u, w-9.6f*u, h-9.6f*u, groove, 0x88250e0a, .8f*u)
        box(c, 5.8f*u, 5.8f*u, w-11.6f*u, h-11.6f*u, groove, 0x39ffa868, .8f*u)
        c.restoreToCount(save)
    }

    fun rail(c: Canvas, x: Float, y: Float, w: Float, h: Float, vertical: Boolean = false) {
        val d = min(w,h)
        if (d <= 0f) return
        val u = d / 24f
        val r = 2.5f*u
        grain(c, x, y, w, h, r, u, if (vertical) 143 else 90, vertical)
        shade(c, x, y, w, h, r, sheen)
        shade(c, x+.65f*u, y+.65f*u, w-1.3f*u, h-1.3f*u, r, chamfer, 1.25f*u)
        shade(c, x+2f*u, y+2f*u, w-4f*u, h-4f*u, u, innerChamfer, .85f*u)
    }

    fun well(c: Canvas, x: Float, y: Float, w: Float, h: Float, r: Float, glass: Boolean = false) {
        val d = min(w,h)
        if (d <= 0f) return
        val radius = r.coerceIn(0f, d*.5f)
        val u = (radius/5f).coerceIn(d/110f, d/29f)
        val b = 2.7f*u
        val inner = (radius-1.5f*u).coerceAtLeast(0f)
        shade(c, x, y, w, h, radius, lip)
        box(c, x+u, y+u, w-2*u, h-2*u, (radius-u).coerceAtLeast(0f), 0xff120e09)
        shade(c, x+b, y+b, w-2*b, h-2*b, inner, if (glass) smoked else pine)
        if (glass) shade(c, x+b, y+b, w-2*b, h-2*b, inner, reflection)
        shade(c, x+b, y+b, w-2*b, h-2*b, inner, recess)
        line(c, x+radius, y+h-1.6f*u, x+w-radius, y+h-1.6f*u, 0x4de3c68a, .9f*u)
    }

    fun key(c: Canvas, x: Float, y: Float, w: Float, h: Float, r: Float, primary: Boolean, travel: Float) {
        if (w <= 0f || h <= 0f) return
        val down = travel.coerceIn(0f, 1f)
        val u = min(h,w)/72f
        val corner = r.coerceIn(0f, min(w,h)*.5f)
        val cap = (corner-u).coerceAtLeast(0f)
        val save = c.save()
        c.translate(x, y)
        shade(c, 0f, 0f, w, h, corner, lip)
        box(c, u, u, w-2*u, h-2*u, cap, 0xff140d08)
        // The cap and its label move together. The bottom of the skirt stays in its socket.
        val faceH = h*.82f
        val faceW = w-6*u
        val top = h*(.05f+.055f*down)
        val depth = h*(.083f-.055f*down)
        c.translate(3*u, top)
        val shadow = (2f-1.4f*down)*u
        box(c, shadow, depth+shadow, faceW, faceH, cap, 0xe0070401)
        shade(c, 0f, depth, faceW, faceH, cap, if (primary) ivorySide else pineSide)
        box(c, .5f*u, depth+.2f*u, faceW-u, faceH, cap, 0x60120a04, u)
        shade(c, 0f, 0f, faceW, faceH, cap, if (primary) ivory else lacquer)
        shade(c, .5f*u, .5f*u, faceW-u, faceH-u, cap, if (primary) ivoryBeam else pineBeam)
        shade(c, .7f*u, .7f*u, faceW-1.4f*u, faceH-1.4f*u, (cap-.5f*u).coerceAtLeast(0f),
            if (primary) ivoryEdge else pineEdge, 1.4f*u)
        line(c, cap, 2.2f*u, faceW*.62f, 2.2f*u, if (primary) 0x90ffffff else 0x44d8ffee, .7f*u)
        if (down > 0f) shade(c, 0f, 0f, faceW, faceH, cap, pressed, alpha = (255*down).toInt())
        c.restoreToCount(save)
    }

    fun pin(c: Canvas, cx: Float, cy: Float, r: Float) {
        if (r <= 0f) return
        val save = c.save()
        c.translate(cx, cy)
        c.scale(r, r)
        c.drawCircle(0f, 0f, 1f, brush(0xffffffff, socket))
        c.scale(.78f, .78f)
        c.drawCircle(0f, 0f, 1f, brush(0xffffffff, brass))
        c.restoreToCount(save)
    }
}
