package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnsupportedFormatVersionException
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.crypto.VaultTamperedException
import com.cairnlabs.core.format.MalformedManifestException
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DamagedV2Exception.Part
import com.cairnlabs.core.format.v2.DamagedV2Exception.Reason

/**
 * A device record (§26.4): one file in a device's folder of a v2 set.
 *
 * ```
 * 0   3   "VSR"
 * 3   1   kind: 1 info, 2 snap, 3 change, 4 seen, 5 revoke
 * 4   1   record_version 1
 * 5   1   min_reader_version 1
 * 6   2   reserved, 0
 * 8   16  device_id, the writer
 * 24  8   n (u64)
 * 32  24  nonce
 * 56  …   sealed(u32 true_length || message || zeros to padme(max(true_length + 4, 4096))) + tag
 * ```
 *
 * Sealed under `sync_key` (sub-key 7) with AD
 * `domain || vault_id || u8(area) || device_id || u64(n)`, so a record moved
 * to another device's folder, another number or another vault does not open.
 */
object DeviceRecordV1 {
    const val INFO = 1
    const val SNAP = 2
    const val CHANGE = 3
    const val SEEN = 4
    const val REVOKE = 5

    const val HEADER_BYTES = 56
    const val MIN_BODY_BYTES = 4096
    val MAGIC: ByteArray = "VSR".encodeToByteArray()

    /** The largest record a reader opens: a snapshot of a very large vault. Larger is damage. */
    const val MAX_RECORD_BYTES = 64L * 1024 * 1024

    fun domainOf(kind: Int): String = when (kind) {
        INFO -> V2.D_SYNC_INFO
        SNAP -> V2.D_SYNC_SNAP
        CHANGE -> V2.D_SYNC_CHANGE
        SEEN -> V2.D_SYNC_SEEN
        REVOKE -> V2.D_SYNC_REVOKE
        else -> throw IllegalArgumentException("record kind must be 1..5, was $kind")
    }

    /** §26.4: the sealed body's padded length for a message of [messageLength] bytes. */
    fun paddedBodyLength(messageLength: Int): Int = V2.padme(maxOf(messageLength + 4L, MIN_BODY_BYTES.toLong())).toInt()

    /**
     * Seals [message] as a record of [kind]. [message] stays the caller's. Draws the nonce (24).
     */
    fun seal(
        kind: Int,
        message: ByteArray,
        syncKey: SecretBytes,
        vaultId: ByteArray,
        area: Int,
        deviceId: ObjectId,
        n: Long,
        random: (Int) -> ByteArray = VaultCrypto::randomBytes,
    ): ByteArray {
        val domain = domainOf(kind)
        require(n >= 0) { "n is a u64" }
        val padded = ByteArray(paddedBodyLength(message.size))
        VaultCrypto.u32(message.size.toLong()).copyInto(padded, 0)
        message.copyInto(padded, 4)
        val ad = V2.deviceRecordAd(domain, vaultId, area, deviceId.toByteArray(), n)
        val nonce = random(VaultCrypto.NONCE_BYTES)
        val sealed = try {
            VaultCrypto.seal(syncKey, nonce, padded, ad)
        } finally {
            VaultCrypto.wipe(padded)
        }
        val header = MAGIC + byteArrayOf(kind.toByte(), V2.SYNC_RECORD_VERSION.toByte(), V2.SYNC_RECORD_MIN_READER_VERSION.toByte(), 0, 0) +
            deviceId.toByteArray() + VaultCrypto.u64(n)
        return header + nonce + sealed
    }

    /** The plain part of a record, read with no key. */
    class Head(val kind: Int, val deviceId: ObjectId, val n: Long)

