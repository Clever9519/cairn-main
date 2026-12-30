package com.cairnlabs.core.smart

import com.cairnlabs.core.AppHost
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.engine.v2.AppVaults
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.facesOn
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.session.IosDownloadAsk
import com.cairnlabs.core.session.IosDownloads
import com.cairnlabs.core.session.SeenDownloads
import com.cairnlabs.core.session.SmartFakePhone
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Owner, 2026-12-30: no Smart Search download goes on over mobile data without a yes. The real downloader and the real
 * Downloads page, on a phone whose Wi-Fi can go at any byte; the connection does what iOS does with a request that may not use
 * mobile data.
 */
class MobileDataTest {
    private class Disk : ModelDisk {
        val files = LinkedHashMap<String, ByteArray>()
        val folders = HashSet<String>()
        override fun ready() = true
        override fun exists(name: String) = name in files || name in folders
        override fun size(name: String) = files[name]?.size?.toLong() ?: -1L
        override fun append(name: String) = object : ModelSink {
            override fun write(bytes: ByteArray, count: Int) {
                files[name] = (files[name] ?: ByteArray(0)) + bytes.copyOf(count)
            }
            override fun sync() {}
            override fun close() {}
        }
        override fun cut(name: String, length: Long) {
            files[name] = files.getValue(name).copyOf(length.toInt())
        }
        override fun read(name: String, each: (ByteArray, Int) -> Unit) = files.getValue(name).let { each(it, it.size) }
        override fun rename(from: String, to: String): Boolean {
            files[to] = files.remove(from) ?: return false
            return true
        }
        override fun delete(name: String) {
            files.keys.removeAll { it == name || it.startsWith("$name/") }
            folders.removeAll { it == name || it.startsWith("$name/") }
        }
        override fun makeFolders(name: String) {
            folders += name
        }
        override fun link(from: String, to: String): Boolean {
            files[to] = files.getValue(from)
            return true
        }
        override fun names() = (files.keys + folders).map { it.substringBefore('/') }.distinct()
    }

    private val features = listOf(SmartFeature.FACES, SmartFeature.SPEECH)
    private val bytes = features.flatMap { ModelList.files(it, ModelPlatform.IOS) }.withIndex()
        .associate { (i, f) -> f.name to ByteArray(1000 + i) { (it * 7 + i).toByte() } }

    private fun sha(b: ByteArray): String = IosModelDownloader.hex(VaultCrypto.streamingSha256().also { it.update(b) }.finish())
    private fun list(f: SmartFeature) = ModelList.files(f, ModelPlatform.IOS).filter { it.name in bytes }
        .map { ModelFile(it.name, bytes.getValue(it.name).size.toLong(), sha(bytes.getValue(it.name))) }

    // ---- The phone's network ----

    private var onMobile = false

    /** Wi-Fi goes, and mobile data takes over, once this many bytes have come. */
    private var wifiGoesAt = Int.MAX_VALUE
    private var overWifi = 0
    private var overMobile = 0
    private var tries = 0

    private val connection = object : IosModelFetch {
        override fun open(address: String, from: Long): ModelCall = open(address, from, mobileData = false)

        override fun open(address: String, from: Long, mobileData: Boolean) = object : ModelCall {
            override fun run(receiver: ModelReceiver): Boolean {
                tries++
                if (onMobile && !mobileData) return false
                val begunOnMobile = onMobile
                val body = bytes.getValue(address.substringAfterLast('/')).let { it.copyOfRange(from.toInt(), it.size) }
                if (!receiver.head(if (from > 0) ModelHead(206, from, body.size.toLong()) else ModelHead(200, null, body.size.toLong()))) return false
                for (piece in body.asList().chunked(100)) {
                    // A connection over Wi-Fi ends with it; what follows needs a new one.
                    if (onMobile != begunOnMobile) return false
                    if (!receiver.bytes(piece.toByteArray(), piece.size)) return false
                    if (onMobile) overMobile += piece.size else overWifi += piece.size
                    if (!onMobile && overWifi >= wifiGoesAt) onMobile = true
                }
                return true
            }

            override fun stop() {}
        }
    }

