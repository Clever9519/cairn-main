package com.cairnlabs.core.ui

import com.cairnlabs.core.guide.GuideModel
import com.cairnlabs.core.guide.GuideState
import com.cairnlabs.core.guide.GuideStore
import com.cairnlabs.core.guide.GuideTask
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.limits.LimitKind
import com.cairnlabs.core.pro.ProDowngrade
import com.cairnlabs.core.pro.ProFeature
import com.cairnlabs.core.pro.ProPrice
import com.cairnlabs.core.pro.ProRules
import com.cairnlabs.core.pro.ProStatus
import com.cairnlabs.core.pro.ProView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.11: the trial's page and card, the Pro page's words, and what Get started does by itself. */
class TrialEndTest {

    private val free = ProView(ProStatus.Free, pending = false)

    /** Someone looking on, or a decoy, must learn nothing: no price, no number of any kind, no "you have a decoy". */
    @Test
    fun thePageAndTheCardCarryNoCountAndNoPrice() {
        for (line in TrialText.ALL) {
            assertFalse(line.any { it.isDigit() }, line)
            for (sign in listOf("$", "₹", "€", "US")) assertFalse(sign in line, line)
            if ("decoy" in line) assertTrue(line.startsWith("Setting up") || line.endsWith("if you set one up"), line)
        }
    }

    @Test
    fun theWordsAreTheApprovedOnes() {
        assertEquals("Your free trial ends tomorrow", TrialText.ENDS_TOMORROW)
        assertEquals("You are on the free plan now", TrialText.FREE_NOW)
        assertEquals("Everything you saved is still here.", TrialText.STILL_HERE)
        assertEquals(
            listOf(
                "Camera and recorder without unlocking",
                "Saving from other apps without unlocking",
                "Intruder photo and unlock history",
                "Setting up or changing a disguise, decoy or duress unlock",
                "Adding more than the free plan allows",
            ),
            TrialText.STOPS.map { it.text },
        )
        assertEquals(
            listOf("Everything you saved", "Camera, scanner, notes, audio and backup", "A disguise, decoy or duress unlock, if you set one up"),
            TrialText.STAYS.map { it.text },
        )
        assertEquals("Open it, share it or restore a backup, any time.", TrialText.STAYS.first().detail)
    }

    /** Whatever Pro adds is named among what stops, so nothing goes without a word. A new feature fails here first. */
    @Test
    fun everyProFeatureIsNamedAmongWhatStops() {
        val stops = TrialText.STOPS.map { it.text }
        val said = ProFeature.entries.associateWith { feature ->
            when (feature) {
                ProFeature.UNLIMITED_ITEMS -> "more than the free plan"
                ProFeature.DISGUISE -> "disguise"
                ProFeature.CAPTURE_WHILE_LOCKED -> "Camera and recorder without unlocking"
                ProFeature.SAVE_WHILE_LOCKED -> "Saving from other apps without unlocking"
                ProFeature.INTRUDER_PHOTO -> "Intruder photo"
                ProFeature.UNLOCK_HISTORY -> "unlock history"
                ProFeature.DECOY -> "decoy"
                ProFeature.DURESS_PIN -> "duress unlock"
            }
        }
        for ((feature, words) in said) assertTrue(stops.any { words in it }, "$feature")
    }

    @Test
    fun oneCardForTheEndOfTheTrialAndForWhatItTurnedOff() {
        val cards = ProCards()
        assertFalse(cards.showFreePlan)
        cards.set(lastDay = false, off = emptyList(), ended = true)
        assertTrue(cards.showFreePlan)
        cards.hideFreePlan()
        assertFalse(cards.showFreePlan, "answered")
        cards.set(lastDay = false, off = listOf(ProDowngrade.PHOTO_OFF, ProDowngrade.DECOY_KEPT), ended = true)
        assertTrue(cards.showFreePlan)
        cards.hideFreePlan()
        assertFalse(cards.showFreePlan, "not a second one for the features")
        cards.set(lastDay = false, off = listOf(ProDowngrade.HISTORY_OFF, ProDowngrade.DECOY_KEPT))
        assertTrue(cards.showFreePlan, "Pro refunded: the same card")
        cards.set(lastDay = true, off = emptyList())
        assertFalse(cards.showFreePlan, "the last day is a page, not a card")
        cards.set(lastDay = false, off = emptyList(), ended = true)
        cards.clear()
        assertFalse(cards.showFreePlan || cards.showLastDay, "a lock takes them")
    }

