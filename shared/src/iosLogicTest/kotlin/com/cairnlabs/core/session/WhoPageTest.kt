package com.cairnlabs.core.session

import com.cairnlabs.core.engine.v2.CorrectionResult
import com.cairnlabs.core.engine.v2.CorrectionUndo
import com.cairnlabs.core.engine.v2.Corrected
import com.cairnlabs.core.engine.v2.HiddenJoin
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.gallery.CorrectionCalls
import com.cairnlabs.core.gallery.Corrections
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.smart.face.FaceInPhoto
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.smart.face.PersonShown
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Who is this?" and the Details' People and Categories on iPhone, over Android's `Corrections`. */
class WhoPageTest {
    private fun id(n: Int) = ObjectId.of(ByteArray(16) { if (it == 0) n.toByte() else 1 })
    private fun item(n: Int) = ItemV2(id(n), id(n + 100), ItemV2.MEDIA_PHOTO, "image/jpeg", 1, 1, 1)
    private fun face(photo: Int, index: Int = 0) = FaceRef(id(photo), index, 6554, 13107, 19661, 26214, 95, FloatArray(1))
    private fun person(name: String, vararg photos: Int) =
        PersonShown(photos.map { face(it) }, SmartPerson(name, listOf(face(photos.first()).anchor)))

