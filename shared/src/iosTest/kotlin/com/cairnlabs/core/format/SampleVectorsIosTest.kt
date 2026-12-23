package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.HardwareSecurityLevel
import com.cairnlabs.core.crypto.ItemContainerReader
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.v2.ContainerContext
import com.cairnlabs.core.format.v2.ContainerV2Reader
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.KeyRegionOpener
import com.cairnlabs.core.format.v2.OpenedBackupV2
import com.cairnlabs.core.format.v2.OpenedShareFile
import com.cairnlabs.core.format.v2.SlotsV2
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CCHmac
import platform.CoreCrypto.kCCHmacAlgSHA256
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfFile
import platform.posix.getenv
import platform.posix.memcpy
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime

/**
 * The committed vectors (`testvectors/`) opened by the iPhone build (Phase 33 spike 1): the same checks as
 * `SampleVaultDeviceTest` and `SampleV2DeviceTest` make on an Android phone.
 */
@OptIn(ExperimentalForeignApi::class)
class SampleVectorsIosTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun vector(name: String): ByteArray {
        val root = requireNotNull(getenv("VAULT_TESTVECTORS")?.toKString()) { "VAULT_TESTVECTORS is not set" }
        val data = requireNotNull(NSData.dataWithContentsOfFile("$root/$name")) { "missing test vector $name" }
        val bytes = ByteArray(data.length.toInt())
        if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        return bytes
    }

    private fun ItemContainerReader.all() = use { r -> MemorySink().also { r.readAll(it) }.toByteArray() }
    private fun ContainerV2Reader.all() = use { r -> MemorySink().also { r.readAll(it) }.toByteArray() }

    @Test
    fun argon2idMatchesTheDesktopResult() {
        val key = VaultCrypto.deriveKeyFromPassword(
            password = "device-check".encodeToByteArray(),
            salt = ByteArray(16) { it.toByte() },
            opsLimit = VaultCrypto.OPSLIMIT_MIN,
            memLimit = VaultCrypto.MEMLIMIT_MIN,
        )
        val hex = key.use { b -> b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') } }
        key.close()
        assertEquals("67e488836ac7be32d727141fb45e886b59892e48142a8aacc0ece1aeaffb82c6", hex)
    }

    /** Only a number for the log: the Mac's time, not a phone's. */
    @Test
    fun argon2idRunsAtTheFullCost() {
        val took = measureTime {
            VaultCrypto.deriveKeyFromPassword(
                "device-check".encodeToByteArray(), ByteArray(16) { it.toByte() },
                VaultCrypto.OPSLIMIT_DEFAULT, VaultCrypto.MEMLIMIT_DEFAULT,
            ).close()
        }
        println("P33.1 Argon2id 64 MiB, 3 passes: $took")
    }

    @Test
    fun theV1BackupOpens() {
        val source = MemorySource(vector("sample.vault"))
        assertTrue(BackupReader.verify(source))
        RecoveryPhrase.parse("always garage good situate never caution oyster weekend unfair female race place").use { p ->
            BackupReader.open(source, p, enforceArgon2idFloor = false).use { backup ->
                assertTrue(backup.isComplete)
                val (photoA, photoB, video) = backup.manifest.items
                assertEquals("Été 🌅 2026", backup.manifest.albums.single().name)
                assertContentEquals(vector("expected/photo-a.bin"), backup.openBlob(photoA).all())
                assertContentEquals(vector("expected/photo-a.thumb.bin"), backup.openThumbnail(photoA)!!.all())
                assertContentEquals(vector("expected/photo-b.bin"), backup.openBlob(photoB).all())
                assertContentEquals(vector("expected/video.bin"), backup.openBlob(video).all())
                assertContentEquals(vector("expected/video.thumb.bin"), backup.openThumbnail(video)!!.all())
            }
        }
    }

    @Test
    fun theV2BackupOpens() {
        RecoveryPhrase.parse("average artist walnut raw ladder crime quote exact beyond shrimp pen tide").use { p ->
            OpenedBackupV2.open(MemorySource(vector("v2/backup/sample.vault")), p).use { b ->
                assertEquals(0, b.area)
                assertContentEquals(vector("v2/expected/photo-a.bin"), b.openItem(0).all())
                assertContentEquals(vector("v2/expected/video.bin"), b.openItem(2).all())
                assertContentEquals(vector("v2/expected/lease.pdf"), b.openItem(5).all())
            }
        }
    }

    @Test
    fun theShareFileOpens() {
        RecoveryPhrase.parse("enter vacuum coral sort tired rare machine upset proof one style wolf").use { p ->
            OpenedShareFile.open(MemorySource(vector("v2/share/sample.vshare")), p).use { s ->
                assertContentEquals(vector("v2/expected/photo-a.bin"), s.openItem(0).all())
            }
        }
    }

    private fun hmacSha256(key: ByteArray, input: ByteArray): ByteArray = ByteArray(32).also { out ->
        key.usePinned { k ->
            input.usePinned { i ->
                out.usePinned { o -> CCHmac(kCCHmacAlgSHA256, k.addressOf(0), key.size.convert(), i.addressOf(0), input.size.convert(), o.addressOf(0)) }
            }
        }
    }

    /** The owner's PIN through the whole unlock chain, then a capture sealed to the owner's inbox key. */
    @Test
    fun theOwnerOpensACaptureMadeWhileLocked() {
        val header = HeaderV2.decode(vector("v2/vault/vault.hdr"))
        val software = object : HardwareSecret {
            override val securityLevel = HardwareSecurityLevel.SOFTWARE
            override fun compute(input: ByteArray) = SecretBytes.adopt(hmacSha256(ByteArray(32) { (0xA0 + it).toByte() }, input))
        }
        val h = header.unlockParameters
        val unlockKey = UnlockPath.deriveUnlockKey("2580".encodeToByteArray(), header.vaultId, header.unlockSalt, h.opsLimit, h.memLimit, software)
        val trial = SlotsV2.tryAll(unlockKey, header.slotTable, header.vaultId, header.unlockSalt, h.opsLimit, h.memLimit, SlotsV2.Path.UNLOCK)
        unlockKey.close()
        trial.use { t ->
            val seed = VaultCrypto.deriveSubKey(t.opened.single().payload.vmk, VaultCrypto.SubKey.INBOX_SEED)
            val pair = VaultCrypto.boxSeedKeypair(seed)
            seed.close()
            pair.use {
                assertContentEquals(vector("v2/vault/inbox.pub"), pair.publicKey)
                val blobs = listOf("07a41d6dc17ce1dc20d18ac50dffe1ba", "6dfe25c38131d3b94ca1de2a7e1bd777", "ed6f1700e6d386a3ad5cc91d8240bf7e")
                val opened = blobs.mapNotNull { id ->
                    try {
                        ContainerV2Reader.open(
                            MemorySource(vector("v2/vault/inbox/$id.blob")), ItemKind.BLOB,
                            ContainerContext.Vault(header.vaultId, 0), null, KeyRegionOpener.Inbox(pair),
                        ).all()
                    } catch (e: VaultTamperedException) {
                        null // sealed to the decoy's key
                    }
                }
                assertContentEquals(vector("v2/expected/inbox-own.bin"), opened.single())
            }
        }
    }
}
