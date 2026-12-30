package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.io.Crc32

/**
 * What a layout A v2 slot seals (§6.2): the area's VMK, the area number and
 * the flags, 48 bytes. [vmk] is owned here; [close] wipes it.
 */
class SlotPayload(val vmk: SecretBytes, val area: Int, val duress: Boolean) : AutoCloseable {
    init {
        require(vmk.size == VaultCrypto.KEY_BYTES) { "VMK must be 32 bytes" }
        require(area in 0 until V2.AREA_COUNT) { "area must be 0..2, was $area" }
    }

    override fun close() = vmk.close()
    override fun toString(): String = "SlotPayload(area=$area, duress=$duress)"

    internal fun encode(): ByteArray {
        val out = ByteArray(PAYLOAD_BYTES)
        vmk.use { it.copyInto(out, 0) }
        out[32] = area.toByte()
        out[33] = (if (duress) 1 else 0).toByte()
        return out
    }

    internal companion object {
        const val PAYLOAD_BYTES = 48

        /** Takes ownership of nothing: copies the VMK out of [plain], which the caller wipes. */
        fun decode(plain: ByteArray): SlotPayload? {
            if (plain.size != PAYLOAD_BYTES) return null
            val area = plain[32].toInt() and 0xFF
            if (area >= V2.AREA_COUNT) return null
            // Bits other than bit 0 are reserved: ignored, never rejected (§0).
            val duress = (plain[33].toInt() and 1) == 1
            return SlotPayload(SecretBytes.adopt(plain.copyOfRange(0, 32)), area, duress)
        }
    }
}

/**
 * Slots of format v2 (§6.1, §6.2): 128 bytes each, the last 4 a CRC-32 of the
 * first 124 in every slot, used or not.
 *
 * ```
 * layout A   0 nonce 24 | 24 sealed payload 64 | 88 random 36 | 124 slot_crc32
 * layout B   0 GCM IV 12 | 12 GCM ciphertext+tag 64 | 76 random 48 | 124 slot_crc32
 * ```
 */
object SlotsV2 {

    const val CRC_OFFSET = 124
    private const val OFFSET_SEALED = 24
    private const val SEALED_BYTES = SlotPayload.PAYLOAD_BYTES + VaultCrypto.TAG_BYTES // 64
    private const val OFFSET_PADDING = OFFSET_SEALED + SEALED_BYTES // 88
    private const val PADDING_BYTES = CRC_OFFSET - OFFSET_PADDING // 36

    /** Layout B: the GCM plaintext is `VMK(32) || area(1) || reserved(15)`. */
    const val BIO_PLAINTEXT_BYTES = 48
    const val BIO_IV_BYTES = 12
    const val BIO_SEALED_BYTES = 64
    private const val BIO_PADDING_OFFSET = BIO_IV_BYTES + BIO_SEALED_BYTES // 76
    private const val BIO_PADDING_BYTES = CRC_OFFSET - BIO_PADDING_OFFSET // 48

    /** The slot's own CRC is right. A slot whose CRC fails is damaged and never tried (§6.1). */
    fun isIntact(slot: ByteArray): Boolean =
        slot.size == V2.SLOT_BYTES && VaultCrypto.readU32(slot, CRC_OFFSET) == Crc32.of(slot, 0, CRC_OFFSET)

    private fun withCrc(slot: ByteArray): ByteArray {
        VaultCrypto.u32(Crc32.of(slot, 0, CRC_OFFSET)).copyInto(slot, CRC_OFFSET)
        return slot
    }

    /**
     * A layout A slot sealing [payload] under [wrappingKey] with associated
     * data [ad]. Draws from [random]: nonce (24), then padding (36).
     * Takes [payload] and closes it: its VMK is a copy that nobody else wipes.
     */
    fun sealA(
        wrappingKey: SecretBytes,
        payload: SlotPayload,
        ad: ByteArray,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): ByteArray {
        val nonce = random(VaultCrypto.NONCE_BYTES)
        val plain = payload.use { it.encode() }
        val sealed = try {
            VaultCrypto.seal(wrappingKey, nonce, plain, ad)
        } finally {
            VaultCrypto.wipe(plain)
        }
        val slot = ByteArray(V2.SLOT_BYTES)
        nonce.copyInto(slot, 0)
        sealed.copyInto(slot, OFFSET_SEALED)
        random(PADDING_BYTES).copyInto(slot, OFFSET_PADDING)
        return withCrc(slot)
    }

