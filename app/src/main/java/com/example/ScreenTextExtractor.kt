package com.example

import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Logo-safe OCR-first text extractor:
 * 1. ML Kit Text.Line rects are the primary geometry authority (naturally excludes logos/icons).
 * 2. AccessibilityNodeInfo bounds are NEVER painted directly over icons or labels!
 *    - Latin/English/Chinese-only Accessibility nodes are ignored completely in favor of OCR lines.
 *    - Bangla/Cyrillic/Arabic/Devanagari/etc. nodes use either:
 *        (Case A) colliding OCR line rects (discarding garbled OCR text, keeping clean Unicode text), OR
 *        (Case B) tight glyph bands isolated strictly by pixel stroke transitions (<= 26dp high, rejecting logos).
 * 3. Consecutive lines are grouped into clean paragraphs while preserving individual originalLineRects.
 */
object ScreenTextExtractor {

    private val EXCLUDED_PACKAGES = setOf(
        "com.android.systemui",
        "com.iqoo.quickassist"
    )

    private val TIMESTAMP_REGEX = Regex(
        "^\\s*[✓✔vV?]*\\s*\\d{1,2}:\\d{2}(\\s*([aApP][mM]|[vV✓✔ডিভি]+))?\\s*$"
    )

    private val SPEED_OR_SIGNAL_REGEX = Regex(
        "^\\s*[\\d.,]+\\s*(KB/s|MB/s|B/s|4G|5G|LTE|%)\\s*$",
        RegexOption.IGNORE_CASE
    )

    private val SHORT_NON_PHONE_NUMERIC_REGEX = Regex(
        "^[\\d.,+$€£৳%\\-:/()\\s]+$"
    )

    private val SENT_RECEIVED_SUFFIX = Regex(
        "(?i),?\\s*(sent|received)\\s+at\\s+\\d{1,2}:\\d{2}.*$"
    )
    private val SEEN_SUFFIX = Regex("(?i),?\\s*seen(\\s+at.*)?$")
    private val REACTED_SUFFIX = Regex("(?i),?\\s*[^,.]+reacted with.*$")
    private val UNREAD_PREFIX = Regex("(?i)^unread messages\\.?\\s*")
    private val TRAILING_TIMESTAMP = Regex(",?\\s*\\d{1,2}:\\d{2}(\\s*[aApP][mM])?\\s*$")

    data class RawNodeBlock(
        val text: String,
        val bounds: Rect
    )

    data class RawOcrLine(
        val text: String,
        val bounds: Rect,
        val bgColor: Int = 0
    )

