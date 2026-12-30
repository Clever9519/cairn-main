package com.cairnlabs.core.gallery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.Volatile
import com.cairnlabs.core.engine.ItemNotFoundException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.notes.JournalDays

/**
 * The rules of auto-delete timers (P18.9, plan F9; spec §8.3 field 18, `delete_after`, ms since the epoch, 0 = none).
 *
 * - **A timer deletes for good**, never into Recently deleted (that would keep the item 30 more days, which
 *   defeats the timer): the same for-good delete as any other, the index first, then each key destroyed.
 * - **When it runs:** after each unlock (after the fold-in and the P17.3 and P17.5 passes), and once a minute while
 *   the vault is open. Never while locked (a locked vault has no key to destroy and no index to change), and never
 *   while a duress erase is due (as the 30-day purge: the erase has its own turn first).
 * - **The clock is the phone's wall clock.** Set back, a timer is never early (the time has simply not come). Set
 *   forward, it deletes: accepted, since the app has no other clock it could trust (DECISIONS "P18.9").
 * - **Hidden history items never have a timer** ([ItemV2.hasTimer]); an item in Recently deleted is not swept (its own
 *   30 days apply), and deleting by hand ends its timer ([UnlockedVaultV2.moveToRecentlyDeleted]).
 */
object Timers {
    const val DAY_MS: Long = 24L * 60 * 60 * 1000

    /** How often the open vault is swept. */
    const val SWEEP_EVERY_MS: Long = 60_000L

    /** The ready choices of "Delete after…" (P18.9); "Pick a date" is the fourth. */
    enum class Preset(val label: String, val days: Int) {
        DAY("1 day", 1),
        WEEK("7 days", 7),
        MONTH("30 days", 30),
    }

    /** The items whose timer has run out at [now]: set, not in Recently deleted, not hidden history. */
    fun due(items: List<ItemV2>, now: Long): List<ItemV2> = items.filter { it.isTimerDue(now) }

    /** When a [preset] chosen at [now] runs out. */
    fun after(preset: Preset, now: Long): Long = now + preset.days * DAY_MS

    /**
     * When a picked day starts in the phone's zone: **the timer of "pick a date" runs out as that day begins**
     * ("deleted on 25 November" means from 00:00 on the 25th). [epochDay] is days since 1970-01-01; [zoneOffsetMs]
     * the zone's offset at a moment, asked once for a first guess and again at the guess, so a day on which
     * the clocks change gets the offset that holds at its start.
     */
    fun startOfDay(epochDay: Int, zoneOffsetMs: (Long) -> Int): Long {
        val utcMidnight = epochDay.toLong() * DAY_MS
        val guess = utcMidnight - zoneOffsetMs(utcMidnight)
        return utcMidnight - zoneOffsetMs(guess)
    }

    /** A day can be picked only if it is after [today]: today's start has gone, so it would delete at once. */
    fun canPick(epochDay: Int, today: Int): Boolean = epochDay > today

    /**
     * Deletes for good what has run out at [now], in one index commit ([UnlockedVaultV2.deleteDue]); worker thread.
     * Returns how many went, 0 when nothing was due, the vault is locked or a duress erase is due, and null when it
     * failed (a failure is tried again at the next sweep; the screens re-read either way).
     */
    fun sweep(vault: UnlockedVaultV2, now: Long, exclude: Set<ObjectId> = emptySet()): Int? {
        if (vault.isLocked || vault.duressEraseDue) return 0
        return runCatching { vault.deleteDue(now, exclude) }.getOrNull()
    }

    /**
     * The sweep the app runs, on the vault's worker ([minute]: the once-a-minute one, which waits while something is
     * open; the one after an unlock does not). Decided **when it runs**, not when it was queued, since the worker may
     * be minutes behind a long job: an item with a timer change still waiting to be written is left alone
     * ([TimerActions.protectedIds], so a Keep tapped meanwhile still prevents the delete), and the hold is read now.
     */
    fun sweepFor(vault: UnlockedVaultV2, now: Long, timers: TimerActions?, minute: Boolean): Int? {
        if (minute && timers?.held() == true) return 0
        return sweep(vault, now, timers?.protectedIds().orEmpty())
    }

    /** The card for [n] timers a restore moved a day ahead (P18.9 M1; done inside the restore since P12.3c case 1.6). */
    fun postponedText(n: Int): String =
        if (n == 1) "1 item's timer had passed. It'll be deleted in 1 day unless you choose Keep."
        else "$n items' timers had passed. They'll be deleted in 1 day unless you choose Keep."

    /** [existing] with the restore card's line added (once). */
    fun withPostponed(existing: String?, n: Int): String =
        (existing.orEmpty().split('\n').filter { it.isNotEmpty() } + postponedText(n)).distinct().joinToString("\n")

    /** The warning for items attached to a note (M2; any note since P18.10): deleting one drops its link. */
    fun linkWarning(attached: Int): String? = when {
        attached <= 0 -> null
        attached == 1 -> "It will also be removed from the note it is attached to."
        else -> "$attached of these will also be removed from the notes they are attached to."
    }

