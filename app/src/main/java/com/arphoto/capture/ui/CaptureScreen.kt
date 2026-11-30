package com.arphoto.capture.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arphoto.capture.data.AssetCategory
import com.arphoto.capture.measurement.TapRoles
import com.arphoto.capture.quality.QualityReport
import com.arphoto.capture.viewmodel.CaptureUiState
import com.arphoto.capture.viewmodel.CaptureViewModel
import com.arphoto.capture.viewmodel.UploadState

@Composable
fun CaptureScreen(
    viewModel: CaptureViewModel = viewModel(),
    onProcessClick: () -> Unit,
    onClassifyClick: () -> Unit,
    onReconstructClick: () -> Unit,
    onPoseSanityClick: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val selectedCategory by viewModel.selectedCategory.collectAsState()
    val frameCount by viewModel.frameCount.collectAsState()
    val isCapturing by viewModel.isCapturing.collectAsState()
    val trackingState by viewModel.trackingState.collectAsState()
    val uploadState by viewModel.uploadState.collectAsState()
    val previewFrame by viewModel.previewFrame.collectAsState()
    val taps by viewModel.taps.collectAsState()
    val tapMode by viewModel.tapMode.collectAsState()
    val tapMessage by viewModel.tapMessage.collectAsState()
    val quality by viewModel.quality.collectAsState()
    val pathWarning by viewModel.pathWarning.collectAsState()
    val pathSummary by viewModel.pathSummary.collectAsState()
    val arCoreError by viewModel.arCoreError.collectAsState()
    val arCoreAvailable by viewModel.arCoreAvailable.collectAsState()
    val torchOn by viewModel.torchOn.collectAsState()
    val flashAvailable = viewModel.flashAvailable

    // The reserved points of the chosen measurement: A, B, C as named slots.
    val slots = TapRoles.slotsFor(selectedCategory, tapMode)
    val filled = minOf(taps.size, slots?.size ?: 0)

    LaunchedEffect(Unit) {
        viewModel.initializeARCore()
    }

    // Continuously update tracking/preview and capture frames when recording.
    LaunchedEffect(Unit) {
        while (true) {
            viewModel.processFrame()
            kotlinx.coroutines.delay(100)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // ---- Camera layer: full bleed, nothing drawn on top of it but markers.
        if (!arCoreAvailable) {
            CameraFallbackPreview(modifier = Modifier.fillMaxSize())
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text(
                        text = "ARCore is not available on this device. Preview only.",
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else if (previewFrame != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        // One tap places one point. A double tap used to be
                        // required, but on a hand-held phone the second tap
                        // usually lands outside the double-tap slop and is
                        // silently dropped, so the operator could only ever
                        // place one of the three rim points.
                        detectTapGestures(
                            onTap = { offset ->
                                viewModel.addTap(offset.x, offset.y, size.width, size.height)
                            }
                        )
                    }
            ) {
                Image(
                    bitmap = previewFrame!!.bitmap.asImageBitmap(),
                    contentDescription = "AR camera preview",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )

                TapMeasureOverlay(
                    previewFrame = previewFrame,
                    taps = taps,
                    summary = pathSummary,
                    modifier = Modifier.fillMaxSize()
                )
            }
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Starting the camera...",
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall
                )
            }
        }

        // ---- Chrome: a header and a control bar, so the middle of the frame
        // stays clear for aiming and for the tap markers.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp)
                .padding(top = 8.dp, bottom = 12.dp)
        ) {
            CaptureHeader(
                selectedCategory = selectedCategory,
                onCategorySelected = { viewModel.selectCategory(it) },
                showCategories = !isCapturing,
                torchOn = torchOn,
                flashAvailable = flashAvailable,
                onToggleTorch = { viewModel.toggleTorch() },
                quality = quality
            )

            if (!isCapturing) {
                Spacer(modifier = Modifier.height(6.dp))
                MeasurementModes(
                    modes = TapRoles.modesFor(selectedCategory),
                    selected = tapMode,
                    onSelect = { viewModel.selectTapMode(it) }
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            if (taps.isNotEmpty() && slots != null) {
                TapActions(
                    label = if (filled >= slots.size) {
                        "${slots.size}/${slots.size} ${slots.last().name}"
                    } else {
                        "$filled/${slots.size} ${slots[filled - 1].name}"
                    },
                    onUndo = { viewModel.undoLastTap() },
                    onClear = { viewModel.clearTaps() }
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            // The next reserved point, in its own words, while the capture runs.
            if (isCapturing && slots != null && filled < slots.size) {
                HintPill("${filled + 1} of ${slots.size}: ${slots[filled].instruction}")
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (pathWarning.isNotBlank()) {
                HintPill(pathWarning, accent = Color(0xFFFFB74D))
                Spacer(modifier = Modifier.height(8.dp))
            }

            val errorMessage = when (val state = uiState) {
                is CaptureUiState.Error -> state.message
                else -> (uploadState as? UploadState.Error)?.message
            }
            val infoMessage = tapMessage.ifBlank { arCoreError }
            when {
                !errorMessage.isNullOrBlank() -> {
                    MessageBanner(errorMessage, isError = true)
                    Spacer(modifier = Modifier.height(8.dp))
                }
                infoMessage.isNotBlank() -> {
                    MessageBanner(infoMessage, isError = false)
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            CaptureControls(
                isCapturing = isCapturing,
                frameCount = frameCount,
                trackingState = trackingState,
                arCaptureEnabled = arCoreAvailable,
                onToggleCapture = { viewModel.toggleCapture() },
                onProcess = onProcessClick,
                onClassify = onClassifyClick,
                onReconstruct = onReconstructClick,
                onPoseSanity = onPoseSanityClick,
                showActionButtons = uiState is CaptureUiState.ReadyToUpload,
                isBusy = uploadState is UploadState.Uploading,
                busyOperation = (uploadState as? UploadState.Uploading)?.operation
            )
        }
    }
}

/**
 * Category chips, the torch toggle and the quality chip in one block at the
 * top. The torch sits at the end of the same row as the categories so it is
 * always in the same place instead of floating over the scene.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CaptureHeader(
    selectedCategory: AssetCategory,
    onCategorySelected: (AssetCategory) -> Unit,
    showCategories: Boolean,
    torchOn: Boolean,
    flashAvailable: Boolean,
    onToggleTorch: () -> Unit,
    quality: QualityReport
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showCategories) {
                    CategorySelector(
                        selectedCategory = selectedCategory,
                        onCategorySelected = onCategorySelected,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Text(
                        text = selectedCategory.getDisplayName(),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                FilterChip(
                    selected = torchOn,
                    onClick = onToggleTorch,
                    enabled = flashAvailable || torchOn,
                    label = { Text(if (torchOn) "Light on" else "Light off") },
                    shape = RoundedCornerShape(50)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            QualityChip(quality)
        }
    }
}

/**
 * Which measurement the reserved points belong to - manhole diameter or depth,
 * trench length or section. Picking it up front fixes how many points exist and
 * what each one is, so nothing is guessed from a tap count afterwards.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MeasurementModes(
    modes: List<String>,
    selected: String,
    onSelect: (String) -> Unit
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        modes.forEach { mode ->
            FilterChip(
                selected = mode == selected,
                onClick = { onSelect(mode) },
                label = {
                    Text(
                        text = TapRoles.modeLabel(mode),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                shape = RoundedCornerShape(50)
            )
        }
    }
}

/** Point count with undo and clear, for the measurement in progress. */
@Composable
private fun TapActions(
    label: String,
    onUndo: () -> Unit,
    onClear: () -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(50)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
        OutlinedButton(
            onClick = onUndo,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text("Undo")
        }
        OutlinedButton(
            onClick = onClear,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text("Clear")
        }
    }
}

/** Small guidance pill over the camera, legible against any scene. */
@Composable
private fun HintPill(text: String, accent: Color = Color.White) {
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        shape = RoundedCornerShape(50)
    ) {
        Text(
            text = text,
            color = accent,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

/** One message at a time: tap rejections and errors never stack up. */
@Composable
private fun MessageBanner(text: String, isError: Boolean) {
    val container = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val content = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(12.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}
