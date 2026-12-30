package com.cairnlabs.core.intruder

import com.cairnlabs.core.camera.InboxSavers
import com.cairnlabs.core.camera.PhoneCameraFixtures
import com.cairnlabs.core.camera.PhotoFacts
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.NoVaultReads
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.history.HistoryCodec
import com.cairnlabs.core.history.HistoryEvent
import com.cairnlabs.core.history.HistoryInbox
import com.cairnlabs.core.history.HistoryKind
import com.cairnlabs.core.history.UnlockHistory
import com.cairnlabs.core.io.Crc32
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.settings.AppSettingsStore
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P17.4 (plan E3): the setting's bytes, the trigger rule, the one-at-a-time guard, and the photo's link into the
 * unlock history (a photo of `source` 7 with the capture time the wrong guess kept in its reserved bytes).
 */
class IntruderPhotoTest {

    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val t0 = 1_763_700_000_000
    private val unlockedAt = 1_763_800_000_000
    private val decoyPin = "58392047".encodeToByteArray()

    // ---- The setting: byte 6 bit 2 on, bits 3 to 5 the choice ----------------------------------------

    @Test
    fun theChoicesAreOneTwoThreeFiveAndTenAndItIsOffByDefault() {
        assertEquals(listOf(1, 2, 3, 5, 10), AppSettings.INTRUDER_CHOICES)
        assertEquals(3, AppSettings.INTRUDER_DEFAULT)
        assertEquals(0, AppSettings().intruderPhotoAfter, "nothing is photographed until the owner says so")
        assertEquals(0, AppSettingsStore.encode(AppSettings())[6].toInt(), "byte 6 is all zero by default")
        assertFailsWith<IllegalArgumentException> { AppSettings(intruderPhotoAfter = 4) }
        assertFailsWith<IllegalArgumentException> { AppSettings(intruderPhotoAfter = -1) }
    }

    @Test
    fun bit2IsOnAndBits3To5AreTheChoiceZeroForOneThroughFourForTen() {
        val expected = mapOf(1 to 0, 2 to 1, 3 to 2, 5 to 3, 10 to 4)
        val base = AppSettingsStore.encode(AppSettings())
        for ((tries, index) in expected) {
            val bytes = AppSettingsStore.encode(AppSettings(intruderPhotoAfter = tries))
            assertEquals(4 or (index shl 3), bytes[6].toInt() and 0xFF, "after $tries")
            for (i in listOf(0, 1, 2, 3, 4, 5, 7, 8, 9, 10, 11)) assertEquals(base[i], bytes[i], "only byte 6 and the CRC differ ($i)")
            assertEquals(AppSettings(intruderPhotoAfter = tries), AppSettingsStore.decode(bytes))
        }
    }

    @Test
    fun itSitsBesideTheOtherByte6Flags() {
        val all = AppSettings(pinAfterRestart = true, unlockHistory = true, intruderPhotoAfter = 5, lastSecretUnlockBoot = 9)
        assertEquals(1 or 64 or 4 or (3 shl 3), AppSettingsStore.encode(all)[6].toInt() and 0xFF)
        val fs = MemoryFileSystem()
        val store = AppSettingsStore(fs)
        for (history in listOf(true, false)) for (restart in listOf(true, false)) for (tries in listOf(0) + AppSettings.INTRUDER_CHOICES) {
            val x = AppSettings(unlockHistory = history, pinAfterRestart = restart, intruderPhotoAfter = tries, panicLock = true)
            store.write(x)
            assertEquals(x, store.read())
        }
    }

    @Test
    fun aChoiceOutsideTheFiveOrOneWhileItIsOffIsDamageAndReadsAsTheDefaults() {
        fun withByte6(value: Int): MemoryFileSystem {
            val bytes = AppSettingsStore.encode(AppSettings(autoWipe = true)).copyOf().also {
                it[6] = value.toByte()
                val crc = Crc32.of(it, 0, 12)
                for (i in 0 until 4) it[12 + i] = (crc ushr (8 * i)).toByte()
            }
            return MemoryFileSystem().also { it.writeDurably(AppSettingsStore.PATH, bytes) }
        }
        // On with choice 5, 6 or 7: not a choice. Off with a choice set: not a clean file.
        for (damaged in listOf(4 or (5 shl 3), 4 or (6 shl 3), 4 or (7 shl 3), (2 shl 3), (4 shl 3), 4 or 128)) {
            assertEquals(AppSettings(), AppSettingsStore(withByte6(damaged)).read(), "byte 6 = $damaged: the defaults, which leave the auto-wipe off")
        }
        assertEquals(AppSettings(autoWipe = true, intruderPhotoAfter = 1), AppSettingsStore(withByte6(4)).read())
        // P21.21: bit 1 was a dropped setting; an old file with it still reads.
        assertEquals(AppSettings(autoWipe = true, intruderPhotoAfter = 1), AppSettingsStore(withByte6(4 or 2)).read())
    }

