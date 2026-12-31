package app.colorcrop.editor.engine.io

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import app.colorcrop.editor.engine.export.ExportExif
import app.colorcrop.editor.engine.math.SizeI
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * Full-resolution source decoding for export.
 *
 * Primary path: `ImageDecoder` with no target sampling or target size, either
 * hardware-allocated (small/direct exports that never need CPU pixel access) or
 * software-allocated (tiled exports that crop the source per tile, and stacks
 * with pixel-access tools). EXIF orientation is applied by `ImageDecoder`; the
 * same aspect-mismatch defensive guard as the preview loader is kept, plus a
 * `BitmapFactory` + `ExifTransform` fallback on decoder/OOM failure.
 */
object FullResDecoder {

    private data class Header(
        val rawWidth: Int,
        val rawHeight: Int,
        val orientation: Int,
    )

    /** Reads copyable EXIF attributes from the original source (never throws). */
    fun readExifAttributes(context: Context, source: ImageSource): Map<String, String> {
        return try {
            openSource(context, source).use { stream ->
                ExportExif.readExifAttributes(stream)
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /**
     * Decodes the full-resolution, EXIF-upright source bitmap.
     *
     * @param preferHardware decode with `ImageDecoder.ALLOCATOR_HARDWARE` when
     *   true (callers must only draw the bitmap into GPU/RenderNode canvases and
     *   never read pixels; falls back to software on failure).
     * @param targetSize optional exact output size (oriented pixels). Used by
     *   the tiled PROXY prefix path to avoid allocating a full-resolution
     *   bitmap for sources larger than the GPU texture cap; forces software
     *   allocation because the result is drawn at exact tile proportions.
     */
    fun decode(
        context: Context,
        source: ImageSource,
        preferHardware: Boolean,
        targetSize: SizeI? = null,
    ): Bitmap {
        val appContext = context.applicationContext
        val header = readHeader(appContext, source)
        val transform = ExifTransform(header.orientation)
        val softwareOnly = preferHardware && targetSize == null

        var bitmap: Bitmap? = null
        if (softwareOnly) {
            bitmap = try {
                decodeWithImageDecoder(appContext, source, header, transform, hardware = true, targetSize = null)
            } catch (_: Throwable) {
                null
            }
        }
        if (bitmap == null) {
            bitmap = try {
                decodeWithImageDecoder(
                    appContext,
                    source,
                    header,
                    transform,
                    hardware = false,
                    targetSize = targetSize,
                )
            } catch (_: Throwable) {
                null
            }
        }
        if (bitmap == null) {
            bitmap = decodeWithBitmapFactory(appContext, source, header, transform, targetSize)
        }
        return bitmap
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
        val orientation = try {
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
        return Header(options.outWidth, options.outHeight, orientation)
    }

    private fun decoderSource(context: Context, source: ImageSource): ImageDecoder.Source =
        when (source) {
            is ImageSource.ContentUri -> ImageDecoder.createSource(context.contentResolver, source.uri)
            is ImageSource.Asset -> {
                // Matches ImageLoader: ByteBuffer-backed asset sources decode
                // reliably on API 33+ (typed asset descriptors can fail).
                val bytes = context.assets.open(source.assetPath).use { readAllBytes(it) }
                ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            }
        }

    private fun readAllBytes(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun decodeWithImageDecoder(
        context: Context,
        source: ImageSource,
        header: Header,
        transform: ExifTransform,
        hardware: Boolean,
        targetSize: SizeI?,
    ): Bitmap {
        val useHardware = hardware && targetSize == null
        val sourceObj = decoderSource(context, source)
        var bitmap = ImageDecoder.decodeBitmap(sourceObj) { decoder, _, _ ->
            decoder.allocator = if (useHardware) {
                ImageDecoder.ALLOCATOR_HARDWARE
            } else {
                ImageDecoder.ALLOCATOR_SOFTWARE
            }
            if (targetSize != null) {
                decoder.setTargetSize(targetSize.width, targetSize.height)
            }
        }

        if (transform.swapsDimensions && header.rawWidth != header.rawHeight) {
            val expected = transform.outSize(header.rawWidth, header.rawHeight)
            val gotLandscape = bitmap.width > bitmap.height
            val wantLandscape = expected.width > expected.height
            if (gotLandscape != wantLandscape) {
                if (bitmap.config == Bitmap.Config.HARDWARE) {
                    val software = try {
                        bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    } catch (t: Throwable) {
                        if (!bitmap.isRecycled) bitmap.recycle()
                        throw t
                    } ?: run {
                        if (!bitmap.isRecycled) bitmap.recycle()
                        throw IOException("Unable to copy decoded bitmap")
                    }
                    bitmap.recycle()
                    bitmap = software
                }
                bitmap = applyExifTransform(bitmap, transform)
            }
        }
        if (targetSize != null &&
            (bitmap.width != targetSize.width || bitmap.height != targetSize.height)
        ) {
            bitmap = scaleExact(bitmap, targetSize)
        }
        return bitmap
    }

    private fun decodeWithBitmapFactory(
        context: Context,
        source: ImageSource,
        header: Header,
        transform: ExifTransform,
        targetSize: SizeI?,
    ): Bitmap {
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bitmap = try {
            openSource(context, source).use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }
        } catch (e: OutOfMemoryError) {
            throw IOException("Not enough memory to decode full-resolution image", e)
        } ?: throw IOException("Unable to decode full-resolution image")
        bitmap = applyExifTransform(bitmap, transform)
        if (targetSize != null &&
            (bitmap.width != targetSize.width || bitmap.height != targetSize.height)
        ) {
            bitmap = scaleExact(bitmap, targetSize)
        }
        return bitmap
    }

    private fun scaleExact(bitmap: Bitmap, targetSize: SizeI): Bitmap {
        val scaled = try {
            Bitmap.createScaledBitmap(bitmap, targetSize.width, targetSize.height, true)
        } catch (e: OutOfMemoryError) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw IOException("Not enough memory to scale decoded image", e)
        } catch (t: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw t
        }
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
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
}
