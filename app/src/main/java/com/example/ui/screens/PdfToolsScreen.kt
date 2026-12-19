package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Highlight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.TextSnippet
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Switch
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.data.local.ScannedDocumentEntity
import com.example.data.model.ExportImageFormat
import com.example.data.model.PdfExportSizePreset
import com.example.data.model.PdfQuality
import com.example.data.model.PdfSplitMode
import com.example.engine.FileShareHelper
import com.example.ui.components.MetadataPill
import com.example.ui.components.PdfPasswordPromptDialog
import com.example.ui.components.ProcessingOverlay
import com.example.ui.theme.AccentAmber
import com.example.ui.theme.AccentCobalt
import com.example.ui.theme.AccentCrimson
import com.example.ui.theme.AccentEmerald
import com.example.ui.theme.AccentIndigo
import com.example.ui.theme.AccentRose
import com.example.ui.theme.AccentTeal
import com.example.ui.theme.AccentViolet
import com.example.ui.theme.CobaltBlue
import com.example.ui.theme.CobaltBlueSoft
import com.example.ui.viewmodel.ActivePdfTool
import com.example.ui.viewmodel.PdfToolsUiState
import com.example.ui.viewmodel.PdfToolsViewModel
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfToolsScreen(
    viewModel: PdfToolsViewModel,
    onImageToPdf: () -> Unit,
    onIdCardScanner: () -> Unit,
    onCameraOcr: () -> Unit,
    onOpenDocument: (Long) -> Unit
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val documents by viewModel.allDocuments.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    BackHandler(enabled = state.activeTool != ActivePdfTool.HUB) {
        viewModel.selectTool(ActivePdfTool.HUB)
    }

    // SAF OpenDocument for importing PDFs into the current tool
    val pdfImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importExternalPdfForCurrentTool(uri)
        }
    }

    // SAF OpenDocument for opening any external PDF directly in the PDF Reader
    val openExternalReaderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importExternalPdfForCurrentTool(uri, openInReaderImmediately = onOpenDocument)
        }
    }

    // SAF OpenDocumentTree for user-selected output folder
    val outputFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.setUserOutputFolder(treeUri)
        }
    }

    // SAF CreateDocument for explicit Save-As export (e.g., encrypted PDFs or OCR PDFs)
    val savePdfAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { destUri ->
        if (destUri != null) {
            viewModel.saveLastGeneratedPdfToUri(destUri)
        }
    }

    // SAF CreateDocument for exporting OCR text to .txt
    val saveOcrTxtLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { destUri ->
        if (destUri != null) {
            viewModel.saveOcrTextToUri(destUri)
        }
    }

    // Photo Picker for Image-to-PDF converter
    val imageToPdfPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(30)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.addImagesForPdfConversion(uris)
        }
    }

    // Photo Picker for OCR tool
    val ocrImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.runOcrOnImageUri(uri)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.testTag("pdf_tools_screen"),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(state.activeTool.title, style = MaterialTheme.typography.titleLarge)
                            if (state.activeTool == ActivePdfTool.HUB) {
                                Text(
                                    text = "Complete native offline PDF toolkit",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        if (state.activeTool != ActivePdfTool.HUB) {
                            IconButton(onClick = { viewModel.selectTool(ActivePdfTool.HUB) }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to PDF tools")
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
            ) {
                when (state.activeTool) {
                    ActivePdfTool.HUB -> ToolsHubGrid(
                        outputFolderLabel = state.outputFolderLabel,
                        onChooseOutputFolder = { outputFolderLauncher.launch(null) },
                        onClearOutputFolder = { viewModel.clearUserOutputFolder() },
                        onOpenExternalPdfReader = { openExternalReaderLauncher.launch(arrayOf("application/pdf")) },
                        onSelectTool = { viewModel.selectTool(it) },
                        onIdCardScanner = onIdCardScanner
                    )
                    ActivePdfTool.IMAGE_TO_PDF -> ImageToPdfToolPanel(
                        state = state,
                        viewModel = viewModel,
                        onPickImages = {
                            imageToPdfPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onPdfCreated = onOpenDocument
                    )
                    ActivePdfTool.MERGE -> MergePdfPanel(
                        state = state,
                        documents = documents,
                        viewModel = viewModel,
                        onImportPdf = { pdfImportLauncher.launch(arrayOf("application/pdf")) },
                        onMerged = onOpenDocument
                    )
                    ActivePdfTool.SPLIT -> SplitPdfPanel(
                        state = state,
                        documents = documents,
                        viewModel = viewModel,
                        onImportPdf = { pdfImportLauncher.launch(arrayOf("application/pdf")) },
                        onSplitCreated = onOpenDocument
                    )
                    ActivePdfTool.COMPRESS -> CompressPdfPanel(
                        state = state,
                        documents = documents,
                        viewModel = viewModel,
                        onImportPdf = { pdfImportLauncher.launch(arrayOf("application/pdf")) },
                        onOpenDocument = onOpenDocument
                    )
                    ActivePdfTool.ORGANIZE_PAGES -> OrganizePagesToolPanel(
                        state = state,
                        documents = documents,
                        viewModel = viewModel,
                        onImportPdf = { pdfImportLauncher.launch(arrayOf("application/pdf")) },
                        onSaved = onOpenDocument
                    )
                    ActivePdfTool.ADD_TEXT -> AddTextToPdfToolPanel(
                        state = state,
                        documents = documents,
                        viewModel = viewModel,
                        onImportPdf = { pdfImportLauncher.launch(arrayOf("application/pdf")) },
                        onSaved = onOpenDocument
                    )
                    ActivePdfTool.HIGHLIGHT -> HighlightPdfToolPanel(
                        state = state,
                        documents = documents,
                        viewModel = viewModel,
                        onImportPdf = { pdfImportLauncher.launch(arrayOf("application/pdf")) },
                        onSaved = onOpenDocument
                    )
                    ActivePdfTool.SIGN -> SignPdfToolPanel(
                        state = state,
                        documents = documents,
                        viewModel = viewModel,
                        onImportExternalPdf = { pdfImportLauncher.launch(arrayOf("application/pdf")) },
                        onDocumentCreated = onOpenDocument
                    )
                    ActivePdfTool.PROTECT_PDF -> ProtectPdfToolPanel(
                        state = state,
                        documents = documents,
                        viewModel = viewModel,
                        onImportPdf = { pdfImportLauncher.launch(arrayOf("application/pdf")) },
                        onExportEncryptedToLocation = { suggested -> savePdfAsLauncher.launch(suggested) },
                        onProtectedCreated = { /* stay on panel so user can Save-As or Share immediately */ }
                    )
                    ActivePdfTool.PDF_TO_IMAGES -> PdfToImagesPanel(
                        state = state,
                        documents = documents,
                        viewModel = viewModel,
                        onImportPdf = { pdfImportLauncher.launch(arrayOf("application/pdf")) },
                        onShareExported = { files, fmt ->
                            FileShareHelper.shareImages(context, files, fmt.mimeType)
                        }
                    )
                    ActivePdfTool.OCR -> OcrScannerToolPanel(
                        state = state,
                        documents = documents,
                        viewModel = viewModel,
                        onCaptureWithCamera = onCameraOcr,
                        onPickImageForOcr = {
                            ocrImageLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onSaveOcrTxtAs = { suggested -> saveOcrTxtLauncher.launch(suggested) },
                        onSaveOcrPdfAs = { suggested -> savePdfAsLauncher.launch(suggested) },
                        onOpenPdfDocument = onOpenDocument
                    )
                }
            }
        }

        ProcessingOverlay(
            visible = state.isProcessing,
            label = state.processingLabel,
            progress = state.processingProgress
        )

        state.pendingPasswordPrompt?.let { prompt ->
            PdfPasswordPromptDialog(
                fileName = prompt.displayName,
                errorText = prompt.errorText,
                onDismiss = { viewModel.dismissPasswordPrompt() },
                onSubmitPassword = { pwd -> viewModel.submitPasswordForPrompt(pwd) }
            )
        }

        if (state.errorDialogTitle != null && state.errorDialogMessage != null) {
            AlertDialog(
                onDismissRequest = { viewModel.dismissErrorDialog() },
                title = { Text(state.errorDialogTitle!!, style = MaterialTheme.typography.titleLarge) },
                text = { Text(state.errorDialogMessage!!, style = MaterialTheme.typography.bodyMedium) },
                confirmButton = {
                    TextButton(onClick = { viewModel.dismissErrorDialog() }) {
                        Text("OK")
                    }
                }
            )
        }

        state.oversizedPrompt?.let { prompt ->
            AlertDialog(
                onDismissRequest = { viewModel.dismissOversizedPrompt() },
                icon = { Icon(Icons.Filled.WarningAmber, contentDescription = null, tint = AccentAmber) },
                title = { Text("PDF Exceeds Size Limit", style = MaterialTheme.typography.titleLarge) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(prompt.warningMessage, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "Actual size: ${FileShareHelper.formatFileSize(prompt.actualBytes)} · Target max: ${FileShareHelper.formatFileSize(prompt.limitBytes)} · ${prompt.pageCount} page(s)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { viewModel.compressFurtherOversizedPdf(onOpenDocument) },
                        colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                        modifier = Modifier.testTag("pdf_tools_compress_further_button")
                    ) {
                        Text("Compress Further")
                    }
                },
                dismissButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        prompt.sourceDocIdForSplit?.let { splitDocId ->
                            TextButton(
                                onClick = {
                                    viewModel.dismissOversizedPrompt()
                                    viewModel.selectTool(ActivePdfTool.SPLIT, preselectDocId = splitDocId)
                                },
                                modifier = Modifier.testTag("pdf_tools_split_oversized_button")
                            ) {
                                Text("Split PDF")
                            }
                        }
                        TextButton(onClick = { viewModel.dismissOversizedPrompt() }) {
                            Text("Cancel")
                        }
                    }
                }
            )
        }
    }
}

