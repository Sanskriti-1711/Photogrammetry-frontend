package com.arphoto.capture

import com.arphoto.capture.data.TapPoint
import com.arphoto.capture.quality.CaptureQuality
import com.arphoto.capture.quality.PathMonitor
import com.arphoto.capture.quality.QualityLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityGuardTest {

    private fun flat(value: Float, width: Int = 40, height: Int = 40) =
        FloatArray(width * height) { value }

    @Test
    fun darkViewWarnsButStillAllowsATap() {
        val report = CaptureQuality.fromLuma(flat(6f), 40, 40)
        assertEquals(QualityLevel.WARN, report.level)
        assertTrue(report.message.contains("Dark scene"))
        assertTrue(report.canTap)
    }

    @Test
    fun blownHighlightsAreBlocked() {
        val report = CaptureQuality.fromLuma(flat(250f), 40, 40)
        assertEquals(QualityLevel.BLOCK, report.level)
        assertTrue(report.message.contains("glare"))
    }

    @Test
    fun flatFeaturelessViewWarns() {
        val report = CaptureQuality.fromLuma(flat(128f), 40, 40)
        assertEquals(QualityLevel.WARN, report.level)
        assertTrue(report.message.contains("Flat"))
    }

    @Test
    fun texturedViewIsOk() {
        val width = 40
        val height = 40
        val luma = FloatArray(width * height) { index ->
            val x = index % width
            val y = index / width
            if ((x / 4 + y / 4) % 2 == 0) 140f else 190f
        }
        val report = CaptureQuality.fromLuma(luma, width, height, depthValidFraction = 0.8f)
        assertEquals(QualityLevel.OK, report.level)
        assertEquals("OK to measure", report.message)
    }

    @Test
    fun weakDepthWarnsButStillAllowsATap() {
        val width = 40
        val height = 40
        val luma = FloatArray(width * height) { index ->
            if (((index % width) / 4 + (index / width) / 4) % 2 == 0) 140f else 190f
        }
        val report = CaptureQuality.fromLuma(luma, width, height, depthValidFraction = 0.05f)
        assertEquals(QualityLevel.WARN, report.level)
        assertTrue(report.message.contains("Depth"))
        assertTrue(report.canTap)
    }

    @Test
    fun darkPitStillAllowsATap() {
        val report = CaptureQuality.fromLuma(flat(6f), 40, 40, depthValidFraction = 0.05f)
        assertEquals(QualityLevel.WARN, report.level)
        assertTrue(report.canTap)
    }

    @Test
    fun blurIsMeasuredAgainstTheRunningBaseline() {
        val width = 40
        val height = 40
        val sharp = FloatArray(width * height) { index ->
            if (((index % width) / 4 + (index / width) / 4) % 2 == 0) 140f else 190f
        }
        val baseline = CaptureQuality.fromLuma(sharp, width, height).sharpness
        assertTrue(baseline > 0f)

        val blurred = CaptureQuality.fromLuma(
            sharp,
            width,
            height,
            sharpnessBaseline = baseline * 3f
        )
        assertEquals(QualityLevel.WARN, blurred.level)
        assertTrue(blurred.message.contains("blurry"))
    }

    @Test
    fun depthFractionCountsOnlyUsableSamples() {
        val depth = shortArrayOf(0, 50, 1500, 9000, 12000)
        // 50 mm and 12000 mm are outside 0.1-10 m; 1500 and 9000 are inside; 0 is invalid.
        assertEquals(0.4f, CaptureQuality.depthValidFraction(depth), 0.001f)
    }

    private fun walk(monitor: PathMonitor, from: Float, to: Float, steps: Int, lateral: Float = 0f) {
        val stepSize = (to - from) / steps
        var timestamp = 0L
        for (i in 0..steps) {
            val z = from + stepSize * i
            monitor.update(lateral * (i.toFloat() / steps), 0f, z, timestamp, tracking = true)
            timestamp += 100_000_000L
        }
    }

    @Test
    fun straightWalkHasNoWarnings() {
        val monitor = PathMonitor()
        walk(monitor, 0f, 2f, steps = 20)
        val summary = monitor.close(
            TapPoint(0, 0f, 0f, 0f, "DEPTH_POINT"),
            TapPoint(1, 0f, 0f, 2f, "DEPTH_POINT")
        )
        assertEquals(2f, summary.straightDistanceM, 0.001f)
        assertEquals(1f, summary.pathRatio, 0.05f)
        assertTrue(summary.maxLateralOffsetM < 0.05f)
        assertTrue(summary.warnings.isEmpty())
    }

    @Test
    fun walkingOffTheLineIsReported() {
        val monitor = PathMonitor()
        walk(monitor, 0f, 2f, steps = 20, lateral = 0.9f)
        val summary = monitor.close(
            TapPoint(0, 0f, 0f, 0f, "DEPTH_POINT"),
            TapPoint(1, 0f, 0f, 2f, "DEPTH_POINT")
        )
        assertTrue(summary.maxLateralOffsetM > 0.5f)
        assertTrue(summary.warnings.any { it.contains("off the line") })
    }

    @Test
    fun trackingLossMarksTheLengthUnverified() {
        val monitor = PathMonitor()
        walk(monitor, 0f, 1f, steps = 10)
        val live = monitor.update(0f, 0f, 1.1f, 2_000_000_000L, tracking = false)
        assertNotNull(live)
        assertTrue(live!!.contains("Tracking lost"))

        val summary = monitor.close(
            TapPoint(0, 0f, 0f, 0f, "DEPTH_POINT"),
            TapPoint(1, 0f, 0f, 1f, "DEPTH_POINT")
        )
        assertEquals(1, summary.trackingLosses)
        assertTrue(summary.warnings.any { it.contains("unverified") })
    }

    @Test
    fun walkingFastIsReportedLive() {
        val monitor = PathMonitor()
        monitor.update(0f, 0f, 0f, 0L, tracking = true)
        val warning = monitor.update(0f, 0f, 0.5f, 100_000_000L, tracking = true)
        assertNotNull(warning)
        assertTrue(warning!!.contains("Slow down"))
    }
}
