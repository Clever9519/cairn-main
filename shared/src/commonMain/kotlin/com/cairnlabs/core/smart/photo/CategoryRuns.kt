package com.cairnlabs.core.smart.photo

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.SmartCategory

/**
 * When the categories shown as albums are worked out again, and which answer may be shown (review fixes 2026-12-26): one
 * from before a wipe, a restore or a correction never is, nor does it count as what is shown now. Holds no photo and no
 * vector, only how many there were. The host runs one at a time. Any thread.
 */
internal class CategoryRuns {
    private val guard = UseGuard()

    /** How many photos the vectors were last loaded with, and a number that changes with which they are. Null: none loaded since a wipe. */
    private var held: Pair<Int, Int>? = null

    /** What is shown now. */
    private var shown: Run? = null

    /** Raised by whatever makes every earlier answer wrong. */
    private var round = 0

    /** Searches asked for that have not begun. */
    private var waiting = 0

    /** Working the categories of the vault [of] out once, from its [list]. */
    class Run internal constructor(internal val of: Any, val list: List<SmartCategory>, internal val from: Pair<Int, Int>?, internal val round: Int) {
        /** It was told to stop: it has no answer, and is asked for again. */
        @kotlin.concurrent.Volatile
        var stopped = false
            internal set
    }

    fun vectorsLoaded(photos: Set<ObjectId>) = guard.exclusive { held = photos.size to photos.hashCode() }

    /** The vectors went: at the lock, with the feature, or with its results. */
    fun vectorsWiped() = guard.exclusive {
        held = null
        startOver()
    }

    /** A photo is shown again that was not: the vectors held may be the same, what they give is not. */
    fun forget() = guard.exclusive { startOver() }

    private fun startOver() {
        shown = null
        round++
    }

    /** Whether the categories of [of], now [list], may differ from what is shown. While photos are being [reading], only every [STEP] of them. */
    fun areNew(of: Any, list: List<SmartCategory>, reading: Boolean): Boolean = guard.exclusive {
        val last = shown?.takeIf { it.of === of }
        val now = held
        val then = last?.from
        when {
            last == null || last.list != list -> true
            now == null || then == null -> now != then
            reading -> now.first - then.first >= STEP
            else -> now != then
        }
    }

    fun begin(of: Any, list: List<SmartCategory>): Run = guard.exclusive { Run(of, list, held, round) }

    /** Asked between two categories. No: the vault is [locked], a search waits, or the answer could not be shown any more. */
    fun goesOn(run: Run, locked: Boolean): Boolean {
        val on = !locked && guard.exclusive { waiting == 0 && run.round == round }
        if (!on) run.stopped = true
        return on
    }

    /** Whether what [run] found may be shown, the categories being [list] now; it is then what [areNew] compares with. */
    fun mayShow(run: Run, list: List<SmartCategory>): Boolean = guard.exclusive {
        (!run.stopped && run.round == round && run.list == list).also { if (it) shown = run }
    }

    fun searchAsked() = guard.exclusive { waiting++ }

    fun searchBegins() = guard.exclusive { waiting-- }

    val searchWaiting: Boolean get() = guard.exclusive { waiting > 0 }

    companion object {
        /** While photos are being read, the categories are worked out again after this many, as on the Categories page. */
        const val STEP = 50
    }
}
