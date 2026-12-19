package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer as AndroidPdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import com.example.data.model.ExportImageFormat
import com.example.data.model.PageSizeOption
import com.example.data.model.PdfExportSizePreset
import com.example.data.model.PdfQuality
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer as PdfBoxRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class PdfProgress(
    val current: Int,
    val total: Int,
    val label: String
) {
    val fraction: Float
        get() = if (total <= 0) 0f else (current.toFloat() / total.toFloat()).coerceIn(0f, 1f)
}

sealed interface PdfInspectionResult {
    data class Valid(
        val pageCount: Int,
        val isEncrypted: Boolean,
        val fileSizeBytes: Long
    ) : PdfInspectionResult

    data object EncryptedNeedsPassword : PdfInspectionResult
    data class Corrupted(val reason: String) : PdfInspectionResult
    data class InvalidFormat(val reason: String) : PdfInspectionResult
    data object FileNotFound : PdfInspectionResult
}

sealed interface PdfOpResult<out T> {
    data class Success<T>(val data: T) : PdfOpResult<T>
    data class SizeLimitExceeded(
        val file: File,
        val actualBytes: Long,
        val limitBytes: Long,
        val pageCount: Int,
        val warningMessage: String
    ) : PdfOpResult<Nothing>
    data class PasswordRequired(val filePath: String) : PdfOpResult<Nothing>
    data object InvalidPassword : PdfOpResult<Nothing>
    data class CorruptedPdf(val message: String) : PdfOpResult<Nothing>
    data class Error(val message: String) : PdfOpResult<Nothing>
}

data class PdfSourceInput(
    val file: File,
    val password: String = ""
)

data class OrganizedPageSpec(
    val originalPageIndex: Int,
    val extraRotationDegrees: Int = 0
)

data class PdfTextAnnotationSpec(
    val pageIndex: Int,
    val text: String,
    val xNorm: Float = 0.14f,
    val yNorm: Float = 0.22f,
    val fontSizePt: Float = 18f,
    val colorArgb: Int = Color.rgb(15, 37, 71),
    val bold: Boolean = true
)

data class PdfHighlightSpec(
    val pageIndex: Int,
    val leftNorm: Float = 0.12f,
    val topNorm: Float = 0.30f,
    val widthNorm: Float = 0.68f,
    val heightNorm: Float = 0.07f,
    val colorArgb: Int = Color.rgb(255, 235, 59),
    val alpha: Float = 0.38f
)

data class PdfProtectionOptions(
    val userPassword: String,
    val ownerPassword: String = userPassword,
    val allowPrinting: Boolean = true,
    val allowCopying: Boolean = false
)

/**
 * Full-featured, memory-managed native Android PDF engine powered by Apache PDFBox-Android
 * and Android PdfRenderer.
 *
 * Design guarantees:
 * - Never mutates or overwrites original source PDF files; every operation writes to a brand new file.
 * - Uses disk-backed temp memory (`MemoryUsageSetting.setupTempFileOnly()`) so large PDFs do not OOM.
 * - Immediately recycles every intermediate Bitmap in streaming page loops.
 * - Validates headers, detects encrypted/corrupted/invalid PDFs, and verifies output integrity before
 *   returning [PdfOpResult.Success].
 */
