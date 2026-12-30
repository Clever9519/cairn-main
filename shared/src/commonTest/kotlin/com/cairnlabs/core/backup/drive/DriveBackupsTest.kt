package com.cairnlabs.core.backup.drive

import com.cairnlabs.core.backup.set.DestinationException
import com.cairnlabs.core.backup.set.Problem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P21.32: Backups on Google Drive: listed, labelled, deleted one by one, and never this vault's own. */
class DriveBackupsTest {

    private class Tokens : DriveTokens {
        override fun get() = TOKEN
        override fun refresh(old: String) = TOKEN
    }

    private val fake = FakeDrive().also { it.validToken = TOKEN }
    private var gateOpen = true
    private val client = DriveClient(DriveHttp(fake) { gateOpen }, Tokens(), { }, { 0.5 })
    private val access = ClientDriveBackups(client)

    private val mine = "a".repeat(32)
    private val oldOne = "b".repeat(32)
    private val other = "c".repeat(32)
    private val other2 = "d".repeat(32)

    /** A set folder with a head modified at [time] and one piece of [size] bytes. */
    private fun seedSet(hex: String, time: String?, size: Int = 10): String {
        val folder = fake.seedFolder(hex)
        if (time != null) fake.setModified(fake.seed(folder, "head", ByteArray(4)), time)
        fake.seed(folder, "0".repeat(32) + ".blob", ByteArray(size))
        return folder
    }

    // ---- The Drive side ---------------------------------------------------------------------

    @Test
    fun everySetFolderIsListedNewestFirstAndOneWithoutAHeadToo() {
        seedSet(other, "2026-11-20T10:00:00.000Z")
        seedSet(mine, "2026-11-30T10:00:00.000Z")
        seedSet(other2, null) // a first upload cut off
        fake.seedFolder("not-a-set")
        val list = access.list()
        assertEquals(listOf(mine, other, other2), list.map { it.hex })
        assertEquals(0L, list.last().lastUploadAt)
        assertEquals(14L, list.first().bytes, "the head and the piece")
    }

    @Test
    fun deletingRemovesEveryFolderOfThatNameAndNothingElse() {
        seedSet(other, "2026-11-20T10:00:00.000Z")
        seedSet(other, "2026-11-21T10:00:00.000Z") // Drive allows two of one name
        seedSet(mine, "2026-11-30T10:00:00.000Z")
        assertEquals(2, access.list().size, "two folders of one name are one backup")
        access.delete(other)
        assertEquals(listOf(mine), access.list().map { it.hex })
    }

    @Test
    fun nothingGoesOutWhileTheGateIsShut() {
        seedSet(other, "2026-11-20T10:00:00.000Z")
        gateOpen = false
        fake.sent.clear()
        val e = runCatching { access.list() }.exceptionOrNull()
        assertTrue(e is DestinationException)
        assertTrue(fake.sent.isEmpty(), "rule 3: no request with Drive backup off")
    }

    // ---- The page's model ------------------------------------------------------------------

    private class FakeAccess(var sets: MutableList<DriveSetSummary>) : DriveBackupsAccess {
        val deleted = mutableListOf<String>()
        var failWith: Problem? = null
        override fun list(): List<DriveSetSummary> {
            failWith?.let { throw DestinationException(it) }
            return sets.toList()
        }
        override fun delete(hex: String) {
            failWith?.let { throw DestinationException(it) }
            deleted += hex
            sets.removeAll { it.hex == hex }
        }
    }

    private fun summary(hex: String, at: Long) = DriveSetSummary(hex, "id-$hex", at, 100)

    private var own = OwnDriveSets(current = mine, beingDeleted = null)
    private var old: String? = oldOne
    private val forgotten = mutableListOf<String>()
    private val jobs = ArrayDeque<() -> Unit>()
    private fun runAll() { while (jobs.isNotEmpty()) jobs.removeFirst()() }

    private fun model(access: DriveBackupsAccess) = DriveBackupsModel(
        access, { own }, { old }, worker = { jobs.addLast(it) }, main = { it() }, onDeleted = { forgotten += it },
    )

