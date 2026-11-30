package com.arphoto.capture.arcore

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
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
import com.arphoto.capture.data.DepthSnapshot
import com.arphoto.capture.data.FrameMetadata
import com.arphoto.capture.data.TapHit
import java.util.EnumSet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.sqrt

class ARCoreManager(private val context: Context) {

    private var session: Session? = null
    private var depthSupported: Boolean = false
    private val cameraManager =
        context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

    private val _torchOn = MutableStateFlow(false)
    /** Torch state, for the toggle in the capture screen. */
    val torchOn: StateFlow<Boolean> = _torchOn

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
            // CameraConfigFilter leaves the depth sensor out unless it is asked
            // for. A depth-sensor config measures a still scene, which is how an
            // operator stands over a pit; without it ARCore falls back to depth
            // from motion, and a still phone gets no depth at all, so every tap
            // on a plain surface is refused. Keep ARCore's default when the
            // device exposes no depth-sensor config.
            val filter = CameraConfigFilter(session).setDepthSensorUsage(
                EnumSet.of(CameraConfig.DepthSensorUsage.REQUIRE_AND_USE)
            )
            val configs = session.getSupportedCameraConfigs(filter)
            if (configs.isEmpty()) {
                Log.d(TAG, "camera config: no depth-sensor option, keeping the default")
                return
            }

            val best = configs
                .filter { it.fpsRange.upper == 30 }
                .ifEmpty { configs }
                .maxByOrNull { it.imageSize.width * it.imageSize.height }
                ?: return

