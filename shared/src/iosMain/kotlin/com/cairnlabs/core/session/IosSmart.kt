package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.bridge.SwiftWatch
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.coloursOn
import com.cairnlabs.core.engine.v2.facesOn
import com.cairnlabs.core.engine.v2.photoSearchOn
import com.cairnlabs.core.engine.v2.smartCategories
import com.cairnlabs.core.engine.v2.smartPeople
import com.cairnlabs.core.engine.v2.smartPlaces
import com.cairnlabs.core.engine.v2.speechOn
import com.cairnlabs.core.find.ItemSearch
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartCategories
import com.cairnlabs.core.format.v2.SmartCategory
import com.cairnlabs.core.format.v2.SmartPeople
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.gallery.HiddenAsk
import com.cairnlabs.core.gallery.OpenAlbum
import com.cairnlabs.core.gallery.PeoplePageNames
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.SmartFeature
import com.cairnlabs.core.smart.SmartProgress
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.smart.speech.TranscriptText
import com.cairnlabs.core.smart.speech.transcriptTime
import com.cairnlabs.core.smart.text.PdfShownText
import com.cairnlabs.core.ui.CategoryChange
import com.cairnlabs.core.ui.IphoneSmartWords
import com.cairnlabs.core.ui.ReadNow
import com.cairnlabs.core.ui.SmartText
import com.cairnlabs.core.ui.VaultPoint
import com.cairnlabs.core.ui.VaultTab
import platform.UIKit.UIImage
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

/*
 * Smart features on iPhone (2026-12-25): what the SwiftUI pages need from Kotlin, on the host's own calls for it
 * (`IosAppHost`, "Smart features" section): Vault > Smart Search with its switches and progress, its introduction,
 * Read Now, Categories, People, Show Text for a PDF or a recording, and Smart search in the tabs. As Android's
 * `VaultApp` and its Compose pages (`ui/SmartScreens.kt`, `ui/PeopleScreens.kt`, `ui/PdfTextScreens.kt`,
 * `ui/TranscriptScreens.kt`). Every model call runs off the main thread on the host's queues and answers on the main
 * thread; an answer that comes after a lock is dropped. Swift keeps none of it: it draws what is read here, and the text
 * of a PDF or a recording lives in [IosShownText] only while its page is open. Main thread.
 */

/** One feature's switch on Smart Search: its name, its line (how far it is, then how it works), and its progress. */
class IosSmartFeature internal constructor(
    /** "photos", "faces", "colours" or "speech", for [IosSmart.change]. */
    val key: String,
    val title: String,
    val detail: String,
    /** Its SF Symbol. */
    val symbol: String,
    val on: Boolean,
    /** How far reading is, 0 to 1, while it is on and not done; -1 for no bar. */
    val fraction: Float,
    /** While it is on and its model is not ready: what the download is doing ("Downloading: 43 of 113 MB. …"); else null. */
    val downloadLine: String?,
    /** How far the download is, 0 to 1; -1 for no bar. */
    val downloadFraction: Float,
    /** "Try Again" under a failed download; else null. */
    val downloadButton: String?,
)

/**
 * One feature's line on Read Now: its name, "12 of 40" or "All 40 photos", its bar, and [note] under it while its model
 * would not load in this unlock ("Could not start. …", approved texts, 2026-12-25), else null.
 */
class IosReadNowLine internal constructor(val key: String, val title: String, val value: String, val fraction: Float, val note: String?)

/**
 * Vault > Smart Search, its introduction and Read Now, on one open vault. Made by [IosVaultTab.openSmart]; Swift
 * closes it when its page goes. Categories and People are [IosVaultTab.openCategories] and [IosVaultTab.openPeople].
 */
class IosSmart internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2) {
    private var closed = false
    private val live: Boolean get() = !closed && !vault.isLocked

    /** What this area may know of the downloads, and stop: never what another one left on the phone ([SeenDownloads]). */
    private val seen = seenDownloads(host, vault)

    /** Bumped after a switch changed the area's own record, which snapshot state does not see. */
    private var version by mutableIntStateOf(0)

    /** The switch whose change could not be kept, said once; null otherwise. */
    var problem by mutableStateOf<String?>(null)
        private set

    fun dismissProblem() {
        problem = null
    }

    /**
     * Stop after two crashes: Smart features are off until the owner turns them on again. Never said in a decoy: the
     * marker is the install's, and would show that another area read with them ([IosAppHost.smartInstallShown]).
     */
    var stopped by mutableStateOf(stoppedHere())
        private set

    private fun stoppedHere() = host.smartInstallShown(vault) && host.smartStoppedAfterCrashes()

    fun watched(): Any? {
        version; problem; stopped; readNowShown; asking; removeAsking
        host.coloursProgress; host.photoSearchProgress; host.facesProgress; host.speechProgress; host.smartPause; host.smartReading
        for (f in IphoneSmartWords.DOWNLOADED) seen.of(f)
        host.modelBytesOnPhone
        return null
    }

    fun refresh() {
        if (!live) return
        stopped = stoppedHere()
        version++
    }

    private inline fun <T> shown(gone: T, read: () -> T): T {
        version
        return if (live) read() else gone
    }

    // ---- The page ----

    /** A feature is on: Smart Search opens on its page, not on the introduction. */
    val anyOn: Boolean get() = shown(false) { com.cairnlabs.core.anySmartOn(host, vault) }

    /** Why reading waits now ("Paused while your phone cools down."), or null. */
    val pauseLine: String? get() = IphoneSmartWords.pauseLine(host.smartPause)

    /** Read Now is offered while a feature that is on still has photos or recordings to read. */
    val readNowOffered: Boolean get() = shown(false) { IosReadNow.pending(seen.features()) }

