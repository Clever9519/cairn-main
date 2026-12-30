package com.cairnlabs.core.ui

import com.cairnlabs.core.limits.LimitKind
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

/** P11.3c, rebuilt in P26.3 (audit H1, C1, H2, L15): what the one Pro paywall and the Pro row say. */
class ProSheetTest {

    private val free = ProView(ProStatus.Free, pending = false)
    private val price = ProPrice.Known("$30.00")

    @Test
    fun theSheetHasTheHeroTheTablePlaysPriceAndOneButton() {
        val c = proSheetContent(ProReason.None, free, price)
        assertEquals("Keep everything, hide everything.", c.subtitle)
        // The same table everywhere, with the real free limits.
        assertEquals(
            listOf(
                Triple("Photos", "100", "Unlimited"),
                Triple("Videos", "10", "Unlimited"),
                Triple("Files", "20", "Unlimited"),
                Triple("Decoy vault and duress unlock", TABLE_NONE, TABLE_TICK),
                Triple("Disguised icon", TABLE_NONE, TABLE_TICK),
                Triple("Camera without unlocking", TABLE_NONE, TABLE_TICK),
                Triple("Intruder photo and unlock history", TABLE_NONE, TABLE_TICK),
                Triple("Camera, scanner, encryption, backup, audio, notes", TABLE_TICK, TABLE_TICK),
            ),
            c.rows.map { Triple(it.label, it.free, it.pro) },
        )
        assertNull(c.highlight)
        assertNull(c.trial, "not on a trial")
        assertEquals("$30.00 · one payment · yours for good", c.price)
        assertEquals("Get Pro for $30.00", c.ctaLabel)
        assertTrue(c.getPro && c.getProEnabled && c.noSubscription && c.restore && c.otherWays)
        assertNull(c.close, "swiping closes it")
        assertEquals("Nothing you save is ever locked away.", c.footer)
        assertEquals("No subscription. No account.", NO_SUBSCRIPTION)
    }

    @Test
    fun theSubLineFollowsWhyTheSheetOpened() {
        assertEquals("You've reached 100 photos.", proSheetContent(ProReason.Limit(LimitKind.PHOTOS), free, price).subtitle)
        assertEquals("You've reached 10 videos.", proSheetContent(ProReason.Limit(LimitKind.VIDEOS), free, price).subtitle)
        assertEquals("Unlock history is part of Pro.", proSheetContent(ProReason.Feature(ProFeature.UNLOCK_HISTORY), free, price).subtitle)
        assertEquals("Setting up a decoy is part of Pro.", proSheetContent(ProReason.Feature(ProFeature.DECOY), free, price).subtitle)
        assertEquals("Duress unlock is part of Pro.", proSheetContent(ProReason.Feature(ProFeature.DURESS_PIN), free, price).subtitle)
        assertEquals(
            "Pro has no limits on photos, videos and files.",
            proSheetContent(ProReason.Feature(ProFeature.UNLIMITED_ITEMS), free, price).subtitle,
        )
        assertEquals(
            "Your trial has ended. Everything you saved stays yours.",
            proSheetContent(ProReason.TrialEnded, free, price).subtitle,
        )
        val trial = ProView(ProStatus.Trial(ProRules.TRIAL_MS), pending = false)
        assertEquals("Pro is on for 7 days, free.", proSheetContent(ProReason.Ready, trial, price).subtitle)
    }

    /** C1: the Instagram offer is a link on the paywall, with its own sheet; gone once Pro is bought. */
    @Test
    fun theInstagramOfferIsBehindALinkUntilProIsBought() {
        assertTrue(proSheetContent(ProReason.None, free, price).otherWays)
        assertTrue(proSheetContent(ProReason.TrialEnded, free, price).otherWays, "also on the trial-ended sheet")
        assertTrue(proSheetContent(ProReason.None, ProView(ProStatus.Trial(1L), pending = false), price).otherWays)
        assertFalse(proSheetContent(ProReason.None, ProView(ProStatus.Pro, pending = false), price).otherWays)
        assertEquals("Get Pro for free", PRO_FOR_FREE, "P32.7")
        assertEquals("Willing to share a post and a reel about Cairn on Instagram? Contact us and get Pro for free.", PRO_OFFER_TEXT)
        // D3: the current address stays until a brand domain is picked.
        assertEquals("cairn.support@example.com", PRO_OFFER_ADDRESS)
        assertEquals("Copy email", PRO_COPY_EMAIL)
    }

