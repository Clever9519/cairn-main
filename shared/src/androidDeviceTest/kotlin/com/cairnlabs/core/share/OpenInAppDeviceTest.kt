package com.cairnlabs.core.share

import android.content.ComponentName
import android.content.Intent
import android.content.IntentSender
import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.session.GraceKind
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * P16.5 on a phone: a file opened in another app goes out as `ACTION_VIEW`
 * with a read-only grant to its copy in `share/`, under the open-in-app
 * grace, always through the chooser, and the copy stays through an
 * immediate activity result once the chooser reports an app chosen, and is
 * gone once the vault is back after leaving. A result with no app chosen ends
 * it at once (P16.5 final review).
 */
class OpenInAppDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = JavaVaultFileSystem(context.filesDir, OsDirectorySync)
    private val vaultDir = File(context.cacheDir, "open-in-app-test")
    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vaultDir.deleteRecursively()
        vaultDir.mkdirs()
        vault = AppVaults.create(JavaVaultFileSystem(vaultDir, OsDirectorySync))
    }

    @AfterTest
    fun tearDown() {
        vault.close()
        vaultDir.deleteRecursively()
        files.deleteRecursively("${VaultPaths.SHARE}/open-in-app-test")
    }

    private var started: Intent? = null
    private val graces = ArrayList<GraceKind>()
    private var ended = 0
    private var timer: (() -> Unit)? = null

    private fun launcher() = AndroidShareLauncher(
        context,
        start = { { intent -> started = intent } },
        beginGrace = { kind ->
            graces += kind
            ({ ended++ })
        },
        schedule = { _, task -> timer = task; ({ timer = null }) },
    )

    private fun lease(): Pair<ItemV2, ByteArray> {
        val bytes = "%PDF-1.7\n".encodeToByteArray() + AppVaults.content(200_000)
        val item = vault.addItem(
            NewItemV2(ItemV2.MEDIA_FILE, "application/pdf", createdAt = 1, addedAt = 1, originalName = "Lease.pdf"),
            AppVaults.source(bytes),
            null,
        )
        return item to bytes
    }

    /**
     * The chooser's `IntentSender`, as the chooser holds it: under
     * `EXTRA_CHOOSER_RESULT_INTENT_SENDER` from Android 15, which
     * `createChooser` puts it under there, else `EXTRA_CHOSEN_COMPONENT_INTENT_SENDER`.
     */
    private fun chosenSender(chooser: Intent): IntentSender {
        val key = if (android.os.Build.VERSION.SDK_INT >= 35) Intent.EXTRA_CHOOSER_RESULT_INTENT_SENDER else Intent.EXTRA_CHOSEN_COMPONENT_INTENT_SENDER
        @Suppress("DEPRECATION")
        return assertNotNull(chooser.getParcelableExtra<IntentSender>(key), "the chooser reports the app chosen: ${chooser.extras?.keySet()}")
    }

    /** Sends [report] the way the chooser does, and waits until the vault's receiver has heard it. */
    private fun send(sender: IntentSender, report: Intent) {
        val heard = CountDownLatch(1)
        sender.sendIntent(context, 0, report, { _, _, _, _, _ -> heard.countDown() }, null)
        assertTrue(heard.await(10, TimeUnit.SECONDS), "the report was delivered")
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    private fun chosenReport() = Intent().putExtra(Intent.EXTRA_CHOSEN_COMPONENT, ComponentName("com.example.viewer", "com.example.viewer.Open"))

    @Test
    fun theViewIntentCarriesAReadOnlyGrantAndTheTempFileIsDeletedOnReturn() {
        val (item, bytes) = lease()
        val launcher = launcher()
        val model = OpenInAppModel(vault, files, launcher, worker = { it() }, main = { it() }, holdIdle = { {} }, newFolderName = { "open-in-app-test" })

        model.open(item)

        val launched = assertNotNull(started, "something was started")
        // Always the system chooser, with the view inside it.
        assertEquals(Intent.ACTION_CHOOSER, launched.action)
        @Suppress("DEPRECATION")
        val view = assertNotNull(launched.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals("application/pdf", view.type)
        val uri = assertNotNull(view.data)
        assertTrue(uri.toString().startsWith(AndroidShareLauncher.folderUri(context).toString() + "/"), "$uri")
        assertTrue(uri.toString().endsWith("/Lease.pdf"), "$uri")
        assertTrue(view.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0, "read granted")
        assertEquals(0, view.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION, "never write")
        assertEquals(0, view.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION, "never kept")
        assertEquals(uri, view.clipData!!.getItemAt(0).uri)
        assertTrue(launched.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0, "the chooser passes the read grant on")
        assertEquals(0, launched.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals(uri, launched.clipData!!.getItemAt(0).uri)
        assertNotNull(timer, "the 60 s limit is set")
        assertEquals(listOf(GraceKind.OPEN_IN_APP), graces)
        assertTrue(model.viewing)

        // The copy is on disk, byte for byte, and readable through the provider as the other app would read it.
        val copy = File(context.filesDir, "${VaultPaths.SHARE}/open-in-app-test/Lease.pdf")
        assertTrue(copy.exists())
        val read = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        assertContentEquals(bytes, read)

        // The chooser reports the app chosen, through its IntentSender, to the vault's own receiver.
        send(chosenSender(launched), chosenReport())

        // An activity result at once (a viewer in a task of its own) is not the return.
        launcher.onResult()
        assertTrue(copy.exists(), "still there for that app")
        assertTrue(model.viewing)
        assertEquals(0, ended)

        // The vault left the screen for that app, and is back.
        launcher.onAppStopped()
        launcher.onAppStarted()
        assertFalse(model.viewing)
        assertEquals(null, timer, "the limit is cancelled")
        assertEquals(1, ended, "the grace ends")
        assertFalse(copy.exists(), "the temp file is deleted on return")
        assertFalse(File(context.filesDir, "${VaultPaths.SHARE}/open-in-app-test").exists(), "and its folder")
    }

    @Test
    fun aCancelledChooserEndsTheViewAtItsResult() {
        val (item, _) = lease()
        val launcher = launcher()
        val model = OpenInAppModel(vault, files, launcher, worker = { it() }, main = { it() }, holdIdle = { {} }, newFolderName = { "open-in-app-test" })
        model.open(item)
        val launched = assertNotNull(started)
        val sender = chosenSender(launched)
        val copy = File(context.filesDir, "${VaultPaths.SHARE}/open-in-app-test/Lease.pdf")
        assertTrue(copy.exists())

        // A report that does not carry this view's number (another app, or an old chooser) is ignored.
        val forged = CountDownLatch(1)
        context.sendOrderedBroadcast(
            Intent(AndroidShareLauncher.chosenAction(context)).setPackage(context.packageName)
                .putExtra(Intent.EXTRA_CHOSEN_COMPONENT, ComponentName("com.example.viewer", "com.example.viewer.Open")),
            null,
            object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context?, i: Intent?) = forged.countDown()
            },
            null, 0, null, null,
        )
        assertTrue(forged.await(10, TimeUnit.SECONDS))
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()

        // The chooser was dismissed: its result comes back with no app chosen.
        launcher.onResult()
        assertFalse(model.viewing, "ended at once")
        assertEquals(1, ended, "the grace is released now, not after 60 s")
        assertEquals(null, timer)
        assertFalse(copy.exists(), "the temp file is deleted")

        // The receiver is gone: a late report through the real sender changes nothing.
        runCatching { sender.sendIntent(context, 0, chosenReport(), null, null) }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertEquals(1, ended)
    }
}
