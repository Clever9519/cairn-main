package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.onboarding.WebIcons
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.backup.RestoreStep
import com.cairnlabs.core.setup.SetupStep
import com.cairnlabs.core.unlock.ChangeStep
import com.cairnlabs.core.unlock.LockoutPolicy
import com.cairnlabs.core.unlock.RepairStep
import com.cairnlabs.core.upgrade.UpgradeStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P21.4: the logic behind the unlock, setup, restore, repair, Change PIN and upgrade screens (Unlock, Onboarding v3
 * and Security boards). The screens themselves cannot run on a JVM; `SecretScreensSourceTest` reads their wiring.
 */
class SecretScreensTest {

    // ---- The cat (DESIGN principle 4) ----

    @Test
    fun theCatCoversItsEyesOnlyWhileSomethingIsTypedOrDrawn() {
        assertFalse(catCoversEyes(digitsTyped = 0, patternTouching = false))
        assertTrue(catCoversEyes(digitsTyped = 1, patternTouching = false))
        assertTrue(catCoversEyes(digitsTyped = 16, patternTouching = false))
        assertTrue(catCoversEyes(digitsTyped = 0, patternTouching = true))
    }

    @Test
    fun howManyDigitsNeverChangesThePaws() {
        // One digit or sixteen: the same Boolean, so the paws say nothing about the PIN's length past "some".
        val answers = (1..16).map { catCoversEyes(it, patternTouching = false) }.toSet()
        assertEquals(setOf(true), answers)
        assertEquals(CatPose.CoveringEyes(true), CatPose.CoveringEyes(catCoversEyes(4, false)))
        assertEquals(CatPose.CoveringEyes(true), CatPose.CoveringEyes(catCoversEyes(9, false)))
    }

    // ---- The one status line and the erase warning ----

    @Test
    fun theStatusLineAsksThenSaysWhatWentWrong() {
        assertEquals(UnlockStatus("Enter your PIN", alarm = false, warning = null), status())
        assertEquals(UnlockStatus("Draw your pattern", alarm = false, warning = null), status(pattern = true))
        assertEquals(UnlockStatus("Checking…", alarm = false, warning = null), status(checking = true))
        assertEquals("Wrong PIN. 4 more tries before a wait.", status(wrong = true, failed = 1).line)
        assertTrue(status(wrong = true, failed = 1).alarm)
        assertEquals("Wrong pattern.", status(pattern = true, wrong = true, failed = 7).line)
        assertEquals("The phone's secure hardware is busy. Try again.", status(tryAgain = true).line)
    }

    @Test
    fun aWaitSaysSoAndTheRingCarriesTheTime() {
        val s = status(remainingMs = 30_000, wrong = true, failed = 5)
        assertEquals("Too many wrong tries", s.line)
        assertTrue(s.alarm)
        assertEquals("0:30", countdown(30_000))
        assertTrue("longer" in WAIT_TEXT)
    }

    @Test
    fun theEraseWarningShowsFromTheFifteenthTryWhileTheWipeIsOn() {
        assertNull(status(failed = 14, wipeArmed = true).warning)
        assertNull(status(failed = 15, wipeArmed = false).warning)
        assertEquals("5 more wrong tries erase the vault.", status(failed = 15, wipeArmed = true).warning)
        // Waiting or not, wrong or not: the same warning, on its own line under the status.
        assertEquals("5 more wrong tries erase the vault.", status(remainingMs = 3_600_000, failed = 15, wipeArmed = true).warning)
        assertEquals("One more wrong try erases the vault.", status(wrong = true, failed = 19, wipeArmed = true).warning)
        assertEquals("Wrong PIN.", status(wrong = true, failed = 19, wipeArmed = true).line)
    }

    @Test
    fun theCountdownRingRunsDownOverTheWholeWait() {
        // The 5th wrong try starts 30 s.
        assertEquals(1f, waitFraction(30_000, failed = 5, counterDamaged = false))
        assertEquals(0.5f, waitFraction(15_000, failed = 5, counterDamaged = false))
        assertEquals(0f, waitFraction(0, failed = 5, counterDamaged = false))
        // From the 10th: an hour.
        assertEquals(0.5f, waitFraction(LockoutPolicy.LONGEST_MS / 2, failed = 12, counterDamaged = false))
        // A damaged counter waits the longest, whatever the count says.
        assertEquals(0.25f, waitFraction(LockoutPolicy.LONGEST_MS / 4, failed = 0, counterDamaged = true))
        // More left than the wait (a clock change): full, never past it.
        assertEquals(1f, waitFraction(10 * 60_000, failed = 5, counterDamaged = false))
    }

    private fun status(
        pattern: Boolean = false,
        remainingMs: Long = 0,
        checking: Boolean = false,
        tryAgain: Boolean = false,
        wrong: Boolean = false,
        failed: Long = 0,
        wipeArmed: Boolean = false,
    ) = unlockStatus(pattern, remainingMs, checking, tryAgain, wrong, failed, wipeArmed)

