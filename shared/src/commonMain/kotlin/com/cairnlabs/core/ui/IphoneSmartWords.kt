package com.cairnlabs.core.ui

import com.cairnlabs.core.SmartPause
import com.cairnlabs.core.backup.auto.grouped
import com.cairnlabs.core.gallery.CorrectionText
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.ModelList
import com.cairnlabs.core.smart.ModelPlatform
import com.cairnlabs.core.smart.SmartFeature
import com.cairnlabs.core.smart.SmartProgress

/*
 * Smart features on iPhone (2026-12-25): the words of the SwiftUI pages (Vault > Smart Search, its introduction, Read
 * Now, Categories, People, Show Text and Smart search). Android's own words wherever they are true here, in Apple's
 * capitals on titles and buttons (D13, [iphoneCase]); the iPhone's own where Android's are not: the models' sizes (Core
 * ML conversions, each downloaded once when its feature is turned on: [ModelList]'s iPhone list), no reading of words in
 * photos (no text model on iPhone), Smart Search in the Vault tab, Low Power Mode. Nothing here mentions screenshots
 * (iPhone rule 4).
 *
 * The name is "Smart Search" (Owner 2026-12-29), written so in a sentence too; Android writes "Smart search". Each
 * feature keeps the name Owner approved for the iPhone on 2026-12-25 (Android's are shorter since 2026-12-26), so those
 * are written out here ([nameOf]); the older tests hold them.
 */
object IphoneSmartWords {
    /** The page's name, on titles and in "Vault > ...". */
    private const val NAME = "Smart Search"

    /** The same at the start of a sentence. */
    private const val SENTENCE_NAME = "Smart Search"

    // ---- The Vault tab's row and the page ----

    const val TITLE = NAME
    const val HOW =
        "$SENTENCE_NAME looks inside your photos and recordings so search can find them. Everything is worked out on this " +
            "phone and stays encrypted in your vault: nothing of yours is sent anywhere. All are free, and each is off until " +
            "you turn it on. The first time you turn one on, its model is downloaded once (its size is below each one); after " +
            "that it works offline."
    const val READ_NOW_HOW =
        "Photos are read only while Cairn is open and unlocked: when it locks, its keys leave memory, so nothing can be " +
            "read in the background. Read now keeps the screen on and holds off auto-lock while you stay on its page."
    const val READ_NOW = "Read Now"
    const val FREE = "Free. You can turn each one off at any time, and remove the downloaded models in Vault > $NAME."
    const val FOOTER =
        "Each photo is read once. Results go into every backup, so a restore or a new phone doesn't read them again. " +
            "Reading pauses while the phone is hot. While the battery is at 20% or less and not charging, or Low Power Mode is " +
            "on, reading, automatic backups and sync with your other phones pause too, and carry on by themselves once it's " +
            "charging. A backup or restore you start yourself still runs. Models come once, over an encrypted connection, " +
            "from Cairn's model host, and each is checked before it is used. Nothing about you or your photos is sent. " +
            "Remove Downloaded Models frees their space."
    const val STOPPED = "$SENTENCE_NAME stopped because the app closed twice while it was working."
    val TURN_ON_AGAIN = iphoneCase(SMART_TURN_ON_AGAIN)
    const val HOT = "Paused while your phone cools down."
    const val BATTERY = "Paused while the battery is low: reading, and automatic backups and sync with your other phones. Plug in your phone to carry on."

    /** Why reading waits now, or null while it may run. */
    fun pauseLine(p: SmartPause?): String? = when (p) {
        SmartPause.HOT -> HOT
        SmartPause.BATTERY_LOW -> BATTERY
        null -> null
    }

    // Each feature: its title, how it works, and what its model downloads on iPhone (Core ML, once, when it is turned on).

    /** "113 MB": what [f] downloads on iPhone (a feature iPhone does not offer: "0 MB"). */
    fun size(f: SmartFeature): String = ModelList.megabytes(ModelList.bytes(f, ModelPlatform.IOS))

