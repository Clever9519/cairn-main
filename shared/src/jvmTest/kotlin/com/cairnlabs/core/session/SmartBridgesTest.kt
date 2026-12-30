package com.cairnlabs.core.session

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.facesOn
import com.cairnlabs.core.engine.v2.photoSearchOn
import com.cairnlabs.core.engine.v2.setFacesOn
import com.cairnlabs.core.engine.v2.setPhotoSearchOn
import com.cairnlabs.core.engine.v2.setSmartCategories
import com.cairnlabs.core.engine.v2.setSpeechOn
import com.cairnlabs.core.engine.v2.setSmartPeople
import com.cairnlabs.core.engine.v2.smartCategories
import com.cairnlabs.core.engine.v2.smartPeople
import com.cairnlabs.core.engine.v2.smartPlaces
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.format.v2.SmartPlace
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.GalleryView
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.gallery.ThumbnailSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.smart.ModelDownload.State
import com.cairnlabs.core.smart.SmartFeature
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.smart.face.PersonShown
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The iPhone's smart bridges over a real vault in memory: the decoy's view of downloads, and each page's rows, questions and Undo. */
class SmartBridgesTest {
    private lateinit var vault: UnlockedVaultV2
    private lateinit var phone: SmartFakePhone
    private var decoy = false

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
        phone = SmartFakePhone(vault)
        phone.decoy = { decoy }
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun seen() = SeenDownloads(phone.host, vault) { decoy }
    private fun downloads(seen: SeenDownloads = seen()) = IosDownloads(phone.host, vault, seen)

    // ---- SeenDownloads (F2) ----

    @Test
    fun theMainVaultSeesWhatIsReadyAndWhatIsOn() {
        phone.ready(SmartFeature.FACES)
        phone.set(SmartFeature.PHOTO_SEARCH, State.DOWNLOADING, 43_000_000L)
        val seen = seen()
        assertTrue(seen.of(SmartFeature.FACES).ready, "ready, also while it is off")
        assertEquals(State.MISSING to 0L, seen.of(SmartFeature.PHOTO_SEARCH).let { it.state to it.doneBytes }, "off here: another area's download")
        vault.setPhotoSearchOn(true)
        assertEquals(State.DOWNLOADING, seen.of(SmartFeature.PHOTO_SEARCH).state)
        assertTrue(seen.mayStop(SmartFeature.SPEECH))
    }

    @Test
    fun aDecoyLearnsNothingOfWhatAnotherAreaDownloads() {
        decoy = true
        phone.ready(SmartFeature.FACES)
        phone.set(SmartFeature.PHOTO_SEARCH, State.DOWNLOADING, 43_000_000L)
        vault.setPhotoSearchOn(true)
        val seen = seen()
        for (f in listOf(SmartFeature.FACES, SmartFeature.PHOTO_SEARCH)) {
            assertEquals(State.MISSING to 0L, seen.of(f).let { it.state to it.doneBytes }, "$f")
            assertTrue(seen.of(f).totalBytes > 60_000_000L, "the size of the whole download, as for one never begun")
        }
        assertEquals(0L, seen.bytesHere)
        assertEquals(listOf(State.MISSING), seen.features().mapNotNull { it.download?.state })
        seen.stop(SmartFeature.PHOTO_SEARCH)
        assertTrue(phone.asked.isEmpty(), "a decoy cannot stop another area's download")
        // Asked for here: it waits, with nothing of what was there before, and may be stopped.
        seen.ask(SmartFeature.PHOTO_SEARCH)
        assertEquals(State.QUEUED to 0L, seen.of(SmartFeature.PHOTO_SEARCH).let { it.state to it.doneBytes })
        seen.stop(SmartFeature.PHOTO_SEARCH)
        assertEquals(listOf("stop PHOTO_SEARCH"), phone.asked)
        // On here and ready: it works here, so it is said.
        vault.setFacesOn(true)
        assertTrue(seen.of(SmartFeature.FACES).ready)
        // It works here, but the main vault brought it: its size is still not told.
        assertEquals(0L, seen.bytesHere)
        phone.ownBytes = 5L
        assertEquals(5L, seen.bytesHere, "what this decoy downloaded itself")
    }

