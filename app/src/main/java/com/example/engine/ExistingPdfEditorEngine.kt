package com.example.engine

import android.content.Context
import android.util.Log
import com.example.data.model.CropQuad
import com.example.data.model.PageSizeOption
import com.example.data.model.PdfExportSizePreset
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * Represents one editable page inside the Existing PDF Editor.
 * - [FromPdf] preserves original vector text and graphics losslessly unless cropped.
 * - [FromImage] represents a newly added camera scan or gallery image.
 */
sealed class EditablePdfPage {
    abstract val id: String
    abstract val previewPath: String
    abstract val rotationDeltaDegrees: Int
    abstract val cropQuad: CropQuad
    abstract val sourceLabel: String

    data class FromPdf(
        override val id: String = UUID.randomUUID().toString(),
        val sourcePdfPath: String,
        val sourcePageIndex: Int,
        val password: String = "",
        override val previewPath: String,
        override val rotationDeltaDegrees: Int = 0,
        override val cropQuad: CropQuad = CropQuad.FULL,
        override val sourceLabel: String = "Original PDF"
    ) : EditablePdfPage()

    data class FromImage(
        override val id: String = UUID.randomUUID().toString(),
        val imagePath: String,
        override val previewPath: String = imagePath,
        override val rotationDeltaDegrees: Int = 0,
        override val cropQuad: CropQuad = CropQuad.FULL,
        override val sourceLabel: String = "Added Image"
    ) : EditablePdfPage()

    fun withRotationDelta(deltaDegrees: Int): EditablePdfPage {
        val next = ((rotationDeltaDegrees + deltaDegrees) % 360 + 360) % 360
        return when (this) {
            is FromPdf -> copy(rotationDeltaDegrees = next)
            is FromImage -> copy(rotationDeltaDegrees = next)
        }
    }

    fun duplicateWithNewId(): EditablePdfPage = when (this) {
        is FromPdf -> copy(id = UUID.randomUUID().toString())
        is FromImage -> copy(id = UUID.randomUUID().toString())
    }
}

/**
 * Core engine for reopening and safely editing any existing PDF document:
 * - Add camera scans, gallery images, or pages from another PDF at any insert position.
 * - Reorder, rotate, crop, delete, duplicate, and replace any page.
 * - Preserves untouched original PDF pages losslessly (vectors & text intact).
 * - Atomic save: validates generated PDF & enforces strict max byte limit before replacing target.
 */
