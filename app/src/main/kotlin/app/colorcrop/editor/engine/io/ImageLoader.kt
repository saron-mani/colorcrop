package app.colorcrop.editor.engine.io

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * Smart image decoding for previews.
 *
 * Primary path: `ImageDecoder` (API 28+, minSdk 33) with a software allocator
 * and target sample size; EXIF orientation is applied automatically and the
 * preview is scaled down to [DEFAULT_PREVIEW_LONG_EDGE] long edge while keeping
 * aspect ratio. Fallback path: two-pass `BitmapFactory` + `ExifInterface`
 * orientation transform + exact affine matrices from [ExifTransform].
 *
 * The original source is never modified; callers receive the preview
 * [Bitmap] plus the retained [ImageSource] for full-resolution export.
 */
object ImageLoader {
    /** Long-edge cap for preview bitmaps (spec target ~1600–2048 px). */
    const val DEFAULT_PREVIEW_LONG_EDGE = 1920

    const val FALLBACK_FILE_NAME = "photo.jpg"

    /** Decodes a preview from a picked content URI or a bundled asset. */
    suspend fun decodePreview(
        context: Context,
        source: ImageSource,
        maxLongEdge: Int = DEFAULT_PREVIEW_LONG_EDGE,
    ): DecodedImage = withContext(Dispatchers.IO) {
        decodeBlocking(context.applicationContext, source, sample = null, maxLongEdge = maxLongEdge)
    }

    /** Decodes one of the 4 bundled sample photos as a preview. */
    suspend fun decodeSample(
        context: Context,
        sample: SamplePhoto,
        maxLongEdge: Int = DEFAULT_PREVIEW_LONG_EDGE,
    ): DecodedImage = withContext(Dispatchers.IO) {
        decodeBlocking(
            context.applicationContext,
            ImageSource.Asset(sample.assetPath),
            sample = sample,
            maxLongEdge = maxLongEdge,
        )
    }

    private data class Header(
        val rawWidth: Int,
        val rawHeight: Int,
        val orientation: Int,
    )

    private fun decodeBlocking(
        context: Context,
        source: ImageSource,
        sample: SamplePhoto?,
        maxLongEdge: Int,
    ): DecodedImage {
        val edge = maxLongEdge.coerceAtLeast(64)
        val header = readHeader(context, source)
        val transform = ExifTransform(header.orientation)
        val oriented = transform.outSize(header.rawWidth, header.rawHeight)

        val bitmap = try {
            decodeWithImageDecoder(context, source, header, edge, transform)
        } catch (e: Exception) {
            decodeWithBitmapFactory(context, source, header, edge, transform)
        } catch (e: OutOfMemoryError) {
            decodeWithBitmapFactory(context, source, header, edge, transform)
        }

        val displayName = sample?.displayName ?: when (source) {
            is ImageSource.ContentUri -> queryDisplayName(context, source.uri)
            is ImageSource.Asset -> source.assetPath.substringAfterLast('/').ifBlank { FALLBACK_FILE_NAME }
        }
        return DecodedImage(
            bitmap = bitmap,
            source = source,
            sourceWidth = oriented.width,
            sourceHeight = oriented.height,
            displayName = displayName,
            sampleId = sample?.id,
        )
    }

    private fun openSource(context: Context, source: ImageSource): InputStream =
        when (source) {
            is ImageSource.ContentUri ->
                context.contentResolver.openInputStream(source.uri)
                    ?: throw IOException("Cannot open image: ${source.uri}")
            is ImageSource.Asset -> context.assets.open(source.assetPath)
        }

    private fun readHeader(context: Context, source: ImageSource): Header {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openSource(context, source).use { stream ->
            BitmapFactory.decodeStream(stream, null, options)
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) {
            throw IOException("Unsupported or corrupt image")
        }
        return Header(
            rawWidth = options.outWidth,
            rawHeight = options.outHeight,
            orientation = readExifOrientation(context, source),
        )
    }

    private fun readExifOrientation(context: Context, source: ImageSource): Int {
        return try {
            openSource(context, source).use { stream ->
                val exif = ExifInterface(stream)
                val value = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
                if (value in 1..8) value else ExifInterface.ORIENTATION_NORMAL
            }
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    private fun decodeWithImageDecoder(
        context: Context,
        source: ImageSource,
        header: Header,
        maxEdge: Int,
        transform: ExifTransform,
    ): Bitmap {
        val sampleSize = DecodeMath.sampleSizeFor(header.rawWidth, header.rawHeight, maxEdge)
        val decoderSource = when (source) {
            is ImageSource.ContentUri ->
                ImageDecoder.createSource(context.contentResolver, source.uri)
            is ImageSource.Asset -> {
                // ImageDecoder.createSource(ByteBuffer) works for asset photos on every API 33+ device.
                val bytes = context.assets.open(source.assetPath).use { it.readBytes() }
                ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            }
        }
        var bitmap = ImageDecoder.decodeBitmap(decoderSource) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (sampleSize > 1) decoder.setTargetSampleSize(sampleSize)
        }

        // ImageDecoder applies EXIF by default. As a defensive fallback for any
        // platform quirk, if a dimension-swapping orientation clearly was not
        // applied (aspect orientation mismatch), apply it manually once.
        if (transform.swapsDimensions && header.rawWidth != header.rawHeight) {
            val expected = transform.outSize(header.rawWidth, header.rawHeight)
            val gotLandscape = bitmap.width > bitmap.height
            val wantLandscape = expected.width > expected.height
            if (gotLandscape != wantLandscape) {
                bitmap = applyExifTransform(bitmap, transform)
            }
        }
        return scaleToFit(bitmap, maxEdge)
    }

    private fun decodeWithBitmapFactory(
        context: Context,
        source: ImageSource,
        header: Header,
        maxEdge: Int,
        transform: ExifTransform,
    ): Bitmap {
        val sample = DecodeMath.powerOfTwoSampleFor(header.rawWidth, header.rawHeight, maxEdge)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bitmap = try {
            openSource(context, source).use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }
        } catch (e: OutOfMemoryError) {
            throw IOException("Not enough memory to decode image", e)
        } ?: throw IOException("Unable to decode image")
        bitmap = applyExifTransform(bitmap, transform)
        return scaleToFit(bitmap, maxEdge)
    }

    private fun applyExifTransform(bitmap: Bitmap, transform: ExifTransform): Bitmap {
        val values = transform.affine(bitmap.width, bitmap.height) ?: return bitmap
        val matrix = Matrix()
        matrix.setValues(
            floatArrayOf(
                values[0], values[1], values[2],
                values[3], values[4], values[5],
                0f, 0f, 1f,
            ),
        )
        val transformed = try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (t: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw t
        }
        if (transformed !== bitmap) bitmap.recycle()
        return transformed
    }

    private fun scaleToFit(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val fit = DecodeMath.fitLongEdge(bitmap.width, bitmap.height, maxEdge)
        if (fit.width == bitmap.width && fit.height == bitmap.height) return bitmap
        val scaled = try {
            Bitmap.createScaledBitmap(bitmap, fit.width, fit.height, true)
        } catch (t: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw t
        }
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        return try {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0) cursor.getString(index)?.takeIf { it.isNotBlank() } else null
                    } else {
                        null
                    }
                }
                ?: FALLBACK_FILE_NAME
        } catch (_: Exception) {
            FALLBACK_FILE_NAME
        }
    }
}