    /** Opens a layout A slot, or null: a damaged slot, or not this key (routine, §6.4). */
    fun openA(wrappingKey: SecretBytes, slot: ByteArray, ad: ByteArray): SlotPayload? {
        if (!isIntact(slot)) return null
        val plain = try {
            VaultCrypto.open(
                wrappingKey,
                slot.copyOfRange(0, VaultCrypto.NONCE_BYTES),
                slot.copyOfRange(OFFSET_SEALED, OFFSET_PADDING),
                ad,
            )
        } catch (e: VaultTamperedException) {
            return null
        }
        try {
            return SlotPayload.decode(plain)
        } finally {
            VaultCrypto.wipe(plain)
        }
    }

    /** An unused slot: 124 random bytes and their CRC, like any other (§6.1). Draws 124. */
    fun random(random: (Int) -> ByteArray = VaultCrypto::randomBytes): ByteArray {
        val slot = ByteArray(V2.SLOT_BYTES)
        random(CRC_OFFSET).copyInto(slot, 0)
        return withCrc(slot)
    }

    /**
     * Assembles a layout B slot from the Keystore's GCM output (androidMain
     * seals; the format only frames). Draws the padding (48) from [random].
     */
    fun assembleB(iv: ByteArray, gcmCiphertextAndTag: ByteArray, random: (Int) -> ByteArray = VaultCrypto::randomBytes): ByteArray {
        require(iv.size == BIO_IV_BYTES) { "GCM IV is 12 bytes" }
        require(gcmCiphertextAndTag.size == BIO_SEALED_BYTES) { "GCM output is 64 bytes" }
        val slot = ByteArray(V2.SLOT_BYTES)
        iv.copyInto(slot, 0)
        gcmCiphertextAndTag.copyInto(slot, BIO_IV_BYTES)
        random(BIO_PADDING_BYTES).copyInto(slot, BIO_PADDING_OFFSET)
        return withCrc(slot)
    }

    /** The GCM plaintext for layout B: `VMK || area || 15 zero bytes`. The caller wipes it. */
    fun bioPlaintext(vmk: SecretBytes, area: Int): ByteArray {
        require(area in 0 until V2.AREA_COUNT) { "area must be 0..2" }
        val out = ByteArray(BIO_PLAINTEXT_BYTES)
        vmk.use { it.copyInto(out, 0) }
        out[32] = area.toByte()
        return out
    }

    /** One slot that opened during an unlock: its index and what it sealed. */
    class Opened(val index: Int, val payload: SlotPayload) : AutoCloseable {
        override fun close() = payload.close()
    }

    /** What trying every slot found (§6.4 step 3). */
    class TrialResult(val opened: List<Opened>, val damaged: List<Int>) : AutoCloseable {
        override fun close() = opened.forEach { it.close() }
    }

    enum class Path { UNLOCK, RECOVERY }

    /**
     * Tries **all 16 slots, always all 16**, in index order, with one key
     * (§6.4). Slot 2 is tried too: it is layout B and never opens under an
     * Argon2id key, and skipping it would make the time say it is special.
     * Each slot that opens is kept only if it is in its area's row, in the
     * place for its role (§6.2, V-7): on the unlock path the unlock place, or
     * the duress place (where flag 0 means a spent slot, §15); on the
     * recovery path the recovery place, flag 0. Choosing between several is
     * the engine's (§6.4 step 6). Slots whose CRC fails are listed as damaged.
     */
    fun tryAll(
        key: SecretBytes,
        table: ByteArray,
        vaultId: ByteArray,
        salt: ByteArray,
        ops: Long,
        mem: Long,
        path: Path,
    ): TrialResult {
        require(table.size == V2.SLOT_COUNT * V2.SLOT_BYTES) { "a v2 slot table is 2048 bytes" }
        val opened = mutableListOf<Opened>()
        val damagedSlots = mutableListOf<Int>()
        for (i in 0 until V2.SLOT_COUNT) {
            val slot = table.copyOfRange(i * V2.SLOT_BYTES, (i + 1) * V2.SLOT_BYTES)
            if (!isIntact(slot)) {
                damagedSlots += i
                continue
            }
            val payload = openA(key, slot, V2.slotAd(vaultId, i, salt, ops, mem)) ?: continue
            if (inItsPlace(i, payload, path)) opened += Opened(i, payload) else payload.close()
        }
        return TrialResult(opened, damagedSlots)
    }

    internal fun inItsPlace(index: Int, payload: SlotPayload, path: Path): Boolean {
        val (area, role) = SlotTable.placeOf(index) ?: return false
        if (area != payload.area) return false
        return when (path) {
            Path.UNLOCK -> role == SlotRole.UNLOCK && !payload.duress || role == SlotRole.DURESS
            Path.RECOVERY -> role == SlotRole.RECOVERY && !payload.duress
        }
    }
}
