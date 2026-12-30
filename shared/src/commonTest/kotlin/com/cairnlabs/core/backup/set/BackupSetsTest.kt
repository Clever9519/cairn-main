package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.addSmartEntries
import com.cairnlabs.core.engine.v2.setMemoriesOn
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.exportBackup
import com.cairnlabs.core.engine.v2.restoreFromBackup
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.v2.OpenedBackupSet
import com.cairnlabs.core.io.MemoryFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P10.6d: the owner's backup set head, sealed at start, now and at lock (plan decisions 1, 2 and 8). */
class BackupSetsTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val now = 1_763_300_000_000L
    private val noBackup = MemoryFileSystem()
    private val store = BackupSetStore(noBackup)
    private val sets = BackupSets(store, clock = { now })

    private val decoyPin = TestVaultsV2.otherPin
    private val duressPin = "4646".encodeToByteArray()

    private fun addPhoto(vault: UnlockedVaultV2, seed: Int) = vault.addItem(photo(), source(content(20_000 + seed * 1_000, seed)), content(300, seed))

    /** An owner with one photo and a decoy with one photo, as DecoysV2Test sets them up. */
    private fun withDecoy(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            addPhoto(v, 1)
            TestVaultsV2.otherPhrase().use { p -> v.setUpDecoy(decoyPin, p, hardware) }
        }
        TestVaultsV2.open(fs, decoyPin).use { addPhoto(it, 2) }
        return fs
    }

    private fun opened(bundle: SealedBundle) = TestVaultsV2.phrase().use { p -> OpenedBackupSet.open(MemorySource(bundle.head), p) }

    private fun sealedBytes() = noBackup.readBytes("${BackupSetStore.DIR}/sealed")

    @Test
    fun startSetSealsGenerationOneWithEveryPiece() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            addPhoto(v, 1)
            addPhoto(v, 2)
            val bundle = sets.startSet(v)

            assertEquals(1, bundle.headGeneration)
            opened(bundle).use { o ->
                assertEquals(1, o.generation)
                assertContentEquals(bundle.setId, o.setId)
                assertEquals(now, o.createdAt)
                assertEquals(2, o.manifest.items.size)
                assertEquals(o.pieceNames(), bundle.pieces.map { it.name })
            }
            assertEquals(4, bundle.pieces.size)
            for (piece in bundle.pieces) {
                val dir = if (piece.name.endsWith(".thumb")) "vault/thumbs" else "vault/files"
                assertEquals(fs.size("$dir/${piece.name}"), piece.size, piece.name)
            }
            val stored = assertNotNull(store.read())
            assertContentEquals(bundle.head, stored.head)
            assertEquals(bundle.pieces, stored.pieces)
            assertTrue(sets.owns(v))
        }
    }

    @Test
    fun nothingChangedSealsNothingAtLock() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            addPhoto(v, 1)
            sets.startSet(v)
            assertNull(sets.sealAtLock(v))
            assertNull(sets.sealNow(v))
        }
    }

    /** §27.4: what the smart index writes is no reason for a new head, and never in one. */
    @Test
    fun indexingSealsNothingAndTheNextHeadHasNoShard() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            val a = addPhoto(v, 1)
            sets.startSet(v)
            v.addSmartEntries(SmartShard.KIND_TEXT, "m1", listOf(SmartEntry(a.id, byteArrayOf(1))))
            v.setMemoriesOn(false)
            assertFalse(sets.bundleIsBehind())
            assertNull(sets.sealAtLock(v))
            assertNull(sets.sealNow(v))

            addPhoto(v, 2)
            assertTrue(sets.bundleIsBehind())
            val bundle = assertNotNull(sets.sealNow(v))
            opened(bundle).use { o ->
                assertEquals(2, o.manifest.items.size)
                assertNull(o.manifest.smart)
                assertEquals(7, o.manifest.schemaVersion)
                assertEquals(4, bundle.pieces.size, "two photos, no shard")
            }
        }
    }

    @Test
    fun aChangeSealsTheNextGenerationAtLock() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            addPhoto(v, 1)
            addPhoto(v, 2)
            val first = sets.startSet(v)
            addPhoto(v, 3)

            val task = assertNotNull(sets.sealAtLock(v))
            assertEquals(1, assertNotNull(store.read()).headGeneration, "nothing is written until the task runs")
            task()

            val bundle = assertNotNull(store.read())
            assertEquals(2, bundle.headGeneration)
            assertContentEquals(first.setId, bundle.setId)
            assertEquals(6, bundle.pieces.size)
            opened(bundle).use { o ->
                assertEquals(2, o.generation)
                assertEquals(3, o.manifest.items.size)
                assertEquals(o.pieceNames(), bundle.pieces.map { it.name })
            }
            assertFalse(sets.owns(v), "the task leaves the locked vault uncached")
            assertNull(sets.cachedVault, "BackupSets holds no reference to it")
            assertNull(sets.sealAtLock(v), "the cache moved on with the task")
        }
    }

    /** P12.3c K1: behind only while the owner's open vault has moved past the bundle, never once it is locked. */
    @Test
    fun theBundleIsBehindOnlyWhileTheOpenVaultHasMovedPastIt() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            addPhoto(v, 1)
            assertFalse(sets.bundleIsBehind(), "no set yet")
            sets.startSet(v)
            assertFalse(sets.bundleIsBehind(), "just sealed")
            addPhoto(v, 2)
            assertTrue(sets.bundleIsBehind(), "an edit since the seal")
            assertNotNull(sets.sealNow(v))
            assertFalse(sets.bundleIsBehind(), "Back up now sealed the vault as it is")
            addPhoto(v, 3)
            assertNotNull(sets.sealAtLock(v)).invoke()
            sets.locked(v)
            assertFalse(sets.bundleIsBehind(), "locked: the lock sealed the vault as it is")
        }
        TestVaultsV2.open(fs).use { v ->
            sets.afterUnlock(v)
            assertTrue(sets.owns(v))
            assertFalse(sets.bundleIsBehind(), "unlocked, nothing changed yet")
            addPhoto(v, 4)
            assertTrue(sets.bundleIsBehind())
            sets.locked(v)
            assertFalse(sets.bundleIsBehind(), "no locked vault is asked")
        }
    }

    @Test
    fun aDecoyOpenIsNeverBehindTheOwnersBundle() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { v -> sets.afterUnlock(v); sets.startSet(v) }
        TestVaultsV2.open(fs, decoyPin).use { d ->
            sets.afterUnlock(d)
            addPhoto(d, 9)
            assertFalse(sets.bundleIsBehind(), "the decoy's items are in no list of the owner's")
        }
    }

    @Test
    fun lockedLetsGoOfTheLockedVault() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            addPhoto(v, 1)
            sets.startSet(v)
            assertNull(sets.sealAtLock(v), "nothing changed: no task, so only locked() lets go")
            TestVaultsV2.create(MemoryFileSystem()).use { other -> sets.locked(other) }
            assertTrue(sets.owns(v), "another vault's lock leaves this cache alone")

            sets.locked(v)
            assertFalse(sets.owns(v))
            assertNull(sets.cachedVault)
            assertNotNull(store.read(), "the bundle stays for the next unlock")
        }
    }

    @Test
    fun aLockTaskQueuedBeforeADuressForgetDoesNotRecreateTheBundle() {
        val fs = withDecoy()
        val task = TestVaultsV2.open(fs).use { v ->
            v.setDuressSecret(duressPin, hardware)
            sets.startSet(v)
            addPhoto(v, 3)
            assertNotNull(sets.sealAtLock(v))
        }

        TestVaultsV2.open(fs, duressPin).use { v ->
            assertTrue(v.duressEraseDue)
            sets.afterUnlock(v)
        }
        assertNull(store.read())

        task()
        assertNull(store.read(), "the task lost to forget() and wrote nothing")
        assertFalse(noBackup.exists(BackupSetStore.DIR))
    }

    @Test
    fun theHeadNeverHoldsTheDecoysKey() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { v ->
            assertEquals(1, v.manifest.children.size)
            val bundle = sets.startSet(v)
            opened(bundle).use { o -> assertTrue(o.manifest.children.isEmpty()) }
        }
    }

    @Test
    fun aDecoyNeverSealsOrTouchesTheOwnersSet() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { v -> sets.startSet(v) }
        val before = sealedBytes()

        TestVaultsV2.open(fs, decoyPin).use { decoy ->
            sets.afterUnlock(decoy)
            assertFalse(sets.owns(decoy))
            addPhoto(decoy, 3)
            assertNull(sets.sealAtLock(decoy))
            assertNull(sets.sealNow(decoy))
        }
        assertContentEquals(before, sealedBytes())

        TestVaultsV2.open(fs).use { v ->
            sets.afterUnlock(v)
            assertTrue(sets.owns(v), "the owner still owns its set")
        }
    }

    @Test
    fun aMidFoldEntrySkipsTheSealAtLock() {
        TestVaultsV2.create(MemoryFileSystem()).use { v ->
            addPhoto(v, 1)
            sets.startSet(v)
            // An entry still holding pending_fold, committed as FoldIn's first commit leaves it.
            v.change {
                v.commitIndex(v.manifest.copy(
                    generation = v.manifest.generation + 1,
                    items = v.manifest.items.map { it.copy(pendingFold = SecretBytes.of(ByteArray(80) { 4 })) },
                ))
            }
            assertNull(sets.sealAtLock(v))
            assertNull(sets.sealNow(v))
            assertEquals(1, assertNotNull(store.read()).headGeneration)
        }
    }

    @Test
    fun sealAtLockNeverThrows() {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v -> addPhoto(v, 1); sets.startSet(v) }

        TestVaultsV2.open(fs).use { v ->
            sets.afterUnlock(v)
            assertTrue(sets.owns(v))
            noBackup.writeDurably("${BackupSetStore.DIR}/sealed", ByteArray(5_000) { 0x5A })
            addPhoto(v, 2)
            val task = sets.sealAtLock(v)
            task?.let { runCatching(it) } // the task may fail when it runs; sealAtLock itself returned
        }

        // Sealing itself throws: no randomness to draw.
        var fail = false
        val failing = BackupSets(store, clock = { now }, random = { n -> if (fail) error("no randomness") else VaultCrypto.randomBytes(n) })
        TestVaultsV2.open(fs).use { v ->
            failing.afterUnlock(v) // as the app does after every unlock: this area owns the bundle already there
            failing.startSet(v)
            addPhoto(v, 3)
            fail = true
            assertNull(failing.sealAtLock(v))
            fail = false
            addPhoto(v, 4)
            v.lock()
            assertNull(failing.sealAtLock(v), "a locked vault's keys are gone: nothing, and no throw")
        }
    }

    @Test
    fun aDuressUnlockForgetsTheSet() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { v ->
            v.setDuressSecret(duressPin, hardware)
            sets.startSet(v)
        }
        assertNotNull(store.read())

        TestVaultsV2.open(fs, duressPin).use { v ->
            assertTrue(v.duressEraseDue)
            sets.afterUnlock(v)
            assertFalse(sets.owns(v))
        }
        assertNull(store.read())
        assertFalse(noBackup.exists(BackupSetStore.DIR))
    }

    /**
     * P35.16 (was P15.2 fix round M2): the decoy a duress unlock opened starts no set, in that session or later, and an
     * unlock while `erase_pending` holds forgets one of another area (a killed duress session's leftover).
     */
    @Test
    fun aDecoyADuressUnlockOpenedNeverStartsASet() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { it.setDuressSecret(duressPin, hardware) }
        val parentCopy = fs.copy()
        TestVaultsV2.open(fs, duressPin).use { v ->
            sets.afterUnlock(v)
            v.continueDuressErase()
            assertFailsWith<SetOwnedElsewhereException> { sets.startSet(v) }
        }
        TestVaultsV2.open(fs, decoyPin).use { v ->
            assertTrue(v.manifest.erasePending && !v.duressUnlockDue)
            sets.afterUnlock(v)
            assertFailsWith<SetOwnedElsewhereException> { sets.startSet(v) }
            assertFalse(sets.owns(v))
        }
        assertNull(store.read())

        // Another area's set while pending: the parent started one, the duress session was killed before forgetting it.
        val otherStore = BackupSetStore(MemoryFileSystem())
        val other = BackupSets(otherStore, clock = { now })
        TestVaultsV2.open(parentCopy).use { other.startSet(it) }
        assertNotNull(otherStore.read())
        TestVaultsV2.open(parentCopy, duressPin).use { it.continueDuressErase() } // killed before the after-unlock forget
        TestVaultsV2.open(parentCopy, decoyPin).use { v ->
            other.afterUnlock(v)
            assertFalse(other.owns(v))
        }
        assertNull(otherStore.read(), "another area's set is forgotten")
    }

    /** P35.16: a set a duress survivor started before decoys stopped backing up goes at its next unlock, jobs first. */
    @Test
    fun aSurvivorsOldSetStops() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { it.setDuressSecret(duressPin, hardware) }
        val old = TestVaultsV2.open(fs, decoyPin).use { sets.startSet(TestVaultsV2.asOlderBuild(it)) } // as a build before P35.16 left it
        val list = TestVaultsV2.open(fs, duressPin).use { v -> v.continueDuressErase(); v.eraseList() }
        list.run(fs)
        TestVaultsV2.open(fs, decoyPin).close()
        val calls = mutableListOf<String>()
        val hooked = BackupSets(store, clock = { now }, beforeForget = { calls += "all" })
        store.write(old)
        TestVaultsV2.open(fs, decoyPin).use { v ->
            assertTrue(v.manifest.duressSpent)
            hooked.afterUnlock(v)
            assertFalse(hooked.owns(v))
            assertNull(store.read())
            assertEquals(listOf("all"), calls)
            hooked.afterUnlock(v)
            assertEquals(1, calls.size, "nothing left to stop")
        }
    }

    /** P35.16: the main vault's unlock lets go of a set its decoy owns, and of no other. */
    @Test
    fun theMainVaultsUnlockStopsItsDecoysSet() {
        val fs = withDecoy()
        val calls = mutableListOf<String>()
        val hooked = BackupSets(store, clock = { now }, beforeForget = { calls += "all" })
        TestVaultsV2.open(fs, decoyPin).use { hooked.startSet(TestVaultsV2.asOlderBuild(it)) }
        TestVaultsV2.open(fs).use { v ->
            hooked.afterUnlock(v)
            assertEquals(SetStatus.NONE, hooked.status(v))
            assertEquals(listOf("all"), calls)
            hooked.startSet(v)
        }
        TestVaultsV2.open(fs, decoyPin).use { d ->
            hooked.afterUnlock(d)
            assertEquals(SetStatus.ELSEWHERE, hooked.settle(d), "the owner's set is never the decoy's to stop")
        }
        TestVaultsV2.open(fs).use { v -> hooked.afterUnlock(v); assertTrue(hooked.owns(v)) }
        assertEquals(1, calls.size)
    }

    /** P35.27: on a phone with no backup a decoy starts none, also one with a decoy of its own, and the main vault always can. */
    @Test
    fun aDecoyOnAPhoneWithNoBackupStartsNone() {
        val deepPin = "9999".encodeToByteArray()
        val fs = withDecoy()
        for (deep in listOf(false, true)) {
            // Asked with nothing settled before it, and as the app does, after the unlock's own step.
            for (unlocked in listOf(false, true)) TestVaultsV2.open(fs, decoyPin).use { d ->
                if (unlocked) sets.afterUnlock(d)
                assertFailsWith<SetOwnedElsewhereException> { sets.startSet(d) }
                assertEquals(SetStatus.NONE, sets.settle(d))
                assertFalse(sets.owns(d))
            }
            assertTrue(noBackup.allFiles().isEmpty(), "nothing is written")
            TestVaultsV2.open(fs).use { v ->
                sets.afterUnlock(v)
                assertNotNull(sets.startSet(v))
                sets.forget()
            }
            if (!deep) TestVaultsV2.open(fs, decoyPin).use { d ->
                com.cairnlabs.core.crypto.RecoveryPhrase.fromEntropy(ByteArray(16) { 9 }).use { p -> d.setUpDecoy(deepPin, p, TestVaultsV2.hardware) }
            }
        }
    }

    /**
     * P35.27: a set a decoy started under an older build is still its own until the main vault's unlock stops it; a main
     * vault an older build left with one area (a delete cut short) looks the same from inside, and must keep its backup.
     */
    @Test
    fun aDecoysOldSetGoesOnUntilTheMainVaultsUnlockAndThenNeverAgain() {
        val fs = withDecoy()
        TestVaultsV2.open(fs, decoyPin).use { sets.startSet(TestVaultsV2.asOlderBuild(it)) }
        TestVaultsV2.open(fs, decoyPin).use { d ->
            sets.afterUnlock(d)
            assertEquals(SetStatus.OWNED, sets.settle(d))
            assertFalse(com.cairnlabs.core.backup.auto.closedTo(d, sets.settle(d)))
        }
        TestVaultsV2.open(fs).use { sets.afterUnlock(it) }
        assertNull(store.read())
        TestVaultsV2.open(fs, decoyPin).use { d ->
            sets.afterUnlock(d)
            assertTrue(com.cairnlabs.core.backup.auto.closedTo(d, sets.settle(d)))
            assertFailsWith<SetOwnedElsewhereException> { sets.startSet(d) }
        }
    }

    /** P35.16: a set that is still this area's while the cache is empty (a failed write, a failed unlock step) is its own again. */
    @Test
    fun anOwnersSetIsSettledAsItsOwn() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { sets.startSet(it) }
        TestVaultsV2.open(fs).use { v ->
            assertEquals(SetStatus.ELSEWHERE, sets.status(v), "not read yet")
            assertEquals(SetStatus.OWNED, sets.standing(v))
            assertFalse(sets.owns(v), "asking changes nothing")
            assertEquals(SetStatus.OWNED, sets.settle(v))
            assertTrue(sets.owns(v))
        }
    }

    /** P10.8h, plan decision 10: the hook sees the state file and the bundle still there; after the forget both are gone. */
    @Test
    fun forgetCallsTheHookFirst() {
        val seen = mutableListOf<Pair<Boolean, Boolean>>()
        val hooked = BackupSets(store, clock = { now }, beforeForget = {
            seen += noBackup.exists("${BackupSetStore.DIR}/state") to (store.read() != null)
        })
        TestVaultsV2.create(MemoryFileSystem()).use { v -> addPhoto(v, 1); hooked.startSet(v) }
        noBackup.writeDurably("${BackupSetStore.DIR}/state", byteArrayOf(1, 2, 3))

        hooked.forget()

        assertEquals(listOf(true to true), seen, "called once, with both files still there")
        assertFalse(noBackup.exists("${BackupSetStore.DIR}/state"))
        assertNull(store.read())
    }

    @Test
    fun aThrowingHookStillForgets() {
        var calls = 0
        val hooked = BackupSets(store, clock = { now }, beforeForget = { calls++; error("Play services is gone") })
        TestVaultsV2.create(MemoryFileSystem()).use { v -> addPhoto(v, 1); hooked.startSet(v) }
        assertNotNull(store.read())

        hooked.forget()

        assertEquals(1, calls)
        assertNull(store.read())
        assertFalse(noBackup.exists(BackupSetStore.DIR))
    }

    @Test
    fun aDuressUnlockCallsTheHook() {
        val fs = withDecoy()
        var calls = 0
        var stateThere = false
        val hooked = BackupSets(store, clock = { now }, beforeForget = {
            calls++
            stateThere = noBackup.exists("${BackupSetStore.DIR}/state")
        })
        TestVaultsV2.open(fs).use { v ->
            v.setDuressSecret(duressPin, hardware)
            hooked.startSet(v)
        }
        noBackup.writeDurably("${BackupSetStore.DIR}/state", byteArrayOf(1, 2, 3))

        TestVaultsV2.open(fs, duressPin).use { v ->
            assertTrue(v.duressEraseDue)
            hooked.afterUnlock(v)
        }

        assertEquals(1, calls)
        assertTrue(stateThere, "the hook ran before the state file went")
        assertNull(store.read())
        assertFalse(noBackup.exists(BackupSetStore.DIR))
    }

    @Test
    fun statusIsNoneOwnedOrElsewhere() {
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { v ->
            assertEquals(SetStatus.NONE, sets.status(v), "no bundle")
            sets.startSet(v)
            assertEquals(SetStatus.OWNED, sets.status(v))
        }
        TestVaultsV2.open(fs, decoyPin).use { decoy ->
            sets.afterUnlock(decoy)
            assertEquals(SetStatus.ELSEWHERE, sets.status(decoy))
        }
        TestVaultsV2.open(fs).use { v ->
            sets.afterUnlock(v)
            assertEquals(SetStatus.OWNED, sets.status(v), "the owner, unlocked again")
        }
    }

    @Test
    fun startSetRefusesWhenAnotherAreaOwnsTheSet() {
        // Review Focus 1: a decoy must never replace the owner's bundle.
        val fs = withDecoy()
        TestVaultsV2.open(fs).use { v -> sets.startSet(v) }
        val before = sealedBytes()

        TestVaultsV2.open(fs, decoyPin).use { decoy ->
            sets.afterUnlock(decoy)
            assertFailsWith<SetOwnedElsewhereException> { sets.startSet(decoy) }
            assertFalse(sets.owns(decoy))
        }
        assertContentEquals(before, sealedBytes(), "the owner's bundle is untouched")

        TestVaultsV2.open(fs).use { v ->
            sets.afterUnlock(v)
            assertTrue(sets.owns(v), "the owner still owns its set")
        }
    }

    @Test
    fun aDamagedBundleIsNone() {
        val fs = withDecoy()
        val good = TestVaultsV2.open(fs).use { v -> sets.startSet(v) }

        // Bytes that are not a bundle at all.
        noBackup.writeDurably("${BackupSetStore.DIR}/sealed", ByteArray(5_000) { 0x5A })
        TestVaultsV2.open(fs, decoyPin).use { decoy ->
            sets.afterUnlock(decoy)
            assertEquals(SetStatus.NONE, sets.status(decoy))
        }

        // A whole bundle whose head fails its trailer.
        val head = good.head.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x01).toByte() }
        store.write(SealedBundle(good.setId, good.headGeneration, head, good.pieces))
        assertNotNull(store.read(), "the bundle decodes; only its head is bad")
        TestVaultsV2.open(fs, decoyPin).use { decoy ->
            sets.afterUnlock(decoy)
            assertEquals(SetStatus.NONE, sets.status(decoy))
            assertFailsWith<SetOwnedElsewhereException>("P35.27: not a decoy's to start, though nothing says whose the bundle was") { sets.startSet(decoy) }
        }
        TestVaultsV2.open(fs).use { v ->
            sets.afterUnlock(v)
            assertNotNull(sets.startSet(v), "nothing is owned elsewhere, so the main vault may start one")
        }
    }

    @Test
    fun aRestoredVaultDoesNotOwnTheOldSet() {
        val fsA = MemoryFileSystem()
        val backup = TestVaultsV2.create(fsA).use { a ->
            addPhoto(a, 1)
            sets.startSet(a)
            MemorySink().also { a.exportBackup(it, createdAt = 77) }.toByteArray()
        }
        val restored = TestVaultsV2.phrase().use { p ->
            VaultStoreV2(MemoryFileSystem()).restoreFromBackup(MemorySource(backup), p, "5555".encodeToByteArray(), hardware, TestVaultsV2.PARAMETERS)
        }
        restored.use { b ->
            sets.afterUnlock(b)
            assertFalse(sets.owns(b))
            addPhoto(b, 2)
            assertNull(sets.sealAtLock(b))
        }
        assertNotNull(store.read(), "the old set's bundle is left alone")
    }
}
