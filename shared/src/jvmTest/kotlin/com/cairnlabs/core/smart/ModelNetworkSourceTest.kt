package com.cairnlabs.core.smart

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * CLAUDE.md rule 3's third exception (Owner 2026-12-25), read as source: the build check allows exactly the Drive
 * transport and the model downloader's connection; that connection takes only the listed https addresses, follows only
 * https redirects, and sends nothing about the owner or the vault; the list has one base address; a download starts
 * only from the owner's switch, Download or Retry.
 */
class ModelNetworkSourceTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private fun text(path: String) = File(root, path).readText()

    private val http = "shared/src/androidMain/kotlin/com/cairnlabs/core/smart/ModelHttp.kt"
    private val drive = "shared/src/androidMain/kotlin/com/cairnlabs/core/backup/drive/net/UrlConnectionTransport.kt"

    /** Read now's hold (2026-12-25): a download shows as ready only in the turn that asks for the reading it leads to. */
    @Test
    fun aFinishedDownloadHandsReadNowsHoldToTheLoopInOneTurn() {
        val host = text("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt").replace("\r\n", "\n")
        fun body(from: String) = host.substringAfter(from).substringBefore("\n    }\n")
        assertTrue("mainHandler.post { modelChanged(feature) }" in host)
        val changed = body("private fun modelChanged(")
        assertTrue("modelsShown[feature] = modelDownloader.state(feature)" in changed && "startSmartIndex(vault)" in changed && ".post" !in changed)
        assertEquals(1, Regex("modelsShown\\[feature\\] = ").findAll(host).count(), "changed nowhere else")
        assertTrue("return modelsShown[feature] ?: " in body("override fun modelDownload("))
        assertTrue("onBusy = ::showSmartReading" in host)
        // Set at once on the main thread, and read afresh each time.
        val show = body("private fun showSmartReading(")
        assertTrue("getMainLooper()) smartReadingState = smartIndex?.second?.busy == true" in show)
        assertTrue("showSmartReading()" in host.substringAfter("private val clearTextProgress").substringBefore("\n    }\n"), "the lock clears it")
    }

    @Test
    fun theBuildCheckAllowsExactlyTheDriveTransportAndTheModelDownloader() {
        val build = text("androidApp/build.gradle.kts")
        val task = build.substringAfter("tasks.register<VerifyNetworkUse>(\"verifyNetworkUse\")").substringBefore("\n}\n")
        val allowed = Regex("\"(shared/src/[^\"]+)\"").findAll(task.substringAfter("allowedPaths.set(")).map { it.groupValues[1] }.toList()
        assertEquals(listOf(drive, http), allowed)
        assertTrue("allowed.size != 2" in build, "the task itself refuses a third")
        // Its patterns are as strict as before.
        for (p in listOf("java\\.net\\.", "HttpURLConnection", "Socket", "\\bURL\\(", "okhttp3", "\\bWebView\\b")) assertTrue(p in task, p)
        assertTrue("\"verifyNetworkUse\"" in build.substringAfter("tasks.named(\"check\")"))
    }

    @Test
    fun theConnectionTakesOnlyListedHttpsAddressesAndSendsNothingOfTheOwner() {
        val s = text(http)
        assertTrue("if (address !in ModelList.addresses()) throw IllegalStateException(REFUSED)" in s, "only the listed files and their pieces")
        assertTrue("if (!at.startsWith(\"https://\")) throw IllegalStateException(REFUSED)" in s, "every hop is https")
        assertTrue("connection.instanceFollowRedirects = false" in s && "MAX_REDIRECTS = 5" in s, "redirects by hand, a few")
        assertTrue("openConnection(Proxy.NO_PROXY)" in s && "connection.useCaches = false" in s)
        assertTrue("connectTimeout = CONNECT_TIMEOUT_MS" in s && "readTimeout = READ_TIMEOUT_MS" in s)
        // The only headers: a fixed User-Agent (Android's names the phone), plain bytes, and a Range to resume.
        val headers = Regex("setRequestProperty\\(\"([^\"]+)\"").findAll(s).map { it.groupValues[1] }.toList()
        assertEquals(listOf("User-Agent", "Accept-Encoding", "Range"), headers)
        assertTrue("USER_AGENT = \"Cairn\"" in s)
        // Nothing of the vault is in reach: no vault, key, item or settings type.
        for (word in listOf("vault.engine", "vault.crypto", "vault.format", "UnlockedVault", "Settings", "ANDROID_ID", "Build.")) assertFalse(word in s, word)
        // No cookie handler anywhere in the app, so a request carries none.
        val main = File(root, "shared/src").walkTopDown().filter { it.isFile && it.extension == "kt" && "Main" in it.path } +
            File(root, "androidApp/src").walkTopDown().filter { it.isFile && it.extension == "kt" }
        for (f in main) assertFalse("CookieHandler" in f.readText() || "CookieManager" in f.readText(), f.path)
    }

    @Test
    fun theDownloaderItselfOpensNothingAndTheListHasOneAddress() {
        val logic = text("shared/src/jvmSharedMain/kotlin/com/cairnlabs/core/smart/ModelDownloader.kt")
        for (word in listOf("java.net", "javax.net", "URL(", "Socket", "HttpURLConnection")) assertFalse(word in logic, word)
        assertTrue("if (sha256(part) != file.sha256) {" in logic && "part.delete()" in logic.substringAfter("if (sha256(part) != file.sha256) {").substringBefore("}"))
        assertTrue("const val RETRIES = 3" in logic)
        val list = text("shared/src/commonMain/kotlin/com/cairnlabs/core/smart/ModelList.kt")
        assertEquals(1, Regex("https://").findAll(list).count(), "one address")
        // One https model host, a folder on it that never changes (a fixed commit), so the trusted bytes never change under
        // the app; Android's files in its android/ folder, iPhone's in ios/ (2026-12-25). A renamed copy gives its own host.
        val host = Regex("private const val HOST = \"(https://[a-z0-9.-]+/[^\"\\s]+/)\"").find(list)?.groupValues?.get(1)
        assertTrue(host != null && "?" !in host && "#" !in host, "one https host and folder")
        assertTrue("const val BASE_URL = HOST + \"android/\"" in list && "const val IOS_BASE_URL = HOST + \"ios/\"" in list)
        assertTrue("fun addressOf(file: ModelFile, platform: ModelPlatform = ModelPlatform.ANDROID): String = baseOf(platform) + file.name" in list)
        // No other source names the model host.
        val hits = File(root, "shared/src").walkTopDown().filter { it.isFile && it.extension == "kt" && "Main" in it.path && host!! in it.readText() }.map { it.name }.toList()
        assertEquals(listOf("ModelList.kt"), hits)
    }

    @Test
    fun aDownloadStartsOnlyFromTheOwnersSwitchOrButton() {
        val app = text("shared/src/commonMain/kotlin/com/cairnlabs/core/VaultApp.kt")
        // Every call is after a switch was kept, or a button that shows the size.
        val calls = Regex("host\\.downloadModels\\(|host::downloadModels").findAll(app).count()
        assertEquals(9, calls, "four switches, four in turnOnSmart, the buttons, and nothing else")
        assertTrue("if (ok && on) host.downloadModels(" in app)
        assertTrue("onDownloadModels = { features -> features.forEach(host::downloadModels) }" in app)
        val host = text("shared/src/androidMain/kotlin/com/cairnlabs/core/AndroidAppHost.kt")
        assertEquals(1, Regex("modelDownloader\\.start\\(").findAll(host).count(), "only downloadModels starts one")
        // Turning a feature off stops its download; the downloads never read the vault.
        assertTrue("if (!on) host.cancelModelDownload(feature)" in app)
        val section = host.substringAfter("// ---- Model downloads").substringBefore("override val speechAvailable")
        assertFalse("smartEntries" in section || "manifest" in section)
    }
}
