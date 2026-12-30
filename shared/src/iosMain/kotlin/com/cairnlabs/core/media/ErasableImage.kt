package com.cairnlabs.core.media

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGDataProviderCreateWithData
import platform.CoreGraphics.CGDataProviderRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageCreate
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGColorRenderingIntent
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.UIKit.UIImage
import platform.posix.free
import platform.posix.malloc
import platform.posix.memset

/**
 * P33.10: a decoded picture for the SwiftUI screens, over pixels this app owns (`malloc`), never Core Graphics' own.
 * [erase] zeroes them, so a thumbnail or a viewer photo the vault lets go of, or wipes at a lock, holds nothing
 * afterwards, as the Skia bitmaps do (`IosImages.erase`). The memory itself is freed only when the last `UIImage` and
 * `CGImage` over it are gone (the data provider's release callback), so a view still drawing it never reads freed
 * memory; it draws black instead.
 */
@OptIn(ExperimentalForeignApi::class)
class ErasableImage private constructor(
    /** The picture, for `Image(uiImage:)`. */
    val image: UIImage,
    private val pixels: CPointer<ByteVar>,
    /** Bytes of pixels, for the caches' budgets. */
    val byteSize: Long,
) {
    /** Zeroes the pixels. Any thread; safe to call more than once. */
    fun erase() {
        memset(pixels, 0, byteSize.convert())
    }

    internal companion object {
        /** Zeroes and frees the pixels once Core Graphics lets go of the last image over them. */
        private val release = staticCFunction { _: COpaquePointer?, data: COpaquePointer?, size: ULong ->
            if (data != null) memset(data, 0, size.convert())
            free(data)
        }

        /** [image] drawn into new pixels of our own (sRGB, premultiplied RGBA). Null if it cannot be made. */
        fun drawn(image: CGImageRef): ErasableImage? {
            val width = CGImageGetWidth(image).toInt()
            val height = CGImageGetHeight(image).toInt()
            if (width <= 0 || height <= 0) return null
            val rowBytes = width * 4
            val size = rowBytes.toLong() * height
            val pixels = malloc(size.convert())?.reinterpret<ByteVar>() ?: return null
            memset(pixels, 0, size.convert())
            val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB)
            if (space == null) {
                free(pixels)
                return null
            }
            val info = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big
            try {
                val context = CGBitmapContextCreate(pixels, width.convert(), height.convert(), 8u, rowBytes.convert(), space, info)
                if (context == null) {
                    free(pixels)
                    return null
                }
                try {
                    CGContextDrawImage(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()), image)
                } finally {
                    CGContextRelease(context)
                }
                return wrap(pixels, width, height, rowBytes, size, space, info)
            } finally {
                CGColorSpaceRelease(space)
            }
        }

        /**
         * The People page's face picture (Smart features, 2026-12-25): [argb] ([side] × [side], 0xAARRGGBB, opaque) copied
         * straight into new pixels of our own (R, G, B, A; opaque, so premultiplied is the same). Null if it cannot be made.
         */
        fun fromArgb(argb: IntArray, side: Int): ErasableImage? {
            if (side <= 0 || argb.size != side * side) return null
            val rowBytes = side * 4
            val size = rowBytes.toLong() * side
            val pixels = malloc(size.convert())?.reinterpret<ByteVar>() ?: return null
            for (i in 0 until side * side) {
                val p = argb[i]
                pixels[i * 4] = (p shr 16).toByte()
                pixels[i * 4 + 1] = (p shr 8).toByte()
                pixels[i * 4 + 2] = p.toByte()
                pixels[i * 4 + 3] = 0xFF.toByte()
            }
            val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB)
            if (space == null) {
                memset(pixels, 0, size.convert())
                free(pixels)
                return null
            }
            val info = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big
            return try {
                wrap(pixels, side, side, rowBytes, size, space, info)
            } finally {
                CGColorSpaceRelease(space)
            }
        }

        /** A `UIImage` over [pixels]; from here the data provider owns them (its callback frees them). Null, and freed, if it fails. */
        private fun wrap(
            pixels: CPointer<ByteVar>,
            width: Int,
            height: Int,
            rowBytes: Int,
            size: Long,
            space: platform.CoreGraphics.CGColorSpaceRef,
            info: UInt,
        ): ErasableImage? {
            val provider = CGDataProviderCreateWithData(null, pixels, size.convert(), release)
            if (provider == null) {
                memset(pixels, 0, size.convert())
                free(pixels)
                return null
            }
            val made = try {
                CGImageCreate(
                    width.convert(), height.convert(), 8u, 32u, rowBytes.convert(), space, info, provider, null, false,
                    CGColorRenderingIntent.kCGRenderingIntentDefault,
                )
            } finally {
                CGDataProviderRelease(provider)
            }
            made ?: return null
            return try {
                ErasableImage(UIImage(cGImage = made), pixels, size)
            } finally {
                CGImageRelease(made)
            }
        }
    }
}
