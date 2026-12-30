package com.cairnlabs.core.find

import com.cairnlabs.core.backup.auto.CloudVault
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.ItemV2
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A recording that plays in its row of Search goes on only while the page draws that row. */
class IphoneSearchPlayTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val c by lazy { CloudVault() }

    @AfterTest
    fun forget() {
        ItemSearch.meaning = null
        ItemSearch.noteText = null
        c.vault.lock()
    }

    private fun page() = IphoneSearch(
        vault = c.vault,
        audioLabel = { it.originalName },
        fitting = { emptyList() },
        toTap = { emptyList() },
        features = { emptyMap() },
        anySmartOn = { false },
        later = { _, block -> block() },
        meaning = { _, done -> done() },
        noteText = { _, done -> done(null) },
        is24Hour = { true },
    )

    @Test
    fun aRowIsDrawnUntilWordsAFilterAnotherGroupADeleteOrALockTakesIt() {
        val talk = c.add(ItemV2.MEDIA_AUDIO, name = "red talk")
        repeat(5) { c.add(caption = "red") }
        val key = talk.id.toHex()
        val page = page()
        assertFalse(page.draws(key, 4))
        page.type("red")
        assertTrue(page.draws(key, 4))
        page.type("red talk")
        assertTrue(page.draws(key, 4), "still found by more words")
        page.type("blue")
        assertFalse(page.draws(key, 4))
        page.type("red")
        page.chooseKind(IphoneSearchKind.PHOTOS.ordinal)
        assertFalse(page.draws(key, 4))
        page.showEverything()
        page.seeAll(page.sections(4).first { it.photos.isNotEmpty() }.key)
        assertFalse(page.draws(key, 4))
        page.leaveAll()
        assertTrue(page.draws(key, 4))
        c.vault.moveToRecentlyDeleted(listOf(talk.id), c.ms)
        assertFalse(page.draws(key, 4))
        c.vault.undoDelete(listOf(talk.id), c.ms)
        assertTrue(page.draws(key, 4))
        c.vault.lock()
        assertFalse(page.draws(key, 4))
    }
}
