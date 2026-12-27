package com.example

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Exact Google-Lens-style per-line background inpainting, logo-safe glyph band isolation,
 * and high-contrast original ink sampling.
 */
object InPlaceBackgroundSampler {
    private const val MIN_CONTRAST_RATIO = 4.5f
    private val DARK_INK = Color.parseColor("#FF14171A")
    private val LIGHT_INK = Color.parseColor("#FFF8FAFC")

    fun sampleStyle(
        bitmap: Bitmap,
        bounds: Rect,
        lineRects: List<Rect>,
        screenWidth: Int,
        density: Float
    ): BlockVisualStyle {
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw <= 2 || bh <= 2 || bitmap.isRecycled) {
            return BlockVisualStyle()
        }

        val activeRects = if (lineRects.isNotEmpty()) lineRects else listOf(bounds)
        val padPx = (1.5f * density).toInt().coerceAtLeast(1)
        val patches = mutableListOf<LineInpaintPatch>()
        val bgSamplesForOverall = mutableListOf<Int>()

        for (rawLine in activeRects) {
            val padded = Rect(
                (rawLine.left - padPx).coerceIn(0, bw - 1),
                (rawLine.top - padPx).coerceIn(0, bh - 1),
                (rawLine.right + padPx).coerceIn(1, bw),
                (rawLine.bottom + padPx).coerceIn(1, bh)
            )
            if (padded.width() < 2 || padded.height() < 2) continue

            val patch = buildInterpolatedPatch(bitmap, padded, bw, bh)
            patches.add(LineInpaintPatch(padded, patch.first))
            bgSamplesForOverall.addAll(patch.second)
        }

        val dominantBg = if (bgSamplesForOverall.isNotEmpty()) {
            computeMedianColor(bgSamplesForOverall)
        } else {
            samplePerimeterBgColor(bitmap, bounds)
        }

        val bgLum = relativeLuminance(dominantBg)
        val pillBgColor = buildCrispPillColor(dominantBg, bgLum)
        val fallbackInk = if (bgLum < 0.45f) LIGHT_INK else DARK_INK

        val inkColor = sampleTopContrastInkColor(
            bitmap = bitmap,
            lineRects = activeRects,
            bgColor = dominantBg,
            bgLum = bgLum,
            fallbackInk = fallbackInk
        )

        val avgLineHeight = activeRects.map { it.height().toFloat() }.average().toFloat()
            .coerceAtLeast(10f * density)
        val isCenteredLabel = activeRects.size == 1 && bounds.width() < screenWidth * 0.32f

