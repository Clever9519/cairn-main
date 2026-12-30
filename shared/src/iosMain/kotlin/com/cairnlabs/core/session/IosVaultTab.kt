package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.IosAppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.history.HistoryKind
import com.cairnlabs.core.history.HistoryText
import com.cairnlabs.core.protection.DecoyStatus
import com.cairnlabs.core.protection.DuressStatus
import com.cairnlabs.core.protection.FingerprintDecoyNote
import com.cairnlabs.core.protection.ProtectionModel
import com.cairnlabs.core.settings.AppSettings
import com.cairnlabs.core.settings.ProtectionInfo
import com.cairnlabs.core.storage.DuplicateGroup
import com.cairnlabs.core.storage.StorageModel
import com.cairnlabs.core.ui.IphoneBackupCard
import com.cairnlabs.core.ui.VaultFact
import com.cairnlabs.core.ui.VaultWords
import com.cairnlabs.core.ui.countOf
import com.cairnlabs.core.ui.duplicateKindName
import com.cairnlabs.core.ui.fileSize
import com.cairnlabs.core.ui.fingerprintRowState
import com.cairnlabs.core.ui.formatDate
import com.cairnlabs.core.ui.formatTime
import com.cairnlabs.core.ui.historyDays
import com.cairnlabs.core.ui.iphoneCase
import com.cairnlabs.core.ui.iphoneAboutFacts
import com.cairnlabs.core.ui.iphoneBackupCard
import com.cairnlabs.core.ui.localOffsetMs
import com.cairnlabs.core.ui.movedCopiesText
import com.cairnlabs.core.ui.storageBar
import com.cairnlabs.core.ui.storageItemsLine
import com.cairnlabs.core.ui.storageParts
import com.cairnlabs.core.unlock.FingerprintSetup
import com.cairnlabs.core.unlock.UnlockKind

/*
 * P33.13: what the SwiftUI Vault tab (`iosApp/Cairn/Vault`) needs from Kotlin: the status card, each settings row and
 * its switch, and the pages for storage and history. The pages that take a PIN or show the words are the shared sessions
 * in `firstrun/VaultSessions.kt`. Everything is read from the open area and the install's settings alone, so a decoy
 * draws the same rows as a first vault (THREAT_MODEL T5). Main thread.
 */
class IosVaultTab internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2) {
    private var closed = false

    /** Bumped when something outside snapshot state changed (a decoy made, the words saved). */
    private var version by mutableIntStateOf(0)
    private var settings by mutableStateOf(host.settings())
    private var protection by mutableStateOf<ProtectionInfo?>(null)
    private val storage: StorageModel = host.newStorage(vault)

    /** P33.14a: the Backup and Recovery page, and what the card says about it. */
    val backup = IosBackup(host, vault)

    /** P33.22: the Help and Privacy page. It reads nothing from the vault, so it is the same in every area. */
    val help = IosHelp(host) { open }
    private val open: Boolean get() = !closed && !vault.isLocked

    /** The tab came back, or one of its pages closed: everything is read again. */
    fun refresh() {
        if (!open) return
        version++
        settings = host.settings()
        kind = host.unlockKind()
        storage.load()
        readFaceId()
        backup.forgetFirst()
        backup.refresh()
    }

    fun watched(): Any? {
        backup.watched()
        help.watched()
        version; settings; kind; protection; storage.report; faceIdOn; faceIdBusy; faceIdProblem; faceIdOpensHere; working; failed; notSaved
        return null
    }

    fun close() {
        if (closed) return
        closed = true
        cancelFaceId?.invoke()
        cancelFaceId = null
        backup.close()
        storage.dispose()
    }

    // ---- The status card and the rows ----

    private inline fun <T> shown(gone: T, read: () -> T): T {
        version
        return if (open) read() else gone
    }

    /** P33.22: the card says what the Backup page's ring says, with its cat, from the same [IosBackup.top]. Read it once for each drawing. */
    val card: IphoneBackupCard get() = shown(null) { iphoneBackupCard(backup.top) } ?: iphoneBackupCard(com.cairnlabs.core.ui.IphoneBackupTop.GONE)

