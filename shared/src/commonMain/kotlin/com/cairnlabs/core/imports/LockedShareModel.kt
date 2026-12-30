package com.cairnlabs.core.imports

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.engine.v2.InboxCapture
import com.cairnlabs.core.engine.v2.InboxUnavailableException
import com.cairnlabs.core.engine.v2.InboxWriterV2
import com.cairnlabs.core.format.v2.ItemV2

/**
 * Another app's share while the vault is locked (P17.3, plan "P17.3"): **Save to vault** seals each item into the
 * locked inbox (spec §14.2) without unlocking; **Unlock first** is P9.2's path (the items wait for the unlock);
 * **Cancel** forgets them. Main thread, except [saveOne], which runs on [worker].
 *
 * - **Nothing is saved without the owner's tap** (W-19): an app can send to the share target without the chooser,
 *   so a share only ever raises the question; [save] is the Save button's.
 * - Only the items' handles are held ([IncomingShare]); nothing is read until Save. It reads and writes nothing of
 *   the vault but `vault.hdr` and `inbox.pub` (the writer's) and never shows anything already in it.
 * - After a save: "Saved N items. Unlock to see them.", with what could not be saved, then Done goes back to the
 *   app that shared ([leave]).
 * - The save is not stopped by leaving the screen (the owner chose it); [stop] stops it after the item in progress.
 */
