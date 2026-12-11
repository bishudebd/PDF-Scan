package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.data.model.CropQuad
import com.example.engine.CropDisplayTransform
import com.example.engine.CropGeometry
import com.example.ui.theme.AccentEmerald
import com.example.ui.theme.CobaltBlue
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Interactive 4-point + 4-edge manual perspective crop overlay featuring:
 * - 4 independently draggable corner handles (TL, TR, BR, BL)
 * - 4 independently draggable edge midpoint handles (Top, Right, Bottom, Left)
 * - Pinch-to-zoom (1x..4x) & pan repositioning with exact inverse screen-to-image mapping
 * - Darkened outer mask outside the selected document quad
 * - Strict image-bounds clamping and convex-quad validation (handles never escape or cross)
 * - Active crosshair precision indicator while dragging
 */
@Composable
fun InteractiveCropCanvas(
    bitmap: Bitmap,
    quad: CropQuad,
    onQuadChange: (CropQuad) -> Unit,
    modifier: Modifier = Modifier,
    zoomScale: Float = 1f,
    panOffset: Offset = Offset.Zero,
    onTransformChange: (newZoom: Float, newPan: Offset) -> Unit = { _, _ -> }
) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    // -1 = none, 0..3 = TL/TR/BR/BL corners, 4..7 = Top/Right/Bottom/Left edges
    var activeHandle by remember { mutableIntStateOf(-1) }
    val density = LocalDensity.current
    val cornerHitRadiusPx = remember(density) { with(density) { 38.dp.toPx() } }
    val edgeHitRadiusPx = remember(density) { with(density) { 30.dp.toPx() } }

    val displayTransform = remember(boxSize, bitmap.width, bitmap.height, zoomScale, panOffset) {
        CropDisplayTransform(
            containerWidth = boxSize.width.toFloat(),
            containerHeight = boxSize.height.toFloat(),
            imageWidth = bitmap.width.toFloat(),
            imageHeight = bitmap.height.toFloat(),
            zoomScale = zoomScale,
            panX = panOffset.x,
            panY = panOffset.y
        )
    }

    // Keep latest references inside pointerInput(Unit) so dragging is NEVER cancelled mid-gesture
    val latestQuad by rememberUpdatedState(quad)
    val latestTransform by rememberUpdatedState(displayTransform)
    val latestZoom by rememberUpdatedState(zoomScale)
    val latestPan by rememberUpdatedState(panOffset)
    val latestOnQuadChange by rememberUpdatedState(onQuadChange)
    val latestOnTransformChange by rememberUpdatedState(onTransformChange)
    val latestBoxSize by rememberUpdatedState(boxSize)

    Box(
        modifier = modifier
            .clipToBounds()
            .background(Color(0xFF0A1220))
            .onSizeChanged { boxSize = it }
            .testTag("interactive_crop_canvas"),
        contentAlignment = Alignment.Center
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "Document page to crop",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = zoomScale
                    scaleY = zoomScale
                    translationX = panOffset.x
                    translationY = panOffset.y
                }
        )

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val downPos = firstDown.position
                        val t = latestTransform
                        val q = latestQuad

                        val cornerScreenPts = listOf(
                            t.normalizedToScreen(q.topLeft),
                            t.normalizedToScreen(q.topRight),
                            t.normalizedToScreen(q.bottomRight),
                            t.normalizedToScreen(q.bottomLeft)
                        )
                        val edgeMidpoints = listOf(
                            midpoint(cornerScreenPts[0], cornerScreenPts[1]), // Top (4)
                            midpoint(cornerScreenPts[1], cornerScreenPts[2]), // Right (5)
                            midpoint(cornerScreenPts[2], cornerScreenPts[3]), // Bottom (6)
                            midpoint(cornerScreenPts[3], cornerScreenPts[0])  // Left (7)
                        )

                        // Prioritize corners over edges so corner grabs always feel crisp
                        var grabbed = -1
                        var bestDist = cornerHitRadiusPx
                        cornerScreenPts.forEachIndexed { idx, pt ->
                            val d = hypot(downPos.x - pt.x, downPos.y - pt.y)
                            if (d < bestDist) {
                                bestDist = d
                                grabbed = idx
                            }
                        }
                        if (grabbed == -1) {
                            var bestEdgeDist = edgeHitRadiusPx
                            edgeMidpoints.forEachIndexed { idx, pt ->
                                val d = hypot(downPos.x - pt.x, downPos.y - pt.y)
                                if (d < bestEdgeDist) {
                                    bestEdgeDist = d
                                    grabbed = 4 + idx
                                }
                            }
                        }
                        activeHandle = grabbed

                        var wasMultiTouch = false
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break

                            if (pressed.size >= 2) {
                                // Two-finger pinch-to-zoom & pan
                                activeHandle = -1
                                wasMultiTouch = true
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                if (zoomChange != 1f || panChange != Offset.Zero) {
                                    val oldZoom = latestZoom.coerceIn(1f, 4f)
                                    val newZoom = (oldZoom * zoomChange).coerceIn(1f, 4f)
                                    val centroid = event.calculateCentroid(useCurrent = false)
                                    val cx = latestBoxSize.width / 2f
                                    val cy = latestBoxSize.height / 2f
                                    val ratio = newZoom / oldZoom
                                    val rawPanX = (latestPan.x - (centroid.x - cx)) * ratio + (centroid.x - cx) + panChange.x
                                    val rawPanY = (latestPan.y - (centroid.y - cy)) * ratio + (centroid.y - cy) + panChange.y
                                    val clamped = latestTransform.clampPan(rawPanX, rawPanY, newZoom)
                                    latestOnTransformChange(newZoom, clamped)
                                    pressed.forEach { it.consume() }
                                }
                            } else if (!wasMultiTouch) {
                                val change = pressed.first()
                                val delta = change.positionChange()
                                if (delta != Offset.Zero) {
                                    when (activeHandle) {
                                        in 0..3 -> {
                                            val norm = latestTransform.screenToNormalized(
                                                screen = change.position,
                                                clampToUnit = true
                                            )
                                            val updated = CropGeometry.moveCorner(
                                                quad = latestQuad,
                                                cornerIndex = activeHandle,
                                                targetNx = norm.x,
                                                targetNy = norm.y
                                            )
                                            latestOnQuadChange(updated)
                                            change.consume()
                                        }
                                        in 4..7 -> {
                                            val normDelta = latestTransform.screenDeltaToNormalized(
                                                dx = delta.x,
                                                dy = delta.y
                                            )
                                            val updated = CropGeometry.moveEdge(
                                                quad = latestQuad,
                                                edgeIndex = activeHandle - 4,
                                                deltaNx = normDelta.x,
                                                deltaNy = normDelta.y
                                            )
                                            latestOnQuadChange(updated)
                                            change.consume()
                                        }
                                        else -> {
                                            // Single-finger pan when zoomed in
                                            if (latestZoom > 1.02f) {
                                                val clamped = latestTransform.clampPan(
                                                    rawPanX = latestPan.x + delta.x,
                                                    rawPanY = latestPan.y + delta.y,
                                                    targetZoom = latestZoom
                                                )
                                                latestOnTransformChange(latestZoom, clamped)
                                                change.consume()
                                            }
                                        }
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })

                        activeHandle = -1
                    }
                }
        ) {
            val tl = displayTransform.normalizedToScreen(quad.topLeft)
            val tr = displayTransform.normalizedToScreen(quad.topRight)
            val br = displayTransform.normalizedToScreen(quad.bottomRight)
            val bl = displayTransform.normalizedToScreen(quad.bottomLeft)

            val quadPath = Path().apply {
                moveTo(tl.x, tl.y)
                lineTo(tr.x, tr.y)
                lineTo(br.x, br.y)
                lineTo(bl.x, bl.y)
                close()
            }

            // Darken area outside the selected document quad so crop boundaries are unmistakable
            val outerMaskPath = Path().apply {
                addRect(Rect(0f, 0f, size.width, size.height))
            }
            val dimmedMask = Path.combine(PathOperation.Difference, outerMaskPath, quadPath)
            drawPath(
                path = dimmedMask,
                color = Color.Black.copy(alpha = 0.54f)
            )

            // Subtle alignment grid (rule-of-thirds) inside quad
            val gridColor = Color.White.copy(alpha = 0.42f)
            for (f in listOf(0.333f, 0.666f)) {
                drawLine(gridColor, lerp(tl, tr, f), lerp(bl, br, f), strokeWidth = 1.5f)
                drawLine(gridColor, lerp(tl, bl, f), lerp(tr, br, f), strokeWidth = 1.5f)
            }

            // Crisp polygon border
            drawPath(
                path = quadPath,
                color = CobaltBlue,
                style = Stroke(width = 5.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )

            // 4 adjustable edge midpoint bar handles (Top, Right, Bottom, Left)
            val edges = listOf(tl to tr, tr to br, br to bl, bl to tl)
            edges.forEachIndexed { idx, (a, b) ->
                val isEdgeActive = activeHandle == 4 + idx
                val mid = midpoint(a, b)
                val angle = atan2(b.y - a.y, b.x - a.x)
                val halfLen = if (isEdgeActive) 28f else 20f
                val dx = cos(angle) * halfLen
                val dy = sin(angle) * halfLen
                val start = Offset(mid.x - dx, mid.y - dy)
                val end = Offset(mid.x + dx, mid.y + dy)
                drawLine(
                    color = if (isEdgeActive) AccentEmerald else Color.White,
                    start = start,
                    end = end,
                    strokeWidth = if (isEdgeActive) 13f else 10f,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = if (isEdgeActive) Color.White else CobaltBlue,
                    start = start,
                    end = end,
                    strokeWidth = if (isEdgeActive) 6f else 4.5f,
                    cap = StrokeCap.Round
                )
            }

            // 4 independently draggable corner handles
            listOf(tl, tr, br, bl).forEachIndexed { index, pt ->
                val isDragging = activeHandle == index
                val outerRadius = if (isDragging) 30f else 22f
                val accent = if (isDragging) AccentEmerald else CobaltBlue
                drawCircle(
                    color = accent.copy(alpha = if (isDragging) 0.35f else 0.22f),
                    radius = outerRadius + 12f,
                    center = pt
                )
                drawCircle(
                    color = Color.White,
                    radius = outerRadius,
                    center = pt
                )
                drawCircle(
                    color = accent,
                    radius = outerRadius - 5f,
                    center = pt,
                    style = Stroke(width = 5f)
                )
                // Precision crosshair dot when actively dragging this corner
                if (isDragging) {
                    drawCircle(
                        color = accent,
                        radius = 4.5f,
                        center = pt
                    )
                }
            }
        }
    }
}

private fun midpoint(a: Offset, b: Offset): Offset =
    Offset((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)

private fun lerp(a: Offset, b: Offset, t: Float): Offset =
    Offset(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