    // ---- The trigger rule ---------------------------------------------------------------------------

    @Test
    fun theTriggerRuleOneEveryTryThreeAtThreeSixNineOffNever() {
        fun taken(after: Int, upTo: Long = 12) = (1L..upTo).filter { IntruderPhoto.due(it, damaged = false, settings = AppSettings(intruderPhotoAfter = after)) }
        assertEquals((1L..12L).toList(), taken(1), "at 1, every wrong try")
        assertEquals(listOf(2L, 4L, 6L, 8L, 10L, 12L), taken(2))
        assertEquals(listOf(3L, 6L, 9L, 12L), taken(3))
        assertEquals(listOf(5L, 10L), taken(5))
        assertEquals(listOf(10L), taken(10))
        assertEquals(emptyList(), taken(0), "off: never")
        assertFalse(IntruderPhoto.due(0, damaged = false, settings = AppSettings(intruderPhotoAfter = 3)), "a count of 0 is no wrong try")
    }

    @Test
    fun theWordsNameTheChoice() {
        assertEquals("Off", IntruderPhoto.choiceLabel(0))
        assertEquals("After every wrong try", IntruderPhoto.choiceLabel(1))
        assertEquals("After 3 wrong tries", IntruderPhoto.choiceLabel(3))
        assertTrue(IntruderPhoto.rowDetail(0).startsWith("Off"))
        assertTrue(IntruderPhoto.rowDetail(5).contains("After 5 wrong tries"))
        val help = IntruderPhoto.HELP.joinToString(" ")
        assertTrue("never leaves the phone" in help)
        assertTrue("camera light" in help)
        assertTrue("unlocked last" in help, "where it is saved (spec §14.1)")
        assertTrue("never asks for the Camera permission" in help)
        assertTrue("goes down by one every 2 hours" in help, "review M3: the count is the stored count")
        assertTrue("Erase after 20 wrong attempts" in help, "review M3: the erase takes the waiting photos with it")
    }

    // ---- The one-at-a-time guard --------------------------------------------------------------------

    @Test
    fun aSecondBeginWhileOneIsInFlightStartsNothingAndTheNextAfterItEndsDoes() {
        val finishes = mutableListOf<() -> Unit>()
        var clock = 100L
        val trigger = IntruderPhotoTrigger(canShoot = { true }, shoot = { _, finished -> finishes += finished }, now = { clock++ })
        assertEquals(100L, trigger.begin())
        assertTrue(trigger.busy)
        assertEquals(0L, trigger.begin())
        assertEquals(0L, trigger.begin())
        assertEquals(1, finishes.size)
        finishes.single()()
        assertFalse(trigger.busy)
        assertEquals(101L, trigger.begin(), "the next try after it finishes takes the next")
    }

    @Test
    fun anOldShotsLateFinishNeverFreesANewerOne() {
        val finishes = mutableListOf<() -> Unit>()
        val trigger = IntruderPhotoTrigger(canShoot = { true }, shoot = { _, finished -> finishes += finished }, now = { 7L })
        trigger.begin()
        finishes[0]()
        assertTrue(trigger.begin() > 0)
        finishes[0]() // the first shot says it is over a second time
        assertTrue(trigger.busy, "the second is still in flight")
        assertEquals(0L, trigger.begin())
    }

    @Test
    fun aFailureAnywhereStartsNothingAndLeavesItNotBusy() {
        val throwingCheck = IntruderPhotoTrigger(canShoot = { throw IllegalStateException("no permission service") }, shoot = { _, _ -> error("not reached") }, now = { 1L })
        assertEquals(0L, throwingCheck.begin())
        assertFalse(throwingCheck.busy)
        val throwingShoot = IntruderPhotoTrigger(canShoot = { true }, shoot = { _, _ -> throw IllegalStateException("camera in use") }, now = { 1L })
        assertEquals(0L, throwingShoot.begin())
        assertFalse(throwingShoot.busy)
        val no = IntruderPhotoTrigger(canShoot = { false }, shoot = { _, _ -> error("not reached") }, now = { 1L })
        assertEquals(0L, no.begin())
        assertFalse(no.busy)
        // A photo that fails at once and says so leaves it free.
        val instant = IntruderPhotoTrigger(canShoot = { true }, shoot = { _, finished -> finished() }, now = { 1L })
        instant.begin()
        assertFalse(instant.busy)
    }

