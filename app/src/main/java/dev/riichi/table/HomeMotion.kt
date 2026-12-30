package dev.riichi.table

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

internal const val HOME_ARRIVAL_MS = 380

// Stagger the painted layers, keeping layout and pointer targets at rest.
private fun State<Float>.phase(start: Int, duration: Int) =
    ((value * HOME_ARRIVAL_MS - start) / duration).coerceIn(0f, 1f)

internal fun Modifier.homeArrival(
    clock: State<Float>, start: Int, duration: Int, rise: Dp = 0.dp, initial: Float = 0f
) = graphicsLayer {
    val left = 1f - clock.phase(start, duration)
    translationY = rise.toPx() * left * left * left
    alpha = 1f - (1f - initial) * left * left
}

internal fun Modifier.titleTileArrival(clock: State<Float>) = graphicsLayer {
    val fall = 1f - clock.phase(142, 98)
    val rebound = 1f - clock.phase(240, 82)
    alpha = 1f - fall * fall
    scaleX = 1f + .18f * fall - .035f * rebound * rebound
    scaleY = scaleX
    rotationZ = -15f - 9f * fall
}

@Composable
internal fun Modifier.homePress(pressed: Boolean): Modifier {
    val travel = keyTravel(pressed)
    val key = if (!LocalTableMotion.current) this else graphicsLayer {
        scaleX = 1f - .024f * travel.value
        scaleY = scaleX
        translationY = size.height * .025f * travel.value
    }
    return key.drawWithCache {
        val light = Brush.horizontalGradient(listOf(Color(0x40ffda91), Color(0x10ffedc7), Color.Transparent))
        val edge = Brush.verticalGradient(listOf(Color.Transparent, Color(0xfff6ce87), Color.Transparent))
        val width = size.height * .034f
        val radius = CornerRadius(size.height * .07f)
        onDrawBehind {
            val down = travel.value
            if (down > 0f) {
                drawRoundRect(light, cornerRadius = radius, alpha = down)
                drawRect(edge, size = Size(width, size.height), alpha = down)
            }
        }
    }
}

// Draw only in the open air, behind the room and the entire near table.
@Composable
internal fun GardenBreeze(resumed: Boolean, modifier: Modifier) {
    val opening = panelProgress(Unit, 2380)
    // This clock belongs to the garden, never to a dialog, the table or a
    // renderer. Freeze the last phase on pause so resuming doesn't skip ahead.
    val offset = remember { mutableFloatStateOf(0f) }
    val clock = if (resumed) {
        val breeze = rememberInfiniteTransition(label = "Autumn garden")
        val phase = breeze.animateFloat(0f, 1f,
            infiniteRepeatable(tween(60_000, easing = LinearEasing)), label = "Drifting leaves")
        DisposableEffect(phase) {
            onDispose { offset.floatValue = (offset.floatValue + phase.value) % 1f }
        }
        phase
    } else null
    // Keep the repeating draw inside a separate doorway-sized layer. Tracks
    // are authored in full-scene fractions and remain aligned after cropping.
    Spacer(modifier.clipToBounds().drawWithCache {
        val w = size.width / gardenLeaves.width
        val h = size.height / gardenLeaves.height
        val glow = Offset((.57f - gardenLeaves.left) * w, (.32f - gardenLeaves.top) * h)
        val reach = (.18f * h).coerceAtLeast(1f)
        val light = Brush.radialGradient(listOf(Color(0x32ffc370), Color(0x0ffa9b46), Color.Transparent),
            center = glow, radius = reach)
        val blade = Path().apply {
            moveTo(0f, .56f)
            lineTo(-.7f, .55f)
            lineTo(-.36f, .25f)
            lineTo(-1f, -.27f)
            lineTo(-.46f, -.13f)
            lineTo(-.61f, -.76f)
            lineTo(-.15f, -.33f)
            lineTo(0f, -1.12f)
            lineTo(.19f, -.34f)
            lineTo(.65f, -.76f)
            lineTo(.46f, -.1f)
            lineTo(.99f, -.21f)
            lineTo(.36f, .27f)
            lineTo(.72f, .56f)
            close()
        }
        val vein = Path().apply {
            moveTo(0f, .52f)
            lineTo(0f, -1.1f)
            lineTo(.16f, -.13f)
            lineTo(.62f, -.73f)
            lineTo(.18f, .08f)
            lineTo(.95f, -.2f)
            close()
        }
        onDrawBehind {
            val t = opening.value
            val minute = offset.floatValue + (clock?.value ?: 0f)
            if (t > 0f && t < 1f) drawCircle(light, reach, glow, alpha = 4f * t * (1f - t))
            for (leaf in gardenMaples) {
                val p = leaf.progress(minute)
                if (p <= 0f || p >= 1f) continue
                val turn = leaf.turn(p)
                val point = leaf.center(p)
                val radius = h * leaf.radius
                val alpha = leaf.alpha(p)
                withTransform({
                    translate((point.x - gardenLeaves.left) * w, (point.y - gardenLeaves.top) * h)
                    rotate(65f * sin(turn) + 155f * p, Offset.Zero)
                    scale(radius, radius * (.62f + .36f * cos(turn * 1.62f)), Offset.Zero)
                }) {
                    drawPath(blade, leaf.color, alpha)
                    drawPath(vein, Color(0xffffcc70), alpha * .65f)
                    drawLine(leaf.color, Offset(0f, .44f), Offset(-.09f, 1.15f), .078f, alpha = alpha)
                }
            }
        }
    })
}

internal class Maple(
    private val cycles: Int, private val phase: Float, private val duration: Float, private val x: Float,
    private val y: Float, private val wind: Float, private val drop: Float, private val angle: Float,
    val radius: Float, val color: Color, private val opacity: Float = 1f
) {
    // Each track fades before returning to its branch. Integer cycle counts
    // close the entire minute seamlessly, including after a pause.
    fun progress(minute: Float) = ((minute * cycles + phase) % 1f) / duration
    fun turn(p: Float) = angle + 8f * p
    fun center(p: Float) = Offset(x + wind * p + .021f * sin(turn(p)),
        y + drop * p * (.66f + .34f * p) + .009f * cos(turn(p)))
    fun alpha(p: Float) = minOf(1f, p * 7f, (1f - p) * 5f).coerceAtLeast(0f) * opacity
}

// Two out-of-phase pairs ensure a leaf is always between branch and stream.
internal val gardenMaples = arrayOf(
    Maple(13, .09f, .89f, .574f, .109f, -.055f, .410f, .4f, .014f, Color(0xffe35217)),
    Maple(17, .75f, .69f, .614f, .073f, -.081f, .390f, 2.7f, .009f, Color(0xffffae42)),
    Maple(13, .59f, .91f, .530f, .170f, .047f, .320f, 4.6f, .017f, Color(0xffbf3819)),
    Maple(10, .16f, .86f, .662f, .089f, -.069f, .430f, 2.1f, .015f, Color(0xfff7942a), .92f),
    Maple(10, .66f, .84f, .501f, .189f, .063f, .273f, .8f, .019f, Color(0xffcf3816), .94f)
)