class LockedShareModel(
    private val incoming: IncomingShare,
    /** Worker thread: seals one item into the inbox. Throws [InboxUnavailableException] when `inbox.pub` is gone. */
    private val saveOne: (Any) -> ImportItemResult,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    /** Back to the app that shared (on Android, the vault's task goes behind it). */
    private val leave: () -> Unit,
) {
    /** A share came in while locked with the inbox ready, and the owner has not answered yet. */
    private var asked by mutableStateOf(false)

    var running by mutableStateOf(false)
        private set
    var total by mutableIntStateOf(0)
        private set
    var processed by mutableIntStateOf(0)
        private set
    var saved by mutableIntStateOf(0)
        private set
    var failed by mutableIntStateOf(0)
        private set
    var locationNotRemoved by mutableIntStateOf(0)
        private set

    /** `inbox.pub` went away part-way: this many were not tried. */
    var notTried by mutableIntStateOf(0)
        private set
    var stopped by mutableStateOf(false)
        private set

    /** Review M3: the phone was nearly full, so this many were not saved (the next unlock needs room). */
    var noSpace by mutableIntStateOf(0)
        private set

    /** A summary is waiting to be read. */
    var finished by mutableStateOf(false)
        private set

    /** Done goes back to the sharing app; not once the app has left the screen (it is opened again from elsewhere). */
    private var leaveOnDone = true

    /** Another share came while one was being saved or summed up: it is asked about after Done. */
    private var askNext = false

    @kotlin.concurrent.Volatile
    private var stopRequested = false

    /**
     * Whether Save is offered: not once Pro has ended (Phase 11 §6.1), when the question offers Unlock first and Cancel
     * only. As the share arrived.
     */
    var canSave by mutableStateOf(true)
        private set

    /** The question is up. */
    val asking: Boolean get() = asked && incoming.waiting && !running && !finished

    /** The locked share screen shows (instead of the unlock screen). */
    val shown: Boolean get() = asking || running || finished

    /**
     * A share arrived while the vault is locked ([IncomingShare.arrived] has taken it). [inboxReady]: a vault exists
     * and `inbox.pub` is there ([InboxWriterV2.available]); without it the share waits for an unlock, as in P9.2.
     */
    fun arrived(inboxReady: Boolean, canSave: Boolean = true) {
        this.canSave = canSave
        leaveOnDone = true
        if (running || finished) {
            askNext = inboxReady
            return
        }
        asked = inboxReady && incoming.waiting
    }

    /** The Save to vault button: the owner's tap (W-19). */
    fun save() {
        if (!asking || !canSave) return
        obscuredTap = false
        val items = incoming.take()
        asked = false
        start(items)
    }

    /** P9.2's path: the items wait on the unlock screen, and are asked about after the unlock. */
    fun unlockFirst() {
        asked = false
    }

    /** Nothing is written; back to the app that shared. */
    fun cancel() {
        if (!asking) return
        asked = false
        incoming.drop()
        leave()
    }

    /** Stops the save, within the item in progress (review M4: its tmp/ file is deleted); what was saved stays. */
    fun stop() {
        if (running) stopRequested = true
    }

    /** True once [stop] was asked: the item being sealed stops at its next check ([LockedSave]). Any thread. */
    val stopping: Boolean get() = stopRequested

    /**
     * Back (review I1): on the question it is Cancel; during the save the app goes behind the one that shared, as
     * Done does, and the save carries on (the activity stays, and with it the share's read grants); on the summary
     * it is Done.
     */
    fun back() {
        when {
            running -> leave()
            finished -> done()
            asking -> cancel()
        }
    }

    /**
     * Review M1: where the Save to vault button is, in window pixels (left, top, right, bottom), while it is on
     * screen; null otherwise. A tap there that another app's window covers is dropped ([dropsObscuredTap]).
     */
    var saveButtonBounds: FloatArray? = null

    /** A tap on Save was dropped because another app was drawn over the screen: the screen says so. */
    var obscuredTap by mutableStateOf(false)
        private set

    /** Main thread, for every touch-down: true drops one that is obscured and lands on Save while the question is up. */
    fun dropsObscuredTap(x: Float, y: Float, obscured: Boolean): Boolean {
        if (!obscured || !asking) return false
        val b = saveButtonBounds ?: return false
        if (x < b[0] || x > b[2] || y < b[1] || y > b[3]) return false
        obscuredTap = true
        return true
    }

    /** The summary has been read: the next share's question, or back to the app that shared. */
    fun done() {
        if (!finished) return
        finished = false
        if (askNext && incoming.waiting) {
            askNext = false
            asked = true
            return
        }
        askNext = false
        if (leaveOnDone) leave()
    }

    /**
     * The app left the screen: a waiting question goes with the share ([IncomingShare] drops it); a save goes on, and
     * its summary waits for the owner's return, when Done stays in the app (it was opened again from elsewhere).
     */
    fun onBackground() {
        asked = false
        askNext = false
        leaveOnDone = false
    }

    private fun start(items: List<Any>) {
        if (items.isEmpty()) return
        running = true
        finished = false
        total = items.size
        processed = 0
        saved = 0
        failed = 0
        locationNotRemoved = 0
        notTried = 0
        noSpace = 0
        stopped = false
        stopRequested = false
        worker {
            var left = 0
            var full = 0
            // Review M7: whatever a parser throws, the screen ends ("Saving..." never stays in place of the unlock screen).
            try {
                for ((i, item) in items.withIndex()) {
                    if (stopRequested) break
                    val result = try {
                        saveOne(item)
                    } catch (e: InboxUnavailableException) {
                        left = items.size - i
                        break
                    } catch (e: NotEnoughSpaceException) {
                        full = items.size - i
                        break
                    } catch (e: StoppedException) {
                        break
                    } catch (e: Throwable) {
                        ImportItemResult.FAILED
                    }
                    main {
                        processed++
                        when (result) {
                            ImportItemResult.ADDED -> saved++
                            ImportItemResult.LOCATION_NOT_REMOVED -> locationNotRemoved++
                            ImportItemResult.NOT_MEDIA, ImportItemResult.FAILED, ImportItemResult.ANOTHER_FILE -> failed++
                            // A locked save is never limited (Phase 11 §4.2), so these do not arrive.
                            ImportItemResult.OVER_PHOTO_LIMIT, ImportItemResult.OVER_VIDEO_LIMIT, ImportItemResult.OVER_FILE_LIMIT -> failed++
                        }
                    }
                }
            } finally {
                val wasStopped = stopRequested
                main {
                    running = false
                    notTried = left
                    noSpace = full
                    stopped = wasStopped
                    finished = true
                }
            }
        }
    }

    /** "Saved 3 items. Unlock to see them." and what was not saved. */
    fun summary(): String = summaryOf(saved, failed, locationNotRemoved, notTried, stopped, noSpace)

    companion object {
        /** The buttons' words (plan P17.3). */
        const val SAVE = "Save to vault"
        const val UNLOCK_FIRST = "Unlock first"

        /** The question's text under [IncomingShare.question]. */
        fun promise(count: Int): String = if (count == 1) {
            "It is encrypted on this phone without unlocking the vault; you can see it after you unlock. The original stays in the other app; delete it there if you want it only in the vault."
        } else {
            "They are encrypted on this phone without unlocking the vault; you can see them after you unlock. The originals stay in the other app; delete them there if you want them only in the vault."
        }

        /** The question's text once Pro has ended: why there is no Save. */
        fun noSave(count: Int): String = if (count == 1) {
            "Saving without unlocking is part of Pro. Unlock the vault to add it. The original stays in the other app."
        } else {
            "Saving without unlocking is part of Pro. Unlock the vault to add them. The originals stay in the other app."
        }

        fun progress(processed: Int, total: Int): String = "Saving ${minOf(processed + 1, total)} of $total"

        /** Review M1: under the buttons when a tap on Save was dropped. */
        const val OBSCURED = "Another app is drawing over this screen, so Save to vault did not work. Close that app's bubble or overlay, then tap again."

        fun summaryOf(saved: Int, failed: Int, locationNotRemoved: Int, notTried: Int, stopped: Boolean, noSpace: Int = 0): String = buildString {
            append(
                when (saved) {
                    0 -> "Nothing was saved."
                    1 -> "Saved 1 item. Unlock to see it."
                    else -> "Saved $saved items. Unlock to see them."
                },
            )
            if (failed > 0) append(if (failed == 1) " 1 could not be saved." else " $failed could not be saved.")
            if (locationNotRemoved > 0) {
                append(if (locationNotRemoved == 1) " 1 was not saved: its location could not be removed." else " $locationNotRemoved were not saved: their location could not be removed.")
            }
            if (notTried > 0) append(if (notTried == 1) " 1 was not saved: unlock the vault once, then share it again." else " $notTried were not saved: unlock the vault once, then share them again.")
            if (noSpace > 0) {
                append(if (noSpace == 1) " 1 was not saved: the phone is nearly full. Free some space, then share it again." else " $noSpace were not saved: the phone is nearly full. Free some space, then share them again.")
            }
            if (stopped) append(" Stopped.")
        }
    }
}

