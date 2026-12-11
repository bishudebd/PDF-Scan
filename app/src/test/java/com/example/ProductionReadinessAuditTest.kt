package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.example.engine.FileShareHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProductionReadinessAuditTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `application identity and launcher icon resources are properly configured`() {
        assertEquals("com.pdfscan.document.scanner", BuildConfig.APPLICATION_ID)
        assertEquals("PDF Scan", context.getString(R.string.app_name))
        assertNotEquals(0, R.mipmap.ic_launcher)
        assertNotEquals(0, R.mipmap.ic_launcher_round)
        assertNotNull(context.getDrawable(R.mipmap.ic_launcher))
    }

    @Test
    fun `manifest permissions comply with Google Play least-privilege policy`() {
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val perms = pkgInfo.requestedPermissions?.toSet().orEmpty()

        // Camera permission is required for document & ID card scanning
        assertTrue(perms.contains(Manifest.permission.CAMERA))

        // Broad storage/media permissions must NOT be declared (Photo Picker + SAF used instead)
        assertFalse(perms.contains(Manifest.permission.READ_EXTERNAL_STORAGE))
        assertFalse(perms.contains(Manifest.permission.WRITE_EXTERNAL_STORAGE))
        assertFalse(perms.contains("android.permission.READ_MEDIA_IMAGES"))
        assertFalse(perms.contains("android.permission.READ_MEDIA_VIDEO"))
        assertFalse(perms.contains("android.permission.MANAGE_EXTERNAL_STORAGE"))
    }

    @Test
    fun `FileProvider resolves URIs for standard documents, exports, and private ID card PDFs`() {
        val docDir = File(context.filesDir, "documents/audit_doc").apply { mkdirs() }
        val stdPdf = File(docDir, "sample.pdf").apply { writeText("%PDF-1.4\n%%EOF") }

        val idDir = File(context.filesDir, "secure_id_docs/audit_id").apply { mkdirs() }
        val idPdf = File(idDir, "id_card.pdf").apply { writeText("%PDF-1.4\n%%EOF") }

        val exportDir = File(context.filesDir, "exports/audit_exp").apply { mkdirs() }
        val exportImg = File(exportDir, "page_1.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        try {
            val stdUri = FileShareHelper.getUriForFile(context, stdPdf)
            val idUri = FileShareHelper.getUriForFile(context, idPdf)
            val expUri = FileShareHelper.getUriForFile(context, exportImg)

            assertEquals("content", stdUri.scheme)
            assertEquals("content", idUri.scheme)
            assertEquals("content", expUri.scheme)
            assertTrue(stdUri.authority!!.endsWith(".fileprovider"))
            assertTrue(idUri.authority!!.endsWith(".fileprovider"))
            assertTrue(expUri.authority!!.endsWith(".fileprovider"))
        } finally {
            docDir.deleteRecursively()
            idDir.deleteRecursively()
            exportDir.deleteRecursively()
        }
    }

    @Test
    fun `FileShareHelper safely returns false for missing files without crashing`() {
        val missingPdf = File(context.filesDir, "documents/does_not_exist.pdf")
        val missingTxt = File(context.filesDir, "exports/does_not_exist.txt")

        assertFalse(FileShareHelper.sharePdf(context, missingPdf, "Missing"))
        assertFalse(FileShareHelper.shareImages(context, listOf(missingPdf), "image/jpeg"))
        assertFalse(FileShareHelper.shareTextFile(context, missingTxt, "Missing"))
    }
}
