package com.cairnlabs.core.imports

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.files.AndroidFileImporter
import com.cairnlabs.core.files.TestDocumentsProvider
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P9.2 on a phone: `ACTION_SEND` and `ACTION_SEND_MULTIPLE` read as other apps
 * send them, keeping only `content://` URIs from other apps. Nothing is read
 * from the URIs here, except in the document test, which saves one the way
 * the Save button does (P16.5).
 */
class IncomingShareDeviceTest {

    private val pkg = InstrumentationRegistry.getInstrumentation().targetContext.packageName

    @Test
    fun oneStreamIsKept() {
        val uri = Uri.parse("content://media/external/images/media/42")
        val intent = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri)
        assertEquals(listOf(uri), IncomingShareIntents.urisOf(intent, pkg))
    }

    @Test
    fun severalStreamsKeepOnlyOtherAppsContentUrisOnce() {
        val ok = Uri.parse("content://com.example.provider/a.jpg")
        val uris = arrayListOf(
            ok,
            Uri.parse("file:///sdcard/DCIM/b.jpg"),
            Uri.parse("content://$pkg.share/share/x/photo-1.jpg"),
            Uri.parse("content://$pkg.capture/capture/y.jpg"),
            ok,
        )
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        assertEquals(listOf(ok), IncomingShareIntents.urisOf(intent, pkg))
    }

    @Test
    fun aUriOnlyInClipDataIsFound() {
        val uri = Uri.parse("content://com.example.provider/c.mp4")
        val intent = Intent(Intent.ACTION_SEND).setType("video/mp4").apply { clipData = ClipData.newRawUri("", uri) }
        assertEquals(listOf(uri), IncomingShareIntents.urisOf(intent, pkg))
    }

    @Test
    fun otherActionsAndMalformedSharesGiveNothing() {
        assertTrue(IncomingShareIntents.urisOf(Intent(Intent.ACTION_VIEW, Uri.parse("content://com.example.provider/d.jpg")), pkg).isEmpty())
        assertTrue(IncomingShareIntents.urisOf(Intent(Intent.ACTION_SEND).setType("image/jpeg"), pkg).isEmpty())
        assertTrue(IncomingShareIntents.urisOf(Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, "not a uri"), pkg).isEmpty())
    }

    /** P16.5 final review: text or a link with no stream is told apart, so the owner hears only files can be saved. */
    @Test
    fun aShareOfOnlyTextIsToldApart() {
        val text = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://example.com/a")
        assertTrue(IncomingShareIntents.urisOf(text, pkg).isEmpty())
        assertTrue(IncomingShareIntents.isTextOnly(text, pkg))
        val clipText = Intent(Intent.ACTION_SEND).setType("text/plain").apply { clipData = ClipData.newPlainText("", "hello") }
        assertTrue(IncomingShareIntents.isTextOnly(clipText, pkg))

        // A share with a stream is not, even with text beside it; nor is anything that is not a share.
        val withFile = Intent(Intent.ACTION_SEND).setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://com.example.provider/a.pdf"))
            .putExtra(Intent.EXTRA_TEXT, "a caption")
        assertFalse(IncomingShareIntents.isTextOnly(withFile, pkg))
        val refusedFile = Intent(Intent.ACTION_SEND).setType("image/jpeg")
            .putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///sdcard/DCIM/b.jpg"))
            .putExtra(Intent.EXTRA_TEXT, "a caption")
        assertFalse(IncomingShareIntents.isTextOnly(refusedFile, pkg), "a file the vault refuses is not text")
        assertFalse(IncomingShareIntents.isTextOnly(Intent(Intent.ACTION_SEND).setType("image/jpeg"), pkg), "nothing at all is not text")
        assertFalse(IncomingShareIntents.isTextOnly(Intent(Intent.ACTION_VIEW).putExtra(Intent.EXTRA_TEXT, "x"), pkg))
    }

    /** P16.5: a document shared in is saved as a file, from share-in, with the name the other app gave it. */
    @Test
    fun aSharedPdfIsSavedAsAFileFromShareIn() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val docsDir = File(context.cacheDir, "share-in-test-docs").apply { deleteRecursively(); mkdirs() }
        val vaultRoot = File(context.filesDir, "share-in-test").apply { deleteRecursively(); mkdirs() }
        VaultCrypto.initialize()
        val vault = AppVaults.create(JavaVaultFileSystem(vaultRoot, OsDirectorySync))
        try {
            val bytes = "%PDF-1.7\nshared in\n".encodeToByteArray()
            File(docsDir, "shared").writeBytes(bytes)
            TestDocumentsProvider.docs["shared"] = TestDocumentsProvider.Doc(File(docsDir, "shared"), "Statement.pdf", "application/pdf", null)
            val uri = DocumentsContract.buildDocumentUri("$pkg.testdocs", "shared")

            val intent = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri)
            val shared = IncomingShareIntents.urisOf(intent, pkg)
            assertEquals(listOf(uri), shared)

            val result = AndroidFileImporter(context).importOne(vault, shared.single(), ItemV2.SOURCE_SHARE_IN)
            assertEquals(ImportItemResult.ADDED, result)
            val item = vault.manifest.items.single()
            assertEquals(ItemV2.MEDIA_FILE, item.mediaType)
            assertEquals(ItemV2.SOURCE_SHARE_IN, item.source)
            assertEquals(4L, item.source)
            assertEquals("Statement.pdf", item.originalName)
        } finally {
            vault.close()
            TestDocumentsProvider.docs.clear()
            docsDir.deleteRecursively()
            vaultRoot.deleteRecursively()
        }
    }
}
