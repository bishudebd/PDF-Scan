package com.example.ui.viewmodel

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.data.local.PreferencesManager
import com.example.data.local.ScannedDocumentEntity
import com.example.data.model.ExportImageFormat
import com.example.data.model.PageSizeOption
import com.example.data.model.PdfExportSizePreset
import com.example.data.model.PdfQuality
import com.example.data.model.PdfSplitMode
import com.example.data.repository.DocumentRepository
import com.example.engine.CompressResult
import com.example.engine.FileShareHelper
import com.example.engine.OcrLanguageOption
import com.example.engine.OrganizedPageSpec
import com.example.engine.PdfExportSizeEnforcer
import com.example.engine.PdfHighlightSpec
import com.example.engine.PdfInspectionResult
import com.example.engine.PdfManagementEngine
import com.example.engine.PdfOpResult
import com.example.engine.PdfProgress
import com.example.engine.PdfProtectionOptions
import com.example.engine.PdfSizeEnforcementResult
import com.example.engine.PdfSourceInput
import com.example.engine.PdfSplitEngine
import com.example.engine.PdfTextAnnotationSpec
import com.example.engine.PrivacyGuard
import com.example.engine.SafFolderStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class ActivePdfTool(val routeKey: String, val title: String) {
    HUB("hub", "PDF Tools"),
    IMAGE_TO_PDF("image_to_pdf", "Image to PDF"),
    MERGE("merge", "Merge PDF"),
    SPLIT("split", "Split PDF"),
    COMPRESS("compress", "Compress PDF"),
    ORGANIZE_PAGES("organize_pages", "Rotate, Reorder & Delete"),
    ADD_TEXT("add_text", "Add Text to PDF"),
    HIGHLIGHT("highlight", "Highlight PDF"),
    SIGN("sign", "Sign PDF"),
    PROTECT_PDF("protect_pdf", "Protect PDF"),
    PDF_TO_IMAGES("pdf_to_images", "PDF to JPG"),
    OCR("ocr", "OCR Text Scanner");

    companion object {
        fun fromKey(key: String?): ActivePdfTool =
            entries.firstOrNull { it.routeKey == key } ?: HUB
    }
}

data class PageOrganizerItem(
    val id: String,
    val originalPageIndex: Int,
    val thumbnailPath: String,
    val extraRotationDegrees: Int = 0
)

data class PendingPasswordPrompt(
    val filePath: String,
    val displayName: String,
    val errorText: String? = null,
    val onUnlocked: (String) -> Unit
)

data class OversizedPdfPrompt(
    val stagedFile: File,
    val actualBytes: Long,
    val limitBytes: Long,
    val pageCount: Int,
    val outputTitle: String,
    val warningMessage: String,
    val sourceDocIdForSplit: Long? = null
)

data class SplitBatchItemSummary(
    val docId: Long?,
    val file: File,
    val title: String,
    val pageCount: Int,
    val actualBytes: Long,
    val withinSizeLimit: Boolean
)

data class PdfToolsUiState(
    val activeTool: ActivePdfTool = ActivePdfTool.HUB,
    val isProcessing: Boolean = false,
    val processingLabel: String = "",
    val processingProgress: Float? = null,
    val statusMessage: String? = null,
    val errorDialogTitle: String? = null,
    val errorDialogMessage: String? = null,
    val pendingPasswordPrompt: PendingPasswordPrompt? = null,
    val oversizedPrompt: OversizedPdfPrompt? = null,
    // Export size control (strict 5 MB default)
    val exportSizePreset: PdfExportSizePreset = PdfExportSizePreset.BALANCED,
    val maxExportSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
    // User-selected SAF output folder
    val outputFolderUri: String = "",
    val outputFolderLabel: String = "",
    val lastGeneratedPdfFile: File? = null,
    val lastGeneratedDocId: Long? = null,
    // 1. Image to PDF
    val imageToPdfFiles: List<File> = emptyList(),
    val imageToPdfPageSize: PageSizeOption = PageSizeOption.A4,
    val imageToPdfQuality: PdfQuality = PdfQuality.HIGH,
    val imageToPdfTitle: String = FileShareHelper.generateDefaultDocTitle("Images"),
    // 2. Merge
    val selectedMergeDocIds: List<Long> = emptyList(),
    val mergeOutputTitle: String = FileShareHelper.generateDefaultDocTitle("Merged"),
    // 3. Split
    val selectedSplitDocId: Long? = null,
    val splitPageThumbnails: List<String> = emptyList(),
    val selectedSplitPageIndices: Set<Int> = emptySet(),
    val splitOutputTitle: String = FileShareHelper.generateDefaultDocTitle("Split"),
    val splitMode: PdfSplitMode = PdfSplitMode.EXTRACT_EVERY_PAGE,
    val splitSelectedAsIndividual: Boolean = true,
    val splitEveryNValue: Int = 1,
    val splitCustomRangeText: String = "1-2",
    val splitCustomAsSeparate: Boolean = true,
    val splitBatchOutputs: List<SplitBatchItemSummary> = emptyList(),
    // 4. Compress
    val selectedCompressDocId: Long? = null,
    val compressQuality: PdfQuality = PdfQuality.MEDIUM,
    val lastCompressResult: CompressResult? = null,
    val lastCompressedDocId: Long? = null,
    // 5-7. Organize Pages (Rotate, Reorder, Delete)
    val selectedOrganizeDocId: Long? = null,
    val organizerItems: List<PageOrganizerItem> = emptyList(),
    val organizerOutputTitle: String = FileShareHelper.generateDefaultDocTitle("Edited"),
    // 8. Add Text to PDF
    val selectedTextDocId: Long? = null,
    val textDocPagePaths: List<String> = emptyList(),
    val textTargetPageIndex: Int = 0,
    val textInput: String = "",
    val textFontSizePt: Float = 18f,
    val textColorArgb: Int = Color.rgb(15, 37, 71),
    val textPosX: Float = 0.14f,
    val textPosY: Float = 0.24f,
    val textBold: Boolean = true,
    // 9. Highlight PDF
    val selectedHighlightDocId: Long? = null,
    val highlightDocPagePaths: List<String> = emptyList(),
    val highlightTargetPageIndex: Int = 0,
    val highlightLeftNorm: Float = 0.12f,
    val highlightTopNorm: Float = 0.28f,
    val highlightWidthNorm: Float = 0.68f,
    val highlightHeightNorm: Float = 0.08f,
    val highlightColorArgb: Int = Color.rgb(255, 235, 59),
    // 10. Sign PDF
    val selectedSignDocId: Long? = null,
    val signDocPagePaths: List<String> = emptyList(),
    val signTargetPageIndex: Int = 0,
    val signaturePreviewPath: String = "",
    val signPosX: Float = 0.72f,
    val signPosY: Float = 0.84f,
    val signWidthNorm: Float = 0.34f,
    // 11. Protect PDF (Password Encryption)
    val selectedProtectDocId: Long? = null,
    val protectUserPassword: String = "",
    val protectConfirmPassword: String = "",
    val protectAllowPrinting: Boolean = true,
    val protectAllowCopying: Boolean = false,
    val protectOutputTitle: String = FileShareHelper.generateDefaultDocTitle("Protected"),
    val lastProtectedPdfFile: File? = null,
    // 12. PDF to JPG / PNG
    val selectedExportDocId: Long? = null,
    val exportFormat: ExportImageFormat = ExportImageFormat.JPG,
    val exportedImageFiles: List<File> = emptyList(),
    // OCR Scanner
    val ocrSourceImagePath: String? = null,
    val ocrLanguage: OcrLanguageOption = OcrLanguageOption.ENGLISH,
    val ocrDocumentTitle: String = FileShareHelper.generateDefaultDocTitle("OCR_Text"),
    val ocrRawExtractedText: String = "",
    val ocrExtractedText: String = "",
    val ocrWordCount: Int = 0,
    val ocrDetectedSensitiveLabels: List<String> = emptyList(),
    val ocrLastExportedTxtFile: File? = null,
    val ocrLastExportedPdfFile: File? = null,
    val ocrLastExportedPdfDocId: Long? = null
)

