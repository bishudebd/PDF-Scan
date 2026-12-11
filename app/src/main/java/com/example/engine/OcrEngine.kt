package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * On-device ML Kit Text Recognition language options.
 * - [ENGLISH] uses the bundled Latin recognizer.
 * - Indian Devanagari languages ([HINDI], [MARATHI], [SANSKRIT], [NEPALI], [ENGLISH_AND_DEVANAGARI])
 *   use the bundled ML Kit Devanagari recognizer, which recognizes Devanagari + Latin text 100% offline.
 */
enum class OcrLanguageOption(
    val displayName: String,
    val nativeLabel: String,
    val usesDevanagariModel: Boolean
) {
    ENGLISH("English", "English", false),
    ENGLISH_AND_DEVANAGARI("English + Indian (Devanagari)", "EN + देवनागरी", true),
    HINDI("Hindi", "हिन्दी", true),
    MARATHI("Marathi", "मराठी", true),
    SANSKRIT("Sanskrit", "संस्कृतम्", true),
    NEPALI("Nepali", "नेपाली", true)
}

data class OcrResult(
    val fullText: String,
    val blockCount: Int,
    val wordCount: Int,
    val language: OcrLanguageOption = OcrLanguageOption.ENGLISH,
    val detectedSensitiveLabels: List<String> = emptyList()
)

/**
 * 100% On-Device Google ML Kit Text Recognition & OCR Export engine.
 *
 * Privacy guarantee:
 * - Processes every image locally via bundled ML Kit Latin & Devanagari models.
 * - Never sends images, Aadhaar, PAN, or extracted text to cloud servers or AI services.
 */
class OcrEngine(private val context: Context) {