    /** The sentence each feature's explanation ends with: its size on iPhone, and that it is downloaded once. */
    fun howLine(f: SmartFeature): String =
        if (f == SmartFeature.FACES) "Its models are a one-time download of ${size(f)}, kept on this phone."
        else "Its model is a one-time download of ${size(f)}, kept on this phone."

    val PHOTO_SEARCH = iphoneCase("Search what's in photos")
    val PHOTO_SEARCH_SIZE: String get() = size(SmartFeature.PHOTO_SEARCH)
    val PHOTO_SEARCH_HOW: String =
        "Finds photos by what's in them: type beach, dog, food or a person. Uses a model on this phone. New photos are " +
            "read as you add them. ${howLine(SmartFeature.PHOTO_SEARCH)} What it found is kept if you turn this off."
    const val PHOTO_SEARCH_NOT_CHANGED = "Photo search could not be changed. Try again."

    val FACES = iphoneCase("Group photos by face")
    val FACES_SIZE: String get() = size(SmartFeature.FACES)
    val FACES_HOW: String =
        "Finds the faces in your photos and puts photos of the same person together, so you can name them and find their " +
            "photos by name. Each photo is read once, on this phone, while Cairn is open and unlocked. Each photo's faces " +
            "and the names you give go into your backups and to your other phones, encrypted like everything else. " +
            "${howLine(SmartFeature.FACES)} The faces and names are kept if you turn this off."
    const val FACES_NOT_CHANGED = "Face grouping could not be changed. Try again."

    val COLOURS = iphoneCase("Find colours in photos")
    const val COLOURS_HOW =
        "Notes the main colours of each photo once, on this phone, so searching \"blue\" or \"red\" finds it. New photos are done as you add them. " +
            "The results stay encrypted in the vault and in every backup, and are kept if you turn this off."
    const val COLOURS_NOT_CHANGED = com.cairnlabs.core.ui.COLOURS_NOT_CHANGED

    val SPEECH = iphoneCase("Turn speech into text")
    val SPEECH_SIZE: String get() = size(SmartFeature.SPEECH)
    val SPEECH_HOW: String =
        "Writes down what is said in your recordings, in English, so you can read it, copy it and find a recording by its " +
            "words: Show Text in a recording's menu. Each recording is read once, on this phone, after it is made (not while " +
            "recording, which would heat the phone), up to its first hour. ${howLine(SmartFeature.SPEECH)} The text stays " +
            "encrypted in the vault and in every backup, and is kept if you turn this off."
    const val SPEECH_NOT_CHANGED = com.cairnlabs.core.ui.SPEECH_NOT_CHANGED

    val CATEGORIES = iphoneCase(SmartText.CATEGORIES)
    const val CATEGORIES_HOW = "People, Pets, Food and a few more, from photo search. Add your own or pick from suggestions."
    val PEOPLE = iphoneCase(PeopleText.TITLE)
    const val PEOPLE_HOW = "Photos of the same person together. Name them, or hide someone."

    /** The feature's name inside a sentence. */
    private fun nameOf(f: SmartFeature): String = when (f) {
        SmartFeature.PHOTO_SEARCH -> "photo search"
        SmartFeature.FACES -> "face grouping"
        SmartFeature.TEXT_READING -> "reading text"
        SmartFeature.SPEECH -> "speech to text"
    }

    /** The features iPhone offers that download a model, in the page's order. */
    val DOWNLOADED: List<SmartFeature> = listOf(SmartFeature.PHOTO_SEARCH, SmartFeature.FACES, SmartFeature.SPEECH)

    /** Every model on iPhone together, for the introduction. */
    val ALL_SIZES: String get() = ModelList.megabytes(DOWNLOADED.sumOf { ModelList.bytes(it, ModelPlatform.IOS) })

