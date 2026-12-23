package com.cairnlabs.core.session

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.13: the iPhone's SwiftUI Vault tab, read as text (Swift cannot be compiled on a PC): every Kotlin name exists;
 * secrets stay in Kotlin; nothing is deleted or erased without its question; and the words file has no readable copy.
 */
class IosVaultSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")
    private val common = root.resolve("shared/src/commonMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val swift: Map<String, String> by lazy {
        root.resolve("iosApp/Cairn/Vault").listFiles { f -> f.name.endsWith(".swift") }!!.associate { it.name to code(it) }
    }
    private val all by lazy { swift.values.joinToString("\n") }

    private fun kotlinClass(file: File, name: String): String = code(file).substringAfter("class $name").substringBefore("\n}\n")

    private fun assertCalls(where: String, text: String, receiver: String, body: String) {
        for (m in Regex("(?<![\\w.])${Regex.escape(receiver)}\\.(\\w+)(\\((\\w+):|\\()?").findAll(text.replace(Regex("\"[^\"]*\""), "\"\""))) {
            val member = m.groupValues[1]
            val label = m.groupValues[3]
            val function = Regex("\\bfun $member\\((\\w*)").find(body)
            val property = Regex("\\bva[lr] $member\\b").containsMatchIn(body)
            assertTrue(function != null || property, "$where: $receiver.$member is not in Kotlin")
            if (label.isNotEmpty()) assertEquals(function?.groupValues?.get(1), label, "$where: $receiver.$member's first label")
        }
    }

    @Test
    fun everyKotlinNameThePagesUseExists() {
        val bridge = ios.resolve("session/IosVaultTab.kt")
        val tab = kotlinClass(bridge, "IosVaultTab internal")
        for ((name, text) in swift) assertCalls(name, text.replace("box.session.", "tab.").takeIf { name != "SecretPages.swift" } ?: text, "tab", tab)
        val storage = swift.getValue("StoragePages.swift")
        assertCalls("Storage", storage.substringAfter("struct StorageList").substringBefore("struct StorageBar"), "model", kotlinClass(bridge, "IosStorage internal"))
        assertCalls("History", storage.substringAfter("struct HistoryList"), "model", kotlinClass(bridge, "IosHistory internal"))

        assertCalls("Backup", swift.getValue("BackupPage.swift"), "backup", kotlinClass(ios.resolve("session/IosBackup.kt"), "IosBackup internal"))
        assertCalls("Card", swift.getValue("VaultScreen.swift").replace("tab.backup.", "backup."), "backup", kotlinClass(ios.resolve("session/IosBackup.kt"), "IosBackup internal"))

        val sessions = common.resolve("firstrun/VaultSessions.kt")
        val pages = swift.getValue("SecretPages.swift")
        assertCalls("AskSecretPage", pages, "ask", kotlinClass(sessions, "AskSecretModel("))
        assertCalls("KeepWordsPage", pages.substringAfter("struct KeepWordsPage").substringBefore("struct ChangeSecretPage"), "words", code(sessions).substringAfter("interface ShowsWords").substringBefore("\n}\n"))
        for ((steps, session) in listOf(
            "ChangeSecretSteps" to "ChangeSecretSession", "OwnWordsSteps" to "RecoveryWordsSession", "DecoySetupSteps" to "DecoySetupSession",
            "DecoyFindSteps" to "DecoyFindSession", "DuressSetupSteps" to "DuressSetupSession",
        )) {
            assertCalls(steps, pages.substringAfter("private struct $steps").substringBefore("\n}\n"), "session", kotlinClass(sessions, "$session("))
        }
        val openers = code(common.resolve("firstrun/FirstRunSessions.kt"))
        for (m in Regex("tab\\.sessions\\.(\\w+)\\(").findAll(pages)) assertTrue("fun ${m.groupValues[1]}(" in openers, m.value)
        assertCalls("PhotosHome", code(root.resolve("iosApp/Cairn/Photos/PhotosHome.swift")), "gallery", kotlinClass(ios.resolve("session/IosGallery.kt"), "IosGallery internal"))
    }

    @Test
    fun everyWordExists() {
        val words = common.resolve("ui/VaultWords.kt").readText().substringAfter("object VaultWords").substringBefore("\n}\n")
        for ((name, text) in swift + ("PhotosHome.swift" to code(root.resolve("iosApp/Cairn/Photos/PhotosHome.swift")))) {
            for (m in Regex("(?<!\\w)V\\.(\\w+)(\\((\\w+):)?").findAll(text)) {
                val word = m.groupValues[1]
                if (m.groupValues[2].isEmpty()) assertTrue(Regex("va[lr] $word\\b").containsMatchIn(words), "$name: ${m.value}")
                else assertEquals(Regex("fun $word\\((\\w+)").find(words)?.groupValues?.get(1), m.groupValues[3], "$name: ${m.value}")
            }
        }
    }

    @Test
    fun noSecretIsKeptLoggedOrCopied() {
        for ((name, text) in swift) {
            for (banned in listOf(
                "print(", "NSLog", "os_log", "Logger(", "UIPasteboard", ".textSelection(", "TextField", "SecureField", "UserDefaults",
                "@AppStorage", "@SceneStorage", "FileManager", "temporaryDirectory", "ShareLink", "URLSession", "openURL",
            )) {
                assertFalse(banned in text, "$name: $banned")
            }
            for (line in text.lines().filter { "@State" in it }) {
                for (word in listOf("word", "digit", "pin\\b", "phrase", "dots")) {
                    assertFalse(Regex(word, RegexOption.IGNORE_CASE).containsMatchIn(line.substringBefore("=")), "$name: $line")
                }
            }
        }
        assertFalse("flow.words" in all, "the whole list never comes to Swift")
        val host = swift.getValue("SecretPages.swift").substringAfter("struct SecretHost").substringBefore("\n}\n")
        assertTrue("box?.close()" in host && ".navigationBarBackButtonHidden()" in host && ".toolbar(.hidden, for: .navigationBar)" in host)
        assertEquals(5, Regex("SecretHost\\(open:").findAll(all).count(), "every secret page closes its session")
        assertEquals(5, Regex("close: \\{ s\\.close\\(\\) \\}").findAll(all).count())
    }

    /** Each thing that cannot be undone has one place that does it, inside its own question's red button. */
    @Test
    fun nothingIsErasedWithoutItsQuestion() {
        for (once in listOf(
            "Button(V.TURN_ON, role: .destructive) { tab.changeErases(on: true) }",
            "Button(V.DELETE, role: .destructive) { tab.deleteDecoy { onDone() } }",
            "Button(V.REMOVE, role: .destructive) { tab.removeDuress { onDone() } }",
            "Button(V.REMOVE_2_CONFIRM, role: .destructive) { session.dontKeep() }",
            "Button(V.EMPTY, role: .destructive) { model.emptyDeleted() }",
            "Button(V.TURN_OFF, role: .destructive) { backup.turnFolderOff() }",
            "Button(V.HISTORY_CLEAR, role: .destructive) { model.clear() }",
            "Button(V.MOVE) { model.moveExtraCopies() }",
        )) {
            assertEquals(1, all.split(once).size - 1, once)
        }
        for (call in listOf("deleteDecoy", "removeDuress", "turnFolderOff()", "dontKeep()", "emptyDeleted()", "model.clear()", "moveExtraCopies()", "changeErases(on: true)")) {
            assertEquals(1, all.split(call).size - 1, "$call has one place")
        }
        val duress = swift.getValue("SecretPages.swift").substringAfter("private struct DuressSetupSteps")
        assertTrue("session.begin(understood: understood)" in duress && ".disabled(!understood)" in duress && "V.duressFacts(kind: kind)" in duress)
    }

    @Test
    fun theWordsFileIsWrittenFromMemoryIntoThePickedFolder() {
        val file = code(ios.resolve("recovery/IosRecoveryWordsFile.kt"))
        assertTrue("NSDataWritingWithoutOverwriting" in file && "resetBytesInRange" in file)
        for (banned in listOf("NSTemporaryDirectory", "PHPhotoLibrary", "UIImageWriteToSavedPhotosAlbum", "println", "NSLog", "temporaryDirectory")) {
            assertFalse(banned in file, banned)
        }
        val host = code(ios.resolve("IosAppHost.kt")).substringAfter("override fun saveRecoveryWords(").substringBefore("\n    }\n")
        assertTrue("wordsPicker.open(folder = true)" in host && "fromOpenVault.isLocked" in host)
        assertTrue("wordsPicker.close()" in code(ios.resolve("IosAppHost.kt")), "a lock closes the picker")
        val page = swift.getValue("SecretPages.swift").substringAfter("struct KeepWordsPage").substringBefore("\n}\n")
        assertTrue("Text(V.SAVE_FILE_BODY)" in page.substringAfter("V.SAVE_FILE_TITLE"), "the warning comes first")
        assertEquals(1, page.split("saveAsFile()").size - 1)
    }

    @Test
    fun theShakeSensorKeepsNothingAndRunsOnlyWhileOpen() {
        val sensor = code(ios.resolve("session/IosPanicSensor.kt"))
        assertTrue("stopAccelerometerUpdates" in sensor)
        for (banned in listOf("println", "NSLog", "startGyro", "CLLocation", "CMPedometer")) assertFalse(banned in sensor, banned)
        val host = code(ios.resolve("IosAppHost.kt"))
        assertTrue("lock.manager.isUnlocked && currentSettings.panicLock" in host)
        assertEquals(4, Regex("\\brefreshPanicSensor\\(\\)").findAll(host).count(), "its own line, an unlock, a lock and a changed switch")
    }
}
