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
import com.arphoto.capture.measurement.TapRoles
import com.arphoto.capture.quality.CaptureQuality
import com.arphoto.capture.quality.PathMonitor
import com.arphoto.capture.quality.PathSummary
import com.arphoto.capture.quality.QualityReport
import com.google.ar.core.Frame
import com.google.ar.core.TrackingState
import com.google.gson.GsonBuilder
import com.arphoto.capture.network.UploadManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

class CaptureViewModel(application: Application) : AndroidViewModel(application) {

    private val arCoreManager = ARCoreManager(application)
    private val frameExporter = FrameExporter(application)
    private val uploadManager = UploadManager()
    private val gson = GsonBuilder().setPrettyPrinting().create()

    private val _uiState = MutableStateFlow<CaptureUiState>(CaptureUiState.Idle)
    val uiState: StateFlow<CaptureUiState> = _uiState

    private val _selectedCategory = MutableStateFlow(AssetCategory.TRENCH)
    val selectedCategory: StateFlow<AssetCategory> = _selectedCategory

    /** The measurement the operator picked; it fixes which points are reserved. */
    private val _tapMode = MutableStateFlow(TapRoles.modesFor(AssetCategory.TRENCH).first())
    val tapMode: StateFlow<String> = _tapMode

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

    private val _quality = MutableStateFlow(QualityReport())
    val quality: StateFlow<QualityReport> = _quality

    private val _pathWarning = MutableStateFlow("")
    val pathWarning: StateFlow<String> = _pathWarning

    private val _pathSummary = MutableStateFlow<PathSummary?>(null)
    val pathSummary: StateFlow<PathSummary?> = _pathSummary

    private val pathMonitor = PathMonitor()
    private var sharpnessBaseline = 0f
    private var lastQualityAtNs = 0L

    private val capturedMetadata = mutableListOf<FrameMetadata>()
    private val rgbFiles = mutableListOf<File>()
    private val depthFiles = mutableListOf<File>()

    val torchOn: StateFlow<Boolean> = arCoreManager.torchOn

    /** False when the active camera has no flash unit, so the chip is disabled. */
    val flashAvailable: Boolean
        get() = arCoreManager.flashAvailable