    private val disk = Disk()
    private var slept = 0L
    private val mobile = MobileData { onMobile }
    private val queue = ArrayDeque<() -> Unit>()
    private var hold = false
    private val dl by lazy {
        IosModelDownloader(
            disk, connection, compiler = { _, into -> disk.folders.add(into) }, worker = { if (hold) queue += it else it() }, main = { it() },
            sleep = { slept += it }, list = ::list, mobileData = mobile::allows,
        )
    }

    // ---- The page ----

    private lateinit var vault: UnlockedVaultV2
    private lateinit var phone: SmartFakePhone

    @BeforeTest
    fun setUp() {
        VaultCrypto.initialize()
        vault = AppVaults.create(MemoryFileSystem())
        phone = SmartFakePhone(vault)
    }

    @AfterTest
    fun tearDown() = vault.close()

    /** The fake phone, with the real downloader in it. */
    private val host: AppHost by lazy {
        Proxy.newProxyInstance(AppHost::class.java.classLoader, arrayOf(AppHost::class.java)) { _, method, args ->
            val given = args ?: emptyArray()
            when (method.name) {
                "downloadModels" -> Unit.also { dl.start(given[0] as SmartFeature) }
                "modelDownload" -> dl.state(given[0] as SmartFeature)
                "cancelModelDownload" -> Unit.also { dl.cancel(given[0] as SmartFeature) }
                else -> method.invoke(phone.host, *given)
            }
        } as AppHost
    }

    private fun page() = IosDownloads(host, vault, SeenDownloads(host, vault) { false }, mobile)

    /** A button that starts at once on Wi-Fi: Download or Try Again under a part, and the notice's "Download 139 MB". */
    private fun press(vararg of: SmartFeature): Pair<IosDownloadAsk, () -> Unit>? {
        var asked: Pair<IosDownloadAsk, () -> Unit>? = null
        mobile.pressed(of.toList(), { IosDownloadAsk(of.toList(), mobile.isOn()) }, { q, yes -> asked = q to yes }) { of.forEach(dl::start) }
        return asked
    }

    private val onMobileText = "You're on mobile data now. You can wait for Wi-Fi and download it then."

    @Test
    fun turningAPartOnOverMobileDataSaysSoWithItsSize() {
        onMobile = true
        val page = page()
        page.act("faces")
        val asked = assertNotNull(page.asking)
        assertEquals("66 MB, one time. It stays on this phone and works offline after that. Nothing of yours is sent. $onMobileText", asked.text)
        page.answer(false)
        assertEquals(0, tries)
        assertFalse(vault.facesOn)
        page.act("faces")
        page.answer(true)
        assertTrue(dl.ready(SmartFeature.FACES) && vault.facesOn)
        assertTrue(overMobile > 0 && overWifi == 0)
    }

    @Test
    fun onWifiTheQuestionIsTodaysAndItsYesIsNotOneToMobileData() {
        val page = page()
        page.act("faces")
        assertTrue(assertNotNull(page.asking).text.endsWith("On mobile data, you can wait for Wi-Fi and turn it on then."))
        // Wi-Fi goes while the question is up.
        onMobile = true
        page.answer(true)
        assertEquals(ModelDownload.State.FAILED, dl.state(SmartFeature.FACES).state)
        assertEquals(0, overMobile)
    }

    /** Halfway: it stops, tries a few times, and stays stopped. Try Again asks, and goes on from there only after a yes. */
    @Test
    fun wifiGoingHalfwayStopsItAndTryAgainAsks() {
        wifiGoesAt = 1500
        assertNull(press(SmartFeature.FACES), "on Wi-Fi the button starts it")
        val stopped = dl.state(SmartFeature.FACES)
        assertEquals(ModelDownload.State.FAILED, stopped.state)
        assertTrue(stopped.doneBytes >= 1500 && stopped.doneBytes < stopped.totalBytes)
        assertEquals(1 + IosModelDownloader.RETRIES, tries - 1, "the first file came; the second was tried, then again three times")
        assertEquals(0, overMobile)

        val (question, yes) = assertNotNull(press(SmartFeature.FACES))
        assertTrue(question.text.startsWith("66 MB, one time.") && question.text.endsWith(onMobileText))
        assertEquals(0, overMobile, "nothing before the answer")
        yes()
        assertTrue(dl.ready(SmartFeature.FACES))
        assertEquals(list(SmartFeature.FACES).sumOf { it.size }.toInt(), overWifi + overMobile, "nothing twice")
    }

