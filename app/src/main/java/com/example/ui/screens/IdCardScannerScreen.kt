package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.PdfScanApplication
import com.example.data.model.ScanFilter
import com.example.engine.FileShareHelper
import com.example.engine.IdCardProcessedSide
import com.example.engine.IdCardSide
import com.example.ui.components.InteractiveCropCanvas
import com.example.ui.components.PrivacyConsentDialog
import com.example.ui.components.PrivacyDeviceOnlyBadge
import com.example.ui.components.ProcessingOverlay
import com.example.ui.theme.AccentEmerald
import com.example.ui.theme.CobaltBlue
import com.example.ui.theme.CobaltBlueSoft
import com.example.ui.viewmodel.IdCardScannerUiState
import com.example.ui.viewmodel.IdCardScannerViewModel
import com.example.ui.viewmodel.IdCardStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdCardScannerScreen(
    viewModel: IdCardScannerViewModel,
    onBack: () -> Unit,
    onOpenSavedPdf: (Long) -> Unit
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingGallerySide by remember { mutableStateOf(IdCardSide.FRONT) }
    var pendingConsentAction by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    BackHandler(enabled = state.step != IdCardStep.OVERVIEW) {
        viewModel.returnToOverview()
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.importPhotoForSide(uri, pendingGallerySide)
        }
    }

    val exportIdPdfAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { destUri ->
        if (destUri != null) {
            viewModel.exportSavedIdPdfToUri(destUri)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (state.step) {
            IdCardStep.CAMERA_CAPTURE -> {
                IdCardCameraCaptureView(
                    side = state.activeSide,
                    onClose = { viewModel.returnToOverview() },
                    onPickFromGallery = {
                        pendingGallerySide = state.activeSide
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onCaptured = { file ->
                        viewModel.handleCapturedCardFile(file, state.activeSide)
                    },
                    onError = { msg ->
                        viewModel.reportError(msg)
                        viewModel.returnToOverview()
                    }
                )
            }

            IdCardStep.MANUAL_ADJUST -> {
                IdCardManualAdjustScreen(
                    state = state,
                    viewModel = viewModel
                )
            }

            IdCardStep.COMBINED_PREVIEW -> {
                IdCardCombinedPreviewScreen(
                    state = state,
                    viewModel = viewModel,
                    onBackToOverview = { viewModel.returnToOverview() },
                    onRequestExportPdf = { suggestedName ->
                        pendingConsentAction = "Export Identity Card PDF" to {
                            exportIdPdfAsLauncher.launch(suggestedName)
                        }
                    },
                    onRequestSharePdf = { file, title ->
                        pendingConsentAction = "Share Identity Card PDF" to {
                            FileShareHelper.sharePdf(context, file, title)
                        }
                    },
                    onOpenInReader = onOpenSavedPdf
                )
            }

            IdCardStep.OVERVIEW -> {
                Scaffold(
                    modifier = Modifier.testTag("id_card_scanner_screen"),
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    containerColor = MaterialTheme.colorScheme.background,
                    topBar = {
                        TopAppBar(
                            title = {
                                Column {
                                    Text("ID Card Scanner", style = MaterialTheme.typography.titleLarge)
                                    Text(
                                        text = "Front & Back on 1 A4 PDF · Auto-Crop",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            },
                            navigationIcon = {
                                IconButton(onClick = onBack) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                        )
                    }
                ) { innerPadding ->
                    LazyColumn(
                        contentPadding = PaddingValues(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        item {
                            PrivacyDeviceOnlyBadge(
                                text = "Private ID Vault · Stored Only on Device · Never Uploaded or Sent to AI",
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        // Front Side Card Slot
                        item {
                            IdCardSlotCard(
                                side = IdCardSide.FRONT,
                                stepNumber = 1,
                                processedSide = state.frontSide,
                                onScanCamera = { viewModel.openCameraForSide(IdCardSide.FRONT) },
                                onPickGallery = {
                                    pendingGallerySide = IdCardSide.FRONT
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onManualAdjust = { viewModel.openManualAdjust(IdCardSide.FRONT) },
                                onQuickRotate = { viewModel.quickRotateSide(IdCardSide.FRONT, 90) }
                            )
                        }

                        // Back Side Card Slot
                        item {
                            IdCardSlotCard(
                                side = IdCardSide.BACK,
                                stepNumber = 2,
                                processedSide = state.backSide,
                                onScanCamera = { viewModel.openCameraForSide(IdCardSide.BACK) },
                                onPickGallery = {
                                    pendingGallerySide = IdCardSide.BACK
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onManualAdjust = { viewModel.openManualAdjust(IdCardSide.BACK) },
                                onQuickRotate = { viewModel.quickRotateSide(IdCardSide.BACK, 90) }
                            )
                        }

                        // Combine Action Button
                        item {
                            Button(
                                onClick = { viewModel.buildCombinedPreview() },
                                enabled = state.canGenerateCombined && !state.isProcessing,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp)
                                    .testTag("id_card_combine_button")
                            ) {
                                Icon(Icons.Filled.PictureAsPdf, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (state.canGenerateCombined) {
                                        "Combine Both Sides into 1 PDF Page"
                                    } else {
                                        "Scan Both Front & Back Sides to Continue"
                                    },
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                        }
                    }
                }
            }
        }

        ProcessingOverlay(
            visible = state.isProcessing,
            label = state.processingLabel
        )

        pendingConsentAction?.let { (label, action) ->
            PrivacyConsentDialog(
                actionLabel = label,
                detectedItems = listOf("Identity Card (Front & Back)"),
                onDismiss = { pendingConsentAction = null },
                onConfirm = {
                    pendingConsentAction = null
                    action()
                }
            )
        }
    }
}

@Composable
private fun IdCardSlotCard(
    side: IdCardSide,
    stepNumber: Int,
    processedSide: IdCardProcessedSide?,
    onScanCamera: () -> Unit,
    onPickGallery: () -> Unit,
    onManualAdjust: () -> Unit,
    onQuickRotate: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (processedSide != null) 1.5.dp else 1.dp,
            color = if (processedSide != null) AccentEmerald.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outline
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("id_card_slot_${side.name.lowercase()}")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (processedSide != null) AccentEmerald else CobaltBlue,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (processedSide != null) {
                                Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            } else {
                                Text("$stepNumber", color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Column {
                        Text(side.label, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = if (processedSide != null) "Auto-cropped · Ready" else "Capture or import ${side.label.lowercase()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (processedSide != null) AccentEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (processedSide != null) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = "Scanned", tint = AccentEmerald)
                }
            }

            // ISO ID-1 (1.586:1) Card Preview Area
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.586f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (processedSide != null && File(processedSide.croppedPath).exists()) {
                    AsyncImage(
                        model = File(processedSide.croppedPath),
                        contentDescription = "${side.label} preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().background(Color.White)
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Badge,
                            contentDescription = null,
                            tint = CobaltBlue.copy(alpha = 0.5f),
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "Place ${side.label} inside the frame",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (processedSide == null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onScanCamera,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("id_card_camera_${side.name.lowercase()}")
                    ) {
                        Icon(Icons.Filled.CameraAlt, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Scan ${side.label.substringBefore(" ")}")
                    }
                    OutlinedButton(
                        onClick = onPickGallery,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("id_card_gallery_${side.name.lowercase()}")
                    ) {
                        Icon(Icons.Filled.PhotoLibrary, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import")
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onManualAdjust,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .testTag("id_card_adjust_${side.name.lowercase()}")
                    ) {
                        Icon(Icons.Filled.Crop, null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Crop / Edit")
                    }
                    OutlinedButton(
                        onClick = onQuickRotate,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .testTag("id_card_rotate_${side.name.lowercase()}")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.RotateRight, null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Rotate 90°")
                    }
                    OutlinedButton(
                        onClick = onScanCamera,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.height(46.dp)
                    ) {
                        Icon(Icons.Filled.CameraAlt, contentDescription = "Retake", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun IdCardCameraCaptureView(
    side: IdCardSide,
    onClose: () -> Unit,
    onPickFromGallery: () -> Unit,
    onCaptured: (File) -> Unit,
    onError: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var flashMode by rememberSaveable { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }
    var isCapturing by remember { mutableStateOf(false) }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .build()
    }
    LaunchedEffect(flashMode) {
        imageCapture.flashMode = flashMode
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("id_card_camera_view")
    ) {
        if (hasPermission) {
            val previewView = remember { PreviewView(context) }
            DisposableEffect(lifecycleOwner) {
                val providerFuture = ProcessCameraProvider.getInstance(context)
                val executor = ContextCompat.getMainExecutor(context)
                providerFuture.addListener({
                    runCatching {
                        val provider = providerFuture.get()
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        provider.unbindAll()
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            imageCapture
                        )
                    }.onFailure { err ->
                        onError("Camera unavailable: ${err.localizedMessage ?: "Check hardware"}")
                    }
                }, executor)
                onDispose {
                    runCatching {
                        if (providerFuture.isDone) {
                            providerFuture.get().unbindAll()
                        }
                    }
                }
            }

            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize()
            )

            // ISO ID-1 Card Guide Frame Overlay (1.586:1 ratio)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cardW = size.width * 0.86f
                val cardH = cardW / 1.586f
                val left = (size.width - cardW) / 2f
                val top = (size.height - cardH) / 2f

                // Dim outside regions
                val scrim = Color.Black.copy(alpha = 0.56f)
                drawRect(scrim, topLeft = Offset.Zero, size = Size(size.width, top))
                drawRect(scrim, topLeft = Offset(0f, top + cardH), size = Size(size.width, size.height - (top + cardH)))
                drawRect(scrim, topLeft = Offset(0f, top), size = Size(left, cardH))
                drawRect(scrim, topLeft = Offset(left + cardW, top), size = Size(size.width - (left + cardW), cardH))

                // Crisp ID-1 border frame
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(left, top),
                    size = Size(cardW, cardH),
                    cornerRadius = CornerRadius(24f, 24f),
                    style = Stroke(width = 4f)
                )

                // Corner accent brackets
                val bracket = 38f
                val accent = Color(0xFF38BDF8)
                val stroke = 8f
                // TL
                drawLine(accent, Offset(left, top + bracket), Offset(left, top), stroke, StrokeCap.Round)
                drawLine(accent, Offset(left, top), Offset(left + bracket, top), stroke, StrokeCap.Round)
                // TR
                drawLine(accent, Offset(left + cardW - bracket, top), Offset(left + cardW, top), stroke, StrokeCap.Round)
                drawLine(accent, Offset(left + cardW, top), Offset(left + cardW, top + bracket), stroke, StrokeCap.Round)
                // BL
                drawLine(accent, Offset(left, top + cardH - bracket), Offset(left, top + cardH), stroke, StrokeCap.Round)
                drawLine(accent, Offset(left, top + cardH), Offset(left + bracket, top + cardH), stroke, StrokeCap.Round)
                // BR
                drawLine(accent, Offset(left + cardW - bracket, top + cardH), Offset(left + cardW, top + cardH), stroke, StrokeCap.Round)
                drawLine(accent, Offset(left + cardW, top + cardH - bracket), Offset(left + cardW, top + cardH), stroke, StrokeCap.Round)
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(28.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Camera permission is needed to scan your ID card, or you can import a photo from your device.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                        Text("Grant Camera")
                    }
                    OutlinedButton(onClick = onPickFromGallery) {
                        Text("Import Photo", color = Color.White)
                    }
                }
            }
        }

        // Top Bar Controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(48.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape)
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Close camera", tint = Color.White)
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = CobaltBlue
            ) {
                Text(
                    text = "Align ${side.label} inside frame",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }

            IconButton(
                onClick = {
                    flashMode = when (flashMode) {
                        ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                        ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                        else -> ImageCapture.FLASH_MODE_AUTO
                    }
                },
                modifier = Modifier
                    .size(48.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape)
            ) {
                Icon(
                    imageVector = when (flashMode) {
                        ImageCapture.FLASH_MODE_ON -> Icons.Filled.FlashOn
                        ImageCapture.FLASH_MODE_OFF -> Icons.Filled.FlashOff
                        else -> Icons.Filled.FlashAuto
                    },
                    contentDescription = "Toggle flash",
                    tint = Color.White
                )
            }
        }

        // Bottom Capture Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onPickFromGallery,
                modifier = Modifier
                    .size(52.dp)
                    .background(Color.White.copy(alpha = 0.2f), CircleShape)
            ) {
                Icon(Icons.Filled.PhotoLibrary, contentDescription = "Import photo", tint = Color.White)
            }

            // Shutter Button
            Surface(
                onClick = {
                    if (hasPermission && !isCapturing) {
                        isCapturing = true
                        val dir = File(context.cacheDir, "id_card_work").apply { mkdirs() }
                        val outFile = File(dir, "${side.name.lowercase()}_cam_${System.currentTimeMillis()}.jpg")
                        val options = ImageCapture.OutputFileOptions.Builder(outFile).build()
                        imageCapture.takePicture(
                            options,
                            ContextCompat.getMainExecutor(context),
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                    isCapturing = false
                                    onCaptured(outFile)
                                }

                                override fun onError(exception: ImageCaptureException) {
                                    isCapturing = false
                                    onError("ID card capture failed: ${exception.localizedMessage ?: "Camera error"}")
                                }
                            }
                        )
                    }
                },
                shape = CircleShape,
                color = Color.White,
                border = BorderStroke(4.dp, CobaltBlue),
                modifier = Modifier
                    .size(74.dp)
                    .testTag("id_card_shutter_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.CameraAlt, contentDescription = "Capture ${side.label}", tint = CobaltBlue, modifier = Modifier.size(30.dp))
                }
            }

            Spacer(modifier = Modifier.size(52.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IdCardManualAdjustScreen(
    state: IdCardScannerUiState,
    viewModel: IdCardScannerViewModel
) {
    val context = LocalContext.current
    val imageProcessor = (context.applicationContext as PdfScanApplication).container.imageProcessor
    val activeSide = state.activeSide
    val rawPath = if (activeSide == IdCardSide.FRONT) state.frontSide?.rawPath else state.backSide?.rawPath
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(rawPath, state.editingRotation) {
        zoomScale = 1f
        panOffset = Offset.Zero
    }

    val orientedBitmap by produceState<Bitmap?>(
        initialValue = null,
        key1 = rawPath,
        key2 = state.editingRotation
    ) {
        value = withContext(Dispatchers.Default) {
            val path = rawPath ?: return@withContext null
            val raw = imageProcessor.decodeSampledBitmapFromFile(path, 1400) ?: return@withContext null
            val normalizedRot = ((state.editingRotation % 360) + 360) % 360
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

    Scaffold(
        modifier = Modifier.testTag("id_card_manual_adjust_screen"),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Adjust ${activeSide.label}", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Drag corners to correct crop · Rotate ±90°",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { viewModel.returnToOverview() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Cancel adjustment")
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 8.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Quick Tools Row: Rotate Left, Rotate Right, Auto-Crop, Full Frame
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.rotateEditingCard(-90) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.RotateLeft, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("-90°", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { viewModel.rotateEditingCard(90) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.RotateRight, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("+90°", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { viewModel.autoDetectEditingQuad() },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Filled.AutoFixHigh, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Auto", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { viewModel.resetEditingQuadToFullFrame() },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Filled.CropFree, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Full", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    // Filter Chips
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(listOf(ScanFilter.ORIGINAL, ScanFilter.ENHANCED, ScanFilter.CRISP_DOC, ScanFilter.GRAYSCALE)) { filter ->
                            FilterChip(
                                selected = state.editingFilter == filter,
                                onClick = { viewModel.setEditingFilter(filter) },
                                label = { Text(filter.shortLabel) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = CobaltBlueSoft,
                                    selectedLabelColor = CobaltBlue
                                )
                            )
                        }
                    }

                    Button(
                        onClick = { viewModel.applyManualAdjustment() },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("id_card_apply_adjust_button")
                    ) {
                        Icon(Icons.Filled.Check, null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Apply Crop & Rotation (${state.editingRotation}°)")
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color(0xFF0A1220))
                .padding(12.dp),
            contentAlignment = Alignment.Center
        ) {
            val bmp = orientedBitmap
            if (bmp != null && !bmp.isRecycled) {
                InteractiveCropCanvas(
                    bitmap = bmp,
                    quad = state.editingQuad,
                    onQuadChange = { viewModel.updateEditingQuad(it) },
                    zoomScale = zoomScale,
                    panOffset = panOffset,
                    onTransformChange = { newZoom, newPan ->
                        zoomScale = newZoom
                        panOffset = newPan
                    },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = "Loading ID card preview…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.72f)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IdCardCombinedPreviewScreen(
    state: IdCardScannerUiState,
    viewModel: IdCardScannerViewModel,
    onBackToOverview: () -> Unit,
    onRequestExportPdf: (String) -> Unit,
    onRequestSharePdf: (File, String) -> Unit,
    onOpenInReader: (Long) -> Unit
) {
    var showPassword by remember { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.testTag("id_card_combined_preview_screen"),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Combined ID Card PDF", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Front & Back on 1 A4 Page",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBackToOverview) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to ID card sides")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            item {
                PrivacyDeviceOnlyBadge(
                    text = "Saved in Private Device Vault · Permission Required to Export/Share",
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // A4 Single-Page Preview
            item {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(0.707f)
                            .background(Color.White),
                        contentAlignment = Alignment.Center
                    ) {
                        val previewPath = state.combinedPreviewPath
                        if (previewPath != null && File(previewPath).exists()) {
                            AsyncImage(
                                model = File(previewPath),
                                contentDescription = "Combined Front and Back ID card A4 preview",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }

            // Document Name & Layout Settings
            item {
                OutlinedTextField(
                    value = state.documentTitle,
                    onValueChange = { viewModel.updateCombineOptions(title = it) },
                    label = { Text("ID Document Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("id_card_title_input")
                )
            }

            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Show FRONT / BACK Labels", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = state.includeLabels,
                                onCheckedChange = { viewModel.updateCombineOptions(includeLabels = it) }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Show Card Border Cut Guides", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = state.includeCutGuides,
                                onCheckedChange = { viewModel.updateCombineOptions(includeCutGuides = it) }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Password-Protect PDF (AES-128)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = "Encrypts ID card PDF on device",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.enablePasswordLock,
                                onCheckedChange = { viewModel.updateCombineOptions(enablePasswordLock = it) }
                            )
                        }
                        if (state.enablePasswordLock) {
                            OutlinedTextField(
                                value = state.pdfPassword,
                                onValueChange = { viewModel.updateCombineOptions(pdfPassword = it) },
                                label = { Text("PDF Open Password (min 4 chars)") },
                                singleLine = true,
                                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showPassword = !showPassword }) {
                                        Icon(
                                            if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            contentDescription = "Toggle password"
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            // Save Securely On-Device Button
            item {
                Button(
                    onClick = { viewModel.saveSecureCombinedIdPdf() },
                    enabled = !state.isProcessing && (!state.enablePasswordLock || state.pdfPassword.length >= 4),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("id_card_save_secure_button")
                ) {
                    Icon(if (state.enablePasswordLock) Icons.Filled.Lock else Icons.Filled.PictureAsPdf, null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        if (state.savedPdfFile != null) "Re-Save Securely on Device"
                        else "Save ID Card PDF Securely on Device"
                    )
                }
            }

            // Post-Save Explicit Permission Export / Share Actions
            val savedFile = state.savedPdfFile
            if (savedFile != null && savedFile.exists()) {
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = AccentEmerald.copy(alpha = 0.08f)),
                        border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.30f))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("Saved Privately on This Device", style = MaterialTheme.typography.titleMedium, color = AccentEmerald)
                            Text(
                                text = "${savedFile.name} · ${FileShareHelper.formatFileSize(savedFile.length())} · 1 A4 Page",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(
                                    onClick = { onRequestExportPdf(savedFile.name) },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("id_card_export_button")
                                ) {
                                    Icon(Icons.Filled.SaveAlt, null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Export PDF")
                                }
                                OutlinedButton(
                                    onClick = { onRequestSharePdf(savedFile, state.documentTitle) },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("id_card_share_button")
                                ) {
                                    Icon(Icons.Filled.Share, null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Share PDF")
                                }
                            }
                            state.savedDocumentId?.let { id ->
                                Button(
                                    onClick = { onOpenInReader(id) },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Open in PDF Reader")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
