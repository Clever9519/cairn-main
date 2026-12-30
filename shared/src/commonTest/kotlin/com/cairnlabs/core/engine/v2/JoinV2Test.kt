package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.HardwareSecurityLevel
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.WrongRecoveryPhraseException
import com.cairnlabs.core.format.v2.BackupV2
import com.cairnlabs.core.format.v2.HeaderV2
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SetKeysV2
import com.cairnlabs.core.format.v2.SlotRole
import com.cairnlabs.core.format.v2.SlotTable
import com.cairnlabs.core.format.v2.SlotsV2
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.LocalPieces
import com.cairnlabs.core.sync.PullResult
import com.cairnlabs.core.sync.SetSync
import com.cairnlabs.core.sync.SyncKeys
import com.cairnlabs.core.sync.SyncMerge
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncShared
import com.cairnlabs.core.sync.SyncStore
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §26.12: a phone with no vault joins a set with the 12 words, keeping the set's vault_id, area and VMK. */
class JoinV2Test {

    private class MemoryStore : SyncStore {
        val files = LinkedHashMap<String, ByteArray>()
        override fun list(): Map<String, Long> = files.mapValues { it.value.size.toLong() }
        override fun read(name: String): ByteArray = files.getValue(name).copyOf()
        override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray {
            val f = files.getValue(name)
            return f.copyOfRange(from.toInt(), minOf(f.size, toInclusive.toInt() + 1))
        }
        override fun write(name: String, bytes: ByteArray) { files[name] = bytes.copyOf() }
        override fun upload(name: String, source: RandomAccessSource) {
            val b = ByteArray(source.size.toInt())
            source.readFully(0, b, 0, b.size)
            files[name] = b
        }
        override fun delete(name: String) { files.remove(name) }
    }

