package dev.riichi.table

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GardenTiltTest {
    @Test fun naturalPortraitAndLandscapeAgreeInBothDirections() {
        // Device-axis samples for the same physical tilt in all four rotations.
        val samples = listOf(Offset(-1.31f, 1.03f), Offset(1.03f, 1.31f),
            Offset(1.31f, -1.03f), Offset(-1.03f, -1.31f))
        for ((rotation, sample) in samples.withIndex()) {
            val attitude = GardenAttitude(raw = false)
            assertEquals(Offset.Zero, attitude.read(rotation, 0f, 0f, 9.81f, 0L))
            val one = attitude.read(rotation, sample.x, sample.y, 9.66f, 33_000_000L)!!
            assertTrue("rotation $rotation $one", one.x > .55f && one.y > .45f)
            val other = attitude.read(rotation, -sample.x, -sample.y, 9.66f, 66_000_000L)!!
            assertTrue("rotation $rotation $other", other.x < -.55f && other.y < -.45f)
        }
    }

    @Test fun uprightGripUsesDepthAndRecalibratesAfterRotationOrPause() {
        val grip = GardenAttitude(raw = false)
        assertEquals(Offset.Zero, grip.read(0, 0f, 9.81f, 0f, 0L))
        val down = grip.read(0, 0f, 9.73f, -1.37f, 33_000_000L)!!
        assertEquals(0f, down.x, 0f)
        assertTrue(down.y in 0.60f..0.68f)
        assertEquals(Offset.Zero, grip.read(2, 1f, -9.67f, .4f, 66_000_000L))
        assertEquals(Offset.Zero, grip.read(2, 0f, 0f, 9.81f, 2_000_000_000L))
    }

    @Test fun ignoresJoltsAndTremorAndSettlesAtANewRestingAngle() {
        val grip = GardenAttitude(raw = true)
        assertNull(grip.read(0, 0f, 0f, 0f, 0L))
        assertNull(grip.read(0, Float.NaN, 1f, 0f, 0L))
        assertNull(grip.read(0, 15f, 5f, 1f, 0L))
        grip.read(0, 0f, 0f, 9.81f, 0L)
        assertEquals(Offset.Zero, grip.read(0, .06f, -.05f, 9.81f, 33_000_000L))
        assertTrue(grip.read(0, -1.35f, 0f, 9.7f, 66_000_000L)!!.x < .2f)
        var pose = Offset.Zero
        for (index in 1..900) {
            pose = grip.read(0, -1.35f, 0f, 9.7f, 66_000_000L + index * 50_000_000L)!!
            if (index == 20) assertTrue(pose.x > .55f)
        }
        assertTrue(pose.x in 0f..0.1f)
    }

    @Test fun pitchCrossingTheNegativeAxisTakesTheShortWay() {
        val grip = GardenAttitude(raw = false)
        grip.read(0, 0f, .17f, -9.8f, 0L)
        val small = grip.read(0, 0f, -.17f, -9.8f, 33_000_000L)!!
        assertTrue(small.y in 0.10f..0.20f)
        assertTrue(abs(gardenTravel(90f)) <= 1f)
        assertEquals(0f, gardenTravel(.48f), 0f)
    }

    @Test fun dampingIsContinuousBoundedAndIndependentOfRefreshRate() {
        val goal = Offset(gardenTravel(9f), gardenTravel(-7f))
        fun run(rate: Int): Offset {
            val motion = GardenDamping()
            repeat(rate / 5) {
                val before = motion.position
                val next = motion.step(goal, 1f / rate)
                assertTrue(next.x in before.x..goal.x && next.y in goal.y..before.y)
            }
            val after200ms = motion.position
            repeat(rate) { motion.step(goal, 1f / rate) }
            assertEquals(goal, motion.position)
            repeat(rate) { motion.step(-goal, 1f / rate) }
            assertEquals(-goal, motion.position)
            return after200ms
        }
        val normal = run(60)
        val fast = run(120)
        assertEquals(normal.x, fast.x, .00001f)
        assertEquals(normal.y, fast.y, .00001f)
    }

    @Test fun fullTiltKeepsAllFourPlanesCloseEvenAfterCropping() {
        val planes = GardenDepth.entries
        for ((far, near) in planes.zipWithNext()) {
            assertTrue(far.dx < near.dx && far.dy < near.dy)
        }
        val hills = GardenDepth.Hills
        val table = GardenDepth.Table
        for ((width, height) in listOf(2560 to 1600, 1024 to 768, 2712 to 1220)) {
            val scene = gardenCanvas(width, height)
            val dx = (table.dx - hills.dx) * scene.width / width
            val dy = (table.dy - hills.dy) * scene.height / height
            assertTrue("horizontal parallax at $width × $height: $dx", dx in 0.002f..0.005f)
            assertTrue("vertical parallax at $width × $height: $dy", dy in 0.002f..0.006f)
        }
    }

    @Test fun overscanCoversTheScreenAndOnlyTheDoorwayCanShowLeaves() {
        for ((width, height) in listOf(2560 to 1600, 1024 to 768, 2400 to 1080, 960 to 540)) {
            val scene = gardenCanvas(width, height)
            for (plane in GardenDepth.entries) {
                assertTrue((scene.width - width) / 2 > abs(plane.dx) * scene.width + 1)
                assertTrue((scene.height - height) / 2 > abs(plane.dy) * scene.height + 1)
            }
        }
        // Outermost edge and a conservative rectangle inside the transparent
        // cutout of home_frame, allowing for its slightly inclined threshold.
        val aperture = Rect(.423f, 0f, .764f, .59f)
        val opening = Rect(.427f, .001f, .758f, .568f)
        val door = GardenDepth.Door
        for (x in listOf(-1f, 1f)) for (y in listOf(-1f, 1f)) {
            fun relativeToDoor(rect: Rect, depth: GardenDepth) =
                rect.translate(Offset(x * (depth.dx - door.dx), y * (depth.dy - door.dy)))
            val exterior = relativeToDoor(gardenExterior, GardenDepth.Hills)
            val leaves = relativeToDoor(gardenLeaves, GardenDepth.Leaves)
            assertTrue(exterior.contains(aperture.topLeft) && exterior.contains(aperture.bottomRight))
            assertTrue(opening.contains(leaves.topLeft) && opening.contains(leaves.bottomRight))
        }
    }

    @Test fun leavesKeepFallingWithoutClippingAtTheDoorwayOrLoopBoundary() {
        for (leaf in gardenMaples) {
            assertEquals(leaf.progress(0f), leaf.progress(1f), .00001f)
            assertEquals(0f, leaf.alpha(0f), 0f)
            assertEquals(0f, leaf.alpha(1f), 0f)
        }
        for (frame in 0..3600) {
            var visible = false
            for (leaf in gardenMaples) {
                val progress = leaf.progress(frame / 3600f)
                val alpha = leaf.alpha(progress)
                if (alpha <= 0f) continue
                val center = leaf.center(progress)
                // Include the stem and all rotations of the blade.
                val r = leaf.radius * 1.22f
                val reach = Offset(r / 1.6f, r)
                assertTrue(gardenLeaves.contains(center - reach) && gardenLeaves.contains(center + reach))
                if (alpha > .55f && center.x in 0.49f..0.61f) visible = true
            }
            assertTrue("No leaf in the clear strip at frame $frame", visible)
        }
    }
}
