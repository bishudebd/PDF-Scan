package com.example.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.data.model.CropQuad
import com.example.data.model.ScanFilter
import com.example.data.repository.DocumentRepository
import com.example.engine.CropGeometry
import com.example.engine.FileShareHelper
import com.example.engine.IdCardEngine
import com.example.engine.IdCardProcessedSide
import com.example.engine.IdCardSide
import com.example.engine.PrivacyGuard
import com.example.engine.SafFolderStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class IdCardStep {
    OVERVIEW,
    CAMERA_CAPTURE,
    MANUAL_ADJUST,
    COMBINED_PREVIEW
}

data class IdCardScannerUiState(
    val step: IdCardStep = IdCardStep.OVERVIEW,
    val activeSide: IdCardSide = IdCardSide.FRONT,
    val frontSide: IdCardProcessedSide? = null,
    val backSide: IdCardProcessedSide? = null,
    val editingQuad: CropQuad = CropQuad.FULL,
    val editingRotation: Int = 0,
    val editingFilter: ScanFilter = ScanFilter.ORIGINAL,
    val documentTitle: String = FileShareHelper.generateDefaultDocTitle("ID_Card"),
    val includeLabels: Boolean = true,
    val includeCutGuides: Boolean = true,
    val enablePasswordLock: Boolean = false,
    val pdfPassword: String = "",
    val combinedPreviewPath: String? = null,
    val savedDocumentId: Long? = null,
    val savedPdfFile: File? = null,
    val isProcessing: Boolean = false,
    val processingLabel: String = "",
    val statusMessage: String? = null
) {
    val canGenerateCombined: Boolean
        get() = frontSide != null && backSide != null
}