    /** Rule 3: a price shows only when Play gave it; the sheet never writes a number of its own. */
    @Test
    fun theCostIsAlwaysPlaysAndNeverOurOwn() {
        val unknown = proSheetContent(ProReason.None, free, ProPrice.Loading)
        assertEquals(PRO_PRICE_LOADING, unknown.price)
        assertEquals("Get Pro", unknown.ctaLabel)
        assertFalse(unknown.noSubscription)
        val none = proSheetContent(ProReason.None, free, ProPrice.Unavailable)
        assertEquals("Unavailable without Google Play", none.price)
        assertEquals("Get Pro", none.ctaLabel)
        assertTrue(none.getPro && none.restore)
        assertFalse(none.getProEnabled)
        assertFalse('$' in unknown.subtitle || '$' in none.subtitle)
    }

    @Test
    fun aPaymentOnItsWayHasNoSecondBuy() {
        val c = proSheetContent(ProReason.None, ProView(ProStatus.Pending, pending = true), price)
        assertFalse(c.getPro)
        assertNull(c.price)
        assertEquals("Payment pending. Open Cairn once you've paid, so Google Play can confirm it.", c.state)
        assertTrue(c.restore)
    }

    @Test
    fun onceBoughtTheSheetOnlySaysSo() {
        val c = proSheetContent(ProReason.Limit(LimitKind.FILES), ProView(ProStatus.Pro, pending = false), price)
        assertEquals("You have Pro.", c.state)
        assertFalse(c.getPro || c.restore || c.noSubscription || c.otherWays)
        assertEquals("Done", c.close)
        assertNull(c.highlight)
        assertNull(c.price)
    }

    /** The gate's own row in the table is the one marked. */
    @Test
    fun aGateMarksItsOwnRow() {
        assertEquals(ProBenefit.DECOY, proSheetContent(ProReason.Feature(ProFeature.DURESS_PIN), free, price).highlight)
        assertEquals(ProBenefit.UNLIMITED, proSheetContent(ProReason.Limit(LimitKind.VIDEOS), free, price).highlight)
        assertEquals(ProBenefit.LOCKED, proSheetContent(ProReason.Feature(ProFeature.SAVE_WHILE_LOCKED), free, price).highlight)
        assertEquals(ProBenefit.WATCH, proSheetContent(ProReason.Feature(ProFeature.INTRUDER_PHOTO), free, price).highlight)
        assertEquals(ProBenefit.DISGUISE, proSheetContent(ProReason.Feature(ProFeature.DISGUISE), free, price).highlight)
        for (f in ProFeature.entries) assertTrue(benefitFor(ProReason.Feature(f)) != null, "$f has a row")
        val marked = PRO_TABLE.filter { it.benefit == ProBenefit.UNLIMITED }.map { it.label }
        assertEquals(listOf("Photos", "Videos", "Files"), marked)
    }

    /** H1: the trial line is neutral and says nothing is charged; during the trial only. */
    @Test
    fun duringTheTrialTheSheetSaysWhatIsLeft() {
        val c = proSheetContent(ProReason.None, ProView(ProStatus.Trial(2 * ProRules.DAY_MS), pending = false), price)
        assertEquals("Trial: 2 days left. Nothing is charged when it ends.", c.trial)
        assertEquals("Trial: 1 day left. Nothing is charged when it ends.", trialSheetLine(1L))
        assertNull(proSheetContent(ProReason.None, ProView(ProStatus.Pro, pending = false), price).trial)
        assertNull(proSheetContent(ProReason.None, free, price).trial)
    }