    /** The main vault's part is on the phone: from the question until it is ready, no page of a decoy says how much of it. */
    @Test
    fun aDecoyIsNeverToldBytesThatWereThereBefore() {
        decoy = true
        phone.set(SmartFeature.PHOTO_SEARCH, State.DOWNLOADING, 43_000_000L)
        val seen = SeenDownloads(phone.host, vault, full = { true }) { decoy }
        val page = downloads(seen)
        page.act("photos")
        page.answer(true)
        for (state in listOf(State.DOWNLOADING, State.QUEUED)) {
            phone.set(SmartFeature.PHOTO_SEARCH, state, 43_000_000L)
            val told = seen.of(SmartFeature.PHOTO_SEARCH)
            assertEquals(State.QUEUED to 0L, told.state to told.doneBytes)
            val row = page.notHere.first()
            assertEquals(listOf("Waiting to download", "stop"), listOf(row.line, row.action))
            assertEquals(-1f, row.fraction)
            assertEquals("Downloading" to "Waiting to download", page.summaryTitle to page.summaryLine)
            assertEquals(-1f, page.summaryFraction)
            assertEquals(0L, seen.bytesHere)
            assertEquals(listOf<Any?>(State.QUEUED, 0L), seen.features().single().download.let { listOf(it?.state, it?.doneBytes) })
        }
        for (state in listOf(State.FAILED, State.MISSING)) {
            phone.set(SmartFeature.PHOTO_SEARCH, state, 43_000_000L)
            val told = seen.of(SmartFeature.PHOTO_SEARCH)
            assertEquals(state to 0L, told.state to told.doneBytes, "said, so it can be tried again")
            assertFalse("43" in page.notHere.first().line)
        }
        phone.ready(SmartFeature.PHOTO_SEARCH)
        assertTrue(seen.of(SmartFeature.PHOTO_SEARCH).ready)
    }

    @Test
    fun aFullPhoneIsSaidOnlyOnAFailedDownload() {
        vault.setSpeechOn(true)
        val seen = SeenDownloads(phone.host, vault, full = { true }) { decoy }
        val page = downloads(seen)
        assertEquals("74 MB", page.notHere.last().line)
        phone.set(SmartFeature.SPEECH, State.FAILED, 10_000_000L)
        assertTrue(seen.noRoom(SmartFeature.SPEECH))
        assertEquals(listOf("Not enough space", "download"), page.notHere.last().let { listOf(it.line, it.action) })
        assertFalse(seen().noRoom(SmartFeature.SPEECH), "another failure")
        decoy = true
        assertFalse(seen.noRoom(SmartFeature.SPEECH), "not one it asked for")
    }

    @Test
    fun whatWasAskedForIsKnownOnEveryPageUntilTheLock() {
        decoy = true
        val seen = SeenDownloads.of(phone.host, vault) { decoy }
        seen.ask(SmartFeature.SPEECH)
        assertSame(seen, SeenDownloads.of(phone.host, vault) { decoy })
        phone.lock()
        assertEquals(0, phone.listening)
        val next = SeenDownloads.of(phone.host, vault) { decoy }
        assertNotSame(seen, next)
        assertFalse(next.mayStop(SmartFeature.SPEECH))
    }

    // ---- Downloads ----

