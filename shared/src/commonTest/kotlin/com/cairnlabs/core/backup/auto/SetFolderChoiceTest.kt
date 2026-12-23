package com.cairnlabs.core.backup.auto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SetFolderChoiceTest {

    private val a = "a".repeat(32)
    private val b = "b".repeat(32)
    private val c = "0123456789abcdef0123456789abcdef"

    @Test
    fun aSetNameIs32LowercaseHexCharacters() {
        assertTrue(SetFolderChooser.isSetFolderName(c))
        assertFalse(SetFolderChooser.isSetFolderName("a".repeat(31)))
        assertFalse(SetFolderChooser.isSetFolderName("a".repeat(33)))
        assertFalse(SetFolderChooser.isSetFolderName("A".repeat(32)))
        assertFalse(SetFolderChooser.isSetFolderName("g".repeat(32)))
        assertFalse(SetFolderChooser.isSetFolderName(""))
    }

    @Test
    fun theSetFolderItselfIsUsedWhenItIsTheOnlySet() {
        val r = assertNotNull(SetFolderChooser.choose(a, true, emptyList(), pickedHeadModified = 5))
        assertNull(r.name)
        assertFalse(r.newestOfSeveral)
        val s = assertNotNull(SetFolderChooser.choose(a, true, listOf(ChildFolder("photos", true, 9)), pickedHeadModified = 5))
        assertNull(s.name, "a child without a set's name does not count")
        assertFalse(s.newestOfSeveral)
    }

    @Test
    fun aNewerSetMadeInsideAnOldSetsFolderIsChosen() {
        // P21.31: restored, then automatic backup pointed at the old set's folder: the new set is inside it.
        val r = assertNotNull(SetFolderChooser.choose(a, true, listOf(ChildFolder(b, true, 50)), pickedHeadModified = 10))
        assertEquals(b, r.name)
        assertTrue(r.newestOfSeveral)
        val older = assertNotNull(SetFolderChooser.choose(a, true, listOf(ChildFolder(b, true, 5)), pickedHeadModified = 10))
        assertNull(older.name, "the folder itself when its own head is the newest")
        assertTrue(older.newestOfSeveral)
        val tie = assertNotNull(SetFolderChooser.choose(a, true, listOf(ChildFolder(b, true, 10)), pickedHeadModified = 10))
        assertNull(tie.name, "a tie goes to the folder that was picked")
    }

    @Test
    fun aSetNamedFolderWithoutAHeadFallsThroughToItsChildren() {
        assertNull(SetFolderChooser.choose(a, false, emptyList()))
        val r = assertNotNull(SetFolderChooser.choose(a, false, listOf(ChildFolder(b, true, 1))))
        assertEquals(b, r.name)
    }

    @Test
    fun aFolderWithOneSetInsideUsesItWithoutSayingNewest() {
        val r = assertNotNull(SetFolderChooser.choose("Backups", false, listOf(ChildFolder(a, true, 1), ChildFolder("photos", true, 9))))
        assertEquals(a, r.name)
        assertFalse(r.newestOfSeveral)
    }

    @Test
    fun severalSetsGiveTheNewestHead() {
        val r = assertNotNull(
            SetFolderChooser.choose("Backups", false, listOf(ChildFolder(a, true, 10), ChildFolder(b, true, 30), ChildFolder(c, true, 20))),
        )
        assertEquals(b, r.name)
        assertTrue(r.newestOfSeveral)
    }

    @Test
    fun aTieGoesToTheSmallerNameAndFoldersWithoutAHeadOrANonSetNameAreIgnored() {
        val r = assertNotNull(
            SetFolderChooser.choose(
                "Backups", false,
                listOf(ChildFolder(b, true, 10), ChildFolder(a, true, 10), ChildFolder(c, false, 99), ChildFolder("A".repeat(32), true, 99)),
            ),
        )
        assertEquals(a, r.name)
        assertTrue(r.newestOfSeveral)
    }

    @Test
    fun nothingUsableIsNull() {
        assertNull(SetFolderChooser.choose("Backups", false, emptyList()))
        assertNull(SetFolderChooser.choose("Backups", false, listOf(ChildFolder(a, false, 1), ChildFolder("x", true, 2))))
        assertNull(SetFolderChooser.choose("Pictures", true, emptyList()))
    }
}
