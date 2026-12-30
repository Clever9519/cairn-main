package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.FolderSetSource
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.format.v2.FaceAnchor
import com.cairnlabs.core.format.v2.SmartCategories
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.format.v2.SmartCorrections
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartPerson
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.smart.face.FaceData
import com.cairnlabs.core.smart.face.FaceInPhoto
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.smart.face.FoundFace
import com.cairnlabs.core.smart.face.PeopleNames
import com.cairnlabs.core.smart.face.PersonShown
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the owner corrects by hand, in the engine (§27.8, §27.9; docs/SMART_CORRECTIONS_SPEC.md, Owner 2026-12-26). */
class SmartCorrectionsTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val faces = SmartShard.KIND_FACES
    private val now = 1_800_000_000_000L
    private val newPin = "5555".encodeToByteArray()

    /** A vault with [photos] photos, photo search and faces on. */
    private fun vault(fs: MemoryFileSystem, photos: Int, use: (UnlockedVaultV2, List<ObjectId>) -> Unit) = TestVaultsV2.create(fs).use { v ->
        val ids = List(photos) { v.addItem(photo(it + 1L), source(content(900, it)), null).id }
        v.setPhotoSearchOn(true)
        v.setFacesOn(true)
        use(v, ids)
    }

    private fun UnlockedVaultV2.category(name: String) = smartCategories.first { it.name == name }
    private fun UnlockedVaultV2.person(name: String) = smartPeople.first { it.name == name }
    private fun face(photo: ObjectId, index: Int = 0) = FaceRef(photo, index, 0, 0, 100, 100, 95, FloatArray(FaceData.DIM))
    private fun shown(p: SmartPerson, vararg on: ObjectId) = PersonShown(on.map { face(it) }, p, p.also)

    /** [change] is one commit that is nothing to back up or send. */
    private fun UnlockedVaultV2.once(result: CorrectionResult = CorrectionResult.SAVED, change: UnlockedVaultV2.() -> Corrected): Corrected {
        val (generation, content) = manifest.generation to manifest.contentGeneration
        val out = change()
        assertEquals(result, out.result)
        assertEquals(generation + if (result == CorrectionResult.SAVED) 1 else 0, manifest.generation)
        assertEquals(content, manifest.contentGeneration)
        assertEquals(result == CorrectionResult.SAVED, out.undo != null)
        return out
    }

    @Test
    fun aPhotoLeavesACategoryAndComesBack() = vault(MemoryFileSystem(), 3) { v, (a, b, c) ->
        assertFalse(v.manifest.smart!!.categoriesChosen)
        val out = v.once { removeFromCategory("pets", listOf(a, b)) }
        assertTrue(v.manifest.smart!!.categoriesChosen, "the list is the owner's now")
        assertEquals(SmartCategories.DEFAULTS.map { it.name }, v.smartCategories.map { it.name })
        assertEquals(listOf(a, b), v.category("Pets").removed)
        // Put in again: no longer taken out; and the reverse.
        v.once { addToCategory("Pets", listOf(b, c)) }
        assertEquals(listOf(b, c) to listOf(a), v.category("Pets").let { it.added to it.removed })
        v.once { addToCategory("Pets", listOf(a)) }
        assertEquals(listOf(a, b, c), v.category("Pets").added, "the newest first")
        v.once { removeFromCategory("Pets", listOf(b)) }
        assertEquals(listOf(a, c) to listOf(b), v.category("Pets").let { it.added to it.removed })
        // An older Undo no longer fits what is there: nothing changes.
        assertFalse(v.undoCorrection(out.undo!!))
        // The same again is no commit.
        val generation = v.manifest.generation
        assertEquals(CorrectionResult.SAVED, v.removeFromCategory("Pets", listOf(b)).also { assertNull(it.undo) }.result)
        assertEquals(CorrectionResult.SAVED, v.addToCategory("Pets", listOf(ObjectId.of(ByteArray(16) { 1 }))).result, "a photo that is not here is left out")
        assertEquals(CorrectionResult.NOT_SAVED, v.addToCategory("Nothing", listOf(b)).result)
        assertEquals(generation, v.manifest.generation)
    }

    @Test
    fun undoOfTheFirstOneGivesTheAppsOwnCategoriesBack() = vault(MemoryFileSystem(), 2) { v, (a, _) ->
        val undo = v.once { addToCategory("Food", listOf(a)) }.undo!!
        val generation = v.manifest.generation
        assertTrue(v.undoCorrection(undo))
        assertEquals(generation + 1, v.manifest.generation, "one commit")
        assertFalse(v.manifest.smart!!.categoriesChosen)
        assertEquals(SmartCategories.DEFAULTS, v.smartCategories)
        assertFalse(v.undoCorrection(undo), "once")
    }

    @Test
    fun theListsHoldFiveHundredAndSaySo() = vault(MemoryFileSystem(), 1) { v, (a) ->
        // Ids are only of items here, so the lists are filled under the reader's limit and the last one is refused.
        val many = List(SmartCorrections.MAX) { ObjectId.of(ByteArray(16) { i -> if (i < 2) (it shr (8 * i)).toByte() else 3 }) }
        v.commitSmart { it.copy(categories = listOf(SmartCategory("Pets", "", many, emptyList())), categoriesChosen = true, people = listOf(SmartPerson("Anna", listOf(FaceAnchor(a, 0)), also = many), SmartPerson("Bo", listOf(FaceAnchor(a, 1)), notFaces = many.map { FaceAnchor(it, 0) }))) }
        v.once(CorrectionResult.FULL) { addToCategory("Pets", listOf(a)) }
        v.once(CorrectionResult.FULL) { addToPerson(shown(v.person("Anna")), listOf(a)) }
        v.once(CorrectionResult.FULL) { notThisPerson(shown(v.person("Bo")), listOf(a)) }
        v.once { removeFromCategory("Pets", listOf(a)) }
    }

    @Test
    fun aFaceTakenOutOfAPersonAndAPhotoAdded() = vault(MemoryFileSystem(), 4) { v, (a, b, c, d) ->
        v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(a, 0), FaceAnchor(b, 0)))))
        val anna = shown(v.person("Anna"), a, b, c)
        val undo = v.once { notThisPerson(anna, listOf(a, c)) }.undo!!
        assertEquals(SmartPerson("Anna", listOf(FaceAnchor(b, 0)), notFaces = listOf(FaceAnchor(a, 0), FaceAnchor(c, 0))), v.person("Anna"))
        // The page may still hold her as she was before.
        v.once { addToPerson(anna, listOf(d, a)) }
        assertEquals(listOf(d, a) to listOf(FaceAnchor(c, 0)), v.person("Anna").let { it.also to it.notFaces }, "added again: a's face is no longer taken out")
        v.once { notThisPerson(shown(v.person("Anna"), b, a), listOf(d)) }
        assertEquals(listOf(a), v.person("Anna").also)
        assertFalse(v.undoCorrection(undo))
        // Every face of hers taken out, but a photo added by hand stays hers.
        val all = v.once { notThisPerson(shown(v.person("Anna"), b), listOf(b)) }.undo!!
        assertEquals(emptyList(), v.person("Anna").anchors)
        // With that gone too, she is.
        val last = v.once { notThisPerson(shown(v.person("Anna")), listOf(a)) }.undo!!
        assertEquals(emptyList(), v.smartPeople)
        assertTrue(v.undoCorrection(last) && v.undoCorrection(all))
        assertEquals(listOf(FaceAnchor(b, 0)), v.person("Anna").anchors)
        // Nobody named: there is nobody to correct.
        assertEquals(CorrectionResult.NOT_SAVED, v.addToPerson(PersonShown(listOf(face(c)), null), listOf(d)).result)
    }

    /** "New name" and "Add a category" for chosen photos (design 3.9). */
    @Test
    fun chosenPhotosMakeANewPersonAndUndoTakesThemBack() = vault(MemoryFileSystem(), 3) { v, (a, b, c) ->
        val undo = v.once { addToNewPerson(" Maya ", listOf(a, b)) }.undo!!
        assertEquals(listOf(SmartPerson("Maya", emptyList(), also = listOf(a, b))), v.smartPeople)
        assertEquals(setOf(a, b), PeopleNames.resolve(emptyList(), v.smartPeople).single().photos, "shown with no face known")
        assertTrue(v.undoCorrection(undo))
        assertEquals(emptyList(), v.smartPeople)
        // The name is there already, hidden: the same person gets them, and shows again.
        v.setSmartPeople(listOf(SmartPerson("Maya", listOf(FaceAnchor(a, 0)), hidden = true)))
        v.once { addToNewPerson("maya", listOf(c)) }
        assertEquals(listOf(SmartPerson("Maya", listOf(FaceAnchor(a, 0)), also = listOf(c))), v.smartPeople)
        assertEquals(CorrectionResult.NOT_SAVED, v.addToNewPerson("  ", listOf(a)).result)
        assertEquals(CorrectionResult.NOT_SAVED, v.addToNewPerson("Leo", listOf(ObjectId.of(ByteArray(16) { 1 }))).result, "nothing that is here")
        v.setSmartPeople((1..200).map { SmartPerson("P$it", listOf(FaceAnchor(a, 5))) })
        v.once(CorrectionResult.FULL) { addToNewPerson("One more", listOf(a)) }
        v.setFacesOn(false)
        assertEquals(CorrectionResult.NOT_SAVED, v.addToNewPerson("Leo", listOf(a)).result)
    }

    @Test
    fun chosenPhotosMakeANewCategoryAndUndoGivesTheListBack() = vault(MemoryFileSystem(), 2) { v, (a, b) ->
        val undo = v.once { addToNewCategory(" beach ", listOf(a, b)) }.undo!!
        assertEquals(SmartCategory("beach", "beach\nsea", listOf(a, b)), v.smartCategories.last(), "a suggested name brings its words")
        assertEquals(SmartCategories.DEFAULTS, v.smartCategories.dropLast(1))
        assertTrue(v.undoCorrection(undo))
        assertFalse(v.manifest.smart!!.categoriesChosen)
        assertEquals(SmartCategories.DEFAULTS, v.smartCategories)
        assertFalse(v.undoCorrection(undo), "once")
        v.once { addToNewCategory("PETS", listOf(a)) }
        assertEquals(listOf(a), v.category("Pets").added, "one that is there gets them")
        assertEquals(CorrectionResult.NOT_SAVED, v.addToNewCategory(" ", listOf(a)).result)
        v.setSmartCategories(List(SmartCategories.MAX) { SmartCategory("C$it") })
        v.once(CorrectionResult.FULL) { addToNewCategory("One more", listOf(a)) }
        v.setPhotoSearchOn(false)
        assertEquals(CorrectionResult.NOT_SAVED, v.addToNewCategory("Trips", listOf(a)).result)
    }

    // ---- Rename on a person's page, and Choose thumbnail (docs/PLAN_PEOPLE_CATEGORY_MENU.md, Owner 2026-12-28) ----

    @Test
    fun aRenameSaysWhomItLeavesAndCanBeUndone() = vault(MemoryFileSystem(), 3) { v, (a, b, c) ->
        v.addToNewPerson("Maya", listOf(a))
        v.choosePersonThumb(shown(v.person("Maya")), a)
        v.setSmartPeople(v.smartPeople + SmartPerson("Leo", listOf(FaceAnchor(b, 0)), also = listOf(c), thumb = b))
        val before = v.smartPeople
        val out = v.once { renamePerson(shown(person("Maya")), " Mia ") }
        assertEquals(SmartPerson("Mia", emptyList(), also = listOf(a), thumb = a), v.person("Mia"), "a rename keeps the thumbnail")
        assertEquals(v.person("Mia") to false, out.renamed?.let { it.person to it.joined })
        assertTrue(v.undoCorrection(out.undo!!))
        assertEquals(before, v.smartPeople)
        // The name of someone here joins them: the one whose name stays keeps their thumbnail.
        val joined = v.once { renamePerson(shown(person("Maya")), "leo") }
        assertEquals(true, joined.renamed?.joined)
        assertEquals(SmartPerson("leo", listOf(FaceAnchor(b, 0)), also = listOf(c, a), thumb = b), v.smartPeople.single())
        assertTrue(v.undoCorrection(joined.undo!!))
        assertEquals(before, v.smartPeople)
        // Theirs, where the other has none.
        v.choosePersonThumb(shown(v.person("Leo"), b), null)
        v.renamePerson(shown(v.person("Maya")), "Leo")
        assertEquals(a, v.person("Leo").thumb)
        // The same name is no commit; no name, someone who is gone, and faces off are not saved.
        val generation = v.manifest.generation
        assertNull(v.renamePerson(shown(v.person("Leo"), b), "Leo").also { assertEquals(CorrectionResult.SAVED, it.result) }.undo)
        assertEquals(CorrectionResult.NOT_SAVED, v.renamePerson(shown(v.person("Leo")), "  ").result)
        assertEquals(CorrectionResult.NOT_SAVED, v.renamePerson(shown(SmartPerson("Gone", emptyList(), also = listOf(a))), "Back").result)
        assertEquals(generation, v.manifest.generation)
        // Someone with no name gets one.
        val named = v.once { renamePerson(PersonShown(listOf(face(c)), null), "Cy") }
        assertEquals(SmartPerson("Cy", listOf(FaceAnchor(c, 0))) to false, named.renamed?.let { it.person to it.joined })
        assertTrue(v.undoCorrection(named.undo!!))
        assertEquals(listOf("Leo"), v.smartPeople.map { it.name })
        v.setFacesOn(false)
        assertEquals(CorrectionResult.NOT_SAVED, v.renamePerson(PersonShown(listOf(face(c)), null), "Cy").result)
    }

    @Test
    fun aThumbnailIsChosenChangedAndGivenBack() = vault(MemoryFileSystem(), 3) { v, (a, b, c) ->
        v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(a, 0)), also = listOf(b)), SmartPerson("", listOf(FaceAnchor(c, 0)), hidden = true)))
        val anna = shown(v.person("Anna"), a)
        val first = v.once { choosePersonThumb(anna, b) }
        assertEquals(b, v.person("Anna").thumb)
        // The page may still hold her as she was before.
        v.once { choosePersonThumb(anna, a) }
        assertEquals(a, v.person("Anna").thumb)
        assertFalse(v.undoCorrection(first.undo!!), "changed again since")
        val automatic = v.once { choosePersonThumb(anna, null) }
        assertNull(v.person("Anna").thumb)
        assertTrue(v.undoCorrection(automatic.undo!!))
        assertEquals(a, v.person("Anna").thumb)
        assertNull(v.choosePersonThumb(anna, a).undo, "the same again is no commit")
        for (no in listOf(v.choosePersonThumb(anna, c), v.choosePersonThumb(shown(v.smartPeople[1], c), c), v.choosePersonThumb(PersonShown(listOf(face(c)), null), c))) {
            assertEquals(CorrectionResult.NOT_SAVED, no.result, "not hers, or nobody with a name")
        }
        // Taken out of her, her choice waits for it.
        v.addToPerson(anna, listOf(c))
        v.choosePersonThumb(shown(v.person("Anna"), a), c)
        v.notThisPerson(shown(v.person("Anna"), a), listOf(c))
        assertEquals(c, v.person("Anna").thumb)
        assertEquals(a, PeopleNames.resolve(emptyList(), v.smartPeople, listOf(face(a))).single { it.name == "Anna" }.picture?.itemId)
        v.setFacesOn(false)
        assertEquals(CorrectionResult.NOT_SAVED, v.choosePersonThumb(anna, a).result)
        assertEquals(c, v.manifest.smart!!.people[0].thumb, "kept while off")
    }

    @Test
    fun aCategorysThumbnailIsChosenAndStaysWithItsName() = vault(MemoryFileSystem(), 2) { v, (a, b) ->
        val old = v.smartCategories // what a page read before
        val undo = v.once { chooseCategoryThumb("pets", a) }.undo!!
        assertTrue(v.manifest.smart!!.categoriesChosen, "the whole list is the owner's now")
        assertEquals(SmartCategories.DEFAULTS.map { if (it.name == "Pets") it.copy(thumb = a) else it }, v.smartCategories)
        v.setSmartCategories(old + SmartCategory("Boats"))
        assertEquals(a, v.category("Pets").thumb, "an older list loses nothing")
        v.setSmartCategories(SmartCategories.DEFAULTS)
        assertEquals(a, v.category("Pets").thumb)
        assertTrue(v.undoCorrection(undo))
        assertFalse(v.manifest.smart!!.categoriesChosen, "the app's own list again")
        v.chooseCategoryThumb("Pets", b)
        v.addToCategory("Pets", listOf(a))
        assertEquals(b, v.category("Pets").thumb)
        v.once { chooseCategoryThumb("Pets", null) }
        assertEquals(SmartCategory("Pets", "dog\ncat\npet", added = listOf(a)), v.category("Pets"))
        assertEquals(CorrectionResult.NOT_SAVED, v.chooseCategoryThumb("Nothing", a).result)
        assertEquals(CorrectionResult.NOT_SAVED, v.chooseCategoryThumb("Pets", ObjectId.of(ByteArray(16) { 1 })).result)
        v.setPhotoSearchOn(false)
        assertEquals(CorrectionResult.NOT_SAVED, v.chooseCategoryThumb("Pets", a).result)
    }

    @Test
    fun aThumbnailWaitsInRecentlyDeletedAndGoesWithItsPhoto() = vault(MemoryFileSystem(), 2) { v, (a, b) ->
        // Nothing but the thumbnail names the photo: the delete has to find it all the same.
        v.chooseCategoryThumb("Food", a)
        v.moveToRecentlyDeleted(listOf(a), now)
        assertEquals(a, v.category("Food").thumb)
        v.restore(listOf(a))
        assertEquals(a, v.category("Food").thumb, "back as it was")
        val undo = v.once { chooseCategoryThumb("Food", b) }.undo!!
        v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(b, 0)), also = listOf(a), thumb = a)))
        val automatic = v.once { choosePersonThumb(shown(v.person("Anna"), b), null) }.undo!!
        assertTrue(v.undoCorrection(automatic))
        val generation = v.manifest.generation
        v.deleteForGood(a)
        assertEquals(generation + 1, v.manifest.generation)
        assertEquals(SmartPerson("Anna", listOf(FaceAnchor(b, 0))), v.person("Anna"))
        assertTrue(v.undoCorrection(undo))
        assertNull(v.category("Food").thumb, "an Undo does not bring back what is deleted")
    }

    @Test
    fun aRepairThatDropsThePhotoDropsTheThumbnail() {
        val fs = MemoryFileSystem()
        var ids: List<ObjectId> = emptyList()
        vault(fs, 2) { v, (a, b) ->
            ids = listOf(a, b)
            v.chooseCategoryThumb("Pets", a)
            v.chooseCategoryThumb("Food", b)
            v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(b, 0)), thumb = a), SmartPerson("Bo", listOf(FaceAnchor(b, 1)), thumb = b)))
        }
        fs.delete("vault/files/${ids[0].toHex()}.blob")
        TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).repairWithPhrase(p, TestVaultsV2.pin, hardware, now = now, dropUnreadable = true) }.vault.use { v ->
            assertEquals(listOf(null, ids[1]), listOf(v.category("Pets").thumb, v.category("Food").thumb))
            assertEquals(listOf(null, ids[1]), v.smartPeople.map { it.thumb })
        }
    }

    @Test
    fun whoIsThisMovesOneFaceAndCanMakeANewPerson() = vault(MemoryFileSystem(), 3) { v, (a, b, c) ->
        v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(a, 0), FaceAnchor(b, 0))), SmartPerson("Bo", listOf(FaceAnchor(c, 0)))))
        val undo = v.once { nameFace(FaceInPhoto(face(b), shown(v.person("Anna"), a, b)), " bo ") }.undo!!
        assertEquals(SmartPerson("Anna", listOf(FaceAnchor(a, 0)), notFaces = listOf(FaceAnchor(b, 0))), v.person("Anna"))
        assertEquals(listOf(FaceAnchor(b, 0), FaceAnchor(c, 0)), v.person("Bo").anchors)
        assertTrue(v.undoCorrection(undo))
        assertEquals(listOf(2, 1), v.smartPeople.map { it.anchors.size })
        v.once { nameFace(FaceInPhoto(face(c, 1), null), "Cy") }
        assertEquals(listOf(FaceAnchor(c, 1)), v.person("Cy").anchors)
        assertEquals(CorrectionResult.NOT_SAVED, v.nameFace(FaceInPhoto(face(c, 1), null), "  ").result)
        v.setSmartPeople(v.smartPeople + (1..197).map { SmartPerson("P$it", listOf(FaceAnchor(a, 5))) })
        assertEquals(200, v.smartPeople.size)
        v.once(CorrectionResult.FULL) { nameFace(FaceInPhoto(face(a, 7), null), "One more") }
    }

    @Test
    fun aDeletedPhotoTakesItsCorrectionsInTheSameCommit() {
        val fs = MemoryFileSystem()
        vault(fs, 3) { v, (a, b, c) ->
            v.addToCategory("Pets", listOf(a, b))
            v.removeFromCategory("Food", listOf(a, c))
            v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(b, 0)), notFaces = listOf(FaceAnchor(a, 0)), also = listOf(a, c)), SmartPerson("Cy", emptyList(), also = listOf(a))))
            val before = v.manifest.smart
            v.moveToRecentlyDeleted(listOf(a), now)
            assertEquals(before!!.categories to before.people, v.manifest.smart!!.let { it.categories to it.people }, "in Recently deleted they wait, unseen")
            assertFalse(a in v.shownItems(now))
            val generation = v.manifest.generation
            v.deleteForGood(a)
            assertEquals(generation + 1, v.manifest.generation)
            assertEquals(listOf(b), v.category("Pets").added)
            assertEquals(listOf(c), v.category("Food").removed)
            assertEquals(listOf(SmartPerson("Anna", listOf(FaceAnchor(b, 0)), also = listOf(c))), v.smartPeople)
            v.deleteForGood(b)
            assertEquals(listOf(c), v.person("Anna").also, "no face of hers left, but a photo")
            v.deleteForGood(c)
            assertEquals(emptyList(), v.smartPeople)
            assertTrue(v.smartCategories.all { it.added.isEmpty() && it.removed.isEmpty() })
        }
        // The same with no shard and no person, only a category's correction.
        val other = MemoryFileSystem()
        vault(other, 2) { v, (a, _) ->
            v.addToCategory("Pets", listOf(a))
            v.deleteForGood(a)
            assertEquals(emptyList(), v.category("Pets").added)
        }
    }

    @Test
    fun aRepairThatDropsAPhotoDropsItsCorrections() {
        val fs = MemoryFileSystem()
        var gone: ObjectId? = null
        var kept: ObjectId? = null
        vault(fs, 2) { v, (a, b) ->
            gone = a
            kept = b
            v.addToCategory("Pets", listOf(a, b))
            v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(a, 0)), also = listOf(b)), SmartPerson("Bo", listOf(FaceAnchor(a, 1)))))
        }
        fs.delete("vault/files/${gone!!.toHex()}.blob")
        TestVaultsV2.phrase().use { p -> VaultStoreV2(fs).repairWithPhrase(p, TestVaultsV2.pin, hardware, now = now, dropUnreadable = true) }.vault.use { v ->
            assertEquals(listOf(kept), v.category("Pets").added)
            assertEquals(listOf(SmartPerson("Anna", emptyList(), also = listOf(kept!!))), v.smartPeople)
        }
    }

    @Test
    fun theListsPageKeepsWhatWasCorrected() = vault(MemoryFileSystem(), 2) { v, (a, b) ->
        val old = v.smartCategories // what a page read before the correction
        v.addToCategory("Pets", listOf(a))
        v.setSmartCategories(old + SmartCategory("Boats"))
        assertEquals(listOf(a), v.category("Pets").added, "adding a category from an older list loses nothing")
        v.setSmartCategories(SmartCategories.DEFAULTS)
        assertEquals(listOf(a), v.category("Pets").added, "nor does going back to the starting set")
        val pets = v.category("Pets")
        v.setSmartCategories(v.smartCategories - pets + pets.copy(name = "Animals"))
        assertEquals(listOf(a), v.category("Animals").added, "a renamed category takes them along")
        v.setSmartCategories(v.smartCategories.filter { it.name != "Animals" })
        v.setSmartCategories(v.smartCategories + SmartCategory("Animals"))
        assertEquals(emptyList(), v.category("Animals").added, "a removed one is gone with them")
        v.removeFromCategory("Animals", listOf(b))
        assertEquals(listOf(b), v.category("Animals").removed)
    }

    @Test
    fun offKeepsThemUnseenAndDeletingTheFacesTakesThePeoplesAway() = vault(MemoryFileSystem(), 2) { v, (a, b) ->
        v.addToCategory("Pets", listOf(a))
        v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(a, 0)), notFaces = listOf(FaceAnchor(b, 0)), also = listOf(b))))
        val (categories, people) = v.manifest.smart!!.let { it.categories to it.people }
        v.setPhotoSearchOn(false)
        v.setFacesOn(false)
        assertEquals(CorrectionResult.NOT_SAVED, v.addToCategory("Pets", listOf(b)).result)
        assertEquals(CorrectionResult.NOT_SAVED, v.addToPerson(shown(people[0]), listOf(b)).result)
        assertEquals(categories to people, v.manifest.smart!!.let { it.categories to it.people })
        v.setPhotoSearchOn(true)
        v.setFacesOn(true)
        assertEquals(people, v.smartPeople)
        v.deleteSmartResults(faces)
        assertEquals(emptyList(), v.manifest.smart!!.people)
        // What photo search found goes; the owner's own list of categories stays, as before, with what was put in by hand.
        v.deleteSmartResults(SmartShard.KIND_IMAGE_VECTORS)
        assertEquals(categories, v.manifest.smart!!.categories)
    }

    private fun MemoryFileSystem.backup() = TestVaultsV2.open(this).use { v -> MemorySink().also { v.exportBackup(it, 77) }.toByteArray() }

    private fun restored(backup: ByteArray, check: (UnlockedVaultV2) -> Unit) = TestVaultsV2.phrase().use { p ->
        VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(backup), p, newPin, hardware, TestVaultsV2.PARAMETERS)
    }.use(check)

    @Test
    fun aBackupFileAndAFolderSetCarryThemWhileTheirFeatureIsOn() {
        val fs = MemoryFileSystem()
        var want: Pair<List<SmartCategory>, List<SmartPerson>>? = null
        vault(fs, 3) { v, (a, b, c) ->
            v.addToCategory("Pets", listOf(a, b))
            v.removeFromCategory("Pets", listOf(c))
            v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(a, 0)), notFaces = listOf(FaceAnchor(b, 1)), also = listOf(c), thumb = c)))
            v.chooseCategoryThumb("Pets", b)
            want = v.smartCategories to v.smartPeople
        }
        restored(fs.backup()) { v -> assertEquals(want, v.smartCategories to v.smartPeople) }
        val sets = MemoryFileSystem()
        val store = BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 })
        val folder = TestVaultsV2.open(fs).use { v ->
            val bundle = store.startSet(v)
            val name = "sets/" + BackupSetV1.folderName(bundle.setId)
            sets.createDirectories(name)
            sets.writeDurably("$name/${BackupSetV1.HEAD}", bundle.head)
            for (piece in bundle.pieces) sets.writeDurably("$name/${piece.name}", fs.readBytes("vault/${if (piece.name.endsWith(".thumb")) "thumbs" else "files"}/${piece.name}"))
            name
        }
        TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromSet(FolderSetSource(sets, folder), p, newPin, hardware, TestVaultsV2.PARAMETERS)
        }.vault.use { v -> assertEquals(want, v.smartCategories to v.smartPeople) }
        // Off: the categories go as before, the corrections and the people do not.
        TestVaultsV2.open(fs).use { it.setPhotoSearchOn(false); it.setFacesOn(false) }
        restored(fs.backup()) { v ->
            assertEquals(want!!.first.map { SmartCategory(it.name, it.words) }, v.smartCategories)
            assertEquals(emptyList(), v.manifest.smart?.people.orEmpty())
        }
    }

    @Test
    fun aDecoyHasItsOwnAndNeitherSeesTheOthers() {
        val fs = MemoryFileSystem()
        var mine: ObjectId? = null
        vault(fs, 1) { v, (a) ->
            mine = a
            v.addToCategory("Pets", listOf(a))
            v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(a, 0)), also = listOf(a))))
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, hardware) }
        }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { d ->
            assertFalse(d.manifest.smart?.namesItems == true)
            d.setPhotoSearchOn(true)
            d.setFacesOn(true)
            // The owner's ids are not the decoy's: nothing of them is ever kept here.
            assertNull(d.addToCategory("Pets", listOf(mine!!)).undo)
            val x = d.addItem(photo(), source(content(900, 5)), null).id
            d.addToCategory("Pets", listOf(x))
            assertEquals(listOf(x), d.category("Pets").added)
            assertEquals(CorrectionResult.NOT_SAVED, d.chooseCategoryThumb("Pets", mine!!).result)
            d.chooseCategoryThumb("Pets", x)
            assertEquals(x, d.category("Pets").thumb)
            assertEquals(emptyList(), d.smartPeople)
        }
        TestVaultsV2.open(fs).use { v ->
            assertEquals(listOf(mine), v.category("Pets").added)
            assertNull(v.category("Pets").thumb)
            assertEquals(listOf("Anna"), v.smartPeople.map { it.name })
        }
    }

    // ---- A new face model (§27.3, §27.9) -----------------------------------------------------

    private fun found(x: Int, size: Int = 9000) = FoundFace(x, 1000, size, size, 95, FaceData.normalise(FloatArray(FaceData.DIM) { ((it + x) % 7) - 3f }))
    private fun data(vararg f: FoundFace) = FaceData.encode(f.toList())

    @Test
    fun aNewFaceModelKeepsWhoIsWhoByThePlaceInThePicture() {
        val fs = MemoryFileSystem()
        vault(fs, 4) { v, (a, b, c, d) ->
            v.dropStaleSmartShards(mapOf(faces to "f1"))
            // a: left and right face; b: one face; c: one the new model will not find; d: nobody's.
            v.addSmartEntries(faces, "f1", listOf(SmartEntry(a, data(found(1000), found(40000, 8000))), SmartEntry(b, data(found(1000))), SmartEntry(c, data(found(1000))), SmartEntry(d, data(found(1000)))))
            v.setSmartPeople(listOf(SmartPerson("Anna", listOf(FaceAnchor(a, 0), FaceAnchor(c, 0)), notFaces = listOf(FaceAnchor(a, 1), FaceAnchor(b, 0))), SmartPerson("Cy", listOf(FaceAnchor(c, 0)))))
        }
        TestVaultsV2.open(fs).use { v ->
            val (a, b, c, d) = v.manifest.items.map { it.id }.let { ids -> ids.sortedBy { id -> v.manifest.items.first { it.id == id }.addedAt } }
            v.dropStaleSmartShards(mapOf(faces to "f2"))
            assertEquals(setOf(a, b, c), v.smartIndexed(faces, "f1"), "the boxes stay until the new model has looked; d's go")
            assertEquals(emptySet(), v.smartIndexed(faces, "f2"), "all are read again")
            assertTrue(v.smartEntries(faces, "f2", now).isEmpty(), "and the old model's faces are not shown")
            val generation = v.manifest.generation
            // The new model finds a third, larger face in a, so the places move.
            v.addSmartEntries(faces, "f2", listOf(SmartEntry(a, data(found(20000, 15000), found(1200), found(40100, 8000))), SmartEntry(d, data(found(1000)))))
            assertEquals(generation + 1, v.manifest.generation, "one commit")
            assertEquals(listOf(FaceAnchor(a, 1), FaceAnchor(c, 0)), v.person("Anna").anchors)
            assertEquals(listOf(FaceAnchor(a, 2), FaceAnchor(b, 0)), v.person("Anna").notFaces)
            assertEquals(setOf(b, c), v.smartIndexed(faces, "f1"), "what was moved is not moved twice")
            v.addSmartEntries(faces, "f2", listOf(SmartEntry(c, ByteArray(0)), SmartEntry(b, data(found(50000)))))
            assertEquals(SmartPerson("Anna", listOf(FaceAnchor(a, 1)), notFaces = listOf(FaceAnchor(a, 2)), also = listOf(c)), v.person("Anna"))
            assertEquals(SmartPerson("Cy", emptyList(), also = listOf(c)), v.person("Cy"), "a name is never lost to a new model")
            assertEquals(listOf("f2"), v.manifest.smart!!.shards.map { it.modelId })
            v.dropStaleSmartShards(mapOf(faces to "f2"))
            assertEquals(setOf(a, b, c, d), v.smartIndexed(faces, "f2"))
            v.sweepOrphans()
            assertEquals(5, fs.list("vault/files").size)
        }
    }

    @Test
    fun peopleOfAnotherPhoneBringTheirCorrectionsOnlyToOneThatHasNone() = vault(MemoryFileSystem(), 2) { v, (a, b) ->
        v.dropStaleSmartShards(mapOf(faces to "f1"))
        v.addSmartEntries(faces, "f1", listOf(SmartEntry(a, data(found(1000))), SmartEntry(b, data(found(1000), found(40000, 8000)))))
        val gone = ObjectId.of(ByteArray(16) { 7 })
        val anna = SmartPerson("Anna", listOf(FaceAnchor(a, 0)), notFaces = listOf(FaceAnchor(b, 0), FaceAnchor(b, 9), FaceAnchor(gone, 0)), also = listOf(b, gone), thumb = b)
        v.addOthersPeople(listOf(anna, SmartPerson("Whole", emptyList(), also = listOf(b), thumb = gone)))
        assertEquals(listOf(anna.copy(notFaces = listOf(FaceAnchor(b, 0)), also = listOf(b)), SmartPerson("Whole", emptyList(), also = listOf(b))), v.smartPeople)
        // Once it has people, a new name comes with its faces, and each phone keeps its own corrections.
        v.addOthersPeople(listOf(SmartPerson("Bo", listOf(FaceAnchor(b, 1)), notFaces = listOf(FaceAnchor(a, 0)), also = listOf(a), thumb = b), SmartPerson("Other", emptyList(), also = listOf(a)), anna.copy(also = listOf(a), thumb = a)))
        assertEquals(SmartPerson("Bo", listOf(FaceAnchor(b, 1))), v.smartPeople.last())
        assertEquals(3, v.smartPeople.size)
        assertEquals(listOf(b) to b, v.person("Anna").let { it.also to it.thumb })
    }

    @Test
    fun aRealGroupFollowsTheCorrections() = vault(MemoryFileSystem(), 4) { v, ids ->
        // The whole way: faces in the shards, grouped, corrected, grouped again.
        fun refs() = v.smartEntries(faces, "f1", now).flatMap { (id, d) -> FaceData.decode(d).mapIndexed { i, f -> FaceRef(id, i, f.x, f.y, f.w, f.h, f.score, f.vector) } }
        fun shown() = PeopleNames.resolve(com.cairnlabs.core.smart.face.FaceGrouping.group(refs()), v.smartPeople) { it in v.shownItems(now) }
        v.addSmartEntries(faces, "f1", ids.map { SmartEntry(it, data(found(1000))) })
        v.editSmartPeople { PeopleNames.withName(it, shown().single(), "Anna") }
        v.notThisPerson(shown().single(), listOf(ids[0]))
        assertEquals(ids.drop(1).toSet(), shown().single().photos)
        v.addToPerson(shown().single(), listOf(ids[0]))
        assertEquals(ids.toSet(), shown().single().photos)
        assertNotNull(shown().single().cover)
    }
}
