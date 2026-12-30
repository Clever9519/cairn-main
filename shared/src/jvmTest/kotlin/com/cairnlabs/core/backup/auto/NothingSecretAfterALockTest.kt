package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.backup.set.OpenedFiles
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.HardwareSecretTemporarilyUnavailableException
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.TestDrive
import com.cairnlabs.core.engine.v2.TestFolder
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.VaultSyncOutcome
import com.cairnlabs.core.engine.v2.deleteDecoy
import com.cairnlabs.core.engine.v2.finishDecoyStates
import com.cairnlabs.core.engine.v2.openWhileArriving
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SyncDevice
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.SharedDisk
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.media.DecryptingReader
import com.cairnlabs.core.protection.DecoyError
import com.cairnlabs.core.protection.DecoySetupFlow
import com.cairnlabs.core.protection.DecoyStep
import com.cairnlabs.core.session.LockManager
import com.cairnlabs.core.unlock.FakeUnlockPlatform
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import com.sun.management.HotSpotDiagnosticMXBean
import java.io.File
import java.lang.management.ManagementFactory
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Owner, 2026-12-28: "no key or recovery words stay in memory after a lock, for the vault or a decoy, also when a video is playing or downloading." The whole memory of the process is looked
 * through for the bytes of each key and of the words: a dump of everything that is still reachable. What libsodium's binding or the garbage collector copied elsewhere is out of its sight (docs/VAULT_FORMAT.md, v1 §14).
 */
class NothingSecretAfterALockTest {
    private val pool = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    private val letGo = CountDownLatch(1)

    /** Each with its bytes turned over, so that this list is not found. */
    private val secrets = LinkedHashMap<String, ByteArray>()
    private fun watch(what: String, bytes: ByteArray) {
        secrets[what] = ByteArray(bytes.size) { (bytes[it].toInt() xor 0x5a).toByte() }
        VaultCrypto.wipe(bytes)
    }

    /** All that the engine draws of a key's length: vault keys and each file's own key. */
    private var drawn = 0
    private val random: (Int) -> ByteArray = { n -> VaultCrypto.randomBytes(n).also { if (n == VaultCrypto.KEY_BYTES) watch("random key ${++drawn}", it.copyOf()) } }

    private fun UnlockedVaultV2.watchKeys(whose: String) {
        watch("$whose: the vault key", keys.copyVmk().let { k -> k.copyToUnmanagedByteArray().also { k.close() } })
        for ((name, key) in listOf("index" to keys.indexKey, "file" to keys.fileKey, "thumbnail" to keys.thumbKey, "state" to keys.stateKey, "backup" to keys.backupInfoKey, "sync" to keys.syncKey))
            watch("$whose: the $name key", key.copyToUnmanagedByteArray())
        watch("$whose: the recovery words", assertNotNull(manifest.recoveryEntropy).copyToUnmanagedByteArray())
        for (child in manifest.children) watch("$whose: its decoy's key", child.vmk.copyToUnmanagedByteArray())
    }

