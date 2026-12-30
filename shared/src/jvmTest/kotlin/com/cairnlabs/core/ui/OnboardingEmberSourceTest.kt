package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.10: the new onboarding's rules that only the source can show. */
class OnboardingEmberSourceTest {

    private val main = File("src/commonMain/kotlin/com/cairnlabs/core")

    /** The code without comments. */
    private fun code(file: File): String =
        file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .lines().joinToString("\n") { it.replace(Regex("(?<!:)//.*$"), "") }

    private fun ui(name: String) = code(main.resolve("ui/$name"))
    private val app by lazy { code(main.resolve("VaultApp.kt")) }
    /** P33.7: the navigation, what a lock clears and which question may show. */
    private val nav by lazy { code(main.resolve("AppNav.kt")) }
    private val host by lazy { code(File("src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")) }

    @Test
    fun theOldLookKeepsItsOwnPages() {
        val setup = ui("SetupScreens.kt")
        assertTrue("if (emberUi()) EmberWelcome(flow, pager, notice, look, onRestore) else Welcome(flow, pager, notice, look, onRestore)" in setup)
        assertTrue("if (!emberUi()) SetupShortcut(flow)" in setup)
        for (name in listOf("OnboardingEmber.kt", "StartPages.kt")) assertTrue("if (!emberUi()) return" in ui(name), name)
        assertTrue("if (!host.emberUi || host.incoming.waiting) return null" in app)
    }

    @Test
    fun theCirclesAndThePlusAreOnlyOnSetupsFirstPin() {
        val asks = Regex("(?<!fun )\\bPinPad\\((?:[^()]|\\([^()]*\\))*\\bchoosing =")
        val users = main.walkTopDown().filter { it.extension == "kt" }.flatMap { f -> asks.findAll(code(f)).map { f.name } }.toList()
        assertEquals(listOf("SetupScreens.kt"), users, "one pad in the whole app")
        val setup = ui("SetupScreens.kt")
        assertTrue("val fresh = setup && emberUi()" in setup)
        assertTrue("if (fresh) PinPad(state = pinPad, onPin = onPin, compact = true, okFrom = continuesAt ?: PinRules.MIN_DIGITS, choosing = !confirming," in setup)
        assertFalse("choosing" in ui("UnlockScreens.kt"))
        val pads = ui("SecretPads.kt")
        assertTrue("choosing: Boolean = false," in pads)
        // It is given how many digits there are and whether the last try was refused, and nothing else.
        assertTrue("private fun ChoosingPinDots(length: Int, error: Boolean, modifier: Modifier)" in pads)
    }

    @Test
    fun nothingOnThePinPageReactsToWhichDigitsAreTyped() {
        val entry = ui("SetupScreens.kt").substringAfter("internal fun EnterSecret(").substringBefore("internal fun SecretPurpose.choosesKindHere")
        val cat = entry.substringAfter("if (fresh) {").substringBefore("}")
        assertTrue("Cat(CatPose.Face," in cat, "the still logo")
        assertFalse("pinPad" in cat || "length" in cat)
    }

    @Test
    fun nothingOfSetupIsKeptInSavedState() {
        for (name in listOf("OnboardingEmber.kt", "StartPages.kt", "SetupScreens.kt")) assertFalse("rememberSaveable" in ui(name), name)
        assertFalse("rememberSaveable" in code(main.resolve("setup/SetupFlow.kt")))
        // The five pages and the pages after them never touch a word, a PIN or a key.
        for (name in listOf("OnboardingEmber.kt", "StartPages.kt")) {
            for (secret in listOf("flow.words", "SecretBytes", "pinPad", "RecoveryPhrase")) assertFalse(secret in ui(name), "$name: $secret")
        }
    }

    @Test
    fun theWordsAreShownByTheMainButtonAndLeaveNoSecondWay() {
        val actions = ui("SetupScreens.kt").substringAfter("private fun PhraseActions(").substringBefore("internal object SpareKeyText")
        assertTrue("ShowOrWroteDown(flow.wordsShown, busy, onReveal = flow::showWords, onWroteDown = flow::wroteDown)" in actions)
        val button = ui("RecoveryWordsScreens.kt").substringAfter("internal fun ShowOrWroteDown(").substringBefore("/** The steps of")
        assertTrue("PrimaryAction(RecoveryWordsText.SHOW, onReveal, enabled = settled && !busy)" in button, "the PIN pad's OK, tapped once too often, shows no words")
        assertTrue("enabled = settled && wroteDownEnabled(shown, busy)" in button, "a second tap by mistake does not say they are written down")
        assertTrue("TonalAction(if (busy) \"Saving…\" else RecoveryWordsText.SAVE_FILE, flow::saveAsFile" in actions, "a file, as today")
        assertTrue("QuietAction(SpareKeyText.LATER, flow::skip" in actions, "later, with its warning, as today")
        assertTrue("if (flow.step == SetupStep.CONFIRM_SKIP) SkipSpareKeySheet(" in ui("SetupScreens.kt"))
    }

