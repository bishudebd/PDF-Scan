package com.example

import android.app.Application
import com.example.data.local.AppDatabase
import com.example.data.local.PreferencesManager
import com.example.data.repository.DocumentRepository
import com.example.engine.DocumentScannerEngine
import com.example.engine.ExistingPdfEditorEngine
import com.example.engine.IdCardEngine
import com.example.engine.ImageProcessor
import com.example.engine.LocalBackupManager
import com.example.engine.OcrEngine
import com.example.engine.PdfEngine
import com.example.engine.PdfExportSizeEnforcer
import com.example.engine.PdfManagementEngine
import com.example.engine.PdfSplitEngine
import com.example.engine.SafFolderStorage

/**
 * Dependency container with lazy engine initialization so app cold-start stays instant (< 1s)
 * and heavy PDFBox / CameraX / ML Kit resources are only loaded when first needed.
 */
class AppContainer(private val application: Application) {
    val database: AppDatabase by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AppDatabase.getInstance(application)
    }
    val preferencesManager: PreferencesManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PreferencesManager(application)
    }
    val imageProcessor: ImageProcessor by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ImageProcessor(application)
    }
    val pdfExportSizeEnforcer: PdfExportSizeEnforcer by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PdfExportSizeEnforcer(application, imageProcessor)
    }
    val pdfEngine: PdfEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PdfEngine(application, imageProcessor, pdfExportSizeEnforcer)
    }
    val pdfManagementEngine: PdfManagementEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PdfManagementEngine(application, imageProcessor, pdfExportSizeEnforcer)
    }
    val pdfSplitEngine: PdfSplitEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PdfSplitEngine(application, pdfExportSizeEnforcer)
    }
    val existingPdfEditorEngine: ExistingPdfEditorEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ExistingPdfEditorEngine(application, imageProcessor, pdfManagementEngine, pdfExportSizeEnforcer)
    }
    val safFolderStorage: SafFolderStorage by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SafFolderStorage(application)
    }
    val ocrEngine: OcrEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OcrEngine(application)
    }
    val idCardEngine: IdCardEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        IdCardEngine(application, imageProcessor)
    }
    val scannerEngine: DocumentScannerEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DocumentScannerEngine(application)
    }
    val documentRepository: DocumentRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DocumentRepository(
            context = application,
            dao = database.documentDao(),
            imageProcessor = imageProcessor,
            pdfEngine = pdfEngine,
            ocrEngine = ocrEngine
        )
    }
    val backupManager: LocalBackupManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        LocalBackupManager(application, documentRepository)
    }
}

class PdfScanApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Zero blocking initialization at startup — PDFBox, ML Kit, CameraX & Room load lazily.
        container = AppContainer(this)
    }
}
