package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P10.7b: the automatic backup state, `noBackupFilesDir/backupset/state` (plan decision 8). */
class AutoBackupStateTest {

    private val noBackup = MemoryFileSystem()
    private val store = AutoBackupStateStore(noBackup)

    private val folder = FolderDestinationState(
        treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups",
        label = "Backups",
        headGenerationThere = 7,
        itemsThere = 412,
        lastSuccessAt = 1_763_300_000_000L,
        lastAttemptAt = 1_763_300_500_000L,
        lastProblem = Problem.UNREACHABLE,
    )

    @Test
    fun aStateRoundTrips() {
        for (problem in listOf(null) + Problem.entries) {
            for (interval in BackupInterval.entries) {
                val state = AutoBackupState(interval, folder.copy(lastProblem = problem))
                store.write(state)
                assertEquals(state, store.read())
                // A second store on the same files, as the worker makes.
                assertEquals(state, AutoBackupStateStore(noBackup).read())
            }
        }
        val noFolder = AutoBackupState(BackupInterval.WEEKLY, null)
        store.write(noFolder)
        assertEquals(noFolder, store.read())
        val zeros = AutoBackupState(BackupInterval.NEVER, FolderDestinationState("u", ""))
        store.write(zeros)
        assertEquals(zeros, store.read())
        assertFalse(noBackup.exists("backupset/state.tmp"), "the temp file is renamed away")
    }

    @Test
    fun aMissingOrCorruptFileReadsAsDefault() {
        val default = AutoBackupState()
        assertEquals(BackupInterval.DAILY, default.interval)
        assertEquals(null, default.folder)
        assertEquals(default, store.read(), "no file")

        noBackup.createDirectories(BackupSetStore.DIR)
        noBackup.writeDurably("backupset/state", ByteArray(0))
        assertEquals(default, store.read(), "empty file")

        noBackup.writeDurably("backupset/state", ByteArray(64) { 0xFF.toByte() })
        assertEquals(default, store.read(), "garbage")

        store.write(AutoBackupState(BackupInterval.MONTHLY, folder))
        val good = noBackup.readBytes("backupset/state")
        noBackup.writeDurably("backupset/state", good.copyOf(good.size - 5))
        assertEquals(default, store.read(), "cut short")

        // A leftover temp file from a crash is ignored.
        noBackup.delete("backupset/state")
        noBackup.writeDurably("backupset/state.tmp", good)
        assertEquals(default, store.read(), "only a temp file")
    }

    @Test
    fun aDamagedStateIsNotReadAsNoFolder() {
        assertEquals(AutoBackupStateStore.Intact.Missing, store.readIfIntact(), "no file")

        store.write(AutoBackupState(BackupInterval.WEEKLY, folder))
        assertEquals(AutoBackupStateStore.Intact.Present(AutoBackupState(BackupInterval.WEEKLY, folder)), store.readIfIntact())

        val good = noBackup.readBytes("backupset/state")
        noBackup.writeDurably("backupset/state", good.copyOf(good.size - 5))
        assertEquals(AutoBackupStateStore.Intact.Damaged, store.readIfIntact(), "cut short")
        noBackup.writeDurably("backupset/state", ByteArray(64) { 0xFF.toByte() })
        assertEquals(AutoBackupStateStore.Intact.Damaged, store.readIfIntact(), "garbage")

        store.delete()
        assertEquals(AutoBackupStateStore.Intact.Missing, store.readIfIntact())
    }

    @Test
    fun updateIsReadChangeWrite() {
        store.write(AutoBackupState(BackupInterval.WEEKLY, folder))
        val after = store.update { it.copy(interval = BackupInterval.MONTHLY) }
        assertEquals(AutoBackupState(BackupInterval.MONTHLY, folder), after)
        // The change kept the folder, and another store sees it.
        assertEquals(after, AutoBackupStateStore(noBackup).read())
        val second = AutoBackupStateStore(noBackup).update { it.copy(folder = it.folder?.copy(itemsThere = 413)) }
        assertEquals(413, second.folder?.itemsThere)
        assertEquals(BackupInterval.MONTHLY, store.read().interval)

        // From no file: the change gets the default.
        store.delete()
        assertEquals(AutoBackupState(), store.read())
        val fromDefault = store.update { it.copy(folder = folder) }
        assertEquals(AutoBackupState(BackupInterval.DAILY, folder), fromDefault)
        assertEquals(fromDefault, store.read())
    }

