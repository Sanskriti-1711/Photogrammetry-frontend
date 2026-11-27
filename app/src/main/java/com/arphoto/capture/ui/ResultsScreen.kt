package com.arphoto.capture.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.arphoto.capture.data.MeasurementResult

@Composable
fun ResultsScreen(
    result: MeasurementResult,
    onBackClick: () -> Unit
) {
    val previewBitmap = remember(result.detectionPreviewJpegBase64) {
        decodePreviewBitmap(result.detectionPreviewJpegBase64)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text(
            text = "Measurement Results",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 16.dp)
        )

        // Category
        ResultCard(
            title = "Asset Category",
            value = result.category.uppercase()
        )

        if (previewBitmap != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Detected Boundary Preview",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Image(
                    bitmap = previewBitmap.asImageBitmap(),
                    contentDescription = "Detected boundary preview",
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                    contentScale = ContentScale.Crop
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        val detected = result.detected
        if (detected != null) {
            ResultCard(
                title = "Detection",
                value = if (detected) "DETECTED" else "NOT DETECTED",
                isHighlight = detected
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (!result.message.isNullOrBlank()) {
            ResultCard(
                title = "Status",
                value = result.message
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (result.roiMatchScore != null) {
            ResultCard(
                title = "ROI Match Score",
                value = "%.2f".format(result.roiMatchScore)
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (result.measuredBy == "taps") {
            ResultCard(
                title = "Measured from ${result.tapCount ?: 0} taps",
                value = (result.tapMode ?: "").uppercase(),
                isHighlight = true
            )
            Spacer(modifier = Modifier.height(8.dp))

            if (result.snapState == "rejected") {
                ResultCard(
                    title = "Snapping rejected",
                    value = "using your taps (moved %.2f m)".format(result.snapDeltaM ?: 0.0)
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        val flags = result.flags
        if (!flags.isNullOrEmpty()) {
            ResultCard(
                title = "Warnings",
                value = flags.joinToString(", ")
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Measurements based on category
        when (result.category.lowercase()) {
            "trench" -> {
                if (result.lengthM != null) {
                    ResultCard(
                        title = "Length",
                        value = "%.2f m".format(result.lengthM)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                ResultCard(
                    title = "Depth",
                    value = "${result.depthM?.let { "%.2f m".format(it) } ?: "N/A"}"
                )
                Spacer(modifier = Modifier.height(8.dp))
                ResultCard(
                    title = "Width",
                    value = "${result.widthM?.let { "%.2f m".format(it) } ?: "N/A"}"
                )
            }
            "manhole" -> {
                ResultCard(
                    title = "Diameter",
                    value = "${result.diameterM?.let { "%.2f m".format(it) } ?: "N/A"}"
                )
                Spacer(modifier = Modifier.height(8.dp))
                ResultCard(
                    title = "Depth",
                    value = "${result.depthM?.let { "%.2f m".format(it) } ?: "N/A"}"
                )
            }
            "duct" -> {
                ResultCard(
                    title = "Diameter",
                    value = "${result.diameterM?.let { "%.2f m".format(it) } ?: "N/A"}"
                )
                Spacer(modifier = Modifier.height(8.dp))
                ResultCard(
                    title = "Length",
                    value = "${result.lengthM?.let { "%.2f m".format(it) } ?: "N/A"}"
                )
            }
            "handhole" -> {
                ResultCard(
                    title = "Length",
                    value = "${result.lM?.let { "%.2f m".format(it) } ?: "N/A"}"
                )
                Spacer(modifier = Modifier.height(8.dp))
                ResultCard(
                    title = "Width",
                    value = "${result.wM?.let { "%.2f m".format(it) } ?: "N/A"}"
                )
                Spacer(modifier = Modifier.height(8.dp))
                ResultCard(
                    title = "Height",
                    value = "${result.hM?.let { "%.2f m".format(it) } ?: "N/A"}"
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Confidence
        ResultCard(
            title = "Confidence",
            value = result.confidence.uppercase(),
            isHighlight = result.confidence == "high"
        )

        Spacer(modifier = Modifier.height(8.dp))

        // Point count
        ResultCard(
            title = "Point Count",
            value = result.pointCount.toString()
        )

        Spacer(modifier = Modifier.height(24.dp))

        // Back button
        Button(
            onClick = onBackClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            Text(
                text = "Capture Another",
                style = MaterialTheme.typography.titleMedium
            )
        }
    }
}

private fun decodePreviewBitmap(b64: String?): Bitmap? {
    if (b64.isNullOrBlank()) return null
    return runCatching {
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}

@Composable
fun ResultCard(
    title: String,
    value: String,
    isHighlight: Boolean = false
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isHighlight)
                MaterialTheme.colorScheme.primaryContainer
            else
                MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
