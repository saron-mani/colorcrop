package app.colorcrop.editor.engine.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Shader
import android.net.Uri
import android.util.Base64
import app.colorcrop.editor.engine.gpu.AuxTexture
import app.colorcrop.editor.engine.gpu.Lut3dTexture
import app.colorcrop.editor.engine.gpu.StackRenderer
import app.colorcrop.editor.engine.lut.BuiltInLuts
import app.colorcrop.editor.engine.lut.LutLibrary
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.str
import java.io.InputStream

/**
 * Runtime [StackRenderer.AuxProvider] for export.
 *
 * Decodes the Double Exposure second image from its stack param
 * (`secondImageDataUrl`): a base64 `data:` URL written by the photo picker,
 * a bundled asset reference (`/samples/sky.jpg`), or a `content://` URI.
 * Decoded bitmaps are cached across tiles and released in [close].
 */
class ExportAuxProvider(context: Context) : StackRenderer.AuxProvider {

    private val appContext = context.applicationContext
    private val cache = LinkedHashMap<String, Cached>()
    private val overlayCache = LinkedHashMap<String, Cached>(8, 0.75f, true)
    private val lutLibrary = LutLibrary.get(appContext)

    private class Cached(
        val bitmap: Bitmap,
        val shader: BitmapShader,
        val texture: AuxTexture,
    )

    override fun secondImage(params: JsonMap): AuxTexture? {
        val url = params.str("secondImageDataUrl", "").trim()
        if (url.isEmpty()) return null
        cache[url]?.let { return it.texture }
        val bitmap = decodeSecondImage(url) ?: return null
        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val texture = AuxTexture(shader, bitmap.width, bitmap.height)
        cache[url] = Cached(bitmap, shader, texture)
        return texture
    }

    override fun overlayImage(params: JsonMap): AuxTexture? {
        val path = params.str("imagePath", "").trim()
        if (path.isEmpty()) return null
        synchronized(overlayCache) {
            overlayCache[path]?.let { return it.texture }
        }
        val bitmap = decodeOverlayFile(path) ?: return null
        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val texture = AuxTexture(shader, bitmap.width, bitmap.height)
        synchronized(overlayCache) {
            overlayCache[path] = Cached(bitmap, shader, texture)
            while (overlayCache.size > MAX_OVERLAY_CACHE_ENTRIES) {
                val eldest = overlayCache.entries.iterator()
                if (!eldest.hasNext()) break
                eldest.next()
                // Drop reference without recycling: RenderThread may still sample the evicted frame.
                eldest.remove()
            }
        }
        return texture
    }

    /** Drops cached overlay bitmap references safely on memory pressure without recycling mid-frame. */
    fun trimOverlayCache() {
        synchronized(overlayCache) { overlayCache.clear() }
    }

    private fun decodeOverlayFile(path: String): Bitmap? {
        return try {
            val file = java.io.File(path)
            if (!file.isFile) return null
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            BitmapFactory.decodeFile(file.absolutePath, opts)?.let { makeSoftware(it) }
        } catch (_: Throwable) {
            null
        }
    }

    override fun lut3d(params: JsonMap): Lut3dTexture? {
        val lutId = params.str("lutId", BuiltInLuts.NONE_ID).trim().ifEmpty { BuiltInLuts.NONE_ID }
        return lutLibrary.textureFor(lutId)
    }

    private fun decodeSecondImage(url: String): Bitmap? {
        return try {
            when {
                url.startsWith("data:", ignoreCase = true) -> decodeDataUrl(url)
                url.startsWith("content://", ignoreCase = true) -> {
                    appContext.contentResolver.openInputStream(Uri.parse(url))?.use { decodeStream(it) }
                }
                url.startsWith("file:///android_asset/", ignoreCase = true) -> {
                    decodeAsset(url.substringAfter("file:///android_asset/"))
                }
                url.startsWith("/") || url.startsWith("samples/") -> {
                    decodeAsset(url.removePrefix("/"))
                }
                url.startsWith("file://", ignoreCase = true) -> {
                    val uri = Uri.parse(url)
                    val path = uri.path
                    if (path != null && path.startsWith("/android_asset/")) {
                        decodeAsset(path.removePrefix("/android_asset/"))
                    } else {
                        BitmapFactory.decodeFile(uri.path)?.let { makeSoftware(it) }
                    }
                }
                else -> decodeDataUrl(url)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeDataUrl(url: String): Bitmap? {
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val header = url.substring(0, comma)
        val payload = url.substring(comma + 1)
        val bytes = if (header.contains(";base64", ignoreCase = true)) {
            Base64.decode(payload, Base64.DEFAULT)
        } else {
            percentDecode(payload)
        }
        if (bytes.isEmpty()) return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?.let { makeSoftware(it) }
    }

    /** Decodes percent-encoded data-URL bytes (binary-safe; `+` stays literal). */
    private fun percentDecode(payload: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(payload.length)
        var i = 0
        while (i < payload.length) {
            val c = payload[i]
            if (c == '%' && i + 2 < payload.length) {
                val hi = Character.digit(payload[i + 1], 16)
                val lo = Character.digit(payload[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            out.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return out.toByteArray()
    }

    private fun decodeAsset(path: String): Bitmap? {
        if (path.isEmpty()) return null
        return appContext.assets.open(path).use { decodeStream(it) }
    }

    private fun decodeStream(input: InputStream): Bitmap? {
        val bytes = input.readBytes()
        if (bytes.isEmpty()) return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?.let { makeSoftware(it) }
    }

    private fun makeSoftware(bitmap: Bitmap): Bitmap {
        if (bitmap.config != Bitmap.Config.HARDWARE) return bitmap
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return bitmap
        bitmap.recycle()
        return copy
    }

    override fun close() {
        for (cached in cache.values) {
            if (!cached.bitmap.isRecycled) cached.bitmap.recycle()
        }
        cache.clear()
        synchronized(overlayCache) {
            for (cached in overlayCache.values) {
                if (!cached.bitmap.isRecycled) cached.bitmap.recycle()
            }
            overlayCache.clear()
        }
    }

    companion object {
        private const val MAX_OVERLAY_CACHE_ENTRIES = 6
    }
}
