package com.cairnlabs.core.firstrun

import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.protection.KeypadOrder
import com.cairnlabs.core.ui.SecretPurpose
import com.cairnlabs.core.ui.Tone
import com.cairnlabs.core.unlock.ChoosesNewSecret
import com.cairnlabs.core.unlock.FakeFingerprint
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.SecretChoice
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import com.cairnlabs.core.unlock.UnlockStep
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P33.9: the models behind the iPhone's SwiftUI first-run screens (firstrun/). They follow Android's pads and
 * `EnterSecret` step for step, so these tests drive them as SwiftUI would: one key or dot at a time.
 */
class FirstRunModelsTest {

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
    }

    // ---- PIN pad ----

    @Test
    fun aPinPadKeepsDigitsInKotlinAndHandsThemOverOnce() {
        val pad = PinPadModel()
        assertEquals(KeypadOrder.USUAL, pad.order)
        for (place in listOf(0, 1, 2, 3, 4)) pad.press(place) // 1 2 3 4 5
        assertEquals(5, pad.length)
        assertNull(pad.take(), "under six digits nothing is handed over")
        pad.press(9) // 0
        val pin = assertNotNull(pad.take())
        assertContentEquals("123450".encodeToByteArray(), pin.copyToUnmanagedByteArray())
        pin.close()
        assertEquals(0, pad.length, "OK empties the pad")
    }

    @Test
    fun deleteWrongAndCloseWipe() {
        val pad = PinPadModel()
        repeat(3) { pad.press(it) }
        pad.delete()
        assertEquals(2, pad.length)
        pad.wrong()
        assertEquals(0, pad.length)
        assertTrue(pad.showError)
        pad.press(0)
        assertFalse(pad.showError, "the next key clears the error")
        pad.close()
        assertEquals(0, pad.length)
        assertFalse(pad.press(1), "a closed pad takes nothing")
        assertNull(pad.take(1))
    }

    @Test
    fun aShuffledPadDrawsNewPlacesAfterAWrongPin() {
        val pad = PinPadModel(shuffle = { true })
        assertTrue(pad.shuffled)
        assertEquals((0..9).toSet(), pad.order.toSet())
        val digit = pad.order[4]
        pad.press(4)
        val one = pad.take(1)!!
        assertEquals(('0'.code + digit).toByte(), one.copyToUnmanagedByteArray()[0])
        one.close()
        pad.wrong()
        assertEquals((0..9).toSet(), pad.order.toSet())
    }

    // ---- Pattern pad ----

    @Test
    fun aPatternPicksUpTheDotPassedOverAndIsHandedOverAtFourDots() {
        val pad = PatternPadModel()
        pad.begin()
        assertTrue(pad.touching)
        pad.touch(0)
        pad.touch(2) // passes over 1
        assertEquals(listOf(0, 1, 2), (0 until pad.length).map(pad::dotAt))
        pad.touch(5)
        val pattern = assertNotNull(pad.end())
        assertContentEquals(byteArrayOf(0, 1, 2, 5), pattern.copyToUnmanagedByteArray())
        pattern.close()
        assertFalse(pad.touching)
        assertEquals(4, pad.length, "the trail stays until the next touch")
        pad.begin()
        assertEquals(0, pad.length)
    }

    @Test
    fun aShortPatternIsWipedAndNotHandedOver() {
        val pad = PatternPadModel()
        pad.begin()
        pad.touch(0)
        pad.touch(1)
        assertNull(pad.end())
        assertEquals(0, pad.length)
        assertFalse(pad.touch(3), "no touch without a finger down")
    }

    @Test
    fun theCatCoversItsEyesFromTheCountAndTheTouchOnly() {
        val pin = PinPadModel()
        val pattern = PatternPadModel()
        assertFalse(catCovers(pin, pattern))
        pin.press(0)
        assertTrue(catCovers(pin, null))
        assertFalse(catCovers(null, pattern))
        pattern.begin()
        assertTrue(catCovers(null, pattern))
    }

    // ---- New PIN or pattern ----

    /** A [ChoosesNewSecret] that records what reaches it, with a real [SecretChoice]. */
    private class Chooser(var reader: Boolean = false) : ChoosesNewSecret {
        override val choice = SecretChoice().also { it.kind = UnlockKind.PIN }
        override val screenReaderOn get() = reader
        var confirming = false
        var used = 0
        var tried = 0
        var confirmed: ByteArray? = null
        override val warned get() = !confirming && choice.hasFirst && choice.assessment?.warnings?.isNotEmpty() == true && used == 0
        override fun choose(kind: UnlockKind) {
            check(!warned) { "as RestoreFlow and RepairFlow: no new kind on the warning page" }
            choice.drop()
            choice.kind = kind
        }
        override fun entered(secret: SecretBytes) {
            if (choice.enter(secret) == SecretChoice.Entered.CONFIRM) confirming = true
        }
        override fun useAnyway() {
            used++
            confirming = true
        }
        override fun tryAnother() {
            tried++
            choice.drop()
        }
        override fun confirmed(secret: SecretBytes) {
            val copy = secret.copyToUnmanagedByteArray()
            if (choice.confirm(secret)) confirmed = copy
        }
        override fun startOver() {
            choice.drop()
            confirming = false
        }
    }

    private fun NewSecretModel.type(vararg places: Int) = places.forEach { press(it) }

    @Test
    fun aNewPinIsEnteredThenItsRepeatGoesOnByItselfAtTheSameLength() {
        val flow = Chooser()
        val model = NewSecretModel(flow, SecretPurpose.SETUP, confirming = { flow.confirming })
        assertEquals("Choose a PIN", model.title)
        assertEquals("6 to 16 digits. Longer is safer.", model.hint?.line)
        model.type(0, 4, 8, 2, 6, 9, 1) // 1 5 9 3 7 0 2
        assertFalse(model.isConfirming)
        model.ok()
        assertTrue(model.isConfirming)
        assertEquals("Once more", model.title)
        assertEquals(7, model.repeatContinuesAt)
        model.type(0, 4, 8, 2, 6, 9)
        assertNull(flow.confirmed, "not compared before the first PIN's length")
        model.press(1)
        assertContentEquals("1593702".encodeToByteArray(), flow.confirmed)
    }

    @Test
    fun aNewPinShowsACircleForEachDigitAndAPlusUntilSixteen() {
        val flow = Chooser()
        val model = NewSecretModel(flow, SecretPurpose.SETUP, confirming = { flow.confirming })
        for (typed in 0..16) {
            assertEquals(typed.coerceIn(6, 16), model.pinCircles, "$typed typed")
            assertEquals(typed < 16, model.pinPlus, "$typed typed")
            if (typed < 16) model.type(typed % 9)
        }
    }

    @Test
    fun theLineUnderTheCirclesFollowsTheLengthAndAsksForTheSamePinAgain() {
        val flow = Chooser()
        val model = NewSecretModel(flow, SecretPurpose.SETUP, confirming = { flow.confirming })
        model.type(0, 4, 8, 2, 6, 9, 1, 3) // 1 5 9 3 7 0 2 4
        assertEquals("Good. You can still add more.", model.hint?.line)
        assertEquals(Tone.OK, model.hint?.tone)
        model.ok()
        assertEquals("Enter the same PIN again", model.hint?.line)
    }

    @Test
    fun aMismatchTurnsTheDotsRoseAndStartOverDropsTheFirst() {
        val flow = Chooser()
        val model = NewSecretModel(flow, SecretPurpose.RESTORE, confirming = { flow.confirming })
        model.type(0, 4, 8, 2, 6, 9, 1)
        model.ok()
        model.type(1, 1, 1, 1, 1, 1, 1)
        assertTrue(model.pin!!.showError)
        assertEquals("That didn't match. Try again.", model.hint?.line)
        assertEquals(Tone.ERROR, model.hint?.tone)
        model.startOver()
        assertFalse(flow.choice.hasFirst)
        assertFalse(model.isConfirming)
    }

    @Test
    fun anEasyPinIsUsedWithOk() {
        val flow = Chooser()
        val model = NewSecretModel(flow, SecretPurpose.SETUP, confirming = { flow.confirming })
        model.type(0, 1, 2, 3, 4, 5) // 123456: counting up
        assertEquals(Tone.WARN, model.hint?.tone)
        model.ok()
        assertEquals(1, flow.used, "OK on a warned PIN means use it (P21.33)")
        assertTrue(model.isConfirming)
    }

    @Test
    fun switchingKindWipesThePadAndVoiceOverKeepsThePin() {
        val flow = Chooser()
        val model = NewSecretModel(flow, SecretPurpose.REPAIR, confirming = { flow.confirming })
        model.type(0, 1, 2)
        val pin = model.pin!!
        model.switchKind()
        assertTrue(model.pattern)
        assertNull(model.pin)
        assertNotNull(model.patternPadModel)
        assertEquals(0, pin.length, "the old pad is wiped")
        val reader = Chooser(reader = true)
        val read = NewSecretModel(reader, SecretPurpose.SETUP, confirming = { false })
        assertFalse(read.offersOtherKind)
        assertNotNull(read.screenReaderNote)
        read.switchKind()
        assertFalse(read.pattern)
    }

    @Test
    fun aShortPatternSaysSoAndLeavingTheAppWipes() {
        val flow = Chooser().also { it.choose(UnlockKind.PATTERN) }
        val model = NewSecretModel(flow, SecretPurpose.SETUP, confirming = { flow.confirming })
        model.patternBegin()
        model.patternTouch(0)
        model.patternEnd()
        assertTrue(model.tooShort)
        assertEquals("Connect at least 4 dots.", model.hint?.line)
        model.patternBegin()
        assertFalse(model.tooShort)
        model.patternTouch(0)
        model.background()
        assertEquals(0, model.patternPadModel!!.length)
        model.close()
        assertNull(model.pin)
        assertNull(model.patternPadModel)
    }

    @Test
    fun theRepeatGetsAFreshPadSoTheFirstEntryIsNeverStillThere() {
        val flow = Chooser().also { it.choose(UnlockKind.PATTERN) }
        val model = NewSecretModel(flow, SecretPurpose.SETUP, confirming = { flow.confirming })
        val first = model.patternPadModel!!
        model.patternBegin()
        for (dot in listOf(0, 3, 4, 5, 8)) model.patternTouch(dot)
        model.patternEnd()
        if (model.warned) model.useAnyway()
        assertTrue(model.isConfirming)
        val repeat = model.patternPadModel!!
        assertTrue(repeat !== first, "a new pad for the repeat")
        assertEquals(0, repeat.length)
        assertEquals(0, first.length, "the first pattern's pad is wiped")
    }

    @Test
    fun switchingKindOnAnEasyPatternsWarningDropsItFirst() {
        val flow = Chooser().also { it.choose(UnlockKind.PATTERN) }
        val model = NewSecretModel(flow, SecretPurpose.RESTORE, confirming = { flow.confirming })
        model.patternBegin()
        for (dot in listOf(0, 1, 2, 5, 8)) model.patternTouch(dot) // an L: straight lines
        model.patternEnd()
        assertTrue(model.warned)
        model.switchKind() // the flow would refuse a new kind on the warning page
        assertEquals(1, flow.tried)
        assertFalse(model.pattern)
    }

    // ---- Twelve words ----

    @Test
    fun everyLetterTypesLikeAnyKeyboard() {
        // P33.10b (Owner, iPhone 12, build 13): no letter is refused or greyed; a dead end offers nothing until deleted.
        val words = TwelveWordModel()
        words.letter('x')
        words.letter('q')
        assertEquals("xq", words.typed)
        assertTrue(words.suggestions().isEmpty())
        assertNull(words.exact())
        words.delete()
        words.delete()
        words.letter('z')
        words.letter('o')
        words.letter('o')
        assertEquals("zoo", words.wordAt(0))
    }

    @Test
    fun wordsAreTypedOnTheAppsOwnKeypad() {
        val words = TwelveWordModel()
        assertTrue(words.letterOn('z'))
        words.letter('z')
        words.letter('o')
        words.letter('o') // "zoo": no other word starts with it, so it is taken at once
        assertEquals("zoo", words.wordAt(0))
        assertEquals(1, words.current)
        words.letter('l')
        words.letter('a')
        words.letter('w')
        assertEquals("law", words.exact())
        assertEquals("law", words.suggestions().first())
        assertNull(words.wordAt(1), "a word that starts others waits for a tap")
        assertEquals(words.suggestionCount(), words.suggestions().size)
        assertTrue(words.isExact(0))
        assertEquals("lawn", words.suggestionAt(1))
        words.takeSuggestion(1)
        assertEquals("lawn", words.wordAt(1))
        words.select(0)
        assertEquals("", words.typed)
        assertFalse(words.complete)
        assertNull(words.words())
        words.clear()
        assertNull(words.wordAt(0))
        assertEquals(0, words.current)
    }

    @Test
    fun allTwelveGiveTheListInOrder() {
        val words = TwelveWordModel()
        val phrase = AppVaults.phrase().words()
        for (w in phrase) {
            val slot = words.current
            w.forEach { words.letter(it) }
            if (words.wordAt(slot) == null) words.take(w)
        }
        assertTrue(words.complete)
        assertEquals(phrase, words.words())
    }

    @Test
    fun deleteTakesALetterThenTheWordThenGoesBack() {
        // Owner, iPhone 12, build 17: Delete did nothing once a word was in.
        val words = TwelveWordModel()
        assertFalse(words.canDelete, "nothing typed in the first box")
        "zoo".forEach { words.letter(it) }
        assertEquals(1, words.current)
        words.letter('l')
        words.delete()
        assertEquals("", words.typed)
        assertEquals(1, words.current, "the letter went, not the box")
        assertTrue(words.canDelete)
        words.delete()
        assertEquals(0, words.current)
        assertEquals("zoo", words.wordAt(0), "going back keeps the word")
        words.delete()
        assertNull(words.wordAt(0))
        assertFalse(words.canDelete)
        words.delete()
        assertEquals(0, words.current)
    }

    @Test
    fun theLastWordTypedIsSeenByItsWatchAndCanBeDeleted() {
        // Owner, iPhone 12, build 17: the twelfth word, in whichever box, did not show until another box was tapped.
        val words = TwelveWordModel()
        for (i in 0 until words.count) {
            words.select(i)
            words.take("zoo")
        }
        words.select(5)
        words.delete()
        assertFalse(words.complete)
        "abandon".forEach { words.letter(it) }
        assertEquals(5, words.current, "no empty box is left to go to")
        assertEquals("abandon", words.wordAt(5))
        assertEquals("", words.typed)
        assertTrue(words.complete)
        words.delete()
        assertNull(words.wordAt(5))
        assertFalse(words.complete)
    }

    // ---- Unlock ----

    @Test
    fun aDrawnPatternUnlocksThroughTheFlow() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).lock()
        val opened = mutableListOf<UnlockedVaultV2>()
        val flow = UnlockFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), FakeUnlockPlatform(), { it() }, { it() },
            onUnlocked = { vault, _ -> opened += vault },
            fingerprint = FakeFingerprint(on = false),
        )
        val model = UnlockScreenModel(flow)
        model.opened()
        assertTrue(model.pattern)
        // A wrong pattern first: the flow says so, and the trail turns rose.
        draw(model, AppVaults.wrongPattern)
        assertTrue(flow.wrong)
        model.wrongSeen()
        assertTrue(model.patternPadModel!!.showError)
        assertTrue(model.status().alarm)
        draw(model, AppVaults.pattern)
        assertEquals(1, opened.size)
        opened.single().lock()
        model.close()
    }

    @Test
    fun theUnlockPinPadTakesNothingUnderSixDigits() {
        val fs = MemoryFileSystem()
        AppVaults.create(fs).lock()
        val flow = UnlockFlow(VaultStoreV2(fs), UnlockKindStore(fs), FakeUnlockPlatform(), { it() }, { it() }, onUnlocked = { v, _ -> v.lock() }, fingerprint = FakeFingerprint(on = false))
        val model = UnlockScreenModel(flow)
        model.opened()
        model.switchKind()
        assertFalse(model.pattern)
        repeat(5) { model.press(it) }
        model.ok()
        assertEquals(UnlockStep.ENTER, flow.step)
        assertEquals(5, model.pin!!.length, "nothing was taken")
        assertTrue(model.catCovers)
        model.background()
        assertEquals(0, model.pin!!.length)
        assertNotEquals(true, model.status().alarm)
        model.close()
    }

    private fun draw(model: UnlockScreenModel, pattern: ByteArray) {
        model.patternBegin()
        for (dot in pattern) model.patternTouch(dot.toInt())
        model.patternEnd()
    }

    // ---- Session lifetime ----

    @Test
    fun aSessionStartsHearsTheBackgroundAndClosesOnce() {
        val log = mutableListOf<String>()
        var hook: (() -> Unit)? = null
        val session = FlowSession(
            background = { onBackground ->
                hook = onBackground
                ({ log += "removed" })
            },
            start = { log += "start" },
            onBackground = { log += "background" },
            dispose = { log += "dispose" },
        )
        hook!!()
        session.close()
        session.close()
        hook!!()
        assertEquals(listOf("start", "background", "removed", "dispose"), log)
        assertTrue(session.isClosed)
    }
}
