package com.cairnlabs.core.session

import com.cairnlabs.core.smart.IosModelDownloader
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.SmartFeature
import com.cairnlabs.core.ui.IphoneSmartWords
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The iPhone's model downloads (CLAUDE.md rule 3, third exception, on iPhone; Owner 2026-12-25), read as text (Kotlin/
 * Native and Apple's frameworks do not run on a PC; the shared rules are run in IosModelDownloaderTest):
 * - the connection takes only the listed iPhone addresses, in an ephemeral session with no cookies, cache, credentials
 *   or proxy, sends a fixed User-Agent and nothing about the owner, and follows a redirect only to https on the same host;
 * - the downloader checks each file's SHA-256 (libsodium, through VaultCrypto) before it renames or compiles it;
 * - the folder is Application Support/models, "do not back up", protection until first unlock;
 * - a download starts only from the owner's switch (after the size), Download or Try Again, never by itself;
 * - the pages show the size, that it is one time, and the progress.
 */
class IosModelSourceTest {
    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private val ios = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core")

    private fun code(file: File): String {
        val noBlock = file.readText().replace("\r\n", "\n").replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("(^|\\s)//.*$"), "") }
    }

    private val http = code(ios.resolve("smart/IosModelHttp.kt"))
    private val files = code(ios.resolve("smart/IosModelFiles.kt"))
    private val engine = code(root.resolve("shared/src/iosLogic/kotlin/com/cairnlabs/core/smart/IosModelDownloader.kt"))
    private val host = code(ios.resolve("IosAppHost.kt"))
    private val facade = code(ios.resolve("session/IosSmart.kt"))
    private val pages = code(root.resolve("iosApp/Cairn/Smart/SmartPages.swift"))

    @Test
    fun theConnectionTakesOnlyListedHttpsAddressesAndSendsNothingOfTheOwner() {
        val open = http.substringAfter("override fun open(").substringBefore("private class Call")
        val refuse = open.indexOf("if (address !in ModelList.addresses(ModelPlatform.IOS)) throw IllegalStateException(REFUSED)")
        assertTrue(refuse in 0 until open.indexOf("NSURL.URLWithString"), "refused before anything is made")
        assertTrue("if (!address.startsWith(\"https://\")) throw IllegalStateException(REFUSED)" in open)
        assertTrue("check(!NSThread.isMainThread)" in open)
        val run = http.substringAfter("override fun run(").substringBefore("override fun stop()")
        for (needed in listOf(
            "ephemeralSessionConfiguration", "connectionProxyDictionary = emptyMap<Any?, Any?>()", "URLCache = null",
            "HTTPCookieStorage = null", "URLCredentialStorage = null", "HTTPShouldSetCookies = false",
            "setCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)", "session.invalidateAndCancel()",
        )) assertTrue(needed in run, needed)
        // The only headers: a fixed User-Agent (never the phone's name or version), plain bytes, and a Range to resume.
        val headers = Regex("setValue\\([^,]+, forHTTPHeaderField = \"([^\"]+)\"\\)").findAll(run).map { it.groupValues[1] }.toList()
        assertEquals(listOf("User-Agent", "Accept-Encoding", "Accept-Language", "Accept", "Range"), headers)
        // Fixed values in place of the ones iOS would add (the owner's languages).
        assertTrue("request.setValue(\"en\", forHTTPHeaderField = \"Accept-Language\")" in run)
        assertTrue("request.setValue(\"application/octet-stream\", forHTTPHeaderField = \"Accept\")" in run)
        assertTrue("const val USER_AGENT = \"Cairn\"" in http)
        assertTrue("request.setValue(\"identity\", forHTTPHeaderField = \"Accept-Encoding\")" in run)
        // Redirects: only https on the model host itself, to another listed address, a few times.
        val redirect = http.substringAfter("willPerformHTTPRedirection").substringBefore("private companion object")
        assertTrue("to.scheme == \"https\" && to.host == host && to.absoluteString?.let { it in LISTED } == true && ++redirects <= MAX_REDIRECTS" in redirect)
        assertTrue("val LISTED: Set<String> by lazy { ModelList.addresses(ModelPlatform.IOS) }" in http)
        // A stop past the session's own limit waits for the session to end, so no late byte reaches a closed file.
        assertTrue("dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER)" in run)
        assertTrue("completionHandler(if (ok) newRequest else null)" in redirect)
        // Nothing of the vault is in reach, nothing logs, no other host is named.
        for (word in listOf("vault.engine", "vault.crypto", "vault.format", "UnlockedVault", "Settings", "UIDevice", "identifierForVendor", "NSLog", "println", "githubusercontent")) {
            assertFalse(word in http, word)
        }
        // The body goes to the downloader as it comes; a refused answer takes nothing.
        assertTrue("completionHandler(if (go) NSURLSessionResponseAllow else NSURLSessionResponseCancel)" in http)
        assertTrue("dataTask.cancel()" in http.substringAfter("didReceiveData: NSData"))
    }

    @Test
    fun theDownloaderChecksEachFileBeforeItIsUsedAndOpensNothingItself() {
        for (word in listOf("NSURL", "platform.", "java.", "URLSession", "Socket")) assertFalse(word in engine, word)
        // The hash, by libsodium through VaultCrypto (iPhone rule 1), before the rename; a mismatch is deleted.
        assertTrue("VaultCrypto.streamingSha256()" in engine)
        val check = engine.substringAfter("if (hashOfFile(part) != file.sha256) {").substringBefore("}")
        assertTrue("disk.delete(part)" in check && "throw NotTheFile(\"hash\")" in check)
        assertTrue(engine.indexOf("if (hashOfFile(part) != file.sha256)") < engine.indexOf("if (!disk.rename(part, nameOf(file)))"))
        // A file left from an earlier run is hashed again before it is compiled.
        val compile = engine.substringAfter("private fun compile(").substringBefore("private fun fetchOne(")
        assertTrue(compile.indexOf("hashOfFile(name) != f.sha256") in 0 until compile.indexOf("compiler.compile("))
        // The merges and token bytes are checked on every read.
        val plain = engine.substringAfter("fun plain(file: ModelFile): ByteArray? {").substringBefore("// ---- The folder ----")
        assertTrue("hashOf(bytes) == file.sha256" in plain && "disk.delete(name)" in plain)
        assertEquals(3, IosModelDownloader.RETRIES)
        assertTrue("catch (_: NotTheFile) {\n                return show(ModelDownload(ModelDownload.State.FAILED" in engine, "bytes that are not the file fail at once")
    }

    @Test
    fun theFolderIsApplicationSupportOutOfBackupsAndReadableAfterTheFirstUnlock() {
        assertTrue("fun modelsPath(): String = \"\${support()}/models\"" in code(ios.resolve("io/IosVaultFileSystem.kt")))
        assertTrue("val root: String by lazy { IosFolders.modelsPath() }" in files)
        assertTrue("IosVaultFileSystem(root) { FileProtection.UNTIL_FIRST_UNLOCK }" in files)
        assertTrue("if (!f.exists(name)) f.openWrite(name).close()" in files, "a new file is made with its protection and its mark")
        assertTrue("disk.keepOutOfBackup()" in files.substringAfter("class IosModelCompiler"), "a compiled model is marked too")
        // At every launch, again (Apple does not promise that the mark lasts).
        val made = host.substringAfter("private val modelDownloader: com.cairnlabs.core.smart.IosModelDownloader by lazy {").substringBefore("private fun modelChanged(")
        assertTrue("d.sweep()" in made && "dispatch_async(modelQueue) { disk.keepOutOfBackup() }" in made)
        assertTrue("dispatch_queue_create(\"model-download\"" in host)
        // Core ML compiles only the downloader's own package, then the result is moved into the folder.
        val compile = files.substringAfter("class IosModelCompiler")
        assertTrue("MLModel.compileModelAtURL(source, error = null)" in compile && "moveItemAtPath(madePath, toPath = target" in compile)
        for (word in listOf("NSTemporaryDirectory", "NSUserDefaults", "NSLog", "println", "UnlockedVault")) assertFalse(word in files, word)
    }

    @Test
    fun aDownloadStartsOnlyFromTheOwnersSwitchOrButton() {
        assertEquals(1, Regex("modelDownloader\\.start\\(").findAll(host).count(), "only downloadModels starts one")
        assertTrue("override fun downloadModels(feature: com.cairnlabs.core.smart.SmartFeature) = modelDownloader.start(feature)" in host)
        // Every call: after a switch was kept (Smart Features, Categories, People), or a button that shows the size.
        val calls = Regex("host\\.downloadModels\\(|host::downloadModels").findAll(facade).count()
        assertEquals(5, calls, "the switch, Download or Try Again, the notice's button, Categories and People")
        assertTrue("if (ok && on && model != null) host.downloadModels(model)" in facade)
        assertTrue("if (!on && model != null) host.cancelModelDownload(model)" in facade, "turning a feature off stops its download")
        // A switch turned on asks first, with the size, while the model is not here.
        val toggle = facade.substringAfter("fun toggle(key: String, on: Boolean) {").substringBefore("\n    }")
        assertTrue("if (on && model != null && !host.modelReadyFor(vault, model))" in toggle && "asking = ask(listOf(model))" in toggle)
        for (page in listOf("fun turnOnPhotoSearch()", "fun turnOn()")) {
            val b = facade.substringAfter(page).substringBefore("\n    }")
            assertTrue("if (!host.modelReadyFor(vault, f[0])) {" in b, page)
        }
        // The downloads never read the vault.
        val section = host.substringAfter("private var modelTick").substringBefore("private val clipModelsLazy")
        assertTrue("override fun removeModels(" in section)
        for (word in listOf("smartEntries", "manifest", "openItem", "decrypt")) assertFalse(word in section, word)
        // A suspended app: no background session, no grace, no idle hold.
        for (word in listOf("backgroundSessionConfiguration", "holdIdle", "grace", "beginBackgroundTask")) assertFalse(word in section || word in http, word)
    }

    @Test
    fun thePagesShowTheSizeThatItIsOneTimeAndTheProgress() {
        assertTrue("smart.toggle(key: feature.key, on: on)" in pages)
        assertTrue("onDownload: { smart.download(key: feature.key) }" in pages)
        val row = pages.substringAfter("private struct FeatureRow").substringBefore("/// A row that opens a page")
        assertTrue("if let line = feature.downloadLine" in row && "ProgressView(value: Double(feature.downloadFraction))" in row)
        assertTrue("if let button = feature.downloadButton" in row && ".buttonStyle(.borderless)" in row)
        val ask = pages.substringAfter("private struct DownloadAsk").substringBefore("/// A feature's switch")
        assertTrue("smart.answer(yes: true)" in ask && "role: .cancel) { smart.answer(yes: false) }" in ask && "Text(smart.asking?.text" in ask)
        assertTrue("if box.session.turnOnAllOrAsk() { onDone() }" in pages && ".modifier(DownloadAsk(smart: box.session, watch: box.watch, then: onDone))" in pages && "let _ = watch.tick" in ask)
        assertTrue("smart.neededNotice" in pages && "smart.downloadNeeded()" in pages)
        assertTrue("Button(role: .destructive) { smart.askRemove() }" in pages && "Button(S.REMOVE_YES, role: .destructive) { smart.answerRemove(yes: true) }" in pages)
        // The words, as Android's with the iPhone's sizes.
        val photo = listOf(SmartFeature.PHOTO_SEARCH)
        assertEquals("Download Photo Search?", IphoneSmartWords.askTitle(photo))
        assertEquals(
            "113 MB, one time. It stays on this phone and works offline after that. Nothing of yours is sent. On mobile data, " +
                "you can wait for Wi-Fi and turn it on then.",
            IphoneSmartWords.askText(photo),
        )
        assertEquals("Download what Smart Search needs?", IphoneSmartWords.askTitle(IphoneSmartWords.DOWNLOADED))
        assertTrue(IphoneSmartWords.askText(IphoneSmartWords.DOWNLOADED).startsWith("253 MB, one time: photo search 113 MB, face grouping 66 MB, speech to text 74 MB."))
        assertEquals("Not Now", IphoneSmartWords.ASK_NO)
        val going = ModelDownload(ModelDownload.State.DOWNLOADING, 43_000_000L, 113_264_425L)
        assertEquals("Downloading: 43 of 113 MB. A one-time download; it starts working when this ends.", IphoneSmartWords.downloadLine(going))
        assertEquals("Downloading 43 of 113 MB", IphoneSmartWords.downloadShort(going))
        val stopped = ModelDownload(ModelDownload.State.MISSING, 43_000_000L, 113_264_425L)
        assertEquals("The download stopped at 43 of 113 MB. Download above carries on from there.", IphoneSmartWords.downloadLine(stopped))
        assertEquals("Try Again", IphoneSmartWords.downloadButton(ModelDownload(ModelDownload.State.FAILED, 0L, 1L)))
        assertEquals(null, IphoneSmartWords.downloadLine(ModelDownload.READY))
        assertTrue(IphoneSmartWords.neededNotice(photo).startsWith("Downloads needed: photo search (113 MB)."))
        assertEquals("Remove Downloaded Models", IphoneSmartWords.REMOVE_MODELS)
        assertFalse("reading text" in IphoneSmartWords.removeAskText(1L), "text reading is not on iPhone")
        assertTrue(SmartFeature.TEXT_READING !in IphoneSmartWords.DOWNLOADED)
    }
}
