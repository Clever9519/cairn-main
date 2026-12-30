package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P32.7 (Owner): the paywall is one page at normal text, so the price, Restore purchase and Get Pro for free show
 * without scrolling. The sheet still scrolls when large text cannot fit (VaultSheet), rather than cut them off.
 */
class ProSheetOnePageSourceTest {

    /** Line endings vary with the checkout; the patterns below use \n. */
    private fun File.text(): String = readText().replace("\r\n", "\n")

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "androidApp").isDirectory }
    private val source = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/ProSheet.kt").text()
    private val sheet = source.substringAfter("internal fun ProSheet(").substringBefore("\n}\n")

    @Test
    fun theHeroIsOneRowAndThePriceIsALine() {
        val hero = sheet.substringBefore("ProTable(")
        assertTrue("Row(" in hero && "Modifier.size(40.dp)" in hero, "the cat beside the title, not over it")
        assertFalse("Modifier.size(56.dp)" in sheet)
        assertFalse("Surface(" in sheet, "the price is a line, not a card")
    }

    @Test
    fun theTableRowsAreTight() {
        assertTrue(".padding(horizontal = 14.dp, vertical = 3.dp)" in source)
    }

    @Test
    fun restoreAndTheOfferAreTheLastLinks() {
        val links = sheet.substringAfterLast("FlowRow(")
        assertTrue("RESTORE_PURCHASE" in links && "PRO_FOR_FREE" in links)
    }
}
