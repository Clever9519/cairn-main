@file:OptIn(ExperimentalAtomicApi::class)

package com.cairnlabs.core.backup.drive

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * The restore's permission to use the network while Drive backup is off
 * (CLAUDE.md rule 3 as of 2026-11-19; P10.9 decision 1). Android's Drive gate
 * lets a request through when Drive backup is on **or** this is open.
 *
 * There is one per process. The host owns it and hands it only to
 * `RestoreFlow`, which opens it when the owner chooses "Restore from Google
 * Drive" and closes it on success, on failure, on "Start over", on Back and on
 * `dispose()`. It lives in memory only, so a process that dies drops it.
 * Thread safe: the restore's worker and the gate read it from other threads.
 */
class NetworkPermit {
    private val open = AtomicBoolean(false)

    val isOpen: Boolean get() = open.load()

    fun open() = open.store(true)

    fun close() = open.store(false)
}

/**
 * The Drive gate as the host builds it for a restore (P10.9): a request goes
 * out only while Drive backup is on ([driveBackupOn], read at every request)
 * **or** the restore's [permit] is open, and only to Google's address
 * ([DriveHttp]'s other checks are unchanged).
 */
fun restoreGate(transport: HttpTransport, driveBackupOn: () -> Boolean, permit: NetworkPermit): DriveHttp =
    DriveHttp(transport) { driveBackupOn() || permit.isOpen }