    @Test
    fun aDownloadIsAskedAboutWithItsSizeThenStoppedThenRemoved() {
        val page = downloads()
        assertEquals(listOf("photos", "faces", "speech"), page.notHere.map { it.key })
        assertEquals(listOf("113 MB", "66 MB", "74 MB"), page.notHere.map { it.line })
        assertTrue(page.here.isEmpty() && !page.removeAllOffered)
        page.act("photos")
        assertTrue(assertNotNull(page.asking).text.startsWith("113 MB, one time."))
        page.answer(false)
        assertTrue(phone.asked.isEmpty() && !vault.photoSearchOn, "nothing without a yes")
        page.act("photos")
        page.dismissAsk()
        assertNull(page.asking)
        page.answer(true)
        assertEquals(listOf("download PHOTO_SEARCH"), phone.asked, "the alert may go before its button's action runs")
        assertTrue(vault.photoSearchOn)
        phone.set(SmartFeature.PHOTO_SEARCH, State.DOWNLOADING, 43_000_000L)
        val row = page.notHere.first()
        assertEquals(listOf("43 of 113 MB", "stop", "Stop"), listOf(row.line, row.action, row.actionTitle))
        assertEquals("Downloading" to "43 of 113 MB", page.summaryTitle to page.summaryLine)
        page.act("photos")
        assertFalse(vault.photoSearchOn)
        assertEquals("stop PHOTO_SEARCH", phone.asked.last())

        phone.ready(SmartFeature.PHOTO_SEARCH)
        vault.setPhotoSearchOn(true)
        assertEquals(listOf("photos"), page.here.map { it.key })
        assertEquals("113 MB on this phone", page.summaryTitle)
        phone.held = mutableListOf()
        page.act("photos")
        assertTrue("What it found is kept. Frees 113 MB." in assertNotNull(page.removeAsking).text)
        page.answerRemove(true)
        assertFalse(vault.photoSearchOn)
        assertEquals("remove PHOTO_SEARCH", phone.asked.last())
        assertFalse(page.here.single().enabled, "until its files have gone")
        assertNull(page.freed)
        phone.held!!.single()()
        assertEquals("113 MB freed", page.freed)
        assertTrue(page.here.isEmpty())
    }

    @Test
    fun removeAllTurnsOffWhatUsesThem() {
        phone.ready(SmartFeature.PHOTO_SEARCH)
        phone.ready(SmartFeature.FACES)
        vault.setFacesOn(true)
        val page = downloads()
        page.askRemoveAll()
        page.answerRemove(true)
        assertFalse(vault.facesOn)
        assertEquals("remove all", phone.asked.last())
        assertNotNull(page.freed)
        assertFalse(page.removeAllOffered)
    }

    /** Which files are its own to remove is the host's to know ([com.cairnlabs.core.AppHost.removeModel]); the page shows only what it is told. */
    @Test
    fun aDecoysDownloadsLookLikeAPhoneThatNeverUsedThem() {
        decoy = true
        phone.ready(SmartFeature.PHOTO_SEARCH)
        phone.ready(SmartFeature.FACES)
        phone.set(SmartFeature.SPEECH, State.DOWNLOADING, 43_000_000L)
        val page = downloads()
        assertEquals(listOf("photos", "faces", "speech"), page.notHere.map { it.key })
        assertEquals(listOf("113 MB", "66 MB", "74 MB"), page.notHere.map { it.line })
        assertTrue(page.notHere.all { it.action == "download" && it.fraction == -1f })
        assertEquals("0 MB on this phone", page.summaryTitle)
        assertFalse(page.removeAllOffered)
        page.act("speech")
        assertNotNull(page.asking, "asked with its size, as if it had never begun")
        page.answer(false)
        assertTrue(phone.asked.isEmpty())
    }

    @Test
    fun aSwitchThatCouldNotBeKeptDownloadsNothingAndSaysSo() {
        phone.kept = false
        val page = downloads()
        page.act("speech")
        page.answer(true)
        assertTrue(phone.asked.isEmpty())
        assertEquals("Speech to text could not be changed. Try again.", page.problem)
    }

    @Test
    fun theLockEndsThePage() {
        phone.ready(SmartFeature.FACES)
        val page = downloads()
        page.act("faces")
        phone.lock()
        assertNull(page.removeAsking)
        assertTrue(page.here.isEmpty() && page.notHere.isEmpty())
        page.answerRemove(true)
        assertTrue(phone.asked.isEmpty())
        assertEquals(0, phone.listening)
    }

    // ---- Where they show ----

    @Test
    fun eachPlaceIsItsOwnSwitch() {
        val page = IosSmartPlaces(phone.host, vault)
        assertEquals(listOf("People", "Categories"), page.groups.map { it.title })
        assertEquals("Photos and search", page.summary)
        page.change(SmartPlace.PEOPLE_IN_PHOTOS.name, false)
        assertFalse(SmartPlace.PEOPLE_IN_PHOTOS in vault.smartPlaces)
        assertFalse(page.groups[0].rows[0].on)
        assertTrue(page.groups[0].rows[1].on && page.groups[1].rows.all { it.on })
        phone.kept = false
        page.change(SmartPlace.PEOPLE_IN_SEARCH.name, false)
        assertTrue(page.groups[0].rows[1].on)
        assertEquals("That could not be saved. Try again.", page.problem)
    }

