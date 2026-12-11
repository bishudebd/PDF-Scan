package com.example.engine

import android.graphics.PointF
import androidx.compose.ui.geometry.Offset
import com.example.data.model.CropQuad
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure screen-to-image coordinate mapping and quadrilateral geometry utilities for
 * interactive document cropping, zoom/pan transforms, rotation synchronization, and
 * perspective output sizing.
 */
data class CropDisplayTransform(
    val containerWidth: Float,
    val containerHeight: Float,
    val imageWidth: Float,
    val imageHeight: Float,
    val zoomScale: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f
) {
    val safeZoom: Float = zoomScale.coerceIn(1f, 5f)

    /** Base ContentScale.Fit rectangle inside the container before zoom/pan. */
    val fitLeft: Float
    val fitTop: Float
    val fitWidth: Float
    val fitHeight: Float

    private val centerX: Float = containerWidth / 2f
    private val centerY: Float = containerHeight / 2f

    init {
        if (containerWidth <= 0f || containerHeight <= 0f || imageWidth <= 0f || imageHeight <= 0f) {
            fitLeft = 0f
            fitTop = 0f
            fitWidth = 1f
            fitHeight = 1f
        } else {
            val scale = min(containerWidth / imageWidth, containerHeight / imageHeight)
            fitWidth = (imageWidth * scale).coerceAtLeast(1f)
            fitHeight = (imageHeight * scale).coerceAtLeast(1f)
            fitLeft = (containerWidth - fitWidth) / 2f
            fitTop = (containerHeight - fitHeight) / 2f
        }
    }

    /** Maps a normalized [0..1] image point to screen coordinates inside the container. */
    fun normalizedToScreen(pt: PointF): Offset {
        val baseX = fitLeft + pt.x * fitWidth
        val baseY = fitTop + pt.y * fitHeight
        val sx = centerX + (baseX - centerX) * safeZoom + panX
        val sy = centerY + (baseY - centerY) * safeZoom + panY
        return Offset(sx, sy)
    }

    /** Maps a screen point inside the container back to normalized [0..1] image coordinates. */
    fun screenToNormalized(screen: Offset, clampToUnit: Boolean = true): PointF {
        val baseX = centerX + (screen.x - centerX - panX) / safeZoom
        val baseY = centerY + (screen.y - centerY - panY) / safeZoom
        val rawNx = (baseX - fitLeft) / fitWidth
        val rawNy = (baseY - fitTop) / fitHeight
        return if (clampToUnit) {
            PointF(rawNx.coerceIn(0f, 1f), rawNy.coerceIn(0f, 1f))
        } else {
            PointF(rawNx, rawNy)
        }
    }

    /** Converts a screen drag delta (px) into a normalized image coordinate delta. */
    fun screenDeltaToNormalized(dx: Float, dy: Float): PointF {
        val ndx = dx / (fitWidth * safeZoom)
        val ndy = dy / (fitHeight * safeZoom)
        return PointF(ndx, ndy)
    }

    /** Clamps pan translation so the zoomed image never disappears off-screen. */
    fun clampPan(rawPanX: Float, rawPanY: Float, targetZoom: Float = safeZoom): Offset {
        val z = targetZoom.coerceIn(1f, 5f)
        if (z <= 1.001f) return Offset.Zero
        val maxPanX = max(0f, (fitWidth * z - containerWidth) / 2f + fitWidth * 0.2f)
        val maxPanY = max(0f, (fitHeight * z - containerHeight) / 2f + fitHeight * 0.2f)
        return Offset(
            x = rawPanX.coerceIn(-maxPanX, maxPanX),
            y = rawPanY.coerceIn(-maxPanY, maxPanY)
        )
    }

    /** Exact pixel coordinates on the underlying image for a normalized point. */
    fun normalizedToImagePixels(pt: PointF): PointF =
        PointF(
            pt.x.coerceIn(0f, 1f) * imageWidth,
            pt.y.coerceIn(0f, 1f) * imageHeight
        )
}