    @Test
    fun severalAtOnceAskOnceWithTheirSizes() {
        onMobile = true
        val (question, yes) = assertNotNull(press(SmartFeature.FACES, SmartFeature.SPEECH))
        assertTrue(question.text.startsWith("139 MB, one time: face grouping 66 MB, speech to text 74 MB."), question.text)
        assertTrue(question.text.endsWith(onMobileText))
        assertEquals(0, tries)
        yes()
        assertTrue(dl.ready(SmartFeature.FACES) && dl.ready(SmartFeature.SPEECH))
    }

    /** A yes is for that download alone: the next one, of the same part or another, is asked about again. */
    @Test
    fun aYesDoesNotLast() {
        onMobile = true
        assertNotNull(press(SmartFeature.FACES)).second()
        assertTrue(dl.ready(SmartFeature.FACES))
        dl.removeAll()
        val before = overMobile
        for (f in features) {
            dl.start(f)
            assertEquals(ModelDownload.State.FAILED, dl.state(f).state)
        }
        assertEquals(before, overMobile)
        // One that could not even start leaves no yes behind.
        runCatching { mobile.starting(features, said = true) { error("the switch could not be kept") } }
        assertFalse(features.any(mobile::allows))
    }

    /** Begun on Wi-Fi and waiting its turn; then asked for on mobile data with a yes. */
    @Test
    fun aYesWhileItWaitsCountsForIt() {
        hold = true
        press(SmartFeature.FACES)
        onMobile = true
        assertNotNull(press(SmartFeature.FACES)).second()
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertTrue(dl.ready(SmartFeature.FACES))
    }

    // ---- Where only a Mac can run it ----

    private val root = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile
    private fun ios(path: String) = root.resolve("shared/src/iosMain/kotlin/com/cairnlabs/core/$path").readText()

    @Test
    fun iosItselfKeepsItOffMobileDataAndHotspots() {
        val run = ios("smart/IosModelHttp.kt").substringAfter("override fun run(").substringBefore("override fun stop()")
        val made = run.indexOf("NSURLSession.sessionWithConfiguration(")
        assertTrue(run.indexOf("config.allowsCellularAccess = mobileData\n") in 0 until made)
        assertTrue(run.indexOf("config.allowsExpensiveNetworkAccess = mobileData\n") in 0 until made)
        assertTrue("open(address, from, mobileData = false)" in ios("smart/IosModelHttp.kt"))
        assertTrue("mobileData = mobileData::allows," in ios("IosAppHost.kt") && "MobileData { backups.network.onMobileData }" in ios("IosAppHost.kt"))
        val watch = ios("backup/drive/net/IosNetworkWatch.kt")
        assertTrue("onMobileData = nw_path_uses_interface_type(path, nw_interface_type_cellular) || nw_path_is_expensive(path)" in watch)
    }

    /** Every start of a download on the pages goes through the question or carries what it said. */
    @Test
    fun everyButtonAsks() {
        val smart = ios("session/IosSmart.kt")
        fun body(of: String) = smart.substringAfter(of).substringBefore("\n    }\n")
        for (button in listOf("fun download(key: String)", "fun downloadNeeded()")) {
            val b = body(button)
            assertTrue("pressed(" in b && b.indexOf("pressed(") < b.indexOf("host.downloadModels".takeIf { it in b } ?: "host::downloadModels"), button)
        }
        assertTrue("IosDownloadAsk(features, host.mobileData.isOn())" in smart)
        assertTrue("asking = ask(listOf(model)).also { q -> onYes = { change(key, true, q.onMobileData) } }" in smart)
        assertTrue("asking = ask(needed).also { q -> onYes = { turnOnAll(q.onMobileData) } }" in smart)
        assertEquals(2, Regex("asking = IosDownloadAsk\\(f, host\\.mobileData\\.isOn\\(\\)\\)\\.also \\{ askedOnMobile = it\\.onMobileData \\}").findAll(smart).count(), "Categories and People")
        assertEquals(3, Regex("host\\.mobileData\\.starting\\(").findAll(smart).count(), "the switch, Categories and People")
        assertTrue("IosDownloads(host, vault, seen, host.mobileData)" in smart)
    }
}
