package com.cairnlabs.core.smart

import com.cairnlabs.core.crypto.VaultCrypto

/*
 * The iPhone's model downloads (CLAUDE.md rule 3, third exception, and iPhone rule 3, decided by Owner 2026-12-25), in
 * plain Kotlin so the PC tests run every rule: as Android's `ModelDownloader`, on three small seams the iPhone fills in
 * (`IosModelFiles.kt`, `IosModelHttp.kt`): the folder ([ModelDisk]), the connection ([IosModelFetch]) and Core ML's
 * compiler ([ModelCompiler]).
 */

/** The model host's answer: its status, the first byte of a 206 (its Content-Range), the body's length or -1. */
class ModelHead(val code: Int, val rangeStart: Long?, val length: Long)

/** What one fetch gives, in order, on the connection's own thread, one call at a time. Never throws. */
interface ModelReceiver {
    /** The answer came; false stops the fetch here (nothing of its body is taken). */
    fun head(head: ModelHead): Boolean

    /** The next [count] bytes of the body, in [bytes]; false stops the fetch. [bytes] is the connection's to reuse. */
    fun bytes(bytes: ByteArray, count: Int): Boolean
}

/** One request to the model host. [run] blocks until it ends; [stop] ends it from any thread. */
interface ModelCall {
    /** True when the whole body came and nothing stopped it; false when it broke, timed out or was stopped. */
    fun run(receiver: ModelReceiver): Boolean

    fun stop()
}

/**
 * Opens a request for one model file (iPhone: `IosModelHttp`, the only file besides the Drive client that may open a
 * connection). It refuses an address that is not one of [ModelList]'s iPhone addresses, sends nothing but the request
 * (no cookies, no identifiers), follows a redirect only to https on the same host, and asks from byte [from] on when it
 * is more than 0.
 */
fun interface IosModelFetch {
    fun open(address: String, from: Long): ModelCall

    /** The same; [mobileData]: the owner said yes to it. Without that the request never goes over mobile data or a hotspot. */
    fun open(address: String, from: Long, mobileData: Boolean): ModelCall = open(address, from)
}

/** An open file that bytes are added to at its end. */
interface ModelSink {
    fun write(bytes: ByteArray, count: Int)

    /** Its bytes are on the drive. */
    fun sync()

    fun close()
}

/**
 * The models' own folder on the phone, by names inside it (`a/b` for a file in a folder; never `..`). iPhone: under
 * Application Support, marked "do not back up" (iPhone rule 7), file protection "until first user authentication" (the
 * files hold nothing of the owner's).
 */
interface ModelDisk {
    /** The folder is there (made if it was not); false when it cannot be. */
    fun ready(): Boolean

    /** A file or folder is at [name]. */
    fun exists(name: String): Boolean

    /** The size of the file [name]; -1 when there is none, or a folder. */
    fun size(name: String): Long

    /** Opens [name] to add bytes at its end, making it when it is not there. */
    fun append(name: String): ModelSink

    /** Cuts the file [name] to its first [length] bytes. */
    fun cut(name: String, length: Long)

    /** The file [name] in order, a piece at a time: [each] is given an array and how much of it is filled. */
    fun read(name: String, each: (ByteArray, Int) -> Unit)

    /** Renames [from] to [to], replacing a file there. False when it could not. */
    fun rename(from: String, to: String): Boolean

    /** Deletes the file or folder [name] with everything in it; nothing happens when it is not there. */
    fun delete(name: String)

    /** Makes the folder [name] and its parents. */
    fun makeFolders(name: String)

    /** [to] becomes the same file as [from] (a hard link, or a copy where a link cannot be made). False when neither worked. */
    fun link(from: String, to: String): Boolean

    /** The names directly in the folder. */
    fun names(): List<String>

    /** Free space on the phone, in bytes; null when it cannot be told. */
    fun freeBytes(): Long? = null
}

/** Core ML's compiler: the `.mlpackage` folder [packageName] compiled into the `.mlmodelc` folder [into]. False when it could not. */
fun interface ModelCompiler {
    fun compile(packageName: String, into: String): Boolean
}