    /** Photo search is in this build: Categories is offered under it. */
    val categoriesOffered: Boolean get() = host.photoSearchAvailable

    /** Face grouping is in this build: People is offered under it. */
    val peopleOffered: Boolean get() = host.facesAvailable

    /** Text reading has no model on iPhone yet, so it has no switch here (it reads false until one is approved). */
    val textReadingAvailable: Boolean get() = host.textReadingAvailable

    /** The switches, in Android's order: photo search, faces, colours, speech; only those this build has. */
    val features: List<IosSmartFeature>
        get() = shown(emptyList()) {
            buildList {
                if (host.photoSearchAvailable) add(feature("photos", IphoneSmartWords.PHOTO_SEARCH, "magnifyingglass", vault.photoSearchOn, host.photoSearchProgress, IphoneSmartWords.PHOTO_SEARCH_HOW, "Reading"))
                if (host.facesAvailable) add(feature("faces", IphoneSmartWords.FACES, "person.crop.circle", vault.facesOn, host.facesProgress, IphoneSmartWords.FACES_HOW, "Looking for faces"))
                if (host.coloursAvailable) add(feature("colours", IphoneSmartWords.COLOURS, "paintpalette", vault.coloursOn, host.coloursProgress, IphoneSmartWords.COLOURS_HOW, "Looking at colours"))
                if (host.speechAvailable) add(feature("speech", IphoneSmartWords.SPEECH, "mic.fill", vault.speechOn, host.speechProgress, IphoneSmartWords.SPEECH_HOW, "Turning speech into text", recordings = true))
            }
        }

    private fun feature(key: String, title: String, symbol: String, on: Boolean, p: SmartProgress?, how: String, verb: String, recordings: Boolean = false): IosSmartFeature {
        val d = featureOf(key)?.let(seen::of)
        val line = if (on && d != null) IphoneSmartWords.downloadLine(d, noRoom = featureOf(key)?.let(seen::noRoom) == true) else null
        val bar = if (line == null || d == null || d.totalBytes <= 0 || d.onlyWaits || !(d.busy || d.doneBytes > 0)) -1f
            else (d.doneBytes.toFloat() / d.totalBytes).coerceIn(0f, 1f)
        return IosSmartFeature(
            key, title, IphoneSmartWords.detail(on, p, how, verb, recordings), symbol, on,
            // Reading has not started while its model downloads: the download's bar only.
            if (line != null) -1f else fraction(on, p),
            line, bar, if (on && d != null) IphoneSmartWords.downloadButton(d) else null,
        )
    }

    /** No bar once nothing is left to read in this unlock (those that could not be read, or are not here, do not count). */
    private fun fraction(on: Boolean, p: SmartProgress?): Float =
        if (!on || p == null || p.total == 0 || p.left == 0) -1f else p.done.toFloat() / p.total

    /**
     * A switch: saved on the vault's worker; one that could not be kept stays as it was and says so. Turned on, a
     * feature whose model is not here starts its download once the switch is kept (the owner saw its size: [toggle]);
     * turned off, its download stops (what came stays for next time), and what it found is kept but not shown. A decoy
     * stops only a download it asked for itself.
     */
    fun change(key: String, on: Boolean) = change(key, on, saidMobile = false)

    /** [saidMobile]: its question named mobile data and was answered with Download. */
    private fun change(key: String, on: Boolean, saidMobile: Boolean) {
        if (!live) return
        problem = null
        val model = featureOf(key)?.takeIf { on || seen.mayStop(it) }
        if (!on && model != null) host.cancelModelDownload(model)
        val done: (Boolean) -> Unit = { ok ->
            if (ok && on && model != null) seen.ask(model)
            host.mobileData.starting(listOfNotNull(model), saidMobile) {
                if (ok && on && model != null) host.downloadModels(model)
            }
            if (!closed) {
                version++
                if (!ok) problem = when (key) {
                    "photos" -> IphoneSmartWords.PHOTO_SEARCH_NOT_CHANGED
                    "faces" -> IphoneSmartWords.FACES_NOT_CHANGED
                    "colours" -> IphoneSmartWords.COLOURS_NOT_CHANGED
                    else -> IphoneSmartWords.SPEECH_NOT_CHANGED
                }
            }
        }
        when (key) {
            "photos" -> if (host.photoSearchAvailable) host.setPhotoSearch(vault, on, done)
            "faces" -> if (host.facesAvailable) host.setFaces(vault, on, done)
            "colours" -> if (host.coloursAvailable) host.setColours(vault, on, done)
            "speech" -> if (host.speechAvailable) host.setSpeech(vault, on, done)
        }
    }

    // ---- Model downloads (Owner 2026-12-25: each is downloaded once, after its size is shown) ----

    private fun featureOf(key: String): SmartFeature? = when (key) {
        "photos" -> SmartFeature.PHOTO_SEARCH
        "faces" -> SmartFeature.FACES
        "speech" -> SmartFeature.SPEECH
        else -> null
    }

    private fun ask(features: List<SmartFeature>) = IosDownloadAsk(features, host.mobileData.isOn())

    /** The question shown now before a download, or null. Its yes turns the feature on and starts the download. */
    var asking by mutableStateOf<IosDownloadAsk?>(null)
        private set
    private var onYes: (() -> Unit)? = null

    /** The alert went (it may go before its button's action runs): the question is down, its answer still to come. */
    fun dismissAsk() {
        asking = null
    }

    /** The question was answered: Download turns on what it asked about; Not Now leaves everything as it was. */
    fun answer(yes: Boolean) {
        val then = onYes
        asking = null
        onYes = null
        if (yes && live) then?.invoke()
    }

