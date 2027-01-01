package app.colorcrop.editor.engine.lut

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Shader
import android.net.Uri
import android.provider.OpenableColumns
import app.colorcrop.editor.engine.gpu.AuxTexture
import app.colorcrop.editor.engine.gpu.Lut3dTexture
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import kotlin.math.pow
import org.json.JSONArray
import org.json.JSONObject

/** Entry shown in the LUT preset strip (built-in or user-imported `.cube`). */
data class LutPreset(
    val id: String,
    val name: String,
    val isCustom: Boolean = false,
    val size: Int = BuiltInLuts.SIZE,
)

/**
 * Deterministic pure-Kotlin 3D LUT generator providing `None` (identity) plus
 * 8 curated cinematic looks with zero APK asset bloat.
 */
object BuiltInLuts {
    const val NONE_ID = "none"
    const val SIZE = 17

    val PRESETS: List<LutPreset> = listOf(
        LutPreset(NONE_ID, "None", isCustom = false, size = SIZE),
        LutPreset("teal_orange", "Teal & Orange", isCustom = false, size = SIZE),
        LutPreset("warm_film", "Warm Film", isCustom = false, size = SIZE),
        LutPreset("cool_cinema", "Cool Cinema", isCustom = false, size = SIZE),
        LutPreset("golden_hour", "Golden Hour", isCustom = false, size = SIZE),
        LutPreset("moody_matte", "Moody Matte", isCustom = false, size = SIZE),
        LutPreset("faded_print", "Faded Print", isCustom = false, size = SIZE),
        LutPreset("bleach_bypass", "Bleach Bypass", isCustom = false, size = SIZE),
        LutPreset("emerald_night", "Emerald Night", isCustom = false, size = SIZE),
    )

    private val BY_ID = PRESETS.associateBy { it.id }

    fun isBuiltIn(id: String): Boolean = id in BY_ID

    fun generate(id: String, size: Int = SIZE): CubeLut {
        val preset = BY_ID[id] ?: BY_ID.getValue(NONE_ID)
        val n = size.coerceIn(CubeLutParser.MIN_SIZE, CubeLutParser.MAX_SIZE)
        val data = FloatArray(n * n * n * 3)
        val denom = (n - 1).toFloat()
        var idx = 0
        for (bi in 0 until n) {
            val b0 = bi / denom
            for (gi in 0 until n) {
                val g0 = gi / denom
                for (ri in 0 until n) {
                    val r0 = ri / denom
                    val (r, g, b) = grade(preset.id, r0, g0, b0)
                    data[idx++] = r.coerceIn(0f, 1f)
                    data[idx++] = g.coerceIn(0f, 1f)
                    data[idx++] = b.coerceIn(0f, 1f)
                }
            }
        }
        return CubeLut(title = preset.name, size = n, data = data)
    }

    private fun grade(id: String, r0: Float, g0: Float, b0: Float): Triple<Float, Float, Float> {
        if (id == NONE_ID) return Triple(r0, g0, b0)
        var r = r0
        var g = g0
        var b = b0
        val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val sh = (1f - smoothstep(0.05f, 0.58f, lum))
        val hi = smoothstep(0.42f, 0.96f, lum)
        val mid = 1f - sh * 0.6f - hi * 0.6f

        when (id) {
            "teal_orange" -> {
                r = sCurve(r, 0.34f)
                g = sCurve(g, 0.30f)
                b = sCurve(b, 0.32f)
                // Push shadows teal, highlights & warm skin amber-orange.
                r += -0.08f * sh + 0.09f * hi + 0.03f * mid
                g += 0.02f * sh + 0.01f * hi
                b += 0.10f * sh - 0.10f * hi
                val s = sat(r, g, b, 1.12f)
                return s
            }
            "warm_film" -> {
                // Warm lifted toe and creamy rolled highlights.
                r = liftRoll(sCurve(r, 0.22f), 0.045f, 0.96f) + 0.045f * hi + 0.03f * mid
                g = liftRoll(sCurve(g, 0.20f), 0.035f, 0.94f) + 0.015f * hi + 0.01f * mid
                b = liftRoll(sCurve(b, 0.18f), 0.03f, 0.89f) - 0.055f * hi - 0.02f * sh
                return sat(r, g, b, 1.05f)
            }
            "cool_cinema" -> {
                r = sCurve(r, 0.36f) - 0.06f * sh - 0.02f * mid
                g = sCurve(g, 0.34f) + 0.01f * sh + 0.01f * mid
                b = sCurve(b, 0.36f) + 0.09f * sh + 0.04f * mid + 0.02f * hi
                return sat(r, g, b, 0.92f)
            }
            "golden_hour" -> {
                r = r.pow(0.92f) + 0.07f * hi + 0.05f * mid + 0.02f * sh
                g = g.pow(0.96f) + 0.03f * hi + 0.02f * mid
                b = b.pow(1.12f) - 0.06f * hi - 0.04f * mid
                r = liftRoll(sCurve(r, 0.20f), 0.02f, 0.98f)
                g = liftRoll(sCurve(g, 0.18f), 0.015f, 0.95f)
                b = liftRoll(sCurve(b, 0.16f), 0.01f, 0.86f)
                return sat(r, g, b, 1.14f)
            }
            "moody_matte" -> {
                r = liftRoll(sCurve(r, 0.28f), 0.085f, 0.90f) - 0.02f * sh + 0.01f * hi
                g = liftRoll(sCurve(g, 0.26f), 0.085f, 0.89f)
                b = liftRoll(sCurve(b, 0.25f), 0.095f, 0.88f) + 0.02f * sh
                return sat(r, g, b, 0.72f)
            }
            "faded_print" -> {
                r = liftRoll(sCurve(r, 0.16f), 0.075f, 0.93f) + 0.03f * sh + 0.025f * hi
                g = liftRoll(sCurve(g, 0.15f), 0.07f, 0.92f) + 0.01f * sh
                b = liftRoll(sCurve(b, 0.14f), 0.085f, 0.89f) + 0.03f * sh - 0.03f * hi
                return sat(r, g, b, 0.82f)
            }
            "bleach_bypass" -> {
                val (sr, sg, sb) = sat(r, g, b, 0.42f)
                return Triple(
                    sCurve(sr, 0.56f) - 0.02f * sh + 0.02f * hi,
                    sCurve(sg, 0.56f) - 0.02f * sh + 0.02f * hi,
                    sCurve(sb, 0.56f) - 0.01f * sh + 0.01f * hi,
                )
            }
            "emerald_night" -> {
                r = sCurve(r, 0.38f) - 0.07f * sh + 0.05f * hi
                g = sCurve(g, 0.34f) + 0.06f * sh + 0.02f * mid
                b = sCurve(b, 0.36f) + 0.05f * sh - 0.04f * hi
                return sat(r, g, b, 0.95f)
            }
            else -> return Triple(r0, g0, b0)
        }
    }

