package com.cairnlabs.core.io

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * fsync of a directory, which `java.io` has no call for. [JavaVaultFileSystem]
 * takes one so each platform supplies the call that works there: Android uses
 * `android.system.Os` (`OsDirectorySync`), and a desktop JVM on Linux or
 * macOS uses [NioDirectorySync]. Spec §9, finding N-1.
 *
 * It must throw if the directory could not be synced. Doing nothing instead
 * would make a rename look durable when it is not.
 */
fun interface DirectorySync {
    fun sync(directory: File)
}

/**
 * Opens the directory read-only through NIO and forces it, which is fsync(2)
 * on the directory's descriptor. Works on Linux and macOS JDKs. Windows
 * refuses to open a directory this way, so it throws there.
 */
object NioDirectorySync : DirectorySync {
    override fun sync(directory: File) {
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }
}
