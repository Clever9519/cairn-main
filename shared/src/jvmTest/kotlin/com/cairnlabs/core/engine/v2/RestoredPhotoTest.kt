package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.edit.EditedPhoto
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.ItemFields
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartState
import com.cairnlabs.core.format.v2.SyncChange
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.format.v2.SyncOp
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.smart.face.FACE_MODEL_ID
import com.cairnlabs.core.smart.face.FaceData
import com.cairnlabs.core.smart.face.FoundFace
import com.cairnlabs.core.sync.Hlc
import com.cairnlabs.core.sync.LocalRecord
import com.cairnlabs.core.sync.SyncMerge
import com.cairnlabs.core.sync.SyncNames
import com.cairnlabs.core.sync.SyncShared
import com.cairnlabs.core.sync.looksFound
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * §26.8: a photo that the owner restored on one phone leaves Recently deleted on every phone, and emptying Recently deleted on another phone, by hand or by itself, takes it
 * from none, also when that phone has not heard of the restore (seed 581086708). Every test runs with the switch for cloud items off and on.
 */
class RestoredPhotoTest {

    private var drive = TestDrive()
    private val setId = ObjectId.of(ByteArray(16) { (it + 50).toByte() })
    private var ms = 1_765_000_000_000L
    private val now = { ms }
    private var seeds = 1
    private var maker = PhotoJpegMaker { _, item, _, _, _ -> EditedPhoto(TestVaultsV2.content(150, item.id.toByteArray()[0].toInt()), null, 2048, 1536) }

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private inner class Phone(val name: String, val cloud: Boolean) {
        val disk = MemoryFileSystem()
        lateinit var v: UnlockedVaultV2
        var place = HOME
        val device = SyncDevice(name, SyncDevice.ANDROID, 0, 0)

        fun sync() {
            ms += 1000
            assertIs<VaultSyncOutcome.Synced>(v.syncWithSet(drive, device, now, maker, place = place, cloudItems = cloud, smallFiles = 0L), name)
        }

        fun add(): ObjectId = v.addItem(
            NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, width = 4000, height = 3000, originalName = "IMG.jpg"),
            TestVaultsV2.source(TestVaultsV2.content(2_000, seeds++).also { byteArrayOf(-1, 0xD8.toByte(), -1, 0xE0.toByte()).copyInto(it) }), TestVaultsV2.content(300),
        ).id

        fun joins(): Phone {
            ms += 1000
            v = TestVaultsV2.phrase().use { p ->
                assertNotNull(JoinSource.fromKeys(drive, setId, p)).use { source ->
                    VaultStoreV2(disk).joinFromSet(drive, source, p, TestVaultsV2.pin, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, device, replace = false, now = now).first
                }
            }
            v.syncClock = now
            return this
        }

        /** The index cannot be read any more: "Forgot PIN" with the 12 words finds the files again, without their names and dates. */
        fun losesItsIndex() {
            val area = v.area
            v.lock()
            disk.writeDurably("vault/index", disk.readBytes("vault/index").also { b ->
                val record = IndexFileV2.parse(b).recordLength
                for (i in 0 until 200) b[16 + area * record + i] = (b[16 + area * record + i].toInt() xor 0x55).toByte()
            })
            val r = TestVaultsV2.phrase().use { words -> VaultStoreV2(disk).repairWithPhrase(words, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = false, cloudItems = cloud) }
            assertTrue(r.rebuiltIndex)
            v = r.vault.also { it.syncClock = now }
        }

        fun bins(id: ObjectId) { ms += 1000; v.moveToRecentlyDeleted(listOf(id), ms) }
        fun restores(id: ObjectId) { ms += 1000; v.restore(listOf(id)) }
        /** "Empty" in Recently deleted, or its 30 days, which wait 60 days more for a phone that has not synced. */
        fun empties(id: ObjectId, byItself: Boolean) {
            assertTrue(isBinned(id), "$name has it in Recently deleted")
            if (byItself) { ms += 91 * DAY_MS; assertEquals(1, v.purgeExpired(ms)) } else { ms += 1000; v.deleteForGood(id) }
            assertFalse(has(id))
        }

        /** The owner picks "Saver". A photo that is on Drive as it is stays so there; on another account each gets its smaller copy, whose name is told with the photo whole. */
        fun makesSmallerCopies() {
            assertTrue(v.setDriveQuality(PhotoQuality.SAVER, ms))
            visitsAnotherAccount()
            assertTrue(v.manifest.items.all { v.manifest.sync!!.meta.item(it.id)?.driveCopy != null })
        }

        /** Another Google account and back. Its file is not there, so each photo is said anew, whole. */
        fun visitsAnotherAccount() {
            val home = drive
            v.forgetWhatDriveHolds()
            drive = TestDrive(); place = "b@example.com"
            sync()
            v.forgetWhatDriveHolds()
            drive = home; place = HOME
        }

