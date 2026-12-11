package com.example.engine

import android.content.Context
import android.os.StatFs
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.example.data.model.CropQuad
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * Result of checking storage space before starting a scan or export.
 */
sealed class ScannerPreflightStatus {
    data object Ready : ScannerPreflightStatus()
    data class LowStorage(
        val availableBytes: Long,
        val requiredBytes: Long
    ) : ScannerPreflightStatus() {
        val availableMb: Long get() = availableBytes / (1024L * 1024L)
        val requiredMb: Long get() = requiredBytes / (1024L * 1024L)
    }
}

/**
 * Injectable disk space provider so storage guards are 100% deterministic and unit-testable.
 */
fun interface StorageSpaceProvider {
    fun availableBytes(path: String): Long
}

class StatFsStorageSpaceProvider : StorageSpaceProvider {
    override fun availableBytes(path: String): Long {
        return try {
            val stat = StatFs(path)
            stat.availableBytes
        } catch (_: Exception) {
            0L
        }
    }
}

/**
 * Dedicated Document Scanning Engine encapsulating low-storage pre-flight protection
 * for CameraX multi-page scanning, JPG export, and PDF generation.
 */
class DocumentScannerEngine(
    private val context: Context,
    private val storageSpaceProvider: StorageSpaceProvider = StatFsStorageSpaceProvider()
) {
    companion object {
        const val MIN_SCAN_STORAGE_BYTES: Long = 50L * 1024L * 1024L // 50 MB minimum for high-res multi-page scans
        const val MIN_EXPORT_STORAGE_BYTES: Long = 20L * 1024L * 1024L // 20 MB minimum for PDF/JPG output
        const val DEFAULT_MAX_PAGES: Int = 50
    }

    /**
     * Checks device free storage before capture or file generation.
     */
    fun checkStorage(requiredBytes: Long = MIN_SCAN_STORAGE_BYTES): ScannerPreflightStatus {
        val freeBytes = storageSpaceProvider.availableBytes(context.filesDir.absolutePath)
        return if (freeBytes < requiredBytes) {
            ScannerPreflightStatus.LowStorage(
                availableBytes = freeBytes,
                requiredBytes = requiredBytes
            )
        } else {
            ScannerPreflightStatus.Ready
        }
    }
}

/**
 * Live state emitted by [DocumentStabilityAnalyzer] during CameraX preview for optional auto-capture.
 */
data class AutoCaptureDetectionState(
    val documentDetected: Boolean = false,
    val detectedQuad: CropQuad? = null,
    val isSteady: Boolean = false,
    val isSharp: Boolean = true,
    val isWellLit: Boolean = true,
    val isFullyVisible: Boolean = true,
    val confidence: Float = 0f,
    val holdProgress: Float = 0f,       // 0f..1f toward automatic shutter trigger
    val countdownSeconds: Int? = null,  // 3..2..1 short visual countdown when locking
    val guidanceText: String = "Manual capture · Tap shutter to scan"
)

/**
 * Real CameraX ImageAnalysis analyzer operating on a background executor over the Y luminance plane:
 * - Strictly disabled (never triggers capture) whenever [isAutoCaptureEnabled] returns false.
 * - Extracts rotation-corrected upright luminance frames without blocking the UI thread.
 * - Uses [DocumentBoundaryDetector] to detect all 4 document corners, lighting, partial clipping,
 *   and Laplacian sharpness (rejecting blurred or partially visible documents).
 * - Tracks multi-frame stability across consecutive frames and emits a live visual countdown.
 * - Prevents duplicate automatic captures via cooldown + scene-change gating.
 */
