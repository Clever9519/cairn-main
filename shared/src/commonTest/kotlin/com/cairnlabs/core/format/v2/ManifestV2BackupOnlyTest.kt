package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.MalformedManifestException
import com.cairnlabs.core.format.ObjectId
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** §8.4, manifest field 20: the items that are only in a backup, and the schema number that goes with them. */
class ManifestV2BackupOnlyTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun oid(b: Int) = ObjectId.of(ByteArray(16) { (b + it).toByte() })
    private fun item(b: Int) = ItemV2(
        id = oid(b), thumbId = oid(b + 100), mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg",
        plaintextSize = 1234, createdAt = 1_700_000_000_000, addedAt = 1_700_000_100_000,
    )

    private val copy = DriveCopy(oid(70), SyncMeta.QUALITY_HIGH, 999, 2048, 1536)
    private val drive = BackupHold(BackupHold.DRIVE, oid(50), "a@example.com", listOf(HeldItem(oid(1)), HeldItem(oid(2), copy)))
    private val folder = BackupHold(BackupHold.FOLDER, oid(51), "content://tree/1", listOf(HeldItem(oid(1))))
    private val sync = SyncState(deviceId = oid(40), setId = oid(50), nextN = 3)
    private val plain = ManifestV2(2, listOf(item(1), item(2)))

    private fun schemaOf(m: ManifestV2): Int = ManifestV2Codec.encode(m).let { assertEquals(0x08, it[0].toInt()); it[1].toInt() }
    private fun again(m: ManifestV2) = ManifestV2Codec.decode(ManifestV2Codec.encode(m))

    // ---- A message built by hand, so the reader meets what no writer makes ----

    private fun field(no: Int, body: ByteArray) = varint((no.toLong() shl 3) or 2) + varint(body.size.toLong()) + body
    private fun number(no: Int, v: Long) = varint(no.toLong() shl 3) + varint(v)
    private fun varint(v: Long): ByteArray {
        var rest = v
        val out = mutableListOf<Byte>()
        do {
            val low = (rest and 0x7F).toInt()
            rest = rest ushr 7
            out += (if (rest != 0L) low or 0x80 else low).toByte()
        } while (rest != 0L)
        return out.toByteArray()
    }

    private fun held(id: ByteArray? = oid(1).toByteArray(), copy: ByteArray? = null) =
        field(4, (id?.let { field(1, it) } ?: ByteArray(0)) + (copy?.let { field(2, it) } ?: ByteArray(0)))

    private fun hold(kind: Long? = 1, set: ByteArray? = oid(50).toByteArray(), place: String? = "a", items: ByteArray = held()) =
        field(20, (kind?.let { number(1, it) } ?: ByteArray(0)) + (set?.let { field(2, it) } ?: ByteArray(0)) + (place?.let { field(3, it.encodeToByteArray()) } ?: ByteArray(0)) + items)

    private fun read(vararg holds: ByteArray) = ManifestV2Codec.decode(holds.fold(ManifestV2Codec.encode(plain)) { a, b -> a + b })
    private fun refused(vararg holds: ByteArray) {
        assertFailsWith<MalformedManifestException> { read(*holds) }
    }

    @Test
    fun theListRoundTrips() {
        val m = plain.copy(sync = sync, backupOnly = listOf(drive, folder))
        val back = again(m)
        assertEquals(listOf(drive, folder), back.backupOnly)
        assertEquals(copy, back.backupOnly[0].items[1].copy)
        assertNull(back.backupOnly[0].items[0].copy, "absent: the original is there")
        assertContentEquals(ManifestV2Codec.encode(m), ManifestV2Codec.encode(back))
    }

    @Test
    fun theHandBuiltMessageIsTheOneWritten() {
        assertEquals(listOf(BackupHold(1, oid(50), "a", listOf(HeldItem(oid(1))))), read(hold()).backupOnly)
        val m = plain.copy(backupOnly = listOf(BackupHold(1, oid(50), "a", listOf(HeldItem(oid(1))))))
        // Only the schema number differs from the index without the list, and field 20 comes last.
        assertContentEquals(ManifestV2Codec.encode(plain).also { it[1] = 11 } + hold(), ManifestV2Codec.encode(m))
    }

    @Test
    fun anUnknownPlaceIsNullAndNeverAnEmptyName() {
        assertNull(read(hold(place = null)).backupOnly.single().place)
        assertNull(read(hold(place = "")).backupOnly.single().place)
        assertNull(again(plain.copy(backupOnly = listOf(drive.copy(place = null)))).backupOnly.single().place)
        assertFailsWith<IllegalArgumentException> { drive.copy(place = "") }
    }

    @Test
    fun anUnknownKindIsKeptAsItIs() {
        val later = BackupHold(77, oid(52), "somewhere", listOf(HeldItem(oid(2))))
        assertEquals(listOf(folder, later), again(again(plain.copy(backupOnly = listOf(folder, later)))).backupOnly)
        val largest = later.copy(kind = 0xFFFF_FFFFL)
        assertEquals(largest, again(plain.copy(backupOnly = listOf(largest))).backupOnly.single())
    }

    @Test
    fun whatIsMissingOrTwiceIsDamage() {
        refused(hold(kind = null))
        refused(hold(kind = 0))
        refused(hold(kind = 0x1_0000_0000L))
        refused(hold(kind = -1))
        refused(hold(set = null))
        refused(hold(set = ByteArray(15)))
        refused(hold(items = held(id = null)))
        refused(hold(items = held(id = ByteArray(17))))
        // A copy with no id, and one of no known level.
        refused(hold(items = held(copy = number(2, 2))))
        refused(hold(items = held(copy = field(1, oid(70).toByteArray()))))
        refused(hold(items = held(copy = field(1, oid(70).toByteArray()) + number(2, 4))))
        // The same item twice in one hold; the same hold twice.
        refused(hold(items = held() + held()))
        refused(hold(), hold(items = held(oid(2).toByteArray())))
        refused(hold(place = null), hold(place = ""))
    }

    @Test
    fun oneItemMayBeInSeveralHolds() {
        assertEquals(3, read(hold(), hold(place = "b"), hold(kind = 2)).backupOnly.size)
    }

    @Test
    fun theWriterCannotMakeWhatTheReaderRefuses() {
        assertFailsWith<IllegalArgumentException> { drive.copy(kind = 0) }
        assertFailsWith<IllegalArgumentException> { drive.copy(items = listOf(HeldItem(oid(1)), HeldItem(oid(1), copy))) }
        assertFailsWith<IllegalArgumentException> { plain.copy(backupOnly = listOf(drive, drive.copy(items = listOf(HeldItem(oid(2)))))) }
    }

    @Test
    fun anEmptyHoldIsNotWrittenAndSkippedWhenRead() {
        assertContentEquals(ManifestV2Codec.encode(plain), ManifestV2Codec.encode(plain.copy(backupOnly = listOf(drive.copy(items = emptyList())))))
        val back = read(hold(items = ByteArray(0)), hold(kind = 2))
        assertEquals(listOf(2L), back.backupOnly.map { it.kind })
    }

    @Test
    fun theSchemaIsElevenOnlyWithTheListAndIsNeverCarriedOn() {
        assertEquals(7, schemaOf(plain))
        assertEquals(8, schemaOf(plain.copy(sync = sync)))
        val without = plain.copy(backupOnly = listOf(folder))
        val with = plain.copy(sync = sync, backupOnly = listOf(drive))
        assertEquals(11, schemaOf(without))
        assertEquals(11, schemaOf(with))
        // Read back, and the list gone: the bytes of an index that never had one.
        assertContentEquals(ManifestV2Codec.encode(plain), ManifestV2Codec.encode(again(without).copy(backupOnly = emptyList())))
        assertContentEquals(ManifestV2Codec.encode(plain.copy(sync = sync)), ManifestV2Codec.encode(again(with).copy(backupOnly = emptyList())))
        // Nor by a caller that passes it on, or from an index that says it with no list.
        assertEquals(7, schemaOf(ManifestV2(2, plain.items, schemaVersion = 11)))
        assertEquals(8, schemaOf(ManifestV2(2, plain.items, schemaVersion = 11, sync = sync)))
        assertEquals(7, schemaOf(ManifestV2Codec.decode(ManifestV2Codec.encode(plain).also { it[1] = 11 })))
    }

    @Test
    fun anIndexWithoutTheListIsWrittenAsBefore() {
        // As before this list existed: an older number is written up, and 8 stays 8 once an area left its set.
        assertEquals(7, schemaOf(ManifestV2(2, plain.items, schemaVersion = 5)))
        assertEquals(8, schemaOf(again(plain.copy(sync = sync)).copy(sync = null)))
        assertEquals(8, schemaOf(again(plain.copy(sync = sync)).sharedPart()))
        assertFalse(hexOf(ManifestV2Codec.encode(plain.copy(sync = sync))).contains(hexOf(varint((20L shl 3) or 2))))
    }

    private fun hexOf(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test
    fun theSharedPartIsTheSameWithAndWithoutTheList() {
        val without = again(plain.copy(sync = sync))
        val with = again(plain.copy(sync = sync, backupOnly = listOf(drive, folder)))
        assertTrue(with.sharedPart().backupOnly.isEmpty())
        assertContentEquals(ManifestV2Codec.encode(without.sharedPart()), ManifestV2Codec.encode(with.sharedPart()))
    }

    @Test
    fun aHoldSaysNothingOfItsPlaceWhenPrinted() {
        assertFalse("example" in drive.toString())
    }

    @Test
    fun tidyingDropsWhatTheIndexDoesNotNameAndTouchesNothingElse() {
        assertSame(plain, plain.withTidyHolds())
        val whole = plain.copy(backupOnly = listOf(drive, folder))
        assertSame(whole, whole.withTidyHolds())
        val later = BackupHold(77, oid(52), null, listOf(HeldItem(oid(2)), HeldItem(oid(1))))
        val tidy = plain.copy(items = listOf(item(2)), backupOnly = listOf(drive, folder, later)).withTidyHolds()
        assertEquals(listOf(drive.copy(items = listOf(HeldItem(oid(2), copy))), later.copy(items = listOf(HeldItem(oid(2))))), tidy.backupOnly)
        assertEquals(7, schemaOf(plain.copy(items = emptyList(), backupOnly = listOf(drive)).withTidyHolds()))
    }
}
