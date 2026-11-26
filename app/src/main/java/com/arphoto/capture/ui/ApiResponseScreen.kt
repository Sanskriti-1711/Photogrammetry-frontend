package com.arphoto.capture.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
fun ApiResponseScreen(
    title: String,
    payload: String,
    onBackClick: () -> Unit
) {
    val previewBitmap = remember(payload) { extractDetectionPreviewBitmap(payload) }
    val payloadForDisplay = remember(payload) { sanitizePayload(payload) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text(
            text = "$title Result",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(16.dp))

        if (previewBitmap != null) {
            Text(
                text = "Detected Object Preview",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Image(
                bitmap = previewBitmap.asImageBitmap(),
                contentDescription = "Detected object preview",
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp),
                contentScale = ContentScale.Crop
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        OutlinedTextField(
            value = payloadForDisplay,
            onValueChange = {},
            modifier = Modifier
                .fillMaxWidth()
                .height(420.dp),
            readOnly = true,
            label = { Text("Backend JSON") },
            textStyle = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace
            )
        )

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = onBackClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Back to Capture")
        }
    }
}

private fun extractDetectionPreviewBitmap(payload: String): Bitmap? {
    return runCatching {
        val json = JSONObject(payload)
        val b64 = json.optString("detection_preview_jpeg_base64")
        if (b64.isNullOrBlank()) return null
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}

private fun sanitizePayload(payload: String): String {
    return runCatching {
        val json = JSONObject(payload)
        if (json.has("detection_preview_jpeg_base64")) {
            json.put("detection_preview_jpeg_base64", "<omitted>")
        }
        json.toString(2)
    }.getOrElse { payload }
}
