package com.example

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Samples local background slices and high-contrast ink colors from the captured screenshot
 * so translated text blends seamlessly into native chat bubbles, gradients, and page themes.
 */
object InPlaceBackgroundSampler {
    const val SLICE_HEIGHT_PX = 7
    private const val OUTER_MARGIN_PX = 2
    private const val MIN_CONTRAST_RATIO = 4.2f

    private val DARK_INK = Color.parseColor("#FF111827")
    private val LIGHT_INK = Color.parseColor("#FFF8FAFC")

    fun sampleStyle(bitmap: Bitmap, bounds: Rect): BlockVisualStyle {
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw <= 1 || bh <= 1 || bitmap.isRecycled) {
            return BlockVisualStyle()
        }

        val left = (bounds.left - OUTER_MARGIN_PX).coerceIn(0, bw - 1)
        val right = (bounds.right + OUTER_MARGIN_PX).coerceIn(left + 1, bw)
        val top = (bounds.top - OUTER_MARGIN_PX).coerceIn(0, bh - 1)
        val bottom = (bounds.bottom + OUTER_MARGIN_PX).coerceIn(top + 1, bh)
        val width = right - left
        val height = bottom - top

        val sliceCount = max(1, (height + SLICE_HEIGHT_PX - 1) / SLICE_HEIGHT_PX)
        val sliceColors = IntArray(sliceCount)
        val overallBuckets = HashMap<Int, BucketAccum>(64)

        val xStep = max(1, width / 48)
        for (sliceIdx in 0 until sliceCount) {
            val syStart = (top + sliceIdx * SLICE_HEIGHT_PX).coerceIn(0, bh - 1)
            val syEnd = min(bottom, syStart + SLICE_HEIGHT_PX)
            val yStep = max(1, (syEnd - syStart) / 3)
            val sliceBuckets = HashMap<Int, BucketAccum>(32)

            var y = syStart
            while (y < syEnd) {
                var x = left
                while (x < right) {
                    val px = bitmap.getPixel(x, y)
                    addPixelToBucket(sliceBuckets, px)
                    addPixelToBucket(overallBuckets, px)
                    x += xStep
                }
                y += yStep
            }

            sliceColors[sliceIdx] = pickDominantColor(sliceBuckets)
        }

        val dominantBg = pickDominantColor(overallBuckets)
        val bgLuminance = relativeLuminance(dominantBg)
        val fallbackInk = if (bgLuminance < 0.45f) LIGHT_INK else DARK_INK

        // Sample high-contrast foreground ink pixels inside bounds to match native glyph tone
        val inkColor = sampleInkColor(
            bitmap = bitmap,
            left = bounds.left.coerceIn(0, bw - 1),
            top = bounds.top.coerceIn(0, bh - 1),
            right = bounds.right.coerceIn(1, bw),
            bottom = bounds.bottom.coerceIn(1, bh),
            bgColor = dominantBg,
            bgIsDark = bgLuminance < 0.45f,
            fallbackInk = fallbackInk
        )

        // Smooth any outlier slice that accidentally captured a dense stroke instead of background
        for (i in sliceColors.indices) {
            if (rgbDistance(sliceColors[i], dominantBg) > 55) {
                // Blend back toward nearest neighbor or overall dominant if slice looks noisy
                val prev = if (i > 0) sliceColors[i - 1] else dominantBg
                if (rgbDistance(prev, dominantBg) <= 55) {
                    sliceColors[i] = prev
                } else {
                    sliceColors[i] = dominantBg
                }
            }
        }