private data class ToolHubEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val accent: Color,
    val onClick: () -> Unit
)

@Composable
private fun ToolsHubGrid(
    outputFolderLabel: String,
    onChooseOutputFolder: () -> Unit,
    onClearOutputFolder: () -> Unit,
    onOpenExternalPdfReader: () -> Unit,
    onSelectTool: (ActivePdfTool) -> Unit,
    onIdCardScanner: () -> Unit
) {
    val entries = listOf(
        ToolHubEntry("reader", "PDF Reader", "Open any PDF with page navigation", Icons.Filled.MenuBook, AccentCobalt, onOpenExternalPdfReader),
        ToolHubEntry("img2pdf", "Image to PDF", "Convert photos into PDF", Icons.Filled.PictureAsPdf, AccentIndigo) { onSelectTool(ActivePdfTool.IMAGE_TO_PDF) },
        ToolHubEntry("merge", "Merge PDF", "Combine multiple PDFs losslessly", Icons.Filled.CallMerge, AccentCobalt) { onSelectTool(ActivePdfTool.MERGE) },
        ToolHubEntry("split", "Split PDF", "Extract selected pages", Icons.Filled.CallSplit, AccentTeal) { onSelectTool(ActivePdfTool.SPLIT) },
        ToolHubEntry("compress", "Compress PDF", "Reduce PDF file size safely", Icons.Filled.Compress, AccentAmber) { onSelectTool(ActivePdfTool.COMPRESS) },
        ToolHubEntry("organize", "Rotate, Reorder & Delete", "Manage individual PDF pages", Icons.Filled.SwapVert, AccentViolet) { onSelectTool(ActivePdfTool.ORGANIZE_PAGES) },
        ToolHubEntry("add_text", "Add Text to PDF", "Embed custom text on any page", Icons.Filled.TextFields, AccentCobalt) { onSelectTool(ActivePdfTool.ADD_TEXT) },
        ToolHubEntry("highlight", "Highlight PDF", "Add translucent highlights", Icons.Filled.Highlight, AccentAmber) { onSelectTool(ActivePdfTool.HIGHLIGHT) },
        ToolHubEntry("sign", "Sign PDF", "Draw & embed signature", Icons.Filled.Draw, AccentRose) { onSelectTool(ActivePdfTool.SIGN) },
        ToolHubEntry("protect", "Protect PDF", "AES-128 password encryption", Icons.Filled.Lock, AccentCrimson) { onSelectTool(ActivePdfTool.PROTECT_PDF) },
        ToolHubEntry("pdf2jpg", "PDF to JPG", "Convert pages to JPG or PNG", Icons.Filled.Collections, AccentEmerald) { onSelectTool(ActivePdfTool.PDF_TO_IMAGES) },
        ToolHubEntry("ocr", "OCR Text Scanner", "Extract text with ML Kit", Icons.Filled.TextSnippet, AccentIndigo) { onSelectTool(ActivePdfTool.OCR) },
        ToolHubEntry("idcard", "ID Card Scanner", "Front & back on one A4", Icons.Filled.Badge, AccentTeal, onIdCardScanner)
    )

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // User-Selected Output Folder Card
        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = CobaltBlueSoft),
                border = BorderStroke(1.dp, CobaltBlue.copy(alpha = 0.22f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onChooseOutputFolder)
                    .testTag("tools_output_folder_card")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, tint = CobaltBlue)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (outputFolderLabel.isBlank()) "Save Folder: App Library (Tap to Choose)" else "Auto-Save Folder: $outputFolderLabel",
                            style = MaterialTheme.typography.titleSmall,
                            color = CobaltBlue,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Generated PDFs & JPGs preserve originals and save here",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (outputFolderLabel.isNotBlank()) {
                        IconButton(onClick = onClearOutputFolder) {
                            Icon(Icons.Filled.Close, contentDescription = "Reset save folder", tint = CobaltBlue)
                        }
                    }
                }
            }
        }

        items(entries.chunked(2)) { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                rowItems.forEach { entry ->
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clickable(onClick = entry.onClick)
                            .testTag("tools_hub_${entry.id}")
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(entry.accent.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(entry.icon, contentDescription = null, tint = entry.accent, modifier = Modifier.size(22.dp))
                            }
                            Text(
                                text = entry.title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = entry.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                if (rowItems.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun MergePdfPanel(
    state: PdfToolsUiState,
    documents: List<ScannedDocumentEntity>,
    viewModel: PdfToolsViewModel,
    onImportPdf: () -> Unit,
    onMerged: (Long) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("tool_merge_panel")
    ) {
        item {
            OutlinedButton(
                onClick = onImportPdf,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.UploadFile, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Import External PDF to Merge")
            }
        }

        if (state.selectedMergeDocIds.isNotEmpty()) {
            item {
                OutlinedTextField(
                    value = state.mergeOutputTitle,
                    onValueChange = { viewModel.updateMergeTitle(it) },
                    label = { Text("Merged PDF Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                Text(
                    text = "Merge Order (${state.selectedMergeDocIds.size} selected)",
                    style = MaterialTheme.typography.titleSmall
                )
                Spacer(modifier = Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.selectedMergeDocIds.forEachIndexed { idx, id ->
                        val doc = documents.firstOrNull { it.id == id }
                        if (doc != null) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = CobaltBlueSoft,
                                border = BorderStroke(1.dp, CobaltBlue.copy(alpha = 0.25f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Surface(shape = CircleShape, color = CobaltBlue) {
                                        Text(
                                            text = "${idx + 1}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = doc.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (idx > 0) {
                                        IconButton(onClick = { viewModel.moveMergeDocUp(id) }) {
                                            Icon(Icons.Filled.ArrowUpward, contentDescription = "Move up", tint = CobaltBlue)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Text("Tap Documents to Include (Originals Preserved)", style = MaterialTheme.typography.titleSmall)
        }

        items(documents, key = { it.id }) { doc ->
            val selected = state.selectedMergeDocIds.contains(doc.id)
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) CobaltBlueSoft else MaterialTheme.colorScheme.surface
                ),
                border = BorderStroke(
                    if (selected) 1.5.dp else 1.dp,
                    if (selected) CobaltBlue else MaterialTheme.colorScheme.outline
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.toggleMergeDoc(doc.id) }
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(if (selected) CobaltBlue else MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        if (selected) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(doc.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${doc.pageCount} page(s) · ${FileShareHelper.formatFileSize(doc.fileSizeBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item {
            Button(
                onClick = { viewModel.executeMerge(onMerged) },
                enabled = state.selectedMergeDocIds.size >= 2,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("merge_execute_button")
            ) {
                Icon(Icons.Filled.CallMerge, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Merge ${state.selectedMergeDocIds.size} PDFs")
            }
        }
    }
}

@Composable
private fun SplitPdfPanel(
    state: PdfToolsUiState,
    documents: List<ScannedDocumentEntity>,
    viewModel: PdfToolsViewModel,
    onImportPdf: () -> Unit,
    onSplitCreated: (Long) -> Unit
) {
    val context = LocalContext.current
    val totalPages = state.splitPageThumbnails.size

    LazyColumn(
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("tool_split_panel")
    ) {
        item {
            OutlinedButton(
                onClick = onImportPdf,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.UploadFile, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Import External PDF to Split")
            }
        }

        item {
            Text("Choose Source PDF", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            DocumentHorizontalPicker(
                documents = documents,
                selectedDocId = state.selectedSplitDocId,
                onSelect = { viewModel.selectDocumentForSplit(it) }
            )
        }

        if (totalPages > 0) {
            // Split Mode Selector
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Split Mode", style = MaterialTheme.typography.titleSmall)
                        MetadataPill(text = "Max ${FileShareHelper.formatFileSize(state.maxExportSizeBytes)}/file")
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(PdfSplitMode.entries) { mode ->
                            FilterChip(
                                selected = state.splitMode == mode,
                                onClick = { viewModel.selectSplitMode(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.testTag("split_mode_${mode.name.lowercase()}")
                            )
                        }
                    }
                    Text(
                        text = state.splitMode.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Mode-specific controls
            when (state.splitMode) {
                PdfSplitMode.EXTRACT_EVERY_PAGE -> {
                    item {
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = CobaltBlueSoft.copy(alpha = 0.55f)),
                            border = BorderStroke(1.dp, CobaltBlue.copy(alpha = 0.25f))
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Will generate $totalPages individual PDF file(s)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = CobaltBlue
                                )
                                val base = state.splitOutputTitle.trim().removeSuffix("_Split").ifBlank { "Document" }
                                Text(
                                    text = "${base}_Page_01.pdf … ${base}_Page_${totalPages.toString().padStart(2, '0')}.pdf (preserves original text, vectors & dimensions)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                PdfSplitMode.SELECTED_PAGES -> {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Tap Pages (${state.selectedSplitPageIndices.size}/$totalPages)",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Row {
                                TextButton(onClick = { viewModel.selectAllSplitPages() }) { Text("All") }
                                TextButton(onClick = { viewModel.clearSplitSelection() }) { Text("Clear") }
                            }
                        }
                    }

                    item {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            itemsIndexed(state.splitPageThumbnails) { idx, path ->
                                val selected = idx in state.selectedSplitPageIndices
                                Box(
                                    modifier = Modifier
                                        .size(width = 96.dp, height = 132.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .border(
                                            width = if (selected) 2.5.dp else 1.dp,
                                            color = if (selected) CobaltBlue else MaterialTheme.colorScheme.outline,
                                            shape = RoundedCornerShape(12.dp)
                                        )
                                        .clickable { viewModel.toggleSplitPage(idx) }
                                        .testTag("split_page_thumb_$idx")
                                ) {
                                    AsyncImage(
                                        model = File(path),
                                        contentDescription = "Page ${idx + 1}",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(bottomEnd = 8.dp),
                                        color = if (selected) CobaltBlue else Color.Black.copy(alpha = 0.6f),
                                        modifier = Modifier.align(Alignment.TopStart)
                                    ) {
                                        Text(
                                            text = "P${idx + 1}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Save Each Selected Page Separately", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = if (state.splitSelectedAsIndividual) {
                                        "Creates one individual PDF per selected page"
                                    } else {
                                        "Combines selected pages into a single PDF"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.splitSelectedAsIndividual,
                                onCheckedChange = { viewModel.setSplitSelectedAsIndividual(it) },
                                modifier = Modifier.testTag("split_selected_individual_switch")
                            )
                        }
                    }
                }

                PdfSplitMode.SPLIT_EVERY_N -> {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Pages per Split File", style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(1, 2, 5, 10).forEach { n ->
                                    FilterChip(
                                        selected = state.splitEveryNValue == n,
                                        onClick = { viewModel.setSplitEveryNValue(n) },
                                        label = { Text(if (n == 1) "Every 1" else "Every $n") },
                                        modifier = Modifier.testTag("split_every_${n}_chip")
                                    )
                                }
                            }
                            val chunkCount = (totalPages + state.splitEveryNValue - 1) / state.splitEveryNValue
                            Text(
                                text = "Creates $chunkCount PDF file(s) from $totalPages pages",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                PdfSplitMode.CUSTOM_RANGES -> {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = state.splitCustomRangeText,
                                onValueChange = { viewModel.updateSplitCustomRangeText(it) },
                                label = { Text("Page Ranges (1–$totalPages)") },
                                placeholder = { Text("e.g. 1-3, 5, 7-$totalPages") },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("split_custom_range_input")
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Separate PDF per Range", style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        text = if (state.splitCustomAsSeparate) {
                                            "Each comma-separated range becomes its own PDF"
                                        } else {
                                            "Combine all ranges into one PDF"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = state.splitCustomAsSeparate,
                                    onCheckedChange = { viewModel.setSplitCustomAsSeparate(it) }
                                )
                            }
                        }
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = state.splitOutputTitle,
                    onValueChange = { viewModel.updateSplitTitle(it) },
                    label = { Text("Base Output Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                val canRun = when (state.splitMode) {
                    PdfSplitMode.SELECTED_PAGES -> state.selectedSplitPageIndices.isNotEmpty()
                    PdfSplitMode.CUSTOM_RANGES -> state.splitCustomRangeText.isNotBlank()
                    else -> true
                }
                val buttonText = when (state.splitMode) {
                    PdfSplitMode.EXTRACT_EVERY_PAGE -> "Extract All $totalPages Pages (1-by-1)"
                    PdfSplitMode.SELECTED_PAGES -> if (state.splitSelectedAsIndividual) {
                        "Extract ${state.selectedSplitPageIndices.size} Individual PDF(s)"
                    } else {
                        "Extract ${state.selectedSplitPageIndices.size} Page(s) as 1 PDF"
                    }
                    PdfSplitMode.SPLIT_EVERY_N -> "Split Every ${state.splitEveryNValue} Page(s)"
                    PdfSplitMode.CUSTOM_RANGES -> "Split by Custom Ranges"
                }
                Button(
                    onClick = { viewModel.executeSplit(onSplitCreated) },
                    enabled = canRun && !state.isProcessing,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("split_execute_button")
                ) {
                    Icon(Icons.Filled.CallSplit, null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(buttonText)
                }
            }

            if (state.splitBatchOutputs.isNotEmpty()) {
                item {
                    Text(
                        text = "Generated Split Files (${state.splitBatchOutputs.size})",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                items(state.splitBatchOutputs) { output ->
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(
                            1.dp,
                            if (output.withinSizeLimit) MaterialTheme.colorScheme.outline else AccentAmber
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PictureAsPdf,
                                contentDescription = null,
                                tint = if (output.withinSizeLimit) CobaltBlue else AccentAmber
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${output.title}.pdf",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${output.pageCount} page(s) · ${FileShareHelper.formatFileSize(output.actualBytes)}" +
                                        if (!output.withinSizeLimit) " · Over limit" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (output.withinSizeLimit) MaterialTheme.colorScheme.onSurfaceVariant else AccentAmber
                                )
                            }
                            if (output.docId != null) {
                                TextButton(onClick = { onSplitCreated(output.docId) }) {
                                    Text("Open")
                                }
                                IconButton(onClick = {
                                    FileShareHelper.sharePdf(context, output.file, output.title)
                                }) {
                                    Icon(Icons.Filled.Share, contentDescription = "Share ${output.title}", tint = CobaltBlue)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompressPdfPanel(
    state: PdfToolsUiState,
    documents: List<ScannedDocumentEntity>,
    viewModel: PdfToolsViewModel,
    onImportPdf: () -> Unit,
    onOpenDocument: (Long) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("tool_compress_panel")
    ) {
        item {
            OutlinedButton(
                onClick = onImportPdf,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.UploadFile, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Import External PDF to Compress")
            }
        }

        item {
            Text("Choose Compression Level", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PdfQuality.entries.forEach { quality ->
                    FilterChip(
                        selected = state.compressQuality == quality,
                        onClick = { viewModel.selectCompressQuality(quality) },
                        label = { Text(quality.name.lowercase().replaceFirstChar { it.uppercase() }) }
                    )
                }
            }
        }

        item {
            Text("Select PDF Document", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            DocumentHorizontalPicker(
                documents = documents,
                selectedDocId = state.selectedCompressDocId,
                onSelect = { viewModel.selectDocumentForCompress(it) }
            )
        }

        item {
            Button(
                onClick = { viewModel.executeCompress() },
                enabled = state.selectedCompressDocId != null,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("compress_execute_button")
            ) {
                Icon(Icons.Filled.Compress, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Compress PDF Now")
            }
        }

        state.lastCompressResult?.let { res ->
            item {
                val savedPct = if (res.originalSizeBytes > 0L) {
                    (((res.originalSizeBytes - res.compressedSizeBytes).toFloat() / res.originalSizeBytes) * 100f).toInt()
                } else 0
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = AccentEmerald.copy(alpha = 0.08f)),
                    border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.3f))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Compression Complete", style = MaterialTheme.typography.titleMedium, color = AccentEmerald)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MetadataPill("Original: ${FileShareHelper.formatFileSize(res.originalSizeBytes)}")
                            MetadataPill("New: ${FileShareHelper.formatFileSize(res.compressedSizeBytes)}")
                        }
                        if (savedPct > 0) {
                            Text("Reduced file size by ~$savedPct%", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        }
                        state.lastCompressedDocId?.let { id ->
                            Button(
                                onClick = { onOpenDocument(id) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Open Compressed PDF")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfToImagesPanel(
    state: PdfToolsUiState,
    documents: List<ScannedDocumentEntity>,
    viewModel: PdfToolsViewModel,
    onImportPdf: () -> Unit,
    onShareExported: (List<File>, ExportImageFormat) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("tool_pdf_to_images_panel")
    ) {
        item {
            OutlinedButton(
                onClick = onImportPdf,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.UploadFile, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Import External PDF to Convert")
            }
        }

        item {
            Text("Output Image Format", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ExportImageFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = state.exportFormat == fmt,
                        onClick = { viewModel.selectExportFormat(fmt) },
                        label = { Text(fmt.extension.uppercase()) }
                    )
                }
            }
        }

        item {
            Text("Select PDF Document", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            DocumentHorizontalPicker(
                documents = documents,
                selectedDocId = state.selectedExportDocId,
                onSelect = { viewModel.selectDocumentForExport(it) }
            )
        }

        item {
            Button(
                onClick = { viewModel.executePdfToImages() },
                enabled = state.selectedExportDocId != null,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("pdf_to_images_execute_button")
            ) {
                Icon(Icons.Filled.Collections, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Convert to ${state.exportFormat.extension.uppercase()} Images")
            }
        }

        if (state.exportedImageFiles.isNotEmpty()) {
            item {
                Text("Exported ${state.exportedImageFiles.size} Image(s)", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(state.exportedImageFiles) { file ->
                        AsyncImage(
                            model = file,
                            contentDescription = file.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(width = 104.dp, height = 140.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { onShareExported(state.exportedImageFiles, state.exportFormat) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.Share, null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Share All Exported Images")
                }
            }
        }
    }
}
