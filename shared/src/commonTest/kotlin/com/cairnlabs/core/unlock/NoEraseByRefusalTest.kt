package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.LockoutV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.protection.DecoySetupFlow
import com.cairnlabs.core.protection.DecoyStep
import com.cairnlabs.core.protection.DuressSetupFlow
import com.cairnlabs.core.protection.DuressStep
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Change PIN, the decoy setup and the duress setup refuse what already opens something here, and a refusal never erases (Owner,
 * 2026-12-29): it raises the count to 10 at most, and from there brings the longest wait. Before, the 20th erased everything. Real
 * vaults, from the main one and from inside a decoy.
 */
class NoEraseByRefusalTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val platform = FakeUnlockPlatform()
    private val clock get() = platform.lockoutClock
    private var erased = 0

    private val pins = mapOf(
        "main" to "25803917", "decoy" to "58392047", "deep" to "90901857", "duress" to "46461739", "new" to "83920571", "wrong" to "71935208",
    ).mapValues { it.value.encodeToByteArray() }
    private val patterns = mapOf(
        "main" to byteArrayOf(0, 1, 2, 5, 8, 7), "decoy" to byteArrayOf(6, 3, 0, 1, 2, 5), "deep" to byteArrayOf(2, 1, 0, 3, 6, 7),
        "duress" to byteArrayOf(8, 7, 6, 3, 4, 5), "new" to byteArrayOf(6, 7, 8, 5, 4, 1, 0), "wrong" to byteArrayOf(0, 3, 6, 7, 8, 5),
    )

    private fun secrets(kind: UnlockKind) = if (kind == UnlockKind.PIN) pins else patterns
    private val vaults = listOf("main", "decoy", "deep")
    private fun phrase(who: String) = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * (3 + vaults.indexOf(who) * 2) + 1).toByte() })
    private fun photo(who: String) = AppVaults.content(3_000, seed = 1 + vaults.indexOf(who))
    private fun UnlockedVaultV2.keep(who: String) = addItem(AppVaults.photo(), AppVaults.source(photo(who)), null)
    private fun UnlockedVaultV2.holds(who: String) =
        assertEquals(photo(who).toList(), AppVaults.readAll(this, manifest.items.single()).toList(), "the photo of $who")

    private fun open(fs: VaultFileSystem, secret: ByteArray) = VaultStoreV2(fs).unlock(secret, AppVaults.hardware)

    /** The first [depth] of [vaults], each the decoy of the one before, with a photo in each and a duress secret over the main one's decoy. */
    private fun phone(kind: UnlockKind, depth: Int) = MemoryFileSystem().also { fs ->
        val s = secrets(kind)
        UnlockKindStore(fs).write(kind)
        phrase("main").use { VaultStoreV2(fs).create(s.getValue("main"), it, AppVaults.hardware, AppVaults.PARAMETERS, AppVaults.PARAMETERS) }.lock()
        for (i in 0 until depth) open(fs, s.getValue(vaults[i])).use { v ->
            v.keep(vaults[i])
            if (i + 1 < depth) phrase(vaults[i + 1]).use { v.setUpDecoy(s.getValue(vaults[i + 1]), it, AppVaults.hardware) }
            if (i == 0 && depth > 1) v.setDuressSecret(s.getValue("duress"), AppVaults.hardware)
        }
    }

    private enum class Place { CHANGE, DECOY, DURESS }

    /** [who] is open and chooses at [place] what opens [other], on a phone with [depth] vaults. */
    private class Case(val who: String, val place: Place, val other: String, val depth: Int) {
        override fun toString() = "$who, $place, the secret of $other"
    }

    private val cases = listOf(
        Case("main", Place.CHANGE, "decoy", 2), Case("main", Place.CHANGE, "duress", 2), Case("decoy", Place.CHANGE, "main", 2), Case("decoy", Place.CHANGE, "duress", 2),
        Case("main", Place.DECOY, "main", 1), Case("decoy", Place.DECOY, "main", 2), Case("decoy", Place.DECOY, "duress", 2),
        Case("main", Place.DURESS, "decoy", 2), Case("decoy", Place.DURESS, "main", 3), Case("decoy", Place.DURESS, "duress", 3),
    )

    private class Chooser(
        val flow: ChoosesNewSecret, val step: () -> Any, val enter: Any, val done: Any, val inUse: () -> Boolean, val remaining: () -> Long,
    )

    /** The page of [case], ready for the new secret, over the open [vault]. */
    private fun page(case: Case, fs: VaultFileSystem, vault: UnlockedVaultV2, kind: UnlockKind): Chooser = when (case.place) {
        Place.CHANGE -> {
            val f = ChangeSecretFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, vault, { it() }, { it() }, onDamaged = {})
            f.start()
            f.submitCurrent(SecretBytes.of(secrets(kind).getValue(case.who)))
            Chooser(f, { f.step }, ChangeStep.ENTER, ChangeStep.DONE, { f.inUse }, f::remainingMs)
        }
        Place.DECOY -> {
            val f = DecoySetupFlow(vault, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {})
            f.start()
            f.begin()
            Chooser(f, { f.step }, DecoyStep.ENTER, DecoyStep.PHRASE, { f.inUse }, f.status::remainingMs)
        }
        Place.DURESS -> {
            val f = DuressSetupFlow(vault, VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onDamaged = {})
            f.start()
            if (f.step == DuressStep.EXPLAIN) f.begin()
            Chooser(f, { f.step }, DuressStep.ENTER, DuressStep.DONE, { f.inUse }, f.status::remainingMs)
        }
    }

    private fun Chooser.choose(kind: UnlockKind, secret: ByteArray) {
        assertEquals(enter, step())
        flow.choose(kind)
        flow.entered(SecretBytes.of(secret))
        if (flow.warned) flow.useAnyway()
        flow.confirmed(SecretBytes.of(secret))
    }

    private fun counted(fs: VaultFileSystem) = VaultStoreV2(fs).readAttempts() as AttemptsState.Known
    private fun tried(fs: VaultFileSystem, n: Long) = VaultStoreV2(fs).writeAttempts(LockoutV2.wrongGuess(n, 0, clock))
    private fun files(fs: MemoryFileSystem) = fs.allFiles().associateWith { VaultCrypto.hash(fs.readBytes(it)).toList() }
    private fun vaultFiles(fs: MemoryFileSystem) = files(fs).filterKeys { "attempts" !in it && "tmp/" !in it }

    /** The count after a refusal with [n] tries used. */
    private fun after(n: Long) = maxOf(n, minOf(n + 1, 10L))

    /** The unlock screen with auto-wipe on and the real erase, once its wait is over. */
    private fun unlockScreen(fs: MemoryFileSystem, secret: ByteArray): UnlockedVaultV2? {
        var opened: UnlockedVaultV2? = null
        val f = UnlockFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { v, _ -> opened = v }, autoWipe = wipe(fs), onErased = { erased++ },
        ).also { it.start() }
        clock.sinceBoot += f.remainingMs()
        f.submit(SecretBytes.of(secret))
        return opened
    }

    private fun wipe(fs: MemoryFileSystem) = object : AutoWipe {
        override fun isArmed() = true
        override fun erase() = VaultEraser(fs, deleteKeys = {}).erase()
    }

    private val made = mutableMapOf<Pair<UnlockKind, Int>, MemoryFileSystem>()
    private fun copy(kind: UnlockKind, case: Case) = made.getOrPut(kind to case.depth) { phone(kind, case.depth) }.copy()

    private fun noRefusalErases(kind: UnlockKind) {
        val s = secrets(kind)
        for (n in listOf(0L, 10L, 19L)) for (case in cases) {
            val what = "$case, $n tries, $kind"
            val fs = copy(kind, case)
            tried(fs, n)
            open(fs, s.getValue(case.who)).use { v ->
                val before = vaultFiles(fs)
                val page = page(case, fs, v, kind)
                var count = n
                // Enough to pass the 20th from any of them.
                repeat(if (n == 0L) 21 else 3) {
                    page.choose(kind, s.getValue(case.other))
                    count = after(count)
                    assertTrue(page.inUse(), what)
                    assertEquals(page.enter, page.step(), what)
                    assertEquals(count, counted(fs).failedAttempts, what)
                    assertEquals(LockoutPolicy.delayAfter(count), page.remaining(), what)
                    if (count >= 10) assertEquals(LockoutPolicy.LONGEST_MS, page.remaining(), what)
                    clock.sinceBoot += page.remaining()
                }
                assertEquals(before, vaultFiles(fs), "nothing written: $what")
                assertEquals(0, erased, what)
                assertFalse(v.isLocked, what)
                // Another choice is taken, and the count is as before it.
                page.choose(kind, s.getValue("new"))
                assertEquals(page.done, page.step(), what)
                assertEquals(count, counted(fs).failedAttempts, what)
                assertEquals(0L, page.remaining(), what)
            }
            val now = if (case.place == Place.CHANGE) s + (case.who to s.getValue("new")) else s
            for (who in vaults.take(case.depth)) unlockScreen(fs, now.getValue(who))!!.use { it.holds(who) }
            assertEquals(0, erased, what)
        }
    }

    @Test
    fun noRefusalErasesWithPins() = noRefusalErases(UnlockKind.PIN)

    @Test
    fun norWithPatterns() = noRefusalErases(UnlockKind.PATTERN)

    /** The wait is the counter's own: it holds after the app was closed, and a restart of the phone starts it again in full. */
    @Test
    fun theWaitHoldsAfterTheAppWasClosedAndAfterARestart() {
        for (case in cases) {
            val fs = copy(UnlockKind.PIN, case)
            tried(fs, 9)
            open(fs, pins.getValue(case.who)).use { v -> page(case, fs, v, UnlockKind.PIN).choose(UnlockKind.PIN, pins.getValue(case.other)) }
            clock.sinceBoot += 600_000
            for (restarted in listOf(false, true)) {
                if (restarted) {
                    clock.boot = clock.boot!! + 1
                    clock.sinceBoot = 20_000
                }
                val left = LockoutPolicy.LONGEST_MS - if (restarted) 0 else 600_000
                assertNull(tryUnlock(fs, pins.getValue("main")), "the unlock screen waits too")
                open(fs, pins.getValue(case.who)).use { v -> // as the fingerprint does, which never waits
                    var looked = 0
                    platform.onKeyUse = { looked++ }
                    if (case.place == Place.CHANGE) {
                        val f = ChangeSecretFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, v, { it() }, { it() }, onDamaged = {}).also { it.start() }
                        f.submitCurrent(SecretBytes.of(pins.getValue(case.who)))
                        assertEquals(ChangeStep.CURRENT, f.step, "$case: not even the current one is looked at")
                        assertEquals(left, f.remainingMs())
                    } else {
                        val page = page(case, fs, v, UnlockKind.PIN)
                        assertEquals(left, page.remaining(), "$case, restarted $restarted")
                        page.choose(UnlockKind.PIN, pins.getValue("new"))
                        assertEquals(page.enter, page.step())
                        assertFalse(page.inUse(), "it was not looked at")
                    }
                    assertEquals(0, looked, "$case")
                    platform.onKeyUse = {}
                }
                assertEquals(10L, counted(fs).failedAttempts)
            }
        }
    }

    /** The right PIN at the unlock screen without waiting first. */
    private fun tryUnlock(fs: MemoryFileSystem, secret: ByteArray): UnlockedVaultV2? {
        var opened: UnlockedVaultV2? = null
        UnlockFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { v, _ -> opened = v }, autoWipe = wipe(fs), onErased = { erased++ })
            .also { it.start() }.submit(SecretBytes.of(secret))
        return opened
    }

    /** Wrong tries at the unlock screen: as before. They count on from where they were, the 20th erases, and a right PIN clears the count. */
    @Test
    fun wrongTriesAtTheUnlockScreenStillCountAndErase() {
        for (case in cases) {
            fun refused(n: Long) = copy(UnlockKind.PIN, case).also { fs ->
                tried(fs, n)
                open(fs, pins.getValue(case.who)).use { v -> page(case, fs, v, UnlockKind.PIN).choose(UnlockKind.PIN, pins.getValue(case.other)) }
            }
            val fs = refused(18)
            assertNull(unlockScreen(fs, pins.getValue("wrong")))
            assertEquals(19L to 0, counted(fs).failedAttempts to erased, "$case: refusals used up no try")
            assertNull(unlockScreen(fs, pins.getValue("wrong")))
            assertEquals(1, erased, "$case: the 20th wrong one")
            assertFalse(VaultStoreV2(fs).exists())
            erased = 0
            val right = refused(18)
            unlockScreen(right, pins.getValue("main"))!!.lock()
            assertEquals(0L, counted(right).failedAttempts)
        }
    }

    /**
     * What is on the phone after a refusal is what an ordinary wrong try leaves, at the unlock screen or with a wrong current PIN here:
     * nothing says that another vault or a duress PIN is there. From 10 on it is compared with the wrong try that ended on that count.
     * With "Unlock history" or the photo after wrong tries on, a wrong try at the unlock screen also leaves a sealed note or photo in the
     * inbox. A refusal leaves none, and neither does a wrong current PIN here, so a count without a note does not say which it was.
     */
    @Test
    fun theFilesLookAsAfterAnOrdinaryWrongTry() {
        for (n in (0L..11L) + 19L) for (case in cases) {
            fun left(tries: Long, what: (MemoryFileSystem, UnlockedVaultV2) -> Unit): Pair<Map<String, List<Byte>>, List<String>> {
                val fs = copy(UnlockKind.PIN, case)
                tried(fs, tries)
                clock.sinceBoot += 5_000
                open(fs, pins.getValue(case.who)).use { what(fs, it) }
                clock.sinceBoot -= 5_000
                return files(fs) to fs.list("").sorted() + fs.list("vault").sorted()
            }
            val refused = left(n) { fs, v ->
                val page = page(case, fs, v, UnlockKind.PIN)
                page.choose(UnlockKind.PIN, pins.getValue(case.other))
                assertTrue(page.inUse(), "$case")
            }
            val before = if (n < 10) n else n - 1
            assertEquals(left(before) { fs, _ -> assertNull(tryUnlock(fs, pins.getValue("wrong"))) }, refused, "$case, $n, the unlock screen")
            assertEquals(
                left(before) { fs, v ->
                    ChangeSecretFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, v, { it() }, { it() }, onDamaged = {}).run {
                        start()
                        submitCurrent(SecretBytes.of(pins.getValue("wrong")))
                        assertTrue(wrong)
                    }
                },
                refused, "$case, $n, a wrong current PIN",
            )
        }
    }

    /** Killed at every write: the count is the one before or the one after, the vaults are untouched, and the next unlock opens them. */
    @Test
    fun aKillAtAnyWriteErasesNothing() {
        for (n in listOf(0L, 9L, 19L)) for (case in cases) {
            var at = 1
            while (true) {
                val fs = copy(UnlockKind.PIN, case)
                tried(fs, n)
                val crashing = CrashingFileSystem(fs)
                val v = open(crashing, pins.getValue(case.who))
                val before = vaultFiles(fs)
                val page = page(case, crashing, v, UnlockKind.PIN)
                crashing.crashAtStep = crashing.steps + at
                val died = runCatching { page.choose(UnlockKind.PIN, pins.getValue(case.other)) }.exceptionOrNull()
                v.lock()
                if (died == null) {
                    assertTrue(page.inUse() && at > 1, "every write was cut once")
                    break
                }
                assertTrue(died is SimulatedCrash, "$died")
                assertTrue(counted(fs).failedAttempts in n..after(n), "$case, $n tries, step $at")
                assertEquals(before, vaultFiles(fs), "$case, $n tries, step $at")
                for (who in vaults.take(case.depth)) unlockScreen(fs, pins.getValue(who))!!.use { it.holds(who) }
                at++
            }
        }
        assertEquals(0, erased)
    }

    /** A counter that is missing or damaged is 10 tries and the longest wait, as everywhere; it erases nothing and ends. */
    @Test
    fun withoutACounterNothingIsErased() {
        for (case in cases) for (lose in listOf<(MemoryFileSystem) -> Unit>({ it.delete("vault/vault.attempts") }, { it.writeDurably("vault/vault.attempts", ByteArray(32) { 9 }) })) {
            val fs = copy(UnlockKind.PIN, case)
            open(fs, pins.getValue(case.who)).use { v ->
                val page = page(case, fs, v, UnlockKind.PIN)
                lose(fs)
                page.choose(UnlockKind.PIN, pins.getValue(case.other))
                assertFalse(page.inUse(), "the wait comes first")
                assertEquals(LockoutPolicy.LONGEST_MS, page.remaining())
                clock.sinceBoot += page.remaining()
                page.choose(UnlockKind.PIN, pins.getValue(case.other))
                assertTrue(page.inUse())
                assertEquals(10L, counted(fs).failedAttempts)
            }
            unlockScreen(fs, pins.getValue(case.who))!!.use { it.holds(case.who) }
        }
        assertEquals(0, erased)
    }
}
