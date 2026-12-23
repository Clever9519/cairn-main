package com.cairnlabs.core.gallery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P21.24: renaming a photo or video keeps its extension. */
class ItemNamesTest {

    @Test
    fun aNameIsEditedWithoutItsExtension() {
        assertEquals(EditableName("1000012345", ".mp4"), ItemNames.parts("1000012345.mp4", "video/mp4"))
        assertEquals(EditableName("my.trip", ".MOV"), ItemNames.parts("my.trip.MOV", "video/quicktime"))
    }

    @Test
    fun aNameWithoutOneGetsItsTypes() {
        assertEquals(EditableName("", ".mkv"), ItemNames.parts("", "video/x-matroska"))
        assertEquals(EditableName("my.holiday", ".jpg"), ItemNames.parts("my.holiday", "image/jpeg"))
        assertEquals(EditableName("Trip v1. 2", ".jpg"), ItemNames.parts("Trip v1. 2", "image/jpeg"))
        assertEquals(EditableName(".hidden", ".png"), ItemNames.parts(".hidden", "image/png"))
        assertEquals(EditableName("clip", ""), ItemNames.parts("clip", "video/x-unknown"))
    }

    @Test
    fun theTypedNameKeepsTheExtension() {
        assertEquals("Beach.mp4", ItemNames.join("  Beach ", ".mp4"))
        assertEquals("Trip v1.2.jpg", ItemNames.join("Trip v1.2", ".jpg"))
        assertEquals("clip", ItemNames.join("clip", ""))
    }

    @Test
    fun aTypedExtensionIsNotAddedTwice() {
        assertEquals("Beach.mp4", ItemNames.join("Beach.MP4", ".mp4"))
        assertEquals("", ItemNames.join(".mp4", ".mp4"))
    }

    @Test
    fun blankMeansNoName() {
        assertEquals("", ItemNames.join("   ", ".mp4"))
        assertEquals("", ItemNames.join("", ""))
    }

    @Test
    fun hiddenCharactersAreDropped() = assertEquals("invoiceexe.jpg", ItemNames.join("invoice‮exe", ".jpg"))

    @Test
    fun aLongNameIsCutAndStillEndsInItsExtension() {
        val long = ItemNames.join("x".repeat(400), ".jpg")
        assertEquals(255, long.length)
        assertTrue(long.endsWith("x.jpg"))
        val emoji = ItemNames.join("x".repeat(250) + "😀", ".jpg")
        assertEquals("x".repeat(250) + ".jpg", emoji)
    }
}
