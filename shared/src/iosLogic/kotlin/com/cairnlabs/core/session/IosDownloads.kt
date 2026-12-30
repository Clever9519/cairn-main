package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.AppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.coloursOn
import com.cairnlabs.core.engine.v2.smartPlaces
import com.cairnlabs.core.format.v2.SmartPlace
import com.cairnlabs.core.smart.MobileData
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.ModelList
import com.cairnlabs.core.smart.ModelPlatform
import com.cairnlabs.core.smart.SmartFeature
import com.cairnlabs.core.ui.IphoneSmartWords
import com.cairnlabs.core.ui.SmartRowKind

/*
 * What Smart features keep on this phone, for the SwiftUI pages (as Android's `ui/SmartDownloadsPage.kt` and
 * `ui/SmartFeaturesPage.kt`): the downloads, where people and categories show, and deleting what was found. Plain values
 * and plain functions; nothing here is written to a log or kept after the lock. Main thread.
 */

/** The question before a download (Owner 2026-12-25): its size, and that it is one time. */
class IosDownloadAsk internal constructor(val title: String, val text: String, val yesTitle: String, val noTitle: String) {
    /** It says that the phone is on mobile data, so its yes is one to that too. */
    internal var onMobileData: Boolean = false
        private set

    internal constructor(features: List<SmartFeature>, onMobileData: Boolean = false) : this(
        IphoneSmartWords.askTitle(features),
        if (onMobileData) IphoneSmartWords.askTextOnMobileData(features) else IphoneSmartWords.askText(features),
        IphoneSmartWords.ASK_YES, IphoneSmartWords.ASK_NO,
    ) {
        this.onMobileData = onMobileData
    }
}

/** A question with a red answer: removing downloads, deleting what was found. */
class IosRemoveAsk internal constructor(val title: String, val text: String, val yesTitle: String, val noTitle: String)

/** The iPhone's names of a feature, for Swift ([IosSmartFeature.key]) and on screen. */
internal val SmartRowKind.key: String
    get() = when (this) {
        SmartRowKind.TEXT -> "text"
        SmartRowKind.THINGS -> "photos"
        SmartRowKind.PEOPLE -> "faces"
        SmartRowKind.COLOURS -> "colours"
        SmartRowKind.SPEECH -> "speech"
    }

/** Its SF Symbol, as on the Smart features page. */
internal val SmartRowKind.symbol: String
    get() = when (this) {
        SmartRowKind.TEXT -> "text.viewfinder"
        SmartRowKind.THINGS -> "magnifyingglass"
        SmartRowKind.PEOPLE -> "person.crop.circle"
        SmartRowKind.COLOURS -> "paintpalette"
        SmartRowKind.SPEECH -> "mic.fill"
    }

internal fun rowKind(key: String): SmartRowKind? = SmartRowKind.entries.firstOrNull { it.key == key }

internal fun rowKind(feature: SmartFeature): SmartRowKind = SmartRowKind.entries.first { it.feature == feature }

/** The features this build has, in the page's order. */
internal fun offeredKinds(host: AppHost): List<SmartRowKind> = listOfNotNull(
    SmartRowKind.TEXT.takeIf { host.textReadingAvailable },
    SmartRowKind.THINGS.takeIf { host.photoSearchAvailable },
    SmartRowKind.PEOPLE.takeIf { host.facesAvailable },
    SmartRowKind.SPEECH.takeIf { host.speechAvailable },
    SmartRowKind.COLOURS.takeIf { host.coloursAvailable },
)

// ---- Downloads ----

/** One model on Downloads. A tap on its button is [IosDownloads.act]. */
class IosDownloadRow internal constructor(
    val key: String,
    val title: String,
    val symbol: String,
    /** "113 MB", "43 of 113 MB" or "Waiting to download". */
    val line: String,
    /** How far it is, 0 to 1, while it downloads; -1 for no bar. */
    val fraction: Float,
    /** "remove", "download" or "stop". */
    val action: String,
    val actionTitle: String,
    /** False while its files are on their way out. */
    val enabled: Boolean,
)

/**
 * Downloads: each model with its size, Download, Stop and Remove; all of them; the free space. In a decoy it shows only what
 * [SeenDownloads] tells it, and the host alone knows which files are its own to remove.
 */
