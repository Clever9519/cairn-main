package com.cairnlabs.core.protection

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.v2.ChildArea
import com.cairnlabs.core.format.v2.IndexFileV2
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Owner, 2026-12-28: "a half-made decoy leaves nothing behind that shows it was started." The making of a decoy is cut short before each of its writes, by a lock or by the end of the app, and
 * the phone's files are compared with those of a phone on which none was ever started.
 */
class HalfMadeDecoyTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val pin = "58392047".encodeToByteArray()
    private fun words() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 11 + 3).toByte() })

    /** Every key that was drawn: the vault's, and each decoy's that was begun. */
    private val drawn = ArrayList<ByteArray>()
    private val random: (Int) -> ByteArray = { n -> VaultCrypto.randomBytes(n).also { if (n == VaultCrypto.KEY_BYTES) drawn += it.copyOf() } }

    private fun open(fs: VaultFileSystem, secret: ByteArray = AppVaults.pattern) = VaultStoreV2(fs, random).unlock(secret, AppVaults.hardware)

    /** What somebody sees who can read the app's files and has no key: names, sizes, times. Not the times of folders: any look at a photo changes those. */
    private fun MemoryFileSystem.looks() = allFiles().filter { it.startsWith("vault") }.sorted().map {
        // An item's file has a name of its own on each phone.
        Look(it.replace(Regex("[0-9a-f]{32}"), "an id"), size(it), modifiedTime(it) ?: NOW)
    }

    private data class Look(val name: String, val size: Long, val time: Long)

    /** As a real one: a file that is written gets the time of now. */
    private class TimedFileSystem(private val under: MemoryFileSystem) : VaultFileSystem by under {
        override fun writeDurably(path: String, bytes: ByteArray) { under.writeDurably(path, bytes); under.setModifiedTime(path, NOW) }
        override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) { under.overwriteDurably(path, position, bytes); under.setModifiedTime(path, NOW) }
    }

    /** The page as the owner uses it, up to the last tap. Its work runs at once. */
    private fun make(v: UnlockedVaultV2, fs: VaultFileSystem): DecoySetupFlow {
        val f = DecoySetupFlow(v, VaultStoreV2(fs, random), UnlockKindStore(fs), FakeUnlockPlatform(), { it() }, { it() }, onDamaged = {}, newPhrase = ::words)
        f.start()
        f.begin()
        f.entered(SecretBytes.of(pin))
        if (f.step == DecoyStep.WARNINGS) f.useAnyway()
        f.confirmed(SecretBytes.of(pin))
        return f
    }

    private fun base() = MemoryFileSystem().also { under ->
        val fs = TimedFileSystem(under)
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.phrase().use { VaultStoreV2(fs, random).create(AppVaults.pattern, it, AppVaults.hardware, AppVaults.PARAMETERS, AppVaults.PARAMETERS) }.use { it.addItem(AppVaults.photo(), AppVaults.source(AppVaults.content(5_000)), null) }
    }

    /** Which of the areas open with any key that was ever drawn. */
    private fun areasThatOpen(fs: VaultFileSystem, vaultId: ByteArray): Set<Int> {
        val index = IndexFileV2.parse(fs.readBytes("vault/index"))
        return drawn.flatMapTo(HashSet()) { key ->
            val vmk = SecretBytes.of(key)
            val k = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INDEX)
            (0 until V2.AREA_COUNT).filter { a -> runCatching { IndexFileV2.openRecord(index.record(a), a, k, vaultId).close() }.isSuccess }.also { vmk.close(); k.close() }
        }
    }

    private class Stopped(val disk: MemoryFileSystem, val step: Int, val begun: Boolean)

    /** One phone for each write on the way, stopped there. [byLock]: the vault locks and the app lives on; else the app ends, and starts again. */
    private fun stoppedAtEveryStep(byLock: Boolean): List<Stopped> {
        val base = base()
        val all = CrashingFileSystem(TimedFileSystem(base.copy()))
        open(all).use { v ->
            val f = make(v, all)
            val before = all.steps
            f.phraseWrittenDown()
            assertEquals(DecoyStep.DONE, f.step)
            return (1..all.steps - before).map { n ->
                val disk = base.copy()
                val timed = TimedFileSystem(disk)
                val mine: UnlockedVaultV2
                if (byLock) {
                    val fs = LockingFileSystem(timed)
                    mine = open(fs)
                    val page = make(mine, fs)
                    fs.lockAt(n, mine)
                    page.phraseWrittenDown()
                    assertTrue(mine.isLocked)
                    page.dispose()
                } else {
                    val fs = CrashingFileSystem(timed)
                    mine = open(fs)
                    val page = make(mine, fs)
                    fs.crashAtStep = fs.steps + n
                    assertFailsWith<SimulatedCrash> { page.phraseWrittenDown() }
                    VaultStoreV2(timed, random).launchSweep()
                }
                Stopped(disk, n, begun = areasThatOpen(disk, mine.vaultId).size > 1)
            }
        }
    }

    /** The vault locks just before the nth write from when that is asked for. */
    private class LockingFileSystem(private val under: VaultFileSystem) : VaultFileSystem by under {
        private var left = 0
        private var vault: UnlockedVaultV2? = null
        fun lockAt(n: Int, v: UnlockedVaultV2) { left = n; vault = v }
        private fun step() {
            if (left > 0 && --left == 0) vault!!.lock()
        }
        override fun writeDurably(path: String, bytes: ByteArray) { step(); under.writeDurably(path, bytes) }
        override fun rename(from: String, to: String) { step(); under.rename(from, to) }
        override fun syncDirectory(path: String) { step(); under.syncDirectory(path) }
    }

    /** Before the owner is back: whoever has the phone's files sees those of a phone without one. */
    private fun assertLooksLikeNone(stopped: List<Stopped>) {
        val none = base().also { fs -> open(TimedFileSystem(fs)).close() }.looks()
        assertEquals(emptyList(), stopped.filter { it.disk.looks() != none }.map { it.step to it.disk.looks() - none.toSet() }, "names, sizes or times")
    }

    @Test
    fun aLockAtAnyStepLeavesFilesAsOnAPhoneWithoutOne() = assertLooksLikeNone(stoppedAtEveryStep(byLock = true))

    @Test
    fun theEndOfTheAppAtAnyStepLeavesFilesAsOnAPhoneWithoutOne() = assertLooksLikeNone(stoppedAtEveryStep(byLock = false))

    /** Once the owner is back nothing of it is left, for whoever has every key that there ever was. */
    @Test
    fun theOwnersNextOpeningLeavesNothingOfIt() {
        val none = base().also { fs -> open(TimedFileSystem(fs)).close() }.looks()
        for (byLock in listOf(true, false)) {
            val stopped = stoppedAtEveryStep(byLock)
            assertTrue(stopped.any { it.begun }, "or this says nothing")
            for (s in stopped) {
                val at = "${if (byLock) "lock" else "end"} at step ${s.step}"
                val v = open(TimedFileSystem(s.disk))
                if (v.manifest.children.isNotEmpty()) {
                    // Only the last write was missing: it is whole.
                    assertEquals(ChildArea.STATE_IN_USE, v.manifest.children.single().state, at)
                    v.lock()
                    continue
                }
                assertEquals(2, v.manifest.freeAreas.size, at)
                assertEquals(1, v.manifest.items.size, at)
                assertEquals(setOf(v.area), areasThatOpen(s.disk, v.vaultId), at)
                assertEquals(DecoyStatus.NONE, ProtectionModel.of(v.manifest).decoy, at)
                v.lock()
                assertFailsWith<WrongCredentialException>(at) { open(s.disk, pin) }
                assertFailsWith<WrongCredentialException>(at) { words().use { VaultStoreV2(s.disk).unlockWithPhrase(it) } }
                assertEquals(emptyList(), s.disk.list("vault/tmp"), at)
assertEquals(none, s.disk.looks(), at)
            }
        }
    }

    private companion object {
        const val NOW = 1_766_900_000_000L
    }
}
