package dev.riichi.table

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlin.math.ceil
import kotlin.math.roundToInt

// All positions, including the painter for the loose tiles and dice, refer to
// the same uncropped 16:10 scene. The doorway itself is cut out of home_frame.
internal val gardenExterior = Rect(.39f, -.035f, .795f, .613f)
internal val gardenLeaves = Rect(.445f, .015f, .74f, .555f)
private val gardenTable = Rect(.06f, .323f, .94f, 1.203f)

// At full tilt the table and hills separate by 0.4% of the uncropped scene.
internal enum class GardenDepth(val dx: Float, val dy: Float) {
    Hills(-.0016f, -.0016f),
    Leaves(-.0008f, -.0006f),
    Door(.0006f, .0006f),
    Table(.0024f, .0024f)
}

internal fun gardenCanvas(width: Int, height: Int): IntSize {
    val h = maxOf(width / 1.6f, height.toFloat()) * 1.04f
    return IntSize(ceil(h * 1.6f).toInt(), ceil(h).toInt())
}

// Crop *after* composing the scene. Cropping each plane to screen bounds
// before translating it would expose an empty strip at the opposite edge.
private fun Modifier.gardenViewport() = clipToBounds().layout { measurable, bounds ->
    val w = bounds.maxWidth
    val h = bounds.maxHeight
    val scene = gardenCanvas(w, h)
    val child = measurable.measure(Constraints.fixed(scene.width, scene.height))
    layout(w, h) { child.place((w - scene.width) / 2, (h - scene.height) / 2) }
}

private fun Modifier.art(rect: Rect) = layout { measurable, bounds ->
    val w = bounds.maxWidth
    val h = bounds.maxHeight
    val child = measurable.measure(Constraints.fixed((w * rect.width).roundToInt(), (h * rect.height).roundToInt()))
    layout(w, h) { child.place((w * rect.left).roundToInt(), (h * rect.top).roundToInt()) }
}

private fun Modifier.depth(tilt: State<Offset>, plane: GardenDepth) = graphicsLayer {
    val shift = tilt.value
    translationX = shift.x * size.width * plane.dx
    translationY = shift.y * size.height * plane.dy
}

@Composable
internal fun GardenScene(motion: Boolean, compact: Float, modifier: Modifier) {
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
        .isAtLeast(Lifecycle.State.RESUMED)
    val tilt = rememberGardenTilt(motion)
    Box(modifier.gardenViewport()) {
        val canvas = Modifier.matchParentSize()
        Image(painterResource(R.drawable.home_garden), contentDescription = null,
            modifier = canvas.depth(tilt, GardenDepth.Hills).testTag("garden-far").art(gardenExterior),
            contentScale = ContentScale.FillBounds)
        // Translate in full-scene pixels, then give the animated layer only
        // the small part of the canvas that needs independent redraws.
        if (motion) GardenBreeze(resumed, canvas.depth(tilt, GardenDepth.Leaves).art(gardenLeaves))
        Image(painterResource(R.drawable.home_frame), contentDescription = null,
            modifier = canvas.depth(tilt, GardenDepth.Door).testTag("garden-frame"),
            contentScale = ContentScale.FillBounds)
        Box(canvas.depth(tilt, GardenDepth.Table).testTag("garden-table")) {
            Image(painterResource(R.drawable.home_table), contentDescription = null,
                modifier = Modifier.matchParentSize().art(gardenTable), contentScale = ContentScale.FillBounds)
            GardenProps(Modifier.matchParentSize(), compact)
        }
    }
}
