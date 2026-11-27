package com.arphoto.capture.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Bottom bar for the capture screen. One primary action at a time: start or
 * stop the capture, then process what was captured. Classify, reconstruct and
 * the pose check are secondary and stay as quiet text buttons.
 */
@Composable
fun CaptureControls(
    isCapturing: Boolean,
    frameCount: Int,
    trackingState: String,
    arCaptureEnabled: Boolean,
    onToggleCapture: () -> Unit,
    onProcess: () -> Unit,
    onClassify: () -> Unit,
    onReconstruct: () -> Unit,
    onPoseSanity: () -> Unit,
    showActionButtons: Boolean,
    isBusy: Boolean,
    busyOperation: String?,
    modifier: Modifier = Modifier
) {
    var showTools by rememberSaveable { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (frameCount == 1) "1 frame" else "$frameCount frames",
                    style = MaterialTheme.typography.titleMedium
                )
                TrackingPill(trackingState)
            }

            Spacer(modifier = Modifier.height(12.dp))

            Button(
                onClick = onToggleCapture,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                enabled = !isBusy && (arCaptureEnabled || isCapturing),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isCapturing) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            ) {
                Text(
                    text = when {
                        isCapturing -> "Stop Capture"
                        !arCaptureEnabled -> "AR Capture Unavailable"
                        else -> "Start Capture"
                    },
                    style = MaterialTheme.typography.titleMedium
                )
            }

            if (isBusy) {
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "${busyOperation ?: "Upload"} in progress...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (showActionButtons) {
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onProcess,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary,
                        contentColor = MaterialTheme.colorScheme.onSecondary
                    )
                ) {
                    Text(
                        text = "Process + Measure",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                // Developer tools stay out of the field flow until asked for.
                TextButton(onClick = { showTools = !showTools }) {
                    Text(if (showTools) "Hide tools" else "More tools")
                }
                if (showTools) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        TextButton(onClick = onClassify, enabled = !isBusy) {
                            Text("Classify")
                        }
                        TextButton(onClick = onReconstruct, enabled = !isBusy) {
                            Text("Reconstruct")
                        }
                        TextButton(onClick = onPoseSanity, enabled = !isBusy) {
                            Text("Pose check")
                        }
                    }
                }
            }
        }
    }
}

/** Tracking state as a small dot and a word, instead of a wide banner. */
@Composable
private fun TrackingPill(trackingState: String) {
    val tracking = trackingState == "TRACKING"
    val container = if (tracking) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.errorContainer
    }
    val content = if (tracking) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onErrorContainer
    }
    val label = if (tracking) {
        "Tracking"
    } else {
        trackingState.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
    }

    Surface(
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(50)
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = 180.dp)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Spacer(
                modifier = Modifier
                    .size(6.dp)
                    .background(content, CircleShape)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
