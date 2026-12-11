package com.example.engine

import android.graphics.PointF
import com.example.data.model.CropQuad
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Structured output of real-time and static document boundary & quality analysis.
 */
data class DocumentDetectionResult(
    val detected: Boolean,
    val quad: CropQuad?,
    val confidence: Float,
    val areaRatio: Float,
    val isFullyVisible: Boolean,
    val isSharp: Boolean,
    val sharpnessScore: Float,
    val isWellLit: Boolean,
    val meanLuminance: Float
)

/**
 * Pure-Kotlin computer-vision document boundary detector operating on grayscale luminance grids.
 *
 * Pipeline:
 * 1. Lighting & contrast assessment (rejects underexposed / overexposed / flat scenes).
 * 2. Background-vs-foreground segmentation with adaptive thresholding & connected-component extraction
 *    (isolates the primary paper sheet and ignores desk clutter/glare).
 * 3. Convex hull (Andrew's monotone chain) + area-preserving iterative vertex reduction down to
 *    4 true corners — accurately recovering straight, tilted, portrait, landscape, and trapezoid quads.
 * 4. Partial-visibility check (flags documents touching frame borders as clipped).
 * 5. Laplacian variance sharpness check (rejects blurred / out-of-focus captures).
 */
object DocumentBoundaryDetector {

    private const val MIN_CONTRAST_DELTA = 18f
    private const val MIN_DOC_AREA_RATIO = 0.14f
    private const val MAX_DOC_AREA_RATIO = 0.92f
    private const val PARTIAL_EDGE_MARGIN = 0.025f
    private const val MIN_SHARPNESS_VARIANCE = 34f
    private const val MIN_GOOD_LUMINANCE = 42f
    private const val MAX_GOOD_LUMINANCE = 246f

