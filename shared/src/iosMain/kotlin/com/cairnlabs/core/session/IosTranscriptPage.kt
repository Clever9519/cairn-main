package com.cairnlabs.core.session

import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.speechOn
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.smart.speech.IphoneSpokenCard
import com.cairnlabs.core.smart.speech.IphoneSpokenLine
import com.cairnlabs.core.smart.speech.IphoneTranscript

/**
 * The words of one recording, beside its player, over `host.transcript` through [IphoneTranscript]. The player stays
 * Swift's (`SoundPlayer`): it gives its position to [current] and goes where [playFrom] says. A lock drops the words at
 * once. Main thread.
 */
class IosTranscriptPage internal constructor(
    private val host: IosAppHost,
    private val vault: UnlockedVaultV2,
    item: ItemV2,
    /** The recording's name, over the words. */
    val name: String,
) {
    private val page = IphoneTranscript(
        load = { done -> host.transcript(vault, item, done) },
        copy = { text, done -> host.copyText(text, done) },
        speechOn = { vault.speechOn },
        vaultOpen = { !vault.isLocked },
    )

    private val unlisten: () -> Unit = host.addLockListener { page.close() }
    private val letGo = host.holdTimers(vault)

    init {
        page.reload()
    }

    fun watched(): Any? {
        page.watched()
        return null
    }

    fun reload() = page.reload()
    val waiting: Boolean get() = page.waiting
    val lines: List<IphoneSpokenLine> get() = page.lines
    val card: IphoneSpokenCard? get() = page.card
    val copyWord: String get() = page.copyWord
    val beingSaid: String get() = com.cairnlabs.core.ui.PHRASE_CURRENT
    val playFromHere: String get() = "Play from here"
    val copyAllTitle: String get() = com.cairnlabs.core.ui.iphoneCase(com.cairnlabs.core.ui.COPY_ALL_TEXT)
    fun current(positionMs: Long): Int = page.current(positionMs)
    fun playFrom(index: Int): Long = page.playFrom(index)
    val follows: Boolean get() = page.follows
    fun scrolledByHand() = page.scrolledByHand()
    fun played() = page.played()
    // Not "copyLine": Swift gets a Kotlin function whose first word is copy or new as "doCopyLine".
    fun takeLine(index: Int) = page.copyLine(index)
    fun takeAll() = page.copyAll()
    val notice: String? get() = page.notice
    fun dismissNotice() = page.dismissNotice()

    fun close() {
        unlisten()
        letGo()
        page.close()
    }
}