class PdfToolsViewModel(
    private val repository: DocumentRepository,
    private val preferencesManager: PreferencesManager,
    private val pdfManagementEngine: PdfManagementEngine,
    private val safFolderStorage: SafFolderStorage,
    private val pdfSplitEngine: PdfSplitEngine,
    private val pdfExportSizeEnforcer: PdfExportSizeEnforcer
) : ViewModel() {

    val allDocuments: StateFlow<List<ScannedDocumentEntity>> =
        repository.observeAllDocuments()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _uiState = MutableStateFlow(PdfToolsUiState())
    val uiState: StateFlow<PdfToolsUiState> = _uiState.asStateFlow()

    // In-memory unlocked passwords keyed by absolute PDF path (never logged or persisted)
    private val unlockedPasswords = mutableMapOf<String, String>()

    init {
        viewModelScope.launch {
            preferencesManager.settingsFlow.collect { settings ->
                _uiState.update { state ->
                    state.copy(
                        signaturePreviewPath = if (settings.savedSignaturePath.isNotBlank() && File(settings.savedSignaturePath).exists()) {
                            settings.savedSignaturePath
                        } else state.signaturePreviewPath,
                        outputFolderUri = settings.outputFolderUri,
                        outputFolderLabel = settings.outputFolderLabel,
                        exportSizePreset = settings.pdfExportSizePreset,
                        maxExportSizeBytes = settings.effectiveMaxPdfBytes
                    )
                }
            }
        }
    }

    fun selectTool(tool: ActivePdfTool, preselectDocId: Long? = null) {
        _uiState.update {
            it.copy(
                activeTool = tool,
                statusMessage = null,
                lastCompressResult = null,
                lastProtectedPdfFile = null,
                exportedImageFiles = emptyList(),
                splitBatchOutputs = emptyList(),
                oversizedPrompt = null
            )
        }
        if (preselectDocId != null) {
            when (tool) {
                ActivePdfTool.SPLIT -> selectDocumentForSplit(preselectDocId)
                ActivePdfTool.COMPRESS -> selectDocumentForCompress(preselectDocId)
                ActivePdfTool.ORGANIZE_PAGES -> selectDocumentForOrganize(preselectDocId)
                ActivePdfTool.ADD_TEXT -> selectDocumentForText(preselectDocId)
                ActivePdfTool.HIGHLIGHT -> selectDocumentForHighlight(preselectDocId)
                ActivePdfTool.SIGN -> selectDocumentForSign(preselectDocId)
                ActivePdfTool.PROTECT_PDF -> selectDocumentForProtect(preselectDocId)
                ActivePdfTool.PDF_TO_IMAGES -> selectDocumentForExport(preselectDocId)
                ActivePdfTool.OCR -> runOcrOnSavedDocument(preselectDocId)
                else -> {}
            }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun dismissErrorDialog() {
        _uiState.update { it.copy(errorDialogTitle = null, errorDialogMessage = null) }
    }

    fun dismissPasswordPrompt() {
        _uiState.update { it.copy(pendingPasswordPrompt = null) }
    }

    fun dismissOversizedPrompt() {
        _uiState.value.oversizedPrompt?.stagedFile?.delete()
        _uiState.update { it.copy(oversizedPrompt = null) }
    }

    fun setExportSizePreset(preset: PdfExportSizePreset) {
        val targetBytes = if (preset == PdfExportSizePreset.CUSTOM) {
            _uiState.value.maxExportSizeBytes
        } else {
            preset.defaultLimitBytes
        }
        _uiState.update { it.copy(exportSizePreset = preset, maxExportSizeBytes = targetBytes) }
        viewModelScope.launch { preferencesManager.setPdfExportSizePreset(preset) }
    }

    fun setCustomMaxExportMb(megabytes: Double) {
        val clampedBytes = (megabytes.coerceIn(0.5, 100.0) * 1024.0 * 1024.0).toLong()
        _uiState.update {
            it.copy(
                exportSizePreset = PdfExportSizePreset.CUSTOM,
                maxExportSizeBytes = clampedBytes
            )
        }
        viewModelScope.launch { preferencesManager.setCustomMaxPdfExportSizeBytes(clampedBytes) }
    }

    fun compressFurtherOversizedPdf(onCreated: (Long) -> Unit) {
        val prompt = _uiState.value.oversizedPrompt ?: return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingLabel = "Applying deeper compression to reach ${FileShareHelper.formatFileSize(prompt.limitBytes)}…",
                    processingProgress = 0.25f
                )
            }
            val dest = buildTempOutputPdf("${prompt.outputTitle}_Compressed")
            prompt.stagedFile.copyTo(dest, overwrite = true)
            val res = pdfExportSizeEnforcer.compressFurtherExplicitly(
                pdfFile = dest,
                maxSizeBytes = prompt.limitBytes,
                onProgress = ::updateProgress
            )
            when (res) {
                is PdfSizeEnforcementResult.WithinLimit -> {
                    val docId = repository.registerGeneratedPdfAsDocument(
                        generatedPdfFile = res.file,
                        title = prompt.outputTitle,
                        pageCount = res.pageCount
                    )
                    val persistedFile = docId?.let { repository.getDocumentEntity(it)?.pdfPath?.let(::File) } ?: res.file
                    val folderNote = mirrorToUserFolderIfSet(listOf(persistedFile), "application/pdf")
                    prompt.stagedFile.delete()
                    dest.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            oversizedPrompt = null,
                            lastGeneratedPdfFile = persistedFile,
                            lastGeneratedDocId = docId,
                            statusMessage = "Saved within limit (${FileShareHelper.formatFileSize(res.actualBytes)})$folderNote"
                        )
                    }
                    if (docId != null) onCreated(docId)
                }
                is PdfSizeEnforcementResult.ExceedsLimit -> {
                    prompt.stagedFile.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            oversizedPrompt = prompt.copy(
                                stagedFile = res.file,
                                actualBytes = res.actualBytes,
                                warningMessage = res.warningMessage
                            )
                        )
                    }
                }
                is PdfSizeEnforcementResult.Failed -> {
                    dest.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            errorDialogTitle = "Compression Failed",
                            errorDialogMessage = res.message
                        )
                    }
                }
            }
        }
    }

    fun submitPasswordForPrompt(password: String) {
        val prompt = _uiState.value.pendingPasswordPrompt ?: return
        viewModelScope.launch {
            val check = pdfManagementEngine.inspectPdf(File(prompt.filePath), password)
            when (check) {
                is PdfInspectionResult.Valid -> {
                    unlockedPasswords[prompt.filePath] = password
                    _uiState.update { it.copy(pendingPasswordPrompt = null) }
                    prompt.onUnlocked(password)
                }
                PdfInspectionResult.EncryptedNeedsPassword -> {
                    _uiState.update {
                        it.copy(pendingPasswordPrompt = prompt.copy(errorText = "Incorrect password. Please try again."))
                    }
                }
                is PdfInspectionResult.Corrupted -> {
                    _uiState.update {
                        it.copy(
                            pendingPasswordPrompt = null,
                            errorDialogTitle = "Corrupted PDF",
                            errorDialogMessage = check.reason
                        )
                    }
                }
                is PdfInspectionResult.InvalidFormat -> {
                    _uiState.update {
                        it.copy(
                            pendingPasswordPrompt = null,
                            errorDialogTitle = "Invalid File",
                            errorDialogMessage = check.reason
                        )
                    }
                }
                PdfInspectionResult.FileNotFound -> {
                    _uiState.update {
                        it.copy(
                            pendingPasswordPrompt = null,
                            errorDialogTitle = "File Not Found",
                            errorDialogMessage = "The selected PDF could not be found on disk."
                        )
                    }
                }
            }
        }
    }

    // --- USER-SELECTED SAF OUTPUT FOLDER ---
    fun setUserOutputFolder(treeUri: Uri) {
        viewModelScope.launch {
            val label = safFolderStorage.persistFolderPermission(treeUri)
            preferencesManager.setOutputFolder(treeUri.toString(), label)
            _uiState.update { it.copy(statusMessage = "Output folder set to \"$label\"") }
        }
    }

    fun clearUserOutputFolder() {
        viewModelScope.launch {
            preferencesManager.clearOutputFolder()
            _uiState.update { it.copy(statusMessage = "Reset to app Documents library") }
        }
    }

    fun saveLastGeneratedPdfToUri(destinationUri: Uri) {
        val file = _uiState.value.lastGeneratedPdfFile ?: _uiState.value.lastProtectedPdfFile ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Saving PDF to selected location…", processingProgress = null) }
            val result = safFolderStorage.saveFileToUri(file, destinationUri)
            _uiState.update {
                it.copy(
                    isProcessing = false,
                    processingProgress = null,
                    statusMessage = result.fold(
                        onSuccess = { bytes -> "Saved PDF (${FileShareHelper.formatFileSize(bytes)})" },
                        onFailure = { err -> "Could not save file: ${err.localizedMessage ?: "Unknown error"}" }
                    )
                )
            }
        }
    }

    private fun updateProgress(p: PdfProgress) {
        _uiState.update {
            it.copy(
                processingLabel = p.label,
                processingProgress = p.fraction
            )
        }
    }

    private suspend fun mirrorToUserFolderIfSet(files: List<File>, mimeType: String): String {
        val folderUri = _uiState.value.outputFolderUri
        if (folderUri.isBlank() || files.isEmpty()) return ""
        val outcome = safFolderStorage.saveFilesToUserFolder(folderUri, files, mimeType)
        return outcome.fold(
            onSuccess = { " & saved to ${it.folderLabel}" },
            onFailure = { " (folder write skipped: re-select folder)" }
        )
    }

    private fun buildTempOutputPdf(prefix: String): File {
        val dir = File(repository.scanCacheDir, "pdf_work").apply { mkdirs() }
        val safe = prefix.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "PDF_Scan" }
        return File(dir, "${safe}_${System.currentTimeMillis()}.pdf")
    }

    private fun handlePdfOpFailure(
        result: PdfOpResult<*>,
        sourceFile: File,
        outputTitle: String = sourceFile.nameWithoutExtension,
        sourceDocIdForSplit: Long? = null,
        retryAction: (String) -> Unit
    ) {
        when (result) {
            is PdfOpResult.PasswordRequired -> {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingProgress = null,
                        pendingPasswordPrompt = PendingPasswordPrompt(
                            filePath = result.filePath,
                            displayName = sourceFile.name,
                            onUnlocked = retryAction
                        )
                    )
                }
            }
            PdfOpResult.InvalidPassword -> {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingProgress = null,
                        pendingPasswordPrompt = PendingPasswordPrompt(
                            filePath = sourceFile.absolutePath,
                            displayName = sourceFile.name,
                            errorText = "Incorrect password. Please try again.",
                            onUnlocked = retryAction
                        )
                    )
                }
            }
            is PdfOpResult.CorruptedPdf -> {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingProgress = null,
                        errorDialogTitle = "Invalid or Corrupted PDF",
                        errorDialogMessage = result.message
                    )
                }
            }
            is PdfOpResult.SizeLimitExceeded -> {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingProgress = null,
                        oversizedPrompt = OversizedPdfPrompt(
                            stagedFile = result.file,
                            actualBytes = result.actualBytes,
                            limitBytes = result.limitBytes,
                            pageCount = result.pageCount,
                            outputTitle = outputTitle,
                            warningMessage = result.warningMessage,
                            sourceDocIdForSplit = sourceDocIdForSplit
                        )
                    )
                }
            }
            is PdfOpResult.Error -> {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingProgress = null,
                        errorDialogTitle = "Processing Error",
                        errorDialogMessage = result.message
                    )
                }
            }
            is PdfOpResult.Success -> {}
        }
    }

    // --- 1. IMAGE TO PDF CONVERTER ---
    fun addImagesForPdfConversion(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Loading ${uris.size} image(s)…", processingProgress = 0f) }
            val imported = mutableListOf<File>()
            uris.forEachIndexed { idx, uri ->
                updateProgress(PdfProgress(idx, uris.size, "Preparing image ${idx + 1} of ${uris.size}…"))
                val target = File(repository.scanCacheDir, "img2pdf_${System.currentTimeMillis()}_$idx.jpg")
                if (repository.imageProcessor.copyUriToLocalFile(uri, target, 2600)) {
                    imported.add(target)
                }
            }
            _uiState.update { state ->
                state.copy(
                    isProcessing = false,
                    processingProgress = null,
                    imageToPdfFiles = state.imageToPdfFiles + imported,
                    statusMessage = if (imported.isEmpty()) "Could not load selected images" else "Added ${imported.size} image(s)"
                )
            }
        }
    }

    fun removeImageToPdfItem(index: Int) {
        _uiState.update { state ->
            val list = state.imageToPdfFiles.toMutableList()
            if (index in list.indices) list.removeAt(index)
            state.copy(imageToPdfFiles = list)
        }
    }

    fun moveImageToPdfItem(fromIndex: Int, toIndex: Int) {
        _uiState.update { state ->
            val list = state.imageToPdfFiles.toMutableList()
            if (fromIndex in list.indices && toIndex in list.indices) {
                val item = list.removeAt(fromIndex)
                list.add(toIndex, item)
            }
            state.copy(imageToPdfFiles = list)
        }
    }

    fun updateImageToPdfConfig(
        title: String = _uiState.value.imageToPdfTitle,
        pageSize: PageSizeOption = _uiState.value.imageToPdfPageSize,
        quality: PdfQuality = _uiState.value.imageToPdfQuality
    ) {
        _uiState.update {
            it.copy(imageToPdfTitle = title, imageToPdfPageSize = pageSize, imageToPdfQuality = quality)
        }
    }

    fun executeImageToPdf(onCreated: (Long) -> Unit) {
        val state = _uiState.value
        if (state.imageToPdfFiles.isEmpty()) {
            _uiState.update { it.copy(statusMessage = "Add at least one image first") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Starting PDF conversion…", processingProgress = 0f) }
            val safeTitle = state.imageToPdfTitle.trim().ifBlank { FileShareHelper.generateDefaultDocTitle("Images") }
            val tempOut = buildTempOutputPdf(safeTitle)
            when (
                val res = pdfManagementEngine.imagesToPdf(
                    imageFiles = state.imageToPdfFiles,
                    outputPdf = tempOut,
                    pageSize = state.imageToPdfPageSize,
                    quality = state.imageToPdfQuality,
                    maxSizeBytes = state.maxExportSizeBytes,
                    onProgress = ::updateProgress
                )
            ) {
                is PdfOpResult.Success -> {
                    val docId = repository.registerGeneratedPdfAsDocument(
                        generatedPdfFile = res.data,
                        title = safeTitle,
                        pageCount = state.imageToPdfFiles.size,
                        thumbnailSourceFile = state.imageToPdfFiles.firstOrNull()
                    )
                    val persistedFile = docId?.let { repository.getDocumentEntity(it)?.pdfPath?.let(::File) } ?: res.data
                    val folderNote = mirrorToUserFolderIfSet(listOf(persistedFile), "application/pdf")
                    tempOut.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            imageToPdfFiles = emptyList(),
                            imageToPdfTitle = FileShareHelper.generateDefaultDocTitle("Images"),
                            lastGeneratedPdfFile = persistedFile,
                            lastGeneratedDocId = docId,
                            statusMessage = if (docId != null) {
                                "PDF created (${state.imageToPdfFiles.size} pages · ${FileShareHelper.formatFileSize(persistedFile.length())})$folderNote"
                            } else "Failed to save PDF"
                        )
                    }
                    if (docId != null) onCreated(docId)
                }
                else -> handlePdfOpFailure(res, tempOut, outputTitle = safeTitle) {}
            }
        }
    }

    // --- 2. MERGE PDF (LOSSLESS) ---
    fun toggleMergeDoc(docId: Long) {
        _uiState.update { state ->
            val list = state.selectedMergeDocIds.toMutableList()
            if (list.contains(docId)) list.remove(docId) else list.add(docId)
            state.copy(selectedMergeDocIds = list)
        }
    }

    fun moveMergeDocUp(docId: Long) {
        _uiState.update { state ->
            val list = state.selectedMergeDocIds.toMutableList()
            val idx = list.indexOf(docId)
            if (idx > 0) {
                list.removeAt(idx)
                list.add(idx - 1, docId)
            }
            state.copy(selectedMergeDocIds = list)
        }
    }

    fun updateMergeTitle(title: String) {
        _uiState.update { it.copy(mergeOutputTitle = title) }
    }

    fun executeMerge(onCreated: (Long) -> Unit) {
        val ids = _uiState.value.selectedMergeDocIds
        if (ids.size < 2) {
            _uiState.update { it.copy(statusMessage = "Select at least 2 PDF documents to merge") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Preparing merge…", processingProgress = 0f) }
            val sources = ids.mapNotNull { id ->
                repository.getDocumentEntity(id)?.pdfPath?.let { path ->
                    PdfSourceInput(File(path), unlockedPasswords[path].orEmpty())
                }
            }
            if (sources.size < 2) {
                _uiState.update { it.copy(isProcessing = false, processingProgress = null, statusMessage = "Selected PDF files are unavailable") }
                return@launch
            }
            val safeTitle = _uiState.value.mergeOutputTitle.trim().ifBlank { FileShareHelper.generateDefaultDocTitle("Merged") }
            val tempOut = buildTempOutputPdf(safeTitle)
            when (
                val res = pdfManagementEngine.mergePdfs(
                    sources = sources,
                    outputPdf = tempOut,
                    maxSizeBytes = _uiState.value.maxExportSizeBytes,
                    onProgress = ::updateProgress
                )
            ) {
                is PdfOpResult.Success -> {
                    val inspection = pdfManagementEngine.inspectPdf(res.data)
                    val totalPages = (inspection as? PdfInspectionResult.Valid)?.pageCount ?: sources.size
                    val newId = repository.registerGeneratedPdfAsDocument(res.data, safeTitle, totalPages)
                    val persistedFile = newId?.let { repository.getDocumentEntity(it)?.pdfPath?.let(::File) } ?: res.data
                    val folderNote = mirrorToUserFolderIfSet(listOf(persistedFile), "application/pdf")
                    tempOut.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            selectedMergeDocIds = emptyList(),
                            mergeOutputTitle = FileShareHelper.generateDefaultDocTitle("Merged"),
                            lastGeneratedPdfFile = persistedFile,
                            lastGeneratedDocId = newId,
                            statusMessage = if (newId != null) {
                                "Merged $totalPages pages (${FileShareHelper.formatFileSize(persistedFile.length())})$folderNote"
                            } else "Failed to save merged PDF"
                        )
                    }
                    if (newId != null) onCreated(newId)
                }
                else -> {
                    val offending = (res as? PdfOpResult.PasswordRequired)?.filePath?.let(::File) ?: sources.first().file
                    handlePdfOpFailure(res, offending, outputTitle = safeTitle, sourceDocIdForSplit = ids.firstOrNull()) {
                        executeMerge(onCreated)
                    }
                }
            }
        }
    }

    // --- 3. SPLIT PDF (LOSSLESS) ---
    fun selectDocumentForSplit(docId: Long) {
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val pdfFile = File(doc.pdfPath)
            val pass = unlockedPasswords[pdfFile.absolutePath].orEmpty()
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Loading PDF pages…", processingProgress = 0f) }
            val thumbDir = File(repository.scanCacheDir, "split_thumbs_${docId}_${System.currentTimeMillis()}")
            when (val res = pdfManagementEngine.generatePageThumbnails(pdfFile, thumbDir, pass, onProgress = ::updateProgress)) {
                is PdfOpResult.Success -> {
                    val paths = res.data.map { it.absolutePath }
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            selectedSplitDocId = docId,
                            splitPageThumbnails = paths,
                            selectedSplitPageIndices = if (paths.isNotEmpty()) setOf(0) else emptySet(),
                            splitOutputTitle = "${doc.title}_Split"
                        )
                    }
                }
                else -> handlePdfOpFailure(res, pdfFile) { selectDocumentForSplit(docId) }
            }
        }
    }

    fun toggleSplitPage(pageIndex: Int) {
        _uiState.update { state ->
            val set = state.selectedSplitPageIndices.toMutableSet()
            if (set.contains(pageIndex)) set.remove(pageIndex) else set.add(pageIndex)
            state.copy(selectedSplitPageIndices = set)
        }
    }

    fun selectAllSplitPages() {
        _uiState.update { state ->
            state.copy(selectedSplitPageIndices = state.splitPageThumbnails.indices.toSet())
        }
    }

    fun updateSplitTitle(title: String) {
        _uiState.update { it.copy(splitOutputTitle = title) }
    }

    fun selectSplitMode(mode: PdfSplitMode) {
        _uiState.update { it.copy(splitMode = mode, splitBatchOutputs = emptyList()) }
    }

    fun setSplitSelectedAsIndividual(asIndividual: Boolean) {
        _uiState.update { it.copy(splitSelectedAsIndividual = asIndividual) }
    }

    fun setSplitEveryNValue(n: Int) {
        _uiState.update { it.copy(splitEveryNValue = n.coerceAtLeast(1)) }
    }

    fun updateSplitCustomRangeText(text: String) {
        _uiState.update { it.copy(splitCustomRangeText = text) }
    }

    fun setSplitCustomAsSeparate(asSeparate: Boolean) {
        _uiState.update { it.copy(splitCustomAsSeparate = asSeparate) }
    }

    fun clearSplitSelection() {
        _uiState.update { it.copy(selectedSplitPageIndices = emptySet()) }
    }

    fun executeSplit(onCreated: (Long) -> Unit) {
        val state = _uiState.value
        val docId = state.selectedSplitDocId ?: return
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val srcFile = File(doc.pdfPath)
            val pass = unlockedPasswords[srcFile.absolutePath].orEmpty()
            val baseName = state.splitOutputTitle.trim()
                .removeSuffix("_Split")
                .ifBlank { doc.title }
            val outDir = File(repository.scanCacheDir, "split_batch_${docId}_${System.currentTimeMillis()}").apply { mkdirs() }
            val limitBytes = state.maxExportSizeBytes

            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingLabel = "Splitting PDF…",
                    processingProgress = 0f,
                    splitBatchOutputs = emptyList()
                )
            }

            val batchResult = when (state.splitMode) {
                PdfSplitMode.EXTRACT_EVERY_PAGE -> {
                    pdfSplitEngine.extractEveryPageSeparately(
                        sourceFile = srcFile,
                        baseName = baseName,
                        outputDir = outDir,
                        maxSizeBytes = limitBytes,
                        password = pass,
                        onProgress = ::updateProgress
                    )
                }
                PdfSplitMode.SELECTED_PAGES -> {
                    val pages = state.selectedSplitPageIndices.sorted()
                    if (pages.isEmpty()) {
                        outDir.deleteRecursively()
                        _uiState.update {
                            it.copy(isProcessing = false, processingProgress = null, statusMessage = "Select at least one page to extract")
                        }
                        return@launch
                    }
                    pdfSplitEngine.extractSelectedPages(
                        sourceFile = srcFile,
                        selectedPageIndices = pages,
                        asIndividualFiles = state.splitSelectedAsIndividual,
                        baseName = if (state.splitSelectedAsIndividual) baseName else state.splitOutputTitle.trim().ifBlank { "${doc.title}_Selected" },
                        outputDir = outDir,
                        maxSizeBytes = limitBytes,
                        password = pass,
                        onProgress = ::updateProgress
                    )
                }
                PdfSplitMode.SPLIT_EVERY_N -> {
                    pdfSplitEngine.splitEveryNPages(
                        sourceFile = srcFile,
                        pagesPerChunk = state.splitEveryNValue,
                        baseName = baseName,
                        outputDir = outDir,
                        maxSizeBytes = limitBytes,
                        password = pass,
                        onProgress = ::updateProgress
                    )
                }
                PdfSplitMode.CUSTOM_RANGES -> {
                    if (state.splitCustomRangeText.isBlank()) {
                        outDir.deleteRecursively()
                        _uiState.update {
                            it.copy(isProcessing = false, processingProgress = null, statusMessage = "Enter a page range such as 1-3, 5, 7-10")
                        }
                        return@launch
                    }
                    pdfSplitEngine.splitByCustomRanges(
                        sourceFile = srcFile,
                        rangeExpression = state.splitCustomRangeText,
                        asSeparateFiles = state.splitCustomAsSeparate,
                        baseName = baseName,
                        outputDir = outDir,
                        maxSizeBytes = limitBytes,
                        password = pass,
                        onProgress = ::updateProgress
                    )
                }
            }

            when (batchResult) {
                is PdfOpResult.Success -> {
                    val outputs = batchResult.data.outputs
                    val summaries = mutableListOf<SplitBatchItemSummary>()
                    val persistedFiles = mutableListOf<File>()
                    var firstOversized: OversizedPdfPrompt? = null

                    outputs.forEach { item ->
                        if (item.withinSizeLimit) {
                            val newId = repository.registerGeneratedPdfAsDocument(
                                generatedPdfFile = item.file,
                                title = item.displayTitle,
                                pageCount = item.pageCount
                            )
                            val persisted = newId?.let { repository.getDocumentEntity(it)?.pdfPath?.let(::File) } ?: item.file
                            persistedFiles.add(persisted)
                            summaries.add(
                                SplitBatchItemSummary(
                                    docId = newId,
                                    file = persisted,
                                    title = item.displayTitle,
                                    pageCount = item.pageCount,
                                    actualBytes = persisted.length(),
                                    withinSizeLimit = true
                                )
                            )
                            item.file.delete()
                        } else {
                            // Never silently claim success for an oversized split file
                            summaries.add(
                                SplitBatchItemSummary(
                                    docId = null,
                                    file = item.file,
                                    title = item.displayTitle,
                                    pageCount = item.pageCount,
                                    actualBytes = item.actualBytes,
                                    withinSizeLimit = false
                                )
                            )
                            if (firstOversized == null) {
                                firstOversized = OversizedPdfPrompt(
                                    stagedFile = item.file,
                                    actualBytes = item.actualBytes,
                                    limitBytes = limitBytes,
                                    pageCount = item.pageCount,
                                    outputTitle = item.displayTitle,
                                    warningMessage = item.warningMessage
                                        ?: "\"${item.displayTitle}.pdf\" is ${FileShareHelper.formatFileSize(item.actualBytes)}, exceeding the ${FileShareHelper.formatFileSize(limitBytes)} limit.",
                                    sourceDocIdForSplit = docId
                                )
                            }
                        }
                    }

                    val folderNote = mirrorToUserFolderIfSet(persistedFiles, "application/pdf")
                    if (firstOversized == null) {
                        outDir.deleteRecursively()
                    }
                    val savedCount = summaries.count { it.withinSizeLimit }
                    val oversizedCount = summaries.count { !it.withinSizeLimit }
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            splitBatchOutputs = summaries,
                            lastGeneratedPdfFile = persistedFiles.lastOrNull(),
                            lastGeneratedDocId = summaries.firstOrNull { s -> s.docId != null }?.docId,
                            oversizedPrompt = firstOversized,
                            statusMessage = when {
                                oversizedCount > 0 -> "Saved $savedCount file(s); $oversizedCount exceeded ${FileShareHelper.formatFileSize(limitBytes)} limit"
                                savedCount == 1 -> "Created ${summaries.first().title}.pdf (${FileShareHelper.formatFileSize(summaries.first().actualBytes)})$folderNote"
                                else -> "Created $savedCount PDF file(s)$folderNote"
                            }
                        )
                    }
                    if (summaries.size == 1 && summaries.first().withinSizeLimit) {
                        summaries.first().docId?.let(onCreated)
                    }
                }
                else -> {
                    outDir.deleteRecursively()
                    handlePdfOpFailure(batchResult, srcFile, outputTitle = baseName, sourceDocIdForSplit = docId) {
                        executeSplit(onCreated)
                    }
                }
            }
        }
    }

    // --- 4. COMPRESS PDF (STREAMING MEMORY-SAFE) ---
    fun selectDocumentForCompress(docId: Long) {
        _uiState.update {
            it.copy(selectedCompressDocId = docId, lastCompressResult = null, lastCompressedDocId = null)
        }
    }

    fun selectCompressQuality(quality: PdfQuality) {
        _uiState.update { it.copy(compressQuality = quality) }
    }

    fun executeCompress() {
        val docId = _uiState.value.selectedCompressDocId ?: return
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val srcFile = File(doc.pdfPath)
            val pass = unlockedPasswords[srcFile.absolutePath].orEmpty()
            val safeTitle = "${doc.title}_Compressed"
            val tempOut = buildTempOutputPdf(safeTitle)
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Compressing PDF…", processingProgress = 0f) }
            when (val res = pdfManagementEngine.compressPdf(srcFile, tempOut, _uiState.value.compressQuality, pass, ::updateProgress)) {
                is PdfOpResult.Success -> {
                    val newId = repository.registerGeneratedPdfAsDocument(res.data.outputFile, safeTitle, res.data.pageCount)
                    val persistedFile = newId?.let { repository.getDocumentEntity(it)?.pdfPath?.let(::File) } ?: res.data.outputFile
                    val folderNote = mirrorToUserFolderIfSet(listOf(persistedFile), "application/pdf")
                    tempOut.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            lastCompressedDocId = newId,
                            lastCompressResult = res.data.copy(outputFile = persistedFile),
                            lastGeneratedPdfFile = persistedFile,
                            lastGeneratedDocId = newId,
                            statusMessage = "Compressed PDF saved$folderNote"
                        )
                    }
                }
                else -> handlePdfOpFailure(res, srcFile) { executeCompress() }
            }
        }
    }

    // --- 5, 6, 7. ROTATE, REORDER & DELETE PDF PAGES (LOSSLESS) ---
    fun selectDocumentForOrganize(docId: Long) {
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val pdfFile = File(doc.pdfPath)
            val pass = unlockedPasswords[pdfFile.absolutePath].orEmpty()
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Loading pages for editing…", processingProgress = 0f) }
            val thumbDir = File(repository.scanCacheDir, "org_thumbs_${docId}_${System.currentTimeMillis()}")
            when (val res = pdfManagementEngine.generatePageThumbnails(pdfFile, thumbDir, pass, onProgress = ::updateProgress)) {
                is PdfOpResult.Success -> {
                    val items = res.data.mapIndexed { idx, file ->
                        PageOrganizerItem(
                            id = "pg_${idx}_${file.name}",
                            originalPageIndex = idx,
                            thumbnailPath = file.absolutePath,
                            extraRotationDegrees = 0
                        )
                    }
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            selectedOrganizeDocId = docId,
                            organizerItems = items,
                            organizerOutputTitle = "${doc.title}_Edited"
                        )
                    }
                }
                else -> handlePdfOpFailure(res, pdfFile) { selectDocumentForOrganize(docId) }
            }
        }
    }

    fun rotateOrganizerPage(index: Int, deltaDegrees: Int = 90) {
        _uiState.update { state ->
            val list = state.organizerItems.toMutableList()
            if (index in list.indices) {
                val cur = list[index]
                list[index] = cur.copy(extraRotationDegrees = ((cur.extraRotationDegrees + deltaDegrees) % 360 + 360) % 360)
            }
            state.copy(organizerItems = list)
        }
    }

    fun moveOrganizerPage(fromIndex: Int, toIndex: Int) {
        _uiState.update { state ->
            val list = state.organizerItems.toMutableList()
            if (fromIndex in list.indices && toIndex in list.indices) {
                val item = list.removeAt(fromIndex)
                list.add(toIndex, item)
            }
            state.copy(organizerItems = list)
        }
    }

    fun deleteOrganizerPage(index: Int) {
        _uiState.update { state ->
            if (state.organizerItems.size <= 1) {
                return@update state.copy(statusMessage = "At least 1 page must remain in the PDF")
            }
            val list = state.organizerItems.toMutableList()
            if (index in list.indices) list.removeAt(index)
            state.copy(organizerItems = list)
        }
    }

    fun updateOrganizerTitle(title: String) {
        _uiState.update { it.copy(organizerOutputTitle = title) }
    }

    fun executeOrganizePages(onCreated: (Long) -> Unit) {
        val state = _uiState.value
        val docId = state.selectedOrganizeDocId ?: return
        if (state.organizerItems.isEmpty()) {
            _uiState.update { it.copy(statusMessage = "At least 1 page must remain") }
            return
        }
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val srcFile = File(doc.pdfPath)
            val pass = unlockedPasswords[srcFile.absolutePath].orEmpty()
            val safeTitle = state.organizerOutputTitle.trim().ifBlank { "${doc.title}_Edited" }
            val tempOut = buildTempOutputPdf(safeTitle)
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Applying page edits…", processingProgress = 0f) }
            val specs = state.organizerItems.map {
                OrganizedPageSpec(it.originalPageIndex, it.extraRotationDegrees)
            }
            when (
                val res = pdfManagementEngine.organizePdfPages(
                    sourceFile = srcFile,
                    pageSpecs = specs,
                    outputPdf = tempOut,
                    password = pass,
                    progressVerb = "Saving",
                    maxSizeBytes = state.maxExportSizeBytes,
                    onProgress = ::updateProgress
                )
            ) {
                is PdfOpResult.Success -> {
                    val newId = repository.registerGeneratedPdfAsDocument(res.data, safeTitle, specs.size)
                    val persistedFile = newId?.let { repository.getDocumentEntity(it)?.pdfPath?.let(::File) } ?: res.data
                    val folderNote = mirrorToUserFolderIfSet(listOf(persistedFile), "application/pdf")
                    tempOut.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            lastGeneratedPdfFile = persistedFile,
                            lastGeneratedDocId = newId,
                            statusMessage = if (newId != null) "Updated PDF saved (original preserved)$folderNote" else "Failed to save edited PDF"
                        )
                    }
                    if (newId != null) onCreated(newId)
                }
                else -> handlePdfOpFailure(res, srcFile, outputTitle = safeTitle, sourceDocIdForSplit = docId) {
                    executeOrganizePages(onCreated)
                }
            }
        }
    }

    // --- 8. ADD TEXT TO PDF ---
    fun selectDocumentForText(docId: Long) {
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val pdfFile = File(doc.pdfPath)
            val pass = unlockedPasswords[pdfFile.absolutePath].orEmpty()
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Loading PDF pages…", processingProgress = 0f) }
            val thumbDir = File(repository.scanCacheDir, "text_thumbs_${docId}_${System.currentTimeMillis()}")
            when (val res = pdfManagementEngine.generatePageThumbnails(pdfFile, thumbDir, pass, thumbWidth = 900, onProgress = ::updateProgress)) {
                is PdfOpResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            selectedTextDocId = docId,
                            textDocPagePaths = res.data.map { f -> f.absolutePath },
                            textTargetPageIndex = 0
                        )
                    }
                }
                else -> handlePdfOpFailure(res, pdfFile) { selectDocumentForText(docId) }
            }
        }
    }

    fun updateTextAnnotation(
        text: String = _uiState.value.textInput,
        pageIndex: Int = _uiState.value.textTargetPageIndex,
        fontSizePt: Float = _uiState.value.textFontSizePt,
        colorArgb: Int = _uiState.value.textColorArgb,
        posX: Float = _uiState.value.textPosX,
        posY: Float = _uiState.value.textPosY,
        bold: Boolean = _uiState.value.textBold
    ) {
        _uiState.update {
            it.copy(
                textInput = text,
                textTargetPageIndex = pageIndex,
                textFontSizePt = fontSizePt.coerceIn(10f, 48f),
                textColorArgb = colorArgb,
                textPosX = posX.coerceIn(0.05f, 0.85f),
                textPosY = posY.coerceIn(0.06f, 0.92f),
                textBold = bold
            )
        }
    }

    fun executeAddText(onCreated: (Long) -> Unit) {
        val state = _uiState.value
        val docId = state.selectedTextDocId ?: return
        if (state.textInput.isBlank()) {
            _uiState.update { it.copy(statusMessage = "Enter text to place on the PDF") }
            return
        }
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val srcFile = File(doc.pdfPath)
            val pass = unlockedPasswords[srcFile.absolutePath].orEmpty()
            val safeTitle = "${doc.title}_Annotated"
            val tempOut = buildTempOutputPdf(safeTitle)
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Adding text to PDF…", processingProgress = 0f) }
            val spec = PdfTextAnnotationSpec(
                pageIndex = state.textTargetPageIndex,
                text = state.textInput,
                xNorm = state.textPosX,
                yNorm = state.textPosY,
                fontSizePt = state.textFontSizePt,
                colorArgb = state.textColorArgb,
                bold = state.textBold
            )
            when (
                val res = pdfManagementEngine.addTextToPdf(
                    sourceFile = srcFile,
                    spec = spec,
                    outputPdf = tempOut,
                    password = pass,
                    maxSizeBytes = state.maxExportSizeBytes,
                    onProgress = ::updateProgress
                )
            ) {
                is PdfOpResult.Success -> {
                    val newId = repository.registerGeneratedPdfAsDocument(res.data, safeTitle, doc.pageCount)
                    val persistedFile = newId?.let { repository.getDocumentEntity(it)?.pdfPath?.let(::File) } ?: res.data
                    val folderNote = mirrorToUserFolderIfSet(listOf(persistedFile), "application/pdf")
                    tempOut.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            textInput = "",
                            lastGeneratedPdfFile = persistedFile,
                            lastGeneratedDocId = newId,
                            statusMessage = if (newId != null) "Text added to new PDF$folderNote" else "Save failed"
                        )
                    }
                    if (newId != null) onCreated(newId)
                }
                else -> handlePdfOpFailure(res, srcFile, outputTitle = safeTitle, sourceDocIdForSplit = docId) {
                    executeAddText(onCreated)
                }
            }
        }
    }

    // --- 9. HIGHLIGHT PDF ---
    fun selectDocumentForHighlight(docId: Long) {
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val pdfFile = File(doc.pdfPath)
            val pass = unlockedPasswords[pdfFile.absolutePath].orEmpty()
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Loading PDF pages…", processingProgress = 0f) }
            val thumbDir = File(repository.scanCacheDir, "hl_thumbs_${docId}_${System.currentTimeMillis()}")
            when (val res = pdfManagementEngine.generatePageThumbnails(pdfFile, thumbDir, pass, thumbWidth = 900, onProgress = ::updateProgress)) {
                is PdfOpResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            selectedHighlightDocId = docId,
                            highlightDocPagePaths = res.data.map { f -> f.absolutePath },
                            highlightTargetPageIndex = 0
                        )
                    }
                }
                else -> handlePdfOpFailure(res, pdfFile) { selectDocumentForHighlight(docId) }
            }
        }
    }

    fun updateHighlightSpec(
        pageIndex: Int = _uiState.value.highlightTargetPageIndex,
        leftNorm: Float = _uiState.value.highlightLeftNorm,
        topNorm: Float = _uiState.value.highlightTopNorm,
        widthNorm: Float = _uiState.value.highlightWidthNorm,
        heightNorm: Float = _uiState.value.highlightHeightNorm,
        colorArgb: Int = _uiState.value.highlightColorArgb
    ) {
        _uiState.update {
            it.copy(
                highlightTargetPageIndex = pageIndex,
                highlightLeftNorm = leftNorm.coerceIn(0.02f, 0.85f),
                highlightTopNorm = topNorm.coerceIn(0.02f, 0.90f),
                highlightWidthNorm = widthNorm.coerceIn(0.10f, 0.94f),
                highlightHeightNorm = heightNorm.coerceIn(0.03f, 0.35f),
                highlightColorArgb = colorArgb
            )
        }
    }

    fun executeHighlightPdf(onCreated: (Long) -> Unit) {
        val state = _uiState.value
        val docId = state.selectedHighlightDocId ?: return
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val srcFile = File(doc.pdfPath)
            val pass = unlockedPasswords[srcFile.absolutePath].orEmpty()
            val safeTitle = "${doc.title}_Highlighted"
            val tempOut = buildTempOutputPdf(safeTitle)
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Applying highlight…", processingProgress = 0f) }
            val spec = PdfHighlightSpec(
                pageIndex = state.highlightTargetPageIndex,
                leftNorm = state.highlightLeftNorm,
                topNorm = state.highlightTopNorm,
                widthNorm = state.highlightWidthNorm,
                heightNorm = state.highlightHeightNorm,
                colorArgb = state.highlightColorArgb
            )
            when (
                val res = pdfManagementEngine.highlightPdf(
                    sourceFile = srcFile,
                    spec = spec,
                    outputPdf = tempOut,
                    password = pass,
                    maxSizeBytes = state.maxExportSizeBytes,
                    onProgress = ::updateProgress
                )
            ) {
                is PdfOpResult.Success -> {
                    val newId = repository.registerGeneratedPdfAsDocument(res.data, safeTitle, doc.pageCount)
                    val persistedFile = newId?.let { repository.getDocumentEntity(it)?.pdfPath?.let(::File) } ?: res.data
                    val folderNote = mirrorToUserFolderIfSet(listOf(persistedFile), "application/pdf")
                    tempOut.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            lastGeneratedPdfFile = persistedFile,
                            lastGeneratedDocId = newId,
                            statusMessage = if (newId != null) "Highlighted PDF saved$folderNote" else "Highlight save failed"
                        )
                    }
                    if (newId != null) onCreated(newId)
                }
                else -> handlePdfOpFailure(res, srcFile, outputTitle = safeTitle, sourceDocIdForSplit = docId) {
                    executeHighlightPdf(onCreated)
                }
            }
        }
    }

    // --- 10. SIGN PDF (PDFBOX VECTOR-PRESERVING SIGNATURE) ---
    fun selectDocumentForSign(docId: Long) {
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val pdfFile = File(doc.pdfPath)
            val pass = unlockedPasswords[pdfFile.absolutePath].orEmpty()
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Loading PDF pages…", processingProgress = 0f) }
            val thumbDir = File(repository.scanCacheDir, "sign_thumbs_${docId}_${System.currentTimeMillis()}")
            when (val res = pdfManagementEngine.generatePageThumbnails(pdfFile, thumbDir, pass, thumbWidth = 900, onProgress = ::updateProgress)) {
                is PdfOpResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            selectedSignDocId = docId,
                            signDocPagePaths = res.data.map { f -> f.absolutePath },
                            signTargetPageIndex = 0
                        )
                    }
                }
                else -> handlePdfOpFailure(res, pdfFile) { selectDocumentForSign(docId) }
            }
        }
    }

    fun selectSignPage(pageIndex: Int) {
        _uiState.update { it.copy(signTargetPageIndex = pageIndex) }
    }

    fun updateSignaturePlacement(xNorm: Float, yNorm: Float, widthNorm: Float) {
        _uiState.update {
            it.copy(
                signPosX = xNorm.coerceIn(0.15f, 0.85f),
                signPosY = yNorm.coerceIn(0.12f, 0.90f),
                signWidthNorm = widthNorm.coerceIn(0.18f, 0.65f)
            )
        }
    }

    fun saveDrawnSignatureBitmap(bitmap: Bitmap) {
        viewModelScope.launch {
            val sigFile = File(repository.documentsRootDir, "saved_signature.png")
            repository.imageProcessor.saveBitmap(bitmap, sigFile, ExportImageFormat.PNG, 100)
            preferencesManager.setSavedSignaturePath(sigFile.absolutePath)
            _uiState.update {
                it.copy(signaturePreviewPath = sigFile.absolutePath, statusMessage = "Signature saved")
            }
        }
    }

    fun executeSignPdf(onCreated: (Long) -> Unit) {
        val state = _uiState.value
        val docId = state.selectedSignDocId ?: return
        val sigPath = state.signaturePreviewPath
        if (sigPath.isBlank() || !File(sigPath).exists()) {
            _uiState.update { it.copy(statusMessage = "Please draw your signature first") }
            return
        }
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val srcFile = File(doc.pdfPath)
            val pass = unlockedPasswords[srcFile.absolutePath].orEmpty()
            val safeTitle = "${doc.title}_Signed"
            val tempOut = buildTempOutputPdf(safeTitle)
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Applying handwritten signature…", processingProgress = 0f) }
            val sigBitmap = repository.imageProcessor.decodeSampledBitmapFromFile(sigPath, 900)
            if (sigBitmap == null) {
                _uiState.update { it.copy(isProcessing = false, processingProgress = null, statusMessage = "Could not load signature") }
                return@launch
            }
            val res = try {
                pdfManagementEngine.signPdf(
                    sourceFile = srcFile,
                    pageIndex = state.signTargetPageIndex,
                    signatureBitmap = sigBitmap,
                    centerXNorm = state.signPosX,
                    centerYNorm = state.signPosY,
                    widthNorm = state.signWidthNorm,
                    outputPdf = tempOut,
                    password = pass,
                    maxSizeBytes = state.maxExportSizeBytes,
                    onProgress = ::updateProgress
                )
            } finally {
                sigBitmap.recycle()
            }
            when (res) {
                is PdfOpResult.Success -> {
                    val signedId = repository.registerGeneratedPdfAsDocument(
                        generatedPdfFile = res.data,
                        title = safeTitle,
                        pageCount = doc.pageCount,
                        isSigned = true
                    )
                    val persistedFile = signedId?.let { repository.getDocumentEntity(it)?.pdfPath?.let(::File) } ?: res.data
                    val folderNote = mirrorToUserFolderIfSet(listOf(persistedFile), "application/pdf")
                    tempOut.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            lastGeneratedPdfFile = persistedFile,
                            lastGeneratedDocId = signedId,
                            statusMessage = if (signedId != null) "Signed PDF created$folderNote" else "Signing failed"
                        )
                    }
                    if (signedId != null) onCreated(signedId)
                }
                else -> handlePdfOpFailure(res, srcFile, outputTitle = safeTitle, sourceDocIdForSplit = docId) {
                    executeSignPdf(onCreated)
                }
            }
        }
    }

    // --- 11. PDF PASSWORD PROTECTION & ENCRYPTED EXPORT ---
    fun selectDocumentForProtect(docId: Long) {
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            _uiState.update {
                it.copy(
                    selectedProtectDocId = docId,
                    protectOutputTitle = "${doc.title}_Protected",
                    lastProtectedPdfFile = null
                )
            }
        }
    }

    fun updateProtectConfig(
        userPassword: String = _uiState.value.protectUserPassword,
        confirmPassword: String = _uiState.value.protectConfirmPassword,
        allowPrinting: Boolean = _uiState.value.protectAllowPrinting,
        allowCopying: Boolean = _uiState.value.protectAllowCopying,
        outputTitle: String = _uiState.value.protectOutputTitle
    ) {
        _uiState.update {
            it.copy(
                protectUserPassword = userPassword,
                protectConfirmPassword = confirmPassword,
                protectAllowPrinting = allowPrinting,
                protectAllowCopying = allowCopying,
                protectOutputTitle = outputTitle
            )
        }
    }

    fun executeProtectPdf(onProtectedCreated: (Long) -> Unit) {
        val state = _uiState.value
        val docId = state.selectedProtectDocId ?: return
        if (state.protectUserPassword.length < 4) {
            _uiState.update { it.copy(statusMessage = "Enter a password of at least 4 characters") }
            return
        }
        if (state.protectUserPassword != state.protectConfirmPassword) {
            _uiState.update { it.copy(statusMessage = "Passwords do not match") }
            return
        }
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val srcFile = File(doc.pdfPath)
            val srcPass = unlockedPasswords[srcFile.absolutePath].orEmpty()
            val safeTitle = state.protectOutputTitle.trim().ifBlank { "${doc.title}_Protected" }
            val tempOut = buildTempOutputPdf(safeTitle)
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Encrypting PDF (AES-128)…", processingProgress = 0f) }
            val options = PdfProtectionOptions(
                userPassword = state.protectUserPassword,
                ownerPassword = state.protectUserPassword,
                allowPrinting = state.protectAllowPrinting,
                allowCopying = state.protectAllowCopying
            )
            when (val res = pdfManagementEngine.protectPdf(srcFile, options, tempOut, srcPass, ::updateProgress)) {
                is PdfOpResult.Success -> {
                    val newId = repository.registerGeneratedPdfAsDocument(
                        generatedPdfFile = res.data,
                        title = safeTitle,
                        pageCount = doc.pageCount
                    )
                    val persistedFile = newId?.let { repository.getDocumentEntity(it)?.pdfPath?.let(::File) } ?: res.data
                    val folderNote = mirrorToUserFolderIfSet(listOf(persistedFile), "application/pdf")
                    tempOut.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            protectUserPassword = "",
                            protectConfirmPassword = "",
                            lastProtectedPdfFile = persistedFile,
                            lastGeneratedPdfFile = persistedFile,
                            lastGeneratedDocId = newId,
                            statusMessage = "Encrypted PDF verified & saved$folderNote"
                        )
                    }
                    if (newId != null) onProtectedCreated(newId)
                }
                else -> handlePdfOpFailure(res, srcFile) { executeProtectPdf(onProtectedCreated) }
            }
        }
    }

    // --- 12. PDF TO JPG / PNG CONVERSION ---
    fun selectDocumentForExport(docId: Long) {
        _uiState.update { it.copy(selectedExportDocId = docId, exportedImageFiles = emptyList()) }
    }

    fun selectExportFormat(format: ExportImageFormat) {
        _uiState.update { it.copy(exportFormat = format) }
    }

    fun executePdfToImages() {
        val docId = _uiState.value.selectedExportDocId ?: return
        val format = _uiState.value.exportFormat
        viewModelScope.launch {
            val doc = repository.getDocumentEntity(docId) ?: return@launch
            val srcFile = File(doc.pdfPath)
            val pass = unlockedPasswords[srcFile.absolutePath].orEmpty()
            val outDir = File(repository.exportsRootDir, "export_${docId}_${System.currentTimeMillis()}")
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Exporting ${format.extension.uppercase()} pages…", processingProgress = 0f) }
            when (
                val res = pdfManagementEngine.exportPdfToImages(
                    sourceFile = srcFile,
                    outputDir = outDir,
                    baseName = doc.title,
                    format = format,
                    password = pass,
                    onProgress = ::updateProgress
                )
            ) {
                is PdfOpResult.Success -> {
                    val folderNote = mirrorToUserFolderIfSet(res.data, format.mimeType)
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            processingProgress = null,
                            exportedImageFiles = res.data,
                            statusMessage = "Exported ${res.data.size} ${format.extension.uppercase()} image(s)$folderNote"
                        )
                    }
                }
                else -> handlePdfOpFailure(res, srcFile) { executePdfToImages() }
            }
        }
    }

    // --- OCR TEXT SCANNER ---
    fun runOcrOnImageUri(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Extracting text with ML Kit…", processingProgress = null) }
            val tempFile = File(repository.scanCacheDir, "ocr_src_${System.currentTimeMillis()}.jpg")
            val copied = repository.imageProcessor.copyUriToLocalFile(uri, tempFile, 2000)
            if (!copied) {
                _uiState.update { it.copy(isProcessing = false, statusMessage = "Could not load image") }
                return@launch
            }
            runOcrOnLocalFile(tempFile.absolutePath)
        }
    }

    fun runOcrOnSavedDocument(documentId: Long) {
        viewModelScope.launch {
            val doc = repository.getDocumentWithPages(documentId) ?: return@launch
            val firstPage = doc.orderedPages.firstOrNull()?.imagePath
            if (firstPage != null && File(firstPage).exists()) {
                runOcrOnLocalFile(firstPage, documentId)
            } else {
                val bmp = pdfManagementEngine.renderPageBitmap(File(doc.document.pdfPath), 0, 1600)
                if (bmp != null) {
                    val tmp = File(repository.scanCacheDir, "ocr_pdf_${System.currentTimeMillis()}.jpg")
                    repository.imageProcessor.saveBitmap(bmp, tmp, ExportImageFormat.JPG, 92)
                    bmp.recycle()
                    runOcrOnLocalFile(tmp.absolutePath, documentId)
                }
            }
        }
    }

    fun selectOcrLanguage(language: OcrLanguageOption) {
        val currentSource = _uiState.value.ocrSourceImagePath
        _uiState.update { it.copy(ocrLanguage = language) }
        if (currentSource != null && File(currentSource).exists()) {
            runOcrOnLocalFile(currentSource)
        }
    }

    fun updateOcrDocumentTitle(title: String) {
        _uiState.update { it.copy(ocrDocumentTitle = title) }
    }

    fun resetOcrTextToOriginal() {
        val raw = _uiState.value.ocrRawExtractedText
        val words = if (raw.isBlank()) 0 else raw.trim().split(Regex("\\s+")).size
        _uiState.update {
            it.copy(
                ocrExtractedText = raw,
                ocrWordCount = words,
                ocrDetectedSensitiveLabels = PrivacyGuard.detectSensitiveLabels(raw)
            )
        }
    }

    fun runOcrOnLocalFile(filePath: String, saveToDocId: Long? = null) {
        viewModelScope.launch {
            val lang = _uiState.value.ocrLanguage
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingLabel = "Scanning ${lang.displayName} text on-device…",
                    processingProgress = null,
                    ocrSourceImagePath = filePath
                )
            }
            val bmp = repository.imageProcessor.decodeSampledBitmapFromFile(filePath, 2200)
            if (bmp == null) {
                _uiState.update { it.copy(isProcessing = false, statusMessage = "Unable to decode image") }
                return@launch
            }
            val res = repository.ocrEngine.extractTextFromBitmap(bmp, lang)
            bmp.recycle()
            res.onSuccess { ocr ->
                if (saveToDocId != null && ocr.fullText.isNotBlank()) {
                    repository.updateDocumentOcrText(saveToDocId, ocr.fullText)
                }
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        ocrRawExtractedText = ocr.fullText,
                        ocrExtractedText = ocr.fullText,
                        ocrWordCount = ocr.wordCount,
                        ocrDetectedSensitiveLabels = ocr.detectedSensitiveLabels,
                        ocrLastExportedTxtFile = null,
                        ocrLastExportedPdfFile = null,
                        ocrLastExportedPdfDocId = null,
                        statusMessage = if (ocr.fullText.isBlank()) {
                            "No readable text found (${lang.displayName})"
                        } else {
                            "Extracted ${ocr.wordCount} words (${lang.displayName})"
                        }
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isProcessing = false, statusMessage = "OCR failed: ${err.localizedMessage ?: "Unknown"}")
                }
            }
        }
    }

    fun updateOcrEditedText(text: String) {
        val words = if (text.isBlank()) 0 else text.trim().split(Regex("\\s+")).size
        _uiState.update {
            it.copy(
                ocrExtractedText = text,
                ocrWordCount = words,
                ocrDetectedSensitiveLabels = PrivacyGuard.detectSensitiveLabels(text)
            )
        }
    }

    fun exportOcrToTxtFile(onReady: (File) -> Unit = {}) {
        val state = _uiState.value
        val text = state.ocrExtractedText.trim()
        if (text.isEmpty()) {
            _uiState.update { it.copy(statusMessage = "No text to export") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Exporting TXT file…", processingProgress = 0.5f) }
            val safeName = state.ocrDocumentTitle.trim()
                .ifBlank { FileShareHelper.generateDefaultDocTitle("OCR_Text") }
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val outFile = File(repository.exportsRootDir, "${safeName}_${System.currentTimeMillis()}.txt")
            val result = repository.ocrEngine.exportTextToTxtFile(text, outFile)
            result.onSuccess { txtFile ->
                val isSensitive = PrivacyGuard.containsSensitiveIdentityText(text)
                val folderNote = if (isSensitive) "" else mirrorToUserFolderIfSet(listOf(txtFile), "text/plain")
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingProgress = null,
                        ocrLastExportedTxtFile = txtFile,
                        statusMessage = "Saved ${txtFile.name}$folderNote"
                    )
                }
                onReady(txtFile)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingProgress = null,
                        statusMessage = "TXT export failed: ${err.localizedMessage ?: "Error"}"
                    )
                }
            }
        }
    }

    fun saveOcrTextToUri(destUri: Uri) {
        val text = _uiState.value.ocrExtractedText.trim()
        if (text.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Saving TXT file…", processingProgress = 0.6f) }
            val tmpFile = File(repository.scanCacheDir, "ocr_export_${System.currentTimeMillis()}.txt")
            val exported = repository.ocrEngine.exportTextToTxtFile(text, tmpFile)
            val saved = exported.isSuccess && safFolderStorage.saveFileToUri(tmpFile, destUri).isSuccess
            tmpFile.delete()
            _uiState.update {
                it.copy(
                    isProcessing = false,
                    processingProgress = null,
                    statusMessage = if (saved) "TXT file saved to chosen folder" else "Could not save TXT file"
                )
            }
        }
    }

    fun exportOcrToPdf(onCreated: (Long) -> Unit = {}) {
        val state = _uiState.value
        val text = state.ocrExtractedText.trim()
        if (text.isEmpty()) {
            _uiState.update { it.copy(statusMessage = "No text to export as PDF") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Generating OCR PDF…", processingProgress = 0.4f) }
            val cleanTitle = state.ocrDocumentTitle.trim()
                .ifBlank { FileShareHelper.generateDefaultDocTitle("OCR_Text") }
            val safeName = cleanTitle.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val tmpPdf = File(repository.scanCacheDir, "ocr_pdf_${safeName}_${System.currentTimeMillis()}.pdf")

            val result = repository.ocrEngine.exportTextToPdfFile(
                text = text,
                title = cleanTitle,
                outputPdf = tmpPdf
            )
            result.onSuccess { pdfFile ->
                _uiState.update { it.copy(processingLabel = "Saving PDF to device…", processingProgress = 0.85f) }
                val isSensitive = PrivacyGuard.containsSensitiveIdentityText(text)
                val docId = repository.registerGeneratedPdfAsDocument(
                    generatedPdfFile = pdfFile,
                    title = cleanTitle,
                    pageCount = 1
                )
                if (docId != null) {
                    repository.updateDocumentOcrText(docId, text)
                }
                val persistedPdf = docId?.let { repository.getDocumentEntity(it)?.pdfPath }?.let { File(it) } ?: pdfFile
                val folderNote = if (isSensitive) "" else mirrorToUserFolderIfSet(listOf(persistedPdf), "application/pdf")
                tmpPdf.delete()
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingProgress = null,
                        lastGeneratedPdfFile = persistedPdf,
                        lastGeneratedDocId = docId,
                        ocrLastExportedPdfFile = persistedPdf,
                        ocrLastExportedPdfDocId = docId,
                        statusMessage = "Exported OCR PDF \"$cleanTitle\"$folderNote"
                    )
                }
                if (docId != null) onCreated(docId)
            }.onFailure { err ->
                tmpPdf.delete()
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        processingProgress = null,
                        statusMessage = "PDF export failed: ${err.localizedMessage ?: "Error"}"
                    )
                }
            }
        }
    }

    // --- IMPORT EXTERNAL PDF WITH INVALID / CORRUPTED / ENCRYPTED VALIDATION ---
    fun importExternalPdfForCurrentTool(
        uri: Uri,
        openInReaderImmediately: ((Long) -> Unit)? = null
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Validating PDF file…", processingProgress = null) }
            val displayName = safFolderStorage.queryDisplayName(uri) ?: "Imported.pdf"
            val cleanTitle = displayName.removeSuffix(".pdf").removeSuffix(".PDF").trim()
                .ifBlank { FileShareHelper.generateDefaultDocTitle("Imported") }
            val tempPdf = File(repository.scanCacheDir, "ext_import_${System.currentTimeMillis()}.pdf")
            val copied = safFolderStorage.copyUriToTempFile(uri, tempPdf)
            if (!copied) {
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        errorDialogTitle = "Unable to Read File",
                        errorDialogMessage = "Could not access the selected file."
                    )
                }
                return@launch
            }

            when (val inspection = pdfManagementEngine.inspectPdf(tempPdf)) {
                is PdfInspectionResult.Valid -> {
                    val docId = repository.registerGeneratedPdfAsDocument(
                        generatedPdfFile = tempPdf,
                        title = cleanTitle,
                        pageCount = inspection.pageCount
                    )
                    tempPdf.delete()
                    _uiState.update { it.copy(isProcessing = false) }
                    if (docId != null) {
                        if (openInReaderImmediately != null) {
                            openInReaderImmediately(docId)
                        } else {
                            routeImportedDocToActiveTool(docId)
                        }
                    } else {
                        _uiState.update { it.copy(statusMessage = "Could not import PDF") }
                    }
                }
                PdfInspectionResult.EncryptedNeedsPassword -> {
                    // Register the encrypted PDF as-is so the Reader or tool can unlock it with password
                    val docId = repository.registerGeneratedPdfAsDocument(
                        generatedPdfFile = tempPdf,
                        title = cleanTitle,
                        pageCount = 1
                    )
                    val persistedPath = docId?.let { repository.getDocumentEntity(it)?.pdfPath }
                    tempPdf.delete()
                    _uiState.update { it.copy(isProcessing = false) }
                    if (docId != null && persistedPath != null) {
                        if (openInReaderImmediately != null) {
                            openInReaderImmediately(docId)
                        } else {
                            _uiState.update {
                                it.copy(
                                    pendingPasswordPrompt = PendingPasswordPrompt(
                                        filePath = persistedPath,
                                        displayName = displayName,
                                        onUnlocked = { routeImportedDocToActiveTool(docId) }
                                    )
                                )
                            }
                        }
                    }
                }
                is PdfInspectionResult.Corrupted -> {
                    tempPdf.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            errorDialogTitle = "Corrupted PDF",
                            errorDialogMessage = "\"$displayName\" appears corrupted or incomplete.\n\n${inspection.reason}"
                        )
                    }
                }
                is PdfInspectionResult.InvalidFormat -> {
                    tempPdf.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            errorDialogTitle = "Invalid File Format",
                            errorDialogMessage = "\"$displayName\" is not a valid PDF document.\n\n${inspection.reason}"
                        )
                    }
                }
                PdfInspectionResult.FileNotFound -> {
                    tempPdf.delete()
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            errorDialogTitle = "File Not Found",
                            errorDialogMessage = "The selected file could not be read."
                        )
                    }
                }
            }
        }
    }

    private fun routeImportedDocToActiveTool(docId: Long) {
        when (_uiState.value.activeTool) {
            ActivePdfTool.MERGE -> toggleMergeDoc(docId)
            ActivePdfTool.SPLIT -> selectDocumentForSplit(docId)
            ActivePdfTool.COMPRESS -> selectDocumentForCompress(docId)
            ActivePdfTool.ORGANIZE_PAGES -> selectDocumentForOrganize(docId)
            ActivePdfTool.ADD_TEXT -> selectDocumentForText(docId)
            ActivePdfTool.HIGHLIGHT -> selectDocumentForHighlight(docId)
            ActivePdfTool.SIGN -> selectDocumentForSign(docId)
            ActivePdfTool.PROTECT_PDF -> selectDocumentForProtect(docId)
            ActivePdfTool.PDF_TO_IMAGES -> selectDocumentForExport(docId)
            ActivePdfTool.OCR -> runOcrOnSavedDocument(docId)
            ActivePdfTool.IMAGE_TO_PDF, ActivePdfTool.HUB -> {}
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return PdfToolsViewModel(
                        repository = container.documentRepository,
                        preferencesManager = container.preferencesManager,
                        pdfManagementEngine = container.pdfManagementEngine,
                        safFolderStorage = container.safFolderStorage,
                        pdfSplitEngine = container.pdfSplitEngine,
                        pdfExportSizeEnforcer = container.pdfExportSizeEnforcer
                    ) as T
                }
            }
    }
}
