package com.cairnlabs.core.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The question before someone hidden is joined is on every way a screen gives a name (Owner 2026-12-28). */
class HiddenJoinsSourceTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val code = listOf("commonMain", "androidMain").flatMap { d -> File(root, "shared/src/$d/kotlin").walk().filter { it.extension == "kt" } }
    private fun text(path: String) = code.first { it.invariantSeparatorsPath.endsWith(path) }.readText()

    @Test
    fun cancelAndBackAreTheSame() {
        val dialog = text("ui/CorrectionScreens.kt").substringAfter("internal fun HiddenJoinDialog(").substringBefore("@Composable")
        assertTrue("onDismiss = onCancel," in dialog && "DialogAction(HiddenText.CANCEL, onCancel)" in dialog)
        assertTrue("HiddenJoinDialog(it.question, corrections::agree, corrections::cancelHidden)" in text("ui/CorrectionScreens.kt"))
        assertTrue("HiddenJoinDialog(it.question, names::agree, names::cancel)" in text("core/VaultApp.kt"))
    }

    @Test
    fun aLockDropsTheQuestion() {
        val app = text("core/VaultApp.kt")
        assertTrue("val names = remember(vault) {" in app)
        assertTrue("if (vault.isLocked) return@post" in text("core/AndroidAppHost.kt").substringAfter("private fun correct("))
    }

    /** Only the vault itself joins people, and only behind its question. */
    @Test
    fun noScreenNamesAnyoneWithoutIt() {
        val straight = Regex("""vault\.(renamePerson|addToNewPerson|nameFace)\(|PeopleNames\.withName\(|PeopleCorrections\.(newPerson|nameFace)\(""")
        val inside = setOf("SmartCorrectionsV2.kt", "HiddenJoins.kt", "PeopleCorrections.kt", "People.kt")
        assertEquals(emptyList(), code.filter { it.name !in inside && straight.containsMatchIn(it.readText()) }.map { it.name })
        for (host in listOf("core/AppHost.kt", "core/AndroidAppHost.kt")) {
            for (kind in listOf("Person", "Photos", "Face")) assertTrue("vault.nameOrAsk(com.cairnlabs.core.smart.face.Naming.$kind(" in text(host), "$host $kind")
            assertTrue("vault.nameOrAsk(ask)" in text(host), host)
        }
    }
}
