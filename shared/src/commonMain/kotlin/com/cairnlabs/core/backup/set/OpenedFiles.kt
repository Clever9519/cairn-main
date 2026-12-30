@file:OptIn(ExperimentalAtomicApi::class)

package com.cairnlabs.core.backup.set

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.PathsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.hexOf
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.io.WaitGate
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch

/**
 * docs/HANDOFF_STEP_6.md, "The cache"; VAULT_FORMAT §26.14 (Owner, 2026-12-27: "fixed 1 GB"): `vault/opened/`, the sealed files of the photos and videos that
 * are only in a backup and were looked at, so that looking again needs no download. Only ciphertext, and no key here: the open vault checks a file
 * before it shows it ([com.cairnlabs.core.engine.v2.viewFromCache]). While one is looked at it is a view copy in `tmp/`, not here.
 *
 * A file is `<number>-<its name in the backup>`: the number says only in which order they were looked at, never when. The first goes first
 * once they would be more than [most] bytes, or while the phone has less than [leaves] free ([trim], which needs no key). The backup has all of them still, so
 * they are only deleted, but for those of an item that the owner deleted for good ([destroy]).
 *
 * All go when a backup is turned off or its account changes ([com.cairnlabs.core.backup.auto.AutoBackupStateStore.placeGone]), with everything that takes the files on their
 * way here ([ArrivingFiles.forget]), and with [clear], the owner's. One that was being looked at meanwhile does not come back: it says from when it is ([moment]).
 *
 * **A decoy must not see it work:** space that comes back by itself would say that there is something else in this vault. So two may free any here, whatever the reason: the owner's own open vault,
 * until it locks, and somebody else while the app is off the screen and no vault is open in it, as a backup job ([trimOffScreen]). Whoever is stopped by that leaves the rest **let go of**: with the
 * number 0, so it goes first, and nobody finds it any more. The next of the two deletes it.
 */
class OpenedFiles(private val files: VaultFileSystem, base: String = PathsV2.LIVE, private val most: Long = MOST_BYTES, private val leaves: Long = LEAVES_FREE) {
    private val paths = PathsV2(base)

    private class Entry(val file: String, val number: Long, val name: String)

    /** The first one is the one that was looked at longest ago, and before it those that were let go of. */
    private fun all(): List<Entry> = files.list(paths.opened).mapNotNull { file ->
        FILE.matchEntire(file)?.let { Entry(file, it.groupValues[1].toLong(), it.groupValues[2]) }
    }.sortedBy { it.number }

    private fun entries(): List<Entry> = all().filter { it.number != LET_GO }

    private fun path(entry: Entry) = "${paths.opened}/${entry.file}"

    /** 0 for one that went meanwhile. */
    private fun size(entry: Entry): Long = runCatching { files.size(path(entry)) }.getOrDefault(0L)

    /** Grows with every [clear] and [end]. */
    fun moment(): Long = inTurn { clears }

    /** How many bytes the files take, for the owner to see. Not on the main thread. */
    fun used(): Long = inTurn { entries() }.sumOf(::size)

    /** The owner's "Clear cache", or its backup is gone: all of it goes. Not on the main thread. */
    fun clear() = setAside()()

    /**
     * [clear] in two: from here on the cache is empty, with one rename, so it may be done under any lock. The answer deletes the files, which can take long, as far as that may be done
     * now ([whoFrees]); a stop before that leaves them to the launch sweep ([takeBack]).
     */
    fun setAside(): () -> Unit {
        val aside = inTurn {
            clears++
            if (beingErased || !files.isDirectory(paths.opened)) null else "${paths.tmp}/$ASIDE${hexOf(VaultCrypto.randomBytes(8))}".also { files.rename(paths.opened, it) }
        } ?: return {}
        return {
            // One at a time, as everywhere here. An erase of the whole vault deletes what is left then.
            val goOn = whoFrees()
            for (file in files.list(aside)) {
                if (!stillThere(aside) || goOn == null || !goOn()) break
                inTurn { if (stillThere(aside)) files.delete("$aside/$file") }
            }
            letGo(aside)
        }
    }

