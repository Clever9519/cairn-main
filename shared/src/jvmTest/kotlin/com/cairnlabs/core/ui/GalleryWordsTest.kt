package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P33.10: the iPhone's Photos sentences are Android's own, word for word, while Android keeps its screens as they are. */
class GalleryWordsTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val android: String by lazy {
        val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")
        listOf("GalleryScreen.kt", "AlbumScreens.kt", "GalleryFind.kt", "RecentlyDeletedScreen.kt", "ViewerScreen.kt")
            .joinToString("\n") { ui.resolve(it).readText() }
    }

    @Test
    fun androidSentencesAreTheSame() {
        for (sentence in listOf(
            GalleryWords.IN_ALBUMS, GalleryWords.IN_ALBUMS_LINE,
            GalleryWords.NO_FIT, GalleryWords.NO_FAVOURITES, GalleryWords.NO_FAVOURITES_LINE, GalleryWords.NOTHING_MATCHES,
            GalleryWords.EMPTY_ALBUM, GalleryWords.CHANGE_FAILED, GalleryWords.KEPT_30_DAYS,
            GalleryWords.DELETE_ALBUM_LINE, GalleryWords.DELETED_WAIT, GalleryWords.NOTHING_HERE, GalleryWords.GONE_FOR_GOOD,
            GalleryWords.GONE_FOR_GOOD_ONE, GalleryWords.NOT_SHOWN, GalleryWords.TOO_LARGE,
        )) {
            assertTrue("\"$sentence\"" in android, sentence)
        }
    }

    @Test
    fun theSecondHalfsSentencesAreAndroids() {
        val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")
        val more = listOf("ShareDialogs.kt", "FileScreens.kt", "PhotoEditScreen.kt").joinToString("\n") { ui.resolve(it).readText() }
        for (sentence in listOf(
            GalleryWords.SHARE_AS_STORED, GalleryWords.SHARE_KEEPS_COPY, GalleryWords.SAVED_TO_DEVICE, GalleryWords.SAVE_FAILED,
            GalleryWords.SAVED_AS_NEW, GalleryWords.STAYS_AS_IT_WAS, GalleryWords.SAVED_COPY, GalleryWords.COPYING,
        )) {
            assertTrue(sentence in more, sentence)
        }
        assertEquals("Share this video?", GalleryWords.shareTitle(1, video = true))
        assertEquals("Share 3 items?", GalleryWords.shareTitle(3, video = false))
        assertEquals("Preparing 2 of 5", GalleryWords.preparing(1, 5))
        assertEquals("Preparing the copy", GalleryWords.preparing(0, 1))
    }

    /** P33.22: the empty vault is the iPhone's own, since it names Apple's Photos. */
    @Test
    fun theEmptyVaultNamesPhotos() {
        assertEquals("Nothing here yet", GalleryWords.EMPTY_VAULT)
        assertEquals("Take private photos, or bring them in from Photos. Originals stay in Photos until you delete them.", GalleryWords.EMPTY_VAULT_LINE)
        assertEquals("Take photos into it, or bring some in from Photos.", GalleryWords.EMPTY_ALBUM_LINE)
    }

    @Test
    fun countsReadWell() {
        assertEquals("Move this photo to Recently Deleted?", GalleryWords.moveToDeleted(1))
        assertEquals("Move this video to Recently Deleted?", GalleryWords.moveToDeleted(1, video = true))
        assertEquals("Move 3 items to Recently Deleted?", GalleryWords.moveToDeleted(3))
        assertEquals("Delete 1 item now?", GalleryWords.deleteNow(1))
        assertEquals("Select Items", GalleryWords.selected(0))
        assertEquals("3 Selected", GalleryWords.selected(3))
        assertEquals("1 day left", GalleryWords.daysLeft(1))
        assertEquals("Moved to Family.", GalleryWords.movedTo("Family"))
    }

    @Test
    fun buttonsUseTitleCase() {
        for (button in listOf(GalleryWords.ADD_TO_ALBUM, GalleryWords.REMOVE_FROM_ALBUM, GalleryWords.USE_AS_COVER, GalleryWords.EMPTY_DELETED, GalleryWords.SHOW_EVERYTHING)) {
            assertEquals(iphoneCase(button), button, button)
        }
    }
}