    /** The line under the picked day: the exact time it starts, and a word when that is soon (M10). */
    fun pickedLine(epochDay: Int, now: Long, zoneOffsetMs: (Long) -> Int, clock: (String) -> String = { it }): String {
        val at = startOfDay(epochDay, zoneOffsetMs)
        val soon = if (at - now < 3_600_000L) " That is less than an hour from now." else ""
        return "Deleted for good on ${clock(describe(at, zoneOffsetMs(at)))}.$soon"
    }

    /** The one-time card after a sweep that deleted something (plan F9). */
    fun sweptText(n: Int): String =
        if (n == 1) "1 item was deleted by its timer." else "$n items were deleted by their timers."

    /** [existing] (a card text, lines joined by `\n`) without an earlier timers line, then [n]'s line, so sweeps do not pile up. */
    fun withSwept(existing: String?, n: Int): String {
        val kept = existing.orEmpty().split('\n').filter { it.isNotEmpty() && !isSweptText(it) }
        return (kept + sweptText(n)).joinToString("\n")
    }

    internal fun isSweptText(line: String): Boolean =
        line == "1 item was deleted by its timer." || (line.endsWith(" items were deleted by their timers.") && line.substringBefore(' ').all { it.isDigit() })

    /** How a timer reads in Details and on a badge: "Deleted for good on 25 Nov 2026, 14:30" from [at] in a zone [offsetMs] ahead of UTC. */
    fun describe(at: Long, offsetMs: Int): String {
        val local = at + offsetMs
        val (y, m, d) = JournalDays.civil(local.floorDiv(DAY_MS).toInt())
        val minuteOfDay = (local.mod(DAY_MS) / 60_000L).toInt()
        val time = "${(minuteOfDay / 60).toString().padStart(2, '0')}:${(minuteOfDay % 60).toString().padStart(2, '0')}"
        return "$d ${JournalDays.MONTH_NAMES[m - 1].take(3)} $y, $time"
    }
}

/**
 * "Delete after…" and "Keep" for the ⋮ menus (P18.9), shared by every screen with such a menu: one per open vault,
 * made by the host. [entries] gives the menu lines for some items; [ask] opens the dialog ([asking] is what it is
 * about); the vault work runs through [worker] and results come back through [main]. [onChanged] is set by the
 * gallery, which re-reads every list; [version] changes on each change so a menu rebuilt from it shows the new state.
 * Main thread.
 */
