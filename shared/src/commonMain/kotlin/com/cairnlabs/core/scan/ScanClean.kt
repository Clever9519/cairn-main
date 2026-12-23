package com.cairnlabs.core.scan

/**
 * The look chosen for one page, in the order the Scan board lists them. P34 (Owner's Q2, 2026-12-17): Sealed Scan's
 * five looks replace P32.9's Document, Grey and B&W; the pixel work is [ScanFilters]. Labels keep Cairn's words.
 */
enum class CleanUp(val label: String) {
    /** The page as taken. */
    ORIGINAL("Original"),

    /** White balance, the light evened, a straight stretch; colour kept, no sharpening (Sealed's Clean). */
    CLEAN("Clean"),

    /** A local threshold on the evened page with soft, anti-aliased edges (Sealed's Crisp B&W); saved as 8-bit grey. */
    BLACK_WHITE("B&W"),

    /** The light evened in grey, then edge-keeping smoothing (Sealed's Grayscale). */
    GREY("Grey"),

    /** For cards, photos and colour pages: the light evened, then levels and colour (Sealed's Vivid). */
    VIVID("Vivid"),
}
