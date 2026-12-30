package com.cairnlabs.core.gallery

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import com.cairnlabs.core.engine.v2.CorrectionResult
import com.cairnlabs.core.engine.v2.CorrectionUndo
import com.cairnlabs.core.engine.v2.Corrected
import com.cairnlabs.core.engine.v2.Renamed
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.smart.face.FaceInPhoto
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.ui.faceOnScreen
import com.cairnlabs.core.ui.textCornerOnScreen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the correction buttons offer, say and do (docs/SMART_CORRECTIONS_SPEC.md). */
class CorrectionsTest {
    private fun id(n: Int) = ObjectId.of(ByteArray(16) { if (it == 0) n.toByte() else 1 })
    private fun item(n: Int, type: Long = ItemV2.MEDIA_PHOTO) = ItemV2(id(n), id(n + 100), type, "image/jpeg", 1, 1, 1)
    private fun face(photo: Int) = FaceRef(id(photo), 0, 100, 200, 300, 400, 95, FloatArray(1))
    private fun person(name: String?, vararg photos: Int) =
        PersonShown(photos.map(::face), name?.let { SmartPerson(it, listOf(face(photos.first()).anchor)) })

    @Test
    fun eachActionIsOfferedOnlyWhereItCanWork() {
        val one = listOf(item(1))
        val dogs = OpenAlbum.Category("Dogs", setOf(id(1)))
        val anna = OpenAlbum.Person(person("Anna", 1))
        assertEquals(CorrectionOffers(notIn = "Dogs", addToCategory = true, addToPerson = true), correctionOffers(dogs, one, false, true, true))
        assertEquals(CorrectionOffers(notPerson = "Anna", addToCategory = true, addToPerson = true), correctionOffers(anna, one, false, true, true))
        assertNull(correctionOffers(OpenAlbum.Person(person(null, 1)), one, false, true, true).notPerson)
        assertEquals(CorrectionOffers(addToCategory = true, whoIsThis = true), correctionOffers(null, one, true, true, true))
        assertEquals(CorrectionOffers(), correctionOffers(dogs, one, false, false, false))
        val video = listOf(item(2, ItemV2.MEDIA_VIDEO))
        assertEquals(CorrectionOffers(addToCategory = true), correctionOffers(null, video, true, true, true))
        assertEquals(CorrectionOffers(addToCategory = true, addToPerson = true), correctionOffers(null, one + video, false, true, true))
        assertEquals(CorrectionOffers(addToCategory = true, addToPerson = true), correctionOffers(null, video, false, true, true))
        assertEquals(CorrectionOffers(), correctionOffers(dogs, emptyList(), false, true, true))
        val own = correctionOffers(OpenAlbum.Own(id(9)), one, false, true, true)
        assertNull(own.notIn)
        assertNull(own.notPerson)
    }

    /** Videos go to a person by hand, and the message says "items" then. */
    @Test
    fun videosGoToAPerson() {
        val calls = opened(dogs(1))
        val fix = Corrections(calls)
        val mixed = listOf(item(1), item(2, ItemV2.MEDIA_VIDEO), item(3))
        fix.addToPerson(person("Maya", 9), mixed)
        assertEquals("3 items added to Maya", fix.notice?.text)
        fix.addToNewPerson("Leo", mixed)
        assertEquals("3 items added to Leo", fix.notice?.text)
        fix.addToPerson(person("Maya", 9), listOf(item(2, ItemV2.MEDIA_VIDEO)))
        assertEquals("Added to Maya", fix.notice?.text)
        assertEquals(listOf("to Maya", "new person Leo", "to Maya"), calls.asked)
    }

    @Test
    fun theWords() {
        assertEquals("Taken out of Dogs", CorrectionText.takenOut(1, "Dogs"))
        assertEquals("3 photos taken out of Dogs", CorrectionText.takenOut(3, "Dogs"))
        assertEquals("2 items added to Dogs", CorrectionText.added(2, "Dogs", videos = true))
        assertEquals("Added to Dogs", CorrectionText.added(1, "Dogs"))
        assertEquals("Dogs is full. It can hold 500 changes.", CorrectionText.full("Dogs"))
    }