    private val latinRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val devanagariRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    }

    private fun recognizerFor(language: OcrLanguageOption): TextRecognizer =
        if (language.usesDevanagariModel) devanagariRecognizer else latinRecognizer

    suspend fun extractTextFromBitmap(
        bitmap: Bitmap,
        language: OcrLanguageOption = OcrLanguageOption.ENGLISH
    ): Result<OcrResult> = withContext(Dispatchers.Default) {
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        runRecognition(inputImage, language)
    }

    suspend fun extractTextFromUri(
        uri: Uri,
        language: OcrLanguageOption = OcrLanguageOption.ENGLISH
    ): Result<OcrResult> = withContext(Dispatchers.IO) {
        try {
            val inputImage = InputImage.fromFilePath(context, uri)
            runRecognition(inputImage, language)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun extractTextFromFile(
        file: File,
        language: OcrLanguageOption = OcrLanguageOption.ENGLISH
    ): Result<OcrResult> = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext Result.failure(IllegalArgumentException("Image file not found"))
        try {
            val inputImage = InputImage.fromFilePath(context, Uri.fromFile(file))
            runRecognition(inputImage, language)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Exports edited OCR text to a UTF-8 `.txt` file locally.
     */
    suspend fun exportTextToTxtFile(
        text: String,
        outputFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = text.trim()
            require(trimmed.isNotEmpty()) { "Extracted text is empty." }
            outputFile.parentFile?.mkdirs()
            val tmpFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
            tmpFile.writeText(trimmed + "\n", Charsets.UTF_8)
            if (outputFile.exists()) outputFile.delete()
            if (!tmpFile.renameTo(outputFile)) {
                tmpFile.copyTo(outputFile, overwrite = true)
                tmpFile.delete()
            }
            require(outputFile.exists() && outputFile.length() > 0L) { "TXT export failed." }
            outputFile
        }
    }

    /**
     * Exports edited OCR text to a real multi-page A4 PDF.
     * - Pure Latin/English text is written as selectable vector PDF text (`PDType1Font.HELVETICA`).
     * - Text containing Devanagari / Indian Unicode scripts is typeset cleanly via Android
     *   `StaticLayout` onto high-resolution A4 pages inside the PDF so all Indian scripts render
     *   faithfully without missing glyphs.
     */
    suspend fun exportTextToPdfFile(
        text: String,
        title: String,
        outputPdf: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val content = text.trim()
            require(content.isNotEmpty()) { "Extracted text is empty." }
            PdfManagementEngine.ensurePdfBoxInitialized(context)
            outputPdf.parentFile?.mkdirs()

            if (isWinAnsiCompatible(content) && isWinAnsiCompatible(title)) {
                writeVectorLatinTextPdf(content, title.ifBlank { "OCR Document" }, outputPdf)
            } else {
                writeUnicodeRenderedTextPdf(content, title.ifBlank { "OCR Document" }, outputPdf)
            }

            require(outputPdf.exists() && outputPdf.length() >= 32L) { "PDF export verification failed." }
            outputPdf
        }
    }

    private fun isWinAnsiCompatible(str: String): Boolean {
        return str.all { ch ->
            ch == '\n' || ch == '\r' || ch == '\t' || ch.code in 32..126 || ch.code in 160..255
        }
    }

    private fun writeVectorLatinTextPdf(content: String, title: String, outputPdf: File) {
        val pageSize = PDRectangle.A4
        val margin = 52f
        val usableWidth = pageSize.width - margin * 2f
        val bodyFont = PDType1Font.HELVETICA
        val titleFont = PDType1Font.HELVETICA_BOLD
        val fontSize = 11.5f
        val lineHeight = 16.5f

        val wrappedLines = wrapLinesForFont(content, bodyFont, fontSize, usableWidth)

        PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            var lineIdx = 0
            var pageNumber = 0
            while (lineIdx < wrappedLines.size || pageNumber == 0) {
                val page = PDPage(pageSize)
                doc.addPage(page)
                var cursorY = pageSize.height - margin

                PDPageContentStream(doc, page).use { cs ->
                    if (pageNumber == 0 && title.isNotBlank()) {
                        cs.beginText()
                        cs.setFont(titleFont, 15f)
                        cs.newLineAtOffset(margin, cursorY)
                        cs.showText(title.take(80))
                        cs.endText()
                        cursorY -= 26f
                    }

                    cs.beginText()
                    cs.setFont(bodyFont, fontSize)
                    cs.newLineAtOffset(margin, cursorY)
                    var firstLineOnPage = true
                    while (lineIdx < wrappedLines.size && cursorY >= margin + lineHeight) {
                        if (!firstLineOnPage) {
                            cs.newLineAtOffset(0f, -lineHeight)
                        }
                        cs.showText(wrappedLines[lineIdx])
                        firstLineOnPage = false
                        cursorY -= lineHeight
                        lineIdx++
                    }
                    cs.endText()
                }
                pageNumber++
            }
            saveAtomically(doc, outputPdf)
        }
    }

    private fun wrapLinesForFont(
        text: String,
        font: PDType1Font,
        fontSize: Float,
        maxWidthPt: Float
    ): List<String> {
        val result = mutableListOf<String>()
        val paragraphs = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        for (paragraph in paragraphs) {
            if (paragraph.isBlank()) {
                result.add("")
                continue
            }
            val words = paragraph.split(Regex("\\s+"))
            val current = StringBuilder()
            for (word in words) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                val width = runCatching { font.getStringWidth(candidate) / 1000f * fontSize }.getOrDefault(candidate.length * fontSize * 0.55f)
                if (width <= maxWidthPt || current.isEmpty()) {
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(word)
                } else {
                    result.add(current.toString())
                    current.clear()
                    current.append(word)
                }
            }
            if (current.isNotEmpty()) {
                result.add(current.toString())
            }
        }
        return if (result.isEmpty()) listOf("") else result
    }

    private fun writeUnicodeRenderedTextPdf(content: String, title: String, outputPdf: File) {
        val pageWidthPx = 1240 // 150 DPI A4
        val pageHeightPx = 1754
        val marginPx = 104
        val textWidthPx = pageWidthPx - marginPx * 2

        val bodyPaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 23, 42)
            textSize = 32f
            typeface = Typeface.SANS_SERIF
        }
        val titlePaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(11, 25, 44)
            textSize = 42f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        val fullLayout = StaticLayout.Builder
            .obtain(content, 0, content.length, bodyPaint, textWidthPx)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(10f, 1.15f)
            .setIncludePad(true)
            .build()

        val titleLayout = if (title.isNotBlank()) {
            StaticLayout.Builder
                .obtain(title, 0, title.length, titlePaint, textWidthPx)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .build()
        } else null

        val totalLines = max(1, fullLayout.lineCount)
        var lineStart = 0
        var pageIndex = 0

        PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            while (lineStart < totalLines) {
                val topOffset = if (pageIndex == 0 && titleLayout != null) {
                    marginPx + titleLayout.height + 36
                } else {
                    marginPx
                }
                val maxContentHeight = pageHeightPx - topOffset - marginPx

                val startY = fullLayout.getLineTop(lineStart)
                var lineEnd = lineStart
                while (lineEnd < totalLines) {
                    val lineBottom = fullLayout.getLineBottom(lineEnd)
                    if (lineBottom - startY > maxContentHeight && lineEnd > lineStart) {
                        break
                    }
                    lineEnd++
                }
                if (lineEnd == lineStart) lineEnd = lineStart + 1

                val charStart = fullLayout.getLineStart(lineStart)
                val charEnd = fullLayout.getLineEnd(lineEnd - 1)
                val pageSlice = content.substring(charStart, charEnd)

                val pageBitmap = Bitmap.createBitmap(pageWidthPx, pageHeightPx, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(pageBitmap)
                    canvas.drawColor(Color.WHITE)

                    if (pageIndex == 0 && titleLayout != null) {
                        canvas.save()
                        canvas.translate(marginPx.toFloat(), marginPx.toFloat())
                        titleLayout.draw(canvas)
                        canvas.restore()
                    }

                    val sliceLayout = StaticLayout.Builder
                        .obtain(pageSlice, 0, pageSlice.length, bodyPaint, textWidthPx)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setLineSpacing(10f, 1.15f)
                        .setIncludePad(true)
                        .build()

                    canvas.save()
                    canvas.translate(marginPx.toFloat(), topOffset.toFloat())
                    sliceLayout.draw(canvas)
                    canvas.restore()

                    val pdPage = PDPage(PDRectangle.A4)
                    doc.addPage(pdPage)
                    val pdImage = LosslessFactory.createFromImage(doc, pageBitmap)
                    PDPageContentStream(doc, pdPage).use { cs ->
                        cs.drawImage(pdImage, 0f, 0f, PDRectangle.A4.width, PDRectangle.A4.height)
                    }
                } finally {
                    pageBitmap.recycle()
                }

                lineStart = lineEnd
                pageIndex++
            }
            saveAtomically(doc, outputPdf)
        }
    }

    private fun saveAtomically(doc: PDDocument, outputPdf: File) {
        val tmpFile = File(outputPdf.parentFile, "${outputPdf.name}.tmp")
        try {
            doc.save(tmpFile)
            if (outputPdf.exists()) outputPdf.delete()
            if (!tmpFile.renameTo(outputPdf)) {
                tmpFile.copyTo(outputPdf, overwrite = true)
                tmpFile.delete()
            }
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    private suspend fun runRecognition(
        inputImage: InputImage,
        language: OcrLanguageOption
    ): Result<OcrResult> = suspendCancellableCoroutine { cont ->
        recognizerFor(language).process(inputImage)
            .addOnSuccessListener { visionText ->
                val cleaned = visionText.text.trim()
                val words = if (cleaned.isEmpty()) 0 else cleaned.split(Regex("\\s+")).size
                val sensitiveLabels = PrivacyGuard.detectSensitiveLabels(cleaned)
                if (cont.isActive) {
                    cont.resume(
                        Result.success(
                            OcrResult(
                                fullText = cleaned,
                                blockCount = visionText.textBlocks.size,
                                wordCount = words,
                                language = language,
                                detectedSensitiveLabels = sensitiveLabels
                            )
                        )
                    )
                }
            }
            .addOnFailureListener { ex ->
                if (cont.isActive) {
                    cont.resume(Result.failure(ex))
                }
            }
    }
}
