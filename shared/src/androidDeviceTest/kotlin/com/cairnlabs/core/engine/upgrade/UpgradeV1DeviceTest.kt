package com.cairnlabs.core.engine.upgrade

import androidx.test.platform.app.InstrumentationRegistry
import com.cairnlabs.core.crypto.AndroidKeystoreHardwareSecret
import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.NewItem
import com.cairnlabs.core.engine.VaultFolder
import com.cairnlabs.core.engine.VaultStore
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * P14.7: a v1 vault upgraded on a phone, with nothing faked: real storage (of
 * the test package, never the app's) and the real Keystore key under a test
 * alias. The same pattern opens it before and after.
 */
class UpgradeV1DeviceTest {

    private val alias = "vault.test.upgradev1"
    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "upgrade-v1-test")

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        AndroidKeystoreHardwareSecret.delete(alias)
        root.deleteRecursively(); root.mkdirs()
    }

    @AfterTest
    fun tearDown() {
        AndroidKeystoreHardwareSecret.delete(alias)
        root.deleteRecursively()
    }

    private fun content(size: Int, seed: Int) = ByteArray(size) { ((it * 31 + seed) % 251).toByte() }

    private fun source(bytes: ByteArray): ByteSource {
        var at = 0
        return ByteSource { into ->
            if (at >= bytes.size) return@ByteSource -1
            val n = minOf(into.size, bytes.size - at)
            bytes.copyInto(into, 0, at, at + n)
            at += n
            n
        }
    }

    @Test
    fun aV1VaultUpgradesWithTheRealKeystoreAndStorage() {
        val fs = JavaVaultFileSystem(root, OsDirectorySync)
        val hardware = AndroidKeystoreHardwareSecret.getOrCreate(alias)
        val pattern = byteArrayOf(0, 1, 2, 5, 8, 7)
        val phrase = { RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 7 + 1).toByte() }) }
        val video = content(3_000_000, 1)
        val photo = content(200_000, 2)
        phrase().use { p ->
            VaultStore(fs).create(pattern, p, hardware, Argon2idParameters.FLOOR, Argon2idParameters.FLOOR).use { v ->
                v.addItem(NewItem(ManifestItem.MEDIA_PHOTO, "image/jpeg", 1, 1), source(photo), content(4_000, 3))
                v.addItem(NewItem(ManifestItem.MEDIA_VIDEO, "video/mp4", 1, 2, durationMs = 5_000), source(video), null)
            }
        }
        assertEquals(VaultFolder.V1, VaultFolder.detect(fs))

        val started = System.nanoTime()
        val v1 = VaultStore(fs).openWithPattern(pattern, hardware)
        phrase().use { p -> UpgradeV1(fs).run(v1, pattern, p, hardware) }.use { v ->
            assertEquals(2, v.manifest.items.size)
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(VaultFolder.V2, VaultFolder.detect(fs))

        VaultStoreV2(fs).unlock(pattern, hardware).use { v ->
            val (a, b) = v.manifest.items
            val out = java.io.ByteArrayOutputStream()
            v.readItem(a.id) { bytes, off, len -> out.write(bytes, off, len) }
            assertContentEquals(photo, out.toByteArray())
            out.reset()
            v.readItem(b.id) { bytes, off, len -> out.write(bytes, off, len) }
            assertContentEquals(video, out.toByteArray())
            assertContentEquals(content(4_000, 3), v.readThumbnail(a.id))
        }
        phrase().use { p -> VaultStoreV2(fs).unlockWithPhrase(p).close() }
        println("P14.7 device: v1 vault upgraded in $ms ms (3.2 MB), security level ${hardware.securityLevel}")
    }
}