    private fun sCurve(x: Float, strength: Float): Float {
        val c = x.coerceIn(0f, 1f)
        val s = c * c * (3f - 2f * c)
        return c + (s - c) * strength
    }

    private fun liftRoll(x: Float, blackFloor: Float, whiteCeil: Float): Float =
        blackFloor + x.coerceIn(0f, 1f) * (whiteCeil - blackFloor)

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun sat(r: Float, g: Float, b: Float, factor: Float): Triple<Float, Float, Float> {
        val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
        return Triple(
            l + (r - l) * factor,
            l + (g - l) * factor,
            l + (b - l) * factor,
        )
    }
}

/**
 * Pure-file persistent store for user-imported `.cube` LUT files + JSON index
 * under [rootDir] (JVM-testable without an Android `Context`).
 */
class LutCatalogStore(private val rootDir: File) {
    private val indexFile = File(rootDir, "index.json")

    @Synchronized
    fun listCustomPresets(): List<LutPreset> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(indexFile.readText(Charsets.UTF_8))
            val out = ArrayList<LutPreset>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val name = obj.optString("name", "").trim()
                val size = obj.optInt("size", BuiltInLuts.SIZE)
                if (id.isNotEmpty() && name.isNotEmpty() && lutFile(id).exists()) {
                    out.add(LutPreset(id = id, name = name, isCustom = true, size = size))
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun listAllPresets(): List<LutPreset> = BuiltInLuts.PRESETS + listCustomPresets()

    /**
     * Validates a `.cube` stream (up to 12 MiB), persists it atomically to
     * `<id>.cube`, appends to `index.json`, and returns the new [LutPreset].
     */
    @Synchronized
    fun importCube(
        input: InputStream,
        suggestedName: String,
    ): LutPreset {
        val fallbackTitle = suggestedName
            .substringBeforeLast('.')
            .trim()
            .ifEmpty { "Custom LUT" }
        val parsed = copyAndValidate(input, fallbackTitle)
        val id = "custom_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val displayName = parsed.title.trim().take(40).ifEmpty { fallbackTitle.take(40) }
        val target = lutFile(id)
        if (!rootDir.exists()) rootDir.mkdirs()
        val temp = File(rootDir, "$id.tmp")
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(parsed.rawBytes)
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            val current = listCustomPresets()
            val added = LutPreset(id = id, name = displayName, isCustom = true, size = parsed.size)
            saveIndex(current + added)
            return added
        } catch (t: Throwable) {
            runCatching { temp.delete() }
            runCatching { target.delete() }
            throw t
        }
    }

    /** Loads a built-in or persisted custom LUT; missing/corrupt custom IDs fall back to identity. */
    @Synchronized
    fun loadLutOrIdentity(id: String): CubeLut {
        if (id.isEmpty() || id == BuiltInLuts.NONE_ID || BuiltInLuts.isBuiltIn(id)) {
            return BuiltInLuts.generate(id)
        }
        val file = lutFile(id)
        if (!file.exists()) return BuiltInLuts.generate(BuiltInLuts.NONE_ID)
        return runCatching {
            FileInputStream(file).use { CubeLutParser.parse(it, fallbackTitle = "Custom LUT") }
        }.getOrElse {
            BuiltInLuts.generate(BuiltInLuts.NONE_ID)
        }
    }

