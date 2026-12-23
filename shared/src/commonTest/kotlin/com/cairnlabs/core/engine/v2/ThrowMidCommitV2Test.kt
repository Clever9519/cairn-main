package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.TestVaultsV2.content
import com.cairnlabs.core.engine.v2.TestVaultsV2.hardware
import com.cairnlabs.core.engine.v2.TestVaultsV2.photo
import com.cairnlabs.core.engine.v2.TestVaultsV2.source
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.FailingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * P12.3c case 1.8: an I/O error (a full or failing disk, not a kill) at any disk step of an operation, then more work
 * in the same session, then a fresh unlock. The process lives on, so unlike CrashV2Test the open vault must stay
 * usable after the failure, and the next commit or unlock must settle to the old state or the new one: every item
 * reads back, an edited item is there in exactly one version, and nothing is left on disk that the index does not name.
 */
class ThrowMidCommitV2Test {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val a = content(40_000, 1)
    private val b = content(30_000, 2)
    private val added = content(20_000, 3)
    private val edited = content(35_000, 4)
    private val afterwards = content(10_000, 5)
    private val newPin = "7777".encodeToByteArray()

    /** A vault holding A and B. */
    private fun twoPhotos(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            v.addItem(photo(), source(a), null)
            v.addItem(photo(), source(b), null)
        }
        return fs
    }

    private fun contentsOf(v: UnlockedVaultV2, where: String): List<ByteArray> = v.manifest.items.map { item ->
        try {
            TestVaultsV2.readAll(v, item)
        } catch (e: Exception) {
            fail("$where: an item the index names does not read back (${e::class.simpleName})")
        }
    }

    private fun List<ByteArray>.count(bytes: ByteArray) = count { it.contentEquals(bytes) }

    /**
     * Opens a vault on a disk that refuses the write at each step [operation] takes, runs it, carries on with one
     * more photo in the same session, locks, then unlocks afresh (with [pins] in turn) and hands what it reads to
     * [check]. The open itself is never failed: its steps are counted first and skipped.
     */
    private fun throwAtEveryStep(
        before: MemoryFileSystem,
        pins: List<ByteArray> = listOf(TestVaultsV2.pin),
        operation: (UnlockedVaultV2) -> Unit,
        /** The work done in the same session after the failure; by default one more photo. */
        carryOn: (UnlockedVaultV2) -> Unit = { it.addItem(photo(), source(afterwards), null) },
        carriedOnPhoto: Boolean = true,
        check: (contents: List<ByteArray>, where: String, threw: Boolean) -> Unit,
    ) {
        val counter = CrashingFileSystem(before.copy())
        val openSteps: Int
        VaultStoreV2(counter).unlock(TestVaultsV2.pin, hardware).use { v ->
            openSteps = counter.steps
            operation(v)
        }
        val total = counter.steps
        assertTrue(total > openSteps, "the operation writes")
        val outcomes = mutableSetOf<Boolean>()
        var lockedItself = 0
        fun pinFor(disk: MemoryFileSystem, where: String): ByteArray =
            pins.firstOrNull { p -> runCatching { TestVaultsV2.open(disk, p).close() }.isSuccess } ?: fail("$where: no PIN opens the vault")
        for (step in openSteps + 1..total) {
            val disk = before.copy()
            val failing = CrashingFileSystem(disk, step, die = { throw FailingFileSystem.DiskFailure() })
            val where = "disk error at step $step of $total"
            var threw: Boolean
            var hooked = false
            VaultStoreV2(failing).unlock(TestVaultsV2.pin, hardware).use { v ->
                assertEquals(openSteps, failing.steps, "$where: the open takes the same steps")
                v.onLockedAfterFailedSave = { hooked = true }
                threw = try {
                    operation(v)
                    false
                } catch (e: SimulatedCrash) {
                    throw e
                } catch (e: Exception) {
                    true
                }
                outcomes += threw
                assertEquals(v.isLocked, hooked, "$where: the app is told exactly when the vault locked itself")
                if (v.isLocked) {
                    // Option A: a save that failed after its rename locks the vault; the owner unlocks again.
                    assertTrue(threw, "$where: only a failure locks it")
                    lockedItself++
                } else {
                    // The session carries on: the disk works again, and the next commit settles the failed one.
                    carryOn(v)
                    contentsOf(v, "$where, same session")
                }
            }
            if (hooked) {
                // The next unlock settles the commit from disk; then the owner carries on there.
                VaultStoreV2(disk).launchSweep()
                TestVaultsV2.open(disk, pinFor(disk, "$where, after the vault locked itself")).use { v -> carryOn(v) }
            }
            VaultStoreV2(disk).launchSweep()
            val pin = pinFor(disk, where)
            TestVaultsV2.open(disk, pin).use { v ->
                v.sweepOrphans()
                val contents = contentsOf(v, "$where, after a fresh unlock")
                if (carriedOnPhoto) assertEquals(1, contents.count(afterwards), "$where: the work after the failure is kept")
                assertEquals(
                    v.manifest.items.size * 2,
                    disk.list("vault/files").size + disk.list("vault/thumbs").size,
                    "$where: nothing on disk the index does not name",
                )
                check(contents, where, threw)
            }
        }
        assertTrue(true in outcomes, "some step's error reaches the caller")
        assertTrue(lockedItself > 0, "some step fails after a rename, and the vault locks itself")
        assertTrue(lockedItself < total - openSteps, "a failure before any rename leaves the vault open")
    }

    @Test
    fun addingAPhoto() {
        throwAtEveryStep(twoPhotos(), operation = { it.addItem(photo(), source(added), null) }) { c, where, _ ->
            assertEquals(1, c.count(a), where)
            assertEquals(1, c.count(b), where)
            assertTrue(c.count(added) <= 1, "$where: never twice")
        }
    }

    @Test
    fun replacingAnEditedItemLeavesExactlyOneVersion() {
        throwAtEveryStep(twoPhotos(), operation = { v ->
            val old = v.manifest.items.first { TestVaultsV2.readAll(v, it).contentEquals(a) }
            v.replaceItem(old.id, photo(), source(edited), null)
        }) { c, where, _ ->
            assertEquals(1, c.count(a) + c.count(edited), "$where: the old version or the new one, never both or neither")
            assertEquals(1, c.count(b), where)
        }
    }

    @Test
    fun deletingForGood() {
        throwAtEveryStep(twoPhotos(), operation = { v ->
            v.deleteForGood(v.manifest.items.first { TestVaultsV2.readAll(v, it).contentEquals(b) }.id)
        }) { c, where, _ ->
            assertEquals(1, c.count(a), where)
            assertTrue(c.count(b) <= 1, where)
        }
    }

    @Test
    fun changingThePin() {
        throwAtEveryStep(
            twoPhotos(),
            pins = listOf(newPin, TestVaultsV2.pin),
            operation = { it.changeUnlockSecret(newPin, hardware) },
        ) { c, where, _ ->
            assertEquals(1, c.count(a), where)
            assertEquals(1, c.count(b), where)
        }
    }

    /** The reverse order: an index commit fails, then the PIN is changed in the same session (a header commit). */
    @Test
    fun aFailedAddThenAPinChange() {
        throwAtEveryStep(
            twoPhotos(),
            pins = listOf(newPin, TestVaultsV2.pin),
            operation = { it.addItem(photo(), source(added), null) },
            carryOn = { it.changeUnlockSecret(newPin, hardware) },
            carriedOnPhoto = false,
        ) { c, where, _ ->
            assertEquals(1, c.count(a), where)
            assertEquals(1, c.count(b), where)
        }
    }

    /** `writeAttempts` is the store's, with no vault open: a refused write leaves a count that still fails closed. */
    /**
     * A caller that catches the failed save and saves again inside the same change (a rollback in a `catch`) is
     * refused once the failure came after a rename, and the vault locks at the change's end; before any rename the
     * second save works.
     */
    @Test
    fun aSecondSaveInsideTheSameChangeIsRefusedAfterARename() {
        var refused = 0
        throwAtEveryStep(
            twoPhotos(),
            operation = { v ->
                v.change {
                    try {
                        v.addItem(photo(), source(added), null)
                    } catch (e: SimulatedCrash) {
                        throw e
                    } catch (_: Exception) {
                        try {
                            v.addItem(photo(), source(added), null)
                        } catch (e: com.cairnlabs.core.engine.VaultLockedException) {
                            refused++
                            throw e
                        }
                    }
                }
            },
        ) { contents, where, _ ->
            assertEquals(1, contents.count(a), where)
            assertEquals(1, contents.count(b), where)
            assertTrue(contents.count(added) <= 1, "$where: the photo is there once at most")
        }
        assertTrue(refused > 0, "some second save was refused")
    }

    @Test
    fun writingTheAttemptsCount() {
        val before = twoPhotos()
        val store = VaultStoreV2(before)
        store.writeAttempts(AttemptsState.Known(failedAttempts = 2))
        val counter = CrashingFileSystem(before.copy())
        VaultStoreV2(counter).writeAttempts(AttemptsState.Known(failedAttempts = 3))
        for (step in 1..counter.steps) {
            val disk = before.copy()
            val failing = VaultStoreV2(CrashingFileSystem(disk, step, die = { throw FailingFileSystem.DiskFailure() }))
            val threw = runCatching { failing.writeAttempts(AttemptsState.Known(failedAttempts = 3)) }.isFailure
            val read = failing.readAttempts()
            assertTrue(read is AttemptsState.Known, "step $step: the count is still readable")
            assertTrue((read as AttemptsState.Known).failedAttempts in 2L..3L, "step $step: the old count or the new one")
            if (!threw) assertEquals(3L, read.failedAttempts, "step $step: a write that returned is kept")
            // Carry on: the next guess's write works and is kept.
            failing.writeAttempts(AttemptsState.Known(failedAttempts = 4))
            assertEquals(4L, (VaultStoreV2(disk).readAttempts() as AttemptsState.Known).failedAttempts, "step $step")
        }
    }
}
