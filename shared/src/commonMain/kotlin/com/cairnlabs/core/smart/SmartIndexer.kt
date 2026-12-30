package com.cairnlabs.core.smart

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.addSmartEntries
import com.cairnlabs.core.engine.v2.dropStaleSmartShards
import com.cairnlabs.core.engine.v2.knowSmartModels
import com.cairnlabs.core.engine.v2.isShown
import com.cairnlabs.core.engine.v2.smartIndexed
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartEntry
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.format.v2.SmartShardCodec

/** Something on this phone that looks at an area's items and keeps what it finds in shards (VAULT_FORMAT §27). */
interface SmartModel {
    /** §27.1's kind, and the id that changes whenever the model or its preparation does. */
    val kind: Long
    val modelId: String

    fun wants(item: ItemV2): Boolean

    /** The owner has this model on in [vault]'s area (text reading is off until turned on, §27.1), and it can run now. */
    fun isOn(vault: UnlockedVaultV2): Boolean = true

    /** The owner's switch alone, also while the model's files are not here ([NeedsModels]). */
    fun switchedOn(vault: UnlockedVaultV2): Boolean = isOn(vault)

    /** [items], newest first, in the order this model should read them. */
    fun inOrder(items: List<ItemV2>): List<ItemV2> = items

    /**
     * Looks at [file], which is on this phone, and says what came of it ([SmartLook]); an exception counts as
     * [SmartLook.Unreadable], and [ModelNotLoaded] as [SmartLook.NoModel]. Asks [keepGoing] between its steps and gives
     * up with [SmartLook.Stopped] when that is false. What it found is the caller's to wipe; the model wipes its own
     * buffers. Never a file, never the network. Worker thread.
     */
    fun look(file: SmartFile, keepGoing: () -> Boolean): SmartLook

    /** The vault locked or closed: let go of the model, and forget that it would not load. Worker thread, once. */
    fun close() {}

    /**
     * This run has nothing left for this model: let go of what is large and only reading needs, so one model at a time
     * is in memory (2026-12-25); the next [look] loads it again. Worker thread; may come more than once.
     */
    fun rest() {}
}

/**
 * [model] once its downloaded files are here (Owner 2026-12-25): until [ready], it counts as off, so the loop neither
 * plans its items nor marks them as failed. Its shards are kept meanwhile (§27.3: only a changed model id drops them).
 */
class NeedsModels(private val model: SmartModel, private val ready: () -> Boolean) : SmartModel by model {
    override fun isOn(vault: UnlockedVaultV2): Boolean = model.isOn(vault) && ready()

    override fun switchedOn(vault: UnlockedVaultV2): Boolean = model.switchedOn(vault)
}

/** The kind of shard (§27.1) a downloaded feature's model fills. */
val SmartFeature.kind: Long
    get() = when (this) {
        SmartFeature.PHOTO_SEARCH -> SmartShard.KIND_IMAGE_VECTORS
        SmartFeature.FACES -> SmartShard.KIND_FACES
        SmartFeature.TEXT_READING -> SmartShard.KIND_TEXT
        SmartFeature.SPEECH -> SmartShard.KIND_TRANSCRIPTS
    }

/**
 * The indexing loop of one open vault (§27.3). It runs only while the vault is unlocked and [mayRun] (the app is on
 * screen); it takes no grace and no idle hold, so it never keeps a vault open. With no models it does nothing.
 *
 * One item is one task on [worker], a thread of its own, so a lock is seen between items and [SmartModel.look] sees it
 * between steps. What was found waits in memory for [BATCH_ITEMS] items, [BATCH_BYTES], or [BATCH_MS] of reading, and
 * then goes in with one commit; a pause (heat, battery, off screen) puts in what waits first, with the item just read
 * when it was finished. [stop], called inside the lock, wipes what still waits, so a lock loses at most [BATCH_MS] of
 * reading (2026-12-25: a recording's transcript or a long PDF's text is kept as soon as it is read, not after 19 more).
 * Lost work is done again.
 *
 * What it could not do is told apart (review 9.4 and 9.9, 2026-12-25). An item whose file is not on this phone is never
 * looked at. A file that could not be read is left until the next unlock. A model that would not load is left whole until
 * then, its items simply unread, and the other models go on. All of that is in [tried], in memory only: one loop lives
 * for one unlock.
 */