class IosDownloads internal constructor(
    private val host: AppHost,
    private val vault: UnlockedVaultV2,
    private val seen: SeenDownloads,
    private val mobile: MobileData = MobileData(),
) {
    private var closed = false
    private val live: Boolean get() = !closed && !vault.isLocked

    /** A switch is the vault's own record, which snapshot state does not see. */
    private var version by mutableIntStateOf(0)

    /** Confirmed, and not gone yet: a download of another feature may have to end first. */
    private var going by mutableStateOf<Set<SmartFeature>>(emptySet())
    private var removing: List<SmartFeature> = emptyList()

    var asking by mutableStateOf<IosDownloadAsk?>(null)
        private set
    private var wanted: SmartFeature? = null

    /** The question for [wanted] named mobile data. */
    private var wantedOnMobile = false

    var removeAsking by mutableStateOf<IosRemoveAsk?>(null)
        private set

    /** "113 MB freed", or null. */
    var freed by mutableStateOf<String?>(null)
        private set
    private var freedBytes = 0L

    var problem by mutableStateOf<String?>(null)
        private set

    private val unlisten: () -> Unit = host.addLockListener { close() }

    fun dismissFreed() {
        freed = null
        freedBytes = 0L
    }

    fun dismissProblem() {
        problem = null
    }

    fun watched(): Any? {
        version; going; asking; removeAsking; freed; problem
        for (f in models) seen.of(f)
        host.modelBytesOnPhone
        return null
    }

    private val models: List<SmartFeature> get() = offeredKinds(host).mapNotNull { it.feature }

    private fun rows(ready: Boolean): List<IosDownloadRow> {
        version
        if (!live) return emptyList()
        return models.map { it to seen.of(it) }.filter { it.second.ready == ready }.map { (f, d) -> row(f, d) }
    }

    private fun row(f: SmartFeature, d: ModelDownload): IosDownloadRow {
        val kind = rowKind(f)
        val part = IphoneSmartWords.ofTotal(d)
        fun made(line: String, action: String, title: String, fraction: Float = -1f) =
            IosDownloadRow(kind.key, IphoneSmartWords.featureTitle(kind), kind.symbol, line, fraction, action, title, enabled = f !in going)
        return when (d.state) {
            ModelDownload.State.READY -> made(IphoneSmartWords.size(f), "remove", IphoneSmartWords.REMOVE)
            ModelDownload.State.DOWNLOADING -> made(part, "stop", IphoneSmartWords.STOP, fraction(d.doneBytes, d.totalBytes))
            ModelDownload.State.QUEUED -> made(IphoneSmartWords.WAITING, "stop", IphoneSmartWords.STOP)
            ModelDownload.State.MISSING, ModelDownload.State.FAILED ->
                made(if (seen.noRoom(f)) IphoneSmartWords.NO_ROOM else if (d.doneBytes > 0L) part else IphoneSmartWords.size(f), "download", IphoneSmartWords.ASK_YES)
        }
    }

    private fun fraction(done: Long, total: Long) = if (total <= 0L) 0f else (done.toFloat() / total).coerceIn(0f, 1f)

    /** Under "On This Phone". */
    val here: List<IosDownloadRow> get() = rows(ready = true)

    /** Under "Not Downloaded", also those on their way. */
    val notHere: List<IosDownloadRow> get() = rows(ready = false)

    private val busy: List<ModelDownload> get() = if (live) models.map(seen::of).filter { it.busy } else emptyList()

    /** "253 MB on this phone", or "Downloading". */
    val summaryTitle: String
        get() {
            version
            return if (busy.isEmpty()) IphoneSmartWords.onThisPhone(if (live) seen.bytesHere else 0L) else IphoneSmartWords.DOWNLOADING
        }

    /** "58 GB free", or how far the downloads are together; null when it cannot be told. */
    val summaryLine: String?
        get() {
            version
            if (!live) return null
            val now = busy
            return if (now.isEmpty()) free()?.let(IphoneSmartWords::free) else if (now.all { it.onlyWaits }) IphoneSmartWords.WAITING else IphoneSmartWords.ofTotal(now.sumOf { it.doneBytes }, now.sumOf { it.totalBytes })
        }

    val summaryFraction: Float get() = busy.let { b -> if (b.all { it.onlyWaits }) -1f else fraction(b.sumOf { it.doneBytes }, b.sumOf { it.totalBytes }) }

    /** Asked of the phone again only once the models take another amount of space. */
    private var freeAt: Pair<Long, Long?>? = null

    private fun free(): Long? {
        val bytes = host.modelBytesOnPhone
        freeAt?.takeIf { it.first == bytes }?.let { return it.second }
        return host.freeBytes.also { freeAt = bytes to it }
    }

    val removeAllOffered: Boolean
        get() {
            version
            return live && seen.bytesHere > 0L
        }

    /** A row's button. */
    fun act(key: String) {
        val f = rowKind(key)?.feature ?: return
        if (!live || f in going) return
        val d = seen.of(f)
        when {
            d.ready -> {
                removing = listOf(f)
                removeAsking = IosRemoveAsk(
                    IphoneSmartWords.removeOneTitle(rowKind(f)), IphoneSmartWords.removeOneText(rowKind(f)), IphoneSmartWords.REMOVE_YES, IphoneSmartWords.REMOVE_CANCEL,
                )
            }
            d.busy -> {
                problem = null
                turnOff(listOf(f)) {}
            }
            else -> {
                wanted = f
                asking = IosDownloadAsk(listOf(f), mobile.isOn()).also { wantedOnMobile = it.onMobileData }
            }
        }
    }

    /** The alert went (it may go before its button's action runs): the question is down, its answer still to come. */
    fun dismissAsk() {
        asking = null
        removeAsking = null
    }

    /** Download: the feature turns on and its model comes, as its own switch does. */
    fun answer(yes: Boolean) {
        val f = wanted
        val saidMobile = wantedOnMobile
        wanted = null
        wantedOnMobile = false
        asking = null
        if (!yes || !live || f == null) return
        problem = null
        host.setSmart(vault, f, true) { ok ->
            if (ok) {
                seen.ask(f)
                mobile.starting(listOf(f), saidMobile) { host.downloadModels(f) }
            }
            if (closed) return@setSmart
            version++
            if (!ok) problem = IphoneSmartWords.notChanged(rowKind(f))
        }
    }

    fun askRemoveAll() {
        if (!removeAllOffered) return
        removing = models
        removeAsking = IosRemoveAsk(
            IphoneSmartWords.REMOVE_ASK_TITLE, IphoneSmartWords.removeAskText(seen.bytesHere), IphoneSmartWords.REMOVE_YES, IphoneSmartWords.REMOVE_CANCEL,
        )
    }

    /** Remove: the features that need them turn off, what they found is kept, then the files go. */
    fun answerRemove(yes: Boolean) {
        val gone = removing
        removing = emptyList()
        removeAsking = null
        if (!yes || !live || gone.isEmpty()) return
        val all = gone.size > 1
        val bytes = if (all) seen.bytesHere else ModelList.bytes(gone.single(), ModelPlatform.IOS)
        dismissFreed()
        problem = null
        going = going + gone
        val done = {
            going = going - gone.toSet()
            version++
            if (live && gone.none { seen.of(it).ready }) {
                freedBytes += bytes
                freed = IphoneSmartWords.freed(freedBytes)
            }
        }
        turnOff(gone) {
            if (all) host.removeModels(done) else host.removeModel(gone.single(), done)
        }
    }

    /** One after the other, then [then], also when one could not be kept. A lock ends it; leaving the page does not. */
    private fun turnOff(features: List<SmartFeature>, then: () -> Unit) {
        if (vault.isLocked) return
        val f = features.firstOrNull() ?: return then()
        val rest = features.drop(1)
        seen.stop(f)
        if (!seen.isOn(f)) return turnOff(rest, then)
        host.setSmart(vault, f, false) { ok ->
            version++
            if (!ok && !closed) problem = IphoneSmartWords.notChanged(rowKind(f))
            turnOff(rest, then)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        asking = null
        removeAsking = null
        freed = null
        problem = null
    }
}

// ---- Where they show ----

class IosPlaceRow internal constructor(val key: String, val title: String, val line: String, val on: Boolean)

class IosPlaceGroup internal constructor(val title: String, val rows: List<IosPlaceRow>)

/** "Where They Show": People and Categories in the albums row and before a search is typed, for this area alone. */
class IosSmartPlaces internal constructor(private val host: AppHost, private val vault: UnlockedVaultV2) {
    private var closed = false
    private val live: Boolean get() = !closed && !vault.isLocked
    private var shown by mutableStateOf(if (vault.isLocked) emptySet() else vault.smartPlaces)

    var problem by mutableStateOf<String?>(null)
        private set

    fun dismissProblem() {
        problem = null
    }

    fun watched(): Any? {
        shown; problem
        return null
    }

    /** "Photos and search", "Photos only", "Search only" or "Hidden". */
    val summary: String get() = IphoneSmartWords.whereLine(shown)

    val groups: List<IosPlaceGroup>
        get() = listOfNotNull(
            IosPlaceGroup(
                IphoneSmartWords.PEOPLE,
                listOf(row(SmartPlace.PEOPLE_IN_PHOTOS, IphoneSmartWords.IN_PHOTOS, IphoneSmartWords.PEOPLE_IN_ROW), row(SmartPlace.PEOPLE_IN_SEARCH, IphoneSmartWords.IN_SEARCH, IphoneSmartWords.PEOPLE_IN_SEARCH)),
            ).takeIf { host.facesAvailable },
            IosPlaceGroup(
                IphoneSmartWords.CATEGORIES,
                listOf(row(SmartPlace.CATEGORIES_IN_PHOTOS, IphoneSmartWords.IN_PHOTOS, IphoneSmartWords.CATEGORIES_IN_ROW), row(SmartPlace.CATEGORIES_IN_SEARCH, IphoneSmartWords.IN_SEARCH, IphoneSmartWords.CATEGORIES_IN_SEARCH)),
            ).takeIf { host.photoSearchAvailable },
        )

    private fun row(place: SmartPlace, title: String, line: String) = IosPlaceRow(place.name, title, line, place in shown)

    fun change(key: String, on: Boolean) {
        val place = SmartPlace.entries.firstOrNull { it.name == key } ?: return
        if (!live) return
        problem = null
        host.setSmartPlace(vault, place, on) { ok ->
            if (!live) return@setSmartPlace
            if (ok) shown = if (on) shown + place else shown - place else problem = IphoneSmartWords.PLACES_NOT_CHANGED
        }
    }

    fun close() {
        closed = true
    }
}

// ---- Delete what was found ----

/** What one feature has saved in this area, also while it is off. */
class IosFoundRow internal constructor(
    val key: String,
    val title: String,
    val symbol: String,
    val count: Int,
    /** "Off · 1,234 already read" while it is off, else "1,234 already read". */
    val line: String,
)

/** "Delete What Was Found": takes out what one feature saved in this area and turns it off. The photos stay, and so does its model. */
class IosSmartFound internal constructor(private val host: AppHost, private val vault: UnlockedVaultV2, private val seen: SeenDownloads) {
    private var closed = false
    private val live: Boolean get() = !closed && !vault.isLocked

    /** How many items each kind has a result for, counts only; null until counted. */
    private var saved by mutableStateOf<Map<Long, Int>?>(null)

    /** The feature the question is about. */
    private var about: SmartRowKind? = null

    var asking by mutableStateOf<IosRemoveAsk?>(null)
        private set

    var deleting by mutableStateOf(false)
        private set

    var problem by mutableStateOf<String?>(null)
        private set

    private val unlisten: () -> Unit = host.addLockListener { close() }

    /** Photos are being read now: the page counts again ([refresh]) when this changes. */
    val reading: Boolean get() = live && host.smartReading

    init {
        refresh()
    }

    fun watched(): Any? {
        saved; asking; deleting; problem; reading
        return null
    }

    fun dismissProblem() {
        problem = null
    }

    /** Counted again: as the page opens, after a switch, and as reading begins or ends ([reading]). */
    fun refresh() {
        if (live) host.smartSaved(vault) { if (live) saved = it }
    }

    /** Each feature with something saved, on or off. */
    val rows: List<IosFoundRow>
        get() = if (!live) emptyList() else offeredKinds(host).mapNotNull { kind ->
            val n = saved?.get(kind.shard) ?: 0
            if (n == 0) return@mapNotNull null
            IosFoundRow(kind.key, IphoneSmartWords.featureTitle(kind), kind.symbol, n, if (isOn(kind)) IphoneSmartWords.saved(n) else IphoneSmartWords.offSaved(n))
        }

    /** Counted, and nothing is saved. */
    val nothing: Boolean get() = live && saved != null && rows.isEmpty()

    private fun isOn(kind: SmartRowKind) = kind.feature?.let(seen::isOn) ?: vault.coloursOn

    fun ask(key: String) {
        val kind = rowKind(key)?.takeIf { it in offeredKinds(host) } ?: return
        if (!live || deleting || (saved?.get(kind.shard) ?: 0) == 0) return
        about = kind
        asking = IosRemoveAsk(IphoneSmartWords.DELETE_FOUND_TITLE, IphoneSmartWords.deleteFoundText(kind), IphoneSmartWords.DELETE_FOUND_YES, IphoneSmartWords.CANCEL)
    }

    /** The alert went (it may go before its button's action runs): the question is down, its answer still to come. */
    fun dismissAsk() {
        asking = null
    }

    fun answer(yes: Boolean) {
        val kind = about
        about = null
        asking = null
        if (!yes || !live || deleting || kind == null) return
        problem = null
        deleting = true
        host.deleteSmartResults(vault, kind.shard) { ok ->
            deleting = false
            if (ok) kind.feature?.let(seen::stop)
            if (!live) return@deleteSmartResults
            if (ok) refresh() else problem = IphoneSmartWords.FOUND_NOT_DELETED
        }
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        saved = null
        about = null
        asking = null
        problem = null
    }
}