    // ---- Delete what was found ----

    @Test
    fun whatWasFoundIsDeletedOnlyAfterAYes() {
        phone.saved = mapOf(SmartShard.KIND_IMAGE_VECTORS to 1_234)
        vault.setPhotoSearchOn(true)
        val page = IosSmartFound(phone.host, vault, seen())
        val row = page.rows.first { it.key == "photos" }
        assertEquals(listOf<Any>(1_234, "1,234 already read"), listOf<Any>(row.count, row.line))
        vault.setPhotoSearchOn(false)
        assertEquals("Off · 1,234 already read", page.rows.single().line)
        vault.setPhotoSearchOn(true)
        page.ask("faces")
        assertNull(page.asking, "nothing of it is saved")
        page.ask("photos")
        page.answer(false)
        assertTrue(vault.photoSearchOn)
        page.ask("photos")
        assertNotNull(page.asking)
        phone.saved = emptyMap()
        page.answer(true)
        assertFalse(vault.photoSearchOn)
        assertTrue(page.nothing)
        assertEquals(listOf("stop PHOTO_SEARCH"), phone.asked, "its download ends, its model stays")
        phone.lock()
        assertFalse(page.nothing)
        assertTrue(page.rows.isEmpty())
    }

    @Test
    fun whatWasFoundIsCountedAgainWhenReadingBeginsOrEnds() {
        phone.saved = mapOf(SmartShard.KIND_IMAGE_VECTORS to 10)
        phone.reading = true
        val page = IosSmartFound(phone.host, vault, seen())
        assertTrue(page.reading)
        phone.saved = mapOf(SmartShard.KIND_IMAGE_VECTORS to 60)
        phone.reading = false
        assertFalse(page.reading, "what the page watches")
        page.refresh()
        assertEquals(60, page.rows.single().count)
    }

    // ---- People and categories ----

    /** Grouped again while the name sheet is up: the key is someone else's now, and the name still goes to the one chosen. */
    @Test
    fun aNameGoesToThePersonTheSheetWasOpenedFor() {
        val (a, b) = List(2) { photo(1_000L + it) }
        vault.setFacesOn(true)
        val first = person(null, a)
        val second = person(null, b)
        val key = keyedPeople(listOf(first)).keys.single()
        val named = PersonNamed()
        assertNull(named.of(key))
        val shown = keyedPeople(listOf(first)).toMutableMap()
        named.start(key, shown)
        shown[key] = second
        assertSame(first, named.of(key))
        shown.clear()
        assertSame(first, named.of(key))
        phone.host.renamePerson(vault, named.of(key)!!, "Anna") {}
        assertEquals(first.faces.single().anchor, vault.smartPeople.single { it.name == "Anna" }.anchors.single())
        named.start("nobody", mapOf(key to second))
        assertNull(named.of(key), "nobody was chosen")
        named.start(key, mapOf(key to first))
        named.done()
        assertNull(named.of(key))
    }

    @Test
    fun aCountWithAVideoSaysItems() {
        val a = photo(1_000L)
        val video = vault.addItem(NewItemV2(ItemV2.MEDIA_VIDEO, "video/mp4", createdAt = 2, addedAt = 2), AppVaults.source(AppVaults.content(300, seed = 2)), null)
        val videos = videosOf(vault)
        assertEquals(setOf(video.id), videos)
        assertEquals(listOf("1 photo", "2 items"), listOf(photosText(setOf(a.id), videos), photosText(listOf(a.id, video.id), videos)))
        vault.close()
        assertTrue(videosOf(vault).isEmpty())
    }

    // ---- Corrections ----

