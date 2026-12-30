package com.cairnlabs.core.crypto

/**
 * Slot layout B, the optional biometric slot (docs/VAULT_FORMAT.md §2.2,
 * settled in P4.R4):
 *
 * ```
 * 0   12  GCM IV, chosen by the Keystore
 * 12  48  GCM ciphertext (the 32-byte VMK) + 16-byte tag
 * 60  68  random padding
 * ```
 *
 * **Always at index [INDEX].** A per-use Keystore key authorises one cipher
 * operation and its IV must be set before the fingerprint prompt, so the app
 * must know the slot without trying all eight. The AES-GCM itself is the
 * platform's (Android Keystore), never libsodium's and never in this code:
 * this object only lays the bytes out. The associated data is
 * [VaultCrypto.biometricSlotAssociatedData] for index [INDEX].
 */
object BiometricSlot {

    const val INDEX = 2
    const val IV_BYTES = 12
    const val SEALED_BYTES = VaultCrypto.KEY_BYTES + 16
    private const val PADDING_BYTES = KeySlots.SLOT_BYTES - IV_BYTES - SEALED_BYTES

    /** What the Keystore produced or must open: the IV and `ciphertext || tag`. */
    class Sealed(iv: ByteArray, sealed: ByteArray) {
        private val ivBytes = iv.copyOf()
        private val sealedBytes = sealed.copyOf()

        init {
            require(ivBytes.size == IV_BYTES) { "a GCM IV here is $IV_BYTES bytes, was ${ivBytes.size}" }
            require(sealedBytes.size == SEALED_BYTES) { "a sealed VMK is $SEALED_BYTES bytes, was ${sealedBytes.size}" }
        }

        val iv: ByteArray get() = ivBytes.copyOf()
        val ciphertextAndTag: ByteArray get() = sealedBytes.copyOf()
    }

    /** The 128-byte slot: IV, sealed VMK, random padding (never zero, §2.2). */
    fun encode(sealed: Sealed, random: (Int) -> ByteArray = VaultCrypto::randomBytes): ByteArray =
        sealed.iv + sealed.ciphertextAndTag + random(PADDING_BYTES)

    /** Reads a slot's IV and sealed VMK. Any 128 bytes parse; only the Keystore can tell if they open. */
    fun decode(slot: ByteArray): Sealed {
        require(slot.size == KeySlots.SLOT_BYTES) { "a slot is ${KeySlots.SLOT_BYTES} bytes" }
        return Sealed(slot.copyOfRange(0, IV_BYTES), slot.copyOfRange(IV_BYTES, IV_BYTES + SEALED_BYTES))
    }

    fun associatedData(vaultId: ByteArray): ByteArray = VaultCrypto.biometricSlotAssociatedData(vaultId, INDEX)
}
