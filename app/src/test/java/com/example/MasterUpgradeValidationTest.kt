package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.PreferencesManager
import com.example.data.model.PageSizeOption
import com.example.data.model.PdfExportSizePreset
import com.example.data.model.PdfQuality
import com.example.data.repository.DocumentRepository
import com.example.engine.EditablePdfPage
import com.example.engine.ExistingPdfEditorEngine
import com.example.engine.ImageProcessor
import com.example.engine.OcrEngine
import com.example.engine.PdfEngine
import com.example.engine.PdfExportSizeEnforcer
import com.example.engine.PdfManagementEngine
import com.example.engine.PdfOpResult
import com.example.engine.PdfSizeEnforcementResult
import com.example.engine.PdfSplitEngine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MasterUpgradeValidationTest {

    private lateinit var context: Context
    private lateinit var workDir: File
    private lateinit var imageProcessor: ImageProcessor
    private lateinit var sizeEnforcer: PdfExportSizeEnforcer
    private lateinit var pdfEngine: PdfEngine
    private lateinit var pdfManagementEngine: PdfManagementEngine
    private lateinit var pdfSplitEngine: PdfSplitEngine
    private lateinit var existingPdfEditorEngine: ExistingPdfEditorEngine
    private lateinit var database: AppDatabase
    private lateinit var repository: DocumentRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PdfManagementEngine.ensurePdfBoxInitialized(context)
        workDir = File(context.cacheDir, "master_upgrade_tests_${System.nanoTime()}").apply { mkdirs() }
        imageProcessor = ImageProcessor(context)
        sizeEnforcer = PdfExportSizeEnforcer(context, imageProcessor)
        pdfEngine = PdfEngine(context, imageProcessor, sizeEnforcer)
        pdfManagementEngine = PdfManagementEngine(context, imageProcessor, sizeEnforcer)
        pdfSplitEngine = PdfSplitEngine(context, sizeEnforcer)
        existingPdfEditorEngine = ExistingPdfEditorEngine(context, imageProcessor, pdfManagementEngine, sizeEnforcer)
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = DocumentRepository(
            context = context,
            dao = database.documentDao(),
            imageProcessor = imageProcessor,
            pdfEngine = pdfEngine,
            ocrEngine = OcrEngine(context)
        )
    }

    @After
    fun tearDown() {
        database.close()
        workDir.deleteRecursively()
    }

    private fun createSyntheticTextPdf(file: File, pageTexts: List<String>, includeLargeImage: Boolean = false): File {
        PDDocument().use { doc ->
            pageTexts.forEachIndexed { idx, text ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    if (includeLargeImage) {
                        val bmp = createDetailedBitmap(1200, 1600, idx)
                        val xImg = JPEGFactory.createFromImage(doc, bmp, 0.95f)
                        bmp.recycle()
                        cs.drawImage(xImg, 40f, 120f, 515f, 650f)
                    }
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 16f)
                    cs.newLineAtOffset(50f, 780f)
                    cs.showText(text)
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun createDetailedBitmap(width: Int, height: Int, seed: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 0 until 60) {
            paint.color = Color.rgb(
                ((i * 37 + seed * 53) % 200) + 30,
                ((i * 71 + seed * 29) % 200) + 30,
                ((i * 19 + seed * 89) % 200) + 30
            )
            paint.strokeWidth = 4f
            val y = (i * height) / 60f
            canvas.drawLine(20f, y, width - 20f, y + ((i % 7) * 5), paint)
        }
        paint.color = Color.BLACK
        paint.textSize = 44f
        canvas.drawText("PDF Scan Sample Page #$seed", 60f, 140f, paint)
        return bmp
    }

    private fun createTestJpeg(name: String, width: Int = 1400, height: Int = 1800, seed: Int = 1): File {
        val file = File(workDir, name)
        val bmp = createDetailedBitmap(width, height, seed)
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
        }
        bmp.recycle()
        return file
    }

    private fun extractPdfText(pdfFile: File): String {
        return PDDocument.load(pdfFile).use { doc ->
            PDFTextStripper().getText(doc)
        }
    }

    private fun countPdfPages(pdfFile: File): Int {
        return PDDocument.load(pdfFile).use { it.numberOfPages }
    }

    @Test
    fun strictMaxPdfExportSize_optimizesUnderLimitAndMeasuresActualBytes() = runBlocking {
        val img1 = createTestJpeg("page1.jpg", seed = 1)
        val img2 = createTestJpeg("page2.jpg", seed = 2)
        val img3 = createTestJpeg("page3.jpg", seed = 3)
        val outPdf = File(workDir, "controlled.pdf")
        val strictLimitBytes = 250L * 1024L // 250 KB cap to verify real multi-tier optimization

        val result = sizeEnforcer.generateSizeControlledPdfFromImages(
            imagePaths = listOf(img1.absolutePath, img2.absolutePath, img3.absolutePath),
            outputPdf = outPdf,
            pageSize = PageSizeOption.A4,
            startingQuality = PdfQuality.HIGH,
            maxSizeBytes = strictLimitBytes
        )

        assertTrue("Expected WithinLimit, got $result", result is PdfSizeEnforcementResult.WithinLimit)
        val ok = result as PdfSizeEnforcementResult.WithinLimit
        assertEquals(3, ok.pageCount)
        assertEquals(3, countPdfPages(outPdf))
        assertEquals(outPdf.length(), ok.actualBytes)
        assertTrue(
            "Actual disk size (${outPdf.length()} bytes) must not exceed $strictLimitBytes",
            outPdf.length() <= strictLimitBytes
        )
    }

    @Test
    fun strictMaxPdfExportSize_honestlyWarnsOnImpossibleCapWithoutFakingOrDroppingPages() = runBlocking {
        val img1 = createTestJpeg("oversize1.jpg", seed = 10)
        val img2 = createTestJpeg("oversize2.jpg", seed = 11)
        val outPdf = File(workDir, "impossible_cap.pdf")
        val impossibleCapBytes = 2048L // 2 KB — impossible for a 2-page JPEG PDF

        val result = sizeEnforcer.generateSizeControlledPdfFromImages(
            imagePaths = listOf(img1.absolutePath, img2.absolutePath),
            outputPdf = outPdf,
            pageSize = PageSizeOption.A4,
            startingQuality = PdfQuality.HIGH,
            maxSizeBytes = impossibleCapBytes
        )

        assertTrue("Expected ExceedsLimit warning, got $result", result is PdfSizeEnforcementResult.ExceedsLimit)
        val warning = result as PdfSizeEnforcementResult.ExceedsLimit
        assertEquals("Never silently remove pages", 2, warning.pageCount)
        assertEquals(2, countPdfPages(outPdf))
        assertEquals("Reported bytes must match actual disk bytes", outPdf.length(), warning.actualBytes)
        assertTrue(warning.actualBytes > impossibleCapBytes)
        assertTrue(warning.warningMessage.contains("exceeds", ignoreCase = true))
    }

    @Test
    fun vectorPreservingEnforcer_optimizesEmbeddedImagesWhileKeepingVectorText() = runBlocking {
        val srcPdf = createSyntheticTextPdf(
            file = File(workDir, "vector_with_images.pdf"),
            pageTexts = listOf("Invoice #9042 Total USD 450.00", "Terms & Conditions Page 2"),
            includeLargeImage = true
        )
        val outPdf = File(workDir, "vector_optimized.pdf")
        srcPdf.copyTo(outPdf, overwrite = true)
        val targetCap = (srcPdf.length() * 0.70).toLong().coerceAtLeast(35_000L)

        val result = sizeEnforcer.enforceLimitOnPdf(
            pdfFile = outPdf,
            maxSizeBytes = targetCap
        )

        assertTrue("Expected WithinLimit, got $result", result is PdfSizeEnforcementResult.WithinLimit)
        val ok = result as PdfSizeEnforcementResult.WithinLimit
        assertEquals(2, ok.pageCount)
        assertTrue("Output must be <= cap", outPdf.length() <= targetCap)
        val extracted = extractPdfText(outPdf)
        assertTrue("Vector text must be preserved: $extracted", extracted.contains("Invoice #9042"))
        assertTrue("Second page text must be preserved: $extracted", extracted.contains("Terms & Conditions"))
    }

    @Test
    fun oneByOnePdfExtraction_tenPagePdfCreatesExactTenSinglePageFilesWithIntactContent() = runBlocking {
        val tenPages = (1..10).map { "Contract Document Page $it Content" }
        val srcPdf = createSyntheticTextPdf(File(workDir, "Contract.pdf"), tenPages)
        val splitDir = File(workDir, "split_1by1")

        val res = pdfSplitEngine.extractEveryPageSeparately(
            sourceFile = srcPdf,
            baseName = "Contract",
            outputDir = splitDir,
            maxSizeBytes = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES
        )

        assertTrue("Expected Success, got $res", res is PdfOpResult.Success)
        val batch = (res as PdfOpResult.Success).data
        assertEquals(10, batch.totalSourcePages)
        assertEquals(10, batch.outputs.size)
        assertFalse(batch.hasOversizedFiles)

        batch.outputs.forEachIndexed { idx, output ->
            val expectedNum = (idx + 1).toString().padStart(2, '0')
            assertEquals("Contract_Page_$expectedNum", output.displayTitle)
            assertEquals("Contract_Page_$expectedNum.pdf", output.file.name)
            assertTrue(output.file.exists())
            assertEquals(1, output.pageCount)
            assertEquals(1, countPdfPages(output.file))
            assertTrue(output.withinSizeLimit)
            assertTrue(output.actualBytes <= PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES)
            assertEquals(output.file.length(), output.actualBytes)

            val text = extractPdfText(output.file)
            assertTrue(
                "Page ${idx + 1} content mismatch: $text",
                text.contains("Contract Document Page ${idx + 1} Content")
            )
        }
    }

    @Test
    fun splitPresets_selectedPages_everyN_andCustomRangesAllWorkAccurately() = runBlocking {
        val tenPages = (1..10).map { "Report Page $it" }
        val srcPdf = createSyntheticTextPdf(File(workDir, "Report.pdf"), tenPages)

        // 1. Selected pages as individual files (pages 1, 4, 9 -> indices 0, 3, 8)
        val selIndRes = pdfSplitEngine.extractSelectedPages(
            sourceFile = srcPdf,
            selectedPageIndices = listOf(0, 3, 8),
            asIndividualFiles = true,
            baseName = "Report",
            outputDir = File(workDir, "sel_ind")
        ) as PdfOpResult.Success
        assertEquals(3, selIndRes.data.outputs.size)
        assertEquals("Report_Page_01", selIndRes.data.outputs[0].displayTitle)
        assertEquals("Report_Page_04", selIndRes.data.outputs[1].displayTitle)
        assertEquals("Report_Page_09", selIndRes.data.outputs[2].displayTitle)
        assertTrue(extractPdfText(selIndRes.data.outputs[1].file).contains("Report Page 4"))

        // 2. Selected pages as one combined PDF
        val selCombRes = pdfSplitEngine.extractSelectedPages(
            sourceFile = srcPdf,
            selectedPageIndices = listOf(0, 3, 8),
            asIndividualFiles = false,
            baseName = "Report_Selected",
            outputDir = File(workDir, "sel_comb")
        ) as PdfOpResult.Success
        assertEquals(1, selCombRes.data.outputs.size)
        assertEquals(3, countPdfPages(selCombRes.data.outputs[0].file))

        // 3. Split every 2, 5, and 10 pages
        val every2 = (pdfSplitEngine.splitEveryNPages(srcPdf, 2, "Report", File(workDir, "every2")) as PdfOpResult.Success).data
        assertEquals(5, every2.outputs.size)
        assertTrue(every2.outputs.all { countPdfPages(it.file) == 2 })

        val every5 = (pdfSplitEngine.splitEveryNPages(srcPdf, 5, "Report", File(workDir, "every5")) as PdfOpResult.Success).data
        assertEquals(2, every5.outputs.size)
        assertTrue(every5.outputs.all { countPdfPages(it.file) == 5 })

        val every10 = (pdfSplitEngine.splitEveryNPages(srcPdf, 10, "Report", File(workDir, "every10")) as PdfOpResult.Success).data
        assertEquals(1, every10.outputs.size)
        assertEquals(10, countPdfPages(every10.outputs[0].file))

        // 4. Custom page ranges "1-3, 5, 8-10"
        val customSep = (pdfSplitEngine.splitByCustomRanges(
            sourceFile = srcPdf,
            rangeExpression = "1-3, 5, 8-10",
            asSeparateFiles = true,
            baseName = "Report",
            outputDir = File(workDir, "custom_sep")
        ) as PdfOpResult.Success).data
        assertEquals(3, customSep.outputs.size)
        assertEquals(listOf(3, 1, 3), customSep.outputs.map { countPdfPages(it.file) })

        val customComb = (pdfSplitEngine.splitByCustomRanges(
            sourceFile = srcPdf,
            rangeExpression = "1-3, 5, 8-10",
            asSeparateFiles = false,
            baseName = "Report",
            outputDir = File(workDir, "custom_comb")
        ) as PdfOpResult.Success).data
        assertEquals(1, customComb.outputs.size)
        assertEquals(7, countPdfPages(customComb.outputs[0].file))
    }

    @Test
    fun existingPdfEditor_insertReorderRotateDuplicateReplaceDelete_saveAsAndSave() = runBlocking {
        val pdfA = createSyntheticTextPdf(File(workDir, "DocA.pdf"), listOf("DocA Page 1", "DocA Page 2", "DocA Page 3"))
        val pdfB = createSyntheticTextPdf(File(workDir, "DocB.pdf"), listOf("DocB Page 1", "DocB Page 2"))
        val cameraImg = createTestJpeg("inserted_cam.jpg", width = 800, height = 1000, seed = 7)
        val originalPdfASize = pdfA.length()

        // Load original pages from DocA (3 pages)
        val thumbDirA = File(workDir, "thumbsA")
        val pagesA: MutableList<EditablePdfPage> = (existingPdfEditorEngine.loadPagesFromPdf(sourcePdf = pdfA, cacheDir = thumbDirA) as PdfOpResult.Success).data.toMutableList()
        assertEquals(3, pagesA.size)

        // Load pages from DocB (2 pages)
        val thumbDirB = File(workDir, "thumbsB")
        val pagesB = (existingPdfEditorEngine.loadPagesFromPdf(sourcePdf = pdfB, cacheDir = thumbDirB) as PdfOpResult.Success).data
        assertEquals(2, pagesB.size)

        // Insert image at position 1 -> [A1, Img, A2, A3]
        pagesA.add(1, EditablePdfPage.FromImage(imagePath = cameraImg.absolutePath))
        // Insert DocB pages at position 3 -> [A1, Img, A2, B1, B2, A3]
        pagesA.addAll(3, pagesB)
        assertEquals(6, pagesA.size)

        // Reorder: move last page (A3) to index 0 -> [A3, A1, Img, A2, B1, B2]
        val moved = pagesA.removeAt(pagesA.lastIndex)
        pagesA.add(0, moved)

        // Rotate first page (A3) by 90 degrees
        pagesA[0] = pagesA[0].withRotationDelta(90)

        // Duplicate second page (A1) -> [A3(90), A1, A1_dup, Img, A2, B1, B2]
        pagesA.add(2, pagesA[1].duplicateWithNewId())

        // Delete page at index 4 (A2) -> 6 pages remaining: [A3(90), A1, A1_dup, Img, B1, B2]
        pagesA.removeAt(4)
        assertEquals(6, pagesA.size)

        // 1. SAVE AS to a new file (must leave original DocA untouched)
        val saveAsTarget = File(workDir, "DocA_Edited_SaveAs.pdf")
        val saveAsRes = existingPdfEditorEngine.commitEditedPdf(
            pages = pagesA,
            outputPdf = saveAsTarget,
            maxSizeBytes = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES
        )
        assertTrue("Expected Success, got $saveAsRes", saveAsRes is PdfOpResult.Success)
        assertEquals(6, countPdfPages(saveAsTarget))
        // Verify original DocA is untouched
        assertEquals(3, countPdfPages(pdfA))
        assertEquals(originalPdfASize, pdfA.length())
        // Verify rotation on page 0 and preserved text from DocA & DocB
        PDDocument.load(saveAsTarget).use { edited ->
            assertEquals(90, edited.getPage(0).rotation)
            // PDFTextStripper splits characters vertically when /Rotate=90; verify underlying text stream
            edited.getPage(0).rotation = 0
            val txt = PDFTextStripper().getText(edited)
            assertTrue("Expected DocA Page 3 in: $txt", txt.contains("DocA Page 3"))
            assertTrue("Expected DocA Page 1 in: $txt", txt.contains("DocA Page 1"))
            assertTrue("Expected DocB Page 1 in: $txt", txt.contains("DocB Page 1"))
            assertTrue("Expected DocB Page 2 in: $txt", txt.contains("DocB Page 2"))
        }

        // 2. SAVE (safe atomic in-place update on a copy of DocA, never losing original pages)
        val inPlacePdf = File(workDir, "DocA_InPlace.pdf")
        pdfA.copyTo(inPlacePdf, overwrite = true)
        val inPlacePages: MutableList<EditablePdfPage> = (existingPdfEditorEngine.loadPagesFromPdf(sourcePdf = inPlacePdf, cacheDir = File(workDir, "thumbs_inplace")) as PdfOpResult.Success).data.toMutableList()
        inPlacePages.add(EditablePdfPage.FromImage(imagePath = cameraImg.absolutePath))

        val saveInPlaceRes = existingPdfEditorEngine.commitEditedPdf(
            pages = inPlacePages,
            outputPdf = inPlacePdf,
            maxSizeBytes = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES
        )
        assertTrue("Expected Success on in-place save, got $saveInPlaceRes", saveInPlaceRes is PdfOpResult.Success)
        assertEquals(4, countPdfPages(inPlacePdf))
        val inPlaceText = extractPdfText(inPlacePdf)
        assertTrue(inPlaceText.contains("DocA Page 1"))
        assertTrue(inPlaceText.contains("DocA Page 2"))
        assertTrue(inPlaceText.contains("DocA Page 3"))
    }

    @Test
    fun documentLibraryRoomV2_subfoldersFavoritesCopyAndBatchOperationsPersist() = runBlocking {
        // Create parent folder & nested subfolder
        val parentFolderId = repository.createFolder("Work", 0xFF1D4ED8L, parentFolderId = null)
        val subFolderId = repository.createFolder("Invoices 2026", 0xFF059669L, parentFolderId = parentFolderId)

        val folders = repository.observeFoldersWithCount().first()
        val parentWithCount = folders.first { it.folder.id == parentFolderId }
        assertEquals(1, parentWithCount.subfolderCount)

        // Register two real PDFs
        val src1 = createSyntheticTextPdf(File(workDir, "lib1.pdf"), listOf("First Doc"))
        val src2 = createSyntheticTextPdf(File(workDir, "lib2.pdf"), listOf("Second Doc"))
        val doc1Id = repository.registerGeneratedPdfAsDocument(src1, "Alpha Invoice", 1, folderId = parentFolderId)!!
        val doc2Id = repository.registerGeneratedPdfAsDocument(src2, "Beta Receipt", 1, folderId = null)!!

        // Toggle favourite
        assertTrue(repository.toggleDocumentFavorite(doc1Id))
        assertTrue(repository.getDocumentEntity(doc1Id)!!.isFavorite)

        // Physical Copy creates an independent document & PDF on disk
        val copiedId = repository.copyDocument(doc1Id)
        assertNotNull(copiedId)
        val original = repository.getDocumentEntity(doc1Id)!!
        val copy = repository.getDocumentEntity(copiedId!!)!!
        assertNotEquals(original.pdfPath, copy.pdfPath)
        assertTrue(File(copy.pdfPath).exists())
        assertTrue(copy.title.contains("Copy"))

        // Batch move to subfolder & batch favourite
        repository.moveDocumentsToFolder(listOf(doc1Id, doc2Id), subFolderId)
        repository.setDocumentsFavorite(listOf(doc2Id), true)
        assertEquals(subFolderId, repository.getDocumentEntity(doc1Id)!!.folderId)
        assertEquals(subFolderId, repository.getDocumentEntity(doc2Id)!!.folderId)
        assertTrue(repository.getDocumentEntity(doc2Id)!!.isFavorite)

        // Deleting parent folder safely reparents subfolder to root (no data loss)
        repository.deleteFolder(parentFolderId)
        val remainingFolders = repository.observeAllFolders().first()
        val survivingSub = remainingFolders.firstOrNull { it.id == subFolderId }
        assertNotNull("Subfolder must survive parent deletion", survivingSub)
        assertEquals(null, survivingSub!!.parentFolderId)

        // Batch delete selected documents
        repository.deleteDocuments(listOf(doc2Id, copiedId))
        val remainingDocs = repository.observeAllDocuments().first()
        assertEquals(1, remainingDocs.size)
        assertEquals(doc1Id, remainingDocs.first().id)
    }

    @Test
    fun preferencesManager_defaultsTo5MbMaxPdfExportSizeAndPersistsChanges() = runBlocking {
        val prefs = PreferencesManager(context)
        val defaults = prefs.settingsFlow.first()
        assertEquals(PdfExportSizePreset.BALANCED, defaults.pdfExportSizePreset)
        assertEquals(PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES, defaults.effectiveMaxPdfBytes)
        assertEquals(5L * 1024L * 1024L, defaults.effectiveMaxPdfBytes)

        prefs.setPdfExportSizePreset(PdfExportSizePreset.SMALL_SIZE)
        assertEquals(PdfExportSizePreset.SMALL_PDF_EXPORT_BYTES, prefs.settingsFlow.first().effectiveMaxPdfBytes)

        prefs.setCustomMaxPdfExportSizeBytes(3L * 1024L * 1024L)
        val custom = prefs.settingsFlow.first()
        assertEquals(PdfExportSizePreset.CUSTOM, custom.pdfExportSizePreset)
        assertEquals(3L * 1024L * 1024L, custom.effectiveMaxPdfBytes)

        // Restore default 5 MB so other tests see clean state
        prefs.setPdfExportSizePreset(PdfExportSizePreset.BALANCED)
    }
}