    /** "On" or "Off" beside Backup and Recovery; the card above says the rest. */
    val backupValue: String get() = if (backup.folderOn) VaultWords.ON else VaultWords.OFF

    /** "PIN, Face ID". */
    val lockValue: String
        get() = listOfNotNull(if (pattern) VaultWords.KIND_PATTERN else VaultWords.KIND_PIN, if (faceIdOn) faceIdName else null).joinToString(", ")
    val storageValue: String get() = storage.report?.let { fileSize(it.onDisk) }.orEmpty()
    val deletedValue: String get() = shown("") { vault.recentlyDeleted.size.takeIf { it > 0 }?.toString().orEmpty() }
    val historyValue: String get() = if (settings.unlockHistory) VaultWords.ON else VaultWords.OFF

    /** "Saved", "Not saved yet", "Not kept on this phone". */
    val wordsDetail: String get() = shown("") { com.cairnlabs.core.ui.RecoveryWordsText.rowDetail(vault.wordsKept, vault.wordsSaved) }

    // ---- Settings: each saved as it is changed; one that could not be saved is put back and said ----

    var notSaved by mutableStateOf(false)
        private set

    fun dismissNotSaved() {
        notSaved = false
    }

    private fun change(next: AppSettings) {
        if (!open) return
        settings = next
        host.updateSettings(next) { restored ->
            if (!closed) {
                settings = restored
                notSaved = true
            }
        }
    }

    /** The unlock screen's kind, the same in every area. */
    var kind by mutableStateOf(host.unlockKind())
        private set
    val pattern: Boolean get() = kind == UnlockKind.PATTERN

    val idleChoices: List<Int> get() = AppSettings.IDLE_CHOICES
    val idleMinutes: Int get() = settings.idleMinutes
    fun changeIdleMinutes(minutes: Int) {
        if (minutes in AppSettings.IDLE_CHOICES) change(settings.copy(idleMinutes = minutes))
    }

    val shuffles: Boolean get() = settings.shuffleKeypad
    fun changeShuffles(on: Boolean) = change(settings.copy(shuffleKeypad = on))

    val showsTrail: Boolean get() = settings.showPatternTrail
    fun changeShowsTrail(on: Boolean) = change(settings.copy(showPatternTrail = on))

    val shakeLocks: Boolean get() = settings.panicLock
    fun changeShakeLocks(on: Boolean) = change(settings.copy(panicLock = on))

    /** "Erase After 20 Wrong Tries". Turning it on is asked first, by the screen ([VaultWords.ERASE_BODY]). */
    val erases: Boolean get() = settings.autoWipe
    fun changeErases(on: Boolean) = change(settings.copy(autoWipe = on))

    // ---- Face ID / Touch ID ----

    val faceIdName: String get() = com.cairnlabs.core.unlock.BiometricWords.now.name

    /** False where the iPhone has none and it is not on: the row is then left out. */
    var faceIdShown by mutableStateOf(false)
        private set
    var faceIdOn by mutableStateOf(false)
        private set
    var faceIdBusy by mutableStateOf(false)
        private set
    var faceIdProblem by mutableStateOf<String?>(null)
        private set
    private var faceIdOpensHere by mutableStateOf(false)
    private var cancelFaceId: (() -> Unit)? = null

    private fun readFaceId() {
        if (faceIdBusy) return
        val state = runCatching { fingerprintRowState(host.fingerprint) }.getOrNull()
        faceIdShown = state != null
        faceIdOn = state == true
        if (FingerprintDecoyNote.hasDecoy(vault)) host.fingerprintOpens(vault) { if (!closed) faceIdOpensHere = it }
    }

    /** "Your face opens this vault, not its decoy.", in the area it opens and only where that area made one. */
    val faceIdNote: String?
        get() = shown(null) {
            if (FingerprintDecoyNote.shows(faceIdOn, faceIdOpensHere, FingerprintDecoyNote.hasDecoy(vault))) FingerprintDecoyNote.SETTINGS else null
        }