    /**
     * A switch tapped: turned on, a feature whose model is not on this phone yet asks first, with its size and that it is
     * one time ([asking]); otherwise it changes at once.
     */
    fun toggle(key: String, on: Boolean) {
        if (!live) return
        val model = featureOf(key)
        if (on && model != null && !host.modelReadyFor(vault, model)) {
            asking = ask(listOf(model)).also { q -> onYes = { change(key, true, q.onMobileData) } }
        } else {
            change(key, on)
        }
    }

    /** The features "Turn On Smart Search" would download: asked once, with their total size. */
    private val downloadsForAll: List<SmartFeature>
        get() = IphoneSmartWords.DOWNLOADED.filter { !host.modelReadyFor(vault, it) }

    /**
     * "Turn On Smart Search" on the introduction: true when it turned them on at once (nothing to download); false when
     * it asks first ([asking]), and its Download turns them on.
     */
    fun turnOnAllOrAsk(): Boolean {
        if (!live) return false
        val needed = downloadsForAll
        if (needed.isEmpty()) {
            turnOnAll()
            return true
        }
        asking = ask(needed).also { q -> onYes = { turnOnAll(q.onMobileData) } }
        return false
    }

    /** Download or Try Again under a feature: its row shows the size, so a press is the owner's yes. On mobile data it asks first. */
    fun download(key: String) {
        if (!live) return
        val f = featureOf(key) ?: return
        pressed(listOf(f)) {
            seen.ask(f)
            host.downloadModels(f)
        }
    }

    private fun pressed(features: List<SmartFeature>, start: () -> Unit) = host.mobileData.pressed(
        features,
        question = { ask(features) },
        ask = { q, yes ->
            onYes = yes
            asking = q
        },
        start,
    )

    /** Features that are on in this vault (turned on by a backup or another phone) whose download has not started here. */
    private val needed: List<SmartFeature>
        get() = buildList {
            if (vault.photoSearchOn) add(SmartFeature.PHOTO_SEARCH)
            if (vault.facesOn) add(SmartFeature.FACES)
            if (vault.speechOn) add(SmartFeature.SPEECH)
        }.filter { seen.of(it).state == ModelDownload.State.MISSING }

    /** "Downloads needed: photo search (113 MB). …", or null. */
    val neededNotice: String? get() = shown(null) { needed.takeIf { it.isNotEmpty() }?.let(IphoneSmartWords::neededNotice) }

    /** The notice's button with what is still to come: "Download 113 MB". */
    val neededButton: String?
        get() = shown(null) {
            val list = needed
            if (list.isEmpty()) null else IphoneSmartWords.neededButton(list.sumOf { f -> seen.of(f).let { it.totalBytes - it.doneBytes } })
        }

    /** The notice's button: the size is on it, so a press is the owner's yes. On mobile data it asks first. */
    fun downloadNeeded() {
        if (!live) return
        val list = needed
        pressed(list) {
            list.forEach(seen::ask)
            list.forEach(host::downloadModels)
        }
    }

    /**
     * "Remove Downloaded Models" is offered while some are on this phone, never in a decoy: neither the row nor the size
     * on the phone shows there ([IosAppHost.smartInstallShown]).
     */
    val removeOffered: Boolean get() = shown(false) { host.smartInstallShown(vault) && host.modelBytesOnPhone > 0L }
    val removeDetail: String get() = IphoneSmartWords.removeDetail(host.modelBytesOnPhone)

    /** Its question is up. */
    var removeAsking by mutableStateOf(false)
        private set
    val removeAskText: String get() = IphoneSmartWords.removeAskText(host.modelBytesOnPhone)

    fun askRemove() {
        if (live && host.smartInstallShown(vault)) removeAsking = true
    }

    /**
     * Its question answered. Remove: each feature that uses a model turns off as its own switch would (what it found is
     * kept), then every model file goes, as Android's.
     */
    fun answerRemove(yes: Boolean) {
        removeAsking = false
        if (!yes || !live || !host.smartInstallShown(vault)) return
        IphoneSmartWords.DOWNLOADED.forEach(host::cancelModelDownload)
        if (vault.photoSearchOn) change("photos", false)
        if (vault.facesOn) change("faces", false)
        if (vault.speechOn) change("speech", false)
        host.removeModels { if (!closed) version++ }
    }

    /** Every feature this build has (after the question, when a model is downloaded). */
    fun turnOnAll() = turnOnAll(saidMobile = false)

    private fun turnOnAll(saidMobile: Boolean) {
        if (!live) return
        // As Android's `turnOnSmart`: every feature this build has; each switch answers on its own.
        for (key in listOf("photos", "faces", "colours", "speech")) change(key, true, saidMobile)
    }

    /** After two crashes: on again, and reading starts again. */
    fun restart() {
        if (!live) return
        host.restartSmartFeatures()
        stopped = false
        host.startSmartIndex(vault)
    }

    val introPoints: List<VaultPoint> get() = IphoneSmartWords.INTRO_POINTS

    // ---- Read Now ----

    /**
     * Read Now is on screen; while it is and something is really being read or downloaded ([ReadNow.holds]), the screen
     * stays on and auto-lock waits.
     */
    private var readNowShown by mutableStateOf(false)
    private var readNowWatch: SwiftWatch? = null

