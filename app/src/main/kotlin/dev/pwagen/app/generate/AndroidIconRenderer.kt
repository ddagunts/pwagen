/*
 * Copyright (C) 2026 pwagen contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package dev.pwagen.app.generate

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * Renders a user-supplied image into launcher icons.
 *
 * The source comes from the device — a file the user picked — because the
 * generator has no network access and so cannot fetch a site's own icon. Scaling
 * happens per density from the original rather than from an already-scaled copy,
 * so the largest bucket does not inherit blur from the smallest.
 */
class AndroidIconRenderer(private val source: Bitmap) : IconRenderer {

    override fun render(sizePx: Int): ByteArray {
        val square = cropToSquare(source)
        val scaled = square.scale(sizePx, sizePx)

        return ByteArrayOutputStream().use { output ->
            scaled.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, output)
            if (scaled !== square) scaled.recycle()
            if (square !== source) square.recycle()
            output.toByteArray()
        }
    }

    /** Centre-crops, so a non-square source is not stretched out of proportion. */
    private fun cropToSquare(bitmap: Bitmap): Bitmap {
        if (bitmap.width == bitmap.height) return bitmap

        val side = minOf(bitmap.width, bitmap.height)
        return Bitmap.createBitmap(
            bitmap,
            (bitmap.width - side) / 2,
            (bitmap.height - side) / 2,
            side,
            side,
        )
    }

    companion object {
        /** Ignored for PNG, which is lossless, but the API requires a value. */
        private const val PNG_QUALITY = 100

        /**
         * Decodes [bytes] into a renderer.
         *
         * @throws IllegalArgumentException if the bytes are not a decodable image.
         */
        fun from(bytes: ByteArray): AndroidIconRenderer {
            // Icons picked before they were normalised on the way in may still
            // be full camera photos, so decode them subsampled as well.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)

            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= STORED_SIZE_PX) {
                sample *= 2
            }

            val bitmap = BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: throw IllegalArgumentException("Not a decodable image")
            return AndroidIconRenderer(bitmap)
        }

        /**
         * Reads a picked image into the PNG that pwagen stores as a web app's
         * icon.
         *
         * Decoded straight to a bounded size: a picked file is often a camera
         * photo tens of megapixels large, which would otherwise be held whole in
         * memory, stored as-is, and carried into every backup. The shorter side
         * is kept at [STORED_SIZE_PX], comfortably above the largest launcher
         * bucket, so nothing that is later rendered from it loses detail.
         *
         * Blocks on I/O and decoding, so call it off the main thread.
         *
         * @throws java.io.IOException if the content cannot be read or decoded.
         */
        fun normalise(resolver: ContentResolver, uri: Uri): ByteArray {
            val source = ImageDecoder.createSource(resolver, uri)
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                // Hardware bitmaps cannot be read back for compression.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE

                val shorter = minOf(info.size.width, info.size.height)
                if (shorter > STORED_SIZE_PX) {
                    val factor = STORED_SIZE_PX.toFloat() / shorter
                    decoder.setTargetSize(
                        (info.size.width * factor).roundToInt().coerceAtLeast(1),
                        (info.size.height * factor).roundToInt().coerceAtLeast(1),
                    )
                }
            }

            return ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, output)
                bitmap.recycle()
                output.toByteArray()
            }
        }

        /** Shorter side of a stored icon: well above xxxhdpi's 192 px. */
        private const val STORED_SIZE_PX = 512
    }
}