    // ---- The photo in the locked inbox and its link in the history -----------------------------------

    private val savers = InboxSavers(describePhoto = { PhotoFacts(byteArrayOf(1, 2, 3), 640, 480) }, temp = MemoryFileSystem(), describeVideo = { null }, now = { 5 })

    private fun lockedVault(): MemoryFileSystem = MemoryFileSystem().also { AppVaults.create(it).close() }

    /** What the locked side does for a due count: the photo sealed with `source` 7 and its capture time, then the note that links it. */
    private fun intruderGuess(fs: MemoryFileSystem, at: Long, withPhoto: Boolean = true, writer: InboxWriterV2 = InboxWriterV2(fs)) {
        if (withPhoto) {
            InboxSavers.wipe(savers.savePhotoLocked(writer, PhoneCameraFixtures.jpegWithGps(), source = ItemV2.SOURCE_INBOX, createdAt = at))
        }
        assertTrue(HistoryInbox.recordWrongGuess(writer, at + 40, photoAtMs = if (withPhoto) at else 0))
    }

    @Test
    fun theFoldedPhotoHasSource7AndTheHistoryEntryLinksToIt() {
        val fs = lockedVault()
        intruderGuess(fs, t0)
        AppVaults.open(fs).use { v ->
            assertTrue(UnlockHistory.afterUnlock(v, unlockedAt, recordUnlock = true))
            val photo = v.items.single()
            assertEquals(ItemV2.MEDIA_PHOTO, photo.mediaType)
            assertEquals(ItemV2.SOURCE_INBOX, photo.source, "source 7: made by the inbox itself")
            assertEquals(t0, photo.createdAt)
            assertFalse(photo.isHistoryItem, "an intruder photo shows in Photos like any photo")

            val events = UnlockHistory.read(v)
            assertEquals(listOf(HistoryKind.UNLOCK, HistoryKind.WRONG_GUESS), events.map { it.kind })
            val wrong = events.last()
            assertEquals(t0, wrong.reserved, "the reserved bytes hold the photo's capture time")
            assertEquals(t0 + 40, wrong.atMs)
            assertEquals(mapOf(wrong to photo), UnlockHistory.linkedPhotos(v, events))
            assertEquals(0L, events.first().reserved, "an unlock links to nothing")
            // No other field was added: the event is still 16 bytes.
            assertEquals(HistoryCodec.EVENT_BYTES, HistoryCodec.encodeEvent(wrong).size)
        }
    }

    @Test
    fun aLinkIsFoundByCreatedAtAndSource7AndNothingElse() {
        val fs = lockedVault()
        intruderGuess(fs, t0)
        AppVaults.open(fs).use { v ->
            // The user's own photo taken at the very same millisecond is not the intruder's.
            v.addItem(NewItemV2(mediaType = ItemV2.MEDIA_PHOTO, mimeType = "image/jpeg", createdAt = t0 + 5, addedAt = t0 + 5, source = ItemV2.SOURCE_VAULT_CAMERA), AppVaults.source(byteArrayOf(1)), null)
            UnlockHistory.afterUnlock(v, unlockedAt, true)
            val events = UnlockHistory.read(v)
            val linked = UnlockHistory.linkedPhotos(v, events).values.single()
            assertEquals(ItemV2.SOURCE_INBOX, linked.source)
            val other = HistoryEvent(HistoryKind.WRONG_GUESS, t0, reserved = t0 + 5)
            assertTrue(UnlockHistory.linkedPhotos(v, listOf(other)).isEmpty(), "a photo of source 1 is not linked")
            assertTrue(UnlockHistory.linkedPhotos(v, listOf(HistoryEvent(HistoryKind.WRONG_GUESS, t0))).isEmpty(), "no reserved time: no link")
            assertTrue(UnlockHistory.linkedPhotos(v, listOf(HistoryEvent(HistoryKind.UNLOCK, t0, reserved = t0))).isEmpty(), "only a wrong guess links")
        }
    }

