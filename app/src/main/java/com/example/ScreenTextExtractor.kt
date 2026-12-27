package com.example

import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Extracts, cleans, groups, and reconciles AccessibilityNodeInfo + ML Kit OCR text into
 * strict single-layer bubble/paragraph blocks with zero double-boxes, zero status-bar junk,
 * zero Telegram metadata pollution, and exact Unicode priority for Cyrillic/Arabic/etc.
 */
object ScreenTextExtractor {

    private val EXCLUDED_PACKAGES = setOf(
        "com.android.systemui",
        "com.iqoo.quickassist"
    )

    // Matches standalone timestamps / read checkmarks like "14:55", "16:32 ✓", "8:15 AM"
    private val TIMESTAMP_REGEX = Regex(
        "^\\s*[✓✔vV?]*\\s*\\d{1,2}:\\d{2}(\\s*([aApP][mM]|[vV✓✔ডিভি]+))?\\s*$"
    )

    // Matches pure prices, speeds, percentages, network badges like "12.5 KB/s", "4G", "$19.99"
    private val NUMERIC_NOISE_REGEX = Regex(
        "^[\\d.,+$€£৳%\\-:/\\s]+(KB/s|MB/s|B/s|4G|5G|LTE)?$",
        RegexOption.IGNORE_CASE
    )

    // Screen-reader metadata patterns from Telegram / Messenger / WhatsApp
    private val SENT_RECEIVED_SUFFIX = Regex(
        "(?i),?\\s*(sent|received)\\s+at\\s+\\d{1,2}:\\d{2}.*$"
    )
    private val SEEN_SUFFIX = Regex("(?i),?\\s*seen(\\s+at.*)?$")
    private val REACTED_SUFFIX = Regex("(?i),?\\s*[^,.]+reacted with.*$")
    private val UNREAD_PREFIX = Regex("(?i)^unread messages\\.?\\s*")
    private val TRAILING_TIMESTAMP = Regex(",?\\s*\\d{1,2}:\\d{2}(\\s*[aApP][mM])?\\s*$")

    data class RawNodeBlock(
        val text: String,
        val bounds: Rect,
        val fromContentDescription: Boolean
    )

