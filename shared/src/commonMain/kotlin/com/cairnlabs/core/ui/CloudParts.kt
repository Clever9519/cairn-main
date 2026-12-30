package com.cairnlabs.core.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.backup.auto.CloudOpen
import com.cairnlabs.core.backup.auto.CloudReason
import com.cairnlabs.core.backup.auto.CloudSeveral
import com.cairnlabs.core.backup.auto.CloudSource
import com.cairnlabs.core.backup.auto.CloudState
import com.cairnlabs.core.backup.auto.DownloadQueue
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.hasPreviewFile
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.ItemV2

/** What the buttons of a [CloudBar] do outside the item itself, all of it the app's own as it is. */
class CloudActions(
    val useMobileData: () -> Unit = {},
    val signIn: () -> Unit = {},
    val turnOn: () -> Unit = {},
    val chooseFolder: () -> Unit = {},
    val seeStorage: () -> Unit = {},
    /** To Recently deleted, with Undo. */
    val delete: (ItemV2) -> Unit = {},
)

/**
 * The open vault's items that are only in the backup, for the pages (docs/PLAN_CLOUD_3.md, 3.12): the one that is on the screen, and several for a share, a save
 * or a download. One per open vault, from [com.cairnlabs.core.AppHost.openCloud]; null where there is nothing of this, and then every page is as it was.
 *
 * - **Only the item on the screen is fetched** ([show]). Leaving it ends the fetch and lets the copy go, but for what a share still holds.
 * - An item whose file is on this phone is never opened through [CloudOpen]: it has no bar, and nothing waits.
 * - [close] at the lock and when the screen goes: nothing goes on, and nothing that waited happens later.
 *
 * Public calls on the main thread. [worker] reads the disk and may run several tasks at once. The screen calls [changed] whenever [state], [several] or the
 * queue's answer is another.
 */
