package com.arphoto.capture.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.arphoto.capture.data.PreviewFrame
import com.arphoto.capture.data.TapPoint
import com.arphoto.capture.measurement.TapProjection
import com.arphoto.capture.quality.PathSummary
import kotlin.math.hypot

private val MarkerColor = Color(0xFF4CD964)

/**
 * Draws the tapped points where they are in the world, plus the straight-line
 * distance between the first two when that is the measurement (2-tap modes).
 * Three-tap modes are fitted by the backend (a rim circle, an opening), so the
 * A-B distance is not the answer and is not shown. Markers are reprojected
 * every preview frame, so they stay on the surface while the phone moves.
 */
@Composable
fun TapMeasureOverlay(
    previewFrame: PreviewFrame?,
    taps: List<TapPoint>,
    summary: PathSummary? = null,
    modifier: Modifier = Modifier
) {
    if (previewFrame == null || taps.isEmpty()) return

    val textMeasurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = Color.White, fontSize = 13.sp)
    val valueStyle = TextStyle(color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)

    // The Canvas draws nothing readable to a screen reader, so the state is
    // exposed as one description instead.
    // World coordinates are metres, so the camera-to-point length is how far
    // the tapped surface is. A tap that lands behind what is being measured
    // (glass, a lit rim, the far side of a hole) reads visibly too far.
    fun cameraDistance(point: TapPoint): Float {
        val dx = point.x - previewFrame.pose[12]
        val dy = point.y - previewFrame.pose[13]
        val dz = point.z - previewFrame.pose[14]
        return hypot(hypot(dx, dy), dz)
    }

    val description = if (taps.size == 2) {
        "Measurement overlay: ${taps.size} points, " +
            "%.2f metres straight line".format(taps[0].distanceTo(taps[1]))
    } else {
        "Measurement overlay: ${taps.size} point${if (taps.size == 1) "" else "s"}"
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .semantics { contentDescription = description }
    ) {
        fun toScreen(point: TapPoint): Offset? {
            val norm = TapProjection.projectToImageNorm(
                x = point.x,
                y = point.y,
                z = point.z,
                pose = previewFrame.pose,
                intrinsics = previewFrame.intrinsics,
                imageWidth = previewFrame.imageWidth,
                imageHeight = previewFrame.imageHeight
            ) ?: return null

            val display = TapProjection.imageNormToDisplay(
                u = norm[0],
                v = norm[1],
                viewWidth = size.width,
                viewHeight = size.height,
                bitmapWidth = previewFrame.bitmap.width.toFloat(),
                bitmapHeight = previewFrame.bitmap.height.toFloat(),
                rotationDegrees = TapProjection.PREVIEW_ROTATION_DEGREES
            )
            return Offset(display[0], display[1])
        }

        val screenPoints = taps.map { toScreen(it) }

        // A 3-tap mode is measured by the backend fit, so A-B is not the value.
        if (taps.size == 2) {
            val a = screenPoints[0]
            val b = screenPoints[1]
            if (a != null && b != null) {
                drawLine(color = MarkerColor, start = a, end = b, strokeWidth = 4f)

                val distance = taps[0].distanceTo(taps[1])
                val text = if (summary != null) {
                    "%.2f m \u00b1 %.2f m straight-line".format(distance, summary.uncertaintyM)
                } else {
                    "%.2f m straight-line".format(distance)
                }
                val layout = textMeasurer.measure(text, valueStyle)
                val mid = Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
                val topLeft = Offset(
                    mid.x - layout.size.width / 2f,
                    mid.y - layout.size.height / 2f
                )
                drawRect(
                    color = Color.Black.copy(alpha = 0.55f),
                    topLeft = Offset(topLeft.x - 6f, topLeft.y - 4f),
                    size = Size(layout.size.width + 12f, layout.size.height + 8f)
                )
                drawText(layout, topLeft = topLeft)
            }
        }

        screenPoints.forEachIndexed { index, point ->
            if (point == null) return@forEachIndexed
            drawCircle(color = MarkerColor, radius = 10f, center = point)
            drawCircle(color = Color.White, radius = 10f, center = point, style = Stroke(width = 2f))

            val label = "%s  %.2f m".format(taps[index].label, cameraDistance(taps[index]))
            val layout = textMeasurer.measure(label, labelStyle)
            drawText(
                layout,
                topLeft = Offset(point.x + 14f, point.y - layout.size.height / 2f)
            )
        }
    }
}
