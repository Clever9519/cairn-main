package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.11: what no JVM test can run, held by its source. */
class TrialEndSourceTest {

    private val main = File("src/commonMain/kotlin/com/cairnlabs/core")
    private fun text(path: String) = main.resolve(path).readText().replace("\r\n", "\n")
    private val app = text("VaultApp.kt")
    private val nav = text("AppNav.kt")
    private val gallery = text("ui/GalleryScreen.kt")
    private val pro = text("ui/ProSheet.kt")

    @Test
    fun everyPlaceThatOpenedTheSheetOpensThePage() {
        val sheet = pro.substringAfter("internal fun ProSheet(").substringBefore("\n}\n")
        assertTrue(sheet.substringBefore("val pro = LocalPro.current").contains("if (emberUi()) {\n        ProPage(reason, onDismiss)\n        return\n    }"), "first of all")
        // Nothing else opens the page, so no place can miss it or show the old sheet.
        val callers = main.walkTopDown().filter { it.extension == "kt" }.sumOf { Regex("(?<!fun )ProPage\\(").findAll(it.readText()).count() }
        assertEquals(1, callers)
    }

    @Test
    fun thePageKeepsTheStoreRules() {
        val page = pro.substringAfter("private fun ProPage(").substringBefore("\n}\n")
        assertTrue("pro?.open()\n        onDispose { pro?.close() }" in page, "connected while it is open, and no longer")
        assertEquals(1, Regex("""pro\?\.buy\(\)""").findAll(page).count(), "one buy call")
        assertTrue("proSheetContent(reason, view, price)" in page, "the same states as the sheet")
        assertFalse(Regex("[$]\\d\\d|[₹€]\\d|\\d+[.]99").containsMatchIn(pro + text("ui/TrialEnd.kt") + text("ui/FullPage.kt")), "no price in the code")
        assertFalse(Regex("\\.(open|buy|restore)\\(\\)").containsMatchIn(text("ui/TrialEnd.kt")), "the trial's page asks Play for nothing")
    }

    @Test
    fun theFullPageKeepsTheSecureFlag() {
        val window = File("src/androidMain/kotlin/com/cairnlabs/core/ui/FullPage.android.kt").readText()
        for (term in listOf("SecureOff", "securePolicy", "SecureFlagPolicy", "clearFlags(WindowManager.LayoutParams.FLAG_SECURE")) assertFalse(term in window, term)
    }

    /** Both moments come from the unlock's one answer, wait behind the other questions, and go with a lock. */
    @Test
    fun theLastDaysPageIsShownOnceAndNeverOverAnotherQuestion() {
        assertEquals(1, app.split("TrialPage(ended = false").size - 1)
        val condition = app.substringBefore("com.cairnlabs.core.ui.TrialPage(ended = false").substringAfterLast("if (")
        assertTrue(condition.startsWith("appearance != null && app.lastDayDue) {"), condition)
        // P33.7: the condition itself is the shared model's.
        val due = nav.substringAfter("val lastDayDue: Boolean get() = ", "").substringBefore("\n") +
            nav.substringAfter("private val sheetMayShow: Boolean", "").substringBefore("\n\n")
        for (part in listOf("showLastDay", "!askCapturePro", "sheetMayShow", "!askFingerprintBack", "host.isUnlocked()", "!host.incomingWaiting()", "!home.ready", "home.start == null", "home.restored == null")) {
            assertTrue(part in due, part)
        }
        assertTrue("onDone = app.proCards::hideLastDay" in app)
        assertTrue("askTrialEnd = trial?.trialEnded == true && !host.trialEndIsCard" in nav, "the old sheet stays the old look's")
        assertTrue("override val trialEndIsCard get() = host.emberUi" in nav)
    }

    /** Nothing about which vault is open reaches the words or decides that they show. */
    @Test
    fun theTrialKnowsNothingOfTheArea() {
        val code = text("ui/TrialEnd.kt").lines().filterNot { it.trim().startsWith("*") || it.trim().startsWith("/**") || it.trim().startsWith("TrialLine(") }.joinToString("\n")
        for (word in listOf("vault.", "model", "allowance", "items", "decoy", "duress", "isOwner", "notification")) {
            if (word == "vault.") assertFalse(Regex("\\bvault\\.(?!pro|ui)").containsMatchIn(code), word) else assertFalse(word in code, word)
        }
        val shown = gallery.substringAfter("val showFreePlanCard = ").substringBefore("\n")
        assertEquals("planCards?.showFreePlan == true && !proView().status.hasPro", shown)
        assertTrue("planEnds?.trialEndSeen()" in gallery, "answered, it never comes back")
        assertEquals(2, gallery.split("FreePlanCard({ planPage = true }, planAnswered").size - 1, "on the grid and over the empty page")
        assertFalse("FreePlanCard(" in text("ui/FileScreens.kt") + text("ui/AudioScreens.kt") + text("ui/NoteScreens.kt"), "one place")
    }

    @Test
    fun getStartedDoesNothingUnseen() {
        val moments = app.substringAfter("com.cairnlabs.core.ui.GuideMoments(").substringBefore("\n            ),")
        assertTrue("inFront = tab == com.cairnlabs.core.ui.VaultTab.PHOTOS && !overlay" in moments)
        assertTrue("guide.openedOnce()" in moments && "guide.finish()" in moments)
        val card = text("ui/GetStarted.kt").substringAfter("private fun EmberGetStartedCard(")
        assertEquals(2, card.split("if (!inFront").size - 1, "opening and ending both wait to be seen")
        assertTrue(card.indexOf("onAllSetShown?.invoke()") < card.indexOf("delay(GUIDE_ALL_SET_MS)"), "noted as it is shown")
    }
}