    private fun fakeWithAll() = FakeAccess(mutableListOf(summary(mine, 40), summary(oldOne, 30), summary(other, 20), summary(other2, 10)))

    @Test
    fun eachBackupIsLabelledAndOnlyOthersCanBeDeleted() {
        own = OwnDriveSets(current = mine, beingDeleted = other2)
        val m = model(fakeWithAll())
        assertFalse(m.loaded)
        m.load()
        assertTrue(m.busy)
        runAll()
        assertEquals(
            listOf(DriveBackupKind.THIS_VAULT, DriveBackupKind.BEFORE_RESTORE, DriveBackupKind.OTHER, DriveBackupKind.BEING_DELETED),
            m.rows.map { it.kind },
        )
        assertEquals(listOf(false, true, true, false), m.rows.map { it.canDelete })
    }

    @Test
    fun thisVaultsBackupIsNeverDeleted() {
        val access = fakeWithAll()
        val m = model(access)
        m.load(); runAll()
        m.delete(mine) // not offered on the page; refused here too
        runAll()
        assertTrue(access.deleted.isEmpty())
        // Even when the list was read before this vault started its set: the check is made again before deleting.
        own = OwnDriveSets(current = other, beingDeleted = null)
        m.delete(other)
        runAll()
        assertTrue(access.deleted.isEmpty(), "read again right before the delete")
    }

    @Test
    fun withNoSetKnownHereNothingIsDeleted() {
        val access = fakeWithAll()
        val m = model(access)
        m.load(); runAll()
        own = OwnDriveSets(current = null, beingDeleted = null)
        m.delete(other)
        runAll()
        assertTrue(access.deleted.isEmpty())
        assertEquals(DriveBackupsProblem.FAILED, m.problem)
    }

    @Test
    fun deletingOneListsAgainAndForgetsTheOldBackup() {
        val access = fakeWithAll()
        val m = model(access)
        m.load(); runAll()
        m.delete(oldOne)
        runAll()
        assertEquals(listOf(oldOne), access.deleted)
        assertEquals(listOf(oldOne), forgotten)
        assertEquals(listOf(mine, other, other2), m.rows.map { it.summary.hex })
        assertFalse(m.busy)
    }

    @Test
    fun deleteAllOthersKeepsThisVaultsAndTheOneBeingDeleted() {
        own = OwnDriveSets(current = mine, beingDeleted = other2)
        val access = fakeWithAll()
        val m = model(access)
        m.load(); runAll()
        m.deleteAllOthers()
        runAll()
        assertEquals(setOf(oldOne, other), access.deleted.toSet())
        assertEquals(listOf(mine, other2), m.rows.map { it.summary.hex })
    }

    @Test
    fun aSecondTapWhileBusyIsIgnored() {
        val access = fakeWithAll()
        val m = model(access)
        m.load(); runAll()
        m.delete(other)
        m.delete(other2)
        assertEquals(1, jobs.size)
        runAll()
        assertEquals(listOf(other), access.deleted)
    }

    @Test
    fun driveUnreachableIsSaidAndKeepsTheList() {
        val access = fakeWithAll()
        val m = model(access)
        m.load(); runAll()
        access.failWith = Problem.UNREACHABLE
        m.delete(other)
        runAll()
        assertEquals(DriveBackupsProblem.UNREACHABLE, m.problem)
        assertTrue(access.deleted.isEmpty())
        assertEquals(4, m.rows.size, "the last list stays")
        access.failWith = Problem.SIGNED_OUT
        m.load(); runAll()
        assertEquals(DriveBackupsProblem.SIGNED_OUT, m.problem)
        access.failWith = null
        m.load(); runAll()
        assertNull(m.problem)
    }

    @Test
    fun aLateAnswerAfterThePageLeftIsDropped() {
        val m = model(fakeWithAll())
        m.load()
        m.dispose()
        runAll()
        assertFalse(m.loaded)
        assertTrue(m.rows.isEmpty())
    }

    private companion object {
        const val TOKEN = "tok-p2132"
    }
}