    /**
     * A feature's line: how far it is while on, then how it works. [verb] names the work ("Reading"), [count] what it
     * reads ("12 photos"). As Android's `smartDetail`.
     */
    fun detail(on: Boolean, p: SmartProgress?, how: String, verb: String, recordings: Boolean = false): String {
        if (!on || p == null || p.total == 0) return how
        val n = if (recordings) recordings(p.total) else SmartText.photos(p.total)
        // Android's status line, with why the others are not done (texts approved by Owner 2026-12-25).
        return "${status(p, n, verb)}\n$how"
    }

    private fun recordings(n: Int) = if (n == 1) "1 recording" else "$n recordings"

    /** How far a feature is, and why the others are not done (texts approved by Owner 2026-12-25). */
    private fun status(p: SmartProgress, items: String, verb: String): String = when {
        p.done >= p.total -> "All $items done."
        p.running -> "$verb: ${p.done} of $items."
        else -> listOfNotNull(
            "${p.done} of $items done.",
            *when {
                p.notSaved -> arrayOf(SmartText.NOT_SAVED)
                p.noModel -> arrayOf(SmartText.NOT_STARTED)
                else -> arrayOf(
                    unreadable(p.failed),
                    notHere(p.notHere),
                    if (p.left > 0) "The rest are done while Cairn is open." else null,
                )
            },
        ).joinToString(" ")
    }

    private fun unreadable(n: Int): String? = when {
        n <= 0 -> null
        n == 1 -> "1 could not be read and is tried again next time you unlock."
        else -> "$n could not be read and are tried again next time you unlock."
    }

    /** "4 are not on this phone."; null for none. */
    private fun notHere(n: Int): String? = if (n <= 0) null else if (n == 1) "1 is not on this phone." else "$n are not on this phone."

    // ---- The introduction ----

    const val INTRO_TITLE = SmartText.INTRO_TITLE
    const val INTRO_BODY =
        "$SENTENCE_NAME looks inside your photos and recordings, so search finds them by what's in them, their colours and what was said."
    val INTRO_POINTS: List<VaultPoint> = listOf(
        VaultPoint("magnifyingglass", iphoneCase("Search by what's in a photo"), "Type beach, dog or a person, and see those photos."),
        VaultPoint("mic.fill", iphoneCase("Speech into text"), "Recordings are turned into text after they're made, to read, copy and search."),
        VaultPoint("photo.stack", iphoneCase("Categories"), "People, Pets, Food and a few more, sorted for you. Add your own."),
        VaultPoint("person.crop.circle", iphoneCase("Group photos by face"), "Photos of the same person together. Name them and find their photos by name."),
        VaultPoint("lock.fill", iphoneCase("Stays on this phone"), "Nothing of yours is sent anywhere. Results stay encrypted in the vault and its backups."),
        VaultPoint("timer", iphoneCase("Only while Cairn is open"), "Each photo is read once, while the app is open and unlocked."),
        VaultPoint("switch.2", iphoneCase("Off until you turn it on"), OFF_BY_DEFAULT),
    )

    /** Owner 2026-12-25: every feature is off by default, turned on in Smart Search, each a one-time download of its size. */
    val OFF_BY_DEFAULT: String get() =
        "Every feature is off until you turn it on, here or in Vault > $NAME. Each is a one-time download: " +
            DOWNLOADED.joinToString(", ") { "${nameOf(it)} ${size(it)}" } + ". Finding colours needs none."
    const val TURN_ON_ALL = "Turn On $NAME"
    val CHOOSE = iphoneCase(SmartText.CHOOSE)

    // ---- Read now ----

    const val READ_TITLE = SmartText.READ_TITLE
    const val READ_BODY =
        "Keep Cairn open. While photos are being read here, the screen stays on and auto-lock waits. Once all are read, or " +
            "reading pauses, both go back to normal. Leaving the app or turning off the screen locks the vault as usual, and " +
            "reading carries on next time. Best while charging."
    const val READ_DONE = "All done. Everything is ready to search."
    const val READ_ENDED = "Finished for now. Some could not be read."
    const val DONE = "Done"

