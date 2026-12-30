package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.Corrected
import com.cairnlabs.core.engine.v2.CorrectionResult
import com.cairnlabs.core.engine.v2.CorrectionUndo
import com.cairnlabs.core.engine.v2.HiddenJoin
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.nameOrAsk
import com.cairnlabs.core.engine.v2.setFacesOn
import com.cairnlabs.core.engine.v2.setPhotoSearchOn
import com.cairnlabs.core.engine.v2.setSmartPeople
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
import com.cairnlabs.core.smart.face.HiddenQuestion
import com.cairnlabs.core.smart.face.HiddenQuestion.Kind
import com.cairnlabs.core.smart.face.Naming
import com.cairnlabs.core.smart.face.PeopleNames
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.ui.PeopleText
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Nobody hidden is joined or shown again by a name without a yes (Owner 2026-12-28), with a real vault. */
class HiddenJoinsTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** One of the places a name is given: [give] it, what is [asked], its [yes] and [cancel], and [undo] after. */
    private class Place(
        val title: String,
        val question: HiddenQuestion,
        val give: () -> Unit,
        val asked: () -> HiddenQuestion?,
        val yes: () -> Unit,
        val cancel: () -> Unit,
        val undo: () -> Unit,
        val problem: () -> String?,
    )

    /** Anna has a's face, Zed (hidden) b's, and c's is nobody's. */
    private class World(val fs: MemoryFileSystem, val v: UnlockedVaultV2, val items: List<ItemV2>) : CorrectionCalls {
        val faces = items.mapIndexed { n, i -> FaceRef(i.id, 0, 0, 0, 100, 100, 95, FloatArray(FaceData.DIM).also { it[n] = 1f }) }
        fun people() = PeopleNames.resolve(faces.map { listOf(it) }, v.smartPeople)
        fun shown(name: String) = people().first { it.name == name }

        /** c's face, as a group nobody named. */
        val nobody get() = PersonShown(listOf(faces[2]), null)
        override var open: OpenAlbum? = OpenAlbum.Person(shown("Anna"), key = "page")
        val fix = Corrections(this)

        /** The vault is busy: an answer to a rename waits here. */
        var slow = false
        val late = mutableListOf<() -> Unit>()
        val names = PeoplePageNames(
            rename = { p, name, onDone -> onDone(v.nameOrAsk(Naming.Person(p, name))) },
            agree = { ask, onDone -> onDone(agreed(ask)) },
            takeBack = { undo, onDone -> onDone(v.undoCorrection(undo)) },
            peopleKept = { v.smartPeople.size },
            changed = {},
        )

        /** As the app does it: what fails, a lock included, is "not saved". */
        private fun agreed(ask: HiddenJoin) = runCatching { v.nameOrAsk(ask) }.getOrDefault(Corrected(CorrectionResult.NOT_SAVED))

        private fun place(title: String, question: HiddenQuestion, give: () -> Unit) =
            Place(title, question, give, { fix.hiddenAsk?.question }, fix::agree, fix::cancelHidden, fix::undo, { fix.notice?.text })

        fun places() = listOf(
            place("Rename on her page", HiddenQuestion(Kind.JOIN, "Zed", "Anna")) { fix.rename("zed") },
            Place("People page", HiddenQuestion(Kind.JOIN, "Zed", "Anna"), { names.name(shown("Anna"), "zed") }, { names.asking?.question }, names::agree, names::cancel, names::undo, { names.problem }),
            place("New name for chosen photos", HiddenQuestion(Kind.PHOTOS, "Zed")) { fix.addToNewPerson("zed", listOf(items[2])) },
            place("Who is this", HiddenQuestion(Kind.FACE, "Zed")) {
                fix.askWho(items[2])
                assertTrue(fix.asking is CorrectionAsk.Who)
                fix.name("zed")
            },
        )

        override fun show(open: OpenAlbum.Smart) {
            this.open = open
        }
        override val photoSearchOn = true
        override val facesOn = true
        override val categories = emptyList<String>()
        override fun categoriesOf(photo: ObjectId) = emptyList<String>()
        override val peopleKept get() = v.smartPeople.size
        override fun removeFromCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = error("not used")
        override fun addToCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = error("not used")
        override fun notThisPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = error("not used")
        override fun addToPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = error("not used")
        override fun addToNewCategory(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = error("not used")
        override fun choosePersonThumb(person: PersonShown, item: ObjectId?, onDone: (Corrected) -> Unit) = error("not used")
        override fun chooseCategoryThumb(category: String, item: ObjectId?, onDone: (Corrected) -> Unit) = error("not used")
        override fun addToNewPerson(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = onDone(v.nameOrAsk(Naming.Photos(name, photos)))
        override fun nameFace(who: FaceInPhoto, name: String, onDone: (Corrected) -> Unit) = onDone(v.nameOrAsk(Naming.Face(who, name)))
        override fun renamePerson(person: PersonShown, name: String, onDone: (Corrected) -> Unit) {
            val out = v.nameOrAsk(Naming.Person(person, name))
            if (slow) late += { onDone(out) } else onDone(out)
        }
        override fun agree(ask: HiddenJoin, onDone: (Corrected) -> Unit) = onDone(agreed(ask))
        override fun people(onDone: (List<PersonShown>?) -> Unit) = onDone(people())
        override fun facesIn(photo: ObjectId, onDone: (List<FaceInPhoto>?) -> Unit) = onDone(PeopleNames.facesIn(faces.filter { it.itemId == photo }, people()))
        override fun undo(undo: CorrectionUndo, onDone: (Boolean) -> Unit) = onDone(v.undoCorrection(undo))
        override fun changed() {}
    }

    private fun world(fs: MemoryFileSystem = MemoryFileSystem(), use: World.() -> Unit) = TestVaultsV2.create(fs).use { v ->
        val items = List(3) { v.addItem(photo(it + 1L), source(content(900, it)), null) }
        v.setPhotoSearchOn(true)
        v.setFacesOn(true)
        v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(items[0].id, 0))), SmartPerson("Zed", listOf(FaceAnchor(items[1].id, 0)), hidden = true)))
        World(fs, v, items).use()
    }

    /** [check] at each of the four places, each with a vault of its own. */
    private fun atEach(check: World.(Place) -> Unit) = repeat(4) { n -> world { check(places()[n]) } }

    private fun UnlockedVaultV2.hide(name: String, hidden: Boolean) = setSmartPeople(smartPeople.map { if (it.name == name) it.copy(hidden = hidden) else it })

    @Test
    fun eachPlaceAsksAndOnlyAYesJoins() = atEach { at ->
        val was = v.smartPeople
        at.give()
        assertEquals(at.question, at.asked(), at.title)
        assertEquals(was, v.smartPeople, "nothing before the answer: ${at.title}")
        at.yes()
        assertNull(at.asked(), at.title)
        assertTrue(v.smartPeople.none { it.hidden }, at.title)
        assertEquals(if (at.question.kind == Kind.JOIN) 1 else 2, v.smartPeople.size, at.title)
        at.undo()
        assertEquals(was, v.smartPeople, "hidden again after Undo: ${at.title}")
    }

    /** Cancel and Back are the one way out of the question (HiddenJoinsSourceTest). */
    @Test
    fun cancelAndBackChangeNothing() = atEach { at ->
        val was = v.smartPeople
        at.give()
        at.cancel()
        assertNull(at.asked(), at.title)
        at.yes()
        assertEquals(was, v.smartPeople, at.title)
        assertNull(at.problem(), at.title)
    }

    @Test
    fun aLockWhileItIsAskedChangesNothing() = atEach { at ->
        val was = v.smartPeople
        at.give()
        assertNotNull(at.asked(), at.title)
        v.close()
        // The app drops the question with the vault; a yes that was on its way does nothing either.
        at.yes()
        TestVaultsV2.open(fs).use { assertEquals(was, it.smartPeople, at.title) }
    }

    @Test
    fun shownAgainMeanwhileStillDoesWhatWasAgreed() = atEach { at ->
        at.give()
        v.hide("Zed", hidden = false)
        at.yes()
        assertNull(at.asked(), at.title)
        assertNull(at.problem()?.takeIf { it == CorrectionText.NOT_SAVED || it == PeopleText.NOT_SAVED }, at.title)
        assertEquals(if (at.question.kind == Kind.JOIN) 1 else 2, v.smartPeople.size, at.title)
    }

    /** Zed goes meanwhile: the yes was to joining Zed, not to a plain new name. */
    @Test
    fun nobodyOfThatNameAnyMoreChangesNothing() = atEach { at ->
        at.give()
        v.setSmartPeople(v.smartPeople.filter { it.name != "Zed" })
        val was = v.smartPeople
        at.yes()
        assertEquals(was, v.smartPeople, at.title)
        assertTrue(at.problem() == CorrectionText.NOT_SAVED || at.problem() == PeopleText.NOT_SAVED, at.title)
    }

    @Test
    fun hiddenMeanwhileAsksAnew() = world {
        for (at in places().take(2)) {
            at.give()
            v.hide("Anna", hidden = true)
            val was = v.smartPeople
            at.yes()
            assertEquals(HiddenQuestion(Kind.BOTH), at.asked(), at.title)
            assertEquals(was, v.smartPeople, at.title)
            // Shown while "stays hidden" is asked: that no longer holds, so it is asked as it is now.
            v.hide("Anna", hidden = false)
            at.yes()
            assertEquals(at.question, at.asked(), at.title)
            // Both shown: nobody would stay hidden, so nothing is done.
            v.hide("Anna", hidden = true)
            at.yes()
            assertEquals(HiddenQuestion(Kind.BOTH), at.asked(), at.title)
            v.hide("Anna", hidden = false)
            v.hide("Zed", hidden = false)
            at.yes()
            assertNull(at.asked(), at.title)
            assertEquals(2, v.smartPeople.size, at.title)
            v.hide("Zed", hidden = true)
        }
    }

    /** The question comes back when her page is no longer open, or the screen was left: it is not asked over another. */
    @Test
    fun aLateQuestionIsNotAskedElsewhere() {
        for (leave in listOf<World.() -> Unit>({ open = OpenAlbum.Person(nobody, key = "other") }, { open = null }, { fix.close() })) world {
            val was = v.smartPeople
            slow = true
            fix.rename("Zed")
            leave()
            val page = open
            late.single()()
            assertNull(fix.hiddenAsk)
            assertEquals(CorrectionText.NOT_SAVED, fix.notice?.text)
            assertTrue(open === page)
            assertEquals(was, v.smartPeople)
        }
        // Another page opened while it is asked: the yes joins, and leaves that page alone.
        world {
            fix.rename("Zed")
            val page = OpenAlbum.Person(nobody, key = "other").also { open = it }
            fix.agree()
            assertEquals(1, v.smartPeople.size)
            assertTrue(open === page)
        }
        // Late, but still on her page: asked as ever.
        world {
            slow = true
            fix.rename("Zed")
            late.single()()
            assertEquals(HiddenQuestion(Kind.JOIN, "Zed", "Anna"), fix.hiddenAsk?.question)
        }
    }

    /** "Who is this?" on b's face, which is kept as Zed's. */
    private fun World.nameZedsOwn(typed: String = "zed") {
        fix.askWho(items[1])
        fix.name(typed)
    }
    private val show = HiddenQuestion(Kind.SHOW, "Zed")

    @Test
    fun aFaceThatIsTheirsAlreadyOnlyShowsThemAgain() {
        for (details in listOf(false, true)) world {
            fix.inDetails = details
            val was = v.smartPeople
            nameZedsOwn()
            assertEquals(show, fix.hiddenAsk?.question)
            assertNull(fix.notice)
            assertEquals(was, v.smartPeople)
            fix.agree()
            assertEquals(was.map { it.copy(hidden = false) }, v.smartPeople, "shown again, and nothing else")
            assertEquals("Zed is shown again.", fix.notice?.text)
            fix.undo()
            assertEquals(was, v.smartPeople)
        }
    }

    @Test
    fun cancelBackAndALockLeaveThemHidden() {
        world {
            val was = v.smartPeople
            nameZedsOwn()
            fix.cancelHidden()
            fix.agree()
            assertNull(fix.hiddenAsk)
            assertNull(fix.notice)
            assertEquals(was, v.smartPeople)
        }
        world {
            val was = v.smartPeople
            nameZedsOwn()
            v.close()
            fix.agree()
            TestVaultsV2.open(fs).use { assertEquals(was, it.smartPeople) }
        }
    }

    @Test
    fun aFaceOfSomeoneShownSaysNothingChanged() {
        for (details in listOf(false, true)) world {
            fix.inDetails = details
            v.hide("Zed", hidden = false)
            val was = v.smartPeople
            nameZedsOwn()
            assertNull(fix.hiddenAsk)
            assertEquals("This face is already Zed's. Nothing changed.", fix.notice?.text)
            assertNull(fix.notice?.undo)
            assertEquals(was, v.smartPeople)
        }
        // A face that is not theirs yet is given, and says so as before.
        world {
            fix.askWho(items[2])
            fix.name("Anna")
            assertEquals("Added to Anna", fix.notice?.text)
            assertNotNull(fix.notice?.undo)
        }
    }

    @Test
    fun showAgainNeverGivesAFace() {
        // Shown meanwhile: there is nothing left to do.
        world {
            nameZedsOwn()
            v.hide("Zed", hidden = false)
            val was = v.smartPeople
            fix.agree()
            assertEquals("This face is already Zed's. Nothing changed.", fix.notice?.text)
            assertNull(fix.notice?.undo)
            assertEquals(was, v.smartPeople)
        }
        fun World.takeFace(hidden: Boolean) = v.setSmartPeople(v.smartPeople.map { if (it.name == "Zed") it.copy(anchors = listOf(FaceAnchor(items[2].id, 0)), hidden = hidden) else it })
        // Not Zed's any more: that is the other question.
        world {
            nameZedsOwn()
            takeFace(hidden = true)
            val was = v.smartPeople
            fix.agree()
            assertEquals(HiddenQuestion(Kind.FACE, "Zed"), fix.hiddenAsk?.question)
            assertEquals(was, v.smartPeople)
        }
        // Neither Zed's nor is Zed hidden: the yes said nothing about giving it.
        world {
            nameZedsOwn()
            takeFace(hidden = false)
            val was = v.smartPeople
            fix.agree()
            assertNull(fix.hiddenAsk)
            assertEquals(CorrectionText.NOT_SAVED, fix.notice?.text)
            assertEquals(was, v.smartPeople)
        }
        // And the other way: it became Zed's while giving it was asked.
        world {
            fix.askWho(items[2])
            fix.name("Zed")
            takeFace(hidden = true)
            fix.agree()
            assertEquals(show, fix.hiddenAsk?.question)
            assertTrue(v.smartPeople.last().hidden)
        }
    }

    @Test
    fun aNameTooLongIsAskedAsItWouldBeSaved() = world {
        val long = "Z".repeat(SmartPeople.MAX_NAME)
        v.setSmartPeople(v.smartPeople.map { if (it.hidden) it.copy(name = long) else it })
        val was = v.smartPeople
        for (naming in listOf(Naming.Person(shown("Anna"), long + "x"), Naming.Photos(long + "x", setOf(items[2].id)), Naming.Face(FaceInPhoto(faces[2], null), long + "x"))) {
            assertNotNull(v.nameOrAsk(naming).ask)
        }
        assertEquals(was, v.smartPeople)
    }

    @Test
    fun aHiddenOneRenamedAGroupWithNoNameAndBothHidden() = world {
        names.name(shown("Zed"), "Anna")
        assertEquals(HiddenQuestion(Kind.JOIN, "Zed", "Anna"), names.asking?.question)
        names.cancel()
        names.name(nobody, "Zed")
        assertEquals(HiddenQuestion(Kind.JOIN, "Zed", null), names.asking?.question)
        names.cancel()
        v.hide("Anna", hidden = true)
        names.name(shown("Anna"), "Zed")
        assertEquals(HiddenQuestion(Kind.BOTH), names.asking?.question)
        names.agree()
        assertTrue(v.smartPeople.single().hidden)
    }

    @Test
    fun someoneHiddenWithNoNameIsThisPerson() = world {
        v.setSmartPeople(v.smartPeople.map { if (it.hidden) it.copy(name = "") else it })
        names.name(people().first { it.hidden }, "Anna")
        assertEquals(HiddenQuestion(Kind.JOIN, null, "Anna"), names.asking?.question)
    }

    @Test
    fun nothingIsAskedWhereNobodyHiddenIsJoined() = world {
        names.name(shown("Anna"), "Mia")
        assertNull(names.asking)
        assertEquals("Renamed to Mia", names.notice?.text)
        names.undo()
        assertEquals("Anna", v.smartPeople.first().name)
        names.name(shown("Zed"), "Zoe")
        assertNull(names.asking)
        assertTrue(v.smartPeople.last().let { it.name == "Zoe" && it.hidden }, "a rename alone leaves them hidden")
        names.name(nobody, "Leo")
        assertEquals("Marked as Leo", names.notice?.text)
        names.name(shown("Leo"), "Mia")
        names.name(shown("Mia"), "anna")
        assertNull(names.asking)
        assertEquals("Joined with anna", names.notice?.text)
        assertEquals(CorrectionResult.NOT_SAVED, v.nameOrAsk(Naming.Photos("Zoe", setOf(ObjectId.of(ByteArray(16) { 1 })))).also { assertNull(it.ask) }.result)
    }

    @Test
    fun everySentence() {
        fun all(q: HiddenQuestion) = listOf(HiddenText.title(q), HiddenText.text(q), HiddenText.yes(q))
        assertEquals(listOf("Zed is hidden", "Joining them shows Zed's photos again, together with Anna's.", "Join and show"), all(HiddenQuestion(Kind.JOIN, "Zed", "Anna")))
        assertEquals(listOf("Zed is hidden", "Joining them shows Zed's photos again, together with these.", "Join and show"), all(HiddenQuestion(Kind.JOIN, "Zed")))
        assertEquals(listOf("This person is hidden", "Joining them shows this person's photos again, together with Anna's.", "Join and show"), all(HiddenQuestion(Kind.JOIN, null, "Anna")))
        assertEquals(listOf("Zed is hidden", "Adding to Zed shows all of Zed's photos again.", "Add and show"), all(HiddenQuestion(Kind.PHOTOS, "Zed")))
        assertEquals(listOf("Zed is hidden", "Giving this face to Zed shows all of Zed's photos again.", "Add and show"), all(HiddenQuestion(Kind.FACE, "Zed")))
        assertEquals(listOf("Zed is hidden", "This face is already Zed's. Do you want to show all of Zed's photos again?", "Show again"), all(show))
        assertEquals(listOf("Both are hidden", "They become one person, who stays hidden.", "Join"), all(HiddenQuestion(Kind.BOTH)))
        assertEquals("Cancel", HiddenText.CANCEL)
    }
}