    @Test
    fun aListOfPeopleStaysWhileItIsReadAgain() {
        val a = photo(1_000L)
        val anna = person("Anna", a)
        vault.setFacesOn(true)
        vault.setSmartPeople(listOf(anna.person!!))
        phone.people = listOf(anna)
        val fix = corrections()
        phone.held = mutableListOf()
        fix.loadPeople()
        assertNull(fix.people, "being read")
        phone.held!!.removeAt(0)()
        assertEquals(listOf("Anna"), fix.people?.map { it.name })
        fix.loadPeople()
        assertEquals(listOf("Anna"), fix.people?.map { it.name }, "not emptied meanwhile")
        phone.people = null
        phone.held!!.removeAt(0)()
        assertEquals(listOf("Anna"), fix.people?.map { it.name }, "nor by a failure")
    }

    @Test
    fun photosOwnUndoEndsTheMessageHere() {
        val a = photo(1_000L)
        val fix = corrections()
        fix.addToCategory("Snow", listOf(a.key))
        assertTrue(fix.noticeUndo)
        fix.otherUndoShown()
        assertNull(fix.noticeText)
        assertFalse(fix.noticeUndo)
        assertEquals(listOf(a.id), vault.smartCategories.single { it.name == "Snow" }.added, "what was done stays")
    }

    private fun photo(at: Long): ItemV2 =
        vault.addItem(NewItemV2(ItemV2.MEDIA_PHOTO, "image/jpeg", createdAt = at, addedAt = at), AppVaults.source(AppVaults.content(300, seed = at.toInt())), null)

    private fun gallery() = GalleryModel(vault, NoThumbnails, { it() }, { it() }, { _, _ -> false }, HashSet(), now = { 5_000L }, view = GalleryView())

    private fun person(name: String?, on: ItemV2, index: Int = 0, hidden: Boolean = false): PersonShown {
        val face = FaceRef(on.id, index, 0, 0, 100, 100, 95, FloatArray(1))
        return PersonShown(listOf(face), name?.let { SmartPerson(it, listOf(face.anchor), hidden) })
    }

    private fun corrections(changed: () -> Unit = {}): IosCorrections {
        vault.setPhotoSearchOn(true)
        vault.setFacesOn(true)
        return IosCorrections(phone.host, vault, gallery(), changed)
    }

    private val ItemV2.key get() = id.toHex()

    @Test
    fun photosGoToACategoryThereOrNewAndBack() {
        val photos = List(2) { photo(1_000L + it) }
        vault.setSmartCategories(listOf(SmartCategory("Dogs")))
        var changed = 0
        val fix = corrections { changed++ }
        val keys = photos.map { it.key }
        assertTrue(fix.addsToCategory(keys) && fix.addsToPerson(keys))
        assertNull(fix.takeOutTitle(keys), "nothing is open")
        fix.addToCategory("Dogs", keys)
        assertEquals("2 photos added to Dogs", fix.noticeText)
        assertEquals(photos.map { it.id }.toSet(), vault.smartCategories.single().added.toSet())
        fix.undo()
        assertTrue(vault.smartCategories.single().added.isEmpty())
        fix.addToCategory("Snow", keys.take(1))
        assertEquals(listOf("Dogs", "Snow"), fix.categories)
        assertTrue(fix.noticeUndo)
        fix.undo()
        assertEquals(listOf("Dogs"), fix.categories)
        assertEquals(4, changed)
        fix.addToCategory("Dogs", listOf("not an item"))
        assertEquals(4, changed)
    }

    @Test
    fun photosGoToAPersonAndSomeoneHiddenIsAskedAboutFirst() {
        val (a, b) = List(2) { photo(1_000L + it) }
        val anna = person("Anna", a)
        val gone = person("Gone", b, hidden = true)
        vault.setFacesOn(true)
        vault.setSmartPeople(listOf(anna.person!!, gone.person!!))
        phone.people = listOf(anna, gone)
        val fix = corrections()
        assertNull(fix.people)
        fix.loadPeople()
        assertEquals(listOf("Anna"), fix.people?.map { it.name }, "nobody hidden")
        fix.addToPerson(fix.people!!.single().key, listOf(b.key))
        assertEquals("Added to Anna", fix.noticeText)
        fix.undo()
        assertTrue(vault.smartPeople.none { b.id in it.also })
        fix.addToNewPerson("gone", listOf(a.key))
        val ask = assertNotNull(fix.hiddenAsk)
        assertEquals(listOf("Gone is hidden", "Add and Show", "Cancel"), listOf(ask.title, ask.yesTitle, ask.noTitle))
        assertTrue(vault.smartPeople.single { it.name == "Gone" }.hidden, "nothing changed yet")
        fix.answerHidden(false)
        assertNull(fix.hiddenAsk)
        assertTrue(vault.smartPeople.single { it.name == "Gone" }.hidden)
        fix.addToNewPerson("gone", listOf(a.key))
        assertNotNull(fix.hiddenAsk, "asked again")
        fix.dismissHidden()
        assertNull(fix.hiddenAsk)
        assertTrue(vault.smartPeople.single { it.name == "Gone" }.hidden, "the alert went; no answer yet")
        fix.answerHidden(true)
        assertFalse(vault.smartPeople.single { it.name == "Gone" }.hidden)
    }

