package com.cairnlabs.core.ui

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.sync.HeldCounts
import com.cairnlabs.core.sync.HeldDeletes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The words of the card about another phone's deletes, as Owner approved them on 2026-12-28 (docs/HANDOFF_STEP_4.md, "Words for held deletes"), and its next step. */
class HeldWordsTest {

    private fun assertWords(counts: HeldCounts, notice: String, keep: String, delete: String, title: String, text: String) {
        assertEquals(notice, HeldWords.notice(counts))
        assertEquals(keep, HeldWords.keep(counts))
        assertEquals(delete, HeldWords.delete(counts))
        assertEquals(title, HeldWords.title(counts))
        assertEquals(text, HeldWords.text(counts))
    }

    private val one = "1 item was deleted on another phone. It's still on this phone. Keep it on every phone, or delete it here too?"
    private val twelve = "12 items were deleted on another phone. They're still on this phone. Keep them on every phone, or delete them here too?"

    @Test
    fun oneThatGoesToRecentlyDeleted() =
        assertWords(HeldCounts(toRecentlyDeleted = 1), one, "Keep it", "Move to Recently deleted", "Move it to Recently deleted?", "You can still restore it there.")

    @Test
    fun oneThatIsDeletedForGood() =
        assertWords(HeldCounts(forGood = 1), one, "Keep it", "Delete for good", "Delete it for good on this phone too?", "This can't be undone.")

    @Test
    fun oneThatIsInRecentlyDeletedHere() = assertWords(
        HeldCounts(outOfRecentlyDeleted = 1),
        "1 item was deleted for good on another phone. It's still in Recently deleted on this phone. Keep it there, or delete it for good?",
        "Keep it", "Delete for good", "Delete it for good on this phone too?", "This can't be undone.",
    )

    @Test
    fun severalThatGoToRecentlyDeleted() =
        assertWords(HeldCounts(toRecentlyDeleted = 12), twelve, "Keep them", "Move to Recently deleted", "Move them to Recently deleted?", "You can still restore them there.")

    @Test
    fun severalThatAreDeletedForGood() {
        assertWords(HeldCounts(forGood = 12), twelve, "Keep them", "Delete for good", "Delete them for good on this phone too?", "This can't be undone.")
        // Some of them are in Recently deleted here, which is on this phone too.
        assertWords(HeldCounts(forGood = 5, outOfRecentlyDeleted = 7), twelve, "Keep them", "Delete for good", "Delete them for good on this phone too?", "This can't be undone.")
    }

    @Test
    fun severalThatAreInRecentlyDeletedHere() = assertWords(
        HeldCounts(outOfRecentlyDeleted = 12),
        "12 items were deleted for good on another phone. They're still in Recently deleted on this phone. Keep them there, or delete them for good?",
        "Keep them", "Delete for good", "Delete them for good on this phone too?", "This can't be undone.",
    )

    @Test
    fun aMix() {
        fun text(bin: Int, good: Int, out: Int = 0) = HeldCounts(bin, good, out).let {
            assertEquals("Keep them", HeldWords.keep(it))
            assertEquals("Delete them here too", HeldWords.delete(it))
            assertEquals("Delete them on this phone too?", HeldWords.title(it))
            HeldWords.text(it)
        }
        assertEquals(twelve, HeldWords.notice(HeldCounts(5, 7)))
        assertEquals("5 go to Recently deleted. 7 are deleted for good, which can't be undone.", text(5, 7))
        assertEquals("1 goes to Recently deleted. 1 is deleted for good, which can't be undone.", text(1, 1))
        assertEquals("1 goes to Recently deleted. 7 are deleted for good, which can't be undone.", text(1, 7))
        assertEquals("5 go to Recently deleted. 1 is deleted for good, which can't be undone.", text(5, 0, 1))
        assertEquals("5 go to Recently deleted. 7 are deleted for good, which can't be undone.", text(5, 3, 4))
    }

    // ---- The next step ---------------------------------------------------------------------------------------

    private fun ids(vararg n: Int) = n.map { ObjectId.of(ByteArray(16) { _ -> it.toByte() }) }.toSet()

    /** An open vault, as far as the card asks it. */
    private class Vault(var waits: HeldDeletes) {
        val deleted = mutableListOf<HeldDeletes>()
        val flow = HeldDeletesFlow {
            HeldDeletesActions(
                count = { it(waits) },
                delete = { seen, onDone -> if (seen == waits) { deleted += seen; onDone(null) } else onDone(waits) },
            )
        }
    }

    @Test
    fun theNextStepCountsAnew() {
        val v = Vault(HeldDeletes(forGood = ids(1, 2)))
        v.waits = HeldDeletes(forGood = ids(2)) // the owner deleted or restored the other one after the card was drawn
        v.flow.open()
        assertEquals(HeldDeletes(forGood = ids(2)), v.flow.asking)
        v.flow.confirm()
        assertNull(v.flow.asking)
        assertEquals(listOf(HeldDeletes(forGood = ids(2))), v.deleted)
    }

    @Test
    fun withNothingLeftNoNextStepOpens() {
        val v = Vault(HeldDeletes.NONE)
        v.flow.open()
        assertNull(v.flow.asking)
    }

    @Test
    fun whatChangedUnderTheNextStepIsShownBeforeAnythingGoes() {
        val v = Vault(HeldDeletes(toRecentlyDeleted = ids(1)))
        v.flow.open()
        val more = HeldDeletes(toRecentlyDeleted = ids(1), forGood = ids(2)) // a sync brought another one
        v.waits = more
        v.flow.confirm()
        assertEquals(emptyList(), v.deleted)
        assertEquals(more, v.flow.asking)
        v.waits = HeldDeletes.NONE
        v.flow.confirm()
        assertEquals(emptyList(), v.deleted)
        assertNull(v.flow.asking, "nothing is left to ask about")
    }

    @Test
    fun cancelDeletesNothing() {
        val v = Vault(HeldDeletes(forGood = ids(1)))
        v.flow.open(); v.flow.cancel(); v.flow.confirm()
        assertNull(v.flow.asking)
        assertEquals(emptyList(), v.deleted)
    }
}