    fun changeFaceId(on: Boolean) {
        if (!open || faceIdBusy || on == faceIdOn) return
        faceIdBusy = true
        faceIdProblem = null
        if (on) {
            cancelFaceId = host.fingerprint.turnOn(vault) { result ->
                faceIdBusy = false
                cancelFaceId = null
                // Told to the lockdown's question even if this page has gone meanwhile: the answer is the phone's.
                if (result == FingerprintSetup.ON) host.lockdownModel.fingerprintTurnedOn()
                if (closed) return@turnOn
                faceIdOn = result == FingerprintSetup.ON
                if (faceIdOn) faceIdOpensHere = true
                if (result == FingerprintSetup.FAILED) faceIdProblem = "${com.cairnlabs.core.unlock.BiometricWords.now.unlock} could not be turned on."
            }
        } else {
            host.fingerprint.turnOff(vault) {
                faceIdBusy = false
                faceIdOn = false
                faceIdOpensHere = false
            }
        }
    }

    // ---- Decoy and duress: rows in every area alike ----

    /** Never "may be lost" ([com.cairnlabs.core.AppHost.findsLostDecoy]): after a repair the row says at once what it says at the next unlock. */
    private fun coercion() = ProtectionModel.of(vault.manifest, kind = kind)

    val decoyDetail: String get() = shown("") { coercion().decoyDetail }
    val duressDetail: String get() = shown("") { coercion().duressDetail }

    /** What the Decoy row opens: "setup", "manage", or null (it only says why not). */
    val decoyOpens: String?
        get() = shown(null) {
            when (coercion().decoy) {
                DecoyStatus.NONE -> "setup"
                DecoyStatus.ON -> "manage"
                DecoyStatus.CANT, DecoyStatus.MAY_BE_LOST -> null
            }
        }

    /** What the Duress row opens: "setup", "manage", or null (it needs a decoy first). */
    val duressOpens: String?
        get() = shown(null) {
            when (coercion().duress) {
                DuressStatus.OFF -> "setup"
                DuressStatus.ON -> "manage"
                DuressStatus.NEEDS_DECOY -> null
            }
        }

    val duressOn: Boolean get() = shown(false) { coercion().duress == DuressStatus.ON }

    /** The decoy page's Face ID line, or null. */
    val decoyFaceIdNote: String? get() = if (faceIdNote != null) FingerprintDecoyNote.DECOY_PAGE else null

    /** A delete or a removal runs: its page cannot be left. */
    var working by mutableStateOf(false)
        private set

    /** The last one failed. */
    var failed by mutableStateOf(false)
        private set

    fun dismissFailed() {
        failed = false
    }

    fun deleteDecoy(onDone: () -> Unit) = run(onDone) { done -> host.deleteDecoy(vault, done) }

    fun removeDuress(onDone: () -> Unit) = run(onDone) { done -> host.removeDuress(vault, done) }

    private fun run(onDone: () -> Unit, work: ((Boolean) -> Unit) -> Unit) {
        if (!open || working) return
        working = true
        failed = false
        work { ok ->
            working = false
            if (ok) {
                version++
                if (open) readFaceId()
                onDone()
            } else {
                failed = true
            }
        }
    }

    // ---- The pages ----

    val sessions: com.cairnlabs.core.firstrun.FirstRunSessions get() = host.firstRun
    val showsPatternTrail: Boolean get() = settings.showPatternTrail

    /** Locks, so the unlock screen takes the decoy's own PIN. */
    fun lockNow() = host.lockNow()

    fun openStorage(): IosStorage? = if (open) IosStorage(host, vault, host.newStorage(vault)) else null

    fun openHistory(): IosHistory? = if (open) IosHistory(host, vault) else null

    fun openDeleted(): IosDeleted? = if (open) IosDeleted(host, vault, host.newSwiftDeleted(vault)) else null

    /** Smart features (2026-12-25): "On" or "Off" beside its row, and its page; Swift closes the page's model. */
    val smartValue: String get() = shown(VaultWords.OFF) { if (com.cairnlabs.core.anySmartOn(host, vault)) VaultWords.ON else VaultWords.OFF }

    fun openSmart(): IosSmart? = if (open) IosSmart(host, vault) else null

    /** The Categories album, where this build has photo search. */
    fun openCategories(): IosCategories? = if (open && host.photoSearchAvailable) IosCategories(host, vault) else null

    /** The People page, where this build has face grouping. */
    fun openPeople(): IosPeople? = if (open && host.facesAvailable) IosPeople(host, vault) else null

