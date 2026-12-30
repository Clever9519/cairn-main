package com.cairnlabs.core.recovery

/**
 * The recovery words file (P19.2, Phase 19 plan G4): one printable page with the 12 words, numbered, the date it was
 * made, and three short lines on what the page is. **It names no app and no vault** (P15.4's disguise): someone who
 * finds the file learns that these are recovery words, not what they open.
 *
 * The words are the wordlist's own strings (as [com.cairnlabs.core.crypto.RecoveryPhrase.words] gives them); no string
 * joins all 12. The page is drawn from these parts and written straight to the file the owner chose: nothing else
 * keeps them (CLAUDE.md rule 2's exception).
 */
object RecoveryWordsPage {

    /** The name the file picker suggests. */
    const val FILE_NAME = "Recovery words.pdf"
    const val MIME_TYPE = "application/pdf"

    /** The [n]th name to try (from 1) where an older file must not be replaced: "Recovery words.pdf", "Recovery words 2.pdf". */
    fun fileName(n: Int): String = if (n <= 1) FILE_NAME else "Recovery words $n.pdf"

    const val TITLE = "Recovery words"

    /** Under the words: what they do, who can use them, where to keep the page. */
    val NOTES: List<String> = listOf(
        "These 12 words reset a forgotten pattern or PIN, and they open every backup.",
        "Anyone who has this page can open your backups. Keep it private.",
        "Print it, or keep it somewhere other than where your backups are.",
    )

    /** "Made on 25 November 2026." */
    fun madeOn(year: Int, month: Int, day: Int): String = "Made on $day ${MONTHS[month - 1]} $year."

    /** "1." … "12.": the number beside each word. */
    fun number(index: Int): String = "${index + 1}."

    private val MONTHS = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )
}

/** How saving the words file ended (P19.2). */
enum class SaveWordsOutcome {
    SAVED,

    /** The owner closed the file picker; nothing was written. */
    CANCELLED,

    /** It could not be written; any half-written file is removed. */
    FAILED,
}