    @Test
    fun aGuessWhosePhotoNeverCameShowsNoPhotoAndOneThatComesLaterLinksUp() {
        val fs = lockedVault()
        // The note names a photo that failed: it shows nothing.
        assertTrue(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), t0 + 40, photoAtMs = t0))
        AppVaults.open(fs).use { v ->
            UnlockHistory.afterUnlock(v, unlockedAt, true)
            assertTrue(UnlockHistory.linkedPhotos(v, UnlockHistory.read(v)).isEmpty())
        }
        // The photo reaches the inbox after the unlock that took its note in: at the next unlock the page links them.
        InboxSavers.wipe(savers.savePhotoLocked(InboxWriterV2(fs), PhoneCameraFixtures.jpegWithGps(), source = ItemV2.SOURCE_INBOX, createdAt = t0))
        AppVaults.open(fs).use { v ->
            assertEquals(1, UnlockHistory.linkedPhotos(v, UnlockHistory.read(v)).size)
        }
    }

    @Test
    fun aDeletedPhotoLeavesTheEntryWithoutAPicture() {
        val fs = lockedVault()
        intruderGuess(fs, t0)
        AppVaults.open(fs).use { v ->
            UnlockHistory.afterUnlock(v, unlockedAt, true)
            v.moveToRecentlyDeleted(listOf(v.items.single().id), unlockedAt + 1)
            assertTrue(UnlockHistory.linkedPhotos(v, UnlockHistory.read(v)).isEmpty())
            assertEquals(2, UnlockHistory.read(v).size, "the entry stays")
        }
    }

    @Test
    fun theNoteWritesNoLinkWithoutAPhotoAndAnOutOfRangeTimeIsNoLink() {
        val fs = lockedVault()
        assertTrue(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), t0))
        assertTrue(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), t0 + 1, photoAtMs = -5))
        assertTrue(HistoryInbox.recordWrongGuess(InboxWriterV2(fs), t0 + 2, photoAtMs = 1L shl 48))
        AppVaults.open(fs).use { v ->
            UnlockHistory.afterUnlock(v, unlockedAt, true)
            assertTrue(UnlockHistory.read(v).all { it.reserved == 0L })
        }
    }

    @Test
    fun aParentMirrorsTheWrongGuessIntoItsDecoyWithoutTheLinkAndShowsItsOwnPhoto() {
        val fs = MemoryFileSystem()
        UnlockKindStore(fs).write(UnlockKind.PIN)
        AppVaults.create(fs).use { v ->
            RecoveryPhrase.fromEntropy(ByteArray(16) { (it * 5 + 3).toByte() }).use { p -> v.setUpDecoy(decoyPin, p, AppVaults.hardware) }
        }
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).close() // inbox.pub is the decoy's: the photo and note are sealed to it
        intruderGuess(fs, t0)
        // The parent folds in the decoy's captures (§14.4) and sees the photo.
        AppVaults.open(fs).use { p ->
            UnlockHistory.afterUnlock(p, unlockedAt, true)
            assertEquals(1, UnlockHistory.linkedPhotos(p, UnlockHistory.read(p)).size, "the parent has the photo")
        }
        // The decoy holds the photo it was sealed to, and the guess in its history.
        VaultStoreV2(fs).unlock(decoyPin, AppVaults.hardware).use { d ->
            val read = UnlockHistory.read(d)
            assertTrue(read.isNotEmpty())
            assertTrue(read.all { it.kind == HistoryKind.WRONG_GUESS })
            assertTrue(read.all { it.reserved == 0L }, "a decoy has no such photo, so its copy has no link")
        }
    }

    @Test
    fun theLockedPhotoReadsNoVaultFileBeyondHeaderAndInboxKey() {
        val fs = lockedVault()
        val guarded = NoVaultReads(fs)
        intruderGuess(fs, t0, writer = InboxWriterV2(guarded))
        assertTrue(guarded.touched.isEmpty(), "the locked side read ${guarded.touched}")
    }

    // ---- P17.5's limits apply to the photo too -------------------------------------------------------

    @Test
    fun theRoomRuleIsTheNotesAndAppliesToThePhoto() {
        val fs = lockedVault()
        val w = InboxWriterV2(fs)
        assertTrue(HistoryInbox.hasRoom(w), "an unknown free size is allowed")
        assertTrue(HistoryInbox.hasRoom(w) { HistoryInbox.SPARE_BYTES })
        assertFalse(HistoryInbox.hasRoom(w) { HistoryInbox.SPARE_BYTES - 1 }, "under 64 MiB left")
        assertFalse(HistoryInbox.hasRoom(w) { throw IllegalStateException("the disk cannot say") }, "a failure to look says no")
        // 500 captures already wait: no more, photo or note.
        repeat(HistoryInbox.MAX_WAITING) {
            w.save(
                com.cairnlabs.core.engine.v2.InboxCapture(ItemV2.MEDIA_FILE, ItemV2.MIME_EVENT, ItemV2.SOURCE_INBOX, t0 + it),
                AppVaults.source(HistoryCodec.encodeEvent(HistoryEvent(HistoryKind.WRONG_GUESS, t0 + it))),
                null,
            )
        }
        assertFalse(HistoryInbox.hasRoom(w))
        assertFalse(HistoryInbox.recordWrongGuess(w, t0))
    }
}