    @Test
    fun readyClosesWithGotItAndKeepsGetProSecond() {
        val c = proSheetContent(ProReason.Ready, ProView(ProStatus.Trial(ProRules.TRIAL_MS), pending = false), price)
        assertEquals("Got it", c.close)
        assertTrue(c.closePrimary && c.getPro)
        assertFalse(proSheetContent(ProReason.None, free, price).closePrimary)
    }

    @Test
    fun theTrialEndSheetOffersNotNowAndRestore() {
        val c = proSheetContent(ProReason.TrialEnded, free, price)
        assertEquals("Get Pro for $30.00", c.ctaLabel)
        assertTrue(c.getPro)
        assertTrue(c.restore, "P27.7: a purchase made on another phone can be restored from here")
        assertEquals("Not now", c.close)
        assertFalse(c.closePrimary)
        val noPlay = proSheetContent(ProReason.TrialEnded, free, ProPrice.Unavailable)
        assertEquals(PRO_UNAVAILABLE, noPlay.price)
        assertFalse(noPlay.getProEnabled)
    }

    @Test
    fun theTrialCountsAStartedDayAsADay() {
        assertEquals("Pro trial: 7 days left", trialLeftText(ProRules.TRIAL_MS))
        assertEquals("Pro trial: 2 days left", trialLeftText(2 * ProRules.DAY_MS))
        assertEquals("Pro trial: 2 days left", trialLeftText(ProRules.DAY_MS + 1))
        assertEquals("Pro trial: 1 day left", trialLeftText(ProRules.DAY_MS))
        assertEquals("Pro trial: 1 day left", trialLeftText(1))
    }

    /** H2 and upsell A: a row's tag, the page banner and the slim Pro row's value. */
    @Test
    fun tagsBannersAndTheProRow() {
        assertEquals("Trial", proTagFor(ProStatus.Trial(5)))
        assertEquals("Pro", proTagFor(ProStatus.Free))
        assertNull(proTagFor(ProStatus.Pro))
        assertEquals("★ Pro features, included in your trial (2 days left)", proBannerText(ProStatus.Trial(2 * ProRules.DAY_MS)))
        assertEquals("★ Hide Cairn itself: disguise, decoy and duress unlock are Pro.", proBannerText(ProStatus.Free))
        assertNull(proBannerText(ProStatus.Pro))
        assertEquals("Yours for good", proRowValue(ProView(ProStatus.Pro, pending = false)))
        assertEquals("Get Pro", proRowValue(free))
        assertEquals("Payment pending", proRowValue(ProView(ProStatus.Pending, pending = true)))
        assertEquals("Trial: 1 day left", proRowValue(ProView(ProStatus.Trial(5), pending = false)))
    }

    @Test
    fun theLimitCardReadsAsFreeUsed() {
        assertEquals("92 of 100 free photos used", limitCardText("92 of 100 photos"))
        assertEquals("92 of 100 free photos used · 9 of 10 free videos used", limitCardText("92 of 100 photos · 9 of 10 videos"))
        assertEquals("Go unlimited", GO_UNLIMITED)
        assertEquals("See Pro", SEE_PRO)
    }

    @Test
    fun theProRowSaysTheStatus() {
        assertEquals("You have Pro.", proRowDetail(ProView(ProStatus.Pro, pending = false)))
        assertEquals("Free version", proRowDetail(free))
        assertEquals(PRO_PENDING, proRowDetail(ProView(ProStatus.Pending, pending = true)))
        assertEquals("Pro trial: 1 day left\n$PRO_PENDING", proRowDetail(ProView(ProStatus.Trial(5), pending = true)))
    }

    @Test
    fun theVaultTabListsTheProRowInEveryArea() {
        val groups = listOf(VaultGroup.LOCK, VaultGroup.ABOUT)
        val outline = vaultTabOutline(null, groups, backUpNow = false, pro = true)
        assertEquals(outline.indexOf(SETTINGS_LABEL) - 1, outline.indexOf(PRO_TITLE), "the slim row sits just above the settings")
        assertFalse(PRO_TITLE in vaultTabOutline(null, groups, backUpNow = false))
    }
}