class TimerActions(
    private val vault: UnlockedVaultV2,
    private val worker: (() -> Unit) -> Unit = { it() },
    private val main: (() -> Unit) -> Unit = { it() },
    /** Milliseconds since the epoch. */
    val now: () -> Long = { 0L },
    /** The phone's zone offset at a moment, in ms. */
    val zoneOffsetMs: (Long) -> Int = { 0 },
) {
    internal val vaultLocked: Boolean get() = vault.isLocked

    /** The gallery's "re-read every list"; main thread. */
    var onChanged: () -> Unit = {}

    /**
     * True while the once-a-minute sweep should wait: a viewer, an editor, the camera or a share is open over an item
     * that a sweep could delete from under it. Set by the gallery; main thread. The sweep after an unlock does not
     * wait (nothing is open yet).
     */
    var holdSweep: () -> Boolean = { false }

    /** Whether the minute sweep should wait now: the "Delete after…" dialog is up (review M7), or [holdSweep], or one of [hold]'s. Read on the worker, when it runs. */
    fun held(): Boolean = asking != null || holdSweep() || holds.any { it() }

    /** Replaced whole, never changed: the worker reads it. */
    @Volatile
    private var holds: List<() -> Boolean> = emptyList()
    private var listeners: List<() -> Unit> = emptyList()

    /** The minute sweep also waits while [held] says so, beside [holdSweep] (the iPhone's own screens), until the returned function runs. Main thread. */
    fun hold(held: () -> Boolean): () -> Unit {
        val mine = { held() }
        holds = holds + mine
        return { holds = holds.filterNot { it === mine } }
    }

    /** [changed] also runs wherever [onChanged] does (the iPhone's own screens), until the returned function runs. Main thread. */
    fun listen(changed: () -> Unit): () -> Unit {
        val mine = { changed() }
        listeners = listeners + mine
        return { listeners = listeners.filterNot { it === mine } }
    }

    private fun tellChanged() {
        onChanged()
        for (listener in listeners) listener()
    }

    /** The one-time card (VaultApp); main thread, with how many a sweep deleted. */
    var onSwept: (Int) -> Unit = {}

    /** A sweep ended ([Timers.sweep]'s result, on the main thread): the lists are re-read, and the card says how many went. */
    fun reportSwept(swept: Int?) {
        if (swept == 0) return
        tellChanged()
        if (swept != null) onSwept(swept)
    }

    /** The items the open "Delete after…" dialog is about (ids), or null when it is closed. */
    var asking by mutableStateOf<List<ObjectId>?>(null)
        private set

    /** What to tell the owner when the last set or keep could not be written (null: nothing). */
    var problem by mutableStateOf<String?>(null)
        private set

    val failed: Boolean get() = problem != null

    fun dismissProblem() {
        problem = null
    }

    /**
     * Ids with a timer change still waiting to be written (I1). Changes are **queued, never dropped**: each goes to
     * the vault's worker in order, so the last one for an item wins; this set lets a sweep that runs before them
     * leave those items alone. Updated on the main thread; read from the worker.
     */
    @Volatile
    private var protectedSnapshot: Set<ObjectId> = emptySet()
    private val waiting = HashMap<ObjectId, Int>()

    fun protectedIds(): Set<ObjectId> = protectedSnapshot

    private fun track(ids: List<ObjectId>, by: Int) {
        for (id in ids) {
            val n = (waiting[id] ?: 0) + by
            if (n <= 0) waiting.remove(id) else waiting[id] = n
        }
        protectedSnapshot = waiting.keys.toSet()
    }

    /** How many of [ids] are attached to an incident, a record or a journal entry (they would lose that link): the dialog says so. */
    fun attachedCount(ids: List<ObjectId>): Int {
        if (vault.isLocked) return 0
        val linked = HashSet<ObjectId>()
        for (item in vault.manifest.items) linked.addAll(item.linkedIds)
        return ids.count { it in linked }
    }

    /** Changes with every set or keep, so a menu built from [entries] is rebuilt. */
    var version by mutableIntStateOf(0)
        private set

    /** Today, as days since 1970-01-01 in the phone's zone (the calendar's ring). */
    fun today(): Int = JournalDays.dayOf(now(), zoneOffsetMs(now()))

    /** Fresh copies of [items] (a timer set a moment ago shows), leaving out what is gone and any hidden history item. */
    private fun fresh(items: List<ItemV2>): List<ItemV2> {
        if (vault.isLocked) return emptyList()
        val byId = vault.manifest.items.associateBy { it.id }
        return items.mapNotNull { byId[it.id] }.filter { !it.isHistoryItem && it.deletedAt == 0L }
    }

    /**
     * The menu lines for [items]: "Delete after…" always, "Keep" only when one of them has a timer. Nothing for a
     * hidden history item or an item in Recently deleted, so a menu on none of those shows no lines.
     */
    fun entries(items: List<ItemV2>): List<Pair<String, (() -> Unit)?>> {
        version // read, so a change rebuilds the menu
        val shown = fresh(items)
        if (shown.isEmpty()) return emptyList()
        return listOf(
            DELETE_AFTER to { ask(shown) },
            KEEP to (if (shown.any { it.hasTimer }) ({ keep(shown) }) else null),
        )
    }

    /** The timer of one item as it is in the vault now, or null for none. */
    fun timerOf(id: ObjectId): Long? =
        if (vault.isLocked) null else vault.manifest.items.firstOrNull { it.id == id }?.takeIf { it.hasTimer }?.deleteAfter

    fun ask(items: List<ItemV2>) {
        val ids = fresh(items).map { it.id }
        if (ids.isEmpty()) return
        problem = null
        asking = ids
    }

    fun cancel() {
        asking = null
    }

    /** [onProblem]: who hears that it could not be written, in place of [problem]; also in [setDay] and [keep]. */
    fun set(preset: Timers.Preset, onProblem: ((String) -> Unit)? = null) = setAt(Timers.after(preset, now()), onProblem)

    /** Picks a day: the timer runs out as it starts (the phone's zone). False if the day is not after today. */
    fun setDay(epochDay: Int, onProblem: ((String) -> Unit)? = null): Boolean {
        if (!Timers.canPick(epochDay, today())) return false
        setAt(Timers.startOfDay(epochDay, zoneOffsetMs), onProblem)
        return true
    }

    private fun setAt(at: Long, onProblem: ((String) -> Unit)?) {
        val ids = asking ?: return
        asking = null
        write(ids, at, onProblem)
    }

    /** Removes the timer from [items]. */
    fun keep(items: List<ItemV2>, onProblem: ((String) -> Unit)? = null) {
        val ids = fresh(items).filter { it.hasTimer }.map { it.id }
        if (ids.isNotEmpty()) write(ids, 0L, onProblem)
    }

    private fun write(ids: List<ObjectId>, at: Long, onProblem: ((String) -> Unit)?) {
        problem = null
        track(ids, +1)
        worker {
            val outcome: String? = if (vault.isLocked) {
                COULDNT
            } else {
                try {
                    vault.setDeleteAfter(ids, at)
                    null
                } catch (e: ItemNotFoundException) {
                    ALREADY_GONE
                } catch (e: Exception) {
                    COULDNT
                }
            }
            main {
                track(ids, -1)
                if (outcome != null) if (onProblem != null) onProblem(outcome) else problem = outcome
                version++
                tellChanged()
            }
        }
    }

    companion object {
        const val DELETE_AFTER = "Delete after…"
        const val KEEP = "Keep"
        const val COULDNT = "Couldn't change the timer. Try again."
        const val ALREADY_GONE = "It was already deleted."
    }
}
