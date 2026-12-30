package com.cairnlabs.core.ui

import kotlin.test.Test
import kotlin.test.assertTrue

/** P18.9b: what the "Delete after…" dialog promises. */
class TimerDialogsTest {

    @Test
    fun theDialogPromisesDeletionForGoodAndNotRecentlyDeleted() {
        val one = deleteAfterPromise(1)
        assertTrue(one.startsWith("This item will be deleted for good"))
        assertTrue("does not go to Recently deleted" in one)
        assertTrue("first time the vault is open after that time" in one)
        assertTrue("Keep removes the timer." in one)
        assertTrue(deleteAfterPromise(4).startsWith("These 4 items will be deleted for good"))
    }
}