    val aboutFacts: List<VaultFact> get() = iphoneAboutFacts(protection)

    // Last, so every property above is made before anything is read into it.
    init {
        host.protectionInfo { if (!closed) protection = it }
        storage.load()
        readFaceId()
    }
}

/** One part of the vault's size: its name, count and size, and its share of the bar (0: not on the bar). */
class IosStoragePart internal constructor(val key: String, val title: String, val detail: String?, val size: String, val share: Float)

/** One copy in a group of duplicates. */
class IosCopy internal constructor(val key: String, val title: String, val detail: String, val kept: Boolean)

/** One group of true copies. */
class IosCopies internal constructor(val key: String, val title: String, val copies: List<IosCopy>, internal val group: DuplicateGroup)

/** The Storage page, on the shared [StorageModel]. */
class IosStorage internal constructor(private val host: IosAppHost, private val vault: UnlockedVaultV2, private val model: StorageModel) {
    private var closed = false

    init {
        model.load()
    }

    fun watched(): Any? {
        model.report; model.duplicates; model.checking; model.progress; model.keep; model.message; model.moved; model.deleting
        asksOriginals
        return null
    }

    fun refresh() = model.load()

    val ready: Boolean get() = model.report != null
    val total: String get() = model.report?.let { fileSize(it.onDisk) }.orEmpty()
    val itemsLine: String get() = model.report?.let(::storageItemsLine).orEmpty()
    val free: String get() = model.report?.let { fileSize(it.free) }.orEmpty()

    val parts: List<IosStoragePart>
        get() {
            val report = model.report ?: return emptyList()
            val parts = storageParts(report)
            val bar = storageBar(parts).toMap()
            return parts.map { IosStoragePart(it.kind.name, it.kind.label, it.detail, fileSize(it.bytes), bar[it.kind] ?: 0f) }
        }

    val deletedCount: Int get() = model.report?.recentlyDeleted ?: 0
    val busy: Boolean get() = model.deleting

    private val emptying = com.cairnlabs.core.storage.IphoneEmptying(model)

    /** The question is about to be asked: how many it asks about. */
    fun askToEmpty(): Int = if (closed) 0 else emptying.ask()

    /** For good; the screen asks first, with [askToEmpty]. */
    fun emptyDeleted() {
        if (!closed) emptying.empty()
    }

    // "Largest Photos and Videos" (Android ui/StorageScreen.kt): Photos, in the size order

    val hasPictures: Boolean get() = model.report?.let { it.photos + it.videos > 0 } == true
    val largestTitle: String get() = iphoneCase(com.cairnlabs.core.ui.LARGEST_ROW)
    val largestDetail: String get() = com.cairnlabs.core.ui.LARGEST_ROW_DETAIL.replace("Recently deleted", "Recently Deleted")

    /**
     * The row was tapped. Photos comes up and is only told that the largest were asked for. To answer [LargestAsk.take]
     * the Photos tab must do what `GalleryModel.showLargest()` does (close the search, the open album and a memory, drop
     * the selection and the filter, order by size), empty its own search field and show the grid from the top.
     */
    private fun askForLargest() {
        LargestAsk.due = true
        host.nav.home.openTab(com.cairnlabs.core.ui.VaultTab.PHOTOS)
    }

    fun showLargest() {
        if (!closed && !vault.isLocked) askForLargest()
    }

    /** Similar photos (Android ui/SimilarPhotosSection.kt); null where this build has none, or locked. Swift closes it. */
    fun openSimilar(): IosSimilar? {
        if (closed || vault.isLocked) return null
        val made = host.newSimilarPhotos(vault) ?: return null
        return IosSimilar(host, vault, com.cairnlabs.core.storage.IphoneSimilar(made) { vault.items.mapTo(HashSet()) { it.id } })
    }

    // Duplicates
    val checking: Boolean get() = model.checking
    val progress: Float get() = model.progress
    val checked: Boolean get() = model.duplicates != null
    val message: String? get() = model.message
    fun dismissMessage() = model.dismissMessage()
    fun findDuplicates() {
        if (!model.deleting) model.findDuplicates()
    }
    fun stopChecking() = model.cancel()

