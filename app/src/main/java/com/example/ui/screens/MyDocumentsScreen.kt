package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.FolderEntity
import com.example.data.local.ScannedDocumentEntity
import com.example.data.model.DocumentLibraryFilter
import com.example.data.model.DocumentSortOrder
import com.example.engine.FileShareHelper
import com.example.ui.components.DeleteConfirmDialog
import com.example.ui.components.DocumentGridCard
import com.example.ui.components.DocumentListCard
import com.example.ui.components.EmptyDocumentsView
import com.example.ui.components.MoveToFolderDialog
import com.example.ui.components.RenameDocumentDialog
import com.example.ui.theme.CobaltBlue
import com.example.ui.theme.CobaltBlueSoft
import com.example.ui.viewmodel.MainViewModel
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MyDocumentsScreen(
    viewModel: MainViewModel,
    onScanNew: () -> Unit,
    onOpenDocument: (Long) -> Unit,
    onEditPdfPages: (Long) -> Unit = {}
) {
    val context = LocalContext.current
    val documents by viewModel.filteredDocuments.collectAsStateWithLifecycle()
    val folders by viewModel.allFolders.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val sortOrder by viewModel.sortOrder.collectAsStateWithLifecycle()
    val libraryFilter by viewModel.libraryFilter.collectAsStateWithLifecycle()
    val isGridView by viewModel.isGridView.collectAsStateWithLifecycle()
    val selectedFolderId by viewModel.selectedFolderId.collectAsStateWithLifecycle()
    val isSelectionMode by viewModel.isSelectionMode.collectAsStateWithLifecycle()
    val selectedDocIds by viewModel.selectedDocumentIds.collectAsStateWithLifecycle()

    var sortMenuExpanded by remember { mutableStateOf(false) }
    var renamingDoc by remember { mutableStateOf<ScannedDocumentEntity?>(null) }
    var movingDoc by remember { mutableStateOf<ScannedDocumentEntity?>(null) }
    var deletingDoc by remember { mutableStateOf<ScannedDocumentEntity?>(null) }
    var showBatchMoveDialog by remember { mutableStateOf(false) }
    var showBatchDeleteDialog by remember { mutableStateOf(false) }

    BackHandler(enabled = isSelectionMode) {
        viewModel.clearSelection()
    }

    val importPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importExternalPdf(uri, uri.lastPathSegment, onOpenDocument)
        }
    }

    val activeFolder: FolderEntity? = remember(folders, selectedFolderId) {
        folders.firstOrNull { it.id == selectedFolderId }
    }

    Scaffold(
        modifier = Modifier.testTag("my_documents_screen"),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            if (isSelectionMode) {
                TopAppBar(
                    title = {
                        Text(
                            text = "${selectedDocIds.size} selected",
                            style = MaterialTheme.typography.titleMedium
                        )
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = { viewModel.clearSelection() },
                            modifier = Modifier.testTag("batch_close_selection_button")
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Exit multi-select")
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { viewModel.selectAllVisibleDocuments() },
                            modifier = Modifier.testTag("batch_select_all_button")
                        ) {
                            Icon(Icons.Filled.SelectAll, contentDescription = "Select all")
                        }
                        IconButton(
                            onClick = { showBatchMoveDialog = true },
                            enabled = selectedDocIds.isNotEmpty(),
                            modifier = Modifier.testTag("batch_move_button")
                        ) {
                            Icon(Icons.Filled.DriveFileMove, contentDescription = "Move selected")
                        }
                        IconButton(
                            onClick = { viewModel.batchCopySelected() },
                            enabled = selectedDocIds.isNotEmpty(),
                            modifier = Modifier.testTag("batch_copy_button")
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = "Copy selected")
                        }
                        IconButton(
                            onClick = { viewModel.batchFavoriteSelected(true) },
                            enabled = selectedDocIds.isNotEmpty(),
                            modifier = Modifier.testTag("batch_favorite_button")
                        ) {
                            Icon(Icons.Filled.Star, contentDescription = "Favourite selected", tint = Color(0xFFF59E0B))
                        }
                        IconButton(
                            onClick = { showBatchDeleteDialog = true },
                            enabled = selectedDocIds.isNotEmpty(),
                            modifier = Modifier.testTag("batch_delete_button")
                        ) {
                            Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete selected", tint = MaterialTheme.colorScheme.error)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = CobaltBlueSoft.copy(alpha = 0.7f))
                )
            } else {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = activeFolder?.name ?: "My Documents",
                                style = MaterialTheme.typography.titleLarge
                            )
                            Text(
                                text = "${documents.size} PDF document(s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { viewModel.toggleSelectionMode() },
                            modifier = Modifier.testTag("documents_multiselect_button")
                        ) {
                            Icon(Icons.Filled.Checklist, contentDescription = "Multi-select documents")
                        }
                        IconButton(
                            onClick = { importPdfLauncher.launch(arrayOf("application/pdf")) },
                            modifier = Modifier.testTag("documents_import_pdf_button")
                        ) {
                            Icon(Icons.Filled.UploadFile, contentDescription = "Import external PDF", tint = CobaltBlue)
                        }
                        IconButton(
                            onClick = { viewModel.toggleGridView() },
                            modifier = Modifier.testTag("documents_toggle_grid_button")
                        ) {
                            Icon(
                                imageVector = if (isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView,
                                contentDescription = "Toggle layout"
                            )
                        }
                        Box {
                            IconButton(onClick = { sortMenuExpanded = true }) {
                                Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort documents")
                            }
                            DropdownMenu(expanded = sortMenuExpanded, onDismissRequest = { sortMenuExpanded = false }) {
                                DocumentSortOrder.entries.forEach { order ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = order.label,
                                                color = if (order == sortOrder) CobaltBlue else MaterialTheme.colorScheme.onSurface
                                            )
                                        },
                                        onClick = {
                                            viewModel.updateSortOrder(order)
                                            sortMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .padding(horizontal = 20.dp)
        ) {
            // Search input
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { viewModel.updateSearchQuery(it) },
                placeholder = { Text("Search by title or OCR text…") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.updateSearchQuery("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("documents_search_input")
            )

            Spacer(modifier = Modifier.height(10.dp))

            // All / Recent / Favourites Library Tabs
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(DocumentLibraryFilter.entries) { filter ->
                    FilterChip(
                        selected = libraryFilter == filter,
                        onClick = { viewModel.updateLibraryFilter(filter) },
                        label = { Text(filter.label) },
                        modifier = Modifier.testTag("library_filter_${filter.name.lowercase()}")
                    )
                }
            }

            // Active folder filter chip
            if (activeFolder != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = CobaltBlueSoft,
                    border = BorderStroke(1.dp, CobaltBlue.copy(alpha = 0.25f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Folder: ${activeFolder.name}",
                            style = MaterialTheme.typography.labelMedium,
                            color = CobaltBlue
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        IconButton(
                            onClick = { viewModel.selectFolder(null) },
                            modifier = Modifier.size(20.dp)
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear folder filter", tint = CobaltBlue, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (documents.isEmpty()) {
                EmptyDocumentsView(
                    title = when {
                        searchQuery.isNotBlank() -> "No matching documents"
                        libraryFilter == DocumentLibraryFilter.FAVORITES -> "No favourite documents yet"
                        else -> "Your library is empty"
                    },
                    subtitle = when {
                        searchQuery.isNotBlank() -> "Try searching another keyword or clearing the filter."
                        libraryFilter == DocumentLibraryFilter.FAVORITES -> "Mark any PDF as a Favourite from its menu to access it quickly."
                        else -> "Scan documents with your camera or import PDFs from device storage."
                    },
                    primaryActionLabel = if (searchQuery.isBlank() && libraryFilter == DocumentLibraryFilter.ALL) "Scan Document" else null,
                    onPrimaryAction = if (searchQuery.isBlank() && libraryFilter == DocumentLibraryFilter.ALL) onScanNew else null
                )
            } else if (isGridView) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(bottom = 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(documents, key = { it.id }) { doc ->
                        DocumentGridCard(
                            document = doc,
                            onClick = { onOpenDocument(doc.id) },
                            onShare = { FileShareHelper.sharePdf(context, File(doc.pdfPath), doc.title) },
                            onRename = { renamingDoc = doc },
                            onMoveToFolder = { movingDoc = doc },
                            onDelete = { deletingDoc = doc },
                            onCopy = { viewModel.copyDocument(doc.id) },
                            onEditPdfPages = { onEditPdfPages(doc.id) },
                            onToggleFavorite = { viewModel.toggleFavorite(doc.id) },
                            selectionMode = isSelectionMode,
                            isSelected = doc.id in selectedDocIds,
                            onToggleSelect = { viewModel.toggleDocumentSelection(doc.id) }
                        )
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(documents, key = { it.id }) { doc ->
                        DocumentListCard(
                            document = doc,
                            onClick = { onOpenDocument(doc.id) },
                            onShare = { FileShareHelper.sharePdf(context, File(doc.pdfPath), doc.title) },
                            onRename = { renamingDoc = doc },
                            onMoveToFolder = { movingDoc = doc },
                            onDelete = { deletingDoc = doc },
                            onCopy = { viewModel.copyDocument(doc.id) },
                            onEditPdfPages = { onEditPdfPages(doc.id) },
                            onToggleFavorite = { viewModel.toggleFavorite(doc.id) },
                            selectionMode = isSelectionMode,
                            isSelected = doc.id in selectedDocIds,
                            onToggleSelect = { viewModel.toggleDocumentSelection(doc.id) }
                        )
                    }
                }
            }
        }
    }

    renamingDoc?.let { doc ->
        RenameDocumentDialog(
            currentTitle = doc.title,
            onDismiss = { renamingDoc = null },
            onConfirm = { newTitle ->
                viewModel.renameDocument(doc.id, newTitle)
                renamingDoc = null
            }
        )
    }

    movingDoc?.let { doc ->
        MoveToFolderDialog(
            folders = folders,
            currentFolderId = doc.folderId,
            onDismiss = { movingDoc = null },
            onSelectFolder = { folderId ->
                viewModel.moveDocumentToFolder(doc.id, folderId)
                movingDoc = null
            }
        )
    }

    deletingDoc?.let { doc ->
        DeleteConfirmDialog(
            title = "Delete Document",
            message = "Delete \"${doc.title}\" permanently?",
            onDismiss = { deletingDoc = null },
            onConfirm = {
                viewModel.deleteDocument(doc.id)
                deletingDoc = null
            }
        )
    }

    if (showBatchMoveDialog) {
        MoveToFolderDialog(
            folders = folders,
            currentFolderId = null,
            onDismiss = { showBatchMoveDialog = false },
            onSelectFolder = { folderId ->
                viewModel.batchMoveSelected(folderId)
                showBatchMoveDialog = false
            }
        )
    }

    if (showBatchDeleteDialog) {
        DeleteConfirmDialog(
            title = "Delete ${selectedDocIds.size} Document(s)?",
            message = "The selected PDFs and their local files will be permanently removed.",
            onDismiss = { showBatchDeleteDialog = false },
            onConfirm = {
                viewModel.batchDeleteSelected()
                showBatchDeleteDialog = false
            }
        )
    }
}
