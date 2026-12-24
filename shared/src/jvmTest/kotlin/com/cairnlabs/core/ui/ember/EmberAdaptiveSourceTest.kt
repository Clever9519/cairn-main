package com.cairnlabs.core.ui.ember

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P36.13: a fold, a turn or a resize only moves the screens. What is open stays because it is never built again. */
class EmberAdaptiveSourceTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val common = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")
    private fun text(path: String) = common.resolve(path).readText().replace("\r\n", "\n")
    private fun part(name: String) = text("VaultApp.kt").substringAfter("private fun GalleryParts.$name(").substringBefore("\n}\n")

    @Test
    fun anOpenNoteOrFileHasOnePlaceInEveryLayout() {
        for ((part, screens) in listOf("NoteEditorLayer" to listOf("NoteEditorScreen("), "FileReaderLayer" to listOf("PdfReaderScreen(", "TextReaderScreen("))) {
            val code = part(part)
            assertTrue("Box(Modifier.fillMaxSize().emberPageSide(panes)" in code, part)
            for (screen in screens) assertEquals(1, code.split(screen).size - 1, "$part: $screen is drawn from one place")
            assertFalse(Regex("if \\([^)]*panes\\.(side|rail|list)[^)]*\\) \\{").containsMatchIn(code), "$part never chooses between two trees")
        }
        val key = part("NoteEditorLayer").substringAfter("val editor = remember(").substringBefore(") {")
        assertEquals("vault, item?.id, kind, editingTurn", key, "no size in the editor's key")
        assertEquals("vault", part("RecorderLayer").substringAfter("val recorder = remember(").substringBefore(") {"))
    }

    @Test
    fun theVaultsPagesAndGroupsHaveOnePlaceToo() {
        val beside = text("VaultApp.kt").substringAfter("private fun BesideTheVault(").substringBefore("\n}\n")
        assertEquals(1, beside.split("{ content() }").size - 1)
        val settings = text("ui/SettingsScreens.kt")
        assertEquals(1, settings.split("else pane(group, Modifier)").size - 1)
    }

    @Test
    fun whatIsOpenIsClosedThroughItsOwnSaveBeforeAnythingElse() {
        val app = text("VaultApp.kt")
        val first = app.substringAfter("fun besideFirst(").substringBefore("\n    }\n")
        assertTrue("editor.closeFully(locked = { vault.isLocked })" in first)
        val notes = part("NotesTab")
        assertTrue("besideFirst(beside) { edit(item, item.noteKind) }" in notes)
        assertTrue("besideFirst(beside) { edit(null, kind) }" in notes)
        assertTrue("besideFirst(beside) { showJournal = on;" in notes)
        assertEquals(1, app.split("editing = item to kind").size - 1, "an editor opens in one place")
        assertTrue("parts.besideFirst(panes.side) {" in app, "another tab")
        assertTrue("if (choosing != null && (editing != null || fileReader != null)) besideFirst {}" in app, "choosing in the list")
        // P36.14: the list's menu leads to pages that take the place of the list and of the open note.
        val places = app.substringAfter("LocalTabPlaces provides").substringBefore("\n        ),")
        assertTrue("recentlyDeleted = parts.leavingFor(panes.side, onRecentlyDeleted)" in places)
        assertTrue("storage = parts.leavingFor(panes.side, onStorage)" in places)
        assertTrue("= { besideFirst(beside, page) }" in app.substringAfter("fun leavingFor("))
    }

    /** P36.14: from the tap until the lock, nothing of the vault is in the composition: no page, dialog, menu or keyboard. */
    @Test
    fun theLockCoverIsDrawnInPlaceOfEverythingElse() {
        val app = text("VaultApp.kt")
        val surface = app.substringAfter("Surface(modifier = Modifier.fillMaxSize().onSizeChanged {").substringBefore("\n/**")
        val cover = surface.indexOf("if (lockBeside.up && host.isUnlocked()) {")
        assertTrue(cover in 0 until surface.indexOf("            if (screen !in drawnElsewhere) when (screen) {"), "before every page")
        assertTrue(surface.substring(cover).substringBefore("}").contains("LockCover(host)\n                return@Surface"), "and nothing after it")
        assertTrue(cover < surface.indexOf("ProSheet("))
        val listener = app.substringAfter("val remove = app.attach {").substringBefore("\n        }")
        assertTrue("lockBeside.locked()" in listener, "every lock ends it")
        val button = part("NotesTab").substringAfter("onLock = ").substringBefore("\n")
        assertTrue(button.startsWith("{ if (beside && lockBeside != null) lockBeside.tap(openEditor) else host.lockNow() }"), "only beside the list")
        assertTrue("onLockdown = host::lockdown," in part("NotesTab"), "a long press waits for nothing")
        assertEquals(1, app.split("lockBeside.tap(").size - 1)
        val drawn = text("ui/LockBeside.kt").substringAfter("internal fun LockCover(")
        assertTrue("host.setBackHandler { }" in drawn, "Back does nothing")
        assertFalse("Text(" in drawn || "Dialog" in drawn || "NoteEditorModel" in drawn)
    }

    @Test
    fun nothingOfTheLayoutsIsSavedOutsideMemory() {
        for (path in listOf("VaultApp.kt", "ui/ember/EmberPanes.kt", "ui/TabRail.kt", "ui/SettingsScreens.kt", "ui/NoteScreens.kt", "ui/FileScreens.kt", "ui/JournalScreens.kt", "ui/AudioScreens.kt")) {
            val code = text(path)
            assertFalse("rememberSaveable" in code || "SaveableStateRegistry" in code || "SaveableStateHolder" in code, path)
        }
    }

    /** A decoy must look the same: no layout code may ask which vault is open. */
    @Test
    fun theLayoutsDoNotKnowWhichVaultIsOpen() {
        for (path in listOf("ui/ember/EmberPanes.kt", "ui/TabRail.kt", "ui/ember/EmberAdaptive.kt")) {
            val code = text(path).lines().filterNot { it.trim().startsWith("*") || it.trim().startsWith("//") || it.trim().startsWith("/*") }.joinToString("\n")
            for (word in listOf("decoy", "duress", "isReal", "areaKind")) assertFalse(word in code.lowercase(), "$path: $word")
        }
    }

    @Test
    fun onlyTheMainWindowTurnsAndTheCameraKeepsItUpright() {
        val manifest = root.resolve("androidApp/src/main/AndroidManifest.xml").readText()
        for (name in listOf("Main", "Capture", "ScanCapture", "RecordCapture")) {
            val activity = manifest.substringAfter("android:name=\"app.fl.$name\"").substringBefore("/>")
            assertTrue("android:screenOrientation=\"portrait\"" in activity, "$name starts upright")
        }
        for (file in root.resolve("androidApp/src/main/kotlin").walk().filter { it.extension == "kt" && it.name != "Main.kt" }) {
            assertFalse("ScreenTurning" in file.readText(), "${file.name} stays upright")
        }
        val main = root.resolve("androidApp/src/main/kotlin/app/fl/Main.kt").readText()
        assertTrue("turning.changed()" in main.substringAfter("override fun onConfigurationChanged(").substringBefore("\n    }"), "asked again when a foldable is folded")
        assertTrue("host.setKeepUpright(true)" in part("CameraLayer"))
        assertTrue("onDispose { host.setKeepUpright(false) }" in part("CameraLayer"))
        // The flag is set before any content, once, whatever the size.
        assertTrue(main.indexOf("LayoutParams.FLAG_SECURE,") < main.indexOf("setContent {"))
        assertFalse(Regex("clearFlags\\([^)]*SECURE").containsMatchIn(main))
    }

    @Test
    fun aTurnIsNotLeavingTheApp() {
        val driver = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/session/AndroidLockDriver.kt").readText()
        assertTrue("isChangingConfigurations" in driver)
        val turning = root.resolve("shared/src/androidMain/kotlin/com/cairnlabs/core/ScreenTurning.kt").readText()
        for (word in listOf("lock", "Lock(", "recreate", "Bundle")) assertFalse(word in turning.substringAfter("class ScreenTurning"), word)
    }
}
