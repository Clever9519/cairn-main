package com.cairnlabs.core.session

/**
 * Whether the screen is being recorded, mirrored (AirPlay or a cable) or shared (CLAUDE.md, rule 4 on iPhone; P33.5).
 * The cover goes up while it is, with [Cover.CAPTURED]'s line.
 */
object CaptureState {
    /** `UISceneCaptureState.unspecified`: the scene does not know. */
    const val SCENE_UNSPECIFIED = -1

    /** `UISceneCaptureState.inactive`: not captured. */
    const val SCENE_INACTIVE = 0

    /** `UISceneCaptureState.active`: recorded, mirrored or shared. */
    const val SCENE_ACTIVE = 1

    /**
     * Captured when either source says so: the scene's `sceneCaptureState` trait (iOS 17 and later), [sceneState], or
     * `UIScreen.isCaptured`, [screenCaptured]. When they disagree, one of them missed something, so the cover goes up
     * (decided by Owner 2026-12-16). When neither says captured, including when neither is known (no scene yet, or the
     * trait is not read), the screen counts as not captured: a cover that never went away would lock the owner out.
     */
    fun isCaptured(sceneState: Int?, screenCaptured: Boolean?): Boolean =
        sceneState == SCENE_ACTIVE || screenCaptured == true
}
