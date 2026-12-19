package com.example.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.data.local.PreferencesManager
import com.example.data.local.ScannedDocumentEntity
import com.example.data.model.CropQuad
import com.example.data.model.PdfExportSizePreset
import com.example.data.repository.DocumentRepository
import com.example.engine.CropGeometry
import com.example.engine.EditablePdfPage
import com.example.engine.ExistingPdfEditorEngine
import com.example.engine.FileShareHelper
import com.example.engine.PdfExportSizeEnforcer
import com.example.engine.PdfOpResult
import com.example.engine.PdfProgress
import com.example.engine.PdfSizeEnforcementResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

data class OversizedPdfWarning(
    val pendingFile: File,
    val actualBytes: Long,
    val limitBytes: Long,
    val pageCount: Int,
    val warningMessage: String,
    val isSaveAs: Boolean,
    val targetTitle: String
)

data class CroppingPageState(
    val pageIndex: Int,
    val imagePath: String,
    val quad: CropQuad,
    val rotationDegrees: Int
)

data class ExistingPdfEditorUiState(
    val documentId: Long = 0L,
    val originalTitle: String = "",
    val originalPdfPath: String = "",
    val pages: List<EditablePdfPage> = emptyList(),
    val insertPositionIndex: Int = 0,
    val maxExportSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
    val exportSizePreset: PdfExportSizePreset = PdfExportSizePreset.BALANCED,
    val isBusy: Boolean = false,
    val busyLabel: String = "",
    val busyProgress: Float? = null,
    val requiresPassword: Boolean = false,
    val passwordError: String? = null,
    val croppingPage: CroppingPageState? = null,
    val previewPageIndex: Int? = null,
    val replacingPageIndex: Int? = null,
    val oversizedWarning: OversizedPdfWarning? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

class ExistingPdfEditorViewModel(
    private val documentId: Long,
    private val repository: DocumentRepository,
    private val preferencesManager: PreferencesManager,
    private val editorEngine: ExistingPdfEditorEngine,
    private val sizeEnforcer: PdfExportSizeEnforcer
) : ViewModel() {

    private val _uiState = MutableStateFlow(ExistingPdfEditorUiState(documentId = documentId))
    val uiState: StateFlow<ExistingPdfEditorUiState> = _uiState.asStateFlow()

    val libraryDocuments: StateFlow<List<ScannedDocumentEntity>> =
        repository.observeAllDocuments()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var unlockedPassword: String = ""

    init {
        viewModelScope.launch {
            val settings = preferencesManager.settingsFlow.first()
            _uiState.update {
                it.copy(
                    exportSizePreset = settings.pdfExportSizePreset,
                    maxExportSizeBytes = settings.effectiveMaxPdfBytes
                )
            }
            loadInitialDocument()
        }
    }

    private fun updateProgress(p: PdfProgress) {
        _uiState.update { it.copy(busyLabel = p.label, busyProgress = p.fraction) }
    }

    fun loadInitialDocument(password: String = unlockedPassword) {
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(documentId)
            if (doc == null) {
                _uiState.update { it.copy(errorMessage = "Document not found.") }
                return@launch
            }
            val pdfFile = File(doc.pdfPath)
            _uiState.update {
                it.copy(
                    originalTitle = doc.title,
                    originalPdfPath = doc.pdfPath,
                    isBusy = true,
                    busyLabel = "Loading existing PDF pages…",
                    busyProgress = 0f,
                    requiresPassword = false,
                    passwordError = null
                )
            }
            when (
                val res = editorEngine.loadPagesFromPdf(
                    sourcePdf = pdfFile,
                    password = password,
                    cacheDir = repository.scanCacheDir,
                    sourceLabel = doc.title,
                    onProgress = ::updateProgress
                )
            ) {
                is PdfOpResult.Success -> {
                    unlockedPassword = password
                    _uiState.update {
                        it.copy(
                            pages = res.data,
                            insertPositionIndex = res.data.size,
                            isBusy = false,
                            busyProgress = null
                        )
                    }
                }
                is PdfOpResult.PasswordRequired -> {
                    _uiState.update {
                        it.copy(isBusy = false, busyProgress = null, requiresPassword = true, passwordError = null)
                    }
                }
                PdfOpResult.InvalidPassword -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyProgress = null,
                            requiresPassword = true,
                            passwordError = "Incorrect password. Try again."
                        )
                    }
                }
                is PdfOpResult.CorruptedPdf -> {
                    _uiState.update { it.copy(isBusy = false, busyProgress = null, errorMessage = res.message) }
                }
                is PdfOpResult.Error -> {
                    _uiState.update { it.copy(isBusy = false, busyProgress = null, errorMessage = res.message) }
                }
                is PdfOpResult.SizeLimitExceeded -> {
                    _uiState.update { it.copy(isBusy = false, busyProgress = null, errorMessage = res.warningMessage) }
                }
            }
        }
    }

    fun setInsertPosition(index: Int) {
        _uiState.update { state ->
            state.copy(insertPositionIndex = index.coerceIn(0, state.pages.size))
        }
    }

    fun setExportSizePreset(preset: PdfExportSizePreset, customBytes: Long? = null) {
        viewModelScope.launch {
            if (preset == PdfExportSizePreset.CUSTOM && customBytes != null) {
                preferencesManager.setCustomMaxPdfExportSizeBytes(customBytes)
            } else {
                preferencesManager.setPdfExportSizePreset(preset)
            }
            val effective = if (preset == PdfExportSizePreset.CUSTOM && customBytes != null) {
                customBytes.coerceIn(
                    PdfExportSizePreset.MIN_CUSTOM_PDF_EXPORT_BYTES,
                    PdfExportSizePreset.MAX_CUSTOM_PDF_EXPORT_BYTES
                )
            } else {
                preset.defaultLimitBytes
            }
            _uiState.update { it.copy(exportSizePreset = preset, maxExportSizeBytes = effective) }
        }
    }

    fun prepareCameraCaptureFile(): File {
        val dir = File(repository.scanCacheDir, "editor_camera").apply { mkdirs() }
        return File(dir, "cam_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(5)}.jpg")
    }

    fun insertCameraCapturedImage(file: File) {
        if (!file.exists() || file.length() <= 0L) return
        val replaceIdx = _uiState.value.replacingPageIndex
        if (replaceIdx != null) {
            replacePageWithImageFile(replaceIdx, file, "Camera Scan")
            return
        }
        val newPage = EditablePdfPage.FromImage(
            imagePath = file.absolutePath,
            previewPath = file.absolutePath,
            sourceLabel = "Camera Scan"
        )
        insertPagesAtPosition(listOf(newPage), "Camera page inserted")
    }

    fun insertGalleryImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val replaceIdx = _uiState.value.replacingPageIndex
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyLabel = "Importing ${uris.size} image(s)…", busyProgress = 0f) }
            val newPages = mutableListOf<EditablePdfPage.FromImage>()
            uris.forEachIndexed { idx, uri ->
                updateProgress(PdfProgress(idx, uris.size, "Loading image ${idx + 1} of ${uris.size}…"))
                val target = File(repository.scanCacheDir, "edit_img_${System.currentTimeMillis()}_$idx.jpg")
                if (repository.imageProcessor.copyUriToLocalFile(uri, target, 2400)) {
                    newPages.add(
                        EditablePdfPage.FromImage(
                            imagePath = target.absolutePath,
                            previewPath = target.absolutePath,
                            sourceLabel = "Gallery Image"
                        )
                    )
                }
            }
            _uiState.update { it.copy(isBusy = false, busyProgress = null) }
            if (newPages.isEmpty()) {
                _uiState.update { it.copy(statusMessage = "Could not load selected image(s)") }
                return@launch
            }
            if (replaceIdx != null && replaceIdx in _uiState.value.pages.indices) {
                replacePageWithImageFile(replaceIdx, File(newPages.first().imagePath), "Replaced Image")
            } else {
                insertPagesAtPosition(newPages, "Inserted ${newPages.size} image page(s)")
            }
        }
    }

    fun insertPagesFromExternalPdfUri(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyLabel = "Importing PDF pages…", busyProgress = 0f) }
            val tempPdf = File(repository.scanCacheDir, "insert_pdf_${System.currentTimeMillis()}.pdf")
            val copied = repository.pdfEngine.copyPdfUriToFile(uri, tempPdf)
            if (!copied) {
                _uiState.update { it.copy(isBusy = false, busyProgress = null, statusMessage = "Could not read selected PDF") }
                return@launch
            }
            importPagesFromPdfFile(tempPdf, "Imported PDF")
        }
    }

    fun insertPagesFromLibraryDocument(sourceDocId: Long) {
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(sourceDocId) ?: return@launch
            _uiState.update { it.copy(isBusy = true, busyLabel = "Loading pages from ${doc.title}…", busyProgress = 0f) }
            importPagesFromPdfFile(File(doc.pdfPath), doc.title)
        }
    }

    private suspend fun importPagesFromPdfFile(pdfFile: File, label: String) {
        when (
            val res = editorEngine.loadPagesFromPdf(
                sourcePdf = pdfFile,
                cacheDir = repository.scanCacheDir,
                sourceLabel = label,
                onProgress = ::updateProgress
            )
        ) {
            is PdfOpResult.Success -> {
                _uiState.update { it.copy(isBusy = false, busyProgress = null) }
                insertPagesAtPosition(res.data, "Inserted ${res.data.size} page(s) from $label")
            }
            else -> {
                val msg = when (res) {
                    is PdfOpResult.PasswordRequired -> "Selected PDF is password-protected."
                    is PdfOpResult.CorruptedPdf -> res.message
                    is PdfOpResult.Error -> res.message
                    else -> "Could not import pages from selected PDF."
                }
                _uiState.update { it.copy(isBusy = false, busyProgress = null, statusMessage = msg) }
            }
        }
    }

    private fun insertPagesAtPosition(newPages: List<EditablePdfPage>, message: String) {
        if (newPages.isEmpty()) return
        _uiState.update { state ->
            val pos = state.insertPositionIndex.coerceIn(0, state.pages.size)
            val updated = state.pages.toMutableList()
            updated.addAll(pos, newPages)
            state.copy(
                pages = updated,
                insertPositionIndex = (pos + newPages.size).coerceAtMost(updated.size),
                replacingPageIndex = null,
                statusMessage = "$message at position ${pos + 1}"
            )
        }
    }

    fun startReplacePage(index: Int) {
        _uiState.update { it.copy(replacingPageIndex = index) }
    }

    fun clearReplacePage() {
        _uiState.update { it.copy(replacingPageIndex = null) }
    }

    private fun replacePageWithImageFile(index: Int, file: File, label: String) {
        _uiState.update { state ->
            if (index !in state.pages.indices) return@update state.copy(replacingPageIndex = null)
            val list = state.pages.toMutableList()
            list[index] = EditablePdfPage.FromImage(
                imagePath = file.absolutePath,
                previewPath = file.absolutePath,
                sourceLabel = label
            )
            state.copy(
                pages = list,
                replacingPageIndex = null,
                statusMessage = "Page ${index + 1} replaced"
            )
        }
    }

    fun movePage(fromIndex: Int, toIndex: Int) {
        _uiState.update { state ->
            if (fromIndex !in state.pages.indices || toIndex !in state.pages.indices || fromIndex == toIndex) {
                return@update state
            }
            val list = state.pages.toMutableList()
            val item = list.removeAt(fromIndex)
            list.add(toIndex, item)
            state.copy(pages = list)
        }
    }

    fun rotatePage(index: Int, deltaDegrees: Int = 90) {
        _uiState.update { state ->
            if (index !in state.pages.indices) return@update state
            val list = state.pages.toMutableList()
            list[index] = list[index].withRotationDelta(deltaDegrees)
            state.copy(pages = list)
        }
    }

    fun duplicatePage(index: Int) {
        _uiState.update { state ->
            if (index !in state.pages.indices) return@update state
            val list = state.pages.toMutableList()
            val dup = list[index].duplicateWithNewId()
            list.add(index + 1, dup)
            state.copy(
                pages = list,
                insertPositionIndex = list.size,
                statusMessage = "Duplicated page ${index + 1}"
            )
        }
    }

    fun deletePage(index: Int) {
        _uiState.update { state ->
            if (state.pages.size <= 1) {
                return@update state.copy(statusMessage = "At least 1 page must remain in the PDF")
            }
            if (index !in state.pages.indices) return@update state
            val list = state.pages.toMutableList()
            list.removeAt(index)
            state.copy(
                pages = list,
                insertPositionIndex = state.insertPositionIndex.coerceAtMost(list.size),
                statusMessage = "Deleted page ${index + 1}"
            )
        }
    }

    fun openPagePreview(index: Int?) {
        _uiState.update { it.copy(previewPageIndex = index) }
    }

    fun openPageCrop(index: Int) {
        val page = _uiState.value.pages.getOrNull(index) ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyLabel = "Preparing high-res page for crop…", busyProgress = null) }
            val workDir = File(repository.scanCacheDir, "editor_crop_work")
            val hiRes = editorEngine.renderHighResPageForEditing(page, workDir)
            if (hiRes == null) {
                _uiState.update { it.copy(isBusy = false, statusMessage = "Could not load page for cropping") }
                return@launch
            }
            _uiState.update {
                it.copy(
                    isBusy = false,
                    croppingPage = CroppingPageState(
                        pageIndex = index,
                        imagePath = hiRes.absolutePath,
                        quad = page.cropQuad,
                        rotationDegrees = page.rotationDeltaDegrees
                    )
                )
            }
        }
    }

    fun updateCropQuad(quad: CropQuad) {
        val safe = CropGeometry.clampToUnitBounds(quad)
        if (!CropGeometry.isValidConvexQuad(safe)) return
        _uiState.update { state ->
            state.croppingPage?.let { cp ->
                state.copy(croppingPage = cp.copy(quad = safe))
            } ?: state
        }
    }

    fun rotateCroppingPage() {
        _uiState.update { state ->
            state.croppingPage?.let { cp ->
                state.copy(
                    croppingPage = cp.copy(
                        rotationDegrees = (cp.rotationDegrees + 90) % 360,
                        quad = CropGeometry.rotateQuad90(cp.quad, clockwise = true)
                    )
                )
            } ?: state
        }
    }

    fun resetCroppingQuad() {
        updateCropQuad(CropQuad.FULL)
    }

    fun cancelCropping() {
        _uiState.update { it.copy(croppingPage = null) }
    }

    fun applyCropping() {
        val cp = _uiState.value.croppingPage ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyLabel = "Applying page crop…", busyProgress = null) }
            val outFile = File(repository.scanCacheDir, "editor_cropped_${System.currentTimeMillis()}.jpg")
            val ok = repository.imageProcessor.applyPerspectiveCropAndRotate(
                sourcePath = cp.imagePath,
                outputPath = outFile.absolutePath,
                quad = cp.quad,
                rotationDegrees = cp.rotationDegrees,
                maxDimension = 2400
            )
            if (!ok || !outFile.exists()) {
                _uiState.update { it.copy(isBusy = false, statusMessage = "Could not crop page") }
                return@launch
            }
            _uiState.update { state ->
                val list = state.pages.toMutableList()
                if (cp.pageIndex in list.indices) {
                    list[cp.pageIndex] = EditablePdfPage.FromImage(
                        imagePath = outFile.absolutePath,
                        previewPath = outFile.absolutePath,
                        rotationDeltaDegrees = 0,
                        cropQuad = CropQuad.FULL,
                        sourceLabel = "Cropped Page"
                    )
                }
                state.copy(
                    pages = list,
                    croppingPage = null,
                    isBusy = false,
                    statusMessage = "Crop applied to page ${cp.pageIndex + 1}"
                )
            }
        }
    }

    /**
     * SAVE: safely updates the existing document in-place via atomic swap only after full
     * validation and strict export size check. Never loses existing pages on error.
     */
    fun saveInPlace(onSaved: (Long) -> Unit) {
        val state = _uiState.value
        if (state.pages.isEmpty()) return
        val targetPdf = File(state.originalPdfPath)
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyLabel = "Saving updated PDF safely…", busyProgress = 0f) }
            when (
                val res = editorEngine.commitEditedPdf(
                    pages = state.pages,
                    outputPdf = targetPdf,
                    maxSizeBytes = state.maxExportSizeBytes,
                    onProgress = ::updateProgress
                )
            ) {
                is PdfOpResult.Success -> {
                    repository.updateExistingDocumentAfterSave(
                        documentId = documentId,
                        updatedPdfFile = res.data,
                        newPageCount = state.pages.size
                    )
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyProgress = null,
                            statusMessage = "Saved safely (${FileShareHelper.formatFileSize(res.data.length())})"
                        )
                    }
                    onSaved(documentId)
                }
                is PdfOpResult.SizeLimitExceeded -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyProgress = null,
                            oversizedWarning = OversizedPdfWarning(
                                pendingFile = res.file,
                                actualBytes = res.actualBytes,
                                limitBytes = res.limitBytes,
                                pageCount = res.pageCount,
                                warningMessage = res.warningMessage,
                                isSaveAs = false,
                                targetTitle = state.originalTitle
                            )
                        )
                    }
                }
                else -> {
                    val msg = (res as? PdfOpResult.Error)?.message ?: "Failed to save PDF."
                    _uiState.update { it.copy(isBusy = false, busyProgress = null, errorMessage = msg) }
                }
            }
        }
    }

    /**
     * SAVE AS: writes a brand-new PDF document with [newTitle] and inserts it into Room,
     * preserving the original PDF file and metadata 100% untouched.
     */
    fun saveAsNewDocument(newTitle: String, onSavedNew: (Long) -> Unit) {
        val state = _uiState.value
        if (state.pages.isEmpty()) return
        val cleanTitle = newTitle.trim().ifBlank { "${state.originalTitle}_Edited" }
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyLabel = "Saving new PDF copy…", busyProgress = 0f) }
            val tempOut = File(repository.scanCacheDir, "saveas_${System.currentTimeMillis()}.pdf")
            when (
                val res = editorEngine.commitEditedPdf(
                    pages = state.pages,
                    outputPdf = tempOut,
                    maxSizeBytes = state.maxExportSizeBytes,
                    onProgress = ::updateProgress
                )
            ) {
                is PdfOpResult.Success -> {
                    val newId = repository.registerGeneratedPdfAsDocument(
                        generatedPdfFile = res.data,
                        title = cleanTitle,
                        pageCount = state.pages.size
                    )
                    tempOut.delete()
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyProgress = null,
                            statusMessage = if (newId != null) {
                                "Saved as \"$cleanTitle\" (${FileShareHelper.formatFileSize(res.data.length())})"
                            } else "Could not register new PDF"
                        )
                    }
                    if (newId != null) onSavedNew(newId)
                }
                is PdfOpResult.SizeLimitExceeded -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyProgress = null,
                            oversizedWarning = OversizedPdfWarning(
                                pendingFile = res.file,
                                actualBytes = res.actualBytes,
                                limitBytes = res.limitBytes,
                                pageCount = res.pageCount,
                                warningMessage = res.warningMessage,
                                isSaveAs = true,
                                targetTitle = cleanTitle
                            )
                        )
                    }
                }
                else -> {
                    val msg = (res as? PdfOpResult.Error)?.message ?: "Save As failed."
                    _uiState.update { it.copy(isBusy = false, busyProgress = null, errorMessage = msg) }
                }
            }
        }
    }

    /**
     * Explicit user action from Oversize Warning Dialog: apply aggressive extra compression to meet limit.
     */
    fun compressFurtherPendingOversized(onSaved: (Long) -> Unit) {
        val warn = _uiState.value.oversizedWarning ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, busyLabel = "Applying further compression…", busyProgress = 0f) }
            when (val res = sizeEnforcer.compressFurtherExplicitly(warn.pendingFile, warn.limitBytes, onProgress = ::updateProgress)) {
                is PdfSizeEnforcementResult.WithinLimit -> {
                    finalizePendingFile(res.file, warn, onSaved)
                }
                is PdfSizeEnforcementResult.ExceedsLimit -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            busyProgress = null,
                            oversizedWarning = warn.copy(
                                actualBytes = res.actualBytes,
                                warningMessage = res.warningMessage
                            )
                        )
                    }
                }
                is PdfSizeEnforcementResult.Failed -> {
                    _uiState.update { it.copy(isBusy = false, busyProgress = null, errorMessage = res.message) }
                }
            }
        }
    }

    private suspend fun finalizePendingFile(file: File, warn: OversizedPdfWarning, onSaved: (Long) -> Unit) {
        if (warn.isSaveAs) {
            val newId = repository.registerGeneratedPdfAsDocument(file, warn.targetTitle, warn.pageCount)
            file.delete()
            _uiState.update {
                it.copy(
                    isBusy = false,
                    busyProgress = null,
                    oversizedWarning = null,
                    statusMessage = "Saved \"${warn.targetTitle}\" (${FileShareHelper.formatFileSize(file.length())})"
                )
            }
            if (newId != null) onSaved(newId)
        } else {
            val target = File(_uiState.value.originalPdfPath)
            file.copyTo(target, overwrite = true)
            file.delete()
            repository.updateExistingDocumentAfterSave(documentId, target, warn.pageCount)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    busyProgress = null,
                    oversizedWarning = null,
                    statusMessage = "Saved safely (${FileShareHelper.formatFileSize(target.length())})"
                )
            }
            onSaved(documentId)
        }
    }

    fun dismissOversizedWarning() {
        _uiState.value.oversizedWarning?.pendingFile?.delete()
        _uiState.update { it.copy(oversizedWarning = null) }
    }

    fun clearNotices() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    companion object {
        fun factory(documentId: Long, container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ExistingPdfEditorViewModel(
                        documentId = documentId,
                        repository = container.documentRepository,
                        preferencesManager = container.preferencesManager,
                        editorEngine = container.existingPdfEditorEngine,
                        sizeEnforcer = container.pdfExportSizeEnforcer
                    ) as T
                }
            }
    }
}
