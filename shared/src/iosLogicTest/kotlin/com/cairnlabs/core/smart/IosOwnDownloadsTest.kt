package com.cairnlabs.core.smart

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A decoy shows no download of the main vault's and stops none (fault F2), and is not left unable to read (F3b). */
class IosOwnDownloadsTest {
    private val decoy = 1
    private val main = 0
    private val own = IosOwnDownloads().also { it.opened(decoy) }
    private val faces = SmartFeature.FACES
    private val going = ModelDownload(ModelDownload.State.DOWNLOADING, 40L, 100L)
    private val missing = ModelDownload(ModelDownload.State.MISSING, 0L, 100L)
    private val ready = ModelDownload(ModelDownload.State.READY, 100L, 100L)

    /** As the host tells it: [at] bytes were here as it began. */
    private fun ask(feature: SmartFeature, area: Int, others: Boolean, at: Long = 0L) =
        own.asked(feature, area, others, ModelDownload(ModelDownload.State.QUEUED, at, 100L))

    @Test
    fun theMainVaultSeesAndStopsEverything() {
        for (s in listOf(going, missing, ready)) for (on in listOf(true, false)) assertEquals(s, own.shown(faces, s, on, installShown = true))
        assertTrue(own.stop(faces, installShown = true))
        assertTrue(own.mayDelete(installShown = true))
    }

    @Test
    fun aDecoySeesNoDownloadItDidNotAskFor() {
        for (state in ModelDownload.State.entries.filter { it != ModelDownload.State.READY }) {
            for (on in listOf(true, false)) assertEquals(missing, own.shown(faces, ModelDownload(state, 40L, 100L), on, installShown = false), "$state")
        }
        assertFalse(own.stop(faces, installShown = false), "turning it off there leaves the main vault's going")
        assertFalse(own.mayDelete(installShown = false))
    }

    @Test
    fun aModelOnThePhoneIsToldOnlyForAFeatureThatIsOnThere() {
        assertEquals(missing, own.shown(faces, ready, on = false, installShown = false))
        assertEquals(ready, own.shown(faces, ready, on = true, installShown = false))
    }

    @Test
    fun aDecoySeesAndStopsWhatItBeganItself() {
        ask(faces, decoy, others = false)
        assertEquals(going, own.shown(faces, going, on = true, installShown = false))
        assertEquals(missing, own.shown(SmartFeature.SPEECH, going, on = true, installShown = false), "only that one")
        assertTrue(own.stop(faces, installShown = false))
        assertEquals(missing, own.shown(faces, going, on = true, installShown = false))
    }

    @Test
    fun oneAlreadyGoingForTheMainVaultIsWaitedForAndNeverStoppedNorItsProgressTold() {
        ask(faces, decoy, others = true)
        assertEquals(ModelDownload(ModelDownload.State.QUEUED, 0L, 100L), own.shown(faces, going, on = true, installShown = false))
        assertEquals(ready, own.shown(faces, ready, on = true, installShown = false))
        assertFalse(own.stop(faces, installShown = false))
        assertEquals(missing, own.shown(faces, going, on = false, installShown = false), "turned off again: nothing of it")
        // Asked for again after turning it off and on: still the main vault's.
        ask(faces, decoy, others = true)
        assertFalse(own.stop(faces, installShown = false))
        // Pressed twice for its own: the second time it is on its way because of the first.
        ask(SmartFeature.SPEECH, decoy, others = false)
        ask(SmartFeature.SPEECH, decoy, others = true)
        assertTrue(own.stop(SmartFeature.SPEECH, installShown = false))
    }

    @Test
    fun theLockForgetsIt() {
        ask(faces, decoy, others = false)
        own.locked()
        assertEquals(missing, own.shown(faces, going, on = true, installShown = false))
        assertFalse(own.stop(faces, installShown = false))
    }

    private val zero = { s: ModelDownload.State -> ModelDownload(s, 0L, 100L) }

    @Test
    fun aDownloadTheMainVaultAskedForAsItLockedIsNotTheNextAreasOwn() {
        // The switch was kept while the worker was busy: its page hears of it after the lock, or with the decoy open.
        own.locked()
        ask(faces, main, others = false)
        own.opened(decoy)
        assertEquals(missing, own.shown(faces, going, on = true, installShown = false))
        ask(SmartFeature.SPEECH, main, others = false)
        assertEquals(missing, own.shown(SmartFeature.SPEECH, going, on = true, installShown = false), "the decoy already open")
        assertFalse(own.stop(faces, installShown = false))
        assertFalse(own.stop(SmartFeature.SPEECH, installShown = false))
    }

    @Test
    fun onceTheOthersEndedTheNextOneIsItsOwn() {
        ask(faces, decoy, others = true)
        ask(faces, decoy, others = false)
        assertEquals(going, own.shown(faces, going, on = true, installShown = false))
        assertTrue(own.stop(faces, installShown = false))
    }

