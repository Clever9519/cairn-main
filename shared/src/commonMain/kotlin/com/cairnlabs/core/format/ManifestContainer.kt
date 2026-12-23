package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException

/**
 * The sealed manifest file, docs/VAULT_FORMAT.md §6.1.
 *
 * ```
 * 0   3   magic "VLM"
 * 3   1   manifest_version = 1
 * 4   1   min_reader_version = 1
 * 5   3   reserved
 * 8   8   generation (u64)
 * 16  24  nonce, random on every write
 * 40  …   sealed(serialized manifest) + 16-byte tag
 * ```
 *
 * Sealed under `index_key` with associated data
 * `"vault/manifest/v1" || vault_id || u8(manifest_version) || u64(generation)`.
 * The generation inside the manifest must equal the one in the header.
 */
object ManifestContainer {

    const val HEADER_BYTES = 40
    val MAGIC: ByteArray = byteArrayOf(0x56, 0x4C, 0x4D) // "VLM"
    const val MANIFEST_VERSION = 1
    const val MIN_READER_VERSION = 1
    const val READER_VERSION = 1

    private const val OFFSET_MANIFEST_VERSION = 3
    private const val OFFSET_MIN_READER_VERSION = 4
    private const val OFFSET_GENERATION = 8
    private const val OFFSET_NONCE = 16

    /**
     * Serializes and seals [manifest]. Consumes one 24-byte nonce from [random].
     * The serialized plaintext is wiped once sealed.
     */
    fun seal(
        manifest: Manifest,
        indexKey: SecretBytes,
        vaultId: ByteArray,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): ByteArray {
        val plaintext = ManifestCodec.encode(manifest)
        try {
            val nonce = random(VaultCrypto.NONCE_BYTES)
            val sealed = VaultCrypto.seal(
                key = indexKey,
                nonce = nonce,
                plaintext = plaintext,
                associatedData = VaultCrypto.manifestAssociatedData(vaultId, MANIFEST_VERSION, manifest.generation),
            )
            val out = ByteArray(HEADER_BYTES + sealed.size)
            MAGIC.copyInto(out, 0)
            out[OFFSET_MANIFEST_VERSION] = MANIFEST_VERSION.toByte()
            out[OFFSET_MIN_READER_VERSION] = MIN_READER_VERSION.toByte()
            VaultCrypto.u64(manifest.generation).copyInto(out, OFFSET_GENERATION)
            nonce.copyInto(out, OFFSET_NONCE)
            sealed.copyInto(out, HEADER_BYTES)
            return out
        } finally {
            VaultCrypto.wipe(plaintext)
        }
    }

    /**
     * Opens and decodes a manifest file.
     *
     * @throws DamagedManifestException for a structural problem or a generation mismatch.
     * @throws VaultTamperedException if it does not authenticate.
     * @throws UnsupportedFormatVersionException if a newer app wrote it.
     * @throws MalformedManifestException if it authenticates but does not decode.
     */
    fun open(bytes: ByteArray, indexKey: SecretBytes, vaultId: ByteArray): Manifest {
        if (bytes.size < HEADER_BYTES + VaultCrypto.TAG_BYTES) {
            throw DamagedManifestException(DamagedManifestException.Reason.TRUNCATED)
        }
        if (!bytes.copyOf(3).contentEquals(MAGIC)) {
            throw DamagedManifestException(DamagedManifestException.Reason.BAD_MAGIC)
        }
        val minReader = bytes[OFFSET_MIN_READER_VERSION].toInt() and 0xFF
        if (minReader > READER_VERSION) throw UnsupportedFormatVersionException(minReader, READER_VERSION)

        val generation = VaultCrypto.readU64(bytes, OFFSET_GENERATION)
        if (generation < 1) throw DamagedManifestException(DamagedManifestException.Reason.BAD_GENERATION)

        val plaintext = VaultCrypto.open(
            key = indexKey,
            nonce = bytes.copyOfRange(OFFSET_NONCE, OFFSET_NONCE + VaultCrypto.NONCE_BYTES),
            ciphertextAndTag = bytes.copyOfRange(HEADER_BYTES, bytes.size),
            // The manifest_version byte as found, so editing it fails authentication.
            associatedData = VaultCrypto.manifestAssociatedData(
                vaultId,
                bytes[OFFSET_MANIFEST_VERSION].toInt() and 0xFF,
                generation,
            ),
        )
        try {
            val manifest = ManifestCodec.decode(plaintext)
            if (manifest.generation != generation) {
                throw DamagedManifestException(DamagedManifestException.Reason.BAD_GENERATION)
            }
            return manifest
        } finally {
            VaultCrypto.wipe(plaintext)
        }
    }
}

/** The manifest file is structurally wrong. Treated like any failed open (§0). */
class DamagedManifestException internal constructor(val reason: Reason) :
    VaultTamperedException("The vault index is damaged or was altered (${reason.name.lowercase()}).") {

    enum class Reason { TRUNCATED, BAD_MAGIC, BAD_GENERATION }
}
