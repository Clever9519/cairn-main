package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.Corrected
import com.cairnlabs.core.engine.v2.CorrectionResult
import com.cairnlabs.core.engine.v2.CorrectionUndo
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.addToCategory
import com.cairnlabs.core.engine.v2.addToNewCategory
import com.cairnlabs.core.engine.v2.addToNewPerson
import com.cairnlabs.core.engine.v2.addToPerson
import com.cairnlabs.core.engine.v2.chooseCategoryThumb
import com.cairnlabs.core.engine.v2.choosePersonThumb
import com.cairnlabs.core.engine.v2.editSmartPeople
import com.cairnlabs.core.engine.v2.nameFace
import com.cairnlabs.core.engine.v2.notThisPerson
import com.cairnlabs.core.engine.v2.removeFromCategory
import com.cairnlabs.core.engine.v2.renamePerson
import com.cairnlabs.core.engine.v2.setFacesOn
import com.cairnlabs.core.engine.v2.setPhotoSearchOn
import com.cairnlabs.core.engine.v2.setSmartPeople
import com.cairnlabs.core.engine.v2.smartCategories
import com.cairnlabs.core.engine.v2.smartPeople
import com.cairnlabs.core.engine.v2.undoCorrection
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.smart.face.FaceData
import com.cairnlabs.core.smart.face.FaceInPhoto
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.smart.face.PeopleNames
import com.cairnlabs.core.smart.face.PersonShown
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A person's page still holds the faces of a moment ago until who is who has been worked out again (Owner 2026-12-28). What
 * is done on it then, with a real vault, never brings back what the owner corrected meanwhile.
 */
class CorrectionsOldPageTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun vault(photos: Int, use: (UnlockedVaultV2, List<ItemV2>) -> Unit) = TestVaultsV2.create(MemoryFileSystem()).use { v ->
        val items = List(photos) { v.addItem(photo(it + 1L), source(content(900, it)), null) }
        v.setPhotoSearchOn(true)
        v.setFacesOn(true)
        use(v, items)
    }

    /** Every face looks like the same person, so grouping alone never tells them apart. */
    private fun face(photo: ItemV2) = FaceRef(photo.id, 0, 0, 0, 100, 100, 95, FloatArray(FaceData.DIM).also { it[0] = 1f })
    private fun anchor(photo: ItemV2) = FaceAnchor(photo.id, 0)
    private fun UnlockedVaultV2.person(name: String) = smartPeople.first { it.name == name }

    /** The page of [name] (null: the one group nobody named), which only [workOut] makes anew. */
    private class Page(val v: UnlockedVaultV2, private val faces: List<FaceRef>, name: String?) : CorrectionCalls {
        fun people() = PeopleNames.resolve(listOf(faces), v.smartPeople)
        fun photosOf(name: String) = people().firstOrNull { it.name == name }?.photos.orEmpty()
        override var open: OpenAlbum? = OpenAlbum.Person(people().first { it.name == name }, key = "page")
        val shown get() = (open as OpenAlbum.Person).shown
        fun workOut() {
            open = OpenAlbum.Person(people().first { it.name == shown.name }, key = "page")
        }

        override fun show(open: OpenAlbum.Smart) {
            this.open = open
        }
        override val photoSearchOn = true
        override val facesOn = true
        override val categories get() = v.smartCategories.map { it.name }
        override fun categoriesOf(photo: ObjectId) = emptyList<String>()
        override val peopleKept get() = v.smartPeople.size
        override fun removeFromCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = onDone(v.removeFromCategory(category, photos))
        override fun addToCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = onDone(v.addToCategory(category, photos))
        override fun notThisPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = onDone(v.notThisPerson(person, photos))
        override fun addToPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = onDone(v.addToPerson(person, photos))
        override fun addToNewPerson(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = onDone(v.addToNewPerson(name, photos))
        override fun addToNewCategory(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = onDone(v.addToNewCategory(name, photos))
        override fun nameFace(who: FaceInPhoto, name: String, onDone: (Corrected) -> Unit) = onDone(v.nameFace(who, name))
        override fun renamePerson(person: PersonShown, name: String, onDone: (Corrected) -> Unit) = onDone(v.renamePerson(person, name))
        override fun choosePersonThumb(person: PersonShown, item: ObjectId?, onDone: (Corrected) -> Unit) = onDone(v.choosePersonThumb(person, item))
        override fun chooseCategoryThumb(category: String, item: ObjectId?, onDone: (Corrected) -> Unit) = onDone(v.chooseCategoryThumb(category, item))
        override fun people(onDone: (List<PersonShown>?) -> Unit) = onDone(people())
        override fun facesIn(photo: ObjectId, onDone: (List<FaceInPhoto>?) -> Unit) = onDone(PeopleNames.facesIn(faces.filter { it.itemId == photo }, people()))
        override fun undo(undo: CorrectionUndo, onDone: (Boolean) -> Unit) = onDone(v.undoCorrection(undo))
        override fun changed() {}
    }

    /** Anna has a's face and, by grouping, b's; Leo has c whole. b was just taken out of Anna on her page. */
    private fun afterNotAnna(use: (UnlockedVaultV2, List<ItemV2>, Page, Corrections) -> Unit) = vault(4) { v, items ->
        val (a, b, c) = items
        v.setSmartPeople(listOf(SmartPerson("Anna", listOf(anchor(a))), SmartPerson("Leo", emptyList(), also = listOf(c.id))))
        val page = Page(v, listOf(face(a), face(b)), "Anna")
        assertEquals(setOf(a.id, b.id), page.photosOf("Anna"))
        val fix = Corrections(page)
        fix.takeOut(listOf(b))
        assertEquals(listOf(anchor(b)), v.person("Anna").notFaces)
        assertTrue(page.shown.faces.any { it.itemId == b.id }, "the page has not caught up")
        use(v, items, page, fix)
    }

    @Test
    fun aRenameChangesTheNameAlone() = afterNotAnna { v, (_, b), page, fix ->
        val was = v.person("Anna")
        fix.rename("Maya")
        assertEquals(was.copy(name = "Maya"), v.person("Maya"))
        assertFalse(b.id in page.photosOf("Maya"))
        page.workOut()
        fix.rename("Mia")
        assertEquals(was.copy(name = "Mia"), v.person("Mia"))
    }

    @Test
    fun aJoinKeepsWhatWasTakenOut() = afterNotAnna { v, (a, b, c), page, fix ->
        fix.rename("Leo")
        assertEquals(SmartPerson("Leo", listOf(anchor(a)), notFaces = listOf(anchor(b)), also = listOf(c.id)), v.smartPeople.single())
        assertEquals(setOf(a.id, c.id), page.photosOf("Leo"))
    }

    @Test
    fun aFaceGivenToSomeoneElseStaysTheirs() = vault(3) { v, (a, b, c) ->
        v.setSmartPeople(listOf(SmartPerson("Anna", listOf(anchor(a))), SmartPerson("Bo", emptyList(), also = listOf(c.id))))
        val page = Page(v, listOf(face(a), face(b)), "Anna")
        v.nameFace(FaceInPhoto(face(b), page.shown), "Bo")
        val fix = Corrections(page)
        fix.rename("Maya")
        assertEquals(setOf(b.id, c.id), page.photosOf("Bo"))
        assertEquals(SmartPerson("Maya", listOf(anchor(a)), notFaces = listOf(anchor(b))), v.person("Maya"))
    }

    @Test
    fun hidingFromAnOldPageHidesHerAlone() = afterNotAnna { v, _, page, _ ->
        val was = v.person("Anna")
        v.editSmartPeople { PeopleNames.withHidden(it, page.shown, hidden = true) }
        assertEquals(was.copy(hidden = true), v.person("Anna"))
    }

    /** When her last kept face goes, another one takes its place: never one that was taken out before, or someone else's. */
    @Test
    fun theFaceThatTakesOverIsStillHers() = vault(4) { v, (a, b, c, d) ->
        v.setSmartPeople(listOf(SmartPerson("Anna", listOf(anchor(a))), SmartPerson("Bo", emptyList(), also = listOf(d.id))))
        val page = Page(v, listOf(face(a), face(b), face(c), face(d)), "Anna")
        val fix = Corrections(page)
        fix.takeOut(listOf(b))
        v.nameFace(FaceInPhoto(face(c), page.shown), "Bo")
        fix.takeOut(listOf(a))
        assertEquals(listOf(anchor(d)), v.person("Anna").anchors)
        assertEquals(setOf(anchor(a), anchor(b), anchor(c)), v.person("Anna").notFaces.toSet())
        assertTrue(c.id in page.photosOf("Bo"))
        // The same when it goes to someone else.
        v.nameFace(FaceInPhoto(face(d), page.shown), "Bo")
        assertFalse(v.smartPeople.any { it.name == "Anna" }, "nothing of hers is left")
    }

    /** Someone with no name whose group was named meanwhile is that one now. */
    @Test
    fun aGroupNamedMeanwhileIsNotNamedAgain() = vault(25) { v, items ->
        val page = Page(v, items.map(::face), null)
        val fix = Corrections(page)
        v.nameFace(FaceInPhoto(face(items[24]), page.shown), "Bo")
        val named = v.smartPeople
        assertEquals(SmartPeople.MAX_ANCHORS, named.single().anchors.size)
        assertEquals(CorrectionResult.NOT_SAVED, v.renamePerson(page.shown, "Cy").result)
        fix.rename("Cy")
        assertEquals(CorrectionText.NOT_SAVED, fix.notice?.text)
        v.editSmartPeople { PeopleNames.withHidden(it, page.shown, hidden = true) }
        assertEquals(named, v.smartPeople)
        // "Who is this?" from the same moment moves the one face, not the group.
        v.nameFace(FaceInPhoto(face(items[24]), page.shown), "Di")
        assertEquals(listOf(anchor(items[24])), v.person("Di").anchors)
        assertEquals(named.single().anchors - anchor(items[24]), v.person("Bo").anchors)
    }

    // ---- Choose thumbnail, a video by hand and Undo: they use her as she is kept now ----

    @Test
    fun aThumbnailAndAPhotoByHandChangeNothingElse() = afterNotAnna { v, (a, b, c, d), page, fix ->
        val was = v.person("Anna")
        fix.chooseThumb(a)
        assertEquals(was.copy(thumb = a.id), v.person("Anna"))
        v.addToPerson(page.shown, listOf(d.id))
        assertEquals(was.copy(thumb = a.id, also = listOf(d.id)), v.person("Anna"))
        fix.chooseThumb(null)
        assertEquals(was.copy(also = listOf(d.id)), v.person("Anna"))
        assertEquals(setOf(a.id, d.id), page.photosOf("Anna"))
        // And after a rename the page does not know of.
        v.renamePerson(page.shown, "Ann")
        v.choosePersonThumb(page.shown, a.id)
        v.addToPerson(page.shown, listOf(c.id))
        assertEquals(was.copy(name = "Ann", thumb = a.id, also = listOf(c.id, d.id)), v.person("Ann"))
        assertFalse(b.id in page.photosOf("Ann"))
    }

    @Test
    fun anUndoGivesBackOnlyWhatItsOwnChangeDid() = afterNotAnna { v, (a, b, _, d), page, fix ->
        val was = v.smartPeople
        for (change in listOf<() -> Unit>({ fix.rename("Maya") }, { fix.rename("Leo") }, { fix.chooseThumb(a) }, { fix.addToPerson(page.shown, listOf(d)) })) {
            change()
            assertTrue(v.smartPeople != was)
            fix.undo()
            assertEquals(was, v.smartPeople)
            assertFalse(b.id in page.photosOf("Anna"))
        }
        // Corrected again since: an older Undo changes nothing.
        val old = v.renamePerson(page.shown, "Maya").undo!!
        v.notThisPerson(page.shown, listOf(d.id, a.id))
        val now = v.smartPeople
        assertFalse(v.undoCorrection(old))
        assertEquals(now, v.smartPeople)
    }
}
