package com.cairnlabs.core.session

import com.cairnlabs.core.SmartPause
import com.cairnlabs.core.format.v2.SmartShard
import com.cairnlabs.core.smart.SmartProgress
import com.cairnlabs.core.ui.IphoneSmartWords
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Smart features' SwiftUI pages on iPhone (2026-12-25), read as text (Swift and Kotlin/Native cannot be compiled on a PC):
 * - every Kotlin name the pages call exists, with its first argument label, so a rename breaks here and not on the Mac;
 * - names are typed with no autocorrection and no Writing Tools (iPhone rule 2), and the typed text goes with its page;
 * - copying goes only through Kotlin's `copyText` (this phone's pasteboard only), never Swift's pasteboard;
 * - Read Now lets go of the screen and auto-lock when its page goes, and holds them only while there is reading to do;
 * - Swift keeps no text of a PDF or a recording in its own state; Kotlin lets go of it, and of the face pictures, at the lock;
 * - the words give the iPhone's own model sizes and say nothing about screenshots (iPhone rule 4).
 */
class IosSmartScreensSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val bridges = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/session")
    private val smartDir = root.resolve("iosApp/Cairn/Smart")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val swift: Map<String, String> by lazy {
        smartDir.listFiles { f -> f.name.endsWith(".swift") }!!.associate { it.name to code(it) }
    }

    private fun swiftFile(path: String) = code(root.resolve("iosApp/Cairn/$path"))

    private fun kotlinClass(file: String, name: String): String =
        code(bridges.resolve("$file.kt")).substringAfter("class $name internal constructor").substringBefore("\n}\n")

    private val words: String by lazy {
        code(root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/IphoneSmartWords.kt")).substringAfter("object IphoneSmartWords")
    }

    /** Every `receiver.member` and `receiver.member(label: …)` in [text] is in the Kotlin [body]. */
    private fun assertCalls(where: String, text: String, receiver: String, body: String) {
        var found = 0
        for (m in Regex("(?<![\\w.])${Regex.escape(receiver)}\\.(\\w+)(\\((\\w+):|\\()?").findAll(text.replace(Regex("systemImage: \"[^\"]*\""), ""))) {
            found++
            val member = m.groupValues[1]
            val label = m.groupValues[3]
            val labels = Regex("\\bfun $member\\((\\w*)").findAll(body).map { it.groupValues[1] }.toList()
            val property = Regex("\\bva[lr] $member\\b").containsMatchIn(body)
            assertTrue(labels.isNotEmpty() || property, "$where: $receiver.$member is not in Kotlin")
            if (label.isNotEmpty()) assertTrue(label in labels, "$where: $receiver.$member's first label $label is not one of $labels")
        }
        assertTrue(found > 0, "$where: no $receiver. calls found")
    }

    /** The host's own lock listener, the one that wipes what Smart features found (after `setReadNow`). */
    private fun lockBlock(host: String): String =
        host.substringAfter("override fun setReadNow(").substringAfter("lock.manager.addLockListener {").substringBefore("\n    }\n")

    @Test
    fun theSmartPagesAreInTheAppTarget() {
        assertEquals(setOf("SmartPages.swift", "CategoriesPage.swift", "PeoplePage.swift", "ShownTextScreen.swift"), swift.keys)
        val project = root.resolve("iosApp/project.yml").readText()
        // XcodeGen takes every file under Cairn/ but those it excludes.
        assertTrue(Regex("sources:\\s*\\n\\s*- path: Cairn\\b").containsMatchIn(project))
        assertFalse("Smart" in project.substringAfter("excludes:").substringBefore("dependencies:"))
    }

    @Test
    fun everyKotlinNameTheSmartPagesUseExists() {
        val smart = kotlinClass("IosSmart", "IosSmart")
        val categories = kotlinClass("IosSmart", "IosCategories")
        val people = kotlinClass("IosSmart", "IosPeople")
        val shown = kotlinClass("IosSmart", "IosShownText")
        val vaultTab = kotlinClass("IosVaultTab", "IosVaultTab")
        val gallery = kotlinClass("IosGallery", "IosGallery")
        val pages = swift.getValue("SmartPages.swift")
        assertCalls("SmartPages", pages, "smart", smart)
        assertCalls("CategoriesPage", swift.getValue("CategoriesPage.swift"), "model", categories)
        assertCalls("PeoplePage", swift.getValue("PeoplePage.swift"), "people", people)
        assertCalls("ShownTextScreen", swift.getValue("ShownTextScreen.swift"), "text", shown)
        assertCalls("SmartPages", pages, "gallery", gallery)
        for ((name, text) in swift) {
            for (m in Regex("box\\.session\\.(open\\w+)\\(\\)").findAll(text)) {
                assertTrue(Regex("\\bfun ${m.groupValues[1]}\\(\\)").containsMatchIn(vaultTab), "$name: ${m.value}")
            }
            for (m in Regex("box\\.session\\.(turnOnAll|introPoints)").findAll(text)) {
                assertTrue(Regex("\\b(fun|val) ${m.groupValues[1]}\\b").containsMatchIn(smart), "$name: ${m.value}")
            }
        }
        // The fields the pages read on the rows Kotlin hands them.
        for ((cls, fields) in mapOf(
            "IosSmartFeature" to listOf("key", "title", "detail", "symbol", "on", "fraction"),
            "IosReadNowLine" to listOf("key", "title", "value", "fraction", "note"),
            "IosCategoryRow" to listOf("name", "detail", "opens"),
            "IosPersonTile" to listOf("key", "name", "photosText", "hidden", "spoken"),
            "IosTextSection" to listOf("key", "title", "lines"),
            "IosTextLine" to listOf("key", "time", "text"),
        )) {
            val made = code(bridges.resolve("IosSmart.kt")).substringAfter("class $cls internal constructor(").substringBefore(")\n")
            for (f in fields) assertTrue(Regex("val $f\\b").containsMatchIn(made), "$cls.$f")
        }
        // Where the other screens reach them.
        assertTrue("fun openPdfText()" in kotlinClass("IosFilesTab", "IosFilesTab"))
        assertTrue("tab.openPdfText()" in swiftFile("Files/ReaderScreen.swift"))
        val audio = kotlinClass("IosAudioTab", "IosAudioTab")
        assertTrue("fun openTranscript(key: String)" in audio && "val showsText" in audio)
        assertTrue("tab.openTranscript(key: key)" in swiftFile("Audio/AudioScreen.swift"))
        assertTrue("fun takeAskedSearch()" in kotlinClass("IosGallery", "IosPhotosTab"))
        assertTrue("tab.takeAskedSearch()" in swiftFile("Photos/PhotosScreen.swift"))
        // From an open album too: its screen closes the album (so it pops) and the grid under it takes the words.
        val photos = swiftFile("Photos/PhotosScreen.swift")
        assertFalse("guard !inAlbum, let asked" in photos)
        assertTrue("tab.closeAlbumIfSearchAsked()" in photos && ".onAppear { takeAskedSearch() }" in photos)
        assertTrue("fun closeAlbumIfSearchAsked()" in kotlinClass("IosGallery", "IosPhotosTab"))
        val vault = swiftFile("Vault/VaultScreen.swift")
        for (page in listOf(".smart:", ".smartIntro:", ".readNow:", ".categories:", ".people:")) assertTrue("case $page" in vault, page)
        assertTrue("asksForSmartPage: gallery.asksForSmartPage" in swiftFile("Photos/PhotosHome.swift"))
        assertTrue("val smartValue" in vaultTab)
    }

    @Test
    fun everySmartWordExists() {
        val others = mapOf(
            "VaultScreen.swift" to swiftFile("Vault/VaultScreen.swift"),
            "ReaderScreen.swift" to swiftFile("Files/ReaderScreen.swift"),
            "AudioScreen.swift" to swiftFile("Audio/AudioScreen.swift"),
        )
        for ((name, text) in swift + others) {
            for (m in Regex("(?<![\\w.])S\\.(\\w+)(\\((\\w+):)?").findAll(text)) {
                val member = m.groupValues[1]
                assertTrue(Regex("\\b(const val|val|fun) $member\\b").containsMatchIn(words), "$name: S.$member")
                if (m.groupValues[3].isNotEmpty()) assertTrue(Regex("\\bfun $member\\(${m.groupValues[3]}\\b").containsMatchIn(words), "$name: ${m.value}")
            }
        }
    }

    @Test
    fun namesAreTypedPrivately() {
        for (file in listOf("CategoriesPage.swift", "PeoplePage.swift")) {
            val text = swift.getValue(file)
            val fields = Regex("TextField\\(").findAll(text).count()
            assertTrue(fields > 0, file)
            assertTrue(Regex("\\.autocorrectionDisabled\\(\\)").findAll(text).count() >= fields, "$file: no autocorrection or suggestions")
            assertTrue(Regex("\\.writingToolsBehavior\\(\\.disabled\\)").findAll(text).count() >= fields, "$file: no Writing Tools")
            // The typed text goes with the page or the sheet.
            assertTrue(".onDisappear { name = \"\" }" in text, "$file: the typed name is let go")
        }
        val sheet = swift.getValue("PeoplePage.swift").substringAfter("private struct NameSheet")
        assertTrue(".privacySensitive()" in sheet.substringAfter("TextField(").substringBefore(".onSubmit"))
        assertTrue(".prefix(limit)" in sheet, "at most SmartPeople.MAX_NAME characters")
        // The sheet is given only the person's key, and reads the name from Kotlin as it appears.
        val page = swift.getValue("PeoplePage.swift")
        assertTrue("name = people.nameOf(key: key) ?? \"\"" in sheet)
        assertFalse("let start:" in sheet || "let name: String?" in page.substringAfter("private struct Naming").substringBefore("}"))
        assertTrue(".privacySensitive()" in swift.getValue("CategoriesPage.swift").substringAfter("TextField(").substringBefore(".onSubmit"))
        for (text in swift.values) assertFalse("SecureField" in text || "UITextField" in text)
    }

    @Test
    fun copyingGoesOnlyThroughKotlin() {
        for ((name, text) in swift) {
            for (banned in listOf(
                "UIPasteboard", ".textSelection(", "UserDefaults", "@AppStorage", "@SceneStorage", "print(", "NSLog", "os_log",
                "Logger(", "FileManager", "write(to", "URLSession", "NSUserActivity", ".userActivity(",
            )) {
                assertFalse(banned in text, "$name: $banned")
            }
        }
        val screen = swift.getValue("ShownTextScreen.swift")
        assertTrue("text.clipLine(key: line.key)" in screen)
        assertTrue("text.clipAll()" in screen)
        val shown = kotlinClass("IosSmart", "IosShownText")
        val line = shown.substringAfter("fun clipLine(").substringBefore("\n    }")
        val all = shown.substringAfter("fun clipAll(").substringBefore("\n    }")
        assertTrue("host.copyText(line.text)" in line)
        assertTrue("host.copyText(text)" in all)
        // Copy All stops at 128K characters, as Android's, and says so.
        assertTrue("TranscriptText.all(recordingLines)" in all && "PdfShownText.all(pdfPages)" in all)
        assertTrue("IphoneSmartWords.COPIED_PART" in all)
        // A failed copy from a recording says so, not "from this PDF".
        assertTrue("told(said)" in line && "told(said)" in all)
        val told = shown.substringAfter("private fun told(").substringBefore("\n\n")
        assertTrue("recording && said == com.cairnlabs.core.COPY_PDF_TEXT_FAILED" in told && "IphoneSmartWords.RECORDING_COPY_FAILED" in told)
        assertTrue("recording" in IphoneSmartWords.RECORDING_COPY_FAILED && "PDF" !in IphoneSmartWords.RECORDING_COPY_FAILED)
        assertFalse("UIPasteboard" in code(bridges.resolve("IosSmart.kt")))
        assertEquals(128 * 1024, com.cairnlabs.core.smart.speech.TranscriptText.MAX_COPY_CHARS)
        assertEquals(128 * 1024, com.cairnlabs.core.smart.text.PdfShownText.MAX_COPY_CHARS)
    }

    @Test
    fun readNowLetsGoWhenItsPageGoes() {
        val page = swift.getValue("SmartPages.swift").substringAfter("private struct ReadNowBody")
        assertTrue(".onAppear { smart.setReadNowShown(on: true) }" in page)
        assertTrue(".onDisappear { smart.setReadNowShown(on: false) }" in page)
        assertTrue("Color.black" in swift.getValue("SmartPages.swift").substringAfter("struct ReadNowPage").substringBefore("private struct ReadNowBody"))
        val smart = kotlinClass("IosSmart", "IosSmart")
        val shownSet = smart.substringAfter("fun setReadNowShown(").substringBefore("\n    }")
        assertTrue("host.setReadNow(false)" in shownSet, "off when the page goes")
        val apply = smart.substringAfter("private fun applyReadNow()").substringBefore("\n    }")
        assertTrue("host.setReadNow(readNowHolds())" in apply, "only while something is really read or downloaded")
        val close = smart.substringAfter("fun close()").substringBefore("\n    }")
        assertTrue("setReadNowShown(false)" in close)
        // The host lets go of both at every lock (existing): Read now's idle hold and iOS's idle timer.
        val host = code(root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/IosAppHost.kt"))
        assertTrue("runCatching { readNow.off() }" in lockBlock(host))
    }

    @Test
    fun swiftKeepsNoTextOfItsOwn() {
        val allowed = setOf("box", "name", "naming", "showHidden", "loader", "shownText")
        val state = Regex("@State\\s+private\\s+var\\s+(\\w+)\\s*(?::\\s*([^=\\n]+))?")
        for ((name, text) in swift + mapOf("ReaderScreen.swift" to swiftFile("Files/ReaderScreen.swift"), "AudioScreen.swift" to swiftFile("Audio/AudioScreen.swift"))) {
            for (m in state.findAll(text)) {
                val type = m.groupValues[2]
                assertFalse("IosText" in type || "PdfPage" in type || "Transcript" in type, "$name: ${m.value}")
                if (name in swift) assertTrue(m.groupValues[1] in allowed, "$name: ${m.value}")
            }
        }
        assertTrue("@State private var shownText: SessionBox<IosShownText>?" in swiftFile("Files/ReaderScreen.swift"))
        assertTrue(".onDisappear { box.close() }" in swift.getValue("ShownTextScreen.swift"))
        assertTrue(".privacySensitive()" in swift.getValue("ShownTextScreen.swift"))
        // Kotlin lets go of the text when the sheet goes, and at the lock before it has gone.
        val shown = kotlinClass("IosSmart", "IosShownText")
        assertTrue("host.addLockListener { close() }" in shown)
        val close = shown.substringAfter("fun close()").substringBefore("\n    }")
        for (part in listOf("unlisten()", "sections = null", "pdfPages = emptyList()", "recordingLines = emptyList()")) assertTrue(part in close, part)
        // An answer after a lock is dropped.
        assertTrue("if (!live) return@transcript" in shown && "if (!live) return@pdfText" in shown)
    }

    @Test
    fun facePicturesAreErasedAndNothingIsAFile() {
        val host = code(root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/IosAppHost.kt"))
        val crop = host.substringAfter("internal fun swiftFaceCrop(").substringBefore("private fun cropFace(")
        assertTrue("faceUiCrops.remove(image)) image.erase()" in crop, "erased when let go of")
        assertTrue("image?.erase()" in crop, "erased when it comes too late")
        assertTrue("ErasableImage.fromArgb(px, FACE_CROP_PX)" in crop && "px.fill(0)" in crop && "drawFace(vault, item, face, px)" in crop)
        val draw = host.substringAfter("private fun drawFace(").substringBefore("private fun previewPixels(")
        assertTrue(Regex("finally \\{\\s*img\\.wipe\\(\\)").containsMatchIn(draw), "the decoded photo or preview is wiped")
        for (banned in listOf("NSTemporaryDirectory", "writeToFile", "writeToURL", "NSFileManager", "fopen", "NSUserDefaults")) {
            assertFalse(banned in crop, banned)
        }
        val forget = host.substringAfter("private fun forgetFaces()").substringBefore("\n    }")
        assertTrue("faceUiCrops.forEach { it.erase() }" in forget && "faceUiCrops.clear()" in forget)
        val lock = lockBlock(host)
        assertTrue("com.cairnlabs.core.find.ItemSearch.pictureWords = null" in lock && "pictureWords.wipe()" in lock)
        assertTrue("photosSearchAsked = null" in lock)
        val image = code(root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/media/ErasableImage.kt"))
        val fromArgb = image.substringAfter("fun fromArgb(").substringBefore("private fun wrap(")
        assertTrue("malloc(" in fromArgb && "wrap(pixels" in fromArgb)
    }

    @Test
    fun smartSearchJoinsTheTabsSearches() {
        for (file in listOf("Photos/PhotosScreen.swift", "Files/FilesScreen.swift", "Notes/NotesScreen.swift", "Audio/AudioScreen.swift")) {
            val text = swiftFile(file)
            assertTrue("prompt: gallery.searchPrompt(plain: W.SEARCH))" in text, file)
            assertTrue(".searchSuggestions { SmartShortcut(gallery: gallery, typed: searchText) }" in text, file)
        }
        val photos = kotlinClass("IosGallery", "IosPhotosTab")
        assertTrue("smartSearch.photos(terms) { if (!closed) model.refresh() }" in photos)
        assertTrue("smartSearch.stop()" in photos.substringAfter("fun close()"))
        val notes = kotlinClass("IosNotesTab", "IosNotesTab")
        assertTrue("smartSearch.notes(terms) { refresh() }" in notes)
        val search = code(bridges.resolve("IosSmart.kt")).substringAfter("internal class IosSmartSearch")
        assertTrue("SETTLE_MS = 350L" in search, "one encoding per search, as Android")
        assertTrue("host.searchByMeaning(vault, terms)" in search && "host.searchNoteText(vault, terms)" in search)
    }

    @Test
    fun theWordsAreTheIphonesOwn() {
        // The iPhone's own download sizes (ModelList's iPhone list), each a one-time download (Owner 2026-12-25).
        assertTrue("Its model is a one-time download of 113 MB, kept on this phone." in IphoneSmartWords.PHOTO_SEARCH_HOW)
        assertTrue("Its models are a one-time download of 66 MB, kept on this phone." in IphoneSmartWords.FACES_HOW)
        assertTrue("Its model is a one-time download of 74 MB, kept on this phone." in IphoneSmartWords.SPEECH_HOW)
        val mb = listOf(IphoneSmartWords.PHOTO_SEARCH_SIZE, IphoneSmartWords.FACES_SIZE, IphoneSmartWords.SPEECH_SIZE).sumOf { it.removeSuffix(" MB").toInt() }
        assertEquals("$mb MB", IphoneSmartWords.ALL_SIZES)
        assertEquals("253 MB", IphoneSmartWords.ALL_SIZES)
        val all = code(root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core/ui/IphoneSmartWords.kt"))
        for (banned in listOf("77 MB", "130 MB", "battery saver", "Drive backup and sync")) assertFalse(banned in all, banned)
        for (banned in listOf("built into the app", "nothing is downloaded", "settings > smart")) assertFalse(banned in all.lowercase(), banned)
        // Off until turned on in Vault > Smart Features, each a one-time download of its size (the onboarding page).
        val off = IphoneSmartWords.INTRO_POINTS.single { it.title.startsWith("Off Until") }.detail.orEmpty()
        assertEquals(
            "Every feature is off until you turn it on, here or in Vault > Smart Search. Each is a one-time download: " +
                "photo search 113 MB, face grouping 66 MB, speech to text 74 MB. Finding colours needs none.",
            off,
        )
        assertFalse(IphoneSmartWords.INTRO_POINTS.any { "Built" in it.title })
        assertTrue("Nothing of yours is sent anywhere" in IphoneSmartWords.INTRO_POINTS.single { it.title.startsWith("Stays") }.detail.orEmpty())
        assertTrue("remove the downloaded models in Vault > Smart Search" in IphoneSmartWords.FREE)
        assertTrue("its model is downloaded once" in IphoneSmartWords.HOW && "nothing of yours is sent anywhere" in IphoneSmartWords.HOW)
        assertTrue("Models come once, over an encrypted connection" in IphoneSmartWords.FOOTER)
        for ((name, text) in swift + ("IphoneSmartWords.kt" to all)) assertFalse("screenshot" in text.lowercase(), "$name: iPhone rule 4")
        assertTrue("Low Power Mode" in IphoneSmartWords.FOOTER)
        // The owner's rule for both phones (2026-12-24): automatic backups and sync wait on a low battery too, as Android says.
        assertTrue("automatic backups and sync with your other phones pause too" in IphoneSmartWords.FOOTER)
        assertTrue("A backup or restore you start yourself still runs." in IphoneSmartWords.FOOTER)
        assertTrue("automatic backups and sync with your other phones" in IphoneSmartWords.BATTERY)
        assertEquals("Smart Search", IphoneSmartWords.TITLE)
        assertEquals("Turn On Smart Search", IphoneSmartWords.TURN_ON_ALL)
        assertEquals("Read Now", IphoneSmartWords.READ_NOW)
        assertNull(IphoneSmartWords.pauseLine(null))
        assertEquals(IphoneSmartWords.BATTERY, IphoneSmartWords.pauseLine(SmartPause.BATTERY_LOW))
        // No reading of words in photos on iPhone: the introduction promises none.
        assertFalse(IphoneSmartWords.INTRO_POINTS.any { "Words in photos" in it.title })
    }

    @Test
    fun aFeaturesLineSaysHowFarItIs() {
        val how = IphoneSmartWords.PHOTO_SEARCH_HOW
        assertEquals(how, IphoneSmartWords.detail(false, SmartProgress(SmartShard.KIND_IMAGE_VECTORS, 3, 10, true), how, "Reading"))
        assertEquals("Reading: 3 of 10 photos.\n$how", IphoneSmartWords.detail(true, SmartProgress(SmartShard.KIND_IMAGE_VECTORS, 3, 10, true), how, "Reading"))
        assertEquals("All 1 recording done.\n$how", IphoneSmartWords.detail(true, SmartProgress(SmartShard.KIND_TRANSCRIPTS, 1, 1, false), how, "x", recordings = true))
        assertEquals("—", IphoneSmartWords.readValue(null, recordings = false))
        assertEquals("All 4 recordings", IphoneSmartWords.readValue(SmartProgress(SmartShard.KIND_TRANSCRIPTS, 4, 4, false), recordings = true))
        assertEquals("Smart Search: photos, words, notes", IphoneSmartWords.searchHint(emptyList()))
        assertEquals("Smart Search · 2 of 9 photos ready", IphoneSmartWords.searchHint(listOf(SmartProgress(SmartShard.KIND_IMAGE_VECTORS, 2, 9, true))))
    }
}