        fun has(id: ObjectId) = v.manifest.items.any { it.id == id }
        fun shows(id: ObjectId) = v.manifest.items.any { it.id == id && it.deletedAt == 0L }
        fun isBinned(id: ObjectId) = v.manifest.items.any { it.id == id && it.deletedAt != 0L }
        /** The file is here, or on the list and on Drive. */
        fun canOpen(id: ObjectId) = v.hasContainer(id) || v.manifest.backupOnly.any { h -> h.items.any { it.id == id && SyncNames.blob(it.copy?.id ?: id) in drive.files } }
        /** The whole entry again at a fresh clock, as when its file goes up once more, with the date that this phone knows. */
        fun saysWhole(id: ObjectId) = v.change {
            ms += 1000
            v.commitIndex(LocalRecord.putAgain(v.manifest, setOf(id), ms) { null }.let { it.copy(generation = it.generation + 1) }, recordSync = false)
        }
    }

    /** "Empty" by hand as the app did it before this rule: at a fresh clock, whatever the phone has heard. */
    private fun Phone.emptiesAsAnOlderApp(id: ObjectId) = v.change {
        ms += 1000
        val m = v.manifest
        val s = m.sync!!
        val purge = SyncOp.purge(id, Hlc.next(s.clock, ms))
        val after = SyncMerge.applyChange(SyncShared(m.items, m.albums, m.areaSettings, s.meta), SyncChange(listOf(purge)), ms, guard = false).shared
        val sync = s.copy(clock = purge.clock, meta = after.meta, pending = SyncChange(s.pending?.ops.orEmpty() + purge))
        v.commitIndex(m.copy(generation = m.generation + 1, items = after.items, sync = sync), recordSync = false)
    }

    private fun begins(cloud: Boolean): Phone = Phone("A", cloud).apply {
        v = TestVaultsV2.create(disk).also { it.syncClock = now; it.attachToSet(drive, setId, now) }
        repeat(8) { add() }
        sync()
    }

    /** A, B and C share a set. A put X into Recently deleted, and all know. */
    private fun binnedOnAll(cloud: Boolean): Pair<List<Phone>, ObjectId> {
        val a = begins(cloud)
        val phones = listOf(a, Phone("B", cloud).joins(), Phone("C", cloud).joins())
        repeat(2) { for (p in phones) p.sync() }
        val x = a.v.manifest.items[0].id
        a.bins(x)
        for (p in phones) p.sync()
        for (p in phones) assertTrue(p.isBinned(x))
        return phones to x
    }

    /**
     * The seed: A lost its index and found X again, put it into Recently deleted, and all know. It restored X, and before another phone heard of that the backup was deleted and
     * begun anew. X still waited for its smaller copy then, so its entry goes up by itself, below every other clock.
     */
    private fun restoredWhereTheBackupBeganAnew(cloud: Boolean): Pair<List<Phone>, ObjectId> {
        val a = Phone("A", cloud)
        a.v = TestVaultsV2.create(a.disk).also { it.syncClock = now }
        repeat(8) { a.add() }
        a.losesItsIndex()
        a.v.attachToSet(drive, setId, now)
        a.sync()
        val phones = listOf(a, Phone("B", cloud).joins(), Phone("C", cloud).joins())
        repeat(2) { for (p in phones) p.sync() }
        val x = a.v.manifest.items[0].also { assertTrue(it.looksFound) }.id
        a.bins(x)
        for (p in phones) p.sync()
        for (p in phones) assertTrue(p.isBinned(x))
        a.restores(x); a.sync()
        drive.files.clear()
        ms += 1000
        assertTrue(a.v.setDriveQuality(PhotoQuality.SAVER, ms))
        a.sync()
        return phones to x
    }

    private fun inBothWorlds(test: (cloud: Boolean) -> Unit) {
        val failed = listOf(false, true).mapNotNull { cloud ->
            drive = TestDrive()
            runCatching { test(cloud) }.exceptionOrNull()?.let { "CLOUD_ITEMS ${if (cloud) "ON" else "OFF"}: ${it.stackTraceToString().lines().take(12).joinToString("\n")}" }
        }
        if (failed.isNotEmpty()) throw AssertionError(failed.joinToString("\n"))
    }

    private fun shownOnAll(phones: List<Phone>, x: ObjectId) {
        repeat(3) { for (p in phones) p.sync() }
        for (p in phones) assertTrue(p.shows(x) && p.canOpen(x), "${p.name}: has it ${p.has(x)}, in Recently deleted ${p.isBinned(x)}, its file ${p.canOpen(x)}")
        ms += 100 * DAY_MS
        repeat(2) { for (p in phones) { p.sync(); p.v.purgeExpired(ms) } }
        for (p in phones) assertTrue(p.shows(x) && p.canOpen(x), "${p.name}, later")
    }

    /** From every phone and from Drive, with nothing left that would bring it back, and no entry of anything without its file. */
    private fun goneFromAll(phones: List<Phone>, x: ObjectId) {
        for (p in phones) {
            assertFalse(p.has(x), "${p.name} has it")
            assertNotNull(p.v.manifest.sync!!.meta.tombstone(x), p.name)
            assertTrue(p.v.manifest.sync!!.pending?.ops.orEmpty().none { it.targetItem == x && it.kind != SyncOp.PURGE }, "${p.name} still has something to say of it")
            assertTrue(p.v.manifest.backupOnly.none { h -> h.items.any { it.id == x } }, "${p.name} lists it")
            for (i in p.v.manifest.items) assertTrue(p.canOpen(i.id), "${p.name} has an entry without a file")
        }
        // A phone that lost its list has joined anew, and its old place in the set never says that it read the delete: the file waits for that.
        if (drive.files.keys.count { SyncNames.parse(it) is SyncNames.Info } == phones.size) assertNull(drive.files[SyncNames.blob(x)])
    }

    // ---- the seed: the restore has to reach the others

    @Test
    fun aRestoreReachesTheOthersWhereTheBackupBeganAnew() = inBothWorlds { cloud ->
        val (phones, x) = restoredWhereTheBackupBeganAnew(cloud)
        shownOnAll(phones, x)
    }

    @Test
    fun whereTheBackupBeganAnewEmptyingByHandTakesItFromNone() = inBothWorlds { cloud ->
        val (phones, x) = restoredWhereTheBackupBeganAnew(cloud)
        phones[1].empties(x, byItself = false)
        shownOnAll(phones, x)
    }

    @Test
    fun whereTheBackupBeganAnewEmptyingByItselfTakesItFromNone() = inBothWorlds { cloud ->
        val (phones, x) = restoredWhereTheBackupBeganAnew(cloud)
        phones[1].empties(x, byItself = true)
        shownOnAll(phones, x)
    }

    // ---- any restore, and a phone that has not heard of it

    private fun emptiedBeforeItHeard(byItself: Boolean, thenFirst: Int) = inBothWorlds { cloud ->
        val (phones, x) = binnedOnAll(cloud)
        val (a, b) = phones
        a.restores(x); a.sync()
        b.empties(x, byItself)
        phones[thenFirst].sync()
        shownOnAll(phones, x)
    }

    @Test fun emptiedByHandBeforeItHeard() = emptiedBeforeItHeard(byItself = false, thenFirst = 1)
    @Test fun emptiedByItselfBeforeItHeard() = emptiedBeforeItHeard(byItself = true, thenFirst = 1)

    /** A third phone hears of the restore, and only then of the delete. */
    @Test fun emptiedByHandAndAThirdPhoneHeardOfTheRestore() = emptiedBeforeItHeard(byItself = false, thenFirst = 2)
    @Test fun emptiedByItselfAndAThirdPhoneHeardOfTheRestore() = emptiedBeforeItHeard(byItself = true, thenFirst = 2)

    /** A restored it with no internet. B's delete is on Drive and has gone from C too before A comes back. */
    private fun emptiedWhileTheRestoreWaits(byItself: Boolean, asOneList: Boolean, whole: Boolean) = inBothWorlds { cloud ->
        val (phones, x) = binnedOnAll(cloud)
        val (a, b, c) = phones
        a.restores(x)
        if (whole) { b.saysWhole(x); b.sync(); c.sync() }
        b.empties(x, byItself)
        if (asOneList) b.v.forgetWhatDriveHolds()
        b.sync(); c.sync(); b.sync()
        assertFalse(b.has(x) || c.has(x), "they cannot know")
        shownOnAll(phones, x)
    }

    @Test fun emptiedByHandWhileTheRestoreWaits() = emptiedWhileTheRestoreWaits(byItself = false, asOneList = false, whole = false)
    @Test fun emptiedByItselfWhileTheRestoreWaits() = emptiedWhileTheRestoreWaits(byItself = true, asOneList = false, whole = false)
    @Test fun emptiedByHandAndToldInOneListWhileTheRestoreWaits() = emptiedWhileTheRestoreWaits(byItself = false, asOneList = true, whole = false)

    /** B said the photo whole again after the restore, so its delete has the later clock. */
    @Test fun emptiedByHandAfterAWholeEntry() = emptiedWhileTheRestoreWaits(byItself = false, asOneList = false, whole = true)
    @Test fun emptiedByItselfAfterAWholeEntry() = emptiedWhileTheRestoreWaits(byItself = true, asOneList = false, whole = true)
    @Test fun emptiedByHandAfterAWholeEntryAndToldInOneList() = emptiedWhileTheRestoreWaits(byItself = false, asOneList = true, whole = true)

    /** The same where the restore is on Drive already, and B said the photo whole and emptied with no internet. */
    private fun emptiedAfterAWholeEntryThatWaits(byItself: Boolean, asOneList: Boolean) = inBothWorlds { cloud ->
        val (phones, x) = binnedOnAll(cloud)
        val (a, b) = phones
        a.restores(x); a.sync()
        b.saysWhole(x)
        b.empties(x, byItself)
        if (asOneList) b.v.forgetWhatDriveHolds()
        b.sync()
        shownOnAll(phones, x)
    }

    @Test fun emptiedByHandAfterAWholeEntryThatWaits() = emptiedAfterAWholeEntryThatWaits(byItself = false, asOneList = false)
    @Test fun emptiedByItselfAfterAWholeEntryThatWaits() = emptiedAfterAWholeEntryThatWaits(byItself = true, asOneList = false)
    @Test fun emptiedByHandAfterAWholeEntryThatWaitsAndToldInOneList() = emptiedAfterAWholeEntryThatWaits(byItself = false, asOneList = true)

    /** Emptied first and restored later, on a phone that had not heard. */
    @Test
    fun restoredAfterItWasEmptiedElsewhere() = inBothWorlds { cloud ->
        val (phones, x) = binnedOnAll(cloud)
        val (a, b) = phones
        b.empties(x, byItself = false); b.sync()
        a.restores(x)
        shownOnAll(phones, x)
    }

    // ---- what must still go

    @Test
    fun whatNobodyRestoredGoesFromAll() = inBothWorlds { cloud ->
        val (phones, x) = binnedOnAll(cloud)
        phones[1].empties(x, byItself = false)
        repeat(3) { for (p in phones) p.sync() }
        for (p in phones) assertFalse(p.has(x), p.name)
        assertNull(drive.files[SyncNames.blob(x)])
    }

    /** Restored, heard of, put into Recently deleted once more and emptied: that is the owner's last word. */
    @Test
    fun deletedOnceMoreAfterTheRestoreGoesFromAll() = inBothWorlds { cloud ->
        val (phones, x) = binnedOnAll(cloud)
        val (a, b) = phones
        a.restores(x); a.sync(); b.sync()
        assertTrue(b.shows(x))
        b.bins(x); b.empties(x, byItself = false)
        repeat(3) { for (p in listOf(b, a, phones[2])) p.sync() }
        for (p in phones) assertFalse(p.has(x), p.name)
        assertNull(drive.files[SyncNames.blob(x)])
    }

    // ---- whose change it was: only the owner's keeps or brings back what was deleted for good (Owner, 2026-12-28)

    /** B puts X into Recently deleted and empties that. Before A hears of any of it, [change] is made there. True if X is on every phone after that, false if on none. */
    private fun outlives(cloud: Boolean, byItself: Boolean, linked: Boolean = false, change: (a: Phone, x: ObjectId) -> Unit): Boolean {
        val a = begins(cloud)
        val phones = listOf(a, Phone("B", cloud).joins(), Phone("C", cloud).joins())
        repeat(2) { for (p in phones) p.sync() }
        val x = a.v.manifest.items[0].id
        if (linked) { a.v.setLinks(x, listOf(a.v.manifest.items[1].id)); for (p in phones) p.sync() }
        phones[1].bins(x); phones[1].empties(x, byItself); phones[1].sync()
        if (linked) phones[2].sync() // else two go at once from C, and it asks first
        ms += DAY_MS
        change(a, x)
        repeat(4) { for (p in phones) p.sync() }
        val has = phones.map { it.has(x) }.distinct()
        assertEquals(1, has.size, "the phones differ")
        if (has.single()) for (p in phones) assertTrue(p.canOpen(x), "${p.name} has no file for it") else goneFromAll(phones, x)
        return has.single()
    }

    private fun theAppsOwn(linked: Boolean = false, change: (a: Phone, x: ObjectId) -> Unit) = inBothWorlds { cloud ->
        for (byItself in listOf(false, true)) { drive = TestDrive(); assertFalse(outlives(cloud, byItself, linked, change), "brought back, by itself $byItself") }
    }

    private fun theOwners(byItself: Boolean = false, change: (a: Phone, x: ObjectId) -> Unit) = inBothWorlds { cloud -> assertTrue(outlives(cloud, byItself, change = change), "gone") }

    @Test fun aNewPreviewBringsNothingBack() = theAppsOwn { a, x -> a.v.setThumbnail(x, TestVaultsV2.content(300, 9)) }

    @Test fun aSmallerCopyBringsNothingBack() = theAppsOwn { a, x ->
        assertTrue(a.has(x))
        a.makesSmallerCopies()
    }

    /** The same with a copy as AVIF, which Saver makes where every phone reads it (§26.10.1). */
    @Test
    fun aSmallerCopyAsAvifBringsNothingBack() {
        val jpeg = maker
        maker = object : PhotoJpegMaker by jpeg {
            override fun avif(vault: UnlockedVaultV2, item: ItemV2, longEdge: Int?, avifQuality: Int) = EditedPhoto(TestVaultsV2.content(120, item.id.toByteArray()[0].toInt()), null, 2048, 1536)
        }
        theAppsOwn { a, x ->
            assertTrue(a.has(x))
            a.makesSmallerCopies()
            assertEquals(DriveCopy.AVIF, a.v.manifest.sync!!.meta.item(x)?.driveCopy?.format)
        }
    }

    // ---- Smart features: what they found, and the people and categories, are kept beside the photos and are no change of one (§26.8, §27)

    private val smartModels = mapOf(SmartShard.KIND_TEXT to "m1", SmartShard.KIND_COLOURS to "c1", SmartShard.KIND_IMAGE_VECTORS to "v1", SmartShard.KIND_FACES to FACE_MODEL_ID)

    private fun Phone.turnsSmartOn() {
        v.knowSmartModels(smartModels)
        v.setTextReadingOn(true); v.setColoursOn(true); v.setPhotoSearchOn(true); v.setFacesOn(true)
    }

    /** All that Smart features can keep of [ids]: words, colours, what is in them, faces, a person with their face, added by hand and shown for it, and a category the same way. */
    private fun Phone.smartSaves(ids: List<ObjectId>) {
        val face = FaceData.encode(listOf(FoundFace(1000, 1000, 9000, 9000, 95, FaceData.normalise(FloatArray(512) { (it % 7) - 3f }))))
        for ((kind, model) in smartModels) v.addSmartEntries(kind, model, ids.map { SmartEntry(it, if (kind == SmartShard.KIND_FACES) face.copyOf() else ByteArray(12) { 1 }) })
        assertTrue(v.smartIndexed(SmartShard.KIND_FACES, FACE_MODEL_ID).containsAll(ids))
        v.setSmartPeople(listOf(SmartPerson("Ann", listOf(FaceAnchor(ids[0], 0)), also = ids.drop(1), thumb = ids[0]), SmartPerson("Bo", ids.drop(1).map { FaceAnchor(it, 0) }, notFaces = listOf(FaceAnchor(ids[0], 0)))))
        v.setSmartCategories(listOf(SmartCategory("Dogs", "a dog", added = ids, thumb = ids[0]), SmartCategory("Cats", "a cat", removed = ids)))
        assertTrue(v.smartPeople.size == 2 && v.smartCategories.first().thumb == ids[0])
    }

    /** Neither the index of this phone nor what it says on Drive has anything of [x] in Smart features. */
    private fun Phone.smartKnowsNothingOf(x: ObjectId) {
        for ((kind, model) in smartModels) assertFalse(x in v.smartIndexed(kind, model), "$name: kind $kind")
        fun SmartState.names() = people.flatMap { p -> (p.anchors + p.notFaces).map { it.itemId } + p.also + listOfNotNull(p.thumb) } + categories.flatMap { it.added + it.removed + listOfNotNull(it.thumb) }
        assertFalse(x in v.manifest.smart!!.names(), "$name: a person or a category")
        val me = v.manifest.sync!!.deviceId
        val onDrive = DeviceRecordV1.openWords(drive.files.getValue(SyncNames.words(me)), v.keys.syncKey, v.vaultId, v.area, me).second
        assertFalse(x in onDrive.names(), "$name: on Drive")
        for (shard in onDrive.shards) assertFalse(x in v.smartShards.ids(v.manifest.smart!!.shards.single { it.id == shard.id }).orEmpty(), "$name: on Drive, kind ${shard.kind}")
    }

    /** A looks through its photos, and its owner names a person and sorts a category, with X in all of it, before A hears that X was deleted for good. */
    @Test fun smartResultsPeopleAndCategoriesBringNothingBack() = theAppsOwn { a, x ->
        val said = a.v.manifest.sync
        a.turnsSmartOn()
        a.smartSaves(listOf(x, a.v.manifest.items[1].id))
        assertEquals(said, a.v.manifest.sync, "none of it is a change that is sent")
        a.sync()
        a.smartKnowsNothingOf(x)
    }

    /** All three had it saved and sent, and two go on saving after the third deleted X. Nothing of X is left with any of them, nor on Drive. */
    @Test
    fun whatSmartFeaturesHadOfAPhotoGoesWithIt() = inBothWorlds { cloud ->
        for (byItself in listOf(false, true)) {
            drive = TestDrive()
            val a = begins(cloud)
            val phones = listOf(a, Phone("B", cloud).joins(), Phone("C", cloud).joins())
            repeat(2) { for (p in phones) p.sync() }
            val (x, y) = a.v.manifest.items.map { it.id }
            for (p in phones) { p.turnsSmartOn(); p.smartSaves(listOf(x, y)) }
            repeat(2) { for (p in phones) p.sync() }
            for (p in phones) assertTrue(p.has(x) && x in p.v.smartIndexed(SmartShard.KIND_TEXT, "m1"))
            val (_, b, c) = phones
            b.bins(x); b.empties(x, byItself); b.sync()
            b.smartKnowsNothingOf(x)
            ms += DAY_MS
            for (p in listOf(a, c)) p.smartSaves(listOf(x, y))
            a.v.setSmartPeople(a.v.smartPeople + SmartPerson("Cy", emptyList(), also = listOf(x)))
            a.v.setThumbnail(x, TestVaultsV2.content(300, 9))
            repeat(4) { for (p in phones) p.sync() }
            for (p in phones) {
                assertFalse(p.has(x), "${p.name}: brought back, by itself $byItself")
                assertTrue(p.has(y) && y in p.v.smartIndexed(SmartShard.KIND_TEXT, "m1"), "the other photo keeps what was found in it")
                p.smartKnowsNothingOf(x)
                assertTrue(p.v.smartPeople.none { it.name == "Cy" }, "a person with no photo left goes too")
            }
            goneFromAll(phones, x)
        }
    }

    /** With what A knew of the set gone too, and the photo found again as a loose file. */
    @Test fun aRepairBringsNothingBack() = theAppsOwn { a, _ ->
        a.losesItsIndex()
        assertTrue(a.v.manifest.items.all { it.looksFound })
        a.v.attachToSet(drive, setId, now)
        a.sync()
        ms += 1000
        // The owner is asked once about what a repair found, as before.
        a.v.decideHeldDeletes(keep = false, nowMs = ms)
    }

    /** Deleted for good here, but its file was left behind, as when the app was stopped just then. The index knows of the delete, so a repair does not take the file in. */
    @Test
    fun aRepairDoesNotTakeInWhatWasDeletedForGoodHere() = inBothWorlds { cloud ->
        val a = begins(cloud)
        val x = a.v.manifest.items[0].id
        val name = a.v.paths.blob(x)
        val file = a.disk.readBytes(name)
        a.bins(x); a.empties(x, byItself = false); a.sync()
        a.disk.writeDurably(name, file)
        a.v.lock()
        val r = TestVaultsV2.phrase().use { words -> VaultStoreV2(a.disk).repairWithPhrase(words, TestVaultsV2.pin, TestVaultsV2.hardware, now = ms, dropUnreadable = false, cloudItems = cloud) }
        assertFalse(r.rebuiltIndex)
        a.v = r.vault.also { it.syncClock = now }
        assertFalse(a.has(x))
        repeat(2) { a.sync() }
        assertFalse(a.has(x))
        assertNull(drive.files[SyncNames.blob(x)])
    }

    /**
     * Whose each field of a photo is that can change. What the app finds out by itself, as for smart search, is no field of a photo, so it cannot bring one back. A new
     * field fails here until it is sorted: if the app writes it, it belongs in [SyncMerge.APPS_OWN].
     */
    @Test
    fun everyFieldIsTheOwnersOrTheApps() {
        val owners = setOf(
            ItemFields.MIME_TYPE, ItemFields.CREATED_AT, ItemFields.ADDED_AT, ItemFields.WIDTH, ItemFields.HEIGHT, ItemFields.DURATION_MS, ItemFields.MODIFIED_ON_IMPORT,
            ItemFields.DELETED_AT, ItemFields.FAVOURITE, ItemFields.CAPTION, ItemFields.ORIGINAL_NAME, ItemFields.DELETE_AFTER, ItemFields.LINKED_IDS, ItemFields.MARKS_MS,
            ItemFields.TITLE, ItemFields.PREVIEW, ItemFields.NOTE_KIND, ItemFields.JOURNAL_DAY, ItemFields.PAGE_COUNT,
        )
        assertEquals(setOf(ItemFields.THUMB_ID, ItemFields.DRIVE_COPY_CLOCK), SyncMerge.APPS_OWN)
        assertEquals(ItemFields.MUTABLE + ItemFields.DRIVE_COPY_CLOCK, owners + SyncMerge.APPS_OWN)
        assertTrue((owners intersect SyncMerge.APPS_OWN).isEmpty())
    }

    /** Backup is turned off and on again on A, which then says all that it has. */
    @Test fun joiningAgainBringsNothingBack() = theAppsOwn { a, _ ->
        a.v.attachToSet(drive, setId, now)
        a.sync()
        a.v.decideHeldDeletes(keep = false, nowMs = ms)
    }

    /** A goes to another account and comes back, and says there all that it has. */
    @Test fun aMoveToAnotherAccountBringsNothingBack() = theAppsOwn { a, _ -> a.visitsAnotherAccount() }

    /** The other phones are on that account too, and hear of A's photos only by what A says there. */
    @Test
    fun aMoveToTheAccountOfTheOthersBringsNothingBack() = inBothWorlds { cloud ->
        for (byItself in listOf(false, true)) {
            drive = TestDrive()
            val a = begins(cloud)
            val phones = listOf(a, Phone("B", cloud).joins(), Phone("C", cloud).joins())
            repeat(2) { for (p in phones) p.sync() }
            val x = a.v.manifest.items[0].id
            val old = drive
            drive = TestDrive()
            for (p in phones.drop(1)) { p.v.forgetWhatDriveHolds(); p.sync() }
            phones[1].bins(x); phones[1].empties(x, byItself)
            repeat(2) { for (p in phones.drop(1)) p.sync() }
            assertFalse(phones[2].has(x))
            assertTrue(old !== drive)
            a.v.forgetWhatDriveHolds()
            a.sync()
            // A phone that is new to an account asks before it takes in a delete there, as before.
            assertTrue(a.has(x))
            a.v.decideHeldDeletes(keep = false, nowMs = ms)
            repeat(3) { for (p in phones) p.sync() }
            for (p in phones) assertFalse(p.has(x), p.name)
        }
    }

    /** X names another photo, which goes for good on A: the app takes it off X's links. */
    @Test
    fun aLinkThatGoesWithAnotherPhotoBringsNothingBack() {
        for (inTime in listOf(false, true)) theAppsOwn(linked = true) { a, _ ->
            val y = a.v.manifest.items[1].id
            a.bins(y); a.empties(y, byItself = inTime)
            assertTrue(a.v.manifest.items.none { y in it.linkedIds })
        }
    }

    /** And one that takes the place of another photo: the app names the new one in X's links. */
    @Test
    fun aLinkToAnEditedPhotoBringsNothingBack() = theAppsOwn(linked = true) { a, x ->
        val y = a.v.manifest.items[1].id
        val new = a.v.replaceItem(y, NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = 1, addedAt = ms, originalName = "edited"), TestVaultsV2.source(TestVaultsV2.content(900, 77)), TestVaultsV2.content(300)).id
        assertEquals(listOf(new), a.v.manifest.items.first { it.id == x }.linkedIds)
    }

    @Test fun aLinkOfTheOwnersBringsItBack() = theOwners { a, x -> a.v.setLinks(x, listOf(a.v.manifest.items[1].id)) }

    /**
     * Restored on A while B empties; A then tells the others by itself that the photo stays. That must not win over C, where the owner restored it, deleted it once more
     * and emptied, all after the restore on A.
     */
    @Test
    fun whatAPhoneTellsByItselfDoesNotWinOverALaterDelete() = inBothWorlds { cloud ->
        for (byItself in listOf(false, true)) {
            drive = TestDrive()
            val (phones, x) = binnedOnAll(cloud)
            val (a, b, c) = phones
            a.restores(x)
            ms += 1000
            c.restores(x)
            ms += DAY_MS
            c.bins(x); c.empties(x, byItself) // no internet
            b.empties(x, byItself = false); b.sync()
            ms += DAY_MS
            a.sync()
            assertTrue(a.shows(x))
            b.sync(); c.sync()
            repeat(3) { for (p in phones) p.sync() }
            for (p in phones) assertFalse(p.has(x), "${p.name}, by itself $byItself")
        }
    }

    @Test fun aRestoreBringsItBack() = theOwners { a, x -> a.bins(x); a.restores(x) }
    @Test fun aRestoreBringsItBackAfterThe30Days() = theOwners(byItself = true) { a, x -> a.bins(x); a.restores(x) }

    // Back in Recently deleted, for none of these takes it out of there, and until its 30 days are over.
    @Test fun aCaptionBringsItBack() = theOwners { a, x -> a.v.setCaption(x, "the lake") }
    @Test fun aStarBringsItBack() = theOwners { a, x -> a.v.setFavourite(x, true) }
    @Test fun anAlbumBringsItBack() = theOwners { a, x -> a.v.addToAlbum(a.v.createAlbum("Trip", ms).id, listOf(x)) }

    /**
     * Starred first and deleted for good later: the star is older, so the photo stays deleted on every phone. The star may have reached the others or not, and the delete is
     * made on the phone of the star or on another one: emptied by hand, by itself, or deleted for good without Recently deleted.
     */
    @Test
    fun aStarFromBeforeTheDeleteBringsNothingBack() = inBothWorlds { cloud ->
        for (heard in listOf(true, false)) for (deletes in 0..1) for (way in listOf("by hand", "by itself", "at once")) for (thenTheApp in listOf(false, true)) {
            drive = TestDrive()
            val a = begins(cloud)
            val phones = listOf(a, Phone("B", cloud).joins(), Phone("C", cloud).joins())
            repeat(2) { for (p in phones) p.sync() }
            val x = a.v.manifest.items[0].id
            a.v.setFavourite(x, true)
            ms += DAY_MS
            if (heard) for (p in phones) p.sync()
            val d = phones[deletes]
            if (way == "at once") { ms += 1000; d.v.deleteForGood(x) } else { d.bins(x); d.empties(x, byItself = way == "by itself") }
            d.sync()
            if (thenTheApp && a.has(x)) { a.visitsAnotherAccount(); a.v.setThumbnail(x, TestVaultsV2.content(300, 9)) }
            repeat(4) { for (p in phones) p.sync() }
            runCatching { goneFromAll(phones, x) }.onFailure { throw AssertionError("heard $heard, deleted on ${d.name} $way, the app's own after it $thenTheApp: ${it.message}", it) }
        }
    }

    /**
     * The one case between: B put the photo into Recently deleted, A had not heard of that and starred it, and B then emptied by hand without having heard of the star. B's
     * delete counts from when it put the photo there, or a restore on A would be lost the same way. So the star is later, and the photo is in Recently deleted again.
     */
    @Test
    fun aStarBetweenRecentlyDeletedAndEmptyingPutsItBackIntoRecentlyDeleted() = inBothWorlds { cloud ->
        val a = begins(cloud)
        val phones = listOf(a, Phone("B", cloud).joins(), Phone("C", cloud).joins())
        repeat(2) { for (p in phones) p.sync() }
        val x = a.v.manifest.items[0].id
        phones[1].bins(x)
        ms += 1000
        a.v.setFavourite(x, true)
        phones[1].empties(x, byItself = false); phones[1].sync()
        repeat(4) { for (p in phones) p.sync() }
        for (p in phones) assertTrue(p.isBinned(x) && p.canOpen(x), p.name)
    }

    /** The owner's change, and then the app's own over it: the photo is told whole, and the owner's change still counts at its own time. */
    @Test
    fun theOwnersChangeStillCountsUnderTheAppsOwn() {
        for (own in listOf<(Phone, ObjectId) -> Unit>({ a, x -> a.v.setCaption(x, "the lake") }, { a, x -> a.v.setFavourite(x, true) }, { a, x -> a.v.addToAlbum(a.v.createAlbum("Trip", ms).id, listOf(x)) })) {
            theOwners { a, x -> own(a, x); ms += 1000; a.visitsAnotherAccount(); a.v.setThumbnail(x, TestVaultsV2.content(300, 9)) }
            theOwners { a, x -> own(a, x); ms += 1000; a.makesSmallerCopies() }
        }
    }

    /** And what the owner did before the delete, on a phone that heard of it, does not count again because the app said the photo anew. */
    @Test
    fun anOldCaptionDoesNotCountAgain() = inBothWorlds { cloud ->
        val a = begins(cloud)
        val phones = listOf(a, Phone("B", cloud).joins(), Phone("C", cloud).joins())
        val x = a.v.manifest.items[0].id
        a.v.setCaption(x, "the lake"); a.v.setFavourite(x, true)
        repeat(2) { for (p in phones) p.sync() }
        phones[1].bins(x); phones[1].empties(x, byItself = false); phones[1].sync()
        ms += DAY_MS
        a.makesSmallerCopies()
        repeat(3) { for (p in phones) p.sync() }
        for (p in phones) assertFalse(p.has(x), p.name)
    }

    /** A photo restored on A, which then says it whole by itself, while B, which has not heard, empties. */
    @Test
    fun aRestoreStillCountsUnderTheAppsOwn() = inBothWorlds { cloud ->
        for (byItself in listOf(false, true)) {
            drive = TestDrive()
            val (phones, x) = binnedOnAll(cloud)
            val (a, b) = phones
            a.restores(x); a.sync()
            a.makesSmallerCopies()
            b.empties(x, byItself); b.sync()
            shownOnAll(phones, x)
        }
    }

    // ---- a phone with this rule beside one with an older app (docs/HANDOFF_STEP_4.md)

    /** The older app has not heard of the restore and is emptied by hand: as before, the photo goes from all, for its delete looks like the last word. */
    @Test
    fun anOlderAppEmptiedByHandStillWinsOverARestoreItHasNotHeardOf() = inBothWorlds { cloud ->
        val (phones, x) = binnedOnAll(cloud)
        val (a, b) = phones
        a.restores(x); a.sync()
        b.emptiesAsAnOlderApp(x); b.sync()
        repeat(3) { for (p in phones) p.sync() }
        for (p in phones) assertFalse(p.has(x), p.name)
    }

    /** But not over one that has not left the phone with this rule yet. */
    @Test
    fun anOlderAppEmptiedByHandDoesNotWinOverARestoreThatWaits() = inBothWorlds { cloud ->
        val (phones, x) = binnedOnAll(cloud)
        val (a, b, c) = phones
        a.restores(x)
        b.emptiesAsAnOlderApp(x); b.sync(); c.sync()
        assertFalse(b.has(x) || c.has(x))
        shownOnAll(phones, x)
    }

    /** What the older app says whole by itself, as for another account, still brings back what was deleted for good. */
    @Test
    fun anOlderAppsOwnChangeStillBringsAPhotoBack() = inBothWorlds { cloud ->
        assertTrue(outlives(cloud, byItself = false) { a, x -> a.saysWhole(x) })
    }

    private companion object {
        const val HOME = "a@example.com"
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
