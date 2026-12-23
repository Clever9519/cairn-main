package com.cairnlabs.core.format

import android.os.Build
import android.os.Process
import com.cairnlabs.core.crypto.ItemContainerReader
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `testvectors/sample.vault` opened on an Android device (docs/VAULT_FORMAT.md
 * §12): the proof that libsodium, Argon2id and the whole format work in the
 * Android build — on a 32-bit ABI too, when run on one.
 */
class SampleVaultDeviceTest {

    private val phrase = "always garage good situate never caution oyster weekend unfair female race place"

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun resource(name: String): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream(name)) { "missing test resource $name" }
            .use { it.readBytes() }

    private fun readAll(reader: ItemContainerReader) = reader.use { r -> MemorySink().also { r.readAll(it) }.toByteArray() }

    @Test
    fun reportsTheAbiItRunsOn() {
        val abi = Build.SUPPORTED_ABIS.first()
        println("P4.1 device: API ${Build.VERSION.SDK_INT}, ABI $abi, 64-bit process = ${Process.is64Bit()}")
        assertTrue(VaultCrypto.isReady)
    }

    /** Argon2id through our own byte[] crypto_pwhash, on whatever ABI this is. */
    @Test
    fun argon2idMatchesTheDesktopResult() {
        // Computed on the desktop JVM with the same inputs; a 32-bit size_t bug
        // would make this throw, and a wrong binding would give other bytes.
        val key = VaultCrypto.deriveKeyFromPassword(
            password = "device-check".encodeToByteArray(),
            salt = ByteArray(16) { it.toByte() },
            opsLimit = VaultCrypto.OPSLIMIT_MIN,
            memLimit = VaultCrypto.MEMLIMIT_MIN,
        )
        val hex = key.use { b -> b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') } }
        key.close()
        assertEquals(DESKTOP_ARGON2ID, hex)
    }

    @Test
    fun sampleVaultOpensAndReproducesEveryExpectedByte() {
        val source = MemorySource(resource("sample.vault"))
        assertTrue(BackupReader.verify(source))
        RecoveryPhrase.parse(phrase).use { p ->
            BackupReader.open(source, p, enforceArgon2idFloor = false).use { backup ->
                assertTrue(backup.isComplete)
                val (photoA, photoB, video) = backup.manifest.items
                assertEquals("Été 🌅 2026", backup.manifest.albums.single().name)
                assertContentEquals(resource("expected/photo-a.bin"), readAll(backup.openBlob(photoA)))
                assertContentEquals(resource("expected/photo-a.thumb.bin"), readAll(backup.openThumbnail(photoA)!!))
                assertContentEquals(resource("expected/photo-b.bin"), readAll(backup.openBlob(photoB)))
                assertContentEquals(resource("expected/video.bin"), readAll(backup.openBlob(video)))
                assertContentEquals(resource("expected/video.thumb.bin"), readAll(backup.openThumbnail(video)!!))
            }
        }
    }

    private companion object {
        const val DESKTOP_ARGON2ID = "67e488836ac7be32d727141fb45e886b59892e48142a8aacc0ece1aeaffb82c6"
    }
}
