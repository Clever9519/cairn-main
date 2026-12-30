package com.cairnlabs.core.engine.v2

import com.cairnlabs.core.io.FileSink
import com.cairnlabs.core.io.FileSource
import com.cairnlabs.core.io.VaultFileSystem

/**
 * The locked side's guard (Phase 17 plan, Global Constraints; P17.2, shared with P17.3): a file system that throws on
 * any touch of what only an unlock may read (`index`, `vault.state`, `files/`, `thumbs/`) and lists what was touched.
 */
internal class NoVaultReads(private val inner: VaultFileSystem) : VaultFileSystem by inner {
    val touched = mutableListOf<String>()

    private fun guard(path: String) {
        val forbidden = listOf("vault/index", "vault/vault.state", "vault/files", "vault/thumbs")
        if (forbidden.any { path == it || path.startsWith("$it/") }) {
            touched += path
            throw AssertionError("the locked side touched $path")
        }
    }

    override fun exists(path: String): Boolean = guard(path).let { inner.exists(path) }
    override fun isDirectory(path: String): Boolean = guard(path).let { inner.isDirectory(path) }
    override fun size(path: String): Long = guard(path).let { inner.size(path) }
    override fun readBytes(path: String): ByteArray = guard(path).let { inner.readBytes(path) }
    override fun openRead(path: String): FileSource = guard(path).let { inner.openRead(path) }
    override fun openWrite(path: String): FileSink = guard(path).let { inner.openWrite(path) }
    override fun openAppend(path: String): FileSink = guard(path).let { inner.openAppend(path) }
    override fun writeDurably(path: String, bytes: ByteArray) = guard(path).let { inner.writeDurably(path, bytes) }
    override fun overwriteDurably(path: String, position: Long, bytes: ByteArray) = guard(path).let { inner.overwriteDurably(path, position, bytes) }
    override fun rename(from: String, to: String) = guard(from).also { guard(to) }.let { inner.rename(from, to) }
    override fun syncDirectory(path: String) = guard(path).let { inner.syncDirectory(path) }
    override fun list(path: String): List<String> = guard(path).let { inner.list(path) }
    override fun delete(path: String) = guard(path).let { inner.delete(path) }
    override fun deleteRecursively(path: String) = guard(path).let { inner.deleteRecursively(path) }
    override fun createDirectories(path: String) = guard(path).let { inner.createDirectories(path) }
    override fun setModifiedTime(path: String, millis: Long): Boolean = guard(path).let { inner.setModifiedTime(path, millis) }
}