    @Test
    fun updatesFromManyThreadsAreNotLost() {
        store.write(AutoBackupState(BackupInterval.DAILY, folder.copy(itemsThere = 0)))
        val threads = (1..8).map {
            com.cairnlabs.core.testing.TestThread {
                val own = AutoBackupStateStore(noBackup)
                repeat(25) { own.update { s -> s.copy(folder = s.folder?.copy(itemsThere = s.folder.itemsThere + 1)) } }
            }
        }
        threads.forEach { assertTrue(it.join(60_000), "every thread ended") }
        assertEquals(200, store.read().folder?.itemsThere)
    }

    @Test
    fun forgetDeletesTheState() {
        store.write(AutoBackupState(BackupInterval.DAILY, folder))
        assertEquals(true, noBackup.exists("backupset/state"))
        BackupSets(BackupSetStore(noBackup), clock = { 0L }).forget()
        assertFalse(noBackup.exists("backupset/state"))
        assertEquals(AutoBackupState(), store.read())

        // delete() on its own, and when nothing is there.
        store.write(AutoBackupState(BackupInterval.DAILY, folder))
        store.delete()
        assertFalse(noBackup.exists("backupset/state"))
        store.delete()
    }

    @Test
    fun lastSuccessIsTheLatestDestination() {
        assertEquals(0L, AutoBackupState().lastSuccessAt)
        assertEquals(0L, AutoBackupState(folder = FolderDestinationState("u", "l")).lastSuccessAt)
        assertEquals(folder.lastSuccessAt, AutoBackupState(folder = folder).lastSuccessAt)
    }

    private val drive = DriveDestinationState(
        account = "nimbus@example.com",
        itemsThere = 31,
        lastSuccessAt = 1_763_400_000_000L,
        lastAttemptAt = 1_763_400_500_000L,
        lastProblem = Problem.SIGNED_OUT,
        pending = PendingUpload(name = "p-000123", sessionUri = "https://www.googleapis.com/upload/drive/v3/files?upload_id=abc", total = 9_437_184L),
        deleting = true,
        deletingSetHex = "00ff10ab",
        revokeAfterDelete = true,
        qualityAsked = true,
        qualityToApply = 3,
        bySyncOnly = true,
        originalsThere = true,
        synced = true,
        bundleDone = 7,
    )

    @Test
    fun aDriveStateRoundTrips() {
        val states = listOf(
            AutoBackupState(BackupInterval.WEEKLY, null, drive, driveOnMobileData = true),
            AutoBackupState(BackupInterval.DAILY, folder, drive.copy(pending = null)),
            AutoBackupState(BackupInterval.MONTHLY, folder, DriveDestinationState("a@b.c"), driveOnMobileData = false),
            AutoBackupState(BackupInterval.NEVER, null, DriveDestinationState("")),
            AutoBackupState(BackupInterval.DAILY, folder, null, driveOnMobileData = true),
        ) + Problem.entries.map { AutoBackupState(drive = drive.copy(lastProblem = it)) }
        for (state in states) {
            store.write(state)
            assertEquals(state, store.read())
            assertEquals(state, AutoBackupStateStore(noBackup).read(), "a second store on the same files")
        }
        // A pending upload with an empty name is no pending upload.
        store.write(AutoBackupState(drive = drive.copy(pending = PendingUpload("", "https://x", 5L))))
        assertEquals(null, store.read().drive?.pending)
    }

