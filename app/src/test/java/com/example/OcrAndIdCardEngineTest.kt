package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.CropQuad
import com.example.data.model.ScanFilter
import com.example.engine.IdCardEngine
import com.example.engine.IdCardSide
import com.example.engine.ImageProcessor
import com.example.engine.OcrEngine
import com.example.engine.OcrLanguageOption
import com.example.engine.PdfInspectionResult
import com.example.engine.PdfManagementEngine
import com.example.engine.PrivacyGuard
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class OcrAndIdCardEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var imageProcessor: ImageProcessor
    private lateinit var ocrEngine: OcrEngine
    private lateinit var idCardEngine: IdCardEngine
    private lateinit var pdfEngine: PdfManagementEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        imageProcessor = ImageProcessor(context)
        ocrEngine = OcrEngine(context)
        idCardEngine = IdCardEngine(context, imageProcessor)
        pdfEngine = PdfManagementEngine(context, imageProcessor)
    }

    private fun createMockCardPhotoOnDarkDesk(name: String, cardColor: Int): File {
        val file = File(tempFolder.root, name)
        val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        // Dark desk background
        canvas.drawColor(Color.rgb(25, 30, 38))
        // Bright card rectangle in center
        val cardPaint = Paint().apply { color = cardColor }
        canvas.drawRect(96f, 110f, 544f, 380f, cardPaint)
        val accentPaint = Paint().apply { color = Color.rgb(37, 99, 235) }
        canvas.drawRect(96f, 110f, 544f, 155f, accentPaint)
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        bmp.recycle()
        return file
    }

    @Test
    fun `ocr language options include english and indian devanagari languages`() {
        val languages = OcrLanguageOption.entries
        assertTrue(languages.contains(OcrLanguageOption.ENGLISH))
        assertTrue(languages.contains(OcrLanguageOption.ENGLISH_AND_DEVANAGARI))
        assertTrue(languages.contains(OcrLanguageOption.HINDI))
        assertTrue(languages.contains(OcrLanguageOption.MARATHI))
        assertTrue(languages.contains(OcrLanguageOption.SANSKRIT))
        assertTrue(languages.contains(OcrLanguageOption.NEPALI))
        assertFalse(OcrLanguageOption.ENGLISH.usesDevanagariModel)
        assertTrue(OcrLanguageOption.HINDI.usesDevanagariModel)
    }

    @Test
    fun `ocr exports edited english and hindi text to UTF-8 TXT file`() = runBlocking {
        val txtOut = File(tempFolder.root, "ocr_bilingual.txt")
        val content = "PDF Scan Invoice\nनमस्ते भारत - दस्तावेज़ स्कैन"

        val result = ocrEngine.exportTextToTxtFile(content, txtOut)

        assertTrue("Expected TXT export success", result.isSuccess)
        assertTrue(txtOut.exists() && txtOut.length() > 0L)
        val readBack = txtOut.readText(Charsets.UTF_8)
        assertTrue(readBack.contains("PDF Scan Invoice"))
        assertTrue(readBack.contains("नमस्ते भारत"))
    }

    @Test
    fun `ocr exports english text to searchable vector A4 PDF`() = runBlocking {
        val pdfOut = File(tempFolder.root, "ocr_english.pdf")
        val content = "Official Meeting Notes\nAction item: Verify quarterly budget and submit report."

        val result = ocrEngine.exportTextToPdfFile(content, "Meeting Notes", pdfOut)

        assertTrue("Expected PDF export success, got ${result.exceptionOrNull()}", result.isSuccess)
        val inspection = pdfEngine.inspectPdf(pdfOut)
        assertTrue(inspection is PdfInspectionResult.Valid)
        assertEquals(1, (inspection as PdfInspectionResult.Valid).pageCount)

        val extracted = PDDocument.load(pdfOut).use { doc -> PDFTextStripper().getText(doc) }
        assertTrue(extracted.contains("Meeting Notes"))
        assertTrue(extracted.contains("Verify quarterly budget"))
    }

    @Test
    fun `ocr exports devanagari indian language text to valid A4 PDF without crashing`() = runBlocking {
        val pdfOut = File(tempFolder.root, "ocr_hindi.pdf")
        val hindiContent = "भारत सरकार\nयह एक स्थानीय दस्तावेज़ है जो पूरी तरह ऑफ़लाइन बनाया गया है।"

        val result = ocrEngine.exportTextToPdfFile(hindiContent, "हिन्दी दस्तावेज़", pdfOut)

        assertTrue("Expected Devanagari PDF export success, got ${result.exceptionOrNull()}", result.isSuccess)
        val inspection = pdfEngine.inspectPdf(pdfOut)
        assertTrue(inspection is PdfInspectionResult.Valid)
        assertEquals(1, (inspection as PdfInspectionResult.Valid).pageCount)
    }

    @Test
    fun `id card engine auto-crops front and back, supports manual correction and rotation, and combines onto 1 A4 PDF page`() = runBlocking {
        val frontRaw = createMockCardPhotoOnDarkDesk("front_raw.jpg", Color.rgb(245, 248, 252))
        val backRaw = createMockCardPhotoOnDarkDesk("back_raw.jpg", Color.rgb(242, 245, 250))

        // 1. Automatic card edge detection
        val frontQuad = idCardEngine.detectIdCardQuad(frontRaw.absolutePath)
        val backQuad = idCardEngine.detectIdCardQuad(backRaw.absolutePath)
        assertTrue("Front auto-crop should detect card inset", frontQuad.topLeft.x >= 0.04f && frontQuad.bottomRight.x <= 0.96f)
        assertTrue("Back auto-crop should detect card inset", backQuad.topLeft.x >= 0.04f && backQuad.bottomRight.x <= 0.96f)

        // 2. Process front with auto-crop + manual rotation (90 deg) and back with manual quad
        val frontProcessed = idCardEngine.processCardSide(
            rawImagePath = frontRaw.absolutePath,
            side = IdCardSide.FRONT,
            quad = frontQuad,
            rotationDegrees = 90,
            filter = ScanFilter.ENHANCED
        )
        val manualBackQuad = CropQuad(
            topLeft = PointF(0.14f, 0.22f),
            topRight = PointF(0.86f, 0.22f),
            bottomRight = PointF(0.86f, 0.80f),
            bottomLeft = PointF(0.14f, 0.80f)
        )
        val backProcessed = idCardEngine.processCardSide(
            rawImagePath = backRaw.absolutePath,
            side = IdCardSide.BACK,
            quad = manualBackQuad,
            rotationDegrees = 0,
            filter = ScanFilter.ORIGINAL
        )
        assertNotNull(frontProcessed)
        assertNotNull(backProcessed)
        assertEquals(90, frontProcessed!!.rotationDegrees)
        assertTrue(File(frontProcessed.croppedPath).exists())
        assertTrue(File(backProcessed!!.croppedPath).exists())

        // 3. Combine both sides onto ONE A4 PDF page stored securely in private vault
        val combinedRes = idCardEngine.generateCombinedIdCardPdf(
            frontPath = frontProcessed.croppedPath,
            backPath = backProcessed.croppedPath,
            title = "My_ID_Card",
            includeLabels = true,
            includeCutGuides = true,
            optionalPassword = ""
        )
        assertTrue("Expected combined ID PDF success, got ${combinedRes.exceptionOrNull()}", combinedRes.isSuccess)
        val export = combinedRes.getOrThrow()
        assertTrue(export.pdfFile.exists() && export.pdfFile.length() > 0L)
        assertTrue(PrivacyGuard.isStoredInSecureIdVault(export.pdfFile.absolutePath))
        assertTrue(File(PrivacyGuard.secureIdDocsDir(context), ".nomedia").exists())

        val inspection = pdfEngine.inspectPdf(export.pdfFile)
        assertTrue(inspection is PdfInspectionResult.Valid)
        assertEquals("Combined ID card must be exactly 1 PDF page", 1, (inspection as PdfInspectionResult.Valid).pageCount)
    }

    @Test
    fun `id card pdf supports optional AES-128 password protection on device`() = runBlocking {
        val frontRaw = createMockCardPhotoOnDarkDesk("enc_front.jpg", Color.WHITE)
        val backRaw = createMockCardPhotoOnDarkDesk("enc_back.jpg", Color.WHITE)

        val exportRes = idCardEngine.generateCombinedIdCardPdf(
            frontPath = frontRaw.absolutePath,
            backPath = backRaw.absolutePath,
            title = "Protected_ID",
            optionalPassword = "IDLock2026"
        )
        assertTrue(exportRes.isSuccess)
        val export = exportRes.getOrThrow()
        assertTrue(export.isEncrypted)
        assertEquals(PdfInspectionResult.EncryptedNeedsPassword, pdfEngine.inspectPdf(export.pdfFile, ""))
        val unlocked = pdfEngine.inspectPdf(export.pdfFile, "IDLock2026")
        assertTrue(unlocked is PdfInspectionResult.Valid)
        assertEquals(1, (unlocked as PdfInspectionResult.Valid).pageCount)
    }

    @Test
    fun `privacy guard accurately flags aadhaar pan and secure vault identity files`() {
        assertTrue(PrivacyGuard.containsSensitiveIdentityText("UIDAI Aadhaar Number: 2345 6789 0123"))
        assertTrue(PrivacyGuard.containsSensitiveIdentityText("Permanent Account Number: ABCDE1234F"))
        assertTrue(PrivacyGuard.detectSensitiveLabels("Aadhaar 2345 6789 0123 & PAN ABCDE1234F").containsAll(listOf("Aadhaar", "PAN")))
        assertFalse(PrivacyGuard.containsSensitiveIdentityText("Grocery receipt total Rs 450"))
        assertTrue(PrivacyGuard.isIdentityDocument("/data/user/0/com.pdfscan.document.scanner/files/secure_id_docs/id_1/card.pdf"))
        assertFalse(PrivacyGuard.isIdentityDocument("/data/user/0/com.pdfscan.document.scanner/files/documents/doc_1/notes.pdf", "Lecture Notes"))
    }
}