    /**
     * No erase of the vault is on, and none has ended since [aside] was made: that would have taken it, and what is made now would be a folder of a vault that is no more. Asked in the same
     * turn as the step it is asked for: an erase that begins in the middle of one waits for that one step in [quiet], as ever, and deletes what it made. One that failed stops nothing.
     */
    private fun stillThere(aside: String) = !beingErased && files.isDirectory(aside)

    /** What is left in [aside] waits in the cache's own folder to be deleted, and [aside] goes. No space comes back by this. */
    private fun letGo(aside: String) {
        for (file in files.list(aside)) {
            val name = FILE.matchEntire(file)?.groupValues?.get(2)
            inTurn {
                if (stillThere(aside)) {
                    if (!files.isDirectory(paths.opened)) files.createDirectories(paths.opened)
                    files.rename("$aside/$file", "${paths.opened}/" + if (name == null) file else "${LET_GO.toString().padStart(DIGITS, '0')}-$name")
                    files.setModifiedTime(paths.opened, PathsV2.FIXED_MTIME)
                }
            }
        }
        val tidy = inTurn { stillThere(aside).also { if (it) files.delete(aside) } }
        if (!tidy || beingErased) return
        // Not in a turn: an erase would wait for it. One that ends just now takes the folder with it.
        try {
            files.syncDirectory(paths.base)
        } catch (e: Exception) {
            if (!beingErased && files.isDirectory(paths.base)) throw e
        }
    }

    /**
     * At a start of the app: the app stopped while the cache was being emptied, and [path] is in `tmp/`. If it is such a folder its files are let go of, and `tmp/` is rid of it: freed here, up to 1 GB
     * would come back in front of whoever starts the app. False: it is something else.
     */
    internal fun takeBack(path: String): Boolean {
        if (!path.startsWith("${paths.tmp}/$ASIDE") || !files.isDirectory(path)) return false
        letGo(path)
        return true
    }

    /** Deletes what was let go of, as long as [goOn] says so, and the folder once nothing is in it. */
    internal fun deleteLetGo(goOn: () -> Boolean) {
        val gone = inTurn { all() }.filter { it.number == LET_GO }
        for (entry in gone) if (goOn()) delete(entry)
        if (gone.isNotEmpty()) inTurn { if (!beingErased && files.isDirectory(paths.opened) && files.list(paths.opened).isEmpty()) files.delete(paths.opened) }
    }

    private fun delete(entry: Entry) = inTurn { if (!beingErased) files.delete(path(entry)) }

    /** The names, as the backup has them. */
    internal fun names(): Set<String> = inTurn { entries() }.mapTo(HashSet()) { it.name }

    /** [names], and of those that were let go of and are still on the disk. */
    internal fun allNames(): Set<String> = inTurn { all() }.mapTo(HashSet()) { it.name }

    /** Where the file of [name] is now; null for nowhere. */
    internal fun find(name: String): String? = inTurn { entries() }.firstOrNull { it.name == name }?.let(::path)

    /** The file of [name] goes to [to], to be looked at. False if it is no more. */
    internal fun take(name: String, to: String): Boolean = inTurn {
        val entry = (if (beingErased) null else entries().firstOrNull { it.name == name }) ?: return@inTurn false
        files.rename(path(entry), to)
        true
    }

    /** It does not open, or it is here twice. */
    internal fun drop(name: String): Unit = inTurn { all().filter { it.name == name }.forEach { files.delete(path(it)) } }

    /** Its item was deleted: the key in the file goes first, as for every file of a deleted item. A stop on the way leaves it to the launch sweep, which does the same. */
    internal fun destroy(name: String) {
        val parked = inTurn { (if (beingErased) emptyList() else all()).filter { it.name == name }.map { entry -> "${paths.tmp}/${entry.file}".also { files.rename(path(entry), it) } } }
        if (parked.isEmpty()) return
        runCatching { files.syncDirectory(paths.opened) }
        files.syncDirectory(paths.tmp)
        for (path in parked) UnlockedVaultV2.destroyTmp(files, path, VaultCrypto::randomBytes)
    }

