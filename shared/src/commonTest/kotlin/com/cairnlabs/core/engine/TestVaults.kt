package com.cairnlabs.core.engine

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.HardwareSecurityLevel
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.closing
import com.cairnlabs.core.format.ManifestItem
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.VaultFileSystem

/** Keyed BLAKE2b under a fixed key: deterministic and input-dependent, like the Keystore HMAC. */
internal class FakeHardwareSecret(private val key: ByteArray = ByteArray(32) { 7 }) : HardwareSecret {
    override val securityLevel = HardwareSecurityLevel.SOFTWARE
    override fun compute(input: ByteArray): SecretBytes =
        SecretBytes.of(key).closing { VaultCrypto.keyedHash(input, it) }
}

internal object TestVaults {
    /** The cheapest parameters the format allows, so tests stay fast. */
    val PARAMETERS = Argon2idParameters.FLOOR

    val pattern = byteArrayOf(0, 1, 2, 5, 8, 7)
    val wrongPattern = byteArrayOf(0, 1, 2, 5, 8, 6)
    val hardware = FakeHardwareSecret()

    fun phrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 7 + 1).toByte() })
    fun wrongPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 7 + 2).toByte() })

    fun create(fs: VaultFileSystem): UnlockedVault =
        phrase().use { VaultStore(fs).create(pattern, it, hardware, PARAMETERS, PARAMETERS) }

    fun open(fs: VaultFileSystem): UnlockedVault = VaultStore(fs).openWithPattern(pattern, hardware)

    fun photo(addedAt: Long = 1_700_000_000_000) =
        NewItem(ManifestItem.MEDIA_PHOTO, "image/jpeg", createdAt = 1_600_000_000_000, addedAt = addedAt, width = 4000, height = 3000)

    /** [size] bytes of a recognisable pattern, streamed in uneven reads. */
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

    fun readAll(vault: UnlockedVault, item: ManifestItem): ByteArray =
        vault.openItem(item.id).use { opened ->
            val out = ArrayList<Byte>()
            opened.reader.readAll { b, off, len -> for (i in off until off + len) out += b[i] }
            out.toByteArray()
        }
}
