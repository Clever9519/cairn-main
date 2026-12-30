package com.cairnlabs.core.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.ItemV2

/** The kinds the owner can tick for a new phone. Notes, journal pages and the history always come: small, and read without asking. */
enum class WhatKind {
    PHOTOS, VIDEOS, RECORDINGS, FILES;

    companion object {
        /** Null for what always comes. Anything unknown is a file. */
        fun of(item: ItemV2): WhatKind? = when {
            item.mediaType == ItemV2.MEDIA_NOTE || item.isHistoryItem -> null
            item.mediaType == ItemV2.MEDIA_PHOTO -> PHOTOS
            item.mediaType == ItemV2.MEDIA_VIDEO -> VIDEOS
            item.mediaType == ItemV2.MEDIA_AUDIO -> RECORDINGS
            else -> FILES
        }
    }
}

/** The date that "only the newest" goes by (ms): when a photo or a video was taken, if that is known; else when the item was added. */
fun dateForChoice(item: ItemV2): Long =
    if ((item.mediaType == ItemV2.MEDIA_PHOTO || item.mediaType == ItemV2.MEDIA_VIDEO) && item.createdAt > 0L) item.createdAt else item.addedAt

/** What a set on Google Drive holds, as the lists have it: kinds, dates and sizes, no name and no id. Recently deleted is not in it. */
class BackupContents(internal val items: List<Item>) {
    /** [kind] null: a note, a journal page or the history. [file]: the size of the form that the set has, as it is stored; [preview]: 0 where it has none. */
    class Item(val kind: WhatKind?, val date: Long, val file: Long, val preview: Long)
}

/** The three choices of the page. */
enum class WhatChoice {
    /** Chosen at first (Owner 2026-12-27): only what comes in any case. */
    NOTHING,

    /** The ticked kinds, as far back as [NewPhoneChoice.period]. */
    NEWEST,

    EVERYTHING,
}

/** How far back the files come. */
sealed interface WhatPeriod {
    /** All files of every kind. */
    data object Everything : WhatPeriod

    /** Of the ticked kinds, those from [from] to [to] (ms, both included). */
    sealed interface Newest : WhatPeriod { val from: Long; val to: Long }
    data class LastMonth(override val from: Long) : Newest { override val to get() = Long.MAX_VALUE }
    data class LastThreeMonths(override val from: Long) : Newest { override val to get() = Long.MAX_VALUE }
    data class LastYear(override val from: Long) : Newest { override val to get() = Long.MAX_VALUE }
    data class Between(override val from: Long, override val to: Long) : Newest
}

/** [items] files with [bytes] as they are stored. */
data class WhatSize(val items: Int, val bytes: Long)

/** Where the choice stands, for its page. */
enum class WhatState {
    /** It can be [RestoreFlow.chosen]. */
    FITS,

    /** The files chosen now do not fit; a shorter time may. */
    DOES_NOT_FIT,

    /** Nothing of the ticked kinds is from these dates: only the previews and notes come. */
    NOTHING_IN_THESE_DATES,

    /** No kind is ticked: only the previews and notes come. */
    NO_KIND,

    /** The set has nothing to choose from. */
    EMPTY_BACKUP,
}

/** What the owner chose, for the join: which items' files come. The previews and notes of all always do. */
class ChosenFiles internal constructor(private val period: WhatPeriod, private val kinds: Set<WhatKind>) {
    fun has(item: ItemV2): Boolean = WhatKind.of(item)?.let { has(it, dateForChoice(item)) } ?: true

    internal fun has(kind: WhatKind, date: Long): Boolean = when (period) {
        WhatPeriod.Everything -> true
        is WhatPeriod.Newest -> kind in kinds && date in period.from..period.to
    }
}

/** How much of the phone stays free beside what is fetched from a backup: a tenth of it. */
object PhoneRoom {
    /** The tenth of [total] bytes, rounded up. */
    fun staysFree(total: Long): Long = total / 10 + if (total % 10 > 0) 1 else 0

    /** Whether [bytes] more leave that much, with [free] bytes free now. */
    fun fits(free: Long, total: Long, bytes: Long): Boolean = free - bytes >= staysFree(total)
}

/**
 * docs/DESIGN_CLOUD_2.md, part C: what comes to a new phone after a restore from Google Drive: nothing for now, only the newest or everything. Typed values only; the page has its
 * own words. [RestoreFlow.whatToFetch] is one while [RestoreStep.CHOOSE_WHAT] is on, and [RestoreFlow.chosen] takes what is chosen here.
 *
 * All sizes are of the sealed files as the set has them, the original or the smaller copy. The previews of all items and the notes come with
 * every choice, so a size has them in it. At first nothing is chosen ([WhatChoice.NOTHING], Owner 2026-12-27). Under [WhatChoice.NEWEST] the
 * last three months stand ready with every kind ticked; if they do not fit the last month, and if that does not either no kind is ticked
 * ([onlyPreviewsFit]).
 *
 * [free] and [total] are the phone's, as they were when the lists were read; [now] (ms) is what the periods count back from. Main thread.
 */
class NewPhoneChoice internal constructor(private val contents: BackupContents, val free: Long, private val total: Long, now: Long) {

    val lastMonth: WhatPeriod.Newest = WhatPeriod.LastMonth(now - 31 * DAY_MS)
    val lastThreeMonths: WhatPeriod.Newest = WhatPeriod.LastThreeMonths(now - 92 * DAY_MS)
    val lastYear: WhatPeriod.Newest = WhatPeriod.LastYear(now - 366 * DAY_MS)

