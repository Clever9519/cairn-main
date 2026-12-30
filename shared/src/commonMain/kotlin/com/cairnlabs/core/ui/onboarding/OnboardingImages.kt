package com.cairnlabs.core.ui.onboarding

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap

/**
 * Phase 31: the website's own pictures, used by the welcome's three scenes. Each platform ships them (Android:
 * `res/drawable-nodpi/onb_*.webp`); [file] is the website's file name without its folder.
 */
internal enum class OnbImage(val file: String) {
    CAMERA("camera"), PHOTO("photo"), SCAN("scan"), CORNERS("corners"), LOOK("look"), PAGE("page"), THUMB("thumb"), UNLOCK("unlock"),
    SELFIE("selfie"), HUG("hug"), BEACH("beach"), SNOW("snow"),
    VAULT("vault"), TILE0("tile_0"), TILE1("tile_1"), TILE2("tile_2"), TILE3("tile_3"), TILE4("tile_4"), TILE_PHOTO("tile_photo"),
    FILES("files"), FILES_LIST("files_list"), FILE_ROW("file_row"), FILES_OVER("files_over"),
}

/** Loads [OnbImage]s, once each. Null when a picture cannot be read: the scene draws a plain block in its place. */
interface OnboardingImages {
    fun get(file: String): ImageBitmap?
}

internal val LocalOnboardingImages = staticCompositionLocalOf<OnboardingImages?> { null }

internal fun OnboardingImages?.picture(image: OnbImage): ImageBitmap? = this?.get(image.file)