    /** Each feature that is on, in the order they read; one whose model is not here shows its download instead. */
    val readNowLines: List<IosReadNowLine>
        get() = shown(emptyList()) {
            seen.features().map { f ->
                val p = f.progress
                val d = f.download?.takeIf { !it.ready }
                val recordings = p?.kind == SmartShard.KIND_TRANSCRIPTS
                IosReadNowLine(
                    key = f.name,
                    title = IphoneSmartWords.featureTitle(f.name),
                    value = if (d != null) (if (seen.noRoomNamed(f.name)) IphoneSmartWords.NO_ROOM else IphoneSmartWords.downloadShort(d)) else IphoneSmartWords.readValue(p, recordings),
                    fraction = when {
                        // It waits: no bar.
                        d != null && d.onlyWaits -> -1f
                        d != null -> if (d.totalBytes <= 0L) 0f else (d.doneBytes.toFloat() / d.totalBytes).coerceIn(0f, 1f)
                        p == null || p.total == 0 -> 0f
                        else -> (p.done.toFloat() / p.total).coerceIn(0f, 1f)
                    },
                    note = if (IosReadNow.notStarted(f)) SmartText.NOT_STARTED else null,
                )
            }
        }

    /** Everything that is on has been read, as Android's ([IosReadNow.allRead]): a model still downloading is not done. */
    val readNowDone: Boolean get() = shown(false) { IosReadNow.allRead(seen.features()) }

    /**
     * "All done…", why reading waits (in the iPhone's words), why it stopped, or that it finished although some could not
     * be read; null while it reads. As Android's [IosReadNow.line].
     */
    val readNowLine: String?
        get() = shown(null) {
            val features = seen.features()
            val pause = host.smartPause
            if (pause != null && !IosReadNow.allRead(features)) IphoneSmartWords.pauseLine(pause)
            else IosReadNow.line(features, host.smartReading, pause)
        }

    /**
     * Whether Read Now holds the screen on and auto-lock off now: only while a model of a feature that is on is
     * downloading, or the loop really reads ([IosAppHost.smartReading]), and nothing pauses it (reviews 9.8 and F3,
     * 2026-12-25, the shared [ReadNow.holds]). Not because some are merely "not done": a failed or missing download, results
     * that could not be saved, a model that would not load, and photos that could not be read all let go. Nor for a
     * download this area is not told of, which would keep the screen on for no reason that shows.
     */
    private fun readNowHolds(): Boolean =
        readNowShown && live && ReadNow.holds(seen.features(), host.smartReading, host.smartPause) && ReadNow.holds(com.cairnlabs.core.smartFeatures(host), host.smartReading, host.smartPause)

    /**
     * Read Now came on screen or went. While it is on screen the host keeps the screen on and holds auto-lock only while
     * [readNowHolds], as Android's `ReadNowPage`, and asks again at every change, so the hold comes back when reading
     * does. A lock lets go of both inside the lock (`IosAppHost.setReadNow`).
     */
    fun setReadNowShown(on: Boolean) {
        if (on && !live) return
        if (on == readNowShown) return
        readNowShown = on
        readNowWatch?.close()
        readNowWatch = null
        if (on) {
            readNowWatch = SwiftWatch(read = { readNowHolds() }, changed = { applyReadNow() })
            applyReadNow()
        } else {
            host.setReadNow(false)
        }
    }

    private fun applyReadNow() {
        host.setReadNow(readNowHolds())
    }

    // ---- The pages under it (2026-12-29; each closed by its page) ----

    /** "Photos and search", "Photos only", "Search only" or "Hidden", for Where They Show; null when there is nothing to show. */
    val placesLine: String? get() = shown(null) { if (host.photoSearchAvailable || host.facesAvailable) IphoneSmartWords.whereLine(vault.smartPlaces) else null }

    /** "253 MB on this phone", as this area may know it, for Downloads; null for none. */
    val downloadsLine: String? get() = shown(null) { seen.bytesHere.takeIf { it > 0L }?.let(IphoneSmartWords::onThisPhone) }

    /** Downloads: each model, its size, Download, Stop and Remove. */
    fun openDownloads(): IosDownloads? = if (live) IosDownloads(host, vault, seen, host.mobileData) else null

    /** Where They Show: People and Categories in the albums row and in search. */
    fun openPlaces(): IosSmartPlaces? = if (live) IosSmartPlaces(host, vault) else null

    /** Delete What Was Found, with how much each feature has saved. */
    fun openFound(): IosSmartFound? = if (live) IosSmartFound(host, vault, seen) else null

    fun close() {
        if (closed) return
        setReadNowShown(false)
        closed = true
    }
}

/** The open vault's one [SeenDownloads]: in a decoy, as [IosAppHost.smartInstallShown] knows one. */
internal fun seenDownloads(host: IosAppHost, vault: UnlockedVaultV2): SeenDownloads =
    SeenDownloads.of(host, vault, full = { host.modelNoRoom(it) }) { !host.smartInstallShown(vault) }

/** Where leaving a person's or a category's album in Photos goes: the tab it was opened from, which kept its page; from Photos, nowhere else. */
private fun IosAppHost.backFromSmartAlbum(): (() -> Unit)? {
    val from = nav.home.tab
    return if (from == VaultTab.PHOTOS) null else ({ nav.home.openTab(from) })
}

// ---- Categories ----

/** One category: its name, how many photos it holds ("Sorting…" while worked out), and whether a tap shows them. */
class IosCategoryRow internal constructor(val name: String, val detail: String?, val opens: Boolean)

/**
 * The Categories album (§27.8): each category with its photos, worked out from photo search's saved results again every
 * 50 photos read and once reading ends; a tap shows them in Photos. Added, removed and reset as Android's.
 */
class IosCategories internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2) {
    private var closed = false
    private val live: Boolean get() = !closed && !vault.isLocked

    private var list by mutableStateOf(vault.smartCategories)
    private var found by mutableStateOf<Map<String, List<ObjectId>>?>(null)

    /** Read again with [found]. */
    private var videos: Set<ObjectId> = emptySet()

    /** The last removal or reset, for its Undo; any other change ends it. */
    private var change by mutableStateOf<CategoryChange?>(null)