    /** Whether one more file may be added at all: the phone has room enough. That file is on the phone already. */
    internal fun mayGrow(): Boolean = files.usableSpace() >= leaves

    /** The oldest go until [size] more bytes fit, as long as [goOn] says so. False if they do not, and nothing goes for a file that never fits. Not on the main thread. */
    internal fun makeRoom(size: Long, name: String? = null, goOn: () -> Boolean = { true }): Boolean {
        if (size > most) return false
        val all = inTurn { all() }.filter { it.name != name }.map { it to size(it) }
        var sum = all.sumOf { it.second }
        if (size + sum <= most) return true
        val stays = stillWanted()
        for ((entry, bytes) in all) {
            if (size + sum <= most) break
            if (!mayGo(entry, stays)) continue
            if (!goOn()) return false
            delete(entry)
            sum -= bytes
        }
        return size + sum <= most
    }

    /**
     * The whole sealed file at [path], which was looked at since [since], comes here as the newest, as [name]. False, and [path] is as it was, if there is no room for it, if the files
     * were cleared since, or if the vault is no more. [atLock]: a lock may not wait. It goes before whoever else is at the files, one file at the most later, and the sizes are not
     * looked at: room was made when it was opened. [goOn]: as in [makeRoom].
     */
    internal fun keep(path: String, name: String, since: Long, atLock: Boolean, goOn: () -> Boolean = { true }): Boolean {
        if (!files.exists(path)) return false
        if (!atLock && !makeRoom(files.size(path), name, goOn)) return false
        val move = {
            if (beingErased || since != clears || !files.exists(paths.index)) false else {
                val (same, others) = all().partition { it.name == name }
                if (!files.isDirectory(paths.opened)) files.createDirectories(paths.opened)
                for (entry in same) files.delete(path(entry))
                val to = "${paths.opened}/${((others.lastOrNull()?.number ?: 0) + 1).toString().padStart(DIGITS, '0')}-$name"
                files.rename(path, to)
                files.setModifiedTime(to, PathsV2.FIXED_MTIME)
                files.setModifiedTime(paths.opened, PathsV2.FIXED_MTIME)
                true
            }
        }
        return if (atLock) atOnce(move) else inTurn(move)
    }

    /**
     * The phone is short of space: the oldest go until [leaves] bytes are free, or all of them. Only for the owner's open vault: at its opening and after each of its
     * changes. [goOn]: it has not locked. Not on the main thread.
     */
    internal fun trim(goOn: () -> Boolean) = freeUntil(leaves, goOn = goOn)

    /** As [trim], for a backup job, which has no key: only while the app is off the screen with no vault open, and it stops when that ends. What was let go of goes whatever is free. */
    fun trimOffScreen() {
        deleteLetGo(::nobodyLooks)
        freeUntil(leaves, goOn = ::nobodyLooks)
    }

    /** Something of the owner's open vault needs [needed] bytes free on the phone: the oldest go, if that helps, but none of [except]. [goOn]: as in [trim]. Not on the main thread. */
    internal fun giveWay(needed: Long, except: Set<String> = emptySet(), goOn: () -> Boolean) {
        val free = files.usableSpace()
        if (free >= needed) return
        if (free + couldGive(except) >= needed) freeUntil(needed, except, goOn)
    }

    /** How many bytes [giveWay] could free. Nothing goes for the question. */
    internal fun couldGive(except: Set<String> = emptySet()): Long {
        val stays = except + stillWanted()
        return inTurn { all() }.filter { mayGo(it, stays) }.sumOf(::size)
    }

    /** None of these makes room for anything: the owner asked for them to be on this phone, and they only have to come out of here. */
    private fun stillWanted(): Set<String> = runCatching { askedFor() }.getOrDefault(emptySet())

    private fun mayGo(entry: Entry, except: Set<String>) = entry.number == LET_GO || entry.name !in except

