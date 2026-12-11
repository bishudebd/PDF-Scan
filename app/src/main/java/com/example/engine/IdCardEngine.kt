package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import com.example.data.model.CropQuad
import com.example.data.model.ExportImageFormat
import com.example.data.model.ScanFilter
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.min

enum class IdCardSide(val label: String) {
    FRONT("Front Side"),
    BACK("Back Side")
}

data class IdCardProcessedSide(
    val rawPath: String,
    val croppedPath: String,
    val quad: CropQuad,
    val rotationDegrees: Int = 0,
    val filter: ScanFilter = ScanFilter.ORIGINAL
)

data class IdCardPdfExportResult(
    val pdfFile: File,
    val combinedPreviewFile: File,
    val thumbnailFile: File,
    val isEncrypted: Boolean
)

/**
 * Dedicated on-device ID Card scanning & single-page A4 PDF layout engine.
 *
 * Capabilities:
 * - Automatic ID card boundary detection & perspective auto-crop.
 * - Per-side manual 4-corner perspective correction, 90° rotation, and optional enhancement filter.
 * - Combines Front and Back sides onto one crisp A4 PDF page at true ISO/IEC 7810 ID-1 proportions.
 * - Stores files strictly in app-private `secure_id_docs/` with `.nomedia` and owner-only permissions.
 * - Zero cloud uploads or AI service transmissions.
 */
