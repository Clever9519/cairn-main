package com.cairnlabs.core.sync

import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.v2.DamagedV2Exception
import com.cairnlabs.core.format.v2.Sections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Build 22 (Owner, 2026-12-24: the search branch's words must "slot in later" with no format break): a reader on today's
 * format keeps what a newer writer adds, so an iPhone that backs up, restores or syncs a set that an Android phone with
 * search wrote never drops or overwrites its extra parts.
 */
class FutureDataKeptTest {

    /** A bundle section of a type this build does not know (the search branch's words are type 3) is skipped by its length. */
    @Test
    fun anUnknownSectionIsSkippedNotRefused() {
        val magic = byteArrayOf(1, 2, 3, 4, 5, 6)
        val body = byteArrayOf(3) + VaultCrypto.u64(4) + byteArrayOf(9, 9, 9, 9) + // a section type 3, four bytes
            byteArrayOf(Sections.TYPE_THUMBNAIL.toByte()) + VaultCrypto.u64(2) + byteArrayOf(7, 7) +
            ByteArray(Sections.HEADER_BYTES) // the end marker
        val total = body.size + Sections.TRAILER_BYTES
        val bytes = body + magic + VaultCrypto.u64(total.toLong()) + ByteArray(32)
        val found = Sections.scan(MemorySource(bytes), 0, DamagedV2Exception.Part.BACKUP, magic)
        assertEquals(listOf(Sections.TYPE_THUMBNAIL), found.map { it.type })
        assertEquals((Sections.HEADER_BYTES + 4 + Sections.HEADER_BYTES).toLong(), found.single().offset)
    }

    /** Another phone's files on Drive that this build does not know (`d/<device>/index2`) are names it never acts on. */
    @Test
    fun anotherPhonesUnknownFilesAreLeftAlone() {
        val device = "0123456789abcdef0123456789abcdef"
        for (name in listOf("d/$device/words/0000000000000001", "d/$device/index2", "s/$device")) {
            assertEquals(SyncNames.Other, SyncNames.parse(name), name)
        }
        // The search branch's words have slotted in (§27.7): `d/<device>/words` is now a name this build knows.
        assertTrue(SyncNames.parse("d/$device/words") is SyncNames.Words)
        // A sync deletes only its own change logs (and revokes, by name): never a file it reads as Other.
        assertTrue(SyncNames.parse("d/$device/log/0000000000000001") is SyncNames.Log)
    }
}
