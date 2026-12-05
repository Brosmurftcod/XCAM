package com.xcam.camera.tracking

import android.graphics.Rect
import android.hardware.camera2.params.MeteringRectangle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

data class TrackedSubject(
    val isLocked: Boolean = false,
    /** Normalized [0..1] center X/Y and box size. */
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val width: Float = 0.16f,
    val height: Float = 0.16f,
    val velocityX: Float = 0f,
    val velocityY: Float = 0f,
    val confidence: Float = 0f
)

/**
 * Local ROI template + motion-prediction subject tracker.
 * Drives Camera2 AF/AE MeteringRectangles and supplies gentle centering offsets
 * during high-zoom video or Mirror Lock mode without erratic jumps.
 */
class SubjectTrackingEngine {

    private val _subject = MutableStateFlow(TrackedSubject())
    val subject: StateFlow<TrackedSubject> = _subject.asStateFlow()

    private var template: ByteArray? = null
    private var tplW = 0
    private var tplH = 0
    private val smoothing = 0.28f

    fun lockAtNormalized(nx: Float, ny: Float, boxSize: Float = 0.16f) {
        template = null // Captured on next luma frame
        _subject.value = TrackedSubject(
            isLocked = true,
            centerX = nx.coerceIn(0.08f, 0.92f),
            centerY = ny.coerceIn(0.08f, 0.92f),
            width = boxSize,
            height = boxSize,
            confidence = 1f
        )
    }

    fun unlock() {
        template = null
        _subject.value = TrackedSubject(isLocked = false)
    }

    fun updateFromLumaFrame(luma: ByteArray, frameW: Int, frameH: Int): TrackedSubject {
        val current = _subject.value
        if (!current.isLocked || luma.size < frameW * frameH) return current

        val boxW = (current.width * frameW).toInt().coerceIn(8, frameW / 3)
        val boxH = (current.height * frameH).toInt().coerceIn(8, frameH / 3)

        if (template == null || tplW != boxW || tplH != boxH) {
            val sx = (current.centerX * frameW - boxW / 2).toInt().coerceIn(0, frameW - boxW)
            val sy = (current.centerY * frameH - boxH / 2).toInt().coerceIn(0, frameH - boxH)
            template = extractPatch(luma, frameW, sx, sy, boxW, boxH)
            tplW = boxW
            tplH = boxH
            return current
        }

        val tpl = template ?: return current
        val predX = ((current.centerX + current.velocityX * 0.5f) * frameW).toInt()
        val predY = ((current.centerY + current.velocityY * 0.5f) * frameH).toInt()
        val searchR = (minOf(frameW, frameH) / 10).coerceIn(6, 24)

        var bestX = (predX - boxW / 2).coerceIn(0, frameW - boxW)
        var bestY = (predY - boxH / 2).coerceIn(0, frameH - boxH)
        var bestSad = Long.MAX_VALUE

        val minX = (predX - boxW / 2 - searchR).coerceAtLeast(0)
        val maxX = (predX - boxW / 2 + searchR).coerceAtMost(frameW - boxW)
        val minY = (predY - boxH / 2 - searchR).coerceAtLeast(0)
        val maxY = (predY - boxH / 2 + searchR).coerceAtMost(frameH - boxH)

        var y = minY
        while (y <= maxY) {
            var x = minX
            while (x <= maxX) {
                var sad = 0L
                var py = 0
                while (py < boxH) {
                    val fRow = (y + py) * frameW + x
                    val tRow = py * boxW
                    var px = 0
                    while (px < boxW) {
                        sad += abs((luma[fRow + px].toInt() and 0xFF) - (tpl[tRow + px].toInt() and 0xFF))
                        px += 2
                    }
                    py += 2
                }
                if (sad < bestSad) {
                    bestSad = sad
                    bestX = x
                    bestY = y
                }
                x += 2
            }
            y += 2
        }

        val samples = ((boxW + 1) / 2) * ((boxH + 1) / 2)
        val meanErr = bestSad.toFloat() / samples.coerceAtLeast(1)
        val conf = (1f - meanErr / 90f).coerceIn(0f, 1f)

        if (conf < 0.25f) {
            return current.copy(confidence = conf).also { _subject.value = it }
        }

        val measuredCx = (bestX + boxW * 0.5f) / frameW
        val measuredCy = (bestY + boxH * 0.5f) / frameH
        val smoothCx = current.centerX + (measuredCx - current.centerX) * smoothing
        val smoothCy = current.centerY + (measuredCy - current.centerY) * smoothing
        val vx = (smoothCx - current.centerX).coerceIn(-0.08f, 0.08f)
        val vy = (smoothCy - current.centerY).coerceIn(-0.08f, 0.08f)

        // Slow adaptive template update to handle gentle lighting changes
        if (conf > 0.72f) {
            val fresh = extractPatch(luma, frameW, bestX, bestY, boxW, boxH)
            for (i in tpl.indices) {
                val oldV = tpl[i].toInt() and 0xFF
                val newV = fresh[i].toInt() and 0xFF
                tpl[i] = ((oldV * 7 + newV) ushr 3).toByte()
            }
        }

        return current.copy(
            centerX = smoothCx,
            centerY = smoothCy,
            velocityX = vx,
            velocityY = vy,
            confidence = conf
        ).also { _subject.value = it }
    }

    fun toMeteringRectangle(activeArray: Rect): MeteringRectangle? {
        val s = _subject.value
        if (!s.isLocked) return null
        val cx = (s.centerX * activeArray.width()).toInt()
        val cy = (s.centerY * activeArray.height()).toInt()
        val hw = (s.width * activeArray.width() * 0.5f).toInt().coerceAtLeast(50)
        val hh = (s.height * activeArray.height() * 0.5f).toInt().coerceAtLeast(50)
        val rect = Rect(
            (cx - hw).coerceIn(0, activeArray.width() - 1),
            (cy - hh).coerceIn(0, activeArray.height() - 1),
            (cx + hw).coerceIn(1, activeArray.width()),
            (cy + hh).coerceIn(1, activeArray.height())
        )
        return MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 100)
    }

    fun centeringOffset(): Pair<Float, Float> {
        val s = _subject.value
        if (!s.isLocked || s.confidence < 0.35f) return 0f to 0f
        return (s.centerX - 0.5f) to (s.centerY - 0.5f)
    }

    private fun extractPatch(src: ByteArray, stride: Int, sx: Int, sy: Int, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h)
        for (row in 0 until h) {
            System.arraycopy(src, (sy + row) * stride + sx, out, row * w, w)
        }
        return out
    }
}
