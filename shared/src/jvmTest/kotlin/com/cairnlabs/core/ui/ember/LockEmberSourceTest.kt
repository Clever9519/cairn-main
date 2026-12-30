package com.cairnlabs.core.ui.ember

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.ui.KEY_LEAST
import com.cairnlabs.core.ui.KEY_MOST
import com.cairnlabs.core.ui.SHORT_MARK
import com.cairnlabs.core.ui.SHORT_PAGE_BELOW
import com.cairnlabs.core.ui.SNUG_LOCK_BELOW
import com.cairnlabs.core.ui.choosingGap
import com.cairnlabs.core.ui.doorBehindBar
import com.cairnlabs.core.ui.doorCatSize
import com.cairnlabs.core.ui.doorCircle
import com.cairnlabs.core.ui.emberDigitSize
import com.cairnlabs.core.unlock.PinRules
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.12: the new look of the lock screen and of the pages seen without an open vault. Comments are left out. */
class LockEmberSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ui = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui")

    private fun code(name: String): String {
        val noBlock = ui.resolve(name).readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private val pad = code("UnlockScreens.kt").substringAfter("private fun Pad(").substringBefore("internal const val WAIT_TEXT")

    // ---- The door ----

    @Test
    fun theDoorEndsUnderTheNameAndIsNeverHuge() {
        val slot = Rect(16f, 40f, 344f, 190f)
        val door = doorCircle(slot, window = 360f, most = 640f)
        assertEquals(460f, door.width, 0.5f)
        assertEquals(slot.bottom, door.bottom, 0.01f)
        assertEquals(slot.center.x, door.center.x, 0.01f)
        assertEquals(640f, doorCircle(slot, window = 1200f, most = 640f).width)
        // It moves with the page.
        val moved = doorCircle(slot.translate(Offset(0f, -30f)), window = 360f, most = 640f)
        assertEquals(door.bottom - 30f, moved.bottom, 0.01f)
    }

    @Test
    fun thePhonesIconsTurnDarkOnlyWhereTheDoorIsBehindAllOfThem() {
        val door = doorCircle(Rect(16f, 40f, 344f, 190f), window = 360f, most = 640f)
        assertTrue(doorBehindBar(door, window = 360f, y = 12f))
        assertFalse(doorBehindBar(null, window = 360f, y = 12f), "no door under a disguise")
        assertFalse(doorBehindBar(door.translate(Offset(0f, 400f)), window = 360f, y = 12f), "scrolled away")
        assertFalse(doorBehindBar(doorCircle(Rect(0f, 40f, 1200f, 190f), 1200f, 640f), window = 1200f, y = 12f), "a wide window")
        val app = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").readText()
        assertTrue("onLightGround = { welcomeUp = it }" in app.substringAfter("AppScreen.UNLOCK -> Unlock(").substringBefore("AppScreen.RESTORE ->"))
        assertTrue("DisposableEffect(door) { onDispose { say(false) } }" in code("LockEmber.kt"), "told when the page goes")
    }

    @Test
    fun aDisguisedLockScreenHasNoDoorNoCatAndOnlyItsOwnName() {
        val screen = code("UnlockScreens.kt").substringAfter("fun UnlockScreen(").substringBefore("private fun Pad(")
        assertTrue("if (emberUi() && look.showCat && padUp) remember { LockDoor() } else null" in screen)
        val shown = pad.substringAfter("if (look.showCat) {").substringBefore("} else {\n            DisguisedMark(")
        for (own in listOf("doorSlot(door)", "Cat(", "DoorName(")) {
            assertTrue(own in shown, own)
            assertEquals(1, pad.split(own).size - 1, "$own only for the app's own look")
        }
        assertFalse("Cairn" in code("UnlockScreens.kt") || "Cairn" in code("LockEmber.kt"))
        assertFalse("VAULT_APP_NAME" in code("LockEmber.kt"))
        assertFalse("CatMood" in code("LockEmber.kt"))
        // The name itself is the look's in both.
        assertTrue("DoorName(look.name, short)" in pad && "Text(look.name," in pad)
    }

    // ---- What it must not say ----

    @Test
    fun theLockScreenHintsAtNoLength() {
        for (name in listOf("UnlockScreens.kt", "LockEmber.kt")) assertFalse("choosing" in code(name), name)
        // Only setup's page asks for the circles with the plus.
        val users = ui.walkTopDown().filter { it.extension == "kt" && Regex("PinPad\\([^\\n]*choosing = ").containsMatchIn(it.readText()) }.map { it.name }.sorted().toList()
        assertEquals(listOf("SetupScreens.kt"), users)
        val dots = code("SecretPads.kt").substringAfter("private fun EmberPinDots(").substringBefore("\n}\n")
        assertTrue("maxOf(length, PinRules.MIN_DIGITS)" in dots, "the least a PIN can be, then as many as were typed")
        assertFalse("MAX_DIGITS" in dots || "ENCOURAGED" in dots)
    }

    @Test
    fun nothingHereKnowsWhichAreaOrWhichDigits() {
        for (word in listOf("decoy", "duress", "hidden", "isReal", "host", "entry", "digitAt", "Haptic", "performHaptic")) {
            assertFalse(word in code("LockEmber.kt"), "LockEmber.kt: $word")
        }
        // The page reads the count and a touch, as before, and is never told which area the last unlock opened.
        assertEquals(1, pad.split("pinPad?.length").size - 1)
        assertEquals(1, pad.split("patternPad?.touching").size - 1)
        for (word in listOf("decoy", "duress", "area")) assertFalse(Regex("\\b$word\\b", RegexOption.IGNORE_CASE).containsMatchIn(pad), word)
    }

    @Test
    fun aKeyIsPlainAndADigitStillShowsNoPress() {
        val key = code("SecretPads.kt").substringAfter("private fun EmberPinKey(").substringBefore("\n}\n")
        assertFalse("emberFloating" in key)
        assertTrue("quiet" in key, "a shuffled pad shows no press")
    }

    // ---- Room ----

    @Test
    fun onA320By568PhoneTheLockScreenIsWhole() {
        // 568 dp less a 24 dp status bar and a 48 dp navigation bar.
        val room = 568f - 24f - 48f
        assertTrue(room.dp < SHORT_PAGE_BELOW)
        assertEquals(SHORT_MARK, doorCatSize(room.dp))
        val pinPad = 36f + 10f + 4 * (KEY_LEAST.value + 6f)
        // Padding, the cat, the name with its room, the gap, the status line, the pad.
        assertTrue(16f + SHORT_MARK.value + (2f + 26f + 7f) + 6f + 32f + pinPad <= room)
        // The cat gives way before the keys do.
        assertTrue(doorCatSize(SNUG_LOCK_BELOW - 1.dp) < doorCatSize(SNUG_LOCK_BELOW))
    }

    @Test
    fun theLongestPinsCirclesFitTheNarrowestPhone() {
        val width = 320f - 32f
        for (n in PinRules.MIN_DIGITS..PinRules.MAX_DIGITS) {
            val gap = choosingGap(width, n, 12f, 14f)
            assertTrue(gap >= 4f, "$n circles")
            assertTrue(n * 12f + (n - 1) * gap <= width + 0.01f, "$n circles")
        }
    }

    @Test
    fun aDigitFitsItsKeyAtTheLargestText() {
        assertEquals(32f, emberDigitSize(KEY_MOST))
        assertEquals(24f, emberDigitSize(KEY_LEAST))
        for (size in KEY_LEAST.value.toInt()..KEY_MOST.value.toInt()) {
            assertTrue(emberDigitSize(size.dp) * 1.2f * 1.5f <= size, "$size dp at 1.5")
        }
    }

    @Test
    fun aWordInItsSlotIsNeverCutInTheNewLook() {
        val slot = code("SetupScreens.kt").substringAfter("internal fun SlotText(").substringBefore("\n}\n")
        assertTrue("autoSize = sizes" in slot && "softWrap = false" in slot)
        val entry = code("SetupScreens.kt").substringAfter("internal fun TwelveWordEntry(").substringBefore("PhraseKeypad(entry")
        assertEquals(3, entry.split("SlotText(").size - 1, "the word, the letters typed and the hint")
        assertTrue("if (emberUi()) SlotText(words[i]" in code("UpgradeScreens.kt"))
    }

    // ---- The pages ----

    /** Every title, message and way out of the pages this step redrew, exactly as before it. */
    @Test
    fun everyMessageAndEveryWayOutIsKept() {
        val kept = mapOf(
            "UnlockScreens.kt" to listOf(
                "\"Use a PIN instead\"", "\"Use a pattern instead\"", "\"Forgot your \$what?\"", "\"Use \${com.cairnlabs.core.unlock.BiometricWords.now.name}\"", "= unlockStatus(pattern, remaining, checking, ",
                "Problem(", "PrimaryAction(USE_RECOVERY_WORDS, onRepair", "\"Back\"", "WAIT_TEXT", "status.warning",
                "repairConsentTitle(n)", "repairConsentButton(n), flow::agreeToLeaveOut", "StepWords(repairConsentBody(n))", "\"Cancel\"",
                "REPAIR_FAILED_TITLE, Tone.ERROR", "\"Try again\"", "StepWords(repairFailedText(flow.error, ", "Working(repairWorkingTitle(flow.reason))",
            ),
            "BackupScreens.kt" to listOf(
                "RESTORE_TITLE", "RESTORE_WELCOME", "RESTORE_START_TEXT", "RESTORE_WHERE", "RESTORE_FOLDER, icon", "\"Google Drive\"", "RESTORE_OTHER",
                "RESTORE_FILE, icon", "\"Set a screen lock first\"", "\"I've set one, continue\"", "\"Open settings\"", "\"Choose a backup\"",
                "\"Latest\"", "flow::backToStart", "RESTORE_COPY, flow::copyToPhone", "RESTORE_CHOOSE_ANOTHER, flow::declineCopy", "RESTORE_COPY_OFFER", "RESTORE_COPYING)",
                "\"Yes, keep both in step\"", "\"No, use only this phone\"", "RESTORE_THE_REST, flow::agreeToPartial", "restoreConsentText(flow.unreadableItems",
                "RESTORE_FAILED_TITLE, Tone.ERROR", "if (flow.canRetry) PrimaryAction(\"Try again\", flow::retry", "RESTORED_NOT_IN_BACKUPS, unlockKind",
            ),
            "UpgradeScreens.kt" to listOf(
                "\"A one-time upgrade\"", "\"Not now\", flow::cancel", "leaving it stops the upgrade", "\"I don't have my words\"", "\"I found my old words\"",
                "\"I've written it down\"", "\"Show the words\"", "\"Stop\", flow::cancel", "\"Not enough free space\"", "\"Try again\", flow::checkSpaceAgain",
                "\"Your vault is upgraded\"", "\"Open and turn on \${com.cairnlabs.core.unlock.BiometricWords.now.name}\"", "\"The upgrade stopped\"", "Your vault is as it was.",
            ),
            // P33.9: the words both phones say, moved out of the two pages above.
            "FirstRunWords.kt" to listOf(
                "\"Too many wrong tries\"", "\"Checking…\"", "\"Enter your PIN\"", "\"Draw your pattern\"", "USE_RECOVERY_WORDS = \"Use recovery words\"",
                "items cannot be opened", "Nothing has \" +", "been changed yet.", "REPAIR_FAILED_TITLE = \"The vault was not changed\"",
                "The phone's secure hardware is busy. Try again in a moment.", "Close other apps and try again.",
                "If the words are right, only a \" +", "The vault's key file is too damaged to repair. Only a backup can bring the photos back.",
                "Something went wrong. Nothing was changed, and trying again is safe.", "\"Repairing your vault\"", "\"Re-sealing your key\"",
                "RESTORE_TITLE = \"Restore\"", "RESTORE_WELCOME = \"Welcome back.\"", "RESTORE_WHERE = \"WHERE'S YOUR BACKUP?\"",
                "RESTORE_FOLDER = \"A backup folder\"", "RESTORE_OTHER = \"OTHER\"", "RESTORE_FILE = \"A single .vault file\"",
                "RESTORE_COPY = \"Copy and continue\"", "RESTORE_CHOOSE_ANOTHER = \"Choose another file\"", "RESTORE_COPYING = \"Copying the backup\"",
                "RESTORE_THE_REST = \"Restore the rest\"", "RESTORE_FAILED_TITLE = \"Nothing was restored\"",
            ),
        )
        for ((name, words) in kept) for (text in words) assertTrue(text in code(name), "$name lost: $text")
    }

    @Test
    fun aPagesWarningsAreNeverBehindItsButtons() {
        // The words come before the buttons in both looks, in one column that scrolls as a whole.
        val page = code("LockEmber.kt").substringAfter("internal fun StepPage(").substringBefore("\n}\n")
        val old = page.substringAfter("if (!emberUi()) {").substringBefore("return")
        val new = page.substringAfter("return")
        for (look in listOf(old, new)) assertTrue(look.indexOf("content()") in 0 until look.indexOf("actions()"))
        assertTrue("heightIn(min = stepPageRoom(barred))" in new, "it grows past the screen rather than cutting anything")
    }
}
