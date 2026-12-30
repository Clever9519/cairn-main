package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.hexOf
import com.cairnlabs.core.format.ObjectId

/*
 * docs/DESIGN_CLOUD_2.md, part B: what the open vault leaves for a job without keys beside the [Outbox], in `noBackupFilesDir/backupset/`: three
 * files of app state that no other reader sees. The records in them are sealed as they go to Drive (§26.4); the rest is names, ids and numbers.
 *
 * Each says of which set, phone and account it is ([LockedLists.tagOf]), and which change record has to be on Drive before anything of it goes:
 * [after], the BLAKE2b of that record as the outbox holds it. Null: nothing waited, so no outbox may be there that is not sent. A hash
 * and not a number, since another record can have the same number by then.
 */

/** Whether the outbox [box] that is on the phone now says that everything went up that had to come before ([after]). */
internal fun isUp(after: ByteArray?, box: Outbox?): Boolean =
    if (after == null) box?.sent != false else box != null && box.sent && VaultCrypto.hash(box.record).contentEquals(after)

/**
 * `backupset/notes`, written at every lock: this phone's next `seen` and `info`, a few hundred bytes each.
 *
 * ```
 * "VNTE"(4) ‖ u8 version 1 ‖ set_id(16) ‖ device_id(16) ‖ tag(32) ‖ u8 flags (1 seen sent, 2 info sent, 4 all, 8 shared, 16 needs a sync) ‖
 * after(32, zeros for none) ‖ u32 length ‖ seen ‖ u32 length ‖ info ‖ BLAKE2b-256 of every preceding byte
 * ```
 *
 * @property seen the sealed record, null when the one on Drive says the same, or a big delete waits, or not all that this phone has to say is
 *   ready to go: another phone may take it for leave to delete files (§26.9), so what keeps an item has to be there first.
 * @property info the sealed record, null when the one on Drive will do for now.
 * @property all nothing this phone has to tell its set waits for more than the record [after].
 * @property shared another phone is in the set, as far as this one knows.
 * @property needsSync a job found that only a sync of the open vault can go on ([com.cairnlabs.core.backup.auto.OutboxEnd.WAITS]). Stays until one ends.
 */
class LockedNotes(
    val setId: ObjectId,
    val deviceId: ObjectId,
    val tag: ByteArray,
    val after: ByteArray?,
    val all: Boolean,
    val shared: Boolean,
    val needsSync: Boolean,
    val seen: ByteArray?,
    val info: ByteArray?,
    val seenSent: Boolean = false,
    val infoSent: Boolean = false,
) {
    fun isOf(set: ByteArray, account: String) = setId.toByteArray().contentEquals(set) && tag.contentEquals(LockedLists.tagOf(account))

    fun with(seenSent: Boolean = this.seenSent, infoSent: Boolean = this.infoSent, needsSync: Boolean = this.needsSync) =
        LockedNotes(setId, deviceId, tag, after, all, shared, needsSync, seen, info, seenSent, infoSent)

    /** Without what is not on Drive yet: the vault is open, and what was true at the lock may not be any more. */
    fun onlyWhatWent() = LockedNotes(setId, deviceId, tag, after, all, shared, needsSync, seen.takeIf { seenSent }, info.takeIf { infoSent }, seenSent, infoSent)

    val waits: Boolean get() = seen != null && !seenSent || info != null && !infoSent

    fun encode(): ByteArray = Pack(MAGIC).apply {
        put(setId.toByteArray()); put(deviceId.toByteArray()); put(tag)
        put(byteArrayOf(((if (seenSent) 1 else 0) or (if (infoSent) 2 else 0) or (if (all) 4 else 0) or (if (shared) 8 else 0) or (if (needsSync) 16 else 0)).toByte()))
        put(after ?: ByteArray(HASH))
        putLong(seen ?: ByteArray(0)); putLong(info ?: ByteArray(0))
    }.done()

    companion object {
        private const val MAGIC = "VNTE"

        /** Null if [bytes] are not exactly one of these. Never throws. */
        fun decode(bytes: ByteArray): LockedNotes? = Unpack.of(MAGIC, bytes) {
            val set = id()
            val device = id()
            val tag = take(HASH)
            val flags = take(1)[0].toInt()
            val after = hash()
            val seen = takeLong().takeIf { it.isNotEmpty() }
            val info = takeLong().takeIf { it.isNotEmpty() }
            LockedNotes(set, device, tag, after, flags and 4 != 0, flags and 8 != 0, flags and 16 != 0, seen, info, flags and 1 != 0, flags and 2 != 0)
        }
    }
}

/**
 * `backupset/snap`: this phone's next snapshot, up to its change [n], **sealed while the vault was open**: it holds the whole index, and a lock
 * waits for nothing (rule 5). [committedN]: the index's next number then; the change records from there up are for the index to find.
 *
 * ```
 * "VSNP"(4) ‖ u8 version 1 ‖ set_id(16) ‖ device_id(16) ‖ tag(32) ‖ after(32) ‖ u64 n ‖ u64 committed_n ‖ u32 length ‖ snap ‖
 * BLAKE2b-256 of every preceding byte
 * ```
 */