    @Test
    fun ofAnothersDownloadNoByteIsToldHoweverItEnds() {
        ask(faces, decoy, others = true)
        for (state in ModelDownload.State.entries.filter { it != ModelDownload.State.READY }) {
            val told = own.shown(faces, ModelDownload(state, 40L, 100L), on = true, installShown = false)
            assertEquals(0L, told.doneBytes, "$state")
            if (state == ModelDownload.State.FAILED) assertEquals(zero(state), told)
        }
    }

    @Test
    fun afterALockTheSameAreaFindsItsOwnDownloadAgainAndNoOtherDoes() {
        ask(faces, decoy, others = false)
        own.locked()
        own.opened(main)
        assertEquals(missing, own.shown(faces, going, on = true, installShown = false))
        own.locked()
        own.opened(decoy)
        assertEquals(going, own.shown(faces, going, on = true, installShown = false))
        // Pressed again while it runs: it is still its own.
        ask(faces, decoy, others = true)
        assertEquals(going, own.shown(faces, going, on = true, installShown = false))
        assertTrue(own.stop(faces, installShown = false))
        own.locked()
        own.opened(main)
        ask(faces, main, others = false)
        own.locked()
        own.opened(decoy)
        assertEquals(missing, own.shown(faces, going, on = true, installShown = false), "stopped, and begun again by the main vault")
        assertFalse(own.stop(faces, installShown = false))
    }

    @Test
    fun itsOwnDownloadCountsFromWhereOthersLeftOff() {
        // 40 of 100 bytes were here, from the main vault's: they are not told, and its own runs from nothing to all.
        ask(faces, decoy, others = false, at = 40L)
        fun told(done: Long, state: ModelDownload.State = ModelDownload.State.DOWNLOADING) = own.shown(faces, ModelDownload(state, done, 100L), on = true, installShown = false)
        assertEquals(listOf(0L, 50L, 100L), listOf(told(40L), told(70L), told(100L)).map { it.doneBytes })
        assertEquals(0L, told(10L).doneBytes, "a part thrown away: from nothing again")
        assertEquals(ready, told(100L, ModelDownload.State.READY))
        // It failed halfway and is tried again: what it brought itself still counts.
        assertEquals(50L, told(70L, ModelDownload.State.FAILED).doneBytes)
        ask(faces, decoy, others = false, at = 70L)
        assertEquals(50L, told(70L).doneBytes)
        // Every byte was here, only not made ready yet.
        ask(SmartFeature.PHOTO_SEARCH, decoy, others = false, at = 100L)
        assertEquals(0L, own.shown(SmartFeature.PHOTO_SEARCH, ModelDownload(ModelDownload.State.DOWNLOADING, 100L, 100L), on = true, installShown = false).doneBytes)
        // A model that was here whole was not downloaded by it.
        own.asked(SmartFeature.SPEECH, decoy, others = false, after = ready)
        assertEquals(ready, own.shown(SmartFeature.SPEECH, ready, on = true, installShown = false))
        assertEquals(0L, own.bytes(SmartFeature.SPEECH, ready))
    }

    @Test
    fun theSpaceTakenCountsOnlyWhatItDownloadedItself() {
        assertEquals(0L, own.bytes(faces, ready), "the main vault's, for a feature that is on here")
        ask(faces, decoy, others = false)
        assertEquals(40L, own.bytes(faces, going))
        assertEquals(100L, own.bytes(faces, ready))
        own.stop(faces, installShown = false)
        assertEquals(100L, own.bytes(faces, ready), "turned off: its files stay")
        own.removed(faces)
        assertEquals(0L, own.bytes(faces, ready))
    }

    @Test
    fun whatADecoyRemovedIsMissingThereUntilItIsAskedForAgain() {
        own.removed(faces)
        assertTrue(own.isRemoved(faces))
        assertEquals(missing, own.shown(faces, ready, on = true, installShown = false))
        assertEquals(ready, own.shown(faces, ready, on = true, installShown = true), "the main vault's is still there")
        own.locked()
        own.opened(main)
        assertFalse(own.isRemoved(faces))
        own.locked()
        own.opened(decoy)
        assertEquals(missing, own.shown(faces, ready, on = true, installShown = false), "also after a lock")
        ask(faces, decoy, others = false)
        assertFalse(own.isRemoved(faces))
        assertEquals(ready, own.shown(faces, ready, on = true, installShown = false))
    }

    @Test
    fun turningAFeatureOnTakesBackTheStopOnlyWhereItIsNotTold() {
        assertTrue(own.takesBackTheStop(tripped = true, installShown = false))
        assertFalse(own.takesBackTheStop(tripped = true, installShown = true), "the main vault is told, and asks")
        assertFalse(own.takesBackTheStop(tripped = false, installShown = false))
    }
}
