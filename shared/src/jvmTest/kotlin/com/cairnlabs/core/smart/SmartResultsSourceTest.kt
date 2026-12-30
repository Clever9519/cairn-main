package com.cairnlabs.core.smart

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** How the Android host lets go of a feature's results and answers about faces (review fixes 2026-12-26), read as source. */
class SmartResultsSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val host = File(root, "shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").readText().replace("\r\n", "\n")
    private val app = File(root, "shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt").readText().replace("\r\n", "\n")
    private fun body(start: String) = host.substringAfter(start).substringBefore("\n    }\n")

    @Test
    fun offAndDeleteLetGoAtOnceOnTheMainThread() {
        val switches = mapOf(
            "setPhotoSearch" to "KIND_IMAGE_VECTORS", "setFaces" to "KIND_FACES", "setTextReading" to "KIND_TEXT",
            "setColours" to "KIND_COLOURS", "setSpeech" to "KIND_TRANSCRIPTS",
        )
        for ((name, kind) in switches) {
            val main = body("override fun $name(").substringAfter("mainHandler.post {")
            assertTrue("if (ok && !on) {" in main && "resultsGone(com.cairnlabs.core.format.v2.SmartShard.$kind)" in main.substringBefore("onDone(ok)"), name)
        }
        assertTrue("resultsGone(kind)" in body("override fun deleteSmartResults(").substringAfter("mainHandler.post {").substringBefore("onDone(ok)"))
        val gone = body("private fun resultsGone(")
        for (what in listOf("pictureWords", "colourWords", "transcriptWords", "faceIndex", "peopleWords")) assertTrue("$what.wipe()" in gone, what)
        assertTrue("KIND_IMAGE_VECTORS -> wipePhotoVectors()" in gone)
        assertTrue("galleryView.resultsGone(kind)" in gone && "gallery?.refresh()" in gone)
    }

    /** Read from the vault just before the switch went off: not kept either. */
    @Test
    fun aLateLoadKeepsNothingOfAFeatureThatIsOff() {
        val photos = body("private fun loadPhotoVectors(")
        assertTrue(photos.indexOf("categoryRuns.vectorsLoaded(") in 0 until photos.indexOf("if (vault.isLocked || !vault.photoSearchOn) wipePhotoVectors()"))
        assertTrue("if (vault.isLocked || !vault.coloursOn) colourWords.wipe()" in body("private fun loadColourWords("))
        assertTrue("if (vault.isLocked || !vault.speechOn) transcriptWords.wipe()" in body("private fun loadTranscriptWords("))
        assertTrue("if (!vault.textReadingOn) pictureWords.wipe()" in body("private fun loadPictureWords("))
        val people = body("private fun loadPeopleWords(").substringAfter("if (vault.isLocked || !vault.facesOn) {")
        assertTrue("faceIndex.wipe()" in people && "peopleWords.wipe()" in people)
    }

    /** What the categories were worked out from never outlives the vectors: every wipe says so, the lock's too. */
    @Test
    fun theVectorsAreWipedInOnePlace() {
        val wipe = body("private fun wipePhotoVectors(")
        assertTrue("photoVectors.wipe()" in wipe && "categoryRuns.vectorsWiped()" in wipe)
        assertEquals(1, Regex("photoVectors\\.wipe\\(\\)").findAll(host).count())
        assertTrue("wipePhotoVectors()" in host.substringAfter("lock.manager.addLockListener {").substringBefore("mainHandler.post(clearTextProgress)"))
    }

    /** Back from Recently deleted: every kind is read again, faces on their own thread and once. */
    @Test
    fun aRestoredItemIsReadAgainForEveryKind() {
        val restored = body("private fun lookForRestored(")
        assertTrue(restored.indexOf("categoryRuns.forget()") in 0 until restored.indexOf("smartIo.execute { loadPictureWords(vault, faces = false) }"))
        assertTrue("if (vault.facesOn) facesIo.execute { loadFaces(vault) }" in restored)
        val all = body("private fun loadPictureWords(")
        for (kind in listOf("loadColourWords(vault)", "loadPhotoVectors(vault)", "loadTranscriptWords(vault)", "if (faces) facesIo.execute { loadFaces(vault) }", "SmartShard.KIND_TEXT")) {
            assertTrue(kind in all, kind)
        }
    }

    /** The categories as albums give way to whatever else is asked of their thread; the logic is CategoryRunsTest's. */
    @Test
    fun aSearchNeverWaitsForAllTheCategories() {
        for (f in listOf("override fun searchByMeaning(", "override fun searchNoteText(", "override fun categorize(")) {
            assertTrue("answerOnMeaningIo {" in body(f) && "meaningIo.execute" !in body(f), f)
        }
        val run = body("private fun workOutCategories(")
        assertTrue("keepGoing = { categoryRuns.goesOn(run, vault.isLocked) }" in run)
        assertTrue("if (!run.stopped || !loadCategoryAlbums(vault)) letGoOfText()" in run)
        assertTrue("keepGoing = { !vault.isLocked }" in body("override fun categorize("))
    }

    @Test
    fun onlyTheLatestSearchAnswers() {
        val search = body("override fun searchByMeaning(")
        assertTrue("val asked = com.cairnlabs.core.find.ItemSearch.askMeaning()" in search)
        assertTrue("if (com.cairnlabs.core.find.ItemSearch.answerMeaning(asked, shown)) onDone(shown)" in search && "hits.takeIf { vault.photoSearchOn }" in search)
        assertEquals(1, Regex("ItemSearch\\.meaning = ").findAll(search).count(), "only where it cannot run")
        val effect = app.substringAfter("LaunchedEffect(search.query, vault.photoSearchOn, model.smartChanges) {").substringBefore("\n    }\n")
        assertTrue("ItemSearch.forgetAsked()" in effect.substringBefore("delay("))
        assertTrue("if (terms.isEmpty()) com.cairnlabs.core.find.ItemSearch.meaning = null" in effect)
    }

    /** People and categories as albums: worked out off the main thread, never shown from before a correction, nor in another vault. */
    @Test
    fun albumsOfPeopleAndCategoriesComeFromWhatTheVaultHoldsNow() {
        val people = body("private fun showPeopleAlbums(")
        assertTrue("mainHandler.post {" in people && "lock.manager.vault !== vault || vault.isLocked || !vault.facesOn" in people)
        assertTrue(people.indexOf("if (vault.smartPeople != kept) return@post") in 0 until people.indexOf("foundPeople(shown)"))
        assertTrue("meaningIo.execute { workOutCategories(vault) }" in body("private fun loadCategoryAlbums("))
        val categories = body("private fun workOutCategories(")
        assertTrue("THREAD_PRIORITY_BACKGROUND" in categories && "else if (!searchHasText)" in body("private fun letGoOfText("))
        val main = categories.substringAfter("mainHandler.post {")
        assertTrue("lock.manager.vault !== vault || vault.isLocked || !vault.photoSearchOn" in main)
        assertTrue(main.indexOf("if (!categoryRuns.mayShow(run, vault.smartCategories)) {") in 0 until main.indexOf("foundCategories(found)"))
    }

    /** "Who is this?" and the People page never wait for the smart worker, which reads a recording for minutes. */
    @Test
    fun facesAnswerOnTheirOwnThread() {
        for (f in listOf("override fun people(", "override fun facesIn(", "override fun faceCrop(")) {
            assertTrue("facesIo.execute {" in body(f) && "smartIo" !in body(f), f)
        }
        assertFalse(Regex("smartIo\\.execute \\{ (if \\(!vault.isLocked\\) )?(loadFaces|loadPeopleWords)").containsMatchIn(host), "one thread for the face index")
        assertEquals(Regex("loadFaces\\(vault\\)").findAll(host).count(), Regex("facesIo\\.execute \\{ loadFaces\\(vault\\) \\}").findAll(host).count())
        val sandbox = File(root, "shared/src/androidMain/kotlin/com/cairnlabs/core/sandbox/DecodeSandbox.kt").readText().replace("\r\n", "\n")
        assertTrue("= inTurn { decode(" in sandbox && "= inTurn { drawPage(" in sandbox && "synchronized(turn) { if (generation == started) ask() else null }" in sandbox)
        assertTrue("turn" !in sandbox.substringAfter("fun end() {").substringBefore("\n    }\n").replace("return", ""), "the lock never waits for a picture")
    }

    /** A sheet that is still being worked out ends with its selection, its photo, its tab and the camera. */
    @Test
    fun aLateSheetNeverOpens() {
        val ui = File(root, "shared/src/commonMain/kotlin/com/cairnlabs/core/ui")
        assertTrue("corrections?.askPeople(chosenItems) { model.selection == asked }" in File(ui, "GalleryScreen.kt").readText())
        assertTrue("corrections?.askWho(target) { pages.getOrNull(pager.currentPage)?.id == target.id }" in File(ui, "ViewerScreen.kt").readText())
        assertTrue("parts.corrections.close()" in app.substringAfter("LaunchedEffect(tab) {").substringBefore("}"))
        assertTrue("corrections.close()" in app.substringAfter("LaunchedEffect(cameraOpen) {").substringBefore("\n"))
    }

    /** A feature turned back on with nothing left for it says so off the smart worker, and never over what the loop said. */
    @Test
    fun aFinishedFeatureIsShownWithoutWaitingForTheSmartWorker() {
        val saved = body("override fun smartSaved(")
        assertTrue("filterTo(HashSet()) { smartProgressOf(it) == null }" in saved.substringBefore("vaultIo.execute {"))
        assertTrue("loop?.finished(unknown)" in saved.substringAfter("vaultIo.execute {") && "smartIo" !in saved)
        assertTrue("if (smartIndex?.second === loop && !vault.isLocked) finished.forEach(::showFinished)" in saved)
        assertTrue("if (smartProgressOf(p.kind) != null) return" in body("private fun showFinished("))
    }

    @Test
    fun theLoopIsToldOfNewItemsByTheVaultAndNotByOneTabsCount() {
        assertTrue("LaunchedEffect(vault) { host.startSmartIndex(vault) }" in app)
        assertFalse("model.totalItems) { host.startSmartIndex" in app)
        // Told under the vault's change lock, so it only posts.
        assertTrue("soon = { start -> mainHandler.post { start(); lookForRestored(vault) } }" in body("override fun startSmartIndex("))
    }

    @Test
    fun theSearchsButtonAndBothWaysBackKeepWhereSmartFeaturesWasOpened() {
        assertTrue("page = Page.SMART_INTRO else nav.openSmart()" in app && "onChoose = nav::openSmart" in app)
        assertTrue("onCloseGroup = nav::leaveGroup" in app && "onLeaveGroup = { page = Page.HOME; nav.leaveGroup() }" in app)
        val settings = File(root, "shared/src/commonMain/kotlin/com/cairnlabs/core/ui/SettingsScreens.kt").readText()
        assertTrue("VaultIconButton(onClick = onLeaveGroup) { Icon(VaultIcons.ArrowBack" in settings)
    }
}
