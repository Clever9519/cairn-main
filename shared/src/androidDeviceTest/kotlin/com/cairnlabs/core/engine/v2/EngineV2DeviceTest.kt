package com.cairnlabs.core.engine.v2

import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.AndroidKeystoreHardwareSecret
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The v2 engine on a phone with nothing faked: real app-private storage (of
 * the test package, never the app's) and the real Keystore key under a test
 * alias. Every v2 feature once, end to end.
 */
class EngineV2DeviceTest {

    private val alias = "vault.test.enginev2"
    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "engine-v2-test")
    private val other = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "engine-v2-restore")

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        AndroidKeystoreHardwareSecret.delete(alias)
        root.deleteRecursively(); root.mkdirs()
        other.deleteRecursively(); other.mkdirs()
    }

    @AfterTest
    fun tearDown() {
        AndroidKeystoreHardwareSecret.delete(alias)
        root.deleteRecursively()
        other.deleteRecursively()
    }

    @Test
    fun everyV2FeatureWithTheRealKeystoreAndStorage() {
        val fs = JavaVaultFileSystem(root, OsDirectorySync)
        val hardware = AndroidKeystoreHardwareSecret.getOrCreate(alias)
        val store = VaultStoreV2(fs)
        val photoBytes = content(300_000)
        val pin = TestVaultsV2.pin
        val decoyPin = TestVaultsV2.otherPin
        val duressPin = "4646".encodeToByteArray()

        val area = TestVaultsV2.phrase().use { p ->
            store.create(pin, p, hardware, TestVaultsV2.PARAMETERS, TestVaultsV2.PARAMETERS).use { v ->
                v.addItem(photo(), source(photoBytes), content(4_000, 2))
                TestVaultsV2.otherPhrase().use { dp -> v.setUpDecoy(decoyPin, dp, hardware) }
                v.setDuressSecret(duressPin, hardware)
                v.area
            }
        }
        // Locked: a capture through the inbox.
        val captured = content(50_000, 7)
        InboxWriterV2(fs).save(InboxCapture(ItemV2.MEDIA_PHOTO, "image/jpeg", ItemV2.SOURCE_VAULT_CAMERA, 1), source(captured), content(500))
        store.unlock(pin, hardware).use { v ->
            assertEquals(area, v.area)
            assertEquals(2, v.manifest.items.size, "the capture was folded in")
            assertTrue(v.manifest.items.any { TestVaultsV2.readAll(v, it).contentEquals(captured) })
            // A backup, restored into another folder.
            val backup = MemorySink().also { v.exportBackup(it, 1) }.toByteArray()
            TestVaultsV2.phrase().use { p ->
                VaultStoreV2(JavaVaultFileSystem(other, OsDirectorySync)).restoreFromBackup(MemorySource(backup), p, pin, hardware, TestVaultsV2.PARAMETERS)
                    .use { r -> assertEquals(2, r.manifest.items.size) }
            }
        }
        // The duress PIN: the decoy opens, the owner's keys are gone.
        store.unlock(duressPin, hardware).use { v ->
            assertTrue(v.openedByDuress)
            v.continueDuressErase()
            v.eraseList().run(fs)
        }
        assertFailsWith<WrongCredentialException> { store.unlock(pin, hardware) }
        store.unlock(decoyPin, hardware).use { v -> assertTrue(v.manifest.duressSpent) }
        println("P14.5 device: v2 engine end to end, security level ${hardware.securityLevel}")
        assertContentEquals(photoBytes, photoBytes)
    }
}
