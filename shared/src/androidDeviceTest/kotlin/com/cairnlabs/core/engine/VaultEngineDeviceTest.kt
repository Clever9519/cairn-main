package com.cairnlabs.core.engine

import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.AndroidKeystoreHardwareSecret
import com.cairnlabs.core.crypto.HardwareSecretUnavailableException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.TestVaults.content
import com.cairnlabs.core.engine.TestVaults.photo
import com.cairnlabs.core.engine.TestVaults.source
import android.os.ParcelFileDescriptor
import com.cairnlabs.core.io.ChannelSource
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.io.StreamSink
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The vault engine on a phone with nothing faked: real app-private storage
 * and the real Keystore key (StrongBox, TEE or software, whatever the phone
 * has). Uses its own alias and folder, so a real vault is never touched.
 */
class VaultEngineDeviceTest {

    private val alias = "vault.test.engine"
    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "engine-test")

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        AndroidKeystoreHardwareSecret.delete(alias)
        root.deleteRecursively()
        root.mkdirs()
    }

    @AfterTest
    fun tearDown() {
        AndroidKeystoreHardwareSecret.delete(alias)
        root.deleteRecursively()
    }

    @Test
    fun createAddReopenDeleteWithTheRealKeystore() {
        val fs = JavaVaultFileSystem(root, OsDirectorySync)
        val store = VaultStore(fs)
        val hardware = AndroidKeystoreHardwareSecret.getOrCreate(alias)
        println("P4.2 device: engine test, hardware secret security level = ${hardware.securityLevel}")
        val bytes = content(300_000)
        val thumb = content(4_000, seed = 2)

        val item = TestVaults.phrase().use { phrase ->
            store.create(TestVaults.pattern, phrase, hardware, TestVaults.PARAMETERS, TestVaults.PARAMETERS).use { vault ->
                vault.addItem(photo(), source(bytes), thumb)
            }
        }
        assertEquals(VaultPaths.FIXED_MTIME, File(root, "vault/files/${item.id.toHex()}.blob").lastModified())

        store.openWithPattern(TestVaults.pattern, AndroidKeystoreHardwareSecret.existing(alias)).use { vault ->
            assertContentEquals(bytes, TestVaults.readAll(vault, item))
            assertContentEquals(thumb, vault.readThumbnail(item.id))
        }
        assertFailsWith<WrongCredentialException> {
            store.openWithPattern(TestVaults.wrongPattern, AndroidKeystoreHardwareSecret.existing(alias))
        }

        // The device key gone (a factory reset, a cleared Keystore): the
        // pattern can no longer open the vault and it is not a wrong guess;
        // the recovery phrase still opens it (spec §3.3).
        AndroidKeystoreHardwareSecret.delete(alias)
        assertFailsWith<HardwareSecretUnavailableException> { AndroidKeystoreHardwareSecret.existing(alias) }
        TestVaults.phrase().use { phrase ->
            store.openWithRecoveryPhrase(phrase).use { vault ->
                vault.deleteItem(item.id)
                assertTrue(vault.manifest.items.isEmpty())
            }
        }
        assertTrue(fs.list("vault/files").isEmpty())
        assertTrue(fs.list("vault/tmp").isEmpty())
    }

    /**
     * Export to a file and restore from it through file descriptors, the way
     * a file the user picks reaches the app (`openFileDescriptor`), into a
     * second folder, with the real Keystore key for the restored vault.
     */
    @Test
    fun exportVerifyRestoreThroughFileDescriptors() {
        val bytes = content(300_000)
        val thumb = content(4_000, seed = 3)
        val hardware = AndroidKeystoreHardwareSecret.getOrCreate(alias)
        val backupFile = File(root, "picked.vault")

        val item = TestVaults.phrase().use { phrase ->
            VaultStore(JavaVaultFileSystem(File(root, "a").apply { mkdirs() }, OsDirectorySync))
                .create(TestVaults.pattern, phrase, hardware, TestVaults.PARAMETERS, TestVaults.PARAMETERS).use { vault ->
                    val item = vault.addItem(photo(), source(bytes), thumb)
                    ParcelFileDescriptor.open(
                        backupFile,
                        ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
                    ).use { pfd ->
                        StreamSink(ParcelFileDescriptor.AutoCloseOutputStream(pfd)).use { sink ->
                            vault.exportBackup(sink, createdAt = 0)
                            sink.sync()
                        }
                    }
                    item
                }
        }

        // AutoCloseInputStream keeps the ParcelFileDescriptor alive for as long
        // as the channel is open. A bare FileInputStream(pfd.fileDescriptor) let
        // the collector close the descriptor mid-restore on the OnePlus.
        fun backupSource() = ChannelSource(
            ParcelFileDescriptor.AutoCloseInputStream(
                ParcelFileDescriptor.open(backupFile, ParcelFileDescriptor.MODE_READ_ONLY),
            ).channel,
        )
        backupSource().use { assertTrue(verifyBackup(it)) }

        val restoredFs = JavaVaultFileSystem(File(root, "b").apply { mkdirs() }, OsDirectorySync)
        val newPattern = byteArrayOf(8, 4, 0, 1)
        backupSource().use { source ->
            TestVaults.phrase().use { phrase ->
                VaultStore(restoredFs).restoreFromBackup(source, phrase, newPattern, hardware, TestVaults.PARAMETERS).vault.close()
            }
        }
        VaultStore(restoredFs).openWithPattern(newPattern, AndroidKeystoreHardwareSecret.existing(alias)).use { vault ->
            assertEquals(listOf(item), vault.manifest.items)
            assertContentEquals(bytes, TestVaults.readAll(vault, item))
            assertContentEquals(thumb, vault.readThumbnail(item.id))
        }
        assertNotEquals(
            File(root, "a/vault/vault.hdr").readBytes().copyOfRange(20, 36).toList(),
            File(root, "b/vault/vault.hdr").readBytes().copyOfRange(20, 36).toList(),
            "a fresh vault_id",
        )
    }
}