        return BlockVisualStyle(
            dominantBgColor = dominantBg,
            pillBgColor = pillBgColor,
            textColor = inkColor,
            avgOriginalLineHeight = avgLineHeight,
            isCenteredLabel = isCenteredLabel,
            linePatches = patches
        )
    }

    /**
     * Builds a compact (samples x 2) vertically-interpolated background patch from the 3px outer
     * margin immediately above and below [lineRect], using 3-pixel medians with perimeter fallback
     * whenever a neighbor icon or divider causes rgbDistance > 50.
     */
    private fun buildInterpolatedPatch(
        bitmap: Bitmap,
        lineRect: Rect,
        bw: Int,
        bh: Int
    ): Pair<Bitmap, List<Int>> {
        val left = lineRect.left.coerceIn(0, bw - 1)
        val right = lineRect.right.coerceIn(left + 1, bw)
        val top = lineRect.top.coerceIn(0, bh - 1)
        val bottom = lineRect.bottom.coerceIn(top + 1, bh)

        val width = right - left
        val cols = (width / 6).coerceIn(4, 48)
        val topRow = IntArray(cols)
        val bottomRow = IntArray(cols)

        val leftSamples = mutableListOf<Int>()
        val rightSamples = mutableListOf<Int>()
        val allTop = mutableListOf<Int>()
        val allBottom = mutableListOf<Int>()

        val yStep = max(1, (bottom - top) / 6)
        var y = top
        while (y < bottom) {
            leftSamples.add(sampleHorizontalMedian(bitmap, (left - 3).coerceIn(0, bw - 1), y, bw))
            rightSamples.add(sampleHorizontalMedian(bitmap, (right + 2).coerceIn(0, bw - 1), y, bw))
            y += yStep
        }
        val leftMedian = computeMedianColor(leftSamples)
        val rightMedian = computeMedianColor(rightSamples)

        for (i in 0 until cols) {
            val frac = if (cols == 1) 0.5f else i.toFloat() / (cols - 1).toFloat()
            val x = (left + frac * (width - 1)).toInt().coerceIn(0, bw - 1)
            val tColor = sampleVerticalMedian(bitmap, x, (top - 3).coerceIn(0, bh - 1), bh)
            val bColor = sampleVerticalMedian(bitmap, x, (bottom + 2).coerceIn(0, bh - 1), bh)
            topRow[i] = tColor
            bottomRow[i] = bColor
            allTop.add(tColor)
            allBottom.add(bColor)
        }

        val perimeterList = ArrayList<Int>(allTop.size + allBottom.size + 2)
        perimeterList.addAll(allTop)
        perimeterList.addAll(allBottom)
        perimeterList.add(leftMedian)
        perimeterList.add(rightMedian)
        val perimeterMedian = computeMedianColor(perimeterList)
        val bottomMedian = computeMedianColor(allBottom)
        val topMedian = computeMedianColor(allTop)

        // Replace outlier columns caused by nearby icons, badges, or divider lines
        for (i in 0 until cols) {
            val t = topRow[i]
            val b = bottomRow[i]
            val topBad = rgbDistance(t, perimeterMedian) > 50
            val botBad = rgbDistance(b, perimeterMedian) > 50
            if (topBad && !botBad) {
                topRow[i] = if (rgbDistance(b, bottomMedian) <= 50) b else perimeterMedian
            } else if (botBad && !topBad) {
                bottomRow[i] = if (rgbDistance(t, topMedian) <= 50) t else perimeterMedian
            } else if (topBad && botBad) {
                topRow[i] = perimeterMedian
                bottomRow[i] = perimeterMedian
            }
        }

        val patch = Bitmap.createBitmap(cols, 2, Bitmap.Config.ARGB_8888)
        patch.setPixels(topRow, 0, cols, 0, 0, cols, 1)
        patch.setPixels(bottomRow, 0, cols, 0, 1, cols, 1)

        val collected = ArrayList<Int>(cols * 2)
        for (c in topRow) collected.add(c)
        for (c in bottomRow) collected.add(c)
        return patch to collected
    }

    /**
     * Isolates tight horizontal glyph line bands strictly inside [nodeBounds] for scripts missed
     * by ML Kit OCR (e.g., Bangla/Cyrillic labels). NEVER returns oversized logo/icon regions!
     */
    fun isolateTightGlyphLineRects(
        bitmap: Bitmap,
        nodeBounds: Rect,
        textLength: Int,
        density: Float
    ): List<Rect> {
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw <= 4 || bh <= 4 || bitmap.isRecycled) return emptyList()

        val left = nodeBounds.left.coerceIn(0, bw - 1)
        val right = nodeBounds.right.coerceIn(left + 1, bw)
        val rawTop = nodeBounds.top.coerceIn(0, bh - 1)
        val rawBottom = nodeBounds.bottom.coerceIn(rawTop + 1, bh)
        val totalHeight = rawBottom - rawTop
        val totalWidth = right - left
        if (totalWidth < (12 * density).toInt() || totalHeight < (8 * density).toInt()) {
            return emptyList()
        }

        // Tall icon + short label (e.g., Home Screen app icon): search strictly the bottom text strip!
        val isTallIconLabel = totalHeight > (36f * density).toInt() && textLength <= 28
        val searchTop = if (isTallIconLabel) {
            (rawBottom - (26f * density).toInt()).coerceIn(rawTop, rawBottom - 1)
        } else {
            rawTop
        }
        val searchBottom = rawBottom

        val minBandH = (8f * density).toInt().coerceAtLeast(6)
        val maxBandH = (26f * density).toInt()
        val xStep = 2
        val minSpanPx = max(2, (2f * density).toInt())
        val maxSpanPx = max(5, (7f * density).toInt())

        val rowActive = BooleanArray(searchBottom - searchTop)
        val rowCount = rowActive.size

        for (ry in 0 until rowCount) {
            val y = searchTop + ry
            var transitions = 0
            var satSum = 0f
            var samples = 0
            var prevLum = relativeLuminance(bitmap.getPixel(left, y))
            var lastFlipX = left - maxSpanPx

            var x = left + xStep
            while (x < right) {
                val px = bitmap.getPixel(x, y)
                val lum = relativeLuminance(px)
                val hsvSat = approxSaturation(px)
                satSum += hsvSat
                samples++

                if (abs(lum - prevLum) > 0.24f) {
                    val dist = x - lastFlipX
                    if (dist in minSpanPx..maxSpanPx) {
                        transitions++
                    }
                    lastFlipX = x
                }
                prevLum = lum
                x += xStep
            }

            val avgSat = if (samples > 0) satSum / samples else 0f
            // Reject colorful/saturated icon rows & blank rows
            rowActive[ry] = transitions >= 3 && avgSat < 0.42f
        }

        // Group contiguous active rows into horizontal glyph bands
        val rawBands = mutableListOf<Pair<Int, Int>>()
        var inBand = false
        var bandStart = 0
        var gapTolerance = 0

        for (ry in 0 until rowCount) {
            if (rowActive[ry]) {
                if (!inBand) {
                    inBand = true
                    bandStart = ry
                }
                gapTolerance = 0
            } else if (inBand) {
                gapTolerance++
                if (gapTolerance > 2) {
                    val bandEnd = ry - gapTolerance
                    rawBands.add((searchTop + bandStart) to (searchTop + bandEnd + 1))
                    inBand = false
                }
            }
        }
        if (inBand) {
            rawBands.add((searchTop + bandStart) to (searchTop + rowCount))
        }

        val tightRects = mutableListOf<Rect>()
        for ((bt, bb) in rawBands) {
            val h = bb - bt
            // Strict height filter: never accept tall solid blobs/logos > 26dp
            if (h < minBandH || h > maxBandH) continue

            // Tighten left & right strictly to high-contrast stroke columns inside this band
            val bandBg = samplePerimeterBgColor(bitmap, Rect(left, bt, right, bb))
            var minX = right
            var maxX = left
            var activeCols = 0

            var x = left
            while (x < right) {
                var hits = 0
                var y = bt
                while (y < bb) {
                    if (rgbDistance(bitmap.getPixel(x, y), bandBg) > 48) {
                        hits++
                    }
                    y += 2
                }
                if (hits >= 1) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    activeCols++
                }
                x += 2
            }

            if (activeCols >= 3 && maxX > minX + (10 * density).toInt()) {
                tightRects.add(
                    Rect(
                        minX.coerceIn(0, bw - 1),
                        bt.coerceIn(0, bh - 1),
                        (maxX + 2).coerceIn(1, bw),
                        bb.coerceIn(1, bh)
                    )
                )
            }
        }

        return tightRects
    }

    fun samplePerimeterBgColor(bitmap: Bitmap, rect: Rect): Int {
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw <= 1 || bh <= 1 || bitmap.isRecycled) return Color.BLACK
        val left = (rect.left - 2).coerceIn(0, bw - 1)
        val right = (rect.right + 2).coerceIn(left + 1, bw)
        val top = (rect.top - 2).coerceIn(0, bh - 1)
        val bottom = (rect.bottom + 2).coerceIn(top + 1, bh)

        val samples = mutableListOf<Int>()
        val xStep = max(1, (right - left) / 14)
        var x = left
        while (x < right) {
            samples.add(bitmap.getPixel(x, top))
            samples.add(bitmap.getPixel(x, (bottom - 1).coerceIn(0, bh - 1)))
            x += xStep
        }
        val yStep = max(1, (bottom - top) / 6)
        var y = top
        while (y < bottom) {
            samples.add(bitmap.getPixel(left, y))
            samples.add(bitmap.getPixel((right - 1).coerceIn(0, bw - 1), y))
            y += yStep
        }
        return computeMedianColor(samples)
    }

    fun rgbDistance(c1: Int, c2: Int): Int {
        val dr = Color.red(c1) - Color.red(c2)
        val dg = Color.green(c1) - Color.green(c2)
        val db = Color.blue(c1) - Color.blue(c2)
        return abs(dr) + abs(dg) + abs(db)
    }

    private fun buildCrispPillColor(dominantBg: Int, bgLum: Float): Int {
        var r = Color.red(dominantBg)
        var g = Color.green(dominantBg)
        var b = Color.blue(dominantBg)
        if (bgLum >= 0.45f) {
            // Brighten 4% on light backgrounds
            r = (r + (255 - r) * 0.04f).toInt().coerceIn(0, 255)
            g = (g + (255 - g) * 0.04f).toInt().coerceIn(0, 255)
            b = (b + (255 - b) * 0.04f).toInt().coerceIn(0, 255)
        } else {
            // Darken 4% on dark backgrounds
            r = (r * 0.96f).toInt().coerceIn(0, 255)
            g = (g * 0.96f).toInt().coerceIn(0, 255)
            b = (b * 0.96f).toInt().coerceIn(0, 255)
        }
        return Color.argb(242, r, g, b)
    }

    /**
     * Picks ink color from the top 15% highest-contrast stroke pixels inside [lineRects].
     */
    private fun sampleTopContrastInkColor(
        bitmap: Bitmap,
        lineRects: List<Rect>,
        bgColor: Int,
        bgLum: Float,
        fallbackInk: Int
    ): Int {
        val bw = bitmap.width
        val bh = bitmap.height
        val candidates = ArrayList<Pair<Int, Int>>(128) // distance to bg -> pixel color

        for (r in lineRects) {
            val left = r.left.coerceIn(0, bw - 1)
            val right = r.right.coerceIn(left + 1, bw)
            val top = r.top.coerceIn(0, bh - 1)
            val bottom = r.bottom.coerceIn(top + 1, bh)
            val xStep = max(1, (right - left) / 28)
            val yStep = max(1, (bottom - top) / 10)

            var y = top
            while (y < bottom) {
                var x = left
                while (x < right) {
                    val px = bitmap.getPixel(x, y)
                    val dist = rgbDistance(px, bgColor)
                    if (dist > 60) {
                        candidates.add(dist to px)
                    }
                    x += xStep
                }
                y += yStep
            }
        }

        if (candidates.size < 6) return fallbackInk
        candidates.sortByDescending { it.first }
        val topCount = max(3, (candidates.size * 0.15f).toInt())
        val topPixels = candidates.take(topCount).map { it.second }
        val ink = computeMedianColor(topPixels)
        return if (contrastRatio(bgLum, relativeLuminance(ink)) >= MIN_CONTRAST_RATIO) {
            ink
        } else {
            fallbackInk
        }
    }

    private fun sampleVerticalMedian(bitmap: Bitmap, x: Int, centerY: Int, bh: Int): Int {
        val c1 = bitmap.getPixel(x, (centerY - 1).coerceIn(0, bh - 1))
        val c2 = bitmap.getPixel(x, centerY.coerceIn(0, bh - 1))
        val c3 = bitmap.getPixel(x, (centerY + 1).coerceIn(0, bh - 1))
        return medianOf3(c1, c2, c3)
    }

    private fun sampleHorizontalMedian(bitmap: Bitmap, centerX: Int, y: Int, bw: Int): Int {
        val c1 = bitmap.getPixel((centerX - 1).coerceIn(0, bw - 1), y)
        val c2 = bitmap.getPixel(centerX.coerceIn(0, bw - 1), y)
        val c3 = bitmap.getPixel((centerX + 1).coerceIn(0, bw - 1), y)
        return medianOf3(c1, c2, c3)
    }

    private fun medianOf3(a: Int, b: Int, c: Int): Int {
        val r = median3Int(Color.red(a), Color.red(b), Color.red(c))
        val g = median3Int(Color.green(a), Color.green(b), Color.green(c))
        val bl = median3Int(Color.blue(a), Color.blue(b), Color.blue(c))
        return Color.rgb(r, g, bl)
    }

    private fun median3Int(a: Int, b: Int, c: Int): Int =
        max(min(a, b), min(max(a, b), c))

    private fun computeMedianColor(colors: List<Int>): Int {
        if (colors.isEmpty()) return Color.parseColor("#FF0F172A")
        if (colors.size == 1) return colors[0]
        val rs = IntArray(colors.size) { Color.red(colors[it]) }.apply { sort() }
        val gs = IntArray(colors.size) { Color.green(colors[it]) }.apply { sort() }
        val bs = IntArray(colors.size) { Color.blue(colors[it]) }.apply { sort() }
        val mid = colors.size / 2
        return Color.rgb(rs[mid], gs[mid], bs[mid])
    }

    private fun approxSaturation(color: Int): Float {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val maxC = max(r, max(g, b))
        if (maxC == 0) return 0f
        val minC = min(r, min(g, b))
        return (maxC - minC).toFloat() / maxC.toFloat()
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
