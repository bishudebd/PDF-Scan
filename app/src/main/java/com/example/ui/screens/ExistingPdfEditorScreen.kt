package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material.icons.filled.WarningAmber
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.PdfScanApplication
import com.example.data.model.PdfExportSizePreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.engine.EditablePdfPage
import com.example.engine.FileShareHelper
import com.example.ui.components.InteractiveCropCanvas
import com.example.ui.components.MetadataPill
import com.example.ui.components.PdfPasswordPromptDialog
import com.example.ui.components.ProcessingOverlay
import com.example.ui.theme.AccentAmber
import com.example.ui.theme.CobaltBlue
import com.example.ui.theme.CobaltBlueSoft
import com.example.ui.viewmodel.ExistingPdfEditorViewModel
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExistingPdfEditorScreen(
    viewModel: ExistingPdfEditorViewModel,
    onBack: () -> Unit,
    onSavedDocument: (Long) -> Unit,
    onOpenSplitTool: (Long) -> Unit
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val libraryDocs by viewModel.libraryDocuments.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var showSaveAsDialog by remember { mutableStateOf(false) }
    var saveAsTitle by remember(state.originalTitle) { mutableStateOf("${state.originalTitle}_Edited") }
    var showInsertPdfDialog by remember { mutableStateOf(false) }
    var showSizePresetDialog by remember { mutableStateOf(false) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }

    // Drag-and-drop reorder state
    var draggedIndex by remember { mutableIntStateOf(-1) }
    var dragAccumulatedY by remember { mutableFloatStateOf(0f) }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (success && file != null && file.exists()) {
            viewModel.insertCameraCapturedImage(file)
        } else {
            viewModel.clearReplacePage()
        }
    }

    fun launchCameraCapture() {
        val file = viewModel.prepareCameraCaptureFile()
        pendingCameraFile = file
        val uri = FileShareHelper.getUriForFile(context, file)
        takePictureLauncher.launch(uri)
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchCameraCapture()
    }

    fun requestCameraOrCapture() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) launchCameraCapture() else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }

    val galleryPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.insertGalleryImages(uris) else viewModel.clearReplacePage()
    }

    val externalPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.insertPagesFromExternalPdfUri(uri)
    }

    LaunchedEffect(state.statusMessage, state.errorMessage) {
        val msg = state.errorMessage ?: state.statusMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearNotices()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.testTag("existing_pdf_editor_screen"),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = "Edit PDF Pages",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${state.originalTitle} · ${state.pages.size} page(s) · Max ${FileShareHelper.formatFileSize(state.maxExportSizeBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.testTag("editor_back_button")) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = { showSizePresetDialog = true },
                            modifier = Modifier.testTag("editor_size_limit_button")
                        ) {
                            Text(
                                text = FileShareHelper.formatFileSize(state.maxExportSizeBytes),
                                color = CobaltBlue,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
                )
            },
            bottomBar = {
                Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                saveAsTitle = "${state.originalTitle}_Edited"
                                showSaveAsDialog = true
                            },
                            enabled = state.pages.isNotEmpty() && !state.isBusy,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.2.dp, CobaltBlue),
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp)
                                .testTag("editor_save_as_button")
                        ) {
                            Icon(Icons.Filled.SaveAs, null, tint = CobaltBlue, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save As", color = CobaltBlue, fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            onClick = { viewModel.saveInPlace(onSavedDocument) },
                            enabled = state.pages.isNotEmpty() && !state.isBusy,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp)
                                .testTag("editor_save_button")
                        ) {
                            Icon(Icons.Filled.Save, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Insert Controls Card
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = CobaltBlueSoft),
                        border = BorderStroke(1.dp, CobaltBlue.copy(alpha = 0.22f))
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Add Pages at Position ${state.insertPositionIndex + 1}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = CobaltBlue,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Hold & drag handle to reorder",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            // Insert position quick selector
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                item {
                                    FilterChip(
                                        selected = state.insertPositionIndex == 0,
                                        onClick = { viewModel.setInsertPosition(0) },
                                        label = { Text("Start") }
                                    )
                                }
                                items(state.pages.indices.toList()) { idx ->
                                    val pos = idx + 1
                                    FilterChip(
                                        selected = state.insertPositionIndex == pos,
                                        onClick = { viewModel.setInsertPosition(pos) },
                                        label = {
                                            Text(if (pos == state.pages.size) "End" else "After P$pos")
                                        }
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        viewModel.clearReplacePage()
                                        requestCameraOrCapture()
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("editor_add_camera_button")
                                ) {
                                    Icon(Icons.Filled.AddAPhoto, null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Camera", style = MaterialTheme.typography.labelMedium)
                                }
                                OutlinedButton(
                                    onClick = {
                                        viewModel.clearReplacePage()
                                        galleryPickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("editor_add_gallery_button")
                                ) {
                                    Icon(Icons.Filled.PhotoLibrary, null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Gallery", style = MaterialTheme.typography.labelMedium)
                                }
                                OutlinedButton(
                                    onClick = { showInsertPdfDialog = true },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("editor_add_pdf_button")
                                ) {
                                    Icon(Icons.Filled.PictureAsPdf, null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("PDF", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }

                // Editable Page Cards with Drag-and-Drop Reorder + Per-page Actions
                itemsIndexed(state.pages, key = { _, p -> p.id }) { idx, page ->
                    val isDragging = draggedIndex == idx
                    EditablePageRowCard(
                        page = page,
                        pageIndex = idx,
                        totalPages = state.pages.size,
                        isDragging = isDragging,
                        dragModifier = Modifier.pointerInput(page.id, state.pages.size) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    draggedIndex = idx
                                    dragAccumulatedY = 0f
                                },
                                onDragEnd = {
                                    draggedIndex = -1
                                    dragAccumulatedY = 0f
                                },
                                onDragCancel = {
                                    draggedIndex = -1
                                    dragAccumulatedY = 0f
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragAccumulatedY += dragAmount.y
                                    val thresholdPx = 110f
                                    if (dragAccumulatedY > thresholdPx && draggedIndex in 0 until state.pages.lastIndex) {
                                        viewModel.movePage(draggedIndex, draggedIndex + 1)
                                        draggedIndex += 1
                                        dragAccumulatedY = 0f
                                    } else if (dragAccumulatedY < -thresholdPx && draggedIndex > 0) {
                                        viewModel.movePage(draggedIndex, draggedIndex - 1)
                                        draggedIndex -= 1
                                        dragAccumulatedY = 0f
                                    }
                                }
                            )
                        },
                        onPreview = { viewModel.openPagePreview(idx) },
                        onMoveUp = { viewModel.movePage(idx, idx - 1) },
                        onMoveDown = { viewModel.movePage(idx, idx + 1) },
                        onRotate = { viewModel.rotatePage(idx) },
                        onCrop = { viewModel.openPageCrop(idx) },
                        onDuplicate = { viewModel.duplicatePage(idx) },
                        onReplace = {
                            viewModel.startReplacePage(idx)
                            galleryPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onDelete = { viewModel.deletePage(idx) }
                    )
                }
            }
        }

        // Full-screen interactive 4-corner Crop Modal for an individual PDF page
        state.croppingPage?.let { cp ->
            val imageProcessor = remember(context) {
                (context.applicationContext as PdfScanApplication).container.imageProcessor
            }
            var cropZoom by remember(cp.pageIndex, cp.rotationDegrees) { mutableFloatStateOf(1f) }
            var cropPan by remember(cp.pageIndex, cp.rotationDegrees) { mutableStateOf(Offset.Zero) }
            val cropBitmap by produceState<Bitmap?>(
                initialValue = null,
                key1 = cp.imagePath,
                key2 = cp.rotationDegrees
            ) {
                value = withContext(Dispatchers.Default) {
                    val raw = imageProcessor.decodeSampledBitmapFromFile(cp.imagePath, 1600)
                        ?: return@withContext null
                    val normRot = ((cp.rotationDegrees % 360) + 360) % 360
                    if (normRot == 0) {
                        raw
                    } else {
                        val m = Matrix().apply { postRotate(normRot.toFloat()) }
                        val rot = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
                        if (rot !== raw) raw.recycle()
                        rot
                    }
                }
            }
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("editor_crop_modal"),
                color = Color(0xFF0A1120)
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    TopAppBar(
                        title = {
                            Text(
                                text = "Crop Page ${cp.pageIndex + 1}",
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { viewModel.cancelCropping() }) {
                                Icon(Icons.Filled.Close, contentDescription = "Cancel crop", tint = Color.White)
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0F172A))
                    )
                    val loadedBmp = cropBitmap
                    if (loadedBmp != null && !loadedBmp.isRecycled) {
                        InteractiveCropCanvas(
                            bitmap = loadedBmp,
                            quad = cp.quad,
                            onQuadChange = { viewModel.updateCropQuad(it) },
                            zoomScale = cropZoom,
                            panOffset = cropPan,
                            onTransformChange = { newZ, newP ->
                                cropZoom = newZ
                                cropPan = newP
                            },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(12.dp)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = CobaltBlue)
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF0F172A))
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.resetCroppingQuad() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Refresh, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reset", color = Color.White)
                        }
                        OutlinedButton(
                            onClick = { viewModel.rotateCroppingPage() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.RotateRight, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Rotate", color = Color.White)
                        }
                        Button(
                            onClick = { viewModel.applyCropping() },
                            colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                            modifier = Modifier
                                .weight(1.2f)
                                .testTag("editor_crop_apply_button")
                        ) {
                            Icon(Icons.Filled.Check, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Apply")
                        }
                    }
                }
            }
        }

        ProcessingOverlay(
            visible = state.isBusy,
            label = state.busyLabel,
            progress = state.busyProgress
        )
    }

    // Full-Page Preview Modal
    state.previewPageIndex?.let { idx ->
        val page = state.pages.getOrNull(idx)
        if (page != null) {
            AlertDialog(
                onDismissRequest = { viewModel.openPagePreview(null) },
                title = { Text("Page ${idx + 1} of ${state.pages.size}") },
                text = {
                    AsyncImage(
                        model = File(page.previewPath),
                        contentDescription = "Page ${idx + 1} preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(380.dp)
                            .graphicsLayer { rotationZ = page.rotationDeltaDegrees.toFloat() }
                    )
                },
                confirmButton = {
                    Button(onClick = { viewModel.openPagePreview(null) }) { Text("Close") }
                }
            )
        }
    }

    // Save As Dialog (preserves original untouched)
    if (showSaveAsDialog) {
        AlertDialog(
            onDismissRequest = { showSaveAsDialog = false },
            title = { Text("Save As New PDF", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Creates a new PDF document while preserving your original file unchanged.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = saveAsTitle,
                        onValueChange = { saveAsTitle = it },
                        singleLine = true,
                        label = { Text("New Document Name") },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("editor_save_as_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSaveAsDialog = false
                        viewModel.saveAsNewDocument(saveAsTitle, onSavedDocument)
                    },
                    enabled = saveAsTitle.isNotBlank(),
                    modifier = Modifier.testTag("editor_confirm_save_as_button")
                ) {
                    Text("Save New PDF")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveAsDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Add Pages from Another PDF Dialog (Library or External SAF)
    if (showInsertPdfDialog) {
        AlertDialog(
            onDismissRequest = { showInsertPdfDialog = false },
            title = { Text("Insert Pages from PDF") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            showInsertPdfDialog = false
                            externalPdfLauncher.launch(arrayOf("application/pdf"))
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.PictureAsPdf, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Pick PDF from Device Storage")
                    }
                    if (libraryDocs.isNotEmpty()) {
                        Text("Or pick from My Documents:", style = MaterialTheme.typography.labelMedium)
                        LazyColumn(
                            modifier = Modifier.height(220.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(libraryDocs, key = { it.id }) { doc ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showInsertPdfDialog = false
                                            viewModel.insertPagesFromLibraryDocument(doc.id)
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Filled.PictureAsPdf, null, tint = CobaltBlue, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(doc.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${doc.pageCount} page(s)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showInsertPdfDialog = false }) { Text("Close") }
            }
        )
    }

    // Export Size Target Preset Dialog (Default 5 MB)
    if (showSizePresetDialog) {
        var customMbText by remember(state.maxExportSizeBytes) {
            mutableStateOf("%.1f".format(state.maxExportSizeBytes / (1024.0 * 1024.0)))
        }
        AlertDialog(
            onDismissRequest = { showSizePresetDialog = false },
            title = { Text("Maximum PDF Export Size") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PdfExportSizePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = state.exportSizePreset == preset,
                            onClick = {
                                if (preset != PdfExportSizePreset.CUSTOM) {
                                    viewModel.setExportSizePreset(preset)
                                } else {
                                    val mb = customMbText.toDoubleOrNull() ?: 5.0
                                    viewModel.setExportSizePreset(preset, (mb * 1024 * 1024).toLong())
                                }
                            },
                            label = { Text("${preset.label} — ${preset.subtitle}") }
                        )
                    }
                    if (state.exportSizePreset == PdfExportSizePreset.CUSTOM) {
                        OutlinedTextField(
                            value = customMbText,
                            onValueChange = { customMbText = it },
                            singleLine = true,
                            label = { Text("Custom Max Size (MB, e.g. 5.0)") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (state.exportSizePreset == PdfExportSizePreset.CUSTOM) {
                        val mb = customMbText.toDoubleOrNull() ?: 5.0
                        viewModel.setExportSizePreset(PdfExportSizePreset.CUSTOM, (mb * 1024 * 1024).toLong())
                    }
                    showSizePresetDialog = false
                }) {
                    Text("Apply")
                }
            }
        )
    }

    // Password prompt if opening an encrypted PDF
    if (state.requiresPassword) {
        PdfPasswordPromptDialog(
            fileName = state.originalTitle,
            errorText = state.passwordError,
            onDismiss = onBack,
            onSubmitPassword = { pwd -> viewModel.loadInitialDocument(pwd) }
        )
    }

    // Honest Oversize Warning Dialog (Never claims success for oversized file!)
    state.oversizedWarning?.let { warn ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissOversizedWarning() },
            icon = { Icon(Icons.Filled.WarningAmber, null, tint = AccentAmber) },
            title = { Text("PDF Exceeds Size Limit") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(warn.warningMessage, style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetadataPill("Actual: ${FileShareHelper.formatFileSize(warn.actualBytes)}")
                        MetadataPill("Limit: ${FileShareHelper.formatFileSize(warn.limitBytes)}")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.compressFurtherPendingOversized(onSavedDocument) },
                    modifier = Modifier.testTag("oversize_compress_further_button")
                ) {
                    Icon(Icons.Filled.Compress, null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Compress Further")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (warn.pageCount > 1) {
                        OutlinedButton(
                            onClick = {
                                viewModel.dismissOversizedWarning()
                                onOpenSplitTool(state.documentId)
                            },
                            modifier = Modifier.testTag("oversize_split_pdf_button")
                        ) {
                            Icon(Icons.Filled.CallSplit, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Split PDF")
                        }
                    }
                    TextButton(onClick = { viewModel.dismissOversizedWarning() }) { Text("Cancel") }
                }
            }
        )
    }
}

@Composable
private fun EditablePageRowCard(
    page: EditablePdfPage,
    pageIndex: Int,
    totalPages: Int,
    isDragging: Boolean,
    dragModifier: Modifier,
    onPreview: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRotate: () -> Unit,
    onCrop: () -> Unit,
    onDuplicate: () -> Unit,
    onReplace: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isDragging) CobaltBlueSoft else MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(
            width = if (isDragging) 2.dp else 1.dp,
            color = if (isDragging) CobaltBlue else MaterialTheme.colorScheme.outline
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (isDragging) 6.dp else 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("editor_page_card_$pageIndex")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = dragModifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.DragHandle,
                        contentDescription = "Long press and drag to reorder page ${pageIndex + 1}",
                        tint = CobaltBlue
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(width = 58.dp, height = 78.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White)
                        .clickable(onClick = onPreview)
                ) {
                    AsyncImage(
                        model = File(page.previewPath),
                        contentDescription = "Page ${pageIndex + 1}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { rotationZ = page.rotationDeltaDegrees.toFloat() }
                    )
                    Surface(
                        color = CobaltBlue,
                        shape = RoundedCornerShape(bottomEnd = 8.dp),
                        modifier = Modifier.align(Alignment.TopStart)
                    ) {
                        Text(
                            text = "${pageIndex + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Page ${pageIndex + 1}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = page.sourceLabel + if (page.rotationDeltaDegrees != 0) " · ${page.rotationDeltaDegrees}°" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onMoveUp, enabled = pageIndex > 0) {
                    Icon(Icons.Filled.ArrowUpward, contentDescription = "Move page up", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onMoveDown, enabled = pageIndex < totalPages - 1) {
                    Icon(Icons.Filled.ArrowDownward, contentDescription = "Move page down", modifier = Modifier.size(18.dp))
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Rotate | Crop | Duplicate | Replace | Delete
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = onRotate, modifier = Modifier.testTag("editor_rotate_$pageIndex")) {
                    Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = "Rotate page", tint = CobaltBlue, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = onCrop, modifier = Modifier.testTag("editor_crop_$pageIndex")) {
                    Icon(Icons.Filled.Crop, contentDescription = "Crop page", tint = CobaltBlue, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = onDuplicate, modifier = Modifier.testTag("editor_duplicate_$pageIndex")) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = "Duplicate page", tint = CobaltBlue, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = onReplace, modifier = Modifier.testTag("editor_replace_$pageIndex")) {
                    Icon(Icons.Filled.FindReplace, contentDescription = "Replace page", tint = CobaltBlue, modifier = Modifier.size(20.dp))
                }
                IconButton(
                    onClick = onDelete,
                    enabled = totalPages > 1,
                    modifier = Modifier.testTag("editor_delete_$pageIndex")
                ) {
                    Icon(
                        Icons.Filled.DeleteOutline,
                        contentDescription = "Delete page",
                        tint = if (totalPages > 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}
