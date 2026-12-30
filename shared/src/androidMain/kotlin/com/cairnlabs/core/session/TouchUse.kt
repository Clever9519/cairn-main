package com.cairnlabs.core.session

import android.view.MotionEvent

/**
 * What a touch event says of the owner, from its masked action. A cancel is the system's doing, and anything else (a
 * mouse passing over) is not a touch: neither counts. The same rule as `pointerUse` in `ui/OwnerUse.kt`.
 */
fun touchUse(actionMasked: Int): OwnerUse? = when (actionMasked) {
    MotionEvent.ACTION_DOWN -> OwnerUse.TOUCH
    MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP,
    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP,
    -> OwnerUse.ACTIVE
    else -> null
}