    private fun freeUntil(wanted: Long, except: Set<String> = emptySet(), goOn: () -> Boolean) {
        if (!goOn() || files.usableSpace() >= wanted) return
        val stays = except + stillWanted()
        for (entry in inTurn { all() }) {
            if (!mayGo(entry, stays)) continue
            if (!goOn() || files.usableSpace() >= wanted) return
            delete(entry)
        }
    }

    /** The owner's vault, from its opening until it locks. It holds nothing of the vault. */
    internal class OwnerIsHere {
        @Volatile
        var over = false
    }

    companion object {
        /** Owner, 2026-12-27: 1 GB, with no choice for the owner. The one number to change. */
        const val MOST_BYTES = 1024L * 1024 * 1024

        /** With less than this free on the phone, nothing is added and the oldest go. */
        const val LEAVES_FREE = 2L * 1024 * 1024 * 1024

        private const val DIGITS = 10
        private const val ASIDE = "opened-"

        /** The number of a file that only waits to be deleted. Those that can be looked at have 1 and more. */
        private const val LET_GO = 0L
        private val FILE = Regex("([0-9]{$DIGITS})-([0-9a-f]{32}\\.blob)")

        /** Whether anybody can see the app. The app says it; a process that a job started has nothing on the screen. */
        @Volatile
        var appIsOnScreen = false

        /** Whether a vault is open in the app, any: the owner's or a decoy. The app sets it once. It can be open off the screen for a while: under a picker, or the phone's camera. */
        @Volatile
        var vaultIsOpen: () -> Boolean = { false }

        /** The names of the files that the owner asked to have on this phone and that are not in the vault yet ([BackupSetStore.readWanted]). The app sets it once. Asked outside of every lock here. */
        @Volatile
        var askedFor: () -> Set<String> = { emptySet() }

        private fun nobodyLooks() = !appIsOnScreen && !vaultIsOpen()

        @Volatile
        private var owner: OwnerIsHere? = null

        /** The owner's vault opened. Until it says that it is [over][OwnerIsHere.over], what is let go of is deleted at once. */
        internal fun ownerOpened() = OwnerIsHere().also { owner = it }

        /** Who may free space at this moment, as the question whether to go on; null for nobody. Once the vault locked its turn is over, also if nobody looks then. */
        private fun whoFrees(): (() -> Boolean)? {
            val here = owner
            return if (here != null && !here.over) ({ !here.over }) else if (nobodyLooks()) ::nobodyLooks else null
        }

        /** Held for one listing, one move or one delete, never longer, and never with another lock taken inside it. */
        private val gate = WaitGate()

        /** Locks that wait for [gate]: whoever works through many files lets them go first. */
        private val locking = AtomicInt(0)
        private var clears = 0L

        /** How many erases of the vault itself are on. Not under [gate]: an erase waits for nothing here. */
        private val erases = AtomicInt(0)
        private val beingErased: Boolean get() = erases.load() > 0

        private fun <R> inTurn(block: () -> R): R = gate.hold {
            while (locking.load() > 0) gate.await(100)
            block()
        }

        private fun <R> atOnce(block: () -> R): R {
            locking.incrementAndFetch()
            return gate.hold {
                try {
                    block()
                } finally {
                    locking.decrementAndFetch()
                    gate.wakeAll()
                }
            }
        }

        /** [ArrivingFiles.end]: what is looked at now does not come back. The files are the erase's. */
        internal fun end(): Unit = inTurn { clears++ }

        /**
         * [ArrivingFiles.closedWhile]: nothing begins here during [block], an erase of the vault. **It waits for nothing** (Owner, 2026-12-28): one delete that is going on can take long, and the erase
         * has the keys and the vault to destroy first. Before it comes to these files it asks for [quiet].
         */
        internal fun <R> closedWhile(block: () -> R): R {
            erases.incrementAndFetch()
            try {
                return block()
            } finally {
                gate.hold { clears++ }
                erases.decrementAndFetch()
            }
        }

        /** Inside [closedWhile]: once this returns nobody moves or deletes one of these files any more. It waits for one move or one delete at the most. */
        internal fun quiet() = gate.hold {}
    }
}
