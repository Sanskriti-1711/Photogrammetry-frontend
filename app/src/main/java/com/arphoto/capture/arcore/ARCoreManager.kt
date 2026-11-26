package com.arphoto.capture.arcore

import android.content.Context
import android.media.Image
import android.util.Log
import com.google.ar.core.*
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.SessionPausedException
import com.google.ar.core.exceptions.TextureNotSetException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.arphoto.capture.data.FrameMetadata
import com.arphoto.capture.data.TapHit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.EnumSet

class ARCoreManager(private val context: Context) {

    private var session: Session? = null
    private var depthSupported: Boolean = false

    /**
     * The last frame returned by Session.update(). An ARCore Frame is only valid
     * until the next update, so this is also the frame whose preview bitmap is on
     * screen: taps resolve against it rather than against a newer one.
     */
    private var lastFrame: Frame? = null

    private val _trackingState = MutableStateFlow("NOT_TRACKING")
    val trackingState: StateFlow<String> = _trackingState
    private val _errorMessage = MutableStateFlow("")
    val errorMessage: StateFlow<String> = _errorMessage
    private val _isArCoreAvailable = MutableStateFlow(true)
    val isArCoreAvailable: StateFlow<Boolean> = _isArCoreAvailable

    /** True when the device supports ARCore depth, needed by the quality check. */
    val supportsDepth: Boolean
        get() = depthSupported

    data class CapturedFrame(
        val rgbImage: Image,
        val depthImage: Image?,
        val metadata: FrameMetadata
    )

    fun initializeSession() {
        if (session != null) return
        try {
            session = Session(context).apply {
                val config = Config(this).apply {
                    depthSupported = isDepthModeSupported(Config.DepthMode.AUTOMATIC)
                    depthMode = if (depthSupported) {
                        Config.DepthMode.AUTOMATIC
                    } else {
                        Config.DepthMode.DISABLED
                    }
                    textureUpdateMode = Config.TextureUpdateMode.EXPOSE_HARDWARE_BUFFER
                    updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    focusMode = Config.FocusMode.AUTO
                }
                configure(config)
                // ARCore picks a small CPU image (often 640x480) by default. The
                // preview, the tap mapping and the focus all suffer for it, so ask
                // for the largest configuration that still provides depth.
                chooseLargestCameraConfig(this)
            }
            _isArCoreAvailable.value = true
            _errorMessage.value = ""
            if (!depthSupported) {
                _trackingState.value = "TRACKING_NO_DEPTH"
                _errorMessage.value = "Depth API not supported. RGB-only classification can still be tested."
            }
        } catch (e: UnavailableDeviceNotCompatibleException) {
            _isArCoreAvailable.value = false
            _trackingState.value = "ARCORE_UNAVAILABLE"
            _errorMessage.value = "ARCore not supported on this device. Showing standard camera preview only."
        } catch (e: UnavailableArcoreNotInstalledException) {
            _isArCoreAvailable.value = false
            _trackingState.value = "ARCORE_NOT_INSTALLED"
            _errorMessage.value = "Google Play Services for AR is not installed."
        } catch (e: UnavailableApkTooOldException) {
            _isArCoreAvailable.value = false
            _trackingState.value = "ARCORE_APK_OLD"
            _errorMessage.value = "Google Play Services for AR is outdated."
        } catch (e: UnavailableSdkTooOldException) {
            _isArCoreAvailable.value = false
            _trackingState.value = "ARCORE_SDK_OLD"
            _errorMessage.value = "App ARCore SDK is outdated for this device."
        } catch (e: Exception) {
            _isArCoreAvailable.value = false
            _trackingState.value = "ARCORE_INIT_FAILED"
            _errorMessage.value = "ARCore init failed: ${e.message ?: "Unknown error"}"
        }
    }