    /** "12 of 40", "All 40 photos", or a dash before anything is known. */
    fun readValue(p: SmartProgress?, recordings: Boolean): String = when {
        p == null || p.total == 0 -> "—"
        p.done >= p.total -> "All ${if (recordings) recordings(p.total) else SmartText.photos(p.total)}"
        else -> "${p.done} of ${p.total}"
    }

    /** Read Now's short line for a model not ready yet: "Downloading 43 of 113 MB". */
    fun downloadShort(d: ModelDownload): String = when (d.state) {
        ModelDownload.State.DOWNLOADING -> "Downloading ${ModelText.ofTotal(d.doneBytes, d.totalBytes)}"
        ModelDownload.State.QUEUED -> WAITING
        ModelDownload.State.FAILED -> "Download failed: $NAME"
        else -> "Not downloaded: $NAME"
    }

    /** Android's words, on a row whose download failed since this phone is full. */
    const val NO_ROOM = "Not enough space"
    const val NO_ROOM_LONG = "$NO_ROOM for this download. Free up some space on this phone, then try again."

    // ---- Model downloads (Owner 2026-12-25: "Make sure user know the size and download progress"; "Mention it's one time thing") ----

    /** The line under a feature's switch while it is on and its model is not ready; null when it is. As Android's. */
    fun downloadLine(d: ModelDownload, noRoom: Boolean = false): String? = if (noRoom && d.state == ModelDownload.State.FAILED) NO_ROOM_LONG else when (d.state) {
        ModelDownload.State.READY -> null
        ModelDownload.State.DOWNLOADING -> "Downloading: ${ModelText.ofTotal(d.doneBytes, d.totalBytes)}. A one-time download; it starts working when this ends."
        ModelDownload.State.QUEUED -> "Waiting to download ${ModelList.megabytes(d.totalBytes)}, after the download before it."
        ModelDownload.State.FAILED -> "The download did not finish (${ModelText.ofTotal(d.doneBytes, d.totalBytes)}). Check your connection and try again."
        ModelDownload.State.MISSING ->
            if (d.doneBytes > 0) "The download stopped at ${ModelText.ofTotal(d.doneBytes, d.totalBytes)}. Download above carries on from there."
            else "Needs a one-time download of ${ModelList.megabytes(d.totalBytes)} before it can start."
    }

    /** The button under a failed download: "Try Again". */
    fun downloadButton(d: ModelDownload): String? = if (d.state == ModelDownload.State.FAILED) "Try Again" else null

    /** The question before a switch turns on a feature whose model is not on this phone yet. */
    fun askTitle(features: List<SmartFeature>): String =
        iphoneCase(if (features.size == 1) "Download ${nameOf(features[0])}?" else "Download what $SENTENCE_NAME needs?")

    fun askText(features: List<SmartFeature>): String = askText(features, ASK_WIFI)

    /** The same while the phone is on mobile data (Owner, 2026-12-30). */
    fun askTextOnMobileData(features: List<SmartFeature>): String = askText(features, ASK_ON_MOBILE_DATA)

    private const val ASK_WIFI = "On mobile data, you can wait for Wi-Fi and turn it on then."
    private const val ASK_ON_MOBILE_DATA = "You're on mobile data now. You can wait for Wi-Fi and download it then."

    private fun askText(features: List<SmartFeature>, end: String): String {
        val total = ModelList.megabytes(features.sumOf { ModelList.bytes(it, ModelPlatform.IOS) })
        val parts = if (features.size == 1) "" else ": " + features.joinToString(", ") { "${nameOf(it)} ${size(it)}" }
        return "$total, one time$parts. It stays on this phone and works offline after that. Nothing of yours is sent. $end"
    }