    /** Torch for low light; the message stays empty unless the device refuses. */
    fun toggleTorch() {
        val wanted = !arCoreManager.torchOn.value
        if (!arCoreManager.setTorch(wanted)) {
            showTapHint(TapHint.None, "This device will not switch the light on while the camera is open")
        }
    }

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
        if (category == _selectedCategory.value) return
        _selectedCategory.value = category
        // The reserved points belong to the category, so the old ones no longer
        // describe anything: start the new asset with an empty set.
        _tapMode.value = TapRoles.modesFor(category).first()
        clearTaps()
    }

    /** Switch measurement, e.g. manhole diameter to manhole depth. */
    fun selectTapMode(mode: String) {
        if (mode == _tapMode.value) return
        _tapMode.value = mode
        clearTaps()
    }

    fun toggleCapture() {
        if (_isCapturing.value) {
            stopCapture()
        } else {
            startCapture()
        }
    }

    /** Opens a capture session. False when ARCore cannot record on this device. */
    private fun startCapture(): Boolean {
        if (!arCoreManager.isArCoreAvailable.value) {
            _uiState.value = CaptureUiState.Error(
                "ARCore not detected. Standard camera preview is available, but AR capture is disabled."
            )
            return false
        }

        // "Start Capture first" must not survive the capture actually starting.
        clearTapHint(TapHint.Capture)
        clearCaptureData()
        _isCapturing.value = true
        _uiState.value = CaptureUiState.Capturing
        return true
    }

    private fun stopCapture() {
        _isCapturing.value = false
        clearTapHint(TapHint.Capture)
        if (capturedMetadata.isNotEmpty()) {
            // Stopped capturing - ready to upload
            _uiState.value = CaptureUiState.ReadyToUpload(
                frameCount = _frameCount.value,
                category = _selectedCategory.value
            )
        }
    }

    suspend fun processFrame() {
        if (!arCoreManager.isArCoreAvailable.value) {
            return
        }
        // A paused ARCore session throws on every update, which would leave an
        // error banner on screen after a trip to another app.
        if (!inForeground) return

        val frame = arCoreManager.update() ?: return

        // Clear the hints whose blocking condition has just passed.
        if (_previewFrame.value != null) clearTapHint(TapHint.Frame)
        if (arCoreManager.trackingState.value == "TRACKING") clearTapHint(TapHint.Tracking)

        trackMeasurementPath(frame)
        maybeAnalyzeQuality(frame)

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
                // Keep the depth of this very frame: reading it again when the
                // finger lifts fails once ARCore has moved on.
                val depth = arCoreManager.depthSnapshot(frame)
                if (previewDepthAvailable != (depth != null)) {
                    previewDepthAvailable = depth != null
                    Log.d(TAG, "preview depth available=$previewDepthAvailable")
                }
                _previewFrame.value = PreviewFrame(
                    bitmap = bitmap,
                    pose = cameraPose(frame),
                    intrinsics = imageIntrinsics(frame),
                    imageWidth = imageWidth,
                    imageHeight = imageHeight,
                    depth = depth,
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
                depth = capturedFrame.depthImage?.let {
                    arCoreManager.depthSnapshot(it, capturedFrame.metadata.pose, capturedFrame.metadata.intrinsics)
                },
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

    /** Whether the frame on screen carried a depth map, logged when it changes. */
    private var previewDepthAvailable: Boolean? = null

    /** False while the activity is behind another app and the session is paused. */
    @Volatile private var inForeground = true

    /**
     * Place a tap at a screen position inside the preview box.
     *
     * The tap is mapped back to the camera image of the frame that is currently
     * displayed, hit-tested there, and rejected when there is no usable surface
     * or it is too close to the previous point.
     */
    fun addTap(screenX: Float, screenY: Float, viewWidth: Int, viewHeight: Int) {
        val frame = _previewFrame.value
        Log.d(
            TAG,
            "tap at screen=($screenX, $screenY) view=${viewWidth}x$viewHeight " +
                "frame=${frame?.imageWidth}x${frame?.imageHeight} " +
                "bitmap=${frame?.bitmap?.width}x${frame?.bitmap?.height} " +
                "tracking=${arCoreManager.trackingState.value} quality=${_quality.value.level}"
        )
        if (frame == null || viewWidth <= 0 || viewHeight <= 0) {
            Log.d(TAG, "tap rejected: no preview frame yet")
            showTapHint(TapHint.Frame, "No camera frame yet - aim at the asset")
            return
        }
        // The operator owns the session: it records only between Start Capture
        // and Stop Capture, so a stray tap can neither start a recording
        // nor restart one that was just stopped.
        if (!_isCapturing.value) {
            Log.d(TAG, "tap rejected: capture is not running")
            showTapHint(TapHint.Capture, "Press Start Capture, then tap each point")
            return
        }
        if (arCoreManager.trackingState.value != "TRACKING") {
            Log.d(TAG, "tap rejected: tracking=${arCoreManager.trackingState.value}")
            showTapHint(TapHint.Tracking, "Hold still until tracking recovers")
            return
        }

        val slots = TapRoles.slotsFor(_selectedCategory.value, _tapMode.value)
        if (slots == null) {
            showTapHint(TapHint.None, "Pick a measurement at the top of the screen first")
            return
        }
        if (_taps.value.size >= slots.size) {
            Log.d(TAG, "tap rejected: all ${slots.size} points of ${_tapMode.value} are placed")
            showTapHint(
                TapHint.None,
                "${slots.size} of ${slots.size} points placed - undo one to redo it"
            )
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

        val imageX = norm[0] * frame.imageWidth
        val imageY = norm[1] * frame.imageHeight
        Log.d(
            TAG,
            "tap mapped to image=($imageX, $imageY) " +
                "norm=(${norm[0]}, ${norm[1]}) rotation=${TapProjection.PREVIEW_ROTATION_DEGREES}"
        )

        val hit = arCoreManager.hitTest(
            imageX = imageX,
            imageY = imageY,
            imageWidth = frame.imageWidth,
            imageHeight = frame.imageHeight,
            snapshot = frame.depth
        )
        if (hit == null) {
            Log.d(TAG, "tap rejected: no hit at image ($imageX, $imageY)")
            // Depth from motion needs movement; a still phone over a plain
            // surface is the usual reason a tap finds nothing.
            showTapHint(TapHint.None, "No depth at that point - move the phone slightly, then tap again")
            return
        }

        // ARCore's depth estimate reaches about five metres. A reading past that
        // is a surface behind the asset - seen through glass, or past an edge -
        // not the point the operator aimed at. Refusing it here keeps one wild
        // point from spoiling a capture the backend rejects as a whole.
        if (hit.distance > MAX_TAP_DEPTH_M) {
            val metres = (hit.distance * 10f).toInt() / 10f
            Log.d(TAG, "tap rejected: point is ${hit.distance} m away (type=${hit.type})")
            showTapHint(TapHint.None, "That point read $metres m away - tap the surface itself")
            return
        }

        val point = TapPoint(_taps.value.size, hit.x, hit.y, hit.z, hit.type)
        val previous = _taps.value.lastOrNull()
        if (previous != null && previous.distanceTo(point) < MIN_TAP_SEPARATION_M) {
            val gap = previous.distanceTo(point)
            Log.d(TAG, "tap rejected: ${gap * 100} cm from the previous point")
            showTapHint(TapHint.None, "That is the same point - move to the next end")
            return
        }

        // A diameter is fitted through all three rim taps, and that fit is
        // unstable when they sit on one short arc: a 7 cm glass tapped within a
        // 30 degree arc fits a 24 cm diameter or worse. Refuse the third tap
        // here, where the operator can fix it, instead of after the upload.
        val candidate = _taps.value + point
        if (candidate.size == 3 && _tapMode.value == "diameter") {
            val spread = TapRoles.rimSpreadDeg(candidate[0], candidate[1], candidate[2])
            if (spread < MIN_RIM_SPREAD_DEG) {
                Log.d(TAG, "tap rejected: rim taps bunched at ${spread} deg")
                showTapHint(
                    TapHint.None,
                    "Rim A, B and C are only ${spread.toInt()} degrees apart - spread them round the rim"
                )
                return
            }
        }
        // A shaft floor tapped level with the rim measures nothing: ARCore
        // cannot see into a hole and hands back the surface beside it instead.
        if (candidate.size == 2 && _tapMode.value == "depth") {
            val drop = abs(candidate[0].y - candidate[1].y)
            if (drop < MIN_INVERT_DROP_M) {
                Log.d(TAG, "tap rejected: invert only ${drop} m below the rim")
                showTapHint(
                    TapHint.None,
                    "That point is level with the rim - tap down inside the shaft"
                )
                return
            }
        }

        val next = slots.getOrNull(candidate.size)
        _taps.value = candidate
        clearTapHint()
        // Always say which reserved point is next, in the words of the slot.
        showTapHint(
            TapHint.None,
            if (next != null) {
                "${candidate.size + 1} of ${slots.size} (${next.name}): ${next.instruction}"
            } else {
                "All ${slots.size} points placed - Stop Capture, then Process + Measure"
            }
        )
        if (_taps.value.size >= 2) {
            val summary = pathMonitor.close(_taps.value.first(), point)
            _pathSummary.value = summary
            _pathWarning.value = summary.warnings.firstOrNull() ?: ""
        }
        // How far apart the taps really are: a rim tapped by eye on a small
        // object spreads much wider than the object, and the measurement is
        // built from the taps alone, so make that visible in the log.
        val spread = _taps.value.indices.maxOfOrNull { first ->
            (first + 1 until _taps.value.size).maxOfOrNull { second ->
                _taps.value[first].distanceTo(_taps.value[second])
            } ?: 0f
        } ?: 0f
        Log.d(
            TAG,
            "tap ${point.label} world=(${point.x}, ${point.y}, ${point.z}) " +
                "type=${point.hitType} screen=($screenX, $screenY) spread=${spread}m"
        )
    }

    fun undoLastTap() {
        _taps.value = _taps.value.dropLast(1)
        clearTapHint()
        resetPath()
    }

    fun clearTaps() {
        _taps.value = emptyList()
        clearTapHint()
        resetPath()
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

            // The measurement was picked explicitly, so only its own reserved
            // points are sent, and only once every one of them is filled.
            val taps = _taps.value
            val slots = TapRoles.slotsFor(_selectedCategory.value, _tapMode.value)
            val complete = slots != null && taps.size == slots.size
            val tapMode = if (complete) _tapMode.value else null
            val tapsJson = if (complete) TapRoles.toJson(taps) else null
            if (!complete && taps.isNotEmpty()) {
                Log.d(
                    TAG,
                    "upload: ${taps.size} of ${slots?.size} points placed for ${_tapMode.value}"
                )
            }

            val result = uploadManager.uploadCapture(
                rgbFiles,
                depthFiles,
                metadata,
                tapsJson,
                tapMode
            )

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

    private fun resetPath() {
        pathMonitor.reset()
        _pathWarning.value = ""
        _pathSummary.value = null
    }

    private fun trackMeasurementPath(frame: Frame) {
        if (_taps.value.isEmpty()) return
        val position = frame.camera.pose.translation
        val tracking = frame.camera.trackingState == TrackingState.TRACKING
        val warning = pathMonitor.update(
            x = position[0],
            y = position[1],
            z = position[2],
            timestampNs = frame.timestamp,
            tracking = tracking
        )
        if (warning != null) _pathWarning.value = warning
    }

    /** Lighting and clarity, on the preview bitmap, at most twice a second. */
    private suspend fun maybeAnalyzeQuality(frame: Frame) {
        if (frame.timestamp - lastQualityAtNs < QUALITY_INTERVAL_NS) return
        lastQualityAtNs = frame.timestamp

        val bitmap = _previewFrame.value?.bitmap ?: return
        val depthValid = sampleDepthValidity(frame)
        val baseline = sharpnessBaseline
        // The luma pass touches ~100k samples; keep it off the main thread.
        val report = withContext(Dispatchers.Default) {
            val (luma, width) = CaptureQuality.lumaFromBitmap(bitmap, step = 4)
            val height = if (width > 0) luma.size / width else 0
            if (height <= 0) {
                null
            } else {
                CaptureQuality.fromLuma(luma, width, height, depthValid, baseline)
            }
        } ?: return
        sharpnessBaseline = maxOf(sharpnessBaseline, report.sharpness)
        _quality.value = report
    }

    /**
     * Why the last tap was refused, so the hint can clear as soon as the
     * blocking state passes instead of sitting under a working preview.
     */
    private var tapHint = TapHint.None

    private enum class TapHint { None, Capture, Frame, Tracking }

    private fun showTapHint(hint: TapHint, text: String) {
        tapHint = hint
        _tapMessage.value = text
    }

    private fun clearTapHint(only: TapHint? = null) {
        if (only != null && tapHint != only) return
        tapHint = TapHint.None
        _tapMessage.value = ""
    }

    private fun sampleDepthValidity(frame: Frame): Float {
        if (!arCoreManager.supportsDepth) return -1f
        val depthImage = try {
            frame.acquireDepthImage16Bits()
        } catch (_: Exception) {
            return -1f
        }
        return try {
            val shorts = depthImage.planes[0].buffer.asShortBuffer()
            val samples = ShortArray(shorts.remaining())
            shorts.get(samples)
            CaptureQuality.depthValidFraction(samples)
        } catch (_: Exception) {
            -1f
        } finally {
            depthImage.close()
        }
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
            inSampleSize = 1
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
        inForeground = false
        arCoreManager.pause()
    }

    fun onResume() {
        inForeground = true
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
        // Keep in sync with measurement.taps.MIN_TAP_SEPARATION_M (backend).
        private const val MIN_TAP_SEPARATION_M = 0.05f
        // Keep in sync with measurement.taps.MIN_RIM_SPREAD_DEG (backend).
        private const val MIN_RIM_SPREAD_DEG = 40f
        // Below this the "invert" tap is the ground beside the shaft, not its floor.
        private const val MIN_INVERT_DROP_M = 0.05f
        // Beyond this the depth reading is a background surface, not the asset.
        private const val MAX_TAP_DEPTH_M = 5.0f
        private const val QUALITY_INTERVAL_NS = 500_000_000L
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
