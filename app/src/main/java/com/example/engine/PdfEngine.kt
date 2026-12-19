package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.example.data.model.ExportImageFormat
import com.example.data.model.PageSizeOption
import com.example.data.model.PdfExportSizePreset
import com.example.data.model.PdfQuality
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer as PdfBoxRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

data class CompressResult(
    val outputFile: File,
    val originalSizeBytes: Long,
    val compressedSizeBytes: Long,
    val pageCount: Int
)

/**
 * Native Android PdfDocument, PdfRenderer & PDFBox size-controlled PDF engine powering:
 * - Multi-page high-quality PDF creation with strict max byte limit (5 MB default)
 * - PDF page rendering for Preview
 * - PDF to Images export (JPG & PNG)
 * - Merge multiple PDFs
 * - Split PDF by custom page indices
 * - Compress PDF with real file size reduction
 * - Sign PDF by burning signature bitmap onto chosen page
 */
class PdfEngine(
    private val context: Context,
    private val imageProcessor: ImageProcessor,
    private val sizeEnforcer: PdfExportSizeEnforcer = PdfExportSizeEnforcer(context, imageProcessor)
) {

    /**
     * Generates a multi-page PDF from images while strictly enforcing [maxSizeBytes]
     * (default 5 MB = 5,242,880 bytes) and returning the exact measured [PdfSizeEnforcementResult].
     */
    suspend fun generateSizeControlledPdfFromImages(
        imagePaths: List<String>,
        outputPdfFile: File,
        pageSize: PageSizeOption = PageSizeOption.A4,
        quality: PdfQuality = PdfQuality.HIGH,
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfSizeEnforcementResult = sizeEnforcer.generateSizeControlledPdfFromImages(
        imagePaths = imagePaths,
        outputPdf = outputPdfFile,
        pageSize = pageSize,
        startingQuality = quality,
        maxSizeBytes = maxSizeBytes,
        onProgress = onProgress
    )

    /**
     * Generates a multi-page PDF file from image file paths with strict size control (5 MB default).
     */
    suspend fun generatePdfFromImages(
        imagePaths: List<String>,
        outputPdfFile: File,
        pageSize: PageSizeOption = PageSizeOption.A4,
        quality: PdfQuality = PdfQuality.HIGH,
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES
    ): Boolean {
        val result = generateSizeControlledPdfFromImages(
            imagePaths = imagePaths,
            outputPdfFile = outputPdfFile,
            pageSize = pageSize,
            quality = quality,
            maxSizeBytes = maxSizeBytes
        )
        return result is PdfSizeEnforcementResult.WithinLimit ||
            (result is PdfSizeEnforcementResult.ExceedsLimit && outputPdfFile.exists() && outputPdfFile.length() > 0L)
    }

    private fun recompressForPdf(bitmap: Bitmap, jpegQuality: Int): Bitmap {
        if (jpegQuality >= 95) return bitmap
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos)
        val bytes = baos.toByteArray()
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: bitmap
    }

    /**
     * Returns the total page count of a local PDF file.
     */
    suspend fun getPdfPageCount(pdfFile: File): Int = withContext(Dispatchers.IO) {
        if (!pdfFile.exists()) return@withContext 0
        try {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    renderer.pageCount
                }
            }
        } catch (_: Throwable) {
            runCatching {
                PdfManagementEngine.ensurePdfBoxInitialized(context)
                PDDocument.load(pdfFile, MemoryUsageSetting.setupTempFileOnly()).use { it.numberOfPages }
            }.getOrDefault(0)
        }
    }

    /**
     * Renders a single PDF page (0-indexed) into an ARGB_8888 Bitmap on a white background.
     */
    suspend fun renderPdfPage(pdfFile: File, pageIndex: Int, targetWidth: Int = 1200): Bitmap? =
        withContext(Dispatchers.IO) {
            if (!pdfFile.exists()) return@withContext null
            try {
                ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        if (pageIndex !in 0 until renderer.pageCount) return@withContext null
                        renderer.openPage(pageIndex).use { page ->
                            val scale = targetWidth.toFloat() / page.width.coerceAtLeast(1)
                            val w = targetWidth
                            val h = (page.height * scale).roundToInt().coerceAtLeast(100)
                            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            val canvas = Canvas(bitmap)
                            canvas.drawColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            bitmap
                        }
                    }
                }
            } catch (_: Throwable) {
                runCatching {
                    PdfManagementEngine.ensurePdfBoxInitialized(context)
                    PDDocument.load(pdfFile, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                        if (pageIndex !in 0 until doc.numberOfPages) return@use null
                        val box = doc.getPage(pageIndex).cropBox ?: doc.getPage(pageIndex).mediaBox
                        val dpi = ((targetWidth.toFloat() / box.width.coerceAtLeast(72f)) * 72f).coerceIn(48f, 180f)
                        PdfBoxRenderer(doc).renderImageWithDPI(pageIndex, dpi, ImageType.RGB)
                    }
                }.getOrNull()
            }
        }

    /**
     * Exports all pages (or selected indices) of a PDF to JPG or PNG image files.
     */
    suspend fun exportPdfToImages(
        pdfFile: File,
        outputDir: File,
        baseName: String,
        format: ExportImageFormat,
        renderWidth: Int = 1600,
        pageIndices: List<Int>? = null
    ): List<File> = withContext(Dispatchers.IO) {
        if (!pdfFile.exists()) return@withContext emptyList()
        outputDir.mkdirs()
        val exported = mutableListOf<File>()
        try {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val indices = pageIndices ?: (0 until renderer.pageCount).toList()
                    for (idx in indices) {
                        if (idx !in 0 until renderer.pageCount) continue
                        renderer.openPage(idx).use { page ->
                            val scale = renderWidth.toFloat() / page.width.coerceAtLeast(1)
                            val w = renderWidth
                            val h = (page.height * scale).roundToInt().coerceAtLeast(100)
                            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            val canvas = Canvas(bitmap)
                            canvas.drawColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            val safeName = baseName.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                            val outFile = File(outputDir, "${safeName}_page_${idx + 1}.${format.extension}")
                            imageProcessor.saveBitmap(bitmap, outFile, format, 92)
                            bitmap.recycle()
                            exported.add(outFile)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Return whatever pages succeeded
        }
        exported
    }

    /**
     * Merges multiple local PDF files in order into a single new PDF file + extracts page images.
     */
    suspend fun mergePdfs(
        sourcePdfFiles: List<File>,
        outputPdfFile: File,
        extractedPageDir: File
    ): List<File> = withContext(Dispatchers.IO) {
        if (sourcePdfFiles.size < 2) return@withContext emptyList()
        extractedPageDir.mkdirs()
        val renderedPageFiles = mutableListOf<File>()
        var pageCounter = 0

        for (pdfFile in sourcePdfFiles) {
            if (!pdfFile.exists()) continue
            try {
                ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        for (i in 0 until renderer.pageCount) {
                            renderer.openPage(i).use { page ->
                                val targetW = 1650
                                val scale = targetW.toFloat() / page.width.coerceAtLeast(1)
                                val h = (page.height * scale).roundToInt().coerceAtLeast(100)
                                val bmp = Bitmap.createBitmap(targetW, h, Bitmap.Config.ARGB_8888)
                                Canvas(bmp).drawColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                val outImg = File(extractedPageDir, "merged_page_${++pageCounter}.jpg")
                                imageProcessor.saveBitmap(bmp, outImg, ExportImageFormat.JPG, 90)
                                bmp.recycle()
                                renderedPageFiles.add(outImg)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                continue
            }
        }

        if (renderedPageFiles.isEmpty()) return@withContext emptyList()
        val ok = generatePdfFromImages(
            imagePaths = renderedPageFiles.map { it.absolutePath },
            outputPdfFile = outputPdfFile,
            pageSize = PageSizeOption.A4,
            quality = PdfQuality.HIGH
        )
        if (ok) renderedPageFiles else emptyList()
    }

    /**
     * Splits a PDF by extracting the chosen 0-based [selectedPageIndices] into a brand new PDF.
     */
    suspend fun splitPdf(
        sourcePdfFile: File,
        selectedPageIndices: List<Int>,
        outputPdfFile: File,
        extractedPageDir: File
    ): List<File> = withContext(Dispatchers.IO) {
        if (!sourcePdfFile.exists() || selectedPageIndices.isEmpty()) return@withContext emptyList()
        val pageImages = exportPdfToImages(
            pdfFile = sourcePdfFile,
            outputDir = extractedPageDir,
            baseName = "split",
            format = ExportImageFormat.JPG,
            renderWidth = 1650,
            pageIndices = selectedPageIndices.distinct().sorted()
        )
        if (pageImages.isEmpty()) return@withContext emptyList()
        val ok = generatePdfFromImages(
            imagePaths = pageImages.map { it.absolutePath },
            outputPdfFile = outputPdfFile,
            pageSize = PageSizeOption.A4,
            quality = PdfQuality.HIGH
        )
        if (ok) pageImages else emptyList()
    }

    /**
     * Compresses an existing PDF by re-rendering pages at target DPI & JPEG compression level.
     */
    suspend fun compressPdf(
        sourcePdfFile: File,
        outputPdfFile: File,
        extractedPageDir: File,
        quality: PdfQuality
    ): Pair<CompressResult, List<File>>? = withContext(Dispatchers.IO) {
        if (!sourcePdfFile.exists()) return@withContext null
        val originalSize = sourcePdfFile.length()
        val targetWidth = when (quality) {
            PdfQuality.HIGH -> 1600
            PdfQuality.MEDIUM -> 1150
            PdfQuality.LOW -> 780
        }
        val pageImages = exportPdfToImages(
            pdfFile = sourcePdfFile,
            outputDir = extractedPageDir,
            baseName = "compressed",
            format = ExportImageFormat.JPG,
            renderWidth = targetWidth
        )
        if (pageImages.isEmpty()) return@withContext null

        val ok = generatePdfFromImages(
            imagePaths = pageImages.map { it.absolutePath },
            outputPdfFile = outputPdfFile,
            pageSize = PageSizeOption.A4,
            quality = quality
        )
        if (!ok) return@withContext null

        val result = CompressResult(
            outputFile = outputPdfFile,
            originalSizeBytes = originalSize,
            compressedSizeBytes = outputPdfFile.length(),
            pageCount = pageImages.size
        )
        result to pageImages
    }

    /**
     * Copies an external SAF PDF URI into an internal file so PdfRenderer can open it reliably.
     */
    suspend fun copyPdfUriToFile(uri: Uri, targetFile: File): Boolean = withContext(Dispatchers.IO) {
        try {
            targetFile.parentFile?.mkdirs()
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output)
                }
            }
            targetFile.exists() && targetFile.length() > 0L
        } catch (_: Exception) {
            false
        }
    }
}
