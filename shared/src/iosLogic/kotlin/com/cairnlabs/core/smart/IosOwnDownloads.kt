package com.cairnlabs.core.smart

/**
 * What the open area may know and do about the Smart features' downloads, which belong to the whole phone (a decoy
 * shows nothing of the main vault, nor that smart features were used). [installShown] is the host's word that this is
 * surely the main vault (`isSurelyMain`): then everything is as it is. In a decoy only what it asked for itself shows as on
 * its way, and only a download it began itself can be stopped from there; a model already on the phone is told only for a
 * feature that is on in it.
 *
 * **The one place for a model that is here because of the main vault.** Turned on in a decoy, such a feature is asked
 * about with its size as if it were missing (`modelReadyFor`), and then counts as here at once ([shown]). Owner wants a real
 * download there instead (2026-12-29); that needs a word kept in the decoy's own index, so a change of the format, which is his to
 * allow. Until then this stays as it was.
 *
 * [locked] forgets what is shown. Which area (its number, no more) began a download and what a decoy removed is kept while
 * the app runs, in memory only, so the same decoy finds both again after a lock; once iOS has ended the app neither can be
 * told, as nothing is written down. Main thread, but for [isRemoved].
 */
class IosOwnDownloads {
    /** The open area's number; null while locked. */
    @kotlin.concurrent.Volatile private var open: Int? = null

    /** Who began the phone's last download of a feature, and how many bytes were here before that area brought any. */
    private class Begun(val area: Int, val from: Long)

    private val begun = HashMap<SmartFeature, Begun>()

    /** What the open area asked for. */
    private val asked = HashSet<SmartFeature>()

    /** Of [asked], those that were already on their way for someone else. */
    private val others = HashSet<SmartFeature>()

    /** What was removed in a decoy, by its area: missing there until it is asked for again. */
    @kotlin.concurrent.Volatile private var gone: Set<Pair<Int, SmartFeature>> = emptySet()

    /** [area] was unlocked: nothing of the area before it is left, and its own download is its own again. */
    fun opened(area: Int) {
        locked()
        open = area
        begun.filterValues { it.area == area }.keys.let(asked::addAll)
    }

    /**
     * Download was pressed in [area], or its switch was kept, which its page may hear only after the lock: then nothing is
     * noted for the area open by now. [others]: it was already on its way ([IosModelDownloader.start]'s no). Null: no area.
     * [after]: the phone's download right after that; ready when nothing had to come.
     */
    fun asked(feature: SmartFeature, area: Int?, others: Boolean, after: ModelDownload) {
        if (area == null) return
        if (!others && !after.ready) {
            // Tried again, what it brought before still counts as its own.
            val before = begun[feature]?.takeIf { it.area == area }?.from ?: after.doneBytes
            begun[feature] = Begun(area, minOf(before, after.doneBytes))
        }
        gone -= area to feature
        if (area != open) return
        asked += feature
        if (others && begun[feature]?.area != area) this.others += feature else this.others -= feature
    }

    /** [now] as this area may see it. [on]: the feature's switch in this area. */
    fun shown(feature: SmartFeature, now: ModelDownload, on: Boolean, installShown: Boolean): ModelDownload = when {
        installShown -> now
        isRemoved(feature) -> ModelDownload(ModelDownload.State.MISSING, 0L, now.totalBytes)
        // Asked for here while the main vault's was going: it waits for that one, of which no byte is told, however it ends.
        feature in asked && feature in others && !now.ready ->
            ModelDownload(if (now.busy) ModelDownload.State.QUEUED else now.state, 0L, now.totalBytes)
        feature in asked -> own(feature, now)
        now.ready && on -> now
        else -> ModelDownload(ModelDownload.State.MISSING, 0L, now.totalBytes)
    }

    /**
     * The bytes of [feature]'s models on this phone as a decoy may know them: what it downloaded itself, never a model or a
     * part that another area brought ([shown] tells such a model as here for a feature that is on, but not that it takes space).
     */
    fun bytes(feature: SmartFeature, now: ModelDownload): Long =
        if (isRemoved(feature) || open == null || begun[feature]?.area != open) 0L else own(feature, now).doneBytes

    /**
     * [now] of a download the open area began: from nothing at its first byte to all of it at the last. What another area
     * had brought before is left out, so its progress is never told (the rest then goes by faster than its size).
     */
    private fun own(feature: SmartFeature, now: ModelDownload): ModelDownload {
        val from = begun[feature]?.takeIf { it.area == open }?.from ?: 0L
        if (now.ready || from <= 0L) return now
        val left = now.totalBytes - from
        // Every byte was here and only had to be made ready: none is its own.
        val mine = if (left <= 0L) 0L else (now.doneBytes - from).coerceAtLeast(0L) * now.totalBytes / left
        return ModelDownload(now.state, mine, now.totalBytes)
    }

    /** The feature was turned off, or its download stopped, here: whether the phone's download really stops. */
    fun stop(feature: SmartFeature, installShown: Boolean): Boolean {
        val mine = asked.remove(feature) && feature !in others
        return installShown || mine
    }

    /** Whether files on the phone may be deleted from here. In a decoy never: they are [removed] for it alone. */
    fun mayDelete(installShown: Boolean): Boolean = installShown

    /** Removed in a decoy: the files stay, and it reads as missing there, and nothing is read with it, until asked for again. */
    fun removed(feature: SmartFeature) {
        open?.let { gone += it to feature }
    }

    /** [removed] in the open area. Any thread. */
    fun isRemoved(feature: SmartFeature): Boolean = open?.let { it to feature in gone } == true

    /**
     * A feature was turned on: whether the stop after two crashes is taken back without a word. That stop is the whole
     * phone's. A decoy is not told of it, so without this nothing would ever be read there.
     */
    fun takesBackTheStop(tripped: Boolean, installShown: Boolean): Boolean = tripped && !installShown

    fun locked() {
        open = null
        asked.clear()
        others.clear()
    }
}