    /** A lock lets go of the names and the photos' ids at once, before the page has gone. */
    private val unlisten: () -> Unit = host.addLockListener { close() }
    var photoSearchOn by mutableStateOf(vault.photoSearchOn)
        private set

    var notSaved by mutableStateOf(false)
        private set

    /** Photo search could not be turned on from here. */
    var turnOnFailed by mutableStateOf(false)
        private set

    fun dismissNotSaved() {
        notSaved = false
        turnOnFailed = false
    }

    private var asked = 0

    /** Worked out again every 50 photos read and once reading ends, not at every photo. */
    private val step: Int?
        get() = host.photoSearchProgress?.let { if (it.done >= it.total) -1 else it.done / 50 }

    /** What [sort] last worked from: the watch also fires at every photo read, and only a new step counts. */
    private var sortedFor: Triple<Int?, List<SmartCategory>, Boolean>? = null

    private val watch = SwiftWatch(read = { step; list; photoSearchOn }, changed = { sort() })

    init {
        sort()
    }

    private fun sort() {
        val now = Triple(step, list, photoSearchOn)
        if (now == sortedFor) return
        sortedFor = now
        if (!live || !photoSearchOn) return
        val mine = ++asked
        host.categorize(vault, list) { out ->
            if (mine != asked || !live) return@categorize
            videos = videosOf(vault)
            found = out?.associate { (c, ids) -> c.name to ids }
        }
    }

    fun watched(): Any? {
        list; found; photoSearchOn; notSaved; turnOnFailed; asking; change
        return null
    }

    val rows: List<IosCategoryRow>
        get() = list.map { c ->
            val photos = found?.get(c.name)
            IosCategoryRow(
                name = c.name,
                detail = when {
                    !photoSearchOn -> null
                    photos == null -> IphoneSmartWords.SORTING
                    photos.isEmpty() -> IphoneSmartWords.NONE_YET
                    else -> photosText(photos, videos)
                },
                opens = photoSearchOn && !photos.isNullOrEmpty(),
            )
        }

    val suggestions: List<String>
        get() = SmartCategories.SUGGESTIONS.filter { s -> list.none { it.name.equals(s.name, ignoreCase = true) } }.map { it.name }

    val full: Boolean get() = list.size >= SmartCategories.MAX
    val maxName: Int get() = SmartCategories.MAX_NAME
    val peopleOffered: Boolean get() = host.facesAvailable

    /** [words]: what the undo bar says, for a change that can be taken back. */
    private fun save(next: List<SmartCategory>, words: String? = null) {
        if (!live) return
        val before = list
        list = next
        change = words?.let { CategoryChange(it, before) }
        host.setSmartCategories(vault, next) { ok ->
            if (!ok && !closed) {
                list = before
                change = null
                notSaved = true
            }
        }
    }

    /** "Dogs removed" or "Starting set is back", or null. */
    val undoText: String? get() = change?.words

    /** The list as it was, with the photos put into or taken out of a category by hand. */
    fun undo() {
        change?.let { save(it.before) }
    }

    fun dismissUndo() {
        change = null
    }

    /** A category of one's own, or a suggestion. */
    fun add(name: String) {
        val trimmed = name.replace('\n', ' ').trim().take(SmartCategories.MAX_NAME)
        if (trimmed.isEmpty() || full || list.any { it.name.equals(trimmed, ignoreCase = true) }) return
        val suggested = SmartCategories.SUGGESTIONS.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        save(list + (suggested ?: SmartCategory(trimmed)))
    }

    fun remove(name: String) = save(list.filterNot { it.name == name }, SmartText.removed(name))

    fun reset() = save(SmartCategories.DEFAULTS, SmartText.WAS_RESET)

    /** Shows the category in Photos as an album of its own; leaving it comes back here. */
    fun open(name: String) {
        if (!live) return
        val ids = found?.get(name)?.takeIf { it.isNotEmpty() } ?: return
        host.openSmartAlbum(OpenAlbum.Category(name, ids.toSet()), host.backFromSmartAlbum())
    }

    /** The question before photo search downloads its model (its size, once), or null. */
    var asking by mutableStateOf<IosDownloadAsk?>(null)
        private set

    /** The last question named mobile data. Kept past [asking]: the alert may go before its Download is run. */
    private var askedOnMobile = false

    /** "Turn on photo search" while it is off: asks first while its model is not on this phone. */
    fun turnOnPhotoSearch() {
        if (!live || photoSearchOn) return
        val f = listOf(SmartFeature.PHOTO_SEARCH)
        if (!host.modelReadyFor(vault, f[0])) {
            asking = IosDownloadAsk(f, host.mobileData.isOn()).also { askedOnMobile = it.onMobileData }
            return
        }
        turnOnNow()
    }

    /** The question answered: Download turns photo search on, and its model downloads once the switch is kept. */
    fun answer(yes: Boolean) {
        asking = null
        if (yes && live && !photoSearchOn) turnOnNow(askedOnMobile)
    }

    private fun turnOnNow(saidMobile: Boolean = false) {
        turnOnFailed = false
        host.setPhotoSearch(vault, true) { ok ->
            if (ok) {
                seenDownloads(host, vault).ask(SmartFeature.PHOTO_SEARCH)
                host.mobileData.starting(listOf(SmartFeature.PHOTO_SEARCH), saidMobile) { host.downloadModels(SmartFeature.PHOTO_SEARCH) }
            }
            if (closed) return@setPhotoSearch
            if (ok) photoSearchOn = true else turnOnFailed = true
        }
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        watch.close()
        list = emptyList()
        found = null
        videos = emptySet()
        sortedFor = null
        change = null
    }
}

// ---- People ----