/** Review M3: a locked save would leave the phone with less than [LockedSave.SPARE_BYTES] free. Nothing more is written. */
class NotEnoughSpaceException : Exception("not enough free space")

/** Review M4: the owner tapped Stop while an item was being sealed; its `tmp/` file is deleted by the writer. */
class StoppedException : Exception("stopped")

/**
 * One shared item saved while locked (P17.3): the file import's own pipeline ([ItemPipeline.sharedLocked]) into the
 * locked inbox, `source` 4, with the fix round's guards. Worker thread.
 */
object LockedSave {
    /**
     * Review M3: what a locked save always leaves free. The next unlock must write `inbox.pub` and two index commits
     * before the owner can delete anything, and a full disk would stop it.
     */
    const val SPARE_BYTES: Long = 50L * 1024 * 1024

    /** How often, in bytes read, the stream checks the space and Stop. */
    internal const val CHECK_EVERY: Long = 4L * 1024 * 1024

    /**
     * @param freeBytes the free space where the vault is, or null if it cannot be told.
     * @throws NotEnoughSpaceException before anything is written when the item (its size, if known) would leave less
     *   than [SPARE_BYTES]; or part-way, when the space runs low.
     * @throws StoppedException part-way, when [stop] turns true.
     * @throws com.cairnlabs.core.engine.v2.InboxUnavailableException when `inbox.pub` is gone.
     */
    fun saveOne(src: ImportSource, writer: InboxWriterV2, now: () -> Long, freeBytes: () -> Long?, stop: () -> Boolean): ImportItemResult {
        if (stop()) throw StoppedException()
        val free = freeBytes()
        if (free != null && free - (src.size() ?: 0L).coerceAtLeast(0L) < SPARE_BYTES) throw NotEnoughSpaceException()
        return ItemPipeline.sharedLocked(src, writer.itemSink(freeBytes, stop), now)
    }
}

