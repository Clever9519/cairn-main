package com.cairnlabs.core.smart

import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AREAS_UNSURE
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.setDuressSecret
import com.cairnlabs.core.engine.v2.setUpDecoy
import com.cairnlabs.core.engine.v2.settleAreasHeld
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.session.isSurelyMain
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner's rule until a decoy keeps its own word on downloads (2026-12-29): a decoy never sees, stops or deletes the main vault's
 * downloads, and never shows their sizes or progress. Every state of the phone's download, crossed with who asked for it, for
 * every kind of area that is or may be a decoy, on real vaults.
 */
class DecoyIosOwnDownloadsTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private val feature = SmartFeature.FACES
    private val duressPin = "4646".encodeToByteArray()
    private val deepPin = "9999".encodeToByteArray()

    /** 40 of the 100 bytes are the main vault's; an own download brought 30 more. */
    private class Case(val name: String, val state: ModelDownload.State, val mains: Long, val own: Long)

    private val cases = listOf(
        Case("queued", ModelDownload.State.QUEUED, 40L, 40L),
        Case("running", ModelDownload.State.DOWNLOADING, 40L, 70L),
        Case("stopped halfway", ModelDownload.State.MISSING, 40L, 70L),
        Case("failed", ModelDownload.State.FAILED, 40L, 70L),
        Case("no room", ModelDownload.State.FAILED, 40L, 40L),
        Case("ready", ModelDownload.State.READY, 100L, 100L),
        Case("removed", ModelDownload.State.MISSING, 0L, 0L),
    )

    private fun now(c: Case, done: Long) = ModelDownload(c.state, done, 100L)

    private fun phrase(seed: Int) = RecoveryPhrase.fromEntropy(ByteArray(16) { (it * seed + 9).toByte() })

    private fun phone(): MemoryFileSystem {
        val fs = MemoryFileSystem()
        TestVaultsV2.create(fs).use { v ->
            phrase(3).use { v.setUpDecoy(TestVaultsV2.otherPin, it, TestVaultsV2.hardware) }
            v.setDuressSecret(duressPin, TestVaultsV2.hardware)
        }
        TestVaultsV2.open(fs, TestVaultsV2.otherPin).use { v -> phrase(11).use { v.setUpDecoy(deepPin, it, TestVaultsV2.hardware) } }
        return fs
    }

    /** Each kind of area that is a decoy, or may be one, as the app holds it open. */
    private fun forEachKind(check: (String, UnlockedVaultV2) -> Unit) {
        fun with(name: String, pin: ByteArray, count: (UnlockedVaultV2) -> Unit) = TestVaultsV2.open(phone(), pin).use { v ->
            count(v)
            check(name, v)
        }
        with("a decoy by its own PIN", TestVaultsV2.otherPin) { it.settleAreasHeld() }
        with("a duress unlock", duressPin) { it.settleAreasHeld() }
        with("a decoy's own decoy", deepPin) { it.settleAreasHeld() }
        with("a decoy not counted yet", TestVaultsV2.otherPin) {}
        with("the main vault not counted yet", TestVaultsV2.pin) {}
        with("a duress unlock not counted yet", duressPin) {}
        with("not certain", TestVaultsV2.pin) { it.areasHeld = AREAS_UNSURE }
    }

    private fun other(v: UnlockedVaultV2) = (v.area + 1) % 3

    /** Another area asked for the feature before this one was opened. */
    private fun opened(v: UnlockedVaultV2, others: Boolean = true) = IosOwnDownloads().also { own ->
        if (others) {
            own.opened(other(v))
            own.asked(feature, other(v), others = false, after = ModelDownload(ModelDownload.State.QUEUED, 0L, 100L))
            own.locked()
        }
        own.opened(v.area)
    }

    @Test
    fun anothersDownloadIsNeitherSeenNorStoppedNorCounted() = forEachKind { kind, v ->
        for (c in cases) for (on in listOf(true, false)) {
            val what = "$kind, ${c.name}, on=$on"
            val own = opened(v)
            val told = own.shown(feature, now(c, c.mains), on, v.isSurelyMain)
            if (c.state == ModelDownload.State.READY && on) assertEquals(ModelDownload.State.READY, told.state, what)
            else assertEquals(ModelDownload(ModelDownload.State.MISSING, 0L, 100L), told, what)
            assertEquals(0L, own.bytes(feature, now(c, c.mains)), what)
            assertFalse(own.mayDelete(v.isSurelyMain), what)
            assertFalse(own.stop(feature, v.isSurelyMain), what)
        }
    }

    @Test
    fun askedForHereWhileItRunsForAnotherItWaitsAndTellsNoByte() = forEachKind { kind, v ->
        for (c in cases) for (on in listOf(true, false)) {
            val what = "$kind, ${c.name}, on=$on"
            val own = opened(v)
            own.asked(feature, v.area, others = true, after = ModelDownload(ModelDownload.State.DOWNLOADING, 40L, 100L))
            val told = own.shown(feature, now(c, c.mains), on, v.isSurelyMain)
            if (c.state != ModelDownload.State.READY) assertEquals(0L, told.doneBytes, what)
            assertTrue(told.state != ModelDownload.State.DOWNLOADING, what)
            assertEquals(0L, own.bytes(feature, now(c, c.mains)), what)
            assertFalse(own.mayDelete(v.isSurelyMain), what)
            assertFalse(own.stop(feature, v.isSurelyMain), what)
        }
    }

    @Test
    fun itsOwnDownloadIsSeenFromItsOwnFirstByteAndCanBeStopped() = forEachKind { kind, v ->
        for (c in cases) for (others in listOf(true, false)) {
            val what = "$kind, ${c.name}"
            val own = opened(v, others)
            own.asked(feature, v.area, others = false, after = ModelDownload(ModelDownload.State.QUEUED, 40L, 100L))
            val part = when (c.own) { 70L -> 50L; 100L -> 100L; else -> 0L }
            assertEquals(ModelDownload(c.state, part, 100L), own.shown(feature, now(c, c.own), true, v.isSurelyMain), what)
            assertEquals(part, own.bytes(feature, now(c, c.own)), what)
            assertFalse(own.mayDelete(v.isSurelyMain), what)
            assertTrue(own.stop(feature, v.isSurelyMain), what)
            assertEquals(ModelDownload.State.MISSING, own.shown(feature, now(c, c.own), false, v.isSurelyMain).state, what)
        }
    }

    @Test
    fun removedHereItIsMissingWhateverThePhoneHas() = forEachKind { kind, v ->
        for (c in cases) for (mine in listOf(true, false)) {
            val own = opened(v)
            if (mine) own.asked(feature, v.area, others = false, after = ModelDownload(ModelDownload.State.QUEUED, 40L, 100L))
            own.stop(feature, v.isSurelyMain)
            own.removed(feature)
            assertEquals(ModelDownload(ModelDownload.State.MISSING, 0L, 100L), own.shown(feature, now(c, c.own), true, v.isSurelyMain), "$kind, ${c.name}")
            assertEquals(0L, own.bytes(feature, now(c, c.own)), "$kind, ${c.name}")
        }
    }
}
