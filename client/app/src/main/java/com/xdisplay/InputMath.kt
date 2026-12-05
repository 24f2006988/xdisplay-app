package com.xdisplay

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Pure coordinate, pressure-curve, tilt, and aspect-preserving viewport math shared between
 * `MainActivity`, `InkOverlayView`, and JVM device-matrix unit tests.
 */
object InputMath {
    private const val ASPECT_MATCH_TOLERANCE = 0.03f

    fun applyPressureCurve(rawPressure: Float, curve: PressureCurve): Float {
        if (!rawPressure.isFinite() || rawPressure <= 0f) return 0f
        val clamped = rawPressure.coerceIn(0f, 1f)
        if (curve == PressureCurve.LINEAR) return clamped
        return clamped.toDouble().pow(curve.gamma.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    /** Converts Android spherical `(AXIS_TILT, AXIS_ORIENTATION)` radians into Windows Cartesian degrees. */
    fun sphericalTiltToCartesian(tiltRad: Float, orientRad: Float): Pair<Float, Float> {
        if (!tiltRad.isFinite() || !orientRad.isFinite()) return Pair(0f, 0f)
        val tiltDeg = Math.toDegrees(tiltRad.toDouble()).coerceIn(-90.0, 90.0)
        val tiltX = (-sin(orientRad.toDouble()) * tiltDeg).toFloat().coerceIn(-90f, 90f)
        val tiltY = (cos(orientRad.toDouble()) * tiltDeg).toFloat().coerceIn(-90f, 90f)
        return Pair(tiltX, tiltY)
    }

    /**
     * Writes the aspect-preserving `[left, top, right, bottom]` rectangle inside `(0, 0, viewW, viewH)`
     * into [outRect] without allocating. When stream and view aspect ratios match within 3% (or stream
     * dimensions are unknown), fills the entire view edge-to-edge.
     */
    fun computeVideoRect(
        viewW: Float,
        viewH: Float,
        streamW: Int,
        streamH: Int,
        outRect: FloatArray
    ) {
        if (viewW <= 0f || viewH <= 0f) {
            outRect[0] = 0f; outRect[1] = 0f; outRect[2] = 0f; outRect[3] = 0f
            return
        }
        if (streamW <= 0 || streamH <= 0) {
            outRect[0] = 0f; outRect[1] = 0f; outRect[2] = viewW; outRect[3] = viewH
            return
        }
        val viewRatio = viewW / viewH
        val streamRatio = streamW.toFloat() / streamH.toFloat()
        if (abs(viewRatio - streamRatio) / streamRatio <= ASPECT_MATCH_TOLERANCE) {
            outRect[0] = 0f; outRect[1] = 0f; outRect[2] = viewW; outRect[3] = viewH
            return
        }
        if (viewRatio > streamRatio) {
            // View is wider than stream: pillarbox horizontally.
            val targetW = viewH * streamRatio
            val left = (viewW - targetW) * 0.5f
            outRect[0] = left
            outRect[1] = 0f
            outRect[2] = left + targetW
            outRect[3] = viewH
        } else {
            // View is taller than stream: letterbox vertically.
            val targetH = viewW / streamRatio
            val top = (viewH - targetH) * 0.5f
            outRect[0] = 0f
            outRect[1] = top
            outRect[2] = viewW
            outRect[3] = top + targetH
        }
    }

    /**
     * Maps view-local touch/stylus `(x, y)` through local zoom/pan and video content bounds into
     * normalized `[0.0, 1.0]` Windows monitor coordinates.
     */
    fun screenToNorm(
        x: Float,
        y: Float,
        videoLeft: Float,
        videoTop: Float,
        videoW: Float,
        videoH: Float,
        zoomScale: Float,
        panX: Float,
        panY: Float
    ): Pair<Float, Float> {
        val safeZoom = if (zoomScale.isFinite() && zoomScale > 0.01f) zoomScale else 1f
        val safeW = if (videoW > 1f) videoW else 1f
        val safeH = if (videoH > 1f) videoH else 1f
        val unzoomedX = (x - panX) / safeZoom
        val unzoomedY = (y - panY) / safeZoom
        val nx = ((unzoomedX - videoLeft) / safeW).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        val ny = ((unzoomedY - videoTop) / safeH).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        return Pair(nx, ny)
    }

    /** Inverse of [screenToNorm]: maps normalized Windows monitor coordinates to overlay screen pixels. */
    fun normToScreen(
        normX: Float,
        normY: Float,
        videoLeft: Float,
        videoTop: Float,
        videoW: Float,
        videoH: Float,
        zoomScale: Float,
        panX: Float,
        panY: Float
    ): Pair<Float, Float> {
        val contentX = videoLeft + normX.coerceIn(0f, 1f) * videoW
        val contentY = videoTop + normY.coerceIn(0f, 1f) * videoH
        return Pair(contentX * zoomScale + panX, contentY * zoomScale + panY)
    }
}
