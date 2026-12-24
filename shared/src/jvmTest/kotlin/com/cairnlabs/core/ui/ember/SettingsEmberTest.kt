package com.cairnlabs.core.ui.ember

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Area f of the Ember redesign (Settings, security, backup, Pro): the new look sits behind emberUi(), and what the
 * screens do (pick one, radio semantics, the price, the secret screens' stillness) is the same as before.
 */
class SettingsEmberTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")
    private fun read(name: String) = ui.resolve(name).readText().replace("\r\n", "\n")

    @Test
    fun theAppearancePickerHasItsOwnPageUnderTheFlag() {
        val text = read("SettingsScreens.kt")
        assertEquals(1, text.split("VaultGroup.APPEARANCE -> EmberAppearanceSection(").size - 1)
        assertTrue("appearance = emberUi() && LocalAppearance.current != null" in text, "Light, Dark and System only on the Ember look")
        val tab = text.substringAfter("private fun VaultTabBody(").substringBefore("private fun VaultStatusCard(")
        assertFalse("EmberAppearanceSection(" in tab, "not on the tab itself")
    }

    @Test
    fun aGroupPageIsPushedInAndGoesBackOut() {
        val text = read("SettingsScreens.kt")
        assertTrue("Modifier.emberOrigin(emberGroupKey(g))" in text)
        assertTrue("EmberPlace.GROUP," in text && "emberChildMove(from, to, open = EmberMove.PUSH, close = EmberMove.BACK)" in text)
        val secret = text.substringAfter("fun ChangeSecretScreen(").substringBefore("fun FingerprintRow(")
        assertFalse("EmberStage" in secret || "emberRetractFrom" in secret || "emberOrigin" in secret, "the secret screens hold still")
    }

    @Test
    fun theEmberChoicesKeepTheirRadioSemanticsAndTheirTap() {
        val settings = read("SettingsScreens.kt").substringAfter("private fun <T> EmberChoiceList(")
        assertTrue("selectable(selected = picked, role = Role.RadioButton, onClick = { onChoose(value); onDismiss() })" in settings)
        val intruder = read("IntruderPhotoSheet.kt")
        assertEquals(2, Regex("""selectable\(selected = [^,]+, role = Role.RadioButton, onClick = \{ if \(n != after\) onChoose\(n\) \}\)""").findAll(intruder).count())
        val disguise = read("DisguiseScreens.kt").substringAfter("private fun EmberDisguiseCard(")
        assertTrue("role = Role.RadioButton" in disguise && "selected = picked" in disguise && "DisguiseIcon(choice, 56.dp)" in disguise)
    }

    @Test
    fun thePageShowsPlaysPriceAndOnlyAKnownOne() {
        // P36.11: the plan card became the Pro page's price; TrialEndTest checks its words, state by state.
        val text = read("ProSheet.kt")
        val page = text.substringAfter("private fun ProPage(").substringBefore("\n}\n")
        assertTrue("val price = pro?.price ?: ProPrice.Unavailable" in page && "paywallNote(price)" in page)
        assertTrue("if (price is ProPrice.Known) \"Pay once, \${price.text}\" else GET_PRO" in text)
        for (view in listOf(page, text.substringAfter("internal fun ProSheet(").substringBefore("\n}\n"))) {
            assertEquals(1, Regex("""pro\?\.buy\(\)""").findAll(view).count(), "one buy call, as before")
        }
    }
}