    data class RawOcrLine(
        val text: String,
        val bounds: Rect,
        val dominantBgColor: Int = 0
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
            // Only read contentDescription when neither node.text nor any child carries text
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

            if (isTranslatableText(cleaned)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val clamped = clampRect(rect, screenWidth, screenHeight)
                if (isInsideSafeContentArea(clamped, statusBarCutoffY, navBarCutoffY) &&
                    clamped.width() >= 18 && clamped.height() >= 14
                ) {
                    val key = "${clamped.left / 12}_${clamped.top / 12}_$cleaned"
                    if (seen.add(key)) {
                        out.add(RawNodeBlock(cleaned, clamped, usedContentDesc))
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
            val text = child.text?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) return true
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
        // Trim stray trailing punctuation left behind after stripping metadata
        s = s.trim(' ', ',', ';', '.', '·', '•')
        return s.trim()
    }

    /**
     * Reconciles raw ML Kit OCR lines and Accessibility blocks into clean, strictly non-overlapping,
     * paragraph-grouped DetectedTextBlocks with sampled local background + ink colors.
     */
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

        // 1. Filter OCR lines strictly (remove system bars, timestamps, pure numbers, <2 letters)
        val filteredOcrLines = rawOcrLines.mapNotNull { line ->
            val clamped = clampRect(line.bounds, screenWidth, screenHeight)
            val cleaned = line.text.replace(Regex("\\s+"), " ").trim()
            if (!isInsideSafeContentArea(clamped, statusBarCutoffY, navBarCutoffY)) return@mapNotNull null
            if (!isTranslatableText(cleaned)) return@mapNotNull null
            if (clamped.width() < 16 || clamped.height() < 10) return@mapNotNull null
            val bg = InPlaceBackgroundSampler.dominantBgColor(bitmap, clamped)
            RawOcrLine(cleaned, clamped, bg)
        }

        // 2. Group consecutive OCR lines into crisp paragraph / bubble blocks
        val groupedOcrBlocks = groupOcrLinesIntoParagraphs(filteredOcrLines, density)

        // Track which grouped OCR indices survive reconciliation
        val ocrAlive = BooleanArray(groupedOcrBlocks.size) { true }
        val resultCandidates = mutableListOf<DetectedTextBlock>()
        var nextId = 1

        val wideThresholdPx = (screenWidth * 0.78f).toInt()

        // 3. Reconcile Accessibility blocks against OCR blocks using containment + Unicode priority
        for (a11y in a11yBlocks) {
            if (!isInsideSafeContentArea(a11y.bounds, statusBarCutoffY, navBarCutoffY)) continue
            if (a11y.bounds.height() > (screenHeight * 0.50f).toInt()) continue

            val collidingGroupedIndices = groupedOcrBlocks.indices.filter { idx ->
                ocrAlive[idx] && isColliding(a11y.bounds, groupedOcrBlocks[idx].bounds)
            }
            val collidingRawLines = filteredOcrLines.filter { ocrLine ->
                isColliding(a11y.bounds, ocrLine.bounds)
            }

            val isWideContainer = a11y.bounds.width() > wideThresholdPx
            val hasMislabeledScript = hasScriptMisreadByChineseLatinOcr(a11y.text)

            if (isWideContainer) {
                if (collidingRawLines.isNotEmpty()) {
                    if (hasMislabeledScript) {
                        // Compute tight bounding union of inner non-timestamp OCR lines inside this chat cell
                        val unionRect = computeUnionRect(collidingRawLines.map { it.bounds })
                        val paddedRect = padAndClampRect(unionRect, 6, 4, screenWidth, screenHeight)
                        // Discard garbled Latin/Chinese OCR blocks overlapping this container
                        for (idx in collidingGroupedIndices) {
                            ocrAlive[idx] = false
                        }
                        resultCandidates.add(
                            DetectedTextBlock(
                                id = nextId++,
                                originalText = a11y.text,
                                bounds = paddedRect,
                                fromOcr = false
                            )
                        )
                    } else {
                        // Pure English/Chinese row: discard wide container A and keep clean grouped OCR blocks
                        continue
                    }
                } else {
                    // Wide container with ZERO inner OCR hits (e.g., pure Cyrillic/Arabic missed by ML Kit)
                    val tightened = InPlaceBackgroundSampler.tightenRectToBubbleOrInk(
                        bitmap = bitmap,
                        rawBounds = a11y.bounds,
                        screenWidth = screenWidth
                    )
                    if (tightened != null && isInsideSafeContentArea(tightened, statusBarCutoffY, navBarCutoffY)) {
                        resultCandidates.add(
                            DetectedTextBlock(
                                id = nextId++,
                                originalText = a11y.text,
                                bounds = tightened,
                                fromOcr = false
                            )
                        )
                    }
                }
            } else {
                // Normal compact view (<= 78% screen width): keep exact Unicode Accessibility block & drop colliding OCR
                for (idx in collidingGroupedIndices) {
                    ocrAlive[idx] = false
                }
                resultCandidates.add(
                    DetectedTextBlock(
                        id = nextId++,
                        originalText = a11y.text,
                        bounds = a11y.bounds,
                        fromOcr = false
                    )
                )
            }
        }

        // 4. Add all surviving grouped OCR paragraph blocks
        for (idx in groupedOcrBlocks.indices) {
            if (!ocrAlive[idx]) continue
            val grp = groupedOcrBlocks[idx]
            resultCandidates.add(
                DetectedTextBlock(
                    id = nextId++,
                    originalText = grp.text,
                    bounds = grp.bounds,
                    fromOcr = true
                )
            )
        }

        // 5. Final strict non-overlap guarantee: NO pair may exceed 0.25 containment ratio
        val prioritized = resultCandidates.sortedWith(
            compareBy<DetectedTextBlock>(
                { if (hasScriptMisreadByChineseLatinOcr(it.originalText)) 0 else if (!it.fromOcr) 1 else 2 },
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

        // 6. Sort reading order & pre-sample local background slices + contrast ink color ONCE
        val sorted = finalBlocks
            .sortedWith(compareBy({ it.bounds.top / 20 }, { it.bounds.left }))
            .take(65)

        return sorted.mapIndexed { idx, block ->
            val style = InPlaceBackgroundSampler.sampleStyle(bitmap, block.bounds)
            block.copy(id = idx + 1, visualStyle = style)
        }
    }

    private data class GroupedParagraph(
        var text: String,
        val bounds: Rect,
        val dominantBgColor: Int,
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
        val maxLeftDiffPx = (28f * density).toInt()
        val groups = mutableListOf<GroupedParagraph>()

        for (line in sorted) {
            val lRect = line.bounds
            val lineHeight = max(1, lRect.height())

            val matchingGroup = groups.lastOrNull { grp ->
                val bgClose =
                    InPlaceBackgroundSampler.rgbDistance(grp.dominantBgColor, line.dominantBgColor) < 30
                if (!bgClose) return@lastOrNull false

                val avgHeight = (grp.lastLineHeight + lineHeight) / 2f
                val vGap = lRect.top - grp.lastLineBottom
                val gapOk = vGap >= -avgHeight * 0.35f && vGap < avgHeight * 0.85f
                if (!gapOk) return@lastOrNull false

                val overlapX = min(grp.lastLineRight, lRect.right) - max(grp.lastLineLeft, lRect.left)
                val narrowerWidth = max(1, min(grp.lastLineRight - grp.lastLineLeft, lRect.width()))
                val overlapRatio = overlapX.toFloat() / narrowerWidth.toFloat()
                val leftDiff = abs(grp.lastLineLeft - lRect.left)

                overlapRatio > 0.35f && leftDiff <= maxLeftDiffPx
            }

            if (matchingGroup != null) {
                matchingGroup.text = "${matchingGroup.text} ${line.text}".trim()
                matchingGroup.bounds.union(lRect)
                matchingGroup.lastLineBottom = max(matchingGroup.lastLineBottom, lRect.bottom)
                matchingGroup.lastLineHeight = lineHeight
                matchingGroup.lastLineLeft = min(matchingGroup.lastLineLeft, lRect.left)
                matchingGroup.lastLineRight = max(matchingGroup.lastLineRight, lRect.right)
            } else {
                groups.add(
                    GroupedParagraph(
                        text = line.text,
                        bounds = Rect(lRect),
                        dominantBgColor = line.dominantBgColor,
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

    private fun isInsideSafeContentArea(
        rect: Rect,
        statusBarCutoffY: Int,
        navBarCutoffY: Int
    ): Boolean {
        if (rect.top < statusBarCutoffY) return false
        if (rect.top >= navBarCutoffY || rect.bottom > navBarCutoffY + 6) return false
        return rect.width() > 0 && rect.height() > 0
    }

    private fun isTranslatableText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (TIMESTAMP_REGEX.matches(trimmed)) return false
        if (NUMERIC_NOISE_REGEX.matches(trimmed)) return false

        var letterCount = 0
        for (ch in trimmed) {
            if (ch.isLetter() ||
                ch.code in 0x4E00..0x9FFF || // CJK Unified
                ch.code in 0x3400..0x4DBF || // CJK Ext A
                ch.code in 0x3040..0x30FF || // Japanese Kana
                ch.code in 0xAC00..0xD7AF || // Korean Hangul
                ch.code in 0x0400..0x04FF || // Cyrillic
                ch.code in 0x0600..0x06FF || // Arabic
                ch.code in 0x0900..0x097F || // Devanagari
                ch.code in 0x0980..0x09FF || // Bangla
                ch.code in 0x0E00..0x0E7F || // Thai
                ch.code in 0x0590..0x05FF    // Hebrew
            ) {
                letterCount++
                if (letterCount >= 2) return true
            }
        }
        return false
    }

    /**
     * Scripts that ML Kit Chinese+Latin recognizer routinely garbles into look-alike Latin glyphs.
     */
    private fun hasScriptMisreadByChineseLatinOcr(text: String): Boolean = text.any { ch ->
        ch.code in 0x0400..0x04FF || // Cyrillic (Russian, Ukrainian, etc.)
            ch.code in 0x0600..0x06FF || // Arabic
            ch.code in 0x0900..0x097F || // Devanagari (Hindi)
            ch.code in 0x0980..0x09FF || // Bangla
            ch.code in 0x0E00..0x0E7F || // Thai
            ch.code in 0x0590..0x05FF || // Hebrew
            ch.code in 0xAC00..0xD7AF || // Korean Hangul
            ch.code in 0x1100..0x11FF || // Korean Jamo
            ch.code in 0x3040..0x30FF    // Japanese Hiragana / Katakana
    }

    private fun isColliding(a: Rect, b: Rect): Boolean {
        return computeIoU(a, b) > 0.22f || containmentRatio(a, b) > 0.35f
    }

    private fun computeIoU(a: Rect, b: Rect): Float {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0f
        val intersection = (right - left).toFloat() * (bottom - top).toFloat()
        val areaA = max(1, a.width()).toFloat() * max(1, a.height()).toFloat()
        val areaB = max(1, b.width()).toFloat() * max(1, b.height()).toFloat()
        val union = areaA + areaB - intersection
        return if (union <= 0f) 0f else intersection / union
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

    private fun padAndClampRect(rect: Rect, padX: Int, padY: Int, width: Int, height: Int): Rect {
        return Rect(
            (rect.left - padX).coerceIn(0, max(0, width - 1)),
            (rect.top - padY).coerceIn(0, max(0, height - 1)),
            (rect.right + padX).coerceIn(1, max(1, width)),
            (rect.bottom + padY).coerceIn(1, max(1, height))
        )
    }

    private fun clampRect(rect: Rect, width: Int, height: Int): Rect = Rect(
        rect.left.coerceIn(0, max(0, width - 1)),
        rect.top.coerceIn(0, max(0, height - 1)),
        rect.right.coerceIn(1, max(1, width)),
        rect.bottom.coerceIn(1, max(1, height))
    )
}