    private fun chooseLargestCameraConfig(session: Session) {
        try {
            val filter = CameraConfigFilter(session).setTargetFps(
                EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_30)
            )
            val configs = session.getSupportedCameraConfigs(filter)
            if (configs.isEmpty()) return

            val withDepth = configs.filter {
                it.depthSensorUsage == CameraConfig.DepthSensorUsage.REQUIRE_AND_USE
            }
            val candidates = withDepth.ifEmpty { configs }
            val best = candidates.maxByOrNull { it.imageSize.width * it.imageSize.height } ?: return

            session.cameraConfig = best
            Log.d(
                TAG,
                "camera config: image=${best.imageSize.width}x${best.imageSize.height} " +
                    "texture=${best.textureSize.width}x${best.textureSize.height} " +
                    "depth=${best.depthSensorUsage} (of ${configs.size} options)"
            )
        } catch (e: Exception) {
            Log.d(TAG, "camera config selection failed: ${e.message}")
        }
    }

    fun update(): Frame? {
        val session = session ?: return null

        return try {
            session.update().also { lastFrame = it }
        } catch (e: Exception) {
            val detail = when (e) {
                is TextureNotSetException -> {
                    "Camera texture not bound. Current build needs a GL background renderer or hardware-buffer texture mode support."
                }
                is SessionPausedException -> "Session is paused. Resume ARCore before capturing."
                is CameraNotAvailableException -> "Camera not available. Close other camera apps and retry."
                else -> e.message ?: "Unknown error"
            }
            _trackingState.value = "UPDATE_FAILED"
            _errorMessage.value = "ARCore update failed (${e::class.java.simpleName}): $detail"
            null
        }
    }

    /**
     * Hit-test a pixel of the camera image currently on screen.
     * Returns null when there is no frame, tracking has dropped, or nothing was hit.
     */
    fun hitTest(imageX: Float, imageY: Float, imageWidth: Int, imageHeight: Int): TapHit? {
        val frame = lastFrame
        if (frame == null) {
            Log.d(TAG, "hitTest: no frame to test against")
            return null
        }
        if (frame.camera.trackingState != TrackingState.TRACKING) {
            Log.d(TAG, "hitTest: tracking is ${frame.camera.trackingState}")
            return null
        }

        hitAt(frame, imageX, imageY)?.let { return it }

        // The CPU camera image is small (often 640x480), so a fingertip covers a
        // lot of pixels. Probe a small neighbourhood before reporting nothing.
        val stepX = imageWidth * 0.02f
        val stepY = imageHeight * 0.02f
        for (ring in 1..2) {
            for (dx in -1..1) {
                for (dy in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val probeX = imageX + dx * ring * stepX
                    val probeY = imageY + dy * ring * stepY
                    if (probeX < 0f || probeY < 0f) continue
                    if (probeX >= imageWidth || probeY >= imageHeight) continue
                    val found = hitAt(frame, probeX, probeY)
                    if (found != null) {
                        Log.d(TAG, "hitTest: probed from ($imageX, $imageY) to ($probeX, $probeY)")
                        return found
                    }
                }
            }
        }

        Log.d(TAG, "hitTest: nothing hit at (${imageX.toInt()}, ${imageY.toInt()})")
        return null
    }

    private fun hitAt(frame: Frame, imageX: Float, imageY: Float): TapHit? {
        val hits = try {
            frame.hitTest(imageX, imageY)
        } catch (e: Exception) {
            Log.d(TAG, "hitTest threw: ${e.message}")
            return null
        }

        // Prefer a depth sample: that is the surface being aimed at, and a plane
        // can sit well behind it. Fall back to the nearest tracked hit.
        val tracked = hits.filter { it.trackable?.trackingState == TrackingState.TRACKING }
        val hit = tracked.firstOrNull { it.trackable is DepthPoint }
            ?: tracked.minByOrNull { it.distance }
            ?: return null

        val translation = hit.hitPose.translation
        return TapHit(
            x = translation[0],
            y = translation[1],
            z = translation[2],
            type = when (hit.trackable) {
                is DepthPoint -> "DEPTH_POINT"
                is Plane -> "PLANE"
                is Point -> "POINT"
                else -> "UNKNOWN"
            },
            distance = hit.distance
        )
    }

    fun captureFrame(frame: Frame): CapturedFrame? {
        val camera = frame.camera

        // Only capture if tracking is good
        if (camera.trackingState != TrackingState.TRACKING) {
            val reason = if (camera.trackingState == TrackingState.PAUSED) {
                " (${camera.trackingFailureReason.name})"
            } else {
                ""
            }
            _trackingState.value = "${camera.trackingState.name}$reason"
            return null
        }
        _trackingState.value = "TRACKING"

        // Get RGB image
        val rgbImage = try {
            frame.acquireCameraImage()
        } catch (e: Exception) {
            _errorMessage.value = "RGB frame unavailable: ${e.message ?: "Unknown error"}"
            return null
        }

        // Depth image is optional for RGB-only classify workflows.
        val depthImage = if (depthSupported) {
            try {
                frame.acquireDepthImage16Bits()
            } catch (e: Exception) {
                _errorMessage.value = "Depth frame unavailable for this frame. Continuing with RGB only."
                null
            }
        } else {
            null
        }

        // Get camera intrinsics
        val intrinsics = camera.imageIntrinsics
        val intrinsicsArray = floatArrayOf(
            intrinsics.focalLength[0],   // fx
            intrinsics.focalLength[1],   // fy
            intrinsics.principalPoint[0], // cx
            intrinsics.principalPoint[1]  // cy
        )

        // Get camera pose (4x4 matrix)
        val poseMatrix = FloatArray(16)
        camera.pose.toMatrix(poseMatrix, 0)

        val metadata = FrameMetadata(
            intrinsics = intrinsicsArray,
            pose = poseMatrix,
            timestamp = frame.timestamp
        )

        return CapturedFrame(rgbImage, depthImage, metadata)
    }

    fun capturePreviewImage(frame: Frame): Image? {
        val camera = frame.camera
        if (camera.trackingState != TrackingState.TRACKING) {
            val reason = if (camera.trackingState == TrackingState.PAUSED) {
                " (${camera.trackingFailureReason.name})"
            } else {
                ""
            }
            _trackingState.value = "${camera.trackingState.name}$reason"
        } else {
            _trackingState.value = "TRACKING"
        }

        return try {
            _errorMessage.value = ""
            frame.acquireCameraImage()
        } catch (e: Exception) {
            _errorMessage.value = "Preview frame unavailable: ${e.message ?: "Unknown error"}"
            null
        }
    }

    fun pause() {
        try {
            session?.pause()
        } catch (_: Exception) {
        }
    }

    fun resume() {
        val currentSession = session ?: return
        try {
            currentSession.resume()
            _errorMessage.value = ""
        } catch (e: Exception) {
            _trackingState.value = "RESUME_FAILED"
            _errorMessage.value = "ARCore resume failed: ${e.message ?: "Unknown error"}"
            throw e
        }
    }

    fun destroy() {
        lastFrame = null
        session?.close()
        session = null
    }

    companion object {
        private const val TAG = "TapMeasure"
    }
}