    fun collectAccessibilityBlocks(
        service: QuickAccessibilityService,
        screenWidth: Int,
        screenHeight: Int,
        statusBarCutoffY: Int,
        navBarCutoffY: Int
    ): List<RawNodeBlock> {
        val results = mutableListOf<RawNodeBlock>()
        val seen = mutableSetOf<String>()
        try {
            val windows = service.windows ?: emptyList()
            for (window in windows) {
                val root = window.root ?: continue
                val pkg = root.packageName?.toString().orEmpty()
                if (pkg == service.packageName || pkg in EXCLUDED_PACKAGES) continue
                traverseNode(root, results, seen, screenWidth, screenHeight, statusBarCutoffY, navBarCutoffY)
            }
            if (results.isEmpty()) {
                val activeRoot = service.rootInActiveWindow
                val pkg = activeRoot?.packageName?.toString().orEmpty()
                if (activeRoot != null && pkg != service.packageName && pkg !in EXCLUDED_PACKAGES) {
                    traverseNode(
                        activeRoot,
                        results,
                        seen,
                        screenWidth,
                        screenHeight,
                        statusBarCutoffY,
                        navBarCutoffY
                    )
                }
            }
        } catch (_: Exception) {
        }
        return results
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo,
        out: MutableList<RawNodeBlock>,
        seen: MutableSet<String>,
        screenWidth: Int,
        screenHeight: Int,
        statusBarCutoffY: Int,
        navBarCutoffY: Int
    ) {
        if (!node.isVisibleToUser) return

        val nodeText = node.text?.toString()?.trim().orEmpty()
        val hasChildText = hasAnyVisibleDescendantText(node)

        var selectedRaw = ""
        var usedContentDesc = false
        if (nodeText.isNotEmpty()) {
            selectedRaw = nodeText
        } else if (!hasChildText) {
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (desc.isNotEmpty()) {
                selectedRaw = desc
                usedContentDesc = true
            }
        }

        if (selectedRaw.isNotEmpty()) {
            val cleaned = if (usedContentDesc) {
                cleanAccessibilityMetadata(selectedRaw)
            } else {
                selectedRaw.replace(Regex("\\s+"), " ").trim()
            }

            // ONLY collect Accessibility nodes carrying scripts NOT reliably read by Chinese+Latin ML Kit
            if (isTranslatableText(cleaned) && needsUnicodeAccessibilityFallback(cleaned)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val clamped = clampRect(rect, screenWidth, screenHeight)
                if (isInsideSafeContentArea(clamped, statusBarCutoffY, navBarCutoffY) &&
                    clamped.width() >= 14 && clamped.height() >= 10
                ) {
                    val key = "${clamped.left / 12}_${clamped.top / 12}_$cleaned"
                    if (seen.add(key)) {
                        out.add(RawNodeBlock(cleaned, clamped))
                    }
                }
            }
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = node.getChild(i) ?: continue
            traverseNode(child, out, seen, screenWidth, screenHeight, statusBarCutoffY, navBarCutoffY)
        }
    }