class IdCardScannerViewModel(
    private val repository: DocumentRepository,
    private val idCardEngine: IdCardEngine,
    private val safFolderStorage: SafFolderStorage
) : ViewModel() {

    private val _uiState = MutableStateFlow(IdCardScannerUiState())
    val uiState: StateFlow<IdCardScannerUiState> = _uiState.asStateFlow()

    fun resetSession() {
        _uiState.value = IdCardScannerUiState(
            documentTitle = FileShareHelper.generateDefaultDocTitle("ID_Card")
        )
    }

    fun clearMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun reportError(message: String) {
        _uiState.update { it.copy(statusMessage = message) }
    }

    fun openCameraForSide(side: IdCardSide) {
        _uiState.update { it.copy(activeSide = side, step = IdCardStep.CAMERA_CAPTURE) }
    }

    fun returnToOverview() {
        _uiState.update { it.copy(step = IdCardStep.OVERVIEW) }
    }

    /**
     * Imports a photo from the zero-permission Photo Picker for [side] and automatically crops it.
     */
    fun importPhotoForSide(uri: Uri, side: IdCardSide) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingLabel = "Auto-cropping ${side.label.lowercase()}…"
                )
            }
            val rawFile = File(
                idCardEngine.secureSessionWorkDir,
                "${side.name.lowercase()}_raw_${System.currentTimeMillis()}.jpg"
            )
            val copied = repository.imageProcessor.copyUriToLocalFile(uri, rawFile, 2200)
            if (!copied) {
                _uiState.update {
                    it.copy(isProcessing = false, statusMessage = "Could not load selected image")
                }
                return@launch
            }
            PrivacyGuard.applyOwnerOnlyPermissions(rawFile)
            autoCropCapturedFile(rawFile, side)
        }
    }

    /**
     * Handles a camera-captured ID card image: runs automatic card edge detection & cropping immediately.
     */
    fun handleCapturedCardFile(rawFile: File, side: IdCardSide) {
        viewModelScope.launch {
            PrivacyGuard.applyOwnerOnlyPermissions(rawFile)
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingLabel = "Detecting card edges & auto-cropping…"
                )
            }
            autoCropCapturedFile(rawFile, side)
        }
    }

    private suspend fun autoCropCapturedFile(rawFile: File, side: IdCardSide) {
        val detectedQuad = idCardEngine.detectIdCardQuad(rawFile.absolutePath)
        val processed = idCardEngine.processCardSide(
            rawImagePath = rawFile.absolutePath,
            side = side,
            quad = detectedQuad,
            rotationDegrees = 0,
            filter = ScanFilter.ORIGINAL
        )
        if (processed == null) {
            _uiState.update {
                it.copy(
                    isProcessing = false,
                    step = IdCardStep.OVERVIEW,
                    statusMessage = "Failed to auto-crop ${side.label}"
                )
            }
            return
        }

        _uiState.update { state ->
            val updatedFront = if (side == IdCardSide.FRONT) processed else state.frontSide
            val updatedBack = if (side == IdCardSide.BACK) processed else state.backSide
            val nextSide = if (side == IdCardSide.FRONT && updatedBack == null) IdCardSide.BACK else side
            state.copy(
                frontSide = updatedFront,
                backSide = updatedBack,
                activeSide = nextSide,
                step = IdCardStep.OVERVIEW,
                combinedPreviewPath = null,
                savedPdfFile = null,
                savedDocumentId = null,
                isProcessing = false,
                statusMessage = "${side.label} auto-cropped. Tap Adjust for manual crop or rotation."
            )
        }
    }

    /**
     * Opens interactive 4-corner manual perspective correction & rotation for [side].
     */
    fun openManualAdjust(side: IdCardSide) {
        val target = when (side) {
            IdCardSide.FRONT -> _uiState.value.frontSide
            IdCardSide.BACK -> _uiState.value.backSide
        } ?: return
        _uiState.update {
            it.copy(
                activeSide = side,
                editingQuad = target.quad,
                editingRotation = target.rotationDegrees,
                editingFilter = target.filter,
                step = IdCardStep.MANUAL_ADJUST
            )
        }
    }

    fun updateEditingQuad(quad: CropQuad) {
        val safe = CropGeometry.clampToUnitBounds(quad)
        if (!CropGeometry.isValidConvexQuad(safe)) return
        _uiState.update { it.copy(editingQuad = safe) }
    }

    fun updateEditingCorner(cornerIndex: Int, xNorm: Float, yNorm: Float) {
        _uiState.update { state ->
            val updated = CropGeometry.moveCorner(state.editingQuad, cornerIndex, xNorm, yNorm)
            state.copy(editingQuad = updated)
        }
    }

    fun rotateEditingCard(deltaDegrees: Int) {
        _uiState.update { state ->
            val normalizedDelta = ((deltaDegrees % 360) + 360) % 360
            val stepsCw = (normalizedDelta / 90) % 4
            var nextQuad = state.editingQuad
            repeat(stepsCw) {
                nextQuad = CropGeometry.rotateQuad90(nextQuad, clockwise = true)
            }
            val next = (state.editingRotation + normalizedDelta) % 360
            state.copy(editingRotation = next, editingQuad = nextQuad)
        }
    }

    fun setEditingFilter(filter: ScanFilter) {
        _uiState.update { it.copy(editingFilter = filter) }
    }

    fun resetEditingQuadToFullFrame() {
        _uiState.update { it.copy(editingQuad = CropQuad.FULL) }
    }

    fun autoDetectEditingQuad() {
        val state = _uiState.value
        val target = if (state.activeSide == IdCardSide.FRONT) state.frontSide else state.backSide
        if (target == null) return
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Re-detecting card edges…") }
            val quad = idCardEngine.detectIdCardQuad(target.rawPath, state.editingRotation)
            _uiState.update { it.copy(isProcessing = false, editingQuad = quad) }
        }
    }

    fun quickRotateSide(side: IdCardSide, deltaDegrees: Int) {
        val target = if (side == IdCardSide.FRONT) _uiState.value.frontSide else _uiState.value.backSide
        if (target == null) return
        val normalizedDelta = ((deltaDegrees % 360) + 360) % 360
        val nextRot = (target.rotationDegrees + normalizedDelta) % 360
        var nextQuad = target.quad
        repeat((normalizedDelta / 90) % 4) {
            nextQuad = CropGeometry.rotateQuad90(nextQuad, clockwise = true)
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Rotating ${side.label.lowercase()}…") }
            val updated = idCardEngine.processCardSide(
                rawImagePath = target.rawPath,
                side = side,
                quad = nextQuad,
                rotationDegrees = nextRot,
                filter = target.filter
            )
            _uiState.update { state ->
                if (updated == null) {
                    state.copy(isProcessing = false, statusMessage = "Rotation failed")
                } else {
                    state.copy(
                        frontSide = if (side == IdCardSide.FRONT) updated else state.frontSide,
                        backSide = if (side == IdCardSide.BACK) updated else state.backSide,
                        combinedPreviewPath = null,
                        savedPdfFile = null,
                        savedDocumentId = null,
                        isProcessing = false
                    )
                }
            }
        }
    }

    fun applyManualAdjustment() {
        val state = _uiState.value
        val side = state.activeSide
        val target = if (side == IdCardSide.FRONT) state.frontSide else state.backSide
        if (target == null) return
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Applying crop & rotation…") }
            val processed = idCardEngine.processCardSide(
                rawImagePath = target.rawPath,
                side = side,
                quad = state.editingQuad,
                rotationDegrees = state.editingRotation,
                filter = state.editingFilter
            )
            if (processed == null) {
                _uiState.update { it.copy(isProcessing = false, statusMessage = "Could not apply manual adjustment") }
                return@launch
            }
            _uiState.update { current ->
                current.copy(
                    frontSide = if (side == IdCardSide.FRONT) processed else current.frontSide,
                    backSide = if (side == IdCardSide.BACK) processed else current.backSide,
                    step = IdCardStep.OVERVIEW,
                    combinedPreviewPath = null,
                    savedPdfFile = null,
                    savedDocumentId = null,
                    isProcessing = false,
                    statusMessage = "${side.label} updated"
                )
            }
        }
    }

    fun buildCombinedPreview() {
        val state = _uiState.value
        val front = state.frontSide ?: return
        val back = state.backSide ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Composing Front & Back on 1 A4 page…") }
            val previewFile = File(
                idCardEngine.secureSessionWorkDir,
                "combined_preview_${System.currentTimeMillis()}.jpg"
            )
            val ok = idCardEngine.renderCombinedA4Preview(
                frontPath = front.croppedPath,
                backPath = back.croppedPath,
                outputPreviewFile = previewFile,
                includeLabels = state.includeLabels,
                includeCutGuides = state.includeCutGuides
            )
            _uiState.update {
                if (ok) {
                    it.copy(
                        isProcessing = false,
                        combinedPreviewPath = previewFile.absolutePath,
                        step = IdCardStep.COMBINED_PREVIEW
                    )
                } else {
                    it.copy(isProcessing = false, statusMessage = "Could not compose combined preview")
                }
            }
        }
    }

    fun updateCombineOptions(
        title: String? = null,
        includeLabels: Boolean? = null,
        includeCutGuides: Boolean? = null,
        enablePasswordLock: Boolean? = null,
        pdfPassword: String? = null
    ) {
        val layoutChanged = includeLabels != null || includeCutGuides != null
        _uiState.update {
            it.copy(
                documentTitle = title ?: it.documentTitle,
                includeLabels = includeLabels ?: it.includeLabels,
                includeCutGuides = includeCutGuides ?: it.includeCutGuides,
                enablePasswordLock = enablePasswordLock ?: it.enablePasswordLock,
                pdfPassword = pdfPassword ?: it.pdfPassword
            )
        }
        if (layoutChanged && _uiState.value.step == IdCardStep.COMBINED_PREVIEW) {
            buildCombinedPreview()
        }
    }

    /**
     * Generates and saves the single-page combined ID Card PDF strictly into app-private
     * `filesDir/secure_id_docs/` without auto-uploading or mirroring to external storage.
     */
    fun saveSecureCombinedIdPdf(onSaved: (Long) -> Unit = {}) {
        val state = _uiState.value
        val front = state.frontSide ?: return
        val back = state.backSide ?: return
        if (state.enablePasswordLock && state.pdfPassword.length < 4) {
            _uiState.update { it.copy(statusMessage = "Password must be at least 4 characters") }
            return
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    processingLabel = if (state.enablePasswordLock) "Encrypting & saving ID Card PDF…" else "Saving ID Card PDF securely on device…"
                )
            }
            val cleanTitle = state.documentTitle.trim()
                .ifBlank { FileShareHelper.generateDefaultDocTitle("ID_Card") }
            val result = idCardEngine.generateCombinedIdCardPdf(
                frontPath = front.croppedPath,
                backPath = back.croppedPath,
                title = cleanTitle,
                includeLabels = state.includeLabels,
                includeCutGuides = state.includeCutGuides,
                optionalPassword = if (state.enablePasswordLock) state.pdfPassword else ""
            )
            result.onSuccess { export ->
                val docId = repository.registerSecureIdCardDocument(export, cleanTitle)
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        savedDocumentId = docId,
                        savedPdfFile = export.pdfFile,
                        combinedPreviewPath = export.combinedPreviewFile.absolutePath,
                        statusMessage = if (export.isEncrypted) {
                            "Encrypted ID Card PDF saved securely on this device"
                        } else {
                            "ID Card PDF saved securely on this device"
                        }
                    )
                }
                if (docId != null) onSaved(docId)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        statusMessage = "Save failed: ${err.localizedMessage ?: "Error"}"
                    )
                }
            }
        }
    }

    /**
     * Explicitly exports the saved ID Card PDF to a user-chosen SAF destination
     * ONLY after the user has confirmed the Privacy Consent dialog.
     */
    fun exportSavedIdPdfToUri(destUri: Uri) {
        val pdfFile = _uiState.value.savedPdfFile ?: return
        if (!pdfFile.exists()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, processingLabel = "Exporting ID Card PDF…") }
            val ok = safFolderStorage.saveFileToUri(pdfFile, destUri).isSuccess
            _uiState.update {
                it.copy(
                    isProcessing = false,
                    statusMessage = if (ok) "Exported ID Card PDF to chosen folder" else "Could not export ID Card PDF"
                )
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return IdCardScannerViewModel(
                        repository = container.documentRepository,
                        idCardEngine = container.idCardEngine,
                        safFolderStorage = container.safFolderStorage
                    ) as T
                }
            }
    }
}