    val groups: List<IosCopies>
        get() = model.duplicates.orEmpty().map { group ->
            val kept = model.kept(group)
            IosCopies(
                key = group.items.first().id.toHex(),
                title = "${group.items.size} copies, ${fileSize(group.items.first().plaintextSize)} each",
                copies = group.items.map { item ->
                    IosCopy(
                        key = item.id.toHex(),
                        title = duplicateKindName(item.mediaType),
                        detail = "Added ${formatDate(item.addedAt)}" + if (item.albumIds.isNotEmpty()) ", in ${countOf(item.albumIds.size, "album")}" else "",
                        kept = item.id == kept,
                    )
                },
                group = group,
            )
        }

    fun keep(group: IosCopies, key: String) {
        val id: ObjectId = group.group.items.firstOrNull { it.id.toHex() == key }?.id ?: return
        model.choose(group.group, id)
    }

    val extraCount: Int get() = model.extraCount

    /** To Recently Deleted; the screen asks first. */
    fun moveExtraCopies() = model.deleteExtraCopies()

    val movedKeys: List<String> get() = model.moved.map { it.toHex() }
    val movedText: String get() = movedCopiesText(model.moved.size)
    fun undoMove() = model.undoDelete()
    fun clearUndo() = model.clearUndo()

    // "Offer to Delete Originals" (P33.12)
    private var asksOriginals by mutableStateOf(host.asksAboutOriginals() ?: true)
    val offersToDeleteOriginals: Boolean get() = asksOriginals
    fun changeOffersToDeleteOriginals(on: Boolean) {
        host.changeAsksAboutOriginals(on)
        asksOriginals = host.asksAboutOriginals() ?: on
    }

    fun openDeleted(): IosDeleted? = if (closed || vault.isLocked) null else IosDeleted(host, vault, host.newSwiftDeleted(vault))

    private val unlisten: () -> Unit = host.addLockListener { LargestAsk.due = false }

    fun close() {
        if (closed) return
        closed = true
        unlisten()
        model.dispose()
    }
}

/** "Largest Photos and Videos" was asked for and the Photos tab has not taken it yet. A lock drops it. */
internal object LargestAsk {
    var due by mutableStateOf(false)

    /** True once. */
    fun take(): Boolean = due.also { due = false }
}

/** One noted unlock or wrong try. */
class IosHistoryRow internal constructor(val key: String, val title: String, val time: String, val wrong: Boolean)

/** One day of them. */
class IosHistoryDay internal constructor(val title: String, val rows: List<IosHistoryRow>)

/** The Unlock History page (P17.5), without photos (D5). */
class IosHistory internal constructor(private val host: IosAppHost, vault: UnlockedVaultV2) {
    private val model = host.newUnlockHistory(vault)
    private var settings by mutableStateOf(host.settings())
    private var closed = false

    init {
        model.load()
    }

    fun watched(): Any? {
        model.events; model.clearing; model.message; settings; notSaved
        return null
    }

    var notSaved by mutableStateOf(false)
        private set

    fun dismissNotSaved() {
        notSaved = false
    }

    val on: Boolean get() = settings.unlockHistory

    fun changeOn(on: Boolean) {
        if (closed) return
        settings = settings.copy(unlockHistory = on)
        host.updateSettings(settings) { restored ->
            settings = restored
            notSaved = true
        }
    }

    val ready: Boolean get() = model.events != null
    val count: Int get() = model.events?.size ?: 0
    val countText: String get() = HistoryText.count(count)
    val clearing: Boolean get() = model.clearing
    val message: String? get() = model.message
    fun dismissMessage() = model.dismissMessage()

    /** Newest first, by day. */
    val days: List<IosHistoryDay>
        get() {
            var n = 0
            return historyDays(model.events.orEmpty(), host.nowMillis(), ::localOffsetMs).map { day ->
                IosHistoryDay(
                    day.label,
                    day.events.map { e ->
                        IosHistoryRow("${n++}", HistoryText.kindLabel(e.kind), formatTime(e.atMs), wrong = e.kind == HistoryKind.WRONG_GUESS)
                    },
                )
            }
        }

    /** For good; the screen asks first. */
    fun clear() = model.clear()

    fun close() {
        if (closed) return
        closed = true
        model.dispose()
    }
}
