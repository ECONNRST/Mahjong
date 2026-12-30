package dev.riichi.table

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tanh

// Normalised foreground travel. Suppress hand tremor near neutral, then ease
// into a hard spatial budget even when the tablet turns through a large angle.
internal fun gardenTravel(degrees: Float): Float {
    if (!degrees.isFinite() || abs(degrees) <= .5f) return 0f
    return sign(degrees) * tanh((abs(degrees) - .5f) / 10f)
}

// Inputs are in the device's natural orientation (landscape on some tablets).
// Use pitch about the screen's horizontal axis so vertical tilt still works
// when the screen is nearly upright and gravity Y changes very little.
internal class GardenAttitude(private val raw: Boolean) {
    private var display = -1
    private var time = 0L
    private var reference = Offset.Zero
    private var angles = Offset.Zero

    fun read(rotation: Int, x: Float, y: Float, z: Float, nanos: Long): Offset? {
        // Reject a free fall, a sharp shove or a malformed driver sample.
        if (x * x + y * y + z * z !in 64f..138f) return null
        val (right, up) = when (rotation) {
            Surface.ROTATION_0 -> Offset(x, y)
            Surface.ROTATION_90 -> Offset(-y, x)
            Surface.ROTATION_180 -> Offset(-x, -y)
            Surface.ROTATION_270 -> Offset(y, -x)
            else -> return null
        }
        val vertical = sqrt(up * up + z * z)
        // Pitch is undefined with a side edge pointing directly at the floor.
        if (vertical < 2f) {
            display = -1
            return Offset.Zero
        }
        val current = Offset(atan2(-right, vertical), atan2(up, z)) * 57.29578f
        val dt = (nanos - time) / 1_000_000_000f
        if (display == rotation && dt <= 0f) return null
        time = nanos
        if (display != rotation || dt > 1f) {
            display = rotation
            angles = current
            reference = current
            return Offset.Zero
        }
        // Keep the pitch continuous across the -180/+180 degree seam.
        val change = current - angles
        val delta = Offset(change.x, change.y - 360f * kotlin.math.round(change.y / 360f))
        angles += delta * (if (raw) 1f - exp(-dt / .12f) else 1f)
        // A new resting position becomes neutral gradually. Re-centre a large
        // change of grip sooner so returning the device doesn't cause a lurch.
        val drift = angles - reference
        val seconds = if (drift.getDistanceSquared() > 28f * 28f) 1.4f else 22f
        reference += drift * (1f - exp(-dt / seconds))
        val relative = angles - reference
        return Offset(gardenTravel(relative.x), gardenTravel(relative.y))
    }
}

// Exact integration of two equal low-pass stages. A changing sensor target
// preserves momentum and a constant target never overshoots, at 60 or 120 Hz.
internal class GardenDamping(initial: Offset = Offset.Zero) {
    private var first = initial
    var position = initial
        private set

    fun step(goal: Offset, seconds: Float): Offset {
        val t = seconds * 17f
        val decay = exp(-t)
        val lead = first - goal
        first = goal + lead * decay
        position = goal + (position - goal + lead * t) * decay
        if ((first - goal).getDistanceSquared() + (position - goal).getDistanceSquared() < 1e-6f) {
            position = goal
            first = goal
        }
        return position
    }
}

// Instrumentation only. A synthetic angle enters the same damping and layer
// transforms as a sensor sample. There is no exported intent or saved setting.
internal object GardenDebug {
    var request by mutableStateOf<Offset?>(null)
        private set
    var actual = Offset.Zero
        internal set
    val x get() = actual.x
    val y get() = actual.y

    fun pose(xDegrees: Float, yDegrees: Float) {
        if (BuildConfig.DEBUG) request = Offset(gardenTravel(xDegrees), gardenTravel(yDegrees))
    }

    fun clear() {
        if (BuildConfig.DEBUG) request = null
    }
}

private class GardenDriver(private val scope: CoroutineScope) {
    val position = mutableStateOf(Offset.Zero)
    private var goal = Offset.Zero
    private var frames: Job? = null

    private fun publish(value: Offset) {
        position.value = value
        if (BuildConfig.DEBUG) GardenDebug.actual = value
    }

    fun aim(value: Offset) {
        if (value == goal || value != Offset.Zero && (value - goal).getDistanceSquared() < .000016f) return
        goal = value
        if (frames?.isActive == true) return
        frames = scope.launch {
            val motion = GardenDamping(position.value)
            var last = withFrameNanos { it }
            while (motion.position != goal) {
                val now = withFrameNanos { it }
                publish(motion.step(goal, ((now - last) / 1_000_000_000f).coerceIn(0f, .05f)))
                last = now
            }
        }
    }

    fun stop(center: Boolean) {
        frames?.cancel()
        frames = null
        goal = if (center) Offset.Zero else position.value
        publish(goal)
    }
}

private fun observeGravity(view: View, driver: GardenDriver): (() -> Unit)? {
    val manager = view.context.getSystemService(SensorManager::class.java) ?: return null
    for (kind in intArrayOf(Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER)) {
        val sensor = manager.getDefaultSensor(kind) ?: continue
        val attitude = GardenAttitude(raw = kind == Sensor.TYPE_ACCELEROMETER)
        var active = true
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                if (!active) return
                val rotation = view.display?.rotation ?: return
                val v = event.values
                attitude.read(rotation, v[0], v[1], v[2], event.timestamp)?.let(driver::aim)
            }
        }
        val attached = try {
            manager.registerListener(listener, sensor, 33_333)
        } catch (_: SecurityException) {
            false
        }
        if (attached) return {
            active = false
            manager.unregisterListener(listener)
        }
    }
    return null
}

@Composable
internal fun rememberGardenTilt(enabled: Boolean): State<Offset> {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val driver = remember(scope) { GardenDriver(scope) }
    if (enabled) {
        val forced = if (BuildConfig.DEBUG) GardenDebug.request else null
        DisposableEffect(driver) { onDispose { driver.stop(center = true) } }
        // Stop sampling on the lifecycle callback itself. In particular, a
        // screen lock need not produce one final frame or recomposition.
        LifecycleResumeEffect(view, forced) {
            driver.aim(forced ?: Offset.Zero)
            val detach = if (forced == null) observeGravity(view, driver) else null
            onPauseOrDispose {
                detach?.invoke()
                driver.stop(center = false)
            }
        }
    }
    return driver.position
}
