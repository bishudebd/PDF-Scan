package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Highlight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.TextSnippet
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.ExportImageFormat
import com.example.engine.FileShareHelper
import com.example.engine.PrivacyGuard
import com.example.ui.components.DeleteConfirmDialog
import com.example.ui.components.MoveToFolderDialog
import com.example.ui.components.PdfPasswordPromptDialog
import com.example.ui.components.PrivacyConsentDialog
import com.example.ui.components.ProcessingOverlay
import com.example.ui.components.RenameDocumentDialog
import com.example.ui.theme.CobaltBlue
import com.example.ui.viewmodel.ActivePdfTool
import com.example.ui.viewmodel.PdfPreviewViewModel
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfPreviewScreen(
    viewModel: PdfPreviewViewModel,
    onBack: () -> Unit,
    onEditDocument: (Long) -> Unit,
    onEditPdfPages: (Long) -> Unit,
    onOpenToolForDocument: (ActivePdfTool, Long) -> Unit
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var menuExpanded by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showMoveDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showJumpPageDialog by remember { mutableStateOf(false) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var pendingPrivacyAction by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    val saveCopyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { destUri ->
        if (destUri != null) {
            viewModel.savePdfCopyToUri(destUri)
        }
    }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    val docWithPages = state.documentWithPages
    val totalPages = state.totalPdfPages.coerceAtLeast(docWithPages?.orderedPages?.size ?: 0)
    val pagerState = rememberPagerState(pageCount = { totalPages.coerceAtLeast(1) })

    // Pre-fetch current page and immediate neighbors smoothly while staying memory-bounded
    LaunchedEffect(pagerState.currentPage, totalPages, state.requiresPassword) {
        if (!state.requiresPassword && totalPages > 0) {
            viewModel.requestPageRender(pagerState.currentPage)
            if (pagerState.currentPage + 1 < totalPages) {
                viewModel.requestPageRender(pagerState.currentPage + 1)
            }
            if (pagerState.currentPage - 1 >= 0) {
                viewModel.requestPageRender(pagerState.currentPage - 1)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.testTag("pdf_preview_screen"),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = docWithPages?.document?.title ?: "PDF Reader",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (docWithPages != null) {
                                Text(
                                    text = "${FileShareHelper.formatFileSize(docWithPages.document.fileSizeBytes)} · ${totalPages.coerceAtLeast(1)} page(s)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        if (docWithPages != null) {
                            val isIdentityDoc = PrivacyGuard.isIdentityDocument(
                                pdfPath = docWithPages.document.pdfPath,
                                title = docWithPages.document.title,
                                ocrText = docWithPages.document.ocrText
                            )
                            IconButton(
                                onClick = {
                                    val doExport = { saveCopyLauncher.launch("${docWithPages.document.title}.pdf") }
                                    if (isIdentityDoc) {
                                        pendingPrivacyAction = "Export Identity Document" to doExport
                                    } else {
                                        doExport()
                                    }
                                },
                                modifier = Modifier.testTag("reader_save_as_button")
                            ) {
                                Icon(Icons.Filled.SaveAlt, contentDescription = "Save PDF to Folder", tint = CobaltBlue)
                            }
                            IconButton(
                                onClick = {
                                    val doShare: () -> Unit = {
                                        val ok = FileShareHelper.sharePdf(
                                            context,
                                            File(docWithPages.document.pdfPath),
                                            docWithPages.document.title
                                        )
                                        if (!ok) {
                                            coroutineScope.launch {
                                                snackbarHostState.showSnackbar("Unable to share PDF file.")
                                            }
                                        }
                                    }
                                    if (isIdentityDoc) {
                                        pendingPrivacyAction = "Share Identity Document" to doShare
                                    } else {
                                        doShare()
                                    }
                                },
                                modifier = Modifier.testTag("preview_share_pdf_button")
                            ) {
                                Icon(Icons.Filled.Share, contentDescription = "Share PDF", tint = CobaltBlue)
                            }
                            Box {
                                IconButton(onClick = { menuExpanded = true }) {
                                    Icon(Icons.Filled.MoreVert, contentDescription = "More options")
                                }
                                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Edit PDF Pages (Insert, Reorder, Crop)") },
                                        leadingIcon = { Icon(Icons.Filled.EditNote, null, tint = CobaltBlue) },
                                        onClick = {
                                            menuExpanded = false
                                            onEditPdfPages(docWithPages.document.id)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Rotate, Reorder & Delete Pages") },
                                        leadingIcon = { Icon(Icons.Filled.SwapVert, null) },
                                        onClick = {
                                            menuExpanded = false
                                            onOpenToolForDocument(ActivePdfTool.ORGANIZE_PAGES, docWithPages.document.id)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Add Text to PDF") },
                                        leadingIcon = { Icon(Icons.Filled.TextFields, null) },
                                        onClick = {
                                            menuExpanded = false
                                            onOpenToolForDocument(ActivePdfTool.ADD_TEXT, docWithPages.document.id)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Highlight PDF") },
                                        leadingIcon = { Icon(Icons.Filled.Highlight, null) },
                                        onClick = {
                                            menuExpanded = false
                                            onOpenToolForDocument(ActivePdfTool.HIGHLIGHT, docWithPages.document.id)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Protect with Password") },
                                        leadingIcon = { Icon(Icons.Filled.Lock, null) },
                                        onClick = {
                                            menuExpanded = false
                                            onOpenToolForDocument(ActivePdfTool.PROTECT_PDF, docWithPages.document.id)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Rename") },
                                        leadingIcon = { Icon(Icons.Filled.DriveFileRenameOutline, null) },
                                        onClick = { menuExpanded = false; showRenameDialog = true }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Move to Folder") },
                                        leadingIcon = { Icon(Icons.Filled.DriveFileMove, null) },
                                        onClick = { menuExpanded = false; showMoveDialog = true }
                                    )
                                    if (docWithPages.orderedPages.isNotEmpty()) {
                                        DropdownMenuItem(
                                            text = { Text("Re-Enhance / Filter") },
                                            leadingIcon = { Icon(Icons.Filled.Edit, null) },
                                            onClick = {
                                                menuExpanded = false
                                                onEditDocument(docWithPages.document.id)
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Delete Document", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = { Icon(Icons.Filled.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                                        onClick = { menuExpanded = false; showDeleteDialog = true }
                                    )
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
                )
            },
            bottomBar = {
                if (docWithPages != null && state.pdfErrorTitle == null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 8.dp
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                        ) {
                            // Dedicated PDF Reader Page Navigation & Zoom Bar
                            if (totalPages > 0 && !state.requiresPassword) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            onClick = {
                                                if (pagerState.currentPage > 0) {
                                                    coroutineScope.launch {
                                                        pagerState.animateScrollToPage(pagerState.currentPage - 1)
                                                    }
                                                }
                                            },
                                            enabled = pagerState.currentPage > 0,
                                            modifier = Modifier.testTag("reader_prev_page_button")
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous page")
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = CobaltBlue.copy(alpha = 0.12f),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable { if (totalPages > 1) showJumpPageDialog = true }
                                                .testTag("reader_page_indicator")
                                        ) {
                                            Text(
                                                text = "Page ${pagerState.currentPage + 1} / $totalPages",
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = CobaltBlue,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                if (pagerState.currentPage < totalPages - 1) {
                                                    coroutineScope.launch {
                                                        pagerState.animateScrollToPage(pagerState.currentPage + 1)
                                                    }
                                                }
                                            },
                                            enabled = pagerState.currentPage < totalPages - 1,
                                            modifier = Modifier.testTag("reader_next_page_button")
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next page")
                                        }
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            onClick = { zoomScale = (zoomScale - 0.25f).coerceAtLeast(1f) },
                                            enabled = zoomScale > 1f
                                        ) {
                                            Icon(Icons.Filled.ZoomOut, contentDescription = "Zoom out")
                                        }
                                        Text(
                                            text = "${(zoomScale * 100).roundToInt()}%",
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                        IconButton(
                                            onClick = { zoomScale = (zoomScale + 0.25f).coerceAtMost(3f) },
                                            enabled = zoomScale < 3f
                                        ) {
                                            Icon(Icons.Filled.ZoomIn, contentDescription = "Zoom in")
                                        }
                                    }
                                }
                            }

                            // Quick Tool Actions Row
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                PreviewBottomAction(
                                    icon = Icons.Filled.EditNote,
                                    label = "Edit PDF",
                                    testTag = "preview_action_edit_pdf",
                                    onClick = { onEditPdfPages(docWithPages.document.id) }
                                )
                                PreviewBottomAction(
                                    icon = Icons.Filled.TextFields,
                                    label = "Text",
                                    testTag = "preview_action_text",
                                    onClick = { onOpenToolForDocument(ActivePdfTool.ADD_TEXT, docWithPages.document.id) }
                                )
                                PreviewBottomAction(
                                    icon = Icons.Filled.Highlight,
                                    label = "Highlight",
                                    testTag = "preview_action_highlight",
                                    onClick = { onOpenToolForDocument(ActivePdfTool.HIGHLIGHT, docWithPages.document.id) }
                                )
                                PreviewBottomAction(
                                    icon = Icons.Filled.Draw,
                                    label = "Sign",
                                    testTag = "preview_action_sign",
                                    onClick = { onOpenToolForDocument(ActivePdfTool.SIGN, docWithPages.document.id) }
                                )
                                PreviewBottomAction(
                                    icon = Icons.Filled.Collections,
                                    label = "JPG",
                                    testTag = "preview_action_export_img",
                                    onClick = { showExportDialog = true }
                                )
                                PreviewBottomAction(
                                    icon = Icons.Filled.TextSnippet,
                                    label = "OCR",
                                    testTag = "preview_action_ocr",
                                    onClick = { viewModel.runOcrOnPage(pagerState.currentPage) }
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when {
                    state.pdfErrorTitle != null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(56.dp)
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = state.pdfErrorTitle ?: "Unable to Open PDF",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = state.pdfErrorDetail ?: "This PDF appears corrupted or unsupported.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                            Button(onClick = onBack, shape = RoundedCornerShape(14.dp)) {
                                Text("Go Back")
                            }
                        }
                    }
                    state.requiresPassword -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = null,
                                tint = CobaltBlue,
                                modifier = Modifier.size(52.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Encrypted PDF",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Enter the document password to unlock and read pages.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                    totalPages > 0 -> {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize()
                        ) { pageIndex ->
                            // Depend on renderedPageVersion so Compose re-reads freshly rendered LRU page bitmaps
                            val version = state.renderedPageVersion
                            val bitmap = remember(pageIndex, version) {
                                viewModel.getCachedPageBitmap(pageIndex)
                            }
                            LaunchedEffect(pageIndex, version) {
                                if (bitmap == null) {
                                    viewModel.requestPageRender(pageIndex)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp)
                                    .pointerInput(Unit) {
                                        detectTransformGestures { _, _, zoom, _ ->
                                            if (zoom != 1f) {
                                                zoomScale = (zoomScale * zoom).coerceIn(1f, 3f)
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    shadowElevation = 4.dp,
                                    color = Color.White,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            scaleX = zoomScale
                                            scaleY = zoomScale
                                        }
                                ) {
                                    if (bitmap != null && !bitmap.isRecycled) {
                                        Image(
                                            bitmap = bitmap.asImageBitmap(),
                                            contentDescription = "PDF Page ${pageIndex + 1}",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier.fillMaxSize(),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                CircularProgressIndicator(color = CobaltBlue)
                                                Spacer(modifier = Modifier.height(10.dp))
                                                Text(
                                                    text = "Rendering page ${pageIndex + 1}…",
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
                }
            }
        }

        ProcessingOverlay(
            visible = state.isBusy,
            label = state.busyMessage,
            progress = state.busyProgress
        )
    }

    if (state.requiresPassword && docWithPages != null) {
        PdfPasswordPromptDialog(
            fileName = docWithPages.document.title,
            errorText = state.passwordError,
            onDismiss = onBack,
            onSubmitPassword = { pwd -> viewModel.submitPdfPassword(pwd) }
        )
    }

    if (showJumpPageDialog && totalPages > 1) {
        var sliderPos by remember(pagerState.currentPage) {
            mutableFloatStateOf((pagerState.currentPage + 1).toFloat())
        }
        AlertDialog(
            onDismissRequest = { showJumpPageDialog = false },
            title = { Text("Jump to Page", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Page ${sliderPos.roundToInt()} of $totalPages",
                        style = MaterialTheme.typography.titleMedium,
                        color = CobaltBlue
                    )
                    Slider(
                        value = sliderPos,
                        onValueChange = { sliderPos = it },
                        valueRange = 1f..totalPages.toFloat(),
                        steps = (totalPages - 2).coerceAtLeast(0)
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = (sliderPos.roundToInt() - 1).coerceIn(0, totalPages - 1)
                        showJumpPageDialog = false
                        coroutineScope.launch { pagerState.animateScrollToPage(target) }
                    }
                ) {
                    Text("Go")
                }
            },
            dismissButton = {
                TextButton(onClick = { showJumpPageDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showRenameDialog && docWithPages != null) {
        RenameDocumentDialog(
            currentTitle = docWithPages.document.title,
            onDismiss = { showRenameDialog = false },
            onConfirm = { newTitle ->
                showRenameDialog = false
                viewModel.renameDocument(newTitle)
            }
        )
    }

    if (showMoveDialog && docWithPages != null) {
        MoveToFolderDialog(
            folders = folders,
            currentFolderId = docWithPages.document.folderId,
            onDismiss = { showMoveDialog = false },
            onSelectFolder = { folderId ->
                showMoveDialog = false
                viewModel.moveToFolder(folderId)
            }
        )
    }

    if (showDeleteDialog && docWithPages != null) {
        DeleteConfirmDialog(
            title = "Delete Document?",
            message = "\"${docWithPages.document.title}\" and its local PDF will be permanently deleted.",
            onDismiss = { showDeleteDialog = false },
            onConfirm = {
                showDeleteDialog = false
                viewModel.deleteDocument(onBack)
            }
        )
    }

    if (showExportDialog) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text("Export PDF Pages as Images", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    "Choose format to render all $totalPages page(s) and share or save.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        showExportDialog = false
                        viewModel.exportAsImages(ExportImageFormat.PNG) { files, fmt ->
                            FileShareHelper.shareImages(context, files, fmt.mimeType)
                        }
                    }) {
                        Text("PNG")
                    }
                    Button(onClick = {
                        showExportDialog = false
                        viewModel.exportAsImages(ExportImageFormat.JPG) { files, fmt ->
                            FileShareHelper.shareImages(context, files, fmt.mimeType)
                        }
                    }) {
                        Text("JPG")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (state.showOcrSheet) {
        ModalBottomSheet(onDismissRequest = { viewModel.dismissOcrSheet() }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Extracted OCR Text", style = MaterialTheme.typography.titleLarge)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                ) {
                    Text(
                        text = state.extractedOcrText.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            FileShareHelper.copyToClipboard(context, "OCR Text", state.extractedOcrText.orEmpty())
                            viewModel.dismissOcrSheet()
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.ContentCopy, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copy")
                    }
                    Button(
                        onClick = {
                            FileShareHelper.shareText(
                                context = context,
                                text = state.extractedOcrText.orEmpty(),
                                title = docWithPages?.document?.title ?: "OCR Text"
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Share, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Share Text")
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }

    pendingPrivacyAction?.let { (label, action) ->
        val labels = docWithPages?.let {
            PrivacyGuard.detectSensitiveLabels(it.document.title + " " + it.document.ocrText)
        }.orEmpty()
        PrivacyConsentDialog(
            actionLabel = label,
            detectedItems = labels,
            onDismiss = { pendingPrivacyAction = null },
            onConfirm = {
                pendingPrivacyAction = null
                action()
            }
        )
    }
}

@Composable
private fun PreviewBottomAction(
    icon: ImageVector,
    label: String,
    testTag: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp)
            .testTag(testTag)
    ) {
        Icon(icon, contentDescription = label, tint = CobaltBlue, modifier = Modifier.size(21.dp))
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
