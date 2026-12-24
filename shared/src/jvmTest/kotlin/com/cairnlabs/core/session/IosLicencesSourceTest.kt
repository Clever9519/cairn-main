package com.cairnlabs.core.session

import com.cairnlabs.core.ui.IphoneLicencesText
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Build 21: Help and Privacy's Licences page on iPhone, read as text where it is Swift. */
class IosLicencesSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun words(text: String) = text.split(Regex("\\s+")).filter { it.isNotEmpty() }

    @Test
    fun theMitTextIsTheLicencesOwn() {
        for (name in listOf("scanic-MIT.txt", "DocCornerNet-CoordClass-MIT.txt")) {
            val file = root.resolve("docs/licenses/$name").readText()
            val body = file.substringAfter("Permission is hereby granted")
            val ours = (IphoneLicencesText.MIT + " " + IphoneLicencesText.MIT_NOTICE + " " + IphoneLicencesText.MIT_WARRANTY)
                .substringAfter("Permission is hereby granted")
            assertEquals(words(body), words(ours), name)
        }
    }

    @Test
    fun everyCreditInTheNoticeIsOnThePage() {
        val page = IphoneLicencesText.sections.joinToString("\n") { it.heading + "\n" + it.paragraphs.joinToString("\n") }
        for (credit in listOf("Copyright (c) 2025 marquaye", "DocCornerNet-CoordClass", "SmartDoc 2015", "COCO", "MIDV-500", "CC BY 4.0", "libsodium", "Frank Denis")) {
            assertTrue(credit in page, credit)
        }
        assertTrue("http" !in page && "www." !in page, "nothing on the page opens")
    }

    @Test
    fun helpAndPrivacyHasTheRowAndItsSheet() {
        val help = root.resolve("iosApp/Cairn/Vault/HelpPage.swift").readText()
        assertTrue("HelpRow(title: V.LICENCES, line: nil, symbol: \"checkmark.seal\")" in help)
        assertTrue("PolicySheet(title: V.LICENCES, date: nil, sections: help.licences)" in help)
        assertTrue("PolicySheet(title: V.PRIVACY_POLICY, date: help.policyDate, sections: help.policy)" in help)
    }
}
