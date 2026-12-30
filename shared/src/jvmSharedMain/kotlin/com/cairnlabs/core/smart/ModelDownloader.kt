package com.cairnlabs.core.smart

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * One answer from the model host. [rangeStart] is the first byte of a 206 answer (from its Content-Range), [length] the
 * body's length or -1. [close] ends the connection, also from another thread, to stop a read in the middle.
 */
class ModelResponse(
    val code: Int,
    val rangeStart: Long?,
    val length: Long,
    val body: InputStream,
    private val onClose: () -> Unit,
) : Closeable {
    override fun close() {
        runCatching { body.close() }
        runCatching(onClose)
    }
}

/**
 * Fetches one model file from [ModelList] (the transport: Android's `ModelHttp`, the only other file than the Drive
 * client allowed to open a connection). It refuses an address that is not one of [ModelList]'s, sends nothing but the
 * request itself (no cookies, no identifiers), follows a redirect only to another https address, and asks from byte
 * [from] on when it is more than 0.
 */
fun interface ModelFetch {
    fun get(address: String, from: Long): ModelResponse
}

/**
 * Downloads the Smart features' model files (CLAUDE.md rule 3, third exception, decided by Owner 2026-12-25), one
 * feature at a time, on [run]'s thread, only when [start] is called: the owner turned the feature on after the size was
 * shown, or pressed Retry or Download. Each file goes to `<file>.part` in [dir], is resumed from where it stopped (an
 * HTTP Range), is checked against its SHA-256 once whole and only then renamed to its own name ([ModelCopies]); a part
 * that does not match is deleted, never opened. A try that fails is repeated at most [RETRIES] times, after 2, 6 and 15
 * seconds. Nothing of the owner's or the vault's is read or sent: the files are the same for everyone.
 *
 * It runs while the process does, also behind the lock (it holds nothing of the vault). A download cut short by the
 * app closing stays as a part, and goes on from there when the owner starts it again ([ModelDownload.State.MISSING]
 * with bytes done).
 */
