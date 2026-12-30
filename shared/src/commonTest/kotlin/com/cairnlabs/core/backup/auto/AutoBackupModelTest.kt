package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.Problem
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.DriveCount
import com.cairnlabs.core.engine.v2.PhotosForDrive
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.activeSync
import com.cairnlabs.core.engine.v2.attachToSet
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SyncMark
import com.cairnlabs.core.format.v2.SyncState
import com.cairnlabs.core.io.FailingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.quality.PhotoQuality
import com.cairnlabs.core.ui.BackupChanges
import com.cairnlabs.core.ui.RingKind
import com.cairnlabs.core.ui.backupChanges
import com.cairnlabs.core.ui.backupPageView
import com.cairnlabs.core.ui.backupParts
import com.cairnlabs.core.ui.backupRing
import com.cairnlabs.core.ui.beforeFirstBackup
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P10.7c: the automatic backup page's state machine (plan decisions 1, 5 and 8). */
class AutoBackupModelTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val now = 1_763_300_000_000L
    private val noBackup = MemoryFileSystem()
    private val bundles = BackupSetStore(noBackup)
    private val sets = BackupSets(bundles, clock = { now })
    private val store = AutoBackupStateStore(noBackup)

    /** Records every call; the picker answers with whatever is queued, [probeResult] answers the probe. */
    private class FakePlatform : AutoBackupPlatform {
        val picks = ArrayDeque<PickedFolder?>()
        var pickCalls = 0
        var probeResult = true
        val probed = mutableListOf<String>()
        val released = mutableListOf<String>()
        val scheduled = mutableListOf<BackupInterval>()
        val schedules = mutableListOf<AutoBackupState>()
        val authorizeCalls = mutableListOf<String?>()
        val authorizeAnswers = ArrayDeque<String?>()
        var authorizeThrows = false
        val revoked = mutableListOf<String>()
        var runNowCalls = 0
        val cancelled = mutableListOf<DestinationKind>()
        val ranNow = mutableListOf<DestinationKind>()
        var cancelAllCalls = 0
        val calls = mutableListOf<String>()
        var clock = 1_763_300_000_000L
        var pickThrows = false
        var pickNeverAnswers = false
        var scheduleThrows = false
        var runNowThrows = false
        var probeThrows = false
        var releaseThrows = false

        override fun pickFolder(onResult: (PickedFolder?) -> Unit) {
            pickCalls++
            calls += "pick"
            if (pickThrows) throw IllegalStateException("ActivityNotFound /secret/path")
            if (pickNeverAnswers) return
            onResult(picks.removeFirstOrNull())
        }

        override fun probe(folder: PickedFolder): Boolean {
            probed += folder.treeUri
            if (probeThrows) throw IllegalStateException("probe /secret/path")
            calls += "probe"
            return probeResult
        }

        override fun release(treeUri: String) {
            released += treeUri
            calls += "release"
            if (releaseThrows) throw IllegalStateException("release /secret/path")
        }

        override fun schedule(state: AutoBackupState) {
            scheduled += state.interval
            schedules += state
            calls += "schedule:${state.interval}"
            if (scheduleThrows) throw IllegalStateException("not allowed /secret/path")
        }

        var authorizeFails = false

        /** Google's screen stays up: the test answers it with [pendingAnswer] or [pendingFailure]. */
        var authorizePending = false
        var pendingAnswer: ((String?) -> Unit)? = null
        var pendingFailure: (() -> Unit)? = null

        override fun authorizeDrive(account: String?, onFailed: () -> Unit, onResult: (String?) -> Unit) {
            authorizeCalls += account
            calls += "authorize"
            if (authorizeThrows) throw IllegalStateException("no screen /secret/path")
            if (authorizePending) {
                pendingAnswer = onResult
                pendingFailure = onFailed
                return
            }
            if (authorizeFails) {
                onFailed()
                return
            }
            onResult(authorizeAnswers.removeFirstOrNull())
        }

        /** P35.13: whether a sync saw this phone alone in the set. */
        var alone = true

        override fun onlyPhoneInSet(account: String): Boolean = alone

        /** Step 2: what Drive answers when it is asked because the last look is old; null: nobody asks. */
        var driveSays: Boolean? = null
        override fun askOnlyPhoneInSet(vault: UnlockedVaultV2, account: String, known: Boolean, then: (Boolean) -> Unit) = then(driveSays ?: known)

        var backups: com.cairnlabs.core.backup.drive.DriveBackupsAccess? = null

        override fun driveBackups(account: String) = backups

        override fun revokeDrive(account: String) {
            revoked += account
            calls += "revoke"
        }

        override fun runNow(kind: DestinationKind) {
            ranNow += kind
            runNowCalls++
            calls += "runNow"
            if (runNowThrows) throw IllegalStateException("foreground start /secret/path")
        }

        override fun cancel(kind: DestinationKind) {
            cancelled += kind
            calls += "cancel:$kind"
        }

        override fun cancelAll() {
            cancelAllCalls++
            calls += "cancelAll"
        }

        /** Not in [calls], so the call orders above stay as they were. */
        var askCalls = 0

        override fun askNotifications() {
            askCalls++
        }

        var notificationsNeededNow = false
        var limited = false
        var batterySettings = 0

        override fun batteryLimited(): Boolean = limited

        override fun openBatterySettings() {
            batterySettings++
        }

        override fun notificationsNeeded(): Boolean = notificationsNeededNow

        override fun now(): Long = clock

        /** P29.3: where each "Back up now" job stands, and the phone's network and battery. */
        val jobs = mutableMapOf<DestinationKind, NowJob>()
        var phone = PhoneConditions(connected = true, unmetered = true, batteryLow = false)

        override fun nowJob(kind: DestinationKind): NowJob = jobs[kind] ?: NowJob.NONE

        override fun conditions(): PhoneConditions = phone

        /** P35.10: the Drive sync, held open until the test calls [endSync]; null runs [AutoBackupPlatform]'s own. */
        var holdSync = false
        var endSync: (() -> Unit)? = null

        /** P35.16: the wait before a set-up ends off, held until the test calls [endLater]. */
        var holdLater = false
        var laterMs = 0L
        var endLater: (() -> Unit)? = null

        override fun later(delayMs: Long, then: () -> Unit) {
            laterMs = delayMs
            if (holdLater) endLater = then else then()
        }

        /** §26.14: what [DeviceSync.beforeDelete] says. Not in [calls]. */
        var deleteAnswer: DriveDeleteAnswer = DriveDeleteAnswer.Marked
        var onDeleteAsked: () -> Unit = {}

        override fun beforeDriveDelete(vault: UnlockedVaultV2, mark: () -> Unit, then: (DriveDeleteAnswer) -> Unit) {
            onDeleteAsked()
            if (deleteAnswer == DriveDeleteAnswer.Marked) mark()
            then(deleteAnswer)
        }

        override fun syncThen(vault: UnlockedVaultV2, then: () -> Unit) {
            if (holdSync) endSync = then else then()
        }
    }

    private val platform = FakePlatform()
    private val folderA = PickedFolder("content://tree/primary%3AA", "A")
    private val folderB = PickedFolder("content://tree/primary%3AB", "B")

    private fun addPhoto(vault: UnlockedVaultV2, seed: Int) = vault.addItem(photo(), source(content(20_000 + seed * 1_000, seed)), content(300, seed))

    private fun model(vault: UnlockedVaultV2): AutoBackupModel {
        sets.afterUnlock(vault) // as the app does after every unlock
        return AutoBackupModel(vault, sets, store, platform, worker = { it() }, main = { it() })
    }

    private fun withOwner(block: (UnlockedVaultV2) -> Unit): Unit =
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            addPhoto(v, 1)
            block(v)
        }

    @Test
    fun turningOnStartsASetSchedulesAndRunsNow() = withOwner { v ->
        val m = model(v)
        assertTrue(m.visible)
        assertNull(m.state.folder)
        platform.picks += folderA

        m.turnFolderOn()

        assertEquals(listOf(folderA.treeUri), platform.probed)
        assertTrue(sets.owns(v), "a set was started")
        assertNotNull(bundles.read())
        assertEquals(FolderDestinationState(folderA.treeUri, "A", headGenerationThere = 0), m.state.folder)
        assertEquals(m.state, store.read(), "the state is on disk for the worker")
        // P29.2: the first destination starts at After changes.
        assertEquals(listOf(BackupInterval.AFTER_CHANGES), platform.scheduled)
        assertEquals(1, platform.runNowCalls)
        assertEquals(listOf(DestinationKind.FOLDER), platform.ranNow, "turning the folder on runs the folder job, never Drive's")
        assertEquals(listOf("pick", "probe", "schedule:AFTER_CHANGES", "runNow"), platform.calls)
        assertTrue(platform.released.isEmpty())
        assertFalse(m.busy)
        assertNull(m.message)
    }

    @Test
    fun turningOnWhenTheSetIsAlreadyOwnedSealsInsteadOfStarting() = withOwner { v ->
        val m = model(v)
        sets.startSet(v)
        val before = bundles.read()!!.headGeneration
        addPhoto(v, 2)
        platform.picks += folderA

        m.turnFolderOn()

        assertEquals(before + 1, bundles.read()!!.headGeneration, "the new item is in the head")
        assertEquals(folderA.treeUri, m.state.folder?.treeUri)
        assertEquals(1, platform.runNowCalls)
    }

    @Test
    fun aFailureAfterTheStateIsSavedKeepsTheFolderAndItsPermission() = withOwner { v ->
        val m = model(v)
        platform.runNowThrows = true
        platform.picks += folderA

        m.turnFolderOn()

        assertEquals(folderA.treeUri, m.state.folder?.treeUri, "the page shows the folder that is on disk")
        assertEquals(folderA.treeUri, store.read().folder?.treeUri)
        assertTrue(platform.released.isEmpty(), "the permission of the saved folder is kept")
        assertEquals("The backup could not be set up. Try again.", m.message)
        assertFalse(m.busy)
    }

    @Test
    fun aScheduleFailureAfterTheStateIsSavedKeepsTheFolderToo() = withOwner { v ->
        val m = model(v)
        platform.scheduleThrows = true
        platform.picks += folderA

        m.turnFolderOn()

        assertEquals(folderA.treeUri, m.state.folder?.treeUri)
        assertTrue(platform.released.isEmpty())
        assertEquals("The backup could not be set up. Try again.", m.message)
        assertFalse(m.busy)
    }

    @Test
    fun aFailureWhenChoosingTheSameFolderAgainDoesNotReleaseIt() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        platform.released.clear()
        platform.runNowThrows = true
        platform.picks += folderA

        m.chooseFolderAgain()

        assertEquals(folderA.treeUri, m.state.folder?.treeUri)
        assertTrue(platform.released.isEmpty())
        assertFalse(m.busy)
    }

    @Test
    fun aFailureBeforeTheStateIsSavedReleasesTheNewFolderAndKeepsTheOldOne() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        platform.released.clear()
        platform.probeResult = true
        platform.probeThrows = true
        platform.picks += folderB

        m.chooseFolderAgain()

        assertEquals(listOf(folderB.treeUri), platform.released)
        assertEquals(folderA.treeUri, m.state.folder?.treeUri, "the working folder stays")
        assertEquals("The backup could not be set up. Try again.", m.message)
        assertFalse(m.busy)
    }

    @Test
    fun aPickerThatThrowsDoesNotLeaveTheButtonsDisabled() = withOwner { v ->
        val m = model(v)
        platform.pickThrows = true

        m.turnFolderOn()

        assertFalse(m.busy)
        assertEquals("The backup could not be set up. Try again.", m.message)
        assertFalse(m.message!!.contains("secret"), "no exception text")
        assertNull(m.state.folder)
    }

    @Test
    fun aPickerThatNeverAnswersIsClearedByTheNextRefresh() = withOwner { v ->
        val m = model(v)
        platform.pickNeverAnswers = true

        m.turnFolderOn()
        assertTrue(m.busy, "waiting for the picker")

        m.refresh()

        assertFalse(m.busy)
    }

    @Test
    fun cancellingThePickerChangesNothing() = withOwner { v ->
        val m = model(v)
        platform.picks += null as PickedFolder?

        m.turnFolderOn()

        assertEquals(1, platform.pickCalls)
        assertTrue(platform.probed.isEmpty())
        assertNull(m.state.folder)
        assertNull(bundles.read())
        assertEquals(0, platform.runNowCalls)
        assertFalse(m.busy)
        assertNull(m.message, "cancelling is not an error")
    }

    @Test
    fun aFolderThatFailsTheProbeIsRefusedAndReleased() = withOwner { v ->
        val m = model(v)
        platform.probeResult = false
        platform.picks += folderA

        m.turnFolderOn()

        assertEquals("This folder can't be used for backups. Choose a folder on the phone or an SD card.", m.message)
        assertEquals(listOf(folderA.treeUri), platform.released)
        assertNull(m.state.folder)
        assertNull(store.read().folder)
        assertNull(bundles.read(), "no set was started")
        assertTrue(platform.scheduled.isEmpty())
        assertEquals(0, platform.runNowCalls)
        assertFalse(m.busy)
    }

    @Test
    fun aRefusedFolderLeavesTheWorkingOneAlone() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        platform.probeResult = false
        platform.picks += folderB

        m.chooseFolderAgain()

        assertEquals(folderA.treeUri, m.state.folder?.treeUri)
        assertEquals(listOf(folderB.treeUri), platform.released, "only the refused folder is released")
        assertEquals(1, platform.runNowCalls)
        assertNotNull(m.message)
    }

    @Test
    fun turningOffForgetsCancelsAndReleases() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()

        m.turnFolderOff()

        assertNull(bundles.read(), "the sealed bundle is forgotten")
        assertFalse(noBackup.exists("backupset/state"), "the state file is deleted")
        assertEquals(listOf(DestinationKind.FOLDER), platform.cancelled)
        assertEquals(listOf(folderA.treeUri), platform.released)
        assertNull(m.state.folder)
        assertFalse(sets.owns(v))
        assertTrue(m.visible)
        assertFalse(m.busy)
    }

    @Test
    fun neverCancelsThePeriodicRunButBackUpNowStillRuns() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()

        m.setInterval(BackupInterval.NEVER)

        assertEquals(BackupInterval.NEVER, m.state.interval)
        assertEquals(BackupInterval.NEVER, store.read().interval)
        assertEquals(BackupInterval.NEVER, platform.scheduled.last(), "the platform is told NEVER, which cancels the periodic work")
        assertTrue(platform.cancelled.isEmpty(), "cancel is only for turning the folder off")
        assertEquals(folderA.treeUri, store.read().folder?.treeUri, "the folder stays set up")

        val runs = platform.runNowCalls
        addPhoto(v, 2)
        val generation = bundles.read()!!.headGeneration
        m.backUpNow()

        assertEquals(runs + 1, platform.runNowCalls)
        assertEquals(generation + 1, bundles.read()!!.headGeneration, "backing up now seals first")
    }

    @Test
    fun anIntervalIsSavedThenScheduled() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()

        m.setInterval(BackupInterval.WEEKLY)

        assertEquals(BackupInterval.WEEKLY, m.state.interval)
        assertEquals(BackupInterval.WEEKLY, store.read().interval)
        assertEquals(BackupInterval.WEEKLY, platform.scheduled.last())
        assertEquals(1, platform.runNowCalls, "changing the interval does not run a backup")
    }

    @Test
    fun theNotificationPermissionIsNeverAskedByARunAndOnlyAfterAllow() = withOwner { v ->
        val m = model(v)
        // P27.7 (S17): no run, turn-on or Back up now asks by itself any more.
        platform.picks += folderA
        platform.probeResult = true
        m.turnFolderOn()
        m.setInterval(BackupInterval.WEEKLY)
        m.backUpNow()
        assertEquals(0, platform.askCalls, "starting runs asks nothing")
        // The page's own notice: only with a destination on and the phone still needing the answer.
        platform.notificationsNeededNow = false
        assertFalse(m.showsNotificationAsk(), "granted or not needed: no notice")
        platform.notificationsNeededNow = true
        assertTrue(m.showsNotificationAsk())
        m.allowNotifications()
        assertEquals(1, platform.askCalls, "Allow runs the system ask, once")
    }

    @Test
    fun theNotificationNoticeNeedsADestinationOn() = withOwner { v ->
        val m = model(v)
        platform.notificationsNeededNow = true
        assertFalse(m.showsNotificationAsk(), "nothing is backed up yet")
    }

    @Test
    fun backUpNowWithNothingNewStillRuns() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        val generation = bundles.read()!!.headGeneration

        m.backUpNow() // sealNow gives null: nothing changed; the run still goes ahead

        assertEquals(generation, bundles.read()!!.headGeneration)
        assertEquals(2, platform.runNowCalls)
    }

    /** P35.10: the folder goes at once, however long the Drive sync takes, and the Drive row says it is running. */
    @Test
    fun backUpNowDoesNotHoldTheFolderBehindTheDriveSync() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        store.update { it.copy(drive = DriveDestinationState("a@b.c", qualityAsked = true)) }
        m.refresh()
        platform.ranNow.clear()
        platform.holdSync = true

        m.backUpNow()
        assertEquals(listOf(DestinationKind.FOLDER), platform.ranNow.toList())
        platform.clock += 60_000
        m.refresh()
        assertTrue(m.state.drive != null)

        platform.endSync!!()
        assertEquals(listOf(DestinationKind.FOLDER, DestinationKind.DRIVE), platform.ranNow.toList())
    }

    @Test
    fun choosingTheFolderAgainResetsWhatIsThere() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        store.update {
            it.copy(
                interval = BackupInterval.WEEKLY,
                folder = it.folder!!.copy(
                    headGenerationThere = 5, itemsThere = 99, lastSuccessAt = now, lastAttemptAt = now, lastProblem = Problem.FULL,
                ),
            )
        }
        m.refresh()
        assertEquals(5, m.state.folder?.headGenerationThere)
        platform.picks += folderB

        m.chooseFolderAgain()

        assertEquals(FolderDestinationState(folderB.treeUri, "B"), m.state.folder, "every counter starts again")
        assertEquals(m.state, store.read())
        assertEquals(BackupInterval.WEEKLY, m.state.interval, "the interval is kept")
        assertEquals(listOf(folderA.treeUri), platform.released, "the old URI is released")
        assertEquals(2, platform.runNowCalls)
        assertEquals(BackupInterval.WEEKLY, platform.scheduled.last())
    }

    @Test
    fun choosingTheSameFolderAgainDoesNotReleaseItsPermission() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        platform.picks += folderA

        m.chooseFolderAgain()

        assertTrue(platform.released.isEmpty(), "releasing would drop the permission just taken")
        assertEquals(folderA.treeUri, m.state.folder?.treeUri)
    }

    /** A main vault, whose set-up is [owner], and its decoy with an item of its own; then [decoy] on the decoy opened with its PIN. */
    private fun withDecoyOn(owner: (UnlockedVaultV2) -> Unit, decoy: (UnlockedVaultV2) -> Unit): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            addPhoto(v, 1)
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(TestVaultsV2.otherPin, p, hardware) }
            owner(v)
        }
        platform.calls.clear()
        platform.released.clear()
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { d ->
            addPhoto(d, 2)
            decoy(d)
        }
        return fs
    }

    /** P35.16: the page is there and off, every action ends off as a failed attempt does, and nothing of the owner's is read out or changed. */
    private fun endsOffAndTouchesNothing(decoy: UnlockedVaultV2) {
        val files = noBackup.allFiles().associateWith { noBackup.readBytes(it).toList() }
        val m = model(decoy)
        fun off(said: String? = null) {
            assertTrue(m.visible, "the row and the page are there, as in any vault")
            assertEquals(AutoBackupState(), m.state, "as if nothing was ever set up")
            assertNull(m.oldBackupDetail)
            assertFalse(m.canRemoveOldBackup || m.driveNeedsSignIn || m.backingUp || m.showingDriveNotice || m.waitingForGoogle || m.busy)
            assertNull(m.copying(DestinationKind.FOLDER) ?: m.copying(DestinationKind.DRIVE))
            assertNull(m.driveBackups())
            assertEquals(said, m.message)
        }
        off()
        assertEquals("Off. Copies new items to Google Drive or a folder, soon after changes or on a schedule.", autoBackupRowDetail(m.state, now, m::copying))

        // Google Drive: the notice, a moment's wait, off again. A refresh meanwhile does not end the wait.
        platform.holdLater = true
        platform.authorizeAnswers += "decoy@example.com"
        m.turnDriveOn()
        assertTrue(m.showingDriveNotice, "the notice comes first, as always")
        m.dismissDriveNotice()
        off()
        m.turnDriveOn()
        m.confirmDriveNotice()
        assertEquals(QualityQuestion.TURN_ON, m.askingQuality, "the same question as in any vault")
        m.leaveQuality()
        off()
        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.SAVER)
        assertNull(decoy.activeSync)
        m.refresh()
        assertEquals(DriveCount(0, 0) to DriveStanding(), m.driveCount to m.driveStanding, "no count of the owner's")
        assertTrue(m.busy && m.waitingForGoogle)
        assertEquals(1_500L, platform.laterMs)
        m.refresh()
        m.turnDriveOn()
        m.turnFolderOn()
        assertTrue(m.busy && m.waitingForGoogle && !m.showingDriveNotice)
        assertNotNull(platform.endLater)()
        off("Couldn't connect to your Google account. Try again.")
        m.refresh()
        off("Couldn't connect to your Google account. Try again.")
        m.clearMessage()
        assertTrue(platform.calls.isEmpty(), "Google is never asked")

        // A folder: the picker opens, and what it gave is given back unread.
        platform.picks += null as PickedFolder?
        m.turnFolderOn()
        off()
        platform.picks += folderB
        m.turnFolderOn()
        off("This folder can't be used for backups. Choose a folder on the phone or an SD card.")
        assertEquals(listOf("pick", "pick", "release"), platform.calls)
        assertEquals(listOf(folderB.treeUri), platform.released)
        m.clearMessage()

        m.signInAgain()
        m.removeOldBackup()
        m.setDriveOnMobileData(true)
        m.setInterval(BackupInterval.MONTHLY)
        m.changeQuality(PhotoQuality.HIGH)
        m.backUpNow()
        assertNull(m.askingQuality)
        m.turnFolderOff()
        m.turnDriveOff(deleteFromDrive = true)
        m.turnDriveOff(deleteFromDrive = false)
        m.refresh()
        off()
        assertEquals(3, platform.calls.size, "no job, no sign-in, nothing else")
        assertFalse(sets.owns(decoy))
        assertEquals(files, noBackup.allFiles().associateWith { noBackup.readBytes(it).toList() }, "the owner's bundle and state are untouched")
        platform.calls.clear()
        platform.released.clear()
    }

    @Test
    fun aDecoysBackupEndsOffWhileTheOwnersIsOn() {
        val fs = withDecoyOn(
            owner = { v ->
                val m = model(v)
                platform.picks += folderA
                m.turnFolderOn()
                driveOn(m)
                m.setDriveOnMobileData(true)
                store.update { it.copy(oldDriveSet = OldDriveSet(account, "ab".repeat(16))) }
            },
            decoy = { d ->
                endsOffAndTouchesNothing(d)
                // The owner's own folder: its permission is the one the owner's backup needs.
                val m = model(d)
                platform.picks += folderA
                m.turnFolderOn()
                assertEquals(listOf("pick"), platform.calls)
                assertTrue(platform.released.isEmpty())
                assertEquals("This folder can't be used for backups. Choose a folder on the phone or an SD card.", m.message)
                // A state that cannot be read may still name that folder.
                noBackup.writeDurably("${BackupSetStore.DIR}/state", byteArrayOf(0x12, 0x7F))
                platform.picks += folderB
                m.turnFolderOn()
                assertTrue(platform.released.isEmpty())
            },
        )
        TestVaultsV2.open(fs).use { v -> sets.afterUnlock(v); assertTrue(sets.owns(v), "the owner is unaffected") }
    }

    /** P36.8: what the one Backup page is drawn from, in this area: the ring and every part, at each step of a try to turn Drive on. */
    private fun backupPagesOf(vault: UnlockedVaultV2, connect: (AutoBackupModel) -> Unit): List<Any?> {
        val m = model(vault)
        fun shown(): List<Any?> {
            val view = backupPageView(
                m, now, wordsSaved = vault.wordsSaved, changes = backupChanges(vault, now), sync = null,
                wordsRow = true, qualityRow = vault.activeSync != null, driveListRow = true, reminderRow = true,
            )
            return listOf(backupRing(view), backupParts(view), view.message, beforeFirstBackup(view))
        }
        val pages = mutableListOf<List<Any?>>(shown())
        m.turnDriveOn()
        pages.add(shown())
        connect(m)
        pages.add(shown())
        m.refresh()
        pages.add(shown())
        return pages
    }

    /** P36.8: a rename adds no item, so only the sealed head tells that the folder lacks it. */
    @Test
    fun theRingIsNotWholeAfterAChangeThatOnlyWentIntoTheSealedHead() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        val album = v.createAlbum("One", now)
        sets.sealNow(v)
        fun ringNow() = backupRing(backupPageView(m, now, wordsSaved = true, changes = BackupChanges())).kind
        store.update { s -> s.copy(folder = s.folder?.copy(headGenerationThere = sets.sealedGeneration(v), lastSuccessAt = now, lastAttemptAt = now)) }
        m.refresh()
        assertEquals(RingKind.SAFE, ringNow())
        v.renameAlbum(album.id, "Two")
        sets.sealNow(v)
        assertEquals(RingKind.BEHIND, ringNow())
    }

    @Test
    fun aDecoysBackupPageIsThatOfAnyVaultWithBackupOff() {
        // Any vault: backup off, and a sign-in that did not work.
        val any = TestVaultsV2.create(MemoryFileSystem()).use { v ->
            addPhoto(v, 1)
            backupPagesOf(v) { m ->
                platform.authorizeFails = true
                m.confirmDriveNotice()
                m.chooseQuality(PhotoQuality.ORIGINAL)
                platform.authorizeFails = false
            }
        }
        val owners = listOf<(UnlockedVaultV2) -> Unit>(
            { },
            { v ->
                val m = model(v)
                platform.picks += folderA
                m.turnFolderOn()
                driveOn(m)
                store.update { s -> s.copy(drive = s.drive?.copy(lastProblem = Problem.SIGNED_OUT), oldDriveSet = OldDriveSet(account, "ab".repeat(16))) }
            },
        )
        for (owner in owners) withDecoyOn(owner, decoy = { d -> assertEquals(any, backupPagesOf(d) { m -> m.confirmDriveNotice(); m.chooseQuality(PhotoQuality.ORIGINAL) }) })
    }

    /** P35.27: nothing on the phone says whose a backup would be, and still only the main vault can turn one on. */
    @Test
    fun aDecoysBackupEndsOffOnAPhoneWithNoBackup() {
        val fs = withDecoyOn(owner = { }, decoy = { d -> endsOffAndTouchesNothing(d) })
        assertTrue(noBackup.allFiles().isEmpty(), "nothing was written")
        // Also once it has a decoy of its own, made while its page was open.
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { d ->
            val m = model(d)
            com.cairnlabs.core.crypto.RecoveryPhrase.fromEntropy(ByteArray(16) { 9 }).use { p -> d.setUpDecoy("9999".encodeToByteArray(), p, hardware) }
            platform.picks += folderB
            m.turnFolderOn()
            assertEquals("This folder can't be used for backups. Choose a folder on the phone or an SD card.", m.message)
            platform.calls.clear()
            platform.released.clear()
            endsOffAndTouchesNothing(d)
        }
        assertTrue(noBackup.allFiles().isEmpty())
        platform.picks.clear()
        platform.authorizeAnswers.clear()
        platform.holdLater = false
        TestVaultsV2.open(fs).use { v ->
            val m = model(v)
            platform.picks += folderA
            m.turnFolderOn()
            driveOn(m)
            assertEquals(folderA.treeUri, m.state.folder?.treeUri)
            assertEquals(account, m.state.drive?.account)
            assertTrue(sets.owns(v))
            // Off and on again in the same session, and after the decoy is deleted.
            m.turnDriveOff(deleteFromDrive = false)
            m.turnFolderOff()
            v.deleteDecoy()
            driveOn(m)
            assertTrue(sets.owns(v) && m.state.drive != null)
        }
    }

    @Test
    fun aDecoysBackupEndsOffOnAPhoneThatJoined() {
        val fs = withDecoyOn(
            owner = { v ->
                syncsWith(v, liveSet)
                store.write(AutoBackupState(drive = DriveDestinationState(account), sharesSet = true)) // as the join leaves it
                sets.holdJoinedSet(v, store) // as the unlock does next
            },
            decoy = { d ->
                sets.holdJoinedSet(d, store)
                endsOffAndTouchesNothing(d)
            },
        )
        assertNotNull(bundles.read())
        TestVaultsV2.open(fs).use { v ->
            val m = model(v)
            assertEquals(account, m.state.drive?.account, "the joined owner keeps its page")
            assertEquals(liveSet, v.activeSync?.setId)
        }
    }

    @Test
    fun aDecoysBackupEndsOffAfterADuressErase() {
        val duress = "4646".encodeToByteArray()
        val fs = withDecoyOn(
            owner = { v -> v.setDuressSecret(duress, hardware); driveOn(model(v)) },
            decoy = { },
        )
        val list = TestVaultsV2.open(fs, duress).use { v ->
            endsOffAfterErase(v)
            v.continueDuressErase()
            v.eraseList()
        }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { assertTrue(it.manifest.erasePending); endsOffAfterErase(it) }
        list.run(fs)
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).close()
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { assertTrue(it.manifest.duressSpent); endsOffAfterErase(it) }
    }

    /** As [endsOffAndTouchesNothing], with nothing left of the owner's on the phone. */
    private fun endsOffAfterErase(v: UnlockedVaultV2) {
        sets.afterUnlock(v)
        assertTrue(noBackup.allFiles().isEmpty(), "the bundle and the account are gone")
        platform.calls.clear()
        platform.released.clear()
        endsOffAndTouchesNothing(v)
    }

    /** A bundle that cannot be written leaves the cache empty; the page must not take the owner for another area. */
    @Test
    fun anOwnerWhoseBundleCouldNotBeWrittenKeepsItsPage() = withOwner { v ->
        val failing = FailingFileSystem(noBackup)
        val mine = BackupSets(BackupSetStore(failing), clock = { now })
        val m = AutoBackupModel(v, mine, store, platform, worker = { it() }, main = { it() })
        driveOn(m)
        addPhoto(v, 2)
        failing.failWrites = true
        m.backUpNow()
        assertEquals("That could not be saved. Try again.", m.message)
        assertFalse(mine.owns(v))
        failing.failWrites = false
        m.refresh()
        assertEquals(account, m.state.drive?.account)
        assertTrue(mine.owns(v))
    }

    /** A main vault whose bundle is damaged, with Drive on and never synced, is not taken for a decoy on a joined phone. */
    @Test
    fun anOwnerWhoseBundleIsDamagedCanTurnBackupOnAgain() = withOwner { v ->
        driveOn(model(v))
        noBackup.writeDurably("${BackupSetStore.DIR}/sealed", ByteArray(5_000) { 0x5A })
        val m = model(v)
        assertNull(m.state.drive)
        driveOn(m)
        assertEquals(account, m.state.drive?.account)
        assertTrue(sets.owns(v))
    }

    /** A main vault another phone took over keeps the real page, whatever the state still says. */
    @Test
    fun aTakenOverOwnerKeepsTheRealPage() = withOwner { v ->
        syncsWith(v, liveSet)
        store.write(AutoBackupState(drive = DriveDestinationState(account)))
        sets.holdJoinedSet(v, store)
        assertTrue(sets.owns(v) && store.read().sharesSet)
        v.change { v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, sync = v.activeSync!!.asTakenOver(read = true)), recordSync = false) }
        assertNull(v.activeSync)
        val m = model(v)
        assertEquals(account, m.state.drive?.account)
        store.update { it.copy(drive = null) } // as the sync that found out leaves it
        m.refresh()
        assertNull(bundles.read(), "the old set's bundle goes: a new backup must not go into it")
        sets.holdJoinedSet(v, store)
        assertNull(bundles.read())
        platform.picks += folderA
        m.turnFolderOn()
        assertEquals(folderA.treeUri, m.state.folder?.treeUri, "its new set has an id of its own")
        assertFalse(store.read().sharesSet)
    }

    /**
     * P35.16: on a phone that joined before it got a bundle, the decoy could turn a folder or Drive on over the owner's
     * Drive state. The owner's Drive stays on, but asks for its account, and nothing goes out until it is chosen.
     */
    @Test
    fun aJoinedOwnersDriveSurvivesWhatItsDecoySetUp() {
        for (decoysDrive in listOf(false, true)) {
            val keeping = BackupSets(bundles, clock = { now }, beforeForget = { platform.calls += "stop" }, keepJoinedDrive = store::keepJoinedDrive)
            store.delete()
            val fs = withDecoyOn(
                owner = { v -> syncsWith(v, liveSet); store.write(AutoBackupState(drive = DriveDestinationState(account))) },
                decoy = { d ->
                    sets.startSet(TestVaultsV2.asOlderBuild(d)) // as a build before P35.16 let it
                    if (decoysDrive) store.update { it.copy(drive = DriveDestinationState("other@example.com", lastSuccessAt = 5)) }
                    else store.update { it.copy(folder = FolderDestinationState(folderB.treeUri, "B")) }
                },
            )
            TestVaultsV2.open(fs).use { v ->
                keeping.afterUnlock(v)
                assertEquals(listOf("stop"), platform.calls)
                assertNull(bundles.read())
                keeping.holdJoinedSet(v, store)
                assertTrue(keeping.owns(v))
                val m = AutoBackupModel(v, keeping, store, platform, worker = { it() }, main = { it() })
                assertNull(m.state.folder)
                assertTrue(m.driveNeedsSignIn)
                assertEquals("", m.state.drive?.account)
                assertNull(m.driveBackups(), "nothing is asked of Google")
                m.turnDriveOff(deleteFromDrive = true)
                assertEquals("Couldn't connect to your Google account. Try again.", m.message)
                assertFalse(m.state.drive!!.deleting)

                platform.calls.clear()
                platform.authorizeCalls.clear()
                platform.authorizeAnswers += "new@example.com"
                platform.holdSync = true
                m.signInAgain()
                assertEquals(listOf<String?>(null), platform.authorizeCalls, "the owner chooses the account")
                assertTrue(platform.revoked.isEmpty())
                assertTrue("runNow" !in platform.calls, "the sync goes first")
                assertNotNull(platform.endSync)()
                assertEquals("new@example.com", m.state.drive?.account)
                assertTrue(store.read().sharesSet)
                platform.holdSync = false
                platform.endSync = null
            }
            keeping.forget()
            platform.calls.clear()
        }
    }

    /**
     * P35.17: a folder is on, so this phone did not join: it made the set, and its bundle is damaged. It gets its bundle back
     * unmarked, so the folder's job has something to copy, and its decoy still reads that the backup is another area's.
     */
    @Test
    fun aPhoneWithAFolderGetsItsDamagedBundleBack() {
        withDecoyOn(
            owner = { v ->
                syncsWith(v, liveSet)
                store.write(AutoBackupState(BackupInterval.DAILY, FolderDestinationState(folderA.treeUri, folderA.label), drive = DriveDestinationState(account)))
                noBackup.writeDurably("${BackupSetStore.DIR}/sealed", ByteArray(5_000) { 0x5A })
                sets.holdJoinedSet(v, store)
                assertTrue(sets.owns(v))
                assertEquals(liveSet.toHex(), setIdHex())
                assertFalse(store.read().sharesSet)
                assertEquals(folderA.treeUri, store.read().folder?.treeUri)
                val run = BackupRun(DestinationKind.FOLDER, bundles, store, { _, _, _ -> NoDestination }, { null }) { now }
                assertEquals(RunOutcome.DONE, run.run({ false }) { _, _ -> })
            },
            decoy = { d ->
                assertEquals(com.cairnlabs.core.backup.set.SetStatus.ELSEWHERE, sets.settle(d))
                endsOffAndTouchesNothing(d)
            },
        )
    }

    private object NoDestination : com.cairnlabs.core.backup.set.BackupDestination {
        override fun list(): Set<String> = emptySet()
        override fun put(name: String, piece: com.cairnlabs.core.io.RandomAccessSource) {}
        override fun putHead(head: com.cairnlabs.core.io.RandomAccessSource) {}
        override fun delete(name: String) {}
    }

    /** P35.16: the bundle of a phone that joined: written once, by the vault that joined, while Drive is on, and again if it is damaged. */
    @Test
    fun aPhoneThatJoinedGetsABundleOfItsOwn() = withOwner { v ->
        sets.holdJoinedSet(v, store)
        store.write(AutoBackupState(drive = DriveDestinationState(account)))
        sets.holdJoinedSet(v, store)
        assertNull(bundles.read(), "in no set: nothing to hold")
        store.delete()
        syncsWith(v, liveSet)
        sets.holdJoinedSet(v, store)
        assertNull(bundles.read(), "Drive is off")
        assertFalse(noBackup.exists("${BackupSetStore.DIR}/state"))

        store.write(AutoBackupState(drive = DriveDestinationState(account)))
        sets.holdJoinedSet(v, store)
        assertEquals(liveSet.toHex(), setIdHex())
        assertEquals(1L, bundles.read()!!.headGeneration)
        assertTrue(store.read().sharesSet)
        sets.holdJoinedSet(v, store)
        assertEquals(1L, bundles.read()!!.headGeneration, "once")

        noBackup.writeDurably("${BackupSetStore.DIR}/sealed", ByteArray(5_000) { 0x5A })
        val m = model(v)
        assertEquals(account, m.state.drive?.account, "a damaged bundle hides nothing")
        sets.holdJoinedSet(v, store)
        assertTrue(sets.owns(v))

        // With the bundle: the folder is refused, Drive off forgets everything, and no folder job was ever asked for.
        addPhoto(v, 2)
        m.backUpNow()
        assertEquals(2L, bundles.read()!!.headGeneration)
        platform.picks += folderA
        m.turnFolderOn()
        assertNull(m.state.folder)
        assertEquals(FOLDER_AFTER_JOIN, m.message)
        assertEquals(listOf(DestinationKind.DRIVE), platform.ranNow)
        m.turnDriveOff(deleteFromDrive = false)
        assertTrue(noBackup.allFiles().isEmpty())
    }

    /** P35.16: the folder in use, picked again while it can't be reached, keeps its permission. */
    @Test
    fun theFolderInUsePickedAgainWhileUnreachableKeepsItsPermission() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        platform.released.clear()
        platform.probeResult = false
        platform.picks += folderA
        m.chooseFolderAgain()
        assertEquals("This folder can't be used for backups. Choose a folder on the phone or an SD card.", m.message)
        assertTrue(platform.released.isEmpty())
        assertEquals(folderA.treeUri, m.state.folder?.treeUri)
    }

    /** P35.16: a set the decoy started on a phone with no backup, under a build before P35.27, stops when the main vault opens, which gets its page back. */
    @Test
    fun theMainVaultTakesTheBackupBackFromItsDecoy() {
        val fs = withDecoyOn(owner = { }, decoy = { d -> sets.startSet(TestVaultsV2.asOlderBuild(d)); driveOn(model(d)) })
        assertNotNull(bundles.read())
        TestVaultsV2.open(fs).use { v ->
            val m = model(v)
            assertNull(bundles.read())
            assertEquals(AutoBackupState(), store.read())
            assertEquals(AutoBackupState(), m.state, "the decoy's account is not shown")
            assertTrue(platform.revoked.isEmpty(), "Google's access stays")
            driveOn(m, "owner@example.com")
            assertEquals("owner@example.com", m.state.drive?.account)
        }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { d ->
            platform.calls.clear()
            platform.released.clear()
            platform.authorizeAnswers.clear()
            endsOffAndTouchesNothing(d)
        }
    }

    @Test
    fun aDecoyDoesNotShowTheOwnersRunProgress() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { owner ->
            addPhoto(owner, 1)
            TestVaultsV2.otherPhrase().use { p -> owner.setUpDecoy(TestVaultsV2.otherPin, p, hardware) }
            platform.picks += folderA
            model(owner).turnFolderOn()
        }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { decoy ->
            addPhoto(decoy, 2)
            val m = model(decoy)
            RunProgress.set(DestinationKind.FOLDER, 3, 40)
            try {
                m.refresh()
                assertNull(m.copying(DestinationKind.FOLDER), "the owner's progress is not the decoy's to see")
            } finally {
                RunProgress.clear(DestinationKind.FOLDER)
            }
        }
    }

    @Test
    fun refreshReadsWhatTheWorkerWrote() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()

        val worked = FolderDestinationState(folderA.treeUri, "A", 3, 12, now, now, null)
        store.update { it.copy(folder = worked) }
        m.refresh()

        assertEquals(worked, m.state.folder)
    }

    @Test
    fun refreshShowsTheRunProgressAndClearsIt() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        assertNull(m.copying(DestinationKind.FOLDER))

        RunProgress.set(DestinationKind.FOLDER, 3, 40)
        RunProgress.set(DestinationKind.DRIVE, 1, 9)
        try {
            m.refresh()
            assertEquals(3 to 40, m.copying(DestinationKind.FOLDER))
            assertEquals(1 to 9, m.copying(DestinationKind.DRIVE), "each destination has its own progress")
        } finally {
            RunProgress.clear(DestinationKind.FOLDER)
            RunProgress.clear(DestinationKind.DRIVE)
        }
        m.refresh()
        assertNull(m.copying(DestinationKind.FOLDER))
        assertNull(m.copying(DestinationKind.DRIVE))
    }

    @Test
    fun backUpNowKeepsThePageWhenTheStandingIsNone() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        sets.forget() // the set is gone behind the page's back
        val runs = platform.runNowCalls

        m.backUpNow()

        assertTrue(m.visible, "NONE is not another area's set")
        assertNull(m.state.folder)
        assertEquals(runs, platform.runNowCalls)
    }

    @Test
    fun aReleaseThatThrowsStillEndsTheSetUp() = withOwner { v ->
        val m = model(v)
        platform.probeResult = false
        platform.releaseThrows = true
        platform.picks += folderA

        m.turnFolderOn()

        assertFalse(m.busy)
        assertEquals("This folder can't be used for backups. Choose a folder on the phone or an SD card.", m.message)
    }

    @Test
    fun aMessageIsClearedOnceShown() = withOwner { v ->
        val m = model(v)
        platform.probeResult = false
        platform.picks += folderA
        m.turnFolderOn()
        assertNotNull(m.message)

        m.clearMessage()

        assertNull(m.message)
    }

    @Test
    fun intervalLabels() {
        assertEquals("Daily", intervalLabel(BackupInterval.DAILY))
        assertEquals("Weekly", intervalLabel(BackupInterval.WEEKLY))
        assertEquals("Monthly", intervalLabel(BackupInterval.MONTHLY))
        assertEquals("Never", intervalLabel(BackupInterval.NEVER))
        assertEquals("Daily", intervalChoiceLabel(BackupInterval.DAILY))
        assertEquals("Never (only when you tap Back up now)", intervalChoiceLabel(BackupInterval.NEVER))
    }

    @Test
    fun statusLines() {
        val day = 86_400_000L
        val base = FolderDestinationState("u", "Backups", headGenerationThere = 2, itemsThere = 1203, lastSuccessAt = now)

        assertEquals("Copying 3 of 40 items", folderStatusLine(base, now, 3 to 40))
        assertEquals(
            "Copying 0 of 5 items",
            folderStatusLine(base.copy(lastProblem = Problem.UNREACHABLE), now, 0 to 5),
            "copying wins over an old problem",
        )
        assertEquals(
            "The backup folder can't be reached. Choose it again.",
            folderStatusLine(base.copy(lastProblem = Problem.UNREACHABLE), now, null),
        )
        assertEquals("The backup folder is full.", folderStatusLine(base.copy(lastProblem = Problem.FULL), now, null))
        assertEquals(
            "The last backup didn't finish. It will try again.",
            folderStatusLine(base.copy(lastProblem = Problem.FAILED), now, null),
        )
        assertEquals(
            "The last backup didn't finish. It will try again.",
            folderStatusLine(base.copy(lastProblem = Problem.SIGNED_OUT), now, null),
        )
        assertEquals("Not backed up yet", folderStatusLine(base.copy(lastSuccessAt = 0), now, null))
        // P29.3: the first minute after a success says so, so a finished run is seen.
        assertEquals("Backed up just now · 1,203 items", folderStatusLine(base, now, null))
        assertEquals("Last backup today · 1,203 items", folderStatusLine(base.copy(lastSuccessAt = now - 60_000), now, null))
        assertEquals("Last backup yesterday · 1,203 items", folderStatusLine(base.copy(lastSuccessAt = now - day), now, null))
        assertEquals("Last backup 12 days ago · 7 items", folderStatusLine(base.copy(lastSuccessAt = now - 12 * day, itemsThere = 7), now, null))
        assertEquals("Last backup 12 days ago · 1 item", folderStatusLine(base.copy(lastSuccessAt = now - 12 * day, itemsThere = 1), now, null))
    }

    // ---- P10.8g: Google Drive on the page ----

    private val account = "nimbus@gmail.com"

    /** Turns Drive on through the notice and Google's sign-in, which answers [email]. */
    private fun driveOn(m: AutoBackupModel, email: String = account) {
        platform.authorizeAnswers += email
        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.ORIGINAL)
    }

    private fun setIdHex() = com.cairnlabs.core.format.v2.BackupSetV1.folderName(bundles.read()!!.setId)

    @Test
    fun turningDriveOnAuthorizesSealsSchedulesAndRuns() = withOwner { v ->
        val m = model(v)
        platform.authorizeAnswers += account

        m.turnDriveOn()

        assertTrue(m.showingDriveNotice, "the notice comes first")
        assertTrue(platform.authorizeCalls.isEmpty(), "nothing is asked of Google until Continue")
        assertNull(bundles.read())

        m.confirmDriveNotice()
        assertEquals(QualityQuestion.TURN_ON, m.askingQuality, "then how photos go there")
        assertTrue(platform.authorizeCalls.isEmpty() && noBackup.allFiles().isEmpty(), "nothing is asked of Google or stored before the choice")
        m.chooseQuality(PhotoQuality.ORIGINAL)

        assertFalse(m.showingDriveNotice)
        assertEquals(listOf<String?>(null), platform.authorizeCalls, "Google's account chooser opens, with no account named")
        assertTrue(sets.owns(v), "a set was started")
        assertNull(m.askingQuality)
        assertEquals(DriveDestinationState(account, qualityAsked = true), m.state.drive)
        assertNull(m.state.folder)
        assertEquals(m.state, store.read(), "the state is on disk for the worker")
        assertEquals(listOf("authorize", "schedule:AFTER_CHANGES", "runNow"), platform.calls)
        assertEquals(account, platform.schedules.single().drive?.account, "the platform sees the state with Drive on")
        assertEquals(listOf(DestinationKind.DRIVE), platform.ranNow, "turning Drive on runs the Drive job, never the folder's")
        assertEquals(0, platform.askCalls, "P27.7: a run asks nothing by itself")
        assertFalse(m.busy)
        assertNull(m.message)
    }

    // ---- P36.18: how photos go to Drive ----

    /** At High or Saver the list of originals never goes: this vault joins its set before anything runs, and its sync makes the backup. */
    @Test
    fun aSmallerQualityIsInUseBeforeAnythingRuns() = withOwner { v ->
        val m = model(v)
        platform.holdSync = true
        platform.authorizeAnswers += account
        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.SAVER)

        assertEquals(PhotoQuality.SAVER.level, v.activeSync!!.meta.quality)
        assertEquals(DriveDestinationState(account, qualityAsked = true, bySyncOnly = true), store.read().drive)
        assertTrue(platform.ranNow.isEmpty(), "the sync goes first")
        assertNotNull(platform.endSync)()
        m.refresh()
        assertEquals(PhotoQuality.SAVER, m.driveQuality)
        assertEquals(1, m.drivePhotos.total)
        assertEquals(1, m.drivePhotos.waiting)
    }

    @Test
    fun leavingTheChoiceLeavesDriveOff() = withOwner { v ->
        val m = model(v)
        m.turnDriveOn()
        m.confirmDriveNotice()
        m.leaveQuality()
        m.chooseQuality(PhotoQuality.HIGH) // a tap that comes too late
        assertNull(m.askingQuality)
        assertNull(m.state.drive)
        assertTrue(platform.calls.isEmpty() && noBackup.allFiles().isEmpty())
    }

    /** Drive was on before the choice existed: asked once, at the next "Back up now". */
    @Test
    fun backUpNowAsksOnceWhereDriveWasOnBefore() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        store.update { it.copy(drive = it.drive!!.copy(qualityAsked = false)) }
        m.refresh()
        platform.calls.clear()

        m.backUpNow()
        assertEquals(QualityQuestion.BACK_UP_NOW, m.askingQuality)
        assertTrue(platform.calls.isEmpty() && !m.backingUp, "nothing runs before the answer")
        m.leaveQuality()
        assertTrue(platform.calls.isEmpty())
        assertFalse(store.read().drive!!.qualityAsked)

        m.backUpNow()
        assertEquals(QualityQuestion.BACK_UP_NOW, m.askingQuality, "left without a choice: asked again")
        m.chooseQuality(PhotoQuality.HIGH)
        assertEquals(PhotoQuality.HIGH.level, v.activeSync!!.meta.quality)
        assertTrue(store.read().drive!!.let { it.qualityAsked && it.bySyncOnly })
        assertTrue(m.backingUp)

        m.backUpNow()
        assertNull(m.askingQuality)
    }

    @Test
    fun aFolderAloneAsksNothingAboutDrive() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        m.backUpNow()
        assertNull(m.askingQuality)
        assertEquals(2, platform.runNowCalls)
    }

    @Test
    fun aPhoneThatJoinedIsNeverAsked() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        store.update { it.copy(drive = it.drive!!.copy(qualityAsked = false), sharesSet = true) }
        m.refresh()
        m.backUpNow()
        assertNull(m.askingQuality)

        // Nor when it turns Drive on: the set has its quality.
        store.delete()
        v.attachToSet(NoStore, ObjectId.of(ByteArray(16) { 7 }), { now }, PhotoQuality.HIGH)
        val again = model(v)
        platform.authorizeAnswers += account
        again.turnDriveOn()
        again.confirmDriveNotice()
        assertNull(again.askingQuality)
        assertTrue(store.read().drive!!.let { it.bySyncOnly && it.qualityToApply == 0 })
        assertEquals(PhotoQuality.HIGH.level, v.activeSync!!.meta.quality)
    }

    /** Drive off and on again: this vault is in its set still, but nobody ever chose for it, so the choice is still the owner's. */
    @Test
    fun turningDriveOnAgainAsksWhereNobodyEverChose() = withOwner { v ->
        val other = SyncMark(ObjectId.of(ByteArray(16) { 9 }), 3)
        fun state(change: (SyncState) -> SyncState) = v.change {
            v.commitIndex(v.manifest.copy(generation = v.manifest.generation + 1, sync = change(v.manifest.sync!!)), recordSync = false)
        }
        fun asks(): QualityQuestion? {
            val m = model(v)
            platform.authorizeAnswers += null as String?
            m.turnDriveOn()
            m.confirmDriveNotice()
            return m.askingQuality.also { platform.authorizeAnswers.clear() }
        }
        v.attachToSet(NoStore, ObjectId.of(ByteArray(16) { 7 }), { now })
        assertEquals(QualityQuestion.TURN_ON, asks())
        state { it.copy(seen = listOf(other)) }
        assertNull(asks(), "another phone is in the set")
        state { it.copy(revoked = listOf(other)) }
        assertEquals(QualityQuestion.TURN_ON, asks(), "it was removed")

        val m = model(v)
        platform.authorizeAnswers += account
        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.HIGH)
        assertEquals(PhotoQuality.HIGH.level, v.activeSync!!.meta.quality)
        m.turnDriveOff(deleteFromDrive = false)
        assertNotNull(v.activeSync)
        assertNull(asks(), "chosen")
    }

    @Test
    fun theChoiceStaysWhenTheAccountChanges() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        m.changeQuality(PhotoQuality.HIGH)
        assertTrue(assertNotNull(sets.outboxWhileOpen(v))())
        assertNotNull(bundles.readOutbox())
        platform.authorizeAnswers += "other@example.com"
        m.signInAgain()
        val drive = store.read().drive!!
        assertEquals("other@example.com", drive.account)
        assertNull(bundles.readOutbox(), "what was sealed for the old account's Drive")
        assertTrue(drive.qualityAsked && drive.bySyncOnly)
        assertEquals(PhotoQuality.HIGH.level, v.activeSync!!.meta.quality)
    }

    @Test
    fun theQualityCanBeChangedLaterBothWays() = withOwner { v ->
        val m = model(v)
        m.changeQuality(PhotoQuality.SAVER)
        assertTrue(noBackup.allFiles().isEmpty(), "nothing while Drive is off")
        driveOn(m)
        m.changeQuality(PhotoQuality.SAVER)
        m.refresh()
        assertEquals(PhotoQuality.SAVER, m.driveQuality)
        m.changeQuality(PhotoQuality.ORIGINAL)
        m.refresh()
        assertEquals(PhotoQuality.ORIGINAL, m.driveQuality)
        assertEquals(PhotosForDrive(1, 0, phoneFull = false), m.drivePhotos)
        assertTrue(store.read().drive!!.bySyncOnly, "the list of originals would send again what is there as a copy")
    }

    @Test
    fun turningDriveOnWhenTheSetIsOwnedSealsInsteadOfStarting() = withOwner { v ->
        val m = model(v)
        sets.startSet(v)
        val before = bundles.read()!!.headGeneration
        addPhoto(v, 2)

        driveOn(m)

        assertEquals(before + 1, bundles.read()!!.headGeneration, "the new item is in the head")
        assertEquals(account, m.state.drive?.account)
    }

    @Test
    fun aCancelledSignInChangesNothing() = withOwner { v ->
        val m = model(v)
        platform.authorizeAnswers += null as String?

        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.ORIGINAL)

        assertEquals(listOf<String?>(null), platform.authorizeCalls)
        assertNull(m.state.drive)
        assertNull(store.read().drive)
        assertNull(bundles.read(), "no set was started")
        assertEquals(listOf("authorize"), platform.calls)
        assertNull(m.message, "cancelling says nothing")
        assertFalse(m.busy)
        assertEquals(0, platform.askCalls)

        // Cancelling the notice itself asks nothing of Google either.
        m.turnDriveOn()
        m.dismissDriveNotice()
        assertFalse(m.showingDriveNotice)
        assertEquals(1, platform.authorizeCalls.size)
    }

    @Test
    fun aSignInThatCannotStartSaysSoInPlainWords() = withOwner { v ->
        val m = model(v)
        platform.authorizeThrows = true

        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.ORIGINAL)

        assertEquals("Couldn't connect to your Google account. Try again.", m.message)
        assertFalse(m.message!!.contains("secret"), "no exception text")
        assertFalse(m.busy)
        assertNull(m.state.drive)
        assertNull(bundles.read())
    }

    @Test
    fun aSignInThatFailsShowsTheMessageAndChangesNothing() = withOwner { v ->
        val m = model(v)
        platform.authorizeFails = true

        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.ORIGINAL)

        assertEquals("Couldn't connect to your Google account. Try again.", m.message)
        assertFalse(m.busy)
        assertNull(m.state.drive)
        assertNull(store.read().drive)
        assertNull(bundles.read(), "no set was started")
        assertEquals(listOf("authorize"), platform.calls)
        assertEquals(0, platform.askCalls)

        // The page shows it once; the owner can try again.
        m.clearMessage()
        platform.authorizeFails = false
        driveOn(m)
        assertEquals(account, m.state.drive?.account)
        assertNull(m.message)
    }

    @Test
    fun aSignInAgainThatFailsShowsTheMessageAndChangesNothing() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        signedOutDrive(m)
        val before = m.state
        val calls = platform.calls.toList()
        platform.authorizeFails = true

        m.signInAgain()

        assertEquals("Couldn't connect to your Google account. Try again.", m.message)
        assertEquals(before, m.state)
        assertEquals(before, store.read())
        assertEquals(calls + "authorize", platform.calls)
        assertFalse(m.busy)
    }

    /** P21.8a: the page says it waits from asking Google until it answers, and no longer. */
    @Test
    fun thePageWaitsForGoogleUntilItAnswers() = withOwner { v ->
        val m = model(v)
        assertFalse(m.waitingForGoogle)
        platform.authorizePending = true

        m.turnDriveOn()
        assertFalse(m.waitingForGoogle, "the notice is the app's own: nothing is asked yet")
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.ORIGINAL)
        assertTrue(m.waitingForGoogle)
        m.refresh() // the page's poll, while Google's screen is up
        assertTrue(m.waitingForGoogle)

        platform.pendingAnswer!!(account)

        assertFalse(m.waitingForGoogle)
        assertEquals(account, m.state.drive?.account)
    }

    @Test
    fun theWaitForGoogleEndsOnACancelAFailureAndAScreenThatCannotOpen() = withOwner { v ->
        val m = model(v)
        platform.authorizePending = true
        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.ORIGINAL)
        platform.pendingAnswer!!(null)
        assertFalse(m.waitingForGoogle, "cancelled")

        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.ORIGINAL)
        assertTrue(m.waitingForGoogle)
        platform.pendingFailure!!()
        assertFalse(m.waitingForGoogle, "failed")

        platform.authorizeThrows = true
        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.ORIGINAL)
        assertFalse(m.waitingForGoogle, "no screen opened")
    }

    @Test
    fun turningOneOffKeepsTheOther() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        driveOn(m)
        assertEquals(folderA.treeUri, m.state.folder?.treeUri)
        assertEquals(account, m.state.drive?.account)
        val head = bundles.read()!!.headGeneration

        // Drive off: the folder keeps its backup and the set.
        m.turnDriveOff(deleteFromDrive = false)

        assertNull(m.state.drive)
        assertEquals(folderA.treeUri, m.state.folder?.treeUri)
        assertEquals(m.state, store.read())
        assertNotNull(bundles.read(), "the set stays while the folder uses it")
        assertEquals(head, bundles.read()!!.headGeneration)
        assertTrue(sets.owns(v))
        assertEquals(listOf(account), platform.revoked)
        assertEquals(listOf(DestinationKind.DRIVE), platform.cancelled)

        // Drive on again, then the folder off: Drive keeps its backup and the set.
        platform.cancelled.clear()
        platform.released.clear()
        driveOn(m)
        m.turnFolderOff()

        assertNull(m.state.folder)
        assertEquals(account, m.state.drive?.account)
        assertEquals(m.state, store.read())
        assertNotNull(bundles.read(), "the set stays while Drive uses it")
        assertTrue(sets.owns(v))
        assertTrue(noBackup.exists("backupset/state"), "the state file stays: Drive is in it")
        assertEquals(listOf(DestinationKind.FOLDER), platform.cancelled, "only the folder's runs are cancelled")
        assertEquals(listOf(folderA.treeUri), platform.released)

        // The last one off forgets the set.
        m.turnDriveOff(deleteFromDrive = false)

        assertNull(bundles.read())
        assertFalse(noBackup.exists("backupset/state"))
        assertNull(m.state.drive)
        assertFalse(sets.owns(v))
        assertTrue(m.visible)
        assertFalse(m.busy)
    }

    @Test
    fun turningDriveOffWithoutDeleteRevokesAndClears() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        val runs = platform.runNowCalls

        m.turnDriveOff(deleteFromDrive = false)

        assertEquals(listOf(account), platform.revoked, "Google is asked to take the app's access back")
        assertEquals(listOf(DestinationKind.DRIVE), platform.cancelled)
        assertNull(m.state.drive)
        assertNull(bundles.read(), "nothing else uses the set, so it is forgotten")
        assertFalse(noBackup.exists("backupset/state"))
        assertEquals(runs, platform.runNowCalls, "no run is started")
        assertTrue(m.visible)
        assertFalse(m.busy)
        assertNull(m.message)
    }

    @Test
    fun turningDriveOffWithDeleteMarksDeletingAndRuns() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        val hex = setIdHex()
        val runs = platform.runNowCalls
        val asks = platform.askCalls

        m.turnDriveOff(deleteFromDrive = true)

        val drive = m.state.drive!!
        assertTrue(drive.deleting)
        assertEquals(hex, drive.deletingSetHex)
        assertEquals(32, drive.deletingSetHex.length)
        assertEquals(account, drive.account)
        assertEquals(m.state, store.read(), "the worker reads it from disk")
        assertEquals(runs + 1, platform.runNowCalls)
        assertEquals(DestinationKind.DRIVE, platform.ranNow.last())
        assertEquals(asks, platform.askCalls)
        assertTrue(platform.revoked.isEmpty(), "the run revokes after the copy is gone")
        assertTrue(platform.cancelled.isEmpty(), "the Drive job must live to do the deleting")
        assertTrue(platform.schedules.last().drive!!.deleting, "the platform is told, so it keeps the Drive job")

        // While deleting, the set stays and asking to delete again does nothing.
        m.refresh()
        assertNotNull(bundles.read(), "a deleting Drive still uses the set")
        val calls = platform.calls.toList()
        m.turnDriveOff(deleteFromDrive = true)
        assertEquals(calls, platform.calls)
        assertTrue(m.state.drive!!.deleting)

        // The run finished and cleared the Drive state: the next refresh forgets the set.
        store.update { it.copy(drive = null) }
        m.refresh()
        assertNull(m.state.drive)
        assertNull(bundles.read())
    }

    @Test
    fun givingUpADeleteDropsDriveCancelsItsJobsRevokesAndForgetsTheSet() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        m.turnDriveOff(deleteFromDrive = true)
        assertTrue(m.state.drive!!.deleting)
        assertTrue(platform.cancelled.isEmpty())
        assertTrue(platform.revoked.isEmpty())
        val runs = platform.runNowCalls

        // The owner's account is gone or Drive keeps failing: turning it off without deleting ends it.
        m.turnDriveOff(deleteFromDrive = false)

        assertNull(m.state.drive)
        assertEquals(listOf(DestinationKind.DRIVE), platform.cancelled)
        assertEquals(listOf(account), platform.revoked)
        assertNull(bundles.read(), "nothing else uses the set")
        assertFalse(noBackup.exists("backupset/state"))
        assertFalse(sets.owns(v))
        assertEquals(runs, platform.runNowCalls, "no run is started")
        assertTrue(m.visible)
        assertFalse(m.busy)
        assertNull(m.message)
    }

    /** P35.13: Google's grant is the account's, so giving it back would stop every other phone's backup. */
    @Test
    fun withAnotherPhoneInTheSetOrNotKnownGooglesAccessStays() = withOwner { v ->
        val m = model(v)
        platform.alone = false
        driveOn(m)
        m.turnDriveOff(deleteFromDrive = false)
        assertNull(m.state.drive)
        assertEquals(listOf(DestinationKind.DRIVE), platform.cancelled, "this phone's own jobs still stop")
        assertFalse(noBackup.exists("backupset/state"), "and this phone still forgets the account")

        driveOn(m)
        m.turnDriveOff(deleteFromDrive = true)
        assertFalse(store.read().drive!!.revokeAfterDelete, "the deleting run must not give it back either")
        m.turnDriveOff(deleteFromDrive = false)

        driveOn(m)
        signedOutDrive(m)
        platform.authorizeAnswers += "other@example.com"
        m.signInAgain()
        assertEquals("other@example.com", m.state.drive?.account)

        assertTrue(platform.revoked.isEmpty())
    }

    /** P35.13: an account a set-up or a switch did not take may be another phone's, so its access stays, alone or not. */
    @Test
    fun aSetUpOrSwitchThatDidNotHappenLeavesGooglesAccess() = withOwner { v ->
        val m = model(v)
        platform.alone = true

        // The set-up fails before the state is saved.
        val failing = FailingFileSystem(noBackup)
        failing.failWrites = true
        val failed = AutoBackupModel(v, BackupSets(BackupSetStore(failing), clock = { now }), store, platform, worker = { it() }, main = { it() })
        platform.authorizeAnswers += account
        failed.turnDriveOn()
        failed.confirmDriveNotice()
        failed.chooseQuality(PhotoQuality.ORIGINAL)
        assertNull(store.read().drive)

        // Another area's set is there by the time Google answers (the area that owns it may be on this very account).
        platform.authorizePending = true
        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.ORIGINAL)
        TestVaultsV2.create(MemoryFileSystem()).use { other ->
            BackupSets(BackupSetStore(noBackup), clock = { now }).startSet(other)
        }
        platform.pendingAnswer!!(account)
        assertEquals(AutoBackupState(), m.state)
        assertEquals("Couldn't connect to your Google account. Try again.", m.message)
        platform.authorizePending = false
        bundles.forget()
        m.refresh()

        // The switch is not applied: the copy being deleted belongs to the old account.
        driveOn(m)
        m.turnDriveOff(deleteFromDrive = true)
        platform.authorizeAnswers += "other@example.com"
        m.signInAgain()
        assertEquals(account, store.read().drive?.account)

        assertTrue(platform.revoked.isEmpty())
    }

    @Test
    fun aloneInTheSetTheDeletingRunIsToldToGiveTheAccessBack() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        m.turnDriveOff(deleteFromDrive = true)
        assertTrue(store.read().drive!!.revokeAfterDelete)
    }

    /** Step 2: what a job read long ago does not say whether Google's access may go back, so Drive is asked first, with the delete and without. */
    @Test
    fun anOldLookAsksDriveBeforeGooglesAccessGoes() = withOwner { v ->
        val m = model(v)
        for (says in listOf(true, false)) {
            platform.alone = false
            platform.driveSays = says
            platform.revoked.clear()
            driveOn(m)
            m.turnDriveOff(deleteFromDrive = true)
            assertEquals(says, store.read().drive!!.revokeAfterDelete)
            m.turnDriveOff(deleteFromDrive = false)
            assertNull(m.state.drive)
            driveOn(m)
            platform.revoked.clear()
            m.turnDriveOff(deleteFromDrive = false)
            assertEquals(if (says) listOf(account) else emptyList(), platform.revoked)
        }
    }

    @Test
    fun givingUpADeleteKeepsTheSetWhileTheFolderIsOn() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        driveOn(m)
        m.turnDriveOff(deleteFromDrive = true)
        assertTrue(m.state.drive!!.deleting)

        m.turnDriveOff(deleteFromDrive = false)

        assertNull(m.state.drive)
        assertEquals(folderA.treeUri, m.state.folder?.treeUri)
        assertEquals(m.state, store.read())
        assertNotNull(bundles.read(), "the folder still uses the set")
        assertTrue(sets.owns(v))
        assertEquals(listOf(DestinationKind.DRIVE), platform.cancelled, "only Drive's jobs")
        assertEquals(listOf(account), platform.revoked)
    }

    @Test
    fun aDeletingDriveKeepsItsScheduleWhenTheIntervalIsNever() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        m.turnDriveOff(deleteFromDrive = true)

        m.setInterval(BackupInterval.NEVER)

        assertEquals(BackupInterval.NEVER, platform.schedules.last().interval)
        assertTrue(platform.schedules.last().drive!!.deleting, "the platform can see that Drive still has work")
        assertTrue(platform.cancelled.isEmpty())
    }

    @Test
    fun theIntervalReschedulesWhenOnlyDriveIsOn() = withOwner { v ->
        val m = model(v)
        driveOn(m)

        m.setInterval(BackupInterval.WEEKLY)

        assertEquals(BackupInterval.WEEKLY, platform.scheduled.last())
        assertEquals(account, platform.schedules.last().drive?.account)
        assertEquals(BackupInterval.WEEKLY, store.read().interval)
    }

    @Test
    fun refreshForgetsASetNoDestinationUses() = withOwner { v ->
        val m = model(v)
        sets.startSet(v)
        assertNotNull(bundles.read())

        m.refresh()

        assertNull(bundles.read())
        assertFalse(sets.owns(v))
        assertTrue(m.visible)
    }

    @Test
    fun refreshCancelsTheDriveJobOnceADeleteFinishes() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        driveOn(m)
        m.turnDriveOff(deleteFromDrive = true)
        assertTrue(m.state.drive!!.deleting)
        m.refresh()
        assertTrue(platform.cancelled.isEmpty(), "still deleting: the job lives")

        // The run finished and cleared the Drive state (the folder still uses the set).
        store.update { it.copy(drive = null) }
        m.refresh()

        assertNull(m.state.drive)
        assertEquals(listOf(DestinationKind.DRIVE), platform.cancelled, "the periodic Drive job is cancelled")
        m.refresh()
        assertEquals(listOf(DestinationKind.DRIVE), platform.cancelled, "only once")
    }

    @Test
    fun aDamagedStateFileDoesNotForgetAnOwnedSet() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        assertNotNull(bundles.read())
        noBackup.writeDurably("backupset/state", ByteArray(64) { 0xFF.toByte() })
        assertEquals(AutoBackupStateStore.Intact.Damaged, store.readIfIntact())

        m.refresh()

        assertNotNull(bundles.read(), "the set stays: the file may only be unreadable")
        assertTrue(sets.owns(v))
        assertTrue(noBackup.exists("backupset/state"), "the damaged file is not deleted")
        assertTrue(m.visible)
        assertFalse(m.busy)
    }

    @Test
    fun turningDriveOffStillCancelsAndRevokesWhenForgettingFails() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        // The set's folder cannot be removed: forget() throws after the state is saved.
        val failing = FailingFileSystem(noBackup)
        failing.undeletable += "backupset"
        val failingSets = BackupSets(BackupSetStore(failing), clock = { now })
        failingSets.afterUnlock(v)
        val throwing = AutoBackupModel(v, failingSets, store, platform, worker = { it() }, main = { it() })
        platform.cancelled.clear()
        platform.revoked.clear()

        throwing.turnDriveOff(deleteFromDrive = false)

        assertEquals(listOf(DestinationKind.DRIVE), platform.cancelled)
        assertEquals(listOf(account), platform.revoked)
        assertEquals("The backup could not be turned off. Try again.", throwing.message)
    }

    private fun signedOutDrive(m: AutoBackupModel) {
        store.update {
            it.copy(
                drive = it.drive!!.copy(
                    itemsThere = 12, lastSuccessAt = now, lastAttemptAt = now, lastProblem = Problem.SIGNED_OUT,
                    pending = PendingUpload("p1", "https://upload/x", 99),
                ),
            )
        }
        m.refresh()
    }

    @Test
    fun signingInAgainWithTheSameAccountClearsTheProblemAndRuns() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        signedOutDrive(m)
        assertTrue(m.driveNeedsSignIn)
        val runs = platform.runNowCalls
        platform.authorizeAnswers += account

        m.signInAgain()

        assertEquals(account, platform.authorizeCalls.last(), "Google is asked for that account")
        val d = m.state.drive!!
        assertNull(d.lastProblem)
        assertEquals(12, d.itemsThere, "the counters are kept")
        assertNotNull(d.pending)
        assertEquals(m.state, store.read())
        assertEquals(runs + 1, platform.runNowCalls)
        assertEquals(DestinationKind.DRIVE, platform.ranNow.last())
        assertTrue(platform.revoked.isEmpty())
        assertFalse(m.driveNeedsSignIn)
        assertFalse(m.busy)
    }

    @Test
    fun signingInAgainWithAnotherAccountResetsDrive() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        signedOutDrive(m)
        val runs = platform.runNowCalls
        platform.authorizeAnswers += "other@example.com"

        m.signInAgain()

        assertEquals(DriveDestinationState("other@example.com", qualityAsked = true), m.state.drive, "zero counters, no pending upload, no problem")
        assertEquals(m.state, store.read())
        assertEquals(listOf(account), platform.revoked, "the old account's access is given back")
        assertEquals(runs + 1, platform.runNowCalls)
        assertEquals("other@example.com", platform.schedules.last().drive?.account)
    }

    @Test
    fun aCancelledSignInAgainChangesNothing() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        signedOutDrive(m)
        val before = m.state
        val calls = platform.calls.toList()
        platform.authorizeAnswers += null as String?

        m.signInAgain()

        assertEquals(before, m.state)
        assertEquals(calls + "authorize", platform.calls)
        assertFalse(m.busy)
        assertNull(m.message)
    }

    @Test
    fun mobileDataReschedules() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        val runs = platform.runNowCalls
        val before = platform.schedules.size
        assertFalse(m.state.driveOnMobileData)

        m.setDriveOnMobileData(true)

        assertTrue(m.state.driveOnMobileData)
        assertTrue(store.read().driveOnMobileData)
        assertEquals(before + 1, platform.schedules.size)
        assertTrue(platform.schedules.last().driveOnMobileData, "the platform is told after the state is saved")
        assertEquals(runs, platform.runNowCalls, "changing it starts no run")

        m.setDriveOnMobileData(false)

        assertFalse(m.state.driveOnMobileData)
        assertFalse(platform.schedules.last().driveOnMobileData)
    }

    @Test
    fun backUpNowRunsEveryDestinationThatIsOn() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        driveOn(m)
        addPhoto(v, 2)
        val generation = bundles.read()!!.headGeneration
        platform.ranNow.clear()
        val asks = platform.askCalls

        m.backUpNow()

        assertEquals(generation + 1, bundles.read()!!.headGeneration, "sealed once")
        assertEquals(listOf(DestinationKind.FOLDER, DestinationKind.DRIVE), platform.ranNow)
        assertEquals(asks, platform.askCalls)

        // With only one on, only that one runs.
        m.turnFolderOff()
        platform.ranNow.clear()
        m.backUpNow()
        assertEquals(listOf(DestinationKind.DRIVE), platform.ranNow)

        m.turnDriveOff(deleteFromDrive = false)
        platform.ranNow.clear()
        m.backUpNow()
        assertTrue(platform.ranNow.isEmpty(), "nothing is on")
    }

    @Test
    fun driveStatusLines() {
        val day = 86_400_000L
        val base = DriveDestinationState(account, itemsThere = 1203, lastSuccessAt = now)

        assertEquals("Deleting the backup from Google Drive…", driveStatusLine(base.copy(deleting = true), now, null))
        assertEquals(
            "Deleting the backup from Google Drive…",
            driveStatusLine(base.copy(deleting = true, lastProblem = Problem.SIGNED_OUT), now, 1 to 2),
            "deleting wins over everything",
        )
        assertEquals("3 of 40 items on Drive", driveStatusLine(base, now, 3 to 40))
        assertEquals("0 of 5 items on Drive", driveStatusLine(base.copy(lastProblem = Problem.SIGNED_OUT), now, 0 to 5), "uploading wins over an old problem")
        assertEquals("Sign in to Google again.", driveStatusLine(base.copy(lastProblem = Problem.SIGNED_OUT), now, null))
        assertEquals("Your Google Drive is full.", driveStatusLine(base.copy(lastProblem = Problem.FULL), now, null))
        assertEquals(
            "Google Drive can't be reached. It will try again.",
            driveStatusLine(base.copy(lastProblem = Problem.UNREACHABLE), now, null),
        )
        assertEquals(
            "The last backup didn't finish. It will try again.",
            driveStatusLine(base.copy(lastProblem = Problem.FAILED), now, null),
        )
        assertEquals("Not backed up yet", driveStatusLine(base.copy(lastSuccessAt = 0), now, null))
        assertEquals("Backed up just now · 1,203 items", driveStatusLine(base, now, null))
        assertEquals("Last backup today · 1,203 items", driveStatusLine(base.copy(lastSuccessAt = now - 3_600_000), now, null))
        assertEquals("Last backup yesterday · 1,203 items", driveStatusLine(base.copy(lastSuccessAt = now - day), now, null))
        assertEquals("Last backup 12 days ago · 7 items", driveStatusLine(base.copy(lastSuccessAt = now - 12 * day, itemsThere = 7), now, null))
        // P36.18: something is left: how much is there and to go, why it is not moving, and never as if it were done.
        val some = DriveStanding(DriveCount(312, 1240))
        assertEquals("312 of 1,240 items on Drive. 928 to go.", driveStatusLine(base, now, null, some))
        assertEquals("312 of 1,240 items on Drive. 928 to go.\nWaiting for Wi-Fi", driveStatusLine(base.copy(lastSuccessAt = 0), now, null, some.copy(reason = "Waiting for Wi-Fi")))
        assertEquals("0 of 1 item on Drive", driveCountLine(DriveCount(0, 1), toGo = false))
        assertEquals("Not backed up yet", driveStatusLine(base.copy(lastSuccessAt = 0, itemsThere = 0), now, null, DriveStanding(DriveCount(0, 4))))
        assertEquals("3 of 40 items on Drive", driveStatusLine(base, now, 3 to 40, some))
        assertEquals(
            "9 of 10 items on Drive\nSign in to Google again.",
            driveStatusLine(base.copy(lastProblem = Problem.SIGNED_OUT), now, null, DriveStanding(DriveCount(9, 10), lost = 1)), "also with nothing left that could go",
        )
        val missing = "1 item's file is missing on this phone, so it isn't backed up."
        assertEquals("9 of 10 items on Drive\n$missing", driveStatusLine(base, now, null, DriveStanding(DriveCount(9, 10), lost = 1)))
        assertEquals("7 of 10 items on Drive. 2 to go.\n$missing", driveStatusLine(base, now, null, DriveStanding(DriveCount(7, 10), lost = 1)))
        assertEquals("Not backed up yet\n$missing", driveStatusLine(base, now, null, DriveStanding(DriveCount(0, 1), lost = 1)))
        assertEquals("2,000 items' files are missing on this phone, so they aren't backed up.", lostFilesLine(2_000))
        assertNull(lostFilesLine(0))
        fun row(count: DriveCount) = autoBackupRowDetail(AutoBackupState(drive = base), now, DriveStanding(count, lost = 1)) { null }.substringAfterLast(" · ")
        assertEquals("9 of 10 items on Drive. $missing", row(DriveCount(9, 10)))
        assertEquals("7 of 10 items on Drive. 2 to go. $missing", row(DriveCount(7, 10)))
        assertEquals("Getting photos ready: 45 of 1,200", driveStatusLine(base, now, null, some.copy(ready = PhotosForDrive(1200, 1155, phoneFull = false))))
        assertEquals(
            "312 of 1,240 items on Drive. 928 to go.\nYour Google Drive is full.",
            driveStatusLine(base.copy(lastProblem = Problem.FULL), now, null, some.copy(reason = "Your Google Drive is full.")),
        )
        val both = AutoBackupState(drive = base, folder = FolderDestinationState("u", "B", itemsThere = 9, lastSuccessAt = now))
        assertEquals(
            "Google Drive and folder · Daily · 312 of 1,240 items on Drive. 928 to go. Waiting for Wi-Fi",
            autoBackupRowDetail(both, now, some.copy(reason = "Waiting for Wi-Fi")) { null }, "the folder's own success does not hide it",
        )
    }

    /** P36.18: one reason, the first that holds. */
    @Test
    fun whyDriveIsNotMoving() {
        val ok = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
        val none = PhotosForDrive(10, 0, phoneFull = false)
        val low = "Waiting: the battery is low. Plug in the phone or open Cairn."
        val worst = PhoneConditions(connected = true, unmetered = false, batteryLow = true)
        val full = PhotosForDrive(10, 3, phoneFull = true)
        assertEquals("Sign in to Google again.", driveReason(Problem.SIGNED_OUT, full, worst, false))
        assertEquals("Your Google Drive is full.", driveReason(Problem.FULL, full, worst, false))
        assertEquals("This phone's storage is full. Free some space, then open Cairn.", driveReason(Problem.UNREACHABLE, full, worst, false))
        assertEquals(low, driveReason(Problem.UNREACHABLE, none, worst, false))
        assertEquals("Waiting for Wi-Fi", driveReason(Problem.UNREACHABLE, none, worst.copy(batteryLow = false), false))
        assertNull(driveReason(null, none, worst.copy(batteryLow = false), true), "mobile data will do")
        assertEquals("Waiting for a connection", driveReason(null, none, PhoneConditions(false, false, false), true))
        assertEquals("Google Drive can't be reached. It will try again.", driveReason(Problem.UNREACHABLE, full.copy(phoneFull = false), ok, false))
        assertEquals("Open Cairn to get more photos ready", driveReason(null, full.copy(phoneFull = false), ok, false))
        assertNull(driveReason(null, none, ok, false))
    }

    @Test
    fun maskAccountCases() {
        assertEquals("n•••@gmail.com", maskAccount("nimbus@gmail.com"))
        assertEquals("a•••@b.co", maskAccount("a@b.co"))
        assertEquals("N•••@Example.COM", maskAccount("Nimbus.V@Example.COM"), "the case of the first letter and the domain is kept")
        assertEquals("j•••@doe@x.org", maskAccount("john@doe@x.org"), "the first @ splits it")
        assertEquals("n•••", maskAccount("nimbus"), "with no @, the first character and the dots")
        assertEquals("n•••", maskAccount("n"))
        assertEquals("•••", maskAccount(""))
    }

    @Test
    fun rowDetailCases() {
        val none: (DestinationKind) -> Pair<Int, Int>? = { null }
        val off = "Off. Copies new items to Google Drive or a folder, soon after changes or on a schedule."
        assertEquals(off, autoBackupRowDetail(AutoBackupState(), now, none))
        assertEquals(off, autoBackupRowDetail(AutoBackupState(interval = BackupInterval.NEVER), now, none), "a saved interval alone is still off")

        val folder = FolderDestinationState("u", "Backups", itemsThere = 7, lastSuccessAt = now - 3_600_000)
        val drive = DriveDestinationState(account, itemsThere = 9, lastSuccessAt = now - 3_600_000)

        assertEquals(
            "Folder · Weekly · Last backup today · 7 items",
            autoBackupRowDetail(AutoBackupState(interval = BackupInterval.WEEKLY, folder = folder), now, none),
        )
        assertEquals(
            "Folder · Weekly · Copying 2 of 9 items",
            autoBackupRowDetail(AutoBackupState(interval = BackupInterval.WEEKLY, folder = folder), now) { 2 to 9 },
        )
        assertEquals("Folder · Daily · Not backed up yet", autoBackupRowDetail(AutoBackupState(folder = FolderDestinationState("u", "B")), now, none))

        assertEquals("Google Drive · Daily · Last backup today · 9 items", autoBackupRowDetail(AutoBackupState(drive = drive), now, none))
        assertEquals(
            "Google Drive · Never · Sign in to Google again.",
            autoBackupRowDetail(AutoBackupState(interval = BackupInterval.NEVER, drive = drive.copy(lastProblem = Problem.SIGNED_OUT)), now, none),
        )

        // Both on: the folder's line, unless Drive has a problem or is copying.
        val both = AutoBackupState(folder = folder, drive = drive)
        assertEquals("Google Drive and folder · Daily · Last backup today · 7 items", autoBackupRowDetail(both, now, none))
        assertEquals(
            "Google Drive and folder · Daily · Your Google Drive is full.",
            autoBackupRowDetail(both.copy(drive = drive.copy(lastProblem = Problem.FULL)), now, none),
        )
        assertEquals(
            "Google Drive and folder · Daily · 1 of 4 items on Drive",
            autoBackupRowDetail(both, now) { if (it == DestinationKind.DRIVE) 1 to 4 else null },
        )
        assertEquals(
            "Google Drive and folder · Daily · 1 of 4 items on Drive",
            autoBackupRowDetail(both, now) { if (it == DestinationKind.DRIVE) 1 to 4 else 5 to 6 },
            "Drive's copying outranks the folder's",
        )
        assertEquals(
            "Google Drive and folder · Daily · Copying 5 of 6 items",
            autoBackupRowDetail(both, now) { if (it == DestinationKind.FOLDER) 5 to 6 else null },
        )
        assertEquals(
            "Google Drive and folder · Daily · Deleting the backup from Google Drive…",
            autoBackupRowDetail(both.copy(drive = drive.copy(deleting = true)), now, none),
        )
        // The folder's problem shows when Drive is fine.
        assertEquals(
            "Google Drive and folder · Daily · The backup folder is full.",
            autoBackupRowDetail(both.copy(folder = folder.copy(lastProblem = Problem.FULL)), now, none),
        )
    }

    // ---- P10.9f: the backup from before a restore ----

    private val oldHex = "00112233445566778899aabbccddeeff"

    /** As after a restore from Drive: the state names the old set; then Drive is turned on with [email]. */
    private fun restoredThenDriveOn(v: UnlockedVaultV2, oldAccount: String = account, email: String = account): AutoBackupModel {
        store.write(AutoBackupState(oldDriveSet = OldDriveSet(oldAccount, oldHex)))
        val m = model(v)
        driveOn(m, email)
        assertEquals(OldDriveSet(oldAccount, oldHex), store.read().oldDriveSet, "turning Drive on keeps the old set")
        return m
    }

    /** The Drive run's outcome, as the worker writes it. */
    private fun driveRan(m: AutoBackupModel, problem: Problem? = null, success: Boolean = problem == null) {
        store.update { it.copy(drive = it.drive!!.copy(lastSuccessAt = if (success) now else it.drive!!.lastSuccessAt, lastProblem = problem)) }
        m.refresh()
    }

    @Test
    fun theOldBackupRowShowsOnlyForTheSameAccount() {
        withOwner { v ->
            val m = restoredThenDriveOn(v)
            driveRan(m)
            assertTrue(m.showOldBackupRow)
            assertEquals("The new backup is complete, so the old one can go.", m.oldBackupDetail)
            assertTrue(m.canRemoveOldBackup)
        }
        sets.forget() // the next owner starts its own set
        withOwner { v ->
            val m = restoredThenDriveOn(v, oldAccount = "NIMBUS@gmail.com")
            driveRan(m)
            assertTrue(m.showOldBackupRow, "the same account, written in another case")
        }
        sets.forget() // the next owner starts its own set
        withOwner { v ->
            val m = restoredThenDriveOn(v, oldAccount = "someone.else@gmail.com")
            driveRan(m)
            assertFalse(m.showOldBackupRow, "Drive backup is on with another account")
            assertNull(m.oldBackupDetail)
            val runs = platform.ranNow.size
            m.removeOldBackup()
            assertEquals(false, store.read().oldDriveSet?.removing, "Remove does nothing without the row")
            assertEquals(runs, platform.ranNow.size, "and starts no run")
        }
        // With Drive off, there is no row.
        assertNull(oldBackupRowDetail(AutoBackupState(oldDriveSet = OldDriveSet(account, oldHex)), null))
        // Nor while the Drive copy is being deleted.
        val deleting = AutoBackupState(drive = DriveDestinationState(account, lastSuccessAt = now, deleting = true), oldDriveSet = OldDriveSet(account, oldHex))
        assertNull(oldBackupRowDetail(deleting, null))
    }

    @Test
    fun notBeforeTheNewCopyIsComplete() = withOwner { v ->
        val m = restoredThenDriveOn(v)
        assertFalse(m.showOldBackupRow, "Drive has not finished a copy yet")
        driveRan(m, Problem.UNREACHABLE)
        assertFalse(m.showOldBackupRow, "a failed copy")
        driveRan(m)
        assertTrue(m.showOldBackupRow)
        driveRan(m, Problem.FAILED, success = false)
        assertFalse(m.showOldBackupRow, "a problem since the last success")
    }

    @Test
    fun shownWhenDriveIsFull() = withOwner { v ->
        val m = restoredThenDriveOn(v)
        driveRan(m, Problem.FULL)
        assertTrue(m.showOldBackupRow, "full before the new copy ever finished")
        assertEquals("Removing it makes room for the new backup.", m.oldBackupDetail)
    }

    @Test
    fun removeMarksAndRuns() = withOwner { v ->
        val m = restoredThenDriveOn(v)
        driveRan(m, Problem.FULL)
        platform.ranNow.clear()
        platform.askCalls = 0

        m.removeOldBackup()

        assertEquals(OldDriveSet(account, oldHex, removing = true), store.read().oldDriveSet)
        assertEquals(store.read(), m.state)
        assertEquals(listOf(DestinationKind.DRIVE), platform.ranNow, "a Drive run starts now and removes it first")
        assertEquals(0, platform.askCalls)
        assertEquals("Removing the old backup…", m.oldBackupDetail)
        assertFalse(m.canRemoveOldBackup, "no second Remove")
        m.removeOldBackup()
        assertEquals(1, platform.ranNow.size)
        assertFalse(m.busy)
    }

    /** Review Focus 5: the row never offers the set being uploaded now, and Remove refuses it. */
    @Test
    fun theCurrentSetIsNeverRemoved() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        val current = setIdHex()
        store.update { it.copy(oldDriveSet = OldDriveSet(account, current)) }
        driveRan(m)
        assertFalse(m.showOldBackupRow, "the old set has the current set's name")
        m.removeOldBackup()
        assertEquals(false, store.read().oldDriveSet?.removing)
        // Even with the page's view not yet refreshed, the worker checks again.
        assertNull(oldBackupRowDetail(store.read(), current))
        assertEquals("The new backup is complete, so the old one can go.", oldBackupRowDetail(store.read(), null))
    }

    @Test
    fun turningDriveOffForgetsTheOldSet() {
        withOwner { v ->
            val m = restoredThenDriveOn(v)
            driveRan(m)
            m.turnDriveOff(deleteFromDrive = false)
            assertNull(m.state.drive)
            assertNull(store.read().oldDriveSet, "turned off: the old set is never removed afterwards")
        }
        sets.forget() // the next owner starts its own set
        withOwner { v ->
            // With the folder also on, the state stays; turning Drive off and deleting its copy forgets the old set too.
            platform.picks += folderA
            val m = restoredThenDriveOn(v)
            m.turnFolderOn()
            driveRan(m)
            m.turnDriveOff(deleteFromDrive = true)
            assertEquals(true, store.read().drive?.deleting)
            assertNull(store.read().oldDriveSet)
            assertFalse(m.showOldBackupRow)
        }
    }

    // ---- P29.2: How often ----

    @Test
    fun howOftenOffersAfterChangesDailyWeeklyNever() {
        assertEquals(
            listOf(BackupInterval.AFTER_CHANGES, BackupInterval.DAILY, BackupInterval.WEEKLY, BackupInterval.NEVER),
            com.cairnlabs.core.ui.HOW_OFTEN_CHOICES,
        )
        assertEquals("After changes", intervalLabel(BackupInterval.AFTER_CHANGES))
        assertEquals("After changes", intervalChoiceLabel(BackupInterval.AFTER_CHANGES))
        assertEquals("Never (only when you tap Back up now)", intervalChoiceLabel(BackupInterval.NEVER))
        assertEquals("Monthly", intervalLabel(BackupInterval.MONTHLY), "a saved Monthly still shows")
    }

    @Test
    fun afterChangesKeepsADailyScheduledRunAndNeverNone() {
        assertEquals(1, BackupInterval.AFTER_CHANGES.scheduledDays)
        assertEquals(1, BackupInterval.DAILY.scheduledDays)
        assertEquals(7, BackupInterval.WEEKLY.scheduledDays)
        assertEquals(30, BackupInterval.MONTHLY.scheduledDays)
        assertNull(BackupInterval.NEVER.scheduledDays)
    }

    @Test
    fun afterChangesIsStoredAndReadBack() {
        val saved = AutoBackupState(interval = BackupInterval.AFTER_CHANGES, folder = FolderDestinationState("u", "B"))
        store.write(saved)
        assertEquals(saved, store.read())
        for (i in BackupInterval.entries) {
            store.write(saved.copy(interval = i))
            assertEquals(i, store.read().interval)
        }
    }

    @Test
    fun aSecondDestinationKeepsTheChosenInterval() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        assertEquals(BackupInterval.AFTER_CHANGES, m.state.interval)
        m.setInterval(BackupInterval.WEEKLY)
        driveOn(m)
        assertEquals(BackupInterval.WEEKLY, m.state.interval)
        assertEquals(BackupInterval.WEEKLY, store.read().interval)
    }

    /** P35.26: only for uploads after closing, only while the phone limits the app, and gone once it no longer does. */
    @Test
    fun theBatteryLineShowsOnlyWhileItHelps() = withOwner { v ->
        val m = model(v)
        platform.limited = true
        platform.picks += folderA
        m.turnFolderOn()
        m.refresh()
        assertEquals(BackupInterval.AFTER_CHANGES, m.state.interval)
        assertFalse(m.showsBatteryLine, "Drive is off")
        fun drive(state: DriveDestinationState?, interval: BackupInterval = BackupInterval.AFTER_CHANGES): Boolean {
            store.update { it.copy(drive = state, interval = interval) }
            m.refresh()
            return m.showsBatteryLine
        }
        assertTrue(drive(DriveDestinationState("a@b.c")))
        assertFalse(drive(DriveDestinationState("a@b.c"), BackupInterval.DAILY))
        assertFalse(drive(DriveDestinationState("a@b.c", deleting = true)))
        assertFalse(drive(DriveDestinationState("")))
        assertTrue(drive(DriveDestinationState("a@b.c")))
        m.openBatterySettings()
        assertEquals(1, platform.batterySettings)
        assertTrue(m.showsBatteryLine)
        platform.limited = false
        m.refresh()
        assertFalse(m.showsBatteryLine, "allowed meanwhile")
    }

    /** P35.26: the folder goes on with the set, but nothing waits for Drive any more. */
    @Test
    fun driveOffTakesTheOutboxThoughTheFolderStays() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        for (delete in listOf(false, true)) {
            store.update { it.copy(drive = DriveDestinationState("a@b.c")) }
            m.refresh()
            val set = com.cairnlabs.core.format.ObjectId.of(bundles.read()!!.setId)
            val box = com.cairnlabs.core.backup.set.Outbox(set, set, 3, 5, 7, 1, all = true, items = 1, sent = false, pieces = emptyList(), record = ByteArray(40))
            assertTrue(bundles.keepOutbox(box))
            m.turnDriveOff(deleteFromDrive = delete)
            assertNull(bundles.readOutbox(), "deleting: $delete")
            assertNotNull(bundles.read(), "the folder's set")
        }
    }

    @Test
    fun neverIsSavedAndScheduledLikeAnyOther() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        m.setInterval(BackupInterval.NEVER)
        assertEquals(BackupInterval.NEVER, store.read().interval)
        assertEquals(BackupInterval.NEVER, platform.scheduled.last(), "the platform cancels the scheduled runs for Never")
        assertNotNull(m.state.folder, "the destination stays")
    }

    @Test
    fun firstIntervalIsAfterChangesOnlyWithNothingOn() {
        assertEquals(BackupInterval.AFTER_CHANGES, firstInterval(AutoBackupState(interval = BackupInterval.NEVER)))
        val on = AutoBackupState(interval = BackupInterval.NEVER, folder = FolderDestinationState("u", "B"))
        assertEquals(BackupInterval.NEVER, firstInterval(on))
    }

    // ---- P29.3: Back up now shows that it started ----

    @Test
    fun backUpNowLines() {
        val ok = PhoneConditions(connected = true, unmetered = true, batteryLow = false)
        val mobile = ok.copy(unmetered = false)
        assertEquals("Starting…", backUpNowLine(DestinationKind.FOLDER, NowJob.NONE, ok, false))
        assertEquals("Starting…", backUpNowLine(DestinationKind.FOLDER, NowJob.WAITING, ok.copy(connected = false), false), "a folder needs no network")
        assertEquals("Checking what's new…", backUpNowLine(DestinationKind.FOLDER, NowJob.RUNNING, ok, false))
        assertEquals("Checking what's new…", backUpNowLine(DestinationKind.DRIVE, NowJob.RUNNING, ok, false))
        assertEquals("Waiting for a connection", backUpNowLine(DestinationKind.DRIVE, NowJob.WAITING, ok.copy(connected = false, unmetered = false), false))
        assertEquals("Waiting for Wi-Fi", backUpNowLine(DestinationKind.DRIVE, NowJob.WAITING, mobile, driveOnMobileData = false))
        assertEquals("Starting…", backUpNowLine(DestinationKind.DRIVE, NowJob.WAITING, mobile, driveOnMobileData = true))
        assertEquals("Waiting: the battery is low. Plug in the phone or open Cairn.", backUpNowLine(DestinationKind.DRIVE, NowJob.WAITING, ok.copy(batteryLow = true), false))
    }

    @Test
    fun backUpNowIsFollowedUntilItsRunEnds() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        assertFalse(m.backingUp)
        assertNull(m.requestedLine(DestinationKind.FOLDER))

        platform.jobs[DestinationKind.FOLDER] = NowJob.WAITING
        m.backUpNow()
        assertTrue(m.backingUp, "the button says so at once")
        assertEquals("Starting…", m.requestedLine(DestinationKind.FOLDER))
        assertNull(m.requestedLine(DestinationKind.DRIVE), "Drive is off")

        platform.jobs[DestinationKind.FOLDER] = NowJob.RUNNING
        m.refresh()
        assertEquals("Checking what's new…", m.requestedLine(DestinationKind.FOLDER))

        try {
            RunProgress.set(DestinationKind.FOLDER, 0, 1)
            m.refresh()
            assertNull(m.requestedLine(DestinationKind.FOLDER), "a copying run shows its count instead")
            assertTrue(m.backingUp)
        } finally {
            RunProgress.clear(DestinationKind.FOLDER)
        }

        // The job is gone and the run recorded an attempt after the tap: it has ended.
        platform.jobs.remove(DestinationKind.FOLDER)
        store.update { it.copy(folder = it.folder!!.copy(lastAttemptAt = platform.clock)) }
        m.refresh()
        assertFalse(m.backingUp)
        assertNull(m.requestedLine(DestinationKind.FOLDER))
    }

    @Test
    fun aRunThatRecordsNothingEndsAfterAFewSeconds() = withOwner { v ->
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        m.backUpNow()
        m.refresh()
        assertTrue(m.backingUp, "a job just queued may not be listed yet")
        platform.clock += 10_000
        m.refresh()
        assertFalse(m.backingUp)
    }

    @Test
    fun aDriveRunWaitingForWiFiSaysSo() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        platform.jobs[DestinationKind.DRIVE] = NowJob.WAITING
        platform.phone = PhoneConditions(connected = true, unmetered = false, batteryLow = false)
        m.backUpNow()
        m.refresh()
        assertEquals("Waiting for Wi-Fi", m.requestedLine(DestinationKind.DRIVE))
        platform.clock += 60_000
        m.refresh()
        assertTrue(m.backingUp, "a waiting job keeps the page following it")
        m.forgetRequests()
        assertFalse(m.backingUp)
    }

    /** P36.18: seen on the S25 at 7 %: nobody had asked for a run, and the page did not say why nothing went. */
    @Test
    fun whyDriveWaitsIsSaidAlsoWhenNobodyAsked() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        store.update { it.copy(drive = it.drive!!.copy(lastSuccessAt = 0, itemsThere = 0)) }
        platform.phone = PhoneConditions(connected = true, unmetered = false, batteryLow = true)
        m.forgetRequests()
        m.refresh()
        assertFalse(m.backingUp)
        val low = "Waiting: the battery is low. Plug in the phone or open Cairn."
        assertEquals(DriveStanding(DriveCount(0, 1), reason = low), m.driveStanding)
        assertTrue(m.rowDetail(platform.clock).endsWith("Not backed up yet. $low"), m.rowDetail(platform.clock))
        platform.phone = platform.phone.copy(batteryLow = false)
        m.refresh()
        assertEquals("Waiting for Wi-Fi", m.driveStanding.reason)
        try {
            RunProgress.set(DestinationKind.DRIVE, 0, 1)
            m.refresh()
            assertNull(m.driveStanding.reason, "it moves")
        } finally {
            RunProgress.clear(DestinationKind.DRIVE)
        }
        store.update { it.copy(drive = it.drive!!.copy(lastSuccessAt = platform.clock, itemsThere = 1)) }
        m.refresh()
        assertEquals(DriveStanding(DriveCount(1, 1)), m.driveStanding, "nothing is left, so nothing waits")
    }

    /** Copies being made is a run too: it says how many photos are ready, and no reason. */
    @Test
    fun photosBeingMadeReadyAreShown() = withOwner { v ->
        val m = model(v)
        platform.holdSync = true
        platform.authorizeAnswers += account
        m.turnDriveOn()
        m.confirmDriveNotice()
        m.chooseQuality(PhotoQuality.SAVER)
        assertNotNull(platform.endSync)()
        RunProgress.whileGettingReady {
            m.refresh()
            assertEquals(PhotosForDrive(1, 1, phoneFull = false), m.driveStanding.ready)
            assertNull(m.driveStanding.reason)
            assertNull(m.requestedLine(DestinationKind.DRIVE))
            assertEquals("Getting photos ready: 0 of 1", driveStatusLine(m.state.drive!!, platform.clock, null, m.driveStanding))
        }
    }

    // ---- P35.14: one vault, one set on Drive ------------------------------------------------

    private val liveSet = com.cairnlabs.core.format.ObjectId.of(ByteArray(16) { (it + 50).toByte() })

    /** The vault takes its place in [set], as a sync or a join does; nothing is read or written there. */
    private fun syncsWith(v: UnlockedVaultV2, set: com.cairnlabs.core.format.ObjectId) = v.attachToSet(
        object : com.cairnlabs.core.sync.SyncStore {
            override fun list(): Map<String, Long> = emptyMap()
            override fun read(name: String): ByteArray = error("not read")
            override fun readRange(name: String, from: Long, toInclusive: Long): ByteArray = error("not read")
            override fun write(name: String, bytes: ByteArray) = error("not written")
            override fun upload(name: String, source: com.cairnlabs.core.io.RandomAccessSource) = error("not written")
            override fun delete(name: String) = error("not written")
        },
        set, { now },
    )

    @Test
    fun turningDriveOffAndOnKeepsTheSetTheVaultSyncsWith() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        syncsWith(v, com.cairnlabs.core.format.ObjectId.of(bundles.read()!!.setId))
        val hex = setIdHex()
        m.turnDriveOff(deleteFromDrive = false)
        assertNull(bundles.read())

        driveOn(m)

        assertEquals(hex, setIdHex(), "a second set would split the backup in two")
        assertEquals(hex, v.activeSync!!.setId.toHex())
    }

    @Test
    fun aVaultThatNeverSyncedStillGetsANewSetEachTime() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        val first = setIdHex()
        m.turnDriveOff(deleteFromDrive = false)
        driveOn(m)
        assertFalse(first == setIdHex())
    }

    @Test
    fun aJoinedPhoneDeletesTheSetItSyncsWith() = withOwner { v ->
        syncsWith(v, liveSet)
        store.update { it.copy(drive = DriveDestinationState(account)) }
        val m = model(v)
        assertNull(bundles.read(), "a joined phone has no bundle")

        m.turnDriveOff(deleteFromDrive = true)

        assertTrue(m.state.drive!!.deleting)
        assertEquals(liveSet.toHex(), m.state.drive!!.deletingSetHex)
        assertNull(m.message)
    }

    @Test
    fun aJoinedPhonesOwnSetIsThisVaultsBackup() = withOwner { v ->
        syncsWith(v, liveSet)
        store.update { it.copy(drive = DriveDestinationState(account)) }
        val deleted = mutableListOf<String>()
        val other = "0f".repeat(16)
        platform.backups = object : com.cairnlabs.core.backup.drive.DriveBackupsAccess {
            override fun list() = listOf(liveSet.toHex(), other).map { com.cairnlabs.core.backup.drive.DriveSetSummary(it, "id", 1, 1) }
            override fun delete(hex: String) { deleted += hex }
        }
        val page = assertNotNull(model(v).driveBackups())
        page.load()
        assertEquals(
            listOf(com.cairnlabs.core.backup.drive.DriveBackupKind.THIS_VAULT, com.cairnlabs.core.backup.drive.DriveBackupKind.OTHER),
            page.rows.map { it.kind },
        )
        page.deleteAllOthers()
        assertEquals(listOf(other), deleted)
    }

    @Test
    fun aPhoneThatSyncsIsRefusedTheFolderWithDriveOnOrOff() = withOwner { v ->
        syncsWith(v, liveSet)
        store.update { it.copy(drive = DriveDestinationState(account)) }
        val m = model(v)
        platform.picks += folderA
        m.turnFolderOn()
        assertNull(m.state.folder)
        assertNotNull(m.message)
        m.turnDriveOff(deleteFromDrive = false)
        platform.picks += folderA
        m.turnFolderOn()
        assertNull(m.state.folder)
    }

    @Test
    fun turningDriveOnAgainSyncsBeforeTheUploadJob() = withOwner { v ->
        syncsWith(v, liveSet)
        val m = model(v)
        platform.holdSync = true
        driveOn(m)
        assertNotNull(m.state.drive)
        assertFalse(m.busy)
        assertTrue(platform.ranNow.isEmpty(), "the job waits for the sync")
        assertNotNull(platform.endSync)()
        assertEquals(listOf(DestinationKind.DRIVE), platform.ranNow)
    }

    @Test
    fun aDecoyShowsNothingOfAJoinedPhonesDelete() {
        withDecoyOn(
            owner = { v ->
                syncsWith(v, liveSet)
                store.update { it.copy(drive = DriveDestinationState(account)) }
                model(v).turnDriveOff(deleteFromDrive = true)
                assertTrue(store.read().drive!!.deleting)
            },
            decoy = ::endsOffAndTouchesNothing,
        )
    }

    /** P35.16: Drive off and on on a phone that synced starts the bundle under the set's own id, so the folder stays refused. */
    @Test
    fun aBundleStartedUnderASharedIdRefusesTheFolder() = withOwner { v ->
        syncsWith(v, liveSet)
        val m = model(v)
        driveOn(m)
        assertTrue(sets.owns(v) && store.read().sharesSet)
        m.setInterval(BackupInterval.DAILY)
        m.setDriveOnMobileData(true)
        addPhoto(v, 2)
        m.backUpNow()
        m.refresh()
        assertTrue(store.read().sharesSet)

        platform.picks += folderA
        m.turnFolderOn()
        assertNull(m.state.folder)
        assertEquals(listOf(folderA.treeUri), platform.released)
        assertEquals("Folder backup isn't available yet on a phone that shares its Google Drive backup with other phones.", m.message)

        m.turnDriveOff(deleteFromDrive = true)
        assertTrue(store.read().sharesSet)
        store.update { it.copy(drive = null) } // the run that deleted the copy
        m.refresh()
        assertFalse(store.read().sharesSet, "gone with the file")
    }

    @Test
    fun aJoinedPhonesDeleteMarksTheSetAsShared() = withOwner { v ->
        syncsWith(v, liveSet)
        store.update { it.copy(drive = DriveDestinationState(account)) }
        model(v).turnDriveOff(deleteFromDrive = true)
        assertTrue(store.read().sharesSet)
    }

    /** The phone that made the set and never turned Drive off keeps its folder backup, and may turn it on. */
    @Test
    fun theOriginalPhoneKeepsItsFolder() = withOwner { v ->
        val m = model(v)
        driveOn(m)
        syncsWith(v, com.cairnlabs.core.format.ObjectId.of(bundles.read()!!.setId))
        platform.picks += folderA
        m.turnFolderOn()
        assertEquals(folderA.treeUri, m.state.folder?.treeUri)
        m.turnDriveOff(deleteFromDrive = false)
        driveOn(m)
        assertEquals(folderA.treeUri, m.state.folder?.treeUri)
        assertFalse(store.read().sharesSet)
        platform.picks += folderB
        m.chooseFolderAgain()
        assertEquals(folderB.treeUri, m.state.folder?.treeUri)
    }

    @Test
    fun aBackupSplitBeforeTheFixMovesToTheSetTheVaultSyncsWith() = withOwner { v ->
        val m = model(v)
        driveOn(m) // its bundle is in a set of its own
        syncsWith(v, liveSet)
        m.backUpNow()
        assertEquals(liveSet.toHex(), setIdHex())
        assertTrue(sets.owns(v))
        assertNull(sets.sealNow(v), "once")
    }
}
