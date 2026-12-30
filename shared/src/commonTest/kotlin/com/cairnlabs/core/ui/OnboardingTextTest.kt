package com.cairnlabs.core.ui

import com.cairnlabs.core.pro.ProRules
import com.cairnlabs.core.pro.ProStatus
import com.cairnlabs.core.protection.Disguise
import com.cairnlabs.core.unlock.PinRules
import com.cairnlabs.core.unlock.UnlockKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.10: what the new onboarding says, in which order, and that it never promises more than THREAT_MODEL.md. */
class OnboardingTextTest {

    private val notes = AppLook(Disguise.NOTES, "Notes")

    private fun words(pages: List<OnboardingPage>) =
        pages.flatMap { listOfNotNull(it.title, it.body) + it.rows.flatMap { r -> listOf(r.title, r.line) } }

    private val everything = words(ONBOARDING_PAGES) + HOW_DETAILS.flatMap { listOf(it.title, it.line) } + listOf(
        OnboardingText.LOSE_BOTH, OnboardingText.wordsBody("PIN"), freshEntryBody(false, false), freshEntryBody(false, true),
        StartText.SHORTCUT_BODY, StartText.BY_PHONE_CAMERA, StartText.NEVER_LOCKED_AWAY, StartText.CANT_ADD, StartText.NOT_ADDED,
    ) + StartText.SHORTCUT_TICKS

    @Test
    fun sixPagesInOrderThenTheVault() {
        assertEquals(
            listOf(
                "An encrypted vault with its own camera", "Encrypted the moment you save it", "Even we can't open it",
                "Forced to open it? Use the other PIN", "Find anything in your vault", "Lose your phone, not your photos",
            ),
            ONBOARDING_PAGES.map { it.title },
        )
        assertEquals(listOf("Continue", "Continue", "Continue", "Continue", "Continue", "Create my vault"), ONBOARDING_PAGES.indices.map(::onboardingPrimary))
        assertEquals("I already have a backup", OnboardingText.RESTORE)
    }

    @Test
    fun smartSearchIsToldBeforeTheBackupAndIsTheOwnersChoice() {
        assertEquals(5, BACKUP_ONBOARDING_PAGE)
        val page = ONBOARDING_PAGES[SMART_ONBOARDING_PAGE]
        assertEquals("Smart search reads your things on this phone. Nothing is sent.", page.body)
        assertEquals(listOf("What's in a photo", "Words in photos and PDFs", "What was said in a recording"), page.rows.map { it.title })
        assertEquals("Your choice: it stays off until you switch it on.", OnboardingText.SMART_CHOICE)
        assertEquals(page.title, onboardingPages(notes)[SMART_ONBOARDING_PAGE].title, "a disguise keeps the page: it names no app")
    }

    @Test
    fun everyProFeatureIsMarkedAndNothingElse() {
        val pro = ONBOARDING_PAGES.flatMap { it.rows }.filter { it.pro }.map { it.title }
        assertEquals(listOf("Decoy vault", "Duress PIN", "Disguise", "Intruder photo"), pro)
    }

    /** The approved prototype's lines that promised too much stay out, each for its reason. */
    @Test
    fun noLinePromisesMoreThanTheThreatModel() {
        for (line in everything) {
            val low = line.lowercase()
            // T1: the phone's own camera app may keep a copy; only the vault's camera is ours to speak for.
            assertFalse("what you shoot never" in low, line)
            // The 12 words open the vault with neither the PIN nor this phone.
            assertFalse("your key needs" in low || "only you can open" in low, line)
            // Google Play has crash reports and billing logs of its own.
            assertFalse("not even crash reports" in low, line)
            // It can show a face, not who it is, and only after wrong tries.
            assertFalse("see who" in low, line)
            // A malicious keyboard, screen reader or rooted phone could see the words.
            assertFalse("only to you" in low, line)
            for (never in listOf("unhackable", "military", "impossible", "guarantee", "100%", "untraceable", "offline vault")) assertFalse(never in low, line)
        }
        // All that goes online (rule 3).
        assertEquals("Goes online only for Google Drive, Google Play and the Smart search downloads", ONBOARDING_PAGES[2].rows.last().line)
        assertTrue("only your 12 recovery words open them" in HOW_DETAILS[1].line)
        assertTrue("Not even us." in OnboardingText.LOSE_BOTH)
    }

    @Test
    fun aDisguiseHidesTheNameAndItself() {
        val all = words(onboardingPages(notes))
        assertFalse(all.any { AppLook.Own.name in it })
        assertFalse(all.any { "disguise" in it.lowercase() || "Notes, Tools" in it })
        assertEquals(ONBOARDING_PAGES.map { it.rows.size }, onboardingPages(AppLook.Own).map { it.rows.size })
        assertEquals("In Notes", StartText.inApp(notes.name))
    }