    @Test
    fun aP107FileStillReads() {
        // Written by the P10.7 encoder: interval 7 days, a folder with every field set; no field 3 or 4.
        val p107 = byteArrayOf(
            0x08, 0x07,
            0x12, 0x10,
            0x0A, 0x01, 0x75, // treeUri "u"
            0x12, 0x01, 0x4C, // label "L"
            0x18, 0x07, // headGenerationThere 7
            0x20, 0x05, // itemsThere 5
            0x28, 0x64, // lastSuccessAt 100
            0x30, 0x65, // lastAttemptAt 101
            0x38, 0x03, // lastProblem: UNREACHABLE
        )
        noBackup.createDirectories(BackupSetStore.DIR)
        noBackup.writeDurably("backupset/state", p107)
        val read = store.read()
        assertEquals(
            AutoBackupState(
                BackupInterval.WEEKLY,
                FolderDestinationState("u", "L", headGenerationThere = 7, itemsThere = 5, lastSuccessAt = 100, lastAttemptAt = 101, lastProblem = Problem.UNREACHABLE),
            ),
            read,
        )
        assertEquals(null, read.drive)
        assertFalse(read.driveOnMobileData)
        assertEquals(AutoBackupStateStore.Intact.Present(read), store.readIfIntact())
        // A folder-only state still encodes to exactly those bytes: nothing new is written for no Drive.
        store.write(read)
        assertContentEquals(p107, noBackup.readBytes("backupset/state"))
    }

    @Test
    fun lastSuccessIsTheLatestOfBoth() {
        assertEquals(0L, AutoBackupState(drive = DriveDestinationState("a@b.c")).lastSuccessAt)
        assertEquals(drive.lastSuccessAt, AutoBackupState(drive = drive).lastSuccessAt)
        assertEquals(drive.lastSuccessAt, AutoBackupState(folder = folder, drive = drive).lastSuccessAt, "Drive is later")
        assertEquals(folder.lastSuccessAt, AutoBackupState(folder = folder, drive = drive.copy(lastSuccessAt = 5)).lastSuccessAt, "the folder is later")
        assertEquals(folder.lastSuccessAt, AutoBackupState(folder = folder, drive = DriveDestinationState("a@b.c")).lastSuccessAt, "Drive never")
    }

    @Test
    fun theStateHasNoTokenField() {
        // Every string the state can hold is a marker; the token text is only where the test put it, in the account.
        val markers = listOf("ya29.TOKEN", "tree-uri", "folder-label", "p-name", "session-uri", "ab12", "old-account", "cd34")
        val state = AutoBackupState(
            interval = BackupInterval.WEEKLY,
            folder = FolderDestinationState(markers[1], markers[2], headGenerationThere = 1, itemsThere = 2, lastSuccessAt = 3, lastAttemptAt = 4),
            drive = DriveDestinationState(
                account = markers[0],
                itemsThere = 2,
                lastSuccessAt = 3,
                lastAttemptAt = 4,
                pending = PendingUpload(markers[3], markers[4], total = 6),
                deleting = true,
                deletingSetHex = markers[5],
                problemSince = 7,
            ),
            oldDriveSet = OldDriveSet(markers[6], markers[7], removing = true),
        )
        store.write(state)
        assertEquals(state, store.read())
        var text = latin1(noBackup.readBytes("backupset/state"))
        assertEquals(1, text.windowed(markers[0].length).count { it == markers[0] }, "the token text is there once, in the account")
        for (marker in markers) {
            assertEquals(1, text.windowed(marker.length).count { it == marker }, marker)
            text = text.replace(marker, "|")
        }
        // Take the markers out: what is left is tags, lengths and numbers, no other string.
        assertEquals(null, Regex("[ -~]{4,}").find(text)?.value, "an unknown string in the encoding")

        // And a state the token never touched never holds it.
        store.write(state.copy(drive = state.drive?.copy(account = "nimbus@example.com")))
        assertFalse(latin1(noBackup.readBytes("backupset/state")).contains("ya29"))
    }

    @Test
    fun anyOnIsEitherDestination() {
        assertFalse(AutoBackupState().anyOn)
        assertTrue(AutoBackupState(folder = folder).anyOn)
        assertTrue(AutoBackupState(drive = drive).anyOn)
        assertTrue(AutoBackupState(folder = folder, drive = drive).anyOn)
        assertTrue(AutoBackupState(drive = drive.copy(deleting = true)).anyOn, "while it deletes the copy there")
        assertFalse(AutoBackupState(interval = BackupInterval.NEVER, driveOnMobileData = true).anyOn)
    }

