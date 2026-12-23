package com.cairnlabs.core.crypto

/**
 * The eight 128-byte key slots of docs/VAULT_FORMAT.md §2.2, layout A: a slot
 * wrapped by an Argon2id-derived key (unlock, recovery, any future decoy).
 *
 * ```
 * 0   24  nonce, random on every write
 * 24  48  sealed VMK: 32-byte key + 16-byte tag
 * 72  56  random padding
 * ```
 *
 * Unused slots are 128 random bytes, indistinguishable from used ones, and there
 * is no type byte: a slot's kind is found by trial decryption. The slot index,
 * the salt and the Argon2id parameters are in the associated data, so slots
 * cannot be shuffled and the parameters cannot be edited.
 *
 * Layout B (the biometric slot, Keystore AES-GCM) needs the Keystore and
 * belongs to Phase 4.
 *
 * The Argon2id parameters are taken as plain numbers rather than
 * [Argon2idParameters] because the test vectors (§12) deliberately use values
 * below the §2.1 floor. The bounds are enforced where a key is derived, not here.
 */
object KeySlots {

    const val SLOT_COUNT = 8
    const val SLOT_BYTES = 128
    const val TABLE_BYTES = SLOT_COUNT * SLOT_BYTES

    private const val OFFSET_SEALED = VaultCrypto.NONCE_BYTES
    private const val OFFSET_PADDING = OFFSET_SEALED + VaultCrypto.WRAPPED_KEY_BYTES
    private const val PADDING_BYTES = SLOT_BYTES - OFFSET_PADDING

    /** A slot found by [findSlot]: its index and the VMK it wrapped, which the caller owns. */
    class FoundSlot(val index: Int, val vmk: SecretBytes)

    /**
     * Wraps [vmk] under [wrappingKey] into a fresh 128-byte slot for index
     * [slotIndex]. Consumes from [random] in this order: nonce (24), padding (56).
     */
    fun seal(
        wrappingKey: SecretBytes,
        vmk: SecretBytes,
        vaultId: ByteArray,
        slotIndex: Int,
        salt: ByteArray,
        opsLimit: Long,
        memLimit: Long,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): ByteArray {
        require(slotIndex in 0 until SLOT_COUNT) { "slot index must be 0..7, was $slotIndex" }
        val nonce = random(VaultCrypto.NONCE_BYTES)
        val sealed = VaultCrypto.wrapKey(
            wrappingKey = wrappingKey,
            nonce = nonce,
            keyToWrap = vmk,
            associatedData = VaultCrypto.slotAssociatedData(vaultId, slotIndex, salt, opsLimit, memLimit),
        )
        val slot = ByteArray(SLOT_BYTES)
        nonce.copyInto(slot, 0)
        sealed.copyInto(slot, OFFSET_SEALED)
        random(PADDING_BYTES).copyInto(slot, OFFSET_PADDING)
        return slot
    }

    /** 128 random bytes for an unused slot. */
    fun unused(random: (Int) -> ByteArray = VaultCrypto::randomBytes): ByteArray = random(SLOT_BYTES)

    /**
     * Opens [slot] as index [slotIndex], or returns null if this key does not
     * open it — the routine outcome of trial decryption, not an error.
     */
    fun open(
        wrappingKey: SecretBytes,
        slot: ByteArray,
        vaultId: ByteArray,
        slotIndex: Int,
        salt: ByteArray,
        opsLimit: Long,
        memLimit: Long,
    ): SecretBytes? {
        require(slot.size == SLOT_BYTES) { "a slot is $SLOT_BYTES bytes, was ${slot.size}" }
        require(slotIndex in 0 until SLOT_COUNT) { "slot index must be 0..7, was $slotIndex" }
        return try {
            VaultCrypto.unwrapKey(
                wrappingKey = wrappingKey,
                nonce = slot.copyOfRange(0, VaultCrypto.NONCE_BYTES),
                wrapped = slot.copyOfRange(OFFSET_SEALED, OFFSET_PADDING),
                associatedData = VaultCrypto.slotAssociatedData(vaultId, slotIndex, salt, opsLimit, memLimit),
            )
        } catch (e: VaultTamperedException) {
            null
        }
    }

    /**
     * Trial-decrypts all eight slots of [table] (§2.2: never assume an index).
     * Every slot is tried even after a match, so the time taken does not say
     * which slot opened. Returns null if none does.
     */
    fun findSlot(
        wrappingKey: SecretBytes,
        table: ByteArray,
        vaultId: ByteArray,
        salt: ByteArray,
        opsLimit: Long,
        memLimit: Long,
    ): FoundSlot? {
        require(table.size == TABLE_BYTES) { "a slot table is $TABLE_BYTES bytes, was ${table.size}" }
        var found: FoundSlot? = null
        for (i in 0 until SLOT_COUNT) {
            val slot = table.copyOfRange(i * SLOT_BYTES, (i + 1) * SLOT_BYTES)
            val vmk = open(wrappingKey, slot, vaultId, i, salt, opsLimit, memLimit) ?: continue
            if (found == null) found = FoundSlot(i, vmk) else vmk.close()
        }
        return found
    }
}