    const val ASK_YES = ModelText.ASK_YES
    val ASK_NO = iphoneCase(ModelText.ASK_NO)

    /** Smart Search's notice while a feature that is on waits for its download (turned on in a backup, or by another phone). */
    fun neededNotice(features: List<SmartFeature>): String =
        "Downloads needed: " + features.joinToString(", ") { "${nameOf(it)} (${size(it)})" } +
            if (features.size == 1) ". It is turned on in this vault, and starts working on this phone once its one-time download ends."
            else ". They are turned on in this vault, and each starts working on this phone once its one-time download ends."

    /** What is still to come: a part already here counts. */
    fun neededButton(left: Long): String = ModelText.neededButton(left)

    const val REMOVE_MODELS = "Remove Downloaded Models"
    fun removeDetail(bytes: Long): String = "${ModelList.megabytes(bytes)} on this phone. Turns off the features that use them."
    val REMOVE_ASK_TITLE = iphoneCase("Remove downloaded models?")
    fun removeAskText(bytes: Long): String =
        "Photo search, face grouping and speech to text turn off in this vault. What they found is kept. This frees " +
            "${ModelList.megabytes(bytes)}. Turning one on again downloads its model again."
    const val REMOVE_YES = ModelText.REMOVE_YES
    val REMOVE_CANCEL = iphoneCase(ModelText.CANCEL)

    // ---- Downloads (Android's page, `ui/SmartDownloadsPage.kt`) ----

    const val DOWNLOADS = DOWNLOADS_TITLE
    const val DOWNLOADS_INTRO = "$NAME needs these to work offline."
    val DOWNLOADS_HERE = iphoneCase(com.cairnlabs.core.ui.DOWNLOADS_HERE)
    val DOWNLOADS_NOT_HERE = iphoneCase(com.cairnlabs.core.ui.DOWNLOADS_NOT_HERE)
    const val DOWNLOADS_COLOURS = com.cairnlabs.core.ui.DOWNLOADS_COLOURS
    val DOWNLOADS_REMOVE_ALL = iphoneCase(com.cairnlabs.core.ui.DOWNLOADS_REMOVE_ALL)
    const val DOWNLOADING = DOWNLOADS_BUSY
    const val WAITING = "Waiting to download"
    const val STOP = DOWNLOAD_STOP

    /** A feature's name on the iPhone's rows, as its switch has it. */
    internal fun featureTitle(kind: SmartRowKind): String = when (kind) {
        SmartRowKind.TEXT -> iphoneCase("Read text in photos and PDFs")
        SmartRowKind.THINGS -> PHOTO_SEARCH
        SmartRowKind.PEOPLE -> FACES
        SmartRowKind.COLOURS -> COLOURS
        SmartRowKind.SPEECH -> SPEECH
    }

    /** The same inside a sentence: "photo search". */
    private fun sentenceName(kind: SmartRowKind): String = kind.feature?.let(::nameOf) ?: "finding colours"

    private fun startName(kind: SmartRowKind): String = sentenceName(kind).replaceFirstChar { it.uppercase() }

    /** Read Now's name for a line of [com.cairnlabs.core.smartFeatures], which has Android's. */
    internal fun featureTitle(android: String): String =
        SmartRowKind.entries.firstOrNull { it.title == android }?.let(::featureTitle) ?: iphoneCase(android)

    internal fun ofTotal(done: Long, total: Long): String = ModelText.ofTotal(done, total)
    internal fun ofTotal(d: ModelDownload): String = ofTotal(d.doneBytes, d.totalBytes)
    internal fun onThisPhone(bytes: Long): String = "${ModelList.megabytes(bytes)} on this phone"
    internal fun free(bytes: Long): String = freeLine(bytes)
    internal fun freed(bytes: Long): String = ModelText.freed(bytes)
    internal fun removeOneTitle(kind: SmartRowKind): String = iphoneCase(ModelText.removeOneTitle(sentenceName(kind)))