    // ---- The Pro page ------------------------------------------------------------

    @Test
    fun thePageHasPlaysPriceOrNone() {
        val known = ProPrice.Known("€9.00")
        assertEquals("Pay once, €9.00", payOnceLabel(known))
        assertEquals("Yours for good. No subscription. No account.", paywallNote(known))
        assertEquals(PRO_PRICE_LOADING, paywallNote(ProPrice.Loading))
        assertEquals("Unavailable without Google Play", paywallNote(ProPrice.Unavailable))
        for (none in listOf(ProPrice.Loading, ProPrice.Unavailable)) {
            assertEquals("Get Pro", payOnceLabel(none))
            assertFalse(listOf(paywallNote(none), payOnceLabel(none)).any { line -> line.any { it.isDigit() } }, "no price of our own")
        }
    }

    @Test
    fun thePageSaysWhyItOpenedAndDuringTheTrialThatAllIsFree() {
        fun heading(reason: ProReason, view: ProView) = paywallHeading(reason, view, proSheetContent(reason, view, ProPrice.Loading))
        val trial = ProView(ProStatus.Trial(ProRules.TRIAL_MS), pending = false)
        assertEquals("Everything is free for 7 days" to "Then choose. Pay once, or stay free.", heading(ProReason.None, trial))
        assertEquals("You've reached 100 photos." to null, heading(ProReason.Limit(LimitKind.PHOTOS), free))
        assertEquals("Unlock history is part of Pro." to null, heading(ProReason.Feature(ProFeature.UNLOCK_HISTORY), free))
        assertEquals("Your trial has ended." to "Everything you saved stays yours.", heading(ProReason.TrialEnded, free))
        assertEquals("Keep everything, hide everything.", heading(ProReason.None, free).first)
        assertEquals("Keep everything, hide everything.", heading(ProReason.None, ProView(ProStatus.Pro, pending = false)).first)
    }

    @Test
    fun theValueCardKeepsItsWords() {
        val (title, body) = valueCardParts()
        assertEquals("You've hidden 25 things.", title)
        assertEquals(VALUE_CARD_TEXT, "$title $body")
    }

    // ---- Get started ---------------------------------------------------------------

    private val fs = MemoryFileSystem()

    private fun guide() = GuideModel(GuideStore(fs), io = { it() })

    @Test
    fun itOpensByItselfOnceForEachNewVault() {
        val g = guide()
        assertFalse(g.state.openedOnce)
        g.openedOnce()
        assertTrue(guide().state.openedOnce, "kept, and the same for every area")
        g.tick(GuideTask.SCAN)
        assertTrue(guide().state.openedOnce)
        g.reset()
        assertEquals(GuideState(), guide().state, "a new vault sees it once more")
    }

    /** The new flag does not disturb the file: an older one reads as not opened yet, and its size is the same. */
    @Test
    fun theFileKeepsItsFormat() {
        val all = GuideState(GuideTask.entries.toSet(), filesTipClosed = true, finished = true, valueCardSeen = true, keyboardHintSeen = true)
        assertFalse(GuideStore.decode(GuideStore.encode(all))!!.openedOnce)
        val opened = all.copy(openedOnce = true)
        assertEquals(opened, GuideStore.decode(GuideStore.encode(opened)))
        assertEquals(GuideStore.SIZE, GuideStore.encode(opened).size)
    }

    @Test
    fun theGridFollowsTheCardOnlyWhileItsHeightChanges() {
        val fold = GuideFold()
        assertFalse(fold.follow("closed"), "as it was found")
        assertFalse(fold.follow("closed"))
        assertTrue(fold.follow("open"), "in the very frame it changes")
        fold.moving = false
        assertFalse(fold.follow("open"))
        assertNull(proPillText(ProStatus.Pro), "and no pill to grow from with Pro")
    }
}
