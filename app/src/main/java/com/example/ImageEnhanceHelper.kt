package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fast native bitmap enhancement helpers for blurry, low-resolution, and glare-washed text:
 * - Contrast-boosted grayscale pass (luminance + 1.65x gain around midtones)
 * - 2.0x upscaled region crop (clamped max 2600px) with local contrast stretch & 3x3 unsharp mask
 */
object ImageEnhanceHelper {

    /**
     * Generates a fast contrast-boosted grayscale copy using ColorMatrixColorFilter
     * (luminance desaturation + 1.65f contrast gain around midtone 128).
     * Caller MUST recycle the returned bitmap immediately after OCR finishes.
     */
    fun createContrastGrayscale(source: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val gray = ColorMatrix().apply { setSaturation(0f) }
        val gain = 1.65f
        val offset = 128f * (1f - gain)
        val contrast = ColorMatrix(
            floatArrayOf(
                gain, 0f, 0f, 0f, offset,
                0f, gain, 0f, 0f, offset,
                0f, 0f, gain, 0f, offset,
                0f, 0f, 0f, 1f, 0f
            )
        )
        gray.postConcat(contrast)

        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(gray)
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return out
    }

    /**
     * Crops [cropRect] from [source], upscales by 2.0x (clamped max 2600px on the longest side),
     * applies local histogram contrast stretch (2nd..98th percentile) and a 3x3 unsharp mask
     * for faint/blurry text and phone number recovery.
     */
    fun createSharpenedZoomCrop(source: Bitmap, cropRect: Rect): Bitmap? {
        if (source.isRecycled || source.width <= 4 || source.height <= 4) return null
        val left = cropRect.left.coerceIn(0, source.width - 2)
        val top = cropRect.top.coerceIn(0, source.height - 2)
        val right = cropRect.right.coerceIn(left + 2, source.width)
        val bottom = cropRect.bottom.coerceIn(top + 2, source.height)
        val cw = right - left
        val ch = bottom - top
        if (cw < 8 || ch < 8) return null

        val cropped = try {
            Bitmap.createBitmap(source, left, top, cw, ch)
        } catch (_: OutOfMemoryError) {
            return null
        }

        val rawMaxDim = max(cw, ch).toFloat()
        var scale = 2.0f
        if (rawMaxDim * scale > 2600f) {
            scale = 2600f / rawMaxDim
        }
        val outW = max(16, (cw * scale).roundToInt())
        val outH = max(16, (ch * scale).roundToInt())

        val scaled = if (outW != cw || outH != ch) {
            val s = try {
                Bitmap.createScaledBitmap(cropped, outW, outH, true)
            } catch (_: OutOfMemoryError) {
                if (!cropped.isRecycled) cropped.recycle()
                return null
            }
            if (s !== cropped && !cropped.isRecycled) {
                cropped.recycle()
            }
            s
        } else {
            cropped
        }

        // Convert to mutable ARGB_8888 copy for enhancement, recycle intermediate
        return try {
            val enhanced = applyContrastStretchAndUnsharp(scaled)
            if (enhanced !== scaled && !scaled.isRecycled) {
                scaled.recycle()
            }
            enhanced
        } catch (_: OutOfMemoryError) {
            scaled
        }
    }

    private fun applyContrastStretchAndUnsharp(bitmap: Bitmap): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val total = w * h
        if (total <= 16) return bitmap

        val src = IntArray(total)
        bitmap.getPixels(src, 0, w, 0, 0, w, h)

        // 1. Sample luminance histogram (strided for speed on large crops)
        val hist = IntArray(256)
        val stride = max(1, total / 60_000)
        var sampledCount = 0
        var idx = 0
        while (idx < total) {
            val c = src[idx]
            val l = ((((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8)
                .coerceIn(0, 255)
            hist[l]++
            sampledCount++
            idx += stride
        }

        val lowCut = max(1, (sampledCount * 0.02f).toInt())
        val highCut = max(1, (sampledCount * 0.98f).toInt())
        var acc = 0
        var pLow = 0
        for (v in 0..255) {
            acc += hist[v]
            if (acc >= lowCut) {
                pLow = v
                break
            }
        }
        acc = 0
        var pHigh = 255
        for (v in 0..255) {
            acc += hist[v]
            if (acc >= highCut) {
                pHigh = v
                break
            }
        }

        val doStretch = (pHigh - pLow) in 12..225
        val stretchScale = if (doStretch) 255f / (pHigh - pLow).toFloat() else 1f
        val lut = IntArray(256) { v ->
            if (!doStretch) v else ((v - pLow) * stretchScale).roundToInt().coerceIn(0, 255)
        }

        // Apply LUT contrast stretch in-place
        if (doStretch) {
            for (i in 0 until total) {
                val c = src[i]
                val r = lut[(c shr 16) and 0xFF]
                val g = lut[(c shr 8) and 0xFF]
                val b = lut[c and 0xFF]
                src[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        // 2. Fast 3x3 unsharp-mask kernel: center + amount*(4*c - n - s - e - w)
        val dst = IntArray(total)
        // Copy border rows/cols unchanged
        System.arraycopy(src, 0, dst, 0, w)
        System.arraycopy(src, (h - 1) * w, dst, (h - 1) * w, w)

        val amount = 0.72f
        for (y in 1 until h - 1) {
            val rowOff = y * w
            dst[rowOff] = src[rowOff]
            dst[rowOff + w - 1] = src[rowOff + w - 1]
            for (x in 1 until w - 1) {
                val p = rowOff + x
                val c = src[p]
                val n = src[p - w]
                val s = src[p + w]
                val l = src[p - 1]
                val rPx = src[p + 1]

                val cr = (c shr 16) and 0xFF
                val cg = (c shr 8) and 0xFF
                val cb = c and 0xFF

                val lapR = 4 * cr - ((n shr 16) and 0xFF) - ((s shr 16) and 0xFF) - ((l shr 16) and 0xFF) - ((rPx shr 16) and 0xFF)
                val lapG = 4 * cg - ((n shr 8) and 0xFF) - ((s shr 8) and 0xFF) - ((l shr 8) and 0xFF) - ((rPx shr 8) and 0xFF)
                val lapB = 4 * cb - (n and 0xFF) - (s and 0xFF) - (l and 0xFF) - (rPx and 0xFF)

                val nr = min(255, max(0, (cr + lapR * amount).toInt()))
                val ng = min(255, max(0, (cg + lapG * amount).toInt()))
                val nb = min(255, max(0, (cb + lapB * amount).toInt()))
                dst[p] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(dst, 0, w, 0, 0, w, h)
        return out
    }
}