    /** With the size on iPhone. */
    internal fun removeOneText(kind: SmartRowKind): String =
        ModelText.removeOneText(startName(kind), kind.feature?.let { ModelList.bytes(it, ModelPlatform.IOS) } ?: 0L)

    /** A switch that could not be kept. */
    internal fun notChanged(kind: SmartRowKind): String = when (kind) {
        SmartRowKind.TEXT -> TEXT_READING_NOT_CHANGED
        SmartRowKind.THINGS -> PHOTO_SEARCH_NOT_CHANGED
        SmartRowKind.PEOPLE -> FACES_NOT_CHANGED
        SmartRowKind.COLOURS -> COLOURS_NOT_CHANGED
        SmartRowKind.SPEECH -> SPEECH_NOT_CHANGED
    }

    // ---- Where they show ----

    val WHERE = iphoneCase(WHERE_TITLE)
    const val WHERE_NOTE = com.cairnlabs.core.ui.WHERE_NOTE
    val IN_PHOTOS = iphoneCase(com.cairnlabs.core.ui.IN_PHOTOS)
    val IN_SEARCH = iphoneCase(com.cairnlabs.core.ui.IN_SEARCH)
    const val PEOPLE_IN_ROW = "People in the albums row"
    const val PEOPLE_IN_SEARCH = "Faces before you type"
    const val CATEGORIES_IN_ROW = "Categories in the albums row"
    const val CATEGORIES_IN_SEARCH = "Categories before you type"
    const val PLACES_NOT_CHANGED = com.cairnlabs.core.ui.PLACES_NOT_CHANGED
    internal fun whereLine(shown: Set<com.cairnlabs.core.format.v2.SmartPlace>): String = com.cairnlabs.core.ui.whereLine(shown)

    // ---- Delete what was found ----

    /** Off hides the results and keeps them; only this takes them out. */
    const val OFF_KEEPS = com.cairnlabs.core.ui.OFF_KEEPS
    val DELETE_FOUND = iphoneCase(com.cairnlabs.core.ui.DELETE_FOUND)
    val DELETE_FOUND_TITLE = iphoneCase(DELETE_QUESTION)
    const val DELETE_FOUND_YES = "Delete"
    const val FOUND_NOT_DELETED = SMART_NOT_DELETED
    
    /** As Android's, with the iPhone's name of the feature. */
    internal fun deleteFoundText(kind: SmartRowKind): String =
        deleteText(kind).replaceFirst(kind.title, startName(kind))
    const val NOTHING_FOUND = "Nothing is saved yet."
    internal fun saved(n: Int): String = "${grouped(n)} already read"
    internal fun offSaved(n: Int): String = "Off · ${saved(n)}"

    // ---- Corrections (Android's `gallery/Corrections.kt`) ----

    val NEW_NAME = iphoneCase(CorrectionText.NEW_NAME)
    val NEW_CATEGORY = iphoneCase(CorrectionText.NEW_CATEGORY)
    const val CATEGORY_HELP = CorrectionText.CATEGORY_HELP
    val OFFER = iphoneCase(CorrectionText.OFFER)
    val CHOOSE_THUMB = iphoneCase(CorrectionText.CHOOSE_THUMB)
    val AUTOMATIC_THUMB = iphoneCase(CorrectionText.AUTOMATIC_THUMB)

    /** In front of a name, in a selection's menu. */
    const val THIS_ISNT = "This Isn't"

    /** Where both are off: the way there. */
    const val OFFER_DETAIL = "Turn them on in Vault > $NAME."

    // ---- Categories ----

