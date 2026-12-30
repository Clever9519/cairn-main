package com.cairnlabs.core.smart.text

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Private gallery 2b: the text models are exactly the files written in their README; since 2026-12-25 they are downloaded
 * once when text reading is turned on ([com.cairnlabs.core.smart.ModelList], hashed by `ModelListTest`), and their licence
 * travels with the app, in the docs and in the app. The SHA-256 is the JDK's, in this test only.
 */
class TextModelFileTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val dir = root.resolve("androidApp/src/main/assets/smart")

    @Test
    fun theModelsAreTheWrittenFiles() {
        assertEquals(DET_SHA256, com.cairnlabs.core.smart.ModelList.TEXT_DET.sha256)
        assertEquals(REC_SHA256, com.cairnlabs.core.smart.ModelList.TEXT_REC.sha256)
        assertEquals(listOf(com.cairnlabs.core.smart.ModelList.TEXT_DET, com.cairnlabs.core.smart.ModelList.TEXT_REC), com.cairnlabs.core.smart.ModelList.files(com.cairnlabs.core.smart.SmartFeature.TEXT_READING))
        val readme = dir.resolve("README.txt").readText()
        assertTrue(DET_SHA256 in readme && REC_SHA256 in readme, "the README names both")
        // Not in the app any more.
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".onnx") })
    }

    @Test
    fun theModelIdNamesTheseFiles() {
        // A new model or preparation must change the id, so every text shard is built again (§27.3).
        assertTrue(DET_SHA256.take(8) in TEXT_MODEL_ID && REC_SHA256.take(8) in TEXT_MODEL_ID, TEXT_MODEL_ID)
    }

    @Test
    fun theLicenceIsInTheDocsAndInTheApp() {
        for (d in listOf("docs/licenses", "androidApp/src/main/assets/licenses")) {
            val notice = root.resolve("$d/PP-OCRv6-model-NOTICE.md").readText()
            assertTrue("Apache License, Version 2.0" in notice && "PP-OCRv6" in notice, d)
        }
    }

    companion object {
        const val DET_SHA256 = "d1de8192b9c8c0e68a4c341605604b76b7c18d15b0e6167624f49e1e484f7cdb"
        const val REC_SHA256 = "63265309acf16501b70911a08e5cb177b98e405b8c5e5b6b34ebe1721fc841b2"
    }
}
