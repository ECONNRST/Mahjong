package dev.riichi.table

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint

// The nodpi sprites are identical across densities. Share one sheet between
// the HUD, calls, wait previews and settlement, without retaining a Context.
private var sharedFaces: Bitmap? = null

@Synchronized
internal fun tileFaces(resources: Resources): Bitmap {
    sharedFaces?.let { return it }
    val options = BitmapFactory.Options().apply { inScaled = false; inMutable = true }
    val faces = checkNotNull(BitmapFactory.decodeResource(resources, R.drawable.tile_faces, options))
    recessWhiteDragon(faces, table = false)
    faces.prepareToDraw()
    sharedFaces = faces
    return faces
}

// tools/art/atlas.cjs gives the sprite a 16px foot, while the 3D tile has
// a real side. Only paint the opaque centre: the GPU sheet uses straight
// alpha and cannot itself be a Canvas target.
internal fun recessWhiteDragon(sheet: Bitmap, table: Boolean) {
    val slot = atlasSlot("P")
    val x = slot % 16 * 128 + 12
    val y = (if (table) 1024 else 0) + slot / 16 * 170 + 12
    val w = 128 - 24
    val h = (if (table) 170 else 154) - 24
    val pixels = IntArray(w * h)
    sheet.getPixels(pixels, 0, w, x, y, w, h)
    val patch = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
        patch.setPixels(pixels, 0, w, 0, 0, w, h)
        val canvas = Canvas(patch)
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.2f
        }
        edge.color = 0xcfffffff.toInt()
        canvas.drawRoundRect(7f, 9f, w - 5f, h - 5f, 8f, 8f, edge)
        edge.color = 0x47897451
        canvas.drawRoundRect(6f, 7f, w - 6f, h - 7f, 8f, 8f, edge)
        patch.getPixels(pixels, 0, w, 0, 0, w, h)
        sheet.setPixels(pixels, 0, w, x, y, w, h)
    } finally {
        patch.recycle()
    }
}