class ExistingPdfEditorEngine(
    private val context: Context,
    private val imageProcessor: ImageProcessor,
    private val pdfManagementEngine: PdfManagementEngine,
    private val sizeEnforcer: PdfExportSizeEnforcer
) {
    private fun tempMemory(): MemoryUsageSetting = MemoryUsageSetting.setupTempFileOnly()

    /**
     * Opens an existing PDF and generates preview thumbnails for every page so the user can
     * inspect, reorder, crop, rotate, duplicate, replace, or insert around existing pages.
     */
    suspend fun loadPagesFromPdf(
        sourcePdf: File,
        password: String = "",
        cacheDir: File,
        sourceLabel: String = sourcePdf.nameWithoutExtension,
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<List<EditablePdfPage.FromPdf>> = withContext(Dispatchers.IO) {
        PdfManagementEngine.ensurePdfBoxInitialized(context)
        val thumbDir = File(cacheDir, "edit_pdf_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(5)}")
        when (
            val thumbs = pdfManagementEngine.generatePageThumbnails(
                sourceFile = sourcePdf,
                cacheDir = thumbDir,
                password = password,
                thumbWidth = 540,
                maxPagesToRender = 200,
                onProgress = onProgress
            )
        ) {
            is PdfOpResult.Success -> {
                val pages = thumbs.data.mapIndexed { idx, file ->
                    EditablePdfPage.FromPdf(
                        sourcePdfPath = sourcePdf.absolutePath,
                        sourcePageIndex = idx,
                        password = password,
                        previewPath = file.absolutePath,
                        sourceLabel = sourceLabel
                    )
                }
                PdfOpResult.Success(pages)
            }
            is PdfOpResult.PasswordRequired -> thumbs
            PdfOpResult.InvalidPassword -> PdfOpResult.InvalidPassword
            is PdfOpResult.CorruptedPdf -> thumbs
            is PdfOpResult.SizeLimitExceeded -> thumbs
            is PdfOpResult.Error -> thumbs
        }
    }

    /**
     * Renders a high-resolution image of an [EditablePdfPage] for full-screen preview or cropping.
     */
    suspend fun renderHighResPageForEditing(
        page: EditablePdfPage,
        workDir: File
    ): File? = withContext(Dispatchers.IO) {
        workDir.mkdirs()
        when (page) {
            is EditablePdfPage.FromImage -> File(page.imagePath).takeIf { it.exists() }
            is EditablePdfPage.FromPdf -> {
                val bmp = pdfManagementEngine.renderPageBitmap(
                    sourceFile = File(page.sourcePdfPath),
                    pageIndex = page.sourcePageIndex,
                    targetWidth = 1800,
                    password = page.password
                ) ?: return@withContext null
                val out = File(workDir, "page_hires_${page.id}.jpg")
                try {
                    imageProcessor.saveBitmap(bmp, out, com.example.data.model.ExportImageFormat.JPG, 92)
                } finally {
                    bmp.recycle()
                }
                out.takeIf { it.exists() && it.length() > 0L }
            }
        }
    }

    /**
     * Commits all [pages] into [outputPdf] atomically while strictly enforcing [maxSizeBytes].
     *
     * Safety guarantee:
     * - Builds into a staging temp file first (never mutates [outputPdf] directly, even when
     *   [outputPdf] is also one of the source PDFs being saved in-place via SAVE!).
     * - Verifies page count == `pages.size` and enforces [maxSizeBytes].
     * - Only replaces [outputPdf] once the staged file is completely valid.
     */
    suspend fun commitEditedPdf(
        pages: List<EditablePdfPage>,
        outputPdf: File,
        pageSizeForNewImages: PageSizeOption = PageSizeOption.A4,
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<File> = withContext(Dispatchers.IO) {
        PdfManagementEngine.ensurePdfBoxInitialized(context)
        if (pages.isEmpty()) {
            return@withContext PdfOpResult.Error("Cannot save an empty PDF. Keep at least 1 page.")
        }

        val workDir = File(context.cacheDir, "pdf_commit_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(5)}")
        workDir.mkdirs()
        val stagedPdf = File(workDir, "staged_output.pdf")
        val openedSourceDocs = linkedMapOf<String, PDDocument>()

        try {
            // 1. Open every referenced source PDF cleanly (copying if it overlaps outputPdf for safe in-place SAVE)
            val referencedPdfPaths = pages.filterIsInstance<EditablePdfPage.FromPdf>()
                .map { it.sourcePdfPath to it.password }
                .distinctBy { it.first }

            for ((srcPath, pwd) in referencedPdfPaths) {
                currentCoroutineContext().ensureActive()
                val srcFile = File(srcPath)
                if (!srcFile.exists()) {
                    return@withContext PdfOpResult.Error("Source PDF is missing: ${srcFile.name}")
                }
                // Snapshot into workDir when saving over the same file so PDFBox streams stay valid
                val loadFile = if (srcFile.canonicalPath == outputPdf.canonicalPath) {
                    File(workDir, "snapshot_${UUID.randomUUID().toString().take(6)}.pdf").also {
                        srcFile.copyTo(it, overwrite = true)
                    }
                } else {
                    srcFile
                }
                val doc = PDDocument.load(loadFile, pwd, tempMemory())
                if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                openedSourceDocs[srcPath] = doc
            }

            // 2. Assemble output document in exact page order
            PDDocument(tempMemory()).use { outDoc ->
                val total = pages.size
                pages.forEachIndexed { idx, item ->
                    currentCoroutineContext().ensureActive()
                    onProgress(PdfProgress(idx, total, "Building page ${idx + 1} of $total…"))

                    when (item) {
                        is EditablePdfPage.FromPdf -> {
                            val srcDoc = openedSourceDocs[item.sourcePdfPath]
                                ?: return@withContext PdfOpResult.Error("Failed to read source PDF.")
                            if (item.sourcePageIndex !in 0 until srcDoc.numberOfPages) {
                                return@withContext PdfOpResult.Error("Page index ${item.sourcePageIndex + 1} out of range.")
                            }
                            if (item.cropQuad.isFullFrame()) {
                                // Lossless vector & text import!
                                val srcPage = srcDoc.getPage(item.sourcePageIndex)
                                val imported = outDoc.importPage(srcPage)
                                val combinedRot = (((srcPage.rotation + item.rotationDeltaDegrees) % 360) + 360) % 360
                                imported.rotation = combinedRot
                            } else {
                                // User explicitly cropped this PDF page -> render high-res & apply genuine perspective crop
                                val rendered = renderHighResPageForEditing(item, workDir)
                                    ?: return@withContext PdfOpResult.Error("Could not render page ${idx + 1} for crop.")
                                val croppedFile = File(workDir, "cropped_pdf_pg_$idx.jpg")
                                val cropOk = imageProcessor.applyPerspectiveCropAndRotate(
                                    sourcePath = rendered.absolutePath,
                                    outputPath = croppedFile.absolutePath,
                                    quad = item.cropQuad,
                                    rotationDegrees = item.rotationDeltaDegrees,
                                    maxDimension = 2400
                                )
                                if (!cropOk || !croppedFile.exists()) {
                                    return@withContext PdfOpResult.Error("Failed to apply crop on page ${idx + 1}.")
                                }
                                appendImageAsPdfPage(outDoc, croppedFile, pageSizeForNewImages)
                            }
                        }

                        is EditablePdfPage.FromImage -> {
                            val srcImg = File(item.imagePath)
                            if (!srcImg.exists()) {
                                return@withContext PdfOpResult.Error("Added image missing for page ${idx + 1}.")
                            }
                            val readyImg = if (!item.cropQuad.isFullFrame() || item.rotationDeltaDegrees != 0) {
                                val processed = File(workDir, "proc_img_pg_$idx.jpg")
                                val ok = imageProcessor.applyPerspectiveCropAndRotate(
                                    sourcePath = srcImg.absolutePath,
                                    outputPath = processed.absolutePath,
                                    quad = item.cropQuad,
                                    rotationDegrees = item.rotationDeltaDegrees,
                                    maxDimension = 2400
                                )
                                if (ok && processed.exists()) processed else srcImg
                            } else {
                                srcImg
                            }
                            appendImageAsPdfPage(outDoc, readyImg, pageSizeForNewImages)
                        }
                    }
                }

                if (outDoc.numberOfPages != pages.size) {
                    return@withContext PdfOpResult.Error(
                        "Safety check failed: expected ${pages.size} page(s), built ${outDoc.numberOfPages}."
                    )
                }
                onProgress(PdfProgress(total, total, "Saving PDF…"))
                outDoc.save(stagedPdf)
            }

            // Close all opened sources before replacing target on disk
            openedSourceDocs.values.forEach { runCatching { it.close() } }
            openedSourceDocs.clear()

            if (!stagedPdf.exists() || stagedPdf.length() < 32L) {
                return@withContext PdfOpResult.Error("Failed to write updated PDF.")
            }

            // 3. Strictly enforce maxSizeBytes (default 5 MB) on staged file BEFORE touching outputPdf!
            val sizeOutcome = sizeEnforcer.enforceLimitOnPdf(
                pdfFile = stagedPdf,
                maxSizeBytes = maxSizeBytes,
                onProgress = onProgress
            )

            when (sizeOutcome) {
                is PdfSizeEnforcementResult.WithinLimit -> {
                    copyAtomically(stagedPdf, outputPdf)
                    PdfOpResult.Success(outputPdf)
                }
                is PdfSizeEnforcementResult.ExceedsLimit -> {
                    // Preserve staged file in a persistent cache location so user can choose
                    // "Compress Further", "Split PDF", or "Keep As-Is" without losing edits!
                    val pendingDir = File(context.cacheDir, "pending_oversized").apply { mkdirs() }
                    val pendingFile = File(pendingDir, "oversized_${System.currentTimeMillis()}.pdf")
                    copyAtomically(stagedPdf, pendingFile)
                    PdfOpResult.SizeLimitExceeded(
                        file = pendingFile,
                        actualBytes = pendingFile.length(),
                        limitBytes = sizeOutcome.limitBytes,
                        pageCount = sizeOutcome.pageCount,
                        warningMessage = sizeOutcome.warningMessage
                    )
                }
                is PdfSizeEnforcementResult.Failed -> PdfOpResult.Error(sizeOutcome.message)
            }
        } catch (e: Exception) {
            Log.e(TAG, "commitEditedPdf failed", e)
            PdfOpResult.Error(e.localizedMessage ?: "Failed to save edited PDF.")
        } finally {
            openedSourceDocs.values.forEach { runCatching { it.close() } }
            workDir.deleteRecursively()
        }
    }

    private fun appendImageAsPdfPage(
        outDoc: PDDocument,
        imageFile: File,
        pageSize: PageSizeOption
    ) {
        val bmp = imageProcessor.decodeSampledBitmapFromFile(imageFile.absolutePath, 2200)
            ?: throw IllegalStateException("Could not decode image: ${imageFile.name}")
        try {
            val (pageW, pageH) = when (pageSize) {
                PageSizeOption.AUTO -> {
                    val s = min(1f, 842f / max(1, max(bmp.width, bmp.height)).toFloat())
                    (bmp.width * s).coerceAtLeast(200f) to (bmp.height * s).coerceAtLeast(200f)
                }
                else -> {
                    val landscape = bmp.width > bmp.height
                    if (landscape) pageSize.heightPt.toFloat() to pageSize.widthPt.toFloat()
                    else pageSize.widthPt.toFloat() to pageSize.heightPt.toFloat()
                }
            }
            val page = PDPage(PDRectangle(pageW, pageH))
            outDoc.addPage(page)
            val pdImage = JPEGFactory.createFromImage(outDoc, bmp, 0.85f)
            val margin = if (pageSize == PageSizeOption.AUTO) 0f else 16f
            val availW = pageW - margin * 2f
            val availH = pageH - margin * 2f
            val scale = min(availW / max(1, bmp.width).toFloat(), availH / max(1, bmp.height).toFloat())
            val drawW = bmp.width * scale
            val drawH = bmp.height * scale
            val drawX = (pageW - drawW) / 2f
            val drawY = (pageH - drawH) / 2f
            PDPageContentStream(outDoc, page).use { cs ->
                cs.setNonStrokingColor(1f, 1f, 1f)
                cs.addRect(0f, 0f, pageW, pageH)
                cs.fill()
                cs.drawImage(pdImage, drawX, drawY, drawW, drawH)
            }
        } finally {
            bmp.recycle()
        }
    }

    private fun copyAtomically(source: File, target: File) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.atomic.tmp")
        try {
            source.copyTo(tmp, overwrite = true)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    companion object {
        private const val TAG = "ExistingPdfEditorEngine"
    }
}
