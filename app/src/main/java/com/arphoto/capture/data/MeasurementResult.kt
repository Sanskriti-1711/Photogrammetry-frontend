package com.arphoto.capture.data

import com.google.gson.annotations.SerializedName

data class MeasurementResult(
    @SerializedName("category")
    val category: String,

    @SerializedName("depth_m")
    val depthM: Double?,

    @SerializedName("width_m")
    val widthM: Double?,

    @SerializedName("diameter_m")
    val diameterM: Double?,

    @SerializedName("length_m")
    val lengthM: Double?,

    @SerializedName("L_m")
    val lM: Double?,

    @SerializedName("W_m")
    val wM: Double?,

    @SerializedName("H_m")
    val hM: Double?,

    @SerializedName("confidence")
    val confidence: String,

    @SerializedName("point_count")
    val pointCount: Int,

    @SerializedName("detected")
    val detected: Boolean? = null,

    @SerializedName("message")
    val message: String? = null,

    @SerializedName("roi_match_score")
    val roiMatchScore: Double? = null,

    @SerializedName("detection_preview_jpeg_base64")
    val detectionPreviewJpegBase64: String? = null,

    @SerializedName("measured_by")
    val measuredBy: String? = null,

    @SerializedName("tap_mode")
    val tapMode: String? = null,

    @SerializedName("tap_count")
    val tapCount: Int? = null,

    @SerializedName("snap_state")
    val snapState: String? = null,

    @SerializedName("snap_delta_m")
    val snapDeltaM: Double? = null,

    @SerializedName("flags")
    val flags: List<String>? = null
)