    private inner class Calls(override var facesOn: Boolean = true, override var photoSearchOn: Boolean = true) : CorrectionCalls {
        val asked = mutableListOf<String>()
        var people = listOf(person("Anna", 1), person("Ben", 2))
        var faces = listOf(FaceInPhoto(face(1), person("Anna", 1)))
        var changes = 0
        private val saved = Corrected(CorrectionResult.SAVED, CorrectionUndo.OfPeople(emptyList(), emptyList()))
        private fun done(what: String, onDone: (Corrected) -> Unit) {
            asked += what
            onDone(saved)
        }
        override val open: OpenAlbum? = null
        override fun show(open: OpenAlbum.Smart) {}
        override val categories = listOf("Dogs", "Food")
        var inNow = listOf("Dogs")
        override fun categoriesOf(photo: ObjectId) = inNow
        override val peopleKept = 2
        override fun removeFromCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = done("out of $category", onDone)
        override fun addToCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = done("into $category", onDone)
        override fun notThisPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = done("not ${person.name}", onDone)
        override fun addToPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = done("to ${person.name}", onDone)
        override fun addToNewPerson(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = done("new person $name", onDone)
        override fun addToNewCategory(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = done("new category $name", onDone)
        override fun nameFace(who: FaceInPhoto, name: String, onDone: (Corrected) -> Unit) = done("face is $name", onDone)
        override fun renamePerson(person: PersonShown, name: String, onDone: (Corrected) -> Unit) = done("rename", onDone)
        override fun choosePersonThumb(person: PersonShown, item: ObjectId?, onDone: (Corrected) -> Unit) = done("thumb", onDone)
        override fun chooseCategoryThumb(category: String, item: ObjectId?, onDone: (Corrected) -> Unit) = done("thumb", onDone)
        override fun people(onDone: (List<PersonShown>?) -> Unit) {
            asked += "people"
            onDone(people)
        }
        override fun facesIn(photo: ObjectId, onDone: (List<FaceInPhoto>?) -> Unit) {
            asked += "faces"
            onDone(faces)
        }
        override fun undo(undo: CorrectionUndo, onDone: (Boolean) -> Unit) {
            asked += "undo"
            onDone(true)
        }
        override fun agree(ask: HiddenJoin, onDone: (Corrected) -> Unit) = done("agreed", onDone)
        override fun changed() {
            changes++
        }
    }

    private var lock: (() -> Unit)? = null
    private val seen = mutableListOf<String?>()
    private var cropped = 0

    private var kept: String? = null

    private fun page(calls: Calls, shared: Corrections? = null) = IosWho(
        calls,
        itemFor = { key -> listOf(item(1), item(2)).firstOrNull { it.id.toHex() == key } },
        see = { seen += it.name },
        crop = { _, onReady ->
            cropped++
            onReady("picture")
            ({})
        },
        addLockListener = { listener ->
            lock = listener
            ({})
        },
        shared = shared,
        kept = { kept },
    ).also {
        it.show(item(1).id.toHex())
        it.detailsUp(true)
    }

    @Test
    fun detailsNameThePeopleAndCategoriesOfThePhoto() {
        val who = page(Calls())
        assertEquals(listOf("Anna"), who.people.map { it.name })
        assertEquals(listOf("Dogs"), who.categories)
        assertNull(who.addName)
        assertTrue(who.canAskWho)
        var got: Any? = null
        who.face(who.people[0].key) { got = it }
        assertEquals("picture", got)
    }

    @Test
    fun whoIsInIsReadOnlyWhileDetailsAreUp() {
        val calls = Calls()
        val who = page(calls)
        who.detailsUp(false)
        calls.asked.clear()
        who.show(item(2).id.toHex())
        assertEquals(emptyList(), calls.asked)
        who.detailsUp(true)
        assertTrue("faces" in calls.asked)
    }

    @Test
    fun aVaultWithPeopleAndPhotoSearchOffShowsAndAsksNothing() {
        val calls = Calls(facesOn = false, photoSearchOn = false)
        val who = page(calls)
        who.askWho()
        assertFalse(who.showsPeople || who.showsCategories || who.canAskWho)
        assertTrue(who.people.isEmpty() && who.categories.isEmpty())
        assertEquals(emptyList(), calls.asked)
    }

    @Test
    fun whoIsThisNamesTheFaceAndOffersUndo() {
        val calls = Calls()
        val who = page(calls)
        // Asked from the viewer's menu, not from the Details.
        who.detailsUp(false)
        who.askWho()
        assertEquals(IosWhoSheet.WHO, who.sheet)
        assertEquals("Now: Anna", who.sheetNow)
        assertEquals(listOf("Ben"), who.sheetPeople.map { it.name })
        who.choosePerson(who.sheetPeople[0].key)
        assertEquals(IosWhoSheet.CLOSED, who.sheet)
        assertTrue("face is Ben" in calls.asked)
        assertEquals("Added to Ben", who.notice)
        assertTrue(who.canUndo)
        who.undo()
        assertTrue("undo" in calls.asked)
        assertEquals(2, calls.changes)
    }

    @Test
    fun severalFacesAreMarkedOnThePhoto() {
        val calls = Calls()
        calls.faces = listOf(FaceInPhoto(face(1, 0), null), FaceInPhoto(face(1, 1), null))
        val who = page(calls)
        assertTrue(who.tapAddName())
        assertEquals(listOf("Face 1 of 2", "Face 2 of 2"), who.marked.map { it.label })
        assertEquals("Not named", who.marked[0].name)
        assertEquals(0.1, who.marked[0].left, 0.001)
        who.pickFace(1)
        assertEquals(IosWhoSheet.WHO, who.sheet)
        who.typeName("Cleo")
        assertTrue("face is Cleo" in calls.asked)
        assertTrue(who.marked.isEmpty())
    }

    @Test
    fun aNamedPersonCanBeSeenOrTakenOut() {
        val calls = Calls()
        val who = page(calls)
        who.tapPerson(who.people[0].key)
        assertEquals(IosWhoSheet.SOMEONE, who.sheet)
        assertEquals("This isn't Anna", who.isntName)
        who.seePhotos()
        assertEquals(listOf<String?>("Anna"), seen)
        who.tapPerson(who.people[0].key)
        who.notSomeone()
                who.notSure()
        assertTrue("not Anna" in calls.asked)
    }

    @Test
    fun anotherPhotoDropsTheQuestion() {
        val who = page(Calls())
        who.addCategory()
        assertEquals(IosWhoSheet.CATEGORY, who.sheet)
        assertEquals(listOf("Food"), who.sheetCategories)
        who.show(item(2).id.toHex())
        assertEquals(IosWhoSheet.CLOSED, who.sheet)
    }

    @Test
    fun theCategoriesAreTheOnesItIsInNow() {
        val calls = Calls()
        val who = page(calls)
        calls.inNow = listOf("Dogs", "Food")
        assertEquals(listOf("Dogs", "Food"), who.categories)
    }

    @Test
    fun theNoticeAndItsUndoStayWithTheGridWhenTheViewerCloses() {
        val calls = Calls()
        val grid = Corrections(calls)
        val who = page(calls, grid)
        who.takeOutOf("Dogs")
        who.close()
        assertEquals("Taken out of Dogs", grid.notice?.text)
        assertNotNull(grid.notice?.undo)
        assertFalse(grid.inDetails)
    }

    @Test
    fun theKeptLineIsAndroidsAndGoesWithTheViewer() {
        kept = "On this phone"
        val who = page(Calls())
        assertEquals("On this phone", who.keptLine)
        lock?.invoke()
        assertNull(who.keptLine)
    }

    @Test
    fun notSureIsInTitleCase() {
        val who = page(Calls())
        who.tapPerson(who.people[0].key)
        who.notSomeone()
        assertEquals("Not Sure", who.notSureName)
    }

    @Test
    fun aLockLetsGoOfEverything() {
        val calls = Calls()
        val who = page(calls)
        who.askWho()
        val key = who.people[0].key
        assertNotNull(who.sheetFace)
        lock?.invoke()
        assertEquals(IosWhoSheet.CLOSED, who.sheet)
        assertTrue(who.people.isEmpty() && who.categories.isEmpty() && who.marked.isEmpty())
        assertNull(who.notice)
        var got: Any? = "kept"
        who.face(key) { got = it }
        assertNull(got)
        val before = calls.asked.size
        who.show(item(2).id.toHex())
        who.askWho()
        who.addPerson()
        assertEquals(before, calls.asked.size)
    }
}