            session.cameraConfig = best
            Log.d(
                TAG,
                "camera config: image=${best.imageSize.width}x${best.imageSize.height} " +
                    "texture=${best.textureSize.width}x${best.textureSize.height} " +
                    "depth=${best.depthSensorUsage} fps=${best.fpsRange} (of ${configs.size} options)"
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
    fun hitTest(
        imageX: Float,
        imageY: Float,
        imageWidth: Int,
        imageHeight: Int,
        snapshot: DepthSnapshot? = null
    ): TapHit? {
        val frame = lastFrame
        if (frame == null) {
            Log.d(TAG, "hitTest: no frame to test against")
            return null
        }
        if (frame.camera.trackingState != TrackingState.TRACKING) {
            Log.d(TAG, "hitTest: tracking is ${frame.camera.trackingState}")
            return null
        }

        // The depth of the frame on screen is the surface actually being aimed
        // at, so it is tried first. ARCore also offers planes, but a plane is a
        // smooth guess: the table plane under a small object sits behind its rim
        // (or in front of a hole), which is exactly the wrong surface to measure.
        // Planes only fill the gaps where the depth map has no value.
        if (snapshot != null) {
            val tapped = hitFromSnapshot(snapshot, imageX, imageY, imageWidth, imageHeight)
            if (tapped != null) {
                Log.d(
                    TAG,
                    "hitTest: preview depth at (${imageX.toInt()}, ${imageY.toInt()}) " +
                        "-> world=(${tapped.x}, ${tapped.y}, ${tapped.z}) distance=${tapped.distance}"
                )
                return tapped
            }
            Log.d(TAG, "hitTest: no preview depth at (${imageX.toInt()}, ${imageY.toInt()}), trying ARCore hits")
        }

        val directHits = try {
            frame.hitTest(imageX, imageY)
        } catch (e: Exception) {
            Log.d(TAG, "hitTest threw: ${e.message}")
            emptyList()
        }
        Log.d(TAG, "hitTest: ${directHits.size} hits at (${imageX.toInt()}, ${imageY.toInt()}) " +
            directHits.joinToString { "${it.trackable?.javaClass?.simpleName}@${(it.distance * 100).toInt() / 100f}m" })
        hitFromHits(directHits)?.let { return it }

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
                    val found = try {
                        hitFromHits(frame.hitTest(probeX, probeY))
                    } catch (_: Exception) {
                        null
                    }
                    if (found != null) {
                        Log.d(TAG, "hitTest: probed from ($imageX, $imageY) to ($probeX, $probeY)")
                        return found
                    }
                }
            }
        }

        // No plane, no depth point and no preview depth: a plain wall or a
        // surface
        // ARCore has not tracked yet. Read the depth map at the tapped pixel and
        // unproject it, which is the point the operator is actually pointing at.
        val depthHit = depthSampleAt(frame, imageX, imageY, imageWidth, imageHeight)
        if (depthHit != null) {
            Log.d(TAG, "hitTest: depth sample at (${imageX.toInt()}, ${imageY.toInt()}) " +
                "-> world=(${depthHit.x}, ${depthHit.y}, ${depthHit.z}) distance=${depthHit.distance}")
            return depthHit
        }

        Log.d(TAG, "hitTest: nothing hit at (${imageX.toInt()}, ${imageY.toInt()})")
        return null
    }

    private fun hitFromHits(hits: List<HitResult>): TapHit? {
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

    /**
     * Copy the depth map of this frame, so a tap can sample it after the frame
     * itself is gone. Returns null when ARCore has no depth for this frame yet.
     */
    fun depthSnapshot(frame: Frame): DepthSnapshot? {
        val depth = try {
            frame.acquireDepthImage16Bits()
        } catch (e: Exception) {
            Log.d(TAG, "depth snapshot: none for this frame (${e::class.simpleName})")
            return null
        }
        return try {
            val intrinsics = frame.camera.imageIntrinsics
            snapshotOf(
                image = depth,
                pose = FloatArray(16).also { frame.camera.pose.toMatrix(it, 0) },
                intrinsics = floatArrayOf(
                    intrinsics.focalLength[0],
                    intrinsics.focalLength[1],
                    intrinsics.principalPoint[0],
                    intrinsics.principalPoint[1]
                )
            )
        } catch (e: Exception) {
            Log.d(TAG, "depth snapshot failed: ${e.message}")
            null
        } finally {
            depth.close()
        }
    }

    /** Copy a depth image already in hand; the caller keeps ownership of it. */
    fun depthSnapshot(image: Image, pose: FloatArray, intrinsics: FloatArray): DepthSnapshot? =
        try {
            snapshotOf(image, pose, intrinsics)
        } catch (e: Exception) {
            Log.d(TAG, "depth snapshot failed: ${e.message}")
            null
        }

    private fun snapshotOf(image: Image, pose: FloatArray, intrinsics: FloatArray): DepthSnapshot? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = maxOf(plane.pixelStride, 2)
        val rowStride = plane.rowStride
        val millimetres = ShortArray(image.width * image.height)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val offset = y * rowStride + x * pixelStride
                if (offset < 0 || offset + 1 >= buffer.limit()) continue
                millimetres[y * image.width + x] =
                    (((buffer.get(offset).toInt() and 0xFF) or
                        ((buffer.get(offset + 1).toInt() and 0xFF) shl 8)) and 0xFFFF).toShort()
            }
        }
        return DepthSnapshot(
            millimetres = millimetres,
            width = image.width,
            height = image.height,
            pose = pose,
            intrinsics = intrinsics
        )
    }

    /**
     * Sample a depth map under a tapped image pixel and unproject it to a world
     * point. The depth image is aligned with the camera image, so only a
     * normalised mapping is needed when the two differ in resolution. A 3x3
     * median rejects the single bad pixel a silhouette edge produces.
     */
    private fun hitFromSnapshot(
        snapshot: DepthSnapshot,
        imageX: Float,
        imageY: Float,
        imageWidth: Int,
        imageHeight: Int
    ): TapHit? {
        if (imageWidth <= 0 || imageHeight <= 0) return null
        val tappedPx = ((imageX / imageWidth) * snapshot.width).toInt().coerceIn(0, snapshot.width - 1)
        val tappedPy = ((imageY / imageHeight) * snapshot.height).toInt().coerceIn(0, snapshot.height - 1)
        val (px, py) = snapToDepthEdge(snapshot, tappedPx, tappedPy)

        val samples = ArrayList<Float>(9)
        for (dy in -1..1) {
            val y = py + dy
            if (y < 0 || y >= snapshot.height) continue
            for (dx in -1..1) {
                val x = px + dx
                if (x < 0 || x >= snapshot.width) continue
                val metres = (snapshot.millimetres[y * snapshot.width + x].toInt() and 0xFFFF) / 1000f
                if (metres > 0.1f && metres < 10f) samples.add(metres)
            }
        }
        val valid = snapshot.millimetres
            .map { (it.toInt() and 0xFFFF) / 1000f }
            .filter { it > 0.1f && it < 10f }
            .sorted()
        if (valid.isNotEmpty()) {
            Log.d(TAG, "depth map ${snapshot.width}x${snapshot.height}: valid=${valid.size}/${snapshot.millimetres.size} " +
                "min=${valid.first()} p50=${valid[valid.size / 2]} max=${valid.last()}")
        }
        Log.d(TAG, "depth sample: map ${snapshot.width}x${snapshot.height} at (${px}, ${py}) " +
            "of ${imageWidth}x${imageHeight} -> ${samples.joinToString(",")} m")
        if (samples.size < 5) return null
        samples.sort()
        // The snapped pixel is the point on the asset, so unproject that one:
        // the marker then sits on the rim instead of a centimetre beside it.
        val snapImageX = (px + 0.5f) * imageWidth / snapshot.width
        val snapImageY = (py + 0.5f) * imageHeight / snapshot.height
        return unproject(snapshot, snapImageX, snapImageY, samples[samples.size / 2])
    }

    /**
     * Move a tapped pixel onto the nearest strong depth edge.
     *
     * A fingertip covers several depth pixels, so a tap aimed at the rim of a
     * small object often lands just beside it - on the table, or past the edge
     * of a pit. The depth map still shows exactly where the asset ends, so the
     * sample is moved to the near side of that step and the tap snaps to the
     * asset. A flat surface with no step inside the window is left alone.
     */
    private fun snapToDepthEdge(
        snapshot: DepthSnapshot,
        tappedPx: Int,
        tappedPy: Int
    ): Pair<Int, Int> {
        fun depthAt(x: Int, y: Int): Float {
            if (x < 0 || y < 0 || x >= snapshot.width || y >= snapshot.height) return 0f
            val metres = (snapshot.millimetres[y * snapshot.width + x].toInt() and 0xFFFF) / 1000f
            return if (metres > 0.1f && metres < 10f) metres else 0f
        }

        // A step has to stand clear of depth noise, which grows with distance.
        val centreDepth = depthAt(tappedPx, tappedPy)
        val minStep = if (centreDepth > 0f) {
            maxOf(SNAP_MIN_STEP_M, centreDepth * 0.02f)
        } else {
            SNAP_MIN_STEP_M
        }

        var bestScore = 0f
        var bestStep = 0f
        var bestX = tappedPx
        var bestY = tappedPy
        for (dy in -SNAP_RADIUS_PX..SNAP_RADIUS_PX) {
            for (dx in -SNAP_RADIUS_PX..SNAP_RADIUS_PX) {
                val x = tappedPx + dx
                val y = tappedPy + dy
                val here = depthAt(x, y)
                if (here <= 0f) continue
                var step = abs(here - depthAt(x + 1, y))
                step = maxOf(step, abs(here - depthAt(x - 1, y)))
                step = maxOf(step, abs(here - depthAt(x, y + 1)))
                step = maxOf(step, abs(here - depthAt(x, y - 1)))
                if (step < minStep) continue
                // The strongest step wins; between equals, the one nearest the tap.
                val nearness = 1f - (abs(dx) + abs(dy)).toFloat() / (2f * SNAP_RADIUS_PX)
                val score = step * nearness
                if (score > bestScore) {
                    bestScore = score
                    bestStep = step
                    bestX = x
                    bestY = y
                }
            }
        }
        if (bestX == tappedPx && bestY == tappedPy) return tappedPx to tappedPy

        // Land on the near side of the step: that is the asset, not the surface
        // behind it, nor the far wall of a pit.
        var nearX = bestX
        var nearY = bestY
        var nearDepth = depthAt(bestX, bestY)
        for (neighbour in listOf(
            bestX + 1 to bestY,
            bestX - 1 to bestY,
            bestX to bestY + 1,
            bestX to bestY - 1
        )) {
            val depth = depthAt(neighbour.first, neighbour.second)
            if (depth > 0f && depth < nearDepth) {
                nearX = neighbour.first
                nearY = neighbour.second
                nearDepth = depth
            }
        }
        Log.d(
            TAG,
            "snap: (${tappedPx}, ${tappedPy}) -> (${nearX}, ${nearY}) across a ${bestStep} m step"
        )
        return nearX to nearY
    }

    private fun unproject(
        snapshot: DepthSnapshot,
        imageX: Float,
        imageY: Float,
        metres: Float
    ): TapHit? {
        val fx = snapshot.intrinsics[0]
        val fy = snapshot.intrinsics[1]
        val cx = snapshot.intrinsics[2]
        val cy = snapshot.intrinsics[3]
        if (fx <= 0f || fy <= 0f) return null

        // Camera looks down -Z with +Y up; the image has y growing down. The
        // depth map stores the distance from the image plane (a Z depth), not
        // the distance along the ray: scaling the ray unit by the depth keeps
        // the tapped pixel's direction, and the ray length is then the real
        // distance to that point.
        val rayX = (imageX - cx) / fx
        val rayY = -(imageY - cy) / fy
        val rayZ = -1f
        val rayLength = sqrt(rayX * rayX + rayY * rayY + rayZ * rayZ)
        val offsetX = rayX * metres
        val offsetY = rayY * metres
        val offsetZ = rayZ * metres

        val pose = snapshot.pose
        // Column-major: columns 0..2 are the camera axes in world space.
        return TapHit(
            x = pose[12] + pose[0] * offsetX + pose[4] * offsetY + pose[8] * offsetZ,
            y = pose[13] + pose[1] * offsetX + pose[5] * offsetY + pose[9] * offsetZ,
            z = pose[14] + pose[2] * offsetX + pose[6] * offsetY + pose[10] * offsetZ,
            type = "DEPTH_SAMPLE",
            distance = metres * rayLength
        )
    }

    /** Last resort: the depth of the newest frame, when none was kept for the preview. */
    private fun depthSampleAt(
        frame: Frame,
        imageX: Float,
        imageY: Float,
        imageWidth: Int,
        imageHeight: Int
    ): TapHit? {
        val snapshot = depthSnapshot(frame) ?: run {
            Log.d(TAG, "depth sample: no depth image for this frame")
            return null
        }
        val hit = hitFromSnapshot(snapshot, imageX, imageY, imageWidth, imageHeight)
        if (hit == null) {
            Log.d(TAG, "depth sample: ${snapshot.width}x${snapshot.height} map has no depth at " +
                "(${imageX.toInt()}, ${imageY.toInt()}) of ${imageWidth}x$imageHeight")
        } else {
            Log.d(TAG, "depth sample: ${snapshot.width}x${snapshot.height} map -> distance=${hit.distance}")
        }
        return hit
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

    /** True when the active camera configuration has a usable flash unit. */
    val flashAvailable: Boolean
        get() {
            val manager = cameraManager ?: return false
            val cameraId = session?.cameraConfig?.cameraId ?: return false
            return try {
                manager.getCameraCharacteristics(cameraId)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } catch (e: Exception) {
                Log.d(TAG, "flash check failed: ${e.message}")
                false
            }
        }

    /**
     * Torch for low light. Config.FlashMode arrived in ARCore 1.45: the session
     * owns the camera, so CameraManager.setTorchMode would fail with
     * CAMERA_IN_USE and the LED has to be switched through ARCore instead.
     */
    fun setTorch(enabled: Boolean): Boolean {
        val currentSession = session ?: return false
        if (enabled && !flashAvailable) {
            Log.d(TAG, "torch: this camera configuration has no flash")
            return false
        }
        return try {
            val config = currentSession.config
            config.flashMode = if (enabled) Config.FlashMode.TORCH else Config.FlashMode.OFF
            currentSession.configure(config)
            _torchOn.value = enabled
            Log.d(TAG, "torch ${if (enabled) "on" else "off"}")
            true
        } catch (e: Exception) {
            Log.d(TAG, "torch ${if (enabled) "on" else "off"} failed: ${e.message}")
            _torchOn.value = false
            false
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
        // How far a tap may be pulled onto a depth edge, in depth-map pixels.
        private const val SNAP_RADIUS_PX = 6
        // The smallest depth jump that counts as the edge of an asset.
        private const val SNAP_MIN_STEP_M = 0.03f
    }
}
