package com.cairnlabs.core.media

import com.cairnlabs.core.crypto.VaultCrypto

/**
 * Finds location in an ISO base media file (P6.2b): HEIC, HEIF and AVIF
 * photos, and MP4, QuickTime and 3GP videos. Nothing is resized, so every
 * offset in the file (a video's sample tables, a HEIF's item locations) stays
 * valid.
 *
 * - **`©xyz`** (Android, Samsung and Apple cameras) and **`loci`** (3GPP)
 *   boxes, under `udta` in the movie or a track: renamed `free`, contents
 *   zeroed. Players already skip `free` boxes.
 * - **Apple's `com.apple.quicktime.location.*` values** (`meta` → `keys` +
 *   `ilst`): the value bytes are zeroed.
 * - **A HEIF's `Exif` item**: its GPS block cleared in place, as for a JPEG;
 *   an EXIF that will not parse is zeroed whole.
 * - **XMP** (`XMP_` box, Adobe's XMP `uuid` box, a HEIF `mime` item) that
 *   mentions GPS: a box is renamed `free` and zeroed, an item overwritten
 *   with spaces.
 *
 * Boxes must nest properly; anything else throws [LocationNotRemovedException]
 * (decision 3). At the top level, bytes after the movie or the HEIF metadata
 * that are not a box (Samsung appends a trailer to some videos) are left
 * alone: no player reads them. Out of scope (spec §4): GPS recorded as a
 * timed data track (dashcams, action cameras).
 */
internal object IsoBmffLocation {

    fun scan(view: FileView): List<LocationPatch> {
        val out = PatchList(view)
        Walk(view, out).top()
        return out.patches
    }

    private class Box(val type: Int, val start: Long, val payload: Long, val end: Long)

    private class Walk(val view: FileView, val out: PatchList) {

        fun fail(why: String): Nothing = throw LocationNotRemovedException(why)

        /** The box at [at] inside [parentEnd], or null if there is no valid header there. */
        fun header(at: Long, parentEnd: Long, top: Boolean): Box? {
            if (parentEnd - at < 8) return null
            val size32 = view.u32(at)
            val type = view.u32(at + 4).toInt()
            var payload = at + 8
            val size = when (size32) {
                1L -> {
                    if (parentEnd - at < 16) return null
                    payload = at + 16
                    view.u64(at + 8)
                }
                0L -> if (top) parentEnd - at else return null
                else -> size32
            }
            if (size < payload - at || at + size > parentEnd) return null
            if (type == UUID) payload += 16
            if (payload > at + size) return null
            return Box(type, at, payload, at + size)
        }

        fun top() {
            var at = 0L
            var sawMain = false
            var boxes = 0
            while (at < view.size) {
                val box = header(at, view.size, top = true)
                if (box == null) {
                    if (sawMain) return // a trailer no player reads
                    fail("the file is not made of boxes")
                }
                if (++boxes > MAX_BOXES) fail("too many boxes")
                when (box.type) {
                    MOOV -> { container(box, 1); sawMain = true }
                    META -> { meta(box, 1); sawMain = true }
                    UUID -> uuid(box)
                }
                at = box.end
            }
            if (!sawMain) fail("no movie or HEIF metadata found")
        }

        /** The children of [box], strictly nested. QuickTime may end a list with four zero bytes. */
        inline fun children(box: Box, from: Long = box.payload, each: (Box) -> Unit) {
            var at = from
            var n = 0
            while (at < box.end) {
                val child = header(at, box.end, top = false)
                if (child == null) {
                    val rest = box.end - at
                    if (rest < 8 && (0 until rest).all { view.u8(at + it) == 0 }) return
                    fail("a box does not fit inside its parent")
                }
                if (++n > MAX_BOXES) fail("too many boxes")
                each(child)
                at = child.end
            }
        }

        fun container(box: Box, depth: Int) {
            if (depth > MAX_DEPTH) fail("boxes nested too deep")
            children(box) { c ->
                when (c.type) {
                    TRAK, UDTA -> container(c, depth + 1)
                    META -> meta(c, depth + 1)
                    XYZ, LOCI -> blank(c)
                    XMP_BOX -> if (mentionsGps(c.payload, c.end)) blank(c)
                    UUID -> uuid(c)
                }
            }
        }

        /** Renames [box] to `free` and zeroes everything after its size and type. */
        fun blank(box: Box) {
            out.put(box.start + 4, byteArrayOf(0x66, 0x72, 0x65, 0x65)) // "free"
            val from = if (view.u32(box.start) == 1L) box.start + 16 else box.start + 8
            out.fill(from, box.end - from, 0)
        }

