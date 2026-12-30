package com.cairnlabs.core.session

import com.cairnlabs.core.guide.IphoneGuideWords
import com.cairnlabs.core.storage.SimilarPhotosModel
import com.cairnlabs.core.ui.BACK
import com.cairnlabs.core.ui.CANCEL
import com.cairnlabs.core.ui.COVER_TOOL
import com.cairnlabs.core.ui.DELETE_FOUND
import com.cairnlabs.core.ui.DOWNLOADS_TITLE
import com.cairnlabs.core.ui.FilterText
import com.cairnlabs.core.ui.GalleryWords
import com.cairnlabs.core.ui.IphoneFirstRunWords
import com.cairnlabs.core.ui.IphoneSmartWords
import com.cairnlabs.core.ui.ONBOARDING_PAGES
import com.cairnlabs.core.ui.OnboardingText
import com.cairnlabs.core.ui.RESTORE_TITLE
import com.cairnlabs.core.ui.SearchText
import com.cairnlabs.core.ui.SecretPurpose
import com.cairnlabs.core.ui.SpareKeyText
import com.cairnlabs.core.ui.USE_ANYWAY
import com.cairnlabs.core.ui.VaultWords
import com.cairnlabs.core.ui.WHERE_TITLE
import com.cairnlabs.core.ui.iphoneCase
import com.cairnlabs.core.ui.journalButtonLabel
import com.cairnlabs.core.ui.repairTitle
import com.cairnlabs.core.ui.setupEntryTitle
import com.cairnlabs.core.unlock.RepairReason
import com.cairnlabs.core.unlock.UnlockKind
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The iPhone app's click-through (iosApp/CairnUITests, 2026-12-29), read as text, since it runs only on a Mac:
 * - every word it looks for is a word of the app, so a renamed button fails here in seconds and not there in minutes;
 * - it opens no back door: the app is started with nothing but iOS's own text size, and has no test hook;
 * - it never reads the 12 words, and takes no picture while they can be on the screen;
 * - it is not in the app nor in the .ipa, starts only when asked for, and comes after everything the run must keep.
 */
class IosClickThroughSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val folder = root.resolve("iosApp/CairnUITests")

    private fun text(path: String) = root.resolve(path).readText().replace("\r\n", "\n")

    private fun noComments(t: String) = t.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines()
        .joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }

    private fun walkFile(name: String) = noComments(folder.resolve(name).readText().replace("\r\n", "\n"))

    /** `static let name = "words"` of `enum L`. */
    private val labels: Map<String, String> by lazy {
        val body = walkFile("Labels.swift").substringAfter("enum L {").substringBefore("\n}\n")
        val found = Regex("static let (\\w+) = \"([^\"]*)\"").findAll(body).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertEquals(body.lines().count { "static let" in it }, found.size, "a line of Labels.swift is not of the form this test reads")
        found.toMap().also { assertEquals(found.size, it.size, "a name twice") }
    }

    /** Words that only code this test can't call has: the file, and the piece of it that holds them. */
    private class In(val file: String, val piece: String)

    private val tabWords = "shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosItemActions.kt"

    private fun tab(constant: String, words: String) = In(tabWords, "const val $constant = \"$words\"")

    private val app: Map<String, Any> by lazy {
        val setup = { purpose: SecretPurpose, again: Boolean -> iphoneCase(setupEntryTitle(purpose, confirming = again, pattern = false)) }
        mapOf(
            "welcome1" to ONBOARDING_PAGES[0].title, "welcome2" to ONBOARDING_PAGES[1].title, "welcome3" to ONBOARDING_PAGES[2].title,
            "welcome4" to ONBOARDING_PAGES[3].title, "welcome5" to ONBOARDING_PAGES[4].title, "welcome6" to ONBOARDING_PAGES[5].title,
            "skip" to IphoneFirstRunWords.SKIP, "goOn" to IphoneFirstRunWords.CONTINUE, "createVault" to IphoneFirstRunWords.CREATE,
            "haveBackup" to IphoneFirstRunWords.RESTORE, "restoreTitle" to RESTORE_TITLE, "how" to IphoneFirstRunWords.HOW,
            "checkAgain" to IphoneFirstRunWords.CHECK_AGAIN, "choosePin" to setup(SecretPurpose.SETUP, false), "onceMore" to setup(SecretPurpose.SETUP, true),
            "useAnyway" to iphoneCase(USE_ANYWAY), "showWords" to IphoneFirstRunWords.SHOW_WORDS, "wroteDown" to IphoneFirstRunWords.WROTE_DOWN,
            "keepInApp" to iphoneCase(SpareKeyText.KEEP), "firstCamera" to IphoneFirstRunWords.CAMERA_TITLE,

            "ok" to GalleryWords.OK, "back" to BACK,
            "enterPin" to In("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/FirstRunWords.kt", "UnlockStatus(if (pattern) \"Draw your pattern\" else \"Enter your PIN\""),
            "usePattern" to IphoneFirstRunWords.useOther(pattern = false), "usePin" to IphoneFirstRunWords.useOther(pattern = true),
            "forgotPin" to IphoneFirstRunWords.forgot(pattern = false), "resetTitle" to repairTitle(RepairReason.FORGOT),

            "photos" to GalleryWords.PHOTOS, "audio" to tab("AUDIO", "Audio"), "files" to tab("FILES", "Files"), "notes" to tab("NOTES", "Notes"),
            "search" to GalleryWords.SEARCH, "vault" to VaultWords.TITLE, "more" to GalleryWords.MORE, "lock" to GalleryWords.LOCK,
            "close" to OnboardingText.HOW_CLOSE, "done" to GalleryWords.DONE, "cancel" to CANCEL, "save" to GalleryWords.SAVE,
            "delete" to GalleryWords.DELETE, "undo" to GalleryWords.UNDO, "share" to GalleryWords.SHARE, "info" to GalleryWords.INFO,
            "select" to GalleryWords.SELECT, "selectAll" to GalleryWords.SELECT_ALL, "selectNone" to GalleryWords.SELECT_NONE,
            "selectItems" to GalleryWords.selected(0), "oneSelected" to GalleryWords.selected(1), "sort" to GalleryWords.SORT,
            "create" to GalleryWords.CREATE, "nothingMatches" to SearchText.results(0), "recentlyDeleted" to GalleryWords.RECENTLY_DELETED,

            "importPhotos" to GalleryWords.IMPORT, "camera" to GalleryWords.CAMERA, "emptyVault" to GalleryWords.EMPTY_VAULT,
            "getStarted" to IphoneGuideWords.TITLE,
            "onePhoto" to In("shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosGallery.kt", "label = (if (video) \"Video\" else \"Photo\") + (if (item.favourite) \", favourite\""),
            "oneVideo" to In("shared/src/iosMain/kotlin/com/cairnlabs/core/session/IosGallery.kt", "label = (if (video) \"Video\" else \"Photo\") + (if (item.favourite) \", favourite\""),
            "originals" to GalleryWords.ORIGINALS_IN_PHOTOS, "show" to GalleryWords.SHOW, "zoomIn" to GalleryWords.ZOOM_IN, "zoomOut" to GalleryWords.ZOOM_OUT,
            "dates" to FilterText.DATES, "newAlbum" to GalleryWords.NEW_ALBUM, "albumName" to GalleryWords.ALBUM_NAME, "emptyAlbum" to GalleryWords.EMPTY_ALBUM,
            "addToAlbum" to GalleryWords.ADD_TO_ALBUM,
            "memory" to In("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/MemoriesScreens.kt", "\"Memory: \${memoryName(memory)}, "),
            "pause" to tab("PAUSE", "Pause"), "play" to tab("PLAY", "Play"),
            "cameraSettings" to In("iosApp/Cairn/Camera/CameraScreen.swift", "RoundGlassButton(name: \"Camera Settings\""),

            "favourite" to GalleryWords.FAVOURITE, "unfavourite" to GalleryWords.UNFAVOURITE, "edit" to GalleryWords.EDIT, "rotate" to GalleryWords.ROTATE,
            "reset" to GalleryWords.RESET, "cover" to iphoneCase(COVER_TOOL), "discard" to GalleryWords.DISCARD, "slideshow" to GalleryWords.SLIDESHOW,
            "saveToDevice" to GalleryWords.SAVE_TO_DEVICE, "autoDelete" to GalleryWords.AUTO_DELETE, "shareOne" to GalleryWords.shareTitle(1, video = false),

            "record" to tab("RECORD", "Record"), "addSounds" to tab("ADD_SOUNDS", "Add Sound Files"), "noRecordings" to tab("NO_RECORDINGS", "No recordings yet"),
            "newRecording" to tab("NEW_RECORDING", "New Recording"), "name" to GalleryWords.NAME, "stopAndSave" to tab("STOP_AND_SAVE", "Stop and Save"),
            "addNote" to GalleryWords.ADD_A_NOTE,

            "docScan" to tab("DOC_SCAN", "Doc Scan"), "addFiles" to tab("ADD_FILES", "Add Files From This Phone"), "newFolder" to tab("NEW_FOLDER", "New Folder"),
            "folderName" to tab("FOLDER_NAME", "Folder name"),

            "newNote" to tab("NEW_NOTE", "New Note"), "newChecklist" to tab("NEW_CHECKLIST", "New Checklist"), "noNotes" to tab("NO_NOTES", "No notes yet"),
            "journal" to tab("JOURNAL", "Journal"), "today" to journalButtonLabel(100, 100), "noteTitle" to tab("TITLE", "Title"), "noteText" to tab("NOTE", "Note"),
            "addItem" to tab("ADD_ITEM", "Add Item"), "item" to tab("ITEM", "Item"), "attach" to tab("ATTACH", "Attach"),
            "saveAndClose" to tab("SAVE_AND_CLOSE", "Save and Close"),

            "backup" to VaultWords.BACKUP, "howBackupsWork" to VaultWords.HOW_BACKUPS_WORK, "lockPage" to VaultWords.LOCK,
            "changePin" to VaultWords.changeRow(pattern = false), "privacy" to VaultWords.PRIVACY, "storage" to VaultWords.STORAGE,
            "findDuplicates" to VaultWords.FIND_DUPLICATES, "checkAgainDuplicates" to VaultWords.CHECK_AGAIN, "findSimilar" to iphoneCase(SimilarPhotosModel.FIND),
            "history" to VaultWords.HISTORY, "about" to VaultWords.ABOUT, "help" to VaultWords.HELP,
            "policy" to VaultWords.PRIVACY_POLICY, "licences" to VaultWords.LICENCES,

            "smart" to IphoneSmartWords.TITLE, "smartIntro" to IphoneSmartWords.INTRO_TITLE, "smartChoose" to IphoneSmartWords.CHOOSE,
            "smartWhere" to iphoneCase(WHERE_TITLE), "smartDownloads" to iphoneCase(DOWNLOADS_TITLE), "smartFound" to iphoneCase(DELETE_FOUND),
            "categories" to IphoneSmartWords.CATEGORIES, "people" to IphoneSmartWords.PEOPLE,

            "decoyRow" to VaultWords.DECOY_ROW, "decoyTitle" to VaultWords.DECOY_TITLE, "decoyBegin" to VaultWords.DECOY_BEGIN,
            "decoyKind" to VaultWords.DECOY_KIND_TITLE, "kindPin" to VaultWords.KIND_PIN, "decoyPin" to setup(SecretPurpose.DECOY, false),
            "decoyReady" to VaultWords.DECOY_READY, "openDecoy" to VaultWords.OPEN_DECOY,
            "duressRow" to VaultWords.duressRow(UnlockKind.PIN), "duressIntro" to VaultWords.duressIntro(UnlockKind.PIN),
        )
    }

    @Test
    fun everyWordTheWalkLooksForIsAWordOfTheApp() {
        assertEquals(app.keys, labels.keys, "Labels.swift and this test's list do not name the same words")
        val wrong = labels.mapNotNull { (name, words) ->
            when (val real = app.getValue(name)) {
                is In -> if (real.piece in text(real.file) && "\"$words" in real.piece) null else "$name: \"$words\" is not in ${real.file}"
                // Its own name comes with the piece that brings the page (Owner, 2026-12-29).
                else -> if (real == words || name == "smart" && !root.resolve("iosApp/Cairn/Find/SmartDownloadsPage.swift").exists()) null
                else "$name: the walk looks for \"$words\", the app says \"$real\""
            }
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun onlyTheLabelsFileNamesTheAppsButtonsAndEachIsUsed() {
        val others = listOf("Walk.swift", "Steps.swift", "ClickThrough.swift").joinToString("\n") { walkFile(it) }
        assertEquals(setOf("Labels.swift", "Walk.swift", "Steps.swift", "ClickThrough.swift"), folder.list()!!.toSet())
        val calls = Regex("\\b(?:tap|tapIfThere|wait|find|answer|titled|openTab|visit|type\\([^,\n]*, into:)\\(?[ ]*\"([^\"\\\\\n]*)\"").findAll(others).map { it.groupValues[1] }.toSet()
        // What the walk itself typed and looks for again.
        assertEquals(emptySet(), calls - setOf("Weekend", "Click sound", "Papers", "Quince jam", "Walnut secret", "Garden plan", "Packing"))
        val unused = labels.keys.filterNot { Regex("\\bL\\.$it\\b").containsMatchIn(others) }
        assertEquals(emptyList(), unused, "words nothing looks for")
    }

    @Test
    fun theAppIsStartedAsAnOwnerStartsItAndHasNoHookForTheWalk() {
        val all = listOf("Walk.swift", "Steps.swift", "ClickThrough.swift").joinToString("\n") { walkFile(it) }
        assertEquals(1, Regex("launchArguments").findAll(all).count())
        assertTrue("app.launchArguments = largest ? Walk.largestText : []" in all)
        assertTrue("largestText = [\"-UIPreferredContentSizeCategoryName\", \"UICTContentSizeCategoryAccessibilityXXXL\"]" in all)
        assertFalse("launchEnvironment" in all)
        assertFalse("autoCheck" in all)
        // Nothing that turns on a download, sets a duress PIN, or deletes for good.
        for (never in listOf("Turn On", "Delete Now", "Empty Recently", "Remove for Good", "Set a Duress")) assertFalse(never in all, never)
        val app = root.resolve("iosApp/Cairn").walkTopDown().filter { it.extension == "swift" }.toList() +
            root.resolve("shared/src/iosMain").walkTopDown().filter { it.extension == "kt" }
        assertTrue(app.size > 50)
        for (file in app) {
            val code = file.readText()
            for (hook in listOf("CLICKS_", "XCTest", "CairnUITests", "UITEST", "uiTesting")) assertFalse(hook in code, "${file.name}: $hook")
        }
    }

    @Test
    fun theTwelveWordsAreNeverReadNorPictured() {
        val walk = walkFile("Walk.swift")
        val steps = walkFile("Steps.swift")
        val click = walkFile("ClickThrough.swift")
        fun body(file: String, name: String) = file.substringAfter("func $name(").substringBefore("\n    }\n")
        assertTrue("guard !secret, alive(), !wordsPageIsUp() else { return }" in body(walk, "picture"))
        assertTrue("guard !secret, !wordsPageIsUp()" in body(walk, "writeTree"))
        val look = body(walk, "look")
        assertTrue(look.indexOf("guard !secret, alive()") in 0 until look.indexOf("picture(name)"))
        assertTrue(look.indexOf("if wordsPageIsUp() {") in 0 until look.indexOf("picture(name)"))
        // Every picture is made in one place.
        assertEquals(1, Regex("\\.screenshot\\(\\)").findAll(walk + steps + click).count())
        assertEquals(1, Regex("debugDescription").findAll(walk + steps + click).count())
        assertFalse(Regex("\\bprint\\(|NSLog|os_log|Logger").containsMatchIn(walk + steps + click))
        val words = body(steps, "passWords")
        assertTrue(words.indexOf("secret = true") in 0 until words.indexOf("L.showWords"))
        assertTrue(words.indexOf("secret = false") > words.indexOf("guard gone == 3"))
        assertEquals(1, Regex("L\\.showWords").findAll(steps + click).count())
        assertEquals(1, Regex("secret = false").findAll(steps + click).count())
        // The page with the words, reached from the Vault, is not opened.
        assertFalse(VaultWords.WORDS_ROW in labels.values)
        // Xcode's own pictures and films are off: they would show the words, and a film puts the app's cover up.
        val scheme = text("iosApp/project.yml").substringAfter("\n  CairnClicks:\n")
        assertTrue("captureScreenshotsAutomatically: false" in scheme)
        assertTrue("preferredScreenCaptureFormat: screenshots" in scheme)
        assertFalse("recordVideo" in text("tools/ios_clicks.py"))
    }

    @Test
    fun theWalkIsNotInTheAppAndRunsLastAndOnlyWhenAskedFor() {
        val project = text("iosApp/project.yml")
        val target = project.substringAfter("\n  CairnUITests:\n").substringBefore("\nschemes:")
        assertTrue("type: bundle.ui-testing" in target)
        assertTrue("- path: CairnUITests" in target)
        assertFalse("CairnUITests" in project.substringAfter("\n  Cairn:\n").substringBefore("\n  # The click-through"))
        assertEquals(listOf("CairnClicks"), Regex("(?m)^ {2}(\\w+):$").findAll(project.substringAfter("\nschemes:\n")).map { it.groupValues[1] }.toList())

        val flow = text("codemagic.yaml").substringAfter("\n  ios-app:\n").substringBefore("\n  ios-boards:\n")
        val input = flow.substringAfter("inputs:").substringBefore("environment:")
        assertTrue("type: choice" in input && "default: none" in input)
        val step = flow.substringAfter("- name: Click through the app").substringBefore("artifacts:")
        assertTrue(step.lines().drop(1).first().trim() == "ignore_failure: true")
        assertTrue("[ \"\$CLICKS\" = none ]; then echo \"Not asked for.\"; exit 0" in step)
        assertTrue(step.indexOf("exit 0") < step.indexOf("tools/ios_clicks.py"))
        assertFalse("- name:" in step, "the walk is not the last step")
        assertTrue(flow.indexOf("Cairn-dev.ipa Payload") in 0 until flow.indexOf("- name: Click through the app"))
        assertEquals(1, Regex("ios_clicks\\.py \"").findAll(text("codemagic.yaml")).count())
        // The build with the .ipa uses the app's own scheme.
        assertFalse("CairnClicks" in flow)

        // Every wait of the script ends, and all of it before Codemagic's own limit, which would lose the .ipa.
        val script = text("tools/ios_clicks.py")
        val total = Regex("TOTAL_LIMIT = (\\d+) \\* 60").find(script)!!.groupValues[1].toInt()
        val whole = Regex("max_build_duration: (\\d+)").find(flow)!!.groupValues[1].toInt()
        assertTrue(whole - total >= 30, "$total of $whole minutes")
        for (call in script.lines().filter { "subprocess.run(" in it }) assertTrue("timeout" in script.substringAfter(call.trim()).take(260) || "timeout" in call, call)
        assertFalse(Regex("urllib|requests|http://|https://|socket").containsMatchIn(script))
        // The sizes are in the script; the walk knows no phone.
        assertFalse(Regex("iPhone (SE|1[0-9]|Air|Duo)").containsMatchIn(walkFile("Walk.swift") + walkFile("Steps.swift") + walkFile("ClickThrough.swift")))
    }
}