    // ---- Step bars ----

    @Test
    fun setupsStepBarHasThreeStepsAndNoFingerprintStep() {
        assertNull(setupStepPlace(SetupStep.WELCOME))
        assertNull(setupStepPlace(SetupStep.NEEDS_SCREEN_LOCK))
        assertEquals(StepPlace(0, 3), setupStepPlace(SetupStep.ENTER))
        assertEquals(StepPlace(0, 3), setupStepPlace(SetupStep.WARNINGS))
        assertEquals(StepPlace(1, 3), setupStepPlace(SetupStep.CONFIRM))
        for (s in listOf(SetupStep.SHOW_PHRASE, SetupStep.SAVING_FILE, SetupStep.CONFIRM_SKIP)) assertEquals(StepPlace(2, 3), setupStepPlace(s))
        assertNull(setupStepPlace(SetupStep.CREATING))
        assertFalse(SetupStep.entries.any { "FINGERPRINT" in it.name })
        assertForwardOnly(SetupStep.entries.map(::setupStepPlace))
    }

    @Test
    fun repairChangeRestoreAndUpgradeBarsOnlyMoveForward() {
        assertEquals(StepPlace(0, 2), repairStepPlace(RepairStep.PHRASE))
        assertEquals(StepPlace(1, 2), repairStepPlace(RepairStep.REPAIRING))
        assertNull(repairStepPlace(RepairStep.FAILED))
        assertForwardOnly(RepairStep.entries.map(::repairStepPlace))

        assertEquals(StepPlace(0, 3), changeStepPlace(ChangeStep.CURRENT))
        assertEquals(StepPlace(0, 3), changeStepPlace(ChangeStep.CHECKING))
        assertEquals(StepPlace(2, 3), changeStepPlace(ChangeStep.CONFIRM))
        assertNull(changeStepPlace(ChangeStep.SAVING))
        assertNull(changeStepPlace(ChangeStep.DONE))
        assertForwardOnly(ChangeStep.entries.map(::changeStepPlace))

        assertEquals(StepPlace(0, 3), restoreStepPlace(RestoreStep.START))
        assertEquals(StepPlace(1, 3), restoreStepPlace(RestoreStep.PHRASE))
        assertEquals(StepPlace(2, 3), restoreStepPlace(RestoreStep.RESTORING))
        assertNull(restoreStepPlace(RestoreStep.NEEDS_SCREEN_LOCK))
        assertForwardOnly(RestoreStep.entries.map(::restoreStepPlace))

        assertNull(upgradeStepPlace(UpgradeStep.INTRO))
        assertEquals(StepPlace(0, 4), upgradeStepPlace(UpgradeStep.PHRASE))
        assertEquals(StepPlace(3, 4), upgradeStepPlace(UpgradeStep.RUNNING))
        assertForwardOnly(UpgradeStep.entries.map(::upgradeStepPlace))
    }

    @Test
    fun aStepPlaceSaysWhereItIs() {
        assertEquals("2 of 4", StepPlace(1, 4).label)
        assertEquals("3 of 3", StepPlace(2, 3).label)
        assertFailsWith<IllegalArgumentException> { StepPlace(4, 4) }
        assertFailsWith<IllegalArgumentException> { StepPlace(-1, 4) }
    }

    /** In the steps' own order, each bar keeps one count and its segment never goes back. */
    private fun assertForwardOnly(places: List<StepPlace?>) {
        val shown = places.filterNotNull()
        assertTrue(shown.isNotEmpty())
        assertEquals(1, shown.map { it.count }.toSet().size, "one bar, one count")
        assertEquals(shown.map { it.index }.sorted(), shown.map { it.index }, "the segment only moves forward")
        assertEquals(0, shown.first().index)
        assertEquals(shown.first().count - 1, shown.last().index)
    }

    // ---- Onboarding v3's value screens ----

    @Test
    fun theValueScreensLeadToSetUpMyVaultWithSkipBetween() {
        assertEquals(3, VALUE_PAGES.size)
        assertEquals(listOf("Next", "Next", "Create my vault"), VALUE_PAGES.indices.map(::valuePrimaryLabel))
        assertEquals(listOf(true, true, false), VALUE_PAGES.indices.map(::valueShowsSkip))
    }

    /** P24.R: under a disguise (setup after an erase keeps it) the value pages never say the app's own name. */
    @Test
    fun theValuePagesTakeTheDisguisesName() {
        val disguised = AppLook(com.cairnlabs.core.protection.Disguise.NOTES, "Notes")
        for (line in VALUE_PAGES.map { it.body } + HOW_STEPS.flatMap { listOf(it.title, it.line) }) {
            assertFalse(AppLook.Own.name in valueBody(line, disguised), line)
            assertEquals(line, valueBody(line, AppLook.Own))
        }
        // No title, eyebrow, chip or proof line names the app, so they are shown as they are.
        val unswapped = VALUE_PAGES.flatMap { listOfNotNull(it.eyebrow, it.title, it.proof) + it.chips.map { c -> c.text } }
        assertFalse(unswapped.any { AppLook.Own.name in it })
        assertTrue(VALUE_PAGES.any { AppLook.Own.name in it.body }, "the test still covers a page that names the app")
    }

