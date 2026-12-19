package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.PageSizeOption
import com.example.data.model.PdfExportSizePreset
import com.example.data.model.PdfQuality
import com.example.data.model.ScanFilter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "pdf_scan_prefs")

data class UserSettings(
    val onboardingCompleted: Boolean = false,
    val defaultFilter: ScanFilter = ScanFilter.ENHANCED,
    val defaultPdfQuality: PdfQuality = PdfQuality.HIGH,
    val defaultPageSize: PageSizeOption = PageSizeOption.A4,
    val pdfExportSizePreset: PdfExportSizePreset = PdfExportSizePreset.BALANCED,
    val maxPdfExportSizeBytes: Long = PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
    val autoEdgeDetection: Boolean = true,
    val autoCaptureEnabled: Boolean = false,
    val darkThemeEnabled: Boolean = false,
    val savedSignaturePath: String = "",
    val outputFolderUri: String = "",
    val outputFolderLabel: String = ""
) {
    val effectiveMaxPdfBytes: Long
        get() = when (pdfExportSizePreset) {
            PdfExportSizePreset.CUSTOM -> maxPdfExportSizeBytes.coerceIn(
                PdfExportSizePreset.MIN_CUSTOM_PDF_EXPORT_BYTES,
                PdfExportSizePreset.MAX_CUSTOM_PDF_EXPORT_BYTES
            )
            else -> pdfExportSizePreset.defaultLimitBytes
        }
}

class PreferencesManager(private val context: Context) {

    private object Keys {
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val DEFAULT_FILTER = stringPreferencesKey("default_filter")
        val DEFAULT_PDF_QUALITY = stringPreferencesKey("default_pdf_quality")
        val DEFAULT_PAGE_SIZE = stringPreferencesKey("default_page_size")
        val PDF_EXPORT_SIZE_PRESET = stringPreferencesKey("pdf_export_size_preset")
        val MAX_PDF_EXPORT_SIZE_BYTES = longPreferencesKey("max_pdf_export_size_bytes")
        val AUTO_EDGE_DETECTION = booleanPreferencesKey("auto_edge_detection")
        val AUTO_CAPTURE_ENABLED = booleanPreferencesKey("auto_capture_enabled")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val SAVED_SIGNATURE_PATH = stringPreferencesKey("saved_signature_path")
        val OUTPUT_FOLDER_URI = stringPreferencesKey("output_folder_uri")
        val OUTPUT_FOLDER_LABEL = stringPreferencesKey("output_folder_label")
    }

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        UserSettings(
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            defaultFilter = ScanFilter.fromName(prefs[Keys.DEFAULT_FILTER] ?: ScanFilter.ENHANCED.name),
            defaultPdfQuality = PdfQuality.fromName(prefs[Keys.DEFAULT_PDF_QUALITY] ?: PdfQuality.HIGH.name),
            defaultPageSize = PageSizeOption.fromName(prefs[Keys.DEFAULT_PAGE_SIZE] ?: PageSizeOption.A4.name),
            pdfExportSizePreset = PdfExportSizePreset.fromName(
                prefs[Keys.PDF_EXPORT_SIZE_PRESET] ?: PdfExportSizePreset.BALANCED.name
            ),
            maxPdfExportSizeBytes = prefs[Keys.MAX_PDF_EXPORT_SIZE_BYTES]
                ?: PdfExportSizePreset.DEFAULT_MAX_PDF_EXPORT_BYTES,
            autoEdgeDetection = prefs[Keys.AUTO_EDGE_DETECTION] ?: true,
            autoCaptureEnabled = prefs[Keys.AUTO_CAPTURE_ENABLED] ?: false,
            darkThemeEnabled = prefs[Keys.DARK_THEME] ?: false,
            savedSignaturePath = prefs[Keys.SAVED_SIGNATURE_PATH] ?: "",
            outputFolderUri = prefs[Keys.OUTPUT_FOLDER_URI] ?: "",
            outputFolderLabel = prefs[Keys.OUTPUT_FOLDER_LABEL] ?: ""
        )
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.dataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setDefaultFilter(filter: ScanFilter) {
        context.dataStore.edit { it[Keys.DEFAULT_FILTER] = filter.name }
    }

    suspend fun setDefaultPdfQuality(quality: PdfQuality) {
        context.dataStore.edit { it[Keys.DEFAULT_PDF_QUALITY] = quality.name }
    }

    suspend fun setDefaultPageSize(size: PageSizeOption) {
        context.dataStore.edit { it[Keys.DEFAULT_PAGE_SIZE] = size.name }
    }

    suspend fun setPdfExportSizePreset(preset: PdfExportSizePreset) {
        context.dataStore.edit {
            it[Keys.PDF_EXPORT_SIZE_PRESET] = preset.name
            if (preset != PdfExportSizePreset.CUSTOM) {
                it[Keys.MAX_PDF_EXPORT_SIZE_BYTES] = preset.defaultLimitBytes
            }
        }
    }

    suspend fun setCustomMaxPdfExportSizeBytes(bytes: Long) {
        val clamped = bytes.coerceIn(
            PdfExportSizePreset.MIN_CUSTOM_PDF_EXPORT_BYTES,
            PdfExportSizePreset.MAX_CUSTOM_PDF_EXPORT_BYTES
        )
        context.dataStore.edit {
            it[Keys.PDF_EXPORT_SIZE_PRESET] = PdfExportSizePreset.CUSTOM.name
            it[Keys.MAX_PDF_EXPORT_SIZE_BYTES] = clamped
        }
    }

    suspend fun setAutoEdgeDetection(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_EDGE_DETECTION] = enabled }
    }

    suspend fun setAutoCaptureEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_CAPTURE_ENABLED] = enabled }
    }

    suspend fun setDarkThemeEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DARK_THEME] = enabled }
    }

    suspend fun setSavedSignaturePath(path: String) {
        context.dataStore.edit { it[Keys.SAVED_SIGNATURE_PATH] = path }
    }

    suspend fun setOutputFolder(uriString: String, displayLabel: String) {
        context.dataStore.edit {
            it[Keys.OUTPUT_FOLDER_URI] = uriString
            it[Keys.OUTPUT_FOLDER_LABEL] = displayLabel
        }
    }

    suspend fun clearOutputFolder() {
        context.dataStore.edit {
            it[Keys.OUTPUT_FOLDER_URI] = ""
            it[Keys.OUTPUT_FOLDER_LABEL] = ""
        }
    }
}
