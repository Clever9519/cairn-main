package com.cairnlabs.core.io

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException

/**
 * fsync(2) on a directory through `android.system.Os`, public since API 21.
 * This is what makes a rename durable on f2fs and ext4 (spec §9, N-1). On
 * f2fs a directory fsync runs a checkpoint, so it costs more than a file
 * fsync; the engine calls it only at commit points.
 */
object OsDirectorySync : DirectorySync {
    override fun sync(directory: File) {
        val fd = try {
            Os.open(directory.path, OsConstants.O_RDONLY, 0)
        } catch (e: ErrnoException) {
            throw IOException("could not open a directory to sync it", e)
        }
        try {
            Os.fsync(fd)
        } catch (e: ErrnoException) {
            throw IOException("could not sync a directory", e)
        } finally {
            try {
                Os.close(fd)
            } catch (_: ErrnoException) {
                // The sync already succeeded or already failed; closing changes neither.
            }
        }
    }
}
