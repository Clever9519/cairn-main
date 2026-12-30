package com.cairnlabs.core.smart

import com.cairnlabs.core.crypto.VaultCrypto
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The iPhone's model downloads on a phone with little room (fault F13), and removing one feature's, as Android's. */
class IosModelRoomTest {
    @BeforeTest
    fun setUp() = VaultCrypto.initialize()

    private class Disk : ModelDisk {
        val files = LinkedHashMap<String, ByteArray>()
        val folders = HashSet<String>()
        var free: Long? = null

        /** A write past this many bytes in all is refused, as on a full phone. */
        var holds = Long.MAX_VALUE

        override fun ready() = true
        override fun exists(name: String) = name in files || name in folders
        override fun size(name: String) = files[name]?.size?.toLong() ?: -1L
        override fun append(name: String) = object : ModelSink {
            override fun write(bytes: ByteArray, count: Int) {
                if (files.values.sumOf { it.size } + count > holds) throw IllegalStateException("no space left")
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
        override fun freeBytes() = free
    }

    private val disk = Disk()
    private val asked = ArrayList<String>()
    private var slept = 0L
    private val queue = ArrayDeque<() -> Unit>()
    private var hold = false

    /** Photo search's and faces' real names, with small bytes. */
    private val bytes = listOf(SmartFeature.PHOTO_SEARCH, SmartFeature.FACES).flatMap { ModelList.files(it, ModelPlatform.IOS) }
        .withIndex().associate { (i, f) -> f.name to ByteArray(1000 + i) { (it * 7 + i).toByte() } }

    private fun sha(b: ByteArray): String = IosModelDownloader.hex(VaultCrypto.streamingSha256().also { it.update(b) }.finish())

    private val list: (SmartFeature) -> List<ModelFile> = { f ->
        ModelList.files(f, ModelPlatform.IOS).filter { it.name in bytes }.map { ModelFile(it.name, bytes.getValue(it.name).size.toLong(), sha(bytes.getValue(it.name))) }
    }

    private val dl by lazy {
        IosModelDownloader(
            disk,
            fetch = { address, from ->
                asked += address
                object : ModelCall {
                    override fun run(receiver: ModelReceiver): Boolean {
                        val all = bytes.getValue(address.substringAfterLast('/'))
                        val body = all.copyOfRange(from.toInt(), all.size)
                        val head = if (from > 0) ModelHead(206, from, body.size.toLong()) else ModelHead(200, null, body.size.toLong())
                        return receiver.head(head) && receiver.bytes(body, body.size)
                    }
                    override fun stop() {}
                }
            },
            compiler = { _, into -> disk.folders.add(into) },
            worker = { if (hold) queue += it else it() },
            main = { it() },
            sleep = { slept += it },
            list = list,
        )
    }

    private val search = SmartFeature.PHOTO_SEARCH
    private val faces = SmartFeature.FACES

    @Test
    fun aFullPhoneSaysSoBeforeAnythingIsFetched() {
        disk.free = list(search).sumOf { it.size } // enough for the files, not for the compiled model beside them
        dl.start(search)
        assertEquals(ModelDownload.State.FAILED, dl.state(search).state)
        assertTrue(dl.noRoom(search))
        assertTrue(asked.isEmpty() && slept == 0L)
        assertFalse(dl.noRoom(faces))
        // Room was made, and Try Again pressed.
        disk.free = 1_000_000L
        dl.start(search)
        assertTrue(dl.ready(search))
        assertFalse(dl.noRoom(search))
    }

    @Test
    fun aPhoneThatFillsUpMeanwhileIsNotTakenForABrokenConnection() {
        disk.free = 1_000_000L
        disk.holds = 1500
        // The first write that is refused finds the phone full.
        val filling = object : ModelDisk by disk {
            override fun append(name: String): ModelSink {
                val s = disk.append(name)
                return object : ModelSink by s {
                    override fun write(bytes: ByteArray, count: Int) = try { s.write(bytes, count) } catch (e: IllegalStateException) { disk.free = 10L; throw e }
                }
            }
        }
        val full = IosModelDownloader(filling, { address, from -> call(address, from) }, { _, _ -> true }, { it() }, { it() }, sleep = { slept += it }, list = list)
        full.start(search)
        assertTrue(full.noRoom(search))
        assertEquals(0L, slept, "no waiting and trying again on a full phone")
        assertEquals(2, asked.size)
    }

    private fun call(address: String, from: Long): ModelCall {
        asked += address
        return object : ModelCall {
            override fun run(receiver: ModelReceiver): Boolean {
                val all = bytes.getValue(address.substringAfterLast('/')).let { it.copyOfRange(from.toInt(), it.size) }
                return receiver.head(ModelHead(200, null, all.size.toLong())) && receiver.bytes(all, all.size)
            }
            override fun stop() {}
        }
    }

    @Test
    fun aPhoneThatDoesNotSayIsTried() {
        dl.start(search)
        assertTrue(dl.ready(search))
    }

    @Test
    fun startSaysWhetherItWasAlreadyOnItsWay() {
        hold = true
        assertTrue(dl.start(search))
        assertFalse(dl.start(search))
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertTrue(dl.start(search), "here: nothing to begin")
    }

    @Test
    fun removingOneFeatureLeavesTheOther() {
        dl.start(search)
        dl.start(faces)
        disk.files[IosModelDownloader.nameOf(list(search)[0]) + IosModelDownloader.PART] = ByteArray(5)
        val facesHas = IosModelPackages.of(list(faces)).map { it.compiled }.toSet()
        var done = 0
        dl.remove(search) { done++ }
        assertEquals(1, done)
        assertEquals(ModelDownload(ModelDownload.State.MISSING, 0L, list(search).sumOf { it.size }), dl.state(search))
        assertTrue(dl.ready(faces))
        assertEquals(facesHas, disk.names().toSet())
        dl.start(search)
        assertTrue(dl.ready(search), "it can be downloaded again")
    }

    @Test
    fun wantedAgainBeforeItsFilesWentItKeepsThem() {
        dl.start(search)
        hold = true
        var done = 0
        dl.remove(search) { done++ }
        dl.start(search)
        asked.clear()
        while (queue.isNotEmpty()) queue.removeFirst()()
        assertEquals(1, done)
        assertTrue(dl.ready(search) && asked.isEmpty())
    }
}
