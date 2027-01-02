package app.colorcrop.editor.engine.project

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Disk-backed project repository. Every project lives in its own folder under
 * `filesDir/projects/<projectId>/`:
 *
 * - `project.json`  full non-destructive document (atomic tmp -> rename write);
 * - `thumb.jpg`     graded preview JPEG (max edge 480 px, quality 85);
 * - `source.<ext>`  app-private copy of the original photo;
 * - `source.mp4`    app-private copy of the source video (when granted URI is
 *                   not persistable and the size/disk guard allows);
 * - `ref_frame.jpg` saved reference frame when the video copy is not possible;
 * - `audio.<ext>`   app-private copy of the attached music track.
 *
 * The class is plain `java.io` so it runs in JVM unit tests with a temp root.
 */
class ProjectStore(
    private val rootDir: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, PROJECTS_DIR))

    init {
        if (!rootDir.exists()) runCatching { rootDir.mkdirs() }
    }

    fun newProjectId(): String {
        val candidate = idGenerator().filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        if (candidate.isNotEmpty() && isValidId(candidate)) return candidate
        return UUID.randomUUID().toString()
    }

    fun projectDir(projectId: String): File = File(rootDir, projectId)

    /** Returns a file inside the project folder, or null for unsafe names. */
    fun fileIn(projectId: String, name: String?): File? {
        if (!isValidId(projectId)) return null
        if (name.isNullOrBlank() || name.contains('/') || name.contains('\\') || name.contains("..")) return null
        return File(projectDir(projectId), name)
    }

    fun thumbnailFile(projectId: String): File? {
        val file = fileIn(projectId, THUMB_FILE) ?: return null
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    // -- Queries ----------------------------------------------------------

    /** Returns every readable project, newest edit first. */
    fun listProjects(): List<ProjectSummary> {
        val dirs = rootDir.listFiles()?.filter { it.isDirectory && isValidId(it.name) } ?: return emptyList()
        val out = ArrayList<ProjectSummary>(dirs.size)
        for (dir in dirs) {
            val summary = readSummary(dir) ?: continue
            out.add(summary)
        }
        return out.sortedWith(compareByDescending<ProjectSummary> { it.updatedAtMs }.thenBy { it.projectId })
    }

    private fun readSummary(dir: File): ProjectSummary? {
        val hasThumb = File(dir, THUMB_FILE).let { it.isFile && it.length() > 0L }
        val main = File(dir, PROJECT_FILE)
        val direct = if (main.isFile) {
            runCatching { ProjectJson.decodeSummary(main.readText(Charsets.UTF_8), hasThumb) }.getOrNull()
        } else {
            null
        }
        if (direct != null) return direct
        val doc = loadProject(dir.name) ?: return null
        return doc.toSummary(hasThumb)
    }

    /** Loads one full project, recovering from an interrupted atomic write. */
    fun loadProject(projectId: String): ProjectDocument? {
        if (!isValidId(projectId)) return null
        val dir = projectDir(projectId)
        if (!dir.isDirectory) return null
        val main = File(dir, PROJECT_FILE)
        val tmp = File(dir, TMP_FILE)
        readDocumentFile(main)?.let { doc ->
            if (tmp.isFile) runCatching { tmp.delete() }
            return doc
        }
        readDocumentFile(tmp)?.let { doc ->
            // A crash happened between writing the temp file and the rename:
            // promote the valid temp file so the project is readable again.
            if (replaceFile(tmp, main)) return doc
        }
        return null
    }

    // -- Writes -----------------------------------------------------------

    /**
     * Atomically writes `project.json`. [ProjectDocument.createdAtMs] is kept
     * from the existing file when present; `updatedAtMs` is stamped with now.
     */
    fun saveProject(document: ProjectDocument): ProjectDocument {
        requireValidId(document.projectId)
        val now = clock()
        val existing = loadProject(document.projectId)
        val createdAt = existing?.createdAtMs?.takeIf { it > 0L }
            ?: document.createdAtMs.takeIf { it > 0L }
            ?: now
        val stamped = document.copy(createdAtMs = createdAt, updatedAtMs = now)
        val dir = ensureDir(stamped.projectId)
        atomicWrite(File(dir, PROJECT_FILE), ProjectJson.encode(stamped).toByteArray(Charsets.UTF_8))
        return stamped
    }

    /** Writes `thumb.jpg` atomically from raw JPEG bytes. */
    fun saveThumbnailBytes(projectId: String, jpegBytes: ByteArray?): Boolean {
        if (jpegBytes == null || jpegBytes.isEmpty() || !isValidId(projectId)) return false
        return runCatching {
            val dir = ensureDir(projectId)
            atomicWrite(File(dir, THUMB_FILE), jpegBytes)
            true
        }.getOrDefault(false)
    }

    /** Scales [bitmap] to max edge 480 px, encodes JPEG quality 85 and stores `thumb.jpg`. */
    fun saveThumbnail(projectId: String, bitmap: Bitmap?): Boolean {
        if (bitmap == null || bitmap.isRecycled || !isValidId(projectId)) return false
        return runCatching {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return false
            val longest = maxOf(w, h)
            val scaled = if (longest > THUMB_MAX_EDGE) {
                val scale = THUMB_MAX_EDGE.toFloat() / longest.toFloat()
                Bitmap.createScaledBitmap(
                    bitmap,
                    (w * scale).toInt().coerceAtLeast(1),
                    (h * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                bitmap
            }
            try {
                val out = ByteArrayOutputStream()
                val ok = scaled.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, out)
                if (ok) saveThumbnailBytes(projectId, out.toByteArray()) else false
            } finally {
                if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
            }
        }.getOrDefault(false)
    }

    /** Copies the original photo into the project folder, keeping the extension. */
    fun savePhotoSource(projectId: String, input: InputStream, ext: String?): String? {
        if (!isValidId(projectId)) return null
        val clean = ext.orEmpty().lowercase().filter { it.isLetterOrDigit() }.take(5).ifEmpty { "jpg" }
        val dir = ensureDir(projectId)
        val dst = File(dir, "source.$clean")
        // A photo project never keeps a video source; drop stale photo copies.
        dir.listFiles()?.forEach { file ->
            if (file.name.startsWith("source.") && file.name != dst.name && file.name != "source.mp4") {
                runCatching { file.delete() }
            }
        }
        return if (copyWithLimit(input, dst, MAX_PHOTO_SOURCE_BYTES, minFreeBytes = 0L)) dst.name else null
    }

    /**
     * Copies a source video into `source.mp4` with a size cap and free-space
     * headroom guard. Returns the stored file name, or null on any guard hit
     * (the caller then falls back to a saved reference frame).
     */
    fun saveVideoSource(
        projectId: String,
        input: InputStream,
        maxBytes: Long = MAX_VIDEO_SOURCE_BYTES,
        minFreeBytes: Long = MIN_FREE_HEADROOM_BYTES,
    ): String? {
        if (!isValidId(projectId)) return null
        val dir = ensureDir(projectId)
        val dst = File(dir, VIDEO_SOURCE_FILE)
        val ok = copyWithLimit(input, dst, maxBytes, minFreeBytes)
        return if (ok) dst.name else null
    }

    /**
     * Copies one multi-clip source video into the project folder
     * (`clip_<id>.mp4`). Returns the stored file name, or null on a guard hit.
     */
    fun saveClipSource(
        projectId: String,
        clipId: String,
        input: InputStream,
        maxBytes: Long = MAX_VIDEO_SOURCE_BYTES,
        minFreeBytes: Long = MIN_FREE_HEADROOM_BYTES,
    ): String? {
        if (!isValidId(projectId)) return null
        val safeClip = clipId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(32)
        if (safeClip.isBlank()) return null
        val dir = ensureDir(projectId)
        val dst = File(dir, "clip_$safeClip.mp4")
        val ok = copyWithLimit(input, dst, maxBytes, minFreeBytes)
        return if (ok) dst.name else null
    }

    /** Stores the fallback reference frame JPEG; returns its file name. */
    fun saveRefFrame(projectId: String, jpegBytes: ByteArray?): String? {
        if (!isValidId(projectId) || jpegBytes == null || jpegBytes.isEmpty()) return null
        return runCatching {
            val dir = ensureDir(projectId)
            atomicWrite(File(dir, REF_FRAME_FILE), jpegBytes)
            REF_FRAME_FILE
        }.getOrNull()
    }

    /**
     * Copies the attached audio track into the project folder so it survives
     * cache eviction. Returns the project-local absolute path, or null.
     */
    fun saveAudioCopy(projectId: String, sourcePath: String?): String? {
        if (!isValidId(projectId) || sourcePath.isNullOrBlank()) return null
        val src = File(sourcePath)
        if (!src.isFile || src.length() <= 0L || src.length() > MAX_AUDIO_SOURCE_BYTES) return null
        val dir = ensureDir(projectId)
        val ext = src.extension.lowercase().filter { it.isLetterOrDigit() }.take(5).ifEmpty { "m4a" }
        val dst = File(dir, "audio.$ext")
        if (runCatching { src.canonicalPath == dst.canonicalPath }.getOrDefault(false)) return dst.absolutePath
        dir.listFiles()?.forEach { file ->
            if (file.name.startsWith("audio.") && file.name != dst.name) runCatching { file.delete() }
        }
        return runCatching {
            src.inputStream().use { input ->
                if (copyWithLimit(input, dst, MAX_AUDIO_SOURCE_BYTES, minFreeBytes = 0L)) dst.absolutePath else null
            }
        }.getOrNull()
    }

    /** Duplicates a project folder (document, thumbnail, sources, audio copy). */
    fun duplicateProject(projectId: String): ProjectDocument? {
        val doc = loadProject(projectId) ?: return null
        val newId = newProjectId()
        val srcDir = projectDir(projectId)
        val dstDir = ensureDir(newId)
        val srcCanonical = runCatching { srcDir.canonicalPath }.getOrNull()
        for (file in srcDir.listFiles().orEmpty()) {
            if (!file.isFile) continue
            if (file.name == PROJECT_FILE || file.name == TMP_FILE) continue
            runCatching { file.copyTo(File(dstDir, file.name), overwrite = true) }
        }
        val rewrittenAudio = doc.video?.audioTrack?.let { track ->
            val path = track.cachedFilePath
            val canonical = runCatching { File(path).canonicalPath }.getOrNull()
            if (canonical != null && srcCanonical != null && canonical.startsWith(srcCanonical + File.separator)) {
                track.copy(cachedFilePath = File(dstDir, File(path).name).absolutePath)
            } else {
                track
            }
        }
        val newDoc = doc.copy(
            projectId = newId,
            displayName = duplicateDisplayName(doc.displayName),
            createdAtMs = clock(),
            updatedAtMs = clock(),
            video = doc.video?.let { vs -> if (rewrittenAudio != null) vs.copy(audioTrack = rewrittenAudio) else vs },
        )
        return runCatching { saveProject(newDoc) }.getOrNull()
    }

    /** Recursively deletes project folders to reclaim disk space. */
    fun deleteProjects(ids: Collection<String>): Int {
        var removed = 0
        for (id in ids) {
            if (!isValidId(id)) continue
            val dir = projectDir(id)
            if (dir.isDirectory && dir.deleteRecursively()) removed++
        }
        return removed
    }

    // -- Internals --------------------------------------------------------

    private fun readDocumentFile(file: File): ProjectDocument? {
        if (!file.isFile) return null
        return runCatching { ProjectJson.decode(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    private fun ensureDir(projectId: String): File {
        val dir = projectDir(projectId)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Could not create project folder")
        return dir
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw IOException("Missing parent folder")
        val tmp = File(parent, target.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (!replaceFile(tmp, target)) {
            runCatching { tmp.delete() }
            throw IOException("Could not write ${target.name}")
        }
    }

    /** Moves [src] over [dst] atomically when the filesystem supports it. */
    private fun replaceFile(src: File, dst: File): Boolean {
        if (!src.isFile) return false
        return runCatching {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        }.recoverCatching {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        }.getOrElse {
            if (dst.exists()) runCatching { dst.delete() }
            src.renameTo(dst)
        }
    }

    private fun copyWithLimit(
        input: InputStream,
        dst: File,
        maxBytes: Long,
        minFreeBytes: Long,
    ): Boolean {
        val usable = runCatching { rootDir.usableSpace }.getOrDefault(0L)
        if (minFreeBytes > 0L && usable > 0L && usable - minFreeBytes < MIN_STREAM_HEADROOM) return false
        val tmp = File(dst.parentFile, dst.name + ".tmp")
        var success = false
        try {
            FileOutputStream(tmp).use { out ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                var nextFreeCheck = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) return false
                    out.write(buffer, 0, read)
                    if (minFreeBytes > 0L && total - nextFreeCheck >= FREE_CHECK_STRIDE_BYTES) {
                        nextFreeCheck = total
                        val free = runCatching { rootDir.usableSpace }.getOrDefault(0L)
                        if (free > 0L && free - minFreeBytes < MIN_STREAM_HEADROOM) return false
                    }
                }
                if (total <= 0L) return false
                out.flush()
                runCatching { out.fd.sync() }
            }
            success = replaceFile(tmp, dst)
            return success
        } catch (_: Throwable) {
            return false
        } finally {
            if (!success) runCatching { tmp.delete() }
        }
    }

    private fun duplicateDisplayName(name: String): String {
        val trimmed = name.trim().ifEmpty { "Project" }
        return "$trimmed copy"
    }

    private fun requireValidId(id: String) {
        if (!isValidId(id)) throw IllegalArgumentException("Invalid project id")
    }

    companion object {
        const val PROJECTS_DIR = "projects"
        const val PROJECT_FILE = "project.json"
        const val TMP_FILE = "project.json.tmp"
        const val THUMB_FILE = "thumb.jpg"
        const val REF_FRAME_FILE = "ref_frame.jpg"
        const val VIDEO_SOURCE_FILE = "source.mp4"
        const val THUMB_MAX_EDGE = 480
        const val THUMB_QUALITY = 85

        /** Photo source copy cap (160 MiB). */
        const val MAX_PHOTO_SOURCE_BYTES = 160L * 1024L * 1024L

        /** Video source copy cap (512 MiB). */
        const val MAX_VIDEO_SOURCE_BYTES = 512L * 1024L * 1024L

        /** Free-space headroom kept after copying a video (512 MiB). */
        const val MIN_FREE_HEADROOM_BYTES = 512L * 1024L * 1024L

        /** Audio copy cap (matches the audio importer). */
        const val MAX_AUDIO_SOURCE_BYTES = 64L * 1024L * 1024L

        private const val MIN_STREAM_HEADROOM = 16L * 1024L * 1024L
        private const val FREE_CHECK_STRIDE_BYTES = 4L * 1024L * 1024L
        private val ID_PATTERN = Regex("[A-Za-z0-9_-]{1,64}")

        fun isValidId(id: String): Boolean = ID_PATTERN.matches(id)
    }
}

/**
 * Small Android bridge for content resolution so [ProjectStore] stays pure
 * `java.io` and JVM-testable. Supplies persistable URI permission attempts and
 * read streams for picked photo/video URIs.
 */
interface ProjectSourceProvider {
    /** Tries to take a persistable read grant; returns true when the URI survives reboots. */
    fun tryPersistUriPermission(uri: String): Boolean

    /** Opens a read stream for a content or file URI, or null when unavailable. */
    fun openUri(uri: String): InputStream?
}

/** Production bridge backed by `ContentResolver`. */
class AndroidProjectSourceProvider(context: Context) : ProjectSourceProvider {
    private val appContext = context.applicationContext

    override fun tryPersistUriPermission(uri: String): Boolean = runCatching {
        val parsed = Uri.parse(uri)
        if (parsed.scheme != "content") return false
        appContext.contentResolver.takePersistableUriPermission(parsed, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        true
    }.getOrDefault(false)

    override fun openUri(uri: String): InputStream? = runCatching {
        val parsed = Uri.parse(uri)
        if (parsed.scheme == "file") {
            val path = parsed.path ?: return null
            FileInputStream(File(path))
        } else {
            appContext.contentResolver.openInputStream(parsed)
        }
    }.getOrNull()
}
