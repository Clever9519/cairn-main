package com.cairnlabs.core.ui.ember

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.14: what must be in reach, and said once, before anything is scrolled. The sizes themselves are looked at on a phone. */
class EmberFirstViewSourceTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "androidApp").isDirectory }

    private fun ui(name: String): String =
        root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/$name").readText().replace("\r\n", "\n")

    @Test
    fun theProBannerHasOneStar() {
        val banner = ui("ProSheet.kt").substringAfter("internal fun ProBanner(").substringBefore("\n}\n")
        assertTrue("icon = VaultIcons.StarFilled" in banner)
        assertTrue("if (emberUi()) text.removePrefix(\"★ \") else text" in banner, "the words' own star goes where the card has one")
    }

    /** The floating Camera and + stand at the bottom right, so the X that ends a filter is at the pill's left edge. */
    @Test
    fun theFiltersXIsAtTheStartOfItsPill() {
        val find = ui("GalleryFind.kt")
        val chip = find.substringAfter("private fun FindChip(").substringBefore("\n}\n")
        val held = chip.substringAfter("Box(contentAlignment = Alignment.CenterStart) {")
        assertTrue("Modifier.size(48.dp).emberClickable(CircleShape, onClick = onClear)" in held, "a 48 dp button at the pill's start")
        assertTrue("contentDescription = \"Show everything\"" in held)
        // One X, for Notes; Photos, Audio and Files name what is chosen, each with its cross (Owner 2026-12-27).
        assertEquals(1, Regex("VaultIcons\\.Close").findAll(find.substringBefore("internal fun SectionHeader(")).count())
        assertTrue("onRemove" in ui("FilterSheet.kt").substringAfter("internal fun FilterRow(").substringBefore("\n}\n"))
        assertTrue("onClear = if (filtered)" in find.substringAfter("EmberListControls(").substringBefore("\n}\n"))
    }

    @Test
    fun theShortestPhoneDrawsTheEmptyVaultCloser() {
        val empty = ui("GalleryScreen.kt").substringAfter("private fun EmptyVault(").substringBefore("\n}\n")
        assertTrue("val short = emberUi() && LocalShortPage.current" in empty, "only the new look, only a short page")
        assertTrue("snug = short," in empty && "shortCat = if (short && tight) 56.dp else null," in empty)
    }

    @Test
    fun theShortestPhoneDrawsTheShareSheetCloser() {
        val share = ui("ShareDialogs.kt")
        assertTrue("val short = emberUi() && shortWindow()" in share)
        assertTrue("bottom = if (short) 12.dp else 24.dp" in share, "there is always space under Cancel")
        assertFalse("bottom = 0.dp" in share)
    }
}
