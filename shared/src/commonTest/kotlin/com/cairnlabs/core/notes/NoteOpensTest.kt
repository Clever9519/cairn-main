package com.cairnlabs.core.notes

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.ui.openLabel
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** P36.18: every kind of attachment opens from a note. */
class NoteOpensTest {

    private lateinit var vault: UnlockedVaultV2

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
    }

    @AfterTest
    fun tearDown() = vault.close()

    private fun add(media: Long, mime: String, source: Long = 0L): ItemV2 {
        val made = vault.addItem(
            NewItemV2(media, mime, createdAt = 1, addedAt = 1, originalName = "x", source = source),
            AppVaults.source(AppVaults.content(100)),
            null,
        )
        return vault.manifest.items.single { it.id == made.id }
    }

    @Test
    fun eachKindHasItsWayToOpen() {
        assertEquals(NoteOpens.VIEWER, Attachments.opens(add(ItemV2.MEDIA_PHOTO, "image/jpeg")))
        assertEquals(NoteOpens.VIEWER, Attachments.opens(add(ItemV2.MEDIA_VIDEO, "video/mp4")))
        assertEquals(NoteOpens.SOUND, Attachments.opens(add(ItemV2.MEDIA_AUDIO, "audio/mp4")))
        assertEquals(NoteOpens.FILE, Attachments.opens(add(ItemV2.MEDIA_FILE, "application/pdf", ItemV2.SOURCE_SCANNER)))
        assertEquals(NoteOpens.FILE, Attachments.opens(add(ItemV2.MEDIA_FILE, "application/zip")))
    }

    @Test
    fun aDeletedItemOpensNothing() {
        val item = add(ItemV2.MEDIA_FILE, "application/pdf")
        assertNull(Attachments.opens(item.copy(deletedAt = 5)))
    }

    @Test
    fun theRowSaysWhetherItPlaysOrOpens() {
        for (kind in AttachKind.entries) assertEquals(if (kind == AttachKind.RECORDING) "Play" else "Open", openLabel(kind))
    }
}