class CloudParts(
    private val vault: UnlockedVaultV2,
    private val cloud: CloudOpen,
    /** Null right after an unlock, until the lists are merged. */
    private val queue: () -> DownloadQueue?,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
) {
    val state: CloudState? get() = cloud.state
    val several: CloudSeveral? get() = cloud.several

    /** For the row and card of "Download everything". */
    val downloads: DownloadQueue? get() = queue()

    /** Whether the lists say that an item is only in the backup: the first answer for one that nobody has looked at yet. */
    var listed: (ObjectId) -> Boolean = { false }

    /** The file of the item on the screen can be read now: its page reads it. Also when it was here all the time. */
    var onHere: (ItemV2) -> Unit = {}

    var actions: CloudActions = CloudActions()

    /** Once closed nothing begins any more. */
    @kotlin.concurrent.Volatile
    private var closed = false

    // ---- The item on the screen --------------------------------------------------------------------

    /** What a look at the disk said of the item on the screen. */
    private class Look(val away: Boolean, val previewHere: Boolean, val folder: Boolean)

    /** The item whose page is on the screen; null for none. */
    var page by mutableStateOf<ItemV2?>(null)
        private set
    private var look by mutableStateOf<Look?>(null)
    private var cancelled by mutableStateOf(false)

    /** It is to stay on this phone, also after another try. */
    private var keeps = false
    private var edit: (() -> Unit)? = null

    /** A button that led out of the page was tapped: once the backup is as it has to be, the item opens by itself. */
    private var again = false

    /** [onHere] was told. */
    private var told = false

    /** [item]'s page is on the screen now, and no other. The same one again changes nothing. */
    fun show(item: ItemV2?) {
        if (closed) return
        val was = page
        if (item?.id == was?.id) {
            if (item != null && item != was) page = item // renamed, or a star
            return
        }
        leave()
        val now = item?.takeIf { !vault.isLocked } ?: return
        page = now
        worker {
            val found = runCatching {
                if (vault.isLocked) null else Look(
                    away = !vault.hasContainer(now.id),
                    previewHere = vault.hasPreviewFile(now.id),
                    // As [CloudOpen] looks: the original before a smaller copy, and of two the folder.
                    folder = vault.manifest.backupOnly.mapNotNull { h -> h.items.firstOrNull { it.id == now.id }?.let { h to it } }
                        .minWithOrNull(compareBy({ it.second.copy != null }, { it.first.kind != BackupHold.FOLDER }))?.first?.kind == BackupHold.FOLDER,
                )
            }.getOrNull()
            main {
                if (found == null || closed || page?.id != now.id || vault.isLocked) return@main
                look = found
                if (found.away) fetch() else here(now)
            }
        }
    }

    private fun leave() {
        edit = null
        keeps = false
        again = false
        cancelled = false
        told = false
        look = null
        page = null
        cloud.close()
    }

    private fun fetch() {
        val item = page ?: return
        cancelled = false
        told = false
        if (keeps) cloud.openToKeep(item) else cloud.open(item)
    }

    private fun here(item: ItemV2) {
        if (told) return
        told = true
        again = false
        onHere(item)
        if (look?.away == false || state is CloudState.Kept) edit?.also { edit = null }?.invoke()
    }

    /** Worker. The file of [item] is not on this phone, as far as it can be told; for [com.cairnlabs.core.files.FilesTabModel.isAway]. */
    fun isAway(item: ItemV2): Boolean = !closed && runCatching { !vault.isLocked && !vault.hasContainer(item.id) }.getOrDefault(false)

    /** Worker. As [isAway], and there is no copy to look at either; for [com.cairnlabs.core.viewer.ViewerModel.away]. */
    fun cannotBeRead(item: ItemV2): Boolean = isAway(item) && vault.viewCopies.of(item.id) == null

    /** Its file cannot be read yet, so Share, Edit, "Save to device" and "Make a doc scan" are grey, and nothing plays. */
    fun waits(id: ObjectId): Boolean {
        val found = look?.takeIf { page?.id == id } ?: return listed(id)
        return found.away && state !is CloudState.Shown && state !is CloudState.Kept
    }

    /** The small cloud mark after the date, and "Download to this phone" in the menu: only for what is only in the backup. */
    fun mark(id: ObjectId): Boolean {
        val found = look?.takeIf { page?.id == id } ?: return listed(id)
        return found.away && state !is CloudState.Kept && (state as? CloudState.Stopped)?.why != CloudReason.Nowhere
    }

    /** The mark says "Encrypted folder" instead of "Encrypted cloud". */
    val inFolder: Boolean get() = look?.folder == true

    /** For [timedCloudBar]. Null: no bar. */
    val bar: CloudBar?
        get() = look?.takeIf { it.away }?.let { cloudBar(state, it.folder, it.previewHere, cancelled) }

    /** "Cancel" on the bar. */
    fun cancel() {
        if (page == null) return
        edit = null
        keeps = false
        again = false
        cancelled = true
        cloud.cancel()
    }

    /** "Open" and "Try again". */
    fun tryAgain() {
        if (closed || look?.away != true) return
        val now = state
        if (now is CloudState.Shown && now.notKept) return cloud.keep()
        if (now is CloudState.Stopped || now is CloudState.Preview && cancelled) fetch()
    }

    /** "Download to this phone", also while it is still opening. */
    fun keep() {
        val item = page ?: return
        if (closed || look?.away != true) return
        keeps = true
        if (state is CloudState.Stopped || cancelled) fetch() else cloud.openToKeep(item)
    }

    /**
     * An edit puts something new in the item's place, so the item comes to this phone first: [start] runs at once where it is here, else when it is, once.
     * Another page, "Cancel", a fetch that ends in nothing and a lock drop it.
     */
    fun edit(item: ItemV2, start: () -> Unit) {
        if (closed || vault.isLocked) return
        if (page?.id != item.id) return if (listed(item.id)) Unit else start()
        val found = look
        if (found == null) {
            // Not looked at yet: a moment.
            keeps = true
            edit = start
            return
        }
        if (!found.away || state is CloudState.Kept) return start()
        edit = start
        keep()
    }

    /** The button of [bar]. */
    fun act(action: CloudAction) {
        val item = page ?: return
        when (action) {
            CloudAction.CANCEL -> cancel()
            CloudAction.OPEN, CloudAction.TRY_AGAIN -> tryAgain()
            CloudAction.USE_MOBILE_DATA -> { again = true; actions.useMobileData() }
            CloudAction.SIGN_IN -> { again = true; actions.signIn() }
            CloudAction.TURN_ON -> { again = true; actions.turnOn() }
            CloudAction.CHOOSE_FOLDER -> { again = true; actions.chooseFolder() }
            CloudAction.SEE_STORAGE -> actions.seeStorage()
            CloudAction.DELETE -> actions.delete(item)
        }
    }

    /** The backup's own state changed: what a button asked for may be done. Once more, and again only while the reason is one of those. */
    fun backupChanged() {
        val why = (state as? CloudState.Stopped)?.why
        if (!again || why == null) return
        if (why is CloudReason.WaitsForWifi || why is CloudReason.SignIn || why == CloudReason.DriveOff || why is CloudReason.FolderNotReachable) fetch() else again = false
    }

    // ---- Several, for a share or a save ----------------------------------------------------------------

    /** What one line has to say after several were asked for ([CloudText]); null for nothing. */
    var said by mutableStateOf<String?>(null)
        private set

    fun dismissSaid() { said = null }

    private class Use(val items: List<ItemV2>, val then: (ready: List<ItemV2>, done: () -> Unit) -> Unit)

    private var use: Use? = null

    /** "Getting 2 of 5", with [stop]. Null: nothing is being fetched for a share or a save. */
    val getting: String? get() = (several as? CloudSeveral.Fetching)?.let(CloudText::getting)

    /**
     * [then] once the files of [items] can be read, with those that can; [then] calls its second argument when it needs them no more (a share holds what it needs
     * from its start). Nothing is fetched where all are here. What could not be had is [said], and with none left [then] does not run.
     */
    fun use(items: List<ItemV2>, then: (ready: List<ItemV2>, done: () -> Unit) -> Unit) {
        if (closed || vault.isLocked || items.isEmpty()) return
        stop()
        said = null
        val now = Use(items, then)
        use = now
        worker {
            val away = runCatching { !vault.isLocked && items.any { !vault.hasContainer(it.id) } }.getOrDefault(false)
            main {
                if (use !== now || closed || vault.isLocked) return@main
                if (away) return@main cloud.openAll(items)
                use = null
                then(items) {}
            }
        }
    }

    /** "Stop": the share or the save does not happen. */
    fun stop() {
        use = null
        cloud.closeAll()
    }

    private fun severalChanged(now: CloudSeveral) {
        val asked = use ?: return
        when (now) {
            is CloudSeveral.Fetching -> {}
            is CloudSeveral.NoSpace -> {
                stop()
                said = CloudText.noSpaceForAll(now.needed, now.free)
            }
            is CloudSeveral.Ready -> {
                use = null
                val failed = now.failed.mapTo(HashSet()) { it.item.id }
                val ready = asked.items.filter { it.id !in failed }
                said = CloudText.gotSeveral(ready.size, now.failed)
                if (ready.isEmpty()) return cloud.closeAll()
                var over = false
                asked.then(ready) {
                    // Not the copies of a share that was asked for since.
                    if (!over && use == null) cloud.closeAll()
                    over = true
                }
            }
        }
    }

    // ---- Several, to stay --------------------------------------------------------------------------------

    private var asked = false

    /** "Download" of what is chosen: [said] tells what comes of it. */
    fun download(items: List<ItemV2>) {
        if (closed || vault.isLocked || items.isEmpty()) return
        val queue = queue()
        said = if (queue == null) CloudText.NOT_KEPT else null
        asked = queue != null
        queue?.these(items)
    }

    // --------------------------------------------------------------------------------------------------------

    /** [state], [several] or the queue's [DownloadQueue.chosen] is another. */
    fun changed() {
        if (closed || vault.isLocked) return
        when (val now = state) {
            is CloudState.Loading -> look?.let { l -> (now.from is CloudSource.Folder).let { if (it != l.folder) look = Look(l.away, l.previewHere, it) } }
            is CloudState.Shown -> {
                page?.takeIf { it.id == now.item.id }?.let(::here)
                if (now.notKept) edit = null
            }
            is CloudState.Kept -> page?.takeIf { it.id == now.item.id }?.let { item ->
                here(item)
                // It was shown before it was kept: the page has it, and only the edit waited.
                edit?.also { edit = null }?.invoke()
            }
            is CloudState.Stopped -> edit = null
            // Playing: only after [CloudOpen.openToPlay], which no page calls yet.
            is CloudState.Preview, is CloudState.Playing, null -> {}
        }
        several?.let(::severalChanged)
        if (asked) queue()?.chosen?.let {
            asked = false
            said = CloudText.chosen(it)
        }
    }

    /** Inside the lock, and when the screen goes. */
    fun close() {
        closed = true
        leave()
        stop()
        asked = false
        said = null
    }
}