    @Test
    fun theValueScreensSayOnlyWhatTheAppDoes() {
        val all = VALUE_PAGES.flatMap { listOfNotNull(it.title, it.body, it.proof) + it.chips.map { c -> c.text } } +
            HOW_STEPS.flatMap { listOf(it.title, it.line) }
        for (line in all) {
            // Ground rule 3: the pattern stays beside the PIN.
            if ("PIN" in line) assertTrue("pattern" in line, "says PIN without the pattern: $line")
            // Ground rule 2: no charging rule.
            assertFalse("charg" in line.lowercase(), line)
            // MARKETING's never-say list: no claim the app can't back (the store-facing wording stays out).
            assertFalse("unhackable" in line.lowercase() || "military" in line.lowercase() || "offline vault" in line.lowercase(), line)
        }
        // "Offline Vault" is the badge on page 1 and nowhere else on the value pages.
        assertEquals("Offline Vault", OFFLINE_BADGE)
        assertEquals(listOf(ValueScene.HERO, ValueScene.HOW, ValueScene.SPARE_KEY), VALUE_PAGES.map { it.scene })
        assertEquals(listOf("", "How it works", "Your spare key"), VALUE_PAGES.map { it.eyebrow })
        // P31.11: the website hero's pills, with its icons.
        assertEquals(listOf("Encrypted on your phone", "No account", "Works offline"), VALUE_PAGES[0].chips.map { it.text })
        assertEquals(listOf(WebIcons.ShieldCheck, WebIcons.User, WebIcons.WifiOff), VALUE_PAGES[0].chips.map { it.icon })
        assertEquals("Works in flight mode · No internet needed", VALUE_PAGES[2].proof)
        assertEquals(VaultIcons.Flight, VALUE_PAGES[2].proofIcon)
        // Drive is said only on the backup page, where it is named as the owner's own.
        assertEquals(listOf(false, false, true), VALUE_PAGES.map { "drive" in it.body.lowercase() })
        assertTrue("your Google Drive" in VALUE_PAGES[2].body)
    }

    /** P31.6: the button is one style or the other, never a mix, and each page keeps its own. */
    @Test
    fun theButtonChangesStyleHalfWayBetweenPages() {
        assertEquals(listOf(false, false, true, true, true, false, false), listOf(0f, 0.49f, 0.5f, 1f, 1.5f, 1.51f, 2f).map(::onCreamButton))
    }

    /** P31: the three steps are the website's, fitted to a phone. */
    @Test
    fun howItWorksIsTheWebsitesThreeSteps() {
        assertEquals(
            listOf("Shoot or scan in Cairn.", "Into the vault, not your gallery.", "Only you can open it."),
            HOW_STEPS.map { it.title },
        )
        assertEquals(
            listOf(
                "Photos, videos and documents, with its own camera.",
                "Encrypted on your phone as it's saved.",
                "With your PIN, pattern or fingerprint. Leave, and it locks.",
            ),
            HOW_STEPS.map { it.line },
        )
    }

    // ---- Done screens and restore ----

    @Test
    fun changePinsDoneScreenSaysTheWordsAndBackupsAreUnchanged() {
        val pin = changeDoneBody("PIN")
        assertTrue("Use the new PIN" in pin)
        assertTrue("12 recovery words stay the same" in pin)
        assertTrue("backups still open with them" in pin)
        assertTrue("old PIN" in pin, "a copy taken before still opens with the old one")
        assertEquals("PIN changed", changeDoneTitle("PIN"))
        assertEquals("Pattern changed", changeDoneTitle("pattern"))
        assertTrue("Use the new pattern" in changeDoneBody("pattern"))
        assertTrue("stay as they are" in CHANGE_SEALING_BODY)
    }

    @Test
    fun theRestoreRingNeverSaysAHundredTooSoon() {
        assertEquals("0%", restorePercent(0, 0))
        assertEquals("0%", restorePercent(0, 10))
        assertEquals("50%", restorePercent(5, 10))
        assertEquals("99%", restorePercent(999, 1000))
        assertEquals("99%", restorePercent(1999, 2000))
        assertEquals("100%", restorePercent(1000, 1000))
        // A backup opens with the 12 words only (spec §15.2), then a pattern or PIN is chosen for this phone.
        assertTrue("12 recovery words" in RESTORE_START_TEXT)
        assertTrue("pattern or PIN for this phone" in RESTORE_START_TEXT)
    }
}