/** One person on the People page: their name or none, how many photos, and what VoiceOver says. */
class IosPersonTile internal constructor(
    val key: String,
    /** Null: "Add a Name". */
    val name: String?,
    val photosText: String,
    val hidden: Boolean,
    val spoken: String,
)

/**
 * The People page (§27.9): the people worked out from the saved faces, grouped again when the page opens and once
 * reading ends, never while reading goes on (they share the smart queue); names and hides on the last groups. Face
 * pictures are cut in memory and erased when let go of and at the lock (`IosAppHost.swiftFaceCrop`).
 */
class IosPeople internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2) {
    private var closed = false
    private val live: Boolean get() = !closed && !vault.isLocked

    var on by mutableStateOf(vault.facesOn)
        private set

    /** Everyone, by the key Swift has for them, in the page's order; null while they are being worked out. */
    private var shown by mutableStateOf<Map<String, PersonShown>?>(null)
    private var opened = false
    private var asked = 0

    /** Read again with [shown]. */
    private var videos: Set<ObjectId> = emptySet()

    /** Whose name sheet is up; a regroup meanwhile changes nothing for it. */
    private val named = PersonNamed()

    /** A name is to be given to them, before the sheet opens. */
    fun startNaming(key: String) = named.start(key, shown)

    /** A lock lets go of the names, the photos' ids and the faces at once, before the page has gone. */
    private val unlisten: () -> Unit = host.addLockListener { close() }

    /** Names given here: the question about someone hidden, and the message with its Undo. An answer after [close] says nothing. */
    private val names = PeoplePageNames(
        rename = { p, name, onDone -> host.renamePerson(vault, p, name) { if (live) onDone(it) } },
        agree = { ask, onDone -> host.agreeToJoin(vault, ask) { if (live) onDone(it) } },
        takeBack = { undo, onDone -> host.undoCorrection(vault, undo) { if (live) onDone(it) } },
        peopleKept = { vault.smartPeople.size },
        changed = ::load,
    )

    /** What could not be done, other than a name. */
    private var failed by mutableStateOf<String?>(null)

    /** The name sheet is up or still leaving: a question or a failure waits for it, since iOS shows one thing at a time. */
    private var naming by mutableStateOf(false)

    fun nameSheet(up: Boolean) {
        naming = up
        if (!up) named.done()
    }

    val notSaved: String? get() = if (naming) null else failed ?: names.problem

    fun dismissNotSaved() {
        failed = null
        names.problem = null
    }

    /** Asked before someone hidden is joined and shown again; nothing is changed without its yes. */
    val hiddenAsk: IosHiddenAsk? get() = if (naming || !live) null else names.asking?.takeIf { it !== down }?.let { IosHiddenAsk(it.question) }

    /** The question whose alert has gone, while its answer is still to come (it may go before its button's action runs). */
    private var down by mutableStateOf<HiddenAsk?>(null)

    fun dismissHidden() {
        down = names.asking
    }

    fun answerHidden(yes: Boolean) = if (yes && live) names.agree() else names.cancel()

    /** "Renamed to Nina", "Joined with Nina" or "Marked as Nina", or null. */
    val undoText: String? get() = names.notice?.text

    fun undo() {
        if (live) names.undo()
    }

    fun dismissUndo() = names.end()

    /** Faces are still being looked for. */
    val reading: Boolean get() = host.facesProgress?.let { it.running && it.done < it.total } == true

    /** What the watch last saw: it also fires at every photo read, and only a change of these counts. */
    private var seen: Pair<Boolean, Boolean>? = null

    private val watch = SwiftWatch(read = { reading; on }, changed = {
        val now = reading to on
        if (now != seen) {
            seen = now
            load()
        }
    })

    init {
        seen = reading to on
        load()
    }

    /** Grouped again when the page opens and when reading ends; a name or a hide meanwhile uses the last groups. */
    private fun load() {
        if (!live || !on) return
        val fresh = !opened || !reading
        opened = true
        val mine = ++asked
        host.people(vault, fresh) { out ->
            if (mine != asked || !live) return@people
            videos = videosOf(vault)
            shown = keyedPeople(out ?: emptyList())
        }
    }

    fun watched(): Any? {
        on; shown; failed; naming; names.problem; names.asking; down; names.notice; reading; asking
        return null
    }

    val loading: Boolean get() = on && shown == null

    private fun tile(key: String, p: PersonShown): IosPersonTile {
        val photos = photosText(p.photos, videos)
        return IosPersonTile(key, p.name, photos, p.hidden, "${p.name ?: IphoneSmartWords.UNNAMED}, $photos")
    }

    private fun tiles(hidden: Boolean) = shown.orEmpty().filter { it.value.hidden == hidden }.map { (key, p) -> tile(key, p) }
    val people: List<IosPersonTile> get() = tiles(hidden = false)
    val hiddenPeople: List<IosPersonTile> get() = tiles(hidden = true)

    /** "No people yet…" when nobody shows, or null. */
    val emptyLine: String? get() = if (on && shown != null && people.isEmpty()) IphoneSmartWords.PEOPLE_EMPTY else null

    /** "Still looking for faces…" while reading goes on, or null. */
    val readingLine: String? get() = if (on && shown != null && reading) IphoneSmartWords.PEOPLE_READING else null

    val maxName: Int get() = SmartPeople.MAX_NAME

    /** The person's face, cut from a small decode of one of their photos; [IosCancel.cancel] erases it. */
    fun face(key: String, onReady: (UIImage?) -> Unit): IosCancel {
        val face = shown?.get(key)?.picture
        if (!live || face == null) {
            onReady(null)
            return IosCancel {}
        }
        val release = host.swiftFaceCrop(vault, face, onReady)
        return IosCancel { release() }
    }