    @Synchronized
    fun deleteCustomLut(id: String): Boolean {
        if (!id.startsWith("custom_")) return false
        val current = listCustomPresets()
        val remaining = current.filterNot { it.id == id }
        val removed = remaining.size != current.size
        val file = lutFile(id)
        val fileDeleted = if (file.exists()) file.delete() else false
        if (removed) saveIndex(remaining)
        return removed || fileDeleted
    }

    private fun lutFile(id: String): File = File(rootDir, "$id.cube")

    private class ValidatedCube(val title: String, val size: Int, val rawBytes: ByteArray)

    private fun copyAndValidate(input: InputStream, fallbackTitle: String): ValidatedCube {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > CubeLutParser.MAX_FILE_BYTES) {
                throw CubeLutException("LUT file exceeds 12 MiB size limit")
            }
            out.write(buffer, 0, n)
        }
        val bytes = out.toByteArray()
        if (bytes.isEmpty()) throw CubeLutException("Selected file is empty")
        val lut = CubeLutParser.parse(bytes.inputStream(), fallbackTitle = fallbackTitle)
        return ValidatedCube(title = lut.title, size = lut.size, rawBytes = bytes)
    }

    private fun saveIndex(presets: List<LutPreset>) {
        if (!rootDir.exists()) rootDir.mkdirs()
        val arr = JSONArray()
        for (p in presets) {
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("size", p.size)
                },
            )
        }
        val temp = File(rootDir, "index.json.tmp")
        FileOutputStream(temp).use { it.write(arr.toString().toByteArray(Charsets.UTF_8)) }
        if (indexFile.exists()) indexFile.delete()
        if (!temp.renameTo(indexFile)) {
            temp.copyTo(indexFile, overwrite = true)
            temp.delete()
        }
    }
}

/**
 * App-wide LUT library backed by `context.filesDir/luts` and a bounded 6-entry
 * LRU cache of packed 2D `BitmapShader` textures. Evicted bitmaps drop their
 * references without eager recycling so RenderThread can never sample a
 * recycled bitmap mid-frame.
 */
class LutLibrary private constructor(private val appContext: Context) {
    private val store = LutCatalogStore(File(appContext.filesDir, "luts"))

    private class CachedEntry(
        val bitmap: Bitmap,
        val texture: Lut3dTexture,
    )

    private val lru = object : LinkedHashMap<String, CachedEntry>(MAX_CACHED_TEXTURES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry>?): Boolean =
            size > MAX_CACHED_TEXTURES
    }

    fun listAllPresets(): List<LutPreset> = store.listAllPresets()

    /** Imports a user `.cube` file via Storage Access Framework URI. */
    fun importFromUri(uri: Uri): LutPreset {
        val displayName = resolveDisplayName(uri)
        val ext = displayName.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty() && ext !in ALLOWED_IMPORT_EXTENSIONS) {
            throw CubeLutException("Please select a .cube 3D LUT file (got .$ext)")
        }
        val stream = appContext.contentResolver.openInputStream(uri)
            ?: throw CubeLutException("Could not open selected LUT file")
        val preset = stream.use { store.importCube(it, displayName) }
        return preset
    }

    @Synchronized
    fun deleteCustomLut(id: String): Boolean {
        lru.remove(id)
        return store.deleteCustomLut(id)
    }

    /** Returns a cached packed [Lut3dTexture] for [lutId] (identity fallback if missing). */
    @Synchronized
    fun textureFor(lutId: String): Lut3dTexture {
        val key = lutId.ifBlank { BuiltInLuts.NONE_ID }
        lru[key]?.let { return it.texture }
        val lut = store.loadLutOrIdentity(key)
        val layout = LutTexturePacker.layoutFor(lut.size)
        val bitmap = LutTexturePacker.packToBitmap(lut)
        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val texture = Lut3dTexture(
            texture = AuxTexture(shader, layout.width, layout.height),
            size = layout.size,
            cols = layout.cols,
            domainMin = lut.domainMin.copyOf(),
            domainMax = lut.domainMax.copyOf(),
        )
        lru[key] = CachedEntry(bitmap, texture)
        return texture
    }

    /** Safely drops all cached LUT textures under memory pressure or teardown. */
    @Synchronized
    fun trimCache() {
        lru.clear()
    }

    private fun resolveDisplayName(uri: Uri): String {
        runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Custom.cube"
    }

    companion object {
        const val MAX_CACHED_TEXTURES = 6
        private val ALLOWED_IMPORT_EXTENSIONS = setOf("cube", "txt")

        @Volatile
        private var instance: LutLibrary? = null

        fun get(context: Context): LutLibrary =
            instance ?: synchronized(this) {
                instance ?: LutLibrary(context.applicationContext).also { instance = it }
            }
    }
}
