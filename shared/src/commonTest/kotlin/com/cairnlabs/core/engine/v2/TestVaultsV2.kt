package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.FakeHardwareSecret
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.AnchorV2

internal object TestVaultsV2 {
    val PARAMETERS = Argon2idParameters.FLOOR
    val pin = "2580".encodeToByteArray()
    val otherPin = "1379".encodeToByteArray()
    val wrongPin = "0000".encodeToByteArray()
    val hardware = FakeHardwareSecret()

    fun phrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 7 + 1).toByte() })
    fun otherPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() })

    fun create(fs: VaultFileSystem, random: ((Int) -> ByteArray)? = null): UnlockedVaultV2 =
        phrase().use { p ->
            (if (random != null) VaultStoreV2(fs, random) else VaultStoreV2(fs)).create(pin, p, hardware, PARAMETERS, PARAMETERS)
        }

    fun open(fs: VaultFileSystem, secret: ByteArray = pin): UnlockedVaultV2 = VaultStoreV2(fs).unlock(secret, hardware)

    /** The `keys` a build before 2026-12-25 wrote for [vault]'s set: version 2, so its phones keep a `head` there (§26.2). */
    fun oldKeys(vault: UnlockedVaultV2, setId: com.cairnlabs.core.format.ObjectId, at: Long): ByteArray =
        com.cairnlabs.core.format.v2.SetKeysV2.write(vault.manifest, vault.keys.backupInfoKey, vault.vaultId, setId.toByteArray(), at)

    /** [vault] as a build before P35.27 took it, which did not count its areas: a decoy opened by its own PIN could start a backup. */
    fun asOlderBuild(vault: UnlockedVaultV2): UnlockedVaultV2 = vault.also { it.areasHeld = AREAS_UNSURE }

    fun photo(addedAt: Long = 1_700_000_000_000) =
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1_600_000_000_000, addedAt = addedAt, width = 4000, height = 3000)

    fun note() = NewItemV2(ItemV2.MEDIA_NOTE, "application/x-vault-note", 1, 1, title = "t", preview = "p", noteKind = 1)

    fun content(size: Int, seed: Int = 1): ByteArray = ByteArray(size) { ((it * 31 + seed) % 251).toByte() }

    fun source(bytes: ByteArray): ByteSource {
        var position = 0
        return ByteSource { into ->
            if (position >= bytes.size) return@ByteSource -1
            val n = minOf(into.size, bytes.size - position, 10_000 + position % 777)
            bytes.copyInto(into, 0, position, position + n)
            position += n
            n
        }
    }

    fun readAll(vault: UnlockedVaultV2, item: ItemV2): ByteArray {
        val out = mutableListOf<ByteArray>()
        vault.readItem(item.id, ByteSink { b, off, len -> out += b.copyOfRange(off, off + len) })
        return out.fold(ByteArray(0)) { a, b -> a + b }
    }

    /** A fake Keystore for the fingerprint slot: "seals" by appending 16 zero bytes, so the plaintext is in the slot. */
    fun fakeSeal(plain: ByteArray, @Suppress("UNUSED_PARAMETER") ad: ByteArray): Pair<ByteArray, ByteArray> =
        ByteArray(12) { 9 } to plain + ByteArray(16)

    /**
     * What the fake Keystore "decrypts" from slot 2. Like the real one it refuses what it did not seal, here by the 16
     * zero bytes: a random slot's byte 32 is a real area's number 3 times in 256, and then read as a damaged vault.
     */
    fun fakeOpen(fs: VaultFileSystem): SecretBytes {
        val sealed = VaultStoreV2(fs).readFingerprintSlot().ciphertextAndTag
        if (sealed.drop(48).any { it != 0.toByte() }) throw FingerprintRefusedException()
        return SecretBytes.adopt(sealed.copyOf(48))
    }

    /** Every other area's index record and anchor record, byte for byte: they must never change. */
    fun othersSnapshot(fs: VaultFileSystem, area: Int): List<List<Byte>> {
        val index = IndexFileV2.parse(fs.readBytes("vault/index"))
        val state = fs.readBytes("vault/vault.state")
        return (0..2).filter { it != area }.flatMap { a ->
            listOf(
                index.record(a).copyOf(524_288).toList(),
                state.copyOfRange(8 + a * AnchorV2.RECORD_BYTES, 8 + (a + 1) * AnchorV2.RECORD_BYTES).toList(),
            )
        }
    }
}
