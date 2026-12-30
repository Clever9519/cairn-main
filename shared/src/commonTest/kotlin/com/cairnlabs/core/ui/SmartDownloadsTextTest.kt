package com.cairnlabs.core.ui

import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.SmartFeature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Owner 2026-12-25: the owner knows each model's size, that it is a one-time download, and how far it is. */
class SmartDownloadsTextTest {
    @Test
    fun everyRowItsSheetAndTheIntroductionSayTheSize() {
        val sizes = mapOf(SmartRowKind.THINGS to "87 MB", SmartRowKind.PEOPLE to "131 MB", SmartRowKind.TEXT to "16 MB", SmartRowKind.SPEECH to "77 MB")
        for ((kind, size) in sizes) {
            val missing = SmartRow(kind, on = false, download = ModelDownload(ModelDownload.State.MISSING, 0, 1))
            assertEquals("Off · $size download", rowState(missing, null, false).line)
            assertTrue("Download" to "$size, not downloaded" in sheetRows(missing))
        }
        val off = SmartText.OFF_BY_DEFAULT
        assertTrue("off until you turn it on" in off && "Settings › Smart search" in off && "one-time download" in off, off)
        for (size in listOf("87 MB", "131 MB", "16 MB", "77 MB")) assertTrue(size in off, size)
        assertTrue(SmartText.INTRO_ROWS.any { it.line == off })
        assertTrue("downloaded once" in SMART_HOW && "Nothing about you or your photos is sent" in SMART_FOOTER)
        assertTrue("Each photo is read once" in SMART_FOOTER && "while the feature is on" in SMART_FOOTER && "what was read is kept" in SMART_FOOTER)
    }

    @Test
    fun theQuestionsSayTheirSentences() {
        assertEquals("Download speech to text?", ModelText.askTitle(listOf(SmartFeature.SPEECH)))
        assertEquals("77 MB, once. Then it works offline. Nothing of yours is sent. Best on Wi-Fi.", ModelText.askText(listOf(SmartFeature.SPEECH)))
        assertEquals("Download what Smart search needs?", ModelText.askTitle(SmartFeature.entries))
        assertEquals("Remove the People download?", ModelText.removeOneTitle("People"))
        assertEquals("People turns off in this vault. What it found is kept. Frees 131 MB.", ModelText.removeOneText("People", 130_632_307L))
        assertEquals("Remove all downloads?" to "What needs them turns off in this vault. What was found is kept. Frees 234 MB.", ModelText.REMOVE_ASK_TITLE to ModelText.removeAskText(234_000_000L))
        assertEquals("131 MB freed", ModelText.freed(131_000_000L))
    }

    /** Downloads are the phone's: a decoy, or a vault with the feature off, never says that another vault started one. */
    @Test
    fun aDownloadOfAnotherVaultIsNotTold() {
        for (state in listOf(ModelDownload.State.DOWNLOADING, ModelDownload.State.QUEUED, ModelDownload.State.FAILED, ModelDownload.State.MISSING)) {
            val phone = mapOf(SmartFeature.FACES to ModelDownload(state, 43_000_000L, 131_000_000L), SmartFeature.TEXT_READING to ModelDownload.READY)
            val told = ownDownloads(phone, on = emptySet())
            val (here, notHere) = downloadRows(setOf(SmartRowKind.PEOPLE, SmartRowKind.TEXT), told)
            assertEquals(SmartRowKind.TEXT, here.single().kind)
            assertEquals(DownloadRow(SmartRowKind.PEOPLE, "131 MB", DownloadAction.DOWNLOAD), notHere.single())
            assertEquals("16 MB on this phone", downloadsSummary(told.values, 16_000_000L, null).title)
            assertEquals(phone, ownDownloads(phone, on = setOf(SmartFeature.FACES)))
        }
    }

    @Test
    fun downloadsListsWhatIsHereAndWhatIsNot() {
        fun d(state: ModelDownload.State, done: Long = 0L) = ModelDownload(state, done, 77_000_000L)
        val offered = setOf(SmartRowKind.SPEECH, SmartRowKind.TEXT, SmartRowKind.THINGS, SmartRowKind.PEOPLE)
        fun rows(speech: ModelDownload, going: Set<SmartFeature> = emptySet()) = downloadRows(
            offered,
            mapOf(SmartFeature.SPEECH to speech, SmartFeature.TEXT_READING to ModelDownload.READY, SmartFeature.FACES to d(ModelDownload.State.QUEUED)),
            going,
        )
        val (here, notHere) = rows(d(ModelDownload.State.MISSING))
        assertEquals(listOf(DownloadRow(SmartRowKind.TEXT, "16 MB", DownloadAction.REMOVE)), here)
        assertEquals(
            listOf(
                DownloadRow(SmartRowKind.PEOPLE, "Waiting to download", DownloadAction.STOP),
                DownloadRow(SmartRowKind.SPEECH, "77 MB", DownloadAction.DOWNLOAD),
            ),
            notHere,
        )
        assertEquals(
            DownloadRow(SmartRowKind.SPEECH, "43 of 77 MB", DownloadAction.STOP, bar = 43f / 77f),
            rows(d(ModelDownload.State.DOWNLOADING, 43_000_000L)).second.last(),
        )
        for (stopped in listOf(ModelDownload.State.FAILED, ModelDownload.State.MISSING)) {
            assertEquals(DownloadRow(SmartRowKind.SPEECH, "43 of 77 MB", DownloadAction.DOWNLOAD), rows(d(stopped, 43_000_000L)).second.last())
        }
        assertEquals(false, rows(d(ModelDownload.State.MISSING), setOf(SmartFeature.TEXT_READING)).first.single().enabled)
        assertEquals(emptyList<DownloadRow>() to emptyList<DownloadRow>(), downloadRows(emptySet(), emptyMap()))
    }

    @Test
    fun theDownloadsCardSaysWhatIsHereOrHowFar() {
        assertEquals(DownloadsSummary("234 MB on this phone", "58 GB free"), downloadsSummary(emptyList(), 234_000_000L, 58_400_000_000L))
        assertEquals(DownloadsSummary("0 MB on this phone", null), downloadsSummary(emptyList(), 0L, null))
        assertEquals("500 MB free", freeLine(500_000_000L))
        val busy = ModelDownload(ModelDownload.State.DOWNLOADING, 43_000_000L, 311_000_000L)
        assertEquals(DownloadsSummary("Downloading", "43 of 311 MB", 43f / 311f), downloadsSummary(listOf(busy, ModelDownload.READY), 0L, 1L))
    }

    @Test
    fun theQuestionNamesTheSizeOnceAndRemovingModelsKeepsResults() {
        assertEquals("Download objects in photos?", ModelText.askTitle(listOf(SmartFeature.PHOTO_SEARCH)))
        assertTrue(ModelText.askText(listOf(SmartFeature.PHOTO_SEARCH)).startsWith("87 MB, once."))
        val all = ModelText.askText(SmartFeature.entries)
        assertTrue(all.startsWith("311 MB, once: objects in photos 87 MB, people in photos 131 MB, text in photos 16 MB, speech to text 77 MB."), all)
        val total = 86_768_577L
        assertEquals("43 of 87 MB", ModelText.ofTotal(43_200_000L, total))
        assertEquals("Download 44 MB", ModelText.neededButton(total - 43_000_000L))
        val remove = ModelText.removeAskText(total)
        assertTrue("What was found is kept" in remove && "removed" !in remove, remove)
    }
}
