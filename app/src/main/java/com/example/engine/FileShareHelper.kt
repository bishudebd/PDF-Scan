package com.example.engine

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FileShareHelper {

    private const val TAG = "FileShareHelper"

    fun getUriForFile(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    fun sharePdf(context: Context, pdfFile: File, title: String): Boolean {
        if (!pdfFile.exists()) return false
        return runCatching {
            val uri = getUriForFile(context, pdfFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, title)
                // Attach ClipData so Android 13/14/15 Sharesheet and target apps reliably inherit read URI grants
                clipData = ClipData.newRawUri(title, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Share PDF Document").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooser)
            true
        }.onFailure { err ->
            Log.e(TAG, "Unable to share PDF ${pdfFile.absolutePath}: ${err.message}", err)
        }.getOrDefault(false)
    }

    fun shareImages(context: Context, files: List<File>, mimeType: String): Boolean {
        if (files.isEmpty()) return false
        return runCatching {
            val uris = ArrayList(files.filter { it.exists() }.map { getUriForFile(context, it) })
            if (uris.isEmpty()) return false

            val clip = ClipData.newRawUri("Exported Images", uris.first()).apply {
                for (i in 1 until uris.size) {
                    addItem(ClipData.Item(uris[i]))
                }
            }

            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = mimeType
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = mimeType
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            val chooser = Intent.createChooser(intent, "Share Exported Images").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooser)
            true
        }.onFailure { err ->
            Log.e(TAG, "Unable to share images: ${err.message}", err)
        }.getOrDefault(false)
    }

    fun shareText(context: Context, text: String, title: String = "Extracted OCR Text"): Boolean {
        return runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(intent, "Share Text").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        }.onFailure { err ->
            Log.e(TAG, "Unable to share text: ${err.message}", err)
        }.getOrDefault(false)
    }

    fun shareTextFile(context: Context, txtFile: File, title: String = "Extracted OCR Text"): Boolean {
        if (!txtFile.exists()) return false
        return runCatching {
            val uri = getUriForFile(context, txtFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, title)
                clipData = ClipData.newRawUri(title, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Share Text File").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooser)
            true
        }.onFailure { err ->
            Log.e(TAG, "Unable to share text file ${txtFile.absolutePath}: ${err.message}", err)
        }.getOrDefault(false)
    }

    fun copyToClipboard(context: Context, label: String, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.2f MB", mb)
    }

    fun formatDate(timestamp: Long): String {
        val formatter = SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault())
        return formatter.format(Date(timestamp))
    }

    fun formatShortDate(timestamp: Long): String {
        val formatter = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
        return formatter.format(Date(timestamp))
    }

    fun generateDefaultDocTitle(prefix: String = "Scan"): String {
        val formatter = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US)
        return "${prefix}_${formatter.format(Date())}"
    }
}
