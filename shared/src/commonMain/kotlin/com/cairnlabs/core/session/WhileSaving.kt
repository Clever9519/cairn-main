package com.cairnlabs.core.session

/**
 * While a video is saved in the open vault, the idle lock and the screen going off are held back: either would lock the vault and delete it, though the
 * owner did as the app says and waited in it. Leaving the app, the owner's own lock and rule 5's 60 s are as before.
 *
 * It also passes on what the screens ask of the screen ([screen]), so that a save that ends does not turn off what a recording or a playing video holds on.
 * Main thread.
 */
class WhileSaving(private val holdIdle: () -> (() -> Unit), private val keepScreenOn: (Boolean) -> Unit) {
    private var asked = false
    private var saves = 0

    /** A page wants the screen kept on, or no longer. */
    fun screen(on: Boolean) {
        asked = on
        keepScreenOn(asked || saves > 0)
    }

    /** A video is being saved. Call what it returns when that ended, well or not. */
    fun begin(): () -> Unit {
        val resumeIdle = holdIdle()
        saves++
        keepScreenOn(true)
        var over = false
        return {
            if (!over) {
                over = true
                saves--
                resumeIdle()
                keepScreenOn(asked || saves > 0)
            }
        }
    }
}