object CropGeometry {

    const val MIN_EDGE_NORM = 0.06f
    const val MIN_AREA_NORM = 0.015f

    /** Clamps all four corners strictly within [0f, 1f]. */
    fun clampToUnitBounds(quad: CropQuad): CropQuad = CropQuad(
        topLeft = PointF(quad.topLeft.x.coerceIn(0f, 1f), quad.topLeft.y.coerceIn(0f, 1f)),
        topRight = PointF(quad.topRight.x.coerceIn(0f, 1f), quad.topRight.y.coerceIn(0f, 1f)),
        bottomRight = PointF(quad.bottomRight.x.coerceIn(0f, 1f), quad.bottomRight.y.coerceIn(0f, 1f)),
        bottomLeft = PointF(quad.bottomLeft.x.coerceIn(0f, 1f), quad.bottomLeft.y.coerceIn(0f, 1f))
    )

    /** Signed area using shoelace formula (positive for clockwise in screen/image coords). */
    fun signedArea(quad: CropQuad): Float {
        val pts = arrayOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)
        var sum = 0f
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            sum += (a.x * b.y - b.x * a.y)
        }
        return sum * 0.5f
    }

    fun area(quad: CropQuad): Float = abs(signedArea(quad))

    /**
     * Validates that [quad] is strictly convex with clockwise winding (in +X right, +Y down space),
     * all points within [0..1], minimum edge length, and non-degenerate area.
     */
    fun isValidConvexQuad(
        quad: CropQuad,
        minEdgeNorm: Float = MIN_EDGE_NORM,
        minAreaNorm: Float = MIN_AREA_NORM
    ): Boolean {
        val pts = arrayOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)
        for (p in pts) {
            if (!p.x.isFinite() || !p.y.isFinite()) return false
            if (p.x < -1e-4f || p.x > 1f + 1e-4f || p.y < -1e-4f || p.y > 1f + 1e-4f) return false
        }
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            if (hypot(b.x - a.x, b.y - a.y) < minEdgeNorm) return false
            // Cross product of (b - a) x (c - b) must be strictly positive for convex CW in image space
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (cross <= 1e-4f) return false
        }
        return signedArea(quad) >= minAreaNorm
    }

    /**
     * Moves a single corner (0=TL, 1=TR, 2=BR, 3=BL) independently while clamping strictly
     * inside [0f, 1f] and preserving convexity via binary-search fallback so dragging never locks up.
     */
    fun moveCorner(quad: CropQuad, cornerIndex: Int, targetNx: Float, targetNy: Float): CropQuad {
        val clampedX = targetNx.coerceIn(0f, 1f)
        val clampedY = targetNy.coerceIn(0f, 1f)
        val original = when (cornerIndex) {
            0 -> quad.topLeft
            1 -> quad.topRight
            2 -> quad.bottomRight
            3 -> quad.bottomLeft
            else -> return quad
        }

        fun withCorner(x: Float, y: Float): CropQuad = when (cornerIndex) {
            0 -> quad.copy(topLeft = PointF(x, y))
            1 -> quad.copy(topRight = PointF(x, y))
            2 -> quad.copy(bottomRight = PointF(x, y))
            3 -> quad.copy(bottomLeft = PointF(x, y))
            else -> quad
        }

        val direct = withCorner(clampedX, clampedY)
        if (isValidConvexQuad(direct)) return direct

        // Smoothly find the farthest valid convex point along the drag vector
        var lo = 0f
        var hi = 1f
        var best = quad
        repeat(10) {
            val mid = (lo + hi) * 0.5f
            val tx = original.x + (clampedX - original.x) * mid
            val ty = original.y + (clampedY - original.y) * mid
            val candidate = withCorner(tx, ty)
            if (isValidConvexQuad(candidate)) {
                best = candidate
                lo = mid
            } else {
                hi = mid
            }
        }
        return best
    }

    /**
     * Translates one of the four document edges (0=Top, 1=Right, 2=Bottom, 3=Left)
     * by (deltaNx, deltaNy) while keeping both endpoints inside [0f, 1f] and preserving convexity.
     */
    fun moveEdge(quad: CropQuad, edgeIndex: Int, deltaNx: Float, deltaNy: Float): CropQuad {
        fun buildCandidate(scale: Float): CropQuad {
            val dx = deltaNx * scale
            val dy = deltaNy * scale
            return when (edgeIndex) {
                0 -> quad.copy( // Top edge: TL + TR
                    topLeft = PointF((quad.topLeft.x + dx).coerceIn(0f, 1f), (quad.topLeft.y + dy).coerceIn(0f, 1f)),
                    topRight = PointF((quad.topRight.x + dx).coerceIn(0f, 1f), (quad.topRight.y + dy).coerceIn(0f, 1f))
                )
                1 -> quad.copy( // Right edge: TR + BR
                    topRight = PointF((quad.topRight.x + dx).coerceIn(0f, 1f), (quad.topRight.y + dy).coerceIn(0f, 1f)),
                    bottomRight = PointF((quad.bottomRight.x + dx).coerceIn(0f, 1f), (quad.bottomRight.y + dy).coerceIn(0f, 1f))
                )
                2 -> quad.copy( // Bottom edge: BR + BL
                    bottomRight = PointF((quad.bottomRight.x + dx).coerceIn(0f, 1f), (quad.bottomRight.y + dy).coerceIn(0f, 1f)),
                    bottomLeft = PointF((quad.bottomLeft.x + dx).coerceIn(0f, 1f), (quad.bottomLeft.y + dy).coerceIn(0f, 1f))
                )
                3 -> quad.copy( // Left edge: BL + TL
                    bottomLeft = PointF((quad.bottomLeft.x + dx).coerceIn(0f, 1f), (quad.bottomLeft.y + dy).coerceIn(0f, 1f)),
                    topLeft = PointF((quad.topLeft.x + dx).coerceIn(0f, 1f), (quad.topLeft.y + dy).coerceIn(0f, 1f))
                )
                else -> quad
            }
        }

        val direct = buildCandidate(1f)
        if (isValidConvexQuad(direct)) return direct

        var lo = 0f
        var hi = 1f
        var best = quad
        repeat(10) {
            val mid = (lo + hi) * 0.5f
            val candidate = buildCandidate(mid)
            if (isValidConvexQuad(candidate)) {
                best = candidate
                lo = mid
            } else {
                hi = mid
            }
        }
        return best
    }

    /**
     * Rotates a normalized [CropQuad] by 90 degrees CW or CCW so the selected document area
     * stays pinned to the exact same pixels when the image is rotated.
     */
    fun rotateQuad90(quad: CropQuad, clockwise: Boolean): CropQuad {
        return if (clockwise) {
            fun rotCW(p: PointF) = PointF((1f - p.y).coerceIn(0f, 1f), p.x.coerceIn(0f, 1f))
            CropQuad(
                topLeft = rotCW(quad.bottomLeft),
                topRight = rotCW(quad.topLeft),
                bottomRight = rotCW(quad.topRight),
                bottomLeft = rotCW(quad.bottomRight)
            )
        } else {
            fun rotCCW(p: PointF) = PointF(p.y.coerceIn(0f, 1f), (1f - p.x).coerceIn(0f, 1f))
            CropQuad(
                topLeft = rotCCW(quad.topRight),
                topRight = rotCCW(quad.bottomRight),
                bottomRight = rotCCW(quad.bottomLeft),
                bottomLeft = rotCCW(quad.topLeft)
            )
        }
    }

    /**
     * Orders any 4 arbitrary points (including strongly tilted quadrilaterals) into
     * consistent clockwise order: topLeft, topRight, bottomRight, bottomLeft.
     */
    fun orderCornersClockwise(points: List<PointF>): CropQuad {
        require(points.size == 4) { "Expected exactly 4 corner points" }
        val cx = points.sumOf { it.x.toDouble() }.toFloat() / 4f
        val cy = points.sumOf { it.y.toDouble() }.toFloat() / 4f
        // In screen/image coords (+X right, +Y down), increasing atan2(y - cy, x - cx) goes clockwise
        val sorted = points.sortedBy { atan2((it.y - cy).toDouble(), (it.x - cx).toDouble()) }
        // Start from the corner closest to the top-left origin (minimum x + y)
        var tlIndex = 0
        var minSum = Float.MAX_VALUE
        sorted.forEachIndexed { idx, p ->
            val s = p.x + p.y
            if (s < minSum) {
                minSum = s
                tlIndex = idx
            }
        }
        return CropQuad(
            topLeft = PointF(sorted[tlIndex].x.coerceIn(0f, 1f), sorted[tlIndex].y.coerceIn(0f, 1f)),
            topRight = PointF(sorted[(tlIndex + 1) % 4].x.coerceIn(0f, 1f), sorted[(tlIndex + 1) % 4].y.coerceIn(0f, 1f)),
            bottomRight = PointF(sorted[(tlIndex + 2) % 4].x.coerceIn(0f, 1f), sorted[(tlIndex + 2) % 4].y.coerceIn(0f, 1f)),
            bottomLeft = PointF(sorted[(tlIndex + 3) % 4].x.coerceIn(0f, 1f), sorted[(tlIndex + 3) % 4].y.coerceIn(0f, 1f))
        )
    }

    /** Returns the maximum Euclidean corner distance between two quads in normalized space. */
    fun maxCornerDelta(a: CropQuad, b: CropQuad): Float {
        return maxOf(
            hypot(a.topLeft.x - b.topLeft.x, a.topLeft.y - b.topLeft.y),
            hypot(a.topRight.x - b.topRight.x, a.topRight.y - b.topRight.y),
            hypot(a.bottomRight.x - b.bottomRight.x, a.bottomRight.y - b.bottomRight.y),
            hypot(a.bottomLeft.x - b.bottomLeft.x, a.bottomLeft.y - b.bottomLeft.y)
        )
    }

    /**
     * Computes perspective-corrected output dimensions preserving original image pixel resolution
     * and exact aspect ratio without squashing or unnecessary downscaling.
     */
    fun computePerspectiveOutputSize(
        quad: CropQuad,
        imageWidth: Int,
        imageHeight: Int,
        maxDimension: Int = 4096
    ): Pair<Int, Int> {
        val w = imageWidth.toFloat()
        val h = imageHeight.toFloat()
        val tlX = quad.topLeft.x * w
        val tlY = quad.topLeft.y * h
        val trX = quad.topRight.x * w
        val trY = quad.topRight.y * h
        val brX = quad.bottomRight.x * w
        val brY = quad.bottomRight.y * h
        val blX = quad.bottomLeft.x * w
        val blY = quad.bottomLeft.y * h

        val rawOutW = max(hypot(trX - tlX, trY - tlY), hypot(brX - blX, brY - blY)).coerceAtLeast(64f)
        val rawOutH = max(hypot(blX - tlX, blY - tlY), hypot(brX - trX, brY - trY)).coerceAtLeast(64f)

        val longest = max(rawOutW, rawOutH)
        return if (longest > maxDimension.toFloat()) {
            val scale = maxDimension.toFloat() / longest
            (rawOutW * scale).roundToInt().coerceAtLeast(64) to
                (rawOutH * scale).roundToInt().coerceAtLeast(64)
        } else {
            rawOutW.roundToInt().coerceAtLeast(64) to rawOutH.roundToInt().coerceAtLeast(64)
        }
    }
}
