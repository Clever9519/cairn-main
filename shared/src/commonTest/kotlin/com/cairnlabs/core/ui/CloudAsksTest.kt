package com.cairnlabs.core.ui

import com.cairnlabs.core.backup.auto.CloudQuestion
import com.cairnlabs.core.unlock.UnlockKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** docs/PLAN_CLOUD_3.md, 3.15: each row of the table, word for word. */
class CloudAsksTest {
    private val gb = 1024L * 1024 * 1024
    private val size = 26 * gb
    private val room = 11 * gb
    private val only = "3,134 items are only in the encrypted cloud"

    private fun choices(ask: CloudAsk) = ask.choices.map { listOf(it.label, it.detail, it.answer, it.danger, it.enabled) }

    @Test
    fun turningOff() {
        val ask = cloudAsk(CloudQuestion.TurningOff(3134, size, true), room)
        assertEquals(only, ask.title)
        assertEquals("With backup off, you can't open them. They stay on Google Drive and open again once backup is back on.", ask.line)
        assertEquals(
            listOf(
                listOf("Download them first", "26 GB. Then turn backup off.", CloudAnswer.DOWNLOAD_FIRST, false, true),
                listOf("Turn off anyway", "Nothing is deleted.", CloudAnswer.GO_ON, false, true),
            ),
            choices(ask),
        )
    }

    @Test
    fun deletingHasNoOtherWay() {
        val ask = cloudAsk(CloudQuestion.Deleting(3134, size, true), room)
        assertEquals(only, ask.title)
        assertEquals("Deleting the backup would lose them for good. Download them first.", ask.line)
        assertEquals(listOf(listOf("Download them first", "26 GB. Then delete the backup.", CloudAnswer.DOWNLOAD_FIRST, false, true)), choices(ask))
    }

    @Test
    fun deletingWhereTheyDoNotFit() {
        val ask = cloudAsk(CloudQuestion.Deleting(3134, size, false), room)
        assertEquals("Deleting the backup would lose them for good. They don't fit on this phone, so the backup can't be deleted yet.", ask.line)
        assertEquals(
            listOf(
                listOf("Download them first", "Needs 26 GB. This phone has room for 11 GB.", CloudAnswer.DOWNLOAD_FIRST, false, false),
                listOf("See storage", null, CloudAnswer.SEE_STORAGE, false, true),
            ),
            choices(ask),
        )
    }

    @Test
    fun anotherAccount() {
        val ask = cloudAsk(CloudQuestion.OtherAccount(3134, size, true, "old@example.com", rejoins = false), room)
        assertEquals("3,134 items are only in your other Google account", ask.title)
        assertEquals("They are in old@example.com. The new account doesn't have them.", ask.line)
        assertEquals(
            listOf(
                listOf("Download them first", "26 GB. You sign in to old@example.com again, then switch.", CloudAnswer.DOWNLOAD_FIRST, false, true),
                listOf("Switch anyway", "You can't open them from the new account, and other phones there can delete them for good.", CloudAnswer.GO_ON, true, true),
            ),
            choices(ask),
        )
    }

    @Test
    fun anOldBackupOfTheSameAccount() {
        val ask = cloudAsk(CloudQuestion.OtherAccount(3134, size, true, "old@example.com", rejoins = true), room)
        assertEquals("3,134 items are only in your old backup", ask.title)
        assertEquals("This phone was removed from that backup. Other phones can delete them for good.", ask.line)
        assertEquals(
            listOf(
                listOf("Download them first", "26 GB. Backup turns on, then they download.", CloudAnswer.DOWNLOAD_FIRST, false, true),
                listOf("Turn on without them", "You may lose them.", CloudAnswer.GO_ON, true, true),
            ),
            choices(ask),
        )
    }

    @Test
    fun whatDoesNotFitIsGreyInEveryQuestion() {
        val questions = listOf(
            CloudQuestion.TurningOff(1, size, false),
            CloudQuestion.OtherAccount(1, size, false, "a@example.com", rejoins = false),
            CloudQuestion.OtherAccount(1, size, false, "a@example.com", rejoins = true),
        )
        for (question in questions) {
            val ask = cloudAsk(question, room)
            assertEquals(false, ask.choices.first().enabled)
            assertEquals("Needs 26 GB. This phone has room for 11 GB.", ask.choices.first().detail)
            assertEquals(CloudAnswer.SEE_STORAGE, ask.choices.last().answer)
            assertNull(ask.choices.last().detail)
        }
        assertEquals("1 item is only in the encrypted cloud", cloudAsk(questions[0], room).title)
    }

    @Test
    fun thePad() {
        assertEquals("Enter your PIN", deleteSecretTitle(UnlockKind.PIN))
        assertEquals("Draw your pattern", deleteSecretTitle(UnlockKind.PATTERN))
        assertEquals("To delete your encrypted backup from Google Drive.", DELETE_SECRET_LINE)
    }
}