    @Test
    fun thePriceLineNeverPromisesATrialThatIsGone() {
        assertEquals("Free for 7 days, no card. Then stay free or pay once. No subscription.", onboardingPriceLine(ProStatus.Free, trialUsedUp = false))
        assertEquals("Free for 7 days, no card. Then stay free or pay once. No subscription.", onboardingPriceLine(null, trialUsedUp = false))
        assertEquals("Free for 2 days, no card. Then stay free or pay once. No subscription.", onboardingPriceLine(ProStatus.Trial(2 * ProRules.DAY_MS), false))
        assertEquals("Never locked out of what you save, even on Free.", StartText.NEVER_LOCKED_AWAY)
        for (line in listOf(onboardingPriceLine(ProStatus.Free, true), onboardingPriceLine(ProStatus.Pending, false), onboardingPriceLine(ProStatus.Pro, false))) {
            assertFalse("free for" in line.lowercase(), line)
        }
        for (line in everything) assertFalse(Regex("[₹$€£]|\\bRs\\b").containsMatchIn(line), "no price in the code: $line")
    }

    // ---- The PIN page ----

    private fun hint(pin: String, mismatch: Boolean = false, confirming: Boolean = false) =
        freshEntryHint(mismatch, false, confirming, pattern = false, drawn = null, typed = if (pin.isEmpty()) null else PinRules.assess(pin.encodeToByteArray()))

    @Test
    fun theLineUnderTheCirclesSaysTheRuleThenHowStrongItIs() {
        val pin = "8392057164829305"
        assertEquals("6 to 16 digits. Longer is safer.", hint("")!!.line)
        for (n in 1..5) assertEquals("6 to 16 digits. Longer is safer.", hint(pin.take(n))!!.line)
        for (n in 6..7) assertEquals("6 is enough. Add more to make it stronger.", hint(pin.take(n))!!.line)
        for (n in 8..9) assertEquals("Good. You can still add more.", hint(pin.take(n))!!.line)
        for (n in 10..15) assertEquals("Strong. You can still add more.", hint(pin.take(n))!!.line)
        assertEquals("Strong. This is the longest.", hint(pin)!!.line)
        assertEquals("Enter the same PIN again", hint("", confirming = true)!!.line)
    }

    /** Today's warnings are today's: same line, same reason, at every length. */
    @Test
    fun aGuessablePinIsStillWarnedAboutInTheSameWords() {
        for (pin in listOf("123456", "111111", "12345678", "1212121212", "1111111111111111")) {
            val typed = PinRules.assess(pin.encodeToByteArray())
            val today = entryHint(false, false, false, false, null, typed)!!
            val now = hint(pin)!!
            assertEquals(EASY_TO_GUESS, now.line, "a PIN of ${pin.length}")
            assertEquals(today.line to today.why, now.line to now.why)
            assertEquals(Tone.WARN, now.tone)
        }
        assertEquals("That didn't match. Try again.", hint("", mismatch = true, confirming = true)!!.line)
    }

    @Test
    fun aPatternIsJudgedAsToday() {
        assertEquals("Choose your pattern", freshEntryTitle(false, true))
        assertEquals("Choose your PIN", freshEntryTitle(false, false))
        assertTrue(freshEntryBody(false, true).startsWith("Connect at least "))
        assertEquals(entryHint(false, true, false, true, null, null)!!.line, freshEntryHint(false, true, false, true, null, null)!!.line)
        assertEquals(entryHint(false, false, false, true, null, null)!!.line, freshEntryHint(false, false, false, true, null, null)!!.line)
        assertEquals("Draw the same pattern again", freshEntryHint(false, false, true, true, null, null)!!.line)
        assertTrue(longestWarningText(UnlockKind.PATTERN).isNotEmpty())
    }

    @Test
    fun sixCirclesAndAPlusThenOneMoreForEachDigitUpToSixteen() {
        for (n in 0..6) assertEquals(6 to true, choosingCircles(n), "$n typed")
        for (n in 7..15) assertEquals(n to true, choosingCircles(n), "$n typed")
        assertEquals(16 to false, choosingCircles(16), "nothing more fits, so no plus")
        // The row always fits its page: 272 dp is what a 320 dp phone leaves.
        for (n in 0..16) {
            val (circles, plus) = choosingCircles(n)
            val count = circles + if (plus) 1 else 0
            val gap = choosingGap(272f, count, 12f, 14f)
            assertTrue(count * 12f + (count - 1) * gap <= 272.01f, "$n typed")
            assertTrue(gap >= 4f, "$n typed: circles apart")
        }
        assertEquals(0f, choosingGap(100f, 1, 12f, 14f))
        assertNull(entryHint(false, false, true, false, null, null), "every other repeat says nothing, as before")
    }
}
