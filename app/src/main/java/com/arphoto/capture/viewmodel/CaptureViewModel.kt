package com.arphoto.capture.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.arphoto.capture.arcore.ARCoreManager
import com.arphoto.capture.arcore.DepthProcessor
import com.arphoto.capture.arcore.FrameExporter
import com.arphoto.capture.data.AssetCategory
import com.arphoto.capture.data.CaptureMetadata
import com.arphoto.capture.data.FrameMetadata
import com.arphoto.capture.data.MeasurementResult
import com.arphoto.capture.data.PreviewFrame
import com.arphoto.capture.data.TapPoint
import com.arphoto.capture.measurement.TapProjection
import com.google.ar.core.Frame
import com.google.gson.GsonBuilder
import com.arphoto.capture.network.UploadManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class CaptureViewModel(application: Application) : AndroidViewModel(application) {

    private val arCoreManager = ARCoreManager(application)
    private val frameExporter = FrameExporter(application)
    private val uploadManager = UploadManager()
    private val gson = GsonBuilder().setPrettyPrinting().create()

    private val _uiState = MutableStateFlow<CaptureUiState>(CaptureUiState.Idle)
    val uiState: StateFlow<CaptureUiState> = _uiState

    private val _selectedCategory = MutableStateFlow(AssetCategory.TRENCH)
    val selectedCategory: StateFlow<AssetCategory> = _selectedCategory

    private val _frameCount = MutableStateFlow(0)
    val frameCount: StateFlow<Int> = _frameCount

    private val _isCapturing = MutableStateFlow(false)
    val isCapturing: StateFlow<Boolean> = _isCapturing

    private val _uploadState = MutableStateFlow<UploadState>(UploadState.Idle)
    val uploadState: StateFlow<UploadState> = _uploadState

    private val _previewFrame = MutableStateFlow<PreviewFrame?>(null)
    val previewFrame: StateFlow<PreviewFrame?> = _previewFrame

    // Taps live outside clearCaptureData(): starting a new capture must not drop
    // the points the operator already placed (docs/tap-measurement-plan.md 5.1).
    private val _taps = MutableStateFlow<List<TapPoint>>(emptyList())
    val taps: StateFlow<List<TapPoint>> = _taps

    private val _tapMessage = MutableStateFlow("")
    val tapMessage: StateFlow<String> = _tapMessage

    private val capturedMetadata = mutableListOf<FrameMetadata>()
    private val rgbFiles = mutableListOf<File>()
    private val depthFiles = mutableListOf<File>()

    val trackingState = arCoreManager.trackingState
    val arCoreError = arCoreManager.errorMessage
    val arCoreAvailable = arCoreManager.isArCoreAvailable

    fun initializeARCore() {
        arCoreManager.initializeSession()
        if (arCoreManager.isArCoreAvailable.value) {
            try {
                arCoreManager.resume()
            } catch (e: Exception) {
                _uiState.value = CaptureUiState.Error(e.message ?: "ARCore resume failed")
                return
            }
        }
        _uiState.value = CaptureUiState.Ready
    }

    fun selectCategory(category: AssetCategory) {
        _selectedCategory.value = category
    }

    fun toggleCapture() {
        if (!_isCapturing.value && !arCoreManager.isArCoreAvailable.value) {
            _uiState.value = CaptureUiState.Error(
                "ARCore not detected. Standard camera preview is available, but AR capture is disabled."
            )
            return
        }

        _isCapturing.value = !_isCapturing.value

        if (!_isCapturing.value && capturedMetadata.isNotEmpty()) {
            // Stopped capturing - ready to upload
            _uiState.value = CaptureUiState.ReadyToUpload(
                frameCount = _frameCount.value,
                category = _selectedCategory.value
            )
        } else if (_isCapturing.value) {
            // Started capturing - clear previous data
            clearCaptureData()
            _uiState.value = CaptureUiState.Capturing
        }
    }

    suspend fun processFrame() {
        if (!arCoreManager.isArCoreAvailable.value) {
            return
        }

        val frame = arCoreManager.update() ?: return

        if (!_isCapturing.value) {
            val previewImage = arCoreManager.capturePreviewImage(frame) ?: return
            val preview = withContext(Dispatchers.Default) {
                frameExporter.previewBitmapFromImage(previewImage)
            }
            val imageWidth = previewImage.width
            val imageHeight = previewImage.height
            previewImage.close()
            val bitmap = normalizePreviewOrientation(preview)
            if (bitmap != null) {
                _previewFrame.value = PreviewFrame(
                    bitmap = bitmap,
                    pose = cameraPose(frame),
                    intrinsics = imageIntrinsics(frame),
                    imageWidth = imageWidth,
                    imageHeight = imageHeight,
                    timestamp = frame.timestamp
                )
            }
            return
        }

        val capturedFrame = arCoreManager.captureFrame(frame) ?: return
        val frameNum = _frameCount.value
        val rgbWidth = capturedFrame.rgbImage.width
        val rgbHeight = capturedFrame.rgbImage.height

        val rgbFile = withContext(Dispatchers.IO) {
            frameExporter.saveRgbImage(capturedFrame.rgbImage, frameNum)
        }
        val capturedBitmap = normalizePreviewOrientation(decodePreviewBitmap(rgbFile))
        if (capturedBitmap != null) {
            _previewFrame.value = PreviewFrame(
                bitmap = capturedBitmap,
                pose = capturedFrame.metadata.pose,
                intrinsics = capturedFrame.metadata.intrinsics,
                imageWidth = rgbWidth,
                imageHeight = rgbHeight,
                timestamp = capturedFrame.metadata.timestamp
            )
        }

        val depthFile = if (capturedFrame.depthImage != null) {
            val maskedDepth = DepthProcessor.applyConfidenceMask(
                capturedFrame.depthImage,
                frame
            )
            val alignedDepth = withContext(Dispatchers.Default) {
                DepthProcessor.resizeDepthNearest(
                    depthValues = maskedDepth,
                    srcWidth = capturedFrame.depthImage.width,
                    srcHeight = capturedFrame.depthImage.height,
                    dstWidth = rgbWidth,
                    dstHeight = rgbHeight
                )
            }
            withContext(Dispatchers.IO) {
                frameExporter.saveDepthImage(
                    alignedDepth,
                    rgbWidth,
                    rgbHeight,
                    frameNum
                )
            }
        } else {
            null
        }

        capturedMetadata.add(capturedFrame.metadata)
        rgbFiles.add(rgbFile)
        depthFile?.let { depthFiles.add(it) }

        capturedFrame.rgbImage.close()
        capturedFrame.depthImage?.close()
        _frameCount.value = frameNum + 1
    }

    /**
     * Place a tap at a screen position inside the preview box.
     *
     * The tap is mapped back to the camera image of the frame that is currently
     * displayed, hit-tested there, and rejected when there is no usable surface
     * or it is too close to the previous point.
     */
    fun addTap(screenX: Float, screenY: Float, viewWidth: Int, viewHeight: Int) {
        val frame = _previewFrame.value
        if (frame == null || viewWidth <= 0 || viewHeight <= 0) {
            _tapMessage.value = "No camera frame yet - aim at the asset"
            return
        }
        if (arCoreManager.trackingState.value != "TRACKING") {
            _tapMessage.value = "Hold still until tracking recovers"
            return
        }

        val norm = TapProjection.displayToImageNorm(
            screenX = screenX,
            screenY = screenY,
            viewWidth = viewWidth.toFloat(),
            viewHeight = viewHeight.toFloat(),
            bitmapWidth = frame.bitmap.width.toFloat(),
            bitmapHeight = frame.bitmap.height.toFloat(),
            rotationDegrees = TapProjection.PREVIEW_ROTATION_DEGREES
        )

        val hit = arCoreManager.hitTest(
            imageX = norm[0] * frame.imageWidth,
            imageY = norm[1] * frame.imageHeight
        )
        if (hit == null) {
            _tapMessage.value = "No depth here - aim at the surface, not the edge silhouette"
            return
        }

        val point = TapPoint(_taps.value.size, hit.x, hit.y, hit.z, hit.type)
        val previous = _taps.value.lastOrNull()
        if (previous != null && previous.distanceTo(point) < MIN_TAP_SEPARATION_M) {
            _tapMessage.value = "That is the same point - move to the next end"
            return
        }

        _taps.value = _taps.value + point
        _tapMessage.value = ""
        Log.d(
            TAG,
            "tap ${point.label} world=(${point.x}, ${point.y}, ${point.z}) " +
                "type=${point.hitType} screen=($screenX, $screenY)"
        )
    }

    fun undoLastTap() {
        _taps.value = _taps.value.dropLast(1)
        _tapMessage.value = ""
    }

    fun clearTaps() {
        _taps.value = emptyList()
        _tapMessage.value = ""
    }

    fun getCaptureData(): Triple<List<File>, List<File>, CaptureMetadata> {
        val metadata = CaptureMetadata(
            category = _selectedCategory.value.toApiString(),
            frames = capturedMetadata
        )
        return Triple(rgbFiles, depthFiles, metadata)
    }

    fun uploadCapture() {
        viewModelScope.launch {
            _uploadState.value = UploadState.Uploading("Process")

            val (rgbFiles, depthFiles, metadata) = getCaptureData()

            val result = uploadManager.uploadCapture(rgbFiles, depthFiles, metadata)

            result.fold(
                onSuccess = { measurementResult ->
                    _uploadState.value = UploadState.MeasurementSuccess(measurementResult)
                },
                onFailure = { error ->
                    _uploadState.value = UploadState.Error(error.message ?: "Upload failed")
                }
            )
        }
    }

    fun classifyCapture() {
        viewModelScope.launch {
            _uploadState.value = UploadState.Uploading("Classify")

            val (rgbFiles, depthFiles, metadata) = getCaptureData()
            val result = uploadManager.classifyCapture(rgbFiles, depthFiles, metadata)

            result.fold(
                onSuccess = { json ->
                    _uploadState.value = UploadState.JsonSuccess("Classify", gson.toJson(json))
                },
                onFailure = { error ->
                    _uploadState.value = UploadState.Error(error.message ?: "Classification failed")
                }
            )
        }
    }

    fun reconstructCapture() {
        viewModelScope.launch {
            _uploadState.value = UploadState.Uploading("Reconstruct")

            val (rgbFiles, depthFiles, metadata) = getCaptureData()
            val result = uploadManager.reconstructCapture(rgbFiles, depthFiles, metadata)

            result.fold(
                onSuccess = { json ->
                    _uploadState.value = UploadState.JsonSuccess("Reconstruct", gson.toJson(json))
                },
                onFailure = { error ->
                    _uploadState.value = UploadState.Error(error.message ?: "Reconstruction failed")
                }
            )
        }
    }

    fun poseSanity() {
        viewModelScope.launch {
            _uploadState.value = UploadState.Uploading("Pose Sanity")

            val (_, _, metadata) = getCaptureData()
            val result = uploadManager.poseSanity(metadata)

            result.fold(
                onSuccess = { json ->
                    _uploadState.value = UploadState.JsonSuccess("Pose Sanity", gson.toJson(json))
                },
                onFailure = { error ->
                    _uploadState.value = UploadState.Error(error.message ?: "Pose sanity failed")
                }
            )
        }
    }

    fun resetUploadState() {
        _uploadState.value = UploadState.Idle
    }

    private fun cameraPose(frame: Frame): FloatArray =
        FloatArray(16).also { frame.camera.pose.toMatrix(it, 0) }

    private fun imageIntrinsics(frame: Frame): FloatArray {
        val intrinsics = frame.camera.imageIntrinsics
        return floatArrayOf(
            intrinsics.focalLength[0],
            intrinsics.focalLength[1],
            intrinsics.principalPoint[0],
            intrinsics.principalPoint[1]
        )
    }

    private fun clearCaptureData() {
        capturedMetadata.clear()
        rgbFiles.clear()
        depthFiles.clear()
        _previewFrame.value = null
        _frameCount.value = 0
        frameExporter.clearCache()
        // Taps are deliberately kept: the operator may tap, capture, and tap again.
    }

    private fun decodePreviewBitmap(file: File): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = 2
        }
        return runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }.getOrNull()
    }

    private fun normalizePreviewOrientation(bitmap: Bitmap?): Bitmap? {
        if (bitmap == null) return null
        if (bitmap.width <= bitmap.height) return bitmap

        val matrix = Matrix().apply { postRotate(90f) }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrElse { bitmap }
    }

    fun onPause() {
        arCoreManager.pause()
    }

    fun onResume() {
        try {
            arCoreManager.resume()
        } catch (e: Exception) {
            _uiState.value = CaptureUiState.Error(e.message ?: "ARCore resume failed")
        }
    }

    override fun onCleared() {
        super.onCleared()
        arCoreManager.destroy()
    }

    companion object {
        private const val TAG = "TapMeasure"
        private const val MIN_TAP_SEPARATION_M = 0.05f
    }
}

sealed class CaptureUiState {
    object Idle : CaptureUiState()
    object Ready : CaptureUiState()
    object Capturing : CaptureUiState()
    data class ReadyToUpload(val frameCount: Int, val category: AssetCategory) : CaptureUiState()
    data class Error(val message: String) : CaptureUiState()
}

sealed class UploadState {
    object Idle : UploadState()
    data class Uploading(val operation: String) : UploadState()
    data class MeasurementSuccess(val result: MeasurementResult) : UploadState()
    data class JsonSuccess(val operation: String, val payload: String) : UploadState()
    data class Error(val message: String) : UploadState()
}
