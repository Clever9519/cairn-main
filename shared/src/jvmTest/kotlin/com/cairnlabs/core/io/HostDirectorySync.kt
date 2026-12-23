package com.cairnlabs.core.io

/**
 * The directory fsync for desktop tests. Linux (CI) and macOS run the real
 * [NioDirectorySync]. Windows cannot open a directory from Java at all, so
 * there it only checks the directory exists: Windows is a test host, never a
 * target, and the phones run the real `OsDirectorySync` in the device suite.
 */
internal val hostDirectorySync: DirectorySync =
    if (System.getProperty("os.name").startsWith("Windows")) {
        DirectorySync { require(it.isDirectory) { "not a directory" } }
    } else {
        NioDirectorySync
    }
