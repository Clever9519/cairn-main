package com.cairnlabs.core.intruder

import com.cairnlabs.core.settings.AppSettings

/**
 * "Photo after wrong tries" (P17.4, plan E3): the rule for when the front camera takes a photo, and the words
 * Settings uses. The photo itself is the platform's ([IntruderPhotoTrigger.shoot]).
 */
object IntruderPhoto {

    /**
     * Whether the wrong guess just counted calls for a photo (plan E3): with the setting at 3, at a count of 3, 6, 9
     * and so on; at 1, every wrong guess; off, never.
     *
     * [failedAttempts] is the count after the guess, as stored. When the counter was found damaged and reset
     * ([damaged]), the count means nothing, so only "after 1" (which does not look at it) still takes a photo.
     */
    fun due(failedAttempts: Long, damaged: Boolean, settings: AppSettings): Boolean {
        val every = settings.intruderPhotoAfter
        return when {
            every <= 0 -> false
            every == 1 -> true
            damaged -> false
            else -> failedAttempts > 0 && failedAttempts % every == 0L
        }
    }

    const val ROW_TITLE = "Photo after wrong tries"
    const val SHEET_TITLE = "Photo after wrong tries"
    const val OFF = "Off"

    /** "Off", or "After 3 wrong tries". */
    fun choiceLabel(after: Int): String = when (after) {
        0 -> OFF
        1 -> "After every wrong try"
        else -> "After $after wrong tries"
    }

    /** The Settings row's detail line. */
    fun rowDetail(after: Int): String =
        if (after == 0) "Off. No photo is taken when a guess is wrong." else "On. ${choiceLabel(after)}, the front camera takes a photo."

    /** What the help sheet says; the same in every area (THREAT_MODEL T5). */
    val HELP = listOf(
        "When the pattern or PIN is wrong this many times, the front camera quietly takes one photo of whoever is holding the phone. It takes another each time the count reaches the number again.",
        "The photo never leaves the phone. It is sealed into the vault's inbox without unlocking anything, like a photo taken from the locked camera, and shows in Photos after your next unlock. If Unlock history is on, it is shown beside the try that took it.",
        "It is saved in the vault that was unlocked last, which may be a decoy until you open your real vault once.",
        "The phone's camera light or privacy dot may show while it takes the photo, and some phones play a shutter sound. The unlock screen never asks for the Camera permission: allow it here, and with it off no photo is taken.",
        "A photo is taken only while the app is open on the unlock screen, and not when the phone is nearly full. It is dropped if the vault opens while it is being taken. Anyone with a copy of the app's files can see this setting is on.",
        "The count is the app's count of wrong tries. It goes down by one every 2 hours, so slow tries spread over hours may not reach it.",
        "If \"Erase after ${com.cairnlabs.core.unlock.AutoWipe.AFTER_FAILURES} wrong attempts\" is on, the erase takes the vault, and the photos waiting for it, with it.",
    )

    /** The sheet's one line (P26.4, M13); the long help sits under "How it works". */
    const val SHORT = "The front camera quietly takes a photo of whoever is holding the phone after this many wrong tries."

    /** The two caveats that stay in view (P26.4, M13). */
    val CAVEATS = listOf("It goes to the vault opened last.", "Some phones play a sound.")

    const val CAMERA_OFF = "The Camera permission is off, so no photo is taken until you allow it."
    const val ALLOW_CAMERA = "Allow the camera"
    const val CAMERA_ON = "The Camera permission is on."
}


/**
 * One intruder photo from its start to its end (P17.4 fix round I1). It carries what is fixed **when the photo starts**:
 * the capture time (the history links to it) and **the public key it will be sealed to**, read from `inbox.pub` once at
 * that moment, so an unlock (a decoy's, a duress code) that comes while the camera is working cannot send the photo to
 * another area than its wrong-guess entry went to. [drop] ends it without sealing anything: a vault opened, the app left
 * the screen.
 */
class IntruderShot(val createdAt: Long, key: ByteArray) {
    private val sealKey = key.copyOf()

    @kotlin.concurrent.Volatile
    private var abort: (() -> Unit)? = null

    @kotlin.concurrent.Volatile
    private var dropped = false

    val isDropped: Boolean get() = dropped

    /** The key to seal to, a copy the caller owns, or null once the photo was dropped. */
    fun key(): ByteArray? = if (dropped) null else sealKey.copyOf()

    /** The platform's way to stop the camera at once. Set before the camera starts. */
    fun onDrop(abort: () -> Unit) {
        this.abort = abort
        if (dropped) runCatching(abort)
    }

