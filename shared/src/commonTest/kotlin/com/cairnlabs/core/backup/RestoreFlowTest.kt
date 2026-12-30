package com.cairnlabs.core.backup

import com.cairnlabs.core.crypto.Argon2idCalibration
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.FakeHardwareSecret
import com.cairnlabs.core.backup.set.BackupDestination
import com.cairnlabs.core.backup.set.BackupSetCopier
import com.cairnlabs.core.backup.set.BackupSetSource
import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.FolderHeadSwap
import com.cairnlabs.core.backup.set.FolderOps
import com.cairnlabs.core.backup.set.FolderSetSource
import com.cairnlabs.core.backup.set.SealedBundle
import com.cairnlabs.core.backup.set.SetStatus
import com.cairnlabs.core.engine.upgrade.RestoreResultV2
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.format.v2.BackupSetV1
import com.cairnlabs.core.io.RandomAccessSource
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.AppVaults.content
import com.cairnlabs.core.engine.v2.AppVaults.photo
import com.cairnlabs.core.engine.v2.AppVaults.readAll
import com.cairnlabs.core.engine.v2.AppVaults.source
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.exportBackup
import com.cairnlabs.core.format.BackupFormat
import com.cairnlabs.core.format.BackupHeader
import com.cairnlabs.core.format.BackupWriter
import com.cairnlabs.core.format.v2.DeviceRecordV1
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.VaultHeader
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.session.Housekeeping
import com.cairnlabs.core.setup.SetupPlatform
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import com.cairnlabs.core.sync.SyncNames
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P10.2: restore from a backup on first run, driven end to end with a fake
 * picked file and in-memory file systems (docs/OVERNIGHT_PLAN.md decisions 5
 * to 7). The engine underneath is the real one.
 */
class RestoreFlowTest {

    /** The new phone: no vault yet. */
    private lateinit var fs: MemoryFileSystem

    /** Its `noBackupFilesDir`, where a copied backup goes. */
    private lateinit var temp: MemoryFileSystem

    private val platform = FakePlatform()
    private val restored = mutableListOf<RestoreResultV2>()
    private var alreadyExists = 0
    private val handedOut = mutableListOf<SecretBytes>()
    private var nextPick: PickedBackup? = null
    private var nextSet: PickedSet? = null
    private var picks = 0

    private val newPin = "83920571".encodeToByteArray()
    private val contents = listOf(content(150_000), content(10, seed = 2), content(0))

    private lateinit var originalFs: MemoryFileSystem
    /** The original vault's items: a v1 vault, so its backup is a v1 backup, which restores as v2 (P14.7). */
    private lateinit var items: List<com.cairnlabs.core.format.ManifestItem>
    private lateinit var backup: ByteArray

    private class FakePlatform : SetupPlatform {
        var screenLock = true
        var settingsOpened = 0
        var busy = 0
        val hardware = FakeHardwareSecret(ByteArray(32) { 42 })

        override fun isScreenLockSet() = screenLock
        override fun openScreenLockSettings() { settingsOpened++ }
        override fun isScreenReaderOn() = false
        override fun hardwareSecret(): HardwareSecret {
            if (busy > 0) {
                busy--
                throw HardwareSecretTemporarilyUnavailableException()
            }
            return hardware
        }
    }

    /** A picked file in memory. [seekable] false is a provider that streams through a pipe. */
    private class FakePicked(
        private val bytes: ByteArray,
        private val seekable: Boolean = true,
        private val saysSize: Boolean = true,
        private val streamFailsAt: Int = -1,
    ) : PickedBackup {
        var streamsOpened = 0
        var sourcesClosed = 0

        override val size: Long get() = if (saysSize) bytes.size.toLong() else -1

        override fun openRandomAccess(): FileSource? {
            if (!seekable) return null
            val memory = MemorySource(bytes)
            return object : FileSource {
                override val size: Long get() = memory.size
                override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) = memory.readFully(position, into, offset, length)
                override fun close() { sourcesClosed++ }
            }
        }