class LockedSnap(val setId: ObjectId, val deviceId: ObjectId, val tag: ByteArray, val after: ByteArray?, val n: Long, val committedN: Long, val record: ByteArray) {
    fun encode(): ByteArray = Pack(MAGIC).apply {
        put(setId.toByteArray()); put(deviceId.toByteArray()); put(tag); put(after ?: ByteArray(HASH))
        put(VaultCrypto.u64(n)); put(VaultCrypto.u64(committedN)); putLong(record)
    }.done()

    companion object {
        private const val MAGIC = "VSNP"

        fun decode(bytes: ByteArray): LockedSnap? = Unpack.of(MAGIC, bytes) {
            LockedSnap(id(), id(), take(HASH), hash(), VaultCrypto.readU64(take(8), 0), VaultCrypto.readU64(take(8), 0), takeLong())
        }
    }
}

/**
 * `backupset/remove`, plain (§18): the files on Drive that nobody needs any more (§26.9), written anew at every lock and gone at the unlock, so an
 * item that came back is not in it. And what this phone had read of each other one, by which the job tells whether anything new is there.
 *
 * ```
 * <set_id> <device_id> <tag> <after, or "-">
 * <device_id> <the last change read of it, -1 for none> <the last one that counts, or "-"> <"in" the set, or "out">
 * <name of a file>
 * ```
 */
class LockedRemove(val setId: ObjectId, val deviceId: ObjectId, val tag: ByteArray, val after: ByteArray?, val phones: List<Phone>, val names: List<String>) {

    /** [upTo]: a removed phone's changes after that count for nobody (§26.7). [inSet]: it holds up every removal until it has read the delete. */
    class Phone(val id: ObjectId, val read: Long, val upTo: Long?, val inSet: Boolean)

    fun encode(): ByteArray = (
        listOf("${setId.toHex()} ${deviceId.toHex()} ${hexOf(tag)} ${after?.let(::hexOf) ?: "-"}") +
            phones.map { "${it.id.toHex()} ${it.read} ${it.upTo ?: "-"} ${if (it.inSet) "in" else "out"}" } + names
        ).joinToString("\n").encodeToByteArray()

    companion object {
        private val HEAD = Regex("^([0-9a-f]{32}) ([0-9a-f]{32}) ([0-9a-f]{64}) ([0-9a-f]{64}|-)$")
        private val PHONE = Regex("^([0-9a-f]{32}) (-?[0-9]{1,19}) ([0-9]{1,19}|-) (in|out)$")

        /** Null, and nothing is removed, for anything but a whole one: it was put in place by one rename. */
        fun decode(bytes: ByteArray): LockedRemove? = runCatching {
            val lines = bytes.decodeToString().lines()
            val (set, device, tag, after) = HEAD.matchEntire(lines.first())!!.destructured
            val phones = ArrayList<Phone>()
            val names = ArrayList<String>()
            for (line in lines.drop(1)) {
                val phone = PHONE.matchEntire(line)
                if (phone != null) {
                    val (id, read, upTo, inSet) = phone.destructured
                    phones += Phone(ObjectId.of(bytesOf(id)), read.toLong(), if (upTo == "-") null else upTo.toLong(), inSet == "in")
                } else {
                    require(PIECE_NAME.matches(line)) { "not a name" }
                    names += line
                }
            }
            LockedRemove(ObjectId.of(bytesOf(set)), ObjectId.of(bytesOf(device)), bytesOf(tag), if (after == "-") null else bytesOf(after), phones, names)
        }.getOrNull()

        private fun bytesOf(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}

private const val HASH = VaultCrypto.HASH_BYTES
private const val VERSION: Byte = 1

/** Magic, version, parts, and a hash of it all. */
private class Pack(magic: String) {
    private val parts = arrayListOf(magic.encodeToByteArray(), byteArrayOf(VERSION))
    fun put(bytes: ByteArray) { parts += bytes }
    fun putLong(bytes: ByteArray) { put(VaultCrypto.u32(bytes.size.toLong())); put(bytes) }
    fun done(): ByteArray {
        val out = ByteArray(parts.sumOf { it.size } + HASH)
        var to = 0
        for (part in parts) { part.copyInto(out, to); to += part.size }
        VaultCrypto.hash(out.copyOfRange(0, to)).copyInto(out, to)
        return out
    }
}

private class Unpack(private val bytes: ByteArray, private val end: Int) {
    private var at = 0
    fun take(n: Int): ByteArray {
        require(n >= 0 && n <= end - at) { "past the end" }
        return bytes.copyOfRange(at, at + n).also { at += n }
    }
    fun id(): ObjectId = ObjectId.of(take(16))
    fun hash(): ByteArray? = take(HASH).takeIf { h -> h.any { it.toInt() != 0 } }
    fun takeLong(): ByteArray = VaultCrypto.readU32(take(4), 0).let { require(it <= end - at) { "past the end" }; take(it.toInt()) }

    companion object {
        fun <R : Any> of(magic: String, bytes: ByteArray, read: Unpack.() -> R): R? = runCatching {
            val end = bytes.size - HASH
            require(end > magic.length && VaultCrypto.hash(bytes.copyOfRange(0, end)).contentEquals(bytes.copyOfRange(end, bytes.size))) { "not whole" }
            val from = Unpack(bytes, end)
            require(from.take(magic.length).contentEquals(magic.encodeToByteArray()) && from.take(1)[0] == VERSION) { "another file" }
            from.read().also { require(from.at == end) { "more behind it" } }
        }.getOrNull()
    }
}
