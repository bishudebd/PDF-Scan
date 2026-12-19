package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer as AndroidPdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import com.example.data.model.PageSizeOption
import com.example.data.model.PdfExportSizePreset
import com.example.data.model.PdfQuality
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer as PdfBoxRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Exact, honest outcome of enforcing a maximum byte limit on a generated or updated PDF.
 * - [WithinLimit]: Measured disk bytes `<= maxSizeBytes`, page count verified intact.
 * - [ExceedsLimit]: Even at the lowest acceptable readable quality, actual disk bytes remain
 *   above `maxSizeBytes`. Never fakes size, never silently drops pages, and never claims success.
 * - [Failed]: IO / corruption / write error.
 */
sealed interface PdfSizeEnforcementResult {
    data class WithinLimit(
        val file: File,
        val actualBytes: Long,
        val limitBytes: Long,
        val pageCount: Int,
        val wasOptimized: Boolean,
        val preservedVectorContent: Boolean
    ) : PdfSizeEnforcementResult

    data class ExceedsLimit(
        val file: File,
        val actualBytes: Long,
        val limitBytes: Long,
        val pageCount: Int,
        val warningMessage: String
    ) : PdfSizeEnforcementResult

    data class Failed(val message: String) : PdfSizeEnforcementResult
}

data class OptimizationTier(
    val maxDimensionPx: Int,
    val jpegQuality: Float
)

/**
 * Enforces a strict maximum PDF export size (default 5 MB = 5,242,880 bytes) on every newly
 * generated or updated PDF, including split and extracted single-page files.
 *
 * Guarantees:
 * 1. Always measures actual file bytes on disk (`file.length()`).
 * 2. Preserves ALL pages — verifies `outputPageCount == expectedPageCount` on every pass.
 * 3. Preserves text & vector content first via in-place `PDImageXObject` stream optimization
 *    before falling back to readable rasterization.
 * 4. If the limit cannot be achieved at acceptable readability, returns [PdfSizeEnforcementResult.ExceedsLimit]
 *    so the UI warns the user and offers further compression or splitting.
 */