    /** The previews of all items, with the notes, the journal and the history: what comes in any case. [WhatSize.items]: of how many items. */
    val previewsAndNotes: WhatSize = WhatSize(contents.items.size, contents.items.sumOf { it.preview + if (it.kind == null) it.file else 0L })

    /** Every item with a file to choose, and everything there is. */
    val everything: WhatSize = WhatSize(contents.items.count { it.kind != null }, sizeOf(WhatPeriod.Everything))

    /** (ms) of what can be chosen; null when there is nothing. */
    val oldest: Long? = contents.items.filter { it.kind != null }.minOfOrNull { it.date }
    val newest: Long? = contents.items.filter { it.kind != null }.maxOfOrNull { it.date }

    /** How much stays free, in bytes, whatever is chosen. */
    val staysFree: Long = PhoneRoom.staysFree(total)

    /** Without room for this, nothing can be restored: [neededForAnything] is not free. */
    val previewsFit: Boolean = contents.items.isEmpty() || PhoneRoom.fits(free, total, previewsAndNotes.bytes)
    val neededForAnything: Long = previewsAndNotes.bytes + staysFree

    /** What a choice of files can have at most, beside the previews and notes and what stays free. "This phone has room for ..." */
    val room: Long = (free - neededForAnything).coerceAtLeast(0)

    /** The period and the kinds that stand under "Only the newest", chosen or not. */
    private var newestPeriod by mutableStateOf(lastThreeMonths)
    private var ticked by mutableStateOf(WhatKind.entries.toSet())

    var choice by mutableStateOf(WhatChoice.NOTHING)
        private set

    /** The kinds whose files come: none under [WhatChoice.NOTHING]. */
    val kinds: Set<WhatKind> get() = if (choice == WhatChoice.NOTHING) emptySet() else ticked

    /** What is chosen, or what stands ready while nothing is. */
    val period: WhatPeriod get() = if (choice == WhatChoice.EVERYTHING) WhatPeriod.Everything else newestPeriod

    init {
        // The first that fits. Longer ones are the owner's to choose.
        listOf(lastThreeMonths, lastMonth).firstOrNull(::fits)?.let { newestPeriod = it } ?: run {
            newestPeriod = lastMonth
            ticked = emptySet()
        }
    }

    /** Neither the last month nor more fits, with every kind ticked: only what comes in any case. */
    val onlyPreviewsFit: Boolean = previewsFit && !fits(lastMonth, WhatKind.entries.toSet())

    /** Whether [choice] can be tapped. Everything stands grey when it does not fit; what fits under Only the newest its own rows say. */
    fun canChoose(choice: WhatChoice): Boolean = choice != WhatChoice.EVERYTHING || fits(WhatPeriod.Everything)

    fun choose(choice: WhatChoice) { this.choice = choice }

    fun choose(period: WhatPeriod) {
        if (period is WhatPeriod.Newest) newestPeriod = period
        choice = if (period is WhatPeriod.Newest) WhatChoice.NEWEST else WhatChoice.EVERYTHING
    }

    fun tick(kind: WhatKind, on: Boolean) {
        ticked = if (on) ticked + kind else ticked - kind
        choice = WhatChoice.NEWEST
    }

    /** The files that [period] brings now, without the previews and notes. */
    val files: WhatSize get() = countOf(period, kinds) { true }

    /** All that comes now, in bytes. */
    val bytes: Long get() = previewsAndNotes.bytes + files.bytes

    /** What is free once all of it is here. */
    val freeAfter: Long get() = free - bytes

    /** Of each kind what is from [period], ticked or not. */
    fun ofKind(kind: WhatKind): WhatSize = countOf(period, setOf(kind)) { it == kind }

    /** All that would come with [period] and these [kinds], in bytes. */
    fun sizeOf(period: WhatPeriod, kinds: Set<WhatKind> = WhatKind.entries.toSet()): Long = previewsAndNotes.bytes + countOf(period, kinds) { true }.bytes

    /** Whether that leaves a tenth of the phone free: one that does not cannot be chosen. [kinds]: those ticked under "Only the newest". */
    fun fits(period: WhatPeriod, kinds: Set<WhatKind> = ticked): Boolean = PhoneRoom.fits(free, total, sizeOf(period, kinds))

    val state: WhatState
        get() = when {
            contents.items.isEmpty() -> WhatState.EMPTY_BACKUP
            !fits(period, kinds) -> WhatState.DOES_NOT_FIT
            period is WhatPeriod.Newest && kinds.isEmpty() -> WhatState.NO_KIND
            files.items == 0 && everything.items > 0 -> WhatState.NOTHING_IN_THESE_DATES
            else -> WhatState.FITS
        }

    internal fun chosen() = ChosenFiles(period, kinds)

    private fun countOf(period: WhatPeriod, kinds: Set<WhatKind>, which: (WhatKind) -> Boolean): WhatSize {
        val chosen = ChosenFiles(period, kinds)
        var items = 0
        var bytes = 0L
        for (item in contents.items) if (item.kind != null && which(item.kind) && chosen.has(item.kind, item.date)) {
            items++
            bytes += item.file
        }
        return WhatSize(items, bytes)
    }

    companion object {
        private const val DAY_MS = 24L * 60 * 60 * 1000

        /** A preview is this large on Drive, whatever it shows. */
        internal val PREVIEW_BYTES = ContainerV2.containerSize(ItemKind.THUMBNAIL, 0)
    }
}