    private fun hasAnyVisibleDescendantText(node: AccessibilityNodeInfo, depth: Int = 0): Boolean {
        if (depth > 6) return false
        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = node.getChild(i) ?: continue
            if (!child.isVisibleToUser) continue
            if (!child.text.isNullOrBlank()) return true
            if (hasAnyVisibleDescendantText(child, depth + 1)) return true
        }
        return false
    }

    private fun cleanAccessibilityMetadata(raw: String): String {
        var s = raw.replace(Regex("\\s+"), " ").trim()
        s = UNREAD_PREFIX.replace(s, "")
        s = SENT_RECEIVED_SUFFIX.replace(s, "")
        s = REACTED_SUFFIX.replace(s, "")
        s = SEEN_SUFFIX.replace(s, "")
        s = TRAILING_TIMESTAMP.replace(s, "")
        s = s.trim(' ', ',', ';', '.', '·', '•')
        return s.trim()
    }

    fun reconcileAndStyleBlocks(
        bitmap: Bitmap,
        rawOcrLines: List<RawOcrLine>,
        a11yBlocks: List<RawNodeBlock>,
        statusBarCutoffY: Int,
        navBarCutoffY: Int,
        density: Float
    ): List<DetectedTextBlock> {
        val screenWidth = bitmap.width
        val screenHeight = bitmap.height
        val minLineHeightPx = (7f * density).toInt().coerceAtLeast(8)

        // 1. Collect valid OCR Text.Line rects (visual geometry authority!)
        val validOcrLines = rawOcrLines.mapNotNull { line ->
            val clamped = clampRect(line.bounds, screenWidth, screenHeight)
            val cleaned = line.text.replace(Regex("\\s+"), " ").trim()
            if (!isInsideSafeContentArea(clamped, statusBarCutoffY, navBarCutoffY)) return@mapNotNull null
            if (!isTranslatableText(cleaned)) return@mapNotNull null
            if (clamped.height() < minLineHeightPx || clamped.width() < 12) return@mapNotNull null
            val bg = InPlaceBackgroundSampler.samplePerimeterBgColor(bitmap, clamped)
            RawOcrLine(cleaned, clamped, bg)
        }

        val ocrAlive = BooleanArray(validOcrLines.size) { true }
        val resultCandidates = mutableListOf<DetectedTextBlock>()
        var nextId = 1

        // 2. Reconcile non-Latin/non-Chinese Accessibility nodes (Bangla, Cyrillic, Arabic, Devanagari, etc.)
        for (a11y in a11yBlocks) {
            if (!isInsideSafeContentArea(a11y.bounds, statusBarCutoffY, navBarCutoffY)) continue
            if (a11y.bounds.height() > (screenHeight * 0.55f).toInt()) continue

            val collidingOcrIndices = validOcrLines.indices.filter { idx ->
                ocrAlive[idx] && isOcrInsideNode(a11y.bounds, validOcrLines[idx].bounds)
            }

            if (collidingOcrIndices.isNotEmpty()) {
                // Case A: ML Kit already located the exact text line pixels! Discard garbled OCR strings,
                // keep clean Unicode text, and strictly use the OCR line rects (NEVER node.bounds!).
                val lineRects = collidingOcrIndices.map { Rect(validOcrLines[it].bounds) }
                    .sortedWith(compareBy({ it.top }, { it.left }))
                for (idx in collidingOcrIndices) {
                    ocrAlive[idx] = false
                }
                val unionRect = computeUnionRect(lineRects)
                resultCandidates.add(
                    DetectedTextBlock(
                        id = nextId++,
                        originalText = a11y.text,
                        bounds = unionRect,
                        originalLineRects = lineRects,
                        fromOcr = false
                    )
                )
            } else {
                // Case B: Zero OCR lines inside node.bounds — isolate tight glyph line bands ONLY
                // (never returns oversized icon/logo rects!). If none found, skip visual overpaint!
                val tightBands = InPlaceBackgroundSampler.isolateTightGlyphLineRects(
                    bitmap = bitmap,
                    nodeBounds = a11y.bounds,
                    textLength = a11y.text.length,
                    density = density
                )
                if (tightBands.isNotEmpty()) {
                    val unionRect = computeUnionRect(tightBands)
                    resultCandidates.add(
                        DetectedTextBlock(
                            id = nextId++,
                            originalText = a11y.text,
                            bounds = unionRect,
                            originalLineRects = tightBands,
                            fromOcr = false
                        )
                    )
                }
            }
        }

        // 3. Group surviving OCR lines into clean paragraphs while preserving individual originalLineRects
        val survivingOcrLines = validOcrLines.filterIndexed { idx, _ -> ocrAlive[idx] }
        val groupedOcrBlocks = groupOcrLinesIntoParagraphs(survivingOcrLines, density)
        for (grp in groupedOcrBlocks) {
            resultCandidates.add(
                DetectedTextBlock(
                    id = nextId++,
                    originalText = grp.text,
                    bounds = grp.bounds,
                    originalLineRects = grp.lineRects,
                    fromOcr = true
                )
            )
        }

        // 4. Final strict non-overlap pass (containment > 0.25f)
        val prioritized = resultCandidates.sortedWith(
            compareBy<DetectedTextBlock>(
                { if (!it.fromOcr) 0 else 1 },
                { it.bounds.width().toLong() * it.bounds.height().toLong() }
            )
        )

        val finalBlocks = mutableListOf<DetectedTextBlock>()
        for (candidate in prioritized) {
            val overlapsExisting = finalBlocks.any { kept ->
                containmentRatio(kept.bounds, candidate.bounds) > 0.25f
            }
            if (!overlapsExisting) {
                finalBlocks.add(candidate)
            }
        }

        // 5. Sort reading order and compute Google-Lens per-line background patches + ink color ONCE
        return finalBlocks
            .sortedWith(compareBy({ it.bounds.top / 20 }, { it.bounds.left }))
            .take(90)
            .mapIndexed { idx, block ->
                val style = InPlaceBackgroundSampler.sampleStyle(
                    bitmap = bitmap,
                    bounds = block.bounds,
                    lineRects = block.originalLineRects,
                    screenWidth = screenWidth,
                    density = density
                )
                block.copy(id = idx + 1, visualStyle = style)
            }
    }

    /**
     * Merges [secondary] OCR lines into [primary], keeping only lines whose bounding box
     * has IoU < [iouThreshold] against every line already in [out].
     */
    fun mergeOcrLinesByIoU(
        primary: List<RawOcrLine>,
        secondary: List<RawOcrLine>,
        iouThreshold: Float = 0.25f
    ): List<RawOcrLine> {
        val merged = ArrayList<RawOcrLine>(primary.size + secondary.size)
        for (line in primary) {
            val dup = merged.any { existing ->
                computeIoU(existing.bounds, line.bounds) >= iouThreshold
            }
            if (!dup) merged.add(line)
        }
        for (candidate in secondary) {
            val overlaps = merged.any { existing ->
                computeIoU(existing.bounds, candidate.bounds) >= iouThreshold
            }
            if (!overlaps) {
                merged.add(candidate)
            }
        }
        return merged
    }

    /**
     * Builds styled [DetectedTextBlock]s from newly recovered zoomed super-scan lines,
     * skipping any line overlapping existing blocks (IoU >= 0.25f or strong containment).
     */
    fun buildRecoveredBlocks(
        fullScreenshot: Bitmap,
        recoveredOcrLines: List<RawOcrLine>,
        existingBlocks: List<DetectedTextBlock>,
        statusBarCutoffY: Int,
        navBarCutoffY: Int,
        density: Float
    ): List<DetectedTextBlock> {
        val bw = fullScreenshot.width
        val bh = fullScreenshot.height
        val nextStartId = (existingBlocks.maxOfOrNull { it.id } ?: 0) + 1
        val kept = mutableListOf<RawOcrLine>()

        for (line in recoveredOcrLines) {
            val clamped = clampRect(line.bounds, bw, bh)
            val cleaned = line.text.replace(Regex("\\s+"), " ").trim()
            if (!isInsideSafeContentArea(clamped, statusBarCutoffY, navBarCutoffY)) continue
            if (!isTranslatableText(cleaned)) continue
            if (clamped.width() < 8 || clamped.height() < 6) continue

            val overlapsExistingBlock = existingBlocks.any { block ->
                block.originalLineRects.any { r ->
                    computeIoU(r, clamped) >= 0.25f || containmentRatio(r, clamped) >= 0.65f
                }
            }
            if (overlapsExistingBlock) continue

            val overlapsNew = kept.any { computeIoU(it.bounds, clamped) >= 0.25f }
            if (!overlapsNew) {
                kept.add(RawOcrLine(cleaned, clamped))
            }
        }

        if (kept.isEmpty()) return emptyList()

        return kept
            .sortedWith(compareBy({ it.bounds.top / 16 }, { it.bounds.left }))
            .mapIndexed { idx, line ->
                val lineRects = listOf(Rect(line.bounds))
                val style = InPlaceBackgroundSampler.sampleStyle(
                    bitmap = fullScreenshot,
                    bounds = line.bounds,
                    lineRects = lineRects,
                    screenWidth = bw,
                    density = density
                )
                DetectedTextBlock(
                    id = nextStartId + idx,
                    originalText = line.text,
                    bounds = Rect(line.bounds),
                    originalLineRects = lineRects,
                    fromOcr = true,
                    visualStyle = style
                )
            }
    }

    private data class GroupedParagraph(
        var text: String,
        val bounds: Rect,
        val lineRects: MutableList<Rect>,
        val bgColor: Int,
        var lastLineBottom: Int,
        var lastLineHeight: Int,
        var lastLineLeft: Int,
        var lastLineRight: Int
    )

    private fun groupOcrLinesIntoParagraphs(
        lines: List<RawOcrLine>,
        density: Float
    ): List<GroupedParagraph> {
        if (lines.isEmpty()) return emptyList()
        val sorted = lines.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
        val maxLeftDiffPx = (18f * density).toInt()
        val maxCenterDiffPx = (16f * density).toInt()
        val groups = mutableListOf<GroupedParagraph>()

        for (line in sorted) {
            val lRect = line.bounds
            val lineHeight = max(1, lRect.height())
            val lineCenterX = (lRect.left + lRect.right) / 2

            val matchingGroup = groups.lastOrNull { grp ->
                // Sampled perimeter background colors must match closely (< 26)
                if (InPlaceBackgroundSampler.rgbDistance(grp.bgColor, line.bgColor) >= 26) {
                    return@lastOrNull false
                }

                // Line heights must match within ±28%
                val minH = min(grp.lastLineHeight, lineHeight).toFloat()
                val maxH = max(grp.lastLineHeight, lineHeight).toFloat()
                if (minH / maxH < 0.72f) return@lastOrNull false

                // Vertical gap < 0.75 * avgLineHeight
                val avgHeight = (grp.lastLineHeight + lineHeight) / 2f
                val vGap = lRect.top - grp.lastLineBottom
                if (vGap < -avgHeight * 0.30f || vGap >= avgHeight * 0.75f) {
                    return@lastOrNull false
                }

                // Horizontal X-interval overlap prevents merging adjacent Home Screen grid columns
                val overlapX = min(grp.lastLineRight, lRect.right) - max(grp.lastLineLeft, lRect.left)
                val narrowerW = max(1, min(grp.lastLineRight - grp.lastLineLeft, lRect.width()))
                if (overlapX.toFloat() / narrowerW.toFloat() < 0.40f) {
                    return@lastOrNull false
                }

                // Left edges align within 18dp OR centered single column aligns within 16dp
                val grpCenterX = (grp.lastLineLeft + grp.lastLineRight) / 2
                val leftAligned = abs(grp.lastLineLeft - lRect.left) <= maxLeftDiffPx
                val centerAligned = abs(grpCenterX - lineCenterX) <= maxCenterDiffPx
                leftAligned || centerAligned
            }

            if (matchingGroup != null) {
                matchingGroup.text = "${matchingGroup.text} ${line.text}".trim()
                matchingGroup.bounds.union(lRect)
                matchingGroup.lineRects.add(Rect(lRect))
                matchingGroup.lastLineBottom = max(matchingGroup.lastLineBottom, lRect.bottom)
                matchingGroup.lastLineHeight = lineHeight
                matchingGroup.lastLineLeft = lRect.left
                matchingGroup.lastLineRight = lRect.right
            } else {
                groups.add(
                    GroupedParagraph(
                        text = line.text,
                        bounds = Rect(lRect),
                        lineRects = mutableListOf(Rect(lRect)),
                        bgColor = line.bgColor,
                        lastLineBottom = lRect.bottom,
                        lastLineHeight = lineHeight,
                        lastLineLeft = lRect.left,
                        lastLineRight = lRect.right
                    )
                )
            }
        }
        return groups
    }

    /**
     * Only Bangla, Cyrillic, Arabic, Devanagari, Thai, Hebrew, Korean, and Japanese Kana
     * consult AccessibilityNodeInfo for clean Unicode text. Pure Latin/Chinese uses OCR directly.
     */
    private fun needsUnicodeAccessibilityFallback(text: String): Boolean = text.any { ch ->
        ch.code in 0x0980..0x09FF || // Bangla (essential for bn -> en!)
            ch.code in 0x0400..0x04FF || // Cyrillic (Russian, Ukrainian, etc.)
            ch.code in 0x0600..0x06FF || // Arabic
            ch.code in 0x0900..0x097F || // Devanagari (Hindi)
            ch.code in 0x0E00..0x0E7F || // Thai
            ch.code in 0x0590..0x05FF || // Hebrew
            ch.code in 0xAC00..0xD7AF || // Korean Hangul
            ch.code in 0x1100..0x11FF || // Korean Jamo
            ch.code in 0x3040..0x30FF    // Japanese Kana
    }

    private fun isOcrInsideNode(nodeBounds: Rect, ocrBounds: Rect): Boolean {
        val left = max(nodeBounds.left, ocrBounds.left)
        val top = max(nodeBounds.top, ocrBounds.top)
        val right = min(nodeBounds.right, ocrBounds.right)
        val bottom = min(nodeBounds.bottom, ocrBounds.bottom)
        if (right <= left || bottom <= top) return false
        val intersection = (right - left).toFloat() * (bottom - top).toFloat()
        val ocrArea = max(1, ocrBounds.width()).toFloat() * max(1, ocrBounds.height()).toFloat()
        return intersection / ocrArea >= 0.45f
    }

    private fun isInsideSafeContentArea(
        rect: Rect,
        statusBarCutoffY: Int,
        navBarCutoffY: Int
    ): Boolean {
        if (rect.top < statusBarCutoffY) return false
        if (rect.top >= navBarCutoffY || rect.bottom > navBarCutoffY + 6) return false
        return rect.width() > 0 && rect.height() > 0
    }

    fun isPhoneOrNumericId(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (TIMESTAMP_REGEX.matches(trimmed) || SPEED_OR_SIGNAL_REGEX.matches(trimmed)) return false
        val digitCount = trimmed.count { it.isDigit() || it.code in 0x09E6..0x09EF }
        if (digitCount < 5) return false
        // Allow phone numbers (+880..., 01..., spaced/dashed digits) and numeric IDs
        return SHORT_NON_PHONE_NUMERIC_REGEX.matches(trimmed) ||
            trimmed.all { it.isDigit() || it.code in 0x09E6..0x09EF || it in "+-() ./" }
    }

    private fun isTranslatableText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (TIMESTAMP_REGEX.matches(trimmed)) return false
        if (SPEED_OR_SIGNAL_REGEX.matches(trimmed)) return false

        // Always keep phone numbers (+880..., 01..., >= 5 digit IDs) and emails!
        if (isPhoneOrNumericId(trimmed)) return true
        if (trimmed.contains('@') && trimmed.any { it.isLetterOrDigit() }) return true

        // Filter out tiny pure numeric fragments (< 5 digits) such as "1", "24%", "12/3"
        if (SHORT_NON_PHONE_NUMERIC_REGEX.matches(trimmed)) return false

        var letterCount = 0
        for (ch in trimmed) {
            // Keep single-character CJK/Bangla/Arabic/etc. labels when meaningful
            if (ch.code in 0x4E00..0x9FFF ||
                ch.code in 0x3400..0x4DBF ||
                ch.code in 0x3040..0x30FF ||
                ch.code in 0xAC00..0xD7AF ||
                ch.code in 0x0980..0x09FF ||
                ch.code in 0x0400..0x04FF ||
                ch.code in 0x0600..0x06FF ||
                ch.code in 0x0900..0x097F ||
                ch.code in 0x0E00..0x0E7F ||
                ch.code in 0x0590..0x05FF
            ) {
                return true
            }
            if (ch.isLetter()) {
                letterCount++
                if (letterCount >= 2) return true
            }
        }
        return false
    }

    fun computeIoU(a: Rect, b: Rect): Float {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0f
        val intersection = (right - left).toFloat() * (bottom - top).toFloat()
        val areaA = max(1, a.width()).toFloat() * max(1, a.height()).toFloat()
        val areaB = max(1, b.width()).toFloat() * max(1, b.height()).toFloat()
        val union = areaA + areaB - intersection
        return if (union > 0f) intersection / union else 0f
    }

    private fun containmentRatio(a: Rect, b: Rect): Float {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0f
        val intersection = (right - left).toFloat() * (bottom - top).toFloat()
        val areaA = max(1, a.width()).toFloat() * max(1, a.height()).toFloat()
        val areaB = max(1, b.width()).toFloat() * max(1, b.height()).toFloat()
        return intersection / min(areaA, areaB)
    }

    private fun computeUnionRect(rects: List<Rect>): Rect {
        val union = Rect(rects[0])
        for (i in 1 until rects.size) {
            union.union(rects[i])
        }
        return union
    }

    private fun clampRect(rect: Rect, width: Int, height: Int): Rect = Rect(
        rect.left.coerceIn(0, max(0, width - 1)),
        rect.top.coerceIn(0, max(0, height - 1)),
        rect.right.coerceIn(1, max(1, width)),
        rect.bottom.coerceIn(1, max(1, height))
    )
}
