package com.example.ui.screens

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Highlight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.local.ScannedDocumentEntity
import com.example.data.model.PageSizeOption
import com.example.data.model.PdfQuality
import com.example.engine.FileShareHelper
import com.example.ui.theme.AccentEmerald
import com.example.ui.theme.CobaltBlue
import com.example.ui.theme.CobaltBlueSoft
import com.example.ui.viewmodel.PdfToolsUiState
import com.example.ui.viewmodel.PdfToolsViewModel
import java.io.File
import kotlin.math.roundToInt

/**
 * 1. Dedicated Image to PDF Converter panel with multi-image ordering, page size, and quality options.
 */
@Composable
fun ImageToPdfToolPanel(
    state: PdfToolsUiState,
    viewModel: PdfToolsViewModel,
    onPickImages: () -> Unit,
    onPdfCreated: (Long) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("tool_image_to_pdf_panel")
    ) {
        item {
            OutlinedButton(
                onClick = onPickImages,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .testTag("img2pdf_pick_images_button")
            ) {
                Icon(Icons.Filled.AddPhotoAlternate, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    if (state.imageToPdfFiles.isEmpty()) "Select Images from Device"
                    else "Add More Images (${state.imageToPdfFiles.size} selected)"
                )
            }
        }

        if (state.imageToPdfFiles.isNotEmpty()) {
            item {
                Text("Page Order (${state.imageToPdfFiles.size})", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    itemsIndexed(state.imageToPdfFiles) { idx, file ->
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier.width(126.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(132.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                ) {
                                    AsyncImage(
                                        model = file,
                                        contentDescription = "Image ${idx + 1}",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = CobaltBlue,
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(4.dp)
                                    ) {
                                        Text(
                                            text = "${idx + 1}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(
                                        onClick = { viewModel.moveImageToPdfItem(idx, idx - 1) },
                                        enabled = idx > 0,
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Move left", modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        onClick = { viewModel.removeImageToPdfItem(idx) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Filled.DeleteOutline,
                                            "Remove image",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.moveImageToPdfItem(idx, idx + 1) },
                                        enabled = idx < state.imageToPdfFiles.lastIndex,
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowForward, "Move right", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = state.imageToPdfTitle,
                    onValueChange = { viewModel.updateImageToPdfConfig(title = it) },
                    label = { Text("Output PDF Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                Text("Page Size", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PageSizeOption.entries.forEach { size ->
                        FilterChip(
                            selected = state.imageToPdfPageSize == size,
                            onClick = { viewModel.updateImageToPdfConfig(pageSize = size) },
                            label = { Text(size.name) }
                        )
                    }
                }
            }

            item {
                Text("PDF Quality", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PdfQuality.entries.forEach { q ->
                        FilterChip(
                            selected = state.imageToPdfQuality == q,
                            onClick = { viewModel.updateImageToPdfConfig(quality = q) },
                            label = { Text(q.name.lowercase().replaceFirstChar { it.uppercase() }) }
                        )
                    }
                }
            }

            item {
                Button(
                    onClick = { viewModel.executeImageToPdf(onPdfCreated) },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("img2pdf_convert_button")
                ) {
                    Icon(Icons.Filled.PictureAsPdf, null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Convert ${state.imageToPdfFiles.size} Image(s) to PDF")
                }
            }
        }
    }
}

/**
 * 5, 6, 7. Lossless PDF Page Organizer: Rotate, Reorder & Delete pages while preserving the original file.
 */
@Composable
fun OrganizePagesToolPanel(
    state: PdfToolsUiState,
    documents: List<ScannedDocumentEntity>,
    viewModel: PdfToolsViewModel,
    onImportPdf: () -> Unit,
    onSaved: (Long) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("tool_organize_pages_panel")
    ) {
        item {
            OutlinedButton(
                onClick = onImportPdf,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.UploadFile, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Import External PDF to Edit Pages")
            }
        }

        item {
            Text("Select PDF Document", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            DocumentHorizontalPicker(
                documents = documents,
                selectedDocId = state.selectedOrganizeDocId,
                onSelect = { viewModel.selectDocumentForOrganize(it) }
            )
        }

        if (state.organizerItems.isNotEmpty()) {
            item {
                Text(
                    text = "Rotate, Reorder or Delete Pages (${state.organizerItems.size} remaining)",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = "Original PDF file is preserved. Changes are saved to a new PDF.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            itemsIndexed(state.organizerItems, key = { _, item -> item.id }) { idx, item ->
                Card(
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("organize_page_card_$idx")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 64.dp, height = 84.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            AsyncImage(
                                model = File(item.thumbnailPath),
                                contentDescription = "Page ${idx + 1}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { rotationZ = item.extraRotationDegrees.toFloat() }
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Position #${idx + 1} (Original Page ${item.originalPageIndex + 1})",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = if (item.extraRotationDegrees == 0) "Rotation: 0°"
                                else "Rotated +${item.extraRotationDegrees}°",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (item.extraRotationDegrees == 0) MaterialTheme.colorScheme.onSurfaceVariant else CobaltBlue
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                IconButton(
                                    onClick = { viewModel.rotateOrganizerPage(idx, -90) },
                                    modifier = Modifier
                                        .size(38.dp)
                                        .testTag("organize_rotate_left_$idx")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.RotateLeft, "Rotate left 90°", tint = CobaltBlue)
                                }
                                IconButton(
                                    onClick = { viewModel.rotateOrganizerPage(idx, 90) },
                                    modifier = Modifier
                                        .size(38.dp)
                                        .testTag("organize_rotate_right_$idx")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.RotateRight, "Rotate right 90°", tint = CobaltBlue)
                                }
                                IconButton(
                                    onClick = { viewModel.moveOrganizerPage(idx, idx - 1) },
                                    enabled = idx > 0,
                                    modifier = Modifier
                                        .size(38.dp)
                                        .testTag("organize_move_up_$idx")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Move earlier")
                                }
                                IconButton(
                                    onClick = { viewModel.moveOrganizerPage(idx, idx + 1) },
                                    enabled = idx < state.organizerItems.lastIndex,
                                    modifier = Modifier
                                        .size(38.dp)
                                        .testTag("organize_move_down_$idx")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowForward, "Move later")
                                }
                                IconButton(
                                    onClick = { viewModel.deleteOrganizerPage(idx) },
                                    enabled = state.organizerItems.size > 1,
                                    modifier = Modifier
                                        .size(38.dp)
                                        .testTag("organize_delete_$idx")
                                ) {
                                    Icon(
                                        Icons.Filled.DeleteOutline,
                                        "Delete page",
                                        tint = if (state.organizerItems.size > 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = state.organizerOutputTitle,
                    onValueChange = { viewModel.updateOrganizerTitle(it) },
                    label = { Text("New PDF Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                Button(
                    onClick = { viewModel.executeOrganizePages(onSaved) },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("organize_save_button")
                ) {
                    Text("Save Updated PDF (${state.organizerItems.size} Pages)")
                }
            }
        }
    }
}

/**
 * 8. Add Real Embedded Vector Text to PDF with live placement preview.
 */
@Composable
fun AddTextToPdfToolPanel(
    state: PdfToolsUiState,
    documents: List<ScannedDocumentEntity>,
    viewModel: PdfToolsViewModel,
    onImportPdf: () -> Unit,
    onSaved: (Long) -> Unit
) {
    val textColors = remember {
        listOf(
            AndroidColor.rgb(15, 37, 71),
            AndroidColor.rgb(0, 0, 0),
            AndroidColor.rgb(37, 99, 235),
            AndroidColor.rgb(220, 38, 38),
            AndroidColor.rgb(5, 150, 105)
        )
    }

    LazyColumn(
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("tool_add_text_panel")
    ) {
        item {
            OutlinedButton(
                onClick = onImportPdf,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.UploadFile, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Import External PDF")
            }
        }

        item {
            Text("Select PDF Document", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            DocumentHorizontalPicker(
                documents = documents,
                selectedDocId = state.selectedTextDocId,
                onSelect = { viewModel.selectDocumentForText(it) }
            )
        }

        if (state.textDocPagePaths.isNotEmpty()) {
            item {
                PageIndexChipRow(
                    pageCount = state.textDocPagePaths.size,
                    selectedIndex = state.textTargetPageIndex,
                    onSelect = { viewModel.updateTextAnnotation(pageIndex = it) }
                )
            }

            item {
                val pagePath = state.textDocPagePaths.getOrNull(state.textTargetPageIndex)
                if (pagePath != null) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(0.75f)
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                            .background(Color.White)
                    ) {
                        val boxW = constraints.maxWidth.toFloat()
                        val boxH = constraints.maxHeight.toFloat()
                        AsyncImage(
                            model = File(pagePath),
                            contentDescription = "PDF page preview",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )
                        val previewText = state.textInput.ifBlank { "Your text preview" }
                        Text(
                            text = previewText,
                            color = Color(state.textColorArgb),
                            fontSize = (state.textFontSizePt * 0.72f).coerceIn(10f, 32f).sp,
                            fontWeight = if (state.textBold) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        x = (boxW * state.textPosX).roundToInt(),
                                        y = (boxH * state.textPosY).roundToInt()
                                    )
                                }
                                .background(Color.White.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = state.textInput,
                    onValueChange = { viewModel.updateTextAnnotation(text = it) },
                    label = { Text("Text to Add") },
                    placeholder = { Text("e.g., Approved · Paid · Confidential") },
                    minLines = 2,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_text_input")
                )
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Bold Style", style = MaterialTheme.typography.titleSmall)
                        Switch(
                            checked = state.textBold,
                            onCheckedChange = { viewModel.updateTextAnnotation(bold = it) }
                        )
                    }
                    Text("Text Color", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        textColors.forEach { argb ->
                            val selected = state.textColorArgb == argb
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .border(
                                        width = if (selected) 3.dp else 1.dp,
                                        color = if (selected) CobaltBlue else MaterialTheme.colorScheme.outline,
                                        shape = CircleShape
                                    )
                                    .clickable { viewModel.updateTextAnnotation(colorArgb = argb) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    Text("Font Size: ${state.textFontSizePt.roundToInt()} pt", style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = state.textFontSizePt,
                        onValueChange = { viewModel.updateTextAnnotation(fontSizePt = it) },
                        valueRange = 10f..44f
                    )
                    Text("Horizontal Position", style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = state.textPosX,
                        onValueChange = { viewModel.updateTextAnnotation(posX = it) },
                        valueRange = 0.05f..0.80f
                    )
                    Text("Vertical Position", style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = state.textPosY,
                        onValueChange = { viewModel.updateTextAnnotation(posY = it) },
                        valueRange = 0.06f..0.90f
                    )
                }
            }

            item {
                Button(
                    onClick = { viewModel.executeAddText(onSaved) },
                    enabled = state.textInput.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("add_text_apply_button")
                ) {
                    Icon(Icons.Filled.TextFields, null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Embed Text & Save New PDF")
                }
            }
        }
    }
}

/**
 * 9. Highlight PDF with live translucent highlight bar placement preview.
 */
@Composable
fun HighlightPdfToolPanel(
    state: PdfToolsUiState,
    documents: List<ScannedDocumentEntity>,
    viewModel: PdfToolsViewModel,
    onImportPdf: () -> Unit,
    onSaved: (Long) -> Unit
) {
    val highlightColors = remember {
        listOf(
            AndroidColor.rgb(255, 235, 59),  // Yellow
            AndroidColor.rgb(110, 231, 183), // Mint
            AndroidColor.rgb(249, 168, 212), // Pink
            AndroidColor.rgb(125, 211, 252)  // Sky
        )
    }

    LazyColumn(
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("tool_highlight_pdf_panel")
    ) {
        item {
            OutlinedButton(
                onClick = onImportPdf,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.UploadFile, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Import External PDF")
            }
        }

        item {
            Text("Select PDF Document", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            DocumentHorizontalPicker(
                documents = documents,
                selectedDocId = state.selectedHighlightDocId,
                onSelect = { viewModel.selectDocumentForHighlight(it) }
            )
        }

        if (state.highlightDocPagePaths.isNotEmpty()) {
            item {
                PageIndexChipRow(
                    pageCount = state.highlightDocPagePaths.size,
                    selectedIndex = state.highlightTargetPageIndex,
                    onSelect = { viewModel.updateHighlightSpec(pageIndex = it) }
                )
            }

            item {
                val pagePath = state.highlightDocPagePaths.getOrNull(state.highlightTargetPageIndex)
                if (pagePath != null) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(0.75f)
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                            .background(Color.White)
                    ) {
                        val boxW = maxWidth
                        val boxH = maxHeight
                        AsyncImage(
                            model = File(pagePath),
                            contentDescription = "Highlight preview",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .offset(x = boxW * state.highlightLeftNorm, y = boxH * state.highlightTopNorm)
                                .size(width = boxW * state.highlightWidthNorm, height = boxH * state.highlightHeightNorm)
                                .background(Color(state.highlightColorArgb).copy(alpha = 0.42f))
                                .border(1.dp, Color(state.highlightColorArgb))
                        )
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Highlight Color", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        highlightColors.forEach { argb ->
                            val selected = state.highlightColorArgb == argb
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .border(
                                        width = if (selected) 3.dp else 1.dp,
                                        color = if (selected) CobaltBlue else MaterialTheme.colorScheme.outline,
                                        shape = CircleShape
                                    )
                                    .clickable { viewModel.updateHighlightSpec(colorArgb = argb) },
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) Icon(Icons.Filled.Check, null, tint = Color.Black, modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    Text("Horizontal Offset", style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = state.highlightLeftNorm,
                        onValueChange = { viewModel.updateHighlightSpec(leftNorm = it) },
                        valueRange = 0.02f..0.75f
                    )
                    Text("Vertical Position", style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = state.highlightTopNorm,
                        onValueChange = { viewModel.updateHighlightSpec(topNorm = it) },
                        valueRange = 0.02f..0.88f
                    )
                    Text("Highlight Width", style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = state.highlightWidthNorm,
                        onValueChange = { viewModel.updateHighlightSpec(widthNorm = it) },
                        valueRange = 0.12f..0.92f
                    )
                    Text("Highlight Height", style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = state.highlightHeightNorm,
                        onValueChange = { viewModel.updateHighlightSpec(heightNorm = it) },
                        valueRange = 0.03f..0.28f
                    )
                }
            }

            item {
                Button(
                    onClick = { viewModel.executeHighlightPdf(onSaved) },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("highlight_apply_button")
                ) {
                    Icon(Icons.Filled.Highlight, null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Apply Highlight & Save New PDF")
                }
            }
        }
    }
}

/**
 * 11. PDF Password Protection & AES-128 Encrypted PDF Export panel.
 */
@Composable
fun ProtectPdfToolPanel(
    state: PdfToolsUiState,
    documents: List<ScannedDocumentEntity>,
    viewModel: PdfToolsViewModel,
    onImportPdf: () -> Unit,
    onExportEncryptedToLocation: (String) -> Unit,
    onProtectedCreated: (Long) -> Unit
) {
    val context = LocalContext.current
    var showPasswords by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("tool_protect_pdf_panel")
    ) {
        item {
            OutlinedButton(
                onClick = onImportPdf,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.UploadFile, null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Import External PDF to Encrypt")
            }
        }

        item {
            Text("Select PDF to Password-Protect", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            DocumentHorizontalPicker(
                documents = documents,
                selectedDocId = state.selectedProtectDocId,
                onSelect = { viewModel.selectDocumentForProtect(it) }
            )
        }

        if (state.selectedProtectDocId != null) {
            item {
                OutlinedTextField(
                    value = state.protectOutputTitle,
                    onValueChange = { viewModel.updateProtectConfig(outputTitle = it) },
                    label = { Text("Encrypted PDF Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                OutlinedTextField(
                    value = state.protectUserPassword,
                    onValueChange = { viewModel.updateProtectConfig(userPassword = it) },
                    label = { Text("Set Open Password (min 4 chars)") },
                    singleLine = true,
                    visualTransformation = if (showPasswords) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPasswords = !showPasswords }) {
                            Icon(
                                if (showPasswords) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = "Toggle password visibility"
                            )
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("protect_password_input")
                )
            }

            item {
                OutlinedTextField(
                    value = state.protectConfirmPassword,
                    onValueChange = { viewModel.updateProtectConfig(confirmPassword = it) },
                    label = { Text("Confirm Password") },
                    singleLine = true,
                    visualTransformation = if (showPasswords) VisualTransformation.None else PasswordVisualTransformation(),
                    isError = state.protectConfirmPassword.isNotEmpty() && state.protectUserPassword != state.protectConfirmPassword,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("protect_confirm_password_input")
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
                            Text("Allow Printing", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = state.protectAllowPrinting,
                                onCheckedChange = { viewModel.updateProtectConfig(allowPrinting = it) }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Allow Text Copying", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = state.protectAllowCopying,
                                onCheckedChange = { viewModel.updateProtectConfig(allowCopying = it) }
                            )
                        }
                    }
                }
            }

            item {
                Button(
                    onClick = { viewModel.executeProtectPdf(onProtectedCreated) },
                    enabled = state.protectUserPassword.length >= 4 && state.protectUserPassword == state.protectConfirmPassword,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CobaltBlue),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("protect_encrypt_button")
                ) {
                    Icon(Icons.Filled.Lock, null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Encrypt PDF (AES-128)")
                }
            }
        }

        val protectedFile = state.lastProtectedPdfFile
        if (protectedFile != null && protectedFile.exists()) {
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
                        Text("AES-128 Encrypted PDF Ready", style = MaterialTheme.typography.titleMedium, color = AccentEmerald)
                        Text(
                            text = "${protectedFile.name} · ${FileShareHelper.formatFileSize(protectedFile.length())}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { onExportEncryptedToLocation(protectedFile.name) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.SaveAlt, null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Save As")
                            }
                            OutlinedButton(
                                onClick = { FileShareHelper.sharePdf(context, protectedFile, protectedFile.nameWithoutExtension) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Filled.Share, null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Share")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DocumentHorizontalPicker(
    documents: List<ScannedDocumentEntity>,
    selectedDocId: Long?,
    onSelect: (Long) -> Unit
) {
    if (documents.isEmpty()) {
        Text(
            text = "No saved PDFs yet. Tap \"Import External PDF\" above or scan a document.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        itemsIndexed(documents) { _, doc ->
            val selected = selectedDocId == doc.id
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) CobaltBlueSoft else MaterialTheme.colorScheme.surface
                ),
                border = BorderStroke(
                    if (selected) 2.dp else 1.dp,
                    if (selected) CobaltBlue else MaterialTheme.colorScheme.outline
                ),
                modifier = Modifier
                    .width(152.dp)
                    .clickable { onSelect(doc.id) }
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = doc.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${doc.pageCount} pg · ${FileShareHelper.formatFileSize(doc.fileSizeBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun PageIndexChipRow(
    pageCount: Int,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    if (pageCount <= 1) return
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(pageCount) { idx ->
            FilterChip(
                selected = selectedIndex == idx,
                onClick = { onSelect(idx) },
                label = { Text("Page ${idx + 1}") }
            )
        }
    }
}
