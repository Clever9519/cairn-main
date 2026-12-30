package com.cairnlabs.core.smart

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The one model list (Owner 2026-12-25) names exactly the files that are hosted: each file kept for hosting outside the
 * repo (the folder below, or CAIRN_MODELS_DIR) has the listed size and SHA-256. Skipped where that folder is not on
 * this computer; the two small files kept in testvectors are checked everywhere.
 */
class ModelListTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }

    private val hosted: File? = (System.getenv("CAIRN_MODELS_DIR")?.let(::File) ?: File("/home/claude/models-release/android")).takeIf { it.isDirectory }

    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val b = ByteArray(1 shl 20)
            while (true) {
                val n = i.read(b)
                if (n < 0) break
                d.update(b, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun theHostedFilesAreTheListedOnes() {
        val dir = hosted ?: return println("ModelListTest: no hosted copies on this computer, skipped")
        for (file in ModelList.all()) {
            val f = File(dir, file.name)
            assertTrue(f.isFile, "${file.name} kept for hosting")
            assertEquals(file.size, f.length(), file.name)
            assertEquals(file.sha256, sha(f), file.name)
        }
        assertEquals(ModelList.all().map { it.name }.toSet(), dir.list()!!.filter { !it.startsWith(".") }.toSet(), "nothing else to host")
    }

    @Test
    fun theSmallFilesKeptForTestsAreTheListedOnes() {
        for (file in listOf(ModelList.CLIP_BPE, ModelList.WHISPER_VOCAB)) {
            val f = root.resolve("testvectors/smart-models/${file.name}")
            assertEquals(file.size, f.length(), file.name)
            assertEquals(file.sha256, sha(f), file.name)
        }
    }

    @Test
    fun eachFeatureHasItsFilesOnceAndTheReadmeNamesEveryHash() {
        val readme = root.resolve("androidApp/src/main/assets/smart/README.txt").readText()
        val all = ModelList.all()
        assertEquals(10, all.size)
        assertEquals(all.size, SmartFeature.entries.sumOf { ModelList.files(it).size }, "no file in two features")
        for (file in all) assertTrue(file.sha256 in readme, "${file.name} in the README")
        // Nothing of the models is in the app.
        val assets = root.resolve("androidApp/src/main/assets/smart").list()!!.toSet()
        assertEquals(setOf("README.txt"), assets)
    }
}
