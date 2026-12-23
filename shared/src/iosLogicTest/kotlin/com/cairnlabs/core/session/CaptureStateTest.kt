package com.cairnlabs.core.session

import com.cairnlabs.core.session.CaptureState.SCENE_ACTIVE
import com.cairnlabs.core.session.CaptureState.SCENE_INACTIVE
import com.cairnlabs.core.session.CaptureState.SCENE_UNSPECIFIED
import com.cairnlabs.core.session.CaptureState.isCaptured
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** CLAUDE.md, rule 4 on iPhone: which source decides whether the screen is recorded, mirrored or shared. */
class CaptureStateTest {

    @Test
    fun eitherSourceSayingCapturedCovers() {
        for (screen in listOf(true, false, null)) {
            assertTrue(isCaptured(SCENE_ACTIVE, screen), "active, screen $screen")
        }
        for (scene in listOf(SCENE_ACTIVE, SCENE_INACTIVE, SCENE_UNSPECIFIED, null, 7)) {
            assertTrue(isCaptured(scene, true), "scene $scene, screen captured")
        }
    }

    @Test
    fun theSceneSayingNotCapturedDoesNotOutvoteTheScreen() {
        assertTrue(isCaptured(SCENE_INACTIVE, true))
        assertFalse(isCaptured(SCENE_INACTIVE, false))
        assertFalse(isCaptured(SCENE_INACTIVE, null))
    }

    @Test
    fun theScreenDecidesWhenTheSceneDoesNotKnow() {
        for (scene in listOf(SCENE_UNSPECIFIED, null, 7)) {
            assertTrue(isCaptured(scene, true), "scene $scene, screen captured")
            assertFalse(isCaptured(scene, false), "scene $scene, screen not captured")
        }
    }

    @Test
    fun neitherKnownIsNotCapturedSoTheOwnerIsNeverLockedOut() {
        assertFalse(isCaptured(SCENE_UNSPECIFIED, null))
        assertFalse(isCaptured(null, null))
    }
}
