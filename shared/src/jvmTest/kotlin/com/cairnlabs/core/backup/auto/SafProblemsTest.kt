package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.Problem
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

/** P10.7e: how a failure from the storage access framework is told to the user (plan decision 5, review focus 2). */
class SafProblemsTest {

    @Test
    fun aMissingTreeIsUnreachable() {
        assertEquals(Problem.UNREACHABLE, problemOf(FileNotFoundException()))
    }

    @Test
    fun aNullCursorOrCreateFromAGoneFolderIsUnreachable() {
        // SafFolder throws FileNotFoundException for a null cursor or a null create.
        assertEquals(Problem.UNREACHABLE, problemOf(FileNotFoundException("the folder could not be listed")))
    }

    @Test
    fun aRevokedGrantIsUnreachable() {
        assertEquals(Problem.UNREACHABLE, problemOf(SecurityException("permission denied")))
    }

    @Test
    fun aVanishedTreeIllegalArgumentIsUnreachable() {
        assertEquals(Problem.UNREACHABLE, problemOf(IllegalArgumentException("Failed to determine if document exists")))
    }

    @Test
    fun noSpaceLeftInTheMessageIsFull() {
        assertEquals(Problem.FULL, problemOf(IOException("write failed: ENOSPC (No space left on device)")))
    }

    @Test
    fun noSpaceLeftInTheCauseIsFull() {
        assertEquals(Problem.FULL, problemOf(IOException("write failed", IOException("ENOSPC"))))
    }

    @Test
    fun otherIoFailuresAreFailed() {
        assertEquals(Problem.FAILED, problemOf(IOException("broken pipe")))
    }

    @Test
    fun anythingElseIsFailed() {
        assertEquals(Problem.FAILED, problemOf(IllegalStateException("boom")))
        assertEquals(Problem.FAILED, problemOf(RuntimeException()))
    }
}
