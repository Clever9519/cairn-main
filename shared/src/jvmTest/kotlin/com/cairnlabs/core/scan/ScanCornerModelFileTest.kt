package com.cairnlabs.core.scan

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P34 (plan §3.8): the page-corner model is in git, exactly the approved file, never fetched; its licences and the
 * credits for its training data travel with it, in the docs and in the app. The SHA-256 is the JDK's, in this test
 * only: the app never hashes the model (rule 1 is about the vault's crypto).
 */
class ScanCornerModelFileTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val model = root.resolve("androidApp/src/main/assets/scan/corners.onnx")

    @Test
    fun theModelIsTheApprovedFile() {
        assertTrue(model.isFile, "androidApp/src/main/assets/scan/corners.onnx is vendored")
        val bytes = model.readBytes()
        assertEquals(MODEL_BYTES, bytes.size.toLong())
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(MODEL_SHA256, sha)
        assertTrue(root.resolve(".gitattributes").readText().contains("androidApp/src/main/assets/scan/*.onnx binary"), "git never touches its bytes")
    }

    @Test
    fun theLicencesAndCreditsAreInTheDocsAndInTheApp() {
        for (dir in listOf("docs/licenses", "androidApp/src/main/assets/licenses")) {
            val scanic = root.resolve("$dir/scanic-MIT.txt").readText()
            assertTrue("MIT License" in scanic && "Copyright (c) 2025 marquaye" in scanic, "$dir: scanic")
            val net = root.resolve("$dir/DocCornerNet-CoordClass-MIT.txt").readText()
            assertTrue("MIT License" in net && "Permission is hereby granted" in net, "$dir: DocCornerNet")
            val notice = root.resolve("$dir/corners-model-NOTICE.txt").readText()
            for (credit in listOf(MODEL_SHA256, "SmartDoc", "challenge 1", "COCO", "CC BY 4.0", "MIDV-500", "Wikimedia Commons", "ONNX Runtime")) {
                assertTrue(credit in notice, "$dir: the notice credits $credit")
            }
        }
    }

    @Test
    fun onnxRuntimeIsPinnedForAndroidOnlyAndNothingFetchesAModel() {
        val toml = root.resolve("gradle/libs.versions.toml").readText()
        assertTrue("onnxruntime = \"1.32.0\"" in toml)
        assertTrue("module = \"com.microsoft.onnxruntime:onnxruntime-android\", version.ref = \"onnxruntime\"" in toml)
        assertFalse(Regex("com\\.microsoft\\.onnxruntime:onnxruntime\"").containsMatchIn(toml), "no JVM onnxruntime (Q4)")
        val shared = root.resolve("shared/build.gradle.kts").readText()
        val android = shared.substringAfter("androidMain.dependencies {").substringBefore("\n        }")
        assertTrue("implementation(libs.onnxruntime.android)" in android, "Android only")
        assertEquals(1, Regex("libs\\.onnxruntime").findAll(shared).count(), "and nowhere else")
        for (script in listOf("build.gradle.kts", "shared/build.gradle.kts", "androidApp/build.gradle.kts", "settings.gradle.kts")) {
            for (line in root.resolve(script).readLines()) {
                val fetches = "http" in line || "download" in line.lowercase() || "URL(" in line || "huggingface" in line
                assertFalse(".onnx" in line && fetches, "$script fetches no model: $line")
            }
        }
    }

    private companion object {
        const val MODEL_SHA256 = "4882f465e4fc57b6b1ade4d50efe0f245fd73e5bb294f74f2d97256ca4fcf48c"
        const val MODEL_BYTES = 1_823_651L
    }
}