class PdfExportSizeEnforcer(
    private val context: Context,
    private val imageProcessor: ImageProcessor
) {

    private fun tempMemory(): MemoryUsageSetting = MemoryUsageSetting.setupTempFileOnly()

    /**
     * Generates a multi-page PDF from image files and enforces [maxSizeBytes] strictly.
     * Uses PDFBox [JPEGFactory] so embedded JPEG streams map directly to real compact byte sizes.
     */
    suspend fun generateSizeControlledPdfFromImages(
        imagePaths: List<String>,
        outputPdf: File,
        pageSize: PageSizeOption = PageSizeOption.A4,
        startingQuality: PdfQuality = PdfQuality.HIGH,
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfSizeEnforcementResult = withContext(Dispatchers.IO) {
        PdfManagementEngine.ensurePdfBoxInitialized(context)
        val validFiles = imagePaths.map(::File).filter { it.exists() && it.length() > 0L }
        if (validFiles.isEmpty()) {
            return@withContext PdfSizeEnforcementResult.Failed("No readable image files found.")
        }

        val tiers = buildImagePdfTiers(startingQuality)
        var lastWrittenBytes = 0L
        var anyOptimizationPass = false

        for ((tierIdx, tier) in tiers.withIndex()) {
            currentCoroutineContext().ensureActive()
            val labelPrefix = if (tierIdx == 0) {
                "Building PDF"
            } else {
                anyOptimizationPass = true
                "Optimizing PDF under ${FileShareHelper.formatFileSize(maxSizeBytes)} (pass ${tierIdx + 1}/${tiers.size})"
            }

            val writeOk = writeImagesToPdfFile(
                imageFiles = validFiles,
                outputPdf = outputPdf,
                pageSize = pageSize,
                tier = tier,
                labelPrefix = labelPrefix,
                onProgress = onProgress
            )
            if (!writeOk) {
                return@withContext PdfSizeEnforcementResult.Failed("Failed to write PDF file.")
            }

            val actualBytes = outputPdf.length()
            lastWrittenBytes = actualBytes
            val verifiedPages = countPagesSafe(outputPdf)
            if (verifiedPages != validFiles.size) {
                return@withContext PdfSizeEnforcementResult.Failed(
                    "PDF verification failed: expected ${validFiles.size} page(s), found $verifiedPages."
                )
            }

            if (actualBytes <= maxSizeBytes) {
                return@withContext PdfSizeEnforcementResult.WithinLimit(
                    file = outputPdf,
                    actualBytes = actualBytes,
                    limitBytes = maxSizeBytes,
                    pageCount = verifiedPages,
                    wasOptimized = anyOptimizationPass,
                    preservedVectorContent = false
                )
            }
        }

        val finalPages = countPagesSafe(outputPdf).coerceAtLeast(validFiles.size)
        PdfSizeEnforcementResult.ExceedsLimit(
            file = outputPdf,
            actualBytes = lastWrittenBytes,
            limitBytes = maxSizeBytes,
            pageCount = finalPages,
            warningMessage = buildOversizeWarning(lastWrittenBytes, maxSizeBytes, finalPages)
        )
    }

    /**
     * Enforces [maxSizeBytes] on an existing PDF file (merged, split, extracted, edited, annotated, signed).
     *
     * Strategy:
     * 1. Check actual bytes on disk. If already `<= maxSizeBytes`, return immediately (100% vector & text preserved).
     * 2. Run in-place `PDImageXObject` optimization passes, preserving all PDF text streams, fonts,
     *    vector graphics, and page dimensions!
     * 3. Only if still `> maxSizeBytes`, run readable streaming rasterization passes.
     * 4. Never silently drops pages; if still `> maxSizeBytes`, returns [PdfSizeEnforcementResult.ExceedsLimit].
     */
    suspend fun enforceLimitOnPdf(
        pdfFile: File,
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfSizeEnforcementResult = withContext(Dispatchers.IO) {
        PdfManagementEngine.ensurePdfBoxInitialized(context)
        if (!pdfFile.exists() || pdfFile.length() < 32L) {
            return@withContext PdfSizeEnforcementResult.Failed("PDF file is missing or invalid.")
        }

        val expectedPageCount = countPagesSafe(pdfFile, password)
        if (expectedPageCount <= 0) {
            return@withContext PdfSizeEnforcementResult.Failed("Unable to read pages from PDF.")
        }

        val initialBytes = pdfFile.length()
        if (initialBytes <= maxSizeBytes) {
            return@withContext PdfSizeEnforcementResult.WithinLimit(
                file = pdfFile,
                actualBytes = initialBytes,
                limitBytes = maxSizeBytes,
                pageCount = expectedPageCount,
                wasOptimized = false,
                preservedVectorContent = true
            )
        }

        val workDir = File(context.cacheDir, "size_opt_${System.currentTimeMillis()}").apply { mkdirs() }
        val originalBackup = File(workDir, "original_source.pdf")
        try {
            pdfFile.copyTo(originalBackup, overwrite = true)

            // Phase A: Vector & text-preserving in-place embedded image recompression
            var bestCandidate = originalBackup
            var bestBytes = initialBytes
            var bestPreservedVectors = true

            val vectorTiers = listOf(
                OptimizationTier(maxDimensionPx = 2200, jpegQuality = 0.78f),
                OptimizationTier(maxDimensionPx = 1750, jpegQuality = 0.66f),
                OptimizationTier(maxDimensionPx = 1400, jpegQuality = 0.54f),
                OptimizationTier(maxDimensionPx = 1100, jpegQuality = 0.44f),
                OptimizationTier(maxDimensionPx = 860, jpegQuality = 0.35f)
            )

            for ((idx, tier) in vectorTiers.withIndex()) {
                currentCoroutineContext().ensureActive()
                onProgress(
                    PdfProgress(
                        idx + 1,
                        vectorTiers.size + 3,
                        "Optimizing embedded images (pass ${idx + 1}/${vectorTiers.size})…"
                    )
                )
                val candidate = File(workDir, "vec_opt_$idx.pdf")
                val optimized = optimizeEmbeddedImagesInPlace(
                    sourcePdf = originalBackup,
                    outputPdf = candidate,
                    tier = tier,
                    password = password
                )
                if (optimized && candidate.exists() && candidate.length() > 32L) {
                    val pages = countPagesSafe(candidate, password)
                    if (pages == expectedPageCount) {
                        val size = candidate.length()
                        if (size < bestBytes) {
                            bestBytes = size
                            bestCandidate = candidate
                            bestPreservedVectors = true
                        }
                        if (size <= maxSizeBytes) {
                            replaceFileAtomically(candidate, pdfFile)
                            return@withContext PdfSizeEnforcementResult.WithinLimit(
                                file = pdfFile,
                                actualBytes = pdfFile.length(),
                                limitBytes = maxSizeBytes,
                                pageCount = expectedPageCount,
                                wasOptimized = true,
                                preservedVectorContent = true
                            )
                        }
                    }
                }
            }

            // Phase B: Readable rasterization fallback (only if in-place image recompression wasn't enough)
            val rasterTiers = listOf(
                OptimizationTier(maxDimensionPx = 1280, jpegQuality = 0.56f),
                OptimizationTier(maxDimensionPx = 980, jpegQuality = 0.44f),
                OptimizationTier(maxDimensionPx = 760, jpegQuality = 0.34f)
            )

            for ((idx, tier) in rasterTiers.withIndex()) {
                currentCoroutineContext().ensureActive()
                onProgress(
                    PdfProgress(
                        vectorTiers.size + idx + 1,
                        vectorTiers.size + rasterTiers.size,
                        "Compressing pages to fit under ${FileShareHelper.formatFileSize(maxSizeBytes)}…"
                    )
                )
                val candidate = File(workDir, "ras_opt_$idx.pdf")
                val ok = rasterizePdfToTier(
                    sourcePdf = originalBackup,
                    outputPdf = candidate,
                    tier = tier,
                    password = password
                )
                if (ok && candidate.exists() && candidate.length() > 32L) {
                    val pages = countPagesSafe(candidate)
                    if (pages == expectedPageCount) {
                        val size = candidate.length()
                        if (size < bestBytes) {
                            bestBytes = size
                            bestCandidate = candidate
                            bestPreservedVectors = false
                        }
                        if (size <= maxSizeBytes) {
                            replaceFileAtomically(candidate, pdfFile)
                            return@withContext PdfSizeEnforcementResult.WithinLimit(
                                file = pdfFile,
                                actualBytes = pdfFile.length(),
                                limitBytes = maxSizeBytes,
                                pageCount = expectedPageCount,
                                wasOptimized = true,
                                preservedVectorContent = false
                            )
                        }
                    }
                }
            }

            // Write back the smallest readable version we achieved, but HONESTLY report ExceedsLimit!
            if (bestCandidate != originalBackup && bestCandidate.exists()) {
                replaceFileAtomically(bestCandidate, pdfFile)
            }
            val finalMeasuredBytes = pdfFile.length()
            if (finalMeasuredBytes <= maxSizeBytes) {
                PdfSizeEnforcementResult.WithinLimit(
                    file = pdfFile,
                    actualBytes = finalMeasuredBytes,
                    limitBytes = maxSizeBytes,
                    pageCount = expectedPageCount,
                    wasOptimized = true,
                    preservedVectorContent = bestPreservedVectors
                )
            } else {
                PdfSizeEnforcementResult.ExceedsLimit(
                    file = pdfFile,
                    actualBytes = finalMeasuredBytes,
                    limitBytes = maxSizeBytes,
                    pageCount = expectedPageCount,
                    warningMessage = buildOversizeWarning(finalMeasuredBytes, maxSizeBytes, expectedPageCount)
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "enforceLimitOnPdf failed", e)
            PdfSizeEnforcementResult.Failed(e.localizedMessage ?: "Failed to optimize PDF size.")
        } finally {
            workDir.deleteRecursively()
        }
    }

    /**
     * Explicit user-approved aggressive compression tier when the user chooses "Compress Further"
     * after receiving an [PdfSizeEnforcementResult.ExceedsLimit] warning.
     */
    suspend fun compressFurtherExplicitly(
        pdfFile: File,
        maxSizeBytes: Long,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfSizeEnforcementResult = withContext(Dispatchers.IO) {
        PdfManagementEngine.ensurePdfBoxInitialized(context)
        val expectedPages = countPagesSafe(pdfFile, password)
        if (expectedPages <= 0) {
            return@withContext PdfSizeEnforcementResult.Failed("Unable to read pages from PDF.")
        }
        val workDir = File(context.cacheDir, "agg_opt_${System.currentTimeMillis()}").apply { mkdirs() }
        val backup = File(workDir, "src.pdf")
        try {
            pdfFile.copyTo(backup, overwrite = true)
            val aggressiveTiers = listOf(
                OptimizationTier(maxDimensionPx = 620, jpegQuality = 0.28f),
                OptimizationTier(maxDimensionPx = 500, jpegQuality = 0.22f)
            )
            var bestFile = backup
            var bestSize = pdfFile.length()
            for ((idx, tier) in aggressiveTiers.withIndex()) {
                currentCoroutineContext().ensureActive()
                onProgress(PdfProgress(idx + 1, aggressiveTiers.size, "Applying extra compression (${idx + 1}/${aggressiveTiers.size})…"))
                val candidate = File(workDir, "agg_$idx.pdf")
                if (rasterizePdfToTier(backup, candidate, tier, password)) {
                    val pages = countPagesSafe(candidate)
                    if (pages == expectedPages && candidate.length() < bestSize) {
                        bestSize = candidate.length()
                        bestFile = candidate
                        if (bestSize <= maxSizeBytes) {
                            replaceFileAtomically(candidate, pdfFile)
                            return@withContext PdfSizeEnforcementResult.WithinLimit(
                                file = pdfFile,
                                actualBytes = pdfFile.length(),
                                limitBytes = maxSizeBytes,
                                pageCount = expectedPages,
                                wasOptimized = true,
                                preservedVectorContent = false
                            )
                        }
                    }
                }
            }
            if (bestFile != backup && bestFile.exists()) {
                replaceFileAtomically(bestFile, pdfFile)
            }
            val measured = pdfFile.length()
            if (measured <= maxSizeBytes) {
                PdfSizeEnforcementResult.WithinLimit(pdfFile, measured, maxSizeBytes, expectedPages, true, false)
            } else {
                PdfSizeEnforcementResult.ExceedsLimit(
                    file = pdfFile,
                    actualBytes = measured,
                    limitBytes = maxSizeBytes,
                    pageCount = expectedPages,
                    warningMessage = buildOversizeWarning(measured, maxSizeBytes, expectedPages)
                )
            }
        } catch (e: Exception) {
            PdfSizeEnforcementResult.Failed(e.localizedMessage ?: "Extra compression failed.")
        } finally {
            workDir.deleteRecursively()
        }
    }

    private fun buildImagePdfTiers(startingQuality: PdfQuality): List<OptimizationTier> {
        val all = listOf(
            OptimizationTier(maxDimensionPx = 2400, jpegQuality = 0.88f),
            OptimizationTier(maxDimensionPx = 1900, jpegQuality = 0.78f),
            OptimizationTier(maxDimensionPx = 1550, jpegQuality = 0.66f),
            OptimizationTier(maxDimensionPx = 1250, jpegQuality = 0.54f),
            OptimizationTier(maxDimensionPx = 1000, jpegQuality = 0.44f),
            OptimizationTier(maxDimensionPx = 800, jpegQuality = 0.34f)
        )
        return when (startingQuality) {
            PdfQuality.HIGH -> all
            PdfQuality.MEDIUM -> all.drop(1)
            PdfQuality.LOW -> all.drop(2)
        }
    }

    private fun writeImagesToPdfFile(
        imageFiles: List<File>,
        outputPdf: File,
        pageSize: PageSizeOption,
        tier: OptimizationTier,
        labelPrefix: String,
        onProgress: (PdfProgress) -> Unit
    ): Boolean {
        val total = imageFiles.size
        var added = 0
        return try {
            PDDocument(tempMemory()).use { doc ->
                imageFiles.forEachIndexed { idx, imgFile ->
                    onProgress(PdfProgress(idx, total, "$labelPrefix (${idx + 1}/$total)…"))
                    val bmp = imageProcessor.decodeSampledBitmapFromFile(imgFile.absolutePath, tier.maxDimensionPx)
                        ?: return@forEachIndexed
                    try {
                        val (pageW, pageH) = computePageDimensions(bmp.width, bmp.height, pageSize)
                        val page = PDPage(PDRectangle(pageW, pageH))
                        doc.addPage(page)

                        val opaqueBmp = ensureOpaqueRgbBitmap(bmp)
                        val pdImage = try {
                            JPEGFactory.createFromImage(doc, opaqueBmp, tier.jpegQuality)
                        } finally {
                            if (opaqueBmp !== bmp) opaqueBmp.recycle()
                        }
                        val margin = if (pageSize == PageSizeOption.AUTO) 0f else 16f
                        val availW = pageW - margin * 2f
                        val availH = pageH - margin * 2f
                        val scale = min(availW / max(1, bmp.width).toFloat(), availH / max(1, bmp.height).toFloat())
                        val drawW = bmp.width * scale
                        val drawH = bmp.height * scale
                        val drawX = (pageW - drawW) / 2f
                        val drawY = (pageH - drawH) / 2f

                        PDPageContentStream(doc, page).use { cs ->
                            cs.setNonStrokingColor(1f, 1f, 1f)
                            cs.addRect(0f, 0f, pageW, pageH)
                            cs.fill()
                            cs.drawImage(pdImage, drawX, drawY, drawW, drawH)
                        }
                        added++
                    } finally {
                        bmp.recycle()
                    }
                }
                if (added == 0) return false
                onProgress(PdfProgress(total, total, "Saving PDF…"))
                saveDocumentAtomically(doc, outputPdf)
            }
            outputPdf.exists() && outputPdf.length() > 32L
        } catch (e: Exception) {
            Log.e(TAG, "writeImagesToPdfFile failed", e)
            false
        }
    }

    /**
     * Recompresses embedded [PDImageXObject] streams in place while preserving ALL text streams,
     * fonts, vector paths, annotations, and page boxes untouched.
     */
    private fun optimizeEmbeddedImagesInPlace(
        sourcePdf: File,
        outputPdf: File,
        tier: OptimizationTier,
        password: String
    ): Boolean {
        return try {
            PDDocument.load(sourcePdf, password, tempMemory()).use { doc ->
                if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                var replacedAny = false
                for (i in 0 until doc.numberOfPages) {
                    val page = doc.getPage(i)
                    val resources = page.resources ?: continue
                    if (recompressResourcesImages(doc, resources, tier, depth = 0)) {
                        replacedAny = true
                    }
                }
                if (!replacedAny) return false
                saveDocumentAtomically(doc, outputPdf)
            }
            outputPdf.exists() && outputPdf.length() > 32L
        } catch (e: Exception) {
            Log.w(TAG, "In-place image optimization skipped: ${e.message}")
            false
        }
    }

    private fun recompressResourcesImages(
        doc: PDDocument,
        resources: PDResources,
        tier: OptimizationTier,
        depth: Int
    ): Boolean {
        if (depth > 3) return false
        var modified = false
        val names = resources.xObjectNames?.toList().orEmpty()
        for (name in names) {
            val xObj = try {
                resources.getXObject(name)
            } catch (_: Exception) {
                null
            } ?: continue

            when (xObj) {
                is PDImageXObject -> {
                    // Skip stencil masks and small transparent stamps/signatures, but optimize large page/photo images
                    if (xObj.isStencil) continue
                    val isSmallAlphaOverlay = xObj.softMask != null && max(xObj.width, xObj.height) < 500
                    if (isSmallAlphaOverlay) continue
                    val origBmp = try {
                        xObj.image
                    } catch (_: Throwable) {
                        null
                    } ?: continue
                    try {
                        val scaled = scaleBitmapIfNeeded(origBmp, tier.maxDimensionPx)
                        val opaque = ensureOpaqueRgbBitmap(scaled)
                        try {
                            val replacement = JPEGFactory.createFromImage(doc, opaque, tier.jpegQuality)
                            resources.put(name, replacement)
                            modified = true
                        } finally {
                            if (opaque !== scaled) opaque.recycle()
                            if (scaled !== origBmp) scaled.recycle()
                        }
                    } finally {
                        origBmp.recycle()
                    }
                }
                is PDFormXObject -> {
                    val nestedRes = xObj.resources
                    if (nestedRes != null && recompressResourcesImages(doc, nestedRes, tier, depth + 1)) {
                        modified = true
                    }
                }
            }
        }
        return modified
    }

    private fun rasterizePdfToTier(
        sourcePdf: File,
        outputPdf: File,
        tier: OptimizationTier,
        password: String
    ): Boolean {
        return try {
            PDDocument.load(sourcePdf, password, tempMemory()).use { srcDoc ->
                val pageCount = srcDoc.numberOfPages
                if (pageCount <= 0) return false

                var pfd: ParcelFileDescriptor? = null
                var androidRenderer: AndroidPdfRenderer? = null
                try {
                    if (!srcDoc.isEncrypted) {
                        pfd = ParcelFileDescriptor.open(sourcePdf, ParcelFileDescriptor.MODE_READ_ONLY)
                        androidRenderer = try { AndroidPdfRenderer(pfd) } catch (_: Throwable) { null }
                    }
                    val boxRenderer = if (androidRenderer == null) PdfBoxRenderer(srcDoc) else null

                    PDDocument(tempMemory()).use { outDoc ->
                        for (i in 0 until pageCount) {
                            val srcPage = srcDoc.getPage(i)
                            val box = srcPage.cropBox ?: srcPage.mediaBox
                            val rot = ((srcPage.rotation % 360) + 360) % 360
                            val pageW = if (rot == 90 || rot == 270) box.height else box.width
                            val pageH = if (rot == 90 || rot == 270) box.width else box.height

                            val bmp = renderPage(i, tier.maxDimensionPx, androidRenderer, boxRenderer, pageW)
                                ?: return false
                            try {
                                val outPage = PDPage(PDRectangle(pageW, pageH))
                                outDoc.addPage(outPage)
                                val pdImg = JPEGFactory.createFromImage(outDoc, bmp, tier.jpegQuality)
                                PDPageContentStream(outDoc, outPage).use { cs ->
                                    cs.drawImage(pdImg, 0f, 0f, pageW, pageH)
                                }
                            } finally {
                                bmp.recycle()
                            }
                        }
                        saveDocumentAtomically(outDoc, outputPdf)
                    }
                } finally {
                    runCatching { androidRenderer?.close() }
                    runCatching { pfd?.close() }
                }
            }
            outputPdf.exists() && outputPdf.length() > 32L
        } catch (e: Exception) {
            Log.e(TAG, "rasterizePdfToTier failed", e)
            false
        }
    }

    private fun renderPage(
        pageIndex: Int,
        targetWidth: Int,
        androidRenderer: AndroidPdfRenderer?,
        boxRenderer: PdfBoxRenderer?,
        srcPageWidthPt: Float
    ): Bitmap? {
        if (androidRenderer != null && pageIndex in 0 until androidRenderer.pageCount) {
            return try {
                androidRenderer.openPage(pageIndex).use { page ->
                    val scale = targetWidth.toFloat() / max(1, page.width)
                    val w = targetWidth.coerceIn(160, 2200)
                    val h = (page.height * scale).roundToInt().coerceIn(160, 3200)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)
                    page.render(bmp, null, null, AndroidPdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    bmp
                }
            } catch (_: Exception) {
                null
            }
        }
        return try {
            val dpi = ((targetWidth.toFloat() / max(72f, srcPageWidthPt)) * 72f).coerceIn(48f, 180f)
            boxRenderer?.renderImageWithDPI(pageIndex, dpi, ImageType.RGB)
        } catch (_: Exception) {
            null
        }
    }

    private fun scaleBitmapIfNeeded(src: Bitmap, maxDim: Int): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= maxDim) return src
        val ratio = maxDim.toFloat() / longest.toFloat()
        val w = (src.width * ratio).roundToInt().coerceAtLeast(16)
        val h = (src.height * ratio).roundToInt().coerceAtLeast(16)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    /**
     * Converts an ARGB bitmap onto a solid white opaque RGB_565 bitmap so [JPEGFactory.createFromImage]
     * embeds a pure compact JPEG stream without an unnecessary alpha soft-mask stream.
     */
    private fun ensureOpaqueRgbBitmap(src: Bitmap): Bitmap {
        if (!src.hasAlpha() && src.config == Bitmap.Config.RGB_565) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.RGB_565)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, null)
        return out
    }

    private fun computePageDimensions(imgW: Int, imgH: Int, pageSize: PageSizeOption): Pair<Float, Float> {
        return when (pageSize) {
            PageSizeOption.AUTO -> {
                val scale = min(1f, 842f / max(1, max(imgW, imgH)).toFloat())
                (imgW * scale).coerceAtLeast(200f) to (imgH * scale).coerceAtLeast(200f)
            }
            else -> {
                val landscape = imgW > imgH
                if (landscape) pageSize.heightPt.toFloat() to pageSize.widthPt.toFloat()
                else pageSize.widthPt.toFloat() to pageSize.heightPt.toFloat()
            }
        }
    }

    private fun countPagesSafe(file: File, password: String = ""): Int {
        return try {
            PDDocument.load(file, password, tempMemory()).use { it.numberOfPages }
        } catch (_: Exception) {
            0
        }
    }

    private fun saveDocumentAtomically(doc: PDDocument, targetFile: File) {
        targetFile.parentFile?.mkdirs()
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.sizeopt.tmp")
        try {
            doc.save(tmpFile)
            replaceFileAtomically(tmpFile, targetFile)
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    private fun replaceFileAtomically(source: File, target: File) {
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        if (!source.renameTo(target)) {
            source.copyTo(target, overwrite = true)
            source.delete()
        }
    }

    private fun buildOversizeWarning(actualBytes: Long, limitBytes: Long, pageCount: Int): String {
        val actualStr = FileShareHelper.formatFileSize(actualBytes)
        val limitStr = FileShareHelper.formatFileSize(limitBytes)
        return "This $pageCount-page PDF is $actualStr after optimization, which exceeds your $limitStr target limit while maintaining readability. You can compress further or split it into smaller PDFs."
    }

    companion object {
        private const val TAG = "PdfExportSizeEnforcer"
    }
}
