package com.cairnlabs.core.camera

/**
 * The locked camera's recordings being made or sealed **right now** (P17.2, review I1), by path relative to
 * `rec/` ("locked/<name>.mp4"). The sweeps of rule 6 leave exactly these files and delete everything else in
 * `rec/locked/`, leftovers of an earlier process included.
 *
 * - A file is registered **before** the engine creates it (through [RecordingFiles.opening]), so no sweep can find it
 *   unregistered (review M1).
 * - It is released once it is sealed into the inbox or given up and deleted; when the last one goes, the caller
 *   sweeps `rec/locked/` ([com.cairnlabs.core.session.sweepLockedRecordings]).
 * - The registry lives in memory, one per process: a launch in a new process has none, so its sweep takes all.
 *
 * Any thread.
 */
class LockedRecordings {
    private val files = HashSet<String>()

    @Synchronized
    fun opening(path: String) {
        files += path
    }

    /** [path] is sealed or deleted. True when it was the last in flight: time to sweep the folder. */
    @Synchronized
    fun done(path: String): Boolean {
        files -= path
        return files.isEmpty()
    }

    /** What the sweeps must leave, now. */
    @Synchronized
    fun inUse(): Set<String> = files.toSet()

    companion object {
        /** This process's registry: the locked camera fills it, the app's sweeps read it. */
        val process = LockedRecordings()
    }
}