    /** The photo is not wanted any more: the key is wiped, the camera is told to stop, and nothing will be sealed. */
    fun drop() {
        if (dropped) return
        dropped = true
        sealKey.fill(0)
        runCatching { abort?.invoke() }
    }
}

/**
 * Starts the photo for a wrong guess and keeps at most one in flight (P17.4): with "after 1" and wrong tries one after
 * another, a try that comes while a photo is being taken never queues a second one, and the next try after it ends takes
 * the next. Nothing here can change a guess's result: [begin] returns and swallows every failure.
 *
 * @param canShoot whether a photo can be taken now at all: the Camera permission is granted, the phone has a front
 * camera, the app is on screen and the phone has room (see `HistoryInbox.hasRoom`). Cheap, worker thread.
 * @param sealKey `inbox.pub` as it is **now** (null if there is none): read once, here, and the photo is sealed to it.
 * @param shoot starts the photo for [IntruderShot] and calls `finished` once it is over, whatever came of it. It must
 * not block (it posts to the camera's thread). A second `finished` is ignored.
 */
class IntruderPhotoTrigger(
    private val canShoot: () -> Boolean,
    private val sealKey: () -> ByteArray? = { ByteArray(32) },
    private val shoot: (shot: IntruderShot, finished: () -> Unit) -> Unit,
    private val now: () -> Long,
) {
    private class Flight(val shot: IntruderShot)

    @kotlin.concurrent.Volatile
    private var inFlight: Flight? = null

    /** A photo is being taken now. */
    val busy: Boolean get() = inFlight != null

    /**
     * Starts a photo unless one is in flight or none can be taken. Returns the capture time the photo will carry
     * (the unlock history keeps it to link the two), or 0 when no photo was started. Called from the guess's worker, one
     * at a time.
     */
    fun begin(): Long {
        if (inFlight != null) return 0L
        var flight: Flight? = null
        return try {
            if (!canShoot()) return 0L
            val key = sealKey() ?: return 0L
            val createdAt = now().coerceAtLeast(1L)
            val shot = IntruderShot(createdAt, key)
            key.fill(0)
            flight = Flight(shot)
            inFlight = flight
            val mine = flight
            shoot(shot) { if (inFlight === mine) inFlight = null }
            createdAt
        } catch (_: Throwable) {
            if (flight != null && inFlight === flight) inFlight = null
            0L
        }
    }

    /**
     * A vault has opened, or the unlock screen is gone (P17.4 fix round I1): a photo still in flight is **dropped**, its camera
     * stopped and nothing sealed, and the next wrong try after a lock may start another. Any thread.
     */
    fun cancel() {
        val flight = inFlight ?: return
        inFlight = null
        flight.shot.drop()
    }
}

/**
 * Seals an intruder photo's JPEG into the locked inbox (P17.4), on the vault's worker: `source` 7, the capture time and the
 * key the photo was started with. Reads only `vault.hdr` and the key it was given. A dropped photo is wiped and nothing is written.
 */
class IntruderPhotoSealer(
    private val savers: com.cairnlabs.core.camera.InboxSavers,
    private val writer: com.cairnlabs.core.engine.v2.InboxWriterV2,
) {
    /** Returns whether a photo was sealed. [jpeg] is wiped, whatever happens. Never throws. */
    fun seal(shot: IntruderShot, jpeg: ByteArray): Boolean {
        val key = shot.key()
        if (key == null) {
            com.cairnlabs.core.crypto.VaultCrypto.wipe(jpeg)
            return false
        }
        return try {
            val saved = savers.savePhotoLocked(
                writer, jpeg,
                source = com.cairnlabs.core.format.v2.ItemV2.SOURCE_INBOX, createdAt = shot.createdAt, key = key,
            )
            com.cairnlabs.core.camera.InboxSavers.wipe(saved)
            true
        } catch (_: Throwable) {
            false
        } finally {
            key.fill(0)
        }
    }
}

/**
 * Runs a long job on the vault's one worker without keeping a guess or a fingerprint waiting (P17.4 fix round I2): the job
 * is queued, and when its turn comes while [traffic] says a guess or the fingerprint prompt is waiting, it goes to the back of
 * the queue instead (at most [maxYields] times), so what the owner is doing runs first. A job that is already running is not
 * stopped: the photo is capped at about 2 MP so a seal is one small step. Not a second thread, so it never races the fold-in.
 */
class YieldingJobs(
    private val worker: (() -> Unit) -> Unit,
    private val traffic: com.cairnlabs.core.unlock.UnlockTraffic,
    private val maxYields: Int = 3,
) {
    fun run(job: () -> Unit) = post(job, 0)

    private fun post(job: () -> Unit, yielded: Int) {
        worker { if (traffic.busy && yielded < maxYields) post(job, yielded + 1) else job() }
    }
}