class ModelDownloader(
    private val dir: File,
    private val fetch: ModelFetch,
    /** One worker thread: downloads run one after the other. */
    private val worker: (() -> Unit) -> Unit,
    /** A feature's state changed (progress too, at most every [STEP_BYTES]). The worker's thread or the caller's. */
    private val onChange: (SmartFeature) -> Unit = {},
    private val platform: ModelPlatform = ModelPlatform.ANDROID,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    /** The files each feature needs: [ModelList]'s (tests give their own hashes). */
    private val list: (SmartFeature) -> List<ModelFile> = { ModelList.files(it, platform) },
) {
    private class Job {
        @Volatile var cancelled = false
        @Volatile var response: ModelResponse? = null
    }

    private val jobs = ConcurrentHashMap<SmartFeature, Job>()
    private val states = ConcurrentHashMap<SmartFeature, ModelDownload>()

    /** The last [remove] of a feature that the worker has not come to. */
    private val removals = ConcurrentHashMap<SmartFeature, Any>()

    init {
        SmartFeature.entries.forEach { states[it] = onDisk(it) }
    }

    /** Where [feature]'s files are now. Any thread; no reading of files. */
    fun state(feature: SmartFeature): ModelDownload = states[feature] ?: onDisk(feature)

    /**
     * Every file of [feature] is here (each is hashed before its first use). Looked at on disk each time: a file deleted
     * since (one whose hash did not match, or removed) makes the feature need its download again.
     */
    fun ready(feature: SmartFeature): Boolean {
        if (!state(feature).ready) return false
        if (list(feature).all { ModelCopies.present(dir, it) }) return true
        if (jobs[feature] == null) set(feature, onDisk(feature))
        return false
    }

    /** Bytes of model files on this phone, parts included. */
    fun bytesHere(): Long = ModelCopies.bytesIn(dir)

    /** Older models and stray files go (worker thread). */
    fun sweep() = worker {
        ModelCopies.sweep(dir, SmartFeature.entries.flatMap(list))
        refresh()
    }

    /**
     * Downloads what [feature] is missing. Only on the owner's word: a switch turned on after the size was shown, or
     * Download or Retry pressed. Nothing happens when it is here or already downloading.
     */
    fun start(feature: SmartFeature) {
        // Wanted again before its files went: they stay.
        removals.remove(feature)
        // The folder, not a remembered state: a file deleted for a bad hash since is fetched again.
        val now = if (jobs[feature] == null) onDisk(feature).also { set(feature, it) } else state(feature)
        if (now.ready || now.busy) return
        val job = Job()
        if (jobs.putIfAbsent(feature, job) != null) return
        set(feature, ModelDownload(ModelDownload.State.QUEUED, now.doneBytes, list(feature).sumOf { it.size }))
        worker {
            try {
                if (!job.cancelled) download(feature, job)
            } finally {
                jobs.remove(feature, job)
                // A new start after a cancel has its own job and state by now; anything that escaped leaves no stuck row.
                if (jobs[feature] == null && (job.cancelled || state(feature).busy)) set(feature, onDisk(feature))
            }
        }
    }

    /** Stops [feature]'s download (its switch was turned off); what came stays as a part, for next time. Any thread. */
    fun cancel(feature: SmartFeature) {
        val job = jobs.remove(feature) ?: return
        job.cancelled = true
        // Closed off the caller's (main) thread: a close can touch the network on Android.
        job.response?.let { r -> Thread({ r.close() }, "model-download-stop").apply { isDaemon = true }.start() }
        set(feature, onDisk(feature))
    }

    /** Stops every download and deletes every model file. [onDone] on the worker, after. */
    fun removeAll(onDone: () -> Unit = {}) {
        SmartFeature.entries.forEach(::cancel)
        worker {
            ModelCopies.removeAll(dir)
            refresh()
            onDone()
        }
    }

    /**
     * Stops [feature]'s download and deletes its files and parts, and only those: one that another feature lists too stays
     * while that one is here or downloading. A [start] before the worker comes to it keeps them. [onDone] on the worker, after.
     */
    fun remove(feature: SmartFeature, onDone: () -> Unit = {}) {
        cancel(feature)
        val asked = Any()
        removals[feature] = asked
        worker {
            if (removals.remove(feature, asked)) {
                val used = SmartFeature.entries.filter { it != feature && (jobs[it] != null || onDisk(it).ready) }
                    .flatMapTo(HashSet()) { list(it).map(ModelCopies::nameOf) }
                list(feature).filter { ModelCopies.nameOf(it) !in used }.forEach { ModelCopies.discard(dir, it) }
                refresh()
            }
            onDone()
        }
    }

    /** Reads every idle feature's state from the folder again. */
    fun refresh() {
        for (f in SmartFeature.entries) if (jobs[f] == null) set(f, onDisk(f))
    }

    private fun onDisk(feature: SmartFeature): ModelDownload {
        val files = list(feature)
        val total = files.sumOf { it.size }
        if (files.all { ModelCopies.present(dir, it) }) return ModelDownload(ModelDownload.State.READY, total, total)
        return ModelDownload(ModelDownload.State.MISSING, files.sumOf { ModelCopies.bytesHere(dir, it) }, total)
    }

    private fun set(feature: SmartFeature, state: ModelDownload) {
        if (states.put(feature, state) != state) runCatching { onChange(feature) }
    }

    private class Cancelled : Exception()

    /** The host sent bytes that are not the listed file: tried no more until the owner presses Try again. */
    private class NotTheFile(why: String) : IOException(why)

    /** Worker thread. */
    private fun download(feature: SmartFeature, job: Job) {
        val files = list(feature)
        val total = files.sumOf { it.size }
        // A cancelled job says nothing more: the state is the folder's, or a new job's.
        fun show(state: ModelDownload) {
            if (!job.cancelled) set(feature, state)
        }
        if (!dir.isDirectory && !dir.mkdirs()) return show(ModelDownload(ModelDownload.State.FAILED, 0L, total))
        var lastShown = -1L
        fun progress(force: Boolean = false) {
            val done = files.sumOf { ModelCopies.bytesHere(dir, it) }
            if (!force && done - lastShown < STEP_BYTES && done < total) return
            lastShown = done
            show(ModelDownload(ModelDownload.State.DOWNLOADING, done, total))
        }
        progress(force = true)
        var attempt = 0
        while (true) {
            if (job.cancelled) return
            try {
                for (file in files) {
                    if (job.cancelled) throw Cancelled()
                    if (!ModelCopies.present(dir, file)) fetchOne(file, job) { progress() }
                }
                show(ModelDownload(ModelDownload.State.READY, total, total))
                return
            } catch (_: Cancelled) {
                return
            } catch (_: NotTheFile) {
                return show(ModelDownload(ModelDownload.State.FAILED, files.sumOf { ModelCopies.bytesHere(dir, it) }, total))
            } catch (_: Exception) {
                if (job.cancelled) return
                if (attempt >= RETRIES) return show(ModelDownload(ModelDownload.State.FAILED, files.sumOf { ModelCopies.bytesHere(dir, it) }, total))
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
    }

    /** One file, from where its part stopped; checked, then renamed. Throws to try again. Worker thread. */
    private fun fetchOne(file: ModelFile, job: Job, onBytes: () -> Unit) {
        val part = ModelCopies.partOf(dir, file)
        var have = if (part.isFile) part.length() else 0L
        if (have > file.size) {
            part.delete()
            have = 0L
        }
        // Each host piece in turn, from where the part stopped (a file in one piece is one piece).
        for ((index, pieceSize) in file.pieces.withIndex()) {
            val start = file.pieceStarts[index]
            val end = start + pieceSize
            if (have >= end) continue
            val response = fetch.get(ModelList.addressOf(file, index), have - start)
            job.response = response
            try {
                if (job.cancelled) throw Cancelled()
                when (response.code) {
                    206 -> if (response.rangeStart != have - start) {
                        // Not the bytes asked for: start again from the first byte.
                        part.delete()
                        throw IOException("range")
                    }
                    200 -> if (have != start) {
                        // The whole piece came back: keep only what came before it, and take the piece from its start.
                        java.io.RandomAccessFile(part, "rw").use { it.setLength(start) }
                        have = start
                    }
                    416 -> {
                        part.delete()
                        throw IOException("range not satisfiable")
                    }
                    // Not there, or refused: asking again by itself would only fetch the same answer.
                    in 400..499 -> if (response.code == 408 || response.code == 429) throw IOException("answer ${response.code}") else throw NotTheFile("answer ${response.code}")
                    else -> throw IOException("answer ${response.code}")
                }
                if (response.length >= 0 && have + response.length != end) {
                    keepBefore(part, start)
                    throw NotTheFile("size")
                }
                FileOutputStream(part, have > 0).use { out ->
                    val buf = ByteArray(1 shl 16)
                    var at = have
                    var sinceShown = 0L
                    while (true) {
                        if (job.cancelled) throw Cancelled()
                        val n = response.body.read(buf)
                        if (n < 0) break
                        if (at + n > end) {
                            out.close()
                            keepBefore(part, start)
                            throw NotTheFile("longer than listed")
                        }
                        out.write(buf, 0, n)
                        at += n
                        sinceShown += n
                        if (sinceShown >= STEP_BYTES) {
                            out.flush()
                            sinceShown = 0L
                            onBytes()
                        }
                    }
                    out.flush()
                    out.fd.sync()
                    have = at
                }
            } catch (e: IOException) {
                if (job.cancelled) throw Cancelled()
                throw e
            } finally {
                job.response = null
                response.close()
            }
            onBytes()
            if (have != end) throw IOException("cut short")
        }
        if (part.length() != file.size) throw IOException("cut short")
        if (sha256(part) != file.sha256) {
            // Never opened: deleted, and fetched again from the first byte only when the owner tries again.
            part.delete()
            throw NotTheFile("hash")
        }
        if (!ModelCopies.finish(dir, file, part)) throw IOException("rename")
    }

    /** Keeps the pieces before [start] (already whole), drops the bad one. */
    private fun keepBefore(part: File, start: Long) {
        if (start == 0L) part.delete() else java.io.RandomAccessFile(part, "rw").use { it.setLength(start) }
    }

    private fun sha256(f: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return ModelCopies.hex(digest.digest())
    }

    companion object {
        /** Tries after the first, at most. */
        const val RETRIES = 3
        val BACKOFF_MS = longArrayOf(2_000L, 6_000L, 15_000L)
        private const val SLEEP_SLICE_MS = 250L

        /** Progress is said at most once for each of these. */
        const val STEP_BYTES = 512L * 1024L

        /** The first byte of a Content-Range like "bytes 100-199/200"; null when it is not one. */
        fun rangeStart(header: String?): Long? {
            val h = header?.trim() ?: return null
            if (!h.startsWith("bytes ")) return null
            return h.removePrefix("bytes ").substringBefore('-').trim().toLongOrNull()
        }
    }
}
