package app.colorcrop.editor.engine.io

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/** Pure-Kotlin transform, validation, and size-bound helpers for the Image Overlay tool. */
object OverlayTransform {
    const val MAX_OVERLAY_EDGE = 2048
    const val MAX_SOURCE_BYTES = 24L * 1024L * 1024L
    const val OVERLAYS_DIR = "overlays"
    const val MIN_SCALE = 10.0
    const val MAX_SCALE = 400.0
    const val MIN_TRANSLATE = -1.0
    const val MAX_TRANSLATE = 1.0

    val BLEND_MODES: List<String> = listOf("normal", "screen", "multiply", "overlay", "add")

    fun blendIndex(mode: String?): Int {
        val idx = BLEND_MODES.indexOf(mode?.lowercase()?.trim())
        return if (idx >= 0) idx else 0
    }

    fun blendDisplayName(mode: String): String =
        mode.replaceFirstChar { it.uppercase() }

    fun clampTranslate(value: Double): Double =
        if (value.isFinite()) value.coerceIn(MIN_TRANSLATE, MAX_TRANSLATE) else 0.0

    fun clampScale(value: Double): Double =
        if (value.isFinite()) value.coerceIn(MIN_SCALE, MAX_SCALE) else 100.0

    fun wrapRotation(deg: Double): Double {
        if (!deg.isFinite()) return 0.0
        var r = deg % 360.0
        if (r > 180.0) r -= 360.0
        if (r <= -180.0) r += 360.0
        return r
    }

    /** Power-of-two sample size keeping decoded pixels bounded near [maxEdge]. */
    fun computeSampleSize(srcWidth: Int, srcHeight: Int, maxEdge: Int = MAX_OVERLAY_EDGE): Int {
        val w = max(1, srcWidth)
        val h = max(1, srcHeight)
        val target = max(1, maxEdge)
        var sample = 1
        while (max(w / sample, h / sample) > target * 2) {
            sample *= 2
        }
        return sample
    }

    /** Exact aspect-preserving dimensions capped at [maxEdge] (never upscales). */
    fun computeFitSize(srcWidth: Int, srcHeight: Int, maxEdge: Int = MAX_OVERLAY_EDGE): Pair<Int, Int> {
        val w = max(1, srcWidth)
        val h = max(1, srcHeight)
        val target = max(1, maxEdge)
        val longest = max(w, h)
        if (longest <= target) return w to h
        val ratio = target.toDouble() / longest.toDouble()
        return max(1, (w * ratio).roundToInt()) to max(1, (h * ratio).roundToInt())
    }

    /** Validates safe app-private overlay file names (no traversal or unexpected extensions). */
    fun isValidOverlayFilename(name: String): Boolean {
        if (name.isBlank() || name.contains('/') || name.contains('\\') || name.contains("..")) return false
        return name.endsWith(".png", ignoreCase = true) &&
            name.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }
    }

    /** Filters [files] to safe `.png` overlay copies no longer referenced anywhere in state/history. */
    fun unusedOverlayFiles(files: Collection<File>, referencedPaths: Set<String>): List<File> {
        val normalizedRefs = referencedPaths.mapNotNullTo(HashSet()) { raw ->
            raw.trim().takeIf { it.isNotEmpty() }?.let { runCatching { File(it).canonicalPath }.getOrNull() ?: it }
        }
        return files.filter { file ->
            file.isFile &&
                isValidOverlayFilename(file.name) &&
                (runCatching { file.canonicalPath }.getOrNull() ?: file.absolutePath) !in normalizedRefs
        }
    }
}

/**
 * Copies user-selected overlay images (PNG/JPEG/WebP/logos/watermarks) into
 * app-private `filesDir/overlays/<uuid>.png` preserving PNG alpha transparency
 * and capping the longest edge at 2048 px. Zero storage permissions required.
 */
class OverlayImageStore(private val context: Context) {
    private val appContext = context.applicationContext
    private val overlayDir: File get() = File(appContext.filesDir, OverlayTransform.OVERLAYS_DIR)

    /**
     * Imports [uri] to a bounded `ARGB_8888` PNG file inside `filesDir/overlays/`.
     * Throws [IOException] with a clear message on unreadable, oversized, or invalid images.
     */
    fun importFromUri(uri: Uri): String {
        val dir = overlayDir
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Could not create overlay storage directory")
        }
        val tempFile = File(dir, "tmp_${UUID.randomUUID()}.bin")
        var decoded: Bitmap? = null
        var scaled: Bitmap? = null
        var outFile: File? = null
        try {
            val input = appContext.contentResolver.openInputStream(uri)
                ?: throw IOException("Could not open selected image")
            var total = 0L
            input.use { src ->
                FileOutputStream(tempFile).use { dst ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = src.read(buf)
                        if (read < 0) break
                        total += read
                        if (total > OverlayTransform.MAX_SOURCE_BYTES) {
                            throw IOException("Overlay image is too large (max 24 MB)")
                        }
                        dst.write(buf, 0, read)
                    }
                }
            }
            if (total <= 0L) throw IOException("Selected image is empty")

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tempFile.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                throw IOException("Selected file is not a valid image")
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = OverlayTransform.computeSampleSize(bounds.outWidth, bounds.outHeight)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            decoded = BitmapFactory.decodeFile(tempFile.absolutePath, opts)
                ?: throw IOException("Could not decode selected image")
            val (fitW, fitH) = OverlayTransform.computeFitSize(decoded.width, decoded.height)
            val toSave = if (decoded.width != fitW || decoded.height != fitH) {
                Bitmap.createScaledBitmap(decoded, fitW, fitH, true).also { scaled = it }
            } else {
                decoded
            }
            val dest = File(dir, "ov_${UUID.randomUUID()}.png")
            outFile = dest
            FileOutputStream(dest).use { out ->
                if (!toSave.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IOException("Could not save overlay PNG")
                }
            }
            return dest.absolutePath
        } catch (t: Throwable) {
            outFile?.let { runCatching { it.delete() } }
            if (t is IOException) throw t
            throw IOException(t.message ?: "Could not import overlay image", t)
        } finally {
            scaled?.let { if (it !== decoded && !it.isRecycled) it.recycle() }
            decoded?.let { if (!it.isRecycled) it.recycle() }
            runCatching { tempFile.delete() }
        }
    }

    /** Deletes safe `.png` overlay files not referenced by any layer, draft, or undo snapshot. */
    fun cleanupUnused(referencedPaths: Set<String>): Int {
        val dir = overlayDir
        if (!dir.exists()) return 0
        val children = dir.listFiles()?.toList() ?: return 0
        var deleted = 0
        for (file in OverlayTransform.unusedOverlayFiles(children, referencedPaths)) {
            if (runCatching { file.delete() }.getOrDefault(false)) deleted++
        }
        return deleted
    }
}
