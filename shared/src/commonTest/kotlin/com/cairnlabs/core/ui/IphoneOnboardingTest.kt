package com.cairnlabs.core.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P33.22: the iPhone's onboarding words (`IphoneFirstRunWords`): the five pages, and what they may not say. */
class IphoneOnboardingTest {

    private val w = IphoneFirstRunWords

    private val everything: List<String> =
        w.ONBOARDING.flatMap { page -> listOfNotNull(page.title, page.body) + page.rows.flatMap { listOf(it.title, it.line) } } +
            w.HOW_ROWS.flatMap { listOf(it.title, it.line) } + w.KINDS + w.BACKUP_PATH +
            listOf(w.CONTINUE, w.CREATE, w.SKIP, w.RESTORE, w.HOW, w.HOW_CLOSE, w.LOSE_BOTH, w.YOU_SEE, w.IS_STORED, w.YOUR_PIN, w.DECOY_PIN)

    @Test
    fun fivePagesInAndroidsOrder() {
        assertEquals(ONBOARDING_PAGES.map { it.title }, w.ONBOARDING.map { it.title })
        // The fifth is Smart Search (Owner 2026-12-29). Its third row, words in photos, comes to the page and here together.
        assertEquals(listOf(0, 3, 4, 2, 2, 1), w.ONBOARDING.map { it.rows.size })
        assertEquals("Create My Vault", w.CREATE)
        assertEquals("I Already Have a Backup", w.RESTORE)
        assertEquals("How It Works in Detail", w.HOW)
        assertEquals(listOf("Photos", "Videos", "Doc Scans", "Files", "Recordings", "Notes"), w.KINDS)
    }

    @Test
    fun nothingNamesAndroidOrWhatTheIphoneLacks() {
        // Page 5's title is Android's and the picture's, word for word.
        for (line in everything - "Lose your phone, not your photos") {
            for (word in listOf("Android", "Google", "gallery", "flight mode", "this phone", "your phone", "disguise", "intruder", "iCloud", "screenshot")) {
                assertFalse(word.lowercase() in line.lowercase(), "$word in: $line")
            }
            // No Pro label, price or trial line until P33.16.
            assertFalse(Regex("\\bPro\\b|\\btrial\\b|\\bpay\\b|\\bfree\\b|\\bprice\\b", RegexOption.IGNORE_CASE).containsMatchIn(line), line)
        }
    }

    /** Items 7 to 9: the words pages, the first photo and the proof. */
    @Test
    fun theWordsPagesAndTheFirstPhoto() {
        assertEquals("You need them if you forget your PIN, or to open a backup on a new phone. Made on this iPhone, and we never see them.", w.wordsBody("PIN"))
        assertEquals("Show the Words", w.SHOW_WORDS)
        assertEquals("I Wrote Them Down", w.WROTE_DOWN)
        assertEquals("12 recovery words, hidden. Tap Show the Words to see them.", w.WORDS_HIDDEN)
        assertEquals("Write them on paper. A photo of them in Photos isn't safe.", w.KEEP_NOTE)
        assertEquals(700, w.WORDS_WAIT_MS)
        assertEquals("Vault ready. Take your first private photo.", w.CAMERA_TITLE)
        assertEquals("Doc Scan is here too, right next to Photo.", w.CAMERA_LINE)
        assertEquals("Copies in Photos", w.IN_PHOTOS)
        for (line in listOf(w.wordsBody("pattern"), w.KEEP_NOTE, w.WORDS_HIDDEN)) assertFalse("everything" in line || "gallery" in line, line)
        // Android's own stay as they are.
        assertTrue("Made on this phone" in OnboardingText.wordsBody("PIN"))
        assertEquals("Doc scan is here too, right next to Photo.", FIRST_CAMERA_LINE)
    }

    @Test
    fun theIphonesOwnParts() {
        assertTrue(w.ONBOARDING[0].body!!.endsWith("on your iPhone. What its camera takes never goes to Photos."))
        assertEquals("Argon2id and Secure Enclave", w.ONBOARDING[1].rows[1].title)
        assertEquals("Argon2id and Secure Enclave", w.HOW_ROWS[1].title)
        assertTrue("Without this iPhone" in w.HOW_ROWS[1].line)
        // As the policy and About Security say: build 22 (P33.14b) brings Google Drive backup online, and the Smart
        // features download their models once when turned on (2026-12-25); nothing else.
        assertEquals("Online only for cloud backup and Smart Search downloads, if you turn them on", w.ONBOARDING[2].rows.last().line)
        assertTrue("only while Drive backup is on" in VaultWords.OFFLINE_DETAIL)
        assertTrue("to GitHub, to download the models for the parts of Smart Search you turn on" in VaultWords.OFFLINE_DETAIL)
        assertEquals("Opens the decoy and erases the real one on this iPhone", w.ONBOARDING[3].rows[1].line)
        assertEquals("Turn on backup, to a folder you choose. It is encrypted before it leaves your iPhone.", w.ONBOARDING[5].body)
        assertEquals(listOf("Encrypted here", "Your folder", "New iPhone"), w.BACKUP_PATH)
    }
}