        fun uuid(box: Box) {
            val id = box.payload - 16
            if ((0 until 16).all { view.u8(id + it) == XMP_UUID[it].toInt() and 0xFF } && mentionsGps(box.payload, box.end)) blank(box)
        }

        fun mentionsGps(from: Long, to: Long): Boolean {
            val bytes = view.bytes(from, to - from)
            return bytes.mentions(GPS_TEXT).also { VaultCrypto.wipe(bytes) }
        }

        // ---- meta: Apple's key list, and HEIF items ----------------------------

        private class Item(val type: Int, val contentType: String?)

        private class Location(val method: Int, val base: Long, val extents: List<Pair<Long, Long>>)

        fun meta(box: Box, depth: Int) {
            if (depth > MAX_DEPTH) fail("boxes nested too deep")
            // ISO's meta is a full box (4 bytes of version and flags first); QuickTime's is not.
            val first = if (view.ascii(box.payload + 4, "hdlr")) box.payload else box.payload + 4
            val locationKeys = HashSet<Long>()
            var ilst: Box? = null
            val items = HashMap<Long, Item>()
            val locations = HashMap<Long, Location>()
            var idat: Box? = null
            children(box, first) { c ->
                when (c.type) {
                    KEYS -> keys(c, locationKeys)
                    ILST -> ilst = c
                    IINF -> iinf(c, items)
                    ILOC -> iloc(c, locations)
                    IDAT -> idat = c
                    UDTA, TRAK -> container(c, depth + 1)
                    XYZ, LOCI -> blank(c)
                    XMP_BOX -> if (mentionsGps(c.payload, c.end)) blank(c)
                    UUID -> uuid(c)
                }
            }
            ilst?.let { list ->
                children(list) { entry ->
                    if (entry.type == XYZ || (entry.type.toLong() and 0xFFFF_FFFFL) in locationKeys) {
                        children(entry) { value ->
                            // 'data': 4 bytes of type, 4 of locale, then the value.
                            if (value.type == DATA) out.fill(value.payload + 8, value.end - value.payload - 8, 0)
                        }
                    }
                }
            }
            for ((id, item) in items) {
                val exif = item.type == EXIF
                val xmp = item.type == MIME && item.contentType == "application/rdf+xml"
                if (!exif && !xmp) continue
                val where = locations[id] ?: fail("a metadata item has no location")
                val extents = where.extents.map { (offset, length) ->
                    val at = when (where.method) {
                        0 -> where.base + offset
                        1 -> (idat ?: fail("an item lives in a missing idat")).payload + where.base + offset
                        else -> fail("an item built from other items")
                    }
                    val limit = if (where.method == 1) idat!!.end else view.size
                    if (length <= 0 || at < 0 || at + length > limit) fail("an item points outside its data")
                    Pair(at, length)
                }
                val total = extents.sumOf { it.second }
                if (total > FileView.MAX_BLOCK) fail("metadata too large to hold")
                val block = ByteArray(total.toInt())
                var filled = 0
                for ((at, length) in extents) {
                    val part = view.bytes(at, length)
                    part.copyInto(block, filled)
                    VaultCrypto.wipe(part)
                    filled += length.toInt()
                }
                val changed = block.copyOf()
                if (exif) {
                    // The item starts with the offset from its fifth byte to the TIFF header.
                    val tiff = if (block.size >= 4) 4L + be32(block, 0) else -1L
                    val cleared = if (tiff in 4 until block.size) TiffGps.clear(ArrayTiffBytes(changed), tiff) else null
                    if (cleared == null) changed.fill(0)
                } else if (block.mentions(GPS_TEXT)) {
                    changed.fill(0x20)
                }
                out.diff(block, changed, extents)
            }
        }

        /** Apple's key list: which 1-based indices name a location value. */
        fun keys(box: Box, into: MutableSet<Long>) {
            var at = box.payload + 8 // version and flags, entry count
            var index = 1L
            val count = view.u32(box.payload + 4)
            while (index <= count) {
                if (at + 8 > box.end) fail("a key list is cut short")
                val size = view.u32(at)
                if (size < 8 || at + size > box.end) fail("a key does not fit")
                val name = view.bytes(at + 8, size - 8)
                if (name.decodeToString().startsWith("com.apple.quicktime.location")) into += index
                VaultCrypto.wipe(name)
                at += size
                index++
            }
        }