    /**
     * Reads the plain header (§26.4's first reader checks).
     *
     * @throws DamagedV2Exception (part SYNC) for a wrong size, magic or reserved bytes.
     * @throws UnsupportedFormatVersionException when a newer app wrote it.
     */
    fun readHead(record: ByteArray): Head {
        fun bad(r: Reason): Nothing = damaged(Part.SYNC, r)
        if (record.size < HEADER_BYTES + MIN_BODY_BYTES + VaultCrypto.TAG_BYTES || record.size > MAX_RECORD_BYTES) bad(Reason.BAD_LENGTH)
        if (!record.copyOfRange(0, 3).contentEquals(MAGIC)) bad(Reason.BAD_MAGIC)
        val minReader = record[5].toInt() and 0xFF
        if (minReader > V2.SYNC_RECORD_VERSION) throw UnsupportedFormatVersionException(minReader, V2.SYNC_RECORD_VERSION)
        if (record[6].toInt() != 0 || record[7].toInt() != 0) bad(Reason.BAD_LAYOUT)
        val kind = record[3].toInt() and 0xFF
        if (kind !in INFO..REVOKE) bad(Reason.BAD_LAYOUT)
        val n = VaultCrypto.readU64(record, 24)
        if (n < 0) bad(Reason.BAD_LAYOUT)
        return Head(kind, ObjectId.of(record.copyOfRange(8, 24)), n)
    }

    /** An opened record: its plain [head] and its [message] bytes, owned by the caller. */
    class Opened(val head: Head, val message: ByteArray)

    /**
     * Opens [record], checking that it is of [expectedKind] (the file's name)
     * and written by [expectedDevice] (the folder's name).
     *
     * @throws DamagedV2Exception (part SYNC) for anything structural, a kind or
     *   device not matching the file's place, a body that does not open, or a
     *   true length past the body.
     * @throws UnsupportedFormatVersionException when a newer app wrote it.
     */
    fun open(
        record: ByteArray,
        expectedKind: Int,
        expectedDevice: ObjectId,
        syncKey: SecretBytes,
        vaultId: ByteArray,
        area: Int,
    ): Opened {
        fun bad(r: Reason): Nothing = damaged(Part.SYNC, r)
        val head = readHead(record)
        if (head.kind != expectedKind || head.deviceId != expectedDevice) bad(Reason.BAD_LAYOUT)
        val ad = V2.deviceRecordAd(domainOf(head.kind), vaultId, area, head.deviceId.toByteArray(), head.n)
        val nonce = record.copyOfRange(32, HEADER_BYTES)
        val body = try {
            VaultCrypto.open(syncKey, nonce, record.copyOfRange(HEADER_BYTES, record.size), ad)
        } catch (e: VaultTamperedException) {
            bad(Reason.FAILED_TO_OPEN)
        }
        try {
            val trueLength = VaultCrypto.readU32(body, 0)
            if (trueLength > body.size - 4L) bad(Reason.BAD_LENGTH)
            return Opened(head, body.copyOfRange(4, 4 + trueLength.toInt()))
        } finally {
            VaultCrypto.wipe(body)
        }
    }

    // ---- Typed records ----------------------------------------------------

    fun sealInfo(d: SyncDevice, key: SecretBytes, vaultId: ByteArray, area: Int, device: ObjectId, n: Long, random: (Int) -> ByteArray = VaultCrypto::randomBytes) =
        seal(INFO, SyncWire.encodeDevice(d), key, vaultId, area, device, n, random)

    /** §26.4: the snapshot, built from [manifest] with [ManifestV2.sharedPart]; [n] is the last change it includes. */
    fun sealSnapshot(manifest: ManifestV2, meta: SyncMeta, key: SecretBytes, vaultId: ByteArray, area: Int, device: ObjectId, n: Long, random: (Int) -> ByteArray = VaultCrypto::randomBytes): ByteArray {
        val body = SyncWire.encodeSnapshot(manifest.sharedPart(), meta)
        try {
            return seal(SNAP, body, key, vaultId, area, device, n, random)
        } finally {
            VaultCrypto.wipe(body)
        }
    }

