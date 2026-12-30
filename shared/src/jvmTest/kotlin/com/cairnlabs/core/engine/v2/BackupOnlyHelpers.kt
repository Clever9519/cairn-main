package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.LockedFetch
import com.cairnlabs.core.backup.auto.LookEnd
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.LockedLists
import com.cairnlabs.core.backup.set.LockedNotes
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.backup.set.SetFiles
import com.cairnlabs.core.backup.set.isSetFile
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.sync.FileMark
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncStore

/** One account's folder of one set. [before] runs before every call but [fingerprint], which opens no connection, and may stop it; [after] once a write or delete is done, and may lose its answer. */
internal class TestDrive : SyncStore {
    val files = LinkedHashMap<String, ByteArray>()
    val writes = mutableListOf<String>()
    var before: (call: String, name: String) -> Unit = { _, _ -> }
    var after: (call: String, name: String) -> Unit = { _, _ -> }

    /** What the way to Drive does to a file. */
    var arrives: (name: String, bytes: ByteArray) -> Unit = { _, _ -> }

    /** What the way back from Drive does to a part of a file. */
    var gives: (name: String, bytes: ByteArray) -> Unit = { _, _ -> }

    /** Whether this Drive gives a `sha256Checksum`. */
    var givesSha = true
    private var told = emptyMap<String, String>()

    override fun list(): Map<String, Long> {
        before("list", "")
        if (givesSha) told = files.filterKeys { it.endsWith(".blob") }.mapValues { shaOf(it.value) }
        return files.mapValues { it.value.size.toLong() }
    }
    /** Gone since the list: Drive answers 404. */
    private fun there(name: String): ByteArray = files[name] ?: throw DestinationException(Problem.FAILED)
    override fun isThere(name: String): Boolean { before("isThere", name); return name in files }
    override fun find(name: String): Long? {
        before("find", name)
        val bytes = files[name] ?: return null
        if (givesSha) told = told + (name to shaOf(bytes))
        return bytes.size.toLong()
    }
    override fun read(name: String): ByteArray { before("read", name); return there(name).copyOf() }

    /** Every part of a file that was asked for: its name, and its first byte. */
    val parts = mutableListOf<Pair<String, Long>>()
    override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray {
        parts += name to from
        before("readRange", name)
        return there(name).let { it.copyOfRange(from.toInt(), minOf(it.size, toInclusive.toInt() + 1)) }.also { gives(name, it) }
    }
    override fun write(name: String, bytes: ByteArray) { before("write", name); writes += name; files[name] = bytes.copyOf(); after("write", name) }
    override fun upload(name: String, source: RandomAccessSource) {
        before("upload", name)
        writes += name
        files[name] = bytesOf(source).also { arrives(name, it) }
        if (givesSha) told = told + (name to shaOf(files.getValue(name)))
        after("upload", name)
    }
    override fun fingerprint(name: String): String? = if (givesSha) told[name] else null

    /** Drive's id stays when a file is written anew; its time moves. */
    override fun mark(name: String): FileMark? = files[name]?.let { FileMark("id of $name", shaOf(it)) }
    override fun delete(name: String) { before("delete", name); files.remove(name); after("delete", name) }
}

/** The real functions, with what the tests of the sync ask of them. */
internal fun UnlockedVaultV2.freed(store: SyncStore, place: String, ids: Collection<ObjectId>, device: SyncDevice, now: () -> Long): Set<ObjectId> =
    freeToDrive(store, device, place, ids, now, folderIsOn = { false }) { true }.freed

internal fun UnlockedVaultV2.isBack(store: SyncStore, id: ObjectId): Boolean = bringBackFromDrive(store, id) == BroughtBack.HERE

/** Drive's own SHA-256 of [bytes], as the list shows it. */
internal fun shaOf(bytes: ByteArray): String = VaultCrypto.streamingSha256().also { it.update(bytes) }.finish().joinToString("") { "%02x".format(it) }

internal fun bytesOf(source: RandomAccessSource): ByteArray = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }

internal class TestSource(private val bytes: ByteArray) : FileSource {
    override val size: Long get() = bytes.size.toLong()
    override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
        bytes.copyInto(into, offset, position.toInt(), position.toInt() + length)
    }
    override fun close() = Unit
}

/** One set's folder in the folder that the owner chose. [before] as in [TestDrive]. */
internal class TestFolder(val files: MutableMap<String, ByteArray> = LinkedHashMap()) : BackupDestination {
    var before: (call: String, name: String) -> Unit = { _, _ -> }
    override fun list(): Set<String> { before("list", ""); return files.keys.toSet() }
    override fun put(name: String, piece: RandomAccessSource) { before("put", name); files[name] = bytesOf(piece) }
    override fun putHead(head: RandomAccessSource) {
        before("putHead", "head.new")
        files["head.new"] = bytesOf(head)
        before("putHead", "head")
        files["head"] = files.remove("head.new")!!
    }
    override fun delete(name: String) { before("delete", name); files.remove(name) }
    override fun readBack(): SetFiles {
        before("readBack", "")
        return object : SetFiles {
            override val names = files.keys.filterTo(HashSet()) { isSetFile(it) }
            override fun open(name: String): FileSource? { before("open", name); return files[name]?.takeIf { name in names }?.let { TestSource(it) } }
        }
    }
}

/**
 * docs/DESIGN_CLOUD_2.md, part B, 2 to 4: the job's own look at the set [setId] on [account] ([LockedFetch]), with nothing that the open vault left for it to send
 * or to remove; [LockedFetchTest] has the whole job. [me]: this phone in the set. [has]: whether the vault holds a piece. [previews] off: only the lists.
 * False when the lists were not kept.
 */
internal fun fetchLists(
    lists: LockedLists,
    drive: TestDrive,
    setId: ObjectId,
    account: String,
    me: ObjectId,
    now: () -> Long,
    has: (String) -> Boolean,
    smallUpTo: Long = SetSync.SMALL_FILE_BYTES,
    previews: Boolean = true,
    mayStill: () -> Boolean = { true },
): Boolean {
    val nothing = LockedNotes(setId, me, LockedLists.tagOf(account), after = null, all = true, shared = true, needsSync = false, seen = null, info = null)
    return LockedFetch(
        drive, lists, BackupSetStore(MemoryFileSystem()), holds = has, stop = { false }, mayStill = mayStill, now = now, smallUpTo = smallUpTo, hasRoom = { previews },
    ).look(nothing, account) != LookEnd.STOPPED
}