/**
 * Which of iPhone's files make up which Core ML package. A package is hosted as its three files
 * (`<Package>.Manifest.json`, `.model.mlmodel`, `.weight.bin`, from the folder `<Package>.mlpackage`), put back as
 * that folder and compiled on the phone once all three are checked; the compiled model is what is loaded.
 */
object IosModelPackages {
    class Package(val name: String, val manifest: ModelFile, val model: ModelFile, val weights: ModelFile) {
        val files: List<ModelFile> get() = listOf(manifest, model, weights)

        /** The compiled model's folder, named by its model and weights: a new conversion is a new folder. */
        val compiled: String get() = "$name-${model.sha256.take(8)}${weights.sha256.take(8)}.mlmodelc"

        /** The package folder, put together only while it is compiled. */
        val staging: String get() = "$name.mlpackage"
    }

    /** Inside a `.mlpackage` (as its Manifest.json names them). */
    const val MANIFEST = "Manifest.json"
    const val DATA = "Data/com.apple.CoreML"
    const val MODEL = "$DATA/model.mlmodel"
    const val WEIGHTS_DIR = "$DATA/weights"
    const val WEIGHTS = "$WEIGHTS_DIR/weight.bin"

    private const val MANIFEST_END = ".Manifest.json"
    private const val MODEL_END = ".model.mlmodel"
    private const val WEIGHTS_END = ".weight.bin"

    /** The packages among [files]: each name with all three of its files. */
    fun of(files: List<ModelFile>): List<Package> {
        val byName = files.associateBy { it.name }
        return files.filter { it.name.endsWith(MANIFEST_END) }.mapNotNull { m ->
            val pkg = m.name.removeSuffix(MANIFEST_END)
            val model = byName["$pkg$MODEL_END"] ?: return@mapNotNull null
            val weights = byName["$pkg$WEIGHTS_END"] ?: return@mapNotNull null
            Package(pkg, m, model, weights)
        }
    }

    /** The files of [files] that are used as they are (the tokenizer's merges, Whisper's token bytes). */
    fun plain(files: List<ModelFile>): List<ModelFile> {
        val inPackages = of(files).flatMap { it.files }.toSet()
        return files.filter { it !in inPackages }
    }

    /** iPhone's package called [name] ("ClipImage"), or null. */
    fun named(name: String): Package? = of(ModelList.all(ModelPlatform.IOS)).firstOrNull { it.name == name }
}

/**
 * Downloads the Smart features' model files on iPhone, as Android's `ModelDownloader`: one feature at a time on
 * [worker] (one serial queue), only when [start] is called (the owner turned the feature on after its size was shown,
 * or pressed Download or Try Again). Each file goes to `<file>.part` on [disk], resumed from where it stopped (an HTTP
 * Range), is checked against its SHA-256 (libsodium, through [VaultCrypto]) once whole and only then renamed to its own
 * name; a part that does not match is deleted, never opened. A try that fails is repeated at most [RETRIES] times, after
 * 2, 6 and 15 seconds; bytes that are not the listed file fail at once. Once a feature's files are all here, each Core
 * ML package is put together and compiled ([ModelCompiler]); its three downloaded files are then deleted, and the
 * compiled model is what loads. The merges and token bytes are read through [plain], which checks their hash on every
 * read. Nothing of the owner's or the vault's is read or sent: the files are the same for everyone.
 *
 * It holds nothing of the vault and never keeps it open. A download runs while the app does; when iOS suspends the app
 * it stops, the part stays, and the row says how far it got; the next start carries on from there.
 *
 * [start], [cancel], [remove] and [removeAll] are called on the main thread ([main]); [state], [ready] and [plain] from any.
 */
