package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.AutoBackupState
import com.cairnlabs.core.backup.auto.BackupInterval
import com.cairnlabs.core.backup.auto.DriveDestinationState
import com.cairnlabs.core.backup.auto.FolderDestinationState
import com.cairnlabs.core.backup.set.Problem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P33.22 item 13: the top of the iPhone's Backup page and the Vault tab's card, in every state. */
class IphoneBackupPageTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val done = now - 3_600_000L
    private val folder = FolderDestinationState("bookmark", "Backups", headGenerationThere = 3, itemsThere = 12, lastSuccessAt = done, lastAttemptAt = done)
    private val fresh = folder.copy(headGenerationThere = 0, itemsThere = 0, lastSuccessAt = 0, lastAttemptAt = 0)

    private fun view(folder: FolderDestinationState? = null, words: Boolean = true, interval: BackupInterval = BackupInterval.AFTER_CHANGES) =
        BackupPageView(known = true, state = AutoBackupState(interval, folder), now = now, wordsSaved = words)

    private fun top(view: BackupPageView, ready: Boolean = true, backingUp: Boolean = false, first: Boolean = false, file: Long = 0) =
        iphoneBackupTop(view, ready, backingUp, first, file)

    @Test
    fun withoutTheWordsTheyComeFirstAndTheSwitchesAreGrey() {
        val t = top(view(words = false))
        assertEquals("Backup is off", t.title)
        assertEquals("Save your 12 recovery words first. Without them, a backup cannot be opened.", t.line)
        assertEquals(listOf("Show and Write Down", "Save as a File"), listOf(t.mainButton, t.secondButton))
        assertEquals(IphoneBackupStep.WORDS to CatMood.CAREFUL, t.mainStep to t.cat)
        assertTrue(t.switchesGrey && t.mainReady && t.part == 0f)
        // Turned on before, and finished: still not safe, but it can be turned off.
        val on = top(view(folder, words = false))
        assertEquals("Save your recovery words", on.title)
        assertFalse(on.whole || on.switchesGrey)
        assertEquals(IphoneBackupStep.WORDS, on.mainStep)
    }

    @Test
    fun offAsksForAFolderAndNamesNothingElse() {
        val t = top(view())
        assertEquals("Backup is off", t.title)
        assertEquals("Turn on a folder, so losing this iPhone doesn't mean losing what's in here.", t.line)
        assertEquals("Turn On" to IphoneBackupStep.CHOOSE_FOLDER, t.mainButton to t.mainStep)
        assertNull(t.secondButton)
        assertFalse(t.switchesGrey)
        assertEquals("Last backup yesterday. " + t.line, top(view(), file = now - day).line, "a file saved by hand is still said")
    }

    @Test
    fun aFinishedBackupIsAWholeRing() {
        val t = top(view(folder))
        assertEquals(listOf("Backed up", "Last backup today · 12 items", "Back Up Now"), listOf(t.title, t.line, t.mainButton))
        assertTrue(t.whole && t.part == 1f && t.mainReady)
        assertEquals(CatMood.ON_GUARD, t.cat)
        assertEquals(CatMood.SAVED, top(view(folder), first = true).cat)
        assertEquals(CatMood.CAREFUL, top(view(folder).copy(changes = BackupChanges(unsealed = true)), first = true).cat, "happy only when it is whole")
    }

    @Test
    fun beforeTheFirstOne() {
        val t = top(view(fresh))
        assertEquals("No backup yet" to "The first one starts by itself. Back Up Now starts it sooner.", t.title to t.line)
        assertEquals("Tap Back Up Now to make the first one.", top(view(fresh, interval = BackupInterval.NEVER)).line)
        val file = top(view(fresh), file = now)
        assertEquals("Not everything is backed up yet" to "Last backup today. The folder has no copy yet.", file.title to file.line)
    }

    @Test
    fun aRunIsNeverAWholeRing() {
        for (p in listOf(0 to 0, 1 to 2, 1 to 1, 9 to 9, 9 to 5)) {
            val t = top(view(folder).copy(folderCopying = p))
            assertEquals("Backing up", t.title)
            assertTrue(t.running && !t.whole && t.part in 0f..0.96f, "$p")
        }
        val asked = top(view(folder).copy(folderRequested = "Starting…"), backingUp = true)
        assertEquals("Backing Up…", asked.mainButton)
        assertFalse(asked.mainReady)
    }

    @Test
    fun everyProblemSaysWhatHelps() {
        fun failed(p: Problem, interval: BackupInterval = BackupInterval.DAILY) = top(view(folder.copy(lastProblem = p, lastAttemptAt = now), interval = interval))
        val gone = failed(Problem.UNREACHABLE)
        assertEquals("The backup folder can't be reached", gone.title)
        assertEquals("Choose the Folder Again" to IphoneBackupStep.CHOOSE_FOLDER, gone.mainButton to gone.mainStep)
        for (p in Problem.entries - Problem.UNREACHABLE) {
            val t = failed(p)
            assertEquals("Try Again" to IphoneBackupStep.BACK_UP, t.mainButton to t.mainStep)
            assertTrue(t.problem && t.cat == CatMood.CAREFUL && t.part == 0f)
        }
        assertEquals("The last backup didn't finish", failed(Problem.FAILED).title)
        assertEquals("It will try again.", failed(Problem.FAILED).line)
        assertEquals("Nothing new is backed up until you tap Try Again.", failed(Problem.FAILED, BackupInterval.NEVER).line, "nothing runs by itself then")
    }

    @Test
    fun whatChangedSinceIsSaid() {
        for (v in listOf(
            view(folder).copy(changes = BackupChanges(at = done + 1)), view(folder).copy(changes = BackupChanges(unsealed = true)),
            view(folder).copy(sealed = 4), view(folder.copy(lastAttemptAt = now)),
        )) {
            val t = top(v)
            assertEquals("Not everything is backed up yet" to "Last backup today · 12 items", t.title to t.line)
            assertEquals("Back Up Now", t.mainButton)
        }
    }

    private fun everyView(): List<BackupPageView> {
        val folders = listOf(null, fresh, folder) + Problem.entries.map { folder.copy(lastProblem = it, lastAttemptAt = now) }
        return folders.flatMap { f ->
            listOf(true, false).flatMap { words ->
                listOf(BackupInterval.DAILY, BackupInterval.NEVER).flatMap { i ->
                    val v = view(f, words, i)
                    listOf(v, v.copy(known = false), v.copy(changes = BackupChanges(unsealed = true)), v.copy(sealed = 9)) +
                        if (f == null) emptyList() else listOf(v.copy(folderCopying = 7 to 7), v.copy(folderRequested = "Starting…"))
                }
            }
        }
    }

    /** The card is the ring: the same words, the same cat, whole at the same moment, and the shared card's rule agrees. */
    @Test
    fun theCardSaysWhatTheRingSaysInEveryState() {
        for (v in everyView()) for (first in listOf(true, false)) for (file in listOf(0L, now - day)) for (busy in listOf(true, false)) {
            val t = top(v, ready = v.known, backingUp = busy, first = first, file = file)
            val c = iphoneBackupCard(t)
            assertEquals(listOf(t.title, t.line, t.cat, t.whole), listOf(c.title, c.line, c.cat, c.whole))
            assertEquals(c.button == null, c.step == IphoneBackupStep.NOTHING)
            assertEquals(t.whole, t.part == 1f)
            assertTrue(t.whole || (t.part <= 0.96f && t.title != "Backed up" && t.cat == CatMood.CAREFUL))
            if (t.whole) assertTrue(v.wordsSaved && v.state.folder?.lastSuccessAt == done && v.state.folder.lastProblem == null && v.folderCopying == null)
            val shared = vaultStatus(VaultHeader(items = 1, lastBackup = "", autoBackup = v.state.folder?.let { "" }, wordsSaved = v.wordsSaved, backedUp = true), backupRing(v))
            assertEquals(shared.sealed, c.whole)
            assertEquals(shared.tone == Tone.WARN, c.warns)
            // The one exception (Owner 2026-12-29): a folder that can't be reached. The iPhone's card says what to do there; every other says "Open".
            val folderCannotBeReached = v.state.folder?.lastProblem == Problem.UNREACHABLE
            if (folderCannotBeReached && shared.button == OPEN_BACKUP) assertEquals("Choose the Folder Again", c.button)
            else if (shared.button != null) assertEquals(iphoneCase(shared.button), c.button)
        }
        assertEquals("Set Up Backups" to IphoneBackupStep.PAGE, iphoneBackupCard(top(view())).let { it.button to it.step })
        assertEquals("Save Recovery Words" to IphoneBackupStep.WORDS, iphoneBackupCard(top(view(words = false))).let { it.button to it.step })
        assertEquals("Choose the Folder Again", iphoneBackupCard(top(view(folder.copy(lastProblem = Problem.UNREACHABLE)))).button)
    }

    /**
     * T5: in an area that does not own the phone's backup the shared model gives its default state
     * (AutoBackupModelTest). Nothing else goes in but that area's own words and its own last file, so it reads as any
     * vault that never turned backup on, whatever the other one has.
     */
    @Test
    fun aDecoyReadsAsAVaultWithBackupOff() {
        val decoy = BackupPageView(known = true, state = AutoBackupState(), now = now, wordsSaved = true)
        for (sealed in listOf(0L, 9L)) for (changed in listOf(false, true)) {
            val t = top(decoy.copy(sealed = sealed, changes = BackupChanges(at = now, unsealed = changed)))
            val plain = top(view())
            assertEquals(listOf(plain.title, plain.line, plain.mainButton, plain.cat, plain.part), listOf(t.title, t.line, t.mainButton, t.cat, t.part))
        }
    }

    @Test
    fun noDriveNoICloudAndNoAndroidRowIsNamed() {
        val drive = DriveDestinationState("a@b.c", lastProblem = Problem.SIGNED_OUT)
        val odd = everyView().map { it.copy(state = it.state.copy(drive = drive), driveCopying = 1 to 2, driveRequested = "Waiting for Wi-Fi") }
        for ((v, o) in everyView().zip(odd)) for (file in listOf(0L, now)) {
            val t = top(o, ready = o.known, file = file)
            assertEquals(top(v, ready = v.known, file = file).title, t.title, "a place this app has not got never counts")
            val said = listOf(t.title, t.line, t.mainButton.orEmpty(), iphoneBackupCard(t).button.orEmpty()).joinToString(" ")
            for (word in listOf("Drive", "Google", "iCloud", "phone doesn", "Tap Back up to", "Back up now", "everything back")) assertFalse(word in said, "$word: $said")
        }
        assertEquals("", IphoneBackupTop.GONE.title, "nothing is said once the vault locked")
    }
}
