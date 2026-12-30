package com.cairnlabs.core.camera

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * docs/SAFETY_REVIEW_CLOUD_3.md, fault 6, the part only a phone can run: while a video is saved after the app was left, the processor is kept awake
 * for as long as CLAUDE.md rule 5 lets the vault stay open (60 s), and never longer. The steps for a phone are in docs/HANDOFF_SAFETY_FIXES.md.
 */
class VideoFinishSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "androidApp").isDirectory }
    private fun code(path: String) = root.resolve("shared/src/$path").readText().replace("\r\n", "\n")
    private val host = code("androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")

    @Test
    fun thePhoneStaysAwakeExactlyWhileTheGraceIsHeld() {
        val left = host.substringAfter("lock.manager.addBackgroundListener {").substringBefore("finishRecording()")
        assertTrue("finishGrace = lock.beginGrace(com.cairnlabs.core.session.GraceKind.CAMERA, sealsFirst = true)\n                keepAwake()" in left)
        val settled = host.substringAfter("private fun recordingSettled() {").substringBefore("\n    }\n")
        assertTrue("finishGrace = null\n            letSleep()" in settled)
        assertEquals(1, Regex("""\bkeepAwake\(\)\n""").findAll(host).count(), "nothing else keeps the phone awake")
    }

    @Test
    fun itIsAPartialLockThatEndsByItselfAfterTheGrace() {
        assertTrue("newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, " in host)
        assertTrue(".acquire(com.cairnlabs.core.session.LockManager.MAX_GRACE_MS)" in host)
        assertEquals(1, Regex("""\.acquire\(""").findAll(host).count())
    }

    @Test
    fun aLostVideoIsSaidWhenTheVaultHasLocked() {
        val app = code("commonMain/kotlin/com/cairnlabs/core/VaultApp.kt")
        val layer = app.substringAfter("private fun GalleryParts.CameraLayer(").substringBefore("GalleryParts.ViewerLayer()")
        assertTrue("it.onVideoLost = { if (vault.isLocked) onNotice(VIDEO_LOST_BY_LOCK) }" in layer)
    }
}
