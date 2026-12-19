package com.example.engine

import android.content.Context
import android.util.Log
import com.example.data.model.PdfExportSizePreset
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.max

data class PdfSplitOutputFile(
    val file: File,
    val displayTitle: String,
    val pageCount: Int,
    val actualBytes: Long,
    val withinSizeLimit: Boolean,
    val warningMessage: String? = null
)

data class PdfSplitBatchResult(
    val outputs: List<PdfSplitOutputFile>,
    val totalSourcePages: Int
) {
    val hasOversizedFiles: Boolean
        get() = outputs.any { !it.withinSizeLimit }
}

/**
 * Lossless, vector/text-preserving PDF Splitter & One-by-One Page Extractor.
 *
 * Capabilities:
 * - Extract Every Page Separately: `Document_Page_01.pdf` .. `Document_Page_NN.pdf` (1 original page each).
 * - Extract Selected Pages: either as individual single-page PDFs OR as one combined PDF.
 * - Split Every N Pages: presets for every 1, 2, 5, or 10 pages (or any custom chunk size).
 * - Custom Page Ranges: e.g., `1-3, 5, 7-10` as separate PDFs or one combined PDF.
 *
 * Strictly enforces [maxSizeBytes] (default 5 MB = 5,242,880 bytes) on EVERY individual output PDF,
 * measuring actual file bytes on disk and preserving vector/text content wherever possible.
 */