    /** Owner, 2026-12-23: over the words "Show the words" was lost. The decoy and Settings have setup's main button. */
    @Test
    fun everyWordsPageShowsThemWithTheMainButton() {
        val screens = ui("RecoveryWordsScreens.kt")
        assertTrue("showHere: Boolean = !emberUi()," in screens)
        assertTrue("if (emberUi()) ShowOrWroteDown(revealed, busy, onReveal, onWroteDown)" in screens)
        for (name in listOf("RecoveryWordsScreens.kt", "ProtectionScreens.kt")) assertTrue("onReveal = flow::showWords,\n" in ui(name), name)
    }

    /** Rule 3: Play is asked for the price only over an open vault, and only while the price page is up. */
    @Test
    fun thePriceIsAskedOnlyByThePricePageOverAnOpenVault() {
        val pages = ui("StartPages.kt")
        assertEquals(1, Regex("pro\\?\\.open\\(\\)").findAll(pages).count())
        val price = pages.substringAfter("private fun PricePage(").substringBefore("\n}\n")
        val connected = price.substringAfter("DisposableEffect(pro) {").substringBefore("\n    }")
        assertTrue("pro?.open()" in connected && "onDispose { pro?.close() }" in connected)
        assertFalse(Regex("\\.(buy|restore)\\(").containsMatchIn(pages), "nothing is bought here")
        val before = ui("OnboardingEmber.kt") + ui("SetupScreens.kt")
        assertFalse(Regex("\\.open\\(\\)|openPaywall|\\.price\\b|ProSheet\\(").containsMatchIn(before), "nothing before the vault asks Play")
        // Drawn in the unlocked branch alone.
        assertEquals(2, app.split("StartPagesHost(").size - 1, "one call and its definition")
        val unlocked = app.substringAfter("AppScreen.HOME -> com.cairnlabs.core.ui.UnlockArrival", "").substringBefore("AppScreen.LOCKED_SHARE ->")
        assertTrue("if (start != null) StartPagesHost(" in unlocked)
        assertTrue("val vault = host.openVault() ?: return" in app.substringAfter("private fun StartPagesHost("))
    }

    @Test
    fun thePagesAfterTheVaultEndWithALockAndNeverComeOverAnotherQuestion() {
        assertTrue("start = null" in nav.substringAfter("class HomeNav").substringAfter("fun locked() {").substringBefore("\n    }"))
        assertTrue("home.start == null" in nav.substringAfter("private val sheetMayShow: Boolean").substringBefore("\n\n"))
        for ((due, ask) in listOf("trialEndDue" to "askTrialEnd", "captureProDue" to "askCapturePro")) {
            assertTrue("val $due: Boolean get() = $ask && sheetMayShow\n" in nav, ask)
            assertTrue("if (app.$due) {" in app, ask)
        }
        // They begin only as the first camera of a vault made just now ends.
        assertEquals(1, app.split("startPagesAfter(host, end)").size - 1)
        assertTrue("onFirstCameraDone = { end -> app.firstCameraDone(end) { startPagesAfter(host, end) } }," in app)
        val done = nav.substringAfter("internal fun firstCameraDone(").substringBefore("\n    }")
        assertTrue(done.indexOf("if (home.ready) {") in 0 until done.indexOf("home.start = startPages()"))
        assertEquals(1, nav.split("startPages()").size - 1)
        assertFalse("Grace" in ui("StartPages.kt"), "no grace for the launcher's question (rule 5)")
    }

    /** The photo on the proof page is in memory only, and goes with the page. */
    @Test
    fun theProofPictureIsDecryptedIntoMemoryAndLetGo() {
        val loader = host.substringAfter("override fun pictureOf(").substringBefore("override fun newRecentlyDeleted(")
        for (disk in listOf("File(", "cacheDir", "filesDir", "outputStream", "MediaStore")) assertFalse(disk in loader, disk)
        assertTrue("photos.close()" in loader && "thumbnails.close()" in loader && "held?.close()" in loader)
        val proof = ui("StartPages.kt").substringAfter("private fun ProofPage(").substringBefore("private fun CountRow(")
        assertTrue("letGo()" in proof.substringAfter("onDispose {").substringBefore("}"))
        assertTrue("if (shot.byPhoneCamera) Text(StartText.BY_PHONE_CAMERA" in proof, "no nought is claimed for the phone's own camera")
    }

    @Test
    fun skipIsOnlyOnTheFirstCameraAndIsTheSameWayOutAsClose() {
        assertTrue("onSkip = onClose.takeIf { firstCamera })" in ui("CameraScreen.kt"))
        assertTrue("onSkip?.takeUnless { docScan || model.recording }" in ui("CameraTopBar.kt"))
    }
}