    private inner class Fake : CorrectionCalls {
        var result = Corrected(CorrectionResult.SAVED, CorrectionUndo.OfPeople(emptyList(), emptyList()))
        var undone = true
        var shown: List<PersonShown>? = emptyList()
        var faces: List<FaceInPhoto>? = emptyList()
        var changes = 0
        val asked = mutableListOf<String>()
        override var open: OpenAlbum? = null
        override fun show(open: OpenAlbum.Smart) {
            assertEquals(this.open?.key, open.key)
            this.open = open
        }
        var whileSaving: (() -> Unit)? = null
        override val photoSearchOn = true
        override val facesOn = true
        override var categories = listOf("Dogs", "Food")
        override fun categoriesOf(photo: ObjectId) = listOf("Dogs")
        override var peopleKept = 0
        private fun did(what: String, onDone: (Corrected) -> Unit) {
            asked += what
            whileSaving?.invoke()
            onDone(result)
        }
        override fun removeFromCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = did("remove $category", onDone)
        override fun addToCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = did("add $category", onDone)
        override fun notThisPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = did("not ${person.name}", onDone)
        override fun addToPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = did("to ${person.name}", onDone)
        override fun addToNewPerson(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = did("new person $name", onDone)
        override fun addToNewCategory(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = did("new category $name", onDone)
        override fun nameFace(who: FaceInPhoto, name: String, onDone: (Corrected) -> Unit) = did("name $name", onDone)
        override fun renamePerson(person: PersonShown, name: String, onDone: (Corrected) -> Unit) = did("rename ${person.name} $name", onDone)
        override fun choosePersonThumb(person: PersonShown, item: ObjectId?, onDone: (Corrected) -> Unit) = did("thumb of ${person.name} ${item == id(2)}", onDone)
        override fun chooseCategoryThumb(category: String, item: ObjectId?, onDone: (Corrected) -> Unit) = did("thumb of $category ${item == id(2)}", onDone)
        /** Answers held back until they are let go, as while the worker is busy. */
        var waiting: MutableList<() -> Unit>? = null
        private fun answer(done: () -> Unit) {
            waiting?.add(done) ?: done()
        }
        fun letGo() {
            while (waiting!!.isNotEmpty()) waiting!!.removeAt(0)()
        }
        override fun people(onDone: (List<PersonShown>?) -> Unit) = answer { onDone(shown) }
        override fun facesIn(photo: ObjectId, onDone: (List<FaceInPhoto>?) -> Unit) = answer { onDone(faces) }
        override fun undo(undo: CorrectionUndo, onDone: (Boolean) -> Unit) = onDone(undone)
        override fun changed() {
            changes++
        }
    }

    private fun opened(open: OpenAlbum.Smart): Fake = Fake().also { it.open = open }
    private fun dogs(vararg photos: Int) = OpenAlbum.Category("Dogs", photos.map(::id).toSet(), "category:0")

    /** What the page shows, in its order. */
    private fun Fake.grid() = (open as OpenAlbum.Smart).photos.toList()

    @Test
    fun takingOutLeavesTheOpenPageAndUndoBringsItBackInPlace() {
        val calls = opened(dogs(1, 2, 3))
        val fix = Corrections(calls)
        fix.takeOut(listOf(item(2)))
        assertEquals(listOf("remove Dogs"), calls.asked)
        assertEquals(listOf(id(1), id(3)), calls.grid())
        assertEquals("Taken out of Dogs", fix.notice?.text)
        fix.undo()
        assertEquals(listOf(id(1), id(2), id(3)), calls.grid())
        assertNull(fix.notice)
        assertEquals(2, calls.changes)
    }

    // ---- The ⋮ of a person's and a category's page (docs/PLAN_PEOPLE_CATEGORY_MENU.md) ----

    private val undo = CorrectionUndo.OfPeople(emptyList(), emptyList())

    @Test
    fun aRenameSaysWhatItDidAndThePageIsTheirs() {
        val calls = opened(OpenAlbum.Person(person("Anna", 1, 2), key = "person:0"))
        val fix = Corrections(calls)
        fun name() = (calls.open as OpenAlbum.Smart).name
        calls.result = Corrected(CorrectionResult.SAVED, undo, Renamed(SmartPerson("Maya", emptyList()), joined = false))
        fix.rename("  Maya ")
        assertEquals(listOf("rename Anna Maya"), calls.asked)
        assertEquals("Renamed to Maya", fix.notice?.text)
        assertEquals("Maya" to listOf(id(1), id(2)), name() to calls.grid())
        fix.undo()
        assertEquals("Anna", name())
        calls.result = Corrected(CorrectionResult.SAVED, undo, Renamed(SmartPerson("Leo", emptyList()), joined = true))
        fix.rename("Leo")
        assertEquals("Joined with Leo", fix.notice?.text)
        fix.undo()
        fix.rename("Anna")
        fix.rename("  ")
        assertEquals(2, calls.asked.size, "the same name, or none, does nothing")
        // Not saved: the page stays as it is.
        calls.result = Corrected(CorrectionResult.NOT_SAVED)
        fix.rename("Maya")
        assertEquals(CorrectionText.NOT_SAVED to "Anna", fix.notice?.text to name())
        // Two people together have too many corrections; that 200 are named is no reason here.
        calls.result = Corrected(CorrectionResult.FULL)
        calls.peopleKept = 200
        fix.rename("Maya")
        assertEquals(CorrectionText.full("Maya"), fix.notice?.text)
        // Someone with no name yet.
        calls.open = OpenAlbum.Person(person(null, 1), key = "face:0")
        fix.rename("Maya")
        assertEquals(com.cairnlabs.core.ui.PeopleText.FULL, fix.notice?.text)
        calls.result = Corrected(CorrectionResult.SAVED, undo, Renamed(SmartPerson("Maya", emptyList()), joined = false))
        fix.rename("Maya")
        assertEquals("Marked as Maya", fix.notice?.text)
    }

    @Test
    fun aThumbnailIsChosenForWhatIsOpen() {
        val anna = OpenAlbum.Person(person("Anna", 1, 2), key = "person:0")
        val calls = opened(anna)
        val fix = Corrections(calls)
        fix.chooseThumb(item(2))
        assertEquals("Thumbnail changed", fix.notice?.text)
        assertEquals(1, calls.changes)
        assertEquals(anna, calls.open, "nothing on the page itself changes")
        fix.undo()
        assertEquals(2, calls.changes)
        fix.chooseThumb(null)
        calls.open = dogs(1, 2)
        fix.chooseThumb(item(2, ItemV2.MEDIA_VIDEO))
        assertEquals(listOf("thumb of Anna true", "thumb of Anna false", "thumb of Dogs true"), calls.asked)
        calls.result = Corrected(CorrectionResult.NOT_SAVED)
        fix.chooseThumb(null)
        assertEquals(CorrectionText.NOT_SAVED, fix.notice?.text)
        calls.open = OpenAlbum.Person(person(null, 1), key = "face:0")
        fix.chooseThumb(item(1))
        calls.open = OpenAlbum.Own(id(9))
        fix.chooseThumb(item(1))
        assertEquals(4, calls.asked.size, "nobody without a name, no album of the owner's")
    }

    /** Undo belongs to the page it was done on: another one open by then is left as it is. */
    @Test
    fun undoAfterAnotherPageWasOpenedLeavesThatPageAlone() {
        val calls = opened(dogs(1, 2, 3))
        val fix = Corrections(calls)
        fix.takeOut(listOf(item(2)))
        calls.open = OpenAlbum.Category("Food", setOf(id(2), id(4)), "category:1")
        fix.undo()
        assertEquals(listOf(id(2), id(4)), calls.grid())
        assertEquals(2, calls.changes, "it was taken back all the same")
        calls.open = OpenAlbum.Own(id(9))
        fix.takeOut(listOf(item(2)))
        assertEquals(1, calls.asked.size, "an own album has no such correction")
    }

    /** Photos read while the correction was being saved are not lost by it. */
    @Test
    fun takingOutKeepsWhatWasFoundMeanwhile() {
        val calls = opened(dogs(1, 2))
        calls.whileSaving = { calls.open = dogs(1, 2, 5) }
        val fix = Corrections(calls)
        fix.takeOut(listOf(item(2)))
        assertEquals(listOf(id(1), id(5)), calls.grid())
        calls.whileSaving = null
        fix.undo()
        assertEquals(listOf(id(1), id(2), id(5)), calls.grid())
    }

    @Test
    fun whatIsNotSavedChangesNothing() {
        val calls = opened(dogs(1, 2))
        val fix = Corrections(calls)
        calls.result = Corrected(CorrectionResult.FULL)
        fix.takeOut(listOf(item(2)))
        assertEquals(CorrectionText.full("Dogs"), fix.notice?.text)
        calls.result = Corrected(CorrectionResult.NOT_SAVED)
        fix.takeOut(listOf(item(2)))
        assertEquals(CorrectionText.NOT_SAVED, fix.notice?.text)
        assertNull(fix.notice?.undo)
        assertEquals(listOf(id(1), id(2)), calls.grid())
        assertEquals(0, calls.changes)
        calls.result = Corrected(CorrectionResult.SAVED, CorrectionUndo.OfPeople(emptyList(), emptyList()))
        calls.undone = false
        fix.takeOut(listOf(item(2)))
        fix.undo()
        assertEquals(CorrectionText.NOT_UNDONE, fix.notice?.text)
        assertEquals(listOf(id(1)), calls.grid())
    }

    @Test
    fun takingOutOfAnOpenPersonAndUndo() {
        val calls = opened(OpenAlbum.Person(person("Anna", 1, 2, 3), key = "person:0"))
        val fix = Corrections(calls)
        fix.takeOut(listOf(item(2)))
        assertEquals(listOf("not Anna"), calls.asked)
        assertEquals(listOf(id(1), id(3)), calls.grid())
        assertEquals("Taken out of Anna", fix.notice?.text)
        fix.undo()
        assertEquals(listOf(id(1), id(2), id(3)), calls.grid())
    }

    /** A face named by hand takes nothing off the page itself: the page follows when people were worked out again. */
    @Test
    fun namingAFaceLeavesTheOpenPersonToBeWorkedOutAgain() {
        val anna = person("Anna", 1, 2, 3)
        val calls = opened(OpenAlbum.Person(anna, key = "person:0"))
        val fix = Corrections(calls)
        calls.faces = listOf(FaceInPhoto(face(1), anna))
        fix.askWho(item(1))
        fix.name("Bella")
        assertEquals(3, calls.grid().size)
        assertEquals(true, (calls.open as OpenAlbum.Person).corrected, "nobody else takes her place")
        calls.open = OpenAlbum.Person(anna, emptySet(), "person:0", corrected = true) // worked out: she is gone
        fix.undo()
        assertEquals(setOf(id(1), id(2), id(3)), calls.grid().toSet())
    }

    @Test
    fun aSheetNeverOpensAfterItsSelectionPhotoOrTabIsGone() {
        val calls = Fake()
        calls.shown = listOf(person("Anna", 1))
        calls.waiting = mutableListOf()
        val fix = Corrections(calls)
        var there = true
        fun nothing() {
            calls.letGo()
            assertNull(fix.asking)
            assertNull(fix.picking)
            assertNull(fix.notice)
        }
        // The selection ended, or the viewer moved on: before the first answer, and between the two of "Who is this?".
        fix.askPeople(listOf(item(1))) { there }
        there = false
        nothing()
        there = true
        fix.askWho(item(1)) { there }
        there = false
        nothing()
        there = true
        fix.askWho(item(1)) { there }
        calls.waiting!!.removeAt(0)()
        there = false
        nothing()
        // Another tab.
        there = true
        fix.askPeople(listOf(item(1))) { there }
        fix.close()
        nothing()
        fix.askPeople(listOf(item(1))) { there }
        calls.letGo()
        assertNotNull(fix.asking as? CorrectionAsk.Person)
    }

    @Test
    fun aHiddenPersonIsNotNamed() {
        val hidden = PersonShown(listOf(face(1)), SmartPerson("Anna", listOf(face(1).anchor), hidden = true))
        val shown = FaceInPhoto(face(1), hidden)
        assertNull(shown.name)
        assertEquals("Anna", shown.person?.name) // for the correction
        assertEquals("Anna", FaceInPhoto(face(1), person("Anna", 1)).name)
        assertNull(FaceInPhoto(face(1), null).name)
    }

    @Test
    fun whoIsThisAsksByTheNumberOfFaces() {
        val calls = Fake()
        val fix = Corrections(calls)
        calls.shown = listOf(person("Anna", 1), person(null, 2, 3))
        fix.askWho(item(1))
        assertEquals(listOf("Anna"), (fix.asking as CorrectionAsk.Person).people.map { it.name })
        calls.faces = listOf(FaceInPhoto(face(1), null))
        fix.askWho(item(1))
        assertNotNull(fix.asking as? CorrectionAsk.Who)
        fix.name("  Bella ")
        assertEquals("name Bella", calls.asked.last())
        assertEquals("Added to Bella", fix.notice?.text)
        assertNull(fix.asking)
        calls.faces = listOf(FaceInPhoto(face(1), null), FaceInPhoto(face(1), null))
        fix.askWho(item(1))
        assertEquals(2, fix.picking?.faces?.size)
        assertNull(fix.asking)
        assertNull(fix.notice)
        fix.pick(calls.faces!![1])
        fix.dismissSheet()
        assertNotNull(fix.picking)
        fix.close()
        assertNull(fix.picking)
    }

    @Test
    fun addingToACategoryFromASelection() {
        val calls = Fake()
        val fix = Corrections(calls)
        fix.askCategory(listOf(item(1), item(2)))
        fix.addToCategory("Food")
        assertEquals("2 photos added to Food", fix.notice?.text)
        assertNull(fix.asking)
        fix.dismiss()
        assertNull(fix.notice)
    }

    @Test
    fun aFaceIsMarkedWhereItsBoxIs() {
        val view = Size(1000f, 2000f)
        val marks = faceOnScreen(FaceInPhoto(face(1), null), view, 400, 400, 1f, Offset.Zero)
        assertEquals(textCornerOnScreen(100, 200, view, 400, 400, 1f, Offset.Zero), marks[0])
        assertEquals(textCornerOnScreen(400, 600, view, 400, 400, 1f, Offset.Zero), marks[2])
    }

    // An open photo's Details (Owner 2026-12-27).

    @Test
    fun aPhotosPeopleAreTheNamedOnesTheFacesOfNobodyAndNoOneHidden() {
        val anna = person("Anna", 1, 2)
        val leo = PersonShown(emptyList(), SmartPerson("Leo", emptyList(), also = listOf(id(1))), also = listOf(id(1)))
        val hidden = PersonShown(listOf(face(1)), SmartPerson("Max", listOf(face(1).anchor), hidden = true))
        val stranger = FaceInPhoto(face(1), null)
        val hers = FaceInPhoto(face(1), anna)
        val calls = Fake()
        calls.shown = listOf(anna, leo, hidden, person("Bella", 3), person(null, 1, 3))
        calls.faces = listOf(hers, stranger, FaceInPhoto(face(1), hidden))
        var got: InPhoto? = null
        Corrections(calls).whoIsIn(id(1)) { got = it }
        assertEquals(listOf("Anna" to hers, "Leo" to null), got!!.people.map { (p, f) -> p.name to f })
        assertEquals(listOf(stranger), got!!.unnamed)
        assertEquals(listOf("Anna", "Leo", "Bella"), got!!.named.map { it.name })
        calls.faces = null
        Corrections(calls).whoIsIn(id(1)) { got = it }
        assertNull(got)
    }

    @Test
    fun thisIsNotAnnaAsksWhoAndNotSureTakesHerOut() {
        val anna = person("Anna", 1, 2)
        val calls = Fake()
        val fix = Corrections(calls).also { it.inDetails = true }
        fix.askSomeone(item(1), anna, FaceInPhoto(face(1), anna), listOf(anna, person("Bella", 3)))
        fix.notSomeone()
        val who = fix.asking as CorrectionAsk.Who
        assertEquals(listOf("Bella"), who.others)
        fix.notSure()
        assertEquals(listOf("not Anna"), calls.asked)
        assertEquals("Marked as not Anna", fix.notice?.text)
        assertNotNull(fix.notice?.undo)
        assertEquals(1, fix.changes)
        fix.undo()
        assertEquals(2, fix.changes)
        fix.askUnnamed(item(1), listOf(FaceInPhoto(face(1), null)), listOf(anna))
        fix.notSure()
        assertNotNull(fix.asking, "nobody to take out")
        fix.name("Anna")
        assertEquals("Marked as Anna", fix.notice?.text)
    }

    @Test
    fun someoneWithoutAFaceInThePhotoIsTakenOutAtOnce() {
        val calls = Fake()
        val fix = Corrections(calls)
        fix.askSomeone(item(1), person("Leo", 1), null, emptyList())
        fix.notSomeone()
        assertEquals(listOf("not Leo"), calls.asked)
        assertNull(fix.asking)
    }

    /** The cross works from any page; only the category's own page loses the photo at once. */
    @Test
    fun aCategorysCrossTakesThePhotoOutWhateverIsOpen() {
        val calls = opened(dogs(1, 2))
        val fix = Corrections(calls)
        fix.takeOutOf("Food", item(1))
        assertEquals(listOf(id(1), id(2)), calls.grid())
        assertEquals("Taken out of Food", fix.notice?.text)
        fix.takeOutOf("dogs", item(1))
        assertEquals(listOf(id(2)), calls.grid())
        fix.undo()
        assertEquals(listOf(id(1), id(2)), calls.grid())
        assertEquals(listOf("remove Food", "remove dogs"), calls.asked)
    }

    @Test
    fun addToCategoryLeavesOutThoseThePhotoIsIn() {
        val fix = Corrections(Fake())
        fix.askCategory(listOf(item(1)), without = fix.categoriesOf(id(1)))
        assertEquals(listOf("Food"), (fix.asking as CorrectionAsk.Category).categories)
        // In every one there is: a new one can still be made.
        fix.askCategory(listOf(item(1)), without = listOf("Dogs", "Food"))
        assertEquals(emptyList(), (fix.asking as CorrectionAsk.Category).categories)
    }

    /** The choosing bar's one sheet, and "New name" and "Add a category" in it. */
    @Test
    fun chosenPhotosGoToSomeoneOrACategoryThatIsNotThereYet() {
        val calls = Fake()
        val fix = Corrections(calls)
        val two = listOf(item(1), item(2))
        fix.addToCategory(" Beach ", two)
        assertEquals("2 photos added to Beach", fix.notice?.text)
        fix.addToCategory("dogs", two)
        assertEquals("2 photos added to Dogs", fix.notice?.text, "one that is there, by its own name")
        fix.addToNewPerson(" Maya ", two)
        assertEquals("2 photos added to Maya", fix.notice?.text)
        fix.addToPerson(person("Leo", 3), two)
        assertEquals(listOf("new category Beach", "add Dogs", "new person Maya", "to Leo"), calls.asked)
        fix.addToCategory("  ", two)
        fix.addToNewPerson(" ", two)
        fix.addToNewPerson("Maya", emptyList())
        assertEquals(4, calls.asked.size)
        // From the question about one photo.
        calls.shown = listOf(person("Leo", 3))
        fix.askPeople(two)
        fix.addToNewPerson("Nina")
        assertEquals("new person Nina", calls.asked.last())
        assertNull(fix.asking)
    }

    @Test
    fun fullSaysWhichLimit() {
        val calls = Fake()
        calls.result = Corrected(CorrectionResult.FULL)
        val fix = Corrections(calls)
        fix.addToCategory("Beach", listOf(item(1)))
        assertEquals("Beach is full. It can hold 500 changes.", fix.notice?.text, "too many photos, not too many categories")
        calls.categories = List(39) { "C$it" } + "Dogs"
        fix.addToCategory("Beach", listOf(item(1)))
        assertEquals(com.cairnlabs.core.ui.SmartText.FULL, fix.notice?.text)
        fix.addToCategory("Dogs", listOf(item(1)))
        assertEquals("Dogs is full. It can hold 500 changes.", fix.notice?.text)
    }

    @Test
    fun whoToChooseHasTheNamedOnesOnly() {
        val calls = Fake()
        calls.shown = listOf(person("Leo", 3), person(null, 4))
        var got: List<PersonShown>? = null
        Corrections(calls).whoToChoose { got = it }
        assertEquals(listOf<String?>("Leo"), got?.map { it.name })
    }
}
