package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ExportImageFormat
import com.example.data.model.PageSizeOption
import com.example.data.model.PdfQuality
import com.example.engine.ImageProcessor
import com.example.engine.PdfHighlightSpec
import com.example.engine.PdfInspectionResult
import com.example.engine.PdfManagementEngine
import com.example.engine.PdfOpResult
import com.example.engine.PdfProgress
import com.example.engine.PdfProtectionOptions
import com.example.engine.PdfSourceInput
import com.example.engine.PdfTextAnnotationSpec
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfManagementEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var imageProcessor: ImageProcessor
    private lateinit var engine: PdfManagementEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        imageProcessor = ImageProcessor(context)
        engine = PdfManagementEngine(context, imageProcessor)
    }

    private fun createTestImage(name: String, color: Int, width: Int = 360, height: Int = 480): File {
        val file = File(tempFolder.root, name)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(color)
        val paint = Paint().apply {
            this.color = Color.WHITE
            textSize = 36f
            isAntiAlias = true
        }
        canvas.drawText(name, 24f, 80f, paint)
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        bmp.recycle()
        return file
    }

    private fun createLabeledTextPdf(name: String, pageLabels: List<String>): File {
        val file = File(tempFolder.root, name)
        PDDocument().use { doc ->
            pageLabels.forEach { label ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 20f)
                    cs.newLineAtOffset(60f, 700f)
                    cs.showText(label)
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun extractPageText(pdfFile: File, pageNumberOneBased: Int, password: String = ""): String {
        return PDDocument.load(pdfFile, password).use { doc ->
            val stripper = PDFTextStripper().apply {
                startPage = pageNumberOneBased
                endPage = pageNumberOneBased
            }
            stripper.getText(doc).trim()
        }
    }

    @Test
    fun `image to pdf converter creates multi-page valid pdf and reports progress`() = runBlocking {
        val img1 = createTestImage("scan_1.jpg", Color.rgb(37, 99, 235))
        val img2 = createTestImage("scan_2.jpg", Color.rgb(16, 185, 129))
        val outPdf = File(tempFolder.root, "converted.pdf")
        val progressEvents = mutableListOf<PdfProgress>()

        val result = engine.imagesToPdf(
            imageFiles = listOf(img1, img2),
            outputPdf = outPdf,
            pageSize = PageSizeOption.A4,
            quality = PdfQuality.MEDIUM,
            onProgress = { progressEvents.add(it) }
        )

        assertTrue("Expected success, got $result", result is PdfOpResult.Success)
        assertTrue(outPdf.exists() && outPdf.length() > 0L)
        assertTrue("Expected progress updates", progressEvents.isNotEmpty())
        val inspection = engine.inspectPdf(outPdf)
        assertTrue(inspection is PdfInspectionResult.Valid)
        assertEquals(2, (inspection as PdfInspectionResult.Valid).pageCount)
    }

    @Test
    fun `merge pdfs combines pages losslessly and preserves originals`() = runBlocking {
        val pdfA = createLabeledTextPdf("a.pdf", listOf("AlphaPage1", "AlphaPage2"))
        val pdfB = createLabeledTextPdf("b.pdf", listOf("BetaPage1"))
        val bytesA = pdfA.readBytes()
        val bytesB = pdfB.readBytes()
        val merged = File(tempFolder.root, "merged.pdf")

        val result = engine.mergePdfs(
            sources = listOf(PdfSourceInput(pdfA), PdfSourceInput(pdfB)),
            outputPdf = merged
        )

        assertTrue("Expected success, got $result", result is PdfOpResult.Success)
        val inspection = engine.inspectPdf(merged) as PdfInspectionResult.Valid
        assertEquals(3, inspection.pageCount)
        assertTrue(extractPageText(merged, 1).contains("AlphaPage1"))
        assertTrue(extractPageText(merged, 3).contains("BetaPage1"))
        assertArrayEquals(bytesA, pdfA.readBytes())
        assertArrayEquals(bytesB, pdfB.readBytes())
    }

    @Test
    fun `split pdf extracts chosen pages and preserves original`() = runBlocking {
        val src = createLabeledTextPdf("multi.pdf", listOf("FirstPage", "SecondPage", "ThirdPage"))
        val originalBytes = src.readBytes()
        val splitOut = File(tempFolder.root, "split.pdf")

        val result = engine.splitPdf(
            sourceFile = src,
            selectedPageIndices = listOf(0, 2),
            outputPdf = splitOut
        )

        assertTrue(result is PdfOpResult.Success)
        val inspection = engine.inspectPdf(splitOut) as PdfInspectionResult.Valid
        assertEquals(2, inspection.pageCount)
        assertTrue(extractPageText(splitOut, 1).contains("FirstPage"))
        assertTrue(extractPageText(splitOut, 2).contains("ThirdPage"))
        assertArrayEquals(originalBytes, src.readBytes())
    }

    @Test
    fun `compress pdf produces valid compressed pdf and preserves original`() = runBlocking {
        val img = createTestImage("heavy.jpg", Color.rgb(20, 40, 90), 800, 1000)
        val src = File(tempFolder.root, "source_heavy.pdf")
        assertTrue(engine.imagesToPdf(listOf(img), src, PageSizeOption.A4, PdfQuality.HIGH) is PdfOpResult.Success)
        val originalBytes = src.readBytes()
        val compressed = File(tempFolder.root, "compressed.pdf")

        val result = engine.compressPdf(src, compressed, PdfQuality.LOW)

        assertTrue("Expected success, got $result", result is PdfOpResult.Success)
        val data = (result as PdfOpResult.Success).data
        assertEquals(1, data.pageCount)
        assertTrue(compressed.exists() && compressed.length() > 0L)
        assertTrue(engine.inspectPdf(compressed) is PdfInspectionResult.Valid)
        assertArrayEquals(originalBytes, src.readBytes())
    }

    @Test
    fun `rotate reorder and delete pdf pages operate losslessly and preserve original`() = runBlocking {
        val src = createLabeledTextPdf("org.pdf", listOf("PageOne", "PageTwo", "PageThree"))
        val originalBytes = src.readBytes()

        // Rotate
        val rotated = File(tempFolder.root, "rotated.pdf")
        assertTrue(
            engine.rotatePdfPages(src, mapOf(0 to 90, 2 to 180), rotated) is PdfOpResult.Success
        )
        PDDocument.load(rotated).use { doc ->
            assertEquals(90, doc.getPage(0).rotation)
            assertEquals(0, doc.getPage(1).rotation)
            assertEquals(180, doc.getPage(2).rotation)
        }

        // Reorder
        val reordered = File(tempFolder.root, "reordered.pdf")
        assertTrue(engine.reorderPdfPages(src, listOf(2, 0, 1), reordered) is PdfOpResult.Success)
        assertTrue(extractPageText(reordered, 1).contains("PageThree"))
        assertTrue(extractPageText(reordered, 2).contains("PageOne"))
        assertTrue(extractPageText(reordered, 3).contains("PageTwo"))

        // Delete
        val deleted = File(tempFolder.root, "deleted.pdf")
        assertTrue(engine.deletePdfPages(src, setOf(1), deleted) is PdfOpResult.Success)
        val deletedInfo = engine.inspectPdf(deleted) as PdfInspectionResult.Valid
        assertEquals(2, deletedInfo.pageCount)
        assertTrue(extractPageText(deleted, 1).contains("PageOne"))
        assertTrue(extractPageText(deleted, 2).contains("PageThree"))

        // Reject deleting all pages
        val deleteAllResult = engine.deletePdfPages(src, setOf(0, 1, 2), File(tempFolder.root, "empty.pdf"))
        assertTrue(deleteAllResult is PdfOpResult.Error)

        // Original preserved byte-for-byte
        assertArrayEquals(originalBytes, src.readBytes())
    }

    @Test
    fun `add text highlight and signature modify new pdf and preserve original`() = runBlocking {
        val src = createLabeledTextPdf("annotate.pdf", listOf("BaseContract"))
        val originalBytes = src.readBytes()

        // 8. Add text
        val withText = File(tempFolder.root, "with_text.pdf")
        val textRes = engine.addTextToPdf(
            sourceFile = src,
            spec = PdfTextAnnotationSpec(pageIndex = 0, text = "APPROVED 2026"),
            outputPdf = withText
        )
        assertTrue("Expected text success, got $textRes", textRes is PdfOpResult.Success)
        val extracted = extractPageText(withText, 1)
        assertTrue(extracted.contains("BaseContract"))
        assertTrue(extracted.contains("APPROVED 2026"))

        // 9. Highlight
        val highlighted = File(tempFolder.root, "highlighted.pdf")
        val hlRes = engine.highlightPdf(
            sourceFile = withText,
            spec = PdfHighlightSpec(pageIndex = 0),
            outputPdf = highlighted
        )
        assertTrue("Expected highlight success, got $hlRes", hlRes is PdfOpResult.Success)
        assertTrue(engine.inspectPdf(highlighted) is PdfInspectionResult.Valid)

        // 10. Signature
        val sigBmp = Bitmap.createBitmap(240, 90, Bitmap.Config.ARGB_8888)
        Canvas(sigBmp).apply {
            drawColor(Color.TRANSPARENT)
            val p = Paint().apply {
                color = Color.BLUE
                strokeWidth = 6f
            }
            drawLine(16f, 60f, 220f, 30f, p)
        }
        val signed = File(tempFolder.root, "signed.pdf")
        val signRes = engine.signPdf(
            sourceFile = highlighted,
            pageIndex = 0,
            signatureBitmap = sigBmp,
            centerXNorm = 0.70f,
            centerYNorm = 0.80f,
            widthNorm = 0.35f,
            outputPdf = signed
        )
        sigBmp.recycle()
        assertTrue("Expected sign success, got $signRes", signRes is PdfOpResult.Success)
        assertTrue(engine.inspectPdf(signed) is PdfInspectionResult.Valid)

        assertArrayEquals(originalBytes, src.readBytes())
    }

    @Test
    fun `protect pdf encrypts with AES-128 and requires password to unlock`() = runBlocking {
        val src = createLabeledTextPdf("secret.pdf", listOf("ConfidentialReport"))
        val originalBytes = src.readBytes()
        val encrypted = File(tempFolder.root, "secret_protected.pdf")

        val protectRes = engine.protectPdf(
            sourceFile = src,
            options = PdfProtectionOptions(
                userPassword = "MyPass2026",
                allowPrinting = true,
                allowCopying = false
            ),
            outputPdf = encrypted
        )

        assertTrue("Expected protect success, got $protectRes", protectRes is PdfOpResult.Success)
        assertEquals(PdfInspectionResult.EncryptedNeedsPassword, engine.inspectPdf(encrypted, ""))
        assertEquals(PdfInspectionResult.EncryptedNeedsPassword, engine.inspectPdf(encrypted, "wrong_pass"))
        val unlocked = engine.inspectPdf(encrypted, "MyPass2026")
        assertTrue(unlocked is PdfInspectionResult.Valid)
        assertTrue((unlocked as PdfInspectionResult.Valid).isEncrypted)
        assertEquals(1, unlocked.pageCount)
        assertTrue(extractPageText(encrypted, 1, "MyPass2026").contains("ConfidentialReport"))

        // Original remains unencrypted and byte-identical
        assertArrayEquals(originalBytes, src.readBytes())
    }

    @Test
    fun `export pdf to jpg renders decodable jpg files for all pages`() = runBlocking {
        val src = createLabeledTextPdf("export_src.pdf", listOf("ExportPage1", "ExportPage2"))
        val exportDir = File(tempFolder.root, "jpg_out")

        val result = engine.exportPdfToImages(
            sourceFile = src,
            outputDir = exportDir,
            baseName = "Invoice",
            format = ExportImageFormat.JPG,
            renderWidth = 600
        )

        assertTrue("Expected export success, got $result", result is PdfOpResult.Success)
        val files = (result as PdfOpResult.Success).data
        assertEquals(2, files.size)
        files.forEach { jpg ->
            assertTrue(jpg.exists() && jpg.length() > 0L)
            assertEquals("jpg", jpg.extension)
            val decoded = BitmapFactory.decodeFile(jpg.absolutePath)
            assertNotNull("JPG should decode cleanly: ${jpg.name}", decoded)
            decoded?.recycle()
        }
    }

    @Test
    fun `invalid and corrupted pdf files return typed errors without crashing`() = runBlocking {
        val notAPdf = File(tempFolder.root, "fake.pdf").apply {
            writeText("Hello this is plain text, not a PDF file at all.")
        }
        val corruptedPdf = File(tempFolder.root, "broken.pdf").apply {
            writeText("%PDF-1.7\n1 0 obj\n<< /Type /Catalog /Broken >>>\ntruncated-garbage")
        }

        val invalidInspect = engine.inspectPdf(notAPdf)
        assertTrue("Expected InvalidFormat, got $invalidInspect", invalidInspect is PdfInspectionResult.InvalidFormat)

        val corruptedInspect = engine.inspectPdf(corruptedPdf)
        assertTrue("Expected Corrupted, got $corruptedInspect", corruptedInspect is PdfInspectionResult.Corrupted)

        val splitBroken = engine.splitPdf(corruptedPdf, listOf(0), File(tempFolder.root, "out_broken.pdf"))
        assertTrue("Expected CorruptedPdf, got $splitBroken", splitBroken is PdfOpResult.CorruptedPdf)
    }
}
