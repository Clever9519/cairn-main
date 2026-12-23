package com.cairnlabs.core.io

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class StreamAdaptersTest {

    private val dir = Files.createTempDirectory("streams").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun writeWithStreamSinkThenReadAnywhereWithChannelSource() {
        val file = File(dir, "backup.vault")
        val data = ByteArray(200_000) { (it % 253).toByte() }
        StreamSink(FileOutputStream(file)).use { sink ->
            sink.write(data, 0, 150_000)
            sink.write(data, 150_000, 50_000)
            sink.sync()
        }
        ChannelSource(FileInputStream(file).channel).use { source ->
            assertEquals(200_000, source.size)
            val into = ByteArray(10)
            source.readFully(123_456, into, 2, 8)
            assertContentEquals(data.copyOfRange(123_456, 123_464), into.copyOfRange(2, 10))
            assertFailsWith<IllegalArgumentException> { source.readFully(199_995, into, 0, 10) }
        }
    }
}