    /** The name they have now, for the naming sheet's field as it appears; null when none (or gone). */
    fun nameOf(key: String): String? = if (live) named.of(key)?.name else null

    /** Whether they have a name, for the naming sheet's title. */
    fun isNamed(key: String): Boolean = live && named.of(key)?.name != null

    /** Names them, or joins them with the person who has that name; asks first when someone hidden would show again. */
    fun name(key: String, name: String) {
        val p = named.of(key) ?: return
        if (live) names.name(p, name.replace('\n', ' '))
    }

    fun hide(key: String, hidden: Boolean) {
        val p = shown?.get(key) ?: return
        if (!live) return
        names.end()
        host.hidePerson(vault, p, hidden) { ok ->
            if (!live) return@hidePerson
            if (ok) load() else failed = com.cairnlabs.core.ui.PeopleText.notSaved(vault.smartPeople.size)
        }
    }

    /** Shows them in Photos as an album of their own; leaving it comes back here. */
    fun open(key: String) {
        val p = shown?.get(key) ?: return
        if (!live) return
        host.openSmartAlbum(OpenAlbum.Person(p), host.backFromSmartAlbum())
    }

    /** The question before face grouping downloads its models (their size, once), or null. */
    var asking by mutableStateOf<IosDownloadAsk?>(null)
        private set

    /** The last question named mobile data. Kept past [asking]: the alert may go before its Download is run. */
    private var askedOnMobile = false

    /** "Turn on face grouping" while it is off: asks first while its models are not on this phone. */
    fun turnOn() {
        if (!live || on) return
        val f = listOf(SmartFeature.FACES)
        if (!host.modelReadyFor(vault, f[0])) {
            asking = IosDownloadAsk(f, host.mobileData.isOn()).also { askedOnMobile = it.onMobileData }
            return
        }
        turnOnNow()
    }

    /** The question answered: Download turns face grouping on, and its models download once the switch is kept. */
    fun answer(yes: Boolean) {
        asking = null
        if (yes && live && !on) turnOnNow(askedOnMobile)
    }

