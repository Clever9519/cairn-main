package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.AppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.memoriesOn
import com.cairnlabs.core.ui.MEMORIES_DETAIL
import com.cairnlabs.core.ui.MEMORIES_NOT_CHANGED
import com.cairnlabs.core.ui.MEMORIES_TITLE

/** The row "Memories" on the iPhone's Smart Search page, for the open area only. Main thread. */
class IosMemorySwitch internal constructor(private val host: AppHost, private val vault: UnlockedVaultV2) {
    val title: String get() = MEMORIES_TITLE
    val detail: String get() = MEMORIES_DETAIL

    /** The switch could not be changed; else null. */
    var problem by mutableStateOf<String?>(null)
        private set

    private var changes by mutableStateOf(0)

    val on: Boolean
        get() {
            changes
            return !vault.isLocked && vault.memoriesOn
        }

    fun watched(): Any? {
        changes
        problem
        return null
    }

    fun setOn(on: Boolean) {
        if (vault.isLocked) return
        problem = null
        host.setMemories(vault, on) { ok ->
            if (!vault.isLocked) {
                if (!ok) problem = MEMORIES_NOT_CHANGED
                changes++
            }
        }
    }

    fun dismissProblem() {
        problem = null
    }
}

/** What VoiceOver says of a memory's highlight, as Android: "Photo 2 of 5. On this day, 2025". */
internal fun memorySentence(video: Boolean, index: Int, count: Int, name: String): String =
    "${if (video) "Video" else "Photo"} ${index + 1} of $count. $name"
