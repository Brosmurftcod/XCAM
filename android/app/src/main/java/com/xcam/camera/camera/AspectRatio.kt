package com.xcam.camera.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Supported camera framing aspect ratios (Stage 2).
 * Consistently governs preview viewport, TextureView matrix, still capture cropping,
 * and video recording dimensions.
 */
enum class AspectRatio(
    val label: String,
    val longSide: Int,
    val shortSide: Int
) {
    RATIO_4_3("4:3", 4, 3),
    RATIO_16_9("16:9", 16, 9),
    RATIO_1_1("1:1", 1, 1);

    /** Landscape ratio >= 1.0 (e.g. 4/3 = 1.333, 16/9 = 1.777, 1/1 = 1.0). */
    val landscapeRatio: Float get() = longSide.toFloat() / shortSide.toFloat()

    /** Portrait ratio <= 1.0 (width / height in portrait UI, e.g. 0.75, 0.5625, 1.0). */
    val portraitWidthOverHeight: Float get() = shortSide.toFloat() / longSide.toFloat()

    fun next(): AspectRatio {
        val list = entries
        return list[(list.indexOf(this) + 1) % list.size]
    }
}

data class SizeInt(val width: Int, val height: Int) {
    val area: Long get() = width.toLong() * height.toLong()
    val landscapeRatio: Float
        get() = max(width, height).toFloat() / min(width, height).coerceAtLeast(1).toFloat()
}

data class PreviewTransformParams(
    val scaleX: Float,
    val scaleY: Float,
    val rotationDeg: Float,
    val pivotX: Float,
    val pivotY: Float
)

data class CropRectInt(val left: Int, val top: Int, val width: Int, val height: Int)

/**
 * Pure, JVM-testable aspect ratio stream selector and center-crop transform calculator.
 * Guarantees camera frames are NEVER stretched or squeezed.
 */
object AspectRatioMath {

    private const val RATIO_TOLERANCE = 0.04f

    /**
     * Selects the highest-resolution sensor output matching [target] aspect ratio.
     * For 1:1 (when a sensor doesn't expose a native square stream), selects the largest
     * 4:3 sensor stream so center-cropping preserves maximum pixel resolution.
     */
    fun selectBestStillSize(available: List<SizeInt>, target: AspectRatio): SizeInt {
        if (available.isEmpty()) {
            return when (target) {
                AspectRatio.RATIO_16_9 -> SizeInt(3840, 2160)
                AspectRatio.RATIO_1_1 -> SizeInt(3000, 3000)
                AspectRatio.RATIO_4_3 -> SizeInt(4000, 3000)
            }
        }
        val exact = available.filter { abs(it.landscapeRatio - target.landscapeRatio) <= RATIO_TOLERANCE }
        if (exact.isNotEmpty()) {
            return exact.maxBy { it.area }
        }
        // Fallback: for 1:1 prefer 4:3 (highest vertical pixel density); otherwise closest ratio
        val fallbackTarget = if (target == AspectRatio.RATIO_1_1) AspectRatio.RATIO_4_3.landscapeRatio else target.landscapeRatio
        return available
            .sortedWith(
                compareBy<SizeInt> { abs(it.landscapeRatio - fallbackTarget) > RATIO_TOLERANCE }
                    .thenBy { abs(it.landscapeRatio - fallbackTarget) }
                    .thenByDescending { it.area }
            )
            .first()
    }

    /**
     * Selects a preview stream matching [target] aspect ratio capped at [maxLongEdge]
     * for sharp, low-latency preview without saturating Camera2 memory bandwidth.
     */
    fun selectBestPreviewSize(
        available: List<SizeInt>,
        target: AspectRatio,
        maxLongEdge: Int = 1920
    ): SizeInt {
        val capped = available.filter { max(it.width, it.height) <= maxLongEdge && min(it.width, it.height) >= 480 }
        val pool = capped.ifEmpty { available }
        return selectBestStillSize(pool, target)
    }

