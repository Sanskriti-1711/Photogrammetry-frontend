package com.arphoto.capture

import com.arphoto.capture.measurement.TapProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TapProjectionTest {

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 1e-3f) {
        assertEquals(expected.toDouble(), actual.toDouble(), tolerance.toDouble())
    }

    @Test
    fun centreTapMapsToImageCentreForEveryRotation() {
        for (rotation in intArrayOf(0, 90, 180, 270)) {
            val norm = TapProjection.displayToImageNorm(
                screenX = 500f,
                screenY = 1000f,
                viewWidth = 1000f,
                viewHeight = 2000f,
                bitmapWidth = 800f,
                bitmapHeight = 600f,
                rotationDegrees = rotation
            )
            assertClose(0.5f, norm[0])
            assertClose(0.5f, norm[1])
        }
    }

    @Test
    fun cropOffsetsAreUndoneForACroppedPreview() {
        // 1000x2000 view showing a 500x500 bitmap: scale 4, 2000 px tall, so
        // 500 px of width are cropped away on each side.
        val norm = TapProjection.displayToImageNorm(
            screenX = 500f,
            screenY = 1000f,
            viewWidth = 1000f,
            viewHeight = 2000f,
            bitmapWidth = 500f,
            bitmapHeight = 500f,
            rotationDegrees = 0
        )
        assertClose(0.5f, norm[0])
        assertClose(0.5f, norm[1])
    }

    @Test
    fun displayToImageNormRoundTrips() {
        for (rotation in intArrayOf(0, 90, 180, 270)) {
            for (u in listOf(0.1f, 0.35f, 0.5f, 0.8f)) {
                for (v in listOf(0.15f, 0.5f, 0.9f)) {
                    val screen = TapProjection.imageNormToDisplay(
                        u = u,
                        v = v,
                        viewWidth = 1080f,
                        viewHeight = 2400f,
                        bitmapWidth = 720f,
                        bitmapHeight = 960f,
                        rotationDegrees = rotation
                    )
                    val back = TapProjection.displayToImageNorm(
                        screenX = screen[0],
                        screenY = screen[1],
                        viewWidth = 1080f,
                        viewHeight = 2400f,
                        bitmapWidth = 720f,
                        bitmapHeight = 960f,
                        rotationDegrees = rotation
                    )
                    assertClose(u, back[0], 1e-2f)
                    assertClose(v, back[1], 1e-2f)
                }
            }
        }
    }

    @Test
    fun pointStraightAheadProjectsToThePrincipalPoint() {
        val identity = FloatArray(16).also {
            it[0] = 1f
            it[5] = 1f
            it[10] = 1f
            it[15] = 1f
        }
        val intrinsics = floatArrayOf(1000f, 1000f, 500f, 500f)

        val norm = TapProjection.projectToImageNorm(
            x = 0f, y = 0f, z = -2f,
            pose = identity,
            intrinsics = intrinsics,
            imageWidth = 1000,
            imageHeight = 1000
        )
        assertNotNull(norm)
        assertClose(0.5f, norm!![0])
        assertClose(0.5f, norm[1])

        // One metre right and one metre up at 2 m sits in the top-right corner.
        val corner = TapProjection.projectToImageNorm(
            x = 1f, y = 1f, z = -2f,
            pose = identity,
            intrinsics = intrinsics,
            imageWidth = 1000,
            imageHeight = 1000
        )
        assertNotNull(corner)
        assertClose(1f, corner!![0])
        assertClose(0f, corner[1])
    }

    @Test
    fun pointBehindTheCameraIsRejected() {
        val identity = FloatArray(16).also {
            it[0] = 1f
            it[5] = 1f
            it[10] = 1f
            it[15] = 1f
        }
        val behind = TapProjection.projectToImageNorm(
            x = 0f, y = 0f, z = 1f,
            pose = identity,
            intrinsics = floatArrayOf(1000f, 1000f, 500f, 500f),
            imageWidth = 1000,
            imageHeight = 1000
        )
        assertNull(behind)
    }

    @Test
    fun tapsCloserThanFiveCentimetresAreTreatedAsTheSamePoint() {
        val first = com.arphoto.capture.data.TapPoint(0, 0f, 0f, 0f, "DEPTH_POINT")
        val close = com.arphoto.capture.data.TapPoint(1, 0.03f, 0f, 0f, "DEPTH_POINT")
        val far = com.arphoto.capture.data.TapPoint(2, 0.2f, 0f, 0f, "DEPTH_POINT")
        assertTrue(first.distanceTo(close) < 0.05f)
        assertTrue(first.distanceTo(far) > 0.05f)
    }
}
