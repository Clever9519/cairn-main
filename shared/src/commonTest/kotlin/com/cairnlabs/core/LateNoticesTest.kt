package com.cairnlabs.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P36.14: what a vault says after its lock is said in that vault only, never in a decoy. */
class LateNoticesTest {
    private val late = LateNotices()

    @Test
    fun whatIsSaidWhileTheVaultIsOpenShowsAtOnceAndIsNotKept() {
        assertTrue(late.showsNow(from = 3, open = 3, text = "a"))
        assertNull(late.take(3))
    }

    @Test
    fun saidAfterTheLockItWaitsForThatVaultAndTheDecoySeesNothing() {
        assertFalse(late.showsNow(from = 3, open = null, text = "lost"))
        assertNull(late.take(7), "the decoy opened")
        assertEquals("lost", late.take(3))
        assertNull(late.take(3), "said once")
    }

    @Test
    fun saidWhileADecoyIsOpenItDoesNotShowThere() {
        assertFalse(late.showsNow(from = 3, open = 7, text = "lost"))
        assertNull(late.take(7))
        assertEquals("lost", late.take(3))
    }

    @Test
    fun severalAreSaidTogetherAndTheSameOnlyOnce() {
        for (text in listOf("a", "b", null)) late.showsNow(3, null, text)
        assertEquals("a\nb", late.take(3))
        late.showsNow(3, null, "a"); late.showsNow(3, null, "a")
        assertEquals("a", late.take(3))
    }

    @Test
    fun anErasedVaultHasNothingToSay() {
        late.showsNow(3, null, "a")
        late.clear()
        assertNull(late.take(3))
    }
}
