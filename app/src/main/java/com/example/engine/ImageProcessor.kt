package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.example.data.model.CropQuad
import com.example.data.model.ExportImageFormat
import com.example.data.model.ScanFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Native Android bitmap processing engine for document scanning:
 * - EXIF-aware decoding with safe memory bounds
 * - Luminance-gradient automatic document edge detection
 * - 4-point perspective warp (Matrix.setPolyToPoly)
 * - Rotation, Filters (Original, Magic Enhanced, Grayscale, B&W, Crisp)
 * - Brightness & Contrast adjustments
 * - Dual-side ID Card layout compositor
 * - Signature overlay compositor
 * - JPG / PNG file export
 */
class ImageProcessor(private val context: Context) {

    suspend fun copyUriToLocalFile(uri: Uri, targetFile: File, maxDimension: Int = 2200): Boolean =
        withContext(Dispatchers.IO) {
            try {
                targetFile.parentFile?.mkdirs()
                val bitmap = decodeSampledBitmapFromUri(uri, maxDimension) ?: return@withContext false
                saveBitmap(bitmap, targetFile, ExportImageFormat.JPG, 92)
                bitmap.recycle()
                true
            } catch (_: Exception) {
                false
            }
        }

    fun decodeSampledBitmapFromFile(filePath: String, maxDimension: Int = 2000): Bitmap? {
        val file = File(filePath)
        if (!file.exists()) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(filePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(filePath, decodeOpts) ?: return null
        val exifOrientation = try {
            ExifInterface(filePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        return applyExifOrientation(raw, exifOrientation)
    }

    fun decodeSampledBitmapFromUri(uri: Uri, maxDimension: Int = 2000): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val exifOrientation = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        return applyExifOrientation(raw, exifOrientation)
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var sample = 1
        var curW = width
        var curH = height
        while (max(curW, curH) > maxDim * 1.4f) {
            sample *= 2
            curW /= 2
            curH /= 2
        }
        return sample
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated != bitmap) bitmap.recycle()
        return rotated
    }

    /**
     * Real automatic document boundary detection using connected-component foreground segmentation
     * and convex-hull quadrilateral fitting ([DocumentBoundaryDetector]).
     * Applies [rotationDegrees] before analysis so detected corners align 1:1 with the rotated preview.
     */
    suspend fun detectDocumentQuad(filePath: String, rotationDegrees: Int = 0): CropQuad =
        withContext(Dispatchers.Default) {
            val decoded = decodeSampledBitmapFromFile(filePath, 320) ?: return@withContext CropQuad()
            val normalizedRot = ((rotationDegrees % 360) + 360) % 360
            val small = if (normalizedRot != 0) {
                val m = Matrix().apply { postRotate(normalizedRot.toFloat()) }
                val rot = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
                if (rot != decoded) decoded.recycle()
                rot
            } else {
                decoded
            }
            try {
                val w = small.width
                val h = small.height
                if (w < 32 || h < 32) return@withContext CropQuad()

                val pixels = IntArray(w * h)
                small.getPixels(pixels, 0, w, 0, 0, w, h)

                val lum = IntArray(w * h) { i ->
                    val c = pixels[i]
                    (Color.red(c) * 77 + Color.green(c) * 150 + Color.blue(c) * 29) shr 8
                }

                val result = DocumentBoundaryDetector.detectFromLuminance(lum, w, h)
                if (result.detected && result.quad != null && CropGeometry.isValidConvexQuad(result.quad)) {
                    CropGeometry.clampToUnitBounds(result.quad)
                } else {
                    // Clean slight inset fallback when background contrast is insufficient so user can adjust manually
                    CropQuad(
                        topLeft = PointF(0.04f, 0.04f),
                        topRight = PointF(0.96f, 0.04f),
                        bottomRight = PointF(0.96f, 0.96f),
                        bottomLeft = PointF(0.04f, 0.96f)
                    )
                }
            } finally {
                small.recycle()
            }
        }

    /**
     * Performs true 4-point perspective deskew & crop using Matrix.setPolyToPoly.
     *
     * CRITICAL COORDINATE ALIGNMENT:
     * Applies [rotationDegrees] to the EXIF-corrected source image FIRST, matching the exact
     * orientation in which [quad] normalized [0..1] coordinates were edited on [CropEditScreen].
     * Preserves original image resolution (up to [maxDimension]) and exact output aspect ratio.
     */
    suspend fun applyPerspectiveCropAndRotate(
        sourcePath: String,
        outputPath: String,
        quad: CropQuad,
        rotationDegrees: Int,
        maxDimension: Int = 4096
    ): Boolean = withContext(Dispatchers.Default) {
        val rawSrc = decodeSampledBitmapFromFile(sourcePath, maxDimension) ?: return@withContext false
        val normalizedRot = ((rotationDegrees % 360) + 360) % 360
        val orientedSrc = if (normalizedRot != 0) {
            val rotMatrix = Matrix().apply { postRotate(normalizedRot.toFloat()) }
            val rotated = Bitmap.createBitmap(rawSrc, 0, 0, rawSrc.width, rawSrc.height, rotMatrix, true)
            if (rotated != rawSrc) rawSrc.recycle()
            rotated
        } else {
            rawSrc
        }

        try {
            val safeQuad = CropGeometry.clampToUnitBounds(quad)
            val validQuad = if (CropGeometry.isValidConvexQuad(safeQuad)) safeQuad else CropQuad.FULL

            val finalBitmap = if (validQuad.isFullFrame()) {
                orientedSrc.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                warpBitmapPerspective(orientedSrc, validQuad, maxDimension)
                    ?: return@withContext false
            }

            val outFile = File(outputPath)
            outFile.parentFile?.mkdirs()
            saveBitmap(finalBitmap, outFile, ExportImageFormat.JPG, 96)
            finalBitmap.recycle()
            outFile.exists() && outFile.length() > 0L
        } catch (_: Exception) {
            false
        } finally {
            orientedSrc.recycle()
        }
    }

    /**
     * Renders an in-memory perspective-corrected live preview bitmap from an already-oriented
     * preview bitmap and [quad], for real-time crop preview while dragging handles.
     */
    fun renderPerspectivePreview(
        orientedBitmap: Bitmap,
        quad: CropQuad,
        maxPreviewDim: Int = 520
    ): Bitmap? {
        if (orientedBitmap.isRecycled) return null
        val safeQuad = CropGeometry.clampToUnitBounds(quad)
        val validQuad = if (CropGeometry.isValidConvexQuad(safeQuad)) safeQuad else CropQuad.FULL
        return warpBitmapPerspective(orientedBitmap, validQuad, maxPreviewDim)
    }

    private fun warpBitmapPerspective(
        src: Bitmap,
        quad: CropQuad,
        maxDimension: Int
    ): Bitmap? {
        val w = src.width.toFloat()
        val h = src.height.toFloat()
        if (w <= 1f || h <= 1f) return null

        val tlX = quad.topLeft.x.coerceIn(0f, 1f) * w
        val tlY = quad.topLeft.y.coerceIn(0f, 1f) * h
        val trX = quad.topRight.x.coerceIn(0f, 1f) * w
        val trY = quad.topRight.y.coerceIn(0f, 1f) * h
        val brX = quad.bottomRight.x.coerceIn(0f, 1f) * w
        val brY = quad.bottomRight.y.coerceIn(0f, 1f) * h
        val blX = quad.bottomLeft.x.coerceIn(0f, 1f) * w
        val blY = quad.bottomLeft.y.coerceIn(0f, 1f) * h

        val (outW, outH) = CropGeometry.computePerspectiveOutputSize(
            quad = quad,
            imageWidth = src.width,
            imageHeight = src.height,
            maxDimension = maxDimension
        )

        val dstBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val srcPts = floatArrayOf(tlX, tlY, trX, trY, brX, brY, blX, blY)
        val dstPts = floatArrayOf(
            0f, 0f,
            outW.toFloat(), 0f,
            outW.toFloat(), outH.toFloat(),
            0f, outH.toFloat()
        )
        val matrix = Matrix()
        val mapped = matrix.setPolyToPoly(srcPts, 0, dstPts, 0, 4)
        if (!mapped) {
            dstBitmap.recycle()
            return null
        }

        val canvas = Canvas(dstBitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        canvas.drawBitmap(src, matrix, paint)
        return dstBitmap
    }

    /**
     * Applies one of the 5 real document filters + brightness & contrast adjustments,
     * saving the high-resolution enhanced result to [outputPath].
     */
    suspend fun applyFilterToFile(
        sourcePath: String,
        outputPath: String,
        filter: ScanFilter,
        brightness: Float = 0f,
        contrast: Float = 1f,
        maxDimension: Int = 2800
    ): Boolean = withContext(Dispatchers.Default) {
        val src = decodeSampledBitmapFromFile(sourcePath, maxDimension) ?: return@withContext false
        try {
            val processed = applyFilterToBitmap(src, filter, brightness, contrast)
            val outFile = File(outputPath)
            outFile.parentFile?.mkdirs()
            saveBitmap(processed, outFile, ExportImageFormat.JPG, 95)
            if (processed != src) processed.recycle()
            true
        } catch (_: Exception) {
            false
        } finally {
            src.recycle()
        }
    }

    fun applyFilterToBitmap(
        src: Bitmap,
        filter: ScanFilter,
        brightness: Float = 0f,
        contrast: Float = 1f
    ): Bitmap {
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val cm = ColorMatrix()

        when (filter) {
            ScanFilter.ORIGINAL -> {
                // Only user brightness/contrast
            }
            ScanFilter.ENHANCED -> {
                // Magic Colour: whitens paper background, removes uneven shadow cast, & pops ink/stamp color
                val enhanceContrast = 1.38f
                val enhanceBrightness = 22f
                val t = (-0.5f * enhanceContrast + 0.5f) * 255f + enhanceBrightness
                val enhanceMatrix = ColorMatrix(
                    floatArrayOf(
                        enhanceContrast, 0f, 0f, 0f, t,
                        0f, enhanceContrast, 0f, 0f, t,
                        0f, 0f, enhanceContrast, 0f, t,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                val sat = ColorMatrix().apply { setSaturation(1.32f) }
                cm.postConcat(sat)
                cm.postConcat(enhanceMatrix)
            }
            ScanFilter.GRAYSCALE -> {
                val gray = ColorMatrix().apply { setSaturation(0f) }
                val c = 1.18f
                val t = (-0.5f * c + 0.5f) * 255f + 8f
                val punch = ColorMatrix(
                    floatArrayOf(
                        c, 0f, 0f, 0f, t,
                        0f, c, 0f, 0f, t,
                        0f, 0f, c, 0f, t,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                cm.postConcat(gray)
                cm.postConcat(punch)
            }
            ScanFilter.CRISP_DOC -> {
                // High-key clean white background with sharp dark ink
                val sat = ColorMatrix().apply { setSaturation(0.35f) }
                val c = 1.55f
                val t = (-0.5f * c + 0.5f) * 255f + 30f
                val crisp = ColorMatrix(
                    floatArrayOf(
                        c, 0f, 0f, 0f, t,
                        0f, c, 0f, 0f, t,
                        0f, 0f, c, 0f, t,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                cm.postConcat(sat)
                cm.postConcat(crisp)
            }
            ScanFilter.BLACK_AND_WHITE -> {
                // First apply user adjustments via canvas, then run adaptive threshold binarization
                applyBrightnessContrastMatrix(cm, brightness, contrast)
                paint.colorFilter = ColorMatrixColorFilter(cm)
                canvas.drawBitmap(src, 0f, 0f, paint)
                applyAdaptiveBinarizationInPlace(out)
                return out
            }
        }

        if (brightness != 0f || contrast != 1f) {
            applyBrightnessContrastMatrix(cm, brightness, contrast)
        }

        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun applyBrightnessContrastMatrix(target: ColorMatrix, brightness: Float, contrast: Float) {
        val c = contrast.coerceIn(0.5f, 2.0f)
        val b = brightness.coerceIn(-80f, 80f)
        val t = (-0.5f * c + 0.5f) * 255f + b
        val bcMatrix = ColorMatrix(
            floatArrayOf(
                c, 0f, 0f, 0f, t,
                0f, c, 0f, 0f, t,
                0f, 0f, c, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        )
        target.postConcat(bcMatrix)
    }

    /**
     * Fast integral-image adaptive thresholding for crisp print-ready Black & White scans
     * even under uneven desk lighting.
     */
    private fun applyAdaptiveBinarizationInPlace(bitmap: Bitmap) {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val gray = IntArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            gray[i] = (Color.red(p) * 77 + Color.green(p) * 150 + Color.blue(p) * 29) shr 8
        }

        // Compute integral image for fast local mean in O(1) per pixel
        val integral = LongArray((w + 1) * (h + 1))
        val stride = w + 1
        for (y in 0 until h) {
            var rowSum = 0L
            val yOff = y * w
            val intRow = (y + 1) * stride
            val prevIntRow = y * stride
            for (x in 0 until w) {
                rowSum += gray[yOff + x]
                integral[intRow + x + 1] = integral[prevIntRow + x + 1] + rowSum
            }
        }

        val radius = max(12, min(w, h) / 24)
        val delta = 14 // Local darkness threshold below neighborhood average

        for (y in 0 until h) {
            val y1 = max(0, y - radius)
            val y2 = min(h - 1, y + radius)
            val rowOff = y * w
            for (x in 0 until w) {
                val x1 = max(0, x - radius)
                val x2 = min(w - 1, x + radius)
                val area = (x2 - x1 + 1) * (y2 - y1 + 1)
                val sum = integral[(y2 + 1) * stride + (x2 + 1)] -
                    integral[y1 * stride + (x2 + 1)] -
                    integral[(y2 + 1) * stride + x1] +
                    integral[y1 * stride + x1]
                val localMean = (sum / area).toInt()
                val v = gray[rowOff + x]
                pixels[rowOff + x] = if (v < localMean - delta) Color.BLACK else Color.WHITE
            }
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    /**
     * Combines captured Front and Back ID card photos neatly centered onto a crisp A4 portrait sheet.
     */
    suspend fun combineIdCardSides(
        frontPath: String,
        backPath: String,
        outputPath: String
    ): Boolean = withContext(Dispatchers.Default) {
        val front = decodeSampledBitmapFromFile(frontPath, 1400) ?: return@withContext false
        val back = decodeSampledBitmapFromFile(backPath, 1400) ?: run {
            front.recycle()
            return@withContext false
        }
        try {
            val pageW = 1240
            val pageH = 1754 // 150 DPI A4
            val sheet = Bitmap.createBitmap(pageW, pageH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(sheet)
            canvas.drawColor(Color.WHITE)

            val maxCardW = (pageW * 0.78f)
            val maxCardH = (pageH * 0.36f)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = Color.parseColor("#CBD5E1")
            }

            fun drawCenteredCard(card: Bitmap, centerY: Float) {
                val scale = min(maxCardW / card.width, maxCardH / card.height)
                val drawW = card.width * scale
                val drawH = card.height * scale
                val left = (pageW - drawW) / 2f
                val top = centerY - drawH / 2f
                val destRect = android.graphics.RectF(left, top, left + drawW, top + drawH)
                canvas.drawBitmap(card, null, destRect, paint)
                canvas.drawRect(destRect, borderPaint)
            }

            drawCenteredCard(front, pageH * 0.28f)
            drawCenteredCard(back, pageH * 0.72f)

            val outFile = File(outputPath)
            outFile.parentFile?.mkdirs()
            saveBitmap(sheet, outFile, ExportImageFormat.JPG, 92)
            sheet.recycle()
            true
        } catch (_: Exception) {
            false
        } finally {
            front.recycle()
            back.recycle()
        }
    }

    /**
     * Composites a transparent signature PNG onto a page bitmap at normalized coordinates.
     */
    fun overlaySignatureOnBitmap(
        pageBitmap: Bitmap,
        signatureBitmap: Bitmap,
        centerXNorm: Float,
        centerYNorm: Float,
        widthNorm: Float
    ): Bitmap {
        val result = pageBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)
        val targetW = (result.width * widthNorm.coerceIn(0.12f, 0.75f))
        val aspect = signatureBitmap.height.toFloat() / max(1, signatureBitmap.width).toFloat()
        val targetH = targetW * aspect
        val left = result.width * centerXNorm - targetW / 2f
        val top = result.height * centerYNorm - targetH / 2f
        val rect = android.graphics.RectF(left, top, left + targetW, top + targetH)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(signatureBitmap, null, rect, paint)
        return result
    }

    suspend fun createThumbnail(sourcePath: String, thumbPath: String, maxSize: Int = 420): Boolean =
        withContext(Dispatchers.Default) {
            val bmp = decodeSampledBitmapFromFile(sourcePath, maxSize) ?: return@withContext false
            try {
                val outFile = File(thumbPath)
                outFile.parentFile?.mkdirs()
                saveBitmap(bmp, outFile, ExportImageFormat.JPG, 82)
                true
            } finally {
                bmp.recycle()
            }
        }

    fun saveBitmap(
        bitmap: Bitmap,
        file: File,
        format: ExportImageFormat = ExportImageFormat.JPG,
        quality: Int = 92
    ) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            val compressFormat = when (format) {
                ExportImageFormat.JPG -> Bitmap.CompressFormat.JPEG
                ExportImageFormat.PNG -> Bitmap.CompressFormat.PNG
            }
            bitmap.compress(compressFormat, quality, out)
            out.flush()
        }
    }
}
