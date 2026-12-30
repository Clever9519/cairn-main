package com.cairnlabs.core.find

import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The notes found in Search stand in the Notes tab's orders, whatever the page's own order of the rest is. */
class IphoneSearchNoteOrderTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    @Test
    fun theNotesTabsOrdersAndItsDefault() {
        val c = CloudVault()
        fun note(title: String, made: Long, edited: Long): String {
            val item = c.add(ItemV2.MEDIA_NOTE, caption = "red")
            c.save { m -> m.copy(items = m.items.map { if (it.id == item.id) it.copy(title = title, createdAt = made, addedAt = edited) else it }) }
            return item.id.toHex()
        }
        // The days made, the days edited and the names each give another order.
        val b = note("beta", made = 2_000, edited = 9_000)
        val a = note("Alpha", made = 3_000, edited = 8_000)
        val g = note("gamma", made = 1_000, edited = 7_000)
        val page = IphoneSearch(
            vault = c.vault,
            audioLabel = { it.originalName },
            fitting = { emptyList() },
            toTap = { emptyList() },
            features = { emptyMap() },
            anySmartOn = { false },
            later = { _, _ -> },
            meaning = { _, _ -> },
            noteText = { _, _ -> },
            is24Hour = { true },
        )
        page.type("red")
        fun found() = page.sections(4).single().rows.map { it.key }

        assertEquals(listOf("Last Edited First", "Oldest First", "Name, A to Z"), IphoneNoteSort.entries.map { it.label })
        // Two rows stand under the group until "See All".
        assertEquals(listOf(b, a), found())
        page.seeAll(page.sections(4).single().key)
        assertEquals(listOf(b, a, g), found())
        page.chooseSort(IphoneSearchSort.OLDEST.ordinal)
        assertEquals(listOf(b, a, g), found(), "the order of the rest does not move the notes")
        page.chooseNoteSort(IphoneNoteSort.OLDEST.ordinal)
        assertEquals(listOf(g, b, a), found(), "oldest by the day made, as the tab")
        page.chooseNoteSort(IphoneNoteSort.NAME.ordinal)
        assertEquals(listOf(a, b, g), found())
        page.chooseNoteSort(IphoneNoteSort.LAST_EDITED.ordinal)
        assertEquals(listOf(b, a, g), found())
        c.vault.lock()
    }
}
