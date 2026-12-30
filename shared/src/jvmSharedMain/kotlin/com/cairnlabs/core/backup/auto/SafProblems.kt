package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.Problem
import java.io.FileNotFoundException
import java.io.IOException

/**
 * What a failure from the storage access framework means for the user (P10.7e):
 * a revoked grant or a folder that is gone is [Problem.UNREACHABLE]; a full
 * disk (`ENOSPC` in the message or a cause) is [Problem.FULL]; anything else is
 * [Problem.FAILED]. Reads only the exception's type and message, never puts
 * them anywhere.
 */
internal fun problemOf(e: Throwable): Problem {
    if (e is IOException && saysNoSpace(e)) return Problem.FULL
    return when (e) {
        is SecurityException, is FileNotFoundException, is IllegalArgumentException -> Problem.UNREACHABLE
        else -> Problem.FAILED
    }
}

private fun saysNoSpace(e: Throwable): Boolean {
    var t: Throwable? = e
    var depth = 0
    while (t != null && depth < 8) {
        val m = t.message
        if (m != null && (m.contains("ENOSPC") || m.contains("No space left"))) return true
        t = t.cause
        depth++
    }
    return false
}
