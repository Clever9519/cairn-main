package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.auto.LocalPieces
import com.cairnlabs.core.backup.auto.OutboxEnd
import com.cairnlabs.core.backup.auto.OutboxRun
import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.FieldClock
import com.cairnlabs.core.format.v2.ItemFields
import com.cairnlabs.core.format.v2.ItemMeta
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncMeta
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.format.v2.SyncSnapshot
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.SyncMerge
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncShared
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** docs/HANDOFF_RARE_FAULTS.md: the rare faults of the sync that the handoffs of cloud storage left open, each with the switch off and on. */
class RareFaultsTest {

    private val drive = TestDrive()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var seeds = 1
    private val copyBytes = jpegBytes(700, 8)
    private val maker = PhotoJpegMaker { _, _, _, _, _ -> EditedPhoto(copyBytes.copyOf(), null, 2048, 1536) }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun jpegBytes(size: Int, seed: Int) = TestVaultsV2.content(size, seed).also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte() }
    private fun device(name: String) = SyncDevice(name, SyncDevice.ANDROID, 0, 0)
    private val UnlockedVaultV2.me get() = manifest.sync!!.deviceId
    private fun UnlockedVaultV2.asked() = manifest.sync!!.heldDeletes?.ops.orEmpty().mapNotNull { it.targetItem }.toSet()
    private fun UnlockedVaultV2.isHere(id: ObjectId) = fsForSync.exists(paths.blob(id))
    private fun UnlockedVaultV2.has(id: ObjectId) = manifest.items.any { it.id == id }
    private fun told(i: ItemV2) = listOf<Any?>(i.originalName, i.caption, i.createdAt, i.addedAt, i.width, i.deletedAt, i.thumbId, i.albumIds)

    private fun UnlockedVaultV2.sync(name: String = "A", cloud: Boolean = false, copies: Boolean = false, on: TestDrive = drive, account: String = HOME): VaultSyncOutcome {
        ms += 1000
        syncClock = now
        return syncWithSet(on, device(name), now, if (copies) maker else null, place = account, cloudItems = cloud, smallFiles = if (cloud) small else 128L * 1024)
    }

    /** With the switch on: up to which size a file comes by itself. */
    private var small = 0L

    private fun UnlockedVaultV2.add(name: String): ItemV2 = addItem(
        NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = name),
        TestVaultsV2.source(jpegBytes(2_000, seeds++)), TestVaultsV2.content(300),
    )

    private fun new(attach: Boolean = true, fs: MemoryFileSystem = MemoryFileSystem()): UnlockedVaultV2 =
        TestVaultsV2.create(fs).also { it.syncClock = now; if (attach) it.attachToSet(drive, setId, now) }

    private fun join(fs: MemoryFileSystem = MemoryFileSystem(), name: String = "B", on: TestDrive = drive): UnlockedVaultV2 = TestVaultsV2.phrase().use { p ->
        ms += 1000
        assertNotNull(JoinSource.fromKeys(on, setId, p)).use { source ->
            VaultStoreV2(fs).joinFromSet(on, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device(name), replace = false, now = now).first.also { it.syncClock = now }
        }
    }

    /** "Forgot PIN" with the 12 words, after the app was started anew. */
    private fun words(disk: MemoryFileSystem, cloud: Boolean, indexLost: Boolean): UnlockedVaultV2 {
        ms += 60_000
        VaultStoreV2(disk).launchSweep()
        if (indexLost) disk.writeDurably("vault/index", ByteArray(disk.size("vault/index").toInt()))
        val r = TestVaultsV2.phrase().use { p -> VaultStoreV2(disk).repairWithPhrase(p, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, cloudItems = cloud) }
        assertEquals(indexLost, r.rebuiltIndex)
        return r.vault.also { it.syncClock = now }
    }

    private fun UnlockedVaultV2.only(ids: Collection<ObjectId>) = manifest.items.filter { it.id in ids }

    /** Every photo of [was] shows on [phones] as it was then, and no other. */
    private fun assertAsBefore(was: Map<ObjectId, List<Any?>>, vararg phones: List<ItemV2>) {
        val wrong = phones.withIndex().mapNotNull { (n, v) ->
            val now = v.associate { it.id to told(it) }
            val what = TOLD.indices.filter { f -> was.any { (id, t) -> now[id]?.get(f) != t[f] } }.map { TOLD[it] }
            if (now.keys == was.keys && what.isEmpty()) null else "phone ${"AB"[n]}: ${was.count { (id, t) -> now[id] != t }} of ${was.size} photos differ in $what, ${now.size} are there"
        }
        assertEquals(emptyList(), wrong)
    }

    /** What waits goes up as the job without keys sends it. */
    private fun UnlockedVaultV2.sendsLocked(disk: MemoryFileSystem, mayBeNothing: Boolean = false) {
        val box = sealOutbox(null, VaultCrypto::randomBytes, mayLook = true) ?: return assertTrue(mayBeNothing)
        assertEquals(OutboxEnd.SENT, OutboxRun(drive, LocalPieces(disk)::open, { false }, { true }).send(box))
    }

    /** Runs [block] for every case and names all that fail, not only the first. */
    private fun <C> inAll(cases: List<C>, block: (C) -> Unit) {
        val failed = mutableListOf<Pair<C, Throwable>>()
        for (c in cases) {
            drive.files.clear()
            drive.before = { _, _ -> }
            small = 0L
            try { block(c) } catch (e: Throwable) { failed += c to e }
        }
        if (failed.isNotEmpty()) throw AssertionError("${failed.size} of ${cases.size} cases: " + failed.joinToString("\n") { (c, e) -> "[$c] ${e::class.simpleName} ${e.message}" }, failed[0].second)
    }

    private val switch = listOf(false, true)

    // ---- 1. A repair on a healthy index -----------------------------------------------------------------------------

    /** The app is killed while a sync downloads, before it saves its index; then the PIN is reset with the 12 words. The files that had come are named by no index. */
    @Test
    fun aRepairAfterAStoppedDownloadBlanksNoName() = inAll(switch) { cloud ->
        small = 128L * 1024
        new().use { a ->
            repeat(4) { a.add("IMG_$it.jpg") }
            a.sync()
            val disk = MemoryFileSystem()
            val more = join(disk).use { b ->
                b.sync("B", cloud); a.sync()
                val more = List(3) { a.add("NEW_$it.jpg").id }
                a.setCaption(more[0], "the sea")
                a.sync()
                var files = 0
                drive.before = { call, name -> if (call == "readRange" && name.endsWith(".blob") && ++files > 2) throw DestinationException(Problem.UNREACHABLE) }
                runCatching { b.sync("B", cloud) }
                drive.before = { _, _ -> }
                assertEquals(4, b.manifest.items.size)
                more
            }
            val was = a.manifest.items.associate { it.id to told(it) }
            words(disk, cloud, indexLost = false).use { b ->
                assertEquals(2, b.manifest.items.count { it.id in more }, "the repair takes in what had come")
                repeat(2) { b.sync("B", cloud); a.sync() }
                assertAsBefore(was, a.manifest.items, b.manifest.items)
                for (v in listOf(a, b)) for (id in was.keys) assertTrue(v.isHere(id) && v.hasThumbnailPicture(id), "the photo and its preview are there")
                assertTrue(a.manifest.items.all { SyncNames.thumb(it.thumbId) in drive.files && SyncNames.blob(it.id) in drive.files })
            }
        }
    }

    /** The same with a note and a recording: they stay what they are, not a file each. */
    @Test
    fun aRepairAfterAStoppedDownloadKeepsANoteANote() = inAll(switch) { cloud ->
        small = 128L * 1024
        new().use { a ->
            repeat(2) { a.add("IMG_$it.jpg") }
            a.sync()
            val disk = MemoryFileSystem()
            join(disk).use { b ->
                b.sync("B", cloud); a.sync()
                a.addItem(TestVaultsV2.note(), TestVaultsV2.source(TestVaultsV2.content(900, 77)), TestVaultsV2.content(300))
                a.addItem(NewItemV2(ItemV2.MEDIA_AUDIO, "audio/mp4", createdAt = 1, addedAt = ms, durationMs = 9_000, title = "Talk"), TestVaultsV2.source(TestVaultsV2.content(1_500, 78)), TestVaultsV2.content(300))
                repeat(3) { a.add("NEW_$it.jpg") }
                a.sync()
                var files = 0
                drive.before = { call, name -> if (call == "readRange" && name.endsWith(".blob") && ++files > 4) throw DestinationException(Problem.UNREACHABLE) }
                runCatching { b.sync("B", cloud) }
                drive.before = { _, _ -> }
                assertEquals(2, b.manifest.items.size)
            }
            words(disk, cloud, indexLost = false).use { b ->
                assertEquals(4, b.manifest.items.size - 2, "the repair takes in what had come")
                repeat(2) { b.sync("B", cloud); a.sync() }
                fun kinds(v: UnlockedVaultV2) = v.manifest.items.associate { it.id to listOf(it.mediaType, it.source, it.noteKind, it.title, it.durationMs) }
                assertEquals(setOf(ItemV2.MEDIA_PHOTO, ItemV2.MEDIA_AUDIO, ItemV2.MEDIA_NOTE), a.manifest.items.map { it.mediaType }.toSet())
                assertEquals(kinds(a), kinds(b))
            }
        }
    }

    /** The app is killed right after a delete for good was saved and before the file was destroyed; then the PIN is reset. [here]: deleted on this phone, or on the other one. */
    @Test
    fun aRepairBringsBackNothingThatWasDeletedForGood() = inAll(switch.flatMap { c -> switch.map { c to it } }) { (cloud, here) ->
        new().use { a ->
            val ids = List(8) { a.add("IMG_$it.jpg").id }
            a.sync()
            val disk = MemoryFileSystem()
            join(disk).use { b ->
                b.sync("B", cloud); a.sync()
                val file = disk.readBytes(b.paths.blob(ids[0]))
                if (here) b.deleteForGood(ids[0]) else { a.deleteForGood(ids[0]); a.sync(); b.sync("B", cloud) }
                assertFalse(b.has(ids[0]))
                disk.writeDurably(b.paths.blob(ids[0]), file)
            }
            words(disk, cloud, indexLost = false).use { b ->
                repeat(2) { b.sync("B", cloud); a.sync() }
                for (v in listOf(a, b)) assertFalse(v.has(ids[0]), "it is back on ${if (v === a) "the other phone" else "this phone"}")
            }
        }
    }

    // ---- 2. A preview made anew ---------------------------------------------------------------------------------------

    /** The owner is asked about photos deleted for good on the other phone. The grid makes the preview of one anew meanwhile, and the owner says "Delete". */
    @Test
    fun aPreviewMadeWhileTheOwnerIsAskedUndoesNoDelete() = inAll(switch) { cloud ->
        new().use { a ->
            val ids = List(8) { a.add("IMG_$it.jpg").id }
            a.sync()
            join().use { b ->
                b.sync("B", cloud); a.sync()
                a.deleteForGood(ids.take(4))
                a.sync(); b.sync("B", cloud)
                assertEquals(ids.take(4).toSet(), b.asked())
                b.setThumbnail(ids[0], TestVaultsV2.content(320))
                b.sync("B", cloud); a.sync()
                assertFalse(a.has(ids[0]), "back before the answer")
                b.decideHeldDeletes(keep = false, nowMs = ms)
                repeat(2) { b.sync("B", cloud); a.sync() }
                for (v in listOf(a, b)) assertEquals(ids.drop(4).toSet(), v.manifest.items.map { it.id }.toSet())
            }
        }
    }

    /** No question: one photo is deleted for good on one phone, and the other makes its preview anew before it hears of that. */
    @Test
    fun aPreviewMadeBeforeADeleteIsHeardUndoesNoDelete() = inAll(switch) { cloud ->
        new().use { a ->
            val ids = List(8) { a.add("IMG_$it.jpg").id }
            a.sync()
            join().use { b ->
                b.sync("B", cloud); a.sync()
                a.deleteForGood(ids[0])
                a.sync()
                b.setThumbnail(ids[0], TestVaultsV2.content(320))
                repeat(2) { b.sync("B", cloud); a.sync() }
                for (v in listOf(a, b)) assertFalse(v.has(ids[0]))
            }
        }
    }

    // ---- 3. A smaller copy as a second photo ------------------------------------------------------------------------------

    private enum class Copy { UNTOUCHED, PREVIEW, BINNED, GONE }

    /** The phone held only the smaller copies, and its index is lost. The repair makes an item of each copy. */
    @Test
    fun aSmallerCopyIsNoSecondPhotoAfterALostIndex() = inAll(switch.flatMap { c -> Copy.entries.flatMap { w -> listOf(PhotoQuality.ORIGINAL, PhotoQuality.SAVER).flatMap { q -> switch.map { listOf(c, w, q, it) } } } }) { (c, w, q, k) ->
        val cloud = c as Boolean
        val what = w as Copy
        val quality = q as PhotoQuality
        val keep = k as Boolean
        new().use { a ->
            a.setDriveQuality(PhotoQuality.SAVER, ms)
            val ids = List(8) { a.add("IMG_$it.jpg").id }
            a.sync(copies = true)
            val disk = MemoryFileSystem()
            val copies = join(disk).use { b ->
                b.sync("B", cloud, copies = true); a.sync(copies = true)
                assertTrue(ids.none { b.isHere(it) }, "only the copies are here")
                ids.map { b.manifest.sync!!.meta.item(it)!!.driveCopy!!.id }
            }
            if (what == Copy.BINNED) a.moveToRecentlyDeleted(ids.take(1), ms)
            if (what == Copy.GONE) a.deleteForGood(ids[0])
            a.sync(copies = true)
            words(disk, cloud, indexLost = true).use { b ->
                assertEquals(copies.toSet(), b.manifest.items.map { it.id }.toSet())
                b.attachToSet(drive, setId, now, quality)
                if (what == Copy.PREVIEW) b.setThumbnail(copies[0], TestVaultsV2.content(320))
                repeat(2) { b.sync("B", cloud, copies = true); a.sync(copies = true) }
                for (v in listOf(a, b)) assertEquals(emptyList(), v.manifest.items.filter { it.id in copies }.map { copies.indexOf(it.id) }, "second photos on ${if (v === a) "the other phone" else "this phone"}")
                assertTrue(ids.drop(1).all { a.has(it) && b.has(it) })
                if (what == Copy.BINNED || what == Copy.GONE) {
                    // The owner is asked about it, as about every photo the repair found, and sees it with its name.
                    assertEquals(setOf(ids[0]), b.asked())
                    assertEquals(listOf<Any?>("IMG_0.jpg", 0L, 700L), b.manifest.items.single { it.id == ids[0] }.let { i -> listOf<Any?>(i.originalName, i.deletedAt, b.manifest.sync!!.meta.item(i.id)!!.driveCopy!!.plaintextSize) })
                    assertTrue(b.isHere(copies[0]))
                    b.decideHeldDeletes(keep, nowMs = ms)
                    repeat(2) { b.sync("B", cloud, copies = true); a.sync(copies = true) }
                    for (v in listOf(a, b)) {
                        assertEquals(if (keep) 0L else if (what == Copy.GONE) null else 1L, v.manifest.items.singleOrNull { it.id == ids[0] }?.deletedAt?.coerceAtMost(1), "keep $keep")
                        assertTrue(v.manifest.items.none { it.id in copies })
                        if (keep) assertTrue(v.isHere(copies[0]) || v.isHere(ids[0]), "it opens")
                    }
                    assertEquals(keep || what == Copy.BINNED, b.isHere(copies[0]))
                }
            }
        }
    }

    /** The original and its smaller copy were both here when the index was lost, and the photo was deleted on the other phone meanwhile. */
    @Test
    fun afterKeepAPhotoShowsOnce() = inAll(switch.flatMap { c -> switch.map { c to it } }) { (cloud, forGood) ->
        new().use { a ->
            a.setDriveQuality(PhotoQuality.SAVER, ms)
            repeat(6) { a.add("IMG_$it.jpg") }
            a.sync(copies = true)
            val disk = MemoryFileSystem()
            val (id, copy) = join(disk).use { b ->
                b.sync("B", cloud, copies = true)
                val id = b.add("OWN.jpg").id
                b.goesOnFrom(null)
                b.makeDriveCopies(maker, now)
                val copy = b.manifest.sync!!.meta.item(id)!!.driveCopy!!.id
                b.sendsLocked(disk)
                assertTrue(b.isHere(id) && b.isHere(copy))
                id to copy
            }
            a.sync(copies = true)
            assertTrue(a.has(id))
            if (forGood) a.deleteForGood(id) else a.moveToRecentlyDeleted(listOf(id), ms)
            a.sync(copies = true)
            words(disk, cloud, indexLost = true).use { b ->
                b.attachToSet(drive, setId, now)
                repeat(2) { b.sync("B", cloud, copies = true); a.sync(copies = true) }
                assertEquals(setOf(id), b.asked())
                b.decideHeldDeletes(keep = true, nowMs = ms)
                repeat(2) { b.sync("B", cloud, copies = true); a.sync(copies = true) }
                for (v in listOf(a, b)) { assertTrue(v.has(id)); assertFalse(v.has(copy), "twice on ${if (v === a) "the other phone" else "this phone"}") }
            }
        }
    }

    // ---- 4. Photos from before Drive was on -----------------------------------------------------------------------------------

    /** They have no clock. The phone that lost its index is on another account first, and one that still knows them follows it there. */
    @Test
    fun photosFromBeforeDriveKeepTheirNamesOnAnotherAccount() = inAll(switch.flatMap { c -> PhotoQuality.entries.flatMap { q -> switch.map { Triple(c, q, it) } } }) { (cloud, quality, copies) ->
        new(attach = false).use { a ->
            val ids = List(6) { a.add("IMG_$it.jpg").id }
            a.addToAlbum(a.createAlbum("Holiday", ms).id, ids.take(2))
            a.moveToRecentlyDeleted(ids.takeLast(1), ms)
            a.attachToSet(drive, setId, now)
            a.sync()
            val was = a.manifest.items.associate { it.id to told(it) }
            val disk = MemoryFileSystem()
            join(disk).use { it.sync("B", cloud); a.sync() }
            words(disk, cloud, indexLost = true).use { b ->
                val other = TestDrive()
                b.attachToSet(other, setId, now, quality)
                repeat(2) { b.sync("B", cloud, copies, other, OTHER) }
                b.setThumbnail(ids[3], TestVaultsV2.content(330))
                a.forgetWhatDriveHolds()
                repeat(2) { a.sync("A", cloud, copies, other, OTHER); b.sync("B", cloud, copies, other, OTHER) }
                // What was in Recently deleted has a delete that this phone cannot know the answer to.
                assertEquals(setOf(ids.last()), b.asked())
                assertAsBefore(was - ids.last(), a.only(ids.dropLast(1)), b.only(ids.dropLast(1)))
                assertEquals(was[ids.last()], told(a.manifest.items.single { it.id == ids.last() }), "still in Recently deleted")
                b.decideHeldDeletes(keep = false, nowMs = ms)
                repeat(2) { a.sync("A", cloud, copies, other, OTHER); b.sync("B", cloud, copies, other, OTHER) }
                assertAsBefore(was, a.manifest.items, b.manifest.items)
            }
        }
    }

    /** The same on one account, where the other phone's snapshot cannot be read at the first sync after the repair. */
    @Test
    fun photosFromBeforeDriveKeepTheirNamesWhenARecordIsDamaged() = inAll(switch.flatMap { c -> PhotoQuality.entries.flatMap { q -> switch.map { Triple(c, q, it) } } }) { (cloud, quality, copies) ->
        new(attach = false).use { a ->
            val ids = List(6) { a.add("IMG_$it.jpg").id }
            a.addToAlbum(a.createAlbum("Holiday", ms).id, ids.take(2))
            a.moveToRecentlyDeleted(ids.takeLast(1), ms)
            a.attachToSet(drive, setId, now)
            a.sync()
            val was = a.manifest.items.associate { it.id to told(it) }
            val disk = MemoryFileSystem()
            val old = join(disk).use { it.sync("B", cloud); a.sync(); it.me }
            words(disk, cloud, indexLost = true).use { b ->
                val good = drive.files.toMap()
                for (snap in listOf(SyncNames.snap(a.me), SyncNames.snap(old))) drive.files[snap] = ByteArray(good.getValue(snap).size)
                b.attachToSet(drive, setId, now, quality)
                b.sync("B", cloud, copies)
                b.setThumbnail(ids[2], TestVaultsV2.content(320))
                for (snap in listOf(SyncNames.snap(a.me), SyncNames.snap(old))) drive.files[snap] = good.getValue(snap)
                repeat(2) { a.sync("A", cloud, copies); b.sync("B", cloud, copies) }
                // What was in Recently deleted has a delete that this phone cannot know the answer to.
                assertEquals(setOf(ids.last()), b.asked())
                assertAsBefore(was - ids.last(), a.only(ids.dropLast(1)), b.only(ids.dropLast(1)))
                assertEquals(was[ids.last()], told(a.manifest.items.single { it.id == ids.last() }), "still in Recently deleted")
                b.decideHeldDeletes(keep = false, nowMs = ms)
                repeat(2) { a.sync("A", cloud, copies); b.sync("B", cloud, copies) }
                assertAsBefore(was, a.manifest.items, b.manifest.items)
            }
        }
    }

    /** §26.8: the entry a repair made gives way in whatever order the phones hear of it, and every phone ends with the same. */
    @Test
    fun aBlankEntryGivesWayInEveryOrder() {
        val id = ObjectId.random()
        val album = Album(ObjectId.random(), "Holiday", 1, null)
        val copy = DriveCopy(ObjectId.random(), 3, 700, 2048, 1536)
        fun entry(item: ItemV2, clock: Long, driveCopy: DriveCopy? = null, vararg more: FieldClock) =
            SyncSnapshot(ManifestV2(1, listOf(item), listOf(album)), SyncMeta(items = listOf(ItemMeta(id, (if (clock > 0) listOf(FieldClock(ItemFields.ID, clock)) else emptyList()) + more, driveCopy = driveCopy))))
        val at = Hlc.of(ms)
        for (deletedAt in listOf(0L, ms)) {
            val real = ItemV2(id, ObjectId.random(), ItemV2.MEDIA_PHOTO, "image/jpeg", 2_000, 5, 6, 4000, 3000, albumIds = listOf(album.id), originalName = "IMG.jpg", deletedAt = deletedAt)
            fun blank(added: Long) = ItemV2(id, ObjectId.random(), ItemV2.MEDIA_PHOTO, "image/jpeg", 2_000, 0, added)
            val said = listOf(
                entry(real, 0), entry(blank(ms + 1), 0), entry(blank(ms + 2), 1, copy),
                entry(blank(ms + 3).copy(caption = "the lake"), 2, null, FieldClock(ItemFields.CAPTION, at)),
            )
            val ends = permutations(said.indices.toList()).map { order ->
                var here = SyncShared(emptyList(), listOf(album), null, SyncMeta())
                for (n in order) here = SyncMerge.applySnapshot(here, said[n], ms + 5, guard = false).shared
                here
            } + SyncMerge.applyAll(SyncShared(emptyList(), listOf(album), null, SyncMeta()), said, emptyList(), ms + 5, guard = false).shared
            val each = ends.map { e -> told(e.items.single()) + e.meta.item(id) }.toSet()
            assertEquals(1, each.size, "$deletedAt: ${each.joinToString("\n")}")
            assertEquals(told(real.copy(caption = "the lake")), told(ends[0].items.single()))
        }
    }

    /** A phone with an older app has no such rule: a whole entry of a photo that a repair found would blank its name there. So a new preview says only that. */
    @Test
    fun aNewPreviewOfABlankEntrySaysNothingElse() {
        val blank = ItemV2(ObjectId.random(), ObjectId.random(), ItemV2.MEDIA_PHOTO, "image/jpeg", 2_000, 0, ms)
        for (clock in listOf(0L, 1L)) {
            val meta = SyncMeta(items = listOf(ItemMeta(blank.id, if (clock > 0) listOf(FieldClock(ItemFields.ID, clock)) else emptyList())))
            val op = SyncMerge.record(SyncShared(listOf(blank), emptyList(), null, meta), listOf(blank.copy(thumbId = ObjectId.random())), emptyList(), null, Hlc.of(ms), ms).ops.single()
            assertEquals(listOf<Any>(SyncOp.SET_FIELDS, listOf(ItemFields.THUMB_ID), clock + 1), listOf<Any>(op.kind, op.fields, op.clock))
        }
    }

    private fun permutations(of: List<Int>): List<List<Int>> = if (of.isEmpty()) listOf(emptyList()) else of.flatMap { x -> permutations(of - x).map { listOf(x) + it } }

    // ---- 5. "Keep" at High or Saver ----------------------------------------------------------------------------------------------

    /** The originals went up before the quality was changed, and are deleted for good on one phone. The other was just unlocked: it does not know what Drive holds. [locked]: it locks after "Keep", and the job sends what is ready. */
    @Test
    fun keepLeavesTheOriginalOnDrive() = inAll(switch.flatMap { c -> listOf(PhotoQuality.HIGH, PhotoQuality.SAVER).flatMap { q -> switch.map { Triple(c, q, it) } } }) { (cloud, quality, locked) ->
        small = 128L * 1024
        new().use { a ->
            val ids = List(8) { a.add("IMG_$it.jpg").id }
            a.sync(copies = true)
            val disk = MemoryFileSystem()
            join(disk).use { b ->
                b.sync("B", cloud, copies = true); a.sync(copies = true)
                a.setDriveQuality(quality, ms)
                a.deleteForGood(ids.take(4))
                a.sync(copies = true); b.sync("B", cloud, copies = true)
                assertEquals(ids.take(4).toSet(), b.asked())
            }
            TestVaultsV2.open(disk).use { b ->
                b.syncClock = now
                b.goesOnFrom(null)
                b.decideHeldDeletes(keep = true, nowMs = ms)
                b.makeDriveCopies(maker, now)
                if (locked) b.sendsLocked(disk, mayBeNothing = true)
                repeat(3) { b.sync("B", cloud, copies = true); a.sync(copies = true) }
                assertTrue(ids.all { a.has(it) && b.has(it) })
                join(name = "C").use { c -> assertEquals(emptyList(), ids.filter { !c.isHere(it) }.map { ids.indexOf(it) }, "a new phone gets the smaller picture") }
                assertEquals(emptyList(), ids.filter { SyncNames.blob(it) !in drive.files }.map { ids.indexOf(it) }, "their originals left Drive")
                assertEquals(emptyList(), ids.filter { a.manifest.sync!!.meta.item(it)?.driveCopy != null }.map { ids.indexOf(it) }, "the smaller copy is named")
            }
        }
    }

    // ---- 6. A damaged record ----------------------------------------------------------------------------------------------------------

    private enum class Bad { LOG, SNAP }

    /** After a lost index the owner is asked about every delete, but the record that has it cannot be read at the first sync. [third]: another phone's records can. */
    @Test
    fun aDeleteInADamagedRecordIsAskedAboutToo() = inAll(switch.flatMap { c -> Bad.entries.flatMap { w -> switch.map { Triple(c, w, it) } } }) { (cloud, what, third) ->
        new().use { a ->
            val ids = List(16) { a.add("IMG_$it.jpg").id }
            a.sync()
            val c = if (third) join(name = "C").also { it.sync("C") } else null
            val disk = MemoryFileSystem()
            join(disk).use { it.sync("B", cloud); a.sync() }
            if (what == Bad.SNAP) { a.deleteForGood(ids[0]); a.forgetWhatDriveHolds(); a.sync() } else { a.deleteForGood(ids[0]); a.sync() }
            val bad = if (what == Bad.SNAP) SyncNames.snap(a.me) else drive.files.keys.last { it.startsWith(SyncNames.log(a.me, 1).substringBeforeLast('/')) }
            val good = drive.files.getValue(bad)
            drive.files[bad] = ByteArray(good.size)
            words(disk, cloud, indexLost = true).use { b ->
                b.attachToSet(drive, setId, now)
                b.sync("B", cloud)
                assertTrue(b.manifest.sync!!.asksFirst)
            }
            // The app was closed in between.
            TestVaultsV2.open(disk).use { b ->
                assertTrue(b.manifest.sync!!.asksFirst && b.manifest.sync!!.seen.none { it.deviceId == b.me })
                drive.files[bad] = good
                repeat(2) { b.sync("B", cloud); a.sync() }
                assertTrue(b.has(ids[0]) && ids[0] in b.asked(), "deleted without a question")
                b.decideHeldDeletes(keep = false, nowMs = ms)
                a.deleteForGood(ids[1])
                repeat(2) { a.sync(); b.sync("B", cloud) }
                for (v in listOf(a, b)) assertEquals(ids.drop(2).toSet(), v.manifest.items.map { it.id }.toSet(), "from then on a small delete goes through as ever")
                assertEquals(emptySet(), b.asked())
            }
            c?.close()
        }
    }

    // ---- 7. Seed 268131770 -------------------------------------------------------------------------------------------------------------

    /** What the owner answers in [aPhotoOfARemovedPhoneShowsOnEveryPhone] when P2 comes back to the account where P1 still is (§26.7). */
    private var keepsItRemoved = true

    @Test
    fun aPhotoOfARemovedPhoneShowsOnEveryPhoneAfterShare() { keepsItRemoved = false; aPhotoOfARemovedPhoneShowsOnEveryPhone() }

    /**
     * P1 adds a photo and P0 hears of it. P1 goes to another account, where the photo is in no record (it was freed to the first account, or still waits for its smaller copy),
     * and numbers more changes there than P0 knows of. P2, who joined there, removes it. Back on the first account P1 puts a snapshot there that does not count any more, in place of its older records.
     * [locked]: the job sent something of P0 just before it hears of the removal.
     */
    @Test
    fun aPhotoOfARemovedPhoneShowsOnEveryPhone() = inAll(switch.flatMap { c -> switch.flatMap { f -> switch.map { Triple(c, f, it) } } }) { (cloud, freed, locked) ->
        val other = TestDrive()
        val disk0 = MemoryFileSystem()
        new(fs = disk0).use { p0 ->
            repeat(3) { p0.add("IMG_$it.jpg") }
            p0.sync("P0", cloud)
            val disk = MemoryFileSystem()
            join(disk, name = "P1").use { p1 ->
                p1.sync("P1", cloud); p0.sync("P0", cloud)
                val x = p1.add("X.jpg").id
                p1.sync("P1", cloud); p0.sync("P0", cloud)
                assertTrue(p0.has(x))
                if (freed) assertEquals(setOf(x), p1.freed(drive, HOME, listOf(x), device("P1"), now))
                p1.forgetWhatDriveHolds()
                if (!freed) {
                    // The phone is full, so no smaller copy can be made, and its photos wait.
                    p1.setDriveQuality(PhotoQuality.SAVER, ms)
                    disk.usable = 0
                }
                repeat(2) { p1.setCaption(p1.manifest.items[0].id, "c$it"); p1.sync("P1", cloud, copies = true, on = other, account = OTHER) }
                join(name = "P2", on = other).use { p2 ->
                    p2.sync("P2", cloud, on = other, account = OTHER)
                    assertFalse(p2.has(x), "in no record there")
                    p2.removeSyncDevice(other, p1.me, p2.manifest.sync!!.seenFrom(p1.me), now)
                    p1.forgetWhatDriveHolds()
                    p1.sync("P1", cloud)
                    p2.forgetWhatDriveHolds()
                    p2.sync("P2", cloud)
                    if (keepsItRemoved) assertTrue(p2.keepRemovedHere(drive, p1.me, now)) else assertTrue(p2.shareWithRemoved(p1.me))
                    // The job has just sent a record under the number that this phone counts next.
                    if (locked) { p0.setCaption(p0.manifest.items[1].id, "the lake"); p0.sendsLocked(disk0) }
                    repeat(3) { p2.sync("P2", cloud); p0.sync("P0", cloud); p1.sync("P1", cloud) }
                    assertTrue(p0.has(x))
                    assertTrue(p2.has(x), "P0 shows it and P2 does not")
                }
            }
        }
    }

    /**
     * A removes B right after the job, with the app locked, sent a record under the number that A counts next. A must still write all it knows whole: only A heard of X
     * from B, and B's own records no longer tell it to C (§26.7).
     */
    @Test
    fun aRemovalRightAfterAJobIsToldWhole() = removalToldWhole(job = true)

    @Test
    fun aRemovalWithNoJobBeforeItIsToldWhole() = removalToldWhole(job = false)

    private fun removalToldWhole(job: Boolean) = inAll(switch) { cloud ->
        val diskA = MemoryFileSystem()
        new(fs = diskA).use { a ->
            repeat(3) { a.add("IMG_$it.jpg") }
            a.sync("A", cloud)
            join(name = "B").use { b ->
                join(name = "C").use { c ->
                    repeat(2) { a.sync("A", cloud); b.sync("B", cloud); c.sync("C", cloud) }
                    val x = b.add("X.jpg").id
                    b.sync("B", cloud); a.sync("A", cloud)
                    assertTrue(a.has(x)); assertFalse(c.has(x))
                    val after = a.manifest.sync!!.seenFrom(b.me)
                    fun older() = drive.files.keys.mapNotNull { SyncNames.parse(it) as? SyncNames.Log }.any { it.device == b.me && it.n <= after }
                    var n = 0
                    while (older()) { check(n++ < 200); b.setCaption(b.manifest.items[0].id, "c$n"); b.sync("B", cloud) }
                    if (job) { a.setCaption(a.manifest.items[1].id, "the lake"); a.sendsLocked(diskA) }
                    a.removeSyncDevice(drive, b.me, after, now)
                    repeat(2) { a.sync("A", cloud); c.sync("C", cloud) }
                    assertTrue(a.has(x))
                    assertTrue(c.has(x), "A shows it and C does not")
                }
            }
        }
    }

    /**
     * A comes to an account where it never was, and cannot read the record in which C deleted X. It asks about every delete at its first merge there; once the record can be
     * read, A is no longer new there, and must ask all the same (§26.8).
     */
    @Test
    fun aDeleteInARecordThatCouldNotBeReadIsAskedAboutOnANewAccountToo() = inAll(switch) { cloud ->
        val other = TestDrive()
        new().use { a ->
            val ids = List(8) { a.add("IMG_$it.jpg").id }
            a.sync("A", cloud)
            join(name = "C").use { c ->
                c.sync("C", cloud); a.sync("A", cloud)
                c.forgetWhatDriveHolds()
                c.sync("C", cloud, on = other, account = OTHER)
                val x = ids[0]
                val was = other.files.keys.toSet()
                c.deleteForGood(listOf(x))
                c.sync("C", cloud, on = other, account = OTHER)
                val log = (other.files.keys - was).single { "/log/" in it }
                val good = other.files.getValue(log)
                other.files[log] = good.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
                a.forgetWhatDriveHolds()
                assertIs<VaultSyncOutcome.Synced>(a.sync("A", cloud, on = other, account = OTHER))
                assertTrue(a.has(x) && a.asked().isEmpty())
                other.files[log] = good
                a.sync("A", cloud, on = other, account = OTHER)
                assertTrue(a.has(x), "X went from A and nobody was asked")
                assertEquals(setOf(x), a.asked())
                a.decideHeldDeletes(keep = true, ms)
                repeat(2) { a.sync("A", cloud, on = other, account = OTHER); c.sync("C", cloud, on = other, account = OTHER) }
                assertTrue(a.has(x) && c.has(x), "kept on both")
                assertFalse(a.manifest.sync!!.asksFirst)
                c.deleteForGood(listOf(ids[1])); c.sync("C", cloud, on = other, account = OTHER)
                a.sync("A", cloud, on = other, account = OTHER)
                assertFalse(a.has(ids[1]), "a later one goes through as ever")
            }
        }
    }

    private companion object {
        val TOLD = listOf("name", "caption", "taken", "added", "width", "deleted", "preview", "albums")
        const val HOME = "a@example.com"
        const val OTHER = "b@example.com"
    }
}