    /**
     * Returns encoder-friendly (mod-16 aligned) video dimensions for [target].
     */
    fun selectVideoDimensions(target: AspectRatio, prefer4K: Boolean = false, horizonLockActive: Boolean = false): SizeInt {
        if (horizonLockActive) {
            return when (target) {
                AspectRatio.RATIO_16_9 -> SizeInt(1920, 1080)
                AspectRatio.RATIO_4_3 -> SizeInt(1440, 1080)
                AspectRatio.RATIO_1_1 -> SizeInt(1088, 1088) // mod-16 aligned for HEVC hardware encoder
            }
        }
        return when (target) {
            AspectRatio.RATIO_16_9 -> if (prefer4K) SizeInt(3840, 2160) else SizeInt(1920, 1080)
            AspectRatio.RATIO_4_3 -> if (prefer4K) SizeInt(2880, 2160) else SizeInt(1440, 1080)
            AspectRatio.RATIO_1_1 -> if (prefer4K) SizeInt(2160, 2160) else SizeInt(1088, 1088)
        }
    }

    /**
     * Computes center-crop scale factors and rotation for an Android TextureView so that
     * the incoming camera buffer [bufferW]x[bufferH] fills [viewW]x[viewH] with
     * ZERO aspect-ratio distortion.
     *
     * Note: Android TextureView automatically stretches [bufferW]x[bufferH] to [viewW]x[viewH]
     * by default. This transform undoes that implicit stretch and applies uniform center-crop.
     */
    fun computeCenterCropTransform(
        viewW: Float,
        viewH: Float,
        bufferW: Int,
        bufferH: Int,
        displayRotationDeg: Int = 0
    ): PreviewTransformParams {
        if (viewW <= 0f || viewH <= 0f || bufferW <= 0 || bufferH <= 0) {
            return PreviewTransformParams(1f, 1f, 0f, viewW * 0.5f, viewH * 0.5f)
        }
        val normRot = ((displayRotationDeg % 360) + 360) % 360
        // In portrait (0° / 180°), camera sensor buffer (landscape e.g. 1920x1080) is oriented
        // with its short edge horizontal and long edge vertical by TextureView's implicit rotation.
        val isLandscapeDisplay = normRot == 90 || normRot == 270
        val orientedBufW = if (isLandscapeDisplay) max(bufferW, bufferH).toFloat() else min(bufferW, bufferH).toFloat()
        val orientedBufH = if (isLandscapeDisplay) min(bufferW, bufferH).toFloat() else max(bufferW, bufferH).toFloat()

        val viewAspect = viewW / viewH
        val bufAspect = orientedBufW / orientedBufH

        val scaleX: Float
        val scaleY: Float
        if (bufAspect > viewAspect) {
            // Buffer is wider than view -> expand X to center-crop left/right edges
            scaleX = bufAspect / viewAspect
            scaleY = 1f
        } else {
            // Buffer is taller than view -> expand Y to center-crop top/bottom edges
            scaleX = 1f
            scaleY = viewAspect / bufAspect
        }

        val postRot = when (normRot) {
            90 -> 270f
            270 -> 90f
            180 -> 180f
            else -> 0f
        }

        return PreviewTransformParams(
            scaleX = scaleX,
            scaleY = scaleY,
            rotationDeg = postRot,
            pivotX = viewW * 0.5f,
            pivotY = viewH * 0.5f
        )
    }

    /**
     * Computes exact integer center-crop rectangle to convert a captured bitmap/JPEG
     * of size [srcW]x[srcH] into [target] aspect ratio without distortion.
     */
    fun computeCenterCropRect(srcW: Int, srcH: Int, target: AspectRatio): CropRectInt {
        if (srcW <= 0 || srcH <= 0) return CropRectInt(0, 0, srcW, srcH)
        val isPortrait = srcH > srcW
        val desiredWOverH = if (isPortrait) target.portraitWidthOverHeight else target.landscapeRatio
        val currentWOverH = srcW.toFloat() / srcH.toFloat()

        if (abs(currentWOverH - desiredWOverH) <= 0.01f) {
            return CropRectInt(0, 0, srcW, srcH)
        }
        return if (currentWOverH > desiredWOverH) {
            val cropW = (srcH * desiredWOverH).roundToInt().coerceIn(1, srcW)
            CropRectInt(left = (srcW - cropW) / 2, top = 0, width = cropW, height = srcH)
        } else {
            val cropH = (srcW / desiredWOverH).roundToInt().coerceIn(1, srcH)
            CropRectInt(left = 0, top = (srcH - cropH) / 2, width = srcW, height = cropH)
        }
    }
}