    /**
     * Analyzes a grayscale luminance array [lum] of dimensions [width] x [height].
     * All values in [lum] are expected in 0..255.
     */
    fun detectFromLuminance(
        lum: IntArray,
        width: Int,
        height: Int
    ): DocumentDetectionResult {
        if (width < 24 || height < 24 || lum.size < width * height) {
            return emptyResult(0f)
        }

        val totalPixels = width * height
        var totalLum = 0L
        for (i in 0 until totalPixels) {
            totalLum += lum[i]
        }
        val meanLum = totalLum.toFloat() / totalPixels
        val isWellLit = meanLum in MIN_GOOD_LUMINANCE..MAX_GOOD_LUMINANCE

        // Estimate outer border background luminance (outer 5% ring)
        val marginX = max(2, (width * 0.05f).toInt())
        val marginY = max(2, (height * 0.05f).toInt())
        var borderSum = 0L
        var borderCount = 0
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                if (x < marginX || x >= width - marginX || y < marginY || y >= height - marginY) {
                    borderSum += lum[rowOff + x]
                    borderCount++
                }
            }
        }
        val borderAvg = if (borderCount > 0) borderSum.toFloat() / borderCount else meanLum

        // Estimate center document luminance (inner 44% box)
        var centerSum = 0L
        var centerCount = 0
        val cx1 = (width * 0.28f).toInt()
        val cx2 = (width * 0.72f).toInt()
        val cy1 = (height * 0.28f).toInt()
        val cy2 = (height * 0.72f).toInt()
        for (y in cy1 until cy2) {
            val rowOff = y * width
            for (x in cx1 until cx2) {
                centerSum += lum[rowOff + x]
                centerCount++
            }
        }
        val centerAvg = if (centerCount > 0) centerSum.toFloat() / centerCount else meanLum

        // Also compute upper/lower percentiles so off-center documents or dark-ink pages still segment
        val hist = IntArray(256)
        for (i in 0 until totalPixels) {
            hist[lum[i].coerceIn(0, 255)]++
        }
        val p15 = percentileFromHistogram(hist, totalPixels, 0.15f)
        val p85 = percentileFromHistogram(hist, totalPixels, 0.85f)
        val dynamicRange = (p85 - p15).toFloat()

        val contrastDelta = abs(centerAvg - borderAvg)
        if (contrastDelta < MIN_CONTRAST_DELTA && dynamicRange < 42f) {
            return DocumentDetectionResult(
                detected = false,
                quad = null,
                confidence = 0f,
                areaRatio = 0f,
                isFullyVisible = false,
                isSharp = false,
                sharpnessScore = 0f,
                isWellLit = isWellLit,
                meanLuminance = meanLum
            )
        }

        // Determine foreground polarity & threshold using Otsu + border anchor
        val paperIsBrighter = if (contrastDelta >= MIN_CONTRAST_DELTA) {
            centerAvg > borderAvg
        } else {
            // Usually documents are lighter than desk background
            (p85 - borderAvg) >= (borderAvg - p15)
        }
        val otsuThreshold = computeOtsuThreshold(hist, totalPixels)
        val midpointThreshold = ((borderAvg + centerAvg) * 0.5f).toInt()
        val threshold = if (contrastDelta >= MIN_CONTRAST_DELTA) {
            ((otsuThreshold + midpointThreshold) / 2).coerceIn(20, 235)
        } else {
            otsuThreshold.coerceIn(20, 235)
        }

        // Build binary foreground mask (3x3 smoothed luminance to suppress sensor noise)
        val mask = BooleanArray(totalPixels)
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val smooth = (
                    lum[row - width + x - 1] + lum[row - width + x] + lum[row - width + x + 1] +
                        lum[row + x - 1] + lum[row + x] * 2 + lum[row + x + 1] +
                        lum[row + width + x - 1] + lum[row + width + x] + lum[row + width + x + 1]
                    ) / 10
                mask[row + x] = if (paperIsBrighter) smooth >= threshold else smooth <= threshold
            }
        }
        // Copy border mask pixels directly so clipped documents accurately touch edges
        for (x in 0 until width) {
            mask[x] = if (paperIsBrighter) lum[x] >= threshold else lum[x] <= threshold
            val bIdx = (height - 1) * width + x
            mask[bIdx] = if (paperIsBrighter) lum[bIdx] >= threshold else lum[bIdx] <= threshold
        }
        for (y in 0 until height) {
            val lIdx = y * width
            val rIdx = y * width + (width - 1)
            mask[lIdx] = if (paperIsBrighter) lum[lIdx] >= threshold else lum[lIdx] <= threshold
            mask[rIdx] = if (paperIsBrighter) lum[rIdx] >= threshold else lum[rIdx] <= threshold
        }

        // Extract largest connected component to reject background clutter / stray reflections
        val largestComponent = extractLargestComponent(mask, width, height)
        if (largestComponent.pixelCount < (totalPixels * MIN_DOC_AREA_RATIO).toInt()) {
            return DocumentDetectionResult(
                detected = false,
                quad = null,
                confidence = 0f,
                areaRatio = largestComponent.pixelCount.toFloat() / totalPixels,
                isFullyVisible = false,
                isSharp = false,
                sharpnessScore = 0f,
                isWellLit = isWellLit,
                meanLuminance = meanLum
            )
        }

        // Collect boundary points of the largest foreground component
        val boundaryPoints = ArrayList<PointF>(width * 2 + height * 2)
        val compMask = largestComponent.mask
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                if (!compMask[row + x]) continue
                val isBoundary = x == 0 || x == width - 1 || y == 0 || y == height - 1 ||
                    !compMask[row + x - 1] || !compMask[row + x + 1] ||
                    !compMask[row - width + x] || !compMask[row + width + x]
                if (isBoundary) {
                    boundaryPoints.add(PointF(x.toFloat() / (width - 1), y.toFloat() / (height - 1)))
                }
            }
        }

        if (boundaryPoints.size < 12) {
            return emptyResult(meanLum, isWellLit)
        }

        // Compute convex hull of the foreground component
        val hull = computeConvexHull(boundaryPoints)
        if (hull.size < 4) {
            return emptyResult(meanLum, isWellLit)
        }

        // Reduce convex hull to 4 corners by iteratively removing the vertex with smallest triangle area
        val fourCorners = reduceConvexPolygonToQuad(hull)
        if (fourCorners.size != 4) {
            return emptyResult(meanLum, isWellLit)
        }

        val orderedQuad = CropGeometry.orderCornersClockwise(fourCorners)
        val quadArea = CropGeometry.area(orderedQuad)
        if (!CropGeometry.isValidConvexQuad(orderedQuad, minEdgeNorm = 0.14f, minAreaNorm = MIN_DOC_AREA_RATIO)) {
            return DocumentDetectionResult(
                detected = false,
                quad = null,
                confidence = 0f,
                areaRatio = quadArea,
                isFullyVisible = false,
                isSharp = false,
                sharpnessScore = 0f,
                isWellLit = isWellLit,
                meanLuminance = meanLum
            )
        }

        if (quadArea > MAX_DOC_AREA_RATIO) {
            // Document fills virtually the entire frame or background wasn't separated
            return DocumentDetectionResult(
                detected = false,
                quad = orderedQuad,
                confidence = 0.2f,
                areaRatio = quadArea,
                isFullyVisible = false,
                isSharp = false,
                sharpnessScore = 0f,
                isWellLit = isWellLit,
                meanLuminance = meanLum
            )
        }

        // Fill solidity check: real rectangular/trapezoidal documents fill most of their fitted quad
        val componentAreaRatio = largestComponent.pixelCount.toFloat() / totalPixels
        val fillRatio = (componentAreaRatio / quadArea.coerceAtLeast(0.01f)).coerceIn(0f, 1.5f)
        if (fillRatio < 0.58f) {
            return DocumentDetectionResult(
                detected = false,
                quad = null,
                confidence = 0.15f,
                areaRatio = quadArea,
                isFullyVisible = false,
                isSharp = false,
                sharpnessScore = 0f,
                isWellLit = isWellLit,
                meanLuminance = meanLum
            )
        }

        // Partial visibility check: none of the 4 corners may be clipped at frame borders
        val corners = listOf(orderedQuad.topLeft, orderedQuad.topRight, orderedQuad.bottomRight, orderedQuad.bottomLeft)
        val isFullyVisible = corners.all { p ->
            p.x in PARTIAL_EDGE_MARGIN..(1f - PARTIAL_EDGE_MARGIN) &&
                p.y in PARTIAL_EDGE_MARGIN..(1f - PARTIAL_EDGE_MARGIN)
        }

        // Compute sharpness (Laplacian variance) across the document region + 4px boundary band
        val sharpnessScore = computeRegionLaplacianVariance(lum, width, height, orderedQuad)
        val isSharp = sharpnessScore >= MIN_SHARPNESS_VARIANCE

        val contrastConfidence = ((contrastDelta.coerceAtLeast(dynamicRange * 0.45f) - 15f) / 70f).coerceIn(0f, 1f)
        val solidityConfidence = ((fillRatio - 0.55f) / 0.40f).coerceIn(0f, 1f)
        val sharpConfidence = (sharpnessScore / 120f).coerceIn(0f, 1f)
        val confidence = (0.45f * contrastConfidence + 0.35f * solidityConfidence + 0.20f * sharpConfidence)
            .coerceIn(0f, 1f)

        return DocumentDetectionResult(
            detected = true,
            quad = orderedQuad,
            confidence = confidence,
            areaRatio = quadArea,
            isFullyVisible = isFullyVisible,
            isSharp = isSharp,
            sharpnessScore = sharpnessScore,
            isWellLit = isWellLit,
            meanLuminance = meanLum
        )
    }

    /**
     * Computes variance of the 3x3 Laplacian response inside the expanded bounding box of [quad].
     * High values indicate crisp document edges and legible text; low values indicate motion or focus blur.
     */
    fun computeRegionLaplacianVariance(
        lum: IntArray,
        width: Int,
        height: Int,
        quad: CropQuad
    ): Float {
        val padX = max(3, (width * 0.04f).toInt())
        val padY = max(3, (height * 0.04f).toInt())
        val minX = (minOf(quad.topLeft.x, quad.topRight.x, quad.bottomRight.x, quad.bottomLeft.x) * (width - 1)).toInt()
        val maxX = (maxOf(quad.topLeft.x, quad.topRight.x, quad.bottomRight.x, quad.bottomLeft.x) * (width - 1)).toInt()
        val minY = (minOf(quad.topLeft.y, quad.topRight.y, quad.bottomRight.y, quad.bottomLeft.y) * (height - 1)).toInt()
        val maxY = (maxOf(quad.topLeft.y, quad.topRight.y, quad.bottomRight.y, quad.bottomLeft.y) * (height - 1)).toInt()

        val xStart = (minX - padX).coerceIn(1, width - 2)
        val xEnd = (maxX + padX).coerceIn(1, width - 2)
        val yStart = (minY - padY).coerceIn(1, height - 2)
        val yEnd = (maxY + padY).coerceIn(1, height - 2)
        if (xEnd <= xStart || yEnd <= yStart) return 0f

        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (y in yStart..yEnd) {
            val row = y * width
            for (x in xStart..xEnd) {
                val lap = 4 * lum[row + x] -
                    lum[row + x - 1] -
                    lum[row + x + 1] -
                    lum[row - width + x] -
                    lum[row + width + x]
                sum += lap
                sumSq += lap.toDouble() * lap.toDouble()
                count++
            }
        }
        if (count == 0) return 0f
        val mean = sum / count
        return (sumSq / count - mean * mean).toFloat().coerceAtLeast(0f)
    }

    private data class ComponentResult(val mask: BooleanArray, val pixelCount: Int)

    private fun extractLargestComponent(mask: BooleanArray, width: Int, height: Int): ComponentResult {
        val total = width * height
        val visited = BooleanArray(total)
        val queue = ArrayDeque<Int>(256)
        var bestPixels = IntArray(0)
        val current = IntArray(total)

        for (start in 0 until total) {
            if (!mask[start] || visited[start]) continue
            visited[start] = true
            queue.clear()
            queue.add(start)
            var count = 0
            while (queue.isNotEmpty()) {
                val idx = queue.removeFirst()
                current[count++] = idx
                val x = idx % width
                val y = idx / width

                if (x > 0) {
                    val n = idx - 1
                    if (mask[n] && !visited[n]) { visited[n] = true; queue.add(n) }
                }
                if (x + 1 < width) {
                    val n = idx + 1
                    if (mask[n] && !visited[n]) { visited[n] = true; queue.add(n) }
                }
                if (y > 0) {
                    val n = idx - width
                    if (mask[n] && !visited[n]) { visited[n] = true; queue.add(n) }
                }
                if (y + 1 < height) {
                    val n = idx + width
                    if (mask[n] && !visited[n]) { visited[n] = true; queue.add(n) }
                }
            }
            if (count > bestPixels.size) {
                bestPixels = current.copyOf(count)
            }
        }

        val outMask = BooleanArray(total)
        for (idx in bestPixels) {
            outMask[idx] = true
        }
        return ComponentResult(outMask, bestPixels.size)
    }

    /** Andrew's monotone chain convex hull in O(N log N). */
    private fun computeConvexHull(points: List<PointF>): List<PointF> {
        if (points.size <= 3) return points
        val sorted = points.sortedWith(compareBy<PointF> { it.x }.thenBy { it.y })

        fun cross(o: PointF, a: PointF, b: PointF): Float =
            (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

        val lower = ArrayList<PointF>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) {
                lower.removeAt(lower.lastIndex)
            }
            lower.add(p)
        }

        val upper = ArrayList<PointF>()
        for (i in sorted.lastIndex downTo 0) {
            val p = sorted[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) {
                upper.removeAt(upper.lastIndex)
            }
            upper.add(p)
        }

        lower.removeAt(lower.lastIndex)
        upper.removeAt(upper.lastIndex)
        lower.addAll(upper)
        return lower
    }

    /**
     * Simplifies a convex hull down to 4 vertices by repeatedly removing the vertex whose
     * removal loses the minimum triangle area. Accurately recovers the 4 true corners of
     * axis-aligned, tilted, or perspective-distorted rectangles.
     */
    private fun reduceConvexPolygonToQuad(hull: List<PointF>): List<PointF> {
        val poly = hull.toMutableList()
        while (poly.size > 4) {
            var minArea = Float.MAX_VALUE
            var removeIdx = 0
            val n = poly.size
            for (i in 0 until n) {
                val prev = poly[(i - 1 + n) % n]
                val curr = poly[i]
                val next = poly[(i + 1) % n]
                val triArea = abs(
                    (prev.x * (curr.y - next.y) +
                        curr.x * (next.y - prev.y) +
                        next.x * (prev.y - curr.y)) * 0.5f
                )
                if (triArea < minArea) {
                    minArea = triArea
                    removeIdx = i
                }
            }
            poly.removeAt(removeIdx)
        }
        return poly
    }

    private fun computeOtsuThreshold(hist: IntArray, total: Int): Int {
        var sum = 0.0
        for (i in 0..255) sum += i * hist[i]
        var sumB = 0.0
        var wB = 0
        var maxVar = -1.0
        var threshold = 128
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val betweenVar = wB.toDouble() * wF.toDouble() * (mB - mF) * (mB - mF)
            if (betweenVar > maxVar) {
                maxVar = betweenVar
                threshold = t
            }
        }
        return threshold
    }

    private fun percentileFromHistogram(hist: IntArray, total: Int, fraction: Float): Int {
        val target = (total * fraction).toInt()
        var acc = 0
        for (i in 0..255) {
            acc += hist[i]
            if (acc >= target) return i
        }
        return 255
    }

    private fun emptyResult(meanLum: Float, wellLit: Boolean = false) = DocumentDetectionResult(
        detected = false,
        quad = null,
        confidence = 0f,
        areaRatio = 0f,
        isFullyVisible = false,
        isSharp = false,
        sharpnessScore = 0f,
        isWellLit = wellLit,
        meanLuminance = meanLum
    )
}