    private fun latin1(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xFF).toChar().toString() }

    @Test
    fun updateThatChangesNothingWritesNothing() {
        // No file: an update that keeps the state does not make one.
        assertEquals(AutoBackupState(), store.update { it })
        assertFalse(noBackup.exists("backupset/state"))

        store.write(AutoBackupState(BackupInterval.WEEKLY, folder))
        store.delete()
        store.update { it.copy(interval = it.interval) }
        assertFalse(noBackup.exists("backupset/state"), "a deleted state is not brought back")

        // A real change is still written.
        store.update { it.copy(interval = BackupInterval.MONTHLY) }
        assertEquals(BackupInterval.MONTHLY, store.read().interval)
    }

    @Test
    fun problemSinceAndOldSetRoundTrip() {
        val states = listOf(
            AutoBackupState(folder = folder.copy(problemSince = 1_763_000_000_000L)),
            AutoBackupState(drive = drive.copy(problemSince = 42L)),
            AutoBackupState(drive = drive, oldDriveSet = OldDriveSet("a@b.c", "0123456789abcdef0123456789abcdef")),
            AutoBackupState(oldDriveSet = OldDriveSet("a@b.c", "0123456789abcdef0123456789abcdef", removing = true)),
            AutoBackupState(oldDriveSet = OldDriveSet("", "")),
            AutoBackupState(BackupInterval.WEEKLY, folder.copy(problemSince = 7), drive.copy(problemSince = 8), true, OldDriveSet("x@y.z", "ab", true)),
        )
        for (state in states) {
            store.write(state)
            assertEquals(state, store.read())
            assertEquals(state, AutoBackupStateStore(noBackup).read(), "a second store on the same files")
        }
    }

    /** P35.16: field 6 round-trips, and at its default nothing of it is written, so an older file stays as it is. */
    @Test
    fun sharesSetIsFieldSixAndLeftOutByDefault() {
        store.write(AutoBackupState(drive = DriveDestinationState("a")))
        val plain = noBackup.readBytes("backupset/state")
        assertContentEquals(byteArrayOf(0x1A, 0x03, 0x0A, 0x01, 0x61), plain)
        assertFalse(store.read().sharesSet)
        store.update { it.copy(sharesSet = true) }
        assertContentEquals(plain + byteArrayOf(0x30, 0x01), noBackup.readBytes("backupset/state"))
        assertTrue(store.read().sharesSet)
        store.update { it.copy(interval = BackupInterval.WEEKLY, driveOnMobileData = true, drive = it.drive?.copy(lastSuccessAt = 5)) }
        assertTrue(AutoBackupStateStore(noBackup).read().sharesSet)
        store.delete()
        assertFalse(store.read().sharesSet)
    }

    /** Step 4: field 7 round-trips, at its default nothing of it is written, and what is no phone's id is left out. */
    @Test
    fun removedPhonesAreFieldSevenAndLeftOutByDefault() {
        store.write(AutoBackupState(drive = DriveDestinationState("a")))
        val plain = noBackup.readBytes("backupset/state")
        assertContentEquals(byteArrayOf(0x1A, 0x03, 0x0A, 0x01, 0x61), plain)
        assertEquals(RemovedPhones(), store.read().removed)
        val removed = RemovedPhones(mapOf("0123456789abcdef0123456789abcdef" to 7L, "f".repeat(32) to 0L), askedOn = "A")
        store.update { it.copy(removed = removed) }
        assertEquals(0x3A, noBackup.readBytes("backupset/state")[plain.size].toInt(), "field 7")
        assertEquals(removed, AutoBackupStateStore(noBackup).read().removed)
        assertTrue(store.read().asksAboutPhone, "the account as Google writes it")
        assertFalse(store.update { it.copy(drive = DriveDestinationState("b")) }.asksAboutPhone, "another account")
        assertFalse(store.update { it.copy(drive = null) }.asksAboutPhone, "Drive backup is off")
        assertEquals(removed, store.read().removed)
        store.update { it.copy(removed = RemovedPhones(mapOf("not a phone" to 1L))) }
        assertEquals(RemovedPhones(), store.read().removed)
        store.delete()
        assertEquals(RemovedPhones(), store.read().removed)
    }

    /** P35.16: what a decoy's set-up may have put in the state of a phone that joined: only the owner's own delete is kept as it is. */
    @Test
    fun theDriveOfAJoinedPhoneStaysOnWithoutAnAccountNobodyVouchesFor() {
        val live = "ab".repeat(16)
        assertFalse(store.keepJoinedDrive(live), "Drive is off")
        assertFalse(noBackup.exists("backupset/state"))
        val folder = FolderDestinationState("content://tree/x", "X")
        store.write(AutoBackupState(BackupInterval.WEEKLY, folder, DriveDestinationState("other@example.com", itemsThere = 3, lastSuccessAt = 9), driveOnMobileData = true))
        assertTrue(store.keepJoinedDrive(live))
        val s = store.read()
        assertEquals(AutoBackupState(BackupInterval.WEEKLY, null, DriveDestinationState("", lastProblem = Problem.SIGNED_OUT, problemSince = 1, qualityAsked = true), true, null, true), s)
        assertEquals(BackupTrouble(DestinationKind.DRIVE, Problem.SIGNED_OUT), autoBackupTrouble(s, 1_765_000_000_000L), "the card shows at once")

        // The vault's own delete of its set goes on; one of another set was not its own.
        val own = DriveDestinationState("a@example.com", deleting = true, deletingSetHex = live)
        store.write(AutoBackupState(folder = folder, drive = own))
        assertTrue(store.keepJoinedDrive(live))
        assertEquals(AutoBackupState(drive = own, sharesSet = true), store.read())
        store.write(AutoBackupState(drive = own.copy(deletingSetHex = "cd".repeat(16))))
        assertTrue(store.keepJoinedDrive(live))
        assertEquals("", store.read().drive?.account)
        assertFalse(store.read().drive!!.deleting)
    }

    @Test
    fun aP108FileStillReads() {
        // Written by the P10.8 encoder: weekly, a folder, a Drive with every field set, mobile data on; no field 5.
        val p108 = byteArrayOf(
            0x08, 0x07,
            0x12, 0x03, 0x0A, 0x01, 0x75, // folder: treeUri "u"
            0x1A, 0x18,
            0x0A, 0x01, 0x61, // account "a"
            0x10, 0x02, // itemsThere 2
            0x18, 0x03, // lastSuccessAt 3
            0x20, 0x04, // lastAttemptAt 4
            0x28, 0x01, // lastProblem: FULL
            0x32, 0x01, 0x70, // pendingName "p"
            0x3A, 0x01, 0x73, // pendingSessionUri "s"
            0x40, 0x09, // pendingTotal 9
            0x48, 0x01, // deleting
            0x52, 0x01, 0x68, // deletingSetHex "h"
            0x20, 0x01, // driveOnMobileData
        )
        noBackup.createDirectories(BackupSetStore.DIR)
        noBackup.writeDurably("backupset/state", p108)
        val read = store.read()
        assertEquals(
            AutoBackupState(
                BackupInterval.WEEKLY,
                FolderDestinationState("u", ""),
                DriveDestinationState("a", 2, 3, 4, Problem.FULL, PendingUpload("p", "s", 9), deleting = true, deletingSetHex = "h"),
                driveOnMobileData = true,
            ),
            read,
        )
        assertEquals(0L, read.folder?.problemSince)
        assertEquals(0L, read.drive?.problemSince)
        assertEquals(null, read.oldDriveSet)
        // With the new fields at their defaults, the encoder writes exactly those bytes again.
        store.write(read)
        assertContentEquals(p108, noBackup.readBytes("backupset/state"))
    }

    /** P35.17: a bundle names Drive's reduced copies only where no folder reads it. */
    @Test
    fun aFolderAlwaysGetsTheOriginals() {
        val folder = FolderDestinationState("content://tree/one", "One")
        for (starts in listOf(true, false)) for (shares in listOf(true, false)) {
            assertEquals(starts || shares, AutoBackupState(sharesSet = shares).bundleIsForDriveAlone(starts))
            assertEquals(false, AutoBackupState(folder = folder, sharesSet = shares).bundleIsForDriveAlone(starts))
        }
    }
}