/**
 * The locked inbox as an [ItemSink] (P17.3): the item made by [ItemPipeline], exactly as for the open vault, is
 * sealed with [InboxWriterV2.save] (kind 2, spec §6.2) with no key and no unlock. What kind 2 carries:
 *
 * - `created_at`: a photo's or video's own date; for a file, or a picture with no date, the save time. The fold-in
 *   gives `added_at` = `created_at` (kind 2 has none); the app's pass after it ([AfterFoldIn]) then sets `added_at`
 *   to the fold time. The save time stays as a sane fallback if that pass never runs (the vault locked first).
 * - The name, cut to the 255 UTF-8 bytes kind 2 holds, keeping its extension ([fitName]).
 * - Not carried (no field, no format change): `modified_on_import` and a PDF's page count; [AfterFoldIn] sets both.
 *
 * While it streams, every [LockedSave.CHECK_EVERY] bytes, it stops on [stop] or when [freeBytes] falls under
 * [LockedSave.SPARE_BYTES] (review M3, M4); the writer then deletes its `tmp/` file.
 */
fun InboxWriterV2.itemSink(freeBytes: () -> Long? = { null }, stop: () -> Boolean = { false }): ItemSink = ItemSink { item, content, thumbnail ->
    val ownDate = item.mediaType != ItemV2.MEDIA_FILE && item.createdAt != 0L
    var read = 0L
    var nextCheck = LockedSave.CHECK_EVERY
    val guarded = com.cairnlabs.core.io.ByteSource { into ->
        val n = content.read(into)
        if (n > 0) {
            read += n
            if (read >= nextCheck) {
                nextCheck = read + LockedSave.CHECK_EVERY
                if (stop()) throw StoppedException()
                val free = freeBytes()
                if (free != null && free < LockedSave.SPARE_BYTES) throw NotEnoughSpaceException()
            }
        }
        n
    }
    save(
        InboxCapture(
            mediaType = item.mediaType,
            mimeType = item.mimeType,
            source = item.source,
            createdAt = if (ownDate) item.createdAt else item.addedAt,
            width = item.width,
            height = item.height,
            durationMs = item.durationMs,
            originalName = fitName(item.originalName, KIND2_NAME_BYTES),
        ),
        guarded,
        thumbnail,
    )
}

/**
 * [name] cut to [maxBytes] of UTF-8 at a character's edge, keeping its extension (review M5: the last `.ext` of at
 * most 10 characters, as `safeFileName` treats one), so a long name ending in ".pdf" stays a ".pdf".
 */
internal fun fitName(name: String, maxBytes: Int): String {
    if (name.encodeToByteArray().size <= maxBytes) return name
    val dot = name.lastIndexOf('.')
    val ext = if (dot > 0 && name.length - dot - 1 in 1..10) name.substring(dot) else ""
    val extBytes = ext.encodeToByteArray().size
    if (ext.isEmpty() || extBytes >= maxBytes) return utf8Prefix(name, maxBytes)
    return utf8Prefix(name.substring(0, dot), maxBytes - extBytes) + ext
}

/** Room for a name in a kind 2 payload (spec §6.2). */
internal const val KIND2_NAME_BYTES = 255

/** The longest start of [s] that is at most [maxBytes] in UTF-8, never splitting a character. */
internal fun utf8Prefix(s: String, maxBytes: Int): String {
    if (s.encodeToByteArray().size <= maxBytes) return s
    var bytes = 0
    var i = 0
    while (i < s.length) {
        val c = s[i]
        val pair = c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()
        val n = when {
            pair -> 4
            c.code < 0x80 -> 1
            c.code < 0x800 -> 2
            else -> 3
        }
        if (bytes + n > maxBytes) break
        bytes += n
        i += if (pair) 2 else 1
    }
    return s.substring(0, i)
}