class PdfManagementEngine(
    private val context: Context,
    private val imageProcessor: ImageProcessor,
    val sizeEnforcer: PdfExportSizeEnforcer = PdfExportSizeEnforcer(context, imageProcessor)
) {
    init {
        ensurePdfBoxInitialized(context)
    }

    private fun tempMemory(): MemoryUsageSetting = MemoryUsageSetting.setupTempFileOnly()

    /**
     * Validates a PDF file before reading or editing, cleanly distinguishing valid,
     * password-encrypted, corrupted, non-PDF, and missing files.
     */
    suspend fun inspectPdf(file: File, password: String = ""): PdfInspectionResult =
        withContext(Dispatchers.IO) {
            if (!file.exists()) return@withContext PdfInspectionResult.FileNotFound
            val size = file.length()
            if (size < 16L) {
                return@withContext PdfInspectionResult.InvalidFormat("File is empty or too small to be a valid PDF.")
            }
            if (!hasPdfHeader(file)) {
                return@withContext PdfInspectionResult.InvalidFormat("File does not have a valid %PDF header.")
            }
            try {
                PDDocument.load(file, password, tempMemory()).use { doc ->
                    val count = doc.numberOfPages
                    if (count <= 0) {
                        PdfInspectionResult.Corrupted("PDF contains zero readable pages.")
                    } else {
                        PdfInspectionResult.Valid(
                            pageCount = count,
                            isEncrypted = doc.isEncrypted,
                            fileSizeBytes = size
                        )
                    }
                }
            } catch (_: InvalidPasswordException) {
                PdfInspectionResult.EncryptedNeedsPassword
            } catch (e: IOException) {
                PdfInspectionResult.Corrupted(e.localizedMessage ?: "PDF structure appears corrupted or truncated.")
            } catch (e: Exception) {
                PdfInspectionResult.Corrupted(e.localizedMessage ?: "Unable to read PDF document.")
            }
        }

    /**
     * 1. Image to PDF converter (preserves source images, supports multi-page streaming with progress).
     */
    suspend fun imagesToPdf(
        imageFiles: List<File>,
        outputPdf: File,
        pageSize: PageSizeOption = PageSizeOption.A4,
        quality: PdfQuality = PdfQuality.HIGH,
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<File> = withContext(Dispatchers.IO) {
        if (imageFiles.isEmpty()) return@withContext PdfOpResult.Error("Select at least one image.")
        when (
            val res = sizeEnforcer.generateSizeControlledPdfFromImages(
                imagePaths = imageFiles.map { it.absolutePath },
                outputPdf = outputPdf,
                pageSize = pageSize,
                startingQuality = quality,
                maxSizeBytes = maxSizeBytes,
                onProgress = onProgress
            )
        ) {
            is PdfSizeEnforcementResult.WithinLimit -> verifyWrittenPdf(res.file)
            is PdfSizeEnforcementResult.ExceedsLimit -> PdfOpResult.SizeLimitExceeded(
                file = res.file,
                actualBytes = res.actualBytes,
                limitBytes = res.limitBytes,
                pageCount = res.pageCount,
                warningMessage = res.warningMessage
            )
            is PdfSizeEnforcementResult.Failed -> {
                outputPdf.delete()
                PdfOpResult.Error(res.message)
            }
        }
    }

    /**
     * 2. Lossless PDF Merger (preserves all original files, supports large PDFs via temp-file memory).
     */
    suspend fun mergePdfs(
        sources: List<PdfSourceInput>,
        outputPdf: File,
        onProgress: (PdfProgress) -> Unit = {},
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES
    ): PdfOpResult<File> = withContext(Dispatchers.IO) {
        if (sources.size < 2) {
            return@withContext PdfOpResult.Error("Select at least 2 PDF files to merge.")
        }
        val openedDocs = mutableListOf<PDDocument>()
        try {
            var totalPages = 0
            sources.forEachIndexed { idx, src ->
                onProgress(PdfProgress(idx, sources.size * 2, "Validating PDF ${idx + 1} of ${sources.size}…"))
                if (!src.file.exists() || !hasPdfHeader(src.file)) {
                    return@withContext PdfOpResult.CorruptedPdf("Invalid or missing PDF: ${src.file.name}")
                }
                val loaded = try {
                    PDDocument.load(src.file, src.password, tempMemory())
                } catch (_: InvalidPasswordException) {
                    return@withContext if (src.password.isEmpty()) {
                        PdfOpResult.PasswordRequired(src.file.absolutePath)
                    } else {
                        PdfOpResult.InvalidPassword
                    }
                } catch (e: IOException) {
                    return@withContext PdfOpResult.CorruptedPdf("Corrupted PDF (${src.file.name}): ${e.localizedMessage ?: "unreadable"}")
                }
                if (loaded.isEncrypted) loaded.isAllSecurityToBeRemoved = true
                openedDocs.add(loaded)
                totalPages += loaded.numberOfPages
            }

            if (totalPages <= 0) {
                return@withContext PdfOpResult.CorruptedPdf("Selected PDFs contain no readable pages.")
            }

            PDDocument(tempMemory()).use { merged ->
                var copiedPages = 0
                openedDocs.forEach { srcDoc ->
                    for (i in 0 until srcDoc.numberOfPages) {
                        val imported = merged.importPage(srcDoc.getPage(i))
                        imported.rotation = srcDoc.getPage(i).rotation
                        copiedPages++
                        onProgress(
                            PdfProgress(
                                copiedPages,
                                totalPages,
                                "Merging page $copiedPages of $totalPages…"
                            )
                        )
                    }
                }
                onProgress(PdfProgress(totalPages, totalPages, "Writing merged PDF…"))
                saveDocumentAtomically(merged, outputPdf)
            }
            verifyAndEnforceSizeLimit(outputPdf, maxSizeBytes, onProgress)
        } catch (e: Exception) {
            Log.e(TAG, "mergePdfs failed", e)
            outputPdf.delete()
            PdfOpResult.Error(e.localizedMessage ?: "Failed to merge PDFs.")
        } finally {
            openedDocs.forEach { runCatching { it.close() } }
        }
    }

    /**
     * 3. Lossless PDF Splitter (extracts chosen 0-based page indices into a brand new PDF).
     */
    suspend fun splitPdf(
        sourceFile: File,
        selectedPageIndices: List<Int>,
        outputPdf: File,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {},
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES
    ): PdfOpResult<File> = organizePdfPages(
        sourceFile = sourceFile,
        pageSpecs = selectedPageIndices.distinct().map { OrganizedPageSpec(it, 0) },
        outputPdf = outputPdf,
        password = password,
        progressVerb = "Extracting",
        onProgress = onProgress,
        maxSizeBytes = maxSizeBytes
    )

    /**
     * 4. Streaming PDF Compressor (renders page-by-page with immediate bitmap recycling so large PDFs
     * stay memory-safe, preserves original file, and returns real before/after byte sizes).
     */
    suspend fun compressPdf(
        sourceFile: File,
        outputPdf: File,
        quality: PdfQuality,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<CompressResult> = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || !hasPdfHeader(sourceFile)) {
            return@withContext PdfOpResult.CorruptedPdf("Source file is missing or not a valid PDF.")
        }
        val originalSize = sourceFile.length()
        val targetWidth = when (quality) {
            PdfQuality.HIGH -> 1450
            PdfQuality.MEDIUM -> 1050
            PdfQuality.LOW -> 720
        }
        val jpegQualityFloat = when (quality) {
            PdfQuality.HIGH -> 0.80f
            PdfQuality.MEDIUM -> 0.62f
            PdfQuality.LOW -> 0.42f
        }

        try {
            PDDocument.load(sourceFile, password, tempMemory()).use { srcDoc ->
                val pageCount = srcDoc.numberOfPages
                if (pageCount <= 0) {
                    return@withContext PdfOpResult.CorruptedPdf("PDF contains no readable pages.")
                }

                // Prefer Android PdfRenderer for speed on unencrypted PDFs, fallback to PDFBox PDFRenderer
                val useAndroidRenderer = !srcDoc.isEncrypted
                var androidPfd: ParcelFileDescriptor? = null
                var androidRenderer: AndroidPdfRenderer? = null
                val boxRenderer = if (!useAndroidRenderer) PdfBoxRenderer(srcDoc) else null

                try {
                    if (useAndroidRenderer) {
                        androidPfd = ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        androidRenderer = try {
                            AndroidPdfRenderer(androidPfd)
                        } catch (_: Throwable) {
                            null
                        }
                    }
                    val fallbackBoxRenderer = if (androidRenderer == null) (boxRenderer ?: PdfBoxRenderer(srcDoc)) else null

                    PDDocument(tempMemory()).use { compressedDoc ->
                        for (i in 0 until pageCount) {
                            onProgress(PdfProgress(i, pageCount, "Compressing page ${i + 1} of $pageCount…"))
                            val srcPage = srcDoc.getPage(i)
                            val mediaBox = srcPage.cropBox ?: srcPage.mediaBox
                            val rotation = ((srcPage.rotation % 360) + 360) % 360
                            val pageW = if (rotation == 90 || rotation == 270) mediaBox.height else mediaBox.width
                            val pageH = if (rotation == 90 || rotation == 270) mediaBox.width else mediaBox.height

                            val bmp = renderSinglePageInternal(
                                pageIndex = i,
                                targetWidth = targetWidth,
                                androidRenderer = androidRenderer,
                                boxRenderer = fallbackBoxRenderer,
                                srcPageWidthPt = pageW
                            ) ?: continue

                            try {
                                val outPage = PDPage(PDRectangle(pageW, pageH))
                                compressedDoc.addPage(outPage)
                                val pdImg = JPEGFactory.createFromImage(compressedDoc, bmp, jpegQualityFloat)
                                PDPageContentStream(compressedDoc, outPage).use { cs ->
                                    cs.drawImage(pdImg, 0f, 0f, pageW, pageH)
                                }
                            } finally {
                                bmp.recycle()
                            }
                        }

                        onProgress(PdfProgress(pageCount, pageCount, "Finalizing compressed PDF…"))
                        saveDocumentAtomically(compressedDoc, outputPdf)
                    }
                } finally {
                    runCatching { androidRenderer?.close() }
                    runCatching { androidPfd?.close() }
                }

                when (val check = verifyWrittenPdf(outputPdf)) {
                    is PdfOpResult.Success -> PdfOpResult.Success(
                        CompressResult(
                            outputFile = outputPdf,
                            originalSizeBytes = originalSize,
                            compressedSizeBytes = outputPdf.length(),
                            pageCount = pageCount
                        )
                    )
                    is PdfOpResult.SizeLimitExceeded -> check
                    is PdfOpResult.Error -> check
                    is PdfOpResult.CorruptedPdf -> check
                    is PdfOpResult.PasswordRequired -> check
                    PdfOpResult.InvalidPassword -> PdfOpResult.InvalidPassword
                }
            }
        } catch (_: InvalidPasswordException) {
            if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
            else PdfOpResult.InvalidPassword
        } catch (e: IOException) {
            outputPdf.delete()
            PdfOpResult.CorruptedPdf(e.localizedMessage ?: "PDF is corrupted and cannot be compressed.")
        } catch (e: Exception) {
            Log.e(TAG, "compressPdf failed", e)
            outputPdf.delete()
            PdfOpResult.Error(e.localizedMessage ?: "PDF compression failed.")
        }
    }

    /**
     * 5. Lossless PDF Page Rotation (preserves original file & all vector text).
     */
    suspend fun rotatePdfPages(
        sourceFile: File,
        extraRotationsByIndex: Map<Int, Int>,
        outputPdf: File,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<File> = withContext(Dispatchers.IO) {
        val inspection = inspectPdf(sourceFile, password)
        val total = when (inspection) {
            is PdfInspectionResult.Valid -> inspection.pageCount
            PdfInspectionResult.EncryptedNeedsPassword ->
                return@withContext if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath) else PdfOpResult.InvalidPassword
            is PdfInspectionResult.Corrupted -> return@withContext PdfOpResult.CorruptedPdf(inspection.reason)
            is PdfInspectionResult.InvalidFormat -> return@withContext PdfOpResult.CorruptedPdf(inspection.reason)
            PdfInspectionResult.FileNotFound -> return@withContext PdfOpResult.Error("Source PDF file not found.")
        }
        val specs = (0 until total).map { idx ->
            OrganizedPageSpec(originalPageIndex = idx, extraRotationDegrees = extraRotationsByIndex[idx] ?: 0)
        }
        organizePdfPages(sourceFile, specs, outputPdf, password, "Rotating", onProgress)
    }

    /**
     * 6. Lossless PDF Page Reordering (preserves original file).
     */
    suspend fun reorderPdfPages(
        sourceFile: File,
        newPageOrder: List<Int>,
        outputPdf: File,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<File> = organizePdfPages(
        sourceFile = sourceFile,
        pageSpecs = newPageOrder.map { OrganizedPageSpec(it, 0) },
        outputPdf = outputPdf,
        password = password,
        progressVerb = "Reordering",
        onProgress = onProgress
    )

    /**
     * 7. Lossless PDF Page Deletion (guards against deleting all pages, preserves original file).
     */
    suspend fun deletePdfPages(
        sourceFile: File,
        pageIndicesToDelete: Set<Int>,
        outputPdf: File,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<File> = withContext(Dispatchers.IO) {
        val inspection = inspectPdf(sourceFile, password)
        val total = when (inspection) {
            is PdfInspectionResult.Valid -> inspection.pageCount
            PdfInspectionResult.EncryptedNeedsPassword ->
                return@withContext if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath) else PdfOpResult.InvalidPassword
            is PdfInspectionResult.Corrupted -> return@withContext PdfOpResult.CorruptedPdf(inspection.reason)
            is PdfInspectionResult.InvalidFormat -> return@withContext PdfOpResult.CorruptedPdf(inspection.reason)
            PdfInspectionResult.FileNotFound -> return@withContext PdfOpResult.Error("Source PDF file not found.")
        }
        val remaining = (0 until total).filterNot { it in pageIndicesToDelete }
        if (remaining.isEmpty()) {
            return@withContext PdfOpResult.Error("Cannot delete all pages. At least 1 page must remain.")
        }
        organizePdfPages(
            sourceFile = sourceFile,
            pageSpecs = remaining.map { OrganizedPageSpec(it, 0) },
            outputPdf = outputPdf,
            password = password,
            progressVerb = "Updating",
            onProgress = onProgress
        )
    }

    /**
     * Unified lossless Page Organizer executing rotate + reorder + delete in a single memory-safe pass.
     */
    suspend fun organizePdfPages(
        sourceFile: File,
        pageSpecs: List<OrganizedPageSpec>,
        outputPdf: File,
        password: String = "",
        progressVerb: String = "Processing",
        onProgress: (PdfProgress) -> Unit = {},
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES
    ): PdfOpResult<File> = withContext(Dispatchers.IO) {
        if (pageSpecs.isEmpty()) {
            return@withContext PdfOpResult.Error("At least one page must remain in the output PDF.")
        }
        if (!sourceFile.exists() || !hasPdfHeader(sourceFile)) {
            return@withContext PdfOpResult.CorruptedPdf("Source file is missing or not a valid PDF.")
        }
        try {
            PDDocument.load(sourceFile, password, tempMemory()).use { srcDoc ->
                if (srcDoc.isEncrypted) srcDoc.isAllSecurityToBeRemoved = true
                val srcCount = srcDoc.numberOfPages
                if (srcCount <= 0) return@withContext PdfOpResult.CorruptedPdf("PDF has zero pages.")

                PDDocument(tempMemory()).use { outDoc ->
                    val total = pageSpecs.size
                    pageSpecs.forEachIndexed { idx, spec ->
                        if (spec.originalPageIndex !in 0 until srcCount) return@forEachIndexed
                        onProgress(PdfProgress(idx, total, "$progressVerb page ${idx + 1} of $total…"))
                        val sourcePage = srcDoc.getPage(spec.originalPageIndex)
                        val imported = outDoc.importPage(sourcePage)
                        val normalizedRot = (((sourcePage.rotation + spec.extraRotationDegrees) % 360) + 360) % 360
                        imported.rotation = normalizedRot
                    }
                    if (outDoc.numberOfPages == 0) {
                        return@withContext PdfOpResult.Error("No valid pages selected.")
                    }
                    onProgress(PdfProgress(total, total, "Saving updated PDF…"))
                    saveDocumentAtomically(outDoc, outputPdf)
                }
            }
            verifyAndEnforceSizeLimit(outputPdf, maxSizeBytes, onProgress)
        } catch (_: InvalidPasswordException) {
            if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
            else PdfOpResult.InvalidPassword
        } catch (e: IOException) {
            outputPdf.delete()
            PdfOpResult.CorruptedPdf(e.localizedMessage ?: "PDF is corrupted or unreadable.")
        } catch (e: Exception) {
            Log.e(TAG, "organizePdfPages failed", e)
            outputPdf.delete()
            PdfOpResult.Error(e.localizedMessage ?: "Unable to reorganize PDF pages.")
        }
    }

    /**
     * 8. Add Real Embedded Vector Text to PDF (preserves original file & all existing content).
     */
    suspend fun addTextToPdf(
        sourceFile: File,
        spec: PdfTextAnnotationSpec,
        outputPdf: File,
        password: String = "",
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<File> = withContext(Dispatchers.IO) {
        val cleanText = spec.text.trim()
        if (cleanText.isEmpty()) return@withContext PdfOpResult.Error("Enter text to add to the PDF.")
        if (!sourceFile.exists() || !hasPdfHeader(sourceFile)) {
            return@withContext PdfOpResult.CorruptedPdf("Source file is missing or not a valid PDF.")
        }
        try {
            onProgress(PdfProgress(1, 3, "Loading PDF document…"))
            PDDocument.load(sourceFile, password, tempMemory()).use { doc ->
                if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                if (spec.pageIndex !in 0 until doc.numberOfPages) {
                    return@withContext PdfOpResult.Error("Target page ${spec.pageIndex + 1} is out of bounds.")
                }

                onProgress(PdfProgress(2, 3, "Embedding text on page ${spec.pageIndex + 1}…"))
                val page = doc.getPage(spec.pageIndex)
                val box = page.cropBox ?: page.mediaBox
                val font = if (spec.bold) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA
                val fontSize = spec.fontSizePt.coerceIn(8f, 64f)

                val xPt = box.lowerLeftX + box.width * spec.xNorm.coerceIn(0.04f, 0.90f)
                val startYPt = box.upperRightY - box.height * spec.yNorm.coerceIn(0.05f, 0.94f)
                val lineHeight = fontSize * 1.28f

                // Sanitize to WinAnsi-safe characters so PDType1Font never throws on exotic glyphs
                val lines = cleanText.split("\n").map { sanitizeWinAnsi(it) }

                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.setNonStrokingColor(
                        Color.red(spec.colorArgb) / 255f,
                        Color.green(spec.colorArgb) / 255f,
                        Color.blue(spec.colorArgb) / 255f
                    )
                    cs.beginText()
                    cs.setFont(font, fontSize)
                    cs.newLineAtOffset(xPt, startYPt)
                    lines.forEachIndexed { lineIdx, line ->
                        if (lineIdx > 0) cs.newLineAtOffset(0f, -lineHeight)
                        cs.showText(line)
                    }
                    cs.endText()
                }

                onProgress(PdfProgress(3, 3, "Saving annotated PDF…"))
                saveDocumentAtomically(doc, outputPdf)
            }
            verifyAndEnforceSizeLimit(outputPdf, maxSizeBytes, onProgress)
        } catch (_: InvalidPasswordException) {
            if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
            else PdfOpResult.InvalidPassword
        } catch (e: IOException) {
            outputPdf.delete()
            PdfOpResult.CorruptedPdf(e.localizedMessage ?: "Unable to annotate corrupted PDF.")
        } catch (e: Exception) {
            Log.e(TAG, "addTextToPdf failed", e)
            outputPdf.delete()
            PdfOpResult.Error(e.localizedMessage ?: "Failed to add text to PDF.")
        }
    }

    /**
     * 9. Real Semi-Transparent PDF Highlight Overlay (preserves original file & underlying text).
     */
    suspend fun highlightPdf(
        sourceFile: File,
        spec: PdfHighlightSpec,
        outputPdf: File,
        password: String = "",
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<File> = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || !hasPdfHeader(sourceFile)) {
            return@withContext PdfOpResult.CorruptedPdf("Source file is missing or not a valid PDF.")
        }
        try {
            onProgress(PdfProgress(1, 3, "Loading PDF document…"))
            PDDocument.load(sourceFile, password, tempMemory()).use { doc ->
                if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                if (spec.pageIndex !in 0 until doc.numberOfPages) {
                    return@withContext PdfOpResult.Error("Target page ${spec.pageIndex + 1} is out of bounds.")
                }

                onProgress(PdfProgress(2, 3, "Applying highlight on page ${spec.pageIndex + 1}…"))
                val page = doc.getPage(spec.pageIndex)
                val box = page.cropBox ?: page.mediaBox
                val rectW = box.width * spec.widthNorm.coerceIn(0.06f, 0.96f)
                val rectH = box.height * spec.heightNorm.coerceIn(0.02f, 0.45f)
                val rectX = box.lowerLeftX + box.width * spec.leftNorm.coerceIn(0f, 0.94f)
                val rectTopY = box.upperRightY - box.height * spec.topNorm.coerceIn(0f, 0.96f)
                val rectBottomY = (rectTopY - rectH).coerceAtLeast(box.lowerLeftY)

                val gs = PDExtendedGraphicsState().apply {
                    nonStrokingAlphaConstant = spec.alpha.coerceIn(0.15f, 0.65f)
                }

                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.saveGraphicsState()
                    cs.setGraphicsStateParameters(gs)
                    cs.setNonStrokingColor(
                        Color.red(spec.colorArgb) / 255f,
                        Color.green(spec.colorArgb) / 255f,
                        Color.blue(spec.colorArgb) / 255f
                    )
                    cs.addRect(rectX, rectBottomY, rectW, rectH)
                    cs.fill()
                    cs.restoreGraphicsState()
                }

                onProgress(PdfProgress(3, 3, "Saving highlighted PDF…"))
                saveDocumentAtomically(doc, outputPdf)
            }
            verifyAndEnforceSizeLimit(outputPdf, maxSizeBytes, onProgress)
        } catch (_: InvalidPasswordException) {
            if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
            else PdfOpResult.InvalidPassword
        } catch (e: IOException) {
            outputPdf.delete()
            PdfOpResult.CorruptedPdf(e.localizedMessage ?: "Unable to highlight corrupted PDF.")
        } catch (e: Exception) {
            Log.e(TAG, "highlightPdf failed", e)
            outputPdf.delete()
            PdfOpResult.Error(e.localizedMessage ?: "Failed to highlight PDF.")
        }
    }

    /**
     * 10. Real Handwritten Signature stamping directly onto PDF page via PDFBox (keeps underlying
     * vector text crisp and preserves original file).
     */
    suspend fun signPdf(
        sourceFile: File,
        pageIndex: Int,
        signatureBitmap: Bitmap,
        centerXNorm: Float,
        centerYNorm: Float,
        widthNorm: Float,
        outputPdf: File,
        password: String = "",
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<File> = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || !hasPdfHeader(sourceFile)) {
            return@withContext PdfOpResult.CorruptedPdf("Source file is missing or not a valid PDF.")
        }
        try {
            onProgress(PdfProgress(1, 3, "Loading PDF document…"))
            PDDocument.load(sourceFile, password, tempMemory()).use { doc ->
                if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                if (pageIndex !in 0 until doc.numberOfPages) {
                    return@withContext PdfOpResult.Error("Target page ${pageIndex + 1} is out of bounds.")
                }

                onProgress(PdfProgress(2, 3, "Embedding signature on page ${pageIndex + 1}…"))
                val page = doc.getPage(pageIndex)
                val box = page.cropBox ?: page.mediaBox

                val pdSignature = LosslessFactory.createFromImage(doc, signatureBitmap)
                val drawW = box.width * widthNorm.coerceIn(0.12f, 0.72f)
                val aspect = signatureBitmap.height.toFloat() / max(1, signatureBitmap.width).toFloat()
                val drawH = drawW * aspect
                val drawX = box.lowerLeftX + box.width * centerXNorm.coerceIn(0.10f, 0.90f) - drawW / 2f
                val centerYPt = box.upperRightY - box.height * centerYNorm.coerceIn(0.08f, 0.92f)
                val drawY = centerYPt - drawH / 2f

                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.drawImage(pdSignature, drawX, drawY, drawW, drawH)
                }

                onProgress(PdfProgress(3, 3, "Saving signed PDF…"))
                saveDocumentAtomically(doc, outputPdf)
            }
            verifyAndEnforceSizeLimit(outputPdf, maxSizeBytes, onProgress)
        } catch (_: InvalidPasswordException) {
            if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
            else PdfOpResult.InvalidPassword
        } catch (e: IOException) {
            outputPdf.delete()
            PdfOpResult.CorruptedPdf(e.localizedMessage ?: "Unable to sign corrupted PDF.")
        } catch (e: Exception) {
            Log.e(TAG, "signPdf failed", e)
            outputPdf.delete()
            PdfOpResult.Error(e.localizedMessage ?: "Failed to sign PDF.")
        }
    }

    /**
     * 11. Real AES-128 PDF Password Protection & Encrypted PDF Export.
     * Verifies post-write that the exported PDF requires the configured password before succeeding.
     */
    suspend fun protectPdf(
        sourceFile: File,
        options: PdfProtectionOptions,
        outputPdf: File,
        sourcePassword: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<File> = withContext(Dispatchers.IO) {
        if (options.userPassword.length < 4) {
            return@withContext PdfOpResult.Error("Password must be at least 4 characters long.")
        }
        if (!sourceFile.exists() || !hasPdfHeader(sourceFile)) {
            return@withContext PdfOpResult.CorruptedPdf("Source file is missing or not a valid PDF.")
        }
        try {
            onProgress(PdfProgress(1, 4, "Loading source PDF…"))
            PDDocument.load(sourceFile, sourcePassword, tempMemory()).use { doc ->
                if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                if (doc.numberOfPages <= 0) {
                    return@withContext PdfOpResult.CorruptedPdf("PDF contains no readable pages.")
                }

                onProgress(PdfProgress(2, 4, "Applying AES-128 encryption…"))
                val accessPermission = AccessPermission().apply {
                    setCanPrint(options.allowPrinting)
                    setCanPrintFaithful(options.allowPrinting)
                    setCanExtractContent(options.allowCopying)
                    setCanModify(false)
                    setCanAssembleDocument(false)
                }
                val ownerPass = options.ownerPassword.ifBlank { options.userPassword }
                val policy = StandardProtectionPolicy(ownerPass, options.userPassword, accessPermission).apply {
                    encryptionKeyLength = 128
                    isPreferAES = true
                }
                doc.protect(policy)

                onProgress(PdfProgress(3, 4, "Writing encrypted PDF…"))
                saveDocumentAtomically(doc, outputPdf)
            }

            onProgress(PdfProgress(4, 4, "Verifying PDF encryption…"))
            if (!outputPdf.exists() || outputPdf.length() <= 0L) {
                return@withContext PdfOpResult.Error("Encrypted PDF write failed.")
            }
            // Confirm encryption actually took effect and unlocks with the user's password
            val lockedCheck = inspectPdf(outputPdf, password = "")
            val unlockCheck = inspectPdf(outputPdf, password = options.userPassword)
            if (lockedCheck != PdfInspectionResult.EncryptedNeedsPassword || unlockCheck !is PdfInspectionResult.Valid) {
                outputPdf.delete()
                return@withContext PdfOpResult.Error("Encryption verification failed.")
            }
            PdfOpResult.Success(outputPdf)
        } catch (_: InvalidPasswordException) {
            if (sourcePassword.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
            else PdfOpResult.InvalidPassword
        } catch (e: IOException) {
            outputPdf.delete()
            PdfOpResult.CorruptedPdf(e.localizedMessage ?: "PDF is corrupted and cannot be encrypted.")
        } catch (e: Exception) {
            Log.e(TAG, "protectPdf failed", e)
            outputPdf.delete()
            PdfOpResult.Error(e.localizedMessage ?: "Failed to password-protect PDF.")
        }
    }

    /**
     * 12. Streaming PDF to JPG / PNG Conversion with per-page progress and immediate bitmap recycling.
     */
    suspend fun exportPdfToImages(
        sourceFile: File,
        outputDir: File,
        baseName: String,
        format: ExportImageFormat = ExportImageFormat.JPG,
        renderWidth: Int = 1800,
        jpegQuality: Int = 92,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<List<File>> = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || !hasPdfHeader(sourceFile)) {
            return@withContext PdfOpResult.CorruptedPdf("Source file is missing or not a valid PDF.")
        }
        outputDir.mkdirs()
        val exported = mutableListOf<File>()
        try {
            PDDocument.load(sourceFile, password, tempMemory()).use { srcDoc ->
                val pageCount = srcDoc.numberOfPages
                if (pageCount <= 0) {
                    return@withContext PdfOpResult.CorruptedPdf("PDF contains zero pages.")
                }

                val useAndroidRenderer = !srcDoc.isEncrypted
                var pfd: ParcelFileDescriptor? = null
                var androidRenderer: AndroidPdfRenderer? = null
                try {
                    if (useAndroidRenderer) {
                        pfd = ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        androidRenderer = try { AndroidPdfRenderer(pfd) } catch (_: Throwable) { null }
                    }
                    val boxRenderer = if (androidRenderer == null) PdfBoxRenderer(srcDoc) else null
                    val safeName = baseName.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "PDF_Page" }

                    for (i in 0 until pageCount) {
                        onProgress(PdfProgress(i, pageCount, "Exporting page ${i + 1} of $pageCount…"))
                        val page = srcDoc.getPage(i)
                        val box = page.cropBox ?: page.mediaBox
                        val rot = ((page.rotation % 360) + 360) % 360
                        val pageW = if (rot == 90 || rot == 270) box.height else box.width
                        val bmp = renderSinglePageInternal(
                            pageIndex = i,
                            targetWidth = renderWidth,
                            androidRenderer = androidRenderer,
                            boxRenderer = boxRenderer,
                            srcPageWidthPt = pageW
                        ) ?: continue

                        try {
                            val outFile = File(outputDir, "${safeName}_page_${i + 1}.${format.extension}")
                            imageProcessor.saveBitmap(bmp, outFile, format, jpegQuality)
                            if (outFile.exists() && outFile.length() > 0L) {
                                exported.add(outFile)
                            }
                        } finally {
                            bmp.recycle()
                        }
                    }
                    onProgress(PdfProgress(pageCount, pageCount, "Completed ${exported.size} image(s)"))
                } finally {
                    runCatching { androidRenderer?.close() }
                    runCatching { pfd?.close() }
                }
            }
            if (exported.isEmpty()) {
                PdfOpResult.Error("No pages could be rendered from this PDF.")
            } else {
                PdfOpResult.Success(exported)
            }
        } catch (_: InvalidPasswordException) {
            if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
            else PdfOpResult.InvalidPassword
        } catch (e: IOException) {
            PdfOpResult.CorruptedPdf(e.localizedMessage ?: "PDF is corrupted and cannot be converted.")
        } catch (e: Exception) {
            Log.e(TAG, "exportPdfToImages failed", e)
            PdfOpResult.Error(e.localizedMessage ?: "PDF to image export failed.")
        }
    }

    /**
     * 13. Memory-safe single-page renderer for the PDF Reader and interactive annotation previews.
     * Supports standard PDFs (via fast Android PdfRenderer) and password-unlocked PDFs (via PDFBox).
     */
    suspend fun renderPageBitmap(
        sourceFile: File,
        pageIndex: Int,
        targetWidth: Int = 1280,
        password: String = ""
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (!sourceFile.exists()) return@withContext null
        // Fast path: Android native PdfRenderer for unencrypted PDFs
        if (password.isEmpty()) {
            try {
                ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    AndroidPdfRenderer(pfd).use { renderer ->
                        if (pageIndex in 0 until renderer.pageCount) {
                            renderer.openPage(pageIndex).use { page ->
                                val scale = targetWidth.toFloat() / max(1, page.width)
                                val w = targetWidth.coerceIn(120, 2200)
                                val h = (page.height * scale).roundToInt().coerceIn(120, 3200)
                                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                Canvas(bmp).drawColor(Color.WHITE)
                                page.render(bmp, null, null, AndroidPdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                return@withContext bmp
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // Fall back to PDFBox renderer (e.g. encrypted PDF or Robolectric JVM)
            }
        }
        try {
            PDDocument.load(sourceFile, password, tempMemory()).use { doc ->
                if (pageIndex !in 0 until doc.numberOfPages) return@withContext null
                val page = doc.getPage(pageIndex)
                val box = page.cropBox ?: page.mediaBox
                val rot = ((page.rotation % 360) + 360) % 360
                val widthPt = if (rot == 90 || rot == 270) box.height else box.width
                val dpi = ((targetWidth.toFloat() / max(72f, widthPt)) * 72f).coerceIn(48f, 220f)
                PdfBoxRenderer(doc).renderImageWithDPI(pageIndex, dpi, ImageType.RGB)
            }
        } catch (e: Exception) {
            Log.e(TAG, "renderPageBitmap failed for page $pageIndex", e)
            null
        }
    }

    /**
     * Generates lightweight thumbnails for page organizer / splitter grids without retaining bitmaps in RAM.
     */
    suspend fun generatePageThumbnails(
        sourceFile: File,
        cacheDir: File,
        password: String = "",
        thumbWidth: Int = 360,
        maxPagesToRender: Int = 80,
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<List<File>> = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || !hasPdfHeader(sourceFile)) {
            return@withContext PdfOpResult.CorruptedPdf("Invalid or missing PDF.")
        }
        cacheDir.mkdirs()
        val thumbs = mutableListOf<File>()
        try {
            PDDocument.load(sourceFile, password, tempMemory()).use { doc ->
                val count = min(doc.numberOfPages, maxPagesToRender)
                if (count <= 0) return@withContext PdfOpResult.CorruptedPdf("PDF has zero pages.")
                val useAndroid = !doc.isEncrypted
                var pfd: ParcelFileDescriptor? = null
                var androidRenderer: AndroidPdfRenderer? = null
                try {
                    if (useAndroid) {
                        pfd = ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        androidRenderer = try { AndroidPdfRenderer(pfd) } catch (_: Throwable) { null }
                    }
                    val boxRenderer = if (androidRenderer == null) PdfBoxRenderer(doc) else null
                    for (i in 0 until count) {
                        onProgress(PdfProgress(i, count, "Loading page ${i + 1} of $count…"))
                        val page = doc.getPage(i)
                        val box = page.cropBox ?: page.mediaBox
                        val rot = ((page.rotation % 360) + 360) % 360
                        val pageW = if (rot == 90 || rot == 270) box.height else box.width
                        val bmp = renderSinglePageInternal(i, thumbWidth, androidRenderer, boxRenderer, pageW)
                            ?: continue
                        try {
                            val thumbFile = File(cacheDir, "thumb_p${i + 1}.jpg")
                            imageProcessor.saveBitmap(bmp, thumbFile, ExportImageFormat.JPG, 78)
                            thumbs.add(thumbFile)
                        } finally {
                            bmp.recycle()
                        }
                    }
                } finally {
                    runCatching { androidRenderer?.close() }
                    runCatching { pfd?.close() }
                }
            }
            PdfOpResult.Success(thumbs)
        } catch (_: InvalidPasswordException) {
            if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
            else PdfOpResult.InvalidPassword
        } catch (e: IOException) {
            PdfOpResult.CorruptedPdf(e.localizedMessage ?: "PDF is corrupted.")
        } catch (e: Exception) {
            PdfOpResult.Error(e.localizedMessage ?: "Failed to load PDF pages.")
        }
    }

    private fun renderSinglePageInternal(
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
                    val w = targetWidth.coerceIn(120, 2400)
                    val h = (page.height * scale).roundToInt().coerceIn(120, 3400)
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
            val dpi = ((targetWidth.toFloat() / max(72f, srcPageWidthPt)) * 72f).coerceIn(48f, 220f)
            boxRenderer?.renderImageWithDPI(pageIndex, dpi, ImageType.RGB)
        } catch (_: Exception) {
            null
        }
    }

    private fun computeTargetPageDimensions(
        imgW: Int,
        imgH: Int,
        pageSize: PageSizeOption
    ): Pair<Float, Float> {
        return when (pageSize) {
            PageSizeOption.AUTO -> {
                val scale = min(1f, 842f / max(1, max(imgW, imgH)).toFloat())
                val w = (imgW * scale).coerceAtLeast(200f)
                val h = (imgH * scale).coerceAtLeast(200f)
                w to h
            }
            else -> {
                val landscape = imgW > imgH
                if (landscape) pageSize.heightPt.toFloat() to pageSize.widthPt.toFloat()
                else pageSize.widthPt.toFloat() to pageSize.heightPt.toFloat()
            }
        }
    }

    private fun saveDocumentAtomically(doc: PDDocument, targetFile: File) {
        targetFile.parentFile?.mkdirs()
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        try {
            doc.save(tmpFile)
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    private suspend fun verifyAndEnforceSizeLimit(
        outputPdf: File,
        maxSizeBytes: Long,
        onProgress: (PdfProgress) -> Unit
    ): PdfOpResult<File> {
        val basic = verifyWrittenPdf(outputPdf)
        if (basic !is PdfOpResult.Success) return basic
        return when (val check = sizeEnforcer.enforceLimitOnPdf(outputPdf, maxSizeBytes, onProgress = onProgress)) {
            is PdfSizeEnforcementResult.WithinLimit -> PdfOpResult.Success(check.file)
            is PdfSizeEnforcementResult.ExceedsLimit -> PdfOpResult.SizeLimitExceeded(
                file = check.file,
                actualBytes = check.actualBytes,
                limitBytes = check.limitBytes,
                pageCount = check.pageCount,
                warningMessage = check.warningMessage
            )
            is PdfSizeEnforcementResult.Failed -> PdfOpResult.Error(check.message)
        }
    }

    private fun verifyWrittenPdf(outputPdf: File): PdfOpResult<File> {
        if (!outputPdf.exists() || outputPdf.length() < 32L || !hasPdfHeader(outputPdf)) {
            outputPdf.delete()
            return PdfOpResult.Error("Generated PDF verification failed.")
        }
        return PdfOpResult.Success(outputPdf)
    }

    private fun hasPdfHeader(file: File): Boolean {
        return try {
            file.inputStream().use { stream ->
                val buf = ByteArray(1024)
                val read = stream.read(buf)
                if (read < 5) return false
                String(buf, 0, read, Charsets.ISO_8859_1).contains("%PDF-")
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun sanitizeWinAnsi(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val code = ch.code
            if (code in 32..126 || code in 160..255) {
                sb.append(ch)
            } else {
                sb.append(' ')
            }
        }
        return sb.toString()
    }

    companion object {
        private const val TAG = "PdfManagementEngine"

        @Volatile
        private var initialized = false

        fun ensurePdfBoxInitialized(context: Context) {
            if (!initialized) {
                synchronized(this) {
                    if (!initialized) {
                        PDFBoxResourceLoader.init(context.applicationContext)
                        initialized = true
                    }
                }
            }
        }
    }
}
