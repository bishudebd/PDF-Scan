package com.example.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.data.local.FolderEntity
import com.example.data.local.FolderWithCount
import com.example.data.local.PreferencesManager
import com.example.data.local.ScannedDocumentEntity
import com.example.data.local.UserSettings
import com.example.data.model.DocumentLibraryFilter
import com.example.data.model.DocumentSortOrder
import com.example.data.repository.DocumentRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(
    private val repository: DocumentRepository,
    private val preferencesManager: PreferencesManager
) : ViewModel() {

    val userSettings: StateFlow<UserSettings?> = preferencesManager.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val recentDocuments: StateFlow<List<ScannedDocumentEntity>> =
        repository.observeRecentDocuments(limit = 6)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allDocuments: StateFlow<List<ScannedDocumentEntity>> =
        repository.observeAllDocuments()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val foldersWithCount: StateFlow<List<FolderWithCount>> =
        repository.observeFoldersWithCount()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allFolders: StateFlow<List<FolderEntity>> =
        repository.observeAllFolders()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _sortOrder = MutableStateFlow(DocumentSortOrder.NEWEST)
    val sortOrder: StateFlow<DocumentSortOrder> = _sortOrder.asStateFlow()

    private val _libraryFilter = MutableStateFlow(DocumentLibraryFilter.ALL)
    val libraryFilter: StateFlow<DocumentLibraryFilter> = _libraryFilter.asStateFlow()

    private val _isGridView = MutableStateFlow(false)
    val isGridView: StateFlow<Boolean> = _isGridView.asStateFlow()

    private val _selectedFolderId = MutableStateFlow<Long?>(null)
    val selectedFolderId: StateFlow<Long?> = _selectedFolderId.asStateFlow()

    // Subfolder hierarchy navigation inside FoldersScreen (null = root level)
    private val _activeParentFolderId = MutableStateFlow<Long?>(null)
    val activeParentFolderId: StateFlow<Long?> = _activeParentFolderId.asStateFlow()

    // Multi-select state for batch move / copy / favourite / delete
    private val _isSelectionMode = MutableStateFlow(false)
    val isSelectionMode: StateFlow<Boolean> = _isSelectionMode.asStateFlow()

    private val _selectedDocumentIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedDocumentIds: StateFlow<Set<Long>> = _selectedDocumentIds.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    val visibleFolders: StateFlow<List<FolderWithCount>> = combine(
        foldersWithCount,
        _activeParentFolderId
    ) { folders, parentId ->
        folders.filter { it.folder.parentFolderId == parentId }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filteredDocuments: StateFlow<List<ScannedDocumentEntity>> = combine(
        allDocuments,
        _searchQuery,
        _sortOrder,
        _selectedFolderId,
        _libraryFilter
    ) { docs, query, sort, folderId, filter ->
        val folderFiltered = if (folderId != null) {
            docs.filter { it.folderId == folderId }
        } else {
            docs
        }
        val tabFiltered = when (filter) {
            DocumentLibraryFilter.ALL -> folderFiltered
            DocumentLibraryFilter.RECENT -> folderFiltered.sortedByDescending { it.updatedAt }.take(15)
            DocumentLibraryFilter.FAVORITES -> folderFiltered.filter { it.isFavorite }
        }
        val queryFiltered = if (query.isBlank()) {
            tabFiltered
        } else {
            val q = query.trim().lowercase()
            tabFiltered.filter {
                it.title.lowercase().contains(q) || it.ocrText.lowercase().contains(q)
            }
        }
        when (sort) {
            DocumentSortOrder.NEWEST -> queryFiltered.sortedByDescending { it.updatedAt }
            DocumentSortOrder.OLDEST -> queryFiltered.sortedBy { it.updatedAt }
            DocumentSortOrder.NAME_ASC -> queryFiltered.sortedBy { it.title.lowercase() }
            DocumentSortOrder.SIZE_DESC -> queryFiltered.sortedByDescending { it.fileSizeBytes }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun completeOnboarding() {
        viewModelScope.launch {
            preferencesManager.setOnboardingCompleted(true)
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun updateSortOrder(order: DocumentSortOrder) {
        _sortOrder.value = order
    }

    fun updateLibraryFilter(filter: DocumentLibraryFilter) {
        _libraryFilter.value = filter
    }

    fun toggleGridView() {
        _isGridView.value = !_isGridView.value
    }

    fun selectFolder(folderId: Long?) {
        _selectedFolderId.value = folderId
    }

    fun navigateToParentFolder(parentFolderId: Long?) {
        _activeParentFolderId.value = parentFolderId
    }

    fun navigateUpOneFolderLevel(): Boolean {
        val currentId = _activeParentFolderId.value ?: return false
        val currentFolder = allFolders.value.firstOrNull { it.id == currentId }
        _activeParentFolderId.value = currentFolder?.parentFolderId
        return true
    }

    // --- MULTI-SELECT MODE ---
    fun toggleSelectionMode() {
        val next = !_isSelectionMode.value
        _isSelectionMode.value = next
        if (!next) _selectedDocumentIds.value = emptySet()
    }

    fun clearSelection() {
        _isSelectionMode.value = false
        _selectedDocumentIds.value = emptySet()
    }

    fun toggleDocumentSelection(documentId: Long) {
        val current = _selectedDocumentIds.value.toMutableSet()
        if (current.contains(documentId)) current.remove(documentId) else current.add(documentId)
        _selectedDocumentIds.value = current
        _isSelectionMode.value = current.isNotEmpty()
    }

    fun selectAllVisibleDocuments() {
        val ids = filteredDocuments.value.map { it.id }.toSet()
        if (ids.isNotEmpty()) {
            _selectedDocumentIds.value = ids
            _isSelectionMode.value = true
        }
    }

    fun batchMoveSelected(folderId: Long?) {
        val ids = _selectedDocumentIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.moveDocumentsToFolder(ids, folderId)
            clearSelection()
            _statusMessage.value = if (folderId == null) {
                "Removed ${ids.size} document(s) from folder"
            } else {
                "Moved ${ids.size} document(s) to folder"
            }
        }
    }

    fun batchCopySelected() {
        val ids = _selectedDocumentIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val copied = repository.copyDocuments(ids)
            clearSelection()
            _statusMessage.value = "Copied ${copied.size} document(s)"
        }
    }

    fun batchFavoriteSelected(isFavorite: Boolean) {
        val ids = _selectedDocumentIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.setDocumentsFavorite(ids, isFavorite)
            clearSelection()
            _statusMessage.value = if (isFavorite) {
                "Added ${ids.size} document(s) to Favourites"
            } else {
                "Removed ${ids.size} document(s) from Favourites"
            }
        }
    }

    fun batchDeleteSelected() {
        val ids = _selectedDocumentIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.deleteDocuments(ids)
            clearSelection()
            _statusMessage.value = "Deleted ${ids.size} document(s)"
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun postMessage(msg: String) {
        _statusMessage.value = msg
    }

    fun toggleFavorite(documentId: Long) {
        viewModelScope.launch {
            val nowFav = repository.toggleDocumentFavorite(documentId)
            _statusMessage.value = if (nowFav) "Added to Favourites" else "Removed from Favourites"
        }
    }

    fun copyDocument(documentId: Long) {
        viewModelScope.launch {
            val newId = repository.copyDocument(documentId)
            _statusMessage.value = if (newId != null) "Document copied" else "Could not copy document"
        }
    }

    fun renameDocument(documentId: Long, newTitle: String) {
        viewModelScope.launch {
            repository.renameDocument(documentId, newTitle)
            _statusMessage.value = "Document renamed"
        }
    }

    fun deleteDocument(documentId: Long) {
        viewModelScope.launch {
            repository.deleteDocument(documentId)
            _statusMessage.value = "Document deleted"
        }
    }

    fun moveDocumentToFolder(documentId: Long, folderId: Long?) {
        viewModelScope.launch {
            repository.moveDocumentToFolder(documentId, folderId)
            _statusMessage.value = if (folderId == null) "Removed from folder" else "Moved to folder"
        }
    }

    fun createFolder(name: String, colorArgb: Long, parentFolderId: Long? = _activeParentFolderId.value) {
        viewModelScope.launch {
            if (name.isNotBlank()) {
                repository.createFolder(name, colorArgb, parentFolderId)
                _statusMessage.value = if (parentFolderId != null) {
                    "Subfolder \"$name\" created"
                } else {
                    "Folder \"$name\" created"
                }
            }
        }
    }

    fun updateFolder(folderId: Long, name: String, colorArgb: Long) {
        viewModelScope.launch {
            if (name.isNotBlank()) {
                repository.updateFolder(folderId, name, colorArgb)
                _statusMessage.value = "Folder updated"
            }
        }
    }

    fun deleteFolder(folderId: Long) {
        viewModelScope.launch {
            repository.deleteFolder(folderId)
            if (_selectedFolderId.value == folderId) _selectedFolderId.value = null
            if (_activeParentFolderId.value == folderId) _activeParentFolderId.value = null
            _statusMessage.value = "Folder deleted"
        }
    }

    fun importExternalPdf(uri: Uri, displayName: String?, onImported: (Long) -> Unit) {
        viewModelScope.launch {
            val id = repository.importExternalPdfUri(uri, displayName)
            if (id != null) {
                _statusMessage.value = "PDF imported to My Documents"
                onImported(id)
            } else {
                _statusMessage.value = "Could not import selected PDF"
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return MainViewModel(container.documentRepository, container.preferencesManager) as T
                }
            }
    }
}
