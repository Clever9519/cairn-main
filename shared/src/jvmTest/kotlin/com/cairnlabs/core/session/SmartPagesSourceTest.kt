package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the smart bridges and their SwiftUI pages must hold that no unit test on this computer can run. */
class SmartPagesSourceTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { it.resolve("iosApp").isDirectory }
    private val shared = root.resolve("shared/src")
    private fun kotlin(path: String) = shared.resolve(path).readText()
    private fun swift(name: String) = root.resolve("iosApp/Cairn/Smart/$name.swift").readText()
    private val smart = kotlin("iosMain/kotlin/com/cairnlabs/core/session/IosSmart.kt")

    /** F2: a decoy must not learn of another area's download, so one class alone asks the host. */
    @Test
    fun onlySeenDownloadsAsksForADownload() {
        val session = listOf("iosMain", "iosLogic").flatMap { shared.resolve("$it/kotlin/com/cairnlabs/core/session").walk().filter { f -> f.extension == "kt" } }
        val asks = Regex("""host(\.|::)modelDownload\b|vault\.smartFeatures\(host""")
        // The one line an older test holds word for word: there it can only let go of the screen sooner, after SeenDownloads said yes.
        val alsoAsked = "ReadNow.holds(seen.features(), host.smartReading, host.smartPause) && ReadNow.holds(com.cairnlabs.core.smartFeatures(host), host.smartReading, host.smartPause)"
        // The search field's line takes only how far the reading is, never a download.
        val onlyProgress = "com.cairnlabs.core.smartFeatures(host).mapNotNull { it.progress }"
        for (one in listOf(alsoAsked, onlyProgress)) assertEquals(1, smart.split(one).size - 1, one)
        assertEquals(listOf("SeenDownloads.kt"), session.filter { asks.containsMatchIn(it.readText().replace(alsoAsked, "").replace(onlyProgress, "")) }.map { it.name })
        assertTrue("SeenDownloads.of(host, vault, full = { host.modelNoRoom(it) }) { !host.smartInstallShown(vault) }" in smart)
        val stops = session.filter { "cancelModelDownload(" in it.readText() }.map { it.name }.toSet()
        assertTrue(stops.all { it in setOf("SeenDownloads.kt", "IosSmart.kt") }, "$stops")
        assertTrue("featureOf(key)?.takeIf { on || seen.mayStop(it) }" in smart)
    }

    /** F4: what a page holds of the vault goes inside the lock. */
    @Test
    fun namesAndPicturesGoInsideTheLock() {
        for (name in listOf("IosPeople", "IosCategories", "IosShownText")) {
            val body = smart.substringAfter("class $name internal constructor").substringBefore("\n}\n")
            assertTrue("private val unlisten: () -> Unit = host.addLockListener { close() }" in body, name)
            assertTrue("unlisten()" in body.substringAfterLast("fun close()"), name)
        }
        val people = smart.substringAfter("class IosPeople internal constructor").substringBefore("\n}\n").substringAfterLast("fun close()")
        for (gone in listOf("shown = null", "named.done()", "names.cancel()", "names.end()")) assertTrue(gone in people, gone)
        val categories = smart.substringAfter("class IosCategories internal constructor").substringBefore("\n}\n").substringAfterLast("fun close()")
        for (gone in listOf("list = emptyList()", "found = null", "sortedFor = null", "change = null")) assertTrue(gone in categories, gone)
    }

    @Test
    fun thePagesOfferUndoAndAskAboutSomeoneHidden() {
        val people = swift("PeoplePage")
        assertTrue("UndoBar(text: undo, onUndo: { people.undo() }, onTimeout: { people.dismissUndo() }" in people)
        assertTrue("people.answerHidden(yes: true)" in people && "role: .cancel) { people.answerHidden(yes: false) }" in people && "people.dismissHidden()" in people)
        assertTrue("onDismiss: { people.nameSheet(up: false) }" in people && "people.nameSheet(up: true)" in people)
        assertTrue("UndoBar(text: undo, onUndo: { model.undo() }, onTimeout: { model.dismissUndo() })" in swift("CategoriesPage"))
    }

    /** Reviewed 2026-12-29: each was once wrong. */
    @Test
    fun whatThePagesReadOnceOrKeepIsWrittenSo() {
        val people = swift("PeoplePage")
        assertTrue(people.indexOf("people.startNaming(key: tile.key)") in 1 until people.indexOf("naming = Naming(key: tile.key)"), "held before the sheet opens")
        assertTrue("if name.isEmpty { name = people.nameOf(key: key) ?? \"\" }" in people)
        val find = root.resolve("iosApp/Cairn/Find")
        assertTrue(".onChange(of: found.reading) { found.refresh() }" in find.resolve("SmartFoundPage.swift").readText())
        val add = find.resolve("SmartCorrections.swift").readText().substringAfter("struct SmartAddSections")
        assertTrue("guard !asked else { return }" in add.substringBefore("fix.loadPeople()"))
        // The sheet goes first: whoever showed it opens Smart Search once it is gone (SmartDoor, IosShellSourceTest).
        assertTrue(Regex("""SmartDoor\.ask\(\)\s+onDone\(\)""").containsMatchIn(add) && "openSmartFeatures()" !in add)
        for (name in listOf("OpenAlbum.Category(name, ids.toSet())", "OpenAlbum.Person(p)")) assertTrue("host.openSmartAlbum($name, host.backFromSmartAlbum())" in smart, name)
        assertTrue("askPhotosSearch" !in smart && "SmartText.photos(" !in smart)
    }

    /** Swift is not compiled on this computer: every Kotlin name the new pages use must be there. */
    @Test
    fun theNewPagesUseOnlyWhatKotlinHas() {
        val logic = "iosLogic/kotlin/com/cairnlabs/core/session/"
        fun body(file: String, name: String) = file.substringAfter("class $name internal constructor").substringBefore("\n}\n")
        val downloads = kotlin(logic + "IosDownloads.kt")
        val corrections = kotlin(logic + "IosCorrections.kt")
        val extensions = Regex("fun IosCorrections\\.(\\w+)").findAll(smart).map { "fun ${it.groupValues[1]}(" }.joinToString("\n")
        val of = mapOf(
            "SmartDownloadsPage" to ("downloads" to body(downloads, "IosDownloads")),
            "SmartPlacesPage" to ("places" to body(downloads, "IosSmartPlaces")),
            "SmartFoundPage" to ("found" to body(downloads, "IosSmartFound")),
            "SmartThumbSheet" to ("fix" to body(corrections, "IosCorrections") + extensions),
            "SmartCorrections" to ("fix" to body(corrections, "IosCorrections") + extensions),
        )
        val words = kotlin("commonMain/kotlin/com/cairnlabs/core/ui/IphoneSmartWords.kt")
        for ((file, held) in of) {
            val text = root.resolve("iosApp/Cairn/Find/$file.swift").readText()
            val used = Regex("\\b${held.first}\\.(\\w+)").findAll(text).map { it.groupValues[1] }.toSet()
            assertTrue(used.size > 2, file)
            for (name in used) assertTrue(Regex("\\b(fun|val|var) $name\\b").containsMatchIn(held.second), "$file: ${held.first}.$name")
            for (name in Regex("\\bS\\.(\\w+)").findAll(text).map { it.groupValues[1] }.toSet()) assertTrue(Regex("\\b(fun|val) $name\\b").containsMatchIn(words), "$file: S.$name")
        }
        val names = root.resolve("iosApp/Cairn/Find/SmartCorrections.swift").readText()
        for (rule in listOf(".autocorrectionDisabled()", ".writingToolsBehavior(.disabled)", ".privacySensitive()", ".onDisappear { name = \"\" }")) assertTrue(rule in names, rule)
        assertTrue(listOf("smartPlaces", "smartDownloads", "smartFound").all { "VaultPage.$it" in swift("SmartPages") })
    }
}
