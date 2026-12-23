package com.cairnlabs.core.imports

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.ByteSource
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.IosVaultFileSystem
import com.cairnlabs.core.media.IosVideoFacts
import com.cairnlabs.core.media.LocationPlan
import com.cairnlabs.core.media.MadeThumbnail
import com.cairnlabs.core.engine.VaultPaths
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileProtectionComplete
import platform.Foundation.NSFileProtectionKey
import platform.Foundation.NSItemProvider
import platform.Foundation.NSURL
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.UniformTypeIdentifiers.UTTypeMovie
import platform.UniformTypeIdentifiers.conformsToType
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.AtomicReference

/**
 * One video from Apple's picker (P33.10b), read for [ItemPipeline]. A video is too large to hold in memory, so Apple's
 * picker hands it over as a file (`loadFileRepresentation`), which is **moved at once into the private capture folder**
 * (`capture/`, Apple's "complete" protection), read from there while it is sealed, and **deleted** ([wipe]) as soon as
 * it is in the vault, or not. A lock or a launch sweeps the folder too (rule 6 on iPhone, approved by Owner
 * 2026-12-22). The original in Photos is never touched (Owner: "original copy should not be deleted without user
 * consent"). Worker thread.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosPickedVideo(private val provider: NSItemProvider, private val files: IosVaultFileSystem) : ImportSource {

    private var path: String? = null
    private var typeId: String? = null
    private var reader: FileSource? = null

    /** Why [load] returned false, in a few words, for the test build's note. Never holds the video's bytes. */
    var trouble: String? = null
        private set

    /** Asks the provider for the video's file and moves it into `capture/`; false when it did not come. */
    fun load(stop: () -> Boolean = { false }): Boolean {
        val types = provider.registeredTypeIdentifiers.filterIsInstance<String>()
        val type = types.firstOrNull { id -> UTType.typeWithIdentifier(id)?.conformsToType(UTTypeMovie) == true }
            ?: return fail("no video type among ${types.joinToString()}")
        val ext = UTType.typeWithIdentifier(type)?.preferredFilenameExtension ?: "mov"
        val target = "${VaultPaths.CAPTURE}/${ObjectId.random().toHex()}.$ext"
        try {
            files.createDirectories(VaultPaths.CAPTURE)
        } catch (e: Exception) {
            return fail("the capture folder could not be made")
        }
        val moved = AtomicReference<String?>(null)
        val problem = AtomicReference<String?>(null)
        // Who owns a file that arrives: 0 waiting, 1 this import (it arrived in time), 2 nobody (given up: the block
        // deletes it at once). One compare-and-set on each side, so exactly one of them deletes it.
        val owner = AtomicInt(0)
        val arrived = dispatch_semaphore_create(0)
        val progress = provider.loadFileRepresentationForTypeIdentifier(type) { url, error ->
            // Apple deletes its file when this block returns, so it is moved now (a rename: no second copy is made).
            if (url != null) {
                val full = files.absolutePath(target)
                val manager = NSFileManager.defaultManager
                val ok = manager.moveItemAtURL(url, toURL = NSURL.fileURLWithPath(full), error = null) ||
                    manager.copyItemAtURL(url, toURL = NSURL.fileURLWithPath(full), error = null)
                val protectedNow = ok &&
                    manager.setAttributes(mapOf<Any?, Any?>(NSFileProtectionKey to NSFileProtectionComplete), ofItemAtPath = full, error = null)
                when {
                    !ok -> problem.value = "the file could not be moved"
                    !protectedNow -> {
                        manager.removeItemAtPath(full, error = null)
                        problem.value = "its protection could not be set"
                    }
                    else -> {
                        moved.value = target
                        // Given up on already (a lock or the time limit): nobody will read it, so it goes now.
                        if (!owner.compareAndSet(0, 1)) manager.removeItemAtPath(full, error = null)
                    }
                }
            } else if (error != null) {
                problem.value = "${error.domain} ${error.code}: ${error.localizedDescription}"
            }
            dispatch_semaphore_signal(arrived)
        }
        var waited = 0L
        while (dispatch_semaphore_wait(arrived, dispatch_time(DISPATCH_TIME_NOW, SLICE_MS * NSEC_PER_MSEC.toLong())) != 0L) {
            waited += SLICE_MS
            if (stop() || waited >= LOAD_TIMEOUT_S * 1000) {
                if (owner.compareAndSet(0, 2)) {
                    progress.cancel()
                    // If the block still runs, it deletes what it moved (owner 2).
                    return fail(if (stop()) "the vault locked" else "$type did not arrive in $LOAD_TIMEOUT_S s")
                }
                // It arrived just now: this import owns it.
                break
            }
        }
        val got = moved.value ?: return fail("$type: no file (${problem.value ?: "no error given"})")
        if (stop()) {
            runCatching { files.delete(got) }
            return fail("the vault locked")
        }
        path = got
        typeId = type
        return true
    }

    private fun fail(why: String): Boolean {
        trouble = why
        return false
    }

    private fun open(): FileSource? {
        reader?.let { return it }
        val p = path ?: return null
        return files.openRead(p).also { reader = it }
    }

    /** Closes and deletes the copy in `capture/`. Idempotent. */
    fun wipe() {
        runCatching { reader?.close() }
        reader = null
        path?.let { p -> runCatching { files.delete(p) } }
        path = null
    }

    override fun displayName(): String? {
        val name = provider.suggestedName?.takeIf { it.isNotBlank() } ?: return null
        val ext = typeId?.let { UTType.typeWithIdentifier(it)?.preferredFilenameExtension }
        return if (ext.isNullOrEmpty() || name.endsWith(".$ext", ignoreCase = true)) name else "$name.$ext"
    }

    override fun declaredType(): String? = typeId?.let { UTType.typeWithIdentifier(it)?.preferredMIMEType }

    override fun lastModified(): Long? = null

    override fun head(count: Int): ByteArray? {
        val source = open() ?: return null
        val n = minOf(count.toLong(), source.size).toInt()
        val out = ByteArray(n)
        if (n > 0) source.readFully(0, out, 0, n)
        return out
    }

    override fun thumbnail(video: Boolean): MadeThumbnail? =
        if (video) path?.let { IosVideoFacts.thumbnail(files.absolutePath(it)) } else null

    override fun planLocation(mimeType: String): LocationPlan? = null

    override fun pdfPages(): Int = 0

    override fun stream(use: (ByteSource) -> Unit): Boolean {
        val source = open() ?: return false
        var at = 0L
        use(
            ByteSource { into ->
                val left = source.size - at
                if (left <= 0) {
                    -1
                } else {
                    val n = minOf(into.size.toLong(), left).toInt()
                    source.readFully(at, into, 0, n)
                    at += n
                    n
                }
            },
        )
        return true
    }

    override fun size(): Long? = open()?.size

    companion object {
        /** A video that takes longer than this to arrive (a long one from iCloud) fails, and can be picked again. */
        const val LOAD_TIMEOUT_S = 600L

        const val SLICE_MS = 250L

        /** Whether [provider] holds a video and no picture (a Live Photo offers both, and is added as its photo). */
        fun isVideo(provider: NSItemProvider): Boolean {
            val types = provider.registeredTypeIdentifiers.filterIsInstance<String>().mapNotNull { UTType.typeWithIdentifier(it) }
            return types.any { it.conformsToType(UTTypeMovie) } && types.none { it.conformsToType(UTTypeImage) }
        }
    }
}