    /** Only what the open category holds, and nothing in Recently Deleted. */
    @Test
    fun aThumbnailIsChosenFromTheOpenCategoryAndBack() {
        val (a, b, gone) = List(3) { photo(1_000L + it) }
        val other = photo(2_000L)
        vault.setSmartCategories(listOf(SmartCategory("Dogs", added = listOf(a.id, b.id, gone.id))))
        vault.moveToRecentlyDeleted(listOf(gone.id), 9)
        vault.setPhotoSearchOn(true)
        val model = gallery()
        val fix = IosCorrections(phone.host, vault, model)
        assertFalse(fix.thumbOffered, "nothing is open")
        model.openAlbum(OpenAlbum.Category("Dogs", setOf(a.id, b.id, gone.id)))
        assertEquals(setOf(a.key, b.key), fix.thumbs.map { it.key }.toSet())
        assertEquals(listOf(a.id, null, null), listOf(a.key, other.key, gone.key).map(fix::thumbId), "only what the page shows has a picture")
        assertEquals("Tap a photo or video to show for Dogs.", fix.thumbText)
        assertEquals("Not in Dogs", fix.takeOutTitle(listOf(a.key)))
        fix.chooseThumb(other.key)
        assertNull(vault.smartCategories.single().thumb, "not one of theirs")
        fix.chooseThumb(b.key)
        assertEquals(b.id, vault.smartCategories.single().thumb)
        assertEquals("Thumbnail changed", fix.noticeText)
        assertTrue(fix.thumbChosen && fix.thumbs.single { it.chosen }.key == b.key)
        fix.chooseThumb(null)
        assertNull(vault.smartCategories.single().thumb)
        fix.undo()
        assertEquals(b.id, vault.smartCategories.single().thumb)
    }

    @Test
    fun twoPeopleDrawnByTheSamePhotoKeepTheirOwnKeys() {
        val a = photo(1_000L)
        fun whole(name: String) = PersonShown(emptyList(), SmartPerson(name, emptyList(), also = listOf(a.id)), listOf(a.id))
        val keyed = keyedPeople(listOf(whole("Anna"), whole("Ben")))
        assertEquals(listOf("Anna", "Ben"), keyed.values.map { it.name })
        assertTrue(keyed.keys.none { "Anna" in it || "Ben" in it }, "a key holds no name")
    }

    @Test
    fun theLockLetsGoOfNamesAndQuestions() {
        val a = photo(1_000L)
        val anna = person("Anna", a)
        vault.setFacesOn(true)
        vault.setSmartPeople(listOf(anna.person!!))
        phone.people = listOf(anna)
        val fix = corrections()
        fix.loadPeople()
        fix.addToCategory("Snow", listOf(a.key))
        assertNotNull(fix.noticeText)
        phone.lock()
        assertNull(fix.people)
        assertNull(fix.noticeText)
        assertNull(fix.all.notice, "gone, not only hidden")
        assertTrue(fix.categories.isEmpty())
        assertEquals(0, phone.listening)
        fix.addToCategory("Snow", listOf(a.key))
        assertNull(fix.all.notice)
    }

    private object NoThumbnails : ThumbnailSource<String> {
        override fun lease(id: ObjectId): com.cairnlabs.core.engine.ThumbnailLease<String>? = null
        override fun clear() {}
        override fun close() {}
    }
}