    private class Bytes(private val b: ByteArray) : FileSource {
        override val size: Long get() = b.size.toLong()
        override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) {
            b.copyInto(into, offset, position.toInt(), position.toInt() + length)
        }
        override fun close() {}
    }

    private class MemoryPieces : LocalPieces {
        val files = HashMap<String, ByteArray>()
        override fun has(name: String) = name in files
        override fun open(name: String): FileSource? = files[name]?.let { Bytes(it) }
        override fun receive(name: String, size: Long, read: (Long, Long) -> ByteArray) { files[name] = read(0, size - 1) }
    }

    private class FakeHardware : HardwareSecret {
        override val securityLevel = HardwareSecurityLevel.SOFTWARE
        override fun compute(input: ByteArray): SecretBytes =
            SecretBytes.of(ByteArray(32) { 9 }).let { k -> try { VaultCrypto.keyedHash(input, k) } finally { k.close() } }
    }

    private val vaultId = ByteArray(16) { (it + 1).toByte() }
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private val area = 1
    private val t0 = 1_765_000_000_000L
    private var ms = t0
    private val params = Argon2idParameters.FLOOR
    private val hardware = FakeHardware()
    private val secret = byteArrayOf(0, 1, 2, 5, 8, 7)
    private lateinit var vmk: SecretBytes
    private lateinit var keys: AreaKeys
    private lateinit var store: MemoryStore
    private var nextId = 1

    private fun phrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { 7 })

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vmk = SecretBytes.random(32)
        keys = AreaKeys(SecretBytes.adopt(vmk.copyToUnmanagedByteArray()), area)
        store = MemoryStore()
    }

    @AfterTest
    fun tearDown() { keys.close(); vmk.close() }

    private fun oid(): ObjectId { val n = nextId++; return ObjectId.of(ByteArray(16) { i -> if (i < 12) 0x33 else ((n shr ((15 - i) * 8)) and 0xFF).toByte() }) }

    /** Phone A: attached, with [count] photos pushed to the set. */
    private inner class PhoneA(count: Int) {
        val pieces = MemoryPieces()
        val engine = SetSync(store, SyncKeys(keys.syncKey, keys.backupInfoKey, vaultId, area), pieces, now = { ms })
        val device = SyncDevice("A", SyncDevice.ANDROID, 0, 0)
        var manifest: ManifestV2

        init {
            val slot = keys.useVmk { BackupV2.makeBackupSlot(phrase(), it, area, VaultCrypto.OPSLIMIT_MIN, VaultCrypto.MEMLIMIT_MIN) }
            manifest = ManifestV2(1, emptyList(), backupSlot = slot)
            manifest = manifest.copy(generation = 2, sync = engine.attach(manifest, setId, device))
            val items = (1..count).map { photo("p$it") }
            ms += 1000
            val st = manifest.sync!!
            val clock = Hlc.next(st.clock, ms)
            val r = SyncMerge.record(SetSync.sharedOf(manifest), items, manifest.albums, manifest.areaSettings, clock, ms)
            manifest = manifest.copy(generation = 3, items = r.shared.items, sync = st.copy(clock = clock, meta = r.shared.meta, pending = SyncChange(r.ops)))
            sync()
        }

        fun photo(caption: String): ItemV2 {
            val item = ItemV2(
                id = oid(), thumbId = oid(), mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg",
                plaintextSize = 100, createdAt = t0, addedAt = t0, caption = caption,
            )
            pieces.files[SyncNames.blob(item.id)] = ByteArray(300) { (it * 7 + nextId).toByte() }
            pieces.files[SyncNames.thumb(item.thumbId)] = ByteArray(40) { (it + nextId).toByte() }
            return item
        }

        fun sync(): PullResult {
            ms += 1000
            val p = engine.pull(manifest)
            if (p is PullResult.Merged) {
                manifest = manifest.copy(generation = manifest.generation + 1, items = p.shared.items, sync = p.state)
                val r = engine.push(manifest, device)
                manifest = manifest.copy(generation = manifest.generation + 1, sync = r.state)
            }
            return p
        }
    }

    private fun join(fs: MemoryFileSystem, source: JoinSource, replace: Boolean): JoinBuilt {
        ms += 1000
        return joinIntoStage(
            fs, VaultCrypto::randomBytes, PathsV2(PathsV2.STAGING), store, source, phrase(), secret, hardware, params,
            ByteArray(8), SyncDevice("B", SyncDevice.ANDROID, 0, 0), replace, now = { ms },
        )
    }

    @Test
    fun aJoinKeepsTheSetsVaultIdAreaAndKeysAndCopiesEveryPieceAsItIs() {
        val a = PhoneA(3)
        val fs = MemoryFileSystem()
        val source = assertNotNull(JoinSource.fromKeys(store, setId, phrase()))
        val built = source.use { join(fs, it, replace = false) }
        built.keys.use { k ->
            val stage = PathsV2(PathsV2.STAGING)
            val header = HeaderV2.decode(fs.readBytes(stage.header))
            assertContentEquals(vaultId, header.vaultId)
            // This phone's own secret opens the set's VMK, in the set's area.
            val i = SlotTable.index(area, SlotRole.UNLOCK)
            val unlockKey = UnlockPath.deriveUnlockKey(secret, vaultId, header.unlockSalt, params.opsLimit, params.memLimit, hardware)
            val payload = assertNotNull(try { SlotsV2.openA(unlockKey, header.slot(i), V2.slotAd(vaultId, i, header.unlockSalt, params.opsLimit, params.memLimit)) } finally { unlockKey.close() })
            payload.use { p ->
                assertEquals(area, p.area)
                assertTrue(p.vmk.contentEquals(vmk))
            }
            // The index opens under the set's own index key, with A's items and a new device.
            val record = IndexFileV2.parse(fs.readBytes(stage.index)).record(area)
            IndexFileV2.openRecord(record, area, k.indexKey, vaultId).manifest.use { m ->
                assertEquals(a.manifest.items.map { it.id to it.caption }, m.items.map { it.id to it.caption })
                val st = assertNotNull(m.sync)
                assertNotEquals(a.manifest.sync!!.deviceId, st.deviceId)
                assertEquals(setId, st.setId)
                assertEquals(source.backupSlot!!.slot.toList(), m.backupSlot!!.slot.toList())
            }
            // Byte for byte: nothing was decrypted or sealed again.
            for (item in a.manifest.items) {
                assertContentEquals(a.pieces.files.getValue(SyncNames.blob(item.id)), fs.readBytes(stage.blob(item.id)))
                assertContentEquals(a.pieces.files.getValue(SyncNames.thumb(item.thumbId)), fs.readBytes(stage.thumb(item.thumbId)))
            }
            val me = built.files.manifest.sync!!.deviceId
            assertTrue(SyncNames.info(me) in store.files && SyncNames.snap(me) in store.files)
            assertTrue(built.joined.revoked.isEmpty())
            assertEquals(6, built.joined.received)
            // A sees B as a device of the set and keeps syncing.
            val p = assertIs<PullResult.Merged>(a.sync())
            assertTrue(p.devices.any { it.id == me && !it.revoked })
        }
    }

    /** Changed 2026-12-28, approved by Owner: the join only marks A in its own index, and A is stopped once the new vault is in place. */
    @Test
    fun replaceStopsEveryOtherPhoneAfterWhatTheJoinMerged() {
        val a = PhoneA(2)
        val me = a.manifest.sync!!.deviceId
        val merged = a.manifest.sync!!.nextN - 1
        val fs = MemoryFileSystem()
        val built = JoinSource.fromKeys(store, setId, phrase())!!.use { join(fs, it, replace = true) }
        built.keys.use {
            assertEquals(listOf(me), built.joined.revoked)
            val st = built.files.manifest.sync!!
            assertEquals(listOf(me to merged), st.revoked.map { m -> m.deviceId to m.upto })
            assertEquals(listOf(me), st.removalsOwed.map { m -> m.deviceId })
            assertTrue(SyncNames.revoked(me) !in store.files, "no vault yet, so nobody is stopped")
            assertIs<PullResult.Merged>(a.sync())
        }
        fs.rename(PathsV2.STAGING, "vault")
        VaultStoreV2(fs).unlock(secret, hardware).use { b ->
            b.finishRemovals(store) { ms }
            assertTrue(SyncNames.revoked(me) in store.files)
            val r = assertIs<PullResult.Revoked>(a.sync())
            assertTrue(r.proven || r.by == built.files.manifest.sync!!.deviceId)
        }
    }

    @Test
    fun anItemWhosePieceTheSetLacksIsLeftOut() {
        val a = PhoneA(3)
        val lost = a.manifest.items[1]
        store.files.remove(SyncNames.blob(lost.id))
        val built = JoinSource.fromKeys(store, setId, phrase())!!.use { join(MemoryFileSystem(), it, replace = false) }
        built.keys.use {
            assertEquals(listOf(lost.id), built.joined.leftOutIds)
            assertEquals(2, built.files.manifest.items.size)
        }
    }

    @Test
    fun theWrongWordsWriteNothing() {
        PhoneA(1)
        val before = store.files.keys.toList()
        assertFailsWith<WrongRecoveryPhraseException> {
            JoinSource.fromKeys(store, setId, RecoveryPhrase.fromEntropy(ByteArray(16) { 8 }))
        }
        assertEquals(before, store.files.keys.toList())
    }

    @Test
    fun anOlderAppsSetJoinsFromItsHeadAndBecomesAV2Set() {
        // An older app's set: pieces and a head, no keys and no device folders.
        val items = (1..2).map {
            val item = ItemV2(id = oid(), thumbId = oid(), mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg", plaintextSize = 100, createdAt = t0, addedAt = t0)
            store.files[SyncNames.blob(item.id)] = ByteArray(200) { b -> (b + it).toByte() }
            store.files[SyncNames.thumb(item.thumbId)] = ByteArray(30) { b -> (b * 3 + it).toByte() }
            item
        }
        assertNull(JoinSource.fromKeys(store, setId, phrase()))
        val source = JoinSource(vaultId, area, SecretBytes.adopt(vmk.copyToUnmanagedByteArray()), setId, null, SyncShared(items, emptyList(), null, SyncMeta()))
        val built = source.use { join(MemoryFileSystem(), it, replace = true) }
        built.keys.use {
            assertEquals(items.map { it.id }, built.files.manifest.items.map { it.id })
            assertTrue(built.joined.revoked.isEmpty(), "an older app's phone is no device, so nothing is revoked")
            assertEquals(4, built.joined.received, "both photos and both thumbnails, copied as the set holds them")
            // The set now has keys, opened by the same words to the same VMK.
            SetKeysV2.open(store.files.getValue(SetKeysV2.NAME), phrase(), setId.toByteArray()).use { o ->
                assertContentEquals(vaultId, o.record.vaultId)
                assertTrue(o.vmk.contentEquals(vmk))
            }
        }
    }
}
