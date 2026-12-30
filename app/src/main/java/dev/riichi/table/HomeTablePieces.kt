package dev.riichi.table

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

// The parent supplies the full 16:10 painting and moves this layer with
// the table. Only upload the transparent crop baked by tools/art/home-props.cjs.
@Composable
internal fun GardenProps(modifier: Modifier, compact: Float) {
    val pieces = ImageBitmap.imageResource(R.drawable.home_props)
    Canvas(modifier) {
        val sx = size.width / 2560f
        val sy = size.height / 1600f
        // Below 3:2 the menu takes more of the felt. Move the whole still
        // life left by at most one tile so the stick clears it at full tilt.
        val left = 368f - 72f * compact
        drawImage(pieces,
            dstOffset = IntOffset((left * sx).roundToInt(), (896 * sy).roundToInt()),
            dstSize = IntSize((pieces.width * sx).roundToInt(), (pieces.height * sy).roundToInt()))
    }
}