        fun iinf(box: Box, into: MutableMap<Long, Item>) {
            val version = view.u8(box.payload)
            val first = box.payload + 4 + if (version == 0) 2 else 4
            children(box, first) { infe ->
                if (infe.type != INFE) return@children
                val v = view.u8(infe.payload)
                if (v < 2) return@children // no item type before version 2
                var at = infe.payload + 4
                val id = if (v == 2) view.u16(at).toLong().also { at += 2 } else view.u32(at).also { at += 4 }
                at += 2 // protection index
                val type = view.u32(at).toInt()
                at += 4
                at = skipString(at, infe.end) // item name
                val contentType = if (type == MIME) readString(at, infe.end) else null
                into[id] = Item(type, contentType)
            }
        }

        fun iloc(box: Box, into: MutableMap<Long, Location>) {
            val version = view.u8(box.payload)
            if (version > 2) fail("an unknown item location version")
            var at = box.payload + 4
            val sizes = view.u8(at)
            val more = view.u8(at + 1)
            at += 2
            val offsetSize = sizes shr 4
            val lengthSize = sizes and 0xF
            val baseSize = more shr 4
            val indexSize = if (version >= 1) more and 0xF else 0
            val count = if (version < 2) view.u16(at).toLong().also { at += 2 } else view.u32(at).also { at += 4 }
            for (i in 0 until count) {
                if (at >= box.end) fail("an item location list is cut short")
                val id = if (version < 2) view.u16(at).toLong().also { at += 2 } else view.u32(at).also { at += 4 }
                var method = 0
                if (version >= 1) {
                    method = view.u16(at) and 0xF
                    at += 2
                }
                val dataReference = view.u16(at)
                at += 2
                val base = view.sized(at, baseSize)
                at += baseSize
                val extentCount = view.u16(at)
                at += 2
                val extents = ArrayList<Pair<Long, Long>>()
                repeat(extentCount) {
                    at += indexSize.also { view.sized(at, it) }
                    val offset = view.sized(at, offsetSize)
                    at += offsetSize
                    val length = view.sized(at, lengthSize)
                    at += lengthSize
                    extents += Pair(offset, length)
                }
                if (at > box.end) fail("an item location list is cut short")
                // Data in another file cannot be checked; it only matters for the items we clean.
                into[id] = Location(if (dataReference != 0) -1 else method, base, extents)
            }
        }

        fun skipString(from: Long, end: Long): Long {
            var at = from
            while (at < end && view.u8(at) != 0) at++
            return at + 1
        }

        fun readString(from: Long, end: Long): String {
            val stop = minOf(skipString(from, end) - 1, end)
            if (stop <= from) return ""
            val bytes = view.bytes(from, minOf(stop - from, 256))
            return bytes.decodeToString().also { VaultCrypto.wipe(bytes) }
        }
    }

    private fun be32(a: ByteArray, at: Int): Long =
        ((a[at].toLong() and 0xFF) shl 24) or ((a[at + 1].toLong() and 0xFF) shl 16) or
            ((a[at + 2].toLong() and 0xFF) shl 8) or (a[at + 3].toLong() and 0xFF)

    private fun fourcc(s: String): Int = s.fold(0) { acc, c -> (acc shl 8) or (c.code and 0xFF) }

    private val MOOV = fourcc("moov")
    private val TRAK = fourcc("trak")
    private val UDTA = fourcc("udta")
    private val META = fourcc("meta")
    private val KEYS = fourcc("keys")
    private val ILST = fourcc("ilst")
    private val DATA = fourcc("data")
    private val IINF = fourcc("iinf")
    private val INFE = fourcc("infe")
    private val ILOC = fourcc("iloc")
    private val IDAT = fourcc("idat")
    private val UUID = fourcc("uuid")
    private val LOCI = fourcc("loci")
    private val XMP_BOX = fourcc("XMP_")
    private val EXIF = fourcc("Exif")
    private val MIME = fourcc("mime")
    private val XYZ = (0xA9 shl 24) or ('x'.code shl 16) or ('y'.code shl 8) or 'z'.code

    /** Adobe's XMP box: BE7ACFCB-97A9-42E8-9C71-999491E3AFAC. */
    private val XMP_UUID = byteArrayOf(
        0xBE.toByte(), 0x7A, 0xCF.toByte(), 0xCB.toByte(), 0x97.toByte(), 0xA9.toByte(), 0x42, 0xE8.toByte(),
        0x9C.toByte(), 0x71, 0x99.toByte(), 0x94.toByte(), 0x91.toByte(), 0xE3.toByte(), 0xAF.toByte(), 0xAC.toByte(),
    )

    private const val MAX_BOXES = 100_000
    private const val MAX_DEPTH = 12
}
