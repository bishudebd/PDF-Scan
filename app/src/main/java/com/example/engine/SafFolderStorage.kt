package com.example.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class FolderSaveOutcome(
    val savedCount: Int,
    val folderLabel: String,
    val savedUris: List<Uri>
)

/**
 * Native Android Storage Access Framework (SAF) file & folder manager.
 * Allows users to choose any output folder via OpenDocumentTree and saves generated PDFs
 * and JPG exports into that folder without requesting broad legacy storage permissions.
 */
class SafFolderStorage(private val context: Context) {

    fun persistFolderPermission(treeUri: Uri): String {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        } catch (_: SecurityException) {
            // Some providers do not support persistable grants; session grant still works
        }
        return resolveFolderDisplayName(treeUri)
    }

    fun resolveFolderDisplayName(treeUri: Uri): String {
        val docDir = DocumentFile.fromTreeUri(context, treeUri)
        val rawName = docDir?.name?.takeIf { it.isNotBlank() }
        if (rawName != null) return rawName
        val decoded = Uri.decode(treeUri.lastPathSegment ?: "Selected Folder")
        return decoded.substringAfterLast(':').ifBlank { "Selected Folder" }
    }

    fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else null
                }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Copies a source file from SAF URI into a private temporary file for safe non-destructive reading.
     */
    suspend fun copyUriToTempFile(sourceUri: Uri, targetFile: File): Boolean =
        withContext(Dispatchers.IO) {
            try {
                targetFile.parentFile?.mkdirs()
                val input = context.contentResolver.openInputStream(sourceUri) ?: return@withContext false
                input.use { src ->
                    FileOutputStream(targetFile).use { dst ->
                        src.copyTo(dst)
                        dst.flush()
                    }
                }
                targetFile.exists() && targetFile.length() > 0L
            } catch (_: Exception) {
                false
            }
        }

    /**
     * Writes a generated local file to an explicit SAF CreateDocument URI.
     */
    suspend fun saveFileToUri(sourceFile: File, destinationUri: Uri): Result<Long> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(sourceFile.exists() && sourceFile.length() > 0L) { "Generated file is empty" }
                val out = context.contentResolver.openOutputStream(destinationUri, "wt")
                    ?: error("Unable to open destination file for writing")
                var bytesWritten = 0L
                out.use { dst ->
                    sourceFile.inputStream().use { src ->
                        bytesWritten = src.copyTo(dst)
                    }
                    dst.flush()
                }
                require(bytesWritten > 0L) { "No bytes written to destination" }
                bytesWritten
            }
        }

    /**
     * Writes one or more generated files into a user-selected SAF tree folder, creating unique names
     * so existing user files are never overwritten.
     */
    suspend fun saveFilesToUserFolder(
        treeUriString: String,
        files: List<File>,
        mimeType: String
    ): Result<FolderSaveOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            require(treeUriString.isNotBlank()) { "No user output folder selected" }
            val treeUri = Uri.parse(treeUriString)
            val rootDir = DocumentFile.fromTreeUri(context, treeUri)
                ?: error("Selected folder is no longer accessible")
            require(rootDir.canWrite()) { "Selected folder is read-only. Please re-select the folder." }

            val savedUris = mutableListOf<Uri>()
            for (source in files) {
                if (!source.exists() || source.length() <= 0L) continue
                val uniqueName = buildUniqueFileName(rootDir, source.name)
                val targetDoc = rootDir.createFile(mimeType, uniqueName)
                    ?: error("Unable to create $uniqueName in selected folder")
                val out = context.contentResolver.openOutputStream(targetDoc.uri)
                    ?: error("Unable to write to $uniqueName")
                var copied = 0L
                out.use { dst ->
                    source.inputStream().use { src ->
                        copied = src.copyTo(dst)
                    }
                    dst.flush()
                }
                require(copied > 0L) { "Write verification failed for $uniqueName" }
                savedUris.add(targetDoc.uri)
            }

            require(savedUris.isNotEmpty()) { "No files were saved to the selected folder" }
            FolderSaveOutcome(
                savedCount = savedUris.size,
                folderLabel = resolveFolderDisplayName(treeUri),
                savedUris = savedUris
            )
        }
    }

    private fun buildUniqueFileName(dir: DocumentFile, desiredName: String): String {
        val base = desiredName.substringBeforeLast('.', desiredName)
        val ext = desiredName.substringAfterLast('.', "")
        if (dir.findFile(desiredName) == null) return desiredName
        var counter = 1
        while (counter <= 500) {
            val candidate = if (ext.isNotEmpty()) "${base}_$counter.$ext" else "${base}_$counter"
            if (dir.findFile(candidate) == null) return candidate
            counter++
        }
        val stamp = System.currentTimeMillis()
        return if (ext.isNotEmpty()) "${base}_$stamp.$ext" else "${base}_$stamp"
    }
}