class IdCardEngine(
    private val context: Context,
    private val imageProcessor: ImageProcessor
) {
    val secureSessionWorkDir: File
        get() = File(context.cacheDir, "id_card_work").apply {
            if (!exists()) mkdirs()
            val noMedia = File(this, ".nomedia")
            if (!noMedia.exists()) runCatching { noMedia.createNewFile() }
        }

    /**
     * Automatically detects the ID card boundary inside [rawImagePath] after applying [rotationDegrees],
     * falling back to a clean centered ISO ID-1 (1.586:1) frame if background contrast is low.
     */
    suspend fun detectIdCardQuad(rawImagePath: String, rotationDegrees: Int = 0): CropQuad = withContext(Dispatchers.Default) {
        val normalizedRot = ((rotationDegrees % 360) + 360) % 360
        val detected = imageProcessor.detectDocumentQuad(rawImagePath, normalizedRot)
        val widthFrac = (detected.topRight.x - detected.topLeft.x + detected.bottomRight.x - detected.bottomLeft.x) / 2f
        val heightFrac = (detected.bottomLeft.y - detected.topLeft.y + detected.bottomRight.y - detected.topRight.y) / 2f

        // If edge detection returned almost full-frame (low contrast desk), propose a gentle card inset
        val looksFullFrame = widthFrac > 0.91f && heightFrac > 0.91f
        if (!looksFullFrame && widthFrac in 0.25f..0.95f && heightFrac in 0.20f..0.95f) {
            return@withContext detected
        }

        // Compute centered ID-1 (85.6mm x 53.98mm ≈ 1.586:1) default crop frame inside the oriented photo
        val bmp = imageProcessor.decodeSampledBitmapFromFile(rawImagePath, 240)
        if (bmp != null) {
            try {
                val orientedW = if (normalizedRot == 90 || normalizedRot == 270) bmp.height else bmp.width
                val orientedH = if (normalizedRot == 90 || normalizedRot == 270) bmp.width else bmp.height
                val imgAspect = orientedW.toFloat() / orientedH.coerceAtLeast(1).toFloat()
                val targetAspect = 1.586f
                val cardWFrac: Float
                val cardHFrac: Float
                if (imgAspect >= targetAspect) {
                    cardHFrac = 0.78f
                    cardWFrac = (cardHFrac * targetAspect / imgAspect).coerceIn(0.45f, 0.92f)
                } else {
                    cardWFrac = 0.88f
                    cardHFrac = (cardWFrac * imgAspect / targetAspect).coerceIn(0.32f, 0.86f)
                }
                val left = ((1f - cardWFrac) / 2f).coerceIn(0.04f, 0.25f)
                val top = ((1f - cardHFrac) / 2f).coerceIn(0.06f, 0.34f)
                val right = 1f - left
                val bottom = 1f - top
                CropQuad(
                    topLeft = PointF(left, top),
                    topRight = PointF(right, top),
                    bottomRight = PointF(right, bottom),
                    bottomLeft = PointF(left, bottom)
                )
            } finally {
                bmp.recycle()
            }
        } else {
            CropQuad(
                topLeft = PointF(0.08f, 0.16f),
                topRight = PointF(0.92f, 0.16f),
                bottomRight = PointF(0.92f, 0.84f),
                bottomLeft = PointF(0.08f, 0.84f)
            )
        }
    }

    /**
     * Applies 4-point perspective crop, 90° rotation, and optional clarity filter to one card side.
     */
    suspend fun processCardSide(
        rawImagePath: String,
        side: IdCardSide,
        quad: CropQuad,
        rotationDegrees: Int,
        filter: ScanFilter = ScanFilter.ORIGINAL
    ): IdCardProcessedSide? = withContext(Dispatchers.Default) {
        val workDir = secureSessionWorkDir
        val stamp = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(5)}"
        val croppedFile = File(workDir, "${side.name.lowercase()}_crop_$stamp.jpg")
        val croppedOk = imageProcessor.applyPerspectiveCropAndRotate(
            sourcePath = rawImagePath,
            outputPath = croppedFile.absolutePath,
            quad = quad,
            rotationDegrees = rotationDegrees,
            maxDimension = 2000
        )
        if (!croppedOk || !croppedFile.exists()) return@withContext null

        val finalPath = if (filter != ScanFilter.ORIGINAL) {
            val filteredFile = File(workDir, "${side.name.lowercase()}_filt_$stamp.jpg")
            val ok = imageProcessor.applyFilterToFile(
                sourcePath = croppedFile.absolutePath,
                outputPath = filteredFile.absolutePath,
                filter = filter,
                maxDimension = 2000
            )
            if (ok && filteredFile.exists()) {
                croppedFile.delete()
                filteredFile.absolutePath
            } else {
                croppedFile.absolutePath
            }
        } else {
            croppedFile.absolutePath
        }

        PrivacyGuard.applyOwnerOnlyPermissions(File(finalPath))
        IdCardProcessedSide(
            rawPath = rawImagePath,
            croppedPath = finalPath,
            quad = quad,
            rotationDegrees = ((rotationDegrees % 360) + 360) % 360,
            filter = filter
        )
    }

    /**
     * Renders a crisp single-page A4 preview bitmap showing Front (top) and Back (bottom)
     * with optional hairline cut guides & Front/Back labels.
     */
    suspend fun renderCombinedA4Preview(
        frontPath: String,
        backPath: String,
        outputPreviewFile: File,
        includeLabels: Boolean = true,
        includeCutGuides: Boolean = true
    ): Boolean = withContext(Dispatchers.Default) {
        val front = imageProcessor.decodeSampledBitmapFromFile(frontPath, 1600) ?: return@withContext false
        val back = imageProcessor.decodeSampledBitmapFromFile(backPath, 1600) ?: run {
            front.recycle()
            return@withContext false
        }
        try {
            val pageW = 1240 // 150 DPI A4
            val pageH = 1754
            val sheet = Bitmap.createBitmap(pageW, pageH, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(sheet)
                canvas.drawColor(Color.WHITE)

                val maxCardW = pageW * 0.72f
                val maxCardH = pageH * 0.34f
                val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 2.5f
                    color = Color.rgb(203, 213, 225)
                }
                val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(100, 116, 139)
                    textSize = 24f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                }

                fun drawCardSlot(card: Bitmap, centerY: Float, caption: String) {
                    val scale = min(maxCardW / card.width.toFloat(), maxCardH / card.height.toFloat())
                    val drawW = card.width * scale
                    val drawH = card.height * scale
                    val left = (pageW - drawW) / 2f
                    val top = centerY - drawH / 2f
                    val destRect = RectF(left, top, left + drawW, top + drawH)
                    canvas.drawBitmap(card, null, destRect, imgPaint)
                    if (includeCutGuides) {
                        canvas.drawRect(destRect, borderPaint)
                    }
                    if (includeLabels) {
                        canvas.drawText(caption, pageW / 2f, top - 16f, labelPaint)
                    }
                }

                drawCardSlot(front, pageH * 0.28f, "FRONT")
                drawCardSlot(back, pageH * 0.72f, "BACK")

                outputPreviewFile.parentFile?.mkdirs()
                imageProcessor.saveBitmap(sheet, outputPreviewFile, ExportImageFormat.JPG, 94)
                PrivacyGuard.applyOwnerOnlyPermissions(outputPreviewFile)
                outputPreviewFile.exists() && outputPreviewFile.length() > 0L
            } finally {
                sheet.recycle()
            }
        } catch (_: Exception) {
            false
        } finally {
            front.recycle()
            back.recycle()
        }
    }

    /**
     * Generates a single-page high-resolution A4 PDF combining both ID card sides, stored securely
     * in app-private `secure_id_docs/` with owner-only permissions and optional AES-128 encryption.
     */
    suspend fun generateCombinedIdCardPdf(
        frontPath: String,
        backPath: String,
        title: String,
        includeLabels: Boolean = true,
        includeCutGuides: Boolean = true,
        optionalPassword: String = ""
    ): Result<IdCardPdfExportResult> = withContext(Dispatchers.IO) {
        runCatching {
            PdfManagementEngine.ensurePdfBoxInitialized(context)

            val secureVault = PrivacyGuard.secureIdDocsDir(context)
            val safeBase = title.trim()
                .ifBlank { FileShareHelper.generateDefaultDocTitle("ID_Card") }
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val sessionDir = File(secureVault, "id_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}").apply {
                mkdirs()
            }

            val combinedPreviewFile = File(sessionDir, "${safeBase}_combined.jpg")
            val previewOk = renderCombinedA4Preview(
                frontPath = frontPath,
                backPath = backPath,
                outputPreviewFile = combinedPreviewFile,
                includeLabels = includeLabels,
                includeCutGuides = includeCutGuides
            )
            require(previewOk) { "Could not compose front and back ID card sides." }

            val thumbFile = File(sessionDir, "thumbnail.jpg")
            imageProcessor.createThumbnail(combinedPreviewFile.absolutePath, thumbFile.absolutePath, 420)
            PrivacyGuard.applyOwnerOnlyPermissions(thumbFile)

            val pdfFile = File(sessionDir, "${safeBase}.pdf")
            val sheetBmp = imageProcessor.decodeSampledBitmapFromFile(combinedPreviewFile.absolutePath, 2200)
                ?: error("Could not read composed ID card sheet.")

            val shouldEncrypt = optionalPassword.length >= 4
            try {
                PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                    val page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    val pdImage = JPEGFactory.createFromImage(doc, sheetBmp, 0.94f)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(pdImage, 0f, 0f, PDRectangle.A4.width, PDRectangle.A4.height)
                    }

                    if (shouldEncrypt) {
                        val perms = AccessPermission().apply {
                            setCanPrint(true)
                            setCanExtractContent(false)
                            setCanModify(false)
                            setCanAssembleDocument(false)
                        }
                        val policy = StandardProtectionPolicy(optionalPassword, optionalPassword, perms).apply {
                            encryptionKeyLength = 128
                            isPreferAES = true
                        }
                        doc.protect(policy)
                    }

                    val tmpPdf = File(sessionDir, "${safeBase}.pdf.tmp")
                    try {
                        doc.save(tmpPdf)
                        if (pdfFile.exists()) pdfFile.delete()
                        if (!tmpPdf.renameTo(pdfFile)) {
                            tmpPdf.copyTo(pdfFile, overwrite = true)
                            tmpPdf.delete()
                        }
                    } finally {
                        if (tmpPdf.exists()) tmpPdf.delete()
                    }
                }
            } finally {
                sheetBmp.recycle()
            }

            require(pdfFile.exists() && pdfFile.length() >= 32L) { "ID Card PDF write failed." }
            PrivacyGuard.applyOwnerOnlyPermissions(pdfFile)

            IdCardPdfExportResult(
                pdfFile = pdfFile,
                combinedPreviewFile = combinedPreviewFile,
                thumbnailFile = if (thumbFile.exists()) thumbFile else combinedPreviewFile,
                isEncrypted = shouldEncrypt
            )
        }
    }
}
