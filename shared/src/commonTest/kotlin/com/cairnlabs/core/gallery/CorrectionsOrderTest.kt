package com.cairnlabs.core.gallery

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.Corrected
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
import com.cairnlabs.core.engine.v2.corrected
import com.cairnlabs.core.engine.v2.nameFace
import com.cairnlabs.core.engine.v2.notThisPerson
import com.cairnlabs.core.engine.v2.photoSearchOn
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
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.smart.face.FaceData
import com.cairnlabs.core.smart.face.FaceInPhoto
import com.cairnlabs.core.smart.face.FaceIndex
import com.cairnlabs.core.smart.face.FoundFace
import com.cairnlabs.core.smart.face.PeopleNames
import com.cairnlabs.core.smart.face.PersonShown
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Corrections made and undone quickly, with a real vault and real grouping. Saving and reading who is who have a worker
 * each, as in the app (AndroidAppHost's `correct`, `undoCorrection`, `facesIn` and `people`), so either may be first; each
 * test tries many orders. What the owner did last is what is kept and shown.
 */
class CorrectionsOrderTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    /** The host's three threads as queues; [orders] says whose task runs next. */
    private class Host(val vault: UnlockedVaultV2, val index: FaceIndex, val orders: Random) : CorrectionCalls {
        val saving = ArrayDeque<() -> Unit>()
        val reading = ArrayDeque<() -> Unit>()
        val main = ArrayDeque<() -> Unit>()

        /** What the albums show. */
        var shown: List<PersonShown> = emptyList()

        override val open: OpenAlbum? = null
        override fun show(open: OpenAlbum.Smart) = error("no page is open")
        override val photoSearchOn get() = vault.photoSearchOn
        override val facesOn = true
        override val categories get() = vault.smartCategories.map { it.name }
        override fun categoriesOf(photo: ObjectId) = emptyList<String>()
        override val peopleKept get() = vault.smartPeople.size
        override fun changed() {}

        private fun people(kept: List<SmartPerson> = vault.smartPeople) = index.people(kept, fresh = false)

        private fun loadPeople() {
            val kept = vault.smartPeople
            val found = people(kept)
            main += { if (vault.smartPeople != kept) reading += ::loadPeople else shown = found }
        }

        private fun correct(onDone: (Corrected) -> Unit, change: () -> Corrected) {
            saving += {
                val out = corrected(change)
                main += {
                    onDone(out)
                    if (out.undo != null) reading += ::loadPeople
                }
            }
        }

        override fun removeFromCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = correct(onDone) { vault.removeFromCategory(category, photos) }
        override fun addToCategory(category: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = correct(onDone) { vault.addToCategory(category, photos) }
        override fun notThisPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = correct(onDone) { vault.notThisPerson(person, photos) }
        override fun addToPerson(person: PersonShown, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = correct(onDone) { vault.addToPerson(person, photos) }
        override fun addToNewPerson(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = correct(onDone) { vault.addToNewPerson(name, photos) }
        override fun addToNewCategory(name: String, photos: Set<ObjectId>, onDone: (Corrected) -> Unit) = correct(onDone) { vault.addToNewCategory(name, photos) }
        override fun nameFace(who: FaceInPhoto, name: String, onDone: (Corrected) -> Unit) = correct(onDone) { vault.nameFace(who, name) }
        override fun renamePerson(person: PersonShown, name: String, onDone: (Corrected) -> Unit) = correct(onDone) { vault.renamePerson(person, name) }
        override fun choosePersonThumb(person: PersonShown, item: ObjectId?, onDone: (Corrected) -> Unit) = correct(onDone) { vault.choosePersonThumb(person, item) }
        override fun chooseCategoryThumb(category: String, item: ObjectId?, onDone: (Corrected) -> Unit) = correct(onDone) { vault.chooseCategoryThumb(category, item) }
        override fun undo(undo: CorrectionUndo, onDone: (Boolean) -> Unit) {
            saving += {
                val ok = vault.undoCorrection(undo)
                main += {
                    onDone(ok)
                    if (ok) reading += ::loadPeople
                }
            }
        }
        override fun people(onDone: (List<PersonShown>?) -> Unit) {
            reading += { people().let { main += { onDone(it) } } }
        }
        override fun facesIn(photo: ObjectId, onDone: (List<FaceInPhoto>?) -> Unit) {
            reading += { PeopleNames.facesIn(index.facesOf(photo), people()).let { main += { onDone(it) } } }
        }

        /** Runs one waiting task; false when there is none. */
        fun step(): Boolean {
            val busy = listOf(saving, reading, main).filter { it.isNotEmpty() }
            if (busy.isEmpty()) return false
            busy[orders.nextInt(busy.size)].removeFirst()()
            return true
        }

        fun settle() {
            while (step()) Unit
        }

        /** Runs until [seen], as the owner waits for it. */
        fun until(what: String, seen: () -> Boolean) {
            while (!seen()) assertTrue(step(), "never came: $what")
        }

        /** The owner taps on after a while, or at once. */
        fun pause() = repeat(orders.nextInt(4)) { step() }
    }

    private fun found(person: Int, x: Int = 1000) =
        FoundFace(x, 1000, 9000, 9000, 95, FaceData.normalise(FloatArray(FaceData.DIM) { if (it % 4 == person) 1f else 0.01f }))

    /**
     * Photos: 0, the beanie, is Test Anna's; 1, the hug, is nobody's; 2 and 3 are one person nobody named; 4 is Bella's;
     * 5 has no face; 6 has two faces, nobody's.
     */
    private fun orders(test: (Host, Corrections, List<ItemV2>) -> Unit) = TestVaultsV2.create(MemoryFileSystem()).use { v ->
        repeat(7) { v.addItem(photo(it + 1L), source(content(900, it)), null) }
        val items = v.items.sortedBy { it.addedAt }
        v.setPhotoSearchOn(true)
        v.setFacesOn(true)
        val centres = listOf(0, 1, 2, 2, 3)
        val index = FaceIndex()
        val faces = centres.withIndex().associate { (i, p) -> items[i].id to FaceData.encode(listOf(found(p))) } +
            (items[6].id to FaceData.encode(listOf(found(1), found(1, x = 30000)).mapIndexed { i, f ->
                FoundFace(f.x, f.y, f.w, f.h, f.score, FaceData.normalise(FloatArray(FaceData.DIM) { d -> if (d % 7 == i) 1f else -0.1f }))
            }))
        index.load(faces)
        val people = listOf(SmartPerson("Test Anna", listOf(FaceAnchor(items[0].id, 0))), SmartPerson("Bella", listOf(FaceAnchor(items[4].id, 0))))
        for (seed in 0 until 80) {
            v.setSmartPeople(people)
            val host = Host(v, index, Random(seed))
            try {
                test(host, Corrections(host), items)
            } catch (e: AssertionError) {
                throw AssertionError("order $seed: ${e.message}", e)
            }
        }
    }

    private fun Corrections.choose(host: Host, photo: ItemV2, name: String, face: Int = 0) {
        askWho(photo)
        host.until("the question") { asking != null || picking != null }
        picking?.let { pick(it.faces[face]) }
        assertTrue(name in (asking as CorrectionAsk.Who).others, "$name is not offered")
        host.pause()
        name(name)
    }

    private fun Corrections.undoIt(host: Host, said: String) {
        host.until(said) { notice?.undo != null }
        assertEquals(said, notice?.text)
        host.pause()
        undo()
        host.pause()
    }

    private fun Host.of(name: String) = shown.first { it.name == name }.photos

    @Test
    fun aFaceAddedAgainRightAfterItsUndoIsThatPersons() = orders { host, fix, items ->
        for (n in listOf(1, 2, 4, 6)) {
            fix.choose(host, items[n], "Test Anna")
            fix.undoIt(host, "Added to Test Anna")
            fix.choose(host, items[n], "Test Anna")
            host.settle()
            assertEquals("Added to Test Anna", fix.notice?.text)
            assertTrue(FaceAnchor(items[n].id, 0) in host.vault.smartPeople.first { it.name == "Test Anna" }.anchors, "photo $n is kept")
            assertTrue(items[n].id in host.of("Test Anna"), "photo $n is shown")
            fix.undoIt(host, "Added to Test Anna")
            host.settle()
            assertFalse(items[n].id in host.of("Test Anna"), "photo $n is taken back")
        }
        assertEquals(setOf(items[4].id), host.of("Bella"))
    }

    /** The other way round: asked while the first one is still being saved. */
    @Test
    fun aFaceGivenToSomeoneElseWhileTheFirstIsSavedIsTheirs() = orders { host, fix, items ->
        for (n in listOf(1, 2, 6)) {
            fix.choose(host, items[n], "Test Anna")
            host.pause()
            fix.choose(host, items[n], "Bella")
            host.settle()
            assertTrue(items[n].id in host.of("Bella"))
            assertFalse(items[n].id in host.of("Test Anna"))
        }
    }

    /** Undo of the first one while the faces of the next question are marked: they are from before it, so they go. */
    @Test
    fun anUndoLeavesNoFacesMarkedFromBeforeIt() = orders { host, fix, items ->
        fix.choose(host, items[6], "Test Anna")
        fix.askWho(items[6])
        host.until("the marked faces") { fix.picking != null }
        fix.undoIt(host, "Added to Test Anna")
        assertEquals(null, fix.picking)
        fix.choose(host, items[6], "Test Anna")
        host.settle()
        assertTrue(items[6].id in host.of("Test Anna"))
    }

    @Test
    fun aPhotoAddedWholeRightAfterItsUndoIsThatPersons() = orders { host, fix, items ->
        fun add() {
            fix.askWho(items[5])
            host.until("the question") { fix.asking != null }
            fix.addToPerson((fix.asking as CorrectionAsk.Person).people.first { it.name == "Test Anna" })
        }
        add()
        fix.undoIt(host, "Added to Test Anna")
        add()
        host.settle()
        assertTrue(items[5].id in host.of("Test Anna"))
    }

    @Test
    fun aPhotoPutInACategoryAgainRightAfterItsUndoIsInIt() = orders { host, fix, items ->
        fun kept() = host.vault.smartCategories.first { it.name == "Pets" }.added
        fun add() {
            fix.askCategory(listOf(items[1]))
            fix.addToCategory("Pets")
        }
        add()
        fix.undoIt(host, "Added to Pets")
        add()
        host.settle()
        assertEquals(listOf(items[1].id), kept())
        assertNotNull(fix.notice?.undo)
        fix.undo()
        host.settle()
        assertEquals(emptyList(), kept())
    }
}