    /** Which of [secrets] are in memory. */
    private fun found(): Set<String> {
        val file = File.createTempFile("heap", ".hprof").also { it.delete() }
        ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java).dumpHeap(file.path, true)
        try {
            val plain = secrets.mapValues { (_, turned) -> ByteArray(turned.size) { (turned[it].toInt() xor 0x5a).toByte() } }
            val byStart = plain.entries.groupBy { (it.value[0].toInt() and 0xff shl 8) or (it.value[1].toInt() and 0xff) }
            val starts = Array(65_536) { byStart[it] }
            val out = LinkedHashSet<String>()
            val longest = plain.values.maxOf { it.size }
            val buffer = ByteArray(16 * 1024 * 1024)
            var kept = 0
            return file.inputStream().use { input ->
                while (true) {
                    val n = input.read(buffer, kept, buffer.size - kept)
                    val end = kept + maxOf(n, 0)
                    for (i in 0 until (if (n < 0) end - 1 else end - longest)) {
                        val some = starts[(buffer[i].toInt() and 0xff shl 8) or (buffer[i + 1].toInt() and 0xff)] ?: continue
                        for ((name, bytes) in some) if (i + bytes.size <= end && bytes.indices.all { buffer[i + it] == bytes[it] }) out += name
                    }
                    if (n < 0) break
                    kept = minOf(longest, end)
                    buffer.copyInto(buffer, 0, end - kept, end)
                }
                out
            }
        } finally {
            file.delete()
        }
    }

    private val disk = SharedDisk()
    private val noBackup = MemoryFileSystem()
    private val states = AutoBackupStateStore(noBackup)
    private var ms = 1_765_000_000_000L
    private val sets = BackupSets(BackupSetStore(noBackup), clock = { ms }, folderNow = { null }, driveNow = { states.read().drive?.deleting == false })
    private val drive = TestDrive()
    private val sync = DeviceSync(sets, states, { _, _, _ -> drive }, { SyncDevice("A", SyncDevice.ANDROID, 0, 0) }, { ms }, null, network = { PhoneConditions(connected = true, unmetered = true, batteryLow = false) })
    private val holds = FolderHolds(sets, states) { _, _ -> TestFolder() }

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        OpenedFiles.appIsOnScreen = true
    }

    @AfterTest
    fun tearDown() {
        OpenedFiles.appIsOnScreen = false
        letGo.countDown()
        pool.shutdownNow()
    }

    private fun words() = RecoveryPhrase.fromEntropy(VaultCrypto.randomBytes(16))
    private fun create(): UnlockedVaultV2 = words().use { VaultStoreV2(disk, random).create(TestVaultsV2.pin, it, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, TestVaultsV2.PARAMETERS) }.also { it.syncClock = { ms } }
    private fun UnlockedVaultV2.add(size: Int, kind: Long): ItemV2 =
        addItem(NewItemV2(kind, "video/mp4", 1, ms, width = 1920, height = 1080, durationMs = 60_000, originalName = "a"), TestVaultsV2.source(Random(size).nextBytes(size)), TestVaultsV2.content(300))

    private fun <T> waitFor(what: String, of: () -> T?): T {
        val until = System.nanoTime() + 20_000_000_000L
        while (true) {
            of()?.let { return it }
            assertTrue(System.nanoTime() < until, "waited for $what")
            Thread.sleep(2)
        }
    }

    /** One that is found when it is there, or the rest says nothing. */
    private fun assertAllGone(manager: LockManager, vault: UnlockedVaultV2) {
        val before = found()
        assertTrue(before.any { it.endsWith("the vault key") } && before.any { it.endsWith("the recovery words") }, "found while it is open: $before")
        manager.lockNow()
        assertTrue(vault.isLocked)
        assertEquals(emptySet(), found(), "still in memory")
    }

    private fun managerOf(v: UnlockedVaultV2) = LockManager(clock = { 0L }, background = { }).also { it.unlocked(v) }

    /** One video plays while it comes, and waits for the internet; a photo's file is open; a list of previews is made; and there is a decoy. */
    @Test
    fun theOwnersVaultWhileAVideoPlaysAndDownloads() {
        val v = create()
        words().use { v.setUpDecoy(TestVaultsV2.otherPin, it, TestVaultsV2.hardware) }
        sets.afterUnlock(v)
        val film = v.add(1_000_000, ItemV2.MEDIA_VIDEO)
        val photo = v.add(200_000, ItemV2.MEDIA_PHOTO)
        states.update { it.copy(drive = DriveDestinationState("a@example.com", qualityAsked = true)) }
        sets.startSet(v)
        assertIs<VaultSyncOutcome.Synced>(sync.run(v))
        ms += 1000
        assertEquals(2, sync.takeOffPhone(v, listOf(film.id, photo.id)).freed.size)
        val c = assertNotNull(CloudOpen.of(v, sync, holds, states, worker = { pool.execute(it) }, main = { synchronized(this) { it() } }, on = true, cache = OpenedFiles(disk)))
        synchronized(this) { c.open(photo) }
        waitFor("the photo") { c.state as? CloudState.Shown }
        val picture = DecryptingReader(v.openItem(photo.id)).also { it.readAt(0, ByteArray(10), 0, 10) }
        var parts = 0
        drive.before = { call, _ -> if (call == "readRange" && ++parts > 1) letGo.await(60, TimeUnit.SECONDS) }
        val c2 = assertNotNull(CloudOpen.of(v, sync, holds, states, worker = { pool.execute(it) }, main = { synchronized(this) { it() } }, on = true, cache = OpenedFiles(disk)))
        synchronized(this) { c2.openToPlay(film) }
        val playing = DecryptingReader(waitFor("the first piece") { v.openWhileArriving(film.id) })
        playing.readAt(0, ByteArray(10), 0, 10)
        val waiting = pool.submit { playing.readAt(900_000, ByteArray(10), 0, 10) }
        v.watchKeys("the owner")
        assertTrue(!waiting.isDone)
        assertAllGone(managerOf(v), v)
        assertTrue(picture.size > 0)
    }

    /** A decoy plays a video of its own. */
    @Test
    fun aDecoyWhileAVideoPlays() {
        val owner = create()
        words().use { owner.setUpDecoy(TestVaultsV2.otherPin, it, TestVaultsV2.hardware) }
        owner.lock()
        val v = VaultStoreV2(disk, random).unlock(TestVaultsV2.otherPin, TestVaultsV2.hardware)
        sets.afterUnlock(v)
        assertNull(CloudOpen.of(v, sync, holds, states, worker = { it() }, main = { it() }, on = true, cache = OpenedFiles(disk)))
        val film = v.add(1_000_000, ItemV2.MEDIA_VIDEO)
        val playing = DecryptingReader(v.openItem(film.id)).also { it.readAt(500_000, ByteArray(10), 0, 10) }
        v.watchKeys("the decoy")
        assertAllGone(managerOf(v), v)
        assertTrue(playing.size > 0)
    }

    /** A decoy is being set up, which takes a while, and the owner's vault locks. */
    @Test
    fun aDecoyThatIsBeingSetUp() {
        val v = create()
        val phrase = words()
        val decoys = phrase.entropyForIndex().let { k -> k.copyToUnmanagedByteArray().also { k.close() } }
        val begun = CountDownLatch(1)
        var asked = 0
        // The second time is for the decoy's own slot: its key is made by then, and its index with its words is written and open.
        val slow = object : HardwareSecret {
            override val securityLevel = TestVaultsV2.hardware.securityLevel
            override fun compute(input: ByteArray) = TestVaultsV2.hardware.compute(input).also {
                if (++asked == 2) {
                    phrase.close() // the page's
                    begun.countDown()
                    letGo.await(60, TimeUnit.SECONDS)
                }
            }
        }
        val setUp = pool.submit { v.setUpDecoy(TestVaultsV2.otherPin, phrase, slow) }
        assertTrue(begun.await(20, TimeUnit.SECONDS))
        v.watchKeys("the owner")
        watch("the decoy: the recovery words", decoys)
        assertTrue("the owner: its decoy's key" in secrets)
        assertAllGone(managerOf(v), v)
        assertTrue(!setUp.isDone)
    }

    /** The phone's disk, which does not answer once: at [at], in place of the [nth] such call. */
    private inner class HangingDisk(private val under: SharedDisk, private val at: (what: String, path: String) -> Boolean, private val nth: Int = 1) : VaultFileSystem by under {
        val hangs = CountDownLatch(1)
        @Volatile var armed = false
        private var seen = 0
        private fun ask(what: String, path: String) {
            if (armed && at(what, path) && ++seen == nth) {
                hangs.countDown()
                letGo.await(60, TimeUnit.SECONDS)
            }
        }
        override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) { ask("overwrite", path); under.overwriteDurably(path, position, bytes) }
        override fun openRead(path: String): FileSource { ask("read", path); return under.openRead(path) }
    }

    private fun createOn(fs: VaultFileSystem): UnlockedVaultV2 =
        words().use { VaultStoreV2(fs, random).create(TestVaultsV2.pin, it, TestVaultsV2.hardware, TestVaultsV2.PARAMETERS, TestVaultsV2.PARAMETERS) }.also { it.syncClock = { ms } }

    /** The owner deletes a decoy that holds photos, and locks while its files are being destroyed. */
    @Test
    fun aDecoyThatIsBeingDeleted() {
        val slow = HangingDisk(disk, { what, _ -> what == "overwrite" }, nth = 2)
        createOn(slow).use { v -> words().use { v.setUpDecoy(TestVaultsV2.otherPin, it, TestVaultsV2.hardware) } }
        VaultStoreV2(slow, random).unlock(TestVaultsV2.otherPin, TestVaultsV2.hardware).use { decoy -> repeat(6) { decoy.add(2_000 + it, ItemV2.MEDIA_PHOTO) } }
        secrets.clear() // the files' own keys: only the vault's and the decoy's are asked for here
        val v = VaultStoreV2(slow, random).unlock(TestVaultsV2.pin, TestVaultsV2.hardware)
        v.watchKeys("the owner")
        slow.armed = true
        val delete = pool.submit { v.deleteDecoy() }
        assertTrue(slow.hangs.await(20, TimeUnit.SECONDS))
        assertTrue(!delete.isDone)
        assertAllGone(managerOf(v), v)
        letGo.countDown()
        assertTrue(runCatching { delete.get(20, TimeUnit.SECONDS) }.isFailure, "the lock stopped it")
        // As before: the next opening finishes what was begun.
        VaultStoreV2(disk).unlock(TestVaultsV2.pin, TestVaultsV2.hardware).use {
            it.finishDecoyStates()
            assertEquals(0, it.manifest.children.size)
        }
    }

    /** A decoy could not be made (the phone's key did not answer), the page undoes what was begun, and the vault locks meanwhile. The undoing looks at every file of the owner's. */
    @Test
    fun aDecoyWhoseMakingFailedIsBeingUndone() {
        val slow = HangingDisk(disk, { what, path -> what == "read" && path.startsWith("vault/files/") }, nth = 2)
        val v = createOn(slow)
        repeat(4) { v.add(2_000 + it, ItemV2.MEDIA_PHOTO) }
        secrets.clear()
        val hardware = object : HardwareSecret {
            var asked = 0
            override val securityLevel = TestVaultsV2.hardware.securityLevel
            override fun compute(input: ByteArray): SecretBytes {
                if (++asked == 2) {
                    v.watchKeys("the owner")
                    throw HardwareSecretTemporarilyUnavailableException()
                }
                return TestVaultsV2.hardware.compute(input)
            }
        }
        words().use { p -> assertTrue(runCatching { v.setUpDecoy(TestVaultsV2.otherPin, p, hardware) }.exceptionOrNull() is HardwareSecretTemporarilyUnavailableException) }
        assertTrue("the owner: its decoy's key" in secrets)
        slow.armed = true
        val undo = pool.submit { v.finishDecoyStates() } // what the page does then
        assertTrue(slow.hangs.await(20, TimeUnit.SECONDS))
        assertTrue(!undo.isDone)
        assertAllGone(managerOf(v), v)
        letGo.countDown()
        assertTrue(runCatching { undo.get(20, TimeUnit.SECONDS) }.isFailure, "the lock stopped it")
        VaultStoreV2(disk).unlock(TestVaultsV2.pin, TestVaultsV2.hardware).use {
            it.finishDecoyStates()
            assertEquals(0, it.manifest.children.size)
        }
    }

    /** The page that sets up a decoy, as the app has it: its work on a thread of its own, and what comes back on the screen's thread, which is this test's. */
    private inner class Page(val vault: UnlockedVaultV2) {
        val platform = FakeUnlockPlatform()
        val phrase = words()
        private val screen = LinkedBlockingQueue<() -> Unit>()
        private val tasks = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
        val flow: DecoySetupFlow
        val pin = "58392047".encodeToByteArray()

        init {
            UnlockKindStore(disk).write(UnlockKind.PIN)
            flow = DecoySetupFlow(vault, VaultStoreV2(disk), UnlockKindStore(disk), platform, { tasks.execute(it) }, { screen.put(it) }, onDamaged = {}, newPhrase = { phrase })
            flow.start()
            theScreenDoesOne()
            flow.begin()
        }

        fun theScreenDoesOne() = assertNotNull(screen.poll(30, TimeUnit.SECONDS), "nothing came back")()

        fun choose(pin: ByteArray) {
            flow.entered(SecretBytes.of(pin))
            if (flow.step == DecoyStep.WARNINGS) flow.useAnyway()
            flow.confirmed(SecretBytes.of(pin))
            assertEquals(DecoyStep.CHECKING, flow.step)
        }

        /** Up to the words. */
        fun toTheWords(pin: ByteArray = this.pin): WeakReference<List<String>> {
            choose(pin)
            theScreenDoesOne()
            assertEquals(DecoyStep.PHRASE, flow.step)
            flow.showWords()
            return WeakReference(assertNotNull(flow.words))
        }

        /** The phone's key does not answer from the [n]th time on that it is asked: until [letGo]. */
        fun stopsAtKeyUse(n: Int): CountDownLatch {
            val begun = CountDownLatch(1)
            var asked = 0
            platform.onKeyUse = {
                if (++asked == n) {
                    begun.countDown()
                    letGo.await(60, TimeUnit.SECONDS)
                }
            }
            return begun
        }

        /** Its thread does something else, until [letGo]. */
        fun holdTheThread() = tasks.execute { letGo.await(60, TimeUnit.SECONDS) }

        fun watchWords() = watch("the decoy: the recovery words", phrase.entropyForIndex().let { k -> k.copyToUnmanagedByteArray().also { k.close() } })

        /** All that the page had, while its work is still going on. */
        fun assertNoWords(list: WeakReference<List<String>>) {
            assertNull(flow.words)
            assertTrue(!flow.wordsShown)
            assertTrue(phrase.isClosed, "the words' bytes")
            repeat(50) { if (list.get() != null) { System.gc(); Thread.sleep(10) } }
            assertNull(list.get(), "the list of words is still held")
        }
    }

    /** The same, from the page: the words are its own too, and the thread that makes the decoy waits for the phone's key when the vault locks. */
    @Test
    fun thePageWhoseDecoyIsBeingMade() {
        val v = create()
        val page = Page(v)
        val list = page.toTheWords()
        // The second time is for the decoy's own slot, as above.
        val begun = page.stopsAtKeyUse(2)
        page.flow.phraseWrittenDown()
        assertTrue(begun.await(20, TimeUnit.SECONDS))
        assertEquals(DecoyStep.CREATING, page.flow.step)
        v.watchKeys("the owner")
        page.watchWords()
        val manager = managerOf(v)
        manager.addLockListener { page.flow.dispose() }
        assertAllGone(manager, v)
        assertEquals(DecoyStep.CREATING, page.flow.step, "its work has not ended")
        page.assertNoWords(list)
        letGo.countDown()
        page.theScreenDoesOne()
        assertEquals(DecoyError.LOCKED, page.flow.error)
        // As before: what was begun is undone by the next opening, and a decoy can be made then.
        VaultStoreV2(disk).unlock(TestVaultsV2.pin, TestVaultsV2.hardware).use {
            it.finishDecoyStates()
            assertEquals(0, it.manifest.children.size)
        }
    }

    /** The thread has other work first, so the making of the decoy has not begun. */
    @Test
    fun thePageWhoseDecoyIsStillToBeMade() {
        val v = create()
        val page = Page(v)
        val list = page.toTheWords()
        page.holdTheThread()
        page.flow.phraseWrittenDown()
        val manager = managerOf(v)
        manager.addLockListener { page.flow.dispose() }
        manager.lockNow()
        page.assertNoWords(list)
        letGo.countDown()
        page.theScreenDoesOne()
        assertEquals(DecoyError.LOCKED, page.flow.error)
    }

    /** Android may take the page away while the decoy is made. That goes on, as before, and a lock still wipes the words. */
    @Test
    fun thePageThatWasTakenAwayWhileItsDecoyIsBeingMade() {
        val v = create()
        val page = Page(v)
        val list = page.toTheWords()
        val begun = page.stopsAtKeyUse(2)
        page.flow.phraseWrittenDown()
        assertTrue(begun.await(20, TimeUnit.SECONDS))
        page.flow.dispose()
        assertNull(page.flow.words)
        assertTrue(!page.phrase.isClosed, "the decoy is still being made with them")
        managerOf(v).lockNow()
        page.assertNoWords(list)
        letGo.countDown()
        page.theScreenDoesOne()
    }

    /** The same without a lock: the decoy is made, and opens with the PIN and with the words. */
    @Test
    fun aPageThatWasTakenAwayStillMakesItsDecoy() {
        val v = create()
        val page = Page(v)
        page.toTheWords()
        val begun = page.stopsAtKeyUse(2)
        val written = page.phrase.entropyForIndex().use { e -> RecoveryPhrase.fromEntropy(e) }
        page.flow.phraseWrittenDown()
        assertTrue(begun.await(20, TimeUnit.SECONDS))
        page.flow.dispose()
        letGo.countDown()
        page.theScreenDoesOne()
        assertEquals(DecoyStep.DONE, page.flow.step)
        assertTrue(page.phrase.isClosed)
        v.lock()
        VaultStoreV2(disk).unlock(page.pin, TestVaultsV2.hardware).use { decoy ->
            written.useEntropy { mine -> assertNotNull(decoy.manifest.recoveryEntropy).use { kept -> assertTrue(mine.contentEquals(kept)) } }
        }
    }

    /** A page that has its words already checks another PIN, since the first was taken meanwhile. The check needs no words. */
    @Test
    fun thePageThatChecksAnotherPin() {
        val v = create()
        val page = Page(v)
        val list = page.toTheWords()
        v.changeUnlockSecret(page.pin, TestVaultsV2.hardware)
        page.flow.phraseWrittenDown()
        page.theScreenDoesOne()
        assertTrue(page.flow.inUse)
        val begun = page.stopsAtKeyUse(1)
        page.choose("60718254".encodeToByteArray())
        assertTrue(begun.await(20, TimeUnit.SECONDS))
        val manager = managerOf(v)
        manager.addLockListener { page.flow.dispose() }
        manager.lockNow()
        page.assertNoWords(list)
        letGo.countDown()
        page.theScreenDoesOne()
    }

    /** Something is being taken into the vault, and where it comes from does not answer. */
    @Test
    fun aFileThatIsBeingImported() {
        val v = create()
        val begun = CountDownLatch(1)
        var reads = 0
        val import = pool.submit {
            v.addItem(TestVaultsV2.photo(), ByteSource { into -> if (++reads > 3) { begun.countDown(); letGo.await(60, TimeUnit.SECONDS) }; into.size }, null)
        }
        assertTrue(begun.await(20, TimeUnit.SECONDS))
        v.watchKeys("the owner")
        assertAllGone(managerOf(v), v)
        assertTrue(!import.isDone)
    }

    private fun sources(path: String): String {
        var root = File("").absoluteFile
        while (!root.resolve("shared/src/commonMain").isDirectory) root = root.parentFile
        return root.resolve("shared/src/$path").readText()
    }

    /** A page that is off the screen when the app locks is not left until the app comes back, so the two that show or make recovery words hear of the lock itself. Read as text: they are screens. */
    @Test
    fun thePagesWithTheWordsWipeThemInsideTheLock() {
        val app = sources("commonMain/kotlin/com/cairnlabs/core/VaultApp.kt")
        for (page in listOf("private fun RecoveryWords(", "private fun DecoySetup(")) {
            val body = app.substringAfter(page).substringBefore("\n}\n")
            assertTrue("val remove = host.addLockListener(flow::dispose)" in body && "remove()" in body, page)
        }
    }

    /** "Save as a file" leaves the words with the app until the file picker answers, which can be long after the lock. Read as text: it is Android's. */
    @Test
    fun theWordsThatWaitForTheFilePickerGoInsideTheLock() {
        val host = sources("androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        val save = host.substringAfter("override fun saveRecoveryWords(").substringBefore("\n    }\n")
        assertTrue("wordsForFile = words" in save, "kept in one place")
        val answer = save.substringAfter("pendingWords = { uri ->")
        assertTrue("val toWrite = wordsForFile" in answer && "wordsForFile = null" in answer, "taken from there by the answer")
        assertTrue("uri, words," !in answer, "the answer holds none of its own")
        assertTrue("wordsForFile = null" in host.substringAfter("lock.manager.addLockListener {").substringBefore("\n        }\n"), "wiped by the lock")
    }

    /** What decrypted piece a player has goes before the file is moved, also when the page closes it and the vault locks meanwhile. */
    @Test
    fun aPlayersPieceIsWipedBeforeItsFileIsMoved() {
        val v = create()
        val film = v.add(300_000, ItemV2.MEDIA_VIDEO)
        val order = ArrayList<String>()
        val item = com.cairnlabs.core.engine.v2.OpenedItemV2(v.openItem(film.id).reader, object : com.cairnlabs.core.io.FileSource {
            override val size = 0L
            override fun readFully(position: Long, into: ByteArray, offset: Int, length: Int) = Unit
            override fun close() { order += "file closed" }
        }) { order += "file moved" }
        item.addCloseListener { order += "piece wiped" }
        item.close()
        assertEquals(listOf("file closed", "piece wiped", "file moved"), order)
        v.lock()
    }
}