    private fun turnOnNow(saidMobile: Boolean = false) {
        failed = null
        host.setFaces(vault, true) { ok ->
            if (ok) {
                seenDownloads(host, vault).ask(SmartFeature.FACES)
                host.mobileData.starting(listOf(SmartFeature.FACES), saidMobile) { host.downloadModels(SmartFeature.FACES) }
            }
            if (closed) return@setFaces
            if (ok) {
                on = true
                load()
            } else {
                failed = IphoneSmartWords.FACES_NOT_CHANGED
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        watch.close()
        shown = null
        videos = emptySet()
        named.done()
        names.cancel()
        names.end()
        down = null
        dismissNotSaved()
    }
}

/** The preview of a photo or video of the vault, as the grid draws it, for Choose Thumbnail. */
@Suppress("UNCHECKED_CAST")
fun IosCorrections.thumbnail(key: String, onReady: (UIImage?) -> Unit): IosCancel =
    // The iPhone's grid has one kind of picture only ([IosPhotosTab]).
    lease(model as com.cairnlabs.core.gallery.GalleryModel<UIImage>, thumbId(key), onReady)

/** The face of someone in [IosCorrections.people], as the People page draws it. */
fun IosCorrections.face(key: String, onReady: (UIImage?) -> Unit): IosCancel {
    val face = pictureOf(key)
    val phone = host as? IosAppHost
    if (vault.isLocked || face == null || phone == null) {
        onReady(null)
        return IosCancel {}
    }
    val release = phone.swiftFaceCrop(vault, face, onReady)
    return IosCancel { release() }
}

// ---- Show Text ----

/** One line of Show Text: its key, its time in a recording ("1:30") or null, and the words. */
class IosTextLine internal constructor(val key: String, val time: String?, val text: String)

/** A page of a PDF ("Page 2", null when there is one page) or all of a recording, with its lines. */
class IosTextSection internal constructor(val key: String, val title: String?, val lines: List<IosTextLine>)

/**
 * Show Text for a PDF (its saved words, else its text layer read once in memory) or a recording (what speech to text
 * saved): a tap on a line copies it, Copy All copies everything up to 128K characters and says when it had to stop.
 * Copying goes only through the host's [IosAppHost.copyText] (this phone's pasteboard only, for two minutes). The text
 * lives here only while the page is open: [close] lets go of it, and a lock ends the page with its tab.
 */
class IosShownText internal constructor(
    private val host: IosAppHost,
    private val vault: UnlockedVaultV2,
    item: ItemV2,
    /** True for a recording, false for a PDF. */
    private val recording: Boolean,
    /** The file's or recording's name, under the title. */
    val name: String,
) {
    private var closed = false
    private val live: Boolean get() = !closed && !vault.isLocked

    /** Null while reading; empty when there is no text. */
    var sections by mutableStateOf<List<IosTextSection>?>(null)
        private set

    var failed by mutableStateOf(false)
        private set

    /** A recording that has been read (its text is saved, even if empty). */
    private var read by mutableStateOf(false)

    /** What to say after a copy ("Text copied."), or null. */
    var notice by mutableStateOf<String?>(null)
        private set

    fun dismissNotice() {
        notice = null
    }

    private var pdfPages: List<com.cairnlabs.core.smart.text.PdfPageText> = emptyList()
    private var recordingLines: List<com.cairnlabs.core.smart.speech.TranscriptLine> = emptyList()
    private val speechOn: Boolean = vault.speechOn

    /** A lock lets go of the text at once, before the sheet has gone. */
    private val unlisten: () -> Unit = host.addLockListener { close() }
    private val letGo = host.holdTimers(vault)

    init {
        if (recording) {
            host.transcript(vault, item) { got ->
                if (!live) return@transcript
                failed = got == null
                read = got?.read == true
                recordingLines = got?.lines.orEmpty()
                sections = if (recordingLines.isEmpty()) emptyList() else listOf(
                    IosTextSection("all", null, recordingLines.mapIndexed { i, l -> IosTextLine("l$i", transcriptTime(l.startMs), l.text) }),
                )
            }
        } else {
            host.pdfText(vault, item) { got, _ ->
                if (!live) return@pdfText
                failed = got == null
                pdfPages = got.orEmpty()
                val headers = pdfPages.size > 1 || pdfPages.firstOrNull()?.page?.let { it > 0 } == true
                sections = pdfPages.map { page ->
                    IosTextSection(
                        "p${page.page}",
                        if (headers) IphoneSmartWords.pageLabel(page.page) else null,
                        page.lines.mapIndexed { i, line -> IosTextLine("p${page.page}l$i", null, line) },
                    )
                }
            }
        }
    }

    fun watched(): Any? {
        sections; failed; read; notice
        return null
    }

    val title: String get() = IphoneSmartWords.TEXT_TITLE

    /** What the page says while there is no line to show: reading, none found, could not be read, not yet, or off. */
    val quietLine: String?
        get() {
            val now = sections
            return when {
                failed -> if (recording) IphoneSmartWords.RECORDING_FAILED else IphoneSmartWords.PDF_FAILED
                now == null -> if (recording) IphoneSmartWords.RECORDING_LOADING else IphoneSmartWords.PDF_LOADING
                now.isEmpty() -> when {
                    !recording -> IphoneSmartWords.PDF_NONE
                    read -> IphoneSmartWords.RECORDING_NONE
                    speechOn -> IphoneSmartWords.RECORDING_NOT_YET
                    else -> IphoneSmartWords.RECORDING_OFF
                }
                else -> null
            }
        }

    val loading: Boolean get() = sections == null && !failed
    val canCopyAll: Boolean get() = !sections.isNullOrEmpty()

    /** A tap on a line: that line, through the host. */
    fun clipLine(key: String) {
        if (!live) return
        val line = sections?.firstNotNullOfOrNull { s -> s.lines.firstOrNull { it.key == key } } ?: return
        host.copyText(line.text) { said -> if (!closed) notice = told(said) }
    }

    /** The host's answer, with a recording's own failure line: the host's says "from this PDF". */
    private fun told(said: String?): String? =
        if (recording && said == com.cairnlabs.core.COPY_PDF_TEXT_FAILED) IphoneSmartWords.RECORDING_COPY_FAILED else said

    /** Copy All: everything, at most 128K characters, and says when it had to stop short. */
    fun clipAll() {
        if (!live || sections.isNullOrEmpty()) return
        val (text, cut) = if (recording) {
            TranscriptText.all(recordingLines)
        } else {
            PdfShownText.all(pdfPages).let { it.text to it.cut }
        }
        host.copyText(text) { said ->
            if (!closed) notice = if (cut && said != com.cairnlabs.core.COPY_PDF_TEXT_FAILED) IphoneSmartWords.COPIED_PART else told(said)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        letGo()
        sections = null
        pdfPages = emptyList()
        recordingLines = emptyList()
        notice = null
    }
}

// ---- Smart search in the tabs ----

/**
 * Smart search (Owner 2026-12-24) for one tab: photos found by what is in them, or notes by their whole text, join the
 * search once the words have settled for 350 ms, as Android's `SmartSearchEffects`. Recordings by what was said, people
 * by name, colours, and PDFs and photos by the words Android read are in [ItemSearch]'s own words already. Main thread.
 */
internal class IosSmartSearch(private val host: IosAppHost, private val vault: UnlockedVaultV2) {
    private var asked = 0

    private fun later(block: () -> Unit) =
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, SETTLE_MS * NSEC_PER_MSEC.toLong()), dispatch_get_main_queue(), block)

    /** Photos found by meaning for [terms]; [onFound] once they joined the search, so the grid is read again. */
    fun photos(terms: List<String>, onFound: () -> Unit) {
        val mine = ++asked
        if (terms.isEmpty() || vault.isLocked || !vault.photoSearchOn || ItemSearch.meaning?.terms == terms) return
        later {
            if (mine != asked || vault.isLocked) return@later
            host.searchByMeaning(vault, terms) { hits -> if (hits != null && mine == asked && !vault.isLocked) onFound() }
        }
    }

    /** Notes whose whole text holds [terms]; [onFound] once they joined the search. */
    fun notes(terms: List<String>, onFound: () -> Unit) {
        val mine = ++asked
        if (terms.isEmpty() || vault.isLocked || ItemSearch.noteText?.terms == terms) return
        later {
            if (mine != asked || vault.isLocked) return@later
            host.searchNoteText(vault, terms) { hits ->
                if (hits != null && mine == asked && !vault.isLocked) {
                    ItemSearch.noteText = hits
                    onFound()
                }
            }
        }
    }

    /** The search field closed or the tab went: an answer still on its way is dropped. */
    fun stop() {
        asked++
    }

    private companion object {
        const val SETTLE_MS = 350L
    }
}

/** What every tab's search field says, and whether it offers the Smart Search shortcut. */
internal fun smartSearchPrompt(host: IosAppHost, vault: UnlockedVaultV2, plain: String): String {
    if (vault.isLocked || !com.cairnlabs.core.anySmartOn(host, vault)) return plain
    // The hint counts photos; recordings being turned into text are not among them.
    val progress = com.cairnlabs.core.smartFeatures(host).mapNotNull { it.progress }.filter { it.kind != SmartShard.KIND_TRANSCRIPTS }
    return IphoneSmartWords.searchHint(progress)
}