        return BlockVisualStyle(
            dominantBgColor = dominantBg,
            textColor = inkColor,
            sliceColors = sliceColors
        )
    }

    fun dominantBgColor(bitmap: Bitmap, rect: Rect): Int {
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw <= 1 || bh <= 1 || bitmap.isRecycled) return Color.BLACK
        val left = (rect.left - 2).coerceIn(0, bw - 1)
        val right = (rect.right + 2).coerceIn(left + 1, bw)
        val top = (rect.top - 2).coerceIn(0, bh - 1)
        val bottom = (rect.bottom + 2).coerceIn(top + 1, bh)
        val xStep = max(1, (right - left) / 28)
        val yStep = max(1, (bottom - top) / 10)
        val buckets = HashMap<Int, BucketAccum>(32)

        var y = top
        while (y < bottom) {
            var x = left
            while (x < right) {
                addPixelToBucket(buckets, bitmap.getPixel(x, y))
                x += xStep
            }
            y += yStep
        }
        return pickDominantColor(buckets)
    }

    /**
     * Tightens an overly wide Accessibility container Rect to the actual chat bubble / text ink
     * region by comparing horizontal pixel colors against the outer wallpaper edge strips.
     */
    fun tightenRectToBubbleOrInk(bitmap: Bitmap, rawBounds: Rect, screenWidth: Int): Rect? {
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw <= 4 || bh <= 4 || bitmap.isRecycled) return null

        val top = rawBounds.top.coerceIn(0, bh - 1)
        val bottom = rawBounds.bottom.coerceIn(top + 1, bh)
        val left = rawBounds.left.coerceIn(0, bw - 1)
        val right = rawBounds.right.coerceIn(left + 1, bw)
        val height = bottom - top
        val width = right - left
        if (height < 12 || width < 24) return null

        // Sample left & right margin wallpaper color across this row band
        val edgeWidth = min(14, max(4, width / 18))
        val edgeBuckets = HashMap<Int, BucketAccum>(24)
        val yStep = max(1, height / 14)
        var y = top
        while (y < bottom) {
            for (dx in 0 until edgeWidth step 2) {
                addPixelToBucket(edgeBuckets, bitmap.getPixel((left + dx).coerceIn(0, bw - 1), y))
                addPixelToBucket(
                    edgeBuckets,
                    bitmap.getPixel((right - 1 - dx).coerceIn(0, bw - 1), y)
                )
            }
            y += yStep
        }
        val edgeBg = pickDominantColor(edgeBuckets)

        // Find horizontal span where pixels differ noticeably from the edge wallpaper
        val xStep = 3
        val threshold = 22
        var minActiveX = right
        var maxActiveX = left
        var activeCols = 0

        var x = left
        while (x < right) {
            var diffCount = 0
            var sampleCount = 0
            var sy = top
            while (sy < bottom) {
                if (rgbDistance(bitmap.getPixel(x, sy), edgeBg) > threshold) {
                    diffCount++
                }
                sampleCount++
                sy += yStep
            }
            if (sampleCount > 0 && diffCount.toFloat() / sampleCount >= 0.18f) {
                if (x < minActiveX) minActiveX = x
                if (x > maxActiveX) maxActiveX = x
                activeCols++
            }
            x += xStep
        }

        if (activeCols < 4 || maxActiveX <= minActiveX) return null

        val tightenedWidth = maxActiveX - minActiveX
        // Reject if tightening barely worked and still spans > 90% of screen width uniformly
        if (tightenedWidth > (screenWidth * 0.88f).toInt()) return null

        // Now tighten vertically inside the detected bubble span
        var minActiveY = bottom
        var maxActiveY = top
        val innerBgBuckets = HashMap<Int, BucketAccum>(24)
        val bxStep = max(1, tightenedWidth / 24)
        var vy = top
        while (vy < bottom) {
            var bx = minActiveX
            while (bx < maxActiveX) {
                addPixelToBucket(innerBgBuckets, bitmap.getPixel(bx.coerceIn(0, bw - 1), vy))
                bx += bxStep
            }
            vy += max(1, height / 16)
        }
        val bubbleBg = pickDominantColor(innerBgBuckets)

        var sy = top
        while (sy < bottom) {
            var inkHits = 0
            var bx = minActiveX
            while (bx < maxActiveX) {
                val px = bitmap.getPixel(bx.coerceIn(0, bw - 1), sy)
                if (rgbDistance(px, edgeBg) > threshold || rgbDistance(px, bubbleBg) > 38) {
                    inkHits++
                }
                bx += bxStep
            }
            if (inkHits >= 2) {
                if (sy < minActiveY) minActiveY = sy
                if (sy > maxActiveY) maxActiveY = sy
            }
            sy += 2
        }

        val finalTop = if (minActiveY < maxActiveY) minActiveY else top
        val finalBottom = if (minActiveY < maxActiveY) maxActiveY else bottom
        val rect = Rect(
            (minActiveX + 4).coerceIn(0, bw - 1),
            (finalTop + 2).coerceIn(0, bh - 1),
            (maxActiveX - 4).coerceIn(1, bw),
            (finalBottom - 2).coerceIn(1, bh)
        )
        return if (rect.width() >= 20 && rect.height() >= 14) rect else null
    }

    fun rgbDistance(c1: Int, c2: Int): Int {
        val dr = Color.red(c1) - Color.red(c2)
        val dg = Color.green(c1) - Color.green(c2)
        val db = Color.blue(c1) - Color.blue(c2)
        return abs(dr) + abs(dg) + abs(db)
    }

    private fun sampleInkColor(
        bitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        bgColor: Int,
        bgIsDark: Boolean,
        fallbackInk: Int
    ): Int {
        val width = right - left
        val height = bottom - top
        if (width < 4 || height < 4) return fallbackInk

        val xStep = max(1, width / 40)
        val yStep = max(1, height / 16)
        val bgLum = relativeLuminance(bgColor)
        val inkBuckets = HashMap<Int, BucketAccum>(24)

        var y = top
        while (y < bottom) {
            var x = left
            while (x < right) {
                val px = bitmap.getPixel(x, y)
                val dist = rgbDistance(px, bgColor)
                if (dist > 95) {
                    val lum = relativeLuminance(px)
                    val validDirection = if (bgIsDark) lum > bgLum + 0.25f else lum < bgLum - 0.20f
                    if (validDirection) {
                        addPixelToBucket(inkBuckets, px)
                    }
                }
                x += xStep
            }
            y += yStep
        }

        if (inkBuckets.isEmpty()) return fallbackInk
        val candidate = pickDominantColor(inkBuckets)
        val contrast = contrastRatio(bgLum, relativeLuminance(candidate))
        return if (contrast >= MIN_CONTRAST_RATIO) candidate else fallbackInk
    }

    private class BucketAccum(
        var count: Int = 0,
        var sumR: Long = 0,
        var sumG: Long = 0,
        var sumB: Long = 0
    )

    private fun addPixelToBucket(buckets: HashMap<Int, BucketAccum>, pixel: Int) {
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        // 16-level RGB quantization per channel (12-bit key)
        val key = ((r ushr 4) shl 8) or ((g ushr 4) shl 4) or (b ushr 4)
        val acc = buckets[key]
        if (acc == null) {
            buckets[key] = BucketAccum(1, r.toLong(), g.toLong(), b.toLong())
        } else {
            acc.count++
            acc.sumR += r
            acc.sumG += g
            acc.sumB += b
        }
    }

    private fun pickDominantColor(buckets: HashMap<Int, BucketAccum>): Int {
        var best: BucketAccum? = null
        for (acc in buckets.values) {
            if (best == null || acc.count > best.count) {
                best = acc
            }
        }
        if (best == null || best.count == 0) return Color.parseColor("#FF0F172A")
        val r = (best.sumR / best.count).toInt().coerceIn(0, 255)
        val g = (best.sumG / best.count).toInt().coerceIn(0, 255)
        val b = (best.sumB / best.count).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun relativeLuminance(color: Int): Float {
        val r = Color.red(color) / 255f
        val g = Color.green(color) / 255f
        val b = Color.blue(color) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    private fun contrastRatio(l1: Float, l2: Float): Float {
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05f) / (darker + 0.05f)
    }
}
