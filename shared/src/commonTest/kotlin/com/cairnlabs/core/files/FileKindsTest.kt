package com.cairnlabs.core.files

import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.ObjectId
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class FileKindsTest {

    private val docx = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    private val smiley = "🙂"

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun ascii(s: String) = s.encodeToByteArray()

    private fun item(mime: String, source: Long = 0) = ItemV2(
        id = ObjectId.random { Random(1).nextBytes(it) }, thumbId = ObjectId.of(ByteArray(16) { 0x7f }), mediaType = ItemV2.MEDIA_FILE,
        mimeType = mime, plaintextSize = 10, createdAt = 1, addedAt = 1, width = 0, height = 0,
        durationMs = 0, albumIds = emptyList(), modifiedOnImport = false, source = source,
    )

    @Test
    fun aSoundFileIsKnownByTheProvidersTypeThenByItsExtension() {
        assertEquals("audio/mpeg", audioMimeFor("audio/mpeg", "song.mp3"))
        assertEquals("audio/x-wav", audioMimeFor("Audio/X-WAV; charset=binary", "a.wav"), "lower case, no parameters")
        assertEquals("audio/mp4", audioMimeFor(null, "Memo.M4A"), "no type: the extension")
        assertEquals("audio/ogg", audioMimeFor("application/octet-stream", "a.ogg"))
        assertEquals("audio/ogg", audioMimeFor("application/ogg", "a.oga"))
    }

    @Test
    fun anythingThatIsNotSoundIsNotAudio() {
        assertEquals(null, audioMimeFor("application/pdf", "a.mp3"), "a type that says otherwise wins over the name")
        assertEquals(null, audioMimeFor("image/jpeg", "a.jpg"))
        assertEquals(null, audioMimeFor(null, "notes.txt"))
        assertEquals(null, audioMimeFor(null, null))
        assertEquals(null, audioMimeFor("application/octet-stream", "noextension"))
    }

    @Test
    fun aJpegIsMedia() {
        assertEquals(AddedRoute.Media, routeAdded(bytes(0xFF, 0xD8, 0xFF, 0xE0), "image/jpeg", "a.jpg"))
    }

    @Test
    fun anMp4IsMedia() {
        val head = bytes(0, 0, 0, 0x18) + ascii("ftypisom")
        assertEquals(AddedRoute.Media, routeAdded(head, "video/mp4", "a.mp4"))
    }

    @Test
    fun aPdfIsAFileEvenIfTheProviderSaysOctetStream() {
        assertEquals(
            AddedRoute.File("application/pdf"),
            routeAdded(ascii("%PDF-1.7"), "application/octet-stream", "x.bin"),
        )
    }

    @Test
    fun aDocxKeepsTheProvidersType() {
        assertEquals(AddedRoute.File(docx), routeAdded(ascii("PK\u0003\u0004"), docx, "a.docx"))
    }

    @Test
    fun noTypeFallsBackToTheExtension() {
        assertEquals(AddedRoute.File("text/markdown"), routeAdded(ascii("# hi"), null, "notes.md"))
        assertEquals(AddedRoute.File("text/plain"), routeAdded(ascii("hi"), "  ", "NOTES.TXT"))
        assertEquals(AddedRoute.File(docx), routeAdded(ascii("PK"), null, "a.DOCX"))
    }

    @Test
    fun aDeclaredTypeIsNormalised() {
        // Parameters and case go; the type itself stays.
        assertEquals(AddedRoute.File("text/plain"), routeAdded(ascii("hi"), "Text/Plain; charset=UTF-8", "a.bin"))
        assertEquals(AddedRoute.File(docx), routeAdded(ascii("PK"), docx.uppercase(), "a.bin"))
        assertEquals(AddedRoute.File("audio/mpeg"), routeAdded(ascii("ID3"), "  AUDIO/MPEG ;x=y ", null))
    }

    @Test
    fun aDeclaredTypeThatIsNotATypeFallsBackToTheExtension() {
        // Junk characters, no subtype, too long: the extension decides, then octet-stream.
        assertEquals(AddedRoute.File("text/plain"), routeAdded(ascii("hi"), "text/pl ain", "notes.txt"))
        assertEquals(AddedRoute.File("text/plain"), routeAdded(ascii("hi"), "text/plain\u0000<b>", "notes.txt"))
        assertEquals(AddedRoute.File("text/plain"), routeAdded(ascii("hi"), "text", "notes.txt"))
        assertEquals(AddedRoute.File("text/plain"), routeAdded(ascii("hi"), "/plain", "notes.txt"))
        assertEquals(AddedRoute.File("text/plain"), routeAdded(ascii("hi"), "text/", "notes.txt"))
        assertEquals(AddedRoute.File("application/octet-stream"), routeAdded(ascii("zz"), "a/b/c", null))
        assertEquals(AddedRoute.File("application/octet-stream"), routeAdded(ascii("zz"), "text/\u202Eplain", null))
        val huge = "application/" + "x".repeat(10 * 1024)
        assertEquals(AddedRoute.File("text/plain"), routeAdded(ascii("hi"), huge, "notes.txt"))
        assertEquals(AddedRoute.File("application/octet-stream"), routeAdded(ascii("zz"), huge, null))
    }

    @Test
    fun theLongestTypeAcceptedIs127Characters() {
        val longest = "application/" + "x".repeat(127 - "application/".length)
        assertEquals(AddedRoute.File(longest), routeAdded(ascii("zz"), longest, null))
        assertEquals(AddedRoute.File("application/octet-stream"), routeAdded(ascii("zz"), longest + "x", null))
    }

    @Test
    fun normalisedMimeOnRead() {
        assertEquals("application/pdf", normalizedMime("Application/PDF; x=1"))
        assertEquals(null, normalizedMime("junk junk"))
        assertEquals(null, normalizedMime(null))
        assertEquals("application/octet-stream", outgoingMime("text/<script>"))
        assertEquals("application/octet-stream", outgoingMime(""))
        assertEquals("text/csv", outgoingMime("TEXT/CSV;header=present"))
    }

    @Test
    fun nothingKnownIsOctetStream() {
        assertEquals(AddedRoute.File("application/octet-stream"), routeAdded(ascii("zzzz"), null, null))
    }

    @Test
    fun anMp3IsAFileForNow() {
        assertEquals(AddedRoute.File("audio/mpeg"), routeAdded(ascii("ID3"), "audio/mpeg", "a.mp3"))
    }

    @Test
    fun aBlankNameIsFile() {
        assertEquals("File", displayName("  "))
        assertEquals("File", displayName(null))
    }

    @Test
    fun controlCharactersAreRemoved() {
        assertEquals("abc.pdf", displayName("a\u0000b\nc.pdf"))
    }

    @Test
    fun bidiAndC1ControlsAreRemoved() {
        // Shown reversed, this would read "invoiceexe.pdf".
        assertEquals("invoicefdp.exe", displayName("invoice\u202Efdp.exe"))
        val all = "\u0080\u009F\u061C\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"
        assertEquals("ab", displayName("a${all}b"))
        assertEquals("File", displayName(all))
        assertEquals("invoicefdp.exe", safeFileName("invoice\u202Efdp.exe", "bin"))
        // Ordinary text in other scripts stays.
        assertEquals("\u0645\u0644\u0641.pdf", displayName("\u0645\u0644\u0641.pdf"))
    }

    @Test
    fun aLongNameIsCutWithoutSplittingAnEmoji() {
        assertEquals("a".repeat(254), displayName("a".repeat(254) + smiley))
        assertEquals(255, displayName("a".repeat(300)).length)
    }

    @Test
    fun safeNamesCannotEscapeTheFolder() {
        val up = safeFileName("../../x.pdf", "bin")
        assertFalse(up.contains('/'))
        assertFalse(up.startsWith(".."))
        assertNotEquals("..", safeFileName("..", "bin"))
        assertNotEquals(".", safeFileName(".", "bin"))
        assertEquals("a_b_c.txt", safeFileName("a/b\\c.txt", "bin"))
        assertEquals("a_b_c_d_e_f_g_h.txt", safeFileName("a:b*c?d\"e<f>g|h.txt", "bin"))
    }

    @Test
    fun safeNamesKeepTheExtensionWhenCut() {
        val cut = safeFileName("a".repeat(300) + ".pdf", "bin")
        assertTrue(cut.endsWith(".pdf"))
        assertTrue(cut.encodeToByteArray().size <= 120)
        val emoji = safeFileName(smiley.repeat(100) + ".pdf", "bin")
        assertEquals(smiley.repeat(29) + ".pdf", emoji) // 116 + 4 bytes, no code point split
    }

    @Test
    fun safeNamesGetTheFallbackExtension() {
        assertEquals("report.pdf", safeFileName("report", "pdf"))
        assertEquals("report.pdf", safeFileName("report.pdf", "bin"))
    }

    @Test
    fun kinds() {
        assertEquals(FileKind.SCAN, fileKindOf(item("application/pdf", ItemV2.SOURCE_SCANNER)))
        assertEquals(FileKind.PDF, fileKindOf(item("application/pdf")))
        assertEquals(FileKind.PDF, fileKindOf(item("Application/PDF")))
        assertEquals(FileKind.TEXT, fileKindOf(item("text/csv")))
        assertEquals(FileKind.TEXT, fileKindOf(item("text/plain")))
        assertEquals(FileKind.OTHER, fileKindOf(item(docx)))
        // A type stored before P16.5's final review, with parameters, still reads right.
        assertEquals(FileKind.TEXT, fileKindOf(item("Text/Plain; charset=utf-8")))
        assertEquals(FileKind.OTHER, fileKindOf(item("text/plain<junk>")))
    }

    @Test
    fun extensionsForKnownTypes() {
        assertEquals("pdf", extensionForMime("application/pdf"))
        assertEquals("txt", extensionForMime("Text/Plain; charset=utf-8"))
        assertEquals("docx", extensionForMime(docx))
        assertEquals(null, extensionForMime("application/x-unknown"))
    }

    // ---- An MP4 that holds only sound (S25, 2026-12-26) ----

    private fun mp4(brand: String) = bytes(0, 0, 0, 0x18) + ascii("ftyp$brand") + ByteArray(8)

    @Test
    fun anMp4sOwnBrandSaysItIsSound() {
        for (brand in listOf("M4A ", "M4B ", "M4P ")) {
            val s = maybeSound(mp4(brand), "application/octet-stream", null)!!
            assertEquals("audio/mp4" to true, s.mimeType to s.certain, brand)
        }
    }

    @Test
    fun aGenericMp4MayBeSoundOnlyWhenItsTypeOrNameSaysSo() {
        for (brand in listOf("isom", "mp42", "iso2", "dash")) {
            assertEquals("audio/mp4" to false, maybeSound(mp4(brand), "audio/mp4", "a")!!.let { it.mimeType to it.certain }, brand)
            assertEquals(false, maybeSound(mp4(brand), null, "memo.m4a")!!.certain, brand)
            assertEquals(null, maybeSound(mp4(brand), "video/mp4", "clip.mp4"), brand)
            assertEquals(null, maybeSound(mp4(brand), null, "clip.mp4"), brand)
        }
        assertEquals("audio/3gpp", maybeSound(mp4("3gp4"), "audio/3gpp", "memo.3gp")?.mimeType)
        assertEquals(null, maybeSound(mp4("3gp4"), "video/3gpp", "clip.3gp"))
    }

    @Test
    fun nothingElseIsEverTakenForSoundThisWay() {
        assertEquals(null, maybeSound(mp4("M4V "), "video/x-m4v", "a.m4v"))
        assertEquals(null, maybeSound(mp4("qt  "), "audio/mp4", "a.m4a"))
        assertEquals(null, maybeSound(mp4("heic"), "audio/mp4", "a.m4a"))
        assertEquals(null, maybeSound(ascii("ID3"), "audio/mpeg", "a.mp3"), "an MP3 stays a file, for now")
        assertEquals(null, maybeSound(ByteArray(0), "audio/mp4", "a.m4a"))
    }
}
