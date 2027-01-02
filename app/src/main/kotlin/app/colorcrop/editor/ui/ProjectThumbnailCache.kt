package app.colorcrop.editor.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Bounded LRU cache of decoded project thumbnails (`thumb.jpg`, max edge
 * 480 px). Decoding always runs on [Dispatchers.IO] so grid scrolling never
 * does main-thread work. [trim] evicts every entry under memory pressure.
 */
object ProjectThumbnailCache {
  private const val MAX_ENTRIES = 24
  private const val MAX_EDGE = 480

  private val lock = Any()
  private val entries = object : LinkedHashMap<String, ImageBitmap>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
      size > MAX_ENTRIES
  }

  /** Returns an already decoded thumbnail without touching disk. */
  fun peek(key: String): ImageBitmap? = synchronized(lock) { entries[key] }

  /** Decodes [file] off the main thread, caching the result under [key]. */
  suspend fun load(key: String, file: File): ImageBitmap? {
    peek(key)?.let { return it }
    val decoded = withContext(Dispatchers.IO) {
      runCatching {
        if (!file.isFile) return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return@runCatching null
        var sample = 1
        while (maxOf(w, h) / (sample * 2) >= MAX_EDGE) sample *= 2
        val options = BitmapFactory.Options().apply {
          inSampleSize = sample
          inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, options) ?: return@runCatching null
        bitmap.asImageBitmap()
      }.getOrNull()
    }
    if (decoded != null) synchronized(lock) { entries[key] = decoded }
    return decoded
  }

  /** Drops one cached thumbnail (for example after a project is deleted). */
  fun evict(key: String) {
    synchronized(lock) { entries.remove(key) }
  }

  /** Clears the whole cache (called from `onTrimMemory`). */
  fun trim() {
    synchronized(lock) { entries.clear() }
  }
}