class PdfSplitEngine(
    private val context: Context,
    private val sizeEnforcer: PdfExportSizeEnforcer
) {
    private fun tempMemory(): MemoryUsageSetting = MemoryUsageSetting.setupTempFileOnly()

    /**
     * Extracts every page of [sourceFile] into its own single-page PDF file named
     * `${baseName}_Page_01.pdf` through `${baseName}_Page_NN.pdf`.
     */
    suspend fun extractEveryPageSeparately(
        sourceFile: File,
        baseName: String,
        outputDir: File,
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<PdfSplitBatchResult> = withContext(Dispatchers.IO) {
        PdfManagementEngine.ensurePdfBoxInitialized(context)
        if (!sourceFile.exists() || sourceFile.length() < 16L) {
            return@withContext PdfOpResult.CorruptedPdf("Source PDF file is missing or empty.")
        }
        outputDir.mkdirs()
        val safeBase = sanitizeBaseName(baseName)
        try {
            PDDocument.load(sourceFile, password, tempMemory()).use { srcDoc ->
                if (srcDoc.isEncrypted) srcDoc.isAllSecurityToBeRemoved = true
                val totalPages = srcDoc.numberOfPages
                if (totalPages <= 0) {
                    return@withContext PdfOpResult.CorruptedPdf("Source PDF contains no readable pages.")
                }

                val padWidth = max(2, totalPages.toString().length)
                val outputs = mutableListOf<PdfSplitOutputFile>()

                for (i in 0 until totalPages) {
                    currentCoroutineContext().ensureActive()
                    val pageNum = i + 1
                    val padded = pageNum.toString().padStart(padWidth, '0')
                    val title = "${safeBase}_Page_$padded"
                    val outFile = File(outputDir, "$title.pdf")

                    onProgress(
                        PdfProgress(
                            current = i,
                            total = totalPages,
                            label = "Extracting page $pageNum of $totalPages…"
                        )
                    )

                    val entry = exportPageGroup(
                        srcDoc = srcDoc,
                        pageIndices = listOf(i),
                        outputFile = outFile,
                        displayTitle = title,
                        maxSizeBytes = maxSizeBytes
                    ) ?: return@withContext PdfOpResult.Error("Failed to extract page $pageNum.")

                    outputs.add(entry)
                }

                onProgress(PdfProgress(totalPages, totalPages, "Extracted $totalPages page(s)"))
                PdfOpResult.Success(PdfSplitBatchResult(outputs = outputs, totalSourcePages = totalPages))
            }
        } catch (_: InvalidPasswordException) {
            if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
            else PdfOpResult.InvalidPassword
        } catch (e: IOException) {
            PdfOpResult.CorruptedPdf(e.localizedMessage ?: "PDF is corrupted or unreadable.")
        } catch (e: Exception) {
            Log.e(TAG, "extractEveryPageSeparately failed", e)
            PdfOpResult.Error(e.localizedMessage ?: "Failed to extract pages.")
        }
    }

    /**
     * Extracts user-selected 0-based [selectedPageIndices] either as individual single-page files
     * (`Document_Page_02.pdf`, `Document_Page_05.pdf`) or as one combined PDF.
     */
    suspend fun extractSelectedPages(
        sourceFile: File,
        selectedPageIndices: List<Int>,
        asIndividualFiles: Boolean,
        baseName: String,
        outputDir: File,
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<PdfSplitBatchResult> = withContext(Dispatchers.IO) {
        PdfManagementEngine.ensurePdfBoxInitialized(context)
        val sortedUnique = selectedPageIndices.distinct().sorted()
        if (sortedUnique.isEmpty()) {
            return@withContext PdfOpResult.Error("Select at least one page to extract.")
        }
        if (!sourceFile.exists() || sourceFile.length() < 16L) {
            return@withContext PdfOpResult.CorruptedPdf("Source PDF file is missing or empty.")
        }
        outputDir.mkdirs()
        val safeBase = sanitizeBaseName(baseName)

        try {
            PDDocument.load(sourceFile, password, tempMemory()).use { srcDoc ->
                if (srcDoc.isEncrypted) srcDoc.isAllSecurityToBeRemoved = true
                val totalPages = srcDoc.numberOfPages
                val validIndices = sortedUnique.filter { it in 0 until totalPages }
                if (validIndices.isEmpty()) {
                    return@withContext PdfOpResult.Error("No valid pages selected.")
                }

                val padWidth = max(2, totalPages.toString().length)
                val outputs = mutableListOf<PdfSplitOutputFile>()

                if (asIndividualFiles) {
                    validIndices.forEachIndexed { idx, pageIdx ->
                        currentCoroutineContext().ensureActive()
                        val pageNum = pageIdx + 1
                        val padded = pageNum.toString().padStart(padWidth, '0')
                        val title = "${safeBase}_Page_$padded"
                        val outFile = File(outputDir, "$title.pdf")
                        onProgress(
                            PdfProgress(idx, validIndices.size, "Extracting page $pageNum (${idx + 1}/${validIndices.size})…")
                        )
                        val entry = exportPageGroup(srcDoc, listOf(pageIdx), outFile, title, maxSizeBytes)
                            ?: return@withContext PdfOpResult.Error("Failed to extract page $pageNum.")
                        outputs.add(entry)
                    }
                } else {
                    onProgress(PdfProgress(0, 1, "Extracting ${validIndices.size} selected page(s)…"))
                    val outFile = File(outputDir, "$safeBase.pdf")
                    val entry = exportPageGroup(srcDoc, validIndices, outFile, safeBase, maxSizeBytes)
                        ?: return@withContext PdfOpResult.Error("Failed to create combined PDF.")
                    outputs.add(entry)
                }

                onProgress(PdfProgress(validIndices.size, validIndices.size, "Extraction complete"))
                PdfOpResult.Success(PdfSplitBatchResult(outputs = outputs, totalSourcePages = totalPages))
            }
        } catch (_: InvalidPasswordException) {
            if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
            else PdfOpResult.InvalidPassword
        } catch (e: IOException) {
            PdfOpResult.CorruptedPdf(e.localizedMessage ?: "PDF is corrupted or unreadable.")
        } catch (e: Exception) {
            Log.e(TAG, "extractSelectedPages failed", e)
            PdfOpResult.Error(e.localizedMessage ?: "Failed to extract selected pages.")
        }
    }

    /**
     * Splits a PDF every [pagesPerChunk] pages (supports presets 1, 2, 5, 10 or any custom >= 1).
     */
    suspend fun splitEveryNPages(
        sourceFile: File,
        pagesPerChunk: Int,
        baseName: String,
        outputDir: File,
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<PdfSplitBatchResult> {
        if (pagesPerChunk <= 0) {
            return PdfOpResult.Error("Pages per split must be at least 1.")
        }
        if (pagesPerChunk == 1) {
            return extractEveryPageSeparately(sourceFile, baseName, outputDir, maxSizeBytes, password, onProgress)
        }
        return withContext(Dispatchers.IO) {
            PdfManagementEngine.ensurePdfBoxInitialized(context)
            if (!sourceFile.exists() || sourceFile.length() < 16L) {
                return@withContext PdfOpResult.CorruptedPdf("Source PDF file is missing or empty.")
            }
            outputDir.mkdirs()
            val safeBase = sanitizeBaseName(baseName)
            try {
                PDDocument.load(sourceFile, password, tempMemory()).use { srcDoc ->
                    if (srcDoc.isEncrypted) srcDoc.isAllSecurityToBeRemoved = true
                    val totalPages = srcDoc.numberOfPages
                    if (totalPages <= 0) {
                        return@withContext PdfOpResult.CorruptedPdf("Source PDF contains no pages.")
                    }
                    val padWidth = max(2, totalPages.toString().length)
                    val chunks = (0 until totalPages).toList().chunked(pagesPerChunk)
                    val outputs = mutableListOf<PdfSplitOutputFile>()

                    chunks.forEachIndexed { chunkIdx, indices ->
                        currentCoroutineContext().ensureActive()
                        val startStr = (indices.first() + 1).toString().padStart(padWidth, '0')
                        val endStr = (indices.last() + 1).toString().padStart(padWidth, '0')
                        val title = if (indices.size == 1) {
                            "${safeBase}_Page_$startStr"
                        } else {
                            "${safeBase}_Pages_${startStr}_to_$endStr"
                        }
                        val outFile = File(outputDir, "$title.pdf")
                        onProgress(
                            PdfProgress(chunkIdx, chunks.size, "Creating part ${chunkIdx + 1} of ${chunks.size}…")
                        )
                        val entry = exportPageGroup(srcDoc, indices, outFile, title, maxSizeBytes)
                            ?: return@withContext PdfOpResult.Error("Failed to create split part ${chunkIdx + 1}.")
                        outputs.add(entry)
                    }

                    onProgress(PdfProgress(chunks.size, chunks.size, "Created ${outputs.size} split file(s)"))
                    PdfOpResult.Success(PdfSplitBatchResult(outputs = outputs, totalSourcePages = totalPages))
                }
            } catch (_: InvalidPasswordException) {
                if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
                else PdfOpResult.InvalidPassword
            } catch (e: IOException) {
                PdfOpResult.CorruptedPdf(e.localizedMessage ?: "PDF is corrupted or unreadable.")
            } catch (e: Exception) {
                Log.e(TAG, "splitEveryNPages failed", e)
                PdfOpResult.Error(e.localizedMessage ?: "Failed to split PDF.")
            }
        }
    }

    /**
     * Splits a PDF using custom page ranges like `"1-3, 5, 7-10"`.
     */
    suspend fun splitByCustomRanges(
        sourceFile: File,
        rangeExpression: String,
        asSeparateFiles: Boolean,
        baseName: String,
        outputDir: File,
        maxSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
        password: String = "",
        onProgress: (PdfProgress) -> Unit = {}
    ): PdfOpResult<PdfSplitBatchResult> = withContext(Dispatchers.IO) {
        PdfManagementEngine.ensurePdfBoxInitialized(context)
        if (!sourceFile.exists() || sourceFile.length() < 16L) {
            return@withContext PdfOpResult.CorruptedPdf("Source PDF file is missing or empty.")
        }
        outputDir.mkdirs()
        val safeBase = sanitizeBaseName(baseName)
        try {
            PDDocument.load(sourceFile, password, tempMemory()).use { srcDoc ->
                if (srcDoc.isEncrypted) srcDoc.isAllSecurityToBeRemoved = true
                val totalPages = srcDoc.numberOfPages
                val parsed = parsePageRangeGroups(rangeExpression, totalPages)
                val groups = parsed.getOrElse { err ->
                    return@withContext PdfOpResult.Error(err.message ?: "Invalid page range.")
                }

                val padWidth = max(2, totalPages.toString().length)
                val outputs = mutableListOf<PdfSplitOutputFile>()

                if (asSeparateFiles) {
                    groups.forEachIndexed { idx, group ->
                        currentCoroutineContext().ensureActive()
                        val startStr = (group.first() + 1).toString().padStart(padWidth, '0')
                        val endStr = (group.last() + 1).toString().padStart(padWidth, '0')
                        val title = if (group.size == 1) {
                            "${safeBase}_Page_$startStr"
                        } else {
                            "${safeBase}_Pages_${startStr}_to_$endStr"
                        }
                        val outFile = File(outputDir, "$title.pdf")
                        onProgress(PdfProgress(idx, groups.size, "Extracting range ${idx + 1} of ${groups.size}…"))
                        val entry = exportPageGroup(srcDoc, group, outFile, title, maxSizeBytes)
                            ?: return@withContext PdfOpResult.Error("Failed to extract range ${idx + 1}.")
                        outputs.add(entry)
                    }
                } else {
                    val combined = groups.flatten().distinct()
                    val title = "${safeBase}_Ranges"
                    val outFile = File(outputDir, "$title.pdf")
                    onProgress(PdfProgress(0, 1, "Extracting ${combined.size} page(s)…"))
                    val entry = exportPageGroup(srcDoc, combined, outFile, title, maxSizeBytes)
                        ?: return@withContext PdfOpResult.Error("Failed to create combined range PDF.")
                    outputs.add(entry)
                }

                onProgress(PdfProgress(groups.size, groups.size, "Range extraction complete"))
                PdfOpResult.Success(PdfSplitBatchResult(outputs = outputs, totalSourcePages = totalPages))
            }
        } catch (_: InvalidPasswordException) {
            if (password.isEmpty()) PdfOpResult.PasswordRequired(sourceFile.absolutePath)
            else PdfOpResult.InvalidPassword
        } catch (e: IOException) {
            PdfOpResult.CorruptedPdf(e.localizedMessage ?: "PDF is corrupted or unreadable.")
        } catch (e: Exception) {
            Log.e(TAG, "splitByCustomRanges failed", e)
            PdfOpResult.Error(e.localizedMessage ?: "Failed to split custom ranges.")
        }
    }

    private suspend fun exportPageGroup(
        srcDoc: PDDocument,
        pageIndices: List<Int>,
        outputFile: File,
        displayTitle: String,
        maxSizeBytes: Long
    ): PdfSplitOutputFile? {
        outputFile.parentFile?.mkdirs()
        val tmp = File(outputFile.parentFile, "${outputFile.name}.tmp")
        try {
            PDDocument(tempMemory()).use { outDoc ->
                for (pageIdx in pageIndices) {
                    val sourcePage = srcDoc.getPage(pageIdx)
                    val imported = outDoc.importPage(sourcePage)
                    imported.rotation = sourcePage.rotation
                }
                outDoc.save(tmp)
            }
            if (outputFile.exists()) outputFile.delete()
            if (!tmp.renameTo(outputFile)) {
                tmp.copyTo(outputFile, overwrite = true)
                tmp.delete()
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }

        if (!outputFile.exists() || outputFile.length() < 32L) return null

        return when (val check = sizeEnforcer.enforceLimitOnPdf(outputFile, maxSizeBytes)) {
            is PdfSizeEnforcementResult.WithinLimit -> PdfSplitOutputFile(
                file = outputFile,
                displayTitle = displayTitle,
                pageCount = check.pageCount,
                actualBytes = check.actualBytes,
                withinSizeLimit = true,
                warningMessage = null
            )
            is PdfSizeEnforcementResult.ExceedsLimit -> PdfSplitOutputFile(
                file = outputFile,
                displayTitle = displayTitle,
                pageCount = check.pageCount,
                actualBytes = check.actualBytes,
                withinSizeLimit = false,
                warningMessage = check.warningMessage
            )
            is PdfSizeEnforcementResult.Failed -> null
        }
    }

    companion object {
        private const val TAG = "PdfSplitEngine"

        fun sanitizeBaseName(baseName: String): String {
            return baseName.trim()
                .removeSuffix(".pdf")
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .replace(Regex("_+"), "_")
                .trim('_')
                .ifBlank { "Document" }
        }

        /**
         * Parses a 1-based user range string like `"1-3, 5, 7-10"` into 0-based page index groups.
         */
        fun parsePageRangeGroups(expression: String, totalPages: Int): Result<List<List<Int>>> {
            if (totalPages <= 0) return Result.failure(IllegalArgumentException("PDF has no pages."))
            val tokens = expression.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (tokens.isEmpty()) {
                return Result.failure(IllegalArgumentException("Enter page numbers or ranges like 1-3, 5, 7-10."))
            }
            val groups = mutableListOf<List<Int>>()
            for (token in tokens) {
                if (token.contains("-")) {
                    val parts = token.split("-").map { it.trim() }
                    if (parts.size != 2) {
                        return Result.failure(IllegalArgumentException("Invalid range \"$token\". Use format like 1-3."))
                    }
                    val start = parts[0].toIntOrNull()
                    val end = parts[1].toIntOrNull()
                    if (start == null || end == null || start < 1 || end < 1 || start > end || end > totalPages) {
                        return Result.failure(
                            IllegalArgumentException("Range \"$token\" is out of bounds (valid pages: 1–$totalPages).")
                        )
                    }
                    groups.add(((start - 1)..(end - 1)).toList())
                } else {
                    val page = token.toIntOrNull()
                    if (page == null || page < 1 || page > totalPages) {
                        return Result.failure(
                            IllegalArgumentException("Page \"$token\" is invalid (valid pages: 1–$totalPages).")
                        )
                    }
                    groups.add(listOf(page - 1))
                }
            }
            return Result.success(groups)
        }
    }
}
