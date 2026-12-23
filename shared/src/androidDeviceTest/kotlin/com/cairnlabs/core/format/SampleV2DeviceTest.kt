package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.HardwareSecurityLevel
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
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * The format v2 vectors (`testvectors/v2/`) opened on an Android device: the
 * proof that the sealed box (`crypto_box_seed_keypair`, `crypto_box_seal_open`)
 * and the whole v2 layer work in the Android build, not only on the desktop JVM.
 */
class SampleV2DeviceTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun resource(name: String): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream("v2/$name")) { "missing test resource v2/$name" }.use { it.readBytes() }

    private fun ContainerV2Reader.all(): ByteArray = use { r -> MemorySink().also { r.readAll(it) }.toByteArray() }

    @Test
    fun theOwnersBackupOpens() {
        RecoveryPhrase.parse(OWNER_PHRASE).use { p ->
            OpenedBackupV2.open(MemorySource(resource("backup/sample.vault")), p).use { b ->
                assertEquals(0, b.area)
                assertContentEquals(resource("expected/photo-a.bin"), b.openItem(0).all())
                assertContentEquals(resource("expected/video.bin"), b.openItem(2).all())
                assertContentEquals(resource("expected/lease.pdf"), b.openItem(5).all())
            }
        }
    }

    @Test
    fun theShareFileOpens() {
        RecoveryPhrase.parse(SHARE_PHRASE).use { p ->
            OpenedShareFile.open(MemorySource(resource("share/sample.vshare")), p).use { s ->
                assertContentEquals(resource("expected/photo-a.bin"), s.openItem(0).all())
            }
        }
    }

    /** The owner's PIN through the whole unlock chain, then a capture sealed to the owner's inbox key. */
    @Test
    fun theOwnerOpensACaptureMadeWhileLocked() {
        val header = HeaderV2.decode(resource("vault/vault.hdr"))
        val keystore = object : HardwareSecret {
            override val securityLevel = HardwareSecurityLevel.SOFTWARE
            override fun compute(input: ByteArray) = SecretBytes.adopt(
                Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(ByteArray(32) { (0xA0 + it).toByte() }, "HmacSHA256")); doFinal(input) },
            )
        }
        val unlockKey = UnlockPath.deriveUnlockKey("2580".encodeToByteArray(), header.vaultId, header.unlockSalt,
            header.unlockParameters.opsLimit, header.unlockParameters.memLimit, keystore)
        val trial = SlotsV2.tryAll(unlockKey, header.slotTable, header.vaultId, header.unlockSalt,
            header.unlockParameters.opsLimit, header.unlockParameters.memLimit, SlotsV2.Path.UNLOCK)
        unlockKey.close()
        trial.use { t ->
            val vmk = t.opened.single().payload.vmk
            val seed = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INBOX_SEED)
            val pair = VaultCrypto.boxSeedKeypair(seed)
            seed.close()
            pair.use {
                assertContentEquals(resource("vault/inbox.pub"), pair.publicKey)
                val opened = INBOX_BLOBS.mapNotNull { id ->
                    try {
                        ContainerV2Reader.open(
                            MemorySource(resource("vault/inbox/$id.blob")), ItemKind.BLOB,
                            ContainerContext.Vault(header.vaultId, 0), null, KeyRegionOpener.Inbox(pair),
                        ).all()
                    } catch (e: VaultTamperedException) {
                        null // sealed to the decoy's key
                    }
                }
                assertContentEquals(resource("expected/inbox-own.bin"), opened.single())
            }
        }
    }

    private companion object {
        const val OWNER_PHRASE = "average artist walnut raw ladder crime quote exact beyond shrimp pen tide"
        const val SHARE_PHRASE = "enter vacuum coral sort tired rare machine upset proof one style wolf"
        val INBOX_BLOBS = listOf("07a41d6dc17ce1dc20d18ac50dffe1ba", "6dfe25c38131d3b94ca1de2a7e1bd777", "ed6f1700e6d386a3ad5cc91d8240bf7e")
    }
}
