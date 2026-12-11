package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.PreferencesManager
import com.example.data.model.CropQuad
import com.example.data.model.ExportImageFormat
import com.example.data.model.PageSizeOption
import com.example.data.model.PdfQuality
import com.example.data.model.ScanFilter
import com.example.data.repository.DocumentRepository
import com.example.engine.CropDisplayTransform
import com.example.engine.CropGeometry
import com.example.engine.DocumentBoundaryDetector
import com.example.engine.DocumentScannerEngine
import com.example.engine.DocumentStabilityAnalyzer
import com.example.engine.ImageProcessor
import com.example.engine.OcrEngine
import com.example.engine.PdfEngine
import com.example.ui.viewmodel.ScannerEditorViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * End-to-end validation suite covering all 10 required scanner & cropping test scenarios:
 * 1. Auto Capture OFF: never captures automatically.
 * 2. Auto Capture ON: detects 4 corners, rejects blur/partial/dark/moving frames, captures steady document once, blocks duplicates.
 * 3. Toggle Auto Capture ON/OFF mid-session & verify DataStore persistence (default OFF).
 * 4. Independent 4-corner & 4-edge cropping, boundary clamping, convexity, and zoom/pan coordinate mapping.
 * 5. Tilted document detection & deskew cropping.
 * 6. Portrait and landscape document cropping.
 * 7. Perspective distortion (trapezoid -> rectangle) correction with corner color verification.
 * 8. Rotate (90/180/270) + crop without coordinate errors.
 * 9. Multi-page scanning workflow.
 * 10. Final PDF export with verified page count and embedded image content.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [TestPdfDocumentShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScannerAndCropValidationTest {

    private lateinit var context: Context
    private lateinit var imageProcessor: ImageProcessor
    private lateinit var pdfEngine: PdfEngine
    private lateinit var database: AppDatabase
    private lateinit var repository: DocumentRepository
    private lateinit var preferencesManager: PreferencesManager
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        imageProcessor = ImageProcessor(context)
        pdfEngine = PdfEngine(context, imageProcessor)
        preferencesManager = PreferencesManager(context)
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
        tempDir = File(context.cacheDir, "crop_validation_${System.currentTimeMillis()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        database.close()
        tempDir.deleteRecursively()
    }

    private suspend fun waitUntil(timeoutMs: Long = 5000L, predicate: () -> Boolean) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            delay(20L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    /** Builds a sharp, well-lit synthetic document luminance frame (160x120) with text bars inside. */
    private fun createLuminanceDocumentFrame(
        width: Int = 160,
        height: Int = 120,
        leftFrac: Float = 0.18f,
        topFrac: Float = 0.14f,
        rightFrac: Float = 0.82f,
        bottomFrac: Float = 0.86f,
        bgLum: Int = 32,
        paperLum: Int = 232,
        includeSharpText: Boolean = true,
        blurPasses: Int = 0
    ): IntArray {
        val lum = IntArray(width * height) { bgLum }
        val x1 = (width * leftFrac).toInt().coerceIn(0, width - 1)
        val x2 = (width * rightFrac).toInt().coerceIn(0, width - 1)
        val y1 = (height * topFrac).toInt().coerceIn(0, height - 1)
        val y2 = (height * bottomFrac).toInt().coerceIn(0, height - 1)

        for (y in y1..y2) {
            val row = y * width
            for (x in x1..x2) {
                lum[row + x] = paperLum
            }
        }
        if (includeSharpText) {
            val tx1 = (x1 + (x2 - x1) * 0.12f).toInt()
            val tx2 = (x2 - (x2 - x1) * 0.12f).toInt()
            var y = y1 + 8
            while (y < y2 - 8) {
                for (x in tx1..tx2) {
                    if ((x / 3) % 2 == 0) {
                        lum[y * width + x] = 28
                        if (y + 1 < height) lum[(y + 1) * width + x] = 28
                    }
                }
                y += 7
            }
        }
        var current = lum
        repeat(blurPasses) {
            current = boxBlur(current, width, height, radius = 3)
        }
        return current
    }

    private fun boxBlur(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val dst = IntArray(src.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0
                var count = 0
                for (dy in -radius..radius) {
                    val ny = (y + dy).coerceIn(0, h - 1)
                    val row = ny * w
                    for (dx in -radius..radius) {
                        val nx = (x + dx).coerceIn(0, w - 1)
                        sum += src[row + nx]
                        count++
                    }
                }
                dst[y * w + x] = sum / count
            }
        }
        return dst
    }

    // -------------------------------------------------------------------------
    // 1. Auto Capture OFF: never automatically triggers capture
    // -------------------------------------------------------------------------
    @Test
    fun `1 auto capture OFF never triggers automatic capture`() {
        val triggerCount = AtomicInteger(0)
        val analyzer = DocumentStabilityAnalyzer(
            isAutoCaptureEnabled = { false },
            isCaptureBusy = { false },
            onStateChanged = {},
            onAutoTriggerCapture = { triggerCount.incrementAndGet() },
            requiredSteadyMs = 600L,
            minStableFrames = 2
        )

        val sharpDoc = createLuminanceDocumentFrame()
        var now = 1000L
        repeat(12) {
            val state = analyzer.processFrame(sharpDoc, 160, 120, now)
            assertFalse("Auto capture OFF must not mark document steady", state.isSteady)
            assertNull("Auto capture OFF must not show detected overlay quad", state.detectedQuad)
            assertNull("Auto capture OFF must not show countdown", state.countdownSeconds)
            now += 200L
        }
        assertEquals("Auto capture OFF must NEVER trigger capture", 0, triggerCount.get())
    }

    // -------------------------------------------------------------------------
    // 2. Auto Capture ON: quality gates, countdown, steady capture, no duplicates
    // -------------------------------------------------------------------------
    @Test
    fun `2 auto capture ON rejects blur partial dark and moving frames then captures stable doc once`() {
        val triggerCount = AtomicInteger(0)
        val analyzer = DocumentStabilityAnalyzer(
            isAutoCaptureEnabled = { true },
            isCaptureBusy = { false },
            onStateChanged = {},
            onAutoTriggerCapture = { triggerCount.incrementAndGet() },
            requiredSteadyMs = 900L,
            cooldownMs = 2000L,
            minStableFrames = 3
        )

        var now = 1000L

        // A. Reject heavily blurred frame
        val blurryFrame = createLuminanceDocumentFrame(includeSharpText = false, blurPasses = 6)
        repeat(6) {
            val st = analyzer.processFrame(blurryFrame, 160, 120, now)
            assertFalse("Blurry frame must fail sharpness check (sharpness=${st.guidanceText})", st.isSharp)
            now += 250L
        }
        assertEquals("Blurry frames must not trigger auto-capture", 0, triggerCount.get())

        // B. Reject partially visible document clipped at left/top frame borders
        val partialFrame = createLuminanceDocumentFrame(leftFrac = 0.0f, topFrac = 0.0f, rightFrac = 0.72f, bottomFrac = 0.78f)
        repeat(6) {
            val st = analyzer.processFrame(partialFrame, 160, 120, now)
            assertFalse("Clipped document must fail full-visibility check", st.isFullyVisible)
            now += 250L
        }
        assertEquals("Partially visible documents must not trigger auto-capture", 0, triggerCount.get())

        // C. Reject overly dark scene
        val darkFrame = createLuminanceDocumentFrame(bgLum = 5, paperLum = 36, includeSharpText = false)
        repeat(5) {
            val st = analyzer.processFrame(darkFrame, 160, 120, now)
            assertFalse("Dark frame must fail lighting check", st.isWellLit)
            now += 250L
        }
        assertEquals("Underexposed dark frames must not trigger auto-capture", 0, triggerCount.get())

        // D. Reject moving/shifting document
        for (step in 0..5) {
            val shift = step * 0.04f
            val moving = createLuminanceDocumentFrame(
                leftFrac = (0.10f + shift).coerceAtMost(0.35f),
                rightFrac = (0.72f + shift).coerceAtMost(0.95f)
            )
            analyzer.processFrame(moving, 160, 120, now)
            now += 250L
        }
        assertEquals("Moving document must not trigger auto-capture", 0, triggerCount.get())

        // E. Steady, sharp, well-lit, fully visible document -> shows countdown and captures automatically
        val steadyDoc = createLuminanceDocumentFrame()
        var sawCountdown = false
        for (step in 0..6) {
            val st = analyzer.processFrame(steadyDoc, 160, 120, now)
            if (st.countdownSeconds != null) sawCountdown = true
            assertTrue("Document should be detected", st.documentDetected)
            assertNotNull("Detected 4-corner quad must be reported", st.detectedQuad)
            now += 250L
        }
        assertTrue("Auto-capture must emit visual countdown before capturing", sawCountdown)
        assertEquals("Steady sharp document must trigger auto-capture exactly once", 1, triggerCount.get())

        // F. Duplicate prevention: keeping the exact same document still must NOT fire a second capture
        repeat(15) {
            analyzer.processFrame(steadyDoc, 160, 120, now)
            now += 300L
        }
        assertEquals("Duplicate auto-capture on unchanged scene must be blocked", 1, triggerCount.get())

        // G. Present a noticeably different next page after cooldown -> allows second capture
        val blankBetweenPages = IntArray(160 * 120) { 30 }
        analyzer.processFrame(blankBetweenPages, 160, 120, now)
        now += 300L
        val nextPage = createLuminanceDocumentFrame(leftFrac = 0.15f, topFrac = 0.16f, rightFrac = 0.85f, bottomFrac = 0.84f)
        repeat(6) {
            analyzer.processFrame(nextPage, 160, 120, now)
            now += 250L
        }
        assertEquals("Presenting a new page after scene change should capture page 2", 2, triggerCount.get())
    }

    // -------------------------------------------------------------------------
    // 3. Switch Auto Capture ON/OFF while camera is active + DataStore default OFF
    // -------------------------------------------------------------------------
    @Test
    fun `3 toggling auto capture ON and OFF mid-session persists in DataStore and halts capture`() = runBlocking {
        // Default preference must be OFF
        val defaultSettings = preferencesManager.settingsFlow.first()
        assertFalse("Auto Capture default in DataStore must be OFF", defaultSettings.autoCaptureEnabled)

        val engine = DocumentScannerEngine(context = context, storageSpaceProvider = { 500L * 1024L * 1024L })
        val vm = ScannerEditorViewModel(repository, preferencesManager, engine)
        vm.startFreshSession()
        waitUntil { !vm.uiState.value.autoCaptureEnabled }
        assertFalse("Fresh scanner session must default to Auto Capture OFF", vm.uiState.value.autoCaptureEnabled)

        val triggerCount = AtomicInteger(0)
        val analyzer = DocumentStabilityAnalyzer(
            isAutoCaptureEnabled = { vm.uiState.value.autoCaptureEnabled },
            isCaptureBusy = { false },
            onStateChanged = {},
            onAutoTriggerCapture = { triggerCount.incrementAndGet() },
            requiredSteadyMs = 900L,
            minStableFrames = 3
        )

        val steadyDoc = createLuminanceDocumentFrame()
        var now = 2000L

        // Toggle ON while camera active
        vm.setAutoCaptureEnabled(true)
        waitUntil { runBlocking { preferencesManager.settingsFlow.first().autoCaptureEnabled } }
        assertTrue(vm.uiState.value.autoCaptureEnabled)

        // Feed 2 frames (mid-countdown, not yet triggered)
        analyzer.processFrame(steadyDoc, 160, 120, now); now += 250L
        val midState = analyzer.processFrame(steadyDoc, 160, 120, now); now += 250L
        assertTrue(midState.documentDetected)
        assertEquals(0, triggerCount.get())

        // Switch OFF mid-countdown -> immediately cancels & persists OFF
        vm.toggleAutoCapture()
        waitUntil { runBlocking { !preferencesManager.settingsFlow.first().autoCaptureEnabled } }
        assertFalse(vm.uiState.value.autoCaptureEnabled)

        repeat(6) {
            val offState = analyzer.processFrame(steadyDoc, 160, 120, now)
            assertFalse(offState.documentDetected)
            now += 250L
        }
        assertEquals("Switching OFF mid-countdown must prevent capture", 0, triggerCount.get())

        // Switch back ON -> captures cleanly
        vm.toggleAutoCapture()
        waitUntil { runBlocking { preferencesManager.settingsFlow.first().autoCaptureEnabled } }
        repeat(6) {
            analyzer.processFrame(steadyDoc, 160, 120, now)
            now += 250L
        }
        assertEquals("Re-enabling Auto Capture must resume and capture cleanly", 1, triggerCount.get())

        // Restore clean default OFF
        vm.setAutoCaptureEnabled(false)
        waitUntil { runBlocking { !preferencesManager.settingsFlow.first().autoCaptureEnabled } }
    }

    // -------------------------------------------------------------------------
    // 4. Independent 4-corner & 4-edge adjustment, bounds clamping, zoom/pan mapping
    // -------------------------------------------------------------------------
    @Test
    fun `4 independent corner and edge dragging clamps bounds preserves convexity and maps zoom pan accurately`() {
        var quad = CropQuad(
            topLeft = PointF(0.15f, 0.15f),
            topRight = PointF(0.85f, 0.15f),
            bottomRight = PointF(0.85f, 0.85f),
            bottomLeft = PointF(0.15f, 0.85f)
        )

        // Move each of the 4 corners independently
        val q0 = CropGeometry.moveCorner(quad, 0, 0.22f, 0.18f)
        assertEquals(0.22f, q0.topLeft.x, 1e-3f)
        assertEquals(0.18f, q0.topLeft.y, 1e-3f)
        assertEquals(quad.topRight, q0.topRight)
        assertEquals(quad.bottomRight, q0.bottomRight)
        assertEquals(quad.bottomLeft, q0.bottomLeft)

        val q1 = CropGeometry.moveCorner(q0, 1, 0.90f, 0.12f)
        assertEquals(0.90f, q1.topRight.x, 1e-3f)
        assertEquals(0.12f, q1.topRight.y, 1e-3f)
        assertEquals(q0.topLeft, q1.topLeft)

        val q2 = CropGeometry.moveCorner(q1, 2, 0.80f, 0.92f)
        assertEquals(0.80f, q2.bottomRight.x, 1e-3f)
        assertEquals(0.92f, q2.bottomRight.y, 1e-3f)
        assertEquals(q1.bottomLeft, q2.bottomLeft)

        val q3 = CropGeometry.moveCorner(q2, 3, 0.10f, 0.88f)
        assertEquals(0.10f, q3.bottomLeft.x, 1e-3f)
        assertEquals(0.88f, q3.bottomLeft.y, 1e-3f)
        assertTrue(CropGeometry.isValidConvexQuad(q3))

        // Out-of-bounds drag must clamp strictly inside [0f, 1f]
        val clamped = CropGeometry.moveCorner(q3, 0, -0.5f, -0.3f)
        assertEquals(0f, clamped.topLeft.x, 1e-4f)
        assertEquals(0f, clamped.topLeft.y, 1e-4f)

        // Attempting to cross TL past BR must preserve convexity and never invert
        val crossedAttempt = CropGeometry.moveCorner(quad, 0, 0.95f, 0.95f)
        assertTrue("Crossed drag must remain a valid convex quad", CropGeometry.isValidConvexQuad(crossedAttempt))

        // Adjust all 4 edges independently (Top, Right, Bottom, Left)
        val topMoved = CropGeometry.moveEdge(quad, 0, 0f, 0.05f)
        assertEquals(0.20f, topMoved.topLeft.y, 1e-3f)
        assertEquals(0.20f, topMoved.topRight.y, 1e-3f)
        assertEquals(0.85f, topMoved.bottomLeft.y, 1e-3f)

        val rightMoved = CropGeometry.moveEdge(quad, 1, -0.05f, 0f)
        assertEquals(0.80f, rightMoved.topRight.x, 1e-3f)
        assertEquals(0.80f, rightMoved.bottomRight.x, 1e-3f)

        val bottomMoved = CropGeometry.moveEdge(quad, 2, 0f, -0.05f)
        assertEquals(0.80f, bottomMoved.bottomRight.y, 1e-3f)
        assertEquals(0.80f, bottomMoved.bottomLeft.y, 1e-3f)

        val leftMoved = CropGeometry.moveEdge(quad, 3, 0.05f, 0f)
        assertEquals(0.20f, leftMoved.bottomLeft.x, 1e-3f)
        assertEquals(0.20f, leftMoved.topLeft.x, 1e-3f)

        // Exact screen <-> normalized coordinate round-trip under zoom & pan with letterboxed image
        val transform = CropDisplayTransform(
            containerWidth = 1080f,
            containerHeight = 1600f,
            imageWidth = 3000f,
            imageHeight = 2000f, // landscape image inside portrait container (letterboxed top/bottom)
            zoomScale = 2.4f,
            panX = -145f,
            panY = 82f
        )
        val testPoints = listOf(PointF(0f, 0f), PointF(0.27f, 0.63f), PointF(0.88f, 0.14f), PointF(1f, 1f))
        for (pt in testPoints) {
            val screen = transform.normalizedToScreen(pt)
            val recovered = transform.screenToNormalized(screen, clampToUnit = false)
            assertEquals("X round-trip mismatch at zoom/pan", pt.x, recovered.x, 1e-4f)
            assertEquals("Y round-trip mismatch at zoom/pan", pt.y, recovered.y, 1e-4f)
        }
    }

    // -------------------------------------------------------------------------
    // 5. Detect & crop a tilted document (~18 degrees)
    // -------------------------------------------------------------------------
    @Test
    fun `5 tilted document boundary detection and perspective crop deskews cleanly`() = runBlocking {
        val w = 700
        val h = 900
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(25, 28, 34)) // Dark desk

        // Draw white document rotated 18 degrees around center
        canvas.save()
        canvas.rotate(18f, w / 2f, h / 2f)
        val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(242, 242, 238) }
        canvas.drawRect(w * 0.22f, h * 0.18f, w * 0.78f, h * 0.82f, paperPaint)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(25, 30, 40) }
        for (row in 0..4) {
            val y = h * (0.30f + row * 0.08f)
            canvas.drawRect(w * 0.28f, y, w * 0.72f, y + 12f, textPaint)
        }
        canvas.restore()

        val tiltedFile = File(tempDir, "tilted_doc.jpg")
        imageProcessor.saveBitmap(bmp, tiltedFile, ExportImageFormat.JPG, 95)
        bmp.recycle()

        val detected = imageProcessor.detectDocumentQuad(tiltedFile.absolutePath)
        assertFalse("Tilted document quad should not be full frame", detected.isFullFrame())
        assertTrue("Detected tilted quad must be strictly convex", CropGeometry.isValidConvexQuad(detected))
        // Because document is tilted 18° CW, topRight.y must be noticeably lower than topLeft.y
        assertTrue(
            "Tilted top edge should follow slope (tl.y=${detected.topLeft.y}, tr.y=${detected.topRight.y})",
            detected.topRight.y > detected.topLeft.y + 0.04f
        )

        val croppedFile = File(tempDir, "tilted_cropped.jpg")
        val ok = imageProcessor.applyPerspectiveCropAndRotate(
            sourcePath = tiltedFile.absolutePath,
            outputPath = croppedFile.absolutePath,
            quad = detected,
            rotationDegrees = 0
        )
        assertTrue("Tilted perspective crop must succeed", ok)

        val out = BitmapFactory.decodeFile(croppedFile.absolutePath)
        assertNotNull(out)
        // Verify all 4 interior corners of cropped output are bright paper (desk removed!)
        val insetX = (out.width * 0.08f).toInt()
        val insetY = (out.height * 0.08f).toInt()
        val sampleCoords = listOf(
            insetX to insetY,
            out.width - insetX to insetY,
            out.width - insetX to out.height - insetY,
            insetX to out.height - insetY
        )
        for ((sx, sy) in sampleCoords) {
            val c = out.getPixel(sx, sy)
            val lum = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
            assertTrue("Cropped tilted corner ($sx,$sy) should be paper, not dark desk (lum=$lum)", lum > 170)
        }
        out.recycle()
    }

    // -------------------------------------------------------------------------
    // 6. Crop documents in both Portrait and Landscape orientations
    // -------------------------------------------------------------------------
    @Test
    fun `6 crop documents in portrait and landscape preserves orientation and resolution`() = runBlocking {
        fun buildSheetFile(name: String, width: Int, height: Int): File {
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(28, 32, 40))
            val paper = Paint().apply { color = Color.rgb(245, 245, 242) }
            canvas.drawRect(width * 0.12f, height * 0.12f, width * 0.88f, height * 0.88f, paper)
            val file = File(tempDir, name)
            imageProcessor.saveBitmap(bmp, file, ExportImageFormat.JPG, 95)
            bmp.recycle()
            return file
        }

        val portraitFile = buildSheetFile("portrait_doc.jpg", width = 600, height = 900)
        val portraitQuad = imageProcessor.detectDocumentQuad(portraitFile.absolutePath)
        val portraitOutFile = File(tempDir, "portrait_cropped.jpg")
        assertTrue(imageProcessor.applyPerspectiveCropAndRotate(portraitFile.absolutePath, portraitOutFile.absolutePath, portraitQuad, 0))
        val portraitOut = BitmapFactory.decodeFile(portraitOutFile.absolutePath)
        assertTrue("Portrait cropped doc must remain taller than wide (${portraitOut.width}x${portraitOut.height})", portraitOut.height > portraitOut.width)
        assertTrue("Portrait crop must preserve native pixel scale", portraitOut.height in 600..760)
        portraitOut.recycle()

        val landscapeFile = buildSheetFile("landscape_doc.jpg", width = 900, height = 600)
        val landscapeQuad = imageProcessor.detectDocumentQuad(landscapeFile.absolutePath)
        val landscapeOutFile = File(tempDir, "landscape_cropped.jpg")
        assertTrue(imageProcessor.applyPerspectiveCropAndRotate(landscapeFile.absolutePath, landscapeOutFile.absolutePath, landscapeQuad, 0))
        val landscapeOut = BitmapFactory.decodeFile(landscapeOutFile.absolutePath)
        assertTrue("Landscape cropped doc must remain wider than tall (${landscapeOut.width}x${landscapeOut.height})", landscapeOut.width > landscapeOut.height)
        assertTrue("Landscape crop must preserve native pixel scale", landscapeOut.width in 600..760)
        landscapeOut.recycle()
    }

    // -------------------------------------------------------------------------
    // 7. Perspective distortion correction (keystone trapezoid -> clean rectangle)
    // -------------------------------------------------------------------------
    @Test
    fun `7 perspective correction unwarps keystone trapezoid and aligns all four corner markers`() = runBlocking {
        val w = 800
        val h = 1000
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(20, 22, 28))

        // Trapezoid document (perspective foreshortening: narrow top, wide bottom)
        val quad = CropQuad(
            topLeft = PointF(0.24f, 0.15f),
            topRight = PointF(0.76f, 0.15f),
            bottomRight = PointF(0.90f, 0.85f),
            bottomLeft = PointF(0.10f, 0.85f)
        )
        val poly = Path().apply {
            moveTo(quad.topLeft.x * w, quad.topLeft.y * h)
            lineTo(quad.topRight.x * w, quad.topRight.y * h)
            lineTo(quad.bottomRight.x * w, quad.bottomRight.y * h)
            lineTo(quad.bottomLeft.x * w, quad.bottomLeft.y * h)
            close()
        }
        canvas.drawPath(poly, Paint().apply { color = Color.WHITE })

        // Paint distinct colored markers right inside each corner of the trapezoid
        fun drawMarker(pt: PointF, towardCenterX: Float, towardCenterY: Float, color: Int) {
            val mx = (pt.x + towardCenterX) * w
            val my = (pt.y + towardCenterY) * h
            canvas.drawCircle(mx, my, 44f, Paint().apply { this.color = color })
        }
        drawMarker(quad.topLeft, +0.05f, +0.05f, Color.RED)
        drawMarker(quad.topRight, -0.05f, +0.05f, Color.GREEN)
        drawMarker(quad.bottomRight, -0.05f, -0.05f, Color.BLUE)
        drawMarker(quad.bottomLeft, +0.05f, -0.05f, Color.YELLOW)

        val trapFile = File(tempDir, "trapezoid.jpg")
        imageProcessor.saveBitmap(bmp, trapFile, ExportImageFormat.JPG, 96)

        // Verify live preview helper also succeeds
        val livePreview = imageProcessor.renderPerspectivePreview(bmp, quad, maxPreviewDim = 400)
        assertNotNull("Live cropped preview must render cleanly", livePreview)
        livePreview!!.recycle()
        bmp.recycle()

        // Apply full-resolution perspective crop
        val outFile = File(tempDir, "trapezoid_corrected.jpg")
        assertTrue(imageProcessor.applyPerspectiveCropAndRotate(trapFile.absolutePath, outFile.absolutePath, quad, 0))

        val out = BitmapFactory.decodeFile(outFile.absolutePath)
        assertNotNull(out)
        val dx = (out.width * 0.08f).toInt()
        val dy = (out.height * 0.08f).toInt()

        val pTL = out.getPixel(dx, dy)
        val pTR = out.getPixel(out.width - dx, dy)
        val pBR = out.getPixel(out.width - dx, out.height - dy)
        val pBL = out.getPixel(dx, out.height - dy)

        assertTrue("Top-Left must be RED (r=${Color.red(pTL)}, g=${Color.green(pTL)}, b=${Color.blue(pTL)})", Color.red(pTL) > 180 && Color.green(pTL) < 90)
        assertTrue("Top-Right must be GREEN (r=${Color.red(pTR)}, g=${Color.green(pTR)}, b=${Color.blue(pTR)})", Color.green(pTR) > 180 && Color.red(pTR) < 90)
        assertTrue("Bottom-Right must be BLUE (r=${Color.red(pBR)}, g=${Color.green(pBR)}, b=${Color.blue(pBR)})", Color.blue(pBR) > 180 && Color.red(pBR) < 90)
        assertTrue("Bottom-Left must be YELLOW (r=${Color.red(pBL)}, g=${Color.green(pBL)}, b=${Color.blue(pBL)})", Color.red(pBL) > 180 && Color.green(pBL) > 180 && Color.blue(pBL) < 90)
        out.recycle()
    }

    // -------------------------------------------------------------------------
    // 8. Rotate + Crop without coordinate errors (90°, 180°, 270° & quad sync)
    // -------------------------------------------------------------------------
    @Test
    fun `8 rotate and crop maps exact rotated coordinates without distortion or mismatch`() = runBlocking {
        // 4 distinct color quadrants: TL=RED, TR=GREEN, BR=BLUE, BL=YELLOW
        val w = 600
        val h = 800
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawRect(0f, 0f, w / 2f, h / 2f, Paint().apply { color = Color.RED })
        canvas.drawRect(w / 2f, 0f, w.toFloat(), h / 2f, Paint().apply { color = Color.GREEN })
        canvas.drawRect(w / 2f, h / 2f, w.toFloat(), h.toFloat(), Paint().apply { color = Color.BLUE })
        canvas.drawRect(0f, h / 2f, w / 2f, h.toFloat(), Paint().apply { color = Color.YELLOW })

        val srcFile = File(tempDir, "quadrants.jpg")
        imageProcessor.saveBitmap(bmp, srcFile, ExportImageFormat.JPG, 96)
        bmp.recycle()

        // Verify 4x90 CW rotation returns exact original quad
        val origQuad = CropQuad(
            topLeft = PointF(0.10f, 0.15f),
            topRight = PointF(0.45f, 0.15f),
            bottomRight = PointF(0.45f, 0.45f),
            bottomLeft = PointF(0.10f, 0.45f)
        )
        var rotatedQuad = origQuad
        repeat(4) { rotatedQuad = CropGeometry.rotateQuad90(rotatedQuad, clockwise = true) }
        assertEquals(origQuad.topLeft.x, rotatedQuad.topLeft.x, 1e-4f)
        assertEquals(origQuad.topLeft.y, rotatedQuad.topLeft.y, 1e-4f)
        assertEquals(origQuad.bottomRight.x, rotatedQuad.bottomRight.x, 1e-4f)
        assertEquals(origQuad.bottomRight.y, rotatedQuad.bottomRight.y, 1e-4f)

        // Scenario A: User selects Top-Left quadrant (RED), then rotates page 90° CW via ViewModel
        // After rotating 90° CW, the selected RED region MUST still crop RED!
        val engine = DocumentScannerEngine(context = context, storageSpaceProvider = { 500L * 1024L * 1024L })
        val vm = ScannerEditorViewModel(repository, preferencesManager, engine)
        vm.startFreshSession()
        vm.addCapturedFile(srcFile)
        waitUntil { vm.uiState.value.pages.size == 1 }

        val topLeftRedQuad = CropQuad(
            topLeft = PointF(0.05f, 0.05f),
            topRight = PointF(0.45f, 0.05f),
            bottomRight = PointF(0.45f, 0.45f),
            bottomLeft = PointF(0.05f, 0.45f)
        )
        vm.updateActiveCropQuad(topLeftRedQuad)
        vm.rotateActivePage90(clockwise = true) // rotationDegrees = 90, quad synced to TR!

        val pageAfterRot = vm.uiState.value.activePage!!
        assertEquals(90, pageAfterRot.rotationDegrees)

        val outRedFile = File(tempDir, "rotated_synced_red.jpg")
        assertTrue(
            imageProcessor.applyPerspectiveCropAndRotate(
                sourcePath = pageAfterRot.rawImagePath,
                outputPath = outRedFile.absolutePath,
                quad = pageAfterRot.cropQuad,
                rotationDegrees = pageAfterRot.rotationDegrees
            )
        )
        val outRed = BitmapFactory.decodeFile(outRedFile.absolutePath)
        val centerRed = outRed.getPixel(outRed.width / 2, outRed.height / 2)
        assertTrue(
            "Rotating after selecting RED quadrant must still crop RED (r=${Color.red(centerRed)}, g=${Color.green(centerRed)}, b=${Color.blue(centerRed)})",
            Color.red(centerRed) > 180 && Color.green(centerRed) < 80 && Color.blue(centerRed) < 80
        )
        outRed.recycle()

        // Scenario B: On the already 90°-CW-rotated image, user now drags crop to Top-Left of the rotated preview
        // (After 90° CW rotation, original Bottom-Left YELLOW sits at the new Top-Left!)
        vm.updateActiveCropQuad(topLeftRedQuad) // Top-left in the 90°-rotated view
        val pageRotManual = vm.uiState.value.activePage!!
        val outYellowFile = File(tempDir, "rotated_manual_yellow.jpg")
        assertTrue(
            imageProcessor.applyPerspectiveCropAndRotate(
                sourcePath = pageRotManual.rawImagePath,
                outputPath = outYellowFile.absolutePath,
                quad = pageRotManual.cropQuad,
                rotationDegrees = pageRotManual.rotationDegrees
            )
        )
        val outYellow = BitmapFactory.decodeFile(outYellowFile.absolutePath)
        val centerYellow = outYellow.getPixel(outYellow.width / 2, outYellow.height / 2)
        assertTrue(
            "Top-left crop on 90°-CW rotated image must yield YELLOW (r=${Color.red(centerYellow)}, g=${Color.green(centerYellow)}, b=${Color.blue(centerYellow)})",
            Color.red(centerYellow) > 180 && Color.green(centerYellow) > 180 && Color.blue(centerYellow) < 80
        )
        outYellow.recycle()
    }

    // -------------------------------------------------------------------------
    // 9 & 10. Multi-page scan workflow + Crop + Enhance + Export PDF & verify pages
    // -------------------------------------------------------------------------
    @Test
    fun `9 and 10 multi page scan crop enhance and PDF export generates valid multi-page PDF with real content`() = runBlocking {
        fun createDoc(name: String, w: Int, h: Int, stampColor: Int): File {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(24, 28, 36))
            c.drawRect(w * 0.14f, h * 0.12f, w * 0.86f, h * 0.88f, Paint().apply { color = Color.rgb(244, 244, 240) })
            c.drawCircle(w * 0.5f, h * 0.5f, 60f, Paint().apply { color = stampColor })
            val f = File(tempDir, name)
            imageProcessor.saveBitmap(bmp, f, ExportImageFormat.JPG, 95)
            bmp.recycle()
            return f
        }

        val p1 = createDoc("mp_1.jpg", 640, 880, Color.rgb(30, 90, 220))
        val p2 = createDoc("mp_2.jpg", 880, 640, Color.rgb(20, 160, 90))
        val p3 = createDoc("mp_3.jpg", 640, 880, Color.rgb(210, 50, 70))

        val engine = DocumentScannerEngine(context = context, storageSpaceProvider = { 500L * 1024L * 1024L })
        val vm = ScannerEditorViewModel(repository, preferencesManager, engine)
        vm.startFreshSession()
        vm.updateDocumentTitle("MultiPage_Crop_Audit")
        vm.updatePageSize(PageSizeOption.A4)
        vm.updatePdfQuality(PdfQuality.HIGH)

        // Add 3 scanned pages
        vm.addCapturedFile(p1); waitUntil { vm.uiState.value.pages.size == 1 }
        vm.addCapturedFile(p2); waitUntil { vm.uiState.value.pages.size == 2 }
        vm.addCapturedFile(p3); waitUntil { vm.uiState.value.pages.size == 3 }
        assertEquals(3, vm.uiState.value.pages.size)

        // Customize crop & rotate on page 2
        vm.selectPage(1)
        vm.rotateActivePage90(clockwise = true)

        // Apply Crop & Perspective Correction to all 3 pages (generates genuinely cropped files on disk)
        var cropDone = false
        vm.applyCropForAllPagesAndContinue { cropDone = true }
        waitUntil { cropDone }
        assertTrue("Apply crop must finish cleanly", cropDone)

        vm.uiState.value.pages.forEachIndexed { idx, page ->
            assertNotNull("Page ${idx + 1} must have a generated croppedImagePath", page.croppedImagePath)
            assertNotEquals("Cropped file must be a genuinely new file, not raw capture", page.rawImagePath, page.croppedImagePath)
            val croppedFile = File(page.croppedImagePath!!)
            assertTrue("Cropped file for page ${idx + 1} must exist and be non-empty", croppedFile.exists() && croppedFile.length() > 500L)
        }

        // Apply filters on pages
        vm.selectPage(0)
        vm.applyFilterToActivePage(ScanFilter.ENHANCED)
        waitUntil { !vm.uiState.value.isProcessing }
        vm.selectPage(2)
        vm.applyFilterToActivePage(ScanFilter.BLACK_AND_WHITE)
        waitUntil { !vm.uiState.value.isProcessing }

        // Save final multi-page PDF
        var savedDocId: Long? = null
        vm.saveDocumentAsPdf { id -> savedDocId = id }
        waitUntil { savedDocId != null }
        assertNotNull("PDF must be saved successfully", savedDocId)

        val persisted = repository.getDocumentWithPages(savedDocId!!)
        assertNotNull(persisted)
        assertEquals(3, persisted!!.document.pageCount)
        assertEquals(3, persisted.orderedPages.size)

        val pdfFile = File(persisted.document.pdfPath)
        assertTrue("Final exported PDF must exist", pdfFile.exists())
        assertTrue("Final exported PDF must have real content (> 2KB)", pdfFile.length() > 2048L)

        val pdfContent = String(pdfFile.readBytes(), Charsets.ISO_8859_1)
        assertTrue("Exported file must have valid %PDF header", pdfContent.startsWith("%PDF"))
        assertTrue("Exported PDF must contain 3 pages (/Count 3)", pdfContent.contains("/Count 3"))
        val imageStreamCount = Regex("/Subtype /Image").findAll(pdfContent).count()
        assertEquals("Exported PDF must embed 3 actual page image streams", 3, imageStreamCount)
    }
}
