package com.example.engine

import android.content.Context
import java.io.File

/**
 * Local-only privacy enforcement utilities for identity documents and sensitive OCR text.
 *
 * Guarantees:
 * - Zero cloud/AI transmission of Aadhaar, PAN, Passport, Driving License, or Voter ID data.
 * - Identity files are isolated in app-private storage (`filesDir/secure_id_docs/`) with
 *   `.nomedia` so Android MediaStore / gallery apps do not index them, and owner-only permissions.
 * - All export/share actions check [requiresExportPermission] so the UI always asks explicit
 *   user consent before leaving the app sandbox.
 */
object PrivacyGuard {

    const val SECURE_ID_DIR_NAME = "secure_id_docs"

    // Local regex detectors strictly for privacy warning & export confirmation — never logged or uploaded
    private val aadhaarPattern = Regex("""\b\d{4}[\s-]?\d{4}[\s-]?\d{4}\b""")
    private val panPattern = Regex("""\b[A-Z]{5}\d{4}[A-Z]\b""")
    private val idKeywordsPattern = Regex(
        pattern = """\b(aadhaar|aadhar|uidai|permanent account number|income tax department|pan card|passport|driving licen[cs]e|voter id|election commission|id[_\s-]?card|identity card)\b""",
        option = RegexOption.IGNORE_CASE
    )

    fun secureIdDocsDir(context: Context): File {
        val dir = File(context.filesDir, SECURE_ID_DIR_NAME).apply {
            if (!exists()) mkdirs()
            setReadable(false, false)
            setReadable(true, true)
            setWritable(false, false)
            setWritable(true, true)
            setExecutable(false, false)
            setExecutable(true, true)
        }
        val noMedia = File(dir, ".nomedia")
        if (!noMedia.exists()) {
            runCatching { noMedia.createNewFile() }
        }
        return dir
    }

    fun applyOwnerOnlyPermissions(file: File) {
        if (!file.exists()) return
        runCatching {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
    }

    fun isStoredInSecureIdVault(filePath: String): Boolean {
        val normalized = filePath.replace("\\", "/")
        return normalized.contains("/$SECURE_ID_DIR_NAME/")
    }

    fun containsSensitiveIdentityText(text: String): Boolean {
        if (text.isBlank()) return false
        return aadhaarPattern.containsMatchIn(text) ||
            panPattern.containsMatchIn(text) ||
            idKeywordsPattern.containsMatchIn(text)
    }

    fun detectSensitiveLabels(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val found = mutableListOf<String>()
        if (aadhaarPattern.containsMatchIn(text) ||
            text.contains("aadhaar", ignoreCase = true) ||
            text.contains("aadhar", ignoreCase = true) ||
            text.contains("uidai", ignoreCase = true)
        ) {
            found.add("Aadhaar")
        }
        if (panPattern.containsMatchIn(text) ||
            text.contains("permanent account number", ignoreCase = true) ||
            text.contains("pan card", ignoreCase = true)
        ) {
            found.add("PAN")
        }
        if (text.contains("passport", ignoreCase = true)) {
            found.add("Passport")
        }
        if (text.contains("driving licen", ignoreCase = true)) {
            found.add("Driving Licence")
        }
        if (text.contains("voter", ignoreCase = true) || text.contains("election commission", ignoreCase = true)) {
            found.add("Voter ID")
        }
        return found.distinct()
    }

    fun isIdentityDocument(
        pdfPath: String,
        title: String = "",
        ocrText: String = ""
    ): Boolean {
        if (isStoredInSecureIdVault(pdfPath)) return true
        if (idKeywordsPattern.containsMatchIn(title)) return true
        if (containsSensitiveIdentityText(ocrText)) return true
        return false
    }
}
