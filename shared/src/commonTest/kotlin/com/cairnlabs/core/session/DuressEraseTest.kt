package com.cairnlabs.core.session

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.WrongCredentialException
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.unlock.FakeFingerprint
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.UnlockFlow
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P15.2c: the duress erase in the session (spec §13 steps 3, 5, 6; V-5), driven
 * the way the app drives it: the unlock screen's [UnlockFlow], the [LockManager]'s
 * background and foreground events, and [DuressErase] on a worker queue.
 */
class DuressEraseTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val platform = FakeUnlockPlatform()
    private val decoyPin = "58392047".encodeToByteArray()
    private val duressPin = "46461739".encodeToByteArray()
    private fun decoyPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() })

    private val ownerPhotos = (1..3).map { AppVaults.content(5_000 + it * 700, it) }
    private val decoyPhotos = (4..5).map { AppVaults.content(3_000 + it * 500, it) }

    private val noBackup = MemoryFileSystem()
    private val sets = BackupSets(BackupSetStore(noBackup), clock = { 1_763_300_000_000L })

    /** The vault's worker, run by hand, so a test sees what runs when. */
    private class Worker {
        val tasks = ArrayDeque<() -> Unit>()
        fun post(task: () -> Unit) {
            tasks += task
        }
        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst()()
        }
    }

    private fun containers(fs: VaultFileSystem): Set<String> = listOf("vault/files", "vault/thumbs", "vault/inbox").flatMap { d ->
        if (fs.isDirectory(d)) fs.list(d).map { "$d/$it" } else emptyList()
    }.toSet()

    /** The owner (PIN pad first) with 3 photos, the fingerprint and a backup set; a decoy with 2; a duress PIN. Returns the disk and the decoy's containers. */
    private fun family(): Pair<MemoryFileSystem, Set<String>> {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            for (p in ownerPhotos) v.addItem(AppVaults.photo(), AppVaults.source(p), AppVaults.content(200, 9))
            decoyPhrase().use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
            v.setDuressSecret(duressPin, AppVaults.hardware)
            v.enableFingerprint(TestVaultsV2::fakeSeal)
            sets.startSet(v)
        }
        val ownerOnly = containers(fs)
        open(fs, decoyPin).use { d -> for (p in decoyPhotos) d.addItem(AppVaults.photo(), AppVaults.source(p), AppVaults.content(200, 8)) }
        return fs to (containers(fs) - ownerOnly)
    }

    private fun open(fs: VaultFileSystem, secret: ByteArray) = VaultStoreV2(fs).unlock(secret, AppVaults.hardware)

    /** The unlock screen, as the app runs it: counted, with the install's fingerprint. */
    private fun unlockFlow(fs: VaultFileSystem, onUnlocked: (UnlockedVaultV2) -> Unit) =
        UnlockFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { v, _ -> onUnlocked(v) }, fingerprint = FakeFingerprint(on = true))
            .also { it.start() }

    private fun unlockThroughApp(fs: VaultFileSystem, secret: ByteArray): UnlockedVaultV2 {
        var opened: UnlockedVaultV2? = null
        unlockFlow(fs) { opened = it }.submit(SecretBytes.of(secret))
        return assertNotNull(opened, "it opened")
    }

    /** The app's session: a lock manager on a fixed clock whose after-unlock is the backup set's (App), and the erase on [worker]. */
    private inner class Session(fs: VaultFileSystem, val worker: Worker = Worker()) {
        val manager = LockManager(clock = { 1_000L }, background = { it() }, afterUnlock = { sets.afterUnlock(it) })
        /** How often the erase told the platform it was running (P23.9). */
        var erasing = 0
        val erase = DuressErase(fs, worker::post, onErasing = { erasing++ }).also { it.attach(manager) }

        /** Unlocked through the unlock screen, handed to the lock manager, the gallery drawn. */
        fun unlock(fs: VaultFileSystem, secret: ByteArray): UnlockedVaultV2 {
            val v = unlockThroughApp(fs, secret)
            manager.unlocked(v)
            erase.galleryShown(v)
            return v
        }
    }

    private fun readAll(v: UnlockedVaultV2) = v.items.map { AppVaults.readAll(v, it).toList() }.toSet()

    /**
     * Behaviours 1, 2 and 7: the duress PIN opens the decoy with its own photos; the owner's
     * secret, phrase and fingerprint open nothing; nothing is deleted while the app is on
     * screen (a lock there included); once it has left, every container the decoy cannot
     * open is gone and the decoy's are all there. The backup set is forgotten.
     */
    @Test
    fun theDuressPinOpensTheDecoyAndTheEraseWaitsUntilTheAppHasLeft() {
        val (fs, decoyOwn) = family()
        val all = containers(fs)
        assertTrue(all.size > decoyOwn.size)
        assertNotNull(BackupSetStore(noBackup).read())
        val s = Session(fs)

        val v = s.unlock(fs, duressPin)
        assertTrue(v.openedByDuress)
        assertEquals(decoyPhotos.map { it.toList() }.toSet(), readAll(v), "the gallery shows the decoy's items")
        // Step 1 is done: nothing of the owner opens any more (behaviour 1).
        assertFailsWith<WrongCredentialException> { open(fs, AppVaults.pattern) }
        AppVaults.phrase().use { p -> assertFailsWith<WrongCredentialException> { VaultStoreV2(fs).unlockWithPhrase(p) } }
        assertFails { VaultStoreV2(fs).unlockWithFingerprint(TestVaultsV2.fakeOpen(fs)).close() }
        // W-7: the Keystore key is kept, so the unlock screen still offers the fingerprint.
        assertEquals(0, platform.biometricKeysDeleted)
        assertTrue(unlockFlow(fs) {}.fingerprintOffered)
        // Behaviour 7: the backup set is forgotten; nothing is left to seal at the lock.
        assertNull(BackupSetStore(noBackup).read())
        assertFalse(sets.owns(v))
        assertNull(sets.sealAtLock(v))

        assertEquals(all, containers(fs), "nothing deleted before the gallery's first frame")
        s.worker.runAll()
        assertTrue(v.manifest.erasePending, "step 3 ran after the first frame")
        assertEquals(all, containers(fs), "nor while the gallery is on screen")
        s.erase.galleryShown(v)
        assertTrue(s.worker.tasks.isEmpty(), "once per open vault")

        s.manager.lockNow()
        s.worker.runAll()
        assertEquals(all, containers(fs), "a lock on screen deletes nothing: the unlock screen is still the app on screen")

        s.manager.onBackground()
        s.worker.runAll()
        assertEquals(decoyOwn, containers(fs), "left: every container the decoy cannot open is gone, and the decoy's are all there")

        s.manager.onForeground()
        val again = s.unlock(fs, decoyPin)
        s.worker.runAll()
        assertTrue(again.manifest.duressSpent, "nothing was left, so the slot is spent")
        assertEquals(decoyPhotos.map { it.toList() }.toSet(), readAll(again))
        s.manager.lockNow()

        // Behaviour 4: spent, the duress PIN opens the decoy and erases nothing more.
        val spent = s.unlock(fs, duressPin)
        assertFalse(spent.duressEraseDue)
        s.worker.runAll()
        s.manager.onBackground()
        s.worker.runAll()
        assertEquals(decoyOwn, containers(fs))
    }

    /** V-5: back on screen part-way, the erase stops before its next container, and finishes at the next leave. */
    @Test
    fun theEraseStopsWhenTheAppComesBackAndFinishesAtTheNextLeave() {
        val (base, decoyOwn) = family()
        var deletes = 0
        lateinit var s: Session
        val watched = object : VaultFileSystem by base {
            override fun delete(path: String) {
                base.delete(path)
                if (++deletes == 2) s.manager.onForeground() // the owner opens the app again mid-way
            }
        }
        s = Session(watched)
        s.unlock(base, duressPin)
        s.worker.runAll()
        s.manager.onBackground()
        s.worker.runAll()
        val left = containers(base)
        assertEquals(2, deletes, "two containers, then back on screen")
        assertTrue(left.size > decoyOwn.size, "stopped part-way")
        assertTrue(left.containsAll(decoyOwn))
        s.manager.onBackground()
        s.worker.runAll()
        assertEquals(decoyOwn, containers(base), "finished at the next leave")
    }

    /**
     * Behaviour 3: a kill at any step of step 5 (and of the decoy unlock before it). The
     * launch sweep, then the next unlock of the decoy and a leave, finish it; the next
     * unlock marks the slot spent. The decoy is whole throughout.
     */
    @Test
    fun aKillDuringTheEraseIsFinishedByTheNextDecoyUnlock() {
        val (fs, decoyOwn) = family()
        // The duress session up to step 3, then killed before the app ever left the screen.
        val first = Session(fs)
        first.unlock(fs, duressPin)
        first.worker.runAll()
        val afterStep3 = fs.copy()

        val op = { d: VaultFileSystem ->
            val s = Session(d, Worker())
            s.unlock(d, decoyPin)
            s.worker.runAll()
            s.manager.onBackground()
            s.worker.runAll()
        }
        val counting = CrashingFileSystem(afterStep3.copy())
        op(counting)
        assertTrue(counting.steps > 0)
        for (k in 1..counting.steps) {
            val disk = afterStep3.copy()
            killedAt(op, disk, k)
            recoverAndCheck(disk, decoyOwn, "kill before step $k of ${counting.steps}", using = decoyPin)
        }
    }

    /**
     * Behaviour 3, the other half: a crash anywhere in the duress unlock and its session.
     * Before step 1 the owner still has everything; between steps 1 and 3 the owner's files
     * stay, unreadable, until the duress PIN is used again; after step 3 any decoy unlock
     * finishes. Whichever, the decoy opens with its photos.
     */
    @Test
    fun aCrashAnywhereInTheDuressSessionIsFinishedLater() {
        val (fs, decoyOwn) = family()
        val op = { d: VaultFileSystem ->
            val s = Session(d, Worker())
            s.unlock(d, duressPin)
            s.worker.runAll()
            s.manager.onBackground()
            s.worker.runAll()
        }
        val counting = CrashingFileSystem(fs.copy())
        op(counting)
        val outcomes = mutableSetOf<String>()
        for (k in 1..counting.steps) {
            val disk = fs.copy()
            killedAt(op, disk, k)
            val where = "crash before step $k of ${counting.steps}"
            VaultStoreV2(disk).launchSweep()
            val ownerOpens = try {
                open(disk, AppVaults.pattern).use { assertEquals(ownerPhotos.map { it.toList() }.toSet(), readAll(it), where) }
                true
            } catch (_: WrongCredentialException) {
                false
            }
            if (ownerOpens) {
                outcomes += "before step 1"
                open(disk, decoyPin).use { assertEquals(decoyPhotos.map { it.toList() }.toSet(), readAll(it), where) }
                continue
            }
            // Opening finishes what it can (spent, if a swallowed "death" let the erase run to the end).
            val pending = open(disk.copy(), decoyPin).use { it.manifest.erasePending || it.manifest.duressSpent }
            outcomes += if (pending) "after step 3" else "between steps 1 and 3"
            if (!pending) {
                // A decoy unlock and a leave erase nothing yet: the owner's files stay, unreadable (§13).
                val s = Session(disk)
                s.unlock(disk, decoyPin)
                s.worker.runAll()
                s.manager.onBackground()
                s.worker.runAll()
                assertTrue(containers(disk).size > decoyOwn.size, where)
                recoverAndCheck(disk, decoyOwn, where, using = duressPin)
            } else {
                recoverAndCheck(disk, decoyOwn, where, using = decoyPin)
            }
        }
        assertEquals(setOf("before step 1", "between steps 1 and 3", "after step 3"), outcomes)
    }

    /**
     * Runs [op] on [disk], dying before its step [k]. The unlock's own counter swallows a
     * failure of its last write (the count put back, `AttemptCounter.guess`), so a "death"
     * there is a failed write the run goes on from: a state the phone can reach too.
     */
    private fun killedAt(op: (VaultFileSystem) -> Unit, disk: MemoryFileSystem, k: Int) {
        try {
            op(CrashingFileSystem(disk, k))
        } catch (_: SimulatedCrash) {
            // The app died here.
        }
    }

    /** A new process: the launch sweep, an unlock with [using], the gallery, a leave; then a decoy unlock finds the slot spent. */
    private fun recoverAndCheck(disk: MemoryFileSystem, decoyOwn: Set<String>, where: String, using: ByteArray) {
        VaultStoreV2(disk).launchSweep()
        val s = Session(disk)
        val v = s.unlock(disk, using)
        assertEquals(decoyPhotos.map { it.toList() }.toSet(), readAll(v), where)
        s.worker.runAll()
        s.manager.onBackground()
        s.worker.runAll()
        assertEquals(decoyOwn, containers(disk), "$where: only the decoy's containers are left")
        s.manager.onForeground()
        val after = s.unlock(disk, decoyPin)
        assertTrue(after.manifest.duressSpent, where)
        assertFalse(after.duressEraseDue, where)
        assertEquals(decoyPhotos.map { it.toList() }.toSet(), readAll(after), where)
        s.manager.lockNow()
        assertFailsWith<WrongCredentialException>(where) { open(disk, AppVaults.pattern) }
    }

    /** A file system that records every call that changes the disk, by name. */
    private class Recording(private val d: VaultFileSystem) : VaultFileSystem by d {
        val ops = mutableListOf<String>()
        override fun openWrite(path: String): FileSink = d.openWrite(path).also { ops += "openWrite $path" }
        override fun writeDurably(path: String, bytes: ByteArray) = d.writeDurably(path, bytes).also { ops += "writeDurably $path" }
        override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) = d.overwriteDurably(path, position, bytes).also { ops += "overwrite $path" }
        override fun rename(from: String, to: String) = d.rename(from, to).also { ops += "rename $from $to" }
        override fun syncDirectory(path: String) = d.syncDirectory(path).also { ops += "syncDirectory $path" }
        override fun delete(path: String) = d.delete(path).also { ops += "delete $path" }
        override fun deleteRecursively(path: String) = d.deleteRecursively(path).also { ops += "deleteRecursively $path" }
        override fun createDirectories(path: String) = d.createDirectories(path).also { ops += "createDirectories $path" }
        override fun setModifiedTime(path: String, millis: Long): Boolean = d.setModifiedTime(path, millis).also { ops += "setModifiedTime $path" }
    }

    private fun minus(a: List<String>, b: List<String>): List<String> {
        val rest = a.toMutableList()
        for (x in b) rest.remove(x)
        return rest
    }

    /**
     * Behaviour 5: before the gallery, a duress unlock does what a plain decoy unlock does,
     * plus step 1's one header write, and nothing else: the same writes otherwise, the
     * same device-key calls, the same Argon2id runs. (Wall time is P15.7's, on the phones.)
     */
    @Test
    fun aDuressUnlockCostsADecoyUnlockPlusOneHeaderWrite() {
        val (fs, _) = family()
        fun cost(secret: ByteArray): Triple<List<String>, Int, Long> {
            val disk = Recording(fs.copy())
            var keyUses = 0
            platform.onKeyUse = { keyUses++ }
            val kdfBefore = VaultCrypto.passwordDerivations
            val v = unlockThroughApp(disk, secret)
            val kdf = VaultCrypto.passwordDerivations - kdfBefore
            platform.onKeyUse = {}
            v.close()
            return Triple(disk.ops.toList(), keyUses, kdf)
        }
        val decoy = cost(decoyPin)
        val duress = cost(duressPin)
        assertEquals(decoy.second to decoy.third, duress.second to duress.third, "the same device-key calls and Argon2id runs")
        assertEquals(1 to 1L, decoy.second to decoy.third)
        assertEquals(emptyList(), minus(decoy.first, duress.first), "nothing a decoy unlock writes is left out")
        assertEquals(
            listOf("writeDurably vault/tmp/vault.hdr", "rename vault/tmp/vault.hdr vault/vault.hdr", "syncDirectory vault", "setModifiedTime vault/vault.hdr").sorted(),
            minus(duress.first, decoy.first).sorted(),
            "one header write more, and nothing else",
        )
    }

    private fun deepPhrase() = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 3 + 9).toByte() })

    /** The decoy setup screen's flow, driven to its end with [pin] and a known phrase. */
    private fun setUpDecoyFromSettings(fs: VaultFileSystem, vault: UnlockedVaultV2, pin: ByteArray): com.cairnlabs.core.protection.DecoySetupFlow {
        val f = com.cairnlabs.core.protection.DecoySetupFlow(
            vault, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {}, newPhrase = ::deepPhrase,
        )
        f.start()
        f.begin()
        f.choose(UnlockKind.PIN)
        f.entered(SecretBytes.of(pin))
        if (f.step == com.cairnlabs.core.protection.DecoyStep.WARNINGS) f.useAnyway()
        f.confirmed(SecretBytes.of(pin))
        f.phraseWrittenDown()
        return f
    }

    /**
     * Fix round I1: a parent unlock never erases. While the erase is pending a decoy cannot be set up
     * in the decoy (its ordinary failure screen, the row still "Set up", as in any vault); once spent,
     * one can, and the vault's later unlocks and leaves leave it and its photo alone.
     */
    @Test
    fun aDecoySetUpAfterTheDuressIsNeverErasedByItsParent() {
        val (fs, decoyOwn) = family()
        val deepPin = "90901857".encodeToByteArray()
        val s = Session(fs)
        val d = s.unlock(fs, duressPin)
        s.worker.runAll()
        val midway = setUpDecoyFromSettings(fs, d, deepPin)
        assertEquals(com.cairnlabs.core.protection.DecoyStep.FAILED, midway.step)
        assertEquals(com.cairnlabs.core.protection.DecoyError.FAILED, midway.error, "the ordinary failure, nothing about an erase")
        assertEquals(com.cairnlabs.core.protection.DecoyStatus.NONE, com.cairnlabs.core.protection.ProtectionModel.of(d.manifest).decoy, "the row still says Set up")
        s.manager.onBackground()
        s.worker.runAll()
        assertEquals(decoyOwn, containers(fs))

        s.manager.onForeground()
        val parent = s.unlock(fs, decoyPin)
        s.worker.runAll()
        assertTrue(parent.manifest.duressSpent)
        assertEquals(com.cairnlabs.core.protection.DecoyStep.DONE, setUpDecoyFromSettings(fs, parent, deepPin).step, "spent: setup works")
        s.manager.lockNow()
        val deep = s.unlock(fs, deepPin)
        val deepPhoto = AppVaults.content(2_500, 7)
        deep.addItem(AppVaults.photo(), AppVaults.source(deepPhoto), null)
        s.manager.lockNow()
        val withDeep = containers(fs)

        repeat(2) {
            s.manager.onForeground()
            s.unlock(fs, decoyPin).also { assertEquals(com.cairnlabs.core.protection.DecoyStatus.ON, com.cairnlabs.core.protection.ProtectionModel.of(it.manifest).decoy) }
            s.worker.runAll()
            s.manager.onBackground()
            s.worker.runAll()
        }
        assertEquals(withDeep, containers(fs), "the parent's unlocks erased nothing")
        open(fs, deepPin).use { assertEquals(listOf(deepPhoto.toList()), it.items.map { i -> AppVaults.readAll(it, i).toList() }) }
    }

    /** Fix round M5: a list dropped by [DuressErase.forget] (auto-wipe, a new vault, a restore) deletes nothing. */
    @Test
    fun aForgottenListDeletesNothing() {
        val (fs, _) = family()
        val all = containers(fs)
        val s = Session(fs)
        s.unlock(fs, duressPin)
        s.worker.runAll()
        s.erase.forget()
        s.worker.runAll()
        s.manager.onBackground()
        s.worker.runAll()
        assertEquals(all, containers(fs))
    }

    /** P23.9: "Capture while locked" goes off with the erase, and only once the app has left the screen. */
    @Test
    fun theEraseSaysItRunsOnlyOffTheScreen() {
        val (fs, _) = family()
        val s = Session(fs)
        s.unlock(fs, duressPin)
        s.worker.runAll()
        s.manager.lockNow()
        s.worker.runAll()
        assertEquals(0, s.erasing, "nothing while the app is on screen")
        s.manager.onBackground()
        s.worker.runAll()
        assertEquals(1, s.erasing)

        val plain = Session(family().first)
        plain.manager.onBackground()
        plain.worker.runAll()
        assertEquals(0, plain.erasing)
    }

    /** A plain decoy unlock, with no erase pending, holds nothing and deletes nothing at the leave. */
    @Test
    fun aPlainDecoyUnlockErasesNothing() {
        val (fs, _) = family()
        val all = containers(fs)
        val s = Session(fs)
        s.unlock(fs, decoyPin)
        s.worker.runAll()
        s.manager.onBackground()
        s.worker.runAll()
        assertEquals(all, containers(fs))
        assertEquals(0, s.erasing, "and the platform is told nothing")
        assertNotNull(BackupSetStore(noBackup).read(), "nor forgets the owner's backup set")
        open(fs, AppVaults.pattern).use { assertEquals(3, it.items.size) }
    }

    /** P11.1b, plan §3.1: `pro` is not vault data; the duress erase leaves it, so the decoy shows the same status. */
    @Test
    fun theDuressEraseLeavesTheProFile() {
        val (fs, decoyOwn) = family()
        val pro = com.cairnlabs.core.pro.ProState(trialStartWall = 1_800_000_000_000, trialUsedMs = 5_000)
        com.cairnlabs.core.pro.ProStore(fs).write(pro)
        com.cairnlabs.core.pro.ProStore(noBackup).write(pro)
        val s = Session(fs)
        s.unlock(fs, duressPin)
        s.worker.runAll()
        s.manager.onBackground()
        s.worker.runAll()
        assertEquals(decoyOwn, containers(fs), "the erase ran")
        assertEquals(pro, com.cairnlabs.core.pro.ProStore(fs).read())
        assertEquals(pro, com.cairnlabs.core.pro.ProStore(noBackup).read())
    }
}
