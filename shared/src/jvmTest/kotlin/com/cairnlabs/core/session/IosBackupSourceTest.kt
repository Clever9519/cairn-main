package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.14a: the iPhone's backup to a folder and to a file, read as text: whole files only, never over an older one, only
 * ciphertext, no connection, and every erase takes the set and the folder's saved permission with it.
 */
class IosBackupSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val folder = code(ios.resolve("backup/auto/IosBackupFolder.kt"))
    private val backups = code(ios.resolve("backup/auto/IosBackups.kt"))
    private val document = code(ios.resolve("backup/IosBackupDocument.kt"))
    private val startup = code(ios.resolve("session/IosStartup.kt"))
    private val host = code(ios.resolve("IosAppHost.kt"))

    @Test
    fun noConnectionNoLogAndNoPlaintext() {
        for (text in listOf(folder, backups, document)) {
            for (banned in listOf("NSURLSession", "NSURLRequest", "CKContainer", "ubiquity", "println", "NSLog", "openItem", "NSTemporaryDirectory", "NSUserDefaults")) {
                assertFalse(banned in text, banned)
            }
        }
        assertTrue("request.requiresNetworkConnectivity = false" in backups)
    }

    @Test
    fun aNameInTheFolderIsAlwaysAWholeFile() {
        val write = folder.substringAfter("override fun writeSynced").substringBefore("fun probe()")
        assertTrue(write.indexOf("write(part, source)") in 0 until write.indexOf("move(part, full)"))
        assertTrue("F_FULLFSYNC" in folder && "O_NOFOLLOW" in folder)
        val list = folder.substringAfter("override fun list()").substringBefore("override fun put(")
        assertTrue("throw DestinationException(Problem.UNREACHABLE)" in list, "a folder that cannot be listed is not an empty one")
        assertFalse("orEmpty()" in list)
    }

    @Test
    fun aBackupFileNeverReplacesAnother() {
        assertTrue("O_EXCL" in document)
        val settle = document.substringAfter("private fun settle()").substringBefore("override fun openForReading")
        assertTrue("renamex_np(part, to, RENAME_EXCL" in settle)
        assertTrue(settle.indexOf("access(to, F_OK) == 0") in 0 until settle.indexOf("posixRename(part, to)"))
        // The owner may be told to delete the file by name: always the one it has now.
        assertTrue("get() = current?.substringAfterLast('/') ?: fileName" in document)
        assertTrue(document.substringAfter("override fun sync()").substringBefore("override fun close()").trim().endsWith("settle()\n        }"))
    }

    @Test
    fun everyEraseTakesTheSetAndThePermission() {
        val pending = startup.substringAfter("finishEraseCutShort = {").substringBefore("forgetOldKeychainItems")
        assertTrue("if (erased) runCatching { madeBackups.sets.forget() }" in pending)
        val wipe = host.substringAfter("AutoWipe {").substringBefore("private fun disarmWipe")
        assertTrue("backups.sets.forget()" in wipe)
        val decoy = host.substringAfter("override fun deleteDecoy").substringBefore("override fun ")
        assertTrue(decoy.indexOf("backups.sets.forgetIfDecoyOwns(vault)") in 0 until decoy.indexOf("vault.deleteDecoy()"))
        assertTrue(wipe.indexOf("backups.runner.cancel()") in 0 until wipe.indexOf("keys.eraser.erase()"), "a copy must not see the files go")
        assertTrue("madeKeys.forgetBackups = { madeBackups.sets.forget() }" in startup)
        val forget = backups.substringAfter("beforeForget = {").substringBefore("init {")
        assertTrue(forget.indexOf("runner.cancel()") in 0 until forget.indexOf("dispatch_async(queue)"), "a state written back goes too")
    }

    @Test
    fun aLockNeverWaitsForABackup() {
        val save = host.substringAfter("private fun saveBeforeLock").substringBefore("private val panicResponder")
        assertTrue(save.indexOf("stopBackupWork()") in 0 until save.indexOf("recorder::finish"))
        val lock = host.substringAfter("lock.manager.addLockListener {").substringBefore("refreshPanicSensor()")
        assertTrue("stopBackupWork()" in lock)
        val stop = host.substringAfter("internal fun stopBackupWork()").substringBefore("internal fun newBackupExport")
        for (part in listOf("backupSaving?.stop()", "backupDocument?.interrupt()", "folderPlatform?.interrupt()")) assertTrue(part in stop, part)
        // Every wait for another app's folder can be ended, but the first-run restore's, where no vault is open.
        for (text in listOf(folder, document)) assertFalse("coordinatedRead(" in text || "NSFileCoordinator(" in text)
        val page = root.resolve("iosApp/Cairn/Vault/BackupPage.swift").readText()
        assertTrue(".navigationBarBackButtonHidden(backup.saving)" in page && "backup.saving ? .hidden : .automatic, for: .tabBar" in page)
    }

    @Test
    fun theSetIsSealedBeforeTheKeysGoAndIphoneIsAskedAtLaunch() {
        val locking = startup.substringAfter("private fun startLocking").substringBefore("private fun watchProtectedData")
        // Build 15: the open note is saved first, then the backup set is sealed, both with the keys still there.
        assertTrue("host?.saveOpenNote()" in locking && "backups.beforeLock(vault)" in locking && "backups.afterUnlock(vault)" in locking)
        assertTrue(locking.indexOf("host?.saveOpenNote()") < locking.indexOf("backups.beforeLock(vault)"))
        val launch = startup.substringAfter("fun launch(").substringBefore("fun attach(")
        assertEquals(1, Regex("madeBackups\\.register\\(\\)").findAll(launch).count())
        assertTrue("\"BGTaskSchedulerPermittedIdentifiers\"" in backups, "the name comes from Info.plist")
    }

    @Test
    fun theLockClosesTheBackupPicker() {
        val lock = host.substringAfter("lock.manager.addLockListener {").substringBefore("refreshPanicSensor()")
        assertTrue("backupPicker.close()" in lock)
        assertTrue("vault != null && !vault.isLocked" in host.substringAfter("private fun pickForBackup").substringBefore("override fun newAutoBackup"))
    }

    /**
     * Build 23 (Android's P34.7): the phones that share the vault through Drive, and what a sync needs the owner for.
     * Removing a phone or deleting held items happens only after its own question, names the phone by place and name
     * (a list that moved removes nothing), and deletes nothing on Drive.
     */
    @Test
    fun theBackupPageShowsThePhonesInTheDriveBackup() {
        val session = code(ios.resolve("session/IosBackup.kt"))
        assertTrue("class IosPhone internal constructor(val index: Int, val name: String, val line: String, val removable: Boolean)" in session)
        val remove = session.substringAfter("fun removePhone(").substringBefore("\n    }\n")
        assertTrue("d.isThisPhone || d.revoked || com.cairnlabs.core.ui.deviceName(d) != name" in remove)
        assertTrue("host.removeSyncDevice(vault, d)" in remove)
        assertTrue("host.decideHeldDeletes(vault, keep)" in session)
        assertTrue("host.driveSyncView; removingPhone; holdingDeletes" in session, "the page redraws when a sync reports")
        val page = code(root.resolve("iosApp/Cairn/Vault/BackupPage.swift"))
        assertTrue("NavigationLink(value: VaultPage.phones)" in page)
        assertTrue("backup.revokedText" in page && "backup.heldDeletesText" in page && "backup.oldAppText" in page)
        // Delete Them Here Too asks first; Keep Them does not need to.
        assertTrue("askHeldDelete = true" in page && "backup.answerHeldDeletes(keep: false)" in page.substringAfter(".alert(V.HELD_DELETE_TITLE"))
        val phones = code(root.resolve("iosApp/Cairn/Vault/PhonesPage.swift"))
        assertTrue("removing = phone" in phones)
        assertEquals(1, Regex("backup\\.removePhone\\(").findAll(phones).count(), "only from the question's Remove")
        assertTrue("backup.removePhone(index: phone.index, name: phone.name)" in phones.substringAfter(".alert("))
    }

    /**
     * Build 23, parked: iCloud backup is the folder backup pointed at the app's own iCloud Drive folder (the same sealed
     * set, Apple's file coordination). Off until a container is named, so this build offers no iCloud choice.
     */
    @Test
    fun iCloudBackupIsTheFolderBackupAndStaysOffUntilAContainerIsNamed() {
        val icloud = code(ios.resolve("backup/auto/IosICloud.kt"))
        assertTrue("const val CONTAINER: String = \"\"" in icloud, "off in this build")
        assertTrue("CONTAINER.isNotEmpty() && NSFileManager.defaultManager.ubiquityIdentityToken != null" in icloud)
        assertTrue("if (mark == IosICloud.MARK) return IosICloud.folder()" in folder, "found again each time, no bookmark")
        assertTrue("if (iCloudNext)" in backups && "PickedFolder(IosICloud.MARK, IosICloud.LABEL)" in backups)
        val page = code(root.resolve("iosApp/Cairn/Vault/BackupPage.swift"))
        assertTrue("if backup.iCloudOffered { askWhere = true } else { backup.chooseFolder() }" in page)
    }

    /**
     * Build 24 (Owner, build 23 results): the Notes tab bar came back a second late, the camera's photos and scans never
     * reached the note, and the settings pages felt scattered.
     */
    @Test
    fun build24NotesFixesAndCalmerSettings() {
        val notesTab = code(ios.resolve("session/IosNotesTab.kt"))
        val watched = notesTab.substringAfter("class IosNoteEditor").substringAfter("fun watched(): Any? {").substringBefore("return null")
        assertTrue("host.cameraNow" in watched, "the note redraws when the camera opens and closes")
        val attach = notesTab.substringAfter("fun attachNew() {").substringBefore("\n    }\n")
        assertTrue("host.onWorker({ Attachments.added(was, vault.items) })" in attach, "read behind the camera's own saves")
        val editor = code(root.resolve("iosApp/Cairn/Notes/NoteEditorScreen.swift"))
        assertTrue(".onChange(of: gallery.cameraShown)" in editor && "if was && !now { note.attachNew() }" in editor)
        val page = code(root.resolve("iosApp/Cairn/Vault/BackupPage.swift"))
        assertFalse("Text(V.RESTORE_BODY)" in page, "the long restore text lives on How Backups Work")
        assertTrue("NavigationLink(value: VaultPage.backupHelp)" in page && "struct BackupHelpPage" in page)
        assertTrue("V.RESTORE_BODY.components(separatedBy:" in page && "V.AUTOMATIC_NOTE" in page, "every word kept")
        assertTrue("TwoLines(title: V.REMIND, line: V.REMIND_NOTE)" in page)
        val lock = code(root.resolve("iosApp/Cairn/Vault/SettingsPages.swift")).substringAfter("struct LockPage").substringBefore("struct PrivacyPage")
        assertTrue("TwoLines(title: V.changeRow(pattern: tab.pattern), line: V.changeNote(pattern: tab.pattern))" in lock)
        assertTrue("TwoLines(title: V.LOCK_AFTER, line: V.LOCK_AFTER_NOTE)" in lock && "V.LOCKDOWN_TIP" in lock)
    }

    @Test
    fun build25TabBarStaysThroughTheSlideHome() {
        // Owner's build 24 recording: back from a note, the tab bar came 0.4 s after the slide and New Note jumped. A pushed
        // page that hides the bar gets it back only after the slide, so pushed pages keep it.
        val editor = code(root.resolve("iosApp/Cairn/Notes/NoteEditorScreen.swift"))
        assertFalse("for: .tabBar)" in editor, "the note page (notes and Journal) leaves the tab bar alone")
        assertFalse("hidesTabs" in editor)
        val list = code(root.resolve("iosApp/Cairn/Notes/NotesScreen.swift"))
        assertTrue("NoteEditorScreen(gallery: gallery, box: shown) { closeEditor() }" in list)
        assertTrue(".toolbar(selecting ? .hidden : .automatic, for: .tabBar)" in list, "picking still hides it, in place")
        val deleted = code(root.resolve("iosApp/Cairn/Photos/DeletedScreen.swift"))
        assertFalse(".toolbar(.hidden, for: .tabBar)" in deleted, "Recently Deleted keeps the bar on its slide back")
        assertTrue(".toolbar(selecting ? .hidden : .automatic, for: .tabBar)" in deleted, "and hides it only while picking")
        val project = code(root.resolve("iosApp/project.yml"))
        assertTrue("CURRENT_PROJECT_VERSION: \"25\"" in project)
    }
}