        override fun openStream(): BackupStream {
            streamsOpened++
            var at = 0
            return object : BackupStream {
                override fun read(into: ByteArray): Int {
                    if (streamFailsAt in 0..at) throw IllegalStateException("the connection dropped")
                    if (at >= bytes.size) return -1
                    val n = minOf(into.size, bytes.size - at, 10_000) // uneven reads, as a network stream gives
                    bytes.copyInto(into, 0, at, at + n)
                    at += n
                    return n
                }

                override fun close() {}
            }
        }
    }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        fs = MemoryFileSystem()
        temp = MemoryFileSystem()
        originalFs = MemoryFileSystem()
        val sink = MemorySink()
        items = com.cairnlabs.core.engine.TestVaults.create(originalFs).use { vault ->
            val v1Photo = com.cairnlabs.core.engine.TestVaults.photo()
            val added = listOf(
                vault.addItem(v1Photo, source(contents[0]), content(3_000, seed = 7)),
                vault.addItem(v1Photo, source(contents[1]), null),
                vault.addItem(v1Photo, source(contents[2]), content(5)),
            )
            vault.exportBackup(sink, createdAt = 1)
            added
        }
        backup = sink.toByteArray()
        nextPick = FakePicked(backup)
    }

    private fun flow(
        startTrial: (Long?) -> Unit = {},
        shortcutControl: com.cairnlabs.core.protection.CameraWhileLockedControl? = null,
    ) = RestoreFlow(
        store = VaultStoreV2(fs),
        kindStore = UnlockKindStore(fs),
        platform = platform,
        temp = temp,
        pickFolder = { onResult ->
            picks++
            onResult(nextSet)
        },
        pickFile = { onResult ->
            picks++
            onResult(nextPick)
        },
        worker = { it() },
        main = { it() },
        calibrate = { Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true) },
        onRestored = { restored += it },
        onAlreadyExists = { alreadyExists++ },
        startTrial = startTrial,
        shortcutControl = shortcutControl,
    ).also { it.start() }

    private fun words(): List<String> = AppVaults.phrase().use { it.words() }
    private fun wrongWords(): List<String> = AppVaults.wrongPhrase().use { it.words() }
    private fun secret(bytes: ByteArray) = SecretBytes.of(bytes).also { handedOut += it }

    /** The phrase, then a new PIN entered twice. */
    private fun throughNewPin(f: RestoreFlow, phrase: List<String> = words()) {
        if (f.step == RestoreStep.OTHER_PHONES) f.chooseReplaceOthers(true)
        f.phraseEntered(phrase)
        assertEquals(RestoreStep.ENTER, f.step)
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        assertEquals(RestoreStep.CONFIRM, f.step)
        f.confirmed(secret(newPin))
    }

    private fun copyFolder(): List<String> = temp.list("restore")

    /** Flips one byte deep inside the container [file] wherever it sits in the backup. */
    private fun corrupt(file: ByteArray): ByteArray {
        val probe = file.copyOfRange(0, 128)
        val at = (0..backup.size - probe.size).first { i -> probe.indices.all { backup[i + it] == probe[it] } }
        return backup.copyOf().also { it[at + 200] = (it[at + 200].toInt() xor 1).toByte() }
    }

    private fun damagedBackup() = corrupt(originalFs.readBytes("vault/files/${items[0].id.toHex()}.blob"))

    // ---- A restore ---------------------------------------------------------------------

    @Test
    fun aBackupIsRestoredWithTheOldPhraseAndANewPin() {
        val f = flow()
        f.chooseFile()
        assertEquals(RestoreStep.PHRASE, f.step, "the file is picked before anything is typed")
        throughNewPin(f)

        val result = restored.single()
        assertTrue(result.skippedItems.isEmpty())
        assertEquals(3, f.totalItems)
        assertEquals(3, f.restoredItems)
        result.vault.use { vault ->
            assertEquals(items.map { it.id }, vault.manifest.items.map { it.id })
            for ((i, item) in vault.manifest.items.withIndex()) assertContentEquals(contents[i], readAll(vault, item))
        }
        VaultStoreV2(fs).unlock(newPin, platform.hardware).lock()
        assertEquals(UnlockKind.PIN, UnlockKindStore(fs).read(), "the unlock screen will show the PIN pad")
        assertTrue(handedOut.all { it.isClosed }, "the PIN entries are wiped")
        assertEquals(1, (nextPick as FakePicked).sourcesClosed, "the picked file is closed")
        assertTrue(copyFolder().isEmpty(), "no copy was needed")
        assertEquals(0, alreadyExists)
    }

    private class Switch : com.cairnlabs.core.protection.CameraWhileLockedControl {
        var on = false
        override fun isOn() = on
        override fun set(on: Boolean): Boolean {
            this.on = on
            return true
        }
    }

    /** P12.2 (Owner 2026-12-08): a restored vault has "Capture while locked" on. */
    @Test
    fun aRestoredVaultHasCaptureWhileLockedOn() {
        val switch = Switch()
        val f = flow(shortcutControl = switch)
        f.chooseFile()
        f.phraseEntered(words())
        assertFalse(switch.on, "not before the vault exists")
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        f.confirmed(secret(newPin))
        restored.single().vault.close()
        assertTrue(switch.on)
    }

    @Test
    fun aVaultFoundAlreadyThereGetsTheSwitchBack() {
        // Review: the flow turned it off as it was made (P23.9); the vault already there is left as a new one is.
        AppVaults.create(fs).lock()
        val switch = Switch()
        val f = flow(shortcutControl = switch)
        f.chooseFile()
        throughNewPin(f)
        assertEquals(1, alreadyExists)
        assertTrue(switch.on)
    }

    @Test
    fun aWrongPhraseIsRefusedAtTheWordsAndTheRightOneThenWorks() {
        // P21.30: refused at the words, before a new PIN is asked for.
        val f = flow()
        f.chooseFile()
        f.phraseEntered(wrongWords())
        assertEquals(RestoreStep.PHRASE, f.step)
        assertEquals(RestoreError.WRONG_PHRASE, f.error)
        assertFalse(f.checking)
        assertTrue(restored.isEmpty())
        assertFalse(VaultStoreV2(fs).exists(), "nothing was written")
        assertTrue(temp.allFiles().isEmpty(), "nothing was written")

        throughNewPin(f)
        restored.single().vault.lock()
        assertEquals(1, picks, "the file did not have to be picked again")
    }

    @Test
    fun wordsThatAreNotAPhraseAreRefusedAtOnce() {
        val f = flow()
        f.chooseFile()
        f.phraseEntered(List(12) { "abandon" })
        assertEquals(RestoreStep.PHRASE, f.step)
        assertEquals(RestoreError.INVALID_PHRASE, f.error)
    }

    @Test
    fun aFileThatIsNotABackupIsRefusedBeforeAnythingIsTyped() {
        nextPick = FakePicked(ByteArray(5_000) { 0x41 })
        val f = flow()
        f.chooseFile()
        assertEquals(RestoreStep.START, f.step)
        assertEquals(RestoreError.NOT_A_BACKUP, f.error)
        assertEquals(1, (nextPick as FakePicked).sourcesClosed)

        nextPick = FakePicked(backup)
        f.chooseFile()
        assertEquals(RestoreStep.PHRASE, f.step)
        assertNull(f.error)
    }

    @Test
    fun cancellingThePickerStaysAtTheStart() {
        nextPick = null
        val f = flow()
        f.chooseFile()
        assertEquals(RestoreStep.START, f.step)
        assertNull(f.error)
    }

    @Test
    fun withoutAScreenLockThePickerDoesNotOpen() {
        platform.screenLock = false
        val f = flow()
        f.chooseFile()
        assertEquals(RestoreStep.NEEDS_SCREEN_LOCK, f.step)
        assertEquals(0, picks)
        f.openScreenLockSettings()
        assertEquals(1, platform.settingsOpened)
        platform.screenLock = true
        f.chooseFile()
        assertEquals(RestoreStep.PHRASE, f.step)
    }

    // ---- An incomplete or damaged backup -------------------------------------------------

    @Test
    fun anIncompleteBackupAsksAndDecliningWritesNothing() {
        nextPick = FakePicked(damagedBackup())
        val f = flow()
        f.chooseFile()
        throughNewPin(f)

        assertEquals(RestoreStep.CONSENT, f.step)
        assertFalse(f.fileVerified, "the file failed its own check")
        assertTrue(restored.isEmpty())
        assertFalse(VaultStoreV2(fs).exists(), "refused before writing anything")

        f.dispose() // Cancel
        assertFalse(VaultStoreV2(fs).exists())
        assertTrue(handedOut.all { it.isClosed })
        assertEquals(1, (nextPick as FakePicked).sourcesClosed)
    }

    @Test
    fun aBackupMissingAnItemSaysHowManyBeforeAsking() {
        // The backup the export would write, but leaving out item 1's blob and item 0's thumbnail.
        val header = VaultHeader.decode(originalFs.readBytes("vault/vault.hdr"))
        val sink = MemorySink()
        val writer = BackupWriter(
            sink,
            BackupHeader(header.vaultId, 1, header.recoverySalt, header.recoveryParameters.opsLimit, header.recoveryParameters.memLimit, 0),
            header.slotTable.copyOfRange(128, 256),
            originalFs.readBytes("vault/manifest"),
        )
        for (item in items) {
            if (item != items[1]) {
                writer.writeSection(BackupFormat.TYPE_BLOB, item.id, MemorySource(originalFs.readBytes("vault/files/${item.id.toHex()}.blob")))
            }
            val thumb = item.thumbId
            if (thumb != null && item != items[0]) {
                writer.writeSection(BackupFormat.TYPE_THUMBNAIL, thumb, MemorySource(originalFs.readBytes("vault/thumbs/${thumb.toHex()}.thumb")))
            }
        }
        writer.finish()
        nextPick = FakePicked(sink.toByteArray())

        val f = flow()
        f.chooseFile()
        throughNewPin(f)
        assertEquals(RestoreStep.CONSENT, f.step)
        assertTrue(f.fileVerified, "the file is whole; it just does not hold everything")
        assertEquals(1, f.unreadableItems)
        assertEquals(1, f.missingThumbnails)
        assertFalse(VaultStoreV2(fs).exists())

        f.agreeToPartial()
        val result = restored.single()
        assertEquals(listOf(items[1].id), result.skippedItems)
        assertEquals(listOf(items[0].id), result.itemsWithoutThumbnail)
        result.vault.lock()
    }

    @Test
    fun agreeingRestoresTheRestAndSaysWhatWasLeftOut() {
        nextPick = FakePicked(damagedBackup())
        val f = flow()
        f.chooseFile()
        throughNewPin(f)
        f.agreeToPartial()

        val result = restored.single()
        assertEquals(listOf(items[0].id), result.skippedItems)
        result.vault.use { vault ->
            assertEquals(listOf(items[1].id, items[2].id), vault.manifest.items.map { it.id })
            assertContentEquals(contents[1], readAll(vault, vault.manifest.items[0]))
        }
        assertTrue(handedOut.all { it.isClosed })
    }

    /** P14.7: a v2 backup, as the app now writes, restores through the same screen. */
    @Test
    fun aV2BackupIsRestoredToo() {
        val v2fs = MemoryFileSystem()
        val sink = MemorySink()
        val ids = AppVaults.create(v2fs).use { v ->
            val a = v.addItem(photo(), source(contents[0]), content(3_000, seed = 7))
            v.exportBackup(sink, createdAt = 1)
            listOf(a.id)
        }
        nextPick = FakePicked(sink.toByteArray())
        val f = flow()
        f.chooseFile()
        throughNewPin(f)
        val result = restored.single()
        result.vault.use { vault ->
            assertEquals(ids, vault.manifest.items.map { it.id })
            assertContentEquals(contents[0], readAll(vault, vault.manifest.items[0]))
        }
    }

    // ---- A provider that streams through a pipe ------------------------------------------

    @Test
    fun aPipeProviderIsCopiedToThePhoneFirstAndTheCopyDeletedAfterTheRestore() {
        val picked = FakePicked(backup, seekable = false)
        nextPick = picked
        val f = flow()
        f.chooseFile()
        assertEquals(RestoreStep.OFFER_COPY, f.step, "it asks first")
        assertEquals(0, picked.streamsOpened)
        assertTrue(copyFolder().isEmpty())

        f.copyToPhone()
        assertEquals(RestoreStep.PHRASE, f.step)
        assertEquals(1f, f.copyProgress)
        assertContentEquals(backup, temp.readBytes(RestoreFlow.COPY_PATH), "the copy is the encrypted backup, byte for byte")

        throughNewPin(f)
        val result = restored.single()
        result.vault.use { vault -> assertContentEquals(contents[0], readAll(vault, vault.manifest.items[0])) }
        assertTrue(copyFolder().isEmpty(), "deleted after the restore")
    }

    @Test
    fun theCopyIsDeletedWhenTheRestoreFailsAndTheScreenIsLeft() {
        nextPick = FakePicked(backup, seekable = false)
        val f = flow()
        f.chooseFile()
        f.copyToPhone()
        f.phraseEntered(wrongWords()) // refused at the words, from the copy (P21.30)
        assertEquals(RestoreStep.PHRASE, f.step)
        assertEquals(RestoreError.WRONG_PHRASE, f.error)
        assertEquals(listOf("backup.vault"), copyFolder(), "kept for another try at the phrase")

        fs.usable = 1_000 // and the next try has no room for the vault
        throughNewPin(f)
        assertEquals(RestoreStep.FAILED, f.step)
        assertEquals(RestoreError.NO_SPACE, f.error)
        assertTrue(f.neededBytes > f.availableBytes)

        f.dispose()
        assertTrue(copyFolder().isEmpty(), "deleted although the restore never worked")
        assertFalse(VaultStoreV2(fs).exists())
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun tooLittleSpaceForTheCopyIsSaidBeforeAnythingIsCopied() {
        val picked = FakePicked(backup, seekable = false)
        nextPick = picked
        temp.usable = 2L * backup.size + RestoreFlow.COPY_MARGIN - 1 // one byte short of the copy plus the vault
        val f = flow()
        f.chooseFile()
        f.copyToPhone()
        assertEquals(RestoreStep.START, f.step)
        assertEquals(RestoreError.NO_SPACE_FOR_COPY, f.error)
        assertEquals(0, picked.streamsOpened, "nothing was read")
        assertTrue(copyFolder().isEmpty())

        temp.usable = Long.MAX_VALUE
        f.chooseFile()
        f.copyToPhone()
        assertEquals(RestoreStep.PHRASE, f.step)
    }

    @Test
    fun aProviderThatDoesNotSayTheSizeIsCopiedAndCheckedAfterwards() {
        nextPick = FakePicked(backup, seekable = false, saysSize = false)
        val f = flow()
        f.chooseFile()
        f.copyToPhone()
        assertEquals(RestoreStep.PHRASE, f.step)
        assertEquals(-1f, f.copyProgress, "no figure to show progress against")
        assertContentEquals(backup, temp.readBytes(RestoreFlow.COPY_PATH))

        f.dispose()
        nextPick = FakePicked(backup, seekable = false, saysSize = false)
        temp.usable = RestoreFlow.COPY_MARGIN + backup.size - 1 // the vault would not fit beside the copy
        val g = flow()
        g.chooseFile()
        g.copyToPhone()
        assertEquals(RestoreError.NO_SPACE_FOR_COPY, g.error)
        assertTrue(copyFolder().isEmpty())
    }

    @Test
    fun aCopyThatFailsPartWayLeavesNothingBehind() {
        nextPick = FakePicked(backup, seekable = false, streamFailsAt = 30_000)
        val f = flow()
        f.chooseFile()
        f.copyToPhone()
        assertEquals(RestoreStep.START, f.step)
        assertEquals(RestoreError.COPY_FAILED, f.error)
        assertTrue(copyFolder().isEmpty())
    }

    @Test
    fun aCopiedFileThatIsNotABackupIsDeletedAndRefused() {
        nextPick = FakePicked(ByteArray(40_000) { 0x41 }, seekable = false)
        val f = flow()
        f.chooseFile()
        f.copyToPhone()
        assertEquals(RestoreError.NOT_A_BACKUP, f.error)
        assertTrue(copyFolder().isEmpty())
    }

    @Test
    fun decliningTheCopyGoesBackToChooseAnotherFile() {
        nextPick = FakePicked(backup, seekable = false)
        val f = flow()
        f.chooseFile()
        f.declineCopy()
        assertEquals(RestoreStep.START, f.step)
        assertTrue(copyFolder().isEmpty())
    }

    @Test
    fun aCopyLeftByAKilledAppIsSweptAtLaunch() {
        temp.createDirectories("restore")
        temp.writeDurably(RestoreFlow.COPY_PATH, backup)
        Housekeeping(fs, temp).atLaunch()
        assertTrue(copyFolder().isEmpty())
    }

    // ---- Secrets, failures and an existing vault -----------------------------------------

    @Test
    fun leavingTheAppBeforeTheRestoreWipesWhatWasTypedAndKeepsTheFile() {
        val f = flow()
        f.chooseFile()
        f.phraseEntered(words())
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        f.onBackground()
        assertEquals(RestoreStep.PHRASE, f.step)
        assertTrue(handedOut.all { it.isClosed })
        throughNewPin(f)
        restored.single().vault.lock()
        assertEquals(1, picks)
    }

    @Test
    fun leavingTheAppWithNothingTypedChangesNothing() {
        val f = flow()
        f.onBackground()
        assertEquals(RestoreStep.START, f.step)
        f.chooseFile()
        f.onBackground()
        assertEquals(RestoreStep.PHRASE, f.step)
    }

    @Test
    fun backGoesAStepBackAndLeavesFromTheStartAndTheWords() {
        val f = flow()
        assertFalse(f.back(), "the start: Back leaves the restore")
        f.chooseFile()
        assertFalse(f.back(), "the words: Back is Cancel")
        f.phraseEntered(words())
        assertTrue(f.back())
        assertEquals(RestoreStep.PHRASE, f.step)
        f.phraseEntered(words())
        assertEquals(RestoreStep.ENTER, f.step, "P27.2: the PIN pad comes first")
        assertTrue(f.back())
        assertEquals(RestoreStep.PHRASE, f.step)
        f.phraseEntered(words())
        f.entered(secret("111111".encodeToByteArray()))
        assertEquals(RestoreStep.WARNINGS, f.step)
        assertTrue(f.back())
        assertEquals(RestoreStep.ENTER, f.step)
        f.entered(secret(newPin))
        assertTrue(f.back())
        assertEquals(RestoreStep.ENTER, f.step)
        assertTrue(handedOut.all { it.isClosed })
        assertTrue(restored.isEmpty())
        assertEquals(1, picks, "the picked file is kept")
    }

    @Test
    fun p27StartsOnThePinPadAndTheRepeatContinuesAtTheFirstLength() {
        val f = flow()
        f.chooseFile()
        f.phraseEntered(words())
        assertEquals(RestoreStep.ENTER, f.step)
        assertEquals(UnlockKind.PIN, f.choice.kind)
        assertNull(f.repeatContinuesAt)
        f.entered(secret(newPin))
        assertEquals(newPin.size, f.repeatContinuesAt)
        f.startOver()
        assertEquals(RestoreStep.ENTER, f.step, "start over lands on the PIN pad again")
        assertFalse(f.choice.hasFirst)
        f.dispose()
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun aBusyKeystoreCanBeRetriedWithNothingRetyped() {
        platform.busy = 1
        val f = flow()
        f.chooseFile()
        throughNewPin(f)
        assertEquals(RestoreStep.FAILED, f.step)
        assertEquals(RestoreError.KEYSTORE_BUSY, f.error)
        assertTrue(f.canRetry)
        f.retry()
        restored.single().vault.lock()
    }

    @Test
    fun tooLittleSpaceForTheVaultSaysHowMuchAndWritesNothing() {
        fs.usable = 1_000
        val f = flow()
        f.chooseFile()
        throughNewPin(f)
        assertEquals(RestoreError.NO_SPACE, f.error)
        assertTrue(f.neededBytes > 150_000)
        assertEquals(1_000, f.availableBytes)
        assertFalse(VaultStoreV2(fs).exists())
        fs.usable = Long.MAX_VALUE
        f.retry()
        restored.single().vault.lock()
    }

    @Test
    fun aVaultThatAlreadyExistsIsNeverReplaced() {
        AppVaults.create(fs).lock()
        val before = fs.readBytes("vault/vault.hdr")
        val f = flow()
        f.chooseFile()
        throughNewPin(f)
        assertEquals(1, alreadyExists)
        assertTrue(restored.isEmpty())
        assertContentEquals(before, fs.readBytes("vault/vault.hdr"))
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun aSecondEntryThatDoesNotMatchIsNotARestore() {
        val f = flow()
        f.chooseFile()
        f.phraseEntered(words())
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        f.confirmed(secret("11112222".encodeToByteArray()))
        assertTrue(restored.isEmpty())
        assertFalse(VaultStoreV2(fs).exists())
        assertFailsWith<IllegalStateException> { f.agreeToPartial() }
    }

    // ---- The words checked before a new PIN (P21.30) ----------------------------------------

    @Test
    fun wordsTheCheckCannotBeSureOfStillReachTheRestoreWhichRefusesThem() {
        // The late path: Drive cannot be reached for the check, so the words go on; the restore then refuses them.
        DriveBackup()
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        f.chooseReplaceOthers(true)
        drive.offline = true
        f.phraseEntered(AppVaults.wrongPhrase().use { it.words() })
        drive.offline = false
        assertFalse(permit.isOpen, "the check closed the permit")
        assertEquals(RestoreStep.ENTER, f.step)
        f.choose(UnlockKind.PIN)
        f.entered(secret(newPin))
        f.confirmed(secret(newPin))
        assertEquals(RestoreStep.PHRASE, f.step)
        assertEquals(RestoreError.WRONG_PHRASE, f.error)
        assertTrue(handedOut.all { it.isClosed })
        assertTrue(restored.isEmpty())
        assertFalse(permit.isOpen)
    }

    @Test
    fun theDriveCheckOpensThePermitOnlyWhileItRuns() {
        DriveBackup()
        nextSignIn = ::connected
        val jobs = ArrayDeque<() -> Unit>()
        val f = RestoreFlow(
            store = VaultStoreV2(fs), kindStore = UnlockKindStore(fs), platform = platform, temp = temp,
            pickFile = { it(null) }, worker = { jobs.addLast(it) }, main = { it() },
            calibrate = { Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true) },
            onRestored = { restored += it }, onAlreadyExists = { }, permit = permit,
            connectDrive = { it(nextSignIn()) }, canRestoreFromDrive = true,
        ).also { it.start() }
        f.chooseDrive()
        jobs.runAll()
        assertEquals(RestoreStep.OTHER_PHONES, f.step)
        f.chooseReplaceOthers(true)
        drive.sent.clear()
        f.phraseEntered(AppVaults.wrongPhrase().use { it.words() })
        assertFalse(permit.isOpen, "not before the worker runs the check")
        assertTrue(drive.sent.isEmpty())
        jobs.runAll()
        assertTrue(drive.sent.isNotEmpty(), "the heads were downloaded through the gate, so the permit was open")
        assertFalse(permit.isOpen, "closed after")
        assertEquals(RestoreError.WRONG_PHRASE, f.error)
    }

    /** A flow whose worker runs only when told to, so the main thread can act while a check is under way. */
    private fun queuedFlow(jobs: ArrayDeque<() -> Unit>) = RestoreFlow(
        store = VaultStoreV2(fs), kindStore = UnlockKindStore(fs), platform = platform, temp = temp,
        pickFile = { onResult -> picks++; onResult(nextPick) },
        worker = { jobs.addLast(it) }, main = { it() },
        calibrate = { Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true) },
        onRestored = { restored += it }, onAlreadyExists = { alreadyExists++ },
    ).also { it.start() }

    private fun ArrayDeque<() -> Unit>.runAll() { while (isNotEmpty()) removeFirst()() }

    @Test
    fun theWordsAreCheckedOnTheWorkerAndASecondSubmitIsIgnored() {
        val jobs = ArrayDeque<() -> Unit>()
        val f = queuedFlow(jobs)
        f.chooseFile()
        jobs.runAll()
        assertEquals(RestoreStep.PHRASE, f.step)
        f.phraseEntered(wrongWords())
        assertTrue(f.checking)
        assertEquals(RestoreStep.PHRASE, f.step)
        f.phraseEntered(words()) // ignored
        assertEquals(1, jobs.size)
        jobs.runAll()
        assertFalse(f.checking)
        assertEquals(RestoreError.WRONG_PHRASE, f.error)
        f.phraseEntered(words())
        assertEquals(null, f.error, "a new submit clears the old error")
        jobs.runAll()
        assertEquals(RestoreStep.ENTER, f.step)
    }

    @Test
    fun aLateResultAfterCancelOrLeavingTheAppDoesNothing() {
        val jobs = ArrayDeque<() -> Unit>()
        val f = queuedFlow(jobs)
        f.chooseFile()
        jobs.runAll()
        f.phraseEntered(wrongWords())
        f.onBackground()
        assertFalse(f.checking)
        jobs.runAll()
        assertEquals(RestoreStep.PHRASE, f.step)
        assertEquals(null, f.error, "the late refusal is not shown")

        f.phraseEntered(words())
        f.onBackground()
        jobs.runAll()
        assertEquals(RestoreStep.PHRASE, f.step, "no next step with words the screen no longer holds")

        f.phraseEntered(words())
        assertFalse(f.back(), "the words: Back is Cancel")
        f.dispose()
        jobs.runAll()
        assertEquals(RestoreStep.PHRASE, f.step)
        assertTrue(restored.isEmpty())
    }

    // ---- Restore from a backup folder (P10.7h) ---------------------------------------------

    /** A set folder on [sets], made as the app makes one: `BackupSets.startSet`, copied by `BackupSetCopier`. */
    private inner class FolderBackup {
        val sets = MemoryFileSystem()
        val ids: List<com.cairnlabs.core.format.ObjectId>
        val folder: String
        val bundle: SealedBundle

        init {
            val vaultFs = MemoryFileSystem()
            bundle = TestVaultsV2.create(vaultFs).use { v ->
                for (i in contents.indices) {
                    v.addItem(TestVaultsV2.photo(1_700_000_000_000L + i), TestVaultsV2.source(contents[i]), TestVaultsV2.content(300, seed = 9 + i))
                }
                ids = v.manifest.items.map { it.id }
                BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v)
            }
            folder = "chosen/" + BackupSetV1.folderName(bundle.setId)
            fun openLocal(name: String): FileSource? =
                listOf("vault/files/$name", "vault/thumbs/$name").firstOrNull(vaultFs::exists)?.let(vaultFs::openRead)
            BackupSetCopier(::openLocal).copy(SetFolder(sets, folder), bundle, headGenerationThere = 0, stop = { false })
        }

        fun pickedSet(newest: Boolean = false, source: () -> BackupSetSource? = { FolderSetSource(sets, folder) }) = object : PickedSet {
            override val newestOfSeveral = newest
            override fun openSource(): BackupSetSource? = source()
        }

        /** The name of the [index]th blob piece the set holds. */
        fun blobName(index: Int): String = bundle.pieces.map { it.name }.filter { it.endsWith(".blob") }[index]
    }

    private class SetFolder(private val fs: MemoryFileSystem, private val dir: String) : BackupDestination {
        private fun path(name: String) = "$dir/$name"
        private val ops = object : FolderOps {
            override fun exists(name: String) = fs.exists(path(name))
            override fun open(name: String): FileSource = fs.openRead(path(name))
            override fun writeSynced(name: String, source: RandomAccessSource) = fs.writeDurably(path(name), bytesOf(source))
            override fun delete(name: String) = fs.delete(path(name))
            override fun rename(from: String, to: String) = fs.rename(path(from), path(to))
        }

        override fun list(): Set<String> {
            fs.createDirectories(dir)
            return fs.list(dir).toSet()
        }

        override fun put(name: String, piece: RandomAccessSource) {
            fs.writeDurably(path("$name.tmp"), bytesOf(piece))
            fs.rename(path("$name.tmp"), path(name))
        }

        override fun putHead(head: RandomAccessSource) = FolderHeadSwap.replace(ops, head)
        override fun delete(name: String) = fs.delete(path(name))
        private fun bytesOf(source: RandomAccessSource) = ByteArray(source.size.toInt()).also { source.readFully(0, it, 0, it.size) }
    }

    @Test
    fun aFolderRestoreEndsWithTheVault() {
        val backup = FolderBackup()
        nextSet = backup.pickedSet()
        val f = flow()
        f.chooseFolder()
        assertEquals(RestoreStep.PHRASE, f.step, "the folder is picked before anything is typed")
        throughNewPin(f)

        val result = restored.single()
        assertTrue(result.skippedItems.isEmpty())
        assertTrue(result.itemsWithoutThumbnail.isEmpty())
        result.vault.use { vault ->
            assertEquals(backup.ids, vault.manifest.items.map { it.id })
            for ((i, item) in vault.manifest.items.withIndex()) assertContentEquals(contents[i], readAll(vault, item))
        }
        VaultStoreV2(fs).unlock(newPin, platform.hardware).lock()
        assertEquals(UnlockKind.PIN, UnlockKindStore(fs).read())
        assertTrue(handedOut.all { it.isClosed })
        assertEquals(0, alreadyExists)
    }

    @Test
    fun aFolderWithNoBackupIsRefused() {
        val f = flow()
        nextSet = object : PickedSet {
            override val newestOfSeveral = false
            override fun openSource(): BackupSetSource? = null
        }
        f.chooseFolder()
        assertEquals(RestoreStep.START, f.step)
        assertEquals(RestoreError.NO_BACKUP_IN_FOLDER, f.error)

        // A set folder holding no head, and a source that throws, are refused the same way.
        val empty = MemoryFileSystem().also { it.createDirectories("x/" + "a".repeat(32)) }
        nextSet = FolderBackup().pickedSet(source = { FolderSetSource(empty, "x/" + "a".repeat(32)) })
        f.chooseFolder()
        assertEquals(RestoreStep.START, f.step)
        assertEquals(RestoreError.NO_BACKUP_IN_FOLDER, f.error)
        nextSet = FolderBackup().pickedSet(source = { throw IllegalStateException("gone") })
        f.chooseFolder()
        assertEquals(RestoreStep.START, f.step)
        assertEquals(RestoreError.NO_BACKUP_IN_FOLDER, f.error)

        nextSet = null
        f.chooseFolder()
        assertEquals(RestoreStep.START, f.step, "cancelling the picker changes nothing")
        assertFalse(VaultStoreV2(fs).exists())
        assertTrue(restored.isEmpty())
    }

    @Test
    fun aFolderRestoreWithAMissingPieceReportsItSkipped() {
        val backup = FolderBackup()
        backup.sets.delete("${backup.folder}/${backup.blobName(1)}")
        nextSet = backup.pickedSet()
        val f = flow()
        f.chooseFolder()
        throughNewPin(f)

        assertNotEquals(RestoreStep.CONSENT, f.step)
        val result = restored.single()
        assertEquals(listOf(backup.ids[1]), result.skippedItems)
        assertTrue(result.itemsWithoutThumbnail.isEmpty())
        result.vault.use { assertEquals(listOf(backup.ids[0], backup.ids[2]), it.manifest.items.map { item -> item.id }) }
    }

    @Test
    fun aWrongPhraseForAFolderIsRefusedAtTheWords() {
        val backup = FolderBackup()
        nextSet = backup.pickedSet()
        val f = flow()
        f.chooseFolder()
        val before = backup.sets.allFiles().associateWith { backup.sets.readBytes(it).toList() }
        f.phraseEntered(wrongWords())
        assertEquals(RestoreStep.PHRASE, f.step)
        assertEquals(RestoreError.WRONG_PHRASE, f.error)
        assertTrue(restored.isEmpty())
        assertFalse(VaultStoreV2(fs).exists(), "nothing was written")
        assertEquals(before, backup.sets.allFiles().associateWith { backup.sets.readBytes(it).toList() }, "the folder is untouched")

        throughNewPin(f)
        restored.single().vault.lock()
        assertEquals(1, picks, "the folder did not have to be picked again")
    }

    @Test
    fun aDamagedHeadIsNeverRefusedAsWrongWords() {
        // P21.30: the check cannot read the set, so it is not sure; the words go on and the restore decides.
        val backup = FolderBackup()
        val heads = backup.sets.allFiles().filter { it.startsWith(backup.folder + "/head") }
        assertTrue(heads.isNotEmpty())
        for (h in heads) backup.sets.writeDurably(h, backup.sets.readBytes(h).also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() })
        nextSet = backup.pickedSet()
        val f = flow()
        f.chooseFolder()
        assertEquals(RestoreStep.PHRASE, f.step)
        f.phraseEntered(wrongWords())
        assertEquals(RestoreStep.ENTER, f.step)
        assertEquals(null, f.error)
        f.dispose()
    }

    @Test
    fun theFolderIsNeverWrittenTo() {
        val backup = FolderBackup()
        fun snapshot() = backup.sets.list(backup.folder).sorted().associateWith { backup.sets.readBytes("${backup.folder}/$it").toList() }
        val before = snapshot()
        nextSet = backup.pickedSet()
        val f = flow()
        f.chooseFolder()
        throughNewPin(f)
        restored.single().vault.lock()
        assertEquals(before, snapshot())
    }

    @Test
    fun theNewestNoteShowsOnlyWhenTheFolderSaidSo() {
        val backup = FolderBackup()
        nextSet = backup.pickedSet(newest = true)
        val f = flow()
        assertFalse(f.newestOfSeveral)
        f.chooseFolder()
        assertTrue(f.newestOfSeveral)

        nextSet = backup.pickedSet(newest = false)
        val g = flow()
        g.chooseFolder()
        assertFalse(g.newestOfSeveral)
    }

    @Test
    fun withoutAScreenLockTheFolderPickerWaitsAndContinuingReopensTheFolderPicker() {
        platform.screenLock = false
        nextSet = FolderBackup().pickedSet()
        nextPick = null
        val f = flow()
        f.chooseFolder()
        assertEquals(RestoreStep.NEEDS_SCREEN_LOCK, f.step)
        assertEquals(0, picks)
        platform.screenLock = true
        f.chooseAgain()
        assertEquals(RestoreStep.PHRASE, f.step, "the folder picker, not the file picker, opened")
        assertEquals(1, picks)
    }

    /** Carry-forward from Task 1 (m2): the restored vault must not be left standing as another area's. */
    @Test
    fun afterAFolderRestoreTheNewVaultIsNotElsewhere() {
        val backup = FolderBackup()
        nextSet = backup.pickedSet()
        val f = flow()
        f.chooseFolder()
        throughNewPin(f)
        // The local set bundle lives in `temp` (noBackupFilesDir), the flow's own second file system.
        restored.single().vault.use { vault ->
            val status = BackupSets(BackupSetStore(temp), clock = { 1 }).status(vault)
            assertTrue(status == SetStatus.NONE || status == SetStatus.OWNED, "was $status")
        }
    }

    // ---- Restore from Google Drive (P10.9) -------------------------------------------------

    private val permit = com.cairnlabs.core.backup.drive.NetworkPermit()
    private val drive = com.cairnlabs.core.backup.drive.FakeDrive()
    private var nextSignIn: () -> DriveSignIn = { DriveSignIn.Cancelled }
    private var signIns = 0
    private var permitOpenAtSignIn = false
    private val reported = mutableListOf<Pair<String, String>>()

    /** P35.5: the sets a restore from Drive joined (§26.12), as (account, set id). */
    private val joined = mutableListOf<Pair<String, String>>()
    private var joinedItems = -1
    private var onJoined: () -> Unit = {}
    private val account = "owner@example.com"

    private object Tokens : com.cairnlabs.core.backup.drive.DriveTokens {
        override fun get() = "tok-p109"
        override fun refresh(old: String) = "tok-p109"
    }

    /** The Drive the app reads through: the gate as the host builds it, with Drive backup off. */
    private fun restoreClient() = com.cairnlabs.core.backup.drive.DriveClient(
        com.cairnlabs.core.backup.drive.restoreGate(drive, driveBackupOn = { false }, permit = permit), Tokens, { }, { 0.5 },
    )

    private fun connected() = DriveSignIn.Connected(account, com.cairnlabs.core.backup.drive.DriveSets(restoreClient(), temp, "restore", { }))

    /** A set on [drive], made as a Drive run makes one: `BackupSets.startSet`, copied by `BackupSetCopier` into a `DriveDestination`. */
    private inner class DriveBackup(seed: Int = 0) {
        val ids: List<com.cairnlabs.core.format.ObjectId>
        val bundle: SealedBundle
        val hex: String

        init {
            val vaultFs = MemoryFileSystem()
            bundle = TestVaultsV2.create(vaultFs).use { v ->
                for (i in contents.indices) {
                    v.addItem(TestVaultsV2.photo(1_700_000_000_000L + i + seed), TestVaultsV2.source(contents[i]), TestVaultsV2.content(300, seed = 9 + i))
                }
                ids = v.manifest.items.map { it.id }
                BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v)
            }
            hex = BackupSetV1.folderName(bundle.setId)
            fun openLocal(name: String): FileSource? =
                listOf("vault/files/$name", "vault/thumbs/$name").firstOrNull(vaultFs::exists)?.let(vaultFs::openRead)
            // The backup's own upload, while Drive backup was on (its own gate is open).
            val upload = com.cairnlabs.core.backup.drive.DriveClient(com.cairnlabs.core.backup.drive.DriveHttp(drive) { true }, Tokens, { }, { 0.5 })
            val destination = com.cairnlabs.core.backup.drive.DriveDestination(upload, hex, { null }, { }, { false })
            BackupSetCopier(::openLocal).copy(destination, bundle, headGenerationThere = 0, stop = { false })
        }
    }

    private var choseFiles = 0

    private fun driveFlow(cloud: Boolean = false) = RestoreFlow(
        store = VaultStoreV2(fs),
        kindStore = UnlockKindStore(fs),
        platform = platform,
        temp = temp,
        pickFile = { onResult -> picks++; onResult(nextPick) },
        worker = { it() },
        main = { it() },
        calibrate = { Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true) },
        onRestored = { restored += it },
        onAlreadyExists = { alreadyExists++ },
        permit = permit,
        connectDrive = { onResult ->
            signIns++
            permitOpenAtSignIn = permit.isOpen
            onResult(nextSignIn())
        },
        onRestoredFromDrive = { a, h -> reported += a to h },
        onJoinedDriveSet = { a, h, n ->
            joined += a to h
            joinedItems = n
            onJoined()
        },
        canRestoreFromDrive = true,
        onChoseFiles = { choseFiles++; assertTrue(restored.isEmpty(), "before the vault is handed over") },
        cloudItems = cloud,
    ).also { it.start() }

    /** The phrase and a new PIN for a Drive set: the set's phrase is [TestVaultsV2.phrase]. */
    private fun driveWords(): List<String> = TestVaultsV2.phrase().use { it.words() }

    @Test
    fun aDriveRestoreEndsWithTheVault() {
        val backup = DriveBackup()
        val there = drive.allIds().associateWith { drive.bytesOf(it) }
        drive.sent.clear() // the backup's own upload
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        assertEquals(RestoreStep.OTHER_PHONES, f.step)
        assertTrue(f.fromDrive)
        assertEquals(backup.hex, f.chosenSet?.hex)
        throughNewPin(f, driveWords())

        val result = restored.single()
        assertTrue(result.skippedItems.isEmpty())
        result.vault.use { vault ->
            assertEquals(backup.ids, vault.manifest.items.map { it.id })
            for ((i, item) in vault.manifest.items.withIndex()) assertContentEquals(contents[i], readAll(vault, item))
        }
        VaultStoreV2(fs).unlock(newPin, platform.hardware).lock()
        assertFalse(permit.isOpen)
        assertFalse(temp.exists("restore/drive-piece"), "the downloaded piece is gone")
        assertTrue(handedOut.all { it.isClosed })
        // P35.5, §26.12: the join writes its own small records beside the set (`keys`, this phone's `info` and `snap`);
        // no piece is uploaded again, and nothing that was there is changed. Only the older app's head goes, last (§26.2).
        val head = drive.idsOf(drive.idsOf("appDataFolder", backup.hex).single(), "head")
        assertEquals(emptyList(), head)
        val gone = there.keys.filterNot(drive::exists).single()
        assertEquals("/drive/v3/files/$gone", drive.requests("DELETE").single().path)
        for ((id, bytes) in there - gone) {
            assertTrue(drive.exists(id), "a join deletes nothing else from Drive")
            assertContentEquals(bytes, drive.bytesOf(id), "a join changes nothing that was on Drive")
        }
        assertEquals(3, (drive.allIds() - there.keys).size, "only keys, info and snap are new")
    }

    /**
     * Build 24 (Owner: Cairn and Cairn share one Google project, so one hidden Drive folder): another vault's set
     * there, one these words don't open, is shown, refused in plain words, and left exactly as it was. Nothing is
     * deleted, from that set or from the one the phone can open.
     */
    @Test
    fun aSetAnotherVaultMadeIsRefusedPlainlyAndLeftAlone() {
        val mine = DriveBackup(seed = 0)
        val theirs = DriveBackup(seed = 5)
        val there = drive.allIds().associateWith { drive.bytesOf(it) }
        drive.sent.clear()
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        assertEquals(RestoreStep.CHOOSE_SET, f.step, "two sets: the owner picks one")
        val other = f.driveSets.first { it.hex == theirs.hex }
        f.chooseSet(other)
        if (f.step == RestoreStep.OTHER_PHONES) f.chooseReplaceOthers(false)
        // Words of some other vault: valid words, not this set's.
        val wrong = com.cairnlabs.core.crypto.RecoveryPhrase.generate().use { it.words() }
        f.phraseEntered(wrong)
        assertEquals(RestoreError.WRONG_PHRASE, f.error)
        assertTrue(restored.isEmpty())
        assertTrue(drive.requests("DELETE").isEmpty(), "a set it cannot open is never deleted")
        for ((id, bytes) in there) {
            assertTrue(drive.exists(id))
            assertContentEquals(bytes, drive.bytesOf(id), "nothing on Drive is changed")
        }
        assertTrue(mine.hex != theirs.hex)
    }

    /** docs/DESIGN_CLOUD_2.md, part C: with the switch on. The step comes after the words, and the vault opens with no file in it. */
    @Test
    fun aDriveRestoreAsksWhatComesToThisPhone() {
        val backup = DriveBackup()
        nextSignIn = ::connected
        val f = driveFlow(cloud = true)
        f.chooseDrive()
        f.chooseReplaceOthers(true)
        f.phraseEntered(AppVaults.wrongPhrase().use { it.words() })
        assertEquals(listOf<Any?>(RestoreStep.PHRASE, RestoreError.WRONG_PHRASE, null), listOf(f.step, f.error, f.whatToFetch))
        assertFalse(f.checking || f.readingLists)
        drive.sent.clear()
        f.phraseEntered(driveWords())
        assertEquals(RestoreStep.CHOOSE_WHAT, f.step)
        assertFalse(permit.isOpen, "nothing reaches Drive while the owner chooses")
        assertEquals(0, drive.requests("POST").size + drive.requests("PATCH").size + drive.requests("DELETE").size, "a look writes nothing")
        val ask = assertNotNull(f.whatToFetch)
        assertEquals(backup.ids.size, ask.everything.items)
        assertEquals(WhatChoice.NOTHING, ask.choice, "Owner 2026-12-27")

        // Back, and leaving the app, are as at the PIN: the words are typed again.
        assertTrue(f.back())
        assertEquals(RestoreStep.PHRASE, f.step)
        assertNull(f.whatToFetch)
        f.phraseEntered(driveWords())
        f.onBackground()
        assertEquals(RestoreStep.PHRASE, f.step)
        assertNull(f.whatToFetch)

        f.phraseEntered(driveWords())
        f.whatToFetch!!.choose(WhatPeriod.Everything)
        f.chosen()
        assertEquals(RestoreStep.ENTER, f.step)
        f.entered(secret(newPin))
        f.confirmed(secret(newPin))
        assertEquals(1, choseFiles, "the vault opens with All chosen")
        restored.single().vault.use { v ->
            assertEquals(backup.ids.toSet(), v.manifest.items.map { it.id }.toSet())
            assertEquals(backup.ids.toSet(), v.manifest.backupOnly.single().items.map { it.id }.toSet())
            assertEquals(account, v.manifest.backupOnly.single().place)
        }
        assertEquals(emptyList(), fs.list("vault/files") + fs.list("vault/thumbs"))
        assertEquals(backup.ids.size * 2, BackupSetStore(temp).readWanted()?.names?.size)
        assertEquals(listOf(account to backup.hex), joined)
        assertEquals(backup.ids.size, joinedItems)
        assertFalse(permit.isOpen)
    }

    /** §26.14: another phone is about to delete the set. Then nothing of it may be left for later: every file comes before the vault opens, as without the switch. */
    @Test
    fun aRestoreFromASetThatIsBeingDeletedTakesEveryFileFirst() {
        val backup = DriveBackup()
        nextSignIn = ::connected
        driveFlow().also { it.chooseDrive(); throughNewPin(it, driveWords()) }
        val first = restored.single().vault
        val own = com.cairnlabs.core.backup.drive.DriveSyncStore(
            com.cairnlabs.core.backup.drive.DriveClient(com.cairnlabs.core.backup.drive.DriveHttp(drive) { true }, Tokens, { }, { 0.5 }), backup.hex, { null }, { }, { false },
        )
        fun firstPhoneDeletes(at: Long) {
            val me = first.manifest.sync!!.deviceId
            val name = SyncNames.info(me)
            val (n, info) = DeviceRecordV1.openInfo(own.read(name), first.keys.syncKey, first.vaultId, first.area, me)
            own.write(name, DeviceRecordV1.sealInfo(info.copy(deletingAt = at), first.keys.syncKey, first.vaultId, first.area, me, n + 1))
        }
        fun assertAllHere(vault: UnlockedVaultV2) = vault.use { v ->
            assertEquals(0, choseFiles, "nothing was chosen, so the vault opens as ever")
            assertTrue(v.manifest.backupOnly.isEmpty())
            assertEquals(backup.ids.toSet(), v.manifest.items.map { it.id }.toSet())
            for (item in v.manifest.items) assertContentEquals(contents[backup.ids.indexOf(item.id)], readAll(v, item))
        }

        // It is said before the words: nothing is asked.
        firstPhoneDeletes(5)
        restored.clear()
        fs = MemoryFileSystem()
        val f = driveFlow(cloud = true)
        f.chooseDrive()
        f.chooseReplaceOthers(false)
        throughNewPin(f, driveWords())
        assertNull(f.whatToFetch)
        assertAllHere(restored.single().vault)

        // Between the choice and the restore: it stops, with no vault, and "Try again" takes everything.
        firstPhoneDeletes(0)
        restored.clear()
        fs = MemoryFileSystem()
        val g = driveFlow(cloud = true)
        g.chooseDrive()
        g.chooseReplaceOthers(false)
        g.phraseEntered(driveWords())
        assertEquals(RestoreStep.CHOOSE_WHAT, g.step)
        g.chosen()
        firstPhoneDeletes(6)
        g.entered(secret(newPin))
        g.confirmed(secret(newPin))
        assertEquals(RestoreStep.FAILED to RestoreError.FAILED, g.step to g.error)
        assertTrue(g.canRetry && restored.isEmpty())
        assertFalse(VaultStoreV2(fs).exists() || BackupSetStore(temp).hasWanted())
        g.retry()
        assertAllHere(restored.single().vault)
        first.lock()
    }

    @Test
    fun aNewPhoneWithoutRoomForThePreviewsSaysHowMuchIsNeeded() {
        DriveBackup()
        nextSignIn = ::connected
        fs.usable = 1_000
        fs.total = 5_000
        val f = driveFlow(cloud = true)
        f.chooseDrive()
        f.chooseReplaceOthers(true)
        f.phraseEntered(driveWords())
        assertEquals(RestoreStep.FAILED to RestoreError.NO_SPACE, f.step to f.error)
        assertEquals(1_000L, f.availableBytes)
        assertTrue(f.neededBytes > 60_000)
        assertFalse(BackupSetStore(temp).hasWanted() || VaultStoreV2(fs).exists())
    }

    /** §26.2, §26.11: a set of version 3 has no head for the list, for the check of the words or for the restore. */
    @Test
    fun aSetWithoutAHeadIsFoundCheckedAndRestored() {
        val backup = DriveBackup()
        nextSignIn = ::connected
        driveFlow().also { it.chooseDrive(); throughNewPin(it, driveWords()) }
        restored.single().vault.lock()
        val folder = drive.idsOf("appDataFolder", backup.hex).single()
        assertEquals(listOf(0, 1), listOf("head", "keys").map { drive.idsOf(folder, it).size })
        for (replace in listOf(true, false)) {
            restored.clear()
            fs = MemoryFileSystem()
            val f = driveFlow()
            f.chooseDrive()
            assertEquals(RestoreStep.OTHER_PHONES, f.step)
            f.chooseReplaceOthers(replace)
            f.phraseEntered(AppVaults.wrongPhrase().use { it.words() })
            assertEquals(RestoreStep.PHRASE, f.step, "wrong words stop here, not after a new PIN")
            assertEquals(RestoreError.WRONG_PHRASE, f.error)
            assertFalse(VaultStoreV2(fs).exists())
            throughNewPin(f, driveWords())
            restored.single().vault.use { v ->
                assertEquals(backup.ids.toSet(), v.manifest.items.map { it.id }.toSet())
                for (item in v.manifest.items) assertContentEquals(contents[backup.ids.indexOf(item.id)], readAll(v, item))
            }
            assertEquals(0, drive.idsOf(folder, "head").size)
        }
    }

    /** §26.12: what the app needs beside the new vault is there before the old phone is removed. Closed or offline in between, it finds its backup at the next start. */
    @Test
    fun theOldPhoneIsRemovedAfterEverythingElseOfTheRestore() {
        val backup = DriveBackup()
        nextSignIn = ::connected
        driveFlow().also { it.chooseDrive(); throughNewPin(it, driveWords()) }
        assertFalse(restored.single().otherPhoneStays, "nobody to remove")
        restored.single().vault.lock()
        for (offline in listOf(true, false)) {
            restored.clear(); joined.clear()
            fs = MemoryFileSystem()
            val vaultFs = fs
            var kind: UnlockKind? = null
            onJoined = {
                assertTrue(VaultStoreV2(vaultFs).exists())
                kind = UnlockKindStore(vaultFs).read()
                assertEquals(emptyList(), removedPhones(backup.hex), "not yet")
                drive.offline = offline
            }
            val f = driveFlow()
            f.chooseDrive()
            f.chooseReplaceOthers(true)
            throughNewPin(f, driveWords())
            drive.offline = false
            assertNotNull(kind)
            assertEquals(listOf(account to backup.hex), joined)
            val result = restored.single()
            assertEquals(offline, result.otherPhoneStays)
            assertEquals(if (offline) 0 else 2, removedPhones(backup.hex).size, "the first phone, and the one whose restore was offline")
            result.vault.lock()
        }
    }

    /** The plain files `revoked` of the set (§26.7). */
    private fun removedPhones(hex: String): List<String> = com.cairnlabs.core.backup.drive.DriveSyncStore(
        com.cairnlabs.core.backup.drive.DriveClient(com.cairnlabs.core.backup.drive.DriveHttp(drive) { true }, Tokens, { }, { 0.5 }), hex, { null }, { }, { false },
    ).list().keys.filter { SyncNames.parse(it) is SyncNames.Revoked }

    @Test
    fun oneSetSkipsTheChoice() {
        DriveBackup()
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        assertEquals(RestoreStep.OTHER_PHONES, f.step, "no Choose a backup for one set")
        assertTrue(f.driveSets.isEmpty())
        assertEquals(1, signIns)
    }

    @Test
    fun severalSetsAskWhichOne() {
        val first = DriveBackup(seed = 0)
        val second = DriveBackup(seed = 5)
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        assertEquals(RestoreStep.CHOOSE_SET, f.step)
        assertEquals(setOf(first.hex, second.hex), f.driveSets.map { it.hex }.toSet())
        assertFalse(permit.isOpen, "nothing reaches Drive while the owner chooses")
        val pick = f.driveSets.single { it.hex == first.hex }
        f.chooseSet(pick)
        assertEquals(RestoreStep.OTHER_PHONES, f.step)
        assertEquals(pick, f.chosenSet)
        throughNewPin(f, driveWords())
        restored.single().vault.use { assertEquals(first.ids, it.manifest.items.map { item -> item.id }) }
        assertEquals(listOf(account to first.hex), joined)
        assertEquals(first.ids.size, joinedItems, "the backup page counts them before the first sync")
        assertTrue(reported.isEmpty(), "a joined set is not the old backup")
    }

    /** P35.20: nothing is assumed about other phones; the owner answers before the words, and again for another backup. */
    @Test
    fun theOtherPhonesQuestionHasNoDefault() {
        val first = DriveBackup(seed = 0)
        val second = DriveBackup(seed = 5)
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        f.chooseSet(f.driveSets.single { it.hex == first.hex })
        assertEquals(RestoreStep.OTHER_PHONES, f.step)
        assertNull(f.replaceOthers)
        assertFailsWith<IllegalStateException>("the words wait for the answer") { f.phraseEntered(driveWords()) }
        f.chooseReplaceOthers(true)
        assertEquals(RestoreStep.PHRASE, f.step)

        assertTrue(f.back(), "from the words to the question")
        assertEquals(RestoreStep.OTHER_PHONES, f.step)
        assertTrue(f.back(), "from the question to the list")
        assertEquals(RestoreStep.CHOOSE_SET, f.step)
        f.chooseSet(f.driveSets.single { it.hex == second.hex })
        assertNull(f.replaceOthers, "asked again for another backup")
        f.chooseReplaceOthers(false)
        throughNewPin(f, driveWords())
        restored.single().vault.use { assertEquals(second.ids, it.manifest.items.map { item -> item.id }) }
        assertEquals(listOf(account to second.hex), joined)
        assertEquals(1, signIns)
        assertFalse(permit.isOpen)
    }

    @Test
    fun backFromTheQuestionWithOneBackupGoesToTheStart() {
        DriveBackup()
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        assertTrue(f.back())
        assertEquals(RestoreStep.START, f.step)
        assertFalse(f.fromDrive)
        assertFalse(permit.isOpen)
        // A file restore is never asked.
        f.chooseFile()
        assertEquals(RestoreStep.PHRASE, f.step)
        assertFalse(f.back(), "Back leaves the restore, as before")
    }

    @Test
    fun noSetIsNoBackupOnDrive() {
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        assertEquals(RestoreStep.START, f.step)
        assertEquals(RestoreError.NO_BACKUP_ON_DRIVE, f.error)
        assertFalse(f.fromDrive)
        assertFalse(permit.isOpen)
    }

    @Test
    fun aCancelledSignInGoesBackToStart() {
        DriveBackup()
        drive.sent.clear()
        nextSignIn = { DriveSignIn.Cancelled }
        val f = driveFlow()
        f.chooseDrive()
        assertEquals(RestoreStep.START, f.step)
        assertNull(f.error, "no message for a cancel")
        assertTrue(drive.sent.isEmpty())
        assertFalse(permit.isOpen)

        // Without a screen lock, Continue goes back to Google's sign-in, not a picker.
        platform.screenLock = false
        f.chooseDrive()
        assertEquals(RestoreStep.NEEDS_SCREEN_LOCK, f.step)
        assertEquals(1, signIns)
        platform.screenLock = true
        nextSignIn = ::connected
        f.chooseAgain()
        assertEquals(2, signIns)
        assertEquals(0, picks)
        assertEquals(RestoreStep.OTHER_PHONES, f.step)
    }

    @Test
    fun aFailedSignInSaysSo() {
        nextSignIn = { DriveSignIn.Failed }
        val f = driveFlow()
        f.chooseDrive()
        assertEquals(RestoreStep.START, f.step)
        assertEquals(RestoreError.DRIVE_SIGN_IN, f.error)
        assertFalse(permit.isOpen)
        assertEquals("Couldn't connect to your Google account. Try again.", com.cairnlabs.core.ui.restoreErrorText(f.error!!, 0, 0))
    }

    /** Review Focus 2: Drive failing part-way stops the restore; it never leaves the item out. */
    @Test
    fun aNetworkFailureMidRestoreIsUnreachableNotLeftOut() {
        DriveBackup()
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        // Download 1 is the head; the first piece then gets no answer, nor do its three retries.
        drive.dropDownloads += setOf(2, 3, 4, 5)
        throughNewPin(f, driveWords())
        assertEquals(RestoreStep.FAILED, f.step)
        assertEquals(RestoreError.DRIVE_UNREACHABLE, f.error)
        assertTrue(restored.isEmpty())
        assertFalse(VaultStoreV2(fs).exists(), "nothing was written")
        assertFalse(permit.isOpen)
        assertTrue(f.canRetry)
        assertEquals("Google Drive can't be reached. Check the connection and try again.", com.cairnlabs.core.ui.restoreErrorText(f.error!!, 0, 0))

        // Signed out mid-restore is a sign-in problem, also not an item left out.
        drive.validToken = "another"
        f.retry()
        throughNewPin(f, driveWords())
        assertEquals(RestoreError.DRIVE_SIGN_IN, f.error)
        assertTrue(restored.isEmpty())
    }

    @Test
    fun tryAgainKeepsTheChosenSet() {
        val first = DriveBackup(seed = 0)
        DriveBackup(seed = 5)
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        f.chooseSet(f.driveSets.single { it.hex == first.hex })
        drive.offline = true
        throughNewPin(f, driveWords())
        assertEquals(RestoreError.DRIVE_UNREACHABLE, f.error)

        drive.offline = false
        f.retry()
        assertEquals(RestoreStep.PHRASE, f.step, "back to the twelve words")
        assertNull(f.error)
        assertEquals(first.hex, f.chosenSet?.hex, "the same set")
        throughNewPin(f, driveWords())
        restored.single().vault.use { assertEquals(first.ids, it.manifest.items.map { item -> item.id }) }
        assertEquals(1, signIns, "no second sign-in")
    }

    @Test
    fun aWrongPhraseIsRefusedAtTheWords() {
        DriveBackup()
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        f.chooseReplaceOthers(true)
        f.phraseEntered(AppVaults.wrongPhrase().use { it.words() })
        assertEquals(RestoreStep.PHRASE, f.step)
        assertEquals(RestoreError.WRONG_PHRASE, f.error)
        assertTrue(f.fromDrive)
        assertFalse(permit.isOpen)
        throughNewPin(f, driveWords())
        restored.single().vault.lock()
        assertEquals(1, signIns)
    }

    @Test
    fun theRestoredSetIsReported() {
        val backup = DriveBackup()
        nextSignIn = ::connected
        val f = driveFlow()
        f.chooseDrive()
        assertTrue(reported.isEmpty())
        throughNewPin(f, driveWords())
        restored.single().vault.lock()
        assertEquals(listOf(account to backup.hex), joined)
        assertTrue(reported.isEmpty(), "a joined set is not the old backup")

        // A file restore reports nothing.
        joined.clear()
        fs = MemoryFileSystem()
        val g = flow()
        g.chooseFile()
        throughNewPin(g)
        assertTrue(reported.isEmpty() && joined.isEmpty())
    }

    /** Review Focus 1: the permit is shut on every way out of the Drive path. */
    @Test
    fun thePermitClosesOnEveryWayOut() {
        val first = DriveBackup(seed = 0)
        nextSignIn = ::connected

        // Success.
        driveFlow().also { f -> f.chooseDrive(); throughNewPin(f, driveWords()) }
        assertFalse(permit.isOpen, "success")
        restored.single().vault.lock()
        fs = MemoryFileSystem()

        // Each failure: sign-in cancelled, sign-in failed, the listing unreachable, no set, the restore unreachable, a wrong phrase.
        nextSignIn = { DriveSignIn.Cancelled }
        driveFlow().chooseDrive()
        assertFalse(permit.isOpen, "cancelled")
        nextSignIn = { DriveSignIn.Failed }
        driveFlow().chooseDrive()
        assertFalse(permit.isOpen, "sign-in failed")
        nextSignIn = ::connected
        drive.offline = true
        driveFlow().also { f -> f.chooseDrive(); assertEquals(RestoreError.DRIVE_UNREACHABLE, f.error) }
        assertFalse(permit.isOpen, "listing unreachable")
        drive.offline = false
        driveFlow().also { f ->
            f.chooseDrive()
            drive.offline = true
            throughNewPin(f, driveWords())
            assertEquals(RestoreStep.FAILED, f.step)
            drive.offline = false
        }
        assertFalse(permit.isOpen, "restore unreachable")
        driveFlow().also { f -> f.chooseDrive(); f.chooseReplaceOthers(true); f.phraseEntered(AppVaults.wrongPhrase().use { it.words() }); assertEquals(RestoreError.WRONG_PHRASE, f.error) }
        assertFalse(permit.isOpen, "wrong phrase")

        // Back from Choose a backup, Start over, dispose.
        DriveBackup(seed = 5)
        driveFlow().also { f ->
            f.chooseDrive()
            assertEquals(RestoreStep.CHOOSE_SET, f.step)
            permit.open() // as if a request were still allowed: Back must shut it
            f.backToStart()
            assertEquals(RestoreStep.START, f.step)
            assertFalse(f.fromDrive)
        }
        assertFalse(permit.isOpen, "backToStart")
        driveFlow().also { f ->
            f.chooseDrive()
            f.chooseSet(f.driveSets.single { it.hex == first.hex })
            f.chooseReplaceOthers(true)
            f.phraseEntered(driveWords())
            f.choose(UnlockKind.PIN)
            permit.open()
            f.startOver()
            assertEquals(RestoreStep.ENTER, f.step)
        }
        assertFalse(permit.isOpen, "startOver")
        driveFlow().also { f ->
            f.chooseDrive()
            permit.open()
            f.dispose()
        }
        assertFalse(permit.isOpen, "dispose")
        assertFalse(temp.exists("restore/drive-piece"))
        assertNull(permitNeverOpenedOutsideDrive())
    }

    /** A file restore never opens the permit. Null when it stayed shut throughout. */
    private fun permitNeverOpenedOutsideDrive(): String? {
        fs = MemoryFileSystem()
        var seenOpen = false
        val g = RestoreFlow(
            store = VaultStoreV2(fs), kindStore = UnlockKindStore(fs), platform = platform, temp = temp,
            pickFile = { onResult -> seenOpen = seenOpen || permit.isOpen; onResult(nextPick) },
            worker = { seenOpen = seenOpen || permit.isOpen; it() },
            main = { it() },
            calibrate = { Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true) },
            onRestored = { restored += it }, onAlreadyExists = { }, permit = permit,
        ).also { it.start() }
        g.chooseFile()
        throughNewPin(g)
        return if (seenOpen || permit.isOpen) "the permit opened for a file restore" else null
    }

    /** Review Focus 1: with the permit shut and Drive backup off, the gate the host builds sends nothing. */
    @Test
    fun noRequestBeforeSignIn() {
        DriveBackup()
        drive.sent.clear()
        val gate = com.cairnlabs.core.backup.drive.restoreGate(drive, driveBackupOn = { false }, permit = permit)
        val request = com.cairnlabs.core.backup.drive.HttpRequest(
            "GET", "https://www.googleapis.com/drive/v3/files",
            query = listOf("spaces" to "appDataFolder", "q" to "mimeType = 'application/vnd.google-apps.folder' and 'appDataFolder' in parents and trashed = false"),
            headers = mapOf("Authorization" to "Bearer x"),
        )
        assertFailsWith<IllegalStateException> { gate.send(request) }
        assertFailsWith<com.cairnlabs.core.backup.set.DestinationException> {
            com.cairnlabs.core.backup.drive.DriveSets(restoreClient(), temp, "restore", { }).list()
        }
        assertTrue(drive.sent.isEmpty(), "nothing went out")

        // The flow: nothing is sent before the sign-in, and the permit is open when it runs.
        nextSignIn = ::connected
        val f = driveFlow()
        assertTrue(drive.sent.isEmpty())
        assertFalse(permit.isOpen)
        f.chooseDrive()
        assertTrue(permitOpenAtSignIn)
        assertTrue(drive.sent.isNotEmpty())

        // Drive backup on opens the same gate without the permit; another host never.
        val on = com.cairnlabs.core.backup.drive.restoreGate(drive, driveBackupOn = { true }, permit = permit)
        assertFalse(permit.isOpen)
        on.send(request)
        assertFailsWith<IllegalStateException> { on.send(com.cairnlabs.core.backup.drive.HttpRequest("GET", "https://example.com/x")) }
        permit.open()
        assertFailsWith<IllegalStateException> { gate.send(com.cairnlabs.core.backup.drive.HttpRequest("GET", "https://example.com/x")) }
        permit.close()
    }

    @Test
    fun driveScreenText() {
        val day = 86_400_000L
        val now = 100 * day
        assertEquals("Last upload today · 2.40 GB", com.cairnlabs.core.ui.driveSetText(now - 5, 2_576_980_378L, now))
        assertEquals("Last upload yesterday · 3 KB", com.cairnlabs.core.ui.driveSetText(now - day, 3_000, now))
        assertEquals("Last upload 12 days ago · 12.4 MB", com.cairnlabs.core.ui.driveSetText(now - 12 * day, 13_003_000, now))
        assertEquals("Last upload unknown · 3 KB", com.cairnlabs.core.ui.driveSetText(0, 3_000, now))
        assertEquals("This downloads 2.40 GB from Google Drive. Use Wi-Fi if you can.", com.cairnlabs.core.ui.driveDownloadText(2_576_980_378L))
        assertEquals("No backup was found on this Google account.", com.cairnlabs.core.ui.restoreErrorText(RestoreError.NO_BACKUP_ON_DRIVE, 0, 0))
    }

    // ---- Notes and journal entries through a backup set (P21.31) ----------------------------

    @Test
    fun notesAndJournalEntriesComeBackFromAFolderSet() {
        val sets = MemoryFileSystem()
        val vaultFs = MemoryFileSystem()
        val note = com.cairnlabs.core.format.NotePayload(com.cairnlabs.core.format.NoteKind.TEXT, "Shopping", body = "milk\neggs", editedAt = 1_700_000_000_000)
        val list = com.cairnlabs.core.format.NotePayload(
            com.cairnlabs.core.format.NoteKind.CHECKLIST, "Todo",
            checklist = listOf(com.cairnlabs.core.format.ChecklistEntry("a", true), com.cairnlabs.core.format.ChecklistEntry("b", false)),
            editedAt = 1_700_000_000_001,
        )
        val day = com.cairnlabs.core.format.NotePayload(com.cairnlabs.core.format.NoteKind.JOURNAL, "", body = "A good day", journalDay = 19_700, editedAt = 1_700_000_000_002)
        val payloads = listOf(note, list, day)
        val bundle = TestVaultsV2.create(vaultFs).use { v ->
            v.addItem(TestVaultsV2.photo(), TestVaultsV2.source(contents[0]), TestVaultsV2.content(300, seed = 3))
            for (p in payloads) {
                val bytes = com.cairnlabs.core.format.NotePayloadCodec.encode(p)
                v.addItem(
                    com.cairnlabs.core.engine.v2.NewItemV2(
                        ItemV2.MEDIA_NOTE, com.cairnlabs.core.format.NotePayloadCodec.MIME_TYPE, p.editedAt, p.editedAt,
                        title = p.title, preview = p.preview(), noteKind = p.kind, journalDay = p.journalDay,
                    ),
                    TestVaultsV2.source(bytes), null,
                )
            }
            BackupSets(BackupSetStore(MemoryFileSystem()), clock = { 77 }).startSet(v)
        }
        val folder = "chosen/" + BackupSetV1.folderName(bundle.setId)
        fun openLocal(name: String): FileSource? =
            listOf("vault/files/$name", "vault/thumbs/$name").firstOrNull(vaultFs::exists)?.let(vaultFs::openRead)
        BackupSetCopier(::openLocal).copy(SetFolder(sets, folder), bundle, headGenerationThere = 0, stop = { false })

        nextSet = object : PickedSet {
            override val newestOfSeveral = false
            override fun openSource(): BackupSetSource? = FolderSetSource(sets, folder)
        }
        val f = flow()
        f.chooseFolder()
        throughNewPin(f, driveWords())
        val result = restored.single()
        assertTrue(result.skippedItems.isEmpty(), "nothing left out")
        result.vault.use { v ->
            val notes = v.manifest.items.filter { it.mediaType == ItemV2.MEDIA_NOTE }
            assertEquals(3, notes.size)
            for (p in payloads) {
                val item = notes.single { it.noteKind == p.kind }
                assertEquals(p.title, item.title)
                assertEquals(p.preview(), item.preview)
                assertEquals(p.journalDay, item.journalDay)
                assertEquals(p, com.cairnlabs.core.notes.NoteReader.read(v, item))
            }
        }
    }

    // ---- P11.1b: the Pro trial starts when a restore makes the vault -------------------

    @Test
    fun theTrialStartsWhenARestoreMakesTheVault() {
        var starts = 0
        val f = flow(startTrial = { starts++ })
        f.chooseFile()
        assertEquals(0, starts)
        throughNewPin(f)
        assertEquals(1, starts)
        restored.single().vault.lock()
    }

    @Test
    fun theTrialCountsFromTheRestoredVaultsOldestItem() {
        val anchors = mutableListOf<Long?>()
        val f = flow(startTrial = { anchors += it })
        f.chooseFile()
        throughNewPin(f)
        assertEquals(listOf<Long?>(1_700_000_000_000), anchors, "the items' addedAt, not the restore's time")
        restored.single().vault.lock()
    }

    @Test
    fun anEmptyRestoredVaultPassesNoAnchorSoItGetsTheFullTrial() {
        val sink = MemorySink()
        com.cairnlabs.core.engine.TestVaults.create(MemoryFileSystem()).use { it.exportBackup(sink, createdAt = 1) }
        nextPick = FakePicked(sink.toByteArray())
        val anchors = mutableListOf<Long?>()
        val f = flow(startTrial = { anchors += it })
        f.chooseFile()
        throughNewPin(f)
        assertEquals(listOf<Long?>(null), anchors, "no item, no anchor: ProModel.startTrial runs, a full 7 days")
        restored.single().vault.lock()
    }

    @Test
    fun aRestoreThatFailsOrIsDeclinedStartsNoTrial() {
        var starts = 0
        nextPick = FakePicked(damagedBackup())
        val f = flow(startTrial = { starts++ })
        f.chooseFile()
        throughNewPin(f)
        assertEquals(RestoreStep.CONSENT, f.step)
        f.dispose()
        assertEquals(0, starts)
    }

    @Test
    fun aTrialThatCannotStartDoesNotStopARestore() {
        val f = flow(startTrial = { error("no disk") })
        f.chooseFile()
        throughNewPin(f)
        restored.single().vault.lock()
    }
}