class DocumentStabilityAnalyzer(
    private val isAutoCaptureEnabled: () -> Boolean,
    private val isCaptureBusy: () -> Boolean,
    private val onStateChanged: (AutoCaptureDetectionState) -> Unit,
    private val onAutoTriggerCapture: () -> Unit,
    private val requiredSteadyMs: Long = 1200L,
    private val cooldownMs: Long = 2200L,
    private val minStableFrames: Int = 3
) : ImageAnalysis.Analyzer {

    private var previousSample: IntArray? = null
    private var previousQuad: CropQuad? = null
    private var steadyStartTimeMs: Long = 0L
    private var stableFrameCount: Int = 0
    private var lastTriggerTimeMs: Long = 0L
    private var lastAnalyzeTimeMs: Long = 0L
    private var awaitingSceneChangeAfterCapture: Boolean = false
    private var lastCapturedQuad: CropQuad? = null
    private var lastCapturedSample: IntArray? = null
    private var lastReportedEnabled: Boolean = false

    override fun analyze(image: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastAnalyzeTimeMs < 130L) return
            lastAnalyzeTimeMs = now

            val enabled = isAutoCaptureEnabled()
            if (!enabled) {
                resetAllState()
                if (lastReportedEnabled) {
                    lastReportedEnabled = false
                    onStateChanged(
                        AutoCaptureDetectionState(
                            documentDetected = false,
                            detectedQuad = null,
                            isSteady = false,
                            holdProgress = 0f,
                            countdownSeconds = null,
                            guidanceText = "Auto Capture OFF · Tap shutter to scan"
                        )
                    )
                }
                return
            }
            lastReportedEnabled = true

            if (isCaptureBusy()) {
                resetSteadyOnly()
                return
            }

            val upright = extractUprightLuminance(image, targetLongEdge = 160) ?: return
            val nextState = processFrame(
                lum = upright.luminance,
                width = upright.width,
                height = upright.height,
                nowMs = now
            )
            onStateChanged(nextState)
        } finally {
            image.close()
        }
    }

    /**
     * Deterministic frame-processing state machine exposed for direct JVM unit testing
     * as well as live CameraX [ImageAnalysis] frames.
     */
    fun processFrame(
        lum: IntArray,
        width: Int,
        height: Int,
        nowMs: Long
    ): AutoCaptureDetectionState {
        if (!isAutoCaptureEnabled()) {
            resetAllState()
            return AutoCaptureDetectionState(
                documentDetected = false,
                detectedQuad = null,
                isSteady = false,
                holdProgress = 0f,
                countdownSeconds = null,
                guidanceText = "Auto Capture OFF · Tap shutter to scan"
            )
        }

        if (isCaptureBusy()) {
            resetSteadyOnly()
            return AutoCaptureDetectionState(
                documentDetected = false,
                detectedQuad = null,
                isSteady = false,
                holdProgress = 0f,
                countdownSeconds = null,
                guidanceText = "Capturing page…"
            )
        }

        val detection = DocumentBoundaryDetector.detectFromLuminance(lum, width, height)
        val motionDelta = computeMeanFrameDiff(lum, previousSample)

        // Duplicate capture guard: wait for cooldown AND either scene movement or new document
        if (awaitingSceneChangeAfterCapture) {
            val inCooldown = (nowMs - lastTriggerTimeMs) < cooldownMs
            val diffFromCaptured = computeMeanFrameDiff(lum, lastCapturedSample)
            val quadChanged = if (detection.quad != null && lastCapturedQuad != null) {
                CropGeometry.maxCornerDelta(detection.quad, lastCapturedQuad!!) > 0.07f
            } else {
                !detection.detected
            }

            if (inCooldown || (!quadChanged && diffFromCaptured < 15f)) {
                previousSample = lum.copyOf()
                previousQuad = detection.quad
                return AutoCaptureDetectionState(
                    documentDetected = detection.detected,
                    detectedQuad = detection.quad,
                    isSteady = false,
                    isSharp = detection.isSharp,
                    isWellLit = detection.isWellLit,
                    isFullyVisible = detection.isFullyVisible,
                    confidence = detection.confidence,
                    holdProgress = 0f,
                    countdownSeconds = null,
                    guidanceText = "Captured! Present next page…"
                )
            } else {
                awaitingSceneChangeAfterCapture = false
                lastCapturedQuad = null
                lastCapturedSample = null
            }
        }

        if (!detection.detected || detection.quad == null) {
            resetSteadyOnly()
            previousSample = lum.copyOf()
            previousQuad = null
            val msg = if (!detection.isWellLit) {
                "Improve lighting · Point camera at document"
            } else {
                "Align all 4 document corners inside frame"
            }
            return AutoCaptureDetectionState(
                documentDetected = false,
                detectedQuad = null,
                isSteady = false,
                isSharp = false,
                isWellLit = detection.isWellLit,
                isFullyVisible = false,
                confidence = detection.confidence,
                holdProgress = 0f,
                countdownSeconds = null,
                guidanceText = msg
            )
        }

        val quad = detection.quad

        if (!detection.isWellLit) {
            resetSteadyOnly()
            previousSample = lum.copyOf()
            previousQuad = quad
            return AutoCaptureDetectionState(
                documentDetected = true,
                detectedQuad = quad,
                isSteady = false,
                isSharp = detection.isSharp,
                isWellLit = false,
                isFullyVisible = detection.isFullyVisible,
                confidence = detection.confidence,
                holdProgress = 0f,
                countdownSeconds = null,
                guidanceText = if (detection.meanLuminance < 45f) "Too dark · Turn on flash or add light" else "Too bright · Reduce glare on page"
            )
        }

        if (!detection.isFullyVisible) {
            resetSteadyOnly()
            previousSample = lum.copyOf()
            previousQuad = quad
            return AutoCaptureDetectionState(
                documentDetected = true,
                detectedQuad = quad,
                isSteady = false,
                isSharp = detection.isSharp,
                isWellLit = true,
                isFullyVisible = false,
                confidence = detection.confidence,
                holdProgress = 0f,
                countdownSeconds = null,
                guidanceText = "Move back · Keep entire document inside frame"
            )
        }

        if (!detection.isSharp) {
            resetSteadyOnly()
            previousSample = lum.copyOf()
            previousQuad = quad
            return AutoCaptureDetectionState(
                documentDetected = true,
                detectedQuad = quad,
                isSteady = false,
                isSharp = false,
                isWellLit = true,
                isFullyVisible = true,
                confidence = detection.confidence,
                holdProgress = 0f,
                countdownSeconds = null,
                guidanceText = "Blurry image · Hold steady to focus"
            )
        }

        if (detection.confidence < 0.35f) {
            resetSteadyOnly()
            previousSample = lum.copyOf()
            previousQuad = quad
            return AutoCaptureDetectionState(
                documentDetected = true,
                detectedQuad = quad,
                isSteady = false,
                isSharp = true,
                isWellLit = true,
                isFullyVisible = true,
                confidence = detection.confidence,
                holdProgress = 0f,
                countdownSeconds = null,
                guidanceText = "Center document against contrasting surface"
            )
        }

        val prevQuad = previousQuad
        val cornerDrift = if (prevQuad != null) CropGeometry.maxCornerDelta(quad, prevQuad) else 1f
        val isFrameSteady = prevQuad != null && cornerDrift <= 0.032f && motionDelta <= 10f

        previousSample = lum.copyOf()
        previousQuad = quad

        if (!isFrameSteady) {
            steadyStartTimeMs = nowMs
            stableFrameCount = 1
            return AutoCaptureDetectionState(
                documentDetected = true,
                detectedQuad = quad,
                isSteady = false,
                isSharp = true,
                isWellLit = true,
                isFullyVisible = true,
                confidence = detection.confidence,
                holdProgress = 0.08f,
                countdownSeconds = 3,
                guidanceText = "Document detected · Hold still…"
            )
        }

        if (steadyStartTimeMs == 0L) {
            steadyStartTimeMs = nowMs
        }
        stableFrameCount++

        val elapsed = (nowMs - steadyStartTimeMs).coerceAtLeast(0L)
        val timeProgress = (elapsed.toFloat() / requiredSteadyMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
        val frameProgress = (stableFrameCount.toFloat() / minStableFrames.coerceAtLeast(1)).coerceIn(0f, 1f)
        val progress = minOf(timeProgress, frameProgress)

        val remainingMs = (requiredSteadyMs - elapsed).coerceAtLeast(0L)
        val countdown = if (progress >= 1f) {
            null
        } else {
            val stepMs = (requiredSteadyMs / 3.0).coerceAtLeast(100.0)
            ceil(remainingMs / stepMs).toInt().coerceIn(1, 3)
        }

        if (elapsed >= requiredSteadyMs && stableFrameCount >= minStableFrames) {
            lastTriggerTimeMs = nowMs
            awaitingSceneChangeAfterCapture = true
            lastCapturedQuad = quad
            lastCapturedSample = lum.copyOf()
            resetSteadyOnly()
            onAutoTriggerCapture()
            return AutoCaptureDetectionState(
                documentDetected = true,
                detectedQuad = quad,
                isSteady = true,
                isSharp = true,
                isWellLit = true,
                isFullyVisible = true,
                confidence = detection.confidence,
                holdProgress = 1f,
                countdownSeconds = null,
                guidanceText = "Capturing…"
            )
        }

        return AutoCaptureDetectionState(
            documentDetected = true,
            detectedQuad = quad,
            isSteady = true,
            isSharp = true,
            isWellLit = true,
            isFullyVisible = true,
            confidence = detection.confidence,
            holdProgress = progress,
            countdownSeconds = countdown,
            guidanceText = if (countdown != null) "Hold steady · Capturing in $countdown…" else "Capturing…"
        )
    }

    /** Explicitly clears post-capture latch (e.g., when user switches pages or toggles mode). */
    fun resetAllState() {
        steadyStartTimeMs = 0L
        stableFrameCount = 0
        previousSample = null
        previousQuad = null
        awaitingSceneChangeAfterCapture = false
        lastCapturedQuad = null
        lastCapturedSample = null
    }

    private fun resetSteadyOnly() {
        steadyStartTimeMs = 0L
        stableFrameCount = 0
    }

    private data class UprightLuminance(val luminance: IntArray, val width: Int, val height: Int)

    /**
     * Downsamples the CameraX Y-plane directly into an upright luminance grid matching
     * [ImageProxy.getImageInfo]'s rotationDegrees so detected quad coordinates align with PreviewView.
     */
    private fun extractUprightLuminance(image: ImageProxy, targetLongEdge: Int): UprightLuminance? {
        val yPlane = image.planes.firstOrNull() ?: return null
        val buffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride
        val srcW = image.width
        val srcH = image.height
        if (srcW < 32 || srcH < 32) return null

        val rotation = ((image.imageInfo.rotationDegrees % 360) + 360) % 360
        val swapDims = rotation == 90 || rotation == 270
        val uprightSrcW = if (swapDims) srcH else srcW
        val uprightSrcH = if (swapDims) srcW else srcH

        val scale = targetLongEdge.toFloat() / max(uprightSrcW, uprightSrcH).toFloat()
        val dstW = (uprightSrcW * scale).toInt().coerceAtLeast(32)
        val dstH = (uprightSrcH * scale).toInt().coerceAtLeast(32)
        val out = IntArray(dstW * dstH)
        val limit = buffer.limit()

        for (dy in 0 until dstH) {
            val uy = (dy * uprightSrcH) / dstH
            val dstRow = dy * dstW
            for (dx in 0 until dstW) {
                val ux = (dx * uprightSrcW) / dstW
                val sx: Int
                val sy: Int
                when (rotation) {
                    90 -> {
                        sx = uy
                        sy = srcH - 1 - ux
                    }
                    180 -> {
                        sx = srcW - 1 - ux
                        sy = srcH - 1 - uy
                    }
                    270 -> {
                        sx = srcW - 1 - uy
                        sy = ux
                    }
                    else -> {
                        sx = ux
                        sy = uy
                    }
                }
                val idx = sy.coerceIn(0, srcH - 1) * rowStride + sx.coerceIn(0, srcW - 1) * pixelStride
                if (idx in 0 until limit) {
                    out[dstRow + dx] = buffer.get(idx).toInt() and 0xFF
                }
            }
        }
        return UprightLuminance(out, dstW, dstH)
    }

    private fun computeMeanFrameDiff(current: IntArray, previous: IntArray?): Float {
        if (previous == null || previous.size != current.size || current.isEmpty()) return 999f
        var diffSum = 0L
        for (i in current.indices) {
            diffSum += abs(current[i] - previous[i])
        }
        return diffSum.toFloat() / current.size
    }

    companion object {
        data class GridEvaluation(
            val hasDocumentContrast: Boolean,
            val isSteady: Boolean,
            val contrastDelta: Float,
            val motionDelta: Float
        )

        /**
         * Pure deterministic luminance-grid evaluation (unit-tested directly in JVM tests).
         */
        fun evaluateLuminanceGrid(
            current: IntArray,
            gridW: Int,
            gridH: Int,
            previous: IntArray?
        ): GridEvaluation {
            var borderSum = 0L
            var borderCount = 0
            var centerSum = 0L
            var centerCount = 0

            for (y in 0 until gridH) {
                for (x in 0 until gridW) {
                    val v = current[y * gridW + x]
                    val isBorder = x <= 1 || x >= gridW - 2 || y <= 1 || y >= gridH - 2
                    val isCenter = x in (gridW / 4) until (gridW * 3 / 4) &&
                        y in (gridH / 4) until (gridH * 3 / 4)
                    if (isBorder) {
                        borderSum += v
                        borderCount++
                    } else if (isCenter) {
                        centerSum += v
                        centerCount++
                    }
                }
            }

            val borderAvg = if (borderCount > 0) borderSum.toFloat() / borderCount else 0f
            val centerAvg = if (centerCount > 0) centerSum.toFloat() / centerCount else 0f
            val contrastDelta = abs(centerAvg - borderAvg)
            val hasDocument = contrastDelta >= 22f && centerAvg >= 75f

            val motionDelta = if (previous != null && previous.size == current.size) {
                var diffSum = 0L
                for (i in current.indices) {
                    diffSum += abs(current[i] - previous[i])
                }
                diffSum.toFloat() / current.size
            } else {
                999f
            }

            return GridEvaluation(
                hasDocumentContrast = hasDocument,
                isSteady = motionDelta <= 8.5f,
                contrastDelta = contrastDelta,
                motionDelta = motionDelta
            )
        }
    }
}

