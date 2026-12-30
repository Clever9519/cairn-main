package com.cairnlabs.core.smart.face

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Faces (2026-12-25), read as source: nothing that holds a picture or a face writes a file (rule 6), the models are
 * opened from their copy in the app's private `noBackupFilesDir/models` (never the vault's folder), ONNX Runtime's
 * telemetry is off and it runs on two threads, the sessions and every face go at the lock, the model files are the ones
 * written down, and the name field keeps the keyboard from learning.
 */
class FaceSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private fun text(path: String) = File(root, path).readText()

    private val common = "shared/src/commonMain/kotlin/com/cairnlabs/core"
    private val android = "shared/src/androidMain/kotlin/com/cairnlabs/core"

    @Test
    fun nothingWithPixelsOrFacesWritesAFile() {
        val files = listOf(
            "$common/smart/face/FaceData.kt", "$common/smart/face/YuNet.kt", "$common/smart/face/FaceAlign.kt",
            "$common/smart/face/FaceModel.kt", "$common/smart/face/People.kt", "$common/ui/PeopleScreens.kt",
            "$android/smart/face/AndroidFaceModels.kt",
        )
        for (path in files) {
            val source = text(path)
            for (word in listOf("FileOutputStream", "createTempFile", "cacheDir", "filesDir", "openFileOutput", "MediaStore", "RandomAccessFile", "FileDescriptor")) {
                assertFalse(word in source, "$word in $path")
            }
            assertFalse(Regex("\\bjava\\.io\\.File\\b|\\bFile\\(").containsMatchIn(source), "a file in $path")
        }
        // The face crops are made in memory from the sandbox's pixels, and wiped.
        val host = text("$android/AndroidAppHost.kt").substringAfter("private fun cropFace(").substringBefore("\n    }\n")
        assertTrue("decodeSandbox.pixels(file, FACE_DECODE_PX)" in host && "img.wipe()" in host && "px.fill(0)" in host)
        // Without the photo, from its preview: decoded in the sandbox too, and its bytes wiped.
        val preview = text("$android/AndroidAppHost.kt").substringAfter("private fun previewPixels(").substringBefore("\n    }\n")
        assertTrue("decodeSandbox.pixels(jpeg, FACE_DECODE_PX)" in preview && "finally { com.cairnlabs.core.crypto.VaultCrypto.wipe(jpeg) }" in preview)
    }

    @Test
    fun theModelsAreOpenedFromTheirCopyInThePrivateModelsFolder() {
        val files = text("$android/smart/ModelFiles.kt")
        assertTrue("noBackupFilesDir" in files && "const val FOLDER = \"models\"" in files)
        assertFalse(".filesDir" in files || "VaultPaths" in files || "vault" in files.substringAfter("object ModelFiles").lowercase().replace("vault's", ""), "never the vault's folder")
        val copies = text("shared/src/jvmSharedMain/kotlin/com/cairnlabs/core/smart/ModelCopies.kt")
        assertTrue("MessageDigest.getInstance(\"SHA-256\")" in copies && "part.renameTo(final)" in copies, "checked, then renamed")
        val models = text("$android/smart/face/AndroidFaceModels.kt")
        assertTrue("file.open { path -> env.createSession(path, options) }" in models, "a path, not a byte array")
        assertTrue("ModelFiles.copy(app, com.cairnlabs.core.smart.ModelList.FACE_DETECT)" in models && "ModelFiles.copy(app, com.cairnlabs.core.smart.ModelList.FACE_RECOGNIZE)" in models)
        // Every model is opened from its downloaded file (2026-12-25): none from the app's assets.
        for (p in listOf("$android/smart/photo/AndroidClipModels.kt", "$android/smart/speech/AndroidWhisperModels.kt", "$android/smart/text/AndroidOcrModels.kt", "$android/smart/face/AndroidFaceModels.kt")) {
            val s = text(p)
            assertTrue("ModelFiles.copy(app, com.cairnlabs.core.smart.ModelList." in s && "assets" !in s.substringAfter("companion object"), p)
        }
    }

    @Test
    fun telemetryIsOffTwoThreadsAndEverythingGoesAtTheLock() {
        val models = text("$android/smart/face/AndroidFaceModels.kt")
        assertTrue("env.setTelemetry(false)" in models)
        assertTrue("fun open(context: Context, threads: Int = 2)" in models)
        assertTrue("setIntraOpNumThreads(threads)" in models && "setInterOpNumThreads(1)" in models)
        val close = models.substringAfter("override fun close() {").substringBefore("\n    }\n")
        assertTrue("detector?.close()" in close && "recognizer?.close()" in close && "detector = null" in close && "recognizer = null" in close)
        // Review fix 2026-12-25: the sessions also go when reading has nothing left, and off forgets the faces at once.
        val model = text("$common/smart/face/FaceModel.kt")
        assertTrue("rest()" in model.substringAfter("override fun close() {").substringAfter("override fun close() {").substringBefore("\n    }\n"), "the lock lets go of all that a rest does")
        val rest = model.substringAfter("override fun rest() {").substringBefore("\n    }\n")
        assertTrue("models?.close()" in rest && "models = null" in rest)
        val host = text("$android/AndroidAppHost.kt")
        val lock = host.substringAfter("lock.manager.addLockListener {").substringBefore("decodeSandbox.end()")
        assertTrue("smartIndex?.second?.stop()" in lock && "forgetFaces()" in lock)
        val off = host.substringAfter("override fun setFaces(").substringBefore("\n    }\n")
        assertTrue("resultsGone(com.cairnlabs.core.format.v2.SmartShard.KIND_FACES)" in off) // SmartResultsSourceTest: what that wipes
        val forget = host.substringAfter("private fun forgetFaces() {").substringBefore("\n    }\n")
        assertTrue("faceIndex.wipe()" in forget && "peopleWords.wipe()" in forget && "faceCrops.forEach(com.cairnlabs.core.media.AndroidThumbnails::erase)" in forget)
        // S25, 2026-12-26: a bitmap made from an IntArray is read-only, and wiping it closed the app on leaving People.
        val crop = host.substringAfter("private fun cropFace(").substringBefore("\n    }\n")
        assertTrue("createBitmap(FACE_CROP_PX, FACE_CROP_PX," in crop && "setPixels(px" in crop && "createBitmap(px" !in crop)
        assertTrue("eraseColor(" !in host, "bitmaps are wiped through AndroidThumbnails.erase, which leaves a read-only one alone")
        // Read only while unlocked, off the main thread, and dropped when the vault locked meanwhile.
        val people = host.substringAfter("override fun people(").substringBefore("\n    }\n")
        assertTrue("facesIo.execute" in people && "if (vault.isLocked) null else shown" in people)
        // Faces read after photo search and before text.
        val order = host.substringAfter("private val smartModels").substringBefore("// ---- Model downloads")
        assertTrue(order.indexOf("PhotoSearchModel") < order.indexOf("FaceModel(") && order.indexOf("FaceModel(") < order.indexOf("TextModel("))
    }

    @Test
    fun theModelFilesAreTheWrittenOnes() {
        // Downloaded since 2026-12-25 (ModelListTest hashes the hosted copies): the list holds the hashes written down.
        val list = com.cairnlabs.core.smart.ModelList
        assertEquals(AndroidSha.DETECTOR, list.FACE_DETECT.sha256)
        assertEquals(AndroidSha.RECOGNIZER, list.FACE_RECOGNIZE.sha256)
        assertEquals(130_399_718L, list.FACE_RECOGNIZE.size)
        assertEquals(listOf(list.FACE_DETECT, list.FACE_RECOGNIZE), list.files(com.cairnlabs.core.smart.SmartFeature.FACES))
        val readme = File(root, "androidApp/src/main/assets/smart/README.txt").readText()
        assertTrue(AndroidSha.DETECTOR in readme && AndroidSha.RECOGNIZER in readme)
        // Nothing is joined or packed into the app any more.
        assertFalse(File(root, "androidApp/models").exists())
        val build = text("androidApp/build.gradle.kts")
        assertFalse("JoinModelParts" in build || "auraface" in build)
        for (d in listOf("docs/licenses", "androidApp/src/main/assets/licenses")) {
            val aura = File(root, "$d/AuraFace-NOTICE.md").readText()
            assertTrue("Apache License" in aura && "fal" in aura, d)
            val yunet = File(root, "$d/YuNet-NOTICE.md").readText()
            assertTrue("MIT License" in yunet && "Shiqi Yu" in yunet, d)
        }
    }

    @Test
    fun theNameFieldLearnsNothingAndPeopleOpenLikeACategory() {
        val page = text("$common/ui/PeopleScreens.kt").substringAfter("internal fun PersonNameDialog(")
        assertTrue(Regex("NoKeyboardLearning \\{\\s+OutlinedTextField").containsMatchIn(page))
        assertTrue("autoCorrectEnabled = false" in page)
        assertTrue("TextFieldValue(name, TextRange(name.length))" in page, "Rename: the cursor after the name")
        assertTrue("focus.requestFocus()" in page.substringBefore("fun PersonNameField("))
        val app = text("$common/VaultApp.kt").substringAfter("Page.PEOPLE -> PeopleHost(").substringBefore("onBack = nav::leavePage)")
        assertTrue("smartAlbumToOpen = com.cairnlabs.core.gallery.OpenAlbum.Person(person)" in app)
    }

    private object AndroidSha {
        const val DETECTOR = "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4"
        const val RECOGNIZER = "2f1bb55fd852fedb992ab44178205053e84a40d5cd322bfe851c5136c399e3ca"
    }
}
