package com.cairnlabs.core.ui

import com.cairnlabs.core.gallery.ShelfEmpty
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CloudListsTest {
    @Test
    fun theWordsOfTheLists() {
        assertEquals("24 more in the encrypted cloud.", CloudListText.more(24, folder = false))
        assertEquals("3,134 more in the encrypted folder.", CloudListText.more(3_134, folder = true))
        assertEquals("Your photos are all in the encrypted cloud", CloudListText.allThere("photos", folder = false))
        assertEquals("Your files are all in the encrypted cloud", CloudListText.allThere("files", folder = false))
        assertEquals("Encrypted cloud backup of your photos and videos.", CloudListText.intro(folder = false))
        assertEquals("Only in the encrypted cloud, smaller copy", CloudListText.smallerCopy(folder = false))
        assertEquals("Cloud", CloudListText.placeButton(false))
        assertEquals("Folder", CloudListText.placeButton(true))
    }

    @Test
    fun onlyTheTwoEmptyPagesOfTheBackupAreItsOwn() {
        assertTrue(ShelfEmpty.ONLY_IN_CLOUD.ofCloud())
        assertTrue(ShelfEmpty.NOTHING_IN_CLOUD.ofCloud())
        for (other in listOf(ShelfEmpty.NOTHING, ShelfEmpty.NO_MATCH, ShelfEmpty.NO_MATCH_HERE, null)) assertFalse(other.ofCloud(), "$other")
    }

    @Test
    fun theChoosingBarInCloud() {
        val all = cloudChosenActions(2, busy = false, onDownload = {}, onShare = {}, onDelete = {})
        assertEquals(listOf("Download", "Share", "Delete"), all.map { it.label })
        assertTrue(all.all { it.enabled })
        assertTrue(all.last().danger)
        assertTrue(cloudChosenActions(0, busy = false, onDownload = {}, onShare = {}, onDelete = {}).none { it.enabled })
        assertEquals(listOf("Delete"), cloudChosenActions(1, busy = false, onDownload = null, onShare = null, onDelete = {}).map { it.label })
    }

    @Test
    fun aBarIsReadOnceForEachStateNotForEachMegabyte() {
        val one = CloudBar("Encrypted cloud", "Opening, 1 of 3 MB", progress = 0.3f, kind = CloudBarKind.OPENING)
        assertEquals(cloudBarSaid(one), cloudBarSaid(one.copy(line = "Opening, 2 of 3 MB", progress = 0.6f)))
        assertEquals("No internet. You see a small preview.", cloudBarSaid(CloudBar("No internet", "You see a small preview.")))
    }
}
