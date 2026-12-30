package com.cairnlabs.core.unlock

import com.cairnlabs.core.crypto.Argon2idCalibration
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.FakeHardwareSecret
import com.cairnlabs.core.engine.VaultEraser
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.LockoutV2
import com.cairnlabs.core.engine.v2.RepairResultV2
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.AttemptsState
import com.cairnlabs.core.format.v2.SlotRole
import com.cairnlabs.core.format.v2.SlotTable
import com.cairnlabs.core.format.v2.V2
import com.cairnlabs.core.io.CrashingFileSystem
import com.cairnlabs.core.io.FailingFileSystem
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SimulatedCrash
import com.cairnlabs.core.io.VaultFileSystem
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forgot PIN" refuses a new pattern or PIN that already opens something else here, and a refusal never erases (Owner,
 * 2026-12-29). Before, it took the duress PIN of before as the new one, and the next unlock erased the vault. Real vaults:
 * the main one, its decoy, the decoy's own decoy, and a duress secret over each of the two.
 */
class RepairChoiceTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val platform = FakeUnlockPlatform()
    private val repaired = mutableListOf<RepairResultV2>()
    private val handedOut = mutableListOf<SecretBytes>()
    private var counterDamaged = 0

    private val pins = mapOf(
        "main" to "25803917", "decoy" to "58392047", "deep" to "90901857", "duress" to "46461739", "deep duress" to "73730291", "new" to "83920571",
    ).mapValues { it.value.encodeToByteArray() }
    private val patterns = mapOf(
        "main" to byteArrayOf(0, 1, 2, 5, 8, 7), "decoy" to byteArrayOf(6, 3, 0, 1, 2, 5), "deep" to byteArrayOf(2, 1, 0, 3, 6, 7),
        "duress" to byteArrayOf(8, 7, 6, 3, 4, 5), "deep duress" to byteArrayOf(8, 5, 2, 1, 4, 3), "new" to byteArrayOf(6, 7, 8, 5, 4, 1, 0),
    )
    private val vaults = listOf("main", "decoy", "deep")

    private fun secrets(kind: UnlockKind) = if (kind == UnlockKind.PIN) pins else patterns

    private fun phrase(who: String) = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * (3 + vaults.indexOf(who) * 2) + 1).toByte() })
    private fun words(who: String) = phrase(who).use { it.words() }
    private fun photo(who: String) = AppVaults.content(3_000, seed = 1 + vaults.indexOf(who))
    private fun UnlockedVaultV2.keep(who: String) = addItem(AppVaults.photo(), AppVaults.source(photo(who)), null)

    private val areas = mutableMapOf<String, Int>()

    /** The three vaults, with a photo in each. Made once for each kind; every use is a copy. */
    private fun phone(kind: UnlockKind = UnlockKind.PIN): MemoryFileSystem {
        val s = secrets(kind)
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(kind)
        phrase("main").use { VaultStoreV2(fs).create(s.getValue("main"), it, AppVaults.hardware, AppVaults.PARAMETERS, AppVaults.PARAMETERS) }.use { v ->
            areas["main"] = v.area
            v.keep("main")
            phrase("decoy").use { v.setUpDecoy(s.getValue("decoy"), it, AppVaults.hardware) }
            v.setDuressSecret(s.getValue("duress"), AppVaults.hardware)
        }
        open(fs, s.getValue("decoy")).use { v ->
            areas["decoy"] = v.area
            v.keep("decoy")
            phrase("deep").use { v.setUpDecoy(s.getValue("deep"), it, AppVaults.hardware) }
            v.setDuressSecret(s.getValue("deep duress"), AppVaults.hardware)
        }
        open(fs, s.getValue("deep")).use { v ->
            areas["deep"] = v.area
            v.keep("deep")
        }
        return fs
    }

    private fun open(fs: VaultFileSystem, secret: ByteArray) = VaultStoreV2(fs).unlock(secret, AppVaults.hardware)

    private fun flow(
        fs: VaultFileSystem, wait: RefusedChoiceWait = RefusedChoiceWait(), reason: RepairReason = RepairReason.FORGOT, worker: (() -> Unit) -> Unit = { it() },
    ) = RepairFlow(
        VaultStoreV2(fs), UnlockKindStore(fs), platform, worker, { it() },
        { Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true) }, reason,
        onRepaired = { repaired += it }, onCounterDamaged = { counterDamaged++ }, refusedWait = wait,
    ).also { it.start() }

    private fun secret(bytes: ByteArray) = SecretBytes.of(bytes).also { handedOut += it }

    private fun RepairFlow.choose(kind: UnlockKind, bytes: ByteArray) {
        assertEquals(RepairStep.ENTER, step)
        choose(kind)
        entered(secret(bytes))
        if (step == RepairStep.WARNINGS) useAnyway()
        assertEquals(RepairStep.CONFIRM, step)
        confirmed(secret(bytes))
    }

    private fun counted(fs: VaultFileSystem) = VaultStoreV2(fs).readAttempts() as AttemptsState.Known
    private fun tried(fs: VaultFileSystem, n: Long) = VaultStoreV2(fs).writeAttempts(LockoutV2.wrongGuess(n, 0, platform.lockoutClock))

    /** Everything a refusal may not touch: all but the counter. */
    private fun vaultFiles(fs: MemoryFileSystem) =
        fs.allFiles().filter { "attempts" !in it }.associateWith { VaultCrypto.hash(fs.readBytes(it)).toList() }

    private fun UnlockedVaultV2.holds(who: String) =
        assertEquals(photo(who).toList(), AppVaults.readAll(this, manifest.items.single()).toList(), "the photo of $who")

    // ---- 1: what is refused, and what is not ---------------------------------------------------

    private fun everythingElseIsRefused(kind: UnlockKind) {
        val s = secrets(kind)
        val made = phone(kind)
        for (who in vaults) {
            val fs = made.copy()
            val before = vaultFiles(fs)
            val f = flow(fs)
            f.phraseEntered(words(who))
            val others = s.keys - who - "new"
            others.forEachIndexed { i, other ->
                f.choose(kind, s.getValue(other))
                assertEquals(RepairStep.ENTER, f.step, "$who takes the secret of $other")
                assertTrue(f.inUse, "Change PIN's words")
                assertFalse(f.choice.hasFirst)
                assertTrue(handedOut.all { it.isClosed }, "the refused one is wiped")
                assertEquals(i + 1L, counted(fs).failedAttempts, "counted as a wrong guess")
                assertEquals(before, vaultFiles(fs), "nothing written")
            }
            assertTrue(repaired.isEmpty())

            // Another choice goes through, and what is unlocked next erases nothing.
            f.choose(kind, s.getValue("new"))
            repaired.removeAt(0).vault.use { it.holds(who) }
            assertEquals(0L, counted(fs).failedAttempts, "a repair clears the count, as before")
            open(fs, s.getValue("new")).use { v ->
                assertFalse(v.openedByDuress)
                v.holds(who)
            }
            for (other in vaults - who) open(fs, s.getValue(other)).use { it.holds(other) }
            open(fs, s.getValue("new")).use { it.holds(who) }
        }
    }

    @Test
    fun aPinThatOpensAnythingElseIsRefusedInEveryVault() = everythingElseIsRefused(UnlockKind.PIN)

    @Test
    fun andAPattern() = everythingElseIsRefused(UnlockKind.PATTERN)

    /** The fault as it was: the duress secret of before chosen as the new one, and then the next unlock with what was set. */
    @Test
    fun whatIsSetNeverErasesAtTheNextUnlock() {
        for (kind in listOf(UnlockKind.PIN, UnlockKind.PATTERN)) for ((who, duress) in listOf("main" to "duress", "decoy" to "deep duress")) {
            val s = secrets(kind)
            val fs = phone(kind)
            val f = flow(fs)
            f.phraseEntered(words(who))
            f.choose(kind, s.getValue(duress))
            val set = if (f.inUse) "new" else duress
            if (f.inUse) f.choose(kind, s.getValue(set))
            repaired.removeAt(0).vault.lock()
            open(fs, s.getValue(set)).lock() // the old code: the erase of the vault that was just repaired
            phrase(who).use { VaultStoreV2(fs).unlockWithPhrase(it) }.use { it.holds(who) }
        }
    }

    /** Its own old one: "Forgot PIN" with a PIN that came back to mind, or a damage that brought the owner here. */
    @Test
    fun theVaultsOwnOldOneStaysAllowed() {
        for (kind in listOf(UnlockKind.PIN, UnlockKind.PATTERN)) {
            val s = secrets(kind)
            val made = phone(kind)
            for (who in vaults) {
                val fs = made.copy()
                val f = flow(fs)
                f.phraseEntered(words(who))
                f.choose(kind, s.getValue(who))
                repaired.removeAt(0).vault.lock()
                for (any in vaults) open(fs, s.getValue(any)).use { it.holds(any) }
            }
        }
    }

    /** §3.5: an old PIN that already opens a second place, here from a "Forgot PIN" of before this rule, is not taken again. */
    @Test
    fun butNotWhenItAlsoOpensSomethingElse() {
        val fs = phone()
        open(fs, pins.getValue("main")).use { it.changeUnlockSecret(pins.getValue("duress"), AppVaults.hardware) } // no check in the engine
        val f = flow(fs)
        f.phraseEntered(words("main"))
        f.choose(UnlockKind.PIN, pins.getValue("duress"))
        assertTrue(f.inUse)
        f.choose(UnlockKind.PIN, pins.getValue("new"))
        repaired.single().vault.lock()
        open(fs, pins.getValue("new")).use { it.holds("main") }
    }

    /** The index is lost and no vault knows another any more: the places still tell. */
    @Test
    fun theSameAfterALostIndex() {
        val fs = phone()
        fs.writeDurably("vault/index", ByteArray(fs.readBytes("vault/index").size) { 7 })
        for (who in listOf("main", "decoy")) {
            val f = flow(fs, reason = RepairReason.DAMAGED)
            f.phraseEntered(words(who))
            for (other in listOf("duress", if (who == "main") "decoy" else "main")) {
                f.choose(UnlockKind.PIN, pins.getValue(other))
                assertTrue(f.inUse, "$who takes the secret of $other")
            }
            f.choose(UnlockKind.PIN, pins.getValue(who))
            repaired.removeAt(0).vault.lock()
        }
        for (who in listOf("main", "decoy")) open(fs, pins.getValue(who)).use { it.holds(who) }
    }

    /** Refused before the question about photos that do not open: nothing is told or written first. */
    @Test
    fun itIsRefusedBeforeAnythingIsSaidOfDamagedPhotos() {
        val fs = phone()
        val photo = open(fs, pins.getValue("main")).use { it.paths.blob(it.manifest.items.single().id) }
        fs.writeDurably(photo, fs.readBytes(photo).also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        val before = vaultFiles(fs)
        val f = flow(fs, reason = RepairReason.DAMAGED)
        f.phraseEntered(words("main"))
        f.choose(UnlockKind.PIN, pins.getValue("duress"))
        assertTrue(f.inUse)
        assertEquals(before, vaultFiles(fs))
        // An answer that is not a refusal ends the choosing: the next guess needs the words again.
        f.choose(UnlockKind.PIN, pins.getValue("new"))
        assertEquals(RepairStep.CONSENT, f.step)
        f.entered(secret(pins.getValue("decoy")))
        assertEquals(RepairStep.CONSENT, f.step)
        assertFalse(f.back(), "only Cancel")
        f.onBackground()
        assertEquals(RepairStep.PHRASE, f.step)
        assertTrue(handedOut.all { it.isClosed })
    }

    @Test
    fun aPlaceThatCannotBeReadRefusesNobodyAndADamagedHeaderStillRefuses() {
        fun damaged(who: String, role: SlotRole) = phone().also { fs ->
            val header = fs.readBytes("vault/vault.hdr")
            val at = 96 + SlotTable.index(areas.getValue(who), role) * V2.SLOT_BYTES + 30
            header[at] = (header[at] + 1).toByte()
            fs.writeDurably("vault/vault.hdr", header)
        }
        // The decoy's place is gone: its PIN opens nothing, and stays the main vault's alone.
        val fs = damaged("decoy", SlotRole.UNLOCK)
        val f = flow(fs, reason = RepairReason.DAMAGED)
        f.phraseEntered(words("main"))
        f.choose(UnlockKind.PIN, pins.getValue("duress"))
        assertTrue(f.inUse, "the duress place reads well in a damaged header")
        f.choose(UnlockKind.PIN, pins.getValue("decoy"))
        repaired.removeAt(0).vault.lock()
        open(fs, pins.getValue("decoy")).use { it.holds("main") }
        // The vault's own place is gone, and its old PIN is chosen again.
        val own = damaged("main", SlotRole.UNLOCK)
        val g = flow(own, reason = RepairReason.DAMAGED)
        g.phraseEntered(words("main"))
        g.choose(UnlockKind.PIN, pins.getValue("main"))
        repaired.removeAt(0).vault.lock()
        open(own, pins.getValue("main")).use { it.holds("main") }
    }

    // ---- 2: a refusal never erases ---------------------------------------------------------------

    /** The unlock screen, with the real erase behind the auto-wipe. */
    private var erased = 0

    private fun unlockScreen(fs: MemoryFileSystem, secret: ByteArray, armed: Boolean): UnlockedVaultV2? {
        var opened: UnlockedVaultV2? = null
        val f = UnlockFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { v, _ -> opened = v },
            autoWipe = object : AutoWipe {
                override fun isArmed() = armed
                override fun erase() = VaultEraser(fs, deleteKeys = {}).erase()
            },
            onErased = { erased++ },
        ).also { it.start() }
        platform.lockoutClock.sinceBoot += f.remainingMs()
        f.submit(secret(secret))
        return opened
    }

    @Test
    fun aRefusalNeverErasesWithNoneTenOrNineteenTriesUsed() {
        val made = phone()
        for (armed in listOf(true, false)) for (n in listOf(0L, 8L, 9L, 10L, 19L)) for (other in listOf("duress", "decoy")) {
            val fs = made.copy()
            // As the unlock screen leaves it: the last wrong try's own delay still runs.
            VaultStoreV2(fs).writeAttempts(LockoutV2.wrongGuess(n, LockoutPolicy.delayAfter(n), platform.lockoutClock))
            val before = vaultFiles(fs)
            val f = flow(fs)
            assertEquals(0L, f.status.remainingMs(), "wrong tries at the unlock screen hold no words back (§11)")
            f.phraseEntered(words("main"))
            f.choose(UnlockKind.PIN, pins.getValue(other))
            val what = "$n tries, armed $armed, $other"
            assertTrue(f.inUse, what)
            assertEquals(before, vaultFiles(fs), what)
            assertTrue(handedOut.all { it.isClosed }, what)
            val now = counted(fs)
            if (n >= 9L) {
                assertEquals(maxOf(n, 10L), now.failedAttempts, "up to 10 and no further, and never lower: $what")
                assertEquals(RepairStep.PHRASE, f.step, "the twelve words again: $what")
                assertEquals(LockoutPolicy.LONGEST_MS, f.status.remainingMs(), what)
            } else {
                assertEquals(n + 1, now.failedAttempts, what)
                assertEquals(RepairStep.ENTER, f.step, what)
                assertEquals(LockoutPolicy.delayAfter(n + 1), f.status.remainingMs(), what)
            }
            f.dispose()
            // The next unlock, with the PIN that was refused if it is a vault's, erases nothing.
            for (who in listOf("decoy", "main")) unlockScreen(fs, pins.getValue(who), armed)!!.use { it.holds(who) }
            assertEquals(0, erased, what)
        }
    }

    @Test
    fun atTheLimitItGoesOnWithTheWaitAndTheWordsEachTime() {
        val fs = phone()
        tried(fs, 8)
        val f = flow(fs)
        f.phraseEntered(words("decoy"))
        f.choose(UnlockKind.PIN, pins.getValue("main"))
        assertEquals(9L, counted(fs).failedAttempts)
        assertEquals(RepairStep.ENTER, f.step)
        repeat(3) {
            platform.lockoutClock.sinceBoot += f.status.remainingMs()
            if (f.step == RepairStep.PHRASE) f.phraseEntered(words("decoy"))
            f.choose(UnlockKind.PIN, pins.getValue("main"))
            assertEquals(10L, counted(fs).failedAttempts)
            assertEquals(RepairStep.PHRASE, f.step)
            assertTrue(f.inUse && f.status.remainingMs() == LockoutPolicy.LONGEST_MS)
        }
        // With the auto-wipe off the count can be past the erase's, and it is the same.
        tried(fs, 25)
        platform.lockoutClock.sinceBoot += f.status.remainingMs()
        f.phraseEntered(words("decoy"))
        f.choose(UnlockKind.PIN, pins.getValue("main"))
        assertEquals(25L, counted(fs).failedAttempts)
        assertEquals(RepairStep.PHRASE, f.step)
        platform.lockoutClock.sinceBoot += f.status.remainingMs()
        f.phraseEntered(words("decoy"))
        assertFalse(f.inUse, "said once")
        f.choose(UnlockKind.PIN, pins.getValue("new"))
        repaired.single().vault.use { it.holds("decoy") }
    }

    /** Refusals use up none of the tries left: 18 wrong ones, then as many refusals as one likes, and the next wrong PIN is the 19th. */
    @Test
    fun aMistakeAtTheUnlockScreenAfterRefusalsErasesNothing() {
        val fs = phone()
        tried(fs, 18)
        val f = flow(fs)
        repeat(3) {
            f.phraseEntered(words("main"))
            f.choose(UnlockKind.PIN, pins.getValue("duress"))
            assertEquals(18L, counted(fs).failedAttempts)
            assertEquals(RepairStep.PHRASE, f.step)
            platform.lockoutClock.sinceBoot += f.status.remainingMs()
        }
        assertNull(unlockScreen(fs, "71935208".encodeToByteArray(), armed = true))
        assertEquals(19L, counted(fs).failedAttempts)
        assertEquals(0, erased)
        unlockScreen(fs, pins.getValue("main"), armed = true)!!.use { it.holds("main") }
    }

    /**
     * The phone's files say nothing of a refusal, which would tell that another vault or a duress PIN is here: every file and folder,
     * and the number of writes that led there, are those of an ordinary wrong PIN at the unlock screen. From 10 on a refusal leaves
     * the count, so it is compared with the wrong PIN that ended on it.
     * With "Unlock history" or the photo after wrong tries on, that wrong PIN also leaves a sealed note or photo in the inbox, which a
     * refusal does not; nor does a wrong current PIN in Settings, so a count without a note does not say which it was.
     */
    @Test
    fun afterARefusalTheFilesLookAsAfterAnOrdinaryWrongTry() {
        val made = phone()
        fun everything(fs: MemoryFileSystem) = fs.allFiles().associateWith { VaultCrypto.hash(fs.readBytes(it)).toList() }
        for (n in (0L..12L) + 19L + 25L) for ((who, other) in listOf("main" to "duress", "main" to "decoy", "decoy" to "main")) {
            fun after(tries: Long, what: (MemoryFileSystem, CrashingFileSystem) -> Unit): Triple<Map<String, List<Byte>>, List<String>, Int> {
                val fs = made.copy()
                tried(fs, tries)
                platform.lockoutClock.sinceBoot += 5_000
                val counting = CrashingFileSystem(fs)
                what(fs, counting)
                platform.lockoutClock.sinceBoot -= 5_000
                return Triple(everything(fs), fs.list("").sorted() + fs.list("vault").sorted(), counting.steps)
            }
            val refused = after(n) { _, fs ->
                val f = flow(fs)
                f.phraseEntered(words(who))
                f.choose(UnlockKind.PIN, pins.getValue(other))
                assertTrue(f.inUse, "$n, $who takes the secret of $other")
                f.dispose()
            }
            val ordinary = after(if (n < 10L) n else n - 1) { _, fs ->
                UnlockFlow(VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { _, _ -> error("a wrong PIN") }).run {
                    start()
                    submit(secret("71935208".encodeToByteArray()))
                    assertTrue(wrong)
                }
            }
            assertEquals(ordinary, refused, "$n tries, $who takes the secret of $other")
        }
    }

    /** The device key too: without it, another vault's PIN opens nothing any more, so whoever is refused had the key already. */
    @Test
    fun aRefusalNeverMakesTheDeviceKey() {
        val fs = phone()
        val made = FakeHardwareSecret(ByteArray(32) { 77 })
        val lost = object : UnlockPlatform by platform {
            override fun existingDeviceKey(): HardwareSecret = made
            override fun deviceKeyForReset(): HardwareSecret = made
        }
        val f = RepairFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), lost, { it() }, { it() },
            { Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true) }, RepairReason.KEY_GONE, onRepaired = { repaired += it },
        ).also { it.start() }
        f.phraseEntered(words("main"))
        f.choose(UnlockKind.PIN, pins.getValue("duress"))
        assertFalse(f.inUse)
        repaired.single().vault.lock()
        VaultStoreV2(fs).unlock(pins.getValue("duress"), made).use {
            assertFalse(it.openedByDuress)
            it.holds("main")
        }
    }

    /** The wait lasts until the app is closed; then the right words and a free PIN go through at once (Owner, 2026-12-29). */
    @Test
    fun afterTheAppIsClosedTheRightWordsWorkAtOnce() {
        val made = phone()
        for (n in listOf(10L, 19L)) {
            val fs = made.copy()
            tried(fs, n)
            val wait = RefusedChoiceWait()
            val f = flow(fs, wait)
            f.phraseEntered(words("main"))
            f.choose(UnlockKind.PIN, pins.getValue("duress"))
            assertTrue(f.inUse)
            for (g in listOf(f, flow(fs, wait))) {
                g.phraseEntered(words("main"))
                g.choose(UnlockKind.PIN, pins.getValue("new"))
                assertEquals(LockoutPolicy.LONGEST_MS, g.status.remainingMs())
                assertTrue(repaired.isEmpty(), "the app is still open: $n")
                g.dispose()
            }
            assertEquals(n, counted(fs).failedAttempts)
            val again = flow(fs) // the app's process is new: nothing of the old host is left
            assertEquals(0L, again.status.remainingMs())
            again.phraseEntered(words("main"))
            again.choose(UnlockKind.PIN, pins.getValue("new"))
            repaired.removeAt(0).vault.use { it.holds("main") }
            assertEquals(0L, counted(fs).failedAttempts)
            unlockScreen(fs, pins.getValue("new"), armed = true)!!.use { it.holds("main") }
        }
        assertEquals(0, erased)
    }

    /** While the longest wait runs, a refusal's or the unlock screen's own: the right PIN waits, the fingerprint (Face ID) and the words do not. */
    @Test
    fun duringTheLongestWaitTheFingerprintAndTheWordsStillOpen() {
        val made = phone()
        open(made, pins.getValue("main")).use { it.enableFingerprint(TestVaultsV2::fakeSeal) }
        for (refused in listOf(true, false)) {
            val fs = made.copy()
            tried(fs, 9)
            if (refused) {
                flow(fs).run {
                    phraseEntered(words("main"))
                    choose(UnlockKind.PIN, pins.getValue("duress"))
                }
            }
            val finger = FakeFingerprint()
            val opened = mutableListOf<UnlockedVaultV2>()
            val screen = UnlockFlow(
                VaultStoreV2(fs), UnlockKindStore(fs), platform, { it() }, { it() }, onUnlocked = { v, _ -> opened += v }, fingerprint = finger,
            ).also { it.start() }
            if (!refused) screen.submit(secret("71935208".encodeToByteArray()))
            assertEquals(LockoutPolicy.LONGEST_MS, screen.remainingMs())
            screen.submit(secret(pins.getValue("main")))
            assertTrue(opened.isEmpty(), "the right PIN waits")
            assertEquals(10L, counted(fs).failedAttempts, "and is not counted")
            screen.useFingerprint()
            finger.answer(FingerprintResult.Opened(VaultStoreV2(fs).unlockWithFingerprint(TestVaultsV2.fakeOpen(fs))))
            opened.removeAt(0).use { it.holds("main") }
            assertEquals(LockoutPolicy.LONGEST_MS, screen.remainingMs(), "still the wait")
            phrase("main").use { VaultStoreV2(fs).unlockWithPhrase(it) }.use { it.holds("main") }
            flow(fs).run {
                phraseEntered(words("main"))
                choose(UnlockKind.PIN, pins.getValue("new"))
            }
            repaired.removeAt(0).vault.use { it.holds("main") }
            unlockScreen(fs, pins.getValue("new"), armed = true)!!.use { it.holds("main") }
        }
        assertEquals(0, erased)
    }

    /** A counter that is missing or damaged, before or during a wait: nothing is erased, and nobody is shut out for good. */
    @Test
    fun withoutACounterNothingIsErasedAndTheOwnerGetsIn() {
        val made = phone()
        for (lose in listOf<(MemoryFileSystem) -> Unit>({ it.delete("vault/vault.attempts") }, { it.writeDurably("vault/vault.attempts", ByteArray(32) { 9 }) })) {
            // A right choice goes through at once.
            val right = made.copy().also(lose)
            flow(right).run {
                phraseEntered(words("main"))
                choose(UnlockKind.PIN, pins.getValue("new"))
            }
            repaired.removeAt(0).vault.lock()
            assertEquals(0L, counted(right).failedAttempts)
            // A refused one waits once; then the unlock screen opens as always.
            val refused = made.copy().also(lose)
            val f = flow(refused)
            f.phraseEntered(words("main"))
            f.choose(UnlockKind.PIN, pins.getValue("duress"))
            assertTrue(f.inUse)
            assertEquals(LockoutPolicy.LONGEST_MS, f.status.remainingMs())
            // Lost while the wait runs: the next right choice is not held back by what nobody can read any more.
            lose(refused)
            unlockScreen(refused.copy(), pins.getValue("main"), armed = true)!!.use { it.holds("main") }
            f.phraseEntered(words("main"))
            f.choose(UnlockKind.PIN, pins.getValue("new"))
            repaired.removeAt(0).vault.use { it.holds("main") }
        }
        assertEquals(0, erased)
    }

    /** Killed at every write of the refusal: the count is the one before or the one after, nothing else changed, and no erase follows. */
    @Test
    fun aKillBetweenTheCountAndTheAnswerErasesNothing() {
        val made = phone()
        for (n in listOf(0L, 9L, 19L)) {
            var at = 1
            while (true) {
                val fs = made.copy()
                tried(fs, n)
                val before = vaultFiles(fs)
                val crashing = CrashingFileSystem(fs)
                val f = flow(crashing)
                f.phraseEntered(words("main"))
                crashing.crashAtStep = crashing.steps + at
                val died = runCatching { f.choose(UnlockKind.PIN, pins.getValue("duress")) }.exceptionOrNull()
                if (died == null) {
                    assertTrue(f.inUse && at > 1, "every write was cut once")
                    break
                }
                assertTrue(died is SimulatedCrash, "$died")
                assertFalse(f.inUse, "no answer without the count")
                assertTrue(counted(fs).failedAttempts in n..maxOf(n, minOf(n + 1, 10L)), "$n tries, step $at")
                assertEquals(before, vaultFiles(fs).filterKeys { "tmp/" !in it }, "$n tries, step $at")
                unlockScreen(fs, pins.getValue("main"), armed = true)!!.use { it.holds("main") }
                at++
            }
        }
        assertEquals(0, erased)
    }

    @Test
    fun aCountThatCannotBeWrittenGivesNoAnswer() {
        val fs = phone()
        val failing = FailingFileSystem(fs)
        val f = flow(failing)
        f.phraseEntered(words("main"))
        failing.failWrites = true
        f.choose(UnlockKind.PIN, pins.getValue("duress"))
        assertEquals(RepairStep.FAILED, f.step)
        assertEquals(RepairError.FAILED, f.error, "as a repair that could not be written")
        assertFalse(f.inUse)
    }

    /** Spec §8 rule 2: the tries a damaged counter becomes never happened, so the auto-wipe stands down. */
    @Test
    fun aDamagedCounterStandsTheAutoWipeDown() {
        val fs = phone()
        fs.writeDurably("vault/vault.attempts", ByteArray(32) { 9 })
        val f = flow(fs)
        f.phraseEntered(words("main"))
        assertEquals(0, counterDamaged, "nothing is counted yet")
        f.choose(UnlockKind.PIN, pins.getValue("duress"))
        assertEquals(1, counterDamaged)
        assertEquals(LockoutPolicy.DAMAGED_FAILED_ATTEMPTS, counted(fs).failedAttempts, "10 already")
        assertEquals(RepairStep.PHRASE, f.step)
    }

    // ---- The wait, and what is left in memory ------------------------------------------------------

    @Test
    fun theWaitHoldsTheNextChoiceBackAndLeavingDoesNotSkipIt() {
        val fs = phone()
        val wait = RefusedChoiceWait()
        val f = flow(fs, wait)
        f.phraseEntered(words("main"))
        repeat(LockoutPolicy.FREE_ATTEMPTS + 1) { f.choose(UnlockKind.PIN, pins.getValue("decoy")) }
        assertEquals(30_000L, f.status.remainingMs())
        val asked = platform.resetKeysMade
        fun heldBack(g: RepairFlow) {
            val before = counted(fs)
            g.choose(UnlockKind.PIN, pins.getValue("new"))
            assertEquals(RepairStep.ENTER, g.step)
            assertFalse(g.inUse, "it was not looked at")
            assertTrue(g.status.remainingMs() > 0 && repaired.isEmpty())
            assertEquals(asked, platform.resetKeysMade, "nothing was derived")
            assertEquals(before, counted(fs), "nor counted")
            assertTrue(handedOut.all { it.isClosed })
        }
        heldBack(f)
        f.dispose()
        val g = flow(fs, wait)
        assertEquals(30_000L, g.status.remainingMs(), "Cancel and Forgot PIN again: the same wait, said at the words")
        g.phraseEntered(words("main"))
        heldBack(g)
        platform.lockoutClock.sinceBoot += 30_000
        g.choose(UnlockKind.PIN, pins.getValue("new"))
        repaired.single().vault.use { it.holds("main") }
    }

    /** The delay is measured from the phone's start: setting its clock on or back a year changes nothing. */
    @Test
    fun thePhonesClockDoesNotMoveTheWait() {
        val fs = phone()
        var wallClock = 1_750_000_000_000
        val moved = object : UnlockPlatform by platform {
            override fun nowMillis() = wallClock
        }
        tried(fs, 9)
        val f = RepairFlow(
            VaultStoreV2(fs), UnlockKindStore(fs), moved, { it() }, { it() },
            { Argon2idCalibration(AppVaults.PARAMETERS, 1, 1, false, false, true) }, RepairReason.FORGOT, onRepaired = { repaired += it },
        ).also { it.start() }
        f.phraseEntered(words("main"))
        f.choose(UnlockKind.PIN, pins.getValue("duress"))
        f.phraseEntered(words("main"))
        for (years in listOf(1, -2)) {
            wallClock += years * 365L * 24 * 3_600_000
            assertEquals(LockoutPolicy.LONGEST_MS, f.status.remainingMs())
            f.choose(UnlockKind.PIN, pins.getValue("new"))
            assertEquals(RepairStep.ENTER, f.step)
            assertTrue(repaired.isEmpty() && !f.inUse, "held back, not looked at")
        }
        platform.lockoutClock.sinceBoot += LockoutPolicy.LONGEST_MS
        f.choose(UnlockKind.PIN, pins.getValue("new"))
        repaired.single().vault.lock()
    }

    /**
     * What closing the app still skips, as [RefusedChoiceWait] says: the wait before the next choice here, not the count, the unlock
     * screen's wait or the words. A file that kept it would tell of another vault.
     */
    @Test
    fun afterTheProcessEndsTheCountAndTheUnlockScreensWaitStay() {
        val fs = phone()
        tried(fs, 9)
        flow(fs).run {
            phraseEntered(words("main"))
            choose(UnlockKind.PIN, pins.getValue("duress"))
        }
        val kept = counted(fs)
        assertEquals(10L to LockoutPolicy.LONGEST_MS, kept.failedAttempts to kept.lockoutMs)
        val f = flow(fs) // a new process: a new RefusedChoiceWait
        assertEquals(RepairStep.PHRASE, f.step)
        f.phraseEntered(words("main"))
        f.choose(UnlockKind.PIN, pins.getValue("duress"))
        assertEquals(10L, counted(fs).failedAttempts, "never nearer to the erase")
        assertEquals(RepairStep.PHRASE, f.step)
    }

    private class Queue : (() -> Unit) -> Unit {
        private val tasks = mutableListOf<() -> Unit>()
        override fun invoke(task: () -> Unit) { tasks += task }
        fun run() { while (tasks.isNotEmpty()) tasks.removeAt(0)() }
    }

    @Test
    fun leavingTheAppOrTheResetWhileItIsCheckedWipesTheWordsToo() {
        val made = phone()
        for (leave in listOf<(RepairFlow) -> Unit>({ it.onBackground() }, { it.dispose() })) {
            val fs = made.copy()
            val q = Queue()
            val f = flow(fs, worker = q)
            f.phraseEntered(words("main"))
            q.run()
            f.choose(UnlockKind.PIN, pins.getValue("duress"))
            assertEquals(RepairStep.REPAIRING, f.step)
            leave(f)
            q.run()
            assertEquals(RepairStep.PHRASE, f.step, "nothing is held: the words are asked again")
            assertEquals(1L, counted(fs).failedAttempts)
            assertFalse(f.inUse, "nor said")
            assertTrue(handedOut.all { it.isClosed })
            assertTrue(repaired.isEmpty())
        }
    }

    @Test
    fun theRefusalIsSaidUntilTheNextChoice() {
        val fs = phone()
        val f = flow(fs)
        f.phraseEntered(words("main"))
        f.choose(UnlockKind.PIN, pins.getValue("duress"))
        assertTrue(f.inUse)
        f.entered(secret(pins.getValue("new")))
        assertFalse(f.inUse)
        assertTrue(f.back())
        f.choose(UnlockKind.PIN, pins.getValue("decoy"))
        assertTrue(f.inUse)
        f.onBackground()
        assertFalse(f.inUse, "nothing of it is left when the app comes back")
        assertEquals(RepairStep.PHRASE, f.step)
        assertNull(f.error)
        assertFailsWith<IllegalStateException> { f.choose(UnlockKind.PIN) }
    }
}
