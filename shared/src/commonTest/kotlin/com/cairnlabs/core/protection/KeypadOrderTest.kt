package com.cairnlabs.core.protection

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.settings.AppSettingsStore
import com.cairnlabs.core.ui.PinPadState
import com.cairnlabs.core.ui.settingsOutline
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** P15.5: the shuffled PIN keypad (plan D6, settings flag bit 4). */
class KeypadOrderTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private fun isPermutation(order: List<Int>) = order.sorted() == (0..9).toList()

    @Test
    fun theUsualOrderIsOneToNineThenZero() {
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 0), KeypadOrder.USUAL)
    }

    @Test
    fun everyShuffleIsAPermutationOfZeroToNine() {
        repeat(300) { assertTrue(isPermutation(KeypadOrder.shuffled())) }
    }

    @Test
    fun shufflesDiffer() {
        val seen = (1..40).map { KeypadOrder.shuffled() }.toSet()
        assertTrue(seen.size > 30, "40 draws of 3.6 million orders are nearly all different, got ${seen.size}")
    }

    /** Bytes at or above 250 (the largest multiple of 10 under 256, for the first draw's bound 10) are thrown away, not wrapped. */
    @Test
    fun rejectionSamplingThrowsAwayTheBiasedBytes() {
        // Bound 9 first (i = 9 is index 9 -> bound 10: limit 250). 255 and 250 must be skipped, then 3 gives 3.
        var calls = 0
        val bytes = byteArrayOf(255.toByte(), 250.toByte(), 3) + ByteArray(40) { 0 }
        val order = KeypadOrder.shuffled { n -> calls++; bytes.copyOf(n) }
        assertTrue(isPermutation(order))
        // i = 9 swaps with j = 3 (digit 4 trades with digit 0), so place 9 now holds 4, not 0.
        assertEquals(4, order[9])
        assertEquals(1, calls, "one batch is enough")
    }

    @Test
    fun theSourceIsRefilledWhenItRunsOut() {
        var calls = 0
        val order = KeypadOrder.shuffled { n -> calls++; ByteArray(n) { it.toByte() } }
        assertTrue(isPermutation(order))
        assertTrue(calls >= 1)
        // A source that gives nothing is an error, not a loop.
        assertFailsWithState { KeypadOrder.shuffled { ByteArray(0) } }
    }

    private fun assertFailsWithState(block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalStateException) {
            return
        }
        error("expected IllegalStateException")
    }

    @Test
    fun allOrdersAreReachable() {
        // Uniformity smoke test: each digit lands in place 0 a fair share of 2,000 draws (expected 200, loose bounds).
        val counts = IntArray(10)
        repeat(2000) { counts[KeypadOrder.shuffled()[0]]++ }
        for (c in counts) assertTrue(c in 110..300, "uneven: ${counts.toList()}")
    }

    // ---- The pad's state ---------------------------------------------------------------------------

    @Test
    fun offGivesTheUsualLayoutAndNeverChangesIt() {
        val pad = PinPadState { false }
        try {
            assertEquals(KeypadOrder.USUAL, pad.order)
            assertFalse(pad.shuffled)
            pad.showError = true
            pad.clear()
            assertEquals(KeypadOrder.USUAL, pad.order)
            assertFalse(pad.shuffled)
        } finally {
            pad.dispose()
        }
    }

    @Test
    fun onShufflesWhenShownAndAfterEachWrongGuess() {
        val pad = PinPadState { true }
        try {
            assertTrue(pad.shuffled)
            assertTrue(isPermutation(pad.order))
            val seen = mutableSetOf(pad.order)
            repeat(5) {
                pad.showError = false
                val before = pad.order
                pad.showError = true
                assertTrue(isPermutation(pad.order))
                assertNotEquals(before, pad.order, "a new order after a wrong guess")
                seen += pad.order
            }
            // The same wrong state set twice does not reshuffle again.
            val now = pad.order
            pad.showError = true
            assertEquals(now, pad.order)
        } finally {
            pad.dispose()
        }
    }

    @Test
    fun theSettingIsReadEachTimeSoASwitchCountsAtOnce() {
        var on = false
        val pad = PinPadState { on }
        try {
            assertEquals(KeypadOrder.USUAL, pad.order)
            on = true
            pad.showError = true
            assertTrue(pad.shuffled)
            on = false
            pad.clear()
            assertEquals(KeypadOrder.USUAL, pad.order)
        } finally {
            pad.dispose()
        }
    }

    @Test
    fun aFailingSettingReadFallsBackToTheUsualLayout() {
        val pad = PinPadState { error("no settings") }
        try {
            assertEquals(KeypadOrder.USUAL, pad.order)
        } finally {
            pad.dispose()
        }
    }

    // ---- Settings ----------------------------------------------------------------------------------

    @Test
    fun theSwitchIsBitFourOfByteFiveAndRoundTrips() {
        val bytes = AppSettingsStore.encode(AppSettings(shuffleKeypad = true))
        assertEquals(1 or 16, bytes[5].toInt() and 0xFF, "bit 0 (the pattern, on by default) and bit 4")
        assertEquals(1, AppSettingsStore.encode(AppSettings())[5].toInt() and 0xFF)
        assertEquals(true, AppSettingsStore.decode(bytes)?.shuffleKeypad)
        assertEquals(false, AppSettingsStore.decode(AppSettingsStore.encode(AppSettings()))?.shuffleKeypad)
        assertEquals(AppSettings(shuffleKeypad = true, pinAfterRestart = true, lockdownPending = true, lastSecretUnlockBoot = 7), AppSettingsStore.decode(AppSettingsStore.encode(AppSettings(shuffleKeypad = true, pinAfterRestart = true, lockdownPending = true, lastSecretUnlockBoot = 7))))
    }

    @Test
    fun theProtectionSectionShowsTheSwitchAndItsPointerToTheInvisiblePattern() {
        val rows = settingsOutline(fingerprintShown = true, storage = true, backup = true, autoBackup = true, reminder = true, coercion = AppVaults.create(MemoryFileSystem()).use { ProtectionModel.of(it.manifest) })
        val at = rows.indexOf(ProtectionModel.SHUFFLE_KEYPAD_TITLE)
        assertTrue(at > rows.indexOf(com.cairnlabs.core.ui.VaultGroup.LOCK.title))
        // P26.4: a PIN vault shows the shuffle and a pattern vault the trail, so no pointer line sits between them.
        assertEquals(at + 1, rows.indexOf("Show pattern lines"))
        assertEquals(-1, rows.indexOf(ProtectionModel.INVISIBLE_PATTERN_HELP))
    }
}
