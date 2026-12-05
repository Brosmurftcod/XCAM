package com.xcam.camera.imaging

import android.graphics.Bitmap
import kotlin.math.roundToInt

/**
 * Local pixel-level ImageProcessingEngine for adaptive unsharp masking,
 * Mertens-style simplified exposure fusion, and natural tone mapping.
 */
class ImageProcessingEngine {

    /**
     * Simple, artifact-resistant Mertens-inspired 3-frame HDR blend (under, mid, over).
     */
    fun mergeHdrFrames(under: IntArray, mid: IntArray, over: IntArray): IntArray {
        val n = minOf(under.size, mid.size, over.size)
        val out = IntArray(n)
        for (i in 0 until n) {
            val wU = wellExposedWeight(under[i])
            val wM = wellExposedWeight(mid[i]) * 1.25f
            val wO = wellExposedWeight(over[i])
            val wSum = (wU + wM + wO).coerceAtLeast(1e-4f)

            val r = (((under[i] ushr 16) and 0xFF) * wU + ((mid[i] ushr 16) and 0xFF) * wM + ((over[i] ushr 16) and 0xFF) * wO) / wSum
            val g = (((under[i] ushr 8) and 0xFF) * wU + ((mid[i] ushr 8) and 0xFF) * wM + ((over[i] ushr 8) and 0xFF) * wO) / wSum
            val b = ((under[i] and 0xFF) * wU + (mid[i] and 0xFF) * wM + (over[i] and 0xFF) * wO) / wSum

            out[i] = (0xFF shl 24) or
                (r.roundToInt().coerceIn(0, 255) shl 16) or
                (g.roundToInt().coerceIn(0, 255) shl 8) or
                b.roundToInt().coerceIn(0, 255)
        }
        return out
    }

    /**
     * Mild adaptive unsharp mask with threshold gating to avoid amplifying sensor noise.
     */
    fun adaptiveSharpen(src: Bitmap, amount: Float = 0.28f, threshold: Int = 10): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = pixels.copyOf()

        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val c = pixels[row + x]
                val up = pixels[row - w + x]
                val dn = pixels[row + w + x]
                val lf = pixels[row + x - 1]
                val rt = pixels[row + x + 1]

                val r = sharpenChannel((c ushr 16) and 0xFF, up ushr 16 and 0xFF, dn ushr 16 and 0xFF, lf ushr 16 and 0xFF, rt ushr 16 and 0xFF, amount, threshold)
                val g = sharpenChannel((c ushr 8) and 0xFF, up ushr 8 and 0xFF, dn ushr 8 and 0xFF, lf ushr 8 and 0xFF, rt ushr 8 and 0xFF, amount, threshold)
                val b = sharpenChannel(c and 0xFF, up and 0xFF, dn and 0xFF, lf and 0xFF, rt and 0xFF, amount, threshold)
                out[row + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun sharpenChannel(c: Int, u: Int, d: Int, l: Int, r: Int, amount: Float, threshold: Int): Int {
        val blur = (u + d + l + r) ushr 2
        val diff = c - blur
        if (kotlin.math.abs(diff) < threshold) return c
        return (c + diff * amount).roundToInt().coerceIn(0, 255)
    }

    private fun wellExposedWeight(argb: Int): Float {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val luma = 0.299f * r + 0.587f * g + 0.114f * b
        val d = luma - 0.5f
        return kotlin.math.exp(-(d * d) / 0.08f)
    }
}