class SmartIndexer(
    private val vault: UnlockedVaultV2,
    private val models: List<SmartModel>,
    private val worker: (() -> Unit) -> Unit,
    /** Milliseconds since the epoch. */
    private val now: () -> Long,
    /** Any thread. */
    private val mayRun: () -> Boolean = { true },
    /** Counts runs that began and never ended; null in tests that do not ask. */
    private val guard: SmartRunGuard? = null,
    /** After each commit that kept something, on the worker: search reads the shards again. */
    private val onCommitted: () -> Unit = {},
    /**
     * How far each model is in this area, on the worker ([SmartProgress]). Called when a run plans, after each item,
     * when a model has nothing left, and when the run ends. Counts only, no ids.
     */
    private val onProgress: (SmartProgress) -> Unit = {},
    /** [busy] may have changed: read it again, as another change can have come meanwhile. Any thread. */
    private val onBusy: () -> Unit = {},
    /** Where [start] runs when the vault's items changed. It is asked for under the vault's change lock, so it only posts. */
    private val soon: (() -> Unit) -> Unit = worker,
) {
    /** What this unlock's reading could not do, for [smartReadStates]. */
    val tried = SmartTried()

    @kotlin.concurrent.Volatile
    private var stopped = false

    // The worker's own.
    private var active = false
    private var again = false

    /**
     * A run is asked for, planning or reading, and the loop may really go. True from inside [start], before it returns,
     * and without a gap until nothing is asked for any more: also between a run and the next one it was asked for
     * meanwhile. Never true while stopped, off screen or paused when asked, after two crashes, or with every model off
     * or not downloaded. Every way a run can end makes it false, so what waits on it (Read now) always lets go.
     */
    @kotlin.concurrent.Volatile
    var busy = false
        private set

    private val busyGuard = UseGuard()

    // Under busyGuard: starts asked for that the worker has not come to, and whether a run is going on.
    private var asked = 0
    private var running = false

    // However an item arrives (added on any tab, recorded, shared, filed from the inbox, restored, synced) it is read, and
    // one that left is off the counts. This loop's own commits change no items, so they never start it again.
    private val itemsChanged: () -> Unit = { if (!stopped) soon(::start) }

    init {
        if (models.isNotEmpty()) {
            // Before the first run, which heat or a low battery can put off for the whole unlock: a sync needs it (§27.7).
            vault.knowSmartModels(modelIds())
            vault.onItemsChanged = itemsChanged
        }
    }

    private fun modelIds() = models.associate { it.kind to it.modelId }

    private val waitingGuard = UseGuard()
    private val waiting = ArrayList<SmartEntry>()

    // The worker's own: when reading began for what waits now (-1: nothing waits).
    private var batchSince = -1L

    private class Job(val model: SmartModel, val item: ItemV2)

    // The worker's own: each model's counts in this run.
    private val progress = HashMap<Long, SmartProgress>()

    /** After the unlock, by itself when the vault's items changed, and when the app is on screen again. One run at a time. Any thread. */
    fun start() {
        if (models.isEmpty() || stopped) return
        // Said before this returns, and taken back once the worker has come to it: by then the run itself says so.
        val counted = mayBegin()
        if (counted) busyIs { asked++ }
        worker {
            try {
                if (active) {
                    again = true
                } else if (goes() && guard?.tripped != true) {
                    active = true
                    again = false
                    if (anyOn()) busyIs { running = true }
                    val jobs = runCatching { plan() }.getOrDefault(emptyList())
                    if (jobs.isNotEmpty()) guard?.begin()
                    step(jobs, 0)
                }
            } finally {
                if (counted) busyIs { asked-- }
            }
        }
    }

    /** A run asked for now would really go. The crash marker counts the run going on as one, so it is asked only without one. */
    private fun mayBegin() = goes() && (busyGuard.exclusive { running } || guard?.tripped != true) && anyOn()

    private fun anyOn() = runCatching { models.any { it.isOn(vault) } }.getOrDefault(false)

    private fun busyIs(change: () -> Unit) {
        val changed = busyGuard.exclusive {
            change()
            val now = !stopped && (asked > 0 || running)
            (now != busy).also { busy = now }
        }
        if (changed) runCatching(onBusy)
    }

    /**
     * The model files of [kind] were downloaded again while this vault is open: a model that would not load is tried once
     * more. Nothing changes for one that had not failed. Any thread.
     */
    fun modelCameBack(kind: Long) {
        if (models.isEmpty() || stopped) return
        worker {
            if (!stopped && tried.loadAgain(kind)) models.filter { it.kind == kind }.forEach { m -> runCatching { m.close() } }
        }
        start()
    }

    /** For good: the vault is locking, or its screens are gone. What waits is wiped before this returns. Any thread. */
    fun stop() {
        if (stopped) return
        stopped = true
        if (vault.onItemsChanged === itemsChanged) vault.onItemsChanged = null
        wipeWaiting()
        busyIs { running = false }
        guard?.ended()
        if (models.isNotEmpty()) worker { models.forEach { m -> runCatching { m.close() } } }
    }

    private fun goes() = !stopped && !vault.isLocked && mayRun()

    /** One model after the other, each with its own order: newest first, or [SmartModel.inOrder]'s. */
    private fun plan(): List<Job> {
        vault.dropStaleSmartShards(modelIds())
        val items = shownItems()
        progress.clear()
        // Asked of the disk once a run for an item, and only for items with something still to read.
        val here = HashMap<ObjectId, Boolean>()
        return models.filter { it.isOn(vault) }.flatMap { model ->
            val (counts, todo) = stateOf(model, items, here)
            report(counts)
            model.inOrder(todo).map { Job(model, it) }
        }
    }

    /** Newest first. */
    private fun shownItems(): List<ItemV2> {
        val at = now()
        return vault.manifest.items.filter { it.isShown(at) }.sortedByDescending { it.addedAt }
    }

    /** How far [model] is with [items], from what is saved, and those it can still read. [here]: files already asked for. */
    private fun stateOf(model: SmartModel, items: List<ItemV2>, here: HashMap<ObjectId, Boolean>): Pair<SmartProgress, List<ItemV2>> {
        val read = vault.smartIndexed(model.kind, model.modelId)
        val wanted = items.filter { model.wants(it) }
        val (present, missing) = wanted.filter { it.id !in read }.partition { here.getOrPut(it.id) { vault.hasContainer(it.id) } }
        val (failed, left) = present.partition { tried.isUnreadable(model.kind, it.id) }
        val noModel = tried.isNotLoaded(model.kind)
        val todo = if (noModel) emptyList() else left
        return SmartProgress(
            model.kind, wanted.size - present.size - missing.size, wanted.size, running = todo.isNotEmpty(),
            failed = failed.size, notHere = missing.size, noModel = noModel,
        ) to todo
    }

    /**
     * Of [kinds], the models that are on and have nothing left to read, without waiting for the worker: a feature turned back on
     * during a long run gets its counts from [onProgress] only when the next run is planned. Reads the disk, so not on
     * the main thread; throws when the vault is locked. Changes nothing here.
     */
    fun finished(kinds: Set<Long>): List<SmartProgress> {
        if (kinds.isEmpty() || stopped) return emptyList()
        val items = shownItems()
        val here = HashMap<ObjectId, Boolean>()
        return models.filter { it.kind in kinds && it.isOn(vault) }.map { stateOf(it, items, here).first }.filter { !it.running }
    }

    private fun report(p: SmartProgress) {
        progress[p.kind] = p
        runCatching { onProgress(p) }
    }

    /** Counts without saying so yet: the next [report] does. */
    private fun count(model: SmartModel, change: (SmartProgress) -> SmartProgress) {
        progress[model.kind]?.let { progress[model.kind] = change(it) }
    }

    private fun step(jobs: List<Job>, at: Int) {
        val job = jobs.getOrNull(at) ?: return end()
        worker {
            try {
                read(jobs, at, job)
            } catch (_: Exception) {
                // Nothing here should throw but a lock coming in between: the run ends, and [busy] with it.
                again = false
                end()
            }
        }
    }

    /** One item, on the worker: then the next step, or the end. */
    private fun read(jobs: List<Job>, at: Int, job: Job) {
        val model = job.model
        if (!goes()) {
            // A pause, not a lock: what was read is kept before the run ends.
            if (!stopped && !vault.isLocked && model.switchedOn(vault)) commit(model)
            return end()
        }
        if (!model.isOn(vault)) {
            // Turned off meanwhile: what it found is not kept (§27.1). Only its files gone: that is kept.
            if (model.switchedOn(vault)) {
                if (!commit(model)) return end()
            } else {
                dropWaiting(model)
            }
            return leave(jobs, at)
        }
        val file = runCatching { vault.smartFile(job.item) }.getOrNull()
        var toldToStop = false
        val look = file?.let {
            if (batchSince < 0) batchSince = now()
            runCatching { model.look(it) { goes().also { go -> if (!go) toldToStop = true } } }
                .getOrElse { e -> if (e is ModelNotLoaded) SmartLook.NoModel else SmartLook.Unreadable }
        }
        if (stopped || vault.isLocked) {
            // A lock: nothing is saved, not even a finished result.
            (look as? SmartLook.Found)?.let { VaultCrypto.wipe(it.data) }
            return end()
        }
        val paused = toldToStop || !goes()
        when (look) {
            null -> gone(job)
            is SmartLook.Found -> if (look.data.size > SmartShardCodec.MAX_ENTRY_BYTES) {
                VaultCrypto.wipe(look.data)
                failed(job, file?.size)
            } else {
                hold(SmartEntry(job.item.id, look.data))
                count(model) { it.copy(done = minOf(it.total, it.done + 1)) }
            }
            // Never a failure in a pause: the item is simply read after it.
            SmartLook.Unreadable, SmartLook.Stopped -> if (!paused) failed(job, file?.size)
            SmartLook.NoModel -> {
                tried.notLoaded(model.kind)
                count(model) { it.copy(noModel = true) }
            }
        }
        if (paused) {
            // What waits, and the item just read when it was finished, are kept. A pause already over: plan again.
            if (commit(model) && goes()) again = true
            return end()
        }
        val last = look == SmartLook.NoModel || jobs.getOrNull(at + 1)?.model !== model
        if ((last || full() || now() - batchSince >= BATCH_MS) && !commit(model)) return end()
        if (last) return leave(jobs, at)
        progress[model.kind]?.let(::report)
        step(jobs, at + 1)
    }

    /** [jobs]' model at [at] has nothing left in this run, or cannot go on: it rests, and the next model starts. */
    private fun leave(jobs: List<Job>, at: Int) {
        val model = jobs[at].model
        runCatching { model.rest() }
        progress[model.kind]?.let { report(it.copy(running = false)) }
        var next = at + 1
        while (next < jobs.size && jobs[next].model === model) next++
        step(jobs, next)
    }

    /** [job]'s file went since the run was planned: the item was deleted, or only its file is no longer here. */
    private fun gone(job: Job) {
        val listed = runCatching { vault.manifest.items.any { it.id == job.item.id } }.getOrDefault(false)
        count(job.model) { if (listed) it.copy(notHere = it.notHere + 1) else it.copy(total = maxOf(0, it.total - 1)) }
    }

    /**
     * [job]'s file, of [size] bytes, could not be read. Not held against the item when the file is gone, or is another one
     * by now (a sync brought the original of a smaller copy): that one is read in the next run.
     */
    private fun failed(job: Job, size: Long?) {
        val here = runCatching { vault.smartFile(job.item) }.getOrNull()
        when {
            here == null -> gone(job)
            here.size != size -> again = true
            else -> {
                tried.unreadable(job.model.kind, job.item.id)
                count(job.model) { it.copy(failed = it.failed + 1) }
            }
        }
    }

    private fun end() {
        wipeWaiting()
        guard?.ended()
        active = false
        models.forEach { m -> runCatching { m.rest() } }
        for (p in progress.values.toList()) if (p.running) report(p.copy(running = false))
        // Asked for before this run says it is over, so nothing sees a gap between the two.
        if (again) start()
        busyIs { running = false }
    }

    private fun hold(entry: SmartEntry) = waitingGuard.exclusive {
        if (stopped) VaultCrypto.wipe(entry.data) else waiting += entry
    }

    private fun full() = waitingGuard.exclusive { waiting.size >= BATCH_ITEMS || waiting.sumOf { it.data.size } >= BATCH_BYTES }

    /** Wipes what waits and takes it off [model]'s count: those items have no results. */
    private fun dropWaiting(model: SmartModel) {
        val n = waitingGuard.exclusive { waiting.size }
        wipeWaiting()
        count(model) { it.copy(done = maxOf(0, it.done - n)) }
    }

    private fun wipeWaiting() {
        waitingGuard.exclusive {
            waiting.forEach { VaultCrypto.wipe(it.data) }
            waiting.clear()
        }
        // stop() can set this beside the worker; once stopped nothing is kept, so either value does.
        batchSince = -1L
    }

    /**
     * Puts in what waits, all of it [model]'s. False: it could not be kept (a full phone, or the lock came first). Those
     * items are off the count again, the run ends, and it is not tried again by itself.
     */
    private fun commit(model: SmartModel): Boolean {
        val batch = waitingGuard.exclusive { waiting.toList().also { waiting.clear() } }
        batchSince = -1L
        if (batch.isEmpty()) return true
        return try {
            vault.addSmartEntries(model.kind, model.modelId, batch)
            runCatching(onCommitted)
            true
        } catch (e: Exception) {
            again = false
            // Only a lock coming first is not worth a word: nothing is wrong with the phone then.
            val full = !stopped && !vault.isLocked
            count(model) { it.copy(done = maxOf(0, it.done - batch.size), notSaved = full) }
            false
        } finally {
            batch.forEach { VaultCrypto.wipe(it.data) }
        }
    }

    companion object {
        /** A commit rewrites the open part and the index, so not one for each item. */
        const val BATCH_ITEMS = 20
        const val BATCH_BYTES = 262_144

        /** Reading time after which what waits is kept anyway: a slow item (a recording, a long PDF) goes in at once. */
        const val BATCH_MS = 10_000L
    }
}

/**
 * How far one model is in an open area (§27.3), for Smart features. Of the [total] items it wants:
 *
 * - [done] have results. While it reads, those of the last few seconds are counted before they are saved, and taken off
 *   again when saving fails.
 * - [failed] could not be read in this unlock, and are tried again after the next.
 * - [notHere] have no results, and this phone has neither their file nor a smaller copy of it.
 * - the rest ([left]) are still to be read.
 *
 * [running]: it has items to read in the run going on now; false once it has none left, and when the run ended, whether
 * done, stopped by a lock, paused, or because results could not be saved. [noModel]: the model would not load, so nothing
 * more is read with it until the next unlock. [notSaved]: its last results could not be saved, so the run ended; false
 * again as soon as the next run is planned.
 */
data class SmartProgress(
    val kind: Long,
    val done: Int,
    val total: Int,
    val running: Boolean,
    val failed: Int = 0,
    val notHere: Int = 0,
    val noModel: Boolean = false,
    val notSaved: Boolean = false,
) {
    val left: Int get() = maxOf(0, total - done - failed - notHere)
}