    const val CATEGORIES_INTRO = "Photos sorted by what's in them, on this phone. Keep a few, add your own."
    const val CATEGORIES_NOT_SAVED = SmartText.CATEGORIES_NOT_SAVED
    const val NEEDS_PHOTO_SEARCH = "Categories use photo search. Turn it on in $NAME to sort your photos."
    val TURN_ON_PHOTO_SEARCH = iphoneCase("Turn on photo search")
    const val SORTING = SmartText.SORTING
    const val NONE_YET = SmartText.NONE_YET
    val ADD_TITLE = iphoneCase(SmartText.ADD_TITLE)
    const val ADD_HINT = SmartText.ADD_HINT
    val ADD = iphoneCase(SmartText.ADD)
    val SUGGESTIONS = iphoneCase(SmartText.SUGGESTIONS)
    val RESET = iphoneCase(SmartText.RESET)
    val REMOVE = iphoneCase(SmartText.REMOVE)
    const val FULL = SmartText.FULL

    // ---- People ----

    const val PEOPLE_INTRO =
        "Photos of the same person, grouped on this phone. Tap a face to see their photos; touch and hold to name or hide them."
    const val PEOPLE_OFF = "People use face grouping. Turn it on in $NAME to group your photos by face."
    val PEOPLE_TURN_ON = iphoneCase("Turn on face grouping")
    const val PEOPLE_WORKING = PeopleText.WORKING
    const val PEOPLE_EMPTY = "No people yet. Someone shows here once two or more photos of them are read."
    const val PEOPLE_READING = "Still looking for faces. More people show as photos are read."
    val ADD_NAME = iphoneCase(PeopleText.ADD_NAME)
    val RENAME = iphoneCase(PeopleText.RENAME)
    val HIDE = iphoneCase(PeopleText.HIDE)
    val SHOW = iphoneCase(PeopleText.SHOW)
    const val UNNAMED = PeopleText.UNNAMED
    val NAME_NEW = iphoneCase(PeopleText.NAME_NEW)
    const val NAME_HELP = "Only in your vault and its backups, encrypted. Give two people the same name to join them."
    const val NAME_FIELD = "Name"
    val SAVE = iphoneCase(PeopleText.SAVE)
    val CANCEL = iphoneCase(PeopleText.CANCEL)
    val SHOW_PHOTOS = iphoneCase("Show photos")
    fun hidden(n: Int) = PeopleText.hidden(n)

    // ---- Show text ----

    const val SHOW_TEXT = "Show Text"
    const val TEXT_TITLE = PDF_TEXT_TITLE
    val COPY_ALL = iphoneCase(PDF_TEXT_COPY_ALL)
    const val TAP_TO_COPY = "Tap a line to copy it."
    const val COPY_LINE = "Copy"
    const val PDF_LOADING = PDF_TEXT_LOADING
    const val PDF_NONE = PDF_TEXT_NONE
    const val PDF_FAILED = PDF_TEXT_FAILED
    const val COPIED_PART = PDF_TEXT_COPIED_PART
    const val RECORDING_LOADING = TRANSCRIPT_LOADING
    const val RECORDING_NONE = "No speech was found in this recording."
    const val RECORDING_FAILED = TRANSCRIPT_FAILED
    const val RECORDING_NOT_YET = "This recording hasn't been turned into text yet. That happens while Cairn is open and unlocked, after the photos."
    const val RECORDING_COPY_FAILED = TRANSCRIPT_COPY_FAILED
    /** Names the switch as its row does. */
    val RECORDING_OFF = "Turn on \"$SPEECH\" in Vault > $NAME to see what was said."
    fun pageLabel(page: Int) = "Page ${page + 1}"

    // ---- Smart search ----

    const val SMART_SEARCH = NAME
    const val SHORTCUT = NAME
    /** VoiceOver on the People and Categories tiles, after the title. */
    const val MADE_BY = "made by $NAME"

    /** The search field's hint while a smart feature is on: "Smart Search", and how far reading is when it is not done. */
    fun searchHint(progress: List<SmartProgress>): String =
        SmartText.ready(progress)?.let { "$NAME · $it" } ?: "$NAME: photos, words, notes"
}
