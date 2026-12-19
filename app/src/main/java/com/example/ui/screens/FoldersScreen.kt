package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.FolderEntity
import com.example.ui.components.CreateEditFolderDialog
import com.example.ui.components.DeleteConfirmDialog
import com.example.ui.components.EmptyDocumentsView
import com.example.ui.theme.CobaltBlue
import com.example.ui.theme.CobaltBlueSoft
import com.example.ui.viewmodel.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoldersScreen(
    viewModel: MainViewModel,
    onOpenFolderDocuments: (Long) -> Unit
) {
    val visibleFolders by viewModel.visibleFolders.collectAsStateWithLifecycle()
    val allFoldersWithCount by viewModel.foldersWithCount.collectAsStateWithLifecycle()
    val activeParentFolderId by viewModel.activeParentFolderId.collectAsStateWithLifecycle()

    var showCreateDialog by remember { mutableStateOf(false) }
    var editingFolder by remember { mutableStateOf<FolderEntity?>(null) }
    var deletingFolder by remember { mutableStateOf<FolderEntity?>(null) }

    val activeParentItem = remember(allFoldersWithCount, activeParentFolderId) {
        allFoldersWithCount.firstOrNull { it.folder.id == activeParentFolderId }
    }

    BackHandler(enabled = activeParentFolderId != null) {
        viewModel.navigateUpOneFolderLevel()
    }

    Scaffold(
        modifier = Modifier.testTag("folders_screen"),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = activeParentItem?.folder?.name ?: "Folders",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (activeParentItem != null) {
                                "${visibleFolders.size} subfolder(s) · ${activeParentItem.documentCount} document(s)"
                            } else {
                                "${visibleFolders.size} folder(s)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    if (activeParentFolderId != null) {
                        IconButton(
                            onClick = { viewModel.navigateUpOneFolderLevel() },
                            modifier = Modifier.testTag("folders_navigate_up_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Parent folder")
                        }
                    }
                },
                actions = {
                    Button(
                        onClick = { showCreateDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                        modifier = Modifier
                            .padding(end = 12.dp)
                            .testTag("create_folder_button")
                    ) {
                        Icon(Icons.Filled.CreateNewFolder, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (activeParentFolderId != null) "Subfolder" else "New")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (activeParentItem != null) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = CobaltBlueSoft.copy(alpha = 0.6f)),
                    border = BorderStroke(1.dp, CobaltBlue.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Description, null, tint = CobaltBlue)
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "Documents in ${activeParentItem.folder.name}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = CobaltBlue
                                )
                                Text(
                                    text = "${activeParentItem.documentCount} PDF(s) saved here",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = { onOpenFolderDocuments(activeParentItem.folder.id) },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.testTag("open_active_folder_docs_button")
                        ) {
                            Text("View PDFs")
                        }
                    }
                }
            }

            if (visibleFolders.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    EmptyDocumentsView(
                        title = if (activeParentItem != null) "No subfolders inside ${activeParentItem.folder.name}" else stringResource(R.string.empty_folders_title),
                        subtitle = if (activeParentItem != null) {
                            "Create nested subfolders to organize documents by year, category, or client."
                        } else {
                            stringResource(R.string.empty_folders_desc)
                        },
                        primaryActionLabel = if (activeParentItem != null) "Create Subfolder" else "Create First Folder",
                        onPrimaryAction = { showCreateDialog = true }
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(visibleFolders, key = { it.folder.id }) { item ->
                        var menuExpanded by remember { mutableStateOf(false) }
                        val accent = Color(item.folder.colorArgb)

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("folder_card_${item.folder.id}")
                                .clickable {
                                    if (item.subfolderCount > 0) {
                                        viewModel.navigateToParentFolder(item.folder.id)
                                    } else {
                                        onOpenFolderDocuments(item.folder.id)
                                    }
                                },
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(46.dp)
                                            .clip(RoundedCornerShape(13.dp))
                                            .background(accent.copy(alpha = 0.14f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Folder,
                                            contentDescription = item.folder.name,
                                            tint = accent,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }

                                    Box {
                                        IconButton(
                                            onClick = { menuExpanded = true },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Filled.MoreVert, contentDescription = "Folder options")
                                        }
                                        DropdownMenu(
                                            expanded = menuExpanded,
                                            onDismissRequest = { menuExpanded = false }
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("View Documents") },
                                                leadingIcon = { Icon(Icons.Filled.Description, null) },
                                                onClick = {
                                                    menuExpanded = false
                                                    onOpenFolderDocuments(item.folder.id)
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Open / Add Subfolders") },
                                                leadingIcon = { Icon(Icons.Filled.FolderOpen, null) },
                                                onClick = {
                                                    menuExpanded = false
                                                    viewModel.navigateToParentFolder(item.folder.id)
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Edit Folder") },
                                                leadingIcon = { Icon(Icons.Filled.Edit, null) },
                                                onClick = {
                                                    menuExpanded = false
                                                    editingFolder = item.folder
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                                                leadingIcon = {
                                                    Icon(Icons.Filled.DeleteOutline, null, tint = MaterialTheme.colorScheme.error)
                                                },
                                                onClick = {
                                                    menuExpanded = false
                                                    deletingFolder = item.folder
                                                }
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(14.dp))

                                Text(
                                    text = item.folder.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = buildString {
                                        append("${item.documentCount} ${if (item.documentCount == 1) "doc" else "docs"}")
                                        if (item.subfolderCount > 0) {
                                            append(" · ${item.subfolderCount} ${if (item.subfolderCount == 1) "subfolder" else "subfolders"}")
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateEditFolderDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, color ->
                viewModel.createFolder(name, color, parentFolderId = activeParentFolderId)
                showCreateDialog = false
            }
        )
    }

    editingFolder?.let { folder ->
        CreateEditFolderDialog(
            initialName = folder.name,
            initialColor = folder.colorArgb,
            isEditing = true,
            onDismiss = { editingFolder = null },
            onConfirm = { name, color ->
                viewModel.updateFolder(folder.id, name, color)
                editingFolder = null
            }
        )
    }

    deletingFolder?.let { folder ->
        DeleteConfirmDialog(
            title = "Delete Folder",
            message = "Delete folder \"${folder.name}\"? Documents and subfolders inside will remain safely preserved.",
            onDismiss = { deletingFolder = null },
            onConfirm = {
                viewModel.deleteFolder(folder.id)
                deletingFolder = null
            }
        )
    }
}