class IosModelDownloader(
    private val disk: ModelDisk,
    private val fetch: IosModelFetch,
    private val compiler: ModelCompiler,
    /** One serial queue: downloads run one after the other. */
    private val worker: (() -> Unit) -> Unit,
    /** The main thread: where jobs are started and stopped. */
    private val main: (() -> Unit) -> Unit,
    /** A feature's state changed (progress too, at most every [STEP_BYTES]). The worker's thread, the connection's or the caller's. */
    private val onChange: (SmartFeature) -> Unit = {},
    private val sleep: (Long) -> Unit,
    /** The files each feature needs: [ModelList]'s iPhone list (tests give their own hashes). */
    private val list: (SmartFeature) -> List<ModelFile> = { ModelList.files(it, ModelPlatform.IOS) },
    /** Asked as a feature is started: whether the owner said yes to mobile data for it ([MobileData.allows]). Main thread. */
    private val mobileData: (SmartFeature) -> Boolean = { false },
) {
    private class Job(@kotlin.concurrent.Volatile var mobileData: Boolean) {
        @kotlin.concurrent.Volatile var cancelled = false
        @kotlin.concurrent.Volatile var call: ModelCall? = null
    }

    private class Slot(first: ModelDownload) {
        @kotlin.concurrent.Volatile var state: ModelDownload = first

        /** Set and cleared on the main thread only; read from any. */
        @kotlin.concurrent.Volatile var job: Job? = null

        /** The last try ended because the phone was full. */
        @kotlin.concurrent.Volatile var noRoom = false

        /** Its files are to go; a new start takes that back. Main thread and worker. */
        @kotlin.concurrent.Volatile var removal: Any? = null
    }

    private val slots: Map<SmartFeature, Slot> = SmartFeature.entries.associateWith { Slot(ModelDownload(ModelDownload.State.MISSING)) }

    /** Downloaded files whose hash was checked in this process (for a compile after a restart). Worker thread. */
    private val checked = HashSet<String>()

    init {
        // Read only from the folder: cheap, no hashing.
        for (f in SmartFeature.entries) slots.getValue(f).state = runCatching { onDisk(f) }.getOrDefault(ModelDownload(ModelDownload.State.MISSING))
    }

    /** Where [feature]'s files are now. Any thread; no reading of files. */
    fun state(feature: SmartFeature): ModelDownload = slots.getValue(feature).state

    /**
     * Every compiled model and plain file of [feature] is here. Looked at on disk each time: one deleted since makes the
     * feature need its download again. Any thread.
     */
    fun ready(feature: SmartFeature): Boolean {
        if (!state(feature).ready) return false
        if (runCatching { usable(feature) }.getOrDefault(false)) return true
        set(feature, runCatching { onDisk(feature) }.getOrDefault(ModelDownload(ModelDownload.State.MISSING)))
        return false
    }

    /** [state] says failed, and why: there was no room for [feature]'s files on this phone. Any thread. */
    fun noRoom(feature: SmartFeature): Boolean = slots.getValue(feature).let { it.noRoom && it.state.state == ModelDownload.State.FAILED }

    /** Older models, stray files and package folders left by a stop go (worker). */
    fun sweep() = worker {
        runCatching { sweepNow() }
        refresh()
    }

    /**
     * Downloads what [feature] is missing. Only on the owner's word: a switch turned on after the size was shown, or
     * Download or Try Again pressed. Nothing happens when it is here or already downloading; false for the second. Main thread.
     */
    fun start(feature: SmartFeature): Boolean {
        val slot = slots.getValue(feature)
        slot.removal = null
        slot.job?.let { going ->
            // Asked for again while it goes: a yes to mobile data counts for what is still to come.
            if (mobileData(feature)) going.mobileData = true
            return false
        }
        slot.noRoom = false
        // The folder, not a remembered state: a file deleted for a bad hash since is fetched again.
        val now = runCatching { onDisk(feature) }.getOrDefault(ModelDownload(ModelDownload.State.MISSING))
        set(feature, now)
        if (now.ready) return true
        val job = Job(mobileData(feature))
        slot.job = job
        set(feature, ModelDownload(ModelDownload.State.QUEUED, now.doneBytes, list(feature).sumOf { it.size }))
        worker {
            try {
                if (!job.cancelled) download(feature, job)
            } catch (_: Throwable) {
                // Nothing escapes the queue: the folder says where it is.
            } finally {
                main {
                    if (slot.job === job) slot.job = null
                    // A new start after a cancel has its own job and state by now; anything that escaped leaves no stuck row.
                    if (slot.job == null && (job.cancelled || state(feature).busy)) refreshOne(feature)
                }
            }
        }
        return true
    }

    /** Stops [feature]'s download (its switch was turned off); what came stays as a part, for next time. Main thread. */
    fun cancel(feature: SmartFeature) {
        val slot = slots.getValue(feature)
        val job = slot.job ?: return
        slot.job = null
        job.cancelled = true
        job.call?.let { c -> runCatching { c.stop() } }
        refreshOne(feature)
    }

    /** Stops every download and deletes every model file. [onDone] on the worker, after. Main thread. */
    fun removeAll(onDone: () -> Unit = {}) {
        SmartFeature.entries.forEach(::cancel)
        worker {
            runCatching {
                for (name in disk.names()) disk.delete(name)
            }
            checked.clear()
            refresh()
            onDone()
        }
    }

    /**
     * As Android's: stops [feature]'s download and deletes its files, parts and compiled models, and only those; a file
     * another feature uses too stays while that one is here or downloading. A [start] before the worker comes to it keeps
     * them. [onDone] on the worker, after. Main thread.
     */
    fun remove(feature: SmartFeature, onDone: () -> Unit = {}) {
        cancel(feature)
        val slot = slots.getValue(feature)
        val asked = Any()
        slot.removal = asked
        worker {
            if (slot.removal === asked) {
                slot.removal = null
                runCatching { removeNow(feature) }
                refresh()
            }
            onDone()
        }
    }

    private fun removeNow(feature: SmartFeature) {
        val used = SmartFeature.entries.filter { it != feature && (slots.getValue(it).job != null || onDisk(it).ready) }.flatMapTo(HashSet()) { list(it) }
        val mine = list(feature)
        for (p in IosModelPackages.of(mine)) if (p.files.none { it in used }) {
            disk.delete(p.staging)
            disk.delete(p.compiled)
        }
        for (f in mine) if (f !in used) {
            disk.delete(nameOf(f))
            disk.delete(nameOf(f) + PART)
            checked -= nameOf(f)
        }
    }

    /** Reads every idle feature's state from the folder again. */
    fun refresh() {
        for (f in SmartFeature.entries) if (slots.getValue(f).job == null) refreshOne(f)
    }

    /**
     * The plain file [file] (the merges, the token bytes), once its SHA-256 matches; null when it is not here or did not
     * match (then it is deleted and its feature needs its download again). Read whole into memory: a few MB at most.
     */
    fun plain(file: ModelFile): ByteArray? {
        val name = nameOf(file)
        val bytes = runCatching {
            if (disk.size(name) != file.size) return null
            val out = ByteArray(file.size.toInt())
            var at = 0
            disk.read(name) { piece, n ->
                if (at + n > out.size) throw IllegalStateException("longer than listed")
                piece.copyInto(out, at, 0, n)
                at += n
            }
            if (at != out.size) throw IllegalStateException("shorter than listed")
            out
        }.getOrNull()
        if (bytes != null && hashOf(bytes) == file.sha256) return bytes
        runCatching { disk.delete(name) }
        for (f in SmartFeature.entries) if (file in list(f) && slots.getValue(f).job == null) refreshOne(f)
        return null
    }

    // ---- The folder ----

    private fun refreshOne(feature: SmartFeature) = set(feature, runCatching { onDisk(feature) }.getOrDefault(ModelDownload(ModelDownload.State.MISSING)))

    private fun present(file: ModelFile): Boolean = disk.size(nameOf(file)) == file.size

    /** The package [file] is in has been compiled: the file is not needed any more. */
    private fun consumed(file: ModelFile, packages: List<IosModelPackages.Package>): Boolean =
        packages.any { p -> file in p.files && disk.exists(p.compiled) }

    private fun bytesHere(file: ModelFile, packages: List<IosModelPackages.Package>): Long {
        if (present(file) || consumed(file, packages)) return file.size
        val part = disk.size(nameOf(file) + PART)
        return if (part > 0) minOf(part, file.size) else 0L
    }

    /** Every compiled model and plain file of [feature] is here (a feature with no files on iPhone needs nothing). */
    private fun usable(feature: SmartFeature): Boolean {
        val files = list(feature)
        return IosModelPackages.of(files).all { disk.exists(it.compiled) } && IosModelPackages.plain(files).all(::present)
    }

    private fun onDisk(feature: SmartFeature): ModelDownload {
        val files = list(feature)
        val total = files.sumOf { it.size }
        if (usable(feature)) return ModelDownload(ModelDownload.State.READY, total, total)
        val packages = IosModelPackages.of(files)
        return ModelDownload(ModelDownload.State.MISSING, files.sumOf { bytesHere(it, packages) }, total)
    }

    private fun set(feature: SmartFeature, state: ModelDownload) {
        val slot = slots.getValue(feature)
        if (slot.state != state) {
            slot.state = state
            runCatching { onChange(feature) }
        }
    }

    /** Keeps only the listed files, their parts and their compiled models; package folders and older models go. Worker. */
    private fun sweepNow() {
        val all = ModelList.all(ModelPlatform.IOS) + SmartFeature.entries.flatMap(list)
        val packages = IosModelPackages.of(all.distinct())
        val keep = HashSet<String>()
        for (f in all) {
            keep += nameOf(f)
            keep += nameOf(f) + PART
        }
        for (p in packages) keep += p.compiled
        for (name in disk.names()) if (name !in keep) disk.delete(name)
        // A package compiled before the app stopped: its three files are not needed.
        for (p in packages) if (disk.exists(p.compiled)) dropFiles(p)
    }

    private fun dropFiles(p: IosModelPackages.Package) {
        for (f in p.files) {
            disk.delete(nameOf(f))
            disk.delete(nameOf(f) + PART)
            checked -= nameOf(f)
        }
    }

    // ---- Downloading (worker) ----

    private class Cancelled : Exception()

    /** A try that may work again: a broken connection, an answer cut short. */
    private class Broken(why: String) : Exception(why)

    /** The disk refused a write: the phone is full, or it can be tried again. */
    private class NotWritten : Exception()

    /** The host sent bytes that are not the listed file: tried no more until the owner presses Try Again. */
    private class NotTheFile(why: String) : Exception(why)

    private fun download(feature: SmartFeature, job: Job) {
        val files = list(feature)
        val total = files.sumOf { it.size }
        val packages = IosModelPackages.of(files)
        // A cancelled job says nothing more: the state is the folder's, or a new job's.
        fun show(state: ModelDownload) {
            if (!job.cancelled) set(feature, state)
        }
        fun done() = files.sumOf { bytesHere(it, packages) }
        if (!disk.ready()) return show(ModelDownload(ModelDownload.State.FAILED, 0L, total))
        var lastShown = -1L
        fun progress(force: Boolean = false) {
            val now = done()
            if (!force && now - lastShown < STEP_BYTES && now < total) return
            lastShown = now
            show(ModelDownload(ModelDownload.State.DOWNLOADING, now, total))
        }
        progress(force = true)
        // Asked before anything is fetched, so a full phone says so at once and not as a broken connection.
        fun full(): Boolean {
            val free = runCatching { disk.freeBytes() }.getOrNull() ?: return false
            return free < roomFor(files, packages)
        }
        fun noRoom() {
            if (job.cancelled) return
            slots.getValue(feature).noRoom = true
            show(ModelDownload(ModelDownload.State.FAILED, done(), total))
        }
        if (full()) return noRoom()
        var attempt = 0
        while (true) {
            if (job.cancelled) return
            try {
                for (file in files) {
                    if (job.cancelled) throw Cancelled()
                    if (!present(file) && !consumed(file, packages)) fetchOne(file, job) { progress() }
                }
                break
            } catch (_: Cancelled) {
                return
            } catch (_: NotTheFile) {
                return show(ModelDownload(ModelDownload.State.FAILED, done(), total))
            } catch (e: Exception) {
                if (job.cancelled) return
                // A write that failed on a phone that filled up meanwhile: the next try would fail the same way.
                if (e is NotWritten && full()) return noRoom()
                if (attempt >= RETRIES) return show(ModelDownload(ModelDownload.State.FAILED, done(), total))
                val wait = BACKOFF_MS[attempt]
                attempt++
                var slept = 0L
                while (slept < wait) {
                    if (job.cancelled) return
                    sleep(SLEEP_SLICE_MS)
                    slept += SLEEP_SLICE_MS
                }
            }
        }
        if (job.cancelled) return
        if (!compile(packages, job)) return if (full()) noRoom() else show(ModelDownload(ModelDownload.State.FAILED, done(), total))
        if (job.cancelled) return
        show(if (usable(feature)) ModelDownload(ModelDownload.State.READY, total, total) else ModelDownload(ModelDownload.State.FAILED, done(), total))
    }

    /**
     * What is still to be fetched, and the largest package once more: Core ML writes the compiled model beside the
     * package's files, which go only after.
     */
    private fun roomFor(files: List<ModelFile>, packages: List<IosModelPackages.Package>): Long =
        files.sumOf { it.size - bytesHere(it, packages) } +
            (packages.filter { !disk.exists(it.compiled) }.maxOfOrNull { p -> p.files.sumOf { it.size } } ?: 0L)

    /**
     * Puts each package together from its three checked files (hard links, no second copy) and compiles it. A file
     * left from an earlier run is hashed again first; one that does not match is deleted, never compiled. False when a
     * package could not be made (the files stay for Try Again, unless one did not match).
     */
    private fun compile(packages: List<IosModelPackages.Package>, job: Job): Boolean {
        for (p in packages) {
            if (job.cancelled) return false
            if (disk.exists(p.compiled)) {
                dropFiles(p)
                continue
            }
            for (f in p.files) {
                val name = nameOf(f)
                if (name in checked) continue
                if (!present(f) || hashOfFile(name) != f.sha256) {
                    disk.delete(name)
                    return false
                }
                checked += name
            }
            disk.delete(p.staging)
            val ok = try {
                disk.makeFolders("${p.staging}/${IosModelPackages.WEIGHTS_DIR}")
                disk.link(nameOf(p.manifest), "${p.staging}/${IosModelPackages.MANIFEST}") &&
                    disk.link(nameOf(p.model), "${p.staging}/${IosModelPackages.MODEL}") &&
                    disk.link(nameOf(p.weights), "${p.staging}/${IosModelPackages.WEIGHTS}") &&
                    compiler.compile(p.staging, p.compiled)
            } catch (_: Exception) {
                false
            } finally {
                runCatching { disk.delete(p.staging) }
            }
            if (!ok || !disk.exists(p.compiled)) {
                runCatching { disk.delete(p.compiled) }
                return false
            }
            // The compiled model holds them now.
            dropFiles(p)
        }
        return true
    }

    /** One file, from where its part stopped; checked, then renamed. Throws to try again. Worker thread. */
    private fun fetchOne(file: ModelFile, job: Job, onBytes: () -> Unit) {
        val part = nameOf(file) + PART
        var have = disk.size(part).coerceAtLeast(0L)
        if (have > file.size) {
            disk.delete(part)
            have = 0L
        }
        // Each host piece in turn, from where the part stopped (a file in one piece is one piece).
        for ((index, pieceSize) in file.pieces.withIndex()) {
            val start = file.pieceStarts[index]
            val end = start + pieceSize
            if (have >= end) continue
            val call = fetch.open(ModelList.addressOf(file, index, ModelPlatform.IOS), have - start, job.mobileData)
            job.call = call
            if (job.cancelled) {
                runCatching { call.stop() }
                job.call = null
                throw Cancelled()
            }
            val piece = Piece(part, start, end, have, job, onBytes)
            val whole = try {
                call.run(piece)
            } finally {
                job.call = null
                piece.closeSink()
            }
            if (job.cancelled) throw Cancelled()
            piece.problem?.let { throw it }
            have = piece.at
            onBytes()
            if (!whole || have != end) throw Broken("cut short")
        }
        if (disk.size(part) != file.size) throw Broken("cut short")
        if (hashOfFile(part) != file.sha256) {
            // Never opened: deleted, and fetched again from the first byte only when the owner tries again.
            disk.delete(part)
            throw NotTheFile("hash")
        }
        if (!disk.rename(part, nameOf(file))) throw Broken("rename")
        checked += nameOf(file)
    }

    /** One piece's answer, taken on the connection's thread. Never throws: a problem is kept for the worker. */
    private inner class Piece(
        private val part: String,
        private val start: Long,
        private val end: Long,
        have: Long,
        private val job: Job,
        private val onBytes: () -> Unit,
    ) : ModelReceiver {
        /** The part's length so far. */
        var at: Long = have
            private set
        var problem: Exception? = null
            private set
        private var sink: ModelSink? = null
        private var sinceShown = 0L

        override fun head(head: ModelHead): Boolean = guard {
            when (head.code) {
                206 -> if (head.rangeStart != at - start) {
                    // Not the bytes asked for: start again from the first byte.
                    disk.delete(part)
                    at = 0L
                    throw Broken("range")
                }
                200 -> if (at != start) {
                    // The whole piece came back: keep only what came before it, and take the piece from its start.
                    disk.cut(part, start)
                    at = start
                }
                416 -> {
                    disk.delete(part)
                    at = 0L
                    throw Broken("range not satisfiable")
                }
                // Not there, or refused: asking again by itself would only fetch the same answer.
                in 400..499 -> if (head.code == 408 || head.code == 429) throw Broken("answer ${head.code}") else throw NotTheFile("answer ${head.code}")
                else -> throw Broken("answer ${head.code}")
            }
            if (head.length >= 0 && at + head.length != end) {
                keepBefore()
                throw NotTheFile("size")
            }
            sink = disk.append(part)
        }

        override fun bytes(bytes: ByteArray, count: Int): Boolean = guard {
            if (job.cancelled) throw Cancelled()
            val out = sink ?: throw Broken("no answer")
            if (at + count > end) {
                closeSink()
                keepBefore()
                throw NotTheFile("longer than listed")
            }
            out.write(bytes, count)
            at += count
            sinceShown += count
            if (sinceShown >= STEP_BYTES) {
                sinceShown = 0L
                onBytes()
            }
        }

        private inline fun guard(block: () -> Unit): Boolean = try {
            if (problem != null) {
                false
            } else {
                block()
                true
            }
        } catch (e: Exception) {
            problem = if (e is Cancelled || e is NotTheFile || e is Broken) e else NotWritten()
            false
        }

        /** Keeps the pieces before [start] (already whole), drops the bad one. */
        private fun keepBefore() {
            if (start == 0L) disk.delete(part) else disk.cut(part, start)
            at = start
        }

        fun closeSink() {
            val s = sink ?: return
            sink = null
            runCatching { s.sync() }
            runCatching { s.close() }
        }
    }

    private fun hashOfFile(name: String): String {
        val h = VaultCrypto.streamingSha256()
        disk.read(name) { piece, n -> h.update(piece, 0, n) }
        return hex(h.finish())
    }

    private fun hashOf(bytes: ByteArray): String {
        val h = VaultCrypto.streamingSha256()
        h.update(bytes)
        return hex(h.finish())
    }

    companion object {
        /** Tries after the first, at most. */
        const val RETRIES = 3
        val BACKOFF_MS = longArrayOf(2_000L, 6_000L, 15_000L)
        private const val SLEEP_SLICE_MS = 250L

        /** Progress is said at most once for each of these. */
        const val STEP_BYTES = 512L * 1024L

        const val PART = ".part"

        /** The downloaded file's name for [file]: `<name>-<first 16 hex of its SHA-256>.<extension>`, as Android's. */
        fun nameOf(file: ModelFile): String {
            val dot = file.name.lastIndexOf('.')
            val base = if (dot > 0) file.name.substring(0, dot) else file.name
            val ext = if (dot > 0) file.name.substring(dot) else ""
            return "$base-${file.sha256.take(16)}$ext"
        }

        /** The first byte of a Content-Range like "bytes 100-199/200"; null when it is not one. */
        fun rangeStart(header: String?): Long? {
            val h = header?.trim() ?: return null
            if (!h.startsWith("bytes ")) return null
            return h.removePrefix("bytes ").substringBefore('-').trim().toLongOrNull()
        }

        private const val HEX = "0123456789abcdef"

        fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                append(HEX[v shr 4])
                append(HEX[v and 0xF])
            }
        }
    }
}
