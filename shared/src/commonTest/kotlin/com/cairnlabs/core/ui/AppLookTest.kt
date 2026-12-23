package com.cairnlabs.core.ui

import com.cairnlabs.core.FINGERPRINT_PROMPT_TITLE
import com.cairnlabs.core.VAULT_APP_NAME
import com.cairnlabs.core.protection.Disguise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P21 review, question 24: screens shown before an unlock wear the disguise, never "Cairn" or the cat. */
class AppLookTest {

    @Test
    fun theAppsOwnLookShowsTheCatAndTheName() {
        for (look in listOf(AppLook.of(null, null), AppLook.of(Disguise.DEFAULT, "Something else"), AppLook.Own)) {
            assertTrue(look.showCat)
            assertEquals(VAULT_APP_NAME, look.name)
        }
    }

    @Test
    fun aDisguiseShowsItsOwnNameAndNoCat() {
        for (d in Disguise.entries.filter { it != Disguise.DEFAULT }) {
            val look = AppLook.of(d, d.fallbackLabel)
            assertFalse(look.showCat, "$d: no cat")
            assertEquals(d.fallbackLabel, look.name)
            assertFalse(look.name.contains(VAULT_APP_NAME, ignoreCase = true), "$d: never the app's name")
            assertFalse(look.name.contains("vault", ignoreCase = true), "$d: never 'vault'")
        }
    }

    @Test
    fun thePhonesLabelWinsAndABlankOneFallsBack() {
        assertEquals("Notizen", AppLook.of(Disguise.NOTES, "Notizen").name)
        assertEquals("Files", AppLook.of(Disguise.FILES, " ").name)
        assertEquals("Tools", AppLook.of(Disguise.TOOLS, null).name)
    }

    @Test
    fun theFingerprintPromptNamesNothing() {
        assertFalse(FINGERPRINT_PROMPT_TITLE.contains(VAULT_APP_NAME, ignoreCase = true))
        assertFalse(FINGERPRINT_PROMPT_TITLE.contains("vault", ignoreCase = true))
    }
}
