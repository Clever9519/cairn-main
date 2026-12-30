package com.cairnlabs.core.ui

import android.content.res.Resources
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.cairnlabs.core.shared.R
import com.cairnlabs.core.ui.onboarding.OnboardingImages

/** Phase 31: the welcome's pictures from this app's resources, decoded when first drawn and kept while it is open. */
class AndroidOnboardingImages(private val resources: Resources) : OnboardingImages {
    private val cache = HashMap<String, ImageBitmap?>()

    override fun get(file: String): ImageBitmap? = cache.getOrPut(file) {
        val id = when (file) {
            "camera" -> R.drawable.onb_camera
            "photo" -> R.drawable.onb_photo
            "scan" -> R.drawable.onb_scan
            "corners" -> R.drawable.onb_corners
            "look" -> R.drawable.onb_look
            "page" -> R.drawable.onb_page
            "thumb" -> R.drawable.onb_thumb
            "unlock" -> R.drawable.onb_unlock
            "selfie" -> R.drawable.onb_selfie
            "hug" -> R.drawable.onb_hug
            "beach" -> R.drawable.onb_beach
            "snow" -> R.drawable.onb_snow
            "vault" -> R.drawable.onb_vault
            "tile_0" -> R.drawable.onb_tile_0
            "tile_1" -> R.drawable.onb_tile_1
            "tile_2" -> R.drawable.onb_tile_2
            "tile_3" -> R.drawable.onb_tile_3
            "tile_4" -> R.drawable.onb_tile_4
            "tile_photo" -> R.drawable.onb_tile_photo
            "files" -> R.drawable.onb_files
            "files_list" -> R.drawable.onb_files_list
            "file_row" -> R.drawable.onb_file_row
            "files_over" -> R.drawable.onb_files_over
            else -> return@getOrPut null
        }
        runCatching { BitmapFactory.decodeResource(resources, id)?.asImageBitmap() }.getOrNull()
    }
}
