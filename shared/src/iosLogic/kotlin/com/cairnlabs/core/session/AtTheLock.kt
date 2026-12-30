package com.cairnlabs.core.session

/**
 * [end] runs once, **inside** the next lock: a screen's own end comes with a redraw, and iOS may suspend the app before that.
 * [end] can come again after it, from the screen.
 */
internal fun atTheLock(addLockListener: (() -> Unit) -> (() -> Unit), end: () -> Unit) {
    var remove: () -> Unit = {}
    remove = addLockListener {
        remove()
        end()
    }
}
