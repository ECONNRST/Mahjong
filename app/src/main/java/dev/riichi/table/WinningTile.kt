package dev.riichi.table

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** A 122 × 164 × 42 tile. The caller places the centre of its settled face. */
internal class WinningTile(private val atlas: Bitmap, tile: String) {
    private companion object {
        const val X = 61f
        const val Y = 82f
        const val Z = 21f
        const val R = 9f
        const val EYE = 1250f
        const val DEG = (Math.PI / 180.0).toFloat()
        const val CONTACT = .82f
        const val YAW = -7f
        const val PITCH = 6f
        val restScale = 1f - Z * cos(PITCH * DEG) * cos(YAW * DEG) / EYE
        val restX = -Z * sin(YAW * DEG) / restScale
        val restY = Z * sin(PITCH * DEG) * cos(YAW * DEG) / restScale
        const val CORNER = 6
        const val COUNT = CORNER * 4
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val face = texture(atlasSlot(tile))
    private val back = texture(35)
    private val amber = LinearGradient(-18f, -85f, 18f, 86f,
        0xffefad53.toInt(), 0xffa3581c.toInt(), Shader.TileMode.CLAMP)
    private val ivory = LinearGradient(-18f, -85f, 18f, 86f,
        0xffead8b3.toInt(), 0xffb6986a.toInt(), Shader.TileMode.CLAMP)
    private val lip = LinearGradient(-18f, -85f, 18f, 86f,
        0xfffff5dc.toInt(), 0xffd8bd91.toInt(), Shader.TileMode.CLAMP)
    private val bevel = LinearGradient(-32f, -65f, 32f, 65f,
        0xedffffff.toInt(), 0x85734922.toInt(), Shader.TileMode.CLAMP)
    private val glint = LinearGradient(-32f, 11f, 32f, -11f,
        intArrayOf(0x00ffedba, 0x3dfff6da, 0xd5fffbe6.toInt(), 0x00ffdf94),
        floatArrayOf(0f, .27f, .52f, 1f), Shader.TileMode.CLAMP)

    // The HUD atlas has a baked-in short side below each face. Sample only the enamel.
    private fun texture(slot: Int): BitmapShader {
        val x = (slot % 16) * 128f
        val y = (slot / 16) * 170f
        val toFace = Matrix()
        toFace.setRectToRect(RectF(x + 3f, y + 4f, x + 125f, y + 150f),
            RectF(-X, -Y, X, Y), Matrix.ScaleToFit.FILL)
        return BitmapShader(atlas, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(toFace)
        }
    }

    private val plane = Matrix()
    private val projection = FloatArray(9)
    private var normalX = 0f
    private var normalY = 0f
    private var normalZ = 0f
    private val side = Path()
    private val rim = FloatArray(COUNT * 2)
    private val frontEdge = FloatArray(COUNT * 2)
    private val edge = FloatArray(COUNT * 2)

    init {
        // Clockwise outline, starting at the top of the upper right corner.
        for (i in 0 until COUNT) {
            val corner = i / CORNER
            val angle = (corner - 1 + (i % CORNER).toFloat() / (CORNER - 1)) * 90f * DEG
            rim[2 * i] = (if (corner < 2) X - R else R - X) + R * cos(angle)
            rim[2 * i + 1] = (if (corner == 1 || corner == 2) Y - R else R - Y) + R * sin(angle)
        }
    }

    private fun smooth(t: Float): Float {
        val u = t.coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    fun draw(c: Canvas, seat: Int, t: Float, tier: Int) {
        if (t <= 0f) return
        val flight = (t / CONTACT).coerceAtMost(1f)
        val remaining = 1f - flight
        val travel = 1f - smooth(flight)
        val arc = 4f * flight * remaining
        val recoil = ((t - CONTACT) / (1f - CONTACT)).coerceIn(0f, 1f)
        val bounce = 6.75f * recoil * (1f - recoil) * (1f - recoil)
        val power = tier.coerceIn(0, 3)
        val visible = smooth(t / .16f)
        val dx = when (seat) { 1 -> 74f; 3 -> -74f; else -> 0f } * travel
        val dy = when (seat) { 0 -> 67f; 2 -> -54f; else -> -12f } * travel
        val hand = if (seat == 1) 1f else -1f
        val roll = -9f + hand * 18f * travel + 1.25f * bounce
        val yaw = (YAW + hand * 127f * remaining * remaining * remaining + 1.4f * bounce) * DEG
        val pitch = (PITCH + 14f * arc + 2.2f * bounce) * DEG
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cp = cos(pitch)
        val sp = sin(pitch)
        val saved = c.save()
        c.translate(dx, dy)
        shadow(c, roll, arc + .095f * bounce, X * abs(cy) + Z * abs(sy), visible)
        c.translate(0f, -(32f + 2f * power) * arc - 3f * bounce)
        c.rotate(roll)
        // Rotate around the solid's centre. Offset the resting front plane back to the origin.
        val scale = restScale + .077f * arc + .004f * bounce
        c.scale(scale, scale)
        c.translate(restX, restY)
        if (visible < 1f) c.saveLayerAlpha(-115f, -115f, 115f, 115f, (255f * visible).toInt())

        // Perspective projection after Y then X rotation, with the same camera for all layers.
        projection[0] = cy
        projection[3] = sp * sy
        projection[4] = cp
        projection[6] = cp * sy / EYE
        projection[7] = -sp / EYE
        normalX = sy
        normalY = -sp * cy
        normalZ = cp * cy
        sides(c, -cp * sy * EYE, sp * EYE)
        val facing = normalZ * EYE
        if (abs(facing) > Z) {
            setDepth(if (facing > 0f) Z else -Z)
            c.concat(plane)
            surface(c, facing > 0f, t, power)
        }
        c.restoreToCount(saved)
    }

    private fun setDepth(z: Float) {
        projection[2] = normalX * z
        projection[5] = normalY * z
        projection[8] = 1f - normalZ * z / EYE
        plane.setValues(projection)
    }

    private fun shadow(c: Canvas, angle: Float, lift: Float, width: Float, alpha: Float) {
        val saved = c.save()
        c.translate(6f + 10f * lift, 8f + 13f * lift)
        c.rotate(angle)
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = 0xff000b09.toInt()
        // Soft penumbra in flight, a tight dark contact shadow at rest. No blur filter.
        for (i in 4 downTo 0) {
            val pad = i * (2f + 4.5f * lift)
            val w = width + pad
            val h = Y + pad
            paint.alpha = ((74f - 14f * i) * alpha * (1f - .67f * lift)).toInt()
            c.drawRoundRect(-w, -h, w, h, R + pad, R + pad, paint)
        }
        c.restoreToCount(saved)
    }

    // An extruded convex rim has one continuous run of sides facing the camera.
    // Trace that run at both depths to get a seamless band even when seen edge-on.
    private fun sides(c: Canvas, eyeX: Float, eyeY: Float) {
        var start = 0
        var count = 0
        var previous = false
        for (i in 0 until COUNT) {
            val a = 2 * i
            val b = (a + 2) % rim.size
            val visible = (rim[b + 1] - rim[a + 1]) * (eyeX - rim[a]) >
                (rim[b] - rim[a]) * (eyeY - rim[a + 1])
            if (visible) {
                if (!previous) start = i
                count++
            }
            previous = visible
        }
        if (count == 0) return
        setDepth(Z)
        plane.mapPoints(frontEdge, rim)
        band(c, start, count, -Z, amber)
        band(c, start, count, -6f, ivory)
        band(c, start, count, 15f, lip)
    }

    private fun band(c: Canvas, start: Int, count: Int, z: Float, material: Shader) {
        setDepth(z)
        plane.mapPoints(edge, rim)
        side.rewind()
        side.moveTo(frontEdge[2 * start], frontEdge[2 * start + 1])
        for (i in 1..count) {
            val n = 2 * ((start + i) % COUNT)
            side.lineTo(frontEdge[n], frontEdge[n + 1])
        }
        for (i in count downTo 0) {
            val n = 2 * ((start + i) % COUNT)
            side.lineTo(edge[n], edge[n + 1])
        }
        side.close()
        paint.alpha = 255
        paint.shader = material
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.strokeWidth = .6f
        paint.strokeJoin = Paint.Join.ROUND
        c.drawPath(side, paint)
    }

    private fun surface(c: Canvas, front: Boolean, t: Float, power: Int) {
        paint.alpha = 255
        paint.style = Paint.Style.FILL
        paint.shader = if (front) face else back
        c.drawRoundRect(-X, -Y, X, Y, R, R, paint)
        paint.shader = bevel
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.7f
        c.drawRoundRect(1f - X, 1f - Y, X - 1f, Y - 1f, R - 1f, R - 1f, paint)

        if (front && t > .32f && t < .84f) {
            val shift = 248f * smooth((t - .32f) / .52f) - 124f
            c.translate(shift, 0f)
            paint.shader = glint
            paint.strokeWidth = 3.5f
            c.drawRoundRect(2f - X - shift, 2f - Y, X - 2f - shift, Y - 2f, R - 2f, R - 2f, paint)
            paint.style = Paint.Style.FILL
            paint.alpha = 43 + power * 9
            c.drawRoundRect(-X - shift, -Y, X - shift, Y, R, R, paint)
        }
    }
}
