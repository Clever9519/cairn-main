package com.cairnlabs.core.ui

import java.io.DataInputStream
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * P25.0: `Gallery` (VaultApp.kt) stays small. At about 37 KB of bytecode and 219 locals, one more local in it made
 * Android read its tab argument as null at entry and the vault crashed on opening (P24.9 fix). It was split into
 * `GalleryParts` and its parts; this reads the compiled method from the class file and fails if it grows back.
 *
 * Measured on the JVM build at the split: see [MAX_CODE_BYTES] and [MAX_LOCALS]. Anything new over the tabs belongs in a
 * part of its own, not in `Gallery`.
 */
class GallerySizeTest {
    @Test
    fun galleryStaysSmall() {
        val method = method("com.cairnlabs.core.VaultAppKt", "Gallery")
        println("Gallery: ${method.codeBytes} bytes of bytecode, ${method.locals} locals")
        assertTrue(method.codeBytes <= MAX_CODE_BYTES, "Gallery is ${method.codeBytes} bytes of bytecode (limit $MAX_CODE_BYTES): move the new part out")
        assertTrue(method.locals <= MAX_LOCALS, "Gallery has ${method.locals} locals (limit $MAX_LOCALS): move the new part out")
    }

    @Test
    fun everyPartIsFarBelowTheOldGallery() {
        // No part may become the next giant: each is held to a third of what Gallery was.
        val parts = methods("com.cairnlabs.core.VaultAppKt").filter { it.name.startsWith("Gallery") || it.name in PARTS }
        assertTrue(parts.size > PARTS.size, "the parts were not found: ${parts.map { it.name }}")
        for (part in parts) assertTrue(part.codeBytes <= MAX_PART_BYTES, "${part.name} is ${part.codeBytes} bytes")
    }

    private class Method(val name: String, val codeBytes: Int, val locals: Int)

    private fun method(className: String, name: String): Method {
        val found = methods(className).filter { it.name == name }
        assertTrue(found.size == 1, "expected one $name in $className, found ${found.size}")
        return found.single()
    }

    /** The methods of a class with their Code attribute's length and max_locals (JVM spec §4). */
    private fun methods(className: String): List<Method> {
        val path = "/" + className.replace('.', '/') + ".class"
        val bytes = javaClass.getResourceAsStream(path)?.use { it.readBytes() } ?: error("$path not on the test classpath")
        val input = DataInputStream(bytes.inputStream())
        check(input.readInt() == 0xCAFEBABE.toInt())
        input.readUnsignedShort()
        input.readUnsignedShort()
        val count = input.readUnsignedShort()
        val utf8 = arrayOfNulls<String>(count)
        var i = 1
        while (i < count) {
            when (val tag = input.readUnsignedByte()) {
                1 -> utf8[i] = input.readUTF()
                3, 4, 9, 10, 11, 12, 17, 18 -> input.skipBytes(4)
                5, 6 -> { input.skipBytes(8); i++ }
                7, 8, 16, 19, 20 -> input.skipBytes(2)
                15 -> input.skipBytes(3)
                else -> error("constant pool tag $tag")
            }
            i++
        }
        input.skipBytes(6)
        input.skipBytes(2 * input.readUnsignedShort())
        repeat(input.readUnsignedShort()) {
            input.skipBytes(6)
            repeat(input.readUnsignedShort()) {
                input.skipBytes(2)
                input.skipBytes(input.readInt())
            }
        }
        return List(input.readUnsignedShort()) {
            input.skipBytes(2)
            val name = utf8[input.readUnsignedShort()]!!
            input.skipBytes(2)
            var codeBytes = 0
            var locals = 0
            repeat(input.readUnsignedShort()) {
                val attribute = utf8[input.readUnsignedShort()]
                val length = input.readInt()
                if (attribute == "Code") {
                    input.readUnsignedShort()
                    locals = input.readUnsignedShort()
                    codeBytes = input.readInt()
                    input.skipBytes(length - 8)
                } else {
                    input.skipBytes(length)
                }
            }
            Method(name, codeBytes, locals)
        }
    }

    private companion object {
        /** About 1.5 times the JVM build's size at the split; the Android build was 2,999 bytes and 48 locals then. */
        const val MAX_CODE_BYTES = 4_500
        const val MAX_LOCALS = 70

        /** The old Gallery was about 37,000 bytes. */
        const val MAX_PART_BYTES = 12_000

        val PARTS = setOf(
            "Lifecycle", "FirstActionEffects", "getStarted", "alsoIn", "HomeBackEffects", "TimerHooks", "OverlayEffects",
            "NotesTab", "FilesTab", "AudioTab", "PhotosTab", "NoteEditorLayer", "FileReaderLayer", "FileDialogs",
            "RecorderLayer", "PhoneCameraLayer", "CameraLayer", "MemoryLayer", "ViewerLayer", "ViewerScanLayer", "ShareLayer",
            "IncomingShareDialog", "UndoBars", "WideSides", "PlacesEffects",
        )
    }
}