    fun sealChange(c: SyncChange, key: SecretBytes, vaultId: ByteArray, area: Int, device: ObjectId, n: Long, random: (Int) -> ByteArray = VaultCrypto::randomBytes): ByteArray {
        require(n >= 1) { "change numbers start at 1" }
        return seal(CHANGE, SyncWire.encodeChange(c), key, vaultId, area, device, n, random)
    }

    fun sealSeen(marks: List<SyncMark>, key: SecretBytes, vaultId: ByteArray, area: Int, device: ObjectId, n: Long, random: (Int) -> ByteArray = VaultCrypto::randomBytes) =
        seal(SEEN, SyncWire.encodeSeen(marks), key, vaultId, area, device, n, random)

    fun sealRevoke(r: SyncRevoke, key: SecretBytes, vaultId: ByteArray, area: Int, device: ObjectId, n: Long, random: (Int) -> ByteArray = VaultCrypto::randomBytes) =
        seal(REVOKE, SyncWire.encodeRevoke(r), key, vaultId, area, device, n, random)

    /** A message that opened but does not decode is damage too (§26.4). */
    private fun <R> decoded(block: () -> R): R = try {
        block()
    } catch (e: MalformedManifestException) {
        damaged(Part.SYNC, Reason.BAD_LAYOUT)
    }

    fun openInfo(record: ByteArray, key: SecretBytes, vaultId: ByteArray, area: Int, device: ObjectId): Pair<Long, SyncDevice> =
        open(record, INFO, device, key, vaultId, area).let { o -> o.head.n to decoded { SyncWire.decodeDevice(o.message) } }

    fun openSnapshot(record: ByteArray, key: SecretBytes, vaultId: ByteArray, area: Int, device: ObjectId): Pair<Long, SyncSnapshot> {
        val o = open(record, SNAP, device, key, vaultId, area)
        try {
            return o.head.n to decoded { SyncWire.decodeSnapshot(o.message) }
        } finally {
            VaultCrypto.wipe(o.message)
        }
    }

    fun openChange(record: ByteArray, key: SecretBytes, vaultId: ByteArray, area: Int, device: ObjectId, n: Long): SyncChange {
        val o = open(record, CHANGE, device, key, vaultId, area)
        // The file's name carries n too (log/<n>); the AD holds the header's. Both must agree.
        if (o.head.n != n) damaged(Part.SYNC, Reason.WRONG_ORDER)
        return decoded { SyncWire.decodeChange(o.message) }
    }

    fun openSeen(record: ByteArray, key: SecretBytes, vaultId: ByteArray, area: Int, device: ObjectId): Pair<Long, List<SyncMark>> =
        open(record, SEEN, device, key, vaultId, area).let { o -> o.head.n to decoded { SyncWire.decodeSeen(o.message) } }

    fun openRevoke(record: ByteArray, key: SecretBytes, vaultId: ByteArray, area: Int, device: ObjectId): SyncRevoke =
        open(record, REVOKE, device, key, vaultId, area).let { o -> decoded { SyncWire.decodeRevoke(o.message) } }

    // ---- The plain revoked hint (§26.7) -------------------------------------

    val REVOKED_MAGIC: ByteArray = "VSRV".encodeToByteArray()
    const val REVOKED_BYTES = 21

    /** `"VSRV" || u8(1) || revoking device_id(16)`. Carries no key: a hint only. */
    fun revokedHint(by: ObjectId): ByteArray = REVOKED_MAGIC + byteArrayOf(1) + by.toByteArray()

    /** The revoking device named in a hint, or null for anything that is not one. A hint is never trusted for more than stopping. */
    fun readRevokedHint(bytes: ByteArray): ObjectId? =
        if (bytes.size == REVOKED_BYTES && bytes.copyOfRange(0, 4).contentEquals(REVOKED_MAGIC) && bytes[4].toInt() == 1) {
            ObjectId.of(bytes.copyOfRange(5, 21))
        } else {
            null
        }
}
