package com.example.ui.viewmodel

import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.data.local.DocumentWithPages
import com.example.data.local.FolderEntity
import com.example.data.model.ExportImageFormat
import com.example.data.repository.DocumentRepository
import com.example.engine.FileShareHelper
import com.example.engine.PdfInspectionResult
import com.example.engine.PdfManagementEngine
import com.example.engine.PdfOpResult
import com.example.engine.SafFolderStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class PdfPreviewUiState(
    val documentWithPages: DocumentWithPages? = null,
    val totalPdfPages: Int = 0,
    val isLoading: Boolean = true,
    val isBusy: Boolean = false,
    val busyMessage: String = "",
    val busyProgress: Float? = null,
    // Reader inspection & password state
    val requiresPassword: Boolean = false,
    val passwordError: String? = null,
    val pdfErrorTitle: String? = null,
    val pdfErrorDetail: String? = null,
    val renderedPageVersion: Int = 0,
    // OCR & Exports
    val extractedOcrText: String? = null,
    val showOcrSheet: Boolean = false,
    val exportedFiles: List<File> = emptyList(),
    val exportedFormat: ExportImageFormat = ExportImageFormat.JPG,
    val message: String? = null
)

class PdfPreviewViewModel(
    private val documentId: Long,
    private val repository: DocumentRepository,
    private val pdfManagementEngine: PdfManagementEngine,
    private val safFolderStorage: SafFolderStorage
) : ViewModel() {

    private val _uiState = MutableStateFlow(PdfPreviewUiState())
    val uiState: StateFlow<PdfPreviewUiState> = _uiState.asStateFlow()

    val folders: StateFlow<List<FolderEntity>> = repository.observeAllFolders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var unlockedPassword: String = ""
    private var lastInspectedPath: String = ""

    // Memory-managed LRU page bitmap cache (~18 MB cap) for smooth large-PDF reading without OOM
    private val pageBitmapCache = object : LruCache<Int, Bitmap>(18 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val renderingPages = mutableSetOf<Int>()

    init {
        viewModelScope.launch {
            repository.observeDocumentWithPages(documentId).collect { doc ->
                _uiState.update { it.copy(documentWithPages = doc, isLoading = false) }
                val pdfPath = doc?.document?.pdfPath.orEmpty()
                if (pdfPath.isNotBlank() && pdfPath != lastInspectedPath) {
                    lastInspectedPath = pdfPath
                    inspectAndPreparePdf(File(pdfPath), unlockedPassword)
                }
            }
        }
    }

    private suspend fun inspectAndPreparePdf(pdfFile: File, password: String) {
        pageBitmapCache.evictAll()
        renderingPages.clear()
        when (val result = pdfManagementEngine.inspectPdf(pdfFile, password)) {
            is PdfInspectionResult.Valid -> {
                _uiState.update {
                    it.copy(
                        totalPdfPages = result.pageCount,
                        requiresPassword = false,
                        passwordError = null,
                        pdfErrorTitle = null,
                        pdfErrorDetail = null,
                        renderedPageVersion = it.renderedPageVersion + 1
                    )
                }
                requestPageRender(0)
            }
            PdfInspectionResult.EncryptedNeedsPassword -> {
                _uiState.update {
                    it.copy(
                        requiresPassword = true,
                        passwordError = if (password.isNotEmpty()) "Incorrect password. Please try again." else null,
                        pdfErrorTitle = null,
                        pdfErrorDetail = null
                    )
                }
            }
            is PdfInspectionResult.Corrupted -> {
                _uiState.update {
                    it.copy(
                        requiresPassword = false,
                        pdfErrorTitle = "Corrupted PDF",
                        pdfErrorDetail = result.reason
                    )
                }
            }
            is PdfInspectionResult.InvalidFormat -> {
                _uiState.update {
                    it.copy(
                        requiresPassword = false,
                        pdfErrorTitle = "Invalid PDF File",
                        pdfErrorDetail = result.reason
                    )
                }
            }
            PdfInspectionResult.FileNotFound -> {
                _uiState.update {
                    it.copy(
                        requiresPassword = false,
                        pdfErrorTitle = "File Not Found",
                        pdfErrorDetail = "The PDF file could not be located on device storage."
                    )
                }
            }
        }
    }

    fun submitPdfPassword(password: String) {
        val pdfPath = _uiState.value.documentWithPages?.document?.pdfPath ?: return
        unlockedPassword = password
        viewModelScope.launch {
            inspectAndPreparePdf(File(pdfPath), password)
        }
    }

    fun getCachedPageBitmap(pageIndex: Int): Bitmap? {
        val bmp = pageBitmapCache.get(pageIndex)
        return if (bmp != null && !bmp.isRecycled) bmp else null
    }

    fun requestPageRender(pageIndex: Int) {
        val doc = _uiState.value.documentWithPages ?: return
        val total = _uiState.value.totalPdfPages
        if (pageIndex !in 0 until total) return
        if (getCachedPageBitmap(pageIndex) != null || !renderingPages.add(pageIndex)) return

        val pdfFile = File(doc.document.pdfPath)
        val pass = unlockedPassword
        viewModelScope.launch {
            try {
                val rendered = pdfManagementEngine.renderPageBitmap(
                    sourceFile = pdfFile,
                    pageIndex = pageIndex,
                    targetWidth = 1280,
                    password = pass
                )
                if (rendered != null) {
                    pageBitmapCache.put(pageIndex, rendered)
                    _uiState.update { it.copy(renderedPageVersion = it.renderedPageVersion + 1) }
                }
            } finally {
                renderingPages.remove(pageIndex)
            }
        }
    }

    fun savePdfCopyToUri(destinationUri: Uri) {
        val doc = _uiState.value.documentWithPages ?: return
        val pdfFile = File(doc.document.pdfPath)
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyMessage = "Saving PDF copy…", busyProgress = null) }
            val result = safFolderStorage.saveFileToUri(pdfFile, destinationUri)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    message = result.fold(
                        onSuccess = { bytes -> "Saved copy (${FileShareHelper.formatFileSize(bytes)})" },
                        onFailure = { err -> "Save failed: ${err.localizedMessage ?: "Unable to write file"}" }
                    )
                )
            }
        }
    }

    fun renameDocument(newTitle: String) {
        viewModelScope.launch {
            repository.renameDocument(documentId, newTitle)
            _uiState.update { it.copy(message = "Document renamed") }
        }
    }

    fun moveToFolder(folderId: Long?) {
        viewModelScope.launch {
            repository.moveDocumentToFolder(documentId, folderId)
            _uiState.update { it.copy(message = if (folderId == null) "Removed from folder" else "Moved to folder") }
        }
    }

    fun deleteDocument(onDeleted: () -> Unit) {
        viewModelScope.launch {
            repository.deleteDocument(documentId)
            onDeleted()
        }
    }

    fun runOcrOnPage(pageIndex: Int) {
        val doc = _uiState.value.documentWithPages ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyMessage = "Recognizing text with ML Kit…", busyProgress = null) }
            val bmp = getCachedPageBitmap(pageIndex)
                ?: pdfManagementEngine.renderPageBitmap(File(doc.document.pdfPath), pageIndex, 1600, unlockedPassword)
            if (bmp == null) {
                _uiState.update { it.copy(isBusy = false, message = "Could not render page for OCR") }
                return@launch
            }
            val shouldRecycle = getCachedPageBitmap(pageIndex) !== bmp
            val res = repository.ocrEngine.extractTextFromBitmap(bmp)
            if (shouldRecycle) bmp.recycle()
            res.onSuccess { ocr ->
                if (ocr.fullText.isNotBlank()) {
                    val combinedOcr = if (doc.document.ocrText.isBlank()) {
                        ocr.fullText
                    } else if (!doc.document.ocrText.contains(ocr.fullText)) {
                        "${doc.document.ocrText}\n\n${ocr.fullText}"
                    } else {
                        doc.document.ocrText
                    }
                    repository.updateDocumentOcrText(documentId, combinedOcr)
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        extractedOcrText = ocr.fullText.ifBlank { "No text detected on this page." },
                        showOcrSheet = true
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isBusy = false, message = "OCR error: ${err.localizedMessage ?: "Unknown error"}")
                }
            }
        }
    }

    fun dismissOcrSheet() {
        _uiState.update { it.copy(showOcrSheet = false) }
    }

    fun exportAsImages(format: ExportImageFormat, onExported: (List<File>, ExportImageFormat) -> Unit) {
        val doc = _uiState.value.documentWithPages ?: return
        val srcFile = File(doc.document.pdfPath)
        val outDir = File(repository.exportsRootDir, "export_${documentId}_${System.currentTimeMillis()}")
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyMessage = "Exporting ${format.extension.uppercase()} pages…", busyProgress = 0f) }
            when (
                val res = pdfManagementEngine.exportPdfToImages(
                    sourceFile = srcFile,
                    outputDir = outDir,
                    baseName = doc.document.title,
                    format = format,
                    password = unlockedPassword,
                    onProgress = { p ->
                        _uiState.update { it.copy(busyMessage = p.label, busyProgress = p.fraction) }
                    }
                )
            ) {
                is PdfOpResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyProgress = null,
                            exportedFiles = res.data,
                            exportedFormat = format,
                            message = "Exported ${res.data.size} ${format.extension.uppercase()} file(s)"
                        )
                    }
                    onExported(res.data, format)
                }
                else -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyProgress = null,
                            message = "Image export failed"
                        )
                    }
                }
            }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(message = null) }
    }

    override fun onCleared() {
        super.onCleared()
        pageBitmapCache.evictAll()
    }

    companion object {
        fun factory(documentId: Long, container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return PdfPreviewViewModel(
                        documentId = documentId,
                        repository = container.documentRepository,
                        pdfManagementEngine = container.pdfManagementEngine,
                        safFolderStorage = container.safFolderStorage
                    ) as T
                }
            }
    }
}
