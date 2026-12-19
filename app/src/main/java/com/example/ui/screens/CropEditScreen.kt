package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.PdfScanApplication
import com.example.ui.components.InteractiveCropCanvas
import com.example.ui.components.ProcessingOverlay
import com.example.ui.theme.AccentAmber
import com.example.ui.theme.CobaltBlue
import com.example.ui.theme.DeepNavy
import com.example.ui.viewmodel.ScannerEditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CropEditScreen(
    viewModel: ScannerEditorViewModel,
    onBack: () -> Unit,
    onAddMorePages: () -> Unit,
    onRescanActivePage: () -> Unit,
    onProceedToEnhance: () -> Unit
) {
    val context = LocalContext.current
    val imageProcessor = (context.applicationContext as PdfScanApplication).container.imageProcessor
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val activePage = state.activePage
    val snackbarHostState = remember { SnackbarHostState() }

    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var showLivePreview by rememberSaveable { mutableStateOf(true) }
    var expandLivePreview by remember { mutableStateOf(false) }

    // Reset zoom & pan whenever user switches pages or rotates
    LaunchedEffect(activePage?.id, activePage?.rotationDegrees) {
        zoomScale = 1f
        panOffset = Offset.Zero
    }

    LaunchedEffect(state.infoMessage, state.errorMessage) {
        val msg = state.errorMessage ?: state.infoMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearNotices()
        }
    }

    // Load oriented preview bitmap of current raw page (EXIF-corrected + page.rotationDegrees)
    val previewBitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = activePage?.rawImagePath,
        key2 = activePage?.rotationDegrees
    ) {
        value = withContext(Dispatchers.Default) {
            val page = activePage ?: return@withContext null
            val raw = imageProcessor.decodeSampledBitmapFromFile(page.rawImagePath, 1600)
                ?: return@withContext null
            val normalizedRot = ((page.rotationDegrees % 360) + 360) % 360
            if (normalizedRot == 0) {
                raw
            } else {
                val m = Matrix().apply { postRotate(normalizedRot.toFloat()) }
                val rot = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
                if (rot != raw) raw.recycle()
                rot
            }
        }
    }

    // Live perspective-corrected cropped document preview updating smoothly as handles move
    val liveCroppedBitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = previewBitmap,
        key2 = activePage?.cropQuad,
        key3 = showLivePreview
    ) {
        val bmp = previewBitmap
        val quad = activePage?.cropQuad
        if (!showLivePreview || bmp == null || bmp.isRecycled || quad == null) {
            value = null
            return@produceState
        }
        // Lightweight debounce so dragging stays 60fps while live preview stays instantaneous
        delay(35L)
        value = withContext(Dispatchers.Default) {
            if (bmp.isRecycled) null
            else imageProcessor.renderPerspectivePreview(bmp, quad, maxPreviewDim = 480)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.testTag("crop_edit_screen"),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = Color(0xFF0A1220),
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = "Crop & Perspective",
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White
                            )
                            if (state.pages.isNotEmpty()) {
                                Text(
                                    text = "Page ${state.activePageIndex + 1} of ${state.pages.size} · Drag corners or edges",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.72f)
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("crop_cancel_button")
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Cancel crop", tint = Color.White)
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showLivePreview = !showLivePreview },
                            modifier = Modifier.testTag("crop_live_preview_toggle")
                        ) {
                            Icon(
                                imageVector = if (showLivePreview) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                                contentDescription = if (showLivePreview) "Hide live crop preview" else "Show live crop preview",
                                tint = if (showLivePreview) CobaltBlue else Color.White
                            )
                        }
                        if (activePage != null) {
                            IconButton(
                                onClick = {
                                    viewModel.startRescanForPage(state.activePageIndex)
                                    onRescanActivePage()
                                },
                                modifier = Modifier.testTag("crop_rescan_page_button")
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = "Rescan current page", tint = Color.White)
                            }
                        }
                        IconButton(
                            onClick = onAddMorePages,
                            modifier = Modifier.testTag("crop_add_page_button")
                        ) {
                            Icon(Icons.Filled.AddAPhoto, contentDescription = "Add more pages", tint = Color.White)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = DeepNavy)
                )
            },
            bottomBar = {
                Surface(
                    color = DeepNavy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(top = 10.dp, bottom = 14.dp)
                    ) {
                        if (state.pages.size > 1) {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(bottom = 12.dp)
                            ) {
                                itemsIndexed(state.pages, key = { _, p -> p.id }) { idx, page ->
                                    val selected = idx == state.activePageIndex
                                    Box(
                                        modifier = Modifier
                                            .size(width = 52.dp, height = 68.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .border(
                                                width = if (selected) 2.5.dp else 1.dp,
                                                color = if (selected) CobaltBlue else Color.White.copy(alpha = 0.25f),
                                                shape = RoundedCornerShape(8.dp)
                                            )
                                            .clickable { viewModel.selectPage(idx) }
                                    ) {
                                        AsyncImage(
                                            model = File(page.rawImagePath),
                                            contentDescription = "Page ${idx + 1}",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        Surface(
                                            color = if (selected) CobaltBlue else Color.Black.copy(alpha = 0.65f),
                                            shape = RoundedCornerShape(bottomEnd = 6.dp),
                                            modifier = Modifier.align(Alignment.TopStart)
                                        ) {
                                            Text(
                                                text = "${idx + 1}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(2.dp)
                                                .size(18.dp)
                                                .clip(CircleShape)
                                                .background(Color.Black.copy(alpha = 0.68f))
                                                .clickable { viewModel.removePage(idx) },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Filled.Close, contentDescription = "Remove page", tint = Color.White, modifier = Modifier.size(12.dp))
                                        }
                                    }
                                }
                            }
                        }

                        // Action Buttons Row: Auto | Reset Crop | Rot L | Rot R | Apply Crop
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CropActionButton(
                                icon = Icons.Filled.AutoFixHigh,
                                label = "Auto",
                                testTag = "crop_auto_detect_button",
                                onClick = { viewModel.autoDetectActivePageEdges() }
                            )
                            CropActionButton(
                                icon = Icons.Filled.CropFree,
                                label = "Reset Crop",
                                testTag = "crop_reset_button",
                                onClick = {
                                    viewModel.resetActiveCropToFull()
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                }
                            )
                            CropActionButton(
                                icon = Icons.AutoMirrored.Filled.RotateLeft,
                                label = "Rot -90°",
                                testTag = "crop_rotate_left_button",
                                onClick = { viewModel.rotateActivePage90(clockwise = false) }
                            )
                            CropActionButton(
                                icon = Icons.AutoMirrored.Filled.RotateRight,
                                label = "Rotate",
                                testTag = "crop_rotate_button",
                                onClick = { viewModel.rotateActivePage90(clockwise = true) }
                            )
                            Button(
                                onClick = { viewModel.applyCropForAllPagesAndContinue(onProceedToEnhance) },
                                enabled = state.pages.isNotEmpty() && !state.isProcessing,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("crop_apply_button")
                            ) {
                                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Apply", fontWeight = FontWeight.SemiBold)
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
                    .padding(10.dp),
                contentAlignment = Alignment.Center
            ) {
                val bmp = previewBitmap
                if (bmp != null && !bmp.isRecycled && activePage != null) {
                    InteractiveCropCanvas(
                        bitmap = bmp,
                        quad = activePage.cropQuad,
                        onQuadChange = { viewModel.updateActiveCropQuad(it) },
                        zoomScale = zoomScale,
                        panOffset = panOffset,
                        onTransformChange = { newZoom, newPan ->
                            zoomScale = newZoom
                            panOffset = newPan
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Live Perspective-Corrected Crop Preview Card (tap to expand/collapse)
                    val croppedBmp = liveCroppedBitmap
                    if (showLivePreview && croppedBmp != null && !croppedBmp.isRecycled) {
                        Surface(
                            onClick = { expandLivePreview = !expandLivePreview },
                            shape = RoundedCornerShape(12.dp),
                            color = DeepNavy.copy(alpha = 0.92f),
                            border = BorderStroke(1.5.dp, CobaltBlue),
                            shadowElevation = 6.dp,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp)
                                .testTag("crop_live_preview_card")
                        ) {
                            Column(
                                modifier = Modifier.padding(6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(
                                            width = if (expandLivePreview) 168.dp else 86.dp,
                                            height = if (expandLivePreview) 220.dp else 112.dp
                                        )
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Image(
                                        bitmap = croppedBmp.asImageBitmap(),
                                        contentDescription = "Live cropped document preview",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (expandLivePreview) "Live Preview · Tap to shrink" else "Live Preview",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.9f)
                                )
                            }
                        }
                    }

                    // Zoom Controls Pill (Pinch-to-zoom + Tap controls)
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = DeepNavy.copy(alpha = 0.88f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    val next = (zoomScale - 0.5f).coerceAtLeast(1f)
                                    zoomScale = next
                                    if (next <= 1.01f) panOffset = Offset.Zero
                                },
                                enabled = zoomScale > 1.01f,
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("crop_zoom_out_button")
                            ) {
                                Icon(
                                    Icons.Filled.ZoomOut,
                                    contentDescription = "Zoom out",
                                    tint = if (zoomScale > 1.01f) Color.White else Color.White.copy(alpha = 0.35f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                text = String.format(Locale.US, "%.1fx", zoomScale),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        zoomScale = 1f
                                        panOffset = Offset.Zero
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                                    .testTag("crop_zoom_reset_button")
                            )
                            IconButton(
                                onClick = {
                                    zoomScale = (zoomScale + 0.5f).coerceAtMost(4f)
                                },
                                enabled = zoomScale < 3.99f,
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("crop_zoom_in_button")
                            ) {
                                Icon(
                                    Icons.Filled.ZoomIn,
                                    contentDescription = "Zoom in",
                                    tint = if (zoomScale < 3.99f) Color.White else Color.White.copy(alpha = 0.35f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = if (state.pages.isEmpty()) "No pages in session" else "Loading document preview…",
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        ProcessingOverlay(visible = state.isProcessing, label = state.processingLabel)
    }

    state.lowStorageStatus?.let { low ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissLowStorageDialog() },
            icon = { Icon(Icons.Filled.WarningAmber, null, tint = AccentAmber) },
            title = { Text("Low Device Storage") },
            text = {
                Text("Only ${low.availableMb} MB free (${low.requiredMb} MB needed). Clear scan cache to continue.")
            },
            confirmButton = {
                Button(onClick = { viewModel.clearScanCacheAndRecheckStorage() }) { Text("Clear Cache") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissLowStorageDialog() }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun CropActionButton(
    icon: ImageVector,
    label: String,
    testTag: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp)
            .testTag(testTag)
    ) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(22.dp))
        Spacer(modifier = Modifier.height(3.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.9f))
    }
}
